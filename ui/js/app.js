// Shellcraft - the page: panels, layers, files and exports. The preview is preview.js;
// cut geometry and every export run in Rust (the `shellcraft-core` crate).

import {
  S, PIECE_KEYS, PIECE_NAMES, commit, currentIndex, currentLayer, docJson, hasContent, imagesInUse, invoke, isDirty,
  layers, listen, loadImage, loadPrefs, pieceEnabled, redo, resetHistory, savePrefs, setOnChange, undo,
} from './state.js';
import { Preview, isTyping } from './preview.js';
import { fitPlacement, layerMatrix, normalizeAngle, pieceArea, printDpi, stickerPlacement } from './geo.js';
import { LOOKS } from './mock.js';
import { openCutout } from './cutout.js';

const $ = (id) => document.getElementById(id);
const clone = (v) => JSON.parse(JSON.stringify(v));
const round = (v, d = 2) => Math.round(v * 10 ** d) / 10 ** d;
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
const stem = (name) => name.replace(/^.*[\\/]/, '').replace(/\.[^.]+$/, '') || 'Picture';
const dirOf = (p) => p.replace(/[\\/][^\\/]*$/, '');
let preview;

// ================================================================ boot

async function boot() {
  S.meta = await invoke('init');
  S.android = S.meta.platform === 'android';
  document.body.classList.toggle('is-android', S.android);
  if (S.android) setupAndroid();
  loadPrefs(S.meta.defaults.print);
  buildStaticControls();
  newDoc(S.prefs.preset);
  preview = new Preview($('canvas'), {
    pieceActivated: (key) => setActivePiece(key),
    layerPicked: (i) => { S.selected[S.active] = i; syncLayers(); },
    changed: () => { syncPosition(); preview.request(); },
    commit: () => commit(),
    dropFiles: (files, key, at) => dropFiles(files, key, at),
    dropLink: (dt, key, at) => dropLink(dt, key, at),
    fill: () => positionAction('cover'),
    viewChanged: () => { $('zoomFit').textContent = `${Math.round(preview.zoom * 100)}%`; },
  });
  setOnChange(onHistoryChange);
  bindControls();
  await refreshLayout();
  syncAll();
  selectTab(S.prefs.tab || 'design');
  listen('close-requested', onCloseRequested);
  const test = await invoke('self_test');
  if (test) {
    S.testOut = test;
    const api = {
      addLayer, addImagePath: (p) => invoke('add_image_path', { path: p }), doExport, saveProject, applyOpened, positionAction,
      doUndo, deleteLayer, duplicateLayer, moveLayer, refreshLayout, syncAll, setActivePiece, okToDiscard, isDirty, cutOut,
      addLink, askLink,
      get preview() { return preview; },
    };
    return (await import('./selftest.js')).run(test, api);
  }
  const start = await invoke('startup_file');
  if (start) openPath(start);
}

function presetByName(name) {
  return S.meta.presets.find((p) => p.name === name) || S.meta.presets[0];
}

function newDoc(presetName) {
  const g = clone(presetByName(presetName));
  S.preset = g.name;
  S.doc = {
    geometry: g, options: clone(S.meta.defaults.options), stacks: { panel: [], wheel: [], button: [] },
    fill_background: false, background: '#ffffff', art_opacity: 1,
  };
  S.selected = { panel: -1, wheel: -1, button: -1 };
  S.active = 'panel';
  S.project = { path: '', name: '' };
  S.saved = docJson();
  resetHistory();
}

// ================================================================ layout (from Rust)

let layoutSeq = 0, layoutApplied = 0;
async function refreshLayout() {
  const seq = ++layoutSeq;
  const L = await invoke('layout', {
    geometry: S.doc.geometry, options: S.doc.options, paper: S.prefs.print.paper, cropMarks: S.prefs.print.crop_marks,
  });
  if (seq < layoutApplied) return;
  layoutApplied = seq;
  S.layout = L;
  preview?.request();
}

/** Change the document: run `fn`, refresh shapes if needed, update the panels, record an undo step. */
async function change(fn, { layout = false, record = true } = {}) {
  fn();
  if (layout) await refreshLayout();
  syncAll();
  preview.request();
  if (record) commit();
}

// ================================================================ history, dirty state

function onHistoryChange() {
  $('btnUndo').disabled = !S.history.length;
  $('btnRedo').disabled = !S.future.length;
  const dirty = isDirty();
  const name = S.project.name || 'Untitled';
  $('docName').textContent = name;
  $('docName').classList.toggle('dirty', dirty);
  document.title = `${dirty ? '• ' : ''}${name} - Shellcraft`;
  invoke('set_dirty', { dirty }).catch(() => {});
}

async function doUndo(redoIt = false) {
  if (!(redoIt ? redo() : undo())) return;
  await refreshLayout();
  syncAll();
  preview.request();
}

// ================================================================ static controls

function opt(sel, items) {
  sel.innerHTML = items.map(([v, l]) => `<option value="${esc(v)}">${esc(l)}</option>`).join('');
}

function buildStaticControls() {
  opt($('model'), S.meta.presets.map((p) => [p.name, p.name]));
  opt($('coverage'), S.meta.coverages);
  opt($('lowerFit'), S.meta.lower_fits);
  opt($('paper'), S.meta.papers.map((p) => [p, p]));
  opt($('look'), Object.entries(LOOKS));
  $('pieceTabs').innerHTML = PIECE_KEYS.map((k) => `<button data-piece="${k}">${PIECE_NAMES[k]}<span class="n"></span></button>`).join('');
  $('geoFields').innerHTML = S.meta.fields.map((sec) => `
    <div class="geo-sec"><div class="hint"><b>${esc(sec.title)}</b></div>
    ${sec.items.map((f) => `<label class="row" title="${esc(f.tip)}">${esc(f.label)} <span class="unit"><input type="number" step="0.1" data-geo="${f.name}"><i>mm</i></span></label>`).join('')}
    </div>`).join('');
  $('emptySub').textContent = S.android ? 'Tap below to pick pictures' : 'Drop pictures or web links here, paste one with Ctrl+V, or';
  $('posHint').textContent = S.android
    ? 'Tap a picture to select it. Drag to move it; use two fingers to zoom and rotate it.'
    : 'Click a picture to select it · drag to move · scroll to zoom (Shift = fine) · Ctrl+scroll to rotate · arrow keys nudge · double-click to fill';
  if (S.android) $('fileProject').accept = '*/*';
}

