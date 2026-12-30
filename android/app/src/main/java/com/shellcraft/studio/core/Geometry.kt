package com.shellcraft.studio.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.max
import kotlin.math.min

// Front-face geometry for iPod art-insert templates.
//
// Every value is in millimetres, seen from the FRONT of the iPod: origin at the top-left corner of the
// front face, x to the right, y downward. The top edge is the headphone-jack / hold-switch end; the dock
// connector is at the bottom. The Windows app has the same numbers in core/src/geometry.rs, and both are
// checked against tests/reference/shapes.json.

const val MM_PER_INCH = 25.4

/** Space between the bleed edges of separately printed pieces. */
const val PART_GAP = 3.0

enum class Coverage(val key: String, val label: String) {
    Full("full", "Full face"), Lower("lower", "Below screen only");
    companion object { fun of(k: String) = entries.firstOrNull { it.key == k } ?: Full }
}

/** How wide the below-screen panel is: inside the metal mid-frame's opening, or the full inside of the shell. */
enum class LowerFit(val key: String, val label: String) {
    Frame("frame", "Inside the metal frame"), Shell("shell", "Full shell width");
    companion object { fun of(k: String) = entries.firstOrNull { it.key == k } ?: Shell }
}

/** Axis-aligned rounded rectangle. [rt] overrides the radius of the two top corners. */
data class RRect(val x: Double, val y: Double, val w: Double, val h: Double, val r: Double = 0.0, val rt: Double? = null) {
    val topR get() = rt ?: r
    val cx get() = x + w / 2
    val cy get() = y + h / 2

    /** Grow (d > 0) or shrink (d < 0) every side by d; the corner radii follow the offset exactly. */
    fun offset(d: Double): RRect {
        val nw = max(0.0, w + 2 * d)
        val nh = max(0.0, h + 2 * d)
        fun clamp(rad: Double) = max(0.0, min(min(rad + d, nw / 2), nh / 2))
        return RRect(x - d, y - d, nw, nh, clamp(r), rt?.let(::clamp))
    }
}

data class Circle(val cx: Double, val cy: Double, val d: Double) {
    fun offset(delta: Double) = copy(d = max(0.0, d + 2 * delta))
    fun bbox() = RRect(cx - d / 2, cy - d / 2, d, d)
    fun contains(x: Double, y: Double) = (x - cx) * (x - cx) + (y - cy) * (y - cy) <= d * d / 4
}

/** Annulus: outer diameter d with a centred hole of diameter holeD. */
data class Ring(val cx: Double, val cy: Double, val d: Double, val holeD: Double) {
    /** Grow (delta > 0) outward and into the hole, or shrink both edges (delta < 0). */
    fun offset(delta: Double) = copy(d = max(0.0, d + 2 * delta), holeD = max(0.0, holeD - 2 * delta))
    val outer get() = Circle(cx, cy, d)
    val inner get() = Circle(cx, cy, holeD)
}

