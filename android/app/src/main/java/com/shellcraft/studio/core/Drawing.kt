package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Painting shared by the preview and every export (PDF, PNG, SVG artwork).
//
// One unit is one millimetre in face coordinates, which keeps every output identical. Each printed piece
// has its own stack of layers, so artwork on one never spills onto another. Layers are positioned on the
// iPod's face (the wheel and button stacks at the wheel's centre); pieces printed elsewhere on the sheet
// are shifted there from that home spot.

const val GUIDE_WIDTH_MM = 0.1
const val LAYER_MAX_DPI = 600.0
const val PAGE_MARGIN = 6.35 // mm kept clear for printers' unprintable border
const val CELL_GAP = 4.0
const val MARK_GAP = 1.0 // crop marks start this far outside the bleed
const val MARK_LEN = 3.0
const val HEADER_H = 10.0
const val FOOTER_H = 20.0

// ---------------------------------------------------------------- paths

sealed interface Seg {
    data class Move(val x: Double, val y: Double) : Seg
    data class Line(val x: Double, val y: Double) : Seg
    data class Cubic(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val x: Double, val y: Double) : Seg
    data object Close : Seg
}

/** A path in mm; several closed subpaths are filled with the even-odd rule. */
class Outline(val segs: List<Seg>) {
    operator fun plus(o: Outline) = Outline(segs + o.segs)

    fun toPath(inverse: Boolean = false) = Path().apply {
        fillType = if (inverse) Path.FillType.INVERSE_EVEN_ODD else Path.FillType.EVEN_ODD
        for (s in segs) when (s) {
            is Seg.Move -> moveTo(s.x.toFloat(), s.y.toFloat())
            is Seg.Line -> lineTo(s.x.toFloat(), s.y.toFloat())
            is Seg.Cubic -> cubicTo(s.x1.toFloat(), s.y1.toFloat(), s.x2.toFloat(), s.y2.toFloat(), s.x.toFloat(), s.y.toFloat())
            Seg.Close -> close()
        }
    }

    companion object { val EMPTY = Outline(emptyList()) }
}

/** Bezier handle length for a quarter circle. */
private const val KAPPA = 0.5522847498307934

fun outlineOf(r: RRect): Outline {
    val x0 = r.x; val y0 = r.y; val x1 = r.x + r.w; val y1 = r.y + r.h
    val lim = max(0.0, min(r.w / 2, r.h / 2))
    val rt = r.topR.coerceIn(0.0, lim)
    val rb = r.r.coerceIn(0.0, lim)
    val kt = rt * KAPPA
    val kb = rb * KAPPA
    return Outline(buildList {
        add(Seg.Move(x0 + rt, y0)); add(Seg.Line(x1 - rt, y0))
        if (rt > 0) add(Seg.Cubic(x1 - rt + kt, y0, x1, y0 + rt - kt, x1, y0 + rt))
        add(Seg.Line(x1, y1 - rb))
        if (rb > 0) add(Seg.Cubic(x1, y1 - rb + kb, x1 - rb + kb, y1, x1 - rb, y1))
        add(Seg.Line(x0 + rb, y1))
        if (rb > 0) add(Seg.Cubic(x0 + rb - kb, y1, x0, y1 - rb + kb, x0, y1 - rb))
        add(Seg.Line(x0, y0 + rt))
        if (rt > 0) add(Seg.Cubic(x0, y0 + rt - kt, x0 + rt - kt, y0, x0 + rt, y0))
        add(Seg.Close)
    })
}

fun outlineOf(c: Circle): Outline {
    val r = c.d / 2
    if (r <= 0) return Outline.EMPTY
    val x = c.cx; val y = c.cy; val k = r * KAPPA
    return Outline(listOf(
        Seg.Move(x + r, y),
        Seg.Cubic(x + r, y + k, x + k, y + r, x, y + r),
        Seg.Cubic(x - k, y + r, x - r, y + k, x - r, y),
        Seg.Cubic(x - r, y - k, x - k, y - r, x, y - r),
        Seg.Cubic(x + k, y - r, x + r, y - k, x + r, y),
        Seg.Close,
    ))
}

fun outlineOf(r: Ring) = if (r.holeD > 0) outlineOf(r.outer) + outlineOf(r.inner) else outlineOf(r.outer)

/** The printed insert: outline grown by bleed, minus the holes shrunk by bleed. */
fun insertOutline(s: Shapes, bleed: Double): Outline {
    var p = outlineOf(s.outline.offset(bleed))
    s.screen?.let { p += outlineOf(it.offset(-bleed)) }
    s.wheel?.let { p += outlineOf(it.offset(-bleed)) }
    return p
}

/** Area that gets printed but cut away (between the cut lines and the bleed edge). */
fun bleedBand(s: Shapes, bleed: Double): Outline {
    var p = insertOutline(s, bleed) + insertOutline(s, 0.0)
    s.button?.let { p = p + outlineOf(it.offset(bleed)) + outlineOf(it) }
    s.wheelPiece?.let { p = p + outlineOf(it.offset(bleed)) + outlineOf(it) }
    return p
}

