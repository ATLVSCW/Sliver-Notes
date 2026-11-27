package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A zip entry is damaged or breaks the rules in Appendix B section 2. */
class ZipDamagedException(message: String) : IOException(message)

/** Reads any part of a file without reading the rest (Appendix B section 7, opening step 6). */
class FileSource private constructor(
    private val channel: FileChannel,
    private val closer: Closeable,
) : Closeable {
    val size: Long = channel.size()

    fun readFully(pos: Long, buf: ByteArray, off: Int = 0, len: Int = buf.size - off) {
        val bb = ByteBuffer.wrap(buf, off, len)
        var p = pos
        while (bb.hasRemaining()) {
            val n = channel.read(bb, p)
            if (n < 0) throw EOFException()
            p += n
        }
    }

    override fun close() = closer.close()

    companion object {
        fun open(file: File): FileSource {
            val stream = FileInputStream(file)
            return FileSource(stream.channel, stream)
        }

        fun open(context: Context, uri: Uri): FileSource {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Cannot open $uri")
            val stream = FileInputStream(pfd.fileDescriptor)
            return try {
                FileSource(stream.channel) {
                    stream.close()
                    pfd.close()
                }
            } catch (e: IOException) {
                stream.close()
                pfd.close()
                throw e
            }
        }
    }
}

/** One entry from the zip's central directory (its table of contents). */
class ZipEntryInfo(
    val name: String,
    val flags: Int,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val localOffset: Long,
)

/**
 * Reads a .sliver zip from its central directory, so opening a note never unzips the whole file
 * (Appendix B sections 2 and 7). Accepts Zip64. Entries with names that break section 2 rule 7 are
 * left out.
 */
class ZipReader(private val source: FileSource) {
    /** Entries in archive order. */
    val entries: List<ZipEntryInfo>
    private val byName: Map<String, ZipEntryInfo>

    init {
        val list = readCentralDirectory()
        entries = list
        byName = list.associateBy { it.name }
    }

    fun entry(name: String): ZipEntryInfo? = byName[name]

    /** The entry's bytes, unpacked and CRC checked (section 8, integrity check 1). */
    fun read(entry: ZipEntryInfo): ByteArray {
        if (entry.flags and 1 != 0) throw ZipDamagedException("Encrypted entry ${entry.name}")
        if (entry.size > Int.MAX_VALUE || entry.compressedSize > Int.MAX_VALUE) {
            throw ZipDamagedException("Entry too large to read at once: ${entry.name}")
        }
        val raw = ByteArray(entry.compressedSize.toInt())
        source.readFully(dataOffset(entry), raw)
        val data = when (entry.method) {
            STORED -> raw
            DEFLATED -> {
                val out = ByteArray(entry.size.toInt())
                val inflater = Inflater(true)
                try {
                    inflater.setInput(raw)
                    var n = 0
                    while (n < out.size) {
                        val got = inflater.inflate(out, n, out.size - n)
                        if (got == 0 && (inflater.finished() || inflater.needsInput())) break
                        n += got
                    }
                    if (n != out.size) throw ZipDamagedException("Short entry ${entry.name}")
                } finally {
                    inflater.end()
                }
                out
            }
            else -> throw ZipDamagedException("Unsupported method in ${entry.name}")
        }
        val crc = CRC32().apply { update(data) }.value
        if (crc != entry.crc) throw ZipDamagedException("CRC mismatch in ${entry.name}")
        return data
    }

