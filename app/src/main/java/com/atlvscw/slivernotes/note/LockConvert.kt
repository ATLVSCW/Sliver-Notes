package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Turns a note with no lock into a locked note (item 735). It works on the note's file while the
 * note is closed, and the note's own code is not touched by it.
 *
 * How the note is kept safe:
 * 1. The locked file is built beside the note, in the note's private working folder. The note's
 *    file is only read.
 * 2. The new file is opened again with the password, and every piece in it is unscrambled and
 *    compared with the piece it was made from, by fingerprint.
 * 3. Only then is it put in the note's place, the same checked way a save is: the working folder
 *    is marked first, so a replace that is cut off is finished from the checked file at the app's
 *    next start.
 * 4. Anything going wrong before step 3 leaves the note's file exactly as it was.
 */
object LockConvert {
    /** How a convert ended. */
    sealed class Result {
        /** The note is locked now. */
        object Locked : Result()

        /** The note has no lock now. */
        object Unlocked : Result()

        /** It was stopped before the note's file was touched. */
        object Stopped : Result()

        /** It failed; the note's file is as it was unless [message] says otherwise. */
        class Failed(val message: String) : Result()
    }

    private class StoppedException : IOException("Stopped")

    private const val UNCHANGED = "The note could not be locked. Nothing was changed."

    /**
     * Locks the closed note [docId] under [password]. [onPiece] is told how many of the note's
     * pieces are scrambled so far, and of how many. [stop] is asked between pieces; once it says
     * true the convert ends with [Result.Stopped], unless the replace has begun.
     */
    suspend fun lock(
        context: Context,
        tree: Uri,
        docId: String,
        parentDocId: String,
        password: String,
        onPiece: (done: Int, total: Int) -> Unit = { _, _ -> },
        stop: () -> Boolean = { false },
    ): Result = withContext(NoteIO.dispatcher) {
        lockNow(context.applicationContext, tree, docId, parentDocId, password, onPiece, stop)
    }

    /** [lock], on the note thread. */
    internal fun lockNow(
        app: Context,
        tree: Uri,
        docId: String,
        parentDocId: String,
        password: String,
        onPiece: (done: Int, total: Int) -> Unit,
        stop: () -> Boolean,
    ): Result {
        val uri = NoteDocs.uri(tree, docId)
        val workDir = NoteIO.workDirFor(app, uri)
        if (password.isEmpty() || NoteIO.sessions.containsKey(workDir.path)) return Result.Failed(UNCHANGED)
        // A working folder with a journal holds changes not yet in the file: never lock over them.
        if (workDir.exists()) {
            if (Journal.read(workDir) != null) return Result.Failed(UNCHANGED)
            workDir.deleteRecursively()
        }
        // Big pieces pass through here unscrambled for a moment; this area is emptied at every
        // start of the app, should the app be killed meanwhile.
        val scratch = File(NoteIO.lockedRoot(app), "convert-${java.util.UUID.randomUUID().toString().take(8)}")
        val out = File(workDir, NoteSession.REPACK_FILE)
        var key: NoteLock.Key? = null
        var replacing = false
        try {
            val before = NoteDocs.stamp(app, uri) ?: throw IOException("The note file cannot be read")
            val (header, made) = NoteLock.newLock(password, NoteLock.tuneRounds())
            key = made
            workDir.mkdirs()
            scratch.mkdirs()
            val prints = build(app, uri, out, scratch, header, made, onPiece, stop)
            if (!NoteDocs.isValidNote(out)) throw IOException("The locked file did not check out")
            verify(out, password, prints, stop)
            if (NoteDocs.stamp(app, uri) != before) throw IOException("The note file was changed meanwhile")
            if (stop()) throw StoppedException()

            // From here the locked file is the note. The mark makes the app finish the replace
            // at its next start if this one is cut off.
            replacing = true
            Journal(uri, tree, docId, parentDocId, before, "", replacing = true, locked = true).write(workDir)
            NoteDocs.overwrite(app, uri, out)
            val after = NoteDocs.stamp(app, uri)
            if (after == null || (after.size >= 0 && after.size != out.length()) ||
                !NoteDocs.isValidNote(app, uri) || !NoteSession.isLocked(app, uri)
            ) {
                throw IOException("The note file did not check out after writing")
            }
            workDir.deleteRecursively()
            return Result.Locked
        } catch (e: StoppedException) {
            workDir.deleteRecursively()
            return Result.Stopped
        } catch (e: Exception) {
            Log.e("SliverNotes", "A note could not be locked", e)
            if (replacing) {
                // The checked file and its mark are kept: the replace is tried again when the
                // note is next opened or the app next starts.
                return Result.Failed("The note could not be locked yet. It will be finished when the note is opened again.")
            }
            workDir.deleteRecursively()
            return Result.Failed(UNCHANGED)
        } finally {
            key?.wipe()
            scratch.deleteRecursively()
        }
    }

