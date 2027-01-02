// Shared state: the document, selection, preferences, undo history and the pictures on screen.

import { adjustKey, adjustPixels, isAdjusted } from './adjust.js';

const T = window.__TAURI__;
export const invoke = (cmd, args, opts) => T.core.invoke(cmd, args, opts);
export const listen = (ev, fn) => T.event.listen(ev, fn);
export const imgUrl = (id) => T.core.convertFileSrc(id, 'img');

export const PIECE_KEYS = ['panel', 'wheel', 'button'];
export const PIECE_NAMES = { panel: 'Insert', wheel: 'Click wheel', button: 'Centre button' };

export const S = {
  meta: null,            // presets, field lists, defaults (from the Rust side)
  doc: null,             // { geometry, options, stacks: {panel, wheel, button}, fill_background, background, art_opacity }
  preset: '',
  selected: { panel: -1, wheel: -1, button: -1 },
  active: 'panel',
  layout: null,          // { shapes, art_bounds, problems, capacity, button_in_hole }
  images: new Map(),     // id -> { id, name, width, height, bitmap, alpha, thumb }
  project: { path: '', name: '' },
  saved: '',             // the document as last saved / opened
  history: [],
  future: [],
  current: '',
  prefs: null,
  sheet: [],             // other projects printed on the same sheet: { name, doc, copies }
  sliding: false,        // an adjustment slider is being dragged: draw small copies, quickly
};

// ---------------------------------------------------------------- preferences (remembered between launches)

const PREF_KEY = 'shellcraft-prefs-v1';
const PREF_DEFAULTS = {
  print: null, png_dpi: 600, svg_art: true, png_guides: false,
  look: 'clear', wheel_color: 'white',
  show_parts: true, show_bleed: true, show_guides: true, show_face: true,
  dir: '', preset: '', tab: 'design', snap: true,
  bar_mm: 50,            // what the 50 mm bar measured on this printer
  fits: [],              // saved fits: { name, options, geometry }
  recent: [],            // projects opened or saved lately: { path, name }
};

export function loadPrefs(defaultPrint) {
  let p = {};
  try { p = JSON.parse(localStorage.getItem(PREF_KEY) || '{}'); } catch { /* fresh */ }
  S.prefs = { ...PREF_DEFAULTS, ...p };
  S.prefs.print = { ...defaultPrint, ...(p.print || {}) };
  delete S.prefs.print.bar_mm; // belongs to the printer, not to a project: see printOptions()
}

export function savePrefs() {
  try { localStorage.setItem(PREF_KEY, JSON.stringify(S.prefs)); } catch { /* storage full or off */ }
}

/** The print settings as the exports take them, with this printer's correction. */
export const printOptions = () => ({ ...S.prefs.print, bar_mm: S.prefs.bar_mm });

// ---------------------------------------------------------------- selection

export const layers = (key = S.active) => S.doc.stacks[key];
export const currentIndex = () => S.selected[S.active];
export function currentLayer() {
  const l = layers(), i = currentIndex();
  return i >= 0 && i < l.length ? l[i] : null;
}

export function pieceEnabled(key) {
  return key === 'panel' || (key === 'wheel' ? S.doc.options.wheel_piece : S.doc.options.button_piece);
}

export function hasContent() {
  return S.doc.fill_background || PIECE_KEYS.some((k) => pieceEnabled(k) && S.doc.stacks[k].some((l) => l.visible));
}

// ---------------------------------------------------------------- undo / dirty

/** JSON with object keys sorted, so the same values always give the same text. */
export function canon(v) {
  if (Array.isArray(v)) return `[${v.map(canon).join(',')}]`;
  if (v && typeof v === 'object') return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${canon(v[k])}`).join(',')}}`;
  return JSON.stringify(v);
}

const snapshot = () => canon({ doc: S.doc, selected: S.selected, active: S.active, preset: S.preset });
export const docJson = () => canon(S.doc);

let onChange = () => {};
export function setOnChange(fn) { onChange = fn; }

/** Record the current state as one undo step (if anything changed since the last one). */
export function commit() {
  const now = snapshot();
  if (now === S.current) return;
  if (S.current) S.history.push(S.current);
  if (S.history.length > 200) S.history.shift();
  S.current = now;
  S.future = [];
  onChange();
}

export function resetHistory() {
  S.history = [];
  S.future = [];
  S.current = snapshot();
  onChange();
}

function restore(snap) {
  const s = JSON.parse(snap);
  S.doc = s.doc;
  S.selected = s.selected;
  S.active = s.active;
  S.preset = s.preset;
  S.current = snap;
}

