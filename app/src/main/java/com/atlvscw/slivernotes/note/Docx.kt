package com.atlvscw.slivernotes.note

import java.io.OutputStream
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * Writes typed text as a .docx file (item 702): a zip of plain XML files, made with what the
 * system already has, so no library. The typing itself is not touched; what is given here is a
 * plain list of paragraphs read from the note. Kept over: the page's size, the margins, the Tab
 * distance, the line spacing, the page color, the page header, and for the words their font, size, color, bold,
 * italic, underline and strikethrough, alignment, indents, bullets, numbers and checklists.
 * Handwriting, pictures and stickers are not text and are left out.
 */
object Docx {
    const val MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    enum class Align { Left, Center, Right, Justify }
    enum class ListKind { None, Bullet, Number, Check }

    /** A stretch of letters with one look. [color] is #AARRGGBB; the see-through part is not kept. */
    class Run(
        val text: String,
        val font: String,
        val size: Float,
        val color: Int,
        val bold: Boolean,
        val italic: Boolean,
        val underline: Boolean,
        val strike: Boolean,
    )

    /** One paragraph. [pageBreak]: it starts a new page, as it did in the note. */
    class Para(
        val runs: MutableList<Run>,
        val align: Align = Align.Left,
        val indent: Int = 0,
        val list: ListKind = ListKind.None,
        val checked: Boolean = false,
        val hanging: Boolean = false,
        val pageBreak: Boolean = false,
    )

    /**
     * What the properties box set for a file (the designer): its title, author, who changed it
     * last, its template's name, when it was made and changed (the clock's time in milliseconds),
     * when it was last printed (null: left blank; for made and changed, null: the note's own time), the total editing time in whole minutes, the
     * revision number, and whether the page color is kept or the page saved white.
     */
    class Props(
        val title: String,
        val author: String,
        val lastModifiedBy: String,
        val template: String,
        val created: Long?,
        val modified: Long?,
        val lastPrinted: Long?,
        val minutes: Int,
        val revision: Int,
        val keepPageColor: Boolean,
    )

    /**
     * The whole file. Sizes are in points; [pageColor] is #AARRGGBB, null for a white page.
     * [header]: the page header's name (it may be empty) in the look the header is written in,
     * null for no header; the page number follows the name. [headerSkipFirst]: none on page 1.
     */
    class Doc(
        val title: String,
        val paras: List<Para>,
        val pageW: Float,
        val pageH: Float,
        val top: Float,
        val bottom: Float,
        val left: Float,
        val right: Float,
        val tab: Float,
        val spacing: Float,
        val pageColor: Int?,
        val header: Run? = null,
        val headerSkipFirst: Boolean = false,
        /** What the properties box set; null: only the title and the time of saving are written. */
        val props: Props? = null,
        /** When the note itself was made and last changed, used where the properties box set no time. */
        val noteCreated: Long? = null,
        val noteModified: Long? = null,
        /** A stand-in for a font by name, where it is not the usual one (see [standIn]). */
        val standIns: Map<String, String> = emptyMap(),
    )

    // The usual office fonts: the stand-ins named for the three built-in fonts (the designer).
    const val SANS = "Arial"
    const val SERIF = "Times New Roman"
    const val MONO = "Courier New"

    /**
     * The stand-in the file names for a font, for a reader that does not have the font itself
     * (the designer): an open look-alike for each of the three built-in fonts, and the usual
     * serif font for any font that was added.
     */
    private fun standIn(font: String): String = when (font) {
        SANS -> "Liberation Sans"
        SERIF -> "Liberation Serif"
        MONO -> "Liberation Mono"
        else -> SERIF
    }

    /** The deepest list level a .docx holds. */
    private const val LEVELS = 9

    // The list numbers the file's lists use; each run of numbered paragraphs gets its own from FIRST_COUNT on.
    private const val NUM_BULLET = 1
    private const val NUM_UNCHECKED = 2
    private const val NUM_CHECKED = 3
    private const val FIRST_COUNT = 4

    private const val W = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
    private const val R = "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
    private const val HEADER_ID = "rId5"
    private const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    /** Writes [doc] to [out] as a .docx, and closes it. */
    fun write(doc: Doc, out: OutputStream) {
        ZipOutputStream(out.buffered(64 * 1024)).use { zip ->
            fun entry(name: String, body: (Writer) -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                val w = zip.writer(Charsets.UTF_8)
                body(w)
                w.flush()
                zip.closeEntry()
            }
            entry("[Content_Types].xml") { it.write(contentTypes(doc)) }
            entry("_rels/.rels") { it.write(RELS) }
            entry("word/_rels/document.xml.rels") { it.write(documentRels(doc)) }
            if (doc.header != null) entry("word/header1.xml") { it.write(header(doc.header)) }
            entry("word/styles.xml") { it.write(STYLES) }
            entry("word/settings.xml") { it.write(settings(doc)) }
            var counts = 0
            entry("word/document.xml") { counts = document(doc, it) }
            entry("word/numbering.xml") { it.write(numbering(counts)) }
            entry("word/fontTable.xml") { it.write(fonts(doc)) }
            entry("docProps/core.xml") { it.write(core(doc)) }
            entry("docProps/app.xml") { it.write(app(doc)) }
        }
    }

