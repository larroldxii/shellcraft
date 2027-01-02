package com.shellcraft.studio

import android.content.Context
import com.shellcraft.studio.core.*
import java.io.ByteArrayOutputStream

/** What makes an insert fit one particular shell and printer, whatever the design's shape. */
data class Fit(
    val name: String,
    val bleed: Double, val outlineInset: Double, val screenGrow: Double, val wheelGrow: Double,
    val lowerTop: Double, val lowerTopShell: Double, val lowerSide: Double, val lowerBottom: Double,
    val wheelPieceD: Double, val wheelPieceHoleD: Double, val buttonPieceD: Double,
) {
    fun use(d: Document) = d.copy(
        options = d.options.copy(bleed = bleed, outlineInset = outlineInset, screenGrow = screenGrow, wheelGrow = wheelGrow),
        geometry = d.geometry.copy(
            lowerTop = lowerTop, lowerTopShell = lowerTopShell, lowerSide = lowerSide, lowerBottom = lowerBottom,
            wheelPieceD = wheelPieceD, wheelPieceHoleD = wheelPieceHoleD, buttonPieceD = buttonPieceD,
        ),
    )

    fun toJson() = linkedMapOf<String, Any?>(
        "name" to name, "bleed" to bleed, "outline_inset" to outlineInset, "screen_grow" to screenGrow, "wheel_grow" to wheelGrow,
        "lower_top" to lowerTop, "lower_top_shell" to lowerTopShell, "lower_side" to lowerSide, "lower_bottom" to lowerBottom,
        "wheel_piece_d" to wheelPieceD, "wheel_piece_hole_d" to wheelPieceHoleD, "button_piece_d" to buttonPieceD,
    )

    companion object {
        fun of(name: String, d: Document) = d.options.let { o ->
            val g = d.geometry
            Fit(
                name, o.bleed, o.outlineInset, o.screenGrow, o.wheelGrow, g.lowerTop, g.lowerTopShell, g.lowerSide, g.lowerBottom,
                g.wheelPieceD, g.wheelPieceHoleD, g.buttonPieceD,
            )
        }

        fun fromJson(m: Map<String, Any?>): Fit {
            val d = of("", Document(PRESETS[0]))
            return Fit(
                m.str("name", "Fit"), m.num("bleed", d.bleed), m.num("outline_inset", d.outlineInset), m.num("screen_grow", d.screenGrow), m.num("wheel_grow", d.wheelGrow),
                m.num("lower_top", d.lowerTop), m.num("lower_top_shell", d.lowerTopShell), m.num("lower_side", d.lowerSide), m.num("lower_bottom", d.lowerBottom),
                m.num("wheel_piece_d", d.wheelPieceD), m.num("wheel_piece_hole_d", d.wheelPieceHoleD), m.num("button_piece_d", d.buttonPieceD),
            )
        }
    }
}

/** Settings remembered between launches. */
data class Prefs(
    val print: PrintOptions = PrintOptions(),
    val pngDpi: Int = 600,
    val svgArt: Boolean = true,
    val pngGuides: Boolean = false,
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
    val snap: Boolean = true,
    /** What the 50 mm bar measured on this printer. */
    val barMm: Double = BAR_MM,
    val fits: List<Fit> = emptyList(),
) {
    /** The print settings as the exports take them, with this printer's correction. */
    val sheet get() = print.copy(barMm = barMm)

    fun save(context: Context) {
        val out = ByteArrayOutputStream()
        JsonWriter(out).write(linkedMapOf(
            "print" to print.toJson(), "png_dpi" to pngDpi, "svg_art" to svgArt, "png_guides" to pngGuides, "look" to look, "wheel_color" to wheelColor,
            "show_parts" to showParts, "show_bleed" to showBleed, "show_guides" to showGuides, "show_face" to showFace,
            "preset" to preset, "tab" to tab,
            "snap" to snap, "bar_mm" to barMm, "fits" to fits.map { it.toJson() },
        ))
        file(context).edit().putString("prefs", out.toString()).apply()
    }

    companion object {
        private fun file(context: Context) = context.getSharedPreferences("shellcraft", Context.MODE_PRIVATE)

        fun load(context: Context): Prefs {
            val m = runCatching { JsonReader(file(context).getString("prefs", "{}")!!.byteInputStream()).read().obj() }.getOrDefault(emptyMap())
            val d = Prefs()
            return Prefs(
                PrintOptions.fromJson(m["print"].obj()), m.int("png_dpi", d.pngDpi), m.bool("svg_art", d.svgArt), m.bool("png_guides", d.pngGuides),
                m.str("look", d.look), m.str("wheel_color", d.wheelColor),
                m.bool("show_parts", true), m.bool("show_bleed", true), m.bool("show_guides", true), m.bool("show_face", true),
                m.str("preset"), m.int("tab", 0).coerceIn(0, 2),
                m.bool("snap", true), m.num("bar_mm", BAR_MM), m["fits"].list().map { Fit.fromJson(it.obj()) },
            )
        }
    }
}
