package com.atlvscw.slivernotes.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.atlvscw.slivernotes.note.InkErase
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.InkShape
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.note.StrokeClipboard
import com.atlvscw.slivernotes.note.StrokeOps
import com.atlvscw.slivernotes.note.WidthColor
import com.atlvscw.slivernotes.proto.Item
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/** The handwriting the lasso holds: its page, the strokes' IDs and the box around them in points. */
class StrokeSelection(val pageId: String, val ids: List<Long>, val box: FloatArray)

/** The loop being drawn on [pageId], in page points (x and y in turn); [rect] for the Rectangle mode. */
class LassoLoop(val pageId: String, val pts: FloatArray, val rect: Boolean)

/**
 * The selection being carried by a drag (item 36): its strokes' shapes, the box's top left in the
 * pages area's own pixels ([x], [y]) at [scale] pixels to the point, and the box in points.
 */
class CarriedStrokes(
    val shapes: List<InkShape>,
    val box: FloatArray,
    val scale: Float,
    val x: Float,
    val y: Float,
    /** The point (in page points) that sits at ([x], [y]); the box's top left when not given. */
    val pivotX: Float = box[0],
    val pivotY: Float = box[1],
    /** Lasso part two (items 37, 38): the turn in degrees and the size change about the pivot. */
    val turn: Float = 0f,
    val size: Float = 1f,
    /** The angle pill's words while turning (item 38). */
    val pill: String? = null,
)

/**
 * The lasso (items 28 to 39): drawing the loop or the rectangle, tap to select, the selection box
 * with its glow, moving by dragging inside the box (onto another page too), the menu's Cut, Copy,
 * Delete and Paste, and (part two) resizing by the 4 corners, turning by the knob and Change style.
 * Every change is saved at once and is one Undo step (item 39). Main thread only.
 */
class LassoEdit(val session: NoteSession) {
    var selected by mutableStateOf<StrokeSelection?>(null)
    var loop by mutableStateOf<LassoLoop?>(null)

    /** The menu's 3-dot list (Paste). */
    var more by mutableStateOf(false)

    /** True while the pen or finger is down on the box: the menu hides at once (item 36). */
    var pressing by mutableStateOf(false)

    /** True while a drag moves the selection: the menu hides (item 36) and the strokes' old place shows a 20% ghost. */
    var moving by mutableStateOf(false)

    /** The selection while it is carried, drawn above all the pages. */
    var carried by mutableStateOf<CarriedStrokes?>(null)

    /**
     * Just let go (the designer, Build 316: the strokes flashed off as they were set down). Their page's
     * picture is drawn again off the main thread, so for a moment the page showed neither the
     * carried copy nor the strokes. The carried copy now stays drawn until the page's picture
     * has gone past [Landing.version]; the note screen then takes it away ([landed]).
     */
    var landing by mutableStateOf<Landing?>(null)

    class Landing(val pageId: String, val version: Int)

    /** The page now shows the strokes where they were let go: the carried copy goes. */
    fun landed(l: Landing) {
        if (landing !== l) return
        landing = null
        carried = null
    }

    /** The strokes as they were when the drag began, for the ghost (item 36). */
    var ghost by mutableStateOf<List<InkShape>>(emptyList())

    /** A drag at the top (-1) or bottom (1) edge scrolls the pages that way (item 36). */
    var edgeDir by mutableIntStateOf(0)

    /** The selected strokes' shapes, for the glow and the carried copy. Built when they are selected. */
    var shapes: List<InkShape> = emptyList()
        private set

    /** The selected strokes' center lines and widths in points, for the emerald glow (item 33). */
    var glowLines: List<Pair<FloatArray, Float>> = emptyList()
        private set

    /** Set by the pages: the zoom now, so the menu sits over the zoomed pages at full size. */
    var zoomNow: () -> Float = { 1f }

    /** Drawn again when the selection's look changes. */
    var version by mutableIntStateOf(0)

    /** Set by the note screen: how the short messages show ("Copied"). */
    var message: (String) -> Unit = {}

