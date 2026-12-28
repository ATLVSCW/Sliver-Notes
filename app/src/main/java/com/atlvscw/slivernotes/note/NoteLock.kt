package com.atlvscw.slivernotes.note

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A locked piece that does not open: a wrong key, a changed byte, a piece put in another's place. */
class NoteLockException(message: String) : IOException(message)

/**
 * The scrambler for a locked note (item 735). It only turns bytes into scrambled bytes and back;
 * it reads and writes no note, and nothing else in the app is changed by it.
 *
 * How it works:
 * 1. Each locked note has its own random 256 bit key, made when the note is locked.
 * 2. The password, exactly as typed, is mixed with a random salt many times over, and the result
 *    scrambles the note's key. That scrambled key, the salt and the count are the note's [Header],
 *    kept readable in the file. A wrong password does not open the key, so it is known at once.
 *    Changing the password scrambles the same key again; no piece of the note is touched.
 * 3. A small piece (a page, the list of contents, a thumbnail) is packed small when that helps,
 *    then scrambled whole: [seal] and [open].
 * 4. A big piece (a PDF, a recording) is scrambled in slices, so it never has to fit in memory:
 *    [sealTo] and [Opener] or [openTo].
 * 5. Every piece is checked with its own name, and every slice with its number and whether it is
 *    the last, so a piece cannot be changed, cut short, or swapped for another.
 */
object NoteLock {
    /** The readable piece that holds the [Header], right after the mimetype. */
    const val LOCK_ENTRY = "lock.json"

    /** Every scrambled piece sits under this folder name inside the note's file. */
    const val LOCKED_FOLDER = "locked/"

    const val VERSION = 1

    /** How the password is mixed, by name, so a later way can be told apart. */
    const val KDF_NAME = "PBKDF2-HMAC-SHA256-hex"

    /** The fewest and the most mixing rounds a header may ask for. */
    const val MIN_ROUNDS = 100_000
    const val MAX_ROUNDS = 50_000_000

    /** The plain bytes in one slice of a big piece. */
    const val SLICE = 1 shl 20

    private const val KEY_BYTES = 32
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val ID_BYTES = 16

    private val MAGIC = byteArrayOf('S'.code.toByte(), 'L'.code.toByte(), 'K'.code.toByte(), 1)
    private const val KIND_WHOLE: Byte = 1
    private const val KIND_SLICED: Byte = 2
    private const val WHOLE_HEAD = 4 + 1 + 1 + NONCE_BYTES
    private const val SLICED_HEAD = 4 + 1 + ID_BYTES
    private const val SLICE_RECORD = NONCE_BYTES + SLICE + TAG_BYTES

    private val random = SecureRandom()

    /** A note's key, held in memory only while the note is open. [wipe] it when the note closes. */
    class Key internal constructor(internal val bytes: ByteArray) {
        fun wipe() = bytes.fill(0)
    }

    /** What the readable lock piece holds. None of it is secret. */
    class Header(
        val version: Int,
        val kdf: String,
        val rounds: Int,
        val salt: ByteArray,
        val nonce: ByteArray,
        val wrapped: ByteArray,
    ) {
        fun toJson(): String = JSONObject()
            .put("version", version)
            .put("kdf", kdf)
            .put("rounds", rounds)
            .put("salt", hex(salt))
            .put("nonce", hex(nonce))
            .put("key", hex(wrapped))
            .toString()

        companion object {
            fun parse(text: String): Header {
                try {
                    val o = JSONObject(text)
                    val header = Header(
                        o.getInt("version"),
                        o.getString("kdf"),
                        o.getInt("rounds"),
                        unhex(o.getString("salt")),
                        unhex(o.getString("nonce")),
                        unhex(o.getString("key")),
                    )
                    if (header.version != VERSION || header.kdf != KDF_NAME) {
                        throw NoteLockException("This lock needs a newer version")
                    }
                    if (header.rounds < MIN_ROUNDS || header.rounds > MAX_ROUNDS ||
                        header.salt.size != SALT_BYTES || header.nonce.size != NONCE_BYTES ||
                        header.wrapped.size != KEY_BYTES + TAG_BYTES
                    ) {
                        throw NoteLockException("Damaged lock")
                    }
                    return header
                } catch (e: NoteLockException) {
                    throw e
                } catch (e: Exception) {
                    throw NoteLockException("Damaged lock")
                }
            }
        }
    }

    /**
     * The count of mixing rounds that takes about [targetMs] on this device, never under
     * [MIN_ROUNDS]. Run once when a note is locked or its password is changed, off the main thread.
     */
    fun tuneRounds(targetMs: Long = 500L): Int {
        val probe = 50_000
        val salt = ByteArray(SALT_BYTES)
        stretch("probe", salt, probe).fill(0)
        val start = System.nanoTime()
        stretch("probe", salt, probe).fill(0)
        val ns = (System.nanoTime() - start).coerceAtLeast(1L)
        val rounds = probe.toDouble() * targetMs * 1_000_000.0 / ns
        return rounds.coerceIn(MIN_ROUNDS.toDouble(), MAX_ROUNDS.toDouble()).toInt()
    }

