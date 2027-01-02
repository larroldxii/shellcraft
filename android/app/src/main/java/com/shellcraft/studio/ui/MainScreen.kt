package com.shellcraft.studio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shellcraft.studio.Dialog
import com.shellcraft.studio.Editor
import com.shellcraft.studio.ExportKind
import com.shellcraft.studio.core.*
import com.shellcraft.studio.startPrinting
import kotlin.math.roundToInt

private val TABS = listOf("Design" to Icons.layers, "Fit" to Icons.scissors, "Print" to Icons.print)

@Composable
fun MainScreen(ed: Editor) {
    // Android's own chooser: the photo picker, and every app that has pictures.
    val images = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { ed.addPictures(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(ed::openProject) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> uri?.let { ed.save(it) } }
    val addProject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(ed::addToSheet) }
    val context = LocalContext.current
    LaunchedEffect(ed.toPrint) {
        val job = ed.toPrint ?: return@LaunchedEffect
        ed.toPrint = null
        try { startPrinting(context, job) } catch (e: Exception) { ed.say("Couldn't open the print screen: ${e.message}", error = true) }
    }
    val addImages = { if (ed.busy == null) images.launch("image/*") }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ed.message) {
        val m = ed.message ?: return@LaunchedEffect
        val long = m.error || m.action != null
        val r = snackbar.showSnackbar(m.text, m.actionLabel, m.error, if (long) SnackbarDuration.Long else SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) m.action?.invoke()
        if (ed.message === m) ed.message = null
    }

    val view = remember { ViewState() }
    Box(Modifier.fillMaxSize().background(Ink.bg)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(ed, { ed.guard("opening another project") { open.launch(arrayOf("*/*")) } }, { saveAs.launch(ed.suggestedProjectName) })
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val sideWidth = if (maxWidth >= 760.dp) 380.dp else 320.dp
                if (maxWidth >= 700.dp || maxWidth > maxHeight * 1.3f) Row {
                    Stage(ed, view, addImages, Modifier.weight(1f).fillMaxHeight())
                    Side(ed, addImages, { addProject.launch(arrayOf("*/*")) }, Modifier.width(sideWidth).fillMaxHeight())
                } else Column {
                    // While the keyboard is up, the field being typed in matters more than the preview.
                    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                    Stage(ed, view, addImages, Modifier.fillMaxWidth().weight(if (typing) 0.3f else 0.47f))
                    Side(ed, addImages, { addProject.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().weight(if (typing) 0.7f else 0.53f))
                }
            }
        }
        ed.cutout?.let { CutoutScreen(ed, it) }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) {
            Snackbar(it, containerColor = if (ed.message?.error == true) Color(0xFF5A2320) else Ink.surface2, contentColor = Ink.text, actionColor = Ink.select, dismissActionContentColor = Ink.text)
        }
    }
    Dialogs(ed)
}

