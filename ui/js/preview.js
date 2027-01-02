// The preview: the iPod with the design on it, and direct editing of the selected layer.
//
// Mouse: click a picture to select it, drag to move, scroll to zoom it (Shift = fine), Ctrl+scroll to
// rotate, double-click to fill. Alt+scroll (or scroll with nothing selected) zooms the view; drag with
// the middle button, or hold Space, to pan it. A dragged picture snaps to lines (hold Alt to stop it).
// Touch: one finger moves the selected picture, two fingers move, zoom and rotate it together.

import { S, adjustedBitmap, currentLayer, layers } from './state.js';

/** The selected layer, if it can be seen: a hidden one isn't moved by hand. */
const shownLayer = () => { const l = currentLayer(); return l?.visible ? l : null; };
import {
  bleedBandPath, circlePath, cutLinesPath, insertPath, layerMatrix, normalizeAngle, offsetC, offsetRR, offsetRing,
  halfExtent, ringPath, rrPath, snapLines, snapTo,
} from './geo.js';
import { drawClearShell, drawInternals, drawMockParts } from './mock.js';

const MARGIN_MM = 6;
const SELECT = '#4cc2ff';
const SNAP_PX = 6; // how close (on screen) a dragged picture has to be to snap

export class Preview {
  constructor(canvas, hooks) {
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d');
    this.hooks = hooks; // { pieceActivated(key), layerPicked(i), changed(), commit(), dropFiles(files, key, at), dropLink(dataTransfer, key, at), fill() }
    this.zoom = 1;
    this.pan = { x: 0, y: 0 };
    this.view = { s: 1, tx: 0, ty: 0 };
    this.pointers = new Map();
    this.drag = null;
    this.gesture = null;
    this.space = false;
    this.queued = false;
    this.off = null; // scratch canvas for faded artwork

    new ResizeObserver(() => this.draw()).observe(canvas);
    canvas.addEventListener('pointerdown', (e) => this.onDown(e));
    canvas.addEventListener('pointermove', (e) => this.onMove(e));
    canvas.addEventListener('pointerup', (e) => this.onUp(e));
    canvas.addEventListener('pointercancel', (e) => this.onUp(e));
    canvas.addEventListener('wheel', (e) => this.onWheel(e), { passive: false });
    canvas.addEventListener('dblclick', (e) => this.onDbl(e));
    canvas.addEventListener('contextmenu', (e) => e.preventDefault());
    const stage = canvas.parentElement;
    stage.addEventListener('dragover', (e) => { e.preventDefault(); stage.classList.add('drop'); });
    stage.addEventListener('dragleave', () => stage.classList.remove('drop'));
    stage.addEventListener('drop', (e) => this.onDrop(e));
    window.addEventListener('keydown', (e) => { if (e.code === 'Space' && !isTyping(e)) this.space = true; });
    window.addEventListener('keyup', (e) => { if (e.code === 'Space') this.space = false; });
  }

  // ------------------------------------------------------------ view

  request() {
    if (this.queued) return;
    this.queued = true;
    requestAnimationFrame(() => { this.queued = false; this.draw(); });
  }

  /** Base fit of the face and everything printed, then the user's zoom and pan. */
  updateView() {
    const W = this.canvas.clientWidth, H = this.canvas.clientHeight;
    const g = S.doc.geometry, art = S.layout ? S.layout.art_bounds : { x: 0, y: 0, w: g.face_w, h: g.face_h };
    const left = Math.min(0, art.x) - MARGIN_MM, top = Math.min(0, art.y) - MARGIN_MM;
    const right = Math.max(g.face_w, art.x + art.w) + MARGIN_MM, bottom = Math.max(g.face_h, art.y + art.h) + MARGIN_MM;
    const cw = right - left, ch = bottom - top;
    const k = Math.min(W / cw, H / ch);
    const ox = (W - cw * k) / 2 - left * k, oy = (H - ch * k) / 2 - top * k;
    this.view = { s: k * this.zoom, tx: ox * this.zoom + this.pan.x, ty: oy * this.zoom + this.pan.y };
  }

  toMm(x, y) {
    const v = this.view;
    return { x: (x - v.tx) / v.s, y: (y - v.ty) / v.s };
  }

  local(e) {
    const r = this.canvas.getBoundingClientRect();
    return { x: e.clientX - r.left, y: e.clientY - r.top };
  }

