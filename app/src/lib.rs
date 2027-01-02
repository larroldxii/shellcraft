// Shellcraft - the Windows app (Tauri). The real work lives
// in the `shellcraft-core` crate; this file exposes it to the page as commands.
//
// The page keeps the document (layers, options) and sends it with each export. Pictures live here,
// in the image store, as their original bytes; the page shows them through the `img` protocol.

use std::borrow::Cow;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

use shellcraft_core::doc::{Document, PrintOptions, Rgba, PAPERS, PIECES};
use shellcraft_core::geometry::{self, check_shapes, cut_shapes, FitOptions, Geometry, GEOMETRY_FIELDS};
use shellcraft_core::recovery::{self, Left, Recovery};
use shellcraft_core::render::sheet_capacity;
use shellcraft_core::{cutout, fetch, images, pdf, project, raster, svg, ImageStore};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::http::{header, Response, StatusCode};
use tauri::ipc::{InvokeBody, Request};
use tauri::{AppHandle, Emitter, Manager, RunEvent, State, WindowEvent};

#[derive(Default)]
struct AppState {
    store: Arc<ImageStore>,
    /// Unsaved changes (the page says), so closing the window asks first.
    dirty: AtomicBool,
    /// Set once the page has asked about unsaved changes and the user chose to close.
    closing: AtomicBool,
    /// A project or picture the app was opened with (double-clicked file).
    startup: Mutex<Option<String>>,
    /// The AI cut-out in progress.
    cutout: Arc<Mutex<CutoutState>>,
    cutout_cancel: Arc<AtomicBool>,
    /// Where the unsaved design is kept in case the app crashes (none if the disk won't have it).
    recovery: Arc<Mutex<Option<Recovery>>>,
    /// Designs an earlier run left behind, newest first.
    left: Mutex<Vec<Left>>,
}

type Res<T> = Result<T, String>;

fn err(e: impl std::fmt::Display) -> String {
    format!("{e:#}")
}

// ---------- setup and layout ----------

#[tauri::command]
fn init() -> Value {
    json!({
        "version": env!("CARGO_PKG_VERSION"),
        "presets": geometry::presets(),
        "fields": GEOMETRY_FIELDS.iter().map(|(title, items)| json!({
            "title": title,
            "items": items.iter().map(|(n, l, t)| json!({"name": n, "label": l, "tip": t})).collect::<Vec<_>>(),
        })).collect::<Vec<_>>(),
        "coverages": geometry::COVERAGES.iter().map(|(k, l)| json!([k, l])).collect::<Vec<_>>(),
        "lower_fits": geometry::LOWER_FITS.iter().map(|(k, l)| json!([k, l])).collect::<Vec<_>>(),
        "papers": PAPERS,
        "pieces": PIECES.iter().map(|(k, l)| json!([k, l])).collect::<Vec<_>>(),
        "defaults": { "options": FitOptions::default(), "print": PrintOptions::default() },
    })
}

/// Cut shapes and what follows from them, for the preview and the panels.
#[tauri::command]
fn layout(geometry: Geometry, options: FitOptions, paper: String, crop_marks: bool) -> Value {
    let s = cut_shapes(&geometry, &options);
    let bx = s.art_bounds(options.bleed);
    json!({
        "problems": check_shapes(&s),
        "art_bounds": bx,
        "capacity": sheet_capacity(&s, options.bleed, &paper, crop_marks),
        "button_in_hole": s.button_in_hole(),
        "shapes": s,
    })
}

#[derive(Serialize)]
struct ImageInfo {
    id: String,
    name: String,
    width: u32,
    height: u32,
}

fn header_str(req: &Request<'_>, name: &str) -> String {
    let raw = req.headers().get(name).and_then(|v| v.to_str().ok()).unwrap_or("");
    percent_decode(raw)
}

/// The page sends names percent-encoded (headers are ASCII only).
fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn raw_body(req: &Request<'_>) -> Res<Vec<u8>> {
    match req.body() {
        InvokeBody::Raw(b) => Ok(b.clone()),
        _ => Err("Expected the file's bytes".into()),
    }
}

