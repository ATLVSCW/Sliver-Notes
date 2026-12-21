package com.atlvscw.slivernotes.ui

import android.view.MotionEvent
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.atlvscw.slivernotes.note.BallpointLine
import com.atlvscw.slivernotes.note.BrushInk
import com.atlvscw.slivernotes.note.BrushMixer
import com.atlvscw.slivernotes.note.CalligraphyInk
import com.atlvscw.slivernotes.note.FountainInk
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PaintUnder
import com.atlvscw.slivernotes.note.PencilInk
import com.atlvscw.slivernotes.note.PencilStroke
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.note.TexturedInk
import com.atlvscw.slivernotes.note.TexturedLayout
import com.atlvscw.slivernotes.note.TexturedMixer
import com.atlvscw.slivernotes.note.UnderField
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Rect as PbRect
import com.atlvscw.slivernotes.proto.Stroke
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the pen input needs to know about the toolbar and the note. */
class PenSetup(
    /**
     * The Pen is picked, the Pen panel is closed (the touch that closes it leaves no ink, item
     * 113.3), and the note can be changed. The Ballpoint (all four line styles), the Fountain,
     * Calligraphy and the Pencil (all four line styles) draw so far; the Paintbrush draws nothing
     * until its own step.
     */
    val pen: Boolean,
    /**
     * The Eraser is picked, the Eraser panel is closed (the touch that closes it erases nothing,
     * item 113.3), and the note can be changed (items 22, 23).
     */
    val eraser: Boolean,
    /**
     * Holding the pen's side button erases (item 16): not in typing or read mode, and not with
     * the touch that closes a panel.
     */
    val sideErase: Boolean,
    /** The pen on the page is used up and does nothing when it neither draws nor erases. */
    val holdsPen: Boolean,
    /** Finger drawing (item 80). */
    val fingerDraws: Boolean,
    /** Straighten lines (item 20). */
    val straighten: Boolean,
    /** The Lasso is picked and its panel is closed (items 28 to 39): the pen draws loops. */
    val lasso: Boolean = false,
    /** Width and color is picked and its panel is closed (the designer): the pen swipes. */
    val widthColor: Boolean = false,
    /**
     * The Highlighter tool is picked and its panel is closed (item 15): the pen draws with its
     * tip (the Highlighter or the Marker), color, size, opacity and its own Straighten lines.
     */
    val highlighter: Boolean = false,
    /** The Tape tool is picked and its panel is closed (item 100): the pen lays tape ([tapeTouch]). */
    val tape: Boolean = false,
)

/**
 * Pen input on the pages. It sits around the page list and sees every
 * touch first:
 *
 * 1. With the Ballpoint, the Fountain, Calligraphy or the Pencil picked, the pen draws. While it
 *    draws, every other touch is ignored, so a hand resting on the screen neither draws nor scrolls.
 * 2. Finger drawing off: fingers scroll. On: one finger draws; a second finger stops the stroke and
 *    the stroke so far stays (item 113.4), and two fingers scroll (item 80.5). Two fingers that land
 *    together (the second within 150 ms, before the first has moved) leave no dot. The page then
 *    moves only once two fingers pass touch slop, and never while Page lock is on (item 78).
 * 3. With the Eraser picked, or while the pen's side button is held as the pen lands, the touch
 *    erases and never draws (items 16, 22, 23; [eraseTouch]).
 * 4. A stroke belongs to the page it starts on and is cut off at that page's edges.
 * 5. Every touch that draws stays on the page, even a single dot (item 113.1). The pen's lift
 *    point is left out; a finger keeps its lift point (item 113.2).
 * 6. The Fountain and Calligraphy with "Pressure changes width" on (item 19): every point keeps the pen's
 *    pressure, Android's in-between samples included. A straightened line records none; a finger
 *    counts as a half press; a pen held still takes its newest pressure, so a dot grows as it is
 *    pressed. With the switch off, and on the Ballpoint, no pressure is recorded.
 *
 * 7. The Pencil (items 18.4, 18.5, 19): its opacity is the color's alpha
 *    byte. With "Pressure changes width" on it keeps pressure like the Fountain, on its solid and
 *    thin tapered styles only. The pen's tilt and lean are kept for each point on those two
 *    styles, always (no switch), eased from point to point as on the pen test page (0.7 of the
 *    last point's, 0.3 of the new reading); a finger and a straightened line record none.
 *
 * The same rules as the engine taken out in Build 82 (commit cb94fde), kept line for line where
 * they still apply.
 */
