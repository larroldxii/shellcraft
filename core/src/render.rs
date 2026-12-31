//! Painting shared by every export (PDF, PNG, SVG artwork).
//!
//! The drawing surface is always set up so that 1 unit = 1 mm in face coordinates, which keeps every
//! output identical. Each printed piece - the insert, the click-wheel ring and the centre button - has
//! its own stack of image layers, so artwork on one never spills onto another. Layers are positioned
//! on the iPod's face (the wheel and button stacks at the wheel's centre); pieces printed elsewhere on
//! the sheet are shifted there from that home spot.

use crate::doc::{Adjust, Affine, Document, Layer, Rgba};
use crate::geometry::{Circle, RRect, Ring, Shapes, MM_PER_INCH};

pub const GUIDE_WIDTH_MM: f64 = 0.1;
/// Resolution semi-transparent artwork is flattened at, and the most an image is kept at in a PDF.
pub const LAYER_MAX_DPI: f64 = 600.0;
pub const PAGE_MARGIN: f64 = 6.35; // mm kept clear for printers' unprintable border
pub const CELL_GAP: f64 = 4.0;
pub const MARK_GAP: f64 = 1.0; // crop marks start this far outside the bleed
pub const MARK_LEN: f64 = 3.0;
pub const HEADER_H: f64 = 10.0;
pub const FOOTER_H: f64 = 20.0;

// ---------------------------------------------------------------- paths

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Seg {
    Move(f64, f64),
    Line(f64, f64),
    Cubic(f64, f64, f64, f64, f64, f64),
    Close,
}

/// A path in mm; several closed subpaths are filled with the even-odd rule.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Path(pub Vec<Seg>);

impl Path {
    pub fn add(&mut self, other: &Path) -> &mut Self {
        self.0.extend_from_slice(&other.0);
        self
    }

    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }
}

/// Bezier handle length for a quarter circle.
const KAPPA: f64 = 0.552_284_749_830_793_4;

pub fn rrect_path(r: &RRect) -> Path {
    let (x0, y0, x1, y1) = (r.x, r.y, r.x + r.w, r.y + r.h);
    let lim = (r.w / 2.0).min(r.h / 2.0).max(0.0);
    let rt = r.top_r().clamp(0.0, lim);
    let rb = r.r.clamp(0.0, lim);
    let (kt, kb) = (rt * KAPPA, rb * KAPPA);
    let mut p = vec![Seg::Move(x0 + rt, y0), Seg::Line(x1 - rt, y0)];
    if rt > 0.0 {
        p.push(Seg::Cubic(x1 - rt + kt, y0, x1, y0 + rt - kt, x1, y0 + rt));
    }
    p.push(Seg::Line(x1, y1 - rb));
    if rb > 0.0 {
        p.push(Seg::Cubic(x1, y1 - rb + kb, x1 - rb + kb, y1, x1 - rb, y1));
    }
    p.push(Seg::Line(x0 + rb, y1));
    if rb > 0.0 {
        p.push(Seg::Cubic(x0 + rb - kb, y1, x0, y1 - rb + kb, x0, y1 - rb));
    }
    p.push(Seg::Line(x0, y0 + rt));
    if rt > 0.0 {
        p.push(Seg::Cubic(x0, y0 + rt - kt, x0 + rt - kt, y0, x0 + rt, y0));
    }
    p.push(Seg::Close);
    Path(p)
}

pub fn circle_path(c: &Circle) -> Path {
    let r = c.d / 2.0;
    if r <= 0.0 {
        return Path::default();
    }
    let (x, y, k) = (c.cx, c.cy, r * KAPPA);
    Path(vec![
        Seg::Move(x + r, y),
        Seg::Cubic(x + r, y + k, x + k, y + r, x, y + r),
        Seg::Cubic(x - k, y + r, x - r, y + k, x - r, y),
        Seg::Cubic(x - r, y - k, x - k, y - r, x, y - r),
        Seg::Cubic(x + k, y - r, x + r, y - k, x + r, y),
        Seg::Close,
    ])
}

pub fn ring_path(r: &Ring) -> Path {
    let mut p = circle_path(&r.outer());
    if r.hole_d > 0.0 {
        p.add(&circle_path(&r.inner()));
    }
    p
}

/// The printed insert: outline grown by bleed, minus the holes shrunk by bleed.
pub fn insert_path(s: &Shapes, bleed: f64) -> Path {
    let mut p = rrect_path(&s.outline.offset(bleed));
    if let Some(sc) = s.screen {
        p.add(&rrect_path(&sc.offset(-bleed)));
    }
    if let Some(w) = s.wheel {
        p.add(&circle_path(&w.offset(-bleed)));
    }
    p
}

