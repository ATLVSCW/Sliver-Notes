package com.atlvscw.slivernotes.note

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Fixed values from Appendix B. */
object NoteFormat {
    const val MIMETYPE = "application/x-sliver-note"
    const val FORMAT_VERSION = 1

    /** The highest minReaderVersion this app can edit (section 10 rule 3). */
    const val SUPPORTED_VERSION = 4

    /**
     * The minReaderVersion of a note that holds a Paintbrush stroke cut down to its parts
     * (item 661): a version before it would draw such a stroke as one whole line.
     */
    const val PARTS_VERSION = 2

    /**
     * The minReaderVersion of a note that holds a Smooth Paintbrush stroke with picked up
     * colors cut down to its parts (item 678): a version before it would lay such a stroke's
     * colors as one run.
     */
    const val MIXED_PARTS_VERSION = 3

    /**
     * The minReaderVersion in the readable manifest of a locked note (item 735): a version before
     * it cannot open the note's pieces, and opens it read only as one blank page.
     */
    const val LOCKED_VERSION = 4

    const val MIMETYPE_ENTRY = "mimetype"
    const val MANIFEST_ENTRY = "manifest.json"

    /**
     * Where the real list of contents of a locked note sits when its pieces go by random names
     * (item 750). The same in every such note, so it tells nothing of the note.
     */
    const val LOCKED_LIST_ENTRY = "locked/list"

    fun pageEntry(pageId: String) = "pages/$pageId.pb"
    fun thumbEntry(pageId: String) = "cache/thumbs/$pageId.webp"

    /** The home tile's picture for an image cover, already cropped square (section 3). */
    const val COVER_ENTRY = "cache/cover.webp"

    /** US Letter in points, the default page (item 41). */
    const val LETTER_WIDTH = 612.0
    const val LETTER_HEIGHT = 792.0

    /** New note defaults (item 41, C.1): Lined, page #B4B5CC, lines #9FA1BA. */
    const val DEFAULT_TEMPLATE = "lined"
    const val DEFAULT_PAGE_COLOR = "#FFB4B5CC"
    const val DEFAULT_LINE_COLOR = "#FF9FA1BA"

    private val random = SecureRandom()

    /** Section 3: a random UUID v4 as 32 lowercase hex characters, no dashes. */
    fun newPageId(): String = UUID.randomUUID().toString().replace("-", "")

    /**
     * The random name a scrambled piece of a locked note is stored by, without its folder
     * (item 750): 32 lowercase hex characters from the secure random. It says nothing of what
     * the piece is.
     */
    fun newLockedId(): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Section 3: object IDs are random 64-bit numbers. */
    fun newItemId(): Long = random.nextLong()

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** UTC time in ISO 8601 with a Z (section 4 field 5). */
    fun utcNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    /** File extension for an asset's MIME type (section 6 rule 1). */
    fun assetExtension(mime: String): String = when (mime) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        "audio/mp4" -> "m4a"
        // Audio files brought in with Insert, Audio file (item 102; the designer).
        "audio/mpeg" -> "mp3"
        "audio/aac" -> "aac"
        "audio/wav" -> "wav"
        "audio/ogg" -> "ogg"
        "audio/flac" -> "flac"
        "audio/amr" -> "amr"
        "audio/3gpp" -> "3gp"
        "application/pdf" -> "pdf"
        // Added fonts a note keeps its own copy of (section 6 rule 1; item 86).
        "font/ttf" -> "ttf"
        "font/otf" -> "otf"
        else -> "bin"
    }

    fun mimeForExtension(ext: String): String? = when (ext.lowercase(Locale.US)) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "heif" -> "image/heif"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "amr" -> "audio/amr"
        "3gp" -> "audio/3gpp"
        "pdf" -> "application/pdf"
        else -> null
    }
}

