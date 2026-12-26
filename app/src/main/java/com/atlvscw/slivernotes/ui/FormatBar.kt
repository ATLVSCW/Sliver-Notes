package com.atlvscw.slivernotes.ui

import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.PageSetup
import com.atlvscw.slivernotes.note.TypedText
import com.atlvscw.slivernotes.proto.Paragraph
import com.atlvscw.slivernotes.storage.AddedFont
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.storage.FontStore
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// The formatting bar's and the Margins box's own copies of the panel colors (C.1), so the pen
// panels stay as they are.
private val BarFill = Color(0xFF2C2D36)
private val BarIcon = Color(0xFFF2F2F7)
private val BarLit = Color(0xFF4700B5)
private val BoxWords = Color(0xFFEDEDF3)
private val BoxSub = Color(0xFFA9AABB)
private val BoxTrack = Color(0xFF5A5B66)
private val BoxTrackEdge = Color(0xFF8D8E99)
private val BoxTrackEmpty = Color(0xFF3A3B45)
private val BoxViolet = Color(0xFF7319FF)
private val BoxLine = Color(0x33F2F2F7)

/**
 * The formatting bar's buttons after the close X, left to right (the designer;
 * new order the designer: the keyboard button first, Alignment after Strikethrough,
 * Bullets and Numbering after Indent).
 */
enum class FormatButton(val label: String) {
    /** Right after the X (the designer): turns the on-screen keyboard off and on. */
    Keyboard("On-screen keyboard"),
    Margins("Margins"),
    /** Where Text style was (the designer: it had no use): Copy, Paste, Select all, Cut. */
    Clipboard("Clipboard"),
    Font("Font"),
    Size("Size"),
    TextColor("Text color"),
    Bold("Bold"),
    Italic("Italic"),
    Underline("Underline"),
    Strikethrough("Strikethrough"),
    Alignment("Alignment"),
    Outdent("Outdent"),
    Indent("Indent"),
    Bullets("Bullets"),
    Numbering("Numbering"),
    Checklist("Checklist"),
}

/**
 * The formatting bar (master item 70; sheet 25; the designer's order): 42 dp, right under the
 * toolbar, in the toolbar's gray. A plain white close X on the left (the designer: no ring),
 * then the buttons, the first one under the toolbar's first icon. Margins, Clipboard, Font, Size
 * and Text color each open a box under the bar ([open] is the one open now) and are lit while it is
 * open. Bold, Italic, Underline and Strikethrough are lit while they are on in [shown], the
 * look at the cursor or of the selected words. The other buttons are shown in place; they do
 * nothing until their part of typing is built.
 */
@Composable
fun FormatBar(
    open: FormatButton?,
    shown: TypedText.Style?,
    onClose: () -> Unit,
    keyboardOff: Boolean = false,
    /** The alignment of the paragraph at the cursor, which the Alignment button shows (the designer). */
    align: Paragraph.Align? = null,
    /** Bullets are on at the cursor, which lights the Bullets button (the designer). */
    bullets: Boolean = false,
    /** Numbering is on at the cursor, which lights the Numbering button (the designer). */
    numbering: Boolean = false,
    /** Checklist is on at the cursor, which lights the Checklist button (the designer). */
    checklist: Boolean = false,
    onButton: (FormatButton) -> Unit,
) {
    val leftSide = LayoutSide.left
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .background(BarFill)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        // The Right layout (item 58): the bar is its own mirror image. The X is at the right end
        // and the buttons run from it to the left, every space the same as on the Left layout;
        // no drawing is turned around.
        horizontalArrangement = if (leftSide) Arrangement.Start else Arrangement.End,
    ) {
        val closeX: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                // 50.7 dp: the space from the X to the first button is BAR_GAP + 8 dp (the designer).
                .width(50.7.dp)
                .height(42.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
            contentAlignment = sided(Alignment.CenterStart),
        ) {
            // The X (the designer): its bottom resting on the bar's line (31 dp down), its top on
            // the line the top of Margins makes (11.2 dp down), grown up from the 22 dp X and
            // widened by half as much. Drawn in this 48 x 42 dp box, lines 1.83 dp thick.
            Canvas(modifier = Modifier.width(48.dp).height(42.dp)) {
                val d = 1.dp.toPx()
                val w = 1.833f * d
                drawLine(BarIcon, Offset(17.22f * d, 12.13f * d), Offset(30.78f * d, 30.08f * d), w, cap = StrokeCap.Round)
                drawLine(BarIcon, Offset(30.78f * d, 12.13f * d), Offset(17.22f * d, 30.08f * d), w, cap = StrokeCap.Round)
            }
        }
        }
        if (leftSide) closeX()
        for (button in if (leftSide) FormatButton.entries else FormatButton.entries.reversed()) {
            val built = when (button) {
                FormatButton.Margins, FormatButton.Font, FormatButton.Size, FormatButton.TextColor,
                FormatButton.Bold, FormatButton.Italic, FormatButton.Underline, FormatButton.Strikethrough,
                FormatButton.Clipboard, FormatButton.Keyboard, FormatButton.Alignment,
                FormatButton.Indent, FormatButton.Outdent, FormatButton.Bullets, FormatButton.Numbering,
                FormatButton.Checklist -> true
                else -> false
            }
            val lit = when (button) {
                FormatButton.Margins, FormatButton.Font, FormatButton.Size, FormatButton.TextColor,
                FormatButton.Clipboard, FormatButton.Alignment -> open == button
                FormatButton.Bold -> shown?.bold == true
                FormatButton.Italic -> shown?.italic == true
                FormatButton.Underline -> shown?.underline == true
                FormatButton.Strikethrough -> shown?.strike == true
                FormatButton.Bullets -> bullets
                FormatButton.Numbering -> numbering
                FormatButton.Checklist -> checklist
                else -> false
            }
            // As wide as the button's own drawing plus BAR_GAP, the drawing's ink in its middle,
            // so the space seen between every two buttons is the same (the designer).
            val slot = slotOf(button)
            Box(
                modifier = Modifier
                    .size((slot.ink + BAR_GAP).dp, 42.dp)
                    .then(
                        if (built) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onButton(button) },
                            )
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (lit) Box(modifier = Modifier.requiredSize(34.dp).background(BarLit, CircleShape))
                Box(modifier = Modifier.offset(x = (if (leftSide) slot.shift else -slot.shift).dp)) { FormatIcon(button, keyboardOff, align) }
            }
        }
        if (!leftSide) closeX()
    }
}

