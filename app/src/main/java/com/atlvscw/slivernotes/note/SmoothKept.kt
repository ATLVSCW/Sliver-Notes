package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.util.Log
import kotlin.math.ceil
import kotlin.math.floor

/** One Smooth Paintbrush stroke's painted picture, kept on the chip: where its top left is, in page pixels. */
internal class SmoothPicture(val bitmap: Bitmap, val x: Int, val y: Int, val bytes: Long)

/**
 * How a Smooth Paintbrush stroke was asked for (the page pixels to a point) and what came of
 * it: its kept picture, one being made, or none to be had ([SmoothKept]). A stroke has two of
 * these at most ([next]): the page at 100% and the sharp picture while it is zoomed in.
 */
internal class SmoothSeen(val px: Float) {
    /** When it was first asked for at this size ([System.nanoTime]). */
    val since = System.nanoTime()

    /** When it was last asked for. */
    var used = since
    var next: SmoothSeen? = null
    var kept: SmoothPicture? = null
    var making = false
    var off = false

    /** The stroke left its page, or this size gave way to another: a picture still being made is dropped. */
    var gone = false
}

/**
 * A finished Smooth Paintbrush stroke on its page is not worked out over and over (item 651),
 * the Textured brush's way in a copy of its own, so nothing is shared with it. The first times
 * the chip is asked for a stroke it is painted as before. Once the stroke has been on its page
 * a moment and is asked for again, the chip is set to paint the whole stroke, with its picked
 * up colors and less what the eraser took, into a picture of its own that stays on the chip;
 * nobody waits for it. From then on the stroke is only laid down from that picture, pixel for
 * pixel. Only where the caller asks for it ([InkShapes.draw] with keep), on a canvas of the
 * chip.
 */
internal object SmoothKept {
    /** The most pixels one kept picture may have; a larger stroke is worked out each time, as before. */
    private const val KEEP_PIXELS = 3_000_000L

    /** The fewest: a smaller stroke is worked out each time, which costs next to nothing. */
    private const val KEEP_LEAST = 10_000L

    /** The longest side of a kept picture, in pixels. */
    private const val KEEP_SIDE = 4096

    /** The most the kept pictures may take together on the chip, in bytes; the ones not used longest go first. */
    private const val KEPT_BYTES = 64L * 1024 * 1024

    /** The most kept pictures at once. */
    private const val KEPT_MOST = 300

    /** The most pictures being made at once. */
    private const val MAKING = 4

    /** How long a stroke must have been asked for at a size before it gets a picture: a quarter second, in nanoseconds. */
    private const val SETTLED = 250_000_000L

    /** The kept pictures, the one used last at the end. Everything here is touched only while holding it. */
    private val keptAll = LinkedHashMap<SmoothSeen, SmoothPicture>(16, 0.75f, true)
    private var keptBytes = 0L
    private var making = 0

