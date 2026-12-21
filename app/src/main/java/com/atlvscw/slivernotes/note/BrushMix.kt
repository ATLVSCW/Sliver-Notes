package com.atlvscw.slivernotes.note

import android.graphics.Canvas
import android.graphics.Paint
import com.atlvscw.slivernotes.proto.BrushMix as BrushMixRecord
import com.atlvscw.slivernotes.proto.Stroke
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Paint mixing for the Smooth Paintbrush (master item 18.3.4; the designer), with the numbers of
 * the Paintbrush test page (the design, pen_reference/Sliver_Paintbrush_Test.html, wetBrush):
 *
 * 1. The brush carries 16 strips of paint across its width, all the picked color when the pen
 *    comes down. Lifting the pen cleans the brush: every stroke starts over.
 * 2. Dabs are laid along the stroke, one every 17% of the brush's width there (never closer than
 *    0.75 dp). At each dab every strip takes a little of the color under that strip: 10% spread
 *    over 3 dabs, each strip a little faster or slower (70% to 130%), times how solid the paint
 *    under it is. So only the side of the brush that touched a color changes, and the mix runs on
 *    as a streak for the rest of the stroke; it never drifts back.
 * 3. The first brush width of a stroke keeps the picked color; pickup then eases in over half a
 *    width.
 * 4. Colors blend as a straight average. The strips' colors blend smoothly across the width and
 *    along the stroke.
 * 5. What is under the brush is read from the page's own picture, as it was before this stroke:
 *    a stroke never picks up from itself.
 *
 * The colors are kept with the stroke as rows ([BrushMixRecord]): the 16 strips at one place
 * along the stroke. So a stroke stays as it was drawn whatever happens later to the paint under
 * it, and it is never worked out again when the note opens. A stroke that picked up nothing keeps
 * no rows and is drawn as with Paint mixing off.
 *
 * This file is the mixing's own; nothing here is used by any other pen.
 */
object BrushMix {
    /** Strips of paint across the brush. */
    const val LANES = 16

    /** A dab's 16 strips reach this much past the ink's edge, in dp; the ink's outline trims it. */
    const val MARGIN_DP = 1.5f

    /** How far from either end of a stroke [width] wide, tapering over [taper], a row is measured as an end's row. */
    fun zoneOf(width: Float, taper: Float): Float = taper + width

    /** How far ahead and behind a row looks for round ink that reaches wider than its own, in half widths of the ink there. */
    const val END_SCAN = 1.25f

    /** The dabs start and end this much past the round ends of the stroke, in dp. */
    const val EXT_DP = 2f

    /** Dabs are never closer than this, in dp. */
    const val STEP_MIN_DP = 0.75f

    /** A dab every this share of the brush's width where the dab is. */
    const val STEP_WIDTH = 0.17f

    /** A row of colors is kept at least this far from the last, in dp. Between rows the colors blend. */
    const val ROW_GAP_DP = 2f

    /** Between two rows the brush turns no more than this (radians); a sharper turn is filled in as a fan. */
    const val MAX_TURN = 0.5236f

    /** The cosine of [MAX_TURN]. */
    const val MAX_TURN_COS = 0.866f

    /** Where the brush turns sharply between two dabs, the most rows put in between along the turn. */
    const val TURN_ROWS = 12

    /** The most rows a saved stroke may carry; more than any real stroke has. */
    private const val MAX_ROWS = 400_000

