package com.shellcraft.studio

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shellcraft.studio.core.*
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Everything an undo step brings back. */
data class Snapshot(
    val doc: Document,
    val preset: String,
    val active: Piece = Piece.Panel,
    val selected: Map<Piece, Int> = emptyMap(),
) {
    val index get() = selected[active] ?: -1
    val layer get() = doc.layers(active).getOrNull(index)
}

/** A picture ready for the screen: a bitmap (at most 2048 px), a small map of its solid pixels, a thumbnail. */
class ScreenPicture(val width: Int, val height: Int, val bitmap: Bitmap) {
    val picture = Picture(width, height, bitmap)
    private val aw = max(1, (bitmap.width * min(1.0, 256.0 / max(bitmap.width, bitmap.height))).roundToInt())
    private val ah = max(1, (bitmap.height * min(1.0, 256.0 / max(bitmap.width, bitmap.height))).roundToInt())
    private val solid = BooleanArray(aw * ah)
    val thumb: Bitmap

    init {
        val small = shrink(bitmap.copy(Bitmap.Config.ARGB_8888, false), aw, ah)
        val px = IntArray(aw * ah).also { small.getPixels(it, 0, aw, 0, 0, aw, ah) }
        for (i in px.indices) solid[i] = px[i] ushr 24 > 16
        thumb = small
    }

    /** Whether there's something to touch at (x, y) in the picture's own pixels. */
    fun solidAt(x: Double, y: Double): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        return solid[(y * ah / height).toInt() * aw + (x * aw / width).toInt()]
    }
}

class Message(val text: String, val error: Boolean = false, val actionLabel: String? = null, val action: (() -> Unit)? = null)

sealed interface Dialog {
    /** Unsaved changes: [then] goes ahead once they're saved or given up. */
    class Unsaved(val what: String, val then: () -> Unit) : Dialog
    class Missing(val names: List<String>) : Dialog
    class Rename(val index: Int) : Dialog
    /** Pictures that will print blurry: [then] goes ahead anyway. */
    class Blurry(val items: List<Pair<String, Double>>, val then: () -> Unit) : Dialog
    /** A layout that can't be cut properly: [then] goes ahead anyway. */
    class Broken(val items: List<String>, val then: () -> Unit) : Dialog
    /** Add a text layer, or edit the selected one. */
    class Text(val edit: Boolean) : Dialog
    data object SaveFit : Dialog
    data object Bar : Dialog
    data object Link : Dialog
    data object Help : Dialog
    data object About : Dialog
}

enum class ExportKind { Fit, Pdf, Png, Svg, Print }

/** Another project printed on the same sheet. */
data class SheetItem(val name: String, val doc: Document, val copies: Int)

/** The app's state and everything that can be done to it. */
class Editor(private val app: Application) : AndroidViewModel(app) {
    val store = ImageStore(File(app.filesDir, "images"))
    /** The second folder is where the earlier version of this app kept its models. */
    val models = Models(listOf(File(app.filesDir, "models"), File(app.dataDir, "models")))
    val pictures = mutableStateMapOf<String, ScreenPicture>()

    var prefs by mutableStateOf(Prefs.load(app)); private set
    var now by mutableStateOf(blank(prefs.preset)); private set
    val doc get() = now.doc

    private var committed = now
    private var history by mutableStateOf(listOf<Snapshot>())
    private var future by mutableStateOf(listOf<Snapshot>())
    val canUndo by derivedStateOf { history.isNotEmpty() }
    val canRedo by derivedStateOf { future.isNotEmpty() }

    var projectName by mutableStateOf(""); private set
    /** The file Save writes to, once there is one. */
    private var projectUri: Uri? = null
    /** The design as last saved or opened (null: never). */
    private var saved by mutableStateOf<Document?>(now.doc)
    val dirty by derivedStateOf { now.doc != saved }

    var busy by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<Message?>(null)
    var dialog by mutableStateOf<Dialog?>(null)
    var cutout by mutableStateOf<CutoutState?>(null); private set

    /** Other projects on the sheet, for this session only. */
    var sheet by mutableStateOf(listOf<SheetItem>()); private set
    /** A sheet for the activity to hand to Android's print screen. */
    var toPrint by mutableStateOf<PrintJob?>(null)
    private var latest: Job? = null

    private val out = File(app.cacheDir, "out")
    private val autosaveFile = File(app.filesDir, "autosave.json")
    private val autosaveLock = Mutex()
    private var autosaveJob: Job? = null

