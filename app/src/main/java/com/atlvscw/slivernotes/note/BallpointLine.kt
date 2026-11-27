package com.atlvscw.slivernotes.note

import android.graphics.Path
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The Ballpoint's four line styles (items 8.3, 18.0), with the numbers of the pen test page
 * (pen_reference/Sliver_Pen_Test.html). Everything is in page points; the pen test's pixels are dp.
 *
 * 1. Solid: one even line ([InkShapes]).
 * 2. Thin tapered: 0.6 x the width, tapering over max(10 dp, 3 x width) at each end.
 * 3. Dashed: dashes 3 x width + 2 dp long with gaps of 2.2 x width + 2 dp, round ends.
 * 4. Dotted: round dots every 2 x width + 2 dp.
 *
 * The dashes and dots are laid along the line by distance from its start. The line is the same
 * curve the solid style draws (through the midpoints between pen samples), worked out here in
 * short straight bits, so the dashes sit in the same place on the live layer, on the page, in
 * every size the page is drawn at, and for the eraser.
 */
object BallpointLine {
    // Brought back as it was in the engine taken out in Build 82 (commit cb94fde); only the two
    // eraser helpers at the end now work on plain points (handoff item 105, step 6).
    const val SOLID = 0
    const val TAPERED = 1
    const val DASHED = 2
    const val DOTTED = 3

    /** The thin tapered style is 0.6 of the pen's width. */
    const val TAPER_WIDTH = 0.6f

    /** The thin tapered style's ends taper over this length. */
    fun taperLength(width: Float, ptPerDp: Float): Float = max(10f * ptPerDp, width * 3f)

    fun isDashed(style: Int): Boolean = style == DASHED || style == DOTTED

    /** The length of one dash (a dot is a dash too short to see, with round ends). */
    fun dash(style: Int, width: Float, ptPerDp: Float): Float =
        if (style == DASHED) width * 3f + 2f * ptPerDp else 0.01f * ptPerDp

    /** From the start of one dash or dot to the start of the next. */
    fun period(style: Int, width: Float, ptPerDp: Float): Float =
        dash(style, width, ptPerDp) + (if (style == DASHED) width * 2.2f else width * 2f) + 2f * ptPerDp

    /** A curve is drawn in straight bits that stay within this many points of it. */
    private const val FLAT = 0.02f

    /**
     * Piece [i] (1 to n - 1) of the line through the first [n] points, into [out] as start,
     * control and end (x, y each). Pieces 1 to n - 2 are curves from one midpoint between samples
     * to the next; the last piece is straight, to the last point. A piece never changes once the
     * point after it exists, so a growing stroke only ever changes its last piece.
     */
    fun piece(xs: FloatArray, ys: FloatArray, n: Int, i: Int, out: FloatArray) {
        val sx = if (i == 1) xs[0] else (xs[i - 1] + xs[i]) / 2f
        val sy = if (i == 1) ys[0] else (ys[i - 1] + ys[i]) / 2f
        out[0] = sx
        out[1] = sy
        if (i < n - 1) {
            out[2] = xs[i]
            out[3] = ys[i]
            out[4] = (xs[i] + xs[i + 1]) / 2f
            out[5] = (ys[i] + ys[i + 1]) / 2f
        } else {
            out[4] = xs[i]
            out[5] = ys[i]
            out[2] = (sx + out[4]) / 2f
            out[3] = (sy + out[5]) / 2f
        }
    }

    /** How many straight bits a piece is drawn in. */
    private fun bits(p: FloatArray): Int {
        val bend = hypot(p[0] - 2f * p[2] + p[4], p[1] - 2f * p[3] + p[5])
        return ceil(sqrt(bend / (4f * FLAT))).toInt().coerceIn(1, 24)
    }

