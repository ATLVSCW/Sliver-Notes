package com.atlvscw.slivernotes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.PixelCopy
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import com.atlvscw.slivernotes.note.BallpointLine
import com.atlvscw.slivernotes.note.CalligraphyInk
import com.atlvscw.slivernotes.note.BrushMix
import com.atlvscw.slivernotes.note.FountainInk
import com.atlvscw.slivernotes.note.LiveMix
import com.atlvscw.slivernotes.note.PencilInk
import com.atlvscw.slivernotes.note.PencilStroke
import com.atlvscw.slivernotes.note.PencilTexture
import com.atlvscw.slivernotes.note.TexturedStamps
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The stroke being drawn (master Appendix B section 9, Drawing rule 5).
 * It is shown on its own front layer, Android's front buffered rendering (androidx graphics-core),
 * which puts it on the screen without waiting for the next frame. No point is ever guessed ahead
 * of the pen (item 21).
 *
 * Only the box where the stroke changed is drawn again on each update (its last few points); the
 * rest of it stays on the layer as it was painted. When the pen lifts, the stroke stays on this
 * layer until its page's picture has it, and a few frames after that the layer is cleared, so
 * nothing changes on the screen at the hand over (item 113.5).
 *
 * The Ballpoint (all four line styles), the Fountain and Calligraphy, for now. Calligraphy's ink
 * is the same outline as its kept shape ([CalligraphyInk]). The solid Ballpoint's line is the
 * same one its kept shape is made from ([com.atlvscw.slivernotes.note.InkShapes]): a curve through
 * each point to the middle of the next two, round ends and corners; the dashed and dotted styles
 * lay their dashes along that line ([BallpointLine]). The Fountain's ink and the thin tapered
 * Ballpoint's are the same outline as their kept shapes ([FountainInk]). The Pencil's ink is its
 * texture, worked out pixel by pixel with the same sums as its kept texture ([PencilInk]), only in
 * the box that changed. Main thread only, except where it says.
 */
class LiveInk {
    internal var front: FrontInk? = null

    /** Used when the front layer could not start: the stroke is drawn by [LiveInkFallback]. */
    internal var fallback: LiveFrame? = null
    internal var tick by mutableIntStateOf(0)

    private fun layer(): FrontInk? = front?.takeIf { it.ready }

    /**
     * The zoom. The layer is as big as the pages' area on the screen and is
     * never stretched. The pen's code still gives every stroke in the pages' own 100% measures;
     * the layer turns its canvas by the zoom ([zoom], 1 is 100%) and moves it to where the pages'
     * left edge is on the screen ([shiftX], in screen pixels), the very same way the pages
     * themselves are shown. So the outline pens are drawn at the zoom's own sharpness, the same
     * as on the page's sharp picture. The Pencil's texture is drawn as at 100% onto one picture
     * of the layer and that picture is shown bigger and smoothed, the same as on the page
     * ([FrontInk.drawSoft]).
     */
    private var zoom = 1f
    private var shiftX = 0f

    /** Horizontal scroll (item 93): where the pages' top edge is on the screen; 0 in Vertical. */
    private var shiftY = 0f

    fun space(zoom: Float, shiftX: Float, shiftY: Float = 0f) {
        this.zoom = zoom
        this.shiftX = shiftX
        this.shiftY = shiftY
        front?.let {
            it.spaceZoom = zoom
            it.spaceLeft = shiftX
            it.spaceTop = shiftY
        }
    }

    /** A stroke starts. */
    fun begin() {
        layer()?.begin()
    }

    /** The layer for the Laser pointer's marks ([LaserFront]), told the zoom and place as for a pen's stroke. */
    internal fun laserFront(): FrontInk? = layer()?.also {
        it.spaceZoom = zoom
        it.spaceLeft = shiftX
        it.spaceTop = shiftY
    }

    /** The stroke as it is now: [n] points of [xs] and [ys] in page points, [straight] for Straighten lines. */
    fun show(line: LiveLine, last: Boolean = false) {
        val f = layer()
        if (f != null) {
            f.spaceZoom = zoom
            f.spaceLeft = shiftX
            f.spaceTop = shiftY
            f.show(line, last)
            return
        }
        fallback = line.frame(clearAll = false)
        tick++
    }

    /**
     * The stroke ended. [kept] when it went on its page; [pageHasIt] is then called once the page
     * shows it.
     */
    fun end(kept: Boolean) {
        front?.end(kept)
        if (!kept) clearFallback()
    }

    /**
     * Finished strokes are about to go on their page: [then] puts them there. It runs on the main
     * thread, a moment later when the layer takes its photo of the page first ([FrontInk.beforePage]).
     */
    fun beforePage(then: () -> Unit) {
        val f = layer()
        if (f != null) f.beforePage(then) else then()
    }

    /** The page now shows the kept stroke. */
    fun pageHasIt() {
        front?.pageHasIt()
        clearFallback()
    }

    /** The pages scrolled. */
    fun pagesMoved() {
        front?.pagesMoved()
    }

    private fun clearFallback() {
        if (fallback == null) return
        fallback = null
        tick++
    }
}

/** The live stroke's points and where its page is, handed to [LiveInk.show]. */
class LiveLine(
    val color: Int,
    /** In points. */
    val width: Float,
    val xs: FloatArray,
    val ys: FloatArray,
    val n: Int,
    val straight: Boolean,
    /** Pixels per point. */
    val scale: Float,
    /** The page on the screen, in pixels. */
    val left: Float,
    val top: Float,
    val pageW: Float,
    val pageH: Float,
    /**
     * The Fountain only: half the ink's width at each point, in points
     * ([com.atlvscw.slivernotes.note.FountainInk]). Null for the Ballpoint's even line.
     */
    val halves: FloatArray? = null,
    /**
     * With [halves]: the first point whose ink changed since the update before. The Fountain's
     * end taper moves with the pen, so more than the last two points change.
     */
    val changedFrom: Int = 0,
    /**
     * The Ballpoint's dashed and dotted styles only: for each piece of the line (1 to n - 1), how
     * far along the line it starts, in points ([com.atlvscw.slivernotes.note.BallpointLine]).
     * Null for every other ink.
     */
    val dashArcs: FloatArray? = null,
    /** With [dashArcs]: the line style (dashed or dotted) and how many points a dp is. */
    val dashStyle: Int = 0,
    val ptPerDp: Float = 1f,
    /**
     * Calligraphy: [halves] is half the nib's length at each point
     * ([com.atlvscw.slivernotes.note.CalligraphyInk]), and [ptPerDp] is set.
     */
    val nib: Boolean = false,
    /**
     * The Pencil: the stroke's numbers so far ([PencilInk] draws from them); [changedFrom] is the
     * first point whose ink changed since the update before, and [ptPerDp] is set.
     */
    val pencil: PencilStroke? = null,
    /** The Pencil: how far its ink can reach past its points, in points. */
    val reach: Float = 0f,
    /**
     * The Pencil: the look of the whole stroke changed with this update (its steepest lean reached
     * a new step). The part already on the layer is painted again bit by bit, behind the pen
     * ([FrontInk]), never all at once.
     */
    val restyle: Boolean = false,
    /** The Pencil: how far back from its end the stroke's ink can still change, in points. */
    val tail: Float = 0f,
    /**
     * The Smooth Paintbrush (the designer, Build 135: a flash at the end of every see-through
     * stroke when the pen lifts): handed over to its page the way the Pencil is ([FrontInk.pageHasIt]).
     */
    val veil: Boolean = false,
    /**
     * The Smooth Paintbrush with Paint mixing on (item 18.3.4; the designer): the colors the
     * brush has picked up so far, laid inside the ink in place of its one even color. Null while
     * it has picked up none, and for every other pen.
     */
    val mix: LiveMix? = null,
    /** The Highlighter tip (item 15): an even line with flat (square) ends. */
    val flat: Boolean = false,
    /** Calligraphy: the left hand nib (item 18.1). */
    val nibLeft: Boolean = false,
    /**
     * The Textured Paintbrush (item 18.3.2): the stroke's stamps so far
     * ([com.atlvscw.slivernotes.note.TexturedInk]); [changedFrom] is the first point whose ink
     * changed since the update before, and [reach] is how far its ink reaches past its points.
     */
    val textured: TexturedStamps? = null,
) {
    internal fun frame(clearAll: Boolean, dirty: FloatArray? = null, standIn: Boolean = false) = LiveFrame(
        clearAll, color, width, xs, ys, n, scale, left, top, pageW, pageH,
        dirty ?: floatArrayOf(left, top, left + pageW, top + pageH),
        halves, dashArcs, dashStyle, ptPerDp, nib, pencil,
        if (restyle && pencil != null && n > 0) pixelBox(0) else null,
        reach * scale + 2f,
        tail * scale,
        standIn = standIn,
        mix = mix,
        flat = flat,
        nibLeft = nibLeft,
        textured = textured,
        // Only the Smooth Paintbrush is handed over this way with widths of its own.
        brush = veil && halves != null && !nib && textured == null,
    )

    /** The box in screen pixels around points [from] to n, padded by the ink and a pixel. */
    internal fun pixelBox(from: Int): FloatArray {
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in from until n) {
            x0 = min(x0, xs[i])
            y0 = min(y0, ys[i])
            x1 = max(x1, xs[i])
            y1 = max(y1, ys[i])
        }
        val pad = if (pencil != null || textured != null) reach * scale + 2f else width * (if (flat) 0.72f else 0.65f) * scale + 2f
        return floatArrayOf(
            floor(left + x0 * scale - pad),
            floor(top + y0 * scale - pad),
            ceil(left + x1 * scale + pad),
            ceil(top + y1 * scale + pad),
        )
    }
}

/** A ready picture the chip was asked for ([FrontInk.chipReady]): null when it could not make it. */
internal class ReadyMade(val picture: Bitmap?, val zoom: Float, val x: Int, val y: Int)

/** A photo of the page as it was before its newest strokes ([FrontInk.beforePage]), and its place on the layer. */
internal class PagePhoto(val picture: Bitmap, val x: Int, val y: Int)

