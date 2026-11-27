package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// The picker's own copies of the panel colors (C.1; sheet 09).
private val PickerFill = Color(0xFF2C2D36)
private val PickerWords = Color(0xFFEDEDF3)
private val PickerSub = Color(0xFFA9AABB)
private val PickerField = Color(0xFF43444F)
private val PickerDone = Color(0xFFC9A6FF)

/**
 * The one color picker (item 8.8; sheet 09), the same for every color in the app, opened from
 * the color wheel button. It is the prototype's picker:
 * 1. "Color" and its X, then the quick color bar ([QuickColorBar], with [setName]'s Recent and
 *    Favorites rows), the gray button in its own small outlined box, and the white button after it
 *    when [white] (page color only).
 * 2. A 220 dp wheel: angle is hue, distance from the middle is saturation. Its marker follows the
 *    finger or pen live.
 * 3. Tone (dark to bright): black, the color, white; in gray mode black, cool gray, white.
 * 4. Preview (new on the left, the color before opening on the right), the hex box (a hex typed
 *    there is kept exactly as typed), and R, G, B.
 * 5. Cancel and Done, 88 x 48 dp with 17 sp words. Cancel, the X, Back and a touch outside leave
 *    the color as it was; Done calls [onDone] with the new color.
 *
 * [start] is where the picker begins (a color just picked with the eyedropper); [old] is the color
 * shown on the preview's right. [onEyedropper] is null where there is no page to pick from.
 */
@Composable
fun ColorPicker(
    setName: String,
    old: Int,
    start: Int = old,
    white: Boolean = false,
    onEyedropper: (() -> Unit)?,
    onDone: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    val first = remember { cpFrom(start) }
    var h by remember { mutableFloatStateOf(first.h) }
    var s by remember { mutableFloatStateOf(first.s) }
    var t by remember { mutableFloatStateOf(first.t) }
    var fixed by remember { mutableStateOf<Int?>(start or 0xFF000000.toInt()) }
    var hexText by remember { mutableStateOf(TextFieldValue(hexOf(start))) }
    var hexFocused by remember { mutableStateOf(false) }
    val ask = remember { QuickColorAsk() }
    val focus = LocalFocusManager.current
    var panel by remember { mutableStateOf(Rect.Zero) }

    val current = fixed ?: cpColor(h, s, t)
    fun setFrom(color: Int) {
        val c = cpFrom(color)
        h = c.h
        s = c.s
        t = c.t
        fixed = color or 0xFF000000.toInt()
        hexText = TextFieldValue(hexOf(color))
    }
    fun moved() {
        fixed = null
        if (!hexFocused) hexText = TextFieldValue(hexOf(cpColor(h, s, t)))
    }

    BackHandler { onCancel() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // A touch outside the picker leaves the color as it was; nothing under it is touched.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (panel.contains(down.position)) return@awaitEachGesture
                    down.consume()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    onCancel()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .onGloballyPositioned { panel = it.boundsInParent() }
                .width(340.dp)
                .shadow(14.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(PickerFill)
                .quickColorAskGuard(ask)
                .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 16.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Color", color = PickerWords, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onCancel),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(22.dp)) {
                        val a = size.width * 0.23f
                        val b = size.width * 0.77f
                        drawLine(PickerWords, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(PickerWords, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                    }
                }
            }

            PickerLabel("Quick color bar")
            QuickColorBar(
                setName = setName,
                picked = current,
                ask = ask,
                onPick = { setFrom(it) },
                onEyedropper = onEyedropper,
                // The picker is already open; the wheel button here only shows where it is.
                onWheel = {},
                dot = 22.dp,
                gap = if (white) 4.dp else 6.dp,
            ) {
                // Gray (item 8.8): the Tone slider becomes black, cool gray, white.
                PickerBox {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF7C7F91))
                            .clickable {
                                val c = current
                                t = (((c shr 16) and 255) + ((c shr 8) and 255) + (c and 255)) / (3f * 255f)
                                s = 0f
                                moved()
                            },
                    )
                }
                if (white) {
                    PickerBox {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable { setFrom(0xFFFFFFFF.toInt()) },
                        )
                    }
                }
            }

            // The wheel, 220 dp: angle is hue, distance from the middle is saturation.
            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                Canvas(
                    modifier = Modifier
                        .size(220.dp)
                        .pointerInput(Unit) {
                            fun at(p: Offset) {
                                val r = size.width / 2f
                                val x = p.x - r
                                val y = p.y - r
                                h = ((Math.toDegrees(atan2(x.toDouble(), (-y).toDouble())).toFloat()) + 360f) % 360f
                                s = min(1f, hypot(x, y) / r)
                                moved()
                            }
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                focus.clearFocus()
                                down.consume()
                                at(down.position)
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach {
                                        if (it.positionChange() != Offset.Zero) at(it.position)
                                        it.consume()
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                ) {
                    rotate(-90f) {
                        drawCircle(
                            Brush.sweepGradient(
                                listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                            ),
                        )
                    }
                    drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), center, size.width / 2f))
                    val r = size.width / 2f * s
                    val a = Math.toRadians(h.toDouble())
                    val p = Offset(center.x + r * sin(a).toFloat(), center.y - r * cos(a).toFloat())
                    drawMarker(p, Color(hsv1(h, s)))
                }
            }

            PickerLabel("Tone (dark to bright)")
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .height(18.dp)
                    .pointerInput(Unit) {
                        fun at(p: Offset) {
                            t = (p.x / size.width).coerceIn(0f, 1f)
                            moved()
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            focus.clearFocus()
                            down.consume()
                            at(down.position)
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach {
                                    if (it.positionChange() != Offset.Zero) at(it.position)
                                    it.consume()
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
            ) {
                val stops = if (s == 0f) {
                    listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { Color(rgbColor(coolGray(it))) }
                } else {
                    listOf(Color.Black, Color(hsv1(h, s)), Color.White)
                }
                drawRoundRect(Brush.horizontalGradient(stops), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2, size.height / 2))
                drawMarker(Offset(t * size.width, size.height / 2), Color(current))
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Preview: the new color on the left, the color before opening on the right.
                Row(modifier = Modifier.size(58.dp, 40.dp).clip(RoundedCornerShape(8.dp))) {
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(Color(current)))
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(Color(old or 0xFF000000.toInt())))
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(PickerField)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Hex #", color = PickerSub, fontSize = 14.sp)
                    BasicTextField(
                        value = hexText,
                        onValueChange = { v ->
                            val clean = v.text.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }.take(6).uppercase()
                            hexText = TextFieldValue(clean, TextRange(min(v.selection.end, clean.length)))
                            if (clean.length == 6) {
                                // Kept exactly as typed (808080 stays 808080).
                                val c = (0xFF000000 or clean.toLong(16)).toInt()
                                val f = cpFrom(c)
                                h = f.h
                                s = f.s
                                t = f.t
                                fixed = c
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = PickerWords, fontSize = 14.sp),
                        cursorBrush = SolidColor(PickerWords),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = KeyboardType.Ascii,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .weight(1f)
                            .onFocusChanged {
                                hexFocused = it.isFocused
                                if (!it.isFocused) hexText = TextFieldValue(hexOf(current))
                            },
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                for ((i, name) in listOf("R", "G", "B").withIndex()) {
                    Text("$name ${(current shr (16 - 8 * i)) and 255}", color = PickerSub, fontSize = 12.sp)
                }
            }

            Row(modifier = Modifier.fillMaxWidth().padding(end = 0.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                PickerButton("Cancel", PickerWords, bold = false, onClick = onCancel)
                PickerButton("Done", PickerDone, bold = true) { onDone(current) }
            }
        }
    }
}

