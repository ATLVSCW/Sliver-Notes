package com.atlvscw.slivernotes.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.AudioEngine
import com.atlvscw.slivernotes.note.AudioFiles
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.note.PageLook
import com.atlvscw.slivernotes.note.Placed
import com.atlvscw.slivernotes.proto.AudioCard
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Rect
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Voice recording and audio files (master items 101, 102; sheet 26; prototype .rstrip; the designer).
 * One dark strip on the page, above the ink, never written on.
 *
 * 1. Insert, Voice recording drops the strip picked up (bright violet ring) with nothing recorded:
 *    the red dot, Ready, 0:00. Drag it with the pen; tap off to set it down; tap the red dot to record.
 * 2. Recording: the dot pulses, the time runs, the level meter moves; Pause stops it and the timer
 *    (Pause goes gray), the red dot goes on with the same clip; Stop ends it. It keeps recording
 *    while writing, scrolling, changing pages, with the screen off or in the background.
 * 3. Stopped, it gets shorter: the time, the waveform, Play, Stop. The waveform is the seek bar.
 * 4. Insert, Audio file brings in any audio file (an MP3 and so on) as the same strip, ready to play.
 * 5. Long-press: its menu at 400 ms: Lock (or Unlock), Rename, Save audio file, Delete, and Add
 *    recording on a recording (the new time goes on the end of the same clip).
 * 6. Unlocked, the pen drags it anywhere on its page; Lock pins it. The audio and the ink never
 *    reference each other. Every finished move, lock, rename, recording and delete is one Undo step.
 */

private val StripFill = Color(0xFF2C2D36)
private val StripViolet = Color(0xFF7319FF)
private val BarDim = Color(0xFF7A5BB5)
private val RecRed = Color(0xFFE0245E)
private val ButtonGray = Color(0xFF8E90A2)
private val MenuWords = Color(0xFFEDEDF3)

/** The strip, from the prototype's .rstrip (dp). */
private const val STRIP_H_DP = 52f
private const val BAR_COUNT = 40

/** The menu opens this long after the touch lands (item 101: 400 ms, the moment the hold fires). */
private const val HOLD_MS = 400L

class AudioSel(val pageId: String, val itemId: Long) {
    fun same(pageId: String, itemId: Long) = this.pageId == pageId && this.itemId == itemId
}

class AudioEdit(val session: NoteSession) {
    /** The strip picked up with the violet ring (after Insert, until a tap off). */
    var picked by mutableStateOf<AudioSel?>(null)

    /** The strip showing its long-press menu. */
    var hold by mutableStateOf<AudioSel?>(null)

    /** Rename: the strip the name box is for. */
    var renameFor by mutableStateOf<AudioSel?>(null)

    /** The time of the last touch that landed on a strip or its menu. */
    internal var touchedAt = -1L

    /** How many strips are on the screen now; the pen waits a moment for them only then. */
    internal val shown = java.util.concurrent.atomic.AtomicInteger(0)

    var message: (String) -> Unit = {}
    var scope: CoroutineScope? = null

    /** Asks for the microphone, then calls back with whether it may be used (set by the note screen). */
    var askMic: ((then: (Boolean) -> Unit) -> Unit)? = null

    /** Save audio file: opens Android's save screen for the strip's clip (set by the note screen). */
    var saveFile: ((AudioSel) -> Unit)? = null

    fun busy(): Boolean = picked != null || hold != null

    private fun items(pageId: String): List<Item>? = InkPages.page(session.inkKey, pageId)?.itemsList

    fun item(sel: AudioSel): Item? = items(sel.pageId)?.firstOrNull { it.id == sel.itemId && it.kindCase == Item.KindCase.AUDIO }