    /** Points to the file's own measure, a twentieth of a point. */
    private fun twips(points: Float): Int = (points * 20f).roundToInt()

    private fun hex(color: Int): String = String.format(Locale.US, "%06X", color and 0xFFFFFF)

    /** [text] safe inside XML: its marks spelled out, and letters XML cannot hold taken out. */
    private fun esc(text: String): String {
        val out = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                c == '"' -> out.append("&quot;")
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    out.append(c).append(text[i + 1])
                    i++
                }
                c.isSurrogate() -> Unit
                c.code < 0x20 && c != '\t' && c != '\n' -> Unit
                c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    /** Writes word/document.xml; returns how many runs of numbered paragraphs it holds. */
    private fun document(doc: Doc, w: Writer): Int {
        w.write(HEAD)
        w.write("<w:document $W $R>")
        if (doc.pageColor != null) w.write("<w:background w:color=\"${hex(doc.pageColor)}\"/>")
        w.write("<w:body>")
        // Numbered paragraphs in a row count on; a written line that is not numbered ends the count,
        // and the next numbered one starts again at 1. Empty lines get no mark and do not count.
        var counts = 0
        var counting = false
        for (p in doc.paras) {
            val letters = p.runs.any { it.text.isNotEmpty() }
            val list = if (letters) p.list else ListKind.None
            if (letters) {
                if (list == ListKind.Number) {
                    if (!counting) counts++
                    counting = true
                } else {
                    counting = false
                }
            }
            val level = p.indent.coerceAtLeast(0)
            w.write("<w:p><w:pPr>")
            if (p.pageBreak) w.write("<w:pageBreakBefore/>")
            if (list != ListKind.None) {
                val num = when (list) {
                    ListKind.Bullet -> NUM_BULLET
                    ListKind.Check -> if (p.checked) NUM_CHECKED else NUM_UNCHECKED
                    else -> FIRST_COUNT + counts - 1
                }
                w.write("<w:numPr><w:ilvl w:val=\"${level.coerceAtMost(LEVELS - 1)}\"/><w:numId w:val=\"$num\"/></w:numPr>")
            }
            // Each indent step is one Tab. A list's words sit half a Tab past its mark; a hanging
            // paragraph's wrapped lines start one Tab in.
            val base = level * doc.tab
            if (list != ListKind.None) {
                w.write("<w:tabs><w:tab w:val=\"num\" w:pos=\"${twips(base + doc.tab / 2f)}\"/></w:tabs>")
            }
            // Line spacing: 240 is single.
            if (doc.spacing != 1f) {
                w.write("<w:spacing w:line=\"${(doc.spacing * 240f).roundToInt()}\" w:lineRule=\"auto\"/>")
            }
            when {
                list != ListKind.None -> {
                    w.write("<w:ind w:left=\"${twips(base + doc.tab / 2f)}\" w:hanging=\"${twips(doc.tab / 2f)}\"/>")
                }
                p.hanging -> w.write("<w:ind w:left=\"${twips(base + doc.tab)}\" w:hanging=\"${twips(doc.tab)}\"/>")
                level > 0 -> w.write("<w:ind w:left=\"${twips(base)}\"/>")
            }
            when (p.align) {
                Align.Center -> w.write("<w:jc w:val=\"center\"/>")
                Align.Right -> w.write("<w:jc w:val=\"right\"/>")
                Align.Justify -> w.write("<w:jc w:val=\"both\"/>")
                Align.Left -> Unit
            }
            // The look at the paragraph's end, so an empty line is as tall as it was.
            p.runs.lastOrNull()?.let { w.write(look(it)) }
            w.write("</w:pPr>")
            for (run in p.runs) {
                if (run.text.isEmpty()) continue
                w.write("<w:r>")
                w.write(look(run))
                // Tabs and line breaks inside a paragraph are their own marks in the file.
                var from = 0
                val text = run.text
                while (from <= text.length) {
                    val at = text.indexOfAny(charArrayOf('\t', '\n'), from).let { if (it < 0) text.length else it }
                    if (at > from) w.write("<w:t xml:space=\"preserve\">${esc(text.substring(from, at))}</w:t>")
                    if (at >= text.length) break
                    w.write(if (text[at] == '\t') "<w:tab/>" else "<w:br/>")
                    from = at + 1
                }
                w.write("</w:r>")
            }
            w.write("</w:p>")
        }
        val wide = doc.pageW > doc.pageH
        w.write("<w:sectPr>")
        if (doc.header != null) w.write("<w:headerReference w:type=\"default\" r:id=\"$HEADER_ID\"/>")
        w.write("<w:pgSz w:w=\"${twips(doc.pageW)}\" w:h=\"${twips(doc.pageH)}\"${if (wide) " w:orient=\"landscape\"" else ""}/>")
        w.write(
            "<w:pgMar w:top=\"${twips(doc.top)}\" w:right=\"${twips(doc.right)}\" w:bottom=\"${twips(doc.bottom)}\" " +
                "w:left=\"${twips(doc.left)}\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/>",
        )
        // A different first page with no header of its own: page 1 shows none.
        if (doc.header != null && doc.headerSkipFirst) w.write("<w:titlePg/>")
        w.write("</w:sectPr></w:body></w:document>")
        return counts
    }