    /** True while the 3-dot menu shows the "Bake ink?" question in place of its rows. */
    var askBake by mutableStateOf(false)

    /** Set by the note screen: bakes these strokes of this page onto the page. */
    var onBake: (String, Set<Long>) -> Unit = { _, _ -> }

    /**
     * Bake ink (the designer), after Yes: the selected strokes become part of
     * the page's deepest layer, and the selection ends. Pictures are not baked.
     */
    fun bake() {
        val s = selected ?: return
        val ids = s.ids.toHashSet()
        val pageId = s.pageId
        clear()
        onBake(pageId, ids)
    }

    /** Save as sticker's work, off the screen's own work. */
    private val stickerScope = kotlinx.coroutines.MainScope()

    /**
     * Save as sticker for lassoed handwriting (item 616): the selected strokes, as they look on
     * the page, go into the stickers (and the Sliver Stickers folder) as a see-through PNG, cut to
     * the strokes with a small margin, at 300 dots to the inch and at most 2048 pixels on its long
     * side. The selection stays as it is.
     */
    fun saveAsSticker(context: android.content.Context) {
        val s = selected ?: return
        val list = selectedItems()
        if (list.isEmpty()) return
        more = false
        askBake = false
        val app = context.applicationContext
        val page = InkPages.page(session.inkKey, s.pageId) ?: return
        val box = StrokeOps.box(list) ?: s.box
        stickerScope.launch {
            val png = try {
                val pad = 4f
                val left = box[0] - pad
                val top = box[1] - pad
                val w = (box[2] - box[0]) + pad * 2f
                val h = (box[3] - box[1]) + pad * 2f
                val scale = min(300f / 72f, 2048f / max(1f, max(w, h)))
                val out = android.graphics.Bitmap.createBitmap(
                    max(1, kotlin.math.ceil(w * scale).toInt()),
                    max(1, kotlin.math.ceil(h * scale).toInt()),
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = android.graphics.Canvas(out)
                canvas.translate(-left * scale, -top * scale)
                // Only the selected strokes: a page of its own, drawn by the ink's own thread
                // under a name no kept page has, so its shapes are made from these strokes alone.
                val only = page.toBuilder().clearItems().addAllItems(list).build()
                InkPages.drawThumbInk(session.inkKey, s.pageId + "#sticker", only, canvas, scale)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = java.io.File(app.cacheDir, "sticker_save")
                    dir.mkdirs()
                    dir.listFiles()?.forEach { it.delete() }
                    val f = java.io.File(dir, "Sticker.png")
                    f.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    out.recycle()
                    f
                }
            } catch (e: Exception) {
                android.util.Log.w("SliverNotes", "Handwriting could not be saved as a sticker", e)
                null
            }
            val failed = if (png == null) 1 else com.atlvscw.slivernotes.storage.StickerStore.add(app, listOf(android.net.Uri.fromFile(png)))
            message(if (failed == 0) "Saved as sticker" else "This handwriting could not be saved as a sticker.")
        }
    }

    /** True while the Change style panel is open (item 35): the menu hides. */
    var styling by mutableStateOf(false)

