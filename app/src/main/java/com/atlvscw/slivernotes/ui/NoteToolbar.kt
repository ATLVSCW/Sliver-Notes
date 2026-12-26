package com.atlvscw.slivernotes.ui

import androidx.compose.ui.graphics.vector.path

import androidx.compose.ui.draw.shadow

import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.foundation.layout.Column

import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.foundation.combinedClickable

import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The tools that stay picked until another is picked (item 76). One at a time. */
enum class NoteTool { Keyboard, Pen, Highlighter, Eraser, Lasso, WidthColor, Tape, Laser }

/** The toolbar's 15 spots (item 75; sheet 06a). */
internal enum class Spot { Straighten, Keyboard, Pen, Highlighter, Eraser, Lasso, WidthColor, Divider1, Tape, Undo, Redo, PageLock, Laser, Finger, Bookmark, Calculator, Stickers, Divider2, Customize }

/**
 * The 12 buttons Customize toolbar can move and hide (item 82; sheet 31), by the keys saved in
 * the app's settings, in the master's order (item 75). Customize is not among them: it stays last.
 */
object ToolbarButtons {
    val ORDER = listOf("straight", "keyboard", "pen", "highlighter", "eraser", "lasso", "widthcolor", "tape", "undo", "redo", "pagelock", "laser", "finger", "bookmark", "calculator", "stickers")

    /** Pen, Eraser and Undo cannot be hidden ("always shown"). */
    val ALWAYS_SHOWN = setOf("pen", "eraser", "undo")

    val LABELS = mapOf(
        "straight" to "Straighten lines", "keyboard" to "Keyboard", "pen" to "Pen", "highlighter" to "Highlighter",
        "eraser" to "Eraser", "lasso" to "Lasso", "widthcolor" to "Width and color", "tape" to "Tape", "undo" to "Undo", "redo" to "Redo",
        "pagelock" to "Page lock", "laser" to "Laser pointer", "finger" to "Finger drawing",
        // The reading bookmark (the designer): moves and hides like the others.
        "bookmark" to "Bookmark",
        // The calculator (the designer).
        "calculator" to "Calculator",
        // Stickers (the designer): at the end of the toolbar to start.
        "stickers" to "Stickers",
    )

    val ICONS: Map<String, ImageVector>
        get() = mapOf(
            "straight" to NoteIcons.Straighten, "keyboard" to NoteIcons.Keyboard, "pen" to NoteIcons.Pen,
            "highlighter" to NoteIcons.Highlighter, "eraser" to NoteIcons.Eraser, "lasso" to NoteIcons.Lasso,
            "widthcolor" to NoteIcons.WidthColor,
            "tape" to NoteIcons.Tape, "undo" to NoteIcons.Undo, "redo" to NoteIcons.Redo, "pagelock" to NoteIcons.PageLock,
            "laser" to NoteIcons.Laser, "finger" to NoteIcons.Finger, "bookmark" to SliverIcons.BookmarkOutline,
            "calculator" to NoteIcons.Calculator,
            "stickers" to NoteIcons.Stickers,
        )

    private val SPOTS = mapOf(
        "straight" to Spot.Straighten, "keyboard" to Spot.Keyboard, "pen" to Spot.Pen, "highlighter" to Spot.Highlighter,
        "eraser" to Spot.Eraser, "lasso" to Spot.Lasso, "widthcolor" to Spot.WidthColor, "tape" to Spot.Tape, "undo" to Spot.Undo, "redo" to Spot.Redo,
        "pagelock" to Spot.PageLock, "laser" to Spot.Laser, "finger" to Spot.Finger, "bookmark" to Spot.Bookmark,
        "calculator" to Spot.Calculator,
        "stickers" to Spot.Stickers,
    )

    /**
     * The spots to show: the buttons in [order] less the [hidden] ones, the first divider after
     * the seventh button in the order (hidden or not), then the second divider and Customize.
     */
    internal fun spots(order: List<String>, hidden: Set<String>): List<Spot> {
        val out = mutableListOf<Spot>()
        order.forEachIndexed { n, k ->
            val spot = SPOTS[k]
            if (spot != null && (k !in hidden || k in ALWAYS_SHOWN)) out += spot
            // After the seventh: Width and color (the designer) sits with the tools.
            if (n == 6) out += Spot.Divider1
        }
        out += Spot.Divider2
        out += Spot.Customize
        return out
    }
}

/** A short message shown directly under the button it belongs to (item 75; C.6). */
data class ToolTip(val text: String, val under: Rect, val id: Long = System.nanoTime())