    /**
     * Copies the entry's stored bytes as they are, with no unpacking (section 7, repack step 3).
     * [asName] stores it under another name, for example a page kept for a backup.
     */
    fun copyRaw(entry: ZipEntryInfo, writer: ZipWriter, asName: String = entry.name) {
        val start = dataOffset(entry)
        writer.addRaw(entry, asName) { out ->
            val buf = ByteArray(COPY_BUFFER)
            var pos = start
            var left = entry.compressedSize
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                source.readFully(pos, buf, 0, n)
                out.write(buf, 0, n)
                pos += n
                left -= n
            }
        }
    }

    /**
     * Writes the entry's unpacked bytes to [out] a piece at a time, with the CRC checked at the
     * end, so a big asset (a PDF book) never has to fit in memory. [onChunk] is called after each
     * piece, so the caller can stop.
     */
    fun copyTo(entry: ZipEntryInfo, out: OutputStream, onChunk: () -> Unit = {}) {
        if (entry.flags and 1 != 0) throw ZipDamagedException("Encrypted entry ${entry.name}")
        val crc = CRC32()
        val buf = ByteArray(COPY_BUFFER)
        var pos = dataOffset(entry)
        var left = entry.compressedSize
        when (entry.method) {
            STORED -> while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                source.readFully(pos, buf, 0, n)
                crc.update(buf, 0, n)
                out.write(buf, 0, n)
                pos += n
                left -= n
                onChunk()
            }
            DEFLATED -> {
                val inflater = Inflater(true)
                val plain = ByteArray(COPY_BUFFER)
                var written = 0L
                try {
                    while (!inflater.finished()) {
                        if (inflater.needsInput()) {
                            if (left <= 0) break
                            val n = minOf(left, buf.size.toLong()).toInt()
                            source.readFully(pos, buf, 0, n)
                            pos += n
                            left -= n
                            inflater.setInput(buf, 0, n)
                        }
                        val got = inflater.inflate(plain)
                        if (got > 0) {
                            crc.update(plain, 0, got)
                            out.write(plain, 0, got)
                            written += got
                            onChunk()
                        } else if (inflater.needsDictionary()) {
                            break
                        }
                    }
                } finally {
                    inflater.end()
                }
                if (written != entry.size) throw ZipDamagedException("Short entry ${entry.name}")
            }
            else -> throw ZipDamagedException("Unsupported method in ${entry.name}")
        }
        if (crc.value != entry.crc) throw ZipDamagedException("CRC mismatch in ${entry.name}")
    }

    private val dataOffsets = HashMap<String, Long>()

    private fun dataOffset(entry: ZipEntryInfo): Long = dataOffsets.getOrPut(entry.name) {
        val head = ByteArray(30)
        source.readFully(entry.localOffset, head)
        if (u32(head, 0) != LOCAL_SIG) throw ZipDamagedException("Bad local header ${entry.name}")
        entry.localOffset + 30 + u16(head, 26) + u16(head, 28)
    }

    private fun readCentralDirectory(): List<ZipEntryInfo> {
        val size = source.size
        if (size < 22) throw ZipDamagedException("Too small to be a zip")
        val tailLen = minOf(size, 22L + 65535L).toInt()
        val tail = ByteArray(tailLen)
        val tailStart = size - tailLen
        source.readFully(tailStart, tail)
        var at = -1
        for (i in tailLen - 22 downTo 0) {
            if (u32(tail, i) == EOCD_SIG) { at = i; break }
        }
        if (at < 0) throw ZipDamagedException("No end of central directory")

        var count = u16(tail, at + 10).toLong()
        var cdSize = u32(tail, at + 12)
        var cdOffset = u32(tail, at + 16)
        if (count == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            val locatorPos = tailStart + at - 20
            if (locatorPos < 0) throw ZipDamagedException("Missing Zip64 locator")
            val locator = ByteArray(20)
            source.readFully(locatorPos, locator)
            if (u32(locator, 0) != Z64_LOCATOR_SIG) throw ZipDamagedException("Bad Zip64 locator")
            val z64Pos = u64(locator, 8)
            val z64 = ByteArray(56)
            source.readFully(z64Pos, z64)
            if (u32(z64, 0) != Z64_EOCD_SIG) throw ZipDamagedException("Bad Zip64 record")
            count = u64(z64, 32)
            cdSize = u64(z64, 40)
            cdOffset = u64(z64, 48)
        }
        if (cdSize > Int.MAX_VALUE || cdOffset + cdSize > size) {
            throw ZipDamagedException("Central directory out of range")
        }
        val cd = ByteArray(cdSize.toInt())
        source.readFully(cdOffset, cd)

        val result = ArrayList<ZipEntryInfo>()
        var p = 0
        for (i in 0 until count) {
            if (p + 46 > cd.size || u32(cd, p) != CENTRAL_SIG) {
                throw ZipDamagedException("Bad central directory")
            }
            val flags = u16(cd, p + 8)
            val method = u16(cd, p + 10)
            val crc = u32(cd, p + 16)
            var csize = u32(cd, p + 20)
            var usize = u32(cd, p + 24)
            val nameLen = u16(cd, p + 28)
            val extraLen = u16(cd, p + 30)
            val commentLen = u16(cd, p + 32)
            var offset = u32(cd, p + 42)
            val nameStart = p + 46
            val extraStart = nameStart + nameLen
            if (extraStart + extraLen + commentLen > cd.size) {
                throw ZipDamagedException("Bad central directory")
            }
            val name = String(cd, nameStart, nameLen, Charsets.UTF_8)

            // Zip64 extra field: only the values that are maxed out, in this order.
            var e = extraStart
            while (e + 4 <= extraStart + extraLen) {
                val id = u16(cd, e)
                val len = u16(cd, e + 2)
                if (id == 1) {
                    var f = e + 4
                    if (usize == 0xFFFFFFFFL) { usize = u64(cd, f); f += 8 }
                    if (csize == 0xFFFFFFFFL) { csize = u64(cd, f); f += 8 }
                    if (offset == 0xFFFFFFFFL) { offset = u64(cd, f) }
                }
                e += 4 + len
            }
            p = extraStart + extraLen + commentLen

            if (isSafeName(name)) {
                result += ZipEntryInfo(name, flags, method, crc, csize, usize, offset)
            }
        }
        return result
    }

    companion object {
        /** Section 2 rule 7: UTF-8, forward slashes, no leading slash, no .. segments. */
        fun isSafeName(name: String): Boolean {
            if (name.isEmpty() || name.startsWith("/") || name.contains('\\')) return false
            if (name.contains('\u0000')) return false
            if (name.length >= 2 && name[1] == ':') return false
            return name.split('/').none { it == ".." }
        }
    }
}

