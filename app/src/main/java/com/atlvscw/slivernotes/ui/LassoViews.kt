package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.max
import kotlin.math.roundToInt

private val LassoPurple = Color(0xFF4700B5)
private val LassoViolet = Color(0xFF7319FF)
private val LassoEmerald = Color(0xFF00A86B)
private val MenuFill = Color(0xFF2C2D36)
private val MenuWords = Color(0xFFEDEDF3)
private val MenuDim = Color(0xFF8D8E99)
private val PanelPicked = Color(0xFF43444F)

/** The lasso's own paints, used only while drawing, on the main thread. */
private val SelFill = InkShapes.fillPaint()

/** Lays a layer down as a hole: where the strokes are, the glow under them is taken out. */
private val CutOut = android.graphics.Paint().apply {
    xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
}
private val GlowLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    strokeCap = android.graphics.Paint.Cap.ROUND
    strokeJoin = android.graphics.Paint.Join.ROUND
    color = android.graphics.Color.argb(217, 0x00, 0xA8, 0x6B)
}

/**
 * The lasso on one page (items 29, 33, 36): the loop or rectangle as it is drawn (a dashed Sliver
 * purple line), the selected strokes' emerald glow and the thin bright violet box around them,
 * and while a drag carries them, their old place as a 20% ghost. The menu sits above the box.
 * Drawing only: the lasso's touches are handled with the pen's (ui/LassoInput.kt).
 */
@Composable
fun BoxScope.LassoOnPage(edit: LassoEdit, page: NoteSession.PageInfo, widthPx: Int) {
    val scale = widthPx / page.look.width
    val sel = edit.selected?.takeIf { it.pageId == page.id }
    val loop = edit.loop?.takeIf { it.pageId == page.id }
    if (sel == null && loop == null) return
    edit.version
    Canvas(modifier = Modifier.fillMaxSize()) {
        if (loop != null && loop.pts.size >= 4) {
            val p = loop.pts
            val path = Path()
            if (loop.rect) {
                val l = minOf(p[0], p[p.size - 2]) * scale
                val t = minOf(p[1], p[p.size - 1]) * scale
                val r = maxOf(p[0], p[p.size - 2]) * scale
                val b = maxOf(p[1], p[p.size - 1]) * scale
                path.addRect(Rect(l, t, r, b))
            } else {
                path.moveTo(p[0] * scale, p[1] * scale)
                var k = 2
                while (k + 1 < p.size) {
                    path.lineTo(p[k] * scale, p[k + 1] * scale)
                    k += 2
                }
            }
            drawPath(
                path, LassoPurple,
                style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
            )
        }
        if (sel == null) return@Canvas
        if (edit.moving) {
            // The strokes' old place, at 20% while they are carried (item 36).
            drawIntoCanvas { cv ->
                // Every kind of stroke (the Pencil's texture too) is drawn whole, then laid down at 20%.
                val c = cv.nativeCanvas
                val layer = c.saveLayerAlpha(null, (0.2f * 255).roundToInt())
                InkShapes.drawWhole(c, edit.ghost, scale, SelFill)
                c.restoreToCount(layer)
            }
            return@Canvas
        }
        // The emerald glow: a ring just outside each selected stroke, so the stroke itself shows
        // as it is (item 33; the lasso test page draws it 5 px wider at 85%).
        drawIntoCanvas { cv ->
            val c = cv.nativeCanvas
            val layer = c.saveLayer(null, null)
            GlowLine.color = android.graphics.Color.argb(217, 0x00, 0xA8, 0x6B)
            for ((pts, w) in edit.glowLines) {
                if (pts.isEmpty()) continue
                GlowLine.strokeWidth = w * scale + 5.dp.toPx()
                if (pts.size == 2) {
                    c.drawPoint(pts[0] * scale, pts[1] * scale, GlowLine)
                    continue
                }
                val path = android.graphics.Path()
                path.moveTo(pts[0] * scale, pts[1] * scale)
                var k = 2
                while (k + 1 < pts.size) {
                    path.lineTo(pts[k] * scale, pts[k + 1] * scale)
                    k += 2
                }
                c.drawPath(path, GlowLine)
            }
            // The strokes themselves, drawn whole in their own layer, are cut out of the glow.
            val hole = c.saveLayer(null, CutOut)
            InkShapes.drawWhole(c, edit.shapes, scale, SelFill)
            c.restoreToCount(hole)
            c.restoreToCount(layer)
        }
        val b = sel.box
        drawRect(
            LassoViolet,
            Offset(b[0] * scale, b[1] * scale),
            Size((b[2] - b[0]) * scale, (b[3] - b[1]) * scale),
            style = Stroke(1.2.dp.toPx()),
        )
        if (!edit.pressing) drawLassoHandles(b, scale)
    }
    if (sel != null && !edit.moving && !edit.pressing && !edit.styling) LassoMenu(edit, sel, scale)
}

