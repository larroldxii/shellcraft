package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// Text layers. The text is drawn once, large, and stored as an ordinary picture, so the preview, the exports
// and the Windows app treat it like any other layer. The layer also keeps what was typed, to edit it again.

/** Font choices, by the names projects store. The Windows app has its own nearest match for each. */
enum class TextFont(val key: String, val label: String, val family: String) {
    Sans("sans", "Sans", "sans-serif"), Heavy("heavy", "Heavy", "sans-serif-black"), Condensed("condensed", "Condensed", "sans-serif-condensed"),
    Serif("serif", "Serif", "serif"), Mono("mono", "Typewriter", "monospace"), Casual("casual", "Casual", "casual"), Script("script", "Script", "cursive");
    companion object { fun of(k: String) = entries.firstOrNull { it.key == k } ?: Sans }
}

data class TextSpec(
    val text: String = "",
    val font: TextFont = TextFont.Sans,
    val bold: Boolean = true,
    val italic: Boolean = false,
    /** "left", "center" or "right". */
    val align: String = "center",
    val color: String = "#ffffff",
    /** Outline thickness as a percentage of the font size. */
    val outline: Double = 6.0,
    val outlineColor: String = "#000000",
    /** Font size the picture was drawn at, in its pixels: keeps the letters' size when the text changes. */
    val px: Double = 0.0,
) {
    val lines get() = text.replace("\r", "").split('\n').map { it.trimEnd() }
    val name get() = (lines.firstOrNull { it.isNotBlank() } ?: "Text").trim().take(40)

    fun toJson() = linkedMapOf<String, Any?>(
        "text" to text, "font" to font.key, "bold" to bold, "italic" to italic, "align" to align, "color" to color,
        "outline" to outline, "outline_color" to outlineColor, "px" to px,
    )

    companion object {
        fun fromJson(m: Map<String, Any?>) = TextSpec().let { d ->
            TextSpec(
                m.str("text"), TextFont.of(m.str("font")), m.bool("bold", d.bold), m.bool("italic", d.italic), m.str("align", d.align),
                m.str("color", d.color), m.num("outline", d.outline), m.str("outline_color", d.outlineColor), m.num("px", 0.0),
            )
        }
    }
}

private const val LINE = 1.15f

/** Draw [spec], cropped to its ink, about [longSide] pixels on its longer side. Null when there's nothing to see. */
fun drawText(spec: TextSpec, longSide: Int = 3000): Pair<Bitmap, TextSpec>? {
    val lines = spec.lines
    val outline = (spec.outline.coerceIn(0.0, 25.0) / 100).toFloat()
    val style = (if (spec.bold) Typeface.BOLD else 0) or (if (spec.italic) Typeface.ITALIC else 0)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(spec.font.family, style)
        strokeJoin = Paint.Join.ROUND
    }

    class Box(val at: List<Float>, val x: Float, val y: Float, val w: Float, val h: Float)
    fun measure(px: Float): Box? {
        paint.textSize = px
        val widths = lines.map { paint.measureText(it) }
        val widest = widths.max()
        val at = widths.map { if (spec.align == "left") 0f else if (spec.align == "right") widest - it else (widest - it) / 2 }
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        val r = Rect()
        for ((i, l) in lines.withIndex()) if (l.isNotBlank()) {
            paint.getTextBounds(l, 0, l.length, r)
            x0 = min(x0, at[i] + r.left); x1 = max(x1, at[i] + r.right)
            y0 = min(y0, i * LINE * px + r.top); y1 = max(y1, i * LINE * px + r.bottom)
        }
        if (x1 <= x0 || y1 <= y0) return null
        val pad = outline * px + 2
        return Box(at, x0 - pad, y0 - pad, x1 - x0 + 2 * pad, y1 - y0 + 2 * pad)
    }
    val trial = measure(100f) ?: return null
    val px = (100f * longSide / max(trial.w, trial.h)).coerceIn(4f, 1200f)
    val b = measure(px) ?: return null
    val bmp = Bitmap.createBitmap(max(1, ceil(b.w).toInt()), max(1, ceil(b.h).toInt()), Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    fun each() = lines.forEachIndexed { i, l -> c.drawText(l, b.at[i] - b.x, i * LINE * px - b.y, paint) }
    if (outline > 0) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * outline * px
        paint.color = parseColor(spec.outlineColor)
        each()
    }
    paint.style = Paint.Style.FILL
    paint.color = parseColor(spec.color)
    each()
    return bmp to spec.copy(px = px.toDouble())
}
