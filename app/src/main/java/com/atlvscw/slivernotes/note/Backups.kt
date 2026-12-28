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

    // ---- A locked note (item 735) ----
    //
    // Its backups sit scrambled under locked/ in its file and open only with its password. These
    // are their own copies of the functions above, so nothing changes for a note with no lock.
    //
    // With random names (item 750) the note's real list of contents says which stored name is
    // which piece; [names] below is that map, and null for a note locked before random names.

    private fun lockedName(name: String) = NoteLock.LOCKED_FOLDER + name

    /** The real list of contents of the locked note in [zip], whichever way it was locked. */
    private fun realEntry(zip: ZipReader): ZipEntryInfo? =
        zip.entry(NoteFormat.LOCKED_LIST_ENTRY) ?: zip.entry(lockedName(NoteFormat.MANIFEST_ENTRY))

    private fun realList(zip: ZipReader, noteKey: NoteLock.Key): Manifest {
        val entry = realEntry(zip) ?: throw IOException("No manifest")
        return Manifest.parse(NoteLock.open(noteKey, entry.name, zip.read(entry)))
    }

    /** The scrambled piece [name] of the locked note in [zip]. */
    private fun lockedEntry(zip: ZipReader, names: org.json.JSONObject?, name: String): ZipEntryInfo? {
        if (names == null) return zip.entry(lockedName(name))
        return names.optString(name).takeIf { it.isNotEmpty() }?.let { zip.entry(NoteLock.LOCKED_FOLDER + it) }
    }

    private fun lockedTimes(zip: ZipReader, names: org.json.JSONObject?): List<String> {
        if (names != null) {
            val out = ArrayList<String>()
            for (n in names.keys()) {
                if (!n.startsWith(PREFIX) || !n.endsWith("/manifest.json")) continue
                val t = n.removePrefix(PREFIX).removeSuffix("/manifest.json")
                if (!t.contains('/') && millis(t) != null && lockedEntry(zip, names, n) != null) out += t
            }
            return out.sorted()
        }
        val prefix = lockedName(PREFIX)
        return zip.entries.mapNotNull { e ->
            val n = e.name
            if (!n.startsWith(prefix) || !n.endsWith("/manifest.json")) return@mapNotNull null
            n.removePrefix(prefix).removeSuffix("/manifest.json").takeIf { !it.contains('/') && millis(it) != null }
        }.sorted()
    }

    /** The key of the locked note in [zip], or null when [password] is not its password. */
    private fun lockedKey(zip: ZipReader, password: String): NoteLock.Key? {
        val entry = zip.entry(NoteLock.LOCK_ENTRY) ?: throw IOException("The note is not locked")
        return NoteLock.unlock(NoteLock.Header.parse(String(zip.read(entry), Charsets.UTF_8)), password)
    }

    /**
     * The backup times of a locked note file, newest first, for the Backups box. Null when
     * [password] is not the note's password. Takes about half a second, so never on the main thread.
     */
    fun listLocked(context: Context, uri: Uri, password: String): List<String>? = try {
        FileSource.open(context, uri).use { src ->
            val zip = ZipReader(src)
            val noteKey = lockedKey(zip, password)
            if (noteKey == null) {
                null
            } else {
                try {
                    lockedTimes(zip, realList(zip, noteKey).lockNames()).reversed()
                } finally {
                    noteKey.wipe()
                }
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * [release] for a locked note: the copy comes out locked too, under the same password, so
     * nothing of the note is ever written unscrambled. Throws [WrongPasswordException] when
     * [password] is not the note's password. The note itself never changes.
     */
    fun releaseLocked(
        context: Context,
        tree: Uri,
        parentDocId: String,
        noteDocId: String,
        title: String,
        time: String,
        password: String,
    ): String {
        val noteUri = Docs.uri(tree, noteDocId)
        val out = File(context.cacheDir, "release-${System.nanoTime()}.sliver")
        try {
            FileSource.open(context, noteUri).use { src ->
                val zip = ZipReader(src)
                val lockEntry = zip.entry(NoteLock.LOCK_ENTRY) ?: throw IOException("The note is not locked")
                val lockBytes = zip.read(lockEntry)
                val noteKey = lockedKey(zip, password) ?: throw WrongPasswordException()
                try {
                    val current = realList(zip, noteKey)
                    val names = current.lockNames()
                    fun plain(name: String): ByteArray? =
                        lockedEntry(zip, names, name)?.let { NoteLock.open(noteKey, it.name, zip.read(it)) }
                    val manifests = LinkedHashMap<String, Manifest>()
                    for (t in lockedTimes(zip, names)) {
                        runCatching { plain(manifestEntry(t))?.let { Manifest.parse(it) } }.getOrNull()?.let { manifests[t] = it }
                    }
                    val backup = manifests[time] ?: throw IOException("Backup not found")
                    val live = HashMap<String, ZipEntryInfo>()
                    for (p in current.pages()) {
                        val id = p.optString("id")
                        lockedEntry(zip, names, NoteFormat.pageEntry(id))?.let { live[key(id, p.optString("hash"))] = it }
                    }
                    val stored = HashMap<String, ZipEntryInfo>()
                    for ((t, bm) in manifests) {
                        for (page in bm.pages()) {
                            val id = page.optString("id")
                            val entry = lockedEntry(zip, names, pageEntry(t, id)) ?: continue
                            stored.putIfAbsent(key(id, page.optString("hash")), entry)
                        }
                    }
                    val m = backup.copy()
                    // With random names the copy gets its own map. A piece only opens under the
                    // name it is stored by, so each one keeps that name and is copied as it is.
                    val nextNames: org.json.JSONObject? = if (names != null) org.json.JSONObject() else null
                    val taken = HashSet<String>()
                    FileOutputStream(out).use { fos ->
                        val bos = BufferedOutputStream(fos, 64 * 1024)
                        val zw = ZipWriter(bos)
                        zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                        zw.addStored(NoteLock.LOCK_ENTRY, lockBytes)
                        for (page in m.pages()) {
                            val id = page.optString("id")
                            val k = key(id, page.optString("hash"))
                            val entry = live[k] ?: stored[k] ?: throw IOException("A page of this backup is missing")
                            val target = lockedName(NoteFormat.pageEntry(id))
                            if (nextNames != null) {
                                if (taken.add(entry.name)) {
                                    zip.copyRaw(entry, zw)
                                    nextNames.put(NoteFormat.pageEntry(id), entry.name.removePrefix(NoteLock.LOCKED_FOLDER))
                                } else {
                                    val fresh = NoteFormat.newLockedId()
                                    val stored = NoteLock.LOCKED_FOLDER + fresh
                                    zw.addStored(stored, NoteLock.seal(noteKey, stored, NoteLock.open(noteKey, entry.name, zip.read(entry))))
                                    nextNames.put(NoteFormat.pageEntry(id), fresh)
                                }
                            } else if (entry.name == target) {
                                zip.copyRaw(entry, zw)
                            } else {
                                // A scrambled piece only opens under its own name, so a page kept
                                // under a backup's name is scrambled again under its page name.
                                zw.addStored(target, NoteLock.seal(noteKey, target, NoteLock.open(noteKey, entry.name, zip.read(entry))))
                            }
                            // The copy has no thumbnails, so its pages are drawn from their settings.
                            page.remove("thumbHash")
                        }
                        for ((assetKey, mime) in m.assets()) {
                            val inner = "assets/$assetKey.${NoteFormat.assetExtension(mime)}"
                            val entry = lockedEntry(zip, names, inner) ?: continue
                            if (nextNames != null && !taken.add(entry.name)) continue
                            zip.copyRaw(entry, zw)
                            nextNames?.put(inner, entry.name.removePrefix(NoteLock.LOCKED_FOLDER))
                        }
                        m.setLockNames(nextNames)
                        val realName = if (nextNames != null) NoteFormat.LOCKED_LIST_ENTRY else lockedName(NoteFormat.MANIFEST_ENTRY)
                        zw.addStored(realName, NoteLock.seal(noteKey, realName, m.toBytes()))
                        zw.addDeflated(
                            NoteFormat.MANIFEST_ENTRY,
                            m.lockedCover(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH).toBytes(),
                        )
                        zw.finish()
                        bos.flush()
                        fos.fd.sync()
                    }
                    checkLockedCopy(out, noteKey)
                } finally {
                    noteKey.wipe()
                }
            }
            if (!NoteDocs.isValidNote(out)) throw IOException("The copy did not check out")
            val newTitle = Docs.uniqueBase(context, tree, parentDocId, "$title-backup", NoteDocs.EXTENSION)
            val newDoc = Docs.createFile(context, tree, parentDocId, "$newTitle${NoteDocs.EXTENSION}")
            val newUri = Docs.uri(tree, newDoc)
            try {
                NoteDocs.overwrite(context, newUri, out)
                if (!NoteDocs.isValidNote(context, newUri) || !NoteSession.isLocked(context, newUri)) {
                    throw IOException("The copy did not check out")
                }
            } catch (e: Exception) {
                Docs.delete(context, tree, newDoc)
                throw e
            }
            return newTitle
        } finally {
            out.delete()
        }
    }

    /**
     * Opens the locked copy [file] with the note's key: its list of contents must open and be
     * marked locked on the outside, every page must open under its own name, and nothing in the
     * file may sit outside the locked folder but the three readable pieces.
     */
    private fun checkLockedCopy(file: File, noteKey: NoteLock.Key) {
        FileSource.open(file).use { src ->
            val zip = ZipReader(src)
            val cover = Manifest.parse(zip.read(zip.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
            if (!cover.locked) throw IOException("The copy is not marked locked")
            val real = realList(zip, noteKey)
            val names = real.lockNames()
            for (page in real.pages()) {
                val entry = lockedEntry(zip, names, NoteFormat.pageEntry(page.optString("id")))
                    ?: throw IOException("A page of the copy is missing")
                NoteLock.open(noteKey, entry.name, zip.read(entry))
            }
            for (e in zip.entries) {
                val n = e.name
                if (n != NoteFormat.MIMETYPE_ENTRY && n != NoteLock.LOCK_ENTRY && n != NoteFormat.MANIFEST_ENTRY &&
                    !n.startsWith(NoteLock.LOCKED_FOLDER)
                ) {
                    throw IOException("The copy holds a piece that is not locked")
                }
            }
        }
    }
}