/** One update of the live stroke. */
internal class LiveFrame(
    /** Clear the whole layer first. */
    val clearAll: Boolean,
    val color: Int,
    val width: Float,
    val xs: FloatArray,
    val ys: FloatArray,
    val n: Int,
    val scale: Float,
    val left: Float,
    val top: Float,
    val pageW: Float,
    val pageH: Float,
    /** The box to clear and draw again, in screen pixels (left, top, right, bottom). */
    val dirty: FloatArray,
    /** The Fountain and the thin tapered Ballpoint: half the ink's width at each point, in points. */
    val halves: FloatArray? = null,
    /** The dashed and dotted Ballpoint: how far along the line each piece starts. */
    val dashArcs: FloatArray? = null,
    val dashStyle: Int = 0,
    val ptPerDp: Float = 1f,
    /** Calligraphy: [halves] is half the nib's length at each point. */
    val nib: Boolean = false,
    /** The Pencil: the stroke's numbers so far. */
    val pencil: PencilStroke? = null,
    /**
     * The Pencil: the whole stroke's box in screen pixels when its look changed with this update;
     * all of it is to be painted again, bit by bit. Null otherwise.
     */
    val restyle: FloatArray? = null,
    /** The Pencil: how far its ink reaches past its points, in screen pixels. */
    val reachPx: Float = 0f,
    /** The Pencil: how far back from its end the stroke's ink can still change, in screen pixels. */
    val tailPx: Float = 0f,
    /** Nothing of its own to draw: it only lets the layer carry on painting a stroke again. */
    val pump: Boolean = false,
    /**
     * A straightened Pencil line while the pen is still dragging it: it may be shown with a ready
     * made strip of its texture ([FrontInk.drawStandIn]), not worked out for where it lies.
     */
    val standIn: Boolean = false,
    /** The Smooth Paintbrush with Paint mixing on: the colors it has picked up ([LiveLine.mix]). */
    val mix: LiveMix? = null,
    /** The Highlighter tip: flat (square) ends ([LiveLine.flat]). */
    val flat: Boolean = false,
    /** Calligraphy: the left hand nib ([LiveLine.nibLeft]). */
    val nibLeft: Boolean = false,
    /** The Textured Paintbrush: its stamps so far ([LiveLine.textured]); [reachPx] is set. */
    val textured: TexturedStamps? = null,
    /** The Smooth Paintbrush ([LivePainter.draw] lays its ink down without a layer, item 624). */
    val brush: Boolean = false,
) {
    /** Set by [FrontInk]: the update's number, and which stroke it belongs to. */
    var seq = 0
    var stroke = 0

    /** The Laser pointer's update, in place of a pen's ([LaserFront]); null for every pen. */
    var laser: LaserShot? = null

    /** Set by [FrontInk]: the zoom and the pages' left edge on the screen ([LiveInk.space]). */
    var zoom = 1f
    var shiftX = 0f
    var shiftY = 0f

    /**
     * Set by [FrontInk]: the finished strokes still on the layer, oldest first. They are drawn
     * again inside this update's box, under the stroke being written.
     */
    var under: List<LiveFrame> = emptyList()

    /** Set by [FrontInk]: the photo of the page to lay under the layer's ink, while there is one. */
    var photo: PagePhoto? = null

    /** Set by [FrontInk]: told, on the layer's own thread, once [photo] is drawn. */
    var photoDrawn: (() -> Unit)? = null

    /** A finished Pencil stroke still on the layer: its texture, kept once worked out ([LivePainter.drawKept]). */
    var kept: PencilTexture? = null

    /**
     * A finished Smooth Paintbrush stroke still on the layer: its ready picture, made once
     * ([FrontInk.layReady], item 625), the zoom it was made at and its top left in that zoom's
     * pixels. [readyOff]: it is too big for one, and is drawn as before. The layer's own thread only.
     */
    var ready: Bitmap? = null
    var readyZoom = 0f
    var readyX = 0
    var readyY = 0
    var readyOff = false

    /**
     * Its ready picture as the chip made it ([FrontInk.chipReady], item 652), until the layer
     * takes it; written by the thread that waits for the chip. [readyAsked] is the zoom the
     * chip was last asked for, and [readyChipOff] that the chip could not make one: the
     * picture is then made the old way. Those two: the layer's own thread only.
     */
    @Volatile
    var readyMade: ReadyMade? = null
    var readyAsked = 0f
    var readyChipOff = false

    private var box: FloatArray? = null

    /** The box around all of the stroke's ink, in screen pixels. */
    fun inkBox(): FloatArray {
        box?.let { return it }
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            x0 = min(x0, xs[i])
            y0 = min(y0, ys[i])
            x1 = max(x1, xs[i])
            y1 = max(y1, ys[i])
        }
        val pad = if (pencil != null || textured != null) reachPx else width * (if (flat) 0.72f else 0.65f) * scale + 2f
        return floatArrayOf(left + x0 * scale - pad, top + y0 * scale - pad, left + x1 * scale + pad, top + y1 * scale + pad).also { box = it }
    }

    /** The same stroke, with [box] as the part to clear and draw again. */
    fun boxed(box: FloatArray) = LiveFrame(
        false, color, width, xs, ys, n, scale, left, top, pageW, pageH, box,
        halves, dashArcs, dashStyle, ptPerDp, nib, pencil, null, reachPx, tailPx,
        mix = mix,
        flat = flat,
        nibLeft = nibLeft,
        textured = textured,
        brush = brush,
    )
}

/** The front buffered layer. Made by [LiveInkLayer]. */
internal class FrontInk private constructor(private val view: SurfaceView) {
    private val painter = LivePainter()

    // The Pencil's look changed for a whole stroke (the designer). Build 95 drew the whole stroke
    // again in one go, and a long tilted stroke froze for up to 1.2 s each time its steepest lean
    // reached a new step. Build 96 cut the stroke's box into tiles and painted them between the
    // pen's updates; the freezes went, but the pen waited for each tile, and on dark heavy shading
    // the ink trailed it by about a tenth of a second. Now the tiles are worked out by workers of
    // their own, each into a small picture, and this layer only pastes a finished picture in,
    // which is quick: the pen never waits for a tile.
    /** The tiles still to paint again, the nearest to the pen last. The layer's own thread only. */
    private val backlog = ArrayList<FloatArray>()
    /** Tiles the pen came near while they were worked out; they are tried again a little later. */
    private val retry = ArrayList<FloatArray>()
    private var retryAt = 0L
    private var backlogStroke = -1
    /** Goes up whenever the tiles start over; a picture from before is thrown away. */
    private var gen = 0
    /** How many tiles the workers hold now. */
    private var inWork = 0
    /** The newest update of the stroke the layer has drawn. The layer's own thread only. */
    private var latest: LiveFrame? = null
    /** The number of the newest update handed to the layer (main thread writes). */
    @Volatile private var submitted = 0
    /** The number of the newest update the layer has finished (its own thread writes). */
    @Volatile private var doneSeq = 0
    /** The number of the newest update that asked for a stroke to be painted again. */
    @Volatile private var restyleSeq = 0
    /** Tiles are still waiting to be painted again. */
    @Volatile private var backlogLeft = false
    /** The pen is on the screen (main thread writes). */
    @Volatile private var penDown = false

    /** A tile a worker finished: [picture] is null when it could not be worked out. */
    private class Done(val gen: Int, val box: FloatArray, val frame: LiveFrame, val picture: Bitmap?)

    private val done = ConcurrentLinkedQueue<Done>()