  zoomBy(f, at) {
    const W = this.canvas.clientWidth, H = this.canvas.clientHeight;
    const p = at || { x: W / 2, y: H / 2 };
    const z = Math.min(12, Math.max(0.5, this.zoom * f));
    f = z / this.zoom;
    this.pan.x = p.x - f * (p.x - this.pan.x);
    this.pan.y = p.y - f * (p.y - this.pan.y);
    this.zoom = z;
    if (Math.abs(z - 1) < 1e-3) this.pan = { x: 0, y: 0 };
    this.hooks.viewChanged?.();
    this.request();
  }

  fitView() {
    this.zoom = 1;
    this.pan = { x: 0, y: 0 };
    this.hooks.viewChanged?.();
    this.request();
  }

  // ------------------------------------------------------------ hit tests

  /** Which piece is under `m`, and the matching point on the iPod (printed pieces map back home). */
  pieceAt(m) {
    const s = S.layout?.shapes;
    if (!s) return { key: 'panel', home: m };
    const inC = (c) => (m.x - c.cx) ** 2 + (m.y - c.cy) ** 2 <= (c.d / 2) ** 2;
    const inR = (r) => inC({ cx: r.cx, cy: r.cy, d: r.d }) && !inC({ cx: r.cx, cy: r.cy, d: r.hole_d });
    for (const [key, printed, home, test] of [['button', s.button, s.button_home, inC], ['wheel', s.wheel_piece, s.wheel_piece_home, inR]]) {
      if (printed && test(printed)) return { key, home: { x: m.x + home.cx - printed.cx, y: m.y + home.cy - printed.cy } };
      if (home && test(home)) return { key, home: m };
    }
    return { key: 'panel', home: m };
  }

  hitLayer(layer, p) {
    const img = S.images.get(layer.image);
    if (!img) return false;
    const inv = layerMatrix(layer.placement).inverse();
    const q = inv.transformPoint(new DOMPoint(p.x, p.y));
    const px = q.x + img.width / 2, py = q.y + img.height / 2;
    if (px < 0 || py < 0 || px >= img.width || py >= img.height) return false;
    const a = img.alpha;
    return a.data[Math.floor((py * a.h) / img.height) * a.w + Math.floor((px * a.w) / img.width)] > 16;
  }

  /** Top visible layer of piece `key` with a solid pixel at `home`. */
  layerAt(key, home) {
    const stack = layers(key);
    for (let i = stack.length - 1; i >= 0; i--) if (stack[i].visible && this.hitLayer(stack[i], home)) return i;
    return null;
  }

  // ------------------------------------------------------------ input

  onDown(e) {
    this.canvas.focus();
    try { this.canvas.setPointerCapture(e.pointerId); } catch { /* synthetic or already released */ }
    const p = this.local(e);
    this.pointers.set(e.pointerId, p);
    if (e.button === 1 || (e.button === 0 && this.space)) {
      this.drag = { pan: true, start: p, pan0: { ...this.pan } };
      this.canvas.style.cursor = 'grabbing';
      return;
    }
    if (e.button !== 0) return;
    if (this.pointers.size === 2) return this.startGesture();
    const m = this.toMm(p.x, p.y);
    const { key, home } = this.pieceAt(m);
    if (key !== S.active) this.hooks.pieceActivated(key);
    const hit = this.layerAt(key, home);
    if (hit !== null && hit !== S.selected[S.active]) this.hooks.layerPicked(hit);
    const layer = shownLayer();
    if (layer) {
      this.drag = { layer, start: m, cx: layer.placement.cx, cy: layer.placement.cy, moved: false };
      this.canvas.style.cursor = 'grabbing';
    } else if (e.pointerType !== 'mouse') {
      this.drag = { pan: true, start: p, pan0: { ...this.pan } };
    }
  }

  startGesture() {
    const [a, b] = [...this.pointers.values()];
    this.drag = null;
    this.snapped = null;
    const mid = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    const layer = shownLayer();
    this.gesture = {
      layer, d0: Math.hypot(b.x - a.x, b.y - a.y) || 1, a0: Math.atan2(b.y - a.y, b.x - a.x),
      mid0: this.toMm(mid.x, mid.y), midPx: mid, pl: layer ? { ...layer.placement } : null,
      zoom0: this.zoom, pan0: { ...this.pan },
    };
  }

