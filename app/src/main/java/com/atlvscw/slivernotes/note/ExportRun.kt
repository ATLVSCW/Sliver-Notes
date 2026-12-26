package com.atlvscw.slivernotes.note

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.FileProvider
import com.atlvscw.slivernotes.proto.Paragraph.ListKind as LK
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * What Save as, Share and Print do with a note once its files are made (items 60 to 65): the
 * files are always made whole in the app's cache first (share/, only the newest export kept), then
 * copied into the place picked, handed to Android's share screen, or handed to the print screen.
 * Used by the note's More menu, the page selection bar and the home selection bar.
 */
object ExportRun {
    enum class Kind { Pdf, Picture, Text, Markdown, Docx }

    /** A file made for an export, and its type. */
    class Made(val file: File, val mime: String)

    /** The cache folder the files are made in, emptied first. */
    suspend fun freshDir(context: Context): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share")
        dir.deleteRecursively()
        dir.mkdirs()
        dir
    }

    /**
     * Makes the files for one note: one PDF, or one picture per page. [progress] gets the words
     * to show ("Saving page 3 of 10", "Writing the file"), after [label] when several notes go.
     * [docx]: what the properties box set, for a .docx.
     * Returns null when they could not be made.
     */
    suspend fun make(
        context: Context,
        session: NoteSession,
        kind: Kind,
        pageIds: Set<String>?,
        dir: File,
        label: String,
        docx: Docx.Props? = null,
        progress: (String) -> Unit,
    ): List<Made>? = when (kind) {
        Kind.Pdf -> {
            val file = File(dir, NoteExport.freeName(dir, NoteExport.fileName(session.title, "pdf")))
            val ok = NoteExport.pdf(context, session, pageIds, file) { n, of ->
                progress(label + if (of == 0) "Writing the file" else "Saving page $n of $of")
            }
            if (ok) listOf(Made(file, "application/pdf")) else null
        }
        Kind.Picture -> NoteExport.pictures(context, session, pageIds, dir) { n, of ->
            progress("${label}Saving page $n of $of")
        }?.map { Made(it.first, it.second) }
        Kind.Text, Kind.Markdown -> {
            val md = kind == Kind.Markdown
            val file = File(dir, NoteExport.freeName(dir, NoteExport.fileName(session.title, if (md) "md" else "txt")))
            val words = typedText(session, pageIds, md) { n, of -> progress("${label}Reading page $n of $of") }
            withContext(Dispatchers.IO) { file.writeText(words, Charsets.UTF_8) }
            listOf(Made(file, if (md) "text/markdown" else "text/plain"))
        }
        Kind.Docx -> {
            val file = File(dir, NoteExport.freeName(dir, NoteExport.fileName(session.title, "docx")))
            val doc = typedDoc(context, session, pageIds, docx) { n, of -> progress("${label}Reading page $n of $of") }
            progress(label + "Writing the file")
            withContext(Dispatchers.IO) { Docx.write(doc, FileOutputStream(file)) }
            listOf(Made(file, Docx.MIME))
        }
    }

    /**
     * .docx file (item 702): the typed text of the pages [pageIds] (null: all of them), read in
     * the same order as for a text file, with its look kept: font, size, color, bold, italic,
     * underline, strikethrough, alignment, indents, bullets, numbers and checklists, on a page of
     * the first page's size and color with the note's margins, Tab distance, line spacing and page
     * header. [props]: what the properties box set, or null when it was not asked.
     * Typed text that goes on from the page before joins it; separate typed boxes on one page are
     * kept apart by an empty line, and one that starts a later page starts a new page in the file.
     * Handwriting, pictures and the rest are left out.
     */
    suspend fun typedDoc(
        context: Context,
        session: NoteSession,
        pageIds: Set<String>?,
        props: Docx.Props?,
        progress: (Int, Int) -> Unit,
    ): Docx.Doc {
        val pages = session.pages.filter { pageIds == null || it.id in pageIds }
        val added = withContext(Dispatchers.IO) {
            com.atlvscw.slivernotes.storage.FontStore(context).list().associate { it.id to it.name }
        }
        // The built-in fonts go under the names set in Docx settings; a font that was added goes
        // under its own name. The file also names a stand-in for each (see [Docx]).
        val settings = com.atlvscw.slivernotes.storage.AppSettings(context)
        val sans = settings.docxFontDefault
        val serif = settings.docxFontSerif
        val mono = settings.docxFontMono
        fun fontName(id: String): String = when (id) {
            "", "Default" -> sans
            "Serif" -> serif
            "Mono" -> mono
            else -> added[id] ?: sans
        }
        // Each built-in font's stand-in is the usual office font of its kind.
        val standIns = listOf(mono to Docx.MONO, serif to Docx.SERIF, sans to Docx.SANS)
            .filter { it.first != it.second }.toMap()
        val paras = ArrayList<Docx.Para>()
        // The page the last typed box written was on.
        var lastPage = -1
        for ((i, info) in pages.withIndex()) {
            progress(i + 1, pages.size)
            val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id) ?: continue
            val blocks = page.itemsList.filter { it.hasText() }.map { it.text }
                .sortedWith(compareBy({ it.frame.y }, { it.frame.x }))
            for (block in blocks) {
                for ((p, para) in block.paragraphsList.withIndex()) {
                    val runs = para.runsList.mapTo(ArrayList()) { run ->
                        Docx.Run(
                            text = run.text,
                            font = fontName(run.font),
                            size = run.size.takeIf { it > 0f } ?: TypedText.DEFAULT_SIZE,
                            color = run.color.takeIf { it != 0 } ?: TypedText.BLACK,
                            bold = run.bold,
                            italic = run.italic,
                            underline = run.underline,
                            strike = run.strike,
                        )
                    }
                    if (p == 0 && block.flows && block.mid && paras.isNotEmpty()) {
                        paras.last().runs.addAll(runs)
                        continue
                    }
                    val newBox = p == 0 && !block.flows && paras.isNotEmpty()
                    val newPage = newBox && lastPage != i
                    if (newBox && !newPage) paras.add(Docx.Para(ArrayList()))
                    paras.add(
                        Docx.Para(
                            runs = runs,
                            align = when (para.align) {
                                com.atlvscw.slivernotes.proto.Paragraph.Align.CENTER -> Docx.Align.Center
                                com.atlvscw.slivernotes.proto.Paragraph.Align.RIGHT -> Docx.Align.Right
                                com.atlvscw.slivernotes.proto.Paragraph.Align.JUSTIFY -> Docx.Align.Justify
                                else -> Docx.Align.Left
                            },
                            indent = para.indent,
                            list = when (para.list) {
                                LK.BULLET -> Docx.ListKind.Bullet
                                LK.NUMBER -> Docx.ListKind.Number
                                LK.CHECKBOX -> Docx.ListKind.Check
                                else -> Docx.ListKind.None
                            },
                            checked = para.checked,
                            hanging = para.hanging,
                            pageBreak = newPage,
                        ),
                    )
                }
                if (block.paragraphsCount > 0) lastPage = i
            }
        }
        if (paras.isEmpty()) paras.add(Docx.Para(ArrayList()))
        val look = pages.firstOrNull()?.look
        val setup = session.pageSetup
        return Docx.Doc(
            // The properties box's title; left empty there, the note's own name.
            title = props?.title?.ifEmpty { null } ?: session.title,
            paras = paras,
            pageW = look?.width ?: NoteFormat.LETTER_WIDTH.toFloat(),
            pageH = look?.height ?: NoteFormat.LETTER_HEIGHT.toFloat(),
            top = setup.top,
            bottom = setup.bottom,
            left = setup.left,
            right = setup.right,
            tab = setup.tab,
            spacing = setup.spacing,
            // The page header: the name in the note's typing look, never bold or underlined.
            header = if (setup.header) {
                val typing = session.typingLook()
                Docx.Run(setup.headerName.trim(), fontName(typing.font), typing.size, typing.color, false, false, false, false)
            } else {
                null
            },
            headerSkipFirst = setup.headerSkipFirst,
            props = props,
            noteCreated = session.createdAt,
            noteModified = session.modifiedAt,
            standIns = standIns,
            // A white page is written as no color at all.
            // Keep page color off in the properties box saves a white page.
            pageColor = look?.pageColor?.takeIf { (it and 0xFFFFFF) != 0xFFFFFF && props?.keepPageColor != false },
        )
    }

    /** Counts words as they come, letter by letter: a word is a run with no space in it that holds a letter or a digit. */
    private class WordCounter {
        var count = 0
            private set
        private var counted = false

        /** The run of letters ends here. */
        fun gap() { counted = false }

        fun take(text: String) {
            for (c in text) {
                if (c.isWhitespace()) counted = false
                else if (!counted && c.isLetterOrDigit()) { counted = true; count++ }
            }
        }
    }

    /** How many words [text] holds. */
    fun wordsIn(text: String): Int = WordCounter().also { it.take(text) }.count

    /**
     * The note's word count (item 96): the words of its typed text, on every page. Handwriting,
     * pictures and the page header are left out. Typed text that goes on from the page before
     * joins it, so a word is not counted twice. The typed items in [skip] (a page's ID with the
     * item's ID) are passed over: the block being typed into, whose words are counted as typed now.
     */
    suspend fun wordCount(session: NoteSession, skip: Set<Pair<String, Long>> = emptySet()): Int = withContext(Dispatchers.Default) {
        val counter = WordCounter()
        for (info in session.pages) {
            kotlinx.coroutines.yield()
            val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id) ?: continue
            val blocks = page.itemsList.filter { it.hasText() && (info.id to it.id) !in skip }.map { it.text }
                .sortedWith(compareBy({ it.frame.y }, { it.frame.x }))
            for (block in blocks) {
                if (!(block.flows && block.mid)) counter.gap()
                for ((p, para) in block.paragraphsList.withIndex()) {
                    if (p > 0) counter.gap()
                    for (run in para.runsList) counter.take(run.text)
                }
            }
        }
        counter.count
    }

    /**
     * Text file (item 60, item 613): the typed text of the pages [pageIds] (null: all of them), in
     * the note's order, and on each page from the top down. Handwriting, pictures and the rest are
     * left out. Each paragraph is a line; bulleted, numbered and checklist paragraphs keep a plain
     * mark in front ("•", "1.", "[ ]" or "[x]") and each indent step is four spaces. Typed text
     * that goes on from the page before joins it as it reads on the page; separate typed boxes
     * are kept apart by an empty line.
     *
     * Markdown file ([markdown], item 60, item 614): the same typed text, with bold and italic
     * written as Markdown marks, lists as Markdown lists ("-", "1.", "- [ ]", "- [x]") and
     * the same empty lines as the note, no more. Where two written lines touch, the first ends in
     * two spaces, so a Markdown reader keeps them as two lines. Font, size and color are left
     * out. The app has no heading style, so nothing is written as a heading.
     */
    suspend fun typedText(
        session: NoteSession,
        pageIds: Set<String>?,
        markdown: Boolean = false,
        progress: (Int, Int) -> Unit,
    ): String {
        val pages = session.pages.filter { pageIds == null || it.id in pageIds }
        val out = StringBuilder()
        // The line before, for Markdown: nothing written on it, or a list line.
        var lastBlank = true
        var lastList = false
        for ((i, info) in pages.withIndex()) {
            progress(i + 1, pages.size)
            val page = InkPages.page(session.inkKey, info.id) ?: session.readPage(info.id) ?: continue
            val blocks = page.itemsList.filter { it.hasText() }.map { it.text }
                .sortedWith(compareBy({ it.frame.y }, { it.frame.x }))
            for (block in blocks) {
                // Numbers go on while numbered paragraphs follow each other at the same indent.
                val counts = IntArray(32)
                for ((p, para) in block.paragraphsList.withIndex()) {
                    val words = if (markdown) markdownWords(para.runsList) else para.runsList.joinToString("") { it.text }.replace("\r", "")
                    val joins = p == 0 && block.flows && block.mid && out.isNotEmpty()
                    // A new typed box starts after an empty line; one that goes on from the page before
                    // starts on the next line, as its next paragraph.
                    val newBox = p == 0 && !block.flows
                    val listLine = para.list != LK.NONE || (markdown && TYPED_LIST.containsMatchIn(words))
                    val blank = para.list == LK.NONE && words.isBlank()
                    // In Markdown, two written lines that touch would run together.
                    val touches = markdown && !joins && !newBox && !lastBlank && !blank
                    if (!joins && out.isNotEmpty()) {
                        if (touches && !(listLine && lastList)) out.append("  ")
                        out.append(if (newBox) "\n\n" else "\n")
                    }
                    if (!joins) {
                        lastBlank = blank
                        lastList = listLine
                    } else if (!blank) {
                        lastBlank = false
                    }
                    val level = para.indent.coerceIn(0, counts.size - 1)
                    if (para.list != LK.NUMBER) {
                        for (k in level until counts.size) counts[k] = 0
                    } else {
                        for (k in level + 1 until counts.size) counts[k] = 0
                    }
                    if (joins) {
                        out.append(words)
                        continue
                    }
                    out.append("    ".repeat(level))
                    when (para.list) {
                        LK.BULLET -> out.append(if (markdown) "- " else "• ")
                        LK.NUMBER -> out.append("${++counts[level]}. ")
                        LK.CHECKBOX -> out.append(
                            if (markdown) (if (para.checked) "- [x] " else "- [ ] ") else (if (para.checked) "[x] " else "[ ] "),
                        )
                        // A line of only "-" or "=" right under words would make them a heading.
                        else -> if (touches && UNDERLINE.matches(words)) out.append("\\")
                    }
                    out.append(words)
                }
            }
        }
        if (out.isNotEmpty()) out.append("\n")
        return out.toString()
    }

    /** A typed line that Markdown reads as a list line. */
    private val TYPED_LIST = Regex("^\\s*(?:[-+]|\\d+[.)])\\s")

    /** A typed line that Markdown reads as the underline of a heading. */
    private val UNDERLINE = Regex("\\s*(?:-+|=+)\\s*")

    /** What can stand before a "#" or ">" that Markdown still reads as the start of a line. */
    private val LINE_START = Regex("\\s*(?:(?:[-+*]|\\d+[.)])\\s+)*")

    /**
     * A paragraph's words for a Markdown file: Markdown's own marks in the words are kept as
     * words (a "\\" in front, only where Markdown would read the mark as one), and bold and
     * italic stretches get "**" and "*" around them, with any spaces at their ends kept outside
     * the marks so Markdown reads them.
     */
    private fun markdownWords(runs: List<com.atlvscw.slivernotes.proto.Run>): String {
        // Runs next to each other with the same bold and italic are one stretch.
        val stretches = ArrayList<Pair<String, String>>()
        for (run in runs) {
            val mark = (if (run.bold) "**" else "") + (if (run.italic) "*" else "")
            val text = run.text.replace("\r", "")
            val last = stretches.lastOrNull()
            if (last != null && last.second == mark) {
                stretches[stretches.size - 1] = (last.first + text) to mark
            } else {
                stretches.add(text to mark)
            }
        }
        val out = StringBuilder()
        var before = ""
        for ((text, mark) in stretches) {
            val safe = markdownSafe(text, before)
            before = (before + text).substringAfterLast('\n')
            val core = safe.trim()
            if (mark.isEmpty() || core.isEmpty()) {
                out.append(safe)
                continue
            }
            val lead = safe.substring(0, safe.indexOf(core))
            val trail = safe.substring(safe.indexOf(core) + core.length)
            out.append(lead).append(mark).append(core).append(mark.reversed()).append(trail)
        }
        return out.toString()
    }

    /** [text] with a "\\" before each mark Markdown would act on; [before] is the line so far. */
    private fun markdownSafe(text: String, before: String): String {
        val out = StringBuilder(text.length + 8)
        // Past the last "](", "][" or "]:", a "[" cannot start a link.
        val lastLink = maxOf(text.lastIndexOf("]("), text.lastIndexOf("]["), text.lastIndexOf("]:"))
        for ((i, c) in text.withIndex()) {
            val prev = text.getOrNull(i - 1)
            val next = text.getOrNull(i + 1)
            val escape = when (c) {
                '`' -> true
                '\\' -> next == null || (next.code in 33..126 && !next.isLetterOrDigit())
                '*' -> prev == null || next == null || !prev.isWhitespace() || !next.isWhitespace() || lineStarts(text, i, before)
                '_' -> prev == null || next == null ||
                    !((prev.isLetterOrDigit() && next.isLetterOrDigit()) || (prev.isWhitespace() && next.isWhitespace())) ||
                    lineStarts(text, i, before)
                '[' -> {
                    val end = text.indexOf(']', i)
                    end < 0 || i < lastLink || end == text.length - 1 && before.isNotEmpty() ||
                        next == '[' || next == '^' || text.substring(i + 1, end).let { it == " " || it == "x" || it == "X" }
                }
                '<' -> next == null || next.isLetter() || next == '/' || next == '!' || next == '?'
                // "#1" is words; only "#" and a space make a heading.
                '#' -> lineStarts(text, i, before) && (text.substring(i).trimStart('#').firstOrNull()?.isWhitespace() ?: true)
                '>' -> lineStarts(text, i, before)
                else -> false
            }
            if (escape) out.append('\\')
            out.append(c)
        }
        return out.toString()
    }

    /** Whether [text]'s letter at [i] is the first on its line, or the first after a list mark. */
    private fun lineStarts(text: String, i: Int, before: String): Boolean {
        val from = text.lastIndexOf('\n', i - 1) + 1
        if (i - from > 24) return false
        val line = text.substring(from, i)
        return LINE_START.matches(if (from == 0) before + line else line)
    }

    /** Copies [made] into the one file Android's save screen made ([to]). */
    suspend fun copyInto(context: Context, made: Made, to: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(to, "wt")?.use { out ->
            made.file.inputStream().use { it.copyTo(out, 256 * 1024) }
        } ?: throw java.io.IOException("The place picked could not be written to")
        made.file.delete()
    }

    /**
     * Puts every file of [made] into the folder picked with Android's folder screen ([tree]),
     * each under its own name (Android adds " (1)" when the folder already has one). A failure
     * or a cancel takes out the files already put there, so nothing half done is left.
     */
    suspend fun copyIntoFolder(context: Context, made: List<Made>, tree: Uri) {
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val placed = ArrayList<Uri>()
        var done = false
        try {
            withContext(Dispatchers.IO) {
                for (m in made) {
                    val doc = DocumentsContract.createDocument(resolver, folder, m.mime, m.file.name)
                        ?: throw java.io.IOException("A file could not be made in the folder picked")
                    placed += doc
                    resolver.openOutputStream(doc, "wt")?.use { out ->
                        m.file.inputStream().use { it.copyTo(out, 256 * 1024) }
                    } ?: throw java.io.IOException("The folder picked could not be written to")
                    m.file.delete()
                }
            }
            done = true
        } finally {
            if (!done) {
                withContext(NonCancellable + Dispatchers.IO) {
                    for (doc in placed) runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                }
            }
        }
    }

    /** Android's share screen with [made]: one file, or several at once. */
    fun share(context: Context, made: List<Made>) {
        if (made.isEmpty()) return
        val uris = ArrayList(made.map { FileProvider.getUriForFile(context, context.packageName + ".files", it.file) })
        val types = made.map { it.mime }.distinct()
        val type = types.singleOrNull() ?: if (types.all { it.startsWith("image/") }) "image/*" else "*/*"
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.type = type
        val clip = android.content.ClipData.newRawUri(null, uris[0])
        for (u in uris.drop(1)) clip.addItem(android.content.ClipData.Item(u))
        send.clipData = clip
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null))
    }

    /**
     * Print (item 60): Android's print screen with the note's pages, each made exactly as a PDF
     * export page (item 61), so everything prints where it sits. The PDF is made once, the first
     * time the print screen asks for it, and given to it at the pages' own sizes; Sliver never
     * resizes a page. [context] must be the activity. [onFinish] runs when the print screen is
     * gone (a note opened just to print is closed there).
     */
    fun print(context: Context, session: NoteSession, onFinish: () -> Unit) {
        val manager = context.getSystemService(PrintManager::class.java)
        if (manager == null) {
            onFinish()
            return
        }
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val dir = File(app.cacheDir, "print")
        val pdf = File(dir, "print.pdf")
        val name = NoteExport.fileName(session.title, "pdf").removeSuffix(".pdf")
        val adapter = object : PrintDocumentAdapter() {
            var making: Job? = null

            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal,
                callback: PrintDocumentAdapter.LayoutResultCallback,
                extras: Bundle?,
            ) {
                if (cancellationSignal.isCanceled) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder("$name.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(session.pages.size)
                    .build()
                // The pages never change with the paper picked: each keeps its own size.
                callback.onLayoutFinished(info, oldAttributes == null)
            }

            override fun onWrite(
                pages: Array<out PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal,
                callback: PrintDocumentAdapter.WriteResultCallback,
            ) {
                val job = scope.launch {
                    try {
                        if (!pdf.exists()) {
                            withContext(Dispatchers.IO) {
                                dir.deleteRecursively()
                                dir.mkdirs()
                            }
                            if (!NoteExport.pdf(app, session, null, pdf) { _, _ -> }) {
                                callback.onWriteFailed("The note could not be made ready to print.")
                                return@launch
                            }
                        }
                        withContext(Dispatchers.IO) {
                            FileOutputStream(destination.fileDescriptor).use { out ->
                                pdf.inputStream().use { it.copyTo(out, 256 * 1024) }
                            }
                        }
                        // Every page is written; the print screen picks the ones asked for.
                        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        callback.onWriteCancelled()
                    } catch (e: Exception) {
                        Log.w("SliverNotes", "Print could not be made", e)
                        callback.onWriteFailed("The note could not be made ready to print.")
                    }
                }
                making = job
                cancellationSignal.setOnCancelListener { job.cancel() }
            }

            override fun onFinish() {
                making?.cancel()
                scope.launch(NonCancellable) {
                    withContext(Dispatchers.IO) { dir.deleteRecursively() }
                    onFinish()
                    scope.cancel()
                }
            }
        }
        try {
            manager.print(name, adapter, null)
        } catch (e: Exception) {
            Log.w("SliverNotes", "The print screen could not be opened", e)
            scope.cancel()
            onFinish()
        }
    }
}
