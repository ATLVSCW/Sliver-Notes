package com.atlvscw.slivernotes.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.atlvscw.slivernotes.note.InkErase
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.storage.FavoritePens
import com.atlvscw.slivernotes.note.InkHistory
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.PageDelta
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.ExportRun
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.note.PagePainter
import com.atlvscw.slivernotes.note.RepackResult
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import com.atlvscw.slivernotes.proto.Item
import kotlin.math.roundToInt
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.shape.RoundedCornerShape
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.note.Pens
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.atlvscw.slivernotes.note.ImportCanceledException
import com.atlvscw.slivernotes.note.PdfAssets
import com.atlvscw.slivernotes.note.PdfLockedException
import com.atlvscw.slivernotes.note.PreparedPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.runtime.RememberObserver
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.derivedStateOf
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An open note: the top bar, the toolbar and the pages (items 1, 4, 74 to 78; sheets 06, 06a, 07).
 * The drawing engine is being rebuilt one piece at a time: the Ballpoint (all
 * four line styles), the Fountain and Calligraphy show, write, can be erased and has Undo and Redo; strokes of the other pens stay in
 * the note's file and are not shown until their steps. The Pen and Eraser panels save their
 * picks. Insert, Page panel, More, Customize toolbar and the other tool panels are in place but
 * not working yet.
 */