    /** The selection's box on the screen (window pixels), set where the menu is placed; for the Change style panel. */
    var screenBox by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)

    /** Set by the pages: the page in the middle of the screen and the middle's height on it, in points. */
    var middle: (() -> Pair<String, Float>?)? = null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    /** The strokes selected now, as they are on their page. */
    fun selectedItems(): List<Item> {
        val s = selected ?: return emptyList()
        val ids = s.ids.toHashSet()
        return items(s.pageId)?.filter { it.id in ids }.orEmpty()
    }

    /** Selects the strokes [ids] on [pageId]; nothing selected when [ids] is empty. */
    fun select(pageId: String, ids: List<Long>) {
        more = false
        if (ids.isEmpty()) {
            clear()
            return
        }
        val set = ids.toHashSet()
        val list = items(pageId)?.filter { it.id in set }.orEmpty()
        val box = StrokeOps.box(list) ?: run {
            clear()
            return
        }
        shapes = list.mapNotNull { InkShapes.shapeOf(it.id, it.stroke) }
        glowLines = list.map { StrokeOps.points(it.stroke) to it.stroke.width }
        selected = StrokeSelection(pageId, list.map { it.id }, box)
        version++
    }

    /** Ends the selection (item 39): tap on empty page, another tool, Back. */
    fun clear() {
        endStyle()
        styling = false
        screenBox = null
        selected = null
        more = false
        askBake = false
        moving = false
        carried = null
        landing = null
        ghost = emptyList()
        shapes = emptyList()
        glowLines = emptyList()
        loop = null
    }

    /** The page's changed items go on its picture and are saved; only [dirty] is drawn again. */
    private fun put(pageId: String, out: List<Item>, removed: List<Item>, added: List<Item>) {
        val look = session.pages.firstOrNull { it.id == pageId }?.look ?: return
        val dirty = StrokeOps.box(removed + added)?.let { floatArrayOf(it[0] - 1f, it[1] - 1f, it[2] + 1f, it[3] + 1f) }
            ?: floatArrayOf(0f, 0f, 0f, 0f)
        InkPages.erased(
            session, pageId, look, null,
            items = out,
            removed = LongArray(removed.size) { removed[it].id },
            added = added,
            order = InkErase.order(out),
            dirty = dirty,
        )
        InkPages.save(session, pageId)
    }

    /** Delete (item 34): the selected strokes go; one Undo step. */
    fun delete() {
        val s = selected ?: return
        val list = items(s.pageId) ?: return
        val ids = s.ids.toHashSet()
        val removed = ArrayList<Placed>()
        val out = ArrayList<Item>(list.size)
        for ((i, item) in list.withIndex()) if (item.id in ids) removed += Placed(i, item) else out += item
        if (removed.isEmpty()) return
        put(s.pageId, out, removed.map { it.item }, emptyList())
        InkHistory.of(session).record(listOf(PageDelta(s.pageId, removed, emptyList())))
        clear()
    }

    /** Copy (item 34): the strokes as they are go on the stroke clipboard; "Copied" shows. */
    fun copy() {
        val list = selectedItems()
        if (list.isEmpty()) return
        StrokeClipboard.put(list)
        more = false
        message("Copied")
    }

    /** Cut (item 34): copied, then deleted; one Undo step. */
    fun cut() {
        val list = selectedItems()
        if (list.isEmpty()) return
        StrokeClipboard.put(list)
        delete()
        message("Cut")
    }

    /**
     * Paste (items 34, 90): the copied strokes go on [pageId] on top of its other strokes, each
     * with a new ID, their box's middle at ([cx], [cy]) in points (kept inside the page as far as
     * it fits), and they are selected. One Undo step.
     */
    fun paste(pageId: String, cx: Float, cy: Float): Boolean =
        pasteItems(StrokeClipboard.strokes ?: return false, pageId, cx, cy)

    /** Puts [clip] on [pageId] as [paste] does, from whatever list it is given. */
    private fun pasteItems(clip: List<Item>, pageId: String, cx: Float, cy: Float): Boolean {
        val list = items(pageId) ?: return false
        val look = session.pages.firstOrNull { it.id == pageId }?.look ?: return false
        val box = StrokeOps.box(clip) ?: return false
        val w = box[2] - box[0]
        val h = box[3] - box[1]
        val left = (cx - w / 2f).coerceIn(min(0f, look.width - w), max(0f, look.width - w))
        val top = (cy - h / 2f).coerceIn(min(0f, look.height - h), max(0f, look.height - h))
        val dx = left - box[0]
        val dy = top - box[1]
        val pasted = clip.map { StrokeOps.moved(it, dx, dy, StrokeOps.newId()) }
        val out = ArrayList(list)
        val added = ArrayList<Placed>()
        for (item in pasted) {
            out += item
            added += Placed(out.lastIndex, item)
        }
        put(pageId, out, emptyList(), pasted)
        InkHistory.of(session).record(listOf(PageDelta(pageId, emptyList(), added)))
        select(pageId, pasted.map { it.id })
        return true
    }

    /**
     * Paste from the selection's 3-dot menu (the designer): a copy of what is selected now, a
     * little below and right of it, without any Copy first. The stroke clipboard is not used or
     * changed, so the other Paste ways still put in the last copy.
     */
    fun pasteNearSelection() {
        val s = selected ?: return
        more = false
        val list = selectedItems()
        val b = StrokeOps.box(list) ?: return
        pasteItems(list, s.pageId, (b[0] + b[2]) / 2f + 16f, (b[1] + b[3]) / 2f + 16f)
    }

    // ---- Moving (item 36) ----

    private var lifted: List<Placed> = emptyList()

    /**
     * A drag inside the box has begun: the strokes are taken off their page's picture (nothing is
     * saved yet) and their old place shows a 20% ghost while the copy is carried.
     */
    fun startMove(showGhost: Boolean = true): Boolean {
        endStyle()
        val s = selected ?: return false
        val list = items(s.pageId) ?: return false
        val ids = s.ids.toHashSet()
        val took = ArrayList<Placed>()
        val out = ArrayList<Item>(list.size)
        for ((i, item) in list.withIndex()) if (item.id in ids) took += Placed(i, item) else out += item
        if (took.isEmpty()) return false
        landing = null
        lifted = took
        ghost = if (showGhost) shapes else emptyList()
        moving = true
        more = false
        val look = session.pages.firstOrNull { it.id == s.pageId }?.look ?: return false
        val box = StrokeOps.box(took.map { it.item }) ?: return false
        InkPages.erased(
            session, s.pageId, look, null,
            items = out,
            removed = LongArray(took.size) { took[it].item.id },
            added = emptyList(),
            order = InkErase.order(out),
            dirty = floatArrayOf(box[0] - 1f, box[1] - 1f, box[2] + 1f, box[3] + 1f),
        )
        return true
    }

    /** The drag was let go where it started: the strokes go back exactly as they were. */
    fun cancelMove() {
        val s = selected
        val took = lifted
        lifted = emptyList()
        carried = null
        landing = null
        ghost = emptyList()
        moving = false
        edgeDir = 0
        if (s == null || took.isEmpty()) return
        val list = items(s.pageId) ?: return
        val out = ArrayList(list)
        for (p in took) out.add(p.index.coerceIn(0, out.size), p.item)
        put(s.pageId, out, emptyList(), took.map { it.item })
    }

    /**
     * The drag was let go: the strokes go to [toPageId], moved so the box's top left is at
     * ([left], [top]) in that page's points, kept inside the page's sides as far as they fit.
     * On the same page each keeps its place among the strokes; on another page they go on top.
     * One Undo step; the moved strokes stay selected.
     */
    fun finishMove(toPageId: String, left: Float, top: Float) {
        val s = selected ?: return cancelMove()
        val took = lifted
        if (took.isEmpty()) return cancelMove()
        val look = session.pages.firstOrNull { it.id == toPageId }?.look ?: return cancelMove()
        val target = items(toPageId) ?: return cancelMove()
        val box = StrokeOps.box(took.map { it.item }) ?: return cancelMove()
        val w = box[2] - box[0]
        val l = left.coerceIn(min(0f, look.width - w), max(0f, look.width - w))
        val dx = l - box[0]
        val dy = top - box[1]
        if (toPageId == s.pageId && kotlin.math.abs(dx) < 0.01f && kotlin.math.abs(dy) < 0.01f) return cancelMove()
        lifted = emptyList()
        val shownAt = InkPages.version(session.inkKey, toPageId)
        val moved = took.map { StrokeOps.moved(it.item, dx, dy, StrokeOps.newId()) }
        val deltas = ArrayList<PageDelta>()
        if (toPageId == s.pageId) {
            val out = ArrayList(target)
            val added = ArrayList<Placed>()
            for ((k, p) in took.withIndex()) {
                val at = p.index.coerceIn(0, out.size)
                out.add(at, moved[k])
                added += Placed(at, moved[k])
            }
            put(toPageId, out, took.map { it.item }, moved)
            deltas += PageDelta(s.pageId, took, added)
        } else {
            // Its own page already shows them gone; it is saved so.
            InkPages.save(session, s.pageId)
            deltas += PageDelta(s.pageId, took, emptyList())
            val out = ArrayList(target)
            val added = ArrayList<Placed>()
            for (item in moved) {
                out += item
                added += Placed(out.lastIndex, item)
            }
            put(toPageId, out, emptyList(), moved)
            deltas += PageDelta(toPageId, emptyList(), added)
        }
        InkHistory.of(session).record(deltas)
        landing = Landing(toPageId, shownAt)
        ghost = emptyList()
        moving = false
        edgeDir = 0
        select(toPageId, moved.map { it.id })
    }

    /** Set by the note screen: the sticky notes, for handwriting dragged into an open one. */
    var stickies: StickyEdit? = null

    /**
     * The drag was let go over an open sticky on [toPageId] (the designer): the box's middle, with
     * its top left at ([left], [top]) in that page's points, is inside the sticky's square. The
     * lifted strokes leave the page and become the sticky's ink, selected by its own lasso. One
     * Undo step. False when there is no such sticky; the move then lands on the page as always.
     */
    fun intoSticky(toPageId: String, left: Float, top: Float): Boolean {
        val st = stickies ?: return false
        val s = selected ?: return false
        val took = lifted
        if (took.isEmpty()) return false
        val o = st.open?.takeIf { it.pageId == toPageId } ?: return false
        val sq = st.lasso
        if (!sq.accepts || sq.side <= 0f) return false
        val box = StrokeOps.box(took.map { it.item }) ?: return false
        val mx = left + (box[2] - box[0]) / 2f
        val my = top + (box[3] - box[1]) / 2f
        if (mx < sq.originX || mx > sq.originX + sq.side || my < sq.originY || my > sq.originY + sq.side) return false
        // Into the sticky's own points, kept inside its square as far as it fits.
        val by = sq.kept(
            floatArrayOf(left - sq.originX, top - sq.originY, left - sq.originX + (box[2] - box[0]), top - sq.originY + (box[3] - box[1])),
            0f, 0f,
        )
        val dx = left - sq.originX + by.x - box[0]
        val dy = top - sq.originY + by.y - box[1]
        val lines = took.map { StrokeOps.moved(it.item, dx, dy, it.item.id).stroke }
        val before = st.item(o)?.sticky?.strokesList ?: return false
        val at = st.inkFromPage(s.pageId, took, lines) ?: return false
        lifted = emptyList()
        clear()
        sq.arrived(o, before, before + lines, at)
        return true
    }

    // ---- Resize and turn (items 37, 38) ----

    /**
     * A resize or turn was let go: every lifted stroke goes through (a x + b y + tx, c x + d y + ty)
     * and back in its own place among the page's strokes. One Undo step; they stay selected.
     */
    fun finishTransform(a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float) {
        val s = selected ?: return cancelMove()
        val took = lifted
        if (took.isEmpty()) return cancelMove()
        val same = kotlin.math.abs(a - 1f) < 1e-4f && kotlin.math.abs(d - 1f) < 1e-4f &&
            kotlin.math.abs(b) < 1e-4f && kotlin.math.abs(c) < 1e-4f && kotlin.math.abs(tx) < 0.01f && kotlin.math.abs(ty) < 0.01f
        if (same) return cancelMove()
        val target = items(s.pageId) ?: return cancelMove()
        lifted = emptyList()
        val shownAt = InkPages.version(session.inkKey, s.pageId)
        val changed = took.map { StrokeOps.transformed(it.item, a, b, c, d, tx, ty, StrokeOps.newId()) }
        val out = ArrayList(target)
        val added = ArrayList<Placed>()
        for ((k, p) in took.withIndex()) {
            val at = p.index.coerceIn(0, out.size)
            out.add(at, changed[k])
            added += Placed(at, changed[k])
        }
        put(s.pageId, out, took.map { it.item }, changed)
        InkHistory.of(session).record(listOf(PageDelta(s.pageId, took, added)))
        landing = Landing(s.pageId, shownAt)
        ghost = emptyList()
        moving = false
        edgeDir = 0
        select(s.pageId, changed.map { it.id })
    }

    // ---- Change style (item 35; the designer) ----

    /** The strokes as they were when Change style began, in their places; null when no change is open. */
    private var styleOrig: List<Placed>? = null
    private var styleNewIds: LongArray = LongArray(0)
    private var styleLevel: Int? = null
    private var styleColor: Int? = null

    /** The Change style panel's starting width level and color: the first stroke it changes. */
    fun styleStart(ptPerDp: Float): Pair<Int, Int>? {
        val first = selectedItems().firstOrNull(WidthColor::styles) ?: return null
        return WidthColor.levelOf(first, ptPerDp) to first.stroke.color
    }

    /**
     * Applies Change style live: the width level and the color picked so far go on every
     * Fountain, Ballpoint, Calligraphy, Highlighter and Marker stroke in the selection, each made
     * from the stroke as it was before the panel opened. Saved and made one Undo step by [endStyle].
     */
    fun applyStyle(level: Int?, color: Int?, ptPerDp: Float) {
        val s = selected ?: return
        val list = items(s.pageId) ?: return
        if (styleOrig == null) {
            val ids = s.ids.toHashSet()
            val orig = ArrayList<Placed>()
            for ((i, item) in list.withIndex()) if (item.id in ids && WidthColor.styles(item)) orig += Placed(i, item)
            if (orig.isEmpty()) return
            styleOrig = orig
            styleNewIds = LongArray(orig.size) { StrokeOps.newId() }
        }
        val orig = styleOrig ?: return
        if (level != null) styleLevel = level
        if (color != null) styleColor = color
        val now = orig.mapIndexed { k, p -> WidthColor.styled(p.item, styleLevel, styleColor, ptPerDp, styleNewIds[k]) }
        val byIndex = HashMap<Int, Item>()
        for ((k, p) in orig.withIndex()) byIndex[p.index] = now[k]
        val out = ArrayList<Item>(list.size)
        val off = ArrayList<Item>()
        for ((i, item) in list.withIndex()) {
            val n = byIndex[i]
            if (n != null) {
                off += item
                out += n
            } else {
                out += item
            }
        }
        val look = session.pages.firstOrNull { it.id == s.pageId }?.look ?: return
        val box = StrokeOps.box(off + now) ?: return
        InkPages.erased(
            session, s.pageId, look, null,
            items = out,
            removed = LongArray(off.size) { off[it].id },
            added = now,
            order = InkErase.order(out),
            dirty = floatArrayOf(box[0] - 1f, box[1] - 1f, box[2] + 1f, box[3] + 1f),
        )
        val keep = s.ids.toHashSet()
        for (p in orig) keep -= p.item.id
        val ids = list.filter { it.id in keep }.map { it.id } + now.map { it.id }
        val wasStyling = styling
        select(s.pageId, ids)
        styling = wasStyling
    }

    /** Change style is done (the panel closed, the selection ended): saved, as one Undo step. */
    fun endStyle() {
        val orig = styleOrig ?: return
        styleOrig = null
        styleLevel = null
        styleColor = null
        val s = selected ?: return
        val list = items(s.pageId) ?: return
        val newIds = styleNewIds.toHashSet()
        val added = ArrayList<Placed>()
        for ((i, item) in list.withIndex()) if (item.id in newIds) added += Placed(i, item)
        if (added.isEmpty()) return
        InkPages.save(session, s.pageId)
        InkHistory.of(session).record(listOf(PageDelta(s.pageId, orig, added)))
    }
}
