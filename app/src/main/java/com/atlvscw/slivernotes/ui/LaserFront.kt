package com.atlvscw.slivernotes.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.util.Log
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/*
 * The Laser pointer's marks on the pens' fast layer (item 761; the designer: the laser pointer
 * was too slow, it should be drawn by the graphics chip). Its own file, so no pen's drawing is
 * shared with it.
 *
 * The look is the one [LaserLook] gives: three passes (the wide glow, the colored body, the
 * solid middle), each drawn plain and whole, then blurred and made see-through once, by the
 * chip. Only the way it reaches the screen differs. At each pen move only a small box round
 * what changed is drawn again, from the pieces of the marks that reach it; the box is painted
 * out of sight and put down in one go, so it is never seen wiped. Marks already on the layer
 * are left alone.
 */

/** One update of the laser's marks: the box to draw again and the pieces that reach it. */
internal class LaserShot(
    /** Clear the whole layer first. */
    val clearAll: Boolean,
    /** The box to draw again, in the layer's pixels. */
    val l: Int,
    val t: Int,
    val r: Int,
    val b: Int,
    /**
     * The zoom and where the pages' area starts on the layer. The marks are kept in the pages'
     * area's own measures, as the pen gives them; the layer turns its canvas the very same way
     * the pages themselves are shown, so a mark sits under the pen at any zoom.
     */
    val zoom: Float,
    val shiftX: Float,
    val shiftY: Float,
    /** What is drawn for each pass, in the marks' own measures: the box and the ink around it that can reach into it. */
    val nl: Int,
    val nt: Int,
    val nr: Int,
    val nb: Int,
    /** The width of the marks shown, for the glow's blur. */
    val widthPx: Float,
    val marks: List<Mark>,
) {
    class Mark(val color: Int?, val widthPx: Float, val runPx: Float, val bits: List<Bit>)

    /** One piece of a mark, as it was when the update was made. [color]: Rainbow's, at its middle. */
    class Bit(
        val path: Path,
        val sx: Float,
        val sy: Float,
        val ex: Float,
        val ey: Float,
        val startD: Float,
        val endD: Float,
        val color: Int,
    )
}

internal object LaserFront {
    /** The chip could not draw the marks: from the next mark on they are drawn the old way. */
    @Volatile var broken = false

    /**
     * What changed under the pen since the last update, as one box and the pieces of every mark
     * that reach it. [w] and [h]: the layer's size. Null when nothing changed. Main thread.
     */
    fun shot(
        marks: List<LaserMark>, live: LaserMark, clearAll: Boolean, w: Int, h: Int,
        zoom: Float, shiftX: Float, shiftY: Float,
    ): LaserShot? {
        if (!live.dirtyAny) return null
        live.dirtyAny = false
        if (zoom <= 0f) return null
        // The widest pass reaches one width to each side; its blur about 1.4 widths more.
        val pad = ceil(live.widthPx * 2.5f) + 4f
        // The box on the layer, in whole pixels: what changed, through the zoom.
        val l = max(0, floor(shiftX + (live.dirtyL - pad) * zoom).toInt() - 1)
        val t = max(0, floor(shiftY + (live.dirtyT - pad) * zoom).toInt() - 1)
        val r = min(w, ceil(shiftX + (live.dirtyR + pad) * zoom).toInt() + 1)
        val b = min(h, ceil(shiftY + (live.dirtyB + pad) * zoom).toInt() + 1)
        if (r <= l || b <= t) return null
        return box(marks, live, clearAll, l, t, r, b, zoom, shiftX, shiftY, pad, live.widthPx)
    }