    /** Saves [card] in place of the strip [sel]; [record] makes it one Undo step. */
    private fun put(sel: AudioSel, card: AudioCard, record: Boolean, before: Item? = null): Item? {
        val list = items(sel.pageId) ?: return null
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return null
        val old = list[at]
        val new = old.toBuilder().setAudio(card).build()
        val out = ArrayList(list)
        out[at] = new
        InkPages.setPictures(session, sel.pageId, out)
        if (record) InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, before ?: old)), listOf(Placed(at, new)))))
        return new
    }

    private fun change(sel: AudioSel, record: Boolean = true, f: (AudioCard.Builder) -> Unit) {
        val now = item(sel) ?: return
        val b = now.audio.toBuilder()
        f(b)
        put(sel, b.build(), record)
    }

    private fun place(pageId: String, centerY: Float, look: PageLook, ptPerDp: Float, card: AudioCard.Builder): AudioSel? {
        val list = items(pageId)
        if (list == null) {
            message("This page could not be read.")
            return null
        }
        clear()
        val w = min(STRIP_FULL_DP * ptPerDp, look.width)
        val h = STRIP_H_DP * ptPerDp
        val x = (look.width - w) / 2f
        val y = (centerY - h / 2f).coerceIn(0f, max(0f, look.height - h))
        card.setFrame(Rect.newBuilder().setX(x).setY(y).setW(w).setH(h))
        val item = Item.newBuilder().setId(newId()).setAudio(card).build()
        val out = ArrayList(list)
        out.add(item)
        InkPages.setPictures(session, pageId, out)
        InkHistory.of(session).record(listOf(PageDelta(pageId, emptyList(), listOf(Placed(out.lastIndex, item)))))
        val sel = AudioSel(pageId, item.id)
        picked = sel
        return sel
    }

    /** Insert, Voice recording (item 101): a Ready strip in the middle of the screen, picked up. One Undo step. */
    fun addNew(pageId: String, centerY: Float, look: PageLook, ptPerDp: Float) {
        if (session.readOnly) return
        val title = "Recording " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date())
        place(pageId, centerY, look, ptPerDp, AudioCard.newBuilder().setTitle(title))
    }

    /**
     * Insert, Audio file (item 102): the file at [uri] (an MP3 or any audio file) is copied into the
     * note as it is and placed as a strip ready to play, picked up. Its waveform is read after.
     */
    fun addFile(context: Context, uri: Uri, pageId: String, centerY: Float, look: PageLook, ptPerDp: Float) {
        if (session.readOnly) return
        val sc = scope ?: return
        sc.launch {
            val brought = withContext(Dispatchers.IO) { bringIn(context, uri) }
            if (brought == null) {
                message("This audio file could not be added.")
                return@launch
            }
            val (sha, mime, file, info) = brought
            val (name, ms) = info
            if (!session.addAudio(sha, mime, file, ms)) {
                message("This audio file could not be added.")
                return@launch
            }
            val sel = place(
                pageId, centerY, look, ptPerDp,
                AudioCard.newBuilder().setAsset(sha).setTitle(name).setImported(true).setDurationMs(ms.toInt()),
            ) ?: return@launch
            val peaks = withContext(Dispatchers.IO) { AudioFiles.peaksOf(file) }
            file.delete()
            if (peaks != null) change(sel, record = false) { it.setPeaks(com.google.protobuf.ByteString.copyFrom(peaks)) }
        }
    }

    private data class Brought(val sha: String, val mime: String, val file: File, val info: Pair<String, Long>)

    private fun bringIn(context: Context, uri: Uri): Brought? {
        return try {
            val resolver = context.contentResolver
            var display = "Audio"
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { display = it }
            }
            val ext = display.substringAfterLast('.', "")
            val mime = audioMime(resolver.getType(uri), ext) ?: return null
            val dir = File(context.cacheDir, "recording").apply { mkdirs() }
            val tmp = File(dir, "import.part")
            resolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } } ?: return null
            val sha = AudioFiles.sha256(tmp)
            val file = File(dir, "$sha.${NoteFormat.assetExtension(mime)}")
            file.delete()
            if (!tmp.renameTo(file)) return null
            val ms = AudioFiles.durationMs(file)
            val name = if (ext.isEmpty()) display else display.dropLast(ext.length + 1)
            Brought(sha, mime, file, name.ifBlank { "Audio" } to ms)
        } catch (e: Exception) {
            android.util.Log.w("SliverNotes", "An audio file could not be read", e)
            null
        }
    }

    /** The audio type to keep a file under: Android's word for it, else its name's ending. */
    private fun audioMime(given: String?, ext: String): String? {
        val g = given?.lowercase(Locale.US)
        val byType = when (g) {
            "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg" -> "audio/mpeg"
            "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm" -> "audio/mp4"
            "audio/aac", "audio/x-aac" -> "audio/aac"
            "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "audio/wav"
            "audio/ogg", "application/ogg", "audio/opus" -> "audio/ogg"
            "audio/flac", "audio/x-flac" -> "audio/flac"
            "audio/amr" -> "audio/amr"
            "audio/3gpp" -> "audio/3gpp"
            else -> null
        }
        return byType ?: NoteFormat.mimeForExtension(ext)?.takeIf { it.startsWith("audio/") }
    }

    fun clear() {
        picked = null
        hold = null
    }

    /** A finished drag: one Undo step. */
    fun setFrame(sel: AudioSel, x: Float, y: Float) {
        val now = item(sel)?.audio?.frame ?: return
        if (now.x == x && now.y == y) return
        change(sel) { it.setFrame(now.toBuilder().setX(x).setY(y)) }
    }

    fun setLocked(sel: AudioSel, on: Boolean) {
        change(sel) { it.setPositionLocked(on) }
        hold = null
        if (on) picked = null
    }

    fun rename(sel: AudioSel, name: String) {
        val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), " ").trim()
        if (clean.isEmpty()) return
        if (item(sel)?.audio?.title == clean) return
        change(sel) { it.setTitle(clean) }
    }

    /** Delete: one Undo brings it back. A recording or playing on it stops first. */
    fun delete(sel: AudioSel) {
        val list = items(sel.pageId) ?: return
        val at = list.indexOfFirst { it.id == sel.itemId }
        if (at < 0) return
        if (AudioEngine.recItem == sel.itemId) AudioEngine.stopRecording()?.file?.delete()
        if (AudioEngine.playItem == sel.itemId) AudioEngine.stopPlaying()
        val old = list[at]
        hold = null
        picked = null
        InkPages.setPictures(session, sel.pageId, ArrayList(list).apply { removeAt(at) })
        InkHistory.of(session).record(listOf(PageDelta(sel.pageId, listOf(Placed(at, old)), emptyList())))
    }

    /**
     * The red dot, or Add recording (item 101): records into the strip [sel], onto the end of its
     * clip when it has one. Asks for the microphone the first time.
     */
    fun record(context: Context, sel: AudioSel) {
        if (session.readOnly) return
        if (AudioEngine.recItem == sel.itemId && AudioEngine.recPaused) {
            AudioEngine.resumeRecording()
            return
        }
        if (AudioEngine.recItem != null) return
        val go = {
            val card = item(sel)?.audio
            if (card != null && !card.imported) {
                val append = card.asset.takeIf { it.isNotEmpty() }
                val ok = AudioEngine.startRecording(context, session.docId, sel.pageId, sel.itemId, append, if (append != null) card.durationMs.toLong() else 0L)
                if (!ok) message("The microphone could not be started.")
            }
        }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            go()
        } else {
            askMic?.invoke { yes -> if (yes) go() else message("Sliver Notes needs the microphone to record.") }
        }
    }

    /** Stop while recording (item 101): the take is saved into the note and the strip gets shorter. */
    fun stop() {
        val take = AudioEngine.stopRecording() ?: return
        val sc = scope ?: return
        sc.launch { commit(take) }
    }

    /**
     * The note is being closed (Back): a recording still going is stopped and saved into the note
     * first, so it goes into the .sliver file with everything else (hard rule A2).
     */
    suspend fun finish() {
        // Matched by the strip itself, not the note's document ID, which a rename can change.
        val rec = AudioEngine.recItem
        val recPage = AudioEngine.recPage
        if (rec != null && recPage != null && item(AudioSel(recPage, rec)) != null) {
            AudioEngine.stopRecording()?.let { commit(it) }
        }
        AudioEngine.stopPlaying()
    }

    private suspend fun commit(take: AudioEngine.Take) {
        val pageId = take.page ?: return
        val sel = AudioSel(pageId, take.item)
        val before = item(sel)
        val dir = take.file.parentFile ?: return
        val done = withContext(Dispatchers.IO) {
            try {
                var source = take.file
                var peaks = take.peaks
                var joinedOk = true
                val old = take.appendTo
                if (old != null) {
                    val oldFile = session.imageFile(old)
                    val joined = File(dir, "joined.m4a")
                    if (oldFile != null && AudioFiles.join(oldFile, take.file, joined)) {
                        source = joined
                        peaks = (before?.audio?.peaks?.toByteArray() ?: ByteArray(0)) + take.peaks
                    } else {
                        joinedOk = false
                    }
                }
                if (!joinedOk) return@withContext null
                val sha = AudioFiles.sha256(source)
                val file = File(dir, "$sha.m4a")
                file.delete()
                if (!source.renameTo(file)) return@withContext null
                val ms = AudioFiles.durationMs(file).takeIf { it > 0 } ?: (take.baseMs + take.ms)
                val ok = session.addAudio(sha, "audio/mp4", file, ms)
                file.delete()
                take.file.delete()
                if (ok) Triple(sha, ms, peaks) else null
            } catch (e: Exception) {
                android.util.Log.w("SliverNotes", "A recording could not be saved", e)
                null
            }
        }
        if (done == null) {
            message("This recording could not be saved.")
            return
        }
        val (sha, ms, peaks) = done
        val now = item(sel) ?: return
        val b = now.audio.toBuilder()
            .setAsset(sha)
            .setDurationMs(ms.toInt())
            .setPeaks(com.google.protobuf.ByteString.copyFrom(peaks))
        put(sel, b.build(), record = true, before = before)
    }

    /** Play, from where it was paused or the start (item 102). One clip plays at a time. */
    fun play(sel: AudioSel) {
        val card = item(sel)?.audio ?: return
        if (card.asset.isEmpty()) return
        val sc = scope ?: return
        sc.launch {
            val file = session.imageFile(card.asset)
            if (file == null) {
                message("This recording could not be read.")
                return@launch
            }
            AudioEngine.play(sel.itemId, file)
        }
    }

    /** A tap along the waveform: jumps there (item 101). */
    fun seek(sel: AudioSel, fraction: Float) {
        val card = item(sel)?.audio ?: return
        if (card.asset.isEmpty() || card.durationMs <= 0) return
        val sc = scope ?: return
        sc.launch {
            val file = session.imageFile(card.asset) ?: return@launch
            AudioEngine.seek(sel.itemId, file, (fraction.coerceIn(0f, 1f) * card.durationMs).toLong())
        }
    }

    private fun newId(): Long {
        var id = 0L
        while (id == 0L) id = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        return id
    }

    companion object {
        /** The strip's width while recording, about as in the mock (dp), used to place a new one. */
        const val STRIP_FULL_DP = 440f
    }
}

