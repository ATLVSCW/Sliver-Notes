package com.atlvscw.slivernotes.note

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.util.LruCache
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.proto.Stroke
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One stroke's kept shape (master Appendix B section 9, Drawing rule 2): the outline of its ink,
 * worked out once from the saved points and then only filled. [outline] is in [InkShapes.UNITS]
 * of a point; the box around it ([left] to [bottom]) is in points.
 *
 * A Pencil stroke has no outline: its ink is a texture, worked out once and kept ([pencil];
 * Drawing rule 3), and its box is the room that texture can take up.
 */
class InkShape(
    /** The stroke's item ID on its page. */
    val id: Long,
    val color: Int,
    val outline: Path,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** The Pencil only: the stroke's kept texture. */
    val pencil: PencilKeep? = null,
    /**
     * The Paintbrush only: where the area eraser went over it, in [InkShapes.UNITS] of a point,
     * left out when the outline is filled (item 23). Null when it was never erased.
     */
    val cut: Path? = null,
    /**
     * The Smooth Paintbrush drawn with Paint mixing on, only when it picked up color (item
     * 18.3.4; the designer): the colors it carried, laid inside the outline in place of the one
     * even color ([BrushMix]). Null for every other stroke.
     */
    val mix: MixMesh? = null,
    /** The Highlighter and the Marker (item 15): drawn behind every other pen's ink. */
    val behind: Boolean = false,
    /**
     * The Highlighter and the Marker (the designer: the Marker acts
     * exactly as the Highlighter, with round ends): the stroke is not part of the page's ink
     * picture. It is laid on the page, its PDF and its pictures by itself, multiplied with them
     * ([InkShapes.drawGlaze]), so dark text under it stays dark and white becomes its color.
     */
    val glaze: Boolean = false,
    /** The Smooth Paintbrush, with or without picked up color: its finished ink is painted by the chip. */
    val brush: Boolean = false,
    /** The Textured Paintbrush only (item 18.3.2): its stamps ([TexturedInk]). It has no outline. */
    val textured: TexturedStamps? = null,
) {
    /** The Smooth Paintbrush only: how it was last asked for on its page, and its kept pictures ([SmoothKept]). */
    @Volatile
    internal var seen: SmoothSeen? = null
}

/**
 * The new drawing engine's first piece: kept shapes. The
 * saved points stay the truth (Appendix B section 5); a shape is built from them once and can
 * always be built again.
 *
 * The Ballpoint (all four line styles), the Fountain, Calligraphy and the Pencil (all four line
 * styles) have a shape so far. Every other pen stays hidden until its own step, so nothing is
 * ever shown with the wrong look.
 */
object InkShapes {
    /**
     * Outlines are worked out this many times finer than a point, so their curves stay smooth
     * when the page is shown much larger than a point per pixel.
     */
    const val UNITS = 8f

    /** LineStyle.SOLID in the page file. */
    private const val SOLID = 0

    /**
     * How many points a dp is ([Pens.ptPerDp]), for the pens whose shape has a length in dp (the
     * Fountain's tapered ends). Set when the app starts and when a note opens; one number for the
     * live stroke, the kept shapes and the eraser, so all three work from the same taper.
     */
    @Volatile var ptPerDp = 0.75f

    /** Whether the engine draws this stroke yet. */
    fun builds(s: Stroke): Boolean =
        (s.tool == Pens.BALLPOINT && s.styleValue in SOLID..BallpointLine.DOTTED) ||
            s.tool == Pens.FOUNTAIN || s.tool == Pens.CALLIGRAPHY || s.tool == Pens.PENCIL ||
            isSmoothBrush(s) || TexturedInk.isTextured(s) || Pens.behind(s.tool)

    /** The Smooth Paintbrush (item 18.3.1; the designer). The Textured brush has its own file ([TexturedInk]). */
    fun isSmoothBrush(s: Stroke): Boolean = s.tool == Pens.BRUSH && s.styleValue == SOLID

    /** The Pencil (items 18.4, 18.5): its ink is a kept texture, and the area eraser carves it. */
    fun isPencil(s: Stroke): Boolean = s.tool == Pens.PENCIL

    /** The Ballpoint's thin tapered style (item 18.0). */
    fun isTapered(s: Stroke): Boolean = s.tool == Pens.BALLPOINT && s.styleValue == BallpointLine.TAPERED

    /** The Ballpoint's dashed and dotted styles (item 18.0). */
    fun isDashed(s: Stroke): Boolean = s.tool == Pens.BALLPOINT && BallpointLine.isDashed(s.styleValue)

    private fun shape(id: Long, s: Stroke, pen: Paint): InkShape? = when {
        s.tool == Pens.PENCIL -> pencil(id, s, null)
        s.tool == Pens.FOUNTAIN -> fountain(id, s)
        s.tool == Pens.CALLIGRAPHY -> calligraphy(id, s)
        isSmoothBrush(s) -> smoothBrush(id, s)
        TexturedInk.isTextured(s) -> texturedBrush(id, s)
        s.tool == Pens.HIGHLIGHTER -> evenLine(id, s, pen, Paint.Cap.SQUARE)
        s.tool == Pens.MARKER -> evenLine(id, s, pen, Paint.Cap.ROUND)
        isTapered(s) -> ballpointTapered(id, s)
        isDashed(s) -> ballpointDashed(id, s, pen)
        else -> ballpointSolid(id, s, pen)
    }

