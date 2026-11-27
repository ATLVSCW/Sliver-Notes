package com.atlvscw.slivernotes.note

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import android.util.LruCache
import com.atlvscw.slivernotes.proto.Page
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** A PDF that asks for a password (item 58). Not supported yet; see design repo issue. */
class PdfLockedException : IOException("This PDF has a password")

/** A file that is not a PDF Android can read. */
class NotAPdfException : IOException("Not a readable PDF")

/** The import was canceled. */
class ImportCanceledException : IOException("Canceled")

/**
 * A picked PDF, copied into the app's PDF cache and measured, ready to become note pages
 * (item 58; Appendix B sections 4 and 6 rule 5). The PDF is stored whole, never rasterized.
 */
class PreparedPdf(
    val sha: String,
    val file: File,
    val bytes: Long,
    /** Each page's own size in points, so every page keeps its own shape. */
    val sizes: List<Pair<Float, Float>>,
    /** The file name without .pdf, cleaned like every other name. */
    val title: String,
)

/** Imported PDFs: the cached copies the app draws from, and getting a picked PDF ready. */
object PdfAssets {

    /**
     * The empty page every imported PDF page starts with. A page whose manifest hash is this one
     * and that has no page file yet is read as empty, so inserting a 2,500 page book does not
     * write 2,500 files before the note closes; the repack writes them (item 67).
     */
    val EMPTY_PAGE: ByteArray = Page.newBuilder().setFormatVersion(NoteFormat.FORMAT_VERSION).build().toByteArray()
    val EMPTY_PAGE_HASH: String = NoteFormat.sha256(EMPTY_PAGE)

    /** The app's own copy of a PDF, by its SHA-256, which PdfRenderer draws from (section 9 rule 7). */
    fun cacheFile(context: Context, sha: String) = File(File(context.cacheDir, "pdf"), "$sha.pdf")

    /**
     * Most room the copies of imported PDFs may take in the cache (the designer: 4 GB after
     * all the notes were moved over). Every note keeps its PDF inside its own file, so a copy that is
     * removed is made again from the note the next time the note needs it.
     */
    private const val CACHE_LIMIT = 2L * 1024 * 1024 * 1024

    /** A copy used this recently is never removed (an import or a note may be about to use it). */
    private const val RECENT_MS = 10 * 60 * 1000L

    /**
     * The PDFs imported since the app was started: their copies are never removed in this run,
     * so a copy cannot go while its note is still being made from it, however long that takes.
     */
    private val held: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** A note used the copy [file]: its time stamp says when it was last used. */
    fun touch(file: File) {
        try {
            file.setLastModified(System.currentTimeMillis())
        } catch (_: Exception) {
        }
    }

