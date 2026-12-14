package com.atlvscw.slivernotes.note

import com.atlvscw.slivernotes.proto.BrushMix as BrushMixRecord
import com.atlvscw.slivernotes.proto.Stroke
import com.google.protobuf.ByteString
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Paint mixing for the Textured Paintbrush (master item 18.3.4, item 610), its own file, so
 * nothing in it is shared with the Smooth brush's mixing.
 *
 * 1. The brush carries 16 strips of paint across its width, all in the picked color when the pen
 *    comes down. Each strip picks up only what is under it.
 * 2. Every 6 dp of path (4 stamps), the 4 stamps' worth at once, each strip takes
 *    1 - e^(-distance / max(20 dp, 5.5 x width)) of the color under it, times how solid that paint
 *    is, times its own rate (70% to 130%, a new draw every stroke). Colors are a straight average.
 * 3. The first brush width keeps the new color; pickup eases in over the next 1.5 widths.
 * 4. Each stamp is laid in the strips' colors as they are where it lies, so a pixel takes its
 *    color from the stamp on top there and its place across that stamp.
 * 5. Where it lies over paint already on the page, its color is averaged with that paint: all
 *    new paint for the first 0.8 paint widths from where the pen came down, then easing to 55%
 *    new and 45% old over the next 2 widths. The paint under each strip is read at each pickup,
 *    and the strips' colors are laid already averaged with it, so the stroke looks the same under
 *    the pen, on its page and when reopened.
 * 6. The rows of strip colors are kept with the stroke, in the same record the Smooth brush uses,
 *    each row at its place along the path of stamps, so the note reopens exactly as drawn. A
 *    stroke that picked up nothing keeps none and draws as with mixing off.
 */
