package com.atlvscw.slivernotes.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.atlvscw.slivernotes.proto.Item
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An item and where it sits among its page's items, counted from the bottom. */
class Placed(val index: Int, val item: Item)

/**
 * What one change did to one page: the items it took off ([removed], with the places they had
 * before the change) and the items it put on ([added], with the places they have after it), each
 * in rising order of place. A stroke written is one added item; an erase is the strokes it took
 * off and the pieces it left.
 */
class PageDelta(val pageId: String, val removed: List<Placed>, val added: List<Placed>) {
    companion object {
        /** The change from [before] to [after], or null when they hold the same items. */
        fun between(pageId: String, before: List<Item>, after: List<Item>): PageDelta? {
            val was = HashSet<Long>(before.size * 2)
            for (item in before) was += item.id
            val now = HashSet<Long>(after.size * 2)
            for (item in after) now += item.id
            val removed = ArrayList<Placed>()
            for ((i, item) in before.withIndex()) if (item.id !in now) removed += Placed(i, item)
            val added = ArrayList<Placed>()
            for ((i, item) in after.withIndex()) if (item.id !in was) added += Placed(i, item)
            if (removed.isEmpty() && added.isEmpty()) return null
            return PageDelta(pageId, removed, added)
        }
    }
}

/**
 * Undo and Redo for one open note (master item 27; Appendix B section 9, Drawing rule 7).
 * Small steps that name the items they change, so only those strokes' boxes on
 * the page picture are drawn again. In memory only: no step limit while the note is open, and
 * leaving the note clears it. If Android warns that memory is low, [trim] drops the oldest half.
 * Main thread only.
 */
class NoteHistory internal constructor() {
    /**
     * One Undo step: changes on pages ([pages]), or a page moved in the page panel ([move]; the designer:
     * Undo puts a moved page back where it was).
     */
    private class Step(
        val pages: List<PageDelta>,
        val move: PageMove? = null,
        val removal: PageRemoval? = null,
        val bake: PageBake? = null,
        val tint: PageTint? = null,
    )

    /**
     * A page's tint was changed ("Tint entire page", the designer): from [from] to [to], each
     * a color with its see-through amount, or 0 for none. Undo puts [from] back; Redo, [to].
     */
    class PageTint(val pageId: String, val from: Int, val to: Int)

    private suspend fun retint(session: NoteSession, pageId: String, tint: Int) {
        if (!session.setTint(pageId, tint)) return
        InkPages.lookChanged(session, pageId)
        onPagesMoved()
    }

    /** A page was tinted, or its tint taken off: one Undo step that puts it back as it was. */
    fun tinted(pageId: String, from: Int, to: Int) {
        undoSteps.addLast(Step(emptyList(), tint = PageTint(pageId, from, to)))
        redoSteps.clear()
        refresh()
    }

    /**
     * Pages baked: each old page was taken out and a new page with the baked
     * picture took its place. Undo puts the old pages back and takes the new ones out; Redo does
     * the opposite. [old] and [new] hold the pages that are out of the note at the moment.
     */
    class PageBake(val oldIds: List<String>, val newIds: List<String>, var old: List<NoteSession.DeletedPage>) {
        var new: List<NoteSession.DeletedPage> = emptyList()
    }

    private suspend fun unbake(session: NoteSession, b: PageBake) {
        // Old pages back first, so the note is never left without a page.
        for (d in b.old.asReversed()) session.restorePage(d)
        val gone = ArrayList<NoteSession.DeletedPage>()
        for (id in b.newIds) session.deletePage(id)?.let {
            gone += it
            InkPages.forget(session.inkKey, id)
        }
        b.new = gone
        onPagesMoved()
    }

    private suspend fun rebake(session: NoteSession, b: PageBake) {
        for (d in b.new.asReversed()) session.restorePage(d)
        val gone = ArrayList<NoteSession.DeletedPage>()
        for (id in b.oldIds) session.deletePage(id)?.let {
            gone += it
            InkPages.forget(session.inkKey, id)
        }
        b.old = gone
        onPagesMoved()
    }