    /** The shapes of a page's strokes, bottom to top (Appendix B section 5, other rules 1). */
    fun of(page: Page): List<InkShape> {
        val out = ArrayList<InkShape>()
        val pen = linePaint()
        for (item in page.itemsList) {
            if (item.kindCase != Item.KindCase.STROKE) continue
            val s = item.stroke
            if (!builds(s)) continue
            val shape = shape(item.id, s, pen) ?: continue
            out.add(shape)
        }
        return layered(out)
    }

    /**
     * [shapes] in the order they are drawn: the Highlighter's and the Marker's first (item 15:
     * behind ink), then every other pen's, each group in its own order.
     */
    fun layered(shapes: List<InkShape>): List<InkShape> {
        if (shapes.none { it.behind }) return shapes
        val out = ArrayList<InkShape>(shapes.size)
        for (sh in shapes) if (sh.behind) out.add(sh)
        for (sh in shapes) if (!sh.behind) out.add(sh)
        return out
    }

    /**
     * The Highlighter tool's tips (items 15, 18.2): one even line, no pressure, the same thickness
     * in every direction. The Highlighter's ends are flat ([Paint.Cap.SQUARE], so a tap is a small
     * square); the Marker's are round. Drawn as the solid Ballpoint's line (a curve through each
     * point to the middle of the next two), turned into its outline once. The shape is one, so a
     * see-through color is laid down once and only crossing strokes darken.
     */
    private fun evenLine(id: Long, s: Stroke, pen: Paint, cap: Paint.Cap): InkShape? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0 || s.width <= 0f) return null
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            xs[i] = x * UNITS / 100f
            ys[i] = y * UNITS / 100f
        }
        val line = Path()
        line.moveTo(xs[0], ys[0])
        if (n == 1) {
            line.lineTo(xs[0] + 0.01f * UNITS, ys[0])
        } else {
            for (i in 1 until n - 1) {
                line.quadTo(xs[i], ys[i], (xs[i] + xs[i + 1]) / 2f, (ys[i] + ys[i + 1]) / 2f)
            }
            line.lineTo(xs[n - 1], ys[n - 1])
        }
        val tip = Paint(pen).apply { strokeCap = cap }
        tip.strokeWidth = s.width * UNITS
        val outline = Path()
        if (!tip.getFillPath(line, outline) || outline.isEmpty) return null
        val box = RectF()
        outline.computeBounds(box, true)
        return InkShape(id, s.color, outline, box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS, behind = true, glaze = true)
    }

    /**
     * One stroke's shape, or null when the engine does not draw it yet or it has no ink. A Pencil
     * stroke that was on the page before (taken off by an erase or an Undo, now back) gets the
     * shape it had, texture and all; one the area eraser just carved gets the texture of the
     * stroke it was carved from, with only the eraser's pass wiped out of it.
     */
    fun shapeOf(id: Long, s: Stroke): InkShape? {
        if (!builds(s)) return null
        if (s.tool != Pens.PENCIL) return shape(id, s, linePaint())
        retired.get(id)?.let { return it }
        val from = carvedFrom.remove(id)?.let { retired.get(it) }
        return pencil(id, s, from)
    }

    /** Pencil shapes taken off their pages, by stroke ID, so an Undo or a Redo has them at once. */
    private val retired = LruCache<Long, InkShape>(512)

    /** For a Pencil stroke the area eraser just carved: the ID of the stroke it was carved from. */
    private val carvedFrom = ConcurrentHashMap<Long, Long>()

    /** A stroke's shape left its page; a Pencil's is kept for a while, with its texture. */
    fun retire(shape: InkShape) {
        if (shape.pencil != null) retired.put(shape.id, shape)
        SmoothKept.letGo(shape)
    }

    /** The area eraser made stroke [id] out of stroke [from] by wiping one more pass out of it. */
    fun carved(id: Long, from: Long) {
        if (carvedFrom.size > 4000) carvedFrom.clear()
        carvedFrom[id] = from
    }

    /** The note was closed: nothing of it is waited for any more. */
    fun closed() {
        retired.evictAll()
        carvedFrom.clear()
        mixes.evictAll()
        SmoothKept.lowMemory()
    }

    private val noOutline = Path()

    /** A Pencil stroke's texture is worked out for [scale] pixels per point now; other pens need nothing. */
    fun warm(shape: InkShape, scale: Float) {
        shape.pencil?.warm(scale, ptPerDp)
    }

    /**
     * The Pencil (master items 18.4, 18.5, 19, 113.6): its numbers ([PencilStroke]) and the keep
     * its texture is worked out into the first time the stroke is drawn ([PencilKeep]). [from] is
     * the shape of the stroke this one was carved from, if the area eraser just made it.
     */
    private fun pencil(id: Long, s: Stroke, from: InkShape?): InkShape? {
        val stroke = PencilStroke.of(s) ?: return null
        val keep = from?.pencil?.carved(stroke) ?: PencilKeep(stroke)
        val box = stroke.pointsBox()
        val pad = PencilInk.boxPad(stroke.width, ptPerDp)
        return InkShape(id, s.color, noOutline, box[0] - pad, box[1] - pad, box[2] + pad, box[3] + pad, keep)
    }

    /** The stroke's points, in points. */
    private fun pointsOf(s: Stroke, n: Int): Pair<FloatArray, FloatArray> {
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

    /**
     * Half the ink's width at each point of a thin tapered Ballpoint stroke (item 18.0): 0.6 of
     * the pen's width, tapering over max(10 dp, 3 x width) at each end, with the Fountain's taper
     * curve. A piece left by the area eraser does not taper again: its pressure numbers hold each
     * point's share of the tapered width as it was (Appendix B section 5), and its
     * widths come from those, so its cut ends are blunt.
     */
    fun taperedHalves(s: Stroke, xs: FloatArray, ys: FloatArray, n: Int): FloatArray {
        val full = s.width * BallpointLine.TAPER_WIDTH
        val out = FloatArray(n)
        if (s.pressureCount == n && n > 0) {
            for (i in 0 until n) out[i] = full * (s.getPressure(i) / 4095f) / 2f
        } else {
            FountainInk.halves(xs, ys, n, null, full, BallpointLine.taperLength(s.width, ptPerDp), 0, out)
        }
        return out
    }

    /** The Ballpoint's thin tapered style: straight pieces with eased widths, as one outline. */
    private fun ballpointTapered(id: Long, s: Stroke): InkShape? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0 || s.width <= 0f) return null
        val (xs, ys) = pointsOf(s, n)
        val outline = Path()
        FountainInk.outline(outline, xs, ys, taperedHalves(s, xs, ys, n), 0, n, UNITS)
        return boxed(id, s, outline)
    }

    /**
     * The Ballpoint's dashed and dotted styles: round-ended dashes or round dots laid by distance
     * along the solid style's line ([BallpointLine]), turned into their outline once.
     */
    private fun ballpointDashed(id: Long, s: Stroke, pen: Paint): InkShape? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0 || s.width <= 0f) return null
        val (xs, ys) = pointsOf(s, n)
        val line = BallpointLine.dashedPath(xs, ys, n, s.width, ptPerDp, s.styleValue)
        line.transform(Matrix().apply { setScale(UNITS, UNITS) })
        pen.strokeWidth = s.width * UNITS
        val outline = Path()
        if (!pen.getFillPath(line, outline)) return null
        return boxed(id, s, outline)
    }

    /** Calligraphy (master item 18.1): the flat nib swept along the line, as one outline. */
    private fun calligraphy(id: Long, s: Stroke): InkShape? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0 || s.width <= 0f) return null
        val (xs, ys) = pointsOf(s, n)
        val halves = FloatArray(n)
        CalligraphyInk.halves(n, FountainInk.pressureOf(s, n), s.width, 0, halves)
        val outline = Path()
        CalligraphyInk.Builder().outline(outline, xs, ys, halves, 0, n, UNITS, ptPerDp, s.leftHand)
        return boxed(id, s, outline)
    }

    private fun boxed(id: Long, s: Stroke, outline: Path): InkShape? {
        if (outline.isEmpty) return null
        val box = RectF()
        outline.computeBounds(box, true)
        return InkShape(id, s.color, outline, box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS)
    }

    /**
     * The Fountain (master items 18.6, 19): its ink's outline, from [FountainInk], the same
     * outline the live stroke is drawn from. One shape, so a see-through color is laid down once.
     */
    private fun fountain(id: Long, s: Stroke): InkShape? {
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
        val halves = FloatArray(n)
        FountainInk.halves(xs, ys, n, FountainInk.pressureOf(s, n), s.width, FountainInk.taperLength(s.width, ptPerDp), 0, halves)
        val outline = Path()
        FountainInk.outline(outline, xs, ys, halves, 0, n, UNITS)
        if (outline.isEmpty) return null
        val box = RectF()
        outline.computeBounds(box, true)
        return InkShape(id, s.color, outline, box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS)
    }

    /**
     * The Smooth Paintbrush (item 18.3.1): its ink's outline from [BrushInk], the same one the
     * live stroke is drawn from, with what the area eraser took kept beside it ([InkShape.cut]).
     */
    private fun smoothBrush(id: Long, s: Stroke): InkShape? {
        if (s.width <= 0f) return null
        val (xs, ys) = BrushInk.pointsOf(s)
        val n = xs.size
        if (n == 0) return null
        val halves = BrushInk.halvesOf(s, xs, ys)
        val outline = Path()
        if (TexturedInk.hasParts(s, n)) {
            // A stroke that holds only parts of itself: no ink joins one part to the next.
            var from = 0
            for (p in s.partsList) {
                FountainInk.outline(outline, xs, ys, halves, from, from + p.points, UNITS)
                from += p.points
            }
        } else {
            FountainInk.outline(outline, xs, ys, halves, 0, n, UNITS)
        }
        if (outline.isEmpty) return null
        val box = RectF()
        outline.computeBounds(box, true)
        return InkShape(
            id, s.color, outline, box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS,
            cut = BrushInk.erasedShape(s, UNITS),
            // With Paint mixing on, what the brush picked up (kept with the stroke); null when none.
            mix = if (s.paintMixing && s.hasMix()) mixOf(s, xs, ys, halves) else null,
            brush = true,
        )
    }

    /** A stroke's picked up colors as a picture, with what tells it is still the same stroke's. */
    private class MixKept(val mesh: MixMesh, val n: Int, val width: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val ptPerDp: Float)

    /**
     * The pictures of picked up colors made lately, by the record saved with the stroke, about
     * 48 MB of them at most. The area eraser makes a new stroke out of a Paintbrush stroke with
     * every move, with the very same points and colors (the designer, Build 139: "the eraser is
     * slow"); its picture is taken from here, not worked out again each time.
     */
    /**
     * The Textured Paintbrush (item 18.3.2): its stamps, laid from the saved points the way the
     * live stroke lays them, with what the area eraser took kept beside them ([InkShape.cut]).
     */
    private fun texturedBrush(id: Long, s: Stroke): InkShape? {
        val stamps = TexturedInk.stampsOf(s, ptPerDp) ?: return null
        return InkShape(
            id, s.color, noOutline, stamps.left, stamps.top, stamps.right, stamps.bottom,
            cut = BrushInk.erasedShape(s, UNITS),
            brush = true,
            textured = stamps,
        )
    }

    private val mixes = object : LruCache<com.atlvscw.slivernotes.proto.BrushMix, MixKept>(48 * 1024 * 1024) {
        override fun sizeOf(key: com.atlvscw.slivernotes.proto.BrushMix, value: MixKept) = value.mesh.count * 12 + 64
    }

    private fun mixOf(s: Stroke, xs: FloatArray, ys: FloatArray, halves: FloatArray): MixMesh? {
        val n = xs.size
        if (n < 2) return null
        val had = mixes.get(s.mix)
        if (had != null && had.n == n && had.width == s.width && had.ptPerDp == ptPerDp &&
            had.x0 == xs[0] && had.y0 == ys[0] && had.x1 == xs[n - 1] && had.y1 == ys[n - 1]
        ) return had.mesh
        val mesh = BrushMix.meshOf(s, xs, ys, halves, UNITS, ptPerDp) ?: return null
        mixes.put(s.mix, MixKept(mesh, n, s.width, xs[0], ys[0], xs[n - 1], ys[n - 1], ptPerDp))
        return mesh
    }

    /** The box being drawn, for [drawMixed]. One for each thread. */
    private val mixClip = object : ThreadLocal<android.graphics.Rect>() {
        override fun initialValue() = android.graphics.Rect()
    }

    /**
     * A Smooth Paintbrush stroke that picked up color (item 18.3.4), with the canvas sized to the
     * outline's numbers. On a layer of its own: the picked color first (so no spot is ever left
     * bare), the picked up colors over it, then everything outside the ink's outline and
     * everything the area eraser took is wiped away. The layer goes on the page at the stroke's
     * opacity, so the whole stroke is laid down once and evenly, as with Paint mixing off.
     */
    private fun drawMixed(canvas: Canvas, shape: InkShape, mix: MixMesh) {
        if (canvas.isHardwareAccelerated) {
            drawMixedChip(canvas, shape, mix)
            return
        }
        if (shape.color ushr 24 == 255) {
            // At 100% opacity (the designer, Build 139: "the eraser is slow"; a page of mixed
            // strokes was drawn again through a layer for each): no layer. The picked up colors
            // are laid straight down, trimmed to the ink's outline less what the eraser took.
            val trimmed = canvas.save()
            canvas.clipPath(shape.outline)
            shape.cut?.let { canvas.clipOutPath(it) }
            if (canvas.getClipBounds(mixClip.get()!!)) {
                val c = mixClip.get()!!
                mix.draw(canvas, BrushMix.paint(), c.left - UNITS, c.top - UNITS, c.right + UNITS, c.bottom + UNITS)
            }
            canvas.restoreToCount(trimmed)
            return
        }
        val layer = canvas.saveLayerAlpha(
            shape.left * UNITS - UNITS, shape.top * UNITS - UNITS, shape.right * UNITS + UNITS, shape.bottom * UNITS + UNITS,
            shape.color ushr 24,
        )
        canvas.drawColor(shape.color or (0xFF shl 24))
        // Only the part of the stroke inside what is being drawn (a repaired box, most often).
        if (canvas.getClipBounds(mixClip.get()!!)) {
            val c = mixClip.get()!!
            mix.draw(canvas, BrushMix.paint(), c.left - UNITS, c.top - UNITS, c.right + UNITS, c.bottom + UNITS)
        }
        val outside = canvas.save()
        canvas.clipOutPath(shape.outline)
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.restoreToCount(outside)
        val cut = shape.cut
        if (cut != null) {
            val erased = canvas.save()
            canvas.clipPath(cut)
            canvas.drawColor(0, PorterDuff.Mode.CLEAR)
            canvas.restoreToCount(erased)
        }
        canvas.restoreToCount(layer)
    }

    /** The paint that wipes for [drawMixedChip]. One for each thread. */
    private val chipWipe = object : ThreadLocal<Paint>() {
        override fun initialValue() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            blendMode = android.graphics.BlendMode.DST_OUT
        }
    }

    /** The paint that lays down the stroke's shape for [drawMixedChip]. One for each thread. */
    private val chipShape = object : ThreadLocal<Paint>() {
        override fun initialValue() = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }

    /** The paint the picked up colors go on with in [drawMixedChip]: only onto the shape. */
    private val chipColors = object : ThreadLocal<Paint>() {
        override fun initialValue() = Paint().apply {
            color = -1
            blendMode = android.graphics.BlendMode.SRC_ATOP
        }
    }

    /**
     * [drawMixed] for the chip (item 531), its own copy, so the old way stays as it is. Trimming
     * to a shape the old way (clipping) is slow on the chip for big, curvy outlines, so here the
     * stroke's shape goes on a layer of its own first, in the picked color, less what the eraser
     * took, and the picked up colors then go only onto that shape; the reference app trims with
     * masks on the chip the same way. The layer goes on the page at the stroke's opacity, as
     * before. Item 533: Build 363 wiped what was outside the outline afterwards instead, and the
     * chip sometimes skipped that wipe, so a whole stroke showed as a box of color.
     */
    private fun drawMixedChip(canvas: Canvas, shape: InkShape, mix: MixMesh) {
        val c = mixClip.get()!!
        if (!canvas.getClipBounds(c)) return
        val l = max(c.left.toFloat(), shape.left * UNITS - UNITS)
        val t = max(c.top.toFloat(), shape.top * UNITS - UNITS)
        val r = min(c.right.toFloat(), shape.right * UNITS + UNITS)
        val b = min(c.bottom.toFloat(), shape.bottom * UNITS + UNITS)
        if (r <= l || b <= t) return
        val alpha = shape.color ushr 24
        val layer = canvas.saveLayerAlpha(l, t, r, b, alpha)
        val fill = chipShape.get()!!
        fill.color = shape.color or (0xFF shl 24)
        // A new path each time: the chip's list of steps keeps what it is given until it paints.
        canvas.drawPath(Path(shape.outline), fill)
        shape.cut?.let { canvas.drawPath(Path(it), chipWipe.get()!!) }
        mix.draw(canvas, chipColors.get()!!, l - UNITS, t - UNITS, r + UNITS, b + UNITS)
        canvas.restoreToCount(layer)
    }

    /**
     * One Smooth Paintbrush stroke with picked up colors at the pen lift (item 628), from the
     * page's top left at the canvas origin, laid straight onto a plain picture by the CPU. It
     * takes the same steps as the GPU's way ([drawMixedChip]), so the stroke looks the same when
     * the GPU paints its box again later. Handing one stroke to the GPU and bringing its picture
     * back took far longer than drawing it.
     */
    fun drawMixedStraight(canvas: Canvas, shape: InkShape, scale: Float) {
        val mix = shape.mix ?: return
        val count = canvas.save()
        canvas.scale(scale / UNITS, scale / UNITS)
        drawMixedChip(canvas, shape, mix)
        canvas.restoreToCount(count)
    }

    /**
     * One Smooth Paintbrush stroke, whole, for its kept picture ([SmoothKept], item 651): the
     * same steps [draw] takes for it on the chip, in a copy of its own. The canvas is the
     * chip's, sized to the outline's numbers.
     */
    internal fun brushOnce(canvas: Canvas, shape: InkShape, fill: Paint) {
        val mix = shape.mix
        if (mix != null) {
            drawMixedChip(canvas, shape, mix)
            return
        }
        fill.color = shape.color
        val cut = shape.cut
        if (cut != null) {
            val inner = canvas.save()
            canvas.clipOutPath(cut)
            canvas.drawPath(shape.outline, fill)
            canvas.restoreToCount(inner)
        } else {
            canvas.drawPath(shape.outline, fill)
        }
    }

    private fun linePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /**
     * The solid Ballpoint (master item 18.0): one even line through the points, rounded at its
     * ends and corners, as on the pen test page. The line is the same one the app drew before the
     * engine was rebuilt (a curve through each point to the middle of the next two); here it is
     * turned into its outline once, so later it is only filled.
     */
    private fun ballpointSolid(id: Long, s: Stroke, pen: Paint): InkShape? {
        val n = min(s.dxCount, s.dyCount)
        if (n == 0 || s.width <= 0f) return null
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        var x = 0
        var y = 0
        for (i in 0 until n) {
            x += s.getDx(i)
            y += s.getDy(i)
            xs[i] = x * UNITS / 100f
            ys[i] = y * UNITS / 100f
        }
        val line = Path()
        line.moveTo(xs[0], ys[0])
        if (n == 1) {
            line.lineTo(xs[0] + 0.01f * UNITS, ys[0])
        } else {
            for (i in 1 until n - 1) {
                line.quadTo(xs[i], ys[i], (xs[i] + xs[i + 1]) / 2f, (ys[i] + ys[i + 1]) / 2f)
            }
            line.lineTo(xs[n - 1], ys[n - 1])
        }
        pen.strokeWidth = s.width * UNITS
        val outline = Path()
        if (!pen.getFillPath(line, outline) || outline.isEmpty) return null
        val box = RectF()
        outline.computeBounds(box, true)
        return InkShape(id, s.color, outline, box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS)
    }

    /** The paints of [drawGlaze]: the layer's and the strokes'. One pair for each thread. */
    private val glazePaints = object : ThreadLocal<Array<Paint>>() {
        override fun initialValue() = arrayOf(
            Paint().apply { blendMode = android.graphics.BlendMode.MULTIPLY },
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                blendMode = android.graphics.BlendMode.SRC
            },
        )
    }

    /**
     * The Highlighter strokes among [shapes] (the designer), at [scale] pixels
     * per point from the page's top left at the canvas origin, over whatever the canvas already
     * holds (the page, its PDF, its pictures). They go on one layer, each stroke in place of what
     * the layer had there, so Highlighter strokes never build on each other (the designer: "a fresh
     * highlighter never builds"). The layer is then multiplied with what is under it: black stays
     * black, white becomes the stroke's color, and a lower opacity only makes it lighter. On a
     * canvas with nothing under it, the strokes show as plain see-through color.
     */
    fun drawGlaze(canvas: Canvas, shapes: List<InkShape>, scale: Float) {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (shape in shapes) {
            if (!shape.glaze) continue
            l = min(l, shape.left)
            t = min(t, shape.top)
            r = max(r, shape.right)
            b = max(b, shape.bottom)
        }
        if (r < l || b < t) return
        val paints = glazePaints.get()!!
        val layer = canvas.saveLayer(l * scale - 2f, t * scale - 2f, r * scale + 2f, b * scale + 2f, paints[0])
        canvas.scale(scale / UNITS, scale / UNITS)
        val fill = paints[1]
        for (shape in shapes) {
            if (!shape.glaze) continue
            fill.color = shape.color
            canvas.drawPath(shape.outline, fill)
        }
        canvas.restoreToCount(layer)
    }

    /**
     * [drawGlaze] while the area eraser moves (the eraser mask): the same layer,
     * with [mask] drawn into it after the strokes and before it is multiplied with the page, so
     * the eraser's path is wiped out of the Highlighter on the screen. [mask] draws at the page's
     * pixels, the page's top left at the canvas origin. Its own copy, so [drawGlaze] is unchanged.
     */
    fun drawGlazeErased(canvas: Canvas, shapes: List<InkShape>, scale: Float, mask: (Canvas) -> Unit) {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (shape in shapes) {
            if (!shape.glaze) continue
            l = min(l, shape.left)
            t = min(t, shape.top)
            r = max(r, shape.right)
            b = max(b, shape.bottom)
        }
        if (r < l || b < t) return
        val paints = glazePaints.get()!!
        val layer = canvas.saveLayer(l * scale - 2f, t * scale - 2f, r * scale + 2f, b * scale + 2f, paints[0])
        val scaled = canvas.save()
        canvas.scale(scale / UNITS, scale / UNITS)
        val fill = paints[1]
        for (shape in shapes) {
            if (!shape.glaze) continue
            fill.color = shape.color
            canvas.drawPath(shape.outline, fill)
        }
        canvas.restoreToCount(scaled)
        mask(canvas)
        canvas.restoreToCount(layer)
    }

    /** Everything in [shapes]: the Highlighter's strokes ([drawGlaze]), then the ink ([draw]). */
    fun drawWhole(canvas: Canvas, shapes: List<InkShape>, scale: Float, fill: Paint) {
        drawGlaze(canvas, shapes, scale)
        draw(canvas, shapes, scale, fill)
    }

    /** A paint for [draw]. Each thread that draws shapes keeps its own. */
    fun fillPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /**
     * Fills [shapes] at [scale] pixels per point, from the page's top left at the canvas origin.
     * A see-through color is laid down once for the whole stroke, since the stroke is one shape.
     */
    fun draw(canvas: Canvas, shapes: List<InkShape>, scale: Float, fill: Paint, keep: Boolean = false) {
        if (shapes.isEmpty()) return
        // Outlines are filled with the canvas sized to their numbers; a Pencil's texture is laid
        // down pixel for pixel, with the canvas as it came.
        var count = -1
        for (shape in shapes) {
            // The Highlighter is never part of the ink: [drawGlaze] lays it down.
            if (shape.glaze) continue
            val pencil = shape.pencil
            if (pencil != null) {
                if (count >= 0) {
                    canvas.restoreToCount(count)
                    count = -1
                }
                pencil.draw(canvas, scale, ptPerDp)
                continue
            }
            if (count < 0) {
                count = canvas.save()
                canvas.scale(scale / UNITS, scale / UNITS)
            }
            if (keep && shape.brush && shape.textured == null && canvas.isHardwareAccelerated) {
                // A finished Smooth Paintbrush stroke on its page: laid down from its kept
                // picture, when it has one (item 651).
                if (SmoothKept.lay(canvas, shape, scale, fill)) {
                    continue
                }
            }
            val mix = shape.mix
            if (mix != null) {
                // The Smooth Paintbrush with picked up colors: its own way of drawing.
                drawMixed(canvas, shape, mix)
                continue
            }
            val textured = shape.textured
            if (textured != null) {
                // The Textured Paintbrush: its own way of drawing.
                TexturedInk.draw(canvas, textured, shape.color, UNITS, scale, shape.cut)
                continue
            }
            fill.color = shape.color
            val cut = shape.cut
            if (cut != null) {
                // The Paintbrush: only this stroke's ink under the eraser's passes is left out.
                val inner = canvas.save()
                canvas.clipOutPath(cut)
                canvas.drawPath(shape.outline, fill)
                canvas.restoreToCount(inner)
            } else {
                canvas.drawPath(shape.outline, fill)
            }
        }
        if (count >= 0) canvas.restoreToCount(count)
    }
}

