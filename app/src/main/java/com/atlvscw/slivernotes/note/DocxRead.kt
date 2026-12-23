package com.atlvscw.slivernotes.note

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Reads a .docx file (item 712), the other way round from [Docx]: a zip of plain XML files, read
 * with what the system already has, so no library. What comes back is a plain list of paragraphs
 * with each stretch of letters' own look, the page's size, margins, Tab distance, line spacing,
 * page color and page header, and the pictures with the place each sits at in the words.
 * Kept: font, size, color, bold, italic, underline, strikethrough, alignment, indents, bullets,
 * numbers, checklists, page breaks and pictures. A table's words come in row by row: each row
 * is one line, with a Tab between its boxes.
 * Footers, footnotes and comments are passed over.
 */
object DocxRead {

    /** A stretch of letters with one look. [font] is the font's name in the file; [color] is #AARRGGBB. */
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

    /** A picture: its file inside the .docx and its size on the page in points (0: not said). */
    class Picture(val entry: String, val w: Float, val h: Float)

    /**
     * One paragraph. [pageBreak]: it starts a new page. With [picture] it holds no words: it is
     * the place a picture sits at.
     */
    class Para(
        val runs: List<Run>,
        val align: Docx.Align,
        val indent: Int,
        val list: Docx.ListKind,
        val checked: Boolean,
        val hanging: Boolean,
        val pageBreak: Boolean,
        val picture: Picture? = null,
    )

    /** The whole file. Sizes are in points; [pageColor] is #AARRGGBB, null when the file sets none. */
    class Doc(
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
        val header: Boolean,
        val headerName: String,
        val headerSkipFirst: Boolean,
        /** The pictures' files, by their name inside the .docx. */
        val files: Map<String, ByteArray>,
    )

    /** The file is not a .docx this can read. */
    class NotDocxException(message: String) : IOException(message)

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    private const val REL_DOCUMENT = "/officeDocument"
    private const val DOCUMENT = "word/document.xml"

    // No file inside is read past these sizes; a .docx made to swell when unpacked is given up on.
    private const val MAX_XML = 96L * 1024 * 1024
    private const val MAX_PICTURE = 64L * 1024 * 1024
    private const val MAX_ALL = 384L * 1024 * 1024

    /** True when the zip at [input] holds a .docx's words. Reads only the names; closes [input]. */
    fun isDocx(input: InputStream): Boolean = try {
        ZipInputStream(input.buffered(64 * 1024)).use { zip ->
            var found = false
            var seen = 0
            while (!found && seen < 4096) {
                val e = zip.nextEntry ?: break
                seen++
                if (e.name == DOCUMENT) found = true
            }
            found
        }
    } catch (_: Exception) {
        false
    }

    /** Reads the .docx at [input] and closes it. */
    fun read(input: InputStream): Doc {
        val parts = HashMap<String, ByteArray>()
        var all = 0L
        ZipInputStream(input.buffered(64 * 1024)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.removePrefix("/")
                if (e.isDirectory || parts.containsKey(name)) continue
                val xml = name.endsWith(".xml") || name.endsWith(".rels")
                val picture = name.contains("/media/")
                if (!xml && !picture) continue
                val cap = if (xml) MAX_XML else MAX_PICTURE
                val bytes = readCapped(zip, cap) ?: continue
                all += bytes.size
                if (all > MAX_ALL) throw NotDocxException("The file is too big")
                parts[name] = bytes
            }
        }
        // The main file's own name, from the package's list; nearly always word/document.xml.
        val main = parts["_rels/.rels"]?.let { rels(it, "") }?.values
            ?.firstOrNull { it.type.endsWith(REL_DOCUMENT) && parts.containsKey(it.target) }?.target
            ?: DOCUMENT
        val body = parts[main] ?: throw NotDocxException("No words in the file")
        val dir = main.substringBeforeLast('/', "")
        val file = main.substringAfterLast('/')
        val links = parts[join(dir, "_rels/$file.rels")]?.let { rels(it, dir) } ?: emptyMap()

