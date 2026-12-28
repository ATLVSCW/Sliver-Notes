package com.atlvscw.slivernotes.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.atlvscw.slivernotes.note.FileSource
import com.atlvscw.slivernotes.note.InkShape
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.Manifest
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.PageLook
import com.atlvscw.slivernotes.note.ZipReader
import com.atlvscw.slivernotes.proto.Page

/** One folder tile on the home or folder screen. */
data class FolderItem(
    val docId: String,
    val name: String,
    val color: Int,
    val starred: Boolean,
    /** The font the name is shown in (the designer); null is the app's own font. */
    val nameFont: String? = null,
    /** The cover's pattern (the designer): one of CoverPatterns' IDs; "plain" for none. */
    val pattern: String = "plain",
    /** The cover's own picture, when the folder has an image cover. */
    val image: Bitmap? = null,
    /** The color of the name and the folder symbol (the designer); null is the app's own choice. */
    val nameColor: Int? = null,
    /** The title panel (the designer): a TitleFrames ID, "none", "soft", or null for never set. */
    val panel: String? = null,
    /** The title panel's fill color; null is line work only. */
    val panelFill: Int? = null,
    /** Where the name and its title panel sit, as a part of the cover's height; null is the middle (item 25). */
    val nameY: Float? = null,
)

/**
 * One note tile: a .sliver file. The title is the file name (item 107). [firstPage] and [thumb]
 * are the live first-page cover (item 43), read from the file without opening the note.
 */
data class NoteItem(
    val docId: String,
    val title: String,
    val lastChanged: Long,
    val starred: Boolean,
    val firstPage: PageLook? = null,
    val thumb: Bitmap? = null,
    /** The first page's ink as kept shapes, drawn on the tile at its own size; null when none. */
    val ink: List<InkShape>? = null,
    /** The font the title is shown in (the designer); null is the app's own font. */
    val nameFont: String? = null,
    /** The color the title is shown in (the designer); null is the app's own color. */
    val nameColor: Int? = null,
    /** The tile's cover when it is not the first page (item 43); null for the first page. */
    val cover: TileCover? = null,
    /**
     * The first page's pictures, bottom to top, each read small for the tile (the designer: a
     * note made from a picture shows that picture on its tile); null when it has none.
     */
    val pictures: List<Pair<com.atlvscw.slivernotes.note.Pic, Bitmap>>? = null,
    /** The first page's typed text (item 69), drawn on the tile at its own size; null when none. */
    val typed: List<com.atlvscw.slivernotes.proto.Item>? = null,
    /** The note's page setup, which places its typed text (the Margins box). */
    val typedSetup: com.atlvscw.slivernotes.note.PageSetup = com.atlvscw.slivernotes.note.PageSetup.DEFAULT,
    /** A locked note (item 735): its tile shows only a lock, and nothing of the note is read for it. */
    val locked: Boolean = false,
)

/**
 * A cover other than the first page (item 43): an image (its square picture, already cropped)
 * or a solid color with one line of text. [json] is the manifest's cover field as it is.
 */
class TileCover(
    val image: Bitmap?,
    val color: Int?,
    val text: String,
    val json: org.json.JSONObject,
    /** The color cover's pattern (the designer): one of CoverPatterns' IDs; "plain" for none. */
    val pattern: String = "plain",
) {
    val isImage: Boolean get() = json.optString("kind") == "image"
}

/** One row of the Move to box: a folder and how deep it sits under home. */
data class FolderPlace(val docId: String, val name: String, val depth: Int)

data class FolderContents(val folders: List<FolderItem>, val notes: List<NoteItem>)

/**
 * The last list read of each folder, kept in memory only (the designer: opening a folder waited
 * about a second). The home screen shows a folder's kept list at once, then reads the folder
 * again and shows what changed. A new read of a folder takes the place of its old list, so no
 * old copies pile up; the least recently used lists go first once the kept tile pictures pass
 * [LIMIT_KB]; and all of it is gone when the app closes.
 */
object FolderLists {
    /** How much the kept lists may hold, counted in kilobytes of their tile pictures: 64 MB. */
    private const val LIMIT_KB = 64 * 1024

