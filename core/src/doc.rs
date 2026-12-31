//! The document being designed (layers on each printed piece), print options, and the small
//! affine-transform type the renderers share.

use serde::{Deserialize, Serialize};

use crate::geometry::{cut_shapes, Circle, FitOptions, Geometry, RRect, Shapes};

/// The printed pieces; each has its own stack of layers.
pub const PIECES: [(&str, &str); 3] = [("panel", "Insert"), ("wheel", "Click wheel"), ("button", "Centre button")];

/// 2-D affine transform: x' = a·x + c·y + e, y' = b·x + d·y + f (the PDF / Qt convention).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Affine {
    pub a: f64,
    pub b: f64,
    pub c: f64,
    pub d: f64,
    pub e: f64,
    pub f: f64,
}

impl Affine {
    pub const IDENTITY: Affine = Affine { a: 1.0, b: 0.0, c: 0.0, d: 1.0, e: 0.0, f: 0.0 };

    pub fn translate(x: f64, y: f64) -> Self {
        Affine { e: x, f: y, ..Self::IDENTITY }
    }

    pub fn scale(sx: f64, sy: f64) -> Self {
        Affine { a: sx, d: sy, ..Self::IDENTITY }
    }

    /// Clockwise on screen (y down), in degrees.
    pub fn rotate(deg: f64) -> Self {
        let (s, c) = deg.to_radians().sin_cos();
        Affine { a: c, b: s, c: -s, d: c, e: 0.0, f: 0.0 }
    }

    /// `self` after `m`: the result maps p to self(m(p)). Like QPainter::translate/rotate/scale,
    /// which change the coordinate system the following drawing uses.
    pub fn then(&self, m: Affine) -> Affine {
        let s = self;
        Affine {
            a: s.a * m.a + s.c * m.b,
            b: s.b * m.a + s.d * m.b,
            c: s.a * m.c + s.c * m.d,
            d: s.b * m.c + s.d * m.d,
            e: s.a * m.e + s.c * m.f + s.e,
            f: s.b * m.e + s.d * m.f + s.f,
        }
    }

    pub fn apply(&self, x: f64, y: f64) -> (f64, f64) {
        (self.a * x + self.c * y + self.e, self.b * x + self.d * y + self.f)
    }

    /// Average linear scale (how many output units one input unit becomes).
    pub fn scale_factor(&self) -> f64 {
        (self.a * self.d - self.b * self.c).abs().sqrt()
    }

    pub fn invert(&self) -> Option<Affine> {
        let det = self.a * self.d - self.b * self.c;
        if det.abs() < 1e-12 {
            return None;
        }
        let (a, b, c, d) = (self.d / det, -self.b / det, -self.c / det, self.a / det);
        Some(Affine { a, b, c, d, e: -(a * self.e + c * self.f), f: -(b * self.e + d * self.f) })
    }

    pub fn as_f32(&self) -> [f32; 6] {
        [self.a as f32, self.b as f32, self.c as f32, self.d as f32, self.e as f32, self.f as f32]
    }
}

/// Mirror left-right around the vertical line x = cx.
pub fn mirror_around(cx: f64) -> Affine {
    Affine::translate(cx, 0.0).then(Affine::scale(-1.0, 1.0)).then(Affine::translate(-cx, 0.0))
}

fn d_scale() -> f64 {
    0.1
}
fn d_one() -> f64 {
    1.0
}
fn d_true() -> bool {
    true
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Placement {
    /// Image centre, face mm.
    #[serde(default)]
    pub cx: f64,
    #[serde(default)]
    pub cy: f64,
    /// mm per source pixel.
    #[serde(default = "d_scale")]
    pub scale: f64,
    /// Degrees, clockwise.
    #[serde(default)]
    pub rotation: f64,
    #[serde(default)]
    pub flip_h: bool,
    #[serde(default)]
    pub flip_v: bool,
}

impl Default for Placement {
    fn default() -> Self {
        Placement { cx: 0.0, cy: 0.0, scale: 0.1, rotation: 0.0, flip_h: false, flip_v: false }
    }
}

impl Placement {
    /// Image pixels (origin at the image centre) -> face mm.
    pub fn transform(&self) -> Affine {
        let sx = self.scale * if self.flip_h { -1.0 } else { 1.0 };
        let sy = self.scale * if self.flip_v { -1.0 } else { 1.0 };
        Affine::translate(self.cx, self.cy).then(Affine::rotate(self.rotation)).then(Affine::scale(sx, sy))
    }
}

/// Picture adjustments, each -100..100 with 0 for "as it is". Saturation -100 is black and white.
#[derive(Clone, Copy, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Adjust {
    pub brightness: f64,
    pub contrast: f64,
    pub saturation: f64,
}

