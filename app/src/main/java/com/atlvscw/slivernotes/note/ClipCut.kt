package com.atlvscw.slivernotes.note

import android.graphics.Path
import kotlin.math.abs

/**
 * Lasso crop only cuts (the designer): a new lasso shape on a picture that already has one keeps
 * only what is inside both. Undo brings back what was cut.
 *
 * Shapes are the stored clip_path form: x, y pairs, fractions 0 to 1 of the whole picture. The
 * stored form is one closed outline drawn with Android's default (winding) fill, so the result,
 * which can be several pieces or have holes, is written as one outline: each piece turned the
 * right way (pieces one way, holes the other), joined by a line out and the same line back, which
 * add nothing to the shape.
 */
object ClipCut {
    private const val SCALE = 10000f

    /** What is inside both [old] and [new], or null when nothing is left. */
    fun intersect(old: List<Float>, new: List<Float>): List<Float>? {
        val result = Path()
        if (!result.op(toPath(old), toPath(new), Path.Op.INTERSECT)) return null
        if (result.isEmpty) return null
        val pieces = contours(result).filter { it.size >= 6 && abs(area(it)) > 1f }
        if (pieces.isEmpty()) return null
        // How deep each piece sits inside the others (by the winding fill of the result) says
        // whether it is a piece (even) or a hole (odd).
        val turned = pieces.mapIndexed { i, piece ->
            val px = piece[0]
            val py = piece[1]
            var depth = 0
            for (j in pieces.indices) if (j != i && inside(pieces[j], px, py)) depth++
            val wantPositive = depth % 2 == 0
            if ((area(piece) > 0f) == wantPositive) piece else reversed(piece)
        }
        val out = ArrayList<Float>()
        val startX = turned[0][0]
        val startY = turned[0][1]
        for ((n, piece) in turned.withIndex()) {
            for (v in piece) out.add(v)
            if (n > 0) {
                // Back to this piece's first point, then back along the joining line.
                out.add(piece[0]); out.add(piece[1])
                out.add(startX); out.add(startY)
            } else {
                out.add(piece[0]); out.add(piece[1])
            }
        }
        return out.map { it / SCALE }
    }

    private fun toPath(pts: List<Float>): Path {
        val path = Path()
        var k = 0
        while (k + 1 < pts.size) {
            val x = pts[k] * SCALE
            val y = pts[k + 1] * SCALE
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            k += 2
        }
        path.close()
        return path
    }

    /** The outlines of [path] as x, y lists (its edges are all straight, so its corners are exact). */
    private fun contours(path: Path): List<List<Float>> {
        val a = path.approximate(0.25f)
        val list = ArrayList<List<Float>>()
        var cur = ArrayList<Float>()
        var k = 0
        var lastFraction = -1f
        while (k + 2 < a.size) {
            val f = a[k]
            if (f == lastFraction && cur.isNotEmpty()) {
                // The same fraction twice: a new outline starts here.
                list.add(cur)
                cur = ArrayList()
            }
            cur.add(a[k + 1]); cur.add(a[k + 2])
            lastFraction = f
            k += 3
        }
        if (cur.isNotEmpty()) list.add(cur)
        // An outline ends where it began; drop the repeated last corner.
        return list.map { c ->
            if (c.size >= 4 && c[0] == c[c.size - 2] && c[1] == c[c.size - 1]) c.subList(0, c.size - 2) else c
        }
    }

    private fun area(c: List<Float>): Float {
        var s = 0f
        val n = c.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += c[i * 2] * c[j * 2 + 1] - c[j * 2] * c[i * 2 + 1]
        }
        return s / 2f
    }

    private fun reversed(c: List<Float>): List<Float> {
        val out = ArrayList<Float>(c.size)
        for (i in c.size / 2 - 1 downTo 0) { out.add(c[i * 2]); out.add(c[i * 2 + 1]) }
        return out
    }

    private fun inside(c: List<Float>, x: Float, y: Float): Boolean {
        var hit = false
        val n = c.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = c[i * 2]; val yi = c[i * 2 + 1]
            val xj = c[j * 2]; val yj = c[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) hit = !hit
            j = i
        }
        return hit
    }
}