  onMove(e) {
    if (!this.pointers.has(e.pointerId)) return;
    const p = this.local(e);
    this.pointers.set(e.pointerId, p);
    if (this.gesture && this.pointers.size >= 2) {
      const [a, b] = [...this.pointers.values()];
      const g = this.gesture;
      const f = Math.hypot(b.x - a.x, b.y - a.y) / g.d0;
      const da = ((Math.atan2(b.y - a.y, b.x - a.x) - g.a0) * 180) / Math.PI;
      const midPx = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
      if (g.layer) {
        const mid = this.toMm(midPx.x, midPx.y);
        const pl = g.layer.placement, t = (da * Math.PI) / 180;
        const vx = (g.pl.cx - g.mid0.x) * f, vy = (g.pl.cy - g.mid0.y) * f;
        pl.cx = mid.x + vx * Math.cos(t) - vy * Math.sin(t);
        pl.cy = mid.y + vx * Math.sin(t) + vy * Math.cos(t);
        pl.scale = g.pl.scale * f;
        pl.rotation = normalizeAngle(g.pl.rotation + da);
        this.hooks.changed();
      } else {
        this.zoom = g.zoom0;
        this.pan = { ...g.pan0 };
        this.zoomBy(f, g.midPx);
        this.pan.x += midPx.x - g.midPx.x;
        this.pan.y += midPx.y - g.midPx.y;
      }
      this.request();
      return;
    }
    const d = this.drag;
    if (!d) return;
    if (d.pan) {
      this.pan = { x: d.pan0.x + p.x - d.start.x, y: d.pan0.y + p.y - d.start.y };
      if (this.zoom === 1 && Math.hypot(this.pan.x, this.pan.y) > 0) this.zoom = 1.0001;
      this.hooks.viewChanged?.();
      this.request();
      return;
    }
    const m = this.toMm(p.x, p.y);
    const pl = d.layer.placement, img = S.images.get(d.layer.image);
    const to = { x: d.cx + m.x - d.start.x, y: d.cy + m.y - d.start.y };
    this.snapped = null;
    if (S.prefs.snap && !e.altKey && img) {
      const at = snapTo(to, halfExtent(img, pl), snapLines(S.doc, S.layout.shapes, S.active), SNAP_PX / this.view.s);
      to.x = at.cx;
      to.y = at.cy;
      this.snapped = at;
    }
    pl.cx = to.x;
    pl.cy = to.y;
    d.moved = true;
    this.hooks.changed();
  }

  onUp(e) {
    this.pointers.delete(e.pointerId);
    if (this.gesture) {
      if (this.pointers.size < 2) {
        if (this.gesture.layer) this.hooks.commit();
        this.gesture = null;
        this.drag = null;
      }
      return;
    }
    if (this.drag && !this.drag.pan && this.drag.moved) this.hooks.commit();
    this.drag = null;
    if (this.snapped) { this.snapped = null; this.request(); }
    this.canvas.style.cursor = '';
  }

  onWheel(e) {
    e.preventDefault();
    const unit = e.deltaMode === 1 ? 3 : e.deltaMode === 2 ? 0.1 : 100;
    const steps = -(e.deltaY || e.deltaX) / unit;
    if (!steps) return;
    const p = this.local(e);
    const layer = shownLayer();
    if (e.altKey || !layer) return this.zoomBy(1.15 ** steps, p);
    const { home } = this.pieceAt(this.toMm(p.x, p.y));
    const fine = e.shiftKey;
    const pl = layer.placement;
    if (e.ctrlKey) {
      pl.rotation = normalizeAngle(pl.rotation + steps * (fine ? 0.5 : 5));
    } else {
      const f = (fine ? 1.01 : 1.1) ** steps;
      pl.cx = home.x + (pl.cx - home.x) * f;
      pl.cy = home.y + (pl.cy - home.y) * f;
      pl.scale *= f;
    }
    this.hooks.changed();
    clearTimeout(this.wheelCommit);
    this.wheelCommit = setTimeout(() => this.hooks.commit(), 400);
  }

  onDbl(e) {
    if (e.pointerType === 'touch' || !shownLayer()) return;
    this.hooks.fill();
  }

  onDrop(e) {
    e.preventDefault();
    this.canvas.parentElement.classList.remove('drop');
    const dt = e.dataTransfer;
    if (!dt) return;
    const files = [...(dt.files || [])];
    const p = this.local(e);
    const { key, home } = this.pieceAt(this.toMm(p.x, p.y));
    if (files.length) this.hooks.dropFiles(files, key, home);
    else this.hooks.dropLink(dt, key, home); // a picture or link dragged from a browser
  }