private val ToolbarLight = Color(0xFF2C2D36)
private val ToolbarDark = Color(0xFF2A2B31)
private val ToolbarIcon = Color(0xFFF2F2F7)
private val PenStartColor = Color(0xFF000000)
private val HighlighterStartColor = Color(0xFFFFFF00)

/**
 * The note toolbar under the top bar, 48 dp tall, buttons 40 dp and 4 dp apart, grouped left with
 * the first icon under the first letter of the title (C.4, items 75, 109). On a window too narrow
 * for every button it scrolls sideways (item 110). The active tool and any toggle that is on sit
 * in a Sliver purple circle.
 */
@Composable
fun NoteToolbar(
    dark: Boolean,
    tool: NoteTool?,
    straighten: Boolean,
    pageLock: Boolean,
    finger: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    fullScreen: Boolean,
    penColor: Color = PenStartColor,
    /** The Highlighter tool's tip color (item 75: the icon shows the tool's current color). */
    highlighterColor: Color = HighlighterStartColor,
    /** Customize toolbar (item 82): the buttons' order and the hidden ones. */
    order: List<String> = ToolbarButtons.ORDER,
    hidden: Set<String> = emptySet(),
    onTool: (NoteTool, Rect) -> Unit,
    onStraighten: (Rect) -> Unit,
    onUndo: (Rect) -> Unit,
    onRedo: (Rect) -> Unit,
    onPageLock: (Rect) -> Unit,
    onFinger: (Rect) -> Unit,
    onCustomize: (Rect) -> Unit,
    onExitFullScreen: () -> Unit,
    /**
     * The reading bookmark (the designer, mock Bookmark_full_bar_2.png): always shown (not only in
     * Read only, the designer), by default right after Finger drawing; moves and hides in Customize toolbar like the others (the designer). Filled Sliver purple
     * when the page on screen is bookmarked. A tap opens its menu; a long-press removes the bookmark.
     */
    bookmarkShown: Boolean = true,
    bookmarked: Boolean = false,
    onBookmark: (Rect) -> Unit = {},
    onBookmarkLong: () -> Unit = {},
    /** The calculator: in the purple circle while its panel is open. */
    calculatorOpen: Boolean = false,
    onCalculator: (Rect) -> Unit = {},
    /** Stickers: in the purple circle while its panel is open. */
    stickersOpen: Boolean = false,
    onStickers: (Rect) -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp).background(if (dark) ToolbarDark else ToolbarLight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                // The title starts 56 dp in (4 dp bar edge, 48 dp Back, 4 dp gap); a 40 dp button
                // starting at 48 dp puts its 24 dp icon at 56 dp, under the title's first letter.
                // On the Right layout (item 58) Customize is first, at the left end, 19 dp in.
                .padding(start = if (LayoutSide.left) 48.dp else 19.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The Right layout: Customize and its divider come first; every other button keeps
            // its place in the order, and no icon is turned around.
            val spots = ToolbarButtons.spots(order, hidden)
            for (spot in if (LayoutSide.left) spots else listOf(Spot.Customize, Spot.Divider2) + spots.dropLast(2)) {
                when (spot) {
                    Spot.Divider1 -> Box(
                        modifier = Modifier.width(1.dp).height(24.dp).background(ToolbarIcon.copy(alpha = 0.35f)),
                    )
                    Spot.Divider2 -> Box(modifier = Modifier.width(1.dp).height(24.dp).background(ToolbarIcon.copy(alpha = 0.35f)))
                    Spot.Bookmark -> if (bookmarkShown) BookmarkButton(bookmarked, onBookmark, onBookmarkLong)
                    Spot.Straighten -> ToolButton(NoteIcons.Straighten, "Straighten lines", on = straighten, onTap = onStraighten)
                    Spot.Keyboard -> ToolButton(NoteIcons.Keyboard, "Keyboard", on = tool == NoteTool.Keyboard) { onTool(NoteTool.Keyboard, it) }
                    // The Pen and Highlighter icons show their current color (item 75). The Pen's
                    // comes from the pen panel; the Highlighter shows its starting color (item 8.4)
                    // until its panel is built.
                    // As in the prototype, it is white while the Pen is on, so it shows on the circle.
                    Spot.Pen -> ToolButton(NoteIcons.Pen, "Pen", on = tool == NoteTool.Pen, tint = penColor, outline = penOutline(penColor)) { onTool(NoteTool.Pen, it) }
                    Spot.Highlighter -> ToolButton(NoteIcons.Highlighter, "Highlighter", on = tool == NoteTool.Highlighter, tint = highlighterColor, outline = penOutline(highlighterColor), outlineIcon = NoteIcons.HighlighterOutline) { onTool(NoteTool.Highlighter, it) }
                    Spot.Eraser -> ToolButton(NoteIcons.Eraser, "Eraser", on = tool == NoteTool.Eraser) { onTool(NoteTool.Eraser, it) }
                    Spot.Lasso -> ToolButton(NoteIcons.Lasso, "Lasso", on = tool == NoteTool.Lasso) { onTool(NoteTool.Lasso, it) }
                    Spot.WidthColor -> ToolButton(NoteIcons.WidthColor, "Width and color", on = tool == NoteTool.WidthColor) { onTool(NoteTool.WidthColor, it) }
                    Spot.Tape -> ToolButton(NoteIcons.Tape, "Tape", on = tool == NoteTool.Tape) { onTool(NoteTool.Tape, it) }
                    Spot.Undo -> ToolButton(NoteIcons.Undo, "Undo", dimmed = !canUndo, flashes = true, onTap = onUndo)
                    Spot.Redo -> ToolButton(NoteIcons.Redo, "Redo", dimmed = !canRedo, flashes = true, onTap = onRedo)
                    Spot.PageLock -> ToolButton(NoteIcons.PageLock, "Page lock", on = pageLock, onTap = onPageLock)
                    Spot.Laser -> ToolButton(NoteIcons.Laser, "Laser pointer", on = tool == NoteTool.Laser) { onTool(NoteTool.Laser, it) }
                    Spot.Finger -> ToolButton(NoteIcons.Finger, "Finger drawing", on = finger, onTap = onFinger)
                    Spot.Calculator -> ToolButton(NoteIcons.Calculator, "Calculator", on = calculatorOpen, onTap = onCalculator)
                    Spot.Stickers -> ToolButton(NoteIcons.Stickers, "Stickers", on = stickersOpen, onTap = onStickers)
                    Spot.Customize -> ToolButton(NoteIcons.Customize, "Customize toolbar", onTap = onCustomize)
                }
            }
        }
        // Full screen hides the top bar and keeps the toolbar (item 74); this button brings the
        // top bar back. Android's Back does the same.
        if (fullScreen) {
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF43444F))
                    .clickable(onClick = onExitFullScreen),
                contentAlignment = Alignment.Center,
            ) {
                Icon(NoteIcons.ExitFullScreen, contentDescription = "Exit full screen", tint = Color(0xFFEDEDF3), modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** How long the Undo and Redo buttons stay purple after a tap. */
private const val FLASH_MS = 200L

@Composable
private fun ToolButton(
    icon: ImageVector,
    label: String,
    on: Boolean = false,
    dimmed: Boolean = false,
    tint: Color = ToolbarIcon,
    /**
     * Undo and Redo (item 75; the designer): each tap flashes the button Sliver
     * purple, so it is clear the tap landed even before the change shows. Starting numbers, for the designer
     * to change after seeing them: a full purple circle at once, held for 200 ms, then gone at
     * once with no fade (the designer: the fade "turns from sliver purple to pink"), the same in
     * dark mode. No sound and no vibration.
     *
     * The flash is timed by the clock, not by Android's animation system: with animations turned
     * off or sped up in the tablet's settings an animation ends at once and nothing would show
     * (the designer saw no flash in Build 90). It is also painted over the button, not under the icon's
     * background, so it shows whatever the button's own color is.
     */
    flashes: Boolean = false,
    /** The Pen and the Highlighter (the designer): an outline drawn under the icon, in this color. */
    outline: Color? = null,
    /** The outline's shape; the Pen's unless given (the Highlighter gives its own). */
    outlineIcon: androidx.compose.ui.graphics.vector.ImageVector = NoteIcons.PenOutline,
    onTap: (Rect) -> Unit,
) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var flash by remember { mutableFloatStateOf(0f) }
    val flashJob = remember { arrayOfNulls<Job>(1) }
    val flashScope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .size(40.dp)
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .clip(CircleShape)
            .background(if (on) SliverColors.SliverPurple else Color.Transparent)
            // Read while drawing, so every step of the fade is painted without building the
            // button again.
            .drawBehind { if (flash > 0f) drawCircle(SliverColors.SliverPurple.copy(alpha = flash)) }
            .clickable {
                if (flashes) {
                    flashJob[0]?.cancel()
                    flash = 1f
                    flashJob[0] = flashScope.launch {
                        // Full purple, then gone at once (the designer: no fade; fading purple
                        // over the dark bar looked pink).
                        delay(FLASH_MS)
                        flash = 0f
                    }
                }
                onTap(bounds)
            },
        contentAlignment = Alignment.Center,
    ) {
        if (outline != null) {
            Icon(outlineIcon, contentDescription = null, tint = outline, modifier = Modifier.size(24.dp).alpha(if (dimmed) 0.4f else 1f))
        }
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp).alpha(if (dimmed) 0.4f else 1f))
    }
}

