package com.atlvscw.slivernotes.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import com.atlvscw.slivernotes.note.Pictures
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The sticker collection (the designer; handoff item 406): pictures the user added to use as
 * stickers, kept inside the app as stickers/<sha256>.<ext>, each file exactly as it was picked
 * (a see-through PNG stays see-through). Nothing leaves the tablet. A sticker put on a page is an
 * ordinary picture in that note's own file, so deleting one from the collection never changes a
 * note. The newest sticker comes first.
 */
object StickerStore {
    /** Goes up whenever the collection changes, so the panel is drawn again. */
    val version = mutableIntStateOf(0)

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, "stickers")

    private fun orderFile(context: Context): File = File(dir(context), "order.txt")

    private const val LINKS = "folder.json"
    private const val FAVORITES = "favorites.txt"

    /**
     * The starred stickers (the designer; handoff item 408), by their files' names here. Kept in
     * favorites.txt, with a copy of it in the Sliver Stickers folder so the stars travel with
     * the notes (a sticker's name here is made from its picture, so it is the same after the app
     * is installed again).
     */
    val favorites = androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())
    @Volatile private var favoritesRead = false

    private fun favoritesFile(context: Context): File = File(dir(context), FAVORITES)

    /** Reads the stars once. */
    fun loadFavorites(context: Context) {
        if (favoritesRead) return
        favoritesRead = true
        favorites.value = try {
            favoritesFile(context).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    /** Stars ([on]) or unstars the stickers [names]. */
    suspend fun setFavorite(context: Context, names: Collection<String>, on: Boolean) {
        val app = context.applicationContext
        loadFavorites(app)
        val now = if (on) favorites.value + names else favorites.value - names.toSet()
        if (now == favorites.value) return
        favorites.value = now
        val text = now.joinToString("\n")
        withContext(Dispatchers.IO) {
            try {
                favoritesFile(app).also { it.parentFile?.mkdirs() }.writeText(text)
            } catch (e: Exception) {
                Log.w("SliverNotes", "The sticker favorites could not be saved", e)
            }
        }
        mirror(app).writeSide(FAVORITES, text)
    }

    /**
     * The collection is matched with the "Sliver Stickers" folder in the notes folder (handoff
     * item 407; the designer), so it travels with the notes and a picture dropped into that
     * folder becomes a sticker. See [FolderMirror].
     */
    @Volatile private var mirror: FolderMirror? = null

    private fun mirror(context: Context): FolderMirror = mirror ?: synchronized(this) {
        mirror ?: FolderMirror(context, Library.STICKERS_FOLDER, File(dir(context), LINKS), takesPdf = false, hidden = true).also { mirror = it }
    }

    /** The names the stickers' files had where they were picked, for their files in the folder. */
    private val pickedNames = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Matches the collection with the Sliver Stickers folder. Call when the panel opens. */
    suspend fun sync(context: Context) {
        val app = context.applicationContext
        // No stars here yet (the app was installed again): the folder's copy brings them back.
        if (!favoritesFile(app).exists()) {
            val text = mirror(app).readSide(FAVORITES)
            if (text != null) {
                withContext(Dispatchers.IO) {
                    try {
                        favoritesFile(app).also { it.parentFile?.mkdirs() }.writeText(text)
                    } catch (_: Exception) {
                    }
                }
                favorites.value = text.lines().filter { it.isNotBlank() }.toSet()
                favoritesRead = true
            }
        }
        loadFavorites(app)
        val changed = mirror(app).sync(
            localIds = { list(app).map { it.name } },
            bringIn = { uri, _ -> addLocal(app, uri)?.let { listOf(it) } ?: emptyList() },
            takeOut = { names -> deleteLocal(app, names) },
            fileOf = { name -> (pickedNames[name] ?: "Sticker") to File(dir(app), name) },
            fallback = "Sticker",
        )
        if (changed) version.intValue++
    }

    /** Brings the picture at [uri] into the app's own copies, first in the order. Returns its file's name, or null. */
    private suspend fun addLocal(context: Context, uri: Uri): String? {
        val p = Pictures.prepare(context, uri) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val to = File(dir(context), p.file.name)
                if (!(to.exists() && to.length() == p.bytes)) {
                    to.parentFile?.mkdirs()
                    val tmp = File(to.path + ".part")
                    p.file.copyTo(tmp, overwrite = true)
                    if (!tmp.renameTo(to)) {
                        tmp.delete()
                        return@withContext null
                    }
                }
                synchronized(this@StickerStore) {
                    val now = list(context).map { it.name }
                    if (now.firstOrNull() != to.name || to.name !in namedInOrder(context)) writeOrder(context, listOf(to.name) + now.filter { it != to.name })
                }
                to.name
            } catch (e: Exception) {
                Log.w("SliverNotes", "A sticker could not be added", e)
                null
            }
        }
    }

    private fun namedInOrder(context: Context): Set<String> = try {
        orderFile(context).takeIf { it.exists() }?.readLines()?.toHashSet() ?: emptySet()
    } catch (_: Exception) {
        emptySet()
    }

    private fun deleteLocal(context: Context, names: List<String>) {
        val gone = names.toHashSet()
        synchronized(this) {
            for (n in names) {
                try {
                    File(dir(context), n).delete()
                } catch (_: Exception) {
                }
                thumbs.remove(n)
            }
            writeOrder(context, list(context).map { it.name }.filter { it !in gone })
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
        }
    } catch (_: Exception) {
        null
    }

    /** The stickers' files, newest first. */
    fun list(context: Context): List<File> {
        val d = dir(context)
        val files = d.listFiles { f -> f.isFile && f.name != "order.txt" && f.name != LINKS && f.name != FAVORITES && !f.name.endsWith(".part") }?.associateBy { it.name } ?: return emptyList()
        val named = try {
            orderFile(context).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val out = ArrayList<File>()
        for (n in named) files[n]?.let { out += it }
        // A file the list does not name (the list could not be written) still shows, last.
        val seen = named.toHashSet()
        for (f in files.values.sortedBy { it.name }) if (f.name !in seen) out += f
        return out
    }

    private fun writeOrder(context: Context, names: List<String>) {
        try {
            val f = orderFile(context)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".part")
            tmp.writeText(names.joinToString("\n"))
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: Exception) {
            Log.w("SliverNotes", "The sticker list could not be saved", e)
        }
    }

    /**
     * Adds the pictures [uris] to the collection (the last picked ends up first), and writes them
     * into the Sliver Stickers folder. One already in the collection is not added twice. Returns
     * how many could not be read.
     */
    suspend fun add(context: Context, uris: List<Uri>): Int {
        val app = context.applicationContext
        var failed = 0
        var added = 0
        for (uri in uris) {
            val name = addLocal(app, uri)
            if (name == null) {
                failed++
                continue
            }
            displayName(app, uri)?.let { pickedNames.putIfAbsent(name, it) }
            added++
        }
        if (added > 0) {
            version.intValue++
            sync(app)
        }
        return failed
    }

    /**
     * The keyboard sticker button (the designer; handoff items 415.3, 420, 421): adds the one
     * picture a keyboard sent, first in the collection, and writes it into the Sliver Stickers
     * folder. Returns its file's name, or null when it could not be read. Its own copy of [add]'s
     * steps, so [add] is unchanged.
     */
    suspend fun addFromKeyboard(context: Context, uri: Uri): String? {
        val app = context.applicationContext
        val name = addLocal(app, uri) ?: return null
        displayName(app, uri)?.let { pickedNames.putIfAbsent(name, it) }
        version.intValue++
        sync(app)
        return name
    }

    /**
     * Takes [files] out of the collection and out of the Sliver Stickers folder. Notes that
     * already hold them keep their own copies.
     */
    suspend fun delete(context: Context, files: List<File>) {
        if (files.isEmpty()) return
        val app = context.applicationContext
        val names = files.map { it.name }
        withContext(Dispatchers.IO) { deleteLocal(app, names) }
        version.intValue++
        setFavorite(app, names, false)
        mirror(app).removed(names)
    }

    // ---- Small pictures for the panel ----

    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cachedThumb(file: File): Bitmap? = thumbs.get(file.name)

    /** The sticker as a small picture, at most [sizePx] on its longer side, turned as its file says. */
    suspend fun thumb(file: File, sizePx: Int): Bitmap? {
        cachedThumb(file)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val longer = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
                    val k = (sizePx.toFloat() / longer).coerceAtMost(1f)
                    decoder.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                thumbs.put(file.name, bmp)
                bmp
            } catch (e: Exception) {
                // A kind ImageDecoder cannot open: the older decoder may.
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= sizePx) sample *= 2
                    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.also { thumbs.put(file.name, it) }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