/** How one page looks before anything is drawn on it (section 4, page entry fields 2 to 4). */
data class PageLook(
    val width: Float,
    val height: Float,
    val template: String,
    val pageColor: Int,
    val lineColor: Int,
    /** The imported PDF this page is drawn on (its asset SHA-256), or null (section 4 field 6). */
    val pdf: String? = null,
    /** Which page of that PDF, starting at 0. */
    val pdfPage: Int = 0,
    /**
     * The page's tint (the designer: "Tint entire page"): a see-through color laid over the whole
     * page and its PDF as the Highlighter's ink is, under the page's pictures. 0 when it has none.
     */
    val tint: Int = 0,
)

/**
 * manifest.json (Appendix B section 4). Kept as the parsed JSON object itself, so fields this
 * version does not know about stay in place when it is saved again (section 4 rule 1).
 */
class Manifest private constructor(val json: JSONObject) {

    val minReaderVersion: Int get() = json.optInt("minReaderVersion", 1)

    private val pagesArray: JSONArray
        get() = json.optJSONArray("pages") ?: JSONArray().also { json.put("pages", it) }

    /** Page entries in page order. */
    fun pages(): List<JSONObject> {
        val arr = pagesArray
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    fun pageIds(): List<String> = pages().map { it.optString("id") }

    fun look(page: JSONObject): PageLook {
        val size = json.optJSONObject("pageSize")
        val defaults = json.optJSONObject("defaults")
        val width = page.optDouble("width", size?.optDouble("width", NoteFormat.LETTER_WIDTH) ?: NoteFormat.LETTER_WIDTH)
        val height = page.optDouble("height", size?.optDouble("height", NoteFormat.LETTER_HEIGHT) ?: NoteFormat.LETTER_HEIGHT)
        val background = page.optJSONObject("background")
        val pdf = background?.optString("pdf")?.takeIf { it.isNotEmpty() }
        return PageLook(
            pdf = pdf,
            pdfPage = if (pdf != null) background?.optInt("page", 0) ?: 0 else 0,
            width = width.toFloat(),
            height = height.toFloat(),
            template = page.optString("template", defaults?.optString("template") ?: NoteFormat.DEFAULT_TEMPLATE),
            pageColor = parseColor(page.optString("pageColor"))
                ?: parseColor(defaults?.optString("pageColor")) ?: parseColor(NoteFormat.DEFAULT_PAGE_COLOR)!!,
            lineColor = parseColor(page.optString("lineColor"))
                ?: parseColor(defaults?.optString("lineColor")) ?: parseColor(NoteFormat.DEFAULT_LINE_COLOR)!!,
            tint = parseColor(page.optString("tint")) ?: 0,
        )
    }

    /** The page setup for typed text (the Margins box). Missing: the defaults. */
    var pageSetup: PageSetup
        get() = PageSetup.parse(json.optJSONObject("margins"))
        set(value) { json.put("margins", value.toJson()) }

    /**
     * This note's typing style (item 70; section 4 rule 14). An empty font, a size of 0 or no
     * color means that one was never picked in this note and follows the Fonts box.
     */
    var typing: TypingPick
        get() {
            val t = json.optJSONObject("typing") ?: return TypingPick()
            val size = t.optDouble("size", 0.0)
            return TypingPick(
                font = t.optString("font", ""),
                size = if (size.isNaN()) 0 else size.toInt().coerceIn(0, 64),
                color = parseColor(t.optString("color", "")),
            )
        }
        set(value) {
            json.put(
                "typing",
                JSONObject()
                    .put("font", value.font)
                    .put("size", value.size)
                    .put("color", value.color?.let { String.format(Locale.US, "#%08X", it) } ?: ""),
            )
        }

    var starred: Boolean
        get() = json.optBoolean("starred", false)
        set(value) { json.put("starred", value) }

    /** The home tile cover (item 43; section 4 field 9): firstPage, image or colorText. */
    var cover: JSONObject
        get() = json.optJSONObject("cover") ?: JSONObject().put("kind", "firstPage")
        set(value) { json.put("cover", value) }

    /**
     * The font the note's name is shown in (the designer, designer override): the Fonts box's
     * font when the note was made or last renamed. Null in notes made before this, which show the
     * app's own font. Field name picked here; the master does not name it yet.
     */
    var nameFont: String?
        get() = json.optString("nameFont").takeIf { it.isNotEmpty() }
        set(value) { if (value == null) json.remove("nameFont") else json.put("nameFont", value) }

    /**
     * The color the note's title is shown in under its tile (the designer): the Fonts box's
     * "Folders and titles" color when the note was made or last renamed, as "#RRGGBB". Null in
     * notes made before this or with no color picked, which show the app's own color. Field name
     * picked here; the master does not name it yet.
     */
    var nameColor: Int?
        get() = json.optString("nameColor").takeIf { it.length == 7 && it[0] == '#' }?.let {
            try {
                0xFF000000.toInt() or it.substring(1).toInt(16)
            } catch (_: NumberFormatException) {
                null
            }
        }
        set(value) { if (value == null) json.remove("nameColor") else json.put("nameColor", "#%06X".format(value and 0xFFFFFF)) }

    /**
     * Scroll direction (item 93): true when the note scrolls sideways. Saved with the note as
     * view.scroll "horizontal"; missing means Vertical. Field name picked here.
     */
    var horizontal: Boolean
        get() = json.optJSONObject("view")?.optString("scroll") == "horizontal"
        set(value) {
            val view = json.optJSONObject("view") ?: JSONObject().also { json.put("view", it) }
            if (value) view.put("scroll", "horizontal") else view.remove("scroll")
        }

    /** Last viewed page and how far down it, as a fraction of its height (section 4 field 10). */
    val viewPageId: String? get() = json.optJSONObject("view")?.optString("pageId")?.takeIf { it.isNotEmpty() }
    val viewOffsetY: Double get() = json.optJSONObject("view")?.optDouble("offsetY", 0.0) ?: 0.0

    /** The zoom the note was left at (section 4 field 10); 1 is 100%. */
    val viewZoom: Double get() = json.optJSONObject("view")?.optDouble("zoom", 1.0)?.takeIf { it > 0.0 } ?: 1.0

    fun setViewZoom(zoom: Double) {
        val view = json.optJSONObject("view") ?: return
        view.put("zoom", Math.round(zoom * 1000.0) / 1000.0)
    }

    /** Horizontal's own zoom (item 93; the designer: remembered like Vertical's). Field name picked here. */
    val viewZoomAcross: Double get() = json.optJSONObject("view")?.optDouble("zoomAcross", 1.0)?.takeIf { it > 0.0 } ?: 1.0

    fun setViewZoomAcross(zoom: Double) {
        val view = json.optJSONObject("view") ?: JSONObject().also { json.put("view", it) }
        view.put("zoomAcross", Math.round(zoom * 1000.0) / 1000.0)
    }

    fun setView(pageId: String, offsetY: Double) {
        val view = json.optJSONObject("view") ?: JSONObject().also { json.put("view", it) }
        view.put("pageId", pageId)
        view.put("offsetY", Math.round(offsetY.coerceIn(0.0, 1.0) * 10000.0) / 10000.0)
        if (!view.has("zoom")) view.put("zoom", 1.0)
    }

    /** Asset keys (SHA-256) and their MIME types. */
    fun assets(): Map<String, String> {
        val obj = json.optJSONObject("assets") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in obj.keys()) out[key] = obj.optJSONObject(key)?.optString("mime") ?: ""
        return out
    }

