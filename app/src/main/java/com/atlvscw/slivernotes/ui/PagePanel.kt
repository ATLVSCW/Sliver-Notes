package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PagePainter
import com.atlvscw.slivernotes.note.Pictures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// The page panel's look (item 88; app prototype .ppanel, .thumb, .pnum, .pphead).
private val PanelFill = Color(0xFF2C2D36)
private val PanelWords = Color(0xFFEDEDF3)
private val PanelAccent = Color(0xFF4700B5)
private val PanelDim = Color(0xFF8E90A2)
private val BookmarkMint = Color(0xFF30FFC4)
private val DotsFill = Color(0xCC565970)
private val AddDash = Color(0xFF74778C)

/** Thumbnail box (item 88; C.4): 88 x 124 dp, the page fitted inside, keeping its shape. */
private val ThumbW = 88.dp
private val ThumbH = 124.dp

/**
 * A page held in the page panel (item 88.4): which page, and where its dark see-through copy
 * sits on the screen (top left, in root pixels) and how big. The note screen draws the copy
 * ([PageGhost]) over everything, the panel and the open page alike.
 */
class PageDrag {
    var heldId by mutableStateOf<String?>(null)
    var ghostX by mutableFloatStateOf(0f)
    var ghostY by mutableFloatStateOf(0f)
    var ghostW by mutableIntStateOf(0)
    var ghostH by mutableIntStateOf(0)

    /** Select mode (88.2) and the pages picked in it. */
    var selecting by mutableStateOf(false)
    var picked by mutableStateOf<Set<String>>(emptySet())

    /** The Bookmark filter (88.1): only bookmarked pages show. */
    var bookmarksOnly by mutableStateOf(false)

    fun endSelect() {
        selecting = false
        picked = emptySet()
    }
}

/** The thumbnail's size in dp for a page [w] x [h] points: 88 x 124 at most, the page's shape. */
private fun thumbSize(w: Float, h: Float): Pair<Float, Float> {
    val fit = minOf(ThumbW.value / w, ThumbH.value / h)
    return w * fit to h * fit
}

/**
 * The page panel (item 88; sheets 20, 20b), a 120 dp column on the left of the pages. Part one
 * of the panel (the designer): the page counter, live thumbnails with their page numbers, the
 * current page in a #4700B5 ring, a tap jumps to a page, the add-page tile at the end, and drag
 * to reorder (88.4): long-press a thumbnail and keep holding; its slot goes empty with only its
 * number left, a dark see-through copy follows the pen or finger anywhere on the screen, the
 * other pages slide apart, and letting go drops the page into the gap. The panel scrolls by
 * itself while the page is held near its top or bottom. The 3-dot buttons and the bookmark
 * ribbons are shown in place and do nothing yet (part two).
 */