/// Every cut line as one stroked path (the compass centre mark included).
pub fn cut_lines_path(s: &Shapes) -> Path {
    let mut p = rrect_path(&s.outline);
    if let Some(sc) = s.screen {
        p.add(&rrect_path(&sc));
    }
    if let Some(w) = s.wheel {
        p.add(&circle_path(&w));
        if !s.button_in_hole() {
            // Centre mark for a compass / circle cutter. It sits inside the hole, so it is cut away.
            let arm = (w.d / 8.0).min(1.5);
            p.0.extend([
                Seg::Move(w.cx - arm, w.cy),
                Seg::Line(w.cx + arm, w.cy),
                Seg::Move(w.cx, w.cy - arm),
                Seg::Line(w.cx, w.cy + arm),
            ]);
        }
    }
    if let Some(b) = s.button {
        p.add(&circle_path(&b));
    }
    if let Some(wp) = s.wheel_piece {
        p.add(&circle_path(&wp.outer()));
        if wp.hole_d > 0.0 {
            p.add(&circle_path(&wp.inner()));
        }
    }
    p
}

// ---------------------------------------------------------------- surfaces

/// What the shared painting code draws on: a raster (PNG) or a PDF page.
pub trait Surface {
    fn save(&mut self);
    fn restore(&mut self);
    /// Change the coordinate system for what follows (like QPainter::translate/rotate/scale).
    fn transform(&mut self, m: Affine);
    /// Intersect the clip with `path` (even-odd).
    fn clip(&mut self, path: &Path);
    /// Fill `path` (even-odd).
    fn fill(&mut self, path: &Path, color: Rgba);
    fn stroke(&mut self, path: &Path, color: Rgba, width: f64);
    /// Draw the stored picture `id`, `w` x `h` pixels, centred on the origin at 1 unit per pixel.
    fn image(&mut self, id: &str, w: f64, h: f64, opacity: f64, adjust: &Adjust);
    /// Draw `draw` at full strength, then composite the result at `opacity`, so a background fill
    /// under the artwork doesn't double up where they overlap. `bounds` covers everything drawn.
    fn group(&mut self, opacity: f64, bounds: RRect, draw: &mut dyn FnMut(&mut dyn Surface));
}

/// Pixel size of a stored picture, needed to centre it.
pub trait ImageSizes {
    fn size(&self, id: &str) -> Option<(u32, u32)>;
}

fn paint_layer(s: &mut dyn Surface, sizes: &dyn ImageSizes, layer: &Layer) {
    let Some((w, h)) = sizes.size(&layer.image) else { return };
    s.save();
    s.transform(layer.placement.transform());
    s.image(&layer.image, w as f64, h as f64, layer.opacity, &layer.adjust);
    s.restore();
}

/// Fill `region` with the background and piece `key`'s own layers, shifted by (dx, dy) from home.
#[allow(clippy::too_many_arguments)]
pub fn paint_piece(
    s: &mut dyn Surface,
    sizes: &dyn ImageSizes,
    doc: &Document,
    region: &Path,
    bounds: RRect,
    key: &str,
    dx: f64,
    dy: f64,
) {
    let bg = Rgba::hex(&doc.background);
    let layers: Vec<&Layer> = doc.stacks.get(key).iter().filter(|l| l.visible).collect();
    if !doc.fill_background && layers.is_empty() {
        return;
    }
    let mut draw = |q: &mut dyn Surface| {
        q.save();
        q.clip(region);
        if doc.fill_background {
            q.fill(region, bg);
        }
        q.transform(Affine::translate(dx, dy));
        for layer in &layers {
            paint_layer(q, sizes, layer);
        }
        q.restore();
    };
    let opacity = doc.art_opacity;
    if opacity >= 0.999 {
        draw(s);
    } else if opacity > 0.001 && bounds.w > 0.0 && bounds.h > 0.0 {
        s.group(opacity, bounds, &mut draw);
    }
}

pub fn paint_button(s: &mut dyn Surface, sizes: &dyn ImageSizes, doc: &Document, target: Circle, bleed: f64, home: Circle) {
    let c = target.offset(bleed);
    paint_piece(s, sizes, doc, &circle_path(&c), c.bbox(), "button", target.cx - home.cx, target.cy - home.cy);
}

pub fn paint_wheel_piece(s: &mut dyn Surface, sizes: &dyn ImageSizes, doc: &Document, target: Ring, bleed: f64, home: Ring) {
    let r = target.offset(bleed);
    paint_piece(s, sizes, doc, &ring_path(&r), r.outer().bbox(), "wheel", target.cx - home.cx, target.cy - home.cy);
}

/// Paint one copy in face coordinates: the insert, its extra pieces, then the cut lines.
pub fn paint_print(
    s: &mut dyn Surface,
    sizes: &dyn ImageSizes,
    doc: &Document,
    bleed: f64,
    include_art: bool,
    guides: Option<Rgba>,
) {
    let sh = doc.shapes();
    if include_art {
        paint_piece(s, sizes, doc, &insert_path(&sh, bleed), sh.outline.offset(bleed), "panel", 0.0, 0.0);
        if let (Some(t), Some(h)) = (sh.wheel_piece, sh.wheel_piece_home) {
            paint_wheel_piece(s, sizes, doc, t, bleed, h);
        }
        if let (Some(t), Some(h)) = (sh.button, sh.button_home) {
            paint_button(s, sizes, doc, t, bleed, h);
        }
    }
    if let Some(color) = guides {
        s.stroke(&cut_lines_path(&sh), color, GUIDE_WIDTH_MM);
    }
}