// ================================================================ syncing the panels

function syncAll() {
  const d = S.doc, o = d.options, g = d.geometry, P = S.prefs.print;
  $('model').value = S.preset;
  const preset = presetByName(S.preset);
  const edited = S.meta.fields.some((sec) => sec.items.some((f) => Math.abs(g[f.name] - preset[f.name]) > 1e-9));
  $('modelNote').textContent = g.note + (edited ? ' Measurements edited: they differ from the model values.' : '');

  // fit
  $('coverage').value = o.coverage;
  const lower = o.coverage === 'lower';
  $('lowerRows').classList.toggle('hidden', !lower);
  $('frameRows').classList.toggle('hidden', o.lower_fit !== 'frame');
  $('lowerTop').value = round(o.lower_fit === 'frame' ? g.lower_top : g.lower_top_shell);
  $('lowerFit').value = o.lower_fit;
  $('lowerSide').value = round(g.lower_side);
  $('lowerBottom').value = round(g.lower_bottom);
  $('wheelHole').checked = o.wheel_hole;
  $('bleed').value = round(o.bleed);
  $('inset').value = round(o.outline_inset);
  $('screenGrow').value = round(o.screen_grow);
  $('screenGrowRow').classList.toggle('hidden', lower);
  $('wheelGrow').value = round(o.wheel_grow);
  $('wheelGrow').disabled = !o.wheel_hole;
  $('wheelPiece').checked = o.wheel_piece;
  $('ringD').value = round(g.wheel_piece_d);
  $('ringHole').value = round(g.wheel_piece_hole_d);
  $('ringD').disabled = $('ringHole').disabled = !o.wheel_piece;
  $('buttonPiece').checked = o.button_piece;
  $('buttonD').value = round(g.button_piece_d);
  $('buttonD').disabled = !o.button_piece;
  for (const el of document.querySelectorAll('[data-geo]')) if (document.activeElement !== el) el.value = round(g[el.dataset.geo], 3);
  const probs = S.layout?.problems || [];
  $('problems').textContent = probs.join('\n');
  $('problems').classList.toggle('hidden', !probs.length);

  // background
  $('bgMode').value = d.fill_background ? '1' : '0';
  $('bgColor').value = d.background;
  $('bgColor').disabled = !d.fill_background;
  $('artOpacity').value = Math.round(d.art_opacity * 100);
  $('artOpacityVal').textContent = `${Math.round(d.art_opacity * 100)}%`;

  // print
  $('paper').value = P.paper;
  $('copies').value = P.copies;
  $('capacity').textContent = S.layout ? `up to ${S.layout.capacity} per sheet` : '';
  $('guides').checked = P.guides;
  $('guideColor').value = P.guide_color;
  $('cropMarks').checked = P.crop_marks;
  $('ruler').checked = P.ruler;
  $('mirror').checked = P.mirror;
  $('pngDpi').value = String(S.prefs.png_dpi);
  $('svgArt').checked = S.prefs.svg_art;

  // view
  $('look').value = S.prefs.look;
  $('wheelColor').value = S.prefs.wheel_color;
  $('showParts').checked = S.prefs.show_parts;
  $('showBleed').checked = S.prefs.show_bleed;
  $('showGuides').checked = S.prefs.show_guides;
  $('showFace').checked = S.prefs.show_face;

  syncLayers();
  onHistoryChange();
}

function syncLayers() {
  const d = S.doc;
  for (const b of $('pieceTabs').children) {
    const k = b.dataset.piece, n = d.stacks[k].length;
    b.classList.toggle('on', k === S.active);
    b.querySelector('.n').textContent = n ? `(${n})` : '';
  }
  const hint = $('pieceHint');
  if (!pieceEnabled(S.active)) {
    const what = S.active === 'wheel' ? 'click-wheel ring' : 'centre-button circle';
    hint.textContent = `The ${what} isn't being printed. Turn it on in Fit › Click wheel and centre button pieces (adding a picture does it for you).`;
    hint.classList.remove('hidden');
  } else hint.classList.add('hidden');

  const list = $('layerList');
  const stack = layers();
  list.dataset.empty = `No pictures on the ${PIECE_NAMES[S.active].toLowerCase()} yet.`;
  list.innerHTML = '';
  for (let i = stack.length - 1; i >= 0; i--) { // top layer first
    const l = stack[i], img = S.images.get(l.image);
    const li = document.createElement('li');
    li.className = (i === currentIndex() ? 'on ' : '') + (l.visible ? '' : 'off');
    li.dataset.i = i;
    li.innerHTML = `<img alt="" src="${img ? img.thumb : ''}"><span class="ly-name" title="Double-click to rename">${esc(l.name)}</span>
      <button class="ly-eye" title="${l.visible ? 'Hide' : 'Show'}"><svg class="i"><use href="#${l.visible ? 'i-eye' : 'i-eye-off'}"/></svg></button>`;
    list.appendChild(li);
  }
  const has = !!currentLayer();
  for (const id of ['lyUp', 'lyDown', 'lyDup', 'lyDel', 'lyOpacity', 'posW', 'posR', 'posX', 'posY', 'btnCutout']) $(id).disabled = !has;
  for (const b of document.querySelectorAll('[data-pos]')) b.disabled = !has;
  $('lyUp').disabled = !has || currentIndex() >= stack.length - 1;
  $('lyDown').disabled = !has || currentIndex() <= 0;
  const empty = !PIECE_KEYS.some((k) => d.stacks[k].length);
  $('emptyHint').classList.toggle('hidden', !empty);
  syncPosition();
}

function syncPosition() {
  const l = currentLayer();
  const info = $('layerInfo');
  if (!l) {
    for (const id of ['posW', 'posR', 'posX', 'posY']) $(id).value = '';
    $('lyOpacity').value = 100;
    $('lyOpacityVal').textContent = '';
    info.textContent = layers().length ? 'No layer selected.' : `Add a picture for the ${PIECE_NAMES[S.active].toLowerCase()}.`;
    info.style.color = 'var(--text-3)';
    return;
  }
  const img = S.images.get(l.image), pl = l.placement;
  const area = pieceArea(S.doc, S.layout.shapes, S.active);
  const set = (id, v) => { if (document.activeElement !== $(id)) $(id).value = v; };
  set('posW', round(img.width * pl.scale));
  set('posR', round(pl.rotation, 1));
  set('posX', round(pl.cx - (area.x + area.w / 2)));
  set('posY', round(pl.cy - (area.y + area.h / 2)));
  $('lyOpacity').value = Math.round(l.opacity * 100);
  $('lyOpacityVal').textContent = `${Math.round(l.opacity * 100)}%`;
  const dpi = printDpi(pl.scale);
  const [verdict, color] = dpi >= 300 ? ['sharp', 'var(--green)'] : dpi >= 200 ? ['good', 'var(--green)']
    : dpi >= 150 ? ['OK, slightly soft', 'var(--amber)'] : ['low, will print blurry', 'var(--red)'];
  info.innerHTML = `${img.width} × ${img.height} px · prints at <b>${Math.round(dpi)} DPI</b> (${verdict})`;
  info.style.color = color;
}