impl Adjust {
    pub fn is_none(&self) -> bool {
        *self == Adjust::default()
    }

    /// Rows for red, green and blue: three factors and an offset, for values 0..255. The preview
    /// (ui/js/adjust.js) and the Android app (core/Adjust.kt) use the same numbers.
    pub fn matrix(&self) -> [[f64; 4]; 3] {
        let f = |v: f64| 1.0 + v.clamp(-100.0, 100.0) / 100.0;
        let (gain, k, sat) = (f(self.brightness), f(self.contrast), f(self.saturation));
        let luma = [0.2126, 0.7152, 0.0722];
        let mut m = [[0.0; 4]; 3];
        for (r, row) in m.iter_mut().enumerate() {
            for c in 0..3 {
                row[c] = k * gain * (luma[c] * (1.0 - sat) + if r == c { sat } else { 0.0 });
            }
            row[3] = 127.5 * (1.0 - k);
        }
        m
    }

    /// Adjust straight (not premultiplied) RGBA pixels in place.
    pub fn apply(&self, rgba: &mut [u8]) {
        if self.is_none() {
            return;
        }
        let m = self.matrix();
        for px in rgba.chunks_exact_mut(4) {
            let (r, g, b) = (px[0] as f64, px[1] as f64, px[2] as f64);
            for (c, row) in m.iter().enumerate() {
                px[c] = (row[0] * r + row[1] * g + row[2] * b + row[3]).round().clamp(0.0, 255.0) as u8;
            }
        }
    }

