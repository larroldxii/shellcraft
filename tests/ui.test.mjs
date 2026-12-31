// Checks the preview's own maths against the same numbers as the engine and the Android app.
//   node --test tests/ui.test.mjs
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import test from 'node:test';
import { adjustPixels, isAdjusted } from '../ui/js/adjust.js';
import { halfExtent, snapTo } from '../ui/js/geo.js';

const read = (p) => readFileSync(new URL(p, import.meta.url), 'utf8');
const shared = JSON.parse(read('./reference/shared.json'));
const near = (a, b, what) => assert.ok(a === b || Math.abs(a - b) < 1e-9, `${what}: ${a} instead of ${b}`);

test('adjustments', () => {
  for (const c of shared.adjust) {
    const px = new Uint8ClampedArray([...c.in, 77]);
    adjustPixels(px, c.adjust);
    c.out.forEach((v, i) => assert.ok(Math.abs(px[i] - v) <= 1, `${JSON.stringify(c)}: got ${px}`));
    assert.equal(px[3], 77);
  }
  assert.ok(!isAdjusted(undefined) && !isAdjusted({ brightness: 0, contrast: 0, saturation: 0 }) && isAdjusted({ contrast: 1 }));
});

test('snapping', () => {
  for (const c of shared.snap) {
    const s = snapTo({ x: c.centre[0], y: c.centre[1] }, { x: c.half[0], y: c.half[1] }, c.lines, c.tol);
    [s.cx, s.cy, s.x, s.y].forEach((v, i) => near(v, c.out[i], JSON.stringify(c)));
  }
  const h = halfExtent({ width: 100, height: 50 }, { scale: 0.2, rotation: 90 });
  near(h.x, 5, 'turned width');
  near(h.y, 10, 'turned height');
});

test('every imported name is exported', () => {
  const src = Object.fromEntries(readdirSync(new URL('../ui/js', import.meta.url)).map((f) => [f, read(`../ui/js/${f}`)]));
  const has = (f, name) => new RegExp(`export (async )?(function|const|let|class) ${name}\\b`).test(src[f]);
  for (const [f, s] of Object.entries(src)) {
    for (const [, names, from] of s.matchAll(/import \{([^}]*)\} from '\.\/([\w.]+)'/g)) {
      for (const n of names.split(',').map((x) => x.trim()).filter(Boolean)) assert.ok(has(from, n), `${f} imports ${n} from ${from}`);
    }
  }
});

test('every element the page looks up exists', () => {
  const html = read('../ui/index.html'), app = read('../ui/js/app.js');
  const made = [...(app + read('../ui/js/text.js') + read('../ui/js/cutout.js')).matchAll(/id="(\w+)"/g)].map((m) => m[1]);
  const ids = new Set([...html.matchAll(/id="([\w-]+)"/g)].map((m) => m[1]).concat(made));
  for (const [, id] of app.matchAll(/\$\('(\w+)'\)/g)) assert.ok(ids.has(id), `no element called ${id}`);
});

test('both apps have the same version', () => {
  const first = (p, re) => read(p).match(re)?.[1];
  const v = first('../app/tauri.conf.json', /"version": "([^"]+)"/);
  assert.match(v, /^\d+\.\d+\.\d+$/);
  assert.equal(first('../app/Cargo.toml', /^version = "([^"]+)"/m), v);
  assert.equal(first('../core/Cargo.toml', /^version = "([^"]+)"/m), v);
  assert.equal(first('../android/app/build.gradle.kts', /val version = "([^"]+)"/), v);
});