class TexturedMixer private constructor(
    color: Int,
    width: Float,
    private val ptPerDp: Float,
    /** The page's paint, while the stroke is written; null when drawn from a saved record. */
    private val under: PaintUnder?,
    /** A saved stroke's rows: places (points) and 16 colors each. */
    savedAt: FloatArray?,
    savedCols: IntArray?,
) {
    private val half = TexturedInk.stampWidth(width) / 2f
    private val step = STEP_DP * ptPerDp
    private val rateLen = max(20f * ptPerDp, 5.5f * width)
    private val paintWidth = width * 1.6f
    private val base = (0xFF shl 24) or (color and 0xFFFFFF)

    /** Each strip's own rate. */
    private val rate = FloatArray(LANES) { 0.7f + 0.6f * Random.nextFloat() }

    // The rows: where each starts along the path of stamps, and its 16 colors.
    private var rowAt = FloatArray(64)
    private var rowCols = IntArray(64 * LANES)
    private var rows = 0

    /** Whether any row differs from the picked color. */
    private var picked = false

    // While written: the strips' paint, the distance since the last pickup, the last stamp's place.
    private val lanes = FloatArray(LANES * 3)

    /** Where the pen came down, for the averaging with the paint under (5). */
    private var startX = 0f
    private var startY = 0f
    private var started = false

    // The paint under each strip at the last pickup: its color and how solid it is.
    private val underRgb = FloatArray(LANES * 3)
    private val underSolid = FloatArray(LANES)
    private var acc = 0f
    private var lastAlong = 0f

    /** Drawn from a saved record: the row in use. */
    private var at = 0

    // What [mark] kept, for [reset].
    private var mRows = 0
    private var mPicked = false
    private val mLanes = FloatArray(LANES * 3)
    private var mAcc = 0f
    private var mLast = 0f
    private var mAt = 0

    // The rows as the last update left them, tail included: what [write] keeps.
    private var doneAt = FloatArray(0)
    private var doneCols = IntArray(0)
    private var donePicked = false

    init {
        if (savedAt != null && savedCols != null) {
            for (r in savedAt.indices) addRow(savedAt[r], savedCols, r * LANES)
            picked = true
        } else {
            val br = ((base shr 16) and 0xFF).toFloat()
            val bg = ((base shr 8) and 0xFF).toFloat()
            val bb = (base and 0xFF).toFloat()
            for (j in 0 until LANES) {
                lanes[j * 3] = br
                lanes[j * 3 + 1] = bg
                lanes[j * 3 + 2] = bb
            }
            val cols = IntArray(LANES) { base }
            addRow(0f, cols, 0)
        }
    }

    private fun addRow(along: Float, cols: IntArray, off: Int) {
        if (rows == rowAt.size) {
            rowAt = rowAt.copyOf(rows * 2)
            rowCols = rowCols.copyOf(rows * 2 * LANES)
        }
        rowAt[rows] = along
        System.arraycopy(cols, off, rowCols, rows * LANES, LANES)
        rows++
    }

    /**
     * The row of colors a stamp at ([x], [y]), turned [degrees], lies in, [along] points along the
     * path of stamps. Called for every stamp in order.
     */
    fun rowFor(x: Float, y: Float, degrees: Float, along: Float): Int {
        if (under == null) {
            // From a saved record: the last row that starts at or before this stamp.
            while (at + 1 < rows && rowAt[at + 1] <= along + EPS) at++
            return at
        }
        if (!started) {
            startX = x
            startY = y
            started = true
        }
        acc += max(0f, along - lastAlong)
        lastAlong = along
        if (acc >= step) {
            pickUp(x, y, degrees, along)
            acc = 0f
        }
        return rows - 1
    }

    private val cols = IntArray(LANES)

    private fun pickUp(x: Float, y: Float, degrees: Float, along: Float) {
        val u = under ?: return
        val take = 1f - exp(-acc / rateLen)
        val z = ((along - paintWidth) / (paintWidth * 1.5f)).coerceIn(0f, 1f)
        val fresh = z * z * (3f - 2f * z)
        // How much of the paint under is mixed in where it lies (5).
        val gone = hypot(x - startX, y - startY)
        val zo = ((gone - paintWidth * 0.8f) / (paintWidth * 2f)).coerceIn(0f, 1f)
        val old = 0.45f * zo * zo * (3f - 2f * zo)
        underSolid.fill(0f)
        val rad = Math.toRadians(degrees.toDouble())
        val nx = -sin(rad).toFloat()
        val ny = cos(rad).toFloat()
        val s = u.scale
        val lw = 2f * half / LANES
        val r = max(1, (lw * 1.43f * s * 0.35f).roundToInt())
        val st = max(1, (r / 2f).roundToInt())
        // Nothing under the whole brush here: nothing to pick up.
        val cx0 = (x * s).roundToInt()
        val cy0 = (y * s).roundToInt()
        val far = (half * s).roundToInt() + r + 1
        val bare = u.bare(cx0 - far, cy0 - far, cx0 + far, cy0 + far)
        var changed = false
        if (!bare) for (j in 0 until LANES) {
            val o = ((j + 0.5f) / LANES - 0.5f) * 2f * half
            val cx = ((x + nx * o) * s).roundToInt()
            val cy = ((y + ny * o) * s).roundToInt()
            var sr = 0f
            var sg = 0f
            var sb = 0f
            var aw = 0f
            var tot = 0
            var yy = cy - r
            while (yy <= cy + r) {
                var xx = cx - r
                while (xx <= cx + r) {
                    if (u.inside(xx, yy)) {
                        tot++
                        val p = u.pixel(xx, yy)
                        val al = (p ushr 24) / 255f
                        if (al > 0.05f) {
                            sr += ((p shr 16) and 0xFF) * al
                            sg += ((p shr 8) and 0xFF) * al
                            sb += (p and 0xFF) * al
                            aw += al
                        }
                    }
                    xx += st
                }
                yy += st
            }
            if (aw <= 0f || tot == 0) continue
            val q = j * 3
            underRgb[q] = sr / aw
            underRgb[q + 1] = sg / aw
            underRgb[q + 2] = sb / aw
            underSolid[j] = aw / tot
            if (fresh <= 0f) continue
            val k = min(1f, take * rate[j]) * (aw / tot) * fresh
            lanes[q] += (sr / aw - lanes[q]) * k
            lanes[q + 1] += (sg / aw - lanes[q + 1]) * k
            lanes[q + 2] += (sb / aw - lanes[q + 2]) * k
        }
        val last = (rows - 1) * LANES
        for (j in 0 until LANES) {
            val q = j * 3
            // The strip's paint, laid averaged with the paint under it.
            val m = old * underSolid[j]
            val cr = lanes[q] + (underRgb[q] - lanes[q]) * m
            val cg = lanes[q + 1] + (underRgb[q + 1] - lanes[q + 1]) * m
            val cb = lanes[q + 2] + (underRgb[q + 2] - lanes[q + 2]) * m
            val c = (0xFF shl 24) or (cr.roundToInt().coerceIn(0, 255) shl 16) or
                (cg.roundToInt().coerceIn(0, 255) shl 8) or cb.roundToInt().coerceIn(0, 255)
            cols[j] = c
            if (c != rowCols[last + j]) changed = true
        }
        if (!changed) return
        addRow(along, cols, 0)
        if (!picked) for (c in cols) if (c != base) {
            picked = true
            break
        }
    }

    /** Keeps where things stand, before the stamps that can still change are laid. */
    fun mark() {
        mRows = rows
        mPicked = picked
        lanes.copyInto(mLanes)
        mAcc = acc
        mLast = lastAlong
        mAt = at
    }

    /**
     * The colors to lay the stamps in: 16 for each row, one row after another; null when nothing
     * was picked up, so the stroke draws plain. Also keeps the rows as they are for [write].
     */
    fun colors(): IntArray? {
        doneAt = rowAt.copyOf(rows)
        doneCols = rowCols.copyOf(rows * LANES)
        donePicked = picked
        return if (picked) doneCols else null
    }

    /** Puts back what [mark] kept: the rows laid since are dropped. */
    fun reset() {
        rows = mRows
        picked = mPicked
        mLanes.copyInto(lanes)
        acc = mAcc
        lastAlong = mLast
        at = mAt
    }

    /** Keeps the rows with the stroke; nothing when the brush picked up nothing. */
    fun write(b: Stroke.Builder) {
        val n = doneAt.size
        if (!donePicked || n < 2) return
        val record = BrushMixRecord.newBuilder()
        var before = (doneAt[0] * 100f).roundToInt()
        record.setStart(before)
        for (r in 1 until n) {
            val now = max(before, (doneAt[r] * 100f).roundToInt())
            record.addStep(now - before)
            before = now
        }
        val raw = ByteArray(n * LANES * 3)
        for (i in 0 until n * LANES) {
            val c = doneCols[i]
            raw[i * 3] = ((c shr 16) and 0xFF).toByte()
            raw[i * 3 + 1] = ((c shr 8) and 0xFF).toByte()
            raw[i * 3 + 2] = (c and 0xFF).toByte()
        }
        val d = Deflater(Deflater.BEST_SPEED)
        d.setInput(raw)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) {
            val got = d.deflate(buf)
            if (got <= 0 && d.needsInput()) break
            out.write(buf, 0, got)
        }
        d.end()
        record.setLanes(ByteString.copyFrom(out.toByteArray()))
        b.setMix(record.build())
    }

    companion object {
        const val LANES = 16

        /** A pickup every this much path, in dp: 4 stamps. */
        private const val STEP_DP = 6f

        /** How near a stamp must be to a saved row's place to take it, in points. */
        private const val EPS = 0.02f

        /** The most rows a saved stroke may carry. */
        private const val MAX_ROWS = 400_000

        /** A mixer for a stroke being written over the page's paint [under]. */
        fun live(color: Int, width: Float, ptPerDp: Float, under: PaintUnder): TexturedMixer =
            TexturedMixer(color, width, ptPerDp, under, null, null)

        /**
         * A saved stroke's record with only the rows marked in [used] (by their number in the
         * record), each at the place it had (item 661): for a stroke that holds only parts of
         * itself, whose other rows no stamp lies in any more. A stamp takes the last row at or
         * before its place, so every stamp left finds the row it had. Null when there is nothing
         * to leave out or the record cannot be read; the stroke then keeps its record whole.
         */
        fun cut(s: Stroke, used: BooleanArray): BrushMixRecord? {
            if (!s.paintMixing || !s.hasMix()) return null
            val record = s.mix
            val rows = record.stepCount + 1
            if (rows < 2 || rows > MAX_ROWS || used.size != rows) return null
            val keep = used.copyOf()
            var kept = 0
            for (k in keep) if (k) kept++
            if (kept == 0) return null
            if (kept == 1) {
                // A record holds two rows at least: the row after the one in use comes along
                // (no stamp left reaches it), or the row before it when it is the last.
                val only = keep.indexOf(true)
                keep[if (only + 1 < rows) only + 1 else only - 1] = true
                kept = 2
            }
            if (kept == rows) return null
            val raw = try {
                val out = ByteArray(rows * LANES * 3)
                val inf = Inflater()
                inf.setInput(record.lanes.toByteArray())
                var off = 0
                while (off < out.size && !inf.finished()) {
                    val got = inf.inflate(out, off, out.size - off)
                    if (got <= 0) break
                    off += got
                }
                inf.end()
                if (off != out.size) return null
                out
            } catch (e: Exception) {
                return null
            }
            val less = BrushMixRecord.newBuilder()
            val bytes = ByteArray(kept * LANES * 3)
            var o = 0
            var place = record.start
            var before = 0
            var first = true
            for (r in 0 until rows) {
                if (r > 0) place += record.getStep(r - 1)
                if (!keep[r]) continue
                if (first) less.setStart(place) else less.addStep(place - before)
                first = false
                before = place
                System.arraycopy(raw, r * LANES * 3, bytes, o, LANES * 3)
                o += LANES * 3
            }
            val d = Deflater(Deflater.BEST_SPEED)
            d.setInput(bytes)
            d.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!d.finished()) {
                val got = d.deflate(buf)
                if (got <= 0 && d.needsInput()) break
                out.write(buf, 0, got)
            }
            d.end()
            less.setLanes(ByteString.copyFrom(out.toByteArray()))
            return less.build()
        }

        /** The mixer for a saved stroke's kept rows; null when it has none or they cannot be read. */
        fun saved(s: Stroke, ptPerDp: Float): TexturedMixer? {
            if (!s.paintMixing || !s.hasMix()) return null
            val record = s.mix
            val rows = record.stepCount + 1
            if (rows < 2 || rows > MAX_ROWS) return null
            val raw = try {
                val out = ByteArray(rows * LANES * 3)
                val inf = Inflater()
                inf.setInput(record.lanes.toByteArray())
                var off = 0
                while (off < out.size && !inf.finished()) {
                    val got = inf.inflate(out, off, out.size - off)
                    if (got <= 0) break
                    off += got
                }
                inf.end()
                if (off != out.size) return null
                out
            } catch (e: Exception) {
                return null
            }
            val places = FloatArray(rows)
            var p = record.start
            for (r in 0 until rows) {
                if (r > 0) p += record.getStep(r - 1)
                places[r] = p / 100f
            }
            val cols = IntArray(rows * LANES) {
                (0xFF shl 24) or ((raw[it * 3].toInt() and 0xFF) shl 16) or
                    ((raw[it * 3 + 1].toInt() and 0xFF) shl 8) or (raw[it * 3 + 2].toInt() and 0xFF)
            }
            return TexturedMixer(s.color, s.width, ptPerDp, null, places, cols)
        }
    }
}
