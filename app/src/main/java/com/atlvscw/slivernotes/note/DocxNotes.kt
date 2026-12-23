package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.proto.Image
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.proto.Paragraph
import com.atlvscw.slivernotes.proto.Rect
import com.atlvscw.slivernotes.proto.Run
import com.atlvscw.slivernotes.proto.TextBlock
import com.atlvscw.slivernotes.storage.Docs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A .docx opened as a note (item 712; the designer): its words become the typing of a new note
 * with their look kept, on pages of the file's own size, margins and page color with a blank
 * template; its page header turns the note's header on; each picture lands where it sits in the
 * words, at its size in the file, with room left for it in the typing. One text runs from page
 * to page the way typing does; a page break in the file starts a new page. A font is shown in
 * the added font of that name, or else in the built-in font saved under that name (Docx
 * settings), or else in the Default font. The .docx itself is only read, never changed.
 */
object DocxNotes {

    /** Makes the note in the folder [parentDocId] and returns its document ID. Not on the main thread's time: it waits. */
    suspend fun create(context: Context, tree: Uri, parentDocId: String, source: Uri, nameFont: String?): String {
        val app = context.applicationContext
        val doc = withContext(Dispatchers.IO) {
            val input = app.contentResolver.openInputStream(source) ?: throw IOException("Cannot read $source")
            DocxRead.read(input)
        }
        val pics = HashMap<String, PreparedPicture>()
        for ((entry, bytes) in doc.files) prepare(app, entry, bytes)?.let { pics[entry] = it }
        val title = titleOf(app, source)
        return withContext(NoteIO.dispatcher) {
            val free = NoteDocs.uniqueTitle(app, tree, parentDocId, title)
            val docId = NoteDocs.createFile(app, tree, parentDocId, free)
            val uri = NoteDocs.uri(tree, docId)
            try {
                write(app, uri, doc, pics, nameFont)
                if (!NoteDocs.isValidNote(app, uri)) throw IOException("The new note did not check out")
                docId
            } catch (e: Exception) {
                Docs.delete(app, tree, docId)
                throw e
            }
        }
    }

    /** The note's name: the file's own, without its ending; "Title" when it has none. */
    private fun titleOf(context: Context, source: Uri): String {
        val name = NoteDocs.displayName(context, source) ?: ""
        val bare = if (name.lowercase(Locale.ROOT).endsWith(".docx")) name.dropLast(5) else name
        return bare.filterNot { it in "/\\:*?\"<>|\n\r\t" }.trim().take(50).trim().ifEmpty { PictureNotes.TITLE }
    }