/**
 * The space seen between every two buttons of the bar, in dp (the designer: 18 was too close,
 * the lit B and I touched; 24 was picked from the picture Bar_spread_1.png).
 */
private const val BAR_GAP = 24f

/**
 * A button's drawing as seen: [ink] its width in dp, [shift] how far its 24 dp box moves so that
 * ink is in the middle of its place on the bar. Measured from the drawings as grown (growOf) and
 * the letters at their size (GLYPH_SP).
 */
private class Slot(val ink: Float, val shift: Float = 0f)

private fun slotOf(button: FormatButton): Slot = when (button) {
    FormatButton.Keyboard -> Slot(25.6f)
    FormatButton.Margins -> Slot(17.8f)
    FormatButton.Clipboard -> Slot(15.8f)
    FormatButton.Font -> Slot(17.7f, -0.55f)
    FormatButton.Size -> Slot(23.3f)
    FormatButton.TextColor -> Slot(21.1f, -0.15f)
    FormatButton.Bold -> Slot(11.9f, -0.15f)
    FormatButton.Italic -> Slot(9.6f)
    FormatButton.Underline -> Slot(14.8f)
    FormatButton.Strikethrough -> Slot(14f)
    FormatButton.Alignment -> Slot(21.4f)
    FormatButton.Outdent, FormatButton.Indent -> Slot(21.8f)
    FormatButton.Bullets -> Slot(22.6f, -0.5f)
    FormatButton.Numbering -> Slot(21f)
    FormatButton.Checklist -> Slot(18.8f)
}

/** A button's drawing: letters for the letter buttons, a few lines for the rest. */
@Composable
private fun FormatIcon(button: FormatButton, keyboardOff: Boolean, align: Paragraph.Align?) {
    // Every drawing is moved so its bottom sits on BAR_LINE; the letters sit on it by their baseline.
    val down = Modifier.offset(y = bottomShift(button).dp).size(24.dp)
    when (button) {
        // "Ft" and "Sz", and a paint bucket for the text color (the designer).
        FormatButton.Font -> Glyph("Ft")
        FormatButton.Size -> Glyph("Sz")
        FormatButton.Bold -> Glyph("B", bold = true)
        FormatButton.Italic -> Glyph("I", serif = true, italic = true)
        // Its underline drawn where it was before the letters grew (the designer).
        FormatButton.Underline -> UnderlineGlyph()
        FormatButton.Strikethrough -> Glyph("S", decoration = TextDecoration.LineThrough)
        FormatButton.Clipboard -> Canvas(modifier = down) { drawClipboard() }
        // The designer's drawing: a capital A whose crossbar is a thinner two-headed arrow.
        FormatButton.Alignment -> Canvas(modifier = down) { drawAlignA() }
        else -> Canvas(modifier = down) { drawFormatIcon(button, keyboardOff) }
    }
}

/**
 * The bar's line (the designer): every button sits on one imaginary line, bottoms lined up,
 * taller ones reaching higher, not each centered on its own. It is 22 down the 24 x 24 grid of
 * the drawings (31 dp down the bar; the designer: moved 2 dp lower; the designer picked this one). The letters' baseline goes on it.
 */
private const val BAR_LINE = 22f

/**
 * How far down a drawing moves (dp, on its 24 dp box) so its lowest ink sits right on top of
 * [BAR_LINE], neither crossing it nor standing off it (the designer). The lowest ink takes in
 * half the line's thickness (0.9) below a stroked edge.
 */
private fun bottomShift(button: FormatButton): Float = BAR_LINE - when (button) {
    FormatButton.Keyboard -> 18.9f
    FormatButton.Margins -> 21.9f
    FormatButton.TextColor -> 21.9f
    FormatButton.Clipboard -> 21.9f
    FormatButton.Alignment -> 21.4f
    FormatButton.Outdent, FormatButton.Indent -> 18.9f
    FormatButton.Bullets -> 18.3f
    FormatButton.Numbering -> 19.4f
    FormatButton.Checklist -> 20.9f
    else -> BAR_LINE
}

@Composable
private fun Glyph(
    text: String,
    bold: Boolean = false,
    italic: Boolean = false,
    serif: Boolean = false,
    decoration: TextDecoration? = null,
) {
    // Its baseline on the bar's line (BAR_LINE), in the same 24 dp box as the drawings.
    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.TopCenter) {
        GlyphText(text, bold, italic, serif, decoration)
    }
}

/** The letters' size and width once grown (see GlyphText). */
private const val GLYPH_SP = 27.85f // used as dp
private const val GLYPH_SCALE_X = 0.805f

/**
 * The Underline button: the grown U, and its underline where the 17 sp U had it (the designer):
 * 1.25 dp under the baseline, 0.83 dp thick, 14.8 dp wide.
 */
@Composable
private fun UnderlineGlyph() {
    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.TopCenter) {
        GlyphText("U", bold = false, italic = false, serif = false, decoration = null)
        Canvas(modifier = Modifier.size(24.dp)) {
            val u = size.width / 24f
            drawRect(BarIcon, Offset(4.6f * u, (BAR_LINE + 1.25f) * u), Size(14.8f * u, 0.83f * u))
        }
    }
}