/** A tap off the strips sets the picked one down and closes the menu. It uses up nothing. */
fun Modifier.audioTapOff(edit: AudioEdit): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (edit.touchedAt == down.uptimeMillis) return@awaitEachGesture
        if (!edit.busy()) return@awaitEachGesture
        if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) {
            edit.clear()
            return@awaitEachGesture
        }
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) return@awaitEachGesture
            if (!c.pressed) break
        }
        if (edit.touchedAt != down.uptimeMillis) edit.clear()
    }
}

/** Marks every touch that lands here as a strip's, first of all, so the pen never writes under it. */
private fun Modifier.audioOwned(edit: AudioEdit): Modifier = pointerInput(edit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        edit.touchedAt = down.uptimeMillis
    }
}

/**
 * A button on the strip: a tap does [onTap]; the touch is the button's alone. The touch code is
 * started once and reads the newest [onTap], so the strip redrawing ten times a second while it
 * records never cuts a tap short.
 */
@Composable
private fun Modifier.stripButton(onTap: () -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            val up = waitForUpOrCancellation()
            if (up != null) {
                up.consume()
                tap()
            }
        }
    }
}

/**
 * The strips on one page, above everything on it. [editable] is false in Read mode and in a note
 * that cannot be changed: the strips then only play.
 */
