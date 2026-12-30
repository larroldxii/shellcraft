package com.shellcraft.studio.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// On-device object cut-outs ("lift the subject" stickers), run with ONNX Runtime.
//
// Two ways to pick what to keep:
//   - Tap to select: MobileSAM (Segment Anything). Tap the object; mark areas to leave out.
//   - Auto subject:  ISNet (DIS) salient-object model. Finds the main subject on its own.
//
// The models are the ones the Windows app uses. They're downloaded once (checked against their SHA-256).

private const val MODEL_URL = "https://github.com/danielgatis/rembg/releases/download/v0.0.0/"
/** Cut-outs are made at up to this many pixels on the long side (plenty for printing). */
private const val WORK_MAX_SIDE = 2500
private const val PREVIEW_MAX_SIDE = 900
/** The MobileSAM encoder expects the picture scaled into the top-left of a fixed canvas. */
private const val CANVAS_W = 1024
private const val CANVAS_H = 684

class ModelFile(val name: String, val bytes: Long, val sha256: String)

private val ENCODER = ModelFile("mobile_sam.encoder.onnx", 28_157_098, "413d0cde1c77c02405cd82a8e12c15f22fbf8e844c0fb3ef927cf04df9f586e5")
private val DECODER = ModelFile("sam_vit_h_4b8939.decoder.onnx", 16_500_630, "43b5e1bc840d97ff4a08db991a9cd6cc33831c0bf2c70c0a48f5eba891ec9a46")
private val ISNET = ModelFile("isnet-general-use.onnx", 178_648_008, "60920e99c45464f2ba57bee2ad08c919a52bbf852739e96947fbb4358c0d964a")

enum class CutoutMode(val label: String, val models: List<ModelFile>) {
    Tap("Tap to select", listOf(ENCODER, DECODER)), Auto("Auto-select subject", listOf(ISNET))
}

/** Where the AI models are kept: new ones go in the first folder, the others are only looked in. */
class Models(private val dirs: List<File>) {
    private fun find(m: ModelFile): File? = dirs.map { File(it, m.name) }.firstOrNull { it.length() == m.bytes }
    fun missing(mode: CutoutMode) = mode.models.filter { find(it) == null }
    fun file(m: ModelFile) = find(m) ?: throw IOException("The AI model ${m.name} isn't downloaded yet")

    /** Download what [mode] still needs. [progress] gets (done, total) bytes and returns false to stop. */
    fun download(mode: CutoutMode, progress: (Long, Long) -> Boolean) {
        val todo = missing(mode)
        val total = todo.sumOf { it.bytes }
        var before = 0L
        for (m in todo) {
            download(m) { progress(before + it, total) }
            before += m.bytes
        }
    }

    private fun download(m: ModelFile, progress: (Long) -> Boolean) {
        val dir = dirs[0].apply { mkdirs() }
        val part = File(dir, "${m.name}.part")
        val c = URL(MODEL_URL + m.name).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 30_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "Shellcraft")
            if (c.responseCode != 200) throw IOException("The download of ${m.name} failed (${c.responseCode})")
            val hash = MessageDigest.getInstance("SHA-256")
            var done = 0L
            part.outputStream().use { out ->
                c.inputStream.use { src ->
                    val buf = ByteArray(1 shl 17)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        hash.update(buf, 0, n)
                        done += n
                        if (done > m.bytes) break
                        if (!progress(done)) throw DownloadCancelled()
                    }
                }
            }
            if (done != m.bytes) throw IOException("The download of ${m.name} was incomplete ($done of ${m.bytes} bytes)")
            if (hash.digest().joinToString("") { "%02x".format(it) } != m.sha256) throw IOException("The download of ${m.name} is damaged (checksum mismatch)")
            if (!part.renameTo(File(dir, m.name))) throw IOException("Couldn't store ${m.name}")
        } finally {
            c.disconnect()
            part.delete()
        }
    }
}

class DownloadCancelled : IOException("Download cancelled")

// ---------------------------------------------------------------- masks

/** A soft mask (0..1) the size of a picture. */
class Mask(val w: Int, val h: Int, val data: FloatArray)

/** Bilinear sample of a w x h grid at (x, y) in its pixel coordinates (pixel centres at +0.5). */
private fun sample(g: FloatArray, w: Int, h: Int, px: Float, py: Float): Float {
    val x = (px - 0.5f).coerceIn(0f, (w - 1).toFloat())
    val y = (py - 0.5f).coerceIn(0f, (h - 1).toFloat())
    val x0 = x.toInt(); val y0 = y.toInt()
    val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
    val fx = x - x0; val fy = y - y0
    val a = g[y0 * w + x0] * (1 - fx) + g[y0 * w + x1] * fx
    val b = g[y1 * w + x0] * (1 - fx) + g[y1 * w + x1] * fx
    return a * (1 - fy) + b * fy
}

