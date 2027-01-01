package com.atlvscw.slivernotes.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.LinearGradient
import android.graphics.Path
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.roundToInt

/*
 * The Laser pointer (master item 79; the designer, Laser_Pointer_Mock_3). Its own file, so no
 * pen, panel or page code is shared with it.
 *
 * 1. With the Laser pointer picked, the pen (or a finger with Finger drawing on) draws a glowing
 *    mark over everything on the screen: solid color in a soft glow of the same color, no white
 *    line through the middle.
 * 2. Rainbow, or one of seven colors: red, pink, yellow, green, cyan, blue, violet. Rainbow runs
 *    pink, red, orange, yellow, green, cyan, blue, violet and back down the same way, so violet
 *    never fades into pink (the designer: no pink in the purples).
 * 3. All marks fade together 6 seconds after the last one (the designer; was 10). Anything else clears them at once:
 *    another tool, any toolbar button, a panel or menu, read mode, scrolling, zooming.
 * 4. Never saved: not in the note, not in Undo, not in any export. Only a screenshot keeps it.
 */
object LaserLook {
    /** The seven colors, in the panel's order (the designer). */
    val COLORS = intArrayOf(
        0xFFFF2A2A.toInt(), // red
        0xFFFF4FA8.toInt(), // pink
        0xFFFFE81A.toInt(), // yellow
        0xFF3DFF2E.toInt(), // green
        0xFF14E6FF.toInt(), // cyan
        0xFF2E6BFF.toInt(), // blue
        0xFF9A3BFF.toInt(), // violet
    )

    /** Rainbow's run, pink to violet; it then comes back down. */
    val RAINBOW = intArrayOf(
        0xFFFF4FA8.toInt(), 0xFFFF2A2A.toInt(), 0xFFFF8A1A.toInt(), 0xFFFFE81A.toInt(),
        0xFF3DFF2E.toInt(), 0xFF14E6FF.toInt(), 0xFF2E6BFF.toInt(), 0xFF9A3BFF.toInt(),
    )

    /** Pink to violet takes this much line, about a short word. */
    const val RUN_DP = 120f

    /** The Size slider (1 to 100) as the mark's width in dp: 30 gives about 6 dp. */
    fun widthDp(size: Int): Float = 1f + size.coerceIn(1, 100) * 0.17f

    /** The rainbow's color at [d] px along the mark. */
    fun rainbowAt(d: Float, runPx: Float): Int {
        val n = RAINBOW.size - 1
        var p = (d / runPx) % 2f
        if (p > 1f) p = 2f - p
        val x = p * n
        val i = x.toInt().coerceIn(0, n - 1)
        return mix(RAINBOW[i], RAINBOW[i + 1], x - i)
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).roundToInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /*
     * The look, in three passes, each its own layer over the pages ([LaserLayer]): the wide glow
     * (2.6 widths, blurred by 1.1 widths, 35% seen), the colored body (1.3 widths, blurred a
     * little, 90% seen), then the solid middle (0.7 widths). The lines themselves are drawn plain;
     * the blur and the see-through are done once for each whole layer by the screen's graphics
     * chip, so a long mark costs no more to blur than a short one, and the pieces of a rainbow
     * mark never build up into beads where they meet.
     */
    // The designer: "too much glow around it". The wide glow is narrower, tighter and fainter
    // (was 2.6 widths, blurred by 1.1, 90 of 255 seen).
    val PASS_WIDTH = floatArrayOf(2.0f, 1.3f, 0.7f)
    val PASS_BLUR = floatArrayOf(0.8f, 0.35f, 0f)
    val PASS_ALPHA = floatArrayOf(70f / 255f, 230f / 255f, 1f)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** Draws one pass of one mark, its lines plain and opaque. */
    fun drawPass(c: Canvas, mark: LaserMark, pass: Int) {
        if (mark.points.isEmpty()) return
        paint.strokeWidth = mark.widthPx * PASS_WIDTH[pass]
        val color = mark.color
        if (color != null) {
            paint.color = color
            c.drawPath(mark.path, paint)
            return
        }
        // Rainbow (the designer: it drew "a line of scallops"). Each piece's round ends painted a
        // half circle of its color into the next piece, so the colors met in curves. Now the pieces
        // are drawn twice: round ends first, which fill the outside of every bend, then flat ends on
        // top, so each color meets the next in a straight cut across the line. The layer is opaque
        // until its one see-through step, so drawing twice adds no extra color.
        paint.strokeCap = Paint.Cap.ROUND
        drawPieces(c, mark, blend = false)
        paint.strokeCap = Paint.Cap.BUTT
        drawPieces(c, mark, blend = true)
        paint.strokeCap = Paint.Cap.ROUND
    }

