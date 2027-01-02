package com.shellcraft.studio.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shellcraft.studio.Editor
import com.shellcraft.studio.Prefs
import com.shellcraft.studio.ScreenPicture
import com.shellcraft.studio.Snapshot
import com.shellcraft.studio.core.*
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val MARGIN_MM = 6.0
/** How close (on screen) a dragged picture has to be to snap. */
private val SNAP = 5.dp

/** Where the iPod is on the screen: x = mm * s + tx. */
class View(val s: Double, val tx: Double, val ty: Double) {
    fun toMm(p: Offset) = Pt((p.x - tx) / s, (p.y - ty) / s)
}

/** The preview's own zoom and pan, on top of fitting everything in. */
@Stable
class ViewState {
    var zoom by mutableFloatStateOf(1f); private set
    var pan by mutableStateOf(Offset.Zero); private set
    /** Fingers move and zoom the view, not the selected picture. */
    var moving by mutableStateOf(false)
    var size = Size.Zero

    /** The lines the picture being dragged has snapped to. */
    var snapped by mutableStateOf<Snapped?>(null)

    fun fit() { zoom = 1f; pan = Offset.Zero }
    fun panBy(d: Offset) { pan += d }

    fun zoomBy(factor: Float, at: Offset = Offset(size.width / 2, size.height / 2)) {
        val z = (zoom * factor).coerceIn(0.5f, 12f)
        pan = at - (at - pan) * (z / zoom)
        zoom = z
    }

    fun view(doc: Document): View {
        val g = doc.geometry
        val art = doc.shapes.artBounds(doc.options.bleed)
        val left = min(0.0, art.x) - MARGIN_MM
        val top = min(0.0, art.y) - MARGIN_MM
        val w = max(g.faceW, art.x + art.w) + MARGIN_MM - left
        val h = max(g.faceH, art.y + art.h) + MARGIN_MM - top
        val k = min(size.width / w, size.height / h)
        return View(k * zoom, ((size.width - w * k) / 2 - left * k) * zoom + pan.x, ((size.height - h * k) / 2 - top * k) * zoom + pan.y)
    }
}

/** Which piece is at [m], and the matching point on the iPod (printed pieces map back home). */
internal fun pieceAt(s: Shapes, m: Pt): Pair<Piece, Pt> {
    fun Ring.has(p: Pt) = outer.contains(p.x, p.y) && !inner.contains(p.x, p.y)
    val (button, buttonHome) = s.button to s.buttonHome
    if (button != null && buttonHome != null) {
        if (button.contains(m.x, m.y)) return Piece.Button to Pt(m.x + buttonHome.cx - button.cx, m.y + buttonHome.cy - button.cy)
        if (buttonHome.contains(m.x, m.y)) return Piece.Button to m
    }
    val (ring, ringHome) = s.wheelPiece to s.wheelPieceHome
    if (ring != null && ringHome != null) {
        if (ring.has(m)) return Piece.Wheel to Pt(m.x + ringHome.cx - ring.cx, m.y + ringHome.cy - ring.cy)
        if (ringHome.has(m)) return Piece.Wheel to m
    }
    return Piece.Panel to m
}

/** The top visible layer with something solid at [home], or null. */
internal fun layerAt(layers: List<Layer>, home: Pt, pictures: Map<String, ScreenPicture>): Int? =
    layers.indices.reversed().firstOrNull { i ->
        val l = layers[i]
        val pic = pictures[l.image] ?: return@firstOrNull false
        val q = l.placement.transform().invert()?.apply(home.x, home.y) ?: return@firstOrNull false
        l.visible && pic.solidAt(q.x + pic.width / 2.0, q.y + pic.height / 2.0)
    }

/**
 * The iPod with the design on it. Tap a picture to select it; one finger moves the selected picture (it snaps to lines), two move,
 * zoom and turn it together. With nothing selected that can be seen, or the view's Move button on, they move and zoom the view.
 */