@Composable
private fun GlyphText(
    text: String,
    bold: Boolean,
    italic: Boolean,
    serif: Boolean,
    decoration: TextDecoration?,
) {
    // In dp, not sp, so the tablet's font size setting does not make them bigger (Build 216 bug).
    val size = with(LocalDensity.current) { GLYPH_SP.dp.toSp() }
    Text(
        // The baseline is put right on BAR_LINE, moving the letters up or down as needed (Build
        // 216 bug: paddingFromBaseline only moves down, so the bigger letters sat 4 dp low).
        modifier = Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(Constraints())
            val base = placeable[FirstBaseline]
            val boxWidth = constraints.maxWidth
            layout(boxWidth, constraints.maxHeight) {
                placeable.place((boxWidth - placeable.width) / 2, BAR_LINE.dp.roundToPx() - base)
            }
        },
        text = text,
        color = BarIcon,
        // Grown up to the top line (the designer): capitals 19.8 dp tall (17 x 1.638), and
        // widened only 1.319 times, so drawn at 0.805 of their width.
        fontSize = size,
        style = TextStyle(textGeometricTransform = TextGeometricTransform(scaleX = GLYPH_SCALE_X)),
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        fontFamily = if (serif) FontFamily.Serif else FontFamily.Default,
        textDecoration = decoration,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * How a drawing grows (the designer, an approved picture): [sy] taller, [sx] = 1 + (sy - 1) / 2
 * wider, about the middle of its box and its lowest part's own bottom ([pivot], on the 24 grid),
 * so its bottom stays on BAR_LINE and its top touches the line the top of Margins makes.
 */
private class Grow(val sy: Float, val pivot: Float) {
    val sx: Float get() = 1f + (sy - 1f) / 2f
}

private val NoGrow = Grow(1f, 0f)

private fun growOf(button: FormatButton): Grow = when (button) {
    FormatButton.Keyboard -> Grow(1.5f, 18f)
    FormatButton.Outdent, FormatButton.Indent -> Grow(1.5f, 18f)
    FormatButton.Bullets -> Grow(1.72f, 17f)
    FormatButton.Numbering -> Grow(1.385f, 18.5f)
    FormatButton.Checklist -> Grow(1.125f, 20f)
    else -> NoGrow
}

/** The line drawings, on a 24 x 24 grid. */
private fun DrawScope.drawFormatIcon(button: FormatButton, keyboardOff: Boolean) {
    val u = size.width / 24f
    val w = 1.8f * u
    // Grown up to the top line (growOf); the lines and dots keep their thickness.
    val g = growOf(button)
    fun gx(x: Float) = 12f + (x - 12f) * g.sx
    fun gy(y: Float) = g.pivot + (y - g.pivot) * g.sy
    fun line(x0: Float, y0: Float, x1: Float, y1: Float) =
        drawLine(BarIcon, Offset(gx(x0) * u, gy(y0) * u), Offset(gx(x1) * u, gy(y1) * u), w, cap = StrokeCap.Round)
    fun box(x0: Float, y0: Float, x1: Float, y1: Float, stroke: Float = w) =
        drawRoundRect(
            BarIcon,
            Offset(gx(x0) * u, gy(y0) * u),
            Size((gx(x1) - gx(x0)) * u, (gy(y1) - gy(y0)) * u),
            CornerRadius(1.5f * u, 1.5f * u),
            style = Stroke(stroke),
        )
    fun dot(x: Float, y: Float, r: Float) = drawCircle(BarIcon, r * u, Offset(gx(x) * u, gy(y) * u))
    when (button) {
        FormatButton.TextColor -> {
            // A paint bucket (the designer): tipped, its paint level across it, a drop falling.
            line(10.5f, 5f, 18.5f, 13f)
            line(18.5f, 13f, 10.5f, 21f)
            line(10.5f, 21f, 2.5f, 13f)
            line(2.5f, 13f, 10.5f, 5f)
            line(10.5f, 5f, 8.5f, 3f)
            line(2.5f, 13f, 18.5f, 13f)
            val drop = Path().apply {
                moveTo(21f * u, 15.2f * u)
                cubicTo(21f * u, 15.2f * u, 19.3f * u, 17.4f * u, 19.3f * u, 18.6f * u)
                arcTo(Rect(19.3f * u, 16.9f * u, 22.7f * u, 20.3f * u), 180f, -180f, false)
                cubicTo(22.7f * u, 17.4f * u, 21f * u, 15.2f * u, 21f * u, 15.2f * u)
                close()
            }
            drawPath(drop, BarIcon)
        }
        FormatButton.Margins -> {
            // A page with its margins marked inside it.
            box(4f, 3f, 20f, 21f)
            box(8f, 7f, 16f, 17f, 1.1f * u)
        }
        FormatButton.Bullets -> {
            for (y in listOf(7f, 12f, 17f)) {
                dot(5f, y, 1.3f)
                line(9f, y, 20f, y)
            }
        }
        FormatButton.Numbering -> {
            for (y in listOf(7f, 12f, 17f)) {
                line(4f, y - 1.5f, 5.5f, y - 1.5f)
                line(5.5f, y - 1.5f, 5.5f, y + 1.5f)
                line(10f, y, 20f, y)
            }
        }
        FormatButton.Alignment -> {
            line(4f, 6f, 20f, 6f)
            line(4f, 10f, 14f, 10f)
            line(4f, 14f, 20f, 14f)
            line(4f, 18f, 14f, 18f)
        }
        FormatButton.Outdent, FormatButton.Indent -> {
            line(4f, 6f, 20f, 6f)
            line(11f, 10f, 20f, 10f)
            line(11f, 14f, 20f, 14f)
            line(4f, 18f, 20f, 18f)
            // The arrow: pointing out to the left for Outdent, in to the right for Indent.
            if (button == FormatButton.Outdent) {
                line(7.5f, 9.5f, 4.5f, 12f)
                line(4.5f, 12f, 7.5f, 14.5f)
            } else {
                line(4.5f, 9.5f, 7.5f, 12f)
                line(7.5f, 12f, 4.5f, 14.5f)
            }
        }
        FormatButton.Checklist -> {
            box(4f, 4f, 20f, 20f)
            line(8f, 12f, 11f, 15f)
            line(11f, 15f, 16.5f, 8.5f)
        }
        FormatButton.Keyboard -> {
            // A keyboard: its keys and space bar. Struck through while the on-screen keyboard is off.
            box(2.5f, 6f, 21.5f, 18f)
            for (x in listOf(6.5f, 10f, 13.5f, 17.5f)) dot(x, 10f, 0.9f)
            line(8f, 14.5f, 16f, 14.5f)
            if (keyboardOff) line(4f, 21f, 20f, 3f)
        }
        else -> Unit
    }
}

/**
 * A clipboard, like the one on the tablet's keyboard (the designer): a board with its clip at
 * the top, on a 24 x 24 grid.
 */
private fun DrawScope.drawClipboard() {
    val u = size.width / 24f
    drawRoundRect(
        BarIcon,
        Offset(5f * u, 4.5f * u),
        Size(14f * u, 16.5f * u),
        CornerRadius(2.5f * u, 2.5f * u),
        style = Stroke(1.8f * u),
    )
    drawRoundRect(BarIcon, Offset(8.5f * u, 2.5f * u), Size(7f * u, 4.5f * u), CornerRadius(1.5f * u, 1.5f * u))
}

/** Select all: a dashed box around a filled square, on a 24 x 24 grid. */
private fun DrawScope.drawSelectAll() {
    val u = size.width / 24f
    drawRoundRect(
        BarIcon,
        Offset(4f * u, 4f * u),
        Size(16f * u, 16f * u),
        CornerRadius(1.5f * u, 1.5f * u),
        style = Stroke(1.8f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f * u, 2.3f * u))),
    )
    drawRect(BarIcon, Offset(9f * u, 9f * u), Size(6f * u, 6f * u))
}

