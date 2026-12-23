//! Checks the Rust engine against reference output from the original Python app.
//!   cargo run --release -p shellcraft-core --example parity -- tests/reference target/parity
//! tests/reference holds shapes.json (cut shapes for 144 option combinations) and three test projects
//! with the Python app's PNG and SVG exports. The PDFs this writes can be compared by eye.

use std::path::{Path, PathBuf};

use shellcraft_core::doc::{PrintOptions, Rgba};
use shellcraft_core::geometry::{check_shapes, cut_shapes, svg_circle_path, svg_rrect_path, FitOptions, Geometry};
use shellcraft_core::render::sheet_capacity;
use shellcraft_core::{pdf, project, raster, svg, ImageStore};
use serde_json::Value;

fn close(a: &Value, b: &Value, path: &str, bad: &mut Vec<String>) {
    match (a, b) {
        (Value::Number(x), Value::Number(y)) => {
            if (x.as_f64().unwrap() - y.as_f64().unwrap()).abs() > 1e-9 {
                bad.push(format!("{path}: rust {x} vs python {y}"));
            }
        }
        (Value::Object(x), Value::Object(y)) => {
            for (k, v) in y {
                close(x.get(k).unwrap_or(&Value::Null), v, &format!("{path}.{k}"), bad);
            }
        }
        _ if a != b => bad.push(format!("{path}: rust {a} vs python {b}")),
        _ => {}
    }
}

fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let (refdir, out) = (PathBuf::from(&args[1]), PathBuf::from(&args[2]));
    std::fs::create_dir_all(&out)?;

    // ---- geometry
    let cases: Vec<Value> = serde_json::from_slice(&std::fs::read(refdir.join("shapes.json"))?)?;
    let mut bad = Vec::new();
    for (i, c) in cases.iter().enumerate() {
        let g: Geometry = serde_json::from_value(c["geometry"].clone())?;
        let o: FitOptions = serde_json::from_value(c["options"].clone())?;
        let s = cut_shapes(&g, &o);
        let tag = format!("case {i} ({} {} {})", g.name, o.coverage, o.lower_fit);
        close(&serde_json::to_value(&s)?, &c["shapes"], &format!("{tag} shapes"), &mut bad);
        let bx = s.art_bounds(o.bleed);
        close(&serde_json::json!({"x": bx.x, "y": bx.y, "w": bx.w, "h": bx.h}), &c["art_bounds"], &format!("{tag} bounds"), &mut bad);
        close(&serde_json::to_value(check_shapes(&s))?, &c["problems"], &format!("{tag} problems"), &mut bad);
        for paper in ["Letter", "A4"] {
            for marks in [false, true] {
                let want = &c["capacity"][format!("{paper}/{}", if marks { "True" } else { "False" })];
                let got = sheet_capacity(&s, o.bleed, paper, marks);
                if want.as_u64() != Some(got as u64) {
                    bad.push(format!("{tag} capacity {paper}/{marks}: rust {got} vs python {want}"));
                }
            }
        }
        if svg_rrect_path(&s.outline) != c["svg_outline"].as_str().unwrap_or("") {
            bad.push(format!("{tag} svg outline: {} vs {}", svg_rrect_path(&s.outline), c["svg_outline"]));
        }
        if let Some(w) = s.wheel {
            if svg_circle_path(&w) != c["svg_wheel"].as_str().unwrap_or("") {
                bad.push(format!("{tag} svg wheel"));
            }
        }
    }
    println!("geometry: {} cases, {} differences", cases.len(), bad.len());
    for b in bad.iter().take(15) {
        println!("  {b}");
    }

    // ---- designs
    for name in ["A", "B", "C"] {
        let store = ImageStore::default();
        let proj = refdir.join(format!("{name}.ipodinsert"));
        let loaded = project::load(&std::fs::read(&proj)?, proj.parent(), &store, &|p: &Path| std::fs::read(p).ok())?;
        let po: PrintOptions = serde_json::from_value(loaded.extras["print"].clone())?;
        let doc = &loaded.doc;
        let mirror = name == "C";
        let t = std::time::Instant::now();
        let (png, w, h) = raster::export_png(doc, &store, 300.0, Some(Rgba::hex(&po.guide_color)), mirror)?;
        let png_ms = t.elapsed().as_millis();
        std::fs::write(out.join(format!("{name}_rs.png")), &png)?;
        let t = std::time::Instant::now();
        let (pdfb, n) = pdf::export_pdf(doc, &store, &po, true)?;
        let pdf_ms = t.elapsed().as_millis();
        std::fs::write(out.join(format!("{name}_rs.pdf")), &pdfb)?;
        let (fit, _) = pdf::export_pdf(doc, &store, &po, false)?;
        std::fs::write(out.join(format!("{name}_rs_fit.pdf")), &fit)?;
        let s = svg::export_svg(doc, &store, false, mirror, &po.guide_color, 300.0)?;
        std::fs::write(out.join(format!("{name}_rs.svg")), &s)?;
        let py_svg = std::fs::read_to_string(refdir.join(format!("{name}_py.svg")))?;
        let svg_same = s.replace('\r', "").trim() == py_svg.replace('\r', "").trim();

        // Pixel comparison with the Python PNG.
        let a = image::load_from_memory(&png)?.into_rgba8();
        let b = image::open(refdir.join(format!("{name}_py.png")))?.into_rgba8();
        let summary = if a.dimensions() != b.dimensions() {
            format!("size differs: rust {:?} python {:?}", a.dimensions(), b.dimensions())
        } else {
            let mut sum = 0u64;
            let mut over = 0u64;
            let mut diff = image::RgbaImage::new(w, h);
            for (x, y, pa) in a.enumerate_pixels() {
                let pb = b.get_pixel(x, y);
                // Compare as straight colour over white, so transparent pixels compare as white.
                let over_white = |p: &image::Rgba<u8>, c: usize| {
                    let al = p[3] as f64 / 255.0;
                    p[c] as f64 * al + 255.0 * (1.0 - al)
                };
                let d = (0..3).map(|c| (over_white(pa, c) - over_white(pb, c)).abs()).fold(0.0, f64::max) as u64;
                sum += d;
                if d > 24 {
                    over += 1;
                }
                let v = (d * 4).min(255) as u8;
                diff.put_pixel(x, y, image::Rgba([v, v, v, 255]));
            }
            diff.save(out.join(format!("{name}_diff.png")))?;
            let px = (w * h) as f64;
            format!("mean diff {:.2}/255, {:.2}% of pixels differ by > 24", sum as f64 / px, over as f64 * 100.0 / px)
        };
        println!(
            "design {name}: {} layers, missing {:?}; PNG {w}x{h} in {png_ms} ms: {summary}; PDF {n} copies, {} KB in {pdf_ms} ms; SVG {}",
            doc.stacks.all().count(),
            loaded.missing,
            pdfb.len() / 1024,
            if svg_same { "identical" } else { "differs" }
        );
    }
    Ok(())
}