    init {
        work("Opening…") { restore() }
    }

    private fun blank(preset: String): Snapshot {
        val g = presetNamed(preset) ?: PRESETS[0]
        return Snapshot(Document(g), g.name)
    }

    fun updatePrefs(p: Prefs) {
        prefs = p
        p.save(app)
    }

    fun say(text: String, error: Boolean = false) { message = Message(text, error) }

    /** Run something slow with the busy sign up; anything that goes wrong is shown as "[failed]: why". */
    private fun work(label: String, failed: String = "Something went wrong", block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch {
        busy = label
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            say("$failed: this phone ran out of memory", error = true)
        } catch (e: Exception) {
            say("$failed: ${e.message ?: e.javaClass.simpleName}", error = true)
        } finally {
            busy = null
        }
    }.also { latest = it }

    // ---------------------------------------------------------------- edits and undo

    /** Change the state without recording an undo step yet (a drag or slider in progress). */
    fun update(f: (Snapshot) -> Snapshot) { now = f(now) }
    fun updateDoc(f: (Document) -> Document) = update { it.copy(doc = f(it.doc)) }

    /** Record the state as one undo step, if the design changed since the last one. */
    fun commit() {
        if (now.doc == committed.doc && now.preset == committed.preset) { committed = now; return }
        history = (history + committed).takeLast(200)
        committed = now
        future = emptyList()
        autosave()
    }

    fun change(f: (Document) -> Document) { updateDoc(f); commit() }

    fun undo() {
        commit() // anything changed but not yet recorded becomes its own step first
        val last = history.lastOrNull() ?: return
        history = history.dropLast(1)
        future = future + now
        show(last)
    }

    fun redo() {
        val next = future.lastOrNull() ?: return
        future = future.dropLast(1)
        history = history + now
        show(next)
    }

    private fun show(s: Snapshot) { now = s; committed = s; autosave() }

    private fun reset(s: Snapshot, name: String, uri: Uri?, savedDoc: Document?) {
        now = s
        committed = s
        history = emptyList()
        future = emptyList()
        projectName = name
        projectUri = uri
        saved = savedDoc
        tidyPictures()
        autosave()
    }

    /** Forget the pictures that neither the design nor the rest of the sheet uses. Only when there's no history to undo. */
    private fun tidyPictures() {
        val used = doc.allLayers.map { it.image }.toSet()
        pictures.keys.retainAll(used)
        store.retain(used + sheet.flatMap { it.doc.allLayers }.map { it.image })
    }

    // ---------------------------------------------------------------- layers

    fun activate(p: Piece) = update { it.copy(active = p) }
    fun select(i: Int) = update { it.copy(selected = it.selected + (it.active to i)) }

    private fun updateLayer(i: Int, f: (Layer) -> Layer) = update { s ->
        if (i !in s.doc.layers(s.active).indices) return@update s
        s.copy(doc = s.doc.withLayers(s.active, s.doc.layers(s.active).mapIndexed { j, l -> if (j == i) f(l) else l }))
    }

    fun updateSelected(f: (Layer) -> Layer) = updateLayer(now.index, f)
    fun place(f: (Placement) -> Placement) = updateSelected { it.copy(placement = f(it.placement)) }
    fun toggleVisible(i: Int) { updateLayer(i) { it.copy(visible = !it.visible) }; commit() }
    fun rename(i: Int, name: String) { if (name.isNotBlank()) { updateLayer(i) { it.copy(name = name.trim()) }; commit() } }

    /** Change the active piece's stack; [f] gets it with the selected index, and returns the new stack and index. */
    private fun restack(f: (MutableList<Layer>, Int) -> Int) {
        val i = now.index
        val list = doc.layers(now.active).toMutableList()
        if (i !in list.indices) return
        val sel = f(list, i)
        update { it.copy(doc = it.doc.withLayers(it.active, list), selected = it.selected + (it.active to sel)) }
        commit()
    }

    fun deleteLayer() {
        val name = now.layer?.name ?: return
        restack { l, i -> l.removeAt(i); min(i, l.size - 1) }
        message = Message("Deleted $name.", actionLabel = "Undo", action = ::undo)
    }

    fun duplicateLayer() = restack { l, i ->
        val c = l[i]
        l.add(i + 1, c.copy(name = "${c.name} copy", placement = c.placement.copy(cx = c.placement.cx + 2, cy = c.placement.cy + 2)))
        i + 1
    }