/**
 * The reading bookmark button (its own copy of the toolbar button, with a long-press). Bookmarked:
 * the ribbon filled Sliver purple under its light outline, so it shows on the dark bar.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun BookmarkButton(bookmarked: Boolean, onTap: (Rect) -> Unit, onLong: () -> Unit) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier = Modifier
            .size(40.dp)
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .clip(CircleShape)
            .combinedClickable(onClick = { onTap(bounds) }, onLongClick = onLong),
        contentAlignment = Alignment.Center,
    ) {
        if (bookmarked) {
            // Filled mint on a bookmarked page, the same as the side panel's ribbon (item 520).
            Icon(SliverIcons.Bookmark, contentDescription = null, tint = Color(0xFF30FFC4), modifier = Modifier.size(24.dp))
        }
        // The outline turns mint too on a bookmarked page, so the whole mark is mint (item 520).
        Icon(SliverIcons.BookmarkOutline, contentDescription = if (bookmarked) "Bookmarked" else "Bookmark", tint = if (bookmarked) Color(0xFF30FFC4) else ToolbarIcon, modifier = Modifier.size(24.dp))
    }
}

/**
 * The Pen icon's outline (the designer, mocked and approved): the icon always shows the pen's
 * color, picked or not, with a white outline, or a black one for white and very light colors.
 */