@Composable
fun BoxScope.AudioStripsOnPage(
    edit: AudioEdit,
    page: NoteSession.PageInfo,
    widthPx: Int,
    editable: Boolean,
    fingerDraws: () -> Boolean,
) {
    val session = edit.session
    val version = InkPages.version(session.inkKey, page.id)
    var items by remember(session.inkKey, page.id) {
        mutableStateOf(InkPages.page(session.inkKey, page.id)?.itemsList?.filter { it.kindCase == Item.KindCase.AUDIO } ?: emptyList())
    }
    LaunchedEffect(session.inkKey, page.id, version) {
        items = InkPages.load(session, page.id)?.itemsList?.filter { it.kindCase == Item.KindCase.AUDIO } ?: emptyList()
    }
    if (items.isEmpty()) return
    val look = page.look
    val scale = widthPx.toFloat() / look.width
    var pageCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(modifier = Modifier.matchParentSize().onGloballyPositioned { pageCoords = it }) {
        for (item in items) {
            key(item.id) { AudioStrip(edit, page.id, item, look, scale, { pageCoords }, editable, fingerDraws) }
        }
        edit.hold?.takeIf { it.pageId == page.id }?.let { h ->
            items.firstOrNull { it.id == h.itemId }?.let { item -> AudioHoldMenu(edit, h, item, scale, look.width * scale) }
        }
    }
}