    private fun drawPieces(c: Canvas, mark: LaserMark, blend: Boolean) {
        for (piece in mark.pieces) drawPiece(c, mark, piece, piece.end, piece.endD, piece.color, blend)
        mark.open?.let {
            val end = mark.points.last()
            drawPiece(c, mark, it, end, mark.length, rainbowAt((it.startD + mark.length) / 2f, mark.runPx), blend)
        }
    }

    /*
     * The designer: the flat cuts showed as hard stripes. On the top drawing each piece now runs
     * from the rainbow's color at its start into the color at its end, so neighbors meet in the
     * same color and the band flows with no steps. The round-ended drawing under it stays one
     * color per piece; it only shows on the outside of bends.
     */
    private fun drawPiece(c: Canvas, mark: LaserMark, piece: LaserMark.Piece, end: Offset, endD: Float, color: Int, blend: Boolean) {
        if (blend && (end - piece.start).getDistance() >= 0.5f) {
            paint.shader = LinearGradient(
                piece.start.x, piece.start.y, end.x, end.y,
                rainbowAt(piece.startD, mark.runPx), rainbowAt(endD, mark.runPx), Shader.TileMode.CLAMP,
            )
        } else {
            paint.color = color
        }
        c.drawPath(piece.path, paint)
        paint.shader = null
    }
}

/**
 * One laser mark, in the pages area's own pixels. [color] null is Rainbow. Its path grows point by
 * point as the pen moves; nothing is built again from the start.
 */
class LaserMark(val color: Int?, val widthPx: Float, val runPx: Float) {
    class Piece(val path: Path, val startD: Float, val start: Offset) {
        var color = 0
        var end = start
        var endD = startD

        /** The box round this piece's points, for the fast layer ([LaserFront]). */
        var left = start.x
        var top = start.y
        var right = start.x
        var bottom = start.y

        fun reach(p: Offset) {
            if (p.x < left) left = p.x
            if (p.x > right) right = p.x
            if (p.y < top) top = p.y
            if (p.y > bottom) bottom = p.y
        }
    }

    val points = ArrayList<Offset>()
    val path = Path()
    val pieces = ArrayList<Piece>()
    var open: Piece? = null
    var length = 0f
    private val pieceLen = (runPx / 24f).coerceAtLeast(widthPx * 0.5f)

    /**
     * The box round everything that changed since the fast layer last drew this mark
     * ([LaserFront.shot]): the piece still growing, whose colors move as it grows, and any piece
     * that was finished meanwhile.
     */
    var dirtyAny = false
    var dirtyL = 0f
    var dirtyT = 0f
    var dirtyR = 0f
    var dirtyB = 0f

    private fun touch(o: Piece) {
        if (!dirtyAny) {
            dirtyL = o.left
            dirtyT = o.top
            dirtyR = o.right
            dirtyB = o.bottom
            dirtyAny = true
            return
        }
        if (o.left < dirtyL) dirtyL = o.left
        if (o.top < dirtyT) dirtyT = o.top
        if (o.right > dirtyR) dirtyR = o.right
        if (o.bottom > dirtyB) dirtyB = o.bottom
    }

    fun add(p: Offset) {
        val last = points.lastOrNull()
        points += p
        if (last == null) {
            // A dot: a tiny line, so the round ends draw it.
            path.moveTo(p.x, p.y)
            path.lineTo(p.x + 0.01f, p.y)
            // Every mark is kept in pieces now, a mark of one color too: the fast layer draws
            // only the pieces near the pen. The old drawing uses them for Rainbow alone.
            open = Piece(Path().apply { moveTo(p.x, p.y); lineTo(p.x + 0.01f, p.y) }, 0f, p).also { touch(it) }
            return
        }
        path.lineTo(p.x, p.y)
        length += (p - last).getDistance()
        val o = open ?: return
        o.path.lineTo(p.x, p.y)
        o.reach(p)
        touch(o)
        if (length - o.startD >= pieceLen) {
            // The piece is done: it keeps the color at its middle; the next starts here.
            if (color == null) o.color = LaserLook.rainbowAt((o.startD + length) / 2f, runPx)
            o.end = p
            o.endD = length
            pieces += o
            open = Piece(Path().apply { moveTo(p.x, p.y) }, length, p)
        }
    }
}

/** The marks on the screen now. Nothing here is ever saved. */
class LaserEdit {
    val marks = mutableStateListOf<LaserMark>()

    /** Goes up whenever a mark changes, so the layer draws again. */
    var tick by mutableIntStateOf(0)

    /** Goes up at each lift and each new mark: the 6 second wait starts again. */
    var lifts by mutableIntStateOf(0)

