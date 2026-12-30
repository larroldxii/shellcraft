package com.shellcraft.studio.core

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream
import kotlin.math.min

/**
 * TIFF pictures, which Android can't open itself: the first page, as 1/8/16-bit grey, palette, RGB(A) or
 * CMYK, stored plain or with LZW, Deflate or PackBits compression.
 */
fun decodeTiff(data: ByteArray): Bitmap = try {
    Tiff(data).decode()
} catch (e: IndexOutOfBoundsException) {
    throw IOException("That TIFF picture is damaged")
} catch (e: java.nio.BufferUnderflowException) {
    throw IOException("That TIFF picture is damaged")
}

private class Tiff(private val data: ByteArray) {
    private val buf = ByteBuffer.wrap(data).order(if (data[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
    private val tags = HashMap<Int, IntArray>()

    private fun unsupported(): Nothing = throw IOException("That kind of TIFF can't be opened: use a PNG or JPEG version")

    init {
        val at = buf.getInt(4)
        repeat(buf.getShort(at).toInt() and 0xffff) { i ->
            val e = at + 2 + i * 12
            val type = buf.getShort(e + 2).toInt()
            val n = buf.getInt(e + 4)
            val size = when (type) { 1, 7 -> 1; 3 -> 2; 4 -> 4; else -> 0 }
            if (size > 0 && n in 1..data.size) {
                val p = if (size * n <= 4) e + 8 else buf.getInt(e + 8)
                tags[buf.getShort(e).toInt() and 0xffff] = IntArray(n) { j ->
                    when (size) { 1 -> data[p + j].toInt() and 0xff; 2 -> buf.getShort(p + 2 * j).toInt() and 0xffff; else -> buf.getInt(p + 4 * j) }
                }
            }
        }
    }

    private fun tag(id: Int, default: Int) = tags[id]?.firstOrNull() ?: default

    fun decode(): Bitmap {
        val w = tag(256, 0)
        val h = tag(257, 0)
        val bits = tag(258, 1)
        val spp = tag(277, 1)
        val photo = tag(262, 1)
        if (w <= 0 || h <= 0 || w.toLong() * h > 100_000_000L) unsupported()
        if (bits !in setOf(1, 8, 16) || (bits == 1 && spp != 1) || spp !in 1..8 || (tag(284, 1) != 1 && spp > 1)) unsupported()
        val colours = when (photo) { 0, 1, 3 -> 1; 2 -> 3; 5 -> 4; else -> unsupported() }
        if (spp < colours || (photo == 3 && tags[320] == null)) unsupported()
        val alphaKind = if (spp > colours) tag(338, 0) else 0 // 1 = already multiplied in, 2 = separate

        val tiled = tags.containsKey(322)
        val bw = if (tiled) tag(322, w) else w
        val bh = if (tiled) tag(323, h) else tag(278, h).let { if (it <= 0 || it > h) h else it }
        if (bw !in 1..100_000 || bh !in 1..100_000) unsupported()
        val offsets = tags[if (tiled) 324 else 273] ?: unsupported()
        val counts = tags[if (tiled) 325 else 279]
        val rowBytes = (bw * spp * bits + 7) / 8
        val across = (w + bw - 1) / bw
        val out = IntArray(w * h)

        for ((i, off) in offsets.withIndex()) {
            val x0 = i % across * bw
            val y0 = i / across * bh
            if (y0 >= h) break
            val rows = min(bh, h - y0)
            val len = min(counts?.getOrNull(i) ?: (data.size - off), data.size - off)
            val block = unpack(off, len, rowBytes * (if (tiled) bh else rows))
            if (tag(317, 1) == 2) undoPredictor(block, rowBytes, spp, bits)
            for (y in 0 until rows) for (x in 0 until min(bw, w - x0)) {
                out[(y0 + y) * w + x0 + x] = pixel(block, y * rowBytes, x, spp, bits, photo, alphaKind)
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(alphaKind != 0)
        bmp.setPixels(out, 0, w, 0, 0, w, h)
        return turn(bmp, tag(274, 1))
    }

    private fun turn(b: Bitmap, o: Int): Bitmap {
        if (o !in 2..8) return b
        val swap = o >= 5
        val src = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val (w, h) = b.width to b.height
        val (nw, nh) = if (swap) h to w else w to h
        val dst = IntArray(src.size)
        for (y in 0 until nh) for (x in 0 until nw) {
            val (sx, sy) = when (o) {
                2 -> w - 1 - x to y; 3 -> w - 1 - x to h - 1 - y; 4 -> x to h - 1 - y
                5 -> y to x; 6 -> y to h - 1 - x; 7 -> w - 1 - y to h - 1 - x; else -> w - 1 - y to x
            }
            dst[y * nw + x] = src[sy * w + sx]
        }
        return Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888).apply { setHasAlpha(b.hasAlpha()); setPixels(dst, 0, nw, 0, 0, nw, nh) }
    }

    private fun pixel(d: ByteArray, row: Int, x: Int, spp: Int, bits: Int, photo: Int, alphaKind: Int): Int {
        // The high byte of each sample is plenty.
        val hi = if (bits == 16 && buf.order() == ByteOrder.LITTLE_ENDIAN) 1 else 0
        fun s(c: Int): Int = if (bits == 1) (d[row + x / 8].toInt() shr (7 - x % 8) and 1) * 255
        else d[row + (x * spp + c) * (bits / 8) + hi].toInt() and 0xff
        var r: Int; var g: Int; var b: Int
        var colours = 1
        when (photo) {
            0 -> { r = 255 - s(0); g = r; b = r }
            1 -> { r = s(0); g = r; b = r }
            2 -> { r = s(0); g = s(1); b = s(2); colours = 3 }
            3 -> {
                val map = tags[320]!!
                val n = map.size / 3
                val i = if (bits == 1) s(0) / 255 else s(0)
                r = map[i] shr 8; g = map[n + i] shr 8; b = map[2 * n + i] shr 8
            }
            else -> {
                val k = 255 - s(3)
                r = (255 - s(0)) * k / 255; g = (255 - s(1)) * k / 255; b = (255 - s(2)) * k / 255; colours = 4
            }
        }
        val a = if (alphaKind == 0) 255 else s(colours)
        if (alphaKind == 1 && a in 1..254) { r = min(255, r * 255 / a); g = min(255, g * 255 / a); b = min(255, b * 255 / a) }
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun undoPredictor(d: ByteArray, rowBytes: Int, spp: Int, bits: Int) {
        val order = buf.order()
        for (row in 0 until d.size / rowBytes) {
            val at = row * rowBytes
            when (bits) {
                8 -> for (i in spp until rowBytes) d[at + i] = (d[at + i] + d[at + i - spp]).toByte()
                16 -> {
                    val b = ByteBuffer.wrap(d).order(order)
                    for (i in spp until rowBytes / 2) b.putShort(at + 2 * i, (b.getShort(at + 2 * i) + b.getShort(at + 2 * (i - spp))).toShort())
                }
                else -> unsupported()
            }
        }
    }

    private fun unpack(off: Int, len: Int, size: Int): ByteArray {
        if (off < 0 || len < 0) throw IndexOutOfBoundsException()
        val out = when (tag(259, 1)) {
            1 -> data.copyOfRange(off, off + len)
            5 -> lzw(off, len, size)
            8, 32946 -> ByteArrayOutputStream(size).also { o ->
                InflaterInputStream(data.inputStream(off, len)).use { src ->
                    val chunk = ByteArray(8192)
                    while (o.size() < size) { val n = src.read(chunk); if (n < 0) break; o.write(chunk, 0, n) }
                }
            }.toByteArray()
            32773 -> packBits(off, len, size)
            else -> unsupported()
        }
        return if (out.size == size) out else out.copyOf(size)
    }

    private fun packBits(off: Int, len: Int, size: Int): ByteArray {
        val out = ByteArrayOutputStream(size)
        var p = off
        while (p < off + len && out.size() < size) {
            val n = data[p++].toInt()
            if (n >= 0) { out.write(data, p, n + 1); p += n + 1 }
            else if (n != -128) { val v = data[p++].toInt(); repeat(1 - n) { out.write(v) } }
        }
        return out.toByteArray()
    }

    private fun lzw(off: Int, len: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        var n = 0
        // Each code: where its string starts in `out`, and how long it is.
        val start = IntArray(4097)
        val length = IntArray(4097)
        var next = 258
        var width = 9
        var prev = -1
        var bits = 0
        var have = 0
        var p = off
        while (n < size) {
            while (have < width) {
                if (p >= off + len) return out
                bits = (bits shl 8) or (data[p++].toInt() and 0xff)
                have += 8
            }
            val code = bits shr (have - width) and ((1 shl width) - 1)
            have -= width
            bits = bits and ((1 shl have) - 1)
            if (code == 257) break
            if (code == 256) { next = 258; width = 9; prev = -1; continue }
            val at = n
            if (code < 256) out[n++] = code.toByte()
            else {
                if (code > next || prev < 0) throw IndexOutOfBoundsException()
                if (code == next) { start[next] = prevAt; length[next] = prevLen + 1 }
                // Byte by byte: the string may run into what's being written.
                for (i in 0 until length[code]) { if (n >= size) break; out[n++] = out[start[code] + i] }
            }
            if (prev >= 0 && next < 4096) { start[next] = prevAt; length[next] = prevLen + 1; next++ }
            prev = code
            prevAt = at
            prevLen = n - at
            width = when { next >= 2047 -> 12; next >= 1023 -> 11; next >= 511 -> 10; else -> 9 }
        }
        return out
    }

    private var prevAt = 0
    private var prevLen = 0
}
