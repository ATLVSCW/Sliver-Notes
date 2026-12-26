package com.atlvscw.slivernotes.ui

import android.content.Context
import android.hardware.input.InputManager
import android.graphics.Paint
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.Pictures
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.note.TypedFonts
import com.atlvscw.slivernotes.note.TypingPick
import com.atlvscw.slivernotes.note.TypedText
import com.atlvscw.slivernotes.proto.Item
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Bold, italic, underline and strikethrough, each on or off. */
data class Marks(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
) {
    fun has(mark: Mark): Boolean = when (mark) {
        Mark.Bold -> bold
        Mark.Italic -> italic
        Mark.Underline -> underline
        Mark.Strike -> strike
    }

    fun flip(mark: Mark): Marks = when (mark) {
        Mark.Bold -> copy(bold = !bold)
        Mark.Italic -> copy(italic = !italic)
        Mark.Underline -> copy(underline = !underline)
        Mark.Strike -> copy(strike = !strike)
    }
}

enum class Mark { Bold, Italic, Underline, Strike }

private fun marksOf(look: TypedText.Style): Marks = Marks(look.bold, look.italic, look.underline, look.strike)

private fun TypedText.Style.with(m: Marks): TypedText.Style =
    copy(bold = m.bold, italic = m.italic, underline = m.underline, strike = m.strike)

private fun TypedText.Style.set(mark: Mark, on: Boolean): TypedText.Style = when (mark) {
    Mark.Bold -> copy(bold = on)
    Mark.Italic -> copy(italic = on)
    Mark.Underline -> copy(underline = on)
    Mark.Strike -> copy(strike = on)
}

private const val OPAQUE = 0xFF000000.toInt()

/**
 * Typing on the page (master item 69): with the Keyboard tool on, a
 * tap on the page puts the cursor into the page's typed text, or starts it. Typing follows the
 * page's margins like a word processor (the designer): the text starts
 * at the left margin and wraps at the right one, and a tap picks the place in the text, not a
 * new spot on the page. No visible box. What is typed is saved onto the page after each word, a
 * moment after each pause and when typing ends (hard rule A2), and each save is one Undo step.
 *
 * Every letter has its own look (master item 70): new letters come out in the
 * note's typing style (font, size and color), and bold, italic, underline and strikethrough
 * follow the letters at the cursor unless they were picked on the formatting bar.
 */
class TypeEdit(val session: NoteSession) {
    var scope: CoroutineScope? = null

    /** The Fonts box's font, size and color (item 86), read when a new block is started. */
    var defaults: () -> TypingDefaults = { TypingDefaults(TypedText.DEFAULT_FONT, 12, TypedText.BLACK) }

    /** The app's file of an added font, by its ID; null when the app does not have it. */
    var appFont: (String) -> File? = { null }

    /**
     * Bold, italic, underline or strikethrough picked on the bar before typing was started: the
     * typing that starts next takes them for its first letters.
     */
    var carry by mutableStateOf<Marks?>(null)
        private set

    /** The added fonts this note was already given its own copy of, in this session. */
    private val fontsDone = HashSet<String>()

    /**
     * A place the cursor is sent to, or the words to select ([at] up to [to]). A new one each
     * time, so the same place can be asked for twice.
     */
    class Jump(val at: Int, val to: Int = at)

    /**
     * The one hidden text box the keyboard types into ([TypingReceiver]); null while the note
     * screen is not up. There is one for the whole note (the designer: typing no longer has a
     * box of its own on each page, so nothing is handed from box to box).
     */
    internal var box: EditText? = null

    /**
     * The letter a press and hold landed on (both halves the same place): a drag from there
     * selects from it to the finger, letter by letter (the designer).
     */
    private var anchor: Pair<Int, Int>? = null

    /**
     * One page the block being typed into reaches (the designer, step 2): the page, the ID its
     * words have there, and its item as the page holds it now (null while it has none).
     */
    class Seg internal constructor(
        val pageId: String,
        /** The page and the note's page setup, as they were when the page was taken in. */
        val on: TypedText.On,
        val itemId: Long,
        internal var onPage: Item?,
    )

    /**
     * One page's stretch of the words, as they are laid out now: from [start] in the block's
     * words, [rich] its own words, and [flows] and [mid] as the page saves them. [spare]: the
     * words ended on an earlier page, so this page is left without typed text.
     */
    class Piece internal constructor(
        val start: Int,
        val rich: TypedText.Rich,
        val flows: Boolean,
        val mid: Boolean,
        val spare: Boolean = false,
    ) {
        val end: Int get() = start + rich.text.length
        val continued: Boolean get() = flows && mid
    }

    /** What the words still wait for: a page to be read in, or a new page after the page [afterId]. */
    internal sealed class Need {
        class Load(val pageId: String) : Need()

        class NewPage(val afterId: String) : Need()
    }

    /** The page after the block's last page, taken in: its words (added to the block's end) or none for a blank page. */
    private class Taken(val words: TypedText.Rich?)

    /**
     * The block being typed into (the designer, step 2: the reference notes app's way). Its
     * words are one text for all the pages it reaches ([segs]); each page shows its own stretch
     * of them ([pieces]), worked out as it is typed, so words, the cursor and the selection go
     * from page to page with nothing handed over. [rich] is the words as typed now, with every
     * letter's look. [startAt] is where the cursor starts.
     */
    class Active internal constructor(
        first: Seg,
        start: TypedText.Rich,
        val startAt: Int,
        /** Null for a block that follows the note's margins; else the free spot it stays at, on its one page. */
        val free: TypedText.Frame?,
        /** Its words go on from the typed text of the page before. */
        internal var flows: Boolean = false,
        /** With [flows]: its first paragraph is the rest of that page's last one. */
        internal var mid: Boolean = false,
    ) {
        /** The pages it reaches, in order; the first is where its words start. */
        var segs by mutableStateOf(listOf(first))
            internal set

        /** The words as typed now, with every letter's look. */
        var rich by mutableStateOf(start)
            internal set

        /** Each page's stretch of the words, one for each of [segs]. */
        var pieces by mutableStateOf<List<Piece>>(emptyList())
            internal set

        /** The words [pieces] were worked out from. */
        internal var laid: TypedText.Rich? = null

        /** What the words wait for, when the last page cannot hold them and the next is not ready. */
        internal var need: Need? = null

        /**
         * The last page a new page was added after ahead of time ([pageAhead]): only once for
         * each page while typing goes on, so a page taken away again stays away.
         */
        internal var aheadOf: String? = null

        /** The page its words start on. */
        val pageId: String get() = segs[0].pageId

        /** The words as typed now. */
        val text: String get() = rich.text

        /** The cursor, or the two ends of the selected words, as the box has them. */
        var selStart by mutableIntStateOf(startAt)
            internal set
        var selEnd by mutableIntStateOf(startAt)
            internal set

        /**
         * A tap at the end of a page's last line: the page (its number in [pieces]) the cursor
         * is kept on, though the next page's words start at that very place; -1 when none.
         */
        var endHold by mutableIntStateOf(-1)
            internal set

        /**
         * A tap after the last letter of a line that wraps on: the place in the words the cursor
         * is shown at the end of that line for, though the next line starts there; -1 when none.
         */
        var lineHold by mutableIntStateOf(-1)
            internal set

        /**
         * Bold, italic, underline and strikethrough picked on the bar with only the cursor: the
         * next letters take them, until the cursor is moved. Null: the next letters follow the
         * letters at the cursor.
         */
        var marks by mutableStateOf<Marks?>(null)
            internal set

        /** Goes up when the box must show [text] as it is here (it changed from outside the box). */
        var reload by mutableIntStateOf(0)
            internal set

        /** Where a tap sent the cursor, or the words a press and hold selected. */
        var jump by mutableStateOf<Jump?>(null)
            internal set

        /**
         * Set with [reload] when the words changed away from the cursor (words taken in from
         * the page after, Undo and Redo): the box swaps only the part that changed, so its
         * cursor and the keyboard's word stay. Otherwise its cursor goes to the end.
         */
        internal var keepCursor = false

        /**
         * How many empty lines a tap below the words added at their end and nothing was typed
         * on yet: they go again when the cursor is put somewhere else or typing ends.
         */
        internal var pad = 0

        /** Its pages that are on the screen now ([TypingField]); the view is brought to the cursor's page when it is not. */
        internal val onScreen = HashSet<String>()

        /** Whether the last change added letters (true) or took some away (false); null before the first. */
        internal var grew: Boolean? = null
    }

    var active by mutableStateOf<Active?>(null)
        private set

    /** The save that waits for a pause in the typing. */
    private var waiting: Job? = null

    /** A page was added for words that ran over (the note screen shows it). */
    var onPageAdded: () -> Unit = {}

    /** The cursor is on the page [pageId] and that page is not on the screen; the note screen brings it into view. */
    var onFollow: (String) -> Unit = {}

    /** The reading in or adding of a page that words running over wait for. */
    private var flowJob: Job? = null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    private fun onOf(info: NoteSession.PageInfo) = TypedText.On(info.look.width, info.look.height, session.pageSetup)

    /** The block a tap at ([x], [y]) goes to: the one under it, else the nearest above or below. */
    private fun pick(list: List<Item>, x: Float, y: Float, on: TypedText.On): Item? =
        TypedText.hit(list, x, y, on) ?: TypedText.nearest(list, y, on)

    /**
     * Where in [item]'s words a tap at ([x], [y]) puts the cursor, the way a word processor does:
     * a tap below the last line goes to the end of what is typed.
     */
    private fun cursorFor(item: Item, x: Float, y: Float, on: TypedText.On): Int {
        val words = TypedText.plain(item.text)
        if (y > TypedText.frameOf(item, on).y + TypedText.height(item, on)) return words.length
        return TypedText.offsetAt(item, x, y, on).coerceIn(0, words.length)
    }

    /**
     * Which of [a]'s pages the place [at] of its words is on: the last page whose words start
     * at or before it (at a line that wrapped on to the next page, the next page).
     */
    fun pieceAt(a: Active, at: Int): Int {
        val pieces = a.pieces
        // The cursor was tapped onto the end of a page's last line: it is on that page.
        val held = pieces.getOrNull(a.endHold)
        if (held != null && !held.spare && held.end == at) return a.endHold
        var found = 0
        for (i in pieces.indices) {
            val p = pieces[i]
            if (p.spare) break
            if (p.start <= at) found = i
        }
        return found
    }

    /**
     * The cursor's bar at the place [local] of [item], [a]'s words on one page: at the end of
     * its line when the cursor was tapped there ([Active.lineHold]), else where the place is.
     */
    internal fun caretBar(a: Active, item: Item, local: Int, on: TypedText.On): FloatArray? =
        if (a.lineHold >= 0 && a.selStart == a.selEnd && a.lineHold == a.selEnd) TypedText.endBar(item, local, on)
        else TypedText.cursorBar(item, local, on)

    /** [a]'s words on its page number [index] as typed now, as an item; null when that page shows none. */
    internal fun liveItem(a: Active, index: Int): Item? {
        val seg = a.segs.getOrNull(index) ?: return null
        val piece = a.pieces.getOrNull(index) ?: return null
        if (piece.rich.text.isEmpty()) return null
        return TypedText.item(seg.itemId, a.free, piece.rich, piece.flows, piece.mid)
    }

    /**
     * The ID of the typed text that the block being typed into has on the page [pageId]: the
     * page leaves it out, because [TypingField] draws it as typed now. Null when there is none.
     */
    fun liveOn(pageId: String): Long? = active?.segs?.firstOrNull { it.pageId == pageId }?.itemId

    /** [a]'s words become [rich]; every page's stretch is worked out again. */
    private fun setRich(a: Active, rich: TypedText.Rich) {
        a.rich = rich
        relay(a)
    }

    /** True when the page after [a]'s last page is read in and its typed text goes on from there. */
    private fun nextFlows(a: Active): Boolean {
        val pages = session.pages
        val index = pages.indexOfFirst { it.id == a.segs.last().pageId }
        if (index < 0) return false
        val info = pages.getOrNull(index + 1) ?: return false
        val list = items(info.id) ?: return false
        return TypedText.marginBlock(list, onOf(info))?.text?.flows == true
    }

    /**
     * Takes the page after [a]'s last page in, for words that run on: its typed text when that
     * goes on from here (added to the end of [a]'s words), or a blank page. Null when it cannot
     * be taken in now; [Active.need] then says what the words wait for: the page to be read in,
     * or a new page (there is none after, or it has other things on it, or its typed text starts
     * on its own, a page break).
     */
    private fun takeNext(a: Active): Taken? {
        val last = a.segs.last()
        val pages = session.pages
        val index = pages.indexOfFirst { it.id == last.pageId }
        if (index < 0) return null
        val info = pages.getOrNull(index + 1)
        if (info == null) {
            a.need = Need.NewPage(last.pageId)
            return null
        }
        val list = items(info.id)
        if (list == null) {
            a.need = Need.Load(info.id)
            return null
        }
        val on = onOf(info)
        val block = TypedText.marginBlock(list, on)
        if (block != null && block.text.flows) {
            val words = TypedText.rich(block.text)
            a.rich = if (a.rich.text.isEmpty()) words else TypedText.join(a.rich, words, block.text.mid)
            a.segs = a.segs + Seg(info.id, on, block.id, block)
            return Taken(words)
        }
        if (list.isEmpty() && info.look.pdf == null) {
            var id = 0L
            while (id == 0L) id = NoteFormat.newItemId()
            a.segs = a.segs + Seg(info.id, on, id, null)
            return Taken(null)
        }
        a.need = Need.NewPage(last.pageId)
        return null
    }

