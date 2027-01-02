//! Adjustments, sheets, printer correction, project extras and recovery.

use std::path::{Path, PathBuf};

use serde_json::{json, Value};
use shellcraft_core::doc::{Adjust, Document, Layer, Placement, PrintOptions};
use shellcraft_core::geometry::RRect;
use shellcraft_core::recovery::{left_behind, Recovery};
use shellcraft_core::render::{sheet_cells, sheet_pack};
use shellcraft_core::{pdf, project, raster, ImageStore};

fn shared() -> Value {
    let p = Path::new(env!("CARGO_MANIFEST_DIR")).join("../tests/reference/shared.json");
    serde_json::from_slice(&std::fs::read(p).unwrap()).unwrap()
}

fn png(rgba: [u8; 4], size: u32) -> Vec<u8> {
    let mut out = std::io::Cursor::new(Vec::new());
    image::RgbaImage::from_pixel(size, size, image::Rgba(rgba)).write_to(&mut out, image::ImageFormat::Png).unwrap();
    out.into_inner()
}

/// A design with one flat-coloured picture covering the whole panel.
fn design(store: &ImageStore, rgba: [u8; 4]) -> Document {
    let (id, _) = store.add(png(rgba, 100), "flat.png", "").unwrap();
    let mut doc: Document = serde_json::from_value(json!({
        "geometry": shapes_case()["geometry"], "options": shapes_case()["options"], "stacks": {}, "fill_background": false, "background": "#000000", "art_opacity": 1.0
    }))
    .unwrap();
    doc.stacks.panel.push(Layer {
        name: "flat".into(),
        image: id,
        placement: Placement { cx: 31.0, cy: 52.0, scale: 2.0, rotation: 0.0, flip_h: false, flip_v: false },
        opacity: 1.0,
        visible: true,
        adjust: Adjust::default(),
        text: None,
    });
    doc
}

fn shapes_case() -> Value {
    let p = Path::new(env!("CARGO_MANIFEST_DIR")).join("../tests/reference/shapes.json");
    serde_json::from_slice::<Vec<Value>>(&std::fs::read(p).unwrap()).unwrap().remove(0)
}