  // ------------------------------------------------------------ drawing

  /** Text in mm, drawn in screen space so it stays sharp at any size. */
  textHelper(dpr) {
    const ctx = this.ctx, v = this.view;
    return {
      text: (r, str, size, color, align, bold) => {
        const m = ctx.getTransform();
        ctx.save();
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        const p = m.transformPoint(new DOMPoint(r.x, r.y));
        const k = v.s;
        const x = p.x / dpr, y = p.y / dpr, w = r.w * k, h = r.h * k;
        ctx.font = `${bold ? 700 : 400} ${size * k}px "Segoe UI", system-ui, sans-serif`;
        ctx.fillStyle = color;
        ctx.textBaseline = 'middle';
        ctx.textAlign = align;
        ctx.fillText(str, align === 'center' ? x + w / 2 : align === 'right' ? x + w : x, y + h / 2 + size * k * 0.04);
        ctx.restore();
      },
    };
  }

  /** Paint one piece's background and own layers into `region`, faded as one by "All artwork". */
  paintPiece(ctx, region, key, dx, dy) {
    const doc = S.doc;
    const stack = doc.stacks[key].filter((l) => l.visible);
    if (!doc.fill_background && !stack.length) return;
    const draw = (c) => {
      c.save();
      c.clip(region, 'evenodd');
      if (doc.fill_background) {
        c.fillStyle = doc.background;
        c.fill(region, 'evenodd');
      }
      c.translate(dx, dy);
      for (const l of stack) {
        const img = S.images.get(l.image);
        if (!img) continue;
        c.save();
        const m = layerMatrix(l.placement);
        c.transform(m.a, m.b, m.c, m.d, m.e, m.f);
        c.globalAlpha *= l.opacity;
        c.drawImage(adjustedBitmap(img, l.adjust), -img.width / 2, -img.height / 2, img.width, img.height);
        c.restore();
      }
      c.restore();
    };
    const op = doc.art_opacity;
    if (op >= 0.999) return draw(ctx);
    if (op <= 0.001) return;
    const cv = this.canvas;
    if (!this.off || this.off.width !== cv.width || this.off.height !== cv.height) this.off = new OffscreenCanvas(cv.width, cv.height);
    const oc = this.off.getContext('2d');
    oc.setTransform(1, 0, 0, 1, 0, 0);
    oc.clearRect(0, 0, cv.width, cv.height);
    oc.setTransform(ctx.getTransform());
    oc.imageSmoothingQuality = 'high';
    draw(oc);
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.globalAlpha = op;
    ctx.drawImage(this.off, 0, 0);
    ctx.restore();
  }

  paintPrint(ctx, s, bleed) {
    this.paintPiece(ctx, insertPath(s, bleed), 'panel', 0, 0);
    if (s.wheel_piece && s.wheel_piece_home) {
      const r = offsetRing(s.wheel_piece, bleed);
      this.paintPiece(ctx, ringPath(r), 'wheel', s.wheel_piece.cx - s.wheel_piece_home.cx, s.wheel_piece.cy - s.wheel_piece_home.cy);
    }
    if (s.button && s.button_home) {
      this.paintPiece(ctx, circlePath(offsetC(s.button, bleed)), 'button', s.button.cx - s.button_home.cx, s.button.cy - s.button_home.cy);
    }
  }