/**
 * The Fountain's ink (master items 18.6 and 19), with the numbers of the
 * pen test page and of the engine taken out in Build 82 (commit cb94fde):
 *
 * 1. Straight pieces from pen point to pen point, round at every point.
 * 2. Each end tapers over max(6 dp, 1.2 x width): the width there is 0.18 + 0.82 x the square root
 *    of how far along the taper the point is, so the ends are a smooth cone.
 * 3. With "Pressure changes width" on, the width at a point is also times 0.3 + 0.95 x pressure,
 *    and a dot pressed in place grows with the pressure ([halfAt]).
 * 4. Between two points the width goes evenly from one to the other. That is exactly the shape
 *    around two circles, so the ink is built as that shape, never in steps.
 *
 * Plain numbers and one Path builder; used for the kept shape, the live stroke and the eraser.
 */
object FountainInk {
    /** How far each end's taper runs, in points. */
    fun taperLength(width: Float, ptPerDp: Float): Float = max(6f * ptPerDp, width * 1.2f)

    /** The widest the ink can be, as a share of the stroke's width, half of it (full pressure). */
    const val MAX_HALF = 0.625f

    /** The stroke's pressure, 0 to 1 for each point, or null when it recorded none (item 19). */
    fun pressureOf(s: Stroke, n: Int): FloatArray? =
        if (s.pressureCount == n && n > 0) FloatArray(n) { s.getPressure(it) / 4095f } else null

