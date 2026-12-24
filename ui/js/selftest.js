// Self-test: run when the app starts with SHELLCRAFT_SELFTEST=<folder> (holding photo.jpg and sticker.png).
// Drives the page the way a person would - controls, pointer events on the preview, exports, saving
// and reopening, pictures from web links - and logs PASS / FAIL lines through the `log` command. Writes its files into
// <folder>/out. The link checks need the internet (their test pictures are in the GitHub repo).

import { S, canon, commit, currentLayer, invoke, isDirty } from './state.js';
import { fitPlacement, pieceArea } from './geo.js';
import { cutoutState } from './cutout.js';

export async function run(dir, api) {
  const sep = dir.includes('\\') ? '\\' : '/';
  const out = `${dir}${sep}out`;
  S.testOut = out;
  let pass = 0, fail = 0;
  const log = (msg) => invoke('log', { msg });
  const ok = (cond, what, detail = '') => {
    if (cond) pass++; else fail++;
    log(`${cond ? 'PASS' : 'FAIL'} ${what}${detail ? ` (${detail})` : ''}`);
  };
  const near = (a, b, eps = 1e-6) => Math.abs(a - b) <= eps * Math.max(1, Math.abs(a), Math.abs(b));
  const $ = (id) => document.getElementById(id);
  const fire = (el, type = 'change') => el.dispatchEvent(new Event(type, { bubbles: true }));
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));

  try {
    // ---- adding pictures
    const photo = await api.addImagePath(`${dir}${sep}photo.jpg`);
    ok(photo.width === 1800 && photo.height === 1200, 'photo size read', `${photo.width}x${photo.height}`);
    await api.addLayer(photo);
    await api.refreshLayout(); api.syncAll(); commit();
    const base = S.doc.stacks.panel[0];
    const want = fitPlacement(photo, base.placement, pieceArea(S.doc, S.layout.shapes, 'panel'), 'cover');
    ok(near(base.placement.scale, want.scale) && near(base.placement.cx, want.cx), 'first picture fills the insert');
    const sticker = await api.addImagePath(`${dir}${sep}sticker.png`);
    await api.addLayer(sticker);
    api.syncAll(); commit();
    ok(S.doc.stacks.panel.length === 2 && S.selected.panel === 1, 'second picture added on top and selected');
    ok(S.doc.stacks.panel[1].placement.scale < want.scale, 'second picture comes in at sticker size');
    ok($('layerList').children.length === 2, 'layer list shows both');
    ok(isDirty(), 'document is marked unsaved');

    // ---- position buttons, undo / redo
    api.positionAction('rot90');
    ok(currentLayer().placement.rotation === 90, 'Rotate 90°');
    await api.doUndo();
    ok(currentLayer().placement.rotation === 0, 'undo restores rotation');
    await api.doUndo(true);
    ok(currentLayer().placement.rotation === 90, 'redo');
    $('posW').value = '20'; fire($('posW'));
    ok(near(currentLayer().placement.scale * sticker.width, 20), 'width field sets printed width');

    // ---- dragging in the preview with pointer events
    const p = api.preview, cv = $('canvas'), r = cv.getBoundingClientRect();
    p.draw();
    const l = currentLayer();
    const v = p.view;
    const sx = r.left + v.tx + l.placement.cx * v.s, sy = r.top + v.ty + l.placement.cy * v.s;
    const before = { ...l.placement };
    const pe = (type, x, y, extra = {}) => cv.dispatchEvent(new PointerEvent(type, { clientX: x, clientY: y, pointerId: 7, button: 0, buttons: 1, pointerType: 'mouse', bubbles: true, ...extra }));
    const hist = S.history.length;
    pe('pointerdown', sx, sy); pe('pointermove', sx + 50, sy + 20); pe('pointerup', sx + 50, sy + 20);
    ok(near(l.placement.cx - before.cx, 50 / v.s, 1e-3) && near(l.placement.cy - before.cy, 20 / v.s, 1e-3), 'drag moves the picture', `${(l.placement.cx - before.cx).toFixed(2)} mm`);
    ok(S.history.length === hist + 1, 'a drag is one undo step');
    const sc = l.placement.scale;
    cv.dispatchEvent(new WheelEvent('wheel', { clientX: sx + 50, clientY: sy + 20, deltaY: -100, bubbles: true, cancelable: true }));
    ok(near(l.placement.scale, sc * 1.1), 'scroll zooms the picture');
    cv.dispatchEvent(new WheelEvent('wheel', { clientX: sx + 50, clientY: sy + 20, deltaY: -100, ctrlKey: true, bubbles: true, cancelable: true }));
    ok(near(l.placement.rotation, 95), 'Ctrl+scroll rotates');
    const z = p.zoom;
    cv.dispatchEvent(new WheelEvent('wheel', { clientX: r.left + 100, clientY: r.top + 100, deltaY: -100, altKey: true, bubbles: true, cancelable: true }));
    ok(p.zoom > z, 'Alt+scroll zooms the view');
    p.fitView();
    p.draw();
    // two-finger pinch on the picture: spread the fingers to twice the distance
    const t = (type, id, x, y) => cv.dispatchEvent(new PointerEvent(type, { clientX: x, clientY: y, pointerId: id, button: 0, pointerType: 'touch', bubbles: true }));
    const s0 = l.placement.scale;
    const qx = r.left + p.view.tx + l.placement.cx * p.view.s, qy = r.top + p.view.ty + l.placement.cy * p.view.s;
    t('pointerdown', 11, qx - 20, qy); t('pointerdown', 12, qx + 20, qy);
    t('pointermove', 11, qx - 40, qy); t('pointermove', 12, qx + 40, qy);
    t('pointerup', 11, qx - 40, qy); t('pointerup', 12, qx + 40, qy);
    ok(near(l.placement.scale, s0 * 2, 1e-3), 'two-finger pinch zooms the picture', `x${(l.placement.scale / s0).toFixed(3)}`);
    await wait(500);

    // ---- delete and undo
    api.deleteLayer();
    ok(S.doc.stacks.panel.length === 1, 'delete layer');
    await api.doUndo();
    ok(S.doc.stacks.panel.length === 2, 'undo brings the layer back');

    // ---- AI cut-out: a tap on the photo's middle, then auto-select (downloading models if needed)
    const waitFor = async (cond, ms, what) => {
      const t0 = Date.now();
      while (!cond()) {
        const title = document.querySelector('#modal:not(.hidden) #modalTitle');
        if (title && title.textContent === 'Download AI model') document.querySelector('#modalButtons .primary').click();
        if (title && title.textContent === 'Download failed') throw new Error(document.querySelector('#modalBody').textContent);
        if (Date.now() - t0 > ms) throw new Error(`timed out waiting for ${what}`);
        await wait(100);
      }
    };
    const ready = () => cutoutState()?.sticker && $('coBusy').classList.contains('hidden');
    api.setActivePiece('panel');
    S.selected.panel = 0;
    api.syncAll();
    const photoL = S.doc.stacks.panel[0];
    const nBefore = S.doc.stacks.panel.length;
    let t0 = Date.now();
    let pending = api.cutOut();
    await waitFor(() => cutoutState()?.fit && $('coBusy').classList.contains('hidden'), 900000, 'the cut-out window to be ready');
    const cs = cutoutState();
    cs.tap(cs.pw / 2, cs.ph / 2);
    await waitFor(ready, 900000, 'the tap selection');
    log(`INFO tap cut-out ready in ${Date.now() - t0} ms`);
    $('coAdd').click();
    const tapLayer = await pending;
    ok(!!tapLayer && S.doc.stacks.panel.length === nBefore + 1 && !photoL.visible && S.selected.panel === 1, 'tap cut-out added above the photo, photo hidden');
    const off = tapLayer ? Math.hypot(tapLayer.placement.cx - photoL.placement.cx, tapLayer.placement.cy - photoL.placement.cy) : 99;
    ok(off < 0.5, 'cut-out sits where it was in the photo', `${off.toFixed(3)} mm off`);
    S.selected.panel = 0;
    api.syncAll();
    t0 = Date.now();
    pending = api.cutOut();
    await waitFor(() => cutoutState()?.fit && $('coBusy').classList.contains('hidden'), 900000, 'the cut-out window to be ready');
    $('coAuto').click();
    await waitFor(ready, 900000, 'auto-select');
    log(`INFO auto cut-out ready in ${Date.now() - t0} ms`);
    $('coOutline').value = 'none';
    fire($('coOutline'));
    await wait(400);
    $('coAdd').click();
    const autoLayer = await pending;
    ok(!!autoLayer && S.doc.stacks.panel.length === nBefore + 2, 'auto-select cut-out added');
    await api.doUndo();
    ok(S.doc.stacks.panel.length === nBefore + 1, 'undo removes the cut-out');
    await api.doUndo(true);

    // ---- fit options through the controls
    $('coverage').value = 'lower'; fire($('coverage'));
    await wait(300);
    ok(S.layout.shapes.outline.y === S.doc.geometry.lower_top && !S.layout.shapes.screen, 'Below screen only shape');
    ok(S.layout.shapes.outline.y === 55.5 && $('lowerTop').value === '55.5' && $('problems').classList.contains('hidden'), 'panel inside the frame starts at 55.5 mm, no warning');
    $('lowerFit').value = 'shell'; fire($('lowerFit'));
    await wait(300);
    ok(S.layout.shapes.outline.y === 50.5 && $('lowerTop').value === '50.5', 'full shell width keeps its own top edge');
    $('lowerFit').value = 'frame'; fire($('lowerFit'));
    await wait(300);
    ok(!$('lowerRows').classList.contains('hidden') && $('screenGrowRow').classList.contains('hidden'), 'panel rows shown, screen grow hidden');
    const wantLower = fitPlacement(photo, base.placement, pieceArea(S.doc, S.layout.shapes, 'panel'), 'cover');
    ok(near(S.doc.stacks.panel[0].placement.scale, wantLower.scale), 'filled bottom picture re-covers the new shape');
    $('wheelHole').checked = false; fire($('wheelHole'));
    $('wheelPiece').checked = true; fire($('wheelPiece'));
    await wait(300);
    ok(!!S.layout.shapes.wheel_piece && !S.layout.shapes.wheel, 'wheel ring on, wheel hole off');
    ok(!!S.layout.shapes.button && S.layout.shapes.button.cy > S.layout.shapes.outline.y + S.layout.shapes.outline.h, 'button piece moved under the panel');
    api.setActivePiece('wheel');
    await api.addLayer(sticker, 'wheel');
    api.syncAll(); commit();
    ok(S.doc.stacks.wheel.length === 1, 'picture on the wheel ring');
    $('artOpacity').value = '60'; fire($('artOpacity'), 'input'); fire($('artOpacity'));
    ok(S.doc.art_opacity === 0.6, 'All artwork fade');
    $('bgMode').value = '1'; fire($('bgMode'));
    ok(S.doc.fill_background === true, 'solid background');
    $('inset').value = '0.5'; fire($('inset'));
    await wait(300);
    ok(near(S.layout.shapes.outline.x, S.doc.geometry.lower_side + 0.5), 'outline inset');

    // ---- preview options and exports
    $('mirror').checked = true; fire($('mirror'));
    $('cropMarks').checked = true; fire($('cropMarks'));
    $('copies').value = '3'; fire($('copies'));
    ok(S.prefs.print.mirror && S.prefs.print.crop_marks && S.prefs.print.copies === 3, 'print options');
    for (const kind of ['pdf', 'fit', 'png', 'svg']) {
      const n = S.errors || 0;
      await api.doExport(kind);
      ok((S.errors || 0) === n, `export ${kind}`, (S.errors || 0) === n ? '' : document.querySelector('.toast.error:last-child .toast-text')?.textContent);
    }
    // Exporting again replaces the earlier file (no "name (1)" pile-up in Downloads on Android).
    const n2 = S.errors || 0;
    await api.doExport('pdf');
    ok((S.errors || 0) === n2, 'export pdf again');

    // ---- save, reopen, compare
    const e0 = S.errors || 0;
    const saved = await api.saveProject(true);
    ok(!!saved && !isDirty() && (S.errors || 0) === e0, 'save project clears unsaved');
    const path = saved.path;
    const strip = (d) => canon({ ...d, stacks: Object.fromEntries(Object.entries(d.stacks).map(([k, st]) => [k, st.map((x) => ({ ...x, image: '' }))])) });
    const mine = strip(S.doc);
    const o = await invoke('open_project', { path, dir: null });
    await api.applyOpened(o);
    const theirs = strip(S.doc);
    let at = 0;
    while (at < mine.length && mine[at] === theirs[at]) at++;
    ok(theirs === mine, 'reopened project matches', theirs === mine ? '' : `saved …${mine.slice(Math.max(0, at - 80), at + 80)}… reopened …${theirs.slice(Math.max(0, at - 80), at + 80)}…`);
    ok(!isDirty() && S.history.length === 0, 'reopened project is clean');
    const distinct = new Set(['panel', 'wheel', 'button'].flatMap((k) => S.doc.stacks[k].map((l) => l.image))).size;
    ok(o.images.length === distinct && distinct === 4, 'each picture embedded once (cut-outs included)', `${o.images.length} of ${distinct}`);

    // ---- an old (Python) project
    const old = await invoke('open_project', { path: `${dir}${sep}A.ipodinsert`, dir: null }).catch((e) => ({ err: String(e) }));
    if (!old.err) await api.applyOpened(old);
    if (S.android) {
      // Its pictures are paths on a PC: a phone reports them missing and opens the rest.
      ok(!old.err && old.missing.length === 4 && S.doc.options.wheel_piece, 'Python v4 project opens, PC pictures reported missing', old.err || `${old.missing?.length} missing`);
    } else {
      ok(!old.err && S.doc.stacks.panel.length === 2 && S.doc.stacks.wheel.length === 1 && S.doc.stacks.button.length === 1, 'Python v4 project opens', old.err || '');
    }

    // ---- pictures from web links (needs the internet; the test pictures are in the GitHub repo)
    document.querySelector('#modal:not(.hidden) #modalButtons button')?.click(); // the "missing" message on Android
    await wait(200);
    const RAW = 'https://raw.githubusercontent.com/larroldxii/shellcraft/main/tests/reference';
    const total = () => ['panel', 'wheel', 'button'].reduce((n, k) => n + S.doc.stacks[k].length, 0);
    const lastErr = () => [...document.querySelectorAll('.toast.error .toast-text')].pop()?.textContent || '';
    const top = () => { const st = S.doc.stacks[S.active]; return st[st.length - 1]; };
    api.setActivePiece('panel');
    // The Link dialog, with a picture's own address (Enter adds it).
    let n0 = total(), e1 = S.errors || 0;
    t0 = Date.now();
    const asking = api.askLink();
    ok(!$('modal').classList.contains('hidden') && document.activeElement === $('linkField'), 'Link opens the link dialog, ready to paste');
    $('linkField').value = `${RAW}/photo.jpg`;
    $('linkField').dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    const got = await asking;
    ok(!!got && got.width === 1800 && got.height === 1200 && total() === n0 + 1 && top().image === got.id && (S.errors || 0) === e1,
      'picture link downloaded and added', got ? `${got.name}, ${got.width}x${got.height}, ${Date.now() - t0} ms` : lastErr());
    // Ctrl+V with a web page's address: the page's own picture (GitHub's preview card, 1200 px wide).
    const paste = (data) => {
      const dt = new DataTransfer();
      for (const [k, v] of Object.entries(data)) dt.setData(k, v);
      document.body.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
    };
    n0 = total(); e1 = S.errors || 0;
    paste({ 'text/plain': 'https://github.com/larroldxii/shellcraft' });
    await waitFor(() => $('busy').classList.contains('hidden') && (total() > n0 || (S.errors || 0) > e1), 120000, 'the pasted page link');
    const pageImg = S.images.get(top().image);
    ok(total() === n0 + 1 && pageImg?.width === 1200 && /shellcraft/i.test(top().name), 'pasted page link adds the page\'s picture',
      (S.errors || 0) > e1 ? lastErr() : `${top().name}, ${pageImg?.width}x${pageImg?.height}`);
    // A picture dragged out of a web page: its own address (here a data: picture) wins over the page link.
    const pc = document.createElement('canvas');
    pc.width = 64; pc.height = 48;
    pc.getContext('2d').fillStyle = '#e53';
    pc.getContext('2d').fillRect(0, 0, 64, 48);
    const dt = new DataTransfer();
    dt.setData('text/html', `<a href="https://example.com/post"><img src="${pc.toDataURL('image/png')}"></a>`);
    dt.setData('text/uri-list', 'https://example.com/post');
    n0 = total(); e1 = S.errors || 0;
    const rr = cv.getBoundingClientRect();
    cv.dispatchEvent(new DragEvent('drop', { dataTransfer: dt, clientX: rr.left + rr.width / 2, clientY: rr.top + rr.height / 3, bubbles: true, cancelable: true }));
    await waitFor(() => $('busy').classList.contains('hidden') && (total() > n0 || (S.errors || 0) > e1), 30000, 'the dropped picture');
    const dropImg = S.images.get(top().image);
    ok(total() === n0 + 1 && dropImg?.width === 64 && dropImg?.height === 48, 'picture dragged from a web page is added', (S.errors || 0) > e1 ? lastErr() : '');
    // A page with no picture is refused with a message, and nothing is added.
    n0 = total(); e1 = S.errors || 0;
    const asking2 = api.askLink();
    $('linkField').value = 'https://example.com';
    document.querySelector('#modalButtons .primary').click();
    const none = await asking2;
    ok(!none && total() === n0 && (S.errors || 0) === e1 + 1 && /doesn.t name a picture/.test(lastErr()), 'a page without a picture is refused', lastErr());
    // Pasting plain words does nothing.
    n0 = total(); e1 = S.errors || 0;
    paste({ 'text/plain': 'just some words' });
    await wait(300);
    ok(total() === n0 && (S.errors || 0) === e1 && $('busy').classList.contains('hidden'), 'pasting plain text is ignored');

    // End on the saved design (for a screenshot), with the "missing" message closed.
    document.querySelector('#modalButtons button')?.click();
    await api.applyOpened(await invoke('open_project', { path, dir: null }));
    api.setActivePiece('panel');
    api.preview.draw();
    await wait(600);
  } catch (e) {
    fail++;
    log(`FAIL exception: ${e?.stack || e}`);
  }
  log(`SELFTEST DONE ${pass} passed, ${fail} failed`);
}