@Composable
fun NoteScreen(
    tree: Uri,
    docId: String,
    parentDocId: String,
    dark: Boolean,
    onClose: () -> Unit,
    readOnly: Boolean = false,
    onDocChanged: (String) -> Unit = {},
    leaveNow: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var session by remember { mutableStateOf<NoteSession?>(null) }
    // Undo and Redo for this note (item 27); kept outside the screen, so turning the tablet keeps it.
    val history = session?.let { InkHistory.of(it) }
    // Pictures (items 2, 94 to 98): the selected picture and the picture menus.
    val pictureEdit = remember(session) { session?.let { PictureEdit(it) } }
    // The lasso (items 28 to 39).
    val lassoEdit = remember(session) { session?.let { LassoEdit(it) } }
    // Typing on the page (item 69).
    val typeEdit = remember(session) { session?.let { TypeEdit(it) } }
    // The formatting bar (item 70) and the box open under it: Margins (the designer),
    // Font, Size or Text color; one at a time.
    var formatBar by remember { mutableStateOf(false) }
    var barBox by remember { mutableStateOf<FormatButton?>(null) }
    // The color wheel for the text color (item 70).
    var textWheel by remember { mutableStateOf(false) }
    // Where the box under the formatting bar and the pages' area sit on the screen, for the
    // touch that closes the box (the designer).
    var barBoxBounds by remember { mutableStateOf(Rect.Zero) }
    var pagesOrigin by remember { mutableStateOf(Offset.Zero) }
    var lassoPanel by remember { mutableStateOf(false) }
    var lassoUnder by remember { mutableStateOf(Rect.Zero) }
    // Width and color (the designer): its swipe, its panel, and its eyedropper and color wheel.
    val widthColorEdit = remember(session) { WidthColorEdit() }
    var wcPanel by remember { mutableStateOf(false) }
    // The Highlighter tool (item 15): its panel, where its button is, its picker and eyedropper,
    // the icon color is with the Pen's, below.
    var hlPanel by remember { mutableStateOf(false) }
    var hlUnder by remember { mutableStateOf(Rect.Zero) }
    var hlPicker by remember { mutableStateOf<Int?>(null) }
    var hlEyedropper by remember { mutableStateOf<Boolean?>(null) }
    // The Tape tool's panel, its color wheel and its eyedropper (item 100).
    var tapePanel by remember { mutableStateOf(false) }
    var tapeUnder by remember { mutableStateOf(Rect.Zero) }
    var tapePicker by remember { mutableStateOf<Int?>(null) }
    var tapeEyedropper by remember { mutableStateOf<Boolean?>(null) }
    // The Laser pointer (item 79): its marks (never saved) and its panel.
    val laser = remember(session) { LaserEdit() }
    var laserPanel by remember { mutableStateOf(false) }
    // The calculator: open or not, and where its button is.
    var calcOpen by remember { mutableStateOf(false) }
    var calcUnder by remember { mutableStateOf(Rect.Zero) }
    // Stickers (the designer): the panel open or not, and where its button is.
    var stickerPanel by remember { mutableStateOf(false) }
    var stickerUnder by remember { mutableStateOf(Rect.Zero) }
    // A sticker held by a long-press in the panel, carried over everything.
    val stickerDrag = remember { StickerDrag() }
    var laserUnder by remember { mutableStateOf(Rect.Zero) }
    var wcUnder by remember { mutableStateOf(Rect.Zero) }
    var wcPicker by remember { mutableStateOf<Int?>(null) }
    var wcEyedropper by remember { mutableStateOf<Boolean?>(null) }
    // The lasso's Change style (item 35): the panel's width level and color, its picker and eyedropper.
    var csLevel by remember { mutableIntStateOf(50) }
    var csColor by remember { mutableIntStateOf(0) }
    var csPicker by remember { mutableStateOf<Int?>(null) }
    var csEyedropper by remember { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }

    // Item 111: tapping the title turns it into a text field right there.
    var editingTitle by rememberSaveable { mutableStateOf(false) }
    var titleText by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var shownTitle by remember { mutableStateOf("") }
    // The title keeps the font it was made or last renamed in; renaming gives it the Fonts box's
    // font of the moment (the designer).
    var shownTitleFont by remember { mutableStateOf<String?>(null) }
    // The title's own color (the designer, Build 341: "The color doesn't show up inside the note").
    var shownTitleColor by remember { mutableStateOf<Int?>(null) }
    val nameFontId = LocalNameFontId.current

    // Toolbar state (items 74 to 78). Straighten lines and Finger drawing are app settings and
    // stay; Page lock, Read mode and Full screen last only while the note is open (item 78).
    val settings = remember { AppSettings(context) }
    // The formatting bar's keyboard button (the designer): the on-screen keyboard off or on.
    var keyboardOff by remember { mutableStateOf(settings.softKeyboardOff) }
    LaunchedEffect(typeEdit, keyboardOff) { typeEdit?.keyboardSwitch(keyboardOff) }
    // The picked tool stays through rotation, which rebuilds the screen (hard rule A4).
    var tool by rememberSaveable { mutableStateOf<NoteTool?>(null) }
    var straighten by remember { mutableStateOf(settings.straightenLines) }
    var finger by remember { mutableStateOf(settings.fingerDrawing) }
    var pageLock by rememberSaveable { mutableStateOf(false) }
    var readMode by rememberSaveable { mutableStateOf(false) }
    var fullScreen by rememberSaveable { mutableStateOf(false) }
    var tip by remember { mutableStateOf<ToolTip?>(null) }
    // Where the + button and the bottom of the toolbar are, for "Tap where it goes" (the designer).
    var plusRect by remember { mutableStateOf(Rect.Zero) }
    var toolbarBottom by remember { mutableStateOf(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    // The reading bookmark's menu (the designer): open while it holds the ribbon's bounds.
    var bookmarkMenu by remember { mutableStateOf<Rect?>(null) }
    // The Eraser panel (sheet 11), under the Eraser button.
    var eraserPanel by remember { mutableStateOf(false) }
    var eraserUnder by remember { mutableStateOf(Rect.Zero) }
    // The Pen panel (sheet 08), under the Pen button.
    var penPanel by remember { mutableStateOf(false) }
    var penUnder by remember { mutableStateOf(Rect.Zero) }
    // The picked pen's color, shown on the toolbar's Pen icon (item 75).
    var penTint by remember { mutableStateOf(Color(settings.penColor(settings.lastPen))) }
    // The Highlighter tool's toolbar icon color: its tip's color (item 75).
    var hlTint by remember { mutableStateOf(Color(settings.penColor(settings.highlighterTip))) }
    // The color picker (item 8.8) for the pen, opened from the Pen panel's color wheel button;
    // its value is where it starts (a color just picked with the eyedropper), or -1 for the pen's
    // own color. The eyedropper (sheet 09) waits for a touch; true when the picker started it.
    var penPicker by remember { mutableStateOf<Int?>(null) }
    // Customize toolbar (item 82): the buttons' order and hidden ones, and its screen.
    var toolbarOrder by remember { mutableStateOf(settings.toolbarOrder) }
    var toolbarHidden by remember { mutableStateOf(settings.toolbarHidden) }
    var customize by rememberSaveable { mutableStateOf(false) }
    var eyedropper by remember { mutableStateOf<Boolean?>(null) }
    // The quick color bar's colors live in the storage folder (item 103.7); read them once.
    LaunchedEffect(Unit) {
        val text = withContext(Dispatchers.IO) { ColorStore.readFromFolder(context) }
        if (text != null) ColorStore.applyFromFolder(context, text)
        // The favorite pens too (item 9), one small file each in the same folder.
        val pens = withContext(Dispatchers.IO) { FavoritePens.readFromFolder(context) }
        if (pens != null) FavoritePens.applyFromFolder(context, pens)
        // And the Highlighter's own favorites.
        val hls = withContext(Dispatchers.IO) { com.atlvscw.slivernotes.storage.FavoriteHighlighters.readFromFolder(context) }
        if (hls != null) com.atlvscw.slivernotes.storage.FavoriteHighlighters.applyFromFolder(context, hls)
    }
    // The page nearest the middle of the screen: new PDF pages go right after it (items 58, 91).
    var currentPageId by remember { mutableStateOf<String?>(null) }
    // The Insert menu (item 90) and adding PDF pages (items 58, 91).
    var insertMenu by remember { mutableStateOf(false) }
    // The page panel (item 88), and the page held in it while it is dragged (88.4).
    var pagePanel by rememberSaveable { mutableStateOf(false) }
    val pageDrag = remember { PageDrag() }
    // Bake: the pages the page panel's question is asking about, and the page
    // being baked now out of how many.
    var bakePageIds by remember { mutableStateOf<List<String>?>(null) }
    var bakeWorking by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // The page "Delete this page?" is asking about (88.5).
    var deletePageIds by remember { mutableStateOf<List<String>?>(null) }
    // Where that question opens: beside what asked it (the designer).
    var deletePageSpot by remember { mutableStateOf<BoxSpot>(BoxSpot.AboveBar) }
    var pdfJob by remember { mutableStateOf<Job?>(null) }
    var eraseJob by remember { mutableStateOf<Job?>(null) }
    var eraseProgress by remember { mutableStateOf<String?>(null) }
    var pdfProgress by remember { mutableStateOf<String?>(null) }
    // Changes when pages are added, so the page list is read again; then the view jumps to the
    // first new page (item 58).
    var pagesVersion by remember { mutableIntStateOf(0) }
    var jumpTo by remember { mutableStateOf<String?>(null) }
    // True when [jumpTo] came from a tap in the page panel: the page goes to the middle of the screen.
    var jumpCenter by remember { mutableStateOf(false) }
    // The page typing went on to: shown only when it is not on the screen.
    var followTo by remember { mutableStateOf<String?>(null) }

    /** Toolbar taps. In read mode every tool says "Read mode is on" instead, except Page lock. */
    fun toolbarTap(under: Rect, allowedInReadMode: Boolean = false, action: () -> String?) {
        // Any toolbar button clears the laser's marks (the designer).
        laser.clear()
        // The calculator stays open (the designer): it closes only on its X, its button and Back.
        // The sticker panel closes on any other toolbar button, like a pen panel.
        stickerPanel = false
        if (readMode && !allowedInReadMode) {
            tip = ToolTip("Read mode is on", under)
            return
        }
        action()?.let { tip = ToolTip(it, under) }
    }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    pictureEdit?.scope = scope
    typeEdit?.scope = scope
    // A new block of typed text starts in the Fonts box's font, size and color (items 70, 86).
    typeEdit?.defaults = { TypingDefaults(settings.typingFont, settings.typingSize, settings.typingColor) }
    // The same, for the page header, which is drawn in the note's typing style.
    session?.typingDefaults = com.atlvscw.slivernotes.note.TypingPick(settings.typingFont, settings.typingSize, settings.typingColor)
    typeEdit?.appFont = { id -> com.atlvscw.slivernotes.storage.FontStore(context).find(id)?.file }
    // Words that run over the bottom margin go on to the next page: a page
    // added for them is shown, and the view goes to the page the cursor went on to.
    typeEdit?.onPageAdded = { pagesVersion++ }
    typeEdit?.onFollow = { id -> followTo = id }
    // Typing ends, and is saved, when another tool is picked, in read mode, and when the note
    // screen goes (item 70; hard rule A2).
    LaunchedEffect(typeEdit, tool, readMode) {
        if (tool != NoteTool.Keyboard || readMode) typeEdit?.end()
    }
    androidx.compose.runtime.DisposableEffect(typeEdit) {
        onDispose { typeEdit?.end() }
    }
    // Undo and Redo of a page moved in the page panel: the pages and the panel are read again.
    session?.let { InkHistory.of(it).onPagesMoved = { pagesVersion++ } }
    pictureEdit?.message = ::toast
    pictureEdit?.stickies?.message = ::toast
    // Voice recordings and audio files (items 101, 102; the designer).
    pictureEdit?.audio?.message = ::toast
    pictureEdit?.audio?.scope = scope
    // Tape (item 100; the designer).
    pictureEdit?.tape?.message = ::toast
    pictureEdit?.tape?.scope = scope
    lassoEdit?.message = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    // A long-press Paste bubble puts lasso handwriting there when it is the newest copy (the designer).
    pictureEdit?.pasteStrokes = { pageId, x, y ->
        val edit = lassoEdit
        if (edit != null && !edit.paste(pageId, x, y)) toast("This handwriting could not be pasted.")
    }

    /**
     * Erase all handwriting (item 26): takes every stroke off the pages asked for, one page at a
     * time so the screen never freezes. Typed text, pictures, sticky notes, PDF pages and tape
     * stay, as one Undo step. Cancel puts every page already done back as it was.
     */
    fun eraseAll(allPages: Boolean) {
        val s = session ?: return
        if (eraseJob != null || s.readOnly) return
        val ids = if (allPages) s.pages.map { it.id } else listOfNotNull(currentPageId ?: s.pages.firstOrNull()?.id)
        // Started only once it is kept in eraseJob, so finishing always clears the right job.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val done = ArrayList<Pair<String, Page>>()
            val steps = ArrayList<PageDelta>()
            // The box shows only when the work takes longer than a moment.
            var label = ""
            val shown = launch {
                delay(400)
                eraseProgress = label
            }
            try {
                for ((n, id) in ids.withIndex()) {
                    label = "Page ${n + 1} of ${ids.size}"
                    if (eraseProgress != null) eraseProgress = label
                    // A page that cannot be read is never written over (Appendix B section 8).
                    val before = InkPages.page(s.inkKey, id) ?: s.readPage(id) ?: continue
                    val after = InkErase.withoutStrokes(before)
                    if (after !== before) {
                        InkPages.replacePage(s, id, after)
                        done += id to before
                        PageDelta.between(id, before.itemsList, after.itemsList)?.let { steps += it }
                    }
                    yield()
                }
                // All of it is one Undo step (item 26).
                InkHistory.of(s).record(steps)
            } catch (e: CancellationException) {
                for ((id, before) in done.asReversed()) InkPages.replacePage(s, id, before)
                throw e
            } finally {
                shown.cancel()
                eraseProgress = null
                eraseJob = null
            }
        }
        eraseJob = job
        job.start()
    }

    /**
     * Adds the picked PDFs' pages right after the page in view (items 58, 91), one PDF after the
     * other, and jumps to the first new page. A PDF with a password, or a file that is not a PDF,
     * is skipped with a message. Cancel adds nothing.
     */
    fun addPdfs(uris: List<Uri>) {
        val s = session ?: return
        if (uris.isEmpty() || pdfJob != null || s.readOnly) return
        val after = currentPageId ?: s.pages.firstOrNull()?.id
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // The designer: the box shows the moment a PDF is picked (it is put up below, before
            // this work starts) and stays at least half a second, so adding a PDF never looks
            // like nothing is happening.
            var label = "Reading the PDF"
            val began = System.nanoTime()
            try {
                val ready = ArrayList<PreparedPdf>()
                for ((n, uri) in uris.withIndex()) {
                    val which = if (uris.size > 1) "PDF ${n + 1} of ${uris.size}, " else ""
                    val prepared = withContext(Dispatchers.IO) {
                        try {
                            PdfAssets.prepare(
                                context,
                                uri,
                                progress = { done, all ->
                                    label = "${which}page $done of $all"
                                    if (pdfProgress != null) pdfProgress = label
                                },
                                canceled = { !isActive },
                            )
                        } catch (_: PdfLockedException) {
                            withContext(Dispatchers.Main) { toast("This PDF has a password. Sliver Notes cannot add password PDFs.") }
                            null
                        } catch (e: ImportCanceledException) {
                            throw CancellationException("Canceled")
                        } catch (_: Exception) {
                            withContext(Dispatchers.Main) { toast("This file is not a PDF Sliver Notes can open.") }
                            null
                        }
                    }
                    if (prepared != null) ready += prepared
                }
                if (ready.isEmpty()) return@launch
                label = "Adding pages"
                if (pdfProgress != null) pdfProgress = label
                val first = s.insertPdfs(ready, after)
                if (first != null) {
                    pagesVersion++
                    jumpTo = first
                }
                val shownFor = (System.nanoTime() - began) / 1_000_000
                if (shownFor < 500) delay(500 - shownFor)
            } finally {
                pdfProgress = null
                pdfJob = null
            }
        }
        pdfProgress = "Reading the PDF"
        pdfJob = job
        job.start()
    }
    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> addPdfs(uris) }

    // ---- Voice recording and audio files (items 101, 102; the designer) ----
    // The microphone, asked for the first time the red dot is tapped, with the notification that
    // keeps a recording going in the background.
    var micThen by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val then = micThen
        micThen = null
        then?.invoke(r[android.Manifest.permission.RECORD_AUDIO] == true)
    }
    pictureEdit?.audio?.askMic = { then ->
        micThen = then
        askMic.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS))
    }
    // Insert, Audio file: any audio file on the tablet (an MP3 and so on), in the middle of the screen.
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val s = session
        val mid = pictureEdit?.middle?.invoke()
        val look = mid?.let { m -> s?.pages?.firstOrNull { it.id == m.first }?.look }
        if (s != null && !s.readOnly && mid != null && look != null) {
            pictureEdit?.audio?.addFile(context, uri, mid.first, mid.second, look, Pens.ptPerDp(context))
        }
    }
    // Save audio file: Android's save screen, named by the strip's title, the clip copied as it is.
    var audioToSave by remember { mutableStateOf<String?>(null) }
    val saveAudioTo = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val sha = audioToSave
        audioToSave = null
        val uri = result.data?.data
        val s = session
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null || sha == null || s == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val file = s.imageFile(sha) ?: return@withContext false
                    context.contentResolver.openOutputStream(uri, "w")?.use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } } != null
                } catch (_: Exception) {
                    false
                }
            }
            if (!ok) toast("This audio file could not be saved.")
        }
    }
    pictureEdit?.audio?.saveFile = { sel ->
        val card = pictureEdit?.audio?.item(sel)?.audio
        val s = session
        if (card != null && s != null && card.asset.isNotEmpty()) {
            val mime = s.assetMime(card.asset) ?: "audio/mp4"
            audioToSave = card.asset
            val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(android.content.Intent.EXTRA_TITLE, card.title.ifBlank { "Recording" } + "." + com.atlvscw.slivernotes.note.NoteFormat.assetExtension(mime))
            try {
                saveAudioTo.launch(intent)
            } catch (_: Exception) {
                audioToSave = null
                toast("This audio file could not be saved.")
            }
        }
    }

    // ---- Save as, Share and Print (items 60 to 65, 84) ----
    var moreMenu by remember { mutableStateOf(false) }
    // The laser's marks go at once when anything else happens (the designer): another tool, a
    // panel or menu, read mode, full screen, the page panel.
    LaunchedEffect(
        tool, readMode, fullScreen, insertMenu, moreMenu, pagePanel, customize, formatBar,
        penPanel, hlPanel, eraserPanel, lassoPanel, wcPanel, tapePanel, laserPanel, bookmarkMenu,
    ) { laser.clear() }
    // The Note style box (items 42, 44, 84; the designer).
    var noteStyle by remember { mutableStateOf(false) }
    // The Scroll direction box (item 93).
    var scrollBox by remember { mutableStateOf(false) }
    // The Save as or Share box: first, Share (true) or Save as; second, the picked pages (null: the whole note).
    var formatBox by remember { mutableStateOf<Pair<Boolean, Set<String>?>?>(null) }
    // The .docx properties box is open for these pages (empty: the whole note); what it set.
    var docxAsk by remember { mutableStateOf<Set<String>?>(null) }
    var docxProps by remember { mutableStateOf<com.atlvscw.slivernotes.note.Docx.Props?>(null) }
    // What waits for Android's save screen: the kind of file and the pages (empty: the whole note).
    var saveWaiting by remember { mutableStateOf<Pair<ExportRun.Kind, Set<String>>?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportTitle by remember { mutableStateOf("Saving PDF") }
    var exportProgress by remember { mutableStateOf<String?>(null) }
    var printing by remember { mutableStateOf(false) }
    var deleteNoteAsk by remember { mutableStateOf(false) }
    // A locked note (item 735): the password this note is opened with (in memory only), the
    // Enter password box and its "Wrong password" line, the Lock note box, a locked note's small
    // menu, and the count shown while a note is being locked.
    var notePassword by remember { mutableStateOf<String?>(null) }
    var passwordAsk by remember { mutableStateOf(false) }
    var passwordWrong by remember { mutableStateOf(false) }
    var passwordBusy by remember { mutableStateOf(false) }
    var openTry by remember { mutableIntStateOf(0) }
    var lockBox by remember { mutableStateOf(false) }
    var lockOptions by remember { mutableStateOf(false) }
    var lockProgress by remember { mutableStateOf<String?>(null) }
    // The two boxes of a locked note's small menu, their "Wrong password" line, and the words
    // over the count ("Locking note" or "Unlocking note").
    var unlockBox by remember { mutableStateOf(false) }
    var changeBox by remember { mutableStateOf(false) }
    var lockBoxWrong by remember { mutableStateOf(false) }
    var lockBoxBusy by remember { mutableStateOf(false) }
    var lockProgressTitle by remember { mutableStateOf("Locking note") }
    val lockStop = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var addToHomeAsk by remember { mutableStateOf(false) }

    /**
     * Makes the files in the app's cache first, whole, then hands them on: copied into the one
     * file picked ([to]), into the folder picked ([folder], for several pictures), or to Android's
     * share screen (neither). Cancel or a failure leaves nothing behind, not even an empty file in
     * the place picked (item 62).
     */
    fun exportNote(kind: ExportRun.Kind, pages: Set<String>?, to: Uri?, folder: Uri?) {
        val s = session ?: return
        if (exportJob != null) return
        val what = when (kind) {
            ExportRun.Kind.Pdf -> "PDF"
            ExportRun.Kind.Text -> "text file"
            ExportRun.Kind.Markdown -> "Markdown file"
            ExportRun.Kind.Docx -> ".docx file"
            else -> "pictures"
        }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var done = false
            try {
                val dir = ExportRun.freshDir(context)
                s.wipeWithNote(dir)
                val made = ExportRun.make(context, s, kind, pages, dir, "", docxProps) { words ->
                    scope.launch { if (exportJob != null) exportProgress = words }
                }
                if (made.isNullOrEmpty()) {
                    toast("The $what could not be saved.")
                    return@launch
                }
                when {
                    to != null -> ExportRun.copyInto(context, made.first(), to)
                    folder != null -> ExportRun.copyIntoFolder(context, made, folder)
                    else -> ExportRun.share(context, made)
                }
                done = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SliverNotes", "An export could not be saved", e)
                toast("The $what could not be saved.")
            } finally {
                // Nothing half-written is left in the place picked.
                if (!done && to != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, to) }
                    }
                }
                exportProgress = null
                exportJob = null
            }
        }
        exportTitle = "Saving $what"
        exportProgress = "Getting ready"
        exportJob = job
        job.start()
    }
    // Android's save screen, with the note title as the file name (item 60).
    fun saveDone(uri: Uri?) {
        val waiting = saveWaiting ?: return
        saveWaiting = null
        if (uri != null) exportNote(waiting.first, waiting.second.takeIf { it.isNotEmpty() }, uri, null)
    }
    val savePdfTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { saveDone(it) }
    val savePngTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { saveDone(it) }
    val saveJpegTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { saveDone(it) }
    val saveTextTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { saveDone(it) }
    val saveMarkdownTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { saveDone(it) }
    val saveDocxTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(com.atlvscw.slivernotes.note.Docx.MIME)) { saveDone(it) }
    // Several pictures: Android's folder screen picks where they all go.
    val savePicturesTo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val waiting = saveWaiting ?: return@rememberLauncherForActivityResult
        saveWaiting = null
        if (tree != null) exportNote(ExportRun.Kind.Picture, waiting.second.takeIf { it.isNotEmpty() }, null, tree)
    }

    /** Save as or Share with [kind] for [pages] (null: the whole note), from the Save as or Share box. */
    fun startExport(kind: ExportRun.Kind, share: Boolean, pages: Set<String>?) {
        val s = session ?: return
        if (share) {
            exportNote(kind, pages, null, null)
            return
        }
        // An empty set stands for the whole note while Android's save screen is open.
        saveWaiting = kind to (pages ?: emptySet())
        if (kind == ExportRun.Kind.Pdf) {
            savePdfTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "pdf"))
            return
        }
        if (kind == ExportRun.Kind.Text) {
            saveTextTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "txt"))
            return
        }
        if (kind == ExportRun.Kind.Markdown) {
            saveMarkdownTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "md"))
            return
        }
        if (kind == ExportRun.Kind.Docx) {
            saveDocxTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "docx"))
            return
        }
        val chosen = s.pages.filter { pages == null || it.id in pages }
        if (chosen.size != 1) {
            savePicturesTo.launch(null)
            return
        }
        // One page: its own save screen, as PNG for handwriting only, JPEG with photos or PDF content.
        scope.launch {
            val info = chosen[0]
            val page = InkPages.page(s.inkKey, info.id) ?: s.readPage(info.id)
            val photo = info.look.pdf != null ||
                (page != null && com.atlvscw.slivernotes.note.Pictures.of(page.itemsList).isNotEmpty())
            if (photo) saveJpegTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "jpg"))
            else savePngTo.launch(com.atlvscw.slivernotes.note.NoteExport.fileName(s.title, "png"))
        }
    }

    /**
     * Pictures brought in (item 2; the designer). Each file goes in as it
     * is and is added to the note's assets once. One picture lands in the exact middle of the page
     * in view, about a third of the page's size, and is selected. Several each get their own new
     * page, added right below the page in view, in the order they were picked, each picture in
     * the middle at about a third of the page's size.
     */
    fun addPictures(uris: List<Uri>) {
        val s = session ?: return
        val edit = pictureEdit ?: return
        if (uris.isEmpty() || s.readOnly) return
        scope.launch {
            val here = edit.middle?.invoke()?.first ?: currentPageId ?: s.pages.firstOrNull()?.id ?: return@launch
            val ready = ArrayList<com.atlvscw.slivernotes.note.PreparedPicture>()
            for (uri in uris) {
                val prepared = com.atlvscw.slivernotes.note.Pictures.prepare(context, uri)
                if (prepared != null && s.addImage(prepared)) ready += prepared
            }
            val failed = uris.size - ready.size
            if (failed > 0) toast(if (failed == 1) "A picture could not be added." else "$failed pictures could not be added.")
            if (ready.isEmpty()) return@launch
            for (p in ready) launch { com.atlvscw.slivernotes.note.Pictures.load(s, p.sha) }
            if (ready.size == 1) {
                val look = s.pages.firstOrNull { it.id == here }?.look ?: return@launch
                if (InkPages.load(s, here) == null) {
                    toast("This page could not be read.")
                    return@launch
                }
                val pic = com.atlvscw.slivernotes.note.Pictures.placed(ready[0], look.width, look.height)
                val item = edit.insert(here, listOf(pic)) ?: return@launch
                edit.select(here, item)
                return@launch
            }
            val ids = s.addBlankPagesAfter(here, ready.size)
            pagesVersion++
            for ((n, id) in ids.withIndex()) {
                val look = s.pages.firstOrNull { it.id == id }?.look ?: continue
                if (InkPages.load(s, id) == null) continue
                edit.insert(id, listOf(com.atlvscw.slivernotes.note.Pictures.placed(ready[n], look.width, look.height)))
            }
        }
    }

    /**
     * Image in the + menu opens Android's app chooser (the designer): the gallery
     * apps (Aves Libre, the tablet's gallery), with Android's "Just once / Always" question, and
     * several pictures can be picked. They come back in the order the app
     * gives them, which is the order picked in the apps that keep it.
     */
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) return@rememberLauncherForActivityResult
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris += it }
        } else {
            data.data?.let { uris += it }
        }
        addPictures(uris)
    }

    /**
     * Stickers (the designer). "Add sticker" brings pictures into the app's
     * sticker collection (storage/StickerStore.kt); they are not put on the page.
     */
    val pickStickers = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) return@rememberLauncherForActivityResult
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris += it }
        } else {
            data.data?.let { uris += it }
        }
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val failed = com.atlvscw.slivernotes.storage.StickerStore.add(context, uris)
            if (failed > 0) toast(if (failed == 1) "A sticker could not be added." else "$failed stickers could not be added.")
        }
    }

    /**
     * Stickers go on a page as ordinary pictures, the last one selected,
     * each about a fifth of the page's width (never bigger than its own size), so they can be
     * moved, resized, turned, locked and deleted like any picture. Each file goes into the note's
     * own assets once, exactly as it is. With [drop] (a spot on the screen, window pixels, where
     * a held sticker was let go) it lands on the page under that spot, its middle there;
     * otherwise in the middle of the screen, several a little apart.
     */
    fun placeStickers(files: List<java.io.File>, drop: Offset? = null) {
        val s = session ?: return
        val edit = pictureEdit ?: return
        if (s.readOnly || files.isEmpty()) return
        scope.launch {
            val spot = if (drop != null) edit.listCoords?.takeIf { it.isAttached }?.let { edit.pageAt?.invoke(it.windowToLocal(drop)) } else null
            val mid = edit.middle?.invoke()
            val here = spot?.page?.id ?: mid?.first ?: currentPageId ?: s.pages.firstOrNull()?.id ?: return@launch
            val look = s.pages.firstOrNull { it.id == here }?.look ?: return@launch
            if (InkPages.load(s, here) == null) {
                toast("This page could not be read.")
                return@launch
            }
            var failed = 0
            var last: com.atlvscw.slivernotes.proto.Item? = null
            for ((n, file) in files.withIndex()) {
                val prepared = com.atlvscw.slivernotes.note.Pictures.prepare(context, Uri.fromFile(file))
                if (prepared == null || !s.addImage(prepared)) {
                    failed++
                    continue
                }
                launch { com.atlvscw.slivernotes.note.Pictures.load(s, prepared.sha) }
                var w = prepared.width * com.atlvscw.slivernotes.note.Pictures.PT_PER_PX
                var h = prepared.height * com.atlvscw.slivernotes.note.Pictures.PT_PER_PX
                val k = minOf(1f, look.width / 5f / w, look.height / 5f / h)
                w *= k
                h *= k
                val cx = if (spot != null) spot.local.x * look.width / spot.widthPx else look.width / 2f + n * 18f
                val cy = if (spot != null) spot.local.y * look.width / spot.widthPx else (mid?.second ?: (look.height / 2f)) + n * 18f
                val pic = com.atlvscw.slivernotes.note.Pic(asset = prepared.sha, cx = cx, cy = cy, w = w, h = h, rot = 0f).inside(look.width, look.height)
                edit.insert(here, listOf(pic))?.let { last = it }
            }
            if (failed > 0) toast(if (failed == 1) "A sticker could not be added." else "$failed stickers could not be added.")
            last?.let { edit.select(here, it) }
        }
    }

    LaunchedEffect(tree, docId, openTry) {
        // A locked note (item 735) opens with its password: the one just typed, or the one this
        // note was opened with before the screen was built again.
        val given = notePassword ?: OpenLockedNote.passwordFor(tree, docId)
        try {
            val s = NoteSession.open(context, tree, docId, parentDocId, viewOnly = readOnly, password = given)
            s.openMessages.forEach(::toast)
            s.openMessages.clear()
            shownTitle = s.title
            shownTitleFont = s.nameFont
            shownTitleColor = s.nameColor
            if (s.locked && given != null) {
                notePassword = given
                OpenLockedNote.keep(tree, docId, given)
            }
            passwordAsk = false
            passwordWrong = false
            passwordBusy = false
            session = s
        } catch (e: java.io.IOException) {
            if (e !is com.atlvscw.slivernotes.note.NoteLockedException && e !is com.atlvscw.slivernotes.note.WrongPasswordException) {
                toast("This note could not be opened.")
                onClose()
                return@LaunchedEffect
            }
            // A locked note with no password yet, or a wrong one: the Enter password box.
            notePassword = null
            OpenLockedNote.forget()
            if (shownTitle.isEmpty()) {
                shownTitle = withContext(Dispatchers.IO) {
                    com.atlvscw.slivernotes.note.NoteDocs.displayName(context, com.atlvscw.slivernotes.note.NoteDocs.uri(tree, docId))
                }?.removeSuffix(com.atlvscw.slivernotes.note.NoteDocs.EXTENSION) ?: ""
            }
            passwordWrong = e is com.atlvscw.slivernotes.note.WrongPasswordException
            passwordBusy = false
            passwordAsk = true
        } catch (_: Exception) {
            toast("This note could not be opened.")
            onClose()
        }
    }

    /** Saves the new title: Done, a tap anywhere outside it, or Back (item 111). */
    fun finishTitle() {
        if (!editingTitle) return
        editingTitle = false
        focus.clearFocus()
        val s = session ?: return
        val wanted = titleText.text
        if (wanted.isNotBlank()) {
            s.setNameFont(nameFontId)
            s.setNameColor(NameDefaults.color)
            shownTitleFont = s.nameFont
            shownTitleColor = s.nameColor
        }
        scope.launch {
            val before = s.docId
            shownTitle = s.rename(wanted)
            // Renaming can give the file a new document ID; the app keeps the new one, and so do
            // the note's Home screen widgets (item 66).
            com.atlvscw.slivernotes.widget.NoteWidget.noteRenamed(context, before, s.docId)
            onDocChanged(s.docId)
        }
    }

    // "Lock note" (item 735): the note is saved and closed, its file is made into a locked one
    // and checked piece by piece, and the note opens again with the password just typed. If
    // anything fails the file is as it was and the note opens again as before.
    fun lockNote(password: String) {
        val s = session ?: return
        if (lockProgress != null || saving || s.readOnly || s.locked || password.isEmpty()) return
        // What is being typed goes onto its page before the note is saved (hard rule A2).
        typeEdit?.end()
        lockStop.set(false)
        lockProgressTitle = "Locking note"
        lockProgress = "Saving"
        scope.launch {
            pictureEdit?.audio?.finish()
            if (s.hasChanges()) {
                when (val r = s.repack()) {
                    is RepackResult.SavedAsCopy -> toast(r.message)
                    is RepackResult.Failed -> toast(r.message)
                    else -> Unit
                }
            }
            // Not saved, or saved under another name: nothing is locked.
            if (s.hasChanges() || s.docId != docId) {
                lockProgress = null
                return@launch
            }
            session = null
            s.close()
            InkPages.closed(s.inkKey)
            InkHistory.closed(s.inkKey)
            PageThumbs.closed(s.inkKey)
            val result = com.atlvscw.slivernotes.note.LockConvert.lock(
                context, tree, docId, parentDocId, password,
                onPiece = { done, total -> scope.launch { if (lockProgress != null) lockProgress = "$done of $total" } },
                stop = { lockStop.get() },
            )
            when (result) {
                is com.atlvscw.slivernotes.note.LockConvert.Result.Locked -> {
                    notePassword = password
                    // Its Home screen widgets show the lock from now on, not the first page.
                    com.atlvscw.slivernotes.widget.NoteWidget.noteChanged(context, docId)
                }
                is com.atlvscw.slivernotes.note.LockConvert.Result.Failed -> toast(result.message)
                else -> Unit
            }
            lockProgress = null
            openTry++
        }
    }

    // "Unlock note" (item 735), lockNote the other way: the note is saved and closed, its file
    // is made into one with no lock and checked piece by piece, and the note opens again with no
    // password. If anything fails the file is as it was and the note opens again, still locked.
    fun unlockNote(password: String) {
        val s = session ?: return
        if (lockProgress != null || saving || s.readOnly || !s.locked || password.isEmpty()) return
        typeEdit?.end()
        lockStop.set(false)
        lockProgressTitle = "Unlocking note"
        lockProgress = "Saving"
        scope.launch {
            pictureEdit?.audio?.finish()
            if (s.hasChanges()) {
                when (val r = s.repack()) {
                    is RepackResult.SavedAsCopy -> toast(r.message)
                    is RepackResult.Failed -> toast(r.message)
                    else -> Unit
                }
            }
            // Not saved, or saved under another name: nothing is unlocked.
            if (s.hasChanges() || s.docId != docId) {
                lockProgress = null
                return@launch
            }
            session = null
            s.close()
            InkPages.closed(s.inkKey)
            InkHistory.closed(s.inkKey)
            PageThumbs.closed(s.inkKey)
            val result = com.atlvscw.slivernotes.note.LockConvert.unlock(
                context, tree, docId, parentDocId, password,
                onPiece = { done, total -> scope.launch { if (lockProgress != null) lockProgress = "$done of $total" } },
                stop = { lockStop.get() },
            )
            when (result) {
                is com.atlvscw.slivernotes.note.LockConvert.Result.Unlocked -> {
                    notePassword = null
                    OpenLockedNote.forget()
                    // Its Home screen widgets show the first page again, not the lock.
                    com.atlvscw.slivernotes.widget.NoteWidget.noteChanged(context, docId)
                }
                is com.atlvscw.slivernotes.note.LockConvert.Result.Failed -> toast(result.message)
                else -> Unit
            }
            lockProgress = null
            openTry++
        }
    }

    // "Change password" (item 735): the note stays open. Its key is put under the new password
    // and the note is saved at once, so the file opens with the new one from then on.
    fun changeNotePassword(old: String, new: String) {
        val s = session ?: return
        if (lockBoxBusy || lockProgress != null || saving || s.readOnly || !s.locked) return
        typeEdit?.end()
        lockBoxBusy = true
        scope.launch {
            val changed = try {
                s.changePassword(old, new)
            } catch (e: Exception) {
                false
            }
            if (!changed) {
                lockBoxWrong = true
                lockBoxBusy = false
                return@launch
            }
            notePassword = new
            OpenLockedNote.keep(tree, docId, new)
            when (val r = s.repack()) {
                is RepackResult.SavedAsCopy -> toast(r.message)
                is RepackResult.Failed -> toast(r.message)
                else -> toast("Password changed")
            }
            lockBoxBusy = false
            lockBoxWrong = false
            changeBox = false
            moreMenu = false
        }
    }

    // Back saves and leaves (item 4). With changes, the arrow turns into the save symbol while the
    // file is written and checked; with none, the note closes right away.
    // [after] runs once the note is saved and closed, before the screen goes (Delete, item 84).
    fun leave(after: (suspend (NoteSession) -> Unit)? = null) {
        if (saving || lockProgress != null) return
        // Leaving a locked note: its password is no longer kept (item 735).
        OpenLockedNote.forget()
        val s = session ?: return onClose()
        // What is being typed goes onto its page before the note is saved (hard rule A2).
        typeEdit?.end()
        scope.launch {
            // A recording still going is stopped and saved into the note first (item 101).
            pictureEdit?.audio?.finish()
            if (s.hasChanges()) {
                saving = true
                when (val r = s.repack()) {
                    is RepackResult.SavedAsCopy -> toast(r.message)
                    is RepackResult.Failed -> toast(r.message)
                    else -> Unit
                }
            }
            s.close()
            InkPages.closed(s.inkKey)
            InkHistory.closed(s.inkKey)
            PageThumbs.closed(s.inkKey)
            // Its Home screen widgets show the first page as it is now (item 66).
            com.atlvscw.slivernotes.widget.NoteWidget.noteChanged(context, s.docId)
            after?.invoke(s)
            onClose()
        }
    }
    BackHandler { leave() }
    // A .sliver file opened from a file manager while this note is open: this note saves and
    // closes exactly as Back does, then the other note opens (Appendix B section 2 rule 1).
    LaunchedEffect(leaveNow, session) {
        if (leaveNow && session != null) {
            finishTitle()
            leave()
        }
    }
    // Back first leaves full screen (item 4: Back closes what is open before leaving).
    BackHandler(enabled = fullScreen) { fullScreen = false }
    // Back first closes the title editing and saves it (items 4, 111).
    BackHandler(enabled = editingTitle) { finishTitle() }

    val frame = if (dark) SliverColors.HomeDark else SliverColors.HomeLight
    Box(modifier = Modifier.fillMaxSize().background(frame).safeDrawingPadding().onGloballyPositioned { origin = it.positionInRoot() }) {
    // The one hidden box the keyboard types into (the designer): here once for the whole note,
    // outside the pages, never seen or touched.
    if (typeEdit != null) androidx.compose.runtime.key(typeEdit) { TypingReceiver(typeEdit) }
    Column(modifier = Modifier.fillMaxSize()) {
        if (!fullScreen) TopBar(
            title = shownTitle,
            titleFont = rememberSavedNameFont(shownTitleFont),
            // While renaming, the color the new title will get.
            ownTitleColor = if (editingTitle) NameDefaults.color ?: shownTitleColor else shownTitleColor,
            saving = saving,
            dark = dark,
            onBack = { if (editingTitle) finishTitle() else leave() },
            editing = editingTitle,
            titleText = titleText,
            onTitleText = { titleText = it.copy(text = cleanName(it.text)) },
            onTitleTap = {
                if (session != null && !readOnly && !saving) {
                    titleText = TextFieldValue(shownTitle, selection = TextRange(shownTitle.length))
                    editingTitle = true
                }
            },
            onTitleDone = { finishTitle() },
            readMode = readMode,
            onReadMode = {
                readMode = !readMode
                tool = null
                eraserPanel = false
                penPanel = false
                lassoPanel = false
                wcPanel = false
                hlPanel = false
                tapePanel = false
                laserPanel = false
                lassoEdit?.clear()
            },
            // Insert, Page panel and More open their menus and panel later in phase 2. The Page
            // panel button already turns Page lock off (item 78).
            // Insert (item 90): opens the menu; not in read mode or a read-only note.
            onPlusPlaced = { plusRect = it },
            onInsert = {
                if (session != null && !readMode && session?.readOnly == false) {
                    insertMenu = !insertMenu
                    eraserPanel = false
                    penPanel = false
                    hlPanel = false
                    tapePanel = false
                    laserPanel = false
                }
            },
            // The Page panel button opens and closes the page panel (item 88) and turns Page lock off (item 78).
            onPagePanel = {
                pageLock = false
                pagePanel = !pagePanel
                pageDrag.endSelect()
            },
            pagePanelOn = pagePanel,
            onFullScreen = { fullScreen = true },
            // More (item 84): opens the menu.
            onMore = {
                if (session != null) {
                    moreMenu = !moreMenu
                    insertMenu = false
                    eraserPanel = false
                    penPanel = false
                    hlPanel = false
                    tapePanel = false
                    laserPanel = false
                }
            },
        )
        Box(modifier = Modifier.onGloballyPositioned { toolbarBottom = it.boundsInRoot().bottom }) {
        NoteToolbar(
            dark = dark,
            tool = tool,
            straighten = straighten,
            pageLock = pageLock,
            finger = finger,
            canUndo = history?.canUndo == true,
            canRedo = history?.canRedo == true,
            fullScreen = fullScreen,
            penColor = penTint,
            highlighterColor = hlTint,
            order = toolbarOrder,
            hidden = toolbarHidden,
            // The reading bookmark (the designer): always on the toolbar, Read only or not (the designer: "show up
            // even when the read-only button is not pressed"); it marks the page nearest the middle of
            // the screen (the current page). No pop-up notes for it (the designer).
            bookmarkShown = session?.readOnly == false,
            bookmarked = remember(pagesVersion, currentPageId, session) {
                session?.pages?.firstOrNull { it.id == currentPageId }?.bookmarked == true
            },
            onBookmark = { under ->
                bookmarkMenu = under
            },
            // The calculator: a tap opens it, again closes it; in read mode too,
            // since it changes nothing in the note.
            // Stickers: a tap opens the panel, again closes it. Not in read mode.
            stickersOpen = stickerPanel,
            onStickers = { under ->
                val was = stickerPanel
                toolbarTap(under) {
                    penPanel = false
                    eraserPanel = false
                    lassoPanel = false
                    wcPanel = false
                    hlPanel = false
                    tapePanel = false
                    laserPanel = false
                    stickerUnder = under
                    stickerPanel = !was
                    null
                }
            },
            calculatorOpen = calcOpen,
            onCalculator = { under ->
                stickerPanel = false
                laser.clear()
                penPanel = false
                eraserPanel = false
                lassoPanel = false
                wcPanel = false
                hlPanel = false
                tapePanel = false
                laserPanel = false
                calcUnder = under
                calcOpen = !calcOpen
            },
            onBookmarkLong = {
                // Long-press removes the bookmark at once (the designer).
                val s = session
                val id = currentPageId ?: s?.pages?.firstOrNull()?.id
                if (s != null && id != null) {
                    if (s.pages.firstOrNull { it.id == id }?.bookmarked == true) {
                        scope.launch { if (s.setBookmarked(id, false)) pagesVersion++ }
                    }
                }
            },
            onTool = { picked, under ->
                toolbarTap(under) {
                    // One tap picks the tool; tapping the tool already on opens its panel, and
                    // again closes it (item 76). The other panels come later in phase 2.
                    if (tool != picked) {
                        tool = picked
                        eraserPanel = false
                        penPanel = false
                        lassoPanel = false
                        wcPanel = false
                        hlPanel = false
                        tapePanel = false
                        laserPanel = false
                        // The first tap on Keyboard turns typing on with the bar closed (item 70).
                        formatBar = false
                        barBox = null
                        // Another tool ends the lasso's selection (item 39).
                        lassoEdit?.clear()
                    } else if (picked == NoteTool.Keyboard) {
                        // Tapping Keyboard again opens the formatting bar, and again closes it (item 70).
                        formatBar = !formatBar
                        if (!formatBar) barBox = null
                    } else if (picked == NoteTool.Highlighter) {
                        hlUnder = under
                        hlPanel = !hlPanel
                    } else if (picked == NoteTool.WidthColor) {
                        wcUnder = under
                        wcPanel = !wcPanel
                    } else if (picked == NoteTool.Lasso) {
                        lassoUnder = under
                        lassoPanel = !lassoPanel
                    } else if (picked == NoteTool.Eraser) {
                        eraserUnder = under
                        eraserPanel = !eraserPanel
                    } else if (picked == NoteTool.Pen) {
                        penUnder = under
                        penPanel = !penPanel
                    } else if (picked == NoteTool.Tape) {
                        tapeUnder = under
                        tapePanel = !tapePanel
                    } else if (picked == NoteTool.Laser) {
                        laserUnder = under
                        laserPanel = !laserPanel
                    }
                    // No hint for the Keyboard tool: it covered the formatting bar (the designer).
                    null
                }
            },
            onStraighten = { under ->
                toolbarTap(under) {
                    straighten = !straighten
                    settings.straightenLines = straighten
                    if (straighten) "Lined draw" else "Free draw"
                }
            },
            onUndo = { under ->
                toolbarTap(under) {
                    val s = session
                    pictureEdit?.clear()
                    lassoEdit?.clear()
                    // What was typed since the last pause is its own step, taken back first.
                    typeEdit?.flush()
                    if (s != null && !s.readOnly && history?.undo(s, scope) == true) null else "Nothing to undo"
                }
            },
            onRedo = { under ->
                toolbarTap(under) {
                    val s = session
                    pictureEdit?.clear()
                    lassoEdit?.clear()
                    typeEdit?.flush()
                    if (s != null && !s.readOnly && history?.redo(s, scope) == true) null else "Nothing to redo"
                }
            },
            onPageLock = { under ->
                toolbarTap(under, allowedInReadMode = true) {
                    pageLock = !pageLock
                    if (pageLock) "Page lock on: page cannot move" else "Page lock off"
                }
            },
            onFinger = { under ->
                toolbarTap(under) {
                    finger = !finger
                    settings.fingerDrawing = finger
                    if (finger) "Finger drawing on" else "Finger drawing off: only the pen draws"
                }
            },
            // The Customize toolbar screen (item 82) comes later in phase 2.
            onCustomize = { under ->
                toolbarTap(under) {
                    penPanel = false
                    eraserPanel = false
                    customize = true
                    null
                }
            },
            onExitFullScreen = { fullScreen = false },
        )
        }
        // Selecting words opens the formatting bar if it is closed, never the clipboard menu
        // (the designer).
        val wordsSelected = typeEdit?.active?.let { it.selStart != it.selEnd } == true
        LaunchedEffect(wordsSelected) {
            if (wordsSelected && tool == NoteTool.Keyboard) formatBar = true
        }
        // The formatting bar, right under the toolbar (item 70; sheet 25). Its X closes it.
        if (formatBar && tool == NoteTool.Keyboard && !readMode && session != null) {
            FormatBar(
                open = barBox,
                keyboardOff = keyboardOff,
                // Read here, so the bar's lit buttons follow the cursor and the selected words.
                shown = typeEdit?.shown(),
                align = typeEdit?.alignment(),
                bullets = typeEdit?.bullets() == true,
                numbering = typeEdit?.numbering() == true,
                checklist = typeEdit?.checklist() == true,
                onClose = {
                    formatBar = false
                    barBox = null
                },
                onButton = { button ->
                    when (button) {
                        // A box under the bar: its button opens it, and closes it again.
                        FormatButton.Margins, FormatButton.Font, FormatButton.Size, FormatButton.TextColor,
                        FormatButton.Clipboard, FormatButton.Alignment -> {
                            barBox = if (barBox == button) null else button
                        }
                        // The on-screen keyboard off or on, remembered by the app.
                        FormatButton.Keyboard -> {
                            keyboardOff = !keyboardOff
                            settings.softKeyboardOff = keyboardOff
                        }
                        FormatButton.Bold -> { typeEdit?.toggle(Mark.Bold) }
                        FormatButton.Italic -> { typeEdit?.toggle(Mark.Italic) }
                        FormatButton.Underline -> { typeEdit?.toggle(Mark.Underline) }
                        FormatButton.Strikethrough -> { typeEdit?.toggle(Mark.Strike) }
                        FormatButton.Indent -> { typeEdit?.indent(1) }
                        FormatButton.Outdent -> { typeEdit?.indent(-1) }
                        FormatButton.Bullets -> { typeEdit?.bullets(toggle = true) }
                        FormatButton.Numbering -> { typeEdit?.numbering(toggle = true) }
                        FormatButton.Checklist -> { typeEdit?.checklist(toggle = true) }
                        // Not built yet.
                        else -> {}
                    }
                },
            )
        }
        session?.let { s ->
            Row(modifier = Modifier.fillMaxSize()) {
            // The page panel on the left of the pages (item 88), not in full screen. On the Right
            // layout (item 58) it is on their right: the same piece, put down after the pages.
            val pagePanelPiece: @Composable () -> Unit = {
            if (pagePanel && !fullScreen) {
                PagePanel(
                    session = s,
                    version = pagesVersion,
                    currentPageId = currentPageId,
                    canEdit = !readMode && !s.readOnly,
                    drag = pageDrag,
                    // A tap on a page (the designer): the ring moves to it at once, and the page
                    // goes to the middle of the screen.
                    onJump = {
                        currentPageId = it
                        jumpCenter = true
                        jumpTo = it
                    },
                    onAddEnd = {
                        scope.launch {
                            val id = s.addBlankPageAtEnd() ?: return@launch
                            pagesVersion++
                            jumpTo = id
                        }
                    },
                    onAddAfter = { after ->
                        scope.launch {
                            if (s.addBlankPagesAfter(after, 1).isNotEmpty()) pagesVersion++
                        }
                    },
                    onAskDelete = { id, y ->
                        // The panel starts under the toolbar; y is from the panel's top.
                        deletePageSpot = BoxSpot.BesidePanel((toolbarBottom - origin.y).roundToInt() + y)
                        deletePageIds = listOf(id)
                    },
                    onBookmark = { id, on ->
                        scope.launch { if (s.setBookmarked(id, on)) pagesVersion++ }
                    },
                    // No "Page moved" message (the designer: not needed, and it stayed too long).
                    onMoved = { pagesVersion++ },
                )
            }
            }
            if (LayoutSide.left) pagePanelPiece()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    // A tap anywhere outside the title saves it; the touch still scrolls the pages.
                    .pointerInput(editingTitle) {
                        if (!editingTitle) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            finishTitle()
                        }
                    }
                    // In the page panel's select mode, one touch on the open page ends select
                    // mode and does nothing else: it neither draws nor scrolls (88.2).
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (!pageDrag.selecting) return@awaitEachGesture
                            pageDrag.endSelect()
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    // A touch on the page closes the Eraser panel, and that is all it does (the designer):
                    // it erases nothing and moves nothing. The whole touch is used
                    // up here. The Eraser panel's own copy of the Pen panel's handler.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (!eraserPanel) return@awaitEachGesture
                            eraserPanel = false
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    // A touch on the page closes the Pen panel, and that is all it does (the designer):
                    // it leaves no ink and moves nothing. The whole touch is used up
                    // here.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (!penPanel && !lassoPanel && !wcPanel && !hlPanel && !tapePanel && !laserPanel && !stickerPanel) return@awaitEachGesture
                            // The sticker panel too.
                            stickerPanel = false
                            penPanel = false
                            lassoPanel = false
                            wcPanel = false
                            hlPanel = false
                            // The Tape panel too (item 100; the designer).
                            tapePanel = false
                            // And the Laser pointer panel (item 79; the designer).
                            laserPanel = false
                            // Not the calculator: a tap off it leaves it open (the designer).
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    // A touch on the page outside the box under the formatting bar (Margins,
                    // Font, Size, Text color) closes the box, and that is all it does (the designer):
                    // it starts no typing and moves nothing. The whole touch is
                    // used up here. A touch on the box itself is left alone. The bar boxes' own
                    // copy of the Pen panel's handler.
                    .onGloballyPositioned { pagesOrigin = it.positionInRoot() }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (barBox == null) return@awaitEachGesture
                            if (barBoxBounds.contains(down.position + pagesOrigin)) return@awaitEachGesture
                            barBox = null
                            down.consume()
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    },
            ) {
                // Pinch zoom and the zoom pill (items 10, 83): 50% to 600% upright, 60% to 600% on its side.
                // Scroll direction (item 93): the zoom starts afresh when it changes.
                val zoom = remember(s, s.horizontal) { ZoomState(if (s.horizontal) s.viewZoomAcross else s.viewZoom).also { it.across = s.horizontal } }
                val upright = LocalConfiguration.current.let { it.screenHeightDp >= it.screenWidthDp }
                LaunchedEffect(zoom, upright) {
                    zoom.min = if (upright) 0.5f else 0.6f
                    zoom.fit()
                }
                val pillScope = rememberCoroutineScope()
                // While Paste waits for its tap, no tool draws or erases: the tap is the paste.
                val pasting = pictureEdit?.pasteArmed == true
                androidx.compose.runtime.key(s.horizontal) { Pages(
                    s,
                    locked = pageLock,
                    setup = PenSetup(
                        // The Ballpoint, the Fountain and Calligraphy draw, not while the Pen
                        // panel is open: the touch that closes it leaves no ink (item 113.3).
                        pen = tool == NoteTool.Pen && !readMode && !s.readOnly && !penPanel && !pasting,
                        // With the Pen or the Eraser picked, the pen on the page never scrolls;
                        // when it does not draw (the Eraser, a pen not built yet) it does nothing
                        // (the designer). With no tool, another tool, read mode or a read-only
                        // note, the pen scrolls as before.
                        // The eraser, not while the Eraser panel is
                        // open: the touch that closes it erases nothing (item 113.3).
                        eraser = tool == NoteTool.Eraser && !readMode && !s.readOnly && !eraserPanel && !pasting,
                        // Nor does the side button erase with the touch that closes a panel, or
                        // in typing or read mode (item 16).
                        sideErase = tool != NoteTool.Keyboard && !readMode && !s.readOnly && !eraserPanel && !penPanel && !hlPanel && !pasting,
                        holdsPen = (tool == NoteTool.Pen || tool == NoteTool.Highlighter || tool == NoteTool.Eraser || tool == NoteTool.Lasso || tool == NoteTool.WidthColor || tool == NoteTool.Tape ||
                            tool == NoteTool.Laser) &&
                            !readMode && !s.readOnly && !pasting,
                        fingerDraws = finger && !pasting,
                        straighten = straighten,
                        // The Lasso, not while its panel is open: the touch that closes it selects nothing.
                        lasso = tool == NoteTool.Lasso && !readMode && !s.readOnly && !lassoPanel && !pasting,
                        widthColor = tool == NoteTool.WidthColor && !readMode && !s.readOnly && !wcPanel && !pasting,
                        // The Highlighter tool (item 15), not while its panel is open.
                        highlighter = tool == NoteTool.Highlighter && !readMode && !s.readOnly && !hlPanel && !pasting,
                        // The Tape tool (item 100), not while its panel is open.
                        tape = tool == NoteTool.Tape && !readMode && !s.readOnly && !tapePanel && !pasting,
                    ),
                    settings = settings,
                    onCurrentPage = { currentPageId = it },
                    version = pagesVersion,
                    jumpTo = jumpTo,
                    jumpCenter = jumpCenter,
                    onJumped = {
                        jumpTo = null
                        jumpCenter = false
                    },
                    followTo = followTo,
                    onFollowed = { followTo = null },
                    // Pull up to add a page (item 88.8): not in read mode or a read-only note.
                    canAddPage = !readMode && !s.readOnly,
                    onPageAdded = { pagesVersion++ },
                    zoom = zoom,
                    pictures = pictureEdit,
                    lasso = lassoEdit,
                    widthColor = widthColorEdit,
                    // Typing (item 69): a tap on the page with the Keyboard tool on, finger or
                    // pen; not in read mode, a read-only note, or while Paste waits for its tap.
                    typing = typeEdit,
                    typeOn = tool == NoteTool.Keyboard && !readMode && !s.readOnly && !pasting,
                    // The Laser pointer (item 79), not while its panel is open. It changes nothing
                    // in the note, so it works in a read-only note too.
                    laser = laser,
                    laserOn = tool == NoteTool.Laser && !readMode && !laserPanel && !pasting,
                    // The Paste bubble's long-press: a finger with Finger drawing off,
                    // or the pen with the keyboard tool; not in read mode. The finger works with
                    // any tool, the Lasso too (the designer).
                    pasteHold = { type ->
                        !readMode && !s.readOnly && when (type) {
                            PointerType.Touch -> !finger
                            // A touch of no known kind (another app's pointer) never draws,
                            // so it holds for Paste as a finger does (item 582).
                            PointerType.Unknown -> true
                            PointerType.Stylus -> tool == NoteTool.Keyboard
                            else -> false
                        }
                    },
                ) }
                // The box under the formatting bar, right under it (item 70).
                val openBox = barBox
                if (formatBar && openBox != null && tool == NoteTool.Keyboard && !readMode && !s.readOnly) {
                    // On the Right layout (item 58) each box is under its button's mirrored place.
                    val boxPlace = Modifier.align(sided(Alignment.TopStart)).zIndex(2f)
                    when (openBox) {
                        FormatButton.Margins -> {
                          // The word count: the pages' typed text is counted aside, and
                          // the block being typed into is counted as typed now, so the number
                          // follows the typing.
                          val typingNow = typeEdit?.active
                          val skip = typingNow?.segs?.map { it.pageId to it.itemId }?.toSet() ?: emptySet()
                          var counted by remember(s) { mutableStateOf<Pair<Set<Pair<String, Long>>, Int>?>(null) }
                          // The count last shown, kept while the pages are counted again.
                          val lastWords = remember(s) { IntArray(1) { -1 } }
                          LaunchedEffect(s, pagesVersion, skip) {
                              counted = skip to com.atlvscw.slivernotes.note.ExportRun.wordCount(s, skip)
                          }
                          val words = counted?.takeIf { it.first == skip }?.let { c ->
                              (c.second + (typingNow?.let { com.atlvscw.slivernotes.note.ExportRun.wordsIn(it.rich.text) } ?: 0))
                                  .also { lastWords[0] = it }
                          } ?: lastWords[0].takeIf { it >= 0 }
                          MarginsBox(
                            words = words,
                            setup = s.pageSetup,
                            onChange = { setup ->
                                // Typing under way is saved first; the pages are then drawn again
                                // with the new setup, and so are the page panel's thumbnails.
                                typeEdit?.end()
                                s.changePageSetup(setup)
                                PageThumbs.closed(s.inkKey)
                                pagesVersion++
                            },
                            // The paragraph the cursor is in, or the selected ones; typing goes on.
                            hanging = typeEdit?.hanging(),
                            onHanging = { on -> typeEdit?.setHanging(on) },
                            onClose = { barBox = null },
                            modifier = boxPlace.sidedPadding(start = 61.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                          )
                        }
                        FormatButton.Font -> FontBox(
                            picked = typeEdit?.shown()?.font ?: "",
                            onPick = { id -> typeEdit?.pick(font = id) },
                            onClose = { barBox = null },
                            modifier = boxPlace.sidedPadding(start = 142.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                        )
                        FormatButton.Size -> SizeBox(
                            size = typeEdit?.shown()?.size?.roundToInt() ?: 12,
                            onSize = { size -> typeEdit?.pick(size = size) },
                            onClose = { barBox = null },
                            modifier = boxPlace.sidedPadding(start = 187.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                        )
                        FormatButton.TextColor -> TextColorBox(
                            color = typeEdit?.shown()?.color ?: 0xFF000000.toInt(),
                            onColor = { color -> typeEdit?.pick(color = color) },
                            onWheel = { textWheel = true },
                            onClose = { barBox = null },
                            modifier = boxPlace.sidedPadding(start = 233.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                        )
                        // Right under the clipboard button, the third on the bar.
                        FormatButton.Clipboard -> ClipboardMenu(
                            onPick = { action ->
                                typeEdit?.clipboard(action)
                                barBox = null
                            },
                            modifier = boxPlace.sidedPadding(start = 102.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                        )
                        // Right under the Alignment button, the eleventh on the bar.
                        FormatButton.Alignment -> AlignMenu(
                            onPick = { way ->
                                typeEdit?.setAlignment(way)
                                barBox = null
                            },
                            modifier = boxPlace.sidedPadding(start = 425.dp, top = 6.dp)
                                .onGloballyPositioned { barBoxBounds = it.boundsInRoot() },
                        )
                        else -> Unit
                    }
                }
                // Not with Page lock on: the page cannot zoom (item 83).
                if (!pageLock) {
                    ZoomPill(zoom, Modifier.align(sided(Alignment.TopEnd))) {
                        pillScope.launch {
                            zoom.glideTo(1f)
                            s.setZoom(zoom.zoom)
                        }
                    }
                    // The scroll bar (item 112): not with Page lock on either, the page cannot move.
                    // Horizontal (item 93): along the bottom.
                    if (s.horizontal) NoteScrollBarAcross(zoom, s, pagesVersion, dark) else NoteScrollBar(zoom, s, pagesVersion, dark)
                }
            }
            if (!LayoutSide.left) pagePanelPiece()
            }
        }
    }
    if (stickerPanel && !readMode && session?.readOnly == false) {
        StickerPanel(
            under = stickerUnder,
            origin = origin,
            onAdd = {
                // Android's file picker, so any folder can be browsed (the designer); several can
                // be picked. Insert, Image keeps the gallery chooser.
                pickStickers.launch(
                    android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        .setType("image/*")
                        .putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true),
                )
            },
            drag = stickerDrag,
            onPlace = { files ->
                stickerPanel = false
                placeStickers(files)
            },
            onDrop = { file, at ->
                stickerPanel = false
                placeStickers(listOf(file), at)
            },
            onClose = { stickerPanel = false },
        )
    }
    if (calcOpen) {
        CalculatorPanel(
            settings = settings,
            under = calcUnder,
            origin = origin,
            onClose = { calcOpen = false },
        )
    }
    if (laserPanel && tool == NoteTool.Laser && !readMode) {
        LaserPanel(
            settings = settings,
            under = laserUnder,
            origin = origin,
            onClose = { laserPanel = false },
        )
    }
    if (tapePanel && tool == NoteTool.Tape && !readMode) {
        TapePanel(
            settings = settings,
            edit = pictureEdit?.tape,
            under = tapeUnder,
            origin = origin,
            onEyedropper = {
                tapePanel = false
                tapeEyedropper = false
            },
            onWheel = {
                tapePanel = false
                tapePicker = -1
            },
            onClose = { tapePanel = false },
        )
    }
    tapePicker?.let { from ->
        val old = settings.tapeColor
        ColorPicker(
            setName = ColorStore.PEN,
            old = old,
            start = if (from == -1) old else from,
            onEyedropper = {
                tapePicker = null
                tapeEyedropper = true
            },
            onDone = { c ->
                settings.tapeColor = c
                ColorStore.use(context, ColorStore.PEN, c)
                tapePicker = null
                tapePanel = true
            },
            onCancel = {
                tapePicker = null
                tapePanel = true
            },
        )
    }
    tapeEyedropper?.let { forPicker ->
        EyedropperLayer(
            onPicked = { c ->
                tapeEyedropper = null
                if (forPicker) {
                    tapePicker = c
                } else {
                    settings.tapeColor = c
                    ColorStore.use(context, ColorStore.PEN, c)
                    tapePanel = true
                }
            },
            onCancel = {
                tapeEyedropper = null
                if (forPicker) tapePicker = -1 else tapePanel = true
            },
        )
    }
    if (hlPanel && tool == NoteTool.Highlighter && !readMode) {
        HighlighterPanel(
            settings = settings,
            under = hlUnder,
            origin = origin,
            onLook = { hlTint = Color(settings.penColor(settings.highlighterTip)) },
            onEyedropper = {
                hlPanel = false
                hlEyedropper = false
            },
            onWheel = {
                hlPanel = false
                hlPicker = -1
            },
            onClose = { hlPanel = false },
        )
    }
    hlPicker?.let { from ->
        val old = settings.penColor(settings.highlighterTip)
        ColorPicker(
            setName = ColorStore.PEN,
            old = old,
            start = if (from == -1) old else from,
            onEyedropper = {
                hlPicker = null
                hlEyedropper = true
            },
            onDone = { c ->
                settings.setPenColor(settings.highlighterTip, c)
                ColorStore.use(context, ColorStore.PEN, c)
                hlTint = Color(c)
                hlPicker = null
                hlPanel = true
            },
            onCancel = {
                hlPicker = null
                hlPanel = true
            },
        )
    }
    // The text color's color wheel (item 70): the picked color goes to the selected words, or
    // becomes the note's typing color. No eyedropper.
    if (textWheel) {
        ColorPicker(
            setName = ColorStore.PEN,
            old = typeEdit?.shown()?.color ?: 0xFF000000.toInt(),
            onEyedropper = null,
            onDone = { c ->
                ColorStore.use(context, ColorStore.PEN, c)
                typeEdit?.pick(color = c or 0xFF000000.toInt())
                textWheel = false
            },
            onCancel = { textWheel = false },
        )
    }
    hlEyedropper?.let { forPicker ->
        EyedropperLayer(
            onPicked = { c ->
                hlEyedropper = null
                if (forPicker) {
                    hlPicker = c
                } else {
                    settings.setPenColor(settings.highlighterTip, c)
                    ColorStore.use(context, ColorStore.PEN, c)
                    hlTint = Color(c)
                    hlPanel = true
                }
            },
            onCancel = {
                hlEyedropper = null
                if (forPicker) hlPicker = -1 else hlPanel = true
            },
        )
    }
    if (wcPanel && tool == NoteTool.WidthColor && !readMode) {
        WidthColorPanel(
            settings = settings,
            under = wcUnder,
            origin = origin,
            onEyedropper = {
                wcPanel = false
                wcEyedropper = false
            },
            onWheel = {
                wcPanel = false
                wcPicker = -1
            },
            onClose = { wcPanel = false },
        )
    }
    wcPicker?.let { from ->
        val old = settings.widthColorColor
        ColorPicker(
            setName = ColorStore.PEN,
            old = old,
            start = if (from == -1) old else from,
            onEyedropper = {
                wcPicker = null
                wcEyedropper = true
            },
            onDone = { c ->
                settings.widthColorColor = c
                ColorStore.use(context, ColorStore.PEN, c)
                wcPicker = null
                wcPanel = true
            },
            onCancel = {
                wcPicker = null
                wcPanel = true
            },
        )
    }
    wcEyedropper?.let { forPicker ->
        EyedropperLayer(
            onPicked = { c ->
                wcEyedropper = null
                if (forPicker) {
                    wcPicker = c
                } else {
                    settings.widthColorColor = c
                    ColorStore.use(context, ColorStore.PEN, c)
                    wcPanel = true
                }
            },
            onCancel = {
                wcEyedropper = null
                if (forPicker) wcPicker = -1 else wcPanel = true
            },
        )
    }
    // Change style (item 35; the designer): opened from the lasso menu; starts at the first
    // stroke it changes. A selection with none of those pens says so and closes it.
    val cs = lassoEdit
    LaunchedEffect(cs?.styling) {
        if (cs != null && cs.styling) {
            val start = cs.styleStart(InkShapes.ptPerDp)
            if (start == null) {
                cs.styling = false
                Toast.makeText(context, "Change style works on Fountain, Ballpoint, Calligraphy, Highlighter and Marker writing.", Toast.LENGTH_LONG).show()
            } else {
                csLevel = start.first
                csColor = start.second
            }
        }
    }
    if (cs != null && cs.styling && cs.selected != null && !readMode && csPicker == null && csEyedropper == null) {
        ChangeStylePanel(
            box = cs.screenBox,
            origin = origin,
            level = csLevel,
            color = csColor,
            onLevel = {
                csLevel = it
                cs.applyStyle(it, null, InkShapes.ptPerDp)
            },
            onColor = {
                csColor = it
                cs.applyStyle(null, it, InkShapes.ptPerDp)
            },
            onEyedropper = { csEyedropper = false },
            onWheel = { csPicker = -1 },
            onClose = {
                cs.endStyle()
                cs.styling = false
            },
        )
    }
    if (cs != null && cs.styling) {
        csPicker?.let { from ->
            ColorPicker(
                setName = ColorStore.PEN,
                old = csColor,
                start = if (from == -1) csColor else from,
                onEyedropper = {
                    csPicker = null
                    csEyedropper = true
                },
                onDone = { c ->
                    csColor = c
                    ColorStore.use(context, ColorStore.PEN, c)
                    cs.applyStyle(null, c, InkShapes.ptPerDp)
                    csPicker = null
                },
                onCancel = { csPicker = null },
            )
        }
        csEyedropper?.let { forPicker ->
            EyedropperLayer(
                onPicked = { c ->
                    csEyedropper = null
                    if (forPicker) {
                        csPicker = c
                    } else {
                        csColor = c
                        ColorStore.use(context, ColorStore.PEN, c)
                        cs.applyStyle(null, c, InkShapes.ptPerDp)
                    }
                },
                onCancel = {
                    csEyedropper = null
                    if (forPicker) csPicker = -1
                },
            )
        }
    }
    // The Lasso inside an open sticky (the designer; ui/StickyLasso.kt): it is told when the
    // Lasso tool is picked, and its Change style uses the same panel, picker and eyedropper, with
    // its own copy of the wiring above.
    val stickyLasso = pictureEdit?.stickies?.lasso
    val lassoPicked = tool == NoteTool.Lasso && !readMode && session?.readOnly == false
    SideEffect {
        pictureEdit?.stickies?.lassoTool = lassoPicked
        // Handwriting goes between the page and an open sticky by the two lassos (the designer).
        pictureEdit?.stickies?.pageLasso = lassoEdit
        lassoEdit?.stickies = pictureEdit?.stickies
    }
    LaunchedEffect(stickyLasso?.styling) {
        if (stickyLasso != null && stickyLasso.styling) {
            val start = stickyLasso.styleStart(InkShapes.ptPerDp)
            if (start == null) {
                stickyLasso.styling = false
            } else {
                csLevel = start.first
                csColor = start.second
            }
        }
    }
    if (stickyLasso != null && stickyLasso.styling && stickyLasso.selected != null && !readMode && csPicker == null && csEyedropper == null) {
        ChangeStylePanel(
            box = stickyLasso.screenBox,
            origin = origin,
            level = csLevel,
            color = csColor,
            onLevel = {
                csLevel = it
                stickyLasso.applyStyle(it, null, InkShapes.ptPerDp)
            },
            onColor = {
                csColor = it
                stickyLasso.applyStyle(null, it, InkShapes.ptPerDp)
            },
            onEyedropper = { csEyedropper = false },
            onWheel = { csPicker = -1 },
            onClose = {
                stickyLasso.endStyle()
                stickyLasso.styling = false
            },
        )
    }
    if (stickyLasso != null && stickyLasso.styling) {
        csPicker?.let { from ->
            ColorPicker(
                setName = ColorStore.PEN,
                old = csColor,
                start = if (from == -1) csColor else from,
                onEyedropper = {
                    csPicker = null
                    csEyedropper = true
                },
                onDone = { c ->
                    csColor = c
                    ColorStore.use(context, ColorStore.PEN, c)
                    stickyLasso.applyStyle(null, c, InkShapes.ptPerDp)
                    csPicker = null
                },
                onCancel = { csPicker = null },
            )
        }
        csEyedropper?.let { forPicker ->
            EyedropperLayer(
                onPicked = { c ->
                    csEyedropper = null
                    if (forPicker) {
                        csPicker = c
                    } else {
                        csColor = c
                        ColorStore.use(context, ColorStore.PEN, c)
                        stickyLasso.applyStyle(null, c, InkShapes.ptPerDp)
                    }
                },
                onCancel = {
                    csEyedropper = null
                    if (forPicker) csPicker = -1
                },
            )
        }
    }
    if (lassoPanel && tool == NoteTool.Lasso && !readMode) {
        val st = settings
        LassoPanel(settings = st, under = lassoUnder, origin = origin, onClose = { lassoPanel = false })
    }
    if (eraserPanel && tool == NoteTool.Eraser && !readMode) {
        EraserPanel(
            settings = settings,
            under = eraserUnder,
            origin = origin,
            onClose = { eraserPanel = false },
            onEraseAll = { eraseAll(it) },
        )
    }
    if (penPanel && tool == NoteTool.Pen && !readMode) {
        PenPanel(
            settings = settings,
            under = penUnder,
            origin = origin,
            straighten = straighten,
            // One setting with the toolbar's Straighten lines button (item 75).
            onStraighten = {
                straighten = it
                settings.straightenLines = it
            },
            onLook = { penTint = Color(settings.penColor(settings.lastPen)) },
            onEyedropper = {
                penPanel = false
                eyedropper = false
            },
            onWheel = {
                penPanel = false
                penPicker = -1
            },
            onClose = { penPanel = false },
        )
    }
    penPicker?.let { from ->
        val old = settings.penColor(settings.lastPen)
        ColorPicker(
            setName = ColorStore.PEN,
            old = old,
            start = if (from == -1) old else from,
            onEyedropper = {
                penPicker = null
                eyedropper = true
            },
            onDone = { c ->
                settings.setPenColor(settings.lastPen, c)
                ColorStore.use(context, ColorStore.PEN, c)
                penTint = Color(c)
                penPicker = null
                penPanel = true
            },
            onCancel = {
                penPicker = null
                penPanel = true
            },
        )
    }
    eyedropper?.let { forPicker ->
        EyedropperLayer(
            onPicked = { c ->
                eyedropper = null
                if (forPicker) {
                    // Back in the picker with the color loaded; Done still applies it.
                    penPicker = c
                } else {
                    settings.setPenColor(settings.lastPen, c)
                    ColorStore.use(context, ColorStore.PEN, c)
                    penTint = Color(c)
                    penPanel = true
                }
            },
            onCancel = {
                eyedropper = null
                if (forPicker) penPicker = -1 else penPanel = true
            },
        )
    }
    if (insertMenu) {
        InsertMenu(
            onImage = {
                insertMenu = false
                // ACTION_PICK goes to the gallery apps themselves, with Android's "Just once /
                // Always" question; ACTION_GET_CONTENT opened Android's own photo picker on the designer's
                // tablet (the designer).
                pickImages.launch(
                    android.content.Intent(android.content.Intent.ACTION_PICK)
                        .setDataAndType(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
                        .putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true),
                )
            },
            onPdf = {
                insertMenu = false
                pickPdfs.launch(arrayOf("application/pdf"))
            },
            onPaste = {
                insertMenu = false
                // Copied pages, when they are the newest copy, go right after the page in view
                // (items 90, 91), as one Undo step.
                val pagesClip = com.atlvscw.slivernotes.note.PageClipboard.clip
                val board = context.getSystemService(android.content.ClipboardManager::class.java)
                val androidAt = board?.primaryClipDescription?.takeIf { it.hasMimeType("image/*") }?.timestamp ?: 0L
                val pagesAt = com.atlvscw.slivernotes.note.PageClipboard.copiedAt
                val s = session
                // Handwriting copied with the lasso, when it is the newest copy: it goes in the
                // middle of the page in view, selected (items 34, 90).
                val strokesAt = com.atlvscw.slivernotes.note.StrokeClipboard.copiedAt
                val mid = lassoEdit?.middle?.invoke()
                if (s != null && lassoEdit != null && mid != null && com.atlvscw.slivernotes.note.StrokeClipboard.strokes != null &&
                    strokesAt > pagesAt && strokesAt > com.atlvscw.slivernotes.note.PictureClipboard.copiedAt && strokesAt > androidAt
                ) {
                    val look = s.pages.firstOrNull { it.id == mid.first }?.look
                    if (look != null && !lassoEdit.paste(mid.first, look.width / 2f, mid.second)) toast("This handwriting could not be pasted.")
                } else if (s != null && pagesClip != null && pagesAt > com.atlvscw.slivernotes.note.PictureClipboard.copiedAt && pagesAt > androidAt) {
                    val after = pictureEdit?.middle?.invoke()?.first ?: currentPageId
                    scope.launch {
                        val ids = s.pastePages(after, pagesClip.pages)
                        if (ids == null) {
                            toast("These pages could not be pasted.")
                            return@launch
                        }
                        if (ids.isEmpty()) return@launch
                        InkHistory.of(s).removed(
                            com.atlvscw.slivernotes.note.NoteHistory.PageRemoval(emptyList(), pasted = true, pageIds = ids),
                        )
                        pagesVersion++
                        jumpTo = ids.first()
                    }
                } else {
                    // Paste: "Tap where it goes", then the next tap on a page places it.
                    pictureEdit?.armPaste(context)
                }
            },
            onClose = { insertMenu = false },
            // Sticky note (item 6): a new one in the middle of the screen, selected (the designer).
            onSticky = {
                insertMenu = false
                val s = session
                val mid = pictureEdit?.middle?.invoke()
                val look = mid?.let { m -> s?.pages?.firstOrNull { it.id == m.first }?.look }
                if (s != null && !s.readOnly && mid != null && look != null) {
                    pictureEdit?.stickies?.addNew(mid.first, mid.second, look, Pens.ptPerDp(context))
                }
            },
            // Voice recording (item 101): a Ready strip in the middle of the screen, picked up.
            onVoice = {
                insertMenu = false
                val s = session
                val mid = pictureEdit?.middle?.invoke()
                val look = mid?.let { m -> s?.pages?.firstOrNull { it.id == m.first }?.look }
                if (s != null && !s.readOnly && mid != null && look != null) {
                    pictureEdit?.audio?.addNew(mid.first, mid.second, look, Pens.ptPerDp(context))
                }
            },
            // Audio file (item 102): Android's file picker, audio files only.
            onAudio = {
                insertMenu = false
                if (session?.readOnly == false) {
                    try {
                        pickAudio.launch(arrayOf("audio/*"))
                    } catch (_: Exception) {
                        toast("No app can pick an audio file here.")
                    }
                }
            },
        )
    }
    if (noteStyle) {
        val s = session
        val here = s?.pages?.firstOrNull { it.id == currentPageId } ?: s?.pages?.firstOrNull()
        if (s == null || here == null) {
            noteStyle = false
        } else {
            NoteStyleBox(
                template = here.look.template,
                pageColor = here.look.pageColor,
                lineColor = here.look.lineColor,
                width = here.look.width,
                height = here.look.height,
                onApply = { tpl, page, line, all, size ->
                    noteStyle = false
                    val ids = if (all) s.pages.map { it.id }.toSet() else setOf(here.id)
                    scope.launch {
                        // A picture template (the designer): copied into the note, and the page takes
                        // its shape: the page's width stays and its height follows the picture.
                        val pic = com.atlvscw.slivernotes.storage.Templates.shaOf(tpl)?.let { sha ->
                            com.atlvscw.slivernotes.storage.Templates.list(context).firstOrNull { it.sha == sha }
                        }
                        var useSize = size
                        if (pic != null) {
                            if (!s.addImage(com.atlvscw.slivernotes.storage.Templates.prepared(pic))) return@launch
                            val w = (size?.first ?: here.look.width.toDouble())
                            useSize = w to w * pic.height / pic.width.coerceAtLeast(1)
                        }
                        val kept = s.setNoteStyle(ids, tpl, colorHex(page), colorHex(line), all, useSize, forceSize = pic != null)
                        // The pages show the new look at once (the designer, Build 235: it showed only
                        // after a scroll, or 30 to 60 seconds later).
                        if (kept >= 0) pagesVersion++
                        // The designer: the size changes only on empty pages; one line says why.
                        if (kept == 1 && !all) toast("This page has writing on it, so its size stays.")
                        if (kept > 0 && all) toast("Pages with writing on them keep their size.")
                    }
                },
                onClose = { noteStyle = false },
            )
        }
    }
    eraseProgress?.let { ErasingBox(it) { eraseJob?.cancel() } }
    pdfProgress?.let { AddingPdfBox(it) { pdfJob?.cancel() } }
    if (moreMenu) {
        val s = session
        MoreMenu(
            starred = s?.starred == true,
            // The menu stays open behind a box it opened (the designer).
            onSaveAs = { formatBox = false to null },
            onPrint = {
                moreMenu = false
                if (s != null && !printing) {
                    printing = true
                    ExportRun.print(context, s) { printing = false }
                }
            },
            onShare = { formatBox = true to null },
            onFavorite = {
                moreMenu = false
                if (s != null && !s.readOnly) s.setStarred(!s.starred)
            },
            onAddNoteTo = {
                if (s != null && !s.readOnly) addToHomeAsk = true else moreMenu = false
            },
            onNoteStyle = {
                moreMenu = false
                if (s != null && !s.readOnly) noteStyle = true
            },
            // The box opens beside the menu, which stays open behind it (the designer).
            onScrollDirection = { if (s != null) scrollBox = true },
            locked = s?.locked == true,
            // The Lock note box, or a locked note's small menu, opens beside the menu, which
            // stays open behind it.
            onLock = {
                if (s != null && !s.readOnly) {
                    if (s.locked) lockOptions = true else lockBox = true
                } else {
                    moreMenu = false
                }
            },
            onDelete = {
                // A starred note cannot be deleted; it must be unstarred first (the designer).
                if (s != null && !s.readOnly && !s.starred) {
                    deleteNoteAsk = true
                } else {
                    moreMenu = false
                    if (s != null && !s.readOnly) toast("Starred notes cannot be deleted. Unstar it first.")
                }
            },
            onClose = { moreMenu = false },
        )
    }
    if (scrollBox) {
        val s = session
        if (s == null) {
            scrollBox = false
        } else {
            ScrollDirectionBox(
                horizontal = s.horizontal,
                onPick = { s.pickHorizontal(it) },
                onClose = { scrollBox = false },
            )
        }
    }
    // A locked note (item 735): the Lock note box, the small menu of a locked note, the count
    // while a note is being locked, and the Enter password box before a locked note opens.
    if (lockBox) {
        LockNoteBox(
            onLock = { password ->
                lockBox = false
                moreMenu = false
                lockNote(password)
            },
            onClose = { lockBox = false },
        )
    }
    if (lockOptions) {
        LockOptionsMenu(
            onUnlock = { lockOptions = false; lockBoxWrong = false; unlockBox = true },
            onChange = { lockOptions = false; lockBoxWrong = false; changeBox = true },
            onClose = { lockOptions = false },
        )
    }
    if (unlockBox) {
        UnlockNoteBox(
            wrong = lockBoxWrong,
            busy = lockBoxBusy,
            onUnlock = { password ->
                val s = session
                if (s != null && !lockBoxBusy) {
                    lockBoxBusy = true
                    scope.launch {
                        val right = s.isPassword(password)
                        lockBoxBusy = false
                        if (right) {
                            lockBoxWrong = false
                            unlockBox = false
                            moreMenu = false
                            unlockNote(password)
                        } else {
                            lockBoxWrong = true
                        }
                    }
                }
            },
            onClose = { unlockBox = false },
        )
    }
    if (changeBox) {
        ChangePasswordBox(
            wrong = lockBoxWrong,
            busy = lockBoxBusy,
            onChange = { old, new -> changeNotePassword(old, new) },
            onClose = { changeBox = false },
        )
    }
    lockProgress?.let { SavingBox(lockProgressTitle, it) { lockStop.set(true) } }
    if (passwordAsk) {
        LockPasswordBox(
            wrong = passwordWrong,
            busy = passwordBusy,
            onOpen = { password ->
                passwordBusy = true
                notePassword = password
                openTry++
            },
            onCancel = {
                OpenLockedNote.forget()
                onClose()
            },
            clearOnWrong = true,
        )
    }
    // The recent apps screen shows no picture of a locked note.
    LockedRecents(passwordAsk || session?.locked == true)
    // The .docx properties box: Save goes on to the system's save screen with what it set.
    docxAsk?.let { pages ->
        DocxBox(
            title = session?.title ?: "",
            onSave = { props ->
                docxAsk = null
                docxProps = props
                startExport(ExportRun.Kind.Docx, false, pages.takeIf { it.isNotEmpty() })
            },
            onCancel = { docxAsk = null },
            noteCreated = session?.createdAt,
            noteModified = session?.modifiedAt,
        )
    }
    formatBox?.let { (share, pages) ->
        FormatBox(
            share = share,
            pages = pages != null,
            spot = if (pages != null) BoxSpot.AboveBar else BoxSpot.BesideMore,
            onPdf = {
                formatBox = null
                moreMenu = false
                pageDrag.endSelect()
                startExport(ExportRun.Kind.Pdf, share, pages)
            },
            onPicture = {
                formatBox = null
                moreMenu = false
                pageDrag.endSelect()
                startExport(ExportRun.Kind.Picture, share, pages)
            },
            onDocx = {
                formatBox = null
                moreMenu = false
                pageDrag.endSelect()
                // An empty set stands for the whole note while the properties box is open.
                docxAsk = pages ?: emptySet()
            },
            onText = {
                formatBox = null
                moreMenu = false
                pageDrag.endSelect()
                startExport(ExportRun.Kind.Text, share, pages)
            },
            onMarkdown = {
                formatBox = null
                moreMenu = false
                pageDrag.endSelect()
                startExport(ExportRun.Kind.Markdown, share, pages)
            },
            onClose = { formatBox = null },
        )
    }
    exportProgress?.let { SavingBox(exportTitle, it) { exportJob?.cancel() } }
    // "Delete this note?" with Yes on the left and No on the right (item 84, C.7). Yes saves and
    // closes the note as Back does, moves it to Trash, and goes back to the folder it was in.
    if (deleteNoteAsk) {
        NoteMenuAsk(
            "Delete this note?",
            onYes = {
                    deleteNoteAsk = false
                    moreMenu = false
                    leave { closed ->
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                com.atlvscw.slivernotes.storage.Trash.moveIn(
                                    context, tree, closed.docId, closed.title + com.atlvscw.slivernotes.storage.Library.NOTE_EXTENSION,
                                    false, parentDocId, com.atlvscw.slivernotes.storage.Trash.pathNames(context, tree, parentDocId),
                                )
                                true
                            } catch (e: Exception) {
                                android.util.Log.w("SliverNotes", "A note could not be moved to Trash", e)
                                false
                            }
                        }
                        if (!ok) toast("The note could not be moved to Trash.")
                    }
            },
            onNo = { deleteNoteAsk = false },
        )
    }
    // "Add note to Home screen?" in the note's dark question box, Yes on the left and No on the
    // right (item 66; the designer; the dark colors: the designer). Yes hands off to Android's own prompt.
    if (addToHomeAsk) {
        // The same box and spot as "Delete this note?" (the designer).
        NoteMenuAsk(
            "Add note to Home screen?",
            onYes = {
                    addToHomeAsk = false
                    moreMenu = false
                    val s = session
                    if (s != null) scope.launch {
                        if (!com.atlvscw.slivernotes.widget.NoteWidget.pin(context, tree, s)) {
                            toast("This Home screen cannot add widgets from apps.")
                        }
                    }
            },
            onNo = { addToHomeAsk = false },
        )
    }
    ToolTipLayer(tip, origin) { tip = null }
    // Rename a recording strip (item 101).
    pictureEdit?.audio?.let { AudioRenameBox(it) }
    // Change color for a sticky note (item 6.7): the shared color picker on its color.
    pictureEdit?.stickies?.let { st ->
        st.colorFor?.let { sel ->
            val now = st.item(sel)?.sticky?.color?.takeIf { it != 0 } ?: StickyLook.START
            ColorPicker(
                setName = com.atlvscw.slivernotes.storage.ColorStore.PEN,
                old = now,
                white = true,
                onEyedropper = null,
                onDone = { c ->
                    val color = c or 0xFF000000.toInt()
                    com.atlvscw.slivernotes.storage.ColorStore.use(context, com.atlvscw.slivernotes.storage.ColorStore.PEN, color)
                    st.setColor(sel, color)
                    st.colorFor = null
                },
                onCancel = { st.colorFor = null },
            )
        }
    }
    run {
        val s = session
        val id = currentPageId ?: s?.pages?.firstOrNull()?.id
        val marked = remember(pagesVersion, id, s) { s?.pages?.firstOrNull { it.id == id }?.bookmarked == true }
        BookmarkMenuLayer(
            under = if (s != null) bookmarkMenu else null,
            origin = origin,
            bookmarked = marked,
            onToggle = {
                bookmarkMenu = null
                if (s != null && id != null) {
                    scope.launch { if (s.setBookmarked(id, !marked)) pagesVersion++ }
                }
            },
            onShow = {
                // The page panel with only bookmarked pages (the designer).
                bookmarkMenu = null
                pageDrag.bookmarksOnly = true
                pagePanel = true
            },
            onClose = { bookmarkMenu = null },
        )
    }
    // Paste from the + menu waits for its tap: the words stay under the toolbar, lined up with
    // the + button, where the designer is already looking (the designer).
    if (pictureEdit?.pasteArmed == true && plusRect != Rect.Zero) {
        WaitingTip("Tap where it goes", plusRect.left, toolbarBottom, origin)
    }
    // "Delete this page?" with Yes on the left and No on the right (88.5, C.7). Undo puts the
    // page back with everything on it (the designer).
    /** Takes [ids] out of the note as one Undo step (Delete and Cut in the page panel). */
    fun removePages(s: NoteSession, ids: List<String>) {
        pictureEdit?.place()
        pictureEdit?.hold = null
        scope.launch {
            val gone = ArrayList<NoteSession.DeletedPage>()
            for (id in ids) s.deletePage(id)?.let {
                gone += it
                InkPages.forget(s.inkKey, id)
            }
            if (gone.isEmpty()) return@launch
            InkHistory.of(s).removed(com.atlvscw.slivernotes.note.NoteHistory.PageRemoval(gone))
            pagesVersion++
        }
    }
    /**
     * Bakes [ids]: each whole page when [only] is null, else just the strokes
     * in [only] on the one page. All of it is one Undo step.
     */
    fun bakePages(s: NoteSession, ids: List<String>, only: Set<Long>?) {
        if (bakeWorking != null || ids.isEmpty()) return
        pictureEdit?.place()
        pictureEdit?.hold = null
        bakeWorking = 1 to ids.size
        scope.launch {
            val done = ArrayList<com.atlvscw.slivernotes.note.Bake.Done>()
            for ((i, id) in ids.withIndex()) {
                bakeWorking = (i + 1) to ids.size
                com.atlvscw.slivernotes.note.Bake.page(context, s, id, only)?.let { done += it }
            }
            bakeWorking = null
            bakePageIds = null
            if (only == null) pageDrag.endSelect()
            if (done.isEmpty()) {
                toast(if (only == null && ids.size > 1) "These pages have nothing to bake." else if (only == null) "This page has nothing to bake." else "The ink could not be baked.")
                return@launch
            }
            InkHistory.of(s).baked(
                com.atlvscw.slivernotes.note.NoteHistory.PageBake(done.map { it.old.pageId }, done.map { it.newId }, done.map { it.old }),
            )
            pagesVersion++
        }
    }
    // The lasso's Bake ink: the question was asked in the lasso's own menu.
    lassoEdit?.onBake = { pageId, strokeIds -> session?.let { bakePages(it, listOf(pageId), strokeIds) } }
    deletePageIds?.let { ids ->
        NoteAskBox(
            if (ids.size == 1) "Delete this page?" else "Delete these pages?",
            spot = deletePageSpot,
            onYes = {
                    deletePageIds = null
                    pageDrag.endSelect()
                    session?.let { removePages(it, ids) }
            },
            onNo = { deletePageIds = null },
        )
    }
    // The page selection bar (88.3), at the bottom left over the panel, while pages are picked.
    val barSession = session
    if (barSession != null && pagePanel && !fullScreen && pageDrag.selecting && pageDrag.picked.isNotEmpty() && pageDrag.heldId == null) {
        Box(modifier = Modifier.fillMaxSize()) {
            PageSelectionBar(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 16.dp),
                onCopy = {
                    val ids = pageDrag.picked
                    pageDrag.endSelect()
                    scope.launch {
                        val copies = barSession.copyPages(ids)
                        if (copies.pages.isEmpty()) return@launch
                        com.atlvscw.slivernotes.note.PageClipboard.clip = com.atlvscw.slivernotes.note.PageClipboard.Clip(barSession.inkKey, copies)
                        com.atlvscw.slivernotes.note.PageClipboard.copiedAt = System.currentTimeMillis()
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                    }
                },
                onCut = {
                    val ids = pageDrag.picked
                    pageDrag.endSelect()
                    scope.launch {
                        val copies = barSession.copyPages(ids)
                        if (copies.pages.isEmpty()) return@launch
                        com.atlvscw.slivernotes.note.PageClipboard.clip = com.atlvscw.slivernotes.note.PageClipboard.Clip(barSession.inkKey, copies)
                        com.atlvscw.slivernotes.note.PageClipboard.copiedAt = System.currentTimeMillis()
                        // In the note's own order, so Undo puts each page back in its place.
                        removePages(barSession, barSession.pages.map { it.id }.filter { it in ids })
                        Toast.makeText(context, "Cut", Toast.LENGTH_SHORT).show()
                    }
                },
                // Share and Save as for the picked pages (items 60, 65): the box, then PDF file.
                onShare = { formatBox = true to pageDrag.picked },
                onSaveAs = { formatBox = false to pageDrag.picked },
                // Bake: a small question just above the bar.
                onBake = { bakePageIds = barSession.pages.map { it.id }.filter { it in pageDrag.picked } },
                onDelete = {
                    deletePageSpot = BoxSpot.AboveBar
                    deletePageIds = barSession.pages.map { it.id }.filter { it in pageDrag.picked }
                },
            )
            bakePageIds?.let { ids ->
                val working = bakeWorking
                PageBakeAsk(
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 88.dp),
                    words = if (ids.size == 1) "Bake this page's ink onto the page?" else "Bake these pages' ink onto the pages?",
                    working = if (working == null) null else if (working.second == 1) "Baking the page" else "Baking page ${working.first} of ${working.second}",
                    // The pages stay picked, and this box stays up, until they are baked.
                    onYes = { bakePages(barSession, ids, null) },
                    onNo = { bakePageIds = null },
                )
            }
        }
    }
    // The page held in the page panel follows the pen or finger over everything (item 88.4).
    session?.let { PageGhost(pageDrag, it, origin) }
    // The sticker held in the sticker panel follows the pen or finger the same way.
    StickerGhost(stickerDrag, origin)
    if (customize) {
        CustomizeToolbarScreen(
            dark = dark,
            order = toolbarOrder,
            hidden = toolbarHidden,
            penColor = penTint,
            onOrder = {
                toolbarOrder = it
                settings.toolbarOrder = it
            },
            onHidden = {
                toolbarHidden = it
                settings.toolbarHidden = it
            },
            onBack = { customize = false },
        )
    }
    }
    // Back closes the Insert menu, and stops adding a PDF while it works (item 4).
    // Back first stops Erase all handwriting while it works (item 4: a running task comes first).
    // Back closes the page panel; anything open over it closes first (item 4).
    BackHandler(enabled = pagePanel && !fullScreen) {
        pagePanel = false
        pageDrag.endSelect()
    }
    // Back ends select mode in the page panel (88.2).
    BackHandler(enabled = pagePanel && !fullScreen && pageDrag.selecting) { pageDrag.endSelect() }
    BackHandler(enabled = deletePageIds != null) { deletePageIds = null }
    BackHandler(enabled = eraseJob != null) { eraseJob?.cancel() }
    BackHandler(enabled = insertMenu) { insertMenu = false }
    BackHandler(enabled = pictureEdit?.pasteArmed == true) { pictureEdit?.pasteArmed = false }
    BackHandler(enabled = pictureEdit?.bubble != null) { pictureEdit?.bubble = null }
    // Back sets the sticky notes down and closes the open one (item 6).
    BackHandler(enabled = pictureEdit?.stickies?.busy() == true) { pictureEdit?.stickies?.clear() }
    // Back once ends the lasso's selection inside an open sticky first (item 39).
    BackHandler(enabled = pictureEdit?.stickies?.lasso?.selected != null) { pictureEdit?.stickies?.lasso?.clear() }
    // Back sets a picked recording strip down and closes its menu or its Rename box (item 101).
    BackHandler(enabled = pictureEdit?.audio?.busy() == true) { pictureEdit?.audio?.clear() }
    BackHandler(enabled = pictureEdit?.audio?.renameFor != null) { pictureEdit?.audio?.renameFor = null }
    BackHandler(enabled = pdfJob != null) { pdfJob?.cancel() }
    BackHandler(enabled = moreMenu) { moreMenu = false }
    BackHandler(enabled = formatBox != null) { formatBox = null }
    BackHandler(enabled = docxAsk != null) { docxAsk = null }
    // Back also cancels a PDF being saved (item 62).
    BackHandler(enabled = exportJob != null) { exportJob?.cancel() }
    // Back once ends the lasso's selection (item 39).
    BackHandler(enabled = lassoEdit?.selected != null) { lassoEdit?.clear() }
    // Back closes the Delete and Add note to questions first (item 4).
    BackHandler(enabled = deleteNoteAsk || addToHomeAsk) {
        deleteNoteAsk = false
        addToHomeAsk = false
    }
}

