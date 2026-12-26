package com.atlvscw.slivernotes.ui

import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest

/**
 * Pull up to add a page (master item 88.8, sheet 20c). Past the last page sits a hint: a circled
 * up-arrow with "Drag for new page" in Sliver purple; pulled far enough it turns into a circled +
 * with "Release to add page" in bright violet. Whether a page is added is decided at the moment
 * the touch lifts: violet adds one, anything else settles the pages back.
 *
 * Words, icons and colors are the master's. How far the pages pull, where the hint sits, how fast
 * they spring back and how they glide after a page is added are measured from the designer's screen recording
 * of the reference notes app: the pages follow the finger one to
 * one and stop dead at the full pull; only the full pull adds a page.
 */
internal class PullToAdd {
    /** A finger or the pen is on the pages. */
    var touching by mutableStateOf(false)

    /** How much of the hint's area showed when this touch began, in pixels. */
    var shownAtStart by mutableFloatStateOf(0f)

    /** A page is being added and scrolled to. */
    var adding by mutableStateOf(false)

    /** The pages are being settled back by [settleBack]. */
    var settling by mutableStateOf(false)

    companion object {
        /** The hint's place in the page list. Page IDs are 32 hex digits, so it never matches one. */
        const val KEY = "pull-to-add-page"

        /** The full pull, as a share of the height of the pages' area (recording: 643 of 1554). */
        const val FULL_PULL = 0.414f

        /** The same in Horizontal, a little shorter (item 87; the designer: easier to pull). */
        const val FULL_PULL_ACROSS = 0.35f

        /** "Release to add page" shows from this share of the full pull, where the pages stop. */
        const val READY = 0.95f

        /** The middle of the hint's icon sits this share of the full pull under the last page. */
        const val HINT_AT = 0.2f

        /**
         * And this much must have been pulled into view by this very touch (prototype: 40), so a
         * tap that stops a flick at the end of the note never adds a page.
         */
        val PULLED = 40.dp

        /** Let go too early: the pages spring back this fast (recording: about 0.4 s, fast then slow). */
        const val SPRING_BACK_MS = 400

        /** A page was added: the pages glide up a third of their area (recording: 518 of 1554, 0.75 s). */
        const val GLIDE = 1f / 3f
        const val GLIDE_MS = 750
    }
}

/** How much of the hint's area is on the screen, in pixels. */
internal fun pullShownPx(listState: LazyListState): Float {
    val info = listState.layoutInfo
    val zone = info.visibleItemsInfo.lastOrNull { it.key == PullToAdd.KEY } ?: return 0f
    return (info.viewportEndOffset - zone.offset).toFloat().coerceAtLeast(0f)
}

/** How far the pages sit above their resting place, the last page's bottom edge at the bottom of the screen. */
internal fun pulledPastEndPx(listState: LazyListState, lastPageIndex: Int): Float {
    val info = listState.layoutInfo
    val zone = info.visibleItemsInfo.lastOrNull { it.key == PullToAdd.KEY } ?: return 0f
    val lastPage = info.visibleItemsInfo.lastOrNull { it.index == lastPageIndex }
    val restAt = if (lastPage != null) lastPage.offset + lastPage.size else zone.offset
    return (info.viewportEndOffset - restAt).toFloat().coerceAtLeast(0f)
}

/**
 * True while letting go would add a page: the hint is violet. [fullPullPx] is the full pull and
 * [restShownPx] how much of the hint's area shows with nothing pulled (a note shorter than the screen).
 */
internal fun pullReady(
    pull: PullToAdd,
    listState: LazyListState,
    fullPullPx: Float,
    restShownPx: Float,
    pulledPx: Float,
): Boolean {
    if (!pull.touching) return false
    val shown = pullShownPx(listState)
    return shown - restShownPx >= fullPullPx * PullToAdd.READY && shown - pull.shownAtStart >= pulledPx
}

/**
 * Watches every touch on the pages without using any of it up: the pen, the eraser and scrolling
 * work as before. [onLift] runs when the last finger or the pen lifts, with true when the hint was
 * violet at that moment.
 */
