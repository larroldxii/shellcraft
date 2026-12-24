//! Front-face geometry for iPod art-insert templates.
//!
//! Every value is in millimetres, seen from the FRONT of the iPod: origin at the top-left corner of
//! the front face, x to the right, y downward. The top edge is the headphone-jack / hold-switch end;
//! the dock connector is at the bottom.

use serde::{Deserialize, Serialize};

pub const MM_PER_INCH: f64 = 25.4;
/// Space between the bleed edges of separately printed pieces.
pub const PART_GAP: f64 = 3.0;

pub const COVERAGE_FULL: &str = "full";
pub const COVERAGE_LOWER: &str = "lower";
pub const COVERAGES: [(&str, &str); 2] = [(COVERAGE_FULL, "Full face"), (COVERAGE_LOWER, "Below screen only")];
/// How wide the below-screen panel is: inside the metal mid-frame's opening, or the full inside of the shell.
pub const LOWER_FITS: [(&str, &str); 2] = [("frame", "Inside the metal frame"), ("shell", "Full shell width")];

/// Axis-aligned rounded rectangle. `rt` overrides the radius of the two top corners.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct RRect {
    pub x: f64,
    pub y: f64,
    pub w: f64,
    pub h: f64,
    #[serde(default)]
    pub r: f64,
    #[serde(default)]
    pub rt: Option<f64>,
}

impl RRect {
    pub fn new(x: f64, y: f64, w: f64, h: f64, r: f64) -> Self {
        Self { x, y, w, h, r, rt: None }
    }

    pub fn top_r(&self) -> f64 {
        self.rt.unwrap_or(self.r)
    }

    /// Grow (d > 0) or shrink (d < 0) every side by d; the corner radii follow the offset exactly.
    pub fn offset(&self, d: f64) -> RRect {
        let w = (self.w + 2.0 * d).max(0.0);
        let h = (self.h + 2.0 * d).max(0.0);
        let clamp = |rad: f64| (rad + d).min(w / 2.0).min(h / 2.0).max(0.0);
        RRect { x: self.x - d, y: self.y - d, w, h, r: clamp(self.r), rt: self.rt.map(clamp) }
    }

    pub fn cx(&self) -> f64 {
        self.x + self.w / 2.0
    }

