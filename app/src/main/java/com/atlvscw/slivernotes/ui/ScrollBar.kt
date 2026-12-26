package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.NoteSession
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * The scroll bar in a note (master item 112, sheet 06b). It lies over
 * the pages' area, outside the scaled area, in screen measures.
 *
 * 1. At rest: 3.5 dp wide, 111 dp tall, round ends, its right side 16 dp in from the right edge,
 *    dark gray in light and dark mode. Its height never changes. It sits at the top of the area
 *    on the first page, at the bottom on the last, and evenly in between.
 * 2. It shows the moment the pages move (scroll, coast, pinch) and goes 2.4 s after they stop,
 *    with no fade either way. It goes at once when the pen touches the pages (the pen writes).
 * 3. A finger or the pen can grab it, within 9 dp on each side and over its own height only,
 *    and only while it shows. Held, it is Sliver purple (the bright violet in dark mode) and 6 dp wide, and dragging it moves
 *    through the whole note, with a little slack so a wobble of the hand does not turn pages.
 * 4. The page number (the designer, in place of the master's pill): only while the bar is
 *    held, plain small numbers in the held bar's color, with nothing around
 *    them ("34/873"), under the bar. The right end of the last number lines up with the right
 *    side of the bar, so longer numbers grow to the left. With no room under the bar (it is at
 *    the bottom of the screen) they sit just above it.
 *
 * Not shown with Page lock on: the caller leaves it out then.
 */
@Composable
internal fun NoteScrollBar(zoom: ZoomState, session: NoteSession, version: Int, dark: Boolean = false) {
    // Held, the bar and the page count are the bright violet in dark mode, so they show on the
    // dark background; Sliver purple in light mode (item 521).
    val heldColor = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val list = zoom.list ?: return
    // Read again whenever pages are added ([version] changes).
    val pages = session.pages.also { version }
    val count = pages.size
    val areaW = zoom.screenW
    val areaH = zoom.screenH
    if (count == 0 || areaW <= 0 || areaH <= 0) return

    var shown by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var heldFraction by remember { mutableFloatStateOf(0f) }

    // Showing and hiding.
    LaunchedEffect(list, zoom) {
        snapshotFlow { Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, zoom.zoom) }
            .drop(1)
            .collectLatest {
                shown = true
                delay(HIDE_MS)
                if (!held) shown = false
            }
    }
    LaunchedEffect(held) {
        if (!held && shown) {
            delay(HIDE_MS)
            if (!held) shown = false
        }
    }
    LaunchedEffect(zoom) {
        snapshotFlow { zoom.penDowns }.drop(1).collect { if (!held) shown = false }
    }
    if (!shown) return

    // Where each page starts in the page list's own pixels (a page is as wide as the area, with
    // the gap of 10 in 360 of that width under it), and where the last page ends.
    val tops = remember(count, version, areaW) {
        val gap = areaW * 10f / 360f
        FloatArray(count + 1).also { t ->
            var y = 0f
            for (i in 0 until count) {
                t[i] = y
                val look = pages[i].look
                y += areaW * look.height / look.width + gap
            }
            t[count] = y - gap
        }
    }
    val density = LocalDensity.current
    val barH = with(density) { BAR_H.toPx() }
    val inset = with(density) { INSET.toPx() }
    val reach = with(density) { REACH.toPx() }
    val restW = with(density) { REST_W.toPx() }
    val textGap = with(density) { TEXT_GAP.toPx() }
    val track = (areaH - barH).coerceAtLeast(0f)

    // How far through the note the view is, 0 at the first page's top, 1 at the last page's end.
    val viewH = list.layoutInfo.viewportSize.height
    val farthest = tops[count] - viewH
    val at = tops[list.firstVisibleItemIndex.coerceIn(0, count)] + list.firstVisibleItemScrollOffset
    val viewFraction = if (farthest <= 0f) 0f else (at / farthest).coerceIn(0f, 1f)
    val fraction = if (held) heldFraction else viewFraction
    val top = fraction * track
    // The bar's top as it was last put on the screen, for turning a touch into the area's measures.
    val laidTop = remember { floatArrayOf(0f) }

    // The Right layout (item 58): the bar is at the left edge and grows to the right when held.
    val leftSide = LayoutSide.left
    Box(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .offset {
                    laidTop[0] = top
                    IntOffset((if (leftSide) areaW - inset - restW - reach else inset - reach).roundToInt(), top.roundToInt())
                }
                .size(width = REST_W + REACH + REACH, height = BAR_H)
                .pointerInput(list, tops, track) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        down.consume()
                        // Where on the bar it was grabbed, so the bar does not jump under the touch.
                        val grab = down.position.y
                        heldFraction = if (track <= 0f) 0f else (laidTop[0] / track).coerceIn(0f, 1f)
                        held = true
                        // Slack (the designer, Build 132: "There's no wiggle room within a single
                        // page... it's very hard to stay on one page"; in a test the page
                        // went between 719 and 725 of 1347 with the bar held as still as
                        // possible, the pen wandering over about 15 dp). The bar follows a spot that
                        // only moves once the touch is more than [SLACK] away from it, and then
                        // stays that far behind it: a wobble moves nothing.
                        //
                        // Slow drag (the designer, Build 133: "it's still hard to pick a number in
                        // your head and then land on that exact page"; in a test the
                        // reference app gives a page about 10 dp of travel on a note of 109 pages).
                        // Each move of that spot moves the bar by an amount set by how fast it goes:
                        // fast, the bar keeps up with the hand as before; slow, a page takes
                        // [SLOW_PAGE] of travel, so an exact page can be landed on in any note. A
                        // note that already gives a page that much travel moves as before.
                        val slack = SLACK.toPx()
                        val slowPage = SLOW_PAGE.toPx()
                        val slowSpeed = SLOW_SPEED.toPx()
                        val fastSpeed = FAST_SPEED.toPx()
                        // The touch in the area's measures, from where it went down.
                        var touchAt = laidTop[0] + grab
                        var follow = touchAt
                        var speed = 0f
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                                touchAt += change.position.y - change.previousPosition.y
                                val before = follow
                                if (touchAt > follow + slack) follow = touchAt - slack
                                else if (touchAt < follow - slack) follow = touchAt + slack
                                val moved = follow - before
                                // How fast the spot goes, in pixels a millisecond, evened out.
                                val ms = (change.uptimeMillis - change.previousUptimeMillis).coerceAtLeast(1L)
                                speed += (abs(moved) / ms - speed) * SPEED_EASE
                                if (moved == 0f || track <= 0f) continue
                                // Fast: the bar keeps up with the hand, a little quicker when it has
                                // fallen behind, so it still reaches the first or last page as the
                                // hand reaches that end of the screen.
                                val barRoom = if (moved > 0f) (1f - heldFraction) * track else heldFraction * track
                                val handRoom = (if (moved > 0f) areaH - follow else follow).coerceAtLeast(slack)
                                val fastGain = (barRoom / handRoom).coerceIn(1f, MAX_CATCH_UP) / track
                                // Slow: a page to [slowPage], only where that is slower than fast.
                                val slowGain = minOf(1f / (slowPage * count), fastGain)
                                val t = ((speed - slowSpeed) / (fastSpeed - slowSpeed)).coerceIn(0f, 1f)
                                val gain = slowGain + (fastGain - slowGain) * t
                                val f = (heldFraction + moved * gain).coerceIn(0f, 1f)
                                if (f != heldFraction) {
                                    heldFraction = f
                                    // The pages go to that part of the note at once.
                                    val far = tops[count] - list.layoutInfo.viewportSize.height
                                    if (far > 0f) {
                                        val want = f * far
                                        var lo = 0
                                        var hi = count - 1
                                        while (lo < hi) {
                                            val mid = (lo + hi + 1) / 2
                                            if (tops[mid] <= want) lo = mid else hi = mid - 1
                                        }
                                        list.requestScrollToItem(lo, (want - tops[lo]).roundToInt().coerceAtLeast(0))
                                    }
                                }
                            }
                        } finally {
                            held = false
                            // The view is saved as after a scroll by hand.
                            zoom.barMoved++
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .align(sided(Alignment.TopEnd))
                    .sidedPadding(end = REACH)
                    .width(if (held) HELD_W else REST_W)
                    .fillMaxHeight()
                    .background(if (held) heldColor else REST_COLOR, RoundedCornerShape(50)),
            )
        }
        if (held) {
            // The page nearest the middle of the screen, as the toolbar's Current page (item 26).
            val info = list.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            val index = info.visibleItemsInfo
                .filter { it.index < count }
                .minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index
                ?: list.firstVisibleItemIndex
            Text(
                text = "${(index + 1).coerceIn(1, count)}/$count",
                color = heldColor,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    layout(0, 0) {
                        // Its right end on the bar's right side; under the bar, or above it when
                        // there is no room under.
                        val x = if (leftSide) areaW - inset - placeable.width else inset
                        val under = top + barH + textGap
                        val y = if (under + placeable.height <= areaH) under else top - textGap - placeable.height
                        placeable.place(x.roundToInt(), y.roundToInt())
                    }
                },
            )
        }
    }
}