    /**
     * Half the ink's width at points [from] until [n], in the points' own unit, written into [out].
     * [press] is each point's pressure or null. The numbers before [from] are left as they are;
     * they only change while a point is within [len] of the stroke's end.
     */
    fun halves(xs: FloatArray, ys: FloatArray, n: Int, press: FloatArray?, width: Float, len: Float, from: Int, out: FloatArray) {
        if (n == 0) return
        // How far along the stroke each point is.
        var total = 0f
        for (i in 1 until n) total += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        var l = 0f
        for (i in 0 until n) {
            if (i > 0) l += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (i < from) continue
            out[i] = halfAt(l, total, len, width, if (press != null) press[i] else -1f)
        }
    }

    /**
     * Half the ink's width at a point [l] along a stroke [total] long. [pressure] is 0 to 1, or
     * below 0 when the stroke records none.
     */
    fun halfAt(l: Float, total: Float, len: Float, width: Float, pressure: Float): Float {
        val t = min(1f, min(l / len, (total - l) / len))
        var taper = 0.18f + 0.82f * sqrt(max(0f, t))
        // A dot pressed in place grows (the designer, Build 91: it did "not really" grow, since
        // a dot is all taper). With pressure recorded, a stroke shorter than half the taper's
        // length is taken as a dot: its taper is lifted toward the full width by the square of the
        // pressure, less and less as the stroke gets longer, and not at all from half the taper's
        // length on. Starting numbers (master item 113.9).
        val dot = len / 2f
        if (pressure >= 0f && total < dot) taper += (1f - taper) * (1f - total / dot) * pressure * pressure
        val share = if (pressure >= 0f) 0.3f + 0.95f * pressure else 1f
        return width * share * taper / 2f
    }

