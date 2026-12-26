package com.atlvscw.slivernotes.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pinch zoom (master item 10) and the zoom pill (item 83).
 *
 * The pages' whole area is laid out as at 100% and then shown bigger or smaller as one piece. At
 * zoom z the area is laid out z times less tall, so once it is scaled it fills the screen again.
 * Everything inside (the page list, the pen, the eraser, the live ink, pull up to add a page)
 * keeps working in its own 100% measures and never hears of the zoom: a touch reaches it already
 * turned back into those measures. Below 100% the pages sit in the middle; above 100% they can be
 * moved sideways.
 */
internal class ZoomState(initial: Float) {
    /** 1 is 100%: the page fills the screen's width. */
    var zoom by mutableFloatStateOf(initial.coerceIn(0.5f, MAX))
        private set

    /** Above 100%: how far the pages' left edge sits left of the screen's, in screen pixels (0 or less). */
    var panX by mutableFloatStateOf(0f)
        private set

    /**
     * Horizontal scroll (item 93, [PageAxis]): everything below turned on its side. The pages are
     * scrolled sideways; zoomed in they move up and down by [panY], zoomed out they sit in the
     * middle from top to bottom.
     */
    var across by mutableStateOf(false)

    /** Horizontal, above 100%: how far the pages' top edge sits above the screen's, in screen pixels (0 or less). */
    var panY by mutableFloatStateOf(0f)
        private set

    /**
     * Room past the pages' edges across the scroll (the designer: for drawing a whole page as a
     * painting, every edge of the page can be pulled away from the screen's edge). Vertical: the
     * left and right edges; Horizontal: the top and bottom. Positive moves the pages right
     * (Horizontal: down) from where they would sit, negative left (up), at most [pullBase] either
     * way, at any zoom. It stays until dragged back, as the room at the top in Vertical does.
     * Screen pixels.
     */
    var crossPull by mutableFloatStateOf(0f)
        private set

    /**
     * Let go within this of where the pages sit (the designer: 28 dp on every side), the room
     * past the side edge ([crossPull]) and the room at the start of the note ([pull]) glide back
     * and the page lines up. Further out they stay. Screen pixels, set by the note screen.
     */
    var snapPx = 0f

    /** The fingers let go: a small room past the side edge glides back to 0. */
    suspend fun snapCross() {
        val from = crossPull
        if (from == 0f || abs(from) > snapPx) return
        Animatable(from).animateTo(0f, tween(SNAP_MS, easing = EaseOutCubic)) { crossPull = value }
        crossPull = 0f
    }

    /**
     * The fingers let go: a small room at the start of the note ([pull]) glides back to where the
     * pages sit there ([startPad]: 0, or the bar before page 1 with the tablet on its side).
     * A let-go with any speed in it makes the list coast for a moment, even when it has nowhere
     * to go; the snap waits for that to end (the designer, Build 335: the start only snapped
     * when let go very close, while the sides snapped from 28 dp; it was only snapping when the
     * finger let go quite still). Only with the list at its very start, where the room stands.
     */
    suspend fun snapStart(list: LazyListState) {
        withFrameNanos { }
        while (list.isScrollInProgress) withFrameNanos { }
        if (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0) return
        val to = startPad
        val from = pull
        if (from == to || abs(from - to) > snapPx) return
        Animatable(from).animateTo(to, tween(SNAP_MS, easing = EaseOutCubic)) { pull = value }
        pull = to
    }

    /** The zoom when the fingers last let go; the live ink layer is sized by it, never during a pinch. */
    var settled by mutableFloatStateOf(zoom)
        private set

    /** The lowest zoom: 50% upright, 60% on its side. */
    var min by mutableFloatStateOf(0.5f)

    /** The page list, so the 100% button and the scroll bar can scroll it; set by the pages. */
    var list: LazyListState? by mutableStateOf<LazyListState?>(null)

    /** Goes up when the pen touches the pages: the scroll bar hides while the pen writes (item 112.5). */
    var penDowns by mutableIntStateOf(0)