    /** Pages were baked: one Undo step that brings them back as they were. */
    fun baked(bake: PageBake) {
        undoSteps.addLast(Step(emptyList(), bake = bake))
        redoSteps.clear()
        refresh()
    }

    /** A page deleted in the page panel (item 88.5; the designer): Undo puts it back. */
    /**
     * Pages deleted or cut in the page panel (item 88; the designer): Undo puts them back. With
     * [pasted] true it is the other way round, pages pasted in: Undo takes them out again and
     * Redo puts them back. [deleted] is in the order the pages were taken out.
     */
    class PageRemoval(var deleted: List<NoteSession.DeletedPage>, val pasted: Boolean = false, val pageIds: List<String> = deleted.map { it.pageId })

    private suspend fun takeOut(session: NoteSession, r: PageRemoval) {
        val gone = ArrayList<NoteSession.DeletedPage>()
        for (id in r.pageIds) session.deletePage(id)?.let {
            gone += it
            InkPages.forget(session.inkKey, id)
        }
        r.deleted = gone
        onPagesMoved()
    }

    private suspend fun putBack(session: NoteSession, r: PageRemoval) {
        for (d in r.deleted.asReversed()) session.restorePage(d)
        onPagesMoved()
    }

    /** The page [pageId] moved from place [from] to place [to] (page panel, item 88.4). */
    class PageMove(val pageId: String, val from: Int, val to: Int)

    private val undoSteps = ArrayDeque<Step>()
    private val redoSteps = ArrayDeque<Step>()

    /** Set by the note screen: runs on the main thread after Undo or Redo moved a page. */
    var onPagesMoved: () -> Unit = {}

    /** Steps are put on their pages one after the other, in the order they were asked for. */
    private val working = Mutex()

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    private fun refresh() {
        canUndo = undoSteps.isNotEmpty()
        canRedo = redoSteps.isNotEmpty()
    }

    /** A change was made: it becomes the newest Undo step, and nothing is left to redo. */
    fun record(pages: List<PageDelta>) {
        if (pages.isEmpty()) return
        undoSteps.addLast(Step(pages))
        redoSteps.clear()
        refresh()
    }

    /** A page was deleted in the page panel: one Undo step that puts it back. */
    fun removed(removal: PageRemoval) {
        undoSteps.addLast(Step(emptyList(), removal = removal))
        redoSteps.clear()
        refresh()
    }

    /** A page was moved in the page panel: one Undo step that puts it back. */
    fun moved(move: PageMove) {
        undoSteps.addLast(Step(emptyList(), move))
        redoSteps.clear()
        refresh()
    }

    /** A stroke was written at place [index] on its page. */
    fun added(pageId: String, index: Int, item: Item) =
        record(listOf(PageDelta(pageId, emptyList(), listOf(Placed(index, item)))))

    /** Takes back the newest step. False when there is nothing to undo. */
    fun undo(session: NoteSession, scope: CoroutineScope): Boolean {
        val step = undoSteps.removeLastOrNull() ?: return false
        redoSteps.addLast(step)
        refresh()
        scope.launch {
            working.withLock {
                step.move?.let { m -> if (session.movePage(m.pageId, m.from)) onPagesMoved() }
                step.removal?.let { r -> if (r.pasted) takeOut(session, r) else putBack(session, r) }
                step.bake?.let { unbake(session, it) }
                step.tint?.let { t -> retint(session, t.pageId, t.from) }
                for (d in step.pages.asReversed()) apply(session, d, undo = true)
            }
        }
        return true
    }

    /** Does the newest undone step again. False when there is nothing to redo. */
    fun redo(session: NoteSession, scope: CoroutineScope): Boolean {
        val step = redoSteps.removeLastOrNull() ?: return false
        undoSteps.addLast(step)
        refresh()
        scope.launch {
            working.withLock {
                step.move?.let { m -> if (session.movePage(m.pageId, m.to)) onPagesMoved() }
                step.removal?.let { r -> if (r.pasted) putBack(session, r) else takeOut(session, r) }
                step.bake?.let { rebake(session, it) }
                step.tint?.let { t -> retint(session, t.pageId, t.to) }
                for (d in step.pages) apply(session, d, undo = false)
            }
        }
        return true
    }