/**
 * The scroll bar in Horizontal (item 93; the designer: along the bottom): [NoteScrollBar] turned
 * on its side, its own copy so the upright one never changes. It runs left to right 16 dp up from
 * the bottom edge, at the left on the first page and the right on the last; the page number,
 * while held, sits just above it with its right end on the bar's right end.
 */
@Composable
internal fun NoteScrollBarAcross(zoom: ZoomState, session: NoteSession, version: Int, dark: Boolean = false) {
    // Held, the bar and the page count are the bright violet in dark mode, so they show on the
    // dark background; Sliver purple in light mode (item 521).
    val heldColor = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val list = zoom.list ?: return
    // Read again whenever pages are added ([version] changes).
    val pages = session.pages.also { version }
    val count = pages.size
    val areaW = zoom.screenW
    val areaH = zoom.screenH
    if (count == 0 || areaW <= 0 || areaH <= 0) return

    var shown by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var heldFraction by remember { mutableFloatStateOf(0f) }

    // Showing and hiding.
    LaunchedEffect(list, zoom) {
        snapshotFlow { Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, zoom.zoom) }
            .drop(1)
            .collectLatest {
                shown = true
                delay(HIDE_MS)
                if (!held) shown = false
            }
    }
    LaunchedEffect(held) {
        if (!held && shown) {
            delay(HIDE_MS)
            if (!held) shown = false
        }
    }
    LaunchedEffect(zoom) {
        snapshotFlow { zoom.penDowns }.drop(1).collect { if (!held) shown = false }
    }
    if (!shown) return

    // Where each page starts in the page list's own pixels (a page is as wide as the area, with
    // the gap of 10 in 360 of that width under it), and where the last page ends.
    val tops = remember(count, version, areaW, areaH) {
        val gap = areaW * 10f / 360f
        FloatArray(count + 1).also { t ->
            var y = 0f
            for (i in 0 until count) {
                t[i] = y
                // Each page as wide as it is drawn sideways ([PageAxis]).
                y += PageAxis.fitWidth(pages[i].look) + gap
            }
            t[count] = y - gap
        }
    }
    val density = LocalDensity.current
    val barH = with(density) { BAR_H.toPx() }
    val inset = with(density) { INSET.toPx() }
    val reach = with(density) { REACH.toPx() }
    val restW = with(density) { REST_W.toPx() }
    val textGap = with(density) { TEXT_GAP.toPx() }
    val track = (areaW - barH).coerceAtLeast(0f)

    // How far through the note the view is, 0 at the first page's top, 1 at the last page's end.
    val viewH = list.layoutInfo.viewportSize.width
    val farthest = tops[count] - viewH
    val at = tops[list.firstVisibleItemIndex.coerceIn(0, count)] + list.firstVisibleItemScrollOffset
    val viewFraction = if (farthest <= 0f) 0f else (at / farthest).coerceIn(0f, 1f)
    val fraction = if (held) heldFraction else viewFraction
    val top = fraction * track
    // The bar's top as it was last put on the screen, for turning a touch into the area's measures.
    val laidTop = remember { floatArrayOf(0f) }

    Box(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .offset {
                    laidTop[0] = top
                    IntOffset(top.roundToInt(), (areaH - inset - restW - reach).roundToInt())
                }
                .size(width = BAR_H, height = REST_W + REACH + REACH)
                .pointerInput(list, tops, track) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        down.consume()
                        // Where on the bar it was grabbed, so the bar does not jump under the touch.
                        val grab = down.position.x
                        heldFraction = if (track <= 0f) 0f else (laidTop[0] / track).coerceIn(0f, 1f)
                        held = true
                        // Slack (the designer, Build 132: "There's no wiggle room within a single
                        // page... it's very hard to stay on one page"; in a test the page
                        // went between 719 and 725 of 1347 with the bar held as still as
                        // possible, the pen wandering over about 15 dp). The bar follows a spot that
                        // only moves once the touch is more than [SLACK] away from it, and then
                        // stays that far behind it: a wobble moves nothing.
                        //
                        // Slow drag (the designer, Build 133: "it's still hard to pick a number in
                        // your head and then land on that exact page"; in a test the
                        // reference app gives a page about 10 dp of travel on a note of 109 pages).
                        // Each move of that spot moves the bar by an amount set by how fast it goes:
                        // fast, the bar keeps up with the hand as before; slow, a page takes
                        // [SLOW_PAGE] of travel, so an exact page can be landed on in any note. A
                        // note that already gives a page that much travel moves as before.
                        val slack = SLACK.toPx()
                        val slowPage = SLOW_PAGE.toPx()
                        val slowSpeed = SLOW_SPEED.toPx()
                        val fastSpeed = FAST_SPEED.toPx()
                        // The touch in the area's measures, from where it went down.
                        var touchAt = laidTop[0] + grab
                        var follow = touchAt
                        var speed = 0f
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                                touchAt += change.position.x - change.previousPosition.x
                                val before = follow
                                if (touchAt > follow + slack) follow = touchAt - slack
                                else if (touchAt < follow - slack) follow = touchAt + slack
                                val moved = follow - before
                                // How fast the spot goes, in pixels a millisecond, evened out.
                                val ms = (change.uptimeMillis - change.previousUptimeMillis).coerceAtLeast(1L)
                                speed += (abs(moved) / ms - speed) * SPEED_EASE
                                if (moved == 0f || track <= 0f) continue
                                // Fast: the bar keeps up with the hand, a little quicker when it has
                                // fallen behind, so it still reaches the first or last page as the
                                // hand reaches that end of the screen.
                                val barRoom = if (moved > 0f) (1f - heldFraction) * track else heldFraction * track
                                val handRoom = (if (moved > 0f) areaW - follow else follow).coerceAtLeast(slack)
                                val fastGain = (barRoom / handRoom).coerceIn(1f, MAX_CATCH_UP) / track
                                // Slow: a page to [slowPage], only where that is slower than fast.
                                val slowGain = minOf(1f / (slowPage * count), fastGain)
                                val t = ((speed - slowSpeed) / (fastSpeed - slowSpeed)).coerceIn(0f, 1f)
                                val gain = slowGain + (fastGain - slowGain) * t
                                val f = (heldFraction + moved * gain).coerceIn(0f, 1f)
                                if (f != heldFraction) {
                                    heldFraction = f
                                    // The pages go to that part of the note at once.
                                    val far = tops[count] - list.layoutInfo.viewportSize.width
                                    if (far > 0f) {
                                        val want = f * far
                                        var lo = 0
                                        var hi = count - 1
                                        while (lo < hi) {
                                            val mid = (lo + hi + 1) / 2
                                            if (tops[mid] <= want) lo = mid else hi = mid - 1
                                        }
                                        list.requestScrollToItem(lo, (want - tops[lo]).roundToInt().coerceAtLeast(0))
                                    }
                                }
                            }
                        } finally {
                            held = false
                            // The view is saved as after a scroll by hand.
                            zoom.barMoved++
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(bottom = REACH)
                    .height(if (held) HELD_W else REST_W)
                    .fillMaxWidth()
                    .background(if (held) heldColor else REST_COLOR, RoundedCornerShape(50)),
            )
        }
        if (held) {
            // The page nearest the middle of the screen, as the toolbar's Current page (item 26).
            val info = list.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            val index = info.visibleItemsInfo
                .filter { it.index < count }
                .minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index
                ?: list.firstVisibleItemIndex
            Text(
                text = "${(index + 1).coerceIn(1, count)}/$count",
                color = heldColor,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints())
                    layout(0, 0) {
                        // Just above the bar, its right end on the bar's right end.
                        val x = (top + barH - placeable.width).coerceAtLeast(0f)
                        val y = areaH - inset - restW - textGap - placeable.height
                        placeable.place(x.roundToInt(), y.roundToInt())
                    }
                },
            )
        }
    }
}

