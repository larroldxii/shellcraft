// The AI Cut-Out window: tap an object (or auto-select the subject) and lift it out as a sticker layer.
// The models run in Rust (core/src/cutout.rs); this page shows the picture, the taps and the result.

import { S, invoke, listen } from './state.js';

const $ = (id) => document.getElementById(id);
const OUTLINES = { none: null, white: '#ffffff', black: '#000000' };

let st = null; // the cut-out in progress
let unlisten = null;

function look() {
  const kind = $('coOutline').value;
  return {
    softness: +$('coSoft').value,
    outline: kind === 'none' ? null : kind === 'custom' ? $('coColor').value : OUTLINES[kind],
    thickness: +$('coThick').value,
  };
}

function busy(text, progress = null) {
  $('coBusy').classList.toggle('hidden', !text);
  $('coBusyText').textContent = text || '';
  $('coProgress').classList.toggle('hidden', progress === null);
  if (progress !== null) $('coProgressBar').style.width = `${Math.round(progress * 100)}%`;
  $('coCancelDl').classList.toggle('hidden', progress === null);
  for (const id of ['coAuto', 'coUndo', 'coReset', 'coAdd']) $(id).disabled = !!text || (id !== 'coAuto' && !canUse(id));
}

function canUse(id) {
  if (!st) return false;
  if (id === 'coUndo') return st.points.length > 0;
  if (id === 'coReset') return st.points.length > 0 || !!st.sticker;
  if (id === 'coAdd') return !!st.sticker;
  return true;
}

function status(text) { $('coStatus').textContent = text; }

/** Draw the picture (dimmed once something is selected), the sticker and the taps. */
function draw() {
  const cv = $('coCanvas'), box = cv.parentElement;
  if (!st || !st.photo) return;
  const dpr = window.devicePixelRatio || 1;
  const W = box.clientWidth, H = box.clientHeight;
  cv.width = Math.round(W * dpr);
  cv.height = Math.round(H * dpr);
  cv.style.width = `${W}px`;
  cv.style.height = `${H}px`;
  const ctx = cv.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  for (let y = 0; y < H; y += 12) for (let x = 0; x < W; x += 12) {
    ctx.fillStyle = ((x + y) / 12) % 2 ? '#2b2e33' : '#24272b';
    ctx.fillRect(x, y, 12, 12);
  }
  const k = Math.min(W / st.pw, H / st.ph);
  const ox = (W - st.pw * k) / 2, oy = (H - st.ph * k) / 2;
  st.fit = { k, ox, oy };
  ctx.translate(ox, oy);
  ctx.scale(k, k);
  ctx.imageSmoothingQuality = 'high';
  ctx.globalAlpha = st.sticker ? 0.35 : 1;
  ctx.drawImage(st.photo, 0, 0, st.pw, st.ph);
  ctx.globalAlpha = 1;
  if (st.sticker) ctx.drawImage(st.sticker.img, st.sticker.x, st.sticker.y);
  for (const [x, y, keep] of st.points) {
    ctx.beginPath();
    ctx.arc(x, y, 7 / k, 0, Math.PI * 2);
    ctx.fillStyle = keep ? '#34c759' : '#ff3b30';
    ctx.fill();
    ctx.lineWidth = 2 / k;
    ctx.strokeStyle = '#ffffff';
    ctx.stroke();
  }
}

async function show(preview) {
  const mine = st;
  if (!mine) return;
  if (preview) {
    const img = new Image();
    img.src = preview.url;
    await img.decode();
    if (st !== mine) return;
    st.sticker = { img, x: preview.x, y: preview.y };
  } else st.sticker = null;
  draw();
  if (!st.sticker) status(st.points.length ? 'Nothing selected there. Try tapping somewhere else.' : 'Tap the object you want to keep.');
  else status('Looks good? Add it as a layer. Tap again to adjust.');
  busy(null);
}

const fmtMb = (bytes) => `${Math.round(bytes / 1e6)} MB`;

