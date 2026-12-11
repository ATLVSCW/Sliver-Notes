package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.atlvscw.slivernotes.storage.FavoriteHighlighter
import com.atlvscw.slivernotes.storage.FavoriteHighlighters
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.ColorStore
import kotlin.math.roundToInt

private val HlFill = Color(0xFF2C2D36)
private val HlWords = Color(0xFFEDEDF3)
private val HlPicked = Color(0xFF43444F)
private val HlSub = Color(0xFFA9AABB)
private val HlViolet = Color(0xFF7319FF)

/**
 * The Highlighter tool's panel (item 15; sheet 10), opened by tapping the Highlighter again while
 * it is on. Top to bottom: "Highlighter" and the X over a thin line, the two tips (Highlighter,
 * flat ends; Marker, round ends), Size, Opacity (1 to 100%: the Highlighter starts at 45%, the
 * Marker at 100%), the tool's own Straighten lines switch, then the quick color bar with the
 * eyedropper and the color wheel. Each tip keeps its own size, opacity and color. It hangs from
 * the toolbar like the pen panel. The mug and the star (item 9; the designer) work
 * as in the Pen panel, with the Highlighter's own favorites list; "Adjust thickness to text" sits
 * under Straighten lines, for both tips, and "Tint entire page" under that.
 */
