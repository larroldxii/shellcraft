// Geometry helpers for the preview: paths from the cut shapes (which come from the Rust engine),
// and the fit / placement maths. Everything is in millimetres on the iPod's face, y down.

export const MM_PER_INCH = 25.4;

export function offsetRR(r, d) {
  const w = Math.max(0, r.w + 2 * d);
  const h = Math.max(0, r.h + 2 * d);
  const clamp = (rad) => Math.max(0, Math.min(rad + d, w / 2, h / 2));
  return { x: r.x - d, y: r.y - d, w, h, r: clamp(r.r || 0), rt: r.rt == null ? null : clamp(r.rt) };
}

export const offsetC = (c, d) => ({ cx: c.cx, cy: c.cy, d: Math.max(0, c.d + 2 * d) });
export const offsetRing = (r, d) => ({ cx: r.cx, cy: r.cy, d: Math.max(0, r.d + 2 * d), hole_d: Math.max(0, r.hole_d - 2 * d) });
export const circleBox = (c) => ({ x: c.cx - c.d / 2, y: c.cy - c.d / 2, w: c.d, h: c.d });

export function rrPath(r, p = new Path2D()) {
  const lim = Math.max(0, Math.min(r.w / 2, r.h / 2));
  const rt = Math.min(Math.max(r.rt == null ? r.r || 0 : r.rt, 0), lim);
  const rb = Math.min(Math.max(r.r || 0, 0), lim);
  const x0 = r.x, y0 = r.y, x1 = r.x + r.w, y1 = r.y + r.h;
  p.moveTo(x0 + rt, y0);
  p.lineTo(x1 - rt, y0);
  if (rt > 0) p.arcTo(x1, y0, x1, y0 + rt, rt);
  p.lineTo(x1, y1 - rb);
  if (rb > 0) p.arcTo(x1, y1, x1 - rb, y1, rb);
  p.lineTo(x0 + rb, y1);
  if (rb > 0) p.arcTo(x0, y1, x0, y1 - rb, rb);
  p.lineTo(x0, y0 + rt);
  if (rt > 0) p.arcTo(x0, y0, x0 + rt, y0, rt);
  p.closePath();
  return p;
}

export function circlePath(c, p = new Path2D()) {
  const r = c.d / 2;
  if (r <= 0) return p;
  p.moveTo(c.cx + r, c.cy);
  p.arc(c.cx, c.cy, r, 0, Math.PI * 2);
  p.closePath();
  return p;
}

export function ringPath(r, p = new Path2D()) {
  circlePath({ cx: r.cx, cy: r.cy, d: r.d }, p);
  if (r.hole_d > 0) circlePath({ cx: r.cx, cy: r.cy, d: r.hole_d }, p);
  return p;
}

/** The printed insert: outline grown by bleed, minus the holes shrunk by bleed (fill even-odd). */
export function insertPath(s, bleed, p = new Path2D()) {
  rrPath(offsetRR(s.outline, bleed), p);
  if (s.screen) rrPath(offsetRR(s.screen, -bleed), p);
  if (s.wheel) circlePath(offsetC(s.wheel, -bleed), p);
  return p;
}

/** Area that gets printed but cut away (between the cut lines and the bleed edge), even-odd. */
export function bleedBandPath(s, bleed) {
  const p = insertPath(s, bleed);
  insertPath(s, 0, p);
  if (s.button) {
    circlePath(offsetC(s.button, bleed), p);
    circlePath(s.button, p);
  }
  if (s.wheel_piece) {
    ringPath(offsetRing(s.wheel_piece, bleed), p);
    ringPath(s.wheel_piece, p);
  }
  return p;
}

export function cutLinesPath(s, buttonInHole) {
  const p = rrPath(s.outline);
  if (s.screen) rrPath(s.screen, p);
  if (s.wheel) {
    circlePath(s.wheel, p);
    if (!buttonInHole) {
      const arm = Math.min(1.5, s.wheel.d / 8);
      p.moveTo(s.wheel.cx - arm, s.wheel.cy); p.lineTo(s.wheel.cx + arm, s.wheel.cy);
      p.moveTo(s.wheel.cx, s.wheel.cy - arm); p.lineTo(s.wheel.cx, s.wheel.cy + arm);
    }
  }
  if (s.button) circlePath(s.button, p);
  if (s.wheel_piece) {
    circlePath({ cx: s.wheel_piece.cx, cy: s.wheel_piece.cy, d: s.wheel_piece.d }, p);
    if (s.wheel_piece.hole_d > 0) circlePath({ cx: s.wheel_piece.cx, cy: s.wheel_piece.cy, d: s.wheel_piece.hole_d }, p);
  }
  return p;
}