    /**
     * Goes along piece [p], which starts [arc] points from the line's start, handing each straight
     * bit to [to] if given. Returns the distance from the line's start at the piece's end.
     */
    fun walk(p: FloatArray, arc: Float, to: Dasher?): Float {
        val k = bits(p)
        var px = p[0]
        var py = p[1]
        var a = arc
        for (q in 1..k) {
            val t = q.toFloat() / k
            val u = 1f - t
            val x = u * u * p[0] + 2f * u * t * p[2] + t * t * p[4]
            val y = u * u * p[1] + 2f * u * t * p[3] + t * t * p[5]
            val len = hypot(x - px, y - py)
            to?.bit(px, py, x, y, a, len)
            a += len
            px = x
            py = y
        }
        return a
    }

    /** Lays the dashes or dots of a line into a path, one straight bit of the line at a time. */
    class Dasher(private val out: Path) {
        private var dash = 1f
        private var period = 2f
        private var dotted = false

        /** A dash runs on from the bit before. */
        private var open = false

        fun start(style: Int, width: Float, ptPerDp: Float) {
            dash = BallpointLine.dash(style, width, ptPerDp)
            period = BallpointLine.period(style, width, ptPerDp)
            dotted = style == DOTTED
            open = false
        }

        /** The next bit does not follow on from the last one given. */
        fun breakLine() {
            open = false
        }

        /** A straight bit from (ax, ay) to (bx, by), [len] long, starting [a0] along the line. */
        fun bit(ax: Float, ay: Float, bx: Float, by: Float, a0: Float, len: Float) {
            if (len <= 0f) return
            val a1 = a0 + len
            val dx = (bx - ax) / len
            val dy = (by - ay) / len
            var k = floor(a0 / period).toInt()
            if (dotted) {
                // A dot wherever the distance along the line is a whole number of periods.
                if (k * period < a0) k++
                while (k * period < a1) {
                    val d = k * period - a0
                    val x = ax + dx * d
                    val y = ay + dy * d
                    out.moveTo(x, y)
                    out.lineTo(x + 0.01f, y)
                    k++
                }
                return
            }
            var runsOn = false
            while (true) {
                val ds = k * period
                if (ds >= a1) break
                val de = ds + dash
                if (de > a0) {
                    val from = max(a0, ds)
                    val to = min(a1, de)
                    if (!(open && from <= a0)) out.moveTo(ax + dx * (from - a0), ay + dy * (from - a0))
                    out.lineTo(ax + dx * (to - a0), ay + dy * (to - a0))
                    runsOn = de > a1
                }
                k++
            }
            open = runsOn
        }
    }

    /** The whole dashed or dotted line through the points, as a path to stroke with round ends. */
    fun dashedPath(xs: FloatArray, ys: FloatArray, n: Int, width: Float, ptPerDp: Float, style: Int): Path {
        val path = Path()
        if (n == 0) return path
        if (n == 1) {
            path.moveTo(xs[0], ys[0])
            path.lineTo(xs[0] + 0.01f, ys[0])
            return path
        }
        val dasher = Dasher(path)
        dasher.start(style, width, ptPerDp)
        val p = FloatArray(6)
        var arc = 0f
        for (i in 1 until n) {
            piece(xs, ys, n, i, p)
            arc = walk(p, arc, dasher)
        }
        return path
    }

    /** A line filled in for the eraser: its points and each point's distance from the line's start. */
    class Fine(val xs: FloatArray, val ys: FloatArray, val arcs: FloatArray)

