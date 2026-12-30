package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A picture used by layers, kept as its original file so projects can embed it unchanged. */
class StoredImage(
    val id: String,
    val name: String,
    /** Where it came from, if known (saved in projects for reference). */
    val path: String,
    val file: File,
    /** Size once the photo's EXIF rotation is applied. */
    val width: Int,
    val height: Int,
)

/** The pictures, as files in [dir]. Only what's being drawn is ever decoded into memory. */
class ImageStore(private val dir: File) {
    private val map = ConcurrentHashMap<String, StoredImage>()
    private val next = AtomicLong(1)

    init {
        dir.mkdirs()
        dir.list()?.mapNotNull { it.removePrefix("i").toLongOrNull() }?.maxOrNull()?.let { next.set(it + 1) }
    }

    /** An empty file in the store's folder, to receive a picture for [add]. */
    fun incoming(): File = File.createTempFile("new", ".part", dir)

    /** Take over [file] (from [incoming]) as a picture. Throws, and deletes it, if it isn't one this app opens. */
    fun add(file: File, name: String, path: String = ""): StoredImage {
        try {
            makePortable(file)
            val (w, h) = probe(file)
            val id = "i${next.getAndIncrement()}"
            val dst = File(dir, id)
            if (!file.renameTo(dst)) { file.copyTo(dst); file.delete() } // Windows (the tests) won't rename an open file
            return StoredImage(id, name, path, dst, w, h).also { map[id] = it }
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    fun add(bytes: ByteArray, name: String, path: String = ""): StoredImage = add(incoming().apply { writeBytes(bytes) }, name, path)

    /** Pick up a picture this store kept from the last time the app ran. */
    fun restore(id: String, name: String, path: String): StoredImage? {
        if (!id.matches(Regex("i\\d+"))) return null
        val f = File(dir, id)
        val (w, h) = runCatching { probe(f) }.getOrNull() ?: return null
        return StoredImage(id, name, path, f, w, h).also { map[id] = it }
    }

    operator fun get(id: String): StoredImage? = map[id]

    /** Forget every picture not in [ids]. */
    fun retain(ids: Set<String>) {
        map.keys.retainAll(ids)
        dir.listFiles()?.forEach { if (it.name !in ids) it.delete() }
    }
}

private val HEIF = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")

/**
 * TIFF, HEIC and AVIF pictures become PNG or JPEG files, so a project made on the phone also opens in the
 * Windows app (and every phone can draw it, whichever formats its Android version knows).
 */
private fun makePortable(file: File) {
    val head = ByteArray(16)
    val n = file.inputStream().use { it.read(head) }
    if (n < 12) throw IOException("Not a picture this app can open")
    val text = String(head, Charsets.ISO_8859_1)
    val tiff = text.startsWith("II*\u0000") || text.startsWith("MM\u0000*")
    val bmp = when {
        tiff -> decodeTiff(file.readBytes())
        text.substring(4, 8) == "ftyp" && text.substring(8, 12) in HEIF ->
            BitmapFactory.decodeFile(file.path, decodeOptions()) ?: throw IOException("This phone can't open that ${if ("avi" in text) "AVIF" else "HEIC"} picture. Use a PNG or JPEG version")
        else -> return
    }
    val lossy = !tiff && !bmp.hasAlpha() // as a photo from the camera already is
    file.outputStream().buffered().use { bmp.compress(if (lossy) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 96, it) }
    bmp.recycle()
}

private fun orientation(file: File): Int =
    runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)

private fun bounds(file: File) = BitmapFactory.Options().apply { inJustDecodeBounds = true; BitmapFactory.decodeFile(file.path, this) }

/** Pixel size of a picture file (after EXIF rotation), without decoding it. */
fun probe(file: File): Pair<Int, Int> {
    val o = bounds(file)
    if (o.outWidth <= 0 || o.outHeight <= 0) throw IOException("Not a picture this app can open (use PNG, JPEG, WebP, BMP, GIF or TIFF)")
    return if (orientation(file) >= 5) o.outHeight to o.outWidth else o.outWidth to o.outHeight
}

private fun decodeOptions() = BitmapFactory.Options().apply {
    inPreferredConfig = Bitmap.Config.ARGB_8888
    inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
}

/** More pixels than this are never decoded at once: a phone hasn't the memory. */
private const val MAX_PIXELS = 100_000_000L

/** The picture at [w] x [h] pixels (no larger than its real size), upright, averaged properly when it shrinks. */
fun StoredImage.decode(w: Int = width, h: Int = height): Bitmap {
    val o = bounds(file)
    val opts = decodeOptions()
    var sample = 1
    // JPEG and WebP decoders shrink by averaging; the others just skip pixels, so those shrink below instead.
    val averages = o.outMimeType == "image/jpeg" || o.outMimeType == "image/webp"
    while ((averages && width / (sample * 2) >= w && height / (sample * 2) >= h) ||
        width.toLong() * height / sample / sample > MAX_PIXELS) sample *= 2
    opts.inSampleSize = sample
    val raw = BitmapFactory.decodeFile(file.path, opts) ?: throw IOException("Couldn't decode the picture $name")
    return shrink(upright(raw, orientation(file)), w, h)
}

private fun upright(b: Bitmap, orientation: Int): Bitmap {
    val m = Matrix()
    when (orientation) {
        2 -> m.setScale(-1f, 1f)
        3 -> m.setRotate(180f)
        4 -> m.setScale(1f, -1f)
        5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
        6 -> m.setRotate(90f)
        7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
        8 -> m.setRotate(-90f)
        else -> return b
    }
    return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
}

/** Resize by halving until close, so every source pixel counts. The argument is recycled if it's replaced. */
fun shrink(src: Bitmap, w: Int, h: Int): Bitmap {
    var b = src
    fun step(nw: Int, nh: Int) {
        val n = Bitmap.createScaledBitmap(b, nw, nh, true)
        if (n !== b) b.recycle()
        b = n
    }
    while (b.width >= 2 * w || b.height >= 2 * h) {
        step(if (b.width >= 2 * w) max(1, b.width / 2) else b.width, if (b.height >= 2 * h) max(1, b.height / 2) else b.height)
        if (b.width <= w && b.height <= h) break
    }
    if (b.width != w || b.height != h) step(w, h)
    return b
}

/** Decodes pictures at the size a render needs them, keeping each for the next copy or strip. */
class PictureCache(private val store: ImageStore) {
    private val cache = HashMap<String, Picture>()

    /** The picture for drawing at [scale] output pixels per picture pixel. */
    fun get(id: String, scale: Double): Picture? {
        val img = store[id] ?: return null
        val k = min(1.0, scale)
        val w = max(1, (img.width * k).roundToInt())
        val h = max(1, (img.height * k).roundToInt())
        return cache.getOrPut("$id/$w/$h") { Picture(img.width, img.height, img.decode(w, h)) }
    }
}