    /**
     * Adds an imported PDF to the asset list (section 4 field 12), with its size and page count as
     * hints. A PDF already listed (the same bytes imported before) is left as it is.
     */
    fun addPdfAsset(sha: String, bytes: Long, pageCount: Int) {
        val obj = json.optJSONObject("assets") ?: JSONObject().also { json.put("assets", it) }
        if (obj.has(sha)) return
        obj.put(sha, JSONObject().put("mime", "application/pdf").put("bytes", bytes).put("pageCount", pageCount))
    }

    /**
     * Adds a picture to the asset list (section 4 field 12; master item 2), with its type, size in
     * bytes and its width and height in pixels as shown (after its EXIF turn). A picture already
     * listed (the same bytes brought in before) is left as it is (section 10 rule 2).
     */
    fun addImageAsset(sha: String, mime: String, bytes: Long, width: Int, height: Int) {
        val obj = json.optJSONObject("assets") ?: JSONObject().also { json.put("assets", it) }
        if (obj.has(sha)) return
        obj.put(sha, JSONObject().put("mime", mime).put("bytes", bytes).put("width", width).put("height", height))
    }

    /** Adds a recording or an audio file to the asset list (section 4 field 12), with its length as a hint. */
    fun addAudioAsset(sha: String, mime: String, bytes: Long, durationMs: Long) {
        val obj = json.optJSONObject("assets") ?: JSONObject().also { json.put("assets", it) }
        if (obj.has(sha)) return
        obj.put(sha, JSONObject().put("mime", mime).put("bytes", bytes).put("durationMs", durationMs))
    }

