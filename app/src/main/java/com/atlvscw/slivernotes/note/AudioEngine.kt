package com.atlvscw.slivernotes.note

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.atlvscw.slivernotes.RecordingService
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * The one microphone and the one player of the app (items 101, 102; the designer). It lives as long
 * as the app does, so a recording goes on while the note screen is turned or the app is in the
 * background. One recording and one clip playing at a time; starting either stops the other.
 *
 * A recording is one take into a file in the app's cache. When it is stopped the take is handed to
 * the note (AudioEdit), which puts it into the note's assets, joined onto the clip for Add recording.
 */
object AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ---- Recording ----

    /** The strip being recorded into (its item ID), or null. */
    var recItem by mutableStateOf<Long?>(null)
        private set

    /** The note and the page of that strip. */
    var recDoc: String? = null
        private set
    var recPage: String? = null
        private set

    var recPaused by mutableStateOf(false)
        private set

    /** How long this take is so far. */
    var recMs by mutableLongStateOf(0L)
        private set

    /** The clip's length before this take (Add recording), shown added to [recMs]. */
    var recBaseMs = 0L
        private set

    /** The clip this take goes on the end of (Add recording), or null for a new one. */
    var appendTo: String? = null
        private set

    /** The level meter: the last 40 loudness readings, 0 to 1, newest last. */
    val live = mutableStateListOf<Float>()

    private var recorder: MediaRecorder? = null
    private var takeFile: File? = null
    private var startedAt = 0L
    private var before = 0L
    private val takePeaks = ByteArrayOutputStream()
    private var bucketLoudest = 0f
    private var bucketStart = 0L
    private var ticker: Job? = null
    private var appContext: Context? = null

    class Take(val file: File, val ms: Long, val peaks: ByteArray, val appendTo: String?, val baseMs: Long, val doc: String?, val page: String?, val item: Long)

    /** Starts a new take into the strip [item]. False if the microphone could not be started. */
    fun startRecording(context: Context, doc: String, page: String, item: Long, appendTo: String?, baseMs: Long): Boolean {
        if (recItem != null) return false
        stopPlaying()
        val app = context.applicationContext
        appContext = app
        val dir = File(app.cacheDir, "recording").apply { mkdirs() }
        val file = File(dir, "take.m4a")
        file.delete()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(96_000)
            r.setOutputFile(file.path)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            Log.w("SliverNotes", "The microphone could not be started", e)
            try { r.release() } catch (_: Exception) {}
            return false
        }
        recorder = r
        takeFile = file
        recItem = item
        recDoc = doc
        recPage = page
        this.appendTo = appendTo
        recBaseMs = baseMs
        recPaused = false
        recMs = 0L
        before = 0L
        startedAt = SystemClock.elapsedRealtime()
        takePeaks.reset()
        bucketLoudest = 0f
        bucketStart = 0L
        live.clear()
        RecordingService.start(app)
        tick()
        return true
    }

    private fun tick() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive && recorder != null) {
                if (!recPaused) {
                    recMs = before + (SystemClock.elapsedRealtime() - startedAt)
                    val a = try { (recorder?.maxAmplitude ?: 0) / 32767f } catch (_: Exception) { 0f }
                    live.add(a.coerceIn(0f, 1f))
                    while (live.size > 40) live.removeAt(0)
                    bucketLoudest = max(bucketLoudest, a)
                    while (recMs - bucketStart >= AudioFiles.PEAK_MS) {
                        takePeaks.write(AudioFiles.level(bucketLoudest).toInt())
                        bucketLoudest = 0f
                        bucketStart += AudioFiles.PEAK_MS
                    }
                }
                delay(100)
            }
        }
    }

    /** Pause (item 101): the recording and the timer stop; the red dot resumes onto the same take. */
    fun pauseRecording() {
        val r = recorder ?: return
        if (recPaused) return
        try { r.pause() } catch (e: Exception) { Log.w("SliverNotes", "The recording could not be paused", e); return }
        before += SystemClock.elapsedRealtime() - startedAt
        recMs = before
        recPaused = true
    }

    fun resumeRecording() {
        val r = recorder ?: return
        if (!recPaused) return
        try { r.resume() } catch (e: Exception) { Log.w("SliverNotes", "The recording could not go on", e); return }
        startedAt = SystemClock.elapsedRealtime()
        recPaused = false
    }

    /**
     * Stop: the take is finished and handed back, or null when nothing was recorded (a take too
     * short to write is dropped by Android). The microphone and the notification go.
     */
    fun stopRecording(): Take? {
        val r = recorder ?: return null
        val item = recItem
        if (!recPaused) before += SystemClock.elapsedRealtime() - startedAt
        var ok = true
        try { r.stop() } catch (e: Exception) { ok = false; Log.w("SliverNotes", "The recording had nothing in it", e) }
        try { r.release() } catch (_: Exception) {}
        if (bucketStart < before) takePeaks.write(AudioFiles.level(bucketLoudest).toInt())
        val take = if (ok && item != null) takeFile?.takeIf { it.exists() && it.length() > 0 }?.let {
            Take(it, before, takePeaks.toByteArray(), appendTo, recBaseMs, recDoc, recPage, item)
        } else null
        recorder = null
        ticker?.cancel()
        ticker = null
        recItem = null
        recPaused = false
        recMs = 0L
        live.clear()
        appContext?.let { RecordingService.stop(it) }
        return take
    }

    // ---- Playing ----

    /** The strip playing or paused part way (its item ID), or null. */
    var playItem by mutableStateOf<Long?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var playMs by mutableLongStateOf(0L)
        private set

    private var player: MediaPlayer? = null
    private var playTicker: Job? = null

    /** Loads [file] for the strip [item] if it is not the one loaded, then plays it from [playMs]. */
    fun play(item: Long, file: File) {
        if (recItem != null) return
        if (playItem != item || player == null) {
            if (!load(item, file)) return
        }
        val p = player ?: return
        try { p.start() } catch (e: Exception) { Log.w("SliverNotes", "A clip could not be played", e); return }
        playing = true
        playTicker?.cancel()
        playTicker = scope.launch {
            while (isActive && playing) {
                playMs = try { player?.currentPosition?.toLong() ?: playMs } catch (_: Exception) { playMs }
                delay(100)
            }
        }
    }

    private fun load(item: Long, file: File): Boolean {
        stopPlaying()
        val p = MediaPlayer()
        return try {
            p.setDataSource(file.path)
            p.prepare()
            p.setOnCompletionListener {
                // Played to the end: back to the start, ready to play again.
                playing = false
                playMs = 0L
                try { it.seekTo(0) } catch (_: Exception) {}
            }
            player = p
            playItem = item
            playMs = 0L
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A clip could not be opened", e)
            try { p.release() } catch (_: Exception) {}
            false
        }
    }

    /** Pause while playing (item 102): stays where it was. */
    fun pausePlaying() {
        try { player?.pause() } catch (_: Exception) {}
        playing = false
        playMs = try { player?.currentPosition?.toLong() ?: playMs } catch (_: Exception) { playMs }
    }

    /** Stop (item 102): playback ends and goes back to the start. */
    fun stopAtStart() {
        try {
            player?.pause()
            player?.seekTo(0)
        } catch (_: Exception) {}
        playing = false
        playMs = 0L
    }

    /** A tap along the waveform (item 101): jumps to [ms] of the strip [item], playing or not. */
    fun seek(item: Long, file: File, ms: Long) {
        if (recItem != null) return
        if (playItem != item || player == null) {
            if (!load(item, file)) return
        }
        try { player?.seekTo(ms.toInt()) } catch (_: Exception) {}
        playMs = ms
    }

    /** Lets go of the player (the note is closed, or its strip is deleted). */
    fun stopPlaying() {
        playTicker?.cancel()
        playTicker = null
        try { player?.release() } catch (_: Exception) {}
        player = null
        playItem = null
        playing = false
        playMs = 0L
    }
}