    /**
     * Adds the ink around points [from] until [to] to [path], every number times [unit]. Each
     * point is a circle of its half width and each piece between two points the shape around its
     * two circles. All are wound the same way, so filled together they are one shape with no
     * seams and no darker overlaps.
     */
    fun outline(path: Path, xs: FloatArray, ys: FloatArray, halves: FloatArray, from: Int, to: Int, unit: Float) {
        for (i in from until to) {
            circle(path, xs[i] * unit, ys[i] * unit, halves[i] * unit)
            if (i > from) piece(path, xs, ys, halves, i, unit)
        }
    }

    /**
     * A circle as four curves, going right, down, left, up: the same way round as [piece], which
     * is what makes the circles and pieces one shape when filled. Written out here so that never
     * depends on which way Android winds its own circles.
     */
    fun circle(path: Path, cx: Float, cy: Float, radius: Float) {
        val r = max(radius, 0.01f)
        val k = r * 0.5522848f
        path.moveTo(cx + r, cy)
        path.cubicTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
        path.cubicTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
        path.cubicTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
        path.cubicTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
        path.close()
    }

    /** The piece between point [i] - 1 and point [i]: the four-sided shape between their circles. */
    fun piece(path: Path, xs: FloatArray, ys: FloatArray, halves: FloatArray, i: Int, unit: Float) {
        val ax = xs[i - 1] * unit
        val ay = ys[i - 1] * unit
        val bx = xs[i] * unit
        val by = ys[i] * unit
        val ra = halves[i - 1] * unit
        val rb = halves[i] * unit
        val d = hypot(bx - ax, by - ay)
        if (d < 1e-4f) return
        val k = (ra - rb) / d
        // One circle lies inside the other: the circles alone are the shape.
        if (k >= 1f || k <= -1f) return
        val q = sqrt(1f - k * k)
        val ux = (bx - ax) / d
        val uy = (by - ay) / d
        // Where the two lines that touch both circles meet them, one on each side.
        val n1x = k * ux + q * uy
        val n1y = k * uy - q * ux
        val n2x = k * ux - q * uy
        val n2y = k * uy + q * ux
        path.moveTo(ax + ra * n1x, ay + ra * n1y)
        path.lineTo(bx + rb * n1x, by + rb * n1y)
        path.lineTo(bx + rb * n2x, by + rb * n2y)
        path.lineTo(ax + ra * n2x, ay + ra * n2y)
        path.close()
    }
}