@Composable
fun Preview(ed: Editor, view: ViewState, modifier: Modifier = Modifier) {
    val now = ed.now
    val prefs = ed.prefs
    val pictures = ed.pictures
    androidx.compose.foundation.Canvas(
        modifier.fillMaxSize().clipToBounds().semantics { contentDescription = "Preview of the insert" }.pointerInput(ed, view) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val looking = view.moving
                if (!looking) {
                    val m = view.view(ed.doc).toMm(down.position)
                    val (piece, home) = pieceAt(ed.doc.shapes, m)
                    if (piece != ed.now.active) ed.activate(piece)
                    layerAt(ed.doc.layers(piece), home, pictures)?.let { if (it != ed.now.index) ed.select(it) }
                }

                val start = ed.now.layer?.takeIf { it.visible && !looking }?.placement
                val lines = snapLines(ed.doc, ed.now.active)
                var moved = false
                var pair: Pair<PointerId, PointerId>? = null
                var a0 = Offset.Zero
                var b0 = Offset.Zero
                var last = down.position
                var from = down.position
                var base = start
                while (true) {
                    val e = awaitPointerEvent()
                    val on = e.changes.filter { it.pressed }
                    if (on.isEmpty()) break
                    val two = pair
                    if (on.size >= 2) view.snapped = null
                    if (two == null && on.size >= 2) { // a second finger: from here on it's a pinch
                        pair = on[0].id to on[1].id
                        a0 = on[0].position
                        b0 = on[1].position
                        base = if (start == null) null else ed.now.layer?.placement
                        last = (a0 + b0) / 2f
                    } else if (two != null) {
                        val a = on.firstOrNull { it.id == two.first }?.position
                        val b = on.firstOrNull { it.id == two.second }?.position
                        if (a == null || b == null) { // a finger lifted: ignore the rest until all are up
                            e.changes.forEach { it.consume() }
                            continue
                        }
                        val was = (b0 - a0)
                        val f = (b - a).getDistance() / max(1f, was.getDistance())
                        val mid = (a + b) / 2f
                        val pl = base
                        if (pl != null) {
                            val turn = Math.toDegrees((atan2(b.y - a.y, b.x - a.x) - atan2(was.y, was.x)).toDouble())
                            val v = view.view(ed.doc)
                            ed.place { pinch(pl, v.toMm((a0 + b0) / 2f), v.toMm(mid), f.toDouble(), turn) }
                            moved = true
                        } else {
                            view.zoomBy(f, last)
                            view.panBy(mid - last)
                            a0 = a
                            b0 = b
                            last = mid
                        }
                    } else {
                        val p = on[0].position
                        if (!moved && (p - from).getDistance() < viewConfiguration.touchSlop) continue // still a tap
                        if (!moved) { moved = true; from = p; last = p; continue }
                        val pl = start
                        if (pl != null) {
                            val s = view.view(ed.doc).s
                            val to = Pt(pl.cx + (p.x - from.x) / s, pl.cy + (p.y - from.y) / s)
                            val pic = ed.now.layer?.let { pictures[it.image] }
                            val snap = if (ed.prefs.snap && pic != null) snapTo(to, halfExtent(pic.width, pic.height, pl), lines, SNAP.toPx() / s) else null
                            view.snapped = snap
                            ed.place { pl.copy(cx = snap?.cx ?: to.x, cy = snap?.cy ?: to.y) }
                        } else {
                            view.panBy(p - last)
                            last = p
                        }
                    }
                    e.changes.forEach { it.consume() }
                }
                view.snapped = null
                if (moved && start != null) ed.commit()
            }
        },
    ) {
        view.size = size
        val v = view.view(now.doc)
        drawIntoCanvas { c ->
            val n = c.nativeCanvas
            n.save()
            n.translate(v.tx.toFloat(), v.ty.toFloat())
            n.scale(v.s.toFloat(), v.s.toFloat())
            drawDesign(n, now, prefs, v.s) { id -> pictures[id]?.picture }
            view.snapped?.let { snap ->
                val g = now.doc.geometry
                val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 159, 67); strokeWidth = (1.5.dp.toPx() / v.s).toFloat() }
                val m = MARGIN_MM.toFloat()
                snap.x?.toFloat()?.let { n.drawLine(it, -m, it, g.faceH.toFloat() + m, line) }
                snap.y?.toFloat()?.let { n.drawLine(-m, it, g.faceW.toFloat() + m, it, line) }
            }
            n.restore()
        }
    }
}

