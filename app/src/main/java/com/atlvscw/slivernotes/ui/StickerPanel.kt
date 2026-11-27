package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.StickerStore
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/*
 * The sticker panel (the designer; handoff items 406 and 408). The Stickers button at the end of
 * the toolbar drops it down under itself, like a pen panel.
 *
 * 1. The panel is three squares wide. Top row: a plus and "Add" on the left,
 *    the star right after it, and the 3 dots alone on the right; the 3 dots always show.
 * 2. Under it: the collection as three rows of squares, all the same size, that slide sideways
 *    together, with no pages. Every sticker is fitted inside its square, keeping its shape; the
 *    square is only how it looks here.
 * 3. Sliding the rows never picks or places anything. A tap on a sticker picks it (a bright violet
 *    ring), a tap on more picks more, a tap on a picked one lets it go. A tap never puts a
 *    sticker on the page (the designer: "you're going to be tapping to scroll, so that'll be annoying").
 * 4. Long-press a sticker and keep holding: a see-through copy follows the pen or finger over
 *    everything, like a page held in the page panel, and letting go over the page puts it there.
 *    Let go over the panel and nothing happens.
 * 5. The star, with stickers picked: stars them, or unstars them when all of them already are.
 *    With none picked: it shows only the starred stickers, and again shows all. A starred
 *    sticker shows a small star on its square.
 * 6. The 3 dots: Place on page (the picked stickers, without dragging) and Delete. No Select all
 *    (the designer never asked for it). Delete opens "Delete this sticker?" or "Delete these stickers?" as
 *    a second small pop-up directly under the menu; No closes only that, Yes deletes and closes
 *    both. With stickers picked, the left of the top row says how many and has Cancel.
 * 7. It closes on its button, another toolbar button, Back and a touch on the page.
 *
 * Its own file; nothing here is shared with the other panels.
 */

private val StickerFill = Color(0xFF2C2D36)
private val StickerEdge = Color(0xFF4700B5)
private val StickerWords = Color(0xFFEDEDF3)
private val StickerDim = Color(0xFF8D8E99)
private val StickerSquare = Color(0xFF43444F)
private val StickerViolet = Color(0xFF7F00FF)

/**
 * The keyboard sticker button's icon (the designer, handoff item 420): a clipboard outline with
 * a K on it, K for keyboard. One outline, no button shape (handoff rule 24).
 */
private val KeyboardStickerIcon: ImageVector =
    ImageVector.Builder("keyboard_sticker", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // The board, with the clip at the top.
            moveTo(9f, 4.5f); lineTo(6.5f, 4.5f); lineTo(6.5f, 21f); lineTo(17.5f, 21f); lineTo(17.5f, 4.5f); lineTo(15f, 4.5f)
            moveTo(9f, 3f); lineTo(15f, 3f); lineTo(15f, 6.5f); lineTo(9f, 6.5f); close()
            // The K.
            moveTo(10f, 10f); lineTo(10f, 18f)
            moveTo(14.5f, 10f); lineTo(10f, 14.2f); lineTo(14.5f, 18f)
        }
    }.build()

private val SQUARE = 64.dp
private val GAP = 8.dp
private const val ROWS = 3

/** A sticker held by a long-press in the panel: which one, and where the pen or finger is, in window pixels. */
class StickerDrag {
    var file by mutableStateOf<File?>(null)
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
}

/** The held sticker's see-through copy, over everything. Goes in the note screen's own box; [origin] is that box's place. */
@Composable
fun StickerGhost(drag: StickerDrag, origin: Offset) {
    val file = drag.file ?: return
    val bitmap = StickerStore.cachedThumb(file) ?: return
    val half = with(LocalDensity.current) { (SQUARE * 1.25f).toPx() / 2f }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .offset { IntOffset((drag.x - origin.x - half).roundToInt(), (drag.y - origin.y - half).roundToInt()) }
            .size(SQUARE * 1.25f)
            .alpha(0.75f),
    )
}

