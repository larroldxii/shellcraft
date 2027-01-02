package com.shellcraft.studio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shellcraft.studio.Dialog
import com.shellcraft.studio.Editor
import com.shellcraft.studio.ExportKind
import com.shellcraft.studio.core.*
import kotlin.math.roundToInt

private val rowShape = RoundedCornerShape(8.dp)

// ---------------------------------------------------------------- Design

@Composable
fun ColumnScope.DesignPane(ed: Editor, addImages: () -> Unit) {
    val now = ed.now
    val doc = now.doc
    Card("iPod model") {
        Choice(PRESETS.map { it.name to it.name }, now.preset, Modifier.fillMaxWidth(), "iPod model", ed::setModel)
        Hint(doc.geometry.note + if (ed.geometryEdited) " Measurements edited: they differ from the model's values." else "")
    }
    Card("Layers") {
        Segments(Piece.entries.map { p -> p to p.label + doc.layers(p).size.let { if (it > 0) " ($it)" else "" } }, now.active, change = ed::activate)
        if (!doc.printed(now.active)) {
            val what = if (now.active == Piece.Wheel) "click-wheel ring" else "centre-button circle"
            Hint("The $what isn't being printed. Turn it on in Fit › Click wheel and centre button pieces (adding a picture does it for you).", Ink.amber)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Add image", addImages, Modifier.weight(1f), Icons.image, primary = true)
            Btn("From a link", { ed.dialog = Dialog.Link }, Modifier.weight(1f), Icons.link)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Add text", { ed.dialog = Dialog.Text(edit = false) }, Modifier.weight(1f), Icons.text)
            Btn("AI Cut-Out", ed::openCutout, Modifier.weight(1f), Icons.sparkle, enabled = now.layer != null)
        }
        val stack = doc.layers(now.active)
        if (stack.isEmpty()) Hint("No pictures on the ${now.active.label.lowercase()} yet.")
        for (i in stack.indices.reversed()) LayerRow(ed, i, stack[i], i == now.index) // top layer first
        val has = now.layer != null
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.up, "Move layer up", { ed.moveLayer(1) }, enabled = has && now.index < stack.size - 1)
            IconBtn(Icons.down, "Move layer down", { ed.moveLayer(-1) }, enabled = has && now.index > 0)
            IconBtn(Icons.pencil, "Rename layer", { ed.dialog = Dialog.Rename(now.index) }, enabled = has)
            IconBtn(Icons.copy, "Duplicate layer", ed::duplicateLayer, enabled = has)
            Box(Modifier.weight(1f))
            IconBtn(Icons.trash, "Delete layer", ed::deleteLayer, enabled = has, tint = Ink.red)
        }
        if (now.layer?.text != null) Btn("Edit text", { ed.dialog = Dialog.Text(edit = true) }, Modifier.fillMaxWidth(), Icons.text)
        PercentSlider("Layer opacity", now.layer?.opacity ?: 1.0, enabled = has, done = ed::commit) { v -> ed.updateSelected { it.copy(opacity = v) } }
        LayerInfo(ed)
    }
    Position(ed)
    AdjustCard(ed)
    Card("Background and fade") {
        Line("Background") {
            Choice(listOf(false to "Transparent", true to "Solid colour"), doc.fillBackground, Modifier.width(150.dp), "Background") { on -> ed.change { it.copy(fillBackground = on) } }
            ColorButton("Background colour", doc.background, doc.fillBackground) { c -> ed.change { it.copy(background = c) } }
        }
        PercentSlider("All artwork", doc.artOpacity, 5f, done = ed::commit) { v -> ed.updateDoc { it.copy(artOpacity = v) } }
        Hint("Fades everything, so the iPod's insides show through a print on film.")
    }
}

@Composable
private fun LayerRow(ed: Editor, i: Int, l: Layer, on: Boolean) = Row(
    Modifier.fillMaxWidth().clip(rowShape).background(if (on) Ink.blue.copy(alpha = 0.22f) else Ink.surface2)
        .border(1.dp, if (on) Ink.blue else Ink.line, rowShape).selectable(on) { ed.select(i) }.padding(start = 6.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    val thumb = ed.pictures[l.image]?.thumb
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(5.dp)).background(Ink.bg)) {
        if (thumb != null) Image(remember(thumb) { thumb.asImageBitmap() }, null, Modifier.size(38.dp), contentScale = ContentScale.Fit)
    }
    Text(l.name, Modifier.weight(1f), if (l.visible) Ink.text else Ink.text3, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    IconBtn(if (l.visible) Icons.eye else Icons.eyeOff, if (l.visible) "Hide ${l.name}" else "Show ${l.name}", { ed.toggleVisible(i) }, tint = Ink.text2)
}

