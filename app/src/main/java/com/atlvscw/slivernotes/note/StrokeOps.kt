package com.atlvscw.slivernotes.note

import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Stroke
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What the lasso does with handwriting (items 28 to 39; the lasso test page,
 * pen_reference/Sliver_Lasso_Test.html): which strokes a loop or a tap picks up, and the same
 * strokes moved. The lasso only ever picks up strokes (item 30), never pictures, typed text,
 * stickies, tape or recordings.
 */
object StrokeOps {
    /** Only handwriting is picked up: strokes the engine draws (pens, pencil, brush, highlighter, marker). */
    fun pickable(item: Item): Boolean = item.kindCase == Item.KindCase.STROKE && InkShapes.builds(item.stroke)

    /** A stroke's points in page points, x and y in turn. */
    fun points(s: Stroke): FloatArray {
        val n = min(s.dxCount, s.dyCount)
        val out = FloatArray(n * 2)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            out[i * 2] = x / 100f
            out[i * 2 + 1] = y / 100f
        }
        return out
    }

    /** Whether ([x], [y]) is inside the closed shape [poly] (x and y in turn). */
    fun inside(x: Float, y: Float, poly: FloatArray): Boolean {
        var inside = false
        val n = poly.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]
            val yi = poly[i * 2 + 1]
            val xj = poly[j * 2]
            val yj = poly[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** How far ([x], [y]) is from the stroke's visible edge, in points (0 when on it). */
    fun distance(item: Item, x: Float, y: Float): Float {
        val s = item.stroke
        val p = points(s)
        if (p.isEmpty()) return Float.MAX_VALUE
        var best = Float.MAX_VALUE
        if (p.size == 2) best = hypot(x - p[0], y - p[1])
        var k = 0
        while (k + 3 < p.size) {
            best = min(best, segment(x, y, p[k], p[k + 1], p[k + 2], p[k + 3]))
            k += 2
        }
        return max(0f, best - s.width / 2f)
    }

    private fun segment(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len = dx * dx + dy * dy
        val t = if (len <= 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / len).coerceIn(0f, 1f)
        return hypot(x - (ax + t * dx), y - (ay + t * dy))
    }

    /**
     * The strokes a lasso shape picks up, by ID, bottom to top (item 30; the lasso test page).
     * [poly] is the loop as drawn (or the rectangle's four corners), in page points. With
     * [partial] on, a stroke with any point inside is picked; off, 70% of its points must be.
     * A tap (a shape shorter than [tapPt]) picks the stroke within [nearPt] of it (item 31); a
     * tiny loop that catches nothing falls back to the stroke under its middle.
     */
    fun select(items: List<Item>, poly: FloatArray, partial: Boolean, tapPt: Float, smallPt: Float, nearPt: Float): List<Long> {
        val strokes = items.filter(::pickable)
        var len = 0f
        var k = 0
        while (k + 3 < poly.size) {
            len += hypot(poly[k + 2] - poly[k], poly[k + 3] - poly[k + 1])
            k += 2
        }
        fun nearest(x: Float, y: Float): List<Long> {
            var best: Item? = null
            var bd = nearPt
            for (item in strokes) {
                val d = distance(item, x, y)
                if (d <= bd) {
                    bd = d
                    best = item
                }
            }
            return best?.let { listOf(it.id) } ?: emptyList()
        }
        if (poly.size < 6 || len < tapPt) return nearest(poly[0], poly[1])
        val got = ArrayList<Long>()
        for (item in strokes) {
            val p = points(item.stroke)
            val n = p.size / 2
            if (n == 0) continue
            var inside = 0
            for (i in 0 until n) if (inside(p[i * 2], p[i * 2 + 1], poly)) inside++
            if (if (partial) inside > 0 else inside >= 0.7f * n) got += item.id
        }
        if (got.isEmpty() && len < smallPt) {
            var cx = 0f
            var cy = 0f
            val n = poly.size / 2
            for (i in 0 until n) {
                cx += poly[i * 2]
                cy += poly[i * 2 + 1]
            }
            return nearest(cx / n, cy / n)
        }
        return got
    }

    /** The box around [items]' ink, width included: left, top, right, bottom in points; null if none. */
    fun box(items: List<Item>): FloatArray? {
        var out: FloatArray? = null
        for (item in items) {
            val b = InkErase.box(item) ?: continue
            val o = out
            out = if (o == null) b.copyOf() else floatArrayOf(min(o[0], b[0]), min(o[1], b[1]), max(o[2], b[2]), max(o[3], b[3]))
        }
        return out
    }

    /**
     * The stroke [item] moved by ([dx], [dy]) points, with the new ID [id]. Everything it carries
     * moves with it (the designer: "when the lasso moves a Pencil stroke, its record has to move
     * with it"): its points, its box, the eraser's passes over it and the Pencil's record of what
     * was under it (moved by whole spots, so the record never smears).
     */
    fun moved(item: Item, dx: Float, dy: Float, id: Long): Item {
        val s = item.stroke
        val ix = (dx * 100f).roundToInt()
        val iy = (dy * 100f).roundToInt()
        val b = s.toBuilder()
        if (b.dxCount > 0 && b.dyCount > 0) {
            b.setDx(0, b.getDx(0) + ix)
            b.setDy(0, b.getDy(0) + iy)
        }
        if (s.hasBounds()) {
            val r = s.bounds
            b.setBounds(r.toBuilder().setX(r.x + ix / 100f).setY(r.y + iy / 100f))
        }
        for (e in 0 until b.erasedCount) {
            val pass = b.getErased(e)
            if (pass.dxCount > 0 && pass.dyCount > 0) {
                b.setErased(e, pass.toBuilder().setDx(0, pass.getDx(0) + ix).setDy(0, pass.getDy(0) + iy))
            }
        }
        if (s.hasUnder()) {
            val u = s.under
            val cell = if (u.cell > 0f) u.cell else 1.5f
            b.setUnder(u.toBuilder().setX(u.x + (dx / cell).roundToInt()).setY(u.y + (dy / cell).roundToInt()))
        }
        // A Paintbrush stroke that holds only parts of itself: where each part's last stamp was
        // laid moves with it, and its pass counts move by whole squares.
        for (e in 0 until b.partsCount) {
            val part = b.getParts(e)
            if (!part.first) b.setParts(e, part.toBuilder().setAtX(part.atX + ix / 100f).setAtY(part.atY + iy / 100f))
        }
        if (s.hasCounts() && s.counts.cell > 0f) {
            val u = s.counts
            b.setCounts(u.toBuilder().setX(u.x + (dx / u.cell).roundToInt()).setY(u.y + (dy / u.cell).roundToInt()))
        }
        return item.toBuilder().setId(id).setStroke(b).build()
    }

    /**
     * The stroke [item] resized and turned (items 37, 38), with the new ID [id]: every point (x, y)
     * goes to (a x + b y + tx, c x + d y + ty), where [a] [b] [c] [d] is a uniform size change and
     * a turn (a size below 0 flips it through the middle, item 37). Everything it carries goes
     * with it: its points, its width (by the size change), its box, the eraser's passes over it
     * (their radius too), the Pencil's lean and its record of what was under it, and the
     * Paintbrush's picked up paint along its length.
     */
    fun transformed(item: Item, a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float, id: Long): Item {
        val s = item.stroke
        val k = kotlin.math.sqrt(kotlin.math.abs(a * d - b * c))
        val turnDeg = Math.toDegrees(kotlin.math.atan2(c.toDouble(), a.toDouble())).toFloat()
        fun mapSteps(dx: List<Int>, dy: List<Int>, outX: MutableList<Int>, outY: MutableList<Int>) {
            val n = min(dx.size, dy.size)
            var x = 0
            var y = 0
            var px = 0
            var py = 0
            for (i in 0 until n) {
                x += dx[i]
                y += dy[i]
                val fx = x / 100f
                val fy = y / 100f
                val nx = ((a * fx + b * fy + tx) * 100f).roundToInt()
                val ny = ((c * fx + d * fy + ty) * 100f).roundToInt()
                outX += nx - px
                outY += ny - py
                px = nx
                py = ny
            }
        }
        val bld = s.toBuilder()
        val nx = ArrayList<Int>(s.dxCount)
        val ny = ArrayList<Int>(s.dyCount)
        mapSteps(s.dxList, s.dyList, nx, ny)
        bld.clearDx().addAllDx(nx).clearDy().addAllDy(ny)
        bld.setWidth((s.width * k * 100f).roundToInt() / 100f)
        if (s.hasBounds()) {
            val r = s.bounds
            val xs = floatArrayOf(r.x, r.x + r.w, r.x + r.w, r.x)
            val ys = floatArrayOf(r.y, r.y, r.y + r.h, r.y + r.h)
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var rt = -Float.MAX_VALUE
            var bt = -Float.MAX_VALUE
            for (i in 0 until 4) {
                val x = a * xs[i] + b * ys[i] + tx
                val y = c * xs[i] + d * ys[i] + ty
                l = min(l, x)
                t = min(t, y)
                rt = max(rt, x)
                bt = max(bt, y)
            }
            bld.setBounds(r.toBuilder().setX(l).setY(t).setW(rt - l).setH(bt - t))
        }
        for (e in 0 until bld.erasedCount) {
            val pass = bld.getErased(e)
            val ex = ArrayList<Int>(pass.dxCount)
            val ey = ArrayList<Int>(pass.dyCount)
            mapSteps(pass.dxList, pass.dyList, ex, ey)
            bld.setErased(e, pass.toBuilder().clearDx().addAllDx(ex).clearDy().addAllDy(ey).setRadius(pass.radius * k))
        }
        if (bld.leanCount > 0 && kotlin.math.abs(turnDeg) > 0.001f) {
            val turn = (turnDeg * 10f).roundToInt()
            for (i in 0 until bld.leanCount) bld.setLean(i, (((bld.getLean(i) + turn) % 3600) + 3600) % 3600)
        }
        if (s.hasMix() && kotlin.math.abs(k - 1f) > 0.0001f) {
            val m = s.mix
            val mb = m.toBuilder().setStart((m.start * k).roundToInt()).clearStep()
            for (st in m.stepList) mb.addStep((st * k).roundToInt())
            bld.setMix(mb)
        }
        if (s.hasUnder()) {
            val g = UnderGrid.of(s)
            if (g == null) bld.clearUnder() else turnedUnder(g, a, b, c, d, tx, ty)?.write(bld) ?: bld.clearUnder()
        }
        // A Paintbrush stroke that holds only parts of itself: each part's state goes through
        // the same change (where its last stamp was, its directions, how far along it starts).
        // Its pass counts are pinned to the page and cannot be turned; they are let go.
        if (k > 0f) for (e in 0 until bld.partsCount) {
            val part = bld.getParts(e)
            if (part.first) continue
            bld.setParts(
                e,
                part.toBuilder()
                    .setAtX(a * part.atX + b * part.atY + tx).setAtY(c * part.atX + d * part.atY + ty)
                    .setDirX((a * part.dirX + b * part.dirY) / k).setDirY((c * part.dirX + d * part.dirY) / k)
                    .setWasX((a * part.wasX + b * part.wasY) / k).setWasY((c * part.wasX + d * part.wasY) / k)
                    .setWalked(part.walked * k),
            )
        }
        // A Smooth stroke's parts that picked up colors (item 677): the points kept beside each
        // part, which only place its rows of colors, go through the same change, and so do the
        // places kept with them.
        if (k > 0f && bld.partsCount > 0) {
            val n = min(s.dxCount, s.dyCount)
            val ox = IntArray(n)
            val oy = IntArray(n)
            var x = 0
            var y = 0
            for (i in 0 until n) {
                x += s.getDx(i)
                y += s.getDy(i)
                ox[i] = x
                oy[i] = y
            }
            fun mapX(px: Int, py: Int) = ((a * (px / 100f) + b * (py / 100f) + tx) * 100f).roundToInt()
            fun mapY(px: Int, py: Int) = ((c * (px / 100f) + d * (py / 100f) + ty) * 100f).roundToInt()
            var from = 0
            for (e in 0 until bld.partsCount) {
                val part = bld.getParts(e)
                if (part.points < 1 || from + part.points > n) break
                val before = min(part.beforeDxCount, part.beforeDyCount)
                val after = min(part.afterDxCount, part.afterDyCount)
                if (before > 0 || after > 0 || part.rows > 0) {
                    val pb = part.toBuilder().clearBeforeDx().clearBeforeDy().clearAfterDx().clearAfterDy()
                    var qx = ox[from]
                    var qy = oy[from]
                    var lx = mapX(qx, qy)
                    var ly = mapY(qx, qy)
                    for (j in 0 until before) {
                        qx += part.getBeforeDx(j)
                        qy += part.getBeforeDy(j)
                        val mx = mapX(qx, qy)
                        val my = mapY(qx, qy)
                        pb.addBeforeDx(mx - lx).addBeforeDy(my - ly)
                        lx = mx
                        ly = my
                    }
                    qx = ox[from + part.points - 1]
                    qy = oy[from + part.points - 1]
                    lx = mapX(qx, qy)
                    ly = mapY(qx, qy)
                    for (j in 0 until after) {
                        qx += part.getAfterDx(j)
                        qy += part.getAfterDy(j)
                        val mx = mapX(qx, qy)
                        val my = mapY(qx, qy)
                        pb.addAfterDx(mx - lx).addAfterDy(my - ly)
                        lx = mx
                        ly = my
                    }
                    pb.setBeforeWalked(part.beforeWalked * k)
                    if (kotlin.math.abs(k - 1f) > 0.0001f) pb.setRowAt((part.rowAt * k).roundToInt())
                    bld.setParts(e, pb)
                }
                from += part.points
            }
        }
        if (s.hasCounts()) bld.clearCounts()
        if (s.length > 0f) bld.setLength(s.length * k)
        return item.toBuilder().setId(id).setStroke(bld).build()
    }

    /**
     * The Pencil's record of what was under it (a grid pinned to the page), carried through the
     * same size change and turn: each spot of the new grid takes the spot of the old grid it
     * came from. Null when the old grid is empty or the new one would be too big.
     */
    private fun turnedUnder(g: UnderGrid, a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float): UnderGrid? {
        val det = a * d - b * c
        if (kotlin.math.abs(det) < 1e-6f) return null
        val cell = g.cell
        val x0 = g.x * cell
        val y0 = g.y * cell
        val x1 = (g.x + g.w) * cell
        val y1 = (g.y + g.h) * cell
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var btm = -Float.MAX_VALUE
        for ((px, py) in listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1)) {
            val x = a * px + b * py + tx
            val y = c * px + d * py + ty
            l = min(l, x)
            t = min(t, y)
            r = max(r, x)
            btm = max(btm, y)
        }
        val nx = kotlin.math.floor(l / cell).toInt()
        val ny = kotlin.math.floor(t / cell).toInt()
        val nw = kotlin.math.ceil(r / cell).toInt() - nx
        val nh = kotlin.math.ceil(btm / cell).toInt() - ny
        if (nw <= 0 || nh <= 0 || nw.toLong() * nh > 4_000_000L) return null
        val cells = ByteArray(nw * nh)
        // The way back: from a new spot's middle to where it was before the change.
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        var any = false
        for (j in 0 until nh) for (i in 0 until nw) {
            val x = (nx + i + 0.5f) * cell - tx
            val y = (ny + j + 0.5f) * cell - ty
            val ox = ia * x + ib * y
            val oy = ic * x + id * y
            val v = g.at(kotlin.math.floor(ox / cell).toInt(), kotlin.math.floor(oy / cell).toInt())
            if (v != 0) {
                cells[j * nw + i] = v.toByte()
                any = true
            }
        }
        return if (any) UnderGrid(nx, ny, nw, nh, cells, cell) else null
    }

    /** A new item ID: random, never 0, unique within the note in practice (Appendix B section 5). */
    fun newId(): Long {
        var id = 0L
        while (id == 0L) id = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        return id
    }
}

/**
 * The lasso's clipboard (items 34, 90): the strokes last copied or cut, as they were, with where
 * they sat. It lasts while the app is open and pastes into this note or any other.
 */
object StrokeClipboard {
    var strokes: List<Item>? = null
        private set

    /** When they were copied, to tell which clipboard is newest for the + menu's Paste. */
    var copiedAt: Long = 0L
        private set

    /**
     * True once this copy has been pasted by a long-press (the designer): the long-press Paste
     * bubble is offered once per copy, until something else is copied.
     */
    var bubbleUsed: Boolean = false

    fun put(items: List<Item>) {
        strokes = items
        copiedAt = System.currentTimeMillis()
        bubbleUsed = false
    }
}