        val settings = Settings()
        parts[join(dir, "settings.xml")]?.let { parse(it, settings) }
        val theme = Theme()
        parts.keys.filter { it.startsWith(join(dir, "theme/")) && it.endsWith(".xml") }.minOrNull()
            ?.let { parse(parts.getValue(it), theme) }
        val styles = Styles()
        parts[join(dir, "styles.xml")]?.let { parse(it, styles) }
        val numbering = Numbering()
        parts[join(dir, "numbering.xml")]?.let { parse(it, numbering) }

        val tab = (settings.tab ?: 36f).coerceIn(7.2f, 144f)
        val reader = Body(styles, numbering, theme, links, tab)
        parse(body, reader)
        reader.finish()

        val sect = reader.sect
        var header = false
        var headerName = ""
        val headerPart = reader.headerId?.let { links[it]?.target }?.let { parts[it] }
        if (headerPart != null) {
            val h = Header()
            parse(headerPart, h)
            headerName = h.words.toString().replace('\n', ' ').replace('\t', ' ').trim()
            header = headerName.isNotEmpty() || h.pageNumber
        }

        val files = HashMap<String, ByteArray>()
        for (p in reader.out) {
            val entry = p.picture?.entry ?: continue
            parts[entry]?.let { files[entry] = it }
        }
        return Doc(
            paras = reader.out,
            pageW = sect?.w ?: 612f,
            pageH = sect?.h ?: 792f,
            top = sect?.top ?: 72f,
            bottom = sect?.bottom ?: 72f,
            left = sect?.left ?: 72f,
            right = sect?.right ?: 72f,
            tab = tab,
            spacing = reader.spacing(),
            pageColor = reader.pageColor,
            header = header,
            headerName = headerName,
            headerSkipFirst = header && sect?.titlePage == true,
            files = files,
        )
    }

    /** The rest of the zip's open file, or null when it is longer than [cap]. */
    private fun readCapped(zip: ZipInputStream, cap: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = zip.read(buf)
            if (n < 0) break
            total += n
            if (total > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** [target] as a name inside the zip, counted from the folder [dir]. */
    private fun join(dir: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = ArrayList<String>()
        if (dir.isNotEmpty()) parts.addAll(dir.split('/'))
        for (p in target.split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(p)
            }
        }
        return parts.joinToString("/")
    }

    private fun parse(bytes: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        // Nothing outside the file is ever fetched. A parser that does not know a switch never did.
        val never = listOf(
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        )
        for (name in never) {
            try {
                factory.setFeature(name, false)
            } catch (_: Exception) {
            }
        }
        factory.newSAXParser().parse(InputSource(ByteArrayInputStream(bytes)), handler)
    }

    /** An attribute by its plain name, whichever way the parser names it. */
    private fun Attributes.w(name: String): String? = getValue(W, name) ?: getValue("w:$name") ?: plain(name)
    private fun Attributes.r(name: String): String? = getValue(R, name) ?: getValue("r:$name")
    private fun Attributes.plain(name: String): String? = getValue("", name) ?: getValue(name)

    /** A switch like bold: there with no value, it is on. */
    private fun Attributes.on(): Boolean = when (w("val")?.lowercase()) {
        "0", "false", "off" -> false
        else -> true
    }

    private fun twips(text: String?): Float? = text?.trim()?.toFloatOrNull()?.div(20f)

    // ---- The package's links ----

    private class Link(val type: String, val target: String)

    private fun rels(bytes: ByteArray, dir: String): Map<String, Link> {
        val out = HashMap<String, Link>()
        try {
            parse(
                bytes,
                object : DefaultHandler() {
                    override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
                        if (name(localName, qName) != "Relationship") return
                        val id = a.plain("Id") ?: return
                        val target = a.plain("Target") ?: return
                        if (a.plain("TargetMode").equals("External", ignoreCase = true)) return
                        out[id] = Link(a.plain("Type") ?: "", join(dir, target))
                    }
                },
            )
        } catch (_: Exception) {
        }
        return out
    }

    private fun name(localName: String?, qName: String?): String =
        if (!localName.isNullOrEmpty()) localName else (qName ?: "").substringAfter(':')

    // ---- Looks ----

    /** The look settings one place gives; null: it does not say. */
    private class RunLook {
        var font: String? = null
        var size: Float? = null
        var color: Int? = null
        var bold: Boolean? = null
        var italic: Boolean? = null
        var underline: Boolean? = null
        var strike: Boolean? = null
        var style: String? = null

        /** This look with [over]'s settings on top. */
        fun with(over: RunLook?): RunLook {
            if (over == null) return this
            val out = RunLook()
            out.font = over.font ?: font
            out.size = over.size ?: size
            out.color = over.color ?: color
            out.bold = over.bold ?: bold
            out.italic = over.italic ?: italic
            out.underline = over.underline ?: underline
            out.strike = over.strike ?: strike
            return out
        }

        /** Takes one setting inside a run's settings. */
        fun take(local: String, a: Attributes) {
            when (local) {
                "rFonts" -> {
                    val named = a.w("ascii") ?: a.w("hAnsi") ?: a.w("cs") ?: a.w("eastAsia")
                    val themed = a.w("asciiTheme") ?: a.w("hAnsiTheme")
                    if (named != null) {
                        font = named
                    } else if (themed != null) {
                        font = if (themed.startsWith("major")) THEME_MAJOR else THEME_MINOR
                    }
                }
                "sz" -> a.w("val")?.trim()?.toFloatOrNull()?.let { if (it > 0f) size = it / 2f }
                "color" -> {
                    val v = a.w("val")?.trim() ?: return
                    color = if (v.length == 6) v.toIntOrNull(16)?.let { 0xFF000000.toInt() or it } ?: BLACK else BLACK
                }
                "b" -> bold = a.on()
                "i" -> italic = a.on()
                "strike", "dstrike" -> strike = a.on()
                "u" -> underline = a.w("val")?.lowercase() != "none"
                "rStyle" -> style = a.w("val")
            }
        }
    }

    private class ParaLook {
        var align: Docx.Align? = null
        var left: Float? = null
        var hanging: Float? = null
        var firstLine: Float? = null
        var numId: Int? = null
        var level: Int? = null
        var line: Float? = null
        var pageBreak: Boolean? = null
        var style: String? = null

        fun with(over: ParaLook?): ParaLook {
            if (over == null) return this
            val out = ParaLook()
            out.align = over.align ?: align
            out.left = over.left ?: left
            // A hanging indent and a first line indent are one setting said two ways.
            if (over.hanging != null || over.firstLine != null) {
                out.hanging = over.hanging
                out.firstLine = over.firstLine
            } else {
                out.hanging = hanging
                out.firstLine = firstLine
            }
            out.numId = over.numId ?: numId
            out.level = over.level ?: level
            out.line = over.line ?: line
            out.pageBreak = over.pageBreak ?: pageBreak
            return out
        }

        /** Takes one setting inside a paragraph's settings; [parent] is the element it sits in. */
        fun take(local: String, parent: String, a: Attributes) {
            if (parent == "numPr") {
                when (local) {
                    "numId" -> numId = a.w("val")?.trim()?.toIntOrNull()
                    "ilvl" -> level = a.w("val")?.trim()?.toIntOrNull()
                }
                return
            }
            if (parent != "pPr") return
            when (local) {
                "jc" -> align = when (a.w("val")?.lowercase()) {
                    "center" -> Docx.Align.Center
                    "right", "end" -> Docx.Align.Right
                    "both", "distribute" -> Docx.Align.Justify
                    else -> Docx.Align.Left
                }
                "ind" -> {
                    (twips(a.w("left")) ?: twips(a.w("start")))?.let { left = it }
                    twips(a.w("hanging"))?.let { hanging = it }
                    twips(a.w("firstLine"))?.let { firstLine = it }
                }
                "spacing" -> {
                    val v = a.w("line")?.trim()?.toFloatOrNull() ?: return
                    val rule = a.w("lineRule")?.lowercase()
                    // Only spacing counted in lines is kept; a set height in points is not.
                    if (rule == null || rule == "auto") line = v / 240f
                }
                "pageBreakBefore" -> pageBreak = a.on()
                "pStyle" -> style = a.w("val")
            }
        }
    }

    private const val BLACK = 0xFF000000.toInt()
    private const val THEME_MINOR = "\u0000minor"
    private const val THEME_MAJOR = "\u0000major"

    /** Where a run's settings count: right under one of these. */
    private val RUN_HOMES = setOf("r", "pPr", "style", "rPrDefault")

    /** A handler that keeps the names of the elements it is inside of. */
    private abstract class Tree : DefaultHandler() {
        val path = ArrayList<String>()
        fun parent(up: Int = 1): String = path.getOrNull(path.size - up) ?: ""

        final override fun startElement(uri: String?, localName: String?, qName: String?, atts: Attributes) {
            val local = name(localName, qName)
            // Elements that are not the word processing kind get a mark, so a drawing's own
            // "t" or "p" is never taken for a paragraph's.
            val word = uri == W || (uri.isNullOrEmpty() && (qName ?: "").startsWith("w:"))
            val key = if (word) local else "~$local"
            open(key, uri ?: "", atts)
            path.add(key)
        }

        final override fun endElement(uri: String?, localName: String?, qName: String?) {
            val key = path.removeAt(path.size - 1)
            close(key)
        }

        abstract fun open(key: String, uri: String, a: Attributes)
        open fun close(key: String) {}
    }

    // ---- settings.xml, the theme, styles.xml, numbering.xml ----

    private class Settings : Tree() {
        var tab: Float? = null
        override fun open(key: String, uri: String, a: Attributes) {
            if (key == "defaultTabStop") tab = twips(a.w("val"))
        }
    }

    private class Theme : Tree() {
        var major: String? = null
        var minor: String? = null
        override fun open(key: String, uri: String, a: Attributes) {
            if (key != "~latin") return
            val face = a.plain("typeface")?.takeIf { it.isNotEmpty() } ?: return
            when (parent()) {
                "~majorFont" -> if (major == null) major = face
                "~minorFont" -> if (minor == null) minor = face
            }
        }
    }

    private class Style {
        var based: String? = null
        val para = ParaLook()
        val run = RunLook()
    }

    private class Styles : Tree() {
        val runDefault = RunLook()
        val paraDefault = ParaLook()
        val byId = HashMap<String, Style>()
        var normal: String? = null
        private var current: Style? = null
        private var currentId: String? = null

        override fun open(key: String, uri: String, a: Attributes) {
            when {
                key == "style" -> {
                    currentId = a.w("styleId")
                    current = Style()
                    if (a.w("type") == "paragraph" && a.w("default").let { it == "1" || it == "true" }) normal = currentId
                }
                key == "basedOn" && parent() == "style" -> current?.based = a.w("val")
                parent() == "rPr" && parent(2) == "rPrDefault" -> runDefault.take(key, a)
                parent() == "pPr" && parent(2) == "pPrDefault" -> paraDefault.take(key, "pPr", a)
                parent() == "rPr" && parent(2) == "style" -> current?.run?.take(key, a)
                parent(2) == "style" && parent() == "pPr" -> current?.para?.take(key, "pPr", a)
                parent(3) == "style" && parent() == "numPr" -> current?.para?.take(key, "numPr", a)
            }
        }

        override fun close(key: String) {
            if (key != "style") return
            val id = currentId
            val style = current
            if (id != null && style != null) byId[id] = style
            current = null
            currentId = null
        }

        /** The style [id] with every style it is based on under it, the oldest first. */
        fun chain(id: String?): List<Style> {
            val out = ArrayList<Style>()
            var at = id
            val seen = HashSet<String>()
            while (at != null && seen.add(at)) {
                val s = byId[at] ?: break
                out.add(0, s)
                at = s.based
            }
            return out
        }
    }

    private class Level(val format: String, val text: String)

    private class Numbering : Tree() {
        private val abstracts = HashMap<String, HashMap<Int, Level>>()
        private val nums = HashMap<Int, String>()
        private var abstractId: String? = null
        private var level = -1
        private var format = ""
        private var text = ""
        private var numId: Int? = null

        override fun open(key: String, uri: String, a: Attributes) {
            when (key) {
                "abstractNum" -> abstractId = a.w("abstractNumId")
                "lvl" -> if (parent() == "abstractNum") {
                    level = a.w("ilvl")?.trim()?.toIntOrNull() ?: -1
                    format = "decimal"
                    text = ""
                }
                "numFmt" -> if (parent() == "lvl" && level >= 0) format = a.w("val") ?: "decimal"
                "lvlText" -> if (parent() == "lvl" && level >= 0) text = a.w("val") ?: ""
                "num" -> numId = a.w("numId")?.trim()?.toIntOrNull()
                "abstractNumId" -> if (parent() == "num") {
                    val n = numId
                    val id = a.w("val")
                    if (n != null && id != null) nums[n] = id
                }
            }
        }

        override fun close(key: String) {
            when (key) {
                "lvl" -> {
                    val id = abstractId
                    if (id != null && level >= 0 && parent() == "abstractNum") {
                        abstracts.getOrPut(id) { HashMap() }[level] = Level(format, text)
                    }
                    level = -1
                }
                "abstractNum" -> abstractId = null
                "num" -> numId = null
            }
        }

        /** What kind of list the list number [num] is at [level], and whether its box is ticked. */
        fun kind(num: Int?, level: Int): Pair<Docx.ListKind, Boolean> {
            if (num == null || num == 0) return Docx.ListKind.None to false
            val levels = abstracts[nums[num] ?: return Docx.ListKind.None to false]
            val l = levels?.get(level) ?: levels?.get(0) ?: return Docx.ListKind.Bullet to false
            return when {
                l.format == "none" -> Docx.ListKind.None to false
                l.format != "bullet" -> Docx.ListKind.Number to false
                l.text.contains('\u2611') || l.text.contains('\u2612') -> Docx.ListKind.Check to true
                l.text.contains('\u2610') -> Docx.ListKind.Check to false
                else -> Docx.ListKind.Bullet to false
            }
        }
    }

    // ---- The page header ----

    private class Header : Tree() {
        val words = StringBuilder()
        var pageNumber = false
        private var field = 0
        private var simple = 0
        private var skip = 0
        private var instruction = false
        private var letters = false

        override fun open(key: String, uri: String, a: Attributes) {
            if (skip > 0 || key == "~Fallback" || key == "del") {
                skip++
                return
            }
            when (key) {
                "fldChar" -> when (a.w("fldCharType")) {
                    "begin" -> field++
                    "end" -> if (field > 0) field--
                }
                "fldSimple" -> {
                    simple++
                    if ((a.w("instr") ?: "").uppercase().contains("PAGE")) pageNumber = true
                }
                "instrText" -> instruction = true
                "t" -> letters = field == 0 && simple == 0
                "tab" -> if (parent() == "r" && field == 0 && simple == 0) words.append(' ')
                "p" -> if (words.isNotEmpty()) words.append(' ')
            }
        }

        override fun close(key: String) {
            if (skip > 0) {
                skip--
                return
            }
            when (key) {
                "fldSimple" -> if (simple > 0) simple--
                "instrText" -> instruction = false
                "t" -> letters = false
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skip > 0) return
            if (instruction) {
                if (String(ch, start, length).uppercase().contains("PAGE")) pageNumber = true
            } else if (letters) {
                words.append(ch, start, length)
            }
        }
    }

    // ---- document.xml ----

    private class Section {
        var w: Float? = null
        var h: Float? = null
        var top: Float? = null
        var bottom: Float? = null
        var left: Float? = null
        var right: Float? = null
        var titlePage = false
    }

    /** A piece of a paragraph, in the order read. */
    private class Words(val text: String, val look: RunLook)
    private object LineBreak
    private object PageBreak

    private class Open {
        val look = ParaLook()
        val mark = RunLook()
        val pieces = ArrayList<Any>()

        /** The run being read, and its words so far. */
        var run: RunLook? = null
        val text = StringBuilder()
    }

    private class Drawing {
        var w = 0f
        var h = 0f
        var id: String? = null
    }

    private class Body(
        val styles: Styles,
        val numbering: Numbering,
        val theme: Theme,
        val links: Map<String, Link>,
        val tab: Float,
    ) : Tree() {
        val out = ArrayList<Para>()
        var pageColor: Int? = null
        var sect: Section? = null
        var headerId: String? = null
        private var section: Section? = null
        private val open = ArrayList<Open>()
        private var letters = false
        private var skip = 0
        private var drawing: Drawing? = null
        private var drawingDepth = 0
        private var shapeStyle: String? = null
        private var breakNext = false
        // How many letters were written at each line spacing, to find the note's one spacing.
        private val spacings = HashMap<Int, Int>()

        // The tables being read, the innermost last: each one's open row, as its boxes'
        // paragraphs.
        private val rows = ArrayList<ArrayList<ArrayList<Para>>>()

        private val para: Open? get() = open.lastOrNull()
        private val runLook: RunLook? get() = para?.run

        override fun open(key: String, uri: String, a: Attributes) {
            // Left out whole: the old-style copy of a drawing, words struck out by tracked
            // changes, and the words of fields' own instructions.
            if (skip > 0 || key == "~Fallback" || key == "del" || key == "moveFrom") {
                skip++
                return
            }
            when {
                key == "background" && parent() == "document" -> {
                    val v = a.w("color")?.trim()
                    if (v != null && v.length == 6) v.toIntOrNull(16)?.let { pageColor = 0xFF000000.toInt() or it }
                }
                key == "p" -> open.add(Open())
                key == "tr" -> rows.add(ArrayList())
                key == "tc" -> rows.lastOrNull()?.add(ArrayList())
                key == "sectPr" -> section = Section()
                section != null && parent() == "sectPr" -> section(key, a)
                key == "r" -> para?.let {
                    it.run = RunLook()
                    it.text.setLength(0)
                }
                parent() == "rPr" && parent(2) in RUN_HOMES -> {
                    if (parent(2) == "r") runLook?.take(key, a) else para?.mark?.take(key, a)
                }
                parent() == "pPr" || parent() == "numPr" -> if (parent(if (parent() == "pPr") 2 else 3) == "p") {
                    para?.look?.take(key, parent(), a)
                }
                key == "t" -> letters = runLook != null
                key == "tab" -> if (parent() == "r" && runLook != null) para?.text?.append('\t')
                key == "noBreakHyphen" -> if (runLook != null) para?.text?.append('\u2011')
                key == "cr" -> if (runLook != null) piece(LineBreak)
                key == "br" -> if (runLook != null) {
                    when (a.w("type")?.lowercase()) {
                        "page" -> piece(PageBreak)
                        "column" -> Unit
                        else -> piece(LineBreak)
                    }
                }
                key == "~inline" || key == "~anchor" -> {
                    if (drawing == null) {
                        drawing = Drawing()
                        drawingDepth = path.size
                    }
                }
                key == "~extent" -> drawing?.let { d ->
                    if (d.w == 0f && path.size == drawingDepth + 1) {
                        d.w = (a.plain("cx")?.toFloatOrNull() ?: 0f) / EMU
                        d.h = (a.plain("cy")?.toFloatOrNull() ?: 0f) / EMU
                    }
                }
                key == "~blip" -> drawing?.let { d -> if (d.id == null) d.id = a.r("embed") ?: a.r("link") }
                key == "~shape" -> shapeStyle = a.plain("style")
                key == "~imagedata" -> if (drawing == null) {
                    val id = a.r("id") ?: a.getValue("r:id")
                    if (id != null) picture(id, styleSize(shapeStyle, "width"), styleSize(shapeStyle, "height"))
                }
            }
        }

        private fun section(key: String, a: Attributes) {
            val s = section ?: return
            when (key) {
                "pgSz" -> {
                    s.w = twips(a.w("w"))
                    s.h = twips(a.w("h"))
                }
                "pgMar" -> {
                    s.top = twips(a.w("top"))?.let { abs(it) }
                    s.bottom = twips(a.w("bottom"))?.let { abs(it) }
                    s.left = twips(a.w("left"))
                    s.right = twips(a.w("right"))
                }
                "titlePg" -> s.titlePage = a.on()
                "headerReference" -> if (headerId == null && (a.w("type") ?: "default") == "default") headerId = a.r("id")
            }
        }

        override fun close(key: String) {
            if (skip > 0) {
                skip--
                return
            }
            when (key) {
                "t" -> letters = false
                "r" -> if (runLook != null) {
                    flush()
                    para?.run = null
                }
                "~inline", "~anchor" -> if (drawing != null && path.size == drawingDepth) {
                    val d = drawing
                    drawing = null
                    val id = d?.id
                    if (d != null && id != null) picture(id, d.w, d.h)
                }
                "~shape" -> shapeStyle = null
                "sectPr" -> {
                    // The first section's page is the note's page.
                    if (sect == null) sect = section
                    section = null
                }
                "p" -> {
                    val done = open.removeAt(open.size - 1)
                    emit(done)
                }
                "tr" -> if (rows.isNotEmpty()) {
                    val row = rows.removeAt(rows.size - 1)
                    for (p in rowLines(row)) sink(p)
                }
            }
        }

        /** A finished paragraph goes into the table box being read, or else into the words. */
        private fun sink(p: Para) {
            val box = rows.lastOrNull()?.lastOrNull()
            if (box != null) box.add(p) else out.add(p)
        }

        /**
         * A table row as lines: one line with a Tab between its boxes, when each box holds one
         * plain paragraph; a row with more in a box (several paragraphs, a picture, a table)
         * comes in as its paragraphs one after the other.
         */
        private fun rowLines(row: List<List<Para>>): List<Para> {
            val all = row.flatten()
            val plain = row.isNotEmpty() && row.all { it.size == 1 && it[0].picture == null && it[0].list == Docx.ListKind.None }
            if (!plain || row.size < 2) return all
            val runs = ArrayList<Run>()
            for ((n, box) in row.withIndex()) {
                val words = box[0].runs.filter { it.text.isNotEmpty() }
                if (n > 0) {
                    val like = runs.lastOrNull() ?: words.firstOrNull() ?: box[0].runs.firstOrNull() ?: all.firstNotNullOf { it.runs.firstOrNull() }
                    runs.add(Run("\t", like.font, like.size, like.color, false, false, false, false))
                }
                runs.addAll(words)
            }
            // A row with no words at all is one empty line.
            val line = if (runs.any { it.text != "\t" }) runs else all.first().runs.take(1)
            return listOf(Para(line, Docx.Align.Left, 0, Docx.ListKind.None, false, false, all.any { it.pageBreak }))
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skip == 0 && letters) para?.text?.append(ch, start, length)
        }

        /** The run's words so far go into the paragraph, so what follows comes after them. */
        private fun flush() {
            val p = para ?: return
            val look = p.run ?: return
            if (p.text.isNotEmpty()) {
                // A line break never sits inside a run's words.
                p.pieces.add(Words(p.text.toString().replace('\n', ' ').replace("\r", ""), look))
                p.text.setLength(0)
            }
        }

        private fun piece(what: Any) {
            flush()
            para?.pieces?.add(what)
        }

        private fun picture(id: String, w: Float, h: Float) {
            val entry = links[id]?.target ?: return
            if (runLook != null) flush()
            para?.pieces?.add(Picture(entry, w, h))
        }

        /** A size like "width:120pt" out of an old-style shape's settings, in points; 0 when not said. */
        private fun styleSize(style: String?, name: String): Float {
            val part = style?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name:") } ?: return 0f
            val v = part.substringAfter(':').trim()
            val n = v.takeWhile { it.isDigit() || it == '.' }.toFloatOrNull() ?: return 0f
            return when {
                v.endsWith("in") -> n * 72f
                v.endsWith("cm") -> n * 72f / 2.54f
                v.endsWith("mm") -> n * 72f / 25.4f
                v.endsWith("px") -> n * 0.75f
                else -> n
            }
        }

        private fun fontName(name: String?): String = when (name) {
            null -> ""
            THEME_MINOR -> theme.minor ?: ""
            THEME_MAJOR -> theme.major ?: ""
            else -> name
        }

        /** Turns a finished paragraph into the plain paragraphs it reads as. */
        private fun emit(p: Open) {
            val chain = styles.chain(p.look.style ?: styles.normal)
            var look = styles.paraDefault
            var base = styles.runDefault
            for (s in chain) {
                look = look.with(s.para)
                base = base.with(s.run)
            }
            look = look.with(p.look)

            fun runOf(text: String, own: RunLook?): Run {
                var l = base
                for (s in styles.chain(own?.style)) l = l.with(s.run)
                l = l.with(own)
                return Run(
                    text = text,
                    font = fontName(l.font),
                    size = (l.size ?: 10f).coerceIn(1f, 400f),
                    color = l.color ?: BLACK,
                    bold = l.bold == true,
                    italic = l.italic == true,
                    underline = l.underline == true,
                    strike = l.strike == true,
                )
            }

            val level = (look.level ?: 0).coerceIn(0, 8)
            val (kind, checked) = numbering.kind(look.numId, level)
            val left = look.left ?: 0f
            val hang = look.hanging ?: 0f
            val listed = kind != Docx.ListKind.None
            // Each indent step is one Tab, as the note counts them.
            val hanging = !listed && hang > tab * 0.25f
            val indent = when {
                listed -> level
                hanging -> ((left - hang) / tab).roundToInt()
                else -> (left / tab).roundToInt()
            }.coerceIn(0, 8)
            // A first line set in by about one Tab reads as a Tab typed at its start.
            val firstTab = !listed && !hanging && (look.firstLine ?: 0f) > tab * 0.75f
            val align = look.align ?: Docx.Align.Left
            var breakBefore = look.pageBreak == true || breakNext
            breakNext = false
            val spacingKey = ((look.line ?: 1f) * 100f).roundToInt()

            var runs = ArrayList<Run>()
            var made = 0
            fun put(picture: Picture?) {
                val first = made == 0
                if (picture == null && firstTab && first && runs.any { it.text.isNotEmpty() }) {
                    val r = runs[0]
                    runs.add(0, Run("\t", r.font, r.size, r.color, r.bold, r.italic, r.underline, r.strike))
                }
                sink(
                    Para(
                        runs = if (picture == null) runs else emptyList(),
                        align = align,
                        indent = indent,
                        // Only the paragraph's first line carries its list mark.
                        list = if (first && picture == null) kind else Docx.ListKind.None,
                        checked = first && picture == null && checked,
                        hanging = hanging && picture == null,
                        pageBreak = breakBefore,
                        picture = picture,
                    ),
                )
                if (picture == null) {
                    val n = runs.sumOf { it.text.length }
                    if (n > 0) spacings[spacingKey] = (spacings[spacingKey] ?: 0) + n
                    runs = ArrayList()
                }
                breakBefore = false
                made++
            }
            for (piece in p.pieces) {
                when (piece) {
                    is Words -> runs.add(runOf(piece.text, piece.look))
                    is LineBreak -> {
                        if (runs.isEmpty()) runs.add(runOf("", p.mark))
                        put(null)
                    }
                    is PageBreak -> {
                        if (runs.isNotEmpty()) put(null)
                        breakBefore = true
                    }
                    is Picture -> {
                        if (runs.isNotEmpty()) put(null)
                        put(piece)
                    }
                }
            }
            if (runs.isNotEmpty()) {
                put(null)
            } else if (made == 0 && !breakBefore) {
                // An empty line, as tall as the look at its end.
                runs.add(runOf("", p.mark))
                put(null)
            } else if (made == 0 && p.pieces.isEmpty()) {
                // Nothing in it but "start a new page": an empty line on the new page.
                runs.add(runOf("", p.mark))
                put(null)
            }
            // A page break left over goes to the paragraph after.
            if (breakBefore) breakNext = true
        }

        /** Paragraphs left open by a broken file are closed. */
        fun finish() {
            while (open.isNotEmpty()) emit(open.removeAt(open.size - 1))
            while (rows.isNotEmpty()) out.addAll(rows.removeAt(rows.size - 1).flatten())
        }

        /** The note's line spacing: the one most of the letters are written at. */
        fun spacing(): Float {
            val most = spacings.maxByOrNull { it.value }?.key ?: return 1f
            return (most / 100f).coerceIn(1f, 3f)
        }
    }

    /** A .docx measures drawings in these: 12,700 to the point. */
    private const val EMU = 12700f
}