/** A placement after two fingers move their middle from [m0] to [m1], spread by [f] and turn by [deg]. */
internal fun pinch(pl: Placement, m0: Pt, m1: Pt, f: Double, deg: Double): Placement {
    val t = Math.toRadians(deg)
    val vx = (pl.cx - m0.x) * f
    val vy = (pl.cy - m0.y) * f
    return pl.copy(
        cx = m1.x + vx * cos(t) - vy * sin(t), cy = m1.y + vx * sin(t) + vy * cos(t),
        scale = (pl.scale * f).coerceIn(1e-5, 100.0), rotation = normalizeAngle(pl.rotation + deg),
    )
}

/** Draw the design and the iPod around it, in face millimetres; [scale] is screen pixels per mm. */
internal fun drawDesign(c: Canvas, now: Snapshot, prefs: Prefs, scale: Double, picture: (String) -> Picture?) {
    val doc = now.doc
    val g = doc.geometry
    val s = doc.shapes
    val px = 1 / scale
    val mock = Mock(c, g, px)
    val surface = CanvasSurface(c, scale, smoothEdges = !c.isHardwareAccelerated) { id, _ -> picture(id) }
    val face = outlineOf(RRect(0.0, 0.0, g.faceW, g.faceH, g.faceR)).toPath()
    fun stroke(color: Int, w: Double) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; this.color = color; strokeWidth = (w * px).toFloat(); strokeJoin = Paint.Join.ROUND
    }
    fun dashes(on: Double, off: Double) = DashPathEffect(floatArrayOf((on * px).toFloat(), (off * px).toFloat()), 0f)
    val clear = prefs.look == "clear"
    // Line widths were chosen for a desktop's pixels; a phone's are much finer.
    val u = max(1.0, scale / 6)

    if (prefs.showFace) if (clear) mock.internals() else c.drawPath(face, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(15, 255, 255, 255) })
    val bleed = if (prefs.showBleed) doc.options.bleed else 0.0
    surface.paintPrint(doc, bleed, art = true, guides = null)
    if (bleed > 0) c.drawPath(bleedBand(s, bleed).toPath(), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 20, 22, 24) })
    if (prefs.showParts) mock.parts(s, prefs.wheelColor) { p ->
        if (p == Piece.Wheel) s.wheelPieceHome?.let { surface.paintPiece(doc, p, outlineOf(it), it.outer.bbox()) }
        else s.buttonHome?.let { surface.paintPiece(doc, p, outlineOf(it), it.bbox()) }
    }
    if (prefs.showFace) if (clear) mock.clearShell() else c.drawPath(face, stroke(Color.argb(171, 200, 205, 210), 1.2 * u).apply { pathEffect = dashes(6 * u, 4 * u) })
    if (prefs.showGuides) c.drawPath(cutLines(s).toPath(), stroke(parseColor(prefs.print.guideColor), 1.4 * u))

    // A glow around the wheel or button piece whose layers are being edited (on the iPod and its printed copy).
    val pieces = when (now.active) {
        Piece.Wheel -> listOfNotNull(s.wheelPieceHome, s.wheelPiece).map { outlineOf(it) }
        Piece.Button -> listOfNotNull(s.buttonHome, s.button).map { outlineOf(it) }
        Piece.Panel -> emptyList()
    }
    for (p in pieces) {
        c.drawPath(p.toPath(), stroke(Color.argb(89, 76, 194, 255), 6 * u))
        c.drawPath(p.toPath(), stroke(Color.rgb(76, 194, 255), 1.6 * u))
    }

    val layer = now.layer?.takeIf { it.visible } ?: return
    val pic = picture(layer.image) ?: return
    val m = layer.placement.transform()
    val w = pic.width / 2.0
    val h = pic.height / 2.0
    val box = Outline(listOf(-w to -h, w to -h, w to h, -w to h).mapIndexed { i, (x, y) ->
        m.apply(x, y).let { if (i == 0) Seg.Move(it.x, it.y) else Seg.Line(it.x, it.y) }
    } + Seg.Close).toPath()
    c.drawPath(box, stroke(Color.argb(160, 0, 0, 0), 1.2 * u))
    c.drawPath(box, stroke(Color.rgb(76, 194, 255), 1.4 * u).apply { pathEffect = dashes(5 * u, 4 * u) })
}
