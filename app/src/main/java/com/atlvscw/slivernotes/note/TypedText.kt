package com.atlvscw.slivernotes.note

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.Spannable
import android.text.style.AlignmentSpan
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ScaleXSpan
import android.text.style.TabStopSpan
import android.text.style.UpdateLayout
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Paragraph
import com.atlvscw.slivernotes.proto.Rect
import com.atlvscw.slivernotes.proto.Run
import com.atlvscw.slivernotes.proto.TextBlock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The fonts typed text is drawn in (master items 70 and 86; Appendix B section 5, Run.font). A
 * built-in font's name ("Default", "Serif", "Mono") or "asset:<sha256>" for an added font. Added
 * fonts are read from their file once and kept; until one is read, its text shows in the app's
 * own font.
 */
object TypedFonts {
    private const val ASSET = "asset:"

    private val faces = ConcurrentHashMap<String, Typeface>()

    /** Goes up each time an added font is ready, so pages with typed text are drawn again. */
    val loaded = mutableIntStateOf(0)

    /** The same count for code off the screen: a kept text layout made before it is made again. */
    @Volatile
    var generation = 0
        private set

    fun face(id: String): Typeface = when (id) {
        "", "Default" -> Typeface.DEFAULT
        "Serif" -> Typeface.SERIF
        "Mono" -> Typeface.MONOSPACE
        else -> faces[id] ?: Typeface.DEFAULT
    }

    /** The added fonts [items]' typed text uses that are not read yet. */
    private fun missing(items: List<Item>): Set<String> {
        var out: HashSet<String>? = null
        for (item in items) {
            if (item.kindCase != Item.KindCase.TEXT) continue
            for (p in item.text.paragraphsList) for (r in p.runsList) {
                val id = r.font
                if (id.startsWith(ASSET) && !faces.containsKey(id)) {
                    if (out == null) out = HashSet()
                    out.add(id)
                }
            }
        }
        return out ?: emptySet()
    }