/// A picture the page read (file picker or drop). Headers: `x-name`, `x-path`.
#[tauri::command]
fn add_image(state: State<'_, AppState>, request: Request<'_>) -> Res<ImageInfo> {
    let bytes = raw_body(&request)?;
    let name = header_str(&request, "x-name");
    let (id, img) = state.store.add(bytes, &name, &header_str(&request, "x-path")).map_err(err)?;
    Ok(ImageInfo { id, name: img.name.clone(), width: img.width, height: img.height })
}

/// A picture from a path on this computer (opened with the app, or dropped onto its window).
#[tauri::command]
fn add_image_path(state: State<'_, AppState>, path: String) -> Res<ImageInfo> {
    let bytes = std::fs::read(&path).map_err(err)?;
    let name = Path::new(&path).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let (id, img) = state.store.add(bytes, &name, &path).map_err(err)?;
    Ok(ImageInfo { id, name: img.name.clone(), width: img.width, height: img.height })
}

/// A picture from a web link: the picture itself, a page that shows one, or a `data:` URL
/// (core/src/fetch.rs). A pasted file path works too.
#[tauri::command]
async fn add_image_url(state: State<'_, AppState>, url: String) -> Res<ImageInfo> {
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<ImageInfo> {
        let (bytes, name, source) = match fetch::local_file(&url) {
            Some(p) => {
                let name = p.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
                (std::fs::read(&p)?, name, p.to_string_lossy().into_owned())
            }
            None => {
                let f = fetch::fetch(&url)?;
                (f.bytes, f.name, f.source)
            }
        };
        let (id, img) = store.add(bytes, &name, &source)?;
        Ok(ImageInfo { id, name: img.name.clone(), width: img.width, height: img.height })
    })
    .await
    .map_err(err)?
    .map_err(err)
}

/// Drop pictures nothing uses any more (after New or Open).
#[tauri::command]
fn keep_images(state: State<'_, AppState>, ids: Vec<String>) {
    state.store.retain(&ids.into_iter().collect::<HashSet<_>>());
}

// ---------- saving files ----------

#[derive(Serialize)]
struct Saved {
    path: String,
    name: String,
    message: String,
}

/// Ask where to save. `to` skips the question (the self-test).
async fn destination(app: &AppHandle, title: &str, name: &str, ext: &str, filter: &str, dir: Option<String>, to: Option<String>) -> Option<PathBuf> {
    if let Some(dir) = to.filter(|_| self_test().is_some()) {
        return Some(Path::new(&dir).join(name));
    }
    let mut d = rfd::AsyncFileDialog::new().set_title(title).set_file_name(name).add_filter(filter, &[ext]);
    if let Some(dir) = dir.filter(|d| Path::new(d).is_dir()) {
        d = d.set_directory(dir);
    }
    if let Some(w) = app.get_webview_window("main") {
        d = d.set_parent(&w);
    }
    d.save_file().await.map(|h| h.path().to_path_buf())
}

fn file_name(p: &Path) -> String {
    p.file_name().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default()
}

/// Another project printed on the same sheet.
#[derive(Deserialize)]
struct SheetDesign {
    doc: Document,
    copies: u32,
}

fn sheet<'a>(doc: &'a Document, print: &PrintOptions, others: &'a [SheetDesign]) -> Vec<(&'a Document, u32)> {
    std::iter::once((doc, print.copies)).chain(others.iter().map(|o| (&o.doc, o.copies))).collect()
}

/// How many copies of each design fit on the sheet, this one first.
#[tauri::command]
fn sheet_fit(doc: Document, print: PrintOptions, others: Vec<SheetDesign>) -> Vec<u32> {
    let designs = sheet(&doc, &print, &others);
    let mut n = vec![0; designs.len()];
    for (i, _) in pdf::sheet_places(&designs, &print, true) {
        n[i] += 1;
    }
    n
}

