package com.shellcraft.studio

import android.content.Context
import com.shellcraft.studio.core.JsonReader
import com.shellcraft.studio.core.JsonWriter
import com.shellcraft.studio.core.PrintOptions
import com.shellcraft.studio.core.bool
import com.shellcraft.studio.core.int
import com.shellcraft.studio.core.obj
import com.shellcraft.studio.core.str
import java.io.ByteArrayOutputStream

/** Settings remembered between launches. */
data class Prefs(
    val print: PrintOptions = PrintOptions(),
    val pngDpi: Int = 600,
    val svgArt: Boolean = true,
    /** "clear" (see-through shell) or "solid". */
    val look: String = "clear",
    /** "white" or "black". */
    val wheelColor: String = "white",
    val showParts: Boolean = true,
    val showBleed: Boolean = true,
    val showGuides: Boolean = true,
    val showFace: Boolean = true,
    val preset: String = "",
    val tab: Int = 0,
) {
    fun save(context: Context) {
        val out = ByteArrayOutputStream()
        JsonWriter(out).write(linkedMapOf(
            "print" to print.toJson(), "png_dpi" to pngDpi, "svg_art" to svgArt, "look" to look, "wheel_color" to wheelColor,
            "show_parts" to showParts, "show_bleed" to showBleed, "show_guides" to showGuides, "show_face" to showFace,
            "preset" to preset, "tab" to tab,
        ))
        file(context).edit().putString("prefs", out.toString()).apply()
    }

    companion object {
        private fun file(context: Context) = context.getSharedPreferences("shellcraft", Context.MODE_PRIVATE)

        fun load(context: Context): Prefs {
            val m = runCatching { JsonReader(file(context).getString("prefs", "{}")!!.byteInputStream()).read().obj() }.getOrDefault(emptyMap())
            val d = Prefs()
            return Prefs(
                PrintOptions.fromJson(m["print"].obj()), m.int("png_dpi", d.pngDpi), m.bool("svg_art", d.svgArt),
                m.str("look", d.look), m.str("wheel_color", d.wheelColor),
                m.bool("show_parts", true), m.bool("show_bleed", true), m.bool("show_guides", true), m.bool("show_face", true),
                m.str("preset"), m.int("tab", 0).coerceIn(0, 2),
            )
        }
    }
}