function setActivePiece(key) {
  S.active = key;
  syncLayers();
  preview.request();
}

function selectTab(tab) {
  for (const b of $('tabs').children) b.classList.toggle('on', b.dataset.tab === tab);
  for (const t of ['design', 'fit', 'print']) $(`pane-${t}`).classList.toggle('hidden', t !== tab);
  S.prefs.tab = tab;
  savePrefs();
}

// ================================================================ layers

function enablePiece(key) {
  if (key === 'wheel') S.doc.options.wheel_piece = true;
  if (key === 'button') S.doc.options.button_piece = true;
}

/** Add a stored picture as a new top layer of piece `key`. */
async function addLayer(info, key = S.active, at = null) {
  const img = await loadImage(info);
  const needsLayout = !pieceEnabled(key);
  enablePiece(key);
  if (needsLayout) await refreshLayout();
  const first = !S.doc.stacks[key].length;
  const box = pieceArea(S.doc, S.layout.shapes, key);
  const base = { cx: 0, cy: 0, scale: 0.1, rotation: 0, flip_h: false, flip_v: false };
  const placement = first ? fitPlacement(img, base, box, 'cover') : stickerPlacement(img, box, at); // a piece's first picture fills it
  S.doc.stacks[key].push({ name: info.name || 'Picture', image: info.id, placement, opacity: 1, visible: true });
  S.active = key;
  S.selected[key] = S.doc.stacks[key].length - 1;
}

async function addImageFiles(files, key = S.active, at = null) {
  let added = 0;
  busy(true, 'Adding pictures…');
  try {
    for (const f of files) {
      try {
        const bytes = new Uint8Array(await f.arrayBuffer());
        const info = await invoke('add_image', bytes, { headers: { 'x-name': encodeURIComponent(stem(f.name)), 'x-path': '' } });
        await addLayer(info, key, at);
        added++;
      } catch (e) {
        toast(`Couldn't open ${f.name}: ${e}`, { error: true });
      }
    }
  } finally {
    busy(false);
  }
  if (added) {
    await refreshLayout();
    syncAll();
    preview.request();
    commit();
    toast(`Added ${added === 1 ? stem(files[0].name) : `${added} pictures`} to the ${PIECE_NAMES[key].toLowerCase()}.`);
  }
}

function dropFiles(files, key, at) {
  const proj = files.find((f) => f.name.toLowerCase().match(/\.(shellcraft|ipodinsert)$/i));
  if (proj) return openProjectFile(proj);
  addImageFiles(files, key, at);
}

/** Text that is (probably) a picture link: a web address, a data: picture, or (Windows) a file path. */
function looksLikeLink(text) {
  const t = text.trim().replace(/^["'<]+|[">']+$/g, '');
  if (!t || t.length > 20_000_000 || /\s/.test(t.split(/\r?\n/)[0].trim())) return false;
  return /^(https?:\/\/|data:image\/|www\.)/i.test(t) || (!S.android && /^([a-z]:\\|\\\\|file:)/i.test(t));
}

/** Download the picture a link points to and add it as a new layer of piece `key`. */
async function addLink(link, key = S.active, at = null) {
  busy(true, 'Downloading the picture…');
  try {
    const info = await invoke('add_image_url', { url: link });
    await addLayer(info, key, at);
    await refreshLayout();
    syncAll();
    preview.request();
    commit();
    toast(`Added ${info.name} to the ${PIECE_NAMES[key].toLowerCase()}.`);
    return info;
  } catch (e) {
    toast(`Couldn't add that link: ${e}`, { error: true });
    return null;
  } finally {
    busy(false);
  }
}

/** Ask for a link, then add its picture. */
async function askLink() {
  const tip = S.android
    ? 'In your browser, long-press a picture and copy its link, or copy the address of the page it\'s on.'
    : 'In your browser, right-click a picture › <b>Copy image address</b>, or copy the address of the page it\'s on. You can also paste a link or a copied picture anywhere with <kbd>Ctrl+V</kbd>, or drag a picture from a web page onto the preview.';
  const answer = ask('Add a picture from a link',
    `<input class="link-field" id="linkField" type="url" inputmode="url" autocomplete="off" spellcheck="false" placeholder="https://…">
    <p class="hint">${tip} The picture is downloaded once and kept in the project.</p>`,
    [['cancel', 'Cancel'], ['add', 'Add', 'primary']]);
  const field = $('linkField');
  field.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') { e.preventDefault(); document.querySelector('#modalButtons .primary')?.click(); }
  });
  field.focus();
  const link = (await answer) === 'add' ? field.value.trim() : '';
  if (link) return addLink(link);
  return null;
}

/** Ctrl+V: a copied picture, or a link to one. */
function onPaste(e) {
  const t = e.target;
  const intoText = t && (t.tagName === 'TEXTAREA' || t.isContentEditable || (t.tagName === 'INPUT' && /^(text|url|number|search|email)$/.test(t.type)));
  if (intoText || !$('modal').classList.contains('hidden') || !$('cutout').classList.contains('hidden')) return;
  const dt = e.clipboardData;
  if (!dt) return;
  const files = [...dt.files].filter((f) => f.type.startsWith('image/'));
  if (files.length) {
    e.preventDefault();
    // A copied picture is often just "image.png": call it something more useful.
    const named = files.map((f) => (/^image\.\w+$/i.test(f.name) || !f.name ? new File([f], 'Pasted picture.png', { type: f.type }) : f));
    return addImageFiles(named);
  }
  const html = dt.getData('text/html');
  const text = dt.getData('text/plain') || '';
  const src = linkFromHtml(html);
  const link = looksLikeLink(text) ? text : src;
  if (link) {
    e.preventDefault();
    addLink(link);
  }
}

