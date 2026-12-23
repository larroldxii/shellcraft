package com.shellcraft.studio

// Shellcraft's Android activity. Copied into app/gen/android by scripts/build-android.ps1
// (edit this copy, not the one in gen/, which `cargo tauri android init` can replace).
//
// The page (ui/js/app.js) reaches it as window.ShellcraftBridge:
//  - insets(): how far the status bar, navigation bar and a camera cutout reach in, so the page
//    keeps its controls clear of them (it draws under them, edge to edge).
//  - publish(path, name, mime): copies a finished export or project from the app's cache into
//    Downloads > Shellcraft, where file managers, printers' apps and a PC over USB see it.
//  - share(path, mime, name): offers it to other apps (a printing app, Drive, email...).

import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

class MainActivity : TauriActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    // See-through bars with light icons: the page's dark colours run under them.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    super.onCreate(savedInstanceState)
    window.decorView.setBackgroundColor(BG)
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
  }

  override fun onWebViewCreate(webView: WebView) {
    webView.addJavascriptInterface(Bridge(this), "ShellcraftBridge")
    // The view is padded only for the on-screen keyboard; the page handles the bars itself.
    val content = findViewById<android.view.View>(android.R.id.content)
    ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
      val typing = ime.bottom > bars.bottom
      v.setPadding(0, 0, 0, if (typing) ime.bottom else 0)
      val d = resources.displayMetrics.density
      Bridge.update(webView, bars.top / d, if (typing) 0f else bars.bottom / d, bars.left / d, bars.right / d)
      WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(content)
  }

  companion object {
    /** The page's background (--bg in ui/styles.css), shown before it has drawn. */
    val BG = Color.rgb(0x12, 0x13, 0x16)
  }
}

/** Downloads > this folder. */
const val FOLDER = "Shellcraft"

class Bridge(private val activity: MainActivity) {
  companion object {
    @Volatile private var json = "{\"top\":0,\"bottom\":0,\"left\":0,\"right\":0}"

    fun update(webView: WebView, top: Float, bottom: Float, left: Float, right: Float) {
      val next = "{\"top\":$top,\"bottom\":$bottom,\"left\":$left,\"right\":$right}"
      if (next == json) return
      json = next
      webView.evaluateJavascript("window.shellcraftInsets && window.shellcraftInsets($next)", null)
    }
  }

  @JavascriptInterface
  fun insets(): String = json

  /**
   * Copy a file from the app's cache into Downloads. Returns where it went, or "" if it couldn't.
   * `replace`: overwrite this app's earlier file of that name (a re-export) instead of adding "name (1)".
   */
  @JavascriptInterface
  fun publish(path: String, name: String, mime: String, replace: Boolean): String {
    val src = File(path)
    if (!src.isFile) return ""
    return try {
      if (Build.VERSION.SDK_INT >= 29) {
        val resolver = activity.contentResolver
        if (replace) {
          // Only files this app made are visible to it here, so nothing else can be replaced.
          val old = resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(name, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"), null,
          )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
          if (old != null) {
            try {
              val o = resolver.openOutputStream(old, "wt") ?: throw java.io.IOException("no stream")
              o.use { out -> src.inputStream().use { it.copyTo(out) } }
              return "Downloads › $FOLDER › $name"
            } catch (e: Exception) {
              // Its file is gone or unwritable: forget it and save afresh below.
              try { resolver.delete(old, null, null) } catch (e2: Exception) { }
            }
          }
        }
        val values = ContentValues().apply {
          put(MediaStore.MediaColumns.DISPLAY_NAME, name)
          put(MediaStore.MediaColumns.MIME_TYPE, mime)
          put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
          put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return ""
        val out = resolver.openOutputStream(uri) ?: return ""
        out.use { o -> src.inputStream().use { it.copyTo(o) } }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        // Android adds " (1)" when the name is taken: say what it really is.
        val shown = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
          if (c.moveToFirst()) c.getString(0) else null
        } ?: name
        "Downloads › $FOLDER › $shown"
      } else {
        // Android 8 and 9: the app's own Downloads folder, which needs no permission.
        val dir = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
        val dst = File(dir, name)
        src.copyTo(dst, overwrite = true)
        dst.absolutePath
      }
    } catch (e: Exception) {
      ""
    }
  }

  /** Offer a file to other apps: a printing app, Drive, email, Nearby Share to a PC. */
  @JavascriptInterface
  fun share(path: String, mime: String, name: String) {
    val f = File(path)
    if (!f.isFile) return
    val uri = try {
      FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", f)
    } catch (e: Exception) {
      return
    }
    activity.runOnUiThread {
      val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, name)
        clipData = ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      try {
        activity.startActivity(Intent.createChooser(send, name))
      } catch (e: Exception) {
        // No app takes it.
      }
    }
  }
}