    /** Goes up when the scroll bar is let go: the pages keep the view as after a scroll by hand. */
    var barMoved by mutableIntStateOf(0)

    /** The pages' area on the screen, in pixels. */
    var screenW by mutableIntStateOf(0)
    var screenH by mutableIntStateOf(0)

    /** When the zoom last changed (the pill stays 2 s after that); 0 hides the pill. */
    var changedAt by mutableLongStateOf(0L)
        private set

    /** Goes up each time the pill is to show anew, so it fades in again. */
    var shows by mutableIntStateOf(0)
        private set

    var pinching by mutableStateOf(false)
        private set

    /** Two fingers are (or just were) on the pages; until every finger is up the page list does not scroll by itself. */
    var twoFingers by mutableStateOf(false)

    /**
     * Room before the first page (the designer): at the start of the note the pages can be
     * pulled away from the top edge (Horizontal: the left edge) by up to [pullMax], and stay
     * there until scrolled back. In screen pixels.
     */
    var pull by mutableFloatStateOf(0f)

    /** How far a drag can pull when there is no room of the start's own (set by the note screen). */
    var pullBase = 0f
    val pullMax: Float get() = maxOf(pullBase, startPad)

    /** Horizontal: how wide the first two pages and their gap are, in the list's own pixels (set by the note screen). */
    var startRow = 0f

    /**
     * Horizontal with the tablet on its side: the bar left of the first page at the start of the
     * note. It is the same width for every book, whatever its page size (the designer, Build 315:
     * a book with near-square pages started against the left edge, since the bar was worked out to
     * center two pages and two of those do not fit). The width is the one the Letter-page Biology
     * book showed, about a tenth of the screen's width; pages too wide for two to fit just run
     * off the right. It is the start of the note: opening and a flick back land on it.
     * Upright: no bar.
     */
    val startPad: Float get() = if (across && startRow > 0f && screenW > screenH) screenW * START_BAR else 0f