    /**
     * Works out each page's stretch of [a]'s words, the way the pages show them (the designer,
     * step 2): a page keeps the lines that fit above its bottom margin and the rest go on to the
     * next page, which is taken in when the words reach it ([takeNext]). When everything fits,
     * words on the page after come back up while there is room. Words with nowhere to go yet
     * stay on the last page until the page they go to is ready ([Active.need]).
     *
     * Pages before [from] are kept as they were. With [editEnd] (where a change of [delta]
     * letters ends in the new words), the pages after the change that start the same way as
     * before are kept as they were too, so typing only works out the pages it changes.
     */
    private fun relay(a: Active, from: Int = 0, delta: Int = 0, editEnd: Int = -1) {
        val before = a.rich
        if (a.free != null) {
            a.need = null
            a.pieces = listOf(Piece(0, a.rich, a.flows, a.mid))
            a.laid = a.rich
            return
        }
        val old = a.pieces
        val reuse = old.size == a.segs.size && old.isNotEmpty()
        var first = if (reuse) from.coerceIn(0, old.lastIndex) else 0
        while (first > 0 && old[first].spare) first--
        val out = ArrayList<Piece>(a.segs.size + 1)
        var i = 0
        var start = 0
        var flows = a.flows
        var mid = a.mid
        var content = a.rich
        if (first > 0) {
            for (k in 0 until first) out.add(old[k])
            val p = old[first]
            i = first
            start = p.start
            flows = p.flows
            mid = p.mid
            content = TypedText.cut(a.rich, start).tail
        }
        val oldNeed = a.need
        a.need = null
        var guard = 0
        while (guard++ < 2000 && i < a.segs.size) {
            // A page after the change that starts where it did, with the same words after it:
            // it and the pages after it come out as they were.
            if (editEnd >= 0 && i > first && reuse && a.segs.size == old.size && i < old.size &&
                !old[i].spare && start == old[i].start + delta && editEnd <= start &&
                flows == old[i].flows && mid == old[i].mid
            ) {
                for (k in i until old.size) {
                    val p = old[k]
                    out.add(Piece(p.start + delta, p.rich, p.flows, p.mid, p.spare))
                }
                a.need = oldNeed
                break
            }
            val seg = a.segs[i]
            val continued = flows && mid
            var at = TypedText.fitAtFast(content, seg.on, continued)
            // Everything fits: words on the page after come back up while there is room, and
            // always when pages of the block would be left empty in between.
            while (at < 0 && nextFlows(a) && (i < a.segs.lastIndex || TypedText.hasRoom(content, seg.on, continued))) {
                if (takeNext(a) == null) break
                content = if (start == 0) a.rich else TypedText.cut(a.rich, start).tail
                at = TypedText.fitAtFast(content, seg.on, continued)
            }
            if (at < 0) {
                out.add(Piece(start, content, flows, mid))
                // Pages the words no longer reach are left without typed text.
                for (k in i + 1 until a.segs.size) {
                    out.add(Piece(a.rich.text.length, TypedText.blank(a.rich.end), true, false, spare = true))
                }
                break
            }
            if (i == a.segs.lastIndex && takeNext(a) == null) {
                // Nowhere for the rest to go yet: it stays on this page for now.
                out.add(Piece(start, content, flows, mid))
                break
            }
            val cut = TypedText.cut(content, at)
            out.add(Piece(start, cut.head, flows, mid))
            start += at
            // (The page taken in may have added its words to the end.)
            content = TypedText.cut(a.rich, start).tail
            flows = true
            mid = cut.mid
            i++
        }
        // Every page has its stretch, even when the guard stopped the work early.
        while (out.size < a.segs.size) {
            out.add(Piece(a.rich.text.length, TypedText.blank(a.rich.end), true, false, spare = true))
        }
        a.pieces = out
        a.laid = a.rich
        // Words were taken in from the page after: the box takes them, its cursor staying where it is.
        if (a.rich !== before) {
            a.keepCursor = true
            a.reload++
        }
    }

    /**
     * A tap on the page at ([x], [y]) in points with the Keyboard tool on. The cursor goes into
     * the page's typed text at the place nearest the tap. A tap below what is typed adds empty
     * lines down to the tap and puts the cursor there, and on a page with no typed text the
     * empty lines start at the top margin (the designer, the way the reference notes app does
     * it: blank space is real empty lines, so Backspace walks back up them). On a page the
     * block being typed into already reaches, only the cursor moves.
     */
    fun tap(pageId: String, x: Float, y: Float, pageW: Float, pageH: Float) {
        if (session.readOnly) return
        anchor = null
        val now = active
        if (now != null && now.segs.any { it.pageId == pageId }) {
            // Empty lines an earlier tap added and nothing was typed on go first; then what is
            // typed goes onto the pages, so the tap is measured against them.
            dropPad(now)
            flush()
            val index = now.segs.indexOfFirst { it.pageId == pageId }
            val list = items(pageId)
            if (active === now && index >= 0 && list != null) {
                val seg = now.segs[index]
                val target = pick(list, x, y, seg.on)
                if (target == null || target.id == seg.itemId) {
                    // A checklist box: its tick turns over, and the cursor stays.
                    if (tickTap(now, index, x, y)) return
                    // The same block: only the cursor moves; the keyboard stays.
                    wake()
                    val n = padFor(now, index, y)
                    if (n > 0) {
                        pad(now, n)
                        return
                    }
                    val piece = now.pieces.getOrNull(index)
                    val item = liveItem(now, index)
                    // After the last letter of a line that wraps on: the cursor stays on that line.
                    val lineEnd = if (piece != null && item != null) TypedText.lineEndAt(item, x, y, seg.on) else -1
                    val at = when {
                        piece == null -> now.text.length
                        item == null -> piece.start
                        lineEnd >= 0 -> piece.start + lineEnd
                        else -> piece.start + cursorFor(item, x, y, seg.on)
                    }
                    val to = at.coerceIn(0, now.text.length)
                    now.lineHold = if (lineEnd >= 0) to else -1
                    // The end of this page's last line is also where the next page's words
                    // start: the cursor stays on the page that was tapped.
                    now.endHold = -1
                    if (piece != null && to == piece.end && pieceAt(now, to) != index) now.endHold = index
                    now.jump = Jump(to)
                    return
                }
            }
        }
        // Typing goes on where the tap was: the keyboard stays up.
        finish()
        val list = items(pageId) ?: return
        val on = TypedText.On(pageW, pageH, session.pageSetup)
        val target = pick(list, x, y, on)
        val a = begin(pageId, target, x, y, on)
        // After the last letter of a line that wraps on: the cursor stays on that line.
        if (target != null) {
            val lineEnd = TypedText.lineEndAt(target, x, y, on)
            // (Counted from where the cursor was put, in case words came before the block's own.)
            val to = a.selEnd - cursorFor(target, x, y, on) + lineEnd
            if (lineEnd >= 0 && to in 0..a.text.length) {
                a.selStart = to
                a.selEnd = to
                a.lineHold = to
                a.jump = Jump(to)
            }
        }
        // A checklist box in the block typing starts in: its tick turns over as well.
        if (target != null) {
            val index = a.segs.indexOfFirst { it.pageId == pageId }
            if (index >= 0 && tickTap(a, index, x, y)) return
        }
        val n = padFor(a, 0, y)
        if (n > 0) pad(a, n)
    }

    /**
     * Typing starts on the page [pageId]: in [target]'s words, at the place nearest ([x], [y]),
     * or, with [target] null, in a new block between the margins, in the note's typing style.
     */
    private fun begin(pageId: String, target: Item?, x: Float, y: Float, on: TypedText.On): Active {
        val a = if (target != null) {
            val rich = TypedText.rich(target.text)
            Active(
                Seg(pageId, on, target.id, target),
                rich,
                cursorFor(target, x, y, on).coerceIn(0, rich.text.length),
                free = if (TypedText.followsMargins(target, on)) null else TypedText.frameOf(target, on),
                flows = target.text.flows,
                mid = target.text.mid,
            )
        } else {
            var id = 0L
            while (id == 0L) id = NoteFormat.newItemId()
            val look = typing().with(carry ?: Marks())
            Active(Seg(pageId, on, id, null), TypedText.blank(look), 0, free = null)
        }
        start(a)
        return a
    }

    /**
     * How many empty lines a tap at the height [y] (page points) on [a]'s page number [index]
     * adds to the end of its words: only on the page its words end on, below them, between the
     * margins, and only when nothing goes on from there onto the next page.
     */
    private fun padFor(a: Active, index: Int, y: Float): Int {
        if (a.free != null || a.need != null || nextFlows(a)) return 0
        val piece = a.pieces.getOrNull(index) ?: return 0
        if (piece.spare || piece.end != a.text.length) return 0
        for (k in index + 1 until a.pieces.size) if (!a.pieces[k].spare) return 0
        val seg = a.segs[index]
        val frame = TypedText.marginFrame(seg.on)
        return TypedText.breaksTo(piece.rich, y - frame.y, seg.on, piece.continued, typing())
    }

    /** Adds [n] empty lines to the end of [a]'s words and puts the cursor on the last one. */
    private fun pad(a: Active, n: Int) {
        val had = a.rich
        val length = had.text.length
        val look = typing()
        setRich(a, TypedText.edited(had, had.text + "\n".repeat(n), length, 0, n) { look })
        a.pad = n
        a.grew = null
        // The box takes the new words and its cursor goes to their end.
        a.keepCursor = false
        a.reload++
    }

    /** Takes the empty lines of [pad] off again when nothing was typed on them. */
    private fun dropPad(a: Active) {
        val n = a.pad
        if (n <= 0) return
        a.pad = 0
        val text = a.rich.text
        if (text.length < n) return
        for (i in text.length - n until text.length) if (text[i] != '\n') return
        val rich = a.rich
        setRich(
            a,
            TypedText.edited(rich, text.substring(0, text.length - n), text.length - n, n, 0) {
                rich.looks[it.coerceIn(0, rich.text.length)]
            },
        )
        a.grew = null
        a.keepCursor = false
        a.reload++
    }

    /**
     * A press and hold on the page at ([x], [y]) in points with the Keyboard tool on: the
     * cursor goes to the letter under it, and never selects the whole word (the designer).
     * True when it landed in typed words; [dragTo] then selects from that letter, both ways.
     */
    fun press(pageId: String, x: Float, y: Float, pageW: Float, pageH: Float): Boolean {
        if (session.readOnly) return false
        anchor = null
        val held = active
        if (held != null && held.segs.any { it.pageId == pageId }) {
            dropPad(held)
            flush()
        }
        val list = items(pageId) ?: return false
        val now = active
        val index = now?.segs?.indexOfFirst { it.pageId == pageId } ?: -1
        val on = if (now != null && index >= 0) now.segs[index].on else TypedText.On(pageW, pageH, session.pageSetup)
        // A press on the cursor bar itself, or right beside it (the designer: with the pen
        // the press goes straight onto the bar): the drag selects from the cursor's own place.
        if (now != null && index >= 0 && onCursor(now, index, x, y)) {
            wake()
            val at = now.selEnd.coerceIn(0, now.text.length)
            anchor = at to at
            now.jump = Jump(at)
            return true
        }
        val target = TypedText.hit(list, x, y, on) ?: return false
        val a: Active
        val i: Int
        if (now != null && index >= 0 && target.id == now.segs[index].itemId) {
            a = now
            i = index
            wake()
        } else {
            finish()
            a = begin(pageId, target, x, y, on)
            i = 0
        }
        val piece = a.pieces.getOrNull(i) ?: return false
        val item = liveItem(a, i) ?: return false
        val text = a.text
        val at = (piece.start + TypedText.offsetAt(item, x, y, a.segs[i].on)).coerceIn(0, text.length)
        anchor = at to at
        a.jump = Jump(at)
        return true
    }

    /**
     * The formatting bar's keyboard button (the designer): true keeps the on-screen keyboard
     * away while typing, whatever keyboard is connected.
     */
    var keyboardOff = false
        private set

    /** The keyboard button was turned [off] or on: the on-screen keyboard follows at once. */
    fun keyboardSwitch(off: Boolean) {
        if (keyboardOff == off) return
        keyboardOff = off
        TypingBox.show(this)
    }

