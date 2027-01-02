// Self-test: run when the app starts with SHELLCRAFT_SELFTEST=<folder> (holding photo.jpg and sticker.png).
// Drives the page the way a person would - controls, pointer events on the preview, exports, saving
// and reopening, pictures from web links - and logs PASS / FAIL lines through the `log` command. Writes its files into
// <folder>/out. The link checks need the internet (their test pictures are in the GitHub repo).

import { S, canon, commit, currentLayer, imagesInUse, invoke, isDirty, savePrefs } from './state.js';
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
  const openDialog = () => document.querySelector('#modal:not(.hidden) #modalTitle')?.textContent || '';
  const press = (label) => [...document.querySelectorAll('#modalButtons button')].find((b) => b.textContent === label)?.click();
  const waitForDialog = async () => { for (let i = 0; i < 100 && !openDialog(); i++) await wait(50); };
  // Leave the user's own settings as they were found.
  const kept = structuredClone(S.prefs);
  S.prefs.fits = [];
  S.prefs.bar_mm = 50;
  S.prefs.snap = false;

  const blank = structuredClone(S.doc);

  try {
    // ---- a design left by an earlier run that was killed (the end of this test leaves one)
    if (await invoke('recovery_count')) {
      const bringing = api.recover();
      await waitForDialog();
      ok(openDialog() === 'Unsaved design found', 'a crashed run\'s design is offered');
      press('Bring it back');
      ok(await bringing && isDirty() && currentLayer()?.name === 'Left by a crash' && S.images.size > 0, 'and comes back, still unsaved');
      ok(await invoke('recovery_count') === 0, 'its old copy is gone');
      await api.applyOpened({ doc: blank, extras: {}, images: [], missing: [], path: '', name: '' });
    }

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
    // snapping: dropped a few pixels from the middle of the insert, it lands on it; Alt leaves it be
    const area = pieceArea(S.doc, S.layout.shapes, 'panel');
    const dragTo = (x, y, extra) => {
      const v2 = p.view, at = l.placement;
      const fx = r.left + v2.tx + at.cx * v2.s, fy = r.top + v2.ty + at.cy * v2.s;
      const gx = r.left + v2.tx + x * v2.s, gy = r.top + v2.ty + y * v2.s;
      pe('pointerdown', fx, fy, extra); pe('pointermove', gx, gy, extra); pe('pointerup', gx, gy, extra);
    };
    const mid = area.x + area.w / 2, near4 = mid + 4 / p.view.s;
    S.prefs.snap = true;
    dragTo(near4, l.placement.cy);
    ok(near(l.placement.cx, mid), 'a picture dragged near the middle snaps to it', `${(l.placement.cx - mid).toFixed(3)} mm off`);
    dragTo(near4, l.placement.cy, { altKey: true });
    ok(near(l.placement.cx, near4, 1e-3), 'Alt drags without snapping');
    S.prefs.snap = false;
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

    // ---- picture adjustments
    const look = () => { p.draw(); return cv.toDataURL(); };
    const plain = look();
    $('adGrey').click();
    ok(currentLayer().adjust?.saturation === -100 && $('adSat').value === '-100' && look() !== plain, 'Black and white');
    $('adBright').value = '35'; fire($('adBright'), 'input'); fire($('adBright'));
    ok(currentLayer().adjust.brightness === 35 && !S.sliding, 'Brightness slider');
    $('adReset').click();
    ok(!currentLayer().adjust && look() === plain, 'Reset brings the picture back');
    $('adContrast').value = '20'; fire($('adContrast'), 'input'); fire($('adContrast'));

    // ---- text
    const typing = api.addText();
    ok(openDialog() === 'Add text' && document.querySelector('#modalButtons .primary').disabled, 'Text opens its dialog');
    $('txText').value = 'My iPod\n1234'; $('txFont').value = 'serif'; $('txColor').value = '#ffcc00';
    fire($('txText'), 'input');
    press('Add');
    const words = await typing;
    ok(!!words && words.name === 'My iPod' && words.text.font === 'serif' && currentLayer() === words, 'text added as a layer');
    const letter = words.placement.scale * words.text.px, where = [words.placement.cx, words.placement.cy];
    ok(words.placement.scale * S.images.get(words.image).width < area.w && !$('btnEditText').classList.contains('hidden'), 'text fits inside the insert and can be edited');
    const editing = api.editText();
    ok(openDialog() === 'Edit text' && $('txText').value === 'My iPod\n1234' && $('txFont').value === 'serif', 'editing starts from what was typed');
    $('txText').value = 'A much longer title'; fire($('txText'), 'input');
    press('Apply');
    await editing;
    ok(currentLayer().text.text === 'A much longer title' && near(currentLayer().placement.scale * currentLayer().text.px, letter) && currentLayer().placement.cx === where[0], 'edited text keeps its place and letter size');
    api.deleteLayer();
    S.selected.panel = 1;
    api.syncAll();

    // ---- blurry pictures are pointed out before exporting
    const sharp = currentLayer().placement.scale;
    currentLayer().placement.scale = 0.5;
    const exporting = api.doExport('png');
    await wait(50);
    ok(openDialog() === 'This picture will print blurry', 'blurry warning', openDialog());
    press('Go back');
    await exporting;
    currentLayer().placement.scale = sharp;
    ok(api.blurry(S.doc).length === 0, 'no warning once it is sharp');

    // ---- the unsaved design is kept, in case of a crash
    commit();
    await api.autosave();
    ok(await invoke('recovery_count') === 0, 'a running app does not offer its own design');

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
    let cutouts = 0;
    try {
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
    cutouts = 2;
    } catch (e) { // no models and no way to get them: carry on with the rest
      ok(false, 'AI cut-out', e.message);
      for (let i = 0; i < 5 && openDialog(); i++) { document.querySelector('#modalButtons button').click(); await wait(100); }
      if (!$('cutout').classList.contains('hidden')) $('coCancel').click();
      await pending;
    }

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

    // ---- a layout that can't be cut is pointed out before exporting
    const hole = $('ringHole').value;
    $('ringHole').value = '37.6'; fire($('ringHole'));
    await wait(300);
    const cutting = api.doExport('fit');
    await wait(100);
    ok(openDialog() === 'Check the cut lines first', 'bad layout warning', openDialog());
    press('Go back');
    await cutting;
    $('ringHole').value = hole; fire($('ringHole'));
    await wait(300);

    // ---- saved fits
    const saving = api.saveFit();
    $('fitName').value = 'Test fit';
    press('Save');
    await saving;
    ok(S.prefs.fits.length === 1 && $('fitProfile').value === 'Test fit', 'fit saved');
    $('inset').value = '0.1'; fire($('inset'));
    $('fitApply').click();
    await wait(300);
    ok(S.doc.options.outline_inset === 0.5 && near(S.layout.shapes.outline.x, S.doc.geometry.lower_side + 0.5), 'saved fit used again');
    $('fitDelete').click();
    ok(S.prefs.fits.length === 0 && $('fitApply').disabled, 'fit deleted');

    // ---- printer correction
    const measuring = api.askBar();
    $('barMm').value = '49';
    press('Apply');
    await measuring;
    ok(S.prefs.bar_mm === 49 && $('barInfo').textContent === '102.0%', 'printer correction', $('barInfo').textContent);

    // ---- another design on the sheet
    await api.addToSheet(`${dir}${sep}C.ipodinsert`);
    ok(S.sheet.length === 1 && $('sheetList').children.length === 1 && S.fit?.length === 2, 'another project on the sheet', JSON.stringify(S.fit));
    ok(S.sheet[0].doc.stacks.panel.every((x) => imagesInUse().includes(x.image)), 'its pictures are kept');

    // ---- preview options and exports
    $('mirror').checked = true; fire($('mirror'));
    $('cropMarks').checked = true; fire($('cropMarks'));
    $('copies').value = '3'; fire($('copies'));
    ok(S.prefs.print.mirror && S.prefs.print.crop_marks && S.prefs.print.copies === 3, 'print options');
    const goAhead = setInterval(() => press('Export anyway'), 50); // the test pictures are small
    for (const kind of ['pdf', 'fit', 'png', 'svg']) {
      const n = S.errors || 0;
      await api.doExport(kind);
      ok((S.errors || 0) === n, `export ${kind}`, (S.errors || 0) === n ? '' : document.querySelector('.toast.error:last-child .toast-text')?.textContent);
    }
    const n2 = S.errors || 0;
    await api.doExport('pdf');
    ok((S.errors || 0) === n2, 'export pdf again');
    clearInterval(goAhead);
    $('sheetList').querySelector('button').click();
    await wait(200);
    ok(S.sheet.length === 0 && $('sheetInfo').classList.contains('hidden'), 'taken off the sheet');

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
    ok(S.prefs.bar_mm === 49 && !JSON.stringify(S.prefs.print).includes('bar_mm'), 'the printer correction is not part of a project');
    const distinct = new Set(['panel', 'wheel', 'button'].flatMap((k) => S.doc.stacks[k].map((l) => l.image))).size;
    ok(o.images.length === distinct && distinct === 2 + cutouts, 'each picture embedded once (cut-outs included)', `${o.images.length} of ${distinct}`);

    // ---- an old (Python) project
    const old = await invoke('open_project', { path: `${dir}${sep}A.ipodinsert`, dir: null }).catch((e) => ({ err: String(e) }));
    if (!old.err) await api.applyOpened(old);
    ok(!old.err && S.doc.stacks.panel.length === 2 && S.doc.stacks.wheel.length === 1 && S.doc.stacks.button.length === 1, 'Python v4 project opens', old.err || '');
    ok(!S.project.path, 'and saving it asks for a new file');

    // ---- pictures from web links (needs the internet; the test pictures are in the GitHub repo)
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

    // End on the saved design (for a screenshot).
    await api.applyOpened(await invoke('open_project', { path, dir: null }));
    api.setActivePiece('panel');
    api.preview.draw();
    await wait(600);
    // Leave a change unsaved: kill the app now and the next run finds it.
    S.selected.panel = S.doc.stacks.panel.length - 1;
    currentLayer().name = 'Left by a crash';
    api.syncAll();
    commit();
    await api.autosave();
  } catch (e) {
    fail++;
    log(`FAIL exception: ${e?.stack || e}`);
  }
  S.prefs = { ...kept, tab: S.prefs.tab };
  savePrefs();
  log(`SELFTEST DONE ${pass} passed, ${fail} failed`);
}