/** Every cut line as one stroked path (the compass centre mark included). */
fun cutLines(s: Shapes): Outline {
    var p = outlineOf(s.outline)
    s.screen?.let { p += outlineOf(it) }
    s.wheel?.let { w ->
        p += outlineOf(w)
        if (!s.buttonInHole) {
            // Centre mark for a compass / circle cutter. It sits inside the hole, so it is cut away.
            val arm = min(w.d / 8, 1.5)
            p += Outline(listOf(
                Seg.Move(w.cx - arm, w.cy), Seg.Line(w.cx + arm, w.cy), Seg.Move(w.cx, w.cy - arm), Seg.Line(w.cx, w.cy + arm),
            ))
        }
    }
    s.button?.let { p += outlineOf(it) }
    s.wheelPiece?.let { p += outlineOf(it) }
    return p
}

// ---------------------------------------------------------------- painting

/** What the shared painting code draws on: a Canvas or a PDF page. */
interface Surface {
    /**
     * Fill [region] (even-odd, within [bounds]) with [background] and [layers], shifted by (dx, dy) from
     * their home spot. Background and layers are put together at full strength, then faded as one to [opacity].
     */
    fun piece(region: Outline, bounds: RRect, background: Int?, layers: List<Layer>, dx: Double, dy: Double, opacity: Double)

    fun stroke(path: Outline, color: Int, width: Double)
}

fun Surface.paintPiece(doc: Document, piece: Piece, region: Outline, bounds: RRect, dx: Double = 0.0, dy: Double = 0.0) {
    val layers = doc.layers(piece).filter { it.visible && it.opacity > 0 }
    if (!doc.fillBackground && layers.isEmpty()) return
    if (doc.artOpacity <= 0.001 || bounds.w <= 0 || bounds.h <= 0) return
    piece(region, bounds, if (doc.fillBackground) parseColor(doc.background) else null, layers, dx, dy, doc.artOpacity)
}

/** One copy in face coordinates: the insert, its extra pieces, then the cut lines. */
fun Surface.paintPrint(doc: Document, bleed: Double, art: Boolean, guides: Int?) {
    val s = doc.shapes
    if (art) {
        paintPiece(doc, Piece.Panel, insertOutline(s, bleed), s.outline.offset(bleed))
        val (ring, ringHome) = s.wheelPiece to s.wheelPieceHome
        if (ring != null && ringHome != null) {
            val r = ring.offset(bleed)
            paintPiece(doc, Piece.Wheel, outlineOf(r), r.outer.bbox(), ring.cx - ringHome.cx, ring.cy - ringHome.cy)
        }
        val (button, buttonHome) = s.button to s.buttonHome
        if (button != null && buttonHome != null) {
            val c = button.offset(bleed)
            paintPiece(doc, Piece.Button, outlineOf(c), c.bbox(), button.cx - buttonHome.cx, button.cy - buttonHome.cy)
        }
    }
    if (guides != null) stroke(cutLines(s), guides, GUIDE_WIDTH_MM)
}

/** A picture to draw: its full size in pixels, and a bitmap of it (which may be smaller). */
class Picture(val width: Int, val height: Int, val bitmap: Bitmap)

/**
 * Draws on an Android canvas. [picture] supplies a picture for use at `scale` canvas pixels per picture pixel.
 *
 * [smoothEdges]: a software canvas (the exports) clips without anti-aliasing, so there the piece is trimmed
 * to its region by erasing everything outside it, which is smooth. The screen's canvas clips smoothly itself.
 */
class CanvasSurface(
    private val canvas: Canvas,
    private val pxPerMm: Double,
    private val smoothEdges: Boolean,
    private val picture: (id: String, scale: Double) -> Picture?,
) : Surface {
    private val erase = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

    override fun piece(region: Outline, bounds: RRect, background: Int?, layers: List<Layer>, dx: Double, dy: Double, opacity: Double) {
        val c = canvas
        val saved = c.save()
        val fade = Paint().apply { alpha = Math.round(opacity.coerceIn(0.0, 1.0) * 255).toInt() }
        if (smoothEdges || opacity < 0.999) c.saveLayer(bounds.toRectF(), fade)
        if (!smoothEdges) c.clipPath(region.toPath())
        val inner = c.save()
        if (background != null) c.drawRect(bounds.toRectF(), Paint().apply { color = background })
        c.translate(dx.toFloat(), dy.toFloat())
        for (l in layers) {
            val pic = picture(l.image, l.placement.scale * pxPerMm) ?: continue
            c.save()
            c.concat(l.placement.transform().toMatrix())
            val w = pic.width / 2f
            val h = pic.height / 2f
            c.drawBitmap(pic.bitmap, null, RectF(-w, -h, w, h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                alpha = Math.round(l.opacity.coerceIn(0.0, 1.0) * 255).toInt()
                colorFilter = l.adjust.filter()
            })
            c.restore()
        }
        c.restoreToCount(inner)
        if (smoothEdges) c.drawPath(region.toPath(inverse = true), erase)
        c.restoreToCount(saved)
    }

    override fun stroke(path: Outline, color: Int, width: Double) {
        canvas.drawPath(path.toPath(), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width.toFloat()
            strokeJoin = Paint.Join.ROUND
            this.color = color
        })
    }
}

