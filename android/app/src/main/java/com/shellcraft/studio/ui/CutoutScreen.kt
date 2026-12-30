package com.shellcraft.studio.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shellcraft.studio.CutoutState
import com.shellcraft.studio.Editor
import com.shellcraft.studio.core.CutoutMode
import com.shellcraft.studio.core.parseColor
import kotlin.math.min
import kotlin.math.roundToInt

/** How the picture (w x h) sits in the view: scale and top-left corner. */
private fun fitIn(view: Size, w: Int, h: Int): Pair<Float, Offset> {
    val k = min(view.width / w, view.height / h)
    return k to Offset((view.width - w * k) / 2, (view.height - h * k) / 2)
}

@Composable
fun CutoutScreen(ed: Editor, c: CutoutState) {
    BackHandler { ed.closeCutout() }
    var keep by remember { mutableStateOf(true) }
    var hide by remember { mutableStateOf(true) }
    val idle = c.busy == null
    // The empty pointerInput keeps touches from reaching the screen underneath.
    Column(Modifier.fillMaxSize().background(Ink.bg).pointerInput(Unit) {}.safeDrawingPadding().padding(12.dp), Arrangement.spacedBy(8.dp)) {
        Text("AI Cut-Out", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Hint("Tap the object you want to lift it out, and more of it to add. Switch to Remove and tap to leave parts out. Or let the AI find the main subject.")
        Btn("Auto-select subject", c::auto, Modifier.fillMaxWidth(), Icons.sparkle, primary = true, enabled = idle && c.preview != null)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Segments(listOf(true to "Keep", false to "Remove"), keep, Modifier.weight(1.2f)) { keep = it }
            Btn("Undo tap", c::undoTap, Modifier.weight(1f), enabled = idle && c.taps.isNotEmpty())
            Btn("Start over", c::startOver, Modifier.weight(1f), enabled = idle && (c.taps.isNotEmpty() || c.sticker != null))
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), Alignment.Center) {
            Picture(c, keep)
            c.busy?.let { label ->
                Column(Modifier.background(Ink.bg.copy(alpha = 0.85f), RoundedCornerShape(12.dp)).padding(18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                    if (c.progress < 0) CircularProgressIndicator()
                    Text(label, fontSize = 14.sp)
                    if (c.progress >= 0) {
                        LinearProgressIndicator({ c.progress }, Modifier.width(200.dp))
                        Btn("Cancel download", c::cancelDownload)
                    }
                }
            }
        }
        Look(c)
        Check("Hide the original picture layer", hide) { hide = it }
        Hint(c.status, Ink.text2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Cancel", ed::closeCutout, Modifier.weight(1f))
            Btn("Add as layer", { ed.finishCutout(hide) }, Modifier.weight(1f), primary = true, enabled = idle && c.sticker != null)
        }
    }

    c.askDownload?.let { mode ->
        val what = if (mode == CutoutMode.Auto) "Auto-select" else "Tap to select"
        AlertDialog(
            c::declineDownload, { TextButton(c::download) { Text("Download") } }, dismissButton = { TextButton(c::declineDownload) { Text("Not now") } },
            title = { Text("Download the AI model?") },
            text = { Text("$what needs a one-time download of ${c.downloadSize(mode)}. After that it works offline, on this phone; your pictures are never uploaded.") },
        )
    }
    c.error?.let { text ->
        AlertDialog({ c.error = null }, { TextButton({ c.error = null }) { Text("OK") } }, title = { Text("That didn't work") }, text = { Text(text) })
    }
}

@Composable
private fun Picture(c: CutoutState, keep: Boolean) {
    val photo = c.preview ?: return
    val sticker = c.sticker
    val photoImage = rememberImage(photo)
    val stickerImage = sticker?.let { rememberImage(it.bitmap) }
    Canvas(
        Modifier.fillMaxSize().semantics { contentDescription = "The picture. Tap what you want to ${if (keep) "keep" else "remove"}." }.pointerInput(photo, keep) {
            detectTapGestures { p ->
                val (k, o) = fitIn(Size(size.width.toFloat(), size.height.toFloat()), photo.width, photo.height)
                val q = (p - o) / k
                if (q.x >= 0 && q.y >= 0 && q.x < photo.width && q.y < photo.height) c.tap(q.x, q.y, keep)
            }
        },
    ) {
        val (k, o) = fitIn(size, photo.width, photo.height)
        val cell = 12.dp.toPx() // a checkerboard, for what's see-through
        drawRect(Color(0xFF24272B))
        for (y in 0..(size.height / cell).toInt()) for (x in (y % 2)..(size.width / cell).toInt() step 2) {
            drawRect(Color(0xFF2B2E33), Offset(x * cell, y * cell), Size(cell, cell))
        }
        withTransform({ translate(o.x, o.y); scale(k, k, Offset.Zero) }) {
            drawImage(photoImage, alpha = if (sticker != null) 0.35f else 1f)
            if (sticker != null && stickerImage != null) drawImage(stickerImage, Offset(sticker.x.toFloat(), sticker.y.toFloat()))
        }
        for (t in c.taps) {
            val at = Offset(t.x, t.y) * k + o
            drawCircle(if (t.keep) Color(0xFF34C759) else Color(0xFFFF3B30), 7.dp.toPx(), at)
            drawCircle(Color.White, 7.dp.toPx(), at, style = Stroke(2.dp.toPx()))
        }
    }
}

@Composable
private fun rememberImage(b: Bitmap) = remember(b) { b.asImageBitmap() }

private enum class Edge(val label: String) { None("None"), White("White"), Black("Black"), Custom("Custom") }

@Composable
private fun Look(c: CutoutState) {
    val look = c.look
    var edge by remember { mutableStateOf(Edge.White) }
    var custom by remember { mutableStateOf("#ff2fd6") }
    fun color() = when (edge) { Edge.None -> null; Edge.White -> android.graphics.Color.WHITE; Edge.Black -> android.graphics.Color.BLACK; Edge.Custom -> parseColor(custom) }
    Row(Modifier.height(36.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text("Edge softness", Modifier.width(100.dp), Ink.text2, fontSize = 13.5.sp)
        Slider(look.softness.toFloat(), { c.changeLook(look.copy(softness = it.roundToInt())) }, Modifier.weight(1f).semantics { contentDescription = "Edge softness" }, valueRange = 0f..10f)
    }
    Row(Modifier.height(44.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text("Outline", color = Ink.text2, fontSize = 13.5.sp)
        Choice(Edge.entries.map { it to it.label }, edge, Modifier.width(112.dp), "Sticker outline") { edge = it; c.changeLook(look.copy(outline = color())) }
        if (edge == Edge.Custom) ColorButton("Outline colour", custom) { custom = it; c.changeLook(look.copy(outline = color())) }
        Slider(
            look.thickness.toFloat(), { c.changeLook(look.copy(thickness = it.roundToInt())) }, Modifier.weight(1f).semantics { contentDescription = "Outline thickness" },
            enabled = edge != Edge.None, valueRange = 1f..40f,
        )
    }
}
