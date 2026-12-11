package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.storage.FavoritePen
import com.atlvscw.slivernotes.storage.FavoritePens
import kotlin.math.roundToInt

// The pen panel's own copies of the panel colors (C.1; sheets 08, 08b), so the Eraser panel stays
// as it is.
private val PenPanelFill = Color(0xFF2C2D36)
private val PenPanelWords = Color(0xFFEDEDF3)
private val PenPanelSub = Color(0xFFA9AABB)
private val PenPanelPicked = Color(0xFF43444F)
private val PenPanelTrack = Color(0xFF5A5B66)
private val PenPanelTrackEdge = Color(0xFF8D8E99)
private val PenPanelTrackEmpty = Color(0xFF3A3B45)
private val PenPanelViolet = Color(0xFF7319FF)

/**
 * The Pen panel (items 8.1, 8.3, 8.5, 8.7, 9, 18.3 to 18.5, 19), opened by tapping the Pen again
 * while it is on. It is laid out as in the app prototype (the designer: the prototype is how it
 * should look): 344 dp wide, #2C2D36, hanging from the toolbar with 16 dp bottom corners and
 * 16 dp inside its sides and bottom. It closes with its X, another tap on the Pen, Back, or a touch on the page.
 *
 * Top to bottom: the star, "Pen" and the X over a thin line, the five pens, Size, Line style
 * (Ballpoint and Pencil), Brush style (Paintbrush), Tilt starts at (Pencil, solid or thin
 * tapered), Opacity (Pencil and Paintbrush), Straighten lines, Pressure changes width, Paint
 * mixing (Paintbrush), and the quick color bar (Recent and Favorites) with the eyedropper and the
 * color wheel button. [onEyedropper] and [onWheel] start the eyedropper and open the color picker.
 *
 * Every pick is saved as it changes and stays for every note (item 106). The ink uses the pen,
 * its size, its color, Straighten lines and Pressure changes width; the other rows are saved and
 * wait for their pens (line styles, Pencil, Paintbrush) and favorite pens.
 * [onLook] is called when the pen or its color changes, so the toolbar's Pen icon can follow.
 */
