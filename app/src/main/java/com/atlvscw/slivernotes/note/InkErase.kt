package com.atlvscw.slivernotes.note

import com.atlvscw.slivernotes.proto.ErasePath
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.proto.Rect as PbRect
import com.atlvscw.slivernotes.proto.Stroke
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The eraser's work on a page's strokes (master items 22 to 25; Appendix B section 9, Drawing rule
 * 6). It works on the saved points, on the main thread, and only on the
 * strokes near the eraser's path; the shapes and the page picture are repaired afterwards on the
 * ink thread ([InkPages.erased]).
 *
 * 1. Stroke eraser: a stroke the eraser's tip touches goes whole.
 * 2. Area eraser: the stroke's line is filled in with points every half dp; every point whose ink
 *    the circle reaches goes, and what is left becomes new strokes, so a cut end looks like the
 *    pen's own round end. A stroke counts as touched at its visible edge.
 * 3. Every pass tests the whole path between touch points, so a fast swipe still erases.
 *
 * 4. The Fountain (items 18.6, 23): its line is the straight pieces it is drawn as, it counts as
 *    touched at its ink's own edge (thin at its tapered ends and where it was pressed lightly), a
 *    piece keeps each point's pressure, and a piece tapers at its cut ends like any Fountain
 *    stroke (the designer, master item 18.0).
 *
 * 5. The Ballpoint's thin tapered style (item 18.0): cut bluntly. A piece keeps each
 *    point's share of the tapered width in its pressure numbers and never tapers again.
 * 6. The Ballpoint's dashed and dotted styles: touched anywhere along the line, also in a gap. The
 *    dashes that are left stay where they were: a piece starts where the next dash or dot began
 *    before the erase, and the rest of a dash that was cut is kept as a short solid line.
 *
 * 7. Calligraphy (items 18.1, 23): touched anywhere on its nib's ink; a piece keeps each point's
 *    pressure, and its cut ends are the nib's own slanted end, since a piece is drawn as any
 *    Calligraphy stroke is.
 *
 * 8. The Pencil (items 18.4, 23; the designer): carved, not cut. The stroke keeps all of its
 *    points and remembers the eraser's pass (Appendix B section 5, Stroke.erased); its texture
 *    has the pass wiped out of it, so only the ink under the circle goes and the grain of what is
 *    left does not move. A pass over a part already clean is not kept, and once every spot of
 *    the line is wiped the stroke is taken off ([EraseCover]). The old engine's steps (commit
 *    cb94fde, Eraser.carve), unchanged.
 *
 * Only the strokes the engine draws ([InkShapes.builds]) can be erased; the ones not shown yet are
 * never touched. Main thread only.
 */
object InkErase {
    /** One item of a page, with what the eraser needs worked out the first time it comes near. */
    class Entry(val item: Item) {
        internal val erasable = item.kindCase == Item.KindCase.STROKE && InkShapes.builds(item.stroke)

        /** The stroke's line as points close together, in page points; made once. */
        internal var xs: FloatArray? = null
        internal var ys: FloatArray? = null

        /**
         * The Fountain: each of those points' pressure, when the stroke recorded it. A piece of a
         * thin tapered Ballpoint line: each point's share of the tapered width.
         */
        internal var press: FloatArray? = null

        /** The dashed and dotted Ballpoint only: the line filled in, with distances along it. */
        internal var fine: BallpointLine.Fine? = null

        /** The Fountain only: half the ink's width at each of those points; made once. */
        internal var halves: FloatArray? = null

        /** The Pencil only: the stroke's numbers, and which parts of its ink are wiped already. */
        internal var pencil: PencilStroke? = null
        internal var cover: EraseCover? = null

        /**
         * The Smooth Paintbrush only: for each of its points, whether the eraser's passes have
         * covered its ink whole ([COVERED]), have not ([BARE]), or it was not looked at yet.
         */
        internal var covered: ByteArray? = null

        /**
         * The Pencil and the Smooth Paintbrush: the passes of this touch of the area eraser that
         * took ink off the stroke, in order (each the radius, then x, y pairs; shared between
         * strokes, never changed). The stroke is written out with them once, by [finish].
         */
        internal var passes: ArrayList<FloatArray>? = null

        /** The box around the stroke's ink: left, top, right, bottom, in points. */
        internal val box: FloatArray? = if (erasable) boxOf(item.stroke) else null
    }

    /** What one pass of the eraser changed. */
    class Pass(
        /** Strokes taken off, by ID. */
        val removed: LongArray,
        /** New pieces, already in their places among the page's items. */
        val added: List<Item>,
        /** The box (left, top, right, bottom, in points) to draw again. */
        val dirty: FloatArray,
    )

    /** The page's items as the eraser sees them, bottom to top. */
    fun entries(page: Page): ArrayList<Entry> = page.itemsList.mapTo(ArrayList(page.itemsCount)) { Entry(it) }