    /// Tells differently adjusted copies of one picture apart.
    pub fn key(&self) -> String {
        format!("{}/{}/{}", self.brightness, self.contrast, self.saturation)
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Layer {
    pub name: String,
    /// Id of the picture in the image store.
    pub image: String,
    #[serde(default)]
    pub placement: Placement,
    #[serde(default = "d_one")]
    pub opacity: f64,
    #[serde(default = "d_true")]
    pub visible: bool,
    #[serde(default, skip_serializing_if = "Adjust::is_none")]
    pub adjust: Adjust,
    /// A text layer's wording and look, to edit it again. Its picture is the text already drawn, so
    /// nothing here needs to understand it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub text: Option<serde_json::Value>,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Stacks {
    #[serde(default)]
    pub panel: Vec<Layer>,
    #[serde(default)]
    pub wheel: Vec<Layer>,
    #[serde(default)]
    pub button: Vec<Layer>,
}

impl Stacks {
    pub fn get(&self, key: &str) -> &[Layer] {
        match key {
            "wheel" => &self.wheel,
            "button" => &self.button,
            _ => &self.panel,
        }
    }

    pub fn get_mut(&mut self, key: &str) -> &mut Vec<Layer> {
        match key {
            "wheel" => &mut self.wheel,
            "button" => &mut self.button,
            _ => &mut self.panel,
        }
    }

    pub fn all(&self) -> impl Iterator<Item = (&'static str, &Layer)> {
        PIECES.iter().flat_map(move |(k, _)| self.get(k).iter().map(move |l| (*k, l)))
    }
}

fn d_white() -> String {
    "#ffffff".into()
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Document {
    pub geometry: Geometry,
    #[serde(default)]
    pub options: FitOptions,
    /// Bottom to top.
    #[serde(default)]
    pub stacks: Stacks,
    #[serde(default)]
    pub fill_background: bool,
    #[serde(default = "d_white")]
    pub background: String,
    #[serde(default = "d_one")]
    pub art_opacity: f64,
}

impl Document {
    pub fn new(geometry: Geometry) -> Self {
        Document {
            geometry,
            options: FitOptions::default(),
            stacks: Stacks::default(),
            fill_background: false,
            background: d_white(),
            art_opacity: 1.0,
        }
    }

    pub fn shapes(&self) -> Shapes {
        cut_shapes(&self.geometry, &self.options)
    }

    pub fn piece_enabled(&self, key: &str) -> bool {
        match key {
            "wheel" => self.options.wheel_piece,
            "button" => self.options.button_piece,
            _ => true,
        }
    }

    pub fn has_content(&self) -> bool {
        self.fill_background || self.stacks.all().any(|(k, l)| l.visible && self.piece_enabled(k))
    }

    /// Area (face mm, incl. bleed) a layer on piece `key` fills when fitted: the piece at its home spot.
    pub fn piece_area(&self, key: &str) -> RRect {
        let (g, b) = (&self.geometry, self.options.bleed);
        match key {
            "button" => Circle { cx: g.wheel_cx, cy: g.wheel_cy, d: g.button_piece_d + 2.0 * b }.bbox(),
            "wheel" => Circle { cx: g.wheel_cx, cy: g.wheel_cy, d: g.wheel_piece_d + 2.0 * b }.bbox(),
            _ => self.shapes().outline.offset(b),
        }
    }
}

fn d_paper() -> String {
    "Letter".into()
}
fn d_copies() -> u32 {
    1
}
fn d_guide() -> String {
    DEFAULT_GUIDE_COLOR.into()
}

fn d_bar() -> f64 {
    BAR_MM
}

/// Length of the calibration bar, mm.
pub const BAR_MM: f64 = 50.0;
pub const DEFAULT_GUIDE_COLOR: &str = "#ff00ff";

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct PrintOptions {
    #[serde(default = "d_paper")]
    pub paper: String,
    #[serde(default = "d_copies")]
    pub copies: u32,
    #[serde(default = "d_true")]
    pub guides: bool,
    #[serde(default)]
    pub crop_marks: bool,
    #[serde(default = "d_true")]
    pub ruler: bool,
    #[serde(default)]
    pub mirror: bool,
    #[serde(default = "d_guide")]
    pub guide_color: String,
    /// What the sheet's 50 mm bar measured on this printer; the sheet is scaled to make up for it.
    #[serde(default = "d_bar")]
    pub bar_mm: f64,
}

impl PrintOptions {
    /// How much bigger to draw the sheet so it comes out of this printer at its real size.
    pub fn correction(&self) -> f64 {
        if (BAR_MM * 0.9..=BAR_MM * 1.1).contains(&self.bar_mm) { BAR_MM / self.bar_mm } else { 1.0 }
    }
}

impl Default for PrintOptions {
    fn default() -> Self {
        serde_json::from_str("{}").expect("defaults")
    }
}

/// Paper sizes in mm (width, height).
pub fn paper_size(name: &str) -> (f64, f64) {
    match name {
        "A4" => (210.0, 297.0),
        _ => (215.9, 279.4),
    }
}

pub const PAPERS: [&str; 2] = ["Letter", "A4"];

/// An sRGB colour with alpha, 0..1.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Rgba {
    pub r: f64,
    pub g: f64,
    pub b: f64,
    pub a: f64,
}

impl Rgba {
    pub const BLACK: Rgba = Rgba { r: 0.0, g: 0.0, b: 0.0, a: 1.0 };

    /// "#rrggbb" or "#rrggbbaa"; anything unreadable is magenta, so it shows.
    pub fn hex(s: &str) -> Rgba {
        let h = s.trim().trim_start_matches('#');
        let p = |i: usize| u8::from_str_radix(h.get(i..i + 2).unwrap_or("ff"), 16).unwrap_or(255) as f64 / 255.0;
        match h.len() {
            6 => Rgba { r: p(0), g: p(2), b: p(4), a: 1.0 },
            8 => Rgba { r: p(0), g: p(2), b: p(4), a: p(6) },
            3 => {
                let q = |i: usize| {
                    u8::from_str_radix(&h[i..i + 1].repeat(2), 16).unwrap_or(255) as f64 / 255.0
                };
                Rgba { r: q(0), g: q(1), b: q(2), a: 1.0 }
            }
            _ => Rgba { r: 1.0, g: 0.0, b: 1.0, a: 1.0 },
        }
    }
}