    /** A run's look, as the file writes it. Sizes are kept in half points. */
    private fun look(run: Run): String {
        val font = esc(run.font)
        val half = (run.size * 2f).roundToInt().coerceAtLeast(2)
        return "<w:rPr><w:rFonts w:ascii=\"$font\" w:hAnsi=\"$font\" w:eastAsia=\"$font\" w:cs=\"$font\"/>" +
            (if (run.bold) "<w:b/><w:bCs/>" else "") +
            (if (run.italic) "<w:i/><w:iCs/>" else "") +
            (if (run.strike) "<w:strike/>" else "") +
            "<w:color w:val=\"${hex(run.color)}\"/>" +
            "<w:sz w:val=\"$half\"/><w:szCs w:val=\"$half\"/>" +
            (if (run.underline) "<w:u w:val=\"single\"/>" else "") +
            "</w:rPr>"
    }

    /**
     * word/header1.xml: the name and the page number at the top right, ending at the right margin,
     * half an inch from the top of the page. The number is a field the reader fills in on each page.
     */
    private fun header(name: Run): String {
        val look = look(name)
        val words = if (name.text.isEmpty()) "" else esc(name.text).replace('\t', ' ').replace('\n', ' ') + " "
        return HEAD +
            "<w:hdr $W><w:p><w:pPr><w:jc w:val=\"right\"/>$look</w:pPr>" +
            (if (words.isEmpty()) "" else "<w:r>$look<w:t xml:space=\"preserve\">$words</w:t></w:r>") +
            "<w:r>$look<w:fldChar w:fldCharType=\"begin\"/></w:r>" +
            "<w:r>$look<w:instrText xml:space=\"preserve\"> PAGE </w:instrText></w:r>" +
            "<w:r>$look<w:fldChar w:fldCharType=\"separate\"/></w:r>" +
            "<w:r>$look<w:t>1</w:t></w:r>" +
            "<w:r>$look<w:fldChar w:fldCharType=\"end\"/></w:r>" +
            "</w:p></w:hdr>"
    }

    /** word/settings.xml: how far Tab goes, and that the page color is shown. */
    private fun settings(doc: Doc): String = HEAD +
        "<w:settings $W>" +
        (if (doc.pageColor != null) "<w:displayBackgroundShape/>" else "") +
        "<w:defaultTabStop w:val=\"${twips(doc.tab).coerceAtLeast(1)}\"/>" +
        "<w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"15\"/></w:compat>" +
        "</w:settings>"

    /**
     * word/numbering.xml: the bullet list, the two checklist lists (not ticked and ticked), the
     * numbered list, and one use of the numbered list for each of the [counts] runs of numbered
     * paragraphs, each starting again at 1. Every paragraph sets its own indents.
     */
    private fun numbering(counts: Int): String {
        val out = StringBuilder(HEAD)
        out.append("<w:numbering $W>")
        fun marks(id: Int, mark: String) {
            out.append("<w:abstractNum w:abstractNumId=\"$id\"><w:multiLevelType w:val=\"hybridMultilevel\"/>")
            for (level in 0 until LEVELS) {
                out.append(
                    "<w:lvl w:ilvl=\"$level\"><w:start w:val=\"1\"/><w:numFmt w:val=\"bullet\"/>" +
                        "<w:lvlText w:val=\"$mark\"/><w:lvlJc w:val=\"left\"/></w:lvl>",
                )
            }
            out.append("</w:abstractNum>")
        }
        marks(0, "\u2022")
        marks(1, "\u2610")
        marks(2, "\u2611")
        out.append("<w:abstractNum w:abstractNumId=\"3\"><w:multiLevelType w:val=\"multilevel\"/>")
        for (level in 0 until LEVELS) {
            out.append(
                "<w:lvl w:ilvl=\"$level\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/>" +
                    "<w:lvlText w:val=\"%${level + 1}.\"/><w:lvlJc w:val=\"left\"/></w:lvl>",
            )
        }
        out.append("</w:abstractNum>")
        out.append("<w:num w:numId=\"$NUM_BULLET\"><w:abstractNumId w:val=\"0\"/></w:num>")
        out.append("<w:num w:numId=\"$NUM_UNCHECKED\"><w:abstractNumId w:val=\"1\"/></w:num>")
        out.append("<w:num w:numId=\"$NUM_CHECKED\"><w:abstractNumId w:val=\"2\"/></w:num>")
        for (n in 0 until counts) {
            out.append("<w:num w:numId=\"${FIRST_COUNT + n}\"><w:abstractNumId w:val=\"3\"/>")
            for (level in 0 until LEVELS) {
                out.append("<w:lvlOverride w:ilvl=\"$level\"><w:startOverride w:val=\"1\"/></w:lvlOverride>")
            }
            out.append("</w:num>")
        }
        out.append("</w:numbering>")
        return out.toString()
    }

