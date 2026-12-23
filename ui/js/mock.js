// The mock iPod parts drawn in the preview: the screen's menu, the click wheel and centre button,
// and for the clear look the metal frame, logic board and shell. All in face millimetres.

import { circlePath, rrPath, offsetRR } from './geo.js';

export const LOOKS = { clear: 'Clear (see-through)', solid: 'Solid' };
export const WHEEL_COLORS = {
  // wheel, centre button, rim, labels
  white: ['#e9e9eb', '#f6f6f7', '#b9b9be', '#8d8d93'],
  black: ['#151517', '#1d1d20', '#3a3a3f', '#f2f2f2'],
};

function grad(ctx, x0, y0, x1, y1, stops) {
  const g = ctx.createLinearGradient(x0, y0, x1, y1);
  for (const [at, c] of stops) g.addColorStop(at, c);
  return g;
}

/** `T` draws text in mm at a constant quality: T.text(rect, text, sizeMm, color, align, bold). */
export function drawMockMenu(ctx, T, lcd) {
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(lcd.x, lcd.y, lcd.w, lcd.h);
  const headH = lcd.h * 0.115;
  ctx.fillStyle = grad(ctx, lcd.x, lcd.y, lcd.x, lcd.y + headH, [[0, '#f4f5f7'], [1, '#c9ccd2']]);
  ctx.fillRect(lcd.x, lcd.y, lcd.w, headH);
  T.text({ x: lcd.x, y: lcd.y, w: lcd.w, h: headH }, 'iPod', headH * 0.55, '#111111', 'center', true);
  const bw = lcd.w * 0.07, bh = headH * 0.45;
  const bx = lcd.x + lcd.w - bw - lcd.w * 0.03, by = lcd.y + (headH - bh) / 2;
  ctx.fillStyle = '#7ccf5a';
  ctx.strokeStyle = '#555555';
  ctx.lineWidth = bh * 0.12;
  ctx.fillRect(bx, by, bw, bh);
  ctx.strokeRect(bx, by, bw, bh);

  const items = ['Music', 'Videos', 'Photos', 'Podcasts', 'Extras', 'Settings', 'Shuffle Songs'];
  const rowH = (lcd.h - headH) / items.length;
  items.forEach((label, i) => {
    const r = { x: lcd.x, y: lcd.y + headH + i * rowH, w: lcd.w, h: rowH };
    let color = '#111111';
    if (i === 0) {
      ctx.fillStyle = grad(ctx, r.x, r.y, r.x, r.y + r.h, [[0, '#5ba4f0'], [1, '#1f6fd1']]);
      ctx.fillRect(r.x, r.y, r.w, r.h);
      color = '#ffffff';
    }
    const pad = lcd.w * 0.035;
    const inner = { x: r.x + pad, y: r.y, w: r.w - 2 * pad, h: r.h };
    T.text(inner, label, rowH * 0.52, color, 'left', true);
    if (i < items.length - 1) T.text(inner, '›', rowH * 0.62, color, 'right', true);
  });
}

/** The metal mid-frame's opening below the screen, where the logic board shows. */
export function frameOpening(g) {
  return { x: g.lower_side, y: g.lower_top, w: g.face_w - 2 * g.lower_side, h: g.lower_bottom - g.lower_top, r: g.lower_r, rt: 0 };
}

/** Stylised metal mid-frame with the logic board, chips and click-wheel flex in its opening. */
export function drawInternals(ctx, g, px) {
  const outer = { x: 0, y: 0, w: g.face_w, h: g.face_h, r: g.face_r };
  const face = rrPath(outer);
  const opening = rrPath(frameOpening(g));
  ctx.save();
  ctx.clip(face);
  ctx.fillStyle = '#2b2e33';
  ctx.fill(face);
  const frame = rrPath(offsetRR(outer, -1.2));
  rrPath(frameOpening(g), frame);
  ctx.fillStyle = grad(ctx, 0, 0, g.face_w, 0, [[0, '#61676f'], [0.5, '#858b93'], [1, '#61676f']]);
  ctx.fill(frame, 'evenodd');
  ctx.strokeStyle = '#3c4046';
  ctx.lineWidth = px;
  ctx.stroke(opening);
  ctx.clip(opening); // board details only show through the opening
  ctx.fillStyle = '#363a40';
  for (const [x, y, w, h] of [[5, 50, 12, 7], [44, 52, 11, 8], [4, 92, 15, 6], [40, 94, 14, 5], [23, 97, 14, 4], [6, 70, 5, 14], [51, 72, 5, 12]]) {
    ctx.fill(rrPath({ x, y, w, h, r: 0.6 }));
  }
  ctx.fillStyle = '#9a5a2c'; // orange click-wheel flex along the left side
  ctx.fill(rrPath({ x: 2.2, y: 55, w: 5.5, h: 26, r: 0.8 }));
  ctx.strokeStyle = 'rgba(255,255,255,0.07)';
  ctx.lineWidth = 0.25;
  ctx.beginPath();
  for (let x = 4; x < g.face_w; x += 6) { // faint board traces
    ctx.moveTo(x, 47);
    ctx.lineTo(x + 3, g.face_h - 3);
  }
  ctx.stroke();
  ctx.restore();
}