    /**
     * Erases along [path] (x, y pairs in points: the touch points since the last pass, starting at
     * the last one of the pass before) with a round tip of [radius]. [entries] is changed in place:
     * the pieces of a cut stroke take its place in the layer order. Null when nothing was touched.
     * [step] is how far apart the filled in points are, half a dp in points.
     *
     * The area eraser on a Pencil or Smooth Paintbrush stroke: the stroke stays
     * in [entries] as it is and only remembers the pass; [finish] writes it out, once, when the
     * touch ends. A pass that did only that has nothing in [Pass.removed] and [Pass.added].
     */
    fun erase(
        entries: ArrayList<Entry>,
        path: FloatArray,
        radius: Float,
        mode: Int,
        highlighterOnly: Boolean,
        tapeOnly: Boolean,
        step: Float,
    ): Pass? {
        if (path.size < 2) return null
        // "Erase tape only" (item 25): Tape is not built yet, so with it on nothing can be erased.
        // "Erase highlighter only" (item 24): only Highlighter and Marker strokes are touched.
        if (tapeOnly) return null
        val pb = pathBox(path)
        var removed: ArrayList<Long>? = null
        val added = ArrayList<Item>()
        val dirty = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        // Whether a carved stroke took this pass in, to be written out by [finish].
        var held = false
        // The pass, in hundredths of a point as the page file keeps it, so the stroke drawn now
        // and the stroke read back later are wiped the same. Made once, for every stroke it touches.
        var rounded: FloatArray? = null
        fun roundedPass(): FloatArray = rounded ?: FloatArray(1 + path.size).also {
            it[0] = radius
            for (k in path.indices) it[k + 1] = (path[k] * 100f).roundToInt() / 100f
            rounded = it
        }
        var i = 0
        while (i < entries.size) {
            val e = entries[i]
            val b = e.box
            if (b == null || pb[2] + radius < b[0] || pb[0] - radius > b[2] || pb[3] + radius < b[1] || pb[1] - radius > b[3]) {
                i++
                continue
            }
            val s = e.item.stroke
            if (highlighterOnly && !Pens.behind(s.tool)) {
                i++
                continue
            }
            if (InkShapes.isPencil(s)) {
                // The Pencil is carved by the area eraser, never cut into pieces.
                val ps = e.pencil ?: PencilStroke.of(s).also { e.pencil = it }
                val reach = if (ps == null) null else e.halves ?: PencilInk.halfWidths(ps).also { e.halves = it }
                if (ps == null || reach == null || !touches(ps, reach, path, radius)) {
                    i++
                    continue
                }
                if (mode == Eraser.AREA) {
                    val ptPerDp = InkShapes.ptPerDp
                    // The stroke's marks for this touch; the entries are made anew for each touch.
                    val cover = e.cover ?: coverOf(ps, reach).also { e.cover = it }
                    // What could still show of a stroke taken off for good (specks beside its line).
                    var left: FloatArray? = null
                    var goes = false
                    if (cover.lineLeft <= 0) {
                        // A stroke whose line was wiped away already: it goes now.
                        left = cover.unwipedBox()
                        goes = true
                    } else {
                        val pass = roundedPass()
                        if (cover.wipe(pass) == 0) {
                            // The pass took nothing off this stroke.
                            i++
                            continue
                        }
                        if (cover.lineLeft <= 0) {
                            left = cover.unwipedBox()
                            goes = true
                        } else {
                            // The stroke only remembers the pass; [finish] writes it out once.
                            (e.passes ?: ArrayList<FloatArray>().also { e.passes = it }).add(pass)
                        }
                    }
                    // Only the ink under the eraser's circle changed, however wide the stroke is.
                    val pad = radius + ptPerDp + 1f
                    dirty[0] = min(dirty[0], pb[0] - pad)
                    dirty[1] = min(dirty[1], pb[1] - pad)
                    dirty[2] = max(dirty[2], pb[2] + pad)
                    dirty[3] = max(dirty[3], pb[3] + pad)
                    left?.let { u ->
                        dirty[0] = min(dirty[0], u[0] - ptPerDp)
                        dirty[1] = min(dirty[1], u[1] - ptPerDp)
                        dirty[2] = max(dirty[2], u[2] + ptPerDp)
                        dirty[3] = max(dirty[3], u[3] + ptPerDp)
                    }
                    if (!goes) {
                        held = true
                        i++
                        continue
                    }
                } else {
                    // The stroke eraser: the whole stroke goes, so its whole box is drawn again.
                    dirty[0] = min(dirty[0], b[0] - 1f)
                    dirty[1] = min(dirty[1], b[1] - 1f)
                    dirty[2] = max(dirty[2], b[2] + 1f)
                    dirty[3] = max(dirty[3], b[3] + 1f)
                }
                (removed ?: ArrayList<Long>().also { removed = it }).add(e.item.id)
                entries.removeAt(i)
                continue
            }
            if (InkShapes.isSmoothBrush(s)) {
                // The Smooth Paintbrush (item 23; the designer): like the Pencil, carved, never
                // cut into pieces. The stroke keeps all its points and remembers each pass; only
                // its own ink under the circle is left out when it is drawn.
                val xs = e.xs ?: BrushInk.pointsOf(s).let { (px, py) ->
                    e.xs = px
                    e.ys = py
                    px
                }
                val ys = e.ys!!
                val halves = e.halves ?: BrushInk.halvesOf(s, xs, ys).also { e.halves = it }
                // Whether each point's ink lies wholly under the passes so far ([COVERED]) or not
                // ([BARE]); a point not looked at yet is checked against the saved passes the
                // first time it is needed, and each pass of this touch is added as it is taken in.
                val covered = e.covered ?: ByteArray(xs.size).also { e.covered = it }
                var saved: List<FloatArray>? = null
                fun bare(j: Int): Boolean {
                    if (covered[j] == UNSEEN) {
                        val list = saved ?: brushPasses(s).also { saved = it }
                        covered[j] = if (coveredBy(list, xs[j], ys[j], halves[j])) COVERED else BARE
                    }
                    return covered[j] == BARE
                }
                // Whether this pass reaches the ink of a point that still has ink.
                var fresh = false
                for (j in xs.indices) {
                    if (covered[j] == COVERED) continue
                    if (!nearPath(xs[j], ys[j], path, radius + halves[j])) continue
                    if (bare(j)) {
                        fresh = true
                        break
                    }
                }
                if (!fresh) {
                    i++
                    continue
                }
                if (mode == Eraser.AREA) {
                    val pass = roundedPass()
                    // A stroke the eraser has fully covered is taken off.
                    var left = false
                    for (j in xs.indices) {
                        if (!bare(j)) continue
                        if (coveredByPass(pass, xs[j], ys[j], halves[j])) covered[j] = COVERED else left = true
                    }
                    val pad = radius + InkShapes.ptPerDp + 1f
                    dirty[0] = min(dirty[0], pb[0] - pad)
                    dirty[1] = min(dirty[1], pb[1] - pad)
                    dirty[2] = max(dirty[2], pb[2] + pad)
                    dirty[3] = max(dirty[3], pb[3] + pad)
                    if (!left) {
                        dirty[0] = min(dirty[0], b[0] - 1f)
                        dirty[1] = min(dirty[1], b[1] - 1f)
                        dirty[2] = max(dirty[2], b[2] + 1f)
                        dirty[3] = max(dirty[3], b[3] + 1f)
                    } else {
                        // The stroke only remembers the pass; [finish] writes it out once.
                        (e.passes ?: ArrayList<FloatArray>().also { e.passes = it }).add(pass)
                        held = true
                        i++
                        continue
                    }
                } else {
                    dirty[0] = min(dirty[0], b[0] - 1f)
                    dirty[1] = min(dirty[1], b[1] - 1f)
                    dirty[2] = max(dirty[2], b[2] + 1f)
                    dirty[3] = max(dirty[3], b[3] + 1f)
                }
                (removed ?: ArrayList<Long>().also { removed = it }).add(e.item.id)
                entries.removeAt(i)
                continue
            }
            val fountain = s.tool == Pens.FOUNTAIN
            val thin = InkShapes.isTapered(s)
            val dashed = InkShapes.isDashed(s)
            val nibbed = s.tool == Pens.CALLIGRAPHY
            val half = when {
                fountain -> s.width * FountainInk.MAX_HALF
                nibbed -> s.width * CalligraphyInk.MAX_REACH
                else -> s.width / 2f
            }
            if (e.xs == null) {
                when {
                    fountain || thin || nibbed -> fillFountain(e, step)
                    dashed -> fillDashed(e, step)
                    else -> fill(e, step)
                }
            }
            val xs = e.xs!!
            val ys = e.ys!!
            // The Fountain is touched at its ink's own edge, which is thinner at its ends and
            // where it was pressed lightly; so is the thin tapered Ballpoint.
            val taperLen = if (fountain) FountainInk.taperLength(s.width, InkShapes.ptPerDp) else 0f
            val halves = when {
                fountain -> e.halves ?: FloatArray(xs.size).also {
                    FountainInk.halves(xs, ys, xs.size, e.press, s.width, taperLen, 0, it)
                    e.halves = it
                }
                thin -> e.halves ?: FloatArray(xs.size).also {
                    val full = s.width * BallpointLine.TAPER_WIDTH
                    val share = e.press
                    if (share != null) {
                        for (j in it.indices) it[j] = full * share[j] / 2f
                    } else {
                        FountainInk.halves(xs, ys, xs.size, null, full, BallpointLine.taperLength(s.width, InkShapes.ptPerDp), 0, it)
                    }
                    e.halves = it
                }
                // Calligraphy: half the nib's length at each point.
                nibbed -> e.halves ?: FloatArray(xs.size).also {
                    CalligraphyInk.halves(xs.size, e.press, s.width, 0, it)
                    e.halves = it
                }
                else -> null
            }
            val reach = radius + half
            var any = false
            val gone = BooleanArray(xs.size) { j ->
                val px = xs[j]
                val py = ys[j]
                val r = if (halves != null) radius + halves[j] else reach
                val hit = if (nibbed && halves != null) {
                    nibNear(px, py, halves[j], path, radius, pb, step, s.leftHand)
                } else {
                    px >= pb[0] - r && px <= pb[2] + r && py >= pb[1] - r && py <= pb[3] + r &&
                        nearPath(px, py, path, r)
                }
                if (hit) any = true
                hit
            }
            if (!any) {
                i++
                continue
            }
            val pieces = ArrayList<Entry>()
            if (mode == Eraser.AREA && dashed) {
                for (stroke in dashedPieces(s, e.fine!!, gone)) {
                    val item = Item.newBuilder().setId(NoteFormat.newItemId()).setStroke(stroke).build()
                    // Filled in again when the eraser next comes near it.
                    pieces += Entry(item)
                    added += item
                }
            } else if (mode == Eraser.AREA) {
                // A thin tapered Ballpoint piece keeps each point's share of the tapered width, so
                // its cut ends stay blunt.
                val shares = if (thin && halves != null) {
                    val full = s.width * BallpointLine.TAPER_WIDTH / 2f
                    FloatArray(xs.size) { k ->
                        val share = if (full > 0f) (halves[k] / full).coerceIn(0f, 1f) else 1f
                        (share * 4095f).roundToInt() / 4095f
                    }
                } else e.press
                var start = -1
                for (j in 0..xs.size) {
                    val keep = j < xs.size && !gone[j]
                    if (keep && start < 0) start = j
                    if (!keep && start >= 0) {
                        // A piece needs at least two points; one leftover point would only be a speck.
                        if (j - start >= 2) {
                            val item = Item.newBuilder()
                                .setId(NoteFormat.newItemId())
                                .setStroke(piece(s, xs, ys, shares, start, j))
                                .build()
                            // The piece's points are already close together, so it is not filled in again.
                            // A Fountain piece's widths are worked out when the eraser next comes
                            // near it, since its cut ends taper anew.
                            pieces += Entry(item).also {
                                it.xs = xs.copyOfRange(start, j)
                                it.ys = ys.copyOfRange(start, j)
                                it.press = shares?.copyOfRange(start, j)
                            }
                            added += item
                        }
                        start = -1
                    }
                }
            }
            (removed ?: ArrayList<Long>().also { removed = it }).add(e.item.id)
            entries.removeAt(i)
            entries.addAll(i, pieces)
            i += pieces.size
            if (mode == Eraser.AREA) {
                // Only the ink under the eraser's path went; the rest of the stroke looks the same.
                // A Fountain piece tapers anew over its taper's length from each cut end.
                val pad = reach + s.width + step + 1f + taperLen
                dirty[0] = min(dirty[0], pb[0] - pad)
                dirty[1] = min(dirty[1], pb[1] - pad)
                dirty[2] = max(dirty[2], pb[2] + pad)
                dirty[3] = max(dirty[3], pb[3] + pad)
            } else {
                // The whole stroke went, so its whole box is drawn again.
                dirty[0] = min(dirty[0], b[0] - 1f)
                dirty[1] = min(dirty[1], b[1] - 1f)
                dirty[2] = max(dirty[2], b[2] + 1f)
                dirty[3] = max(dirty[3], b[3] + 1f)
            }
        }
        val gone = removed
        if (gone == null) return if (held) Pass(LongArray(0), added, dirty) else null
        return Pass(gone.toLongArray(), added, dirty)
    }