    fun moveLayer(step: Int) = restack { l, i ->
        val j = i + step
        if (j !in l.indices) i else { l.add(j, l.removeAt(i)); j }
    }

    fun fill(cover: Boolean) {
        val img = now.layer?.let { store[it.image] } ?: return
        place { fitPlacement(img.width, img.height, it, doc.pieceArea(now.active), cover) }
        commit()
    }

    fun centre() { val a = doc.pieceArea(now.active); place { it.copy(cx = a.cx, cy = a.cy) }; commit() }
    fun rotate90() { place { it.copy(rotation = normalizeAngle(Math.round(it.rotation / 90) * 90.0 + 90)) }; commit() }
    fun flip(horizontal: Boolean) { place { if (horizontal) it.copy(flipH = !it.flipH) else it.copy(flipV = !it.flipV) }; commit() }

    /** Prepare a stored picture for the screen. */
    private suspend fun loadPicture(img: StoredImage) {
        if (img.id in pictures) return
        pictures[img.id] = withContext(Dispatchers.Default) {
            val k = min(1.0, 2048.0 / max(img.width, img.height))
            ScreenPicture(img.width, img.height, img.decode(max(1, (img.width * k).roundToInt()), max(1, (img.height * k).roundToInt())))
        }
    }

    /** Add a stored picture as the new top layer of piece [p]: its first picture fills it, later ones are stickers. */
    private suspend fun addLayer(img: StoredImage, p: Piece) {
        loadPicture(img)
        update { s ->
            val o = s.doc.options
            val d = s.doc.copy(options = o.copy(wheelPiece = o.wheelPiece || p == Piece.Wheel, buttonPiece = o.buttonPiece || p == Piece.Button))
            val box = d.pieceArea(p)
            val stack = d.layers(p)
            val pl = if (stack.isEmpty()) fitPlacement(img.width, img.height, Placement(), box, cover = true) else stickerPlacement(img.width, img.height, box)
            s.copy(doc = d.withLayers(p, stack + Layer(img.name.ifBlank { "Picture" }, img.id, pl)), active = p, selected = s.selected + (p to stack.size))
        }
    }

    fun addPictures(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val p = now.active
        work("Adding pictures…", "Couldn't add the pictures") {
            val added = ArrayList<String>()
            val errors = ArrayList<String>()
            for (uri in uris) {
                val file = displayName(app, uri) ?: "Picture"
                try {
                    val img = withContext(Dispatchers.IO) {
                        val f = store.incoming()
                        try {
                            (app.contentResolver.openInputStream(uri) ?: throw IOException("the file can't be read")).use { src -> f.outputStream().use { src.copyTo(it) } }
                        } catch (e: Exception) { f.delete(); throw e }
                        store.add(f, file.substringBeforeLast('.').ifBlank { "Picture" })
                    }
                    addLayer(img, p)
                    added += img.name
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "Couldn't open $file: ${e.message}"
                }
            }
            commit()
            if (errors.isNotEmpty()) say(errors.joinToString("\n"), error = true)
            else say("Added ${added.singleOrNull() ?: "${added.size} pictures"} to the ${p.label.lowercase()}.")
        }
    }

    /** Pictures or a link sent from another app's Share menu. They wait until the last design is back. */
    fun receive(uris: List<Uri>, text: String?) {
        // Only what another app offers through a provider: never a path into this app's own files.
        val pictures = uris.filter { it.scheme == "content" }
        val link = text?.let { Regex("https?://\\S+").find(it)?.value }
        if (pictures.isEmpty() && link == null) return say("There's no picture or link in what was shared.", error = true)
        viewModelScope.launch {
            latest?.join()
            if (cutout != null) return@launch say("Finish or cancel the cut-out first, then share it again.", error = true)
            if (pictures.isNotEmpty()) addPictures(pictures) else addLink(link!!)
        }
    }