/// Export the print PDF ("pdf"), the fit-test PDF ("fit"), the PNG ("png") or the SVG cut file ("svg").
#[tauri::command]
#[allow(clippy::too_many_arguments)]
async fn export(
    app: AppHandle,
    state: State<'_, AppState>,
    kind: String,
    doc: Document,
    print: PrintOptions,
    others: Vec<SheetDesign>,
    png_dpi: u32,
    svg_art: bool,
    png_guides: bool,
    base: String,
    dir: Option<String>,
    to: Option<String>,
) -> Res<Option<Saved>> {
    let (suffix, ext, filter, title) = match kind.as_str() {
        "fit" => ("-fit-test.pdf", "pdf", "PDF", "Save fit-test PDF"),
        "png" => ("", "png", "PNG image", "Save PNG"),
        "svg" => ("-cut.svg", "svg", "SVG", "Save SVG cut file"),
        _ => ("-print.pdf", "pdf", "PDF", "Save print PDF"),
    };
    let suffix = if kind == "png" { format!("-{png_dpi}dpi.png") } else { suffix.to_string() };
    let Some(path) = destination(&app, title, &format!("{base}{suffix}"), ext, filter, dir, to).await else {
        return Ok(None);
    };
    let store = state.store.clone();
    let out = path.clone();
    let message = tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<String> {
        let name = file_name(&out);
        Ok(match kind.as_str() {
            "png" => {
                let guides = png_guides.then(|| Rgba::hex(&print.guide_color));
                let (bytes, w, h) = raster::export_png(&doc, &store, png_dpi as f64, guides, print.mirror)?;
                std::fs::write(&out, bytes)?;
                format!("Saved {name} ({w} x {h} px at {png_dpi} DPI).")
            }
            "svg" => {
                let s = svg::export_svg(&doc, &store, svg_art && doc.has_content(), print.mirror, &print.guide_color, 300.0)?;
                std::fs::write(&out, s)?;
                format!("Saved {name}.")
            }
            _ => {
                let fit = kind == "fit";
                // The fit test is about this design's cut lines only.
                let designs = sheet(&doc, &print, if fit { &[] } else { &others });
                let wanted: u32 = designs.iter().map(|d| d.1).sum();
                let (bytes, n) = pdf::export_sheet(&designs, &store, &print, !fit)?;
                std::fs::write(&out, bytes)?;
                let mut m = format!("Saved {name} with {n} {}.", if n == 1 { "copy" } else { "copies" });
                if (n as u32) < wanted {
                    m += &format!(" Only {n} fit on {}.", print.paper);
                }
                m
            }
        })
    })
    .await
    .map_err(err)?
    .map_err(err)?;
    Ok(Some(Saved { name: file_name(&path), path: path.to_string_lossy().into_owned(), message }))
}

#[tauri::command]
async fn save_project(
    app: AppHandle,
    state: State<'_, AppState>,
    doc: Document,
    extras: Value,
    path: Option<String>,
    base: String,
    dir: Option<String>,
    to: Option<String>,
) -> Res<Option<Saved>> {
    let target = match path.filter(|p| !p.is_empty()) {
        Some(p) => PathBuf::from(p),
        None => match destination(&app, "Save project", &format!("{base}.shellcraft"), "shellcraft", "Shellcraft project", dir, to).await {
            Some(p) => p,
            None => return Ok(None),
        },
    };
    let store = state.store.clone();
    let out = target.clone();
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<()> {
        let bytes = project::save(&doc, &store, &extras)?;
        // Write next to it first, so a failed save never leaves a half-written project.
        let tmp = PathBuf::from(format!("{}.part", out.display()));
        std::fs::write(&tmp, bytes)?;
        std::fs::rename(&tmp, &out)?;
        Ok(())
    })
    .await
    .map_err(err)?
    .map_err(err)?;
    let name = file_name(&target);
    Ok(Some(Saved { message: format!("Saved project {name}."), name, path: target.to_string_lossy().into_owned() }))
}

// ---------- opening projects ----------

#[derive(Serialize)]
struct Opened {
    doc: Document,
    extras: Value,
    missing: Vec<String>,
    images: Vec<ImageInfo>,
    /// The project file (empty when it was dropped on the window, which doesn't say where it is).
    path: String,
    name: String,
}

fn opened(store: &ImageStore, bytes: &[u8], path: Option<&Path>, name: String) -> anyhow::Result<Opened> {
    let loaded = project::load(bytes, path.and_then(Path::parent), store, &|p| std::fs::read(p).ok())?;
    let path = path.map(|p| p.to_string_lossy().into_owned()).unwrap_or_default();
    Ok(ready(store, loaded, path, name))
}

