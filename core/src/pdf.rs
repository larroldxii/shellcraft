//! The 1:1 print sheet (and the fit-test sheet) as a PDF.
//!
//! Cut lines stay vectors. Each picture is embedded once, at no more than 600 DPI at its printed
//! size, however many copies use it. "All artwork" opacity uses PDF transparency groups, which
//! composite a piece's background and art together before fading them, as the preview does.

use std::cell::RefCell;
use std::rc::Rc;

use anyhow::Result;
use image::codecs::jpeg::JpegEncoder;
use image::DynamicImage;
use miniz_oxide::deflate::compress_to_vec_zlib;
use pdf_writer::types::LineJoinStyle;
use pdf_writer::{Content, Filter, Finish, Name, Pdf, Rect, Ref, Str, TextStr};

use crate::doc::{mirror_around, paper_size, Adjust, Affine, Document, PrintOptions, Rgba};
use crate::geometry::{RRect, COVERAGE_LOWER, MM_PER_INCH};
use crate::images::{self, ImageStore};
use crate::render::{
    paint_print, sheet_cells, sheet_pack, Path, Seg, Surface, FOOTER_H, LAYER_MAX_DPI, MARK_GAP, MARK_LEN, PAGE_MARGIN,
};

const PT_PER_MM: f64 = 72.0 / MM_PER_INCH;

struct ImgUse {
    id: String,
    adjust: Adjust,
    name: String,
    w: f64,
    h: f64,
    /// Fraction of the picture's pixels needed for 600 DPI at the largest size it's printed.
    keep: f64,
}

#[derive(Default)]
struct Res {
    images: Vec<ImgUse>,
    alphas: Vec<(i32, String)>,
    forms: Vec<(String, Vec<u8>, RRect)>,
}

impl Res {
    fn image(&mut self, id: &str, adjust: &Adjust, w: f64, h: f64, mm_per_px: f64) -> String {
        let keep = (mm_per_px * LAYER_MAX_DPI / MM_PER_INCH).clamp(0.0, 1.0);
        if let Some(u) = self.images.iter_mut().find(|u| u.id == id && u.adjust == *adjust) {
            u.keep = u.keep.max(keep);
            return u.name.clone();
        }
        let name = format!("Im{}", self.images.len() + 1);
        self.images.push(ImgUse { id: id.to_string(), adjust: *adjust, name: name.clone(), w, h, keep });
        name
    }

    /// An ExtGState that sets fill opacity, rounded to 1/1000.
    fn alpha(&mut self, a: f64) -> String {
        let key = (a.clamp(0.0, 1.0) * 1000.0).round() as i32;
        if let Some((_, n)) = self.alphas.iter().find(|(k, _)| *k == key) {
            return n.clone();
        }
        let name = format!("Gs{}", self.alphas.len() + 1);
        self.alphas.push((key, name.clone()));
        name
    }
}

struct PdfSurface {
    content: Content,
    res: Rc<RefCell<Res>>,
    /// Face-mm space -> page-mm space, tracked to know each picture's printed size.
    ctm: Affine,
    stack: Vec<Affine>,
}

impl PdfSurface {
    fn path(&mut self, p: &Path) {
        for s in &p.0 {
            match *s {
                Seg::Move(x, y) => {
                    self.content.move_to(x as f32, y as f32);
                }
                Seg::Line(x, y) => {
                    self.content.line_to(x as f32, y as f32);
                }
                Seg::Cubic(a, b, c, d, e, f) => {
                    self.content.cubic_to(a as f32, b as f32, c as f32, d as f32, e as f32, f as f32);
                }
                Seg::Close => {
                    self.content.close_path();
                }
            }
        }
    }

    fn line(&mut self, x0: f64, y0: f64, x1: f64, y1: f64) {
        self.content.move_to(x0 as f32, y0 as f32).line_to(x1 as f32, y1 as f32);
    }

    fn set_stroke(&mut self, c: Rgba, width: f64) {
        self.content
            .set_stroke_rgb(c.r as f32, c.g as f32, c.b as f32)
            .set_line_width(width as f32)
            .set_line_join(LineJoinStyle::RoundJoin);
    }

