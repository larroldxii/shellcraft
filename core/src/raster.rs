//! Raster output (PNG, and the artwork inside the SVG) with tiny-skia.

use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

use anyhow::{anyhow, Result};
use image::RgbaImage;
use tiny_skia::{
    FillRule, FilterQuality, IntSize, LineJoin, Mask, Paint, PathBuilder, Pixmap, PixmapPaint, Stroke, Transform,
};

use crate::doc::{mirror_around, Adjust, Affine, Document, Rgba};
use crate::geometry::{RRect, MM_PER_INCH};
use crate::images::{self, ImageStore};
use crate::render::{paint_print, Path, Seg, Surface};

fn ts(m: &Affine) -> Transform {
    let [a, b, c, d, e, f] = m.as_f32();
    Transform::from_row(a, b, c, d, e, f)
}

fn ts_path(p: &Path) -> Option<tiny_skia::Path> {
    let mut pb = PathBuilder::new();
    for s in &p.0 {
        match *s {
            Seg::Move(x, y) => pb.move_to(x as f32, y as f32),
            Seg::Line(x, y) => pb.line_to(x as f32, y as f32),
            Seg::Cubic(a, b, c, d, e, f) => pb.cubic_to(a as f32, b as f32, c as f32, d as f32, e as f32, f as f32),
            Seg::Close => pb.close(),
        }
    }
    pb.finish()
}

fn paint_of(c: Rgba) -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color_rgba8(
        (c.r * 255.0).round() as u8,
        (c.g * 255.0).round() as u8,
        (c.b * 255.0).round() as u8,
        (c.a * 255.0).round() as u8,
    );
    p.anti_alias = true;
    p
}

/// Straight RGBA -> tiny-skia's premultiplied pixmap.
pub fn to_pixmap(img: &RgbaImage) -> Option<Pixmap> {
    let mut data = img.as_raw().clone();
    for px in data.chunks_exact_mut(4) {
        let a = px[3] as u32;
        if a < 255 {
            for c in &mut px[..3] {
                *c = ((*c as u32 * a + 127) / 255) as u8;
            }
        }
    }
    Pixmap::from_vec(data, IntSize::from_wh(img.width(), img.height())?)
}

/// Decoded pictures and their resized copies, shared by a render and its groups.
#[derive(Default)]
pub struct ImageCache {
    decoded: HashMap<String, Rc<RgbaImage>>,
    sized: HashMap<(String, u32, u32), Rc<Pixmap>>,
}

impl ImageCache {
    fn pixmap(&mut self, store: &ImageStore, id: &str, w: u32, h: u32, adjust: &Adjust) -> Option<Rc<Pixmap>> {
        let key = (format!("{id}/{}", adjust.key()), w, h);
        if let Some(p) = self.sized.get(&key) {
            return Some(p.clone());
        }
        let src = match self.decoded.get(id) {
            Some(d) => d.clone(),
            None => {
                let img = store.get(id)?;
                let d = Rc::new(images::decode(&img.bytes).ok()?);
                self.decoded.insert(id.to_string(), d.clone());
                d
            }
        };
        let mut img = images::resized(&src, w, h);
        adjust.apply(&mut img);
        let pm = Rc::new(to_pixmap(&img)?);
        self.sized.insert(key, pm.clone());
        Some(pm)
    }
}

#[derive(Clone)]
struct State {
    ctm: Affine,
    clip: Option<Rc<Mask>>,
}

pub struct Raster<'a> {
    pub pix: Pixmap,
    store: &'a ImageStore,
    cache: Rc<RefCell<ImageCache>>,
    state: State,
    stack: Vec<State>,
}

impl<'a> Raster<'a> {
    pub fn new(pix: Pixmap, store: &'a ImageStore, base: Affine) -> Self {
        Raster { pix, store, cache: Rc::default(), state: State { ctm: base, clip: None }, stack: Vec::new() }
    }
}