data class Geometry(
    val name: String,
    val note: String,
    // Outer front face (context only, never cut)
    val faceW: Double, val faceH: Double, val faceR: Double,
    // Insert outline = the sheet's outer cut line
    val insertX: Double, val insertY: Double, val insertW: Double, val insertH: Double, val insertR: Double,
    // Screen cutout
    val screenX: Double, val screenY: Double, val screenW: Double, val screenH: Double, val screenR: Double,
    // LCD pixel area (preview only)
    val lcdX: Double, val lcdY: Double, val lcdW: Double, val lcdH: Double,
    // Click wheel cutout and the parts that show through it (preview only)
    val wheelCx: Double, val wheelCy: Double, val wheelD: Double, val wheelOuterD: Double, val buttonD: Double,
    /** Top cut line of the "Below screen only" shape, inside the metal frame. */
    val lowerTop: Double = 50.5,
    /** The same at full shell width. */
    val lowerTopShell: Double = lowerTop,
    /** Printed circle for the centre button (a little under the 13.7 mm button so it sits inside the rim). */
    val buttonPieceD: Double = 13.2,
    /** Printed ring for the click wheel (just inside the 38 mm wheel, clear of the centre button). */
    val wheelPieceD: Double = 37.6,
    val wheelPieceHoleD: Double = 14.3,
    /** Opening in the metal mid-frame below the screen: face edge to its left/right edge, its bottom, its radius. */
    val lowerSide: Double = 3.9,
    val lowerBottom: Double = 100.6,
    val lowerR: Double = 2.5,
) {
    val screenRect get() = RRect(screenX, screenY, screenW, screenH, screenR)

    fun toJson(): Map<String, Any?> =
        linkedMapOf<String, Any?>("name" to name, "note" to note).also { m -> GEO_FIELDS.forEach { m[it.name] = it.get(this) } }

    /** Whether any measurement differs from the model's own. */
    fun editedFrom(preset: Geometry) = GEO_FIELDS.any { kotlin.math.abs(it.get(this) - it.get(preset)) > 1e-9 }

    companion object {
        /** Reads a project's geometry; null if a required measurement is missing. */
        fun fromJson(m: Map<String, Any?>): Geometry? {
            val required = GEO_FIELDS.filter { it.name !in OPTIONAL }
            if (m["name"] !is String || required.any { m[it.name] !is Number }) return null
            // Start from the values older projects relied on, then apply everything the file has.
            val lowerTop = m.num("lower_top", 50.5)
            var g = PRESETS[0].copy(name = m.str("name"), note = m.str("note"), lowerTop = lowerTop, lowerTopShell = lowerTop)
            for (f in GEO_FIELDS) (m[f.name] as? Number)?.let { g = f.set(g, it.toDouble()) }
            return g
        }

        private val OPTIONAL = setOf(
            "lower_top", "lower_top_shell", "button_piece_d", "wheel_piece_d", "wheel_piece_hole_d", "lower_side", "lower_bottom", "lower_r",
        )
    }
}

/** One editable measurement; [name] is its key in project files. */
class GeoField(val name: String, val label: String, val tip: String, val get: (Geometry) -> Double, val set: (Geometry, Double) -> Geometry)
class GeoSection(val title: String, val fields: List<GeoField>)