// ---------------------------------------------------------------- layers

/** Image pixels (origin at the image centre) -> face mm. */
export function layerMatrix(pl) {
  return new DOMMatrix()
    .translate(pl.cx, pl.cy)
    .rotate(pl.rotation)
    .scale(pl.scale * (pl.flip_h ? -1 : 1), pl.scale * (pl.flip_v ? -1 : 1));
}

export const printDpi = (scale) => (scale > 0 ? MM_PER_INCH / scale : 0);

export function normalizeAngle(a) {
  a = ((((a + 180) % 360) + 360) % 360) - 180;
  return a === -180 ? 180 : a;
}

/** mm-per-pixel that makes the (rotated) image cover or fit inside a box. */
export function fitScale(w, h, rotation, boxW, boxH, mode) {
  const t = (rotation * Math.PI) / 180;
  const c = Math.abs(Math.cos(t)), s = Math.abs(Math.sin(t));
  if (mode === 'cover') return Math.max((boxW * c + boxH * s) / w, (boxW * s + boxH * c) / h);
  return Math.min(boxW / (w * c + h * s), boxH / (w * s + h * c));
}

/** Area (face mm, incl. bleed) a layer on piece `key` fills when fitted: the piece at its home spot. */
export function pieceArea(doc, shapes, key) {
  const g = doc.geometry, b = doc.options.bleed;
  if (key === 'button') return circleBox({ cx: g.wheel_cx, cy: g.wheel_cy, d: g.button_piece_d + 2 * b });
  if (key === 'wheel') return circleBox({ cx: g.wheel_cx, cy: g.wheel_cy, d: g.wheel_piece_d + 2 * b });
  return offsetRR(shapes.outline, b);
}

export function fitPlacement(img, pl, box, mode) {
  return { ...pl, scale: fitScale(img.width, img.height, pl.rotation, box.w, box.h, mode), cx: box.x + box.w / 2, cy: box.y + box.h / 2 };
}

/** An extra image dropped onto a piece at a sticker-like size (a fraction of the piece's width). */
export function stickerPlacement(img, box, at, frac = 0.45) {
  return {
    cx: at ? at.x : box.x + box.w / 2,
    cy: at ? at.y : box.y + box.h / 2,
    scale: (box.w * frac) / Math.max(img.width, img.height),
    rotation: 0, flip_h: false, flip_v: false,
  };
}

// ---------------------------------------------------------------- snapping

/** Half the width and height a placed picture takes up, its rotation included. */
export function halfExtent(img, pl) {
  const t = (pl.rotation * Math.PI) / 180, c = Math.abs(Math.cos(t)), s = Math.abs(Math.sin(t));
  return { x: ((img.width * c + img.height * s) * pl.scale) / 2, y: ((img.width * s + img.height * c) * pl.scale) / 2 };
}

/** Lines a picture on piece `key` snaps to while it's dragged: its centre to `mid`, its sides to `edge`. */
export function snapLines(doc, shapes, key) {
  const x = { mid: [], edge: [] }, y = { mid: [], edge: [] };
  const box = (b, mid = true) => {
    if (mid) { x.mid.push(b.x + b.w / 2); y.mid.push(b.y + b.h / 2); }
    x.edge.push(b.x, b.x + b.w);
    y.edge.push(b.y, b.y + b.h);
  };
  const bleed = doc.options.bleed;
  box(pieceArea(doc, shapes, key));
  if (key === 'panel') {
    if (bleed > 0) box(shapes.outline, false);
    if (shapes.screen) box(shapes.screen);
    if (shapes.wheel) box(circleBox(shapes.wheel));
  } else if (bleed > 0) {
    box(circleBox(key === 'wheel' ? shapes.wheel_piece_home : shapes.button_home), false);
  }
  return { x, y };
}

function snapAxis(c, half, lines, tol) {
  let best = null;
  const consider = (at, own) => {
    const d = at - own;
    if (Math.abs(d) <= tol && (!best || Math.abs(d) < Math.abs(best.d) - 1e-9)) best = { d, at };
  };
  for (const at of lines.mid) consider(at, c);
  for (const at of lines.edge) { consider(at, c - half); consider(at, c + half); }
  return best;
}

/** Nudge a picture's centre onto the nearest lines within `tol` mm. `x` / `y` are the lines it met, or null. */
export function snapTo(centre, half, lines, tol) {
  const sx = snapAxis(centre.x, half.x, lines.x, tol), sy = snapAxis(centre.y, half.y, lines.y, tol);
  return { cx: centre.x + (sx ? sx.d : 0), cy: centre.y + (sy ? sy.d : 0), x: sx ? sx.at : null, y: sy ? sy.at : null };
}