    /// Text with its baseline at y (face/page mm, y down) and its size (em) in mm.
    fn text(&mut self, x: f64, baseline: f64, size: f64, bold: bool, s: &str) {
        let bytes: Vec<u8> = s.chars().map(|c| if c.is_ascii() { c as u8 } else { b'?' }).collect();
        self.content
            .set_fill_rgb(0.0, 0.0, 0.0)
            .begin_text()
            .set_font(Name(if bold { b"F2" } else { b"F1" }), size as f32)
            .set_text_matrix([1.0, 0.0, 0.0, -1.0, x as f32, baseline as f32])
            .show(Str(&bytes))
            .end_text();
    }
}

impl Surface for PdfSurface {
    fn save(&mut self) {
        self.stack.push(self.ctm);
        self.content.save_state();
    }

    fn restore(&mut self) {
        if let Some(m) = self.stack.pop() {
            self.ctm = m;
            self.content.restore_state();
        }
    }

    fn transform(&mut self, m: Affine) {
        self.ctm = self.ctm.then(m);
        self.content.transform(m.as_f32());
    }

    fn clip(&mut self, path: &Path) {
        if path.is_empty() {
            return;
        }
        self.path(path);
        self.content.clip_even_odd().end_path();
    }

    fn fill(&mut self, path: &Path, c: Rgba) {
        if path.is_empty() {
            return;
        }
        self.content.set_fill_rgb(c.r as f32, c.g as f32, c.b as f32);
        self.path(path);
        self.content.fill_even_odd();
    }

    fn stroke(&mut self, path: &Path, c: Rgba, width: f64) {
        if path.is_empty() {
            return;
        }
        self.set_stroke(c, width);
        self.path(path);
        self.content.stroke();
    }

    fn image(&mut self, id: &str, w: f64, h: f64, opacity: f64, adjust: &Adjust) {
        if w <= 0.0 || h <= 0.0 || opacity <= 0.0 {
            return;
        }
        let name = self.res.borrow_mut().image(id, adjust, w, h, self.ctm.scale_factor());
        self.content.save_state();
        if opacity < 0.999 {
            let gs = self.res.borrow_mut().alpha(opacity);
            self.content.set_parameters(Name(gs.as_bytes()));
        }
        // An image fills the unit square with its first row at the top (y = 1); put it on its pixels.
        self.content.transform([w as f32, 0.0, 0.0, -h as f32, (-w / 2.0) as f32, (h / 2.0) as f32]);
        self.content.x_object(Name(name.as_bytes()));
        self.content.restore_state();
    }

    fn group(&mut self, opacity: f64, bounds: RRect, draw: &mut dyn FnMut(&mut dyn Surface)) {
        let mut sub = PdfSurface { content: Content::new(), res: self.res.clone(), ctm: self.ctm, stack: Vec::new() };
        draw(&mut sub);
        let bytes = sub.content.finish().to_vec();
        let (form, gs) = {
            let mut res = self.res.borrow_mut();
            let form = format!("Fm{}", res.forms.len() + 1);
            res.forms.push((form.clone(), bytes, bounds));
            (form, res.alpha(opacity))
        };
        self.content.save_state();
        self.content.set_parameters(Name(gs.as_bytes()));
        self.content.x_object(Name(form.as_bytes()));
        self.content.restore_state();
    }
}

fn draw_crop_marks(s: &mut PdfSurface, trim: RRect, bleed: f64) {
    let start = bleed + MARK_GAP;
    let end = start + MARK_LEN;
    s.set_stroke(Rgba::BLACK, 0.1);
    for (x, sx) in [(trim.x, -1.0), (trim.x + trim.w, 1.0)] {
        for (y, sy) in [(trim.y, -1.0), (trim.y + trim.h, 1.0)] {
            s.line(x + sx * start, y, x + sx * end, y);
            s.line(x, y + sy * start, x, y + sy * end);
        }
    }
    s.content.stroke();
}

/// Helvetica digits are all 0.556 em wide.
fn digits_width(s: &str, size: f64) -> f64 {
    s.len() as f64 * 0.556 * size
}