    /** The Pencil's sums are not safe to share between threads: each worker has its own. */
    private val workPainter = object : ThreadLocal<LivePainter>() {
        override fun initialValue() = LivePainter()
    }
    private val workers = Executors.newFixedThreadPool(IN_WORK) { r ->
        Thread(r, "pencil-repaint").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    /** Lays the page's photo behind what the layer shows ([beforePage]). */
    private val photoPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OVER) }

    /**
     * What the renderer is handed for one update (item 690). It keeps everything it was handed
     * until the layer is switched off, and the layer now stays on from stroke to stroke, so the
     * update itself is taken out once it is drawn and its pictures can be let go.
     */
    private class Handed(var frame: LiveFrame?)

    private val renderer = CanvasFrontBufferedRenderer(view, object : CanvasFrontBufferedRenderer.Callback<Handed> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Handed) {
            val frame = param.frame ?: return
            param.frame = null
            drawFront(canvas, frame)
            // Under the ink just drawn and all the ink already there, never over it.
            frame.photo?.let { canvas.drawBitmap(it.picture, it.x.toFloat(), it.y.toFloat(), photoPaint) }
            // The stroke being written goes on holding its newest update; the photo is not needed again,
            frame.photo = null
            // nor what lay under the strokes that now lie under this one.
            if (latest === frame) for (u in frame.under) u.under = emptyList()
            frame.photoDrawn?.invoke()
            frame.photoDrawn = null
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Handed>) {
            // The finished stroke is on its page's picture; this layer is only ever cleared.
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        }
    })

    @Volatile private var surfaceOk = view.holder.surface?.isValid == true

    val ready: Boolean get() = surfaceOk && renderer.isValid()

    private var drawing = false
    /** The layer shows something. */
    private var shown = false
    /** Kept strokes on the layer that their page does not show yet. */
    private var waiting = 0
    private var hideToken = 0
    private var clearNext = false
    private var prevN = 0
    private var prevStraight: FloatArray? = null

    private val main = Handler(Looper.getMainLooper())

    /** A Pencil stroke is on the layer. */
    private var pencilOn = false

    /** The whole layer is switched off (see [pageHasIt]); [veiledAt] is when that was asked for. */
    private var veiled = false
    private var veiledAt = 0L
    private var veilToken = 0
    private var unveilAfterFirst = false

    /** Every stroke on the layer since it was last cleared is a solid Smooth Paintbrush stroke ([keepOn]). */
    private var layerSolid = true
    /** Strokes handed to their page whose page's drawing the screen has not confirmed yet ([keepOn]). Main thread. */
    private var settling: List<LiveFrame> = emptyList()

    // The hand-over with the page's photo ([beforePage]). Main thread.
    /** The photo under the layer's ink, until the screen shows the strokes on their page. */
    private var photo: PagePhoto? = null
    /** What puts strokes on their page, for the hand-overs whose turn has not come, oldest first. */
    private val swaps = ArrayDeque<() -> Unit>()
    /** The same for the hand-over that waits for its photo now. */
    private var swapNow: (() -> Unit)? = null
    /** A hand-over is going on, from its photo to the screen's word. */
    private var swapping = false
    private var swapToken = 0
    /** [swapNow] runs: [pageHasIt] only counts the strokes; the hand-over does the rest. */
    private var counting = false

    /** The finished strokes still on the layer, oldest first: each one's last update. Main thread. */
    private var heldStrokes: List<LiveFrame> = emptyList()
    /** The newest update of the stroke being written. Main thread. */
    private var lastFrame: LiveFrame? = null

    /** Goes up with each stroke, so the layer never paints an old stroke's tiles over a new one. */
    private var strokeToken = 0
    private var seq = 0
    private var pumping = false

    /** The zoom and the pages' left edge on the screen, for the updates handed over from now on. Main thread. */
    var spaceZoom = 1f
    var spaceLeft = 0f
    var spaceTop = 0f

    /** Hands one update to the layer. Main thread. */
    private fun submit(frame: LiveFrame) {
        frame.seq = ++seq
        frame.stroke = strokeToken
        frame.zoom = spaceZoom
        frame.shiftX = spaceLeft
        frame.shiftY = spaceTop
        frame.under = if (settling.isEmpty()) heldStrokes else settling + heldStrokes
        frame.photo = photo
        if (frame.restyle != null) {
            restyleSeq = frame.seq
            backlogLeft = true
        }
        submitted = frame.seq
        renderer.renderFrontBufferedLayer(Handed(frame))
    }

    /** One update on the layer's own thread: the pen's ink, then finished tiles are pasted in. */
    private fun drawFront(canvas: Canvas, param: LiveFrame) {
        // The Laser pointer's marks: their own drawing, in the layer's own pixels (item 761).
        param.laser?.let {
            LaserFront.draw(canvas, it)
            doneSeq = param.seq
            return
        }
        // The Pencil while zoomed goes its own way ([drawSoft]); every other pen as before.
        if (param.zoom == 1f) {
            dropSoft()
        } else {
            val who = if (!param.pump) param else if (param.stroke == backlogStroke) latest else null
            if (who?.pencil != null) {
                // On a canvas the GPU draws, the GPU works the zoomed Pencil out too (item 564).
                if (drawZoomChip(canvas, param)) return
                if (drawSoft(canvas, param)) return
            } else if (param.clearAll) {
                soft?.eraseColor(0)
            }
        }
        // Everything below draws in the pages' own 100% measures; the canvas is turned by the
        // zoom and moved to the pages' left edge first ([LiveInk.space]).
        val count = canvas.save()
        if (param.zoom != 1f || param.shiftX != 0f || param.shiftY != 0f) {
            canvas.translate(param.shiftX, param.shiftY)
            canvas.scale(param.zoom, param.zoom)
        }
        try {
            drawFrontIn(canvas, param)
        } finally {
            canvas.restoreToCount(count)
        }
    }

    // ---- The Pencil while zoomed (the designer, Build 122) ----
    //
    // Build 122 drew the Pencil's texture through the canvas turned by the zoom, one small box
    // after another as the pen moved. The Pencil is texture, not an outline: each box ended
    // between pixels and left a faint line, the boxes showed around the pen, and each speck was
    // a small square. Now a Pencil stroke is drawn exactly as at 100%, box by box as always, onto
    // one picture of the layer at the 100% size ([soft]), and the changed part of that one
    // picture is shown bigger and smoothed (the designer: "smooth"). Every pixel on the screen comes from
    // the one whole picture, so no box has an edge of its own. The outline pens are not touched.

    /** The layer's Pencil ink at the 100% size, for the zoom and place below. The layer's own thread only. */
    private var soft: Bitmap? = null
    private var softCanvas: Canvas? = null
    private var softZoom = 1f
    private var softShift = 0f
    private var softShiftY = 0f
    private var softW = 0
    private var softH = 0
    /** Where the picture's top left corner is, in the pages' own 100% measures. */
    private var softLeft = 0
    private var softTop = 0
    /** An update is being drawn onto [soft] right now. */
    private var softNow = false
    /** What that update changed, in the pages' own 100% measures. */
    private val softBox = RectF()
    private var softAny = false
    private val softPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun dropSoft() {
        soft?.recycle()
        soft = null
        softCanvas = null
    }

    /** [box] of the layer was drawn again. Counts only while an update goes onto [soft]. */
    private fun touch(box: FloatArray) {
        if (!softNow || box[2] <= box[0] || box[3] <= box[1]) return
        if (softAny) softBox.union(box[0], box[1], box[2], box[3]) else softBox.set(box[0], box[1], box[2], box[3])
        softAny = true
    }

    /** The 100% picture for this zoom and place: as big as what the layer shows, and a little more. */
    private fun softFor(zoom: Float, shift: Float, w: Int, h: Int, shiftY: Float = 0f): Bitmap? {
        val now = soft
        if (now != null && softZoom == zoom && softShift == shift && softShiftY == shiftY && softW == w && softH == h) return now
        dropSoft()
        val left = floor(-shift / zoom).toInt() - 2
        val right = ceil((w - shift) / zoom).toInt() + 2
        val top = floor(-shiftY / zoom).toInt() - 2
        val bottom = ceil((h - shiftY) / zoom).toInt() + 2
        val bw = right - left
        val bh = bottom - top
        if (bw <= 0 || bh <= 0 || bw.toLong() * bh * 4L > SOFT_MAX_BYTES) return null
        return try {
            val made = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            soft = made
            softCanvas = Canvas(made).apply { translate(-left.toFloat(), -top.toFloat()) }
            softZoom = zoom
            softShift = shift
            softShiftY = shiftY
            softW = w
            softH = h
            softLeft = left
            softTop = top
            made
        } catch (e: Throwable) {
            Log.w("LiveInk", "no picture for the zoomed Pencil; drawn the old way", e)
            null
        }
    }

    /**
     * One update of a Pencil stroke while zoomed. False when it could not be done this way (no
     * memory for the picture); the update is then drawn as in Build 122.
     */
    private fun drawSoft(canvas: Canvas, param: LiveFrame): Boolean {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return false
        val picture = softFor(param.zoom, param.shiftX, w, h, param.shiftY) ?: return false
        val into = softCanvas ?: return false
        softAny = false
        softNow = true
        try {
            if (!param.pump) touch(param.dirty)
            // The very same steps as at 100%, onto the picture.
            drawFrontIn(into, param)
        } finally {
            softNow = false
        }
        if (!param.pump && param.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        if (!softAny) return true
        val z = param.zoom
        val sx = param.shiftX
        val sy = param.shiftY
        // The changed part on the screen, a little more of it, in whole pixels,
        val dl = max(0, floor(sx + (softBox.left - SOFT_PAD) * z).toInt())
        val dt = max(0, floor(sy + (softBox.top - SOFT_PAD) * z).toInt())
        val dr = min(w, ceil(sx + (softBox.right + SOFT_PAD) * z).toInt())
        val db = min(h, ceil(sy + (softBox.bottom + SOFT_PAD) * z).toInt())
        if (dr <= dl || db <= dt) return true
        // and the part of the picture under it, with one more pixel around for the smoothing.
        val bl = max(softLeft, floor((dl - sx) / z).toInt() - 1)
        val bt = max(softTop, floor((dt - sy) / z).toInt() - 1)
        val br = min(softLeft + picture.width, ceil((dr - sx) / z).toInt() + 1)
        val bb = min(softTop + picture.height, ceil((db - sy) / z).toInt() + 1)
        if (br <= bl || bb <= bt) return true
        // A copy: the layer draws it a moment later, and the picture goes on changing. Not recycled.
        val piece = try {
            Bitmap.createBitmap(picture, bl - softLeft, bt - softTop, br - bl, bb - bt)
        } catch (e: Throwable) {
            Log.w("LiveInk", "the zoomed Pencil's update could not be shown", e)
            return true
        }
        val count = canvas.save()
        canvas.clipRect(dl.toFloat(), dt.toFloat(), dr.toFloat(), db.toFloat())
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.translate(sx, sy)
        canvas.scale(z, z)
        canvas.drawBitmap(piece, bl.toFloat(), bt.toFloat(), softPaint)
        canvas.restoreToCount(count)
        return true
    }

    // ---- The Pencil while zoomed, on the GPU (item 564) ----
    //
    // The same look as [drawSoft]: the Pencil drawn exactly as at 100% and shown bigger and
    // smoothed. But nothing is worked out on the CPU and no picture is brought back from the
    // GPU. Each update draws the changed box, and a few pixels around it, at the 100% size into
    // a small layer of the GPU's own, and that layer is laid on the screen through the zoom,
    // smoothed. The few pixels around the box are the same ink the screen already shows there,
    // so the smoothing at the box's edge finds the same neighbors one whole picture would give
    // it, and no box has an edge of its own. A stroke whose look changed is drawn again tile by
    // tile here as well, a few at each update, with no workers.

    /** Set when the zoomed Pencil could not be drawn this way; [drawSoft] has it from then on. */
    private var zoomChipOff = false

    /**
     * One update of a Pencil stroke while zoomed, drawn by the GPU. False when it cannot be done
     * this way (the canvas is not the GPU's, or the GPU would not take the Pencil's sums); the
     * update is then drawn by [drawSoft].
     */
    private fun drawZoomChip(canvas: Canvas, param: LiveFrame): Boolean {
        if (zoomChipOff || !canvas.isHardwareAccelerated || !com.atlvscw.slivernotes.note.PencilChip.works) return false
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return false
        val depth = canvas.saveCount
        try {
            dropSoft()
            if (!param.pump) {
                if (param.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                zoomChipBox(canvas, param, param, param.dirty, if (param.standIn) stripFor(param) else null, w, h)
            }
            if (param.stroke != backlogStroke) {
                dropBacklog()
                backlogStroke = param.stroke
                latest = null
            }
            if (!param.pump) latest = param
            param.restyle?.let { fillBacklog(param, it) }
            val from = latest ?: return true
            // Tiles the workers still hold from before are not used here: they are drawn again below.
            while (true) {
                val d = done.poll() ?: break
                d.picture?.recycle()
                if (d.gen != gen) continue
                inWork--
                backlog.add(d.box)
            }
            if (retry.isNotEmpty()) {
                backlog.addAll(retry)
                retry.clear()
            }
            // A stroke whose look changed: its tiles, the nearest to the pen first, as it is now.
            var tiles = 0
            while (tiles < ZOOM_CHIP_TILES && backlog.isNotEmpty()) {
                zoomChipBox(canvas, from, param, backlog.removeAt(backlog.size - 1), null, w, h)
                tiles++
            }
            return true
        } catch (e: Throwable) {
            canvas.restoreToCount(depth)
            zoomChipOff = true
            Log.w("LiveInk", "the zoomed Pencil is drawn the old way: the GPU could not draw it", e)
            return false
        } finally {
            val left = backlog.isNotEmpty() || retry.isNotEmpty() || inWork > 0
            if (left) backlogLeft = true else if (param.seq >= restyleSeq) backlogLeft = false
            doneSeq = param.seq
        }
    }

    /**
     * Draws [box] of the layer again while zoomed (in the pages' own 100% measures): the finished
     * strokes still on the layer, then the stroke [f] as it is now, at the 100% size on a layer
     * of the GPU's, laid on the screen through the zoom and place of [space], smoothed. [strip]:
     * a straightened line's stand-in, laid along the line in place of its worked out ink.
     */
    private fun zoomChipBox(canvas: Canvas, f: LiveFrame, space: LiveFrame, box: FloatArray, strip: Strip?, w: Int, h: Int) {
        if (box[2] <= box[0] || box[3] <= box[1]) return
        val z = space.zoom
        val sx = space.shiftX
        val sy = space.shiftY
        // The changed part on the screen, a little more of it, in whole pixels,
        val dl = max(0, floor(sx + (box[0] - ZOOM_CHIP_PAD) * z).toInt())
        val dt = max(0, floor(sy + (box[1] - ZOOM_CHIP_PAD) * z).toInt())
        val dr = min(w, ceil(sx + (box[2] + ZOOM_CHIP_PAD) * z).toInt())
        val db = min(h, ceil(sy + (box[3] + ZOOM_CHIP_PAD) * z).toInt())
        if (dr <= dl || db <= dt) return
        // and the 100% pixels under it, with one more around for the smoothing.
        val bl = floor((dl - sx) / z).toInt() - 1
        val bt = floor((dt - sy) / z).toInt() - 1
        val br = ceil((dr - sx) / z).toInt() + 1
        val bb = ceil((db - sy) / z).toInt() + 1
        if (br <= bl || bb <= bt) return
        val around = floatArrayOf(bl.toFloat(), bt.toFloat(), br.toFloat(), bb.toFloat())
        // Let go by the layer's own list of steps once that is drawn.
        val node = RenderNode("zoomed pencil")
        node.setPosition(bl, bt, br, bb)
        // A layer of its own at the 100% size: the GPU lays it down through the zoom, smoothed.
        node.setUseCompositingLayer(true, null)
        val on = node.beginRecording(br - bl, bb - bt)
        try {
            on.translate(-bl.toFloat(), -bt.toFloat())
            for (u in f.under) {
                if (!reaches(u, around)) continue
                if (u.pencil != null) painter.drawKept(on, u, around) else painter.draw(on, u.boxed(around), clear = false)
            }
            if (strip != null) drawStandIn(on, f, strip) else painter.draw(on, f.boxed(around), clear = false)
        } finally {
            node.endRecording()
        }
        val count = canvas.save()
        try {
            canvas.clipRect(dl.toFloat(), dt.toFloat(), dr.toFloat(), db.toFloat())
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
            canvas.translate(sx, sy)
            canvas.scale(z, z)
            canvas.drawRenderNode(node)
        } finally {
            canvas.restoreToCount(count)
        }
    }

    /**
     * A finished Pencil stroke still on the layer, inside [box], while zoomed and another pen is
     * writing: laid down at the 100% size on a small picture and shown bigger and smoothed, as
     * [drawSoft] showed it. Called with the canvas already turned by the zoom.
     */
    private fun keptSoft(canvas: Canvas, u: LiveFrame, box: FloatArray) {
        val x0 = max(box[0], u.left)
        val y0 = max(box[1], u.top)
        val x1 = min(box[2], u.left + u.pageW)
        val y1 = min(box[3], u.top + u.pageH)
        if (x1 <= x0 || y1 <= y0) return
        val l = floor(x0).toInt() - 2
        val t = floor(y0).toInt() - 2
        val r = ceil(x1).toInt() + 2
        val b = ceil(y1).toInt() + 2
        val piece = try {
            Bitmap.createBitmap(r - l, b - t, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) {
            painter.drawKept(canvas, u, box)
            return
        }
        val on = Canvas(piece)
        on.translate(-l.toFloat(), -t.toFloat())
        painter.drawKept(on, u, floatArrayOf(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()))
        canvas.save()
        canvas.clipRect(x0, y0, x1, y1)
        // Not recycled afterwards: the layer draws it a moment later.
        canvas.drawBitmap(piece, l.toFloat(), t.toFloat(), softPaint)
        canvas.restore()
    }

    private fun drawFrontIn(canvas: Canvas, param: LiveFrame) {
        try {
            if (!param.pump) drawTip(canvas, param)
            if (param.stroke != backlogStroke) {
                dropBacklog()
                backlogStroke = param.stroke
                latest = null
            }
            if (!param.pump) latest = param
            param.restyle?.let { fillBacklog(param, it) }
            val from = latest ?: return
            // Finished tiles go on the layer.
            while (true) {
                val d = done.poll() ?: break
                if (d.gen != gen) {
                    d.picture?.recycle()
                    continue
                }
                inWork--
                val picture = d.picture
                if (picture == null) {
                    // Never expected: the worker failed. The tile is drawn here, as in Build 96.
                    painter.draw(canvas, from.boxed(d.box))
                    touch(d.box)
                } else if (from !== d.frame && touchedSince(from, d.frame.n, d.box)) {
                    // The pen came near this tile while it was worked out: its picture is old.
                    picture.recycle()
                    if (retry.isEmpty()) retryAt = SystemClock.uptimeMillis() + RETRY_MS
                    retry.add(d.box)
                } else {
                    paste(canvas, from, d.box, picture)
                }
            }
            if (retry.isNotEmpty() && (!penDown || SystemClock.uptimeMillis() >= retryAt)) {
                backlog.addAll(0, retry)
                retry.clear()
            }
            // The workers get the next tiles, with the stroke as it is now.
            while (inWork < IN_WORK && backlog.isNotEmpty()) {
                val box = backlog.removeAt(backlog.size - 1)
                val g = gen
                inWork++
                try {
                    workers.execute {
                        val picture = try {
                            val w = ceil(box[2] - box[0]).toInt()
                            val h = ceil(box[3] - box[1]).toInt()
                            val b = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
                            val c = Canvas(b)
                            c.translate(-box[0], -box[1])
                            workPainter.get()!!.draw(c, from.boxed(box), clear = false)
                            b
                        } catch (e: Throwable) {
                            Log.w("LiveInk", "a tile could not be worked out", e)
                            null
                        }
                        done.add(Done(g, box, from, picture))
                    }
                } catch (e: RejectedExecutionException) {
                    inWork--
                    painter.draw(canvas, from.boxed(box))
                    touch(box)
                }
            }
        } finally {
            val left = backlog.isNotEmpty() || retry.isNotEmpty() || inWork > 0
            if (left) backlogLeft = true else if (param.seq >= restyleSeq) backlogLeft = false
            doneSeq = param.seq
        }
    }

    /**
     * The pen's own update. Finished strokes still waiting on this layer (the designer, Build 98:
     * starting a stroke right after another cut rectangles out of the earlier one, because each
     * update wiped its box and drew only the stroke being written) are drawn again inside the
     * box first, oldest first, then the stroke being written on top.
     */
    private fun drawTip(canvas: Canvas, f: LiveFrame) {
        if (f.brush && !f.standIn && drawBrushTip(canvas, f)) return
        // Not onto the zoomed Pencil's own picture: that is never on the screen, so a wipe there is never seen.
        if (!softNow && drawWholeTip(canvas, f)) return
        val d = f.dirty
        var any = false
        if (!f.clearAll) for (u in f.under) if (reaches(u, d)) { any = true; break }
        val strip = if (f.standIn) stripFor(f) else null
        if (!any && strip == null) {
            painter.draw(canvas, f)
            return
        }
        if (f.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        // The box is wiped inside the page of the stroke being written, as always.
        val l = max(d[0], f.left)
        val t = max(d[1], f.top)
        val r = min(d[2], f.left + f.pageW)
        val b = min(d[3], f.top + f.pageH)
        if (r > l && b > t) {
            canvas.save()
            canvas.clipRect(l, t, r, b)
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
            canvas.restore()
        }
        val box = floatArrayOf(l, t, r, b)
        for (u in f.under) {
            if (!reaches(u, box)) continue
            // A Pencil stroke's texture is worked out once and kept, then only laid down
            // (the designer: straightened lines drawn one after another were slow).
            if (u.pencil != null) {
                // Zoomed, straight on the layer (another pen is writing): smoothed, as it was shown.
                if (f.zoom != 1f && !softNow) keptSoft(canvas, u, box) else painter.drawKept(canvas, u, box)
            } else if (u.brush && layReady(canvas, u, box, f.zoom)) {
                // A Smooth Paintbrush stroke, with Paint mixing on or off: laid down from its
                // ready picture (items 625, 628).
            } else {
                painter.draw(canvas, u.boxed(box), clear = false)
            }
        }
        if (strip != null) drawStandIn(canvas, f, strip) else painter.draw(canvas, f, clear = false)
    }

    /** Lays a finished piece over what the layer shows, in place of it ([drawBrushTip]). */
    private val wholePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    /**
     * The Smooth Paintbrush's own update (item 685; the designer: the whole stroke flashes while
     * it is made, and fast strokes glitch until they are laid down). This layer is on the screen
     * while it is drawn on, so a box that is wiped and then painted again can be seen wiped. Its
     * box is never wiped here: everything in it (the finished strokes still waiting, then the
     * stroke being written) is painted out of sight first, exactly as [drawTip] paints it, and
     * that finished piece takes the box's place in one go. The same pixels as before. False when
     * there is nothing of the box on the stroke's page: [drawTip] then goes on as always.
     */
    private fun drawBrushTip(canvas: Canvas, f: LiveFrame): Boolean {
        if (!BRUSH_TIP_WHOLE) return false
        val d = f.dirty
        val l = max(d[0], f.left)
        val t = max(d[1], f.top)
        val r = min(d[2], f.left + f.pageW)
        val b = min(d[3], f.top + f.pageH)
        if (r <= l || b <= t) return false
        if (f.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        val box = floatArrayOf(l, t, r, b)
        val count = canvas.save()
        try {
            canvas.clipRect(l, t, r, b)
            canvas.saveLayer(l, t, r, b, wholePaint)
            for (u in f.under) {
                if (!reaches(u, box)) continue
                if (u.pencil != null) {
                    if (f.zoom != 1f && !softNow) keptSoft(canvas, u, box) else painter.drawKept(canvas, u, box)
                } else if (u.brush && layReady(canvas, u, box, f.zoom)) {
                    // Laid down from its ready picture.
                } else {
                    painter.draw(canvas, u.boxed(box), clear = false)
                }
            }
            painter.draw(canvas, f, clear = false)
        } finally {
            canvas.restoreToCount(count)
        }
        return true
    }

    /**
     * Every other pen's update, the way [drawBrushTip] does it (item 758; the designer: thin
     * white dashes flash beside the pen while a stroke is made, on straightened lines most).
     * The box is never wiped on the layer being shown: everything in it is painted out of sight
     * first, exactly as [drawTip] paints it below (the finished strokes still waiting, then the
     * stroke being written or a straightened line's stand-in), and that finished piece takes
     * the box's place in one go. The same pixels as before. False when there is nothing of the
     * box on the stroke's page: [drawTip] then goes on as always.
     */
    private fun drawWholeTip(canvas: Canvas, f: LiveFrame): Boolean {
        if (!TIP_WHOLE) return false
        val d = f.dirty
        val l = max(d[0], f.left)
        val t = max(d[1], f.top)
        val r = min(d[2], f.left + f.pageW)
        val b = min(d[3], f.top + f.pageH)
        if (r <= l || b <= t || f.n == 0) return false
        var any = false
        if (!f.clearAll) for (u in f.under) if (reaches(u, d)) { any = true; break }
        val strip = if (f.standIn) stripFor(f) else null
        if (f.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        val box = floatArrayOf(l, t, r, b)
        val count = canvas.save()
        try {
            canvas.clipRect(l, t, r, b)
            canvas.saveLayer(l, t, r, b, wholePaint)
            if (any || strip != null) for (u in f.under) {
                if (!reaches(u, box)) continue
                if (u.pencil != null) {
                    if (f.zoom != 1f && !softNow) keptSoft(canvas, u, box) else painter.drawKept(canvas, u, box)
                } else if (u.brush && layReady(canvas, u, box, f.zoom)) {
                    // Laid down from its ready picture.
                } else {
                    painter.draw(canvas, u.boxed(box), clear = false)
                }
            }
            if (strip != null) drawStandIn(canvas, f, strip) else painter.draw(canvas, f, clear = false)
        } finally {
            canvas.restoreToCount(count)
        }
        return true
    }

    private val readyPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * A finished Smooth Paintbrush stroke still on the layer (item 625): its ink is worked out
     * once, into a picture of its own at the zoom's sharpness, and every later update only lays
     * that picture down inside its [box] (screen pixels at 100%), as the Pencil's kept texture
     * is. False when it has no picture (too big, no memory): it is then drawn as before.
     */
    private fun layReady(canvas: Canvas, u: LiveFrame, box: FloatArray, zoom: Float): Boolean {
        if (u.readyOff) return false
        val z = if (zoom > 0f && zoom.isFinite()) zoom else 1f
        // A picture the chip has finished since the last update.
        u.readyMade?.let { made ->
            u.readyMade = null
            if (u.readyAsked == made.zoom) u.readyAsked = 0f
            if (made.picture == null) {
                u.readyChipOff = true
            } else {
                u.ready = made.picture
                u.readyZoom = made.zoom
                u.readyX = made.x
                u.readyY = made.y
            }
        }
        var picture = u.ready
        if (picture == null || u.readyZoom != z) {
            val ink = u.inkBox()
            val l = max(ink[0], u.left)
            val t = max(ink[1], u.top)
            val r = min(ink[2], u.left + u.pageW)
            val b = min(ink[3], u.top + u.pageH)
            if (r <= l || b <= t) return true
            val x = floor(l * z).toInt()
            val y = floor(t * z).toInt()
            val w = ceil(r * z).toInt() - x
            val h = ceil(b * z).toInt() - y
            if (w <= 0 || h <= 0) return true
            if (!u.readyChipOff) {
                // The chip makes the picture (item 652), up to a larger size; nobody waits for
                // it: until it is there, the stroke is drawn as before.
                if (w > READY_CHIP_SIDE || h > READY_CHIP_SIDE || w.toLong() * h > READY_CHIP_PIXELS) {
                    u.readyOff = true
                    return false
                }
                if (u.readyAsked != z && !chipBusy) {
                    u.readyAsked = z
                    chipReady(u, floatArrayOf(l, t, r, b), z, x, y, w, h)
                }
                return false
            }
            if (w.toLong() * h > READY_PIXELS) {
                u.readyOff = true
                return false
            }
            picture = try {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            } catch (e: OutOfMemoryError) {
                u.readyOff = true
                return false
            }
            val on = Canvas(picture)
            on.translate(-x.toFloat(), -y.toFloat())
            on.scale(z, z)
            painter.draw(on, u.boxed(floatArrayOf(l, t, r, b)), clear = false)
            u.ready = picture
            u.readyZoom = z
            u.readyX = x
            u.readyY = y
        }
        val made = picture ?: return false
        val count = canvas.save()
        canvas.clipRect(max(box[0], u.left), max(box[1], u.top), min(box[2], u.left + u.pageW), min(box[3], u.top + u.pageH))
        canvas.scale(1f / z, 1f / z)
        canvas.drawBitmap(made, u.readyX.toFloat(), u.readyY.toFloat(), readyPaint)
        canvas.restoreToCount(count)
        return true
    }

    /** The chip is making a ready picture now; one at a time, so [readyPainter] is never used for two. */
    @Volatile
    private var chipBusy = false

    /** Draws a stroke for its ready picture on the chip; its own, so the layer's painter is left alone. */
    private val readyPainter by lazy { LivePainter() }

    /** Waits for the chip to finish a ready picture, off the layer's thread. */
    private val readyKeeper by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "smooth-ready").apply { isDaemon = true } }
    }

    /**
     * Sets the chip to paint [u]'s ink inside [area] (screen pixels at 100%) into a picture of
     * its own, [w] by [h] pixels at zoom [z], its top left at [x], [y] (item 652). The same
     * steps the old way takes on a plain picture. [LiveFrame.readyMade] gets the picture when
     * it is done. The layer's own thread only.
     */
    private fun chipReady(u: LiveFrame, area: FloatArray, z: Float, x: Int, y: Int, w: Int, h: Int) {
        chipBusy = true
        var asked = false
        var buffer: android.hardware.HardwareBuffer? = null
        var maker: android.graphics.HardwareBufferRenderer? = null
        var root: RenderNode? = null
        try {
            val made = android.hardware.HardwareBuffer.create(
                w, h, android.hardware.HardwareBuffer.RGBA_8888, 1,
                android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
            )
            buffer = made
            val painterOf = android.graphics.HardwareBufferRenderer(made)
            maker = painterOf
            val node = RenderNode("smooth ready")
            root = node
            node.setPosition(0, 0, w, h)
            painterOf.setContentRoot(node)
            val rc = node.beginRecording(w, h)
            try {
                rc.drawColor(0, android.graphics.BlendMode.CLEAR)
                rc.translate(-x.toFloat(), -y.toFloat())
                rc.scale(z, z)
                readyPainter.draw(rc, u.boxed(area), clear = false)
            } finally {
                node.endRecording()
            }
            painterOf.obtainRenderRequest().draw(readyKeeper) { result ->
                var picture: Bitmap? = null
                try {
                    val fence = result.fence
                    try {
                        fence.awaitForever()
                    } finally {
                        fence.close()
                    }
                    if (result.status == android.graphics.HardwareBufferRenderer.RenderResult.SUCCESS) {
                        // The picture stays on the chip; it holds on to the chip's memory itself.
                        picture = Bitmap.wrapHardwareBuffer(made, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                    }
                } catch (e: Throwable) {
                    Log.w("SliverNotes", "A Smooth stroke's ready picture was not made by the chip", e)
                } finally {
                    try {
                        painterOf.close()
                    } catch (e: Exception) {
                        Log.w("SliverNotes", "The ready picture's painter did not close", e)
                    }
                    node.discardDisplayList()
                    made.close()
                    u.readyMade = ReadyMade(picture, z, x, y)
                    chipBusy = false
                }
            }
            asked = true
        } catch (e: Throwable) {
            Log.w("SliverNotes", "A Smooth stroke's ready picture is made without the chip", e)
            u.readyChipOff = true
            u.readyAsked = 0f
        } finally {
            if (!asked) {
                try {
                    maker?.close()
                } catch (e: Exception) {
                    Log.w("SliverNotes", "The ready picture's painter did not close", e)
                }
                root?.discardDisplayList()
                buffer?.close()
                chipBusy = false
            }
        }
    }

    // A straightened Pencil line while the pen drags it (the designer: "still super slow when
    // moving the pen around... I think it should only combine the colors after it's placed. Like
    // while your pen is holding onto the line, it creates... a line with the exact same texture
    // and color every single time based on those options. And when you lay it down across
    // another line, then it picks up the color shading"). The line is drawn again whole at every
    // update, and working its texture out for where it lies each time could not keep up. So one
    // short piece of that line, with these settings, is worked out once and kept ([Strip]): its
    // start, a stretch of its middle and its end. While the pen drags the line, the pieces are
    // laid along it, turned to its direction, which takes next to no time. When the pen lifts,
    // the line is worked out in full once, where it lies, with what is under it.
    /** The ready made piece: [cap] columns at each end are the line's ends, [mid] between them its middle. */
    private class Strip(val key: String, val picture: Bitmap, val cap: Int, val mid: Int, val half: Int)

    private var strip: Strip? = null
    private val standInPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pieceFrom = Rect()
    private val pieceTo = RectF()

    /** The strip for this line's settings; null for a line too short to need one, or if it cannot be made. */
    private fun stripFor(f: LiveFrame): Strip? {
        val s = f.pencil ?: return null
        if (f.n < 2 || s.style >= 2) return null
        val dpr = f.scale * f.ptPerDp
        if (dpr <= 0f) return null
        // How far the ink reaches to each side of the line, and how long each end is: the round
        // end, and for the thin tapered style its taper (max(10, 3 x width) dp).
        val half = ceil(f.reachPx).toInt() + 2
        val taper = if (s.style == 1) max(10f, s.width / f.ptPerDp * 3f) * dpr else 0f
        val cap = half + ceil(taper).toInt() + 4
        val length = hypot(f.xs[f.n - 1] - f.xs[0], f.ys[f.n - 1] - f.ys[0]) * f.scale
        // A short line is quick to work out as it is, and has no middle to lay pieces along.
        if (length + 2 * half < 2 * cap + 64) return null
        val key = "${s.color}/${s.width}/${s.style}/${s.level}/${f.scale}/${f.ptPerDp}"
        strip?.let { if (it.key == key) return it }
        return try {
            val w = 2 * cap + STRIP_MID
            val h = 2 * half
            // The same line lying flat, from (half, half) to (w - half, half) in the strip's own
            // pixels, with a point every dp as a straightened line has.
            val from = half / f.scale
            val to = (w - half) / f.scale
            val count = max(1, ceil((to - from) / f.ptPerDp).toInt())
            val xs = FloatArray(count + 1) { from + (to - from) * it / count }
            val ys = FloatArray(count + 1) { half / f.scale }
            val flat = PencilStroke(s.color, s.width, xs, ys, count + 1, null, s.style, null, null, 0f, null, s.level, null)
            val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val frame = LiveFrame(
                false, f.color, f.width, xs, ys, count + 1, f.scale, 0f, 0f, w.toFloat(), h.toFloat(),
                floatArrayOf(0f, 0f, w.toFloat(), h.toFloat()), ptPerDp = f.ptPerDp, pencil = flat,
            )
            painter.draw(Canvas(picture), frame, clear = false)
            Strip(key, picture, cap, STRIP_MID, half).also { strip = it }
        } catch (e: Throwable) {
            Log.w("LiveInk", "the straightened line's stand-in could not be made", e)
            null
        }
    }

    /** Lays the strip's pieces along the line of [f], inside its page. */
    private fun drawStandIn(canvas: Canvas, f: LiveFrame, st: Strip) {
        val ax = f.left + f.xs[0] * f.scale
        val ay = f.top + f.ys[0] * f.scale
        val bx = f.left + f.xs[f.n - 1] * f.scale
        val by = f.top + f.ys[f.n - 1] * f.scale
        val h = st.picture.height
        val w = st.picture.width
        // The line runs from x = half to x = half + its length in the strip's own pixels.
        val total = hypot(bx - ax, by - ay) + 2 * st.half
        canvas.save()
        canvas.clipRect(f.left, f.top, f.left + f.pageW, f.top + f.pageH)
        canvas.translate(ax, ay)
        canvas.rotate(Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble())).toFloat())
        canvas.translate(-st.half.toFloat(), -st.half.toFloat())
        // The start.
        pieceFrom.set(0, 0, st.cap, h)
        pieceTo.set(0f, 0f, st.cap.toFloat(), h.toFloat())
        canvas.drawBitmap(st.picture, pieceFrom, pieceTo, standInPaint)
        // The middle, one stretch after another up to where the end begins.
        val endAt = total - st.cap
        var x = st.cap.toFloat()
        while (x < endAt) {
            val piece = min(st.mid, ceil(endAt - x).toInt())
            if (piece <= 0) break
            pieceFrom.set(st.cap, 0, st.cap + piece, h)
            pieceTo.set(x, 0f, x + piece, h.toFloat())
            canvas.drawBitmap(st.picture, pieceFrom, pieceTo, standInPaint)
            x += piece
        }
        // The end.
        pieceFrom.set(w - st.cap, 0, w, h)
        pieceTo.set(endAt, 0f, endAt + st.cap, h.toFloat())
        canvas.drawBitmap(st.picture, pieceFrom, pieceTo, standInPaint)
        canvas.restore()
    }

    private fun reaches(u: LiveFrame, d: FloatArray): Boolean {
        val b = u.inkBox()
        return b[0] < d[2] && b[2] > d[0] && b[1] < d[3] && b[3] > d[1]
    }

    /** Clears the tile [box] on the layer and lays its finished [picture] down, inside the page. */
    private fun paste(canvas: Canvas, f: LiveFrame, box: FloatArray, picture: Bitmap) {
        val l = max(box[0], f.left)
        val t = max(box[1], f.top)
        val r = min(box[2], f.left + f.pageW)
        val b = min(box[3], f.top + f.pageH)
        if (r <= l || b <= t) return
        canvas.save()
        canvas.clipRect(l, t, r, b)
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        // Not recycled afterwards: the layer draws it a moment later.
        canvas.drawBitmap(picture, box[0], box[1], null)
        canvas.restore()
        touch(box)
    }

    /**
     * Whether the ink in [box] can have changed since the stroke had [n0] points: any point from
     * the still changing end of that stroke on, in [f] as it is now, whose ink reaches the box.
     */
    private fun touchedSince(f: LiveFrame, n0: Int, box: FloatArray): Boolean {
        var i = min(n0, f.n) - 1
        if (i < 0) return f.n > 0
        var back = 0f
        while (i > 0 && back < f.tailPx) {
            back += hypot(f.xs[i] - f.xs[i - 1], f.ys[i] - f.ys[i - 1]) * f.scale
            i--
        }
        val pad = f.reachPx
        for (k in i until f.n) {
            val x = f.left + f.xs[k] * f.scale
            val y = f.top + f.ys[k] * f.scale
            if (x >= box[0] - pad && x <= box[2] + pad && y >= box[1] - pad && y <= box[3] + pad) return true
        }
        return false
    }

    /** The tiles start over or are let go: what the workers still hold is thrown away when it comes. */
    private fun dropBacklog() {
        backlog.clear()
        retry.clear()
        gen++
        inWork = 0
    }

    /** Cuts the stroke's box [box] into tiles and keeps the ones its ink reaches, nearest the pen last. */
    private fun fillBacklog(f: LiveFrame, box: FloatArray) {
        dropBacklog()
        val n = f.n
        if (n == 0) return
        val x0 = box[0]
        val y0 = box[1]
        val cols = ceil((box[2] - x0) / RESTYLE_TILE).toInt()
        val rows = ceil((box[3] - y0) / RESTYLE_TILE).toInt()
        if (cols <= 0 || rows <= 0) return
        if (cols.toLong() * rows > 4096L) {
            // Never expected (a box far bigger than a screen): all of it as one tile.
            backlog.add(box)
            return
        }
        val hit = BooleanArray(cols * rows)
        val pad = f.reachPx
        var ax = f.left + f.xs[0] * f.scale
        var ay = f.top + f.ys[0] * f.scale
        for (i in 0 until n) {
            val bx = f.left + f.xs[i] * f.scale
            val by = f.top + f.ys[i] * f.scale
            val c0 = floor((min(ax, bx) - pad - x0) / RESTYLE_TILE).toInt().coerceIn(0, cols - 1)
            val c1 = floor((max(ax, bx) + pad - x0) / RESTYLE_TILE).toInt().coerceIn(0, cols - 1)
            val r0 = floor((min(ay, by) - pad - y0) / RESTYLE_TILE).toInt().coerceIn(0, rows - 1)
            val r1 = floor((max(ay, by) + pad - y0) / RESTYLE_TILE).toInt().coerceIn(0, rows - 1)
            for (r in r0..r1) for (c in c0..c1) hit[r * cols + c] = true
            ax = bx
            ay = by
        }
        for (r in 0 until rows) for (c in 0 until cols) if (hit[r * cols + c]) {
            val l = x0 + c * RESTYLE_TILE
            val t = y0 + r * RESTYLE_TILE
            backlog.add(floatArrayOf(l, t, min(l + RESTYLE_TILE, box[2]), min(t + RESTYLE_TILE, box[3])))
        }
        // The pen is at (ax, ay): the farthest tile first in the list, so the nearest is taken first.
        backlog.sortByDescending { b ->
            val dx = (b[0] + b[2]) / 2f - ax
            val dy = (b[1] + b[3]) / 2f - ay
            dx * dx + dy * dy
        }
    }

    /** Keeps the layer pasting finished tiles in while the pen rests or has lifted. Main thread. */
    private val pump: Runnable = Runnable {
        pumping = false
        if (shown && !veiled && backlogLeft && renderer.isValid()) {
            // Only when the layer has caught up; the pen's own updates do the rest.
            if (doneSeq == submitted) submit(LiveFrame(false, 0, 0f, NO_POINTS, NO_POINTS, 0, 1f, 0f, 0f, 0f, 0f, NO_BOX, pump = true))
            schedulePump()
        }
    }

    private fun schedulePump() {
        if (pumping || !backlogLeft) return
        pumping = true
        main.postDelayed(pump, PUMP_MS)
    }

    init {
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceOk = true
                laserGone()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceOk = true
                // A new size is a new picture: what the layer showed is gone.
                laserGone()
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceOk = false
                shown = false
                laserGone()
            }
        })
    }

    fun begin() {
        drawing = true
        penDown = true
        hideToken++
        strokeToken++
        prevN = 0
        prevStraight = null
        // Strokes still on the layer stay while their page does not show them yet.
        clearNext = !shown || waiting == 0
        if (settling.isNotEmpty()) {
            // Strokes just handed over are not confirmed on the screen yet ([keepOn]): they stay
            // on the layer under this stroke, and the wipe that was waiting for them is called off.
            veilToken++
            clearNext = false
        }
        if (veiled) {
            // The layer is still switched off from the Pencil's hand-over (see [pageHasIt]): what
            // is left on it is cleared with this stroke's first update, and it is switched back
            // on right after that.
            veilToken++
            clearNext = true
            unveilAfterFirst = true
        }
        // A layer that is cleared with this stroke's first update holds no finished strokes.
        if (clearNext) heldStrokes = emptyList()
        if (clearNext) layerSolid = true
        lastFrame = null
    }

    /** [last]: the pen has lifted (or the stroke is being kept): this is the stroke as it will stay. */
    fun show(line: LiveLine, last: Boolean = false) {
        if (!drawing) begin()
        if (line.n == 0) return
        val frame = if (line.straight) {
            // Straighten lines (item 20): the whole line moves with the pen, so the old line's
            // box and the new one are both drawn again.
            val box = line.pixelBox(0)
            val prev = prevStraight
            prevStraight = box
            val union = if (prev == null) box else floatArrayOf(min(prev[0], box[0]), min(prev[1], box[1]), max(prev[2], box[2]), max(prev[3], box[3]))
            // The Pencil's solid and thin tapered lines are shown with a stand-in while the pen
            // drags them, and worked out in full once, when the pen lifts.
            val p = line.pencil
            line.frame(clearNext, union, standIn = !last && p != null && p.style < 2)
        } else {
            if (line.n < prevN) {
                // Never expected: the points went back. The stroke is drawn over from its start.
                prevN = 0
                clearNext = true
            }
            val from = if (line.halves != null || line.pencil != null || line.textured != null) {
                // The Fountain: its end taper moves with the pen and a pen held still can press
                // harder, so the ink changes from where the line says, also with no new point.
                // The Pencil likewise: its ink near the end changes as the stroke grows.
                min(line.changedFrom, max(0, min(prevN, line.n) - 2)).coerceAtLeast(0)
            } else {
                if (line.n == prevN) return
                // The line runs through the middles between points, so a new point changes the ink
                // from the point two back; everything before that is never drawn again.
                max(0, min(prevN, line.n) - 2)
            }
            prevN = line.n
            line.frame(clearNext, line.pixelBox(from))
        }
        if (line.pencil != null || line.veil) pencilOn = true
        if (!(frame.brush && (frame.color ushr 24) == 0xFF)) layerSolid = false
        lastFrame = frame
        submit(frame)
        shown = true
        clearNext = false
        schedulePump()
        if (unveilAfterFirst) {
            unveilAfterFirst = false
            // Not before the switch-off has surely reached the screen, or the two could land in
            // the wrong order and leave the layer off.
            val token = veilToken
            val wait = (veiledAt + VEIL_SETTLE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            main.postDelayed({ if (token == veilToken) unveil() }, wait)
        }
    }

    fun end(kept: Boolean) {
        drawing = false
        penDown = false
        if (!shown) return
        // A kept stroke stays on the layer until the layer is cleared; updates of a stroke that
        // starts before then draw it again inside their boxes ([drawTip]).
        val last = lastFrame
        if (kept && last != null) heldStrokes = heldStrokes + last
        lastFrame = null
        if (kept) waiting++ else if (waiting == 0) hideNow()
    }

    fun pageHasIt() {
        var handed: LiveFrame? = null
        if (waiting > 0) {
            waiting--
            // Strokes go on their pages in the order they were written: the oldest one here is
            // on its page now, so updates wipe it from their boxes again, as they always did.
            if (heldStrokes.isNotEmpty()) {
                handed = heldStrokes[0]
                heldStrokes = heldStrokes.drop(1)
            }
        }
        if (counting) {
            // They stay on the layer, over the page's photo, until the screen has their page ([confirm]).
            if (handed != null && photo != null) settling = settling + handed
            return
        }
        if (waiting > 0 || drawing || !shown) return
        val choreographer = Choreographer.getInstance()
        if (pencilOn && KEEP_LAYER_ON && layerSolid && keepOn(choreographer, handed)) return
        if (pencilOn && veil()) {
            // The Pencil (the designer: the stroke flashed darker when the pen
            // lifted). Its ink is specks with soft edges, so the stroke on this layer and the
            // same stroke on its page, both showing for a few frames, look darker. Instead the
            // whole layer is switched off in the very screen update that first shows the strokes
            // on their page: Android applies the two together, so they never overlap and never
            // leave a gap. A few frames later, while the layer cannot be seen, it is cleared and
            // then switched on again, empty. The old engine's hand-over (commit cb94fde). Every
            // other pen is handed over as before.
            veiled = true
            veiledAt = SystemClock.uptimeMillis()
            unveilAfterFirst = false
            hideToken++
            val token = ++veilToken
            var frames = 0
            choreographer.postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (token != veilToken) return
                    frames++
                    // The stroke is wiped straight off the layer's front first (the designer,
                    // Build 95: one darker frame a tenth of a second after the lift; the layer
                    // came back on with the stroke still on it), and the layer is cleared the
                    // usual way one frame later.
                    if (frames == VEIL_CLEAR_FRAME) wipe()
                    if (frames == VEIL_CLEAR_FRAME + 1) hideNow()
                    if (frames < VEIL_SHOW_FRAME) choreographer.postFrameCallback(this) else unveil()
                }
            })
            return
        }
        // The page draws its new picture in the next frame or two; the layer is cleared after that.
        val token = ++hideToken
        var frames = 0
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (token != hideToken || drawing || waiting > 0) return
                if (++frames < 3) choreographer.postFrameCallback(this) else hideNow()
            }
        })
    }

    /** The pages moved: nothing on the layer may stay put above them. */
    fun pagesMoved() {
        dropSwaps()
        if (!drawing && shown && waiting == 0) hideNow()
    }

    private fun hideNow() {
        hideToken++
        if (!shown) return
        shown = false
        pencilOn = false
        backlogLeft = false
        heldStrokes = emptyList()
        settling = emptyList()
        photo = null
        if (renderer.isValid()) renderer.commit()
        laserGone()
    }

    // ---- The Laser pointer's marks (item 761). Main thread. ----
    //
    // They are drawn on this layer by the graphics chip ([LaserFront]) and stay on it until they
    // fade or are cleared; they never go on a page. The laser takes the layer only while it
    // holds nothing of the pens', and anything that moves the pages clears it as always.

    /** Laser marks are on the layer. */
    private var laserOn = false
    /** The layer is dimmed for the marks' fade ([laserDim]). */
    private var laserDimmed = false
    private var laserDimToken = 0

    /** Whether the laser may draw here now: the layer works and holds nothing of the pens'. */
    fun laserReady(): Boolean =
        LASER_HERE && !LaserFront.broken && ready && !drawing && waiting == 0 && settling.isEmpty() && !swapping && !veiled

    /** No laser mark is on the layer yet: the first update clears it whole. */
    val laserFirst: Boolean get() = !laserOn

    /**
     * The layer lost its picture while laser marks were on it, by something other than the
     * laser: its size changed (the bar at the bottom of the screen hiding makes the pages' area
     * taller), or the pens' own code cleared it. The laser is told and draws every mark again.
     */
    var laserLost = false
        private set
    var onLaserLost: (() -> Unit)? = null

    private fun laserGone() {
        if (!laserOn) return
        laserLost = true
        // Once now, and once a little later in case the layer was not ready for drawing yet.
        main.post { if (laserLost) onLaserLost?.invoke() }
        main.postDelayed({ if (laserLost) onLaserLost?.invoke() }, LASER_AGAIN_MS)
    }
    val laserW: Int get() = view.width
    val laserH: Int get() = view.height

    /** One update of the laser's marks. */
    fun laserShow(shot: LaserShot) {
        if (!renderer.isValid()) return
        if (laserDimmed) laserUndim()
        val frame = LiveFrame(false, 0, 0f, NO_POINTS, NO_POINTS, 0, 1f, 0f, 0f, 0f, 0f, NO_BOX)
        frame.laser = shot
        frame.seq = ++seq
        submitted = frame.seq
        laserOn = true
        laserLost = false
        shown = true
        renderer.renderFrontBufferedLayer(Handed(frame))
    }

    /** The marks' fade: the whole layer is shown at [a] (1 is fully shown); nothing is drawn again. */
    fun laserDim(a: Float) {
        if (!laserOn) return
        laserDimToken++
        laserDimmed = a < 1f
        view.alpha = a.coerceIn(0f, 1f)
    }

    private fun laserUndim() {
        laserDimToken++
        laserDimmed = false
        view.alpha = 1f
    }

    /** Takes the laser's marks off the layer. */
    fun laserWipe() {
        if (!laserOn) return
        laserOn = false
        laserLost = false
        if (!drawing && waiting == 0) hideNow()
        if (laserDimmed) {
            // Shown in full again only once the wipe has surely reached the screen, or the
            // marks could show once more for a moment.
            val token = ++laserDimToken
            main.postDelayed({ if (token == laserDimToken) laserUndim() }, LASER_UNDIM_MS)
        }
    }

    /** Clears the layer's front directly, while it is switched off. It stays [shown] until [hideNow]. */
    private fun wipe() {
        if (!shown || !renderer.isValid()) return
        strokeToken++
        heldStrokes = emptyList()
        settling = emptyList()
        photo = null
        submit(LiveFrame(true, 0, 0f, NO_POINTS, NO_POINTS, 0, 1f, 0f, 0f, 0f, 0f, NO_BOX))
    }

    /**
     * The hand-over for every pen, at any opacity (item 689; the designer: a stroke flashed now
     * and then when the pen lifted). Before the finished strokes go on their page, a photo of the
     * page is laid on the layer under their ink, so the layer shows by itself what the screen
     * shows already. [then] puts the strokes on the page underneath, where the photo hides them:
     * see-through ink and specks never show twice. Once the screen has the page with the strokes,
     * the layer is wiped in place. It is never switched off. One hand-over at a time; the others
     * wait their turn, their strokes still on the layer. With no photo in time, the strokes are
     * handed over the old way ([pageHasIt]).
     */
    fun beforePage(then: () -> Unit) {
        if (!PAGE_PHOTO) {
            then()
            return
        }
        swaps.addLast(then)
        if (!swapping) nextSwap()
    }

    private fun nextSwap() {
        val then = swaps.removeFirstOrNull() ?: return
        swapping = true
        swapNow = then
        val token = ++swapToken
        val asked = try {
            askPhoto(token)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not take the page's photo", e)
            false
        }
        if (asked) main.postDelayed({ swap(token) }, PHOTO_WAIT_MS) else swap(token)
    }

    /** Asks for the photo of the page under every finished stroke on the layer. False when there is none to take. */
    private fun askPhoto(token: Int): Boolean {
        if (!shown || veiled || !ready || heldStrokes.isEmpty()) return false
        val window = windowOf(view.context) ?: return false
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (u in heldStrokes) {
            val b = u.inkBox()
            x0 = min(x0, b[0])
            y0 = min(y0, b[1])
            x1 = max(x1, b[2])
            y1 = max(y1, b[3])
        }
        val l = max(0, floor(spaceLeft + x0 * spaceZoom).toInt() - PHOTO_PAD)
        val t = max(0, floor(spaceTop + y0 * spaceZoom).toInt() - PHOTO_PAD)
        val r = min(view.width, ceil(spaceLeft + x1 * spaceZoom).toInt() + PHOTO_PAD)
        val b = min(view.height, ceil(spaceTop + y1 * spaceZoom).toInt() + PHOTO_PAD)
        if (r <= l || b <= t) return false
        val at = IntArray(2)
        view.getLocationInWindow(at)
        val picture = Bitmap.createBitmap(r - l, b - t, Bitmap.Config.ARGB_8888)
        PixelCopy.request(window, Rect(at[0] + l, at[1] + t, at[0] + r, at[1] + b), picture, { result ->
            if (token == swapToken && swapNow != null) {
                if (result == PixelCopy.SUCCESS && shown && renderer.isValid()) {
                    picture.setHasAlpha(false)
                    photo = PagePhoto(picture, l, t)
                    val lay = LiveFrame(false, 0, 0f, NO_POINTS, NO_POINTS, 0, 1f, 0f, 0f, 0f, 0f, NO_BOX, pump = true)
                    // The strokes go on their page only after the layer has drawn the photo.
                    lay.photoDrawn = { main.post { swap(token) } }
                    submit(lay)
                } else {
                    swap(token)
                }
            }
        }, main)
        return true
    }

    /** The strokes of this hand-over go on their page now. Only the first call for it counts. */
    private fun swap(token: Int) {
        if (token != swapToken) return
        val then = swapNow ?: return
        swapNow = null
        if (photo == null) {
            swapping = false
            then()
            nextSwap()
            return
        }
        counting = true
        try {
            then()
        } finally {
            counting = false
        }
        confirm(token)
    }

    /** Waits until the screen has the window's drawing that shows the strokes on their page. */
    private fun confirm(token: Int) {
        val word = Runnable { if (token == swapToken && swapping) swapped() }
        try {
            val root = view.rootSurfaceControl
            if (root != null && settling.isNotEmpty()) {
                val note = SurfaceControl.Transaction()
                note.addTransactionCommittedListener({ r -> main.post(r) }, { word.run() })
                root.applyTransactionOnDraw(note)
            }
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not ask when the page is on the screen", e)
        }
        main.postDelayed(word, KEEP_GIVE_UP_MS)
    }

    /** The page shows the strokes by itself now: the next hand-over starts, or the layer is wiped, still on. */
    private fun swapped() {
        swapping = false
        photo = null
        settling = emptyList()
        if (swaps.isNotEmpty()) {
            nextSwap()
            return
        }
        if (drawing || waiting > 0 || !shown) return
        val choreographer = Choreographer.getInstance()
        val token = ++hideToken
        var frames = 0
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (token != hideToken || drawing || waiting > 0) return
                if (++frames < KEEP_WIPE_FRAME) choreographer.postFrameCallback(this) else wipe()
            }
        })
    }

    /** The pages move, or the layer goes: every stroke goes on its page right now, with no photo. */
    private fun dropSwaps() {
        if (!swapping && swaps.isEmpty()) return
        swapToken++
        swapping = false
        photo = null
        settling = emptyList()
        val all = listOfNotNull(swapNow) + swaps
        swapNow = null
        swaps.clear()
        counting = true
        try {
            for (then in all) then()
        } finally {
            counting = false
        }
    }

    private fun windowOf(context: android.content.Context): android.view.Window? {
        var c: android.content.Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) return c.window
            c = c.baseContext
        }
        return null
    }

    /**
     * The hand-over with the layer left on (item 687; the designer: the stroke flashed now and
     * then when the pen lifted, and far less with the screen's own layer mixing turned off).
     * Switching the layer off and on at every lift made the screen put its layers together anew
     * each time. Here nothing is switched: the stroke stays on the layer over the same stroke on
     * its page, which shows no change while the ink is solid, and the layer is wiped in place,
     * still on, once the screen has confirmed the drawing of the window that first shows the
     * stroke on its page, and a few frames more. If no word comes, it is wiped after a short
     * wait all the same. A stroke that starts first calls the wipe off ([begin]); the next lift
     * asks again. False when it cannot be done: the layer is then handed over the old way.
     */
    private fun keepOn(choreographer: Choreographer, handed: LiveFrame?): Boolean = try {
        val root = view.rootSurfaceControl
        if (root == null) false else {
            hideToken++
            val token = ++veilToken
            if (handed != null) settling = settling + handed
            var asked = false
            val confirmed = Runnable {
                // The page shows it now: a new stroke's boxes need not draw it again. This holds
                // also when a stroke that started since has called the wipe off.
                if (!asked && handed != null) settling = settling.filter { it !== handed }
                if (!asked && token == veilToken) {
                    asked = true
                    var frames = 0
                    choreographer.postFrameCallback(object : Choreographer.FrameCallback {
                        override fun doFrame(frameTimeNanos: Long) {
                            if (token != veilToken || drawing || waiting > 0) return
                            if (++frames < KEEP_WIPE_FRAME) choreographer.postFrameCallback(this) else wipe()
                        }
                    })
                }
                asked = true
            }
            val word = SurfaceControl.Transaction()
            word.addTransactionCommittedListener({ r -> main.post(r) }, { confirmed.run() })
            root.applyTransactionOnDraw(word)
            main.postDelayed(confirmed, KEEP_GIVE_UP_MS)
            true
        }
    } catch (e: Throwable) {
        Log.w("SliverNotes", "Could not hand the live layer over while it stays on", e)
        false
    }

    /**
     * Switches the whole layer off together with the next drawing of the window, which is the one
     * that first shows the finished strokes on their page. False when that cannot be done; the
     * layer is then handed over the old way.
     */
    private fun veil(): Boolean = try {
        val layer = view.surfaceControl
        val root = view.rootSurfaceControl
        if (root == null || !layer.isValid) false else {
            root.applyTransactionOnDraw(SurfaceControl.Transaction().setAlpha(layer, 0f))
            true
        }
    } catch (e: Throwable) {
        Log.w("SliverNotes", "Could not switch the live layer off with the page's drawing", e)
        false
    }

    /**
     * Switches the layer back on. It goes through the renderer's own thread, so it lands after
     * whatever was last drawn or cleared there, never before.
     */
    private fun unveil() {
        veiled = false
        val show = Runnable {
            try {
                val layer = view.surfaceControl
                if (layer.isValid) SurfaceControl.Transaction().setAlpha(layer, 1f).apply()
            } catch (e: Throwable) {
                Log.w("SliverNotes", "Could not switch the live layer back on", e)
            }
        }
        if (renderer.isValid()) renderer.execute(show) else show.run()
    }

    fun release() {
        dropSwaps()
        veilToken++
        workers.shutdownNow()
        renderer.release(true)
        soft = null
        softCanvas = null
    }

    companion object {
        /** The Pencil's hand-over: the layer is cleared this many frames after it was switched off, */
        private const val VEIL_CLEAR_FRAME = 3

        /** and switched on again at this frame, */
        private const val VEIL_SHOW_FRAME = 7

        /** and a new stroke waits until this long after the switch-off before switching it on (ms). */
        private const val VEIL_SETTLE_MS = 50L

        /** Every stroke is handed over with the page's photo under it ([beforePage]). False: as before. */
        private const val PAGE_PHOTO = true

        /** How long a hand-over waits for its photo before it goes on without one (ms), */
        private const val PHOTO_WAIT_MS = 80L

        /** and how far past the ink the photo reaches, in screen pixels. */
        private const val PHOTO_PAD = 3

        /** Solid Smooth Paintbrush strokes are handed over with the layer left on ([keepOn]). False: as before. */
        private const val KEEP_LAYER_ON = true

        /** [keepOn]: the layer is wiped this many frames after the screen's word, */
        private const val KEEP_WIPE_FRAME = 2

        /** or this long after the hand-over when no word comes (ms). */
        private const val KEEP_GIVE_UP_MS = 250L

        /** A straightened Pencil line's stand-in: how long the kept stretch of its middle is, in pixels. */
        private const val STRIP_MID = 384

        /** A stroke painted again: the size of one tile in screen pixels, */
        private const val RESTYLE_TILE = 128f

        /** how many tiles are worked out at once, each by a worker of its own, */
        private const val IN_WORK = 2

        /** how long a tile the pen came near waits before it is tried again (ms), */
        private const val RETRY_MS = 200L

        /** and how often the layer is nudged on while the pen rests (ms). */
        private const val PUMP_MS = 12L

        /** The zoomed Pencil: how far past the changed box the screen is drawn again, in 100% pixels, */
        private const val SOFT_PAD = 4f

        /** The Smooth Paintbrush's update is laid down whole, never wiped first ([drawBrushTip]). False: as before. */
        private const val BRUSH_TIP_WHOLE = true

        /** The Laser pointer's marks are drawn on this layer by the graphics chip ([LaserFront]); false: the old drawing. */
        private const val LASER_HERE = true

        /** How long after the marks are wiped the layer stays dimmed from their fade. */
        private const val LASER_UNDIM_MS = 120L

        /** The second try at drawing the laser's marks again after the layer lost its picture. */
        private const val LASER_AGAIN_MS = 150L

        /** Every other pen's box is painted out of sight and put down in one go ([drawWholeTip]); false: wiped and painted on the layer, as before. */
        private const val TIP_WHOLE = true

        /** The most pixels a finished Smooth Paintbrush stroke's ready picture may have ([layReady]). */
        private const val READY_PIXELS = 1_500_000L

        /** The most pixels, and the longest side, of a ready picture the chip makes ([chipReady]). */
        private const val READY_CHIP_PIXELS = 3_000_000L
        private const val READY_CHIP_SIDE = 4096

        /** and the most memory its 100% picture may take; past it the Pencil is drawn as in Build 122. */
        private const val SOFT_MAX_BYTES = 96L * 1024 * 1024

        /** The zoomed Pencil on the GPU: how far past the changed box the screen is drawn again, in 100% pixels, */
        private const val ZOOM_CHIP_PAD = 2f

        /** and how many tiles of a stroke whose look changed are drawn again at one update. */
        private const val ZOOM_CHIP_TILES = 2

        private val NO_POINTS = FloatArray(0)
        private val NO_BOX = floatArrayOf(0f, 0f, 0f, 0f)

        fun create(view: SurfaceView): FrontInk? = try {
            FrontInk(view)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Front buffered layer not available, using the normal drawing", e)
            null
        }
    }
}