@Composable
private fun TopBar(ed: Editor, open: () -> Unit, saveAs: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(Ink.panel).heightIn(min = 54.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text("Shellcraft", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            ed.projectName.ifEmpty { "Untitled" } + if (ed.dirty) " (unsaved)" else "",
            color = Ink.text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    val idle = ed.busy == null
    IconBtn(Icons.undo, "Undo", ed::undo, enabled = ed.canUndo && idle)
    IconBtn(Icons.redo, "Redo", ed::redo, enabled = ed.canRedo && idle)
    Btn("Export PDF", { ed.export(ExportKind.Pdf) }, icon = Icons.print, primary = true, enabled = idle)
    var more by remember { mutableStateOf(false) }
    Box {
        IconBtn(Icons.more, "More", { more = true })
        DropdownMenu(more, { more = false }) {
            @Composable
            fun Item(text: String, enabled: Boolean = idle, act: () -> Unit) = DropdownMenuItem({ Text(text) }, { more = false; act() }, enabled = enabled)
            Item("New project") { ed.guard("starting a new one", ed::newProject) }
            Item("Open project…", act = open)
            Item("Save project") { ed.save() }
            Item("Save project as…", act = saveAs)
            HorizontalDivider()
            Item("Print") { ed.export(ExportKind.Print) }
            Item("Fit-test PDF") { ed.export(ExportKind.Fit) }
            Item("Export PNG") { ed.export(ExportKind.Png) }
            Item("Export SVG cut file") { ed.export(ExportKind.Svg) }
            HorizontalDivider()
            Item("How to make an insert", true) { ed.dialog = Dialog.Help }
            Item("About", true) { ed.dialog = Dialog.About }
        }
    }
}

@Composable
private fun Stage(ed: Editor, view: ViewState, addImages: () -> Unit, modifier: Modifier) = Box(modifier.background(Ink.stage)) {
    Preview(ed, view)
    if (ed.doc.allLayers.isEmpty() && ed.busy == null) Column(
        Modifier.align(Alignment.Center).background(Ink.bg.copy(alpha = 0.88f), RoundedCornerShape(14.dp)).padding(16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally,
    ) {
        Text("Add a picture to start", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Choose pictures", addImages, icon = Icons.image, primary = true)
            Btn("From a link", { ed.dialog = Dialog.Link })
        }
    }
    // Down the side, where the iPod's shape leaves room.
    Column(Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Ink.bg.copy(alpha = 0.8f), RoundedCornerShape(10.dp)), horizontalAlignment = Alignment.CenterHorizontally) {
        LookMenu(ed)
        IconBtn(Icons.plus, "Zoom in", { view.zoomBy(1.25f) })
        Text(
            "${(view.zoom * 100).roundToInt()}%",
            Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = "Fit the iPod in view", role = Role.Button) { view.fit() }.padding(6.dp), fontSize = 12.sp,
        )
        IconBtn(Icons.minus, "Zoom out", { view.zoomBy(1 / 1.25f) })
        IconBtn(
            Icons.move, if (view.moving) "Move the picture again" else "Move the view", { view.moving = !view.moving },
            if (view.moving) Modifier.background(Ink.blue, RoundedCornerShape(10.dp)) else Modifier,
        )
    }
    ed.busy?.let {
        Row(
            Modifier.align(Alignment.TopCenter).padding(12.dp).background(Ink.bg.copy(alpha = 0.92f), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(it, fontSize = 13.5.sp)
        }
    }
}

@Composable
private fun LookMenu(ed: Editor) = Box {
    var open by remember { mutableStateOf(false) }
    val p = ed.prefs
    IconBtn(Icons.ipod, "How the preview looks", { open = true })
    DropdownMenu(open, { open = false }) {
        Column(Modifier.width(270.dp).padding(horizontal = 14.dp)) {
            Line("iPod look") { Choice(listOf("clear" to "Clear shell", "solid" to "Plain"), p.look, Modifier.width(140.dp), "iPod look") { ed.updatePrefs(p.copy(look = it)) } }
            Line("Click wheel") { Choice(listOf("white" to "White", "black" to "Black"), p.wheelColor, Modifier.width(140.dp), "Click wheel colour") { ed.updatePrefs(p.copy(wheelColor = it)) } }
            Check("Screen and click wheel", p.showParts) { ed.updatePrefs(p.copy(showParts = it)) }
            Check("Bleed (dark band)", p.showBleed) { ed.updatePrefs(p.copy(showBleed = it)) }
            Check("Cut lines", p.showGuides) { ed.updatePrefs(p.copy(showGuides = it)) }
            Check("iPod face", p.showFace) { ed.updatePrefs(p.copy(showFace = it)) }
            Check("Snap while dragging", p.snap) { ed.updatePrefs(p.copy(snap = it)) }
        }
    }
}

@Composable
private fun Side(ed: Editor, addImages: () -> Unit, addProject: () -> Unit, modifier: Modifier) = Column(modifier.background(Ink.panel)) {
    val tab = ed.prefs.tab
    Row(Modifier.fillMaxWidth().height(46.dp)) {
        TABS.forEachIndexed { i, (label, icon) ->
            val on = i == tab
            val color = if (on) Ink.text else Ink.text3
            Column(Modifier.weight(1f).fillMaxHeight().selectable(on, role = Role.Tab) { ed.updatePrefs(ed.prefs.copy(tab = i)) }) {
                Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.size(18.dp), color)
                    Text(label, color = color, fontSize = 13.5.sp)
                }
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) Ink.blue else Ink.line))
            }
        }
    }
    val scroll = remember(tab) { androidx.compose.foundation.ScrollState(0) }
    Column(Modifier.weight(1f).verticalScroll(scroll).padding(12.dp), Arrangement.spacedBy(12.dp)) {
        when (tab) {
            0 -> DesignPane(ed, addImages)
            1 -> FitPane(ed)
            else -> PrintPane(ed, addProject)
        }
    }
}