    /**
     * The end of a touch of the area eraser: every Pencil and Smooth Paintbrush
     * stroke that took passes in is written out now, once, with all of them, and takes its old
     * self's place in [entries]. What comes out is the very stroke that writing it out again at
     * every pass gave. Returned a few strokes at a time, each as a pass ([Pass.removed] the old
     * strokes, [Pass.added] the new ones, nothing more to draw again), so the ink thread can take
     * each old shape off and hand its texture straight to the new one. Main thread.
     */
    fun finish(entries: ArrayList<Entry>): List<Pass> {
        val out = ArrayList<Pass>()
        var removed = ArrayList<Long>()
        var added = ArrayList<Item>()
        val none = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in entries.indices) {
            val e = entries[i]
            val passes = e.passes ?: continue
            if (passes.isEmpty()) continue
            val s = e.item.stroke
            val ps = e.pencil
            val piece = if (ps != null) {
                val next = carvedAll(s, ps, passes)
                val item = Item.newBuilder().setId(NoteFormat.newItemId()).setStroke(next.first).build()
                InkShapes.carved(item.id, e.item.id)
                Entry(item).also {
                    it.pencil = next.second
                    it.halves = e.halves
                    it.cover = e.cover
                }
            } else {
                val item = Item.newBuilder().setId(NoteFormat.newItemId()).setStroke(brushCarvedAll(s, passes)).build()
                Entry(item).also {
                    it.xs = e.xs
                    it.ys = e.ys
                    it.halves = e.halves
                    it.covered = e.covered
                }
            }
            removed.add(e.item.id)
            added.add(piece.item)
            entries[i] = piece
            if (removed.size >= FINISH_AT_ONCE) {
                out.add(Pass(removed.toLongArray(), added, none))
                removed = ArrayList()
                added = ArrayList()
            }
        }
        if (removed.isNotEmpty()) out.add(Pass(removed.toLongArray(), added, none))
        return out
    }

    /**
     * How many strokes [finish] hands over at a time: few enough that each old Pencil shape is
     * still kept ([InkShapes.retire] keeps 512) when its new stroke asks for its texture.
     */
    private const val FINISH_AT_ONCE = 128

    // A Smooth Paintbrush point under the eraser's passes ([Entry.covered]).
    private const val UNSEEN: Byte = 0
    private const val COVERED: Byte = 1
    private const val BARE: Byte = 2

    /** Whether the eraser's path comes within [radius] of the Pencil stroke's ink anywhere. */
    private fun touches(ps: PencilStroke, reach: FloatArray, path: FloatArray, radius: Float): Boolean {
        val xs = ps.xs
        val ys = ps.ys
        if (ps.size == 1) return nearPath(xs[0], ys[0], path, radius + reach[0])
        for (i in 1 until ps.size) {
            val r = radius + max(reach[i - 1], reach[i])
            val x0 = min(xs[i - 1], xs[i]) - r
            val x1 = max(xs[i - 1], xs[i]) + r
            val y0 = min(ys[i - 1], ys[i]) - r
            val y1 = max(ys[i - 1], ys[i]) + r
            if (path.size == 2) {
                if (path[0] >= x0 && path[0] <= x1 && path[1] >= y0 && path[1] <= y1 &&
                    pointToSegment(path[0], path[1], xs[i - 1], ys[i - 1], xs[i], ys[i]) <= r
                ) return true
                continue
            }
            var k = 2
            while (k + 1 < path.size) {
                val ax = path[k - 2]
                val ay = path[k - 1]
                val bx = path[k]
                val by = path[k + 1]
                k += 2
                // A quick look at this piece's box first.
                if (max(ax, bx) < x0 || min(ax, bx) > x1 || max(ay, by) < y0 || min(ay, by) > y1) continue
                if (segmentToSegment(xs[i - 1], ys[i - 1], xs[i], ys[i], ax, ay, bx, by) <= r) return true
            }
        }
        return false
    }

    /** How far apart two pieces of line are at their closest; 0 when they cross. */
    private fun segmentToSegment(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Float {
        val d1 = (dx - cx) * (ay - cy) - (dy - cy) * (ax - cx)
        val d2 = (dx - cx) * (by - cy) - (dy - cy) * (bx - cx)
        val d3 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        val d4 = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax)
        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) && ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))) return 0f
        return min(
            min(pointToSegment(ax, ay, cx, cy, dx, dy), pointToSegment(bx, by, cx, cy, dx, dy)),
            min(pointToSegment(cx, cy, ax, ay, bx, by), pointToSegment(dx, dy, ax, ay, bx, by)),
        )
    }

    /** A Pencil stroke's [EraseCover], with the passes the stroke already has marked in it. */
    private fun coverOf(ps: PencilStroke, reach: FloatArray): EraseCover {
        val ptPerDp = InkShapes.ptPerDp
        // The Pencil's second passes can fill specks up to 3.5 dp beside its line (solid and thin
        // tapered only); the dashed and dotted styles end at their line.
        val edge = if (ps.style < 2) 3.5f * ptPerDp else 0f
        val cover = EraseCover.of(ps.xs, ps.ys, reach, COVER_SOFT_DP * ptPerDp, edge, COVER_SPOT_DP * ptPerDp)
        ps.erased?.forEach { cover.wipe(it) }
        return cover
    }

    /** The size of the spots an [EraseCover] keeps track of, and the room allowed for the ink's soft edge. */
    private const val COVER_SPOT_DP = 1.5f
    private const val COVER_SOFT_DP = 0.75f

    /**
     * A Pencil stroke with one touch's passes of the area eraser ([passes], in order) wiped out of
     * it: as the page file keeps it, and its numbers. A pass that carries on from where the
     * stroke's last pass ended, with the same eraser size, is added to that pass, so one touch of
     * the eraser is one path ([EraseRuns]).
     */
    private fun carvedAll(old: Stroke, ps: PencilStroke, passes: List<FloatArray>): Pair<Stroke, PencilStroke> {
        val was = ps.erased
        val joined = EraseRuns.join(was?.lastOrNull(), passes)
        val list = ArrayList<FloatArray>((was?.size ?: 0) + joined.runs.size)
        was?.let { list.addAll(it) }
        joined.grown?.let { list[list.size - 1] = it }
        val b = old.toBuilder()
        if (old.erasedCount == list.size) {
            joined.grown?.let { b.setErased(list.size - 1, erasePath(it)) }
            for (run in joined.runs) {
                list += run
                b.addErased(erasePath(run))
            }
        } else {
            // Never expected: every pass is written out again.
            list.addAll(joined.runs)
            b.clearErased()
            for (one in list) b.addErased(erasePath(one))
        }
        val next = PencilStroke(ps.color, ps.width, ps.xs, ps.ys, ps.size, ps.pressure, ps.style, ps.tilt, ps.lean, ps.tiltStart, list, ps.level, ps.under)
        return b.build() to next
    }

    /** A Smooth Paintbrush stroke's eraser passes: each the radius, then x, y pairs, in points. */
    private fun brushPasses(s: Stroke): List<FloatArray> = s.erasedList.map { p ->
        val n = min(p.dxCount, p.dyCount)
        val out = FloatArray(1 + n * 2)
        out[0] = p.radius
        var x = 0
        var y = 0
        for (k in 0 until n) {
            x += p.getDx(k)
            y += p.getDy(k)
            out[1 + k * 2] = x / 100f
            out[2 + k * 2] = y / 100f
        }
        out
    }

    /** Whether the brush's ink around a point ([half] wide each way) lies wholly under the passes. */
    private fun coveredBy(passes: List<FloatArray>, px: Float, py: Float, half: Float): Boolean {
        for (p in passes) {
            val reach = p[0] - half
            if (reach < 0f || p.size < 3) continue
            if (nearPath(px, py, p.copyOfRange(1, p.size), reach)) return true
        }
        return false
    }

    /** [coveredBy] for one pass, without copying it. */
    private fun coveredByPass(p: FloatArray, px: Float, py: Float, half: Float): Boolean {
        val reach = p[0] - half
        if (reach < 0f || p.size < 3) return false
        if (p.size == 3) return hypot(px - p[1], py - p[2]) <= reach
        var i = 3
        while (i + 1 < p.size) {
            if (pointToSegment(px, py, p[i - 2], p[i - 1], p[i], p[i + 1]) <= reach) return true
            i += 2
        }
        return false
    }

    /**
     * A Smooth Paintbrush stroke with one touch's passes of the area eraser ([passes], in order)
     * kept with it. A pass that carries on from where the last one ended, with the same eraser
     * size, is added to that pass, so one touch of the eraser is one path ([EraseRuns]).
     */
    private fun brushCarvedAll(old: Stroke, passes: List<FloatArray>): Stroke {
        val b = old.toBuilder()
        val joined = EraseRuns.join(brushPasses(old).lastOrNull(), passes)
        joined.grown?.let { b.setErased(old.erasedCount - 1, erasePath(it)) }
        for (run in joined.runs) b.addErased(erasePath(run))
        return b.build()
    }

    /** One pass as the page file keeps it: points in hundredths of a point, each a change from the one before. */
    private fun erasePath(pass: FloatArray): ErasePath {
        val b = ErasePath.newBuilder().setRadius(pass[0])
        var lastX = 0
        var lastY = 0
        var k = 1
        while (k + 1 < pass.size) {
            val x = (pass[k] * 100f).roundToInt()
            val y = (pass[k + 1] * 100f).roundToInt()
            b.addDx(x - lastX)
            b.addDy(y - lastY)
            lastX = x
            lastY = y
            k += 2
        }
        return b.build()
    }

    /** The IDs of the strokes the engine draws among [items], bottom to top. */
    @JvmName("orderOfItems")
    fun order(items: List<Item>): LongArray {
        val out = ArrayList<Long>()
        for (item in items) if (item.kindCase == Item.KindCase.STROKE && InkShapes.builds(item.stroke)) out += item.id
        return out.toLongArray()
    }

    /** The box around the item's ink (left, top, right, bottom, in points) if the engine draws it. */
    fun box(item: Item): FloatArray? =
        if (item.kindCase == Item.KindCase.STROKE && InkShapes.builds(item.stroke)) boxOf(item.stroke) else null

    /** The IDs of the strokes the engine draws, bottom to top. */
    fun order(entries: List<Entry>): LongArray {
        var n = 0
        for (e in entries) if (e.erasable) n++
        val out = LongArray(n)
        var k = 0
        for (e in entries) if (e.erasable) out[k++] = e.item.id
        return out
    }

    /** The page without its handwriting (item 26): every stroke goes, everything else stays. */
    fun withoutStrokes(page: Page): Page {
        val rest = page.itemsList.filter { it.kindCase != Item.KindCase.STROKE }
        if (rest.size == page.itemsCount) return page
        return page.toBuilder().clearItems().addAllItems(rest).build()
    }

    /**
     * Fills in the stroke's line with points no more than [step] apart. The points are on the very
     * line the stroke is drawn as ([InkShapes]): a curve through each saved point to the middle of
     * the next two, then a straight last piece.
     */
    private fun fill(e: Entry, step: Float) {
        val s = e.item.stroke
        val n = min(s.dxCount, s.dyCount)
        val px = FloatArray(n)
        val py = FloatArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            px[i] = x / 100f
            py[i] = y / 100f
        }
        if (n <= 1) {
            e.xs = px
            e.ys = py
            return
        }
        val xs = ArrayList<Float>(n * 2)
        val ys = ArrayList<Float>(n * 2)
        var sx = px[0]
        var sy = py[0]
        xs += sx
        ys += sy
        for (i in 1 until n - 1) {
            val cx = px[i]
            val cy = py[i]
            val ex = (px[i] + px[i + 1]) / 2f
            val ey = (py[i] + py[i + 1]) / 2f
            val m = max(1, ceil((hypot(cx - sx, cy - sy) + hypot(ex - cx, ey - cy)) / step).toInt())
            for (q in 1..m) {
                val t = q.toFloat() / m
                val u = 1f - t
                xs += u * u * sx + 2f * u * t * cx + t * t * ex
                ys += u * u * sy + 2f * u * t * cy + t * t * ey
            }
            sx = ex
            sy = ey
        }
        val lx = px[n - 1]
        val ly = py[n - 1]
        val m = max(1, ceil(hypot(lx - sx, ly - sy) / step).toInt())
        for (q in 1..m) {
            val t = q.toFloat() / m
            xs += sx + (lx - sx) * t
            ys += sy + (ly - sy) * t
        }
        e.xs = xs.toFloatArray()
        e.ys = ys.toFloatArray()
    }

    /**
     * Calligraphy: whether the eraser's path comes within [radius] of the nib's ink at a point.
     * The nib is a thin slab [half] x 2 long at 45 degrees; it is tested at spots along its
     * length close enough together that the eraser cannot pass between two of them.
     */
    private fun nibNear(px: Float, py: Float, half: Float, path: FloatArray, radius: Float, pb: FloatArray, step: Float, left: Boolean): Boolean {
        val r = radius + CalligraphyInk.thick(half, InkShapes.ptPerDp)
        val far = r + half
        if (px < pb[0] - far || px > pb[2] + far || py < pb[1] - far || py > pb[3] + far) return false
        val k = max(1, ceil(half * 2f / max(radius, step)).toInt())
        for (q in 0..k) {
            val t = -half + half * 2f * q / k
            if (nearPath(px + (if (left) -CalligraphyInk.UX else CalligraphyInk.UX) * t, py + CalligraphyInk.UY * t, path, r)) return true
        }
        return false
    }

    /** The dashed and dotted Ballpoint: the line as it is drawn, filled in, with distances along it. */
    private fun fillDashed(e: Entry, step: Float) {
        val s = e.item.stroke
        val n = min(s.dxCount, s.dyCount)
        val px = FloatArray(n)
        val py = FloatArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            px[i] = x / 100f
            py[i] = y / 100f
        }
        val fine = BallpointLine.onLine(px, py, n, step)
        e.fine = fine
        e.xs = fine.xs
        e.ys = fine.ys
    }

    /**
     * What is left of a dashed or dotted Ballpoint line after the area eraser took the points
     * marked in [gone]. The dashes sit by distance from the line's start, so a piece must not
     * start its dashes afresh, or every dash after the cut would shift:
     *
     * 1. A piece starts exactly where the next dash or dot began on the line before the erase.
     * 2. If the cut fell inside a dash, the rest of that dash is kept as its own short solid line,
     *    which looks the same as the part of the dash it was.
     * 3. A piece's end needs no care: its last dash simply stops at the cut.
     *
     * The old engine's steps (commit cb94fde, Eraser.splitDashed), unchanged.
     */
    private fun dashedPieces(s: Stroke, fine: BallpointLine.Fine, gone: BooleanArray): List<Stroke> {
        val ptPerDp = InkShapes.ptPerDp
        val arcs = fine.arcs
        val style = s.styleValue
        val dash = BallpointLine.dash(style, s.width, ptPerDp)
        val period = BallpointLine.period(style, s.width, ptPerDp)
        val dotted = style == BallpointLine.DOTTED
        // Closer than this to a dash's start counts as on it.
        val close = 0.001f * ptPerDp
        val out = ArrayList<Stroke>()
        var start = -1
        for (i in 0..arcs.size) {
            val keep = i < arcs.size && !gone[i]
            if (keep && start < 0) start = i
            if (!keep && start >= 0) {
                val a0 = arcs[start]
                val end = arcs[i - 1]
                val k = floor(a0 / period)
                val phase = a0 - k * period
                // Where the next dash or dot begins at or after the piece's first point.
                val next = if (phase <= close) a0 else (k + 1f) * period
                if (!dotted && phase > close && phase < dash) {
                    // The cut fell inside a dash: what is left of that dash, as a solid line.
                    val to = min(end, k * period + dash)
                    if (to > a0) {
                        val (px, py) = BallpointLine.part(fine, start, i, a0, to)
                        out += piece(s, px, py, null, 0, px.size, BallpointLine.SOLID)
                    }
                }
                // A dotted piece may be a single dot; a dashed one needs some length.
                if (next < end || (dotted && next <= end)) {
                    val (px, py) = BallpointLine.part(fine, start, i, next, end)
                    out += piece(s, px, py, null, 0, px.size, style)
                }
                start = -1
            }
        }
        return out
    }

    /**
     * The Fountain and the thin tapered Ballpoint: fills in the stroke's line with points no more
     * than [step] apart, on the straight pieces it is drawn as ([FountainInk]), each new point's
     * pressure eased evenly between the two pen points it lies between. On a piece of a thin
     * tapered Ballpoint line the pressure numbers are the points' shares of the tapered width.
     */
    private fun fillFountain(e: Entry, step: Float) {
        val s = e.item.stroke
        val n = min(s.dxCount, s.dyCount)
        val px = FloatArray(n)
        val py = FloatArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            px[i] = x / 100f
            py[i] = y / 100f
        }
        val pp = FountainInk.pressureOf(s, n)
        if (n <= 1) {
            e.xs = px
            e.ys = py
            e.press = pp
            return
        }
        val xs = ArrayList<Float>(n * 2)
        val ys = ArrayList<Float>(n * 2)
        val ps = if (pp != null) ArrayList<Float>(n * 2) else null
        xs += px[0]
        ys += py[0]
        ps?.add(pp!![0])
        for (i in 1 until n) {
            val m = max(1, ceil(hypot(px[i] - px[i - 1], py[i] - py[i - 1]) / step).toInt())
            for (q in 1..m) {
                val t = q.toFloat() / m
                xs += px[i - 1] + (px[i] - px[i - 1]) * t
                ys += py[i - 1] + (py[i] - py[i - 1]) * t
                ps?.add(pp!![i - 1] + (pp[i] - pp[i - 1]) * t)
            }
        }
        e.xs = xs.toFloatArray()
        e.ys = ys.toFloatArray()
        e.press = ps?.toFloatArray()
    }

    /**
     * Points [from] until [to] of a cut stroke as a new stroke, saved as the page file keeps it.
     * [press] is each point's pressure, kept only for a stroke that recorded it.
     */
    private fun piece(
        old: Stroke,
        xs: FloatArray,
        ys: FloatArray,
        press: FloatArray?,
        from: Int,
        to: Int,
        style: Int = old.styleValue,
    ): Stroke {
        fun round2(v: Float) = (v * 100f).roundToInt() / 100f
        val b = Stroke.newBuilder()
            .setTool(old.tool)
            .setColor(old.color)
            .setWidth(old.width)
            .setStraightened(old.straightened)
        // The line style (the Ballpoint's); solid is left unset.
        if (style != 0) b.setStyleValue(style)
        // Calligraphy: a piece keeps the hand its stroke was drawn with.
        if (old.leftHand) b.setLeftHand(true)
        var lastX = 0
        var lastY = 0
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in from until to) {
            val x = (xs[i] * 100f).roundToInt()
            val y = (ys[i] * 100f).roundToInt()
            b.addDx(x - lastX)
            b.addDy(y - lastY)
            lastX = x
            lastY = y
            x0 = min(x0, xs[i])
            y0 = min(y0, ys[i])
            x1 = max(x1, xs[i])
            y1 = max(y1, ys[i])
        }
        if (press != null) for (i in from until to) b.addPressure((press[i] * 4095f).roundToInt().coerceIn(0, 4095))
        // A Pencil stroke's Tilt slider amount and what it had under it stay with its pieces.
        if (old.tiltLevel > 0f) b.setTiltLevel(old.tiltLevel)
        if (old.hasUnder()) b.setUnder(old.under)
        val pad = old.width / 2f
        b.setBounds(
            PbRect.newBuilder()
                .setX(round2(x0 - pad))
                .setY(round2(y0 - pad))
                .setW(round2(x1 - x0 + old.width))
                .setH(round2(y1 - y0 + old.width))
                .build(),
        )
        return b.build()
    }

    /** The box around a stroke's ink, from its points, so it never depends on the saved box. */
    private fun boxOf(s: Stroke): FloatArray? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0) return null
        var x = 0
        var y = 0
        var x0 = Int.MAX_VALUE
        var y0 = Int.MAX_VALUE
        var x1 = Int.MIN_VALUE
        var y1 = Int.MIN_VALUE
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            x0 = min(x0, x)
            y0 = min(y0, y)
            x1 = max(x1, x)
            y1 = max(y1, y)
        }
        // The Fountain's ink is wider than its width where it was pressed hard (item 19).
        val pad = when (s.tool) {
            // The Pencil's box is the room its texture can take up.
            Pens.PENCIL -> PencilInk.boxPad(s.width, InkShapes.ptPerDp)
            Pens.FOUNTAIN -> s.width * FountainInk.MAX_HALF
            Pens.CALLIGRAPHY -> s.width * CalligraphyInk.MAX_REACH
            // The Highlighter's flat (square) ends reach farther at a slant.
            Pens.HIGHLIGHTER -> s.width * 0.72f
            else -> s.width / 2f
        }
        return floatArrayOf(x0 / 100f - pad, y0 / 100f - pad, x1 / 100f + pad, y1 / 100f + pad)
    }

    private fun pathBox(path: FloatArray): FloatArray {
        val box = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        var i = 0
        while (i + 1 < path.size) {
            box[0] = min(box[0], path[i])
            box[1] = min(box[1], path[i + 1])
            box[2] = max(box[2], path[i])
            box[3] = max(box[3], path[i + 1])
            i += 2
        }
        return box
    }

    /** Whether ([px], [py]) is within [reach] of the eraser's path anywhere along it. */
    private fun nearPath(px: Float, py: Float, path: FloatArray, reach: Float): Boolean {
        if (path.size == 2) return hypot(px - path[0], py - path[1]) <= reach
        var i = 2
        while (i + 1 < path.size) {
            if (pointToSegment(px, py, path[i - 2], path[i - 1], path[i], path[i + 1]) <= reach) return true
            i += 2
        }
        return false
    }

    private fun pointToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + dx * t), py - (ay + dy * t))
    }
}