impl Surface for Raster<'_> {
    fn save(&mut self) {
        self.stack.push(self.state.clone());
    }

    fn restore(&mut self) {
        if let Some(s) = self.stack.pop() {
            self.state = s;
        }
    }

    fn transform(&mut self, m: Affine) {
        self.state.ctm = self.state.ctm.then(m);
    }

    fn clip(&mut self, path: &Path) {
        let Some(p) = ts_path(path) else { return };
        let t = ts(&self.state.ctm);
        let mask = match &self.state.clip {
            Some(m) => {
                let mut m = (**m).clone();
                m.intersect_path(&p, FillRule::EvenOdd, true, t);
                m
            }
            None => {
                let Some(mut m) = Mask::new(self.pix.width(), self.pix.height()) else { return };
                m.fill_path(&p, FillRule::EvenOdd, true, t);
                m
            }
        };
        self.state.clip = Some(Rc::new(mask));
    }

    fn fill(&mut self, path: &Path, color: Rgba) {
        if let Some(p) = ts_path(path) {
            let mask = self.state.clip.clone();
            self.pix.fill_path(&p, &paint_of(color), FillRule::EvenOdd, ts(&self.state.ctm), mask.as_deref());
        }
    }

    fn stroke(&mut self, path: &Path, color: Rgba, width: f64) {
        if let Some(p) = ts_path(path) {
            let stroke = Stroke { width: width as f32, line_join: LineJoin::Round, ..Stroke::default() };
            let mask = self.state.clip.clone();
            self.pix.stroke_path(&p, &paint_of(color), &stroke, ts(&self.state.ctm), mask.as_deref());
        }
    }

    fn image(&mut self, id: &str, w: f64, h: f64, opacity: f64, adjust: &Adjust) {
        if w <= 0.0 || h <= 0.0 || opacity <= 0.0 {
            return;
        }
        // Shrink big pictures to about the output's resolution first, with proper averaging.
        let k = self.state.ctm.scale_factor().min(1.0);
        let (tw, th) = (((w * k).round() as u32).max(1), ((h * k).round() as u32).max(1));
        let Some(pm) = self.cache.borrow_mut().pixmap(self.store, id, tw, th, adjust) else { return };
        let m = self
            .state
            .ctm
            .then(Affine::translate(-w / 2.0, -h / 2.0))
            .then(Affine::scale(w / tw as f64, h / th as f64));
        let quality = if self.state.ctm.scale_factor() > 1.05 { FilterQuality::Bicubic } else { FilterQuality::Bilinear };
        let paint = PixmapPaint { opacity: opacity.clamp(0.0, 1.0) as f32, quality, ..PixmapPaint::default() };
        let mask = self.state.clip.clone();
        self.pix.draw_pixmap(0, 0, pm.as_ref().as_ref(), &paint, ts(&m), mask.as_deref());
    }

    fn group(&mut self, opacity: f64, bounds: RRect, draw: &mut dyn FnMut(&mut dyn Surface)) {
        // Device-space box of `bounds`, clamped to the picture.
        let corners = [(bounds.x, bounds.y), (bounds.x + bounds.w, bounds.y), (bounds.x, bounds.y + bounds.h), (bounds.x + bounds.w, bounds.y + bounds.h)];
        let pts: Vec<(f64, f64)> = corners.iter().map(|&(x, y)| self.state.ctm.apply(x, y)).collect();
        let x0 = pts.iter().map(|p| p.0).fold(f64::MAX, f64::min).floor().max(0.0) as i32;
        let y0 = pts.iter().map(|p| p.1).fold(f64::MAX, f64::min).floor().max(0.0) as i32;
        let x1 = (pts.iter().map(|p| p.0).fold(f64::MIN, f64::max).ceil() as i32).min(self.pix.width() as i32);
        let y1 = (pts.iter().map(|p| p.1).fold(f64::MIN, f64::max).ceil() as i32).min(self.pix.height() as i32);
        if x1 <= x0 || y1 <= y0 {
            return;
        }
        let Some(sub) = Pixmap::new((x1 - x0) as u32, (y1 - y0) as u32) else { return };
        let base = Affine::translate(-x0 as f64, -y0 as f64).then(self.state.ctm);
        let mut r = Raster { pix: sub, store: self.store, cache: self.cache.clone(), state: State { ctm: base, clip: None }, stack: Vec::new() };
        draw(&mut r);
        let paint = PixmapPaint { opacity: opacity.clamp(0.0, 1.0) as f32, quality: FilterQuality::Nearest, ..PixmapPaint::default() };
        let mask = self.state.clip.clone();
        self.pix.draw_pixmap(x0, y0, r.pix.as_ref(), &paint, Transform::identity(), mask.as_deref());
    }
}

/// Raster of everything printed (plus bleed), transparent wherever nothing is printed.
pub fn render_image(doc: &Document, store: &ImageStore, dpi: f64, guides: Option<Rgba>, mirror: bool) -> Result<(Pixmap, RRect)> {
    let bx = doc.shapes().art_bounds(doc.options.bleed);
    let k = dpi / MM_PER_INCH;
    let (w, h) = (((bx.w * k).round() as u32).max(1), ((bx.h * k).round() as u32).max(1));
    let pix = Pixmap::new(w, h).ok_or_else(|| anyhow!("The picture would be too big ({w} x {h} px)"))?;
    let mut base = Affine::scale(w as f64 / bx.w, h as f64 / bx.h).then(Affine::translate(-bx.x, -bx.y));
    if mirror {
        base = base.then(mirror_around(bx.cx()));
    }
    let mut r = Raster::new(pix, store, base);
    paint_print(&mut r, store, doc, doc.options.bleed, true, guides);
    Ok((r.pix, bx))
}

/// PNG bytes with the resolution recorded, so other apps print it at the right size.
pub fn encode_png(pix: Pixmap, dpi: f64) -> Result<Vec<u8>> {
    let (w, h) = (pix.width(), pix.height());
    let data = pix.take_demultiplied();
    let mut out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut out, w, h);
        enc.set_color(png::ColorType::Rgba);
        enc.set_depth(png::BitDepth::Eight);
        let dpm = (dpi / 0.0254).round() as u32;
        enc.set_pixel_dims(Some(png::PixelDimensions { xppu: dpm, yppu: dpm, unit: png::Unit::Meter }));
        let mut wr = enc.write_header()?;
        wr.write_image_data(&data)?;
        wr.finish()?;
    }
    Ok(out)
}

/// The PNG export: artwork plus bleed at `dpi`, transparent outside the insert and inside the holes.
pub fn export_png(doc: &Document, store: &ImageStore, dpi: f64, guides: Option<Rgba>, mirror: bool) -> Result<(Vec<u8>, u32, u32)> {
    let (pix, _) = render_image(doc, store, dpi, guides, mirror)?;
    let (w, h) = (pix.width(), pix.height());
    Ok((encode_png(pix, dpi)?, w, h))
}