    pub fn cy(&self) -> f64 {
        self.y + self.h / 2.0
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct Circle {
    pub cx: f64,
    pub cy: f64,
    pub d: f64,
}

impl Circle {
    pub fn offset(&self, delta: f64) -> Circle {
        Circle { cx: self.cx, cy: self.cy, d: (self.d + 2.0 * delta).max(0.0) }
    }

    pub fn bbox(&self) -> RRect {
        RRect::new(self.cx - self.d / 2.0, self.cy - self.d / 2.0, self.d, self.d, 0.0)
    }

    pub fn contains(&self, x: f64, y: f64) -> bool {
        (x - self.cx).powi(2) + (y - self.cy).powi(2) <= (self.d / 2.0).powi(2)
    }
}

/// Annulus: outer diameter d with a centred hole of diameter hole_d.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
pub struct Ring {
    pub cx: f64,
    pub cy: f64,
    pub d: f64,
    pub hole_d: f64,
}

impl Ring {
    /// Grow (delta > 0) outward and into the hole, or shrink both edges (delta < 0).
    pub fn offset(&self, delta: f64) -> Ring {
        Ring {
            cx: self.cx,
            cy: self.cy,
            d: (self.d + 2.0 * delta).max(0.0),
            hole_d: (self.hole_d - 2.0 * delta).max(0.0),
        }
    }

    pub fn outer(&self) -> Circle {
        Circle { cx: self.cx, cy: self.cy, d: self.d }
    }

    pub fn inner(&self) -> Circle {
        Circle { cx: self.cx, cy: self.cy, d: self.hole_d }
    }
}

fn d_lower_top() -> f64 {
    50.5
}
fn d_button_piece() -> f64 {
    13.2
}
fn d_wheel_piece() -> f64 {
    37.6
}
fn d_wheel_piece_hole() -> f64 {
    14.3
}
fn d_lower_side() -> f64 {
    3.9
}
fn d_lower_bottom() -> f64 {
    100.6
}
fn d_lower_r() -> f64 {
    2.5
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Geometry {
    pub name: String,
    #[serde(default)]
    pub note: String,
    // Outer front face (context only, never cut)
    pub face_w: f64,
    pub face_h: f64,
    pub face_r: f64,
    // Insert outline = the sheet's outer cut line
    pub insert_x: f64,
    pub insert_y: f64,
    pub insert_w: f64,
    pub insert_h: f64,
    pub insert_r: f64,
    // Screen cutout
    pub screen_x: f64,
    pub screen_y: f64,
    pub screen_w: f64,
    pub screen_h: f64,
    pub screen_r: f64,
    // LCD pixel area (preview only)
    pub lcd_x: f64,
    pub lcd_y: f64,
    pub lcd_w: f64,
    pub lcd_h: f64,
    // Click wheel cutout and the parts that show through it (preview only)
    pub wheel_cx: f64,
    pub wheel_cy: f64,
    pub wheel_d: f64,
    pub wheel_outer_d: f64,
    pub button_d: f64,
    /// Top cut line of the "Below screen only" shape, inside the metal frame.
    #[serde(default = "d_lower_top")]
    pub lower_top: f64,
    /// The same at full shell width. Missing in projects from before 0.1.2, which used `lower_top` for both.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lower_top_shell: Option<f64>,
    /// Printed circle for the centre button (a little under the 13.7 mm button so it sits inside the rim).
    #[serde(default = "d_button_piece")]
    pub button_piece_d: f64,
    /// Printed ring for the click wheel (just inside the 38 mm wheel, clear of the centre button).
    #[serde(default = "d_wheel_piece")]
    pub wheel_piece_d: f64,
    #[serde(default = "d_wheel_piece_hole")]
    pub wheel_piece_hole_d: f64,
    /// Opening in the metal mid-frame below the screen: face edge to the opening's left/right edge.
    #[serde(default = "d_lower_side")]
    pub lower_side: f64,
    /// Face top to the opening's bottom edge.
    #[serde(default = "d_lower_bottom")]
    pub lower_bottom: f64,
    /// The opening's bottom corner radius.
    #[serde(default = "d_lower_r")]
    pub lower_r: f64,
}

/// (section title, [(field, label, tooltip)]) - drives the advanced geometry editor.
pub const GEOMETRY_FIELDS: &[(&str, &[(&str, &str, &str)])] = &[
    ("Front face (reference)", &[
        ("face_w", "Width", "Outer width of the iPod's front face."),
        ("face_h", "Height", "Outer height of the iPod's front face."),
        ("face_r", "Corner radius", "Corner radius of the front face seen from the front."),
    ]),
    ("Insert outline", &[
        ("insert_x", "Left", "Distance from the face's left edge to the insert's left cut line."),
        ("insert_y", "Top", "Distance from the face's top edge to the insert's top cut line."),
        ("insert_w", "Width", "Width of the insert."),
        ("insert_h", "Height", "Height of the insert."),
        ("insert_r", "Corner radius", "Corner radius of the insert."),
        ("lower_top", "Top edge (inside frame)", "Face top edge to the straight top cut of the below-screen panel inside the metal frame."),
        ("lower_top_shell", "Top edge (full width)", "Face top edge to the straight top cut of the below-screen panel at full shell width."),
        ("lower_side", "Frame side margin", "Face side edge to the metal frame's opening (below-screen panel inside the frame)."),
        ("lower_bottom", "Frame bottom edge", "Face top edge to the bottom of the metal frame's opening."),
        ("lower_r", "Frame corner radius", "Bottom corner radius of the metal frame's opening."),
    ]),
    ("Screen cutout", &[
        ("screen_x", "Left", "Face left edge to the screen cutout's left edge."),
        ("screen_y", "Top", "Face top edge to the screen cutout's top edge."),
        ("screen_w", "Width", "Width of the screen cutout."),
        ("screen_h", "Height", "Height of the screen cutout."),
        ("screen_r", "Corner radius", "Corner radius of the screen cutout."),
    ]),
    ("LCD pixel area (preview only)", &[
        ("lcd_x", "Left", "Face left edge to the first pixel column."),
        ("lcd_y", "Top", "Face top edge to the first pixel row."),
        ("lcd_w", "Width", "Width of the 320 px pixel area."),
        ("lcd_h", "Height", "Height of the 240 px pixel area."),
    ]),
    ("Click wheel", &[
        ("wheel_cx", "Centre X", "Face left edge to the click wheel's centre."),
        ("wheel_cy", "Centre Y", "Face top edge to the click wheel's centre."),
        ("wheel_d", "Cutout diameter", "Diameter of the hole cut in the insert for the click wheel."),
        ("wheel_outer_d", "Wheel diameter", "Diameter of the click wheel itself (preview only)."),
        ("button_d", "Centre button", "Diameter of the centre button (preview only)."),
        ("button_piece_d", "Button piece diameter", "Diameter of the printed centre-button piece."),
        ("wheel_piece_d", "Wheel piece diameter", "Outer diameter of the printed click-wheel ring."),
        ("wheel_piece_hole_d", "Wheel piece hole", "Diameter of the hole in the click-wheel ring (around the centre button)."),
    ]),
];

// Sources
//  - Face, screen window, click wheel and centre button: Apple "Case Design Guidelines for Apple Devices"
//    (Release R11), dimensional drawings Fig 3-53/3-54 (iPod classic 160 GB / 80 GB) and Fig 3-55/3-56
//    (iPod 5th gen 60/80 GB / 30 GB), measured from the PDF's vector paths. Labelled values on the drawings:
//    classic window 52.0 x 39.5, wheel 38.0, centre button 13.7; 5G window 52.42 x 39.94, wheel 38.10.
//  - LCD pixel area: 320 x 240 px at Apple's 0.156 mm dot pitch = 49.92 x 37.44 mm, assumed centred in the window.
//  - Insert outline: 59.8 x 102.5 mm (1.0 mm in from the sides, 0.5 mm from top/bottom), the size of a
//    community insert reported to fit a 7th-gen clear front. Not from Apple: confirm with a fit-test print.
//  - Wheel cutout: wheel opening + 0.25 mm per side so the paper never touches the wheel.
//  - Below-screen top edge inside the metal frame: 55.5 mm, set by the user from their own iPod Video build. It is
//    below the top of the wheel hole (about 53.8 mm), so the hole opens through the panel's top edge.
//  - Below-screen top edge at full shell width: 50.5 mm, measured from a photo of a clear-shell classic with a lower-panel insert
//    (referenced to the LCD pixel area and the 38 mm wheel). Roughly +/- 1 mm; the 5G uses the same value unverified.
//  - Mid-frame opening below the screen (3.9 mm side margins, bottom at 100.6 mm): the area a user's lower-panel
//    art filled in that same photo, i.e. the board area inside the metal frame's rim. Also roughly +/- 1 mm.
pub fn presets() -> Vec<Geometry> {
    let classic = Geometry {
        name: "iPod classic (6th / 6.5th / 7th gen)".into(),
        note: "80 / 120 / 160 GB, 2007-2009. Screen and wheel positions are from Apple's dimensional drawings. \
               The outline is a known-good community size - print a fit test first."
            .into(),
        face_w: 61.8,
        face_h: 103.5,
        face_r: 6.0,
        insert_x: 1.0,
        insert_y: 0.5,
        insert_w: 59.8,
        insert_h: 102.5,
        insert_r: 5.0,
        screen_x: 4.9,
        screen_y: 4.89,
        screen_w: 52.0,
        screen_h: 39.5,
        screen_r: 1.4,
        lcd_x: 5.94,
        lcd_y: 5.92,
        lcd_w: 49.92,
        lcd_h: 37.44,
        wheel_cx: 30.9,
        wheel_cy: 73.06,
        wheel_d: 38.5,
        wheel_outer_d: 38.0,
        button_d: 13.7,
        lower_top: 55.5,
        lower_top_shell: Some(50.5),
        button_piece_d: 13.2,
        wheel_piece_d: 37.6,
        wheel_piece_hole_d: 14.3,
        lower_side: 3.9,
        lower_bottom: 100.6,
        lower_r: 2.5,
    };
    let video = Geometry {
        name: "iPod Video (5th / 5.5th gen)".into(),
        note: "30 / 60 / 80 GB, 2005-2007. Screen and wheel positions are from Apple's dimensional drawings. \
               The outline is a known-good community size - print a fit test first."
            .into(),
        screen_x: 4.69,
        screen_y: 4.69,
        screen_w: 52.42,
        screen_h: 39.94,
        screen_r: 1.6,
        lcd_x: 5.94,
        lcd_y: 5.94,
        wheel_cy: 73.07,
        wheel_d: 38.6,
        ..classic.clone()
    };
    vec![classic, video]
}

pub fn preset(name: &str) -> Option<Geometry> {
    presets().into_iter().find(|g| g.name == name)
}

impl Geometry {
    /// The numeric fields by name, for the advanced editor and "edited" checks.
    pub fn numeric(&self) -> Vec<(&'static str, f64)> {
        let v = serde_json::to_value(self).unwrap_or_default();
        GEOMETRY_FIELDS
            .iter()
            .flat_map(|(_, items)| items.iter())
            .map(|(name, _, _)| (*name, v.get(*name).and_then(|x| x.as_f64()).unwrap_or(0.0)))
            .collect()
    }
}

fn d_bleed() -> f64 {
    1.5
}
fn d_coverage() -> String {
    COVERAGE_FULL.into()
}
fn d_lower_fit() -> String {
    "frame".into()
}
fn d_true() -> bool {
    true
}

/// User adjustments applied on top of the model geometry.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FitOptions {
    /// Artwork printed past every cut line.
    #[serde(default = "d_bleed")]
    pub bleed: f64,
    /// Shrink the outer outline on all sides (positive = smaller).
    #[serde(default)]
    pub outline_inset: f64,
    /// Enlarge the screen cutout on all sides.
    #[serde(default)]
    pub screen_grow: f64,
    /// Enlarge the wheel cutout radius.
    #[serde(default)]
    pub wheel_grow: f64,
    /// Full face, or only the panel below the screen.
    #[serde(default = "d_coverage")]
    pub coverage: String,
    /// Below-screen panel: inside the metal frame's opening, or the full shell width.
    #[serde(default = "d_lower_fit")]
    pub lower_fit: String,
    /// Cut a hole for the click wheel.
    #[serde(default = "d_true")]
    pub wheel_hole: bool,
    /// Print a round piece for the centre button.
    #[serde(default = "d_true")]
    pub button_piece: bool,
    /// Print a ring for the click wheel.
    #[serde(default)]
    pub wheel_piece: bool,
}

impl Default for FitOptions {
    fn default() -> Self {
        serde_json::from_str("{}").expect("defaults")
    }
}

/// Final cut lines in face coordinates. A missing piece is None.
///
/// Extra pieces have a printed position and a home (where they sit on the iPod). The centre-button
/// piece is printed inside the wheel hole when there is one (that area is waste anyway); otherwise
/// extra pieces are printed in a row under the insert.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Shapes {
    pub outline: RRect,
    pub screen: Option<RRect>,
    pub wheel: Option<Circle>,
    pub button: Option<Circle>,
    pub button_home: Option<Circle>,
    pub wheel_piece: Option<Ring>,
    pub wheel_piece_home: Option<Ring>,
}

impl Shapes {
    pub fn button_in_hole(&self) -> bool {
        self.button.is_some() && self.button == self.button_home && self.wheel.is_some()
    }