@Composable
fun PenPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    straighten: Boolean,
    onStraighten: (Boolean) -> Unit,
    onLook: () -> Unit,
    onEyedropper: () -> Unit,
    onWheel: () -> Unit,
    onClose: () -> Unit,
) {
    var pen by remember { mutableStateOf(settings.lastPen) }
    var level by remember { mutableIntStateOf(settings.penLevel(settings.lastPen)) }
    var pressure by remember { mutableStateOf(settings.pressureWidth) }
    var nibLeft by remember { mutableStateOf(settings.calligraphyLeft) }
    var lineStyle by remember { mutableIntStateOf(settings.penLineStyle(settings.lastPen)) }
    var brushStyle by remember { mutableIntStateOf(settings.brushStyle) }
    var pencilOpacity by remember { mutableIntStateOf(settings.pencilOpacity) }
    var brushOpacity by remember { mutableIntStateOf(settings.brushOpacity) }
    var tilt by remember { mutableIntStateOf(settings.pencilTiltStep) }
    var taper by remember { mutableIntStateOf(settings.brushTaper) }
    var mixing by remember { mutableStateOf(settings.paintMixing) }
    var color by remember { mutableIntStateOf(settings.penColor(settings.lastPen)) }
    val ask = remember { QuickColorAsk() }
    val context = LocalContext.current
    remember { FavoritePens.load(context) }
    // The favorites view takes the place of the rows under the top row, at the
    // height those rows had, so the panel never changes size.
    var favoritesView by remember { mutableStateOf(false) }
    var rowsHeight by remember { mutableIntStateOf(0) }
    BackHandler { onClose() }

    /** The pen as it is set in this panel right now. */
    fun now() = FavoritePen(
        id = "", pen = pen, color = color, level = level, lineStyle = lineStyle, brushStyle = brushStyle,
        pencilOpacity = pencilOpacity, brushOpacity = brushOpacity, tilt = tilt, taper = taper,
        mixing = mixing, pressure = pressure, left = nibLeft,
    )

    /** Every row reads the app's tool settings again, after a favorite was picked. */
    fun reload() {
        pen = settings.lastPen
        level = settings.penLevel(pen)
        pressure = settings.pressureWidth
        nibLeft = settings.calligraphyLeft
        lineStyle = settings.penLineStyle(pen)
        brushStyle = settings.brushStyle
        pencilOpacity = settings.pencilOpacity
        brushOpacity = settings.brushOpacity
        tilt = settings.pencilTiltStep
        taper = settings.brushTaper
        mixing = settings.paintMixing
        color = settings.penColor(pen)
    }

    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val edge = 8.dp.roundToPx()
                // Right under the toolbar: the 40 dp button sits 4 dp above the toolbar's bottom.
                val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                val room = (constraints.maxHeight - y - edge).coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = room))
                // The panel's left edge 40 dp in when the Pen is in its usual spot, as in the prototype.
                val wanted = (under.center.x - origin.x).roundToInt() - 116.dp.roundToPx()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(344.dp)
            // As in the prototype, the panel hangs from the toolbar: square top corners, round
            // bottom ones, and its top row starts right at the toolbar's edge.
            .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(PenPanelFill)
            // While the color bar asks its question, a touch off it only cancels it.
            .quickColorAskGuard(ask)
            // Touches on the panel stay on the panel.
            .pointerInput(Unit) { detectTapGestures { } }
            // On a short screen the rows scroll inside the panel.
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        // The favorite pens button (the mug) and the star (item 9; the designer), the
        // panel's name and the X, over a thin line. Both icons are 26 dp in the same 32 dp spaces,
        // so the row is as tall as before.
        val match = FavoritePens.list.firstOrNull { it.sameAs(now()) }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (favoritesView) PenPanelPicked else Color.Transparent)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        favoritesView = !favoritesView
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawMug() }
            }
            Box(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(32.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        // The star only saves (the designer); a favorite is removed with a
                        // long-press in the favorites view or in Customize toolbar.
                        if (match == null) FavoritePens.add(context, now())
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawFavoriteStar(filled = match != null) }
            }
            Text("Pen", color = PenPanelWords, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(22.dp)) {
                    val a = size.width * 0.23f
                    val b = size.width * 0.77f
                    drawLine(PenPanelWords, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(PenPanelWords, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        Box(modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(PenPanelPicked))

        if (favoritesView) {
            val height = with(LocalDensity.current) { rowsHeight.toDp() }
            FavoritesView(
                pens = FavoritePens.list,
                current = now(),
                modifier = Modifier.fillMaxWidth().height(height),
                onRemove = { f -> FavoritePens.remove(context, f.id) },
                onPick = { f ->
                    FavoritePens.use(settings, f)
                    reload()
                    onLook()
                    favoritesView = false
                },
            )
        } else {
            Column(modifier = Modifier.fillMaxWidth().onSizeChanged { rowsHeight = it.height }) {
                // Five pens in order; the picked one sits in a gray box. Sliver's own pen drawings
                // (item 8.7; the designer's keepers), slanted with the tip at the lower left as in the prototype, and
                // each tip shows that pen's color.
                Row(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((id, name) in Pens.panel) {
                        val picked = id == pen
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (picked) PenPanelPicked else Color.Transparent)
                                .clickable {
                                    pen = id
                                    settings.lastPen = id
                                    level = settings.penLevel(id)
                                    lineStyle = settings.penLineStyle(id)
                                    color = settings.penColor(id)
                                    onLook()
                                }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val tip = Color(if (picked) color else settings.penColor(id))
                            Canvas(modifier = Modifier.size(30.dp)) {
                                // The upright 28 x 52 drawing, made smaller and turned 45 degrees about
                                // its middle so the tip points to the lower left.
                                withTransform({
                                    rotate(45f)
                                    scale(0.66f, 0.66f)
                                    translate(top = center.y - size.width * 26.5f / 28f)
                                }) { drawPen(id, tip) }
                            }
                            Text(
                                text = name,
                                color = PenPanelWords,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }

                // The rows under the pens, in the master's order (item 8.3; the designer), so
                // that Size is the easiest row to reach: the style buttons, Opacity, Size, Tilt starts
                // at, then the switches. Only the order changed; each row is as it was.
                // Line style, Ballpoint and Pencil only: solid, thin tapered, dashed, dotted (item 8.3).
                val hasLineStyles = pen == Pens.BALLPOINT || pen == Pens.PENCIL
                if (hasLineStyles) {
                    PenRowLabel("Line style")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        for (style in 0..3) {
                            PenStyleButton(picked = lineStyle == style, width = 62, height = 32, onClick = {
                                lineStyle = style
                                settings.setPenLineStyle(pen, style)
                            }) {
                                Canvas(modifier = Modifier.size(40.dp, 8.dp)) { drawLineStyle(style) }
                            }
                        }
                    }
                }
                // Brush style, Paintbrush only: Smooth and Textured, a symbol each, no words (sheet 08b).
                if (pen == Pens.BRUSH) {
                    PenRowLabel("Brush style")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (style in 0..1) {
                            PenStyleButton(picked = brushStyle == style, width = 62, height = 32, onClick = {
                                brushStyle = style
                                settings.brushStyle = style
                            }) {
                                Canvas(modifier = Modifier.size(40.dp, 22.dp)) { drawBrushStyle(style) }
                            }
                        }
                    }
                }
                // Opacity: the Pencil (10 to 100%) and the Paintbrush (1 to 100%), item 18.4.
                if (pen == Pens.PENCIL) {
                    PenSliderRow("Opacity", pencilOpacity, 10, 100, "%", { pencilOpacity = it }) { settings.pencilOpacity = pencilOpacity }
                }
                if (pen == Pens.BRUSH) {
                    PenSliderRow("Opacity", brushOpacity, 1, 100, "%", { brushOpacity = it }) { settings.brushOpacity = brushOpacity }
                }
                // Size is always the last slider, right above the switches, on every pen (the designer),
                // so the other sliders (Taper, Tilt) come before it.
                // Taper: the Smooth brush only (the designer). 1 is the longest, finest point at both
                // ends, 5 an even stroke with round ends.
                if (pen == Pens.BRUSH && brushStyle == 0) {
                    PenSliderRow("Taper", taper, 1, Pens.BRUSH_TAPERS, "", { taper = it }) { settings.brushTaper = taper }
                }
                // Tilt: the Pencil's solid and thin tapered styles only. A slider in place of the pen's
                // own lean (the designer): 1 is upright, each step up is wider and lighter.
                val dashedPencil = pen == Pens.PENCIL && lineStyle >= 2
                if (pen == Pens.PENCIL && !dashedPencil) {
                    PenSliderRow("Tilt", tilt, 1, Pens.PENCIL_TILTS, "", { tilt = it }) { settings.pencilTiltStep = tilt }
                }
                if (pen == Pens.PENCIL) {
                    // The Pencil has ten set sizes (the designer); the slider shows 1 to 10.
                    PenSliderRow("Size", Pens.pencilSize(level), 1, Pens.PENCIL_LEVELS.size, "", { level = Pens.pencilLevel(it) }) {
                        settings.setPenLevel(pen, level)
                    }
                } else if (pen == Pens.BRUSH) {
                    // The Paintbrush has fifteen set sizes, spread evenly (the designer); both brush styles.
                    PenSliderRow("Size", Pens.brushSize(level), 1, Pens.BRUSH_SIZES, "", { level = Pens.brushLevel(it) }) {
                        settings.setPenLevel(pen, level)
                    }
                } else {
                    PenSliderRow("Size", level, 1, 100, "", { level = it }) { settings.setPenLevel(pen, level) }
                }

                // The same setting as the toolbar's first button (item 75): they always match.
                PenToggleRow("Straighten lines", straighten, onStraighten)
                // Not on the Ballpoint, and not on the Pencil's dashed and dotted styles (item 19).
                if (Pens.hasPressureSwitch(pen) && !dashedPencil) {
                    PenToggleRow("Pressure changes width", pressure) {
                        pressure = it
                        settings.pressureWidth = it
                    }
                }
                // Calligraphy's hand (item 18.1): L mirrors the nib for a left hand.
                if (pen == Pens.CALLIGRAPHY) {
                    PenHandRow(nibLeft) {
                        nibLeft = it
                        settings.calligraphyLeft = it
                    }
                }
                if (pen == Pens.BRUSH) {
                    PenToggleRow("Paint mixing", mixing) {
                        mixing = it
                        settings.paintMixing = it
                    }
                }

                // Quick color bar (item 8.5; the designer): the pen set's Recent and
                // Favorites rows, the eyedropper and the color wheel button. A tap gives the pen that color.
                QuickColorBar(
                    setName = ColorStore.PEN,
                    picked = color,
                    ask = ask,
                    onPick = { c ->
                        color = c
                        settings.setPenColor(pen, c)
                        onLook()
                    },
                    onEyedropper = onEyedropper,
                    onWheel = onWheel,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
    }
}

/** The small gray words over a row (sheet 08): 12 sp, 14 dp above and 6 dp under. */
@Composable
private fun PenRowLabel(text: String) {
    Text(text, color = PenPanelSub, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

/** A line style or brush style button: the picked one gets the gray box (sheets 08, 08b). */
@Composable
private fun PenStyleButton(picked: Boolean, width: Int, height: Int, onClick: () -> Unit, symbol: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(width.dp, height.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (picked) PenPanelPicked else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { symbol() }
}

/** The four line styles, 40 x 8, drawn as on sheet 08. */
private fun DrawScope.drawLineStyle(style: Int) {
    val u = size.width / 40f
    val y = size.height / 2
    when (style) {
        0 -> drawLine(PenPanelWords, Offset(0f, y), Offset(size.width, y), 3f * u)
        1 -> drawPath(
            Path().apply {
                moveTo(0f, 2.5f * u)
                lineTo(40f * u, 4f * u)
                lineTo(0f, 5.5f * u)
                close()
            },
            PenPanelWords,
        )
        2 -> for (i in 0 until 5) {
            val x = i * 8.6f * u
            drawLine(PenPanelWords, Offset(x, y), Offset(x + 5.6f * u, y), 3f * u)
        }
        else -> for (i in 0 until 7) {
            drawCircle(PenPanelWords, 1.5f * u, Offset((1.5f + i * 37f / 6f) * u, y))
        }
    }
}

/** The two brush style symbols, 40 x 22 (sheet 08b): Smooth is one swoosh, Textured three fanned lines. */
private fun DrawScope.drawBrushStyle(style: Int) {
    val u = size.width / 40f
    if (style == 0) {
        drawPath(
            Path().apply {
                moveTo(2f * u, 17f * u)
                cubicTo(12f * u, 17f * u, 16f * u, 4f * u, 38f * u, 5f * u)
                cubicTo(18f * u, 7f * u, 14f * u, 19f * u, 2f * u, 17f * u)
                close()
            },
            PenPanelWords,
        )
    } else {
        val from = Offset(4f * u, 11f * u)
        for (to in listOf(Offset(36f * u, 3f * u), Offset(37f * u, 11f * u), Offset(36f * u, 19f * u))) {
            drawLine(PenPanelWords, from, to, 2.4f * u, cap = StrokeCap.Round)
        }
    }
}

/** A switch row (sheets 08, 08b): 14 sp words, the panel's own 40 x 22 switch, bright violet when on. */
@Composable
internal fun PenToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = PenPanelWords, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(40.dp, 22.dp)
                .background(if (checked) PenPanelViolet else PenPanelTrack, RoundedCornerShape(11.dp))
                .padding(3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(modifier = Modifier.size(16.dp).background(Color.White, CircleShape))
        }
    }
}

/**
 * Calligraphy's "L/R" row (item 18.1): the switch's own copy of [PenToggleRow]. It is always
 * lit; the knob sits at the left for L and at the right for R.
 */
@Composable
internal fun PenHandRow(left: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!left) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("L/R", color = PenPanelWords, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(40.dp, 22.dp)
                .background(PenPanelViolet, RoundedCornerShape(11.dp))
                .padding(3.dp),
            contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd,
        ) {
            Box(modifier = Modifier.size(16.dp).background(Color.White, CircleShape))
        }
    }
}

/** A labeled slider row, as in the prototype: the label, then minus, the slider, its number, plus. */
@Composable
internal fun PenSliderRow(label: String, value: Int, min: Int, max: Int, suffix: String, onChange: (Int) -> Unit, onDone: () -> Unit) {
    PenRowLabel(label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        PenStepSign(plus = false) {
            if (value > min) {
                onChange(value - 1)
                onDone()
            }
        }
        PenSlider(value, min, max, onChange, onDone, Modifier.weight(1f))
        Text(
            text = "$value$suffix",
            color = PenPanelSub,
            fontSize = 14.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 4.dp).width(38.dp),
        )
        PenStepSign(plus = true) {
            if (value < max) {
                onChange(value + 1)
                onDone()
            }
        }
    }
}

/** Minus or plus beside a slider: an 18 dp sign, 8 dp from its neighbor, with a taller touch area. */
@Composable
private fun PenStepSign(plus: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(26.dp, 20.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        contentAlignment = if (plus) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Canvas(modifier = Modifier.size(18.dp)) {
            val a = size.width * 0.2f
            val b = size.width * 0.8f
            val mid = size.width / 2
            drawLine(PenPanelWords, Offset(a, mid), Offset(b, mid), 1.5.dp.toPx())
            if (plus) drawLine(PenPanelWords, Offset(mid, a), Offset(mid, b), 1.5.dp.toPx())
        }
    }
}

/**
 * A slider from [min] to [max], drawn like the prototype's: an 8 dp track, light up to the knob
 * and dark with a thin edge after it, and a 16 dp knob. Its number is shown beside it by
 * [PenSliderRow]. While dragging, the knob follows the finger smoothly and only the number snaps
 * to whole steps, as in the Fonts box.
 */
@Composable
private fun PenSlider(value: Int, min: Int, max: Int, onChange: (Int) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val density = LocalDensity.current
    val knob = with(density) { 8.dp.toPx() }
    val steps = max - min
    var width by remember { mutableIntStateOf(0) }
    fun valueAt(x: Float): Int {
        val span = (width - 2 * knob).coerceAtLeast(1f)
        return (min + ((x - knob) / span * steps).roundToInt()).coerceIn(min, max)
    }
    var dragX by remember { mutableStateOf<Float?>(null) }
    val knobX = dragX?.coerceIn(knob, (width - knob).coerceAtLeast(knob))
        ?: (knob + (width - 2 * knob).coerceAtLeast(0f) * (value - min) / steps)
    Canvas(
        modifier = modifier
            .height(20.dp)
            .onSizeChanged { width = it.width }
            .pointerInput(min, max) {
                detectTapGestures { offset ->
                    onChange(valueAt(offset.x))
                    onDone()
                }
            }
            .pointerInput(min, max) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragX = it.x
                        onChange(valueAt(it.x))
                    },
                    onDragEnd = {
                        dragX = null
                        onDone()
                    },
                    onDragCancel = {
                        dragX = null
                        onDone()
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragX = change.position.x
                        onChange(valueAt(change.position.x))
                    },
                )
            },
    ) {
        val y = size.height / 2
        val half = 4.dp.toPx()
        val round = CornerRadius(half, half)
        drawRoundRect(PenPanelTrackEmpty, Offset(0f, y - half), Size(size.width, 2 * half), round)
        drawRoundRect(PenPanelTrackEdge, Offset(0f, y - half), Size(size.width, 2 * half), round, style = Stroke(1.dp.toPx()))
        drawRoundRect(PenPanelWords, Offset(0f, y - half), Size(knobX, 2 * half), round)
        drawCircle(PenPanelWords, knob, Offset(knobX, y))
    }
}