    /**
     * Makes the added fonts of [items]' typed text ready to draw. [file] finds a font's file by
     * its ID (the note's own copy first, then the app's). A font that cannot be found or read
     * stays the app's own font.
     */
    suspend fun ready(items: List<Item>, file: suspend (String) -> File?) {
        val need = missing(items)
        if (need.isEmpty()) return
        var any = false
        for (id in need) {
            var f: File? = null
            try {
                f = file(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            if (f == null) continue
            val source: File = f
            val face = withContext(Dispatchers.IO) {
                try {
                    Typeface.createFromFile(source)
                } catch (e: RuntimeException) {
                    Log.w("SliverNotes", "A font could not be read", e)
                    null
                }
            } ?: continue
            faces[id] = face
            any = true
        }
        if (any) {
            generation++
            loaded.intValue++
        }
    }

    /**
     * The same as [ready] for code that cannot wait (the home tiles, read on their own thread):
     * the fonts are read right here. Never call it on the main thread.
     */
    fun readyNow(items: List<Item>, file: (String) -> File?) {
        val need = missing(items)
        if (need.isEmpty()) return
        var any = false
        for (id in need) {
            val f = file(id) ?: continue
            val face = try {
                Typeface.createFromFile(f)
            } catch (e: RuntimeException) {
                Log.w("SliverNotes", "A font could not be read", e)
                continue
            }
            faces[id] = face
            any = true
        }
        if (any) {
            generation++
            loaded.intValue++
        }
    }

    /** Makes one added font ready (the font typing is about to start in). */
    suspend fun readyOne(id: String, file: suspend (String) -> File?) {
        if (!id.startsWith(ASSET) || faces.containsKey(id)) return
        val run = Run.newBuilder().setFont(id).build()
        val item = Item.newBuilder()
            .setText(TextBlock.newBuilder().addParagraphs(Paragraph.newBuilder().addRuns(run)))
            .build()
        ready(listOf(item), file)
    }
}

/**
 * Typed text on a page (master item 69; Appendix B section 5, TextBlock). A block starts where
 * the page was tapped and is as wide as the room to the right margin; there is no visible box.
 *
 * One drawing for the open note, the page panel, the home tile, Save as and the widget. The text
 * is always laid out at the same size ([K] pixels to the point) and then shown bigger or smaller,
 * so its lines break at the same words at every zoom and in every export. The box typed into on
 * the note screen lays its text out the same way (ui/TypeEdit.kt).
 */
object TypedText {
    /** Pixels to the point the text is laid out at. */
    const val K = 4f

    /**
     * The page a block is on, for laying it out: the page's size in points and the note's page
     * setup (the designer: the margins, how far Tab goes, the line
     * spacing).
     */
    class On(val pageW: Float, val pageH: Float, val setup: PageSetup = PageSetup.DEFAULT)

    /** A block's place on its page, in points. Its height is its text's own. */
    class Frame(val x: Float, val y: Float, val w: Float)

    /**
     * Where typed text sits on a page that follows the margins: from the left margin to the
     * right one, starting at the top margin. A page too small for its margins is used edge to edge.
     */
    fun marginFrame(on: On): Frame {
        val s = on.setup
        val fits = on.pageW - s.left - s.right >= MIN_WIDTH
        val x = if (fits) s.left else 0f
        val w = if (fits) on.pageW - s.left - s.right else max(MIN_WIDTH, on.pageW)
        val y = min(s.top, max(0f, on.pageH - 24f))
        return Frame(x, y, w)
    }

    /**
     * True for a block that follows the note's margins: its saved frame has no width (a frame
     * with a width is a block typed at a free spot in Builds 184 to 186, which stays where it
     * is). Build 187 saved margin blocks with the 1 inch frame spelled out; those follow too.
     */
    fun followsMargins(item: Item, on: On): Boolean {
        val f = item.text.frame
        if (f.w <= 0f) return true
        return abs(f.x - 72f) < 0.01f && abs(f.y - 72f) < 0.01f && abs(f.w - (on.pageW - 144f)) < 0.01f
    }

    /** Where [item]'s block is on its page now. */
    fun frameOf(item: Item, on: On): Frame {
        if (followsMargins(item, on)) return marginFrame(on)
        val f = item.text.frame
        return Frame(f.x, f.y, f.w)
    }

    /** A block is never narrower than this, in points, however near the right edge it was tapped. */
    const val MIN_WIDTH = 72f

    const val DEFAULT_FONT = "Default"
    const val DEFAULT_SIZE = 12f
    const val BLACK = 0xFF000000.toInt()

    /**
     * How letters look: a font ID, a size in points, #AARRGGBB, and bold, italic, underline and
     * strikethrough (master item 70).
     */
    data class Style(
        val font: String,
        val size: Float,
        val color: Int,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
    )

    /**
     * A block's words with every letter's own look, the way the typing box works on them.
     * [text] has one line for each paragraph. [looks] has one look for each
     * character of [text], the line breaks too, and one more at the end: the look of the place
     * after the last letter, which an empty last line is as tall as. [paras] has each
     * paragraph's own settings (its runs taken out), one for each line of [text].
     */
    data class Rich(val text: String, val looks: List<Style>, val paras: List<Paragraph>) {
        /** The look at the end of the words. */
        val end: Style get() = looks[text.length]
    }

    /** No words yet, to be typed in [look]. */
    fun blank(look: Style): Rich = Rich("", listOf(look), listOf(Paragraph.getDefaultInstance()))

    /** The block's words and looks. */
    fun rich(block: TextBlock): Rich {
        val list = block.paragraphsList
        var last = styleOf(null as Run?)
        if (list.isEmpty()) return blank(last)
        val sb = StringBuilder()
        val looks = ArrayList<Style>()
        val paras = ArrayList<Paragraph>(list.size)
        for ((i, p) in list.withIndex()) {
            for (r in p.runsList) {
                val look = styleOf(r)
                last = look
                // A line break never sits inside a run; one that does is shown as a space.
                val words = if (r.text.indexOf('\n') >= 0) r.text.replace('\n', ' ') else r.text
                for (k in words.indices) looks.add(look)
                sb.append(words)
            }
            // The line break after the paragraph, or the end of the words: its last run's look.
            looks.add(last)
            if (i < list.size - 1) sb.append('\n')
            paras.add(if (p.runsCount == 0) p else p.toBuilder().clearRuns().build())
        }
        return Rich(sb.toString(), looks, paras)
    }

    /** The paragraph (line of [text]) the place [at] is in. */
    fun lineOf(text: String, at: Int): Int {
        var n = 0
        for (i in 0 until min(at, text.length)) if (text[i] == '\n') n++
        return n
    }

    /**
     * [rich] after its words changed to [now]: [removed] characters at [start] gave way to
     * [added] new ones (what Android's text box reports). Letters that stayed keep their looks,
     * also inside the changed stretch (the keyboard often puts a whole word back to change one
     * letter). New letters take [look], asked with the place of the first new letter. A new
     * paragraph takes the settings of the one it was split from.
     */
    fun edited(rich: Rich, now: String, start: Int, removed: Int, added: Int, look: (Int) -> Style): Rich {
        val old = rich.text
        if (old == now) return rich
        var st = start
        var rem = removed
        var add = added
        // What was reported does not fit the words: the whole text is compared instead.
        if (st < 0 || rem < 0 || add < 0 || st + rem > old.length || st + add > now.length ||
            old.length - rem + add != now.length
        ) {
            st = 0
            rem = old.length
            add = now.length
        }
        val both = min(rem, add)
        var p = 0
        while (p < both && old[st + p] == now[st + p]) p++
        var s = 0
        while (s < both - p && old[st + rem - 1 - s] == now[st + add - 1 - s]) s++
        val from = st + p
        val oldTo = st + rem - s
        val newTo = st + add - s
        val looks = ArrayList<Style>(now.length + 1)
        for (i in 0 until from) looks.add(rich.looks[i])
        if (newTo > from) {
            val fresh = look(from)
            for (i in from until newTo) looks.add(fresh)
            for (i in oldTo..old.length) looks.add(rich.looks[i])
            // Letters added at the very end: the end takes their look.
            if (oldTo == old.length) looks[now.length] = fresh
        } else {
            for (i in oldTo..old.length) looks.add(rich.looks[i])
        }
        // Paragraphs before the change keep their settings, and so do those after it; one
        // made by the change takes the settings of the paragraph the change is in.
        val had = rich.paras
        val first = lineOf(old, from)
        var after = 0
        for (i in oldTo until old.length) if (old[i] == '\n') after++
        var count = 1
        for (c in now) if (c == '\n') count++
        val paras = ArrayList<Paragraph>(count)
        val none = Paragraph.getDefaultInstance()
        for (j in 0 until count) {
            val k = count - 1 - j
            paras.add(
                when {
                    j <= first -> had.getOrElse(j) { none }
                    k <= after -> had.getOrElse(had.size - 1 - k) { none }
                    else -> had.getOrElse(first) { none }
                },
            )
        }
        return Rich(now, looks, paras)
    }

    /** [rich] with the looks of the letters from [from] up to [to] changed by [change]. */
    fun restyled(rich: Rich, from: Int, to: Int, change: (Style) -> Style): Rich {
        val a = from.coerceIn(0, rich.text.length)
        val b = to.coerceIn(a, rich.text.length)
        if (a == b) return rich
        val looks = ArrayList(rich.looks)
        var was: Style? = null
        var made: Style? = null
        for (i in a until b) {
            val look = looks[i]
            if (look !== was) {
                was = look
                made = change(look)
            }
            looks[i] = made!!
        }
        // The selection reaches the end of the words: the end follows.
        if (b == rich.text.length) looks[b] = made!!
        return Rich(rich.text, looks, rich.paras)
    }

    /** [rich] with Hanging indent set to [on] for every paragraph from the one [from] is in to the one [to] is in. */
    fun hanging(rich: Rich, from: Int, to: Int, on: Boolean): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            if (p.hanging == on) continue
            paras[j] = p.toBuilder().setHanging(on).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /**
     * [rich] with Bullets put on every paragraph from the one [from] is in to the one [to] is
     * in, or taken off when all of them have it already (the designer; Paragraph.list).
     */
    fun bulleted(rich: Rich, from: Int, to: Int): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        var all = true
        for (j in first..last) if (rich.paras.getOrNull(j)?.list != Paragraph.ListKind.BULLET) all = false
        val kind = if (all) Paragraph.ListKind.NONE else Paragraph.ListKind.BULLET
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            if (p.list == kind) continue
            paras[j] = p.toBuilder().setList(kind).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /**
     * [rich] with Numbering put on every paragraph from the one [from] is in to the one [to] is
     * in, or taken off when all of them have it already (the designer; Paragraph.list NUMBER).
     */
    fun numbered(rich: Rich, from: Int, to: Int): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        var all = true
        for (j in first..last) if (rich.paras.getOrNull(j)?.list != Paragraph.ListKind.NUMBER) all = false
        val kind = if (all) Paragraph.ListKind.NONE else Paragraph.ListKind.NUMBER
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            if (p.list == kind) continue
            paras[j] = p.toBuilder().setList(kind).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /**
     * [rich] with Checklist put on every paragraph from the one [from] is in to the one [to] is
     * in, unticked, or taken off when all of them have it already (the designer; Paragraph.list
     * CHECKBOX and Paragraph.checked).
     */
    fun checklisted(rich: Rich, from: Int, to: Int): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        var all = true
        for (j in first..last) if (rich.paras.getOrNull(j)?.list != Paragraph.ListKind.CHECKBOX) all = false
        val kind = if (all) Paragraph.ListKind.NONE else Paragraph.ListKind.CHECKBOX
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            if (p.list == kind) continue
            paras[j] = p.toBuilder().setList(kind).setChecked(false).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /** [rich] with the tick of its paragraph number [para] turned over (Checklist, the designer). */
    fun ticked(rich: Rich, para: Int): Rich {
        val p = rich.paras.getOrNull(para) ?: return rich
        if (p.list != Paragraph.ListKind.CHECKBOX) return rich
        val paras = ArrayList(rich.paras)
        paras[para] = p.toBuilder().setChecked(!p.checked).build()
        return Rich(rich.text, rich.looks, paras)
    }

    /**
     * The paragraph of [item] whose checklist box a tap at ([x], [y]) in page points lands on,
     * counted in [item]'s own paragraphs; -1 when the tap is not on a box.
     */
    fun checkAt(item: Item, x: Float, y: Float, on: On): Int = try {
        val f = frameOf(item, on)
        val layout = layoutOf(item, on)
        val text = layout.text
        val py = ((y - f.y) * K).toInt()
        if (py < 0 || py > layout.height || text !is Spanned) {
            -1
        } else {
            val line = layout.getLineForVertical(py)
            val start = layout.getLineStart(line)
            val span = text.getSpans(start, min(text.length, start + 1), CheckSpan::class.java).firstOrNull()
            if (span == null || !span.dot || text.getSpanStart(span) != start) {
                -1
            } else {
                val para = lineOf(text.toString(), start)
                val level = item.text.paragraphsList.getOrNull(para)?.indent ?: 0
                val left = level * on.setup.tab * K
                val px = (x - f.x) * K
                // A little room on each side, for a finger.
                val slack = span.lead * 0.25f
                if (px >= left - slack && px <= left + span.lead + slack) para else -1
            }
        }
    } catch (e: RuntimeException) {
        -1
    }

    /** The most Tab stops a paragraph goes in (Indent, the designer). */
    const val MOST_INDENT = 8

    /**
     * [rich] with every paragraph from the one [from] is in to the one [to] is in moved [step]
     * Tab stops in (Indent, +1) or back out (Outdent, -1), never past the left margin and never
     * more than [MOST_INDENT] in (the designer; Appendix B Paragraph.indent).
     */
    fun indented(rich: Rich, from: Int, to: Int, step: Int): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            val now = (p.indent + step).coerceIn(0, MOST_INDENT)
            if (now == p.indent) continue
            paras[j] = p.toBuilder().setIndent(now).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /**
     * [rich] with every paragraph from the one [from] is in to the one [to] is in set to
     * [align] (Alignment, master item 70; Appendix B Paragraph.align). The designer.
     */
    fun aligned(rich: Rich, from: Int, to: Int, align: Paragraph.Align): Rich {
        val first = lineOf(rich.text, min(from, to))
        val last = lineOf(rich.text, max(from, to))
        val paras = ArrayList(rich.paras)
        var changed = false
        for (j in first..last) {
            val p = paras.getOrNull(j) ?: continue
            if (p.align == align) continue
            paras[j] = p.toBuilder().setAlign(align).build()
            changed = true
        }
        return if (changed) Rich(rich.text, rich.looks, paras) else rich
    }

    /** One paragraph's alignment as drawn: Left for anything not Center or Right. */
    class AlignSpan(align: Layout.Alignment) : AlignmentSpan.Standard(align)

    /** The font [look] is drawn in, bold and italic taken in. */
    fun faceOf(look: Style): Typeface {
        val base = TypedFonts.face(look.font)
        val want = (if (look.bold) Typeface.BOLD else 0) or (if (look.italic) Typeface.ITALIC else 0)
        return if (want == 0) base else Typeface.create(base, want)
    }

    /** Sets [paint] up for [look]'s font, bold and italic, the way Android's own style spans do. */
    private fun faceInto(paint: Paint, look: Style) {
        val want = (if (look.bold) Typeface.BOLD else 0) or (if (look.italic) Typeface.ITALIC else 0)
        val face = faceOf(look)
        // What the font does not have itself is made up: thicker strokes, slanted letters.
        val missing = want and face.style.inv()
        paint.isFakeBoldText = (missing and Typeface.BOLD) != 0
        paint.textSkewX = if ((missing and Typeface.ITALIC) != 0) -0.25f else 0f
        paint.typeface = face
    }

    /**
     * One stretch of letters in one look, on laid out text. [px] is the pixels to the point the
     * text is laid out at. [inked] is true for text that is drawn (the color, the underline and
     * the strikethrough go on too) and false for the typing box, whose letters stay see-through.
     */
    class LookSpan(val look: Style, val px: Float, val inked: Boolean) : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) = shape(paint)

        override fun updateDrawState(paint: TextPaint) {
            shape(paint)
            if (inked) {
                paint.color = look.color
                paint.isUnderlineText = look.underline
                paint.isStrikeThruText = look.strike
            }
        }

        private fun shape(paint: TextPaint) {
            faceInto(paint, look)
            paint.textSize = look.size * px
        }
    }

