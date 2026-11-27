package com.atlvscw.slivernotes.storage

/**
 * Reads .ttf, .otf and .ttc font files for the Fonts box (item 86). Plain Kotlin with no Android
 * calls, so it can be checked on its own.
 *
 * A .ttc collection holds several faces. Each face is copied out as its own .ttf or .otf, so every
 * added font in the app is one face in one file; that is also how a note stores the face it uses
 * (Appendix B section 6, rule 8). Embedding permission flags (fsType) are never read (item 86).
 */
object FontFile {

    /** One face: its bytes as a standalone font file, its name, and "ttf" or "otf". */
    class Face(val bytes: ByteArray, val name: String, val ext: String)

    /**
     * Every face in [bytes], made one at a time as the sequence is read, so a big collection is
     * never all in memory at once. Empty if this is not a font the app can use.
     */
    fun faces(bytes: ByteArray): Sequence<Face> = sequence {
        if (bytes.size < 12) return@sequence
        if (tag(bytes, 0) == TTC) {
            val count = u32(bytes, 8)
            if (count <= 0 || count > 1000 || 12 + 4 * count > bytes.size) return@sequence
            for (i in 0 until count) {
                val face = try {
                    faceAt(bytes, u32(bytes, 12 + 4 * i))
                } catch (_: IndexOutOfBoundsException) {
                    null
                }
                if (face != null) yield(face)
            }
        } else {
            val face = try {
                if (isSfnt(bytes, 0)) single(bytes) else null
            } catch (_: IndexOutOfBoundsException) {
                null
            }
            if (face != null) yield(face)
        }
    }

    private fun single(bytes: ByteArray): Face? {
        checkTables(bytes, 0) ?: return null
        return Face(bytes, nameOf(bytes, 0) ?: "", extOf(bytes, 0))
    }

    /** Copies the face whose table directory starts at [start] into a standalone font file. */
    private fun faceAt(src: ByteArray, start: Int): Face? {
        if (!isSfnt(src, start)) return null
        val tables = checkTables(src, start) ?: return null
        val headerSize = 12 + 16 * tables.size
        var size = headerSize
        for (t in tables) size += pad4(t.length)
        val out = ByteArray(size)
        // The 12-byte header, then each table record with its new place, then the tables.
        System.arraycopy(src, start, out, 0, 12)
        var at = headerSize
        tables.forEachIndexed { i, t ->
            val rec = 12 + 16 * i
            System.arraycopy(src, start + 12 + 16 * i, out, rec, 8)
            put32(out, rec + 8, at)
            put32(out, rec + 12, t.length)
            System.arraycopy(src, t.offset, out, at, t.length)
            at += pad4(t.length)
        }
        return Face(out, nameOf(out, 0) ?: "", extOf(out, 0))
    }

    private class Table(val tag: Int, val offset: Int, val length: Int)

    /** The face's tables, or null if any table runs past the end of the file. */
    private fun checkTables(b: ByteArray, start: Int): List<Table>? {
        val n = u16(b, start + 4)
        if (n == 0 || start + 12 + 16 * n > b.size) return null
        val list = ArrayList<Table>(n)
        for (i in 0 until n) {
            val rec = start + 12 + 16 * i
            val offset = u32(b, rec + 8)
            val length = u32(b, rec + 12)
            if (offset < 0 || length < 0 || offset.toLong() + length > b.size) return null
            list += Table(tag(b, rec), offset, length)
        }
        return list
    }

    private fun isSfnt(b: ByteArray, at: Int): Boolean {
        if (at < 0 || at + 12 > b.size) return false
        val t = tag(b, at)
        return t == TRUETYPE || t == OTTO || t == TRUE
    }

    private fun extOf(b: ByteArray, at: Int): String = if (tag(b, at) == OTTO) "otf" else "ttf"

    /**
     * The face's full name from its name table (name ID 4), or the family name with its style
     * (IDs 1 and 2) when there is no full name. Windows Unicode names first, then Mac Roman.
     */
    fun nameOf(b: ByteArray, start: Int): String? {
        val tables = checkTables(b, start) ?: return null
        val name = tables.firstOrNull { it.tag == NAME } ?: return null
        val base = name.offset
        if (name.length < 6) return null
        val count = u16(b, base + 2)
        val strings = base + u16(b, base + 4)
        class Rec(val platform: Int, val encoding: Int, val language: Int, val id: Int, val text: String)
        val recs = ArrayList<Rec>()
        for (i in 0 until count) {
            val r = base + 6 + 12 * i
            if (r + 12 > base + name.length) break
            val platform = u16(b, r)
            val encoding = u16(b, r + 2)
            val language = u16(b, r + 4)
            val id = u16(b, r + 6)
            if (id != 1 && id != 2 && id != 4) continue
            val length = u16(b, r + 8)
            val offset = strings + u16(b, r + 10)
            if (offset + length > b.size) continue
            val text = when {
                platform == 3 || platform == 0 -> String(b, offset, length, Charsets.UTF_16BE)
                platform == 1 && encoding == 0 -> String(b, offset, length, Charsets.ISO_8859_1)
                else -> continue
            }.trim()
            if (text.isNotEmpty()) recs += Rec(platform, encoding, language, id, text)
        }
        fun pick(id: Int): String? {
            val withId = recs.filter { it.id == id }
            return (withId.firstOrNull { it.platform == 3 && it.language == 0x0409 }
                ?: withId.firstOrNull { it.platform == 3 }
                ?: withId.firstOrNull { it.platform == 0 }
                ?: withId.firstOrNull { it.platform == 1 && it.language == 0 }
                ?: withId.firstOrNull())?.text
        }
        pick(4)?.let { return it }
        val family = pick(1) ?: return null
        val style = pick(2)
        return if (style == null || style.equals("Regular", ignoreCase = true)) family else "$family $style"
    }

    private fun pad4(n: Int) = (n + 3) and 3.inv()
    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
    private fun tag(b: ByteArray, at: Int) = u32(b, at)
    private fun put32(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    private const val TTC = 0x74746366 // "ttcf"
    private const val TRUETYPE = 0x00010000
    private const val OTTO = 0x4F54544F // "OTTO"
    private const val TRUE = 0x74727565 // "true"
    private const val NAME = 0x6E616D65 // "name"
}
