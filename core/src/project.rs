//! Project files: `.shellcraft` (this app) and `.ipodinsert` (the earlier Python version).
//!
//! Version 5 (this app) embeds every picture once, as its original file, so a project keeps working
//! when the photos are moved and opens on a phone. Versions 1-4 (the Python app) stored pictures by
//! path, and only AI cut-outs inside the file; they still open, finding pictures by their saved path
//! or relative to the project.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use anyhow::{anyhow, Context, Result};
use base64::Engine;
use serde_json::{json, Map, Value};

use crate::doc::{Document, Layer, Placement, Stacks, PIECES};
use crate::geometry::{FitOptions, Geometry};
use crate::images::{ImageStore, StoredImage};

pub const APP_NAME: &str = "Shellcraft";
pub const VERSION: u32 = 5;

/// The parts of a project that are about the app rather than the design (print settings, preview
/// look, which layer was selected). Passed through as JSON.
pub const EXTRA_KEYS: [&str; 7] = ["preset", "selected", "active", "preview", "print", "png_dpi", "svg_art"];

pub struct Loaded {
    pub doc: Document,
    pub extras: Value,
    /// Pictures that couldn't be found (by path or name).
    pub missing: Vec<String>,
}

fn b64() -> base64::engine::GeneralPurpose {
    base64::engine::general_purpose::STANDARD
}

fn stem(p: &str) -> String {
    Path::new(p).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_else(|| "Layer".into())
}

/// Read a project from `bytes`. See [`load_with`].
pub fn load(bytes: &[u8], dir: Option<&Path>, store: &ImageStore, read: &dyn Fn(&Path) -> Option<Vec<u8>>) -> Result<Loaded> {
    load_with(bytes, dir, store, read, &|_| None)
}

/// Read a project. `dir` is the project's folder (for relative picture paths); `read` reads a file
/// from disk. `kept` gets a picture that's stored beside the project instead of in it (see recovery.rs;
/// a project file itself is never trusted to name one).
pub fn load_with(
    bytes: &[u8],
    dir: Option<&Path>,
    store: &ImageStore,
    read: &dyn Fn(&Path) -> Option<Vec<u8>>,
    kept: &dyn Fn(&str) -> Option<Vec<u8>>,
) -> Result<Loaded> {
    let data: Value = serde_json::from_slice(bytes).context("This isn't an iPod insert project")?;
    let mut geometry: Geometry =
        serde_json::from_value(data.get("geometry").cloned().ok_or_else(|| anyhow!("The project has no geometry"))?)
            .context("The project's geometry is unreadable")?;
    geometry.lower_top_shell.get_or_insert(geometry.lower_top); // one value served both widths before 0.1.2
    let opts_v = data.get("options").cloned().unwrap_or(json!({}));
    let mut options: FitOptions = serde_json::from_value(opts_v.clone()).context("The project's options are unreadable")?;
    if opts_v.get("lower_fit").is_none() {
        options.lower_fit = "shell".into(); // projects from before the frame option used the full shell width
    }

    let mut missing = Vec::new();
    let mut stacks = Stacks::default();

    if let Some(images) = data.get("images").and_then(|v| v.as_object()) {
        // v5: pictures embedded once, layers refer to them by id.
        let mut ids: HashMap<String, String> = HashMap::new();
        for (old, it) in images {
            let name = it.get("name").and_then(|v| v.as_str()).unwrap_or("Picture");
            let path = it.get("path").and_then(|v| v.as_str()).unwrap_or("");
            let bytes = it.get("data").and_then(|v| v.as_str()).and_then(|s| b64().decode(s).ok())
                .or_else(|| it.get("file").and_then(|v| v.as_str()).and_then(kept));
            match bytes.map(|b| store.add(b, name, path)) {
                Some(Ok((id, _))) => {
                    ids.insert(old.clone(), id);
                }
                _ => missing.push(name.to_string()),
            }
        }
        for (key, _) in PIECES {
            for it in data.pointer(&format!("/stacks/{key}")).and_then(|v| v.as_array()).into_iter().flatten() {
                let mut layer: Layer = match serde_json::from_value(it.clone()) {
                    Ok(l) => l,
                    Err(_) => continue,
                };
                match ids.get(&layer.image) {
                    Some(id) => {
                        layer.image = id.clone();
                        stacks.get_mut(key).push(layer);
                    }
                    None => missing.push(layer.name.clone()),
                }
            }
        }
    } else {
        // v1-v4: pictures by path (cut-outs embedded as PNG).
        let mut items: HashMap<&str, Vec<Value>> = PIECES.iter().map(|(k, _)| (*k, Vec::new())).collect();
        if let Some(st) = data.get("stacks").and_then(|v| v.as_object()) {
            for (key, _) in PIECES {
                items.get_mut(key).unwrap().extend(st.get(key).and_then(|v| v.as_array()).cloned().unwrap_or_default());
            }
        } else if let Some(layers) = data.get("layers").and_then(|v| v.as_array()) {
            // v3: one list, each layer tagged with the piece it printed on
            for it in layers {
                let key = match it.get("target").and_then(|v| v.as_str()) {
                    Some("wheel") => "wheel",
                    Some("button") => "button",
                    _ => "panel",
                };
                items.get_mut(key).unwrap().push(it.clone());
            }
        } else {
            // v1/v2: one picture plus an optional centre-button picture
            if let Some(p) = data.get("image_path").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                items.get_mut("panel").unwrap().push(json!({
                    "name": stem(p), "path": p, "relpath": data.get("image_relpath").cloned().unwrap_or(json!("")),
                    "placement": data.get("placement").cloned().unwrap_or(json!({})),
                }));
            }
            if let Some(p) = data.get("button_image_path").and_then(|v| v.as_str()).filter(|s| !s.is_empty()) {
                // v2 stored the button picture relative to the button centre
                let mut bp: Placement = serde_json::from_value(data.get("button_placement").cloned().unwrap_or(json!({}))).unwrap_or_default();
                bp.cx += geometry.wheel_cx;
                bp.cy += geometry.wheel_cy;
                items.get_mut("button").unwrap().push(json!({
                    "name": stem(p), "path": p, "relpath": data.get("button_image_relpath").cloned().unwrap_or(json!("")),
                    "placement": serde_json::to_value(&bp)?,
                }));
            }
        }
        for (key, _) in PIECES {
            for it in &items[key] {
                let path = it.get("path").and_then(|v| v.as_str()).unwrap_or("");
                let rel = it.get("relpath").and_then(|v| v.as_str()).unwrap_or("");
                let name = it.get("name").and_then(|v| v.as_str()).map(str::to_string).unwrap_or_else(|| stem(path));
                let mut candidates: Vec<PathBuf> = Vec::new();
                if !path.is_empty() {
                    candidates.push(PathBuf::from(path));
                }
                if let (Some(d), false) = (dir, rel.is_empty()) {
                    candidates.push(d.join(rel));
                }
                let mut added = None;
                for c in &candidates {
                    if let Some(bytes) = read(c) {
                        if let Ok(r) = store.add(bytes, &name, &c.to_string_lossy()) {
                            added = Some(r);
                            break;
                        }
                    }
                }
                if added.is_none() {
                    if let Some(bytes) = it.get("png").and_then(|v| v.as_str()).and_then(|s| b64().decode(s).ok()) {
                        added = store.add(bytes, &name, "").ok();
                    }
                }
                let Some((id, _)) = added else {
                    missing.push(if path.is_empty() { name } else { path.to_string() });
                    continue;
                };
                let placement: Placement =
                    serde_json::from_value(it.get("placement").cloned().unwrap_or(json!({}))).unwrap_or_default();
                stacks.get_mut(key).push(Layer {
                    name,
                    image: id,
                    placement,
                    opacity: it.get("opacity").and_then(|v| v.as_f64()).unwrap_or(1.0),
                    visible: it.get("visible").and_then(|v| v.as_bool()).unwrap_or(true),
                    adjust: Default::default(),
                    text: None,
                });
            }
        }
    }

    let doc = Document {
        geometry,
        options,
        stacks,
        fill_background: data.get("fill_background").and_then(|v| v.as_bool()).unwrap_or(false),
        background: data.get("background").and_then(|v| v.as_str()).unwrap_or("#ffffff").to_string(),
        art_opacity: data.get("art_opacity").and_then(|v| v.as_f64()).unwrap_or(1.0),
    };
    let mut extras = Map::new();
    for k in EXTRA_KEYS {
        if let Some(v) = data.get(k) {
            extras.insert(k.to_string(), v.clone());
        }
    }
    Ok(Loaded { doc, extras: Value::Object(extras), missing })
}

