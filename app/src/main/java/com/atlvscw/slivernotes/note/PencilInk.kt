package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.util.LruCache
import com.atlvscw.slivernotes.proto.Stroke
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A Pencil stroke's numbers, as the page file keeps them (Appendix B sections 5 and 13) or as the
 * pen is writing them. The first [size] entries of each array count; the arrays of a stroke being
 * written are longer.
 */
class PencilStroke(
    val color: Int,
    /** Width in points. */
    val width: Float,
    /** Points, in page points. */
    val xs: FloatArray,
    val ys: FloatArray,
    val size: Int,
    /** 0 to 1 for each point, or null when "Pressure changes width" was off (item 19). */
    val pressure: FloatArray?,
    /** Line style: 0 solid, 1 thin tapered, 2 dashed, 3 dotted. */
    val style: Int,
    /** How far the pen leaned at each point, in degrees from straight up, or null (item 18.5). */
    val tilt: FloatArray?,
    /** Which way the pen leaned at each point, in degrees (0 up to 360), or null. */
    val lean: FloatArray?,
    /** The "Tilt starts at" angle in degrees when the stroke was drawn. */
    val tiltStart: Float,
    /**
     * The area eraser's passes over this stroke (the designer): each is the eraser's radius, then
     * x, y pairs, all in points. The stroke is drawn and then each pass is wiped out of it.
     */
    val erased: List<FloatArray>?,
    /**
     * The Tilt slider's amount when the stroke was drawn with it (the designer): 0 (upright) to
     * 1 (full shading), the same all along the stroke. Below 0 when the stroke was not drawn with
     * the slider; a stroke with [tilt] and [lean] goes by those.
     */
    val level: Float = -1f,
    /**
     * The pencil that was already on the page under this stroke when it was drawn (the designer);
     * null when there was none. The stroke counts those passes as its own where it goes over them.
     */
    val under: PencilUnder? = null,
) {
    /** The box around the points: left, top, right, bottom, in points. */
    fun pointsBox(): FloatArray {
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until size) {
            x0 = min(x0, xs[i])
            y0 = min(y0, ys[i])
            x1 = max(x1, xs[i])
            y1 = max(y1, ys[i])
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    companion object {
        /** The saved stroke's numbers, or null when it has no points. */
        fun of(s: Stroke): PencilStroke? {
            val n = min(s.dxCount, s.dyCount)
            if (n == 0 || s.width <= 0f) return null
            val xs = FloatArray(n)
            val ys = FloatArray(n)
            var x = 0
            var y = 0
            for (i in 0 until n) {
                x += s.getDx(i)
                y += s.getDy(i)
                xs[i] = x / 100f
                ys[i] = y / 100f
            }
            val pressure = if (s.pressureCount == n) FloatArray(n) { s.getPressure(it) / 4095f } else null
            val tilts = s.tiltCount == n && s.leanCount == n
            val tilt = if (tilts) FloatArray(n) { s.getTilt(it) / 10f } else null
            val lean = if (tilts) FloatArray(n) { s.getLean(it) / 10f } else null
            val style = if (s.styleValue in 0..3) s.styleValue else 0
            val erased = if (s.erasedCount == 0) null else s.erasedList.mapNotNull { e ->
                val m = min(e.dxCount, e.dyCount)
                if (m == 0) null else FloatArray(1 + 2 * m).also { pass ->
                    pass[0] = e.radius
                    var ex = 0
                    var ey = 0
                    for (i in 0 until m) {
                        ex += e.getDx(i)
                        ey += e.getDy(i)
                        pass[1 + 2 * i] = ex / 100f
                        pass[2 + 2 * i] = ey / 100f
                    }
                }
            }
            return PencilStroke(s.color, s.width, xs, ys, n, pressure, style, tilt, lean, s.tiltStart, erased, if (tilts) -1f else s.tiltLevel, UnderGrid.of(s))
        }
    }
}

/**
 * The Pencil (master items 18.4, 18.5, 19 and 113.6), drawn the way the
 * pen test page draws it (pen_reference/Sliver_Pen_Test.html, renderStroke with thinOut, fineOut,
 * crossFill and holeOut), step for step and with its numbers. These are the sums of the engine
 * taken out in Build 82 (commit cb94fde, note/PencilInk.kt), the look the designer accepted in Builds 62 to
 * 79, kept number for number; only how the result is kept and laid down is new.
 *
 * The pen test works in CSS pixels; here those are dp, and a dp is ptPerDp points, so one dp is
 * scale x ptPerDp screen pixels (the pen test's DPR).
 *
 * Every step works on single pixels and is tied to the page, never to the stroke's own box, so
 * any part of a stroke worked out alone comes out the same as that part of the whole stroke. The
 * stroke is worked out in tiles of [TILE] x [TILE] pixels. A tile is how much of each pixel the
 * Pencil covers; the stroke's color goes on when the tile is laid down.
 *
 * New engine (master Appendix B section 9, Drawing rule 3): a finished stroke's tiles are worked
 * out once and kept ([PencilTexture]), so a redraw for an erase or an Undo only lays them down.
 * The stroke being written is worked out only in the box that changed ([drawClip]).
 *
 * Not safe to share between threads: each thread that draws uses its own ([local]).
 */
class PencilInk {
    /** A stroke's numbers worked out once: the pen test's points after its fill-in and easing. */
    class Prep(
        val scale: Float,
        val ptPerDp: Float,
        val n: Int,
        /** Points in dp from the page's top left. */
        val x: FloatArray,
        val y: FloatArray,
        /** True where a point starts a stretch of its own: no line runs to it from the point before. */
        val brk: BooleanArray,
        /** The pen test's wf: W x press x tilt width at each point, in dp. */
        val wf: FloatArray,
        /** The width the line itself is drawn with at each point (thin tapered adds its taper); null for an even line. */
        val wg: FloatArray?,
        /** Tilt amount 0 to 1 at each point; null when the stroke is not tilted anywhere. */
        val ta: FloatArray?,
        /** How much a light touch thins the grain at each point, 0 to 1; null with pressure off. */
        val fine: FloatArray?,
        /** The dashes or dots, in page points; null for the other styles. */
        val path: Path?,
        /** The even line's points, in page points; null when the line is drawn from [wg] or is dashed. */
        val xp: FloatArray?,
        val yp: FloatArray?,
        val seed: Int,
        val fillP: Double,
        /** The stroke's box in page pixels. */
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        /** How many times the pencil passed each spot, on a quarter size grid; null when not counted. */
        val cnt: ByteArray?,
        val cw: Int,
        val ch: Int,
        val gox: Int,
        val goy: Int,
        /** Opacity as holes: the threshold for each pass count; null at 100%. */
        val holes: FloatArray?,
        /** The even line's width in points: the pen's width, times the Tilt slider's widening. */
        val evenW: Float,
        /** The pencil that was under the stroke when it was drawn; null when none, or passes are not counted. */
        val under: PencilUnder?,
        /**
         * The line is drawn from [wg], yet its full width [wf] is the same all along: the thin
         * tapered style with the Tilt slider and no pressure. Its even stretches are laid as runs.
         */
        val runs: Boolean,
        /**
         * How strongly going over a spot again fills it in and darkens it, by the stroke's
         * opacity: 1 from [BUILD_FULL] up, less below ([buildFor]).
         */
        val build: Float,
        /**
         * How many further passes over a spot bring it to full color with no bare spots and no
         * holes, by the stroke's opacity ([fullAfter]); the last of the build starts at [SOLID_FROM].
         */
        val full: Float,
        /**
         * True for the dotted style. A dot is only a spot or two of the pass grid across, so the
         * smooth read between spots gave most of a dot, everything but its very middle, a count
         * part way down to the empty spots around it, and those pixels never built to full
         * (the designer: "the dotted ones seem to keep that page texture... it seems to hit the
         * ceiling until I lift up the pen again"). A dot's passes are counted a spot wider and
         * read as the highest of the four spots around a pixel, so the whole dot builds alike.
         */
        val dots: Boolean,
    ) {
        /**
         * How far a spot passed [extra] further times is on the way to full color, 0 to 1
         * (the designer: one stroke must build to full color after a number of passes at every
         * opacity, without lifting the pen). 0 up to [SOLID_FROM], where the build was until now.
         */
        fun solid(extra: Float): Float = ((extra - SOLID_FROM) / (full - SOLID_FROM)).coerceIn(0f, 1f)

        /** Whether the pencil passed any spot in or right beside this box of page pixels more than once. */
        fun passedTwice(l: Int, t: Int, w: Int, h: Int): Boolean {
            val c = cnt ?: return false
            val x0 = (Math.floorDiv(l, GRID) - gox - 1).coerceIn(0, cw - 1)
            val x1 = (Math.floorDiv(l + w, GRID) - gox + 1).coerceIn(0, cw - 1)
            val y0 = (Math.floorDiv(t, GRID) - goy - 1).coerceIn(0, ch - 1)
            val y1 = (Math.floorDiv(t + h, GRID) - goy + 1).coerceIn(0, ch - 1)
            for (y in y0..y1) for (x in x0..x1) if (c[y * cw + x] > 1) return true
            return false
        }

        /** The pen test's cAt: a smooth read of the pass count at a page pixel. */
        fun passes(px: Int, py: Int): Float {
            val c = cnt ?: return 1f
            if (cw < 2 || ch < 2) return c[0].toFloat()
            val gx = (px / GRID.toFloat() - gox - 0.5f).coerceIn(0f, cw - 1.001f)
            val gy = (py / GRID.toFloat() - goy - 0.5f).coerceIn(0f, ch - 1.001f)
            val ix = gx.toInt()
            val iy = gy.toInt()
            val u = gx - ix
            val v = gy - iy
            val q = iy * cw + ix
            if (dots) return max(max(c[q].toInt(), c[q + 1].toInt()), max(c[q + cw].toInt(), c[q + cw + 1].toInt())).toFloat()
            return (c[q] * (1 - u) + c[q + 1] * u) * (1 - v) + (c[q + cw] * (1 - u) + c[q + cw + 1] * u) * v
        }
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
    private val lighten = PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
    private val maskLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val maskDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Lays a tile down in the stroke's color. */
    private val tilePaint = Paint()

    private val bend = Path()
    private val run = Path()
    private var baseBitmap: Bitmap? = null
    private var maskBitmap: Bitmap? = null
    private var baseCanvas: Canvas? = null
    private var maskCanvas: Canvas? = null
    private val pix = IntArray(TILE * TILE)
    private val mpix = IntArray(TILE * TILE)
    private val cross = IntArray(TILE * TILE)
    /** How much of each pixel the line itself covers, 0 to 255, without a tilted line's outer rim. */
    private val gate = IntArray(TILE * TILE)
    private val clipRect = Rect()

    // Working numbers for [prepare], one entry per pen sample, kept from one call to the next so
    // an update of a very long stroke being written makes no new arrays of the stroke's length.
    private var rawBuf = FloatArray(0)
    private var hitBuf = BooleanArray(0)
    private var takeBuf = BooleanArray(0)
    private var countBuf = IntArray(0)

    /** The paint that lays a tile down in [color]: every pixel the Pencil leaves is full color (item 18.4). */
    internal fun paintFor(color: Int): Paint {
        tilePaint.color = color or 0xFF000000.toInt()
        return tilePaint
    }

    /** The part of the canvas that can be drawn on, in the canvas's own numbers; null when there is none. */
    internal fun clipOf(canvas: Canvas): Rect? = if (canvas.getClipBounds(clipRect)) clipRect else null

    /**
     * The stroke being written: draws only the part of [s] inside [clip] (left, top, right, bottom
     * in page pixels) at [scale] pixels per point, from the page's top left at the canvas origin.
     * On a long stroke only the points that can change a pixel in that box are worked out, so the
     * work for one update does not grow with the length of the stroke.
     */
    fun drawClip(canvas: Canvas, s: PencilStroke, scale: Float, ptPerDp: Float, clip: FloatArray) {
        if (s.size == 0 || scale <= 0f || ptPerDp <= 0f) return
        val p = prepare(s, scale, ptPerDp, clip)
        val l = max(p.left, floor(clip[0]).toInt())
        val t = max(p.top, floor(clip[1]).toInt())
        val r = min(p.right, ceil(clip[2]).toInt())
        val b = min(p.bottom, ceil(clip[3]).toInt())
        if (r <= l || b <= t) return
        val paint = paintFor(s.color)
        // A big box that the stroke only runs through, as a straightened line's whole box is
        // (the designer: straightened Pencil lines moved slowly with the pen): it is worked out
        // in small tiles, and only the ones the line reaches. A tile's pixels do not depend on
        // how the box is cut up, so the ink is the same.
        val small = (r - l).toLong() * (b - t) > TILE.toLong() * TILE
        val step = if (small) SMALL_TILE else TILE
        var reach = 0f
        if (small) {
            for (i in 0 until p.n) reach = max(reach, p.wf[i])
            // Half the widest line, and room for the spots a second pass fills right beside it.
            reach = reach / 2f + 4f
        }
        val dpr = scale * ptPerDp
        var ty = t
        while (ty < b) {
            val h = min(step, b - ty)
            var tx = l
            while (tx < r) {
                val w = min(step, r - tx)
                if (!small || reaches(p, reach, tx / dpr, ty / dpr, (tx + w) / dpr, (ty + h) / dpr)) {
                    tile(p, s, tx, ty, w, h)?.let { canvas.drawBitmap(it, tx.toFloat(), ty.toFloat(), paint) }
                }
                tx += step
            }
            ty += step
        }
    }

    /** Whether any piece of the line comes within [reach] of the box, all in dp. */
    private fun reaches(p: Prep, reach: Float, dl: Float, dt: Float, dr: Float, db: Float): Boolean {
        if (p.n == 1) return !(p.x[0] + reach < dl || p.x[0] - reach > dr || p.y[0] + reach < dt || p.y[0] - reach > db)
        for (i in 1 until p.n) if (!p.brk[i] && !outside(p, i, reach, dl, dt, dr, db)) return true
        return false
    }

    /**
     * One tile of the stroke, [w] x [h] pixels with its top left at page pixel ([l], [t]): how
     * much of each pixel the Pencil covers, as a one channel picture. Null when it is empty.
     */
    internal fun tile(p: Prep, s: PencilStroke, l: Int, t: Int, w: Int, h: Int): Bitmap? {
        val base = baseBitmap ?: Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888).also {
            baseBitmap = it
            baseCanvas = Canvas(it)
        }
        val bc = baseCanvas!!
        val dpr = p.scale * p.ptPerDp
        // The tile in dp, for skipping pieces of the stroke that do not reach it.
        val dl = l / dpr
        val dt = t / dpr
        val dr = (l + w) / dpr
        val db = (t + h) / dpr

        // 1. The line itself, solid.
        bc.save()
        bc.clipRect(0f, 0f, w.toFloat(), h.toFloat())
        bc.drawColor(0, PorterDuff.Mode.SRC)
        bc.translate(-l.toFloat(), -t.toFloat())
        val path = p.path
        val xp = p.xp
        val yp = p.yp
        // The even line's pieces that reach this tile are in [bend] (step 2 lays them again).
        var evenSome = false
        if (path != null) {
            bc.scale(p.scale, p.scale)
            line.strokeWidth = s.width
            bc.drawPath(path, line)
        } else if (xp != null && yp != null) {
            // The even line runs through the midpoints between its points, as on the pen test
            // page. Only the bends that reach this tile are drawn, each as a piece of its own with
            // round ends, which covers exactly what the whole line covers there; a long stroke
            // then costs no more to draw than a short one.
            bc.scale(p.scale, p.scale)
            line.strokeWidth = p.evenW
            val n = p.n
            // Wide enough for the widest tilt layer of step 2 as well (the line's width + 2 dp).
            val reach = p.evenW / 2f + 1.5f * p.ptPerDp + 1f / p.scale + 0.01f
            val pl = l / p.scale - reach
            val pt = t / p.scale - reach
            val pr = (l + w) / p.scale + reach
            val pb = (t + h) / p.scale + reach
            val part = bend
            part.rewind()
            var some = false
            if (n == 1) {
                part.moveTo(xp[0], yp[0])
                part.lineTo(xp[0] + 0.01f, yp[0])
                some = true
            } else {
                // Bend i goes from the midpoint before point i (the first point of its stretch
                // for the first bend), around point i, to the midpoint after it; each stretch
                // ends straight on its last point.
                var sx = xp[0]
                var sy = yp[0]
                // With the Tilt slider's wide line (the designer), bends that follow each other
                // are laid as one run, which covers the same and is less work than a round end
                // on every bend. The plain line is laid bend by bend, as it always was.
                val chain = p.evenW > s.width
                var joined = false
                for (i in 1 until n) {
                    if (p.brk[i]) {
                        sx = xp[i]
                        sy = yp[i]
                        joined = false
                        continue
                    }
                    val cx = xp[i]
                    val cy = yp[i]
                    if (i == n - 1 || p.brk[i + 1]) {
                        if (!(max(sx, cx) < pl || min(sx, cx) > pr || max(sy, cy) < pt || min(sy, cy) > pb)) {
                            if (!(chain && joined)) part.moveTo(sx, sy)
                            part.lineTo(cx, cy)
                            some = true
                        }
                        joined = false
                        continue
                    }
                    val ex = (cx + xp[i + 1]) / 2f
                    val ey = (cy + yp[i + 1]) / 2f
                    if (!(max(sx, max(cx, ex)) < pl || min(sx, min(cx, ex)) > pr || max(sy, max(cy, ey)) < pt || min(sy, min(cy, ey)) > pb)) {
                        if (!(chain && joined)) part.moveTo(sx, sy)
                        part.quadTo(cx, cy, ex, ey)
                        some = true
                        joined = true
                    } else {
                        joined = false
                    }
                    sx = ex
                    sy = ey
                }
            }
            if (some) bc.drawPath(part, line)
            evenSome = some
        } else {
            val wg = p.wg!!
            bc.scale(dpr, dpr)
            if (p.n == 1) {
                bc.drawCircle(p.x[0], p.y[0], wg[0] / 2f, dot)
            } else if (p.runs) {
                // The thin tapered style with the Tilt slider (the designer: a straightened
                // tapered line was slow). Its width only changes in the taper at each end; the
                // stretch between has one width and is laid as joined runs in one path. The
                // pieces near the tile are also kept in [bend], for step 2's tilt layers.
                val all = bend
                all.rewind()
                val mid = run
                mid.rewind()
                val far = p.wf[0] / 2f + 2f
                var allJoined = false
                var midJoined = false
                var midWidth = 0f
                for (i in 1 until p.n) {
                    if (p.brk[i] || outside(p, i, far, dl, dt, dr, db)) {
                        allJoined = false
                        midJoined = false
                        continue
                    }
                    if (!allJoined) all.moveTo(p.x[i - 1], p.y[i - 1])
                    all.lineTo(p.x[i], p.y[i])
                    allJoined = true
                    evenSome = true
                    val lw = (wg[i - 1] + wg[i]) / 2f
                    if (wg[i - 1] == wg[i] && (midWidth == 0f || midWidth == lw)) {
                        midWidth = lw
                        if (!midJoined) mid.moveTo(p.x[i - 1], p.y[i - 1])
                        mid.lineTo(p.x[i], p.y[i])
                        midJoined = true
                    } else {
                        midJoined = false
                        if (outside(p, i, lw / 2f + 1f, dl, dt, dr, db)) continue
                        line.strokeWidth = lw
                        bc.drawLine(p.x[i - 1], p.y[i - 1], p.x[i], p.y[i], line)
                    }
                }
                if (midWidth > 0f) {
                    line.strokeWidth = midWidth
                    bc.drawPath(mid, line)
                }
            } else {
                for (i in 1 until p.n) {
                    if (p.brk[i]) continue
                    val lw = (wg[i - 1] + wg[i]) / 2f
                    if (outside(p, i, lw / 2f + 1f, dl, dt, dr, db)) continue
                    line.strokeWidth = lw
                    bc.drawLine(p.x[i - 1], p.y[i - 1], p.x[i], p.y[i], line)
                }
            }
        }
        bc.restore()
        val size = w * h
        // Only how much of each pixel is covered matters from here on; the color comes last.
        var any = false
        base.getPixels(pix, 0, w, 0, 0, w, h)
        for (k in 0 until size) {
            val a = pix[k] ushr 24
            pix[k] = a
            // Where the line itself is: only there can pencil under the stroke build (step 5).
            gate[k] = a
            if (a != 0) any = true
        }
        if (!any && !p.passedTwice(l, t, w, h)) return null
        val seed = p.seed
        // The stroke's places in the table of specks, two for each use (item 548).
        val at = IntArray(14) { place(seed, it) }

        // 2. Tilted parts (pen test thinOut): fewer pixels filled, in little clusters, with a ragged rim.
        val ta = p.ta
        if (ta != null && any) {
            val mc = maskStart(Color.BLACK, w, h)
            mc.save()
            mc.clipRect(0f, 0f, w.toFloat(), h.toFloat())
            mc.translate(-l.toFloat(), -t.toFloat())
            maskLine.xfermode = lighten
            if (xp != null) {
                // One width all along (the Tilt slider with no pressure; the designer): the
                // line's own path is laid once for each layer, in place of every piece of the
                // line on its own, which is what made wide tilted strokes slow.
                if (evenSome) {
                    mc.scale(p.scale, p.scale)
                    val tt = ta[0]
                    for (pass in 0 until 5) {
                        // Red: how far tilted. Green: how close to the middle of the width.
                        maskLine.color = if (pass == 0) Color.rgb((255f * tt).roundToInt(), 0, 0) else Color.rgb(0, THIN_GREEN[pass], 0)
                        maskLine.strokeWidth = (p.wf[0] * THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)) * p.ptPerDp
                        mc.drawPath(bend, maskLine)
                    }
                }
            } else if (p.runs) {
                // The thin tapered style with the Tilt slider: the tilt layers go by the full
                // width, which is the same all along, so each is the line's path laid once.
                if (evenSome) {
                    mc.scale(dpr, dpr)
                    val tt = ta[0]
                    for (pass in 0 until 5) {
                        maskLine.color = if (pass == 0) Color.rgb((255f * tt).roundToInt(), 0, 0) else Color.rgb(0, THIN_GREEN[pass], 0)
                        maskLine.strokeWidth = p.wf[0] * THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)
                        mc.drawPath(bend, maskLine)
                    }
                }
            } else {
                mc.scale(dpr, dpr)
                for (pass in 0 until 5) {
                    val frac = THIN_FRAC[pass]
                    for (i in 1 until p.n) {
                        if (p.brk[i]) continue
                        val tt = (ta[i - 1] + ta[i]) / 2f
                        if (tt <= 0f) continue
                        val lw = max(p.wf[i - 1], p.wf[i]) * frac + (if (pass == 0) 2f else 0f)
                        if (outside(p, i, lw / 2f + 1f, dl, dt, dr, db)) continue
                        // Red: how far tilted. Green: how close to the middle of the width.
                        maskLine.color = if (pass == 0) Color.rgb((255f * tt).roundToInt(), 0, 0) else Color.rgb(0, THIN_GREEN[pass], 0)
                        maskLine.strokeWidth = lw
                        mc.drawLine(p.x[i - 1], p.y[i - 1], p.x[i], p.y[i], maskLine)
                    }
                }
            }
            maskLine.xfermode = null
            mc.restore()
            maskBitmap!!.getPixels(mpix, 0, w, 0, 0, w, h)
            // A tilted line's outermost rim is thin specks, not line: pencil under the stroke
            // does not build there (the designer: the darkening went past where two lines cross).
            // The rim is the part outside 65% of the width where the stroke is tilted in full, and
            // outside 85% where it is tilted a little.
            for (k in 0 until size) {
                if (gate[k] == 0) continue
                val m = mpix[k]
                val red = (m shr 16) and 0xFF
                if (red == 0) continue
                if (((m shr 8) and 0xFF) < (if (red >= 85) THIN_GREEN[2] else THIN_GREEN[1])) gate[k] = 0
            }
            val blk = max(1, dpr.roundToInt())
            val cell = 1.2f * dpr
            for (yy in 0 until h) for (xx in 0 until w) {
                val k = yy * w + xx
                val a = pix[k]
                if (a == 0) continue
                val m = mpix[k]
                val tt = ((m shr 16) and 0xFF) / 255f
                if (tt == 0f) continue
                val core = ((m shr 8) and 0xFF) / 255f
                val px = xx + l
                val py = yy + t
                // Only the outer rim thins; the rest of the width is one even density.
                val rimA = max(0f, 1f - core / 0.25f)
                val keep = 1f - tt * 0.5f - rimA * 0.35f * min(1f, tt * 3f)
                if (vn(px, py, at[0], at[1], cell) >= keep) {
                    pix[k] = 0
                    continue
                }
                // Most specks are light; a few scattered ones stay dark.
                val dark = speck(Math.floorDiv(px, blk), Math.floorDiv(py, blk), at[2], at[3]) > 0.82
                var v = (a * (if (dark) 1.0 else 1.0 - tt * 0.5 * (0.6 + 0.4 * vn(px, py, at[4], at[5], cell)))).roundToInt()
                if (core < 0.25f) {
                    val rim = 1f - core / 0.25f
                    v = (v * (1.0 - tt * 0.6 * rim * (0.5 + 0.5 * vn(px, py, at[6], at[7], cell)))).roundToInt()
                }
                pix[k] = v
            }
        }

        // 3. A light touch (pen test fineOut): fewer pixels, and the ones left are fine single dots.
        val fine = p.fine
        if (fine != null && any) {
            val mc = maskStart(Color.BLACK, w, h)
            mc.save()
            mc.clipRect(0f, 0f, w.toFloat(), h.toFloat())
            mc.translate(-l.toFloat(), -t.toFloat())
            mc.scale(dpr, dpr)
            if (p.n == 1) {
                maskDot.xfermode = lighten
                maskDot.color = Color.rgb((255f * fine[0]).roundToInt(), 0, 0)
                mc.drawCircle(p.x[0], p.y[0], p.wf[0] / 2f + 1f, maskDot)
                maskDot.xfermode = null
            }
            maskLine.xfermode = lighten
            for (i in 1 until p.n) {
                if (p.brk[i]) continue
                val lw = max(p.wf[i - 1], p.wf[i]) + 2f
                if (outside(p, i, lw / 2f + 1f, dl, dt, dr, db)) continue
                maskLine.color = Color.rgb((255f * (fine[i - 1] + fine[i]) / 2f).roundToInt(), 0, 0)
                maskLine.strokeWidth = lw
                mc.drawLine(p.x[i - 1], p.y[i - 1], p.x[i], p.y[i], maskLine)
            }
            maskLine.xfermode = null
            mc.restore()
            maskBitmap!!.getPixels(mpix, 0, w, 0, 0, w, h)
            for (yy in 0 until h) for (xx in 0 until w) {
                val k = yy * w + xx
                val a = pix[k]
                if (a == 0) continue
                val am = ((mpix[k] shr 16) and 0xFF) / 255f
                if (am == 0f) continue
                // Up to 80% of the pixels go at the lightest touch; the ones left are a touch see-through.
                if (speck(xx + l, yy + t, at[8], at[9]) < am * 0.8) pix[k] = 0
                else pix[k] = (a * (1f - am * 0.35f)).roundToInt()
            }
        }

        // 4. Paper grain: each stroke has its own grain spots, so layers fill each other's holes.
        if (any) {
            val g = Grain.pencil
            for (yy in 0 until h) {
                val gy = Math.floorMod(yy + t + seed * 53, 96) * 96
                for (xx in 0 until w) {
                    val k = yy * w + xx
                    val a = pix[k]
                    if (a == 0) continue
                    val ga = g[gy + Math.floorMod(xx + l + seed * 37, 96)]
                    if (ga != 0) pix[k] = (a * (1f - 0.4f * ga / 255f)).roundToInt()
                }
            }
        }

        // 5. Going back over a spot in the same stroke fills its bare spots and darkens it a little
        //    (pen test crossFill). Bare spots right beside the line fill too, as on the pen test page.
        //    Pencil that was already on the page under the stroke counts as passes too, where the
        //    stroke itself goes (the designer), so writing over an earlier stroke builds the same.
        var crossed = false
        val hasUnder = p.cnt != null && underTile(p, l, t, w, h)
        // Only where the pencil passed a spot more than once, or went over earlier pencil: anywhere
        // else every pixel has one pass and this step changes nothing, so it is not walked.
        if (p.cnt != null && (hasUnder || p.passedTwice(l, t, w, h))) {
            val gaps = p.path != null
            for (yy in 0 until h) for (xx in 0 until w) {
                val k = yy * w + xx
                cross[k] = 0
                val own = p.passes(xx + l, yy + t)
                val extra = max(0f, (if (hasUnder) underPass(k, xx + l, yy + t, own) else own) - 1f) * PASS_RATE
                if (extra <= 0.05f) continue
                var a = pix[k]
                // The last of the build: every bare spot is filled by the time the spot is full.
                val g = p.solid(extra)
                // Between dashes and dots there is no line, so nothing fills in there.
                if (a < 250 && (a != 0 || !gaps) && speck(xx + l, yy + t, at[10], at[11]) < max(1.0 - (1.0 - p.fillP).pow(extra.toDouble()), g.toDouble())) {
                    a = max(a, 215)
                    pix[k] = a
                }
                if (a != 0) {
                    // The low byte is the darker second passes; the next byte is how far the spot
                    // is on the way to full color.
                    cross[k] = (a * min(1f, extra * 0.4f) * p.build).roundToInt() or ((g * 255f).roundToInt() shl 8)
                    crossed = true
                }
            }
        }

        // 6. Opacity as holes (pen test holeOut): every pixel left is full color; the slider sets
        //    how much of the stroke is holes, fewer where the pencil passed more than once.
        val holes = p.holes
        if (holes != null) {
            for (yy in 0 until h) for (xx in 0 until w) {
                val k = yy * w + xx
                if (pix[k] == 0) continue
                val c = if (p.cnt != null) {
                    val own = p.passes(xx + l, yy + t)
                    max(1f, if (hasUnder) underPass(k, xx + l, yy + t, own) else own)
                } else 1f
                val thr = holes[min(HOLE_STEPS, ((c - 1f) * PASS_RATE * 8f).roundToInt())]
                if (vn(xx + l, yy + t, at[12], at[13], dpr) >= thr) pix[k] = 0
            }
        }

        // 7. The darker second passes go over the line at 45%.
        var left = false
        for (k in 0 until size) {
            val had = pix[k]
            var a = had / 255f
            if (crossed) {
                val c = (cross[k] and 0xFF) / 255f * 0.45f
                a = a + (1f - a) * c
                // The last of the build takes what is left of the way to full color; never in a hole.
                val g = cross[k] ushr 8
                if (g != 0 && had != 0) a = a + (1f - a) * (g / 255f)
            }
            val out = (a * 255f).roundToInt().coerceIn(0, 255)
            if (out != 0) left = true
            pix[k] = out
        }
        if (!left) return null

        // 8. The area eraser's passes are wiped out of this stroke only (the designer), each in
        //    turn, with the same sums a kept tile is wiped with when the eraser goes over it later.
        s.erased?.let { passes -> for (pass in passes) wipe(pix, w, h, l, t, p.scale, pass, 0) }
        return toBitmap(pix, w, h)
    }

    // The spots of what was under the stroke ([PencilUnder]) around the tile being worked out,
    // read once for the tile so each pixel only looks them up here.
    private var underBuf = ByteArray(0)
    private var underX = 0
    private var underY = 0
    private var underW = 0
    private var underH = 0
    private var underCell = 1f

    /** Reads the spots around the tile; false when nothing was under the stroke there. */
    private fun underTile(p: Prep, l: Int, t: Int, w: Int, h: Int): Boolean {
        val u = p.under ?: return false
        // A spot in page pixels.
        val cell = p.scale * u.cell
        if (cell <= 0f) return false
        underCell = cell
        underX = floor(l / cell - 0.5f).toInt() - 1
        underY = floor(t / cell - 0.5f).toInt() - 1
        underW = floor((l + w) / cell - 0.5f).toInt() + 3 - underX
        underH = floor((t + h) / cell - 0.5f).toInt() + 3 - underY
        if (underW < 2 || underH < 2) return false
        if (underBuf.size < underW * underH) underBuf = ByteArray(underW * underH)
        val buf = underBuf
        var any = false
        for (j in 0 until underH) for (i in 0 until underW) {
            val v = u.at(underX + i, underY + j)
            buf[j * underW + i] = v.toByte()
            if (v != 0) any = true
        }
        return any
    }

    /**
     * The passes at pixel [k] of the tile, page pixel ([px], [py]): the stroke's [own], and the
     * pencil under it only where the stroke's own line is (the designer: "only what it goes over
     * gets extra shading"). The soft edge of what was under is cut at its half way mark, so the
     * build stops where the earlier line stops and does not fade on past it.
     */
    private fun underPass(k: Int, px: Int, py: Int, own: Float): Float {
        val g = gate[k]
        if (g == 0) return own
        var u = underAt(px, py)
        if (u < 1f) u = max(0f, u * 2f - 1f)
        return own + u * min(1f, own) * (g / 255f)
    }

    /** A smooth read of the passes under page pixel ([px], [py]), after [underTile]. */
    private fun underAt(px: Int, py: Int): Float {
        val gx = (px + 0.5f) / underCell - 0.5f - underX
        val gy = (py + 0.5f) / underCell - 0.5f - underY
        val ix = floor(gx).toInt().coerceIn(0, underW - 2)
        val iy = floor(gy).toInt().coerceIn(0, underH - 2)
        val fx = (gx - ix).coerceIn(0f, 1f)
        val fy = (gy - iy).coerceIn(0f, 1f)
        val b = underBuf
        val q = iy * underW + ix
        return (b[q] * (1 - fx) + b[q + 1] * fx) * (1 - fy) + (b[q + underW] * (1 - fx) + b[q + underW + 1] * fx) * fy
    }

    private fun maskStart(color: Int, w: Int, h: Int): Canvas {
        if (maskBitmap == null) {
            val m = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888)
            maskBitmap = m
            maskCanvas = Canvas(m)
        }
        val mc = maskCanvas!!
        mc.save()
        mc.clipRect(0f, 0f, w.toFloat(), h.toFloat())
        mc.drawColor(color, PorterDuff.Mode.SRC)
        mc.restore()
        return mc
    }

    /** Whether the piece from point i - 1 to point i, padded by [reach] dp, lies wholly outside the tile. */
    private fun outside(p: Prep, i: Int, reach: Float, dl: Float, dt: Float, dr: Float, db: Float): Boolean {
        val ax = p.x[i - 1]
        val ay = p.y[i - 1]
        val bx = p.x[i]
        val by = p.y[i]
        return max(ax, bx) + reach < dl || min(ax, bx) - reach > dr || max(ay, by) + reach < dt || min(ay, by) - reach > db
    }

    /**
     * Works out a stroke's numbers. With [clip] (a box in page pixels) on a long stroke, only the
     * stretches of the stroke that can change a pixel in that box are worked out: every piece of
     * the line that reaches the box, plus enough of the line before and after each one for the
     * pressure easing and the end of the stroke to come out as in the whole stroke.
     */
    internal fun prepare(s: PencilStroke, scale: Float, ptPerDp: Float, clip: FloatArray?): Prep {
        val dpr = scale * ptPerDp
        val w = s.width / ptPerDp
        val style = s.style
        val sp = if (style < 2) s.pressure else null
        // Tilt works only on the solid and thin tapered styles (item 18.5).
        val tilts = style < 2 && s.tilt != null && s.lean != null
        val st = if (tilts) s.tilt else null
        val sl = if (tilts) s.lean else null
        val n0 = s.size
        // Distance along the pen samples, in dp.
        if (rawBuf.size < n0) {
            val room = max(n0, rawBuf.size * 2)
            rawBuf = FloatArray(room)
            hitBuf = BooleanArray(room)
            takeBuf = BooleanArray(room)
            countBuf = IntArray(room)
        }
        val raw = rawBuf
        raw[0] = 0f
        for (i in 1 until n0) raw[i] = raw[i - 1] + hypot(s.xs[i] - s.xs[i - 1], s.ys[i] - s.ys[i - 1]) / ptPerDp
        val total = raw[n0 - 1]
        // The stroke's ink never reaches further from its points than this (pen test: the stroke's box).
        val pad = w * 1.5f + 8f

        // Which pen samples to work out: all of them, or only those near the box.
        var take: BooleanArray? = null
        if (clip != null && n0 > LOCAL_FROM && style < 2) {
            // How near a piece of the line must come to the box to change a pixel in it: as far
            // as this stroke's ink reaches ([reach]: half its widest line, plus the spots a
            // second pass fills beside it), and 2 dp to spare. (The old engine took the whole
            // box pad here, 1.5 x width + 10 dp, which on a stroke that goes over the same place
            // again and again brought in several times more of the line for every update; the designer,
            // Build 94: lag on a stroke drawn for a minute.)
            val m = (if (fixedTilt(s) > 0f) reach(s, ptPerDp) else reach(s.width, sp != null, topTilt(s), s.tiltStart, ptPerDp)) + 2f * ptPerDp
            val bl = clip[0] / scale - m
            val bt = clip[1] / scale - m
            val br = clip[2] / scale + m
            val bb = clip[3] / scale + m
            val hit = hitBuf
            java.util.Arrays.fill(hit, 0, n0, false)
            for (i in 1 until n0) {
                val ax = s.xs[i - 1]
                val ay = s.ys[i - 1]
                val bx = s.xs[i]
                val by = s.ys[i]
                if (max(ax, bx) < bl || min(ax, bx) > br || max(ay, by) < bt || min(ay, by) > bb) continue
                hit[i - 1] = true
                hit[i] = true
            }
            // Around each piece that reaches the box, this much of the line each way is worked out
            // too: the eased-off tip (up to max(10, 4 x width) dp) and the pressure easing, which
            // has faded to nothing after 80 dp.
            // With no pressure recorded there is nothing to ease: a point's ink then depends only
            // on the direction of travel, which looks 3 filled-in points each way (under 12 dp).
            val around = if (sp != null) max(10f, w * 4f) + 80f else 14f
            val t = takeBuf
            var until = -1f
            for (i in 0 until n0) {
                if (hit[i]) until = raw[i] + around
                t[i] = raw[i] <= until
            }
            var from = Float.MAX_VALUE
            for (i in n0 - 1 downTo 0) {
                if (hit[i]) from = raw[i] - around
                if (raw[i] >= from) t[i] = true
            }
            take = t
        }

        // Points every 2 px between pen samples, with pressure and tilt eased in between, so a
        // quick stroke changes smoothly along the line and never in one step.
        val counts = countBuf
        var n = 0
        for (i in 0 until n0) {
            if (take != null && !take[i]) continue
            counts[i] = if (i > 0 && (take == null || take[i - 1])) max(1, floor((raw[i] - raw[i - 1]) / 2f).toInt()) else 1
            n += counts[i]
        }
        val x = FloatArray(n)
        val y = FloatArray(n)
        val len = FloatArray(n)
        // True where a point starts a stretch of its own: no line runs to it from the point before.
        val brk = BooleanArray(n)
        val pr = if (sp != null) FloatArray(n) else null
        val tl = if (st != null) FloatArray(n) else null
        val az = if (sl != null) FloatArray(n) else null
        var k = 0
        for (i in 0 until n0) {
            if (take != null && !take[i]) continue
            if (!(i > 0 && (take == null || take[i - 1]))) {
                x[k] = s.xs[i] / ptPerDp
                y[k] = s.ys[i] / ptPerDp
                len[k] = raw[i]
                brk[k] = true
                if (pr != null) pr[k] = sp!![i]
                if (tl != null) tl[k] = st!![i]
                if (az != null) az[k] = Math.toRadians(sl!![i].toDouble()).toFloat()
                k++
                continue
            }
            val c = counts[i]
            val ax = s.xs[i - 1] / ptPerDp
            val ay = s.ys[i - 1] / ptPerDp
            val bx = s.xs[i] / ptPerDp
            val by = s.ys[i] / ptPerDp
            var dz = 0f
            var a0 = 0f
            if (az != null) {
                a0 = Math.toRadians(sl!![i - 1].toDouble()).toFloat()
                dz = Math.toRadians(sl[i].toDouble()).toFloat() - a0
                while (dz > PI) dz -= (2 * PI).toFloat()
                while (dz < -PI) dz += (2 * PI).toFloat()
            }
            for (q in 1..c) {
                val f = q.toFloat() / c
                val e = f * f * (3f - 2f * f)
                x[k] = ax + (bx - ax) * f
                y[k] = ay + (by - ay) * f
                len[k] = raw[i - 1] + (raw[i] - raw[i - 1]) * f
                if (pr != null) pr[k] = sp!![i - 1] + (sp[i] - sp[i - 1]) * e
                if (tl != null) tl[k] = st!![i - 1] + (st[i] - st[i - 1]) * e
                if (az != null) az[k] = a0 + dz * e
                k++
            }
        }
        // Pressure eased along the line, forward and back, so a sudden press spreads over about 25 px.
        if (pr != null && n > 1) {
            val fw = FloatArray(n)
            val bw = FloatArray(n)
            for (i in 0 until n) {
                fw[i] = if (brk[i]) pr[i] else {
                    val g = 1f - exp(-hypot(x[i] - x[i - 1], y[i] - y[i - 1]) / 10f)
                    fw[i - 1] + (pr[i] - fw[i - 1]) * g
                }
            }
            for (i in n - 1 downTo 0) {
                bw[i] = if (i == n - 1 || brk[i + 1]) pr[i] else {
                    val g = 1f - exp(-hypot(x[i] - x[i + 1], y[i] - y[i + 1]) / 10f)
                    bw[i + 1] + (pr[i] - bw[i + 1]) * g
                }
            }
            for (i in 0 until n) pr[i] = (fw[i] + bw[i]) / 2f
        }

        // The firm, full line comes in with a light press: full at about 0.28 (item 19).
        val press = FloatArray(n) { if (pr != null) 0.3f + 0.95f * min(1f, pr[it] / 0.28f) else 1f }
        // Where the pen eases off at the end, the last stretch keeps the line's grain and narrows to
        // a fine dark point instead of a round pale dot. (When the end of the stroke is not among
        // the points worked out, none of them is in that last stretch.)
        var prF = pr
        val endTaken = take == null || take[n0 - 1]
        if (pr != null && n > 2 && n0 > 1 && endTaken) {
            val tail = min(total * 0.4f, max(10f, w * 4f))
            var j = n - 1
            while (j > 0 && !brk[j] && len[j] > total - tail) j--
            val ps = pr[j]
            if (pr[n - 1] < ps * 0.85f) {
                val f = FloatArray(n) { if (it > j) max(pr[it], ps) else pr[it] }
                prF = f
                for (i in j until n) {
                    val v = 0.3f + 0.95f * min(1f, f[i] / 0.28f)
                    press[i] = if (i <= j) v else {
                        val t = ((total - len[i]) / tail).coerceIn(0f, 1f)
                        v * (0.12f + 0.88f * sqrt(t))
                    }
                }
            }
        }

        // Tilt (item 18.5): 0 below the start angle, in two held steps up to 1 at 75 degrees. The
        // tilted lead touches as an oval pointing the way the pen leans, so moving across the lean
        // gives the full width and moving along it stays narrow.
        var ta: FloatArray? = null
        val tw = FloatArray(n) { 1f }
        if (tl != null && az != null && s.tiltStart < TILT_MAX) {
            val a = s.tiltStart
            val b = a + (TILT_MAX - a) * 0.6f
            val amounts = FloatArray(n) { MID * step(a, tl[it]) + (1f - MID) * step(b, tl[it]) }
            var top = 0f
            for (v in amounts) top = max(top, v)
            if (top > 0f) ta = amounts
            for (i in 0 until n) {
                // The direction of travel, over 3 points each way (never across a break).
                var i0 = i
                var i1 = i
                for (q in 0 until 3) {
                    if (i0 > 0 && !brk[i0]) i0--
                    if (i1 < n - 1 && !brk[i1 + 1]) i1++
                }
                val dir = if (i0 == i1) 1f else {
                    val th = atan2(y[i1] - y[i0], x[i1] - x[i0])
                    0.2f + 0.8f * abs(sin(th - az[i]))
                }
                tw[i] = 1f + 3.5f * amounts[i] * dir
            }
        }
        // The Tilt slider (the designer): one tilt amount for the whole stroke, at the full width
        // whichever way the pen moves. The look is the pen tilt's own, at that amount.
        val fixed = fixedTilt(s)
        if (fixed > 0f) {
            ta = FloatArray(n) { fixed }
            java.util.Arrays.fill(tw, 1f + 3.5f * fixed)
        }
        val wf = FloatArray(n) { w * press[it] * tw[it] }

        // The line itself: thin tapered narrows over max(10 px, 3 x width) at each end; a tilted or
        // pressed solid line follows its widths; anything else is one even line, or dashes or dots.
        var wg: FloatArray? = null
        var path: Path? = null
        var evenX: FloatArray? = null
        var evenY: FloatArray? = null
        if (style == BallpointLine.TAPERED) {
            val tlen = max(10f, w * 3f)
            wg = FloatArray(n) {
                val t = min(1f, min(len[it] / tlen, (total - len[it]) / tlen))
                wf[it] * 0.6f * (0.18f + 0.82f * sqrt(max(0f, t)))
            }
        } else if (style == BallpointLine.SOLID && ((tl != null && anyTilt(s)) || pr != null)) {
            wg = wf
        } else {
            val xp = FloatArray(n) { x[it] * ptPerDp }
            val yp = FloatArray(n) { y[it] * ptPerDp }
            if (style == BallpointLine.DASHED || style == BallpointLine.DOTTED) {
                path = BallpointLine.dashedPath(xp, yp, n, s.width, ptPerDp, style)
            } else {
                evenX = xp
                evenY = yp
            }
        }

        // The stroke's box, as on the pen test page: the points padded by 1.5 x width + 8 px.
        val box = s.pointsBox()
        val left = floor((box[0] / ptPerDp - pad) * dpr).toInt()
        val top = floor((box[1] / ptPerDp - pad) * dpr).toInt()
        val right = ceil((box[2] / ptPerDp + pad) * dpr).toInt()
        val bottom = ceil((box[3] / ptPerDp + pad) * dpr).toInt()

        // Each stroke has its own seed, taken from where it starts, so it never changes.
        val sx = (s.xs[0] * 100f).roundToInt()
        val sy = (s.ys[0] * 100f).roundToInt()
        val seed = (((sx * 73856093) xor (sy * 19349663)).toLong() and 0xFFFFFFFFL).rem(9973L).toInt()

        // How many times the pencil passed each spot (solid and thin tapered only). The stroke is
        // walked on a quarter size grid pinned to the page; a spot counts a new pass only when the
        // pencil comes back after moving on at least a quarter of the stroke's width (see gap
        // below), so the tip of a zigzag's turn is never counted twice. The grid covers the stroke's box, or just the box being
        // drawn when only the points near it were worked out.
        var cnt: ByteArray? = null
        var cw = 0
        var ch = 0
        var gl = left
        var gt = top
        var gr = right
        var gb = bottom
        if (take != null && clip != null) {
            val m = ceil((pad + 2f) * dpr).toInt() + 2 * GRID
            gl = max(left, floor(clip[0]).toInt() - m)
            gt = max(top, floor(clip[1]).toInt() - m)
            gr = min(right, ceil(clip[2]).toInt() + m)
            gb = min(bottom, ceil(clip[3]).toInt() + m)
        }
        val gox = Math.floorDiv(gl, GRID)
        val goy = Math.floorDiv(gt, GRID)
        // As on the pen test page, a stroke of fewer than 3 filled-in points is not counted.
        var filled = 1
        for (i in 1 until n0) filled += max(1, floor((raw[i] - raw[i - 1]) / 2f).toInt())
        if (style >= 2 && filled >= 3 && gr > gl && gb > gt) {
            // The dashed and dotted styles (the designer: they must lay color down the way the
            // other two do): only the dashes or dots themselves count, each one once for a spot.
            cw = max(1, ceil((gr - gl) / GRID.toFloat()).toInt() + 2)
            ch = max(1, ceil((gb - gt) / GRID.toFloat()).toInt() + 2)
            val c = ByteArray(cw * ch)
            val seen = IntArray(cw * ch) { -1 }
            val bits = DashBits.of(s.xs, s.ys, n0, s.width, ptPerDp, style)
            // Points to spots of the grid.
            val kp = scale / GRID
            // A dot's count reaches 0.71 of a spot further, so every pixel of the dot has a counted
            // spot among the four around it ([Prep.dots]).
            val r = max(s.width * 0.5f * kp, 0.71f) + (if (style == BallpointLine.DOTTED) 0.71f else 0f)
            var d = -1
            for (i in 0 until bits.n) {
                if (i == 0 || bits.start[i]) {
                    d++
                    continue
                }
                val ax = bits.xs[i - 1] * kp - gox
                val ay = bits.ys[i - 1] * kp - goy
                val bx = bits.xs[i] * kp - gox
                val by = bits.ys[i] * kp - goy
                val steps = max(1, ceil(hypot(bx - ax, by - ay) / 0.5f).toInt())
                for (j in 0..steps) {
                    val f = j.toFloat() / steps
                    val gx = ax + (bx - ax) * f
                    val gy = ay + (by - ay) * f
                    val xa = max(0, floor(gx - r).toInt())
                    val xb = min(cw - 1, ceil(gx + r).toInt())
                    val ya = max(0, floor(gy - r).toInt())
                    val yb = min(ch - 1, ceil(gy + r).toInt())
                    for (yy in ya..yb) for (xx in xa..xb) {
                        val dx = xx + 0.5f - gx
                        val dy = yy + 0.5f - gy
                        if (dx * dx + dy * dy > r * r) continue
                        val q = yy * cw + xx
                        if (seen[q] != d) {
                            seen[q] = d
                            if (c[q] < 40) c[q]++
                        }
                    }
                }
            }
            cnt = c
        } else if (style < 2 && filled >= 3 && gr > gl && gb > gt) {
            cw = max(1, ceil((gr - gl) / GRID.toFloat()).toInt() + 2)
            ch = max(1, ceil((gb - gt) / GRID.toFloat()).toInt() + 2)
            val last = FloatArray(cw * ch) { -1e9f }
            val c = ByteArray(cw * ch)
            // Which way the pencil was going when a spot last counted a pass (0, 0: not known).
            val wentX = FloatArray(cw * ch)
            val wentY = FloatArray(cw * ch)
            val kk = dpr / GRID
            // The room a spot counts for is the line as it is drawn. Thin tapered draws a thinner
            // line than the pen's width; counted at the full width, two parts of a stroke that
            // only came close were taken as crossing, and the gap between them filled in
            // (the designer: the line "reaches out and touches" a nearby line).
            val thin: FloatArray? = if (style == BallpointLine.TAPERED) wg else null
            for (i in 1 until n) {
                if (brk[i]) continue
                val seg = len[i] - len[i - 1]
                val steps = max(1, ceil(seg * kk / 0.5f).toInt())
                val wd = wf[i]
                val full = wd * 0.5f * kk
                // Never less than 0.71 of a spot (unless the full width is), so a fine line still
                // reaches the middle of a spot at every step and real crossings are counted.
                val r = if (thin != null) max(thin[i] * 0.5f * kk, min(full, 0.71f)) else full
                // How far the pencil must have moved on before a spot counts again. Two widths
                // until Build 123; the designer: going back over a line while holding the pen
                // started building "more towards the middle", not "over where we just were"
                // (the build began a width and a half from the turn). Now a quarter width, and
                // never less than two spots of the grid (a step is half a spot), so only a
                // wobble of the hand is not a pass. The tip of the turn, which the pencil never
                // leaves, is still one pass. Never more than the two widths it was.
                val gap = min(wd * 2f, max(wd * 0.25f, 2f * GRID / dpr))
                // Turning back (the designer, Build 124: "Better, but not completely fixed"; the
                // end where the pen turned was still lighter, about a width long, since the
                // pencil never leaves the spots there). A spot the pencil is still on counts a
                // new pass when the pencil is now going the other way than when the spot last
                // counted. The way it is going is taken over the last stretch of the line (as
                // long as [gap], at most 10 dp, which the points worked out for one box always
                // have behind them), and only when the pen really moved that far, so a pen held
                // still or a wobble never counts.
                var goX = 0f
                var goY = 0f
                run {
                    val reachBack = min(gap, 10f)
                    var k = i
                    while (k > 0 && !brk[k] && len[i] - len[k] < reachBack) k--
                    if (len[i] - len[k] >= reachBack * 0.999f) {
                        val vx = x[i] - x[k]
                        val vy = y[i] - y[k]
                        val v = hypot(vx, vy)
                        if (v >= reachBack * 0.5f) {
                            goX = vx / v
                            goY = vy / v
                        }
                    }
                }
                val going = goX != 0f || goY != 0f
                for (j in 1..steps) {
                    val f = j.toFloat() / steps
                    val gx = (x[i - 1] + (x[i] - x[i - 1]) * f) * kk - gox
                    val gy = (y[i - 1] + (y[i] - y[i - 1]) * f) * kk - goy
                    val along = len[i - 1] + seg * f
                    val xa = max(0, floor(gx - r).toInt())
                    val xb = min(cw - 1, ceil(gx + r).toInt())
                    val ya = max(0, floor(gy - r).toInt())
                    val yb = min(ch - 1, ceil(gy + r).toInt())
                    for (yy in ya..yb) for (xx in xa..xb) {
                        val dx = xx + 0.5f - gx
                        val dy = yy + 0.5f - gy
                        if (dx * dx + dy * dy > r * r) continue
                        val q = yy * cw + xx
                        val came = along - last[q] > gap
                        val back = !came && going && goX * wentX[q] + goY * wentY[q] < TURN_BACK
                        if (came || back) {
                            if (c[q] < 40) c[q]++
                            wentX[q] = goX
                            wentY[q] = goY
                        }
                        last[q] = along
                    }
                }
            }
            cnt = c
        }

        // Opacity is the color's alpha byte (Appendix B section 13 rule 2.1). After one pass about
        // that share of the stroke is left; each return pass leaves more: 1 - (1 - opacity)^passes.
        var holes: FloatArray? = null
        val alpha = s.color ushr 24
        val full = fullAfter(alpha / 255f) - 1f
        if (alpha < 255) {
            val a1 = (alpha / 255.0).coerceIn(0.05, 1.0)
            // The holes close the rest of the way over the last of the build, and are gone when
            // the spot is full (2 is past any noise level, so no pixel is a hole).
            holes = FloatArray(HOLE_STEPS + 1) { q ->
                val want = min(1.0, 1.0 - (1.0 - a1).pow(1.0 + q / 8.0))
                val g = ((q / 8f - SOLID_FROM) / (full - SOLID_FROM)).coerceIn(0f, 1f)
                if (g >= 1f) 2f else threshold(want + (1.0 - want) * g).toFloat()
            }
        }
        // Going over a spot again builds by the opacity (the designer: at the lower opacities "it
        // builds too dark too fast"; "a shading multiplier... based on the opacity number selected
        // and how many times it was drawn over"). The passes still add up as they did; how much
        // each one fills in and darkens is scaled by this.
        val build = buildFor(alpha / 255f)
        val light = prF
        return Prep(
            scale, ptPerDp, n, x, y, brk, wf, wg, ta,
            if (light != null) FloatArray(n) { ((0.16f - light[it]) / 0.13f).coerceIn(0f, 1f) } else null,
            path, evenX, evenY, seed, (0.85 - 0.35 * (tiltStep(s) / TILT_STEPS.toDouble())) * build, left, top, right, bottom,
            cnt, cw, ch, gox, goy, holes,
            s.width * (1f + 3.5f * fixed),
            if (cnt != null) s.under else null,
            fixed > 0f && pr == null && wg != null,
            build,
            full,
            style == BallpointLine.DOTTED,
        )
    }

    /** The pen test's eased step around [edge] degrees, 6 degrees wide. */
    private fun step(edge: Float, v: Float): Float {
        val u = ((v - (edge - 3f)) / 6f).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    /** The noise level under which about [want] of the pixels fall (pen test thrOf). */
    private fun threshold(want: Double): Double {
        var lo = 0.0
        var hi = 1.0
        repeat(22) {
            val t = (lo + hi) / 2
            if (3 * t * t - 2 * t * t * t < want) lo = t else hi = t
        }
        return (lo + hi) / 2
    }

    /**
     * A pixel's random number, the same every time, 0 up to 1, read from [SPECKS] at the spot
     * [x], [y] moved by [ox], [oy] (a stroke's own place in the table for one use, [place]).
     * The chip reads the same table at the same spots ([PencilChip]), so a stroke's specks fall
     * on the same pixels whichever of the two works it out (item 548).
     */
    private fun speck(x: Int, y: Int, ox: Int, oy: Int): Double =
        SPECKS[(((y + oy) and (SPECK_SIDE - 1)) * SPECK_SIDE) or ((x + ox) and (SPECK_SIDE - 1))] / 65536.0

    /** Clumpy noise: smooth noise on a grid of [cell] pixels, so specks come out as little clusters. */
    private fun vn(px: Int, py: Int, ox: Int, oy: Int, cell: Float): Double {
        val gx = px / cell
        val gy = py / cell
        val ix = floor(gx).toInt()
        val iy = floor(gy).toInt()
        var fx = (gx - ix).toDouble()
        var fy = (gy - iy).toDouble()
        fx = fx * fx * (3 - 2 * fx)
        fy = fy * fy * (3 - 2 * fy)
        val a = speck(ix, iy, ox, oy)
        val b = speck(ix + 1, iy, ox, oy)
        val e = speck(ix, iy + 1, ox, oy)
        val f = speck(ix + 1, iy + 1, ox, oy)
        val top = a + (b - a) * fx
        return top + ((e + (f - e) * fx) - top) * fy
    }

    companion object {
        /** The side of [SPECKS]. */
        internal const val SPECK_SIDE = 256

        /**
         * The table of random numbers the specks come from: [SPECK_SIDE] x [SPECK_SIDE], each 0
         * to 65535, the same table every time. It repeats over the page; each stroke reads it
         * from a place of its own ([place]).
         */
        internal val SPECKS: IntArray by lazy {
            val r = java.util.Random(20481L)
            IntArray(SPECK_SIDE * SPECK_SIDE) { (r.nextInt(256) shl 8) or r.nextInt(256) }
        }

        /** Where in [SPECKS] a stroke reads for its use number [k], so each stroke and each use has its own specks. */
        internal fun place(seed: Int, k: Int): Int {
            var n = seed * 374761393 + k * 668265263
            n = (n xor (n ushr 13)) * 1274126177
            return (n xor (n ushr 16)) and (SPECK_SIDE - 1)
        }

        /** As far as the pen can lean (the designer). */
        const val TILT_MAX = 75f

        /** The middle tilt look: width 1 + 3.5 x MID = 2.25, half of the full 4.5. */
        private const val MID = 1.25f / 3.5f

        /** A tile's size in pixels. */
        const val TILE = 256

        /** The tile size for a big box the stroke only runs through ([drawClip]). */
        private const val SMALL_TILE = 64

        /**
         * How much a second pass fills goes by the stroke's steepest lean, in this many steps, so a
         * stroke being written is only drawn again as a whole when the lean reaches a new step.
         */
        private const val TILT_STEPS = 8

        /** From this many pen samples on, a stroke drawn only in part has only that part worked out. */
        private const val LOCAL_FROM = 24

        /** The pass count grid: one spot per 4 x 4 pixels. */
        internal const val GRID = 4

        /**
         * Turning back: the pencil counts as going the other way when its direction and the one
         * a spot last counted with are more than about 135 degrees apart (their dot product).
         */
        const val TURN_BACK = -0.7f
        internal val THIN_FRAC = floatArrayOf(1f, 0.85f, 0.65f, 0.45f, 0.25f)
        internal val THIN_GREEN = intArrayOf(0, 60, 120, 185, 255)

        private val locals = ThreadLocal<PencilInk>()

        /** This thread's own PencilInk. */
        fun local(): PencilInk = locals.get() ?: PencilInk().also { locals.set(it) }

        /** The tilt amount, 0 to 1, for a lean of [tilt] degrees with "Tilt starts at" [start]. */
        private fun amount(tilt: Float, start: Float): Float {
            val a = start
            val b = a + (TILT_MAX - a) * 0.6f
            val ua = ((tilt - (a - 3f)) / 6f).coerceIn(0f, 1f)
            val ub = ((tilt - (b - 3f)) / 6f).coerceIn(0f, 1f)
            return MID * ua * ua * (3f - 2f * ua) + (1f - MID) * ub * ub * (3f - 2f * ub)
        }

        /** The stroke's steepest lean in degrees; 0 when it records no tilt. */
        private fun topTilt(s: PencilStroke): Float {
            val tl = if (s.style < 2 && s.lean != null) s.tilt else null
            if (tl == null) return 0f
            var top = 0f
            for (i in 0 until s.size) top = max(top, tl[i])
            return top
        }

        /** The step (see TILT_STEPS) that a steepest lean of [top] degrees puts a stroke in. */
        fun tiltStep(top: Float, start: Float): Int =
            if (start >= TILT_MAX) 0 else floor(amount(top, start) * TILT_STEPS).toInt().coerceIn(0, TILT_STEPS)

        /** From this opacity up, going over a spot again builds in full, as it always did. */
        private const val BUILD_FULL = 0.6f

        /**
         * The share of the full build at [opacity] (0 to 1): 1 from 60% up, then falling away
         * faster than the opacity does: about 3/4 at 50%, 1/2 at 40%, 1/3 at 30%, 1/5 at 20% and
         * 1/15 at 10%. Starting numbers, for the designer to tune by eye.
         */
        fun buildFor(opacity: Float): Float =
            if (opacity >= BUILD_FULL) 1f else (opacity.coerceAtLeast(0f) / BUILD_FULL).toDouble().pow(1.5).toFloat()

        /**
         * Up to this many further passes over a spot the build is as it was through Build 105;
         * from here the spot goes the rest of the way to full color ([Prep.solid]).
         */
        internal const val SOLID_FROM = 2.5f

        /**
         * How much of a pass each pass after the first counts for in the build (the designer, on
         * Build 106: "it goes into dark too easy. Like there's no middle"). At a half, full color
         * takes about 9 passes at 100%, 15 at 60%, 23 at 30% and 35 at 10%. A starting number, for
         * The designer to tune; the pass counts are kept up to 40 (80 with what is under) so it can be reached.
         */
        internal const val PASS_RATE = 0.5f

        /** The opacity's holes are worked out for up to 20 further passes, in eighths of a pass. */
        internal const val HOLE_STEPS = 160

        /**
         * How many passes over a spot, the first one counted, make it full color with no spots at
         * [opacity] (0 to 1): 5 at 100%, 8 at 60%, 12 at 30%, 18 at 10%, straight lines between.
         * Starting numbers, for the designer to tune by eye.
         */
        fun fullAfter(opacity: Float): Float {
            val o = opacity.coerceIn(0.1f, 1f)
            return when {
                o >= 0.6f -> 8f - 3f * (o - 0.6f) / 0.4f
                o >= 0.3f -> 12f - 4f * (o - 0.3f) / 0.3f
                else -> 18f - 6f * (o - 0.1f) / 0.2f
            }
        }

        /**
         * The Tilt slider's amount for [s], 0 to 1 (the designer); 0 when it was not drawn with
         * the slider, or its style has no tilt, or it carries the pen's own tilt.
         */
        fun fixedTilt(s: PencilStroke): Float =
            if (s.style < 2 && s.tilt == null && s.level > 0f) min(1f, s.level) else 0f

        /** The step that [s]'s steepest lean, or its Tilt slider amount, puts it in; 0 when it is not tilted. */
        fun tiltStep(s: PencilStroke): Int {
            val fixed = fixedTilt(s)
            return if (fixed > 0f) floor(fixed * TILT_STEPS).toInt().coerceIn(0, TILT_STEPS) else tiltStep(topTilt(s), s.tiltStart)
        }

        /**
         * Whether a steepest lean of [top] degrees is past the start of the tilt look, which eases
         * in from 3 degrees before the "Tilt starts at" angle.
         */
        fun anyTilt(top: Float, start: Float): Boolean = start < TILT_MAX && top > start - 3f

        /** Whether the pen was tilted past the start of the tilt look anywhere in the stroke. */
        fun anyTilt(s: PencilStroke): Boolean =
            fixedTilt(s) > 0f || (s.tilt != null && anyTilt(topTilt(s), s.tiltStart))

        /**
         * How far the ink of [s] can reach past its points, in points, for the live stroke's
         * redraw box: half the widest the line gets (1.25 times the width with a firm press, 4.5
         * times where the pen is tilted), plus 3.5 dp for the spots a second pass fills right
         * beside the line.
         */
        fun reach(s: PencilStroke, ptPerDp: Float): Float {
            val firm = if (s.style < 2 && s.pressure != null) 1.25f else 1f
            val fixed = fixedTilt(s)
            val lean = if (fixed > 0f) 1f + 3.5f * fixed else if (s.style < 2 && s.tilt != null) 4.5f else 1f
            return s.width * firm * lean / 2f + 3.5f * ptPerDp
        }

        /**
         * [reach] for a stroke being written, from what is known of it so far: its steepest lean
         * of [top] degrees (0 when it records no tilt) and whether it records pressure.
         */
        fun reach(width: Float, pressed: Boolean, top: Float, start: Float, ptPerDp: Float): Float {
            val firm = if (pressed) 1.25f else 1f
            val lean = if (start < TILT_MAX) 1f + 3.5f * amount(top, start) else 1f
            return width * firm * lean / 2f + 3.5f * ptPerDp
        }

        /**
         * How far a stroke's box reaches past its points, in points: the pen test's 1.5 x width +
         * 8 px. Nothing of the stroke is ever drawn outside it.
         */
        fun boxPad(width: Float, ptPerDp: Float): Float = width * 1.5f + 8f * ptPerDp

        /**
         * Half of the ink's widest reach at each point, in points, for the eraser (item 23): the
         * pen's width, times up to 4.5 where the pen was tilted.
         */
        fun halfWidths(s: PencilStroke): FloatArray {
            val tl = if (s.style < 2 && s.lean != null) s.tilt else null
            // A firm press draws up to 1.25 times the width (0.3 + 0.95 x pressure).
            val firm = if (s.style < 2 && s.pressure != null) 1.25f else 1f
            val fixed = fixedTilt(s)
            if (fixed > 0f) return FloatArray(s.size) { s.width * firm * (1f + 3.5f * fixed) / 2f }
            if (tl == null || s.tiltStart >= TILT_MAX) return FloatArray(s.size) { s.width * firm / 2f }
            return FloatArray(s.size) { s.width * firm * (1f + 3.5f * amount(tl[it], s.tiltStart)) / 2f }
        }

        /**
         * Wipes one pass of the area eraser ([pass]: the radius, then x, y pairs, in points) out
         * of a tile's pixels ([a], 0 to 255 each, [w] x [h], top left at page pixel ([l], [t])),
         * from the pass's point [from] on. Each piece of the pass takes its turn: a pixel under
         * the eraser's circle goes, with a one pixel soft edge. Plain sums, so a tile worked out
         * anew and a kept tile wiped later come out the same. Returns whether any pixel changed.
         */
        fun wipe(a: IntArray, w: Int, h: Int, l: Int, t: Int, scale: Float, pass: FloatArray, from: Int): Boolean {
            val points = (pass.size - 1) / 2
            if (points < 1) return false
            val r = pass[0] * scale
            var changed = false
            var k = if (points == 1) 0 else max(0, min(from, points - 2))
            while (k < points) {
                val ax = pass[1 + 2 * k] * scale - l
                val ay = pass[2 + 2 * k] * scale - t
                val last = k == points - 1
                val bx = if (last) ax else pass[3 + 2 * k] * scale - l
                val by = if (last) ay else pass[4 + 2 * k] * scale - t
                // A pass of one point is a dot; otherwise the last point only ends the last piece.
                if (last && points > 1) break
                val x0 = max(0, floor(min(ax, bx) - r - 1f).toInt())
                val x1 = min(w - 1, ceil(max(ax, bx) + r + 1f).toInt())
                val y0 = max(0, floor(min(ay, by) - r - 1f).toInt())
                val y1 = min(h - 1, ceil(max(ay, by) + r + 1f).toInt())
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                for (yy in y0..y1) {
                    val py = yy + 0.5f
                    val row = yy * w
                    for (xx in x0..x1) {
                        val v = a[row + xx]
                        if (v == 0) continue
                        val px = xx + 0.5f
                        val f = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
                        val d = hypot(px - (ax + dx * f), py - (ay + dy * f))
                        val cover = (r - d + 0.5f).coerceIn(0f, 1f)
                        if (cover <= 0f) continue
                        a[row + xx] = (v * (1f - cover) + 0.5f).toInt()
                        changed = true
                    }
                }
                k++
            }
            return changed
        }

        /** A one channel picture from [a] (0 to 255 for each pixel, row by row). */
        fun toBitmap(a: IntArray, w: Int, h: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
            val rb = bitmap.rowBytes
            val bytes = ByteArray(rb * h)
            for (yy in 0 until h) {
                val row = yy * rb
                val src = yy * w
                for (xx in 0 until w) bytes[row + xx] = a[src + xx].toByte()
            }
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
            return bitmap
        }

        /** The pixels of a one channel picture, 0 to 255 each, row by row. */
        fun pixelsOf(bitmap: Bitmap): IntArray {
            val w = bitmap.width
            val h = bitmap.height
            val rb = bitmap.rowBytes
            val bytes = ByteArray(rb * h)
            bitmap.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
            val out = IntArray(w * h)
            for (yy in 0 until h) {
                val row = yy * rb
                val dst = yy * w
                for (xx in 0 until w) out[dst + xx] = bytes[row + xx].toInt() and 0xFF
            }
            return out
        }
    }
}

