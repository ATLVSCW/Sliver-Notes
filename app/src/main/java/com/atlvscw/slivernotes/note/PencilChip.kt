package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pencil strokes worked out by the graphics chip (items 545, 547, 552, 553). The stroke's numbers
 * are worked out as before ([PencilInk.prepare]); the chip then draws the line and does the
 * Pencil's sums for every pixel at once ([SUMS], the steps of [PencilInk.tile] in the same order
 * with the same numbers), in place of one pixel after another. What comes back is kept as the
 * stroke's tiles, the same tiles [PencilInk.tile] would have made, so everything after that
 * (laying the stroke on its page, the repair after an erase or Undo, the bigger sharp picture,
 * the eraser's wipes) goes on as it always did. A whole page being drawn for the first time
 * is the one exception: its strokes are painted straight onto it ([paint]), which is sooner,
 * and their tiles are worked out after that.
 *
 * How one stroke is handed over: its line, its tilt and its light touch are drawn into a
 * picture of the stroke's own (a layer), and the sums turn that picture into the stroke's ink.
 * The pass counts, what was under the stroke, the paper grain and the opacity's levels go along
 * as small pictures. The area eraser's passes are wiped off the stroke's ink after that.
 *
 * The specks come from one table of random numbers that both ways read at the same spots
 * ([PencilInk.SPECKS]), so a stroke looks the same whichever worked it out (item 548).
 *
 * [paint] and [warm] are for the ink thread only, as [ChipPaint.paint]; [live] is for the live
 * layer's own thread. Each thread has its own sums and paints.
 */
object PencilChip {
    /** The line under the pen lays its tilt marks with no mixing rule ([tiltMarksPlain]). False: as before. */
    private const val LIVE_MARKS_PLAIN = true

    /** The most pixels of strokes' own pictures handed to the chip at once. */
    private const val MAX_PIXELS = 16L * 1024 * 1024

    /** The longest side of one picture of the chip's ([ChipPaint]). */
    private const val SIDE = 4096

    /** Set when the chip would not take the sums; the Pencil is then painted the old way. */
    @Volatile
    private var broken = false

    /** The chip takes the Pencil's sums, as far as is known. */
    val works: Boolean get() = !broken

    /**
     * What one thread works with: the sums and the paints. The ink thread and the live layer's
     * thread each have their own, so neither changes a number under the other (item 553).
     */
    private class Kit {
        var sums: RuntimeShader? = null
        val black = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
        }
        val blackDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.BLACK
        }
        val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            blendMode = BlendMode.LIGHTEN
        }
        val markDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            blendMode = BlendMode.LIGHTEN
        }

        /** The tilt marks laid one over the other, with no mixing rule ([tiltMarksPlain]). */
        val markPlain = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        /** Lays the line's own picture on the marks so only the marks under the line are left. */
        val lineOnly = Paint().apply { blendMode = BlendMode.DST_IN }
        val wipe = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.BLACK
            blendMode = BlendMode.DST_OUT
        }
        val wipeDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.BLACK
            blendMode = BlendMode.DST_OUT
        }
    }

    private val kits = object : ThreadLocal<Kit>() {
        override fun initialValue() = Kit()
    }
    private val kit: Kit get() = kits.get()!!
    private val black get() = kit.black
    private val blackDot get() = kit.blackDot
    private val mark get() = kit.mark
    private val markDot get() = kit.markDot
    private val markPlain get() = kit.markPlain
    private val lineOnly get() = kit.lineOnly
    private val wipe get() = kit.wipe
    private val wipeDot get() = kit.wipeDot

    private fun sumsOrNull(): RuntimeShader? {
        if (broken) return null
        val mine = kit
        mine.sums?.let { return it }
        return try {
            RuntimeShader(SUMS).also { mine.sums = it }
        } catch (e: Exception) {
            broken = true
            Log.w("SliverNotes", "The Pencil is painted the old way: the chip would not take its sums", e)
            null
        }
    }

    /** A picture of plain numbers, 0 to 255 each, [w] x [h], row by row. */
    private fun numbers(w: Int, h: Int, at: (Int) -> Int): Bitmap {
        val px = IntArray(w * h) {
            val v = at(it) and 0xFF
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun shaderOf(bitmap: Bitmap, mode: Shader.TileMode): BitmapShader =
        BitmapShader(bitmap, mode, mode).also { it.filterMode = BitmapShader.FILTER_MODE_NEAREST }

    /** The paper grain ([Grain.pencil]), repeated over the page. */
    private val grain by lazy {
        val g = Grain.pencil
        shaderOf(numbers(96, 96) { g[it] }, Shader.TileMode.REPEAT)
    }

    /**
     * The table of random numbers the specks come from ([PencilInk.SPECKS], the very table the
     * old way reads), each number in two parts: red the coarse part, green the fine part.
     */
    private val noise by lazy {
        val t = PencilInk.SPECKS
        val side = PencilInk.SPECK_SIDE
        val px = IntArray(side * side) { (0xFF shl 24) or ((t[it] ushr 8) shl 16) or ((t[it] and 0xFF) shl 8) }
        shaderOf(Bitmap.createBitmap(px, side, side, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT)
    }

    private val nothing by lazy { shaderOf(numbers(1, 1) { 0 }, Shader.TileMode.CLAMP) }

    /** Where in the table a stroke reads for one of its uses ([PencilInk.place]). */
    private fun place(seed: Int, k: Int): Float = PencilInk.place(seed, k).toFloat()

    /**
     * One stroke made ready for the chip: its numbers, the part of its box that is worked out
     * ([l], [t], [r], [b], in page pixels), and where on the chip's picture that part goes.
     */
    private class Ready(val keep: PencilKeep?, val stroke: PencilStroke, val p: PencilInk.Prep, val l: Int, val t: Int, val r: Int, val b: Int) {
        var x = 0
        var y = 0
        val w get() = r - l
        val h get() = b - t
    }

    /**
     * The stroke being written (item 553): draws the part of [s] inside [clip] (left, top,
     * right, bottom in page pixels) on [canvas], whose origin is the page's top left, as
     * [PencilInk.drawClip] does, with the same sums the finished stroke's tiles are worked out
     * with, so the line under the pen and the stroke that takes its place are the same ink.
     * Only on a canvas the chip draws (the live layer at 100%); false when it was not drawn,
     * and the caller then draws it the old way. [ink] is the caller's own, for the numbers.
     */
    fun live(canvas: Canvas, ink: PencilInk, s: PencilStroke, scale: Float, ptPerDp: Float, clip: FloatArray): Boolean {
        if (broken || !canvas.isHardwareAccelerated || s.size == 0 || scale <= 0f || ptPerDp <= 0f) return false
        val shader = sumsOrNull() ?: return false
        return try {
            val p = ink.prepare(s, scale, ptPerDp, clip)
            val l = max(p.left, floor(clip[0]).toInt())
            val t = max(p.top, floor(clip[1]).toInt())
            val r = min(p.right, ceil(clip[2]).toInt())
            val b = min(p.bottom, ceil(clip[3]).toInt())
            if (r <= l || b <= t) return true
            val ready = Ready(null, s, p, l, t, r, b)
            ready.x = l
            ready.y = t
            // The node is let go by the layer's own list of steps once that is drawn.
            canvas.drawRenderNode(strokeNode(shader, ready, s.color or (0xFF shl 24), plain = LIVE_MARKS_PLAIN))
            true
        } catch (e: Exception) {
            broken = true
            Log.w("SliverNotes", "The Pencil is drawn the old way: the chip could not draw the line under the pen", e)
            false
        }
    }

    /** Whether the chip works this stroke out at [scale] pixels per point: a Pencil stroke with no tiles yet. */
    fun takes(shape: InkShape, scale: Float, ptPerDp: Float): Boolean {
        val keep = shape.pencil ?: return false
        return !broken && scale > 0f && ptPerDp > 0f && keep.stroke.size > 0 && !keep.begun(scale, ptPerDp)
    }

    /**
     * Paints the Pencil strokes of [run], in order, straight onto [canvas] (item 552), which
     * draws on [bitmap] with the page's top left at its origin; the bitmap's top left is the
     * page pixel [left], [top]. Nothing is kept: the work is only as large as the part of each
     * stroke that is in the bitmap, so a whole page of strokes that lie over each other shows
     * sooner than by [warm]. Returns how many strokes from the start of [run] were painted; the
     * rest, if any, are for the caller to lay down the old way.
     */
    fun paint(canvas: Canvas, bitmap: Bitmap, left: Int, top: Int, run: List<InkShape>, scale: Float, ptPerDp: Float): Int {
        val shader = sumsOrNull() ?: return 0
        val right = left + bitmap.width
        val bottom = top + bitmap.height
        val ink = PencilInk.local()
        val batch = ArrayList<Ready>()
        var pixels = 0L
        var done = 0
        for (shape in run) {
            val keep = shape.pencil ?: break
            val p = keep.numbers(scale, ptPerDp, ink)
            val s = Ready(keep, keep.stroke, p, max(left, p.left), max(top, p.top), min(right, p.right), min(bottom, p.bottom))
            val size = if (s.w > 0 && s.h > 0) s.w.toLong() * s.h else 0L
            if (batch.isNotEmpty() && pixels + size > MAX_PIXELS) {
                if (!paintBatch(canvas, shader, batch, scale)) return done
                done += batch.size
                batch.clear()
                pixels = 0L
            }
            // A stroke with nothing in the bitmap still counts as painted.
            batch.add(s)
            pixels += size
        }
        if (batch.isNotEmpty()) {
            if (!paintBatch(canvas, shader, batch, scale)) return done
            done += batch.size
        }
        return done
    }

    /** One picture of the chip's with the strokes of [batch] on it in their colors, laid on [canvas]. False when the chip gave none. */
    private fun paintBatch(canvas: Canvas, shader: RuntimeShader, batch: List<Ready>, scale: Float): Boolean {
        var bl = Int.MAX_VALUE
        var bt = Int.MAX_VALUE
        var br = Int.MIN_VALUE
        var bb = Int.MIN_VALUE
        val inside = batch.filter { it.w > 0 && it.h > 0 }
        for (s in inside) {
            bl = min(bl, s.l)
            bt = min(bt, s.t)
            br = max(br, s.r)
            bb = max(bb, s.b)
        }
        if (inside.isEmpty()) return true
        for (s in inside) {
            s.x = s.l - bl
            s.y = s.t - bt
        }
        val layer = chipPicture(shader, inside, br - bl, bb - bt, scale, colors = true) ?: return false
        // The chip's picture may be larger than the box: only the box's part of it is laid down.
        canvas.drawBitmap(layer, Rect(0, 0, br - bl, bb - bt), Rect(bl, bt, br, bb), null)
        layer.recycle()
        return true
    }

    /**
     * Works out, on the chip, the texture of every Pencil stroke in [list] that has none yet at
     * [scale] pixels per point, and keeps it as the stroke's tiles ([PencilTexture.adopt]), so
     * the strokes are then laid down, repaired and shown bigger from their tiles as any other
     * (item 547). A stroke that already has tiles is left as it is. Whatever the chip does not
     * take is worked out the old way when the stroke is next laid down.
     *
     * With [most] given, at most that many pixels of strokes are worked out (one stroke at
     * least) and the rest are left for another call; true when some were left for that reason.
     * With [same], a stroke whose texture is for another size by now is left alone.
     */
    fun warm(list: List<InkShape>, scale: Float, ptPerDp: Float, most: Long = Long.MAX_VALUE, same: Boolean = false): Boolean {
        if (broken || scale <= 0f || ptPerDp <= 0f) return false
        var shader: RuntimeShader? = null
        var ink: PencilInk? = null
        val batch = ArrayList<Ready>()
        var x = 0
        var y = 0
        var rowH = 0
        var wide = 0
        var pixels = 0L
        var all = 0L
        for (shape in list) {
            val keep = shape.pencil ?: continue
            if (keep.stroke.size == 0 || keep.begun(scale, ptPerDp)) continue
            if (same && !keep.sized(scale, ptPerDp)) continue
            if (all >= most) {
                // When the GPU gives no picture, stop: "more to do" would only try the same
                // strokes again, with no end (item 561). They are worked out when next needed.
                if (batch.isNotEmpty()) {
                    val sums = shader ?: return false
                    if (!warmBatch(sums, batch, wide, y + rowH, scale)) return false
                }
                return true
            }
            val sums = shader ?: (sumsOrNull() ?: return false).also { shader = it }
            val p = keep.numbers(scale, ptPerDp, ink ?: PencilInk.local().also { ink = it })
            val s = Ready(keep, keep.stroke, p, p.left, p.top, p.right, p.bottom)
            val w = s.w
            val h = s.h
            if (w <= 0 || h <= 0 || w > SIDE || h > SIDE) continue
            if (x + w > SIDE) {
                // The next row of the chip's picture.
                y += rowH
                x = 0
                rowH = 0
            }
            if (batch.isNotEmpty() && (y + h > SIDE || pixels + w.toLong() * h > MAX_PIXELS)) {
                if (!warmBatch(sums, batch, wide, y + rowH, scale)) return false
                batch.clear()
                x = 0
                y = 0
                rowH = 0
                wide = 0
                pixels = 0L
            }
            s.x = x
            s.y = y
            batch.add(s)
            x += w
            rowH = max(rowH, h)
            wide = max(wide, x)
            pixels += w.toLong() * h
            all += w.toLong() * h
        }
        val sums = shader
        if (batch.isNotEmpty() && sums != null) warmBatch(sums, batch, wide, y + rowH, scale)
        return false
    }

    /** One picture of the chip's, [w] x [h], with each stroke of [batch] in a box of its own. False when the chip gave none. */
    private fun warmBatch(shader: RuntimeShader, batch: List<Ready>, w: Int, h: Int, scale: Float): Boolean {
        val layer = chipPicture(shader, batch, w, h, scale, colors = false) ?: return false
        // How much ink each pixel has is the picture's alpha; each stroke's box of it becomes the stroke's tiles.
        val alpha = layer.extractAlpha()
        layer.recycle()
        val rb = alpha.rowBytes
        val bytes = ByteArray(rb * alpha.height)
        alpha.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        alpha.recycle()
        for (s in batch) s.keep?.adopt(s.p, bytes, rb, s.x, s.y)
        return true
    }

    /**
     * The chip's picture, [w] x [h], with every stroke of [batch] worked out at its place on it:
     * in its own color with [colors], else in white. Null when the chip gave none.
     */
    private fun chipPicture(shader: RuntimeShader, batch: List<Ready>, w: Int, h: Int, scale: Float, colors: Boolean): Bitmap? {
        val nodes = ArrayList<RenderNode>(batch.size)
        val layer = try {
            ChipPaint.paint(w, h) { chip ->
                for (s in batch) {
                    val node = strokeNode(shader, s, if (colors) s.stroke.color or (0xFF shl 24) else Color.WHITE)
                    nodes.add(node)
                    val erased = s.stroke.erased
                    if (erased.isNullOrEmpty()) {
                        chip.drawRenderNode(node)
                        continue
                    }
                    // The area eraser's passes are wiped off this stroke's ink only.
                    val l = s.x.toFloat()
                    val t = s.y.toFloat()
                    val own = chip.saveLayer(l, t, l + s.w, t + s.h, null)
                    chip.clipRect(l, t, l + s.w, t + s.h)
                    chip.drawRenderNode(node)
                    chip.translate(l - s.l, t - s.t)
                    for (pass in erased) wipePass(chip, pass, scale)
                    chip.restoreToCount(own)
                }
            }
        } catch (e: Exception) {
            broken = true
            Log.w("SliverNotes", "The Pencil is worked out the old way: the chip could not be handed its strokes", e)
            null
        }
        for (node in nodes) node.discardDisplayList()
        return layer
    }

    /** One pass of the area eraser (its radius, then x, y pairs, in points), wiped off what is drawn. */
    private fun wipePass(chip: Canvas, pass: FloatArray, scale: Float) {
        val points = (pass.size - 1) / 2
        if (points < 1) return
        val r = pass[0] * scale
        if (points == 1) {
            chip.drawCircle(pass[1] * scale, pass[2] * scale, r, wipeDot)
            return
        }
        // A new path each time: the chip's list of steps keeps what it is given until it paints.
        val path = Path()
        path.moveTo(pass[1] * scale, pass[2] * scale)
        for (k in 1 until points) path.lineTo(pass[1 + 2 * k] * scale, pass[2 + 2 * k] * scale)
        wipe.strokeWidth = 2f * r
        chip.drawPath(path, wipe)
    }

    /**
     * The stroke's own picture, placed in its box of the chip's picture, with the sums set to
     * turn it into how much ink each pixel has. In the
     * picture, how much of a pixel the line covers is its alpha; red is how far tilted, green
     * how close to the middle of the width, blue how light the touch, each times the alpha.
     */
    private fun strokeNode(shader: RuntimeShader, s: Ready, color: Int, plain: Boolean = false): RenderNode {
        val p = s.p
        val stroke = s.stroke
        val w = s.w
        val h = s.h
        val dpr = p.scale * p.ptPerDp
        val seed = p.seed

        shader.setColorUniform("ink", color)
        shader.setFloatUniform("origin", s.l.toFloat(), s.t.toFloat())
        shader.setFloatUniform("dpr", dpr)
        shader.setFloatUniform("hasTilt", if (p.ta != null) 1f else 0f)
        shader.setFloatUniform("hasFine", if (p.fine != null) 1f else 0f)
        shader.setFloatUniform("gaps", if (p.path != null) 1f else 0f)
        shader.setFloatUniform("dots", if (p.dots) 1f else 0f)
        shader.setFloatUniform("fillP", p.fillP.toFloat())
        shader.setFloatUniform("build", p.build)
        shader.setFloatUniform("full", p.full)
        shader.setFloatUniform("grainAt", Math.floorMod(seed * 37, 96).toFloat(), Math.floorMod(seed * 53, 96).toFloat())
        shader.setFloatUniform("nKeep", place(seed, 0), place(seed, 1))
        shader.setFloatUniform("nDark", place(seed, 2), place(seed, 3))
        shader.setFloatUniform("nSpeck", place(seed, 4), place(seed, 5))
        shader.setFloatUniform("nRim", place(seed, 6), place(seed, 7))
        shader.setFloatUniform("nFine", place(seed, 8), place(seed, 9))
        shader.setFloatUniform("nFill", place(seed, 10), place(seed, 11))
        shader.setFloatUniform("nHole", place(seed, 12), place(seed, 13))
        shader.setInputShader("grain", grain)
        shader.setInputShader("noise", noise)

        // The pass counts, one spot per 4 x 4 pixels.
        val c = p.cnt
        if (c != null) {
            // A grid of one row or one column has one count all over ([PencilInk.Prep.passes]).
            val flat = p.cw < 2 || p.ch < 2
            val cw = if (flat) 2 else p.cw
            val ch = if (flat) 2 else p.ch
            shader.setInputShader("cnt", shaderOf(numbers(cw, ch) { if (flat) c[0].toInt() else c[it].toInt() }, Shader.TileMode.CLAMP))
            shader.setFloatUniform("cntAt", p.gox.toFloat(), p.goy.toFloat(), cw.toFloat(), ch.toFloat())
            shader.setFloatUniform("hasCnt", 1f)
        } else {
            shader.setInputShader("cnt", nothing)
            shader.setFloatUniform("cntAt", 0f, 0f, 2f, 2f)
            shader.setFloatUniform("hasCnt", 0f)
        }

        // What was under the stroke, around its picture ([PencilInk]'s own read of it, for the whole box).
        var hasUnder = false
        val u = p.under
        val cell = if (u != null) p.scale * u.cell else 0f
        if (u != null && c != null && cell > 0f) {
            val ux = floor(s.l / cell - 0.5f).toInt() - 1
            val uy = floor(s.t / cell - 0.5f).toInt() - 1
            val uw = floor(s.r / cell - 0.5f).toInt() + 3 - ux
            val uh = floor(s.b / cell - 0.5f).toInt() + 3 - uy
            if (uw >= 2 && uh >= 2) {
                var any = false
                val spots = numbers(uw, uh) {
                    val v = u.at(ux + it % uw, uy + it / uw)
                    if (v != 0) any = true
                    v
                }
                if (any) {
                    hasUnder = true
                    shader.setInputShader("under", shaderOf(spots, Shader.TileMode.CLAMP))
                    shader.setFloatUniform("underAt", ux.toFloat(), uy.toFloat(), uw.toFloat(), uh.toFloat())
                    shader.setFloatUniform("underCell", cell)
                }
            }
        }
        if (!hasUnder) {
            shader.setInputShader("under", nothing)
            shader.setFloatUniform("underAt", 0f, 0f, 2f, 2f)
            shader.setFloatUniform("underCell", 1f)
        }
        shader.setFloatUniform("hasUnder", if (hasUnder) 1f else 0f)

        // The opacity's levels, one for each eighth of a pass, each in two parts as the table's numbers are.
        val holes = p.holes
        if (holes != null) {
            val px = IntArray(holes.size) {
                val v = (min(1f, max(0f, holes[it])) * 65535f).roundToInt()
                (0xFF shl 24) or ((v ushr 8) shl 16) or ((v and 0xFF) shl 8)
            }
            shader.setInputShader("holes", shaderOf(Bitmap.createBitmap(px, holes.size, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP))
            shader.setFloatUniform("hasHoles", 1f)
        } else {
            shader.setInputShader("holes", nothing)
            shader.setFloatUniform("hasHoles", 0f)
        }

        val node = RenderNode("pencil")
        node.setPosition(s.x, s.y, s.x + w, s.y + h)
        val rc = node.beginRecording(w, h)
        try {
            if (p.ta == null && p.fine == null) {
                // No tilt and no light touch: the line alone, in black, with no marks under it.
                rc.translate(-s.l.toFloat(), -s.t.toFloat())
                lineItself(rc, p, stroke)
            } else {
                // The marks first, on black: red the tilt, green the middle of the width, blue the light touch.
                rc.drawColor(Color.BLACK)
                val marks = rc.save()
                rc.translate(-s.l.toFloat(), -s.t.toFloat())
                if (p.ta != null) { if (plain) tiltMarksPlain(rc, p) else tiltMarks(rc, p) }
                if (p.fine != null) fineMarks(rc, p)
                rc.restoreToCount(marks)
                // The line itself, on a picture of its own that is then laid on the marks, so the
                // marks are left only under the line, as much as the line covers each pixel.
                val line = rc.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), lineOnly)
                rc.translate(-s.l.toFloat(), -s.t.toFloat())
                lineItself(rc, p, stroke)
                rc.restoreToCount(line)
            }
        } finally {
            node.endRecording()
        }
        // The sums take a copy of their numbers here, so the next stroke can set its own.
        node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        return node
    }

    /** The even line's whole path through the midpoints between its points, in page points ([PencilInk.tile], step 1). */
    private fun evenPath(p: PencilInk.Prep, xp: FloatArray, yp: FloatArray): Path {
        val path = Path()
        val n = p.n
        if (n == 1) {
            path.moveTo(xp[0], yp[0])
            path.lineTo(xp[0] + 0.01f, yp[0])
            return path
        }
        var sx = xp[0]
        var sy = yp[0]
        var open = false
        for (i in 1 until n) {
            if (p.brk[i]) {
                sx = xp[i]
                sy = yp[i]
                open = false
                continue
            }
            if (!open) {
                path.moveTo(sx, sy)
                open = true
            }
            if (i == n - 1 || p.brk[i + 1]) {
                path.lineTo(xp[i], yp[i])
                open = false
                continue
            }
            val ex = (xp[i] + xp[i + 1]) / 2f
            val ey = (yp[i] + yp[i + 1]) / 2f
            path.quadTo(xp[i], yp[i], ex, ey)
            sx = ex
            sy = ey
        }
        return path
    }

    /** The line from point to point, in dp, each stretch joined. */
    private fun pointPath(p: PencilInk.Prep): Path {
        val path = Path()
        var open = false
        for (i in 1 until p.n) {
            if (p.brk[i]) {
                open = false
                continue
            }
            if (!open) {
                path.moveTo(p.x[i - 1], p.y[i - 1])
                open = true
            }
            path.lineTo(p.x[i], p.y[i])
        }
        return path
    }

    /** Step 1 of [PencilInk.tile]: the line itself, solid. */
    private fun lineItself(rc: Canvas, p: PencilInk.Prep, s: PencilStroke) {
        val dpr = p.scale * p.ptPerDp
        val path = p.path
        val xp = p.xp
        val yp = p.yp
        if (path != null) {
            rc.scale(p.scale, p.scale)
            black.strokeWidth = s.width
            rc.drawPath(Path(path), black)
        } else if (xp != null && yp != null) {
            rc.scale(p.scale, p.scale)
            black.strokeWidth = p.evenW
            rc.drawPath(evenPath(p, xp, yp), black)
        } else {
            val wg = p.wg ?: return
            rc.scale(dpr, dpr)
            if (p.n == 1) {
                rc.drawCircle(p.x[0], p.y[0], wg[0] / 2f, blackDot)
                return
            }
            joined(rc, p, black, { i -> (wg[i - 1] + wg[i]) / 2f }) { Color.BLACK }
        }
    }

    /**
     * The line from point to point, drawn with [paint] in as few steps as it can be (item 556):
     * pieces next to each other that have the same width and the same color go down as one
     * path with round joins, which covers what the pieces one by one with round ends cover. A
     * long stroke was thousands of steps for the chip, and those, not its pixels, took the
     * time. [color] gives 0 for a piece that is not drawn.
     */
    private inline fun joined(rc: Canvas, p: PencilInk.Prep, paint: Paint, width: (Int) -> Float, color: (Int) -> Int) {
        var path: Path? = null
        var w = 0f
        var c = 0
        for (i in 1 until p.n) {
            val col = if (p.brk[i]) 0 else color(i)
            val lw = if (col == 0) 0f else width(i)
            val now = path
            if (now != null && (col == 0 || lw != w || col != c)) {
                paint.strokeWidth = w
                paint.color = c
                rc.drawPath(now, paint)
                path = null
            }
            if (col == 0) continue
            // A new path each time: the chip's list of steps keeps what it is given until it paints.
            val on = path ?: Path().also {
                it.moveTo(p.x[i - 1], p.y[i - 1])
                path = it
                w = lw
                c = col
            }
            on.lineTo(p.x[i], p.y[i])
        }
        val last = path
        if (last != null) {
            paint.strokeWidth = w
            paint.color = c
            rc.drawPath(last, paint)
        }
    }

    /** Step 2's marks: red is how far tilted, green how close to the middle of the width. */
    private fun tiltMarks(rc: Canvas, p: PencilInk.Prep) {
        val ta = p.ta ?: return
        val dpr = p.scale * p.ptPerDp
        val xp = p.xp
        val yp = p.yp
        val count = rc.save()
        if (xp != null && yp != null) {
            // One width all along: the line's own path, once for each layer.
            rc.scale(p.scale, p.scale)
            val path = evenPath(p, xp, yp)
            for (pass in 0 until 5) {
                mark.color = if (pass == 0) Color.rgb((255f * ta[0]).roundToInt(), 0, 0) else Color.rgb(0, PencilInk.THIN_GREEN[pass], 0)
                mark.strokeWidth = (p.wf[0] * PencilInk.THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)) * p.ptPerDp
                rc.drawPath(path, mark)
            }
        } else if (p.runs) {
            rc.scale(dpr, dpr)
            val path = pointPath(p)
            for (pass in 0 until 5) {
                mark.color = if (pass == 0) Color.rgb((255f * ta[0]).roundToInt(), 0, 0) else Color.rgb(0, PencilInk.THIN_GREEN[pass], 0)
                mark.strokeWidth = p.wf[0] * PencilInk.THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)
                rc.drawPath(path, mark)
            }
        } else {
            rc.scale(dpr, dpr)
            for (pass in 0 until 5) {
                val frac = PencilInk.THIN_FRAC[pass]
                val more = if (pass == 0) 2f else 0f
                val green = Color.rgb(0, PencilInk.THIN_GREEN[pass], 0)
                joined(rc, p, mark, { i -> max(p.wf[i - 1], p.wf[i]) * frac + more }) { i ->
                    val tt = (ta[i - 1] + ta[i]) / 2f
                    if (tt <= 0f) 0
                    // The tilt to the nearest 2 in 255, so neighbours share a path more often.
                    else if (pass == 0) Color.rgb(min(255, (127.5f * tt).roundToInt() * 2), 0, 0)
                    else green
                }
            }
        }
        rc.restoreToCount(count)
    }

    /**
     * [tiltMarks] for the line under the pen (item 691; the designer: the line was pinched in
     * places while the pen was down, and right once it was laid down). The same five layers,
     * widest first, each one painted over the one before in red and green together, with no
     * mixing rule for the chip to work out: a narrower layer lies wholly inside the wider one,
     * so what is left showing is the same. Finished strokes are not drawn this way.
     */
    private fun tiltMarksPlain(rc: Canvas, p: PencilInk.Prep) {
        val ta = p.ta ?: return
        val dpr = p.scale * p.ptPerDp
        val xp = p.xp
        val yp = p.yp
        val count = rc.save()
        if (xp != null && yp != null) {
            rc.scale(p.scale, p.scale)
            val path = evenPath(p, xp, yp)
            val red = (255f * ta[0]).roundToInt()
            for (pass in 0 until 5) {
                markPlain.color = Color.rgb(red, PencilInk.THIN_GREEN[pass], 0)
                markPlain.strokeWidth = (p.wf[0] * PencilInk.THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)) * p.ptPerDp
                rc.drawPath(path, markPlain)
            }
        } else if (p.runs) {
            rc.scale(dpr, dpr)
            val path = pointPath(p)
            val red = (255f * ta[0]).roundToInt()
            for (pass in 0 until 5) {
                markPlain.color = Color.rgb(red, PencilInk.THIN_GREEN[pass], 0)
                markPlain.strokeWidth = p.wf[0] * PencilInk.THIN_FRAC[pass] + (if (pass == 0) 2f else 0f)
                rc.drawPath(path, markPlain)
            }
        } else {
            rc.scale(dpr, dpr)
            for (pass in 0 until 5) {
                val frac = PencilInk.THIN_FRAC[pass]
                val more = if (pass == 0) 2f else 0f
                val green = PencilInk.THIN_GREEN[pass]
                joined(rc, p, markPlain, { i -> max(p.wf[i - 1], p.wf[i]) * frac + more }) { i ->
                    val tt = (ta[i - 1] + ta[i]) / 2f
                    if (tt <= 0f) 0 else Color.rgb(min(255, (127.5f * tt).roundToInt() * 2), green, 0)
                }
            }
        }
        rc.restoreToCount(count)
    }

    /** Step 3's marks: blue is how light the touch. */
    private fun fineMarks(rc: Canvas, p: PencilInk.Prep) {
        val fine = p.fine ?: return
        val dpr = p.scale * p.ptPerDp
        val count = rc.save()
        rc.scale(dpr, dpr)
        if (p.n == 1) {
            markDot.color = Color.rgb(0, 0, (255f * fine[0]).roundToInt())
            rc.drawCircle(p.x[0], p.y[0], p.wf[0] / 2f + 1f, markDot)
        }
        joined(rc, p, mark, { i -> max(p.wf[i - 1], p.wf[i]) + 2f }) { i ->
            // Never 0, which would mean the piece is not drawn: black with full alpha.
            Color.rgb(0, 0, (255f * (fine[i - 1] + fine[i]) / 2f).roundToInt())
        }
        rc.restoreToCount(count)
    }

    /**
     * The Pencil's sums for one pixel, steps 2 to 7 of [PencilInk.tile] in the same order with
     * the same numbers. `content` is the stroke's own picture ([strokeNode]).
     */
    private val SUMS = """
uniform shader content;
uniform shader grain;
uniform shader noise;
uniform shader cnt;
uniform shader under;
uniform shader holes;
layout(color) uniform half4 ink;
uniform float2 origin;
uniform float dpr;
uniform float hasTilt;
uniform float hasFine;
uniform float hasCnt;
uniform float hasUnder;
uniform float hasHoles;
uniform float gaps;
uniform float dots;
uniform float fillP;
uniform float build;
uniform float full;
uniform float2 grainAt;
uniform float4 cntAt;
uniform float4 underAt;
uniform float underCell;
uniform float2 nKeep;
uniform float2 nDark;
uniform float2 nSpeck;
uniform float2 nRim;
uniform float2 nFine;
uniform float2 nFill;
uniform float2 nHole;

// A number of the table, 0 up to 1, from its two parts. The parts are taken at full precision
// and the sum never goes above 1: worked out at the lower precision the pictures are read
// with, the largest numbers of the table went past what that precision holds, and a spot
// that read one was left bare whatever was drawn over it (item 569).
float two(float4 c) {
    return c.r * 0.99609375 + c.g * 0.0038909912109375;
}

float rnd(float2 spot, float2 at) {
    return two(float4(noise.eval(spot + at + float2(0.5, 0.5))));
}

float clumpy(float2 p, float2 at, float cell) {
    float2 g = p / cell;
    float2 i = floor(g);
    float2 f = g - i;
    f = f * f * (3.0 - 2.0 * f);
    float a = rnd(i, at);
    float b = rnd(i + float2(1.0, 0.0), at);
    float e = rnd(i + float2(0.0, 1.0), at);
    float d = rnd(i + float2(1.0, 1.0), at);
    float top = a + (b - a) * f.x;
    return top + ((e + (d - e) * f.x) - top) * f.y;
}

float passes(float2 p) {
    if (hasCnt < 0.5) {
        return 1.0;
    }
    float2 g = clamp(p / ${PencilInk.GRID}.0 - cntAt.xy - float2(0.5, 0.5), float2(0.0, 0.0), cntAt.zw - float2(1.001, 1.001));
    float2 i = floor(g);
    float2 f = g - i;
    float c00 = float(cnt.eval(i + float2(0.5, 0.5)).r) * 255.0;
    float c10 = float(cnt.eval(i + float2(1.5, 0.5)).r) * 255.0;
    float c01 = float(cnt.eval(i + float2(0.5, 1.5)).r) * 255.0;
    float c11 = float(cnt.eval(i + float2(1.5, 1.5)).r) * 255.0;
    if (dots > 0.5) {
        return max(max(c00, c10), max(c01, c11));
    }
    return (c00 * (1.0 - f.x) + c10 * f.x) * (1.0 - f.y) + (c01 * (1.0 - f.x) + c11 * f.x) * f.y;
}

float wasUnder(float2 p) {
    float2 g = (p + float2(0.5, 0.5)) / underCell - float2(0.5, 0.5) - underAt.xy;
    float2 i = clamp(floor(g), float2(0.0, 0.0), underAt.zw - float2(2.0, 2.0));
    float2 f = clamp(g - i, float2(0.0, 0.0), float2(1.0, 1.0));
    float u00 = float(under.eval(i + float2(0.5, 0.5)).r) * 255.0;
    float u10 = float(under.eval(i + float2(1.5, 0.5)).r) * 255.0;
    float u01 = float(under.eval(i + float2(0.5, 1.5)).r) * 255.0;
    float u11 = float(under.eval(i + float2(1.5, 1.5)).r) * 255.0;
    return (u00 * (1.0 - f.x) + u10 * f.x) * (1.0 - f.y) + (u01 * (1.0 - f.x) + u11 * f.x) * f.y;
}

half4 main(float2 xy) {
    float2 q = floor(xy);
    float2 p = q + origin;
    half4 c = content.eval(q + float2(0.5, 0.5));
    float a = float(c.a);
    // No line here, and nothing that could fill a bare spot: no ink.
    if (a <= 0.0 && (hasCnt < 0.5 || gaps > 0.5)) {
        return half4(0.0);
    }
    float tt = 0.0;
    float core = 0.0;
    float light = 0.0;
    if (a > 0.0) {
        tt = min(1.0, float(c.r) / a);
        core = min(1.0, float(c.g) / a);
        light = min(1.0, float(c.b) / a);
    }
    // Where the line itself is, without a tilted line's outer rim: only there does pencil under the stroke build.
    float gate = a;

    // 2. Tilted parts: fewer pixels filled, in little clusters, with a ragged rim.
    if (hasTilt > 0.5 && a > 0.0 && tt > 0.0) {
        float rimFrom = tt >= 0.3333 ? 0.4706 : 0.2353;
        if (core < rimFrom - 0.01) {
            gate = 0.0;
        }
        float cell = 1.2 * dpr;
        float blk = max(1.0, floor(dpr + 0.5));
        float rimA = max(0.0, 1.0 - core / 0.25);
        float keep = 1.0 - tt * 0.5 - rimA * 0.35 * min(1.0, tt * 3.0);
        if (clumpy(p, nKeep, cell) >= keep) {
            a = 0.0;
        } else {
            if (rnd(floor((p + float2(0.5, 0.5)) / blk), nDark) <= 0.82) {
                a = a * (1.0 - tt * 0.5 * (0.6 + 0.4 * clumpy(p, nSpeck, cell)));
            }
            if (core < 0.25) {
                float rim = 1.0 - core / 0.25;
                a = a * (1.0 - tt * 0.6 * rim * (0.5 + 0.5 * clumpy(p, nRim, cell)));
            }
        }
    }

    // 3. A light touch: fewer pixels, and the ones left are fine single dots.
    if (hasFine > 0.5 && a > 0.0 && light > 0.0) {
        if (rnd(p, nFine) < light * 0.8) {
            a = 0.0;
        } else {
            a = a * (1.0 - light * 0.35);
        }
    }

    // 4. Paper grain.
    if (a > 0.0) {
        float ga = float(grain.eval(p + grainAt + float2(0.5, 0.5)).r);
        a = a * (1.0 - 0.4 * ga);
    }

    // 5. Going back over a spot fills its bare spots and darkens it a little; pencil that was
    //    under the stroke counts as passes too, where the stroke's own line is.
    float own = passes(p);
    float total = own;
    if (hasUnder > 0.5 && gate > 0.0) {
        float u = wasUnder(p);
        if (u < 1.0) {
            u = max(0.0, u * 2.0 - 1.0);
        }
        total = own + u * min(1.0, own) * gate;
    }
    float darker = 0.0;
    float solid = 0.0;
    if (hasCnt > 0.5) {
        float extra = max(0.0, total - 1.0) * ${PencilInk.PASS_RATE};
        if (extra > 0.05) {
            float g = clamp((extra - ${PencilInk.SOLID_FROM}) / (full - ${PencilInk.SOLID_FROM}), 0.0, 1.0);
            float chance = max(1.0 - pow(max(0.0, 1.0 - fillP), extra), g);
            if (a < 0.98 && (a > 0.0 || gaps < 0.5) && (chance >= 1.0 || rnd(p, nFill) < chance)) {
                a = max(a, 0.8431);
            }
            if (a > 0.0) {
                darker = a * min(1.0, extra * 0.4) * build;
                solid = g;
            }
        }
    }

    // 6. Opacity as holes: every pixel left is full color; fewer holes where the pencil passed more than once.
    if (hasHoles > 0.5 && a > 0.0) {
        float n = hasCnt > 0.5 ? max(1.0, total) : 1.0;
        float at = min(${PencilInk.HOLE_STEPS}.0, floor((n - 1.0) * ${PencilInk.PASS_RATE} * 8.0 + 0.5));
        float4 lv = float4(holes.eval(float2(at + 0.5, 0.5)));
        // Both parts at their top: the spot is full, and no pixel of it is a hole (item 569).
        if (lv.r < 0.999 || lv.g < 0.999) {
            float level = lv.r * 0.99610895 + lv.g * 0.0038910506;
            if (clumpy(p, nHole, dpr) >= level) {
                a = 0.0;
            }
        }
    }

    // 7. The darker second passes go over the line at 45%; the last of the build takes what is
    //    left of the way to full color, never in a hole.
    float had = a;
    a = a + (1.0 - a) * darker * 0.45;
    if (solid > 0.0 && had > 0.0) {
        a = a + (1.0 - a) * solid;
    }
    a = clamp(a, 0.0, 1.0);
    return half4(ink.rgb * half(a), half(a));
}
"""
}
