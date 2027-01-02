package com.shellcraft.studio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shellcraft.studio.core.fmtNum
import com.shellcraft.studio.core.parseColor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val shape = RoundedCornerShape(8.dp)

@Composable
fun Card(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().background(Ink.surface, RoundedCornerShape(12.dp)).border(1.dp, Ink.line, RoundedCornerShape(12.dp)).padding(14.dp),
    Arrangement.spacedBy(10.dp),
) {
    if (title.isNotEmpty()) Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    content()
}

@Composable
fun Hint(text: String, color: Color = Ink.text3) = Text(text, color = color, fontSize = 12.5.sp, lineHeight = 17.sp)

@Composable
fun Btn(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, primary: Boolean = false,
    enabled: Boolean = true, danger: Boolean = false,
) = Button(
    onClick, modifier.heightIn(min = 42.dp), enabled, shape,
    if (primary) ButtonDefaults.buttonColors()
    else ButtonDefaults.buttonColors(Ink.surface2, if (danger) Ink.red else Ink.text, Ink.surface2.copy(alpha = 0.5f), Ink.text3.copy(alpha = 0.6f)),
    border = if (primary) null else BorderStroke(1.dp, Ink.line2),
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
) {
    if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Box(Modifier.width(7.dp)) }
    Text(text, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun IconBtn(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Ink.text) =
    IconButton(onClick, modifier, enabled) { Icon(icon, label, Modifier.size(20.dp), if (enabled) tint else Ink.text3.copy(alpha = 0.5f)) }

/** A label on the left and its control on the right. */
@Composable
fun Line(label: String, content: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 40.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), color = Ink.text2, fontSize = 13.5.sp)
    content()
}

@Composable
fun Check(label: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(shape).toggleable(on, role = Role.Checkbox, onValueChange = change).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(on, null, Modifier.padding(end = 10.dp))
    Text(label, fontSize = 13.5.sp)
}