@Composable
private fun LayerInfo(ed: Editor) {
    val l = ed.now.layer ?: return
    val pic = ed.pictures[l.image] ?: return
    val dpi = printDpi(l.placement.scale)
    val (verdict, color) = when {
        dpi >= 300 -> "sharp" to Ink.green
        dpi >= 200 -> "good" to Ink.green
        dpi >= BLURRY_DPI -> "OK, slightly soft" to Ink.amber
        else -> "low, will print blurry" to Ink.red
    }
    Hint("${pic.width} × ${pic.height} px, prints at ${dpi.roundToInt()} DPI ($verdict)", color)
}

@Composable
private fun Position(ed: Editor) = Card("Position of the selected layer") {
    val now = ed.now
    val l = now.layer
    val pl = l?.placement
    val area = now.doc.pieceArea(now.active)
    val pic = l?.let { ed.pictures[it.image] }
    @Composable
    fun Field(label: String, value: Double?, m: Modifier, unit: String = "mm", decimals: Int = 2, range: ClosedFloatingPointRange<Double> = -500.0..500.0, set: (Placement, Double) -> Placement) =
        Column(m, Arrangement.spacedBy(4.dp)) {
            Text(label, color = Ink.text2, fontSize = 12.5.sp)
            NumberBox(label, value, Modifier.fillMaxWidth(), unit, decimals, range = range, done = ed::commit) { v -> ed.place { set(it, v) } }
        }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Field("Width", pic?.let { it.width * pl!!.scale }, Modifier.weight(1f), range = 0.1..1000.0) { p, v -> p.copy(scale = v / pic!!.width) }
        Field("Rotation", pl?.rotation, Modifier.weight(1f), "°", 1, -360.0..360.0) { p, v -> p.copy(rotation = normalizeAngle(v)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Field("Offset X", pl?.let { it.cx - area.cx }, Modifier.weight(1f)) { p, v -> p.copy(cx = area.cx + v) }
        Field("Offset Y", pl?.let { it.cy - area.cy }, Modifier.weight(1f)) { p, v -> p.copy(cy = area.cy + v) }
    }
    val on = l != null
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("Fill", { ed.fill(true) }, Modifier.weight(1f), enabled = on)
        Btn("Fit", { ed.fill(false) }, Modifier.weight(1f), enabled = on)
        Btn("Centre", ed::centre, Modifier.weight(1f), enabled = on)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("Turn 90°", ed::rotate90, Modifier.weight(1f), enabled = on)
        Btn("Flip H", { ed.flip(true) }, Modifier.weight(1f), enabled = on)
        Btn("Flip V", { ed.flip(false) }, Modifier.weight(1f), enabled = on)
    }
    Hint("Tap a picture to select it. Drag to move it; use two fingers to zoom and rotate it.")
}