    /** Add [spec] as a text layer, or make it the selected text layer's new wording and look. */
    fun putText(spec: TextSpec, edit: Boolean) {
        val p = now.active
        val old = now.layer?.takeIf { edit && it.text != null }
        val i = now.index
        if (edit && old == null) return
        work(if (edit) "Changing the text…" else "Adding the text…", "Couldn't draw the text") {
            val (img, made) = withContext(Dispatchers.Default) {
                val (bmp, made) = drawText(spec) ?: throw IOException("there's nothing to see in it")
                val f = store.incoming()
                f.outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                store.add(f, spec.name) to made
            }
            if (old == null) {
                addLayer(img, p)
                val box = doc.pieceArea(p)
                updateSelected { it.copy(placement = stickerPlacement(img.width, img.height, box, if (p == Piece.Panel) 0.7 else 0.5), text = made) }
            } else {
                loadPicture(img)
                val was = old.text!!
                updateLayer(i) { l ->
                    if (l.image != old.image) return@updateLayer l
                    // Its middle stays put and its letters keep their size.
                    val k = if (was.px > 0) was.px / made.px else 1.0
                    l.copy(name = if (l.name == was.name) made.name else l.name, image = img.id, placement = l.placement.copy(scale = l.placement.scale * k), text = made)
                }
            }
            commit()
        }
    }

    fun addLink(link: String) {
        val p = now.active
        work("Downloading the picture…", "Couldn't add that link") {
            val img = withContext(Dispatchers.IO) { fetchPicture(link).let { store.add(it.bytes, it.name, it.source) } }
            addLayer(img, p)
            commit()
            say("Added ${img.name} to the ${p.label.lowercase()}.")
        }
    }

    // ---------------------------------------------------------------- shape

    /** Whether the bottom picture of [p] exactly fills its piece. */
    private fun fills(d: Document, p: Piece): Boolean {
        val bottom = d.layers(p).firstOrNull() ?: return false
        val img = store[bottom.image] ?: return false
        val pl = bottom.placement
        val was = fitPlacement(img.width, img.height, pl, d.pieceArea(p), cover = true)
        return abs(was.scale - pl.scale) < 1e-6 * was.scale && abs(was.cx - pl.cx) < 1e-3 && abs(was.cy - pl.cy) < 1e-3
    }

    /**
     * Change the shape or its sizes, without an undo step yet. A piece's bottom picture that filled the old shape fills
     * the new one too. "Old" is the last undo step, so passing through an impossible size while typing loses nothing.
     */
    fun reshape(f: (Document) -> Document) = updateDoc { d ->
        Piece.entries.fold(f(d)) { n, p ->
            val before = committed.doc.layers(p).firstOrNull()
            val bottom = d.layers(p).firstOrNull()
            val img = bottom?.let { store[it.image] }
            val area = n.pieceArea(p)
            if (img == null || before?.image != bottom.image || area.w <= 0 || area.h <= 0) return@fold n
            if (!fills(d, p) && !(bottom.placement == before.placement && fills(committed.doc, p))) return@fold n
            val again = bottom.copy(placement = fitPlacement(img.width, img.height, bottom.placement, area, cover = true))
            n.withLayers(p, listOf(again) + n.layers(p).drop(1))
        }
    }

    fun changeShape(f: (Document) -> Document) { reshape(f); commit() }

    fun saveFit(name: String) {
        val n = name.trim().take(60)
        if (n.isEmpty()) return
        updatePrefs(prefs.copy(fits = (prefs.fits.filter { it.name != n } + Fit.of(n, doc)).sortedBy { it.name.lowercase() }))
        say("Saved the fit “$n”.")
    }

    fun useFit(f: Fit) {
        changeShape(f::use)
        message = Message("Using the fit “${f.name}”.", actionLabel = "Undo", action = ::undo)
    }

    fun deleteFit(f: Fit) {
        val before = prefs.fits
        updatePrefs(prefs.copy(fits = before - f))
        message = Message("Deleted the fit “${f.name}”.", actionLabel = "Undo", action = { updatePrefs(prefs.copy(fits = before)) })
    }

    val geometryEdited get() = doc.geometry.editedFrom(presetNamed(now.preset) ?: PRESETS[0])

    fun setModel(name: String) {
        val edited = geometryEdited
        update { it.copy(preset = name) }
        changeShape { it.copy(geometry = presetNamed(name) ?: PRESETS[0]) }
        updatePrefs(prefs.copy(preset = name))
        if (edited) message = Message("Measurements reset to the new model's values.", actionLabel = "Undo", action = ::undo)
    }

    fun resetGeometry() = changeShape { it.copy(geometry = presetNamed(now.preset) ?: PRESETS[0]) }

    // ---------------------------------------------------------------- AI cut-out