/**
 * Sliver's own pen drawings (item 8.7): tall upright pens on a 28 x 52 grid, tip down. The body is
 * the panel's word color; the tip is filled with the pen's color and edged thinly in the word
 * color, so a black tip still shows on the dark panel.
 */
private fun DrawScope.drawPen(id: String, tip: Color, colorCone: Boolean = false) {
    val u = size.width / 28f
    val body = PenPanelWords
    val shade = PenPanelSub
    fun shape(vararg p: Float) = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        var i = 2
        while (i + 1 < p.size) {
            lineTo(p[i] * u, p[i + 1] * u)
            i += 2
        }
        close()
    }
    fun round(x0: Float, y0: Float, x1: Float, y1: Float, r: Float, color: Color) =
        drawRoundRect(color, Offset(x0 * u, y0 * u), Size((x1 - x0) * u, (y1 - y0) * u), CornerRadius(r * u, r * u))
    fun tipShape(path: Path) {
        drawPath(path, tip)
        drawPath(path, body, style = Stroke(0.9f * u))
    }
    when (id) {
        Pens.FOUNTAIN -> {
            round(9f, 2f, 19f, 30f, 3f, body)
            drawPath(shape(10f, 31.5f, 18f, 31.5f, 16.5f, 37f, 11.5f, 37f), shade)
            // The nib: a pointed leaf with a slit.
            tipShape(shape(11f, 38.5f, 17f, 38.5f, 18.5f, 43f, 14f, 51f, 9.5f, 43f))
            drawLine(body, Offset(14f * u, 43f * u), Offset(14f * u, 49f * u), 0.8f * u)
        }
        Pens.BALLPOINT -> {
            round(10.5f, 2f, 17.5f, 36f, 2.5f, body)
            // Its clip.
            round(18.3f, 5f, 19.8f, 17f, 0.7f, body)
            // In the favorites view the whole cone shows the pen's color, so a small tip's color
            // can be seen (the designer).
            val cone = shape(10.5f, 37.5f, 17.5f, 37.5f, 15.2f, 45.5f, 12.8f, 45.5f)
            if (colorCone) tipShape(cone) else drawPath(cone, shade)
            tipShape(shape(12.8f, 46.5f, 15.2f, 46.5f, 14f, 51f))
        }
        Pens.PENCIL -> {
            // Rubber end, then the six sided body with one edge showing.
            round(10f, 2f, 18f, 7f, 1.5f, shade)
            round(10f, 8.5f, 18f, 36f, 0.5f, body)
            drawLine(PenPanelFill, Offset(14f * u, 9.5f * u), Offset(14f * u, 35f * u), 0.8f * u)
            // The cut wood, then the lead.
            val cone = shape(10f, 37.5f, 18f, 37.5f, 15.4f, 45.5f, 12.6f, 45.5f)
            if (colorCone) tipShape(cone) else drawPath(cone, shade)
            tipShape(shape(12.6f, 46.5f, 15.4f, 46.5f, 14f, 51f))
        }
        Pens.CALLIGRAPHY -> {
            round(10f, 2f, 18f, 30f, 3f, body)
            drawPath(shape(10.5f, 31.5f, 17.5f, 31.5f, 19f, 37f, 9f, 37f), shade)
            // The wide chisel nib, cut at an angle (item 18.1).
            tipShape(shape(9f, 38.5f, 19f, 38.5f, 19f, 44f, 9f, 50.5f))
        }
        else -> {
            // Paintbrush: a slim handle, a ferrule, and bristles that come to a point.
            drawPath(shape(12.6f, 2f, 15.4f, 2f, 16.6f, 28f, 11.4f, 28f), body)
            round(11f, 29.5f, 17f, 35f, 0.8f, shade)
            val bristles = Path().apply {
                moveTo(10.8f * u, 36.5f * u)
                lineTo(17.2f * u, 36.5f * u)
                cubicTo(19f * u, 42f * u, 16f * u, 47f * u, 14f * u, 51f * u)
                cubicTo(12f * u, 47f * u, 9f * u, 42f * u, 10.8f * u, 36.5f * u)
                close()
            }
            tipShape(bristles)
        }
    }
}