/// Write a project (version 5) with every picture it uses embedded once.
pub fn save(doc: &Document, store: &ImageStore, extras: &Value) -> Result<Vec<u8>> {
    let data = to_json(doc, store, extras, &mut |img| Ok(("data", b64().encode(img.bytes.as_slice()))))?;
    Ok(serde_json::to_vec(&Value::Object(data))?)
}

/// A project as JSON. `picture` says how each picture is kept: a key and its value.
pub(crate) fn to_json(
    doc: &Document,
    store: &ImageStore,
    extras: &Value,
    picture: &mut dyn FnMut(&StoredImage) -> Result<(&'static str, String)>,
) -> Result<Map<String, Value>> {
    let mut used: Vec<&str> = Vec::new();
    let mut seen = HashSet::new();
    for (_, l) in doc.stacks.all() {
        if seen.insert(l.image.as_str()) {
            used.push(&l.image);
        }
    }
    let mut images = Map::new();
    for id in used {
        let img = store.get(id).ok_or_else(|| anyhow!("A picture is missing from memory ({id})"))?;
        let (key, kept) = picture(&img)?;
        images.insert(id.to_string(), json!({ "name": img.name, "path": img.path, key: kept }));
    }
    let mut data = Map::new();
    data.insert("app".into(), json!(APP_NAME));
    data.insert("version".into(), json!(VERSION));
    if let Some(ex) = extras.as_object() {
        for k in EXTRA_KEYS {
            if let Some(v) = ex.get(k) {
                data.insert(k.to_string(), v.clone());
            }
        }
    }
    data.insert("geometry".into(), serde_json::to_value(&doc.geometry)?);
    data.insert("options".into(), serde_json::to_value(&doc.options)?);
    data.insert("images".into(), Value::Object(images));
    data.insert("stacks".into(), serde_json::to_value(&doc.stacks)?);
    data.insert("fill_background".into(), json!(doc.fill_background));
    data.insert("background".into(), json!(doc.background));
    data.insert("art_opacity".into(), json!(doc.art_opacity));
    Ok(data)
}