/** Make sure a mode's models are here, downloading them after asking. Resolves true when ready. */
async function ensureModels(kind, ask) {
  const mine = st;
  const missing = kind === 'auto' ? st.autoMissing : st.tapMissing;
  if (!missing.length) return true;
  const what = kind === 'auto' ? 'Auto-select subject' : 'Tap to select';
  const total = missing.reduce((a, m) => a + m.bytes, 0);
  const go = await ask('Download AI model',
    `<p><b>${what}</b> needs a one-time download of about <b>${fmtMb(total)}</b>.</p>
     <p>It runs on this computer afterwards: your pictures are never uploaded.</p>`,
    [['cancel', 'Not now'], ['go', 'Download', 'primary']]);
  if (go !== 'go' || st !== mine) return false;
  busy(`Downloading the ${what.toLowerCase()} model…`, 0);
  try {
    await invoke('cutout_download', { kind });
    if (st !== mine) return false;
    if (kind === 'auto') st.autoMissing = []; else st.tapMissing = [];
    busy(null);
    return true;
  } catch (e) {
    if (st !== mine) return false;
    busy(null);
    if (!String(e).includes('cancelled')) await ask('Download failed', `<p>${String(e)}</p><p>Check the internet connection and try again.</p>`, [['ok', 'OK', 'primary']]);
    return false;
  }
}

/** After work that outlived its window: the picture and models it was still using can go now. */
function letGo() {
  if (!st) invoke('cutout_end').catch(() => {});
}

let readyTap = null;
/** Load the tap model and prepare the picture (once). */
function prepareTap() {
  if (!readyTap) {
    const mine = st;
    busy('Getting ready…');
    readyTap = invoke('cutout_tap', { points: [], look: look() }).then(() => { if (st === mine) busy(null); }, (e) => {
      if (st === mine) { readyTap = null; busy(null); }
      throw e;
    }).finally(letGo);
  }
  return readyTap;
}

async function tapAt(e, ask) {
  if (!st || !st.fit || !$('coBusy').classList.contains('hidden')) return;
  const r = $('coCanvas').getBoundingClientRect();
  const x = (e.clientX - r.left - st.fit.ox) / st.fit.k, y = (e.clientY - r.top - st.fit.oy) / st.fit.k;
  if (x < 0 || y < 0 || x >= st.pw || y >= st.ph) return;
  const keep = e.button !== 2 && $('coMode').dataset.mode !== 'remove';
  const mine = st;
  if (!(await ensureModels('tap', ask))) return;
  try {
    await prepareTap();
    if (st !== mine) return;
    if (st.fromAuto) { st.fromAuto = false; st.points = []; } // switching from auto-select to taps
    st.points.push([x, y, keep]);
    draw();
    busy('Selecting…');
    const p = await invoke('cutout_tap', { points: st.points, look: look() });
    if (st !== mine) return letGo();
    await show(p);
  } catch (err) {
    if (st !== mine) return; // the window was closed meanwhile
    busy(null);
    ask('AI Cut-Out failed', `<p>${String(err)}</p>`, [['ok', 'OK', 'primary']]);
  }
}

async function refresh(clear = false) {
  const mine = st;
  if (!mine) return;
  try {
    const p = await invoke('cutout_look', { look: look(), clear });
    if (st === mine) await show(p);
  } catch (e) { if (st === mine) busy(null); }
}

/**
 * Open the cut-out window for `layer`. Resolves with { image, x, y, work_scale, hideOriginal } when a
 * sticker is added, or null.
 */
