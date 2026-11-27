package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.ColorStore

// The bar's own copies of the panel colors (C.1), so the panels that show it stay as they are.
private val BarWords = Color(0xFFEDEDF3)
private val BarSub = Color(0xFFA9AABB)
private val BarPicked = Color(0xFF43444F)
private val BarEmpty = Color(0xFF5A5B66)
private val BarViolet = Color(0xFF7F00FF)

/**
 * The question the bar is asking, if any ("Add to favorites?" and so on), and where its box is,
 * so a touch anywhere else can cancel it ([quickColorAskGuard]).
 */
class QuickColorAsk {
    /** The color long-pressed, and true when it came from the Favorites row. */
    var pending by mutableStateOf<Pair<Int, Boolean>?>(null)
    internal var box = Rect.Zero
    internal var origin = Offset.Zero
}

/**
 * Goes on the panel that holds the bar. While the bar asks its question, a touch anywhere on the
 * panel outside the question's box cancels it and does nothing else, as if nothing had been tried
 * (the designer). A touch on the page closes the panel, which cancels it too.
 */
fun Modifier.quickColorAskGuard(ask: QuickColorAsk): Modifier = this
    .onGloballyPositioned { ask.origin = it.positionInRoot() }
    .pointerInput(ask) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (ask.pending == null) return@awaitEachGesture
            if (ask.box.contains(down.position + ask.origin)) return@awaitEachGesture
            ask.pending = null
            down.consume()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * The quick color bar (item 8.5; the designer, a designer override, issue #38).
 *
 * Two rows take turns in one place, switched only by the two small outlined rectangles under it,
 * "Recent" and "Favorites" (no symbols, no swipe). The picked rectangle is filled with the same
 * lighter gray as the picked pen; the other is outlined only.
 * 1. Recent: 7 colors, newest first, then the eyedropper and the color wheel button, then [extras]
 *    (the color picker's gray and white buttons).
 * 2. Favorites: up to 9 colors and nothing else.
 *
 * A tap on a color calls [onPick]. A long-press on a recent color asks "Add to favorites?", and on
 * a favorite "Remove from favorites?", in a small box just under the bar, never over the colors,
 * with Yes on the left and No on the right (C.7). A touch off the box cancels it ([QuickColorAsk]).
 * The picked color has a 2 dp bright violet ring in both rows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuickColorBar(
    setName: String,
    picked: Int?,
    ask: QuickColorAsk,
    onPick: (Int) -> Unit,
    onEyedropper: (() -> Unit)?,
    onWheel: () -> Unit,
    modifier: Modifier = Modifier,
    dot: Dp = 28.dp,
    gap: Dp = 6.dp,
    extras: @Composable RowScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val set = remember(setName) { ColorStore.set(context, setName) }
    val favorites = set.showFavorites.value
    BackHandler(enabled = ask.pending != null) { ask.pending = null }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.height(dot + 8.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val colors = if (favorites) set.favorites else set.recent
            val slots = if (favorites) ColorStore.FAVORITE_SLOTS else ColorStore.RECENT_SLOTS
            for (slot in 0 until slots) {
                val c = colors.getOrNull(slot)
                Canvas(
                    modifier = Modifier.size(dot).then(
                        if (c == null) {
                            Modifier
                        } else {
                            Modifier.combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                hapticFeedbackEnabled = false,
                                onClick = { onPick(c) },
                                onLongClick = { ask.pending = c to favorites },
                            )
                        },
                    ),
                ) {
                    val r = size.minDimension / 2
                    if (c == null) {
                        val dash = 3.dp.toPx()
                        drawCircle(
                            BarEmpty,
                            r - 0.75.dp.toPx(),
                            style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                        )
                    } else {
                        drawCircle(Color(c), r)
                        drawCircle(Color.White.copy(alpha = 0.15f), r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
                        if (picked != null && c or 0xFF000000.toInt() == picked or 0xFF000000.toInt()) {
                            drawCircle(BarViolet, r + 3.dp.toPx(), style = Stroke(2.dp.toPx()))
                        }
                    }
                }
            }
            if (!favorites) {
                if (onEyedropper != null) {
                    Box(
                        modifier = Modifier
                            .size(dot + 4.dp)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onEyedropper),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(dot - 6.dp)) { drawEyedropper() }
                    }
                }
                Box(
                    modifier = Modifier
                        .size(dot)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onWheel),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(dot - 4.dp)) { drawWheelButton() }
                }
                extras()
            }
        }

        // "Recent" and "Favorites": small rectangles that add little to the panel, each with a
        // taller touch area than it looks.
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BarSwitch("Recent", !favorites) {
                ask.pending = null
                ColorStore.showFavorites(context, setName, false)
            }
            BarSwitch("Favorites", favorites) {
                ask.pending = null
                ColorStore.showFavorites(context, setName, true)
            }
        }

        ask.pending?.let { (color, fromFavorites) ->
            val full = !fromFavorites && set.favorites.size >= ColorStore.FAVORITE_SLOTS && color !in set.favorites
            val already = !fromFavorites && color in set.favorites
            val words = when {
                fromFavorites -> "Remove from favorites?"
                already -> "Already in favorites"
                full -> "Favorites are full. Remove one first."
                else -> "Add to favorites?"
            }
            Column(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { ask.box = it.boundsInRoot() }
                    .clip(RoundedCornerShape(10.dp))
                    .background(BarPicked)
                    .padding(12.dp),
            ) {
                Text(words, color = BarWords, fontSize = 14.sp)
                Row(modifier = Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (already || full) {
                        AskButton("OK") { ask.pending = null }
                    } else {
                        AskButton("Yes") {
                            if (fromFavorites) {
                                ColorStore.removeFavorite(context, setName, color)
                            } else {
                                ColorStore.addFavorite(context, setName, color)
                            }
                            ask.pending = null
                        }
                        AskButton("No") { ask.pending = null }
                    }
                }
            }
        }
    }
}

@Composable
private fun BarSwitch(label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .height(22.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(if (on) BarPicked else Color.Transparent)
                .border(1.dp, BarPicked, RoundedCornerShape(5.dp))
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = if (on) BarWords else BarSub, fontSize = 11.sp, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun AskButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(72.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, BarSub, RoundedCornerShape(18.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = BarWords, fontSize = 14.sp)
    }
}

/** The color wheel button: the full rainbow circle (the designer: "It's familiar"). */
internal fun DrawScope.drawWheelButton() {
    rotate(-90f) {
        drawCircle(
            Brush.sweepGradient(
                listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
            ),
        )
    }
}

/** Sliver's own eyedropper symbol on a 22 x 22 grid: a slanted dropper, bulb at the top right. */
internal fun DrawScope.drawEyedropper() {
    val u = size.width / 22f
    // The glass tube, from the collar down to the tip.
    val tube = Path().apply {
        moveTo(12.2f * u, 7.6f * u)
        lineTo(4.4f * u, 15.4f * u)
        lineTo(3.4f * u, 18.6f * u)
        lineTo(6.6f * u, 17.6f * u)
        lineTo(14.4f * u, 9.8f * u)
    }
    drawPath(tube, BarWords, style = Stroke(1.6f * u, cap = StrokeCap.Round))
    // The collar, then the rubber bulb.
    drawLine(BarWords, Offset(10.8f * u, 6.2f * u), Offset(15.8f * u, 11.2f * u), 2f * u, cap = StrokeCap.Round)
    drawLine(BarWords, Offset(15.2f * u, 6.8f * u), Offset(17.6f * u, 4.4f * u), 4.4f * u, cap = StrokeCap.Round)
}
