package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkErase
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.note.StrokeOps
import com.atlvscw.slivernotes.note.WidthColor
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.ColorStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val PanelFill = Color(0xFF2C2D36)
private val PanelWords = Color(0xFFEDEDF3)

/**
 * How near the pen's tip must come to a stroke's edge to change it, in dp on the screen
 * (the designer: touching the stroke itself, nothing shown while swiping).
 */
private const val REACH_DP = 1.5f

/** Kept for the note screen's plumbing; the swipe draws nothing (the designer). */
class WidthColorEdit

/**
 * One touch with Width and color picked (the designer): the pen, or a finger with Finger
 * drawing on, swipes over the page it starts on. Each Fountain, Ballpoint and Calligraphy stroke
 * takes the panel's width and color the moment the tip touches it (the designer); nothing is
 * drawn for the swipe itself. The whole swipe is one Undo step, saved at the lift.
 */
internal suspend fun AwaitPointerEventScope.widthColorTouch(
    down: PointerInputChange,
    session: NoteSession,
    listState: LazyListState,
    edit: WidthColorEdit,
    settings: AppSettings,
    scope: CoroutineScope,
    ptPerDp: Float,
) {
    // Either scroll direction (item 93, [PageAxis]).
    val info = listState.pageUnder(down.position)
    val page = info?.let { session.pages.getOrNull(it.index) }
    if (info == null || page == null || InkPages.page(session.inkKey, page.id) == null) {
        if (page != null) scope.launch { InkPages.load(session, page.id) }
        down.consume()
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            e.changes.forEach { it.consume() }
            if (e.changes.none { it.pressed }) break
        }
        return
    }
    down.consume()
    val widthPx = listState.pageWidthPx(page.look)
    val scale = widthPx.toFloat() / page.look.width
    val origin = pageOrigin(info, page.look, widthPx)
    val left = origin.x
    val top = origin.y
    val reach = REACH_DP.dp.toPx() / scale
    val items = InkPages.page(session.inkKey, page.id)?.itemsList ?: return
    val candidates = items.filter(WidthColor::changes)
    val boxes = candidates.map { InkErase.box(it) }
    val hit = HashSet<Long>()
    val removed = ArrayList<Placed>()
    val added = ArrayList<Placed>()
    val level = settings.widthColorLevel
    val color = settings.widthColorColor
    fun touch(p: Offset) {
        val x = (p.x - left) / scale
        val y = (p.y - top) / scale
        // Each new point checks only the strokes whose box it comes near.
        val touched = HashSet<Long>()
        for ((i, item) in candidates.withIndex()) {
            if (item.id in hit) continue
            val b = boxes[i] ?: continue
            if (x < b[0] - reach || x > b[2] + reach || y < b[1] - reach || y > b[3] + reach) continue
            if (StrokeOps.distance(item, x, y) <= reach) {
                hit += item.id
                touched += item.id
            }
        }
        if (touched.isNotEmpty()) restyle(session, page.id, touched, level, color, ptPerDp, removed, added)
    }
    var last: Offset? = null
    fun add(p: Offset) {
        // A fast swipe's points can be far apart: the gap is filled in small steps, so a thin
        // stroke between two of them is still touched.
        val from = last
        last = p
        if (from != null) {
            val step = reach.coerceAtLeast(0.5f) * scale
            val n = ((p - from).getDistance() / step).toInt().coerceAtMost(400)
            for (k in 1 until n) touch(from + (p - from) * (k.toFloat() / n))
        }
        touch(p)
    }
    add(down.position)
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val c = event.changes.firstOrNull { it.id == down.id }
        event.changes.forEach { it.consume() }
        if (c == null) break
        for (h in c.historical) add(h.position)
        add(c.position)
        if (!c.pressed) break
    }
    if (added.isEmpty()) return
    InkPages.save(session, page.id)
    InkHistory.of(session).record(
        listOf(PageDelta(page.id, removed.sortedBy { it.index }, added.sortedBy { it.index })),
    )
}

/**
 * The strokes [ids] on [pageId] take [level]'s width and [color] now, each in its own place.
 * What came off and went on is added to [removed] and [added], for the swipe's one Undo step.
 */
private fun restyle(
    session: NoteSession,
    pageId: String,
    ids: Set<Long>,
    level: Int,
    color: Int,
    ptPerDp: Float,
    removed: MutableList<Placed>,
    added: MutableList<Placed>,
) {
    val list = InkPages.page(session.inkKey, pageId)?.itemsList ?: return
    val look = session.pages.firstOrNull { it.id == pageId }?.look ?: return
    val out = ArrayList<Item>(list.size)
    val off = ArrayList<Item>()
    val on = ArrayList<Item>()
    for ((i, item) in list.withIndex()) {
        val changed = if (item.id in ids) WidthColor.restyled(item, level, color, ptPerDp, StrokeOps.newId()) else null
        if (changed != null) {
            removed += Placed(i, item)
            added += Placed(i, changed)
            off += item
            on += changed
            out += changed
        } else {
            out += item
        }
    }
    if (on.isEmpty()) return
    val box = StrokeOps.box(off + on) ?: return
    InkPages.erased(
        session, pageId, look, null,
        items = out,
        removed = LongArray(off.size) { off[it].id },
        added = on,
        order = InkErase.order(out),
        dirty = floatArrayOf(box[0] - 1f, box[1] - 1f, box[2] + 1f, box[3] + 1f),
    )
}

/**
 * The Width and color panel (the designer, mocked): "Width and color", the Width slider (1 to
 * 100, each pen's own range), a line showing the width and color, then the quick color bar with
 * the eyedropper and the color wheel. Under the button like the Eraser panel; closes with its X,
 * the button again, Back, or a touch on the page. Saved as it changes, for every note.
 */
@Composable
fun WidthColorPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    onEyedropper: () -> Unit,
    onWheel: () -> Unit,
    onClose: () -> Unit,
) {
    var level by remember { mutableIntStateOf(settings.widthColorLevel) }
    var color by remember { mutableIntStateOf(settings.widthColorColor) }
    val ask = remember { QuickColorAsk() }
    BackHandler { onClose() }
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val gap = 8.dp.roundToPx()
                val wanted = (under.center.x - origin.x).roundToInt() - 96.dp.roundToPx()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - gap).coerceAtLeast(gap)
                val y = (under.bottom - origin.y).roundToInt() + 10.dp.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(344.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(PanelFill)
            .quickColorAskGuard(ask)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Width and color", color = PanelWords, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = PanelWords, modifier = Modifier.size(20.dp))
            }
        }
        Column(modifier = Modifier.padding(end = 8.dp)) {
            PenSliderRow("Width", level, 1, 100, "", { level = it }) { settings.widthColorLevel = level }
            // The width and color as a Ballpoint line, at the screen's size.
            Canvas(modifier = Modifier.fillMaxWidth().height(24.dp).padding(top = 6.dp)) {
                val w = Pens.widthDp(Pens.BALLPOINT, level).dp.toPx()
                drawLine(Color(color), Offset(w, size.height / 2f), Offset(size.width - w, size.height / 2f), w, cap = StrokeCap.Round)
            }
            QuickColorBar(
                setName = ColorStore.PEN,
                picked = color,
                ask = ask,
                onPick = { c ->
                    color = c
                    settings.widthColorColor = c
                },
                onEyedropper = onEyedropper,
                onWheel = onWheel,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}