    /**
     * Where a dab at [at] along the stroke is: into [out] its middle (0, 1), the direction across
     * the stroke there (2, 3) and half the strips' reach (4). Returns the point just before it.
     * Past either end the stroke runs straight on. [arcs] is how far along the stroke each point
     * is; [halves] half the ink's width at each point.
     */
    fun place(
        xs: FloatArray, ys: FloatArray, arcs: FloatArray, halves: FloatArray, n: Int,
        at: Float, margin: Float, out: FloatArray, total: Float = 0f, zone: Float = 0f,
    ): Int {
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val m = (lo + hi) ushr 1
            if (arcs[m] <= at) lo = m else hi = m
        }
        val seg = arcs[hi] - arcs[lo]
        val f = if (seg > 0f) (at - arcs[lo]) / seg else 0f
        val fc = f.coerceIn(0f, 1f)
        out[0] = xs[lo] + (xs[hi] - xs[lo]) * f
        out[1] = ys[lo] + (ys[hi] - ys[lo]) * f
        across(xs, ys, n, lo, hi, lo, out, 5)
        across(xs, ys, n, lo, hi, hi, out, 7)
        var nx = out[5] + (out[7] - out[5]) * fc
        var ny = out[6] + (out[8] - out[6]) * fc
        val nl = hypot(nx, ny)
        if (nl > 1e-6f) {
            nx /= nl
            ny /= nl
        } else {
            nx = out[5]
            ny = out[6]
        }
        // Past either end of the stroke the row is carried on along the last piece of the line,
        // so there it lies square across that piece: the round end is then covered whole,
        // however the pen turned as it landed or lifted (item 682).
        if (zone > 0f && (at < 0f || at > total)) {
            val sx = xs[hi] - xs[lo]
            val sy = ys[hi] - ys[lo]
            val sl = hypot(sx, sy)
            if (sl > 1e-4f) {
                // The same side as the direction across found above.
                val side = if (-sy * nx + sx * ny < 0f) -1f else 1f
                nx = side * -sy / sl
                ny = side * sx / sl
            }
        }
        out[2] = nx
        out[3] = ny
        var half = max(0f, halves[lo] + (halves[hi] - halves[lo]) * fc)
        // Where the ink widens quickly (a short taper, a round end) the round ink of the points
        // just ahead and just behind reaches wider here than the ink's own half width, so the
        // row reaches as wide as they do (item 682). Within [zone] of either end of the stroke,
        // where the pen often lands or lifts with a turn, that round ink is measured from the
        // row itself, across it, so a turned tip is covered too.
        val ends = zone > 0f && (at < zone || at > total - zone)
        val rx = out[0]
        val ry = out[1]
        var j = hi
        while (j < n) {
            val d = arcs[j] - at
            val r = halves[j]
            if (d > END_SCAN * r + margin) break
            if (ends) {
                val lon = (xs[j] - rx) * -ny + (ys[j] - ry) * nx
                if (r > abs(lon)) half = max(half, abs((xs[j] - rx) * nx + (ys[j] - ry) * ny) + sqrt(r * r - lon * lon))
            } else if (r > abs(d)) {
                half = max(half, sqrt(r * r - d * d))
            }
            j++
        }
        j = lo
        while (j >= 0) {
            val d = at - arcs[j]
            val r = halves[j]
            if (d > END_SCAN * r + margin) break
            if (ends) {
                val lon = (xs[j] - rx) * -ny + (ys[j] - ry) * nx
                if (r > abs(lon)) half = max(half, abs((xs[j] - rx) * nx + (ys[j] - ry) * ny) + sqrt(r * r - lon * lon))
            } else if (r > abs(d)) {
                half = max(half, sqrt(r * r - d * d))
            }
            j--
        }
        out[4] = half + margin
        return lo
    }

    /**
     * The direction across the stroke at point [i], into [out] at [o]: square to the line from
     * two points back to two points on, so the pen's small wiggles do not turn the strips. Where
     * those two are the same spot, square to the piece from [lo] to [hi].
     */
    private fun across(xs: FloatArray, ys: FloatArray, n: Int, lo: Int, hi: Int, i: Int, out: FloatArray, o: Int) {
        val a = max(0, i - 2)
        val b = min(n - 1, i + 2)
        var dx = xs[b] - xs[a]
        var dy = ys[b] - ys[a]
        var d = hypot(dx, dy)
        if (d < 1e-4f) {
            dx = xs[hi] - xs[lo]
            dy = ys[hi] - ys[lo]
            d = hypot(dx, dy)
        }
        if (d < 1e-4f) {
            out[o] = 0f
            out[o + 1] = 1f
        } else {
            out[o] = -dy / d
            out[o + 1] = dx / d
        }
    }

    /** How far along the stroke each point is. */
    fun arcsOf(xs: FloatArray, ys: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n)
        for (i in 1 until n) out[i] = out[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        return out
    }

    /**
     * The colors a saved stroke picked up, as the picture laid inside its outline, every number
     * times [unit]; null when it kept none or they cannot be read. [xs], [ys] and [halves] are
     * the stroke's points and half widths in points. [marks], when given, takes how many corners
     * the picture holds after each row.
     */
    fun meshOf(
        s: Stroke, xs: FloatArray, ys: FloatArray, halves: FloatArray, unit: Float, ptPerDp: Float, marks: IntArray? = null,
    ): MixMesh? {
        if (!s.hasMix()) return null
        val n = xs.size
        if (n < 2) return null
        val record = s.mix
        val rows = record.stepCount + 1
        if (rows < 2 || rows > MAX_ROWS) return null
        val lanes = try {
            val out = ByteArray(rows * LANES * 3)
            val inf = Inflater()
            inf.setInput(record.lanes.toByteArray())
            var off = 0
            while (off < out.size && !inf.finished()) {
                val got = inf.inflate(out, off, out.size - off)
                if (got <= 0) break
                off += got
            }
            inf.end()
            if (off != out.size) return null
            out
        } catch (e: Exception) {
            return null
        }
        // A stroke that holds only parts of itself has its picture laid part by part (item 677).
        if (TexturedInk.hasParts(s, n)) return meshOfParts(s, xs, ys, halves, lanes, rows, unit, ptPerDp, marks)
        val arcs = arcsOf(xs, ys, n)
        val margin = MARGIN_DP * ptPerDp
        val zone = zoneOf(s.width, BrushInk.taperLength(s.width, BrushInk.stepOf(s)))
        val builder = MixMeshBuilder(unit)
        val where = FloatArray(9)
        val cols = IntArray(LANES)
        var at = record.start
        for (r in 0 until rows) {
            if (r > 0) at += record.getStep(r - 1)
            place(xs, ys, arcs, halves, n, at / 100f, margin, where, arcs[n - 1], zone)
            val o = r * LANES * 3
            for (k in 0 until LANES) {
                cols[k] = (0xFF shl 24) or ((lanes[o + k * 3].toInt() and 0xFF) shl 16) or
                    ((lanes[o + k * 3 + 1].toInt() and 0xFF) shl 8) or (lanes[o + k * 3 + 2].toInt() and 0xFF)
            }
            builder.row(where[0], where[1], where[2], where[3], where[4], cols, 0)
            if (marks != null && r < marks.size) marks[r] = builder.corners
        }
        return builder.mesh()
    }

    /**
     * The picture of a stroke that holds only parts of itself (item 677), from its rows' colors
     * [lanes], [rows] of them. Each part's rows are placed from the part's own points and the
     * points kept just before and after it, which carry no ink ([partsOf]), so every row lies
     * and reaches as it did in the whole stroke. No colors join one part to the next. A part
     * that does not hold the stroke's first row keeps one row more at its start: that row only
     * gives the turn into the next, and colors are laid from the next row on. Null when the
     * parts' rows do not add up to the record's.
     */
    private fun meshOfParts(
        s: Stroke, xs: FloatArray, ys: FloatArray, halves: FloatArray, lanes: ByteArray, rows: Int, unit: Float, ptPerDp: Float,
        marks: IntArray?,
    ): MixMesh? {
        val parts = partsOf(s, xs, ys, halves) ?: return null
        val record = s.mix
        val margin = MARGIN_DP * ptPerDp
        // The whole stroke's length: a stroke that holds parts keeps it; one laid as a single part is as long as its points.
        val total = if (s.length > 0f && TexturedInk.hasParts(s, xs.size)) s.length else parts[0].arcs[parts[0].arcs.size - 1]
        val zone = zoneOf(s.width, BrushInk.taperLength(s.width, BrushInk.stepOf(s)))
        val builder = MixMeshBuilder(unit)
        val where = FloatArray(9)
        val cols = IntArray(LANES)
        for (p in parts) {
            if (p.rows > 0 && p.xs.size >= 2) {
                builder.apart()
                var at = p.rowAt
                for (r in 0 until p.rows) {
                    if (r > 0) at += record.getStep(p.row + r - 1)
                    place(p.xs, p.ys, p.arcs, p.halves, p.xs.size, at / 100f, margin, where, total, zone)
                    val o = (p.row + r) * LANES * 3
                    for (k in 0 until LANES) {
                        cols[k] = (0xFF shl 24) or ((lanes[o + k * 3].toInt() and 0xFF) shl 16) or
                            ((lanes[o + k * 3 + 1].toInt() and 0xFF) shl 8) or (lanes[o + k * 3 + 2].toInt() and 0xFF)
                    }
                    if (r == 1 && !p.rowStart) {
                        builder.lead(where[0], where[1], where[2], where[3], where[4], cols, 0)
                    } else {
                        builder.row(where[0], where[1], where[2], where[3], where[4], cols, 0)
                    }
                    if (marks != null && p.row + r < marks.size) marks[p.row + r] = builder.corners
                }
            } else if (marks != null) {
                for (r in 0 until p.rows) if (p.row + r < marks.size) marks[p.row + r] = builder.corners
            }
        }
        return builder.mesh()
    }

    /**
     * A stroke with picked up colors as the parts its rows are placed from (item 677): one for
     * each part it holds, or one for the whole of a stroke that holds no parts. Null when the
     * parts' rows do not add up to the record's. [xs], [ys] and [halves] are the stroke's points
     * and half widths.
     */
    fun partsOf(s: Stroke, xs: FloatArray, ys: FloatArray, halves: FloatArray): List<MixPart>? {
        if (!s.hasMix()) return null
        val n = xs.size
        val rows = s.mix.stepCount + 1
        // The stroke's points as they are saved, so the points beside a part are found exactly.
        val ix = IntArray(n)
        val iy = IntArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            ix[i] = x
            iy[i] = y
        }
        if (!TexturedInk.hasParts(s, n)) {
            return listOf(MixPart(ix, iy, xs, ys, arcsOf(xs, ys, n), halves, 0, n, 0, rows, s.mix.start, true))
        }
        var sum = 0L
        for (p in s.partsList) sum += p.rows
        if (sum != rows.toLong() || s.length <= 0f) return null
        val taper = BrushInk.taperLength(s.width, BrushInk.stepOf(s))
        val out = ArrayList<MixPart>(s.partsCount)
        var from = 0
        var row = 0
        for (p in s.partsList) {
            val before = min(p.beforeDxCount, p.beforeDyCount)
            val after = min(p.afterDxCount, p.afterDyCount)
            val m = before + p.points + after
            val qx = IntArray(m)
            val qy = IntArray(m)
            var bx = ix[from]
            var by = iy[from]
            for (j in 0 until before) {
                bx += p.getBeforeDx(j)
                by += p.getBeforeDy(j)
                qx[j] = bx
                qy[j] = by
            }
            for (j in 0 until p.points) {
                qx[before + j] = ix[from + j]
                qy[before + j] = iy[from + j]
            }
            var ax = ix[from + p.points - 1]
            var ay = iy[from + p.points - 1]
            for (j in 0 until after) {
                ax += p.getAfterDx(j)
                ay += p.getAfterDy(j)
                qx[before + p.points + j] = ax
                qy[before + p.points + j] = ay
            }
            val px = FloatArray(m) { qx[it] / 100f }
            val py = FloatArray(m) { qy[it] / 100f }
            // How far along the whole stroke each of them is, added up as the whole stroke
            // added it, and half the ink's width there.
            val arcs = FloatArray(m)
            val hv = FloatArray(m)
            var l = if (before > 0) p.beforeWalked else if (p.first) 0f else p.walked
            for (j in 0 until m) {
                if (j > 0) l += hypot(px[j] - px[j - 1], py[j] - py[j - 1])
                arcs[j] = l
                hv[j] = BrushInk.halfAt(l, s.length, taper, s.width)
            }
            out.add(MixPart(qx, qy, px, py, arcs, hv, before, p.points, row, p.rows, p.rowAt, p.rowStart))
            from += p.points
            row += p.rows
        }
        return out
    }

    /** A record's rows of colors, three bytes a strip, or null when they cannot be read. */
    fun lanesOf(record: BrushMixRecord): ByteArray? {
        val rows = record.stepCount + 1
        if (rows < 2 || rows > MAX_ROWS) return null
        return try {
            val out = ByteArray(rows * LANES * 3)
            val inf = Inflater()
            inf.setInput(record.lanes.toByteArray())
            var off = 0
            while (off < out.size && !inf.finished()) {
                val got = inf.inflate(out, off, out.size - off)
                if (got <= 0) break
                off += got
            }
            inf.end()
            if (off == out.size) out else null
        } catch (e: Exception) {
            null
        }
    }

    /** Rows of colors, three bytes a strip, packed as a record keeps them. */
    fun packed(raw: ByteArray): ByteString {
        val d = Deflater(Deflater.BEST_SPEED)
        d.setInput(raw)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) {
            val got = d.deflate(buf)
            if (got <= 0 && d.needsInput()) break
            out.write(buf, 0, got)
        }
        d.end()
        return ByteString.copyFrom(out.toByteArray())
    }

    /** The paint the picture is drawn with: the colors are the picture's own. One for each thread. */
    private val paints = object : ThreadLocal<Paint>() {
        override fun initialValue() = Paint().apply { color = -1 }
    }

    fun paint(): Paint = paints.get()!!

    /** A side array for [MixMesh.draw]: room for the corners of the bands being drawn. */
    class Side {
        var verts = FloatArray(0)
        var colors = IntArray(0)
    }

    private val sides = object : ThreadLocal<Side>() {
        override fun initialValue() = Side()
    }

    /** This thread's side array, with room for [corners] corners. */
    fun side(corners: Int): Side {
        val s = sides.get()!!
        if (s.colors.size < corners) {
            val room = max(corners, s.colors.size * 2)
            s.verts = FloatArray(room * 2)
            s.colors = IntArray(room)
        }
        return s
    }
}