    /**
     * Keeps the copies of imported PDFs under 2 GB (the designer): while they take more, the
     * copy used longest ago is removed first, then the next oldest, until they fit. Never the
     * copy of a PDF in [keep] (an open note's), and never one used in the last 10 minutes.
     */
    @Synchronized
    fun trim(context: Context, keep: Set<String>) {
        val dir = File(context.cacheDir, "pdf")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".pdf") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= CACHE_LIMIT) return
        val now = System.currentTimeMillis()
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= CACHE_LIMIT) break
            val sha = file.name.removeSuffix(".pdf")
            if (sha in keep || sha in held) continue
            if (now - file.lastModified() < RECENT_MS) continue
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    /** Makes [target] the same file as [source]: a hard link (no extra space) or else a copy. */
    fun linkOrCopy(source: File, target: File) {
        target.parentFile?.mkdirs()
        target.delete()
        try {
            Os.link(source.path, target.path)
            return
        } catch (_: Exception) {
            // Different file systems or no link support: copy instead.
        }
        val tmp = File(target.path + ".tmp")
        source.inputStream().use { input ->
            FileOutputStream(tmp).use { out ->
                input.copyTo(out, 64 * 1024)
                out.fd.sync()
            }
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Could not place ${target.name}")
        }
    }

    /**
     * Copies a picked PDF into the cache (named by its SHA-256, so the same PDF is kept once),
     * then reads each page's size. The original is only read, never changed (item 58).
     * [progress] gets (pages measured, page count) while it works; [canceled] stops it.
     */
    fun prepare(
        context: Context,
        uri: Uri,
        progress: (Int, Int) -> Unit = { _, _ -> },
        canceled: () -> Boolean = { false },
    ): PreparedPdf {
        val dir = File(context.cacheDir, "pdf").apply { mkdirs() }
        val temp = File(dir, "incoming-${System.nanoTime()}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read $uri")
            input.use { ins ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (canceled()) throw ImportCanceledException()
                        val n = ins.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        size += n
                    }
                    out.fd.sync()
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val file = cacheFile(context, sha)
            if (file.exists() && file.length() == size) {
                temp.delete()
            } else if (!temp.renameTo(file)) {
                throw IOException("Could not keep the PDF")
            }
            held.add(sha)
            touch(file)
            NoteIO.trimPdfCache(context)
            val sizes = measure(file, progress, canceled)
            // Measuring a big book takes a while: the copy counts as just used again, so the
            // cleanup leaves it alone until the note is made from it.
            touch(file)
            return PreparedPdf(sha, file, size, sizes, titleFor(context, uri))
        } finally {
            temp.delete()
        }
    }

    /** Each page's size in points (1/72 inch), as PdfRenderer reports it. */
    private fun measure(file: File, progress: (Int, Int) -> Unit, canceled: () -> Boolean): List<Pair<Float, Float>> {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(pfd)
        } catch (_: SecurityException) {
            pfd.close()
            throw PdfLockedException()
        } catch (e: Exception) {
            pfd.close()
            throw NotAPdfException()
        }
        try {
            val count = renderer.pageCount
            if (count <= 0) throw NotAPdfException()
            val out = ArrayList<Pair<Float, Float>>(count)
            for (i in 0 until count) {
                if (canceled()) throw ImportCanceledException()
                renderer.openPage(i).use { p ->
                    val w = p.width.toFloat().takeIf { it > 0f } ?: NoteFormat.LETTER_WIDTH.toFloat()
                    val h = p.height.toFloat().takeIf { it > 0f } ?: NoteFormat.LETTER_HEIGHT.toFloat()
                    out += w to h
                }
                if (i % 25 == 0 || i == count - 1) progress(i + 1, count)
            }
            return out
        } finally {
            renderer.close()
            pfd.close()
        }
    }

    /** The PDF's file name without .pdf, cleaned like every other name; "PDF" if it has none. */
    private fun titleFor(context: Context, uri: Uri): String {
        val shown = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
        val bare = shown?.let { if (it.lowercase(Locale.ROOT).endsWith(".pdf")) it.dropLast(4) else it }
        val clean = bare?.filterNot { it in "/\\:*?\"<>|\n\r\t" }?.trim()?.take(50)
        return if (clean.isNullOrEmpty()) "PDF" else clean
    }
}

/**
 * Draws PDF pages with Android's built-in PdfRenderer (Appendix B section 6 rule 5, section 9
 * rule 7). One thread does all PDF drawing, one page at a time, as PdfRenderer needs; finished
 * page images are kept in a small memory cache. A page that leaves the screen before its turn is
 * skipped.
 */
