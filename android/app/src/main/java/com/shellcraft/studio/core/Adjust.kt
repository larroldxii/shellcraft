package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/** Picture adjustments, each -100..100 with 0 for "as it is". Saturation -100 is black and white. */
data class Adjust(val brightness: Double = 0.0, val contrast: Double = 0.0, val saturation: Double = 0.0) {
    val none get() = this == NONE

    /** The same numbers as the Windows app's (`Adjust` in its core/src/doc.rs), for values 0..255. */
    private fun matrix(): FloatArray {
        fun f(v: Double) = 1 + v.coerceIn(-100.0, 100.0) / 100
        val gain = f(brightness)
        val k = f(contrast)
        val sat = f(saturation)
        val luma = doubleArrayOf(0.2126, 0.7152, 0.0722)
        val m = FloatArray(20)
        for (r in 0..2) {
            for (c in 0..2) m[r * 5 + c] = (k * gain * (luma[c] * (1 - sat) + if (r == c) sat else 0.0)).toFloat()
            m[r * 5 + 4] = (127.5 * (1 - k)).toFloat()
        }
        m[18] = 1f
        return m
    }

    fun filter() = if (none) null else ColorMatrixColorFilter(ColorMatrix(matrix()))

    /** [b] adjusted; [b] itself if there's nothing to do, else it's recycled. */
    fun apply(b: Bitmap): Bitmap {
        val f = filter() ?: return b
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = f })
        b.recycle()
        return out
    }

    fun toJson() = linkedMapOf<String, Any?>("brightness" to brightness, "contrast" to contrast, "saturation" to saturation)

    companion object {
        val NONE = Adjust()
        fun fromJson(m: Map<String, Any?>) = Adjust(m.num("brightness", 0.0), m.num("contrast", 0.0), m.num("saturation", 0.0))
    }
}
