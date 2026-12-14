package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.util.Log
import com.atlvscw.slivernotes.proto.Stroke
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The Textured Paintbrush's ink (master item 18.3.2), its own file, so nothing in it is shared
 * with any other pen. Built as the Paintbrush of the pen test page is, with its numbers:
 *
 * 1. Width: the Paintbrush's width for the size, wider toward the top of the slider
 *    (times 1 + 0.8 x (level / 100) squared). That width is saved as the stroke's width. No
 *    pressure, no tilt and no taper (the designer).
 * 2. The stamp: one round stamp of on/off specks ([stampOf]), the same one for the whole stroke,
 *    1.6 x 1.15 / 1.3 widths across.
 * 3. A stamp every 1.5 dp along the path, each at half strength or more ([strength]), so stamps
 *    over each other build up; each is turned to point along the stroke and drawn a little longer across it on
 *    straight runs ([TexturedLayout]).
 * 4. Pen-down lays 4 stamps in one fixed pattern; a tap lays 10 more.
 * 5. The hidden paper grain ([paper]): a fixed pattern pinned to the page takes bites out of
 *    thin paint, so the fringe shows a fine weave and going over it again fills it in. It is
 *    pinned to the page itself (one screen pixel at 100% to a value), not to the screen's pixels, so the paint
 *    looks the same under the pen, on its page and at every zoom (the designer).
 * 6. At 100% opacity the middle of a stroke is fully solid (the designer). Where the brush's
 *    core came back over a spot in the same stroke ([TexturedPasses]) the thin paint there
 *    fills in to solid too. All of it times the stroke's opacity.
 *
 * The stamps are laid as a plain picture of how much paint each pixel has; the grain, the
 * build-up and the color are then worked out for every pixel. The graphics chip does that
 * wherever it paints (a page's picture, the live stroke); everywhere else the same sums are done
 * here, so both look the same.
 *
 * Every stamp is a real stamp. All the stamps of a stroke that reach into the part being
 * painted are handed to the chip together, as one batch of squares ([layStamps]), not one
 * stamp at a time; with Paint mixing, each stamp carries its own strip colors.
 *
 * A finished stroke is not worked out over and over (item 636): the second time the chip is
 * asked for the same stroke, its whole painted picture is made on the chip and kept there
 * ([keptFor]); from then on the stroke is only laid down from that picture.
 */
object TexturedInk {
    /** LineStyle.BRUSH_TEXTURED in the page file. */
    const val STYLE = 4

    /** A stamp's width, in stroke widths. */
    private const val STAMP = 1.6f * 1.15f / 1.3f

    /** The share of a stamp's middle that is specks. */
    private const val SPECKS = 0.46f

    /**
     * How strong each stamp is laid for a stamp [d] wide, 0.5 to 1. Half strength is enough for
     * a wide brush, where many stamps lie over each other. A thin brush has few, so each one is
     * laid stronger, until the middle of the stroke is solid (the designer: at 100% opacity the
     * paint is fully opaque).
     */
    fun strength(d: Float, ptPerDp: Float): Float {
        val over = max(1f, d / (1.5f * ptPerDp))
        return ((1f - 0.01f.pow(1f / over)) / SPECKS).coerceIn(0.5f, 1f)
    }

    /** The screen's pixels to a dp, set when the app starts. */
    @Volatile
    var pxPerDp = 2f

    /**
     * One paper value covers this much of the page, in points: one screen pixel with the page at
     * 100% (the designer: the grain was a third coarser than the pen test page's and its values
     * fell between the screen's pixels, so it looked soft). Still pinned to the page.
     */
    fun paperStep(ptPerDp: Float): Float = ptPerDp / pxPerDp.coerceIn(1f, 4f)

    fun isTextured(s: Stroke): Boolean = s.tool == Pens.BRUSH && s.styleValue == STYLE

    /** The Textured brush's width in points for [level] (1 to 100). */
    fun widthPt(level: Int, ptPerDp: Float): Float {
        val l = level.coerceIn(1, 100) / 100f
        return Pens.widthDp(Pens.BRUSH, level) * (1f + 0.8f * l * l) * ptPerDp
    }

    /** How wide a stamp is for a stroke [width] wide, in points. */
    fun stampWidth(width: Float): Float = width * STAMP

    /** How far the ink can reach from the stroke's points, in points. */
    fun reach(width: Float, ptPerDp: Float): Float = stampWidth(width) * 0.66f + 5f * ptPerDp

    /** Half the ink's width at every point, for the eraser: where the paint is thick. */
    fun half(width: Float): Float = stampWidth(width) * 0.575f

    /** How many specks across the stamp has for a stroke [width] wide: 16 to 96, so specks stay about half a dp. */
    private fun cells(width: Float, ptPerDp: Float): Int {
        val paintDp = width * 1.6f / ptPerDp
        return 16 * (min(5, floor(paintDp * 1.15f / 8f).toInt()) + 1)
    }

    private fun hash(a: Int, b: Int): Float {
        var q = a * 374761393 + b * 668265263
        q = (q xor (q ushr 13)) * 1274126177
        return ((q xor (q ushr 16)).toLong() and 0xFFFFFFFFL) / 4294967296f
    }

    private val stamps = arrayOfNulls<Bitmap>(7)

    /**
     * The stamp [r] specks across: white specks, on or off. About 46% at the center, easing to
     * 34% at 85% of the radius, then down to 11% at the rim, nothing past it. A speck next to one
     * already placed is kept only 58% of the time, so there are no clumps or holes.
     */
    private fun stampOf(r: Int): Bitmap {
        val slot = (r / 16).coerceIn(1, 6)
        synchronized(stamps) {
            stamps[slot]?.let { return it }
            val keep = 0.58f
            val on = BooleanArray(r * r)
            val px = IntArray(r * r)
            for (y in 0 until r) for (x in 0 until r) {
                val dx = (x + 0.5f) / r * 2f - 1f
                val dy = (y + 0.5f) / r * 2f - 1f
                val rad = hypot(dx, dy)
                if (rad > 1f) continue
                val d = if (rad < 0.85f) 0.46f - 0.14f * rad else 0.341f - (0.341f - 0.11f) * (rad - 0.85f) / 0.15f
                var p = min(1f, d / (1f - 2f * d * (1f - keep)))
                if ((x > 0 && on[y * r + x - 1]) || (y > 0 && on[(y - 1) * r + x])) p *= keep
                if (hash(x + r * 131, y + r * 17) < p) {
                    on[y * r + x] = true
                    px[y * r + x] = -1
                }
            }
            val b = Bitmap.createBitmap(px, r, r, Bitmap.Config.ARGB_8888)
            stamps[slot] = b
            return b
        }
    }

    /** The stamp for a stroke [width] wide. */
    fun stampFor(width: Float, ptPerDp: Float): Bitmap = stampOf(cells(width, ptPerDp))

    /** A saved stroke's stamps and the box around its ink, or null when it has no points. */
    fun stampsOf(s: Stroke, ptPerDp: Float): TexturedStamps? {
        if (s.width <= 0f) return null
        val (xs, ys) = BrushInk.pointsOf(s)
        if (xs.isEmpty()) return null
        // With Paint mixing on, the colors it picked up, kept with the stroke.
        val mixer = TexturedMixer.saved(s, ptPerDp)
        val layout = TexturedLayout(s.width, ptPerDp, areaOf(xs, ys, xs.size, s.width, ptPerDp), mixer)
        // A stroke the area eraser left only parts of is laid part by part (item 661).
        val stamps = if (hasParts(s, xs.size)) layout.updateParts(xs, ys, s.partsList, if (s.hasCounts()) s.counts else null)
        else layout.update(xs, ys, xs.size)
        return stamps.also { it.finished = true }
    }

    /** Whether the stroke holds only parts of itself, and they add up to its [points]. */
    fun hasParts(s: Stroke, points: Int): Boolean {
        if (s.partsCount == 0) return false
        var sum = 0L
        for (p in s.partsList) {
            if (p.points < 1) return false
            sum += p.points
        }
        return sum == points.toLong()
    }

    /**
     * A saved stroke's stamps without its colors, from its points [xs], [ys]: where each one
     * lies, as [stampsOf] lays them. [marks], when given, takes the brush's state at every pen
     * reading that was used ([TexturedLayout.Mark]). A whole stroke is laid as one part here.
     */
    internal fun stampsPlain(s: Stroke, xs: FloatArray, ys: FloatArray, ptPerDp: Float, marks: ArrayList<TexturedLayout.Mark>?): TexturedStamps {
        val layout = TexturedLayout(s.width, ptPerDp, areaOf(xs, ys, xs.size, s.width, ptPerDp))
        layout.marks = marks
        val parts = if (hasParts(s, xs.size)) s.partsList
        else listOf(com.atlvscw.slivernotes.proto.BrushPart.newBuilder().setPoints(xs.size).setFirst(true).build())
        return layout.updateParts(xs, ys, parts, null)
    }

    /**
     * The pass counts of a saved stroke over the box [l], [t] to [r], [b] (in points), as the
     * page file keeps them; null when no spot in it was passed twice.
     */
    internal fun countsOf(s: Stroke, ptPerDp: Float, l: Float, t: Float, r: Float, b: Float): com.atlvscw.slivernotes.proto.UnderMap? {
        val (xs, ys) = BrushInk.pointsOf(s)
        if (xs.isEmpty()) return null
        if (hasParts(s, xs.size)) {
            if (!s.hasCounts()) return null
            val passes = TexturedPasses(s.width, ptPerDp, areaOf(xs, ys, xs.size, s.width, ptPerDp))
            return if (passes.load(s.counts)) passes.cropped(l, t, r, b) else null
        }
        val passes = TexturedPasses(s.width, ptPerDp, areaOf(xs, ys, xs.size, s.width, ptPerDp))
        passes.walk(xs, ys, xs.size)
        return passes.cropped(l, t, r, b)
    }

    /** The box around the first [n] points and their ink: left, top, right, bottom, in points. */
    fun areaOf(xs: FloatArray, ys: FloatArray, n: Int, width: Float, ptPerDp: Float): FloatArray {
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            x0 = min(x0, xs[i])
            y0 = min(y0, ys[i])
            x1 = max(x1, xs[i])
            y1 = max(y1, ys[i])
        }
        val pad = reach(width, ptPerDp)
        return floatArrayOf(x0 - pad, y0 - pad, x1 + pad, y1 + pad)
    }

    /** The paper pattern repeats every this many pixels, both ways. */
    private const val PAPER = 600

    @Volatile
    private var paperValues: ByteArray? = null

    private fun noise(x: Float, y: Float, wrap: Int): Float {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val fx = x - xi
        val fy = y - yi
        val sx = fx * fx * (3f - 2f * fx)
        val sy = fy * fy * (3f - 2f * fy)
        val xa = Math.floorMod(xi, wrap)
        val xb = Math.floorMod(xi + 1, wrap)
        val ya = Math.floorMod(yi, wrap)
        val yb = Math.floorMod(yi + 1, wrap)
        val a = hash(xa, ya) + (hash(xb, ya) - hash(xa, ya)) * sx
        val b = hash(xa, yb) + (hash(xb, yb) - hash(xa, yb)) * sx
        return a + (b - a) * sy
    }

    /**
     * The hidden paper (item 18.3.2, 7): one value for every [paperStep] of a 600 x 600 square that
     * repeats over the page, 0 to 255 for 0 to 1. Mostly fine grain, with a weave along the
     * page's two directions about every 7.6 values; average 0.57, never below 0.08. Always the
     * same pattern, never saved in a note, never shown by itself.
     */
    fun paper(): ByteArray {
        paperValues?.let { return it }
        synchronized(stamps) {
            paperValues?.let { return it }
            val out = ByteArray(PAPER * PAPER)
            // 79 waves in 600 pixels: 7.6 pixels each, and the square's edges meet.
            val k = (2.0 * Math.PI * 79.0 / PAPER).toFloat()
            val lattice = (PAPER / 1.5f).roundToInt()
            for (y in 0 until PAPER) for (x in 0 until PAPER) {
                val g1 = (noise(x / 1.5f + 7f, y / 1.5f + 3f, lattice) - 0.5f) * 3.46f
                val g2 = (hash(x, y) - 0.5f) * 3.46f
                val wave = (sin(x * k) + sin(y * k)) * 0.7071f
                val z = 0.72f * g1 + 0.42f * g2 + 0.55f * wave
                val v = ((0.46f + 0.177f * z) * (0.57f / 0.46f)).coerceIn(0.08f, 1f)
                out[y * PAPER + x] = (v * 255f).roundToInt().toByte()
            }
            paperValues = out
            return out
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

    private val paperShader: BitmapShader by lazy {
        val p = paper()
        BitmapShader(numbers(PAPER, PAPER) { p[it].toInt() }, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            .also { it.filterMode = BitmapShader.FILTER_MODE_NEAREST }
    }

    private val nothing: BitmapShader by lazy {
        BitmapShader(numbers(1, 1) { 0 }, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    /** Set when the chip could not paint the brush: from then on the sums are done here. */
    @Volatile
    private var broken = false

    /**
     * The sums for one pixel: how much paint the stamps laid ([content]), bitten by the paper,
     * filled in where the brush passed again, times the opacity, in the stroke's color.
     */
    private const val SUMS = """
uniform shader content;
uniform shader paper;
uniform shader passes;
layout(color) uniform half4 ink;
uniform float2 origin;
uniform float opacity;
uniform float hasPasses;
uniform float grain;
uniform float mixed;
half4 main(float2 xy) {
    half4 got = content.eval(xy);
    float m = got.a;
    if (m <= 0.0) { return half4(0.0); }
    float2 p = xy + origin;
    float dep = paper.eval(p * grain).r;
    float a = 1.0 - pow(max(1.0 - m, 0.0), dep);
    if (hasPasses > 0.5) {
        float c = passes.eval(p).r * 21.25;
        a = max(a, clamp((c - 1.3) / 0.9, 0.0, 1.0));
    }
    half ha = half(a * opacity);
    if (mixed > 0.5) {
        // Paint mixing: each pixel's color is the stamps' own, laid in the strips' colors.
        return half4(got.rgb / got.a * ha, ha);
    }
    return half4(ink.rgb * ha, ha);
}
"""

    private class Tools {
        val stampPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        /** The batch of stamps being handed over ([layStamps]): corners, places on the stamp, colors, and which corners make each triangle. */
        var verts = FloatArray(0)
        var texs = FloatArray(0)
        var colors = IntArray(0)
        var indices = ShortArray(0)
        val wipe = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            blendMode = BlendMode.DST_OUT
        }
        val clip = Rect()
        val turned = Matrix()
        val nine = FloatArray(9)
        var sums: RuntimeShader? = null
    }

    private val tools = object : ThreadLocal<Tools>() {
        override fun initialValue() = Tools()
    }

    /** The most corners one batch of stamps may hold; a longer stroke is handed over in several batches. */
    private const val BATCH = 32_000

    private val stampPaints = HashMap<Bitmap, BitmapShader>()

    /** The stamp as the paint of a batch: its specks, one to a pixel, never smoothed. */
    private fun paintOf(stamp: Bitmap): BitmapShader = synchronized(stampPaints) {
        stampPaints.getOrPut(stamp) {
            BitmapShader(stamp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .also { it.filterMode = BitmapShader.FILTER_MODE_NEAREST }
        }
    }

    /**
     * Lays the stamps of [stamps] that reach into the picture, as plain paint with no color: a
     * stamp is white specks at the stroke's strength, so stamps over each other build up. The picture's
     * top left is the page pixel [bx], [by]; it is [w] x [h] pixels at [px] pixels per point.
     * [cut] (in numbers [unit] to the point) is wiped out of it.
     *
     * Every stamp is a real stamp, placed, turned and stretched as before, but they are handed
     * over together: each stamp is a square of the stamp's picture, and all the squares go to
     * the chip as one batch, in the order they are laid. With Paint mixing a stamp is 17 slices
     * side by side across the brush, so its 16 strip colors blend from one strip's middle to the
     * next, as they did.
     */
    private fun layStamps(rc: Canvas, t: Tools, stamps: TexturedStamps, bx: Int, by: Int, w: Int, h: Int, px: Float, unit: Float, cut: Path?) {
        val n = rc.save()
        rc.translate(-bx.toFloat(), -by.toFloat())
        rc.scale(px, px)
        val half = stamps.d / 2f
        // A stamp reaches at most 1.3 times its half width across the stroke.
        val far = half * 1.31f + 1f / px
        val l = bx / px
        val tp = by / px
        val r = (bx + w) / px
        val b = (by + h) / px
        val alpha = (stamps.strength * 255f).roundToInt().coerceIn(0, 255) shl 24
        val white = alpha or 0xFFFFFF
        // Paint mixing: each stamp is laid in its own row of strip colors.
        val lanes = TexturedMixer.LANES
        val rows = (stamps.mixes?.size ?: 0) / lanes
        val mixes = if (rows > 0) stamps.mixes else null
        // The stamp's picture is this many specks each way.
        val size = stamps.stamp.width.toFloat()
        // Across the brush: the two edges, and with Paint mixing the middle of each strip between them.
        val cols = if (mixes != null) lanes + 2 else 2
        val corners = cols * 2
        val threes = (cols - 1) * 6
        val paint = t.stampPaint
        paint.alpha = 255
        paint.shader = paintOf(stamps.stamp)
        var v = 0
        var q = 0
        fun hand() {
            // The canvas takes its own copy of the numbers, so the next batch can use them again.
            if (q > 0) rc.drawVertices(Canvas.VertexMode.TRIANGLES, v * 2, t.verts, 0, t.texs, 0, t.colors, 0, t.indices, 0, q, paint)
            v = 0
            q = 0
        }
        fun lay(a: FloatArray, count: Int) {
            var i = 0
            while (i < count * TexturedStamps.EACH) {
                val x = a[i]
                val y = a[i + 1]
                if (x + far >= l && x - far <= r && y + far >= tp && y - far <= b) {
                    if (v + corners > BATCH) hand()
                    if (t.verts.size < (v + corners) * 2) {
                        val room = max((v + corners) * 2, t.verts.size * 2)
                        t.verts = t.verts.copyOf(room)
                        t.texs = t.texs.copyOf(room)
                        t.colors = t.colors.copyOf(room)
                    }
                    if (t.indices.size < q + threes) t.indices = t.indices.copyOf(max(q + threes, t.indices.size * 2))
                    val verts = t.verts
                    val texs = t.texs
                    val colors = t.colors
                    val indices = t.indices
                    val turn = a[i + 3]
                    val rad = Math.toRadians(a[i + 2].toDouble())
                    val co = cos(rad).toFloat()
                    val si = sin(rad).toFloat()
                    // Along the stroke the stamp is a little shorter on straight runs, across it a little wider.
                    val ax = half * (1f - turn) * co
                    val ay = half * (1f - turn) * si
                    val row = if (mixes != null) a[i + 4].toInt().coerceIn(0, rows - 1) * lanes else 0
                    for (j in 0 until cols) {
                        val across = if (j == 0) -half else if (j == cols - 1) half else ((j - 0.5f) / lanes - 0.5f) * 2f * half
                        val c = if (mixes != null) alpha or (mixes[row + (j - 1).coerceIn(0, lanes - 1)] and 0xFFFFFF) else white
                        val sy = across * (1f + turn)
                        val cx = x - sy * si
                        val cy = y + sy * co
                        val tv = (across + half) / stamps.d * size
                        val o = v + j * 2
                        verts[o * 2] = cx - ax
                        verts[o * 2 + 1] = cy - ay
                        verts[o * 2 + 2] = cx + ax
                        verts[o * 2 + 3] = cy + ay
                        texs[o * 2] = 0f
                        texs[o * 2 + 1] = tv
                        texs[o * 2 + 2] = size
                        texs[o * 2 + 3] = tv
                        colors[o] = c
                        colors[o + 1] = c
                        if (j > 0) {
                            indices[q] = (o - 2).toShort()
                            indices[q + 1] = (o - 1).toShort()
                            indices[q + 2] = (o + 1).toShort()
                            indices[q + 3] = (o - 2).toShort()
                            indices[q + 4] = (o + 1).toShort()
                            indices[q + 5] = o.toShort()
                            q += 6
                        }
                    }
                    v += corners
                }
                i += TexturedStamps.EACH
            }
        }
        lay(stamps.settled, stamps.settledCount)
        lay(stamps.tail, stamps.tail.size / TexturedStamps.EACH)
        hand()
        paint.shader = null
        if (cut != null) {
            rc.scale(1f / unit, 1f / unit)
            // A new path each time: the chip's list of steps keeps what it is given until it paints.
            rc.drawPath(Path(cut), t.wipe)
        }
        rc.restoreToCount(n)
    }

    /** The most pixels one kept picture may have; a larger stroke is worked out each time, as before. */
    private const val KEEP_PIXELS = 3_000_000L

    /** The longest side of a kept picture, in pixels. */
    private const val KEEP_SIDE = 4096

    /** The most the kept pictures may take together on the chip, in bytes; the ones not used longest go first. */
    private const val KEPT_BYTES = 64L * 1024 * 1024

    /** The most pictures being made at once. */
    private const val MAKING = 4

    /** How long stamps not marked finished must have been around before they get a kept picture: a quarter second, in nanoseconds. */
    private const val SETTLED = 250_000_000L

    /** The strokes that have a kept picture, the one used last at the end. Everything here is touched only while holding it. */
    private val keptAll = LinkedHashMap<TexturedStamps, TexturedKept>(16, 0.75f, true)
    private var keptBytes = 0L
    private var making = 0

    /** Waits for the chip to finish a picture, off the threads that draw. */
    private val keeper = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "textured-kept").apply { isDaemon = true }
    }

    /** Memory is short: every kept picture is let go. A stroke asked for again later gets a new one. */
    fun lowMemory() {
        synchronized(keptAll) {
            for (stamps in keptAll.keys) stamps.seen?.kept = null
            keptAll.clear()
            keptBytes = 0L
        }
    }

    /**
     * The kept picture of [stamps] as it is asked for now, or null when there is none (yet); the
     * stroke is then worked out as before. The first time a stroke is asked for, nothing is
     * kept: most strokes of a page being opened are drawn once. The second time, the chip is
     * set to paint the whole stroke into a picture of its own, which stays on the chip; nobody
     * waits for it. Once it is there, the stroke is only laid down from it. A stroke still
     * being written is new at every update; so that one update drawn in several pieces is not
     * taken for a finished stroke, stamps not marked finished get a picture only when they have
     * been around for [SETTLED] (a finished stroke waiting on the live layer). Only for a canvas of the chip.
     */
    private fun keptFor(t: Tools, stamps: TexturedStamps, color: Int, opacity: Float, px: Float, unit: Float, cut: Path?): TexturedKept? {
        val seen: TexturedSeen
        val bx = floor(stamps.left * px).toInt() - 1
        val by = floor(stamps.top * px).toInt() - 1
        val w = ceil(stamps.right * px).toInt() + 1 - bx
        val h = ceil(stamps.bottom * px).toInt() + 1 - by
        synchronized(keptAll) {
            val s = stamps.seen
            if (s == null || s.px != px || s.color != color || s.cut !== cut) {
                // Asked for in a new way (another zoom, the eraser went over it): start again.
                keptAll.remove(stamps)?.let { keptBytes -= it.bytes }
                stamps.seen = TexturedSeen(px, color, cut)
                return null
            }
            s.kept?.let {
                keptAll[stamps]
                return it
            }
            if (s.off || s.making || making >= MAKING) return null
            if (!stamps.finished && System.nanoTime() - s.since < SETTLED) return null
            if (w <= 0 || h <= 0 || w > KEEP_SIDE || h > KEEP_SIDE || w.toLong() * h > KEEP_PIXELS) {
                s.off = true
                return null
            }
            s.making = true
            making++
            seen = s
        }
        try {
            makeKept(t, stamps, seen, color, opacity, bx, by, w, h, px, unit, cut)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "A Textured stroke's picture is not kept", e)
            synchronized(keptAll) {
                seen.off = true
                seen.making = false
                making--
            }
        }
        return null
    }

    /** Sets the chip to paint the whole of [stamps] into a picture of its own; [seen] gets it when it is done. */
    private fun makeKept(
        t: Tools, stamps: TexturedStamps, seen: TexturedSeen, color: Int, opacity: Float,
        bx: Int, by: Int, w: Int, h: Int, px: Float, unit: Float, cut: Path?,
    ) {
        val buffer = HardwareBuffer.create(
            w, h, HardwareBuffer.RGBA_8888, 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareBufferRenderer(buffer)
        val root = RenderNode("textured kept")
        var asked = false
        try {
            root.setPosition(0, 0, w, h)
            renderer.setContentRoot(root)
            val rc = root.beginRecording(w, h)
            try {
                rc.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
                rc.translate(-bx.toFloat(), -by.toFloat())
                rc.drawRenderNode(chipNode(t, stamps, color, opacity, bx, by, w, h, px, unit, cut))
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
                    Log.w("SliverNotes", "A Textured stroke's picture was not made", e)
                } finally {
                    try {
                        renderer.close()
                    } catch (e: Exception) {
                        Log.w("SliverNotes", "The Textured brush's painter did not close", e)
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
                    } else if (stamps.seen === seen) {
                        val kept = TexturedKept(made, bx, by, w.toLong() * h * 4L)
                        seen.kept = kept
                        keptAll[stamps] = kept
                        keptBytes += kept.bytes
                        // Over the limit: the ones not used longest are let go. They are not asked for again.
                        val all = keptAll.entries.iterator()
                        while (keptBytes > KEPT_BYTES && keptAll.size > 1 && all.hasNext()) {
                            val old = all.next()
                            if (old.key === stamps) continue
                            keptBytes -= old.value.bytes
                            old.key.seen?.let {
                                it.kept = null
                                it.off = true
                            }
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
                    Log.w("SliverNotes", "The Textured brush's painter did not close", e)
                }
                root.discardDisplayList()
                buffer.close()
            }
        }
    }

    /**
     * Draws [stamps] in [color]. The canvas has the page's top left at its origin; one point is
     * [unit] of its numbers and at least [atLeast] pixels. When the canvas itself is turned
     * larger than that (the live layer while the page is zoomed in), the paint is worked out at
     * the canvas's own size, so it is as sharp under the pen as on its page. Only the part that
     * is being drawn is worked out. [cut] is where the area eraser went over the stroke, in the canvas's numbers;
     * it is wiped out of the stroke. The paper is pinned to the page itself.
     */
    @Suppress("DEPRECATION")
    fun draw(canvas: Canvas, stamps: TexturedStamps, color: Int, unit: Float, atLeast: Float, cut: Path? = null) {
        if (unit <= 0f || atLeast <= 0f) return
        val t = tools.get()!!
        // How many real pixels one of the canvas's numbers is, as the canvas is turned now.
        canvas.getMatrix(t.turned)
        t.turned.getValues(t.nine)
        val real = hypot(t.nine[Matrix.MSCALE_X], t.nine[Matrix.MSKEW_Y])
        // Only when it is plainly larger: a page's own picture is always worked out at the size
        // it was told, so the paint that is laid down never changes.
        val px = if (real.isFinite() && unit * real > atLeast * 1.01f) unit * real else atLeast
        val c = t.clip
        if (!canvas.getClipBounds(c)) return
        // Page pixels for one of the canvas's numbers.
        val k = px / unit
        // The canvas gives what is being drawn in whole numbers, rounded to the nearest, which
        // can fall just inside the real edge. Two more on every side, so the picture always
        // covers it all; with less, a thin line of missing paint shows along the edge.
        val bx = max(floor((c.left - 2f) * k).toInt(), floor(stamps.left * px).toInt() - 1)
        val by = max(floor((c.top - 2f) * k).toInt(), floor(stamps.top * px).toInt() - 1)
        val ex = min(ceil((c.right + 2f) * k).toInt(), ceil(stamps.right * px).toInt() + 1)
        val ey = min(ceil((c.bottom + 2f) * k).toInt(), ceil(stamps.bottom * px).toInt() + 1)
        val w = ex - bx
        val h = ey - by
        if (w <= 0 || h <= 0) return
        val opacity = (color ushr 24) / 255f
        val mixed = (stamps.mixes?.size ?: 0) >= TexturedMixer.LANES
        if (canvas.isHardwareAccelerated && !broken) {
            // A stroke asked for before: laid down from its kept picture, when it has one.
            val kept = keptFor(t, stamps, color, opacity, px, unit, cut)
            if (kept != null) {
                val n = canvas.save()
                canvas.scale(1f / k, 1f / k)
                canvas.drawBitmap(kept.bitmap, kept.x.toFloat(), kept.y.toFloat(), null)
                canvas.restoreToCount(n)
                return
            }
            val node = try {
                chipNode(t, stamps, color, opacity, bx, by, w, h, px, unit, cut)
            } catch (e: Exception) {
                broken = true
                Log.w("SliverNotes", "The Textured brush is painted without the chip", e)
                null
            }
            if (node != null) {
                val n = canvas.save()
                canvas.scale(1f / k, 1f / k)
                // The node is let go by the canvas's own list of steps once that is drawn.
                canvas.drawRenderNode(node)
                canvas.restoreToCount(n)
                return
            }
        }
        // Without the chip: the same sums, pixel by pixel.
        val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        layStamps(Canvas(picture), t, stamps, bx, by, w, h, px, unit, cut)
        val pixels = IntArray(w * h)
        picture.getPixels(pixels, 0, w, 0, 0, w, h)
        val paper = paper()
        val passes = stamps.passes
        val rgb = color and 0xFFFFFF
        // Paper values for one page pixel.
        val grain = 1f / (px * stamps.paperStep)
        for (y in 0 until h) {
            val row = Math.floorMod(floor((by + y + 0.5f) * grain).toInt(), PAPER) * PAPER
            for (x in 0 until w) {
                val q = y * w + x
                val a = pixels[q] ushr 24
                if (a == 0) continue
                val dep = (paper[row + Math.floorMod(floor((bx + x + 0.5f) * grain).toInt(), PAPER)].toInt() and 0xFF) / 255f
                var paint = 1f - (1f - a / 255f).pow(dep)
                if (passes != null) {
                    val times = passes.at((bx + x + 0.5f) / px, (by + y + 0.5f) / px)
                    paint = max(paint, ((times - 1.3f) / 0.9f).coerceIn(0f, 1f))
                }
                pixels[q] = ((paint * opacity * 255f).roundToInt().coerceIn(0, 255) shl 24) or
                    (if (mixed) pixels[q] and 0xFFFFFF else rgb)
            }
        }
        picture.setPixels(pixels, 0, w, 0, 0, w, h)
        val n = canvas.save()
        canvas.scale(1f / k, 1f / k)
        canvas.drawBitmap(picture, bx.toFloat(), by.toFloat(), null)
        canvas.restoreToCount(n)
    }

    /** The chip's way: the stamps, handed over as one batch ([layStamps]), on a node of their own, with the sums run over it. */
    private fun chipNode(
        t: Tools, stamps: TexturedStamps, color: Int, opacity: Float,
        bx: Int, by: Int, w: Int, h: Int, px: Float, unit: Float, cut: Path?,
    ): RenderNode {
        val shader = t.sums ?: RuntimeShader(SUMS).also { t.sums = it }
        shader.setInputShader("paper", paperShader)
        val counts = stamps.passes?.picture(bx / px, by / px, (bx + w) / px, (by + h) / px)
        if (counts != null) {
            val cell = stamps.passes!!.cell * px
            val counted = BitmapShader(counts.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            counted.filterMode = BitmapShader.FILTER_MODE_LINEAR
            counted.setLocalMatrix(
                Matrix().apply {
                    setScale(cell, cell)
                    postTranslate(counts.x * cell, counts.y * cell)
                },
            )
            shader.setInputShader("passes", counted)
            shader.setFloatUniform("hasPasses", 1f)
        } else {
            shader.setInputShader("passes", nothing)
            shader.setFloatUniform("hasPasses", 0f)
        }
        shader.setColorUniform("ink", color or (0xFF shl 24))
        shader.setFloatUniform("origin", bx.toFloat(), by.toFloat())
        shader.setFloatUniform("opacity", opacity)
        shader.setFloatUniform("grain", 1f / (px * stamps.paperStep))
        shader.setFloatUniform("mixed", if ((stamps.mixes?.size ?: 0) >= TexturedMixer.LANES) 1f else 0f)
        val node = RenderNode("textured")
        node.setPosition(bx, by, bx + w, by + h)
        val rc = node.beginRecording(w, h)
        try {
            layStamps(rc, t, stamps, bx, by, w, h, px, unit, cut)
        } finally {
            node.endRecording()
        }
        // The sums take a copy of their numbers here, so the next stroke can set its own.
        node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        return node
    }
}

/**
 * How many times the brush's core has passed each spot of one Textured stroke (item 18.3.2, 8):
 * from 1.3 passes the paint there fills in, solid after 0.9 passes more.
 * The core is the middle 70% of the paint's width. A spot counts again only when the pen comes
 * back after moving on at least 1.2 paint widths, so the joints between pen readings never
 * count twice. Counted on a grid of 2 dp squares pinned to the page, over the box [area] (left,
 * top, right, bottom, in points), and read back smoothly. Only the new readings are walked.
 */
class TexturedPasses(width: Float, ptPerDp: Float, area: FloatArray) {
    /** One square's side, in points. */
    var cell = 2f * ptPerDp
        private set
    private val paint = width * 1.6f
    private val core = paint * 0.7f * 0.5f / cell
    private val gap = paint * 1.2f
    private var gox = floor(area[0] / cell).toInt()
    private var goy = floor(area[1] / cell).toInt()
    private var cw = max(1, ceil(area[2] / cell).toInt() - gox + 2)
    private var ch = max(1, ceil(area[3] / cell).toInt() - goy + 2)
    private val last = FloatArray(cw * ch) { -1e9f }
    private var count = ByteArray(cw * ch)
    private var done = 1
    private var length = 0f

    /**
     * Takes the counts kept with a stroke that holds only parts of itself (item 661): they are
     * the whole stroke's, so nothing is walked any more. False when they cannot be read.
     */
    fun load(map: com.atlvscw.slivernotes.proto.UnderMap): Boolean {
        val w = map.w
        val h = map.h
        if (w < 1 || h < 1 || w.toLong() * h > 16_000_000L || map.cell <= 0f) return false
        val cells = ByteArray(w * h)
        try {
            val inf = java.util.zip.Inflater()
            inf.setInput(map.cells.toByteArray())
            var off = 0
            while (off < cells.size && !inf.finished()) {
                val got = inf.inflate(cells, off, cells.size - off)
                if (got <= 0) break
                off += got
            }
            inf.end()
            if (off != cells.size) return false
        } catch (e: Exception) {
            return false
        }
        cell = map.cell
        gox = map.x
        goy = map.y
        cw = w
        ch = h
        count = cells
        done = Int.MAX_VALUE
        return true
    }

    /**
     * The counts over the box [l], [t] to [r], [b] (in points) and two squares around it, as the
     * page file keeps them; null when no spot there was passed twice (then they change nothing).
     */
    fun cropped(l: Float, t: Float, r: Float, b: Float): com.atlvscw.slivernotes.proto.UnderMap? {
        val xa = (floor(l / cell).toInt() - gox - 2).coerceIn(0, cw - 1)
        val xb = (ceil(r / cell).toInt() - gox + 2).coerceIn(0, cw - 1)
        val ya = (floor(t / cell).toInt() - goy - 2).coerceIn(0, ch - 1)
        val yb = (ceil(b / cell).toInt() - goy + 2).coerceIn(0, ch - 1)
        val w = xb - xa + 1
        val h = yb - ya + 1
        val cells = ByteArray(w * h)
        var any = false
        for (yy in 0 until h) for (xx in 0 until w) {
            val c = count[(ya + yy) * cw + xa + xx]
            if (c >= 2) any = true
            cells[yy * w + xx] = c
        }
        if (!any) return null
        val def = java.util.zip.Deflater()
        def.setInput(cells)
        def.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        def.end()
        return com.atlvscw.slivernotes.proto.UnderMap.newBuilder()
            .setX(gox + xa).setY(goy + ya).setW(w).setH(h)
            .setCells(com.google.protobuf.ByteString.copyFrom(out.toByteArray())).setCell(cell).build()
    }

    /** Counts the readings not walked yet, of the stroke's first [n]. */
    fun walk(xs: FloatArray, ys: FloatArray, n: Int) {
        while (done < n) {
            val i = done++
            val ax = xs[i - 1]
            val ay = ys[i - 1]
            val bx = xs[i]
            val by = ys[i]
            val seg = hypot(bx - ax, by - ay)
            val steps = max(1, ceil(seg / cell / 0.5f).toInt())
            for (j in 1..steps) {
                val f = j / steps.toFloat()
                val x = (ax + (bx - ax) * f) / cell - gox
                val y = (ay + (by - ay) * f) / cell - goy
                val at = length + seg * f
                val xa = max(0, floor(x - core).toInt())
                val xb = min(cw - 1, ceil(x + core).toInt())
                val ya = max(0, floor(y - core).toInt())
                val yb = min(ch - 1, ceil(y + core).toInt())
                for (yy in ya..yb) for (xx in xa..xb) {
                    val dx = xx + 0.5f - x
                    val dy = yy + 0.5f - y
                    if (dx * dx + dy * dy > core * core) continue
                    val q = yy * cw + xx
                    if (at - last[q] > gap && count[q] < 20) count[q]++
                    last[q] = at
                }
            }
            length += seg
        }
    }

    /** How many passes the point [x], [y] (in points) has had, eased between the squares. */
    fun at(x: Float, y: Float): Float {
        if (cw < 2 || ch < 2) return count[0].toFloat()
        val gx = (x / cell - gox - 0.5f).coerceIn(0f, cw - 1.001f)
        val gy = (y / cell - goy - 0.5f).coerceIn(0f, ch - 1.001f)
        val ix = gx.toInt()
        val iy = gy.toInt()
        val u = gx - ix
        val v = gy - iy
        val q = iy * cw + ix
        return (count[q] * (1f - u) + count[q + 1] * u) * (1f - v) + (count[q + cw] * (1f - u) + count[q + cw + 1] * u) * v
    }

    /** A picture of the counts; its top left square is square [x], [y] of the page's grid. */
    class Counts(val bitmap: Bitmap, val x: Int, val y: Int)

    /**
     * The counts over the box [l], [t] to [r], [b] (in points) as a picture, each count times
     * 12, or null when nothing in the box was passed twice (then the counts change nothing).
     */
    fun picture(l: Float, t: Float, r: Float, b: Float): Counts? {
        val xa = (floor(l / cell).toInt() - gox - 1).coerceIn(0, cw - 1)
        val xb = (ceil(r / cell).toInt() - gox + 1).coerceIn(0, cw - 1)
        val ya = (floor(t / cell).toInt() - goy - 1).coerceIn(0, ch - 1)
        val yb = (ceil(b / cell).toInt() - goy + 1).coerceIn(0, ch - 1)
        val w = xb - xa + 1
        val h = yb - ya + 1
        var any = false
        val px = IntArray(w * h)
        for (yy in 0 until h) for (xx in 0 until w) {
            val c = count[(ya + yy) * cw + xa + xx].toInt()
            if (c >= 2) any = true
            val v = c * 12
            px[yy * w + xx] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        if (!any) return null
        return Counts(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), gox + xa, goy + ya)
    }
}

/** A finished stroke's whole painted picture, kept on the chip: its top left is the page pixel [x], [y]. */
internal class TexturedKept(val bitmap: Bitmap, val x: Int, val y: Int, val bytes: Long)

/**
 * How a stroke was asked for (the page pixels to a point, the color, what the eraser took) and
 * what came of it: its kept picture, one being made, or none to be had ([TexturedInk.keptFor]).
 */
internal class TexturedSeen(val px: Float, val color: Int, val cut: Path?) {
    /** When it was first asked for this way ([System.nanoTime]). */
    val since = System.nanoTime()
    var kept: TexturedKept? = null
    var making = false
    var off = false
}

/**
 * A Textured stroke's stamps, as they are at one moment: [settled] holds the first
 * [settledCount] stamps, which never change again; [tail] holds the ones after them, which can
 * still change while the stroke is written. Each stamp is five numbers ([EACH]): where it is, in
 * points, how it is turned, in degrees, its turn value (0 to 0.3) and, with Paint mixing, its
 * row of colors ([mixes]). [d] is a stamp's width in
 * points. [left] to [bottom] is the box around the ink, in points. [passes] is how many times
 * the brush has passed each spot; it goes on counting while the stroke is written. [strength]
 * is how strong each stamp is laid ([TexturedInk.strength]); [paperStep] is how much of the page
 * one paper value covers, in points.
 */
class TexturedStamps(
    val settled: FloatArray,
    val settledCount: Int,
    val tail: FloatArray,
    val d: Float,
    val stamp: Bitmap,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val passes: TexturedPasses?,
    val strength: Float,
    val paperStep: Float,
    /** Paint mixing: 16 strip colors for each row, one row after another ([TexturedMixer]); null when plain. */
    val mixes: IntArray? = null,
) {
    /** How the stroke was last asked for, and its kept picture ([TexturedInk.keptFor]). */
    @Volatile
    internal var seen: TexturedSeen? = null

    /** A saved stroke's stamps: they never change again ([TexturedInk.stampsOf]). */
    @Volatile
    internal var finished = false

    companion object {
        const val EACH = 5
    }
}

/**
 * Lays one Textured stroke's stamps along its points (master item 18.3.2, 3 to 6), while it is
 * written and again from the saved points; both give the very same stamps. Made new for every
 * stroke. Only the stamps after the last pen reading that is sure to be used can still change,
 * so each update works out no more than those and the new ones. [area] is the box the stroke
 * can be in (left, top, right, bottom, in points): its page while it is written.
 */
class TexturedLayout(
    private val width: Float,
    private val ptPerDp: Float,
    area: FloatArray,
    /** Paint mixing: what the brush picks up, or its kept record; null when off. */
    private val mixer: TexturedMixer? = null,
) {
    private val passes = TexturedPasses(width, ptPerDp, area)
    private val d = TexturedInk.stampWidth(width)
    private val stamp = TexturedInk.stampFor(width, ptPerDp)
    private val reach = TexturedInk.reach(width, ptPerDp)

    /** A stamp every 1.5 dp. */
    private val gap = 1.5f * ptPerDp

    /** Pen readings closer than this to the last one used are taken every other one. */
    private val thin = 28f * ptPerDp

    /** The direction is eased over about 0.8 paint widths, never less than 4 dp. */
    private val ease = max(4f * ptPerDp, width * 1.6f * 0.8f)

    private var a = FloatArray(256 * TexturedStamps.EACH)
    private var count = 0
    private var tail = FloatArray(64 * TexturedStamps.EACH)
    private var tailCount = 0

    /** Where the stamps go: the settled ones ([a]) or the ones that can still change ([tail]). */
    private var toTail = false

    // What is settled: the pen readings before [next] are decided, [last] is the last one used.
    private var next = 1
    private var last = 0
    private var skip = true

    /** Leftover distance to the next stamp, the eased direction, and how many pieces were laid. */
    private var carry = gap
    private var dirX = 0f
    private var dirY = 0f
    private var pieces = 0

    /** The turn value and what it is worked out from. */
    private var turn = 0f
    private var wasX = 0f
    private var wasY = 0f
    private var atX = 0f
    private var atY = 0f
    private var hasAt = false
    private var laid = false

    private var x0 = Float.MAX_VALUE
    private var y0 = Float.MAX_VALUE
    private var x1 = -Float.MAX_VALUE
    private var y1 = -Float.MAX_VALUE

    /** The first pen reading whose ink changed with the last [update]. */
    var changedFrom = 0
        private set

    private var hadTap = false

    /** How far along the path of stamps the settled pieces reach, in points. */
    private var walked = 0f

    /**
     * How the brush stood at a pen reading that was used, once the stamps up to it were laid
     * (item 661): what a part of the stroke starting there must be given to lay the very same
     * stamps. [point] is the reading, [stamps] how many stamps were laid before it was reached.
     * [start] marks the first reading of a part; [first] the stroke's own first reading.
     */
    class Mark(
        val point: Int,
        val stamps: Int,
        val start: Boolean,
        val first: Boolean,
        val carry: Float,
        val dirX: Float,
        val dirY: Float,
        val turn: Float,
        val wasX: Float,
        val wasY: Float,
        val atX: Float,
        val atY: Float,
        val hasAt: Boolean,
        val skip: Boolean,
        val walked: Float,
    )

    /** Takes a [Mark] at every pen reading [updateParts] uses, when set. */
    var marks: ArrayList<Mark>? = null

    private fun mark(point: Int, start: Boolean, first: Boolean, skip: Boolean) {
        marks?.add(Mark(point, count, start, first, carry, dirX, dirY, turn, wasX, wasY, atX, atY, hasAt, skip, walked))
    }

    /**
     * The stamps of a saved stroke that holds only parts of itself ([parts], one after another
     * in [xs], [ys]): each part is laid from the brush's state kept with it, so its stamps fall
     * where the whole stroke laid them, and nothing is laid between two parts. [counts] is the
     * whole stroke's pass counts over what is left, or null when no spot was passed twice.
     * Called once, on a layout made for it.
     */
    fun updateParts(xs: FloatArray, ys: FloatArray, parts: List<com.atlvscw.slivernotes.proto.BrushPart>, counts: com.atlvscw.slivernotes.proto.UnderMap?): TexturedStamps {
        var from = 0
        for (p in parts) {
            val n = p.points
            if (n < 1 || from + n > xs.size) break
            if (p.first) {
                carry = gap
                dirX = 0f
                dirY = 0f
                pieces = 0
                turn = 0f
                wasX = 0f
                wasY = 0f
                atX = 0f
                atY = 0f
                hasAt = false
                walked = 0f
                mark(from, start = true, first = true, skip = true)
                // Pen-down: one stamp on the point and three beside it, at one fixed angle.
                put(xs[from], ys[from], DOWN_DEGREES, 0f)
                for (q in 0 until 3) put(xs[from] + DOWN[q * 2] * ptPerDp, ys[from] + DOWN[q * 2 + 1] * ptPerDp, DOWN_DEGREES, 0f)
            } else {
                carry = p.carry
                dirX = p.dirX
                dirY = p.dirY
                pieces = 1
                turn = p.turn
                wasX = p.wasX
                wasY = p.wasY
                atX = p.atX
                atY = p.atY
                hasAt = p.hasAt
                walked = p.walked
                mark(from, start = true, first = false, skip = p.skip)
            }
            var used = from
            var skipNext = if (p.first) true else p.skip
            // The readings between the part's ends are taken as the whole stroke took them.
            for (i in from + 1 until from + n - 1) {
                if (hypot(xs[i] - xs[used], ys[i] - ys[used]) < thin) {
                    val out = skipNext
                    skipNext = !skipNext
                    if (out) continue
                } else {
                    skipNext = true
                }
                piece(xs, ys, used, i)
                used = i
                mark(i, start = false, first = false, skip = skipNext)
            }
            // The part's last reading is always used.
            if (n > 1) {
                piece(xs, ys, used, from + n - 1)
                mark(from + n - 1, start = false, first = false, skip = skipNext)
            }
            from += n
        }
        return TexturedStamps(
            a, count, FloatArray(0), d, stamp,
            x0 - reach, y0 - reach, x1 + reach, y1 + reach,
            if (counts != null && passes.load(counts)) passes else null,
            TexturedInk.strength(d, ptPerDp), TexturedInk.paperStep(ptPerDp),
            mixer?.colors(),
        )
    }

    private fun put(x: Float, y: Float, degrees: Float, t: Float, along: Float = 0f) {
        val row = mixer?.rowFor(x, y, degrees, along)?.toFloat() ?: 0f
        if (toTail) {
            if ((tailCount + 1) * TexturedStamps.EACH > tail.size) tail = tail.copyOf(tail.size * 2)
            val i = tailCount * TexturedStamps.EACH
            tail[i] = x
            tail[i + 1] = y
            tail[i + 2] = degrees
            tail[i + 3] = t
            tail[i + 4] = row
            tailCount++
        } else {
            // A new array when it grows; the old one stays with the updates that still use it.
            if ((count + 1) * TexturedStamps.EACH > a.size) a = a.copyOf(a.size * 2)
            val i = count * TexturedStamps.EACH
            a[i] = x
            a[i + 1] = y
            a[i + 2] = degrees
            a[i + 3] = t
            a[i + 4] = row
            count++
        }
        x0 = min(x0, x)
        y0 = min(y0, y)
        x1 = max(x1, x)
        y1 = max(y1, y)
    }

    private fun turnAt(x: Float, y: Float): Float {
        if (hasAt) {
            val dx = x - atX
            val dy = y - atY
            val dl = hypot(dx, dy)
            if (dl > 1e-6f) {
                val ux = dx / dl
                val uy = dy / dl
                val now = 0.3f * abs(wasX * ux + wasY * uy)
                // It drops at once on a sharp turn and climbs back slowly.
                turn = if (turn > now) now else 0.95f * turn + 0.05f * now
                wasX = ux
                wasY = uy
            }
        }
        atX = x
        atY = y
        hasAt = true
        return turn
    }

    /** The stamps along the piece from reading [from] to reading [to]. */
    private fun piece(xs: FloatArray, ys: FloatArray, from: Int, to: Int) {
        pieces++
        val ax = xs[from]
        val ay = ys[from]
        val bx = xs[to]
        val by = ys[to]
        val seg = hypot(bx - ax, by - ay)
        if (seg < 1e-6f) return
        val ux = (bx - ax) / seg
        val uy = (by - ay) / seg
        if (pieces == 1) {
            dirX = ux
            dirY = uy
        } else {
            val k = min(1f, seg / ease)
            dirX += (ux - dirX) * k
            dirY += (uy - dirY) * k
        }
        val degrees = Math.toDegrees(atan2(dirY, dirX).toDouble()).toFloat()
        var at = carry
        while (at <= seg) {
            val f = at / seg
            val sx = ax + (bx - ax) * f
            val sy = ay + (by - ay) * f
            put(sx, sy, degrees, turnAt(sx, sy), walked + at)
            laid = true
            carry = at + gap - seg
            at += gap
        }
        if (carry > seg) carry -= seg
        walked += seg
    }

    /**
     * The stamps for the stroke's first [n] readings. Each call must hold the readings of the
     * call before, unchanged, with any new ones after them.
     */
    fun update(xs: FloatArray, ys: FloatArray, n: Int): TexturedStamps {
        val firstMoved = last
        if (count == 0 && n > 0) {
            // Pen-down: one stamp on the point and three beside it, at one fixed angle.
            put(xs[0], ys[0], DOWN_DEGREES, 0f)
            for (q in 0 until 3) put(xs[0] + DOWN[q * 2] * ptPerDp, ys[0] + DOWN[q * 2 + 1] * ptPerDp, DOWN_DEGREES, 0f)
        }
        // The readings that are no longer the newest are decided for good.
        while (next < n - 1) {
            val i = next++
            if (hypot(xs[i] - xs[last], ys[i] - ys[last]) < thin) {
                val out = skip
                skip = !skip
                if (out) continue
            } else {
                skip = true
            }
            piece(xs, ys, last, i)
            last = i
        }
        // The newest reading is always used, but the next update may not use it: what it lays
        // is kept apart, and everything it changed is put back afterwards.
        val keptCarry = carry
        val keptDirX = dirX
        val keptDirY = dirY
        val keptPieces = pieces
        val keptTurn = turn
        val keptWasX = wasX
        val keptWasY = wasY
        val keptAtX = atX
        val keptAtY = atY
        val keptHasAt = hasAt
        val keptLaid = laid
        val keptWalked = walked
        mixer?.mark()
        val kx0 = x0
        val ky0 = y0
        val kx1 = x1
        val ky1 = y1
        toTail = true
        tailCount = 0
        if (n > 1) piece(xs, ys, last, n - 1)
        val tap = !laid && n > 0
        if (tap) {
            // Nothing laid along a path yet: a tap is 10 more stamps around the point.
            for (q in 0 until 10) put(xs[0] + TAP[q * 2] * ptPerDp, ys[0] + TAP[q * 2 + 1] * ptPerDp, DOWN_DEGREES, 0f)
        }
        passes.walk(xs, ys, n)
        val out = TexturedStamps(
            a, count, tail.copyOf(tailCount * TexturedStamps.EACH), d, stamp,
            x0 - reach, y0 - reach, x1 + reach, y1 + reach, passes,
            TexturedInk.strength(d, ptPerDp), TexturedInk.paperStep(ptPerDp),
            mixer?.colors(),
        )
        mixer?.reset()
        walked = keptWalked
        toTail = false
        carry = keptCarry
        dirX = keptDirX
        dirY = keptDirY
        pieces = keptPieces
        turn = keptTurn
        wasX = keptWasX
        wasY = keptWasY
        atX = keptAtX
        atY = keptAtY
        hasAt = keptHasAt
        laid = keptLaid
        x0 = kx0
        y0 = ky0
        x1 = kx1
        y1 = ky1
        // A tap's stamps sit around the first point and go once the path lays its first stamp.
        changedFrom = if (hadTap || tap) 0 else firstMoved
        hadTap = tap
        return out
    }

    private companion object {
        /** The fixed angle of the pen-down and tap stamps: 5 radians. */
        val DOWN_DEGREES = Math.toDegrees(5.0).toFloat()

        private fun random(seed: Int): () -> Float {
            var s = if (seed == 0) 1 else seed
            return {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                ((s.toLong() and 0xFFFFFFFFL) % 100000L) / 100000f
            }
        }

        /** The three stamps beside the pen-down point, in dp (x, y each): always the same pattern. */
        val DOWN: FloatArray = run {
            val r = random(0x5EED)
            FloatArray(6) { floor(r() * 4f) - 1.5f }
        }

        /** A tap's 10 more stamps, in dp (x, y each): always the same pattern. */
        val TAP: FloatArray = run {
            val r = random(0x7A9)
            FloatArray(20) { floor(r() * 7f) - 3f }
        }
    }
}