/**
 * Alignment lines (the designer): four lines, long and short in turn, set to the left, the
 * middle or the right of a 24 x 24 grid. Justify: all four lines long, the last one short.
 */
private fun DrawScope.drawAlign(align: Paragraph.Align) {
    val u = size.width / 24f
    for ((i, y) in listOf(6f, 10f, 14f, 18f).withIndex()) {
        val long = if (align == Paragraph.Align.JUSTIFY) i < 3 else i % 2 == 0
        val len = if (long) 16f else 10f
        val x0 = when (align) {
            Paragraph.Align.CENTER -> 12f - len / 2f
            Paragraph.Align.RIGHT -> 20f - len
            else -> 4f
        }
        drawLine(BarIcon, Offset(x0 * u, y * u), Offset((x0 + len) * u, y * u), 1.8f * u, cap = StrokeCap.Round)
    }
}

/**
 * The Alignment button (the designer's drawing): a capital A, its crossbar a thinner arrow
 * running out past both legs with a head at each end, on a 24 x 24 grid.
 */
private fun DrawScope.drawAlignA() {
    val u = size.width / 24f
    val leg = 1.8f * u
    val bar = 1.3f * u
    fun line(x0: Float, y0: Float, x1: Float, y1: Float, w: Float) =
        drawLine(BarIcon, Offset(x0 * u, y0 * u), Offset(x1 * u, y1 * u), w, cap = StrokeCap.Round)
    line(12f, 3.5f, 6.5f, 20.5f, leg)
    line(12f, 3.5f, 17.5f, 20.5f, leg)
    line(2f, 14f, 22f, 14f, bar)
    line(2f, 14f, 5f, 11f, bar)
    line(2f, 14f, 5f, 17f, bar)
    line(22f, 14f, 19f, 11f, bar)
    line(22f, 14f, 19f, 17f, bar)
}

/**
 * The Alignment button's own mini menu, right under the button (the designer): Left, Center,
 * Right, Justify, like the clipboard menu. A row sets the paragraph at the cursor, or the
 * selected paragraphs, and the menu closes.
 */
@Composable
fun AlignMenu(onPick: (Paragraph.Align) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .width(190.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the menu stay in the menu.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(vertical = 6.dp),
    ) {
        for ((label, way) in listOf(
            "Left" to Paragraph.Align.LEFT,
            "Center" to Paragraph.Align.CENTER,
            "Right" to Paragraph.Align.RIGHT,
            "Justify" to Paragraph.Align.JUSTIFY,
        )) {
            ClipRow(label, { onPick(way) }) {
                Canvas(modifier = Modifier.size(22.dp)) { drawAlign(way) }
            }
        }
    }
}

/** What a row of the clipboard menu does. */
enum class ClipAction { Copy, Paste, SelectAll, Cut }

/**
 * The clipboard button's own mini menu, right under the button (the designer):
 * Copy, Paste, Select all, Cut, in that order. There is never a floating bubble
 * over the words. A row does its job and the menu closes.
 */