/** What a strip shows now (prototype recStrip): rec, paused, ready, stopped or playing. */
private enum class StripState { Rec, Paused, Ready, Stopped, Playing }

@Composable
private fun AudioStrip(
    edit: AudioEdit,
    pageId: String,
    item: Item,
    look: PageLook,
    scale: Float,
    pageCoords: () -> LayoutCoordinates?,
    editable: Boolean,
    fingerDraws: () -> Boolean,
) {
    DisposableEffect(Unit) {
        edit.shown.incrementAndGet()
        onDispose { edit.shown.decrementAndGet() }
    }
    val context = LocalContext.current
    val density = LocalDensity.current
    val card = item.audio
    val sel = AudioSel(pageId, item.id)
    // While it is dragged: where it is now, in points. One state for the life of this strip on
    // screen (see StickyBar: keyed on the item, the touch code kept writing an old one).
    var draft by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(item) { draft = null }
    var dragging by remember { mutableStateOf(false) }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var widthPx by remember { mutableStateOf(0) }
    val at = draft ?: Offset(card.frame.x, card.frame.y)
    val live by rememberUpdatedState(at)
    val picked = edit.picked?.same(pageId, item.id) == true

    val recording = AudioEngine.recItem == item.id
    val state = when {
        recording && AudioEngine.recPaused -> StripState.Paused
        recording -> StripState.Rec
        card.asset.isEmpty() -> StripState.Ready
        AudioEngine.playItem == item.id && AudioEngine.playing -> StripState.Playing
        else -> StripState.Stopped
    }
    val lenMs = card.durationMs.toLong()
    val posMs = if (AudioEngine.playItem == item.id) AudioEngine.playMs else 0L

    fun onPage(c: LayoutCoordinates?, local: Offset): Offset? {
        val pc = pageCoords() ?: return null
        val me = c ?: return null
        return pc.localPositionOf(me, local)
    }

    Row(
        modifier = Modifier
            .offset { IntOffset((live.x * scale).roundToInt(), (live.y * scale).roundToInt()) }
            .audioOwned(edit)
            .onGloballyPositioned {
                coords = it
                widthPx = it.size.width
            }
            // The violet ring while picked up or dragged (.rstrip.picked: 3 dp, 3 dp out).
            .drawWithContent {
                drawContent()
                if (picked || dragging) {
                    val out = 4.5.dp.toPx()
                    drawRoundRect(
                        StripViolet,
                        topLeft = Offset(-out, -out),
                        size = Size(size.width + 2 * out, size.height + 2 * out),
                        cornerRadius = CornerRadius(size.height / 2f + out),
                        style = Stroke(3.dp.toPx()),
                    )
                }
            }
            .shadow(4.dp, RoundedCornerShape(26.dp))
            .clip(RoundedCornerShape(26.dp))
            .background(StripFill)
            .height(STRIP_H_DP.dp)
            .pointerInput(item.id, editable, scale) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    edit.touchedAt = down.uptimeMillis
                    // A button, the red dot or the waveform took it.
                    if (down.isConsumed) return@awaitEachGesture
                    val type = down.type
                    val penLike = type == PointerType.Stylus || type == PointerType.Eraser || (type == PointerType.Touch && fingerDraws())
                    if (penLike) down.consume()
                    val slop = viewConfiguration.touchSlop
                    var moved = false
                    var lifted = false
                    withTimeoutOrNull(HOLD_MS) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (event.changes.size > 1 || (c.position - down.position).getDistance() > slop) {
                                moved = true
                                break
                            }
                            if (!c.pressed) {
                                lifted = true
                                if (penLike) c.consume()
                                break
                            }
                        }
                    }
                    if (lifted) {
                        edit.hold = null
                        return@awaitEachGesture
                    }
                    val now = edit.item(sel)?.audio ?: return@awaitEachGesture
                    if (moved) {
                        // The pen drags an unlocked strip anywhere on its page (item 101); a plain
                        // finger scrolls the page as usual.
                        if (!penLike) return@awaitEachGesture
                        if (!editable || now.positionLocked) {
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            return@awaitEachGesture
                        }
                        val start = onPage(coords, down.position) ?: return@awaitEachGesture
                        val x0 = now.frame.x
                        val y0 = now.frame.y
                        val wPt = widthPx / scale
                        val hPt = STRIP_H_DP.dp.toPx() / scale
                        edit.hold = null
                        dragging = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) {
                                    c.consume()
                                    break
                                }
                                event.changes.forEach { it.consume() }
                                val p = onPage(coords, c.position) ?: continue
                                val dx = (p.x - start.x) / scale
                                val dy = (p.y - start.y) / scale
                                draft = Offset(
                                    (x0 + dx).coerceIn(0f, max(0f, look.width - wPt)),
                                    (y0 + dy).coerceIn(0f, max(0f, look.height - hPt)),
                                )
                            }
                        } finally {
                            dragging = false
                        }
                        draft?.let { edit.setFrame(sel, it.x, it.y) }
                        return@awaitEachGesture
                    }
                    // The hold fired: the menu opens now, not on the lift (item 101).
                    edit.picked = null
                    edit.hold = sel
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val showDot = state == StripState.Rec || state == StripState.Paused || state == StripState.Ready
        if (showDot) {
            RecDot(pulsing = state == StripState.Rec, modifier = Modifier.stripButton { if (editable) edit.record(context, sel) })
            Text(
                text = when (state) {
                    StripState.Rec -> "Recording"
                    StripState.Paused -> "Paused"
                    else -> "Ready"
                },
                color = Color.White,
                fontSize = 15.sp,
                maxLines = 1,
            )
        }
        val time = when (state) {
            StripState.Rec, StripState.Paused -> clock(AudioEngine.recBaseMs + AudioEngine.recMs)
            StripState.Ready -> clock(0L)
            else -> "${clock(posMs)} / ${clock(lenMs)}"
        }
        Text(time, color = Color.White, fontSize = 15.sp, maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
        // The waveform; while recording it is the level meter (item 101). It is the seek bar.
        val bars: FloatArray = when (state) {
            StripState.Rec, StripState.Paused -> FloatArray(BAR_COUNT) { i ->
                val l = AudioEngine.live
                val k = i - (BAR_COUNT - l.size)
                if (k >= 0) kotlin.math.sqrt(l[k]) else 0f
            }
            StripState.Ready -> FloatArray(BAR_COUNT)
            else -> AudioFiles.bars(card.peaks.toByteArray(), BAR_COUNT)
        }
        val lit = when (state) {
            StripState.Rec, StripState.Paused, StripState.Ready -> BAR_COUNT
            StripState.Stopped -> if (posMs > 0 && lenMs > 0) (BAR_COUNT * posMs / lenMs).toInt() else 0
            StripState.Playing -> if (lenMs > 0) (BAR_COUNT * posMs / lenMs).toInt() else 0
        }
        val seekable = state == StripState.Stopped || state == StripState.Playing
        Canvas(
            modifier = Modifier
                .size((BAR_COUNT * 4 - 2).dp, 18.dp)
                .then(
                    if (seekable) {
                        Modifier.pointerInput(item.id) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                                up.consume()
                                edit.seek(sel, up.position.x / size.width)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val w = 2.dp.toPx()
            val step = 4.dp.toPx()
            val minH = 4.dp.toPx()
            for (i in 0 until BAR_COUNT) {
                val h = minH + (size.height - minH) * bars[i].coerceIn(0f, 1f)
                drawRoundRect(
                    if (i < lit) StripViolet else BarDim,
                    topLeft = Offset(i * step, size.height - h),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(1.dp.toPx()),
                )
            }
        }
        Row(
            modifier = Modifier.padding(start = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (state) {
                StripState.Rec -> PauseGlyph(Color.White, Modifier.stripButton { AudioEngine.pauseRecording() })
                StripState.Paused, StripState.Ready -> PauseGlyph(ButtonGray, Modifier.stripButton { })
                StripState.Playing -> PauseGlyph(Color.White, Modifier.stripButton { AudioEngine.pausePlaying() })
                StripState.Stopped -> PlayGlyph(Modifier.stripButton { edit.play(sel) })
            }
            StopGlyph(
                Modifier.stripButton {
                    when (state) {
                        StripState.Rec, StripState.Paused -> edit.stop()
                        StripState.Ready -> Unit
                        else -> if (AudioEngine.playItem == item.id) AudioEngine.stopAtStart()
                    }
                },
            )
        }
    }
}

/** m:ss, as the prototype's fmtTime; minutes go past 59 for long lectures. */
private fun clock(ms: Long): String {
    val t = max(0L, (ms + 500) / 1000)
    return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
}

/** The red record dot (.rdot): an 18 dp ring with an 8 dp dot, pulsing while recording. */
@Composable
private fun RecDot(pulsing: Boolean, modifier: Modifier) {
    val pulse = if (pulsing) {
        val t = rememberInfiniteTransition(label = "rec")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart), label = "pulse").value
    } else {
        0f
    }
    Canvas(modifier = modifier.size(18.dp)) {
        val r = size.minDimension / 2f
        if (pulsing) {
            // .rstrip.rec .rdot: a soft red halo out to 5 dp and back, once a second.
            val grow = (if (pulse < 0.5f) pulse * 2f else (1f - pulse) * 2f) * 5.dp.toPx()
            drawCircle(RecRed.copy(alpha = 0.2f), radius = r + grow)
        }
        drawCircle(RecRed, radius = r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        drawCircle(RecRed, radius = 4.dp.toPx())
    }
}

@Composable
private fun PauseGlyph(color: Color, modifier: Modifier) {
    Box(modifier = modifier.size(28.dp, 32.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(14.dp, 14.dp)) {
            val w = 4.5.dp.toPx()
            drawRect(color, Offset(0f, 0f), Size(w, size.height))
            drawRect(color, Offset(size.width - w, 0f), Size(w, size.height))
        }
    }
}

@Composable
private fun PlayGlyph(modifier: Modifier) {
    Box(modifier = modifier.size(28.dp, 32.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(13.dp, 14.dp)) {
            val p = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, size.height / 2f)
                lineTo(0f, size.height)
                close()
            }
            drawPath(p, Color.White)
        }
    }
}