export async function openCutout(layer, ask) {
  const dlg = $('cutout');
  const mine = { points: [], sticker: null, tapMissing: [], autoMissing: [], fromAuto: false };
  st = mine;
  $('coCancel').onclick = close; // while the picture opens
  readyTap = null;
  dlg.classList.remove('hidden');
  dlg.focus(); // Escape (handled with the app's other keys) cancels
  status('Opening the picture…');
  busy('Opening the picture…');
  const stop = await listen('cutout-download', (e) => {
    if (st !== mine) return;
    const { done, total, name } = e.payload;
    if (total) busy(`Downloading ${name || 'model'}… ${fmtMb(done)} of ${fmtMb(total)}`, done / total);
  });
  if (st !== mine) { stop(); return null; }
  unlisten = stop;
  let start;
  try {
    start = await invoke('cutout_begin', { image: layer.image });
  } catch (e) {
    if (st !== mine) return null;
    close();
    await ask('AI Cut-Out', `<p>Couldn't open this picture: ${String(e)}</p>`, [['ok', 'OK', 'primary']]);
    return null;
  }
  if (st !== mine) { letGo(); return null; }
  Object.assign(st, { pw: start.pw, ph: start.ph, tapMissing: start.tap_missing, autoMissing: start.auto_missing });
  st.photo = new Image();
  st.photo.src = start.preview;
  await st.photo.decode();
  if (st !== mine) return null;
  busy(null);
  draw();
  status('Tap the object you want to keep.');
  if (!st.tapMissing.length) prepareTap().catch(() => {});

  return new Promise((resolve) => {
    const finish = (v) => { close(); resolve(v); };
    const cv = $('coCanvas');
    cv.onpointerdown = (e) => { e.preventDefault(); tapAt(e, ask); };
    cv.oncontextmenu = (e) => e.preventDefault();
    window.onresize = draw;
    $('coAuto').onclick = async () => {
      if (!(await ensureModels('auto', ask))) return;
      busy('Finding the subject…');
      try {
        const p = await invoke('cutout_auto', { look: look() });
        if (st !== mine) return letGo();
        st.points = [];
        st.fromAuto = true;
        await show(p);
      } catch (e) {
        if (st !== mine) return;
        busy(null);
        ask('AI Cut-Out failed', `<p>${String(e)}</p>`, [['ok', 'OK', 'primary']]);
      }
    };
    $('coUndo').onclick = async () => {
      st.points.pop();
      draw();
      if (st.points.length) {
        busy('Selecting…');
        try {
          const p = await invoke('cutout_tap', { points: st.points, look: look() });
          if (st !== mine) return letGo();
          await show(p);
        } catch (e) {
          if (st !== mine) return;
          busy(null);
          ask('AI Cut-Out failed', `<p>${String(e)}</p>`, [['ok', 'OK', 'primary']]);
        }
      } else refresh(true);
    };
    $('coReset').onclick = () => { st.points = []; st.fromAuto = false; refresh(true); };
    $('coMode').onclick = (e) => {
      const b = e.target.closest('button');
      if (!b) return;
      $('coMode').dataset.mode = b.dataset.mode;
      for (const x of $('coMode').children) x.classList.toggle('on', x === b);
    };
    let t = null;
    const later = () => { clearTimeout(t); t = setTimeout(() => refresh(), 120); };
    $('coSoft').oninput = later;
    $('coThick').oninput = later;
    $('coColor').oninput = later;
    $('coOutline').onchange = () => {
      const kind = $('coOutline').value;
      $('coColor').classList.toggle('hidden', kind !== 'custom');
      $('coThick').disabled = kind === 'none';
      later();
    };
    $('coCancelDl').onclick = () => invoke('cutout_cancel');
    $('coCancel').onclick = () => finish(null);
    $('coAdd').onclick = async () => {
      busy('Making the sticker…');
      try {
        const done = await invoke('cutout_finish', { look: look(), name: `${layer.name} cut-out` });
        if (st !== mine) return letGo();
        finish(done ? { ...done, hideOriginal: $('coHide').checked } : null);
      } catch (e) {
        if (st !== mine) return;
        busy(null);
        ask('AI Cut-Out failed', `<p>${String(e)}</p>`, [['ok', 'OK', 'primary']]);
      }
    };
    // For the self-test: tap a spot without a pointer.
    st.tap = (x, y, keep = true) => tapAt({ clientX: $('coCanvas').getBoundingClientRect().left + st.fit.ox + x * st.fit.k, clientY: $('coCanvas').getBoundingClientRect().top + st.fit.oy + y * st.fit.k, button: keep ? 0 : 2 }, ask);
  });
}

function close() {
  $('cutout').classList.add('hidden');
  window.onresize = null;
  if (unlisten) { unlisten(); unlisten = null; }
  invoke('cutout_end').catch(() => {});
  st = null;
}

/** The cut-out in progress (for the self-test). */
export const cutoutState = () => st;