/** One kept tile of a Pencil stroke; [bitmap] goes when memory for tiles runs out. */
class PencilTile(@Volatile var bitmap: Bitmap?, val l: Int, val t: Int)

/**
 * A finished Pencil stroke's texture at one size of the page (master Appendix B section 9, Drawing
 * rule 3): its numbers are worked out once, and each tile is worked out the first time it is
 * needed and then kept, so a redraw only lays the tiles down.
 *
 * All kept tiles together stay under about 96 MB ([budget]); the one used longest ago goes first
 * and is worked out again if it is ever needed. A stroke the area eraser went over shares its
 * numbers and its untouched tiles with the stroke before the pass ([carved]), so neither an erase
 * nor its Undo works the texture out again.
 */
class PencilTexture internal constructor(
    val stroke: PencilStroke,
    val scale: Float,
    val ptPerDp: Float,
    private var prep: PencilInk.Prep?,
) {
    private val tiles = HashMap<Long, PencilTile>()
    private val empty = HashSet<Long>()

    private fun key(tx: Int, ty: Int): Long = (ty.toLong() shl 32) or (tx.toLong() and 0xFFFFFFFFL)

    private fun prep(ink: PencilInk): PencilInk.Prep = synchronized(this) {
        prep ?: ink.prepare(stroke, scale, ptPerDp, null).also { prep = it }
    }

    /** The stroke's numbers, worked out once, for the chip to work the stroke's texture out from (item 545). */
    internal fun numbers(ink: PencilInk): PencilInk.Prep = prep(ink)

    /** Whether any tile of this texture has been worked out. */
    internal fun begun(): Boolean = synchronized(this) { tiles.isNotEmpty() || empty.isNotEmpty() }

    /**
     * Takes the stroke's texture as the chip worked it out (item 547): [bytes] is a one channel
     * picture, [rowBytes] to a row, that holds the stroke's whole box with its top left at
     * [x], [y]. It is cut into the same tiles [draw] makes; a tile already kept stays.
     */
    internal fun adopt(p: PencilInk.Prep, bytes: ByteArray, rowBytes: Int, x: Int, y: Int) {
        val size = PencilInk.TILE
        for (ty in Math.floorDiv(p.top, size)..Math.floorDiv(p.bottom - 1, size)) {
            for (tx in Math.floorDiv(p.left, size)..Math.floorDiv(p.right - 1, size)) {
                val k = key(tx, ty)
                if (synchronized(this) { k in empty || tiles.containsKey(k) }) continue
                val tl = max(tx * size, p.left)
                val tt = max(ty * size, p.top)
                val w = min((tx + 1) * size, p.right) - tl
                val h = min((ty + 1) * size, p.bottom) - tt
                if (w <= 0 || h <= 0) continue
                val from = (y + tt - p.top) * rowBytes + (x + tl - p.left)
                var any = false
                scan@ for (yy in 0 until h) {
                    val row = from + yy * rowBytes
                    for (xx in 0 until w) if (bytes[row + xx].toInt() != 0) {
                        any = true
                        break@scan
                    }
                }
                if (!any) {
                    synchronized(this) { empty.add(k) }
                    continue
                }
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
                val rb = bitmap.rowBytes
                val out = ByteArray(rb * h)
                for (yy in 0 until h) System.arraycopy(bytes, from + yy * rowBytes, out, yy * rb, w)
                bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(out))
                val made = PencilTile(bitmap, tl, tt)
                synchronized(this) { tiles[k] = made }
                budget.put(made, made)
            }
        }
    }

    /**
     * Lays the stroke's tiles on [canvas], whose origin is the page's top left, in pixels. With
     * no canvas, every tile is only worked out and kept, so laying them down later takes no time.
     */
    fun draw(canvas: Canvas?, ink: PencilInk) {
        val clip = if (canvas != null) ink.clipOf(canvas) ?: return else null
        val p = prep(ink)
        val l = if (clip != null) max(p.left, clip.left) else p.left
        val t = if (clip != null) max(p.top, clip.top) else p.top
        val r = if (clip != null) min(p.right, clip.right) else p.right
        val b = if (clip != null) min(p.bottom, clip.bottom) else p.bottom
        if (r <= l || b <= t) return
        val size = PencilInk.TILE
        val paint = ink.paintFor(stroke.color)
        for (ty in Math.floorDiv(t, size)..Math.floorDiv(b - 1, size)) {
            for (tx in Math.floorDiv(l, size)..Math.floorDiv(r - 1, size)) {
                val k = key(tx, ty)
                val found = synchronized(this) { if (k in empty) EMPTY else tiles[k] }
                if (found === EMPTY) continue
                val kept = found?.bitmap
                if (found != null && kept != null) {
                    // Used just now: the last to go.
                    budget.get(found)
                    canvas?.drawBitmap(kept, found.l.toFloat(), found.t.toFloat(), paint)
                    continue
                }
                val tl = max(tx * size, p.left)
                val tt = max(ty * size, p.top)
                val w = min((tx + 1) * size, p.right) - tl
                val h = min((ty + 1) * size, p.bottom) - tt
                if (w <= 0 || h <= 0) continue
                val bitmap = ink.tile(p, stroke, tl, tt, w, h)
                if (bitmap == null) {
                    synchronized(this) { empty.add(k) }
                    continue
                }
                val made = PencilTile(bitmap, tl, tt)
                synchronized(this) { tiles[k] = made }
                budget.put(made, made)
                canvas?.drawBitmap(bitmap, tl.toFloat(), tt.toFloat(), paint)
            }
        }
    }

    /**
     * The texture of this stroke after one more pass of the area eraser: [next] is the same
     * stroke with [pass] (the radius, then x, y pairs, in points) wiped out from the pass's point
     * [from] on. The numbers and every tile the pass does not reach are shared; a tile it reaches
     * is copied and wiped, so this texture stays as it is for Undo.
     */
    fun carved(next: PencilStroke, pass: FloatArray, from: Int): PencilTexture {
        val out = PencilTexture(next, scale, ptPerDp, synchronized(this) { prep })
        val points = (pass.size - 1) / 2
        if (points < 1) return out
        val first = if (points == 1) 0 else max(0, min(from, points - 2))
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in first until points) {
            x0 = min(x0, pass[1 + 2 * i])
            y0 = min(y0, pass[2 + 2 * i])
            x1 = max(x1, pass[1 + 2 * i])
            y1 = max(y1, pass[2 + 2 * i])
        }
        val reach = pass[0] * scale + 2f
        val bl = floor(x0 * scale - reach).toInt()
        val bt = floor(y0 * scale - reach).toInt()
        val br = ceil(x1 * scale + reach).toInt()
        val bb = ceil(y1 * scale + reach).toInt()
        val kept: Map<Long, PencilTile> = synchronized(this) {
            out.empty.addAll(empty)
            HashMap(tiles)
        }
        for ((k, tile) in kept) {
            val bitmap = tile.bitmap ?: continue
            val hit = tile.l < br && tile.l + bitmap.width > bl && tile.t < bb && tile.t + bitmap.height > bt
            if (!hit) {
                out.tiles[k] = tile
                continue
            }
            val a = PencilInk.pixelsOf(bitmap)
            if (!PencilInk.wipe(a, bitmap.width, bitmap.height, tile.l, tile.t, scale, pass, first)) {
                out.tiles[k] = tile
                continue
            }
            val wiped = PencilTile(PencilInk.toBitmap(a, bitmap.width, bitmap.height), tile.l, tile.t)
            out.tiles[k] = wiped
            budget.put(wiped, wiped)
        }
        return out
    }

    /**
     * The texture of this stroke after several passes of the area eraser at once (one
     * touch's passes, wiped when the touch ends): [next] is the same stroke with each of
     * [passes] wiped out, the pass at place i from its point [froms] at i on. [carved]'s own
     * steps for each pass in turn, with each tile read once and written once: the numbers and
     * every tile no pass reaches are shared, and a tile a pass changes is copied and wiped, so
     * this texture stays as it is for Undo.
     */
    fun carvedAll(next: PencilStroke, passes: List<FloatArray>, froms: IntArray): PencilTexture {
        val out = PencilTexture(next, scale, ptPerDp, synchronized(this) { prep })
        // Each pass's first point to wipe from, and the box of pixels it can reach (null: no points).
        val firsts = IntArray(passes.size)
        val boxes = arrayOfNulls<IntArray>(passes.size)
        for (i in passes.indices) {
            val pass = passes[i]
            val points = (pass.size - 1) / 2
            if (points < 1) continue
            val first = if (points == 1) 0 else max(0, min(froms[i], points - 2))
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (k in first until points) {
                x0 = min(x0, pass[1 + 2 * k])
                y0 = min(y0, pass[2 + 2 * k])
                x1 = max(x1, pass[1 + 2 * k])
                y1 = max(y1, pass[2 + 2 * k])
            }
            val reach = pass[0] * scale + 2f
            firsts[i] = first
            boxes[i] = intArrayOf(
                floor(x0 * scale - reach).toInt(),
                floor(y0 * scale - reach).toInt(),
                ceil(x1 * scale + reach).toInt(),
                ceil(y1 * scale + reach).toInt(),
            )
        }
        val kept: Map<Long, PencilTile> = synchronized(this) {
            out.empty.addAll(empty)
            HashMap(tiles)
        }
        for ((k, tile) in kept) {
            val bitmap = tile.bitmap ?: continue
            var a: IntArray? = null
            var changed = false
            for (i in passes.indices) {
                val box = boxes[i] ?: continue
                val hit = tile.l < box[2] && tile.l + bitmap.width > box[0] && tile.t < box[3] && tile.t + bitmap.height > box[1]
                if (!hit) continue
                val pix = a ?: PencilInk.pixelsOf(bitmap).also { a = it }
                if (PencilInk.wipe(pix, bitmap.width, bitmap.height, tile.l, tile.t, scale, passes[i], firsts[i])) changed = true
            }
            val pix = a
            if (!changed || pix == null) {
                out.tiles[k] = tile
                continue
            }
            val wiped = PencilTile(PencilInk.toBitmap(pix, bitmap.width, bitmap.height), tile.l, tile.t)
            out.tiles[k] = wiped
            budget.put(wiped, wiped)
        }
        return out
    }

    companion object {
        private val EMPTY = PencilTile(null, 0, 0)

        /** Every kept tile, the one used longest ago first to go; about 96 MB of them at most. */
        private val budget = object : LruCache<PencilTile, PencilTile>(96 * 1024 * 1024) {
            override fun sizeOf(key: PencilTile, value: PencilTile) = value.bitmap?.allocationByteCount ?: 1
            override fun entryRemoved(evicted: Boolean, key: PencilTile, oldValue: PencilTile, newValue: PencilTile?) {
                // The strokes that share this tile work it out again when they next need it.
                if (newValue == null) oldValue.bitmap = null
            }
        }

        /** Android is low on memory: every kept tile goes. */
        fun lowMemory() = budget.evictAll()
    }
}

