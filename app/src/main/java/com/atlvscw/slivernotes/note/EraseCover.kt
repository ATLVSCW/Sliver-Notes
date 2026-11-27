package com.atlvscw.slivernotes.note

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * For a stroke the area eraser carves (Pencil, Paintbrush): which parts of its ink the eraser's
 * passes have already wiped out (the designer: the eraser slowed down and got stuck on a page it
 * had been over many times, and stayed slow with everything erased).
 *
 * The room the stroke's ink can take up is cut into small squares ("spots", [g] points across).
 * Each spot is marked wiped once a pass of the eraser has covered every bit of it. With that:
 *
 * 1. A pass that goes only over spots that are all wiped already takes nothing off the stroke, so
 *    it is not added to it. A stroke no longer grows with every move of the eraser over a place
 *    that is already clean.
 * 2. Once every spot of the line itself is wiped, nothing of the stroke can be seen and the
 *    stroke is taken off the page, whatever the eraser's size.
 *
 * Both are worked out so that they can never change what is on the screen: a spot counts as wiped
 * only when the eraser's circle, made smaller by the spot's own size, went over its middle, and a
 * pass counts as taking nothing off only when no unwiped spot lies within the circle made larger
 * by the spot's size.
 *
 * Spots come in two kinds. The line: where the pen's line itself can be. The edge: the narrow
 * band right beside the line where a Pencil's second pass can leave a few specks. A pass near an
 * unwiped spot of either kind is kept; the stroke is taken off once the line's spots are all
 * wiped.
 *
 * Plain numbers only, nothing from Android, so it can be checked on its own. Everything is in
 * page points.
 */