@Composable
private fun StopGlyph(modifier: Modifier) {
    Box(modifier = modifier.size(28.dp, 32.dp), contentAlignment = Alignment.Center) {
        Box(modifier = Modifier.size(14.dp).clip(RoundedCornerShape(2.dp)).background(Color.White))
    }
}

/**
 * The long-press menu (item 101, sheet 26): Lock (or Unlock), Rename, Save audio file, Delete, and
 * Add recording on a recording (not on an audio file brought in, item 102). No 3-dot on the strip.
 */
@Composable
private fun AudioHoldMenu(edit: AudioEdit, sel: AudioSel, item: Item, scale: Float, pageWidthPx: Float) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val f = item.audio.frame
    // The prototype: 60 to the right and 60 down from the strip's top left, 200 wide.
    val left = (f.x * scale + with(density) { 60.dp.toPx() })
        .coerceAtMost(pageWidthPx - with(density) { 200.dp.toPx() }).coerceAtLeast(0f)
    val top = f.y * scale + with(density) { 60.dp.toPx() }
    val card = item.audio
    Column(
        modifier = Modifier
            .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
            .audioOwned(edit)
            .width(200.dp)
            .shadow(6.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(StripFill)
            .padding(vertical = 4.dp),
    ) {
        if (card.positionLocked) {
            AudioMenuRow(AudioIcons.Unlocked, "Unlock") { edit.setLocked(sel, false) }
        } else {
            AudioMenuRow(AudioIcons.Locked, "Lock") { edit.setLocked(sel, true) }
        }
        AudioMenuRow(SliverIcons.Rename, "Rename") {
            edit.hold = null
            edit.renameFor = sel
        }
        AudioMenuRow(SliverIcons.Save, "Save audio file") {
            edit.hold = null
            if (card.asset.isEmpty()) edit.message("Nothing recorded yet.") else edit.saveFile?.invoke(sel)
        }
        AudioMenuRow(SliverIcons.Trash, "Delete") { edit.delete(sel) }
        if (!card.imported) {
            AudioMenuRow(AudioIcons.Mic, "Add recording") {
                edit.hold = null
                edit.record(context, sel)
            }
        }
    }
}