// ---------------------------------------------------------------- sheet layout

/// Face-to-page offsets (mm) for up to `copies` sets laid out in a centred grid.
pub fn sheet_cells(s: &Shapes, bleed: f64, page_w: f64, page_h: f64, copies: u32, marks: bool) -> Vec<(f64, f64)> {
    let bx = s.art_bounds(bleed);
    let pad = if marks { MARK_GAP + MARK_LEN } else { 0.5 };
    let cell_w = bx.w + 2.0 * pad;
    let cell_h = bx.h + 2.0 * pad;
    let avail_w = page_w - 2.0 * PAGE_MARGIN;
    let avail_h = page_h - 2.0 * PAGE_MARGIN - HEADER_H - FOOTER_H;
    let cols = (((avail_w + CELL_GAP) / (cell_w + CELL_GAP)).floor() as i64).max(1) as u32;
    let rows = (((avail_h + CELL_GAP) / (cell_h + CELL_GAP)).floor() as i64).max(1) as u32;
    let n = copies.min(cols * rows).max(1);
    let used_cols = cols.min(n);
    let used_rows = n.div_ceil(used_cols);
    let grid_w = used_cols as f64 * cell_w + (used_cols - 1) as f64 * CELL_GAP;
    let grid_h = used_rows as f64 * cell_h + (used_rows - 1) as f64 * CELL_GAP;
    let x0 = (page_w - grid_w) / 2.0;
    let y0 = PAGE_MARGIN + HEADER_H + ((avail_h - grid_h) / 2.0).max(0.0);
    (0..n)
        .map(|i| {
            let (r, c) = (i / used_cols, i % used_cols);
            (
                x0 + c as f64 * (cell_w + CELL_GAP) + pad - bx.x,
                y0 + r as f64 * (cell_h + CELL_GAP) + pad - bx.y,
            )
        })
        .collect()
}

/// Face-to-page offsets (mm) for sets of different sizes (their art bounds), or None for those that
/// don't fit. They go in rows, tallest first, each into the first row with room. Sets of one size land
/// exactly where [`sheet_cells`] puts them.
pub fn sheet_pack(boxes: &[RRect], page_w: f64, page_h: f64, marks: bool) -> Vec<Option<(f64, f64)>> {
    struct Row {
        y: f64,
        w: f64,
        h: f64,
    }
    const EPS: f64 = 1e-9;
    let pad = if marks { MARK_GAP + MARK_LEN } else { 0.5 };
    let avail_w = page_w - 2.0 * PAGE_MARGIN;
    let avail_h = page_h - 2.0 * PAGE_MARGIN - HEADER_H - FOOTER_H;
    let mut order: Vec<usize> = (0..boxes.len()).collect();
    order.sort_by(|&a, &b| boxes[b].h.total_cmp(&boxes[a].h));
    let mut rows: Vec<Row> = Vec::new();
    let mut at: Vec<Option<(f64, f64)>> = vec![None; boxes.len()];
    for i in order {
        let (w, h) = (boxes[i].w + 2.0 * pad, boxes[i].h + 2.0 * pad);
        if let Some(r) = rows.iter_mut().find(|r| r.w + CELL_GAP + w <= avail_w + EPS && h <= r.h + EPS) {
            at[i] = Some((r.w + CELL_GAP, r.y));
            r.w += CELL_GAP + w;
            continue;
        }
        let y = rows.last().map_or(0.0, |r| r.y + r.h + CELL_GAP);
        if rows.is_empty() || (y + h <= avail_h + EPS && w <= avail_w + EPS) {
            at[i] = Some((0.0, y));
            rows.push(Row { y, w, h });
        }
    }
    let grid_w = rows.iter().map(|r| r.w).fold(0.0, f64::max);
    let grid_h = rows.last().map_or(0.0, |r| r.y + r.h);
    let x0 = (page_w - grid_w) / 2.0;
    let y0 = PAGE_MARGIN + HEADER_H + ((avail_h - grid_h) / 2.0).max(0.0);
    at.iter().zip(boxes).map(|(p, b)| p.map(|(x, y)| (x0 + x + pad - b.x, y0 + y + pad - b.y))).collect()
}

pub fn sheet_capacity(s: &Shapes, bleed: f64, paper: &str, marks: bool) -> usize {
    let (w, h) = crate::doc::paper_size(paper);
    sheet_cells(s, bleed, w, h, 999, marks).len()
}

/// Print resolution of a layer, in dots per inch.
pub fn print_dpi(scale_mm_per_px: f64) -> f64 {
    if scale_mm_per_px > 0.0 { MM_PER_INCH / scale_mm_per_px } else { 0.0 }
}