fn temp(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("shellcraft-test-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d
}

#[test]
fn adjustments() {
    for c in shared()["adjust"].as_array().unwrap() {
        let a: Adjust = serde_json::from_value(c["adjust"].clone()).unwrap();
        let v = |k: &str| -> Vec<u8> { serde_json::from_value(c[k].clone()).unwrap() };
        let mut px = v("in");
        px.push(77);
        a.apply(&mut px);
        for (got, want) in px.iter().zip(v("out")) {
            assert!(got.abs_diff(want) <= 1, "{c}: got {px:?}");
        }
        assert_eq!(px[3], 77, "transparency is left alone");
    }
}

#[test]
fn adjustments_reach_the_exports() {
    let store = ImageStore::default();
    let mut doc = design(&store, [200, 40, 90, 255]);
    let grey = Adjust { saturation: -100.0, ..Default::default() };
    // The same picture twice, one of them grey and on top but half the size.
    let mut top = doc.stacks.panel[0].clone();
    top.adjust = grey;
    top.placement.scale = 0.2;
    (top.placement.cx, top.placement.cy) = (10.0, 95.0); // clear of the holes
    doc.stacks.panel.push(top);
    let (bytes, w, h) = raster::export_png(&doc, &store, 100.0, None, false).unwrap();
    let img = image::load_from_memory(&bytes).unwrap().into_rgba8();
    assert_eq!(img.dimensions(), (w, h));
    let count = |rgb: [u8; 3]| img.pixels().filter(|p| p.0[..3] == rgb && p.0[3] == 255).count();
    assert!(count([200, 40, 90]) > 1000, "the original keeps its colours");
    assert!(count([78, 78, 78]) > 500, "the copy is grey");
    // The PDF holds two pictures for it, not one.
    let (pdf, _) = pdf::export_pdf(&doc, &store, &PrintOptions::default(), true).unwrap();
    let images = |b: &[u8]| b.windows(14).filter(|w| w == b"/Subtype /Imag").count();
    assert_eq!(images(&pdf), 2);
}

#[test]
fn sheets() {
    for c in shared()["sheet"].as_array().unwrap() {
        let boxes: Vec<RRect> = c["boxes"].as_array().unwrap().iter().map(|b| RRect { x: b[0].as_f64().unwrap(), y: b[1].as_f64().unwrap(), w: b[2].as_f64().unwrap(), h: b[3].as_f64().unwrap(), r: 0.0, rt: None }).collect();
        let at = sheet_pack(&boxes, c["page"][0].as_f64().unwrap(), c["page"][1].as_f64().unwrap(), c["marks"].as_bool().unwrap());
        for (got, want) in at.iter().zip(c["at"].as_array().unwrap()) {
            let same = match got {
                None => want.is_null(),
                Some((x, y)) => !want.is_null() && (x - want[0].as_f64().unwrap()).abs() < 1e-9 && (y - want[1].as_f64().unwrap()).abs() < 1e-9,
            };
            assert!(same, "{c}: got {at:?}");
        }
    }
}

#[test]
fn equal_sets_land_where_they_always_did() {
    let s = design(&ImageStore::default(), [0, 0, 0, 255]).shapes();
    for (w, h) in [(215.9, 279.4), (210.0, 297.0)] {
        for marks in [false, true] {
            for n in 1..=8 {
                let old = sheet_cells(&s, 0.5, w, h, n, marks);
                let new: Vec<_> = sheet_pack(&vec![s.art_bounds(0.5); n as usize], w, h, marks).into_iter().flatten().collect();
                assert_eq!(old.len(), new.len(), "{n} copies");
                for (a, b) in old.iter().zip(&new) {
                    assert!((a.0 - b.0).abs() < 1e-9 && (a.1 - b.1).abs() < 1e-9, "{n} copies: {a:?} {b:?}");
                }
            }
        }
    }
}

#[test]
fn printer_correction() {
    let po = |bar_mm| PrintOptions { bar_mm, ..Default::default() };
    assert_eq!(po(50.0).correction(), 1.0);
    assert!((po(49.0).correction() - 50.0 / 49.0).abs() < 1e-12);
    assert_eq!(po(20.0).correction(), 1.0, "nonsense is ignored");
    // Settings saved by older versions have no such field.
    let mut old = serde_json::to_value(po(48.0)).unwrap();
    old.as_object_mut().unwrap().remove("bar_mm");
    assert_eq!(serde_json::from_value::<PrintOptions>(old).unwrap().bar_mm, 50.0);
    // It works alongside a second design, and never changes how many fit.
    let store = ImageStore::default();
    let (a, b) = (design(&store, [255, 0, 0, 255]), design(&store, [0, 0, 255, 255]));
    let n = |bar| pdf::export_sheet(&[(&a, 1), (&b, 2)], &store, &po(bar), true).unwrap().1;
    assert_eq!((n(50.0), n(49.0)), (3, 3));
}

#[test]
fn projects_keep_text_and_adjustments() {
    let store = ImageStore::default();
    let mut doc = design(&store, [1, 2, 3, 255]);
    let plain = project::save(&doc, &store, &json!({})).unwrap();
    assert!(!String::from_utf8_lossy(&plain).contains("adjust"), "older versions see nothing new");
    doc.stacks.panel[0].adjust = Adjust { brightness: 12.0, contrast: -5.0, saturation: 0.0 };
    doc.stacks.panel[0].text = Some(json!({ "text": "Hi\nthere", "px": 812.5 }));
    let back = project::load(&project::save(&doc, &store, &json!({})).unwrap(), None, &store, &|_| None).unwrap();
    let l = &back.doc.stacks.panel[0];
    assert_eq!((&l.adjust, &l.text), (&doc.stacks.panel[0].adjust, &doc.stacks.panel[0].text));
}

#[test]
fn recovery() {
    let root = temp("recovery");
    let store = ImageStore::default();
    let doc = design(&store, [9, 8, 7, 255]);
    let project = json!({ "path": "", "name": "My design" });
    let pictures = |r: &Path| std::fs::read_dir(r).unwrap().flatten().flat_map(|d| std::fs::read_dir(d.path()).unwrap().flatten()).filter(|f| f.file_name().to_string_lossy().starts_with("picture-")).count();

    let mut r = Recovery::new(&root).unwrap();
    r.save(&doc, &store, &json!({}), &project).unwrap();
    r.save(&doc, &store, &json!({}), &project).unwrap();
    assert_eq!(pictures(&root), 1);
    assert!(left_behind(&root).is_empty(), "a running app's design isn't offered");

    drop(r); // a crash: the lock goes, the files stay
    let left = left_behind(&root);
    assert_eq!(left.len(), 1);
    assert!(left_behind(&root).is_empty(), "another window can't take it too");
    let other = ImageStore::default();
    let (loaded, was) = left[0].load(&other).unwrap();
    assert_eq!(was, project);
    assert!(loaded.missing.is_empty());
    let id = &loaded.doc.stacks.panel[0].image;
    assert_eq!(other.get(id).unwrap().bytes, store.get(&doc.stacks.panel[0].image).unwrap().bytes);
    left.into_iter().for_each(|l| l.discard());
    assert_eq!(std::fs::read_dir(&root).unwrap().count(), 0);

    // Saved, then closed or crashed: nothing to offer.
    let mut r = Recovery::new(&root).unwrap();
    r.save(&doc, &store, &json!({}), &project).unwrap();
    r.clear().unwrap();
    assert_eq!(pictures(&root), 0);
    drop(r);
    assert!(left_behind(&root).is_empty());
    let mut r = Recovery::new(&root).unwrap();
    r.save(&doc, &store, &json!({}), &project).unwrap();
    r.finish();
    assert_eq!(std::fs::read_dir(&root).unwrap().count(), 0);
    std::fs::remove_dir_all(&root).unwrap();
}

/// Only a recovery folder can name a picture kept in a file; a project someone sends can't.
#[test]
fn projects_cannot_point_at_files() {
    let store = ImageStore::default();
    let doc = design(&store, [9, 8, 7, 255]);
    let mut v: Value = serde_json::from_slice(&project::save(&doc, &store, &json!({})).unwrap()).unwrap();
    for img in v["images"].as_object_mut().unwrap().values_mut() {
        *img = json!({ "name": "x", "path": "", "file": "/etc/hostname" });
    }
    let l = project::load(&serde_json::to_vec(&v).unwrap(), None, &store, &|_| None).unwrap();
    assert!(l.doc.stacks.panel.is_empty() && !l.missing.is_empty());
}

#[test]
fn tiffs_become_pngs() {
    let mut tiff = std::io::Cursor::new(Vec::new());
    image::RgbImage::from_pixel(30, 20, image::Rgb([200, 80, 40])).write_to(&mut tiff, image::ImageFormat::Tiff).unwrap();
    let (_, img) = ImageStore::default().add(tiff.into_inner(), "scan", "").unwrap();
    assert_eq!((img.width, img.height), (30, 20));
    assert_eq!(shellcraft_core::images::mime(&img.bytes), "image/png", "the page can't show a TIFF");
    assert_eq!(shellcraft_core::images::decode(&img.bytes).unwrap().get_pixel(5, 5).0, [200, 80, 40, 255]);
}