    /** A mark is under the pen now. */
    var drawing by mutableStateOf(false)

    /** The width of the marks shown, for the glow's blur (opening the panel clears the marks). */
    var widthPx by mutableFloatStateOf(1f)

    /** The mark being drawn, still under the pen. */
    var live: LaserMark? = null

    /** The uptime of the touch the laser took, so the pen's own code leaves that touch alone. */
    var touchedAt = -1L

    /** The pens' fast layer, when the note screen has one ([LaserFront]). */
    var ink: LiveInk? = null

    /**
     * The marks shown now are on the fast layer, drawn by the graphics chip. Settled when the
     * first mark of a set starts and kept until the set is gone; false: the old drawing
     * ([LaserLayer]) shows them.
     */
    var fast by mutableStateOf(false)

    /** A mark starts: with none on the screen, this set goes on the fast layer when that is free. */
    internal fun starting() {
        if (marks.isEmpty() && live == null) {
            val front = ink?.laserFront()
            fast = front?.laserReady() == true
            // The layer says when it lost its picture under the marks: they are drawn again.
            if (fast) front?.onLaserLost = { redraw() }
        }
    }

    /** Hands what changed under the pen to the fast layer. */
    internal fun show() {
        if (!fast) return
        val front = ink?.laserFront() ?: return
        // The layer lost its picture, or it is a new layer with none of the marks on it yet.
        if (front.laserLost || (front.laserFirst && marks.isNotEmpty())) {
            front.onLaserLost = { redraw() }
            redraw()
            return
        }
        val mark = live ?: return
        LaserFront.shot(
            marks, mark, front.laserFirst, front.laserW, front.laserH,
            front.spaceZoom, front.spaceLeft, front.spaceTop,
        )?.let { front.laserShow(it) }
    }

    /**
     * Every mark on the fast layer again, from nothing: the layer lost its picture while the
     * marks are still meant to show (the designer: the marks went away in the middle of a line
     * and came back in blocks; the pages' area had changed its size under them).
     */
    internal fun redraw() {
        if (!fast) return
        val front = ink?.laserFront() ?: return
        if (marks.isEmpty() && live == null) return
        for (shot in LaserFront.all(
            marks, live, front.laserW, front.laserH,
            front.spaceZoom, front.spaceLeft, front.spaceTop, widthPx,
        )) front.laserShow(shot)
    }

    /** The fade: the whole fast layer is dimmed, nothing is drawn again. 1 is fully shown. */
    internal fun dim(a: Float) {
        if (fast) ink?.front?.laserDim(a)
    }

    /** Takes the marks off the fast layer. */
    internal fun wipeFast() {
        if (!fast) return
        fast = false
        ink?.front?.laserWipe()
    }

    fun clear() {
        if (marks.isEmpty() && live == null) return
        marks.clear()
        live = null
        drawing = false
        lifts++
        tick++
        wipeFast()
    }
}

/**
 * The laser's touch, on the pages area. It looks at every touch first and takes the pen (or a
 * finger with Finger drawing on) while the Laser pointer is picked and its panel is closed, so
 * nothing under it (pen, tape, stickies, pictures, scrolling) sees that touch. The pen's side
 * button and its eraser end are left to the eraser.
 */
fun Modifier.laserTouch(
    edit: LaserEdit,
    on: () -> Boolean,
    fingerDraws: () -> Boolean,
    color: () -> Int?,
    widthPx: () -> Float,
): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!on()) return@awaitEachGesture
        val type = down.type
        val takes = type == PointerType.Stylus || (type == PointerType.Touch && fingerDraws())
        if (!takes) return@awaitEachGesture
        val state = currentEvent.motionEvent?.buttonState ?: 0
        val side = type == PointerType.Stylus && state and (
            android.view.MotionEvent.BUTTON_STYLUS_PRIMARY or android.view.MotionEvent.BUTTON_STYLUS_SECONDARY or android.view.MotionEvent.BUTTON_SECONDARY
            ) != 0
        if (side) return@awaitEachGesture
        edit.touchedAt = down.uptimeMillis
        down.consume()
        val mark = LaserMark(color(), widthPx(), LaserLook.RUN_DP * density)
        mark.add(down.position)
        edit.starting()
        edit.widthPx = mark.widthPx
        edit.live = mark
        edit.drawing = true
        edit.lifts++
        edit.tick++
        edit.show()
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                for (h in c.historical) {
                    if ((h.position - mark.points.last()).getDistance() >= 1f) mark.add(h.position)
                }
                if ((c.position - mark.points.last()).getDistance() >= 1f) mark.add(c.position)
                edit.tick++
                edit.show()
                if (!c.pressed) break
            }
        } finally {
            if (edit.live === mark) {
                edit.live = null
                edit.marks += mark
                edit.drawing = false
                edit.lifts++
                edit.tick++
            }
        }
    }
}

