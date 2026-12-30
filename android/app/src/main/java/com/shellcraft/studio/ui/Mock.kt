package com.shellcraft.studio.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import com.shellcraft.studio.core.*
import kotlin.math.max

// The mock iPod drawn in the preview: the screen's menu, the click wheel and centre button, and for the
// clear look the metal frame, logic board and shell. All in face millimetres.

/** Wheel, centre button, rim, labels. */
private val WHEELS = mapOf(
    "white" to listOf("#e9e9eb", "#f6f6f7", "#b9b9be", "#8d8d93"),
    "black" to listOf("#151517", "#1d1d20", "#3a3a3f", "#f2f2f2"),
)

private fun white(a: Double) = Color.argb((a * 255).toInt(), 255, 255, 255)
private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }
private fun fill(c: String) = fill(parseColor(c))
private fun stroke(c: Int, w: Double) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.STROKE; strokeWidth = w.toFloat() }
private fun gradient(x0: Double, y0: Double, x1: Double, y1: Double, colors: IntArray, at: FloatArray? = null) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    shader = LinearGradient(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), colors, at, Shader.TileMode.CLAMP)
}

private fun Canvas.drawRect(x: Double, y: Double, w: Double, h: Double, p: Paint) = drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), p)

/** [px] is one screen pixel in mm. */
class Mock(private val c: Canvas, private val g: Geometry, private val px: Double) {
    private val face = RRect(0.0, 0.0, g.faceW, g.faceH, g.faceR)
    private val opening = RRect(g.lowerSide, g.lowerTop, g.faceW - 2 * g.lowerSide, max(0.0, g.lowerBottom - g.lowerTop), g.lowerR, 0.0)

    /** Text in the box, [size] mm high. Drawn at screen scale, where fonts are at their best. */
    private fun text(r: RRect, s: String, size: Double, color: Int, align: Paint.Align) {
        val p = fill(color).apply { textSize = (size / px).toFloat(); textAlign = align; typeface = Typeface.DEFAULT_BOLD }
        val x = when (align) { Paint.Align.LEFT -> r.x; Paint.Align.RIGHT -> r.x + r.w; else -> r.cx }
        c.save()
        c.scale(px.toFloat(), px.toFloat())
        c.drawText(s, (x / px).toFloat(), (r.cy / px).toFloat() - (p.ascent() + p.descent()) / 2, p)
        c.restore()
    }

    private fun menu() {
        val x = g.lcdX; val y = g.lcdY; val w = g.lcdW; val h = g.lcdH
        c.drawRect(x, y, w, h, fill(Color.WHITE))
        val head = h * 0.115
        c.drawRect(x, y, w, head, gradient(x, y, x, y + head, intArrayOf(parseColor("#f4f5f7"), parseColor("#c9ccd2"))))
        text(RRect(x, y, w, head), "iPod", head * 0.55, parseColor("#111111"), Paint.Align.CENTER)
        val bw = w * 0.07; val bh = head * 0.45
        c.drawRect(x + w - bw - w * 0.03, y + (head - bh) / 2, bw, bh, fill("#7ccf5a"))
        c.drawRect(x + w - bw - w * 0.03, y + (head - bh) / 2, bw, bh, stroke(parseColor("#555555"), bh * 0.12))
        val items = listOf("Music", "Videos", "Photos", "Podcasts", "Extras", "Settings", "Shuffle Songs")
        val rowH = (h - head) / items.size
        items.forEachIndexed { i, label ->
            val top = y + head + i * rowH
            if (i == 0) c.drawRect(x, top, w, rowH, gradient(x, top, x, top + rowH, intArrayOf(parseColor("#5ba4f0"), parseColor("#1f6fd1"))))
            val color = if (i == 0) Color.WHITE else parseColor("#111111")
            val inner = RRect(x + w * 0.035, top, w * 0.93, rowH)
            text(inner, label, rowH * 0.52, color, Paint.Align.LEFT)
            if (i < items.size - 1) text(inner, "›", rowH * 0.62, color, Paint.Align.RIGHT)
        }
    }

    /** Stylised metal mid-frame with the logic board, chips and click-wheel flex in its opening. */
    fun internals() {
        c.save()
        c.clipPath(outlineOf(face).toPath())
        c.drawPath(outlineOf(face).toPath(), fill("#2b2e33"))
        val metal = intArrayOf(parseColor("#61676f"), parseColor("#858b93"), parseColor("#61676f"))
        c.drawPath((outlineOf(face.offset(-1.2)) + outlineOf(opening)).toPath(), gradient(0.0, 0.0, g.faceW, 0.0, metal))
        val hole = outlineOf(opening).toPath()
        c.drawPath(hole, stroke(parseColor("#3c4046"), px))
        c.clipPath(hole) // board details only show through the opening
        val chip = fill("#363a40")
        for ((x, y, w, h) in listOf(
            listOf(5, 50, 12, 7), listOf(44, 52, 11, 8), listOf(4, 92, 15, 6), listOf(40, 94, 14, 5), listOf(23, 97, 14, 4), listOf(6, 70, 5, 14), listOf(51, 72, 5, 12),
        )) c.drawPath(outlineOf(RRect(x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble(), 0.6)).toPath(), chip)
        c.drawPath(outlineOf(RRect(2.2, 55.0, 5.5, 26.0, 0.8)).toPath(), fill("#9a5a2c")) // orange click-wheel flex
        val trace = stroke(white(0.07), 0.25)
        var x = 4f
        while (x < g.faceW) { c.drawLine(x, 47f, x + 3, (g.faceH - 3).toFloat(), trace); x += 6 }
        c.restore()
    }