    /**
     * Word's shortcuts on a plugged in keyboard (the designer): Ctrl+B Bold,
     * Ctrl+I Italic, Ctrl+U Underline, Ctrl+T Hanging indent, Ctrl+Enter page break; Ctrl+L Left,
     * Ctrl+E Center, Ctrl+R Right, Ctrl+J Justify (the designer). True when [keyCode], pressed with
     * Ctrl, was one of them. Not Ctrl+Z or Ctrl+Y: the designer left Undo and Redo out.
     */
    fun shortcut(keyCode: Int): Boolean {
        if (active == null) return false
        when (keyCode) {
            KeyEvent.KEYCODE_B -> toggle(Mark.Bold)
            KeyEvent.KEYCODE_I -> toggle(Mark.Italic)
            KeyEvent.KEYCODE_U -> toggle(Mark.Underline)
            KeyEvent.KEYCODE_T -> {
                val now = hanging() ?: return false
                setHanging(!now)
            }
            KeyEvent.KEYCODE_L -> setAlignment(com.atlvscw.slivernotes.proto.Paragraph.Align.LEFT)
            KeyEvent.KEYCODE_E -> setAlignment(com.atlvscw.slivernotes.proto.Paragraph.Align.CENTER)
            KeyEvent.KEYCODE_R -> setAlignment(com.atlvscw.slivernotes.proto.Paragraph.Align.RIGHT)
            KeyEvent.KEYCODE_J -> setAlignment(com.atlvscw.slivernotes.proto.Paragraph.Align.JUSTIFY)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return pageBreak()
            else -> return false
        }
        return true
    }

    /** True while a page break waits for its new page. */
    private var breaking = false

    /**
     * Ctrl+Enter (the designer): a page break at the cursor. A new page is
     * added right after the cursor's page, and the words from the cursor to the end of that
     * page go to its top as a block of their own (flows false, the same as a page added with
     * the + and typed on), so they always start at the top of their own page. Words on the
     * pages after go on from the new page as they did from the old one. The cursor goes to the
     * top of the new page. True when the key was taken (also when nothing could be done now).
     */
    fun pageBreak(): Boolean {
        val a = active ?: return false
        val s = scope ?: return false
        if (session.readOnly || a.free != null) return false
        if (breaking || flowJob?.isActive == true) return true
        if (waiting != null) flush()
        if (active !== a || a.need != null) return true
        val at = min(a.selStart, a.selEnd).coerceIn(0, a.text.length)
        val afterId = a.segs.getOrNull(pieceAt(a, at))?.pageId ?: return true
        breaking = true
        s.launch {
            try {
                val newId = session.addBlankPagesAfter(afterId, 1).firstOrNull() ?: return@launch
                // The added page is its own Undo step, recorded before the two word steps, so
                // the third Undo takes it out again (the designer). Done the
                // way pasted pages are undone.
                InkHistory.of(session).removed(
                    com.atlvscw.slivernotes.note.NoteHistory.PageRemoval(emptyList(), pasted = true, pageIds = listOf(newId)),
                )
                onPageAdded()
                if (InkPages.load(session, newId) == null) return@launch
                breakOnto(a, afterId, newId)
            } finally {
                breaking = false
            }
        }
        return true
    }

    /**
     * The page break itself, once its new page [newId] is there after the page [afterId]. All
     * of it happens in one go, with no waiting in between, and nothing is changed unless every
     * check passes first: the words that move are taken off the cursor's page and put on the
     * new page in the same breath, so they are never only in memory. If typing moved on while
     * the page was added, nothing is done (the new page stays, blank).
     */
    private fun breakOnto(a: Active, afterId: String, newId: String) {
        if (active !== a || a.free != null) return
        if (waiting != null) flush()
        if (active !== a || a.need != null) return
        if (a.laid !== a.rich || a.pieces.size != a.segs.size) relay(a)
        val at = min(a.selStart, a.selEnd).coerceIn(0, a.text.length)
        val index = pieceAt(a, at)
        if (a.segs.getOrNull(index)?.pageId != afterId) return
        val piece = a.pieces.getOrNull(index) ?: return
        // The pages after the cursor's page keep their words as they are saved now; they are
        // let go of here and go on from the new page. Only when they are saved as typed.
        for (k in index + 1 until a.segs.size) {
            val stretch = a.pieces.getOrNull(k) ?: return
            val held = a.segs[k].onPage
            if (stretch.spare || stretch.rich.text.isEmpty()) {
                if (held != null) return
            } else if (held == null || TypedText.rich(held.text) != stretch.rich) {
                return
            }
        }
        val info = session.pages.firstOrNull { it.id == newId } ?: return
        val list = items(newId) ?: return
        if (list.isNotEmpty()) return
        val on = onOf(info)
        val look = lookAt(a, at)
        val local = (at - piece.start).coerceIn(0, piece.rich.text.length)
        // What stays: the words before the cursor. What moves: from the cursor to the end of its page.
        val head = TypedText.cut(a.rich, at).head
        val rest = TypedText.cut(piece.rich, local).tail
        var id = 0L
        while (id == 0L) id = NoteFormat.newItemId()
        val b = Active(Seg(newId, on, id, null), if (rest.text.isEmpty()) TypedText.blank(look) else rest, 0, free = null)
        anchor = null
        a.segs = a.segs.take(index + 1)
        a.grew = null
        a.pad = 0
        a.pieces = emptyList()
        setRich(a, head)
        val left = write(a)
        // Typing goes on at the top of the new page, in the words that moved there.
        start(b)
        save(b)
        if (left != null) flowLater(a, left)
        cursorHandle = false
        onFollow(newId)
    }

    /** The column the Up and Down keys keep to, and the place the cursor was left at with it. */
    private var column = 0f
    private var columnAt = -1

    /**
     * The Up or Down key (the designer): the cursor goes to the line above or
     * below as the words are laid out on the page, keeping its column, and on to the page
     * before or after. (The hidden box holds each paragraph as one long line, so its own Up
     * and Down would jump a whole paragraph.) With Shift ([extend]) it selects. On the first
     * line Up goes to the start of the words, and on the last Down goes to their end.
     */
    fun lineMove(up: Boolean, extend: Boolean): Boolean {
        val a = active ?: return false
        val caret = when {
            extend || a.selStart == a.selEnd -> a.selEnd
            up -> min(a.selStart, a.selEnd)
            else -> max(a.selStart, a.selEnd)
        }.coerceIn(0, a.text.length)
        val index = pieceAt(a, caret)
        val piece = a.pieces.getOrNull(index) ?: return false
        val seg = a.segs.getOrNull(index) ?: return false
        val item = liveItem(a, index)
        var local = (caret - piece.start).coerceIn(0, piece.rich.text.length)
        // The cursor is shown at the end of its line: Up and Down go from that line.
        if (a.lineHold == caret && a.selStart == a.selEnd && local > 0) local--
        val x = when {
            columnAt == caret -> column
            item != null -> TypedText.columnOf(item, local, seg.on)
            else -> 0f
        }
        val step = if (item != null) TypedText.lineStep(item, local, seg.on, !up, x) else null
        val found = if (step != null) {
            piece.start + step
        } else {
            // The first or last line of this page: on to the page before or after.
            val next = if (up) index - 1 else index + 1
            val other = a.pieces.getOrNull(next)
            val otherSeg = a.segs.getOrNull(next)
            if (other == null || otherSeg == null || other.spare) {
                // The page before or after has words of its own: the cursor goes on into them,
                // the way Word does (the designer). Not while selecting.
                if (!extend && cross(a, seg.pageId, up, x)) return true
                if (up) 0 else a.text.length
            } else {
                val otherItem = liveItem(a, next)
                if (otherItem == null) other.start else other.start + TypedText.lineEdge(otherItem, otherSeg.on, last = up, x = x)
            }
        }
        val target = found.coerceIn(0, a.text.length)
        column = x
        columnAt = target
        cursorHandle = false
        if (extend) {
            if (target != a.selEnd) a.jump = Jump(a.selStart, target)
        } else if (target != a.selStart || target != a.selEnd) {
            a.jump = Jump(target)
        }
        return true
    }

    /**
     * Up or Down past the edge of [a]'s words (the designer): when the page
     * right before or after [fromPageId] holds typed words of its own (a separate block), typing
     * goes on in them, with the cursor on their last line (Up) or their first (Down), at the
     * column [x]. True when the key was taken: also while that page is still being read in, and
     * then the cursor goes there once it is. False when there is no such page or no words on it.
     */
    private fun cross(a: Active, fromPageId: String, up: Boolean, x: Float): Boolean {
        if (session.readOnly || a.free != null) return false
        val pages = session.pages
        val i = pages.indexOfFirst { it.id == fromPageId }
        if (i < 0) return false
        val info = pages.getOrNull(if (up) i - 1 else i + 1) ?: return false
        if (items(info.id) != null) return crossOnto(a, info, up, x)
        val s = scope ?: return false
        s.launch {
            if (InkPages.load(session, info.id) != null && active === a) crossOnto(a, info, up, x)
        }
        return true
    }

    /** The move of [cross], once the page [info] is read in. */
    private fun crossOnto(a: Active, info: NoteSession.PageInfo, up: Boolean, x: Float): Boolean {
        if (active !== a) return false
        val list = items(info.id) ?: return false
        val own = HashSet<Long>()
        for (seg in a.segs) own += seg.itemId
        val on = onOf(info)
        var target: Item? = null
        var best = 0f
        for (item in list) {
            if (item.kindCase != Item.KindCase.TEXT || !item.text.hasFrame() || item.id in own) continue
            val top = TypedText.frameOf(item, on).y
            // Up: the block lowest on the page; Down: the one highest on it.
            val key = if (up) top + TypedText.height(item, on) else -top
            if (target == null || key > best) {
                target = item
                best = key
            }
        }
        val t = target ?: return false
        finish()
        val rich = TypedText.rich(t.text)
        val at = TypedText.lineEdge(t, on, last = up, x = x).coerceIn(0, rich.text.length)
        val b = Active(
            Seg(info.id, on, t.id, t),
            rich,
            at,
            free = if (TypedText.followsMargins(t, on)) null else TypedText.frameOf(t, on),
            flows = t.text.flows,
            mid = t.text.mid,
        )
        start(b)
        column = x
        columnAt = at
        cursorHandle = false
        onFollow(info.id)
        return true
    }

    /**
     * The clipboard menu's rows (the designer), done here on the block's own selection. (Build
     * 209 handed them to the hidden typing box's own Cut, Copy and Paste, which take ALL the
     * words whenever the box does not hold the focus: Cut emptied the block. The designer.)
     * Copy and Cut take only the selected words; Paste puts the clipboard's words in as plain
     * words over the selection or at the cursor; Select all selects the block's words, its ends
     * kept on the letters like any selection, so no handle hangs on an empty line.
     */
    fun clipboard(action: ClipAction) {
        val e = box ?: return
        val a = active ?: return
        val words = e.text ?: return
        val from = min(a.selStart, a.selEnd).coerceIn(0, words.length)
        val to = max(a.selStart, a.selEnd).coerceIn(0, words.length)
        val board = e.context.getSystemService(android.content.ClipboardManager::class.java)
        when (action) {
            ClipAction.SelectAll -> {
                val kept = onLetters(a.text, 0, a.text.length) ?: return
                if (kept.first == a.selStart && kept.second == a.selEnd) return
                a.jump = Jump(kept.first, kept.second)
            }
            ClipAction.Copy, ClipAction.Cut -> {
                if (from == to) return
                val picked = words.subSequence(from, to).toString()
                try {
                    board?.setPrimaryClip(android.content.ClipData.newPlainText(null, picked))
                } catch (failed: RuntimeException) {
                    return
                }
                // Taken out of the box like typing over them, so the page follows as it does for typing.
                if (action == ClipAction.Cut) words.delete(from, to)
            }
            ClipAction.Paste -> {
                val held = try {
                    board?.primaryClip
                } catch (failed: RuntimeException) {
                    null
                }
                val clip = held ?: return
                if (clip.itemCount == 0) return
                val pasted = clip.getItemAt(0).coerceToText(e.context)?.toString() ?: return
                if (pasted.isEmpty()) return
                words.replace(from, to, pasted)
                e.setSelection((from + pasted.length).coerceIn(0, e.length()))
            }
        }
    }

    /**
     * True when the last touch on a page was a finger or the pen. Only then are the handles
     * shown; never for the mouse (the designer).
     */
    var touch by mutableStateOf(false)
        private set

    /** True while the cursor's own handle is shown: after a double tap or a hold, until typing or four seconds. */
    var cursorHandle by mutableStateOf(false)
        private set

    /** Goes up each time the cursor's handle is shown or moved, so its four seconds start again. */
    var handleTick by mutableIntStateOf(0)
        private set

    /** A touch came down on a page: with the [mouse], the handles go. */
    fun pointer(mouse: Boolean) {
        touch = !mouse
        if (mouse) cursorHandle = false
    }

    /**
     * The cursor's handle shows, for a finger or the pen: after a double tap, a press and
     * hold, or a drag of the handle. Never after a plain tap (the designer).
     */
    fun cursorPlaced() {
        cursorHandle = touch
        handleTick++
    }