export function undo() {
  // Anything changed but not yet recorded (a drag in progress) becomes its own step first.
  commit();
  if (!S.history.length) return false;
  S.future.push(S.current);
  restore(S.history.pop());
  onChange();
  return true;
}

export function redo() {
  if (!S.future.length) return false;
  S.history.push(S.current);
  restore(S.future.pop());
  onChange();
  return true;
}

export const isDirty = () => docJson() !== S.saved;

// ---------------------------------------------------------------- pictures

const PREVIEW_MAX = 3072;

/** Fetch a stored picture and prepare what the preview needs: a bitmap, a hit-test alpha map, a thumbnail. */
export async function loadImage(info) {
  if (S.images.has(info.id)) return S.images.get(info.id);
  const blob = await (await fetch(imgUrl(info.id))).blob();
  const k = Math.min(1, PREVIEW_MAX / Math.max(info.width, info.height));
  const opts = k < 1
    ? { resizeWidth: Math.max(1, Math.round(info.width * k)), resizeHeight: Math.max(1, Math.round(info.height * k)), resizeQuality: 'high' }
    : {};
  const bitmap = await createImageBitmap(blob, opts);

  // Alpha map for clicking on a picture's solid pixels.
  const ak = Math.min(1, 256 / Math.max(bitmap.width, bitmap.height));
  const aw = Math.max(1, Math.round(bitmap.width * ak)), ah = Math.max(1, Math.round(bitmap.height * ak));
  const oc = new OffscreenCanvas(aw, ah);
  const octx = oc.getContext('2d', { willReadFrequently: true });
  octx.drawImage(bitmap, 0, 0, aw, ah);
  const data = octx.getImageData(0, 0, aw, ah).data;
  const alpha = new Uint8Array(aw * ah);
  for (let i = 0; i < alpha.length; i++) alpha[i] = data[i * 4 + 3];

  // Thumbnail on a checkerboard.
  const tc = document.createElement('canvas');
  tc.width = tc.height = 80;
  const t = tc.getContext('2d');
  for (let y = 0; y < 80; y += 10) for (let x = 0; x < 80; x += 10) {
    t.fillStyle = ((x + y) / 10) % 2 ? '#3a3d44' : '#2c2f35';
    t.fillRect(x, y, 10, 10);
  }
  const tk = Math.min(80 / bitmap.width, 80 / bitmap.height);
  t.drawImage(bitmap, (80 - bitmap.width * tk) / 2, (80 - bitmap.height * tk) / 2, bitmap.width * tk, bitmap.height * tk);

  const img = { ...info, bitmap, alpha: { w: aw, h: ah, data: alpha }, thumb: tc.toDataURL('image/png') };
  S.images.set(info.id, img);
  return img;
}

/** The bitmap to draw for a picture with these adjustments. */
export function adjustedBitmap(img, adjust) {
  if (!isAdjusted(adjust)) return img.bitmap;
  const k = S.sliding ? Math.min(1, 700 / Math.max(img.bitmap.width, img.bitmap.height)) : 1;
  const key = `${adjustKey(adjust)}@${k < 1 ? 'small' : 'full'}`;
  img.adjusted ||= new Map();
  let c = img.adjusted.get(key);
  if (!c) {
    c = new OffscreenCanvas(Math.max(1, Math.round(img.bitmap.width * k)), Math.max(1, Math.round(img.bitmap.height * k)));
    const ctx = c.getContext('2d', { willReadFrequently: true });
    ctx.drawImage(img.bitmap, 0, 0, c.width, c.height);
    const d = ctx.getImageData(0, 0, c.width, c.height);
    adjustPixels(d.data, adjust);
    ctx.putImageData(d, 0, 0);
  }
  // Newest last; a few are enough for layers sharing a picture.
  img.adjusted.delete(key);
  img.adjusted.set(key, c);
  if (img.adjusted.size > 4) img.adjusted.delete(img.adjusted.keys().next().value);
  return c;
}

/** Ids of every picture the document or its undo history still uses, and those of the other designs on the sheet. */
export function imagesInUse() {
  const ids = new Set();
  const scan = (doc) => { for (const k of PIECE_KEYS) for (const l of doc.stacks[k]) ids.add(l.image); };
  scan(S.doc);
  for (const o of S.sheet) scan(o.doc);
  for (const snap of [...S.history, ...S.future]) scan(JSON.parse(snap).doc);
  return [...ids];
}