    /**
     * For the eraser: the line through the first [n] points as it is drawn, as points no more than
     * [step] apart along it, with each point's distance from the line's start, so what is left
     * after an erase can keep its dashes where they were. The end of every straight bit of the
     * line is a point too, so a line through these points turns exactly where the drawn line
     * turns, however sharp the turn.
     */
    fun onLine(sx: FloatArray, sy: FloatArray, n: Int, step: Float): Fine {
        if (n < 2) return Fine(sx.copyOf(n), sy.copyOf(n), FloatArray(n))
        val xs = FloatList()
        val ys = FloatList()
        val arcs = FloatList()
        xs.add(sx[0])
        ys.add(sy[0])
        arcs.add(0f)
        var next = step
        var arc = 0f
        val p = FloatArray(6)
        for (i in 1 until n) {
            piece(sx, sy, n, i, p)
            val k = bits(p)
            var px = p[0]
            var py = p[1]
            for (q in 1..k) {
                val t = q.toFloat() / k
                val u = 1f - t
                val x = u * u * p[0] + 2f * u * t * p[2] + t * t * p[4]
                val y = u * u * p[1] + 2f * u * t * p[3] + t * t * p[5]
                val len = hypot(x - px, y - py)
                if (len > 0f) {
                    val end = arc + len
                    while (next < end) {
                        val f = (next - arc) / len
                        xs.add(px + (x - px) * f)
                        ys.add(py + (y - py) * f)
                        arcs.add(next)
                        next += step
                    }
                    if (end > arcs.last()) {
                        xs.add(x)
                        ys.add(y)
                        arcs.add(end)
                    }
                    next = end + step
                    arc = end
                }
                px = x
                py = y
            }
        }
        return Fine(xs.toArray(), ys.toArray(), arcs.toArray())
    }

    /**
     * For the eraser: the part of [fine] from [from] to [to] along the line, between its points
     * [a] and [b] (b not included), as the points of a new stroke (x's, then y's). Its two ends
     * are placed exactly, between the points on either side.
     *
     * A stroke's line runs through the midpoints between its points, which rounds off a sharp
     * turn and so makes the line a little shorter there. To keep the new stroke's dashes where
     * they were, a point where the line turns by more than 10 degrees is written twice, which
     * makes the line pass exactly through it.
     */
    fun part(fine: Fine, a: Int, b: Int, from: Float, to: Float): Pair<FloatArray, FloatArray> {
        val arcs = fine.arcs
        var i = a
        while (i < b - 1 && arcs[i + 1] <= from) i++
        var j = b - 1
        while (j > a && arcs[j - 1] >= to) j--
        val xs = FloatList()
        val ys = FloatList()
        fun at(v: Float, lo: Int) {
            val hi = min(lo + 1, b - 1)
            val span = arcs[hi] - arcs[lo]
            val f = if (span > 0f) ((v - arcs[lo]) / span).coerceIn(0f, 1f) else 0f
            xs.add(fine.xs[lo] + (fine.xs[hi] - fine.xs[lo]) * f)
            ys.add(fine.ys[lo] + (fine.ys[hi] - fine.ys[lo]) * f)
        }
        at(from, i)
        for (m in i + 1..j - 1) {
            xs.add(fine.xs[m])
            ys.add(fine.ys[m])
        }
        if (to > from) at(to, max(a, j - 1))
        val px = xs.toArray()
        val py = ys.toArray()
        val outX = FloatList()
        val outY = FloatList()
        for (m in px.indices) {
            outX.add(px[m])
            outY.add(py[m])
            if (m == 0 || m == px.size - 1) continue
            val ux = px[m] - px[m - 1]
            val uy = py[m] - py[m - 1]
            val vx = px[m + 1] - px[m]
            val vy = py[m + 1] - py[m]
            val lu = hypot(ux, uy)
            val lv = hypot(vx, vy)
            if (lu > 0f && lv > 0f && (ux * vx + uy * vy) / (lu * lv) < SHARP_TURN) {
                outX.add(px[m])
                outY.add(py[m])
            }
        }
        return outX.toArray() to outY.toArray()
    }

    /** The cosine of 10 degrees. */
    private const val SHARP_TURN = 0.9848f

    /** A list of numbers that grows, without a boxed object for each one. */
    private class FloatList {
        private var v = FloatArray(64)
        private var n = 0

        fun add(x: Float) {
            if (n == v.size) v = v.copyOf(n * 2)
            v[n++] = x
        }

        fun last(): Float = v[n - 1]

        fun toArray(): FloatArray = v.copyOf(n)
    }
}
