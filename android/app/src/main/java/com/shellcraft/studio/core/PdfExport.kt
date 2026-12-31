package com.shellcraft.studio.core

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.zip.DeflaterOutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt

// The 1:1 print sheet (and the fit-test sheet) as a PDF.
//
// Cut lines stay vectors. Each picture is embedded once, at no more than 600 DPI at its printed size,
// however many copies use it. "All artwork" opacity uses PDF transparency groups, which put a piece's
// background and art together before fading them, as the preview does.

private const val PT_PER_MM = 72.0 / MM_PER_INCH

private fun num(v: Double): String {
    val s = BigDecimal(v).setScale(7, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
    return if (s == "-0") "0" else s
}
private fun nums(vararg v: Double) = v.joinToString(" ", transform = ::num)
private fun rgb(c: Int) = nums(Color.red(c) / 255.0, Color.green(c) / 255.0, Color.blue(c) / 255.0)
private fun matrix(m: Affine) = nums(m.a, m.b, m.c, m.d, m.e, m.f) + " cm\n"

/** Counts bytes and remembers where each object starts, for the file's index. */
private class PdfFile(private val out: OutputStream) {
    private var pos = 0L
    private val at = ArrayList<Long>()

    fun raw(b: ByteArray) { out.write(b); pos += b.size }
    fun raw(s: String) = raw(s.toByteArray(Charsets.ISO_8859_1))

    fun reserve(): Int { at += -1L; return at.size }

    fun obj(id: Int, body: String) { at[id - 1] = pos; raw("$id 0 obj\n$body\nendobj\n") }

    fun stream(id: Int, dict: String, data: ByteArray) {
        at[id - 1] = pos
        raw("$id 0 obj\n<< $dict /Length ${data.size} >>\nstream\n")
        raw(data)
        raw("\nendstream\nendobj\n")
    }

    fun finish(root: Int, info: Int) {
        val xref = pos
        raw("xref\n0 ${at.size + 1}\n0000000000 65535 f \n")
        for (p in at) raw(p.toString().padStart(10, '0') + " 00000 n \n")
        raw("trailer\n<< /Size ${at.size + 1} /Root $root 0 R /Info $info 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }
}

private fun deflate(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(b) } }.toByteArray()

private class PdfSurface(private val store: ImageStore) : Surface {
    class Use(val image: StoredImage, val adjust: Adjust, val name: String) {
        /** Fraction of the picture's pixels needed for 600 DPI at the largest size it's printed. */
        var keep = 0.0
    }
    class Form(val name: String, val body: String, val bounds: RRect)

    val sb = StringBuilder()
    val images = LinkedHashMap<Pair<String, Adjust>, Use>()
    val alphas = LinkedHashMap<Int, String>()
    val forms = ArrayList<Form>()

    fun op(s: String) { sb.append(s).append('\n') }

    private fun alpha(a: Double) = alphas.getOrPut((a.coerceIn(0.0, 1.0) * 1000).roundToInt()) { "Gs${alphas.size + 1}" }

    private fun path(p: Outline): String = buildString {
        for (s in p.segs) append(when (s) {
            is Seg.Move -> nums(s.x, s.y) + " m\n"
            is Seg.Line -> nums(s.x, s.y) + " l\n"
            is Seg.Cubic -> nums(s.x1, s.y1, s.x2, s.y2, s.x, s.y) + " c\n"
            Seg.Close -> "h\n"
        })
    }

    override fun piece(region: Outline, bounds: RRect, background: Int?, layers: List<Layer>, dx: Double, dy: Double, opacity: Double) {
        val body = buildString {
            append("q\n").append(path(region)).append("W* n\n")
            if (background != null) append(rgb(background)).append(" rg\n").append(path(region)).append("f*\n")
            append(matrix(Affine.translate(dx, dy)))
            for (l in layers) {
                val img = store[l.image] ?: continue
                val use = images.getOrPut(l.image to l.adjust) { Use(img, l.adjust, "Im${images.size + 1}") }
                use.keep = maxOf(use.keep, (l.placement.scale * LAYER_MAX_DPI / MM_PER_INCH).coerceIn(0.0, 1.0))
                append("q\n").append(matrix(l.placement.transform()))
                if (l.opacity < 0.999) append("/${alpha(l.opacity)} gs\n")
                // A picture fills the unit square with its first row at the top (y = 1): put it on its pixels.
                val w = img.width.toDouble()
                val h = img.height.toDouble()
                append(matrix(Affine(w, 0.0, 0.0, -h, -w / 2, h / 2))).append("/${use.name} Do\nQ\n")
            }
            append("Q\n")
        }
        if (opacity >= 0.999) { sb.append(body); return }
        val form = Form("Fm${forms.size + 1}", body, bounds)
        forms += form
        op("q /${alpha(opacity)} gs /${form.name} Do Q")
    }

    override fun stroke(path: Outline, color: Int, width: Double) {
        op("${rgb(color)} RG ${num(width)} w 1 j")
        sb.append(path(path))
        op("S")
    }

    fun line(x0: Double, y0: Double, x1: Double, y1: Double) = op("${nums(x0, y0)} m ${nums(x1, y1)} l")

    /** Text with its baseline at y (mm, y down) and its size (em) in mm. */
    fun text(x: Double, baseline: Double, size: Double, s: String, bold: Boolean = false) {
        val safe = s.map { if (it.code in 32..126) it else '?' }.joinToString("").replace(Regex("[\\\\()]")) { "\\" + it.value }
        op("0 0 0 rg BT /${if (bold) "F2" else "F1"} ${num(size)} Tf 1 0 0 -1 ${nums(x, baseline)} Tm ($safe) Tj ET")
    }
}

private fun PdfSurface.cropMarks(trim: RRect, bleed: Double) {
    val start = bleed + MARK_GAP
    val end = start + MARK_LEN
    op("0 0 0 RG 0.1 w")
    for ((x, sx) in listOf(trim.x to -1.0, trim.x + trim.w to 1.0)) for ((y, sy) in listOf(trim.y to -1.0, trim.y + trim.h to 1.0)) {
        line(x + sx * start, y, x + sx * end, y)
        line(x, y + sy * start, x, y + sy * end)
    }
    op("S")
}

/** 50 mm and 2 in calibration bars. Their printed length proves the print is at 100 %. */
private fun PdfSurface.ruler(x: Double, y: Double) {
    fun tick(i: Int, whole: Int, half: Int) = if (i % whole == 0) 3.0 else if (i % half == 0) 2.0 else 1.2
    fun label(at: Double, baseline: Double, t: String) = text(at - t.length * 0.556 * 2.0 / 2, baseline, 2.0, t) // Helvetica digits are 0.556 em wide
    val iy = y + 7
    op("0 0 0 RG 0.15 w 1 j")
    line(x, y, x + 50, y)
    for (i in 0..50) line(x + i, y, x + i, y - tick(i, 10, 5))
    line(x, iy, x + 2 * MM_PER_INCH, iy)
    for (i in 0..16) (x + i * MM_PER_INCH / 8).let { line(it, iy, it, iy - tick(i, 8, 4)) }
    op("S")
    for (i in 0..50 step 10) label(x + i, y - 4.4, "$i")
    text(x + 52, y - 0.8, 2.0, "mm")
    for (i in 0..2) label(x + i * MM_PER_INCH, iy + 2.8, "$i")
    text(x + 2 * MM_PER_INCH + 2, iy - 0.8, 2.0, "in")
}

/** Write a 1:1 print sheet ([art] false: the fit test). Returns how many sets fit on the page. */
fun exportPdf(doc: Document, store: ImageStore, po: PrintOptions, art: Boolean, out: OutputStream) =
    exportSheet(listOf(SheetDesign(doc, po.copies)), store, po, art, out)

/** The same with one or more designs, each with its number of copies. */
fun exportSheet(designs: List<SheetDesign>, store: ImageStore, po: PrintOptions, art: Boolean, out: OutputStream): Int {
    val doc = designs[0].doc
    val several = designs.size > 1
    val cells = sheetPlaces(designs, po, art)
    val bleed = if (art) designs.maxOf { it.doc.options.bleed } else 0.0
    val mirror = po.mirror && art
    val guides = if (po.guides || !art) parseColor(po.guideColor) else null

    val p = PdfSurface(store)
    // Page points (y up) -> millimetres from the top-left corner (y down).
    p.sb.append(matrix(Affine(PT_PER_MM, 0.0, 0.0, -PT_PER_MM, 0.0, po.paper.h * PT_PER_MM)))
    val scale = po.correction
    if (scale != 1.0) { // about the middle of the page, as printers scale
        val cx = po.paper.w / 2
        val cy = po.paper.h / 2
        p.sb.append(matrix(Affine.translate(cx, cy).then(Affine.scale(scale, scale)).then(Affine.translate(-cx, -cy))))
    }
    val name = doc.geometry.name + if (doc.options.coverage == Coverage.Lower) " - below-screen panel" else ""
    val heading = if (several) "Shellcraft - ${designs.size} designs" else if (art) "$name - art insert" else "$name - FIT TEST (plain paper)"
    val note = if (scale == 1.0) "" else " (scaled to ${"%.1f".format(Locale.ROOT, scale * 100)}% for your printer)"
    p.text(PAGE_MARGIN, PAGE_MARGIN + 2.25 + 0.35 * 3.2, 3.2, heading + note, bold = true)
    p.text(PAGE_MARGIN, PAGE_MARGIN + 4.8 + 2.0 + 0.35 * 2.4, 2.4, buildString {
        append(if (guides != null) "Cut on the coloured lines." else "Cut lines are off - use the SVG or crop marks.")
        val pieces = listOfNotNull("click-wheel ring".takeIf { designs.any { it.doc.shapes.wheelPiece != null } }, "centre-button circle".takeIf { designs.any { it.doc.shapes.button != null } })
        if (pieces.isNotEmpty()) append("  Extra pieces: ${pieces.joinToString(" and ")}.")
        if (art && bleed > 0) append("  Artwork bleeds ${fmtNum(bleed)} mm past each cut line.")
        if (mirror) append("  MIRRORED for reverse printing on film.")
    })
    for ((i, cell) in cells) {
        val d = designs[i].doc
        val own = if (art) d.options.bleed else 0.0
        p.op("q")
        p.sb.append(matrix(Affine.translate(cell.x, cell.y)))
        if (mirror) p.sb.append(matrix(Affine.mirrorAround(d.shapes.artBounds(own).cx)))
        p.paintPrint(d, own, art, guides)
        // Inside the mirror, so the marks follow the insert when the art bounds aren't centred on it.
        if (po.cropMarks) p.cropMarks(d.shapes.outline, own)
        p.op("Q")
    }
    if (po.ruler) {
        val ry = po.paper.h - PAGE_MARGIN - FOOTER_H + 9
        p.ruler(PAGE_MARGIN + 2, ry)
        p.text(PAGE_MARGIN + 72, ry - 1.6 + 0.84, 2.4, "Print at 100% / Actual size (turn off 'Fit to page').")
        p.text(PAGE_MARGIN + 72, ry + 1.6 + 0.84, 2.4, "The top bar must measure exactly 50 mm before you cut.")
    }

    // ---- assemble the file
    val f = PdfFile(out)
    f.raw("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n")
    val (catalog, tree, page, content, f1) = List(5) { f.reserve() }
    val f2 = f.reserve()
    val info = f.reserve()
    val images = p.images.values.map { it to f.reserve() }
    val states = p.alphas.map { (k, n) -> Triple(k, n, f.reserve()) }
    val forms = p.forms.map { it to f.reserve() }
    val gs = "/ExtGState << ${states.joinToString(" ") { "/${it.second} ${it.third} 0 R" }} >>"
    val imageRefs = images.joinToString(" ") { "/${it.first.name} ${it.second} 0 R" }
    f.obj(catalog, "<< /Type /Catalog /Pages $tree 0 R >>")
    f.obj(tree, "<< /Type /Pages /Kids [$page 0 R] /Count 1 >>")
    f.obj(page, "<< /Type /Page /Parent $tree 0 R /MediaBox [0 0 ${nums(po.paper.w * PT_PER_MM, po.paper.h * PT_PER_MM)}] /Contents $content 0 R " +
        "/Resources << /Font << /F1 $f1 0 R /F2 $f2 0 R >> /XObject << $imageRefs ${forms.joinToString(" ") { "/${it.first.name} ${it.second} 0 R" }} >> $gs >> >>")
    f.stream(content, "/Filter /FlateDecode", deflate(p.sb.toString().toByteArray(Charsets.ISO_8859_1)))
    for ((id, font) in listOf(f1 to "Helvetica", f2 to "Helvetica-Bold")) f.obj(id, "<< /Type /Font /Subtype /Type1 /BaseFont /$font /Encoding /WinAnsiEncoding >>")
    val title = doc.geometry.name.filter { it.code in 32..126 && it !in "\\()" }
    f.obj(info, "<< /Title ($title insert) /Creator (Shellcraft) >>")
    for ((use, id) in images) f.picture(id, use)
    for ((k, _, id) in states) (k / 1000.0).let { f.obj(id, "<< /Type /ExtGState /ca ${num(it)} /CA ${num(it)} >>") }
    for ((form, id) in forms) {
        val b = form.bounds
        f.stream(id, "/Type /XObject /Subtype /Form /BBox [${nums(b.x, b.y, b.x + b.w, b.y + b.h)}] /Group << /S /Transparency /I true >> " +
            "/Resources << /XObject << $imageRefs >> $gs >> /Filter /FlateDecode", deflate(form.body.toByteArray(Charsets.ISO_8859_1)))
    }
    f.finish(catalog, info)
    return cells.size
}

private fun PdfFile.picture(id: Int, use: PdfSurface.Use) {
    val img = use.image
    val w = ceil(img.width * use.keep).toInt().coerceIn(1, img.width)
    val h = ceil(img.height * use.keep).toInt().coerceIn(1, img.height)
    val bmp = use.adjust.apply(img.decode(w, h))
    val dict = "/Type /XObject /Subtype /Image /Width $w /Height $h /BitsPerComponent 8 /Interpolate true"
    val row = IntArray(w)
    val seeThrough = bmp.hasAlpha() && (0 until h).any { y -> bmp.getPixels(row, 0, w, 0, y, w, 1); row.any { it ushr 24 != 255 } }
    if (!seeThrough) {
        val jpg = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 94, jpg)
        stream(id, "$dict /ColorSpace /DeviceRGB /Filter /DCTDecode", jpg.toByteArray())
    } else {
        val rgb = ByteArrayOutputStream()
        val alpha = ByteArrayOutputStream()
        val line = ByteArray(w * 3)
        val aLine = ByteArray(w)
        DeflaterOutputStream(rgb).use { r -> DeflaterOutputStream(alpha).use { a ->
            for (y in 0 until h) {
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val v = row[x]
                    line[x * 3] = (v shr 16).toByte(); line[x * 3 + 1] = (v shr 8).toByte(); line[x * 3 + 2] = v.toByte()
                    aLine[x] = (v ushr 24).toByte()
                }
                r.write(line)
                a.write(aLine)
            }
        } }
        val mask = reserve()
        stream(id, "$dict /ColorSpace /DeviceRGB /SMask $mask 0 R /Filter /FlateDecode", rgb.toByteArray())
        stream(mask, "$dict /ColorSpace /DeviceGray /Filter /FlateDecode", alpha.toByteArray())
    }
    bmp.recycle()
}