private val BAR_H = 111.dp
private val REST_W = 3.5.dp
private val HELD_W = 6.dp

/** The bar's right side is this far in from the screen's right edge. */
private val INSET = 16.dp

/** The bar can be grabbed this far to each side of it (item 112.8); narrow on purpose. */
private val REACH = 9.dp

/**
 * How far a touch holding the bar can wander before the bar and the pages move (each way).
 * Half of how far the designer's pen wandered in a test of Build 132. A starting number, the designer's to tune.
 */
private val SLACK = 8.dp

/** Travel to a page when the bar is dragged slowly, as the reference app's 109 page note. A starting number, the designer's to tune. */
private val SLOW_PAGE = 10.dp

/** Speeds a millisecond (0.06 dp is 60 dp a second): at or under SLOW_SPEED the drag is fully slow, at or over FAST_SPEED fully fast, blended in between. Starting numbers, the designer's to tune. */
private val SLOW_SPEED = 0.06.dp
private val FAST_SPEED = 0.35.dp

/** How quickly the measured speed follows the hand (0 to 1). */
private const val SPEED_EASE = 0.3f

/** At most this many times the hand's travel when the bar catches up. */
private const val MAX_CATCH_UP = 6f

/** Between the bar and the page number. A starting number, the designer's to tune. */
private val TEXT_GAP = 4.dp
private val REST_COLOR = Color(0xFF4C4B50)

/** The bar goes this long after the pages stop (item 112.2). */
private const val HIDE_MS = 2400L