/** Resize a mask, averaging when it shrinks a lot. */
internal fun resizeMask(m: Mask, w: Int, h: Int): Mask {
    if (w == m.w && h == m.h) return m
    val kx = m.w.toFloat() / w
    val ky = m.h.toFloat() / h
    val shrink = max(kx, ky)
    // Box-average down first, so thin parts don't flicker in and out.
    val src = if (shrink > 2) boxBlur(m.data, m.w, m.h, (shrink / 2).toInt()) else m.data
    val out = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) out[y * w + x] = sample(src, m.w, m.h, (x + 0.5f) * kx, (y + 0.5f) * ky)
    return Mask(w, h, out)
}

/** Separable box blur with radius r, twice (close to a gaussian). */
internal fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
    if (r == 0) return a.copyOf()
    val cur = a.copyOf()
    val tmp = FloatArray(a.size)
    val div = (2 * r + 1).toFloat()
    // One line of n values, `step` apart from `at`, edges repeated.
    fun line(src: FloatArray, dst: FloatArray, at: Int, step: Int, n: Int) {
        var s = 0.0
        for (i in -r..r) s += src[at + i.coerceIn(0, n - 1) * step]
        for (i in 0 until n) {
            dst[at + i * step] = (s / div).toFloat()
            s += src[at + min(i + r + 1, n - 1) * step] - src[at + max(i - r, 0) * step]
        }
    }
    repeat(2) {
        for (y in 0 until h) line(cur, tmp, y * w, 1, w)
        for (x in 0 until w) line(tmp, cur, x, w, h)
    }
    return cur
}

/** Grow a soft mask outward by r pixels with round corners (worked at a reduced size, then smoothed). */
internal fun dilate(m: Mask, r: Float): Mask {
    if (r <= 0) return m
    val f = max(1f, r / 6)
    val w = max(1, (m.w / f).roundToInt())
    val h = max(1, (m.h / f).roundToInt())
    val small = resizeMask(m, w, h).data
    val rs = r / f
    val ri = ceil(rs).toInt()
    val offsets = (-ri..ri).flatMap { dy -> (-ri..ri).filter { dx -> dx * dx + dy * dy <= rs * rs }.map { dx -> dx to dy } }
    val dxs = IntArray(offsets.size) { offsets[it].first }
    val dys = IntArray(offsets.size) { offsets[it].second }
    val out = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        var best = 0f
        for (i in dxs.indices) {
            val xx = x + dxs[i]
            val yy = y + dys[i]
            if (xx in 0 until w && yy in 0 until h) best = max(best, small[yy * w + xx])
        }
        out[y * w + x] = best
    }
    val up = resizeMask(Mask(w, h, out), m.w, m.h).data
    return Mask(m.w, m.h, FloatArray(up.size) { ((up[it] - 0.5f) * 3 + 0.5f).coerceIn(0f, 1f) })
}

/** Tighten the soft model output into a clean alpha, optionally with feathered edges. */
internal fun finishMask(m: Mask, feather: Int): Mask {
    val a = FloatArray(m.data.size) { ((m.data[it] - 0.5f) * 6 + 0.5f).coerceIn(0f, 1f) }
    return Mask(m.w, m.h, if (feather > 0) boxBlur(a, m.w, m.h, feather) else a)
}

/** A cut-out picture and where its top-left corner is in the source's pixels (may be negative). */
class Sticker(val bitmap: Bitmap, val x: Int, val y: Int)