/** Draws the marks over the pages, on top of everything, and fades them 6 seconds after the last. */
@Composable
fun LaserLayer(edit: LaserEdit, modifier: Modifier = Modifier) {
    val fade = remember(edit) { Animatable(1f) }
    val lifts = edit.lifts
    LaunchedEffect(edit, lifts) {
        fade.snapTo(1f)
        if (edit.marks.isEmpty() || edit.live != null) return@LaunchedEffect
        kotlinx.coroutines.delay(6_000)
        fade.animateTo(0f, tween(400, easing = LinearEasing)) { edit.dim(value) }
        edit.marks.clear()
        edit.tick++
        edit.wipeFast()
        fade.snapTo(1f)
    }
    // Nothing at all over the pages while there are no marks.
    if (edit.marks.isEmpty() && !edit.drawing) return
    // On the fast layer the graphics chip draws them; nothing is drawn here.
    if (edit.fast) return
    Box(modifier = modifier) {
        for (pass in 0..2) {
            androidx.compose.foundation.Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val blur = edit.widthPx * LaserLook.PASS_BLUR[pass]
                        renderEffect = if (blur >= 0.5f) BlurEffect(blur, blur, TileMode.Decal) else null
                        alpha = LaserLook.PASS_ALPHA[pass] * fade.value
                        compositingStrategy = CompositingStrategy.Offscreen
                    },
            ) {
                edit.tick
                val c = drawContext.canvas.nativeCanvas
                for (m in edit.marks) LaserLook.drawPass(c, m, pass)
                edit.live?.let { LaserLook.drawPass(c, it, pass) }
            }
        }
    }
}

private val PanelFill = Color(0xFF2C2D36)
private val PanelWords = Color(0xFFEDEDF3)
private val PanelPicked = Color(0xFF43444F)
private val PanelSub = Color(0xFFA9AABB)
private val PanelViolet = Color(0xFF7319FF)

/**
 * The Laser pointer's panel (item 79; Laser_Pointer_Mock_3), opened by tapping the Laser pointer
 * again while it is on: the Rainbow and Single color tabs, Size, then the seven colors or the
 * rainbow's band. No favorites star (item 9).
 */
@Composable
fun LaserPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    onClose: () -> Unit,
) {
    var rainbow by remember { mutableStateOf(settings.laserRainbow) }
    var size by remember { mutableIntStateOf(settings.laserSize) }
    var color by remember { mutableIntStateOf(settings.laserColor) }
    BackHandler { onClose() }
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
            .background(PanelFill)
            .pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Laser pointer", color = PanelWords, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.foundation.Canvas(modifier = Modifier.size(22.dp)) {
                    val a = this.size.width * 0.23f
                    val b = this.size.width * 0.77f
                    drawLine(PanelWords, Offset(a, a), Offset(b, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(PanelWords, Offset(b, a), Offset(a, b), 1.8.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        Box(modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(PanelPicked))

        // The Rainbow and Single color tabs.
        Row(
            modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((name, on) in listOf("Rainbow" to rainbow, "Single color" to !rainbow)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(RoundedCornerShape(17.dp))
                        .background(if (on) PanelPicked else Color.Transparent)
                        .clickable {
                            rainbow = name == "Rainbow"
                            settings.laserRainbow = rainbow
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(name, color = PanelWords, fontSize = 13.sp)
                }
            }
        }
        PenSliderRow("Size", size, 1, 100, "", { size = it }) { settings.laserSize = size }
        if (rainbow) {
            // The rainbow's band: pink to violet and back.
            val stops = (LaserLook.RAINBOW.toList() + LaserLook.RAINBOW.toList().dropLast(1).reversed()).map { Color(it) }
            Box(
                modifier = Modifier
                    .padding(top = 16.dp)
                    .fillMaxWidth()
                    .height(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.horizontalGradient(stops)),
            )
        } else {
            Row(
                modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (c in LaserLook.COLORS) {
                    val picked = c == color
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .then(if (picked) Modifier.border(2.dp, PanelViolet, CircleShape) else Modifier)
                            .padding(4.dp)
                            .clip(CircleShape)
                            .clickable {
                                color = c
                                settings.laserColor = c
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(modifier = Modifier.size(28.dp).clip(CircleShape).background(Color(c)))
                    }
                }
            }
        }
        Text(
            "Marks fade 6 seconds after the last one. Anything else clears them.",
            color = PanelSub,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
}