@Composable
fun ClipboardMenu(onPick: (ClipAction) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .width(190.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the menu stay in the menu.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(vertical = 6.dp),
    ) {
        ClipRow("Copy", { onPick(ClipAction.Copy) }) {
            Icon(SliverIcons.Copy, contentDescription = null, tint = BarIcon, modifier = Modifier.size(22.dp))
        }
        ClipRow("Paste", { onPick(ClipAction.Paste) }) {
            Canvas(modifier = Modifier.size(22.dp)) { drawClipboard() }
        }
        ClipRow("Select all", { onPick(ClipAction.SelectAll) }) {
            Canvas(modifier = Modifier.size(22.dp)) { drawSelectAll() }
        }
        ClipRow("Cut", { onPick(ClipAction.Cut) }) {
            Icon(SliverIcons.Cut, contentDescription = null, tint = BarIcon, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun ClipRow(label: String, onTap: () -> Unit, icon: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Text(label, color = BoxWords, fontSize = 16.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    }
}

/**
 * The Margins box (the designer): a
 * small box right under the formatting bar, in the pen panels' look. Top, Bottom, Left and Right
 * sliders (0 to 3 inches in tenths), the Equal margins switch (Left and Right move together,
 * and Top and Bottom), the Tab slider (0.1 to 2 inches), the Line spacing slider (1.0 to 3.0).
 * It sets this note's page setup. Hanging indent is for the paragraph the cursor is in or the
 * selected paragraphs: [hanging] is that paragraph's state, null (shown dimmed) when no typing is
 * under way. Page header, its Name and Skip first page set the note's page header.
 * [words] is the note's word count, shown at the right end of the title row (item 96);
 * null shows nothing there.
 *
 * [onChange] is told the setup once a slider is let go or a switch is flipped; while a slider
 * is dragged only its number moves.
 */
@Composable
fun MarginsBox(
    setup: PageSetup,
    onChange: (PageSetup) -> Unit,
    hanging: Boolean?,
    onHanging: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    words: Int? = null,
) {
    // Tenths of an inch while a slider is dragged; the note takes them when it is let go.
    var top by remember(setup) { mutableIntStateOf(tenths(setup.top)) }
    var bottom by remember(setup) { mutableIntStateOf(tenths(setup.bottom)) }
    var left by remember(setup) { mutableIntStateOf(tenths(setup.left)) }
    var right by remember(setup) { mutableIntStateOf(tenths(setup.right)) }
    var tab by remember(setup) { mutableIntStateOf(tenths(setup.tab)) }
    var spacing by remember(setup) { mutableIntStateOf((setup.spacing * 10f).roundToInt()) }
    val equal = setup.equal
    // The header's name as typed in this box, with its cursor (the designer: a tap in the
    // name did not move the cursor, so the box places it itself, below).
    var field by remember { mutableStateOf(TextFieldValue(setup.headerName, TextRange(setup.headerName.length))) }
    val name = field.text
    var nameLaid by remember { mutableStateOf<TextLayoutResult?>(null) }
    val nameFocus = remember { FocusRequester() }
    val latestSetup by rememberUpdatedState(setup)
    LaunchedEffect(name) {
        if (name.trim() != latestSetup.headerName) {
            delay(700)
            if (name.trim() != latestSetup.headerName) onChange(latestSetup.copy(headerName = name.trim()))
        }
    }
    fun send(equalNow: Boolean = equal) {
        onChange(
            setup.copy(
                top = top * PageSetup.INCH / 10f,
                bottom = bottom * PageSetup.INCH / 10f,
                left = left * PageSetup.INCH / 10f,
                right = right * PageSetup.INCH / 10f,
                equal = equalNow,
                tab = tab * PageSetup.INCH / 10f,
                spacing = spacing / 10f,
            ),
        )
    }
    Column(
        modifier = modifier
            .width(300.dp)
            .heightIn(max = 520.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the box stay in the box.
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = BoxWords, modifier = Modifier.size(20.dp))
            }
            Text("Margins", color = BoxWords, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
            // The note's word count, in the title's white and smaller, so a long count fits.
            if (words != null) {
                Spacer(Modifier.weight(1f))
                Text(
                    String.format(Locale.US, "%,d", words) + if (words == 1) " word" else " words",
                    color = BoxWords,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        MarginSlider("Top", top, 0, 30, inches(top), { top = it; if (equal) bottom = it }, { send() })
        MarginSlider("Bottom", bottom, 0, 30, inches(bottom), { bottom = it; if (equal) top = it }, { send() })
        MarginSlider("Left", left, 0, 30, inches(left), { left = it; if (equal) right = it }, { send() })
        MarginSlider("Right", right, 0, 30, inches(right), { right = it; if (equal) left = it }, { send() })
        BoxDivider()
        BoxSwitch("Equal margins", equal) { on ->
            // Turned on: Bottom takes Top's number and Right takes Left's.
            if (on) {
                bottom = top
                right = left
            }
            send(on)
        }
        BoxDivider()
        MarginSlider("Tab", tab, 1, 20, inches(tab), { tab = it }, { send() })
        BoxSwitch("Hanging indent", hanging == true, dimmed = hanging == null) { on -> onHanging(on) }
        BoxDivider()
        MarginSlider("Line spacing", spacing, 10, 30, String.format(Locale.US, "%.1f", spacing / 10f), { spacing = it }, { send() })
        BoxDivider()
        // The page header: the name and the page number at the top right
        // of every page. The name is the one thing typed in this box; the note takes it a
        // moment after the typing stops, and on Done.
        BoxSwitch("Page header", setup.header) { on -> onChange(setup.copy(header = on, headerName = name.trim())) }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).alpha(if (setup.header) 1f else 0.4f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Name", color = BoxWords, fontSize = 14.sp, modifier = Modifier.width(62.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .background(BoxTrackEmpty, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                // The cursor's handle is Sliver purple, like the one in the note (the designer);
                // the color behind selected letters stays as it was.
                val handles = TextSelectionColors(
                    handleColor = SliverColors.SliverPurple,
                    backgroundColor = LocalTextSelectionColors.current.backgroundColor,
                )
                CompositionLocalProvider(LocalTextSelectionColors provides handles) {
                    BasicTextField(
                        value = field,
                        onValueChange = { v ->
                            val words = v.text.replace('\n', ' ').take(60)
                            field = if (words == v.text) v else v.copy(text = words)
                        },
                        enabled = setup.header,
                        singleLine = true,
                        textStyle = TextStyle(color = BoxWords, fontSize = 14.sp),
                        cursorBrush = SolidColor(BoxWords),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (name.trim() != latestSetup.headerName) onChange(latestSetup.copy(headerName = name.trim()))
                        }),
                        onTextLayout = { nameLaid = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(nameFocus)
                            // One short tap, by finger or pen, puts the cursor where it landed
                            // (the designer). It only watches: a hold and a double tap are left
                            // to the field, as before.
                            .pointerInput(setup.header) {
                                if (!setup.header) return@pointerInput
                                var lastTap = 0L
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
                                    val short = up.uptimeMillis - down.uptimeMillis < 300L
                                    val second = down.uptimeMillis - lastTap < 400L
                                    lastTap = up.uptimeMillis
                                    if (!short || second) return@awaitEachGesture
                                    val at = nameLaid?.getOffsetForPosition(up.position) ?: field.text.length
                                    field = field.copy(selection = TextRange(at.coerceIn(0, field.text.length)))
                                    try {
                                        nameFocus.requestFocus()
                                    } catch (e: IllegalStateException) {
                                        // Not on the screen any more.
                                    }
                                }
                            },
                    )
                }
            }
        }
        // How it will look on a page.
        Text(
            text = (name.trim() + " 1").trim(),
            color = BoxSub,
            fontSize = 13.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).alpha(if (setup.header) 1f else 0.4f),
        )
        BoxSwitch("Skip first page", setup.headerSkipFirst, dimmed = !setup.header) { on ->
            onChange(setup.copy(headerSkipFirst = on, headerName = name.trim()))
        }
    }
}

/**
 * The margins a new note starts with (the designer): the Margins
 * box's own four sliders and its Equal margins switch, in the same look, opened from the slide
 * drawer's "Page size and style for new notes" row. [onChange] is told once a slider is let go
 * or the switch is flipped.
 */
@Composable
fun NewNoteMarginsBox(
    setup: PageSetup,
    onChange: (PageSetup) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var top by remember(setup) { mutableIntStateOf(tenths(setup.top)) }
    var bottom by remember(setup) { mutableIntStateOf(tenths(setup.bottom)) }
    var left by remember(setup) { mutableIntStateOf(tenths(setup.left)) }
    var right by remember(setup) { mutableIntStateOf(tenths(setup.right)) }
    val equal = setup.equal
    fun send(equalNow: Boolean = equal) {
        onChange(
            setup.copy(
                top = top * PageSetup.INCH / 10f,
                bottom = bottom * PageSetup.INCH / 10f,
                left = left * PageSetup.INCH / 10f,
                right = right * PageSetup.INCH / 10f,
                equal = equalNow,
            ),
        )
    }
    Column(
        modifier = modifier
            .width(300.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the box stay in the box.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = BoxWords, modifier = Modifier.size(20.dp))
            }
            Text(
                "Margins for new notes",
                color = BoxWords,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        MarginSlider("Top", top, 0, 30, inches(top), { top = it; if (equal) bottom = it }, { send() })
        MarginSlider("Bottom", bottom, 0, 30, inches(bottom), { bottom = it; if (equal) top = it }, { send() })
        MarginSlider("Left", left, 0, 30, inches(left), { left = it; if (equal) right = it }, { send() })
        MarginSlider("Right", right, 0, 30, inches(right), { right = it; if (equal) left = it }, { send() })
        BoxDivider()
        BoxSwitch("Equal margins", equal) { on ->
            // Turned on: Bottom takes Top's number and Right takes Left's.
            if (on) {
                bottom = top
                right = left
            }
            send(on)
        }
    }
}

private fun tenths(points: Float): Int = (points / PageSetup.INCH * 10f).roundToInt()

private fun inches(tenths: Int): String = String.format(Locale.US, "%.1f in", tenths / 10f)

@Composable
private fun BoxDivider() {
    Box(modifier = Modifier.padding(top = 12.dp).fillMaxWidth().height(1.dp).background(BoxLine))
}

/** A switch row, the pen panels' own 40 x 22 switch, bright violet when on. [dimmed]: shown in place, not built yet. */
@Composable
private fun BoxSwitch(label: String, checked: Boolean, dimmed: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .alpha(if (dimmed) 0.4f else 1f)
            .then(
                if (dimmed) {
                    Modifier
                } else {
                    Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!checked) }
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = BoxWords, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(40.dp, 22.dp)
                .background(if (checked) BoxViolet else BoxTrack, RoundedCornerShape(11.dp))
                .padding(3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(modifier = Modifier.size(16.dp).background(Color.White, CircleShape))
        }
    }
}