/// 50 mm and 2 in calibration bars. Their printed length proves the print is at 100 %.
fn draw_ruler(s: &mut PdfSurface, x: f64, y: f64) {
    s.set_stroke(Rgba::BLACK, 0.15);
    s.line(x, y, x + 50.0, y);
    for i in 0..=50 {
        let h = if i % 10 == 0 { 3.0 } else if i % 5 == 0 { 2.0 } else { 1.2 };
        s.line(x + i as f64, y, x + i as f64, y - h);
    }
    let inch = MM_PER_INCH;
    let iy = y + 7.0;
    s.line(x, iy, x + 2.0 * inch, iy);
    for i in 0..=16 {
        let h = if i % 8 == 0 { 3.0 } else if i % 4 == 0 { 2.0 } else { 1.2 };
        let px = x + i as f64 * inch / 8.0;
        s.line(px, iy, px, iy - h);
    }
    s.content.stroke();
    for i in (0..=50).step_by(10) {
        let t = i.to_string();
        s.text(x + i as f64 - digits_width(&t, 2.0) / 2.0, y - 4.4, 2.0, false, &t);
    }
    s.text(x + 52.0, y - 0.8, 2.0, false, "mm");
    for i in 0..3 {
        let t = i.to_string();
        s.text(x + i as f64 * inch - digits_width(&t, 2.0) / 2.0, iy + 2.8, 2.0, false, &t);
    }
    s.text(x + 2.0 * inch + 2.0, iy - 0.8, 2.0, false, "in");
}

fn deflate(data: &[u8]) -> Vec<u8> {
    compress_to_vec_zlib(data, 6)
}

/// Where each copy goes on the sheet: the design's index and its offset in mm, for those that fit.
pub fn sheet_places(designs: &[(&Document, u32)], po: &PrintOptions, include_art: bool) -> Vec<(usize, (f64, f64))> {
    let (page_w, page_h) = paper_size(&po.paper);
    let bleed = |d: &Document| if include_art { d.options.bleed } else { 0.0 };
    if let [(doc, copies)] = designs {
        return sheet_cells(&doc.shapes(), bleed(doc), page_w, page_h, *copies, po.crop_marks).into_iter().map(|c| (0, c)).collect();
    }
    let mut which = Vec::new();
    let mut boxes = Vec::new();
    for (i, (doc, copies)) in designs.iter().enumerate() {
        let b = doc.shapes().art_bounds(bleed(doc));
        for _ in 0..*copies {
            which.push(i);
            boxes.push(b);
        }
    }
    let at = sheet_pack(&boxes, page_w, page_h, po.crop_marks);
    which.into_iter().zip(at).filter_map(|(i, p)| p.map(|p| (i, p))).collect()
}

/// Write a 1:1 print sheet. Returns the PDF and how many sets fit on the page.
pub fn export_pdf(doc: &Document, store: &ImageStore, po: &PrintOptions, include_art: bool) -> Result<(Vec<u8>, usize)> {
    export_sheet(&[(doc, po.copies)], store, po, include_art)
}