/** The picture in some copied or dragged web-page HTML (`<img src="https://…">`), if it has an absolute address. */
function linkFromHtml(html) {
  if (!html) return '';
  const img = new DOMParser().parseFromString(html, 'text/html').querySelector('img[src]');
  const src = img?.getAttribute('src') || '';
  return /^(https?:\/\/|data:image\/)/i.test(src) ? src : '';
}

/** Something that isn't a file was dropped on the preview: a picture or link dragged from a browser. */
function dropLink(dt, key, at) {
  const uris = (dt.getData('text/uri-list') || '').split(/\r?\n/).map((s) => s.trim()).filter((s) => s && !s.startsWith('#'));
  const text = dt.getData('text/plain') || '';
  // A dragged picture brings its page link too: its own address (in the HTML) comes first.
  const link = linkFromHtml(dt.getData('text/html')) || uris[0] || (looksLikeLink(text) ? text : '');
  if (link) addLink(link, key, at);
  return !!link;
}

function layerOp(fn) {
  const l = currentLayer();
  if (!l) return;
  fn(l, layers(), currentIndex());
  syncLayers();
  preview.request();
  commit();
}

const deleteLayer = () => layerOp((l, st, i) => {
  st.splice(i, 1);
  S.selected[S.active] = Math.min(i, st.length - 1);
  toast(`Deleted ${l.name}.`, { action: ['Undo', () => doUndo()] });
});
const duplicateLayer = () => layerOp((l, st, i) => {
  const c = clone(l);
  c.name = `${l.name} copy`;
  c.placement.cx += 2;
  c.placement.cy += 2;
  st.splice(i + 1, 0, c);
  S.selected[S.active] = i + 1;
});
const moveLayer = (step) => layerOp((l, st, i) => {
  const j = i + step;
  if (j < 0 || j >= st.length) return;
  [st[i], st[j]] = [st[j], st[i]];
  S.selected[S.active] = j;
});

/** AI Cut-Out on the selected layer: the sticker comes in as a new layer just above it, in place. */
async function cutOut() {
  const l = currentLayer();
  if (!l) {
    toast('Select a picture layer first.');
    return null;
  }
  const key = S.active, idx = currentIndex();
  const done = await openCutout(l, ask);
  if (!done) return null;
  const sticker = await loadImage(done.image);
  const src = S.images.get(l.image), pl = l.placement, k = done.work_scale;
  // Where the sticker's centre was in the picture (pixels from its centre), then on the iPod.
  const cx = (done.x + sticker.width / 2) / k - src.width / 2;
  const cy = (done.y + sticker.height / 2) / k - src.height / 2;
  const c = layerMatrix(pl).transformPoint(new DOMPoint(cx, cy));
  const layer = {
    name: done.image.name, image: done.image.id, opacity: 1, visible: true,
    placement: { cx: c.x, cy: c.y, scale: pl.scale / k, rotation: pl.rotation, flip_h: pl.flip_h, flip_v: pl.flip_v },
  };
  if (done.hideOriginal) l.visible = false;
  S.doc.stacks[key].splice(idx + 1, 0, layer);
  S.active = key;
  S.selected[key] = idx + 1;
  syncAll();
  preview.request();
  commit();
  toast('Cut-out added as a new layer.', { action: ['Undo', () => doUndo()] });
  return layer;
}

function positionAction(kind) {
  const l = currentLayer();
  if (!l) return;
  const img = S.images.get(l.image), pl = l.placement;
  const box = pieceArea(S.doc, S.layout.shapes, S.active);
  if (kind === 'cover' || kind === 'contain') l.placement = fitPlacement(img, pl, box, kind);
  else if (kind === 'centre') { pl.cx = box.x + box.w / 2; pl.cy = box.y + box.h / 2; }
  else if (kind === 'rot90') pl.rotation = normalizeAngle(Math.round(pl.rotation / 90) * 90 + 90);
  else if (kind === 'flipH') pl.flip_h = !pl.flip_h;
  else if (kind === 'flipV') pl.flip_v = !pl.flip_v;
  syncPosition();
  preview.request();
  commit();
}

function renameLayer(li) {
  const i = +li.dataset.i, l = layers()[i];
  const span = li.querySelector('.ly-name');
  span.innerHTML = `<input value="${esc(l.name)}">`;
  const input = span.querySelector('input');
  input.focus();
  input.select();
  const done = (save) => {
    if (save && input.value.trim()) { l.name = input.value.trim(); commit(); }
    syncLayers();
  };
  input.addEventListener('keydown', (e) => { if (e.key === 'Enter') done(true); if (e.key === 'Escape') done(false); e.stopPropagation(); });
  input.addEventListener('blur', () => done(true));
}

// ================================================================ controls

function num(id, fn, { layout = true } = {}) {
  const el = $(id);
  el.addEventListener('change', () => {
    const v = parseFloat(el.value);
    if (Number.isFinite(v)) change(() => fn(v), { layout });
    else syncAll();
  });
}

function check(id, fn, opts = { layout: true }) {
  $(id).addEventListener('change', (e) => change(() => fn(e.target.checked), opts));
}

/** After a change of shape, re-cover the insert's bottom picture if it was filling the old shape. */
async function changeShape(fn) {
  const bottom = S.doc.stacks.panel[0];
  const img = bottom && S.images.get(bottom.image);
  let wasFilled = false;
  if (img) {
    const was = fitPlacement(img, bottom.placement, pieceArea(S.doc, S.layout.shapes, 'panel'), 'cover');
    wasFilled = Math.abs(was.scale - bottom.placement.scale) < 1e-6 * was.scale
      && Math.abs(was.cx - bottom.placement.cx) < 1e-3 && Math.abs(was.cy - bottom.placement.cy) < 1e-3;
  }
  fn();
  await refreshLayout();
  if (wasFilled) bottom.placement = fitPlacement(img, bottom.placement, pieceArea(S.doc, S.layout.shapes, 'panel'), 'cover');
  syncAll();
  preview.request();
  commit();
}