    fun openCutout() {
        val l = now.layer ?: return
        val img = store[l.image] ?: return
        commit()
        cutout = CutoutState(viewModelScope, models, img, l.name)
    }

    fun closeCutout() {
        cutout?.close()
        cutout = null
    }

    /** Add the finished sticker as a new layer just above the original, exactly where it was in the photo. */
    fun finishCutout(hideOriginal: Boolean) {
        val c = cutout ?: return
        c.finish { made ->
            val src = now.layer?.takeIf { it.image == c.image.id }
            if (src != null) {
                val name = "${src.name} cut-out"
                val img = withContext(Dispatchers.IO) {
                    val f = store.incoming()
                    f.outputStream().buffered().use { made.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    store.add(f, name)
                }
                loadPicture(img)
                val pl = src.placement
                val k = c.workScale
                // Where the sticker's centre was in the picture (pixels from its centre), then on the iPod.
                val at = pl.transform().apply((made.x + img.width / 2.0) / k - c.image.width / 2.0, (made.y + img.height / 2.0) / k - c.image.height / 2.0)
                val sticker = Layer(name, img.id, pl.copy(cx = at.x, cy = at.y, scale = pl.scale / k), adjust = src.adjust)
                restack { l, i ->
                    if (hideOriginal) l[i] = l[i].copy(visible = false)
                    l.add(i + 1, sticker)
                    i + 1
                }
                message = Message("Cut-out added as a new layer.", actionLabel = "Undo", action = ::undo)
            }
            closeCutout()
        }
    }

    // ---------------------------------------------------------------- files

    private fun baseName(): String =
        (projectName.substringBeforeLast('.').ifEmpty { doc.allLayers.firstOrNull()?.name ?: "shellcraft" }).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(80)

    val suggestedProjectName get() = "${baseName()}.shellcraft"

    private fun extras() = Extras(now.preset, now.selected, now.active, prefs.look, prefs.wheelColor, prefs.print, prefs.pngDpi, prefs.svgArt)

    /** Set the printer's correction from what the 50 mm bar on its last sheet measured. */
    fun measuredBar(mm: Double) {
        // The sheet measured already had the present correction in it.
        val bar = prefs.barMm * mm / BAR_MM
        if (bar !in 45.0..55.0) return say("That's too far from 50 mm to be the printer. Check that \"Fit to page\" is off and print the sheet again.", error = true)
        updatePrefs(prefs.copy(barMm = bar))
    }

    /** Every design on the sheet, this one first. */
    val designs get() = listOf(SheetDesign(doc, prefs.print.copies)) + sheet.map { SheetDesign(it.doc, it.copies) }

    fun addToSheet(uri: Uri) = work("Opening…", "Couldn't add that project") {
        val name = displayName(app, uri) ?: "Project"
        val loaded = withContext(Dispatchers.IO) {
            (app.contentResolver.openInputStream(uri) ?: throw IOException("the file can't be read")).use { loadProject(it, store) }
        }
        sheet = sheet + SheetItem(name.substringBeforeLast('.'), loaded.doc, 1)
        if (loaded.missing.isNotEmpty()) say("$name has pictures that can't be found: they won't be printed.", error = true)
    }

    fun sheetCopies(i: Int, n: Int) { sheet = sheet.mapIndexed { j, s -> if (j == i) s.copy(copies = n.coerceIn(1, 12)) else s } }
    fun offSheet(i: Int) { sheet = sheet.filterIndexed { j, _ -> j != i } }

    fun export(kind: ExportKind, evenBlurry: Boolean = false, evenBroken: Boolean = false) {
        val art = kind == ExportKind.Pdf || kind == ExportKind.Png || kind == ExportKind.Print
        if (art && !doc.hasContent) {
            return say("Nothing to print yet: add a picture or choose a solid background first.", error = true)
        }
        if (!evenBroken) {
            val others = if (kind == ExportKind.Pdf || kind == ExportKind.Print) sheet.flatMap { s -> s.doc.shapes.problems().map { "${s.name}: $it" } } else emptyList()
            val items = doc.shapes.problems() + others
            if (items.isNotEmpty()) { dialog = Dialog.Broken(items) { export(kind, evenBlurry, evenBroken = true) }; return }
        }
        if (!evenBlurry && (art || kind == ExportKind.Svg && prefs.svgArt)) {
            // Say so before ink is spent on it.
            val others = if (kind == ExportKind.Pdf || kind == ExportKind.Print) sheet.flatMap { s -> s.doc.blurry.map { "${it.first} (${s.name})" to it.second } } else emptyList()
            val items = doc.blurry + others
            if (items.isNotEmpty()) { dialog = Dialog.Blurry(items) { export(kind, evenBlurry = true, evenBroken = true) }; return }
        }
        val d = doc
        val po = prefs.sheet
        val all = if (kind == ExportKind.Fit) designs.take(1) else designs // the fit test is about this design's cut lines
        val dpi = prefs.pngDpi
        val (suffix, mime) = when (kind) {
            ExportKind.Fit -> "-fit-test.pdf" to "application/pdf"
            ExportKind.Pdf, ExportKind.Print -> "-print.pdf" to "application/pdf"
            ExportKind.Png -> "-${dpi}dpi.png" to "image/png"
            ExportKind.Svg -> "-cut.svg" to "image/svg+xml"
        }
        if (kind == ExportKind.Print) { print(all, po); return }
        val file = File(out, baseName() + suffix)
        work(if (kind == ExportKind.Fit) "Making the fit test…" else "Exporting…", "Export failed") {
            val text = withContext(Dispatchers.Default) {
                out.mkdirs()
                val note = file.outputStream().buffered().use { o ->
                    when (kind) {
                        ExportKind.Png -> exportPng(d, store, dpi.toDouble(), if (prefs.pngGuides) parseColor(po.guideColor) else null, po.mirror, o)
                            .let { (w, h) -> "$w × $h px at $dpi DPI" }
                        ExportKind.Svg -> "".also { exportSvg(d, store, prefs.svgArt && d.hasContent, po.mirror, po.guideColor, 300.0, File(out, "art.tmp"), o) }
                        else -> {
                            val n = exportSheet(all, store, po, kind == ExportKind.Pdf, o)
                            (if (n == 1) "1 copy" else "$n copies") + if (n < all.sumOf { it.copies }) ", only $n fit on ${po.paper}" else ""
                        }
                    }
                }
                publish(app, file, file.name, mime, replace = true).shown + if (note.isEmpty()) "." else " ($note)."
            }
            message = Message(text, actionLabel = "Share", action = { share(file, mime) })
        }
    }

    /** Make the sheet and open Android's print screen with it. */
    private fun print(all: List<SheetDesign>, po: PrintOptions) = work("Preparing the sheet…", "Couldn't print") {
        val name = "${baseName()}-print"
        val file = withContext(Dispatchers.Default) {
            val dir = File(out, "printing").apply { mkdirs() }
            // Each has its own file, which goes once the printer has it. Tidy up after any that never got there.
            dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 3600_000L }?.forEach { it.delete() }
            File.createTempFile("sheet", ".pdf", dir).also { f -> f.outputStream().buffered().use { exportSheet(all, store, po, true, it) } }
        }
        toPrint = PrintJob(file, name, po.paper)
    }