    /** One of the file's pictures made ready for a note; null for a kind the app cannot show. */
    private suspend fun prepare(context: Context, entry: String, bytes: ByteArray): PreparedPicture? {
        val ext = entry.substringAfterLast('.', "").lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(5)
        val tmp = File(context.cacheDir, "docx_in/${NoteFormat.sha256(bytes)}.${ext.ifEmpty { "bin" }}")
        return try {
            withContext(Dispatchers.IO) {
                tmp.parentFile?.mkdirs()
                tmp.writeBytes(bytes)
            }
            Pictures.prepare(context, Uri.fromFile(tmp))
        } catch (_: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    /** A picture's place in a text: where its room starts and where the room's last line starts. */
    private class Gap(val start: Int, val last: Int, val sha: String?, val w: Float, val h: Float, val align: Docx.Align, val indent: Int)

    /** One page of the note as it is being made. */
    private class Made(val items: List<Item>)

    private fun write(context: Context, uri: Uri, doc: DocxRead.Doc, pics: Map<String, PreparedPicture>, nameFont: String?) {
        val pageW = doc.pageW.takeIf { it.isFinite() }?.coerceIn(72f, 3600f) ?: NoteFormat.LETTER_WIDTH.toFloat()
        val pageH = doc.pageH.takeIf { it.isFinite() }?.coerceIn(72f, 3600f) ?: NoteFormat.LETTER_HEIGHT.toFloat()
        fun margin(v: Float) = if (v.isFinite()) v.coerceIn(0f, 3f * PageSetup.INCH) else PageSetup.INCH
        val top = margin(doc.top)
        val bottom = margin(doc.bottom)
        val left = margin(doc.left)
        val right = margin(doc.right)
        val setup = PageSetup(
            top = top,
            bottom = bottom,
            left = left,
            right = right,
            equal = left == right && top == bottom,
            tab = doc.tab.coerceIn(PageSetup.INCH / 10f, 2f * PageSetup.INCH),
            spacing = doc.spacing.coerceIn(1f, 3f),
            header = doc.header,
            headerName = doc.headerName.take(100),
            headerSkipFirst = doc.headerSkipFirst,
        )
        val on = TypedText.On(pageW, pageH, setup)
        val frame = TypedText.marginFrame(on)
        // How far down a page typing may go, as the typing itself counts it.
        val room = (pageH - setup.bottom - frame.y).let { if (it >= 24f) it else max(24f, pageH - frame.y) }

        // The file's font names as the app's fonts. A font the user added is looked for first,
        // by its name, so a file written in it shows in it even when one of the three built-in
        // fonts is saved under that same name (Docx settings); then the built-in fonts' names.
        // Names are matched without capitals, spaces or a closing "Regular".
        val settings = com.atlvscw.slivernotes.storage.AppSettings(context)
        val added = com.atlvscw.slivernotes.storage.FontStore(context).list()
        fun plain(name: String): String =
            name.trim().lowercase(Locale.ROOT).removeSuffix("regular").filter { it.isLetterOrDigit() }
        val builtIn = mapOf(
            plain(settings.docxFontDefault) to "Default",
            plain(settings.docxFontSerif) to "Serif",
            plain(settings.docxFontMono) to "Mono",
        )
        val usedFonts = HashMap<String, File>()
        fun fontId(name: String): String {
            val key = plain(name)
            if (key.isEmpty()) return TypedText.DEFAULT_FONT
            val font = added.firstOrNull { plain(it.name) == key }
            if (font != null) {
                usedFonts[font.id] = font.file
                return font.id
            }
            return builtIn[key] ?: TypedText.DEFAULT_FONT
        }
        fun runOf(r: DocxRead.Run): Run = Run.newBuilder()
            .setText(r.text.replace('\n', ' '))
            .setFont(fontId(r.font))
            .setSize(r.size)
            .setColor(r.color or BLACK)
            .setBold(r.bold)
            .setItalic(r.italic)
            .setUnderline(r.underline)
            .setStrike(r.strike)
            .build()

        // The empty lines that hold a picture's room are plain lines in the Default font.
        val gapLook = TypedText.Style(TypedText.DEFAULT_FONT, GAP_SIZE, BLACK)
        val gapRun = Run.newBuilder().setText("").setFont(gapLook.font).setSize(gapLook.size).setColor(gapLook.color).build()
        // How tall one such line is on the page, measured on the typing's own layout: eleven
        // lines against one.
        fun emptyLines(n: Int): Float {
            val block = TextBlock.newBuilder().setFrame(Rect.newBuilder())
            for (i in 0 until n) block.addParagraphs(Paragraph.newBuilder().addRuns(gapRun))
            return TypedText.height(TypedText.item(NoteFormat.newItemId(), null, TypedText.rich(block.build())), on)
        }
        val measured = (emptyLines(11) - emptyLines(1)) / 10f
        val per = max(1f, if (measured > 0f) measured else TypedText.lineHeight(gapLook, setup) * setup.spacing)
        val mostLines = max(1, floor(room / per).toInt() - 1)

        // The words, in parts: a page break in the file starts a new part, and a new page.
        class Part(val paras: ArrayList<Paragraph> = ArrayList(), val gaps: ArrayList<Gap> = ArrayList(), var length: Int = 0)
        val parts = ArrayList<Part>()
        var part = Part()
        val letters = HashMap<Triple<String, Int, Int>, Int>()
        fun add(p: Paragraph, chars: Int) {
            // Each paragraph is one line of the text, with a line break between two.
            if (part.paras.isNotEmpty()) part.length++
            part.paras.add(p)
            part.length += chars
        }
        for (p in doc.paras.ifEmpty { listOf(DocxRead.Para(emptyList(), Docx.Align.Left, 0, Docx.ListKind.None, false, false, false)) }) {
            if (p.pageBreak && part.paras.isNotEmpty()) {
                parts.add(part)
                part = Part()
            }
            val picture = p.picture
            if (picture != null) {
                val ready = pics[picture.entry]
                // The size in the file; a file that does not say shows the picture at its own size.
                var w = picture.w
                var h = picture.h
                if (!(w > 0f && h > 0f)) {
                    if (ready == null) continue
                    w = ready.width * 0.75f
                    h = ready.height * 0.75f
                }
                val indent = p.indent * setup.tab
                val widest = max(36f, frame.w - indent)
                val scale = min(1f, min(widest / w, mostLines * per / h))
                w *= scale
                h *= scale
                val lines = ceil(h / per).toInt().coerceIn(1, mostLines)
                val start = part.length + (if (part.paras.isNotEmpty()) 1 else 0)
                for (n in 0 until lines) add(Paragraph.newBuilder().addRuns(gapRun).build(), 0)
                part.gaps.add(Gap(start, part.length, ready?.sha, w, h, p.align, p.indent))
                continue
            }
            val runs = p.runs.filter { it.text.isNotEmpty() }.ifEmpty { p.runs.take(1) }
            val b = Paragraph.newBuilder()
            var chars = 0
            for (r in runs) {
                val run = runOf(r)
                b.addRuns(run)
                chars += run.text.length
                if (run.text.isNotEmpty()) {
                    val key = Triple(run.font, run.size.roundToInt(), run.color)
                    letters[key] = (letters[key] ?: 0) + run.text.length
                }
            }
            if (runs.isEmpty()) b.addRuns(gapRun)
            b.setAlign(
                when (p.align) {
                    Docx.Align.Center -> Paragraph.Align.CENTER
                    Docx.Align.Right -> Paragraph.Align.RIGHT
                    Docx.Align.Justify -> Paragraph.Align.JUSTIFY
                    Docx.Align.Left -> Paragraph.Align.LEFT
                },
            )
            b.setIndent(p.indent.coerceIn(0, 8))
            b.setList(
                when (p.list) {
                    Docx.ListKind.Bullet -> Paragraph.ListKind.BULLET
                    Docx.ListKind.Number -> Paragraph.ListKind.NUMBER
                    Docx.ListKind.Check -> Paragraph.ListKind.CHECKBOX
                    Docx.ListKind.None -> Paragraph.ListKind.NONE
                },
            )
            b.setChecked(p.checked)
            b.setHanging(p.hanging)
            add(b.build(), chars)
        }
        parts.add(part)

        // Added fonts are read before anything is measured, so the lines break as they will show.
        if (usedFonts.isNotEmpty()) {
            val probe = Paragraph.newBuilder()
            for (id in usedFonts.keys) probe.addRuns(Run.newBuilder().setFont(id))
            TypedFonts.readyNow(listOf(Item.newBuilder().setText(TextBlock.newBuilder().addParagraphs(probe)).build())) { usedFonts[it] }
        }

        // Each part is cut into pages where a page is full, the way typing runs on to the next
        // page. A picture's room is never cut in two: it goes to the next page whole.
        val pages = ArrayList<Made>()
        for (one in parts) {
            val all = TextBlock.newBuilder().addAllParagraphs(one.paras).setFrame(Rect.newBuilder()).build()
            var rest = TypedText.rich(all)
            var gaps: List<Gap> = one.gaps
            var flows = false
            var mid = false
            while (true) {
                var at = if (pages.size >= MAX_PAGES) -1 else TypedText.fitAtFast(rest, on, mid)
                if (at >= 0) {
                    val cutGap = gaps.firstOrNull { it.start < at && at <= it.last }
                    if (cutGap != null && cutGap.start > 0) at = cutGap.start
                }
                val last = at <= 0
                val cut = if (last) null else TypedText.cut(rest, at)
                val head = cut?.head ?: rest
                val item = TypedText.item(NoteFormat.newItemId(), null, head, flows, mid)
                val items = ArrayList<Item>()
                items.add(item)
                for (g in gaps) {
                    if (!last && g.start >= at) continue
                    val sha = g.sha ?: continue
                    val y = frame.y + (TypedText.cursorBar(item, g.start, on)?.get(1) ?: 0f)
                    val inset = g.indent * setup.tab
                    val x = when (g.align) {
                        Docx.Align.Center -> frame.x + (frame.w - g.w) / 2f
                        Docx.Align.Right -> frame.x + frame.w - g.w
                        else -> frame.x + min(inset, max(0f, frame.w - g.w))
                    }
                    val image = Image.newBuilder()
                        .setAsset(sha)
                        .setFrame(Rect.newBuilder().setX(x).setY(y).setW(g.w).setH(g.h))
                        .setCrop(Rect.newBuilder().setX(0f).setY(0f).setW(1f).setH(1f))
                        .build()
                    items.add(Item.newBuilder().setId(NoteFormat.newItemId()).setImage(image).build())
                }
                pages.add(Made(items))
                if (cut == null) break
                rest = cut.tail
                gaps = gaps.filter { it.start >= at }.map { Gap(it.start - at, it.last - at, it.sha, it.w, it.h, it.align, it.indent) }
                flows = true
                mid = cut.mid
            }
        }

        val bytes = pages.map { Page.newBuilder().setFormatVersion(NoteFormat.FORMAT_VERSION).addAllItems(it.items).build().toByteArray() }
        val ids = bytes.map { NoteFormat.newPageId() }
        val hashes = bytes.map { NoteFormat.sha256(it) }
        val pageColor = String.format(Locale.US, "#%08X", (doc.pageColor ?: WHITE) or BLACK)
        val lineColor = NewNoteLook.current.lineColor
        val manifest = Manifest.newNote(NoteDocs.writer(context), ids[0], hashes[0])
        manifest.nameFont = nameFont
        manifest.nameColor = NameStart.color
        val json = manifest.json
        json.put("pageSize", org.json.JSONObject().put("width", pageW.toDouble()).put("height", pageH.toDouble()))
        json.put("defaults", org.json.JSONObject().put("template", TEMPLATE).put("pageColor", pageColor).put("lineColor", lineColor))
        manifest.pageSetup = setup
        val entries = org.json.JSONArray()
        for (i in ids.indices) {
            entries.put(
                Manifest.newPageEntry(ids[i], hashes[i])
                    .put("width", pageW.toDouble()).put("height", pageH.toDouble())
                    .put("template", TEMPLATE).put("pageColor", pageColor).put("lineColor", lineColor),
            )
        }
        json.put("pages", entries)
        // New typing in the note starts in the look most of the file's words are in.
        letters.maxByOrNull { it.value }?.key?.let { (font, size, color) ->
            manifest.typing = TypingPick(font, size.coerceIn(1, 64), color)
        }
        val shown = pages.flatMap { it.items }.filter { it.hasImage() }.map { it.image.asset }.toSet()
        val used = pics.values.filter { it.sha in shown }.distinctBy { it.sha }
        for (pic in used) manifest.addImageAsset(pic.sha, pic.mime, pic.bytes, pic.width, pic.height)
        // The note keeps its own copy of each added font its words use.
        val fonts = usedFonts.filter { it.value.isFile }.map { (id, file) ->
            val mime = if (file.extension.lowercase(Locale.US) == "otf") "font/otf" else "font/ttf"
            Triple(id.removePrefix("asset:"), mime, file)
        }
        for ((sha, mime, file) in fonts) manifest.addFontAsset(sha, mime, file.length())

        val pfd = context.contentResolver.openFileDescriptor(uri, "rwt") ?: throw IOException("Cannot write $uri")
        pfd.use {
            FileOutputStream(it.fileDescriptor).use { fos ->
                val bos = BufferedOutputStream(fos, 256 * 1024)
                val zw = ZipWriter(bos)
                zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                for (n in ids.indices) zw.addDeflated(NoteFormat.pageEntry(ids[n]), bytes[n])
                for (pic in used) zw.addStoredFile("assets/${pic.sha}.${NoteFormat.assetExtension(pic.mime)}", pic.file)
                for ((sha, mime, file) in fonts) zw.addStoredFile("assets/$sha.${NoteFormat.assetExtension(mime)}", file)
                zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
                zw.finish()
                bos.flush()
                fos.channel.truncate(fos.channel.position())
                fos.fd.sync()
            }
        }
    }

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val TEMPLATE = "blank"

    /** The size of the empty lines that hold a picture's room, in points. */
    private const val GAP_SIZE = 12f

    /** A file's words never make more pages than this; what is left stays on the last one. */
    private const val MAX_PAGES = 5000
}