    /** The list's own scrolling passes through here, so the pull takes what the list cannot. */
    val pullScroll = object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
            // Scrolling on into the note first gives the pulled room back.
            val d = if (across) available.x else available.y
            if (pull <= 0f || d >= 0f) return Offset.Zero
            val use = minOf(pull, -d * zoom)
            pull -= use
            val c = -use / zoom
            return if (across) Offset(c, 0f) else Offset(0f, c)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
            // Only a drag pulls; a coast that reaches the start stops at the page's edge.
            if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return Offset.Zero
            val d = if (across) available.x else available.y
            if (d <= 0f) return Offset.Zero
            val before = pull
            pull = (before + d * zoom).coerceAtMost(pullMax)
            val c = (pull - before) / zoom
            return if (across) Offset(c, 0f) else Offset(0f, c)
        }
    }

    /**
     * Two fingers move the pages by [delta] (the list's own pixels, forward when positive), with
     * the same pull at the start of the note as a one-finger drag (the designer).
     */
    fun dragBy(list: LazyListState, delta: Float) {
        var d = delta
        if (d > 0f && pull > 0f) {
            val use = minOf(pull, d * zoom)
            pull -= use
            d -= use / zoom
        }
        if (d == 0f) return
        val rest = d - list.dispatchRawDelta(d)
        if (rest < 0f) pull = (pull - rest * zoom).coerceAtMost(pullMax)
    }

    /** Where the pages' left edge is on the screen. */
    fun left(): Float {
        if (across) return pull
        val w = screenW.toFloat()
        // On a whole pixel, so the pages, their sharp pictures and the live stroke line up.
        return Math.round(if (zoom <= 1f) (w - w * zoom) / 2f else panX.coerceIn(w - w * zoom, 0f)).toFloat() + Math.round(crossPull)
    }

    /**
     * Where the pages' top edge is on the screen: 0 in Vertical. Horizontal, typing lifts the
     * pages by [PageAxis.lift] so the cursor stays above the keyboard.
     */
    fun top(): Float {
        if (!across) return pull
        return baseTop() + Math.round(crossPull) - PageAxis.lift
    }

    /** Horizontal: where the pages' top edge is without the typing lift. */
    private fun baseTop(): Float {
        val h = screenH.toFloat()
        return Math.round(if (zoom <= 1f) (h - h * zoom) / 2f else panY.coerceIn(h - h * zoom, 0f)).toFloat()
    }

    /**
     * Sets the zoom so that the spot under ([fx], [fy]) on the screen stays under it. The pages
     * are scrolled by what that takes up and down; sideways it goes into [panX].
     */
    fun zoomTo(target: Float, fx: Float, fy: Float, list: LazyListState) {
        val z = zoom
        val z2 = target.coerceIn(min, MAX)
        if (z2 == z) return
        if (across) {
            // Turned on its side: sideways is the page list, up and down is [panY].
            // The room past the top or bottom ([crossPull]) stays as it is through the zoom.
            val t = baseTop() + crossPull
            zoom = z2
            panY = fy - (fy - t) * z2 / z - crossPull
            panY = if (z2 <= 1f) 0f else panY.coerceIn(screenH - screenH * z2, 0f)
            zoomAlong(list, fx, z, z2)
            touch()
            return
        }
        // The room past the left or right ([crossPull]) stays as it is through the zoom.
        val l = left()
        zoom = z2
        panX = fx - (fx - l) * z2 / z - Math.round(crossPull)
        panX = if (z2 <= 1f) 0f else panX.coerceIn(screenW - screenW * z2, 0f)
        // The spot was fy / z down the pages' own area and is now fy / z2 down it.
        zoomAlong(list, fy, z, z2)
        touch()
    }

    /**
     * The zoom went from [z] to [z2]: along the scroll, the spot under [f] on the screen stays
     * under it. The room at the start of the note ([pull]) is part of it (a test, Build 314:
     * zooming in at the start left the room standing while the list scrolled under it, so the
     * first page's left side was cut off at the room's edge). Zooming in takes the room up
     * first and only then scrolls the list; zooming out at the start gives room back. Nothing is
     * ever cut: a page's left side goes off past the screen's edge, whole.
     */
    private fun zoomAlong(list: LazyListState, f: Float, z: Float, z2: Float) {
        // Where the spot is in the list, from the start of what the list shows.
        val local = (f - pull) / z
        var d = local - (f - pull) / z2
        if (d > 0f && pull > 0f) {
            val room = f - local * z2
            if (room >= 0f) {
                pull = room
                return
            }
            pull = 0f
            d = local - f / z2
        }
        if (d == 0f) return
        val rest = d - list.dispatchRawDelta(d)
        if (rest < 0f) pull = (pull - rest * z2).coerceAtMost(maxOf(pull, pullMax))
    }

    /**
     * Moves the pages sideways by [dx] screen pixels (Horizontal: up and down): above 100% the
     * pan, and at any zoom the room past the edge ([crossPull]) when [room]. A pinch passes
     * [room] false and pans only above 100%, as before.
     */
    fun panBy(dx: Float, room: Boolean = true) {
        if (!room) {
            // A pinch: only the pan above 100%, as before; the room past the edge is left as it is.
            if (zoom <= 1f) return
            if (across) panY = (panY.coerceIn(screenH - screenH * zoom, 0f) + dx).coerceIn(screenH - screenH * zoom, 0f)
            else panX = (panX.coerceIn(screenW - screenW * zoom, 0f) + dx).coerceIn(screenW - screenW * zoom, 0f)
            return
        }
        // At any zoom: moving back toward where the pages sit gives the room past the edge
        // ([crossPull]) back first; then the pan above 100%; what is left pulls the pages away
        // from the edge, up to [pullBase].
        var d = dx
        if (crossPull != 0f && d != 0f && (d > 0f) != (crossPull > 0f)) {
            val use = minOf(abs(crossPull), abs(d))
            val sign = if (crossPull > 0f) 1f else -1f
            crossPull -= use * sign
            d += use * sign
        }
        if (d != 0f && zoom > 1f) {
            if (across) {
                val before = panY.coerceIn(screenH - screenH * zoom, 0f)
                panY = (before + d).coerceIn(screenH - screenH * zoom, 0f)
                d -= panY - before
            } else {
                val before = panX.coerceIn(screenW - screenW * zoom, 0f)
                panX = (before + d).coerceIn(screenW - screenW * zoom, 0f)
                d -= panX - before
            }
        }
        if (d != 0f) crossPull = (crossPull + d).coerceIn(-pullBase, pullBase)
    }

    fun pinchStarted() {
        if (!pinching) shows++
        pinching = true
        touch()
    }

    fun pinchEnded() {
        pinching = false
        settled = zoom
        touch()
    }

    /** The 100% button or the snap: the pill shows, or stays, while the pages glide. */
    fun glideStarted() {
        if (changedAt == 0L) shows++
        touch()
    }

    fun glideEnded() {
        settled = zoom
    }

    /** The pen is writing (item 83) or the pill's time is up. */
    fun hidePill() {
        changedAt = 0L
    }

    /** Turning the tablet: the lowest zoom changes, and the sideways place is fitted again. */
    fun fit() {
        if (zoom < min) {
            zoom = min
            settled = min
        }
        panX = if (zoom <= 1f) 0f else panX.coerceIn(screenW - screenW * zoom, 0f)
        panY = if (zoom <= 1f) 0f else panY.coerceIn(screenH - screenH * zoom, 0f)
    }

    private fun touch() {
        changedAt = android.os.SystemClock.uptimeMillis()
    }

    /**
     * Glides to [target] in about a third of a second, fast at first and easing to a stop (item
     * 83, the 100% button; also the snap to 100%), around the middle of the pages' area.
     */
    suspend fun glideTo(target: Float) {
        val list = list ?: return
        glideStarted()
        val from = zoom
        try {
            Animatable(0f).animateTo(1f, tween(GLIDE_MS, easing = EaseOutCubic)) {
                zoomTo(from + (target - from) * value, screenW / 2f, screenH / 2f, list)
            }
            zoomTo(target, screenW / 2f, screenH / 2f, list)
        } finally {
            glideEnded()
        }
    }

    companion object {
        const val MAX = 6f

        /** A pinch that ends this close to 100% snaps to it (item 10). A starting number. */
        const val SNAP = 0.05f
        const val GLIDE_MS = 333

        /** How long the snap back to the middle takes (a starting number). */
        const val SNAP_MS = 160

        /** The pill stays this long after the last change (item 83). */
        const val PILL_MS = 2000L
        const val PILL_FADE_MS = 333
    }
}