    private fun share(file: File, mime: String) {
        try {
            app.startActivity(shareIntent(app, file, mime).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            say("Couldn't share ${file.name}: ${e.message}", error = true)
        }
    }

    /** Save the project: to [to] (Save as), else over the file it came from, else as a new file in Downloads. */
    fun save(to: Uri? = null, then: () -> Unit = {}) {
        commit()
        val d = doc
        val ex = extras()
        val target = to ?: projectUri
        work("Saving…", "Save failed") {
            var text = ""
            withContext(Dispatchers.IO) {
                out.mkdirs()
                val file = File(out, suggestedProjectName) // whole, before the real file is touched
                file.outputStream().buffered().use { saveProject(d, store, ex, it) }
                val direct = target != null && try {
                    writeTo(app, file, target)
                    true
                } catch (e: Exception) {
                    if (to != null) throw e
                    false // the file it came from is gone or read-only: make a new one
                }
                if (direct) {
                    keepAccess(target!!)
                    projectUri = target
                    projectName = displayName(app, target) ?: file.name
                    text = "Saved $projectName."
                } else {
                    val p = publish(app, file, file.name, "application/octet-stream", replace = false)
                    projectUri = p.uri
                    projectName = p.name
                    text = "${p.shown}."
                }
                file.delete()
            }
            saved = d
            autosave()
            say(text)
            then()
        }
    }

    /** Keep being allowed to write a picked file after the app restarts. */
    private fun keepAccess(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { app.contentResolver.takePersistableUriPermission(uri, flags) }
    }

    /** Go ahead with [then], first asking about unsaved changes if there are any. */
    fun guard(what: String, then: () -> Unit) {
        if (dirty) dialog = Dialog.Unsaved(what, then) else then()
    }

    fun newProject() = reset(blank(now.preset), "", null, blank(now.preset).doc)

    fun openProject(uri: Uri) = work("Opening…", "Couldn't open the project") {
        val name = displayName(app, uri) ?: "Project"
        val loaded = withContext(Dispatchers.IO) {
            (app.contentResolver.openInputStream(uri) ?: throw IOException("the file can't be read")).use { loadProject(it, store) }
        }
        keepAccess(uri)
        open(loaded, name, uri)
    }

    private suspend fun open(l: Loaded, name: String, uri: Uri?) {
        for (id in l.doc.allLayers.map { it.image }.distinct()) store[id]?.let { loadPicture(it) }
        val ex = l.extras
        val look = ex["preview"].obj()
        // The paper, copies and other print settings in the file stay there: this phone keeps its own.
        updatePrefs(prefs.copy(
            look = look.str("look").takeIf { it == "clear" || it == "solid" } ?: prefs.look,
            wheelColor = look.str("wheel_color").takeIf { it == "white" || it == "black" } ?: prefs.wheelColor,
        ))
        // Saving an old Python project over itself would lose the pictures it kept by path.
        val target = uri.takeIf { l.missing.isEmpty() && name.endsWith(".shellcraft", ignoreCase = true) }
        reset(snapshot(l.doc, ex), name, target, l.doc)
        if (l.missing.isNotEmpty()) dialog = Dialog.Missing(l.missing)
    }

    private fun snapshot(doc: Document, ex: Map<String, Any?>): Snapshot {
        val preset = presetNamed(ex.str("preset")) ?: presetNamed(doc.geometry.name) ?: PRESETS[0]
        val sel = ex["selected"].obj()
        return Snapshot(doc, preset.name, Piece.of(ex["active"] as? String) ?: Piece.Panel, Piece.entries.associateWith { p ->
            val last = doc.layers(p).size - 1
            min(sel.int(p.key, last), last)
        })
    }

    // ---------------------------------------------------------------- picking up where you left off

    /** Keep the design across the app being closed by Android, saved or not. The pictures are files already. */
    private fun autosave() {
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(300)
            try {
                writeAutosave()
            } catch (e: IOException) { // the phone is full, most likely
                say("Couldn't keep a copy of the design in case the app closes: ${e.message}", error = true)
            }
        }
    }