@Composable
private fun AudioMenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MenuWords, modifier = Modifier.size(22.dp))
        Text(label, color = MenuWords, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Rename (item 101): the name used when the audio is saved; it shows nowhere on the strip. */
@Composable
fun AudioRenameBox(edit: AudioEdit) {
    val sel = edit.renameFor ?: return
    val current = edit.item(sel)?.audio?.title ?: ""
    var name by remember(sel.itemId) { mutableStateOf(current) }
    val focus = remember { FocusRequester() }
    val close = { edit.renameFor = null }
    val done = {
        edit.rename(sel, name)
        edit.renameFor = null
    }
    TapOff(close) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(16.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(StripFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(24.dp),
        ) {
            Text("Rename recording", color = MenuWords, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            BasicTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                textStyle = TextStyle(color = MenuWords, fontSize = 16.sp),
                cursorBrush = SolidColor(MenuWords),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF43444F))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            )
            Spacer(Modifier.height(20.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RenamePill("Cancel", Modifier.weight(1f), close)
                RenamePill("Rename", Modifier.weight(1f), done)
            }
        }
    }
    LaunchedEffect(sel.itemId) {
        try { focus.requestFocus() } catch (_: Exception) {}
    }
}

@Composable
private fun RenamePill(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF43444F))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = MenuWords, fontSize = 16.sp)
    }
}