    /**
     * Hanging indent on one paragraph: its first line starts at the left
     * margin and its wrapped lines start [rest] pixels in. The typing box lays the paragraph out
     * again when this is put on or taken off.
     */
    class HangSpan(val rest: Int, val firstToo: Boolean = false) : LeadingMarginSpan, UpdateLayout {
        // [firstToo]: the paragraph goes on from the page before, so its first line here is
        // not its real first line and starts in like the others.
        override fun getLeadingMargin(first: Boolean): Int = if (first && !firstToo) 0 else rest

        override fun drawLeadingMargin(
            c: Canvas?, p: Paint?, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
        ) {
        }
    }

    /**
     * Indent on one paragraph (the designer): every line of it, the first and the wrapped ones,
     * starts [lead] pixels in. Its own span, apart from [HangSpan]; Android adds the two up, so a
     * hanging indent on an indented paragraph goes one Tab further in than its first line.
     */
    class IndentSpan(val lead: Int) : LeadingMarginSpan, UpdateLayout {
        override fun getLeadingMargin(first: Boolean): Int = lead

        override fun drawLeadingMargin(
            c: Canvas?, p: Paint?, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
        ) {
        }
    }

    /**
     * Bullets on one paragraph (the designer): its words start [lead] pixels further in (one
     * Tab), and a dot in the first letter's look and color is drawn in that space on its first
     * line, where the paragraph's letters would otherwise start. [dot] false: the paragraph goes
     * on from the page before, so this is not its real first line and no dot is drawn.
     */
    class BulletSpan(val lead: Int, val dot: Boolean) : LeadingMarginSpan, UpdateLayout {
        override fun getLeadingMargin(first: Boolean): Int = lead

        override fun drawLeadingMargin(
            c: Canvas?, p: Paint?, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
        ) {
            if (!first || !dot || c == null || text !is Spanned) return
            if (start != text.getSpanStart(this)) return
            val look = text.getSpans(start, min(text.length, start + 1), LookSpan::class.java).firstOrNull()
            val paint = if (look != null) TextPaint(paintFor(look.look)).also { it.textSize = look.look.size * look.px } else (p ?: return)
            c.drawText("\u2022", x.toFloat(), baseline.toFloat(), paint)
        }
    }

    /**
     * Numbering on one paragraph (the designer): as [BulletSpan], with [label] ("1.", "2.")
     * drawn in the first letter's look in place of the dot.
     */
    class NumberSpan(val lead: Int, val label: String, val dot: Boolean) : LeadingMarginSpan, UpdateLayout {
        override fun getLeadingMargin(first: Boolean): Int = lead

        override fun drawLeadingMargin(
            c: Canvas?, p: Paint?, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
        ) {
            if (!first || !dot || c == null || text !is Spanned) return
            if (start != text.getSpanStart(this)) return
            val look = text.getSpans(start, min(text.length, start + 1), LookSpan::class.java).firstOrNull()
            val paint = if (look != null) TextPaint(paintFor(look.look)).also { it.textSize = look.look.size * look.px } else (p ?: return)
            c.drawText(label, x.toFloat(), baseline.toFloat(), paint)
        }
    }

    /**
     * Checklist on one paragraph (the designer): as [BulletSpan], with a square box drawn in the
     * first letter's color in place of the dot, and a tick in it when [checked].
     */
    class CheckSpan(val lead: Int, val checked: Boolean, val dot: Boolean) : LeadingMarginSpan, UpdateLayout {
        override fun getLeadingMargin(first: Boolean): Int = lead

        override fun drawLeadingMargin(
            c: Canvas?, p: Paint?, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence?, start: Int, end: Int, first: Boolean, layout: Layout?,
        ) {
            if (!first || !dot || c == null || text !is Spanned) return
            if (start != text.getSpanStart(this)) return
            val look = text.getSpans(start, min(text.length, start + 1), LookSpan::class.java).firstOrNull()
            val base = if (look != null) TextPaint(paintFor(look.look)).also { it.textSize = look.look.size * look.px } else (p ?: return)
            val side = min(base.textSize * 0.7f, lead * 0.8f)
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = base.color
                style = Paint.Style.STROKE
                strokeWidth = max(1f, side * 0.1f)
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
            val l = x.toFloat()
            val b = baseline.toFloat()
            val t = b - side
            c.drawRect(l, t, l + side, b, line)
            if (checked) {
                val path = android.graphics.Path().apply {
                    moveTo(l + side * 0.2f, t + side * 0.52f)
                    lineTo(l + side * 0.42f, t + side * 0.75f)
                    lineTo(l + side * 0.82f, t + side * 0.25f)
                }
                c.drawPath(path, line)
            }
        }
    }