  draw() {
    const cv = this.canvas, ctx = this.ctx;
    const dpr = window.devicePixelRatio || 1;
    const W = cv.clientWidth, H = cv.clientHeight;
    if (cv.width !== Math.round(W * dpr) || cv.height !== Math.round(H * dpr)) {
      cv.width = Math.round(W * dpr);
      cv.height = Math.round(H * dpr);
    }
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.fillStyle = '#1b1d21';
    ctx.fillRect(0, 0, cv.width, cv.height);
    if (!S.doc || !S.layout) return;
    this.updateView();
    const v = this.view, P = S.prefs;
    ctx.setTransform(dpr * v.s, 0, 0, dpr * v.s, dpr * v.tx, dpr * v.ty);
    ctx.imageSmoothingEnabled = true;
    ctx.imageSmoothingQuality = 'high';
    const px = 1 / v.s; // one screen pixel, in mm
    const g = S.doc.geometry, s = S.layout.shapes;
    const clear = P.look === 'clear';
    const face = rrPath({ x: 0, y: 0, w: g.face_w, h: g.face_h, r: g.face_r });
    const T = this.textHelper(dpr);

    if (P.show_face) {
      if (clear) drawInternals(ctx, g, px);
      else { ctx.fillStyle = 'rgba(255,255,255,0.06)'; ctx.fill(face); }
    }
    const bleed = P.show_bleed ? S.doc.options.bleed : 0;
    this.paintPrint(ctx, s, bleed);
    if (bleed > 0) {
      ctx.fillStyle = 'rgba(20,22,24,0.59)';
      ctx.fill(bleedBandPath(s, bleed), 'evenodd');
    }
    if (P.show_parts) {
      drawMockParts(ctx, T, g, s, P.wheel_color, px, (key) => {
        if (key === 'wheel') this.paintPiece(ctx, ringPath(s.wheel_piece_home), 'wheel', 0, 0);
        else this.paintPiece(ctx, circlePath(s.button_home), 'button', 0, 0);
      });
    }
    if (P.show_face) {
      if (clear) drawClearShell(ctx, g, px);
      else {
        ctx.save();
        ctx.setLineDash([6 * px, 4 * px]);
        ctx.strokeStyle = 'rgba(200,205,210,0.67)';
        ctx.lineWidth = 1.2 * px;
        ctx.stroke(face);
        ctx.restore();
      }
    }
    if (P.show_guides) {
      ctx.strokeStyle = P.print.guide_color;
      ctx.lineWidth = 1.4 * px;
      ctx.lineJoin = 'round';
      ctx.stroke(cutLinesPath(s, S.layout.button_in_hole));
    }
    this.drawActivePiece(ctx, s, px);

    const layer = currentLayer();
    const img = layer && S.images.get(layer.image);
    if (layer && layer.visible && img) { // dashed box around the selected layer
      const m = layerMatrix(layer.placement);
      const w = img.width / 2, h = img.height / 2;
      const pts = [[-w, -h], [w, -h], [w, h], [-w, h]].map(([x, y]) => m.transformPoint(new DOMPoint(x, y)));
      ctx.save();
      ctx.beginPath();
      pts.forEach((p, i) => (i ? ctx.lineTo(p.x, p.y) : ctx.moveTo(p.x, p.y)));
      ctx.closePath();
      ctx.lineWidth = 1.2 * px;
      ctx.strokeStyle = 'rgba(0,0,0,0.63)';
      ctx.stroke();
      ctx.setLineDash([5 * px, 4 * px]);
      ctx.strokeStyle = SELECT;
      ctx.stroke();
      ctx.restore();
    }
    if (this.snapped) { // the lines the dragged picture snapped to
      ctx.beginPath();
      const { x, y } = this.snapped;
      if (x !== null) { ctx.moveTo(x, -MARGIN_MM); ctx.lineTo(x, g.face_h + MARGIN_MM); }
      if (y !== null) { ctx.moveTo(-MARGIN_MM, y); ctx.lineTo(g.face_w + MARGIN_MM, y); }
      ctx.lineWidth = px;
      ctx.strokeStyle = '#ff9f43';
      ctx.stroke();
    }
  }

  /** Glow around the piece whose layers are being edited (its spot on the iPod and its printed copy). */
  drawActivePiece(ctx, s, px) {
    const paths = [];
    if (S.active === 'wheel') for (const r of [s.wheel_piece_home, s.wheel_piece]) { if (r) paths.push(ringPath(r)); }
    if (S.active === 'button') for (const c of [s.button_home, s.button]) { if (c) paths.push(circlePath(c)); }
    ctx.save();
    for (const p of paths) {
      ctx.lineWidth = 6 * px;
      ctx.strokeStyle = 'rgba(76,194,255,0.35)';
      ctx.stroke(p);
      ctx.lineWidth = 1.6 * px;
      ctx.strokeStyle = SELECT;
      ctx.stroke(p);
    }
    ctx.restore();
  }
}

export const isTyping = (e) => {
  const t = e.target;
  return t && (t.tagName === 'INPUT' || t.tagName === 'SELECT' || t.tagName === 'TEXTAREA' || t.isContentEditable);
};

/** Whether the keys go into words or a number, where Ctrl+Z and Delete belong to the text. */
export const typesText = (e) => isTyping(e) && e.target.tagName !== 'SELECT' && !/^(range|checkbox|radio|color|button|file)$/.test(e.target.type);

export { offsetRR };