/** One slider row as on the designer's mock: the label on the left, the slider, its number on the right. */
@Composable
private fun MarginSlider(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    shown: String,
    onChange: (Int) -> Unit,
    onDone: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = BoxWords, fontSize = 14.sp, lineHeight = 16.sp, modifier = Modifier.width(62.dp))
        BoxSlider(value, min, max, onChange, onDone, Modifier.weight(1f))
        Text(
            text = shown,
            color = BoxSub,
            fontSize = 14.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 6.dp).width(46.dp),
        )
    }
}

/**
 * The pen panels' slider, its own copy (PenPanel.kt PenSlider): an 8 dp track, light up to the
 * knob and dark with a thin edge after it, and a 16 dp knob in the middle of the track. While
 * dragging, the knob follows the finger smoothly and only the number snaps to whole steps.
 */
@Composable
private fun BoxSlider(value: Int, min: Int, max: Int, onChange: (Int) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val density = LocalDensity.current
    val knob = with(density) { 8.dp.toPx() }
    val steps = (max - min).coerceAtLeast(1)
    // The newest of each, since the touch code below is kept from one drawing to the next.
    val latestChange by rememberUpdatedState(onChange)
    val latestDone by rememberUpdatedState(onDone)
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
                    latestChange(valueAt(offset.x))
                    latestDone()
                }
            }
            .pointerInput(min, max) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragX = it.x
                        latestChange(valueAt(it.x))
                    },
                    onDragEnd = {
                        dragX = null
                        latestDone()
                    },
                    onDragCancel = {
                        dragX = null
                        latestDone()
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragX = change.position.x
                        latestChange(valueAt(change.position.x))
                    },
                )
            },
    ) {
        val y = size.height / 2
        val half = 4.dp.toPx()
        val round = CornerRadius(half, half)
        drawRoundRect(BoxTrackEmpty, Offset(0f, y - half), Size(size.width, 2 * half), round)
        drawRoundRect(BoxTrackEdge, Offset(0f, y - half), Size(size.width, 2 * half), round, style = Stroke(1.dp.toPx()))
        drawRoundRect(BoxWords, Offset(0f, y - half), Size(knobX, 2 * half), round)
        drawCircle(BoxWords, knob, Offset(knobX, y))
    }
}