/// What the page needs to show a project.
fn ready(store: &ImageStore, loaded: project::Loaded, path: String, name: String) -> Opened {
    let mut seen = HashSet::new();
    let images = loaded
        .doc
        .stacks
        .all()
        .filter(|(_, l)| seen.insert(l.image.clone()))
        .filter_map(|(_, l)| store.get(&l.image).map(|i| ImageInfo { id: l.image.clone(), name: i.name.clone(), width: i.width, height: i.height }))
        .collect();
    Opened {
        doc: loaded.doc,
        extras: loaded.extras,
        missing: loaded.missing,
        images,
        path,
        name,
    }
}

/// Open a project from a path, or ask for one when there's none.
#[tauri::command]
async fn open_project(app: AppHandle, state: State<'_, AppState>, path: Option<String>, dir: Option<String>) -> Res<Option<Opened>> {
    let path = match path {
        Some(p) => PathBuf::from(p),
        None => {
            let mut d = rfd::AsyncFileDialog::new().set_title("Open project").add_filter("Shellcraft project", &["shellcraft", "ipodinsert"]);
            if let Some(dir) = dir.filter(|d| Path::new(d).is_dir()) {
                d = d.set_directory(dir);
            }
            if let Some(w) = app.get_webview_window("main") {
                d = d.set_parent(&w);
            }
            match d.pick_file().await {
                Some(h) => h.path().to_path_buf(),
                None => return Ok(None),
            }
        }
    };
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let bytes = std::fs::read(&path)?;
        opened(&store, &bytes, Some(&path), file_name(&path))
    })
    .await
    .map_err(err)?
    .map(Some)
    .map_err(err)
}

/// A project dropped on the window. Header: `x-name`.
#[tauri::command]
fn open_project_bytes(state: State<'_, AppState>, request: Request<'_>) -> Res<Opened> {
    let bytes = raw_body(&request)?;
    opened(&state.store, &bytes, None, header_str(&request, "x-name")).map_err(err)
}

// ---------- recovering an unsaved design (core/src/recovery.rs) ----------

/// Keep the unsaved design, or (with no `doc`) forget it: it's saved, or there's nothing in it.
#[tauri::command]
async fn autosave(state: State<'_, AppState>, doc: Option<Document>, extras: Value, project: Value) -> Res<()> {
    let store = state.store.clone();
    let recovery = state.recovery.clone();
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<()> {
        let mut r = recovery.lock().unwrap();
        match (r.as_mut(), doc) {
            (Some(r), Some(doc)) => r.save(&doc, &store, &extras, &project),
            (Some(r), None) => r.clear(),
            (None, _) => Ok(()),
        }
    })
    .await
    .map_err(err)?
    .map_err(err)
}

/// How many designs an earlier run left behind.
#[tauri::command]
fn recovery_count(state: State<'_, AppState>) -> usize {
    state.left.lock().unwrap().len()
}

/// Bring back the newest design left behind. Its copy stays until `recovery_done`.
#[tauri::command]
fn recovery_open(state: State<'_, AppState>) -> Res<Option<Opened>> {
    let left = state.left.lock().unwrap();
    let Some(l) = left.first() else { return Ok(None) };
    let (loaded, project) = l.load(&state.store).map_err(err)?;
    let text = |k: &str| project.get(k).and_then(Value::as_str).unwrap_or("").to_string();
    Ok(Some(ready(&state.store, loaded, text("path"), text("name"))))
}

/// The newest design left behind is no longer needed.
#[tauri::command]
fn recovery_done(state: State<'_, AppState>) {
    let mut left = state.left.lock().unwrap();
    if !left.is_empty() {
        left.remove(0).discard();
    }
}

// ---------- AI cut-out (core/src/cutout.rs) ----------

#[derive(Default)]
struct CutoutState {
    session: Option<cutout::Session>,
    /// Loaded while the cut-out window is open (tap to select).
    tap: Option<Arc<cutout::TapModels>>,
}

/// Where the AI models are kept, then where else to look: the earlier Python app's folder, so models it already downloaded aren't fetched again.
fn model_dirs(app: &AppHandle) -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    if let Ok(d) = app.path().app_local_data_dir() {
        dirs.push(d.join("models"));
    }
    if let Some(local) = std::env::var_os("LOCALAPPDATA") {
        dirs.push(PathBuf::from(local).join("iPodInsertDesigner").join("models"));
    }
    dirs
}

