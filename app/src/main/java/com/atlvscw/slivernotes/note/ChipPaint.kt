package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Finished ink painted by the graphics chip (item 527). The drawing is handed over as a list of
 * steps, the chip paints it into a picture of its own, and that picture is brought back as a
 * plain one, so everything that keeps, repairs or reads a page's picture works as before.
 *
 * The chip's painters are kept and used again (item 531), so only the first box of a size pays
 * for making one.
 *
 * Whoever asks must be ready for no picture coming back (no memory, a box too big for the chip,
 * the chip not answering): the ink is then painted the old way, so no stroke is ever lost.
 */
object ChipPaint {
    /** The longest side the chip is asked to paint, in pixels. */
    private const val MAX_SIDE = 4096

    /** After this many failures the chip is not asked again until the app starts anew. */
    private const val MAX_FAILURES = 3

    /** Kept painters' sides are rounded up to this, so one painter serves many box sizes. */
    private const val STEP = 128

    /** The most the kept painters' pictures may take together, in bytes. */
    private const val KEPT_BYTES = 64L * 1024 * 1024

    @Volatile
    private var failures = 0

    private val direct = Executor { it.run() }

    private class Answer {
        @Volatile
        var result: HardwareBufferRenderer.RenderResult? = null
    }

    /**
     * A painter kept for reuse (item 531): the chip's picture, the painter that paints into it and
     * the list of steps, made once and used again, the reference app's way, instead of new ones
     * for every box.
     */
    private class Painter(val w: Int, val h: Int) {
        val buffer: HardwareBuffer = HardwareBuffer.create(
            w, h, HardwareBuffer.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareBufferRenderer(buffer)
        val node = RenderNode("ink").also {
            it.setPosition(0, 0, w, h)
            renderer.setContentRoot(it)
        }
        val bytes get() = w.toLong() * h * 4

        fun close() {
            try {
                renderer.close()
            } catch (e: Exception) {
                Log.w("SliverNotes", "The chip's painter did not close", e)
            }
            node.discardDisplayList()
            buffer.close()
        }
    }

    /** The kept painters, the one used last at the end. Ink thread only, as [paint]. */
    private val kept = ArrayList<Painter>()

    /** A kept painter of [w] by [h] (already rounded up), or a new one, keeping the total small. */
    private fun painterOf(w: Int, h: Int): Painter {
        // Item 537: a reused painter's picture sometimes still showed its last drawing (a square
        // of another note's paint, on Builds 363 to 365), though it is wiped before each drawing.
        // A new painter costs about 2 ms, so every drawing gets a new one again and it is closed
        // once its picture is brought back ([paint]).
        val made = Painter(w, h)
        kept.add(made)
        var total = kept.sumOf { it.bytes }
        while (total > KEPT_BYTES && kept.size > 1) {
            val old = kept.removeAt(0)
            total -= old.bytes
            old.close()
        }
        return made
    }

    /** Lets go of every kept painter, after a failure or when memory is short. */
    @Synchronized
    fun release() {
        for (p in kept) p.close()
        kept.clear()
    }

    private fun up(v: Int) = min(MAX_SIDE, (v + STEP - 1) / STEP * STEP)

    /**
     * A see-through picture with whatever [draw] draws, painted by the chip, in its top left
     * [w] by [h] pixels. The picture may be larger than asked (painters are reused); only that
     * top left part holds the drawing, so whoever asks lays down only that part. [draw]'s canvas
     * has its origin at the picture's top left. Everything it is given to draw must stay as it is
     * until this returns. Null when the chip could not paint it.
     */
    @Synchronized
    fun paint(w: Int, h: Int, draw: (Canvas) -> Unit): Bitmap? {
        if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE || failures >= MAX_FAILURES) return null
        try {
            val painter = painterOf(up(w), up(h))
            val node = painter.node
            val canvas = node.beginRecording(painter.w, painter.h)
            try {
                // The chip's picture still holds the last drawing: it is wiped first.
                canvas.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                canvas.clipRect(0, 0, w, h)
                draw(canvas)
            } finally {
                node.endRecording()
            }
            val answer = Answer()
            val done = CountDownLatch(1)
            painter.renderer.obtainRenderRequest().draw(direct) { result ->
                answer.result = result
                done.countDown()
            }
            if (!done.await(5, TimeUnit.SECONDS)) return failed("the chip did not answer")
            val result = answer.result ?: return failed("the chip gave no answer")
            val fence = result.fence
            try {
                fence.awaitForever()
            } finally {
                fence.close()
            }
            if (result.status != HardwareBufferRenderer.RenderResult.SUCCESS) return failed("the chip could not paint")
            val hard = Bitmap.wrapHardwareBuffer(painter.buffer, ColorSpace.get(ColorSpace.Named.SRGB))
                ?: return failed("the chip's picture could not be read")
            val soft = hard.copy(Bitmap.Config.ARGB_8888, false)
            hard.recycle()
            if (soft == null) return failed("the chip's picture could not be brought back")
            // Once its picture is brought back, the painter is closed (item 537).
            kept.remove(painter)
            painter.close()
            return soft
        } catch (e: OutOfMemoryError) {
            Log.w("SliverNotes", "No memory for the chip to paint ink", e)
            release()
            return null
        } catch (e: Exception) {
            return failed(e.toString())
        }
    }

    private fun failed(why: String): Bitmap? {
        failures++
        release()
        Log.w("SliverNotes", "Ink painted the old way: $why")
        return null
    }
}
