package com.atlvscw.slivernotes.note

import android.graphics.Path
import com.atlvscw.slivernotes.proto.Stroke
import com.atlvscw.slivernotes.proto.UnderMap
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The pencil that was already on the page under a Pencil stroke (the designer: going back over a
 * stroke while holding the pen built the color, but writing over a stroke laid down before did
 * not). For each spot of a grid pinned to the page, [PencilUnder.cell] points a spot, how many times
 * earlier Pencil strokes passed there. A stroke counts those passes as its own where it goes over
 * them ([PencilInk.tile], steps 5 and 6), so it fills in and darkens the same way.
 */
interface PencilUnder {
    /** The size of one spot of the grid, in points. */
    val cell: Float

    /** The passes at spot ([cx], [cy]), counted from the page's top left. */
    fun at(cx: Int, cy: Int): Int
}

/** A finished stroke's own record of what was under it, as the page file keeps it. */
class UnderGrid(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    private val cells: ByteArray,
    override val cell: Float,
) : PencilUnder {
    override fun at(cx: Int, cy: Int): Int {
        val i = cx - x
        val j = cy - y
        return if (i < 0 || j < 0 || i >= w || j >= h) 0 else cells[j * w + i].toInt()
    }

    /** Writes the record into the stroke being saved. */
    fun write(b: Stroke.Builder) {
        val d = Deflater(Deflater.BEST_SPEED)
        d.setInput(cells)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) {
            val n = d.deflate(buf)
            if (n <= 0 && d.needsInput()) break
            out.write(buf, 0, n)
        }
        d.end()
        b.setUnder(
            UnderMap.newBuilder().setX(x).setY(y).setW(w).setH(h).setCell(cell)
                .setCells(ByteString.copyFrom(out.toByteArray())).build(),
        )
    }

    companion object {
        /** The size of a spot in the records the first builds wrote (Builds 99 to 103), which say none. */
        const val FIRST_CELL = 1.5f

        /** The record saved with [s]; null when it has none or it cannot be read. */
        fun of(s: Stroke): UnderGrid? {
            if (!s.hasUnder()) return null
            val u = s.under
            val w = u.w
            val h = u.h
            if (w <= 0 || h <= 0 || w.toLong() * h > 4_000_000L) return null
            return try {
                val cells = ByteArray(w * h)
                val inf = Inflater()
                inf.setInput(u.cells.toByteArray())
                var off = 0
                while (off < cells.size && !inf.finished()) {
                    val n = inf.inflate(cells, off, cells.size - off)
                    if (n <= 0) break
                    off += n
                }
                inf.end()
                UnderGrid(u.x, u.y, w, h, cells, if (u.cell > 0f) u.cell else FIRST_CELL)
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * The dashes or dots of a dashed or dotted Pencil line as points, in points (the designer: the
 * color must build on the dashed and dotted styles the way it does on the other two). They come
 * from the same walk that lays the drawn line ([BallpointLine.dashedPath]), so they sit exactly
 * where the ink is. [start] is true at the first point of each dash or dot.
 */
class DashBits private constructor(val xs: FloatArray, val ys: FloatArray, val start: BooleanArray, val n: Int) {
    /** Takes the walk's moves and lines as points; nothing is drawn with it. */
    private class Sink : Path() {
        var x = FloatArray(256)
        var y = FloatArray(256)
        var s = BooleanArray(256)
        var n = 0

        private fun add(px: Float, py: Float, first: Boolean) {
            if (n == x.size) {
                x = x.copyOf(n * 2)
                y = y.copyOf(n * 2)
                s = s.copyOf(n * 2)
            }
            x[n] = px
            y[n] = py
            s[n] = first
            n++
        }

        override fun moveTo(px: Float, py: Float) = add(px, py, true)

        override fun lineTo(px: Float, py: Float) = add(px, py, false)
    }

    companion object {
        fun of(xs: FloatArray, ys: FloatArray, n: Int, width: Float, ptPerDp: Float, style: Int): DashBits {
            val sink = Sink()
            if (n >= 2) {
                val dasher = BallpointLine.Dasher(sink)
                dasher.start(style, width, ptPerDp)
                val p = FloatArray(6)
                var arc = 0f
                for (i in 1 until n) {
                    BallpointLine.piece(xs, ys, n, i, p)
                    arc = BallpointLine.walk(p, arc, dasher)
                }
            }
            return DashBits(sink.x, sink.y, sink.s, sink.n)
        }
    }
}

/**
 * Something on the page that [UnderField] goes through in the page's order: an earlier Pencil
 * stroke ([UnderStroke]) or a Paintbrush stroke that lies over Pencil ([UnderPaint], item 560).
 */
sealed interface UnderLayer {
    val left: Float
    val top: Float
    val right: Float
    val bottom: Float
    /** The saved stroke this was read from, to tell when the stroke has been changed since. */
    val from: Stroke
}

/** One earlier Pencil stroke, as [UnderField] needs it: its points, its reach, and its box. */
class UnderStroke private constructor(
    val xs: FloatArray,
    val ys: FloatArray,
    val n: Int,
    /** Half the ink's width at each point, in points. */
    val half: FloatArray,
    /**
     * Half the width of what reads as line at each point, in points. A tilted stroke's outer part
     * is thin, light specks (the designer: the darkening reached outside the crossing).
     */
    val line: FloatArray,
    /** How far along the stroke each point is, in points. */
    val len: FloatArray,
    override val left: Float,
    override val top: Float,
    override val right: Float,
    override val bottom: Float,
    /**
     * The area eraser's passes over the stroke ([PencilStroke.erased]): each is the eraser's
     * radius, then x, y pairs, in points. What was erased is no longer under a new stroke
     * (the designer: "the eraser should reset the strokes that it touched as well").
     */
    val erased: List<FloatArray>?,
    /** The saved stroke this was read from, to tell when the stroke has been changed since. */
    override val from: Stroke,
    /** True where no line runs to a point from the one before: the start of a dash or dot. Null on a whole line. */
    val gap: BooleanArray?,
    /** The points in a dp this was read with; the dashes' lengths go by it. */
    val ptPerDp: Float,
) : UnderLayer {

    /**
     * Takes the erased parts out of this stroke's count [ca] for the block of spots starting at
     * spot ([x0], [y0]): a spot whose middle the eraser went over counts nothing.
     */
    fun clearErased(ca: ByteArray, x0: Int, y0: Int, block: Int, cell: Float) {
        val passes = erased ?: return
        for (pass in passes) {
            val points = (pass.size - 1) / 2
            if (points < 1) continue
            val r = pass[0] / cell
            var k = 0
            while (k < points) {
                val last = k == points - 1
                // A pass of one point is a dot; otherwise the last point only ends the last piece.
                if (last && points > 1) break
                val ax = pass[1 + 2 * k] / cell - x0
                val ay = pass[2 + 2 * k] / cell - y0
                val bx = if (last) ax else pass[3 + 2 * k] / cell - x0
                val by = if (last) ay else pass[4 + 2 * k] / cell - y0
                val xa = max(0, floor(min(ax, bx) - r).toInt())
                val xb = min(block - 1, ceil(max(ax, bx) + r).toInt())
                val ya = max(0, floor(min(ay, by) - r).toInt())
                val yb = min(block - 1, ceil(max(ay, by) + r).toInt())
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                for (yy in ya..yb) for (xx in xa..xb) {
                    val px = xx + 0.5f
                    val py = yy + 0.5f
                    val f = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
                    if (hypot(px - (ax + dx * f), py - (ay + dy * f)) <= r) ca[yy * block + xx] = 0
                }
                k++
            }
        }
    }

    companion object {
        /** Null for a stroke that has no line to go over: one point. */
        fun of(s: Stroke, ptPerDp: Float): UnderStroke? {
            val ps = PencilStroke.of(s) ?: return null
            if (ps.size < 2) return null
            if (ps.style >= 2) return dashed(ps, s, ptPerDp)
            val half = PencilInk.halfWidths(ps)
            // How far the stroke is tilted at each point, from how much wider than the pen it is
            // there (1 + 3.5 x amount); the rim thins in full from a third of the way up.
            val base = ps.width * (if (ps.pressure != null) 1.25f else 1f) / 2f
            val line = FloatArray(ps.size) {
                val amount = if (base > 0f) ((half[it] / base - 1f) / 3.5f).coerceIn(0f, 1f) else 0f
                half[it] * (1f - RIM * min(1f, amount * 3f))
            }
            val len = FloatArray(ps.size)
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (i in 0 until ps.size) {
                if (i > 0) len[i] = len[i - 1] + hypot(ps.xs[i] - ps.xs[i - 1], ps.ys[i] - ps.ys[i - 1])
                x0 = min(x0, ps.xs[i] - half[i])
                y0 = min(y0, ps.ys[i] - half[i])
                x1 = max(x1, ps.xs[i] + half[i])
                y1 = max(y1, ps.ys[i] + half[i])
            }
            return UnderStroke(ps.xs, ps.ys, ps.size, half, line, len, x0, y0, x1, y1, ps.erased, s, null, ptPerDp)
        }

        /**
         * A dashed or dotted stroke: only its dashes or dots count, each as a short line of its
         * own. They have no tilt and no pressure, so the ink is the pen's width all along.
         */
        private fun dashed(ps: PencilStroke, s: Stroke, ptPerDp: Float): UnderStroke? {
            val bits = DashBits.of(ps.xs, ps.ys, ps.size, ps.width, ptPerDp, ps.style)
            val n = bits.n
            if (n < 2) return null
            val h = ps.width / 2f
            val half = FloatArray(n) { h }
            val len = FloatArray(n)
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (i in 0 until n) {
                // Each dash starts far enough along from the last for a spot to count it as a new pass.
                if (i > 0) {
                    len[i] = len[i - 1] + hypot(bits.xs[i] - bits.xs[i - 1], bits.ys[i] - bits.ys[i - 1]) +
                        (if (bits.start[i]) h * 8f + 1f else 0f)
                }
                x0 = min(x0, bits.xs[i] - h)
                y0 = min(y0, bits.ys[i] - h)
                x1 = max(x1, bits.xs[i] + h)
                y1 = max(y1, bits.ys[i] + h)
            }
            return UnderStroke(bits.xs, bits.ys, n, half, half, len, x0, y0, x1, y1, ps.erased, s, bits.start, ptPerDp)
        }

        /** The share of a fully tilted stroke's width, on each side, that is rim and not line. */
        private const val RIM = 0.3f
    }
}

/**
 * A Paintbrush stroke, as [UnderField] needs it (item 560). The designer: "Pencil on top of
 * pencil gets darker. Pencil with paint on top of it and then new pencil doesn't get darker
 * because of the bottom layer of pencil." Where paint covers a spot, the Pencil laid there before
 * the paint no longer counts; Pencil laid after it counts as always. Where the paint itself was
 * erased, the Pencil under it counts again.
 */
class UnderPaint private constructor(
    private val xs: FloatArray,
    private val ys: FloatArray,
    private val n: Int,
    /** Half the paint's width, in points. */
    private val half: Float,
    override val left: Float,
    override val top: Float,
    override val right: Float,
    override val bottom: Float,
    /** The area eraser's passes over the paint: the radius, then x, y pairs, in points. */
    private val erased: List<FloatArray>?,
    override val from: Stroke,
    /** A stroke that holds only parts of itself: true at each point that starts a part (no paint joins it to the point before). */
    private val starts: BooleanArray? = null,
) : UnderLayer {

    /**
     * Marks in [mask] the spots of the block starting at spot ([x0], [y0]) whose middle the paint
     * covers, less what was erased of it. True when it marked any.
     */
    fun cover(mask: ByteArray, x0: Int, y0: Int, block: Int, cell: Float): Boolean {
        java.util.Arrays.fill(mask, 0.toByte())
        var any = false
        val r = half / cell
        val pieces = if (n == 1) 1 else n - 1
        for (k in 0 until pieces) {
            if (starts != null && n > 1 && starts[k + 1]) continue
            val ax = xs[k] / cell - x0
            val ay = ys[k] / cell - y0
            val bx = (if (n == 1) xs[0] else xs[k + 1]) / cell - x0
            val by = (if (n == 1) ys[0] else ys[k + 1]) / cell - y0
            val xa = max(0, floor(min(ax, bx) - r).toInt())
            val xb = min(block - 1, ceil(max(ax, bx) + r).toInt())
            val ya = max(0, floor(min(ay, by) - r).toInt())
            val yb = min(block - 1, ceil(max(ay, by) + r).toInt())
            if (xa > xb || ya > yb) continue
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            for (yy in ya..yb) for (xx in xa..xb) {
                val px = xx + 0.5f
                val py = yy + 0.5f
                val f = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
                if (hypot(px - (ax + dx * f), py - (ay + dy * f)) <= r) {
                    mask[yy * block + xx] = 1
                    any = true
                }
            }
        }
        if (!any) return false
        // What was erased of the paint is no longer over the Pencil (the same sums as UnderStroke.clearErased).
        val passes = erased ?: return true
        for (pass in passes) {
            val points = (pass.size - 1) / 2
            if (points < 1) continue
            val er = pass[0] / cell
            var k = 0
            while (k < points) {
                val last = k == points - 1
                if (last && points > 1) break
                val ax = pass[1 + 2 * k] / cell - x0
                val ay = pass[2 + 2 * k] / cell - y0
                val bx = if (last) ax else pass[3 + 2 * k] / cell - x0
                val by = if (last) ay else pass[4 + 2 * k] / cell - y0
                val xa = max(0, floor(min(ax, bx) - er).toInt())
                val xb = min(block - 1, ceil(max(ax, bx) + er).toInt())
                val ya = max(0, floor(min(ay, by) - er).toInt())
                val yb = min(block - 1, ceil(max(ay, by) + er).toInt())
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                for (yy in ya..yb) for (xx in xa..xb) {
                    val px = xx + 0.5f
                    val py = yy + 0.5f
                    val f = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
                    if (hypot(px - (ax + dx * f), py - (ay + dy * f)) <= er) mask[yy * block + xx] = 0
                }
                k++
            }
        }
        return true
    }

    companion object {
        /** Null for a stroke with no points. */
        fun of(s: Stroke): UnderPaint? {
            val ps = PencilStroke.of(s) ?: return null
            if (ps.size < 1) return null
            val half = ps.width / 2f
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (i in 0 until ps.size) {
                x0 = min(x0, ps.xs[i] - half)
                y0 = min(y0, ps.ys[i] - half)
                x1 = max(x1, ps.xs[i] + half)
                y1 = max(y1, ps.ys[i] + half)
            }
            var starts: BooleanArray? = null
            if (TexturedInk.hasParts(s, ps.size)) {
                starts = BooleanArray(ps.size)
                var at = 0
                for (p in s.partsList) {
                    starts[at] = true
                    at += p.points
                }
            }
            return UnderPaint(ps.xs, ps.ys, ps.size, half, x0, y0, x1, y1, ps.erased, s, starts)
        }
    }
}

/**
 * What the stroke being written has under it: the page's Pencil strokes as they were when the pen
 * came down. Worked out a block of spots at a time, only where it is asked for, and kept. Safe to
 * ask from any thread.
 *
 * [kept] is the field of the stroke before on the same page, in the same color (item 559): its
 * blocks are taken over, all but those a stroke added, changed or taken away since could reach,
 * so a new stroke works out only what really changed and not the whole page again.
 */
class UnderField(private val strokes: List<UnderLayer>, kept: UnderField? = null) : PencilUnder {
    private val blocks = HashMap<Long, ByteArray>()

    init {
        if (kept != null) carry(kept)
    }

    override val cell: Float get() = CELL

    /** Takes over [old]'s blocks that nothing changed since could reach (item 559). */
    private fun carry(old: UnderField) {
        val was = java.util.IdentityHashMap<Stroke, Boolean>()
        for (s in old.strokes) was[s.from] = true
        val now = java.util.IdentityHashMap<Stroke, Boolean>()
        for (s in strokes) now[s.from] = true
        // The strokes both have must still lie in the same order; if not, nothing is taken over.
        val a = old.strokes.filter { now.containsKey(it.from) }
        val b = strokes.filter { was.containsKey(it.from) }
        if (a.size != b.size) return
        for (i in a.indices) if (a[i].from !== b[i].from) return
        val changed = old.strokes.filter { !now.containsKey(it.from) } + strokes.filter { !was.containsKey(it.from) }
        val have = synchronized(old.blocks) { HashMap(old.blocks) }
        for ((k, v) in have) {
            val l = k.toInt() * BLOCK * CELL
            val t = (k shr 32).toInt() * BLOCK * CELL
            val r = l + BLOCK * CELL
            val b2 = t + BLOCK * CELL
            // The same test [make] uses to pass a stroke over for a block.
            if (changed.any { !(it.right < l || it.left > r || it.bottom < t || it.top > b2) }) continue
            blocks[k] = v
        }
    }

    override fun at(cx: Int, cy: Int): Int {
        val bx = Math.floorDiv(cx, BLOCK)
        val by = Math.floorDiv(cy, BLOCK)
        val b = block(bx, by)
        return if (b.isEmpty()) 0 else b[(cy - by * BLOCK) * BLOCK + (cx - bx * BLOCK)].toInt()
    }

    private fun block(bx: Int, by: Int): ByteArray {
        val k = (by.toLong() shl 32) or (bx.toLong() and 0xFFFFFFFFL)
        val have = synchronized(blocks) { blocks[k] }
        if (have != null) return have
        val made = make(bx, by)
        return synchronized(blocks) { blocks[k] ?: made.also { blocks[k] = it } }
    }

    /**
     * One block of spots. Each earlier stroke is walked along its line; a spot counts a new pass
     * of that stroke only when the pencil comes back to it after moving on at least a quarter of
     * the stroke's width, the way a stroke counts its own passes ([PencilInk.prepare]).
     */
    private fun make(bx: Int, by: Int): ByteArray {
        val x0 = bx * BLOCK
        val y0 = by * BLOCK
        val l = x0 * CELL
        val t = y0 * CELL
        val r = l + BLOCK * CELL
        val b = t + BLOCK * CELL
        var out: ByteArray? = null
        var last: FloatArray? = null
        var cnt: ByteArray? = null
        // Which way the pencil was going when a spot last counted a pass ([PencilInk.prepare]).
        var wentX: FloatArray? = null
        var wentY: FloatArray? = null
        var paint: ByteArray? = null
        for (layer in strokes) {
            if (layer.right < l || layer.left > r || layer.bottom < t || layer.top > b) continue
            if (layer is UnderPaint) {
                // Paint over the Pencil laid so far: those spots no longer count (item 560).
                val o = out ?: continue
                val m = paint ?: ByteArray(BLOCK * BLOCK).also { paint = it }
                if (layer.cover(m, x0, y0, BLOCK, CELL)) {
                    for (q in 0 until BLOCK * BLOCK) if (m[q] != 0.toByte()) o[q] = 0
                }
                continue
            }
            val s = layer as UnderStroke
            var touched = false
            for (i in 1 until s.n) {
                if (s.gap != null && s.gap[i]) continue
                val ax = s.xs[i - 1]
                val ay = s.ys[i - 1]
                val ex = s.xs[i]
                val ey = s.ys[i]
                val hw = max(s.half[i - 1], s.half[i])
                if (max(ax, ex) + hw < l || min(ax, ex) - hw > r || max(ay, ey) + hw < t || min(ay, ey) - hw > b) continue
                if (!touched) {
                    touched = true
                    val la = last ?: FloatArray(BLOCK * BLOCK).also { last = it }
                    java.util.Arrays.fill(la, -1e9f)
                    val ca = cnt ?: ByteArray(BLOCK * BLOCK).also { cnt = it }
                    java.util.Arrays.fill(ca, 0.toByte())
                    val wx = wentX ?: FloatArray(BLOCK * BLOCK).also { wentX = it }
                    java.util.Arrays.fill(wx, 0f)
                    val wy = wentY ?: FloatArray(BLOCK * BLOCK).also { wentY = it }
                    java.util.Arrays.fill(wy, 0f)
                }
                val la = last!!
                val ca = cnt!!
                val wx = wentX!!
                val wy = wentY!!
                val seg = s.len[i] - s.len[i - 1]
                val steps = max(1, ceil(seg / (CELL * 0.5f)).toInt())
                // What reads as line, without a tilted stroke's rim (the designer: the darkening
                // went past where two lines cross), less the half spot the smooth read of the
                // grid adds back at its edge. Never less than 0.71 of a spot, so a fine line still
                // reaches the middle of one.
                val rr = max(max(s.line[i - 1], s.line[i]) / CELL - 0.5f, 0.71f)
                // A quarter of the width, never less than two spots, never more than the two
                // widths it was: the same as the stroke's own count ([PencilInk.prepare]).
                val gap = min(hw * 4f, max(hw * 0.5f, 2f * CELL))
                // Turning back, as in the stroke's own count: the way the pencil is going, taken
                // over the last stretch of the line, only when the pen really moved that far.
                var goX = 0f
                var goY = 0f
                run {
                    val reachBack = min(gap, 10f * s.ptPerDp)
                    var k = i
                    while (k > 0 && !(s.gap != null && s.gap[k]) && s.len[i] - s.len[k] < reachBack) k--
                    if (s.len[i] - s.len[k] >= reachBack * 0.999f) {
                        val vx = ex - s.xs[k]
                        val vy = ey - s.ys[k]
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
                    val gx = (ax + (ex - ax) * f) / CELL - x0
                    val gy = (ay + (ey - ay) * f) / CELL - y0
                    val along = s.len[i - 1] + seg * f
                    val xa = max(0, floor(gx - rr).toInt())
                    val xb = min(BLOCK - 1, ceil(gx + rr).toInt())
                    val ya = max(0, floor(gy - rr).toInt())
                    val yb = min(BLOCK - 1, ceil(gy + rr).toInt())
                    for (yy in ya..yb) for (xx in xa..xb) {
                        val dx = xx + 0.5f - gx
                        val dy = yy + 0.5f - gy
                        if (dx * dx + dy * dy > rr * rr) continue
                        val q = yy * BLOCK + xx
                        val came = along - la[q] > gap
                        val back = !came && going && goX * wx[q] + goY * wy[q] < PencilInk.TURN_BACK
                        if (came || back) {
                            if (ca[q] < 40) ca[q]++
                            wx[q] = goX
                            wy[q] = goY
                        }
                        la[q] = along
                    }
                }
            }
            if (touched) {
                val o = out ?: ByteArray(BLOCK * BLOCK).also { out = it }
                val ca = cnt!!
                s.clearErased(ca, x0, y0, BLOCK, CELL)
                for (q in 0 until BLOCK * BLOCK) if (ca[q] != 0.toByte()) o[q] = min(80, o[q] + ca[q]).toByte()
            }
        }
        val o = out ?: return NONE
        for (v in o) if (v != 0.toByte()) return o
        return NONE
    }

    /**
     * The record for a stroke whose ink lies inside the box ([l], [t], [r], [b]) in points: every
     * spot the stroke can read, cut down to the part that is not empty. Null when nothing was
     * under the stroke.
     *
     * With the stroke's own points ([xs], [ys], the first [n]) and how far its ink reaches past
     * them ([reach], in points), only the blocks the ink can be in are read: the stroke never
     * reads the rest of the box, and a long or slanted stroke's box is mostly that rest.
     */
    fun bake(
        l: Float, t: Float, r: Float, b: Float,
        xs: FloatArray? = null, ys: FloatArray? = null, n: Int = 0, reach: Float = 0f,
    ): UnderGrid? {
        if (strokes.none { it is UnderStroke }) return null
        val x0 = floor(l / CELL).toInt() - 2
        val y0 = floor(t / CELL).toInt() - 2
        val w = floor(r / CELL).toInt() + 2 - x0 + 1
        val h = floor(b / CELL).toInt() + 2 - y0 + 1
        if (w <= 0 || h <= 0 || w.toLong() * h > 4_000_000L) return null
        var i0 = w
        var j0 = h
        var i1 = -1
        var j1 = -1
        val all = ByteArray(w * h)
        val bx0 = Math.floorDiv(x0, BLOCK)
        val by0 = Math.floorDiv(y0, BLOCK)
        val bw = Math.floorDiv(x0 + w - 1, BLOCK) - bx0 + 1
        val bh = Math.floorDiv(y0 + h - 1, BLOCK) - by0 + 1
        // The blocks the stroke's ink can be in: those within its reach of each piece of its
        // line, and two spots more for the smooth read at the edge.
        var near: BooleanArray? = null
        if (xs != null && ys != null && n > 0) {
            val mark = BooleanArray(bw * bh)
            val far = reach + 2f * CELL
            for (i in 0 until n) {
                val k = if (i > 0) i - 1 else 0
                val ma = Math.floorDiv(floor((min(xs[k], xs[i]) - far) / CELL).toInt() - 1, BLOCK) - bx0
                val mb = Math.floorDiv(floor((max(xs[k], xs[i]) + far) / CELL).toInt() + 1, BLOCK) - bx0
                val na = Math.floorDiv(floor((min(ys[k], ys[i]) - far) / CELL).toInt() - 1, BLOCK) - by0
                val nb = Math.floorDiv(floor((max(ys[k], ys[i]) + far) / CELL).toInt() + 1, BLOCK) - by0
                for (nn in max(0, na)..min(bh - 1, nb)) for (mm in max(0, ma)..min(bw - 1, mb)) mark[nn * bw + mm] = true
            }
            near = mark
        }
        // A block at a time; an empty block is passed over whole.
        for (by in by0 until by0 + bh) {
            for (bx in bx0 until bx0 + bw) {
                if (near != null && !near[(by - by0) * bw + (bx - bx0)]) continue
                val blk = block(bx, by)
                if (blk.isEmpty()) continue
                for (cy in max(y0, by * BLOCK) until min(y0 + h, (by + 1) * BLOCK)) {
                    for (cx in max(x0, bx * BLOCK) until min(x0 + w, (bx + 1) * BLOCK)) {
                        val v = blk[(cy - by * BLOCK) * BLOCK + (cx - bx * BLOCK)]
                        if (v == 0.toByte()) continue
                        val i = cx - x0
                        val j = cy - y0
                        all[j * w + i] = v
                        i0 = min(i0, i)
                        j0 = min(j0, j)
                        i1 = max(i1, i)
                        j1 = max(j1, j)
                    }
                }
            }
        }
        if (i1 < 0) return null
        val cw = i1 - i0 + 1
        val ch = j1 - j0 + 1
        val cells = ByteArray(cw * ch)
        for (j in 0 until ch) System.arraycopy(all, (j0 + j) * w + i0, cells, j * cw, cw)
        return UnderGrid(x0 + i0, y0 + j0, cw, ch, cells, CELL)
    }

    private companion object {
        /** Spots along one side of a block. */
        const val BLOCK = 32

        /**
         * The size of one spot, in points. Half of what Builds 99 to 103 used, so the edge of the
         * build follows a slanted line and does not come out in blocks.
         */
        const val CELL = 0.75f
        val NONE = ByteArray(0)
    }
}