/**
 * Lays the pages' area out for the zoom and shows it scaled. Goes after [pinchZoom] in the chain,
 * so that one sees the fingers in screen measures and everything after this one in the pages' own.
 */
internal fun Modifier.zoomed(state: ZoomState): Modifier = layout { measurable, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    // Horizontal sizes pages by the area's height, and the keyboard must never shrink them (the designer,
    // Builds 308 and 309). The keyboard's own height is read right here, in the same layout pass
    // that makes the area shorter, and added back: no flag set elsewhere that could arrive late.
    val ime = PageAxis.ime?.getBottom(this) ?: 0
    val bars = PageAxis.bars?.getBottom(this) ?: 0
    PageAxis.areaH = h + (ime - bars).coerceAtLeast(0)
    PageAxis.areaW = w
    // Horizontal: the pages keep the full height while the keyboard is up, so the part of a page
    // behind the keyboard is still drawn and shows when typing lifts the pages.
    val fullH = if (state.across) PageAxis.areaH else h
    state.screenW = w
    state.screenH = fullH
    val z = state.zoom
    // Horizontal (item 93): laid out z times less wide instead of less tall.
    val placeable = if (state.across) {
        measurable.measure(Constraints.fixed(ceil(w / z).toInt().coerceAtLeast(1), fullH))
    } else {
        measurable.measure(Constraints.fixed(w, ceil(h / z).toInt().coerceAtLeast(1)))
    }
    layout(w, h) {
        placeable.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = state.zoom
            scaleY = state.zoom
            translationX = state.left()
            translationY = state.top()
        }
    }
}