    /** Translucent shell drawn over everything: gloss, thick clear walls and a bright edge. */
    fun clearShell() {
        val path = outlineOf(face).toPath()
        val inner = outlineOf(face.offset(-1.2))
        c.drawPath(path, gradient(0.0, 0.0, g.faceW, g.faceH, intArrayOf(white(0.18), white(0.03), white(0.12)), floatArrayOf(0f, 0.45f, 1f)))
        c.drawPath((outlineOf(face) + inner).toPath(), fill(Color.argb(69, 220, 232, 245)))
        c.save()
        c.clipPath(path)
        c.drawPath(Path().apply {
            moveTo((g.faceW * 0.62).toFloat(), 0f); lineTo((g.faceW * 0.78).toFloat(), 0f)
            lineTo((g.faceW * 0.38).toFloat(), g.faceH.toFloat()); lineTo((g.faceW * 0.22).toFloat(), g.faceH.toFloat()); close()
        }, fill(white(0.055)))
        c.restore()
        c.drawPath(path, stroke(Color.argb(199, 225, 235, 245), 1.4 * px))
        c.drawPath(inner.toPath(), stroke(Color.argb(89, 225, 235, 245), px))
    }

    private fun triangle(x: Double, y: Double, w: Double, h: Double, right: Boolean, p: Paint) {
        val (tip, base) = if (right) x + w to x else x to x + w
        c.drawPath(Path().apply {
            moveTo(base.toFloat(), (y - h / 2).toFloat()); lineTo(tip.toFloat(), y.toFloat()); lineTo(base.toFloat(), (y + h / 2).toFloat()); close()
        }, p)
    }

    /**
     * What shows once assembled: the LCD, the click wheel and centre button. [paintAtHome] paints a printed
     * wheel ring or button circle where it sits on the iPod.
     */
    fun parts(s: Shapes, wheelColor: String, paintAtHome: (Piece) -> Unit) {
        val window = outlineOf(s.screen ?: g.screenRect).toPath()
        c.save()
        c.clipPath(window)
        c.drawPath(window, fill("#0b0b0c"))
        menu()
        c.restore()

        val (wheelC, buttonC, rimC, ink) = WHEELS[wheelColor] ?: WHEELS.getValue("white")
        val cx = g.wheelCx
        val cy = g.wheelCy
        s.wheel?.let { c.drawPath(outlineOf(it).toPath(), fill("#0b0b0c")) }
        c.drawPath(outlineOf(Circle(cx, cy, g.wheelOuterD)).toPath(), fill(wheelC))
        if (s.wheelPieceHome != null) paintAtHome(Piece.Wheel)
        val button = outlineOf(Circle(cx, cy, g.buttonD)).toPath()
        c.drawPath(button, fill(buttonC))
        if (s.buttonHome != null) paintAtHome(Piece.Button)
        c.drawPath(button, stroke(parseColor(rimC), px))
        if (s.wheelPieceHome != null) return // a printed wheel ring covers the wheel's own labels

        val ring = (g.wheelOuterD + g.buttonD) / 4
        val size = max(0.5, (g.wheelOuterD - g.buttonD) / 2 * 0.16)
        text(RRect(cx - 10, cy - ring - size, 20.0, 2 * size), "MENU", size, parseColor(ink), Paint.Align.CENTER)
        val p = fill(ink)
        val w = size * 0.7; val h = size * 0.95; val bar = size * 0.16
        val next = cx + ring - w // >>|
        triangle(next - w, cy, w, h, true, p)
        triangle(next, cy, w, h, true, p)
        c.drawRect(next + w, cy - h / 2, bar, h, p)
        val prev = cx - ring - w // |<<
        c.drawRect(prev - bar, cy - h / 2, bar, h, p)
        triangle(prev, cy, w, h, false, p)
        triangle(prev + w, cy, w, h, false, p)
        val y = cy + ring // play/pause
        triangle(cx - w - bar, y, w, h, true, p)
        c.drawRect(cx + bar * 0.5, y - h / 2, bar, h, p)
        c.drawRect(cx + bar * 2.2, y - h / 2, bar, h, p)
    }
}
