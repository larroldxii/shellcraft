package com.shellcraft.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shellcraft.studio.core.*
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The AI Cut-Out window: the picture, the taps on it and what they select. */
class CutoutState(private val scope: CoroutineScope, private val models: Models, val image: StoredImage, val name: String) {
    // One thread: the models and the selection are used by one job at a time, and closed after the last.
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var session: CutoutSession? = null

    var preview by mutableStateOf<android.graphics.Bitmap?>(null); private set
    var sticker by mutableStateOf<Sticker?>(null); private set
    var taps by mutableStateOf(listOf<Tap>()); private set
    var look by mutableStateOf(Look()); private set
    var busy by mutableStateOf<String?>("Opening the picture…"); private set
    /** 0..1 while a model is downloading, else negative. */
    var progress by mutableFloatStateOf(-1f); private set
    var error by mutableStateOf<String?>(null)
    /** A mode whose model has to be downloaded first; [download] or [declineDownload] answers. */
    var askDownload by mutableStateOf<CutoutMode?>(null); private set
    private var afterDownload: () -> Unit = {}
    private var tried by mutableStateOf(false)

    val workScale get() = session!!.workScale
    val status get() = when {
        sticker != null -> "Looks good? Add it as a layer, or tap again to adjust."
        tried -> "Nothing selected there. Try tapping somewhere else."
        else -> "Tap the object you want to keep."
    }

    @Volatile private var stopDownload = false
    private var lookJob: Job? = null

    init {
        run("Opening the picture…") {
            preview = withContext(thread) { CutoutSession(image, models).also { session = it }.preview }
        }
    }

    private fun run(label: String, block: suspend () -> Unit) = scope.launch {
        busy = label
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: DownloadCancelled) {
            // As asked.
        } catch (e: OutOfMemoryError) {
            error = "This phone ran out of memory."
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            busy = null
            progress = -1f
        }
    }

    private suspend fun refresh() { sticker = withContext(thread) { session?.sticker(look, small = true) } }

    private fun withModel(mode: CutoutMode, block: () -> Unit) {
        if (models.missing(mode).isEmpty()) block() else { afterDownload = block; askDownload = mode }
    }

    fun downloadSize(mode: CutoutMode) = "${(models.missing(mode).sumOf { it.bytes } / 1e6).roundToInt()} MB"

    fun declineDownload() { askDownload = null }

    fun download() {
        val mode = askDownload ?: return
        askDownload = null
        stopDownload = false
        var ready = false
        val job = run("Downloading the AI model…") {
            progress = 0f
            withContext(thread) {
                models.download(mode) { done, total ->
                    scope.launch { if (progress >= 0) { progress = done.toFloat() / total; busy = "Downloading… ${done / 1_000_000} of ${total / 1_000_000} MB" } }
                    !stopDownload
                }
            }
            ready = true
        }
        scope.launch {
            job.join()
            if (ready) afterDownload()
        }
    }

    fun cancelDownload() { stopDownload = true }

    fun tap(x: Float, y: Float, keep: Boolean) {
        if (busy != null || preview == null) return
        withModel(CutoutMode.Tap) { select(taps + Tap(x, y, keep)) }
    }

    private fun select(next: List<Tap>) {
        val before = taps
        taps = next
        run(if (before.isEmpty()) "Getting ready…" else "Selecting…") {
            try {
                withContext(thread) { session!!.select(next) }
            } catch (e: Exception) { taps = before; throw e }
            tried = next.isNotEmpty()
            refresh()
        }
    }

    fun auto() {
        if (busy != null) return
        withModel(CutoutMode.Auto) {
            run("Finding the subject…") {
                withContext(thread) { session!!.selectSubject() }
                taps = emptyList()
                tried = true
                refresh()
            }
        }
    }

    fun undoTap() { if (busy == null) select(taps.dropLast(1)) }
    fun startOver() { if (busy == null) select(emptyList()) }

    fun changeLook(l: Look) {
        look = l
        lookJob?.cancel()
        lookJob = scope.launch {
            delay(120)
            runCatching { refresh() }
        }
    }

    /** Make the full-size sticker and hand it to [use]. */
    fun finish(use: suspend (Sticker) -> Unit) {
        if (busy != null) return
        run("Making the sticker…") {
            withContext(thread) { session!!.sticker(look, small = false) }?.let { use(it) }
        }
    }

    fun close() {
        stopDownload = true
        lookJob?.cancel()
        thread.executor.execute { session?.close() }
        thread.close() // after what's queued, the line above included
    }
}