    /**
     * Adds an added font to the asset list (section 4 field 12; section 6), so the note keeps its
     * own copy of a font its typed text uses (item 86). A font already listed is left as it is.
     */
    fun addFontAsset(sha: String, mime: String, bytes: Long) {
        val obj = json.optJSONObject("assets") ?: JSONObject().also { json.put("assets", it) }
        if (obj.has(sha)) return
        obj.put(sha, JSONObject().put("mime", mime).put("bytes", bytes))
    }

    /** Puts [entries] into the page list right after the page [afterId] (at the end if not found). */
    fun insertPages(afterId: String?, entries: List<JSONObject>) {
        val old = pages()
        val at = old.indexOfFirst { it.optString("id") == afterId }.let { if (it < 0) old.size else it + 1 }
        val arr = JSONArray()
        for (p in old.subList(0, at)) arr.put(p)
        for (p in entries) arr.put(p)
        for (p in old.subList(at, old.size)) arr.put(p)
        json.put("pages", arr)
    }

    /** Takes the page [pageId] out of the note's page list. Returns its place and its entry. */
    fun removePage(pageId: String): Pair<Int, JSONObject>? {
        val old = pages()
        val at = old.indexOfFirst { it.optString("id") == pageId }
        if (at < 0) return null
        val arr = JSONArray()
        for ((i, p) in old.withIndex()) if (i != at) arr.put(p)
        json.put("pages", arr)
        return at to old[at]
    }

    /** Puts a page entry back into the page list at place [index]. */
    fun insertPageAt(index: Int, entry: JSONObject) {
        val list = ArrayList(pages())
        list.add(index.coerceIn(0, list.size), entry)
        val arr = JSONArray()
        for (p in list) arr.put(p)
        json.put("pages", arr)
    }

    /**
     * Moves the page [pageId] to place [toIndex] in the note (page panel, item 88.4). False when
     * there is no such page or it is already there.
     */
    fun movePage(pageId: String, toIndex: Int): Boolean {
        val old = pages()
        val from = old.indexOfFirst { it.optString("id") == pageId }
        if (from < 0) return false
        val to = toIndex.coerceIn(0, old.size - 1)
        if (to == from) return false
        val list = ArrayList(old)
        val page = list.removeAt(from)
        list.add(to, page)
        val arr = JSONArray()
        for (p in list) arr.put(p)
        json.put("pages", arr)
        return true
    }

    /**
     * A new blank page for this note (item 88.8): the note's own page size, template and colors,
     * whatever the page before it looks like (a PDF page of another shape, say).
     */
    fun newBlankPageEntry(pageId: String, hash: String): JSONObject {
        val size = json.optJSONObject("pageSize")
        val defaults = json.optJSONObject("defaults")
        fun own(name: String, fallback: String) = defaults?.optString(name)?.takeIf { it.isNotEmpty() } ?: fallback
        return newPageEntry(pageId, hash)
            .put("width", size?.optDouble("width", NoteFormat.LETTER_WIDTH) ?: NoteFormat.LETTER_WIDTH)
            .put("height", size?.optDouble("height", NoteFormat.LETTER_HEIGHT) ?: NoteFormat.LETTER_HEIGHT)
            .put("template", own("template", NoteFormat.DEFAULT_TEMPLATE))
            .put("pageColor", own("pageColor", NoteFormat.DEFAULT_PAGE_COLOR))
            .put("lineColor", own("lineColor", NoteFormat.DEFAULT_LINE_COLOR))
    }