/** Cut [src] by [alpha] (same size), add an optional outline, and crop to what's left (null if nothing is). */
internal fun makeSticker(src: Bitmap, alpha: Mask, outlinePx: Float, outline: Int?): Sticker? {
    val w = alpha.w
    val h = alpha.h
    val pad = (if (outline != null) ceil(outlinePx).toInt() else 0) + 2
    val pw = w + 2 * pad
    val ph = h + 2 * pad
    val ring = if (outline != null && outlinePx > 0) {
        val full = FloatArray(pw * ph)
        for (y in 0 until h) alpha.data.copyInto(full, (y + pad) * pw + pad, y * w, (y + 1) * w)
        dilate(Mask(pw, ph, full), outlinePx).data
    } else null
    val or = Color.red(outline ?: 0).toFloat()
    val og = Color.green(outline ?: 0).toFloat()
    val ob = Color.blue(outline ?: 0).toFloat()

    val out = IntArray(pw * ph)
    val row = IntArray(w)
    var x0 = pw; var y0 = ph; var x1 = 0; var y1 = 0
    for (y in 0 until ph) {
        val inside = y - pad in 0 until h
        if (inside) src.getPixels(row, 0, w, 0, y - pad, w, 1)
        for (x in 0 until pw) {
            val sx = x - pad
            val p = if (inside && sx in 0 until w) row[sx] else 0
            // The picture's own transparency is kept.
            val a = if (p == 0) 0f else Color.alpha(p) / 255f * alpha.data[(y - pad) * w + sx]
            val under = (ring?.get(y * pw + x) ?: 0f) * (1 - a)
            val total = a + under
            if (total <= 0.01f) continue
            fun mix(c: Int, o: Float) = ((c * a + o * under) / total + 0.5f).toInt().coerceIn(0, 255)
            out[y * pw + x] = Color.argb((total * 255 + 0.5f).toInt().coerceIn(0, 255), mix(Color.red(p), or), mix(Color.green(p), og), mix(Color.blue(p), ob))
            x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x + 1); y1 = max(y1, y + 1)
        }
    }
    if (x1 == 0) return null
    val bmp = Bitmap.createBitmap(x1 - x0, y1 - y0, Bitmap.Config.ARGB_8888)
    bmp.setPixels(out, y0 * pw + x0, pw, 0, 0, bmp.width, bmp.height)
    return Sticker(bmp, x0 - pad, y0 - pad)
}

// ---------------------------------------------------------------- a cut-out in progress

/**
 * How the sticker looks: edge softness 0-10, an outline colour (or none) and its thickness 1-40 (both per
 * mille of the picture's long side).
 */
data class Look(val softness: Int = 1, val outline: Int? = Color.WHITE, val thickness: Int = 12)

/** A tap at (x, y) in preview pixels: keep what's there, or leave it out. */
data class Tap(val x: Float, val y: Float, val keep: Boolean)

/** One picture being cut out. Slow: use it off the main thread, from one coroutine at a time. */
class CutoutSession(image: StoredImage, private val models: Models) : AutoCloseable {
    private val work: Bitmap
    /** Work pixels per original picture pixel. */
    val workScale: Double
    val preview: Bitmap
    private val previewScale: Double
    private var mask: Mask? = null

    private val env by lazy { OrtEnvironment.getEnvironment() }
    private var encoder: OrtSession? = null
    private var decoder: OrtSession? = null
    private var embedding: OrtSession.Result? = null
    private var embeddingScale = 1.0

    init {
        val long = max(image.width, image.height)
        val k = min(1.0, WORK_MAX_SIDE.toDouble() / long)
        work = image.decode(max(1, (image.width * k).roundToInt()), max(1, (image.height * k).roundToInt()))
        workScale = work.width.toDouble() / image.width
        val pk = min(1.0, PREVIEW_MAX_SIDE.toDouble() / max(work.width, work.height))
        preview = scaled(max(1, (work.width * pk).roundToInt()), max(1, (work.height * pk).roundToInt()))
        previewScale = preview.width.toDouble() / work.width
    }

    private fun scaled(w: Int, h: Int) = shrink(work.copy(Bitmap.Config.ARGB_8888, false), w, h)

