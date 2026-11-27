package com.atlvscw.slivernotes.note

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Work on audio files for voice recordings and audio files (items 101, 102; the designer). All of
 * it runs off the main thread. Nothing here ever re-encodes audio (Appendix B section 6 rule 4).
 */
object AudioFiles {

    /** The waveform keeps one loudness for each this many milliseconds (AudioCard.peaks). */
    const val PEAK_MS = 500L

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun durationMs(file: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            Log.w("SliverNotes", "An audio file's length could not be read", e)
            0L
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    /** A loudness 0 to 1 as one waveform byte; the square root so quiet speech still shows. */
    fun level(amplitude01: Float): Byte = (sqrt(amplitude01.coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255).toByte()

    /**
     * The waveform of an audio file brought in (item 102): decodes it once and keeps the loudest
     * sample of each half second. Null if it cannot be decoded. [cancelled] stops it early.
     */
    fun peaksOf(file: File, cancelled: () -> Boolean = { false }): ByteArray? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.path)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) return null
            ex.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val out = java.io.ByteArrayOutputStream()
            var bucketEnd = PEAK_MS * 1000L
            var loudest = 0
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (cancelled()) return null
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    val buf = codec.getOutputBuffer(outIndex)
                    if (buf != null && info.size > 0) {
                        while (info.presentationTimeUs >= bucketEnd) {
                            out.write(level(loudest / 32768f).toInt())
                            loudest = 0
                            bucketEnd += PEAK_MS * 1000L
                        }
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val shorts = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        // Every fourth sample is plenty to find the loudest moment.
                        var i = 0
                        while (i < shorts.limit()) {
                            loudest = max(loudest, abs(shorts.get(i).toInt()))
                            i += 4
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            out.write(level(loudest / 32768f).toInt())
            return out.toByteArray()
        } catch (e: Exception) {
            Log.w("SliverNotes", "An audio file's waveform could not be read", e)
            return null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
        }
    }

    /**
     * Add recording (item 101): the new recording [b] goes on the end of the clip [a], written to
     * [out] as one M4A file. The audio is copied as it is, never re-encoded. False if it failed.
     */
    fun join(a: File, b: File, out: File): Boolean {
        var muxer: MediaMuxer? = null
        val exA = MediaExtractor()
        val exB = MediaExtractor()
        try {
            exA.setDataSource(a.path)
            exB.setDataSource(b.path)
            val ta = audioTrack(exA) ?: return false
            val tb = audioTrack(exB) ?: return false
            out.delete()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val dst = muxer.addTrack(exA.getTrackFormat(ta))
            muxer.start()
            val buf = ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()
            var last = copy(exA, ta, muxer, dst, buf, info, 0L)
            // One AAC frame (1024 samples) after the last one, so the two parts butt up with no gap.
            val rate = exA.getTrackFormat(ta).let { if (it.containsKey(MediaFormat.KEY_SAMPLE_RATE)) it.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100 }
            last += 1024L * 1_000_000L / max(1, rate)
            copy(exB, tb, muxer, dst, buf, info, last)
            muxer.stop()
            return true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A recording could not be added onto its clip", e)
            out.delete()
            return false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { exA.release() } catch (_: Exception) {}
            try { exB.release() } catch (_: Exception) {}
        }
    }

    private fun audioTrack(ex: MediaExtractor): Int? {
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                ex.selectTrack(i)
                return i
            }
        }
        return null
    }

    /** Copies every sample of [track], shifted by [offsetUs]; returns the last sample's time. */
    private fun copy(ex: MediaExtractor, track: Int, muxer: MediaMuxer, dst: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo, offsetUs: Long): Long {
        var last = offsetUs
        while (true) {
            buf.clear()
            val n = ex.readSampleData(buf, 0)
            if (n < 0) break
            info.offset = 0
            info.size = n
            info.presentationTimeUs = ex.sampleTime + offsetUs
            info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            muxer.writeSampleData(dst, buf, info)
            last = max(last, info.presentationTimeUs)
            ex.advance()
        }
        return last
    }

    /** [peaks] squeezed or stretched to [count] bars, each the loudest of its share, 0 to 1. */
    fun bars(peaks: ByteArray?, count: Int): FloatArray {
        val out = FloatArray(count)
        if (peaks == null || peaks.isEmpty()) return out
        for (i in 0 until count) {
            val from = (i.toLong() * peaks.size / count).toInt()
            val to = max(from + 1, ((i + 1).toLong() * peaks.size / count).toInt())
            var m = 0
            for (k in from until min(to, peaks.size)) m = max(m, peaks[k].toInt() and 0xFF)
            out[i] = m / 255f
        }
        return out
    }
}