    /** The cursor's handle goes (its four seconds are up). */
    fun cursorHandleOff() {
        cursorHandle = false
    }

    /**
     * A handle on a page, in page points: [x] and [bottom] are the foot of the cursor bar or of
     * the selection's end it hangs under, and [mid] is the middle of that line's height.
     */
    class HandleSpot(val kind: Int, val x: Float, val bottom: Float, val mid: Float) {
        companion object {
            const val START = 1
            const val END = 2
            const val CURSOR = 3
        }
    }

    /**
     * The handles shown on the page [pageId] now (the designer): one at each end of the
     * selected words, or the cursor's own while it is shown. None for the mouse.
     */
    fun handleSpots(pageId: String): List<HandleSpot> {
        if (!touch) return emptyList()
        val a = active ?: return emptyList()
        val index = a.segs.indexOfFirst { it.pageId == pageId }
        if (index < 0) return emptyList()
        val seg = a.segs[index]
        val piece = a.pieces.getOrNull(index) ?: return emptyList()
        val item = liveItem(a, index)
        val frame = a.free ?: TypedText.marginFrame(seg.on)
        val from = min(a.selStart, a.selEnd)
        val to = max(a.selStart, a.selEnd)
        val out = ArrayList<HandleSpot>(2)
        fun add(kind: Int, at: Int) {
            if (pieceAt(a, at) != index) return
            val local = (at - piece.start).coerceIn(0, piece.rich.text.length)
            val bar = when {
                item == null -> TypedText.emptyBar(piece.rich.end)
                kind == HandleSpot.END -> TypedText.endBar(item, local, seg.on)
                kind == HandleSpot.CURSOR -> caretBar(a, item, local, seg.on)
                else -> TypedText.cursorBar(item, local, seg.on)
            } ?: return
            out.add(HandleSpot(kind, frame.x + bar[0], frame.y + bar[2], frame.y + (bar[1] + bar[2]) / 2f))
        }
        if (from == to) {
            if (cursorHandle) add(HandleSpot.CURSOR, to)
        } else {
            add(HandleSpot.START, from)
            add(HandleSpot.END, to)
        }
        return out
    }