/**
 * Two fingers pinching zoom the pages around the spot between them (item 10). Above 100% fingers
 * also move the pages sideways: two fingers always, one finger when fingers do not draw
 * ([fingerDraws] false). Not with Page lock on ([locked]). [onSettled] runs when the fingers let
 * go after a pinch, with the zoom to save.
 *
 * Two fingers belong to this code alone, with any tool: it moves the pages up and down with
 * them, one to one on the screen, and nothing inside the scaled area moves or flings the pages
 * while two fingers are down (the designer, Builds 116 and 118: after a pinch the pages jumped
 * away, up after zooming in and down after zooming out; inside the area a still finger seems to
 * move while the zoom changes, and that was read as a flick). The page list is switched off for
 * that time ([ZoomState.twoFingers]) and the pen's and the eraser's two finger steps are told
 * not to move anything. A pinch never ends in a coast; two fingers that only scrolled coast on.
 */
internal fun Modifier.pinchZoom(
    state: ZoomState,
    list: LazyListState,
    locked: State<Boolean>,
    fingerDraws: State<Boolean>,
    scope: CoroutineScope,
    fling: FlingBehavior,
    /**
     * Whether the touch that went down at this time belongs to a picture or a sticky note being
     * moved or held (the designer, Build 335: dragging one with a finger in Horizontal also
     * pulled the page up and down). Such a touch never moves the pages.
     */
    taken: (Long) -> Boolean = { false },
    /**
     * Whether the pen, alone on the screen, moves the pages sideways too, as one finger does
     * (read mode and a read-only note, where the pen never draws; the designer, item 516).
     */
    penPans: () -> Boolean = { false },
    /**
     * Typing is on (the designer): a drag moves the pages straight along the scroll or straight
     * across it, whichever way it set off, at any zoom, and never both at once. A pinch that
     * zooms still moves them freely.
     */
    straight: () -> Boolean = { false },
    onSettled: (snap: Boolean) -> Unit,
): Modifier = pointerInput(state, list) {
    val slop = viewConfiguration.touchSlop
    var coast: Job? = null
    var snap: Job? = null
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Any touch stops a coast started here, and the snap back to the middle.
        coast?.cancel()
        snap?.cancel()
        state.twoFingers = false
        // The pill hides while the pen is writing (item 83).
        if (first.type == PointerType.Stylus || first.type == PointerType.Eraser) {
            state.hidePill()
            // And so does the scroll bar (item 112.5).
            state.penDowns++
        }
        var zooming = false
        var idA = -1L
        var idB = -1L
        var span0 = 0f
        // The zoom when the pinch began; the pinch sets the zoom from it.
        var zoomStart = 1f
        var lastX = 0f
        var moved = 0f
        var panning = false
        // One finger: how far it has moved along the scroll, and whether it set off that way.
        var lastMain = 0f
        var mainMoved = 0f
        var sideOff = false
        // The finger as last seen: if something on the page (a picture, a sticky, tape, the
        // lasso, the list itself) took it, the pages are not pulled across the scroll.
        var lastChange: androidx.compose.ui.input.pointer.PointerInputChange? = null
        // Two fingers taken over here: how far they have moved the pages up and down.
        var lastY = 0f
        var travel = 0f
        var owned = false
        // Typing is on and two fingers set off across the scroll: they do not scroll the pages.
        var crossOnly = false
        val tracker = VelocityTracker()
        /** The two fingers are no longer both down: pages they only scrolled coast on. */
        fun pairEnded() {
            if (owned && !zooming && abs(travel) > slop) {
                val v = tracker.calculateVelocity().y / state.zoom
                coast = scope.launch { list.scroll { with(fling) { performFling(-v) } } }
            }
            owned = false
        }
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // The pen alone, where it only moves the pages: it pulls them like one finger.
            val penAlone = penPans() && event.changes.count { it.pressed } == 1 &&
                event.changes.first { it.pressed }.type == PointerType.Stylus
            // Touches sent by another app through Android's accessibility service come marked
            // "unknown"; they pinch and move the pages as fingers do (item 540).
            val fingers = if (penAlone) event.changes.filter { it.pressed }
            else event.changes.filter { it.pressed && (it.type == PointerType.Touch || it.type == PointerType.Unknown) }
            if (event.changes.none { it.pressed }) {
                pairEnded()
                state.twoFingers = false
                // Let go close to the middle: the page lines up (the designer).
                val startOff = state.pull - state.startPad
                if ((state.crossPull != 0f && abs(state.crossPull) <= state.snapPx) || (startOff != 0f && abs(startOff) <= state.snapPx)) {
                    snap = scope.launch {
                        launch { state.snapCross() }
                        launch { state.snapStart(list) }
                    }
                }
                break
            }
            // While the pen is down, a resting hand moves nothing.
            val penDown = !penAlone && event.changes.any { it.pressed && it.type != PointerType.Touch && it.type != PointerType.Unknown }
            if (locked.value || penDown || fingers.isEmpty() || fingers.size > 2) {
                pairEnded()
                idA = -1L
                continue
            }
            if (fingers.size == 1) {
                pairEnded()
                // One finger: only sideways (above 100% the pan, at any zoom the room past the edge), only when fingers do not draw.
                val f = fingers[0]
                // Horizontal: the one finger moves the pages up and down instead.
                val cross = if (state.across) f.position.y else f.position.x
                val main = if (state.across) f.position.x else f.position.y
                if (idA != f.id.value || idB != -1L) {
                    idA = f.id.value
                    idB = -1L
                    lastX = cross
                    lastMain = main
                    mainMoved = 0f
                    sideOff = false
                    lastChange = f
                    moved = 0f
                    panning = false
                    continue
                }
                // Only before the pull has begun: once it has, it keeps the whole touch (the designer, Build
                // 332: the list took the touch as soon as the finger drifted up or down, so the
                // pull stopped and moved the page only a little each time).
                if (!panning && (state.zoom <= 1f || straight()) && lastChange?.isConsumed == true) sideOff = true
                // A picture or a sticky has this finger: the pages stay where they are, also
                // when the pull had already begun (its first move can come before theirs).
                if (f.id == first.id && taken(first.uptimeMillis)) sideOff = true
                lastChange = f
                val dx = cross - lastX
                lastX = cross
                // At any zoom the pages can be pulled away from the side edges ([ZoomState.crossPull]).
                if ((fingerDraws.value && !penAlone) || sideOff) continue
                if (!panning) {
                    moved += dx
                    mainMoved += main - lastMain
                    lastMain = main
                    if (abs(moved) > slop) {
                        // At 100% and below, only a finger that sets off across the scroll moves
                        // the pages that way, so scrolling never wobbles them.
                        if ((state.zoom <= 1f || straight()) && abs(mainMoved) >= abs(moved)) sideOff = true else panning = true
                    }
                    continue
                }
                // At 100% and below the pull has the touch to itself: the list does not scroll it.
                // With typing on, so it does at any zoom.
                if (state.zoom <= 1f || straight()) f.consume()
                state.panBy(dx)
                continue
            }
            val a = fingers[0]
            val b = fingers[1]
            val span = (a.position - b.position).getDistance()
            val c = Offset((a.position.x + b.position.x) / 2f, (a.position.y + b.position.y) / 2f)
            val own = true
            // Used up, and the page list is switched off until every finger is up.
            event.changes.forEach { it.consume() }
            state.twoFingers = true
            if (idA != a.id.value || idB != b.id.value) {
                // These two fingers are new together: measure from here.
                pairEnded()
                idA = a.id.value
                idB = b.id.value
                span0 = span
                lastX = if (state.across) c.y else c.x
                lastY = if (state.across) c.x else c.y
                moved = 0f
                panning = false
                sideOff = false
                travel = 0f
                crossOnly = false
                tracker.resetTracking()
                owned = own
                continue
            }
            // Horizontal: the page list goes sideways and the pan up and down, so the two swap.
            val mainNow = if (state.across) c.x else c.y
            val crossNow = if (state.across) c.y else c.x
            val dx = crossNow - lastX
            lastX = crossNow
            val dy = mainNow - lastY
            lastY = mainNow
            if (own && !(crossOnly && !zooming)) {
                // The pages follow the fingers up and down, one to one on the screen.
                state.dragBy(list, -dy / state.zoom)
                travel += dy
                tracker.addPosition(event.changes.maxOf { it.uptimeMillis }, Offset(0f, travel))
            }
            // The pinch keeps what is under the fingers under them (the designer, Build 316: zoomed things
            // slid away from the fingers, up near the top and down near the bottom, in both
            // directions). Three things made that: the spread before the pinch was seen was lost,
            // so the zoom ran behind the fingers; at the 600% or 50% stop the zoom was measured
            // from the last step, so fingers coming back in zoomed out at once while still wider
            // than where the stop was hit; and the sideways move (Horizontal: up and down) was made
            // after the zoom, around the fingers' old middle. Now the zoom is the fingers' spread
            // since the pinch began times the zoom then, and the move comes first.
            if (!zooming) {
                if (abs(span - span0) > slop) {
                    zooming = true
                    zoomStart = state.zoom
                    state.pinchStarted()
                }
            }
            // Two fingers move the pages sideways too, above 100%.
            if (!panning) {
                moved += dx
                if (zooming) {
                    panning = true
                    state.panBy(moved, room = false)
                } else if (abs(moved) > slop && !sideOff) {
                    // At 100% and below, two fingers that set off along the scroll never move
                    // the pages across it, so scrolling never wobbles them.
                    if ((state.zoom <= 1f || straight()) && abs(travel) >= abs(moved)) sideOff = true else {
                        panning = true
                        crossOnly = straight()
                    }
                }
            } else {
                state.panBy(dx, room = !zooming)
            }
            if (zooming && span0 > 0f && span > 0f) {
                state.zoomTo(zoomStart * span / span0, c.x, c.y, list)
            }
        }
        if (zooming) {
            state.pinchEnded()
            onSettled(abs(state.zoom - 1f) < ZoomState.SNAP && state.zoom != 1f)
        }
    }
}