/**
 * The favorites view (item 9; the designer): the saved pens in rows of five, each
 * the pen's own drawing with its tip in its color and its size under it, at the height the
 * panel's rows had. The one matching the current pen sits in the gray box. A tap picks it; a
 * long-press asks "Remove from favorites?" (Yes left, No right) under the pens, and a touch
 * anywhere else in the view cancels the question and does nothing else.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun FavoritesView(
    pens: List<FavoritePen>,
    current: FavoritePen,
    modifier: Modifier,
    onRemove: (FavoritePen) -> Unit,
    onPick: (FavoritePen) -> Unit,
) {
    var asking by remember { mutableStateOf<FavoritePen?>(null) }
    var box by remember { mutableStateOf(Rect.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BackHandler(enabled = asking != null) { asking = null }
    Column(
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (asking == null || box.contains(down.position + origin)) return@awaitEachGesture
                    asking = null
                    down.consume()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
            .padding(top = 12.dp),
    ) {
        if (pens.isEmpty()) {
            Text("No favorite pens yet. Tap the star to save one.", color = PenPanelSub, fontSize = 13.sp)
        }
        for (row in pens.chunked(5)) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (f in row) {
                    val picked = f.sameAs(current)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (picked) PenPanelPicked else Color.Transparent)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                hapticFeedbackEnabled = false,
                                onLongClick = { asking = f },
                                onClick = { onPick(f) },
                            )
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(modifier = Modifier.size(30.dp)) {
                            withTransform({
                                rotate(45f)
                                scale(0.66f, 0.66f)
                                translate(top = center.y - size.width * 26.5f / 28f)
                            }) { drawPen(f.pen, Color(f.color), colorCone = true) }
                        }
                        val shown = when (f.pen) {
                            Pens.PENCIL -> Pens.pencilSize(f.level)
                            Pens.BRUSH -> Pens.brushSize(f.level)
                            else -> f.level
                        }
                        Text("$shown", color = PenPanelWords, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                // Short rows keep the same cell width.
                repeat(5 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
        asking?.let { f ->
            Column(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { box = it.boundsInRoot() }
                    .clip(RoundedCornerShape(10.dp))
                    .background(PenPanelPicked)
                    .padding(12.dp),
            ) {
                Text("Remove from favorites?", color = PenPanelWords, fontSize = 14.sp)
                Row(modifier = Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FavoriteAskButton("Yes") {
                        onRemove(f)
                        asking = null
                    }
                    FavoriteAskButton("No") { asking = null }
                }
            }
        }
    }
}

@Composable
private fun FavoriteAskButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(72.dp, 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, PenPanelSub, RoundedCornerShape(18.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = PenPanelWords, fontSize = 14.sp)
    }
}

/**
 * The favorite pens button (the designer): Sliver's own coffee mug with three pens standing in
 * it, the handle on the left, an outline on a 24 x 24 grid.
 */