/** A pick-one menu. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, value: T, modifier: Modifier = Modifier, label: String = "", change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().clip(shape).background(Ink.surface2).border(1.dp, Ink.line2, shape).clickable(role = Role.DropdownList) { open = true }
                .semantics { if (label.isNotEmpty()) contentDescription = label }
                .heightIn(min = 42.dp).padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options.firstOrNull { it.first == value }?.second.orEmpty(), Modifier.weight(1f), fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.down, null, Modifier.size(16.dp), Ink.text2)
        }
        DropdownMenu(open, { open = false }) {
            for ((v, text) in options) DropdownMenuItem({ Text(text, color = if (v == value) Ink.select else Ink.text) }, { open = false; if (v != value) change(v) })
        }
    }
}

/** Buttons side by side, one of them on. */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, value: T, modifier: Modifier = Modifier, change: (T) -> Unit) = Row(
    modifier.fillMaxWidth().background(Ink.bg, shape).padding(3.dp), Arrangement.spacedBy(3.dp),
) {
    for ((v, text) in options) {
        val on = v == value
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(if (on) Ink.blue else Color.Transparent)
                .selectable(on, role = Role.Tab) { change(v) }.heightIn(min = 38.dp).padding(horizontal = 4.dp),
            Alignment.Center,
        ) { Text(text, color = if (on) Color.White else Ink.text2, fontSize = 12.5.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/**
 * A number with its unit. What's typed takes effect as it's typed ([change]) if it's in [range]; leaving the
 * field is one undo step ([done]) and shows the value really in use. Past a limit, the limit is used and shown.
 */
@Composable
fun NumberBox(
    label: String, value: Double?, modifier: Modifier = Modifier, unit: String = "mm", decimals: Int = 2, enabled: Boolean = true,
    range: ClosedFloatingPointRange<Double> = -1000.0..1000.0, done: () -> Unit, change: (Double) -> Unit,
) {
    fun show(v: Double?) = if (v == null) "" else fmtNum(Math.round(v * tens(decimals)) / tens(decimals))
    var text by remember { mutableStateOf(show(value)) }
    var focused by remember { mutableStateOf(false) }
    var sent by remember { mutableDoubleStateOf(Double.NaN) }
    LaunchedEffect(value, focused) { if (!focused || value == null || !(abs(value - sent) < 1e-6)) text = show(value) }
    val focus = LocalFocusManager.current
    val active = enabled && value != null
    val typed = text.replace(',', '.').toDoubleOrNull()
    val limit = if (!focused || typed == null || typed in range) "" else if (typed > range.endInclusive) "max ${fmtNum(range.endInclusive)}" else "min ${fmtNum(range.start)}"
    fun use(v: Double) { sent = v; change(v) }
    BasicTextField(
        text,
        {
            text = it.filter { c -> c.isDigit() || c in "-.," }.take(9)
            // More digits can't bring a number back from past the limit, but 4 may be the start of 40.
            text.replace(',', '.').toDoubleOrNull()?.let { v -> if (v in range || v > range.endInclusive || v < 0) use(v.coerceIn(range)) }
        },
        modifier.semantics { contentDescription = label }.onFocusChanged {
            if (focused && !it.isFocused) {
                if (typed != null && typed !in range) use(typed.coerceIn(range))
                done()
            }
            focused = it.isFocused
            if (it.isFocused) sent = value ?: Double.NaN
        },
        enabled = active,
        textStyle = TextStyle(if (active) Ink.text else Ink.text3, 14.sp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions { focus.clearFocus() },
        singleLine = true,
        cursorBrush = SolidColor(Ink.select),
        decorationBox = { field ->
            Row(
                Modifier.heightIn(min = 42.dp).background(Ink.bg, shape).border(1.dp, if (limit.isNotEmpty()) Ink.red else if (focused) Ink.blue else Ink.line2, shape).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { field() }
                if (limit.isNotEmpty()) Text(limit, color = Ink.red, fontSize = 12.sp, maxLines = 1)
                else if (unit.isNotEmpty()) Text(unit, color = Ink.text3, fontSize = 12.sp)
            }
        },
    )
}

private fun tens(n: Int): Double { var v = 1.0; repeat(n) { v *= 10 }; return v }

@Composable
fun NumberLine(
    label: String, value: Double, range: ClosedFloatingPointRange<Double>, decimals: Int = 2, enabled: Boolean = true, done: () -> Unit, change: (Double) -> Unit,
) = Line(label) { NumberBox(label, value, Modifier.width(118.dp), decimals = decimals, enabled = enabled, range = range, done = done, change = change) }

@Composable
fun PercentSlider(label: String, value: Double, min: Float = 0f, enabled: Boolean = true, done: () -> Unit, change: (Double) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text(label, color = Ink.text2, fontSize = 13.5.sp)
        Slider(
            (value * 100).toFloat(), { change(it.roundToInt() / 100.0) }, Modifier.weight(1f).semantics { contentDescription = label }, enabled,
            valueRange = min..100f, onValueChangeFinished = done,
        )
        Text("${(value * 100).roundToInt()}%", Modifier.width(42.dp), fontSize = 13.sp, textAlign = TextAlign.End)
    }

/** -100..100, with 0 in the middle. */
@Composable
fun AdjustSlider(label: String, value: Double, enabled: Boolean, done: () -> Unit, change: (Double) -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text(label, Modifier.width(78.dp), color = Ink.text2, fontSize = 13.5.sp)
        Slider(value.toFloat(), { change(it.roundToInt().toDouble()) }, Modifier.weight(1f).semantics { contentDescription = label }, enabled, valueRange = -100f..100f, onValueChangeFinished = done)
        Text("${value.roundToInt()}", Modifier.width(42.dp), fontSize = 13.sp, textAlign = TextAlign.End)
    }

private val SWATCHES = listOf("#ffffff", "#000000", "#ff00ff", "#ff2fd6", "#ff3b30", "#ff9500", "#ffcc00", "#34c759", "#00c7be", "#2f6fed", "#5856d6", "#8d8d93")

fun hex(argb: Int) = String.format(Locale.ROOT, "#%06x", argb and 0xffffff)

/** A colour, opening a picker when tapped. */
@Composable
fun ColorButton(label: String, value: String, enabled: Boolean = true, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier.size(42.dp).clip(shape).background(Color(parseColor(value)).copy(alpha = if (enabled) 1f else 0.3f)).border(1.dp, Ink.line2, shape)
            .clickable(enabled, role = Role.Button) { open = true }.semantics { contentDescription = "$label: $value" },
    )
    if (open) ColorDialog(label, value, { open = false }) { open = false; change(it) }
}

@Composable
private fun ColorDialog(title: String, start: String, close: () -> Unit, pick: (String) -> Unit) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(parseColor(start), it) } }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    var text by remember { mutableStateOf(start) }
    fun set(color: String) {
        text = color
        android.graphics.Color.colorToHSV(parseColor(color), hsv)
        h = hsv[0]; s = hsv[1]; v = hsv[2]
    }
    fun slid() { text = hex(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))) }
    val valid = Regex("#[0-9a-fA-F]{6}").matches(text)
    AlertDialog(
        close, { TextButton({ pick(text.lowercase()) }, enabled = valid) { Text("OK") } }, dismissButton = { TextButton(close) { Text("Cancel") } },
        title = { Text(title, fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    for (c in SWATCHES) Box(
                        Modifier.size(34.dp).clip(CircleShape).background(Color(parseColor(c))).border(1.dp, Ink.line2, CircleShape)
                            .clickable { set(c) }.semantics { contentDescription = c },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(48.dp).background(Color(parseColor(text)), shape).border(1.dp, Ink.line2, shape))
                    OutlinedTextField(text, { t -> text = "#" + t.filter { it.isLetterOrDigit() }.take(6); if (text.length == 7) set(text) }, isError = !valid, singleLine = true)
                }
                Named("Hue") { Slider(h, { h = it; slid() }, it, valueRange = 0f..359f) }
                Named("Strength") { Slider(s, { s = it; slid() }, it) }
                Named("Brightness") { Slider(v, { v = it; slid() }, it) }
            }
        },
    )
}

@Composable
private fun Named(label: String, slider: @Composable (Modifier) -> Unit) = Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.width(82.dp), color = Ink.text2, fontSize = 13.sp)
    slider(Modifier.weight(1f).semantics { contentDescription = label })
}