function bindControls() {
  // top bar
  $('btnNew').onclick = () => cmdNew();
  $('btnOpen').onclick = () => cmdOpen();
  $('btnSave').onclick = () => saveProject(false);
  $('btnUndo').onclick = () => doUndo();
  $('btnRedo').onclick = () => doUndo(true);
  $('btnFitTest').onclick = () => doExport('fit');
  $('btnPdf').onclick = () => doExport('pdf');
  menu($('btnMore'), $('moreMenu'));
  $('moreMenu').addEventListener('click', (e) => {
    const act = e.target.closest('button')?.dataset.act;
    if (!act) return;
    closeMenus();
    ({
      new: cmdNew, open: cmdOpen, save: () => saveProject(false), saveas: () => saveProject(true),
      fit: () => doExport('fit'), png: () => doExport('png'), svg: () => doExport('svg'),
      help: showHelp, keys: showKeys, about: showAbout,
    })[act]?.();
  });

  // view
  $('zoomIn').onclick = () => preview.zoomBy(1.25);
  $('zoomOut').onclick = () => preview.zoomBy(0.8);
  $('zoomFit').onclick = () => preview.fitView();
  menu($('btnView'), $('viewMenu'));
  const viewPref = (id, key, read = (e) => e.target.checked) => $(id).addEventListener('change', (e) => {
    S.prefs[key] = read(e);
    savePrefs();
    preview.request();
  });
  viewPref('look', 'look', (e) => e.target.value);
  viewPref('wheelColor', 'wheel_color', (e) => e.target.value);
  viewPref('showParts', 'show_parts');
  viewPref('showBleed', 'show_bleed');
  viewPref('showGuides', 'show_guides');
  viewPref('showFace', 'show_face');

  // tabs
  $('tabs').addEventListener('click', (e) => { const b = e.target.closest('button'); if (b) selectTab(b.dataset.tab); });

  // design: model
  $('model').addEventListener('change', (e) => {
    const name = e.target.value;
    const preset = presetByName(S.preset);
    const edited = S.meta.fields.some((sec) => sec.items.some((f) => Math.abs(S.doc.geometry[f.name] - preset[f.name]) > 1e-9));
    changeShape(() => { S.preset = name; S.doc.geometry = clone(presetByName(name)); });
    S.prefs.preset = name;
    savePrefs();
    if (edited) toast('Measurements reset to the new model\'s values.', { action: ['Undo', () => doUndo()] });
  });

  // design: layers
  $('pieceTabs').addEventListener('click', (e) => { const b = e.target.closest('button'); if (b) setActivePiece(b.dataset.piece); });
  const pick = () => $('fileImages').click();
  $('btnAdd').onclick = pick;
  $('btnCutout').onclick = () => cutOut();
  $('emptyAdd').onclick = pick;
  $('btnLink').onclick = () => askLink();
  $('emptyLink').onclick = () => askLink();
  $('fileImages').addEventListener('change', (e) => {
    const files = [...e.target.files];
    e.target.value = '';
    if (files.length) addImageFiles(files);
  });
  $('fileProject').addEventListener('change', (e) => {
    const f = e.target.files[0];
    e.target.value = '';
    if (f) openProjectFile(f);
  });
  const list = $('layerList');
  list.addEventListener('click', (e) => {
    const li = e.target.closest('li');
    if (!li) return;
    const i = +li.dataset.i;
    if (e.target.closest('.ly-eye')) {
      const l = layers()[i];
      l.visible = !l.visible;
      syncLayers();
      preview.request();
      commit();
      return;
    }
    if (e.target.tagName === 'INPUT') return;
    S.selected[S.active] = i;
    syncLayers();
    preview.request();
  });
  list.addEventListener('dblclick', (e) => { const li = e.target.closest('li'); if (li && !e.target.closest('.ly-eye')) renameLayer(li); });
  $('lyUp').onclick = () => moveLayer(1);
  $('lyDown').onclick = () => moveLayer(-1);
  $('lyDup').onclick = duplicateLayer;
  $('lyDel').onclick = deleteLayer;
  $('lyOpacity').addEventListener('input', (e) => {
    const l = currentLayer();
    if (!l) return;
    l.opacity = e.target.value / 100;
    $('lyOpacityVal').textContent = `${e.target.value}%`;
    preview.request();
  });
  $('lyOpacity').addEventListener('change', () => commit());

  // design: position
  const posInput = (id, apply) => $(id).addEventListener('change', (e) => {
    const l = currentLayer(), v = parseFloat(e.target.value);
    if (!l || !Number.isFinite(v)) return syncPosition();
    apply(l, v, S.images.get(l.image), pieceArea(S.doc, S.layout.shapes, S.active));
    syncPosition();
    preview.request();
    commit();
  });
  posInput('posW', (l, v, img) => { if (v > 0) l.placement.scale = v / img.width; });
  posInput('posR', (l, v) => { l.placement.rotation = normalizeAngle(v); });
  posInput('posX', (l, v, img, a) => { l.placement.cx = a.x + a.w / 2 + v; });
  posInput('posY', (l, v, img, a) => { l.placement.cy = a.y + a.h / 2 + v; });
  for (const b of document.querySelectorAll('[data-pos]')) b.onclick = () => positionAction(b.dataset.pos);

  // design: background
  $('bgMode').addEventListener('change', (e) => change(() => { S.doc.fill_background = e.target.value === '1'; }));
  $('bgColor').addEventListener('input', (e) => { S.doc.background = e.target.value; preview.request(); });
  $('bgColor').addEventListener('change', () => commit());
  $('artOpacity').addEventListener('input', (e) => {
    S.doc.art_opacity = e.target.value / 100;
    $('artOpacityVal').textContent = `${e.target.value}%`;
    preview.request();
  });
  $('artOpacity').addEventListener('change', () => commit());

  // fit
  const o = () => S.doc.options, g = () => S.doc.geometry;
  $('coverage').addEventListener('change', (e) => changeShape(() => { o().coverage = e.target.value; }));
  $('lowerFit').addEventListener('change', (e) => changeShape(() => { o().lower_fit = e.target.value; }));
  num('lowerTop', (v) => { g()[o().lower_fit === 'frame' ? 'lower_top' : 'lower_top_shell'] = v; });
  num('lowerSide', (v) => { g().lower_side = v; });
  num('lowerBottom', (v) => { g().lower_bottom = v; });
  check('wheelHole', (v) => { o().wheel_hole = v; });
  num('bleed', (v) => { o().bleed = Math.max(0, Math.min(5, v)); });
  num('inset', (v) => { o().outline_inset = v; });
  num('screenGrow', (v) => { o().screen_grow = v; });
  num('wheelGrow', (v) => { o().wheel_grow = v; });
  check('wheelPiece', (v) => { o().wheel_piece = v; });
  num('ringD', (v) => { g().wheel_piece_d = v; });
  num('ringHole', (v) => { g().wheel_piece_hole_d = v; });
  check('buttonPiece', (v) => { o().button_piece = v; });
  num('buttonD', (v) => { g().button_piece_d = v; });
  $('geoFields').addEventListener('change', (e) => {
    const name = e.target.dataset.geo, v = parseFloat(e.target.value);
    if (name && Number.isFinite(v)) change(() => { S.doc.geometry[name] = v; }, { layout: true });
  });
  $('geoReset').onclick = () => changeShape(() => { S.doc.geometry = clone(presetByName(S.preset)); });

  // print
  const printPref = (id, key, read, layout = false) => $(id).addEventListener('change', async (e) => {
    S.prefs.print[key] = read(e.target);
    savePrefs();
    if (layout) await refreshLayout();
    syncAll();
    preview.request();
  });
  printPref('paper', 'paper', (t) => t.value, true);
  printPref('copies', 'copies', (t) => Math.max(1, Math.min(12, Math.round(+t.value) || 1)));
  printPref('guides', 'guides', (t) => t.checked);
  printPref('guideColor', 'guide_color', (t) => t.value);
  printPref('cropMarks', 'crop_marks', (t) => t.checked, true);
  printPref('ruler', 'ruler', (t) => t.checked);
  printPref('mirror', 'mirror', (t) => t.checked);
  $('pngDpi').addEventListener('change', (e) => { S.prefs.png_dpi = +e.target.value; savePrefs(); });
  $('svgArt').addEventListener('change', (e) => { S.prefs.svg_art = e.target.checked; savePrefs(); });
  $('exFit').onclick = () => doExport('fit');
  $('exPdf').onclick = () => doExport('pdf');
  $('exPng').onclick = () => doExport('png');
  $('exSvg').onclick = () => doExport('svg');

  document.addEventListener('keydown', onKey);
  document.addEventListener('paste', onPaste);
  document.addEventListener('pointerdown', (e) => { if (!e.target.closest('.menu-wrap')) closeMenus(); });
}