/**
 * Coasting after a flick, at any zoom. The page list scrolls in the pages' own measures, where a
 * flick is 1 / zoom as fast and goes 1 / zoom as far as on the screen. Android's slow-down curve
 * is not a straight line, so left alone a flick would coast too far when zoomed out and not far
 * enough when zoomed in. This works the coast out in screen measures, the same as at 100%, and
 * hands it to the list in its own (the designer, Build 116: zoomed, a flick moved the pages too
 * easily).
 */
internal class ZoomFling(
    private val base: FlingBehavior,
    private val zoom: () -> Float,
    /**
     * How far the pages can still coast on before the last page's bottom edge is at the bottom
     * of the screen, in the list's own measures; 0 or less when it is there or past it. A coast
     * never goes further (the designer: "When I flick my finger, and I'm literally not touching
     * the screen, it comes up a little bit. The page should not separate from the bottom...
     * Unless there's an actual pen or finger on the screen pulling it up"): the room past the
     * last page, where "Drag for new page" sits, opens only under a finger or the pen.
     */
    private val room: () -> Float = { Float.MAX_VALUE },
    /**
     * For the room at the start of a Horizontal note ([ZoomState.startPad]): a coast back to the
     * start goes on into it without a catch at the first page's edge, and a coast forward takes
     * it up first.
     */
    private val state: ZoomState? = null,
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        val z = zoom()
        val list = this
        val screen = object : ScrollScope {
            override fun scrollBy(pixels: Float): Float {
                var move = pixels / z
                var took = 0f
                if (state != null && move > 0f && state.pull > 0f) {
                    val use = minOf(state.pull, move * z)
                    state.pull -= use
                    took = use / z
                    move -= took
                    if (move <= 0f) return took * z
                }
                if (move > 0f) {
                    // Toward the end of the note: no further than the last page's end. Taking
                    // less than asked is what stops the coast.
                    val left = room()
                    if (left <= 0f) return took * z
                    if (move > left) move = left
                }
                val done = list.scrollBy(move)
                var more = 0f
                if (state != null && move < 0f) {
                    // What the list could not take at the start goes into the start's room.
                    val rest = move - done
                    val pad = state.startPad
                    if (rest < 0f && state.pull < pad) {
                        val before = state.pull
                        state.pull = minOf(pad, before - rest * z)
                        more = -(state.pull - before) / z
                    }
                }
                return (took + done + more) * z
            }
        }
        return with(base) { screen.performFling(initialVelocity * z) } / z
    }
}