internal fun Modifier.pullToAddTouches(
    pull: PullToAdd,
    listState: LazyListState,
    fullPullPx: Float,
    restShownPx: Float,
    onLift: (add: Boolean) -> Unit,
): Modifier = pointerInput(pull, listState, fullPullPx, restShownPx) {
    val pulledPx = PullToAdd.PULLED.toPx()
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        pull.shownAtStart = pullShownPx(listState)
        pull.touching = true
        var add = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.none { it.pressed }) break
            }
            add = pullReady(pull, listState, fullPullPx, restShownPx, pulledPx)
        } finally {
            pull.touching = false
        }
        onLift(add)
    }
}

/**
 * It never stays stuck showing the hint: whenever nothing is touching the pages and they have
 * stopped moving (after a flick, a half pull, opening the note or turning the tablet), they settle
 * back to the end of the last page. A new touch stops the settling at once. Runs until cancelled.
 */
internal suspend fun settleBack(pull: PullToAdd, listState: LazyListState, lastPageIndex: () -> Int) {
    snapshotFlow {
        !pull.touching && !pull.adding && (!listState.isScrollInProgress || pull.settling)
    }.collectLatest { idle ->
        if (!idle) return@collectLatest
        delay(40)
        val back = pulledPastEndPx(listState, lastPageIndex())
        if (back < 0.5f || !listState.canScrollBackward) return@collectLatest
        pull.settling = true
        try {
            listState.animateScrollBy(-back, tween(PullToAdd.SPRING_BACK_MS, easing = EaseOutQuart))
        } catch (e: CancellationException) {
            // Another scroll took over; only a real stop of this watcher goes on up.
            currentCoroutineContext().ensureActive()
        } finally {
            pull.settling = false
        }
    }
}

/**
 * The hint itself (sheet 20c): a 40 icon, 6 under it the words, 15 bold. [top] is how far under
 * the top of its area the icon starts.
 */
@Composable
internal fun PullZone(ready: Boolean, height: Dp, top: Dp, show: Boolean = true) {
    val color = if (ready) SliverColors.BrightViolet else SliverColors.SliverPurple
    // The hint shows only while a finger or the pen is on the note, and while the pages settle
    // back after it lifts (the designer): never after a jump from the page panel, a new page or
    // pasted pages. Its area keeps its size either way.
    if (!show) {
        androidx.compose.foundation.layout.Spacer(Modifier.fillMaxWidth().height(height))
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth().height(height).padding(top = top),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (ready) PullIcons.PlusCircle else PullIcons.ArrowUpCircle,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = if (ready) "Release to add page" else "Drag for new page",
            color = color,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Horizontal (item 93; the designer: pull pages there too): the same hint turned on its side,
 * its own copy so the upright one never changes. It sits past the last page, at the screen's
 * right edge when the pages do not fill the screen, in the middle from top to bottom, with a circled left-arrow; [length] is its area's width and [start]
 * how far in from the left of that area the icon starts.
 */
@Composable
internal fun PullZoneAcross(ready: Boolean, length: Dp, start: Dp, show: Boolean = true) {
    val color = if (ready) SliverColors.BrightViolet else SliverColors.SliverPurple
    if (!show) {
        androidx.compose.foundation.layout.Spacer(Modifier.fillMaxHeight().width(length))
        return
    }
    Column(
        modifier = Modifier.fillMaxHeight().width(length).padding(start = start),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            if (ready) PullIcons.PlusCircle else PullIcons.ArrowLeftCircle,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = if (ready) "Release to add page" else "Drag for new page",
            color = color,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** The hint's two icons, drawn like Sliver's other line icons on a 24 x 24 grid. */
private object PullIcons {
    private fun circled(name: String, inside: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 21f)
                arcTo(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 3f)
                close()
                inside()
            }
        }.build()

    val ArrowUpCircle = circled("arrow_up_circle") {
        moveTo(12f, 17f); lineTo(12f, 7.5f)
        moveTo(7.5f, 12f); lineTo(12f, 7.5f); lineTo(16.5f, 12f)
    }

    val ArrowLeftCircle = circled("arrow_left_circle") {
        moveTo(17f, 12f); lineTo(7.5f, 12f)
        moveTo(12f, 7.5f); lineTo(7.5f, 12f); lineTo(12f, 16.5f)
    }

    val PlusCircle = circled("plus_circle") {
        moveTo(12f, 7.5f); lineTo(12f, 16.5f)
        moveTo(7.5f, 12f); lineTo(16.5f, 12f)
    }
}
