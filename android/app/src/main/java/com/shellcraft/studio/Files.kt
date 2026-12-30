package com.shellcraft.studio

import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** Downloads > this folder. */
private const val FOLDER = "Shellcraft"

/** Where a file ended up: [shown] says it in words, [name] is the name it really got. */
class Published(val uri: Uri, val name: String, val shown: String)

/**
 * Copy a finished file into Downloads, where file managers, printing apps and a PC over USB see it.
 * [replace] overwrites this app's earlier file of that name (a re-export) instead of adding "name (1)".
 */
fun publish(context: Context, src: File, name: String, mime: String, replace: Boolean): Published {
    if (Build.VERSION.SDK_INT < 29) {
        // Android 8 and 9: the app's own Downloads folder, which needs no permission.
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
        var dst = File(dir, name)
        var n = 1
        while (!replace && dst.exists()) dst = File(dir, "${name.substringBeforeLast('.')} (${n++}).${name.substringAfterLast('.')}")
        src.copyTo(dst, overwrite = true)
        return Published(Uri.fromFile(dst), dst.name, "Saved ${dst.absolutePath}")
    }
    val resolver = context.contentResolver
    val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    fun done(uri: Uri): Published {
        // Android adds " (1)" when the name is taken: say what it really is.
        val shown = displayName(context, uri) ?: name
        return Published(uri, shown, "Saved $shown in Downloads › $FOLDER")
    }
    if (replace) {
        // Only files this app made are visible to it here, so nothing else can be replaced.
        val old = resolver.query(
            downloads, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(name, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"), null,
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(downloads, c.getLong(0)) else null }
        if (old != null) try {
            writeTo(context, src, old)
            return done(old)
        } catch (e: Exception) {
            // Its file is gone or unwritable: forget it and save afresh below.
            runCatching { resolver.delete(old, null, null) }
        }
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(downloads, values) ?: throw IOException("Downloads isn't available")
    try {
        writeTo(context, src, uri)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    return done(uri)
}

/** Replace what's in [uri] with [src]. */
fun writeTo(context: Context, src: File, uri: Uri) {
    if (uri.scheme == "file") { src.copyTo(File(uri.path!!), overwrite = true); return }
    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Couldn't write the file")
    out.use { o -> src.inputStream().use { it.copyTo(o) } }
}

fun displayName(context: Context, uri: Uri): String? {
    if (uri.scheme == "file") return uri.lastPathSegment
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()
}

/** Offer a file (in the cache's out folder) to other apps: a printing app, Drive, email, Quick Share to a PC. */
fun shareIntent(context: Context, file: File, mime: String): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, file.name)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, file.name)
}
