package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.Docs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * All note file work runs here, one job at a time and never on the main thread, so drawing never
 * waits on storage and saves never overlap (Appendix B section 7, while editing rules 2 and 6).
 */
object NoteIO {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "sliver-note-io") }
    val dispatcher = executor.asCoroutineDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Open notes by working folder path. */
    internal val sessions = ConcurrentHashMap<String, NoteSession>()

    fun post(block: () -> Unit) = executor.execute {
        try {
            block()
        } catch (e: Exception) {
            Log.e("SliverNotes", "Note save failed", e)
        }
    }

    /** Hidden working folders live in app storage that Android never backs up (section 7). */
    fun workingRoot(context: Context) = File(context.noBackupFilesDir, "working")

    /** noteKey is a hash of the note's path (section 7, working folder rule 1). */
    fun workDirFor(context: Context, uri: Uri) =
        File(workingRoot(context), NoteFormat.sha256(uri.toString().toByteArray()).take(32))

    /**
     * Keeps the cache's copies of imported PDFs under 4 GB, removing the ones used longest ago
     * first and never an open note's (the designer; [PdfAssets.trim]). Runs on the note thread.
     */
    fun trimPdfCache(context: Context) {
        val app = context.applicationContext
        post { PdfAssets.trim(app, sessions.values.flatMapTo(HashSet()) { it.usedPdfs }) }
    }

    /**
     * Where a locked note's pictures, PDFs, recordings and fonts are kept unscrambled while it is
     * open, one folder per open note, in app storage that Android never backs up. Emptied when
     * the note closes, at every start of the app, and by [LockedScratchJob].
     */
    fun lockedRoot(context: Context) = File(context.noBackupFilesDir, "locked")

    /** Pictures and pages copied out of a locked note, to paste while the app is open. */
    fun lockedClip(context: Context) = File(lockedRoot(context), LOCKED_CLIP)

    private const val LOCKED_CLIP = "clip"
    internal const val LOCKED_IMPORTS = "imports.txt"
    private const val LOCKED_WIPE_JOB = 735001
    private const val LOCKED_WIPE_AFTER_MS = 15L * 60 * 1000

    /** The scratch folders of the locked notes that are open now, by path. */
    internal val lockedOpen: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Empties the locked notes' scratch area: every folder there but those of notes open now, and
     * the copied pictures and pages once no locked note is open. Nothing else is touched: not a
     * note with no lock, and no note's working folder of unsaved changes.
     */
    fun wipeLockedScratch(context: Context) {
        val dirs = lockedRoot(context).listFiles() ?: return
        for (dir in dirs) {
            if (dir.path in lockedOpen) continue
            if (dir.name == LOCKED_CLIP && lockedOpen.isNotEmpty()) continue
            wipeScratch(context, dir)
        }
    }

    /**
     * Removes one scratch folder, and with it the files a locked note took in while it was open
     * that the app had first set down in its cache (a picture, a PDF, a recording).
     */
    internal fun wipeScratch(context: Context, dir: File) {
        try {
            val cache = context.cacheDir.path + File.separator
            File(dir, LOCKED_IMPORTS).takeIf { it.exists() }?.readLines()?.forEach { path ->
                if (path.startsWith(cache) && path.length > cache.length) File(path).deleteRecursively()
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "A locked note's taken in files could not be listed", e)
        }
        dir.deleteRecursively()
    }

    /** Has Android run [LockedScratchJob] in about 15 minutes, even if the app is closed by then. */
    fun scheduleLockedWipe(context: Context) {
        try {
            val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java) ?: return
            val job = android.app.job.JobInfo.Builder(
                LOCKED_WIPE_JOB,
                android.content.ComponentName(context, LockedScratchJob::class.java),
            ).setMinimumLatency(LOCKED_WIPE_AFTER_MS).setOverrideDeadline(LOCKED_WIPE_AFTER_MS + 5L * 60 * 1000).build()
            scheduler.schedule(job)
        } catch (e: Exception) {
            Log.w("SliverNotes", "The locked notes' cleanup could not be set", e)
        }
    }

    /** Repacks every open note with changes, with nothing shown (section 7, notes on repacking 1). */
    fun repackOpenNotesInBackground() {
        for (s in sessions.values) post { s.repackNow() }
    }

    /** Finishes notes that were not closed cleanly (section 8). Returns messages to show. */
    fun recoverAll(context: Context): List<String> {
        val dirs = workingRoot(context).listFiles() ?: return emptyList()
        return dirs.filter { it.isDirectory && !sessions.containsKey(it.path) }
            .mapNotNull { Recovery.recover(context.applicationContext, it) }
    }
}

/**
 * The cleanup Android runs about 15 minutes after a locked note was opened, even when the app
 * has been closed: it empties the locked notes' scratch area ([NoteIO.wipeLockedScratch]). A
 * locked note still open then is left alone and the cleanup is set again.
 */
class LockedScratchJob : android.app.job.JobService() {
    override fun onStartJob(params: android.app.job.JobParameters?): Boolean {
        val app = applicationContext
        NoteIO.post {
            try {
                NoteIO.wipeLockedScratch(app)
            } finally {
                jobFinished(params, false)
                if (NoteIO.lockedOpen.isNotEmpty()) NoteIO.scheduleLockedWipe(app)
            }
        }
        return true
    }

    override fun onStopJob(params: android.app.job.JobParameters?): Boolean = true
}

/** A locked note was opened with no password given. */
class NoteLockedException : IOException("This note is locked")

/** The password given is not the one the note was locked with. */
class WrongPasswordException : IOException("Wrong password")

/** What happened when a note was packed back into its file. */
sealed class RepackResult {
    object NothingToDo : RepackResult()
    object Saved : RepackResult()
    class SavedAsCopy(val message: String) : RepackResult()
    class Failed(val message: String) : RepackResult()
}

/** journal.json in the working folder (section 7, working folder contents 1). */
internal class Journal(
    val uri: Uri,
    val tree: Uri,
    val docId: String,
    val parentDocId: String,
    var stamp: DocStamp,
    var manifestSha: String,
    var replacing: Boolean,
    /**
     * Set while a save in place is adding to the end of the note file: the file's size before it
     * began. A save that was cut off is taken back by cutting the file to this size again. -1 at
     * every other time.
     */
    var appendBase: Long = -1L,
    /** The note is a locked note: its working folder is scrambled and waits for the password. */
    val locked: Boolean = false,
) {
    fun write(dir: File) {
        val json = JSONObject()
            .put("path", uri.toString())
            .put("tree", tree.toString())
            .put("docId", docId)
            .put("parentDocId", parentDocId)
            .put("size", stamp.size)
            .put("modified", stamp.modified)
            .put("manifestSha256", manifestSha)
            .put("replacing", replacing)
            .put("appendBase", appendBase)
        if (locked) json.put("locked", true)
        writeAtomic(File(dir, FILE), json.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val FILE = "journal.json"

        fun read(dir: File): Journal? = try {
            val json = JSONObject(File(dir, FILE).readText())
            Journal(
                uri = Uri.parse(json.getString("path")),
                tree = Uri.parse(json.getString("tree")),
                docId = json.getString("docId"),
                parentDocId = json.getString("parentDocId"),
                stamp = DocStamp(json.getLong("size"), json.getLong("modified")),
                manifestSha = json.optString("manifestSha256"),
                replacing = json.optBoolean("replacing", false),
                appendBase = json.optLong("appendBase", -1L),
                locked = json.optBoolean("locked", false),
            )
        } catch (_: Exception) {
            null
        }
    }
}

/** Write to a temporary name, flush it to disk, then rename it over the old one (item 104). */
internal fun writeAtomic(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.path + ".tmp")
    FileOutputStream(tmp).use {
        it.write(bytes)
        it.flush()
        it.fd.sync()
    }
    if (!tmp.renameTo(target)) {
        tmp.delete()
        throw IOException("Could not save ${target.name}")
    }
}

/**
 * One open note (Appendix B section 7). Unchanged pages are read straight out of the .sliver file;
 * every change is saved right away into the hidden working folder; closing packs everything back
 * into the same file in one checked step.
 */