@Composable
fun StickerPanel(
    under: Rect,
    origin: Offset,
    drag: StickerDrag,
    /** "Add": the note screen opens the file picker. */
    onAdd: () -> Unit,
    /** Place on page: the note screen puts these in the middle of the screen. */
    onPlace: (List<File>) -> Unit,
    /** A held sticker was let go at this spot (window pixels), off the panel: the note screen puts it there. */
    onDrop: (File, Offset) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version = StickerStore.version.intValue
    var all by remember { mutableStateOf(StickerStore.list(context)) }
    LaunchedEffect(version) { all = StickerStore.list(context) }
    // Matched with the Sliver Stickers folder each time the panel opens (handoff item 407).
    LaunchedEffect(Unit) { StickerStore.sync(context) }
    remember { StickerStore.loadFavorites(context) }
    val starred = StickerStore.favorites.value
    var favoritesOnly by remember { mutableStateOf(false) }
    val files = if (favoritesOnly) all.filter { it.name in starred } else all
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var menu by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var panelBox by remember { mutableStateOf(Rect.Zero) }
    // The keyboard sticker button (handoff items 415.3, 420, 421): the keyboard is up, waiting
    // for one sticker.
    var fromKeyboard by remember { mutableStateOf(false) }
    // The panel going away mid-hold lets the held sticker go.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { drag.file = null } }
    fun closeMenu() {
        menu = false
        askDelete = false
    }
    // Nothing picked: no 3 dots, so their menu closes too.
    LaunchedEffect(picked.isEmpty()) { if (picked.isEmpty()) closeMenu() }
    // Picking a sticker by hand while the keyboard waits cancels the wait.
    LaunchedEffect(picked.isNotEmpty()) { if (picked.isNotEmpty()) fromKeyboard = false }
    BackHandler {
        when {
            fromKeyboard -> fromKeyboard = false
            menu -> closeMenu()
            picked.isNotEmpty() -> picked = emptySet()
            else -> onClose()
        }
    }
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val edge = 8.dp.roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (constraints.maxWidth - edge * 2).coerceAtLeast(0)))
                val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                val wanted = (under.center.x - origin.x).roundToInt() - placeable.width / 2
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            // Half as wide as it was (the designer): three squares across; nothing else is a different size.
            .widthIn(max = SQUARE * 3 + GAP * 2 + 24.dp)
            .onGloballyPositioned { panelBox = it.boundsInWindow() }
            .shadow(6.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(StickerFill)
            .border(1.dp, StickerEdge, RoundedCornerShape(12.dp))
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(12.dp),
    ) {
        // Top row.
        Row(modifier = Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picked.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, StickerViolet, CircleShape)
                        .clickable {
                            picked = emptySet()
                            closeMenu()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Close, contentDescription = "Cancel", tint = StickerViolet, modifier = Modifier.size(16.dp))
                }
                Text(
                    text = "${picked.size} selected",
                    color = StickerWords,
                    fontSize = 14.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 10.dp),
                )
            } else {
                // Plain words, no filled button (handoff rule 24).
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onAdd)
                        .padding(end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(SliverIcons.Plus, contentDescription = null, tint = StickerWords, modifier = Modifier.size(16.dp))
                    Text("Add", color = StickerWords, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
                }
                // The keyboard sticker button, right after Add (the designer): brings up the
                // keyboard for one sticker from its sticker tab. Violet while waiting; a second
                // tap cancels.
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            closeMenu()
                            fromKeyboard = !fromKeyboard
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        KeyboardStickerIcon,
                        contentDescription = "Sticker from keyboard",
                        tint = if (fromKeyboard) StickerViolet else StickerWords,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            // The star, right after it (the designer). Nothing picked: it shows the favorites, and
            // again shows all. Stickers picked: it stars them, or unstars them when every one
            // already is. Drawn solid while the favorites show, or when all the picked are starred.
            val allStarred = picked.isNotEmpty() && picked.all { it in starred }
            val solid = if (picked.isNotEmpty()) allStarred else favoritesOnly
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        closeMenu()
                        if (picked.isNotEmpty()) {
                            val names = picked
                            scope.launch { StickerStore.setFavorite(context, names, !allStarred) }
                        } else {
                            favoritesOnly = !favoritesOnly
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (solid) SliverIcons.Star else SliverIcons.StarOutline,
                    contentDescription = when {
                        picked.isEmpty() -> if (favoritesOnly) "Show all stickers" else "Show favorites"
                        allStarred -> "Remove from favorites"
                        else -> "Add to favorites"
                    },
                    tint = StickerWords,
                    modifier = Modifier.size(22.dp),
                )
            }
            // The 3 dots sit alone on the right, away from the other two (the designer).
            Spacer(modifier = Modifier.weight(1f))
            // Only while a sticker is picked, in violet like the X and the picked ring, no circle
            // behind them (the designer).
            if (picked.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            menu = !menu
                            askDelete = false
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.MoreVertical, contentDescription = "More", tint = StickerViolet, modifier = Modifier.size(20.dp))
                }
            }
        }
        Box(modifier = Modifier.padding(top = 8.dp).fillMaxWidth().height(SQUARE * ROWS + GAP * (ROWS - 1))) {
            if (files.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (favoritesOnly) "No favorite stickers yet. Tap a sticker, then tap the star."
                        else "No stickers yet. Tap Add to bring in pictures. See-through PNGs work best.",
                        color = StickerDim,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
            } else {
                LazyHorizontalGrid(
                    rows = GridCells.Fixed(ROWS),
                    horizontalArrangement = Arrangement.spacedBy(GAP),
                    verticalArrangement = Arrangement.spacedBy(GAP),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(files, key = { it.name }) { file ->
                        StickerSquareView(
                            file = file,
                            picked = file.name in picked,
                            starred = file.name in starred,
                            held = drag.file?.name == file.name,
                            onTap = {
                                // With the 3-dot menu open, a tap on a sticker only closes the menu;
                                // the next tap picks (the designer).
                                if (menu) {
                                    closeMenu()
                                } else {
                                    picked = if (file.name in picked) picked - file.name else picked + file.name
                                }
                            },
                            onHold = { at ->
                                closeMenu()
                                drag.x = at.x
                                drag.y = at.y
                                drag.file = file
                            },
                            onMove = { by ->
                                drag.x += by.x
                                drag.y += by.y
                            },
                            onLetGo = { dropped ->
                                val at = Offset(drag.x, drag.y)
                                drag.file = null
                                if (dropped && !panelBox.contains(at)) onDrop(file, at)
                            },
                        )
                    }
                }
            }
            // The 3-dot menu, at the top right over the squares: Place on page and Delete. Delete
            // opens the question as a second small pop-up directly under the menu, and nothing
            // else goes away (the designer). No closes only the question: the menu is still open
            // and the stickers still picked, so Place on page can be pressed. Yes deletes them
            // and closes both.
            if (menu) {
                Column(modifier = Modifier.align(Alignment.TopEnd), horizontalAlignment = Alignment.End) {
                    Column(
                        modifier = Modifier
                            .width(170.dp)
                            .shadow(4.dp, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E1F24))
                            .pointerInput(Unit) { detectTapGestures { } },
                    ) {
                        StickerMenuWord("Place on page", dim = picked.isEmpty()) {
                            val chosen = files.filter { it.name in picked }
                            picked = emptySet()
                            closeMenu()
                            if (chosen.isNotEmpty()) onPlace(chosen)
                        }
                        StickerMenuWord("Delete", dim = picked.isEmpty()) { askDelete = true }
                    }
                    if (askDelete && picked.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .width(190.dp)
                                .shadow(4.dp, RoundedCornerShape(10.dp))
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF1E1F24))
                                .pointerInput(Unit) { detectTapGestures { } },
                        ) {
                            StickerMenuWord(if (picked.size == 1) "Delete this sticker?" else "Delete these stickers?", bold = true) {}
                            // Plain words, Yes on the left and No on the right (handoff rule 24).
                            Row {
                                StickerMenuWord("Yes") {
                                    val gone = all.filter { it.name in picked }
                                    picked = emptySet()
                                    closeMenu()
                                    scope.launch { StickerStore.delete(context, gone) }
                                }
                                StickerMenuWord("No") { askDelete = false }
                            }
                        }
                    }
                }
            }
        }
    }
    if (fromKeyboard && picked.isEmpty()) {
        KeyboardStickerAsk(
            below = panelBox,
            origin = origin,
            onSticker = { uri ->
                scope.launch {
                    val name = StickerStore.addFromKeyboard(context, uri)
                    if (name != null) {
                        // First in the drawer, already picked, so one hold and drag or Place on
                        // page uses it (the designer).
                        favoritesOnly = false
                        picked = setOf(name)
                    }
                    fromKeyboard = false
                }
            },
            onCancel = { fromKeyboard = false },
        )
    }
}