/**
 * Writes a .sliver zip (Appendix B section 2): stored or deflate only, fixed 1980-01-01 entry
 * times, no zip comment, and no extra fields except Zip64 when an entry or the archive needs it.
 */
class ZipWriter(out: OutputStream, startOffset: Long = 0L) {
    /**
     * [startOffset] is where [out] starts writing in the archive: 0 for a new file, or the old
     * file's size when new entries are added at its end (see [keep]).
     */
    private val counter = CountingStream(out, startOffset)

    /** Where the next byte goes: the archive's size so far. */
    val offset: Long get() = counter.count

    /**
     * Lists an entry that is already in the file being added to, exactly where it is: nothing is
     * written for it now, and the new central directory points at its old place. This is what
     * lets a big note be saved by writing only what changed.
     */
    fun keep(entry: ZipEntryInfo) {
        central += Central(
            entry.name.toByteArray(Charsets.UTF_8),
            entry.flags,
            entry.method,
            entry.crc,
            entry.compressedSize,
            entry.size,
            entry.localOffset,
        )
    }

    private class Central(
        val name: ByteArray,
        val flags: Int,
        val method: Int,
        val crc: Long,
        val compressedSize: Long,
        val size: Long,
        val offset: Long,
    )

    private val central = ArrayList<Central>()

    fun addStored(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        writeEntry(name, UTF8_FLAG, STORED, crc, data.size.toLong(), data.size.toLong()) {
            it.write(data)
        }
    }