private fun DrawScope.drawMug() {
    val u = size.width / 24f
    val line = Stroke(1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val body = Path().apply {
        moveTo(8.5f * u, 11f * u)
        lineTo(19.5f * u, 11f * u)
        lineTo(19.5f * u, 19f * u)
        cubicTo(19.5f * u, 20.1f * u, 18.6f * u, 21f * u, 17.5f * u, 21f * u)
        lineTo(10.5f * u, 21f * u)
        cubicTo(9.4f * u, 21f * u, 8.5f * u, 20.1f * u, 8.5f * u, 19f * u)
        close()
    }
    drawPath(body, PenPanelWords, style = line)
    val handle = Path().apply {
        moveTo(8.5f * u, 13f * u)
        lineTo(7f * u, 13f * u)
        cubicTo(3.67f * u, 13f * u, 3.67f * u, 18f * u, 7f * u, 18f * u)
        lineTo(8.5f * u, 18f * u)
    }
    drawPath(handle, PenPanelWords, style = line)
    drawLine(PenPanelWords, Offset(11.5f * u, 11f * u), Offset(10f * u, 3.5f * u), 1.6f * u, cap = StrokeCap.Round)
    drawLine(PenPanelWords, Offset(14f * u, 11f * u), Offset(14f * u, 2.5f * u), 1.6f * u, cap = StrokeCap.Round)
    drawLine(PenPanelWords, Offset(16.5f * u, 11f * u), Offset(17.5f * u, 3.5f * u), 1.6f * u, cap = StrokeCap.Round)
}

/** The star on a 24 x 24 grid: an outline, or filled bright violet when the pen is a favorite. */
private fun DrawScope.drawFavoriteStar(filled: Boolean) {
    val u = size.width / 24f
    val p = floatArrayOf(12f, 3.5f, 14.6f, 8.8f, 20.4f, 9.6f, 16.2f, 13.7f, 17.2f, 19.5f, 12f, 16.8f, 6.8f, 19.5f, 7.8f, 13.7f, 3.6f, 9.6f, 9.4f, 8.8f)
    val star = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        var i = 2
        while (i < p.size) {
            lineTo(p[i] * u, p[i + 1] * u)
            i += 2
        }
        close()
    }
    val line = Stroke(1.6f * u, join = StrokeJoin.Round)
    if (filled) {
        drawPath(star, PenPanelViolet)
        drawPath(star, PenPanelViolet, style = line)
    } else {
        drawPath(star, PenPanelWords, style = line)
    }
}
