package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * A page's finished ink as one picture (master Appendix B section 9, Drawing rule 4). The picture
 * covers only the box the ink is in, so a page with a few lines costs little memory. [left] and
 * [top] are where it sits on a page drawn [pageWidthPx] wide.
 */
class InkPicture(val bitmap: Bitmap, val left: Int, val top: Int, val pageWidthPx: Int)

/**
 * Page pictures, kept shapes and the pages' strokes for the pages near the screen (Drawing rules
 * 1, 2, 4 and 11). Shapes are built and pictures are drawn on
 * their own thread, never on the screen's thread. Pages far from the screen are let go, the one
 * used longest ago first.
 *
 * A new stroke ([addStroke]) goes into the page's strokes and is saved at once, then only that
 * stroke is added to the page's picture (Drawing rule 4).
 */
/**
 * A sharp picture of the part of a page that is on the screen while the note is zoomed in
 * (master items 10 and 113.11). [zoomWidth] is how many of its pixels the whole
 * page is wide (the page's width at 100%, [baseWidthPx], times the zoom); [left] and [top] are
 * where the picture starts on a page that wide.
 */
class SharpTile(val bitmap: Bitmap, val zoomWidth: Float, val baseWidthPx: Int, val left: Int, val top: Int)

object InkPages {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "sliver-ink") }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val main = Handler(Looper.getMainLooper())

    /** Used only on the ink thread. */
    private val fill = InkShapes.fillPaint()

    /** Lays a drawn again box over the picture, in place of what was there. Ink thread only. */
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    /** Page pictures by note, page and width; about 128 MB of them at most. */
    private val pictures = object : LruCache<String, InkPicture>(128 * 1024 * 1024) {
        override fun sizeOf(key: String, value: InkPicture) = value.bitmap.byteCount
    }

    /** Kept shapes by note and page, for the pages used most recently. Used on the ink thread. */
    private val shapes = LruCache<String, List<InkShape>>(24)

    /**
     * The Highlighter's shapes by note and page, for every page of the open
     * note whose shapes were built: the page lays them on by itself, multiplied, each time it is
     * drawn ([InkShapes.drawGlaze]), so they are not in its ink picture. Written on the ink
     * thread ([keep], [unkeep]) before the page is told to draw again; read on the main thread.
     */
    private val glazes = java.util.concurrent.ConcurrentHashMap<String, List<InkShape>>()

    /** The page's Highlighter strokes as they are now; empty when it has none. Any thread. */
    fun glaze(note: String, pageId: String): List<InkShape> = glazes[pageKey(note, pageId)] ?: emptyList()

    /** The page's kept shapes become [all]. Ink thread only. */
    private fun keep(pk: String, all: List<InkShape>) {
        shapes.put(pk, all)
        val glaze = all.filter { it.glaze }
        if (glaze.isEmpty()) glazes.remove(pk) else glazes[pk] = glaze
    }

    /** The page's kept shapes are let go; they are built again from its strokes when needed. Ink thread only. */
    private fun unkeep(pk: String) {
        shapes.remove(pk)
        glazes.remove(pk)
    }

    /**
     * The pages' strokes as last saved, by note and page, for the pages near the screen. A stroke
     * can only be drawn on a page held here, so a page that cannot be read is never written over.
     */
    private val held = LruCache<String, Page>(48)

    /** Pages known to have no ink the engine draws, so they get no picture. */
    private val bare: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())

    /** Goes up each time a page's picture changes, so the page is drawn again. Main thread only. */
    private val versions = mutableStateMapOf<String, Int>()

    // ---- The sharp pictures for zooming in ----
    //
    // Above 100% the page's picture is the 100% one shown bigger, so its ink is soft. Once the
    // zoom and the pages have come to rest, each page on the screen gets a second picture of
    // just the part in view (and a little around it), drawn at the zoom's own sharpness; the
    // page lays it over that part of the soft picture. The outline pens are drawn sharp from
    // their shapes. The Pencil's ink is its texture, which is made of the 100% picture's own
    // pixels, so it is laid down as at 100% and shown bigger: sharpening it would change its look.

    /** By note and page. Locked on itself. */
    private val sharp = HashMap<String, SharpTile>()

    /** Goes up when a page's sharp picture is new or gone, so the page is drawn again. Main thread only. */
    private val sharpVersions = mutableStateMapOf<String, Int>()

    /** Goes up when a sharp picture was let go because its page's ink changed. Main thread only. */
    val sharpDirty = mutableIntStateOf(0)

    fun sharpVersion(note: String, pageId: String): Int = sharpVersions[pageKey(note, pageId)] ?: 0

    fun sharpCached(note: String, pageId: String): SharpTile? = synchronized(sharp) { sharp[pageKey(note, pageId)] }

    /** Lets a page's sharp picture go; the page shows its soft picture until a new one is made. Any thread. */
    private fun dropSharp(pk: String) {
        val had = synchronized(sharp) { sharp.remove(pk) } ?: return
        settle(had.bitmap)
        main.post {
            sharpVersions[pk] = (sharpVersions[pk] ?: 0) + 1
            sharpDirty.intValue++
        }
    }

    /** Keeps only the sharp pictures of the pages [keep] of the note; none when [keep] is null. Main thread. */
    fun keepSharp(note: String, keep: Set<String>?) {
        val prefix = "$note/"
        val gone = ArrayList<String>()
        synchronized(sharp) {
            val it = sharp.keys.iterator()
            while (it.hasNext()) {
                val k = it.next()
                if (k.startsWith(prefix) && (keep == null || k.removePrefix(prefix) !in keep)) {
                    it.remove()
                    gone.add(k)
                }
            }
        }
        for (k in gone) sharpVersions[k] = (sharpVersions[k] ?: 0) + 1
    }

    /**
     * Draws [list] onto a canvas whose origin is the top left of a page [zoomWidth] pixels wide:
     * the outline pens at that sharpness, the Pencil as at [baseWidthPx] and shown bigger and
     * smoothed ([drawPencilBigger]), in the order they were written. [canvas] draws on [bitmap],
     * whose top left is that page's pixel [left], [top]: a row of strokes with a Smooth
     * Paintbrush stroke among them is painted by the chip ([chipRun]). Ink thread only.
     */
    private fun drawSharp(canvas: Canvas, bitmap: Bitmap, left: Int, top: Int, list: List<InkShape>, look: PageLook, baseWidthPx: Int, zoomWidth: Float) {
        val sharpScale = zoomWidth / look.width
        val baseScale = baseWidthPx / look.width
        val bigger = zoomWidth / baseWidthPx
        var i = 0
        while (i < list.size) {
            val pencil = list[i].pencil != null
            var j = i
            while (j < list.size && (list[j].pencil != null) == pencil) j++
            val run = list.subList(i, j)
            if (pencil) {
                // One stroke at a time, so a stroke added later (a patch) comes out the very same
                // as when the whole picture is made again.
                // The textures are the 100% size's: the chip works out any that are missing (item 548).
                PencilChip.warm(run, baseScale, InkShapes.ptPerDp)
                for (shape in run) drawPencilBigger(canvas, shape, baseScale, bigger)
            } else if (run.none { it.brush } || !chipRun(canvas, bitmap, left, top, run, sharpScale)) {
                InkShapes.draw(canvas, run, sharpScale, fill)
            }
            i = j
        }
    }

    private val sharpClip = Rect()
    private val oneShape = ArrayList<InkShape>(1)

    /** Shows a picture bigger with its pixels blended into each other, not as small squares. */
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * One Pencil stroke on a sharp picture (the designer, Build 122: "smooth", not squares). Its
     * texture is laid down whole at the 100% size ([baseScale] pixels per point) on a picture of
     * its own, and that one picture is then shown [bigger], smoothed. Laid down piece by piece
     * through a canvas that was turned bigger, each piece ended between pixels and each speck
     * was a small square. The side picture reaches two pixels past the part needed, so the
     * smoothing at the edge of that part has the pixels next to it. Ink thread only.
     */
    private fun drawPencilBigger(canvas: Canvas, shape: InkShape, baseScale: Float, bigger: Float) {
        if (!canvas.getClipBounds(sharpClip)) return
        val l = max(floor(sharpClip.left / bigger).toInt(), floor(shape.left * baseScale).toInt())
        val t = max(floor(sharpClip.top / bigger).toInt(), floor(shape.top * baseScale).toInt())
        val r = min(ceil(sharpClip.right / bigger).toInt(), ceil(shape.right * baseScale).toInt())
        val b = min(ceil(sharpClip.bottom / bigger).toInt(), ceil(shape.bottom * baseScale).toInt())
        if (r <= l || b <= t) return
        oneShape.clear()
        oneShape.add(shape)
        val side = newBitmap(r - l + 4, b - t + 4)
        val count = canvas.save()
        canvas.scale(bigger, bigger)
        if (side == null) {
            // No memory for the side picture: the old way, squares, sooner than no ink.
            InkShapes.draw(canvas, oneShape, baseScale, fill)
        } else {
            val on = Canvas(side)
            on.translate(-(l - 2).toFloat(), -(t - 2).toFloat())
            InkShapes.draw(on, oneShape, baseScale, fill)
            canvas.drawBitmap(side, (l - 2).toFloat(), (t - 2).toFloat(), smooth)
            side.recycle()
        }
        canvas.restoreToCount(count)
        oneShape.clear()
    }

    /**
     * Makes the page's sharp picture for a page [zoomWidth] pixels wide, when it has none that
     * holds [need] (left, top, right, bottom: the part on the screen, in that page's pixels).
     * The new one reaches [grow] pixels farther on every side.
     */
    suspend fun sharpen(session: NoteSession, pageId: String, look: PageLook, widthPx: Int, zoomWidth: Float, need: IntArray, grow: Int) {
        val pk = pageKey(session.inkKey, pageId)
        load(session, pageId) ?: return
        if (widthPx <= 0 || need[2] <= need[0] || need[3] <= need[1]) return
        withContext(dispatcher) {
            val old = synchronized(sharp) { sharp[pk] }
            if (old != null && old.baseWidthPx == widthPx && kotlin.math.abs(old.zoomWidth - zoomWidth) < 0.01f &&
                need[0] >= old.left && need[1] >= old.top &&
                need[2] <= old.left + old.bitmap.width && need[3] <= old.top + old.bitmap.height
            ) return@withContext
            // A page with no ink yet gets an empty one, so its first stroke lands sharp too.
            val kept = shapesOf(pk) ?: return@withContext
            val scale = zoomWidth / look.width
            // No farther than the page.
            val l = max(0, need[0] - grow)
            val t = max(0, need[1] - grow)
            val r = min(ceil(zoomWidth).toInt(), need[2] + grow)
            val b = min(ceil(look.height * scale).toInt(), need[3] + grow)
            if (r <= l || b <= t) {
                dropSharp(pk)
                return@withContext
            }
            ensureActive()
            val bitmap = newBitmap(r - l, b - t) ?: return@withContext
            val canvas = Canvas(bitmap)
            canvas.translate(-l.toFloat(), -t.toFloat())
            val near = kept.filter { it.right * scale >= l && it.left * scale <= r && it.bottom * scale >= t && it.top * scale <= b }
            drawSharp(canvas, bitmap, l, t, near, look, widthPx, zoomWidth)
            val before = synchronized(sharp) { sharp.put(pk, SharpTile(bitmap, zoomWidth, widthPx, l, t)) }
            if (before != null) settle(before.bitmap)
            main.post { sharpVersions[pk] = (sharpVersions[pk] ?: 0) + 1 }
        }
    }

    /**
     * A finished stroke goes onto the page's sharp picture too, so the page does not turn soft
     * when the pen lifts. The Pencil's goes on at the hand-over, like on the page's own picture
     * ([later], see [Patch]). Ink thread only.
     */
    private fun addSharp(pk: String, shape: InkShape, look: PageLook, widthPx: Int, later: MutableList<Patch>?, take: Take? = null) {
        val tile = synchronized(sharp) { sharp[pk] } ?: return
        if (tile.baseWidthPx != widthPx) {
            dropSharp(pk)
            return
        }
        val scale = tile.zoomWidth / look.width
        // The smoothed Pencil reaches a little past its box: up to one 100% pixel, shown bigger.
        val pad = if (shape.pencil != null) ceil(tile.zoomWidth / widthPx).toInt() + 2 else 2
        val l = max(tile.left, floor(shape.left * scale).toInt() - pad)
        val t = max(tile.top, floor(shape.top * scale).toInt() - pad)
        val r = min(tile.left + tile.bitmap.width, ceil(shape.right * scale).toInt() + pad)
        val b = min(tile.top + tile.bitmap.height, ceil(shape.bottom * scale).toInt() + pad)
        if (r <= l || b <= t) return
        if (later != null) {
            val side = newBitmap(r - l, b - t)
            if (side != null) {
                val x = l - tile.left
                val y = t - tile.top
                val canvas = Canvas(side)
                synchronized(patches) {
                    canvas.drawBitmap(tile.bitmap, -x.toFloat(), -y.toFloat(), null)
                    for (p in patches) {
                        if (p.target === tile.bitmap && !p.done) {
                            canvas.drawBitmap(p.bitmap, (p.left - x).toFloat(), (p.top - y).toFloat(), stamp)
                        }
                    }
                }
                // Undo pieces: the box as it is before the stroke.
                val was = if (take != null) copyOf(side) else null
                canvas.translate(-l.toFloat(), -t.toFloat())
                drawSharp(canvas, side, l, t, listOf(shape), look, widthPx, tile.zoomWidth)
                if (was != null && take != null) {
                    take.sharp = compact(was, side, 0, 0, x, y)
                    take.sharpTarget = tile.bitmap
                    was.recycle()
                }
                val patch = Patch(tile.bitmap, side, x, y)
                synchronized(patches) { patches.add(patch) }
                later.add(patch)
                return
            }
        }
        settle(tile.bitmap)
        val was = if (take != null) grab(tile.bitmap, l - tile.left, t - tile.top, r - l, b - t) else null
        val canvas = Canvas(tile.bitmap)
        canvas.translate(-tile.left.toFloat(), -tile.top.toFloat())
        drawSharp(canvas, tile.bitmap, tile.left, tile.top, listOf(shape), look, widthPx, tile.zoomWidth)
        if (was != null && take != null) {
            take.sharp = compact(was, tile.bitmap, l - tile.left, t - tile.top, l - tile.left, t - tile.top)
            take.sharpTarget = tile.bitmap
            was.recycle()
        }
    }

    /** Draws only [dirty] (in points) of the page's sharp picture again, from [all]. Ink thread only. */
    private fun repairSharp(pk: String, all: List<InkShape>, look: PageLook, dirty: FloatArray) {
        val tile = synchronized(sharp) { sharp[pk] } ?: return
        if (dirty[2] < dirty[0] || dirty[3] < dirty[1]) return
        val scale = tile.zoomWidth / look.width
        val l = max(tile.left, floor(dirty[0] * scale).toInt() - 2)
        val t = max(tile.top, floor(dirty[1] * scale).toInt() - 2)
        val r = min(tile.left + tile.bitmap.width, ceil(dirty[2] * scale).toInt() + 2)
        val b = min(tile.top + tile.bitmap.height, ceil(dirty[3] * scale).toInt() + 2)
        if (r <= l || b <= t) return
        val piece = newBitmap(r - l, b - t) ?: run {
            dropSharp(pk)
            return
        }
        val near = all.filter { it.right >= dirty[0] && it.left <= dirty[2] && it.bottom >= dirty[1] && it.top <= dirty[3] }
        val canvas = Canvas(piece)
        canvas.translate(-l.toFloat(), -t.toFloat())
        drawSharp(canvas, piece, l, t, near, look, tile.baseWidthPx, tile.zoomWidth)
        settle(tile.bitmap)
        Canvas(tile.bitmap).drawBitmap(piece, (l - tile.left).toFloat(), (t - tile.top).toFloat(), replace)
        piece.recycle()
    }

    /**
     * A stroke is being written. While one is, a finished Pencil stroke is not put on its page's
     * picture yet: it is still on the live layer, and the two together would show its specks and
     * soft edges twice, darker (the designer, Build 94: a patch went darker at the lift and
     * stayed so while the next stroke was written). It waits in [pending] until the pen is up.
     */
    @Volatile private var holding = false

    private class Pending(val pk: String, val shape: InkShape, val look: PageLook, val widthPx: Int, val onShown: () -> Unit, val take: Take? = null, val before: ((() -> Unit) -> Unit)? = null)

    /**
     * A finished Pencil stroke's pixels, worked out on the ink thread but not on its page's
     * picture yet: the box of the picture it changes, as that box will look with the stroke in
     * it. It is laid onto the picture ([target]) on the main thread, in the same go that tells
     * the page to draw again and the live layer to switch off (the designer, Build 119: one
     * Pencil stroke went darker for a single frame as the pen lifted). Before, the stroke was
     * drawn straight into the picture on the ink thread, a moment before the live layer was told
     * to let go of it; a screen update in between showed the stroke on its page and on the live
     * layer at once, its specks twice.
     */
    private class Patch(val target: Bitmap, val bitmap: Bitmap, val left: Int, val top: Int) {
        /** It is on [target] now. Read and written only while [patches] is locked. */
        var done = false
    }

    /** The patches not on their pictures yet, oldest first. Also the lock for laying one down. */
    private val patches = ArrayList<Patch>()

    /** Lays a patch over its picture, in place of what was there. Only while [patches] is locked. */
    private val stamp = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    /** Lays [p] onto its picture if it is not there yet. Only while [patches] is locked. */
    private fun lay(p: Patch) {
        if (p.done) return
        p.done = true
        try {
            Canvas(p.target).drawBitmap(p.bitmap, p.left.toFloat(), p.top.toFloat(), stamp)
            p.bitmap.recycle()
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not lay a stroke onto its page picture", e)
        }
    }

    /** The hand-over, on the main thread: these strokes go onto their pages' pictures now. */
    private fun commit(list: List<Patch>) {
        if (list.isEmpty()) return
        synchronized(patches) {
            for (p in list) lay(p)
            patches.removeAll(list.toSet())
        }
    }

    /**
     * Before the ink thread changes or copies [picture] itself: every patch still waiting for it
     * goes on first, in order, so nothing drawn after is lost under a late patch.
     */
    private fun settle(picture: Bitmap) {
        synchronized(patches) {
            val mine = patches.filter { it.target === picture }
            for (p in mine) lay(p)
            patches.removeAll(mine.toSet())
        }
    }

    /** Finished Pencil strokes waiting to go on their pages' pictures. Ink thread only. */
    private val pending = ArrayList<Pending>()

    /**
     * Pencil strokes already on their pages' pictures whose pages do not show them yet, because
     * another stroke started being written just as they were ready. Main thread only.
     */
    private val shownLater = ArrayList<() -> Unit>()

    /** A stroke starts being written ([now] true) or the pen is up again (false). Main thread. */
    fun writing(now: Boolean) {
        holding = now
        if (!now) executor.execute {
            if (!holding) flush()
            // After every stroke before this moment has had its turn: anything still waiting to
            // be shown is shown, unless a stroke is being written again.
            main.post {
                // A hand-over still getting ready shows them itself.
                if (!holding && readying == 0 && shownLater.isNotEmpty()) {
                    val before = readyLater
                    handOver(before) { if (!holding) showWaiting() }
                }
            }
        }
    }

    private fun showWaiting() {
        if (shownLater.isEmpty()) return
        val later = ArrayList(shownLater)
        shownLater.clear()
        for (run in later) run()
    }

    /** How many hand-overs wait for the live layer to be ready for them ([handOver]). Main thread only. */
    private var readying = 0
    /** Gets the live layer ready for the strokes in [shownLater]. Main thread only. */
    private var readyLater: ((() -> Unit) -> Unit)? = null

    /**
     * Runs [run], which puts strokes on their pages, once the live layer is ready for it
     * (item 689): [before] is given what to run, and runs it on the main thread a moment later.
     */
    private fun handOver(before: ((() -> Unit) -> Unit)?, run: () -> Unit) {
        if (before == null) {
            run()
            return
        }
        readying++
        before {
            readying--
            run()
        }
    }

    /**
     * Shows a change on the main thread. A Pencil stroke's ([pencil]) waits while another stroke
     * is being written, and is then shown together with the next one.
     */
    private fun show(pencil: Boolean, before: ((() -> Unit) -> Unit)?, run: () -> Unit) {
        main.post {
            if (pencil && holding) {
                shownLater.add(run)
                readyLater = before
            } else {
                handOver(before) {
                    // Another stroke can have started while the layer got ready.
                    if (pencil && holding) {
                        shownLater.add(run)
                        readyLater = before
                    } else {
                        showWaiting()
                        run()
                    }
                }
            }
        }
    }

    /**
     * Puts every waiting stroke on its page's picture, then shows them all in one go, so the live
     * layer can be handed over for all of them at once. Ink thread only.
     */
    private fun flush(post: Boolean = true): (() -> Unit)? {
        if (pending.isEmpty()) return null
        val batch = ArrayList(pending)
        pending.clear()
        val laid = ArrayList<Patch>()
        for (p in batch) {
            try {
                add(p.pk, p.shape, p.look, p.widthPx, laid, p.take)
                addSharp(p.pk, p.shape, p.look, p.widthPx, laid, p.take)
                keepPiece(p.take)
            } catch (e: Throwable) {
                Log.w("SliverNotes", "Could not add a stroke to its page picture", e)
                unkeep(p.pk)
                dropPictures(p.pk)
            }
        }
        val run: () -> Unit = {
            commit(laid)
            for (p in batch) versions[p.pk] = (versions[p.pk] ?: 0) + 1
            for (p in batch) p.onShown()
        }
        // Not shown here ([post] false): the caller shows them in the same go as its own stroke.
        if (!post) return run
        show(true, batch.last().before, run)
        return null
    }

    private fun pageKey(note: String, pageId: String) = "$note/$pageId"

    /** Earlier Pencil strokes as [UnderField] needs them, by stroke ID, so each is read only once. */
    private val underStrokes = LruCache<Long, UnderStroke>(4096)

    /** Paintbrush strokes as [UnderField] needs them, by stroke ID (item 560). */
    private val underPaints = LruCache<Long, UnderPaint>(4096)

    /**
     * What a Pencil stroke about to be written on this page has under it: the page's Pencil
     * strokes as they are now (the designer). Only the ones in the same color as [color], the
     * opacity aside (the designer: orange over built-up black "should leave whatever the counter
     * first starts at for the orange"; another color is not part of this color's shading). Null
     * when the page has none or is not read in. Main thread.
     */
    fun underField(session: NoteSession, pageId: String, color: Int, ptPerDp: Float): UnderField? {
        val page = synchronized(held) { held.get(pageKey(session.inkKey, pageId)) } ?: return null
        val list = ArrayList<UnderLayer>()
        var pencil = false
        for (item in page.itemsList) {
            if (item.kindCase != Item.KindCase.STROKE) continue
            // Paint over Pencil (item 560): any Paintbrush stroke, in the page's order, takes the
            // Pencil laid before it out of the count where it covers it.
            if (item.stroke.tool == Pens.BRUSH) {
                var p = underPaints.get(item.id)
                if (p != null && p.from !== item.stroke) p = null
                if (p == null) {
                    p = UnderPaint.of(item.stroke) ?: continue
                    underPaints.put(item.id, p)
                }
                list.add(p)
                continue
            }
            if (item.stroke.tool != Pens.PENCIL) continue
            if (((item.stroke.color xor color) and 0x00FFFFFF) != 0) continue
            var u = underStrokes.get(item.id)
            // Read again when the eraser has been over the stroke since (or an erase was undone).
            if (u != null && (u.from !== item.stroke || u.ptPerDp != ptPerDp)) u = null
            if (u == null) {
                u = UnderStroke.of(item.stroke, ptPerDp) ?: continue
                underStrokes.put(item.id, u)
            }
            list.add(u)
            pencil = true
        }
        if (!pencil) return null
        // The field of the stroke before, on this page in this color, hands over what still holds (item 559).
        val key = "${pageKey(session.inkKey, pageId)}/${color and 0x00FFFFFF}/$ptPerDp"
        val field = UnderField(list, underKept.get(key))
        underKept.put(key, field)
        return field
    }

    /** The last [underField] for each page and color, so the next stroke starts from it (item 559). */
    private val underKept = LruCache<String, UnderField>(16)

    /**
     * Paint mixing (item 18.3.4; the designer): the ink already on the page's picture [widthPx]
     * wide, for the Paintbrush to pick up. Fills [out] with the colors of the box ([left], [top],
     * [w] by [h], in pixels of the whole page), 0 where there is no ink or no picture. A stroke
     * finished a moment ago that is not on the picture yet (see [Patch]) is read too. It only
     * reads; nothing of the page changes. Main thread.
     */
    fun readInk(note: String, pageId: String, widthPx: Int, left: Int, top: Int, w: Int, h: Int, out: IntArray, scale: Float = 0f) {
        readPicture(note, pageId, widthPx, left, top, w, h, out)
        // The brush never picks up Pencil (the designer, Build 336). Where a Pencil stroke
        // reaches the box, the box is drawn again here from the page's other ink only, the way
        // the page's picture is drawn, so paint under a Pencil line is still picked up.
        if (scale <= 0f) return
        val all = shapes.get(pageKey(note, pageId)) ?: return
        val x0 = left / scale
        val y0 = top / scale
        val x1 = (left + w) / scale
        val y1 = (top + h) / scale
        if (all.none { it.pencil != null && it.right >= x0 && it.left <= x1 && it.bottom >= y0 && it.top <= y1 }) return
        try {
            val side = mixSide?.takeIf { it.width == w && it.height == h && !it.isRecycled }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { mixSide = it }
            side.eraseColor(0)
            val rest = all.filter { it.pencil == null && it.right >= x0 && it.left <= x1 && it.bottom >= y0 && it.top <= y1 }
            if (rest.isNotEmpty()) {
                val canvas = Canvas(side)
                canvas.translate(-left.toFloat(), -top.toFloat())
                InkShapes.draw(canvas, rest, scale, mixFill)
            }
            side.getPixels(out, 0, w, 0, 0, w, h)
        } catch (e: Throwable) {
            // No picture of the box without Pencil: nothing is picked up there.
            java.util.Arrays.fill(out, 0, w * h, 0)
        }
    }

    /**
     * Paint mixing, both brush styles (items 617, 618): the Paintbrush's paint alone in a box of
     * the page, as [readInk] fills it. The other pens are left out, so the brush never picks up
     * their colors and simply paints over them. Main thread only.
     */
    fun readPaint(note: String, pageId: String, left: Int, top: Int, w: Int, h: Int, out: IntArray, scale: Float) {
        java.util.Arrays.fill(out, 0, w * h, 0)
        val all = shapes.get(pageKey(note, pageId)) ?: return
        // The paint is drawn in big blocks, each kept from stroke to stroke, and the brush's small
        // squares are copied out of them: a stroke of the Textured brush is slow to draw without
        // the graphics chip, so it is drawn once into each block it touches and never again.
        if (all !== paintOf || scale != paintScale) paintSync(all, scale)
        var y = top
        while (y < top + h) {
            val by = Math.floorDiv(y, PAINT_BLOCK)
            val yEnd = min(top + h, (by + 1) * PAINT_BLOCK)
            var x = left
            while (x < left + w) {
                val bx = Math.floorDiv(x, PAINT_BLOCK)
                val xEnd = min(left + w, (bx + 1) * PAINT_BLOCK)
                val key = (bx.toLong() shl 32) or (by.toLong() and 0xFFFFFFFFL)
                val block = if (paintBlocks.containsKey(key)) paintBlocks[key] else {
                    paintBlock(paintInk, bx * PAINT_BLOCK, by * PAINT_BLOCK, scale).also { paintBlocks[key] = it }
                }
                if (block != null) {
                    try {
                        block.getPixels(
                            out, (y - top) * w + (x - left), w,
                            x - bx * PAINT_BLOCK, y - by * PAINT_BLOCK, xEnd - x, yEnd - y,
                        )
                    } catch (e: Throwable) {
                        // No picture of the paint in the block: nothing is picked up there.
                    }
                }
                x = xEnd
            }
            y = yEnd
        }
    }

    /**
     * [readPaint]'s blocks are brought up to the page's ink [all] (item 647). When the Paintbrush's
     * strokes are the ones the blocks were drawn from with new ones after them, only the new
     * strokes are painted, onto the blocks they touch, on top of the paint already there ([paintAdd]):
     * the same paint as painting every stroke again in its order. Anything else (an erase, Undo, another
     * page, another size) starts the blocks over.
     */
    private fun paintSync(all: List<InkShape>, scale: Float) {
        val ink = all.filter { it.brush }
        val old = paintInk
        var same = scale == paintScale && ink.size >= old.size && paintBlocks.size <= PAINT_MOST
        if (same) {
            for (i in old.indices) if (ink[i] !== old[i]) {
                same = false
                break
            }
        }
        if (!same) {
            paintClear()
        } else if (ink.size > old.size) {
            val added = ink.subList(old.size, ink.size)
            try {
                paintAdd(added, scale)
            } catch (e: Throwable) {
                // A block may be half drawn: all of them are drawn again when next read.
                paintClear()
            }
        }
        paintOf = all
        paintInk = ink
        paintScale = scale
    }

    /**
     * The new strokes [added] go onto the blocks they touch, on top of the paint already there.
     * The chip paints them once, in the box they cover among those blocks, and each block takes
     * its part of that picture; without the chip each block has them drawn the old way.
     */
    private fun paintAdd(added: List<InkShape>, scale: Float) {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (s in added) {
            l = min(l, s.left)
            t = min(t, s.top)
            r = max(r, s.right)
            b = max(b, s.bottom)
        }
        // The blocks the new strokes reach, and the box of those blocks' pixels.
        val touched = ArrayList<MutableMap.MutableEntry<Long, Bitmap?>>()
        var bl = Int.MAX_VALUE
        var bt = Int.MAX_VALUE
        var br = Int.MIN_VALUE
        var bb = Int.MIN_VALUE
        for (entry in paintBlocks.entries) {
            val left = (entry.key shr 32).toInt() * PAINT_BLOCK
            val top = entry.key.toInt() * PAINT_BLOCK
            if (paintIn(added, left, top, scale).isEmpty()) continue
            touched.add(entry)
            bl = min(bl, left)
            bt = min(bt, top)
            br = max(br, left + PAINT_BLOCK)
            bb = max(bb, top + PAINT_BLOCK)
        }
        if (touched.isEmpty()) return
        bl = max(bl, floor(l * scale).toInt() - 2)
        bt = max(bt, floor(t * scale).toInt() - 2)
        br = min(br, ceil(r * scale).toInt() + 2)
        bb = min(bb, ceil(b * scale).toInt() + 2)
        val layer = if (br > bl && bb > bt) paintChip(bl, bt, br - bl, bb - bt, added, scale) else null
        for (entry in touched) {
            val left = (entry.key shr 32).toInt() * PAINT_BLOCK
            val top = entry.key.toInt() * PAINT_BLOCK
            val block = entry.value
                ?: Bitmap.createBitmap(PAINT_BLOCK, PAINT_BLOCK, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(block)
            canvas.translate(-left.toFloat(), -top.toFloat())
            if (layer != null) {
                // The chip's picture may be larger than the box: only the box's part is laid down.
                canvas.drawBitmap(layer, Rect(0, 0, br - bl, bb - bt), Rect(bl, bt, br, bb), null)
            } else {
                InkShapes.draw(canvas, paintIn(added, left, top, scale), scale, paintFill)
            }
            entry.setValue(block)
        }
        layer?.recycle()
    }

    /**
     * [ink] painted by the chip in the box of page pixels at ([left], [top]), [w] by [h], as the
     * chip paints the page's own picture; null when it could not. The picture may be larger than
     * the box.
     */
    private fun paintChip(left: Int, top: Int, w: Int, h: Int, ink: List<InkShape>, scale: Float): Bitmap? =
        ChipPaint.paint(w, h) { chip ->
            chip.translate(-left.toFloat(), -top.toFloat())
            InkShapes.draw(chip, ink, scale, paintFill)
        }

    /** [readPaint]'s blocks are let go. Main thread only. */
    private fun paintClear() {
        for (block in paintBlocks.values) block?.recycle()
        paintBlocks.clear()
    }

    /** The strokes of [ink] that reach into the block at ([left], [top]). */
    private fun paintIn(ink: List<InkShape>, left: Int, top: Int, scale: Float): List<InkShape> {
        val x0 = left / scale
        val y0 = top / scale
        val x1 = (left + PAINT_BLOCK) / scale
        val y1 = (top + PAINT_BLOCK) / scale
        return ink.filter { it.right >= x0 && it.left <= x1 && it.bottom >= y0 && it.top <= y1 }
    }

    /** One block of [readPaint]: the Paintbrush's paint alone, [ink]; null when there is none in it. */
    private fun paintBlock(ink: List<InkShape>, left: Int, top: Int, scale: Float): Bitmap? {
        val paint = paintIn(ink, left, top, scale)
        if (paint.isEmpty()) return null
        return try {
            val block = Bitmap.createBitmap(PAINT_BLOCK, PAINT_BLOCK, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(block)
            canvas.translate(-left.toFloat(), -top.toFloat())
            // The chip paints the block when it can; the old way otherwise.
            val layer = paintChip(left, top, PAINT_BLOCK, PAINT_BLOCK, paint, scale)
            if (layer != null) {
                canvas.drawBitmap(layer, Rect(0, 0, PAINT_BLOCK, PAINT_BLOCK), Rect(left, top, left + PAINT_BLOCK, top + PAINT_BLOCK), null)
                layer.recycle()
            } else {
                InkShapes.draw(canvas, paint, scale, paintFill)
            }
            block
        } catch (e: Throwable) {
            // No picture of the paint in the block: nothing is picked up there.
            null
        }
    }

    /**
     * [readPaint]'s blocks, for the Paintbrush's strokes [paintInk] of the page ink [paintOf] at
     * [paintScale]; started over past [PAINT_MOST] of them. Main thread only.
     */
    private const val PAINT_BLOCK = 256
    private const val PAINT_MOST = 96
    private val paintBlocks = HashMap<Long, Bitmap?>()
    private var paintOf: List<InkShape>? = null
    private var paintInk: List<InkShape> = emptyList()
    private var paintScale = 0f

    /** [readPaint]'s paint for drawing a block. Main thread only. */
    private val paintFill = InkShapes.fillPaint()

    /** [readInk]'s small picture to draw a box on without Pencil, and its paint. Main thread only. */
    private var mixSide: Bitmap? = null
    private val mixFill = InkShapes.fillPaint()

    /** The box of the page's picture as it is, every pen's ink in it. Main thread. */
    private fun readPicture(note: String, pageId: String, widthPx: Int, left: Int, top: Int, w: Int, h: Int, out: IntArray) {
        java.util.Arrays.fill(out, 0, w * h, 0)
        val picture = pictures.get(key(note, pageId, widthPx)) ?: return
        val bitmap = picture.bitmap
        synchronized(patches) {
            if (bitmap.isRecycled) return
            val l = max(left, picture.left)
            val t = max(top, picture.top)
            val r = min(left + w, picture.left + bitmap.width)
            val b = min(top + h, picture.top + bitmap.height)
            if (r > l && b > t) {
                bitmap.getPixels(out, (t - top) * w + (l - left), w, l - picture.left, t - picture.top, r - l, b - t)
            }
            for (p in patches) {
                if (p.target !== bitmap || p.done || p.bitmap.isRecycled) continue
                // The patch's box, in pixels of the whole page.
                val pl = picture.left + p.left
                val pt = picture.top + p.top
                val l2 = max(left, pl)
                val t2 = max(top, pt)
                val r2 = min(left + w, pl + p.bitmap.width)
                val b2 = min(top + h, pt + p.bitmap.height)
                if (r2 > l2 && b2 > t2) {
                    p.bitmap.getPixels(out, (t2 - top) * w + (l2 - left), w, l2 - pl, t2 - pt, r2 - l2, b2 - t2)
                }
            }
        }
    }

    private fun key(note: String, pageId: String, widthPx: Int) = "$note/$pageId/$widthPx"

    /** The page's picture number; reading it in a drawing makes the drawing follow it. */
    fun version(note: String, pageId: String): Int = versions[pageKey(note, pageId)] ?: 0

    /** The page's ink picture if it is already drawn at this width. */
    fun cached(note: String, pageId: String, widthPx: Int): InkPicture? = pictures.get(key(note, pageId, widthPx))

    /** The page's strokes, if they are read in; a stroke can be drawn on it only then. */
    fun page(note: String, pageId: String): Page? = held.get(pageKey(note, pageId))

    /** Reads the page's strokes in, if they are not already. Null when the page cannot be read. */
    suspend fun load(session: NoteSession, pageId: String): Page? {
        val pk = pageKey(session.inkKey, pageId)
        held.get(pk)?.let { return it }
        val read = session.readPage(pageId) ?: return null
        // A stroke saved while this was being read wins: the page as it is now is kept.
        synchronized(held) {
            held.get(pk)?.let { return it }
            held.put(pk, read)
        }
        return read
    }

    /** The page's kept shapes, built from its strokes if needed. Ink thread only. */
    private fun shapesOf(pk: String): List<InkShape>? {
        shapes.get(pk)?.let { return it }
        if (pk in bare) return emptyList()
        val page = held.get(pk) ?: return null
        val built = InkShapes.of(page)
        if (built.isEmpty()) {
            if (bare.size > 20000) bare.clear()
            bare.add(pk)
            glazes.remove(pk)
        } else {
            keep(pk, built)
        }
        return built
    }

    /**
     * The page's ink picture [widthPx] wide, drawn off the main thread. Null when the page has no
     * ink to show or cannot be read. Its strokes are read in too, so the page can be drawn on.
     */
    suspend fun picture(session: NoteSession, pageId: String, look: PageLook, widthPx: Int): InkPicture? {
        val note = session.inkKey
        load(session, pageId) ?: return null
        if (widthPx <= 0) return null
        val k = key(note, pageId, widthPx)
        pictures.get(k)?.let { return it }
        val pk = pageKey(note, pageId)
        return withContext(dispatcher) {
            pictures.get(k)?.let { return@withContext it }
            val kept = shapesOf(pk) ?: return@withContext null
            if (kept.none { !it.glaze }) return@withContext null
            ensureActive()
            draw(kept, look, widthPx, pk)?.also { pictures.put(k, it) }
        }
    }

    /**
     * A finished stroke goes on its page. On the main thread, right
     * away: it goes into the page's strokes and the page is saved (hard rule A2; Appendix B
     * section 7). Then, on the ink thread, its shape is built once and only it is added to the
     * page's picture [widthPx] wide. [onShown] runs on the main thread once the page shows it;
     * [before] gets the live layer ready first ([handOver]).
     * Returns the stroke's place among the page's items, or -1 when the page's strokes are not
     * read in; nothing is saved then.
     */
    fun addStroke(
        session: NoteSession,
        pageId: String,
        look: PageLook,
        widthPx: Int,
        item: Item,
        before: ((() -> Unit) -> Unit)? = null,
        onShown: () -> Unit,
    ): Int {
        val note = session.inkKey
        val pk = pageKey(note, pageId)
        var index = -1
        var was: Page? = null
        val page = synchronized(held) {
            val now = held.get(pk) ?: return -1
            was = now
            index = now.itemsCount
            now.toBuilder().addItems(item).build().also { held.put(pk, it) }
        }
        session.savePage(pageId, page)
        // Undo pieces: the page's state before and after this stroke.
        val take = try {
            val from = stateOf(pk, was!!)
            val after = stateStep(from, item)
            states[pk] = Pair(page, after)
            if (from != after) Take(pk, from, after, 0L) else null
        } catch (e: Throwable) {
            null
        }
        executor.execute {
            var pencil = false
            var waited: (() -> Unit)? = null
            val laid = ArrayList<Patch>()
            try {
                val shape = if (item.kindCase == Item.KindCase.STROKE && InkShapes.builds(item.stroke)) {
                    InkShapes.shapeOf(item.id, item.stroke)
                } else null
                // The Smooth Paintbrush is handed over as the Pencil is (the designer, Build 135:
                // a see-through stroke flashed darker when the pen lifted): its picture changes
                // only at the hand-over, the same moment the live layer is switched off.
                pencil = shape?.pencil != null ||
                    (shape != null && (InkShapes.isSmoothBrush(item.stroke) || TexturedInk.isTextured(item.stroke)))
                if (shape != null && shape.pencil != null) {
                    // The Pencil's texture is worked out now, while the live layer still shows
                    // the stroke; if another stroke is being written, it then waits (see [holding]).
                    // The chip works it out (item 548); the old way then fills in whatever the chip did not take.
                    if (widthPx > 0) {
                        PencilChip.warm(listOf(shape), widthPx / look.width, InkShapes.ptPerDp)
                        InkShapes.warm(shape, widthPx / look.width)
                    }
                    if (holding) {
                        pending.add(Pending(pk, shape, look, widthPx, onShown, take, before))
                        return@execute
                    }
                }
                // Strokes go on their pages in the order they were written. The Pencil strokes
                // that waited are shown in the same go as this one when it is handed over the
                // same way, so the live layer lets go of all of them at once (the designer: the
                // waiting strokes flashed darker for a frame when the pen rested; they were on
                // their page a moment before the last stroke was, with the live layer still on).
                waited = flush(post = !pencil)
                if (shape != null && shape.glaze) {
                    // The Highlighter: it only joins the page's shapes; the
                    // page lays it on, multiplied, when it is told to draw again below.
                    addGlaze(pk, shape)
                    // No picture holds the Highlighter, so Undo has nothing to lay back.
                    take?.inkFree = true
                    take?.base = Tiles(0, 0, 0, 0, IntArray(0), null)
                } else if (shape != null && shape.behind) {
                    // The Marker goes behind the ink already there (item 15): the stroke joins
                    // the page's shapes in its place, and its box is drawn again.
                    addBehind(pk, shape, look, widthPx, take)
                } else if (shape != null) {
                    add(pk, shape, look, widthPx, if (pencil || before != null) laid else null, take)
                    addSharp(pk, shape, look, widthPx, if (pencil || before != null) laid else null, take)
                }
                if (shape != null) keepPiece(take)
            } catch (e: Throwable) {
                // The stroke is saved either way; the page is drawn again from its strokes.
                Log.w("SliverNotes", "Could not add a stroke to its page picture", e)
                unkeep(pk)
                dropPictures(pk)
            }
            val first = waited
            show(pencil, before) {
                first?.invoke()
                commit(laid)
                versions[pk] = (versions[pk] ?: 0) + 1
                onShown()
            }
        }
        return index
    }

    /**
     * A Highlighter stroke joins the page's kept shapes. No picture changes:
     * the Highlighter is not in them. Ink thread only.
     */
    private fun addGlaze(pk: String, shape: InkShape) {
        bare.remove(pk)
        val kept = shapes.get(pk)
        if (kept != null && kept.any { it.id == shape.id }) return
        // Kept shapes not built yet are built from the page's strokes, which have the new one.
        val all = if (kept != null) InkShapes.layered(kept + shape) else shapesOf(pk) ?: listOf(shape)
        keep(pk, all)
    }

    /**
     * A Highlighter or Marker stroke (item 15) joins the page's kept shapes behind the other ink,
     * and the box it covers is drawn again from all of them. Ink thread only.
     */
    private fun addBehind(pk: String, shape: InkShape, look: PageLook, widthPx: Int = 0, take: Take? = null) {
        bare.remove(pk)
        val kept = shapes.get(pk)
        if (kept != null && kept.any { it.id == shape.id }) {
            dropPictures(pk)
            return
        }
        val all = if (kept != null) InkShapes.layered(kept + shape) else shapesOf(pk) ?: listOf(shape)
        keep(pk, all)
        val dirty = floatArrayOf(shape.left - 1f, shape.top - 1f, shape.right + 1f, shape.bottom + 1f)
        // Each picture is drawn again where it covers the box, or let go and drawn again whole.
        repairTaking(take, pk, look, null, dirty, if (widthPx > 0) widthPx else null) { repair(pk, all, look, null, dirty) }
    }

    /**
     * Adds one stroke's shape to the page's kept shapes and its picture. Ink thread only. With
     * [later] (the Pencil), a stroke that fits inside the picture is not drawn into it here: its
     * [Patch] is added to [later], for [commit] at the hand-over.
     */
    private fun add(pk: String, shape: InkShape, look: PageLook, widthPx: Int, later: MutableList<Patch>? = null, take: Take? = null) {
        bare.remove(pk)
        val kept = shapes.get(pk)
        if (kept != null && kept.any { it.id == shape.id }) {
            // Never expected: the page's shapes were built from its strokes while this one was
            // waiting, so they have it already. Its pictures are drawn again from the shapes.
            dropPictures(pk)
            return
        }
        // Kept shapes not built yet are built from the page's strokes, which have the new one.
        val all = if (kept != null) (kept + shape).also { keep(pk, it) } else shapesOf(pk) ?: listOf(shape)
        val k = "$pk/$widthPx"
        // Pictures at other widths (from before the tablet was turned) are drawn again when needed.
        for (other in pictures.snapshot().keys) if (other.startsWith("$pk/") && other != k) pictures.remove(other)
        val old = pictures.get(k)
        if (old == null) {
            if (widthPx > 0) draw(all, look, widthPx, pk)?.let { pictures.put(k, it) }
            return
        }
        val scale = widthPx / look.width
        val box = pixelBox(listOf(shape), look, widthPx) ?: return
        val inside = box[0] >= old.left && box[1] >= old.top &&
            box[2] <= old.left + old.bitmap.width && box[3] <= old.top + old.bitmap.height
        if (inside && later != null) {
            // The Pencil: the stroke's box of the picture is copied to the side, with any patch
            // still waiting for that box, and the stroke is drawn onto the copy.
            val w = box[2] - box[0]
            val h = box[3] - box[1]
            val side = newBitmap(w, h)
            if (side != null) {
                val l = box[0] - old.left
                val t = box[1] - old.top
                val canvas = Canvas(side)
                synchronized(patches) {
                    canvas.drawBitmap(old.bitmap, -l.toFloat(), -t.toFloat(), null)
                    for (p in patches) {
                        if (p.target === old.bitmap && !p.done) {
                            canvas.drawBitmap(p.bitmap, (p.left - l).toFloat(), (p.top - t).toFloat(), stamp)
                        }
                    }
                }
                // Undo pieces: the box as it is before the stroke.
                val was = if (take != null) copyOf(side) else null
                if (shape.brush && shape.mix == null && shape.textured == null) {
                    // The Smooth Paintbrush with no picked up color, at the pen lift (item 625):
                    // one stroke is one outline filled once, so it is laid straight onto the
                    // copy, as the Fountain's is. Handing a single stroke to the chip and
                    // bringing its picture back took far longer than the fill itself.
                    val straight = Canvas(side)
                    straight.translate(-box[0].toFloat(), -box[1].toFloat())
                    InkShapes.draw(straight, listOf(shape), scale, fill)
                } else if (shape.brush && shape.mix != null && shape.textured == null && shape.cut == null) {
                    // The same with picked up colors (item 628): laid straight onto the copy.
                    val straight = Canvas(side)
                    straight.translate(-box[0].toFloat(), -box[1].toFloat())
                    InkShapes.drawMixedStraight(straight, shape, scale)
                } else {
                    paintInk(side, box[0], box[1], listOf(shape), scale)
                }
                if (was != null && take != null) {
                    take.base = compact(was, side, 0, 0, box[0], box[1])
                    take.widthPx = widthPx
                    was.recycle()
                }
                val patch = Patch(old.bitmap, side, l, t)
                synchronized(patches) { patches.add(patch) }
                later.add(patch)
                return
            }
        }
        if (inside) {
            // Only the new stroke is drawn, onto the picture as it is. Its pixels on the screen
            // are under the live stroke until the page has it.
            settle(old.bitmap)
            val was = if (take != null) grab(old.bitmap, box[0] - old.left, box[1] - old.top, box[2] - box[0], box[3] - box[1]) else null
            paintInk(old.bitmap, old.left, old.top, listOf(shape), scale)
            if (was != null && take != null) {
                take.base = compact(was, old.bitmap, box[0] - old.left, box[1] - old.top, box[0], box[1])
                take.widthPx = widthPx
                was.recycle()
            }
            return
        }
        // The stroke reaches past the picture: a bigger picture, the old one laid in, then the stroke.
        val l = min(box[0], old.left)
        val t = min(box[1], old.top)
        val r = max(box[2], old.left + old.bitmap.width)
        val b = max(box[3], old.top + old.bitmap.height)
        val bitmap = newBitmap(r - l, b - t) ?: return
        val canvas = Canvas(bitmap)
        settle(old.bitmap)
        // Undo pieces: the stroke's box before the stroke, empty where the old picture did not reach.
        val was = if (take != null) grab(old.bitmap, box[0] - old.left, box[1] - old.top, box[2] - box[0], box[3] - box[1]) else null
        canvas.drawBitmap(old.bitmap, (old.left - l).toFloat(), (old.top - t).toFloat(), null)
        paintInk(bitmap, l, t, listOf(shape), scale)
        if (was != null && take != null) {
            take.base = compact(was, bitmap, box[0] - l, box[1] - t, box[0], box[1])
            take.widthPx = widthPx
            was.recycle()
        }
        pictures.put(k, InkPicture(bitmap, l, t, widthPx))
    }

    /**
     * One pass of the eraser. On the main thread, right away: the
     * page's strokes become [items]. Nothing is saved yet; [save] does that when the touch ends.
     * Then, on the ink thread: the shapes of the strokes taken off ([removed]) go, the new pieces
     * ([added]) get theirs, the shapes are put in the order [order], and only the box [dirty] (in
     * points) of the page's picture is drawn again. Undo and Redo use it too, with no [widthPx]:
     * then the page's picture is repaired at every width it is kept at.
     */
    fun erased(
        session: NoteSession,
        pageId: String,
        look: PageLook,
        widthPx: Int?,
        items: List<Item>,
        removed: LongArray,
        added: List<Item>,
        order: LongArray,
        dirty: FloatArray,
    ) {
        val pk = pageKey(session.inkKey, pageId)
        synchronized(held) {
            val now = held.get(pk) ?: return
            held.put(pk, now.toBuilder().clearItems().addAllItems(items).build())
        }
        executor.execute {
            try {
                val byId = HashMap<Long, InkShape>()
                for (shape in shapesOf(pk) ?: emptyList()) byId[shape.id] = shape
                // A Pencil shape taken off is kept for a while with its texture: an Undo brings
                // it back as it was, and a carved stroke takes its texture over.
                for (id in removed) byId.remove(id)?.let { InkShapes.retire(it) }
                for (item in added) {
                    if (byId.containsKey(item.id)) continue
                    InkShapes.shapeOf(item.id, item.stroke)?.let { byId[item.id] = it }
                }
                val inOrder = ArrayList<InkShape>(order.size)
                for (id in order) byId[id]?.let { inOrder.add(it) }
                // The Highlighter and the Marker stay behind the other ink (item 15).
                val all = InkShapes.layered(inOrder)
                bare.remove(pk)
                keep(pk, all)
                repair(pk, all, look, widthPx, dirty)
            } catch (e: Throwable) {
                // The page's strokes are right either way; the page is drawn again from them.
                Log.w("SliverNotes", "Could not repair a page picture after erasing", e)
                unkeep(pk)
                dropPictures(pk)
            }
            main.post { versions[pk] = (versions[pk] ?: 0) + 1 }
        }
    }

    /** Passes of the stroke eraser waiting for the ink thread, by page. Locked on itself. */
    private class Waiting(var look: PageLook, var widthPx: Int?) {
        /** Undo pieces: the page's state before the first of these passes and after the last. */
        var from = 0L
        var to = 0L
        var states = false
        val ops = ArrayList<Pair<LongArray, List<Item>>>()
        var order = LongArray(0)
        val boxes = ArrayList<FloatArray>()
    }

    private val waiting = HashMap<String, Waiting>()

    /**
     * One pass of the stroke eraser (the designer, Build 332: "still very slow"). As
     * [erased], its own copy: the page's strokes become [items] at once. But the ink thread takes
     * every pass that has come in since it last looked together: the shapes change pass by pass
     * in the same order, and the page's picture is then drawn again once for each box, boxes that
     * touch joined into one. Each pass used to wait its turn and draw its stroke's whole box again
     * by itself, so on a full page the passes queued up behind the pen.
     */
    fun erasedSoon(
        session: NoteSession,
        pageId: String,
        look: PageLook,
        widthPx: Int?,
        items: List<Item>,
        removed: LongArray,
        added: List<Item>,
        order: LongArray,
        dirty: FloatArray,
    ) {
        val pk = pageKey(session.inkKey, pageId)
        var passFrom = 0L
        var passTo = 0L
        var passStates = false
        synchronized(held) {
            val now = held.get(pk) ?: return
            val next = now.toBuilder().clearItems().addAllItems(items).build()
            held.put(pk, next)
            try {
                passFrom = stateOf(pk, now)
                passTo = stateOf(pk, next)
                passStates = true
            } catch (e: Throwable) {
                passStates = false
            }
        }
        val first = synchronized(waiting) {
            val had = waiting[pk]
            val w = had ?: Waiting(look, widthPx).also {
                waiting[pk] = it
                it.from = passFrom
                it.states = passStates
            }
            w.to = passTo
            if (!passStates) w.states = false
            w.look = look
            w.widthPx = widthPx
            w.ops += removed to added
            w.order = order
            if (dirty[2] >= dirty[0] && dirty[3] >= dirty[1]) {
                var box = dirty.copyOf()
                var i = 0
                while (i < w.boxes.size) {
                    val o = w.boxes[i]
                    if (o[0] <= box[2] && o[2] >= box[0] && o[1] <= box[3] && o[3] >= box[1]) {
                        box = floatArrayOf(min(o[0], box[0]), min(o[1], box[1]), max(o[2], box[2]), max(o[3], box[3]))
                        w.boxes.removeAt(i)
                        i = 0
                    } else {
                        i++
                    }
                }
                w.boxes += box
            }
            had == null
        }
        // The passes before this one are still waiting: the ink thread takes this one with them.
        if (!first) return
        executor.execute {
            val w = synchronized(waiting) { waiting.remove(pk) } ?: return@execute
            try {
                val byId = HashMap<Long, InkShape>()
                for (shape in shapesOf(pk) ?: emptyList()) byId[shape.id] = shape
                for ((gone, made) in w.ops) {
                    for (id in gone) byId.remove(id)?.let { InkShapes.retire(it) }
                    for (item in made) {
                        if (byId.containsKey(item.id)) continue
                        InkShapes.shapeOf(item.id, item.stroke)?.let { byId[item.id] = it }
                    }
                }
                val inOrder = ArrayList<InkShape>(w.order.size)
                for (id in w.order) byId[id]?.let { inOrder.add(it) }
                // The Highlighter and the Marker stay behind the other ink (item 15).
                val all = InkShapes.layered(inOrder)
                bare.remove(pk)
                keep(pk, all)
                if (w.boxes.isEmpty()) {
                    repair(pk, all, w.look, w.widthPx, floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE))
                } else {
                    // Undo pieces: one touch of the stroke eraser can be several of these goes, so
                    // its pieces are linked ([CHAIN]) and Undo lays them back one after the other.
                    val take = if (w.states && w.from != w.to) Take(pk, w.from, w.to, CHAIN) else null
                    val union = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
                    for (box in w.boxes) {
                        union[0] = min(union[0], box[0])
                        union[1] = min(union[1], box[1])
                        union[2] = max(union[2], box[2])
                        union[3] = max(union[3], box[3])
                    }
                    repairTaking(take, pk, w.look, w.widthPx, union, w.widthPx) {
                        for (box in w.boxes) repair(pk, all, w.look, w.widthPx, box)
                    }
                    keepPiece(take)
                }
            } catch (e: Throwable) {
                // The page's strokes are right either way; the page is drawn again from them.
                Log.w("SliverNotes", "Could not repair a page picture after erasing", e)
                unkeep(pk)
                dropPictures(pk)
            }
            main.post { versions[pk] = (versions[pk] ?: 0) + 1 }
        }
    }

    /**
     * One touch of the area eraser with the eraser mask (the reference app's
     * way, items 98, 99 and 183.3, the designer on Build 79: "much snappier"). While the eraser moves the
     * screen wipes its path out of the page's ink by itself ([com.atlvscw.slivernotes.ui.EraseMasks]),
     * so no ink is drawn again: each pass only has its shapes worked out here ([erasedQuiet]),
     * and the page's strokes and picture change once, when the touch ends ([erasedDone]).
     */
    class EraseRun internal constructor(internal val pk: String) {
        /** The shapes of the pieces the passes made so far, by ID. Ink thread only. */
        internal val made = HashMap<Long, InkShape>()

        /** Every stroke a pass took off. Ink thread only. */
        internal val gone = HashSet<Long>()

        /** A pass could not be worked out: the page is drawn again from its strokes at the end. */
        @Volatile
        internal var failed = false
    }

    /** Starts a touch of the area eraser on the page. Main thread. */
    fun eraseRun(session: NoteSession, pageId: String) = EraseRun(pageKey(session.inkKey, pageId))

    /**
     * One pass of a touch held back for its end: on the ink thread, the shapes of the strokes
     * taken off ([removed]) are retired and the new pieces ([added]) get theirs, in the same
     * order and with the same steps as [erased], so a carved Pencil stroke takes its texture over
     * pass by pass. The page's strokes, shapes and picture are not touched.
     */
    fun erasedQuiet(run: EraseRun, removed: LongArray, added: List<Item>) {
        executor.execute {
            if (run.failed) return@execute
            try {
                val now = shapesOf(run.pk)
                for (id in removed) {
                    val shape = run.made.remove(id) ?: now?.firstOrNull { it.id == id }
                    shape?.let { InkShapes.retire(it) }
                    run.gone.add(id)
                }
                for (item in added) {
                    if (run.made.containsKey(item.id)) continue
                    InkShapes.shapeOf(item.id, item.stroke)?.let { run.made[item.id] = it }
                }
            } catch (e: Throwable) {
                Log.w("SliverNotes", "Could not work out an eraser pass", e)
                run.failed = true
            }
        }
    }

    /**
     * The end of a touch of the area eraser. On the main thread, right away: the page's strokes
     * become [items] (nothing is saved yet; [save] does that). Then, on the ink thread, after
     * every pass of [run]: the strokes it took off leave the page's shapes, the pieces left get
     * theirs, in the order [order], and the box [dirty] (in points, every pass's together) of the
     * page's picture is drawn again, once. [onShown] runs on the main thread together with the
     * page being told to draw again, so the eraser's mask goes in that very drawing.
     */
    fun erasedDone(
        session: NoteSession,
        pageId: String,
        look: PageLook,
        widthPx: Int?,
        run: EraseRun,
        items: List<Item>,
        order: LongArray,
        dirty: FloatArray,
        onShown: () -> Unit,
    ) {
        val pk = run.pk
        var take: Take? = null
        synchronized(held) {
            val now = held.get(pk)
            if (now != null) {
                val next = now.toBuilder().clearItems().addAllItems(items).build()
                held.put(pk, next)
                // Undo pieces: the page's state before and after this touch.
                try {
                    val from = stateOf(pk, now)
                    val to = stateOf(pk, next)
                    if (from != to) take = Take(pk, from, to, 0L)
                } catch (e: Throwable) {
                    take = null
                }
            }
        }
        executor.execute {
            try {
                if (run.failed) throw IllegalStateException("an eraser pass failed")
                val byId = HashMap<Long, InkShape>()
                for (shape in shapesOf(pk) ?: emptyList()) byId[shape.id] = shape
                // Strokes taken off whose shapes were not retired by a pass (shapes read in late).
                for (id in run.gone) byId.remove(id)?.let { if (run.made[id] == null) InkShapes.retire(it) }
                val inOrder = ArrayList<InkShape>(order.size)
                var byItem: HashMap<Long, Item>? = null
                for (id in order) {
                    var shape = byId[id] ?: run.made[id]
                    if (shape == null) {
                        // Never expected: a stroke left on the page with no shape yet gets one now.
                        val map = byItem ?: HashMap<Long, Item>().also { m ->
                            for (item in items) m[item.id] = item
                            byItem = m
                        }
                        val item = map[id]
                        if (item != null && item.kindCase == Item.KindCase.STROKE) shape = InkShapes.shapeOf(id, item.stroke)
                    }
                    if (shape != null) inOrder.add(shape)
                }
                // The Highlighter and the Marker stay behind the other ink (item 15).
                val all = InkShapes.layered(inOrder)
                bare.remove(pk)
                keep(pk, all)
                repairTaking(take, pk, look, widthPx, dirty, widthPx) { repair(pk, all, look, widthPx, dirty) }
                keepPiece(take)
            } catch (e: Throwable) {
                // The page's strokes are right either way; the page is drawn again from them.
                Log.w("SliverNotes", "Could not repair a page picture after erasing", e)
                unkeep(pk)
                dropPictures(pk)
            } finally {
                main.post {
                    versions[pk] = (versions[pk] ?: 0) + 1
                    onShown()
                }
            }
        }
    }

    // ---- Undo pieces (the order of items 428 and 430.2) ----
    //
    // Undo and Redo used to draw the changed box of the page's picture again from every stroke
    // that reaches it, which is slow on a page of heavy marks (the designer, Builds 79 and 332). Now, when a
    // stroke or an erase changes a box of the picture, the box as it was before is kept (only
    // its 128 px squares that really changed). Undo lays those squares back and keeps the ones
    // it covers for Redo, which lays them back the same way. A piece is only used when the
    // page's strokes are exactly the ones it was kept for ([stateOf]); anything else (a zoom to
    // another width, a picture let go, a piece let go for memory) draws the box again as before.

    /** All pieces together stay under this; the oldest go first. */
    private const val PIECE_BUDGET = 96L * 1024 * 1024

    /** How many pixels of Pencil strokes have their tiles worked out in one step after a page was shown ([warmLater]). */
    private const val WARM_PIXELS = 4L * 1024 * 1024

    /** The side of one kept square, in pixels. */
    private const val CELL = 128

    /** Squares to a row in a piece's picture. */
    private const val ROW = 16

    /** Marks the pieces of the stroke eraser, which Undo may lay back several in a row. */
    private const val CHAIN = 1L

    /** The state each held page was last found in, by note and page. Locked on itself. */
    private val states: MutableMap<String, Pair<Page, Long>> = Collections.synchronizedMap(HashMap<String, Pair<Page, Long>>())

    /** One more stroke at the end of a page in state [state]. */
    private fun stateStep(state: Long, item: Item): Long {
        if (item.kindCase != Item.KindCase.STROKE) return state
        var h = (state xor item.id) * 1099511628211L
        h = (h xor System.identityHashCode(item).toLong()) * 1099511628211L
        return h
    }

    /**
     * A number for the strokes of a page as they are: the same number only for the very same
     * strokes in the same order. Typed text, pictures, stickies and tape are not part of it,
     * since they are not in the ink picture.
     */
    fun stateOf(items: List<Item>): Long {
        var h = -3750763034362895579L
        for (item in items) h = stateStep(h, item)
        return h
    }

    /** [stateOf] for a held page, worked out once for each. */
    private fun stateOf(pk: String, page: Page): Long {
        val had = states[pk]
        if (had != null && had.first === page) return had.second
        val now = stateOf(page.itemsList)
        states[pk] = page to now
        return now
    }

    /**
     * The squares of a box that a change touched, as they were on the other side of the change.
     * [left] and [top] are where the box sits (in pixels of the whole page for a page picture, of
     * the picture itself for a sharp picture), [w] and [h] its size. [cells] are the squares kept
     * (column, and row times 65536), in the order they lie in [atlas].
     */
    private class Tiles(val left: Int, val top: Int, val w: Int, val h: Int, val cells: IntArray, var atlas: Bitmap?) {
        val bytes: Long get() = atlas?.takeIf { !it.isRecycled }?.byteCount?.toLong() ?: 0L

        fun free() {
            atlas?.recycle()
            atlas = null
        }
    }

    /** What is being kept of one change while the ink thread makes it. Filled on the ink thread. */
    private class Take(val pk: String, val from: Long, val to: Long, val chain: Long) {
        var widthPx = 0
        var base: Tiles? = null
        var sharp: Tiles? = null
        var sharpTarget: Bitmap? = null

        /** The change is in no picture at all (the Highlighter). */
        var inkFree = false
    }

    /**
     * One kept piece: with the page in state [at], laying [base] (and [sharp]) into its pictures
     * makes them the pictures of state [other]. Ink thread only.
     */
    private class Piece(
        val pk: String,
        var at: Long,
        var other: Long,
        val chain: Long,
        val widthPx: Int,
        val base: Tiles,
        var sharp: Tiles?,
        val sharpTarget: java.lang.ref.WeakReference<Bitmap>?,
        val inkFree: Boolean,
    ) {
        val bytes: Long get() = base.bytes + (sharp?.bytes ?: 0L)

        fun free() {
            base.free()
            sharp?.free()
            sharp = null
        }
    }

    /** Oldest first. Ink thread only. */
    private val pieces = ArrayList<Piece>()

    private val cellA = IntArray(CELL * CELL)
    private val cellB = IntArray(CELL * CELL)
    private val cellFrom = Rect()
    private val cellTo = Rect()

    /** A picture for a piece. No memory for it: every piece goes, and Undo draws again as before. */
    private fun pieceBitmap(w: Int, h: Int): Bitmap? = try {
        if (w <= 0 || h <= 0) null else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    } catch (e: OutOfMemoryError) {
        Log.w("SliverNotes", "No memory for an Undo piece", e)
        dropPieces { true }
        null
    }

    private fun copyOf(bitmap: Bitmap): Bitmap? = try {
        bitmap.copy(Bitmap.Config.ARGB_8888, true)
    } catch (e: OutOfMemoryError) {
        Log.w("SliverNotes", "No memory for an Undo piece", e)
        dropPieces { true }
        null
    }

    /**
     * A copy of the box ([x], [y], [w] by [h], in [target]'s own pixels) as the page shows it:
     * with every stroke still waiting to be laid onto [target] ([Patch]). Empty where the box
     * reaches past [target]. Nothing of [target] changes. Ink thread only.
     */
    private fun grab(target: Bitmap, x: Int, y: Int, w: Int, h: Int): Bitmap? = try {
        grabNow(target, x, y, w, h)
    } catch (e: Throwable) {
        Log.w("SliverNotes", "Could not keep an Undo piece", e)
        null
    }

    private fun grabNow(target: Bitmap, x: Int, y: Int, w: Int, h: Int): Bitmap? {
        val out = pieceBitmap(w, h) ?: return null
        val canvas = Canvas(out)
        synchronized(patches) {
            if (target.isRecycled) {
                out.recycle()
                return null
            }
            canvas.drawBitmap(target, -x.toFloat(), -y.toFloat(), stamp)
            for (p in patches) {
                if (p.target !== target || p.done || p.bitmap.isRecycled) continue
                canvas.drawBitmap(p.bitmap, (p.left - x).toFloat(), (p.top - y).toFloat(), stamp)
            }
        }
        return out
    }

    /**
     * Keeps the squares of [before] (a whole box) that differ from the same box in [after], which
     * starts at [ax], [ay] there. Null when it cannot be kept. Ink thread only.
     */
    private fun compact(before: Bitmap, after: Bitmap, ax: Int, ay: Int, left: Int, top: Int): Tiles? = try {
        compactNow(before, after, ax, ay, left, top)
    } catch (e: Throwable) {
        Log.w("SliverNotes", "Could not keep an Undo piece", e)
        null
    }

    private fun compactNow(before: Bitmap, after: Bitmap, ax: Int, ay: Int, left: Int, top: Int): Tiles? {
        val w = before.width
        val h = before.height
        if (ax < 0 || ay < 0 || ax + w > after.width || ay + h > after.height || after.isRecycled) return null
        val cols = (w + CELL - 1) / CELL
        val rows = (h + CELL - 1) / CELL
        val found = IntArray(cols * rows)
        var n = 0
        for (ty in 0 until rows) {
            val ch = min(CELL, h - ty * CELL)
            for (tx in 0 until cols) {
                val cw = min(CELL, w - tx * CELL)
                before.getPixels(cellA, 0, cw, tx * CELL, ty * CELL, cw, ch)
                after.getPixels(cellB, 0, cw, ax + tx * CELL, ay + ty * CELL, cw, ch)
                if (!java.util.Arrays.equals(cellA, 0, cw * ch, cellB, 0, cw * ch)) found[n++] = tx or (ty shl 16)
            }
        }
        if (n == 0) return Tiles(left, top, w, h, IntArray(0), null)
        val atlas = pieceBitmap(min(n, ROW) * CELL, ((n + ROW - 1) / ROW) * CELL) ?: return null
        val canvas = Canvas(atlas)
        for (i in 0 until n) {
            val tx = found[i] and 0xFFFF
            val ty = found[i] ushr 16
            val cw = min(CELL, w - tx * CELL)
            val ch = min(CELL, h - ty * CELL)
            cellFrom.set(tx * CELL, ty * CELL, tx * CELL + cw, ty * CELL + ch)
            val cx = (i % ROW) * CELL
            val cy = (i / ROW) * CELL
            cellTo.set(cx, cy, cx + cw, cy + ch)
            canvas.drawBitmap(before, cellFrom, cellTo, replace)
        }
        return Tiles(left, top, w, h, found.copyOf(n), atlas)
    }

    /**
     * Lays [tiles] into [target], whose pixel [ox], [oy] is the box's corner, and keeps the
     * squares it covers in their place, for the way back. False, with nothing changed, when it
     * cannot. Ink thread only.
     */
    private fun swap(tiles: Tiles, target: Bitmap, ox: Int, oy: Int): Boolean {
        if (tiles.cells.isEmpty()) return true
        val atlas = tiles.atlas ?: return false
        if (atlas.isRecycled || target.isRecycled) return false
        if (ox < 0 || oy < 0 || ox + tiles.w > target.width || oy + tiles.h > target.height) return false
        val fresh = pieceBitmap(atlas.width, atlas.height) ?: return false
        val keep = Canvas(fresh)
        for (pass in 0..1) {
            val onto = if (pass == 0) keep else Canvas(target)
            for (i in tiles.cells.indices) {
                val tx = tiles.cells[i] and 0xFFFF
                val ty = tiles.cells[i] ushr 16
                val cw = min(CELL, tiles.w - tx * CELL)
                val ch = min(CELL, tiles.h - ty * CELL)
                val cx = (i % ROW) * CELL
                val cy = (i / ROW) * CELL
                cellFrom.set(ox + tx * CELL, oy + ty * CELL, ox + tx * CELL + cw, oy + ty * CELL + ch)
                cellTo.set(cx, cy, cx + cw, cy + ch)
                if (pass == 0) onto.drawBitmap(target, cellFrom, cellTo, replace) else onto.drawBitmap(atlas, cellTo, cellFrom, replace)
            }
        }
        atlas.recycle()
        tiles.atlas = fresh
        return true
    }

    /** The one width the page has a picture at, or null when it has none or several. Ink thread only. */
    private fun onlyWidth(pk: String): Int? {
        var found: Int? = null
        for (k in pictures.snapshot().keys) {
            if (!k.startsWith("$pk/")) continue
            if (found != null) return null
            found = k.substring(pk.length + 1).toIntOrNull() ?: return null
        }
        return found
    }

    /** What [take] kept becomes a piece; the oldest pieces go when there are too many. Ink thread only. */
    private fun keepPiece(take: Take?) {
        if (take == null) return
        try {
            keepPieceNow(take)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not keep an Undo piece", e)
        }
    }

    private fun keepPieceNow(take: Take) {
        val base = take.base
        if (base == null) {
            take.sharp?.free()
            return
        }
        val tile = synchronized(sharp) { sharp[take.pk] }?.bitmap
        val it = pieces.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.pk != take.pk) continue
            if (p.at == take.to && p.other == take.from) {
                // An older piece for the same change: this one takes its place.
                p.free()
                it.remove()
            } else if (p.sharp != null && p.sharpTarget?.get() !== tile) {
                // Its sharp picture is gone (another zoom or place): that half can never be used.
                p.sharp?.free()
                p.sharp = null
            }
        }
        val target = take.sharpTarget
        var sharpHalf: Tiles? = take.sharp
        var sharpOf: java.lang.ref.WeakReference<Bitmap>? = null
        if (target != null) {
            sharpOf = java.lang.ref.WeakReference(target)
        } else {
            sharpHalf?.free()
            sharpHalf = null
        }
        pieces.add(Piece(take.pk, take.to, take.from, take.chain, take.widthPx, base, sharpHalf, sharpOf, take.inkFree))
        var total = 0L
        for (p in pieces) total += p.bytes
        while (pieces.size > 1 && (total > PIECE_BUDGET || pieces.size > 600)) {
            val gone = pieces.removeAt(0)
            total -= gone.bytes
            gone.free()
        }
    }

    /** Lets the pieces of the pages [match] picks go. Ink thread only. */
    private fun dropPieces(match: (String) -> Boolean) {
        val it = pieces.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (!match(p.pk)) continue
            p.free()
            it.remove()
        }
    }

    /** Android is low on memory: every piece goes; Undo then draws the box again as before. */
    fun lowMemory() {
        executor.execute { dropPieces { true } }
    }

    /**
     * Does [work], which draws the box [dirty] (in points) of the page's pictures again
     * ([repair]), and keeps for [take] the box as it was before: of the page's picture
     * [capWidth] wide (its only one when null) and of its sharp picture. The boxes are worked
     * out as [repairOne] and [repairSharp] do. Ink thread only.
     */
    private fun repairTaking(take: Take?, pk: String, look: PageLook, widthPx: Int?, dirty: FloatArray, capWidth: Int?, work: () -> Unit) {
        if (take == null || dirty[2] < dirty[0] || dirty[3] < dirty[1]) {
            work()
            return
        }
        var old: InkPicture? = null
        var was: Bitmap? = null
        var none = false
        var l = 0
        var t = 0
        var tile: SharpTile? = null
        var sharpWas: Bitmap? = null
        var sl = 0
        var st = 0
        try {
            val w = capWidth ?: onlyWidth(pk)
            val o = if (w != null) pictures.get("$pk/$w") else null
            if (o != null && (widthPx != null || covers(o, look, dirty))) {
                old = o
                val scale = o.pageWidthPx / look.width
                l = max(o.left, floor(dirty[0] * scale).toInt() - 1)
                t = max(o.top, floor(dirty[1] * scale).toInt() - 1)
                val r = min(o.left + o.bitmap.width, ceil(dirty[2] * scale).toInt() + 1)
                val b = min(o.top + o.bitmap.height, ceil(dirty[3] * scale).toInt() + 1)
                if (r <= l || b <= t) none = true else was = grab(o.bitmap, l - o.left, t - o.top, r - l, b - t)
            }
            val tl = synchronized(sharp) { sharp[pk] }
            if (tl != null) {
                val scale = tl.zoomWidth / look.width
                sl = max(tl.left, floor(dirty[0] * scale).toInt() - 2)
                st = max(tl.top, floor(dirty[1] * scale).toInt() - 2)
                val r = min(tl.left + tl.bitmap.width, ceil(dirty[2] * scale).toInt() + 2)
                val b = min(tl.top + tl.bitmap.height, ceil(dirty[3] * scale).toInt() + 2)
                if (r > sl && b > st) {
                    tile = tl
                    sharpWas = grab(tl.bitmap, sl - tl.left, st - tl.top, r - sl, b - st)
                }
            }
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not keep an Undo piece", e)
            was?.recycle()
            was = null
            old = null
            sharpWas?.recycle()
            sharpWas = null
        }
        try {
            work()
            val o = old
            if (o != null && pictures.get("$pk/${o.pageWidthPx}") === o) {
                val before = was
                if (none) {
                    take.base = Tiles(0, 0, 0, 0, IntArray(0), null)
                    take.widthPx = o.pageWidthPx
                } else if (before != null) {
                    take.base = compact(before, o.bitmap, l - o.left, t - o.top, l, t)
                    take.widthPx = o.pageWidthPx
                }
            }
            val tl = tile
            val before = sharpWas
            if (tl != null && before != null && synchronized(sharp) { sharp[pk] } === tl) {
                take.sharp = compact(before, tl.bitmap, sl - tl.left, st - tl.top, sl - tl.left, st - tl.top)
                take.sharpTarget = tl.bitmap
            }
        } finally {
            was?.recycle()
            sharpWas?.recycle()
        }
    }

    /**
     * The pieces that take the page from state [from] to state [to], in the order to lay them:
     * one piece, or the linked pieces of one touch of the stroke eraser. Null when there are
     * none. Ink thread only.
     */
    private fun findPath(pk: String, from: Long, to: Long): List<Piece>? {
        for (i in pieces.indices.reversed()) {
            val p = pieces[i]
            if (p.pk == pk && p.at == from && p.other == to) return listOf(p)
        }
        for (i in pieces.indices.reversed()) {
            val first = pieces[i]
            if (first.pk != pk || first.at != from || first.chain == 0L) continue
            val path = ArrayList<Piece>()
            path.add(first)
            var cur = first.other
            while (cur != to && path.size < 400) {
                var next: Piece? = null
                for (j in pieces.indices.reversed()) {
                    val q = pieces[j]
                    if (q.pk == pk && q.chain == first.chain && q.at == cur && q !in path) {
                        next = q
                        break
                    }
                }
                val q = next ?: break
                path.add(q)
                cur = q.other
            }
            if (cur == to) return path
        }
        return null
    }

    /**
     * Lays the pieces of [path] into the page's pictures, one after the other. Returns 1 when
     * all of them are in, 0 when nothing was changed, 2 when only some went in (the box must
     * then be drawn again). [all] are the page's shapes as they are after it. Ink thread only.
     */
    private fun paste(pk: String, path: List<Piece>, all: List<InkShape>, look: PageLook, dirty: FloatArray): Int {
        var width = 0
        for (p in path) {
            if (p.inkFree) continue
            if (width != 0 && p.widthPx != width) return 0
            width = p.widthPx
            val old = pictures.get("$pk/$width") ?: return 0
            val b = p.base
            if (b.cells.isNotEmpty() && (
                    b.atlas == null || b.left < old.left || b.top < old.top ||
                        b.left + b.w > old.left + old.bitmap.width || b.top + b.h > old.top + old.bitmap.height
                    )
            ) return 0
        }
        val tile = synchronized(sharp) { sharp[pk] }
        var sharpAgain = false
        var done = 0
        for (p in path) {
            if (!p.inkFree) {
                val k = "$pk/$width"
                val old = pictures.get(k) ?: return if (done == 0) 0 else 2
                // Pictures at other widths (from before the tablet was turned) are drawn again when needed.
                for (other in pictures.snapshot().keys) if (other.startsWith("$pk/") && other != k) pictures.remove(other)
                settle(old.bitmap)
                if (!swap(p.base, old.bitmap, p.base.left - old.left, p.base.top - old.top)) return if (done == 0) 0 else 2
                val sp = p.sharp
                var sharpIn = false
                if (tile != null && sp != null && !sharpAgain && p.sharpTarget?.get() === tile.bitmap) {
                    settle(tile.bitmap)
                    sharpIn = swap(sp, tile.bitmap, sp.left, sp.top)
                }
                if (!sharpIn) {
                    // Its sharp half no longer goes with its picture's half: it is let go, and
                    // the sharp picture's box is drawn again below, if there is one.
                    sp?.free()
                    p.sharp = null
                    if (tile != null) sharpAgain = true
                }
            }
            val was = p.at
            p.at = p.other
            p.other = was
            done++
        }
        if (sharpAgain) {
            try {
                repairSharp(pk, all, look, dirty)
            } catch (e: Throwable) {
                Log.w("SliverNotes", "Could not repair a page's sharp picture", e)
                dropSharp(pk)
            }
        }
        return 1
    }

    /**
     * Undo and Redo. Its own copy of [erased] as Undo used it: the page's
     * strokes become [items] at once, and on the ink thread the shapes follow. Then, where the
     * pieces kept for this very change are there ([from] and [to] are the page's states before
     * and after, [stateOf]), they are laid back into the page's pictures; otherwise the box
     * [dirty] is drawn again at every width, as before, and kept for the way back.
     */
    fun undone(
        session: NoteSession,
        pageId: String,
        look: PageLook,
        items: List<Item>,
        removed: LongArray,
        added: List<Item>,
        order: LongArray,
        dirty: FloatArray,
        from: Long,
        to: Long,
    ) {
        val pk = pageKey(session.inkKey, pageId)
        synchronized(held) {
            val now = held.get(pk) ?: return
            held.put(pk, now.toBuilder().clearItems().addAllItems(items).build())
        }
        executor.execute {
            try {
                val byId = HashMap<Long, InkShape>()
                for (shape in shapesOf(pk) ?: emptyList()) byId[shape.id] = shape
                // A Pencil shape taken off is kept for a while with its texture: an Undo brings
                // it back as it was, and a carved stroke takes its texture over.
                for (id in removed) byId.remove(id)?.let { InkShapes.retire(it) }
                for (item in added) {
                    if (byId.containsKey(item.id)) continue
                    InkShapes.shapeOf(item.id, item.stroke)?.let { byId[item.id] = it }
                }
                val inOrder = ArrayList<InkShape>(order.size)
                for (id in order) byId[id]?.let { inOrder.add(it) }
                // The Highlighter and the Marker stay behind the other ink (item 15).
                val all = InkShapes.layered(inOrder)
                bare.remove(pk)
                keep(pk, all)
                // A finished Pencil stroke still waiting for this page: its picture is not the
                // one the pieces were kept for, so the box is drawn again as before.
                val waits = pending.any { it.pk == pk }
                var pasted = 0
                if (!waits && from != to) {
                    val path = findPath(pk, from, to)
                    if (path != null) {
                        pasted = try {
                            paste(pk, path, all, look, dirty)
                        } catch (e: Throwable) {
                            Log.w("SliverNotes", "Could not lay an Undo piece back", e)
                            2
                        }
                    }
                }
                if (pasted != 1) {
                    val take = if (pasted == 0 && !waits && from != to) Take(pk, from, to, 0L) else null
                    repairTaking(take, pk, look, null, dirty, null) { repair(pk, all, look, null, dirty) }
                    keepPiece(take)
                }
            } catch (e: Throwable) {
                // The page's strokes are right either way; the page is drawn again from them.
                Log.w("SliverNotes", "Could not repair a page picture after Undo", e)
                unkeep(pk)
                dropPictures(pk)
            }
            main.post { versions[pk] = (versions[pk] ?: 0) + 1 }
        }
    }

    /**
     * The page's items become [items] when only its pictures changed (items 94 to 98; the designer,
     * pictures sit under all ink, so its ink picture stays as
     * it is). Saved at once (hard rule A2), and the page is drawn again. A page not held is read
     * first; one that cannot be read is never written over. Main thread.
     */
    fun setPictures(session: NoteSession, pageId: String, items: List<Item>) {
        val pk = pageKey(session.inkKey, pageId)
        val page = synchronized(held) {
            val now = held.get(pk) ?: return
            now.toBuilder().clearItems().addAllItems(items).build().also { held.put(pk, it) }
        }
        session.savePage(pageId, page)
        versions[pk] = (versions[pk] ?: 0) + 1
    }

    /**
     * The page's own look changed (its tint): the page and its thumbnail are drawn again. Its ink
     * picture stays as it is. Main thread.
     */
    fun lookChanged(session: NoteSession, pageId: String) {
        val pk = pageKey(session.inkKey, pageId)
        versions[pk] = (versions[pk] ?: 0) + 1
    }

    /**
     * The page's items become [items] when only its typed text changed (item 69): typed text is
     * drawn from its items each time the page is drawn, so the ink picture stays as it is. Saved
     * at once (hard rule A2), and the page is drawn again. Its own copy of [setPictures]. A page
     * not held is never written over. Main thread.
     */
    fun setTyped(session: NoteSession, pageId: String, items: List<Item>) {
        val pk = pageKey(session.inkKey, pageId)
        val page = synchronized(held) {
            val now = held.get(pk) ?: return
            now.toBuilder().clearItems().addAllItems(items).build().also { held.put(pk, it) }
        }
        session.savePage(pageId, page)
        versions[pk] = (versions[pk] ?: 0) + 1
    }

    /** Saves the page's strokes as they are now (after the eraser's touch ends). */
    fun save(session: NoteSession, pageId: String) {
        val page = held.get(pageKey(session.inkKey, pageId)) ?: return
        session.savePage(pageId, page)
    }

    /**
     * Puts [page] in place of the page's strokes and saves it (Erase all handwriting, item 26).
     * Its shapes and pictures are let go, so it is drawn again from its strokes.
     */
    fun replacePage(session: NoteSession, pageId: String, page: Page) {
        val pk = pageKey(session.inkKey, pageId)
        // Only a page near the screen is held; a page far away is only saved.
        synchronized(held) { if (held.get(pk) != null) held.put(pk, page) }
        session.savePage(pageId, page)
        executor.execute {
            bare.remove(pk)
            unkeep(pk)
            dropPictures(pk)
            main.post { versions[pk] = (versions[pk] ?: 0) + 1 }
        }
    }

    /** Draws only [dirty] (in points) of the page's picture again, from [all]. Ink thread only. */
    private fun repair(pk: String, all: List<InkShape>, look: PageLook, widthPx: Int?, dirty: FloatArray) {
        try {
            repairSharp(pk, all, look, dirty)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Could not repair a page's sharp picture", e)
            dropSharp(pk)
        }
        if (widthPx == null) {
            // Undo and Redo can put ink back where the picture does not reach (a picture covers
            // only the box its ink was in when it was made). Such a picture is let go, and the
            // page is drawn again from its shapes.
            for (old in pictures.snapshot()) {
                if (!old.key.startsWith("$pk/")) continue
                if (covers(old.value, look, dirty)) repairOne(pk, old.value, all, look, dirty) else pictures.remove(old.key)
            }
            return
        }
        val k = "$pk/$widthPx"
        for (other in pictures.snapshot().keys) if (other.startsWith("$pk/") && other != k) pictures.remove(other)
        repairOne(pk, pictures.get(k) ?: return, all, look, dirty)
    }

    /** Whether the part of [dirty] (in points) that is on the page lies inside the picture. */
    private fun covers(old: InkPicture, look: PageLook, dirty: FloatArray): Boolean {
        if (dirty[2] < dirty[0] || dirty[3] < dirty[1]) return true
        val scale = old.pageWidthPx / look.width
        val heightPx = max(1, ceil(look.height * scale).toInt())
        val l = max(0, floor(dirty[0] * scale).toInt() - 1)
        val t = max(0, floor(dirty[1] * scale).toInt() - 1)
        val r = min(old.pageWidthPx, ceil(dirty[2] * scale).toInt() + 1)
        val b = min(heightPx, ceil(dirty[3] * scale).toInt() + 1)
        if (r <= l || b <= t) return true
        return l >= old.left && t >= old.top && r <= old.left + old.bitmap.width && b <= old.top + old.bitmap.height
    }

    private fun repairOne(pk: String, old: InkPicture, all: List<InkShape>, look: PageLook, dirty: FloatArray) {
        // Nothing the engine draws changed.
        if (dirty[2] < dirty[0] || dirty[3] < dirty[1]) return
        val scale = old.pageWidthPx / look.width
        val l = max(old.left, floor(dirty[0] * scale).toInt() - 1)
        val t = max(old.top, floor(dirty[1] * scale).toInt() - 1)
        val r = min(old.left + old.bitmap.width, ceil(dirty[2] * scale).toInt() + 1)
        val b = min(old.top + old.bitmap.height, ceil(dirty[3] * scale).toInt() + 1)
        if (r <= l || b <= t) return
        // The box is drawn on the side first and then laid over the picture in one go, so the
        // screen never shows the box half drawn.
        val piece = newBitmap(r - l, b - t) ?: run {
            dropPictures(pk)
            return
        }
        val near = all.filter { it.right >= dirty[0] && it.left <= dirty[2] && it.bottom >= dirty[1] && it.top <= dirty[3] }
        paintInk(piece, l, t, near, scale)
        settle(old.bitmap)
        Canvas(old.bitmap).drawBitmap(piece, (l - old.left).toFloat(), (t - old.top).toFloat(), replace)
        piece.recycle()
    }

    /** The note was closed: everything kept for it is let go. */
    fun closed(note: String) {
        val prefix = "$note/"
        synchronized(held) { for (k in held.snapshot().keys) if (k.startsWith(prefix)) held.remove(k) }
        synchronized(bare) { bare.removeAll { it.startsWith(prefix) } }
        synchronized(sharp) { sharp.keys.removeAll { it.startsWith(prefix) } }
        synchronized(states) { states.keys.removeAll { it.startsWith(prefix) } }
        executor.execute {
            // Its pages' tiles still to be worked out are not wanted any more (item 561).
            warmLists.removeAll { it.first.startsWith(prefix) }
            dropPieces { it.startsWith(prefix) }
            glazes.keys.removeAll { it.startsWith(prefix) }
            for (k in shapes.snapshot().keys) if (k.startsWith(prefix)) unkeep(k)
            for (k in pictures.snapshot().keys) if (k.startsWith(prefix)) pictures.remove(k)
            InkShapes.closed()
        }
    }

    /** Lets go of everything kept for a page, so it is read and drawn again when next shown. */
    fun forget(note: String, pageId: String) {
        val pk = pageKey(note, pageId)
        bare.remove(pk)
        held.remove(pk)
        synchronized(states) { states.remove(pk) }
        executor.execute {
            warmLists.removeAll { it.first == pk }
            dropPieces { it == pk }
            unkeep(pk)
            dropPictures(pk)
        }
    }

    private fun dropPictures(pk: String) {
        dropSharp(pk)
        val prefix = "$pk/"
        for (k in pictures.snapshot().keys) if (k.startsWith(prefix)) pictures.remove(k)
    }

    /** How many runs of strokes the chip painted in the last [paintInk]. Ink thread only. */
    private var chipRuns = 0

    /**
     * Paints [list] into [bitmap], whose top left is the page pixel [left], [top], at [scale]
     * pixels per point, over what the bitmap holds, in the order written (item 527). Strokes in
     * a row that are not the Pencil's, with a Smooth Paintbrush stroke among them, are painted
     * by the chip ([ChipPaint]) on a picture of their own that is then laid
     * on, which gives the same picture as painting them one by one. Everything else, and any
     * row the chip could not paint, is painted as before ([InkShapes.draw]). Ink thread only.
     */
    private fun paintInk(bitmap: Bitmap, left: Int, top: Int, list: List<InkShape>, scale: Float, straight: Boolean = false) {
        chipRuns = 0
        val canvas = Canvas(bitmap)
        canvas.translate(-left.toFloat(), -top.toFloat())
        // Pencil strokes with no texture yet get it from the chip, all at once (item 547). A
        // whole page drawn for the first time ([straight]) has them painted straight onto it
        // instead, which is sooner (item 552).
        if (!straight) PencilChip.warm(list, scale, InkShapes.ptPerDp)
        if (list.none { it.brush || (straight && it.pencil != null) }) {
            InkShapes.draw(canvas, list, scale, fill)
            return
        }
        val n = list.size
        var from = 0
        while (from < n) {
            val pencil = list[from].pencil != null
            var brushed = list[from].brush
            var to = from + 1
            while (to < n && (list[to].pencil != null) == pencil) {
                if (list[to].brush) brushed = true
                to++
            }
            val run = if (from == 0 && to == n) list else list.subList(from, to)
            if (pencil && straight) pencilRun(canvas, bitmap, left, top, run, scale)
            else if (pencil || !brushed || !chipRun(canvas, bitmap, left, top, run, scale)) InkShapes.draw(canvas, run, scale, fill)
            from = to
        }
    }

    /**
     * One row of Pencil strokes for a whole page ([paintInk], item 552). The chip paints the
     * strokes that have no tiles yet straight onto the page; a stroke that has its tiles, and
     * any stroke the chip could not paint, is laid down as before.
     */
    private fun pencilRun(canvas: Canvas, bitmap: Bitmap, left: Int, top: Int, run: List<InkShape>, scale: Float) {
        val ptPerDp = InkShapes.ptPerDp
        val n = run.size
        var from = 0
        while (from < n) {
            val chip = PencilChip.takes(run[from], scale, ptPerDp)
            var to = from + 1
            while (to < n && PencilChip.takes(run[to], scale, ptPerDp) == chip) to++
            val part = run.subList(from, to)
            val done = if (chip) PencilChip.paint(canvas, bitmap, left, top, part, scale, ptPerDp) else 0
            if (done < part.size) InkShapes.draw(canvas, part.subList(done, part.size), scale, fill)
            from = to
        }
    }

    /** Pages painted straight by the chip whose Pencil tiles are still to be worked out, the newest last (ink thread only). */
    private val warmLists = ArrayList<Triple<String, List<InkShape>, Float>>()
    private var warming = false

    /**
     * After a whole page was painted straight by the chip, its Pencil strokes' tiles are worked
     * out a few at a time, between the ink thread's other jobs, so the first erase, Undo or
     * zoom on the page finds them there (item 552). Only the newest two pages are kept waiting.
     */
    private fun warmLater(pk: String, list: List<InkShape>, scale: Float) {
        val ptPerDp = InkShapes.ptPerDp
        val todo = list.filter { PencilChip.takes(it, scale, ptPerDp) }
        if (todo.isEmpty()) return
        warmLists.add(Triple(pk, todo, scale))
        while (warmLists.size > 2) warmLists.removeAt(0)
        if (!warming) {
            warming = true
            executor.execute { warmStep() }
        }
    }

    private fun warmStep() {
        val now = warmLists.lastOrNull()
        if (now == null) {
            warming = false
            return
        }
        val more = try {
            PencilChip.warm(now.second, now.third, InkShapes.ptPerDp, most = WARM_PIXELS, same = true)
        } catch (e: Throwable) {
            Log.w("SliverNotes", "Working out a page's Pencil tiles after it was shown failed", e)
            false
        }
        if (!more) warmLists.remove(now)
        if (warmLists.isEmpty()) warming = false else executor.execute { warmStep() }
    }

    /** One row of strokes for [paintInk], painted by the chip. False when it could not. */
    private fun chipRun(canvas: Canvas, bitmap: Bitmap, left: Int, top: Int, run: List<InkShape>, scale: Float): Boolean {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (s in run) {
            if (s.glaze) continue
            l = min(l, s.left)
            t = min(t, s.top)
            r = max(r, s.right)
            b = max(b, s.bottom)
        }
        // Only the part of the row inside the bitmap.
        val bl = max(left, floor(l * scale).toInt() - 1)
        val bt = max(top, floor(t * scale).toInt() - 1)
        val br = min(left + bitmap.width, ceil(r * scale).toInt() + 1)
        val bb = min(top + bitmap.height, ceil(b * scale).toInt() + 1)
        if (br <= bl || bb <= bt) return true
        val layer = ChipPaint.paint(br - bl, bb - bt) { chip ->
            chip.translate(-bl.toFloat(), -bt.toFloat())
            try {
                // On its page, a finished Smooth Paintbrush stroke is laid from its kept picture (item 651).
                InkShapes.draw(chip, run, scale, fill, keep = true)
            } finally {
            }
        } ?: return false
        // The chip's picture may be larger than the box (its painters are reused, item 531): only
        // the box's part of it is laid down.
        canvas.drawBitmap(layer, android.graphics.Rect(0, 0, br - bl, bb - bt), android.graphics.Rect(bl, bt, br, bb), null)
        layer.recycle()
        chipRuns++
        return true
    }

    /**
     * The box, in pixels of a page [widthPx] wide, that [kept] covers on the page, with a pixel to
     * spare for soft edges: left, top, right, bottom. Null when none of it is on the page.
     */
    private fun pixelBox(kept: List<InkShape>, look: PageLook, widthPx: Int): IntArray? {
        val scale = widthPx / look.width
        val heightPx = max(1, ceil(look.height * scale).toInt())
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (s in kept) {
            l = min(l, s.left)
            t = min(t, s.top)
            r = max(r, s.right)
            b = max(b, s.bottom)
        }
        val left = max(0, floor(l * scale).toInt() - 1)
        val top = max(0, floor(t * scale).toInt() - 1)
        val right = min(widthPx, ceil(r * scale).toInt() + 1)
        val bottom = min(heightPx, ceil(b * scale).toInt() + 1)
        if (right <= left || bottom <= top) return null
        return intArrayOf(left, top, right, bottom)
    }

    private fun newBitmap(w: Int, h: Int): Bitmap? = try {
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    } catch (e: OutOfMemoryError) {
        Log.w("SliverNotes", "No memory for a page's ink picture", e)
        pictures.evictAll()
        null
    }

    /**
     * Draws [page]'s ink on [canvas] at [scale] pixels to the point, for a page panel thumbnail
     * (item 88). On the ink thread, like all ink drawing. The page's kept shapes are used when it
     * is near the screen; otherwise they are built for this one drawing and not kept, so
     * thumbnails never push the pages on the screen out of memory.
     */
    suspend fun drawThumbInk(note: String, pageId: String, page: Page, canvas: Canvas, scale: Float) = withContext(dispatcher) {
        val kept = shapes.get(pageKey(note, pageId)) ?: InkShapes.of(page)
        // The canvas holds the page, its PDF and its pictures: the Highlighter multiplies with them.
        if (kept.isNotEmpty()) InkShapes.drawWhole(canvas, kept, scale, fill)
    }

    private fun draw(all: List<InkShape>, look: PageLook, widthPx: Int, pk: String): InkPicture? {
        // The Highlighter is not part of the ink picture.
        val kept = if (all.any { it.glaze }) all.filter { !it.glaze } else all
        if (kept.isEmpty()) return null
        val box = pixelBox(kept, look, widthPx) ?: return null
        val bitmap = newBitmap(box[2] - box[0], box[3] - box[1]) ?: return null
        paintInk(bitmap, box[0], box[1], kept, widthPx / look.width, straight = true)
        warmLater(pk, kept, widthPx / look.width)
        return InkPicture(bitmap, box[0], box[1], widthPx)
    }
}