// ---------------------------------------------------------------- dialogs

private val HELP = listOf(
    "Pick your model (iPod classic or iPod Video) in Design, and the insert's shape in Fit.",
    "Add pictures with Add image, or from a web link, or share one here from your gallery or browser. Add words with Add text. Every picture is a layer: reorder, hide, fade or delete it in Layers. The insert, the click wheel and the centre button each have their own layers.",
    "Position the selected picture: drag to move it, use two fingers to zoom and rotate it. It snaps to the edges and the middle (turn that off in the preview menu). To look around when zoomed in, press the button with four arrows, then drag; press it again to go back to moving pictures. The dark band is bleed: it gets printed, then cut away.",
    "AI Cut-Out: select a photo layer, press AI Cut-Out and tap the object you want, or let the AI find the subject. It's added as a sticker with an optional outline. The AI runs on this phone; nothing is uploaded.",
    "Turn on the click-wheel ring and the centre-button circle in Fit to print them too, then give them pictures on their own tabs.",
    "Print a fit test first (Fit-test PDF) on plain paper and check it in the shell.",
    "Export the print PDF and print it at 100% / Actual size, or print from this phone. Check that the 50 mm bar measures 50 mm (if not, use Printer correction in Print), then cut on the coloured lines.",
)

@Composable
private fun Dialogs(ed: Editor) {
    val d = ed.dialog ?: return
    val close = { ed.dialog = null }
    when (d) {
        is Dialog.Unsaved -> AlertDialog(
            close,
            confirmButton = {
                Row {
                    TextButton({ close(); d.then() }) { Text("Don't save") }
                    TextButton({ close(); ed.save(then = d.then) }) { Text("Save") }
                }
            },
            dismissButton = { TextButton(close) { Text("Cancel") } },
            title = { Text("Unsaved changes") },
            text = { Text("Save the changes to ${ed.projectName.ifEmpty { "Untitled" }} before ${d.what}?") },
        )
        is Dialog.Missing -> Notice("Pictures not found", close) {
            Text("These pictures are missing and were skipped:")
            for (n in d.names) Text("• " + n.substringAfterLast('/').substringAfterLast('\\'))
        }
        is Dialog.Rename -> Ask("Rename layer", "Name", ed.doc.layers(ed.now.active).getOrNull(d.index)?.name.orEmpty(), "Rename", close) { ed.rename(d.index, it) }
        is Dialog.Blurry -> AlertDialog(
            close, { TextButton({ close(); d.then() }) { Text("Export anyway") } }, dismissButton = { TextButton(close) { Text("Go back") } },
            title = { Text(if (d.items.size == 1) "This picture will print blurry" else "These pictures will print blurry") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((name, dpi) in d.items.take(6)) Text("• $name: ${dpi.roundToInt()} DPI")
                    if (d.items.size > 6) Text("and ${d.items.size - 6} more")
                    Hint("Aim for 300 DPI. Make the picture smaller on the insert, or use a larger version of it.")
                }
            },
        )
        is Dialog.Broken -> AlertDialog(
            close, { TextButton({ close(); d.then() }) { Text("Export anyway") } }, dismissButton = { TextButton(close) { Text("Go back") } },
            title = { Text("Check the cut lines first") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                    for (p in d.items) Text("• $p")
                    Hint("Cut like this, the insert may not come out right. Change the sizes in Fit.")
                }
            },
        )
        is Dialog.Text -> TextDialog(d.edit, if (d.edit) ed.now.layer?.text ?: TextSpec() else TextSpec(), close) { ed.putText(it, d.edit) }
        Dialog.SaveFit -> Ask("Save this fit", "Name", "", "Save", close, "Keeps the fit adjustments, the panel's edges and the piece sizes, to use in other designs.") { ed.saveFit(it) }
        Dialog.Bar -> BarDialog(ed, close)
        Dialog.Link -> Ask("Add a picture from a link", "Picture or page address", "", "Add", close, "Paste the address of a picture, or of a page with one on it.") { ed.addLink(it) }
        Dialog.Help -> Notice("How to make an insert", close) {
            HELP.forEachIndexed { i, t -> Text("${i + 1}. $t", fontSize = 14.sp, lineHeight = 19.sp) }
            Hint("Cutting machine? Export the PNG (artwork) and the SVG (cut lines); they share the same canvas. Printing on transparency film? Turn on Mirror and put the printed side toward the logic board.")
            Hint("Projects keep every picture inside them, so they still open after the photos move, on the Windows app too. Projects from the earlier Python version open as well.")
        }
        Dialog.About -> Notice("Shellcraft", close) {
            val c = LocalContext.current
            val version = remember { c.packageManager.getPackageInfo(c.packageName, 0).versionName }
            Text("Version $version. Lays out art for a printed insert that sits behind a clear iPod front shell, and prints it at exact 1:1 size.")
            Hint("Screen and wheel positions come from Apple's dimensional drawings. The insert outline is a community size: print a fit test first.")
            Hint("Free and open source under the MIT License: github.com/larroldxii/shellcraft")
        }
    }
}