    /** The note's own template and colors for new pages (Note style, All pages; the designer). */
    fun setDefaults(template: String, pageColor: String, lineColor: String) {
        val d = json.optJSONObject("defaults") ?: JSONObject().also { json.put("defaults", it) }
        d.put("template", template).put("pageColor", pageColor).put("lineColor", lineColor)
    }

    /** The note's page size for new pages, in points (Note style, All pages; the designer). */
    fun setPageSize(width: Double, height: Double) {
        json.put("pageSize", JSONObject().put("width", width).put("height", height))
    }

    fun stampSaved(writer: String) {
        json.put("writer", writer)
        json.put("modified", NoteFormat.utcNow())
    }

    fun copy(): Manifest = Manifest(JSONObject(json.toString()))

    /**
     * In the real list of contents of a locked note whose pieces go by random names (item 750):
     * each piece's own name, with the random name it is stored by. Null for any other note.
     */
    fun lockNames(): JSONObject? = json.optJSONObject(LOCK_NAMES)

    /** Sets the names of [lockNames]; null takes them out. */
    fun setLockNames(names: JSONObject?) {
        if (names == null) json.remove(LOCK_NAMES) else json.put(LOCK_NAMES, names)
    }

    /** True in the readable manifest of a locked note. */
    val locked: Boolean get() = json.optBoolean("locked", false)

    /**
     * The readable manifest of a locked note, made from the real one at every save (item 735).
     * It says the note is locked and keeps only what shows without the password: the star and
     * the look of the name. When the note was made, when it was last changed and what saved it
     * are left out (item 750); the real list keeps them. Its one page, [pageId], is a blank that
     * has no page file, so a version that does not know of locks shows an empty page it cannot
     * change.
     */
    fun lockedCover(pageId: String, emptyHash: String): Manifest {
        val out = JSONObject()
        out.put("format", "sliver-note")
        out.put("formatVersion", json.optInt("formatVersion", NoteFormat.FORMAT_VERSION))
        out.put("minReaderVersion", NoteFormat.LOCKED_VERSION)
        out.put("locked", true)
        for (key in listOf("nameFont", "nameColor")) {
            if (json.has(key)) out.put(key, json.get(key))
        }
        out.put("starred", starred)
        out.put("cover", JSONObject().put("kind", "firstPage"))
        out.put("view", JSONObject().put("pageId", pageId).put("offsetY", 0.0).put("zoom", 1.0))
        out.put("pages", JSONArray().put(newPageEntry(pageId, emptyHash)))
        out.put("assets", JSONObject())
        out.put("ext", JSONObject())
        return Manifest(out)
    }

    fun toBytes(): ByteArray = json.toString(2).toByteArray(Charsets.UTF_8)