@Composable
private fun TopBar(
    title: String,
    titleFont: FontFamily?,
    /** The title's own color (the designer); null is the app's own title color. */
    ownTitleColor: Int? = null,
    saving: Boolean,
    dark: Boolean,
    onBack: () -> Unit,
    editing: Boolean,
    titleText: TextFieldValue,
    onTitleText: (TextFieldValue) -> Unit,
    onTitleTap: () -> Unit,
    onTitleDone: () -> Unit,
    readMode: Boolean,
    onReadMode: () -> Unit,
    onInsert: () -> Unit,
    onPagePanel: () -> Unit,
    onFullScreen: () -> Unit,
    onMore: () -> Unit,
    onPlusPlaced: (Rect) -> Unit = {},
    pagePanelOn: Boolean = false,
) {
    val bar = if (dark) Color(0xFF1E1F24) else SliverColors.HomeLight
    val ink = if (dark) SliverColors.InkDark else SliverColors.InkLight
    val titleColor = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    // The title in its own color, unless that could not be seen on this bar.
    val nameColor = ownTitleColor?.let { Color(it or 0xFF000000.toInt()) }?.takeIf { !hardToSee(it, bar) } ?: titleColor
    // The Right layout (item 58): the row is put down in mirror order, the title ends beside
    // Back, and Back's arrow is turned around. On the Left layout the row is as it always was.
    val leftSide = LayoutSide.left
    Row(
        modifier = Modifier.fillMaxWidth().height(56.dp).background(bar).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val backButton: @Composable () -> Unit = {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            if (saving) {
                // Save symbol: 32 dp, Sliver purple with a soft Sliver purple glow (item 4, sheet 32).
                Box(
                    modifier = Modifier.size(44.dp).drawBehind {
                        drawCircle(
                            Brush.radialGradient(
                                listOf(SliverColors.SliverPurple.copy(alpha = 0.45f), Color.Transparent),
                            ),
                        )
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Save, contentDescription = "Saving", tint = SliverColors.SliverPurple, modifier = Modifier.size(32.dp))
                }
            } else {
                Icon(
                    SliverIcons.Back,
                    contentDescription = "Back",
                    tint = ink,
                    modifier = Modifier.size(36.dp).then(if (leftSide) Modifier else Modifier.graphicsLayer { scaleX = -1f }),
                )
            }
        }
        }
        val titlePart: @Composable RowScope.() -> Unit = {
        if (editing) {
            val focusRequester = remember { FocusRequester() }
            var titleLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
            val latestTitle by rememberUpdatedState(titleText)
            val latestOnTitleText by rememberUpdatedState(onTitleText)
            BasicTextField(
                value = titleText,
                onValueChange = onTitleText,
                onTextLayout = { titleLayout = it },
                singleLine = true,
                textStyle = TextStyle(color = nameColor, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = LocalNameFont.current)
                    .let { if (leftSide) it else it.copy(textAlign = TextAlign.End) },
                cursorBrush = SolidColor(nameColor),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onTitleDone() }),
                modifier = Modifier
                    .then(if (leftSide) Modifier.padding(start = 4.dp) else Modifier.padding(end = 4.dp))
                    .weight(1f)
                    .focusRequester(focusRequester)
                    // Pen taps: Android's text box does not move the cursor for them, so a pen
                    // tap places it at the nearest edge of the letter tapped (left half in front
                    // of it, right half after it), or after the last one when tapped past the
                    // end. The pen's whole touch is kept from the text box, which otherwise took
                    // some quick taps as its own and left the cursor where it was. Every tap
                    // counts, however fast. Finger taps are left to the text box as before.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (down.type != PointerType.Stylus && down.type != PointerType.Eraser) return@awaitEachGesture
                            down.consume()
                            var up = down
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                up = change
                                if (!change.pressed) break
                            }
                            if (up.pressed) return@awaitEachGesture
                            val layout = titleLayout ?: return@awaitEachGesture
                            val current = latestTitle
                            val at = layout.getOffsetForPosition(up.position).coerceIn(0, current.text.length)
                            latestOnTitleText(current.copy(selection = TextRange(at)))
                            focusRequester.requestFocus()
                        }
                    },
            )
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
        } else {
            Text(
                text = title,
                color = nameColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = titleFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = if (leftSide) LocalTextStyle.current else LocalTextStyle.current.copy(textAlign = TextAlign.End),
                modifier = Modifier
                    .then(if (leftSide) Modifier.padding(start = 4.dp) else Modifier.padding(end = 4.dp))
                    .weight(1f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTitleTap,
                    ),
            )
        }
        }
        // Read mode: "Read only" just left of the book button while it is on (item 74).
        // The designer: the words are Sliver purple, and so is the book button itself while
        // Read mode is on (its own lines, no circle around it); off, it is the color it was.
        val readWords: @Composable () -> Unit = {
        if (readMode) {
            Text(
                text = "Read only",
                // Dark mode: bright violet, Sliver purple was hard to see there (the designer, Build 318).
                color = titleColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                // On the Right layout the words are just right of the book button.
                modifier = if (leftSide) Modifier.padding(start = 8.dp, end = 4.dp) else Modifier.padding(start = 4.dp, end = 8.dp),
            )
        }
        }
        if (leftSide) {
        backButton()
        titlePart()
        readWords()
        BarButton(NoteIcons.ReadMode, "Read mode", if (readMode) titleColor else ink, onReadMode)
        BarButton(SliverIcons.Plus, "Insert", ink, onInsert, Modifier.onGloballyPositioned { onPlusPlaced(it.boundsInRoot()) })
        // The #4700B5 circle while the page panel is open (item 88).
        BarButton(NoteIcons.PagePanel, "Page panel", if (pagePanelOn) Color(0xFFEDEDF3) else ink, onPagePanel, on = pagePanelOn)
        BarButton(NoteIcons.FullScreen, "Full screen", ink, onFullScreen)
        BarButton(SliverIcons.MoreVertical, "More", ink, onMore)
        } else {
            // The same buttons, from the left: More, Full screen, Page panel, Insert, Read mode
            // with its words, then the title and Back.
            BarButton(SliverIcons.MoreVertical, "More", ink, onMore)
            BarButton(NoteIcons.FullScreen, "Full screen", ink, onFullScreen)
            BarButton(NoteIcons.PagePanel, "Page panel", if (pagePanelOn) Color(0xFFEDEDF3) else ink, onPagePanel, on = pagePanelOn)
            BarButton(SliverIcons.Plus, "Insert", ink, onInsert, Modifier.onGloballyPositioned { onPlusPlaced(it.boundsInRoot()) })
            BarButton(NoteIcons.ReadMode, "Read mode", if (readMode) titleColor else ink, onReadMode)
            readWords()
            titlePart()
            backButton()
        }
    }
}