function menu(btn, m) {
  btn.addEventListener('click', (e) => {
    e.stopPropagation();
    const open = m.classList.contains('hidden');
    closeMenus();
    m.classList.toggle('hidden', !open);
  });
}
const closeMenus = () => document.querySelectorAll('.menu').forEach((m) => m.classList.add('hidden'));

function onKey(e) {
  const ctrl = e.ctrlKey || e.metaKey;
  const k = e.key.toLowerCase();
  if (!$('modal').classList.contains('hidden')) {
    if (e.key === 'Escape') $('modal').dispatchEvent(new CustomEvent('cancel'));
    return;
  }
  if (!$('cutout').classList.contains('hidden')) return; // the cut-out window handles its own keys
  if (ctrl && k === 'k') { e.preventDefault(); return cutOut(); }
  if (ctrl && k === 'l') { e.preventDefault(); return askLink(); }
  if (ctrl && k === 's') { e.preventDefault(); return saveProject(e.shiftKey); }
  if (ctrl && k === 'o') { e.preventDefault(); return e.shiftKey ? cmdOpen() : $('fileImages').click(); }
  if (ctrl && k === 'p') { e.preventDefault(); return doExport('pdf'); }
  if (ctrl && k === 'e') { e.preventDefault(); return doExport('png'); }
  if (isTyping(e)) return;
  if (ctrl && k === 'z') { e.preventDefault(); return doUndo(e.shiftKey); }
  if (ctrl && k === 'y') { e.preventDefault(); return doUndo(true); }
  if (ctrl && k === 'j') { e.preventDefault(); return duplicateLayer(); }
  if (ctrl && e.key === ']') { e.preventDefault(); return moveLayer(1); }
  if (ctrl && e.key === '[') { e.preventDefault(); return moveLayer(-1); }
  if (e.key === 'Delete' || e.key === 'Backspace') { e.preventDefault(); return deleteLayer(); }
  if (e.key === '+' || e.key === '=') return preview.zoomBy(1.25);
  if (e.key === '-') return preview.zoomBy(0.8);
  if (e.key === '0') return preview.fitView();
  const step = e.shiftKey ? 1 : 0.1;
  const moves = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
  const l = currentLayer();
  if (l && moves[e.key]) {
    e.preventDefault();
    l.placement.cx += moves[e.key][0];
    l.placement.cy += moves[e.key][1];
    syncPosition();
    preview.request();
    clearTimeout(onKey.t);
    onKey.t = setTimeout(() => commit(), 500);
  }
}

// ================================================================ files