/** The menu's own symbols: Material Design Icons (Apache License 2.0), from their path data. */
private object AudioIcons {
    private fun icon(name: String, data: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(pathData = addPathNodes(data), fill = SolidColor(Color.Black))
        }.build()

    val Locked = icon(
        "lock-outline",
        "M12,17C10.89,17 10,16.1 10,15C10,13.89 10.89,13 12,13A2,2 0 0,1 14,15A2,2 0 0,1 12,17M18,20V10H6V20H18M18,8A2,2 0 0,1 20,10V20A2,2 0 0,1 18,22H6C4.89,22 4,21.1 4,20V10C4,8.89 4.89,8 6,8H7V6A5,5 0 0,1 12,1A5,5 0 0,1 17,6V8H18M12,3A3,3 0 0,0 9,6V8H15V6A3,3 0 0,0 12,3Z",
    )
    val Unlocked = icon(
        "lock-open-variant-outline",
        "M18 1C15.24 1 13 3.24 13 6V8H4C2.9 8 2 8.89 2 10V20C2 21.11 2.9 22 4 22H16C17.11 22 18 21.11 18 20V10C18 8.9 17.11 8 16 8H15V6C15 4.34 16.34 3 18 3C19.66 3 21 4.34 21 6V8H23V6C23 3.24 20.76 1 18 1M16 10V20H4V10H16M10 13C8.9 13 8 13.89 8 15C8 16.11 8.9 17 10 17C11.11 17 12 16.11 12 15C12 13.9 11.11 13 10 13Z",
    )
    val Mic = icon(
        "microphone-outline",
        "M17.3 11c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.49 6-3.31 6-6.72m-8.2-6.1c0-.66.54-1.2 1.2-1.2s1.2.54 1.2 1.2l-.01 6.2c0 .66-.53 1.2-1.19 1.2s-1.2-.54-1.2-1.2M12 14a3 3 0 0 0 3-3V5a3 3 0 0 0-3-3 3 3 0 0 0-3 3v6a3 3 0 0 0 3 3",
    )
}