/** A top bar button: 48 dp to touch, 24 dp icon (C.4). */
@Composable
private fun BarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    on: Boolean = false,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .then(if (on) Modifier.padding(4.dp).background(Color(0xFF4700B5), CircleShape) else Modifier)
            .clickable(onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
    }
}

/**
 * The pages, stacked with a 10u gap (item 1), at 100% the full screen width (C.4). Only the pages
 * scroll. The note reopens where it was left, and rotation keeps the same spot (hard rule A4).
 */
@Composable
private fun Pages(
    session: NoteSession,
    locked: Boolean,
    setup: PenSetup,
    settings: AppSettings,
    onCurrentPage: (String) -> Unit,
    version: Int = 0,
    jumpTo: String? = null,
    jumpCenter: Boolean = false,
    onJumped: () -> Unit = {},
    followTo: String? = null,
    onFollowed: () -> Unit = {},
    canAddPage: Boolean = false,
    onPageAdded: () -> Unit = {},
    zoom: ZoomState = remember(session) { ZoomState(session.viewZoom) },
    pictures: PictureEdit? = null,
    lasso: LassoEdit? = null,
    widthColor: WidthColorEdit? = null,
    pasteHold: (PointerType) -> Boolean = { false },
    typing: TypeEdit? = null,
    typeOn: Boolean = false,
    laser: LaserEdit? = null,
    laserOn: Boolean = false,
) {
    val latestTypeOn = rememberUpdatedState(typeOn)
    val latestLaserOn = rememberUpdatedState(laserOn)
    // Read again whenever pages are added ([version] changes).
    val pages = session.pages.also { version }
    if (pages.isEmpty()) return
    val latestSetup = rememberUpdatedState(setup)
    val latestLocked = rememberUpdatedState(locked)
    val latestCanAddPage = rememberUpdatedState(canAddPage)
    val context = LocalContext.current
    val ptPerDp = remember { Pens.ptPerDp(context).also { com.atlvscw.slivernotes.note.InkShapes.ptPerDp = it } }
    val live = remember(session) { LiveInk() }
    // The Laser pointer's marks go on the same fast layer (item 761).
    androidx.compose.runtime.SideEffect { laser?.ink = live }
    val ring = remember(session) { EraserRing() }
    val inkScope = rememberCoroutineScope()
    val plainFling = ScrollableDefaults.flingBehavior()
    // The same coast as at 100%, at any zoom (see [ZoomFling]).
    // A coast stops at the end of the last page; it never opens the room under it (pull up to
    // add a page), which only a finger or the pen on the screen does.
    val inkFling = remember(plainFling, zoom, session) {
        ZoomFling(
            plainFling,
            { zoom.zoom },
            {
                val info = zoom.list?.layoutInfo
                val last = info?.visibleItemsInfo?.lastOrNull { it.index == session.pages.lastIndex }
                if (info == null || last == null) Float.MAX_VALUE else (last.offset + last.size - info.viewportEndOffset).toFloat()
            },
            zoom,
        )
    }
    val density = LocalDensity.current
    val latestFingerDraws = rememberUpdatedState(setup.fingerDraws)
    // Pinch zoom (item 10). The list is made here so the pinch can scroll it; it is the same one.
    val zoomList = rememberLazyListState()
    val zoomScope = rememberCoroutineScope()
    SideEffect { zoom.list = zoomList }
    // Scroll direction (item 93): the tools ask [PageAxis] how the pages lie.
    val horizontal = session.horizontal
    val pullMaxPx = with(LocalDensity.current) { PULL_START.toPx() }
    val snapPx = with(LocalDensity.current) { PULL_SNAP.toPx() }
    SideEffect {
        zoom.across = horizontal
        zoom.pullBase = pullMaxPx
        zoom.snapPx = snapPx
        PageAxis.horizontal = horizontal
    }
    // Horizontal typing (the designer): the lift that keeps the cursor above the keyboard goes
    // when the keyboard does.
    val imeBottom = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(LocalDensity.current)
    val imeInsets = androidx.compose.foundation.layout.WindowInsets.ime
    val barInsets = androidx.compose.foundation.layout.WindowInsets.systemBars.union(androidx.compose.foundation.layout.WindowInsets.displayCutout)
    SideEffect {
        PageAxis.ime = imeInsets
        PageAxis.bars = barInsets
    }
    LaunchedEffect(imeBottom, horizontal) { if (imeBottom == 0 || !horizontal) PageAxis.lift = 0f }
    // The picture menus sit over the zoomed pages at full size (the designer).
    SideEffect { pictures?.zoomNow = { zoom.zoom } }
    // Horizontal typing moves the zoomed pages up and down to keep the cursor's line showing.
    SideEffect {
        PageAxis.pan = if (horizontal) { d -> val before = zoom.panY; zoom.panBy(d, room = false); zoom.panY - before } else null
    }
    SideEffect { lasso?.zoomNow = { zoom.zoom } }
    // The live stroke's layer knows the zoom and where the pages' left edge is; a change of
    // either takes what is left on it off, as moving the pages does.
    LaunchedEffect(live, zoom) {
        snapshotFlow { Triple(zoom.zoom, zoom.left(), zoom.top()) }.collect { (z, left, top) ->
            live.space(z, left, top)
            live.pagesMoved()
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    // The live stroke's layer: as big as the pages' area on the screen, outside the scaled area,
    // so it is never stretched. First, so it is under the pages for touches;
    // its surface still shows above them.
    LiveInkLayer(live, Modifier.fillMaxSize())
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                PageAxis.areaTop = it.positionInRoot().y
                PageAxis.areaBottom = PageAxis.areaTop + it.size.height
            }
            .clipToBounds()
            .pinchZoom(
                zoom, zoomList, latestLocked, latestFingerDraws,
                scope = zoomScope,
                fling = inkFling,
                taken = { t -> pictures != null && (pictures.touchedAt == t || pictures.stickies.touchedAt == t) },
                // Read mode or a read-only note: the pen pulls the pages any way (item 516). So it
                // does with no tool picked, where the pen writes nothing either (item 550).
                penPans = { !latestCanAddPage.value || (!latestSetup.value.holdsPen && !latestTypeOn.value) },
                // Typing is on: a drag moves the pages one way at a time.
                straight = { latestTypeOn.value },
            ) { snap ->
                zoomScope.launch {
                    if (snap) zoom.glideTo(1f)
                    session.setZoom(zoom.zoom)
                }
            }
            .zoomed(zoom),
    ) {
        val widthPx = constraints.maxWidth
        // How wide a page is drawn: the area's width, or Horizontal the whole page fitting (item 93).
        fun widthOf(look: com.atlvscw.slivernotes.note.PageLook): Int = if (horizontal) PageAxis.fitWidth(look) else widthPx
        // The gap between pages: 10u of the screen's width either way.
        val gap = (if (horizontal) with(density) { zoom.screenW.coerceAtLeast(1).toDp() } else maxWidth) / 360f * 10f
        val start = pages.indexOfFirst { it.id == session.startPageId }.coerceAtLeast(0)
        var anchorIndex by rememberSaveable { mutableIntStateOf(start) }
        var anchorFraction by rememberSaveable { mutableFloatStateOf(session.startOffsetY.toFloat()) }
        val listState = zoomList
        var userScrolled by remember { mutableStateOf(false) }
        // Pictures (item 94): the page under a point, and the page in the middle of the screen.
        SideEffect {
            pictures?.pageAt = { at ->
                val info = listState.layoutInfo
                val onScreen = info.visibleItemsInfo.filter { it.index < session.pages.size }
                // Along the scroll: down in Vertical, sideways in Horizontal (item 93).
                val y = if (horizontal) at.x else at.y
                // The page under [at], or the nearest one when [at] is in the gap between two.
                val hit = onScreen.firstOrNull { y >= it.offset && y < it.offset + it.size }
                    ?: onScreen.minByOrNull { minOf(kotlin.math.abs(y - it.offset), kotlin.math.abs(y - (it.offset + it.size))) }
                hit?.let { h ->
                    session.pages.getOrNull(h.index)?.let { p ->
                        val w = widthOf(p.look)
                        val o = pageOrigin(h, p.look, w)
                        val ph = pageHeightPx(h, p.look, w)
                        PageSpot(p, Offset((at.x - o.x).coerceIn(0f, w.toFloat()), (at.y - o.y).coerceIn(0f, ph)), w)
                    }
                }
            }
            lasso?.middle = {
                val info = listState.layoutInfo
                val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
                val hit = info.visibleItemsInfo.firstOrNull { it.index < session.pages.size && mid >= it.offset && mid < it.offset + it.size }
                    ?: info.visibleItemsInfo.firstOrNull { it.index < session.pages.size }
                hit?.let { h ->
                    session.pages.getOrNull(h.index)?.let { p ->
                        // Horizontal (item 93): the page in the middle, halfway down it.
                        if (horizontal) return@let p.id to p.look.height / 2f
                        val s = widthPx / p.look.width
                        p.id to ((mid - h.offset).toFloat() / s).coerceIn(0f, p.look.height)
                    }
                }
            }
            pictures?.middle = {
                val info = listState.layoutInfo
                val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
                val hit = info.visibleItemsInfo.firstOrNull { it.index < session.pages.size && mid >= it.offset && mid < it.offset + it.size }
                    ?: info.visibleItemsInfo.firstOrNull { it.index < session.pages.size }
                hit?.let { h ->
                    session.pages.getOrNull(h.index)?.let { p ->
                        // Horizontal (item 93): the page in the middle, halfway down it.
                        if (horizontal) return@let p.id to p.look.height / 2f
                        val s = widthPx / p.look.width
                        p.id to ((mid - h.offset).toFloat() / s).coerceIn(0f, p.look.height)
                    }
                }
            }
        }

        // On opening and on a turn of the tablet the same spot comes back. Horizontal (item 93):
        // keyed on the screen's size, not the list's width, which changes with every zoom step
        // there; keying on it made each pinch jump back to the saved spot (a test, Build 305).
        val placeKey = if (horizontal) PageAxis.areaW to PageAxis.areaH else widthPx to 0
        // Horizontal with room for two pages (the tablet on its side): the note starts with the
        // first two pages in the middle of the screen, not against the left edge (the designer).
        // The room is the pull at the start of the note, so scrolling on takes it up first and
        // the first page can always be dragged back to it.
        // The room at the start only ever stands while the list is at its very start: if anything
        // else moves the list on (Go to page, the scroll bar, a flip), the room goes, so a page
        // is never cut off at the room's edge.
        LaunchedEffect(listState, zoom) {
            snapshotFlow { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
                .collect { moved -> if (moved && zoom.pull != 0f) zoom.pull = 0f }
        }
        LaunchedEffect(placeKey, horizontal, pages.size >= 2) {
            val first = pages.firstOrNull()
            if (!horizontal || first == null) {
                zoom.startRow = 0f
                return@LaunchedEffect
            }
            var row = widthOf(first.look).toFloat()
            if (pages.size >= 2) row += with(density) { gap.toPx() } + widthOf(pages[1].look)
            zoom.startRow = row
            if (anchorIndex == 0 && anchorFraction == 0f) zoom.pull = zoom.startPad
        }
        LaunchedEffect(placeKey) {
            val index = anchorIndex.coerceIn(0, pages.lastIndex)
            val look = pages[index].look
            // How long the page is along the scroll: its height, or Horizontal its width (item 93).
            val pageHeight = if (horizontal) widthOf(look).toFloat() else widthPx * look.height / look.width
            listState.scrollToItem(index, (anchorFraction * pageHeight).roundToInt())
        }
        // After PDF pages are added, the view jumps to the first one (item 58).
        // Typing went on to another page (the designer: no jump, no flash). A page on the
        // screen is left as it is: the cursor's own box scrolls just enough to show itself.
        // Only a page not on the screen at all is brought on, its top at the top.
        LaunchedEffect(followTo) {
            val id = followTo ?: return@LaunchedEffect
            val index = session.pages.indexOfFirst { it.id == id }
            // Horizontal (the designer, from a test of the speed): typing that goes
            // on to another page flips to it by itself, a slide quick but plain to see, the page
            // landing in the middle at the zoom it has (the designer: typing never changes the
            // zoom), while the lifted page drops back so the new page's top shows. The keyboard stays up. A page already whole on the screen
            // (two pages showing on its side) is left where it is.
            if (index >= 0 && horizontal) {
                // Where the page's left edge is in the list now, or null when it is before every page showing.
                fun leftOf(): Float? {
                    val gapNow = with(density) { gap.toPx() }
                    val shown = listState.layoutInfo.visibleItemsInfo.filter { it.index < session.pages.size }
                    shown.firstOrNull { it.index == index }?.let { return it.offset.toFloat() }
                    val from = shown.filter { it.index < index }.maxByOrNull { it.index } ?: return null
                    var x = from.offset.toFloat()
                    for (i in from.index until index) x += widthOf(session.pages[i].look) + gapNow
                    return x
                }
                fun viewNow(): Int = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
                val w = widthOf(session.pages[index].look)
                // The page whose middle is on the screen is the one being looked at already
                // (typing on, or two pages showing): nothing moves. Asked on every letter typed.
                val first = leftOf()
                // Zoomed in, a page is wider than the screen: with any of it showing, the
                // cursor's own follow brings its line on, and a flip would only pull against it.
                val wide = first != null && w > viewNow() && first < viewNow() && first + w > 0f
                if (wide || (first != null && first + w / 2f >= 0f && first + w / 2f <= viewNow())) {
                    onFollowed()
                    return@LaunchedEffect
                }
                PageAxis.flipping = true
                try {
                    val at = leftOf()
                    if (at == null) {
                        listState.scrollToItem(index)
                        PageAxis.lift = 0f
                    } else {
                        val by = at - ((viewNow() - w) / 2f).coerceAtLeast(0f)
                        val liftFrom = PageAxis.lift
                        launch {
                            androidx.compose.animation.core.animate(liftFrom, 0f, animationSpec = tween(FLIP_MS)) { v, _ -> PageAxis.lift = v }
                        }
                        try {
                            listState.animateScrollBy(by, tween(FLIP_MS))
                        } catch (e: CancellationException) {
                            currentCoroutineContext().ensureActive()
                        }
                    }
                } finally {
                    PageAxis.flipping = false
                }
                onFollowed()
                return@LaunchedEffect
            }
            if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                listState.scrollToItem(index)
            }
            onFollowed()
        }
        LaunchedEffect(jumpTo) {
            val id = jumpTo ?: return@LaunchedEffect
            val index = session.pages.indexOfFirst { it.id == id }
            if (index >= 0) {
                listState.scrollToItem(index)
                // From the page panel (the designer): the page in the middle of the screen, so
                // small pages (slides) never leave it at the top with another page in the middle.
                if (jumpCenter) {
                    val info = listState.layoutInfo
                    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                    if (item != null) {
                        val view = info.viewportEndOffset - info.viewportStartOffset
                        val back = (view - item.size) / 2f
                        if (back > 0f) listState.scrollBy(-back)
                    }
                }
                // A jump to a page near the end never leaves the pages sitting above their
                // resting place, with the pull area showing under the last page (the designer).
                val past = pulledPastEndPx(listState, session.pages.lastIndex)
                if (past >= 0.5f) listState.scrollBy(-past)
                if (jumpCenter) {
                    // The view is kept as it now sits, as after a scroll by hand.
                    val first = listState.firstVisibleItemIndex
                    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }
                    val firstPage = session.pages.getOrNull(first)
                    if (item != null && firstPage != null) {
                        val fraction = (listState.firstVisibleItemScrollOffset.toFloat() / item.size).coerceIn(0f, 1f)
                        anchorIndex = first
                        anchorFraction = fraction
                        session.setView(firstPage.id, fraction.toDouble())
                    }
                } else {
                    anchorIndex = index
                    anchorFraction = 0f
                    session.setView(id, 0.0)
                }
            }
            onJumped()
        }
        // A picture held at the top or bottom edge scrolls the pages (the designer):
        // about 6 dp a frame at first; held there past a moment, faster and faster, up to 7 times.
        LaunchedEffect(pictures, listState) {
            val edit = pictures ?: return@LaunchedEffect
            snapshotFlow { edit.edgeDir }.collectLatest { dir ->
                if (dir == 0) return@collectLatest
                val began = System.nanoTime()
                // The same speed on the screen at any zoom, as the lasso's (the designer: zoomed in,
                // the screen moved really fast).
                val base = with(density) { 6.dp.toPx() } / zoom.zoom.coerceAtLeast(0.01f)
                while (true) {
                    withFrameNanos { }
                    if (latestLocked.value) continue
                    val held = (System.nanoTime() - began) / 1e9f
                    val speed = base * (1f + (held - 0.8f).coerceIn(0f, 3f) * 2f)
                    listState.dispatchRawDelta(dir * speed)
                }
            }
        }
        // The lasso's selection dragged to the top or bottom edge scrolls the pages (item 36), as a
        // picture does.
        LaunchedEffect(lasso, listState) {
            val edit = lasso ?: return@LaunchedEffect
            snapshotFlow { edit.edgeDir }.collectLatest { dir ->
                if (dir == 0) return@collectLatest
                val began = System.nanoTime()
                // The same speed on the screen at any zoom: the list's steps are made bigger by the
                // zoom, so each is made that much smaller here (the designer: zoomed in, the lasso
                // moved the screen really fast).
                val base = with(density) { 6.dp.toPx() } / zoom.zoom.coerceAtLeast(0.01f)
                while (true) {
                    withFrameNanos { }
                    if (latestLocked.value) continue
                    val held = (System.nanoTime() - began) / 1e9f
                    val speed = base * (1f + (held - 0.8f).coerceIn(0f, 3f) * 2f)
                    listState.dispatchRawDelta(dir * speed)
                }
            }
        }
        // The page nearest the middle of the screen (item 26, Current page).
        LaunchedEffect(listState) {
            snapshotFlow {
                val info = listState.layoutInfo
                val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
                info.visibleItemsInfo.minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - middle) }?.index
            }.collect { index -> index?.let { session.pages.getOrNull(it) }?.let { onCurrentPage(it.id) } }
        }
        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) userScrolled = true
            }
        }
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }.collect { moving ->
                if (moving || !userScrolled) return@collect
                userScrolled = false
                val index = listState.firstVisibleItemIndex
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return@collect
                val fraction = (listState.firstVisibleItemScrollOffset.toFloat() / item.size).coerceIn(0f, 1f)
                anchorIndex = index
                anchorFraction = fraction
                // The page list as it is now: this runs long after the screen was first built, and
                // pages may have been added since (inserting PDFs), so the list from back then
                // can be shorter than the page in view (the Build 49 crash).
                val current = session.pages.getOrNull(index) ?: return@collect
                session.setView(current.id, fraction.toDouble())
            }
        }
        // The scroll bar moved the pages (item 112.3): the view is kept as after a scroll by hand.
        LaunchedEffect(listState, zoom) {
            snapshotFlow { zoom.barMoved }.drop(1).collect {
                // Once the pages are where the bar last sent them.
                androidx.compose.runtime.withFrameNanos { }
                val index = listState.firstVisibleItemIndex
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return@collect
                val current = session.pages.getOrNull(index) ?: return@collect
                val fraction = (listState.firstVisibleItemScrollOffset.toFloat() / item.size).coerceIn(0f, 1f)
                anchorIndex = index
                anchorFraction = fraction
                session.setView(current.id, fraction.toDouble())
            }
        }
        // The live stroke's layer never stays put while the pages move under it.
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { live.pagesMoved() }
        }
        // The pages just below and above the screen get their PDF image ready before they scroll
        // into view, once the pages are not flying past.
        LaunchedEffect(listState, placeKey, version) {
            snapshotFlow {
                val items = listState.layoutInfo.visibleItemsInfo
                (items.firstOrNull()?.index ?: -1) to (items.lastOrNull()?.index ?: -1)
            }.collectLatest { (first, last) ->
                if (first < 0) return@collectLatest
                delay(80)
                for (i in intArrayOf(last + 1, first - 1)) {
                    val next = session.pages.getOrNull(i) ?: continue
                    val look = next.look
                    if (look.pdf != null) session.pdfBitmap(look, widthOf(look))
                    // Its ink picture too, so the writing is there when the page arrives.
                    InkPages.picture(session, next.id, look, widthOf(look))
                }
            }
        }

        // Zoomed in: once the zoom and the pages have come to rest, the part of each page on the
        // screen is drawn again sharp, ink and PDF together (items 10, 113.11).
        LaunchedEffect(session, placeKey, zoom) {
            snapshotFlow {
                listOf(
                    listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset,
                    zoom.zoom, zoom.settled, zoom.left(), zoom.top(), zoom.pinching, zoom.twoFingers,
                    InkPages.sharpDirty.intValue, version,
                )
            }.collectLatest {
                val z = zoom.settled
                if (z <= 1.001f) {
                    // At 100% and below, the pages' own pictures are as sharp as the screen.
                    InkPages.keepSharp(session.inkKey, null)
                    com.atlvscw.slivernotes.note.PdfPages.keepSharp(null)
                    return@collectLatest
                }
                if (zoom.pinching || zoom.twoFingers || zoom.zoom != z) return@collectLatest
                // Not while the pages are still moving.
                delay(80)
                val info = listState.layoutInfo
                if (horizontal) {
                    // Horizontal (item 93): each page's part on the screen, sideways along the
                    // list and up and down by where the pages' top edge is.
                    val top = zoom.top()
                    val inksH = HashSet<String>()
                    val pdfsH = HashSet<String>()
                    var newPdfH = false
                    for (item in info.visibleItemsInfo) {
                        val page = session.pages.getOrNull(item.index) ?: continue
                        val w = widthOf(page.look)
                        val zw = w * z
                        val pageTop = top + PageAxis.topFor(page.look, w) * z
                        val pageH = PageAxis.heightFor(page.look, w) * z
                        val x0 = floor(maxOf(0, -item.offset) * z).toInt()
                        val x1 = ceil(minOf(item.size, info.viewportEndOffset - item.offset) * z).toInt()
                        val y0 = floor(maxOf(0f, -pageTop)).toInt()
                        val y1 = ceil(minOf(pageH, zoom.screenH - pageTop)).toInt()
                        if (y1 <= y0 || x1 <= x0) continue
                        val need = intArrayOf(x0, y0, x1, y1)
                        val grow = (zoom.screenW * 0.15f).roundToInt()
                        inksH.add(page.id)
                        InkPages.sharpen(session, page.id, page.look, w, zw, need, grow)
                        val sha = page.look.pdf
                        if (sha != null) {
                            pdfsH.add("$sha/${page.look.pdfPage}")
                            if (session.pdfSharpen(page.look, w, zw, need, grow)) newPdfH = true
                        }
                    }
                    InkPages.keepSharp(session.inkKey, inksH)
                    com.atlvscw.slivernotes.note.PdfPages.keepSharp(pdfsH)
                    if (newPdfH) com.atlvscw.slivernotes.note.PdfPages.sharpVersion.intValue++
                    return@collectLatest
                }
                val zoomWidth = widthPx * z
                val left = zoom.left()
                val x0 = floor(-left).toInt().coerceAtLeast(0)
                val x1 = ceil(zoom.screenW - left).toInt().coerceAtMost(ceil(zoomWidth).toInt())
                val grow = (zoom.screenW * 0.15f).roundToInt()
                val inks = HashSet<String>()
                val pdfs = HashSet<String>()
                var newPdf = false
                for (item in info.visibleItemsInfo) {
                    val page = session.pages.getOrNull(item.index) ?: continue
                    val y0 = floor(maxOf(0, -item.offset) * z).toInt()
                    val y1 = ceil(minOf(item.size, info.viewportEndOffset - item.offset) * z).toInt()
                    if (y1 <= y0 || x1 <= x0) continue
                    val need = intArrayOf(x0, y0, x1, y1)
                    inks.add(page.id)
                    InkPages.sharpen(session, page.id, page.look, widthPx, zoomWidth, need, grow)
                    val sha = page.look.pdf
                    if (sha != null) {
                        pdfs.add("$sha/${page.look.pdfPage}")
                        if (session.pdfSharpen(page.look, widthPx, zoomWidth, need, grow)) newPdf = true
                    }
                }
                InkPages.keepSharp(session.inkKey, inks)
                com.atlvscw.slivernotes.note.PdfPages.keepSharp(pdfs)
                if (newPdf) com.atlvscw.slivernotes.note.PdfPages.sharpVersion.intValue++
            }
        }

        // Pull up to add a page (item 88.8, sheet 20c).
        val pull = remember(session) { PullToAdd() }
        val pullScope = rememberCoroutineScope()
        val latestOnPageAdded by rememberUpdatedState(onPageAdded)
        val gapPx = with(density) { gap.toPx() }
        val pulledPx = with(density) { PullToAdd.PULLED.toPx() }
        // The full pull: the pages stop there, and only there is the hint violet.
        // Along the scroll: the area's height, or Horizontal its width (item 93; the designer: pull pages too).
        val areaAlong = if (horizontal) constraints.maxWidth else constraints.maxHeight
        // Horizontal (the designer): by the area's shorter side, whatever the zoom, so the pull is not
        // too far with the tablet held upright.
        val fullPullPx = if (horizontal) minOf(constraints.maxWidth, constraints.maxHeight) * PullToAdd.FULL_PULL_ACROSS / zoom.zoom.coerceAtLeast(0.01f) else areaAlong * PullToAdd.FULL_PULL
        // A note shorter than the screen leaves room under its last page; the hint's area takes
        // that room too, so the pages can always be pulled up by the full pull.
        val restShownPx = run {
            var used = 0f
            for (p in pages) {
                used += (if (horizontal) widthOf(p.look).toFloat() else widthPx * p.look.height / p.look.width) + gapPx
                if (used >= areaAlong) break
            }
            (areaAlong - used).coerceAtLeast(0f)
        }
        val hintReady by remember(pull, listState, fullPullPx, restShownPx) {
            derivedStateOf { pullReady(pull, listState, fullPullPx, restShownPx, pulledPx) }
        }
        val pullHeight = with(density) { (restShownPx + fullPullPx).toDp() }
        // The icon's middle sits a fifth of the full pull under the last page.
        val hintTop = (with(density) { (fullPullPx * PullToAdd.HINT_AT - gapPx).toDp() } - 20.dp).coerceAtLeast(0.dp)
        if (canAddPage) {
            LaunchedEffect(pull, listState) { settleBack(pull, listState) { session.pages.lastIndex } }
        }
        /** Adds one blank page after the last page, where the hint was, and glides the pages up a little. */
        fun addPage() {
            if (pull.adding) return
            pull.adding = true
            pullScope.launch {
                try {
                    val id = session.addBlankPageAtEnd() ?: return@launch
                    latestOnPageAdded()
                    val index = session.pages.indexOfFirst { it.id == id }
                    if (index < 0) return@launch
                    // Once the page list on screen holds the new page (and the hint after it).
                    withTimeoutOrNull(1000) {
                        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > index + 1 }
                    }
                    try {
                        listState.animateScrollBy(
                            (if (horizontal) listState.layoutInfo.viewportSize.width else listState.layoutInfo.viewportSize.height) * PullToAdd.GLIDE,
                            tween(PullToAdd.GLIDE_MS, easing = EaseOutCubic),
                        )
                    } catch (e: CancellationException) {
                        // A new touch took over the scrolling; the page is added all the same.
                        currentCoroutineContext().ensureActive()
                    }
                    anchorIndex = listState.firstVisibleItemIndex
                    val first = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == anchorIndex }
                    anchorFraction = if (first != null && first.size > 0) {
                        (listState.firstVisibleItemScrollOffset.toFloat() / first.size).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    session.pages.getOrNull(anchorIndex)?.let { session.setView(it.id, anchorFraction.toDouble()) }
                } finally {
                    pull.adding = false
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                // The Laser pointer (item 79) sees every touch first; the one it takes is its own.
                .then(
                    if (laser != null) {
                        Modifier.laserTouch(
                            edit = laser,
                            on = { latestLaserOn.value },
                            fingerDraws = { latestSetup.value.fingerDraws },
                            color = { if (settings.laserRainbow) null else settings.laserColor },
                            widthPx = { LaserLook.widthDp(settings.laserSize) * density.density },
                        )
                    } else {
                        Modifier
                    },
                )
                // Pull up to add a page: watches the touch, uses none of it up.
                .then(
                    if (canAddPage) {
                        Modifier.pullToAddTouches(pull, listState, fullPullPx, restShownPx) { add -> if (add) addPage() }
                    } else {
                        Modifier
                    },
                )
                // A tap off the selected picture places it (item 94.5); it uses up nothing.
                .then(if (pictures != null) Modifier.pictureTapOff(pictures) else Modifier)
                // A tap off the sticky notes sets them down and closes the open one (item 6).
                .then(if (pictures != null) Modifier.stickyTapOff(pictures.stickies) else Modifier)
                // A tap off a picked recording strip sets it down and closes its menu (item 101).
                .then(if (pictures != null) Modifier.audioTapOff(pictures.audio) else Modifier)
                // Tape (item 100): laying it with the Tape tool, and a tap on a strip to reveal or hide it.
                .then(
                    if (pictures != null) {
                        Modifier.tapeTouch(
                            edit = pictures.tape,
                            listState = listState,
                            settings = settings,
                            toolOn = { latestSetup.value.tape },
                            canTap = { true },
                            fingerDraws = { latestSetup.value.fingerDraws },
                            eraserOn = { latestSetup.value.eraser },
                            taken = { t -> pictures.touchedAt == t || pictures.stickies.touchedAt == t || pictures.audio.touchedAt == t },
                            ptPerDp = Pens.ptPerDp(context),
                        )
                    } else {
                        Modifier
                    },
                )
                // A finger tap off the lasso's selection ends it (item 39); it uses up nothing.
                .lassoTapOff(lasso, listState, session)
                // Writing on the pages.
                .penInput(
                    setup = latestSetup,
                    session = session,
                    listState = listState,
                    live = live,
                    settings = settings,
                    ptPerDp = ptPerDp,
                    locked = latestLocked,
                    scope = inkScope,
                    fling = inkFling,
                    ring = ring,
                    twoFingersMove = false,
                    lassoEdit = lasso,
                    widthColorEdit = widthColor,
                    pictureEdit = pictures,
                    laserTaken = { t -> laser != null && laser.touchedAt == t },
                    // The pages are read again, as after a page is added.
                    onTinted = onPageAdded,
                ),
        ) {
            // A flick's top speed, the same on the screen below 100% as at 100% (the designer:
            // "zoomed out below 100 starts to scroll slower"). Android cuts a flick's speed at a
            // limit, and the page list measures the finger in the pages' own measures, where
            // below 100% it counts 1 / zoom as fast; so a hard flick was cut at the limit and
            // then came out at zoom times that on the screen ([ZoomFling]). The list is told a
            // limit 1 / zoom as high. At 100% and above nothing is changed. Read when a flick
            // ends, so a pinch does not make the pages be put together again.
            val plainTouch = androidx.compose.ui.platform.LocalViewConfiguration.current
            val pagesTouch = remember(plainTouch, zoom) {
                object : androidx.compose.ui.platform.ViewConfiguration by plainTouch {
                    override val maximumFlingVelocity: Float
                        get() = plainTouch.maximumFlingVelocity / zoom.zoom.coerceIn(0.25f, 1f)
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalViewConfiguration provides pagesTouch,
            ) {
                // One page in the list: the same in both directions (item 93).
                @Composable
                fun PageItem(index: Int, page: NoteSession.PageInfo, w: Int, pageModifier: Modifier) {
                    PageView(
                        session, index, page, w,
                        modifier = pageModifier,
                        pictures = pictures,
                        lasso = lasso,
                        widthColor = widthColor,
                        pasteHold = pasteHold,
                        typing = typing,
                        typeOn = { latestTypeOn.value },
                        stickyEditable = canAddPage,
                        fingerDraws = { latestSetup.value.fingerDraws },
                        stickyEraser = { latestSetup.value.eraser },
                        stickySideErase = { latestSetup.value.sideErase },
                        stickyHighlighter = { latestSetup.value.highlighter },
                        canTouch = { type ->
                            val c = latestSetup.value
                            canAddPage && when (type) {
                                PointerType.Touch -> !c.fingerDraws
                                // A touch of no known kind never draws: it picks and moves
                                // a picture as a finger does (item 582).
                                PointerType.Unknown -> true
                                PointerType.Stylus -> !c.holdsPen
                                else -> false
                            }
                        },
                    )
                }
                val listModifier = Modifier
                    .fillMaxSize()
                    // Room before the first page (the designer): a drag past the start pulls the pages away from the edge.
                    .nestedScroll(zoom.pullScroll)
                    .onGloballyPositioned { pictures?.listCoords = it }
                if (horizontal) {
                    // Horizontal (item 93): page 1, then page 2 to its right; each page whole on the
                    // screen, in the middle from top to bottom. Pull left past the last page to add one.
                    LazyRow(
                        state = listState,
                        modifier = listModifier,
                        userScrollEnabled = !locked && !zoom.twoFingers,
                        flingBehavior = inkFling,
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                            val lifted = pictures?.selected?.pageId == page.id || pictures?.hold?.pageId == page.id
                            val w = PageAxis.fitWidth(page.look)
                            Box(
                                modifier = Modifier
                                    .zIndex(if (lifted) 1f else 0f)
                                    // Exactly [w] pixels wide and placed where the tools reckon it
                                    // ([PageAxis]): its top at topFor, from the area's height before
                                    // any keyboard came up, so the keyboard never moves or shrinks it.
                                    .layout { m, c ->
                                        val h = c.maxHeight
                                        val ph = PageAxis.heightFor(page.look, w)
                                        val placed = m.measure(androidx.compose.ui.unit.Constraints.fixed(w, ph))
                                        layout(w, h) { placed.place(0, PageAxis.topFor(page.look, w)) }
                                    },
                            ) {
                                PageItem(index, page, w, Modifier)
                            }
                        }
                        if (canAddPage) item(key = PullToAdd.KEY) {
                            // The hint keeps to the screen's right edge (the designer): in a note too
                            // short to fill the screen it starts past the room left beside the last
                            // page, not right next to that page, and comes in from the edge as the
                            // pages are pulled.
                            PullZoneAcross(hintReady, pullHeight, hintTop + with(density) { restShownPx.toDp() }, show = pull.touching || pull.settling || pull.adding)
                        }
                    }
                } else LazyColumn(
                    state = listState,
                    modifier = listModifier,
                    // Page lock: the pages cannot move with any number of fingers (item 78).
                    // Nor by itself while two fingers are down: the zoom's code moves them then.
                    userScrollEnabled = !locked && !zoom.twoFingers,
                    flingBehavior = inkFling,
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                        // The page with the selected picture is drawn above the others, so the
                        // picture floats over them while it is dragged (item 94.4).
                        val lifted = pictures?.selected?.pageId == page.id || pictures?.hold?.pageId == page.id
                        PageItem(index, page, widthPx, Modifier.zIndex(if (lifted) 1f else 0f))
                    }
                    if (canAddPage) item(key = PullToAdd.KEY) {
                        PullZone(hintReady, pullHeight, hintTop, show = pull.touching || pull.settling || pull.adding)
                    }
                }
                // A picture carried over the pages, above them all.
                if (pictures != null) CarriedPicture(pictures)
                // A dragged sticky note, over the pages (the designer).
                if (pictures != null) CarriedSticky(pictures.stickies)
                // The lasso's selection carried over the pages (item 36).
                if (lasso != null) CarriedStrokesLayer(lasso)
                // Let go: the carried copy goes once the page's picture shows the strokes (the designer,
                // Build 316: they flashed off as they were set down). Never longer than 600 ms.
                if (lasso != null) LaunchedEffect(lasso) {
                    snapshotFlow { lasso.landing }.collectLatest { l ->
                        if (l == null) return@collectLatest
                        kotlinx.coroutines.withTimeoutOrNull(600) {
                            snapshotFlow { InkPages.version(session.inkKey, l.pageId) }.first { it > l.version }
                            // The page takes up its new picture over the next frames.
                            repeat(3) { androidx.compose.runtime.withFrameNanos { } }
                        }
                        lasso.landed(l)
                    }
                }
            }
            LiveInkFallback(live, Modifier.fillMaxSize())
            EraserRingLayer(ring, Modifier.fillMaxSize())
            // The laser's marks, over everything on the pages (item 79).
            if (laser != null) {
                LaserLayer(laser, Modifier.fillMaxSize())
                // Scrolling or zooming clears them (the designer: anything else clears them).
                LaunchedEffect(laser, listState, zoom) {
                    kotlinx.coroutines.flow.merge(
                        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset },
                        snapshotFlow { Triple(zoom.zoom, zoom.left(), zoom.top()) },
                    ).collect { laser.clear() }
                }
            }
        }
    }
    }
}