    /** One box on the layer, with the pieces of every mark that reach it. */
    private fun box(
        marks: List<LaserMark>, live: LaserMark?, clearAll: Boolean, l: Int, t: Int, r: Int, b: Int,
        zoom: Float, shiftX: Float, shiftY: Float, pad: Float, widthPx: Float,
    ): LaserShot {
        // The same box in the marks' own measures, and the ink around it that can reach into it.
        val nl = floor((l - shiftX) / zoom - pad).toInt() - 1
        val nt = floor((t - shiftY) / zoom - pad).toInt() - 1
        val nr = ceil((r - shiftX) / zoom + pad).toInt() + 1
        val nb = ceil((b - shiftY) / zoom + pad).toInt() + 1
        val out = ArrayList<LaserShot.Mark>()
        for (m in marks) if (m !== live) take(m, nl, nt, nr, nb)?.let { out += it }
        if (live != null) take(live, nl, nt, nr, nb)?.let { out += it }
        return LaserShot(clearAll, l, t, r, b, zoom, shiftX, shiftY, nl, nt, nr, nb, widthPx, out)
    }

    /**
     * Every mark again, from nothing: the layer lost its picture (its size changed under the
     * marks, or something else cleared it) while the marks are still meant to show. The part of
     * the layer the marks cover, in boxes of at most [ALL_TILE] pixels a side so no box is too
     * big for the chip; the first one clears the layer. Main thread.
     */
    fun all(
        marks: List<LaserMark>, live: LaserMark?, w: Int, h: Int,
        zoom: Float, shiftX: Float, shiftY: Float, widthPx: Float,
    ): List<LaserShot> {
        if (zoom <= 0f || w <= 0 || h <= 0) return emptyList()
        var any = false
        var minX = 0f
        var minY = 0f
        var maxX = 0f
        var maxY = 0f
        fun reach(p: LaserMark.Piece) {
            if (!any) {
                minX = p.left; minY = p.top; maxX = p.right; maxY = p.bottom
                any = true
                return
            }
            if (p.left < minX) minX = p.left
            if (p.top < minY) minY = p.top
            if (p.right > maxX) maxX = p.right
            if (p.bottom > maxY) maxY = p.bottom
        }
        for (m in marks) {
            for (p in m.pieces) reach(p)
            m.open?.let { reach(it) }
        }
        if (live != null && marks.none { it === live }) {
            for (p in live.pieces) reach(p)
            live.open?.let { reach(it) }
        }
        live?.dirtyAny = false
        val pad = ceil(widthPx * 2.5f) + 4f
        val out = ArrayList<LaserShot>()
        if (!any) {
            // Nothing to draw: only the clearing.
            out += LaserShot(true, 0, 0, 0, 0, zoom, shiftX, shiftY, 0, 0, 0, 0, widthPx, emptyList())
            return out
        }
        val l = max(0, floor(shiftX + (minX - pad) * zoom).toInt() - 1)
        val t = max(0, floor(shiftY + (minY - pad) * zoom).toInt() - 1)
        val r = min(w, ceil(shiftX + (maxX + pad) * zoom).toInt() + 1)
        val b = min(h, ceil(shiftY + (maxY + pad) * zoom).toInt() + 1)
        var y = t
        while (y < b) {
            val y2 = min(b, y + ALL_TILE)
            var x = l
            while (x < r) {
                val x2 = min(r, x + ALL_TILE)
                out += box(marks, live, out.isEmpty(), x, y, x2, y2, zoom, shiftX, shiftY, pad, widthPx)
                x = x2
            }
            y = y2
        }
        if (out.isEmpty()) out += LaserShot(true, 0, 0, 0, 0, zoom, shiftX, shiftY, 0, 0, 0, 0, widthPx, emptyList())
        return out
    }

    /** The side of one box when every mark is drawn again ([all]), in the layer's pixels. */
    private const val ALL_TILE = 1024