internal class EraseCover private constructor(
    /** A spot's size in points. */
    private val g: Float,
    /** The lattice row of the first row kept. */
    private val row0: Int,
    /** Where each row's spots start in [col]; one more entry than there are rows. */
    private val rowStart: IntArray,
    /** Each spot's lattice column, left to right within its row. */
    private val col: IntArray,
    /** True for a spot of the line itself, false for one of the edge band. */
    private val line: BooleanArray,
    private val wiped: BooleanArray,
    lineLeft: Int,
) {
    /** How many spots of the line itself are not wiped yet. */
    var lineLeft: Int = lineLeft
        private set

    /** The same spots with their own wiped marks, so the stroke before an erase keeps its marks (Undo). */
    fun copy(): EraseCover = EraseCover(g, row0, rowStart, col, line, wiped.copyOf(), lineLeft)

    /**
     * One pass of the eraser ([pass]: the radius, then x, y pairs). Marks the spots it wipes.
     * Returns [CHANGED] if any spot was newly wiped, [NEAR] if an unwiped spot lies close enough
     * that the pass may have taken ink off it, both, or 0 when the pass took nothing off at all.
     */
    fun wipe(pass: FloatArray): Int {
        val points = (pass.size - 1) / 2
        if (points < 1) return 0
        var out = 0
        if (points == 1) return wipePiece(pass, 0, 0)
        // A long pass is taken a few pieces at a time, so each piece looks only at the spots near it.
        var from = 0
        while (from < points - 1) {
            val to = min(points - 1, from + PIECE)
            out = out or wipePiece(pass, from, to)
            from = to
        }
        return out
    }

    /** The pass's points [from] to [to] (both counted from 0), as one piece. */
    private fun wipePiece(pass: FloatArray, from: Int, to: Int): Int {
        val r = pass[0]
        val inner = r - SLACK * g
        val outer = r + SLACK * g
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (k in from..to) {
            val x = pass[1 + 2 * k]
            val y = pass[2 + 2 * k]
            x0 = min(x0, x)
            y0 = min(y0, y)
            x1 = max(x1, x)
            y1 = max(y1, y)
        }
        val rows = rowStart.size - 1
        val ra = max(0, floor((y0 - outer) / g).toInt() - 1 - row0)
        val rb = min(rows - 1, floor((y1 + outer) / g).toInt() + 1 - row0)
        val ca = floor((x0 - outer) / g).toInt() - 1
        val cb = floor((x1 + outer) / g).toInt() + 1
        val inner2 = if (inner > 0f) inner * inner else -1f
        val outer2 = outer * outer
        var out = 0
        for (row in ra..rb) {
            val end = rowStart[row + 1]
            var q = firstAtLeast(rowStart[row], end, ca)
            val cy = (row + row0 + 0.5f) * g
            while (q < end) {
                val c = col[q]
                if (c > cb) break
                if (!wiped[q]) {
                    val cx = (c + 0.5f) * g
                    var best = Float.MAX_VALUE
                    if (from == to) {
                        val dx = cx - pass[1 + 2 * from]
                        val dy = cy - pass[2 + 2 * from]
                        best = dx * dx + dy * dy
                    } else {
                        var k = from
                        while (k < to && best > inner2) {
                            val d = dist2(cx, cy, pass[1 + 2 * k], pass[2 + 2 * k], pass[3 + 2 * k], pass[4 + 2 * k])
                            if (d < best) best = d
                            k++
                        }
                    }
                    if (best <= inner2) {
                        wiped[q] = true
                        if (line[q]) lineLeft--
                        out = out or CHANGED
                    } else if (best <= outer2) {
                        out = out or NEAR
                    }
                }
                q++
            }
        }
        return out
    }

    /** The first spot from [from] up to [end] whose column is [c] or more. */
    private fun firstAtLeast(from: Int, end: Int, c: Int): Int {
        var lo = from
        var hi = end
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (col[mid] < c) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /**
     * The box (left, top, right, bottom) around every spot not wiped yet, or null when there is
     * none. When a stroke is taken off, this is the only place anything of it could still show.
     */
    fun unwipedBox(): FloatArray? {
        var x0 = Int.MAX_VALUE
        var y0 = Int.MAX_VALUE
        var x1 = Int.MIN_VALUE
        var y1 = Int.MIN_VALUE
        for (row in 0 until rowStart.size - 1) {
            for (q in rowStart[row] until rowStart[row + 1]) {
                if (wiped[q]) continue
                x0 = min(x0, col[q])
                x1 = max(x1, col[q])
                y0 = min(y0, row + row0)
                y1 = max(y1, row + row0)
            }
        }
        if (x1 < x0) return null
        return floatArrayOf(x0 * g, y0 * g, (x1 + 1) * g, (y1 + 1) * g)
    }

    /** How many spots there are, for checks. */
    val size: Int get() = col.size

    companion object {
        const val CHANGED = 1
        const val NEAR = 2

        /** Half a spot's corner to corner size, in spots, rounded up: no part of a spot is farther from its middle. */
        private const val SLACK = 0.7072f

        /** How many steps of a long pass are taken at a time. */
        private const val PIECE = 8

        /** No more lattice squares than this are looked at when a stroke's spots are worked out. */
        private const val MOST = 6_000_000L

        /**
         * The spots for a stroke through ([xs], [ys]) whose line reaches [half] to each side at
         * each point. [lineExtra] is added to that reach for soft edges; [edge] is how much farther
         * the edge band goes (0 for none). [spot] is the size wanted for a spot; a very large
         * stroke gets larger spots.
         */
        fun of(xs: FloatArray, ys: FloatArray, half: FloatArray, lineExtra: Float, edge: Float, spot: Float): EraseCover {
            val n = min(xs.size, min(ys.size, half.size))
            var widest = 0f
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (i in 0 until n) {
                widest = max(widest, half[i])
                x0 = min(x0, xs[i])
                y0 = min(y0, ys[i])
                x1 = max(x1, xs[i])
                y1 = max(y1, ys[i])
            }
            if (n == 0) return EraseCover(spot, 0, IntArray(1), IntArray(0), BooleanArray(0), BooleanArray(0), 0)
            var g = spot
            var c0: Int
            var r0: Int
            var w: Int
            var h: Int
            while (true) {
                val pad = widest + lineExtra + edge + 2f * g
                c0 = floor((x0 - pad) / g).toInt()
                r0 = floor((y0 - pad) / g).toInt()
                w = floor((x1 + pad) / g).toInt() - c0 + 1
                h = floor((y1 + pad) / g).toInt() - r0 + 1
                if (w.toLong() * h <= MOST) break
                g *= 1.5f
            }
            // 0: no ink can be here; 1: the edge band; 2: the line itself.
            val kind = ByteArray(w * h)
            val slack = SLACK * g
            for (i in 0 until n) {
                val j = if (i == 0) 0 else i - 1
                if (i == 0 && n > 1) continue
                val ax = xs[j]
                val ay = ys[j]
                val bx = xs[i]
                val by = ys[i]
                val rl = max(half[j], half[i]) + lineExtra + slack
                val re = rl + edge
                val rl2 = rl * rl
                val re2 = re * re
                val ca = max(0, floor((min(ax, bx) - re) / g).toInt() - c0)
                val cb = min(w - 1, floor((max(ax, bx) + re) / g).toInt() - c0)
                val ra = max(0, floor((min(ay, by) - re) / g).toInt() - r0)
                val rb = min(h - 1, floor((max(ay, by) + re) / g).toInt() - r0)
                for (row in ra..rb) {
                    val cy = (row + r0 + 0.5f) * g
                    val base = row * w
                    for (c in ca..cb) {
                        val at = base + c
                        if (kind[at].toInt() == 2) continue
                        val d = dist2((c + c0 + 0.5f) * g, cy, ax, ay, bx, by)
                        if (d <= rl2) kind[at] = 2 else if (d <= re2) kind[at] = 1
                    }
                }
            }
            var count = 0
            for (v in kind) if (v.toInt() != 0) count++
            val rowStart = IntArray(h + 1)
            val col = IntArray(count)
            val line = BooleanArray(count)
            var q = 0
            var lines = 0
            for (row in 0 until h) {
                rowStart[row] = q
                val base = row * w
                for (c in 0 until w) {
                    val v = kind[base + c].toInt()
                    if (v == 0) continue
                    col[q] = c + c0
                    if (v == 2) {
                        line[q] = true
                        lines++
                    }
                    q++
                }
            }
            rowStart[h] = q
            return EraseCover(g, r0, rowStart, col, line, BooleanArray(count), lines)
        }

        /** The distance, squared, from (px, py) to the piece of line from (ax, ay) to (bx, by). */
        private fun dist2(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
            val ex = px - (ax + dx * t)
            val ey = py - (ay + dy * t)
            return ex * ex + ey * ey
        }
    }
}