/**
 * The zoom pill (item 83, sheet 06b; the prototype's .zoom): the percent, a thin divider and the
 * button that goes back to 100%. Top right of the pages' area, 32 dp in from the right edge. It
 * fades in over 333 ms when a pinch starts and goes 2 s after the last change.
 */
@Composable
internal fun ZoomPill(state: ZoomState, modifier: Modifier, onFit: () -> Unit) {
    val changedAt = state.changedAt
    if (changedAt == 0L) return
    LaunchedEffect(changedAt, state.pinching) {
        if (state.pinching) return@LaunchedEffect
        delay(ZoomState.PILL_MS)
        state.hidePill()
    }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(state.shows) {
        fade.snapTo(0f)
        fade.animateTo(1f, tween(ZoomState.PILL_FADE_MS))
    }
    Row(
        modifier = modifier
            // On the Right layout (item 58) the pill is at the top left, clear of the scroll bar there.
            .sidedPadding(top = 8.dp, end = 32.dp)
            .alpha(fade.value)
            // The size of the reference notes app's pill (the designer: the prototype's 28 tall
            // one "is too small"), measured from two pictures side by side: 44 tall, about
            // 103 wide at three digits.
            .height(44.dp)
            .background(Color(0xFF1E1F24), RoundedCornerShape(22.dp))
            .sidedPadding(start = 13.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // On the Right layout the button is first, at the pill's left end, then the line and the number.
        val number: @Composable () -> Unit = {
        Text("${(state.zoom * 100f).roundToInt()}%", color = Color(0xFFEDEDF3), fontSize = 20.sp)
        }
        val line: @Composable () -> Unit = {
        Box(Modifier.width(1.dp).height(22.dp).background(Color(0xFF5A5B66)))
        }
        val button: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(30.dp)
                // A finger or the pen, one tap. No sound, no vibration (the designer).
                .pointerInput(Unit) { detectTapGestures(onTap = { onFit() }) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(FitWidth, contentDescription = "Back to 100%", tint = Color(0xFFEDEDF3), modifier = Modifier.size(22.dp))
        }
        }
        if (LayoutSide.left) {
            number()
            line()
            button()
        } else {
            button()
            line()
            number()
        }
    }
}

/** The prototype's "fit to screen" icon: four corners around a frame, on a 24 x 24 grid. */
private val FitWidth: ImageVector =
    ImageVector.Builder("fit_width", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Square,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(3f, 8f); lineTo(3f, 5f); lineTo(7f, 5f)
            moveTo(17f, 5f); lineTo(21f, 5f); lineTo(21f, 8f)
            moveTo(21f, 16f); lineTo(21f, 19f); lineTo(17f, 19f)
            moveTo(7f, 19f); lineTo(3f, 19f); lineTo(3f, 16f)
            moveTo(7f, 9f); lineTo(17f, 9f); lineTo(17f, 15f); lineTo(7f, 15f); close()
        }
    }.build()

/** The bar left of the first page in Horizontal on its side, as a part of the screen's width (see [ZoomState.startPad]). */
private const val START_BAR = 0.103f
