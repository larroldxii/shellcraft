//! Checks the engine against reference output from the original Python app, in tests/reference:
//! shapes.json (cut shapes for 144 option combinations) and three test projects with the Python app's
//! PNG and SVG exports. Writes its own exports to target/parity, to compare by eye.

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

fn reference() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../tests/reference")
}

#[test]
fn shapes_match() -> anyhow::Result<()> {
    let refdir = reference();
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
    assert_eq!(cases.len(), 144);
    assert!(bad.is_empty(), "{} differences:\n{}", bad.len(), bad[..bad.len().min(15)].join("\n"));
    Ok(())
}

#[test]
fn designs_match() -> anyhow::Result<()> {
    let refdir = reference();
    let out = Path::new(env!("CARGO_MANIFEST_DIR")).join("../target/parity");
    std::fs::create_dir_all(&out)?;
    for name in ["A", "B", "C"] {
        let store = ImageStore::default();
        let proj = refdir.join(format!("{name}.ipodinsert"));
        let loaded = project::load(&std::fs::read(&proj)?, proj.parent(), &store, &|p: &Path| std::fs::read(p).ok())?;
        let po: PrintOptions = serde_json::from_value(loaded.extras["print"].clone())?;
        let doc = &loaded.doc;
        let mirror = name == "C";
        let (png, w, h) = raster::export_png(doc, &store, 300.0, Some(Rgba::hex(&po.guide_color)), mirror)?;
        std::fs::write(out.join(format!("{name}_rs.png")), &png)?;
        let (pdfb, n) = pdf::export_pdf(doc, &store, &po, true)?;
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
        assert_eq!(a.dimensions(), b.dimensions(), "{name}: size");
        let (mut sum, mut over) = (0u64, 0u64);
        for (x, y, pa) in a.enumerate_pixels() {
            let pb = b.get_pixel(x, y);
            // Compare as straight colour over white, so transparent pixels compare as white.
            let over_white = |p: &image::Rgba<u8>, c: usize| {
                let al = p[3] as f64 / 255.0;
                p[c] as f64 * al + 255.0 * (1.0 - al)
            };
            let d = (0..3).map(|c| (over_white(pa, c) - over_white(pb, c)).abs()).fold(0.0, f64::max) as u64;
            sum += d;
            over += (d > 24) as u64;
        }
        let px = (w * h) as f64;
        let (mean, share) = (sum as f64 / px, over as f64 * 100.0 / px);
        println!("design {name}: mean difference {mean:.2}/255, {share:.2}% of pixels differ by > 24, {n} copies");
        assert!(loaded.missing.is_empty(), "{name}: missing {:?}", loaded.missing);
        assert!(mean < 1.0 && share < 1.0, "{name}: mean difference {mean}, {share}% of pixels differ");
        assert!(svg_same, "{name}: SVG differs");
    }
    Ok(())
}