object PdfPages {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "sliver-pdf") }
    private val dispatcher = executor.asCoroutineDispatcher()

    private class OpenPdf(val file: File, val pfd: ParcelFileDescriptor, val renderer: PdfRenderer)

    /** Open PDFs, newest use last; at most two stay open. Used only on the PDF thread. */
    private val open = LinkedHashMap<String, OpenPdf>(4, 0.75f, true)

    /** Page images by PDF, page and width; about 96 MB of them at most. */
    private val images = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun key(sha: String, page: Int, widthPx: Int) = "$sha/$page/$widthPx"

    /** The page's image if it is already drawn at this width. */
    fun cached(sha: String, page: Int, widthPx: Int): Bitmap? = images.get(key(sha, page, widthPx))

    /** Draws the page [widthPx] wide, off the main thread. Null if it cannot be drawn. */
    suspend fun render(file: File, sha: String, page: Int, widthPx: Int): Bitmap? {
        cached(sha, page, widthPx)?.let { return it }
        return withContext(dispatcher) {
            ensureActive()
            cached(sha, page, widthPx) ?: draw(file, sha, page, widthPx)?.also { images.put(key(sha, page, widthPx), it) }
        }
    }

    /** For the note thread (thumbnails): waits for the page to be drawn. Not kept in the cache. */
    // ---- The sharp pictures for zooming in (master item 113.11; handoff item 151) ----
    //
    // Above 100% a PDF page's picture is the 100% one shown bigger. Once the zoom and the pages
    // have come to rest, the part of the page on the screen is drawn again at the zoom's own
    // sharpness, the same part and the same moment as the page's ink ([InkPages.sharpen]). The
    // PDF part itself is not rebuilt (master item 113.10): this is one more picture from the same
    // PdfRenderer, on the same thread.

    /** By PDF and page. Locked on itself. */
    private val sharp = HashMap<String, SharpTile>()

    /** Goes up when a sharp picture is new or gone, so the pages are drawn again. Main thread only. */
    val sharpVersion = androidx.compose.runtime.mutableIntStateOf(0)

    fun sharpCached(sha: String, page: Int): SharpTile? = synchronized(sharp) { sharp["$sha/$page"] }

    /** Keeps only the sharp pictures named in [keep] ("sha/page"); none when it is null. Main thread. */
    fun keepSharp(keep: Set<String>?) {
        val changed = synchronized(sharp) {
            val before = sharp.size
            if (keep == null) sharp.clear() else sharp.keys.retainAll(keep)
            sharp.size != before
        }
        if (changed) sharpVersion.intValue++
    }

    /**
     * Makes the sharp picture of a PDF page for a page [zoomWidth] pixels wide, when it has none
     * that holds [need] (left, top, right, bottom, in that page's pixels). The new one reaches
     * [grow] pixels farther on every side. Returns true when a new picture was made.
     */
    suspend fun sharpen(file: File, sha: String, page: Int, widthPx: Int, zoomWidth: Float, need: IntArray, grow: Int): Boolean {
        if (need[2] <= need[0] || need[3] <= need[1]) return false
        val key = "$sha/$page"
        return withContext(dispatcher) {
            val old = synchronized(sharp) { sharp[key] }
            if (old != null && old.baseWidthPx == widthPx && kotlin.math.abs(old.zoomWidth - zoomWidth) < 0.01f &&
                need[0] >= old.left && need[1] >= old.top &&
                need[2] <= old.left + old.bitmap.width && need[3] <= old.top + old.bitmap.height
            ) return@withContext false
            ensureActive()
            val tile = try {
                val r = renderer(file, sha)
                if (page !in 0 until r.pageCount) {
                    null
                } else {
                    r.openPage(page).use { p ->
                        val scale = zoomWidth / maxOf(1, p.width)
                        val pageH = (p.height * scale).roundToInt()
                        val l = maxOf(0, need[0] - grow)
                        val t = maxOf(0, need[1] - grow)
                        val right = minOf(zoomWidth.roundToInt(), need[2] + grow)
                        val bottom = minOf(pageH, need[3] + grow)
                        if (right <= l || bottom <= t) {
                            null
                        } else {
                            val bitmap = Bitmap.createBitmap(right - l, bottom - t, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.WHITE)
                            val m = android.graphics.Matrix()
                            m.setScale(scale, scale)
                            m.postTranslate(-l.toFloat(), -t.toFloat())
                            p.render(bitmap, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            SharpTile(bitmap, zoomWidth, widthPx, l, t)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("SliverNotes", "A PDF page's sharp picture could not be drawn", e)
                open.remove(sha)?.let { close(it) }
                null
            } catch (e: OutOfMemoryError) {
                Log.w("SliverNotes", "No memory for a PDF page's sharp picture", e)
                null
            }
            if (tile == null) return@withContext false
            synchronized(sharp) { sharp[key] = tile }
            true
        }
    }

    fun renderBlocking(file: File, sha: String, page: Int, widthPx: Int): Bitmap? = try {
        executor.submit(Callable { draw(file, sha, page, widthPx) }).get()
    } catch (e: Exception) {
        Log.w("SliverNotes", "A PDF page could not be drawn", e)
        null
    }

    private fun renderer(file: File, sha: String): PdfRenderer {
        open[sha]?.let { if (it.file.path == file.path && file.exists()) return it.renderer }
        open.remove(sha)?.let { close(it) }
        while (open.size >= 2) {
            val eldest = open.entries.first()
            open.remove(eldest.key)
            close(eldest.value)
        }
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = try {
            PdfRenderer(pfd)
        } catch (e: Exception) {
            pfd.close()
            throw e
        }
        open[sha] = OpenPdf(file, pfd, r)
        return r
    }

    private fun close(p: OpenPdf) {
        runCatching { p.renderer.close() }
        runCatching { p.pfd.close() }
    }

    /**
     * Draws one page onto white (page and line colors never change PDF pages, item 45). Links,
     * comments and form fields are drawn as they look; nothing is clickable (item 59).
     */
    private fun draw(file: File, sha: String, page: Int, widthPx: Int): Bitmap? = try {
        val r = renderer(file, sha)
        if (page !in 0 until r.pageCount) {
            null
        } else {
            r.openPage(page).use { p ->
                val w = widthPx.coerceIn(1, 4096)
                val h = (w.toFloat() * p.height / maxOf(1, p.width)).roundToInt().coerceIn(1, 8192)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
    } catch (e: Exception) {
        Log.w("SliverNotes", "A PDF page could not be drawn", e)
        open.remove(sha)?.let { close(it) }
        null
    }
}