#[derive(Serialize)]
struct CutoutStart {
    /// The picture, small, as a data URL.
    preview: String,
    pw: u32,
    ph: u32,
    /// Models still to download for each mode.
    tap_missing: Vec<cutout::ModelFile>,
    auto_missing: Vec<cutout::ModelFile>,
}

/// Start cutting out stored picture `image`.
#[tauri::command]
async fn cutout_begin(app: AppHandle, state: State<'_, AppState>, image: String) -> Res<CutoutStart> {
    let src = state.store.get(&image).ok_or("That picture isn't loaded")?;
    let shared = state.cutout.clone();
    let dirs = model_dirs(&app);
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<CutoutStart> {
        let rgba = images::decode(&src.bytes)?;
        let s = cutout::Session::new(&rgba);
        let start = CutoutStart {
            preview: cutout::png_data_url(&s.preview)?,
            pw: s.preview.width(),
            ph: s.preview.height(),
            tap_missing: cutout::missing(&dirs, "tap"),
            auto_missing: cutout::missing(&dirs, "auto"),
        };
        shared.lock().unwrap().session = Some(s);
        Ok(start)
    })
    .await
    .map_err(err)?
    .map_err(err)
}

/// Download the models a mode ("tap" or "auto") still needs, reporting "cutout-download" events.
#[tauri::command]
async fn cutout_download(app: AppHandle, state: State<'_, AppState>, kind: String) -> Res<()> {
    let dirs = model_dirs(&app);
    let cancel = state.cutout_cancel.clone();
    cancel.store(false, Ordering::Relaxed);
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<()> {
        let todo = cutout::missing(&dirs, &kind);
        let total: u64 = todo.iter().map(|m| m.bytes).sum();
        let mut before = 0u64;
        for m in &todo {
            let mut last = std::time::Instant::now();
            cutout::download(
                &dirs[0],
                m,
                &mut |done, _| {
                    if last.elapsed().as_millis() > 100 {
                        last = std::time::Instant::now();
                        let _ = app.emit("cutout-download", json!({ "name": m.name, "done": before + done, "total": total }));
                    }
                },
                &|| cancel.load(Ordering::Relaxed),
            )?;
            before += m.bytes;
        }
        let _ = app.emit("cutout-download", json!({ "done": total, "total": total }));
        Ok(())
    })
    .await
    .map_err(err)?
    .map_err(err)
}

#[tauri::command]
fn cutout_cancel(state: State<'_, AppState>) {
    state.cutout_cancel.store(true, Ordering::Relaxed);
}

#[derive(Serialize)]
struct CutoutPreview {
    url: String,
    /// Top-left corner, in preview pixels.
    x: i32,
    y: i32,
}

fn preview_of(s: &cutout::Session, look: &cutout::Look) -> anyhow::Result<Option<CutoutPreview>> {
    Ok(match s.sticker(look, true) {
        Some((img, (x, y))) => Some(CutoutPreview { url: cutout::png_data_url(&img)?, x, y }),
        None => None,
    })
}

/// Run `f` on the cut-out in progress, off the UI thread, then return its preview.
async fn with_session(
    state: &State<'_, AppState>,
    app: &AppHandle,
    look: cutout::Look,
    f: impl FnOnce(&mut cutout::Session, &mut Option<Arc<cutout::TapModels>>, &[PathBuf]) -> anyhow::Result<()> + Send + 'static,
) -> Res<Option<CutoutPreview>> {
    let shared = state.cutout.clone();
    let dirs = model_dirs(app);
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<Option<CutoutPreview>> {
        let mut st = shared.lock().unwrap();
        let CutoutState { session, tap } = &mut *st;
        let s = session.as_mut().ok_or_else(|| anyhow::anyhow!("No cut-out is open"))?;
        f(s, tap, &dirs)?;
        preview_of(s, &look)
    })
    .await
    .map_err(err)?
    .map_err(err)
}

fn tap_models(tap: &mut Option<Arc<cutout::TapModels>>, dirs: &[PathBuf]) -> anyhow::Result<Arc<cutout::TapModels>> {
    if tap.is_none() {
        *tap = Some(Arc::new(cutout::TapModels::load(dirs)?));
    }
    Ok(tap.clone().unwrap())
}