@Composable
private fun PageView(
    session: NoteSession,
    index: Int,
    page: NoteSession.PageInfo,
    widthPx: Int,
    modifier: Modifier = Modifier,
    pictures: PictureEdit? = null,
    lasso: LassoEdit? = null,
    widthColor: WidthColorEdit? = null,
    canTouch: (PointerType) -> Boolean = { false },
    pasteHold: (PointerType) -> Boolean = { false },
    typing: TypeEdit? = null,
    typeOn: () -> Boolean = { false },
    /** Sticky notes (item 6): whether they can be changed here, and whether a finger writes like the pen. */
    stickyEditable: Boolean = false,
    fingerDraws: () -> Boolean = { false },
    stickyEraser: () -> Boolean = { false },
    stickySideErase: () -> Boolean = { false },
    stickyHighlighter: () -> Boolean = { false },
) {
    val latestPasteHold = rememberUpdatedState(pasteHold)
    val viewContext = LocalContext.current
    var damaged by remember(page.id) { mutableStateOf(false) }
    LaunchedEffect(page.id) { damaged = session.isPageDamaged(page.id) }
    val look = page.look
    // An imported PDF page is drawn at the screen's width, off the main thread, and shows white
    // until it is ready (items 45, 58; Appendix B section 9 rule 7).
    var pdfImage by remember(page.id, widthPx) {
        mutableStateOf(look.pdf?.let { com.atlvscw.slivernotes.note.PdfPages.cached(it, look.pdfPage, widthPx) })
    }
    if (look.pdf != null) {
        LaunchedEffect(page.id, widthPx) { pdfImage = session.pdfBitmap(look, widthPx) }
    }
    // A picture template (the designer) is read in from the note's assets to be drawn.
    val templateSha = com.atlvscw.slivernotes.storage.Templates.shaOf(look.template)
    if (templateSha != null) {
        LaunchedEffect(templateSha) { com.atlvscw.slivernotes.note.Pictures.load(session, templateSha) }
    }
    // The page's finished ink is one kept picture, made off the main thread and laid over the
    // page and its PDF (master Appendix B section 9, Drawing rule 4).
    // A new stroke changes the picture ([InkPages.version]); the page is drawn again then.
    // Keyed by the open note too, so a page is read in again if the note is opened afresh.
    val inkVersion = InkPages.version(session.inkKey, page.id)
    var inkPicture by remember(session.inkKey, page.id, widthPx) {
        mutableStateOf(InkPages.cached(session.inkKey, page.id, widthPx))
    }
    // The page's Highlighter strokes as last seen here: a page with only
    // Highlighter strokes has no ink picture, so this is what draws it again once they are read.
    var glazeSeen by remember(session.inkKey, page.id) { mutableStateOf(InkPages.glaze(session.inkKey, page.id)) }
    LaunchedEffect(session.inkKey, page.id, widthPx, inkVersion) {
        inkPicture = InkPages.picture(session, page.id, look, widthPx)
        glazeSeen = InkPages.glaze(session.inkKey, page.id)
    }
    // The page's typed text as last read here (the designer, Build 184: the words were missing
    // after coming back into the note). A page with only typed text has no ink picture, so this
    // is what draws it again once its items are read in.
    var typedSeen by remember(session.inkKey, page.id) { mutableStateOf<List<com.atlvscw.slivernotes.proto.Item>?>(null) }
    // The page's pictures are made ready to draw once its items are read in (item 94).
    LaunchedEffect(session.inkKey, page.id, inkVersion, inkPicture) {
        val items = InkPages.load(session, page.id)?.itemsList ?: return@LaunchedEffect
        for ((_, pic) in com.atlvscw.slivernotes.note.Pictures.of(items)) com.atlvscw.slivernotes.note.Pictures.load(session, pic.asset)
        typedSeen = com.atlvscw.slivernotes.note.TypedText.of(items)
        // Added fonts its typed text uses are made ready to draw too (items 69, 86).
        com.atlvscw.slivernotes.note.TypedFonts.ready(items) { session.fontFile(it) }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(look.width / look.height)
            .then(
                if (pictures != null) {
                    Modifier
                        .pictureTaps(pictures, page.id, { widthPx / look.width }, canTouch)
                        .pasteTaps(pictures, page.id, { widthPx / look.width }, { latestPasteHold.value(it) }, viewContext)
                } else {
                    Modifier
                },
            )
            .then(
                // A tap with the Keyboard tool on starts typing there (item 69).
                if (typing != null) {
                    Modifier.typeTaps(typing, page.id, look.width, look.height, { widthPx / look.width }, typeOn)
                } else {
                    Modifier
                },
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pdf = pdfImage
            // Drawn again once a picture template is ready.
            if (templateSha != null) com.atlvscw.slivernotes.note.Pictures.ready.intValue
            val scale = size.width / look.width
            drawIntoCanvas {
                PagePainter.draw(it.nativeCanvas, look, scale)
                if (pdf != null) {
                    it.nativeCanvas.drawBitmap(pdf, null, android.graphics.RectF(0f, 0f, size.width, size.height), PdfPaint)
                    // Zoomed in: the part on the screen, drawn sharp, over the same part of the
                    // 100% picture.
                    com.atlvscw.slivernotes.note.PdfPages.sharpVersion.intValue
                    val sharpPdf = look.pdf?.let { sha -> com.atlvscw.slivernotes.note.PdfPages.sharpCached(sha, look.pdfPage) }
                    if (sharpPdf != null && sharpPdf.baseWidthPx == widthPx) {
                        val g = size.width / sharpPdf.zoomWidth
                        it.nativeCanvas.drawBitmap(
                            sharpPdf.bitmap,
                            null,
                            android.graphics.RectF(
                                sharpPdf.left * g,
                                sharpPdf.top * g,
                                (sharpPdf.left + sharpPdf.bitmap.width) * g,
                                (sharpPdf.top + sharpPdf.bitmap.height) * g,
                            ),
                            PdfPaint,
                        )
                    }
                }
                // The page's tint: over the page and its PDF, under its pictures.
                PagePainter.tint(it.nativeCanvas, look, scale)
                // Read here so a stroke added onto the same picture draws the page again.
                InkPages.version(session.inkKey, page.id)
                // Pictures sit on the page, under all ink and typing, over a PDF page's content
                // (the designer). The selected one is drawn above
                // everything instead, while it is selected.
                com.atlvscw.slivernotes.note.Pictures.ready.intValue
                InkPages.page(session.inkKey, page.id)?.let { held ->
                    val skip = pictures?.selected?.takeIf { s -> s.pageId == page.id }?.itemId
                    drawPagePictures(it.nativeCanvas, held.itemsList, scale, skip)
                }
                // Typed text (item 69): over the page's pictures, under the
                // Highlighter and all ink, drawn from its items each time so it is sharp at any
                // zoom. The block being typed into is drawn as typed now by [TypingField].
                com.atlvscw.slivernotes.note.TypedFonts.loaded.intValue
                typedSeen
                InkPages.page(session.inkKey, page.id)?.let { held ->
                    // The typed text the block being typed into has here is drawn as typed now, by [TypingField].
                    val typed = typing?.liveOn(page.id)
                    // The note's page setup is read here, so a change in the Margins box draws the page again.
                    val on = com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, session.pageSetup)
                    com.atlvscw.slivernotes.note.TypedText.draw(it.nativeCanvas, held.itemsList, scale, on, typed)
                }
                // The page header: the name and this page's number, on
                // every page, in the note's typing style. Read here so a change draws it again.
                val setup = session.pageSetup
                if (setup.header) {
                    com.atlvscw.slivernotes.note.TypedText.drawHeader(
                        it.nativeCanvas, scale,
                        com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, setup),
                        index + 1, session.typingLook(),
                    )
                }
                // The Highlighter (the designer): over the page, its PDF and its
                // pictures, multiplied with them, and under all ink. Drawn from its shapes each
                // time, so it is sharp at any zoom; the newest strokes, straight from where they
                // are kept, so a stroke shows in the very drawing that switches the live layer off.
                glazeSeen
                // The Highlighter and the ink stop at the page's edges (the designer: a stroke past
                // the edge showed in the gap between pages), as the live stroke already does. The
                // strokes themselves are kept whole; only what shows is cut.
                val pageClip = it.nativeCanvas.save()
                it.nativeCanvas.clipRect(0f, 0f, size.width, size.height)
                // The eraser mask: while the area eraser moves, its path is
                // wiped out of the Highlighter and the ink here, and no ink is drawn again.
                val eraseMasks = EraseMasks.on(session.inkKey, page.id)
                if (eraseMasks.isEmpty()) {
                    InkShapes.drawGlaze(it.nativeCanvas, InkPages.glaze(session.inkKey, page.id), scale)
                } else {
                    InkShapes.drawGlazeErased(it.nativeCanvas, InkPages.glaze(session.inkKey, page.id), scale) { c ->
                        EraseMasks.draw(c, eraseMasks, scale)
                    }
                }
                // The ink goes on a layer of its own then, so only the ink is wiped.
                val eraseLayer = if (eraseMasks.isEmpty()) -1 else it.nativeCanvas.saveLayer(0f, 0f, size.width, size.height, null)
                // The newest picture, straight from where it is kept (the designer, Build 95: the
                // ink blinked out for one frame at the lift). A stroke that reaches past the old
                // picture gets a new, bigger one; the copy held here takes one more frame to catch
                // up, and the live layer is switched off with this very drawing.
                val ink = InkPages.cached(session.inkKey, page.id, widthPx) ?: inkPicture
                // Zoomed in: the part of the ink on the screen, drawn sharp.
                // It takes the place of that part of the 100% picture, which is drawn around it.
                InkPages.sharpVersion(session.inkKey, page.id)
                val sharpInk = InkPages.sharpCached(session.inkKey, page.id)?.takeIf { s -> s.baseWidthPx == widthPx }
                val sharpBox = sharpInk?.let { s ->
                    val g = size.width / s.zoomWidth
                    android.graphics.RectF(s.left * g, s.top * g, (s.left + s.bitmap.width) * g, (s.top + s.bitmap.height) * g)
                }
                if (sharpInk != null && sharpBox != null) {
                    it.nativeCanvas.drawBitmap(sharpInk.bitmap, null, sharpBox, PdfPaint)
                }
                if (ink != null) {
                    val around = if (sharpBox != null) {
                        it.nativeCanvas.save().also { _ -> it.nativeCanvas.clipOutRect(sharpBox) }
                    } else {
                        -1
                    }
                    // Drawn pixel for pixel when the page is as wide as the picture was made for.
                    val f = size.width / ink.pageWidthPx
                    it.nativeCanvas.drawBitmap(
                        ink.bitmap,
                        null,
                        android.graphics.RectF(
                            ink.left * f,
                            ink.top * f,
                            (ink.left + ink.bitmap.width) * f,
                            (ink.top + ink.bitmap.height) * f,
                        ),
                        PdfPaint,
                    )
                    if (around >= 0) it.nativeCanvas.restoreToCount(around)
                }
                if (eraseLayer >= 0) {
                    EraseMasks.draw(it.nativeCanvas, eraseMasks, scale)
                    it.nativeCanvas.restoreToCount(eraseLayer)
                }
                it.nativeCanvas.restoreToCount(pageClip)
            }
        }
        if (damaged) {
            Text(
                text = "This page could not be read",
                color = SliverColors.Graphite,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        // Item 88.9: a small page number, not part of the page. The color of the top bar's
        // icons (the designer, item 518); on a dark page, the icons' dark mode color.
        Text(
            text = "page ${index + 1}",
            color = if (hardToSee(SliverColors.InkLight, Color(look.pageColor))) SliverColors.InkDark else SliverColors.InkLight,
            fontSize = 11.sp,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 8.dp),
        )
        // The block being typed into (item 69).
        if (typing != null) TypingField(typing, page, widthPx)
        // The lasso's loop, selection and ghost on this page (items 29, 33, 36).
        if (lasso != null) LassoOnPage(lasso, page, widthPx)
        // Tape (item 100), above the ink and pictures.
        if (pictures != null) TapesOnPage(pictures.tape, page, widthPx)
        // Voice recordings and audio files (items 101, 102), above the ink, under the stickies.
        if (pictures != null) AudioStripsOnPage(pictures.audio, page, widthPx, stickyEditable, fingerDraws)
        // Sticky notes (item 6), over everything on the page.
        if (pictures != null) StickiesOnPage(pictures.stickies, page, widthPx, stickyEditable, fingerDraws, typeOn, stickyEraser, stickySideErase, stickyHighlighter)
        if (pictures != null) {
            // The pen always works a selected picture, whatever tool is picked (the designer).
            SelectedPicture(pictures, page, widthPx) { type -> type == PointerType.Stylus || canTouch(type) }
            PictureHoldMenu(pictures, page, widthPx)
            PasteBubble(pictures, page, widthPx)
        }
    }
}