/**
 * A Pencil stroke's kept texture, for the size of the page it was last drawn at. Turning the
 * tablet changes that size; the texture is then worked out once for the new one.
 */
class PencilKeep(val stroke: PencilStroke, @Volatile private var texture: PencilTexture? = null) {
    private fun textureFor(scale: Float, ptPerDp: Float): PencilTexture {
        val now = texture
        if (now != null && now.scale == scale && now.ptPerDp == ptPerDp) return now
        return PencilTexture(stroke, scale, ptPerDp, null).also { texture = it }
    }

    /** Lays the stroke down at [scale] pixels per point, from the page's top left at the canvas origin. */
    fun draw(canvas: Canvas, scale: Float, ptPerDp: Float) {
        if (scale <= 0f || ptPerDp <= 0f || stroke.size == 0) return
        textureFor(scale, ptPerDp).draw(canvas, PencilInk.local())
    }

    /** The stroke's numbers at [scale] pixels per point, for the chip to work the stroke's texture out from (item 545). */
    internal fun numbers(scale: Float, ptPerDp: Float, ink: PencilInk): PencilInk.Prep = textureFor(scale, ptPerDp).numbers(ink)

    /** Keeps the texture the chip worked out from [p], this keep's own numbers ([numbers]). */
    internal fun adopt(p: PencilInk.Prep, bytes: ByteArray, rowBytes: Int, x: Int, y: Int) {
        val now = texture
        if (now != null && now.scale == p.scale && now.ptPerDp == p.ptPerDp) now.adopt(p, bytes, rowBytes, x, y)
    }

