package com.shellcraft.studio

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shellcraft.studio.core.Paper
import java.io.File
import java.io.FileOutputStream

/** A finished one-page PDF waiting for Android's print screen. */
class PrintJob(val file: File, val name: String, val paper: Paper)

/** Hands Android's print system a PDF as it is: the page is already laid out at its real size. */
class PdfPrintAdapter(private val job: PrintJob) : PrintDocumentAdapter() {
    override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?) {
        if (cancel?.isCanceled == true) return callback.onLayoutCancelled()
        callback.onLayoutFinished(PrintDocumentInfo.Builder(job.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), old != new)
    }

    override fun onWrite(pages: Array<out PageRange>?, to: ParcelFileDescriptor, cancel: CancellationSignal?, callback: WriteResultCallback) = try {
        FileOutputStream(to.fileDescriptor).use { o -> job.file.inputStream().use { it.copyTo(o) } }
        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
    } catch (e: Exception) {
        callback.onWriteFailed(e.message)
    }

    override fun onFinish() { job.file.delete() }
}

/** Open Android's print screen. [context] must be an activity. */
fun startPrinting(context: Context, job: PrintJob) {
    val size = if (job.paper == Paper.A4) PrintAttributes.MediaSize.ISO_A4 else PrintAttributes.MediaSize.NA_LETTER
    val attributes = PrintAttributes.Builder().setMediaSize(size).setMinMargins(PrintAttributes.Margins.NO_MARGINS).setColorMode(PrintAttributes.COLOR_MODE_COLOR).build()
    context.getSystemService(PrintManager::class.java).print(job.name, PdfPrintAdapter(job), attributes)
}