    /** The pieces of [m] whose ink can reach the area given. */
    private fun take(m: LaserMark, l: Int, t: Int, r: Int, b: Int): LaserShot.Mark? {
        val w = m.widthPx
        val bits = ArrayList<LaserShot.Bit>()
        for (p in m.pieces) {
            if (p.right + w < l || p.left - w > r || p.bottom + w < t || p.top - w > b) continue
            bits += LaserShot.Bit(p.path, p.start.x, p.start.y, p.end.x, p.end.y, p.startD, p.endD, p.color)
        }
        val o = m.open
        if (o != null && m.points.isNotEmpty() && !(o.right + w < l || o.left - w > r || o.bottom + w < t || o.top - w > b)) {
            // The piece still growing: a copy, as it goes on changing under the pen.
            val end = m.points.last()
            val color = if (m.color == null) LaserLook.rainbowAt((o.startD + m.length) / 2f, m.runPx) else 0
            bits += LaserShot.Bit(Path(o.path), o.start.x, o.start.y, end.x, end.y, o.startD, m.length, color)
        }
        return if (bits.isEmpty()) null else LaserShot.Mark(m.color, w, m.runPx, bits)
    }

    // ---- The layer's own thread from here on ----

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** Lays the finished box over what the layer shows, in place of it. */
    private val whole = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    /** Draws one update on the layer. */
    fun draw(canvas: Canvas, s: LaserShot) {
        if (s.clearAll) canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        if (s.r <= s.l || s.b <= s.t) return
        val count = canvas.save()
        try {
            val l = s.l.toFloat()
            val t = s.t.toFloat()
            val r = s.r.toFloat()
            val b = s.b.toFloat()
            canvas.clipRect(l, t, r, b)
            canvas.saveLayer(l, t, r, b, whole)
            // The marks' own measures from here on: moved and turned by the zoom as the pages are.
            canvas.translate(s.shiftX, s.shiftY)
            canvas.scale(s.zoom, s.zoom)
            // A little more than the box is drawn for each pass, so the blur inside the box
            // finds the same ink around it that the whole mark would give it.
            val nl = s.nl
            val nt = s.nt
            val nr = s.nr
            val nb = s.nb
            for (pass in 0..2) {
                val node = RenderNode("laser")
                node.setPosition(nl, nt, nr, nb)
                val rc = node.beginRecording(nr - nl, nb - nt)
                try {
                    rc.translate(-nl.toFloat(), -nt.toFloat())
                    for (m in s.marks) drawPass(rc, m, pass)
                } finally {
                    node.endRecording()
                }
                val blur = s.widthPx * LaserLook.PASS_BLUR[pass]
                if (blur >= 0.5f) node.setRenderEffect(RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL))
                node.setAlpha(LaserLook.PASS_ALPHA[pass])
                // The node is let go by the layer's own list of steps once that is drawn.
                canvas.drawRenderNode(node)
            }
        } catch (e: Throwable) {
            broken = true
            Log.w("SliverNotes", "The Laser pointer is drawn the old way: the chip could not draw its marks", e)
        } finally {
            canvas.restoreToCount(count)
        }
    }

    /**
     * One pass of one mark's pieces, plain and opaque, the way [LaserLook.drawPass] draws the
     * whole mark. One color: every piece with round ends, which cover each other exactly as the
     * whole line's round corners do. Rainbow: round ends first, one color a piece, then flat
     * ends on top, each piece running from the rainbow's color at its start into the color at
     * its end.
     */
    private fun drawPass(c: Canvas, m: LaserShot.Mark, pass: Int) {
        paint.strokeWidth = m.widthPx * LaserLook.PASS_WIDTH[pass]
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = null
        val color = m.color
        if (color != null) {
            paint.color = color
            for (bit in m.bits) c.drawPath(bit.path, paint)
            return
        }
        for (bit in m.bits) {
            paint.color = bit.color
            c.drawPath(bit.path, paint)
        }
        paint.strokeCap = Paint.Cap.BUTT
        for (bit in m.bits) {
            if (hypot(bit.ex - bit.sx, bit.ey - bit.sy) >= 0.5f) {
                paint.shader = LinearGradient(
                    bit.sx, bit.sy, bit.ex, bit.ey,
                    LaserLook.rainbowAt(bit.startD, m.runPx), LaserLook.rainbowAt(bit.endD, m.runPx), Shader.TileMode.CLAMP,
                )
            } else {
                paint.color = bit.color
            }
            c.drawPath(bit.path, paint)
            paint.shader = null
        }
        paint.strokeCap = Paint.Cap.ROUND
    }
}