val GEO_SECTIONS = listOf(
    GeoSection("Front face (reference)", listOf(
        GeoField("face_w", "Width", "Outer width of the iPod's front face.", { it.faceW }, { g, v -> g.copy(faceW = v) }),
        GeoField("face_h", "Height", "Outer height of the iPod's front face.", { it.faceH }, { g, v -> g.copy(faceH = v) }),
        GeoField("face_r", "Corner radius", "Corner radius of the front face seen from the front.", { it.faceR }, { g, v -> g.copy(faceR = v) }),
    )),
    GeoSection("Insert outline", listOf(
        GeoField("insert_x", "Left", "Distance from the face's left edge to the insert's left cut line.", { it.insertX }, { g, v -> g.copy(insertX = v) }),
        GeoField("insert_y", "Top", "Distance from the face's top edge to the insert's top cut line.", { it.insertY }, { g, v -> g.copy(insertY = v) }),
        GeoField("insert_w", "Width", "Width of the insert.", { it.insertW }, { g, v -> g.copy(insertW = v) }),
        GeoField("insert_h", "Height", "Height of the insert.", { it.insertH }, { g, v -> g.copy(insertH = v) }),
        GeoField("insert_r", "Corner radius", "Corner radius of the insert.", { it.insertR }, { g, v -> g.copy(insertR = v) }),
        GeoField("lower_top", "Top edge (inside frame)", "Face top edge to the straight top cut of the below-screen panel inside the metal frame.", { it.lowerTop }, { g, v -> g.copy(lowerTop = v) }),
        GeoField("lower_top_shell", "Top edge (full width)", "Face top edge to the straight top cut of the below-screen panel at full shell width.", { it.lowerTopShell }, { g, v -> g.copy(lowerTopShell = v) }),
        GeoField("lower_side", "Frame side margin", "Face side edge to the metal frame's opening (below-screen panel inside the frame).", { it.lowerSide }, { g, v -> g.copy(lowerSide = v) }),
        GeoField("lower_bottom", "Frame bottom edge", "Face top edge to the bottom of the metal frame's opening.", { it.lowerBottom }, { g, v -> g.copy(lowerBottom = v) }),
        GeoField("lower_r", "Frame corner radius", "Bottom corner radius of the metal frame's opening.", { it.lowerR }, { g, v -> g.copy(lowerR = v) }),
    )),
    GeoSection("Screen cutout", listOf(
        GeoField("screen_x", "Left", "Face left edge to the screen cutout's left edge.", { it.screenX }, { g, v -> g.copy(screenX = v) }),
        GeoField("screen_y", "Top", "Face top edge to the screen cutout's top edge.", { it.screenY }, { g, v -> g.copy(screenY = v) }),
        GeoField("screen_w", "Width", "Width of the screen cutout.", { it.screenW }, { g, v -> g.copy(screenW = v) }),
        GeoField("screen_h", "Height", "Height of the screen cutout.", { it.screenH }, { g, v -> g.copy(screenH = v) }),
        GeoField("screen_r", "Corner radius", "Corner radius of the screen cutout.", { it.screenR }, { g, v -> g.copy(screenR = v) }),
    )),
    GeoSection("LCD pixel area (preview only)", listOf(
        GeoField("lcd_x", "Left", "Face left edge to the first pixel column.", { it.lcdX }, { g, v -> g.copy(lcdX = v) }),
        GeoField("lcd_y", "Top", "Face top edge to the first pixel row.", { it.lcdY }, { g, v -> g.copy(lcdY = v) }),
        GeoField("lcd_w", "Width", "Width of the 320 px pixel area.", { it.lcdW }, { g, v -> g.copy(lcdW = v) }),
        GeoField("lcd_h", "Height", "Height of the 240 px pixel area.", { it.lcdH }, { g, v -> g.copy(lcdH = v) }),
    )),
    GeoSection("Click wheel", listOf(
        GeoField("wheel_cx", "Centre X", "Face left edge to the click wheel's centre.", { it.wheelCx }, { g, v -> g.copy(wheelCx = v) }),
        GeoField("wheel_cy", "Centre Y", "Face top edge to the click wheel's centre.", { it.wheelCy }, { g, v -> g.copy(wheelCy = v) }),
        GeoField("wheel_d", "Cutout diameter", "Diameter of the hole cut in the insert for the click wheel.", { it.wheelD }, { g, v -> g.copy(wheelD = v) }),
        GeoField("wheel_outer_d", "Wheel diameter", "Diameter of the click wheel itself (preview only).", { it.wheelOuterD }, { g, v -> g.copy(wheelOuterD = v) }),
        GeoField("button_d", "Centre button", "Diameter of the centre button (preview only).", { it.buttonD }, { g, v -> g.copy(buttonD = v) }),
        GeoField("button_piece_d", "Button piece diameter", "Diameter of the printed centre-button piece.", { it.buttonPieceD }, { g, v -> g.copy(buttonPieceD = v) }),
        GeoField("wheel_piece_d", "Wheel piece diameter", "Outer diameter of the printed click-wheel ring.", { it.wheelPieceD }, { g, v -> g.copy(wheelPieceD = v) }),
        GeoField("wheel_piece_hole_d", "Wheel piece hole", "Diameter of the hole in the click-wheel ring (around the centre button).", { it.wheelPieceHoleD }, { g, v -> g.copy(wheelPieceHoleD = v) }),
    )),
)
val GEO_FIELDS = GEO_SECTIONS.flatMap { it.fields }

// Where the numbers come from is in README.md ("Geometry and sources") and core/src/geometry.rs.
val PRESETS: List<Geometry> = run {
    val outlineNote = "Screen and wheel positions are from Apple's dimensional drawings. The outline is a known-good community size - print a fit test first."
    val classic = Geometry(
        name = "iPod classic (6th / 6.5th / 7th gen)",
        note = "80 / 120 / 160 GB, 2007-2009. $outlineNote",
        faceW = 61.8, faceH = 103.5, faceR = 6.0,
        insertX = 1.0, insertY = 0.5, insertW = 59.8, insertH = 102.5, insertR = 5.0,
        screenX = 4.9, screenY = 4.89, screenW = 52.0, screenH = 39.5, screenR = 1.4,
        lcdX = 5.94, lcdY = 5.92, lcdW = 49.92, lcdH = 37.44,
        wheelCx = 30.9, wheelCy = 73.06, wheelD = 38.5, wheelOuterD = 38.0, buttonD = 13.7,
        lowerTop = 55.5, lowerTopShell = 50.5,
    )
    listOf(
        classic,
        classic.copy(
            name = "iPod Video (5th / 5.5th gen)",
            note = "30 / 60 / 80 GB, 2005-2007. $outlineNote",
            screenX = 4.69, screenY = 4.69, screenW = 52.42, screenH = 39.94, screenR = 1.6,
            lcdX = 5.94, lcdY = 5.94, wheelCy = 73.07, wheelD = 38.6,
        ),
    )
}

