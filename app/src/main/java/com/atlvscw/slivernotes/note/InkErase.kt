package com.atlvscw.slivernotes.note

import com.atlvscw.slivernotes.proto.ErasePath
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.proto.Rect as PbRect
import com.atlvscw.slivernotes.proto.Stroke
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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
            val texturedBrush = TexturedInk.isTextured(s)
            if (InkShapes.isSmoothBrush(s) || texturedBrush) {
                // The Textured Paintbrush is carved the same way, from its own width.
                // The Smooth Paintbrush (item 23; the designer): like the Pencil, carved, never
                // cut into pieces. The stroke keeps all its points and remembers each pass; only
                // its own ink under the circle is left out when it is drawn.
                val xs = e.xs ?: BrushInk.pointsOf(s).let { (px, py) ->
                    e.xs = px
                    e.ys = py
                    px
                }
                val ys = e.ys!!
                val halves = e.halves ?: (
                    if (texturedBrush) FloatArray(xs.size) { TexturedInk.half(s.width) } else BrushInk.halvesOf(s, xs, ys)
                    ).also { e.halves = it }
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
     *
     * A Paintbrush stroke with nothing left to show, once this touch's passes are counted with
     * its saved ones ([brushHidden]), is taken off here and not written out again (item 654).
     */
    fun finish(entries: ArrayList<Entry>): List<Pass> {
        val out = ArrayList<Pass>()
        var removed = ArrayList<Long>()
        var added = ArrayList<Item>()
        val none = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        var i = -1
        while (++i < entries.size) {
            val e = entries[i]
            val passes = e.passes ?: continue
            if (passes.isEmpty()) continue
            val s = e.item.stroke
            val ps = e.pencil
            if (ps == null && brushHidden(s, brushPasses(s) + passes, InkShapes.ptPerDp)) {
                // Its passes have wiped everything it shows already, so nothing is drawn again.
                removed.add(e.item.id)
                entries.removeAt(i--)
                if (removed.size >= FINISH_AT_ONCE) {
                    out.add(Pass(removed.toLongArray(), added, none))
                    removed = ArrayList()
                    added = ArrayList()
                }
                continue
            }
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
     * Whether nothing of a Paintbrush stroke (Smooth or Textured) still shows: all of its ink
     * lies under [passes] (each the radius, then x, y pairs) taken together (item 654). A stroke
     * with even one speck left outside them stays.
     */
    private fun brushHidden(s: Stroke, passes: List<FloatArray>, ptPerDp: Float): Boolean {
        if (passes.isEmpty() || s.width <= 0f) return false
        val (xs, ys) = BrushInk.pointsOf(s)
        val n = xs.size
        if (n == 0) return false
        val ink: FloatArray
        if (TexturedInk.isTextured(s)) {
            ink = stampInk(TexturedInk.stampsPlain(s, xs, ys, ptPerDp, null))
        } else {
            // A circle at every point and the shape around each two, as the ink is drawn.
            val halves = BrushInk.halvesOf(s, xs, ys)
            val starts = BrushInk.startsOf(s, n)
            val lines = max(1, n - 1)
            ink = FloatArray(lines * 5)
            for (k in 0 until lines) {
                // No ink joins the last point of one part to the first of the next.
                val b = if (starts != null && k + 1 < n && starts[k + 1]) k else min(k + 1, n - 1)
                ink[k * 5] = xs[k]
                ink[k * 5 + 1] = ys[k]
                ink[k * 5 + 2] = xs[b]
                ink[k * 5 + 3] = ys[b]
                ink[k * 5 + 4] = max(halves[k], halves[b])
            }
        }
        return allUnder(ink, passes, HIDDEN_MARGIN_DP * ptPerDp)
    }

    /**
     * A Textured stroke's stamps as [allUnder] takes ink: five numbers each. A stamp's paint is
     * round, a little shorter along the stroke and a little wider across it: it lies inside a
     * line across the stroke with round ends as wide as the stamp is long.
     */
    private fun stampInk(stamps: TexturedStamps): FloatArray {
        val tail = stamps.tail.size / TexturedStamps.EACH
        val ink = FloatArray((stamps.settledCount + tail) * 5)
        val half = stamps.d / 2f
        var o = 0
        fun take(a: FloatArray, count: Int) {
            for (k in 0 until count) {
                val at = k * TexturedStamps.EACH
                val turn = a[at + 3]
                val rad = Math.toRadians(a[at + 2].toDouble())
                val across = half * 2f * turn
                val ox = -sin(rad).toFloat() * across
                val oy = cos(rad).toFloat() * across
                ink[o] = a[at] - ox
                ink[o + 1] = a[at + 1] - oy
                ink[o + 2] = a[at] + ox
                ink[o + 3] = a[at + 1] + oy
                ink[o + 4] = half * (1f - turn)
                o += 5
            }
        }
        take(stamps.settled, stamps.settledCount)
        take(stamps.tail, tail)
        return ink
    }

    /** How far inside the eraser's edge ink must lie to count as wiped, and how far past its own edge ink may show. */
    private const val HIDDEN_MARGIN_DP = 0.4f

    /** The smallest squares [allUnder] looks at are this wide, in points. */
    private const val HIDDEN_SMALLEST = 0.1f

    /** The most squares [allUnder] looks at for one stroke; past that the stroke stays. */
    private const val HIDDEN_SQUARES = 400_000

    /** The smallest squares looked at to tell which stamps still show, in points. */
    private const val SHOWING_SMALLEST = 0.5f

    /** A stretch of a stroke is only thrown away when it is at least this many stamp runs long. */
    private const val TRIM_RUNS = 12

    /** The same for the Smooth brush, in lines from one pen reading to the next. */
    private const val TRIM_LINES = 24

    /** The squares used to tell which eraser passes still touch what is left, in points. */
    private const val TRIM_CELL = 8f

    /**
     * Whether all of [ink] lies under [passes] taken together. [ink] is lines with round ends,
     * five numbers each: both ends (x, y) and how far the ink reaches from the line; a line whose
     * ends are the same spot is a circle. A pass is its radius, then x, y pairs. All in points.
     *
     * It never says yes when something still shows: each pass counts as [margin] narrower than
     * it is, and the ink, whose own edge is soft by less, as half of [margin] wider. So a stroke
     * the passes cover only just may stay; that costs nothing.
     */
    internal fun allUnder(ink: FloatArray, passes: List<FloatArray>, margin: Float): Boolean {
        val n = ink.size / 5
        if (n == 0 || passes.isEmpty()) return false
        // The ink's own edge is soft by less than the eraser's is.
        val soft = margin / 2f
        // The boxes first: ink outside the passes' box shows.
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (k in 0 until n) {
            val o = k * 5
            val r = ink[o + 4] + soft
            x0 = min(x0, min(ink[o], ink[o + 2]) - r)
            y0 = min(y0, min(ink[o + 1], ink[o + 3]) - r)
            x1 = max(x1, max(ink[o], ink[o + 2]) + r)
            y1 = max(y1, max(ink[o + 1], ink[o + 3]) + r)
        }
        var p0 = Float.MAX_VALUE
        var q0 = Float.MAX_VALUE
        var p1 = -Float.MAX_VALUE
        var q1 = -Float.MAX_VALUE
        for (p in passes) {
            val r = p[0] - margin
            if (r <= 0f) continue
            var i = 1
            while (i + 1 < p.size) {
                p0 = min(p0, p[i] - r)
                q0 = min(q0, p[i + 1] - r)
                p1 = max(p1, p[i] + r)
                q1 = max(q1, p[i + 1] + r)
                i += 2
            }
        }
        if (x0 < p0 || y0 < q0 || x1 > p1 || y1 > q1) return false
        // A few spots next: the middle of some of the lines.
        val stride = max(1, n / 24)
        var k = 0
        while (k < n) {
            val o = k * 5
            val mx = (ink[o] + ink[o + 2]) / 2f
            val my = (ink[o + 1] + ink[o + 3]) / 2f
            var hit = false
            for (p in passes) {
                val r = p[0] - margin
                if (r <= 0f || p.size < 3) continue
                var i = 1
                while (i + 1 < p.size) {
                    val last = i + 3 >= p.size
                    val d = dist2(mx, my, p[i], p[i + 1], if (last) p[i] else p[i + 2], if (last) p[i + 1] else p[i + 3])
                    if (d <= r * r) {
                        hit = true
                        break
                    }
                    i += 2
                }
                if (hit) break
            }
            if (!hit) return false
            k += stride
        }
        // Then the whole of it, square by square ([Squares]).
        val pass = passLines(passes, margin)
        val side = max(x1 - x0, y1 - y0) / 2f
        return Squares(ink, n, soft, pass, pass.size / 5).clear((x0 + x1) / 2f, (y0 + y1) / 2f, side)
    }

    /**
     * The passes as lines with round ends, five numbers each (both ends, then the radius less
     * [margin]). A pass's points lie close together; the ones nearly in a line are left out first.
     */
    private fun passLines(passes: List<FloatArray>, margin: Float): FloatArray {
        var lines = 0
        val thin = passes.map { p -> thinned(p).also { lines += max(1, (it.size - 1) / 2 - 1) } }
        val pass = FloatArray(lines * 5)
        var o = 0
        for (p in thin) {
            val r = p[0] - margin
            if (r <= 0f || p.size < 3) continue
            var i = 1
            while (i + 1 < p.size) {
                // The line to the next point; a pass of one point is a circle.
                val last = i + 3 >= p.size
                if (last && i > 1) break
                pass[o] = p[i]
                pass[o + 1] = p[i + 1]
                pass[o + 2] = if (last) p[i] else p[i + 2]
                pass[o + 3] = if (last) p[i + 1] else p[i + 3]
                pass[o + 4] = r
                o += 5
                i += 2
            }
        }
        return if (o == pass.size) pass else pass.copyOf(o)
    }

    /**
     * [allUnder]'s close look. A square is clear when no ink reaches into it, or when it lies
     * wholly under one pass. A square that is neither is cut into four smaller ones, each looked
     * at the same way with only the ink and the passes near it, down to squares
     * [HIDDEN_SMALLEST] wide: one of those still not clear means ink may show there. A square
     * whose middle is ink with no pass over it settles it at once: ink shows.
     */
    private class Squares(
        private val ink: FloatArray,
        private val inks: Int,
        private val soft: Float,
        private val pass: FloatArray,
        private val passes: Int,
    ) {
        /** The ink and passes near each square being looked at, by number, one square after another. */
        private var ids = IntArray(inks + passes + 4096)
        private var top = 0
        private var looked = 0

        private fun push(id: Int) {
            if (top == ids.size) ids = ids.copyOf(ids.size * 2)
            ids[top++] = id
        }

        /** Whether the square around ([cx], [cy]), [half] its width each way, holds no ink outside the passes. */
        fun clear(cx: Float, cy: Float, half: Float): Boolean {
            for (i in 0 until inks) ids[i] = i
            for (i in 0 until passes) ids[inks + i] = i
            top = inks + passes
            return square(cx, cy, half, 0, inks, inks, inks + passes)
        }

        /**
         * Which of the ink's lines may still show, in the square around ([cx], [cy]): one that
         * comes out false lies wholly under the passes. A line near a spot no pass covers
         * counts as showing even when it only comes close, so more may be kept than must be.
         */
        fun showing(cx: Float, cy: Float, half: Float): BooleanArray {
            for (i in 0 until inks) ids[i] = i
            for (i in 0 until passes) ids[inks + i] = i
            top = inks + passes
            val shows = BooleanArray(inks)
            show(shows, cx, cy, half, 0, inks, inks, inks + passes)
            return shows
        }

        private fun show(shows: BooleanArray, cx: Float, cy: Float, half: Float, i0: Int, i1: Int, q0: Int, q1: Int) {
            val reach = half * 1.41422f
            val mark = top
            var news = false
            var k = i0
            while (k < i1) {
                val j = ids[k++]
                val o = j * 5
                val r = ink[o + 4] + soft + reach
                if (dist2(cx, cy, ink[o], ink[o + 1], ink[o + 2], ink[o + 3]) <= r * r) {
                    push(j)
                    if (!shows[j]) news = true
                }
            }
            val inkEnd = top
            // No ink reaches into the square, or all of it is known to show already.
            if (!news) {
                top = mark
                return
            }
            k = q0
            while (k < q1) {
                val j = ids[k++]
                val o = j * 5
                val r = pass[o + 4]
                val d = dist2(cx, cy, pass[o], pass[o + 1], pass[o + 2], pass[o + 3])
                if (r >= reach && d <= (r - reach) * (r - reach)) {
                    // The whole square lies under this pass: nothing shows in it.
                    top = mark
                    return
                }
                if (d <= (r + reach) * (r + reach)) push(j)
            }
            val passEnd = top
            if (passEnd == inkEnd || half * 2f <= SHOWING_SMALLEST || ++looked > HIDDEN_SQUARES) {
                // No pass near, or the square is small enough: the ink near it counts as showing.
                for (m in mark until inkEnd) shows[ids[m]] = true
                top = mark
                return
            }
            val q = half / 2f
            show(shows, cx - q, cy - q, q, mark, inkEnd, inkEnd, passEnd)
            show(shows, cx + q, cy - q, q, mark, inkEnd, inkEnd, passEnd)
            show(shows, cx - q, cy + q, q, mark, inkEnd, inkEnd, passEnd)
            show(shows, cx + q, cy + q, q, mark, inkEnd, inkEnd, passEnd)
            top = mark
        }

        private fun square(cx: Float, cy: Float, half: Float, i0: Int, i1: Int, q0: Int, q1: Int): Boolean {
            if (++looked > HIDDEN_SQUARES) return false
            // From the square's middle to its corners.
            val reach = half * 1.41422f
            val mark = top
            var inkAtMiddle = false
            var k = i0
            while (k < i1) {
                val j = ids[k++]
                val o = j * 5
                val r = ink[o + 4] + soft
                val d = dist2(cx, cy, ink[o], ink[o + 1], ink[o + 2], ink[o + 3])
                if (d <= r * r) inkAtMiddle = true
                if (d <= (r + reach) * (r + reach)) push(j)
            }
            val inkEnd = top
            // No ink reaches into the square.
            if (inkEnd == mark) return true
            var passAtMiddle = false
            k = q0
            while (k < q1) {
                val j = ids[k++]
                val o = j * 5
                val r = pass[o + 4]
                val d = dist2(cx, cy, pass[o], pass[o + 1], pass[o + 2], pass[o + 3])
                if (r >= reach && d <= (r - reach) * (r - reach)) {
                    // The whole square lies under this pass.
                    top = mark
                    return true
                }
                if (d <= r * r) passAtMiddle = true
                if (d <= (r + reach) * (r + reach)) push(j)
            }
            val passEnd = top
            if ((inkAtMiddle && !passAtMiddle) || half * 2f <= HIDDEN_SMALLEST) {
                top = mark
                return false
            }
            val q = half / 2f
            val ok = square(cx - q, cy - q, q, mark, inkEnd, inkEnd, passEnd) &&
                square(cx + q, cy - q, q, mark, inkEnd, inkEnd, passEnd) &&
                square(cx - q, cy + q, q, mark, inkEnd, inkEnd, passEnd) &&
                square(cx + q, cy + q, q, mark, inkEnd, inkEnd, passEnd)
            top = mark
            return ok
        }
    }

    /** How far a pass's left out points may lie from the line that takes their place, in points. */
    private const val HIDDEN_THIN = 0.05f

    /**
     * A pass (its radius, then x, y pairs) with fewer points: a run of points within
     * [HIDDEN_THIN] of the line from its first to its last is that line alone, and the radius is
     * that much smaller, so the new pass covers nothing the old one did not.
     */
    private fun thinned(p: FloatArray): FloatArray {
        val count = (p.size - 1) / 2
        if (count < 3) return p
        val out = FloatArray(p.size)
        out[0] = p[0] - HIDDEN_THIN
        var o = 1
        var a = 0
        while (true) {
            out[o++] = p[1 + a * 2]
            out[o++] = p[2 + a * 2]
            if (a >= count - 1) break
            // The farthest point the run can end on, at most 24 on.
            var b = a + 1
            while (b + 1 < count && b + 1 - a <= 24) {
                var fits = true
                for (m in a + 1..b) {
                    if (dist2(p[1 + m * 2], p[2 + m * 2], p[1 + a * 2], p[2 + a * 2], p[3 + b * 2], p[4 + b * 2]) > HIDDEN_THIN * HIDDEN_THIN) {
                        fits = false
                        break
                    }
                }
                if (!fits) break
                b++
            }
            a = b
        }
        return out.copyOf(o)
    }

    /** The distance from a spot to a line, times itself. */
    private fun dist2(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        val ex = px - (ax + dx * t)
        val ey = py - (ay + dy * t)
        return ex * ex + ey * ey
    }

    /**
     * The page without what the area eraser has wiped away of its Paintbrush strokes, or null
     * when there is nothing to take off: a stroke with nothing left to show goes ([brushHidden],
     * by its saved passes), and a stroke with something left is cut down to its parts that still
     * show ([trimmed] for the Textured brush, [trimmedSmooth] for the Smooth one). For a page that is being put away: what is taken off here cannot be brought
     * back by Undo. Any thread.
     */
    fun withoutHidden(page: Page, ptPerDp: Float): Page? {
        var kept: ArrayList<Item>? = null
        for ((i, item) in page.itemsList.withIndex()) {
            var next: Item? = item
            if (item.kindCase == Item.KindCase.STROKE && item.stroke.erasedCount > 0) {
                val s = item.stroke
                val textured = TexturedInk.isTextured(s)
                if (InkShapes.isSmoothBrush(s) || textured) {
                    if (brushHidden(s, brushPasses(s), ptPerDp)) {
                        next = null
                    } else {
                        val less = try {
                            if (textured) trimmed(s, ptPerDp) else trimmedSmooth(s, ptPerDp)
                        } catch (e: Exception) {
                            null
                        }
                        if (less != null) next = Item.newBuilder().setId(NoteFormat.newItemId()).setStroke(less).build()
                    }
                }
            }
            if (next !== item && kept == null) kept = ArrayList(page.itemsList.subList(0, i))
            if (next != null) kept?.add(next)
        }
        val left = kept ?: return null
        return page.toBuilder().clearItems().addAllItems(left).build()
    }

    /**
     * A Smooth Paintbrush stroke cut down to the parts of it that still show (item 661), or null
     * when there is nothing worth throwing away or it cannot be done safely. The stroke stays
     * one stroke: its points become the points of its parts, each part keeps how far along the
     * whole stroke it starts, and the stroke keeps how long it was, so every point is as wide
     * as before (the taper). A stretch is thrown away only when all its ink lies wholly under
     * the passes. Before it is handed back, the new stroke's widths are compared with the old
     * ones at every point kept: if one differs, null. A stroke that picked up colors has a way
     * of its own ([trimmedMixed]).
     */
    private fun trimmedSmooth(s: Stroke, ptPerDp: Float): Stroke? {
        if (s.width <= 0f || s.erasedCount == 0) return null
        if (s.paintMixing && s.hasMix()) return trimmedMixed(s, ptPerDp)
        if (s.pressureCount > 0 || s.tiltCount > 0 || s.leanCount > 0) return null
        val n = min(s.dxCount, s.dyCount)
        if (n < 2) return null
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
        val xs = FloatArray(n) { ix[it] / 100f }
        val ys = FloatArray(n) { iy[it] / 100f }
        val starts = BrushInk.startsOf(s, n) ?: BooleanArray(n).also { it[0] = true }
        val along = BrushInk.alongOf(s, xs, ys)
        val length = BrushInk.lengthOf(s, xs, ys)
        val halves = BrushInk.halvesOf(s, xs, ys)
        if (length <= 0f) return null
        // The ink: line i runs from point i - 1 to point i, as wide as the wider of the two. A
        // point that starts a part has no line; its place holds a spot of no size.
        val ink = FloatArray(n * 5)
        for (i in 0 until n) {
            val a = if (starts[i]) i else i - 1
            ink[i * 5] = xs[a]
            ink[i * 5 + 1] = ys[a]
            ink[i * 5 + 2] = xs[i]
            ink[i * 5 + 3] = ys[i]
            ink[i * 5 + 4] = if (starts[i]) 0f else max(halves[a], halves[i])
        }
        val margin = HIDDEN_MARGIN_DP * ptPerDp
        val passes = brushPasses(s)
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val r = halves[i] + margin
            x0 = min(x0, xs[i] - r)
            y0 = min(y0, ys[i] - r)
            x1 = max(x1, xs[i] + r)
            y1 = max(y1, ys[i] + r)
        }
        val lines = passLines(passes, margin)
        val shows = Squares(ink, n, margin / 2f, lines, lines.size / 5)
            .showing((x0 + x1) / 2f, (y0 + y1) / 2f, max(x1 - x0, y1 - y0) / 2f)
        // A short stretch that does not show is kept: a part costs more than it saves.
        val live = BooleanArray(n) { !starts[it] && shows[it] }
        var c = 1
        while (c < n) {
            if (starts[c] || live[c]) {
                c++
                continue
            }
            var e = c
            while (e + 1 < n && !starts[e + 1] && !live[e + 1]) e++
            if (e - c + 1 < TRIM_LINES) for (k in c..e) live[k] = true
            c = e + 1
        }
        val b = s.toBuilder().clearDx().clearDy().clearParts().clearErased().setLength(length)
        val kept = BooleanArray(n)
        val from = ArrayList<Int>()
        var dropped = false
        var px = 0
        var py = 0
        c = 1
        while (c < n) {
            if (starts[c]) {
                c++
                continue
            }
            if (!live[c]) {
                dropped = true
                c++
                continue
            }
            var e = c
            while (e + 1 < n && !starts[e + 1] && live[e + 1]) e++
            // Lines c to e: points c - 1 to e.
            val part = com.atlvscw.slivernotes.proto.BrushPart.newBuilder().setPoints(e - c + 2)
            if (along[c - 1] == 0f) part.setFirst(true) else part.setWalked(along[c - 1])
            b.addParts(part)
            for (i in c - 1..e) {
                b.addDx(ix[i] - px)
                b.addDy(iy[i] - py)
                px = ix[i]
                py = iy[i]
                from.add(i)
            }
            for (k in c..e) kept[k] = true
            c = e + 1
        }
        if (!dropped || from.isEmpty()) return null
        keepTouching(b, passes, ink, kept, margin) ?: return null
        val next = b.build()
        // The check: every point kept is as wide as it was.
        val (nx, ny) = BrushInk.pointsOf(next)
        if (nx.size != from.size) return null
        val now = BrushInk.halvesOf(next, nx, ny)
        for (k in from.indices) {
            val i = from[k]
            if (nx[k].toRawBits() != xs[i].toRawBits() || ny[k].toRawBits() != ys[i].toRawBits()) return null
            if (now[k].toRawBits() != halves[i].toRawBits()) return null
        }
        return next
    }

    /**
     * A Smooth Paintbrush stroke that picked up colors, cut down to the parts of it that still
     * show (item 678), or null when there is nothing worth throwing away or it cannot be done
     * safely. It is cut as [trimmedSmooth] cuts, and its colors go with it exactly:
     *
     * 1. The colors are a picture of bands from row to row, later bands over earlier ones, and
     *    a band reaches a little past its own ink. So every band that touches ink that still
     *    shows is kept, wherever along the stroke it lies, and the ink under such a band is kept
     *    with it (it lies under the passes and stays unseen).
     * 2. Each part keeps its rows, one more in front for the turn, and the points just before
     *    and after it that those rows are placed from.
     * 3. Before it is handed back the new stroke's picture is laid and compared with the old
     *    one's, band for band, every corner and color: if anything differs, null.
     */
    private fun trimmedMixed(s: Stroke, ptPerDp: Float): Stroke? {
        if (s.width <= 0f || s.erasedCount == 0) return null
        if (s.pressureCount > 0 || s.tiltCount > 0 || s.leanCount > 0) return null
        val n = min(s.dxCount, s.dyCount)
        if (n < 2) return null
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
        val xs = FloatArray(n) { ix[it] / 100f }
        val ys = FloatArray(n) { iy[it] / 100f }
        val starts = BrushInk.startsOf(s, n) ?: BooleanArray(n).also { it[0] = true }
        val along = BrushInk.alongOf(s, xs, ys)
        val length = BrushInk.lengthOf(s, xs, ys)
        val halves = BrushInk.halvesOf(s, xs, ys)
        if (length <= 0f) return null
        // The old picture, and how many corners it holds after each row.
        val record = s.mix
        val rows = record.stepCount + 1
        val lanes = BrushMix.lanesOf(record) ?: return null
        val marks = IntArray(rows)
        val old = BrushMix.meshOf(s, xs, ys, halves, 1f, ptPerDp, marks) ?: return null
        val views = BrushMix.partsOf(s, xs, ys, halves) ?: return null
        // How far along the stroke a row looks for round ink wider than its own.
        val scan = BrushMix.END_SCAN * s.width / 2f + BrushMix.MARGIN_DP * ptPerDp + 1f
        // The ink, as in [trimmedSmooth].
        val ink = FloatArray(n * 5)
        for (i in 0 until n) {
            val a = if (starts[i]) i else i - 1
            ink[i * 5] = xs[a]
            ink[i * 5 + 1] = ys[a]
            ink[i * 5 + 2] = xs[i]
            ink[i * 5 + 3] = ys[i]
            ink[i * 5 + 4] = if (starts[i]) 0f else max(halves[a], halves[i])
        }
        val margin = HIDDEN_MARGIN_DP * ptPerDp
        val passes = brushPasses(s)
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val r = halves[i] + margin
            x0 = min(x0, xs[i] - r)
            y0 = min(y0, ys[i] - r)
            x1 = max(x1, xs[i] + r)
            y1 = max(y1, ys[i] + r)
        }
        val lines = passLines(passes, margin)
        val shows = Squares(ink, n, margin / 2f, lines, lines.size / 5)
            .showing((x0 + x1) / 2f, (y0 + y1) / 2f, max(x1 - x0, y1 - y0) / 2f)
        val live = BooleanArray(n) { !starts[it] && shows[it] }
        // The page in squares: those the ink that still shows reaches.
        val cw = ceil((x1 - x0) / TRIM_CELL).toInt() + 1
        val ch = ceil((y1 - y0) / TRIM_CELL).toInt() + 1
        if (cw <= 0 || ch <= 0 || cw.toLong() * ch > 4_000_000L) return null
        val reached = BooleanArray(cw * ch)
        for (k in 0 until n) {
            if (!live[k]) continue
            val o = k * 5
            val pad = ink[o + 4] + margin + 1f
            val ca = floor((min(ink[o], ink[o + 2]) - pad - x0) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val cb = floor((max(ink[o], ink[o + 2]) + pad - x0) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val ra = floor((min(ink[o + 1], ink[o + 3]) - pad - y0) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            val rb = floor((max(ink[o + 1], ink[o + 3]) + pad - y0) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            for (yy in ra..rb) for (xx in ca..cb) reached[yy * cw + xx] = true
        }
        // Every row's place, and the bands that touch ink that still shows: needed[g] is the
        // bands from row g to row g + 1.
        val ats = IntArray(rows)
        val needed = BooleanArray(rows)
        val firstOf = IntArray(views.size)
        run {
            var from = 0
            for ((q, v) in views.withIndex()) {
                firstOf[q] = from
                var at = v.rowAt
                for (r in 0 until v.rows) {
                    if (r > 0) at += record.getStep(v.row + r - 1)
                    ats[v.row + r] = at
                }
                for (j in (if (v.rowStart) 0 else 1) until v.rows - 1) {
                    val g = v.row + j
                    var touch = false
                    var c = marks[g]
                    while (c < marks[g + 1] && !touch) {
                        var bx0 = Float.MAX_VALUE
                        var by0 = Float.MAX_VALUE
                        var bx1 = -Float.MAX_VALUE
                        var by1 = -Float.MAX_VALUE
                        for (k in c until c + MixMeshBuilder.BAND) {
                            bx0 = min(bx0, old.verts[k * 2])
                            bx1 = max(bx1, old.verts[k * 2])
                            by0 = min(by0, old.verts[k * 2 + 1])
                            by1 = max(by1, old.verts[k * 2 + 1])
                        }
                        if (bx1 >= x0 && bx0 <= x1 && by1 >= y0 && by0 <= y1) {
                            val ca = floor((bx0 - x0) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
                            val cb = floor((bx1 - x0) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
                            val ra = floor((by0 - y0) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
                            val rb = floor((by1 - y0) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
                            for (yy in ra..rb) for (xx in ca..cb) if (reached[yy * cw + xx]) touch = true
                        }
                        c += MixMeshBuilder.BAND
                    }
                    if (!touch) continue
                    needed[g] = true
                    // The ink under a needed band is kept with it.
                    val a = firstOf[q]
                    val z = a + v.points - 1
                    val lo = (ats[g] / 100f).coerceIn(along[a], along[z])
                    val hi = (ats[g + 1] / 100f).coerceIn(along[a], along[z])
                    for (k in a + 1..z) if (along[k] >= lo && along[k - 1] <= hi) live[k] = true
                }
                from += v.points
            }
        }
        // A short stretch that does not show is kept: a part costs more than it saves.
        var c = 1
        while (c < n) {
            if (starts[c] || live[c]) {
                c++
                continue
            }
            var e = c
            while (e + 1 < n && !starts[e + 1] && !live[e + 1]) e++
            if (e - c + 1 < TRIM_LINES) for (k in c..e) live[k] = true
            c = e + 1
        }
        val b = s.toBuilder().clearDx().clearDy().clearParts().clearErased().setLength(length)
        val kept = BooleanArray(n)
        val from = ArrayList<Int>()
        // The new record's rows, and for each new part with rows the old picture's corners it
        // must hold: from, to.
        val newAts = ArrayList<Int>()
        val newStarts = ArrayList<Boolean>()
        val newLanes = java.io.ByteArrayOutputStream()
        val want = ArrayList<IntArray>()
        val covered = BooleanArray(rows)
        val where = FloatArray(9)
        var dropped = false
        var px = 0
        var py = 0
        var q = 0
        c = 1
        while (c < n) {
            if (starts[c]) {
                c++
                continue
            }
            if (!live[c]) {
                dropped = true
                c++
                continue
            }
            var e = c
            while (e + 1 < n && !starts[e + 1] && live[e + 1]) e++
            // Lines c to e: points c - 1 to e, all of one old part.
            while (q + 1 < views.size && firstOf[q + 1] <= c - 1) q++
            val v = views[q]
            val a = firstOf[q]
            val z = a + v.points - 1
            if (e > z) return null
            val part = com.atlvscw.slivernotes.proto.BrushPart.newBuilder().setPoints(e - c + 2)
            if (along[c - 1] == 0f) part.setFirst(true) else part.setWalked(along[c - 1])
            // Its rows: from the first needed band that lies along it to the last.
            var rf = -1
            var rl = -1
            for (j in (if (v.rowStart) 0 else 1) until v.rows - 1) {
                val g = v.row + j
                if (!needed[g]) continue
                val lo = (ats[g] / 100f).coerceIn(along[a], along[z])
                val hi = (ats[g + 1] / 100f).coerceIn(along[a], along[z])
                if (hi < along[c - 1] || lo > along[e]) continue
                if (rf < 0) rf = j
                rl = j + 1
            }
            if (rf >= 0) {
                val r0 = if (rf == 0) 0 else rf - 1
                // The points its rows are placed from: for each row the point just before it,
                // two more before that and three after.
                val m = v.xs.size
                var low = m
                var high = 0
                for (r in r0..rl) {
                    val place = ats[v.row + r] / 100f
                    val at = BrushMix.place(v.xs, v.ys, v.arcs, v.halves, m, place, 0f, where)
                    low = min(low, at - 2)
                    high = max(high, at + 3)
                    // And every point whose round ink a row may be measured against (item 682).
                    var j = at
                    while (j > 0 && place - v.arcs[j] <= scan) j--
                    low = min(low, j)
                    j = at + 1
                    while (j < m - 1 && v.arcs[j] - place <= scan) j++
                    high = max(high, j)
                }
                low = max(0, low)
                high = min(m - 1, high)
                val inkLo = v.before + (c - 1 - a)
                val inkHi = v.before + (e - a)
                val before = max(0, inkLo - low)
                val after = max(0, high - inkHi)
                var lx = v.ix[inkLo]
                var ly = v.iy[inkLo]
                for (j in inkLo - before until inkLo) {
                    part.addBeforeDx(v.ix[j] - lx).addBeforeDy(v.iy[j] - ly)
                    lx = v.ix[j]
                    ly = v.iy[j]
                }
                if (before > 0) part.setBeforeWalked(v.arcs[inkLo - before])
                lx = v.ix[inkHi]
                ly = v.iy[inkHi]
                for (j in inkHi + 1..inkHi + after) {
                    part.addAfterDx(v.ix[j] - lx).addAfterDy(v.iy[j] - ly)
                    lx = v.ix[j]
                    ly = v.iy[j]
                }
                part.setRows(rl - r0 + 1).setRowAt(ats[v.row + r0]).setRowStart(rf == 0)
                for (r in r0..rl) {
                    newAts.add(ats[v.row + r])
                    newStarts.add(r == r0)
                    newLanes.write(lanes, (v.row + r) * BrushMix.LANES * 3, BrushMix.LANES * 3)
                }
                for (j in rf until rl) covered[v.row + j] = true
                want.add(intArrayOf(marks[v.row + rf], marks[v.row + rl], newAts.size - 1, rl - rf))
            }
            b.addParts(part)
            for (i in c - 1..e) {
                b.addDx(ix[i] - px)
                b.addDy(iy[i] - py)
                px = ix[i]
                py = iy[i]
                from.add(i)
            }
            for (k in c..e) kept[k] = true
            c = e + 1
        }
        if (!dropped || from.isEmpty()) return null
        // Every band that touches ink that shows must be among those kept.
        for (g in 0 until rows) if (needed[g] && !covered[g]) return null
        if (newAts.size >= 2) {
            val rec = com.atlvscw.slivernotes.proto.BrushMix.newBuilder().setStart(newAts[0])
            for (g in 1 until newAts.size) rec.addStep(if (newStarts[g]) 0 else newAts[g] - newAts[g - 1])
            rec.setLanes(BrushMix.packed(newLanes.toByteArray()))
            b.setMix(rec)
        } else {
            b.clearMix()
        }
        keepTouching(b, passes, ink, kept, margin) ?: return null
        val next = b.build()
        // The check: every point kept is as wide as it was.
        val (nx, ny) = BrushInk.pointsOf(next)
        if (nx.size != from.size) return null
        val now = BrushInk.halvesOf(next, nx, ny)
        for (k in from.indices) {
            val i = from[k]
            if (nx[k].toRawBits() != xs[i].toRawBits() || ny[k].toRawBits() != ys[i].toRawBits()) return null
            if (now[k].toRawBits() != halves[i].toRawBits()) return null
        }
        // And every band kept is the old picture's band, corner for corner and color for color.
        if (newAts.size >= 2) {
            val newMarks = IntArray(newAts.size)
            val made = BrushMix.meshOf(next, nx, ny, now, 1f, ptPerDp, newMarks) ?: return null
            var o = 0
            for (w in want) {
                if (newMarks[w[2]] - o != w[1] - w[0]) return null
                for (i in w[0] until w[1]) {
                    if (old.verts[i * 2].toRawBits() != made.verts[o * 2].toRawBits()) return null
                    if (old.verts[i * 2 + 1].toRawBits() != made.verts[o * 2 + 1].toRawBits()) return null
                    if (old.colors[i] != made.colors[o]) return null
                    o++
                }
            }
            if (o != made.count) return null
        } else if (want.isNotEmpty()) {
            return null
        }
        return next
    }

    /**
     * Adds to [b] the stretches of [passes] that still touch what is left of a stroke: the lines
     * of [ink] (five numbers each) marked in [kept]. A stretch that touches none of them is left
     * out. The page is cut into squares for it, so a pass that only comes near may stay too.
     * Returns the box around what is left, or null when it cannot be done.
     */
    private fun keepTouching(b: Stroke.Builder, passes: List<FloatArray>, ink: FloatArray, kept: BooleanArray, margin: Float): FloatArray? {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var bt = -Float.MAX_VALUE
        for (k in 0 until kept.size) {
            if (!kept[k]) continue
            val o = k * 5
            val pad = ink[o + 4] + margin + 1f
            l = min(l, min(ink[o], ink[o + 2]) - pad)
            t = min(t, min(ink[o + 1], ink[o + 3]) - pad)
            r = max(r, max(ink[o], ink[o + 2]) + pad)
            bt = max(bt, max(ink[o + 1], ink[o + 3]) + pad)
        }
        val cw = ceil((r - l) / TRIM_CELL).toInt() + 1
        val ch = ceil((bt - t) / TRIM_CELL).toInt() + 1
        if (cw <= 0 || ch <= 0 || cw.toLong() * ch > 4_000_000L) return null
        val reached = BooleanArray(cw * ch)
        for (k in 0 until kept.size) {
            if (!kept[k]) continue
            val o = k * 5
            val pad = ink[o + 4] + margin + 1f
            val ca = floor((min(ink[o], ink[o + 2]) - pad - l) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val cb = floor((max(ink[o], ink[o + 2]) + pad - l) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val ra = floor((min(ink[o + 1], ink[o + 3]) - pad - t) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            val rb = floor((max(ink[o + 1], ink[o + 3]) + pad - t) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            for (yy in ra..rb) for (xx in ca..cb) reached[yy * cw + xx] = true
        }
        fun touches(ax: Float, ay: Float, bx: Float, by: Float, radius: Float): Boolean {
            val a0 = min(ax, bx) - radius
            val a1 = max(ax, bx) + radius
            val b0 = min(ay, by) - radius
            val b1 = max(ay, by) + radius
            if (a1 < l || a0 > r || b1 < t || b0 > bt) return false
            val ca = floor((a0 - l) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val cb = floor((a1 - l) / TRIM_CELL).toInt().coerceIn(0, cw - 1)
            val ra = floor((b0 - t) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            val rb = floor((b1 - t) / TRIM_CELL).toInt().coerceIn(0, ch - 1)
            for (yy in ra..rb) for (xx in ca..cb) if (reached[yy * cw + xx]) return true
            return false
        }
        for (p in passes) {
            val points = (p.size - 1) / 2
            if (points < 1) continue
            if (points == 1) {
                if (touches(p[1], p[2], p[1], p[2], p[0])) b.addErased(erasePath(p))
                continue
            }
            // Each stretch of the pass whose lines touch what is left stays, as a pass of its own.
            var k = 0
            while (k < points - 1) {
                if (!touches(p[1 + k * 2], p[2 + k * 2], p[3 + k * 2], p[4 + k * 2], p[0])) {
                    k++
                    continue
                }
                var e = k
                while (e + 1 < points - 1 && touches(p[3 + e * 2], p[4 + e * 2], p[5 + e * 2], p[6 + e * 2], p[0])) e++
                // Lines k to e: points k to e + 1.
                val piece = FloatArray(1 + (e - k + 2) * 2)
                piece[0] = p[0]
                System.arraycopy(p, 1 + k * 2, piece, 1, piece.size - 1)
                b.addErased(erasePath(piece))
                k = e + 1
            }
        }
        return floatArrayOf(l, t, r, bt)
    }

    /**
     * A Textured Paintbrush stroke cut down to the parts of it that still show (item 661; the
     * designer: what is erased is gone from the note once it closes), or null when there is
     * nothing worth throwing away or it cannot be done safely.
     *
     * The stroke stays one stroke. Its points become the points of its parts, one part after
     * another; each part keeps the brush's state at its first point ([TexturedLayout.Mark]), so
     * its stamps fall exactly where the whole stroke laid them. A stretch is thrown away only
     * when every stamp of it lies wholly under the passes. The passes keep only the stretches
     * that still touch what is left, the whole stroke's pass counts are kept over what is left,
     * and of its mixed colors only the rows a kept stamp lies in. Before it is handed back, the new stroke's stamps are laid and compared with the
     * old stroke's kept ones, number for number: if any differs, null.
     */
    private fun trimmed(s: Stroke, ptPerDp: Float): Stroke? {
        if (s.width <= 0f || s.erasedCount == 0) return null
        // The Paintbrush keeps nothing else for each point; a stroke that does is left alone.
        if (s.pressureCount > 0 || s.tiltCount > 0 || s.leanCount > 0) return null
        val n = min(s.dxCount, s.dyCount)
        if (n < 2) return null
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
        val xs = FloatArray(n) { ix[it] / 100f }
        val ys = FloatArray(n) { iy[it] / 100f }
        val marks = ArrayList<TexturedLayout.Mark>()
        val plain = TexturedInk.stampsPlain(s, xs, ys, ptPerDp, marks)
        val total = plain.settledCount
        val m = marks.size
        if (total == 0 || m < 2 || marks[m - 1].stamps != total) return null
        // Which stamps still show.
        val ink = stampInk(plain)
        val margin = HIDDEN_MARGIN_DP * ptPerDp
        val passes = brushPasses(s)
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (k in 0 until total) {
            val o = k * 5
            val r = ink[o + 4] + margin
            x0 = min(x0, min(ink[o], ink[o + 2]) - r)
            y0 = min(y0, min(ink[o + 1], ink[o + 3]) - r)
            x1 = max(x1, max(ink[o], ink[o + 2]) + r)
            y1 = max(y1, max(ink[o + 1], ink[o + 3]) + r)
        }
        val lines = passLines(passes, margin)
        val shows = Squares(ink, total, margin / 2f, lines, lines.size / 5)
            .showing((x0 + x1) / 2f, (y0 + y1) / 2f, max(x1 - x0, y1 - y0) / 2f)
        // The stamp runs: the stamps laid from one used pen reading to the next. Run c ends at
        // mark c; a mark that starts a part ends none. 1: it shows, 2: it does not, 0: no stamps.
        val run = ByteArray(m)
        for (c in 1 until m) {
            if (marks[c].start) {
                // A part of one point holds no run; such a stroke is left alone.
                if (marks[c - 1].start) return null
                continue
            }
            var any = false
            for (k in marks[c - 1].stamps until marks[c].stamps) if (shows[k]) {
                any = true
                break
            }
            run[c] = if (any) 1 else if (marks[c].stamps > marks[c - 1].stamps) 2 else 0
        }
        if (marks[m - 1].start) return null
        // A run with no stamps goes with the run before it in its part, or else the one after.
        for (c in 1 until m) if (!marks[c].start && run[c] == 0.toByte() && !marks[c - 1].start) run[c] = run[c - 1]
        for (c in m - 1 downTo 1) if (!marks[c].start && run[c] == 0.toByte()) run[c] = if (c + 1 < m && !marks[c + 1].start) run[c + 1] else 2
        // A short stretch that does not show is kept: a part costs more than it saves.
        var c = 1
        while (c < m) {
            if (marks[c].start || run[c] != 2.toByte()) {
                c++
                continue
            }
            var e = c
            while (e + 1 < m && !marks[e + 1].start && run[e + 1] == 2.toByte()) e++
            if (e - c + 1 < TRIM_RUNS) for (k in c..e) run[k] = 1
            c = e + 1
        }
        // The parts that are left: each a stretch of runs that show, inside one old part.
        val b = s.toBuilder().clearDx().clearDy().clearParts().clearErased().clearCounts()
        val keptStamps = BooleanArray(total)
        var dropped = false
        var parts = 0
        var px = 0
        var py = 0
        c = 1
        while (c < m) {
            if (marks[c].start) {
                c++
                continue
            }
            if (run[c] != 1.toByte()) {
                dropped = true
                c++
                continue
            }
            var e = c
            while (e + 1 < m && !marks[e + 1].start && run[e + 1] == 1.toByte()) e++
            val from = marks[c - 1]
            val part = com.atlvscw.slivernotes.proto.BrushPart.newBuilder().setPoints(marks[e].point - from.point + 1)
            if (from.first) {
                part.setFirst(true)
            } else {
                part.setCarry(from.carry).setDirX(from.dirX).setDirY(from.dirY).setTurn(from.turn)
                    .setWasX(from.wasX).setWasY(from.wasY).setAtX(from.atX).setAtY(from.atY)
                    .setHasAt(from.hasAt).setSkip(from.skip).setWalked(from.walked)
            }
            b.addParts(part)
            parts++
            for (i in from.point..marks[e].point) {
                b.addDx(ix[i] - px)
                b.addDy(iy[i] - py)
                px = ix[i]
                py = iy[i]
            }
            for (k in from.stamps until marks[e].stamps) keptStamps[k] = true
            c = e + 1
        }
        if (!dropped || parts == 0) return null
        val box = keepTouching(b, passes, ink, keptStamps, margin) ?: return null
        val l = box[0]
        val t = box[1]
        val r = box[2]
        val bt = box[3]
        TexturedInk.countsOf(s, ptPerDp, l, t, r, bt)?.let { b.setCounts(it) }
        val old = TexturedInk.stampsOf(s, ptPerDp) ?: return null
        val each = TexturedStamps.EACH
        val oldTail = old.tail.size / each
        if (old.settledCount + oldTail != total) return null
        // The mixed colors: only the rows a kept stamp lies in stay with the stroke.
        val oldMix = old.mixes
        val lanes = TexturedMixer.LANES
        if (oldMix != null && s.hasMix()) {
            val used = BooleanArray(s.mix.stepCount + 1)
            if (oldMix.size == used.size * lanes) {
                for (k in 0 until total) {
                    if (!keptStamps[k]) continue
                    val row = (if (k < old.settledCount) old.settled[k * each + 4] else old.tail[(k - old.settledCount) * each + 4]).toInt()
                    if (row in used.indices) used[row] = true
                }
                TexturedMixer.cut(s, used)?.let { b.setMix(it) }
            }
        }
        val next = b.build()
        // The check: the new stroke's stamps against the old stroke's kept ones.
        val new = TexturedInk.stampsOf(next, ptPerDp) ?: return null
        if (new.tail.isNotEmpty()) return null
        val newMix = new.mixes
        if ((oldMix == null) != (newMix == null)) return null
        var at = 0
        for (k in 0 until total) {
            if (!keptStamps[k]) continue
            if (at >= new.settledCount) return null
            val from = if (k < old.settledCount) old.settled else old.tail
            val o = (if (k < old.settledCount) k else k - old.settledCount) * each
            // Where it lies, its angle and its turn: the very same numbers.
            for (f in 0 until 4) if (from[o + f].toRawBits() != new.settled[at * each + f].toRawBits()) return null
            // Its row of mixed colors may have a new number; its 16 colors must be the same.
            if (oldMix != null && newMix != null) {
                val was = from[o + 4].toInt() * lanes
                val now = new.settled[at * each + 4].toInt() * lanes
                if (was < 0 || now < 0 || was + lanes > oldMix.size || now + lanes > newMix.size) return null
                for (j in 0 until lanes) if (oldMix[was + j] != newMix[now + j]) return null
            } else if (from[o + 4].toRawBits() != new.settled[at * each + 4].toRawBits()) {
                return null
            }
            // The paint fills in the same there.
            val was = (((old.passes?.at(from[o], from[o + 1]) ?: 0f) - 1.3f) / 0.9f).coerceIn(0f, 1f)
            val now = (((new.passes?.at(from[o], from[o + 1]) ?: 0f) - 1.3f) / 0.9f).coerceIn(0f, 1f)
            if (kotlin.math.abs(was - now) > 0.002f) return null
            at++
        }
        if (at != new.settledCount) return null
        return next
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
            // The Textured Paintbrush's stamps reach past its width.
            Pens.BRUSH -> if (TexturedInk.isTextured(s)) TexturedInk.reach(s.width, InkShapes.ptPerDp) else s.width / 2f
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