    /**
     * The handle at ([x], [y]) in page points on the page [pageId], or null. [r] is a handle's
     * radius in page points.
     */
    fun handleAt(pageId: String, x: Float, y: Float, r: Float): HandleSpot? {
        for (spot in handleSpots(pageId)) {
            val cx = when (spot.kind) {
                HandleSpot.START -> spot.x - r
                HandleSpot.END -> spot.x + r
                else -> spot.x
            }
            val cy = spot.bottom + if (spot.kind == HandleSpot.CURSOR) r * 1.414f else r
            val reach = r * 1.3f
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= reach * reach) return spot
        }
        return null
    }

    /**
     * A handle was taken hold of: a selection's handle moves its end, and the other end stays
     * ([anchor] holds the end that stays).
     */
    fun grab(spot: HandleSpot) {
        val a = active ?: return
        val from = min(a.selStart, a.selEnd)
        val to = max(a.selStart, a.selEnd)
        anchor = when (spot.kind) {
            HandleSpot.START -> to to to
            HandleSpot.END -> from to from
            else -> null
        }
    }

    /** The handle [spot] is dragged to the letter at ([x], [y]) in page points on the page [pageId]. */
    fun dragHandle(spot: HandleSpot, pageId: String, x: Float, y: Float) {
        val a = active ?: return
        val index = a.segs.indexOfFirst { it.pageId == pageId }
        if (index < 0) return
        val piece = a.pieces.getOrNull(index) ?: return
        val item = liveItem(a, index) ?: return
        val at = (piece.start + TypedText.offsetAt(item, x, y, a.segs[index].on)).coerceIn(0, a.text.length)
        if (spot.kind != HandleSpot.CURSOR) {
            // A selection's handle (the designer, from a test): it never goes past the
            // other handle, and it never leaves the letters for an empty line before, between
            // or after the words. The other end stays where it is.
            val fixed = anchor?.first ?: return
            val stretch = if (spot.kind == HandleSpot.START) {
                onLetters(a.text, min(at, fixed - 1).coerceAtLeast(0), fixed)
            } else {
                onLetters(a.text, fixed, max(at, fixed + 1).coerceAtMost(a.text.length))
            }
            val kept = stretch ?: return
            if (kept.first == a.selStart && kept.second == a.selEnd) return
            a.jump = Jump(kept.first, kept.second)
            return
        }
        handleTick++
        if (at == a.selStart && at == a.selEnd) return
        a.jump = Jump(at)
    }

    /**
     * True when ([x], [y]) in page points is on [a]'s cursor bar on its page number [index], or
     * within [CURSOR_REACH] points of it. Never while words are selected (no bar is shown).
     */
    private fun onCursor(a: Active, index: Int, x: Float, y: Float): Boolean {
        if (a.selStart != a.selEnd || pieceAt(a, a.selEnd) != index) return false
        val seg = a.segs.getOrNull(index) ?: return false
        val piece = a.pieces.getOrNull(index) ?: return false
        val item = liveItem(a, index)
        val local = (a.selEnd - piece.start).coerceIn(0, piece.rich.text.length)
        val bar = (if (item != null) caretBar(a, item, local, seg.on) else TypedText.emptyBar(piece.rich.end))
            ?: return false
        val frame = a.free ?: TypedText.marginFrame(seg.on)
        val bx = frame.x + bar[0]
        return x >= bx - CURSOR_REACH && x <= bx + CURSOR_REACH &&
            y >= frame.y + bar[1] - CURSOR_REACH && y <= frame.y + bar[2] + CURSOR_REACH
    }

    /**
     * The finger moved to ([x], [y]) after [press]: the selection reaches from the letter
     * pressed to there, letter by letter, forwards or backwards.
     */
    fun dragTo(pageId: String, x: Float, y: Float) {
        val a = active ?: return
        val word = anchor ?: return
        val index = a.segs.indexOfFirst { it.pageId == pageId }
        if (index < 0) return
        val piece = a.pieces.getOrNull(index) ?: return
        val item = liveItem(a, index) ?: return
        val length = a.text.length
        val at = (piece.start + TypedText.offsetAt(item, x, y, a.segs[index].on)).coerceIn(0, length)
        var from = min(word.first, at).coerceIn(0, length)
        var to = max(word.second, at).coerceIn(0, length)
        // The ends stay on the letters, so no handle is left hanging on an empty line past the
        // words (the designer), and an empty line is never selected by itself. The mouse
        // follows the same rule (the designer: "I select text").
        val kept = onLetters(a.text, from, to)
        if (kept == null) {
            if (at != a.selStart || at != a.selEnd) a.jump = Jump(at)
            return
        }
        from = kept.first
        to = kept.second
        if (from == a.selStart && to == a.selEnd) return
        a.jump = Jump(from, to)
    }

    /**
     * The stretch from [from] to [to] of [text], kept on the letters: its start moves forward
     * off line breaks and its end moves back off them. Null when no letter is left in it.
     */
    private fun onLetters(text: String, from: Int, to: Int): Pair<Int, Int>? {
        var f = from.coerceIn(0, text.length)
        var t = to.coerceIn(0, text.length)
        while (f < t && text[f] == '\n') f++
        while (t > f && text[t - 1] == '\n') t--
        return if (f < t) f to t else null
    }

    /** The keyboard comes up again for the typing under way (it may have been put away). */
    private fun wake() {
        TypingBox.show(this)
    }

    /** Typing starts in [a]. Marks picked on the bar beforehand go to its first letters. */
    private fun start(a: Active) {
        a.marks = carry
        carry = null
        relay(a)
        become(a)
        needFont(typing().font)
        // The pages before and after are read in: words can run on to the next one, come back
        // from it, and Backspace can go up into the one before.
        val pages = session.pages
        val index = pages.indexOfFirst { it.id == a.pageId }
        if (index < 0) return
        for (j in intArrayOf(index - 1, index + 1)) {
            val id = pages.getOrNull(j)?.id ?: continue
            if (items(id) != null) continue
            val after = j > index
            scope?.launch {
                InkPages.load(session, id)
                if (after && active === a) relay(a)
            }
        }
    }

    /** [a] is the block typed into from now on, or none; the hidden box is brought in line at once. */
    private fun become(a: Active?) {
        active = a
        TypingBox.aim(this)
    }

    /**
     * The note's typing style (item 70): what the note picked for itself, and the Fonts box's
     * font, size and color for what it never picked. New letters come out in it.
     */
    fun typing(): TypedText.Style {
        val d = defaults()
        val own = session.typing
        return TypedText.Style(
            font = own.font.ifEmpty { d.font },
            size = (if (own.size > 0) own.size else d.size).coerceIn(1, 64).toFloat(),
            color = (own.color ?: d.color) or OPAQUE,
        )
    }

    /** An added font: made ready to draw, and the note gets its own copy (item 86). */
    private fun needFont(id: String) {
        if (!id.startsWith("asset:") || id in fontsDone) return
        val s = scope ?: return
        s.launch {
            val file = appFont(id)
            if (file != null && session.addFont(id, file)) fontsDone.add(id)
            TypedFonts.readyOne(id) { session.fontFile(it) }
        }
    }

    /** The cursor, or the selected words, of [a]: from where up to where in its words. */
    private fun range(a: Active): Pair<Int, Int> {
        val length = a.rich.text.length
        val s = a.selStart.coerceIn(0, length)
        val e = a.selEnd.coerceIn(0, length)
        return min(s, e) to max(s, e)
    }

    /**
     * Bold, italic, underline and strikethrough of the letters at the place [at]: those of the
     * letter before it on the same line, else of the letter after it, else of the line's end.
     */
    private fun marksAt(rich: TypedText.Rich, at: Int): Marks {
        val text = rich.text
        val i = if (at > 0 && at <= text.length && text[at - 1] != '\n') at - 1 else at
        return marksOf(rich.looks[i.coerceIn(0, text.length)])
    }

    /** The look letters typed at the place [at] of [a] come out in. */
    private fun lookAt(a: Active, at: Int): TypedText.Style = typing().with(a.marks ?: marksAt(a.rich, at))

    /** The box's cursor or selection moved. [byUser]: not by typing, so marks picked for the next letters end. */
    fun selected(a: Active, start: Int, end: Int, byUser: Boolean) {
        if (active !== a) return
        // The cursor left the end of the line it was tapped onto.
        if (a.endHold >= 0 && (start != end || a.pieces.getOrNull(a.endHold)?.end != end)) a.endHold = -1
        if (a.lineHold >= 0 && (start != end || a.lineHold != end)) a.lineHold = -1
        a.selStart = start
        a.selEnd = end
        if (byUser) a.marks = null
    }

    /**
     * What the formatting bar shows. With words selected: the first selected letter's font, size
     * and color, and a mark is on when every selected letter has it. With only the cursor, or
     * no typing under way: the note's typing style, and the marks the next letters will take.
     */
    fun shown(): TypedText.Style {
        val a = active ?: return typing().with(carry ?: Marks())
        val (from, to) = range(a)
        if (from == to) return lookAt(a, from)
        val rich = a.rich
        var bold = true
        var italic = true
        var underline = true
        var strike = true
        for (i in from until to) {
            val look = rich.looks[i]
            bold = bold && look.bold
            italic = italic && look.italic
            underline = underline && look.underline
            strike = strike && look.strike
        }
        return rich.looks[from].copy(bold = bold, italic = italic, underline = underline, strike = strike)
    }

    /**
     * Bold, Italic, Underline or Strikethrough tapped on the bar (item 70). With words selected
     * it changes those words, as one Undo step: on for all of them, or off when all had it.
     * With only the cursor it is for the next letters.
     */
    fun toggle(mark: Mark) {
        if (session.readOnly) return
        val a = active
        if (a == null) {
            carry = (carry ?: Marks()).flip(mark)
            return
        }
        val (from, to) = range(a)
        if (from == to) {
            a.marks = (a.marks ?: marksAt(a.rich, from)).flip(mark)
            return
        }
        val on = !marksOf(shown()).has(mark)
        a.rich = TypedText.restyled(a.rich, from, to) { it.set(mark, on) }
        a.grew = null
        flush()
    }

    /**
     * A font, a size or a color picked on the bar (item 70). With words selected it changes only
     * those words, as one Undo step. With only the cursor, or no typing under way, it becomes
     * this note's typing style: the next letters come out in it, everywhere in the note.
     */
    fun pick(font: String? = null, size: Int? = null, color: Int? = null) {
        if (session.readOnly) return
        if (font != null) needFont(font)
        val a = active
        if (a != null) {
            val (from, to) = range(a)
            if (from != to) {
                a.rich = TypedText.restyled(a.rich, from, to) {
                    it.copy(
                        font = font ?: it.font,
                        size = size?.coerceIn(1, 64)?.toFloat() ?: it.size,
                        color = color?.let { c -> c or OPAQUE } ?: it.color,
                    )
                }
                a.grew = null
                flush()
                return
            }
        }
        val own = session.typing
        session.changeTyping(
            TypingPick(
                font = font ?: own.font,
                size = size?.coerceIn(1, 64) ?: own.size,
                color = color?.let { it or OPAQUE } ?: own.color,
            ),
        )
        // A block with no words yet: its cursor is as tall as the new style at once.
        if (a != null && a.rich.text.isEmpty()) {
            val look = typing().with(a.marks ?: marksOf(a.rich.end))
            setRich(a, TypedText.Rich("", listOf(look), a.rich.paras))
        }
    }

    /**
     * Hanging indent of the paragraph the cursor is in; null when no
     * typing is under way, so there is no paragraph to show or change.
     */
    fun hanging(): Boolean? {
        val a = active ?: return null
        val (from, _) = range(a)
        return a.rich.paras.getOrNull(TypedText.lineOf(a.rich.text, from))?.hanging == true
    }

    /**
     * Alignment of the paragraph the cursor is in (master item 70; the designer); null when no
     * typing is under way.
     */
    fun alignment(): com.atlvscw.slivernotes.proto.Paragraph.Align? {
        val a = active ?: return null
        val (from, _) = range(a)
        return a.rich.paras.getOrNull(TypedText.lineOf(a.rich.text, from))?.align
            ?: com.atlvscw.slivernotes.proto.Paragraph.Align.LEFT
    }

    /**
     * Sets the alignment of the paragraph the cursor is in, as one Undo step. With words
     * selected (the designer): only the selected words are set. Where the selection starts or
     * ends inside a paragraph, a line break goes in there, so the selected words stand on
     * lines of their own and the words before and after stay as they were.
     */
    fun setAlignment(align: com.atlvscw.slivernotes.proto.Paragraph.Align) {
        if (session.readOnly) return
        val a = active ?: return
        val (from, to) = range(a)
        if (to <= from) {
            val next = TypedText.aligned(a.rich, from, to, align)
            if (next === a.rich) return
            a.rich = next
            a.grew = null
            flush()
            return
        }
        if (waiting != null) flush()
        if (active !== a) return
        var rich = a.rich
        var s = from
        var e = to
        // Whole lines selected with their line break: the line after is not part of it.
        if (e - 1 > s && rich.text[e - 1] == '\n') e--
        // Nothing to change: no line breaks go in either.
        if (TypedText.aligned(rich, s, e, align) === rich) return
        // The end first, so the start's place stays right. One space after the selected words
        // stays with them (it does not show at a line's end).
        if (e < rich.text.length && rich.text[e] == ' ') e++
        if (e < rich.text.length && rich.text[e] != '\n') {
            val r = rich
            val at = e
            rich = TypedText.edited(r, r.text.substring(0, at) + "\n" + r.text.substring(at), at, 0, 1) {
                r.looks[it.coerceIn(0, r.text.length)]
            }
        }
        if (s > 0 && rich.text[s - 1] != '\n') {
            val r = rich
            val at = s
            rich = TypedText.edited(r, r.text.substring(0, at) + "\n" + r.text.substring(at), at, 0, 1) {
                r.looks[it.coerceIn(0, r.text.length)]
            }
            s++
            e++
        }
        val split = rich !== a.rich
        rich = TypedText.aligned(rich, s, e, align)
        a.grew = null
        a.pad = 0
        if (split) {
            setRich(a, rich)
            a.selStart = s
            a.selEnd = e
            // The box takes the new line breaks, and the same words stay selected.
            a.keepCursor = true
            a.reload++
            a.jump = Jump(s, e)
        } else {
            a.rich = rich
        }
        flush()
    }

    /**
     * Bullets at the cursor (the designer): with [toggle], puts them on the paragraph the cursor
     * is in or every selected paragraph, or takes them off when all have them, as one Undo step.
     * Returns whether the cursor's paragraph has them.
     */
    fun bullets(toggle: Boolean = false): Boolean {
        val a = active ?: return false
        val (from, to) = range(a)
        if (toggle && !session.readOnly) {
            val next = TypedText.bulleted(a.rich, from, to)
            if (next !== a.rich) {
                a.rich = next
                a.grew = null
                flush()
            }
        }
        return a.rich.paras.getOrNull(TypedText.lineOf(a.rich.text, from))?.list ==
            com.atlvscw.slivernotes.proto.Paragraph.ListKind.BULLET
    }

    /** Checklist at the cursor (the designer), the same way as [bullets]. */
    fun checklist(toggle: Boolean = false): Boolean {
        val a = active ?: return false
        val (from, to) = range(a)
        if (toggle && !session.readOnly) {
            val next = TypedText.checklisted(a.rich, from, to)
            if (next !== a.rich) {
                a.rich = next
                a.grew = null
                flush()
            }
        }
        return a.rich.paras.getOrNull(TypedText.lineOf(a.rich.text, from))?.list ==
            com.atlvscw.slivernotes.proto.Paragraph.ListKind.CHECKBOX
    }

    /**
     * A tap on a checklist box on [a]'s page number [index] ticks it or takes the tick off, as
     * one Undo step, and the cursor stays where it was (the designer). False when the tap is
     * not on a box.
     */
    private fun tickTap(a: Active, index: Int, x: Float, y: Float): Boolean {
        val seg = a.segs.getOrNull(index) ?: return false
        val piece = a.pieces.getOrNull(index) ?: return false
        val item = liveItem(a, index) ?: return false
        val para = TypedText.checkAt(item, x, y, seg.on)
        if (para < 0) return false
        val at = TypedText.lineOf(a.rich.text, piece.start) + para
        val next = TypedText.ticked(a.rich, at)
        if (next === a.rich) return false
        a.rich = next
        a.grew = null
        flush()
        return true
    }

    /**
     * Numbering at the cursor (the designer), the same way as [bullets].
     */
    fun numbering(toggle: Boolean = false): Boolean {
        val a = active ?: return false
        val (from, to) = range(a)
        if (toggle && !session.readOnly) {
            val next = TypedText.numbered(a.rich, from, to)
            if (next !== a.rich) {
                a.rich = next
                a.grew = null
                flush()
            }
        }
        return a.rich.paras.getOrNull(TypedText.lineOf(a.rich.text, from))?.list ==
            com.atlvscw.slivernotes.proto.Paragraph.ListKind.NUMBER
    }

    /**
     * Indent (+1) or Outdent (-1) for the paragraph the cursor is in, or for every selected
     * paragraph, as one Undo step (the designer).
     */
    fun indent(step: Int) {
        if (session.readOnly) return
        val a = active ?: return
        val (from, to) = range(a)
        val next = TypedText.indented(a.rich, from, to, step)
        if (next === a.rich) return
        a.rich = next
        a.grew = null
        flush()
    }

    /** Sets Hanging indent for the paragraph the cursor is in, or for the selected paragraphs, as one Undo step. */
    fun setHanging(on: Boolean) {
        if (session.readOnly) return
        val a = active ?: return
        val (from, to) = range(a)
        val next = TypedText.hanging(a.rich, from, to, on)
        if (next === a.rich) return
        a.rich = next
        a.grew = null
        flush()
    }

    /**
     * The box's words changed; [cursor] is where the cursor is now. [removed] characters at
     * [start] gave way to [added] new ones.
     */
    fun onText(a: Active, now: String, cursor: Int, start: Int, removed: Int, added: Int) {
        if (active !== a) return
        val before = a.text
        if (now == before) return
        // Typing puts the cursor's handle away.
        cursorHandle = false
        a.endHold = -1
        a.lineHold = -1
        // Undo goes a word at a time (the designer, Build 184: Undo took back everything typed).
        // Turning from typing to deleting, or back, ends a step: what was there so far is saved first.
        val grew = now.length >= before.length
        if (a.grew != null && a.grew != grew) {
            flush()
            if (active !== a) return
        }
        a.grew = grew
        // Empty lines a tap added are typed on now: they stay.
        a.pad = 0
        // Only the pages from the one before the change on are worked out again.
        val from = max(0, pieceAt(a, start) - 1)
        // Letters that stayed keep their looks; new ones take the look for their place.
        a.rich = TypedText.edited(a.rich, now, start, removed, added) { at -> lookAt(a, at) }
        if (a.laid != null) relay(a, from, added - removed, start + added) else relay(a)
        // The words ran past the last page: the page they go on to is made ready at once.
        a.need?.let { flowLater(a, it) }
        if (grew) pageAhead(a, cursor)
        // Typing goes on while the cursor's page is off the screen: the view comes back to it.
        val page = a.segs.getOrNull(pieceAt(a, cursor))?.pageId
        // Horizontal: asked on every letter, since the next page can be on the screen by a sliver
        // and still not be the one looked at; the pages decide whether to flip to it (Build 312:
        // it never flipped, because a page showing even its edge counted as on the screen).
        if (page != null && (PageAxis.horizontal || page !in a.onScreen)) onFollow(page)
        // A space, a Tab or a new line after a word ends a step: the word is saved at once.
        if (grew && cursor in 1..now.length && now[cursor - 1].isWhitespace()) {
            flush()
            return
        }
        waiting?.cancel()
        val s = scope
        if (s == null) {
            save(a)
        } else {
            waiting = s.launch {
                delay(SAVE_PAUSE_MS)
                waiting = null
                save(a)
            }
        }
    }

    /** Saves what is typed now, without waiting for a pause. Typing goes on. */
    fun flush() {
        waiting?.cancel()
        waiting = null
        val a = active ?: return
        save(a)
    }

    /** Typing ends: what is typed is saved, and the keyboard goes. */
    fun end() = finish()

    /**
     * Typing ends: what is typed is saved. The one hidden box stays where it is and only lets
     * go of the keyboard, after this call is over (so never in the middle of the screen being
     * rebuilt; the crashes of Builds 191 to 194 came from boxes being taken off the screen).
     * When typing starts again right away, the keyboard never goes.
     */
    private fun finish() {
        val a = active ?: return
        anchor = null
        waiting?.cancel()
        waiting = null
        dropPad(a)
        val need = write(a)
        become(null)
        // Words that ran over still go to their page once it is there.
        if (need != null) flowLater(a, need)
    }

    /**
     * Backspace with the cursor at the very start of the block's words (the designer:
     * Backspace goes on up into the page before, like the reference app). The page before joins the
     * block at its start, so from then on its words and these are one text: when these words go
     * on from that page's last paragraph, its last letter goes; otherwise the cursor goes up to
     * that page's bottom line, as if its empty lines were there, and from there Backspace walks
     * up them line by line. With no room left on that page the words join its last paragraph
     * (like deleting a page break). True when Backspace was taken care of here.
     */
    fun backAtStart(a: Active): Boolean {
        if (active !== a || session.readOnly || a.free != null) return false
        if (waiting != null) flush()
        if (active !== a) return true
        val pages = session.pages
        val index = pages.indexOfFirst { it.id == a.pageId }
        if (index <= 0) return true
        val prevInfo = pages[index - 1]
        val prevList = items(prevInfo.id) ?: return true
        val on = onOf(prevInfo)
        val block = TypedText.marginBlock(prevList, on)
        val firstLook = if (a.text.isNotEmpty()) a.rich.looks[0] else a.rich.end
        val prevRich = block?.let { TypedText.rich(it.text) } ?: TypedText.blank(firstLook)
        val continued = block?.text?.let { it.flows && it.mid } == true
        val edited: TypedText.Rich
        val cursorAt: Int
        if (block != null && a.flows && a.mid) {
            val joined = TypedText.join(prevRich, a.rich, true)
            val at = prevRich.text.length
            if (at <= 0) return true
            edited = TypedText.edited(joined, joined.text.removeRange(at - 1, at), at - 1, 1, 0) {
                joined.looks[it.coerceIn(0, joined.text.length)]
            }
            cursorAt = at - 1
        } else {
            val look = if (block != null) prevRich.end else firstLook
            val breaks = TypedText.roomFor(prevRich, on, continued, look)
            edited = TypedText.stack(prevRich, breaks, a.rich, look)
            cursorAt = prevRich.text.length + breaks
        }
        var id = block?.id ?: 0L
        while (id == 0L) id = NoteFormat.newItemId()
        a.segs = listOf(Seg(prevInfo.id, on, id, block)) + a.segs
        a.flows = block?.text?.flows == true
        a.mid = block?.text?.mid == true
        a.grew = null
        a.pad = 0
        a.pieces = emptyList()
        setRich(a, edited)
        val at = cursorAt.coerceIn(0, a.text.length)
        a.selStart = at
        a.selEnd = at
        // The box takes the page before's words in front of its own, and its cursor goes up.
        a.keepCursor = true
        a.reload++
        a.jump = Jump(at)
        // Saved at once, as one Undo step.
        save(a)
        // The page before is read in, for the next Backspace there.
        val before = pages.getOrNull(index - 2)?.id
        if (before != null && items(before) == null) scope?.launch { InkPages.load(session, before) }
        return true
    }

    /** Saves [a], and sees to the page its words run on to when that page is not there yet. */
    private fun save(a: Active) {
        val need = write(a) ?: return
        flowLater(a, need)
    }

    /**
     * Puts [a]'s words on its pages as typed now, each page its own stretch, and records one
     * Undo step for all of them. A page the words no longer reach loses its typed text. Nothing
     * is written while a page no longer holds what was put there (Undo or Redo changed it;
     * [sync] takes that in). Returns what the words still wait for (a page to be read in, or a
     * new page); null when nothing.
     */
    private fun write(a: Active): Need? {
        if (a.free != null) {
            writeOne(a)
            return null
        }
        if (a.laid !== a.rich || a.pieces.size != a.segs.size) relay(a)
        val segs = a.segs
        val pieces = a.pieces
        val lists = ArrayList<List<Item>>(segs.size)
        for (seg in segs) {
            val list = items(seg.pageId) ?: return Need.Load(seg.pageId)
            if (list.firstOrNull { it.id == seg.itemId } != seg.onPage) return null
            lists.add(list)
        }
        val deltas = ArrayList<PageDelta>()
        for (i in segs.indices) {
            val seg = segs[i]
            val piece = pieces.getOrNull(i)
            val words = piece?.rich
            val old = seg.onPage
            val new = if (piece == null || words == null || words.text.isEmpty()) {
                null
            } else {
                TypedText.item(seg.itemId, null, words, piece.flows, piece.mid)
            }
            if (old == null && new == null) continue
            // The same words, looks and settings as the page has: nothing to write.
            if (old != null && new != null &&
                (old == new || (TypedText.rich(old.text) == TypedText.rich(new.text) && old.text.flows == new.text.flows && old.text.mid == new.text.mid))
            ) {
                continue
            }
            val list = lists[i]
            val at = if (old == null) -1 else list.indexOfFirst { it.id == old.id }
            val out = ArrayList(list)
            val removed = ArrayList<Placed>(1)
            val added = ArrayList<Placed>(1)
            if (at >= 0) {
                removed += Placed(at, list[at])
                out.removeAt(at)
            }
            if (new != null) {
                // In its own place among the page's items; a new block goes on top.
                val to = if (at >= 0) at else out.size
                out.add(to, new)
                added += Placed(to, new)
            }
            InkPages.setTyped(session, seg.pageId, out)
            deltas += PageDelta(seg.pageId, removed, added)
            seg.onPage = new
        }
        if (deltas.isNotEmpty()) InkHistory.of(session).record(deltas)
        return a.need
    }

    /** A block at a free spot: on its own page only, as it was before words could run on. */
    private fun writeOne(a: Active) {
        val seg = a.segs[0]
        val rich = a.rich
        val old = seg.onPage
        if (old == null && rich.text.isEmpty()) return
        val new = if (rich.text.isEmpty()) null else TypedText.item(seg.itemId, a.free, rich, a.flows, a.mid)
        // Nothing changed: the same words, looks and paragraph settings as the page has.
        if (old != null && new != null && TypedText.rich(old.text) == TypedText.rich(new.text) &&
            old.text.flows == new.text.flows && old.text.mid == new.text.mid
        ) {
            return
        }
        val list = items(seg.pageId) ?: return
        val at = if (old == null) -1 else list.indexOfFirst { it.id == old.id }
        // No longer on the page (Undo took it off): [sync] ends the typing.
        if (old != null && at < 0) return
        val out = ArrayList(list)
        val removed = ArrayList<Placed>(1)
        val added = ArrayList<Placed>(1)
        if (at >= 0) {
            removed += Placed(at, list[at])
            out.removeAt(at)
        }
        if (new != null) {
            val to = if (at >= 0) at else out.size
            out.add(to, new)
            added += Placed(to, new)
        }
        InkPages.setTyped(session, seg.pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(seg.pageId, removed, added)))
        seg.onPage = new
    }

    /**
     * The next page is there before the words need it (item 86; the designer): when the cursor
     * comes near the bottom of the note's last page, a blank page is added after it.
     */
    private fun pageAhead(a: Active, cursor: Int) {
        if (a.free != null || a.need != null || flowJob?.isActive == true) return
        val index = pieceAt(a, cursor)
        val seg = a.segs.getOrNull(index) ?: return
        if (seg.pageId == a.aheadOf || seg.pageId != session.pages.lastOrNull()?.id) return
        val piece = a.pieces.getOrNull(index) ?: return
        val item = liveItem(a, index) ?: return
        if (!TypedText.nearFoot(item, (cursor - piece.start).coerceIn(0, piece.rich.text.length), seg.on)) return
        a.aheadOf = seg.pageId
        flowLater(a, Need.NewPage(seg.pageId))
    }

    /**
     * Words ran over and their page is not ready: it is read in, or a new page is added, and
     * then the words are placed again, as they are typed by then.
     */
    private fun flowLater(a: Active, need: Need) {
        val s = scope ?: return
        if (flowJob?.isActive == true) return
        flowJob = s.launch {
            var want: Need? = need
            var tries = 0
            while (want != null && tries++ < 12) {
                when (val step = want) {
                    is Need.Load -> if (InkPages.load(session, step.pageId) == null) return@launch
                    is Need.NewPage -> {
                        val id = session.addBlankPagesAfter(step.afterId, 1).firstOrNull() ?: return@launch
                        onPageAdded()
                        if (InkPages.load(session, id) == null) return@launch
                    }
                }
                if (active === a) {
                    waiting?.cancel()
                    waiting = null
                }
                // (Typing may have ended meanwhile: [write] places the words only while their
                // pages still hold them as they were saved.)
                relay(a)
                want = write(a)
            }
        }
    }

    /**
     * The pages changed. If Undo or Redo changed the words of the block being typed into, it
     * takes them as the pages have them now, and the cursor goes to where the change was (the designer,
     * Build 198: it went to the end of the words); if they took its first page's
     * words off, typing ends.
     */
    fun sync() {
        val a = active ?: return
        val now = ArrayList<Item?>(a.segs.size)
        var changed = false
        for (seg in a.segs) {
            val list = items(seg.pageId)
            if (list == null) {
                now.add(seg.onPage)
                continue
            }
            val item = list.firstOrNull { it.id == seg.itemId }
            now.add(item)
            if (item != seg.onPage) changed = true
        }
        if (!changed) return
        waiting?.cancel()
        waiting = null
        val head = now[0]
        if (head == null) {
            // Its first page's words were taken off: typing ends there.
            if (a.segs[0].onPage != null) become(null)
            return
        }
        // The words again from the pages: the first page's, then each page after it whose words
        // go on from the page before. The block ends before a page whose words do not.
        val segs = ArrayList<Seg>(a.segs.size)
        val first = a.segs[0]
        segs.add(Seg(first.pageId, first.on, first.itemId, head))
        var rich = TypedText.rich(head.text)
        for (k in 1 until a.segs.size) {
            val item = now[k] ?: break
            if (!item.text.flows) break
            val more = TypedText.rich(item.text)
            rich = if (rich.text.isEmpty()) more else TypedText.join(rich, more, item.text.mid)
            val seg = a.segs[k]
            segs.add(Seg(seg.pageId, seg.on, seg.itemId, item))
        }
        val had = a.text
        a.segs = segs
        a.flows = head.text.flows
        a.mid = head.text.mid
        a.grew = null
        a.marks = null
        a.pad = 0
        a.pieces = emptyList()
        setRich(a, rich)
        // The cursor goes to the end of what changed.
        val text = a.text
        val both = min(had.length, text.length)
        var pre = 0
        while (pre < both && had[pre] == text[pre]) pre++
        var post = 0
        while (post < both - pre && had[had.length - 1 - post] == text[text.length - 1 - post]) post++
        val at = (text.length - post).coerceIn(0, text.length)
        a.selStart = at
        a.selEnd = at
        a.keepCursor = true
        a.reload++
        a.jump = Jump(at)
    }

    private companion object {
        /** How long the typing must pause before it is saved, in milliseconds. */
        const val SAVE_PAUSE_MS = 400L

        /** How near the cursor bar a press counts as on it, in page points. */
        const val CURSOR_REACH = 6f
    }
}