fun presetNamed(name: String) = PRESETS.firstOrNull { it.name == name }

/** User adjustments applied on top of the model geometry. */
data class FitOptions(
    /** Artwork printed past every cut line. */
    val bleed: Double = 1.5,
    /** Shrink the outer outline on all sides (positive = smaller). */
    val outlineInset: Double = 0.0,
    val screenGrow: Double = 0.0,
    val wheelGrow: Double = 0.0,
    val coverage: Coverage = Coverage.Full,
    val lowerFit: LowerFit = LowerFit.Frame,
    val wheelHole: Boolean = true,
    /** Print a round piece for the centre button. */
    val buttonPiece: Boolean = true,
    /** Print a ring for the click wheel. */
    val wheelPiece: Boolean = false,
) {
    fun toJson() = linkedMapOf<String, Any?>(
        "bleed" to bleed, "outline_inset" to outlineInset, "screen_grow" to screenGrow, "wheel_grow" to wheelGrow,
        "coverage" to coverage.key, "lower_fit" to lowerFit.key, "wheel_hole" to wheelHole, "button_piece" to buttonPiece,
        "wheel_piece" to wheelPiece,
    )

    companion object {
        fun fromJson(m: Map<String, Any?>, lowerFit: LowerFit = LowerFit.Frame) = FitOptions(
            bleed = m.num("bleed", 1.5), outlineInset = m.num("outline_inset", 0.0), screenGrow = m.num("screen_grow", 0.0),
            wheelGrow = m.num("wheel_grow", 0.0), coverage = Coverage.of(m.str("coverage")),
            lowerFit = if ("lower_fit" in m) LowerFit.of(m.str("lower_fit")) else lowerFit,
            wheelHole = m.bool("wheel_hole", true), buttonPiece = m.bool("button_piece", true), wheelPiece = m.bool("wheel_piece", false),
        )
    }
}

/**
 * Final cut lines in face coordinates. A missing piece is null.
 *
 * Extra pieces have a printed position and a home (where they sit on the iPod). The centre-button piece is
 * printed inside the wheel hole when there is one (that area is waste anyway); otherwise extra pieces are
 * printed in a row under the insert.
 */
data class Shapes(
    val outline: RRect,
    val screen: RRect?,
    val wheel: Circle?,
    val button: Circle?,
    val buttonHome: Circle?,
    val wheelPiece: Ring?,
    val wheelPieceHome: Ring?,
) {
    val buttonInHole get() = button != null && button == buttonHome && wheel != null

    /** Bounding box of everything printed (insert and extra pieces, plus bleed). */
    fun artBounds(bleed: Double): RRect {
        val b = outline.offset(bleed)
        var x0 = b.x; var y0 = b.y; var x1 = b.x + b.w; var y1 = b.y + b.h
        val extras = listOfNotNull(button?.takeIf { !buttonInHole }?.offset(bleed), wheelPiece?.outer?.offset(bleed))
        for (c in extras) {
            val r = c.d / 2
            x0 = min(x0, c.cx - r); y0 = min(y0, c.cy - r)
            x1 = max(x1, c.cx + r); y1 = max(y1, c.cy + r)
        }
        return RRect(x0, y0, x1 - x0, y1 - y0)
    }

    /** Human-readable problems with the cut layout (holes outside the outline or touching each other). */
    fun problems(): List<String> = buildList {
        val o = outline
        screen?.let { s ->
            if (s.x < o.x || s.y < o.y || s.x + s.w > o.x + o.w || s.y + s.h > o.y + o.h) add("The screen cutout extends past the insert outline.")
        }
        wheel?.let { w ->
            val r = w.d / 2
            // On a below-screen panel (no screen cutout) the hole may open through the straight top edge.
            val pastTop = if (screen != null) w.cy - r < o.y else w.cy <= o.y
            if (w.cx - r < o.x || w.cx + r > o.x + o.w || pastTop || w.cy + r > o.y + o.h) add("The wheel cutout extends past the insert outline.")
            if (screen != null && w.cy - r < screen.y + screen.h) add("The wheel cutout overlaps the screen cutout.")
            if (buttonInHole && button!!.d / 2 > r - 1) add("The centre-button piece is too big for the wheel hole.")
        }
        wheelPiece?.let { if (it.holeD >= it.d - 1) add("The click-wheel piece's hole is as big as the piece.") }
    }
}

