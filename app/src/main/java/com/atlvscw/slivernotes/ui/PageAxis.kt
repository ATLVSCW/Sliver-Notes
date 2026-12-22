package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.atlvscw.slivernotes.note.PageLook
import kotlin.math.roundToInt

/**
 * Scroll direction (master item 93; the designer, Scroll_Direction_Mock_1, choice A). Vertical:
 * the pages stack downward, each as wide as the pages' area, as always. Horizontal: page 1, then
 * page 2 to its right, and so on, scrolled sideways; each page is as big as fits whole in the
 * pages' area (upright that is the same size as Vertical; on its side about two pages show, like
 * a book), in the middle from top to bottom.
 *
 * The tools ask here which page a touch is on, how many pixels a point is, and where the page's
 * top left corner is, in the pages' own 100% measures, so they work the same both ways.
 */
internal object PageAxis {
    /** The open note scrolls sideways. */
    var horizontal by mutableStateOf(false)

    /**
     * Horizontal typing (the designer): how far the pages are lifted, in screen pixels, so the
     * cursor stays above the keyboard; the pages do not scroll up and down there. 0 when the
     * keyboard is down.
     */
    var lift by mutableFloatStateOf(0f)

    /**
     * The keyboard's and the system bars' insets (set by the note screen). The screen's bottom
     * padding is the larger of the two, so the keyboard makes the pages' area shorter by their
     * difference; [areaH] has that added back, so the pages keep their size while typing (a
     * test, Build 308: they shrank).
     */
    var ime: androidx.compose.foundation.layout.WindowInsets? = null
    var bars: androidx.compose.foundation.layout.WindowInsets? = null

    /**
     * Horizontal, zoomed in: moves the pages up (less than 0) or down by so many screen pixels,
     * as far as the zoom's own pan goes, and says how far they went (set by the note screen).
     * Typing uses it so the cursor's line is brought onto the screen.
     */
    var pan: ((Float) -> Float)? = null

    /** Where the pages' area starts and ends on the screen, from the top, in pixels; 0 when not known. */
    var areaTop = 0f
    var areaBottom = 0f

    /** Horizontal typing is flipping to another page: the cursor's own sideways follow waits. */
    var flipping = false

    /** The pages' area on the screen at 100%, in pixels (set by [zoomed]). */
    var areaW by mutableIntStateOf(0)
    var areaH by mutableIntStateOf(0)

    /** Horizontal: how wide [look] is drawn, the whole page fitting the area. */
    fun fitWidth(look: PageLook): Int {
        val w = areaW
        val h = areaH
        if (w <= 0 || h <= 0) return w.coerceAtLeast(1)
        return minOf(w.toFloat(), h * look.width / look.height).roundToInt().coerceAtLeast(1)
    }

    /** How tall a page [widthPx] wide is drawn: the same rounding as the page's own aspectRatio. */
    fun heightFor(look: PageLook, widthPx: Int): Int = (widthPx / (look.width / look.height)).roundToInt()

    /** Horizontal: how far down the page's top is, centered from top to bottom. */
    fun topFor(look: PageLook, widthPx: Int): Int = ((areaH - heightFor(look, widthPx)) / 2f).roundToInt().coerceAtLeast(0)
}

/** How wide page [look] is drawn, in pixels: the area's width (Vertical) or the whole page fitting (Horizontal). */
internal fun LazyListState.pageWidthPx(look: PageLook): Int =
    if (PageAxis.horizontal) PageAxis.fitWidth(look) else layoutInfo.viewportSize.width

/** The page item under [p] (in the pages' own measures), or null. */
internal fun LazyListState.pageUnder(p: Offset): LazyListItemInfo? {
    val along = if (PageAxis.horizontal) p.x else p.y
    return layoutInfo.visibleItemsInfo.firstOrNull { along >= it.offset && along < it.offset + it.size }
}

/** Where page [info]'s top left corner is, in the pages' own measures. */
internal fun pageOrigin(info: LazyListItemInfo, look: PageLook, widthPx: Int): Offset =
    if (PageAxis.horizontal) {
        Offset(info.offset.toFloat(), PageAxis.topFor(look, widthPx).toFloat())
    } else {
        Offset(0f, info.offset.toFloat())
    }

/** How tall page [info] is drawn, in pixels. */
internal fun pageHeightPx(info: LazyListItemInfo, look: PageLook, widthPx: Int): Float =
    if (PageAxis.horizontal) PageAxis.heightFor(look, widthPx).toFloat() else info.size.toFloat()

/** A point on a page: the page, the point in pixels from the page's top left corner, and how wide the page is drawn. */
internal class PageSpot(val page: com.atlvscw.slivernotes.note.NoteSession.PageInfo, val local: Offset, val widthPx: Int)