/**
 * One part of a stroke with picked up colors, as its rows are placed (item 677): its points in
 * 1/100 point ([ix], [iy]) and in points ([xs], [ys]), the first [before] of them and those
 * after its [points] own only placing rows; how far along the whole stroke each is ([arcs]) and
 * half the ink's width there ([halves]); its first row among the record's ([row]), how many are
 * its own ([rows]), where the first lies ([rowAt]), and whether that is the whole stroke's
 * first row ([rowStart]).
 */
class MixPart(
    val ix: IntArray, val iy: IntArray, val xs: FloatArray, val ys: FloatArray, val arcs: FloatArray, val halves: FloatArray,
    val before: Int, val points: Int, val row: Int, val rows: Int, val rowAt: Int, val rowStart: Boolean,
)

/**
 * The picked up colors as a picture: bands of triangles from row to row, each corner with its
 * strip's color, so the colors blend across the width and along the stroke. It reaches a little
 * past the ink's outline, which trims it. [count] corners of [verts] (x, y pairs) and [colors].
 */
class MixMesh(val verts: FloatArray, val colors: IntArray, val count: Int) {
    /**
     * Draws the bands that reach into the box [l], [t], [r], [b] (in the picture's own numbers);
     * the rest of a long stroke is left out, so an update costs only what it shows.
     */
    fun draw(canvas: Canvas, paint: Paint, l: Float, t: Float, r: Float, b: Float) {
        val bands = count / MixMeshBuilder.BAND
        var run = -1
        for (i in 0..bands) {
            var inside = false
            if (i < bands) {
                // The band's four corners: the two ends of its two rows.
                val v = i * MixMeshBuilder.BAND * 2
                val ax = verts[v + 2]
                val ay = verts[v + 3]
                val bx = verts[v + 4]
                val by = verts[v + 5]
                val e = v + (MixMeshBuilder.BAND - 3) * 2
                val cx = verts[e]
                val cy = verts[e + 1]
                val dx = verts[e + 2]
                val dy = verts[e + 3]
                inside = max(max(ax, bx), max(cx, dx)) >= l && min(min(ax, bx), min(cx, dx)) <= r &&
                    max(max(ay, by), max(cy, dy)) >= t && min(min(ay, by), min(cy, dy)) <= b
            }
            if (inside) {
                if (run < 0) run = i
            } else if (run >= 0) {
                val from = run * MixMeshBuilder.BAND
                val n = (i - run) * MixMeshBuilder.BAND
                if (from == 0) {
                    canvas.drawVertices(Canvas.VertexMode.TRIANGLE_STRIP, n * 2, verts, 0, null, 0, colors, 0, null, 0, 0, paint)
                } else {
                    // Always handed over from the start of an array. Android's drawVertices
                    // crashes the app when it is given a place to start from other than 0 and no
                    // texture (Build 138: the app closed as soon as the brush picked up color),
                    // so the bands to draw are copied to the front of a side array first.
                    val side = BrushMix.side(n)
                    System.arraycopy(verts, from * 2, side.verts, 0, n * 2)
                    System.arraycopy(colors, from, side.colors, 0, n)
                    canvas.drawVertices(Canvas.VertexMode.TRIANGLE_STRIP, n * 2, side.verts, 0, null, 0, side.colors, 0, null, 0, 0, paint)
                }
                run = -1
            }
        }
    }
}