fun Modifier.penInput(
    setup: State<PenSetup>,
    session: NoteSession,
    listState: LazyListState,
    live: LiveInk,
    settings: AppSettings,
    ptPerDp: Float,
    locked: State<Boolean>,
    scope: CoroutineScope,
    fling: FlingBehavior,
    ring: EraserRing,
    /**
     * False when the zoom's own code moves the pages with two fingers (ui/Zoom.kt): the steps
     * after a second finger still run and use the touches up, but move and fling nothing.
     */
    twoFingersMove: Boolean = true,
    /** The lasso (items 28 to 39), when the note has one. */
    lassoEdit: LassoEdit? = null,
    /** Width and color's swipe (the designer), when the note has it. */
    widthColorEdit: WidthColorEdit? = null,
    /** The pictures (items 94 to 96), when the note has them: a selected one takes the pen. */
    pictureEdit: PictureEdit? = null,
    /** The Laser pointer (item 79): a touch it took is left alone here ([laserTouch]). */
    laserTaken: (Long) -> Boolean = { false },
    /** A page's tint was changed ("Tint entire page"): the pages are read again. */
    onTinted: () -> Unit = {},
): Modifier = pointerInput(session) {
    var flingJob: Job? = null
    var eraseFling: Job? = null
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // The laser sees the touch first and marks it as its own ([laserTouch]).
        if (laserTaken(down.uptimeMillis)) return@awaitEachGesture
        val s = setup.value
        val c = PenSetup(
            pen = s.pen && (settings.lastPen == Pens.FOUNTAIN || settings.lastPen == Pens.BALLPOINT ||
                settings.lastPen == Pens.CALLIGRAPHY || settings.lastPen == Pens.PENCIL ||
                // The Paintbrush, both brush styles.
                settings.lastPen == Pens.BRUSH),
            eraser = s.eraser,
            sideErase = s.sideErase,
            holdsPen = s.holdsPen,
            fingerDraws = s.fingerDraws,
            straighten = s.straighten,
            lasso = s.lasso,
            widthColor = s.widthColor,
            highlighter = s.highlighter,
        )
        val pen = down.type == PointerType.Stylus || down.type == PointerType.Eraser
        val finger = down.type == PointerType.Touch && c.fingerDraws

        // The eraser: picked in the toolbar, or the pen's side button held as the pen lands
        // (items 16, 22, 23). It never draws.
        val stylus = down.type == PointerType.Stylus
        val side = stylus && sideButtonDown(currentEvent)
        // A selected picture is moved, resized, turned and cropped with the pen whatever tool
        // is picked (the designer: with the Pen on, the pen drew over it instead). The
        // picture's own code sees this touch after this one does and marks it as its own, so
        // this waits for the touch's last pass and then leaves it alone. A pen touch anywhere
        // else sets the picture down and goes on as usual.
        // A sticky note (item 6; the designer) takes the touches that land on it the same way:
        // its own code marks them, so the pen writes inside an open one and never on the page under it.
        val picWait = pictureEdit != null && pictureEdit.selected != null && pen
        val stickyWait = pictureEdit != null && pictureEdit.stickies.shown.get() > 0
        // A recording strip (items 101, 102) too: the pen never writes on it or under it.
        val audioWait = pictureEdit != null && pictureEdit.audio.shown.get() > 0
        // Tape (item 100): a touch that lays tape, or taps a strip open, is the tape's ([tapeTouch]).
        val tapeWait = pictureEdit != null
        // An open sticky, seen before its own code closes it on this touch (stickyTapOff).
        val stickyWasOpen = stickyWait && pictureEdit!!.stickies.open != null &&
            !(stylus && pictureEdit.stickies.lassoTool)
        if (picWait || stickyWait || audioWait || tapeWait) {
            awaitPointerEvent(PointerEventPass.Final)
            if (picWait && pictureEdit!!.touchedAt == down.uptimeMillis) return@awaitEachGesture
            if (stickyWait && pictureEdit!!.stickies.touchedAt == down.uptimeMillis) return@awaitEachGesture
            if (audioWait && pictureEdit!!.audio.touchedAt == down.uptimeMillis) return@awaitEachGesture
            if (tapeWait && pictureEdit!!.tape.touchedAt == down.uptimeMillis) return@awaitEachGesture
        }
        // The touch that closes an open sticky only closes it (the designer: the pen tap that
        // closed a sticky left a small mark on the page), as the lasso's setting-down tap does.
        // The pen only: a finger closes a sticky only on a plain tap (stickyTapOff), so a finger
        // is left as it was. The Lasso tool's pen keeps its own way.
        if (stickyWasOpen && pen) {
            swallowAll(down)
            return@awaitEachGesture
        }
        // The lasso's selection (a paste lands selected too) is grabbed by its box with the pen
        // or any finger, whatever tool is picked (the designer). With another tool, a pen or
        // drawing finger anywhere else ends it, and the touch goes on as usual.
        if (lassoEdit != null && lassoEdit.selected != null && !side && down.type != PointerType.Eraser &&
            // A touch of no known kind (another app's pointer) counts as a finger (item 582).
            (pen || down.type == PointerType.Touch || down.type == PointerType.Unknown)
        ) {
            if (lassoGrab(down, session, listState, lassoEdit)) return@awaitEachGesture
            if (!c.lasso && (pen || finger)) {
                // The tap that sets it down ends the selection and does nothing else (no dot of ink).
                lassoEdit.clear()
                swallowAll(down)
                return@awaitEachGesture
            }
        }
        if ((side && c.sideErase) || (c.eraser && (stylus || finger))) {
            val twoFingers = eraseTouch(down, stylus, session, listState, ring, settings, ptPerDp)
            if (twoFingers) eraseFling = eraserTwoFingerScroll(listState, locked, scope, fling, eraseFling, twoFingersMove)
            return@awaitEachGesture
        }
        // The Lasso: the pen, or a finger with Finger drawing on, selects and moves handwriting.
        if (c.lasso && lassoEdit != null && (pen || finger) && !side && down.type != PointerType.Eraser) {
            lassoTouch(down, session, listState, lassoEdit, settings, scope)
            return@awaitEachGesture
        }
        // Width and color: the pen, or a finger with Finger drawing on, swipes over pen strokes.
        if (c.widthColor && widthColorEdit != null && (pen || finger) && !side && down.type != PointerType.Eraser) {
            widthColorTouch(down, session, listState, widthColorEdit, settings, scope, ptPerDp)
            return@awaitEachGesture
        }
        if (pen && (side || down.type == PointerType.Eraser)) {
            if (c.holdsPen || c.pen) swallow(down)
            return@awaitEachGesture
        }
        if (!(c.pen || c.highlighter) || !(pen || finger)) {
            if (pen && c.holdsPen) swallow(down)
            return@awaitEachGesture
        }
        // The page under the pen, either scroll direction (item 93, [PageAxis]).
        val info = listState.pageUnder(down.position)
        val page = info?.let { session.pages.getOrNull(it.index) }
        // A page whose strokes are not read in yet is never drawn on, so it is never written over.
        if (info == null || page == null || InkPages.page(session.inkKey, page.id) == null) {
            // Its strokes are read in now, so the next touch can draw.
            if (page != null) scope.launch { InkPages.load(session, page.id) }
            if (pen) swallow(down)
            return@awaitEachGesture
        }
        down.consume()

        // "Tint entire page" (the designer): with the Highlighter picked and its switch on, the
        // touch tints the page it lands on with the tip's color and opacity, or takes the tint
        // off when the page already has that very one. No stroke is drawn.
        if (c.highlighter && settings.highlighterTint) {
            val tintTip = settings.highlighterTip
            val tint = (settings.penColor(tintTip) and 0x00FFFFFF) or
                ((settings.tipOpacity(tintTip) * 255f / 100f).roundToInt().coerceIn(1, 255) shl 24)
            swallow(down)
            scope.launch {
                val was = page.look.tint
                val now = if (was == tint) 0 else tint
                if (session.setTint(page.id, now)) {
                    InkPages.lookChanged(session, page.id)
                    // One Undo step.
                    InkHistory.of(session).tinted(page.id, was, now)
                    onTinted()
                }
            }
            return@awaitEachGesture
        }

        val look = page.look
        // The pages fill the list's width at 100% (C.4); Horizontal, each fits whole (item 93).
        val widthPx = listState.pageWidthPx(look)
        val pageWidthPx = widthPx.toFloat()
        val scale = pageWidthPx / look.width
        val origin = pageOrigin(info, look, widthPx)
        val left = origin.x
        val top = origin.y
        val pageHPx = pageHeightPx(info, look, widthPx)
        fun toPage(p: Offset) = Offset((p.x - left) / scale, (p.y - top) / scale)

        // The width and points are kept in hundredths of a point, as the note file keeps them, so
        // the live stroke is drawn from the very numbers its page draws from.
        fun asSaved(v: Float) = (v * 100f).roundToInt() / 100f
        // The Highlighter tool (item 15): its tip is the stroke's pen.
        val tipId = if (c.highlighter) settings.highlighterTip else null
        val penId = tipId ?: when (settings.lastPen) {
            Pens.FOUNTAIN -> Pens.FOUNTAIN
            Pens.CALLIGRAPHY -> Pens.CALLIGRAPHY
            Pens.PENCIL -> Pens.PENCIL
            Pens.BRUSH -> Pens.BRUSH
            else -> Pens.BALLPOINT
        }
        // The Pencil (items 18.4, 18.5): its own four line styles; the dashed and dotted ones
        // never use pressure or tilt (items 18.5, 19).
        val pencil = penId == Pens.PENCIL
        val pencilStyle = if (pencil) settings.penLineStyle(Pens.PENCIL) else BallpointLine.SOLID
        val plainPencil = pencil && pencilStyle >= BallpointLine.DASHED
        val fountain = penId == Pens.FOUNTAIN
        // The Smooth Paintbrush (item 18.3.1; the designer): no pressure, set sizes and a Taper
        // slider. Drawn from each point's own width, as the Fountain is, with its own numbers.
        // The Textured Paintbrush (item 18.3.2) is its own pen from here on: stamps laid along
        // the path, no taper and no pressure. [brush] is only the Smooth one.
        val textured = penId == Pens.BRUSH && settings.brushStyle == 1
        val brush = penId == Pens.BRUSH && !textured
        val brushTaper = if (brush) settings.brushTaper else 0
        // Calligraphy (item 18.1) is drawn from the nib's length at each point.
        val calligraphy = penId == Pens.CALLIGRAPHY
        // Its "L/R" switch on L: the nib mirrored for a left hand.
        val nibLeft = calligraphy && settings.calligraphyLeft
        // The Ballpoint's line style (items 8.3, 18.0): solid, thin tapered, dashed or dotted.
        val lineStyle = if (penId == Pens.BALLPOINT) settings.penLineStyle(Pens.BALLPOINT) else BallpointLine.SOLID
        val thin = lineStyle == BallpointLine.TAPERED
        val dashed = BallpointLine.isDashed(lineStyle)
        // The Fountain and the thin tapered Ballpoint are drawn from each point's own width.
        val tapers = fountain || thin || brush
        val ptDp = InkShapes.ptPerDp
        // The Pencil has ten set sizes (the designer): a size kept from before goes to the nearest.
        // So has the Paintbrush, fifteen (the designer).
        val penLevel = settings.penLevel(penId).let {
            when {
                pencil -> Pens.pencilLevel(Pens.pencilSize(it))
                brush || textured -> Pens.brushLevel(Pens.brushSize(it))
                else -> it
            }
        }
        val sliderWidth = asSaved(
            when {
                brush -> BrushInk.widthPt(penLevel, ptPerDp)
                textured -> TexturedInk.widthPt(penLevel, ptPerDp)
                else -> Pens.widthDp(penId, penLevel) * ptPerDp
            },
        )
        // The Highlighter tool's "Adjust thickness to text" (item 15; the designer),
        // both tips: a stroke started on a typed line is as thick as that line's letters (the
        // tallest letter's top to the lowest one's bottom, as tape measures it). It still draws
        // freely in any direction. Off typed text, the slider's width. Set at pen down only.
        val width = if (tipId != null && settings.highlighterAdjust) {
            val at = toPage(down.position)
            val items = InkPages.page(session.inkKey, page.id)?.itemsList
            val band = if (items != null && items.any { it.kindCase == Item.KindCase.TEXT }) {
                com.atlvscw.slivernotes.note.TypedText.lineBand(
                    items, at.x, at.y,
                    com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, session.pageSetup),
                )
            } else null
            if (band != null) asSaved(band[1] - band[0]) else sliderWidth
        } else sliderWidth
        // The width a tapered line has where it is full: the Fountain's own, or 0.6 of the
        // Ballpoint's for its thin tapered style.
        val fullWidth = if (thin) width * BallpointLine.TAPER_WIDTH else width
        // The Pencil's opacity (10 to 100%, item 18.4) is the color's alpha byte (Appendix B section 13).
        // The Highlighter tool keeps its own Straighten lines switch (sheet 10).
        val straightOn = if (tipId != null) settings.highlighterStraighten else c.straighten
        // The Highlighter tool's opacity, 1 to 100% (item 15), is the color's alpha byte.
        val color = if (tipId != null) {
            (settings.penColor(tipId) and 0x00FFFFFF) or
                ((settings.tipOpacity(tipId) * 255f / 100f).roundToInt() shl 24)
        } else if (pencil) {
            (settings.penColor(penId) and 0x00FFFFFF) or
                ((settings.pencilOpacity.coerceIn(10, 100) * 255f / 100f).roundToInt() shl 24)
        } else if (brush || textured) {
            // The Paintbrush's opacity, 1 to 100% (item 18.4), the same way.
            (settings.penColor(penId) and 0x00FFFFFF) or
                ((settings.brushOpacity.coerceIn(1, 100) * 255f / 100f).roundToInt() shl 24)
        } else settings.penColor(penId)
        // The Highlighter tip's flat ends; a see-through tip is handed to its page the way the
        // Smooth Paintbrush is, so it never shows twice, darker, as the pen lifts.
        val flatTip = tipId == Pens.HIGHLIGHTER
        val seeThroughTip = tipId != null && (color ushr 24) < 255
        val minGap = 0.6f * ptPerDp
        // Pressure changes width (item 19): the Fountain and Calligraphy so far, only with the
        // switch on, and never on a straightened line, which is made of worked out points.
        // The Pencil no longer does (the designer): its switch is off the pen panel.
        val usesPressure = (fountain || calligraphy) && settings.pressureWidth && !straightOn
        // The Pencil's tilt is a slider now (the designer): the pen's own lean no longer changes
        // the stroke, so it is not read. The slider's amount, 0 (upright) to 1 (full shading),
        // holds for the whole stroke, on the solid and thin tapered styles, straightened or not.
        val tilting = false
        val tiltStart = settings.pencilTilt.toFloat()
        val tiltLevel = if (pencil && !plainPencil) Pens.pencilTiltAmount(settings.pencilTiltStep) else 0f
        // The pencil already on this page (the designer): the stroke builds over it the way it
        // builds over itself, on all four line styles (the dashed and dotted ones since the designer)
        // . Only pencil of the same color: a new color starts its own count.
        val under = if (pencil) InkPages.underField(session, page.id, color, ptDp) else null
        // Pressure is kept as the note file keeps it, in steps of 1 / 4095. A finger has none: it
        // counts as a half press, as on the pen test page.
        fun pressureOf(v: Float): Float = ((if (pen) v.coerceIn(0f, 1f) else 0.5f) * 4095f).roundToInt() / 4095f
        // The end taper, the same length the kept shape and the eraser use.
        val taperLen = when {
            thin -> BallpointLine.taperLength(width, ptDp)
            brush -> BrushInk.taperLength(width, brushTaper)
            else -> FountainInk.taperLength(width, ptDp)
        }
        // Paint mixing (item 18.3.4; the designer): the Smooth brush with the switch on picks up
        // the colors already on the page, read from the page's own picture. A clean brush for
        // every stroke: lifting the pen starts over with the picked color.
        val mixer = if (brush && settings.paintMixing) {
            val note = session.inkKey
            val pageId = page.id
            BrushMixer(
                color, width, taperLen, ptDp,
                // Only the Paintbrush's paint is picked up; the other pens are painted over (item 618).
                PaintUnder(scale, widthPx, max(1, ceil(look.height * scale).toInt())) { l, t, w, h, out ->
                    InkPages.readPaint(note, pageId, l, t, w, h, out, scale)
                },
            )
        } else null
        // Paint mixing for the Textured brush (item 610): it picks up the colors already on the
        // page the same way, read from the page's own picture, with its own mixer.
        val texturedUnder = if (textured && settings.paintMixing) {
            val note = session.inkKey
            val pageId = page.id
            // Only the Paintbrush's paint is picked up; the other pens are painted over (item 617).
            PaintUnder(scale, widthPx, max(1, ceil(look.height * scale).toInt())) { l, t, w, h, out ->
                InkPages.readPaint(note, pageId, l, t, w, h, out, scale)
            }
        } else null
        // The free stroke's mixer, and the straightened line's newest one.
        val freeMixer = texturedUnder?.let { TexturedMixer.live(color, width, ptDp, it) }
        var texturedMixer: TexturedMixer? = null
        // The Textured brush's stamps, laid as the points come in; a new one for every stroke.
        val stamper = if (textured) TexturedLayout(width, ptDp, floatArrayOf(0f, 0f, look.width, look.height), freeMixer) else null
        val texturedReach = if (textured) TexturedInk.reach(width, ptDp) else 0f
        val start = toPage(down.position)
        var xs = FloatArray(256)
        var ys = FloatArray(256)
        // The Fountain only: each point's pressure, how far along the stroke it is, and half its
        // ink's width.
        var ps = if (usesPressure) FloatArray(256) else null
        var ls = if (tapers || pencil) FloatArray(256) else null
        // The Pencil only: each point's tilt and lean in degrees, as the note file keeps them (in
        // tenths of a degree), the eased readings they come from, and the steepest tilt so far.
        var tls = if (tilting) FloatArray(256) else null
        var lns = if (tilting) FloatArray(256) else null
        var tiltNow = 0f
        var leanNow = 0f
        var tiltTop = 0f
        // The Pencil only: what the update before was drawn with. When either changes, the whole
        // stroke is painted again ([PencilInk]: how much a second pass fills, and how the line is
        // laid), bit by bit behind the pen ([LiveLine.restyle]).
        var shownStep = 0
        var shownTilted = false
        // The Pencil only: how far back from the end shown before the ink can still change, in
        // points: the direction of travel at a point looks 3 filled-in points each way; the thin
        // tapered style's end taper; with pressure, the eased-off tip and the pressure easing.
        val pencilBack = if (pencil) {
            val wDp = width / ptDp
            (14f + (if (pencilStyle == BallpointLine.TAPERED) max(10f, wDp * 3f) else 0f) +
                (if (usesPressure) max(10f, wDp * 4f) + 80f else 0f)) * ptDp
        } else 0f
        var hs = if (tapers || calligraphy) FloatArray(256) else null
        // Calligraphy only: how many points the update before had.
        var shownCount = 0
        // The dashed and dotted Ballpoint only: how far along the line each piece of it starts
        // (piece i runs up to point i; pieces up to [dashKnown] are worked out).
        var das = if (dashed) FloatArray(257) else null
        var dashKnown = 1
        val dashPiece = FloatArray(6)
        var n = 0
        fun push(x: Float, y: Float, pressure: Float, angle: FloatArray? = null) {
            if (n == xs.size) {
                tls = tls?.copyOf(n * 2)
                lns = lns?.copyOf(n * 2)
                // New arrays; the old ones stay with the updates that still use them.
                xs = xs.copyOf(n * 2)
                ys = ys.copyOf(n * 2)
                ps = ps?.copyOf(n * 2)
                ls = ls?.copyOf(n * 2)
                hs = hs?.copyOf(n * 2)
                das = das?.copyOf(n * 2 + 1)
            }
            xs[n] = asSaved(x)
            ys[n] = asSaved(y)
            ps?.let { it[n] = pressureOf(pressure) }
            ls?.let { it[n] = if (n == 0) 0f else it[n - 1] + hypot(xs[n] - xs[n - 1], ys[n] - ys[n - 1]) }
            val tl = tls
            val ln = lns
            if (tl != null && ln != null) {
                if (n == 0) {
                    tiltNow = angle?.get(0) ?: 0f
                    leanNow = angle?.get(1) ?: 0f
                } else if (angle != null) {
                    tiltNow = tiltNow * 0.7f + angle[0] * 0.3f
                    val d = angle[1] - leanNow
                    leanNow += atan2(sin(d), cos(d)) * 0.3f
                }
                tl[n] = (tiltNow.coerceIn(0f, 90f) * 10f).roundToInt() / 10f
                val deg = Math.toDegrees(leanNow.toDouble()).toFloat()
                ln[n] = ((((deg * 10f).roundToInt() % 3600) + 3600) % 3600) / 10f
                tiltTop = max(tiltTop, tl[n])
            }
            n++
        }
        push(start.x, start.y, down.pressure, if (tilting) penAngle(currentEvent, -1) else null)
        var tip = start
        // How long the stroke was at the update before; the ink within the taper of that end
        // changes with every update.
        var shownLength = 0f

        // [last]: the pen has lifted (only the Smooth brush with Paint mixing on looks at it).
        fun line(last: Boolean = false): LiveLine {
            if (pencil && straightOn) {
                val (ex, ey) = straightEnd(start.x, start.y, tip.x, tip.y, look.width, look.height)
                val (lx, ly) = straightPoints(start.x, start.y, ex, ey, ptPerDp)
                for (i in lx.indices) {
                    lx[i] = asSaved(lx[i])
                    ly[i] = asSaved(ly[i])
                }
                // A straightened Pencil line records no pressure.
                val st = PencilStroke(color, width, lx, ly, lx.size, null, pencilStyle, null, null, tiltStart, null, tiltLevel, under)
                return LiveLine(
                    color, width, lx, ly, lx.size, true, scale, left, top, pageWidthPx, pageHPx,
                    ptPerDp = ptDp, pencil = st, reach = PencilInk.reach(st, ptDp),
                )
            }
            val pl = ls
            if (pencil && pl != null) {
                val st = PencilStroke(color, width, xs, ys, n, ps, pencilStyle, tls, lns, tiltStart, null, tiltLevel, under)
                // Only the ink near the end shown before, and the new points, can have changed.
                val total = pl[n - 1]
                var from = n - 1
                while (from > 0 && pl[from] >= shownLength - pencilBack) from--
                shownLength = total
                val top0 = if (tls != null) tiltTop else 0f
                val step = PencilInk.tiltStep(top0, tiltStart)
                val tilted = tls != null && PencilInk.anyTilt(top0, tiltStart)
                // The whole stroke's look changed: the layer paints the part before the pen again
                // bit by bit, behind the pen, never all at once (the designer: it froze).
                val restyle = step != shownStep || tilted != shownTilted
                shownStep = step
                shownTilted = tilted
                return LiveLine(
                    color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx,
                    changedFrom = from, ptPerDp = ptDp, pencil = st,
                    reach = PencilInk.reach(st, ptDp), restyle = restyle,
                    tail = pencilBack,
                )
            }
            if (straightOn) {
                val (ex, ey) = straightEnd(start.x, start.y, tip.x, tip.y, look.width, look.height)
                val (lx, ly) = straightPoints(start.x, start.y, ex, ey, ptPerDp)
                for (i in lx.indices) {
                    lx[i] = asSaved(lx[i])
                    ly[i] = asSaved(ly[i])
                }
                if (textured) {
                    // The Textured brush: the whole straight line's stamps, laid anew each time, with
                    // a clean brush each time when Paint mixing is on.
                    texturedMixer = texturedUnder?.let { TexturedMixer.live(color, width, ptDp, it) }
                    return LiveLine(
                        color, width, lx, ly, lx.size, true, scale, left, top, pageWidthPx, pageHPx,
                        ptPerDp = ptDp, reach = texturedReach, veil = true,
                        textured = TexturedLayout(width, ptDp, TexturedInk.areaOf(lx, ly, lx.size, width, ptDp), texturedMixer)
                            .update(lx, ly, lx.size),
                    )
                }
                // A straightened tapered line tapers at both ends and records no pressure.
                if (brush) {
                    // The Smooth brush: its own widths, tapering at both ends by its Taper step.
                    val bh = FloatArray(lx.size).also { BrushInk.halves(lx, ly, lx.size, width, taperLen, 0, it) }
                    // Paint mixing on a straightened line: plain while the pen drags it, and what
                    // it picks up where it lies is worked out once, when the pen lifts (as the
                    // straightened Pencil line is; the designer).
                    val mixed = if (last) mixer?.whole(lx, ly, bh, lx.size) else null
                    return LiveLine(color, width, lx, ly, lx.size, true, scale, left, top, pageWidthPx, pageHPx, bh, 0, veil = true, mix = mixed)
                }
                val lh = if (tapers) {
                    FloatArray(lx.size).also { FountainInk.halves(lx, ly, lx.size, null, fullWidth, taperLen, 0, it) }
                } else null
                if (calligraphy) {
                    val nh = FloatArray(lx.size) { CalligraphyInk.halfAt(width, -1f) }
                    return LiveLine(color, width, lx, ly, lx.size, true, scale, left, top, pageWidthPx, pageHPx, nh, 0, null, 0, ptDp, true, nibLeft = nibLeft)
                }
                // A straightened dashed line: its pieces' distances, worked out for this line.
                val la = if (dashed) FloatArray(lx.size + 1).also {
                    for (i in 1 until lx.size - 1) {
                        BallpointLine.piece(lx, ly, lx.size, i, dashPiece)
                        it[i + 1] = BallpointLine.walk(dashPiece, it[i], null)
                    }
                } else null
                return LiveLine(
                    color, width, lx, ly, lx.size, true, scale, left, top, pageWidthPx, pageHPx, lh, 0, la, lineStyle, ptDp,
                    veil = seeThroughTip, flat = flatTip,
                )
            }
            val d = das
            if (d != null) {
                // A piece is settled once the point after its own exists; only then is the start
                // of the next piece known.
                while (dashKnown < n - 1) {
                    BallpointLine.piece(xs, ys, n, dashKnown, dashPiece)
                    d[dashKnown + 1] = BallpointLine.walk(dashPiece, d[dashKnown], null)
                    dashKnown++
                }
                return LiveLine(color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx, null, 0, d, lineStyle, ptDp)
            }
            val h = hs
            if (calligraphy && h != null) {
                // Only the last point of the update before (a pen held still can press harder)
                // and the new points change; the rest of the stroke is settled.
                val from = max(0, shownCount - 1)
                val p = ps
                for (i in from until n) h[i] = CalligraphyInk.halfAt(width, if (p != null) p[i] else -1f)
                shownCount = n
                return LiveLine(color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx, h, from, null, 0, ptDp, true, nibLeft = nibLeft)
            }
            if (stamper != null) {
                // The Textured brush: only the stamps after the last settled pen reading change.
                val stamps = stamper.update(xs, ys, n)
                return LiveLine(
                    color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx,
                    changedFrom = stamper.changedFrom, ptPerDp = ptDp, reach = texturedReach, veil = true,
                    textured = stamps,
                )
            }
            val l = ls
            if (l == null || h == null) {
                return LiveLine(
                    color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx,
                    veil = seeThroughTip, flat = flatTip,
                )
            }
            if (brush) {
                // The Smooth brush: as the Fountain below, but while the stroke is shorter than
                // both its tapers, its start changes too, so all of it is worked out again.
                val total = l[n - 1]
                var from = n - 1
                if (shownLength < taperLen * 2f) {
                    from = 0
                } else {
                    while (from > 0 && l[from] >= shownLength - taperLen) from--
                }
                for (i in from until n) h[i] = BrushInk.halfAt(l[i], total, taperLen, width)
                shownLength = total
                if (mixer != null) {
                    // Paint mixing: the colors picked up so far. They can change a little farther
                    // back than the ink's shape does, so the update is drawn from there.
                    val mixed = mixer.update(xs, ys, l, h, n, last)
                    val mixFrom = min(from, max(0, mixer.changedFrom - 1))
                    return LiveLine(color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx, h, mixFrom, veil = true, mix = mixed)
                }
                return LiveLine(color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx, h, from, veil = true)
            }
            // The Fountain: only the points within the taper of the end shown before, and the new
            // ones, get their widths worked out again; the rest of the stroke is settled.
            val total = l[n - 1]
            var from = n - 1
            while (from > 0 && l[from] >= shownLength - taperLen) from--
            val p = ps
            for (i in from until n) h[i] = FountainInk.halfAt(l[i], total, taperLen, fullWidth, if (p != null) p[i] else -1f)
            shownLength = total
            return LiveLine(color, width, xs, ys, n, false, scale, left, top, pageWidthPx, pageHPx, h, from)
        }

        fun add(p: Offset, pressure: Float, angle: FloatArray? = null) {
            val q = toPage(p)
            tip = q
            if (hypot(q.x - xs[n - 1], q.y - ys[n - 1]) >= minGap) {
                push(q.x, q.y, pressure, angle)
            } else {
                // The pen pressed harder or lighter without moving on: the last point takes the
                // newest pressure, as on the pen test page.
                ps?.let { it[n - 1] = pressureOf(pressure) }
            }
        }

        var kept = false
        fun keep(l: LiveLine) {
            val stroke = toStroke(
                l, penId, color, width, if (l.straight) null else ps,
                if (pencil) pencilStyle else if (textured) TexturedInk.STYLE else lineStyle,
                if (l.straight) null else tls, if (l.straight) null else lns, tiltStart,
                if (pencil) tiltLevel else 0f, under,
                brushTaper = brushTaper, paintMixing = (brush || textured) && settings.paintMixing,
                inkReach = texturedReach,
                mixer = mixer,
                texturedMixer = if (l.straight) texturedMixer else freeMixer,
                leftHand = nibLeft,
            )
            val item = Item.newBuilder().setId(NoteFormat.newItemId()).setStroke(stroke).build()
            val index = InkPages.addStroke(session, page.id, look, widthPx, item, live::beforePage) { live.pageHasIt() }
            kept = index >= 0
            // One Undo step (item 27).
            if (kept) InkHistory.of(session).added(page.id, index, item)
        }

        live.begin()
        // Finished Pencil strokes stay off their pages' pictures while this stroke is written.
        InkPages.writing(true)
        live.show(line())

        var twoFingers = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                if (finger && event.changes.count { it.pressed } > 1) {
                    // A second finger (items 80.5, 113.4): the stroke so far stays on the page,
                    // unless both fingers landed together to scroll.
                    if (change != null) {
                        for (h in change.historical) add(h.position, change.pressure)
                        add(change.position, change.pressure)
                    }
                    event.changes.forEach { it.consume() }
                    val time = event.changes.maxOf { it.uptimeMillis } - down.uptimeMillis
                    val l = line(last = true)
                    var reach = 0f
                    for (i in 1 until l.n) reach = max(reach, hypot(l.xs[i] - l.xs[0], l.ys[i] - l.ys[0]))
                    val together = time < 150 && reach * scale < viewConfiguration.touchSlop
                    if (!together) {
                        live.show(l, last = true)
                        keep(l)
                    }
                    twoFingers = true
                    break
                }
                if (pen) event.changes.forEach { it.consume() } else change?.consume()
                if (change == null) break
                // Android's in-between samples keep their own pressure.
                val past = if (pen && usesPressure) pastPressures(event, change) else null
                // The Pencil's tilt: Android's in-between samples keep their own, when they match up.
                val angleNow = if (tilting) penAngle(event, -1) else null
                val matched = tilting && event.motionEvent?.historySize == change.historical.size
                for ((k, h) in change.historical.withIndex()) {
                    add(h.position, past?.get(k) ?: change.pressure, if (matched) penAngle(event, k) else angleNow)
                }
                // The pen's lift point lands a little off from where the tip was; it is left out
                // (item 113.2). A finger keeps it.
                if (!(pen && !change.pressed)) add(change.position, change.pressure, angleNow)
                val l = line(last = !change.pressed)
                // When the pen has lifted, this is the stroke as it will stay on its page.
                live.show(l, last = !change.pressed)
                if (!change.pressed) {
                    keep(l)
                    break
                }
            }
        } finally {
            live.end(kept)
            InkPages.writing(false)
        }
        if (!twoFingers) return@awaitEachGesture

        // The rest of this touch: fingers never draw, and the page moves only with two fingers,
        // once they pass touch slop. Every touch is used here, so the list never scrolls on its own.
        val tracker = VelocityTracker()
        var y = 0f
        var moved = 0f
        var scrolling = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val held = event.changes.filter { it.pressed && it.previousPressed }
            val pressed = event.changes.count { it.pressed }
            event.changes.forEach { it.consume() }
            if (pressed < 2 || locked.value) {
                if (scrolling && twoFingersMove) {
                    val v = tracker.calculateVelocity().y
                    flingJob = scope.launch { listState.scroll { with(fling) { performFling(-v) } } }
                }
                scrolling = false
                moved = 0f
                y = 0f
                tracker.resetTracking()
                if (pressed == 0) break
                continue
            }
            if (held.size < 2) continue
            val dy = held.map { it.position.y - it.previousPosition.y }.average().toFloat()
            y += dy
            tracker.addPosition(event.changes.maxOf { it.uptimeMillis }, Offset(0f, y))
            if (!scrolling) {
                moved += dy
                if (abs(moved) > viewConfiguration.touchSlop) {
                    scrolling = true
                    flingJob?.cancel()
                }
                continue
            }
            if (twoFingersMove) listState.dispatchRawDelta(-dy)
        }
    }
}