/**
 * The keyboard sticker button's pop-up (handoff items 415.3, 420, 421). A small box right under
 * the panel says "Pick a sticker from your keyboard", and a hidden text box that takes only
 * pictures brings up the keyboard. Any keyboard that sends stickers to apps works (the tablet's own,
 * Gboard, EweSticker); typed letters do nothing. The first picture sent comes to [onSticker];
 * an animated one comes in as a still picture. The keyboard going down (Back) cancels.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardStickerAsk(below: Rect, origin: Offset, onSticker: (android.net.Uri) -> Unit, onCancel: () -> Unit) {
    var taken by remember { mutableStateOf(false) }
    // The keyboard closed by Back (or anything else) after it came up: cancel.
    val imeUp = WindowInsets.isImeVisible
    var wasUp by remember { mutableStateOf(false) }
    LaunchedEffect(imeUp) {
        if (imeUp) wasUp = true else if (wasUp && !taken) onCancel()
    }
    Box(
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val edge = 8.dp.roundToPx()
                val x = (below.left - origin.x).roundToInt().coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                val y = (below.bottom - origin.y).roundToInt() + 6.dp.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .shadow(4.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E1F24))
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text("Pick a sticker from your keyboard", color = StickerWords, fontSize = 14.sp, maxLines = 1)
        // The hidden box the keyboard types into: 1 dp, see-through, takes pictures only.
        AndroidView(
            modifier = Modifier.size(1.dp).alpha(0f),
            factory = { ctx ->
                android.widget.EditText(ctx).apply {
                    filters = arrayOf(android.text.InputFilter { _, _, _, _, _, _ -> "" })
                    isSingleLine = true
                    isSoundEffectsEnabled = false
                    isHapticFeedbackEnabled = false
                    background = null
                    setOnReceiveContentListener(arrayOf("image/*")) { _, payload ->
                        val clip = payload.clip
                        var uri: android.net.Uri? = null
                        for (i in 0 until clip.itemCount) {
                            uri = clip.getItemAt(i).uri
                            if (uri != null) break
                        }
                        if (uri != null && !taken) {
                            taken = true
                            onSticker(uri)
                        }
                        null
                    }
                    post {
                        requestFocus()
                        val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        imm?.showSoftInput(this, 0)
                    }
                }
            },
            onRelease = { view ->
                val imm = view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(view.windowToken, 0)
                view.clearFocus()
            },
        )
    }
}

/**
 * One sticker in its square: fitted inside, keeping its shape; a bright violet ring when picked,
 * a small star when starred, faded while its copy is being carried. A tap picks it; a
 * long-press and hold carries it ([onHold] with the touch's place in window pixels, [onMove],
 * then [onLetGo], true when it was let go and false when the hold was broken off).
 */