class NoteSession private constructor(
    private val app: Context,
    val tree: Uri,
    docId: String,
    val parentDocId: String,
    private var workDir: File,
) {
    /** One page as the note screen needs it. */
    data class PageInfo(val id: String, val look: PageLook, val bookmarked: Boolean = false)

    @Volatile var docId: String = docId
        private set

    /**
     * This open note's name for the drawing engine's kept pages ([InkPages]). It never changes
     * while the note is open; [docId] does when the note is renamed (the designer's Build 88 trouble: after a
     * rename the pen wrote nothing until the app was opened again).
     */
    val inkKey: String = java.util.UUID.randomUUID().toString()

    @Volatile var title: String = ""
        private set

    /** When the note was made and when it was last changed, as the note's file records them; null when it has none. */
    val createdAt: Long? get() = recordedTime("created")
    val modifiedAt: Long? get() = recordedTime("modified")

    private fun recordedTime(key: String): Long? = try {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("UTC")
        manifest.json.optString(key).takeIf { it.isNotEmpty() }?.let { format.parse(it)?.time }
    } catch (e: Exception) {
        null
    }

    @Volatile var readOnly = false
        private set

    /** The font the note's name is shown in (Manifest.nameFont). */
    @Volatile var nameFont: String? = null
        private set

    /** The color the note's title is shown in (Manifest.nameColor); null is the app's own color. */
    @Volatile var nameColor: Int? = null
        private set

    /** Pages in order, for the screen. */
    @Volatile var pages: List<PageInfo> = emptyList()
        private set

    /** Where the note was left (section 4 field 10). */
    var startPageId: String? = null
        private set
    var startOffsetY: Double = 0.0
        private set

    /** Messages to show once after opening. */
    val openMessages = mutableListOf<String>()

    val uri: Uri get() = NoteDocs.uri(tree, docId)

    // Everything below is used only on the NoteIO thread.
    private var source: FileSource? = null
    private var zip: ZipReader? = null
    private lateinit var manifest: Manifest
    private lateinit var journal: Journal
    @Volatile private var dirty = false

    /** Set when the file could not be fully read: the app never overwrites it (section 8 rule 5). */
    private var saveAsCopy = false
    private var saveAsCopyReason = ""

    private val pendingPages = LinkedHashMap<String, Page>()
    private var pageWriteQueued = false

    private val writer by lazy { NoteDocs.writer(app) }

    /** The Backups switch (item 105), read when the note opens. */
    private val backupsOn by lazy { AppSettings(app).backups }

    /** Backup times already in the note file, oldest first. */
    private var fileBackupTimes: List<String> = emptyList()

    /** True when something changed since the last backup, so the next one is worth making. */
    private var changedSinceBackup = false

    /** Pages (ID and hash) already kept by a backup made while the note is open. */
    private val workBackupKeys = HashSet<String>()

    // ---- A locked note (item 735) ----
    //
    // A locked note's pieces sit under locked/ in its file, scrambled with the note's key, and its
    // working folder holds every change scrambled the same way. A note with no lock takes the
    // plain branch of each function below, which is what the code did before there were locks.

    /** The note's lock piece; null for a note with no lock. */
    private var lockHeader: NoteLock.Header? = null

    /** The note's key, held only while the note is open. */
    private var lockKey: NoteLock.Key? = null

    /** The password [open] was given, until it has been used. */
    private var givenPassword: String? = null

    /** Where this open locked note's pictures, PDFs, recordings and fonts are kept unscrambled. */
    private var scratchDir: File? = null

    /** True for a locked note. */
    val locked: Boolean get() = lockHeader != null

    private fun key(): NoteLock.Key = lockKey ?: throw NoteLockException("The note is locked")

    private fun lockedName(name: String) = NoteLock.LOCKED_FOLDER + name

    // A note locked with random names (item 750): each scrambled piece is stored by a random
    // name, and which name is which piece is written in the real list of contents, which only
    // the password opens. A note locked before that keeps its pieces under locked/ plus their
    // own names, and every function below reads both.

    /**
     * The name the piece [name] is stored by in the note file: for a note with random names,
     * the one its list of contents gives, or null when it lists none.
     */
    private fun outerName(name: String): String? {
        val names = manifest.lockNames() ?: return lockedName(name)
        return names.optString(name).takeIf { it.isNotEmpty() }?.let { NoteLock.LOCKED_FOLDER + it }
    }

    /** The real list of contents of the locked note in [reader], whichever way it was locked. */
    private fun realListEntry(reader: ZipReader): ZipEntryInfo? =
        reader.entry(NoteFormat.LOCKED_LIST_ENTRY) ?: reader.entry(lockedName(NoteFormat.MANIFEST_ENTRY))

    /**
     * The name a new file of the note is scrambled under in the working folder. With random
     * names it is picked now and written into the list of contents, which the caller saves
     * right after, because the file is later stored into the note as it is.
     */
    private fun workAssetName(name: String): String {
        val names = manifest.lockNames() ?: return lockedName(name)
        var id = names.optString(name)
        if (id.isEmpty()) {
            id = NoteFormat.newLockedId()
            names.put(name, id)
        }
        return NoteLock.LOCKED_FOLDER + id
    }

    /** Opens the note's key with the password [open] was given, and sets up its scratch folder. */
    private fun unlockWith(header: NoteLock.Header) {
        val password = givenPassword ?: throw NoteLockedException()
        givenPassword = null
        val key = NoteLock.unlock(header, password) ?: throw WrongPasswordException()
        lockHeader = header
        lockKey = key
        val dir = File(NoteIO.lockedRoot(app), "${workDir.name}-${java.util.UUID.randomUUID().toString().take(8)}")
        scratchDir = dir
        NoteIO.lockedOpen += dir.path
        dir.mkdirs()
        NoteIO.scheduleLockedWipe(app)
    }

    /** For a locked note that is already open: throws unless [password] is its password. */
    private fun checkPassword(password: String?) {
        val header = lockHeader ?: return
        val given = password ?: throw NoteLockedException()
        (NoteLock.unlock(header, given) ?: throw WrongPasswordException()).wipe()
    }

    /** True when [password] is this open locked note's password. Takes about half a second. */
    suspend fun isPassword(password: String): Boolean = withContext(NoteIO.dispatcher) {
        val header = lockHeader ?: return@withContext false
        val opened = NoteLock.unlock(header, password) ?: return@withContext false
        opened.wipe()
        true
    }

    /**
     * "Change password" for this open locked note: the note's own key is kept under [new] in
     * place of [old], so no piece of the note is scrambled again. False when [old] is not the
     * password, and nothing is changed then. The new lock piece is written at the next save,
     * which the caller runs right after; until then it waits in the working folder.
     */
    suspend fun changePassword(old: String, new: String): Boolean = withContext(NoteIO.dispatcher) {
        val header = lockHeader ?: throw NoteLockException("The note is not locked")
        if (readOnly || new.isEmpty()) return@withContext false
        val opened = NoteLock.unlock(header, old) ?: return@withContext false
        opened.wipe()
        val next = NoteLock.wrap(key(), new, NoteLock.tuneRounds())
        writeAtomic(File(workDir, NoteLock.LOCK_ENTRY), next.toJson().toByteArray(Charsets.UTF_8))
        lockHeader = next
        givenPassword = new
        // The list of contents goes into the working folder too, so the folder counts as holding
        // a change if the app is closed before the save.
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        true
    }

    /** The note is being left: its scratch folder is emptied and its key forgotten. */
    private fun lockedClose() {
        givenPassword = null
        scratchDir?.let {
            NoteIO.lockedOpen.remove(it.path)
            NoteIO.wipeScratch(app, it)
        }
        scratchDir = null
        lockKey?.wipe()
        lockKey = null
    }

    /** The piece [name] in the note file: for a locked note, the scrambled one. */
    private fun pieceEntry(reader: ZipReader, name: String): ZipEntryInfo? = when {
        !locked -> reader.entry(name)
        name == NoteFormat.MANIFEST_ENTRY -> realListEntry(reader)
        else -> outerName(name)?.let { reader.entry(it) }
    }

    /** The bytes of a small piece of the note file, unscrambled for a locked note. */
    private fun pieceRead(reader: ZipReader, entry: ZipEntryInfo): ByteArray {
        val raw = reader.read(entry)
        return if (locked) NoteLock.open(key(), entry.name, raw) else raw
    }

    /** Saves [bytes] as [name] in the working folder, scrambled for a locked note. */
    private fun writeWork(name: String, bytes: ByteArray) {
        writeAtomic(File(workDir, name), if (locked) NoteLock.seal(key(), lockedName(name), bytes) else bytes)
    }

    /** The bytes of [name] in the working folder, unscrambled for a locked note. */
    private fun readWork(name: String): ByteArray {
        val raw = File(workDir, name).readBytes()
        return if (locked) NoteLock.open(key(), lockedName(name), raw) else raw
    }

    /** What stands for the manifest in the journal: for a locked note, its scrambled bytes as they are. */
    private fun manifestMark(reader: ZipReader, locked: Boolean): String {
        val entry = if (locked) realListEntry(reader) else reader.entry(NoteFormat.MANIFEST_ENTRY)
        return NoteFormat.sha256(reader.read(entry!!))
    }

    private fun lockedBackupTimes(reader: ZipReader): List<String> {
        manifest.lockNames()?.let { names ->
            // Random names: the backups are the ones the list of contents names.
            val out = ArrayList<String>()
            for (n in names.keys()) {
                if (!n.startsWith("backups/") || !n.endsWith("/manifest.json")) continue
                val t = n.removePrefix("backups/").removeSuffix("/manifest.json")
                if (t.contains('/') || Backups.millis(t) == null) continue
                if (reader.entry(NoteLock.LOCKED_FOLDER + names.optString(n)) != null) out += t
            }
            return out.sorted()
        }
        val prefix = lockedName("backups/")
        return reader.entries.mapNotNull { e ->
            val n = e.name
            if (!n.startsWith(prefix) || !n.endsWith("/manifest.json")) return@mapNotNull null
            n.removePrefix(prefix).removeSuffix("/manifest.json").takeIf { !it.contains('/') && Backups.millis(it) != null }
        }.sorted()
    }

    /** Backup times in the note file, oldest first. */
    private fun backupTimes(reader: ZipReader): List<String> =
        if (locked) lockedBackupTimes(reader) else Backups.times(reader)

    private fun lockedBackupManifests(reader: ZipReader): Map<String, Manifest> {
        val out = LinkedHashMap<String, Manifest>()
        for (t in lockedBackupTimes(reader)) {
            val e = pieceEntry(reader, Backups.manifestEntry(t)) ?: continue
            runCatching { Manifest.parse(pieceRead(reader, e)) }.getOrNull()?.let { out[t] = it }
        }
        return out
    }

    /**
     * Puts the file [from] into the working folder as the asset [name]. For a locked note it is
     * scrambled on the way in, a plain copy goes to the scratch folder to draw from, and a file
     * the app had set down in its cache for the import is listed, so it goes when the scratch
     * folder does.
     */
    private fun addWorkAsset(from: File, work: File, name: String) {
        if (!locked) {
            PdfAssets.linkOrCopy(from, work)
            return
        }
        val key = key()
        val sealedAs = workAssetName(name)
        work.parentFile?.mkdirs()
        val tmp = File(work.path + ".tmp")
        from.inputStream().use { input ->
            FileOutputStream(tmp).use { out ->
                val buffered = BufferedOutputStream(out, 256 * 1024)
                NoteLock.sealTo(key, sealedAs, input, buffered)
                buffered.flush()
                out.fd.sync()
            }
        }
        if (!tmp.renameTo(work)) {
            tmp.delete()
            throw IOException("Could not place ${work.name}")
        }
        val dir = scratchDir ?: return
        try {
            val plain = File(dir, name)
            if (!plain.exists()) PdfAssets.linkOrCopy(from, plain)
            val cache = app.cacheDir.path + File.separator
            if (LOCKED_IMPORT_DIRS.any { from.path.startsWith(cache + it + File.separator) }) {
                File(dir, NoteIO.LOCKED_IMPORTS).appendText(from.path + "\n")
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "A locked note's new file could not be set out", e)
        }
    }

    /**
     * A file or folder in the app's cache that holds something made from this note for another
     * app (Share, Copy). For a locked note it is listed, so it goes when the note's scratch
     * folder does; for a note with no lock nothing is done.
     */
    fun wipeWithNote(made: File) {
        val dir = scratchDir ?: return
        try {
            File(dir, NoteIO.LOCKED_IMPORTS).appendText(made.path + "\n")
        } catch (e: Exception) {
            Log.w("SliverNotes", "A shared file of a locked note could not be listed", e)
        }
    }

    /**
     * The plain copy of a locked note's asset [name] in its scratch folder, made on first use
     * from the working folder's scrambled copy or else the note file's. Null when it cannot be
     * found or does not open.
     */
    private fun lockedAsset(name: String): File? {
        val dir = scratchDir ?: return null
        val plain = File(dir, name)
        if (plain.exists()) return plain
        val tmp = File(plain.path + ".part")
        return try {
            val key = key()
            val work = File(workDir, name)
            val reader = zip
            val sealedAs = outerName(name) ?: return null
            val entry = if (work.exists()) null else (reader?.entry(sealedAs) ?: return null)
            plain.parentFile?.mkdirs()
            FileOutputStream(tmp).use { out ->
                val buffered = BufferedOutputStream(out, 256 * 1024)
                val opener = NoteLock.Opener(key, sealedAs, buffered)
                if (entry == null) {
                    work.inputStream().use { it.copyTo(opener, 256 * 1024) }
                } else {
                    reader!!.copyTo(entry, opener)
                }
                opener.close()
                buffered.flush()
            }
            if (tmp.renameTo(plain)) plain else null
        } catch (e: Exception) {
            Log.w("SliverNotes", "A locked note's file could not be made ready", e)
            null
        } finally {
            tmp.delete()
        }
    }

    /**
     * [writeEntries] for a locked note, kept as its own copy so that nothing changes for a note
     * with no lock. The same pieces in the same order, with these differences: every piece goes
     * under locked/, scrambled and stored; the lock piece comes right after the mimetype; a piece
     * kept under another name is opened and scrambled again, since a scrambled piece only opens
     * under its own name; a plain page, asset, thumbnail or backup found in the file is left out;
     * and a small readable manifest that says nothing of the pages is written beside the real one.
     *
     * With random names (item 750) a piece that is written new always gets a new random name,
     * and a piece kept from the file keeps the name it has, whatever it now stands for: the old
     * version of a changed page becomes a backup's page with nothing written for it. The list of
     * contents gets a new map that names exactly the pieces of this save.
     */
    private fun writeLockedEntries(zw: ZipWriter, m: Manifest, inPlace: Boolean): Boolean {
        val key = key()
        val header = lockHeader ?: throw NoteLockException("The note is locked")
        var fellBack = false
        val reader = zip
        // Null for a note locked before random names: its pieces stay under locked/ plus their names.
        val nextNames: JSONObject? = if (m.lockNames() != null) JSONObject() else null
        // With random names: the stored names already written by this save.
        val taken = HashSet<String>()
        fun put(name: String, plain: ByteArray) {
            val target = if (nextNames == null) {
                lockedName(name)
            } else {
                val id = NoteFormat.newLockedId()
                nextNames.put(name, id)
                NoteLock.LOCKED_FOLDER + id
            }
            taken += target
            zw.addStored(target, NoteLock.seal(key, target, plain))
        }
        fun old(name: String): ZipEntryInfo? = reader?.let { r -> outerName(name)?.let { r.entry(it) } }
        fun asIs(r: ZipReader, e: ZipEntryInfo) {
            if (inPlace) zw.keep(e) else r.copyRaw(e, zw)
        }
        fun copy(r: ZipReader, e: ZipEntryInfo, name: String) {
            if (nextNames != null) {
                if (e.name.startsWith(NoteLock.LOCKED_FOLDER) && taken.add(e.name)) {
                    asIs(r, e)
                    nextNames.put(name, e.name.removePrefix(NoteLock.LOCKED_FOLDER))
                } else {
                    // Already written for another piece: this one gets its own copy and name.
                    put(name, NoteLock.open(key, e.name, r.read(e)))
                }
                return
            }
            val target = lockedName(name)
            if (target == e.name) asIs(r, e) else zw.addStored(target, NoteLock.seal(key, target, NoteLock.open(key, e.name, r.read(e))))
        }
        val oldMime = if (inPlace) reader?.entry(NoteFormat.MIMETYPE_ENTRY) else null
        if (oldMime != null) {
            zw.keep(oldMime)
        } else {
            zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
        }
        val lockBytes = header.toJson().toByteArray(Charsets.UTF_8)
        val oldLock = if (inPlace) reader?.entry(NoteLock.LOCK_ENTRY) else null
        if (oldLock != null && runCatching { reader?.read(oldLock)?.contentEquals(lockBytes) }.getOrNull() == true) {
            zw.keep(oldLock)
        } else {
            zw.addStored(NoteLock.LOCK_ENTRY, lockBytes)
        }
        val done = hashSetOf(
            NoteFormat.MIMETYPE_ENTRY, NoteLock.LOCK_ENTRY, NoteFormat.MANIFEST_ENTRY, lockedName(NoteFormat.MANIFEST_ENTRY),
            NoteFormat.LOCKED_LIST_ENTRY,
        )
        for ((index, page) in m.pages().withIndex()) {
            val id = page.optString("id")
            val pageName = NoteFormat.pageEntry(id)
            val thumbName = NoteFormat.thumbEntry(id)
            val changed = readWorkingPage(id)
            if (changed == null && File(workDir, pageName).exists()) fellBack = true
            val look = m.look(page)
            if (changed != null) {
                put(pageName, changed)
                val hash = NoteFormat.sha256(changed)
                page.put("hash", hash)
                val hasInk = runCatching {
                    Page.parseFrom(changed).itemsList.any { it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.STROKE }
                }.getOrDefault(false)
                if (hasInk || (look.pdf != null && index > 0)) {
                    page.remove("thumbHash")
                } else {
                    put(thumbName, thumbnailFor(look))
                    page.put("thumbHash", hash)
                }
            } else if (reader != null && (old(pageName) != null || page.optString("hash") != PdfAssets.EMPTY_PAGE_HASH)) {
                old(pageName)?.let { copy(reader, it, pageName) }
                old(thumbName)?.let { copy(reader, it, thumbName) }
            } else if (page.optString("hash") == PdfAssets.EMPTY_PAGE_HASH) {
                put(pageName, PdfAssets.EMPTY_PAGE)
                if (index == 0) {
                    put(thumbName, thumbnailFor(look))
                    page.put("thumbHash", PdfAssets.EMPTY_PAGE_HASH)
                } else {
                    page.remove("thumbHash")
                }
            }
            done += lockedName(pageName)
            done += lockedName(thumbName)
        }
        // Backups: the newest 30 are kept, each page a backup needs stored once, as for any note.
        val fileBackups = reader?.let { r -> runCatching { lockedBackupManifests(r) }.getOrNull() } ?: emptyMap()
        val workBackups = LinkedHashMap<String, Manifest>()
        for (t in workingBackupTimes()) {
            runCatching { Manifest.parse(readWork(Backups.manifestEntry(t))) }.getOrNull()?.let { workBackups[t] = it }
        }
        val keep = (fileBackups.keys + workBackups.keys).sorted().takeLast(Backups.MAX)
        val emitted = HashSet<String>()
        for (page in m.pages()) emitted += Backups.key(page.optString("id"), page.optString("hash"))
        val fromFileBackups = HashMap<String, ZipEntryInfo>()
        for ((t, bm) in fileBackups) {
            for (page in bm.pages()) {
                val id = page.optString("id")
                old(Backups.pageEntry(t, id))?.let { fromFileBackups.putIfAbsent(Backups.key(id, page.optString("hash")), it) }
            }
        }
        val fromWork = HashMap<String, String>()
        for ((t, bm) in workBackups) {
            for (page in bm.pages()) {
                val id = page.optString("id")
                val name = Backups.pageEntry(t, id)
                if (File(workDir, name).exists()) fromWork.putIfAbsent(Backups.key(id, page.optString("hash")), name)
            }
        }
        val fromOldPages = HashMap<String, ZipEntryInfo>()
        for (page in manifest.pages()) {
            val id = page.optString("id")
            old(NoteFormat.pageEntry(id))?.let { fromOldPages[Backups.key(id, page.optString("hash"))] = it }
        }
        val assets = LinkedHashMap(m.assets())
        for (t in keep) {
            val bm = workBackups[t] ?: fileBackups[t] ?: continue
            for ((assetKey, mime) in bm.assets()) assets.putIfAbsent(assetKey, mime)
            for (page in bm.pages()) {
                val id = page.optString("id")
                val k = Backups.key(id, page.optString("hash"))
                if (!emitted.add(k)) continue
                val name = Backups.pageEntry(t, id)
                val work = fromWork[k]
                when {
                    work != null -> put(name, readWork(work))
                    reader != null && fromFileBackups[k] != null -> copy(reader, fromFileBackups.getValue(k), name)
                    reader != null && fromOldPages[k] != null -> copy(reader, fromOldPages.getValue(k), name)
                    else -> Log.w("SliverNotes", "A backup page could not be found: $k")
                }
                done += lockedName(name)
            }
            val manifestName = Backups.manifestEntry(t)
            val workManifest = workBackups[t]
            if (workManifest != null) {
                put(manifestName, workManifest.toBytes())
            } else if (reader != null) {
                old(manifestName)?.let { copy(reader, it, manifestName) }
            }
            done += lockedName(manifestName)
        }
        for ((assetKey, mime) in assets) {
            val name = "assets/$assetKey.${NoteFormat.assetExtension(mime)}"
            val added = File(workDir, name)
            val sealedAs = if (added.exists()) outerName(name) else null
            if (sealedAs != null && (nextNames == null || taken.add(sealedAs))) {
                // Already scrambled under this name in the working folder: stored as it is.
                zw.addStoredFile(sealedAs, added)
                nextNames?.put(name, sealedAs.removePrefix(NoteLock.LOCKED_FOLDER))
            } else if (reader != null) {
                old(name)?.let { copy(reader, it, name) }
            }
            done += lockedName(name)
        }
        // Anything else is kept as it is, but for pieces no longer listed and plain pieces.
        reader?.let { r ->
            // With random names: which piece each stored name stands for in the file as it is.
            val inners = HashMap<String, String>()
            if (nextNames != null) {
                manifest.lockNames()?.let { names ->
                    for (inner in names.keys()) inners[NoteLock.LOCKED_FOLDER + names.optString(inner)] = inner
                }
            }
            for (e in r.entries) {
                val n = e.name
                if (n in done) continue
                val scrambled = n.startsWith(NoteLock.LOCKED_FOLDER)
                if (nextNames != null && scrambled && n in taken) continue
                val inner = when {
                    !scrambled -> n
                    // A scrambled piece the list of contents does not name stands for nothing.
                    nextNames != null -> inners[n] ?: continue
                    else -> n.removePrefix(NoteLock.LOCKED_FOLDER)
                }
                if (inner.startsWith("pages/") || inner.startsWith("assets/") || inner.startsWith("backups/")) continue
                if (inner.startsWith("cache/thumbs/")) continue
                if (!scrambled && n.startsWith("cache/")) continue
                asIs(r, e)
                if (nextNames != null && scrambled) {
                    taken += n
                    nextNames.put(inner, n.removePrefix(NoteLock.LOCKED_FOLDER))
                }
                done += n
            }
        }
        m.stampSaved(writer)
        if (nextNames != null) {
            m.setLockNames(nextNames)
            val listName = NoteFormat.LOCKED_LIST_ENTRY
            zw.addStored(listName, NoteLock.seal(key, listName, m.toBytes()))
        } else {
            put(NoteFormat.MANIFEST_ENTRY, m.toBytes())
        }
        zw.addDeflated(
            NoteFormat.MANIFEST_ENTRY,
            m.lockedCover(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH).toBytes(),
        )
        zw.finish()
        return fellBack
    }

    // ---- Opening ----

    private fun loadFromFile() {
        val uri = uri
        val stamp = NoteDocs.stamp(app, uri) ?: throw IOException("Note file not found")
        title = (NoteDocs.displayName(app, uri) ?: "Title").removeSuffix(NoteDocs.EXTENSION)
        val src = FileSource.open(app, uri)
        val reader = try {
            ZipReader(src)
        } catch (e: IOException) {
            src.close()
            throw e
        }
        source = src
        zip = reader

        val mime = reader.entries.firstOrNull()
        val mimeOk = mime != null && mime.name == NoteFormat.MIMETYPE_ENTRY &&
            runCatching { String(reader.read(mime), Charsets.US_ASCII) }.getOrNull() == NoteFormat.MIMETYPE
        var manifestSha = ""
        manifest = try {
            val bytes = reader.read(reader.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest"))
            manifestSha = NoteFormat.sha256(bytes)
            Manifest.parse(bytes)
        } catch (_: Exception) {
            openMessages += "This note's page list was damaged and has been rebuilt. Please check the page order."
            markCopyOnly("This note could not be fully read")
            Manifest.rebuild(writer, reader)
        }
        if (!mimeOk) markCopyOnly("This note could not be fully read")
        // A locked note: the manifest just read is its small readable one. The real one is opened
        // with the password.
        reader.entry(NoteLock.LOCK_ENTRY)?.let { lockEntry ->
            try {
                unlockWith(NoteLock.Header.parse(String(reader.read(lockEntry), Charsets.UTF_8)))
                val star = manifest.starred
                manifest = Manifest.parse(pieceRead(reader, pieceEntry(reader, NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
                // The star may have been changed from home, which only writes the readable one.
                if (manifest.starred != star) manifest.starred = star
                manifestSha = manifestMark(reader, true)
            } catch (e: Exception) {
                source = null
                zip = null
                src.close()
                lockedClose()
                throw e
            }
        }
        if (manifest.minReaderVersion > NoteFormat.SUPPORTED_VERSION) {
            readOnly = true
            openMessages += "This note needs a newer version of Sliver Notes to edit."
        }
        journal = Journal(uri, tree, docId, parentDocId, stamp, manifestSha, replacing = false, locked = locked)
        fileBackupTimes = runCatching { backupTimes(reader) }.getOrDefault(emptyList())
        publishPages()
        startPageId = manifest.viewPageId
        startOffsetY = manifest.viewOffsetY
        viewZoom = manifest.viewZoom.toFloat()
        viewZoomAcross = manifest.viewZoomAcross.toFloat()
        pageSetup = manifest.pageSetup
        horizontal = manifest.horizontal
        typing = manifest.typing
    }

    /** Picks up a working folder left by a note that was not closed cleanly (section 8). */
    private fun attach(j: Journal) {
        journal = j
        // A save in place that was cut off is taken back before the file is read (section 8).
        if (j.appendBase >= 0) {
            try {
                takeBackAppend()
            } catch (e: Exception) {
                Log.w("SliverNotes", "A cut off save could not be taken back yet", e)
            }
        }
        title = (NoteDocs.displayName(app, uri) ?: "Title").removeSuffix(NoteDocs.EXTENSION)
        val src = try { FileSource.open(app, uri) } catch (_: Exception) { null }
        val reader = src?.let { s -> runCatching { ZipReader(s) }.getOrNull().also { if (it == null) s.close() } }
        if (reader == null) {
            markCopyOnly("The note file could not be read")
        } else {
            source = src
            zip = reader
        }
        if (j.locked) {
            // The working folder of a locked note is scrambled: it opens with the password, by the
            // lock piece kept beside it, or else the note file's own.
            try {
                val header = runCatching { NoteLock.Header.parse(File(workDir, NoteLock.LOCK_ENTRY).readText()) }.getOrNull()
                    ?: reader?.let { r -> r.entry(NoteLock.LOCK_ENTRY)?.let { NoteLock.Header.parse(String(r.read(it), Charsets.UTF_8)) } }
                    ?: throw IOException("The note's lock could not be read")
                unlockWith(header)
            } catch (e: Exception) {
                source?.close()
                source = null
                zip = null
                lockedClose()
                throw e
            }
        }
        val working = runCatching { Manifest.parse(readWork(NoteFormat.MANIFEST_ENTRY)) }.getOrNull()
        val fromFile = reader?.let { r ->
            runCatching { Manifest.parse(pieceRead(r, pieceEntry(r, NoteFormat.MANIFEST_ENTRY)!!)) }.getOrNull()
        }
        manifest = working ?: fromFile ?: run {
            markCopyOnly("This note could not be fully read")
            if (reader != null && !locked) Manifest.rebuild(writer, reader) else throw IOException("Nothing to recover")
        }
        fileBackupTimes = reader?.let { r -> runCatching { backupTimes(r) }.getOrNull() } ?: emptyList()
        changedSinceBackup = true
        publishPages()
    }

    private fun markCopyOnly(reason: String) {
        saveAsCopy = true
        if (saveAsCopyReason.isEmpty()) saveAsCopyReason = reason
    }

    private fun publishPages() {
        val entries = manifest.pages()
        pages = entries.map { PageInfo(it.optString("id"), manifest.look(it), it.optBoolean("bookmarked", false)) }
        emptyPageIds = entries.filter { it.optString("hash") == PdfAssets.EMPTY_PAGE_HASH }.map { it.optString("id") }.toHashSet()
        nameFont = manifest.nameFont
        nameColor = manifest.nameColor
        starred = manifest.starred
    }

    /**
     * Pages listed as empty (PdfAssets.EMPTY_PAGE_HASH). One with no page file anywhere yet is a
     * just inserted PDF page and reads as empty; the repack writes its file (item 67).
     */
    private var emptyPageIds: Set<String> = emptySet()

    // ---- While editing ----

    /** True when the page cannot be read: it shows "This page could not be read" (section 8). */
    suspend fun isPageDamaged(pageId: String): Boolean = withContext(NoteIO.dispatcher) {
        if (readWorkingPage(pageId) != null) return@withContext false
        val reader = zip ?: return@withContext pageId !in emptyPageIds
        try {
            val entry = pieceEntry(reader, NoteFormat.pageEntry(pageId)) ?: return@withContext pageId !in emptyPageIds
            val bytes = pieceRead(reader, entry)
            val expected = manifest.pages().firstOrNull { it.optString("id") == pageId }?.optString("hash").orEmpty()
            if (expected.isNotEmpty() && expected != NoteFormat.sha256(bytes)) return@withContext true
            Page.parseFrom(bytes)
            false
        } catch (_: Exception) {
            true
        }
    }

    /**
     * A page's contents for drawing: the working folder's copy when it has one, otherwise the copy
     * in the note file, read straight from its place in the zip (section 7). Null when the page
     * cannot be read; it then shows "This page could not be read" and is never written over.
     */
    suspend fun readPage(pageId: String): Page? = withContext(NoteIO.dispatcher) {
        synchronized(pendingPages) { pendingPages[pageId] }?.let { return@withContext it }
        readWorkingPage(pageId)?.let { return@withContext Page.parseFrom(it) }
        val empty = if (pageId in emptyPageIds) Page.parseFrom(PdfAssets.EMPTY_PAGE) else null
        val reader = zip ?: return@withContext empty
        try {
            val entry = pieceEntry(reader, NoteFormat.pageEntry(pageId)) ?: return@withContext empty
            Page.parseFrom(pieceRead(reader, entry))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Renaming gives the name the Fonts box's font of the moment (the designer). It is saved like
     * any other change, into the working folder now and the note file when the note closes.
     */
    fun setNameFont(id: String) {
        if (readOnly || nameFont == id) return
        nameFont = id
        NoteIO.post {
            manifest.nameFont = id
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
        }
    }

    /**
     * Renaming also gives the title the Fonts box's "Folders and titles" color of the moment
     * (the designer). Null (no color picked there) leaves the title's color as it is.
     */
    fun setNameColor(color: Int?) {
        if (readOnly || color == null) return
        nameColor = color
        NoteIO.post {
            if (manifest.nameColor == color) return@post
            manifest.nameColor = color
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
        }
    }

    /** Scroll direction (item 93): the note scrolls sideways. */
    var horizontal by mutableStateOf(false)
        private set

    /** Scroll direction box (item 93): saved with the note at once, like Favorite. */
    fun pickHorizontal(on: Boolean) {
        if (horizontal == on) return
        horizontal = on
        if (readOnly) return
        NoteIO.post {
            manifest.horizontal = on
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
        }
    }

    /** Whether the note is starred (Favorite, items 50, 84). */
    @Volatile var starred = false
        private set

    /**
     * Favorite in the More menu (item 84): stars or unstars the open note. Saved like any other
     * change, into the working folder now and the note file when the note closes (item 103.6).
     */
    fun setStarred(on: Boolean) {
        if (readOnly || starred == on) return
        starred = on
        NoteIO.post {
            manifest.starred = on
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
        }
    }

    /**
     * The note's page setup for typed text (the Margins box; the designer).
     * The pages are drawn again when it changes.
     */
    var pageSetup: PageSetup by mutableStateOf(PageSetup.DEFAULT)
        private set

    /** Sets the page setup and saves it with the note, like any other change. */
    fun changePageSetup(setup: PageSetup) {
        if (readOnly || pageSetup == setup) return
        pageSetup = setup
        NoteIO.post {
            manifest.pageSetup = setup
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
        }
    }

    /** This note's own typing style (item 70); what it never picked follows the Fonts box. */
    var typing: TypingPick by mutableStateOf(TypingPick())
        private set

    /** The Fonts box's font, size and color, which the note follows for what it never picked. Set by the note screen. */
    @Volatile var typingDefaults: TypingPick = TypingPick(TypedText.DEFAULT_FONT, 12, TypedText.BLACK)

    /** The note's typing style as letters are drawn in it (item 70); the page header is drawn in it. */
    fun typingLook(): TypedText.Style {
        val own = typing
        val d = typingDefaults
        return TypedText.Style(
            font = own.font.ifEmpty { d.font.ifEmpty { TypedText.DEFAULT_FONT } },
            size = (if (own.size > 0) own.size else d.size).coerceIn(1, 64).toFloat(),
            color = (own.color ?: d.color ?: TypedText.BLACK) or 0xFF000000.toInt(),
        )
    }

    /** Sets the note's typing style and saves it with the note. */
    fun changeTyping(pick: TypingPick) {
        if (readOnly || typing == pick) return
        typing = pick
        NoteIO.post {
            manifest.typing = pick
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
        }
    }

    /** The zoom the note is at (item 10); 1 is 100%. Kept here so turning the tablet keeps it. */
    @Volatile var viewZoom: Float = 1f

    /** Horizontal's own zoom (item 93). */
    @Volatile var viewZoomAcross: Float = 1f
        private set

    /** Saves the zoom the note was left at, so it reopens at it (section 4 field 10). */
    fun setZoom(zoom: Float) {
        // Each direction keeps its own zoom (item 93).
        val across = horizontal
        if (across) viewZoomAcross = zoom else viewZoom = zoom
        if (readOnly) return
        NoteIO.post {
            if (across) manifest.setViewZoomAcross(zoom.toDouble()) else manifest.setViewZoom(zoom.toDouble())
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
        }
    }

    /** Saves where the note was left, so it reopens there (item 4, section 4 field 10). */
    fun setView(pageId: String, offsetY: Double) {
        if (readOnly) return
        NoteIO.post {
            manifest.setView(pageId, offsetY)
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
        }
    }

    /**
     * Saves one changed page right away (item 104). Saves run one at a time; a change made during
     * a save waits, and the next save picks up everything new.
     */
    fun savePage(pageId: String, page: Page) {
        if (readOnly) return
        synchronized(pendingPages) {
            pendingPages[pageId] = page
            if (pageWriteQueued) return
            pageWriteQueued = true
        }
        NoteIO.post {
            val batch = synchronized(pendingPages) {
                pageWriteQueued = false
                LinkedHashMap(pendingPages).also { pendingPages.clear() }
            }
            for ((id, p) in batch) {
                writeWork(NoteFormat.pageEntry(id), p.toByteArray())
            }
            dirty = true
            changedSinceBackup = true
            backupIfDue()
        }
    }

    // ---- Imported PDFs (items 58, 91; Appendix B section 6 rule 5) ----

    /**
     * The cached copy of an imported PDF that PdfRenderer draws from. Made from the working
     * folder's copy, or else from the note file, if Android cleared the cache. Runs on the NoteIO
     * thread.
     */
    private fun pdfFileNow(sha: String): File? {
        if (locked) return lockedAsset("assets/$sha.pdf")
        // This note uses it: its copy is never removed while the note is open ([NoteIO.trimPdfCache]).
        usedPdfs.add(sha)
        val cache = PdfAssets.cacheFile(app, sha)
        val expected = manifest.json.optJSONObject("assets")?.optJSONObject(sha)?.optLong("bytes", -1L) ?: -1L
        if (cache.exists() && (expected <= 0L || cache.length() == expected)) {
            // The first use since the note was opened marks it as the most recently used.
            if (touched.add(sha)) PdfAssets.touch(cache)
            return cache
        }
        return try {
            val work = File(workDir, "assets/$sha.pdf")
            if (work.exists()) {
                PdfAssets.linkOrCopy(work, cache)
            } else {
                val reader = zip ?: return null
                val entry = reader.entry("assets/$sha.pdf") ?: return null
                cache.parentFile?.mkdirs()
                val tmp = File(cache.path + ".part")
                FileOutputStream(tmp).use { out ->
                    val buffered = BufferedOutputStream(out, 256 * 1024)
                    reader.copyTo(entry, buffered)
                    buffered.flush()
                    out.fd.sync()
                }
                if (!tmp.renameTo(cache)) {
                    tmp.delete()
                    return null
                }
            }
            touched.add(sha)
            PdfAssets.touch(cache)
            NoteIO.trimPdfCache(app)
            cache
        } catch (e: Exception) {
            Log.w("SliverNotes", "A PDF could not be made ready", e)
            null
        }
    }

    /** One PDF page's image, [widthPx] wide, for the screen. Null while it cannot be drawn. */
    /**
     * The sharp picture of the part of a PDF page on the screen while zoomed in;
     * see [PdfPages.sharpen]. Returns true when a new picture was made.
     */
    suspend fun pdfSharpen(look: PageLook, widthPx: Int, zoomWidth: Float, need: IntArray, grow: Int): Boolean {
        val sha = look.pdf ?: return false
        val file = withContext(NoteIO.dispatcher) { pdfFileNow(sha) } ?: return false
        return PdfPages.sharpen(file, sha, look.pdfPage, widthPx, zoomWidth, need, grow)
    }

    suspend fun pdfBitmap(look: PageLook, widthPx: Int): android.graphics.Bitmap? {
        val sha = look.pdf ?: return null
        PdfPages.cached(sha, look.pdfPage, widthPx)?.let { return it }
        val file = withContext(NoteIO.dispatcher) { pdfFileNow(sha) } ?: return null
        return PdfPages.render(file, sha, look.pdfPage, widthPx)
    }

    /** The imported PDF [sha] as a file to read from, for an export (item 61). Null when it cannot be found. */
    suspend fun pdfFile(sha: String): File? = withContext(NoteIO.dispatcher) { pdfFileNow(sha) }

    /**
     * One PDF page's image [widthPx] wide, drawn fresh and not kept, for an export (item 61): the
     * pages on the screen keep their own pictures. The caller recycles it.
     */
    suspend fun pdfBitmapFresh(look: PageLook, widthPx: Int): android.graphics.Bitmap? {
        val sha = look.pdf ?: return null
        val file = withContext(NoteIO.dispatcher) { pdfFileNow(sha) } ?: return null
        return withContext(kotlinx.coroutines.Dispatchers.IO) { PdfPages.renderBlocking(file, sha, look.pdfPage, widthPx) }
    }

    /**
     * Puts the pages of [pdfs], in order, right after the page [afterPageId] (item 91). Each PDF
     * is stored once, whole (item 58): the cached copy is linked into the working folder's assets,
     * and every page points to it by page number. Returns the first new page's ID.
     */
    suspend fun insertPdfs(pdfs: List<PreparedPdf>, afterPageId: String?): String? = withContext(NoteIO.dispatcher) {
        if (readOnly || pdfs.isEmpty()) return@withContext null
        val entries = ArrayList<org.json.JSONObject>()
        for (pdf in pdfs) {
            val inFile = zip?.let { pieceEntry(it, "assets/${pdf.sha}.pdf") } != null
            val work = File(workDir, "assets/${pdf.sha}.pdf")
            if (!inFile && !(work.exists() && work.length() == pdf.bytes)) addWorkAsset(pdf.file, work, "assets/${pdf.sha}.pdf")
            manifest.addPdfAsset(pdf.sha, pdf.bytes, pdf.sizes.size)
            for ((i, size) in pdf.sizes.withIndex()) {
                entries += Manifest.newPdfPageEntry(
                    NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH, size.first, size.second, pdf.sha, i,
                )
            }
        }
        manifest.insertPages(afterPageId, entries)
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        entries.firstOrNull()?.optString("id")
    }

    // ---- Pictures (items 2, 94; Appendix B section 10 rules 1 to 3) ----

    /**
     * Adds a picture brought in ([Pictures.prepare]) to the note's assets, once (section 10 rule
     * 2): it is linked or copied into the working folder and listed in the manifest, which is
     * saved at once. The page's Image item is saved by the caller. False if it could not be added.
     */
    suspend fun addImage(p: PreparedPicture): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        try {
            val name = "assets/${p.sha}.${NoteFormat.assetExtension(p.mime)}"
            val inFile = zip?.let { pieceEntry(it, name) } != null
            val work = File(workDir, name)
            if (!inFile && !(work.exists() && work.length() == p.bytes)) {
                work.parentFile?.mkdirs()
                addWorkAsset(p.file, work, name)
            }
            manifest.addImageAsset(p.sha, p.mime, p.bytes, p.width, p.height)
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be added", e)
            false
        }
    }

    /**
     * Adds a recording or an audio file ([file], already named by its SHA-256 [sha]) to the note's
     * assets, once, like [addImage] (items 101, 102). Audio is stored as it is, never re-encoded
     * (Appendix B section 6 rule 4). The page's AudioCard item is saved by the caller.
     */
    suspend fun addAudio(sha: String, mime: String, file: File, durationMs: Long): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        try {
            val name = "assets/$sha.${NoteFormat.assetExtension(mime)}"
            val inFile = zip?.let { pieceEntry(it, name) } != null
            val work = File(workDir, name)
            if (!inFile && !(work.exists() && work.length() == file.length())) {
                work.parentFile?.mkdirs()
                addWorkAsset(file, work, name)
            }
            manifest.addAudioAsset(sha, mime, file.length(), durationMs)
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A recording could not be added", e)
            false
        }
    }

    /**
     * The picture [sha], made ready for the picture clipboard (Copy and Cut, item 95): its file
     * is linked or copied into the app's cache, so it can still be pasted after this note is
     * closed, into this note or any other. Only the last copied picture is kept there.
     */
    /** The type of the picture [sha] as the manifest lists it (Appendix B section 10). */
    fun assetMime(sha: String): String? =
        manifest.json.optJSONObject("assets")?.optJSONObject(sha)?.optString("mime")?.takeIf { it.isNotEmpty() }

    suspend fun clipboardPicture(sha: String): PreparedPicture? = withContext(NoteIO.dispatcher) {
        try {
            val info = manifest.json.optJSONObject("assets")?.optJSONObject(sha) ?: return@withContext null
            val mime = info.optString("mime")
            val source = imageFile(sha) ?: return@withContext null
            val dir = if (locked) File(NoteIO.lockedClip(app), "picture") else File(app.cacheDir, "clipboard")
            val target = File(dir, "$sha.${NoteFormat.assetExtension(mime)}")
            dir.listFiles()?.forEach { if (it.name != target.name) it.delete() }
            if (!(target.exists() && target.length() == source.length())) PdfAssets.linkOrCopy(source, target)
            PreparedPicture(sha, mime, target, target.length(), info.optInt("width"), info.optInt("height"))
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be copied", e)
            null
        }
    }

    /**
     * The file of the picture [sha] to draw from: the working folder's copy, or a copy taken out
     * of the note file into the app's cache. Null when it cannot be found.
     */
    suspend fun imageFile(sha: String): File? = withContext(NoteIO.dispatcher) {
        try {
            val mime = manifest.json.optJSONObject("assets")?.optJSONObject(sha)?.optString("mime") ?: return@withContext null
            val name = "assets/$sha.${NoteFormat.assetExtension(mime)}"
            if (locked) return@withContext lockedAsset(name)
            val work = File(workDir, name)
            if (work.exists()) return@withContext work
            val cache = File(app.cacheDir, "pictures/$sha.${NoteFormat.assetExtension(mime)}")
            if (cache.exists()) return@withContext cache
            val reader = zip ?: return@withContext null
            val entry = reader.entry(name) ?: return@withContext null
            cache.parentFile?.mkdirs()
            val tmp = File(cache.path + ".part")
            FileOutputStream(tmp).use { out ->
                val buffered = BufferedOutputStream(out, 256 * 1024)
                reader.copyTo(entry, buffered)
                buffered.flush()
            }
            if (!tmp.renameTo(cache)) {
                tmp.delete()
                return@withContext null
            }
            cache
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be read", e)
            null
        }
    }

    // ---- Fonts of typed text (items 70, 86; Appendix B section 6) ----

    /**
     * Adds the added font [id] ("asset:<sha256>"), whose file in the app is [file], to the note's
     * assets, once, so the note keeps its own copy: removing the font from the app or opening
     * the note elsewhere never changes how its typed text looks (item 86). The manifest is saved
     * at once. False if it could not be added.
     */
    suspend fun addFont(id: String, file: File): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        try {
            val sha = id.removePrefix("asset:")
            if (manifest.assets().containsKey(sha)) return@withContext true
            val mime = if (file.extension.lowercase(java.util.Locale.US) == "otf") "font/otf" else "font/ttf"
            val work = File(workDir, "assets/$sha.${NoteFormat.assetExtension(mime)}")
            if (!(work.exists() && work.length() == file.length())) {
                work.parentFile?.mkdirs()
                if (locked) addWorkAsset(file, work, "assets/$sha.${NoteFormat.assetExtension(mime)}") else file.copyTo(work, overwrite = true)
            }
            manifest.addFontAsset(sha, mime, file.length())
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A font could not be added to the note", e)
            false
        }
    }

    /**
     * The file of the font [id] to draw typed text with: the note's own copy when it has one,
     * otherwise the app's (the Fonts box). Null for a built-in font or one that cannot be found.
     */
    suspend fun fontFile(id: String): File? {
        if (!id.startsWith("asset:")) return null
        val sha = id.removePrefix("asset:")
        imageFile(sha)?.let { return it }
        return withContext(NoteIO.dispatcher) {
            try {
                com.atlvscw.slivernotes.storage.FontStore(app).find(id)?.file
            } catch (_: Exception) {
                null
            }
        }
    }

    // ---- Pull up to add a page (item 88.8) ----

    /**
     * Adds one blank page after the last page, in the note's own page size, template and colors.
     * Saved right away like any other change (item 4). Like a just inserted PDF page, it is listed
     * as empty and its page file is written when the note closes. Returns the new page's ID.
     */
    suspend fun addBlankPageAtEnd(): String? = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext null
        val entry = manifest.newBlankPageEntry(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH)
        manifest.insertPages(null, listOf(entry))
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        entry.optString("id")
    }

    /**
     * Adds [count] blank pages right after the page [afterId], in the note's own page size,
     * template and colors (the designer: one new page per picture). Saved at once.
     * Returns the new pages' IDs, in order.
     */
    suspend fun addBlankPagesAfter(afterId: String?, count: Int): List<String> = withContext(NoteIO.dispatcher) {
        if (readOnly || count <= 0) return@withContext emptyList()
        val entries = (0 until count).map { manifest.newBlankPageEntry(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH) }
        manifest.insertPages(afterId, entries)
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        entries.map { it.optString("id") }
    }

    /**
     * Moves the page [pageId] to place [toIndex] (page panel, drag to reorder, item 88.4). Saved
     * at once; the page numbers follow from the new order (items 88.9, 88.10).
     */
    suspend fun movePage(pageId: String, toIndex: Int): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        if (!manifest.movePage(pageId, toIndex)) return@withContext false
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        true
    }

    /**
     * A page deleted in the page panel (item 88.5), kept so Undo can put it back: its place, its
     * entry in the page list, its content, and the blank page that took its place if it was the
     * note's only page (88.7).
     */
    class DeletedPage(val pageId: String, val index: Int, val entry: org.json.JSONObject, val page: Page?, val fillerId: String?)

    /**
     * Deletes the page [pageId] (page panel, item 88.5). A note always keeps one page: deleting
     * the only page leaves one blank page (88.7). Saved at once. Null when nothing was deleted.
     */
    suspend fun deletePage(pageId: String): DeletedPage? = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext null
        val content = readPage(pageId)
        val (index, entry) = manifest.removePage(pageId) ?: return@withContext null
        synchronized(pendingPages) { pendingPages.remove(pageId) }
        var filler: String? = null
        if (manifest.pages().isEmpty()) {
            val blank = manifest.newBlankPageEntry(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH)
            manifest.insertPages(null, listOf(blank))
            filler = blank.optString("id")
        }
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        DeletedPage(pageId, index, entry, content, filler)
    }

    /**
     * Note style (items 42, 44, 84; the designer): the pages [ids] take [template], [pageColor]
     * and [lineColor] (colors as #AARRGGBB). Imported PDF pages are left as they are (item 45).
     * With [allPages], new pages take them too. Saved at once.
     */
    /**
     * [size] (width and height in points), when given, goes on those of the pages that are empty
     * (the designer: a page with anything on it keeps its size); with [allPages] new pages take
     * it too. Returns how many pages kept their size because something is on them, or -1 when
     * nothing was saved.
     */
    suspend fun setNoteStyle(
        ids: Set<String>, template: String, pageColor: String, lineColor: String, allPages: Boolean,
        size: Pair<Double, Double>? = null,
        /** True for a picture template: the page takes its shape even with writing on it (the designer). */
        forceSize: Boolean = false,
    ): Int =
        withContext(NoteIO.dispatcher) {
            if (readOnly) return@withContext -1
            var changed = false
            var kept = 0
            for (entry in manifest.pages()) {
                val id = entry.optString("id")
                if (id !in ids) continue
                if (manifest.look(entry).pdf != null) continue
                entry.put("template", template).put("pageColor", pageColor).put("lineColor", lineColor)
                changed = true
                if (size != null && (entry.optDouble("width") != size.first || entry.optDouble("height") != size.second)) {
                    // Unreadable counts as not empty, so nothing on it can be cut off.
                    val page = readPage(id)
                    if (forceSize || (page != null && page.itemsCount == 0)) {
                        entry.put("width", size.first).put("height", size.second)
                    } else {
                        kept++
                    }
                }
            }
            if (allPages) {
                manifest.setDefaults(template, pageColor, lineColor)
                if (size != null) manifest.setPageSize(size.first, size.second)
                changed = true
            }
            if (!changed) return@withContext -1
            writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
            dirty = true
            changedSinceBackup = true
            publishPages()
            kept
        }

    /** Turns the page's bookmark on or off (page panel, item 88.5). Saved at once. */
    suspend fun setBookmarked(pageId: String, on: Boolean): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        val entry = manifest.pages().firstOrNull { it.optString("id") == pageId } ?: return@withContext false
        entry.put("bookmarked", on)
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        true
    }

    /**
     * The page's tint ("Tint entire page", the designer): [tint] is the Highlighter's color with
     * its see-through amount, or 0 to take the tint off. Saved at once.
     */
    suspend fun setTint(pageId: String, tint: Int): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        val entry = manifest.pages().firstOrNull { it.optString("id") == pageId } ?: return@withContext false
        if (tint == 0) entry.remove("tint") else entry.put("tint", String.format("#%08X", tint))
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        true
    }

    /** A copied page (page panel Copy and Cut, item 88.3): its entry in the page list and its content. */
    class CopiedPage(val entry: String, val page: Page?)

    /**
     * A picture or PDF that copied pages use, carried along so the pages can be pasted into
     * another note (the designer): its entry in the asset list and a copy of its file in the
     * app's cache, pageclip/.
     */
    class CopiedAsset(val sha: String, val info: String, val file: File)

    /** Copied pages and the files they need. */
    class CopiedPages(val pages: List<CopiedPage>, val assets: List<CopiedAsset>)

    /**
     * The pages [ids], in the note's order, as they are now, for the page clipboard, with the
     * pictures and PDFs on them linked or copied into the app's cache so they outlive this note
     * being closed. Only the newest copy's files are kept there.
     */
    suspend fun copyPages(ids: Set<String>): CopiedPages = withContext(NoteIO.dispatcher) {
        val pages = manifest.pages().filter { it.optString("id") in ids }
            .map { CopiedPage(it.toString(), readPage(it.optString("id"))) }
        val need = LinkedHashSet<String>()
        for (c in pages) {
            manifest.look(org.json.JSONObject(c.entry)).pdf?.let { need += it }
            for ((_, pic) in Pictures.of(c.page?.itemsList ?: emptyList())) need += pic.asset
            // Recordings and audio files on the pages go along too (items 101, 102).
            for (it in c.page?.itemsList ?: emptyList()) {
                if (it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.AUDIO && it.audio.asset.isNotEmpty()) need += it.audio.asset
            }
        }
        val dir = if (locked) File(NoteIO.lockedClip(app), "pages") else File(app.cacheDir, "pageclip")
        val assets = ArrayList<CopiedAsset>()
        val keep = HashSet<String>()
        for (sha in need) {
            try {
                val info = manifest.json.optJSONObject("assets")?.optJSONObject(sha) ?: continue
                val mime = info.optString("mime")
                val source = (if (mime == "application/pdf") pdfFileNow(sha) else imageFile(sha)) ?: continue
                val target = File(dir, "$sha.${if (mime == "application/pdf") "pdf" else NoteFormat.assetExtension(mime)}")
                if (!(target.exists() && target.length() == source.length())) PdfAssets.linkOrCopy(source, target)
                keep += target.name
                assets += CopiedAsset(sha, info.toString(), target)
            } catch (e: Exception) {
                Log.w("SliverNotes", "A file on a copied page could not be carried along", e)
            }
        }
        dir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
        CopiedPages(pages, assets)
    }

    /**
     * Pastes copied pages right after the page [afterId] (item 91), each as a new page with
     * everything that was on it. Saved at once. Returns the new pages' IDs, in order.
     */
    suspend fun pastePages(afterId: String?, copied: CopiedPages): List<String>? = withContext(NoteIO.dispatcher) {
        val copies = copied.pages
        if (readOnly || copies.isEmpty()) return@withContext emptyList()
        // Pictures and PDFs this note does not have yet (pages from another note) are brought in
        // with the pages. Null when one of them is missing, and nothing is pasted then.
        val have = manifest.assets().keys
        val need = LinkedHashSet<String>()
        for (c in copies) {
            manifest.look(org.json.JSONObject(c.entry)).pdf?.let { if (it !in have) need += it }
            for ((_, pic) in Pictures.of(c.page?.itemsList ?: emptyList())) if (pic.asset !in have) need += pic.asset
            for (it in c.page?.itemsList ?: emptyList()) {
                if (it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.AUDIO && it.audio.asset.isNotEmpty() && it.audio.asset !in have) need += it.audio.asset
            }
        }
        val carried = copied.assets.associateBy { it.sha }
        if (need.any { carried[it]?.file?.exists() != true }) return@withContext null
        try {
            for (sha in need) {
                val a = carried.getValue(sha)
                val work = File(workDir, "assets/${a.file.name}")
                if (!(work.exists() && work.length() == a.file.length())) addWorkAsset(a.file, work, "assets/${a.file.name}")
                val obj = manifest.json.optJSONObject("assets") ?: org.json.JSONObject().also { manifest.json.put("assets", it) }
                obj.put(sha, org.json.JSONObject(a.info))
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "Copied pages' files could not be brought in", e)
            return@withContext null
        }
        val entries = ArrayList<org.json.JSONObject>()
        for (c in copies) {
            val id = NoteFormat.newPageId()
            val entry = org.json.JSONObject(c.entry)
            entry.put("id", id)
            entry.remove("thumbHash")
            val bytes = (c.page ?: Page.parseFrom(PdfAssets.EMPTY_PAGE)).toByteArray()
            entry.put("hash", NoteFormat.sha256(bytes))
            writeWork(NoteFormat.pageEntry(id), bytes)
            entries += entry
        }
        manifest.insertPages(afterId, entries)
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        entries.map { it.optString("id") }
    }

    /** Undo of [deletePage]: the page goes back to its place with everything on it. */
    suspend fun restorePage(d: DeletedPage): Boolean = withContext(NoteIO.dispatcher) {
        if (readOnly) return@withContext false
        if (manifest.pageIds().contains(d.pageId)) return@withContext false
        if (d.page != null) writeWork(NoteFormat.pageEntry(d.pageId), d.page.toByteArray())
        manifest.insertPageAt(d.index, d.entry)
        // The blank page that stood in for the note's only page goes again, if nothing is on it.
        val filler = d.fillerId
        if (filler != null && manifest.pageIds().contains(filler) && (readPage(filler)?.itemsCount ?: 1) == 0) {
            manifest.removePage(filler)
        }
        writeWork(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        dirty = true
        changedSinceBackup = true
        publishPages()
        true
    }

    // ---- Backups (item 105) ----

    private fun workingBackupTimes(): List<String> =
        File(workDir, "backups").listFiles()
            ?.filter { File(it, NoteFormat.MANIFEST_ENTRY).exists() && Backups.millis(it.name) != null }
            ?.map { it.name }?.sorted() ?: emptyList()

    /** At most one backup every 5 minutes while the note is being changed. */
    private fun backupIfDue() {
        if (!backupsOn || readOnly) return
        val last = (fileBackupTimes + workingBackupTimes()).mapNotNull { Backups.millis(it) }.maxOrNull() ?: 0L
        if (System.currentTimeMillis() - last >= Backups.MIN_GAP_MS) makeBackup()
    }

    /**
     * Makes a backup of the note as it is now, in the working folder; it goes into the file at
     * the next repack (Appendix B section 3). Only changed pages are kept here; pages still the
     * same as in the note file are kept by the repack if they change later.
     */
    private fun makeBackup() {
        try {
            val time = Backups.newTime()
            if (time in fileBackupTimes || time in workingBackupTimes()) return
            val m = manifest.copy()
            // The map of random names belongs to the note's own list, not to a backup's.
            if (locked) m.setLockNames(null)
            for (page in m.pages()) {
                val id = page.optString("id")
                val bytes = readWorkingPage(id) ?: continue
                val hash = NoteFormat.sha256(bytes)
                val inFile = page.optString("hash")
                page.put("hash", hash)
                if (hash == inFile) continue
                val k = Backups.key(id, hash)
                if (k in workBackupKeys) continue
                writeWork(Backups.pageEntry(time, id), bytes)
                workBackupKeys += k
            }
            // The manifest goes last: a backup folder without one is unfinished and is ignored.
            writeWork(Backups.manifestEntry(time), m.toBytes())
            changedSinceBackup = false
        } catch (e: Exception) {
            Log.w("SliverNotes", "A backup could not be made", e)
        }
    }

    /**
     * The note is being put away: the pages changed while it was open lose the Paintbrush strokes
     * the area eraser has wiped away whole (item 654), and their Textured strokes are cut down to
     * the parts that still show (item 661). Nothing of what goes shows, and Undo ends with the
     * note. The backup made just before still holds them.
     */
    private fun dropHidden() {
        try {
            val ptPerDp = Pens.ptPerDp(app)
            for (page in manifest.pages()) {
                val id = page.optString("id")
                val bytes = readWorkingPage(id) ?: continue
                val cut = InkErase.withoutHidden(Page.parseFrom(bytes), ptPerDp)
                val left = cut ?: continue
                writeWork(NoteFormat.pageEntry(id), left.toByteArray())
                // A stroke that holds only parts of itself is drawn wrong by a version that does
                // not know of parts: the note says which version it needs from now on.
                if (manifest.minReaderVersion < NoteFormat.PARTS_VERSION &&
                    left.itemsList.any { it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.STROKE && it.stroke.partsCount > 0 }
                ) manifest.json.put("minReaderVersion", NoteFormat.PARTS_VERSION)
                // The same for a stroke whose parts hold their own rows of picked up colors.
                if (manifest.minReaderVersion < NoteFormat.MIXED_PARTS_VERSION &&
                    left.itemsList.any { item ->
                        item.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.STROKE && item.stroke.partsList.any { it.rows > 0 }
                    }
                ) manifest.json.put("minReaderVersion", NoteFormat.MIXED_PARTS_VERSION)
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "The wiped strokes could not be taken off", e)
        }
    }

    /** Waits for any saves in progress, then says whether the file needs writing (item 4). */
    suspend fun hasChanges(): Boolean = withContext(NoteIO.dispatcher) { dirty && !readOnly }

    /** The page's bytes from the working folder, or null if it has none or it does not parse. */
    private fun readWorkingPage(pageId: String): ByteArray? {
        val f = File(workDir, NoteFormat.pageEntry(pageId))
        if (!f.exists()) return null
        return try {
            readWork(NoteFormat.pageEntry(pageId)).also { Page.parseFrom(it) }
        } catch (_: Exception) {
            null
        }
    }

    // ---- Closing (repack) ----

    suspend fun repack(): RepackResult = withContext(NoteIO.dispatcher) { repackNow() }

    /** Section 7, closing a note. Runs on the NoteIO thread. */
    internal fun repackNow(): RepackResult {
        if (readOnly || !dirty) return RepackResult.NothingToDo
        val out = File(workDir, REPACK_FILE)
        try {
            // A save in place that was cut off earlier is taken back first.
            if (journal.appendBase >= 0) takeBackAppend()
            if (journal.replacing) {
                finishReplace(out)
                if (!dirty) return RepackResult.Saved
            }
            // One backup on close (item 105).
            if (backupsOn && changedSinceBackup) makeBackup()
            dropHidden()
            // A big note is saved in place, writing only what changed. Null: this save writes
            // the whole file again, as below.
            saveInPlace()?.let { return it }
            out.delete()
            val m = manifest.copy()
            var fellBack = false
            FileOutputStream(out).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                val zw = ZipWriter(bos)
                fellBack = writeEntries(zw, m, inPlace = false)
                bos.flush()
                fos.fd.sync()
            }
            if (!NoteDocs.isValidNote(out)) throw IOException("The new note file did not check out")

            val now = NoteDocs.stamp(app, uri)
            val result: RepackResult
            if (saveAsCopy || now == null || now != journal.stamp) {
                val reason = if (saveAsCopy) saveAsCopyReason else "The note file was changed outside Sliver Notes"
                val newTitle = NoteDocs.uniqueTitle(app, tree, parentDocId, "$title (recovered)")
                val newDoc = NoteDocs.createFile(app, tree, parentDocId, newTitle)
                val newUri = NoteDocs.uri(tree, newDoc)
                NoteDocs.overwrite(app, newUri, out)
                if (!NoteDocs.isValidNote(app, newUri)) throw IOException("The recovered copy did not check out")
                docId = newDoc
                title = newTitle
                saveAsCopy = false
                saveAsCopyReason = ""
                result = RepackResult.SavedAsCopy("$reason, so your changes were saved as \"$newTitle\".")
            } else {
                journal.replacing = true
                journal.write(workDir)
                replaceOriginal(out)
                result = RepackResult.Saved
            }
            if (fellBack) {
                Log.w("SliverNotes", "A page in the working folder did not parse; the saved version was used")
            }
            reloadAfterRepack(m, out)
            return if (fellBack && result == RepackResult.Saved) {
                RepackResult.SavedAsCopy("A page went back to its last saved version.")
            } else {
                result
            }
        } catch (e: Exception) {
            Log.e("SliverNotes", "Repack failed", e)
            if (!journal.replacing) out.delete()
            return RepackResult.Failed("The note file could not be written. Your changes are kept and will be saved next time.")
        }
    }

    /**
     * Writes the note's entries through [zw] (section 7, closing a note, steps 2 to 6): changed
     * pages from the working folder, everything else from the note file, the manifest last, then
     * the central directory. Returns true when a page in the working folder did not parse and its
     * saved version was used instead.
     *
     * With [inPlace], [zw] adds to the end of the note file itself: an entry that has not changed
     * is listed where it already is instead of being copied, so only what changed is written.
     */
    private fun writeEntries(zw: ZipWriter, m: Manifest, inPlace: Boolean): Boolean {
        if (locked) return writeLockedEntries(zw, m, inPlace)
        var fellBack = false
        val reader = zip
        fun copy(r: ZipReader, e: ZipEntryInfo, name: String = e.name) {
            if (inPlace && name == e.name) zw.keep(e) else r.copyRaw(e, zw, name)
        }
        val oldMime = if (inPlace) reader?.entry(NoteFormat.MIMETYPE_ENTRY) else null
        if (oldMime != null) {
            zw.keep(oldMime)
        } else {
            zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
        }
        val done = hashSetOf(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MANIFEST_ENTRY)
        for ((index, page) in m.pages().withIndex()) {
            val id = page.optString("id")
            val pageName = NoteFormat.pageEntry(id)
            val thumbName = NoteFormat.thumbEntry(id)
            val changed = readWorkingPage(id)
            if (changed == null && File(workDir, pageName).exists()) fellBack = true
            val look = m.look(page)
            if (changed != null) {
                zw.addDeflated(pageName, changed)
                val hash = NoteFormat.sha256(changed)
                page.put("hash", hash)
                // The drawing engine is taken out, so a thumbnail cannot show
                // ink. A changed page that has ink gets no thumbnail at all, never one without
                // its ink marked as up to date; the new engine makes it again.
                val hasInk = runCatching {
                    Page.parseFrom(changed).itemsList.any { it.kindCase == com.atlvscw.slivernotes.proto.Item.KindCase.STROKE }
                }.getOrDefault(false)
                // A PDF page with no ink gets no thumbnail until it is needed (item 67).
                if (hasInk || (look.pdf != null && index > 0)) {
                    page.remove("thumbHash")
                } else {
                    zw.addStored(thumbName, thumbnailFor(look))
                    page.put("thumbHash", hash)
                }
            } else if (reader != null && (reader.entry(pageName) != null || page.optString("hash") != PdfAssets.EMPTY_PAGE_HASH)) {
                reader.entry(pageName)?.let { copy(reader, it) }
                reader.entry(thumbName)?.let { copy(reader, it) }
            } else if (page.optString("hash") == PdfAssets.EMPTY_PAGE_HASH) {
                // A just inserted PDF page: its empty page file is written now (item 67).
                zw.addDeflated(pageName, PdfAssets.EMPTY_PAGE)
                if (index == 0) {
                    zw.addStored(thumbName, thumbnailFor(look))
                    page.put("thumbHash", PdfAssets.EMPTY_PAGE_HASH)
                } else {
                    page.remove("thumbHash")
                }
            }
            done += pageName
            done += thumbName
        }
        // Backups (item 105): the newest 30 are kept. Each page a backup needs is stored
        // once, unless the note itself still has that exact page.
        val fileBackups = reader?.let { r -> runCatching { Backups.readManifests(r) }.getOrNull() } ?: emptyMap()
        val workBackups = LinkedHashMap<String, Manifest>()
        for (t in workingBackupTimes()) {
            runCatching { Manifest.parse(File(workDir, "backups/$t/${NoteFormat.MANIFEST_ENTRY}").readBytes()) }
                .getOrNull()?.let { workBackups[t] = it }
        }
        val keep = (fileBackups.keys + workBackups.keys).sorted().takeLast(Backups.MAX)
        val emitted = HashSet<String>()
        for (page in m.pages()) emitted += Backups.key(page.optString("id"), page.optString("hash"))
        val fromFileBackups = reader?.let { Backups.storedPages(it, fileBackups) } ?: emptyMap()
        val fromWork = HashMap<String, File>()
        for ((t, bm) in workBackups) {
            for (page in bm.pages()) {
                val id = page.optString("id")
                val f = File(workDir, "backups/$t/${NoteFormat.pageEntry(id)}")
                if (f.exists()) fromWork.putIfAbsent(Backups.key(id, page.optString("hash")), f)
            }
        }
        val fromOldPages = HashMap<String, ZipEntryInfo>()
        if (reader != null) {
            for (page in manifest.pages()) {
                val id = page.optString("id")
                reader.entry(NoteFormat.pageEntry(id))?.let { fromOldPages[Backups.key(id, page.optString("hash"))] = it }
            }
        }
        val assets = LinkedHashMap(m.assets())
        for (t in keep) {
            val bm = workBackups[t] ?: fileBackups[t] ?: continue
            for ((key, mime) in bm.assets()) assets.putIfAbsent(key, mime)
            for (page in bm.pages()) {
                val id = page.optString("id")
                val k = Backups.key(id, page.optString("hash"))
                if (!emitted.add(k)) continue
                val name = Backups.pageEntry(t, id)
                val work = fromWork[k]
                when {
                    work != null -> zw.addDeflated(name, work.readBytes())
                    reader != null && fromFileBackups[k] != null -> copy(reader, fromFileBackups.getValue(k), name)
                    reader != null && fromOldPages[k] != null -> copy(reader, fromOldPages.getValue(k), name)
                    else -> Log.w("SliverNotes", "A backup page could not be found: $k")
                }
                done += name
            }
            val manifestName = Backups.manifestEntry(t)
            val workManifest = workBackups[t]
            if (workManifest != null) {
                zw.addDeflated(manifestName, workManifest.toBytes())
            } else {
                reader?.let { r -> r.entry(manifestName)?.let { copy(r, it) } }
            }
            done += manifestName
        }
        for ((key, mime) in assets) {
            val name = "assets/$key.${NoteFormat.assetExtension(mime)}"
            val added = File(workDir, name)
            if (added.exists()) {
                // Read a piece at a time: a PDF book can be hundreds of MB (item 67).
                zw.addStoredFile(name, added)
            } else {
                reader?.let { r -> r.entry(name)?.let { copy(r, it) } }
            }
            done += name
        }
        // The cover cache and any entry this version does not know are kept as they are
        // (section 2 rule 10, section 3). Pages, assets and thumbnails no longer listed in
        // the manifest are left out; backups were written above.
        reader?.let { r ->
            for (e in r.entries) {
                val n = e.name
                if (n in done) continue
                if (n.startsWith("pages/") || n.startsWith("assets/") || n.startsWith("cache/thumbs/")) continue
                if (n.startsWith("backups/")) continue
                copy(r, e)
                done += n
            }
        }
        m.stampSaved(writer)
        zw.addDeflated(NoteFormat.MANIFEST_ENTRY, m.toBytes())
        zw.finish()
        return fellBack
    }

    /**
     * Saves a big note in place (the designer: a 900 page PDF book must close
     * fast): only the changed pages, new assets, new backups and the manifest are written, at the
     * end of the note file, followed by a new central directory that lists every unchanged entry
     * where it already is. Nothing already in the file is touched, so the old file is whole
     * until the last byte is flushed.
     *
     * If it is cut off (the app is killed, the tablet dies), the journal still holds the file's
     * old size: the file is cut back to it, which makes it the old file again, and the save runs
     * again from the working folder, which is kept until a save is checked ([takeBackAppend]).
     *
     * Old versions of changed entries stay in the file as unused space. Once that passes a
     * quarter of the file, the next save writes the whole file again, which clears it. Small
     * notes are always written whole, since that is quick for them.
     *
     * Returns null when this save has to write the whole file instead.
     */
    private fun saveInPlace(): RepackResult? {
        val reader = zip ?: return null
        val src = source ?: return null
        if (saveAsCopy) return null
        val now = NoteDocs.stamp(app, uri) ?: return null
        val base = now.size
        if (now != journal.stamp || base != src.size || base < IN_PLACE_MIN_BYTES) return null
        if (reader.entry(NoteFormat.MIMETYPE_ENTRY)?.localOffset != 0L) return null
        val unused = unusedBytes(reader, base)
        if (unused > IN_PLACE_UNUSED_FLOOR && unused * 4 > base) return null

        val m = manifest.copy()
        var fellBack = false
        var opened = false
        try {
            journal.appendBase = base
            journal.write(workDir)
            var end = -1L
            val pfd = app.contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot write the note file")
            opened = true
            pfd.use {
                FileOutputStream(it.fileDescriptor).use { fos ->
                    val channel = fos.channel
                    if (channel.size() != base) throw IOException("The note file changed size")
                    channel.position(base)
                    val bos = BufferedOutputStream(fos, 256 * 1024)
                    val zw = ZipWriter(bos, base)
                    fellBack = writeEntries(zw, m, inPlace = true)
                    bos.flush()
                    end = zw.offset
                    fos.fd.sync()
                }
            }
            val stamp = NoteDocs.stamp(app, uri)
            if (stamp == null || stamp.size != end || !NoteDocs.isValidNote(app, uri)) {
                throw IOException("The note file did not check out after saving in place")
            }
            // The journal first: once it no longer says a save is under way, the working folder
            // can go. Cut off between the two, the next open just saves the same pages again.
            journal.appendBase = -1L
            journal.stamp = stamp
            journal.manifestSha = NoteFormat.sha256(m.toBytes())
            journal.write(workDir)
        } catch (e: Exception) {
            Log.w("SliverNotes", "Saving in place did not work; the whole file is written instead", e)
            if (opened) {
                // If the file cannot be put back, this throws and the save fails with every
                // change kept in the working folder.
                takeBackAppend()
            } else {
                // The file was never opened for writing, so there is nothing to take back.
                journal.appendBase = -1L
                journal.write(workDir)
            }
            return null
        }
        if (fellBack) {
            Log.w("SliverNotes", "A page in the working folder did not parse; the saved version was used")
        }
        reloadAfterRepack(m, File(workDir, REPACK_FILE))
        return if (fellBack) RepackResult.SavedAsCopy("A page went back to its last saved version.") else RepackResult.Saved
    }

    /** About how many bytes of the note file no entry uses (old versions left by saves in place). */
    private fun unusedBytes(reader: ZipReader, fileSize: Long): Long {
        // Each entry: its local header and name, its data, and its line in the central directory.
        var used = 22L
        for (e in reader.entries) used += 30L + 46L + 2L * e.name.length + e.compressedSize
        return (fileSize - used).coerceAtLeast(0L)
    }

    /**
     * Takes back a save in place that was cut off: the note file is cut back to the size the
     * journal recorded before the save began, which makes it the old file again, since a save in
     * place only ever adds to the end. The working folder still holds every change, so the save
     * simply runs again. Throws if the file cannot be put back yet; it is tried again next time.
     */
    private fun takeBackAppend() {
        val base = journal.appendBase
        if (base < 0) return
        val size = NoteDocs.truncate(app, uri, base)
        if (size > base) throw IOException("The note file could not be put back")
        // Only a file that is again exactly the one that was opened counts as not changed outside
        // the app; anything else is saved as a recovered copy (section 7, note 3).
        val stamp = NoteDocs.stamp(app, uri)
        if (stamp != null && size == base && journal.manifestSha.isNotEmpty()) {
            val sha = try {
                FileSource.open(app, uri).use { s ->
                    val r = ZipReader(s)
                    manifestMark(r, journal.locked)
                }
            } catch (_: Exception) {
                ""
            }
            if (sha == journal.manifestSha) journal.stamp = stamp
        }
        journal.appendBase = -1L
        journal.write(workDir)
    }

    /**
     * A page thumbnail for cache/thumbs/. A PDF page is drawn with its PDF, wider than other
     * thumbnails so a PDF cover stays sharp on its home tile (item 43).
     */
    private fun thumbnailFor(look: PageLook): ByteArray {
        val sha = look.pdf ?: return PagePainter.thumbnail(look)
        val pdf = pdfFileNow(sha)?.let { PdfPages.renderBlocking(it, sha, look.pdfPage, PDF_THUMB_WIDTH) }
        return PagePainter.thumbnail(look, PDF_THUMB_WIDTH, pdf)
    }

    /** Writes the checked file over the original and checks it (section 7, note 4). */
    private fun replaceOriginal(file: File) {
        NoteDocs.overwrite(app, uri, file)
        val stamp = NoteDocs.stamp(app, uri)
        if (stamp == null || (stamp.size >= 0 && stamp.size != file.length()) || !NoteDocs.isValidNote(app, uri)) {
            throw IOException("The note file did not check out after writing")
        }
    }

    /** A replace that was cut off is finished from the checked copy before anything else. */
    private fun finishReplace(file: File) {
        if (!NoteDocs.isValidNote(file)) {
            journal.replacing = false
            journal.write(workDir)
            return
        }
        replaceOriginal(file)
        reloadAfterRepack(Manifest.parse(readManifestFrom(file)), file)
    }

    private fun readManifestFrom(file: File): ByteArray = FileSource.open(file).use { s ->
        val r = ZipReader(s)
        pieceRead(r, pieceEntry(r, NoteFormat.MANIFEST_ENTRY)!!)
    }

    /** After a repack the note keeps going from the new file, with a fresh working folder. */
    private fun reloadAfterRepack(written: Manifest, packed: File) {
        source?.close()
        source = null
        zip = null
        val src = FileSource.open(app, uri)
        source = src
        zip = ZipReader(src)
        manifest = written
        File(workDir, "pages").deleteRecursively()
        File(workDir, "assets").deleteRecursively()
        File(workDir, "backups").deleteRecursively()
        workBackupKeys.clear()
        fileBackupTimes = runCatching { backupTimes(zip!!) }.getOrDefault(emptyList())
        File(workDir, NoteFormat.MANIFEST_ENTRY).delete()
        packed.delete()
        dirty = false
        val stamp = NoteDocs.stamp(app, uri) ?: DocStamp(-1, 0)
        val mark = if (locked) manifestMark(zip!!, true) else NoteFormat.sha256(written.toBytes())
        journal = Journal(uri, tree, docId, parentDocId, stamp, mark, replacing = false, locked = locked)
        journal.write(workDir)
        publishPages()
    }

    /** Leaves the note. The working folder is kept if there are changes not yet in the file. */
    suspend fun close() {
        withContext(NoteIO.dispatcher) { closeNow() }
        NoteIO.sessions.remove(workDir.path)
    }

    internal fun closeNow() {
        source?.close()
        source = null
        zip = null
        lockedClose()
        if (viewOnly) return
        if (!dirty && !journal.replacing) workDir.deleteRecursively()
    }

    /** Opened read-only from Trash (item 52): nothing is ever written for it. */
    private var viewOnly = false

    /** The PDFs (by SHA-256) this note has used while open: their cache copies are kept. */
    internal val usedPdfs: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The PDFs whose cache copy was marked as used since the note was opened. */
    private val touched: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Renames the note (item 111). The file is renamed to the new title and is not rewritten
     * (Appendix B section 4 rule 4). A title already used in the folder gets "(1)" and so on.
     * Returns the title the note ended up with.
     */
    suspend fun rename(wanted: String): String = withContext(NoteIO.dispatcher) {
        val clean = wanted.trim()
        if (readOnly || clean.isEmpty() || clean == title) return@withContext title
        val free = if (clean.equals(title, ignoreCase = true)) clean
        else NoteDocs.uniqueTitle(app, tree, parentDocId, clean)
        val newDoc = try {
            Docs.rename(app, tree, docId, free + NoteDocs.EXTENSION)
        } catch (e: Exception) {
            Log.w("SliverNotes", "Rename failed", e)
            return@withContext title
        }
        NoteIO.sessions.remove(workDir.path)
        docId = newDoc
        title = (NoteDocs.displayName(app, uri) ?: "$free${NoteDocs.EXTENSION}").removeSuffix(NoteDocs.EXTENSION)
        // The working folder is named after the note's path, so it follows the new name.
        val newDir = NoteIO.workDirFor(app, uri)
        if (newDir.path != workDir.path) {
            newDir.deleteRecursively()
            if (workDir.exists() && !workDir.renameTo(newDir)) {
                workDir.copyRecursively(newDir, overwrite = true)
                workDir.deleteRecursively()
            }
            workDir = newDir
        }
        journal = Journal(uri, tree, docId, parentDocId, NoteDocs.stamp(app, uri) ?: journal.stamp, journal.manifestSha, journal.replacing, locked = locked)
        if (workDir.exists()) journal.write(workDir)
        NoteIO.sessions[workDir.path] = this@NoteSession
        title
    }

    companion object {
        internal const val REPACK_FILE = "repack.sliver"

        /** The cache folders an import sets a file down in before a note takes it in. */
        private val LOCKED_IMPORT_DIRS = listOf("pdf", "pictures", "recording")

        /** Notes smaller than this are always written whole; that is quick for them. */
        private const val IN_PLACE_MIN_BYTES = 4L * 1024 * 1024

        /** Unused space under this never forces the whole file to be written again. */
        private const val IN_PLACE_UNUSED_FLOOR = 1L * 1024 * 1024

        /** Thumbnail width for PDF pages: sharp on a 112 dp home tile. */
        const val PDF_THUMB_WIDTH = 448

        /**
         * Opens a note (section 7, opening steps 1 to 7). Throws if the file cannot be read at all;
         * nothing is ever written over a file that could not be read.
         */
        suspend fun open(
            context: Context,
            tree: Uri,
            docId: String,
            parentDocId: String,
            viewOnly: Boolean = false,
            password: String? = null,
        ): NoteSession {
            val app = context.applicationContext
            val uri = NoteDocs.uri(tree, docId)
            val workDir = NoteIO.workDirFor(app, uri)
            if (viewOnly) {
                // Notes open read-only from Trash (item 52): no working folder, nothing saved.
                return withContext(NoteIO.dispatcher) {
                    val session = NoteSession(app, tree, docId, parentDocId, workDir)
                    session.viewOnly = true
                    session.givenPassword = password
                    session.loadFromFile()
                    session.readOnly = true
                    session
                }
            }
            NoteIO.sessions[workDir.path]?.let { if (!it.locked) return it }
            return withContext(NoteIO.dispatcher) {
                NoteIO.sessions[workDir.path]?.let {
                    it.checkPassword(password)
                    return@withContext it
                }
                val notes = mutableListOf<String>()
                if (workDir.exists()) Recovery.recover(app, workDir)?.let(notes::add)
                val session = NoteSession(app, tree, docId, parentDocId, workDir)
                session.givenPassword = password
                val leftover = if (workDir.exists()) Journal.read(workDir) else null
                if (leftover != null) {
                    // Recovery could not finish; keep working from the folder so nothing is lost.
                    session.attach(leftover)
                    session.dirty = true
                    session.loadViewFromManifest()
                } else {
                    session.loadFromFile()
                    if (!session.readOnly) {
                        workDir.mkdirs()
                        session.journal.write(workDir)
                        session.lockHeader?.let { writeAtomic(File(workDir, NoteLock.LOCK_ENTRY), it.toJson().toByteArray(Charsets.UTF_8)) }
                    }
                }
                session.openMessages.addAll(0, notes)
                NoteIO.sessions[workDir.path] = session
                session
            }
        }

        /** True when the note file at [uri] is a locked note. No password is needed to tell. */
        fun isLocked(context: Context, uri: Uri): Boolean = try {
            FileSource.open(context, uri).use { ZipReader(it).entry(NoteLock.LOCK_ENTRY) != null }
        } catch (_: Exception) {
            false
        }

        /**
         * A locked note's leftover working folder is scrambled, and there is no password at the
         * app's start, so its changes wait until the note is next opened. What needs no password
         * is still done now, so the note file is whole: a save in place that was cut off is taken
         * back, and a replace that was cut off is finished from the checked copy, which already
         * holds every change.
         */
        internal fun settleLocked(context: Context, journal: Journal, workDir: File) {
            val session = NoteSession(context, journal.tree, journal.docId, journal.parentDocId, workDir)
            session.journal = journal
            try {
                if (journal.appendBase >= 0) session.takeBackAppend()
                if (journal.replacing) {
                    val file = File(workDir, REPACK_FILE)
                    if (NoteDocs.isValidNote(file)) {
                        session.replaceOriginal(file)
                        workDir.deleteRecursively()
                    } else {
                        journal.replacing = false
                        journal.write(workDir)
                    }
                }
            } catch (e: Exception) {
                Log.w("SliverNotes", "A locked note could not be settled yet", e)
            }
        }

        /** Used by crash recovery: packs a leftover working folder into its note (section 8). */
        internal fun recoverFrom(context: Context, journal: Journal, workDir: File): RepackResult {
            val session = NoteSession(context, journal.tree, journal.docId, journal.parentDocId, workDir)
            return try {
                session.attach(journal)
                session.dirty = true
                val result = session.repackNow()
                if (result !is RepackResult.Failed) session.closeNow() else session.source?.close()
                result
            } catch (e: Exception) {
                Log.e("SliverNotes", "Recovery failed", e)
                session.source?.close()
                RepackResult.Failed("A note could not be recovered yet. Its changes are kept and will be tried again.")
            }
        }
    }

    private fun loadViewFromManifest() {
        startPageId = manifest.viewPageId
        startOffsetY = manifest.viewOffsetY
        viewZoom = manifest.viewZoom.toFloat()
        viewZoomAcross = manifest.viewZoomAcross.toFloat()
        pageSetup = manifest.pageSetup
        horizontal = manifest.horizontal
        typing = manifest.typing
    }
}

/** Section 8: notes that were not closed cleanly are finished from their working folder. */
internal object Recovery {
    /** Returns a message to show, or null when it went quietly. */
    fun recover(context: Context, dir: File): String? {
        val journal = Journal.read(dir) ?: return null
        val pagesDir = File(dir, "pages")
        val hasWork = (pagesDir.list()?.isNotEmpty() == true) ||
            File(dir, NoteFormat.MANIFEST_ENTRY).exists() ||
            (File(dir, "assets").list()?.isNotEmpty() == true) ||
            journal.replacing ||
            journal.appendBase >= 0
        if (!hasWork) {
            dir.deleteRecursively()
            return null
        }
        if (journal.locked) {
            NoteSession.settleLocked(context, journal, dir)
            return null
        }
        return when (val r = NoteSession.recoverFrom(context, journal, dir)) {
            is RepackResult.SavedAsCopy -> r.message
            is RepackResult.Failed -> r.message
            else -> null
        }
    }
}