    private val kept = object : android.util.LruCache<String, FolderContents>(LIMIT_KB) {
        override fun sizeOf(key: String, value: FolderContents): Int = costKb(value)
    }

    /** A list's size in kilobytes: its tile pictures, and a little for each item's own words and ink. */
    private fun costKb(list: FolderContents): Int {
        var bytes = 1024L * list.folders.size
        for (folder in list.folders) bytes += folder.image?.byteCount ?: 0
        for (note in list.notes) {
            bytes += 16L * 1024
            bytes += note.thumb?.byteCount ?: 0
            bytes += note.cover?.image?.byteCount ?: 0
            note.pictures?.forEach { bytes += it.second.byteCount }
        }
        return (bytes / 1024L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun key(tree: Uri, folderDocId: String, aToZ: Boolean): String = "$tree\n$folderDocId\n$aToZ"

    /** The kept list of the folder in that order, or null when there is none. */
    fun get(tree: Uri, folderDocId: String, aToZ: Boolean): FolderContents? = kept.get(key(tree, folderDocId, aToZ))

    /** Keeps [list] as the folder's list, in place of the one kept before. */
    fun put(tree: Uri, folderDocId: String, aToZ: Boolean, list: FolderContents) {
        kept.put(key(tree, folderDocId, aToZ), list)
    }
}

/** Reads what is inside a folder of the chosen storage folder (items 46, 49, 54). */
object Library {
    const val NOTE_EXTENSION = ".sliver"

    /** Never shown on the home or folder screens (item 103.7). */
    const val FAVORITES_FOLDER = "Favorite pens and colors"

    /** The added fonts' files (item 86; the designer). Never shown on the home or folder screens. */
    const val FONTS_FOLDER = "Sliver Fonts"

    /** The sticker collection's files (the designer). Never shown on the home or folder screens. */
    const val STICKERS_FOLDER = "Sliver Stickers"

    /** The Custom tab's templates' files (the designer). Never shown on the home or folder screens. */
    const val TEMPLATES_FOLDER = "Sliver Templates"

    private data class Child(val docId: String, val name: String, val mime: String, val modified: Long, val size: Long = -1L)

    fun rootDocId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)

    /**
     * The threads that read a folder's folders and notes, four at a time instead of one after
     * another (the designer: opening a folder waited about a second).
     */
    private val readers = java.util.concurrent.Executors.newFixedThreadPool(4) { work ->
        Thread(work, "folder-read").apply { isDaemon = true }
    }

    /** What a reader read. Anything that went wrong there is thrown here as it was. */
    private fun <T> taken(read: java.util.concurrent.Future<T>): T = try {
        read.get()
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    }

    /** Held while a tile's added fonts are made ready, so two readers never do it at once. */
    private val fontLock = Any()

    /** Held while a tile's ink is built into shapes, so two readers never do it at once. */
    private val inkLock = Any()

    fun list(context: Context, tree: Uri, folderDocId: String, aToZ: Boolean = true): FolderContents {
        val isRoot = folderDocId == rootDocId(tree)
        // Each folder and note is read on one of the readers; the results are taken in the
        // order the folder gave them, so the list comes out the same as reading one by one.
        val folderReads = mutableListOf<java.util.concurrent.Future<FolderItem>>()
        val noteReads = mutableListOf<java.util.concurrent.Future<NoteItem>>()
        for (child in children(context, tree, folderDocId)) {
            if (child.mime == Document.MIME_TYPE_DIR) {
                if (isRoot && (child.name == DataFolder.NAME || child.name == FAVORITES_FOLDER || child.name == Trash.FOLDER || child.name == FONTS_FOLDER || child.name == STICKERS_FOLDER || child.name == TEMPLATES_FOLDER)) continue
                folderReads += readers.submit(
                    java.util.concurrent.Callable { folderItem(context, tree, child.docId, child.name) },
                )
            } else if (child.name.endsWith(NOTE_EXTENSION, ignoreCase = true)) {
                // A note whose file has not changed since its tile was last read is not read again.
                val kept = keptTile(child)
                noteReads += if (kept != null) {
                    java.util.concurrent.CompletableFuture.completedFuture(kept)
                } else {
                    readers.submit(
                        java.util.concurrent.Callable {
                            noteItem(context, tree, child.docId, child.name, child.modified).also { keepTile(child, it) }
                        },
                    )
                }
            }
        }
        val folders = folderReads.map { taken(it) }
        val notes = noteReads.map { taken(it) }
        // Item 49: starred folders, other folders, starred notes, other notes; A to Z or Z to A.
        val byFolderName = compareBy<FolderItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val byNoteTitle = compareBy<NoteItem, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        val folderOrder = if (aToZ) byFolderName else byFolderName.reversed()
        val noteOrder = if (aToZ) byNoteTitle else byNoteTitle.reversed()
        return FolderContents(
            folders = folders.sortedWith(compareBy<FolderItem> { !it.starred }.then(folderOrder)),
            notes = notes.sortedWith(compareBy<NoteItem> { !it.starred }.then(noteOrder)),
        )
    }

    // ---- Note tiles kept between listings (item 567) ----
    //
    // Listing a folder read every note in it again, and built its first page's ink again, after
    // every tap that changed anything (a star, a delete, a new folder). A note's tile is now
    // kept as it was read, with its file's last changed time and size. While both are the same
    // the kept tile is given back as it is: nothing is read, and the tile's ink, already worked
    // out, is not worked out again. A file that changed in any way is read as before.

    private class KeptTile(val name: String, val modified: Long, val size: Long, val item: NoteItem)

    /** The kept tiles by the note's file, up to 64 MB of their pictures; the longest unused go first. */
    private val keptTiles = object : android.util.LruCache<String, KeptTile>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: KeptTile): Int {
            val it = value.item
            return 16 * 1024 + (it.thumb?.byteCount ?: 0) + (it.cover?.image?.byteCount ?: 0) + (it.ink?.size ?: 0) * 2048
        }
    }

    /** The tile kept for this note's file, when the file is as it was then; null to read it. */
    private fun keptTile(child: Child): NoteItem? {
        if (child.modified == 0L || child.size < 0L) return null
        val kept = keptTiles.get(child.docId) ?: return null
        return if (kept.name == child.name && kept.modified == child.modified && kept.size == child.size) kept.item else null
    }

    /** Keeps a tile just read. Not one whose file could not be read, or whose time or size is not known. */
    private fun keepTile(child: Child, item: NoteItem) {
        if (child.modified == 0L || child.size < 0L || item.firstPage == null) return
        keptTiles.put(child.docId, KeptTile(child.name, child.modified, child.size, item))
    }

    /**
     * Every folder under home, each followed by its own subfolders, A to Z. Folders in [skip] are
     * left out together with everything inside them, so a folder is never moved into itself.
     */
    fun allFolders(context: Context, tree: Uri, skip: Set<String>): List<FolderPlace> {
        val out = mutableListOf<FolderPlace>()
        fun walk(parent: String, depth: Int) {
            val dirs = children(context, tree, parent)
                .filter { it.mime == Document.MIME_TYPE_DIR && it.docId !in skip }
                .filterNot { depth == 0 && (it.name == DataFolder.NAME || it.name == FAVORITES_FOLDER || it.name == Trash.FOLDER || it.name == FONTS_FOLDER || it.name == STICKERS_FOLDER || it.name == TEMPLATES_FOLDER) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            for (d in dirs) {
                out += FolderPlace(d.docId, d.name, depth)
                if (depth < 20) walk(d.docId, depth + 1)
            }
        }
        walk(rootDocId(tree), 0)
        return out
    }

    /** A folder tile, with the color and star from the folder's settings file (item 103.6). */
    fun folderItem(context: Context, tree: Uri, docId: String, name: String): FolderItem {
        val inside = children(context, tree, docId)
        val settingsFile = inside
            .firstOrNull { it.name == FolderSettings.FILE_NAME }
            ?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.docId) }
        val values = FolderSettings.read(context, settingsFile)
        // An image cover (the designer): read at half size, plenty for a 112 dp wide tile.
        val image = if (values.coverKind == "image") {
            inside.firstOrNull { it.name == FolderSettings.COVER_FILE }?.let { file ->
                runCatching {
                    val bytes = Docs.readBytes(context, DocumentsContract.buildDocumentUriUsingTree(tree, file.docId))
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
                }.getOrNull()
            }
        } else {
            null
        }
        return FolderItem(
            docId, name, values.color, values.starred, values.nameFont,
            pattern = if (image == null) values.pattern ?: "plain" else "plain",
            image = image,
            nameColor = values.nameColor,
            panel = values.panel,
            panelFill = values.panelFill,
            nameY = values.nameY,
        )
    }

    /** A note tile. A note's star and cover are saved inside its .sliver file (item 103.6). */
    fun noteItem(context: Context, tree: Uri, docId: String, fileName: String, modified: Long): NoteItem {
        val peek = peekNote(context, DocumentsContract.buildDocumentUriUsingTree(tree, docId))
        return NoteItem(
            docId = docId,
            title = fileName.dropLast(NOTE_EXTENSION.length),
            lastChanged = modified,
            starred = peek?.starred ?: false,
            firstPage = peek?.firstPage,
            thumb = peek?.thumb,
            ink = peek?.ink,
            nameFont = peek?.nameFont,
            nameColor = peek?.nameColor,
            cover = peek?.cover,
            pictures = peek?.pictures,
            typed = peek?.typed,
            typedSetup = peek?.typedSetup ?: com.atlvscw.slivernotes.note.PageSetup.DEFAULT,
            locked = peek?.locked ?: false,
        )
    }

    private class Peek(
        val starred: Boolean,
        val firstPage: PageLook?,
        val thumb: Bitmap?,
        val ink: List<InkShape>?,
        val nameFont: String?,
        val cover: TileCover?,
        val pictures: List<Pair<com.atlvscw.slivernotes.note.Pic, Bitmap>>? = null,
        val typed: List<com.atlvscw.slivernotes.proto.Item>? = null,
        val typedSetup: com.atlvscw.slivernotes.note.PageSetup = com.atlvscw.slivernotes.note.PageSetup.DEFAULT,
        val nameColor: Int? = null,
        val locked: Boolean = false,
    )

    /** Tile-sized copies of pictures, by the picture's SHA-256, so a folder is listed again fast. */
    private val tilePictures = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** The longest side of a tile-sized picture, in pixels: plenty for a 112 dp tile. */
    private const val TILE_PICTURE_SIDE = 320

    /**
     * The pictures on [page] for a home tile: each read from the note's file once, shown turned
     * by its EXIF, and kept small. One that cannot be read (or is over 64 MB) is left out.
     */
    private fun tilePicturesOf(zip: ZipReader, manifest: Manifest, page: Page): List<Pair<com.atlvscw.slivernotes.note.Pic, Bitmap>>? {
        val on = com.atlvscw.slivernotes.note.Pictures.of(page.itemsList)
        if (on.isEmpty()) return null
        val mimes = manifest.assets()
        val out = ArrayList<Pair<com.atlvscw.slivernotes.note.Pic, Bitmap>>()
        for ((_, pic) in on) {
            var small = tilePictures.get(pic.asset)
            if (small == null) {
                small = try {
                    val mime = mimes[pic.asset] ?: continue
                    val entry = zip.entry("assets/${pic.asset}.${NoteFormat.assetExtension(mime)}") ?: continue
                    if (entry.size > 64L * 1024 * 1024) continue
                    val bytes = zip.read(entry)
                    android.graphics.ImageDecoder.decodeBitmap(
                        android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)),
                    ) { decoder, info, _ ->
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        val f = minOf(1f, TILE_PICTURE_SIDE.toFloat() / maxOf(w, h))
                        if (f < 1f) decoder.setTargetSize(maxOf(1, (w * f).toInt()), maxOf(1, (h * f).toInt()))
                    }
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
                if (small != null) tilePictures.put(pic.asset, small)
            }
            if (small != null) out += pic to small
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /**
     * Reads only the manifest and the first page's thumbnail from the note's archive (Appendix B
     * section 9, loading rule 4). A file that cannot be read shows a plain tile.
     */
    private fun peekNote(context: Context, uri: Uri): Peek? = try {
        FileSource.open(context, uri).use { source ->
            val zip = ZipReader(source)
            val manifest = Manifest.parse(zip.read(zip.entry(NoteFormat.MANIFEST_ENTRY)!!))
            // A locked note (item 735): only its star and its name's look, which need no password.
            if (manifest.locked) {
                return@use Peek(manifest.starred, null, null, null, manifest.nameFont, null, nameColor = manifest.nameColor, locked = true)
            }
            val first = manifest.pages().firstOrNull()
            val thumb = first?.let { page ->
                val id = page.optString("id")
                val fresh = page.optString("hash").isNotEmpty() && page.optString("thumbHash") == page.optString("hash")
                if (!fresh) null
                else zip.entry(NoteFormat.thumbEntry(id))?.let { e ->
                    runCatching { zip.read(e) }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                }
            }
            // The first page's ink for the tile, as kept shapes. A
            // page that cannot be read shows the tile without ink.
            val firstItems = first?.let { page ->
                zip.entry(NoteFormat.pageEntry(page.optString("id")))?.let { e ->
                    runCatching { Page.parseFrom(zip.read(e)) }.getOrNull()
                }
            }
            // One reader at a time: building the shapes uses working space the pens share.
            val ink = firstItems?.let { runCatching { synchronized(inkLock) { InkShapes.of(it) } }.getOrNull() }?.takeIf { it.isNotEmpty() }
            // The first page's pictures, small, for the tile (the designer).
            val pictures = firstItems?.let { runCatching { tilePicturesOf(zip, manifest, it) }.getOrNull() }
            // The first page's typed text for the tile (item 69). An added font is taken from
            // the app's fonts; one the app does not have shows in the app's own font here.
            val typed = firstItems?.let { com.atlvscw.slivernotes.note.TypedText.of(it.itemsList) }?.takeIf { it.isNotEmpty() }
            if (typed != null) {
                runCatching {
                    synchronized(fontLock) {
                        com.atlvscw.slivernotes.note.TypedFonts.readyNow(typed) { id -> FontStore(context).find(id)?.file }
                    }
                }
            }
            // The cover (item 43): an image cover's square picture is read from cache/cover.webp.
            val coverJson = manifest.cover
            val cover = when (coverJson.optString("kind")) {
                "image" -> {
                    // Read at half size (224 px), plenty for a 112 dp tile, so many image
                    // covers in one folder stay light on memory.
                    val half = BitmapFactory.Options().apply { inSampleSize = 2 }
                    val picture = zip.entry(NoteFormat.COVER_ENTRY)?.let { e ->
                        runCatching { zip.read(e) }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size, half) }
                    }
                    if (picture != null) TileCover(picture, null, coverJson.optString("text").take(40), coverJson) else null
                }
                "colorText" -> TileCover(
                    null,
                    Manifest.parseColor(coverJson.optString("color")) ?: 0xFF4700B5.toInt(),
                    coverJson.optString("text").take(40),
                    coverJson,
                    coverJson.optString("pattern").ifEmpty { "plain" },
                )
                else -> null
            }
            Peek(manifest.starred, first?.let { manifest.look(it) }, thumb, ink, manifest.nameFont, cover, pictures, typed, manifest.pageSetup, nameColor = manifest.nameColor)
        }
    } catch (_: Exception) {
        null
    }

    private fun children(context: Context, tree: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
        )
        val result = mutableListOf<Child>()
        try {
            context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    result += Child(
                        docId = c.getString(0),
                        name = c.getString(1) ?: "",
                        mime = c.getString(2) ?: "",
                        modified = if (c.isNull(3)) 0L else c.getLong(3),
                        size = if (c.isNull(4)) -1L else c.getLong(4),
                    )
                }
            }
        } catch (_: Exception) {
            // An unreadable folder shows as empty.
        }
        return result
    }
}
