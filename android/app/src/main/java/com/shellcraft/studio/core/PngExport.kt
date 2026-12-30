package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Writes a PNG row by row, with its resolution recorded so other apps print it at the right size. */
private class PngWriter(private val out: OutputStream, private val w: Int, h: Int, dpi: Double) {
    private val body = ByteArrayOutputStream()
    private val deflater = Deflater(6)
    private val packed = DeflaterOutputStream(body, deflater, 1 shl 16)
    private var prev = ByteArray(w * 4)
    private var cur = ByteArray(w * 4)
    private val line = ByteArray(w * 4 + 1)

    init {
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(6).put(0).put(0).put(0).array())
        val perMetre = (dpi / 0.0254).roundToLong().toInt()
        chunk("pHYs", ByteBuffer.allocate(9).putInt(perMetre).putInt(perMetre).put(1).array())
    }

    private fun chunk(type: String, data: ByteArray) {
        val t = type.toByteArray()
        val crc = CRC32().apply { update(t); update(data) }
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(t)
        out.write(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    /** One row of straight (not premultiplied) ARGB pixels. */
    fun row(px: IntArray, at: Int) {
        for (x in 0 until w) {
            val p = px[at + x]
            cur[x * 4] = (p shr 16).toByte()
            cur[x * 4 + 1] = (p shr 8).toByte()
            cur[x * 4 + 2] = p.toByte()
            cur[x * 4 + 3] = (p ushr 24).toByte()
        }
        // Each byte as its difference from the one above ("Up"), which packs well for photos and flat areas.
        line[0] = 2
        for (i in cur.indices) line[i + 1] = (cur[i] - prev[i]).toByte()
        packed.write(line)
        prev = cur.also { cur = prev }
        if (body.size() > 1 shl 18) flush()
    }

    private fun flush() {
        if (body.size() > 0) chunk("IDAT", body.toByteArray())
        body.reset()
    }

    fun finish() {
        packed.finish()
        deflater.end()
        flush()
        chunk("IEND", ByteArray(0))
    }
}

/**
 * Artwork plus bleed at [dpi], transparent outside the insert and inside the holes. Drawn in strips, so a
 * 1200 DPI sheet doesn't need its 80 MB in memory at once. Returns the size in pixels.
 */
fun exportPng(doc: Document, store: ImageStore, dpi: Double, guides: Int?, mirror: Boolean, out: OutputStream): Pair<Int, Int> {
    val bleed = doc.options.bleed
    val bx = doc.shapes.artBounds(bleed)
    val k = dpi / MM_PER_INCH
    val w = max(1, (bx.w * k).roundToInt())
    val h = max(1, (bx.h * k).roundToInt())
    var base = Affine.scale(w / bx.w, h / bx.h).then(Affine.translate(-bx.x, -bx.y))
    if (mirror) base = base.then(Affine.mirrorAround(bx.cx))

    val cache = PictureCache(store)
    val png = PngWriter(out, w, h, dpi)
    val strip = min(h, max(64, 4_000_000 / w))
    val bmp = Bitmap.createBitmap(w, strip, Bitmap.Config.ARGB_8888)
    val px = IntArray(w * strip)
    var y = 0
    while (y < h) {
        bmp.eraseColor(0)
        val c = Canvas(bmp)
        c.concat(Affine.translate(0.0, -y.toDouble()).then(base).toMatrix())
        CanvasSurface(c, k, smoothEdges = true, cache::get).paintPrint(doc, bleed, art = true, guides)
        val rows = min(strip, h - y)
        bmp.getPixels(px, 0, w, 0, 0, w, rows)
        for (r in 0 until rows) png.row(px, r * w)
        y += rows
    }
    bmp.recycle()
    png.finish()
    return w to h
}