/// Select by taps: (x, y) in preview pixels and keep/leave out. No taps just gets the picture ready.
#[tauri::command]
async fn cutout_tap(app: AppHandle, state: State<'_, AppState>, points: Vec<(f64, f64, bool)>, look: cutout::Look) -> Res<Option<CutoutPreview>> {
    with_session(&state, &app, look, move |s, tap, dirs| {
        let models = tap_models(tap, dirs)?;
        let k = s.preview_scale;
        let work: Vec<cutout::Point> = points.iter().map(|&(x, y, keep)| (x / k, y / k, keep)).collect();
        if work.is_empty() {
            s.encode(&models)
        } else {
            s.tap(&models, &work)
        }
    })
    .await
}

/// Let the AI find the main subject.
#[tauri::command]
async fn cutout_auto(app: AppHandle, state: State<'_, AppState>, look: cutout::Look) -> Res<Option<CutoutPreview>> {
    with_session(&state, &app, look, |s, _, dirs| {
        let isnet = cutout::load_isnet(dirs)?;
        s.auto(&isnet)
    })
    .await
}

/// The preview again (the softness or outline changed), or with the selection cleared.
#[tauri::command]
async fn cutout_look(app: AppHandle, state: State<'_, AppState>, look: cutout::Look, clear: bool) -> Res<Option<CutoutPreview>> {
    with_session(&state, &app, look, move |s, _, _| {
        if clear {
            s.mask = None;
        }
        Ok(())
    })
    .await
}

#[derive(Serialize)]
struct CutoutDone {
    image: ImageInfo,
    /// The sticker's top-left corner in work pixels (may be negative), and work pixels per original pixel.
    x: i32,
    y: i32,
    work_scale: f64,
}

/// Make the full-size sticker and store it as a picture for a new layer.
#[tauri::command]
async fn cutout_finish(state: State<'_, AppState>, look: cutout::Look, name: String) -> Res<Option<CutoutDone>> {
    let shared = state.cutout.clone();
    let store = state.store.clone();
    tauri::async_runtime::spawn_blocking(move || -> anyhow::Result<Option<CutoutDone>> {
        let st = shared.lock().unwrap();
        let s = st.session.as_ref().ok_or_else(|| anyhow::anyhow!("No cut-out is open"))?;
        let Some((img, (x, y))) = s.sticker(&look, false) else { return Ok(None) };
        let (id, stored) = store.add(cutout::png_bytes(&img)?, &name, "")?;
        Ok(Some(CutoutDone {
            image: ImageInfo { id, name: stored.name.clone(), width: stored.width, height: stored.height },
            x,
            y,
            work_scale: s.work_scale,
        }))
    })
    .await
    .map_err(err)?
    .map_err(err)
}

/// The cut-out window closed: let go of the picture and the models.
#[tauri::command]
fn cutout_end(state: State<'_, AppState>) {
    state.cutout_cancel.store(true, Ordering::Relaxed);
    if let Ok(mut st) = state.cutout.try_lock() {
        *st = CutoutState::default();
    }
}

// ---------- window and system ----------

/// Self-test mode: a folder of test pictures (results go in its `out`), if there is one. The page then
/// runs ui/js/selftest.js instead of waiting for the user. The folder is in SHELLCRAFT_SELFTEST.
#[tauri::command]
fn self_test() -> Option<String> {
    std::env::var("SHELLCRAFT_SELFTEST").ok().filter(|d| Path::new(d).is_dir())
}

/// Messages from the page (errors), for troubleshooting.
#[tauri::command]
fn log(msg: String) {
    eprintln!("[page] {msg}");
    // During a self-test, also into its out\log.txt (a Windows app has no stderr to read).
    if let Some(dir) = self_test() {
        use std::io::Write;
        let out = Path::new(&dir).join("out");
        let _ = std::fs::create_dir_all(&out);
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(out.join("log.txt")) {
            let _ = writeln!(f, "{msg}");
        }
    }
}

#[tauri::command]
fn set_dirty(state: State<'_, AppState>, dirty: bool) {
    state.dirty.store(dirty, Ordering::Relaxed);
}