/**
 * Touches on the page with the Keyboard tool on (item 69), finger or pen. A tap that does not
 * move puts the cursor into the page's typed text or starts it ([TypeEdit.tap]). A press and
 * hold puts the cursor at the letter under it, and a drag from there selects letter by letter,
 * both ways ([TypeEdit.press], [TypeEdit.dragTo]). The pen's hold is half a finger's, and the
 * mouse needs none: a click that moves selects at once. A touch that moves before it was held is left to scrolling, and a tap on a
 * picture to the picture. [enabled] says whether typing is on.
 */
fun Modifier.typeTaps(
    edit: TypeEdit,
    pageId: String,
    pageW: Float,
    pageH: Float,
    scale: () -> Float,
    enabled: () -> Boolean,
): Modifier =
    pointerInput(edit, pageId, pageW, pageH) {
        // The last plain tap of a finger or the pen, to tell a double tap (the designer).
        var lastTapAt = 0L
        var lastTapPlace = Offset.Zero
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!enabled() || down.isConsumed) return@awaitEachGesture
            val s = scale()
            if (s <= 0f) return@awaitEachGesture
            val x = down.position.x / s
            val y = down.position.y / s
            // The handles are for a finger and the pen, never the mouse (the designer). A
            // touch on one drags it: the cursor, or one end of the selected words.
            edit.pointer(down.type == PointerType.Mouse)
            val held = edit.handleAt(pageId, x, y, HANDLE_RADIUS.toPx() / s)
            if (held != null) {
                down.consume()
                edit.grab(held)
                // The touch is on the handle, under the line: the letter is found on the line.
                val dx = x - held.x
                val dy = y - held.mid
                while (true) {
                    val event = awaitPointerEvent()
                    val c = event.changes.firstOrNull { it.id == down.id } ?: break
                    c.consume()
                    if (!c.pressed) break
                    val now = scale()
                    if (now > 0f) edit.dragHandle(held, pageId, c.position.x / now - dx, c.position.y / now - dy)
                }
                if (held.kind == TypeEdit.HandleSpot.CURSOR) edit.cursorPlaced()
                return@awaitEachGesture
            }
            val items = InkPages.page(edit.session.inkKey, pageId)?.itemsList ?: return@awaitEachGesture
            if (Pictures.of(items).any { it.second.contains(x, y) }) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            if (down.type == PointerType.Mouse) {
                // The mouse (the designer): no hold. A click that does not move is a tap; one
                // that starts moving selects at once from the letter clicked.
                while (true) {
                    val event = awaitPointerEvent()
                    val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (!c.pressed) {
                        if (!c.isConsumed && enabled()) {
                            edit.tap(pageId, x, y, pageW, pageH)
                            edit.cursorPlaced()
                        }
                        return@awaitEachGesture
                    }
                    if ((c.position - down.position).getDistance() > slop) {
                        c.consume()
                        break
                    }
                }
            } else {
                // The pen is held half as long as a finger (the designer).
                val hold = if (down.type == PointerType.Touch) {
                    viewConfiguration.longPressTimeoutMillis
                } else {
                    viewConfiguration.longPressTimeoutMillis / 2
                }
                var lifted = false
                // Null when the touch was held, without moving, for as long as a press and hold takes.
                val over = withTimeoutOrNull(hold) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) break
                        if (!c.pressed) {
                            lifted = !c.isConsumed
                            break
                        }
                    }
                    true
                }
                if (over != null) {
                    if (lifted && enabled()) {
                        edit.tap(pageId, x, y, pageW, pageH)
                        // A plain tap only moves the cursor. A double tap brings the cursor's
                        // drop down, to place the cursor finely (the designer).
                        val again = lastTapAt != 0L &&
                            down.uptimeMillis - lastTapAt <= viewConfiguration.doubleTapTimeoutMillis + 100L &&
                            (down.position - lastTapPlace).getDistance() <= slop * 4f
                        if (again) {
                            edit.cursorPlaced()
                            lastTapAt = 0L
                        } else {
                            lastTapAt = down.uptimeMillis
                            lastTapPlace = down.position
                        }
                    }
                    return@awaitEachGesture
                }
            }
            // Held: the cursor goes to the letter under the finger, and the rest of the touch
            // selects from that letter instead of scrolling the page.
            if (!enabled() || !edit.press(pageId, x, y, pageW, pageH)) return@awaitEachGesture
            edit.cursorPlaced()
            while (true) {
                val event = awaitPointerEvent()
                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                c.consume()
                if (!c.pressed) break
                val now = scale()
                if (now > 0f) edit.dragTo(pageId, c.position.x / now, c.position.y / now)
            }
        }
    }

/** A handle's radius (the designer: the size of the handle in a picture of it). */
private val HANDLE_RADIUS = 11.dp

/** How long the cursor's own handle stays after a tap, as Android's does. */
private const val HANDLE_MS = 4000L

/** The cursor's color: bright violet, as on sheet 25. */
private const val CURSOR_COLOR = 0xFF7319FF.toInt()

