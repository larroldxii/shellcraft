//! The Rust cut-out against the earlier Python app's masks (onnxruntime) for the same picture and taps.
//!   cargo run --release -p shellcraft-core --example cutout_parity -- <models dir> tests/reference target/cutout
//! <models dir> holds the three .onnx files (the app downloads them into its data folder's `models`).

use std::path::{Path, PathBuf};
use std::time::Instant;

use shellcraft_core::cutout::{self, Look, Session, TapModels};

/// A reference mask, stored as an 8-bit grey PNG.
fn mask_png(dir: &Path, name: &str) -> Vec<f32> {
    let img = image::open(dir.join(format!("{name}.png"))).unwrap().into_luma8();
    img.pixels().map(|p| p[0] as f32 / 255.0).collect()
}

/// Overlap of the "inside" areas (> 0.5) of two masks: intersection over union.
fn iou(a: &[f32], b: &[f32]) -> f64 {
    let (mut i, mut u) = (0u64, 0u64);
    for (x, y) in a.iter().zip(b) {
        let (p, q) = (*x > 0.5, *y > 0.5);
        i += (p && q) as u64;
        u += (p || q) as u64;
    }
    if u == 0 { 1.0 } else { i as f64 / u as f64 }
}

fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let dirs = vec![PathBuf::from(&args[1])];
    let (refd, out) = (Path::new(&args[2]), PathBuf::from(&args[3]));
    std::fs::create_dir_all(&out)?;
    let index: serde_json::Value = serde_json::from_slice(&std::fs::read(refd.join("cutout.json"))?)?;
    let photo = image::open(refd.join("photo.jpg"))?.into_rgba8();

    let mut s = Session::new(&photo);
    println!("work {}x{}, preview {}x{}", s.work.width(), s.work.height(), s.preview.width(), s.preview.height());

    let t = Instant::now();
    let models = TapModels::load(&dirs)?;
    println!("tap models loaded in {} ms", t.elapsed().as_millis());
    let t = Instant::now();
    s.encode(&models)?;
    println!("encoded in {} ms", t.elapsed().as_millis());
    let points: Vec<cutout::Point> = index["points"]
        .as_array()
        .unwrap()
        .iter()
        .map(|p| (p[0].as_f64().unwrap(), p[1].as_f64().unwrap(), p[2].as_i64().unwrap() == 1))
        .collect();
    let t = Instant::now();
    s.tap(&models, &points)?;
    println!("tap mask in {} ms", t.elapsed().as_millis());
    let m = s.mask.as_ref().unwrap();
    println!("tap mask vs Python: IoU {:.4}", iou(&m.data, &mask_png(refd, "tap_mask")));

    let look = Look { softness: 1, outline: Some("#ffffff".into()), thickness: 12 };
    let t = Instant::now();
    let (prev, pos) = s.sticker(&look, true).expect("preview sticker");
    println!("preview sticker {}x{} at {:?} in {} ms", prev.width(), prev.height(), pos, t.elapsed().as_millis());
    prev.save(out.join("tap_preview.png"))?;
    let t = Instant::now();
    let (full, pos) = s.sticker(&look, false).expect("sticker");
    println!("full sticker {}x{} at {:?} in {} ms", full.width(), full.height(), pos, t.elapsed().as_millis());
    full.save(out.join("tap_sticker.png"))?;

    let t = Instant::now();
    let isnet = cutout::load_isnet(&dirs)?;
    println!("isnet loaded in {} ms", t.elapsed().as_millis());
    let t = Instant::now();
    s.auto(&isnet)?;
    println!("auto mask in {} ms", t.elapsed().as_millis());
    println!("auto mask vs Python: IoU {:.4}", iou(&s.mask.as_ref().unwrap().data, &mask_png(refd, "auto_mask")));
    let (auto, pos) = s.sticker(&Look { softness: 0, outline: None, thickness: 12 }, false).expect("auto sticker");
    println!("auto sticker {}x{} at {:?}", auto.width(), auto.height(), pos);
    auto.save(out.join("auto_sticker.png"))?;
    Ok(())
}