    /** The picture at w x h with any transparency flattened onto white (what the models expect), as pixels. */
    private fun onWhite(w: Int, h: Int): IntArray {
        val small = scaled(w, h)
        val flat = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(small, 0f, 0f, Paint()) }
        return IntArray(w * h).also { flat.getPixels(it, 0, w, 0, 0, w, h); small.recycle(); flat.recycle() }
    }

    private fun open(m: ModelFile): OrtSession = OrtSession.SessionOptions().use { o ->
        o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 8))
        env.createSession(models.file(m).path, o)
    }

    private fun tensor(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun floats(t: OnnxTensor): FloatArray = t.floatBuffer.let { b -> FloatArray(b.remaining()).also(b::get) }

    /** Load the tap model and prepare the picture (once per picture; the slow part of tapping). */
    fun prepareTaps() {
        if (embedding != null) return
        val enc = encoder ?: open(ENCODER).also { encoder = it }
        if (decoder == null) decoder = open(DECODER)
        val scale = min(CANVAS_W.toDouble() / work.width, CANVAS_H.toDouble() / work.height)
        val w = (work.width * scale).roundToInt().coerceIn(1, CANVAS_W)
        val h = (work.height * scale).roundToInt().coerceIn(1, CANVAS_H)
        val px = onWhite(w, h)
        val input = FloatArray(CANVAS_H * CANVAS_W * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val p = px[y * w + x]
            val i = (y * CANVAS_W + x) * 3
            input[i] = Color.red(p).toFloat()
            input[i + 1] = Color.green(p).toFloat()
            input[i + 2] = Color.blue(p).toFloat()
        }
        tensor(input, CANVAS_H.toLong(), CANVAS_W.toLong(), 3).use { embedding = enc.run(mapOf(enc.inputNames.first() to it)) }
        embeddingScale = scale
        encoder?.close() // its work for this picture is done
        encoder = null
    }

    /** Select what the taps point at. No taps clears the selection. */
    fun select(taps: List<Tap>) {
        if (taps.isEmpty()) { mask = null; return }
        prepareTaps()
        val dec = decoder!!
        val n = taps.size + 1 // plus the padding point SAM expects when there's no box
        val coords = FloatArray(n * 2)
        val labels = FloatArray(n) { -1f }
        taps.forEachIndexed { i, t ->
            coords[i * 2] = (t.x / previewScale * embeddingScale).toFloat()
            coords[i * 2 + 1] = (t.y / previewScale * embeddingScale).toFloat()
            labels[i] = if (t.keep) 1f else 0f
        }
        val inputs = mapOf(
            "point_coords" to tensor(coords, 1, n.toLong(), 2), "point_labels" to tensor(labels, 1, n.toLong()),
            "mask_input" to tensor(FloatArray(256 * 256), 1, 1, 256, 256), "has_mask_input" to tensor(FloatArray(1), 1),
            "orig_im_size" to tensor(floatArrayOf(CANVAS_H.toFloat(), CANVAS_W.toFloat()), 2),
        )
        try {
            // The low-res masks: 256 x 256 logits over the 1024 x 1024 padded canvas.
            val low = dec.run(inputs + ("image_embeddings" to embedding!!.get(0) as OnnxTensor), setOf("low_res_masks")).use { floats(it.get(0) as OnnxTensor) }
            val k = (embeddingScale / 4).toFloat()
            val w = work.width
            val out = FloatArray(w * work.height)
            for (y in 0 until work.height) for (x in 0 until w) {
                val v = sample(low, 256, 256, (x + 0.5f) * k, (y + 0.5f) * k)
                out[y * w + x] = 1 / (1 + exp(-v.coerceIn(-30f, 30f)))
            }
            mask = Mask(w, work.height, out)
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    /** Let the AI find the main subject. */
    fun selectSubject() {
        // The two models together would be a lot of memory for a phone.
        decoder?.close(); decoder = null
        embedding?.close(); embedding = null
        val side = 1024
        val n = side * side
        val px = onWhite(side, side)
        val top = max(1, px.maxOf { max(Color.red(it), max(Color.green(it), Color.blue(it))) }).toFloat()
        val input = FloatArray(3 * n)
        for (i in 0 until n) {
            input[i] = Color.red(px[i]) / top - 0.5f
            input[n + i] = Color.green(px[i]) / top - 0.5f
            input[2 * n + i] = Color.blue(px[i]) / top - 0.5f
        }
        val pred = open(ISNET).use { s ->
            tensor(input, 1, 3, side.toLong(), side.toLong()).use { t ->
                s.run(mapOf(s.inputNames.first() to t), setOf("output_image")).use { floats(it.get(0) as OnnxTensor) }
            }
        }
        val lo = pred.min()
        val span = max(1e-6f, pred.max() - lo)
        for (i in pred.indices) pred[i] = (pred[i] - lo) / span
        mask = resizeMask(Mask(side, side, pred), work.width, work.height)
    }

    internal val selection get() = mask

    /** The sticker, at preview size or at full (work) size; null if nothing is selected. */
    fun sticker(look: Look, small: Boolean): Sticker? {
        val m = mask ?: return null
        val src = if (small) preview else work
        val scale = if (small) previewScale else 1.0
        val feather = (look.softness * max(src.width, src.height) / 1000.0).roundToInt()
        val alpha = finishMask(resizeMask(m, src.width, src.height), feather)
        return makeSticker(src, alpha, (look.thickness / 1000.0 * max(work.width, work.height) * scale).toFloat(), look.outline)
    }

    override fun close() {
        embedding?.close()
        encoder?.close()
        decoder?.close()
        mask = null
    }
}
