package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.storage.Docs
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Backups inside the note's own .sliver file (item 105, Appendix B section 3): backups/<UTC time>/
 * holds that version's manifest.json and only the pages not kept anywhere else in the file.
 *
 * How a page is found for a backup: each backup's manifest lists every page with its hash. A
 * page is looked up by its ID and hash, first among the note's live pages, then in every backup
 * folder. So a backup only stores a page once it has changed in the note; the repack keeps the
 * old version for any backup that still needs it.
 */
object Backups {
    /** Up to 30 per note (item 105). */
    const val MAX = 30

    /** At most one every 5 minutes, plus one on close (item 105). */
    const val MIN_GAP_MS = 5 * 60 * 1000L

    private const val PREFIX = "backups/"

    fun manifestEntry(time: String) = "$PREFIX$time/manifest.json"
    fun pageEntry(time: String, pageId: String) = "$PREFIX$time/pages/$pageId.pb"

    private fun format() = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /** A backup folder name: its UTC time, like 20261107T231500Z. */
    fun newTime(): String = format().format(java.util.Date())

    fun millis(time: String): Long? = try {
        format().parse(time)?.time
    } catch (_: Exception) {
        null
    }

    /** Backup times found in the archive, oldest first. */
    fun times(zip: ZipReader): List<String> = zip.entries.mapNotNull { e ->
        val n = e.name
        if (!n.startsWith(PREFIX) || !n.endsWith("/manifest.json")) return@mapNotNull null
        n.removePrefix(PREFIX).removeSuffix("/manifest.json").takeIf { !it.contains('/') && millis(it) != null }
    }.sorted()

    fun key(pageId: String, hash: String) = "$pageId:$hash"

    /** Every page of every backup in the archive that is stored in a backup folder, by key. */
    fun storedPages(zip: ZipReader, manifests: Map<String, Manifest>): Map<String, ZipEntryInfo> {
        val out = HashMap<String, ZipEntryInfo>()
        for ((time, m) in manifests) {
            for (page in m.pages()) {
                val id = page.optString("id")
                val entry = zip.entry(pageEntry(time, id)) ?: continue
                out.putIfAbsent(key(id, page.optString("hash")), entry)
            }
        }
        return out
    }

    fun readManifests(zip: ZipReader): Map<String, Manifest> {
        val out = LinkedHashMap<String, Manifest>()
        for (t in times(zip)) {
            val e = zip.entry(manifestEntry(t)) ?: continue
            runCatching { Manifest.parse(zip.read(e)) }.getOrNull()?.let { out[t] = it }
        }
        return out
    }

    /** The backup times of a note file, newest first, for the Backups box (item 105). */
    fun list(context: Context, uri: Uri): List<String> = try {
        FileSource.open(context, uri).use { times(ZipReader(it)).reversed() }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * Release a backup (item 105): an exact copy of the whole note as it was at [time], put beside
     * the note as "<title>-backup" (the name clash rule of item 51 for a second copy). The note
     * itself never changes. Returns the new copy's title.
     */
    fun release(context: Context, tree: Uri, parentDocId: String, noteDocId: String, title: String, time: String): String {
        val noteUri = Docs.uri(tree, noteDocId)
        val out = File(context.cacheDir, "release-${System.nanoTime()}.sliver")
        try {
            FileSource.open(context, noteUri).use { src ->
                val zip = ZipReader(src)
                val manifests = readManifests(zip)
                val backup = manifests[time] ?: throw IOException("Backup not found")
                val current = Manifest.parse(zip.read(zip.entry(NoteFormat.MANIFEST_ENTRY)!!))
                val live = HashMap<String, ZipEntryInfo>()
                for (p in current.pages()) {
                    val id = p.optString("id")
                    zip.entry(NoteFormat.pageEntry(id))?.let { live[key(id, p.optString("hash"))] = it }
                }
                val stored = storedPages(zip, manifests)
                val m = backup.copy()
                FileOutputStream(out).use { fos ->
                    val bos = BufferedOutputStream(fos, 64 * 1024)
                    val zw = ZipWriter(bos)
                    zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                    for (page in m.pages()) {
                        val id = page.optString("id")
                        val k = key(id, page.optString("hash"))
                        val entry = live[k] ?: stored[k] ?: throw IOException("A page of this backup is missing")
                        zip.copyRaw(entry, zw, NoteFormat.pageEntry(id))
                        // The copy has no thumbnails, so its tile draws the page from its settings.
                        page.remove("thumbHash")
                    }
                    for ((assetKey, mime) in m.assets()) {
                        val name = "assets/$assetKey.${NoteFormat.assetExtension(mime)}"
                        zip.entry(name)?.let { zip.copyRaw(it, zw) }
                    }
                    zw.addDeflated(NoteFormat.MANIFEST_ENTRY, m.toBytes())
                    zw.finish()
                    bos.flush()
                    fos.fd.sync()
                }
            }
            if (!NoteDocs.isValidNote(out)) throw IOException("The copy did not check out")
            val newTitle = Docs.uniqueBase(context, tree, parentDocId, "$title-backup", NoteDocs.EXTENSION)
            val newDoc = Docs.createFile(context, tree, parentDocId, "$newTitle${NoteDocs.EXTENSION}")
            val newUri = Docs.uri(tree, newDoc)
            try {
                NoteDocs.overwrite(context, newUri, out)
                if (!NoteDocs.isValidNote(context, newUri)) throw IOException("The copy did not check out")
            } catch (e: Exception) {
                Docs.delete(context, tree, newDoc)
                throw e
            }
            return newTitle
        } finally {
            out.delete()
        }
    }
}