/** Translucent shell drawn over everything: gloss, thick clear walls and a bright edge. */
export function drawClearShell(ctx, g, px) {
  const outer = { x: 0, y: 0, w: g.face_w, h: g.face_h, r: g.face_r };
  const face = rrPath(outer);
  const innerRR = offsetRR(outer, -1.2);
  ctx.save();
  ctx.fillStyle = grad(ctx, 0, 0, g.face_w, g.face_h, [[0, 'rgba(255,255,255,0.18)'], [0.45, 'rgba(255,255,255,0.03)'], [1, 'rgba(255,255,255,0.12)']]);
  ctx.fill(face);
  const wall = rrPath(outer);
  rrPath(innerRR, wall);
  ctx.fillStyle = 'rgba(220,232,245,0.27)';
  ctx.fill(wall, 'evenodd');
  ctx.save();
  ctx.clip(face);
  ctx.fillStyle = 'rgba(255,255,255,0.055)';
  ctx.beginPath();
  ctx.moveTo(g.face_w * 0.62, 0);
  ctx.lineTo(g.face_w * 0.78, 0);
  ctx.lineTo(g.face_w * 0.38, g.face_h);
  ctx.lineTo(g.face_w * 0.22, g.face_h);
  ctx.closePath();
  ctx.fill();
  ctx.restore();
  ctx.lineWidth = 1.4 * px;
  ctx.strokeStyle = 'rgba(225,235,245,0.78)';
  ctx.stroke(face);
  ctx.lineWidth = px;
  ctx.strokeStyle = 'rgba(225,235,245,0.35)';
  ctx.stroke(rrPath(innerRR));
  ctx.restore();
}

function tri(ctx, x, y, w, h, right) {
  ctx.beginPath();
  if (right) { ctx.moveTo(x, y - h / 2); ctx.lineTo(x + w, y); ctx.lineTo(x, y + h / 2); }
  else { ctx.moveTo(x + w, y - h / 2); ctx.lineTo(x, y); ctx.lineTo(x + w, y + h / 2); }
  ctx.closePath();
  ctx.fill();
}

/**
 * What shows once assembled: the LCD, the click wheel and centre button (with their printed pieces on).
 * `paintPieceAtHome(key)` paints the wheel ring / button piece's own art where it sits on the iPod.
 */
export function drawMockParts(ctx, T, g, s, wheelColor, px, paintPieceAtHome) {
  ctx.save();
  const win = s.screen || { x: g.screen_x, y: g.screen_y, w: g.screen_w, h: g.screen_h, r: g.screen_r };
  const screen = rrPath(win);
  ctx.clip(screen);
  ctx.fillStyle = '#0b0b0c';
  ctx.fill(screen);
  drawMockMenu(ctx, T, { x: g.lcd_x, y: g.lcd_y, w: g.lcd_w, h: g.lcd_h });
  ctx.restore();

  const [wheelC, buttonC, rimC, ink] = WHEEL_COLORS[wheelColor] || WHEEL_COLORS.white;
  const cx = g.wheel_cx, cy = g.wheel_cy;
  ctx.save();
  if (s.wheel) {
    ctx.fillStyle = '#0b0b0c';
    ctx.fill(circlePath(s.wheel));
  }
  ctx.fillStyle = wheelC;
  ctx.fill(circlePath({ cx, cy, d: g.wheel_outer_d }));
  if (s.wheel_piece_home) paintPieceAtHome('wheel');
  const button = circlePath({ cx, cy, d: g.button_d });
  ctx.fillStyle = buttonC;
  ctx.fill(button);
  ctx.strokeStyle = rimC;
  ctx.lineWidth = px;
  if (s.button_home) paintPieceAtHome('button');
  ctx.stroke(button);
  if (s.wheel_piece_home) { // a printed wheel ring covers the wheel's own labels
    ctx.restore();
    return;
  }
  const ring = (g.wheel_outer_d / 2 + g.button_d / 2) / 2;
  const size = Math.max(0.5, ((g.wheel_outer_d - g.button_d) / 2) * 0.16);
  T.text({ x: cx - 10, y: cy - ring - size, w: 20, h: 2 * size }, 'MENU', size, ink, 'center', true);
  ctx.fillStyle = ink;
  const w = size * 0.7, h = size * 0.95, bar = size * 0.16;
  let x = cx + ring - w; // next  >>|
  tri(ctx, x - w, cy, w, h, true);
  tri(ctx, x, cy, w, h, true);
  ctx.fillRect(x + w, cy - h / 2, bar, h);
  x = cx - ring - w; // prev  |<<
  ctx.fillRect(x - bar, cy - h / 2, bar, h);
  tri(ctx, x, cy, w, h, false);
  tri(ctx, x + w, cy, w, h, false);
  const y = cy + ring; // play/pause  >||
  tri(ctx, cx - w - bar, y, w, h, true);
  ctx.fillRect(cx + bar * 0.5, y - h / 2, bar, h);
  ctx.fillRect(cx + bar * 2.2, y - h / 2, bar, h);
  ctx.restore();
}