    /** A new key for a note being locked, and the header that keeps it under [password]. */
    fun newLock(password: String, rounds: Int): Pair<Header, Key> {
        val key = Key(fresh(KEY_BYTES))
        return wrap(key, password, rounds) to key
    }

    /** The same key kept under a new password ("Change password"). No piece of the note changes. */
    fun wrap(key: Key, password: String, rounds: Int): Header {
        val count = rounds.coerceIn(MIN_ROUNDS, MAX_ROUNDS)
        val salt = fresh(SALT_BYTES)
        val nonce = fresh(NONCE_BYTES)
        val kek = stretch(password, salt, count)
        try {
            val wrapped = gcm(Cipher.ENCRYPT_MODE, kek, nonce, headerCheck(count, salt)).doFinal(key.bytes)
            return Header(VERSION, KDF_NAME, count, salt, nonce, wrapped)
        } finally {
            kek.fill(0)
        }
    }

    /** The note's key, or null when [password] is not the one it was locked with. */
    fun unlock(header: Header, password: String): Key? {
        val kek = stretch(password, header.salt, header.rounds)
        return try {
            Key(gcm(Cipher.DECRYPT_MODE, kek, header.nonce, headerCheck(header.rounds, header.salt)).doFinal(header.wrapped))
        } catch (e: GeneralSecurityException) {
            null
        } finally {
            kek.fill(0)
        }
    }

    // ---- A small piece, whole ----

    /** [plain] scrambled for the piece called [name]. Packed small first when that makes it smaller. */
    fun seal(key: Key, name: String, plain: ByteArray): ByteArray {
        val small = deflate(plain)
        val packed = small.size < plain.size
        val body = if (packed) small else plain
        val nonce = fresh(NONCE_BYTES)
        val out = ByteArrayOutputStream(WHOLE_HEAD + body.size + TAG_BYTES)
        out.write(MAGIC)
        out.write(KIND_WHOLE.toInt())
        out.write(if (packed) 1 else 0)
        out.write(nonce)
        out.write(gcm(Cipher.ENCRYPT_MODE, key.bytes, nonce, wholeCheck(name, packed)).doFinal(body))
        return out.toByteArray()
    }

    /** The plain bytes of a piece made by [seal]. Throws [NoteLockException] if anything is off. */
    fun open(key: Key, name: String, blob: ByteArray): ByteArray {
        if (blob.size < WHOLE_HEAD + TAG_BYTES || !startsWithMagic(blob) || blob[4] != KIND_WHOLE) {
            throw NoteLockException("Not a locked piece: $name")
        }
        val packedMark = blob[5].toInt()
        if (packedMark != 0 && packedMark != 1) throw NoteLockException("Damaged piece: $name")
        val packed = packedMark == 1
        val nonce = blob.copyOfRange(6, WHOLE_HEAD)
        val body = try {
            gcm(Cipher.DECRYPT_MODE, key.bytes, nonce, wholeCheck(name, packed))
                .doFinal(blob, WHOLE_HEAD, blob.size - WHOLE_HEAD)
        } catch (e: GeneralSecurityException) {
            throw NoteLockException("Damaged piece: $name")
        }
        return if (packed) inflate(body, name) else body
    }

    // ---- A big piece, in slices ----

    /** How many bytes [sealTo] writes for [plainSize] plain bytes. */
    fun sealedSize(plainSize: Long): Long {
        val slices = if (plainSize == 0L) 1L else (plainSize + SLICE - 1) / SLICE
        return SLICED_HEAD + slices * (NONCE_BYTES + TAG_BYTES) + plainSize
    }

    /**
     * Scrambles everything read from [input] into [out] a slice at a time, for the piece called
     * [name]. [onChunk] is called after each slice, so the caller can stop or count. Neither
     * stream is closed.
     */
    fun sealTo(key: Key, name: String, input: InputStream, out: OutputStream, onChunk: () -> Unit = {}) {
        val id = fresh(ID_BYTES)
        out.write(MAGIC)
        out.write(KIND_SLICED.toInt())
        out.write(id)
        var cur = ByteArray(SLICE)
        var next = ByteArray(SLICE)
        var curLen = fill(input, cur)
        var index = 0L
        while (true) {
            val nextLen = if (curLen == SLICE) fill(input, next) else 0
            val last = nextLen == 0
            val nonce = fresh(NONCE_BYTES)
            out.write(nonce)
            out.write(gcm(Cipher.ENCRYPT_MODE, key.bytes, nonce, sliceCheck(name, id, index, last)).doFinal(cur, 0, curLen))
            onChunk()
            if (last) break
            val swap = cur
            cur = next
            next = swap
            curLen = nextLen
            index++
        }
    }