/**
 * Calligraphy's ink (master item 18.1), as the pen test page draws it
 * (its nib function): a flat nib held at 45 degrees, as long as the pen's width and 0.12 of that
 * thick (never under 1 dp), swept along the line. A stroke along the nib is thin, a stroke across
 * it is thick, and both ends are the nib's own sharp slanted end. Between two pen points the ink
 * is the shape around the nib at both, so the line is solid in every direction.
 *
 * "Pressure changes width" (item 19): the master and the pen test page give Calligraphy no
 * numbers, so these are starting numbers (master item 113.9): the nib's length is times 0.3 + 0.95 x
 * pressure, the Fountain's numbers, and its thickness follows its length.
 */
object CalligraphyInk {
    /**
     * The nib's direction: 45 degrees, rising to the right. A left hand nib (the "L/R" switch on
     * L) is its straight mirror, rising to the left: the same numbers with the x the other way.
     */
    const val UX = 0.70710677f
    const val UY = -0.70710677f

    /** The farthest the ink reaches from a point, as a share of the stroke's width. */
    const val MAX_REACH = 0.65f

    /** Half the nib's length at a point. [pressure] is 0 to 1, or below 0 when none was recorded. */
    fun halfAt(width: Float, pressure: Float): Float =
        width * (if (pressure >= 0f) 0.3f + 0.95f * pressure else 1f) / 2f

