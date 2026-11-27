package com.atlvscw.slivernotes.note

import java.io.ByteArrayOutputStream

/**
 * Takes the hidden information out of a picture for Share and Save image (item 63; Appendix B
 * section 11 export rule 1: picture exports carry no EXIF, text chunks or timestamps). The
 * picture itself is never decoded or recompressed: only the parts that hold information are
 * left out, so the pixels come out exactly as they went in.
 *
 * 1. JPEG: keeps JFIF (APP0), the color profile (APP2 ICC_PROFILE) and Adobe's color note
 *    (APP14); leaves out EXIF and XMP (APP1), every other APP part, comments and anything after
 *    the picture's end (phones put extra pictures and camera data there). A turned photo keeps
 *    only its turn (one Orientation entry, nothing else), so it does not come out sideways.
 * 2. PNG: leaves out eXIf, tEXt, zTXt, iTXt and tIME.
 * 3. WebP: leaves out EXIF and XMP and clears their flags.
 *
 * Each returns null when the file is not what it should be, so the caller can fall back.
 */
object MetaStrip {

    fun jpeg(b: ByteArray, orientation: Int): ByteArray? {
        if (b.size < 4 || u(b, 0) != 0xFF || u(b, 1) != 0xD8) return null
        val out = ByteArrayOutputStream(b.size)
        out.write(0xFF); out.write(0xD8)
        var turnWritten = orientation !in 2..8
        var i = 2
        while (i + 1 < b.size) {
            if (u(b, i) != 0xFF) return null
            var m = u(b, i + 1)
            // Fill bytes before a marker.
            while (m == 0xFF && i + 2 < b.size) { i++; m = u(b, i + 1) }
            if (m == 0xD9) { out.write(0xFF); out.write(0xD9); return out.toByteArray() }
            if (m == 0x01 || m in 0xD0..0xD7) { out.write(0xFF); out.write(m); i += 2; continue }
            if (i + 3 >= b.size) return null
            val len = (u(b, i + 2) shl 8) or u(b, i + 3)
            if (len < 2 || i + 2 + len > b.size) return null
            val end = i + 2 + len
            val keep = when (m) {
                0xE0 -> true
                0xE2 -> startsWith(b, i + 4, "ICC_PROFILE\u0000")
                0xEE -> true
                in 0xE1..0xEF, 0xFE -> false
                else -> true
            }
            // The turn goes in right after JFIF, or before the first other part.
            if (!turnWritten && m != 0xE0) {
                writeTurnApp1(out, orientation)
                turnWritten = true
            }
            if (keep) out.write(b, i, end - i)
            i = end
            if (m == 0xDA) {
                // Picture data follows until the next real marker.
                var j = i
                while (j + 1 < b.size) {
                    if (u(b, j) == 0xFF) {
                        val n = u(b, j + 1)
                        if (n != 0x00 && n !in 0xD0..0xD7 && n != 0xFF) break
                    }
                    j++
                }
                if (j + 1 >= b.size) return null
                out.write(b, i, j - i)
                i = j
            }
        }
        return null
    }

    fun png(b: ByteArray): ByteArray? {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (b.size < 8 || !b.copyOfRange(0, 8).contentEquals(sig)) return null
        val out = ByteArrayOutputStream(b.size)
        out.write(sig)
        var i = 8
        while (i + 8 <= b.size) {
            val len = be32(b, i)
            if (len < 0 || i + 12L + len > b.size) return null
            val type = String(b, i + 4, 4, Charsets.ISO_8859_1)
            val total = 12 + len
            if (type !in setOf("eXIf", "tEXt", "zTXt", "iTXt", "tIME")) out.write(b, i, total)
            i += total
            if (type == "IEND") return out.toByteArray()
        }
        return null
    }

    fun webp(b: ByteArray): ByteArray? {
        if (b.size < 12 || !startsWith(b, 0, "RIFF") || !startsWith(b, 8, "WEBP")) return null
        val body = ByteArrayOutputStream(b.size)
        val riffEnd = minOf(b.size.toLong(), 8L + le32(b, 4)).toInt()
        var i = 12
        while (i + 8 <= riffEnd) {
            val type = String(b, i, 4, Charsets.ISO_8859_1)
            val len = le32(b, i + 4)
            if (len < 0) return null
            val padded = len + (len and 1)
            if (i + 8L + padded > riffEnd && i + 8L + len > riffEnd) return null
            val total = minOf(8 + padded, riffEnd - i)
            when (type) {
                "EXIF", "XMP " -> {}
                "VP8X" -> {
                    val chunk = b.copyOfRange(i, i + total)
                    // Flags: bit 3 EXIF, bit 2 XMP.
                    chunk[8] = (chunk[8].toInt() and 0x08.inv() and 0x04.inv()).toByte()
                    body.write(chunk)
                }
                else -> body.write(b, i, total)
            }
            i += total
        }
        val inner = body.toByteArray()
        val out = ByteArrayOutputStream(inner.size + 12)
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        writeLe32(out, inner.size + 4)
        out.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        out.write(inner)
        return out.toByteArray()
    }

    /** An APP1 EXIF part holding the turn only: one IFD with one Orientation entry. */
    private fun writeTurnApp1(out: ByteArrayOutputStream, orientation: Int) {
        val tiff = byteArrayOf(
            0x4D, 0x4D, 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08, // big endian TIFF, IFD at 8
            0x00, 0x01, // one entry
            0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, // Orientation, SHORT, count 1
            0x00, orientation.toByte(), 0x00, 0x00, // value
            0x00, 0x00, 0x00, 0x00, // no next IFD
        )
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        val len = payload.size + 2
        out.write(0xFF); out.write(0xE1); out.write(len shr 8); out.write(len and 0xFF)
        out.write(payload)
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be32(b: ByteArray, i: Int) = (u(b, i) shl 24) or (u(b, i + 1) shl 16) or (u(b, i + 2) shl 8) or u(b, i + 3)
    private fun le32(b: ByteArray, i: Int) = u(b, i) or (u(b, i + 1) shl 8) or (u(b, i + 2) shl 16) or (u(b, i + 3) shl 24)
    private fun writeLe32(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }
    private fun startsWith(b: ByteArray, at: Int, s: String): Boolean {
        val t = s.toByteArray(Charsets.ISO_8859_1)
        if (at + t.size > b.size) return false
        for (k in t.indices) if (b[at + k] != t[k]) return false
        return true
    }

}