function baseName() {
  if (S.project.name) return stem(S.project.name);
  const first = PIECE_KEYS.flatMap((k) => S.doc.stacks[k])[0];
  return first ? first.name.replace(/[\\/:*?"<>|]/g, '_') : 'shellcraft';
}

function extras() {
  return {
    preset: S.preset, selected: S.selected, active: S.active,
    preview: { look: S.prefs.look, wheel_color: S.prefs.wheel_color },
    print: S.prefs.print, png_dpi: S.prefs.png_dpi, svg_art: S.prefs.svg_art,
  };
}

async function doExport(kind) {
  if (kind !== 'fit' && kind !== 'svg' && !hasContent()) {
    return toast('Nothing to print yet: add a picture or choose a solid background first.', { error: true });
  }
  busy(true, kind === 'fit' ? 'Making the fit test…' : 'Exporting…');
  try {
    const r = await invoke('export', {
      kind, doc: S.doc, print: S.prefs.print, pngDpi: S.prefs.png_dpi, svgArt: S.prefs.svg_art, base: baseName(), dir: S.prefs.dir || null,
      to: S.testOut || null,
    });
    if (r) delivered(r);
  } catch (e) {
    toast(`Export failed: ${e}`, { error: true });
  } finally {
    busy(false);
  }
}

/**
 * A file was written: say so, and on Android put it in Downloads. Exports replace their earlier copy
 * there; a project only when `replace` (the same project saved again).
 */
function delivered(r, isProject = false, replace = !isProject) {
  if (S.android) {
    const B = window.ShellcraftBridge;
    let where = '';
    try { where = B ? B.publish(r.path, r.name, isProject ? 'application/octet-stream' : r.mime, replace) : ''; } catch (e) { where = ''; }
    if (!where) return toast(`Couldn't save ${r.name} to Downloads.`, { error: true });
    // `where` is "Downloads › Shellcraft › name" (or a full path on Android 8-9).
    const parts = where.split(' › ');
    const shown = parts.length > 1 ? `${parts.pop()} in ${parts.join(' › ')}` : where;
    // What the message adds after "Saved <name>": "with 2 copies", "(1483 x 2492 px at 600 DPI)".
    const extra = isProject ? '' : r.message.slice(`Saved ${r.name}`.length).trim()
      .replace(/\.$/, '').replace(/^\((.*)\)$/, '$1').replace(/^with /, '');
    toast(`Saved ${shown}${extra ? ` (${extra})` : ''}.`, { action: ['Share', () => B.share(r.path, r.mime, r.name)], timeout: 9000 });
    return;
  }
  S.prefs.dir = dirOf(r.path);
  savePrefs();
  toast(r.message, isProject ? {} : {
    action: ['Open', () => invoke('reveal', { path: r.path, open: true })],
    action2: ['Show in folder', () => invoke('reveal', { path: r.path, open: false })],
    timeout: 9000,
  });
}

async function saveProject(ask) {
  try {
    const r = await invoke('save_project', {
      doc: S.doc, extras: extras(), path: ask ? null : S.project.path || null, base: baseName(), dir: S.prefs.dir || null,
      to: S.testOut || null,
    });
    if (!r) return false;
    const again = !ask && S.project.name === r.name; // Save (not Save as) of the project saved before
    S.project = { path: S.android ? '' : r.path, name: r.name };
    S.saved = docJson();
    onHistoryChange();
    delivered(r, true, again);
    return r;
  } catch (e) {
    toast(`Save failed: ${e}`, { error: true });
    return false;
  }
}

/** Ask about unsaved changes. Resolves true to go ahead. */
async function okToDiscard(what) {
  if (!isDirty()) return true;
  const a = await ask('Unsaved changes', `Save the changes to <b>${esc(S.project.name || 'Untitled')}</b> before ${what}?`,
    [['cancel', 'Cancel'], ['discard', "Don't save"], ['save', 'Save', 'primary']]);
  if (a === 'save') return saveProject(false);
  return a === 'discard';
}

async function cmdNew() {
  if (!(await okToDiscard('starting a new one'))) return;
  newDoc(S.preset);
  await invoke('keep_images', { ids: [] });
  S.images.clear();
  preview.fitView();
  await refreshLayout();
  syncAll();
}

async function cmdOpen() {
  if (!(await okToDiscard('opening another project'))) return;
  if (S.android) return $('fileProject').click();
  try {
    const o = await invoke('open_project', { path: null, dir: S.prefs.dir || null });
    if (o) await applyOpened(o);
  } catch (e) {
    toast(`Couldn't open the project: ${e}`, { error: true });
  }
}

async function openProjectFile(file) {
  if (!(await okToDiscard('opening another project'))) return;
  busy(true, 'Opening…');
  try {
    const bytes = new Uint8Array(await file.arrayBuffer());
    const o = await invoke('open_project_bytes', bytes, { headers: { 'x-name': encodeURIComponent(file.name) } });
    await applyOpened(o);
  } catch (e) {
    toast(`Couldn't open ${file.name}: ${e}`, { error: true });
  } finally {
    busy(false);
  }
}

/** A file the app was started with: a project, or a picture to add. */
async function openPath(path) {
  try {
    if (path.toLowerCase().match(/\.(shellcraft|ipodinsert)$/i)) {
      const o = await invoke('open_project', { path, dir: null });
      if (o) await applyOpened(o);
    } else {
      const info = await invoke('add_image_path', { path });
      await addLayer(info);
      await refreshLayout();
      syncAll();
      commit();
    }
  } catch (e) {
    toast(`Couldn't open ${path}: ${e}`, { error: true });
  }
}

async function applyOpened(o) {
  busy(true, 'Opening…');
  try {
    for (const info of o.images) await loadImage(info);
  } finally {
    busy(false);
  }
  const ex = o.extras || {};
  S.doc = o.doc;
  S.preset = S.meta.presets.some((p) => p.name === ex.preset) ? ex.preset : S.meta.presets.some((p) => p.name === o.doc.geometry.name) ? o.doc.geometry.name : S.meta.presets[0].name;
  S.active = PIECE_KEYS.includes(ex.active) ? ex.active : 'panel';
  for (const k of PIECE_KEYS) {
    const n = S.doc.stacks[k].length;
    const want = ex.selected && typeof ex.selected === 'object' && k in ex.selected ? ex.selected[k] : n - 1;
    S.selected[k] = Math.min(Number(want), n - 1);
  }
  if (ex.print) S.prefs.print = { ...S.prefs.print, ...ex.print };
  if (ex.png_dpi) S.prefs.png_dpi = ex.png_dpi;
  if (typeof ex.svg_art === 'boolean') S.prefs.svg_art = ex.svg_art;
  if (ex.preview?.look in LOOKS) S.prefs.look = ex.preview.look;
  if (ex.preview?.wheel_color === 'white' || ex.preview?.wheel_color === 'black') S.prefs.wheel_color = ex.preview.wheel_color;
  savePrefs();
  S.project = { path: o.path, name: o.name };
  if (o.path) { S.prefs.dir = dirOf(o.path); savePrefs(); }
  S.saved = docJson();
  resetHistory();
  invoke('keep_images', { ids: imagesInUse() });
  for (const id of [...S.images.keys()]) if (!imagesInUse().includes(id)) S.images.delete(id);
  preview.fitView();
  await refreshLayout();
  syncAll();
  if (o.missing.length) {
    const items = o.missing.map((m) => `<li title="${esc(m)}">${esc(m.replace(/^.*[\\/]/, ''))}</li>`).join('');
    const where = S.android ? ' This project stored them as paths on a computer; add them again from the phone.' : '';
    ask('Pictures not found', `These pictures are missing and were skipped.${where}<ul>${items}</ul>`, [['ok', 'OK', 'primary']]);
  }
}

async function onCloseRequested() {
  if (await okToDiscard('closing')) invoke('close_app');
}

// ================================================================ messages

function busy(on, text = 'Working…') {
  $('busy').classList.toggle('hidden', !on);
  $('busyText').textContent = text;
}

function toast(text, { error = false, action = null, action2 = null, timeout = 5000 } = {}) {
  if (error) S.errors = (S.errors || 0) + 1; // counted for the self-test
  const t = document.createElement('div');
  t.className = `toast${error ? ' error' : ''}`;
  t.innerHTML = `<div class="toast-text">${esc(text)}</div>`;
  for (const a of [action, action2]) {
    if (!a) continue;
    const b = document.createElement('button');
    b.className = 'btn sm';
    b.textContent = a[0];
    b.onclick = () => { a[1](); t.remove(); };
    t.appendChild(b);
  }
  $('toasts').appendChild(t);
  while ($('toasts').children.length > 3) $('toasts').firstChild.remove();
  setTimeout(() => t.remove(), error ? Math.max(timeout, 8000) : timeout);
}

/** A dialog; resolves with the chosen button's value (or 'cancel'). */
function ask(title, html, buttons) {
  const m = $('modal');
  $('modalTitle').textContent = title;
  $('modalBody').innerHTML = html;
  const bar = $('modalButtons');
  bar.innerHTML = '';
  return new Promise((resolve) => {
    const done = (v) => { m.classList.add('hidden'); m.replaceWith(m.cloneNode(true)); resolve(v); };
    for (const [v, label, cls] of buttons) {
      const b = document.createElement('button');
      b.className = `btn ${cls || ''}`;
      b.textContent = label;
      b.onclick = () => done(v);
      bar.appendChild(b);
    }
    m.addEventListener('cancel', () => done('cancel'), { once: true });
    m.addEventListener('pointerdown', (e) => { if (e.target === m) done('cancel'); });
    m.classList.remove('hidden');
    bar.lastChild?.focus();
  });
}

function showHelp() {
  const tap = S.android ? 'Tap' : 'Click';
  ask('How to make an insert', `<ol>
    <li><b>Pick your model</b> (iPod classic or iPod Video 5G) and the insert <b>Shape</b> under Fit.</li>
    <li><b>Add pictures</b>${S.android ? ' with Add image, or from a web link with Link' : ' with Add image or by dropping them on the preview. From the web: press Link and paste the picture’s address (or a page’s), paste with Ctrl+V, or drag a picture from your browser onto the preview'}. Every picture is a layer: reorder, hide, fade or delete it in Layers. ${tap} a picture in the preview to select it. The insert, the click wheel and the centre button each have their <b>own layers</b>.</li>
    <li><b>Position the selected layer</b>: ${S.android ? 'drag to move it, two fingers to zoom and rotate it' : 'drag to move, scroll to zoom (Shift = fine), Ctrl+scroll to rotate, arrow keys to nudge, double-click to fill'}. The dark band is bleed: it gets printed, then cut away.</li>
    <li><b>AI Cut-Out</b>: select a photo layer and press AI Cut-Out. Tap the object you want (${S.android ? 'switch to Remove and tap' : 'right-click'} to leave parts out) or let the AI find the subject. It's added as a sticker layer, with an optional outline. The AI runs on this ${S.android ? 'phone' : 'computer'}; nothing is uploaded.</li>
    <li><b>Wheel and button pieces</b>: turn on the click-wheel ring and/or centre-button circle to print them too, then give them pictures on their own tabs.</li>
    <li><b>Print a fit test first</b> (Fit-test PDF) on plain paper and check it in the shell.</li>
    <li><b>Export the print PDF</b> and print at <b>100% / Actual size</b>. Check that the 50 mm bar measures 50 mm, then cut on the coloured lines.</li>
  </ol>
  <p><b>Cutting machine?</b> Export the PNG (artwork) and the SVG (cut lines); they share the same canvas.<br>
  <b>Printing on transparency film?</b> Turn on Mirror and put the printed side toward the logic board.</p>
  <p class="hint">Projects (.shellcraft) keep every picture inside them, so they still open after the photos move. Projects from the earlier Python version open too.</p>`,
  [['ok', 'Got it', 'primary']]);
}

function showKeys() {
  const rows = [
    ['Select a picture', 'Click it'], ['Move', 'Drag, or arrow keys (Shift = 1 mm)'], ['Zoom the picture', 'Scroll (Shift = fine)'],
    ['Rotate', 'Ctrl+scroll'], ['Fill its piece', 'Double-click'], ['Zoom the view', 'Alt+scroll, + / −, 0 to fit'],
    ['Pan the view', 'Middle-drag, or Space+drag'], ['Undo / redo', 'Ctrl+Z / Ctrl+Y'], ['Add image', 'Ctrl+O'], ['Add from a web link', 'Ctrl+L, or paste one with Ctrl+V'],
    ['Open project', 'Ctrl+Shift+O'], ['Save / Save as', 'Ctrl+S / Ctrl+Shift+S'], ['Print PDF / PNG', 'Ctrl+P / Ctrl+E'],
    ['Duplicate / delete layer', 'Ctrl+J / Del'], ['AI Cut-Out', 'Ctrl+K'], ['Move layer up / down', 'Ctrl+] / Ctrl+['],
  ];
  ask('Keyboard and mouse', `<table>${rows.map(([a, b]) => `<tr><td>${a}</td><td><b>${b}</b></td></tr>`).join('')}</table>`, [['ok', 'Close', 'primary']]);
}

function showAbout() {
  ask('Shellcraft', `<p>Version ${esc(S.meta.version)}. Lays out art for a printed insert that sits behind a clear iPod front shell, and prints it at exact 1:1 size.</p>
  <p class="hint">Screen and wheel positions come from Apple's dimensional drawings. The insert outline is a community size: print a fit test first.</p>
  <p class="hint">Free and open source under the MIT License: github.com/larroldxii/shellcraft</p>`,
  [['ok', 'Close', 'primary']]);
}

// ================================================================ Android

function setupAndroid() {
  const B = window.ShellcraftBridge;
  const apply = (ins) => {
    for (const [v, side] of [['--sat', 'top'], ['--sab', 'bottom'], ['--sal', 'left'], ['--sar', 'right']]) {
      document.documentElement.style.setProperty(v, `${ins[side] || 0}px`);
    }
  };
  window.shellcraftInsets = apply;
  try { if (B) apply(JSON.parse(B.insets())); } catch { /* no bridge */ }
}

window.addEventListener('error', (e) => invoke('log', { msg: `error: ${e.message} at ${e.filename}:${e.lineno}` }).catch(() => {}));
window.addEventListener('unhandledrejection', (e) => invoke('log', { msg: `unhandled: ${e.reason?.stack || e.reason}` }).catch(() => {}));

boot().catch((e) => {
  document.body.innerHTML = `<pre style="padding:20px;color:#ffb3ae">Couldn't start: ${esc(e?.stack || e)}</pre>`;
});