/**
 * The stroke being written: the part of the picture that is settled and the part behind the pen
 * that still changes with every update.
 */
class LiveMix(val settled: MixMesh, val tail: MixMesh) {
    fun draw(canvas: Canvas, paint: Paint, l: Float, t: Float, r: Float, b: Float) {
        settled.draw(canvas, paint, l, t, r, b)
        tail.draw(canvas, paint, l, t, r, b)
    }
}

/**
 * Builds a [MixMesh] row by row. Rows are only ever added: what [mesh] handed out before stays
 * as it was, so another thread can still be drawing it.
 */
class MixMeshBuilder(private val unit: Float) {
    private var verts = FloatArray(BAND * 2 * 32)
    private var colors = IntArray(BAND * 32)
    private var count = 0

    // The row before.
    private var has = false
    private var px = 0f
    private var py = 0f
    private var pnx = 0f
    private var pny = 0f
    private var ph = 0f
    private val pcol = IntArray(BrushMix.LANES)

    // A row filled in on a sharp turn.
    private val mcol = IntArray(BrushMix.LANES)

    /** Carries on from the last row of [from], with no bands of its own yet. */
    fun carryOn(from: MixMeshBuilder) {
        has = from.has
        px = from.px
        py = from.py
        pnx = from.pnx
        pny = from.pny
        ph = from.ph
        from.pcol.copyInto(pcol)
    }