/**
 * The top row of a box under the formatting bar: a plain close X on the left, then the title.
 * [after], when a box has one, takes the rest of the row (the Font box's font in use).
 */
@Composable
private fun BoxTop(title: String, onClose: () -> Unit, after: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null) {
    Row(modifier = if (after != null) Modifier.fillMaxWidth() else Modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SliverIcons.Close, contentDescription = "Close", tint = BoxWords, modifier = Modifier.size(20.dp))
        }
        Text(title, color = BoxWords, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp))
        after?.invoke(this)
    }
}

/**
 * The Font box under the formatting bar (item 70), in the Margins box's look: the built-in
 * fonts, then the fonts added in the Fonts box, each name in its own font, the one in use
 * marked. [picked] is the font at the cursor or of the selected words. The star beside the title
 * (item 65; the designer) shows only the favorite fonts while it is on; a long-press on a font
 * makes it a favorite or takes that back. They are the same favorites as the Fonts box's.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun FontBox(picked: String, onPick: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var added by remember { mutableStateOf<List<AddedFont>>(emptyList()) }
    // Each added font's own face, for showing its name in it.
    var families by remember { mutableStateOf<Map<String, FontFamily>>(emptyMap()) }
    var fontsRead by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val list = withContext(Dispatchers.IO) {
            try {
                FontStore(context).list()
            } catch (_: Exception) {
                emptyList()
            }
        }
        val faces = withContext(Dispatchers.IO) {
            list.mapNotNull { font ->
                try {
                    font.id to FontFamily(Typeface.createFromFile(font.file))
                } catch (_: RuntimeException) {
                    null
                }
            }.toMap()
        }
        added = list
        families = faces
        fontsRead = true
    }
    // The favorite fonts, read from the fonts folder; saved there with every change, one save
    // after the other, also when the box is closed right away.
    var favorites by remember { mutableStateOf<List<String>>(emptyList()) }
    var favoritesRead by remember { mutableStateOf(false) }
    var favoritesOnly by remember { mutableStateOf(false) }
    val favoriteScope = rememberCoroutineScope()
    val favoriteSaves = remember { Mutex() }
    LaunchedEffect(Unit) {
        favorites = withContext(Dispatchers.IO) { FontStore(context).favorites() }
        favoritesRead = true
    }
    fun toggleFavorite(id: String) {
        if (!favoritesRead) return
        val now = if (id in favorites) favorites - id else favorites + id
        favorites = now
        favoriteScope.launch {
            withContext(NonCancellable) {
                favoriteSaves.withLock { withContext(Dispatchers.IO) { FontStore(context).setFavorites(now) } }
            }
        }
    }
    // The list opens with the font in use in view, in the middle where it can be (the designer;
    // the drawer's Fonts box does the same, ui/FontsBox.kt). Once for each opening, when the
    // added fonts have been read, and when the star is tapped; picking a font does not move it.
    val fontScroll = rememberScrollState()
    val fontDensity = LocalDensity.current
    LaunchedEffect(fontsRead, favoritesOnly) {
        if (!fontsRead) return@LaunchedEffect
        val every = FontStore.BUILT_IN + added.map { it.id }
        val ids = if (favoritesOnly) favorites.filter { it in every } else every
        val index = ids.indexOf(picked)
        if (index < 0) return@LaunchedEffect
        // Two frames, so the list with the added fonts in it has been measured.
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        val row = with(fontDensity) { 40.dp.toPx() }
        val shown = ids.size * row - fontScroll.maxValue
        fontScroll.scrollTo((index * row - (shown - row) / 2f).toInt().coerceAtLeast(0))
    }
    Column(
        modifier = modifier
            .width(260.dp)
            .heightIn(max = 420.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the box stay in the box.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        // The font in use, in a box beside the title (the designer, a marked picture of
        // Build 340: "put the one it is set on in a box here"): its name in its own font, in a
        // thin outlined box that takes the rest of the row. Never filled.
        val inUse = if (picked in FontStore.BUILT_IN) picked else added.firstOrNull { it.id == picked }?.name
        val inUseFamily = when (picked) {
            "Serif" -> FontFamily.Serif
            "Mono" -> FontFamily.Monospace
            FontStore.DEFAULT -> FontFamily.Default
            else -> families[picked] ?: FontFamily.Default
        }
        BoxTop("Font", onClose) {
            // The star, as the Pen panel's: a light outline when off, violet when on. No fill behind it.
            Box(
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(28.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { favoritesOnly = !favoritesOnly },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(22.dp)) { drawFontStar(favoritesOnly) }
            }
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .weight(1f)
                    .height(30.dp)
                    .border(1.dp, BoxSub, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = inUse ?: "",
                    color = BoxWords,
                    fontSize = 14.sp,
                    fontFamily = inUseFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(fontScroll)) {
            val every = FontStore.BUILT_IN.map { it to it } + added.map { it.id to it.name }
            // Only the favorites, in the order they were made favorites; else every font in its usual place.
            val rows = if (favoritesOnly) favorites.mapNotNull { id -> every.firstOrNull { it.first == id } } else every
            if (rows.isEmpty() && favoritesRead && fontsRead) {
                Text(
                    text = "No favorite fonts yet. Press and hold a font to make it one.",
                    color = BoxSub,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
            for ((id, name) in rows) {
                val family = when (id) {
                    "Serif" -> FontFamily.Serif
                    "Mono" -> FontFamily.Monospace
                    FontStore.DEFAULT -> FontFamily.Default
                    else -> families[id] ?: FontFamily.Default
                }
                val on = id == picked
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (on) BoxTrackEmpty else Color.Transparent)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            hapticFeedbackEnabled = false,
                            onLongClick = { toggleFavorite(id) },
                            onClick = { onPick(id) },
                        )
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (id in favorites) {
                        Icon(SliverIcons.Star, contentDescription = "Favorite", tint = BoxWords, modifier = Modifier.padding(end = 8.dp).size(14.dp))
                    }
                    Text(
                        text = name,
                        color = BoxWords,
                        fontSize = 16.sp,
                        fontFamily = family,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (on) Icon(SliverIcons.Check, contentDescription = "In use", tint = BoxWords, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** The Font box's star on a 24 x 24 grid, drawn as the Pen panel's: an outline, or filled bright violet when [on]. */
