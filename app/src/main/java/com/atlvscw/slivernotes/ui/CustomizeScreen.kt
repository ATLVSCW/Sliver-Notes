package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.storage.FavoritePen
import com.atlvscw.slivernotes.storage.FavoritePens
import com.atlvscw.slivernotes.storage.FavoriteHighlighter
import com.atlvscw.slivernotes.storage.FavoriteHighlighters

/**
 * Customize toolbar (item 82; sheet 31; the prototype is the reference), a full screen opened by
 * the toolbar's last button. Back and the Back arrow return to the note.
 *
 * At the top, a live preview of the toolbar that cannot be tapped. Then "Buttons (drag to
 * reorder, switch to hide)" and the 12 buttons, one outlined row each: its icon and name, then a
 * switch ("always shown" for Pen, Eraser and Undo, which cannot be hidden) and a drag handle.
 * Customize has no row and stays last. Then the favorite pens (item 9), each with an X to remove it.
 *
 * Every change is passed on at once ([onOrder], [onHidden]) and saved by the caller.
 */
@Composable
fun CustomizeToolbarScreen(
    dark: Boolean,
    order: List<String>,
    hidden: Set<String>,
    penColor: Color,
    onOrder: (List<String>) -> Unit,
    onHidden: (Set<String>) -> Unit,
    onBack: () -> Unit,
) {
    val c = HomeColors(dark)
    val context = LocalContext.current
    remember { FavoritePens.load(context) }
    remember { FavoriteHighlighters.load(context) }
    val words = c.menuWords
    val section = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    BackHandler { onBack() }

    // The row being dragged, and where each row is on screen, to find the row under the finger.
    var dragging by remember { mutableStateOf<String?>(null) }
    val rows = remember { mutableStateMapOf<String, Rect>() }
    val handles = remember { mutableStateMapOf<String, Rect>() }
    val current by rememberUpdatedState(order)

    Box(
        modifier = Modifier
            .fillMaxSize()
            // Nothing under this screen (the note) gets its touches.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                    } while (event.changes.any { it.pressed })
                }
            }
            .background(c.screen)
            .safeDrawingPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // The Right layout (item 58): the title, then Back with its arrow turned, at the right end.
            val leftSide = LayoutSide.left
            Row(
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (leftSide) Arrangement.Start else Arrangement.End,
            ) {
                if (leftSide) IconButton48(SliverIcons.Back, "Back", c.ink, iconSize = 36.dp, onClick = onBack)
                Text("Customize toolbar", color = c.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (!leftSide) BackTurned48(c.ink, onClick = onBack)
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState(), enabled = dragging == null)
                    .padding(start = 24.dp, end = 24.dp, bottom = 40.dp),
            ) {
                // The live preview: the real toolbar, as it will look, with every touch stopped.
                Box(modifier = Modifier.padding(bottom = 8.dp)) {
                    NoteToolbar(
                        dark = dark,
                        tool = null,
                        straighten = false,
                        pageLock = false,
                        finger = false,
                        canUndo = true,
                        canRedo = true,
                        fullScreen = false,
                        penColor = penColor,
                        order = order,
                        hidden = hidden,
                        onTool = { _, _ -> },
                        onStraighten = {},
                        onUndo = {},
                        onRedo = {},
                        onPageLock = {},
                        onFinger = {},
                        onCustomize = {},
                        onExitFullScreen = {},
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        event.changes.forEach { it.consume() }
                                    } while (event.changes.any { it.pressed })
                                }
                            },
                    )
                }

                Text(
                    "Buttons (drag to reorder, switch to hide)",
                    color = section,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp),
                )
                for (k in order) {
                    key(k) {
                        val shape = RoundedCornerShape(14.dp)
                        val lifted = dragging == k
                        Row(
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .onGloballyPositioned { rows[k] = it.boundsInRoot() }
                                .clip(shape)
                                .background(c.rowFill)
                                .then(
                                    when {
                                        lifted -> Modifier.border(2.dp, SliverColors.SliverPurple, shape)
                                        c.dark -> Modifier
                                        else -> Modifier.border(1.dp, c.rowLine, shape)
                                    },
                                )
                                .sidedPadding(start = 17.dp, end = 7.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // The Right layout (item 58): the drag handle is first, at the left,
                            // then the switch; the icon and its name are over at the right, the
                            // icon still before the name, the names starting in one line.
                            val picture: @Composable () -> Unit = {
                            Icon(ToolbarButtons.ICONS.getValue(k), contentDescription = null, tint = words, modifier = Modifier.size(24.dp))
                            }
                            val shownPart: @Composable () -> Unit = {
                            if (k in ToolbarButtons.ALWAYS_SHOWN) {
                                Text("always shown", color = words, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            } else {
                                SliverSwitch(k !in hidden) { show -> onHidden(if (show) hidden - k else hidden + k) }
                            }
                            }
                            val handle: @Composable () -> Unit = {
                            // The drag handle: two short lines in a 44 x 40 touch area.
                            Box(
                                modifier = Modifier
                                    .sidedPadding(start = 16.dp)
                                    .size(44.dp, 40.dp)
                                    .onGloballyPositioned { handles[k] = it.boundsInRoot() }
                                    .pointerInput(k) {
                                        detectDragGestures(
                                            onDragStart = { dragging = k },
                                            onDragEnd = { dragging = null },
                                            onDragCancel = { dragging = null },
                                            onDrag = { change, _ ->
                                                change.consume()
                                                val top = handles[k]?.top ?: return@detectDragGestures
                                                val y = top + change.position.y
                                                val hit = rows.entries.firstOrNull { (key, r) -> key != k && y >= r.top && y <= r.bottom }?.key
                                                    ?: return@detectDragGestures
                                                val now = current.toMutableList()
                                                val from = now.indexOf(k)
                                                val to = now.indexOf(hit)
                                                if (from < 0 || to < 0) return@detectDragGestures
                                                now.removeAt(from)
                                                now.add(to, k)
                                                onOrder(now)
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Canvas(modifier = Modifier.size(24.dp)) {
                                    val w = 2.dp.toPx()
                                    val a = size.width * 0.17f
                                    val b = size.width * 0.83f
                                    drawLine(words, Offset(a, size.height * 0.4f), Offset(b, size.height * 0.4f), w, cap = StrokeCap.Round)
                                    drawLine(words, Offset(a, size.height * 0.6f), Offset(b, size.height * 0.6f), w, cap = StrokeCap.Round)
                                }
                            }
                            }
                            if (leftSide) {
                                picture()
                                Text(
                                    ToolbarButtons.LABELS.getValue(k),
                                    color = words,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 14.dp).weight(1f),
                                )
                                shownPart()
                                handle()
                            } else {
                                handle()
                                shownPart()
                                Spacer(Modifier.weight(1f))
                                picture()
                                Text(
                                    ToolbarButtons.LABELS.getValue(k),
                                    color = words,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 14.dp).widthIn(min = 116.dp),
                                )
                            }
                        }
                    }
                }

                // Favorite pens (item 9), each with an X that removes it.
                val favorites = FavoritePens.list
                if (favorites.isNotEmpty()) {
                    Text(
                        "Favorites (tap the X to remove)",
                        color = section,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp),
                    )
                    for (f in favorites.toList()) {
                        key(f.id) {
                            val shape = RoundedCornerShape(14.dp)
                            Row(
                                modifier = Modifier
                                    .padding(bottom = 8.dp)
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clip(shape)
                                    .background(c.rowFill)
                                    .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
                                    .padding(start = 17.dp, end = 7.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(NoteIcons.Pen, contentDescription = null, tint = Color(f.color), modifier = Modifier.size(24.dp))
                                Text(
                                    favoriteName(f),
                                    color = words,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 14.dp).weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(44.dp, 40.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable { FavoritePens.remove(context, f.id) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(modifier = Modifier.size(22.dp)) {
                                        val a = size.width * 0.23f
                                        val b = size.width * 0.77f
                                        drawLine(words, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                                        drawLine(words, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                                    }
                                }
                            }
                        }
                    }
                }

                // The Highlighter's own favorites, each with an X that removes it.
                val hlFavorites = FavoriteHighlighters.list
                if (hlFavorites.isNotEmpty()) {
                    Text(
                        "Favorite highlighters (tap the X to remove)",
                        color = section,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp),
                    )
                    for (f in hlFavorites.toList()) {
                        key(f.id) {
                            val shape = RoundedCornerShape(14.dp)
                            Row(
                                modifier = Modifier
                                    .padding(bottom = 8.dp)
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clip(shape)
                                    .background(c.rowFill)
                                    .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
                                    .padding(start = 17.dp, end = 7.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(if (f.tip == Pens.HIGHLIGHTER) NoteIcons.Highlighter else NoteIcons.Pen, contentDescription = null, tint = Color(f.color), modifier = Modifier.size(24.dp))
                                Text(
                                    highlighterName(f),
                                    color = words,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 14.dp).weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(44.dp, 40.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable { FavoriteHighlighters.remove(context, f.id) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Canvas(modifier = Modifier.size(22.dp)) {
                                        val a = size.width * 0.23f
                                        val b = size.width * 0.77f
                                        drawLine(words, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                                        drawLine(words, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "Ballpoint, black, 30": the pen, its color and its size as its panel shows it (sheet 31). */
private fun favoriteName(f: FavoritePen): String {
    val pen = Pens.panel.firstOrNull { it.first == f.pen }?.second ?: f.pen
    val color = when (f.color and 0xFFFFFF) {
        0x000000 -> "black"
        0xFFFFFF -> "white"
        0x4700B5 -> "Sliver purple"
        0x7319FF -> "bright violet"
        else -> String.format("#%06X", f.color and 0xFFFFFF)
    }
    val size = when (f.pen) {
        Pens.PENCIL -> Pens.pencilSize(f.level)
        Pens.BRUSH -> Pens.brushSize(f.level)
        else -> f.level
    }
    return "$pen, $color, $size"
}

/** "Highlighter, yellow, 30, 45%": the tip, its color, size and opacity. */
private fun highlighterName(f: FavoriteHighlighter): String {
    val tip = if (f.tip == Pens.MARKER) "Marker" else "Highlighter"
    val color = when (f.color and 0xFFFFFF) {
        0x000000 -> "black"
        0xFFFFFF -> "white"
        0xFFFF00 -> "yellow"
        0x4700B5 -> "Sliver purple"
        0x7319FF -> "bright violet"
        else -> String.format("#%06X", f.color and 0xFFFFFF)
    }
    return "$tip, $color, ${f.level}, ${f.opacity}%"
}