@Composable
private fun Notice(title: String, close: () -> Unit, body: @Composable () -> Unit) = AlertDialog(
    close, { TextButton(close) { Text("OK") } }, title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(9.dp)) { body() } },
)

@Composable
private fun Ask(title: String, label: String, start: String, ok: String, close: () -> Unit, hint: String = "", done: (String) -> Unit) {
    var text by remember { mutableStateOf(start) }
    AlertDialog(
        close, { TextButton({ close(); done(text) }, enabled = text.isNotBlank()) { Text(ok) } }, dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hint.isNotEmpty()) Hint(hint)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
            }
        },
    )
}

@Composable
private fun BarDialog(ed: Editor, close: () -> Unit) {
    var text by remember { mutableStateOf("50") }
    val corrected = ed.prefs.barMm != BAR_MM
    val mm = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
    AlertDialog(
        close,
        { TextButton({ close(); ed.measuredBar(mm!!) }, enabled = mm != null) { Text("Apply") } },
        dismissButton = {
            Row {
                if (corrected) TextButton({ close(); ed.updatePrefs(ed.prefs.copy(barMm = BAR_MM)) }) { Text("Remove") }
                TextButton(close) { Text("Cancel") }
            }
        },
        title = { Text("Correct the print size") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Measure the 50 mm bar on a sheet you printed at 100% / Actual size${if (corrected) ", with the correction as it is now" else ""}. " +
                        "If it isn't exactly 50 mm, type what it measures and later sheets are scaled to make up for it.", fontSize = 14.sp, lineHeight = 19.sp,
                )
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), label = { Text("The bar measures (mm)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        },
    )
}

@Composable
private fun TextDialog(edit: Boolean, start: TextSpec, close: () -> Unit, done: (TextSpec) -> Unit) {
    var t by remember { mutableStateOf(start) }
    val picture = remember(t) { drawText(t, 600)?.first?.asImageBitmap() }
    AlertDialog(
        close, { TextButton({ close(); done(t) }, enabled = picture != null) { Text(if (edit) "Apply" else "Add") } }, dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text(if (edit) "Edit text" else "Add text") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t.text, { t = t.copy(text = it) }, Modifier.fillMaxWidth(), label = { Text("Your text") }, maxLines = 4)
                Box(Modifier.fillMaxWidth().height(90.dp).background(Color(0xFF4A4E57), RoundedCornerShape(8.dp)).padding(6.dp), Alignment.Center) {
                    if (picture != null) Image(picture, "How the text looks", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
                Line("Font") { Choice(TextFont.entries.map { it to it.label }, t.font, Modifier.width(150.dp), "Font") { t = t.copy(font = it) } }
                Segments(listOf("left" to "Left", "center" to "Centred", "right" to "Right"), t.align) { t = t.copy(align = it) }
                Row {
                    Box(Modifier.weight(1f)) { Check("Bold", t.bold) { t = t.copy(bold = it) } }
                    Box(Modifier.weight(1f)) { Check("Italic", t.italic) { t = t.copy(italic = it) } }
                }
                Line("Text colour") { ColorButton("Text colour", t.color) { t = t.copy(color = it) } }
                Line("Outline colour") { ColorButton("Outline colour", t.outlineColor, t.outline > 0) { t = t.copy(outlineColor = it) } }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Outline", color = Ink.text2, fontSize = 13.5.sp)
                    Slider(t.outline.toFloat(), { t = t.copy(outline = it.roundToInt().toDouble()) }, Modifier.weight(1f).semantics { contentDescription = "Outline thickness" }, valueRange = 0f..20f)
                }
            }
        },
    )
}