    /// Bounding box of everything printed (insert and extra pieces, plus bleed).
    pub fn art_bounds(&self, bleed: f64) -> RRect {
        let b = self.outline.offset(bleed);
        let (mut x0, mut y0, mut x1, mut y1) = (b.x, b.y, b.x + b.w, b.y + b.h);
        let mut extras = Vec::new();
        if let Some(btn) = self.button {
            if !self.button_in_hole() {
                extras.push(btn.offset(bleed));
            }
        }
        if let Some(r) = self.wheel_piece {
            extras.push(r.outer().offset(bleed));
        }
        for c in extras {
            let r = c.d / 2.0;
            x0 = x0.min(c.cx - r);
            y0 = y0.min(c.cy - r);
            x1 = x1.max(c.cx + r);
            y1 = y1.max(c.cy + r);
        }
        RRect::new(x0, y0, x1 - x0, y1 - y0, 0.0)
    }
}

pub fn cut_shapes(g: &Geometry, opts: &FitOptions) -> Shapes {
    let (outline, screen) = if opts.coverage == COVERAGE_LOWER {
        // Straight top cut below the screen with square top corners. Sides and bottom follow either the
        // metal mid-frame's opening (so the paper sits in front of the board, not on the frame) or the shell.
        let outline = if opts.lower_fit == "frame" {
            RRect {
                x: g.lower_side,
                y: g.lower_top,
                w: g.face_w - 2.0 * g.lower_side,
                h: g.lower_bottom - g.lower_top,
                r: g.lower_r,
                rt: Some(0.0),
            }
        } else {
            let bottom = g.insert_y + g.insert_h;
            let top = g.lower_top_shell.unwrap_or(g.lower_top);
            RRect { x: g.insert_x, y: top, w: g.insert_w, h: bottom - top, r: g.insert_r, rt: Some(0.0) }
        };
        (outline, None)
    } else {
        let outline = RRect::new(g.insert_x, g.insert_y, g.insert_w, g.insert_h, g.insert_r);
        let screen = RRect::new(g.screen_x, g.screen_y, g.screen_w, g.screen_h, g.screen_r).offset(opts.screen_grow);
        (outline, Some(screen))
    };
    let outline = outline.offset(-opts.outline_inset);
    let wheel = opts.wheel_hole.then(|| Circle { cx: g.wheel_cx, cy: g.wheel_cy, d: g.wheel_d }.offset(opts.wheel_grow));

    // Extra pieces that don't fit in the wheel hole go in a row under the insert, left to right.
    let b = opts.bleed;
    let mut row_x = outline.x;
    let row_top = outline.y + outline.h + 2.0 * b + PART_GAP;
    let mut next_slot = |d: f64| {
        let (cx, cy) = (row_x + d / 2.0, row_top + d / 2.0);
        row_x = cx + d / 2.0 + 2.0 * b + PART_GAP;
        (cx, cy)
    };

    let (mut ring, mut ring_home) = (None, None);
    if opts.wheel_piece {
        ring_home = Some(Ring { cx: g.wheel_cx, cy: g.wheel_cy, d: g.wheel_piece_d, hole_d: g.wheel_piece_hole_d });
        let (cx, cy) = next_slot(g.wheel_piece_d);
        ring = Some(Ring { cx, cy, d: g.wheel_piece_d, hole_d: g.wheel_piece_hole_d });
    }
    let (mut button, mut home) = (None, None);
    if opts.button_piece {
        let h = Circle { cx: g.wheel_cx, cy: g.wheel_cy, d: g.button_piece_d };
        home = Some(h);
        button = Some(if wheel.is_some() {
            h
        } else {
            let (cx, cy) = next_slot(g.button_piece_d);
            Circle { cx, cy, d: g.button_piece_d }
        });
    }
    Shapes { outline, screen, wheel, button, button_home: home, wheel_piece: ring, wheel_piece_home: ring_home }
}

/// Human-readable problems with the cut layout (holes outside the outline or touching each other).
pub fn check_shapes(s: &Shapes) -> Vec<String> {
    let mut problems = Vec::new();
    let o = s.outline;
    if let Some(sc) = s.screen {
        if sc.x < o.x || sc.y < o.y || sc.x + sc.w > o.x + o.w || sc.y + sc.h > o.y + o.h {
            problems.push("The screen cutout extends past the insert outline.".to_string());
        }
    }
    if let Some(w) = s.wheel {
        let r = w.d / 2.0;
        // On a below-screen panel (no screen cutout) the hole may open through the straight top edge.
        let past_top = if s.screen.is_some() { w.cy - r < o.y } else { w.cy <= o.y };
        if w.cx - r < o.x || w.cx + r > o.x + o.w || past_top || w.cy + r > o.y + o.h {
            problems.push("The wheel cutout extends past the insert outline.".to_string());
        }
        if let Some(sc) = s.screen {
            if w.cy - r < sc.y + sc.h {
                problems.push("The wheel cutout overlaps the screen cutout.".to_string());
            }
        }
        if s.button_in_hole() && s.button.map(|b| b.d / 2.0 > r - 1.0).unwrap_or(false) {
            problems.push("The centre-button piece is too big for the wheel hole.".to_string());
        }
    }
    if let Some(wp) = s.wheel_piece {
        if wp.hole_d >= wp.d - 1.0 {
            problems.push("The click-wheel piece's hole is as big as the piece.".to_string());
        }
    }
    problems
}

pub fn fmt_num(v: f64) -> String {
    let s = format!("{v:.3}");
    let s = s.trim_end_matches('0').trim_end_matches('.');
    if s == "-0" { "0".into() } else { s.to_string() }
}

pub fn svg_rrect_path(r: &RRect) -> String {
    let (x, y, w, h, rt, rb) = (r.x, r.y, r.w, r.h, r.top_r(), r.r);
    let f = fmt_num;
    let arc = |rad: f64, ex: f64, ey: f64| {
        if rad > 0.0 { format!("A{} {} 0 0 1 {} {}", f(rad), f(rad), f(ex), f(ey)) } else { String::new() }
    };
    format!(
        "M{} {}H{}{}V{}{}H{}{}V{}{}Z",
        f(x + rt),
        f(y),
        f(x + w - rt),
        arc(rt, x + w, y + rt),
        f(y + h - rb),
        arc(rb, x + w - rb, y + h),
        f(x + rb),
        arc(rb, x, y + h - rb),
        f(y + rt),
        arc(rt, x + rt, y)
    )
}

/// Circle as two arcs, so cutters that ignore <circle> still get a path.
pub fn svg_circle_path(c: &Circle) -> String {
    let r = c.d / 2.0;
    let f = fmt_num;
    let a = format!("A{} {} 0 1 1 ", f(r), f(r));
    format!("M{} {}{a}{} {}{a}{} {}Z", f(c.cx - r), f(c.cy), f(c.cx + r), f(c.cy), f(c.cx - r), f(c.cy))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn below_screen_top_edges() {
        for g in presets() {
            let mut o = FitOptions { coverage: COVERAGE_LOWER.into(), ..Default::default() };
            let s = cut_shapes(&g, &o);
            assert_eq!(s.outline.y, 55.5, "inside the frame");
            assert!(s.wheel.is_some() && check_shapes(&s).is_empty(), "{:?}", check_shapes(&s));
            o.lower_fit = "shell".into();
            assert_eq!(cut_shapes(&g, &o).outline.y, 50.5, "full shell width");
        }
    }

    #[test]
    fn older_projects_keep_their_top_edge() {
        let mut v = serde_json::to_value(&presets()[0]).unwrap();
        v["lower_top"] = 51.2.into();
        v.as_object_mut().unwrap().remove("lower_top_shell");
        let g: Geometry = serde_json::from_value(v).unwrap();
        for fit in ["frame", "shell"] {
            let o = FitOptions { coverage: COVERAGE_LOWER.into(), lower_fit: fit.into(), ..Default::default() };
            assert_eq!(cut_shapes(&g, &o).outline.y, 51.2, "{fit}");
        }
    }
}