    /**
     * Takes the scrambled bytes of a piece made by [sealTo] as they are written to it, and writes
     * the plain bytes to [target]. Each slice is checked before any of it is passed on. [close]
     * does the last slice and throws [NoteLockException] if the piece was cut short, so a caller
     * that gets a throw from [write] or [close] must throw away what [target] was given.
     * [target] is not closed.
     */
    class Opener(
        private val key: Key,
        private val name: String,
        private val target: OutputStream,
        private val onChunk: () -> Unit = {},
    ) : OutputStream() {
        private val head = ByteArray(SLICED_HEAD)
        private var headLen = 0
        private var id: ByteArray? = null
        private val record = ByteArray(SLICE_RECORD)
        private var recordLen = 0
        private var index = 0L
        private var done = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (done) throw NoteLockException("Damaged piece: $name")
            var pos = off
            var left = len
            while (left > 0) {
                if (id == null) {
                    val n = minOf(left, SLICED_HEAD - headLen)
                    System.arraycopy(b, pos, head, headLen, n)
                    headLen += n
                    pos += n
                    left -= n
                    if (headLen == SLICED_HEAD) {
                        if (!startsWithMagic(head) || head[4] != KIND_SLICED) {
                            throw NoteLockException("Not a locked piece: $name")
                        }
                        id = head.copyOfRange(5, SLICED_HEAD)
                    }
                    continue
                }
                // A full record is only opened once a byte comes after it: then it is not the last.
                if (recordLen == SLICE_RECORD) slice(last = false)
                val n = minOf(left, SLICE_RECORD - recordLen)
                System.arraycopy(b, pos, record, recordLen, n)
                recordLen += n
                pos += n
                left -= n
            }
        }

        override fun close() {
            if (done) return
            done = true
            if (id == null) throw NoteLockException("Not a locked piece: $name")
            slice(last = true)
            target.flush()
        }

        private fun slice(last: Boolean) {
            if (recordLen < NONCE_BYTES + TAG_BYTES) throw NoteLockException("Damaged piece: $name")
            val nonce = record.copyOfRange(0, NONCE_BYTES)
            val plain = try {
                gcm(Cipher.DECRYPT_MODE, key.bytes, nonce, sliceCheck(name, id!!, index, last))
                    .doFinal(record, NONCE_BYTES, recordLen - NONCE_BYTES)
            } catch (e: GeneralSecurityException) {
                done = true
                throw NoteLockException("Damaged piece: $name")
            }
            target.write(plain)
            recordLen = 0
            index++
            onChunk()
        }
    }

    /** Reads a piece made by [sealTo] from [input] and writes its plain bytes to [out]. */
    fun openTo(key: Key, name: String, input: InputStream, out: OutputStream, onChunk: () -> Unit = {}) {
        val opener = Opener(key, name, out, onChunk)
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            opener.write(buf, 0, n)
        }
        opener.close()
    }

    // ---- The parts ----

    /**
     * The password mixed with the salt. The password goes in as the hex of its UTF-8 bytes, which
     * is plain letters and digits, so any letter, symbol or emoji gives the same result on every
     * device and Android version.
     */
    private fun stretch(password: String, salt: ByteArray, rounds: Int): ByteArray {
        val chars = hex(password.toByteArray(Charsets.UTF_8)).toCharArray()
        val spec = PBEKeySpec(chars, salt, rounds, KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('0')
        }
    }

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, check: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        cipher.updateAAD(check)
        return cipher
    }

    private fun headerCheck(rounds: Int, salt: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("sliver-lock/key/$VERSION/$KDF_NAME/$rounds/".toByteArray(Charsets.UTF_8))
        out.write(salt)
        return out.toByteArray()
    }

    private fun wholeCheck(name: String, packed: Boolean): ByteArray =
        "sliver-lock/whole/${if (packed) 1 else 0}/$name".toByteArray(Charsets.UTF_8)

    private fun sliceCheck(name: String, id: ByteArray, index: Long, last: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("sliver-lock/slice/$index/${if (last) 1 else 0}/".toByteArray(Charsets.UTF_8))
        out.write(id)
        out.write(name.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun fresh(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    private fun startsWithMagic(b: ByteArray): Boolean =
        b.size >= MAGIC.size && MAGIC.indices.all { b[it] == MAGIC[it] }

    /** Reads until [buf] is full or the input ends; the count read. */
    private fun fill(input: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val got = input.read(buf, n, buf.size - n)
            if (got < 0) break
            n += got
        }
        return n
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val buf = ByteArray(1 shl 14)
            while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun inflate(data: ByteArray, name: String): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(data.size * 3 + 64)
            val buf = ByteArray(1 shl 14)
            while (!inflater.finished()) {
                val got = inflater.inflate(buf)
                if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw NoteLockException("Damaged piece: $name")
                }
                out.write(buf, 0, got)
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw NoteLockException("Damaged piece: $name")
        } finally {
            inflater.end()
        }
    }

    private fun hex(b: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(b.size * 2)
        for (v in b) {
            out.append(digits[(v.toInt() ushr 4) and 0xF]).append(digits[v.toInt() and 0xF])
        }
        return out.toString()
    }

    private fun unhex(s: String): ByteArray {
        if (s.length % 2 != 0) throw NoteLockException("Damaged lock")
        return ByteArray(s.length / 2) {
            val hi = Character.digit(s[it * 2], 16)
            val lo = Character.digit(s[it * 2 + 1], 16)
            if (hi < 0 || lo < 0) throw NoteLockException("Damaged lock")
            ((hi shl 4) or lo).toByte()
        }
    }
}