    suspend fun writeAutosave() {
        val s = now
        val data = extras().toJson() + s.doc.toJson() + mapOf(
            "names" to s.doc.allLayers.mapNotNull { store[it.image] }.associate { it.id to mapOf("name" to it.name, "path" to it.path) },
            "project" to mapOf("name" to projectName, "uri" to projectUri?.toString(), "dirty" to dirty),
        )
        withContext(Dispatchers.IO) {
            autosaveLock.withLock {
                val tmp = File(autosaveFile.path + ".part")
                tmp.outputStream().buffered().use { JsonWriter(it).write(data) }
                if (!tmp.renameTo(autosaveFile)) throw IOException("the file can't be replaced")
            }
        }
    }

    private suspend fun restore() {
        val data = withContext(Dispatchers.IO) {
            if (autosaveFile.isFile) runCatching { autosaveFile.inputStream().use { JsonReader(it).read() }.obj() }.getOrNull() else null
        } ?: return
        val names = data["names"].obj()
        val stacks = withContext(Dispatchers.IO) {
            for ((id, v) in names) store.restore(id, v.obj().str("name"), v.obj().str("path"))
            Piece.entries.associateWith { p -> data["stacks"].obj()[p.key].list().map { it.obj() }.filter { store[it.str("image")] != null }.map { layerFromJson(it, it.str("image")) } }
        }
        val d = runCatching { documentFromJson(data, stacks) }.getOrNull() ?: return
        for (id in names.keys) store[id]?.let { loadPicture(it) }
        val project = data["project"].obj()
        reset(snapshot(d, data), project.str("name"), (project["uri"] as? String)?.let(Uri::parse), d.takeIf { !project.bool("dirty", false) })
    }

    override fun onCleared() { closeCutout() }
}
