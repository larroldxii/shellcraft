// Picture adjustments: brightness, contrast and saturation, each -100..100 (saturation -100 is black
// and white). The exports use the same numbers: `Adjust` in core/src/doc.rs.

const LUMA = [0.2126, 0.7152, 0.0722];
const factor = (v) => 1 + Math.max(-100, Math.min(100, v || 0)) / 100;

export const isAdjusted = (a) => !!a && !!(a.brightness || a.contrast || a.saturation);
export const adjustKey = (a) => (isAdjusted(a) ? `${a.brightness}/${a.contrast}/${a.saturation}` : '');

/** Rows for red, green and blue: three factors and an offset, for values 0..255. */
export function adjustMatrix(a) {
  const gain = factor(a.brightness), k = factor(a.contrast), sat = factor(a.saturation);
  return [0, 1, 2].map((r) => [
    ...LUMA.map((l, c) => k * gain * (l * (1 - sat) + (r === c ? sat : 0))),
    127.5 * (1 - k),
  ]);
}

/** Adjust straight RGBA pixels in place (a Uint8ClampedArray, which rounds and clamps by itself). */
export function adjustPixels(px, a) {
  const [[a0, a1, a2, a3], [b0, b1, b2, b3], [c0, c1, c2, c3]] = adjustMatrix(a);
  for (let i = 0; i < px.length; i += 4) {
    const r = px[i], g = px[i + 1], b = px[i + 2];
    px[i] = a0 * r + a1 * g + a2 * b + a3;
    px[i + 1] = b0 * r + b1 * g + b2 * b + b3;
    px[i + 2] = c0 * r + c1 * g + c2 * b + c3;
  }
}