    /**
     * Writes the locked file [out] from the note at [uri]: the mimetype, the lock piece, every
     * piece of the note scrambled under a random name, the real list of contents scrambled, which
     * says which name is which piece, and last the small readable list. Returns each scrambled
     * piece's name with the fingerprint of the plain bytes it was made from.
     */
    private fun build(
        app: Context,
        uri: Uri,
        out: File,
        scratch: File,
        header: NoteLock.Header,
        key: NoteLock.Key,
        onPiece: (Int, Int) -> Unit,
        stop: () -> Boolean,
    ): Map<String, String> {
        val prints = LinkedHashMap<String, String>()
        FileSource.open(app, uri).use { source ->
            val reader = ZipReader(source)
            if (reader.entry(NoteLock.LOCK_ENTRY) != null) throw IOException("The note is already locked")
            val manifestEntry = reader.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")
            val manifestBytes = reader.read(manifestEntry)
            val manifest = Manifest.parse(manifestBytes)
            if (manifest.locked) throw IOException("The note is already locked")
            val pieces = reader.entries.filter { it.name != NoteFormat.MIMETYPE_ENTRY && it.name != NoteFormat.MANIFEST_ENTRY }
            val total = pieces.size + 1
            var done = 0
            onPiece(0, total)
            // Each piece's own name, with the random name it is stored by.
            val names = org.json.JSONObject()
            FileOutputStream(out).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                val zw = ZipWriter(bos)
                zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                zw.addStored(NoteLock.LOCK_ENTRY, header.toJson().toByteArray(Charsets.UTF_8))
                for (e in pieces) {
                    if (stop()) throw StoppedException()
                    if (names.has(e.name)) throw IOException("A piece is in the note twice: ${e.name}")
                    val id = NoteFormat.newLockedId()
                    val name = NoteLock.LOCKED_FOLDER + id
                    if (prints.containsKey(name)) throw IOException("A name came up twice")
                    names.put(e.name, id)
                    if (e.name.startsWith("assets/")) {
                        // A picture, a PDF, a recording, a font: in slices, never whole in memory.
                        val plain = File(scratch, "plain.bin")
                        val sealed = File(scratch, "sealed.bin")
                        try {
                            val digest = MessageDigest.getInstance("SHA-256")
                            FileOutputStream(plain).use { p ->
                                val buffered = BufferedOutputStream(p, 256 * 1024)
                                reader.copyTo(e, Printing(buffered, digest)) { if (stop()) throw StoppedException() }
                                buffered.flush()
                            }
                            prints[name] = hex(digest.digest())
                            plain.inputStream().use { input ->
                                FileOutputStream(sealed).use { s ->
                                    val buffered = BufferedOutputStream(s, 256 * 1024)
                                    NoteLock.sealTo(key, name, input, buffered) { if (stop()) throw StoppedException() }
                                    buffered.flush()
                                }
                            }
                            plain.delete()
                            zw.addStoredFile(name, sealed)
                        } finally {
                            plain.delete()
                            sealed.delete()
                        }
                    } else {
                        val bytes = reader.read(e)
                        prints[name] = NoteFormat.sha256(bytes)
                        zw.addStored(name, NoteLock.seal(key, name, bytes))
                    }
                    done++
                    onPiece(done, total)
                }
                val realName = NoteFormat.LOCKED_LIST_ENTRY
                manifest.setLockNames(names)
                val realBytes = manifest.toBytes()
                prints[realName] = NoteFormat.sha256(realBytes)
                zw.addStored(realName, NoteLock.seal(key, realName, realBytes))
                zw.addDeflated(
                    NoteFormat.MANIFEST_ENTRY,
                    manifest.lockedCover(NoteFormat.newPageId(), PdfAssets.EMPTY_PAGE_HASH).toBytes(),
                )
                zw.finish()
                bos.flush()
                fos.fd.sync()
                onPiece(total, total)
            }
        }
        return prints
    }

    /**
     * Opens the locked file [file] with [password] as the app would, and compares every piece in
     * it with the fingerprint in [prints]. Throws unless all of it matches and nothing else is
     * in the file.
     */
    private fun verify(file: File, password: String, prints: Map<String, String>, stop: () -> Boolean) {
        FileSource.open(file).use { source ->
            val reader = ZipReader(source)
            val lockEntry = reader.entry(NoteLock.LOCK_ENTRY) ?: throw IOException("No lock piece")
            val header = NoteLock.Header.parse(String(reader.read(lockEntry), Charsets.UTF_8))
            val key = NoteLock.unlock(header, password) ?: throw IOException("The password does not open the locked file")
            try {
                val cover = Manifest.parse(reader.read(reader.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
                if (!cover.locked) throw IOException("The readable list is not marked locked")
                val plainNames = setOf(NoteFormat.MIMETYPE_ENTRY, NoteLock.LOCK_ENTRY, NoteFormat.MANIFEST_ENTRY)
                for (e in reader.entries) {
                    if (e.name !in plainNames && e.name !in prints) throw IOException("An unknown piece: ${e.name}")
                }
                if (reader.entries.size != prints.size + plainNames.size) throw IOException("The piece count is off")
                // The real list must open and name every scrambled piece but itself, each once.
                val realName = NoteFormat.LOCKED_LIST_ENTRY
                val realEntry = reader.entry(realName) ?: throw IOException("No list of contents")
                val names = Manifest.parse(NoteLock.open(key, realName, reader.read(realEntry))).lockNames()
                    ?: throw IOException("The list of contents names no pieces")
                val inners = HashMap<String, String>()
                for (inner in names.keys()) {
                    val stored = NoteLock.LOCKED_FOLDER + names.optString(inner)
                    if (stored == realName || stored !in prints) throw IOException("A named piece is not in the file")
                    if (inners.put(stored, inner) != null) throw IOException("A piece is named twice")
                }
                if (inners.size != prints.size - 1) throw IOException("A piece has no name")
                for ((name, print) in prints) {
                    if (stop()) throw StoppedException()
                    val e = reader.entry(name) ?: throw IOException("A piece is missing: $name")
                    val found = if (inners[name]?.startsWith("assets/") == true) {
                        val digest = MessageDigest.getInstance("SHA-256")
                        val opener = NoteLock.Opener(key, name, Printing(null, digest))
                        reader.copyTo(e, opener) { if (stop()) throw StoppedException() }
                        opener.close()
                        hex(digest.digest())
                    } else {
                        NoteFormat.sha256(NoteLock.open(key, name, reader.read(e)))
                    }
                    if (found != print) throw IOException("A piece did not come back the same: $name")
                }
            } finally {
                key.wipe()
            }
        }
    }

    // ---- The other way: "Unlock note" ----
    //
    // The same four steps as above, turned around: the plain file is built beside the note, opened
    // again as the app would and every piece compared with what was unscrambled, and only then
    // put in the note's place. These are their own copies, so locking is not changed by them.

    private const val UNLOCK_UNCHANGED = "The note could not be unlocked. Nothing was changed."

    /**
     * Takes the lock off the closed note [docId], which opens with [password]. [onPiece] and
     * [stop] are as in [lock]. A wrong password ends with [Result.Failed] and changes nothing.
     */
    suspend fun unlock(
        context: Context,
        tree: Uri,
        docId: String,
        parentDocId: String,
        password: String,
        onPiece: (done: Int, total: Int) -> Unit = { _, _ -> },
        stop: () -> Boolean = { false },
    ): Result = withContext(NoteIO.dispatcher) {
        unlockNow(context.applicationContext, tree, docId, parentDocId, password, onPiece, stop)
    }

    /** [unlock], on the note thread. */
    internal fun unlockNow(
        app: Context,
        tree: Uri,
        docId: String,
        parentDocId: String,
        password: String,
        onPiece: (done: Int, total: Int) -> Unit,
        stop: () -> Boolean,
    ): Result {
        val uri = NoteDocs.uri(tree, docId)
        val workDir = NoteIO.workDirFor(app, uri)
        if (password.isEmpty() || NoteIO.sessions.containsKey(workDir.path)) return Result.Failed(UNLOCK_UNCHANGED)
        // A working folder with a journal holds changes not yet in the file: never unlock over them.
        if (workDir.exists()) {
            if (Journal.read(workDir) != null) return Result.Failed(UNLOCK_UNCHANGED)
            workDir.deleteRecursively()
        }
        // Big pieces pass through here unscrambled; this area is emptied at every start of the app.
        val scratch = File(NoteIO.lockedRoot(app), "convert-${java.util.UUID.randomUUID().toString().take(8)}")
        val out = File(workDir, NoteSession.REPACK_FILE)
        var replacing = false
        try {
            val before = NoteDocs.stamp(app, uri) ?: throw IOException("The note file cannot be read")
            workDir.mkdirs()
            scratch.mkdirs()
            val prints = buildPlain(app, uri, out, scratch, password, onPiece, stop)
            if (!NoteDocs.isValidNote(out)) throw IOException("The unlocked file did not check out")
            verifyPlain(out, prints, stop)
            if (NoteDocs.stamp(app, uri) != before) throw IOException("The note file was changed meanwhile")
            if (stop()) throw StoppedException()

            // From here the plain file is the note. The mark makes the app finish the replace at
            // its next start if this one is cut off; it is the mark that needs no password.
            replacing = true
            Journal(uri, tree, docId, parentDocId, before, "", replacing = true, locked = true).write(workDir)
            NoteDocs.overwrite(app, uri, out)
            val after = NoteDocs.stamp(app, uri)
            if (after == null || (after.size >= 0 && after.size != out.length()) ||
                !NoteDocs.isValidNote(app, uri) || NoteSession.isLocked(app, uri)
            ) {
                throw IOException("The note file did not check out after writing")
            }
            workDir.deleteRecursively()
            return Result.Unlocked
        } catch (e: StoppedException) {
            workDir.deleteRecursively()
            return Result.Stopped
        } catch (e: Exception) {
            Log.e("SliverNotes", "A note could not be unlocked", e)
            if (replacing) {
                return Result.Failed("The note could not be unlocked yet. It will be finished when the note is opened again.")
            }
            workDir.deleteRecursively()
            return Result.Failed(UNLOCK_UNCHANGED)
        } finally {
            scratch.deleteRecursively()
        }
    }

    /**
     * Writes the plain file [out] from the locked note at [uri]: the mimetype, every scrambled
     * piece unscrambled under its own name, any other piece as it is, and last the real list of
     * contents, with the star as home last set it. Returns each piece's name with the fingerprint
     * of its plain bytes.
     */
    private fun buildPlain(
        app: Context,
        uri: Uri,
        out: File,
        scratch: File,
        password: String,
        onPiece: (Int, Int) -> Unit,
        stop: () -> Boolean,
    ): Map<String, String> {
        val prints = LinkedHashMap<String, String>()
        FileSource.open(app, uri).use { source ->
            val reader = ZipReader(source)
            val lockEntry = reader.entry(NoteLock.LOCK_ENTRY) ?: throw IOException("The note is not locked")
            val header = NoteLock.Header.parse(String(reader.read(lockEntry), Charsets.UTF_8))
            val key = NoteLock.unlock(header, password) ?: throw WrongPasswordException()
            try {
                val cover = Manifest.parse(reader.read(reader.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
                // The real list sits under one of two names: the one for random names, or the
                // one of a note locked before them.
                val realEntry = reader.entry(NoteFormat.LOCKED_LIST_ENTRY)
                    ?: reader.entry(NoteLock.LOCKED_FOLDER + NoteFormat.MANIFEST_ENTRY)
                    ?: throw IOException("No manifest")
                val realName = realEntry.name
                val manifest = Manifest.parse(NoteLock.open(key, realName, reader.read(realEntry)))
                if (manifest.locked) throw IOException("The list of contents is marked locked")
                // With random names: which piece each stored name stands for. The map itself
                // does not go into the plain note.
                val inners: HashMap<String, String>? = manifest.lockNames()?.let { names ->
                    val map = HashMap<String, String>()
                    for (inner in names.keys()) {
                        if (map.put(NoteLock.LOCKED_FOLDER + names.optString(inner), inner) != null) {
                            throw IOException("A piece is named twice")
                        }
                    }
                    map
                }
                manifest.setLockNames(null)
                // The star may have been changed from home, which only writes the readable list.
                if (manifest.starred != cover.starred) manifest.starred = cover.starred
                val manifestBytes = manifest.toBytes()
                val skip = setOf(NoteFormat.MIMETYPE_ENTRY, NoteLock.LOCK_ENTRY, NoteFormat.MANIFEST_ENTRY, realName)
                // A scrambled piece the list of contents does not name stands for nothing.
                val pieces = reader.entries.filter {
                    it.name !in skip && (inners == null || !it.name.startsWith(NoteLock.LOCKED_FOLDER) || it.name in inners)
                }
                val total = pieces.size + 1
                var done = 0
                onPiece(0, total)
                FileOutputStream(out).use { fos ->
                    val bos = BufferedOutputStream(fos, 64 * 1024)
                    val zw = ZipWriter(bos)
                    zw.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
                    for (e in pieces) {
                        if (stop()) throw StoppedException()
                        val scrambled = e.name.startsWith(NoteLock.LOCKED_FOLDER)
                        val name = when {
                            !scrambled -> e.name
                            inners != null -> inners.getValue(e.name)
                            else -> e.name.removePrefix(NoteLock.LOCKED_FOLDER)
                        }
                        if (name in skip || prints.containsKey(name)) throw IOException("A piece is in the note twice: $name")
                        if (inners != null && scrambled && (name.startsWith(NoteLock.LOCKED_FOLDER) || !ZipReader.isSafeName(name))) {
                            throw IOException("A piece's own name cannot be used")
                        }
                        if (!scrambled) {
                            // A piece that was never scrambled is kept as it is.
                            prints[name] = NoteFormat.sha256(reader.read(e))
                            reader.copyRaw(e, zw)
                        } else if (name.startsWith("assets/")) {
                            // A picture, a PDF, a recording, a font: in slices, never whole in memory.
                            val plain = File(scratch, "plain.bin")
                            try {
                                val digest = MessageDigest.getInstance("SHA-256")
                                FileOutputStream(plain).use { p ->
                                    val buffered = BufferedOutputStream(p, 256 * 1024)
                                    val opener = NoteLock.Opener(key, e.name, Printing(buffered, digest))
                                    reader.copyTo(e, opener) { if (stop()) throw StoppedException() }
                                    opener.close()
                                    buffered.flush()
                                }
                                prints[name] = hex(digest.digest())
                                zw.addStoredFile(name, plain)
                            } finally {
                                plain.delete()
                            }
                        } else {
                            val bytes = NoteLock.open(key, e.name, reader.read(e))
                            prints[name] = NoteFormat.sha256(bytes)
                            // Pages and lists are packed small, as a save packs them; pictures of
                            // pages are stored.
                            if (name.endsWith(".pb") || name.endsWith(".json")) zw.addDeflated(name, bytes) else zw.addStored(name, bytes)
                        }
                        done++
                        onPiece(done, total)
                    }
                    prints[NoteFormat.MANIFEST_ENTRY] = NoteFormat.sha256(manifestBytes)
                    zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifestBytes)
                    zw.finish()
                    bos.flush()
                    fos.fd.sync()
                    onPiece(total, total)
                }
            } finally {
                key.wipe()
            }
        }
        return prints
    }

    /**
     * Opens the plain file [file] as the app would and compares every piece in it with the
     * fingerprint in [prints]. Throws unless all of it matches, nothing else is in the file, and
     * nothing of the lock is left.
     */
    private fun verifyPlain(file: File, prints: Map<String, String>, stop: () -> Boolean) {
        FileSource.open(file).use { source ->
            val reader = ZipReader(source)
            if (reader.entry(NoteLock.LOCK_ENTRY) != null) throw IOException("The lock piece is still there")
            val manifest = Manifest.parse(reader.read(reader.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
            if (manifest.locked) throw IOException("The list of contents is marked locked")
            for (e in reader.entries) {
                if (e.name.startsWith(NoteLock.LOCKED_FOLDER)) throw IOException("A scrambled piece is still there: ${e.name}")
                if (e.name != NoteFormat.MIMETYPE_ENTRY && e.name !in prints) throw IOException("An unknown piece: ${e.name}")
            }
            if (reader.entries.size != prints.size + 1) throw IOException("The piece count is off")
            for ((name, print) in prints) {
                if (stop()) throw StoppedException()
                val e = reader.entry(name) ?: throw IOException("A piece is missing: $name")
                val found = if (name.startsWith("assets/")) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    reader.copyTo(e, Printing(null, digest)) { if (stop()) throw StoppedException() }
                    hex(digest.digest())
                } else {
                    NoteFormat.sha256(reader.read(e))
                }
                if (found != print) throw IOException("A piece did not come back the same: $name")
            }
        }
    }

    /** Takes the fingerprint of what is written through it; [target] may be left out. */
    private class Printing(private val target: OutputStream?, private val digest: MessageDigest) : OutputStream() {
        override fun write(b: Int) {
            digest.update(b.toByte())
            target?.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            digest.update(b, off, len)
            target?.write(b, off, len)
        }

        override fun flush() {
            target?.flush()
        }
    }

    private fun hex(b: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(b.size * 2)
        for (v in b) out.append(digits[(v.toInt() ushr 4) and 0xF]).append(digits[v.toInt() and 0xF])
        return out.toString()
    }
}