    /** [text] on one line, safe inside XML. */
    private fun line(text: String): String = esc(text).replace('\t', ' ').replace('\n', ' ')

    /** docProps/core.xml: the file's title and what the properties box set; with no box, the time of saving. */
    private fun core(doc: Doc): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        val props = doc.props
        val now = Date()
        val created = format.format(if (props != null) Date(props.created ?: doc.noteCreated ?: now.time) else now)
        val modified = format.format(if (props != null) Date(props.modified ?: doc.noteModified ?: now.time) else now)
        return HEAD +
            "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
            "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<dc:title>${line(doc.title)}</dc:title>" +
            (if (props != null && props.author.isNotEmpty()) "<dc:creator>${line(props.author)}</dc:creator>" else "") +
            (if (props != null && props.lastModifiedBy.isNotEmpty()) "<cp:lastModifiedBy>${line(props.lastModifiedBy)}</cp:lastModifiedBy>" else "") +
            (if (props != null) "<cp:revision>${props.revision.coerceAtLeast(1)}</cp:revision>" else "") +
            (props?.lastPrinted?.let { "<cp:lastPrinted>${format.format(Date(it))}</cp:lastPrinted>" } ?: "") +
            "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$created</dcterms:created>" +
            "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">$modified</dcterms:modified>" +
            "</cp:coreProperties>"
    }

    /** docProps/app.xml: the template's name and the total editing time in minutes, when the box set them. */
    private fun app(doc: Doc): String {
        val props = doc.props ?: return APP
        return APP.replace(
            "<Application>",
            (if (props.template.isNotEmpty()) "<Template>${line(props.template)}</Template>" else "") +
                "<TotalTime>${props.minutes.coerceAtLeast(0)}</TotalTime><Application>",
        )
    }

    private fun contentTypes(doc: Doc): String = CONTENT_TYPES.replace(
        "</Types>",
        (if (doc.header != null) "<Override PartName=\"/word/header1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml\"/>" else "") + "</Types>",
    )

    private fun documentRels(doc: Doc): String = DOCUMENT_RELS.replace(
        "</Relationships>",
        (if (doc.header != null) "<Relationship Id=\"$HEADER_ID\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/header\" Target=\"header1.xml\"/>" else "") + "</Relationships>",
    )

    private const val CONTENT_TYPES = HEAD +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "<Override PartName=\"/word/fontTable.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.fontTable+xml\"/>" +
        "<Override PartName=\"/word/settings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml\"/>" +
        "<Override PartName=\"/word/numbering.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/>" +
        "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
        "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
        "</Types>"

    private const val RELS = HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>" +
        "</Relationships>"

    private const val DOCUMENT_RELS = HEAD +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings\" Target=\"settings.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering\" Target=\"numbering.xml\"/>" +
        "<Relationship Id=\"rId4\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/fontTable\" Target=\"fontTable.xml\"/>" +
        "</Relationships>"

    /** word/styles.xml: one plain style with no space before or after a paragraph; every run sets its own look. */
    private const val STYLES = HEAD +
        "<w:styles $W>" +
        "<w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/></w:rPr></w:rPrDefault>" +
        "<w:pPrDefault><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
        "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
        "</w:styles>"

    /** word/fontTable.xml: every font the words use, each with the stand-in a reader may use in its place. */
    private fun fonts(doc: Doc): String {
        val names = LinkedHashSet<String>()
        for (p in doc.paras) for (run in p.runs) names.add(run.font)
        val out = StringBuilder(HEAD)
        out.append("<w:fonts $W>")
        for (name in names) {
            out.append("<w:font w:name=\"${esc(name)}\"><w:altName w:val=\"${esc(doc.standIns[name] ?: standIn(name))}\"/></w:font>")
        }
        out.append("</w:fonts>")
        return out.toString()
    }

    private const val APP = HEAD +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
        "<Application>Sliver Notes</Application>" +
        "</Properties>"
}
