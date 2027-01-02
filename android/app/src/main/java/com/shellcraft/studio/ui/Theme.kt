package com.shellcraft.studio.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dark and quiet, so the artwork carries the colour. The same palette as the Windows app. */
object Ink {
    val bg = Color(0xFF0F1012)
    val stage = Color(0xFF1B1D21)
    val panel = Color(0xFF131417)
    val surface = Color(0xFF1A1B1F)
    val surface2 = Color(0xFF222329)
    val line = Color(0xFF26272C)
    val line2 = Color(0xFF3A3B42)
    val text = Color(0xFFF2F2F4)
    val text2 = Color(0xFFA5A6AD)
    val text3 = Color(0xFF8A8B93)
    val blue = Color(0xFF2F6FED)
    val select = Color(0xFF4CC2FF)
    val green = Color(0xFF4CC38A)
    val amber = Color(0xFFF0B44C)
    val red = Color(0xFFFF7A73)
}

@Composable
fun ShellcraftTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink.blue, onPrimary = Color.White, secondary = Ink.select, background = Ink.bg, onBackground = Ink.text,
        surface = Ink.surface, onSurface = Ink.text, onSurfaceVariant = Ink.text2, surfaceVariant = Ink.surface2,
        surfaceContainer = Ink.surface2, surfaceContainerHigh = Ink.surface, surfaceContainerHighest = Ink.surface2,
        surfaceContainerLow = Ink.surface, outline = Ink.line2, outlineVariant = Ink.line, error = Ink.red,
        secondaryContainer = Color(0xFF223456), onSecondaryContainer = Ink.text,
    ),
    typography = Typography().let { it.copy(bodyLarge = it.bodyLarge.copy(letterSpacing = 0.sp), labelLarge = it.labelLarge.copy(letterSpacing = 0.sp)) },
    content = { CompositionLocalProvider(LocalContentColor provides Ink.text, content = content) },
)

/** The app's line icons (24 x 24), the same drawings as the Windows app's. */
object Icons {
    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"
    private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
        "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}Z"

    private fun icon(name: String, vararg paths: String) = lazy(LazyThreadSafetyMode.NONE) {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (p in paths) addPath(
                addPathNodes(p), stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    val undo by icon("undo", "M9 14 4 9l5-5", "M4 9h10.5a5.5 5.5 0 0 1 0 11H11")
    val redo by icon("redo", "m15 14 5-5-5-5", "M20 9H9.5a5.5 5.5 0 0 0 0 11H13")
    val more by icon("more", circle(12f, 5f, 1.2f), circle(12f, 12f, 1.2f), circle(12f, 19f, 1.2f))
    val plus by icon("plus", "M12 5v14M5 12h14")
    val move by icon("move", "M12 3v18M3 12h18", "m9 6 3-3 3 3M9 18l3 3 3-3M6 9l-3 3 3 3M18 9l3 3-3 3")
    val minus by icon("minus", "M5 12h14")
    val eye by icon("eye", "M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12Z", circle(12f, 12f, 3f))
    val eyeOff by icon(
        "eyeOff", "M3 3l18 18", "M10.6 5.1A10.9 10.9 0 0 1 12 5c6.4 0 10 7 10 7a17 17 0 0 1-3.3 4.2M6.6 6.6A17.4 17.4 0 0 0 2 12s3.6 7 10 7a9.8 9.8 0 0 0 5.4-1.6",
        "M9.9 9.9a3 3 0 0 0 4.2 4.2",
    )
    val up by icon("up", "m6 15 6-6 6 6")
    val down by icon("down", "m6 9 6 6 6-6")
    val copy by icon("copy", rect(8f, 8f, 12f, 12f, 2f), "M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2")
    val trash by icon("trash", "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3")
    val pencil by icon("pencil", "M4 20h4L19 9l-4-4L4 16v4Z", "M13 7l4 4")
    val image by icon("image", rect(3f, 4f, 18f, 16f, 2f), circle(9f, 10f, 2f), "m21 16-5-5-9 9")
    val layers by icon("layers", "m12 3 9 5-9 5-9-5 9-5Z", "m3 13 9 5 9-5")
    val print by icon("print", "M6 9V3h12v6", rect(3f, 9f, 18f, 8f, 2f), "M6 14h12v7H6z")
    val scissors by icon("scissors", circle(6f, 6f, 3f), circle(6f, 18f, 3f), "M20 4 8.1 15.9M14.5 14.5 20 20M8.1 8.1 12 12")
    val sparkle by icon("sparkle", "M12 3v4M12 17v4M3 12h4M17 12h4M6.3 6.3l2.5 2.5M15.2 15.2l2.5 2.5M6.3 17.7l2.5-2.5M15.2 8.8l2.5-2.5")
    val text by icon("text", "M5 7V4.5h14V7M12 4.5v15M9 19.5h6")
    val link by icon("link", "M10 14a5 5 0 0 0 7.1 0l3-3a5 5 0 0 0-7.1-7.1l-1.2 1.2", "M14 10a5 5 0 0 0-7.1 0l-3 3a5 5 0 0 0 7.1 7.1l1.2-1.2")
    val ipod by icon("ipod", rect(7f, 2f, 10f, 20f, 2.5f), rect(9f, 4.5f, 6f, 5f, .6f), circle(12f, 15.5f, 3f))
}
