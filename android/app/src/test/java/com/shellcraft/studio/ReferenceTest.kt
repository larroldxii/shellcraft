package com.shellcraft.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.shellcraft.studio.core.*
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

val REF = File(System.getProperty("shellcraft.reference")!!)
val OUT = File(System.getProperty("shellcraft.out")!!).apply { mkdirs() }
/** A reference project (from the Python version, its pictures beside it) opened with its pictures. */
fun openReference(name: String, store: ImageStore) =
    File(REF, "$name.ipodinsert").inputStream().use { loadProject(it, store) { _, rel -> File(REF, rel).takeIf { f -> f.isFile } } }
fun tempStore() = ImageStore(Files.createTempDirectory("store").toFile())

/** The engine against the same reference files the Windows app is checked with (from the first, Python version). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ReferenceTest {
    private fun compare(want: Any?, got: Any?, at: String, bad: MutableList<String>) {
        when (want) {
            is Map<*, *> -> for ((k, v) in want) compare(v, (got as? Map<*, *>)?.get(k), "$at.$k", bad)
            is Number -> if (got !is Number || abs(want.toDouble() - got.toDouble()) > 1e-9) bad += "$at: want $want, got $got"
            else -> if (want != got) bad += "$at: want $want, got $got"
        }
    }

    private fun json(r: RRect?) = r?.let { mapOf("x" to it.x, "y" to it.y, "w" to it.w, "h" to it.h, "r" to it.r, "rt" to it.rt) }
    private fun json(c: Circle?) = c?.let { mapOf("cx" to it.cx, "cy" to it.cy, "d" to it.d) }
    private fun json(r: Ring?) = r?.let { mapOf("cx" to it.cx, "cy" to it.cy, "d" to it.d, "hole_d" to it.holeD) }

    @Test fun cutShapesMatch() {
        val cases = JsonReader(File(REF, "shapes.json").inputStream()).read().list()
        assertEquals(144, cases.size)
        val bad = ArrayList<String>()
        for ((i, v) in cases.withIndex()) {
            val c = v.obj()
            val o = FitOptions.fromJson(c["options"].obj())
            val s = cutShapes(Geometry.fromJson(c["geometry"].obj())!!, o)
            compare(c["shapes"], mapOf(
                "outline" to json(s.outline), "screen" to json(s.screen), "wheel" to json(s.wheel), "button" to json(s.button),
                "button_home" to json(s.buttonHome), "wheel_piece" to json(s.wheelPiece), "wheel_piece_home" to json(s.wheelPieceHome),
            ), "case $i shapes", bad)
            compare(c["art_bounds"], json(s.artBounds(o.bleed)), "case $i bounds", bad)
            compare(c["problems"], s.problems(), "case $i problems", bad)
            compare(c["svg_outline"], svgPath(s.outline), "case $i svg outline", bad)
            s.wheel?.let { compare(c["svg_wheel"], svgPath(it), "case $i svg wheel", bad) }
            for (p in Paper.entries) for ((marks, k) in listOf(false to "False", true to "True")) {
                compare(c["capacity"].obj()["$p/$k"], sheetCapacity(s, o.bleed, p, marks), "case $i capacity $p/$k", bad)
            }
        }
        assertTrue(bad.take(10).joinToString("\n") + "\n(${bad.size} differences)", bad.isEmpty())
    }

    private fun overWhite(p: Int, c: Int): Double { val a = Color.alpha(p) / 255.0; return c * a + 255 * (1 - a) }

    @Test fun designsMatch() {
        for (name in listOf("A", "B", "C")) {
            val store = tempStore()
            val loaded = openReference(name, store)
            assertEquals(emptyList<String>(), loaded.missing)
            val po = PrintOptions.fromJson(loaded.extras["print"].obj())
            val doc = loaded.doc
            val mirror = name == "C"

            val png = File(OUT, "$name.png")
            png.outputStream().buffered().use { exportPng(doc, store, 300.0, parseColor(po.guideColor), mirror, it) }
            val a = BitmapFactory.decodeFile(png.path)
            val b = BitmapFactory.decodeFile(File(REF, "${name}_py.png").path)
            assertEquals("$name size", b.width to b.height, a.width to a.height)
            val pa = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
            val pb = IntArray(pa.size).also { b.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
            var sum = 0.0
            var over = 0
            val diff = IntArray(pa.size)
            for (i in pa.indices) {
                val d = maxOf(
                    abs(overWhite(pa[i], Color.red(pa[i])) - overWhite(pb[i], Color.red(pb[i]))),
                    abs(overWhite(pa[i], Color.green(pa[i])) - overWhite(pb[i], Color.green(pb[i]))),
                    abs(overWhite(pa[i], Color.blue(pa[i])) - overWhite(pb[i], Color.blue(pb[i]))),
                )
                sum += d
                if (d > 24) over++
                val v = (d * 4).toInt().coerceAtMost(255)
                diff[i] = Color.rgb(v, v, v)
            }
            File(OUT, "${name}_diff.png").outputStream().use { Bitmap.createBitmap(diff, a.width, a.height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            val mean = sum / pa.size
            val share = over * 100.0 / pa.size
            println("design $name: ${a.width}x${a.height}, mean difference %.2f/255, %.2f%% of pixels differ by > 24".format(mean, share))
            assertTrue("$name: mean difference $mean", mean < 1.0)
            assertTrue("$name: $share% of pixels differ", share < 1.0)

            val svg = File(OUT, "$name.svg")
            svg.outputStream().use { exportSvg(doc, store, false, mirror, po.guideColor, 300.0, File(OUT, "tmp"), it) }
            assertEquals("$name svg", File(REF, "${name}_py.svg").readText().replace("\r", "").trim(), svg.readText().trim())

            File(OUT, "$name.pdf").outputStream().buffered().use { exportPdf(doc, store, po, true, it) }
            File(OUT, "$name-fit.pdf").outputStream().buffered().use { exportPdf(doc, store, po, false, it) }
        }
    }
}
