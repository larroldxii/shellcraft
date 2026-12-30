package com.shellcraft.studio

import android.graphics.Bitmap
import android.graphics.Color
import com.shellcraft.studio.core.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Projects, picture files, web links and the cut-out's finishing steps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EngineTest {
    @Test fun projectsSurviveSavingAndOpening() {
        for (n in listOf("A", "B", "C")) {
            val store = tempStore()
            val first = openReference(n, store)
            assertTrue("$n has pictures", first.doc.allLayers.isNotEmpty())
            val saved = File(OUT, "$n-kotlin.shellcraft")
            val prefs = Prefs()
            val extras = Extras(PRESETS[1].name, mapOf(Piece.Panel to 0), Piece.Wheel, "solid", "black", prefs.print.copy(copies = 3), 300, false)
            saved.outputStream().use { saveProject(first.doc, store, extras, it) }
            val other = tempStore()
            val again = saved.inputStream().use { loadProject(it, other) }
            assertTrue(again.missing.isEmpty())
            assertEquals(first.doc, again.doc)
            assertEquals(PRESETS[1].name, again.extras.str("preset"))
            assertEquals("wheel", again.extras.str("active"))
            for (l in again.doc.allLayers) assertTrue(other[l.image]!!.file.readBytes().contentEquals(store[l.image]!!.file.readBytes()))
        }
    }

    @Test fun nonsenseIsRefused() {
        for (text in listOf("", "hello", "{", "[1,2]", "{\"a\":1}")) {
            try {
                loadProject(ByteArrayInputStream(text.toByteArray()), tempStore())
                fail("opened: $text")
            } catch (e: Exception) {
                assertNotNull("a message for \"$text\"", e.message)
            }
        }
    }

    /** A little-endian RGB TIFF, 5 x 4, made by hand. */
    private fun tiff(compression: Int, pack: (ByteArray) -> ByteArray): ByteArray {
        val px = ByteArray(5 * 4 * 3) { (it * 4).toByte() }
        val data = pack(px)
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v); out.write(v shr 8) }
        fun u32(v: Int) { u16(v and 0xffff); u16(v ushr 16) }
        out.write("II".toByteArray()); u16(42); u32(8)
        val tags = listOf(
            listOf(256, 3, 1, 5), listOf(257, 3, 1, 4), listOf(258, 3, 3, 0), listOf(259, 3, 1, compression), listOf(262, 3, 1, 2),
            listOf(273, 4, 1, 0), listOf(277, 3, 1, 3), listOf(278, 3, 1, 4), listOf(279, 4, 1, data.size),
        )
        val after = 8 + 2 + tags.size * 12 + 4
        u16(tags.size)
        for ((id, type, count, v) in tags) { u16(id); u16(type); u32(count); u32(when (id) { 258 -> after; 273 -> after + 6; else -> v }) }
        u32(0)
        repeat(3) { u16(8) }
        out.write(data)
        return out.toByteArray()
    }

    @Test fun tiffPicturesOpen() {
        val deflate = { b: ByteArray -> ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(b) } }.toByteArray() }
        val packBits = { b: ByteArray -> byteArrayOf((b.size - 1).toByte()) + b }
        for (file in listOf(tiff(1) { it }, tiff(8, deflate), tiff(32773, packBits))) {
            val img = tempStore().add(file, "scan")
            assertEquals(5 to 4, img.width to img.height)
            val b = img.decode()
            assertEquals(Color.rgb(0, 4, 8), b.getPixel(0, 0))
            assertEquals(Color.rgb(228, 232, 236), b.getPixel(4, 3))
            // Kept as a PNG, which the Windows app opens from a project.
            assertEquals(0x89, img.file.inputStream().use { it.read() })
        }
    }

    @Test fun webLinks() {
        assertEquals("https://a.com/b.png", parseLink(cleanLink("  a.com/b.png ")).toString())
        assertEquals("https://x.org/cat.jpg", unwrapSearch(URL("https://www.google.com/imgres?imgurl=https%3A%2F%2Fx.org%2Fcat.jpg&h=1")).toString())
        assertNull(unwrapSearch(URL("https://x.org/cat.jpg")))
        val page = """<html><head><title>A &amp; B</title><meta property="og:image" content="/pic.jpg"></head></html>"""
        assertEquals("https://x.org/pic.jpg", pageImages(page, URL("https://x.org/a/b")).first().toString())
        assertEquals("A & B", pageTitle(page))
        assertEquals("my cat", nameFromUrl(URL("https://x.org/a/my%20cat.jpg?x=1")))
        try { parseLink("not a link"); fail() } catch (_: Exception) {}
        val dot = ByteArrayOutputStream().also { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertTrue(fetchPicture("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(dot)).bytes.contentEquals(dot))
    }

    @Test fun stickers() {
        val n = 60
        val photo = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val mask = Mask(n, n, FloatArray(n * n) { if (it % n in 20 until 40 && it / n in 20 until 40) 1f else 0f })
        val plain = makeSticker(photo, mask, 0f, null)!!
        assertEquals(listOf(20, 20, 20, 20), listOf(plain.x, plain.y, plain.bitmap.width, plain.bitmap.height))
        assertEquals(Color.RED, plain.bitmap.getPixel(10, 10))
        val edged = makeSticker(photo, mask, 4f, Color.WHITE)!!
        assertTrue("outline is about 4 px: ${edged.x}", edged.x in 15..17)
        assertEquals(Color.WHITE, edged.bitmap.getPixel(2, edged.bitmap.height / 2))
        assertEquals(Color.RED, edged.bitmap.getPixel(edged.bitmap.width / 2, edged.bitmap.height / 2))
        assertNull(makeSticker(photo, Mask(n, n, FloatArray(n * n)), 4f, Color.WHITE))
    }
}
