package com.shellcraft.studio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelProvider
import com.shellcraft.studio.core.*
import com.shellcraft.studio.ui.pinch
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The real screens, driven by touch. Pictures of them go to app/build/test-output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h851dp-xhdpi")
class ScreenTest {
    /** androidx keeps the first test's Application for the whole run; every test here has its own. */
    @get:Rule(order = 0) val fresh = TestRule { test, _ ->
        object : Statement() {
            override fun evaluate() {
                ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)
                test.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val ed get() = ViewModelProvider(rule.activity)[Editor::class.java]

    /** Uri.fromFile takes a Windows path for one long file name. */
    private fun uriOf(f: File) = Uri.parse(f.toURI().toString())

    private fun wait(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        do {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        } while (!done() && System.currentTimeMillis() < end)
        assertTrue("still waiting: $what", done())
    }

    /**
     * Take a picture of a dialog with a text field, then close it. Under Robolectric such a dialog never counts as
     * idle, so the clock is stopped meanwhile and the tests call what its button calls.
     */
    private fun shootDialog(name: String, d: Dialog) {
        rule.mainClock.autoAdvance = false
        fun frames(n: Int) = repeat(n) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeByFrame(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)) }
        rule.runOnUiThread { ed.dialog = d }
        val end = System.currentTimeMillis() + 10_000
        while (ShadowDialog.getLatestDialog()?.isShowing != true && System.currentTimeMillis() < end) { Thread.sleep(5); frames(1) }
        frames(30)
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)); ed.dialog = null }
        File(OUT, "dialog-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        frames(30)
        rule.mainClock.autoAdvance = true
    }

    private fun settle() = wait("${ed.busy}") { ed.busy == null }

    private fun shoot(name: String) {
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        File(OUT, "screen-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Open a reference design, saved the way this app saves. */
    private fun open(name: String) {
        settle()
        val store = tempStore()
        val l = openReference(name, store)
        val file = File(OUT, "screen-$name.shellcraft")
        file.outputStream().use { saveProject(l.doc, store, Extras(l.doc.geometry.name, emptyMap(), Piece.Panel, "clear", "white", PrintOptions(), 600, true), it) }
        rule.runOnUiThread { ed.openProject(uriOf(file)) }
        settle()
        assertTrue(ed.message?.text.orEmpty(), ed.doc.allLayers.isNotEmpty())
    }

    @Test fun startsEmpty() {
        settle()
        rule.onNodeWithText("Add a picture to start").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        shoot("empty")
    }

    @Test fun picturesAddAsLayers() {
        settle()
        rule.runOnUiThread { ed.addPictures(listOf(uriOf(File(REF, "photo.jpg")), uriOf(File(REF, "sticker.png")))) }
        settle()
        val layers = ed.doc.layers(Piece.Panel)
        assertEquals(listOf("photo", "sticker"), layers.map { it.name })
        val area = ed.doc.pieceArea(Piece.Panel)
        assertEquals(area.cx, layers[0].placement.cx, 1e-9)
        shoot("design")

        // One undo step for the lot, and back.
        rule.onNodeWithContentDescription("Undo").performClick()
        assertTrue(ed.doc.allLayers.isEmpty())
        rule.onNodeWithContentDescription("Redo").performClick()
        assertEquals(2, ed.doc.allLayers.size)

        // A file that isn't a picture says so and adds nothing.
        rule.runOnUiThread { ed.addPictures(listOf(uriOf(File(REF, "shapes.json")))) }
        settle()
        assertEquals(2, ed.doc.allLayers.size)

        // Drag moves the selected picture: one undo step.
        val before = ed.now.layer!!.placement
        val stage = rule.onNodeWithContentDescription("Preview of the insert")
        stage.performTouchInput { swipe(center, center + androidx.compose.ui.geometry.Offset(120f, 60f), 200) }
        val after = ed.now.layer!!.placement
        assertTrue("moved right and down: $before $after", after.cx > before.cx + 1 && after.cy > before.cy + 0.5)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(before, ed.now.layer!!.placement)

        // Numbers apply as they're typed and are one step when done.
        rule.onNodeWithContentDescription("Width").performScrollTo().performTextReplacement("30,5")
        assertEquals(30.5, ed.now.layer!!.placement.scale * ed.store[ed.now.layer!!.image]!!.width, 1e-9)
        rule.onNodeWithContentDescription("Width").performImeAction()
        shoot("position")
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(before, ed.now.layer!!.placement)

        rule.onNodeWithContentDescription("Delete layer").performScrollTo().performClick()
        assertEquals(1, ed.doc.allLayers.size)
        rule.onNodeWithContentDescription("Hide photo").performScrollTo().performClick()
        assertFalse(ed.now.layer!!.visible)
    }

    @Test fun everyTabAndDialog() {
        open("B")
        shoot("project-B")
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 1)) }
        shoot("fit")
        rule.onNodeWithText("Show measurements").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Bleed").performScrollTo().performTextReplacement("9")
        assertEquals("the limit, not what was there before", 5.0, ed.doc.options.bleed, 0.0)
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 2)) }
        shoot("print")
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("How to make an insert").performClick()
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithContentDescription("How the preview looks").performClick()
        rule.onNodeWithText("Bleed (dark band)").performClick()
        assertFalse(ed.prefs.showBleed)
    }

    @Test @Config(qualifiers = "w900dp-h500dp-land-xhdpi") fun sideways() {
        open("C")
        shoot("landscape")
    }

    @Test fun cutOutOpensAndCloses() {
        settle()
        rule.runOnUiThread { ed.addPictures(listOf(uriOf(File(REF, "photo.jpg")))) }
        settle()
        rule.runOnUiThread { ed.message = null } // it lies over the buttons for a moment
        rule.onNodeWithText("AI Cut-Out").performScrollTo().performClick()
        val c = ed.cutout!!
        wait("the picture (${c.error})") { c.preview != null && c.busy == null || c.error != null }
        assertEquals(null, c.error)
        rule.onNodeWithContentDescription("The picture. Tap what you want to keep.").performTouchInput { click(center) }
        rule.onNodeWithText("Download the AI model?").assertIsDisplayed()
        rule.onNodeWithText("Not now").performClick()
        shoot("cutout")
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(null, ed.cutout)
    }

    @Test fun designComesBackAfterAndroidClosesTheApp() {
        open("A")
        rule.runOnUiThread { ed.change { it.copy(background = "#123456") } }
        val doc = ed.doc
        runBlocking { ed.writeAutosave() }
        val again = Editor(ed.getApplication())
        wait("the design") { again.busy == null }
        assertEquals(doc, again.doc)
        assertTrue(again.dirty)
        assertEquals("screen-A.shellcraft", again.projectName)
    }

    @Test fun textLayers() {
        settle()
        shootDialog("text", Dialog.Text(edit = false))
        rule.runOnUiThread { ed.putText(TextSpec("My iPod"), edit = false) }
        settle()
        val l = ed.now.layer!!
        assertEquals("My iPod", l.text!!.text)
        rule.runOnUiThread { ed.message = null }
        shoot("text")
        rule.onNodeWithText("Edit text").performScrollTo().assertIsDisplayed()
        shootDialog("text-edit", Dialog.Text(edit = true))
        rule.runOnUiThread { ed.putText(ed.now.layer!!.text!!.copy(text = "A longer title"), edit = true) }
        settle()
        val e = ed.now.layer!!
        assertEquals("A longer title", e.name)
        assertEquals(l.placement.cx, e.placement.cx, 0.0)
        assertEquals("letters keep their size", l.placement.scale * l.text.px, e.placement.scale * e.text!!.px, 1e-9)
        rule.onNodeWithText("Black and white").performScrollTo().performClick()
        assertEquals(-100.0, ed.now.layer!!.adjust.saturation, 0.0)
        shoot("adjust")
        rule.runOnUiThread { ed.undo(); ed.undo() }
        assertEquals(l, ed.now.layer)
    }

    @Test fun sharedFromOtherApps() {
        settle()
        val uri = Uri.parse("content://gallery/photo")
        shadowOf(rule.activity.contentResolver).registerInputStreamSupplier(uri) { File(REF, "photo.jpg").inputStream() }
        rule.runOnUiThread {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .callActivityOnNewIntent(rule.activity, Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uri))
        }
        wait("the shared picture (${ed.message?.text})") { ed.doc.allLayers.size == 1 }
        settle()
        // This app's own files can't be named from outside.
        rule.runOnUiThread { ed.receive(listOf(uriOf(File(REF, "photo.jpg"))), null) }
        settle()
        assertTrue(ed.message!!.error)
        assertEquals(1, ed.doc.allLayers.size)
    }

    @Test fun blurryWarningThenPrinting() {
        open("C")
        rule.runOnUiThread { ed.change { d -> d.withLayers(Piece.Panel, d.layers(Piece.Panel).map { it.copy(placement = it.placement.copy(scale = 0.5)) }) } }
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 2)); ed.message = null; ed.addToSheet(uriOf(File(OUT, "screen-C.shellcraft"))) }
        settle()
        assertEquals(1, ed.sheet.size)
        shootDialog("bar", Dialog.Bar)
        rule.runOnUiThread { ed.measuredBar(49.0) }
        rule.onNodeWithText("Printer correction: 102.0%").performScrollTo().assertIsDisplayed()
        assertEquals(49.0, ed.prefs.barMm, 1e-9)
        rule.onNodeWithText("Add a project").performScrollTo()
        shoot("sheet")
        rule.onNodeWithText("Print from this phone").performScrollTo().performClick()
        assertTrue(ed.dialog is Dialog.Blurry)
        rule.onNodeWithText("Go back").performClick()
        assertEquals(null, ed.toPrint)
        rule.runOnUiThread { ed.message = null; ed.export(ExportKind.Print, evenBlurry = true) }
        val dir = File(rule.activity.cacheDir, "out/printing")
        wait("the print screen (${ed.message?.text})") { ed.busy == null && ed.toPrint == null && !dir.list().isNullOrEmpty() }
        assertEquals("nothing went wrong", null, ed.message)
        val sheet = dir.listFiles()!!.single()
        sheet.copyTo(File(OUT, "printed.pdf"), overwrite = true)
        assertEquals("%PDF", sheet.readText(Charsets.ISO_8859_1).take(4))
    }

    @Test fun savedFits() {
        settle()
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 1)); ed.change { it.copy(options = it.options.copy(outlineInset = 0.4)) } }
        rule.runOnUiThread { ed.saveFit(" Clear shell ") }
        assertEquals("Clear shell", ed.prefs.fits.single().name)
        assertEquals("they last", ed.prefs.fits, Prefs.load(rule.activity).fits)
        rule.runOnUiThread { ed.message = null; ed.change { it.copy(options = it.options.copy(outlineInset = 0.0)) } }
        rule.onNodeWithText("Use").performScrollTo().performClick()
        assertEquals(0.4, ed.doc.options.outlineInset, 0.0)
        shoot("fits")
    }

    @Test fun fillingPicturesFollowTheShape() {
        settle()
        rule.runOnUiThread { ed.addPictures(listOf(uriOf(File(REF, "photo.jpg")))) }
        settle()
        val photo = ed.store[ed.now.layer!!.image]!!
        fun fills() = ed.doc.layers(Piece.Panel)[0].placement.let { assertEquals(fitPlacement(photo.width, photo.height, it, ed.doc.pieceArea(Piece.Panel), cover = true), it) }
        val before = ed.doc
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 1)) }
        rule.onNodeWithContentDescription("Bleed").performScrollTo().performTextReplacement("3")
        fills()
        rule.onNodeWithContentDescription("Bleed").performImeAction()
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals("one undo step", before, ed.doc)
        // Typing passes through sizes that leave no panel at all.
        rule.runOnUiThread { ed.changeShape { it.copy(options = it.options.copy(coverage = Coverage.Lower)) } }
        rule.onNodeWithContentDescription("Frame bottom edge").performScrollTo().performTextReplacement("9")
        rule.onNodeWithContentDescription("Frame bottom edge").performTextReplacement("98")
        rule.onNodeWithContentDescription("Frame bottom edge").performImeAction()
        assertEquals(98.0, ed.doc.geometry.lowerBottom, 0.0)
        fills()
        // One that was placed by hand stays where it was put.
        rule.runOnUiThread { ed.place { it.copy(cx = it.cx + 3) }; ed.commit() }
        val placed = ed.now.layer!!.placement
        rule.onNodeWithContentDescription("Bleed").performScrollTo().performTextReplacement("2")
        assertEquals(placed, ed.now.layer!!.placement)
    }

    @Test fun badLayoutsAndLimits() {
        open("A")
        rule.runOnUiThread { ed.message = null; ed.change { it.copy(options = it.options.copy(outlineInset = 4.9, coverage = Coverage.Full)) } }
        rule.runOnUiThread { ed.export(ExportKind.Fit) }
        assertTrue(ed.dialog is Dialog.Broken)
        rule.onNodeWithText("Go back").performClick()
        assertEquals("nothing was exported", null, ed.message)
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(tab = 2)) }
        rule.onNodeWithContentDescription("Copies").performScrollTo().performTextReplacement("20")
        assertEquals(12, ed.prefs.print.copies)
        rule.onNodeWithText("max 12").assertIsDisplayed()
        shoot("limit")
        rule.onNodeWithContentDescription("Copies").performTextReplacement("0")
        rule.onNodeWithContentDescription("Copies").performImeAction()
        assertEquals(1, ed.prefs.print.copies)
        // Opening a project leaves this phone's print settings alone.
        rule.runOnUiThread { ed.updatePrefs(ed.prefs.copy(print = ed.prefs.print.copy(paper = Paper.A4, copies = 3, mirror = true))) }
        val mine = ed.prefs.print
        open("B")
        assertEquals(mine, ed.prefs.print)
    }

    @Test fun lookingAround() {
        settle()
        rule.runOnUiThread { ed.addPictures(listOf(uriOf(File(REF, "photo.jpg")))) }
        settle()
        val stage = rule.onNodeWithContentDescription("Preview of the insert")
        fun drag() = stage.performTouchInput { swipe(center, center + androidx.compose.ui.geometry.Offset(0f, 150f), 200) }
        fun screen() = rule.activity.window.decorView.let { v -> Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { b -> rule.runOnUiThread { v.draw(Canvas(b)) } } }
        val start = ed.now.layer!!.placement
        rule.onNodeWithContentDescription("Zoom in").performClick()
        rule.onNodeWithContentDescription("Move the view").performClick()
        rule.waitForIdle()
        val still = screen()
        drag()
        rule.waitForIdle()
        assertEquals(start, ed.now.layer!!.placement)
        assertFalse("the view moved", still.sameAs(screen()))
        shoot("moving")
        rule.onNodeWithContentDescription("Move the picture again").performClick()
        rule.runOnUiThread { ed.toggleVisible(0) }
        drag()
        assertEquals("a hidden picture stays put", start, ed.now.layer!!.placement)
        rule.runOnUiThread { ed.toggleVisible(0) }
        drag()
        assertTrue(ed.now.layer!!.placement != start)
    }

    @Test fun pinching() {
        // Fingers spread to twice as far around the picture's own centre: it doubles in place.
        val p = Placement(10.0, 20.0, 0.1, 30.0)
        assertEquals(p.copy(scale = 0.2), pinch(p, Pt(10.0, 20.0), Pt(10.0, 20.0), 2.0, 0.0))
        // A quarter turn around a point to its left swings it from the right of that point to below it.
        val q = pinch(p, Pt(0.0, 20.0), Pt(0.0, 20.0), 1.0, 90.0)
        assertEquals(0.0, q.cx, 1e-9)
        assertEquals(30.0, q.cy, 1e-9)
        assertEquals(120.0, q.rotation, 1e-9)
    }
}