@Composable
fun PagePanel(
    session: NoteSession,
    version: Int,
    currentPageId: String?,
    canEdit: Boolean,
    drag: PageDrag,
    onJump: (String) -> Unit,
    onAddEnd: () -> Unit,
    onMoved: (String) -> Unit,
    onAddAfter: (String) -> Unit = {},
    onAskDelete: (String, Int) -> Unit = { _, _ -> },
    onBookmark: (String, Boolean) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    // The panel's own 3-dot menu (88.1): Select, Bookmark.
    var topMenu by remember { mutableStateOf(false) }
    val latestBookmark = rememberUpdatedState(onBookmark)
    // A thumbnail's 3-dot menu (88.5): which page, and how far down the panel its thumbnail is.
    var menu by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val headPx = with(LocalDensity.current) { 36.dp.roundToPx() }
    val pages = session.pages.also { version }
    val byId = pages.associateBy { it.id }
    // The panel's own order while a page is held, so nothing is saved until it is dropped.
    var order by remember(session) { mutableStateOf(pages.map { it.id }) }
    var saving by remember(session) { mutableStateOf(false) }
    LaunchedEffect(version) { if (drag.heldId == null && !saving) order = session.pages.map { it.id } }
    // Pages that are gone (deleted, cut, an Undo) are no longer picked.
    LaunchedEffect(version) {
        val ids = session.pages.map { it.id }.toSet()
        if (!ids.containsAll(drag.picked)) drag.picked = drag.picked intersect ids
    }
    // The panel opens at the page being looked at (the designer, Build 176: it opened at the
    // top of a 368 page note): that page's thumbnail is first put at the top, before anything is
    // shown, then moved to the middle of the panel once the panel's height is known.
    val openAt = remember(session) {
        val list = if (drag.bookmarksOnly) pages.filter { it.bookmarked } else pages
        list.indexOfFirst { it.id == currentPageId }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = openAt)
    LaunchedEffect(session) {
        val info = snapshotFlow { listState.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        val thumb = info.visibleItemsInfo.firstOrNull { it.index == openAt } ?: return@LaunchedEffect
        val room = info.viewportEndOffset - info.viewportStartOffset
        listState.scrollToItem(openAt, -((room - thumb.size) / 2).coerceAtLeast(0))
    }
    // While the panel is open it follows the note (the designer): when the note itself is
    // scrolled to another page, that page's thumbnail glides to the middle of the panel. Only
    // then: a tap on a thumbnail ([tappedId]) leaves the panel where it is, and nothing moves
    // while the panel is being scrolled or a page is held.
    var tappedId by remember(session) { mutableStateOf<String?>(null) }
    var followedId by remember(session) { mutableStateOf(currentPageId) }
    LaunchedEffect(currentPageId) {
        val id = currentPageId ?: return@LaunchedEffect
        if (id == followedId) return@LaunchedEffect
        followedId = id
        if (id == tappedId) return@LaunchedEffect
        tappedId = null
        if (drag.heldId != null || listState.isScrollInProgress) return@LaunchedEffect
        val list = if (drag.bookmarksOnly) order.filter { byId[it]?.bookmarked == true } else order
        val i = list.indexOf(id)
        if (i < 0) return@LaunchedEffect
        val info = listState.layoutInfo
        val room = info.viewportEndOffset - info.viewportStartOffset
        val size = info.visibleItemsInfo.firstOrNull { it.index == i }?.size
            ?: info.visibleItemsInfo.firstOrNull()?.size ?: 0
        listState.animateScrollToItem(i, -((room - size) / 2).coerceAtLeast(0))
    }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val latestCanEdit = rememberUpdatedState(canEdit)
    val latestById = rememberUpdatedState(byId)
    val latestJump = rememberUpdatedState(onJump)
    val latestAddEnd = rememberUpdatedState(onAddEnd)
    val latestMoved = rememberUpdatedState(onMoved)
    // The list's top left on the screen, in root pixels, read while it is laid out. Kept as a
    // plain point: asking the layout itself later crashed (Build 154; it was no longer attached).
    var listOrigin by remember { mutableStateOf(Offset.Zero) }
    val edgePx = with(density) { 48.dp.toPx() }
    val stepPx = with(density) { 12.dp.toPx() }
    val sidePx = with(density) { 16.dp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }
    var edgeDir by remember { mutableIntStateOf(0) }
    var lastY by remember { mutableFloatStateOf(0f) }

    fun itemAt(y: Float): LazyListItemInfo? =
        listState.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }

    /** The held page moves to the place of the page under [y]; past the last page, to the end. */
    fun follow(y: Float) {
        val held = drag.heldId ?: return
        val under = itemAt(y)
        val target = when {
            under == null -> if (y < 0f) return else order.size - 1
            under.key == ADD_KEY -> order.size - 1
            else -> order.indexOf(under.key as String)
        }
        val from = order.indexOf(held)
        if (from < 0 || target < 0 || target == from) return
        // The list stays where it is: without this it follows its first page when that page is
        // the one moved, and jumps (Build 156: picking up page 1 threw the panel to the end).
        listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        order = order.toMutableList().apply { removeAt(from); add(target, held) }
    }

    // Held near the panel's top or bottom edge, the panel scrolls by itself (item 88).
    LaunchedEffect(listState) {
        snapshotFlow { edgeDir }.collectLatest { dir ->
            if (dir == 0) return@collectLatest
            while (true) {
                listState.scrollBy(dir * stepPx)
                follow(lastY)
                kotlinx.coroutines.delay(16)
            }
        }
    }

    // The other pages' thumbnails are drawn quietly, nearest the page in view first, so a fast
    // scroll through the panel finds them ready (the designer). Up to 300 pages each way.
    LaunchedEffect(session, version) {
        val all = session.pages
        val start = all.indexOfFirst { it.id == currentPageId }.coerceAtLeast(0)
        for (d in 0..300) {
            for (i in if (d == 0) listOf(start) else listOf(start + d, start - d)) {
                val p = all.getOrNull(i) ?: continue
                val (wDp, _) = thumbSize(p.look.width, p.look.height)
                val px = with(density) { wDp.dp.roundToPx() }.coerceAtLeast(1)
                if (PageThumbs.cached(session, p.id, px) == null) {
                    PageThumbs.render(session, p, px, fresh = false, version = InkPages.version(session.inkKey, p.id))
                    kotlinx.coroutines.delay(20)
                }
            }
        }
    }

    val cur = pages.indexOfFirst { it.id == currentPageId }.coerceAtLeast(0)
    Box(modifier = modifier) {
    menu?.let { (pageId, y) ->
        // Kept for the Delete question, which opens beside the panel at this page's height.
        val menuY = y
        // The thumbnail's menu (88.5; prototype .tmenu): Add page, Delete. The first tap anywhere
        // outside it only closes it (88.6).
        androidx.compose.ui.window.Popup(
            // On the Right layout (item 58) the menu opens toward the page: it is 160 dp wide and the panel 120.
            offset = IntOffset(with(density) { (if (LayoutSide.left) 70.dp else (120 - 70 - 160).dp).roundToPx() }, y),
            onDismissRequest = { menu = null },
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) {
            Column(
                modifier = Modifier
                    .width(160.dp)
                    .shadow(6.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelFill),
            ) {
                PanelMenuRow(SliverIcons.Plus, "Add page") {
                    menu = null
                    onAddAfter(pageId)
                }
                PanelMenuRow(SliverIcons.Trash, "Delete") {
                    menu = null
                    onAskDelete(pageId, menuY)
                }
            }
        }
    }
    if (topMenu) {
        // The panel's menu (88.1; prototype .ppmenu): Select, and Bookmark with a check while
        // only bookmarked pages show.
        androidx.compose.ui.window.Popup(
            // On the Right layout the menu, 170 dp wide, ends 8 dp inside the panel's right edge.
            offset = IntOffset(with(density) { (if (LayoutSide.left) 8.dp else (120 - 8 - 170).dp).roundToPx() }, with(density) { 40.dp.roundToPx() }),
            onDismissRequest = { topMenu = false },
            properties = androidx.compose.ui.window.PopupProperties(focusable = true),
        ) {
            Column(
                modifier = Modifier
                    .width(170.dp)
                    .shadow(6.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelFill),
            ) {
                PanelMenuRow(SliverIcons.Select, "Select") {
                    topMenu = false
                    drag.picked = emptySet()
                    drag.selecting = true
                }
                PanelMenuRow(if (drag.bookmarksOnly) SliverIcons.Bookmark else SliverIcons.BookmarkOutline, "Bookmark", check = drag.bookmarksOnly) {
                    topMenu = false
                    drag.bookmarksOnly = !drag.bookmarksOnly
                }
            }
        }
    }
    Column(modifier = Modifier.width(120.dp).fillMaxHeight().background(PanelFill)) {
        if (drag.selecting) {
            // Select mode's header (88.2): the "All" circle and the count.
            val all = pages.isNotEmpty() && drag.picked.size == pages.size
            Row(
                modifier = Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                    ) { drag.picked = if (all) emptySet() else pages.map { it.id }.toSet() },
                ) {
                    PickCircle(all, onThumb = false)
                    Text("All", color = PanelWords, fontSize = 11.sp)
                }
                Text(
                    "${drag.picked.size} selected",
                    color = PanelWords,
                    fontSize = 13.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        } else {
            // The page counter and the panel's 3-dot button (88.1).
            Row(
                modifier = Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // On the Right layout (item 58) the 3-dot button is first and the counter last.
                val counter: @Composable () -> Unit = {
                Text("${cur + 1}/${pages.size}", color = PanelWords, fontSize = 13.sp, maxLines = 1)
                }
                val dots: @Composable () -> Unit = {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (topMenu) PanelAccent else Color.Transparent)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                        ) { topMenu = !topMenu },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.MoreVertical, contentDescription = "Page panel menu", tint = PanelWords, modifier = Modifier.size(20.dp))
                }
                }
                if (LayoutSide.left) {
                    counter()
                    Spacer(Modifier.weight(1f))
                    dots()
                } else {
                    dots()
                    Spacer(Modifier.weight(1f))
                    counter()
                }
            }
        }
        if (drag.bookmarksOnly && pages.none { it.bookmarked }) {
            Text(
                "No bookmarked pages",
                color = Color(0xFFA9AABB),
                fontSize = 12.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp, start = 8.dp, end = 8.dp),
            )
        }
        LazyColumn(
            state = listState,
            userScrollEnabled = drag.heldId == null,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onGloballyPositioned { if (it.isAttached) listOrigin = it.positionInRoot() }
                .pointerInput(session) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val hit = itemAt(down.position.y)
                        val key = hit?.key as? String
                        if (hit == null || key == null) {
                            // The panel's gray under the pages: a tap there ends select mode (88.2).
                            if (drag.selecting) {
                                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                                if (up != null) drag.endSelect()
                            }
                            return@awaitEachGesture
                        }
                        val slop = viewConfiguration.touchSlop
                        var moved = false
                        var lifted = false
                        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) {
                                    moved = true
                                    break
                                }
                                if (!c.pressed) {
                                    lifted = true
                                    break
                                }
                            }
                        }
                        // A touch that moves before the long-press scrolls the panel.
                        if (moved) return@awaitEachGesture
                        if (lifted) {
                            if (key == ADD_KEY) {
                                if (latestCanEdit.value) latestAddEnd.value()
                            } else when (thumbButton(hit, down.position, latestById.value[key], sidePx, marginPx, density)) {
                                // Beside the thumbnail, on the panel's gray: one tap there ends
                                // select mode and does nothing else (88.2).
                                -1 -> if (drag.selecting) drag.endSelect()
                                // The bookmark ribbon turns the page's bookmark on or off (88.5).
                                1 -> if (latestCanEdit.value) latestBookmark.value(key, latestById.value[key]?.bookmarked != true)
                                // The 3-dot button (hidden in select mode): its menu.
                                2 -> if (drag.selecting) {
                                    drag.picked = if (key in drag.picked) drag.picked - key else drag.picked + key
                                } else if (latestCanEdit.value) {
                                    menu = key to (headPx + hit.offset + marginPx.roundToInt())
                                }
                                // In select mode a tap picks the page or lets it go (88.2).
                                else -> if (drag.selecting) {
                                    drag.picked = if (key in drag.picked) drag.picked - key else drag.picked + key
                                } else {
                                    tappedId = key
                                    latestJump.value(key)
                                }
                            }
                            return@awaitEachGesture
                        }
                        if (key == ADD_KEY || !latestCanEdit.value) return@awaitEachGesture
                        if (thumbButton(hit, down.position, latestById.value[key], sidePx, marginPx, density) == -1) return@awaitEachGesture
                        val look = latestById.value[key]?.look ?: return@awaitEachGesture
                        // The long-press: the page is held (88.4).
                        val (wDp, hDp) = thumbSize(look.width, look.height)
                        val left = sidePx + (with(density) { ThumbW.toPx() } - with(density) { wDp.dp.toPx() }) / 2f
                        val top = hit.offset + marginPx
                        val grab = Offset(down.position.x - left, down.position.y - top)
                        fun place(at: Offset) {
                            drag.ghostX = listOrigin.x + at.x - grab.x
                            drag.ghostY = listOrigin.y + at.y - grab.y
                        }
                        drag.ghostW = with(density) { wDp.dp.roundToPx() }
                        drag.ghostH = with(density) { hDp.dp.roundToPx() }
                        place(down.position)
                        drag.heldId = key
                        val startIndex = order.indexOf(key)
                        // With the Bookmark filter on, the page is only picked, not moved.
                        val canMove = !drag.bookmarksOnly
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val c = event.changes.firstOrNull { it.id == down.id }
                                event.changes.forEach { it.consume() }
                                if (c == null || !c.pressed) break
                                if (!canMove) continue
                                place(c.position)
                                lastY = c.position.y
                                follow(c.position.y)
                                val h = size.height.toFloat()
                                edgeDir = when {
                                    c.position.y < edgePx -> -1
                                    c.position.y > h - edgePx -> 1
                                    else -> 0
                                }
                            }
                        } finally {
                            edgeDir = 0
                            val to = order.indexOf(key)
                            drag.heldId = null
                            // A long-press let go without moving the page starts select mode with
                            // that page picked (88.2). A page that was dragged to a new place is
                            // only moved (the designer, replacing 88.4's "select mode shows once
                            // it is dropped"), unless select mode was already on.
                            if (to == startIndex || drag.selecting) {
                                drag.selecting = true
                                drag.picked = drag.picked + key
                            }
                            if (to >= 0 && to != startIndex) {
                                saving = true
                                scope.launch {
                                    if (session.movePage(key, to)) {
                                        // One Undo step puts the page back (the designer).
                                        com.atlvscw.slivernotes.note.InkHistory.of(session)
                                            .moved(com.atlvscw.slivernotes.note.NoteHistory.PageMove(key, startIndex, to))
                                        latestMoved.value(key)
                                    }
                                    order = session.pages.map { it.id }
                                    saving = false
                                }
                            }
                        }
                    }
                },
        ) {
            items(if (drag.bookmarksOnly) order.filter { byId[it]?.bookmarked == true } else order, key = { it }) { id ->
                val page = byId[id] ?: return@items
                val index = order.indexOf(id)
                Column(
                    modifier = Modifier.animateItem(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(modifier = Modifier.width(ThumbW).padding(top = 8.dp), contentAlignment = Alignment.TopCenter) {
                        // The held page's slot stays empty, with only its number under it (88.4).
                        Box(modifier = Modifier.alpha(if (drag.heldId == id) 0f else 1f)) {
                            PageThumb(
                                session, page,
                                ring = id == currentPageId && !drag.selecting,
                                selecting = drag.selecting,
                                picked = id in drag.picked,
                            )
                        }
                    }
                    // Only the page number under the thumbnail (88.10), counted from the order shown.
                    Text("${index + 1}", color = PanelWords, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            // Not in select mode (prototype).
            if (!drag.selecting) item(key = ADD_KEY) {
                // The add-page tile at the end (item 88): a dashed outline with a +.
                Box(
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .width(ThumbW)
                        .height(ThumbH)
                        .drawBehind {
                            val w = 2.dp.toPx()
                            drawRoundRect(
                                AddDash,
                                topLeft = Offset(w / 2f, w / 2f),
                                size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
                                cornerRadius = CornerRadius(4.dp.toPx()),
                                style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Plus, contentDescription = "Add page", tint = PanelWords, modifier = Modifier.size(26.dp))
                }
            }
        }
    }
    }
}

@Composable
private fun PanelMenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, check: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = PanelWords, modifier = Modifier.size(22.dp))
        Text(label, color = PanelWords, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
        if (check) {
            Spacer(Modifier.weight(1f))
            Icon(SliverIcons.Check, contentDescription = null, tint = PanelWords, modifier = Modifier.size(20.dp))
        }
    }
}