@Composable
private fun PickerLabel(text: String) {
    Text(text, color = PickerSub, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
}

/** The gray and white buttons each sit in their own small outlined box (item 8.8). */
@Composable
private fun PickerBox(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .border(1.dp, PickerSub, RoundedCornerShape(8.dp))
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Cancel and Done: finger-size touch areas, 88 x 48 dp, with 17 sp words (item 8.8). */
@Composable
private fun PickerButton(label: String, color: Color, bold: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 88.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color, fontSize = 17.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    }
}

/** The wheel's and the tone's marker: 18 dp, a 2 dp white edge with a thin dark line around it. */
private fun DrawScope.drawMarker(p: Offset, fill: Color) {
    val r = 9.dp.toPx()
    drawCircle(Color.Black.copy(alpha = 0.4f), r + 1.dp.toPx(), p)
    drawCircle(Color.White, r, p)
    drawCircle(fill, r - 2.dp.toPx(), p)
}

// ---- The prototype's color sums (sheet 09), with h in degrees and s, t from 0 to 1. ----

private class Hst(val h: Float, val s: Float, val t: Float)

private fun channels(c: Int) = floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)

/** The full color at hue [h] and saturation [s] (the wheel), as an ARGB int. */
private fun hsv1(h: Float, s: Float): Int {
    fun f(n: Int): Float {
        val k = (n + h / 60f) % 6f
        return 1f - s * max(0f, min(min(k, 4f - k), 1f))
    }
    return rgbColor(floatArrayOf(f(5), f(3), f(1)))
}

private fun hueSat(c: FloatArray): Pair<Float, Float> {
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    val d = mx - mn
    var h = 0f
    if (d != 0f) {
        h = when (mx) {
            c[0] -> 60f * (((c[1] - c[2]) / d) % 6f)
            c[1] -> 60f * ((c[2] - c[0]) / d + 2f)
            else -> 60f * ((c[0] - c[1]) / d + 4f)
        }
    }
    return ((h + 360f) % 360f) to (if (mx != 0f) d / mx else 0f)
}

/** Where a color sits on the wheel and the tone slider. */
private fun cpFrom(color: Int): Hst {
    val c = channels(color)
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    if (mx == mn) return Hst(0f, 0f, mx)
    if (abs(mx - 1f) < 1e-6f && mn > 0f && mn < 1f) {
        val base = FloatArray(3) { (c[it] - mn) / (1f - mn) }
        val (h, s) = hueSat(base)
        return Hst(h, s, 0.5f + mn / 2f)
    }
    val (h, s) = hueSat(c)
    return Hst(h, s, mx / 2f)
}

/** Gray mode: black, cool gray, white, with a slight blue lean, strongest in the middle. */
private fun coolGray(t: Float): FloatArray {
    val x = 4f * t * (1f - t)
    return floatArrayOf(t - 0.016f * x, t - 0.004f * x, t + 0.066f * x)
}

/** The color for a wheel spot and tone: the tone runs black, the color, white. */
private fun cpColor(h: Float, s: Float, t: Float): Int {
    if (s == 0f) return rgbColor(coolGray(t))
    val b = channels(hsv1(h, s))
    return rgbColor(
        if (t <= 0.5f) FloatArray(3) { b[it] * t * 2f } else FloatArray(3) { b[it] + (1f - b[it]) * (t - 0.5f) * 2f },
    )
}

private fun rgbColor(c: FloatArray): Int {
    fun v(x: Float) = (x.coerceIn(0f, 1f) * 255f).roundToInt()
    return (0xFF shl 24) or (v(c[0]) shl 16) or (v(c[1]) shl 8) or v(c[2])
}

private fun hexOf(c: Int) = String.format("%06X", c and 0xFFFFFF)