/// The page asked about unsaved changes and the user chose to close anyway.
#[tauri::command]
fn close_app(app: AppHandle, state: State<'_, AppState>) {
    state.closing.store(true, Ordering::Relaxed);
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.close();
    }
}

/// A file the app was started with (a double-clicked project or picture).
#[tauri::command]
fn startup_file(state: State<'_, AppState>) -> Option<String> {
    state.startup.lock().unwrap().take()
}

/// Open a saved file with its usual app, or show it in Explorer.
#[tauri::command]
fn reveal(path: String, open: bool) -> Res<()> {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const NO_WINDOW: u32 = 0x0800_0000;
        let mut cmd = if open {
            let mut c = std::process::Command::new("cmd");
            // Always quoted: cmd would take a bare & in the name as the end of it.
            c.raw_arg(format!("/c start \"\" \"{path}\""));
            c
        } else {
            let mut c = std::process::Command::new("explorer");
            c.raw_arg(format!("/select,\"{path}\""));
            c
        };
        cmd.creation_flags(NO_WINDOW).spawn().map_err(err)?;
    }
    #[cfg(not(windows))]
    let _ = (path, open);
    Ok(())
}

// ---------- pictures for the page ----------

/// `img://localhost/<id>` (http://img.localhost/<id> on Windows): a stored picture's bytes.
fn serve_image(store: &ImageStore, uri: &str) -> Response<Cow<'static, [u8]>> {
    let id = uri.rsplit('/').next().unwrap_or("").split('?').next().unwrap_or("");
    match store.get(id) {
        Some(img) => {
            Response::builder()
                .header(header::CONTENT_TYPE, images::mime(&img.bytes))
                .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
                .header(header::CACHE_CONTROL, "max-age=31536000, immutable")
                .body(Cow::Owned(img.bytes.as_ref().clone()))
                .unwrap()
        }
        None => Response::builder().status(StatusCode::NOT_FOUND).body(Cow::Borrowed(&b""[..])).unwrap(),
    }
}

pub fn run() {
    let state = AppState::default();
    *state.startup.lock().unwrap() = std::env::args().skip(1).find(|a| Path::new(a).is_file());
    let store = state.store.clone();
    tauri::Builder::default()
        .manage(state)
        .register_uri_scheme_protocol("img", move |_ctx, request| serve_image(&store, &request.uri().to_string()))
        .setup(|app| {
            // The self-test keeps its copies apart from the user's own.
            let root = match self_test() {
                Some(d) => Some(Path::new(&d).join("out").join("recovery")),
                None => app.path().app_local_data_dir().ok().map(|d| d.join("recovery")),
            };
            if let Some(root) = root {
                let state = app.state::<AppState>();
                *state.left.lock().unwrap() = recovery::left_behind(&root);
                match Recovery::new(&root) {
                    Ok(r) => *state.recovery.lock().unwrap() = Some(r),
                    Err(e) => eprintln!("No copy of unsaved designs will be kept: {e:#}"),
                }
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let state = window.state::<AppState>();
                if state.dirty.load(Ordering::Relaxed) && !state.closing.load(Ordering::Relaxed) {
                    api.prevent_close();
                    let _ = window.emit("close-requested", ());
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            init,
            layout,
            add_image,
            add_image_path,
            add_image_url,
            keep_images,
            export,
            sheet_fit,
            autosave,
            recovery_count,
            recovery_open,
            recovery_done,
            save_project,
            open_project,
            open_project_bytes,
            set_dirty,
            log,
            self_test,
            close_app,
            startup_file,
            reveal,
            cutout_begin,
            cutout_download,
            cutout_cancel,
            cutout_tap,
            cutout_auto,
            cutout_look,
            cutout_finish,
            cutout_end,
        ])
        .build(tauri::generate_context!())
        .expect("error while starting Shellcraft")
        .run(|app, event| {
            if let RunEvent::Exit = event {
                let state = app.state::<AppState>();
                // Ending with unsaved changes nobody was asked about (Windows shutting down): keep the copy.
                if !state.dirty.load(Ordering::Relaxed) || state.closing.load(Ordering::Relaxed) {
                    if let Some(r) = state.recovery.lock().unwrap().take() {
                        r.finish();
                    }
                }
            }
        });
}