/** How long the cursor bar stays on, and off, as it blinks. */
private const val CURSOR_BLINK_MS = 500L

/** The color behind selected words: bright violet, see-through. */
private const val SELECTION_COLOR = 0x557319FF

/** What the hidden typing box remembers between updates. */
private class BoxState {
    /** The block the box holds the words of now; null when no typing is under way. */
    var a: TypeEdit.Active? = null

    /** True while the box's words are set from the page, so the change is not taken as typing. */
    var muted = false
    var reload = 0
    var jump: TypeEdit.Jump? = null

    /** True while the box's words are being changed by typing. */
    var changing = false

    /** Where typing left the cursor; -1 when it was moved since. */
    var expect = -1

    /** The last change as the box reported it: where, how many characters went, how many came. */
    var start = 0
    var removed = 0
    var added = 0

    /** The on-screen keyboard waiting to come up once a physical keyboard has been gone long enough. */
    var wake: Runnable? = null
}

/** How long a physical keyboard must be gone before the on-screen keyboard comes up (the designer). */
private const val KEYBOARD_WAIT_MS = 5000L

/**
 * Watches for a physical keyboard (the designer): while one is connected the
 * on-screen keyboard is never asked for, and after it cuts off the on-screen keyboard waits
 * [KEYBOARD_WAIT_MS], so a short dropout shows nothing. Kept for the whole app, not the note
 * screen, so the wait holds even if Android makes the screen again when the keyboard goes.
 */
private object KeyboardWatch {
    private var started = false
    private var had = false

    /** When the physical keyboard went, in uptime milliseconds; 0 when none went. */
    var goneAt = 0L
        private set

    /** Told when a physical keyboard comes or goes. */
    var onChange: (() -> Unit)? = null

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        had = present(app)
        val manager = app.getSystemService(InputManager::class.java) ?: return
        manager.registerInputDeviceListener(
            object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(deviceId: Int) = check(app)
                override fun onInputDeviceRemoved(deviceId: Int) = check(app)
                override fun onInputDeviceChanged(deviceId: Int) = check(app)
            },
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
    }

    private fun check(app: Context) {
        val now = present(app)
        if (now == had) return
        had = now
        goneAt = if (now) 0L else SystemClock.uptimeMillis()
        onChange?.invoke()
    }

    /**
     * True while a physical keyboard is connected: an outside device with a full letter
     * keyboard. A mouse that calls itself a keyboard is left out by its name.
     */
    fun present(context: Context): Boolean {
        val manager = context.getSystemService(InputManager::class.java) ?: return false
        for (id in manager.inputDeviceIds) {
            val device = manager.getInputDevice(id) ?: continue
            if (device.isVirtual || !device.isExternal) continue
            if (device.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) continue
            if ((device.sources and InputDevice.SOURCE_KEYBOARD) != InputDevice.SOURCE_KEYBOARD) continue
            if (device.name.contains("mouse", ignoreCase = true)) continue
            return true
        }
        return false
    }
}

/** Android's text box, telling when its cursor or selection moves. */
private class TypingEditText(context: Context) : EditText(context) {
    var onSelection: ((Int, Int) -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelection?.invoke(selStart, selEnd)
    }

    // The designer, Build 193 crash: Android's text box asks for the next view to focus (for
    // the keyboard's Next and Previous keys), and that search went into the page list in the
    // middle of laying it out. The box has nothing to move the focus to, so it never asks.
    override fun focusSearch(direction: Int): View? = null

    /** Ctrl and a key ([TypeEdit.shortcut]); true when it was one of the app's shortcuts. */
    var onShortcut: ((Int) -> Boolean)? = null

    /** The Up key (true) or the Down key, with Shift or not ([TypeEdit.lineMove]). */
    var onLine: ((Boolean, Boolean) -> Boolean)? = null

    // A plugged in keyboard's Ctrl keys come here first.
    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isCtrlPressed && !event.isAltPressed && event.repeatCount == 0 && onShortcut?.invoke(keyCode) == true) return true
        return super.onKeyShortcut(keyCode, event)
    }

    /** Backspace with the cursor at the very start; true when it was taken care of ([TypeEdit.backAtStart]). */
    var onBackAtStart: (() -> Boolean)? = null

    private fun atStart(): Boolean = selectionStart == 0 && selectionEnd == 0

    // Backspace at the start does nothing in Android's text box; here it goes on up into the
    // page before (the designer). The keyboard sends it either as "delete before the cursor"
    // or as the Delete key.
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && atStart() && onBackAtStart?.invoke() == true) return true
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && atStart() && onBackAtStart?.invoke() == true) return true
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_DEL && atStart()) {
                    if (event.action == KeyEvent.ACTION_DOWN && onBackAtStart?.invoke() == true) return true
                    if (event.action == KeyEvent.ACTION_UP) return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    // A keyboard plugged in sends Delete straight to the box. Its Ctrl keys and its Up and Down
    // keys are taken here too ([onShortcut], [onLine]).
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DEL && atStart() && onBackAtStart?.invoke() == true) return true
        if (event != null) {
            if (event.isCtrlPressed && !event.isAltPressed && event.repeatCount == 0 && onShortcut?.invoke(keyCode) == true) return true
            val arrow = keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
            if (arrow && !event.isCtrlPressed && !event.isAltPressed &&
                onLine?.invoke(keyCode == KeyEvent.KEYCODE_DPAD_UP, event.isShiftPressed) == true
            ) {
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // The box is never seen and never touched: the page takes every touch.
    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
}

/**
 * The one box typed into (the designer). It is Android's own text editor, so the keyboard, its
 * word suggestions, a plugged in keyboard and Cut, Copy, Paste by keys work as in any app, but
 * it is never seen: it sits still in a corner of the note screen for as long as the note is
 * open, outside the pages, and only holds the words of the block being typed into. The words,
 * the cursor and the selection are drawn on the page by [TypingField]. Because it is never
 * taken off the screen and typing never moves to another box, nothing is handed from box to
 * box any more (the crashes of Builds 191 to 194 and the white flash came from that).
 */
private object TypingBox {

    fun make(context: Context, edit: TypeEdit): EditText {
        val e = TypingEditText(context)
        val state = BoxState()
        e.tag = state
        // A physical keyboard coming or going: the on-screen keyboard follows.
        KeyboardWatch.start(context)
        KeyboardWatch.onChange = { show(edit) }
        e.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        e.background = null
        e.setPadding(0, 0, 0, 0)
        e.minimumHeight = 0
        e.minimumWidth = 0
        e.minHeight = 0
        e.minWidth = 0
        e.includeFontPadding = false
        e.gravity = Gravity.TOP or Gravity.START
        e.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        e.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        // One line for each paragraph, however long: the box's own lines are never looked at.
        e.setHorizontallyScrolling(true)
        e.isVerticalScrollBarEnabled = false
        e.isHorizontalScrollBarEnabled = false
        e.overScrollMode = View.OVER_SCROLL_NEVER
        e.isSaveEnabled = false
        // The app never makes a sound or vibrates (the designer).
        e.isHapticFeedbackEnabled = false
        e.isSoundEffectsEnabled = false
        // The pen with the Keyboard tool moves the cursor; it never writes into the box (item 69).
        e.isAutoHandwritingEnabled = false
        // Nothing of the box itself is ever shown: no letters, no cursor, no handles, no menu.
        e.setTextColor(android.graphics.Color.TRANSPARENT)
        e.highlightColor = android.graphics.Color.TRANSPARENT
        e.isCursorVisible = false
        e.isLongClickable = false
        e.onBackAtStart = {
            val a = state.a
            a != null && edit.backAtStart(a)
        }
        e.onShortcut = { key -> edit.shortcut(key) }
        e.onLine = { up, shift -> edit.lineMove(up, shift) }
        // The cursor moved by a tap or a drag, not by typing: marks picked for the next letters end.
        e.onSelection = { from, to ->
            val a = state.a
            if (!state.muted && a != null) {
                val typed = state.changing || (from == to && from == state.expect)
                if (!typed) state.expect = -1
                edit.selected(a, from, to, byUser = !typed)
            }
        }
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!state.muted) state.changing = true
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                state.start = start
                state.removed = before
                state.added = count
            }

            override fun afterTextChanged(s: Editable?) {
                if (state.muted || s == null) return
                val a = state.a
                if (a == null) {
                    state.changing = false
                    return
                }
                edit.onText(a, s.toString(), e.selectionStart, state.start, state.removed, state.added)
                state.expect = e.selectionEnd
                state.changing = false
                edit.selected(a, e.selectionStart, e.selectionEnd, byUser = false)
            }
        })
        // Tab types a Tab; it never moves to another control.
        e.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_TAB && event.hasNoModifiers()) {
                if (event.action == KeyEvent.ACTION_DOWN && state.a != null) {
                    val from = max(0, min(e.selectionStart, e.selectionEnd))
                    val to = max(0, max(e.selectionStart, e.selectionEnd))
                    e.text.replace(from, to, "\t")
                }
                true
            } else {
                false
            }
        }
        return e
    }

    /**
     * Brings the box in line with the block typed into now: when that is another block than the
     * box holds (typing started, ended, or went on to another page), the box takes its words
     * and its cursor. The focus and the keyboard follow a moment later, outside whatever is
     * going on (never while the screen is being rebuilt).
     */
    fun aim(edit: TypeEdit) {
        val e = edit.box ?: return
        val state = e.tag as? BoxState ?: return
        val a = edit.active
        if (state.a === a) return
        // In the middle of a text change: once it is over.
        if (state.changing) {
            e.post { aim(edit) }
            return
        }
        state.a = a
        state.muted = true
        e.setText(a?.text ?: "")
        if (a != null) {
            val from = a.selStart.coerceIn(0, e.length())
            val to = a.selEnd.coerceIn(0, e.length())
            e.setSelection(from, to)
        }
        state.muted = false
        state.reload = a?.reload ?: 0
        state.jump = null
        state.expect = -1
        show(edit)
    }

    /** The keyboard comes up for the typing under way, or goes when there is none. */
    fun show(edit: TypeEdit) {
        val e = edit.box ?: return
        e.post {
            val keyboard = e.context.getSystemService(InputMethodManager::class.java)
            val state = e.tag as? BoxState
            state?.wake?.let { e.removeCallbacks(it) }
            state?.wake = null
            if (edit.active != null) {
                if (!e.hasFocus()) e.requestFocus()
                // The on-screen keyboard (the designer): never with the keyboard button off,
                // never while a physical keyboard is connected, and only 5 seconds after one
                // cut off, so a short dropout shows nothing.
                val wait = KeyboardWatch.goneAt + KEYBOARD_WAIT_MS - SystemClock.uptimeMillis()
                when {
                    edit.keyboardOff || KeyboardWatch.present(e.context) ->
                        keyboard?.hideSoftInputFromWindow(e.windowToken, 0)
                    KeyboardWatch.goneAt != 0L && wait > 0L -> {
                        val later = Runnable { show(edit) }
                        state?.wake = later
                        e.postDelayed(later, wait)
                    }
                    else -> keyboard?.showSoftInput(e, 0)
                }
            } else {
                keyboard?.hideSoftInputFromWindow(e.windowToken, 0)
                if (e.hasFocus()) e.clearFocus()
            }
        }
    }

    /**
     * Brings the box in line with what its block asks for: words changed from outside the box
     * ([reload]: Undo and Redo, lines that left for the next page or came up from it, empty
     * lines a tap added) and a place the cursor is sent to ([jump]).
     */
    fun fit(e: EditText, edit: TypeEdit) {
        // Read first, so the box always follows them, even when it returns early below.
        @Suppress("UNUSED_VARIABLE")
        val seen = edit.active?.let { it.reload to it.jump }
        aim(edit)
        val state = e.tag as? BoxState ?: return
        val a = state.a ?: return
        if (a !== edit.active || state.changing) return
        val rich = a.rich
        val reload = a.reload
        val jump = a.jump
        if (state.reload != reload) {
            state.reload = reload
            val keep = a.keepCursor
            a.keepCursor = false
            if (!rich.text.contentEquals(e.text)) {
                state.muted = true
                if (keep) {
                    // Lines left for the next page or came up from it: only the part that
                    // changed is swapped, so the cursor and the keyboard's word stay as they are.
                    val had = e.text
                    val now = rich.text
                    val both = min(had.length, now.length)
                    var pre = 0
                    while (pre < both && had[pre] == now[pre]) pre++
                    var post = 0
                    while (post < both - pre && had[had.length - 1 - post] == now[now.length - 1 - post]) post++
                    had.replace(pre, had.length - post, now, pre, now.length - post)
                } else {
                    e.setText(rich.text)
                    e.setSelection(e.length())
                }
                state.muted = false
                state.expect = -1
                // (Empty lines a tap added keep the marks picked for the next letters.)
                edit.selected(a, e.selectionStart, e.selectionEnd, byUser = !keep && a.pad == 0)
            }
        }
        if (jump != null && state.jump !== jump) {
            state.jump = jump
            e.setSelection(jump.at.coerceIn(0, e.length()), jump.to.coerceIn(0, e.length()))
        }
    }

    /** The note screen goes: the keyboard goes with it. */
    fun release(e: EditText, edit: TypeEdit) {
        if (edit.box === e) edit.box = null
        (e.tag as? BoxState)?.let { state ->
            state.wake?.let { e.removeCallbacks(it) }
            state.wake = null
        }
        KeyboardWatch.onChange = null
        val keyboard = e.context.getSystemService(InputMethodManager::class.java)
        keyboard?.hideSoftInputFromWindow(e.windowToken, 0)
    }
}