    /** How many corners the picture holds so far. */
    val corners: Int get() = count

    /** The next row starts anew: no band joins it to the row before. */
    fun apart() {
        has = false
    }

    /**
     * A row that only gives the turn into the next one: it is taken as [row] takes it, reach
     * and all, but no colors are laid up to it.
     */
    fun lead(x: Float, y: Float, nx: Float, ny: Float, reach: Float, cols: IntArray, off: Int) {
        var h = reach
        if (has) {
            val turn = atan2(pnx * ny - pny * nx, pnx * nx + pny * ny)
            h = reach * (1f + min(TURN_REACH, TURN_REACH_RATE * abs(turn)))
        }
        has = true
        px = x
        py = y
        pnx = nx
        pny = ny
        ph = h
        System.arraycopy(cols, off, pcol, 0, BrushMix.LANES)
    }

    /** The next row: its middle, the direction across, half its reach, and its 16 colors from [cols] at [off]. */
    fun row(x: Float, y: Float, nx: Float, ny: Float, reach: Float, cols: IntArray, off: Int) {
        var h = reach
        if (has) {
            val turn = atan2(pnx * ny - pny * nx, pnx * nx + pny * ny)
            // Where the stroke turns, a row reaches a little farther out (up to [TURN_REACH] more),
            // so the rows' flat ends still cover the round outside of the turn; the ink's
            // outline trims what is too much.
            h = reach * (1f + min(TURN_REACH, TURN_REACH_RATE * abs(turn)))
            // A sharp turn between two rows (the pen doubling back) is filled in as a fan, so the
            // round outside of the turn is painted too.
            val steps = ceil(abs(turn) / BrushMix.MAX_TURN).toInt()
            if (steps > 1) {
                val x0 = px
                val y0 = py
                val nx0 = pnx
                val ny0 = pny
                val h0 = ph
                for (s in 1 until steps) {
                    val t = s / steps.toFloat()
                    val a = turn * t
                    val ca = cos(a)
                    val sa = sin(a)
                    for (k in 0 until BrushMix.LANES) mcol[k] = blend(pcol[k], cols[off + k], 1f / (steps - s + 1))
                    val mx = x0 + (x - x0) * t
                    val my = y0 + (y - y0) * t
                    val mnx = nx0 * ca - ny0 * sa
                    val mny = nx0 * sa + ny0 * ca
                    // A little farther out than the rows, so the fan's flat sides still reach
                    // the round tip of the turn; the ink's outline trims what is too much.
                    val mh = (h0 + (h - h0) * t) * FAN_REACH
                    band(mx, my, mnx, mny, mh, mcol, 0)
                    px = mx
                    py = my
                    pnx = mnx
                    pny = mny
                    ph = mh
                    mcol.copyInto(pcol)
                }
            }
            band(x, y, nx, ny, h, cols, off)
        }
        has = true
        px = x
        py = y
        pnx = nx
        pny = ny
        ph = h
        System.arraycopy(cols, off, pcol, 0, BrushMix.LANES)
    }