private fun DrawScope.drawFontStar(on: Boolean) {
    val u = size.width / 24f
    val p = floatArrayOf(12f, 3.5f, 14.6f, 8.8f, 20.4f, 9.6f, 16.2f, 13.7f, 17.2f, 19.5f, 12f, 16.8f, 6.8f, 19.5f, 7.8f, 13.7f, 3.6f, 9.6f, 9.4f, 8.8f)
    val star = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        for (i in 2 until p.size step 2) lineTo(p[i] * u, p[i + 1] * u)
        close()
    }
    val line = Stroke(1.6f * u, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    if (on) drawPath(star, BoxViolet)
    drawPath(star, if (on) BoxViolet else BoxWords, style = line)
}

/**
 * The Size box under the formatting bar (item 70): sizes 1 to 64, with a minus and a plus for
 * single steps. [size] is the size at the cursor or of the selected words.
 */
@Composable
fun SizeBox(size: Int, onSize: (Int) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var value by remember(size) { mutableIntStateOf(size.coerceIn(1, 64)) }
    Column(
        modifier = modifier
            .width(300.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the box stay in the box.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BoxTop("Size", onClose)
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StepGlyph(plus = false) {
                if (value > 1) {
                    value--
                    onSize(value)
                }
            }
            BoxSlider(value, 1, 64, { value = it }, { onSize(value) }, Modifier.weight(1f).padding(horizontal = 4.dp))
            StepGlyph(plus = true) {
                if (value < 64) {
                    value++
                    onSize(value)
                }
            }
            Text(
                text = "$value",
                color = BoxSub,
                fontSize = 14.sp,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(28.dp),
            )
        }
    }
}

/** The Size box's minus or plus: one size down or up. */
@Composable
private fun StepGlyph(plus: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val w = 2.dp.toPx()
            val mid = size.width / 2
            drawLine(BarIcon, Offset(0f, mid), Offset(size.width, mid), w, cap = StrokeCap.Round)
            if (plus) drawLine(BarIcon, Offset(mid, 0f), Offset(mid, size.height), w, cap = StrokeCap.Round)
        }
    }
}

/**
 * The Text color box under the formatting bar (item 70: the color wheel and favorites, black
 * by default), laid out like the Fonts box's Color rows. Top: black and
 * white, which are always there, the color wheel, then the pens' four newest recent colors.
 * Bottom: the pens' first seven favorite colors. A place with no color yet is a dashed ring.
 * [color] is the color at the cursor or of the selected words.
 */
@Composable
fun TextColorBox(color: Int, onColor: (Int) -> Unit, onWheel: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val set = remember { ColorStore.set(context, ColorStore.PEN) }
    val opaque = 0xFF000000.toInt()
    val now = color or opaque
    val fixed = listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
    val favorites = set.favorites.map { it or opaque }.take(7)
    val recents = set.recent.map { it or opaque }.filter { it !in fixed }.take(4)
    // The color in use, when no other dot shows it, stands first among the recents.
    val after = if (now in fixed + recents + favorites) recents else listOf(now) + recents.take(3)
    Column(
        modifier = modifier
            .width(304.dp)
            .background(BarFill, RoundedCornerShape(12.dp))
            // Touches on the box stay in the box.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BoxTop("Text color", onClose)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (c in fixed) TextColorDot(c, now) { onColor(c) }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onWheel),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawWheelButton() }
            }
            // An empty recent place opens the color wheel.
            for (slot in 0 until 4) {
                val c = after.getOrNull(slot)
                TextColorDot(c, now) { if (c != null) onColor(c) else onWheel() }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Favorites", color = BoxSub, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (slot in 0 until 7) {
                val c = favorites.getOrNull(slot)
                TextColorDot(c, now) { if (c != null) onColor(c) }
            }
        }
    }
}

/**
 * One color of the Text color box: a dot with a thin line around it (so black shows on the
 * dark box), a bright violet ring when it is the color in use, a dashed ring when empty.
 */
@Composable
private fun TextColorDot(color: Int?, picked: Int, onClick: () -> Unit) {
    val on = color != null && (color or 0xFF000000.toInt()) == picked
    Box(
        modifier = Modifier
            .size(34.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .drawBehind {
                val center = Offset(size.width / 2, size.height / 2)
                if (on) drawCircle(BoxViolet, size.minDimension / 2 - 1.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                val r = size.minDimension / 2 - 4.dp.toPx()
                if (color == null) {
                    val dash = 3.dp.toPx()
                    drawCircle(
                        BoxTrackEdge,
                        r - 0.75.dp.toPx(),
                        center,
                        style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                    )
                } else {
                    drawCircle(Color(color or 0xFF000000.toInt()), r, center)
                    drawCircle(BoxTrackEdge, r - 0.5.dp.toPx(), center, style = Stroke(1.dp.toPx()))
                }
            },
    )
}