    /**
     * Adds [file] stored (not compressed), read a piece at a time, so a big asset such as a PDF
     * book never has to fit in memory (Appendix B section 2: PDFs are stored). [onChunk] is called
     * after each piece.
     */
    fun addStoredFile(name: String, file: File, onChunk: () -> Unit = {}) {
        val size = file.length()
        val crc = CRC32()
        val buf = ByteArray(COPY_BUFFER)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
                onChunk()
            }
        }
        writeEntry(name, UTF8_FLAG, STORED, crc.value, size, size) { out ->
            FileInputStream(file).use { input ->
                var left = size
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n)
                    left -= n
                    onChunk()
                }
            }
        }
    }

    fun addDeflated(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val packed = try {
            deflater.setInput(data)
            deflater.finish()
            val buf = java.io.ByteArrayOutputStream(maxOf(64, data.size / 2))
            val chunk = ByteArray(COPY_BUFFER)
            while (!deflater.finished()) {
                val n = deflater.deflate(chunk)
                buf.write(chunk, 0, n)
            }
            buf.toByteArray()
        } finally {
            deflater.end()
        }
        writeEntry(name, UTF8_FLAG, DEFLATED, crc, packed.size.toLong(), data.size.toLong()) {
            it.write(packed)
        }
    }

    /** Adds an entry from another archive with its compressed bytes copied as they are. */
    fun addRaw(entry: ZipEntryInfo, name: String = entry.name, copy: (OutputStream) -> Unit) {
        writeEntry(
            name,
            entry.flags and (UTF8_FLAG or 0x0006),
            entry.method,
            entry.crc,
            entry.compressedSize,
            entry.size,
            copy,
        )
    }

    private fun writeEntry(
        name: String,
        flags: Int,
        method: Int,
        crc: Long,
        compressedSize: Long,
        size: Long,
        data: (OutputStream) -> Unit,
    ) {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val offset = counter.count
        val zip64 = compressedSize >= MAX32 || size >= MAX32
        val head = Bytes()
        head.u32(LOCAL_SIG)
        head.u16(if (zip64) 45 else 20)
        head.u16(flags)
        head.u16(method)
        head.u16(DOS_TIME)
        head.u16(DOS_DATE)
        head.u32(crc)
        head.u32(if (zip64) MAX32 else compressedSize)
        head.u32(if (zip64) MAX32 else size)
        head.u16(nameBytes.size)
        head.u16(if (zip64) 20 else 0)
        head.bytes(nameBytes)
        if (zip64) {
            head.u16(1)
            head.u16(16)
            head.u64(size)
            head.u64(compressedSize)
        }
        counter.write(head.toByteArray())
        val before = counter.count
        data(counter)
        if (counter.count - before != compressedSize) {
            throw IOException("Entry $name wrote the wrong number of bytes")
        }
        central += Central(nameBytes, flags, method, crc, compressedSize, size, offset)
    }

    /** Writes the central directory and end records. Call once, after the last entry. */
    fun finish() {
        val cdStart = counter.count
        for (c in central) {
            val bigU = c.size >= MAX32
            val bigC = c.compressedSize >= MAX32
            val bigO = c.offset >= MAX32
            val extraLen = (if (bigU) 8 else 0) + (if (bigC) 8 else 0) + (if (bigO) 8 else 0)
            val needs64 = extraLen > 0
            val b = Bytes()
            b.u32(CENTRAL_SIG)
            b.u16(if (needs64) 45 else 20)
            b.u16(if (needs64) 45 else 20)
            b.u16(c.flags)
            b.u16(c.method)
            b.u16(DOS_TIME)
            b.u16(DOS_DATE)
            b.u32(c.crc)
            b.u32(if (bigC) MAX32 else c.compressedSize)
            b.u32(if (bigU) MAX32 else c.size)
            b.u16(c.name.size)
            b.u16(if (needs64) extraLen + 4 else 0)
            b.u16(0)
            b.u16(0)
            b.u16(0)
            b.u32(0)
            b.u32(if (bigO) MAX32 else c.offset)
            b.bytes(c.name)
            if (needs64) {
                b.u16(1)
                b.u16(extraLen)
                if (bigU) b.u64(c.size)
                if (bigC) b.u64(c.compressedSize)
                if (bigO) b.u64(c.offset)
            }
            counter.write(b.toByteArray())
        }
        val cdSize = counter.count - cdStart
        val count = central.size.toLong()
        val b = Bytes()
        if (count >= 0xFFFF || cdStart >= MAX32 || cdSize >= MAX32) {
            val z64Pos = counter.count
            b.u32(Z64_EOCD_SIG)
            b.u64(44)
            b.u16(45)
            b.u16(45)
            b.u32(0)
            b.u32(0)
            b.u64(count)
            b.u64(count)
            b.u64(cdSize)
            b.u64(cdStart)
            b.u32(Z64_LOCATOR_SIG)
            b.u32(0)
            b.u64(z64Pos)
            b.u32(1)
            b.u32(EOCD_SIG)
            b.u16(0)
            b.u16(0)
            b.u16(0xFFFF)
            b.u16(0xFFFF)
            b.u32(MAX32)
            b.u32(MAX32)
            b.u16(0)
        } else {
            b.u32(EOCD_SIG)
            b.u16(0)
            b.u16(0)
            b.u16(count.toInt())
            b.u16(count.toInt())
            b.u32(cdSize)
            b.u32(cdStart)
            b.u16(0)
        }
        counter.write(b.toByteArray())
        counter.flush()
    }

    private class CountingStream(private val out: OutputStream, start: Long = 0L) : OutputStream() {
        var count = start
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }

        override fun flush() = out.flush()

        override fun close() = out.close()
    }

    private class Bytes {
        private val buf = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { buf.write(v and 0xFF); buf.write((v ushr 8) and 0xFF) }
        fun u32(v: Long) { for (i in 0 until 4) buf.write(((v ushr (8 * i)) and 0xFF).toInt()) }
        fun u64(v: Long) { for (i in 0 until 8) buf.write(((v ushr (8 * i)) and 0xFF).toInt()) }
        fun bytes(b: ByteArray) = buf.write(b)
        fun toByteArray(): ByteArray = buf.toByteArray()
    }
}

const val STORED = 0
const val DEFLATED = 8
private const val UTF8_FLAG = 0x0800
private const val MAX32 = 0xFFFFFFFFL
private const val COPY_BUFFER = 64 * 1024

/** 1980-01-01 00:00 for every entry (section 2 rule 8). */
private const val DOS_TIME = 0
private const val DOS_DATE = 0x0021 // year 0 (1980), month 1, day 1

private const val LOCAL_SIG = 0x04034b50L
private const val CENTRAL_SIG = 0x02014b50L
private const val EOCD_SIG = 0x06054b50L
private const val Z64_EOCD_SIG = 0x06064b50L
private const val Z64_LOCATOR_SIG = 0x07064b50L

private fun u16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

private fun u32(b: ByteArray, i: Int): Long =
    (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

private fun u64(b: ByteArray, i: Int): Long = u32(b, i) or (u32(b, i + 4) shl 32)