/** Smooths a PDF page image when it is drawn a little larger or smaller than it was made. */
private val PdfPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

/**
 * Words that stay while something waits for the designer (the designer): "Tap where it goes" while Paste
 * waits for its tap, just under the toolbar ([toolbarBottom]), lined up with the + button's left
 * edge ([left]). Styled as the toolbar's tool tips, its own copy since those last 400 ms.
 */
@Composable
private fun WaitingTip(text: String, left: Float, toolbarBottom: Float, origin: Offset) {
    Text(
        text = text,
        color = Color(0xFFEDEDF3),
        fontSize = 13.sp,
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val edge = 4.dp.roundToPx()
                val x = (left - origin.x).roundToInt()
                    .coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                val y = (toolbarBottom - origin.y).roundToInt() + 6.dp.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .background(Color(0xFF2C2D36), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** How far the first page can be pulled away from the top edge (Horizontal: the left edge). A starting number, the designer's to tune. */
private val PULL_START = 96.dp

/**
 * Let go of a pull within this of where the pages sit and they line up (the designer: 14 dp
 * first, from pictures of it, then 28 dp on every side; not between pages, and not the pull
 * that adds a page).
 */
private val PULL_SNAP = 28.dp

/** How long the flip to the next page takes while typing in Horizontal: the designer's hand in a test, 0.4 to 0.5 s a page. */
private const val FLIP_MS = 420