    /** Waits for the chip to finish a picture, off the threads that draw. */
    private val keeper = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "smooth-kept").apply { isDaemon = true }
    }

    /** Memory is short: every kept picture is let go. A stroke asked for again later gets a new one. */
    fun lowMemory() {
        synchronized(keptAll) {
            for (seen in keptAll.keys) seen.kept = null
            keptAll.clear()
            keptBytes = 0L
        }
    }

    /** [shape] left its page: its pictures are let go. */
    fun letGo(shape: InkShape) {
        if (shape.seen == null) return
        synchronized(keptAll) {
            var s = shape.seen
            while (s != null) {
                forget(s)
                s = s.next
            }
            shape.seen = null
        }
    }

    /** Holding [keptAll]: [seen] is not asked for again. */
    private fun forget(seen: SmoothSeen) {
        seen.gone = true
        seen.kept = null
        keptAll.remove(seen)?.let { keptBytes -= it.bytes }
    }

    /**
     * Lays [shape] down from its kept picture. [canvas] is the chip's, sized to the outline's
     * numbers ([InkShapes.UNITS] of a point), at [scale] page pixels per point, the page's top
     * left at a whole pixel. False when there is no picture (yet): the stroke is then painted
     * as before. [fill] is the calling thread's paint.
     */
    fun lay(canvas: Canvas, shape: InkShape, scale: Float, fill: Paint): Boolean {
        if (!(scale > 0f) || !scale.isFinite()) return false
        val kept = keptFor(shape, scale, fill) ?: return false
        val n = canvas.save()
        canvas.scale(InkShapes.UNITS / scale, InkShapes.UNITS / scale)
        canvas.drawBitmap(kept.bitmap, kept.x.toFloat(), kept.y.toFloat(), null)
        canvas.restoreToCount(n)
        return true
    }

    /** The kept picture of [shape] at [px] page pixels per point, or null when there is none (yet). */
    private fun keptFor(shape: InkShape, px: Float, fill: Paint): SmoothPicture? {
        val seen: SmoothSeen
        val bx = floor(shape.left * px).toInt() - 1
        val by = floor(shape.top * px).toInt() - 1
        val w = ceil(shape.right * px).toInt() + 1 - bx
        val h = ceil(shape.bottom * px).toInt() + 1 - by
        synchronized(keptAll) {
            val now = System.nanoTime()
            val first = shape.seen
            val second = first?.next
            val s = when {
                first == null -> null
                first.px == px -> first
                second != null && second.px == px -> second
                else -> null
            }
            if (s == null) {
                // Asked for at a new size. A stroke keeps two sizes; a third takes the place of
                // the one not asked for longest.
                val fresh = SmoothSeen(px)
                if (first == null) {
                    shape.seen = fresh
                } else if (second == null) {
                    first.next = fresh
                } else if (first.used <= second.used) {
                    forget(first)
                    second.next = fresh
                    shape.seen = second
                } else {
                    forget(second)
                    first.next = fresh
                }
                return null
            }
            s.used = now
            s.kept?.let {
                keptAll[s]
                return it
            }
            if (s.off || s.making || making >= MAKING) return null
            if (now - s.since < SETTLED) return null
            val pixels = w.toLong() * h
            if (w <= 0 || h <= 0 || w > KEEP_SIDE || h > KEEP_SIDE || pixels > KEEP_PIXELS || pixels < KEEP_LEAST) {
                s.off = true
                return null
            }
            s.making = true
            making++
            seen = s
        }
        try {
            makeKept(shape, seen, bx, by, w, h, px, fill)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "A Smooth stroke's picture is not kept", e)
            synchronized(keptAll) {
                seen.off = true
                seen.making = false
                making--
            }
        }
        return null
    }

    /** Sets the chip to paint the whole of [shape] into a picture of its own; [seen] gets it when it is done. */
    private fun makeKept(shape: InkShape, seen: SmoothSeen, bx: Int, by: Int, w: Int, h: Int, px: Float, fill: Paint) {
        val buffer = HardwareBuffer.create(
            w, h, HardwareBuffer.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareBufferRenderer(buffer)
        val root = RenderNode("smooth kept")
        var asked = false
        try {
            root.setPosition(0, 0, w, h)
            renderer.setContentRoot(root)
            val rc = root.beginRecording(w, h)
            try {
                rc.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                rc.translate(-bx.toFloat(), -by.toFloat())
                rc.scale(px / InkShapes.UNITS, px / InkShapes.UNITS)
                InkShapes.brushOnce(rc, shape, fill)
            } finally {
                root.endRecording()
            }
            renderer.obtainRenderRequest().draw(keeper) { result ->
                var picture: Bitmap? = null
                try {
                    val fence = result.fence
                    try {
                        fence.awaitForever()
                    } finally {
                        fence.close()
                    }
                    if (result.status == HardwareBufferRenderer.RenderResult.SUCCESS) {
                        // The picture stays on the chip; it holds on to the chip's memory itself.
                        picture = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
                    }
                } catch (e: Throwable) {
                    Log.w("SliverNotes", "A Smooth stroke's picture was not made", e)
                } finally {
                    try {
                        renderer.close()
                    } catch (e: Exception) {
                        Log.w("SliverNotes", "The Smooth brush's painter did not close", e)
                    }
                    root.discardDisplayList()
                    buffer.close()
                }
                synchronized(keptAll) {
                    making--
                    seen.making = false
                    val made = picture
                    if (made == null) {
                        seen.off = true
                    } else if (!seen.gone) {
                        val kept = SmoothPicture(made, bx, by, w.toLong() * h * 4L)
                        seen.kept = kept
                        keptAll[seen] = kept
                        keptBytes += kept.bytes
                        // Over a limit: the ones not used longest are let go. They are not asked for again.
                        val all = keptAll.entries.iterator()
                        while ((keptBytes > KEPT_BYTES || keptAll.size > KEPT_MOST) && keptAll.size > 1 && all.hasNext()) {
                            val old = all.next()
                            if (old.key === seen) continue
                            keptBytes -= old.value.bytes
                            old.key.kept = null
                            old.key.off = true
                            all.remove()
                        }
                    }
                }
            }
            asked = true
        } finally {
            if (!asked) {
                try {
                    renderer.close()
                } catch (e: Exception) {
                    Log.w("SliverNotes", "The Smooth brush's painter did not close", e)
                }
                root.discardDisplayList()
                buffer.close()
            }
        }
    }
}