/**
 * Draws a [LiveFrame]: the solid Ballpoint's line or the Fountain's ink, only the pieces that reach
 * into the changed box, all in one path so the ink is drawn once, as the whole stroke is. Used on
 * one thread at a time.
 */
internal class LivePainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    /** The Pencil's sums, this painter's own. */
    private val pencil = PencilInk()

    /**
     * A finished Pencil stroke still on the live layer, drawn inside [box] (screen pixels). Its
     * tiles are worked out the first time they are needed and kept with the stroke's update
     * ([LiveFrame.kept]), so every later update only lays them down. The same pixels as [draw].
     */
    fun drawKept(canvas: Canvas, f: LiveFrame, box: FloatArray) {
        val stroke = f.pencil ?: return
        val l = max(box[0], f.left)
        val t = max(box[1], f.top)
        val r = min(box[2], f.left + f.pageW)
        val b = min(box[3], f.top + f.pageH)
        if (r <= l || b <= t || f.n == 0) return
        canvas.save()
        canvas.clipRect(l, t, r, b)
        canvas.translate(f.left, f.top)
        val texture = f.kept ?: PencilTexture(stroke, f.scale, f.ptPerDp, null).also { f.kept = it }
        texture.draw(canvas, pencil)
        canvas.restore()
    }

    /** [clear]: the box is cleared first (the front layer); never on a normal drawing. */
    fun draw(canvas: Canvas, f: LiveFrame, clear: Boolean = true) {
        if (clear && f.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        // The stroke is cut off at its page's edges.
        val l = max(f.dirty[0], f.left)
        val t = max(f.dirty[1], f.top)
        val r = min(f.dirty[2], f.left + f.pageW)
        val b = min(f.dirty[3], f.top + f.pageH)
        if (r <= l || b <= t || f.n == 0) return
        canvas.save()
        canvas.clipRect(l, t, r, b)
        if (clear) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.translate(f.left, f.top)
        val cx0 = l - f.left
        val cy0 = t - f.top
        val cx1 = r - f.left
        val cy1 = b - f.top
        val pencilStroke = f.pencil
        if (pencilStroke != null) {
            // The Pencil: its texture in this box, pixel for pixel as its page will have it. Its
            // opacity is holes, never a paler color, so there is no see-through layer.
            val box = floatArrayOf(cx0, cy0, cx1, cy1)
            // The chip draws it where it can (the layer at 100%); the old way everywhere else (item 553).
            if (!com.atlvscw.slivernotes.note.PencilChip.live(canvas, pencil, pencilStroke, f.scale, f.ptPerDp, box)) {
                pencil.drawClip(canvas, pencilStroke, f.scale, f.ptPerDp, box)
            }
            canvas.restore()
            return
        }
        val textured = f.textured
        if (textured != null) {
            // The Textured Paintbrush (item 18.3.2): its stamps in this box, laid the same way
            // its page lays them.
            canvas.scale(f.scale, f.scale)
            com.atlvscw.slivernotes.note.TexturedInk.draw(canvas, textured, f.color, 1f, f.scale)
            canvas.restore()
            return
        }
        val mix = f.mix
        val mixHalves = f.halves
        if (mix != null && mixHalves != null && !f.nib) {
            // The Smooth Paintbrush with picked up colors (item 18.3.4): its own way of drawing.
            drawMixed(canvas, f, mix, mixHalves, cx0, cy0, cx1, cy1)
            canvas.restore()
            return
        }
        if (f.brush && mixHalves != null) {
            // The Smooth Paintbrush, its own way (item 624): all of its ink in the box is one
            // shape, filled once, so a see-through color goes straight down in that one fill,
            // even all over, with no layer for the GPU to make and lay down at every pen move.
            buildFountain(f, mixHalves, cx0, cy0, cx1, cy1)
            if (!path.isEmpty) {
                canvas.scale(f.scale, f.scale)
                fill.color = f.color
                canvas.drawPath(path, fill)
            }
            canvas.restore()
            return
        }
        // A see-through color is laid down once for the whole stroke, as on its page.
        val alpha = f.color ushr 24
        val layer = if (alpha < 255) canvas.saveLayerAlpha(cx0, cy0, cx1, cy1, alpha) else -1
        val ink = if (alpha < 255) f.color or 0xFF000000.toInt() else f.color
        val halves = f.halves
        if (halves != null) {
            // The Fountain, the thin tapered Ballpoint or Calligraphy: the same outline the kept
            // shape is, filled.
            if (f.nib) buildNib(f, halves, cx0, cy0, cx1, cy1) else buildFountain(f, halves, cx0, cy0, cx1, cy1)
            if (!path.isEmpty) {
                canvas.save()
                canvas.scale(f.scale, f.scale)
                fill.color = ink
                canvas.drawPath(path, fill)
                canvas.restore()
            }
        } else {
            stroke.color = ink
            val arcs = f.dashArcs
            if (arcs != null) buildDashed(f, arcs, cx0, cy0, cx1, cy1) else buildPath(f, cx0, cy0, cx1, cy1)
            if (!path.isEmpty) {
                canvas.save()
                canvas.scale(f.scale, f.scale)
                stroke.strokeWidth = f.width
                // The Highlighter's flat ends (item 15); every other even line has round ends.
                stroke.strokeCap = if (f.flat) Paint.Cap.SQUARE else Paint.Cap.ROUND
                canvas.drawPath(path, stroke)
                canvas.restore()
            }
        }
        if (layer >= 0) canvas.restoreToCount(layer)
        canvas.restore()
    }

    /**
     * The Smooth Paintbrush with Paint mixing on, once it has picked up color (item 18.3.4; the designer),
     * the same way its kept shape is drawn (InkShapes.drawMixed): on a layer of its
     * own, the picked color first, the picked up colors over it, then everything outside the
     * ink's outline is wiped away; the layer goes down at the stroke's opacity.
     */
    private fun drawMixed(canvas: Canvas, f: LiveFrame, mix: LiveMix, halves: FloatArray, cx0: Float, cy0: Float, cx1: Float, cy1: Float) {
        buildFountain(f, halves, cx0, cy0, cx1, cy1)
        if (path.isEmpty) return
        if (f.color ushr 24 == 255) {
            // At 100% opacity (item 628): no layer for the GPU to make at every pen move. The
            // picked color and the picked up colors go straight down, trimmed to the outline.
            // A see-through color still needs the layer, so it is laid down once and evenly.
            val trimmed = canvas.save()
            canvas.scale(f.scale, f.scale)
            canvas.clipPath(path)
            canvas.drawColor(f.color)
            val pad = 2f / f.scale
            mix.draw(canvas, BrushMix.paint(), cx0 / f.scale - pad, cy0 / f.scale - pad, cx1 / f.scale + pad, cy1 / f.scale + pad)
            canvas.restoreToCount(trimmed)
            return
        }
        val layer = canvas.saveLayerAlpha(cx0, cy0, cx1, cy1, f.color ushr 24)
        canvas.scale(f.scale, f.scale)
        canvas.drawColor(f.color or (0xFF shl 24))
        val pad = 2f / f.scale
        mix.draw(canvas, BrushMix.paint(), cx0 / f.scale - pad, cy0 / f.scale - pad, cx1 / f.scale + pad, cy1 / f.scale + pad)
        canvas.clipOutPath(path)
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.restoreToCount(layer)
    }

    /** The Fountain's pieces that reach into the box (in pixels from the page's corner). */
    private fun buildFountain(f: LiveFrame, halves: FloatArray, px0: Float, py0: Float, px1: Float, py1: Float) {
        val xs = f.xs
        val ys = f.ys
        val n = min(f.n, halves.size)
        val pad = 2f / f.scale
        val cx0 = px0 / f.scale - pad
        val cy0 = py0 / f.scale - pad
        val cx1 = px1 / f.scale + pad
        val cy1 = py1 / f.scale + pad
        path.rewind()
        if (n == 0) return
        if (n == 1) {
            FountainInk.outline(path, xs, ys, halves, 0, 1, 1f)
            return
        }
        // The last point whose circle is already in the path.
        var done = -1
        for (i in 1 until n) {
            val r = max(halves[i - 1], halves[i])
            if (max(xs[i - 1], xs[i]) + r < cx0 || min(xs[i - 1], xs[i]) - r > cx1 ||
                max(ys[i - 1], ys[i]) + r < cy0 || min(ys[i - 1], ys[i]) - r > cy1
            ) continue
            if (done < i - 1) FountainInk.circle(path, xs[i - 1], ys[i - 1], halves[i - 1])
            FountainInk.circle(path, xs[i], ys[i], halves[i])
            FountainInk.piece(path, xs, ys, halves, i, 1f)
            done = i
        }
    }

    private val nibs = CalligraphyInk.Builder()

    /** Calligraphy's pieces that reach into the box (in pixels from the page's corner). */
    private fun buildNib(f: LiveFrame, halves: FloatArray, px0: Float, py0: Float, px1: Float, py1: Float) {
        val xs = f.xs
        val ys = f.ys
        val n = min(f.n, halves.size)
        val pad = 2f / f.scale
        val cx0 = px0 / f.scale - pad
        val cy0 = py0 / f.scale - pad
        val cx1 = px1 / f.scale + pad
        val cy1 = py1 / f.scale + pad
        path.rewind()
        if (n == 0) return
        if (n == 1) {
            nibs.outline(path, xs, ys, halves, 0, 1, 1f, f.ptPerDp, f.nibLeft)
            return
        }
        for (i in 1 until n) {
            // The nib reaches a little past its half length at its corners.
            val r = max(halves[i - 1], halves[i]) * 1.05f + f.ptPerDp
            if (max(xs[i - 1], xs[i]) + r < cx0 || min(xs[i - 1], xs[i]) - r > cx1 ||
                max(ys[i - 1], ys[i]) + r < cy0 || min(ys[i - 1], ys[i]) - r > cy1
            ) continue
            nibs.piece(path, xs, ys, halves, i, 1f, f.ptPerDp, f.nibLeft)
        }
    }

    private val dashPiece = FloatArray(6)
    private val dasher = BallpointLine.Dasher(path)

    /**
     * The dashed or dotted Ballpoint's pieces that reach into the box. Each piece lays its dashes
     * from its own distance along the line, so the dashes in the box are the ones the whole
     * stroke has.
     */
    private fun buildDashed(f: LiveFrame, arcs: FloatArray, px0: Float, py0: Float, px1: Float, py1: Float) {
        val xs = f.xs
        val ys = f.ys
        val n = f.n
        val pad = f.width / 2f + 2f / f.scale
        val cx0 = px0 / f.scale - pad
        val cy0 = py0 / f.scale - pad
        val cx1 = px1 / f.scale + pad
        val cy1 = py1 / f.scale + pad
        path.rewind()
        if (n == 0) return
        if (n == 1) {
            path.moveTo(xs[0], ys[0])
            path.lineTo(xs[0] + 0.01f, ys[0])
            return
        }
        dasher.start(f.dashStyle, f.width, f.ptPerDp)
        val p = dashPiece
        for (i in 1 until min(n, arcs.size)) {
            BallpointLine.piece(xs, ys, n, i, p)
            if (max(p[0], max(p[2], p[4])) < cx0 || min(p[0], min(p[2], p[4])) > cx1 ||
                max(p[1], max(p[3], p[5])) < cy0 || min(p[1], min(p[3], p[5])) > cy1
            ) {
                dasher.breakLine()
                continue
            }
            BallpointLine.walk(p, arcs[i], dasher)
        }
    }

    private fun buildPath(f: LiveFrame, px0: Float, py0: Float, px1: Float, py1: Float) {
        val xs = f.xs
        val ys = f.ys
        val n = f.n
        val pad = f.width / 2f + 2f / f.scale
        val cx0 = px0 / f.scale - pad
        val cy0 = py0 / f.scale - pad
        val cx1 = px1 / f.scale + pad
        val cy1 = py1 / f.scale + pad
        fun reaches(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float) =
            max(ax, max(bx, cx)) >= cx0 && min(ax, min(bx, cx)) <= cx1 &&
                max(ay, max(by, cy)) >= cy0 && min(ay, min(by, cy)) <= cy1
        path.rewind()
        if (n == 1) {
            path.moveTo(xs[0], ys[0])
            path.lineTo(xs[0] + 0.01f, ys[0])
            return
        }
        var open = false
        var sx = xs[0]
        var sy = ys[0]
        for (i in 1 until n - 1) {
            val ex = (xs[i] + xs[i + 1]) / 2f
            val ey = (ys[i] + ys[i + 1]) / 2f
            if (reaches(sx, sy, ex, ey, xs[i], ys[i])) {
                if (!open) path.moveTo(sx, sy)
                path.quadTo(xs[i], ys[i], ex, ey)
                open = true
            } else {
                open = false
            }
            sx = ex
            sy = ey
        }
        val lx = xs[n - 1]
        val ly = ys[n - 1]
        if (reaches(sx, sy, lx, ly, lx, ly)) {
            if (!open) path.moveTo(sx, sy)
            path.lineTo(lx, ly)
        }
    }
}

/**
 * The front buffered layer over the pages. It sits under the page list in the layout, so it never
 * takes a touch, but its surface is shown above the window, so the live stroke is on top.
 */
@Composable
fun LiveInkLayer(live: LiveInk, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                setZOrderOnTop(true)
                holder.setFormat(PixelFormat.TRANSLUCENT)
                live.front = FrontInk.create(this)
            }
        },
        onRelease = {
            live.front?.release()
            live.front = null
        },
        modifier = modifier,
    )
}

/** Draws the live stroke the normal way, only when the front layer could not start. */
@Composable
fun LiveInkFallback(live: LiveInk, modifier: Modifier) {
    val painter = androidx.compose.runtime.remember { LivePainter() }
    ComposeCanvas(modifier = modifier) {
        live.tick
        val f = live.fallback ?: return@ComposeCanvas
        drawIntoCanvas { painter.draw(it.nativeCanvas, f, clear = false) }
    }
}