    companion object {
        private const val LOCK_NAMES = "names"

        fun parse(bytes: ByteArray): Manifest {
            val json = try {
                JSONObject(String(bytes, Charsets.UTF_8).removePrefix("﻿"))
            } catch (e: Exception) {
                throw IOException("manifest.json does not parse", e)
            }
            if (json.optString("format") != "sliver-note") throw IOException("Not a Sliver note manifest")
            return Manifest(json)
        }

        /** A new note: one blank Letter page with the defaults (sections 3 and 4). */
        fun newNote(writer: String, firstPageId: String, firstPageHash: String): Manifest {
            val now = NoteFormat.utcNow()
            val json = JSONObject()
            json.put("format", "sliver-note")
            json.put("formatVersion", NoteFormat.FORMAT_VERSION)
            json.put("minReaderVersion", 1)
            json.put("writer", writer)
            json.put("created", now)
            json.put("modified", now)
            // The drawer's choices for new notes (item 41; the designer).
            val look = NewNoteLook.current
            val (pw, ph) = look.points()
            json.put("pageSize", JSONObject().put("width", pw).put("height", ph))
            json.put(
                "defaults",
                JSONObject()
                    .put("template", look.template)
                    .put("pageColor", look.pageColor)
                    .put("lineColor", look.lineColor),
            )
            json.put("starred", false)
            json.put("cover", JSONObject().put("kind", "firstPage"))
            json.put("view", JSONObject().put("pageId", firstPageId).put("offsetY", 0.0).put("zoom", 1.0))
            json.put(
                "pages",
                JSONArray().put(
                    newPageEntry(firstPageId, firstPageHash)
                        .put("width", pw).put("height", ph)
                        .put("template", look.template).put("pageColor", look.pageColor).put("lineColor", look.lineColor),
                ),
            )
            json.put("assets", JSONObject())
            json.put("ext", JSONObject())
            // The margins picked for new notes in the drawer; 1 inch all round is left out, as before.
            val start = PageSetup.forNewNotes
            if (start != PageSetup.DEFAULT) json.put("margins", start.toJson())
            return Manifest(json)
        }

        fun newPageEntry(pageId: String, hash: String): JSONObject = JSONObject()
            .put("id", pageId)
            .put("width", NoteFormat.LETTER_WIDTH)
            .put("height", NoteFormat.LETTER_HEIGHT)
            .put("template", NoteFormat.DEFAULT_TEMPLATE)
            .put("pageColor", NoteFormat.DEFAULT_PAGE_COLOR)
            .put("lineColor", NoteFormat.DEFAULT_LINE_COLOR)
            .put("bookmarked", false)
            .put("background", JSONObject.NULL)
            .put("hash", hash)

        /**
         * A page drawn on page [pdfPage] of an imported PDF (section 4 field 6; item 58): the PDF
         * page's own size, no template lines, and the note's colors kept only as values, since page
         * and line colors never change PDF pages (item 45).
         */
        fun newPdfPageEntry(pageId: String, hash: String, width: Float, height: Float, sha: String, pdfPage: Int): JSONObject =
            newPageEntry(pageId, hash)
                .put("width", Math.round(width * 100.0) / 100.0)
                .put("height", Math.round(height * 100.0) / 100.0)
                .put("template", "blank")
                .put("background", JSONObject().put("pdf", sha).put("page", pdfPage))

        /**
         * Section 8, integrity check 4: a damaged manifest is rebuilt from the page files and assets
         * found in the archive, in entry order.
         */
        fun rebuild(writer: String, zip: ZipReader): Manifest {
            val now = NoteFormat.utcNow()
            val m = newNote(writer, "", "")
            m.json.put("created", now)
            val pages = JSONArray()
            val assets = JSONObject()
            for (e in zip.entries) {
                val name = e.name
                if (name.startsWith("pages/") && name.endsWith(".pb") && name.count { it == '/' } == 1) {
                    val id = name.removePrefix("pages/").removeSuffix(".pb")
                    val hash = try { NoteFormat.sha256(zip.read(e)) } catch (_: Exception) { "" }
                    pages.put(newPageEntry(id, hash))
                } else if (name.startsWith("assets/") && name.count { it == '/' } == 1) {
                    val file = name.removePrefix("assets/")
                    val key = file.substringBeforeLast('.')
                    val mime = NoteFormat.mimeForExtension(file.substringAfterLast('.', "")) ?: continue
                    assets.put(key, JSONObject().put("mime", mime).put("bytes", e.size))
                }
            }
            m.json.put("pages", pages)
            m.json.put("assets", assets)
            val first = m.pageIds().firstOrNull()
            if (first != null) m.setView(first, 0.0) else m.json.remove("view")
            return m
        }

        /** #AARRGGBB (section 4 rule 2). */
        fun parseColor(hex: String?): Int? {
            val digits = hex?.removePrefix("#") ?: return null
            if (digits.length != 8) return null
            return digits.toLongOrNull(16)?.toInt()
        }
    }
}