fun RRect.toRectF() = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())

// ---------------------------------------------------------------- sheet layout

/** Face-to-page offsets (mm) for up to [copies] sets laid out in a centred grid. */
fun sheetCells(s: Shapes, bleed: Double, paper: Paper, copies: Int, marks: Boolean): List<Pt> {
    val bx = s.artBounds(bleed)
    val pad = if (marks) MARK_GAP + MARK_LEN else 0.5
    val cellW = bx.w + 2 * pad
    val cellH = bx.h + 2 * pad
    val availW = paper.w - 2 * PAGE_MARGIN
    val availH = paper.h - 2 * PAGE_MARGIN - HEADER_H - FOOTER_H
    val cols = max(1, floor((availW + CELL_GAP) / (cellW + CELL_GAP)).toInt())
    val rows = max(1, floor((availH + CELL_GAP) / (cellH + CELL_GAP)).toInt())
    val n = min(copies, cols * rows).coerceAtLeast(1)
    val usedCols = min(cols, n)
    val usedRows = ceil(n / usedCols.toDouble()).toInt()
    val gridW = usedCols * cellW + (usedCols - 1) * CELL_GAP
    val gridH = usedRows * cellH + (usedRows - 1) * CELL_GAP
    val x0 = (paper.w - gridW) / 2
    val y0 = PAGE_MARGIN + HEADER_H + max(0.0, (availH - gridH) / 2)
    return (0 until n).map { i ->
        Pt(x0 + (i % usedCols) * (cellW + CELL_GAP) + pad - bx.x, y0 + (i / usedCols) * (cellH + CELL_GAP) + pad - bx.y)
    }
}

fun sheetCapacity(s: Shapes, bleed: Double, paper: Paper, marks: Boolean) = sheetCells(s, bleed, paper, 999, marks).size

/**
 * Face-to-page offsets for sets of different sizes (their art bounds), or null for those that don't fit. They go in
 * rows, tallest first, each into the first row with room. Sets of one size land exactly where [sheetCells] puts them.
 */
fun sheetPack(boxes: List<RRect>, pageW: Double, pageH: Double, marks: Boolean): List<Pt?> {
    class Row(val y: Double, var w: Double, val h: Double)
    val eps = 1e-9
    val pad = if (marks) MARK_GAP + MARK_LEN else 0.5
    val availW = pageW - 2 * PAGE_MARGIN
    val availH = pageH - 2 * PAGE_MARGIN - HEADER_H - FOOTER_H
    val rows = ArrayList<Row>()
    val at = arrayOfNulls<Pt>(boxes.size)
    for (i in boxes.indices.sortedByDescending { boxes[it].h }) {
        val w = boxes[i].w + 2 * pad
        val h = boxes[i].h + 2 * pad
        val row = rows.firstOrNull { it.w + CELL_GAP + w <= availW + eps && h <= it.h + eps }
        if (row != null) {
            at[i] = Pt(row.w + CELL_GAP, row.y)
            row.w += CELL_GAP + w
            continue
        }
        val y = rows.lastOrNull()?.let { it.y + it.h + CELL_GAP } ?: 0.0
        if (rows.isEmpty() || (y + h <= availH + eps && w <= availW + eps)) {
            at[i] = Pt(0.0, y)
            rows += Row(y, w, h)
        }
    }
    val gridW = rows.maxOfOrNull { it.w } ?: 0.0
    val gridH = rows.lastOrNull()?.let { it.y + it.h } ?: 0.0
    val x0 = (pageW - gridW) / 2
    val y0 = PAGE_MARGIN + HEADER_H + max(0.0, (availH - gridH) / 2)
    return boxes.mapIndexed { i, b -> at[i]?.let { Pt(x0 + it.x + pad - b.x, y0 + it.y + pad - b.y) } }
}

/** A design on the sheet, and how many copies of it to print. */
class SheetDesign(val doc: Document, val copies: Int)

/** Where each copy goes: the design's index and its offset, for those that fit. */
fun sheetPlaces(designs: List<SheetDesign>, po: PrintOptions, art: Boolean): List<Pair<Int, Pt>> {
    fun bleed(d: Document) = if (art) d.options.bleed else 0.0
    designs.singleOrNull()?.let { d -> return sheetCells(d.doc.shapes, bleed(d.doc), po.paper, d.copies, po.cropMarks).map { 0 to it } }
    val which = designs.flatMapIndexed { i, d -> List(d.copies) { i } }
    val at = sheetPack(which.map { designs[it].doc.let { d -> d.shapes.artBounds(bleed(d)) } }, po.paper.w, po.paper.h, po.cropMarks)
    return which.zip(at).mapNotNull { (i, p) -> p?.let { i to it } }
}
