//! The SVG cut file: cut paths in real millimetres, with an optional artwork layer. Its canvas matches
//! the PNG export, so both line up when imported at the same position.

use anyhow::Result;
use base64::Engine;

use crate::doc::Document;
use crate::geometry::{svg_circle_path, svg_rrect_path, Circle, RRect};
use crate::images::ImageStore;
use crate::raster::{encode_png, render_image};
use crate::render::GUIDE_WIDTH_MM;

fn esc(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

pub fn export_svg(doc: &Document, store: &ImageStore, include_art: bool, mirror: bool, guide_color: &str, art_dpi: f64) -> Result<String> {
    let s = doc.shapes();
    let bx = s.art_bounds(doc.options.bleed);
    let (ox, oy) = (bx.x, bx.y);
    let shift = |r: RRect| RRect { x: r.x - ox, y: r.y - oy, ..r };
    let shift_c = |c: Circle| Circle { cx: c.cx - ox, cy: c.cy - oy, d: c.d };
    let mut cut = vec![("outline", svg_rrect_path(&shift(s.outline)))];
    if let Some(sc) = s.screen {
        cut.push(("screen", svg_rrect_path(&shift(sc))));
    }
    if let Some(w) = s.wheel {
        cut.push(("wheel", svg_circle_path(&shift_c(w))));
    }
    if let Some(wp) = s.wheel_piece {
        cut.push(("wheel-piece-outer", svg_circle_path(&shift_c(wp.outer()))));
        if wp.hole_d > 0.0 {
            cut.push(("wheel-piece-inner", svg_circle_path(&shift_c(wp.inner()))));
        }
    }
    if let Some(b) = s.button {
        cut.push(("centre-button", svg_circle_path(&shift_c(b))));
    }
    let (w, h) = (bx.w, bx.h);
    let cut_transform = if mirror { format!(r#" transform="matrix(-1 0 0 1 {w:.3} 0)""#) } else { String::new() };

    let mut parts = vec![
        r#"<?xml version="1.0" encoding="UTF-8"?>"#.to_string(),
        format!(
            r#"<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="{w:.3}mm" height="{h:.3}mm" viewBox="0 0 {w:.3} {h:.3}">"#
        ),
        format!("  <title>{} insert</title>", esc(&doc.geometry.name)),
    ];
    if include_art {
        let (pix, _) = render_image(doc, store, art_dpi, None, mirror)?;
        let b64 = base64::engine::general_purpose::STANDARD.encode(encode_png(pix, art_dpi)?);
        parts.push(format!(
            r#"  <g id="artwork"><image x="0" y="0" width="{w:.3}" height="{h:.3}" preserveAspectRatio="none" xlink:href="data:image/png;base64,{b64}"/></g>"#
        ));
    }
    parts.push(format!(r#"  <g id="cut" fill="none" stroke="{}" stroke-width="{GUIDE_WIDTH_MM}"{cut_transform}>"#, esc(guide_color)));
    parts.extend(cut.iter().map(|(id, d)| format!(r#"    <path id="{id}" d="{d}"/>"#)));
    parts.push("  </g>".into());
    parts.push("</svg>".into());
    Ok(parts.join("\n") + "\n")
}
