package com.shellcraft.studio.core

import android.graphics.Color
import android.graphics.Matrix
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The printed pieces; each has its own stack of layers. */
enum class Piece(val key: String, val label: String) {
    Panel("panel", "Insert"), Wheel("wheel", "Click wheel"), Button("button", "Centre button");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } }
}

/** 2-D affine transform: x' = a·x + c·y + e, y' = b·x + d·y + f (the PDF convention). */
data class Affine(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {
    /** `this` after [m]: the result maps p to this(m(p)), like Canvas.concat. */
    fun then(m: Affine) = Affine(
        a * m.a + c * m.b, b * m.a + d * m.b, a * m.c + c * m.d, b * m.c + d * m.d, a * m.e + c * m.f + e, b * m.e + d * m.f + f,
    )

    fun apply(x: Double, y: Double) = Pt(a * x + c * y + e, b * x + d * y + f)

    /** Average linear scale (how many output units one input unit becomes). */
    val scaleFactor get() = sqrt(abs(a * d - b * c))

    fun invert(): Affine? {
        val det = a * d - b * c
        if (abs(det) < 1e-12) return null
        val (ia, ib, ic, id) = listOf(d / det, -b / det, -c / det, a / det)
        return Affine(ia, ib, ic, id, -(ia * e + ic * f), -(ib * e + id * f))
    }

    fun toMatrix() = Matrix().apply {
        setValues(floatArrayOf(a.toFloat(), c.toFloat(), e.toFloat(), b.toFloat(), d.toFloat(), f.toFloat(), 0f, 0f, 1f))
    }

    companion object {
        val IDENTITY = Affine(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        fun translate(x: Double, y: Double) = Affine(1.0, 0.0, 0.0, 1.0, x, y)
        fun scale(sx: Double, sy: Double) = Affine(sx, 0.0, 0.0, sy, 0.0, 0.0)

        /** Clockwise on screen (y down), in degrees. */
        fun rotate(deg: Double): Affine {
            val t = Math.toRadians(deg)
            return Affine(cos(t), sin(t), -sin(t), cos(t), 0.0, 0.0)
        }

        /** Mirror left-right around the vertical line x = cx. */
        fun mirrorAround(cx: Double) = Affine(-1.0, 0.0, 0.0, 1.0, 2 * cx, 0.0)
    }
}

data class Pt(val x: Double, val y: Double)

data class Placement(
    /** Image centre, face mm. */
    val cx: Double = 0.0,
    val cy: Double = 0.0,
    /** mm per source pixel. */
    val scale: Double = 0.1,
    /** Degrees, clockwise. */
    val rotation: Double = 0.0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
) {
    /** Image pixels (origin at the image centre) -> face mm. */
    fun transform() = Affine.translate(cx, cy).then(Affine.rotate(rotation))
        .then(Affine.scale(if (flipH) -scale else scale, if (flipV) -scale else scale))

    fun toJson() = linkedMapOf<String, Any?>("cx" to cx, "cy" to cy, "scale" to scale, "rotation" to rotation, "flip_h" to flipH, "flip_v" to flipV)

    companion object {
        fun fromJson(m: Map<String, Any?>) = Placement(
            m.num("cx", 0.0), m.num("cy", 0.0), m.num("scale", 0.1), m.num("rotation", 0.0), m.bool("flip_h", false), m.bool("flip_v", false),
        )
    }
}

data class Layer(
    val name: String,
    /** Id of the picture in the image store. */
    val image: String,
    val placement: Placement = Placement(),
    val opacity: Double = 1.0,
    val visible: Boolean = true,
    val adjust: Adjust = Adjust.NONE,
    /** A text layer's wording and look, to edit it again (its picture is the text already drawn). */
    val text: TextSpec? = null,
) {
    fun toJson() = linkedMapOf<String, Any?>(
        "name" to name, "image" to image, "placement" to placement.toJson(), "opacity" to opacity, "visible" to visible,
    ).also {
        if (!adjust.none) it["adjust"] = adjust.toJson()
        if (text != null) it["text"] = text.toJson()
    }
}

/** What's being designed. Immutable: every edit makes a new one, which is what undo keeps. */
data class Document(
    val geometry: Geometry,
    val options: FitOptions = FitOptions(),
    /** Bottom to top. */
    val stacks: Map<Piece, List<Layer>> = Piece.entries.associateWith { emptyList() },
    val fillBackground: Boolean = false,
    val background: String = "#ffffff",
    val artOpacity: Double = 1.0,
) {
    val shapes: Shapes by lazy(LazyThreadSafetyMode.PUBLICATION) { cutShapes(geometry, options) }

    fun layers(p: Piece): List<Layer> = stacks[p].orEmpty()
    fun withLayers(p: Piece, l: List<Layer>) = copy(stacks = stacks + (p to l))
    val allLayers get() = Piece.entries.flatMap { layers(it) }

    fun printed(p: Piece) = when (p) {
        Piece.Panel -> true
        Piece.Wheel -> options.wheelPiece
        Piece.Button -> options.buttonPiece
    }

    /** The printed pictures that will look blurry (name and DPI), worst first. */
    val blurry get() = Piece.entries.filter(::printed).flatMap(::layers).filter { it.visible && it.opacity > 0 }
        .map { it.name to printDpi(it.placement.scale) }.filter { it.second < BLURRY_DPI }.sortedBy { it.second }

    val hasContent get() = fillBackground || Piece.entries.any { p -> printed(p) && layers(p).any { it.visible } }

    /** Area (face mm, incl. bleed) a layer on [p] fills when fitted: the piece at its home spot. */
    fun pieceArea(p: Piece): RRect {
        val b = options.bleed
        return when (p) {
            Piece.Button -> Circle(geometry.wheelCx, geometry.wheelCy, geometry.buttonPieceD + 2 * b).bbox()
            Piece.Wheel -> Circle(geometry.wheelCx, geometry.wheelCy, geometry.wheelPieceD + 2 * b).bbox()
            Piece.Panel -> shapes.outline.offset(b)
        }
    }

    fun toJson() = linkedMapOf<String, Any?>(
        "geometry" to geometry.toJson(), "options" to options.toJson(),
        "stacks" to Piece.entries.associate { p -> p.key to layers(p).map { it.toJson() } },
        "fill_background" to fillBackground, "background" to background, "art_opacity" to artOpacity,
    )
}

data class PrintOptions(
    val paper: Paper = Paper.Letter,
    val copies: Int = 1,
    val guides: Boolean = true,
    val cropMarks: Boolean = false,
    val ruler: Boolean = true,
    val mirror: Boolean = false,
    val guideColor: String = "#ff00ff",
    /** What the sheet's 50 mm bar measured on this printer. It belongs to the printer, so projects don't keep it. */
    val barMm: Double = BAR_MM,
) {
    /** How much bigger to draw the sheet so it comes out of this printer at its real size. */
    val correction get() = if (barMm in BAR_MM * 0.9..BAR_MM * 1.1) BAR_MM / barMm else 1.0

    fun toJson() = linkedMapOf<String, Any?>(
        "paper" to paper.name, "copies" to copies, "guides" to guides, "crop_marks" to cropMarks, "ruler" to ruler,
        "mirror" to mirror, "guide_color" to guideColor,
    )

    companion object {
        fun fromJson(m: Map<String, Any?>, d: PrintOptions = PrintOptions()) = PrintOptions(
            Paper.entries.firstOrNull { it.name == m["paper"] } ?: d.paper, m.int("copies", d.copies).coerceIn(1, 12), m.bool("guides", d.guides),
            m.bool("crop_marks", d.cropMarks), m.bool("ruler", d.ruler), m.bool("mirror", d.mirror), m.str("guide_color", d.guideColor),
        )
    }
}

/** Length of the calibration bar, mm. */
const val BAR_MM = 50.0

/** Below this, a print looks blurry. */
const val BLURRY_DPI = 150

/** Paper sizes in mm. */
enum class Paper(val w: Double, val h: Double) { Letter(215.9, 279.4), A4(210.0, 297.0) }

/** "#rrggbb" or "#rgb" as an Android colour; anything unreadable is magenta, so it shows. */
fun parseColor(s: String): Int {
    val h = s.trim().trimStart('#')
    val full = if (h.length == 3) h.map { "$it$it" }.joinToString("") else h
    return full.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or Color.BLACK } ?: Color.MAGENTA
}

// ---------------------------------------------------------------- placing layers

fun printDpi(mmPerPx: Double) = if (mmPerPx > 0) MM_PER_INCH / mmPerPx else 0.0

/** An angle in (-180, 180]. */
fun normalizeAngle(deg: Double): Double {
    val a = (((deg + 180) % 360) + 360) % 360 - 180
    return if (a == -180.0) 180.0 else a
}

/** Centre the (rotated) picture on [box], covering it or fitting inside it. */
fun fitPlacement(w: Int, h: Int, pl: Placement, box: RRect, cover: Boolean): Placement {
    val t = Math.toRadians(pl.rotation)
    val c = abs(cos(t))
    val s = abs(sin(t))
    val scale = if (cover) max((box.w * c + box.h * s) / w, (box.w * s + box.h * c) / h)
    else min(box.w / (w * c + h * s), box.h / (w * s + h * c))
    return pl.copy(scale = scale, cx = box.cx, cy = box.cy)
}

/** An extra picture comes onto a piece at a sticker-like size. */
fun stickerPlacement(w: Int, h: Int, box: RRect, share: Double = 0.45) = Placement(box.cx, box.cy, box.w * share / max(w, h))