/**
 * The carried selection (items 36 to 38), above all the pages, with its box: moved, resized about
 * the corner across from the one held, or turned about its middle with the angle pill above it.
 * Goes over the pages list.
 */
@Composable
fun CarriedStrokesLayer(edit: LassoEdit) {
    val c = edit.carried ?: return
    val density = LocalDensity.current
    Canvas(modifier = Modifier.fillMaxSize()) {
        val s = c.scale
        drawIntoCanvas { cv ->
            val n = cv.nativeCanvas
            val save = n.save()
            n.translate(c.x, c.y)
            n.rotate(c.turn)
            n.scale(c.size, c.size)
            n.translate(-c.pivotX * s, -c.pivotY * s)
            InkShapes.drawWhole(n, c.shapes, s, SelFill)
            val k = kotlin.math.abs(c.size).coerceAtLeast(0.0001f)
            BoxLine.strokeWidth = 1.2.dp.toPx() / k
            n.drawRect(c.box[0] * s, c.box[1] * s, c.box[2] * s, c.box[3] * s, BoxLine)
            n.restoreToCount(save)
        }
    }
    val pill = c.pill ?: return
    // The angle pill (item 38): level, just above the turned selection's highest point.
    val s = c.scale
    val hw = (c.box[2] - c.box[0]) / 2f * s
    val hh = (c.box[3] - c.box[1]) / 2f * s
    val r = Math.toRadians(c.turn.toDouble())
    val reach = (kotlin.math.abs(hw * kotlin.math.sin(r)) + kotlin.math.abs(hh * kotlin.math.cos(r))).toFloat()
    val gap = with(density) { 44.dp.toPx() }
    Text(
        text = pill,
        color = MenuWords,
        fontSize = 13.sp,
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val x = (c.x - placeable.width / 2f).roundToInt().coerceIn(0, max(0, constraints.maxWidth - placeable.width))
                val y = (c.y - reach - gap - placeable.height).roundToInt().coerceAtLeast(4.dp.roundToPx())
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .clip(RoundedCornerShape(12.dp))
            .background(MenuFill)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** The carried box's thin bright violet line. */
private val BoxLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    color = android.graphics.Color.argb(255, 0x7F, 0x00, 0xFF)
}

/**
 * The selection's 4 corner handles and rotate knob (items 33, 37, 38; the designer: the same
 * frame as pictures, corners only): round white handles with a bright violet edge, and the knob
 * on a short stem above the top middle. The lasso's own copy of the picture frame's drawing.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLassoHandles(b: FloatArray, scale: Float) {
    val line = 1.5.dp.toPx()
    val r = 6.dp.toPx()
    for ((x, y) in listOf(b[0] to b[1], b[2] to b[1], b[2] to b[3], b[0] to b[3])) {
        drawCircle(Color.White, r, Offset(x * scale, y * scale))
        drawCircle(LassoViolet, r, Offset(x * scale, y * scale), style = Stroke(line))
    }
    val mx = (b[0] + b[2]) / 2f * scale
    val top = b[1] * scale
    val knob = Offset(mx, top - KNOB_GAP_DP.dp.toPx())
    drawLine(LassoViolet, Offset(mx, top), Offset(mx, knob.y + 11.dp.toPx()), line)
    drawCircle(Color.White, 11.dp.toPx(), knob)
    drawCircle(LassoViolet, 11.dp.toPx(), knob, style = Stroke(line))
    val a = 5.5.dp.toPx()
    drawArc(
        LassoViolet, -60f, 300f, false,
        topLeft = Offset(knob.x - a, knob.y - a), size = Size(a * 2, a * 2),
        style = Stroke(1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
    )
    val tip = Offset(knob.x + a * 0.5f, knob.y - a * 0.87f)
    drawPath(
        Path().apply {
            moveTo(tip.x + 3.dp.toPx(), tip.y - 2.5.dp.toPx())
            lineTo(tip.x + 3.dp.toPx(), tip.y + 2.dp.toPx())
            lineTo(tip.x - 1.5.dp.toPx(), tip.y + 1.dp.toPx())
            close()
        },
        LassoViolet,
    )
}

/**
 * The lasso menu (item 34): Cut, Copy, Delete, Change style, and the 3-dot button with Paste and
 * Bake ink. It
 * sits 8 dp above the rotate knob's place (28 dp above the box), at full size whatever the zoom,
 * or under the box when there is no room above. Change style opens its panel beside the selection.
 */
@Composable
private fun LassoMenu(edit: LassoEdit, sel: StrokeSelection, scale: Float) {
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val above = with(density) { (28.dp + 11.dp + 8.dp).toPx() }
    val below = with(density) { 8.dp.toPx() }
    val edge = with(density) { 4.dp.roundToPx() }
    val statusTop = WindowInsets.statusBars.getTop(density)
    val b = sel.box
    val provider = object : androidx.compose.ui.window.PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: androidx.compose.ui.unit.IntRect,
            windowSize: androidx.compose.ui.unit.IntSize,
            layoutDirection: androidx.compose.ui.unit.LayoutDirection,
            popupContentSize: androidx.compose.ui.unit.IntSize,
        ): IntOffset {
            val z = edit.zoomNow()
            edit.screenBox = Rect(
                anchorBounds.left + b[0] * scale * z, anchorBounds.top + b[1] * scale * z,
                anchorBounds.left + b[2] * scale * z, anchorBounds.top + b[3] * scale * z,
            )
            val cx = anchorBounds.left + (b[0] + b[2]) / 2f * scale * z
            val x = (cx - popupContentSize.width / 2f).roundToInt()
                .coerceIn(edge, max(edge, windowSize.width - popupContentSize.width - edge))
            var y = (anchorBounds.top + b[1] * scale * z - above - popupContentSize.height).roundToInt()
            if (y < statusTop + edge) y = (anchorBounds.top + b[3] * scale * z + below).roundToInt()
            return IntOffset(x, y)
        }
    }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = provider,
        properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .shadow(4.dp, RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .background(MenuFill)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LassoWord("Cut") { edit.cut() }
                LassoWord("Copy") { edit.copy() }
                LassoWord("Delete") { edit.delete() }
                LassoWord("Change style") {
                    edit.more = false
                    edit.styling = true
                }
                Box(
                    modifier = Modifier
                        .size(36.dp, 40.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            edit.more = !edit.more
                            edit.askBake = false
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.MoreVertical, contentDescription = "More", tint = MenuWords, modifier = Modifier.size(20.dp))
                }
            }
            if (edit.more) {
                Box(
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(top = 4.dp)
                        .width(140.dp)
                        .shadow(4.dp, RoundedCornerShape(10.dp))
                        .clip(RoundedCornerShape(10.dp))
                        .background(MenuFill),
                ) {
                    // Paste, then Bake ink under it (the designer). A tap on
                    // Bake ink turns this small menu into its question, Yes on the left and No on
                    // the right; No closes the 3-dot menu and leaves the lasso menu and the
                    // selection as they are.
                    if (edit.askBake) {
                        Column {
                            Box(modifier = Modifier.height(36.dp).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
                                Text("Bake ink?", color = MenuWords, fontSize = 14.sp, maxLines = 1, softWrap = false)
                            }
                            Row {
                                LassoWord("Yes") { edit.bake() }
                                LassoWord("No") {
                                    edit.askBake = false
                                    edit.more = false
                                }
                            }
                        }
                    } else {
                        Column {
                            LassoWord("Paste") { edit.pasteNearSelection() }
                            LassoWord("Bake ink") { edit.askBake = true }
                            LassoWord("Save as sticker") { edit.saveAsSticker(context) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LassoWord(label: String, dim: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(40.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !dim, onClick = onClick)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (dim) MenuDim else MenuWords, fontSize = 14.sp, maxLines = 1, softWrap = false)
    }
}

/**
 * The lasso panel (item 28; prototype "Selection mode"), opened by tapping the Lasso again while
 * it is on: Lasso and Rectangle, then "Include partially selected objects" (on to start). No
 * star. It sits just under the Lasso button like the Eraser panel, and closes with its X, a
 * second tap on the Lasso, Back, or a touch on the page. The settings stay for every note.
 */
@Composable
fun LassoPanel(settings: AppSettings, under: Rect, origin: Offset, onClose: () -> Unit) {
    var rect by remember { mutableStateOf(settings.lassoRect) }
    var partial by remember { mutableStateOf(settings.lassoPartial) }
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
            .width(300.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MenuFill)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Selection mode", color = MenuWords, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = MenuWords, modifier = Modifier.size(20.dp))
            }
        }
        Row(modifier = Modifier.padding(top = 6.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeButton(NoteIcons.Lasso, "Lasso", !rect) {
                rect = false
                settings.lassoRect = false
            }
            ModeButton(NoteIcons.SelectRect, "Rectangle", rect) {
                rect = true
                settings.lassoRect = true
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Include partially selected objects", color = MenuWords, fontSize = 15.sp, modifier = Modifier.weight(1f))
            SliverSwitch(partial) {
                partial = it
                settings.lassoPartial = it
            }
        }
    }
}

@Composable
private fun ModeButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, picked: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(84.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (picked) PanelPicked else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = MenuWords, modifier = Modifier.size(28.dp))
        Text(label, color = MenuWords, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}