    /** Half the nib's length at points [from] until [n], written into [out]. */
    fun halves(n: Int, press: FloatArray?, width: Float, from: Int, out: FloatArray) {
        for (i in from until n) out[i] = halfAt(width, if (press != null) press[i] else -1f)
    }

    /** Half the nib's thickness for a nib [half] x 2 long. */
    fun thick(half: Float, ptPerDp: Float): Float = max(ptPerDp, half * 2f * 0.12f) / 2f

    /** Builds the ink's outline. It keeps working numbers, so each thread uses its own. */
    class Builder {
        private val px = FloatArray(8)
        private val py = FloatArray(8)
        private val order = IntArray(8)
        private val hull = IntArray(16)

        /**
         * Adds the ink around points [from] until [to] to [path], every number times [unit].
         * [left] is the left hand nib.
         */
        fun outline(path: Path, xs: FloatArray, ys: FloatArray, halves: FloatArray, from: Int, to: Int, unit: Float, ptPerDp: Float, left: Boolean = false) {
            if (to - from == 1) {
                corners(xs[from], ys[from], halves[from], unit, ptPerDp, 0, left)
                emit(path, 4)
                return
            }
            for (i in from + 1 until to) piece(path, xs, ys, halves, i, unit, ptPerDp, left)
        }