private fun penOutline(color: Color): Color =
    if (0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue > 0.7f) Color.Black else Color.White

/**
 * The small dark pop-up directly under its button, shown for 400 ms (C.6). It has no touch
 * handling, so touches pass straight through to the page. Near the right edge it moves left just
 * enough to stay on screen (item 75). [origin] is where the note screen sits in the window.
 */
@Composable
fun ToolTipLayer(tip: ToolTip?, origin: Offset, onDone: () -> Unit) {
    if (tip == null) return
    LaunchedEffect(tip.id) {
        delay(400)
        onDone()
    }
    val gap = 6.dp
    Text(
        text = tip.text,
        color = Color(0xFFEDEDF3),
        fontSize = 13.sp,
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val edge = 4.dp.roundToPx()
                val wanted = (tip.under.left - origin.x).roundToInt()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                val y = (tip.under.bottom - origin.y).roundToInt() + gap.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .background(Color(0xFF2C2D36), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/**
 * The reading bookmark's menu (the designer, mocks Bookmark_menu_a and _b): directly under the
 * ribbon, in the page panel menu's dark look. "Bookmark this page" or "Remove bookmark", then
 * "Show bookmarks". A tap anywhere else closes it. [under] is the ribbon's bounds in the window.
 */
@Composable
fun BookmarkMenuLayer(
    under: Rect?,
    origin: Offset,
    bookmarked: Boolean,
    onToggle: () -> Unit,
    onShow: () -> Unit,
    onClose: () -> Unit,
) {
    if (under == null) return
    androidx.activity.compose.BackHandler { onClose() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onClose() } },
    ) {
        Column(
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val edge = 4.dp.roundToPx()
                    val wanted = (under.left - origin.x).roundToInt()
                    val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                    val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
                }
                .width(210.dp)
                .shadow(6.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF2C2D36))
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            BookmarkMenuRow(SliverIcons.BookmarkOutline, if (bookmarked) "Remove bookmark" else "Bookmark this page", onToggle)
            BookmarkMenuRow(BookmarkListIcon, "Show bookmarks", onShow)
        }
    }
}

@Composable
private fun BookmarkMenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color(0xFFEDEDF3), modifier = Modifier.size(22.dp))
        Text(label, color = Color(0xFFEDEDF3), fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Three lines, the last one shorter: a list of bookmarks. */
private val BookmarkListIcon: ImageVector = ImageVector.Builder("bookmark_list", 24.dp, 24.dp, 24f, 24f).apply {
    path(
        stroke = androidx.compose.ui.graphics.SolidColor(Color.Black),
        strokeLineWidth = 2f,
        strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
    ) {
        moveTo(4f, 6f); lineTo(20f, 6f)
        moveTo(4f, 12f); lineTo(20f, 12f)
        moveTo(4f, 18f); lineTo(14f, 18f)
    }
}.build()