@Composable
private fun AdjustCard(ed: Editor) = Card("Adjust the selected layer") {
    val l = ed.now.layer
    val a = l?.adjust ?: Adjust.NONE
    fun set(v: Adjust) = ed.updateSelected { it.copy(adjust = v) }
    AdjustSlider("Brightness", a.brightness, l != null, ed::commit) { set(a.copy(brightness = it)) }
    AdjustSlider("Contrast", a.contrast, l != null, ed::commit) { set(a.copy(contrast = it)) }
    AdjustSlider("Saturation", a.saturation, l != null, ed::commit) { set(a.copy(saturation = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("Black and white", { set(a.copy(saturation = -100.0)); ed.commit() }, Modifier.weight(1f), enabled = l != null)
        Btn("Reset", { set(Adjust.NONE); ed.commit() }, Modifier.weight(1f), enabled = !a.none)
    }
    Hint("Prints often come out darker than the screen: a little more brightness helps.")
}

// ---------------------------------------------------------------- Fit

private val MM = 0.0..200.0
private val ADJUST = -3.0..5.0

@Composable
fun ColumnScope.FitPane(ed: Editor) {
    val doc = ed.doc
    val g = doc.geometry
    val o = doc.options
    fun options(f: (FitOptions) -> FitOptions) = ed.reshape { it.copy(options = f(it.options)) }
    fun geometry(f: (Geometry) -> Geometry) = ed.reshape { it.copy(geometry = f(it.geometry)) }
    fun set(f: (FitOptions) -> FitOptions) = ed.changeShape { it.copy(options = f(it.options)) }

    Card("Shape") {
        Choice(Coverage.entries.map { it to it.label }, o.coverage, Modifier.fillMaxWidth(), "Shape") { v -> set { it.copy(coverage = v) } }
        if (o.coverage == Coverage.Lower) {
            Choice(LowerFit.entries.map { it to it.label }, o.lowerFit, Modifier.fillMaxWidth(), "Panel fits") { v -> set { it.copy(lowerFit = v) } }
            if (o.lowerFit == LowerFit.Frame) {
                NumberLine("Panel top edge", g.lowerTop, MM, done = ed::commit) { v -> geometry { it.copy(lowerTop = v) } }
                NumberLine("Frame side margin", g.lowerSide, MM, done = ed::commit) { v -> geometry { it.copy(lowerSide = v) } }
                NumberLine("Frame bottom edge", g.lowerBottom, MM, done = ed::commit) { v -> geometry { it.copy(lowerBottom = v) } }
                Hint("Raise the side margin if the panel covers the metal frame at the sides; lower the bottom edge if it covers it at the bottom.")
            } else NumberLine("Panel top edge", g.lowerTopShell, MM, done = ed::commit) { v -> geometry { it.copy(lowerTopShell = v) } }
        }
        Check("Cut a hole for the click wheel", o.wheelHole) { v -> set { it.copy(wheelHole = v) } }
    }
    Card("Fit adjustments") {
        NumberLine("Bleed", o.bleed, 0.0..5.0, done = ed::commit) { v -> options { it.copy(bleed = v) } }
        NumberLine("Outline inset", o.outlineInset, ADJUST, done = ed::commit) { v -> options { it.copy(outlineInset = v) } }
        if (o.coverage == Coverage.Full) NumberLine("Screen cutout grow", o.screenGrow, ADJUST, done = ed::commit) { v -> options { it.copy(screenGrow = v) } }
        NumberLine("Wheel cutout grow", o.wheelGrow, ADJUST, enabled = o.wheelHole, done = ed::commit) { v -> options { it.copy(wheelGrow = v) } }
        for (p in doc.shapes.problems()) Hint(p, Ink.red)
        Hint("Print a fit test first. Too tight: raise Outline inset. Screen edge covered: raise Screen cutout grow. Paper touching the wheel: raise Wheel cutout grow.")
    }
    Card("Saved fits") {
        val fits = ed.prefs.fits
        var picked by rememberSaveable { mutableStateOf("") }
        val fit = fits.firstOrNull { it.name == picked } ?: fits.firstOrNull()
        if (fit != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Choice(fits.map { it.name to it.name }, fit.name, Modifier.weight(1f), "Saved fits") { picked = it }
                Btn("Use", { ed.useFit(fit) }, primary = true)
                IconBtn(Icons.trash, "Delete the fit", { ed.deleteFit(fit) }, tint = Ink.red)
            }
        }
        Btn("Save this fit", { ed.dialog = Dialog.SaveFit }, Modifier.fillMaxWidth())
        Hint("Once a fit test is right, save its adjustments and use them in your next design.")
    }
    Card("Click wheel and centre button pieces") {
        Check("Print a click-wheel ring", o.wheelPiece) { v -> set { it.copy(wheelPiece = v) } }
        NumberLine("Ring diameter", g.wheelPieceD, 10.0..45.0, enabled = o.wheelPiece, done = ed::commit) { v -> geometry { it.copy(wheelPieceD = v) } }
        NumberLine("Ring hole", g.wheelPieceHoleD, 0.0..40.0, enabled = o.wheelPiece, done = ed::commit) { v -> geometry { it.copy(wheelPieceHoleD = v) } }
        Check("Print a centre-button circle", o.buttonPiece) { v -> set { it.copy(buttonPiece = v) } }
        NumberLine("Circle diameter", g.buttonPieceD, 5.0..30.0, enabled = o.buttonPiece, done = ed::commit) { v -> geometry { it.copy(buttonPieceD = v) } }
        Hint("Each piece has its own layers: use the Click wheel and Centre button tabs in Layers, or tap the piece in the preview.")
    }
    var open by rememberSaveable { mutableStateOf(false) }
    Card("Model geometry (advanced)") {
        Hint("Millimetres, seen from the front, measured from the face's top-left corner.")
        Btn(if (open) "Hide measurements" else "Show measurements", { open = !open }, Modifier.fillMaxWidth())
        if (open) {
            for (sec in GEO_SECTIONS) {
                Text(sec.title, color = Ink.text2, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                for (f in sec.fields) NumberLine(f.label, f.get(g), MM, 3, done = ed::commit) { v -> geometry { f.set(it, v) } }
            }
            Btn("Reset to model values", ed::resetGeometry, Modifier.fillMaxWidth(), enabled = ed.geometryEdited)
        }
    }
}

// ---------------------------------------------------------------- Print

@Composable
fun ColumnScope.PrintPane(ed: Editor, addProject: () -> Unit) {
    val prefs = ed.prefs
    val p = prefs.print
    val doc = ed.doc
    fun set(v: PrintOptions) = ed.updatePrefs(prefs.copy(print = v))
    val capacity = remember(doc.shapes, doc.options.bleed, p.paper, p.cropMarks) { sheetCapacity(doc.shapes, doc.options.bleed, p.paper, p.cropMarks) }
    Card("Sheet") {
        Line("Paper") { Choice(Paper.entries.map { it to it.name }, p.paper, Modifier.width(118.dp), "Paper") { set(p.copy(paper = it)) } }
        Line(if (ed.sheet.isEmpty()) "Copies (up to $capacity fit on a sheet)" else "Copies of this design") {
            NumberBox("Copies", p.copies.toDouble(), Modifier.width(118.dp), "", 0, range = 1.0..12.0, done = {}) { set(p.copy(copies = it.toInt())) }
        }
        Check("Print cut lines", p.guides) { set(p.copy(guides = it)) }
        Line("Cut line colour") { ColorButton("Cut line colour", p.guideColor) { set(p.copy(guideColor = it)) } }
        Check("Crop marks", p.cropMarks) { set(p.copy(cropMarks = it)) }
        Check("Calibration ruler (50 mm / 2 in)", p.ruler) { set(p.copy(ruler = it)) }
        Line("Printer correction: " + if (prefs.sheet.correction == 1.0) "none" else "%.1f%%".format(prefs.sheet.correction * 100)) { Btn("Set", { ed.dialog = Dialog.Bar }) }
        Check("Mirror (reverse-print on transparency film)", p.mirror) { set(p.copy(mirror = it)) }
    }
    val idle = ed.busy == null
    Card("Other designs on this sheet") {
        ed.sheet.forEachIndexed { i, s ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, Modifier.weight(1f), fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                NumberBox("Copies of ${s.name}", s.copies.toDouble(), Modifier.width(104.dp), "", 0, range = 1.0..12.0, done = {}) { ed.sheetCopies(i, it.toInt()) }
                IconBtn(Icons.trash, "Take ${s.name} off the sheet", { ed.offSheet(i) }, tint = Ink.red)
            }
        }
        if (ed.sheet.isNotEmpty()) {
            val designs = ed.designs
            val want = designs.sumOf { it.copies }
            val fits = remember(doc.shapes, doc.options.bleed, p.paper, p.cropMarks, p.copies, ed.sheet) { sheetPlaces(designs, p, true).size }
            if (fits < want) Hint("Only $fits of $want copies fit on ${p.paper}.", Ink.amber) else Hint("All $want copies fit on ${p.paper}.")
        }
        Btn("Add a project", addProject, Modifier.fillMaxWidth(), enabled = idle)
        Hint("Prints saved projects next to this design, to use up the sheet. Each keeps its own shape and fit. The list is for now only: it isn't saved.")
    }
    Card("Export") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Fit-test PDF", { ed.export(ExportKind.Fit) }, Modifier.weight(1f), Icons.scissors, enabled = idle)
            Btn("Print PDF", { ed.export(ExportKind.Pdf) }, Modifier.weight(1f), Icons.print, primary = true, enabled = idle)
        }
        Btn("Print from this phone", { ed.export(ExportKind.Print) }, Modifier.fillMaxWidth(), Icons.print, enabled = idle)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn("Export PNG", { ed.export(ExportKind.Png) }, Modifier.weight(1f), enabled = idle)
            Choice(listOf(300, 600, 1200).map { it to "$it DPI" }, prefs.pngDpi, Modifier.weight(1f), "PNG resolution") { ed.updatePrefs(prefs.copy(pngDpi = it)) }
        }
        Check("Draw the cut lines on the PNG", prefs.pngGuides) { ed.updatePrefs(prefs.copy(pngGuides = it)) }
        Btn("Export SVG cut file", { ed.export(ExportKind.Svg) }, Modifier.fillMaxWidth(), enabled = idle)
        Check("Put the artwork in the SVG", prefs.svgArt) { ed.updatePrefs(prefs.copy(svgArt = it)) }
        Hint("Print the PDF at 100% / Actual size (not \"Fit to page\"). The 50 mm bar on the sheet must measure exactly 50 mm. Cutting machine? The PNG (artwork) and the SVG (cut lines) share the same canvas.")
        Hint("Some printers shrink pages printed from a phone. Measure the bar on a fit test first, and use Printer correction if it's off.")
        Hint("Files are saved to Downloads › Shellcraft. Use Share on the message to send one to a printer app or your computer.")
    }
}