        /** The piece between point [i] - 1 and point [i]: the shape around the nib at both. */
        fun piece(path: Path, xs: FloatArray, ys: FloatArray, halves: FloatArray, i: Int, unit: Float, ptPerDp: Float, left: Boolean = false) {
            corners(xs[i - 1], ys[i - 1], halves[i - 1], unit, ptPerDp, 0, left)
            corners(xs[i], ys[i], halves[i], unit, ptPerDp, 4, left)
            emit(path, 8)
        }

        /** The nib's four corners at a point, into the working numbers from [at]. */
        private fun corners(x: Float, y: Float, half: Float, unit: Float, ptPerDp: Float, at: Int, left: Boolean) {
            val a = half * unit
            val b = thick(half, ptPerDp) * unit
            val cx = x * unit
            val cy = y * unit
            // Along the nib: (ux, UY). Across it: (-UY, ux).
            val ux = if (left) -UX else UX
            val ax = ux * a
            val ay = UY * a
            val bx = -UY * b
            val by = ux * b
            px[at] = cx + ax + bx; py[at] = cy + ay + by
            px[at + 1] = cx + ax - bx; py[at + 1] = cy + ay - by
            px[at + 2] = cx - ax + bx; py[at + 2] = cy - ay + by
            px[at + 3] = cx - ax - bx; py[at + 3] = cy - ay - by
        }

        private fun cross(o: Int, a: Int, b: Int): Float =
            (px[a] - px[o]) * (py[b] - py[o]) - (py[a] - py[o]) * (px[b] - px[o])

        /**
         * Adds the shape around the first [count] working points to [path]. Every shape is wound
         * the same way, so filled together the pieces are one shape with no seams.
         */
        private fun emit(path: Path, count: Int) {
            // The points in order, left to right, then top to bottom.
            for (i in 0 until count) order[i] = i
            for (i in 1 until count) {
                val v = order[i]
                var j = i - 1
                while (j >= 0 && (px[order[j]] > px[v] || (px[order[j]] == px[v] && py[order[j]] > py[v]))) {
                    order[j + 1] = order[j]
                    j--
                }
                order[j + 1] = v
            }
            // The shape around them, one side and then the other.
            var k = 0
            for (i in 0 until count) {
                val p = order[i]
                while (k >= 2 && cross(hull[k - 2], hull[k - 1], p) <= 0f) k--
                hull[k++] = p
            }
            val lower = k + 1
            for (i in count - 2 downTo 0) {
                val p = order[i]
                while (k >= lower && cross(hull[k - 2], hull[k - 1], p) <= 0f) k--
                hull[k++] = p
            }
            // The last point is the first one again.
            val m = k - 1
            if (m < 3) return
            path.moveTo(px[hull[0]], py[hull[0]])
            for (i in 1 until m) path.lineTo(px[hull[i]], py[hull[i]])
            path.close()
        }
    }
}