    /** The band from the row before to this one: 18 corners on each row, its edges and its 16 strips. */
    private fun band(x: Float, y: Float, nx: Float, ny: Float, h: Float, cols: IntArray, off: Int) {
        if ((count + BAND) * 2 > verts.size) {
            verts = verts.copyOf(verts.size * 2)
            colors = colors.copyOf(colors.size * 2)
        }
        var v = count * 2
        var c = count
        for (j in 0 until COLUMNS) {
            val k = (j - 1).coerceIn(0, BrushMix.LANES - 1)
            val t = when (j) {
                0 -> -1f
                COLUMNS - 1 -> 1f
                else -> ((k + 0.5f) / BrushMix.LANES - 0.5f) * 2f
            }
            val ax = (px + pnx * ph * t) * unit
            val ay = (py + pny * ph * t) * unit
            val bx = (x + nx * h * t) * unit
            val by = (y + ny * h * t) * unit
            if (j == 0) {
                // Twice, so this band does not join on to the one before.
                verts[v++] = ax
                verts[v++] = ay
                colors[c++] = pcol[k]
            }
            verts[v++] = ax
            verts[v++] = ay
            colors[c++] = pcol[k]
            verts[v++] = bx
            verts[v++] = by
            colors[c++] = cols[off + k]
            if (j == COLUMNS - 1) {
                verts[v++] = bx
                verts[v++] = by
                colors[c++] = cols[off + k]
            }
        }
        count = c
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val r = ((a shr 16) and 0xFF) + (((b shr 16) and 0xFF) - ((a shr 16) and 0xFF)) * t
        val g = ((a shr 8) and 0xFF) + (((b shr 8) and 0xFF) - ((a shr 8) and 0xFF)) * t
        val bl = (a and 0xFF) + ((b and 0xFF) - (a and 0xFF)) * t
        return (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or
            bl.roundToInt().coerceIn(0, 255)
    }

    /** The picture so far. */
    fun mesh() = MixMesh(verts, colors, count)

    companion object {
        /** How much farther than the rows a fan on a sharp turn reaches. */
        const val FAN_REACH = 1.3f

        /** The most a row on a turn reaches farther out, as a share of its reach, and how fast per radian turned. */
        const val TURN_REACH = 0.3f
        const val TURN_REACH_RATE = 0.9f

        /** Corners across a row: the two edges and the 16 strips. */
        private const val COLUMNS = BrushMix.LANES + 2

        /** Corners a band adds: two for each column, and one more at each end. */
        const val BAND = COLUMNS * 2 + 2
    }
}

/**
 * The ink already on a page, for the brush to pick up: the page's own picture ([scale] pixels a
 * point, [widthPx] by [heightPx] for the whole page), read in small squares the first time the
 * brush comes near each. [read] fills a square (left, top, width, height in the page's pixels)
 * with its colors, 0 where there is no ink. Main thread only.
 */
class PaintUnder(
    val scale: Float,
    private val widthPx: Int,
    private val heightPx: Int,
    private val read: (Int, Int, Int, Int, IntArray) -> Unit,
) {
    private val across = (widthPx + TILE - 1) / TILE
    private val down = (heightPx + TILE - 1) / TILE
    private val tiles = arrayOfNulls<IntArray>(max(0, across * down))

    /** 0: not read yet. 1: no ink in it. 2: read, in [tiles]. */
    private val known = ByteArray(max(0, across * down))

    private fun state(tx: Int, ty: Int): Int {
        val i = ty * across + tx
        val k = known[i].toInt()
        if (k != 0) return k
        val out = IntArray(TILE * TILE)
        try {
            read(tx * TILE, ty * TILE, TILE, TILE, out)
        } catch (e: Throwable) {
            out.fill(0)
        }
        var any = false
        for (p in out) if ((p ushr 24) != 0) {
            any = true
            break
        }
        if (any) tiles[i] = out
        known[i] = if (any) 2 else 1
        return known[i].toInt()
    }

    /** Whether (x, y) is on the page. */
    fun inside(x: Int, y: Int): Boolean = x >= 0 && y >= 0 && x < widthPx && y < heightPx

    /** The ink's color at a pixel of the page, not multiplied by its alpha; 0 where there is none. */
    fun pixel(x: Int, y: Int): Int {
        if (!inside(x, y)) return 0
        val tx = x / TILE
        val ty = y / TILE
        if (state(tx, ty) != 2) return 0
        return tiles[ty * across + tx]!![(y - ty * TILE) * TILE + (x - tx * TILE)]
    }

    /** Whether there is no ink at all in the box of pixels. */
    fun bare(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        if (x1 < 0 || y1 < 0 || x0 >= widthPx || y0 >= heightPx) return true
        val l = max(0, x0) / TILE
        val t = max(0, y0) / TILE
        val r = min(widthPx - 1, x1) / TILE
        val b = min(heightPx - 1, y1) / TILE
        for (ty in t..b) for (tx in l..r) if (state(tx, ty) == 2) return false
        return true
    }

    private companion object {
        const val TILE = 32
    }
}

/**
 * Works out what one Smooth Paintbrush stroke picks up while it is written ([BrushMix]). Made
 * when the pen comes down, with a clean brush. Main thread only.
 *
 * While the stroke grows, the ink near the pen still changes shape (the end taper moves with the
 * pen), so the dabs there are worked out again with every update. Dabs farther back are settled:
 * worked out once, with the widths the finished stroke has there, and kept. When the pen lifts
 * every dab is settled, and those are the rows saved with the stroke ([write]): exactly what was
 * on the screen.
 */
class BrushMixer(
    color: Int,
    /** The brush's full width, in points. */
    private val width: Float,
    /** How far each end tapers, in points. */
    private val taper: Float,
    ptPerDp: Float,
    private val under: PaintUnder?,
) {
    private val baseR = ((color shr 16) and 0xFF).toFloat()
    private val baseG = ((color shr 8) and 0xFF).toFloat()
    private val baseB = (color and 0xFF).toFloat()

    /** Each strip's own rate: 10%, a little faster or slower, a new draw for every stroke. */
    private val rate = FloatArray(BrushMix.LANES) { 0.10f * (0.7f + 0.6f * Random.nextFloat()) }

    private val margin = BrushMix.MARGIN_DP * ptPerDp
    private val ext = BrushMix.EXT_DP * ptPerDp
    private val stepMin = BrushMix.STEP_MIN_DP * ptPerDp
    private val rowGap = BrushMix.ROW_GAP_DP * ptPerDp
    private val zone = BrushMix.zoneOf(width, taper)
    private val endScan = BrushMix.END_SCAN * width / 2f + margin

    // The last settled row: where it is, the brush's paint there, half the strips' reach there
    // and the point just before it.
    private var settledAny = false
    private var ckAt = 0f
    private var ckH = 0f
    private var ckNx = 0f
    private var ckNy = 0f
    private var ckPoint = 0
    private val ckLanes = FloatArray(BrushMix.LANES * 3)

    // The settled rows: where each is along the stroke and its 16 colors.
    private var rowAt = FloatArray(64)
    private var rowCols = IntArray(64 * BrushMix.LANES)
    private var rows = 0
    private var settledMesh = MixMeshBuilder(1f)

    /** Whether any settled row differs from the picked color. */
    private var picked = false

    private val lanes = FloatArray(BrushMix.LANES * 3)
    private val where = FloatArray(9)
    private val smp = FloatArray(4)
    private val cols = IntArray(BrushMix.LANES)

    /** Whether [cols] differs from the picked color, as of the last [colors]. */
    private var differs = false

    // The rows put in along a sharp turn, waiting for the dab after them: how many, where each
    // is along the stroke, each one's place (as [BrushMix.place] gives it) and their colors.
    private var turnRows = 0
    private val turnAt = FloatArray(BrushMix.TURN_ROWS)
    private val turn = FloatArray(BrushMix.TURN_ROWS * 5)
    private val turnCols = IntArray(BrushMix.LANES)
    private var turnDiffers = false

    /** The brush's paint as it is now, as 16 colors into [cols]. */
    private fun colors() {
        differs = false
        for (k in 0 until BrushMix.LANES) {
            val r = lanes[k * 3].roundToInt().coerceIn(0, 255)
            val g = lanes[k * 3 + 1].roundToInt().coerceIn(0, 255)
            val b = lanes[k * 3 + 2].roundToInt().coerceIn(0, 255)
            cols[k] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            if (r != baseR.toInt() || g != baseG.toInt() || b != baseB.toInt()) differs = true
        }
    }

    /** [v] as the nearest whole hundredth of a point. */
    private fun snap(v: Float): Float = (v * 100f).roundToInt() / 100f

    /** One more settled row: where it is along the stroke and its 16 colors. */
    private fun keep(at: Float, colors: IntArray) {
        if (rows == rowAt.size) {
            rowAt = rowAt.copyOf(rows * 2)
            rowCols = rowCols.copyOf(rows * 2 * BrushMix.LANES)
        }
        rowAt[rows] = at
        colors.copyInto(rowCols, rows * BrushMix.LANES)
        rows++
    }

    /** The first point whose ink's colors can have changed with the last [update]. */
    var changedFrom = 0
        private set

    /** A straightened line: the whole stroke is worked out in one go, from a clean brush. */
    fun whole(xs: FloatArray, ys: FloatArray, halves: FloatArray, n: Int): LiveMix? {
        settledAny = false
        rows = 0
        picked = false
        settledMesh = MixMeshBuilder(1f)
        return update(xs, ys, BrushMix.arcsOf(xs, ys, n), halves, n, true)
    }

    /**
     * The stroke as it is now: [n] points, how far along each is ([arcs]) and half the ink's
     * width at each ([halves]). [last]: the pen has lifted. Returns the picked up colors to draw,
     * or null while the brush has picked up nothing (the stroke is then drawn as always).
     */
    fun update(xs: FloatArray, ys: FloatArray, arcs: FloatArray, halves: FloatArray, n: Int, last: Boolean): LiveMix? {
        changedFrom = if (settledAny) ckPoint else 0
        if (n < 2 || under == null) return null
        val total = arcs[n - 1]
        // The start's taper is its final one once the stroke is longer than both tapers.
        val shaped = last || total >= taper * 2f
        // Every dab sits on a whole hundredth of a point along the stroke, the way the rows are
        // saved, so the saved stroke is drawn from the very same numbers as the live one.
        val end = ceil((total + halves[n - 1] + ext) * 100f) / 100f
        var at: Float
        var first: Boolean
        var lastRow: Float
        val tail = MixMeshBuilder(1f)
        if (settledAny) {
            ckLanes.copyInto(lanes)
            lastRow = ckAt
            at = min(end, snap(ckAt + max(stepMin, BrushMix.STEP_WIDTH * 2f * ckH)))
            first = false
            tail.carryOn(settledMesh)
            if (ckAt >= end) return if (picked) LiveMix(settledMesh.mesh(), tail.mesh()) else null
        } else {
            for (k in 0 until BrushMix.LANES) {
                lanes[k * 3] = baseR
                lanes[k * 3 + 1] = baseG
                lanes[k * 3 + 2] = baseB
            }
            at = snap(-(halves[0] + ext))
            lastRow = at
            first = true
        }
        var settling = true
        var tailPicked = false
        // The dab before: where it was and the direction across the stroke there.
        var hasBefore = settledAny
        var beforeAt = ckAt
        var beforeNx = ckNx
        var beforeNy = ckNy
        while (true) {
            val lo = BrushMix.place(xs, ys, arcs, halves, n, at, margin, where, total, zone)
            val hi = min(n - 1, lo + 1)
            // A row settles only once it is clear of the end's taper and of the stretch where a
            // row is measured as an end's row, so it is laid as the saved stroke will lay it.
            if (settling && !(last || (shaped && hi + 2 <= n - 1 && arcs[hi] <= total - zone - endScan))) {
                settling = false
                tail.carryOn(settledMesh)
            }
            val x = where[0]
            val y = where[1]
            val nx = where[2]
            val ny = where[3]
            val h = where[4]
            // The brush turned sharply since the dab before (the pen doubling back): rows are put
            // in between, along the turn, with the paint as it was, so the colors follow the
            // stroke around its tip.
            val sharp = hasBefore && beforeNx * nx + beforeNy * ny < BrushMix.MAX_TURN_COS
            if (sharp) {
                turnRows = ceil((at - beforeAt) / (0.75f * margin)).toInt().coerceIn(2, BrushMix.TURN_ROWS) - 1
                colors()
                for (j in 0 until turnRows) {
                    val between = snap(beforeAt + (at - beforeAt) * (j + 1) / (turnRows + 1))
                    BrushMix.place(xs, ys, arcs, halves, n, between, margin, where, total, zone)
                    turnAt[j] = between
                    for (q in 0 until 5) turn[j * 5 + q] = where[q]
                }
                if (settling) {
                    turnCols.fill(0)
                    cols.copyInto(turnCols)
                    turnDiffers = differs
                } else {
                    for (j in 0 until turnRows) tail.row(turn[j * 5], turn[j * 5 + 1], turn[j * 5 + 2], turn[j * 5 + 3], turn[j * 5 + 4], cols, 0)
                    if (differs) tailPicked = true
                    turnRows = 0
                }
            } else {
                turnRows = 0
            }
            // The first brush width keeps the picked color; pickup eases in over half a width.
            val z = ((at - width) / (width * 0.5f)).coerceIn(0f, 1f)
            val fresh = z * z * (3f - 2f * z)
            if (fresh > 0f) pickUp(x, y, nx, ny, h, fresh)
            val done = at >= end
            if (first || done || sharp || at - lastRow >= rowGap) {
                if (settling) {
                    // The rows along a sharp turn first, with the paint as it was before this dab.
                    for (j in 0 until turnRows) {
                        keep(turnAt[j], turnCols)
                        settledMesh.row(turn[j * 5], turn[j * 5 + 1], turn[j * 5 + 2], turn[j * 5 + 3], turn[j * 5 + 4], turnCols, 0)
                    }
                    if (turnRows > 0 && turnDiffers) picked = true
                    colors()
                    keep(at, cols)
                    settledMesh.row(x, y, nx, ny, h, cols, 0)
                    if (differs) picked = true
                    settledAny = true
                    ckAt = at
                    ckH = h
                    ckNx = nx
                    ckNy = ny
                    ckPoint = lo
                    lanes.copyInto(ckLanes)
                } else {
                    colors()
                    tail.row(x, y, nx, ny, h, cols, 0)
                    if (differs) tailPicked = true
                }
                lastRow = at
                first = false
            }
            if (done) break
            hasBefore = true
            beforeAt = at
            beforeNx = nx
            beforeNy = ny
            at = min(end, snap(at + max(stepMin, BrushMix.STEP_WIDTH * 2f * h)))
        }
        return if (picked || tailPicked) LiveMix(settledMesh.mesh(), tail.mesh()) else null
    }

    /** One dab: every strip takes a little of the color under it. */
    private fun pickUp(x: Float, y: Float, nx: Float, ny: Float, h: Float, fresh: Float) {
        val u = under ?: return
        val s = u.scale
        val reach = (h * s).toInt() + 3
        val cx = (x * s).roundToInt()
        val cy = (y * s).roundToInt()
        // Nothing but bare page near this dab: nothing to pick up.
        val lane = 2f * h / BrushMix.LANES * 1.43f
        val rad = max(1, (lane * s * 0.35f).roundToInt())
        if (u.bare(cx - reach - rad, cy - reach - rad, cx + reach + rad, cy + reach + rad)) return
        val step = max(1, (rad / 2f).roundToInt())
        for (k in 0 until BrushMix.LANES) {
            val o = ((k + 0.5f) / BrushMix.LANES - 0.5f) * 2f * h
            if (!sample(u, ((x + nx * o) * s).roundToInt(), ((y + ny * o) * s).roundToInt(), rad, step)) continue
            val t = rate[k] / 3f * smp[3] * fresh
            lanes[k * 3] += (smp[0] - lanes[k * 3]) * t
            lanes[k * 3 + 1] += (smp[1] - lanes[k * 3 + 1]) * t
            lanes[k * 3 + 2] += (smp[2] - lanes[k * 3 + 2]) * t
        }
    }

    /**
     * The paint under one strip: the average color of the ink in a small square around (cx, cy),
     * into [smp] 0 to 2, and how solid it is there (3). False when there is none.
     */
    private fun sample(u: PaintUnder, cx: Int, cy: Int, rad: Int, step: Int): Boolean {
        var r = 0f
        var g = 0f
        var b = 0f
        var solid = 0f
        var seen = 0
        var yy = cy - rad
        while (yy <= cy + rad) {
            var xx = cx - rad
            while (xx <= cx + rad) {
                if (u.inside(xx, yy)) {
                    seen++
                    val p = u.pixel(xx, yy)
                    val a = (p ushr 24) / 255f
                    if (a > 0.05f) {
                        r += ((p shr 16) and 0xFF) * a
                        g += ((p shr 8) and 0xFF) * a
                        b += (p and 0xFF) * a
                        solid += a
                    }
                }
                xx += step
            }
            yy += step
        }
        if (solid <= 0f || seen == 0) return false
        smp[0] = r / solid
        smp[1] = g / solid
        smp[2] = b / solid
        smp[3] = solid / seen
        return true
    }

    /**
     * Writes what the brush picked up into the stroke being saved. Call after the last [update]
     * (or [whole]). Nothing is written when it picked up nothing.
     */
    fun write(b: Stroke.Builder) {
        if (!picked || rows < 2) return
        val record = BrushMixRecord.newBuilder()
        var before = (rowAt[0] * 100f).roundToInt()
        record.setStart(before)
        for (r in 1 until rows) {
            val now = max(before, (rowAt[r] * 100f).roundToInt())
            record.addStep(now - before)
            before = now
        }
        val raw = ByteArray(rows * BrushMix.LANES * 3)
        for (i in 0 until rows * BrushMix.LANES) {
            val c = rowCols[i]
            raw[i * 3] = ((c shr 16) and 0xFF).toByte()
            raw[i * 3 + 1] = ((c shr 8) and 0xFF).toByte()
            raw[i * 3 + 2] = (c and 0xFF).toByte()
        }
        val d = Deflater(Deflater.BEST_SPEED)
        d.setInput(raw)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) {
            val got = d.deflate(buf)
            if (got <= 0 && d.needsInput()) break
            out.write(buf, 0, got)
        }
        d.end()
        record.setLanes(ByteString.copyFrom(out.toByteArray()))
        b.setMix(record.build())
    }
}
