// Text layers. The text is drawn once, large, and stored as an ordinary picture, so the preview, the
// exports and other versions of the app treat it like any other layer. The layer also keeps what was
// typed (`layer.text`), so it can be edited again.

/** Font choices, by the names projects store. The Android app has its own nearest match for each. */
export const FONTS = {
  sans: ['Sans', '"Segoe UI", system-ui, sans-serif'],
  heavy: ['Heavy', 'Impact, "Arial Black", sans-serif'],
  condensed: ['Condensed', '"Bahnschrift Condensed", "Arial Narrow", sans-serif'],
  serif: ['Serif', 'Georgia, "Times New Roman", serif'],
  mono: ['Typewriter', 'Consolas, "Courier New", monospace'],
  casual: ['Casual', '"Comic Sans MS", "Segoe Print", cursive'],
  script: ['Script', '"Segoe Script", "Brush Script MT", cursive'],
};

export const TEXT_DEFAULTS = {
  text: '', font: 'sans', bold: true, italic: false, align: 'center', color: '#ffffff', outline: 6, outline_color: '#000000',
};

const LONG_SIDE = 3000; // pixels: 700 DPI and more even across the whole insert
const LINE = 1.15;

const linesOf = (spec) => spec.text.replace(/\r/g, '').split('\n').map((l) => l.trimEnd());
const fontOf = (spec, px) => `${spec.italic ? 'italic ' : ''}${spec.bold ? 700 : 400} ${px}px ${(FONTS[spec.font] || FONTS.sans)[1]}`;

export const textName = (spec) => (linesOf(spec).find((l) => l.trim()) || 'Text').trim().slice(0, 40);

/**
 * Draw `spec` on a new canvas, cropped to its ink. Returns { canvas, px } (px: the font size used), or
 * null when there's nothing to see.
 */
export function drawText(spec, longSide = LONG_SIDE) {
  const lines = linesOf(spec);
  const probe = document.createElement('canvas').getContext('2d');
  const outline = Math.max(0, Math.min(25, spec.outline || 0)) / 100; // of the font size
  const measure = (px) => {
    probe.font = fontOf(spec, px);
    probe.textAlign = 'left';
    const m = lines.map((l) => probe.measureText(l));
    const widest = Math.max(...m.map((x) => x.width));
    const at = m.map((x) => (spec.align === 'left' ? 0 : spec.align === 'right' ? widest - x.width : (widest - x.width) / 2));
    let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
    m.forEach((x, i) => {
      if (!lines[i].trim()) return;
      const y = i * LINE * px;
      x0 = Math.min(x0, at[i] - x.actualBoundingBoxLeft);
      x1 = Math.max(x1, at[i] + x.actualBoundingBoxRight);
      y0 = Math.min(y0, y - x.actualBoundingBoxAscent);
      y1 = Math.max(y1, y + x.actualBoundingBoxDescent);
    });
    const pad = outline * px + 2;
    return { at, x: x0 - pad, y: y0 - pad, w: x1 - x0 + 2 * pad, h: y1 - y0 + 2 * pad };
  };
  const trial = measure(100);
  if (!(trial.w > 0) || !Number.isFinite(trial.w)) return null;
  const px = Math.max(4, Math.min(1200, (100 * longSide) / Math.max(trial.w, trial.h)));
  const b = measure(px);
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.ceil(b.w));
  canvas.height = Math.max(1, Math.ceil(b.h));
  const ctx = canvas.getContext('2d');
  ctx.font = fontOf(spec, px);
  ctx.lineJoin = 'round';
  ctx.lineWidth = 2 * outline * px;
  ctx.strokeStyle = spec.outline_color;
  ctx.fillStyle = spec.color;
  const each = (fn) => lines.forEach((l, i) => fn(l, b.at[i] - b.x, i * LINE * px - b.y));
  if (outline > 0) each((l, x, y) => ctx.strokeText(l, x, y));
  each((l, x, y) => ctx.fillText(l, x, y));
  return { canvas, px };
}

const row = (label, control) => `<label class="row">${label} ${control}</label>`;

/** Ask for the wording and look of a text layer. Resolves with the new spec, or null. */
export async function askText(ask, start) {
  const spec = { ...TEXT_DEFAULTS, ...start };
  const answer = ask(start ? 'Edit text' : 'Add text', `
    <textarea class="text-field" id="txText" rows="3" placeholder="Type your text" spellcheck="false"></textarea>
    <canvas class="text-preview" id="txPreview" width="960" height="280"></canvas>
    ${row('Font', `<select id="txFont">${Object.entries(FONTS).map(([k, [n]]) => `<option value="${k}">${n}</option>`).join('')}</select>`)}
    ${row('Lines', '<select id="txAlign"><option value="left">Left</option><option value="center">Centred</option><option value="right">Right</option></select>')}
    <div class="row">Style <span class="inline"><label class="check"><input type="checkbox" id="txBold"> Bold</label><label class="check"><input type="checkbox" id="txItalic"> Italic</label></span></div>
    ${row('Colour', '<input type="color" id="txColor">')}
    <div class="slider-row">Outline <input type="range" id="txOutline" min="0" max="20" title="Outline thickness"><input type="color" id="txOutlineColor" title="Outline colour"></div>`,
  [['cancel', 'Cancel'], ['ok', start ? 'Apply' : 'Add', 'primary']]);
  const $ = (id) => document.getElementById(id);
  const el = {
    text: $('txText'), font: $('txFont'), align: $('txAlign'), bold: $('txBold'), italic: $('txItalic'), color: $('txColor'),
    outline: $('txOutline'), outline_color: $('txOutlineColor'),
  };
  for (const [k, e] of Object.entries(el)) if (e.type === 'checkbox') e.checked = spec[k]; else e.value = spec[k];
  const read = () => {
    for (const [k, e] of Object.entries(el)) spec[k] = e.type === 'checkbox' ? e.checked : e.type === 'range' ? +e.value : e.value;
    return spec;
  };
  const cv = $('txPreview'), add = document.querySelector('#modalButtons .primary');
  const show = () => {
    const ctx = cv.getContext('2d'), made = drawText(read(), 900);
    ctx.clearRect(0, 0, cv.width, cv.height);
    add.disabled = !made;
    if (!made) return;
    const k = Math.min((cv.width - 20) / made.canvas.width, (cv.height - 20) / made.canvas.height, 1);
    const w = made.canvas.width * k, h = made.canvas.height * k;
    ctx.drawImage(made.canvas, (cv.width - w) / 2, (cv.height - h) / 2, w, h);
  };
  for (const e of Object.values(el)) e.addEventListener('input', show);
  show();
  el.text.focus();
  el.text.select();
  if ((await answer) !== 'ok') return null;
  read();
  return spec.text.trim() ? spec : null;
}