    /**
     * Puts [rich]'s looks and hanging indents on [text], which holds [rich]'s words: the same
     * for the drawn text and for the box typed into, each at its own [px] pixels to the point,
     * so both break their lines at the same words. [tabPx] is how far Tab goes, which is also
     * how far a hanging indent goes in. What is already on [text] and still right is left
     * alone; with [fresh] everything is put on again (a font became ready). [continued]: the
     * first paragraph goes on from the page before (a hanging indent then covers its first line).
     */
    fun dress(
        text: Spannable,
        rich: Rich,
        px: Float,
        inked: Boolean,
        tabPx: Float,
        fresh: Boolean = false,
        continued: Boolean = false,
    ) {
        val words = rich.text
        val length = min(words.length, text.length)
        // The stretches of letters that share one look.
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        var a = 0
        while (a < length) {
            val look = rich.looks[a]
            var b = a + 1
            while (b < length && rich.looks[b] == look) b++
            starts.add(a)
            ends.add(b)
            a = b
        }
        val kept = BooleanArray(starts.size)
        for (span in text.getSpans(0, text.length, LookSpan::class.java)) {
            var at = -1
            if (!fresh && span.px == px && span.inked == inked) {
                val s = text.getSpanStart(span)
                val e = text.getSpanEnd(span)
                at = starts.binarySearch(s)
                if (at >= 0 && (kept[at] || ends[at] != e || rich.looks[s] != span.look)) at = -1
            }
            if (at >= 0) kept[at] = true else text.removeSpan(span)
        }
        for (i in starts.indices) {
            if (kept[i]) continue
            text.setSpan(LookSpan(rich.looks[starts[i]], px, inked), starts[i], ends[i], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Hanging indents, one for each paragraph that has it and has any letters.
        val rest = max(0, tabPx.roundToInt())
        val hangStarts = ArrayList<Int>()
        val hangEnds = ArrayList<Int>()
        // True when the first paragraph hangs and goes on from the page before.
        val firstToo = continued && rich.paras.getOrNull(0)?.hanging == true
        var from = 0
        var line = 0
        while (from <= length) {
            val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
            val to = min(length, nl + 1)
            if (rest > 0 && to > from && rich.paras.getOrNull(line)?.hanging == true) {
                hangStarts.add(from)
                hangEnds.add(to)
            }
            if (nl >= length) break
            from = nl + 1
            line++
        }
        val hangKept = BooleanArray(hangStarts.size)
        for (span in text.getSpans(0, text.length, HangSpan::class.java)) {
            var at = -1
            if (span.rest == rest) {
                at = hangStarts.binarySearch(text.getSpanStart(span))
                if (at >= 0 && (hangKept[at] || hangEnds[at] != text.getSpanEnd(span))) at = -1
                if (at >= 0 && span.firstToo != (firstToo && hangStarts[at] == 0)) at = -1
            }
            if (at >= 0) hangKept[at] = true else text.removeSpan(span)
        }
        for (i in hangStarts.indices) {
            if (hangKept[i]) continue
            text.setSpan(
                HangSpan(rest, firstToo && hangStarts[i] == 0), hangStarts[i], hangEnds[i], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        // Indents (the designer), one span for each indented paragraph with any letters, put
        // on again each time.
        for (span in text.getSpans(0, text.length, IndentSpan::class.java)) text.removeSpan(span)
        if (rest > 0) {
            from = 0
            line = 0
            while (from <= length) {
                val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
                val to = min(length, nl + 1)
                val level = rich.paras.getOrNull(line)?.indent ?: 0
                if (to > from && level > 0) {
                    text.setSpan(IndentSpan(level * rest), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (nl >= length) break
                from = nl + 1
                line++
            }
        }
        // Bullets (the designer), one span for each bulleted paragraph with any letters, set
        // after the indents so its dot is drawn past the indent.
        for (span in text.getSpans(0, text.length, BulletSpan::class.java)) text.removeSpan(span)
        if (rest > 0) {
            from = 0
            line = 0
            while (from <= length) {
                val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
                val to = min(length, nl + 1)
                // Only a line with letters (the designer, Build 231: tapping below the words
                // added empty lines, and each drew a dot). Words half a Tab past the dot, like Word.
                val letters = to > from && !(to == from + 1 && words[from] == '\n')
                if (letters && rich.paras.getOrNull(line)?.list == Paragraph.ListKind.BULLET) {
                    text.setSpan(BulletSpan(max(1, rest / 2), !(continued && line == 0)), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (nl >= length) break
                from = nl + 1
                line++
            }
        }
        // Numbering (the designer): numbered paragraphs in a row at one indent count 1, 2, 3;
        // a deeper one starts its own count, which ends when the list comes back out; a line
        // that is not numbered ends every count. Empty lines get no number and do not count.
        for (span in text.getSpans(0, text.length, NumberSpan::class.java)) text.removeSpan(span)
        if (rest > 0) {
            val counts = IntArray(MOST_INDENT + 1)
            from = 0
            line = 0
            while (from <= length) {
                val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
                val to = min(length, nl + 1)
                val p = rich.paras.getOrNull(line)
                val letters = to > from && !(to == from + 1 && words[from] == '\n')
                if (letters) {
                    if (p?.list == Paragraph.ListKind.NUMBER) {
                        val level = p.indent.coerceIn(0, MOST_INDENT)
                        for (k in level + 1..MOST_INDENT) counts[k] = 0
                        counts[level]++
                        text.setSpan(
                            NumberSpan(max(1, rest / 2), "${counts[level]}.", !(continued && line == 0)),
                            from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    } else {
                        counts.fill(0)
                    }
                }
                if (nl >= length) break
                from = nl + 1
                line++
            }
        }
        // Checklist (the designer), one span for each checklist paragraph with letters.
        for (span in text.getSpans(0, text.length, CheckSpan::class.java)) text.removeSpan(span)
        if (rest > 0) {
            from = 0
            line = 0
            while (from <= length) {
                val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
                val to = min(length, nl + 1)
                val p = rich.paras.getOrNull(line)
                val letters = to > from && !(to == from + 1 && words[from] == '\n')
                if (letters && p?.list == Paragraph.ListKind.CHECKBOX) {
                    text.setSpan(CheckSpan(max(1, rest / 2), p.checked, !(continued && line == 0)), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (nl >= length) break
                from = nl + 1
                line++
            }
        }
        // Alignment (the designer), one span for each paragraph that is centered or set right,
        // put on again each time. An empty last paragraph gets none: Android never reads one
        // there, and a span with no letters was read by the paragraph before it instead (Build
        // 219: Left picked on a new empty line moved the centered line above it). The cursor
        // on that empty line is placed by [cursorBar].
        for (span in text.getSpans(0, text.length, AlignSpan::class.java)) text.removeSpan(span)
        from = 0
        line = 0
        while (from <= length) {
            val nl = words.indexOf('\n', from).let { if (it < 0 || it >= length) length else it }
            val to = min(length, nl + 1)
            val way = when (rich.paras.getOrNull(line)?.align) {
                Paragraph.Align.CENTER -> Layout.Alignment.ALIGN_CENTER
                Paragraph.Align.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                else -> null
            }
            if (to > from && way != null) {
                text.setSpan(AlignSpan(way), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (nl >= length) break
            from = nl + 1
            line++
        }
    }

    /** The page's typed text, bottom to top. */
    fun of(items: List<Item>): List<Item> {
        var out: ArrayList<Item>? = null
        for (item in items) if (item.kindCase == Item.KindCase.TEXT && item.text.hasFrame()) {
            if (out == null) out = ArrayList()
            out.add(item)
        }
        return out ?: emptyList()
    }

    /** The block's words, one line of text for each paragraph. */
    fun plain(block: TextBlock): String {
        val sb = StringBuilder()
        for ((i, p) in block.paragraphsList.withIndex()) {
            if (i > 0) sb.append('\n')
            for (r in p.runsList) sb.append(r.text)
        }
        return sb.toString()
    }

    private fun styleOf(run: Run?): Style = Style(
        font = run?.font?.takeIf { it.isNotEmpty() } ?: DEFAULT_FONT,
        size = run?.size?.takeIf { it > 0f } ?: DEFAULT_SIZE,
        color = run?.color?.takeIf { it != 0 } ?: BLACK,
        bold = run?.bold == true,
        italic = run?.italic == true,
        underline = run?.underline == true,
        strike = run?.strike == true,
    )

    /** The style the block starts in: its first run's. */
    fun styleOf(block: TextBlock): Style = styleOf(block.paragraphsList.firstOrNull()?.runsList?.firstOrNull())

    /**
     * The paint text is laid out and drawn with. Letters are placed by their exact widths, with
     * no snapping to whole pixels, so the layout is the same when it is shown at another size.
     */
    private fun paintFor(style: Style): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            hinting = Paint.HINTING_OFF
            textSize = style.size * K
            color = style.color
        }.also { faceInto(it, style) }

    private fun build(text: CharSequence, paint: TextPaint, widthPt: Float, spacing: Float): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, ceil(widthPt * K).toInt()))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, spacing)
            .setUseLineSpacingFromFallbacks(true)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

    /**
     * The block laid out [widthPt] points wide, at [K] pixels to the point. Every run has its
     * own look; an empty last line is as tall as the look at the end.
     */
    private fun layout(block: TextBlock, widthPt: Float, setup: PageSetup, room: Float? = null): StaticLayout =
        layout(rich(block), widthPt, setup, block.flows && block.mid, room)

    /** [rich] laid out the same way; [continued]: its first paragraph goes on from the page before. */
    private fun layout(rich: Rich, widthPt: Float, setup: PageSetup, continued: Boolean, room: Float? = null): StaticLayout {
        val text = SpannableStringBuilder(rich.text)
        dress(text, rich, K, inked = true, tabPx = setup.tab * K, continued = continued)
        // Tab goes to the next stop, counted from the block's left edge (the left margin).
        if (text.indexOf('\t') >= 0) tabStops(text, setup.tab * K, max(1, ceil(widthPt * K).toInt()))
        val plain = build(text, paintFor(rich.end), widthPt, setup.spacing)
        if (rich.paras.none { it.align == Paragraph.Align.JUSTIFY }) return plain
        // A page's last line is spread too when its paragraph goes on on the next page: the
        // words then end in the space the line was cut after, and the page ([room], how far
        // down it may go, in points) has no room for one more line.
        val lines = plain.lineCount
        val lastHeight = if (lines > 0) (plain.getLineBottom(lines - 1) - plain.getLineTop(lines - 1)).toFloat() else 0f
        val runsOn = room != null && rich.text.endsWith(' ') &&
            plain.height + (setup.spacing - 1f) * lastHeight + lastHeight > room * K + 0.5f
        // Tried again a little shorter of the edge, should a line's last word drop.
        for (slack in JUSTIFY_SLACK) justified(plain, text, rich, widthPt, setup.spacing, slack, runsOn)?.let { return it }
        return plain
    }

    /**
     * [plain] with its justified paragraphs spread out (the designer): on every line of such a
     * paragraph but its last, the spaces between the words are made wider, all by the same
     * amount, until the line's last letter ends at the right edge. The lines break at the very
     * same words as in [plain]; null, with [text] left as it was, when nothing was spread or
     * the lines would break anywhere else. A line with a Tab is left as it is. [slack]: how far
     * short of the right edge a spread line ends, in layout pixels. [runsOn]: the last
     * paragraph goes on on the next page, so its last line here is spread as well.
     */
    private fun justified(
        plain: StaticLayout,
        text: SpannableStringBuilder,
        rich: Rich,
        widthPt: Float,
        spacing: Float,
        slack: Float,
        runsOn: Boolean,
    ): StaticLayout? {
        val words = rich.text
        val spans = ArrayList<ScaleXSpan>()
        var para = 0
        for (l in 0 until plain.lineCount) {
            val start = plain.getLineStart(l)
            val end = plain.getLineEnd(l)
            val mine = para
            val lastOfParagraph = (end >= words.length && !runsOn) || (end > start && words[end - 1] == '\n')
            if (end > start && words[end - 1] == '\n') para++
            if (lastOfParagraph || rich.paras.getOrNull(mine)?.align != Paragraph.Align.JUSTIFY) continue
            // The spaces at the line's two ends are not spread.
            var from = start
            var to = end
            while (to > from && words[to - 1] == ' ') to--
            while (from < to && words[from] == ' ') from++
            var spaces = 0
            var tab = false
            for (i in from until to) {
                if (words[i] == ' ') spaces++ else if (words[i] == '\t') tab = true
            }
            if (spaces == 0 || tab) continue
            // A little short of the edge, so the line's last word never drops to the next line.
            val extra = plain.width - plain.getLineMax(l) - slack
            if (extra <= 0f) continue
            val each = extra / spaces
            for (i in from until to) {
                if (words[i] != ' ') continue
                val own = paintFor(rich.looks[i]).measureText(" ")
                if (own <= 0f) continue
                val span = ScaleXSpan((own + each) / own)
                text.setSpan(span, i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                spans.add(span)
            }
        }
        if (spans.isEmpty()) return null
        val spread = build(text, paintFor(rich.end), widthPt, spacing)
        var same = spread.lineCount == plain.lineCount
        var l = 0
        while (same && l < plain.lineCount) {
            same = spread.getLineStart(l) == plain.getLineStart(l)
            l++
        }
        if (same) return spread
        for (span in spans) text.removeSpan(span)
        return null
    }

    /** How far short of the right edge a justified line ends, in layout pixels: the first that keeps every line's words. */
    private val JUSTIFY_SLACK = floatArrayOf(2f, 8f, 24f)

    /**
     * Puts the Tab stops on [text]: one every [tabPx] pixels across [widthPx], counted from the
     * text's left edge. The same for the drawn text and for the box typed into, each in its own
     * pixels, so a Tab is the same distance in both.
     */
    fun tabStops(text: android.text.Spannable, tabPx: Float, widthPx: Int) {
        for (old in text.getSpans(0, text.length, TabStopSpan::class.java)) text.removeSpan(old)
        if (tabPx < 1f) return
        var k = 1
        while (k * tabPx < widthPx && k <= 64) {
            text.setSpan(TabStopSpan.Standard((k * tabPx).roundToInt()), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            k++
        }
    }

    private class Kept(
        val item: Item,
        val generation: Int,
        val width: Float,
        val tab: Float,
        val spacing: Float,
        val room: Float?,
        val layout: StaticLayout,
    )

    /** Laid out blocks by item ID, for the blocks drawn most recently. */
    private val kept = LruCache<Long, Kept>(96)

    /** One drawing at a time: a layout's paint is changed while it draws. */
    private val drawing = Any()

    private fun layoutOf(item: Item, on: On): StaticLayout {
        val generation = TypedFonts.generation
        val width = frameOf(item, on).w
        val setup = on.setup
        // Only typing that follows the margins runs on to the next page.
        val room = if (followsMargins(item, on)) room(on) else null
        val had = kept.get(item.id)
        if (had != null && had.generation == generation && had.width == width && had.tab == setup.tab &&
            had.spacing == setup.spacing && had.room == room && (had.item === item || had.item == item)
        ) {
            return had.layout
        }
        return layout(item.text, width, setup, room).also {
            kept.put(item.id, Kept(item, generation, width, setup.tab, setup.spacing, room, it))
        }
    }

    /**
     * The typed line under the page point ([x], [y]): the top and bottom of its letters (from the
     * tallest letter's top to the lowest letter's bottom), in points, or null when no typed text
     * is there. For tape's "Adjust thickness to text" (item 100; the designer).
     */
    fun lineBand(items: List<Item>, x: Float, y: Float, on: On): FloatArray? {
        for (item in items) {
            if (item.kindCase != Item.KindCase.TEXT || !item.text.hasFrame()) continue
            try {
                val frame = frameOf(item, on)
                if (x < frame.x || x > frame.x + frame.w) continue
                val layout = layoutOf(item, on)
                val localY = (y - frame.y) * K
                if (localY < 0f || localY > layout.height) continue
                val line = layout.getLineForVertical(localY.toInt())
                if (layout.getLineStart(line) == layout.getLineEnd(line)) continue
                val base = layout.getLineBaseline(line)
                val top = frame.y + (base + layout.getLineAscent(line)) / K
                val bottom = frame.y + (base + layout.getLineDescent(line)) / K
                if (bottom > top) return floatArrayOf(top, bottom)
            } catch (_: RuntimeException) {
                // A block that cannot be laid out has no line to fit to.
            }
        }
        return null
    }

    /** The height of one line in [style], in points. */
    fun lineHeight(style: Style, setup: PageSetup): Float = build("", paintFor(style), 1000f, setup.spacing).height / K

    /**
     * Draws the page's typed text on a page drawn [scale] pixels to the point, over its pictures
     * and under its ink. [skip] is the block being typed into, which the note screen shows itself.
     * Nothing is drawn past the page's edges.
     */
    fun draw(canvas: Canvas, items: List<Item>, scale: Float, on: On, skip: Long? = null) {
        for (item in items) {
            if (item.kindCase != Item.KindCase.TEXT) continue
            if (skip != null && item.id == skip) continue
            val block = item.text
            if (!block.hasFrame()) continue
            try {
                val layout = layoutOf(item, on)
                val frame = frameOf(item, on)
                val save = canvas.save()
                canvas.clipRect(0f, 0f, on.pageW * scale, on.pageH * scale)
                canvas.translate(frame.x * scale, frame.y * scale)
                canvas.scale(scale / K, scale / K)
                synchronized(drawing) { layout.draw(canvas) }
                canvas.restoreToCount(save)
            } catch (e: RuntimeException) {
                Log.w("SliverNotes", "Typed text could not be drawn", e)
            }
        }
    }

    /**
     * Draws one block from the canvas's own corner at [K] pixels to the point, with no page
     * around it: the words of the block being typed into, under its box (ui/TypeEdit.kt).
     */
    fun drawBlock(canvas: Canvas, item: Item, on: On) {
        try {
            val layout = layoutOf(item, on)
            synchronized(drawing) { layout.draw(canvas) }
        } catch (e: RuntimeException) {
            Log.w("SliverNotes", "Typed text could not be drawn", e)
        }
    }

    /**
     * Where the cursor bar goes in [item] at the place [at] (the designer, Build 192: Android's
     * own bar sat too high, its top half above the letters): its left, top and bottom, in points
     * from the block's own corner, worked out on the very layout the words are drawn with. From
     * the top of the cursor's line down to as far under its baseline as the line's letters reach.
     */
    fun cursorBar(item: Item, at: Int, on: On): FloatArray? = try {
        val layout = layoutOf(item, on)
        val text = layout.text
        val i = at.coerceIn(0, text.length)
        val line = layout.getLineForOffset(i)
        var x = layout.getPrimaryHorizontal(i)
        val from = layout.getLineStart(line)
        val to = layout.getLineEnd(line)
        // An empty last line (the designer, Build 219: after Enter on a centered line the cursor
        // jumped to the left): Android lays it out at the left whatever its paragraph is set
        // to, so the bar is put where that paragraph's first letter will go.
        if (i == text.length && from == to && text.isNotEmpty()) {
            val last = item.text.paragraphsList.lastOrNull()
            when (last?.align) {
                Paragraph.Align.CENTER -> x = layout.width / 2f
                Paragraph.Align.RIGHT -> x = layout.width.toFloat()
                // An indented empty last line (the designer): the bar goes where its first letter will.
                else -> x = min(layout.width.toFloat(), ((last?.indent ?: 0) + (if (last != null && last.list != Paragraph.ListKind.NONE && last.list != Paragraph.ListKind.UNRECOGNIZED) 0.5f else 0f)) * on.setup.tab * K)
            }
        }
        // From the letters themselves (the designer, Build 198: too high at line spacing 1.8):
        // up from the line's baseline as far as its tallest letters reach and down as far as
        // its deepest, never past the line's own top or bottom, the way the reference notes app
        // does it.
        var above = 0f
        var under = 0f
        if (text is Spanned && to > from) {
            for (span in text.getSpans(from, to, LookSpan::class.java)) {
                val m = paintFor(span.look).fontMetrics
                above = max(above, -m.ascent)
                under = max(under, m.descent)
            }
        }
        val own = layout.paint.fontMetrics
        if (above <= 0f) above = -own.ascent
        if (under <= 0f) under = own.descent
        val base = layout.getLineBaseline(line).toFloat()
        val top = max(layout.getLineTop(line).toFloat(), base - above)
        val bottom = min(layout.getLineBottom(line).toFloat(), base + under)
        floatArrayOf(x / K, top / K, max(top, bottom) / K)
    } catch (e: RuntimeException) {
        null
    }

    /**
     * As [cursorBar], for the end of selected words: at the end of a line that wrapped on, it
     * stays on that line, after its last letter, instead of going to the start of the next.
     */
    fun endBar(item: Item, at: Int, on: On): FloatArray? = try {
        val layout = layoutOf(item, on)
        val text = layout.text
        val i = at.coerceIn(0, text.length)
        val line = layout.getLineForOffset(i)
        if (i > 0 && line > 0 && layout.getLineStart(line) == i && text[i - 1] != '\n') {
            val bar = cursorBar(item, i - 1, on)
            if (bar != null) floatArrayOf(layout.getLineRight(line - 1) / K, bar[1], bar[2]) else null
        } else {
            cursorBar(item, i, on)
        }
    } catch (e: RuntimeException) {
        null
    }

    /**
     * The cursor bar in a block with no words yet, typed in [look]: the same, for an empty first
     * line. With [align] Center or Right it goes to the middle or the right edge of a block
     * [widthPt] points wide (the designer).
     */
    fun emptyBar(look: Style, align: Paragraph.Align? = null, widthPt: Float = 0f, indentPt: Float = 0f): FloatArray {
        val m = paintFor(look).fontMetrics
        val x = when (align) {
            Paragraph.Align.CENTER -> widthPt / 2f
            Paragraph.Align.RIGHT -> widthPt
            // Indented (the designer): where the first letter will go.
            else -> if (widthPt > 0f) min(widthPt, indentPt) else indentPt
        }
        return floatArrayOf(x, 0f, (m.descent - m.ascent) / K)
    }

    /** The topmost block at ([x], [y]) in page points, or null. */
    fun hit(items: List<Item>, x: Float, y: Float, on: On): Item? {
        var found: Item? = null
        for (item in items) {
            if (item.kindCase != Item.KindCase.TEXT || !item.text.hasFrame()) continue
            val f = frameOf(item, on)
            val h = height(item, on)
            if (x >= f.x && x <= f.x + f.w && y >= f.y && y <= f.y + h) found = item
        }
        return found
    }

    /** The block's height in points: its laid out text's. */
    fun height(item: Item, on: On): Float = layoutOf(item, on).height / K

    /**
     * The block a tap at height [y] (page points) belongs to when it is not on any block: the
     * one nearest above or below. Null when the page has no typed text.
     */
    fun nearest(items: List<Item>, y: Float, on: On): Item? {
        var found: Item? = null
        var best = Float.MAX_VALUE
        for (item in items) {
            if (item.kindCase != Item.KindCase.TEXT || !item.text.hasFrame()) continue
            val top = frameOf(item, on).y
            val bottom = top + height(item, on)
            val d = if (y < top) top - y else if (y > bottom) y - bottom else 0f
            if (d <= best) {
                best = d
                found = item
            }
        }
        return found
    }

    /**
     * How far along its line the place [at] is, in the layout's own pixels from the block's
     * left: the column the Up and Down keys keep to (see [lineStep]).
     */
    fun columnOf(item: Item, at: Int, on: On): Float = try {
        val layout = layoutOf(item, on)
        layout.getPrimaryHorizontal(at.coerceIn(0, layout.text.length))
    } catch (e: RuntimeException) {
        0f
    }

    /** The place on [line] nearest the column [x], never past the end of a line that wraps on. */
    private fun onLine(layout: android.text.Layout, line: Int, x: Float): Int {
        val text = layout.text
        var at = layout.getOffsetForHorizontal(line, x).coerceIn(0, text.length)
        // The end of a line that wraps on is also the start of the next: stay on this line.
        if (line < layout.lineCount - 1 && at > layout.getLineStart(line) &&
            at == layout.getLineStart(line + 1) && text[at - 1] != '\n'
        ) {
            at--
        }
        return at
    }

    /**
     * The Up or Down key (the designer): the place on the line above or below [at], nearest
     * the column [x] (from [columnOf]). Null on the block's first line going up, or on its last
     * going [down]: the caller goes on to the page before or after.
     */
    fun lineStep(item: Item, at: Int, on: On, down: Boolean, x: Float): Int? = try {
        val layout = layoutOf(item, on)
        val line = layout.getLineForOffset(at.coerceIn(0, layout.text.length))
        val target = if (down) line + 1 else line - 1
        if (target < 0 || target >= layout.lineCount) null else onLine(layout, target, x)
    } catch (e: RuntimeException) {
        null
    }

    /** The place on the block's [last] line, or its first, nearest the column [x]. */
    fun lineEdge(item: Item, on: On, last: Boolean, x: Float): Int = try {
        val layout = layoutOf(item, on)
        onLine(layout, if (last) layout.lineCount - 1 else 0, x)
    } catch (e: RuntimeException) {
        0
    }

    /** Where in the block's words a tap at ([x], [y]) in page points lands. */
    fun offsetAt(item: Item, x: Float, y: Float, on: On): Int {
        val f = frameOf(item, on)
        val layout = layoutOf(item, on)
        val line = layout.getLineForVertical(((y - f.y) * K).toInt())
        return layout.getOffsetForHorizontal(line, (x - f.x) * K).coerceIn(0, layout.text.length)
    }

    /**
     * A tap at ([x], [y]) in page points on the far half of the last letter of a line that wraps
     * on, or past it: the place after that letter, where the line ends (the next line starts at
     * that very place). -1 for a tap anywhere else, and on a line that ends in a space or Enter.
     */
    fun lineEndAt(item: Item, x: Float, y: Float, on: On): Int = try {
        val f = frameOf(item, on)
        val layout = layoutOf(item, on)
        val text = layout.text
        val line = layout.getLineForVertical(((y - f.y) * K).toInt())
        val end = layout.getLineEnd(line)
        if (line >= layout.lineCount - 1 || end <= layout.getLineStart(line) || end > text.length ||
            text[end - 1].isWhitespace() || layout.getParagraphDirection(line) != android.text.Layout.DIR_LEFT_TO_RIGHT
        ) {
            -1
        } else {
            val middle = (layout.getPrimaryHorizontal(end - 1) + layout.getLineRight(line)) / 2f
            if ((x - f.x) * K > middle) end else -1
        }
    } catch (e: RuntimeException) {
        -1
    }

    private fun runOf(text: String, look: Style): Run = Run.newBuilder()
        .setText(text)
        .setFont(look.font)
        .setSize(look.size)
        .setColor(look.color)
        .setBold(look.bold)
        .setItalic(look.italic)
        .setUnderline(look.underline)
        .setStrike(look.strike)
        .build()

    /**
     * A block's item from [rich]: each line of its words is one paragraph, and each stretch of
     * letters in one look is one run. An empty line keeps one run with no words, which holds
     * its look. With [frame] null the block follows the note's margins (its saved frame has no
     * size); otherwise it stays at [frame], a free spot. [flows]: its words go on from the
     * typed text of the page before; [mid]: its first paragraph is the rest of that page's last.
     */
    fun item(id: Long, frame: Frame?, rich: Rich, flows: Boolean = false, mid: Boolean = false): Item {
        val block = TextBlock.newBuilder()
        val text = rich.text
        var from = 0
        var line = 0
        while (true) {
            val nl = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            val p = (rich.paras.getOrNull(line) ?: Paragraph.getDefaultInstance()).toBuilder().clearRuns()
            if (nl == from) {
                p.addRuns(runOf("", rich.looks[nl]))
            } else {
                var a = from
                while (a < nl) {
                    val look = rich.looks[a]
                    var b = a + 1
                    while (b < nl && rich.looks[b] == look) b++
                    p.addRuns(runOf(text.substring(a, b), look))
                    a = b
                }
            }
            block.addParagraphs(p)
            if (nl >= text.length) break
            from = nl + 1
            line++
        }
        val rect = Rect.newBuilder()
        if (frame != null) rect.setX(frame.x).setY(frame.y).setW(frame.w)
        block.setFrame(rect)
        if (flows) block.setFlows(true).setMid(mid)
        return Item.newBuilder().setId(id).setText(block).build()
    }

    // ---- Text running on to the next page ----

    /** The page's typed text that follows the margins: the one block typing goes into. Null when it has none. */
    fun marginBlock(items: List<Item>, on: On): Item? =
        items.firstOrNull { it.kindCase == Item.KindCase.TEXT && it.text.hasFrame() && followsMargins(it, on) }

    /** [rich] cut in two at the place [at]. */
    class Cut(val head: Rich, val tail: Rich, val mid: Boolean)

    /**
     * Cuts [rich] at [at], the start of a line. When the cut falls between two paragraphs, the
     * line break between them goes (each half ends or starts on its own); when it falls inside
     * a paragraph, [Cut.mid] is true and the tail's first paragraph is the rest of it.
     */
    fun cut(rich: Rich, at: Int): Cut {
        val text = rich.text
        val to = at.coerceIn(0, text.length)
        val between = to > 0 && text[to - 1] == '\n'
        val headEnd = if (between) to - 1 else to
        val line = lineOf(text, headEnd)
        val headLooks = ArrayList<Style>(headEnd + 1)
        for (i in 0 until headEnd) headLooks.add(rich.looks[i])
        // The head's end takes the look that stood at the cut.
        headLooks.add(rich.looks[headEnd])
        val head = Rich(text.substring(0, headEnd), headLooks, ArrayList(rich.paras.subList(0, min(rich.paras.size, line + 1))))
        val tailLooks = ArrayList<Style>(text.length - to + 1)
        for (i in to..text.length) tailLooks.add(rich.looks[i])
        val from = if (between) line + 1 else line
        val tailParas = ArrayList(rich.paras.subList(min(from, rich.paras.size), rich.paras.size))
        if (tailParas.isEmpty()) tailParas.add(Paragraph.getDefaultInstance())
        return Cut(head, Rich(text.substring(to), tailLooks, tailParas), !between)
    }

    /** [a] and then [b] as one: with [mid], [b]'s first paragraph is the rest of [a]'s last. */
    fun join(a: Rich, b: Rich, mid: Boolean): Rich {
        val looks = ArrayList<Style>(a.text.length + b.text.length + 2)
        for (i in 0 until a.text.length) looks.add(a.looks[i])
        // The line break that joins two paragraphs takes the look at the first one's end.
        if (!mid) looks.add(a.end)
        looks.addAll(b.looks)
        val paras = ArrayList(a.paras)
        if (mid) {
            for (i in 1 until b.paras.size) paras.add(b.paras[i])
        } else {
            paras.addAll(b.paras)
        }
        return Rich(if (mid) a.text + b.text else a.text + "\n" + b.text, looks, paras)
    }

    /**
     * [prev], then [breaks] line breaks, then [next]: the empty lines between take [look] and
     * the settings of [prev]'s last paragraph. With no breaks, [next]'s first paragraph becomes
     * the rest of [prev]'s last one.
     */
    fun stack(prev: Rich, breaks: Int, next: Rich, look: Style): Rich {
        val n = max(0, breaks)
        val looks = ArrayList<Style>(prev.text.length + n + next.looks.size)
        for (i in 0 until prev.text.length) looks.add(prev.looks[i])
        for (i in 0 until n) looks.add(look)
        looks.addAll(next.looks)
        val last = prev.paras.lastOrNull() ?: Paragraph.getDefaultInstance()
        val paras = ArrayList(prev.paras)
        if (n == 0) {
            for (i in 1 until next.paras.size) paras.add(next.paras[i])
        } else {
            for (i in 0 until n - 1) paras.add(last)
            paras.addAll(next.paras)
        }
        val sb = StringBuilder(prev.text.length + n + next.text.length)
        sb.append(prev.text)
        for (i in 0 until n) sb.append('\n')
        sb.append(next.text)
        return Rich(sb.toString(), looks, paras)
    }

    /**
     * The most line breaks that fit after [prev] on its page, each starting an empty line in
     * [look]: the last of them is the page's bottom line (the designer: Backspace walks up the
     * empty lines of a page, line by line, like the reference app).
     */
    fun roomFor(prev: Rich, on: On, continued: Boolean, look: Style): Int {
        val empty = Rich("", listOf(look), listOf(prev.paras.lastOrNull() ?: Paragraph.getDefaultInstance()))
        fun fits(n: Int): Boolean = fitAt(stack(prev, n, empty, look), on, continued) < 0
        if (!fits(1)) return 0
        var lo = 1
        var hi = 2
        while (hi < 512 && fits(hi)) {
            lo = hi
            hi *= 2
        }
        if (hi >= 512 && fits(min(hi, 512))) return min(hi, 512)
        while (hi - lo > 1) {
            val m = (lo + hi) / 2
            if (fits(m)) lo = m else hi = m
        }
        return lo
    }

    /**
     * How many line breaks to add after [prev] so that the last of them starts the empty line a
     * tap at [y] is on ([y] in points, from the top of the block): 0 when the tap is on or above
     * [prev]'s last line or no more lines fit on the page. A tap below what is typed adds empty
     * lines down to the tap, the way the reference notes app does (the designer).
     *
     */
    fun breaksTo(prev: Rich, y: Float, on: On, continued: Boolean, look: Style): Int = try {
        val most = roomFor(prev, on, continued, look)
        if (most <= 0) {
            0
        } else {
            val empty = Rich("", listOf(look), listOf(prev.paras.lastOrNull() ?: Paragraph.getDefaultInstance()))
            val layout = layout(stack(prev, most, empty, look), marginFrame(on).w, on.setup, continued)
            // Every added break is one empty line, so [prev]'s last line is this many from the end.
            val base = layout.lineCount - 1 - most
            val line = layout.getLineForVertical(max(0, (y * K).toInt()))
            (line - base).coerceIn(0, most)
        }
    } catch (e: RuntimeException) {
        0
    }

    /**
     * The shape behind the selected words of [item], from [from] up to [to], at [K] pixels to
     * the point from the block's own corner; null when there is none. It covers the letters
     * only: not the rest of a line after its last letter, and not the line spacing's gap under them.
     */
    fun selection(item: Item, from: Int, to: Int, on: On): android.graphics.Path? = try {
        val layout = layoutOf(item, on)
        val length = layout.text.length
        val a = min(from, to).coerceIn(0, length)
        val b = max(from, to).coerceIn(0, length)
        if (a == b) {
            null
        } else {
            // Only behind the letters (the designer): on each line from the first selected
            // letter to the last, never on to the empty space after a line's last letter.
            val path = android.graphics.Path()
            val first = layout.getLineForOffset(a)
            val last = layout.getLineForOffset(b)
            for (line in first..last) {
                val start = max(a, layout.getLineStart(line))
                val shown = layout.getLineVisibleEnd(line)
                val end = min(b, shown)
                if (start >= end) continue
                val x0 = layout.getPrimaryHorizontal(start)
                val x1 = if (end >= shown) layout.getLineRight(line) else layout.getPrimaryHorizontal(end)
                // As tall as the letters, not the line (the designer: "I should only select the
                // text, not the line"; at line spacing 2.0 the color ran down into the gap under
                // the words): from the baseline up as far as the tallest selected letters reach
                // and down as far as the deepest, the way the cursor is measured.
                var above = 0f
                var under = 0f
                val text = layout.text
                if (text is Spanned) {
                    for (span in text.getSpans(start, end, LookSpan::class.java)) {
                        val m = paintFor(span.look).fontMetrics
                        above = max(above, -m.ascent)
                        under = max(under, m.descent)
                    }
                }
                val own = layout.paint.fontMetrics
                if (above <= 0f) above = -own.ascent
                if (under <= 0f) under = own.descent
                val base = layout.getLineBaseline(line).toFloat()
                val top = max(layout.getLineTop(line).toFloat(), base - above)
                val bottom = min(layout.getLineBottom(line).toFloat(), base + under)
                path.addRect(
                    min(x0, x1),
                    top,
                    max(x0, x1),
                    max(top, bottom),
                    android.graphics.Path.Direction.CW,
                )
            }
            path
        }
    } catch (e: RuntimeException) {
        null
    }

    /** How far down the page typed text may go, measured from the top of the margin block, in points. */
    private fun room(on: On): Float {
        val top = marginFrame(on).y
        val to = on.pageH - on.setup.bottom
        // A page too small for its margins is used down to its edge.
        return if (to - top >= 24f) to - top else max(24f, on.pageH - top)
    }

    /**
     * Where [rich] must be cut for the page: the place of the first line that does not fit
     * between the top and bottom margins, or -1 when all of it fits. A page always keeps at
     * least one line. [continued]: its first paragraph goes on from the page before.
     */
    fun fitAt(rich: Rich, on: On, continued: Boolean): Int {
        if (rich.text.isEmpty()) return -1
        val layout = layout(rich, marginFrame(on).w, on.setup, continued)
        val l = firstOver(layout, on)
        return if (l < 0) -1 else layout.getLineStart(l)
    }

    /** The first line of [layout] that does not fit between the page's top and bottom margins; -1 when all fit. */
    private fun firstOver(layout: StaticLayout, on: On): Int {
        val room = room(on) * K
        val lines = layout.lineCount
        val spacing = on.setup.spacing
        for (l in 1 until lines) {
            val top = layout.getLineTop(l)
            val full = (layout.getLineBottom(l) - top).toFloat()
            // The space line spacing adds under a line does not count against the page.
            val letters = if (l < lines - 1 && spacing > 1f) full / spacing else full
            if (top + letters > room + 0.5f) return l
        }
        return -1
    }

    /**
     * The same as [fitAt], without laying out all of [rich] when it is long (the designer,
     * step 2: the typing works out every page's words as it is typed). Only a first part is laid
     * out, a bigger one each time, until the page is full before that part's last line, whose
     * line breaks could still change with the words after it.
     */
    fun fitAtFast(rich: Rich, on: On, continued: Boolean): Int {
        val length = rich.text.length
        var n = min(length, FIT_PART)
        while (n < length) {
            val layout = layout(cut(rich, n).head, marginFrame(on).w, on.setup, continued)
            val l = firstOver(layout, on)
            if (l >= 0 && l < layout.lineCount - 1) return layout.getLineStart(l)
            n = if (n >= length / 2) length else n * 2
        }
        return fitAt(rich, on, continued)
    }

    /** How many letters [fitAtFast] lays out first. */
    private const val FIT_PART = 2048

    /** True when [rich] fits its page with at least one more line to spare under it. */
    fun hasRoom(rich: Rich, on: On, continued: Boolean): Boolean {
        val line = lineHeight(rich.end, on.setup) * on.setup.spacing
        if (rich.text.isEmpty()) return true
        val layout = layout(rich, marginFrame(on).w, on.setup, continued)
        return layout.height / K + line <= room(on)
    }

    /**
     * True when the line at the place [at] of [item], which follows the margins, is in the last
     * sixth of the page's room for typing (item 86; the designer: near the bottom).
     */
    fun nearFoot(item: Item, at: Int, on: On): Boolean {
        val bar = cursorBar(item, at, on) ?: return false
        return bar[2] >= room(on) * NEAR_FOOT
    }

    /** How far down the room for typing [nearFoot] starts. */
    private const val NEAR_FOOT = 5f / 6f

    // ---- The page header ----

    /** The header's words on page [number] (1 is the first page), or null when that page shows none. */
    fun headerText(setup: PageSetup, number: Int): String? {
        if (!setup.header) return null
        if (setup.headerSkipFirst && number <= 1) return null
        val name = setup.headerName.trim()
        return if (name.isEmpty()) "$number" else "$name $number"
    }

    /**
     * Draws the page header on a page drawn [scale] pixels to the point: the name and the page
     * number at the top right, half an inch from the top of the page, ending at the right
     * margin, in [look] (the note's typing font, size and color; never bold or underlined).
     */
    fun drawHeader(canvas: Canvas, scale: Float, on: On, number: Int, look: Style) {
        val words = headerText(on.setup, number) ?: return
        try {
            val paint = paintFor(look.copy(bold = false, italic = false, underline = false, strike = false))
            val metrics = paint.fontMetrics
            val right = (on.pageW - min(on.setup.right, on.pageW / 2f)) * K
            val x = max(0f, right - paint.measureText(words))
            val save = canvas.save()
            canvas.clipRect(0f, 0f, on.pageW * scale, on.pageH * scale)
            canvas.scale(scale / K, scale / K)
            synchronized(drawing) { canvas.drawText(words, x, PageSetup.INCH / 2f * K - metrics.ascent, paint) }
            canvas.restoreToCount(save)
        } catch (e: RuntimeException) {
            Log.w("SliverNotes", "The page header could not be drawn", e)
        }
    }
}
