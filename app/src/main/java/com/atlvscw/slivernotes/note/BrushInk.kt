package com.atlvscw.slivernotes.note

import android.graphics.Path
import com.atlvscw.slivernotes.proto.Stroke
import kotlin.math.hypot
import kotlin.math.min

/**
 * The Smooth Paintbrush's ink (master item 18.3.1; the designer: set sizes and a Taper slider in
 * place of pressure and tilt). Its own numbers; the shape is built the way the Fountain's is, a
 * circle at every point and the shape around each two (FountainInk.outline), which is only called,
 * never changed.
 *
 * 1. Width: 3.37 dp at size 1 to 27.5 dp at size 15, in even steps (the designer: size 1 half
 *    of what it first was, the biggest as it was). That width is saved as the stroke's width;
 *    the ink is never wider.
 * 2. Taper (1 to 5): how far each end comes to a point, as a share of the width: 4, 2.75, 1.75 and
 *    0.9 widths for steps 1 to 4 (starting numbers, the designer's to tune). Step 5 has no taper: an
 *    even stroke with round ends. The tip is 4% of the width, and the width eases out from it
 *    (fast at first, then gently to full), so the ends are long smooth points with no corner.
 * 3. A stroke shorter than both its tapers tapers over half its length each way, so it still
 *    comes to a point at both ends. A tap is a round dot as wide as the brush.
 * 4. One even color: the opacity is the color's alpha byte, laid down once for the whole stroke.
 *    No pressure is used or kept.
 */
object BrushInk {
    /** How far each end's taper runs for Taper step [step], in widths (0: no taper). */
    private val TAPER_WIDTHS = floatArrayOf(4f, 2.75f, 1.75f, 0.9f, 0f)

    /** The tip of a taper, as a share of the full width. */
    private const val TIP = 0.04f

    /**
     * The Smooth brush's width in points for [level] (1 to 100). The designer: size 1 is half of
     * what it was (for finer detail), size 15 stays as it was, and the sizes between step evenly.
     */
    fun widthPt(level: Int, ptPerDp: Float): Float {
        val t = (level.coerceIn(1, 100) - 1) / 99f
        return (THINNEST_DP + (THICKEST_DP - THINNEST_DP) * t) * ptPerDp
    }

    /** Size 1: half of Build 135's (6.57 + 15.43 / 100 dp, times 1.0025). */
    private const val THINNEST_DP = 3.37f

    /** Size 15: as in Build 135 (22 dp times 1.25). */
    private const val THICKEST_DP = 27.5f

    /** How far each end tapers, in points, for a stroke [width] wide drawn with Taper [step]. */
    fun taperLength(width: Float, step: Int): Float = width * TAPER_WIDTHS[step.coerceIn(1, Pens.BRUSH_TAPERS) - 1]

    /** The step a saved stroke was drawn with (3, the slider's start, if it kept none). */
    fun stepOf(s: Stroke): Int = if (s.taper in 1..Pens.BRUSH_TAPERS) s.taper else 3

    /**
     * Half the ink's width at a point [l] along a stroke [total] long, [width] wide, with each end
     * tapering over [len].
     */
    fun halfAt(l: Float, total: Float, len: Float, width: Float): Float {
        if (len <= 0f || total <= 0f) return width / 2f
        // A short stroke tapers over half of itself each way.
        val run = min(len, total / 2f)
        val t = min(1f, min(l / run, (total - l) / run)).coerceIn(0f, 1f)
        val e = 1f - (1f - t) * (1f - t)
        return width * (TIP + (1f - TIP) * e) / 2f
    }

    /** Half the ink's width at points [from] until [n], written into [out]. */
    fun halves(xs: FloatArray, ys: FloatArray, n: Int, width: Float, len: Float, from: Int, out: FloatArray) {
        if (n == 0) return
        var total = 0f
        for (i in 1 until n) total += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        var l = 0f
        for (i in 0 until n) {
            if (i > 0) l += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (i < from) continue
            out[i] = halfAt(l, total, len, width)
        }
    }

    /** A saved stroke's points, in points. */
    fun pointsOf(s: Stroke): Pair<FloatArray, FloatArray> {
        val n = min(s.dxCount, s.dyCount)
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
        return xs to ys
    }

    /** A saved stroke's half widths at its points. */
    fun halvesOf(s: Stroke, xs: FloatArray, ys: FloatArray): FloatArray {
        val out = FloatArray(xs.size)
        val len = taperLength(s.width, stepOf(s))
        if (s.length > 0f && TexturedInk.hasParts(s, xs.size)) {
            // A stroke that holds only parts of itself (item 661): each point is as wide as it
            // was in the whole stroke, by how far along that stroke it lies.
            val along = alongOf(s, xs, ys)
            for (i in out.indices) out[i] = halfAt(along[i], s.length, len, s.width)
            return out
        }
        halves(xs, ys, xs.size, s.width, len, 0, out)
        return out
    }

    /**
     * How far along the whole stroke each of a saved stroke's points lies, added up the way
     * [halves] adds it. In a stroke that holds only parts of itself, each part goes on from the
     * place kept with it.
     */
    fun alongOf(s: Stroke, xs: FloatArray, ys: FloatArray): FloatArray {
        val n = xs.size
        val out = FloatArray(n)
        if (TexturedInk.hasParts(s, n)) {
            var from = 0
            for (p in s.partsList) {
                var l = if (p.first) 0f else p.walked
                for (i in from until from + p.points) {
                    if (i > from) l += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                    out[i] = l
                }
                from += p.points
            }
            return out
        }
        var l = 0f
        for (i in 0 until n) {
            if (i > 0) l += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            out[i] = l
        }
        return out
    }

    /** How long a saved stroke is, or was when whole, added up the way [halves] adds it. */
    fun lengthOf(s: Stroke, xs: FloatArray, ys: FloatArray): Float {
        if (s.length > 0f && TexturedInk.hasParts(s, xs.size)) return s.length
        var total = 0f
        for (i in 1 until xs.size) total += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        return total
    }

    /** True at each point of a saved stroke that starts a part of it; null for a whole stroke. */
    fun startsOf(s: Stroke, n: Int): BooleanArray? {
        if (!TexturedInk.hasParts(s, n)) return null
        val starts = BooleanArray(n)
        var at = 0
        for (p in s.partsList) {
            starts[at] = true
            at += p.points
        }
        return starts
    }

    /**
     * Where the area eraser went over the stroke (Stroke.erased, item 23: only the ink under the
     * circle goes), as one shape times [unit], or null when it never did. Each pass is a circle at
     * each of its points and the shape around each two.
     */
    fun erasedShape(s: Stroke, unit: Float): Path? {
        if (s.erasedCount == 0) return null
        val path = Path()
        for (pass in s.erasedList) {
            val n = min(pass.dxCount, pass.dyCount)
            if (n == 0) continue
            val xs = FloatArray(n)
            val ys = FloatArray(n)
            var x = 0
            var y = 0
            for (i in 0 until n) {
                x += pass.getDx(i)
                y += pass.getDy(i)
                xs[i] = x / 100f
                ys[i] = y / 100f
            }
            val r = FloatArray(n) { pass.radius }
            FountainInk.outline(path, xs, ys, r, 0, n, unit)
        }
        return if (path.isEmpty) null else path
    }
}