@Composable
private fun StickerSquareView(
    file: File,
    picked: Boolean,
    starred: Boolean,
    held: Boolean,
    onTap: () -> Unit,
    onHold: (Offset) -> Unit,
    onMove: (Offset) -> Unit,
    onLetGo: (Boolean) -> Unit,
) {
    val sizePx = with(LocalDensity.current) { SQUARE.roundToPx() }
    var bitmap by remember(file.name) { mutableStateOf(StickerStore.cachedThumb(file)) }
    LaunchedEffect(file.name) { if (bitmap == null) bitmap = StickerStore.thumb(file, sizePx) }
    var place by remember { mutableStateOf(Offset.Zero) }
    val tap by androidx.compose.runtime.rememberUpdatedState(onTap)
    val hold by androidx.compose.runtime.rememberUpdatedState(onHold)
    val move by androidx.compose.runtime.rememberUpdatedState(onMove)
    val letGo by androidx.compose.runtime.rememberUpdatedState(onLetGo)
    Box(
        modifier = Modifier
            .size(SQUARE)
            .onGloballyPositioned { place = it.positionInWindow() }
            .clip(RoundedCornerShape(8.dp))
            .background(StickerSquare)
            .then(if (picked) Modifier.border(2.dp, StickerViolet, RoundedCornerShape(8.dp)) else Modifier)
            .pointerInput(file.name) {
                // A long-press that was let go without moving is not a tap.
                var carried = false
                kotlinx.coroutines.coroutineScope {
                    launch {
                        detectTapGestures(
                            onPress = { carried = false },
                            onTap = { if (!carried) tap() },
                        )
                    }
                    launch {
                        // No vibration, ever (the designer): this long-press gives none.
                        detectDragGesturesAfterLongPress(
                            onDragStart = { at ->
                                carried = true
                                hold(place + at)
                            },
                            onDrag = { change, by ->
                                change.consume()
                                move(by)
                            },
                            onDragEnd = { letGo(true) },
                            onDragCancel = { letGo(false) },
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "Sticker",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(6.dp).alpha(if (held) 0.3f else 1f),
            )
        }
        // A plain small star, no badge behind it (handoff rule 24). A picked sticker has its ring only.
        if (starred) {
            Icon(SliverIcons.Star, contentDescription = "Favorite", tint = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(4.dp).size(14.dp))
        }
    }
}

@Composable
private fun StickerMenuWord(label: String, dim: Boolean = false, bold: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(40.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !dim, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            label,
            color = if (dim) StickerDim else StickerWords,
            fontSize = 14.sp,
            fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null,
            maxLines = 1,
            softWrap = false,
        )
    }
}