@Composable
fun HighlighterPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    onLook: () -> Unit,
    onEyedropper: () -> Unit,
    onWheel: () -> Unit,
    onClose: () -> Unit,
) {
    var tip by remember { mutableStateOf(settings.highlighterTip) }
    var level by remember { mutableIntStateOf(settings.penLevel(tip)) }
    var opacity by remember { mutableIntStateOf(settings.tipOpacity(tip)) }
    var straighten by remember { mutableStateOf(settings.highlighterStraighten) }
    var color by remember { mutableIntStateOf(settings.penColor(tip)) }
    var adjust by remember { mutableStateOf(settings.highlighterAdjust) }
    var tintPage by remember { mutableStateOf(settings.highlighterTint) }
    val ask = remember { QuickColorAsk() }
    val context = LocalContext.current
    remember { FavoriteHighlighters.load(context) }
    // The favorites view takes the place of the rows under the top row, at their height, so the
    // panel never changes size (as in the Pen panel).
    var favoritesView by remember { mutableStateOf(false) }
    var rowsHeight by remember { mutableIntStateOf(0) }
    BackHandler { onClose() }

    fun now() = FavoriteHighlighter(
        id = "", tip = tip, color = color, level = level, opacity = opacity, straighten = straighten, adjust = adjust,
    )

    fun reload() {
        tip = settings.highlighterTip
        level = settings.penLevel(tip)
        opacity = settings.tipOpacity(tip)
        straighten = settings.highlighterStraighten
        adjust = settings.highlighterAdjust
        color = settings.penColor(tip)
    }
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val edge = 8.dp.roundToPx()
                val y = (under.bottom - origin.y).roundToInt() + 4.dp.roundToPx()
                val room = (constraints.maxHeight - y - edge).coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = room))
                val wanted = (under.center.x - origin.x).roundToInt() - 116.dp.roundToPx()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(344.dp)
            .clip(RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(HlFill)
            .quickColorAskGuard(ask)
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        // The mug and the star (item 9), then the panel's name and the X, as in the Pen panel.
        val match = FavoriteHighlighters.list.firstOrNull { it.sameAs(now()) }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (favoritesView) HlPicked else Color.Transparent)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        favoritesView = !favoritesView
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawHlMug() }
            }
            Box(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(32.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        // The star only saves; a favorite is removed with a long-press in the
                        // favorites view or in Customize toolbar.
                        if (match == null) FavoriteHighlighters.add(context, now())
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawHlStar(filled = match != null) }
            }
            Text("Highlighter", color = HlWords, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(22.dp)) {
                    val a = size.width * 0.23f
                    val b = size.width * 0.77f
                    drawLine(HlWords, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(HlWords, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        Box(modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(HlPicked))

        if (favoritesView) {
            val height = with(LocalDensity.current) { rowsHeight.toDp() }
            HlFavoritesView(
                saved = FavoriteHighlighters.list,
                current = now(),
                modifier = Modifier.fillMaxWidth().height(height),
                onRemove = { f -> FavoriteHighlighters.remove(context, f.id) },
                onPick = { f ->
                    FavoriteHighlighters.use(settings, f)
                    reload()
                    onLook()
                    favoritesView = false
                },
            )
        } else Column(modifier = Modifier.fillMaxWidth().onSizeChanged { rowsHeight = it.height }) {
        // The two tips; the picked one sits in a gray box, and each shows its own color.
        Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((id, name) in listOf(Pens.HIGHLIGHTER to "Highlighter", Pens.MARKER to "Marker")) {
                val picked = id == tip
                Column(
                    modifier = Modifier
                        .width(80.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (picked) HlPicked else Color.Transparent)
                        .clickable {
                            tip = id
                            settings.highlighterTip = id
                            level = settings.penLevel(id)
                            opacity = settings.tipOpacity(id)
                            color = settings.penColor(id)
                            onLook()
                        }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val tint = Color(if (picked) color else settings.penColor(id))
                    Icon(
                        if (id == Pens.HIGHLIGHTER) NoteIcons.Highlighter else NoteIcons.Pen,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(26.dp),
                    )
                    Text(name, color = HlWords, fontSize = 10.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }

        PenSliderRow("Size", level, 1, 100, "", { level = it }) { settings.setPenLevel(tip, level) }
        PenSliderRow("Opacity", opacity, 1, 100, "%", { opacity = it }) { settings.setTipOpacity(tip, opacity) }
        // The Highlighter tool's own switch, separate from the toolbar's (sheet 10).
        PenToggleRow("Straighten lines", straighten) {
            straighten = it
            settings.highlighterStraighten = it
        }
        // Both tips: a stroke started on a typed line is as thick as its letters.
        PenToggleRow("Adjust thickness to text", adjust) {
            adjust = it
            settings.highlighterAdjust = it
        }
        // Both tips: while it is on, a touch on a page tints the whole page and draws no stroke.
        PenToggleRow("Tint entire page", tintPage) {
            tintPage = it
            settings.highlighterTint = it
        }
        QuickColorBar(
            setName = ColorStore.PEN,
            picked = color,
            ask = ask,
            onPick = { c ->
                color = c
                settings.setPenColor(tip, c)
                onLook()
            },
            onEyedropper = onEyedropper,
            onWheel = onWheel,
            modifier = Modifier.padding(top = 16.dp),
        )
        }
    }
}

/**
 * The Highlighter's favorites view: its saved tips in rows of five, each the tip's
 * icon in its color with its size under it. The one matching the current settings sits in the
 * gray box. A tap picks it; a long-press asks "Remove from favorites?" (Yes left, No right) under
 * them, and a touch anywhere else in the view cancels the question. A copy of the Pen panel's.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HlFavoritesView(
    saved: List<FavoriteHighlighter>,
    current: FavoriteHighlighter,
    modifier: Modifier,
    onRemove: (FavoriteHighlighter) -> Unit,
    onPick: (FavoriteHighlighter) -> Unit,
) {
    var asking by remember { mutableStateOf<FavoriteHighlighter?>(null) }
    var box by remember { mutableStateOf(Rect.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BackHandler(enabled = asking != null) { asking = null }
    Column(
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (asking == null || box.contains(down.position + origin)) return@awaitEachGesture
                    asking = null
                    down.consume()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
            .padding(top = 12.dp),
    ) {
        if (saved.isEmpty()) {
            Text("No favorite highlighters yet. Tap the star to save one.", color = HlSub, fontSize = 13.sp)
        }
        for (row in saved.chunked(5)) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (f in row) {
                    val picked = f.sameAs(current)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (picked) HlPicked else Color.Transparent)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                hapticFeedbackEnabled = false,
                                onLongClick = { asking = f },
                                onClick = { onPick(f) },
                            )
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            if (f.tip == Pens.HIGHLIGHTER) NoteIcons.Highlighter else NoteIcons.Pen,
                            contentDescription = null,
                            tint = Color(f.color),
                            modifier = Modifier.size(26.dp),
                        )
                        Text("${f.level}", color = HlWords, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                repeat(5 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
        asking?.let { f ->
            Column(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { box = it.boundsInRoot() }
                    .clip(RoundedCornerShape(10.dp))
                    .background(HlPicked)
                    .padding(12.dp),
            ) {
                Text("Remove from favorites?", color = HlWords, fontSize = 14.sp)
                Row(modifier = Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HlAskButton("Yes") {
                        onRemove(f)
                        asking = null
                    }
                    HlAskButton("No") { asking = null }
                }
            }
        }
    }
}

@Composable
private fun HlAskButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(72.dp, 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, HlSub, RoundedCornerShape(18.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = HlWords, fontSize = 14.sp)
    }
}

/** The favorites button, the Pen panel's coffee mug (handle on the left), its own copy. */
private fun DrawScope.drawHlMug() {
    val u = size.width / 24f
    val line = Stroke(1.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val body = Path().apply {
        moveTo(8.5f * u, 11f * u)
        lineTo(19.5f * u, 11f * u)
        lineTo(19.5f * u, 19f * u)
        cubicTo(19.5f * u, 20.1f * u, 18.6f * u, 21f * u, 17.5f * u, 21f * u)
        lineTo(10.5f * u, 21f * u)
        cubicTo(9.4f * u, 21f * u, 8.5f * u, 20.1f * u, 8.5f * u, 19f * u)
        close()
    }
    drawPath(body, HlWords, style = line)
    val handle = Path().apply {
        moveTo(8.5f * u, 13f * u)
        lineTo(7f * u, 13f * u)
        cubicTo(3.67f * u, 13f * u, 3.67f * u, 18f * u, 7f * u, 18f * u)
        lineTo(8.5f * u, 18f * u)
    }
    drawPath(handle, HlWords, style = line)
    drawLine(HlWords, Offset(11.5f * u, 11f * u), Offset(10f * u, 3.5f * u), 1.6f * u, cap = StrokeCap.Round)
    drawLine(HlWords, Offset(14f * u, 11f * u), Offset(14f * u, 2.5f * u), 1.6f * u, cap = StrokeCap.Round)
    drawLine(HlWords, Offset(16.5f * u, 11f * u), Offset(17.5f * u, 3.5f * u), 1.6f * u, cap = StrokeCap.Round)
}

/** The star, its own copy of the Pen panel's: an outline, or filled bright violet when saved. */
private fun DrawScope.drawHlStar(filled: Boolean) {
    val u = size.width / 24f
    val p = floatArrayOf(12f, 3.5f, 14.6f, 8.8f, 20.4f, 9.6f, 16.2f, 13.7f, 17.2f, 19.5f, 12f, 16.8f, 6.8f, 19.5f, 7.8f, 13.7f, 3.6f, 9.6f, 9.4f, 8.8f)
    val star = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        var i = 2
        while (i < p.size) {
            lineTo(p[i] * u, p[i + 1] * u)
            i += 2
        }
        close()
    }
    val line = Stroke(1.6f * u, join = StrokeJoin.Round)
    if (filled) {
        drawPath(star, HlViolet)
        drawPath(star, HlViolet, style = line)
    } else {
        drawPath(star, HlWords, style = line)
    }
}