    /** Android is low on memory: the oldest half of the Undo steps go (item 27). */
    fun trim() {
        repeat(undoSteps.size / 2) { undoSteps.removeFirst() }
        refresh()
    }

    /**
     * Puts one page's change on, or takes it back. On a page near the screen only the changed
     * strokes' boxes are drawn again; a page far away is read, changed and saved.
     */
    private suspend fun apply(session: NoteSession, d: PageDelta, undo: Boolean) {
        val takeOut = if (undo) d.added else d.removed
        val putIn = if (undo) d.removed else d.added
        val held = InkPages.page(session.inkKey, d.pageId)
        // A page that cannot be read is never written over (Appendix B section 8).
        val current = held ?: session.readPage(d.pageId) ?: return
        val ids = HashSet<Long>(takeOut.size * 2)
        for (p in takeOut) ids += p.item.id
        val out = ArrayList<Item>(current.itemsCount + putIn.size)
        for (item in current.itemsList) if (item.id !in ids) out += item
        for (p in putIn) out.add(p.index.coerceIn(0, out.size), p.item)
        // Only pictures changed (items 94 to 98): they sit under the ink, so its picture stays.
        // Sticky notes (item 6) sit over the ink and are drawn from their items, so they go the same way.
        // Recording strips (items 101, 102) too.
        val picturesOnly = (takeOut + putIn).all {
            it.item.kindCase == Item.KindCase.IMAGE || it.item.kindCase == Item.KindCase.STICKY ||
                it.item.kindCase == Item.KindCase.AUDIO || it.item.kindCase == Item.KindCase.TAPE
        }
        if (picturesOnly && held != null) {
            InkPages.setPictures(session, d.pageId, out)
            return
        }
        // Only typed text changed (item 69): it is drawn from its items, so the ink picture stays.
        val typedOnly = (takeOut + putIn).all { it.item.kindCase == Item.KindCase.TEXT }
        if (typedOnly && held != null) {
            InkPages.setTyped(session, d.pageId, out)
            return
        }
        val look = session.pages.firstOrNull { it.id == d.pageId }?.look
        // Still held: nothing above waited when [held] was found.
        if (held != null && look != null) {
            val dirty = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            for (list in arrayOf(takeOut, putIn)) for (p in list) {
                val b = InkErase.box(p.item) ?: continue
                dirty[0] = min(dirty[0], b[0] - 1f)
                dirty[1] = min(dirty[1], b[1] - 1f)
                dirty[2] = max(dirty[2], b[2] + 1f)
                dirty[3] = max(dirty[3], b[3] + 1f)
            }
            // Undo pieces: where the page's picture of this box was kept from
            // before the change, it is laid back in; otherwise the box is drawn again as before.
            InkPages.undone(
                session, d.pageId, look,
                items = out,
                removed = LongArray(takeOut.size) { takeOut[it].item.id },
                added = putIn.map { it.item },
                order = InkErase.order(out),
                dirty = dirty,
                from = InkPages.stateOf(current.itemsList),
                to = InkPages.stateOf(out),
            )
            InkPages.save(session, d.pageId)
            return
        }
        InkPages.replacePage(session, d.pageId, current.toBuilder().clearItems().addAllItems(out).build())
    }
}

/**
 * The open notes' Undo histories. They outlive the screen, so turning the tablet, which rebuilds
 * the screen, keeps every Undo step (hard rule A4). They go when the note is left.
 */
object InkHistory {
    private val open = HashMap<String, NoteHistory>()

    fun of(session: NoteSession): NoteHistory = open.getOrPut(session.inkKey) { NoteHistory() }

    fun closed(note: String) {
        open.remove(note)
    }

    /** Android is low on memory: every open note drops its oldest Undo steps. */
    fun lowMemory() {
        open.values.forEach { it.trim() }
        InkPages.lowMemory()
    }
}