    /** Whether the texture, if there is one, is for [scale]. */
    internal fun sized(scale: Float, ptPerDp: Float): Boolean {
        val now = texture
        return now == null || (now.scale == scale && now.ptPerDp == ptPerDp)
    }

    /** Whether tiles are already worked out for [scale]: the stroke is then laid down from them. */
    internal fun begun(scale: Float, ptPerDp: Float): Boolean {
        val now = texture
        return now != null && now.scale == scale && now.ptPerDp == ptPerDp && now.begun()
    }

    /** Works the whole texture out for [scale] now, so the stroke goes on its page at once later. */
    fun warm(scale: Float, ptPerDp: Float) {
        if (scale <= 0f || ptPerDp <= 0f || stroke.size == 0) return
        textureFor(scale, ptPerDp).draw(null, PencilInk.local())
    }

    /**
     * The keep of [next], which is this stroke with more of the area eraser's passes wiped out
     * of it. When exactly the last pass grew, or one pass was added, the kept texture is carried
     * over and only wiped; anything else and the texture is worked out anew when first drawn.
     */
    fun carved(next: PencilStroke): PencilKeep {
        val now = texture ?: return PencilKeep(next)
        val was = stroke.erased ?: emptyList()
        val list = next.erased ?: return PencilKeep(next)
        // Whether the last pass this stroke had has more points in [next].
        val grew = was.isNotEmpty() && list.size >= was.size && list[was.size - 1].size > was[was.size - 1].size
        return when {
            // One touch of the eraser that left the stroke and came back to it:
            // more than one pass at once, each wiped in turn.
            list.size > was.size + 1 || (list.size == was.size + 1 && grew) -> {
                if (was.isNotEmpty() && list[was.size - 1].size < was[was.size - 1].size) return PencilKeep(next)
                val passes = ArrayList<FloatArray>(list.size - was.size + 1)
                val froms = ArrayList<Int>(list.size - was.size + 1)
                if (grew) {
                    passes += list[was.size - 1]
                    froms += (was[was.size - 1].size - 1) / 2 - 1
                }
                for (k in was.size until list.size) {
                    passes += list[k]
                    froms += 0
                }
                PencilKeep(next, now.carvedAll(next, passes, froms.toIntArray()))
            }
            list.size == was.size + 1 -> PencilKeep(next, now.carved(next, list[list.size - 1], 0))
            list.size == was.size && was.isNotEmpty() -> {
                val before = was[was.size - 1]
                val after = list[list.size - 1]
                if (after.size <= before.size) PencilKeep(next)
                else PencilKeep(next, now.carved(next, after, (before.size - 1) / 2 - 1))
            }
            else -> PencilKeep(next)
        }
    }
}