/** The whole touch is used up and does nothing. */
private suspend fun AwaitPointerEventScope.swallow(down: PointerInputChange) {
    down.consume()
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

/**
 * The stroke as the page file keeps it (Appendix B section 5, stroke rules 1 to 4): points in
 * hundredths of a point, each a change from the point before; the box around it, width included.
 * The Ballpoint records no pressure (item 19) and keeps its line style; the Fountain records
 * [pressure], one for each point in steps of 1 / 4095, only with "Pressure changes width" on.
 */
private fun toStroke(
    l: LiveLine, tool: String, color: Int, width: Float, pressure: FloatArray?, lineStyle: Int,
    tilt: FloatArray? = null, lean: FloatArray? = null, tiltStart: Float = 0f, tiltLevel: Float = 0f,
    under: UnderField? = null,
    /** The Smooth Paintbrush: its Taper step (0 for every other pen) and whether Paint mixing was on. */
    brushTaper: Int = 0,
    paintMixing: Boolean = false,
    /** The Smooth Paintbrush with Paint mixing on: what the brush picked up (item 18.3.4). */
    mixer: BrushMixer? = null,
    /** Calligraphy: drawn with the left hand nib (item 18.1). */
    leftHand: Boolean = false,
    /** The Textured Paintbrush: how far its ink reaches past its points (0 for every other pen). */
    inkReach: Float = 0f,
    /** The Textured Paintbrush with Paint mixing on: what the brush picked up (item 610). */
    texturedMixer: TexturedMixer? = null,
): Stroke {
    fun round2(v: Float) = (v * 100f).roundToInt() / 100f
    val b = Stroke.newBuilder()
        .setTool(tool)
        .setColor(color)
        .setWidth(round2(width))
        .setStraightened(l.straight)
    // The Ballpoint's line style; solid is left unset (Appendix B section 5).
    if (lineStyle != 0) b.setStyleValue(lineStyle)
    if (brushTaper > 0) b.setTaper(brushTaper)
    if (paintMixing) b.setPaintMixing(true)
    if (leftHand) b.setLeftHand(true)
    // The colors it picked up are kept with the stroke; nothing when it picked up none.
    if (paintMixing) mixer?.write(b)
    if (paintMixing) texturedMixer?.write(b)
    var lastX = 0
    var lastY = 0
    var x0 = Float.MAX_VALUE
    var y0 = Float.MAX_VALUE
    var x1 = -Float.MAX_VALUE
    var y1 = -Float.MAX_VALUE
    for (i in 0 until l.n) {
        val x = (l.xs[i] * 100f).roundToInt()
        val y = (l.ys[i] * 100f).roundToInt()
        b.addDx(x - lastX)
        b.addDy(y - lastY)
        lastX = x
        lastY = y
        x0 = min(x0, l.xs[i])
        y0 = min(y0, l.ys[i])
        x1 = max(x1, l.xs[i])
        y1 = max(y1, l.ys[i])
    }
    if (pressure != null) for (i in 0 until l.n) b.addPressure((pressure[i] * 4095f).roundToInt().coerceIn(0, 4095))
    // The Pencil's tilt and lean, in tenths of a degree, and the "Tilt starts at" angle the
    // stroke was drawn with (Appendix B section 13 rule 4).
    if (tilt != null && lean != null) {
        for (i in 0 until l.n) {
            b.addTilt((tilt[i] * 10f).roundToInt().coerceIn(0, 900))
            b.addLean((lean[i] * 10f).roundToInt().coerceIn(0, 3599))
        }
        b.setTiltStart(tiltStart)
    } else if (tiltLevel > 0f) {
        // The Pencil's Tilt slider (the designer): one amount for the whole stroke.
        b.setTiltLevel(tiltLevel)
    }
    val pad = if (inkReach > 0f) inkReach else width / 2f
    b.setBounds(
        PbRect.newBuilder()
            .setX(round2(x0 - pad))
            .setY(round2(y0 - pad))
            .setW(round2(x1 - x0 + pad * 2f))
            .setH(round2(y1 - y0 + pad * 2f))
            .build(),
    )
    // The Pencil: what was under the stroke when it was drawn is kept with it (the designer),
    // for everywhere its ink can be: along its line, as far out as its texture's box is padded.
    if (under != null && l.n > 0) {
        val reach = PencilInk.boxPad(width, InkShapes.ptPerDp)
        under.bake(x0 - reach, y0 - reach, x1 + reach, y1 + reach, l.xs, l.ys, l.n, reach)?.write(b)
    }
    return b.build()
}

/**
 * The pen's tilt for the Pencil (item 18.5): how far it leans from straight up in degrees
 * (0 upright, 90 flat on the screen) and which way it leans in radians (0 toward the right,
 * growing clockwise, as on the pen test page). [past] picks one of the in-between samples, or -1
 * for the newest. Null when Android gives no reading. Android reports which way the tip points,
 * so the lean is a quarter turn on from it (the Pencil's width only uses the lean's line, not
 * which end is which). The old engine's reading (commit cb94fde), unchanged.
 */
private fun penAngle(event: PointerEvent, past: Int): FloatArray? {
    val me = event.motionEvent ?: return null
    val index = (0 until me.pointerCount).firstOrNull { me.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS } ?: return null
    val tilt: Float
    val points: Float
    if (past >= 0 && past < me.historySize) {
        tilt = me.getHistoricalAxisValue(MotionEvent.AXIS_TILT, index, past)
        points = me.getHistoricalOrientation(index, past)
    } else {
        tilt = me.getAxisValue(MotionEvent.AXIS_TILT, index)
        points = me.getOrientation(index)
    }
    return floatArrayOf(Math.toDegrees(tilt.toDouble()).toFloat(), points + (Math.PI / 2).toFloat())
}

/**
 * Straighten lines (item 20): where the line ends for a pen tip at ([x], [y]), in page points. The
 * start stays where the pen came down; near level or upright only the angle locks, in a catch zone
 * of 10 - 9.5 x (length / page width, or page height for upright) degrees. The old engine's
 * Straighten, unchanged.
 */
private fun straightEnd(sx: Float, sy: Float, x: Float, y: Float, pageW: Float, pageH: Float): Pair<Float, Float> {
    val dx = x - sx
    val dy = y - sy
    val length = hypot(dx, dy)
    if (length == 0f) return x to y
    val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    val offLevel = min(abs(deg), 180f - abs(deg))
    val offUpright = abs(90f - abs(deg))
    val levelZone = 10f - 9.5f * (length / pageW).coerceAtMost(1f)
    val uprightZone = 10f - 9.5f * (length / pageH).coerceAtMost(1f)
    return when {
        offLevel < levelZone -> (sx + if (dx >= 0) length else -length) to sy
        offUpright < uprightZone -> sx to (sy + if (dy >= 0) length else -length)
        else -> x to y
    }
}

/** The straight line as points every [step] points. What is drawn while the pen moves is what is kept. */
private fun straightPoints(sx: Float, sy: Float, ex: Float, ey: Float, step: Float): Pair<FloatArray, FloatArray> {
    val length = hypot(ex - sx, ey - sy)
    val n = max(1, ceil(length / step).toInt())
    val xs = FloatArray(n + 1)
    val ys = FloatArray(n + 1)
    val a = atan2(ey - sy, ex - sx)
    val c = cos(a)
    val sn = sin(a)
    for (i in 0..n) {
        val d = length * i / n
        xs[i] = sx + c * d
        ys[i] = sy + sn * d
    }
    return xs to ys
}

/**
 * The pen's pressure at each of [change]'s in-between samples (the ones Android gathers between
 * screen updates), or null when they cannot be matched up; the newest pressure is used then.
 */
private fun pastPressures(event: PointerEvent, change: PointerInputChange): FloatArray? {
    val me = event.motionEvent ?: return null
    if (me.historySize != change.historical.size || me.historySize == 0) return null
    val index = (0 until me.pointerCount).firstOrNull { me.getToolType(it) == MotionEvent.TOOL_TYPE_STYLUS } ?: return null
    return FloatArray(me.historySize) { me.getHistoricalPressure(index, it) }
}

/**
 * Whether the pen's side button is held (item 16). Android reports it as the stylus button; some
 * pens report it as the secondary button.
 */
private fun sideButtonDown(event: PointerEvent): Boolean {
    val state = event.motionEvent?.buttonState ?: return false
    return state and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY or MotionEvent.BUTTON_SECONDARY) != 0
}
