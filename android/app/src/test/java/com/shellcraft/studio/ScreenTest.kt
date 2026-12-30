package com.shellcraft.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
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
        assertTrue("out of range is not used", ed.doc.options.bleed <= 5)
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