/** The pick circle (88.2): 20 dp, a 2 dp outline; picked, filled bright violet with a white check. */
@Composable
private fun PickCircle(on: Boolean, onThumb: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(if (on) PickViolet else if (onThumb) Color(0x99FFFFFF) else Color.Transparent)
            .drawBehind {
                val w = 2.dp.toPx()
                drawCircle(
                    if (on) PickViolet else if (onThumb) Color(0xFF565970) else PanelWords,
                    radius = size.minDimension / 2f - w / 2f,
                    style = Stroke(w),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (on) Icon(SliverIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

private val PickViolet = Color(0xFF7319FF)

private const val ADD_KEY = "add-page-tile"

/** -1 when [at] is beside the thumbnail, 1 on its bookmark ribbon, 2 on its 3-dot button, else 0. */
private fun thumbButton(
    hit: LazyListItemInfo,
    at: Offset,
    page: NoteSession.PageInfo?,
    sidePx: Float,
    marginPx: Float,
    density: androidx.compose.ui.unit.Density,
): Int {
    val look = page?.look ?: return 0
    val (wDp, hDp) = thumbSize(look.width, look.height)
    with(density) {
        val left = sidePx + (ThumbW.toPx() - wDp.dp.toPx()) / 2f
        val top = hit.offset + marginPx
        val right = left + wDp.dp.toPx()
        val bottom = top + hDp.dp.toPx()
        if (at.x < left || at.x > right || at.y < top || at.y > bottom) return -1
        // A generous touch area around the small ribbon (the designer): 40 dp at the top right corner.
        // On the Right layout (item 58) the ribbon is at the top left corner.
        val ribbon = (if (LayoutSide.left) at.x > right - 40.dp.toPx() else at.x < left + 40.dp.toPx()) && at.y < top + 40.dp.toPx()
        val dots = at.x > right - 30.dp.toPx() && at.y > bottom - 30.dp.toPx() && at.y < bottom
        return if (dots) 2 else if (ribbon) 1 else 0
    }
}

/**
 * A live page thumbnail (item 88): the page, its PDF, its pictures and its ink, drawn small; it
 * follows every change on the page. [ring]: the current page's 3 dp #4700B5 ring. The bookmark
 * ribbon and the 3-dot button sit on it ([buttons]).
 */
@Composable
fun PageThumb(
    session: NoteSession,
    page: NoteSession.PageInfo,
    ring: Boolean,
    buttons: Boolean = true,
    selecting: Boolean = false,
    picked: Boolean = false,
) {
    val look = page.look
    val (wDp, hDp) = thumbSize(look.width, look.height)
    val density = LocalDensity.current
    val px = with(density) { wDp.dp.roundToPx() }.coerceAtLeast(1)
    // One small finished picture of the page, kept by [PageThumbs]; drawn again a moment after
    // the page changes (a stroke, a picture moved), the old one showing meanwhile.
    val inkVersion = InkPages.version(session.inkKey, page.id)
    var picture by remember(session.inkKey, page.id, px) { mutableStateOf(PageThumbs.cached(session, page.id, px)) }
    LaunchedEffect(session.inkKey, page.id, px, inkVersion) {
        val have = picture
        if (have != null && PageThumbs.upToDate(session, page.id, px, inkVersion)) return@LaunchedEffect
        if (have != null) kotlinx.coroutines.delay(300)
        PageThumbs.render(session, page, px, fresh = have != null, version = inkVersion)?.let { picture = it }
    }
    Box(
        modifier = Modifier
            .width(wDp.dp)
            .height(hDp.dp)
            .drawBehind {
                if (ring || picked) {
                    val r = 3.dp.toPx()
                    drawRoundRect(
                        // A picked page: the 3 dp bright violet ring (88.2).
                        if (picked) PickViolet else PanelAccent,
                        topLeft = Offset(-r / 2f, -r / 2f),
                        size = androidx.compose.ui.geometry.Size(size.width + r, size.height + r),
                        cornerRadius = CornerRadius(4.dp.toPx() + r / 2f),
                        style = Stroke(r),
                    )
                }
            }
            .clip(RoundedCornerShape(4.dp)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawIntoCanvas {
                val c = it.nativeCanvas
                val b = picture
                if (b != null && !b.isRecycled) {
                    c.drawBitmap(b, null, android.graphics.RectF(0f, 0f, size.width, size.height), ThumbPaint)
                } else {
                    // Until its picture is ready: the bare page.
                    PagePainter.draw(c, look, size.width / look.width)
                    PagePainter.tint(c, look, size.width / look.width)
                }
            }
        }
        if (buttons) {
            // The bookmark ribbon at the top right (88.5): filled mint #30FFC4 when the page is bookmarked,
            // so it shows on dark pages and photos (item 520).
            Icon(
                if (page.bookmarked) SliverIcons.Bookmark else SliverIcons.BookmarkOutline,
                contentDescription = null,
                tint = if (page.bookmarked) BookmarkMint else PanelDim,
                modifier = Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 2.dp, end = 2.dp).size(18.dp),
            )
            if (selecting) {
                PickCircle(picked, onThumb = true, modifier = Modifier.align(sided(Alignment.TopStart)).sidedPadding(start = 4.dp, top = 4.dp))
            } else {
                // The small round 3-dot button at the bottom right (88.5), hidden in select mode.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 4.dp, bottom = 4.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(DotsFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.MoreVertical, contentDescription = null, tint = PanelWords, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

private val ThumbPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

/**
 * The held page's dark see-through copy (item 88.4; prototype .pgghost): about 70% opaque,
 * darkened, slightly enlarged, with a soft shadow, following the pen or finger over everything.
 * Placed in root pixels less [origin], the note screen's own top left.
 */
@Composable
fun PageGhost(drag: PageDrag, session: NoteSession, origin: Offset) {
    val id = drag.heldId ?: return
    val page = session.pages.firstOrNull { it.id == id } ?: return
    Box(
        modifier = Modifier
            .offset { IntOffset((drag.ghostX - origin.x).roundToInt(), (drag.ghostY - origin.y).roundToInt()) }
            .graphicsLayer {
                scaleX = 1.06f
                scaleY = 1.06f
                alpha = 0.72f
            }
            .shadow(8.dp, RoundedCornerShape(4.dp)),
    ) {
        PageThumb(session, page, ring = false, buttons = true)
        // Darkened (prototype: brightness .55).
        Box(modifier = Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(4.dp)))
    }
}

/**
 * The page selection bar (88.3; prototype .pgbar): at the bottom left over the page panel, wider
 * than the panel, shown while at least one page is picked. Copy, Cut, Share, Save as, Bake
 * (the designer), Delete: icons with the word under each, 64 dp tall, radius
 * 16, buttons 56 dp wide.
 */
@Composable
fun PageSelectionBar(
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onShare: () -> Unit,
    onSaveAs: () -> Unit,
    onBake: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = modifier
            .height(64.dp)
            .shadow(4.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(PanelFill)
            .drawBehind {
                drawRoundRect(Color(0xFF3A3B43), cornerRadius = CornerRadius(16.dp.toPx()), style = Stroke(1.dp.toPx()))
            }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((icon, label, action) in listOf(
            Triple(SliverIcons.Copy, "Copy", onCopy),
            Triple(SliverIcons.Cut, "Cut", onCut),
            Triple(SliverIcons.Share, "Share", onShare),
            Triple(SliverIcons.SaveAs, "Save as", onSaveAs),
            Triple(SliverIcons.Bake, "Bake", onBake),
            Triple(SliverIcons.Trash, "Delete", onDelete),
        )) {
            Column(
                modifier = Modifier
                    .width(56.dp)
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                        onClick = action,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, contentDescription = null, tint = PanelWords, modifier = Modifier.size(24.dp))
                Text(label, color = PanelWords, fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/**
 * The page panel's Bake question (the designer): a small box in the toolbar's
 * dark gray, just above the page selection bar, never a big box in the middle of the screen.
 * [words] is the question, with Yes on the left and No on the right (C.7); while pages are being
 * baked [working] is shown in its place with no buttons.
 */
@Composable
fun PageBakeAsk(modifier: Modifier = Modifier, words: String, working: String?, onYes: () -> Unit, onNo: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = working == null) { onNo() }
    Column(
        modifier = modifier
            .width(280.dp)
            .shadow(4.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(PanelFill)
            .drawBehind {
                drawRoundRect(Color(0xFF3A3B43), cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(1.dp.toPx()))
            }
            .padding(14.dp),
    ) {
        Text(working ?: words, color = PanelWords, fontSize = 14.sp)
        if (working == null) {
            Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, action) in listOf("Yes" to onYes, "No" to onNo)) {
                    Box(
                        modifier = Modifier
                            .size(72.dp, 36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF43444F))
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = action,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = PanelWords, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