/// Write a 1:1 print sheet of one or more designs, each with its number of copies.
pub fn export_sheet(designs: &[(&Document, u32)], store: &ImageStore, po: &PrintOptions, include_art: bool) -> Result<(Vec<u8>, usize)> {
    let (page_w, page_h) = paper_size(&po.paper);
    let doc = designs.first().ok_or_else(|| anyhow::anyhow!("There's no design to print"))?.0;
    let several = designs.len() > 1;
    let cells = sheet_places(designs, po, include_art);
    let bleed = if include_art { designs.iter().map(|(d, _)| d.options.bleed).fold(0.0, f64::max) } else { 0.0 };
    let shapes: Vec<_> = designs.iter().map(|(d, _)| d.shapes()).collect();
    let mirror = po.mirror && include_art;
    let guides = (po.guides || !include_art).then(|| Rgba::hex(&po.guide_color));

    let res = Rc::new(RefCell::new(Res::default()));
    let mut p = PdfSurface { content: Content::new(), res: res.clone(), ctm: Affine::IDENTITY, stack: Vec::new() };
    // Page points (y up) -> millimetres from the top-left corner (y down).
    p.content.transform([PT_PER_MM as f32, 0.0, 0.0, -PT_PER_MM as f32, 0.0, (page_h * PT_PER_MM) as f32]);

    let scale = po.correction();
    if scale != 1.0 {
        // About the middle of the page, as printers scale.
        let (cx, cy) = (page_w / 2.0, page_h / 2.0);
        p.transform(Affine::translate(cx, cy).then(Affine::scale(scale, scale)).then(Affine::translate(-cx, -cy)));
    }

    let mut name = if several { "Shellcraft".to_string() } else { doc.geometry.name.clone() };
    if !several && doc.options.coverage == COVERAGE_LOWER {
        name += " - below-screen panel";
    }
    let mut title = if several { format!("{name} - {} designs", designs.len()) } else if include_art { format!("{name} - art insert") } else { format!("{name} - FIT TEST (plain paper)") };
    if scale != 1.0 {
        title += &format!(" (scaled to {:.1}% for your printer)", scale * 100.0);
    }
    p.text(PAGE_MARGIN, PAGE_MARGIN + 2.25 + 0.35 * 3.2, 3.2, true, &title);
    let mut detail = if po.guides || !include_art {
        "Cut on the coloured lines.".to_string()
    } else {
        "Cut lines are off - use the SVG or crop marks.".to_string()
    };
    let pieces: Vec<&str> = [("click-wheel ring", shapes.iter().any(|s| s.wheel_piece.is_some())), ("centre-button circle", shapes.iter().any(|s| s.button.is_some()))]
        .iter()
        .filter(|(_, on)| *on)
        .map(|(n, _)| *n)
        .collect();
    if !pieces.is_empty() {
        detail += &format!("  Extra pieces: {}.", pieces.join(" and "));
    }
    if include_art && bleed > 0.0 {
        detail += &format!("  Artwork bleeds {} mm past each cut line.", crate::geometry::fmt_num(bleed));
    }
    if mirror {
        detail += "  MIRRORED for reverse printing on film.";
    }
    p.text(PAGE_MARGIN, PAGE_MARGIN + 4.8 + 2.0 + 0.35 * 2.4, 2.4, false, &detail);

    for &(i, (ox, oy)) in &cells {
        let (doc, s) = (designs[i].0, &shapes[i]);
        let bleed = if include_art { doc.options.bleed } else { 0.0 };
        p.save();
        p.transform(Affine::translate(ox, oy));
        if mirror {
            p.transform(mirror_around(s.art_bounds(bleed).cx()));
        }
        paint_print(&mut p, store, doc, bleed, include_art, guides);
        if po.crop_marks {
            // Inside the mirror, so the marks follow the insert when the art bounds aren't centred on it.
            draw_crop_marks(&mut p, s.outline, bleed);
        }
        p.restore();
    }

    if po.ruler {
        let ry = page_h - PAGE_MARGIN - FOOTER_H + 9.0;
        draw_ruler(&mut p, PAGE_MARGIN + 2.0, ry);
        let nx = PAGE_MARGIN + 72.0;
        p.text(nx, ry - 1.6 + 0.84, 2.4, false, "Print at 100% / Actual size (turn off 'Fit to page').");
        p.text(nx, ry + 1.6 + 0.84, 2.4, false, "The top bar must measure exactly 50 mm before you cut.");
    }

    // ---- assemble the file
    let page_content = p.content.finish().to_vec();
    let res = std::mem::take(&mut *res.borrow_mut());
    let mut next = 1;
    let mut alloc = || {
        let r = Ref::new(next);
        next += 1;
        r
    };
    let (catalog, tree, page, content, f1, f2, info) = (alloc(), alloc(), alloc(), alloc(), alloc(), alloc(), alloc());
    let image_refs: Vec<(Ref, Option<Ref>)> = res.images.iter().map(|_| (alloc(), Some(alloc()))).collect();
    let gs_refs: Vec<Ref> = res.alphas.iter().map(|_| alloc()).collect();
    let form_refs: Vec<Ref> = res.forms.iter().map(|_| alloc()).collect();

    let mut pdf = Pdf::new();
    pdf.catalog(catalog).pages(tree);
    pdf.pages(tree).kids([page]).count(1);
    pdf.document_info(info).title(TextStr(&format!("{} insert", doc.geometry.name))).creator(TextStr("Shellcraft"));
    {
        let mut pg = pdf.page(page);
        pg.media_box(Rect::new(0.0, 0.0, (page_w * PT_PER_MM) as f32, (page_h * PT_PER_MM) as f32));
        pg.parent(tree);
        pg.contents(content);
        let mut r = pg.resources();
        r.fonts().pair(Name(b"F1"), f1).pair(Name(b"F2"), f2);
        {
            let mut xo = r.x_objects();
            for (u, (ir, _)) in res.images.iter().zip(&image_refs) {
                xo.pair(Name(u.name.as_bytes()), *ir);
            }
            for ((n, _, _), fr) in res.forms.iter().zip(&form_refs) {
                xo.pair(Name(n.as_bytes()), *fr);
            }
        }
        {
            let mut gs = r.ext_g_states();
            for ((_, n), g) in res.alphas.iter().zip(&gs_refs) {
                gs.pair(Name(n.as_bytes()), *g);
            }
        }
    }
    pdf.stream(content, &deflate(&page_content)).filter(Filter::FlateDecode);
    pdf.type1_font(f1).base_font(Name(b"Helvetica")).encoding_predefined(Name(b"WinAnsiEncoding"));
    pdf.type1_font(f2).base_font(Name(b"Helvetica-Bold")).encoding_predefined(Name(b"WinAnsiEncoding"));

    // Pictures, each once, at up to 600 DPI where they print biggest.
    for (u, (ir, mr)) in res.images.iter().zip(&image_refs) {
        let Some(src) = store.get(&u.id) else { continue };
        let full = images::decode(&src.bytes)?;
        let (tw, th) = (
            ((u.w * u.keep).ceil() as u32).clamp(1, full.width()),
            ((u.h * u.keep).ceil() as u32).clamp(1, full.height()),
        );
        let mut img = images::resized(&full, tw, th);
        u.adjust.apply(&mut img);
        drop(full);
        let opaque = img.pixels().all(|p| p[3] == 255);
        if opaque {
            let rgb = DynamicImage::ImageRgba8(img).into_rgb8();
            let mut jpg = Vec::new();
            JpegEncoder::new_with_quality(&mut jpg, 92).encode_image(&rgb)?;
            let mut x = pdf.image_xobject(*ir, &jpg);
            x.width(tw as i32).height(th as i32).bits_per_component(8).interpolate(true);
            x.filter(Filter::DctDecode);
            x.color_space().device_rgb();
            x.finish();
            // The spare reference for a mask stays unused: write it as an empty object so the file is valid.
            if let Some(m) = mr {
                pdf.indirect(*m).primitive(0);
            }
        } else {
            let mut rgb = Vec::with_capacity((tw * th * 3) as usize);
            let mut alpha = Vec::with_capacity((tw * th) as usize);
            for p in img.pixels() {
                rgb.extend_from_slice(&p.0[..3]);
                alpha.push(p[3]);
            }
            let m = mr.expect("mask ref");
            let (rgb, alpha) = (deflate(&rgb), deflate(&alpha));
            let mut x = pdf.image_xobject(*ir, &rgb);
            x.width(tw as i32).height(th as i32).bits_per_component(8).interpolate(true).s_mask(m);
            x.filter(Filter::FlateDecode);
            x.color_space().device_rgb();
            x.finish();
            let mut sm = pdf.image_xobject(m, &alpha);
            sm.width(tw as i32).height(th as i32).bits_per_component(8).interpolate(true);
            sm.filter(Filter::FlateDecode);
            sm.color_space().device_gray();
            sm.finish();
        }
    }
    for ((k, _), g) in res.alphas.iter().zip(&gs_refs) {
        let a = *k as f32 / 1000.0;
        pdf.ext_graphics(*g).non_stroking_alpha(a).stroking_alpha(a);
    }
    for ((_, bytes, b), fr) in res.forms.iter().zip(&form_refs) {
        let data = deflate(bytes);
        let mut f = pdf.form_xobject(*fr, &data);
        f.filter(Filter::FlateDecode);
        f.bbox(Rect::new(b.x as f32, b.y as f32, (b.x + b.w) as f32, (b.y + b.h) as f32));
        f.group().transparency().isolated(true);
        let mut r = f.resources();
        {
            let mut xo = r.x_objects();
            for (u, (ir, _)) in res.images.iter().zip(&image_refs) {
                xo.pair(Name(u.name.as_bytes()), *ir);
            }
        }
        {
            let mut gs = r.ext_g_states();
            for ((_, n), g) in res.alphas.iter().zip(&gs_refs) {
                gs.pair(Name(n.as_bytes()), *g);
            }
        }
        r.finish();
        f.finish();
    }
    Ok((pdf.finish(), cells.len()))
}