fun cutShapes(g: Geometry, o: FitOptions): Shapes {
    val lower = o.coverage == Coverage.Lower
    val base = when {
        !lower -> RRect(g.insertX, g.insertY, g.insertW, g.insertH, g.insertR)
        // Straight top cut below the screen with square top corners. Sides and bottom follow either the metal
        // mid-frame's opening (so the paper sits in front of the board, not on the frame) or the shell.
        o.lowerFit == LowerFit.Frame -> RRect(g.lowerSide, g.lowerTop, g.faceW - 2 * g.lowerSide, g.lowerBottom - g.lowerTop, g.lowerR, 0.0)
        else -> RRect(g.insertX, g.lowerTopShell, g.insertW, g.insertY + g.insertH - g.lowerTopShell, g.insertR, 0.0)
    }
    val outline = base.offset(-o.outlineInset)
    val screen = if (lower) null else g.screenRect.offset(o.screenGrow)
    val wheel = if (o.wheelHole) Circle(g.wheelCx, g.wheelCy, g.wheelD).offset(o.wheelGrow) else null

    // Extra pieces that don't fit in the wheel hole go in a row under the insert, left to right.
    val b = o.bleed
    var rowX = outline.x
    val rowTop = outline.y + outline.h + 2 * b + PART_GAP
    fun nextSlot(d: Double): Pair<Double, Double> {
        val cx = rowX + d / 2
        rowX = cx + d / 2 + 2 * b + PART_GAP
        return cx to rowTop + d / 2
    }

    val ringHome = if (o.wheelPiece) Ring(g.wheelCx, g.wheelCy, g.wheelPieceD, g.wheelPieceHoleD) else null
    val ring = ringHome?.let { val (cx, cy) = nextSlot(it.d); it.copy(cx = cx, cy = cy) }
    val buttonHome = if (o.buttonPiece) Circle(g.wheelCx, g.wheelCy, g.buttonPieceD) else null
    val button = buttonHome?.let { if (wheel != null) it else { val (cx, cy) = nextSlot(it.d); it.copy(cx = cx, cy = cy) } }
    return Shapes(outline, screen, wheel, button, buttonHome, ring, ringHome)
}

/** Up to three decimals, without trailing zeros. */
fun fmtNum(v: Double): String {
    val s = BigDecimal(v).setScale(3, RoundingMode.HALF_EVEN).toPlainString().trimEnd('0').trimEnd('.')
    return if (s == "-0" || s.isEmpty()) "0" else s
}

/** Exactly three decimals. */
fun fmt3(v: Double): String = BigDecimal(v).setScale(3, RoundingMode.HALF_EVEN).toPlainString()

fun svgPath(r: RRect): String {
    val (x, y, w, h) = r
    val rt = r.topR
    val rb = r.r
    fun f(v: Double) = fmtNum(v)
    fun arc(rad: Double, ex: Double, ey: Double) = if (rad > 0) "A${f(rad)} ${f(rad)} 0 0 1 ${f(ex)} ${f(ey)}" else ""
    return "M${f(x + rt)} ${f(y)}H${f(x + w - rt)}${arc(rt, x + w, y + rt)}V${f(y + h - rb)}${arc(rb, x + w - rb, y + h)}" +
        "H${f(x + rb)}${arc(rb, x, y + h - rb)}V${f(y + rt)}${arc(rt, x + rt, y)}Z"
}

/** Circle as two arcs, so cutters that ignore <circle> still get a path. */
fun svgPath(c: Circle): String {
    val r = c.d / 2
    val a = "A${fmtNum(r)} ${fmtNum(r)} 0 1 1 "
    return "M${fmtNum(c.cx - r)} ${fmtNum(c.cy)}$a${fmtNum(c.cx + r)} ${fmtNum(c.cy)}$a${fmtNum(c.cx - r)} ${fmtNum(c.cy)}Z"
}