/**
 * The one hidden box the keyboard types into, for the whole note (the designer). It goes on the
 * note screen once, outside the pages, and is never seen or touched. See [TypingBox].
 */
@Composable
fun TypingReceiver(edit: TypeEdit) {
    val a = edit.active
    // Undo and Redo change the pages under the typing.
    if (a != null) {
        val versions = a.segs.map { InkPages.version(edit.session.inkKey, it.pageId) }
        LaunchedEffect(a, versions) { edit.sync() }
    }
    AndroidView(
        factory = { context -> TypingBox.make(context, edit).also { edit.box = it } },
        modifier = Modifier.requiredSize(1.dp).alpha(0f),
        onRelease = { view -> TypingBox.release(view, edit) },
        // Runs again whenever what it reads changes: the block typed into, its words set from
        // outside the box, and where its cursor is sent.
        update = { view -> TypingBox.fit(view, edit) },
    )
}

/**
 * The block being typed into, on one of its pages (item 69; the designer, step 2): this page's
 * stretch of its words as typed now, the selected words on it, and the cursor when it is on
 * this page, all drawn here on the words' own layout, exactly as the page draws them, so nothing
 * moves when typing ends. There is no box on the page: the keyboard types into the one hidden
 * box of the note screen ([TypingReceiver]). [widthPx] is the page's width on the screen. Goes
 * inside the page's box.
 */
@Composable
fun TypingField(edit: TypeEdit, page: NoteSession.PageInfo, widthPx: Int) {
    val a = edit.active ?: return
    val index = a.segs.indexOfFirst { it.pageId == page.id }
    if (index < 0) return
    val seg = a.segs[index]
    val piece = a.pieces.getOrNull(index) ?: return
    val on = seg.on
    val frame = a.free ?: TypedText.marginFrame(on)
    // Pixels to the point of the page as it is shown.
    val pageScale = widthPx / page.look.width
    // Read so the words take an added font the moment it is ready.
    val fonts = TypedFonts.loaded.intValue
    val rich = piece.rich
    val live = remember(a, seg, piece, fonts) {
        if (rich.text.isEmpty()) null else TypedText.item(seg.itemId, a.free, rich, piece.flows, piece.mid)
    }
    val heightPt = max(live?.let { TypedText.height(it, on) } ?: 0f, TypedText.lineHeight(rich.end, on.setup))
    // The view is brought back to the cursor when typing goes on while its page is off the screen.
    DisposableEffect(a, page.id) {
        a.onScreen.add(page.id)
        onDispose { a.onScreen.remove(page.id) }
    }
    // The words sit on whole pixels; they are drawn at their exact spot.
    val left = frame.x * pageScale
    val top = frame.y * pageScale
    val leftPx = left.roundToInt()
    val topPx = top.roundToInt()
    val boxWidth = max(1, (frame.w * pageScale).roundToInt())
    val boxHeight = max(1, (heightPt * pageScale).roundToInt())
    val cursorPx = with(LocalDensity.current) { 2.dp.roundToPx() }
    val length = rich.text.length
    val selFrom = min(a.selStart, a.selEnd)
    val selTo = max(a.selStart, a.selEnd)
    // The selected words that are on this page, in this page's own words.
    val localFrom = (max(selFrom, piece.start) - piece.start).coerceIn(0, length)
    val localTo = (min(selTo, piece.end) - piece.start).coerceIn(0, length)
    val selected = selFrom != selTo && localFrom < localTo
    // The cursor is on this page when its place is in this page's words.
    val cursorHere = edit.pieceAt(a, a.selEnd) == index
    val localCursor = (a.selEnd - piece.start).coerceIn(0, length)
    // The cursor bar (the designer): in bright violet, blinking like a text editor's, and shown
    // again at once when it moves or the words change. Not shown while words are selected.
    var blinkOn by remember(a) { mutableStateOf(true) }
    LaunchedEffect(a, selFrom, selTo, rich) {
        blinkOn = true
        while (true) {
            delay(CURSOR_BLINK_MS)
            blinkOn = !blinkOn
        }
    }
    val barPx = cursorPx.toFloat()
    // The view follows the cursor (the designer): checked when the cursor moves or the words
    // change, also from one page to the next. A scroll by hand is left alone until then.
    val follow = remember(a, page.id) { BringIntoViewRequester() }
    val density = LocalDensity.current
    val keyboardPx = WindowInsets.ime.getBottom(density)
    val roomPx = with(density) { 24.dp.toPx() }
    // Horizontal (item 93; the designer): the pages do not scroll up and down there, so they are
    // lifted instead ([PageAxis.lift]) until the cursor shows above the keyboard.
    val boxCoords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val rootH = androidx.compose.ui.platform.LocalView.current.rootView.height
    LaunchedEffect(a, cursorHere, localCursor, a.lineHold, rich, keyboardPx, pageScale) {
        if (!cursorHere) return@LaunchedEffect
        val bar = (if (live != null) edit.caretBar(a, live, localCursor, on) else TypedText.emptyBar(rich.end, rich.paras.firstOrNull()?.align, frame.w, ((rich.paras.firstOrNull()?.indent ?: 0) + (if (rich.paras.firstOrNull()?.list.let { it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.BULLET || it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.NUMBER || it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.CHECKBOX }) 0.5f else 0f)) * on.setup.tab))
            ?: return@LaunchedEffect
        // On the page's own box, which starts at the page's corner.
        val x = left + bar[0] * pageScale
        val y0 = top + bar[1] * pageScale
        val y1 = top + bar[2] * pageScale
        if (PageAxis.horizontal) {
            // Not during the flip to another page: that slide brings the page on by itself.
            if (!PageAxis.flipping) {
                try {
                    follow.bringIntoView(Rect(x, y0 - roomPx, x + barPx, y1 + roomPx))
                } catch (_: RuntimeException) {
                }
            }
            val c = boxCoords[0]
            if (c != null && c.isAttached) {
                // The view follows the cursor up and down too (the designer): zoomed in, the
                // pages are moved by the zoom's own pan first; the lift is only for the keyboard.
                var floor = (rootH - keyboardPx).toFloat()
                if (PageAxis.areaBottom > 0f) floor = min(floor, PageAxis.areaBottom)
                val bottom = c.localToRoot(Offset(x, y1 + roomPx)).y
                var over = bottom - floor
                if (over > 0f) {
                    over += PageAxis.pan?.invoke(-over) ?: 0f
                    if (over > 0f && keyboardPx > 0) PageAxis.lift += over
                }
                val topOnScreen = c.localToRoot(Offset(x, y0 - roomPx)).y
                var under = PageAxis.areaTop - topOnScreen
                if (under > 0f && bottom + under <= floor) {
                    if (PageAxis.lift > 0f) {
                        val use = min(PageAxis.lift, under)
                        PageAxis.lift -= use
                        under -= use
                    }
                    if (under > 0f) PageAxis.pan?.invoke(under)
                }
            }
            return@LaunchedEffect
        }
        // Vertical (the designer): the view stays where it is while the cursor's line shows, with
        // a line's room above and below it, whatever key was pressed. Only when the line would
        // leave the pages' area (the keyboard counted once: the area ends at its top) does the
        // view move, and then so that the line sits in the middle of the area.
        androidx.compose.runtime.withFrameNanos { }
        val c = boxCoords[0]
        if (c == null || !c.isAttached) {
            try {
                follow.bringIntoView(Rect(x, y0 - roomPx, x + barPx, y1 + roomPx))
            } catch (_: RuntimeException) {
            }
            return@LaunchedEffect
        }
        val topOnScreen = c.localToRoot(Offset(x, y0)).y
        val bottomOnScreen = c.localToRoot(Offset(x, y1)).y
        // How many screen pixels one of the box's own pixels is (the zoom).
        val unit = (c.localToRoot(Offset(x, y0 + 1f)).y - topOnScreen).coerceAtLeast(0.01f)
        val ceiling = PageAxis.areaTop
        var floor = (rootH - keyboardPx).toFloat()
        if (PageAxis.areaBottom > 0f) floor = min(floor, PageAxis.areaBottom)
        val line = bottomOnScreen - topOnScreen
        if (topOnScreen - line >= ceiling && bottomOnScreen + line <= floor) return@LaunchedEffect
        val half = max(1f, (floor - ceiling) / 2f / unit - 1f)
        // Any part of the area that is behind the keyboard is below the middle.
        val behind = (max(PageAxis.areaBottom, floor) - floor) / unit
        val mid = (y0 + y1) / 2f
        try {
            follow.bringIntoView(Rect(x, mid - half, x + barPx, mid + half + behind))
        } catch (_: RuntimeException) {
        }
    }
    val selectionPaint = remember { Paint().apply { color = SELECTION_COLOR } }
    // The cursor's own handle goes four seconds after it was last shown or moved.
    LaunchedEffect(a, edit.handleTick) {
        delay(HANDLE_MS)
        edit.cursorHandleOff()
    }
    val handlePx = with(density) { HANDLE_RADIUS.toPx() }
    Box(
        modifier = Modifier
            .bringIntoViewRequester(follow)
            .onGloballyPositioned { boxCoords[0] = it }
            .layout { measurable, _ ->
                val placeable = measurable.measure(Constraints.fixed(boxWidth, boxHeight))
                layout(max(0, leftPx + placeable.width), max(0, topPx + placeable.height)) {
                    placeable.place(leftPx, topPx)
                }
            }
            .drawBehind {
                val item = live
                if (item != null) {
                    drawIntoCanvas {
                        val canvas = it.nativeCanvas
                        val save = canvas.save()
                        canvas.translate(left - leftPx, top - topPx)
                        canvas.scale(pageScale / TypedText.K, pageScale / TypedText.K)
                        // The selected words' violet goes under the letters.
                        if (selected) {
                            TypedText.selection(item, localFrom, localTo, on)?.let { path ->
                                canvas.drawPath(path, selectionPaint)
                            }
                        }
                        TypedText.drawBlock(canvas, item, on)
                        canvas.restoreToCount(save)
                    }
                }
                if (blinkOn && cursorHere && selFrom == selTo) {
                    val bar = if (item != null) {
                        edit.caretBar(a, item, localCursor, on)
                    } else {
                        TypedText.emptyBar(rich.end, rich.paras.firstOrNull()?.align, frame.w, ((rich.paras.firstOrNull()?.indent ?: 0) + (if (rich.paras.firstOrNull()?.list.let { it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.BULLET || it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.NUMBER || it == com.atlvscw.slivernotes.proto.Paragraph.ListKind.CHECKBOX }) 0.5f else 0f)) * on.setup.tab)
                    }
                    if (bar != null) {
                        val x = left - leftPx + bar[0] * pageScale
                        drawRect(
                            color = Color(CURSOR_COLOR),
                            topLeft = Offset(x, top - topPx + bar[1] * pageScale),
                            size = Size(barPx, (bar[2] - bar[1]) * pageScale),
                        )
                    }
                }
                // The handles (the designer), in Sliver purple, hanging under the line: one at
                // each end of the selected words, or the cursor's own. Never for the mouse.
                for (spot in edit.handleSpots(page.id)) {
                    val hx = spot.x * pageScale - leftPx
                    val hy = spot.bottom * pageScale - topPx
                    val r = handlePx
                    when (spot.kind) {
                        TypeEdit.HandleSpot.START -> {
                            drawCircle(SliverColors.SliverPurple, r, Offset(hx - r, hy + r))
                            drawRect(SliverColors.SliverPurple, Offset(hx - r, hy), Size(r, r))
                        }
                        TypeEdit.HandleSpot.END -> {
                            drawCircle(SliverColors.SliverPurple, r, Offset(hx + r, hy + r))
                            drawRect(SliverColors.SliverPurple, Offset(hx, hy), Size(r, r))
                        }
                        else -> {
                            // A drop: its point at the foot of the cursor bar.
                            val cx = hx + barPx / 2f
                            val cy = hy + r * 1.414f
                            val point = androidx.compose.ui.graphics.Path().apply {
                                moveTo(cx, hy)
                                lineTo(cx - r * 0.707f, cy - r * 0.707f)
                                lineTo(cx + r * 0.707f, cy - r * 0.707f)
                                close()
                            }
                            drawPath(point, SliverColors.SliverPurple)
                            drawCircle(SliverColors.SliverPurple, r, Offset(cx, cy))
                        }
                    }
                }
            },
    )
}
