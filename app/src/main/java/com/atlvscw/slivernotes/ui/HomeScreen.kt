package com.atlvscw.slivernotes.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.note.NoteDocs
import com.atlvscw.slivernotes.note.NoteFiles
import com.atlvscw.slivernotes.note.ExportRun
import com.atlvscw.slivernotes.note.NoteExport
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.storage.Docs
import com.atlvscw.slivernotes.storage.FolderContents
import com.atlvscw.slivernotes.storage.FolderItem
import com.atlvscw.slivernotes.storage.FolderLists
import com.atlvscw.slivernotes.storage.FolderPlace
import com.atlvscw.slivernotes.storage.FolderSettings
import com.atlvscw.slivernotes.storage.Library
import com.atlvscw.slivernotes.storage.Trash
import kotlinx.coroutines.Dispatchers
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.atlvscw.slivernotes.note.ImportCanceledException
import com.atlvscw.slivernotes.note.PdfAssets
import com.atlvscw.slivernotes.note.PdfLockedException
import com.atlvscw.slivernotes.note.PdfNotes
import com.atlvscw.slivernotes.note.PreparedPdf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One level of the path from home into a folder. */
data class Crumb(val docId: String, val name: String)

/** The gray boxes the home and folder screens can show (C.7). */
private enum class HomeBox { None, NewFolder, MoveTo, RenameFolder, FolderColor, Delete, PdfNotes, SaveAs, Share, Cover }

/**
 * Home screen and the inside of a folder (items 46 to 51, 54, 55, 56; sheets 00a, 01, 01c, 01d,
 * 02, 04, 05): the grid, the + and 3-dot menus, New folder, and select mode with its selection
 * bar, with Share, Save as, Print and Cover. The open file button for pictures and text files
 * and the color wheel button come in later batches.
 */
@Composable
fun HomeScreen(
    tree: Uri,
    dark: Boolean,
    refreshKey: Int,
    aToZ: Boolean,
    onFlipSort: () -> Unit,
    onMenu: () -> Unit,
    onOpenNote: (docId: String, parentDocId: String) -> Unit,
) {
    val context = LocalContext.current
    // A phone (the designer): the +, open file and 3-dot buttons sit at the right edge there,
    // where on a wide screen they sit in from it. The + menu moves with its button.
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    // The tiles start this far in from their usual left edge (the designer, item 619): the
    // room left over at the right of a full row is split between both sides, so a full row sits
    // in the middle. A row with only a few tiles still starts at that same place.
    val screenDp = LocalConfiguration.current.screenWidthDp
    val tileShift = remember(screenDp) {
        val room = screenDp - 48
        val columns = kotlin.math.max(1, (room + 16) / 128)
        (kotlin.math.max(0, room - (columns * 128 - 16)) / 2).dp
    }
    // The Fonts box's font: new and renamed names get it (the designer).
    val nameFontId = LocalNameFontId.current
    val scope = rememberCoroutineScope()
    var plusOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf(HomeBox.None) }
    var busy by remember { mutableStateOf(false) }
    var localRefresh by remember { mutableIntStateOf(0) }
    val root = remember(tree) { Library.rootDocId(tree) }

    var path by rememberSaveable(saver = crumbSaver()) { mutableStateOf(emptyList<Crumb>()) }
    val currentId = path.lastOrNull()?.docId ?: root

    // Select mode (item 48). Picked folders and notes, by document ID.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var pickedFolders by rememberSaveable(saver = setSaver()) { mutableStateOf(emptySet<String>()) }
    var pickedNotes by rememberSaveable(saver = setSaver()) { mutableStateOf(emptySet<String>()) }
    val pickedCount = pickedFolders.size + pickedNotes.size

    // The folder is read from storage, and its list is kept (the designer: opening a folder
    // waited about a second). Then the folders inside it are read ahead, so a tap on one finds
    // its list ready.
    val read by produceState<Pair<String, FolderContents>?>(null, tree, currentId, refreshKey, localRefresh, aToZ) {
        val id = currentId
        val order = aToZ
        val list = withContext(Dispatchers.IO) {
            Library.list(context, tree, id, order).also { FolderLists.put(tree, id, order, it) }
        }
        value = id to list
        withContext(Dispatchers.IO) {
            for (folder in list.folders) {
                if (!isActive) break
                if (FolderLists.get(tree, folder.docId, order) != null) continue
                FolderLists.put(tree, folder.docId, order, Library.list(context, tree, folder.docId, order))
            }
        }
    }
    // What is shown: this folder's own fresh list; until it is read, the list kept from the last
    // time, at once; and with neither, what was on the screen, as before.
    val contents = read?.takeIf { it.first == currentId }?.second
        ?: FolderLists.get(tree, currentId, aToZ)
        ?: read?.second

    fun endSelect() {
        selecting = false
        pickedFolders = emptySet()
        pickedNotes = emptySet()
    }

    fun goTo(newPath: List<Crumb>) {
        endSelect()
        path = newPath
    }

    // Android Back closes the open box or menu first, then select mode, then goes up one folder
    // level, the same as the Back arrow (item 4). The last one listed here is asked first.
    BackHandler(enabled = path.isNotEmpty()) { goTo(path.dropLast(1)) }
    BackHandler(enabled = selecting) { endSelect() }
    BackHandler(enabled = plusOpen || moreOpen) { plusOpen = false; moreOpen = false }
    BackHandler(enabled = box != HomeBox.None) { box = HomeBox.None }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    /** Runs file work off the main thread, then refreshes the grid and ends select mode. */
    fun work(failMessage: String, block: () -> Unit) {
        if (busy) return
        busy = true
        box = HomeBox.None
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    block()
                    true
                } catch (_: Exception) {
                    false
                }
            }
            busy = false
            endSelect()
            localRefresh++
            if (!ok) toast(failMessage)
        }
    }

    // New note: a new .sliver file named "Title" in the folder the user is in, opened right away
    // (items 55, 111).
    fun newNote() {
        plusOpen = false
        moreOpen = false
        if (busy) return
        busy = true
        val parent = currentId
        val font = nameFontId
        scope.launch {
            val made = withContext(Dispatchers.IO) {
                try {
                    val title = NoteDocs.uniqueTitle(context, tree, parent, "Title")
                    val docId = NoteDocs.createFile(context, tree, parent, title)
                    NoteDocs.overwrite(context, NoteDocs.uri(tree, docId), NoteDocs.blankNoteBytes(NoteDocs.writer(context), font))
                    docId
                } catch (_: Exception) {
                    null
                }
            }
            busy = false
            if (made != null) onOpenNote(made, parent) else toast("The note could not be made.")
        }
    }

    // New folder (item 55): a real folder, with its color in the folder's settings file.
    fun makeFolder(name: String, color: Int) {
        val parent = currentId
        val font = nameFontId
        // The "Folders and titles" color of the moment (the designer); null when none is picked.
        val nameColor = NameDefaults.color
        work("The folder could not be made.") {
            val free = Docs.uniqueBase(context, tree, parent, name.trim())
            val folder = Docs.createFolder(context, tree, parent, free)
            FolderSettings.write(context, tree, folder, FolderSettings.Values(color = color, nameFont = font, startNameColor = nameColor))
        }
    }

    // Open file with PDFs (items 55, 58; Appendix B section 11): each PDF becomes a new note in the
    // folder the user is in. Several PDFs ask one note or separate notes first.
    var pickedPdfs by remember { mutableStateOf(emptyList<Uri>()) }
    var pdfJob by remember { mutableStateOf<Job?>(null) }
    var pdfProgress by remember { mutableStateOf<String?>(null) }

    fun makePdfNotes(uris: List<Uri>, oneNote: Boolean) {
        box = HomeBox.None
        if (uris.isEmpty() || pdfJob != null || busy) return
        val parent = currentId
        val font = nameFontId
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var label = "Reading the PDF"
            val shown = launch {
                delay(300)
                pdfProgress = label
            }
            val made = ArrayList<String>()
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
                        } catch (_: ImportCanceledException) {
                            throw CancellationException("Canceled")
                        } catch (_: Exception) {
                            withContext(Dispatchers.Main) { toast("This file is not a PDF Sliver Notes can open.") }
                            null
                        }
                    }
                    if (prepared != null) ready += prepared
                }
                if (ready.isEmpty()) return@launch
                label = "Making the note"
                if (pdfProgress != null) pdfProgress = label
                val groups = if (oneNote) listOf(ready) else ready.map { listOf(it) }
                for (group in groups) {
                    val docId = withContext(Dispatchers.IO) {
                        try {
                            PdfNotes.create(context, tree, parent, group[0].title, group, font, canceled = { !isActive })
                        } catch (_: ImportCanceledException) {
                            throw CancellationException("Canceled")
                        } catch (_: Exception) {
                            withContext(Dispatchers.Main) { toast("The note could not be made.") }
                            null
                        }
                    }
                    if (docId != null) made += docId
                }
            } finally {
                shown.cancel()
                pdfProgress = null
                pdfJob = null
                localRefresh++
            }
            // One new note opens right away (item 55); several stay on the grid.
            made.singleOrNull()?.let { onOpenNote(it, parent) }
        }
        pdfJob = job
        job.start()
    }
    // Open file with pictures (item 55; Appendix B section 11 rule 2; the designer): the pictures
    // picked together become one new note in the folder the user is in, one page for each picture
    // in the order picked, each where a new picture goes (item 94). With no PDFs picked too
    // ([openIt]) the note opens right away; [then] runs after (the picked PDFs).
    fun makePictureNote(uris: List<Uri>, openIt: Boolean, then: () -> Unit) {
        if (uris.isEmpty()) return then()
        if (busy) return
        busy = true
        val parent = currentId
        val font = nameFontId
        scope.launch {
            val ready = ArrayList<com.atlvscw.slivernotes.note.PreparedPicture>()
            var failed = 0
            for (uri in uris) {
                val pic = com.atlvscw.slivernotes.note.Pictures.prepare(context, uri)
                if (pic == null) {
                    failed++
                } else {
                    ready += pic
                }
            }
            // Named as a new blank note is (the designer): "Title", "Title (1)" if that is taken.
            val docId = if (ready.isEmpty()) null else withContext(Dispatchers.IO) {
                try {
                    com.atlvscw.slivernotes.note.PictureNotes.create(context, tree, parent, com.atlvscw.slivernotes.note.PictureNotes.TITLE, ready, font)
                } catch (_: Exception) {
                    null
                }
            }
            busy = false
            localRefresh++
            if (failed > 0) toast(if (failed == 1) "A picture could not be opened." else "$failed pictures could not be opened.")
            if (ready.isNotEmpty() && docId == null) toast("The note could not be made.")
            if (openIt && docId != null) onOpenNote(docId, parent) else then()
        }
    }

    // Open file with .docx files (item 712): each becomes its own new note in the folder the
    // user is in, named after the file. With nothing else picked and one file ([openIt]) the
    // note opens right away; [then] runs after (the picked PDFs).
    fun makeDocxNotes(uris: List<Uri>, openIt: Boolean, then: () -> Unit) {
        if (uris.isEmpty()) return then()
        if (busy) return
        busy = true
        val parent = currentId
        val font = nameFontId
        scope.launch {
            val made = ArrayList<String>()
            for (uri in uris) {
                try {
                    made += com.atlvscw.slivernotes.note.DocxNotes.create(context, tree, parent, uri, font)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            busy = false
            localRefresh++
            val failed = uris.size - made.size
            if (failed > 0) toast(if (failed == 1) "A .docx file could not be opened." else "$failed .docx files could not be opened.")
            if (openIt && uris.size == 1 && made.size == 1) onOpenNote(made[0], parent) else then()
        }
    }

    // The open file button's picker gives PDFs, pictures and .docx files together; each goes its own way.
    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        fun typeOf(uri: Uri): String? = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        val pictures = uris.filter { uri -> typeOf(uri)?.startsWith("image/") == true }
        // A file manager that does not know the type still gives the name.
        val docx = uris.filter { uri ->
            typeOf(uri) == com.atlvscw.slivernotes.note.Docx.MIME ||
                (uri !in pictures && com.atlvscw.slivernotes.note.NoteDocs.displayName(context, uri)?.endsWith(".docx", ignoreCase = true) == true)
        }
        val pdfs = uris - pictures.toSet() - docx.toSet()
        makePictureNote(pictures, openIt = pdfs.isEmpty() && docx.isEmpty()) {
            makeDocxNotes(docx, openIt = pdfs.isEmpty() && pictures.isEmpty()) {
                if (pdfs.size > 1) {
                    pickedPdfs = pdfs
                    box = HomeBox.PdfNotes
                } else {
                    makePdfNotes(pdfs, oneNote = true)
                }
            }
        }
    }

    val shown = contents
    val pickedFolderItems = shown?.folders?.filter { it.docId in pickedFolders }.orEmpty()
    val pickedNoteItems = shown?.notes?.filter { it.docId in pickedNotes }.orEmpty()

    fun star() {
        val all = pickedFolderItems.map { it.starred } + pickedNoteItems.map { it.starred }
        val makeStarred = all.any { !it }
        val folders = pickedFolderItems
        val notes = pickedNoteItems
        work("Some items could not be starred.") {
            for (f in folders) {
                FolderSettings.write(context, tree, f.docId, FolderSettings.Values(f.color, makeStarred))
            }
            for (n in notes) NoteFiles.setStarred(context, Docs.uri(tree, n.docId), makeStarred)
        }
    }

    fun duplicate() {
        val notes = pickedNoteItems
        val parent = currentId
        work("A note could not be duplicated.") {
            for (n in notes) NoteFiles.duplicate(context, tree, parent, n.docId, n.title)
        }
    }

    /**
     * True when a folder in [folders], or any folder inside it, holds a starred note or folder
     * (the designer: starred notes and folders cannot be deleted, also not with their folder).
     */
    fun holdsStarred(folders: List<FolderItem>): Boolean {
        val seen = HashSet<String>()
        val left = ArrayDeque(folders.map { it.docId })
        while (left.isNotEmpty()) {
            val id = left.removeFirst()
            if (!seen.add(id)) continue
            val inside = Library.list(context, tree, id)
            if (inside.folders.any { it.starred } || inside.notes.any { it.starred }) return true
            for (f in inside.folders) left.addLast(f.docId)
        }
        return false
    }

    /**
     * Delete on the selection bar (the designer): starred notes and folders cannot be deleted;
     * they must be unstarred first. Otherwise it asks "Delete these items?".
     */
    fun askDelete() {
        if (busy) return
        val folders = pickedFolderItems
        val notes = pickedNoteItems
        if (folders.any { it.starred } || notes.any { it.starred }) {
            toast("Starred notes and folders cannot be deleted. Unstar them first.")
            return
        }
        if (folders.isEmpty()) {
            box = HomeBox.Delete
            return
        }
        busy = true
        scope.launch {
            val starredInside = withContext(Dispatchers.IO) {
                try {
                    holdsStarred(folders)
                } catch (_: Exception) {
                    true
                }
            }
            busy = false
            if (starredInside) {
                toast("A folder has starred notes or folders in it. Unstar them first.")
            } else {
                box = HomeBox.Delete
            }
        }
    }

    fun deleteToTrash() {
        val folders = pickedFolderItems
        val notes = pickedNoteItems
        val parent = currentId
        val from = path.map { it.name }
        work("Some items could not be moved to Trash.") {
            // Checked again before anything moves: when any one item is starred, or holds a
            // starred note or folder, nothing at all is deleted (the designer).
            if (folders.any { it.starred } || notes.any { it.starred } || holdsStarred(folders)) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    toast("Nothing was deleted: starred notes and folders cannot be deleted. Unstar them first.")
                }
                return@work
            }
            for (f in folders) Trash.moveIn(context, tree, f.docId, f.name, true, parent, from)
            for (n in notes) Trash.moveIn(context, tree, n.docId, n.title + Library.NOTE_EXTENSION, false, parent, from)
        }
    }

    fun moveTo(target: String) {
        val folders = pickedFolderItems
        val notes = pickedNoteItems
        val parent = currentId
        if (target == parent) {
            box = HomeBox.None
            endSelect()
            return
        }
        work("Some items could not be moved.") {
            for (f in folders) {
                val free = Docs.uniqueBase(context, tree, target, f.name)
                val id = if (free != f.name) Docs.rename(context, tree, f.docId, free) else f.docId
                Docs.move(context, tree, id, parent, target)
            }
            for (n in notes) {
                val ext = Library.NOTE_EXTENSION
                val free = Docs.uniqueBase(context, tree, target, n.title, ext)
                val id = if (free != n.title) Docs.rename(context, tree, n.docId, free + ext) else n.docId
                val moved = Docs.move(context, tree, id, parent, target)
                // The note's Home screen widgets follow it to its new place (item 66).
                com.atlvscw.slivernotes.widget.NoteWidget.noteMoved(context, n.docId, moved, target)
            }
        }
    }

    // ---- Share, Save as and Print in the selection bar (items 48, 60, 64) ----
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportTitle by remember { mutableStateOf("Saving PDF") }
    var exportProgress by remember { mutableStateOf<String?>(null) }
    // What waits for Android's save screen: the kind of file and the notes.
    var saveWaiting by remember { mutableStateOf<Pair<ExportRun.Kind, List<com.atlvscw.slivernotes.storage.NoteItem>>?>(null) }
    // The .docx properties box is open for the picked notes; what it set.
    var docxAsk by remember { mutableStateOf(false) }
    var docxProps by remember { mutableStateOf<com.atlvscw.slivernotes.note.Docx.Props?>(null) }
    var printing by remember { mutableStateOf(false) }

    /**
     * Saves or shares [notes] without opening them on screen: each is read as in Trash (nothing
     * is written to it), its files made whole in the app's cache, then all of them go into the
     * one file picked ([to]), into the folder picked ([folder]), or to Android's share screen
     * (neither). Each note is its own file, named after it (items 60, 64). Cancel or a failure
     * leaves nothing in the place picked (item 62).
     */
    fun exportNotes(kind: ExportRun.Kind, notes: List<com.atlvscw.slivernotes.storage.NoteItem>, to: Uri?, folder: Uri?) {
        if (notes.isEmpty() || exportJob != null) return
        val parent = currentId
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
                val made = ArrayList<ExportRun.Made>()
                for ((n, item) in notes.withIndex()) {
                    val label = if (notes.size > 1) "Note ${n + 1} of ${notes.size}, " else ""
                    val s = NoteSession.open(context, tree, item.docId, parent, viewOnly = true)
                    try {
                        val files = ExportRun.make(context, s, kind, null, dir, label, docxProps) { words ->
                            scope.launch { if (exportJob != null) exportProgress = words }
                        }
                        if (files == null) {
                            toast("\"${item.title}\" could not be saved.")
                            return@launch
                        }
                        made += files
                    } finally {
                        s.close()
                        com.atlvscw.slivernotes.note.InkPages.closed(s.inkKey)
                    }
                }
                when {
                    to != null -> ExportRun.copyInto(context, made.first(), to)
                    folder != null -> ExportRun.copyIntoFolder(context, made, folder)
                    else -> ExportRun.share(context, made)
                }
                done = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SliverNotes", "An export could not be saved", e)
                toast("The $what could not be saved.")
            } finally {
                if (!done && to != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, to) }
                    }
                }
                exportProgress = null
                exportJob = null
                endSelect()
            }
        }
        exportTitle = "Saving $what"
        exportProgress = "Getting ready"
        exportJob = job
        job.start()
    }

    fun saveDone(uri: Uri?) {
        val waiting = saveWaiting ?: return
        saveWaiting = null
        if (uri != null) exportNotes(waiting.first, waiting.second, uri, null)
    }
    val savePdfTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { saveDone(it) }
    val savePngTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { saveDone(it) }
    val saveJpegTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { saveDone(it) }
    val saveTextTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { saveDone(it) }
    val saveMarkdownTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { saveDone(it) }
    val saveDocxTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(com.atlvscw.slivernotes.note.Docx.MIME)) { saveDone(it) }
    // Several files (two or more notes, or a note's pages as pictures): Android's folder screen.
    val saveIntoFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        val waiting = saveWaiting ?: return@rememberLauncherForActivityResult
        saveWaiting = null
        if (picked != null) exportNotes(waiting.first, waiting.second, null, picked)
    }

    /**
     * True, with the designer's words shown, when a picked note is locked (item 735): Share, Save
     * as, Print and Cover are done only from inside a locked note.
     */
    fun lockedPicked(): Boolean {
        if (pickedNoteItems.none { it.locked }) return false
        toast(
            if (pickedNoteItems.size == 1) "This note is locked. These functions can only be done from inside the note."
            else "A picked note is locked. These functions can only be done from inside the note.",
        )
        return true
    }

    /** A row of the Save as or Share box was tapped for the picked notes. */
    fun startExport(kind: ExportRun.Kind, share: Boolean) {
        box = HomeBox.None
        val notes = pickedNoteItems
        if (notes.isEmpty()) return
        if (share) {
            exportNotes(kind, notes, null, null)
            return
        }
        saveWaiting = kind to notes
        val one = notes.singleOrNull()
        if (one == null) {
            saveIntoFolder.launch(null)
            return
        }
        if (kind == ExportRun.Kind.Pdf) {
            savePdfTo.launch(NoteExport.fileName(one.title, "pdf"))
            return
        }
        if (kind == ExportRun.Kind.Text) {
            saveTextTo.launch(NoteExport.fileName(one.title, "txt"))
            return
        }
        if (kind == ExportRun.Kind.Markdown) {
            saveMarkdownTo.launch(NoteExport.fileName(one.title, "md"))
            return
        }
        if (kind == ExportRun.Kind.Docx) {
            saveDocxTo.launch(NoteExport.fileName(one.title, "docx"))
            return
        }
        // Pictures of one note: a note of one page gets its own save screen (PNG for handwriting
        // only, JPEG with photos or PDF content); more pages go into a folder.
        val parent = currentId
        scope.launch {
            val shape = try {
                val s = NoteSession.open(context, tree, one.docId, parent, viewOnly = true)
                try {
                    val info = s.pages.singleOrNull()
                    if (info == null) null else {
                        val page = s.readPage(info.id)
                        info.look.pdf != null || (page != null && com.atlvscw.slivernotes.note.Pictures.of(page.itemsList).isNotEmpty())
                    }
                } finally {
                    s.close()
                    com.atlvscw.slivernotes.note.InkPages.closed(s.inkKey)
                }
            } catch (_: Exception) {
                null
            }
            when (shape) {
                null -> saveIntoFolder.launch(null)
                true -> saveJpegTo.launch(NoteExport.fileName(one.title, "jpg"))
                false -> savePngTo.launch(NoteExport.fileName(one.title, "png"))
            }
        }
    }

    /** Print (item 60): one note only; Android's print screen with its pages. */
    fun printNote() {
        val one = pickedNoteItems.singleOrNull() ?: return
        if (printing) return
        printing = true
        val parent = currentId
        scope.launch {
            val s = try {
                NoteSession.open(context, tree, one.docId, parent, viewOnly = true)
            } catch (_: Exception) {
                printing = false
                toast("This note could not be opened.")
                return@launch
            }
            endSelect()
            ExportRun.print(context, s) {
                printing = false
                scope.launch {
                    s.close()
                    com.atlvscw.slivernotes.note.InkPages.closed(s.inkKey)
                }
            }
        }
    }

    val c = HomeColors(dark)
    Box(modifier = Modifier.fillMaxSize().background(c.screen).safeDrawingPadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selecting) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CancelX(onClick = { endSelect() })
                    Text(
                        text = "$pickedCount selected",
                        color = c.ink,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (pickedCount > 0) {
                    SelectionBar(
                        c = c,
                        folders = pickedFolders.size,
                        notes = pickedNotes.size,
                        onMove = { box = HomeBox.MoveTo },
                        onStar = { star() },
                        onRename = { box = HomeBox.RenameFolder },
                        onColor = { box = HomeBox.FolderColor },
                        onShare = {
                            // Several notes: separate PDFs, each named after its note, with no box (item 64).
                            if (!lockedPicked()) {
                                if (pickedNotes.size > 1) exportNotes(ExportRun.Kind.Pdf, pickedNoteItems, null, null)
                                else box = HomeBox.Share
                            }
                        },
                        onSaveAs = { if (!lockedPicked()) box = HomeBox.SaveAs },
                        onPrint = { if (!lockedPicked()) printNote() },
                        onCover = { if (!lockedPicked()) box = HomeBox.Cover },
                        onDuplicate = { duplicate() },
                        onDelete = { askDelete() },
                    )
                }
            } else {
                Header(
                    title = path.lastOrNull()?.name ?: "Sliver Notes",
                    inFolder = path.isNotEmpty(),
                    plusOpen = plusOpen,
                    c = c,
                    onMenu = onMenu,
                    onBack = { goTo(path.dropLast(1)) },
                    onCancel = { plusOpen = false },
                )
            }
            // The +, open file and 3-dot buttons sit just above the tiles, at the right (the designer,
            // from the designer's own mock-up). The row is there on the home
            // screen and inside folders alike, so the tiles start at the same height on both;
            // in select mode its room stays and the buttons go.
            Box(modifier = Modifier.fillMaxWidth()) {
                if (path.isNotEmpty()) {
                    // Level with the +, open file and 3-dot buttons, its home icon lined up with
                    // the tiles' left edge (the designer, item 620); it stops before the buttons.
                    // Drawn 12 dp lower so the words sit down on the line under the buttons, with
                    // the + circle's bottom (the designer, item 623); nothing under it moves.
                    Box(
                        modifier = Modifier
                            .offset(y = 12.dp)
                            .sidedPadding(top = 25.dp, start = 17.dp + tileShift, end = 4.dp + tileShift + 160.dp)
                            .height(48.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Breadcrumbs(path, c, inRow = true, onJump = { level -> goTo(path.take(level)) })
                    }
                }
                if (selecting) {
                    Spacer(Modifier.padding(top = 25.dp).height(48.dp))
                } else {
                    HeaderButtons(
                        c = c,
                        onPlus = { plusOpen = true },
                        // Open file (item 55): PDFs for now; pictures and text files come later.
                        onOpenFile = { if (!busy && pdfJob == null) pickPdfs.launch(arrayOf("application/pdf", "image/*", com.atlvscw.slivernotes.note.Docx.MIME)) },
                        onMore = { moreOpen = true },
                        // The three dots' right side lined up with the right edge of a full row of
                        // tiles (the designer, item 619): the dots sit in the middle of their 48 dp
                        // button and are about 9 dp wide, so the button reaches about 20 dp past it.
                        modifier = Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 25.dp, end = if (phone) 12.dp else 4.dp + tileShift),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // One tap on empty space ends select mode (item 48).
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = selecting,
                        onClick = { endSelect() },
                    )
                    .verticalScroll(rememberScrollState())
                    // 6 dp more room under the buttons than at first (the designer: 2, then 4 more).
                    .padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 40.dp),
            ) {
                if (shown != null) {
                    if (shown.folders.isEmpty() && shown.notes.isEmpty()) {
                        Text(
                            text = "This folder is empty. Tap + to make a note or a folder.",
                            color = c.sub,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        Grid(
                            shown,
                            c,
                            modifier = Modifier.padding(start = tileShift),
                            pickedFolders = pickedFolders,
                            pickedNotes = pickedNotes,
                            onFolder = { f ->
                                if (selecting) pickedFolders = pickedFolders.toggle(f.docId)
                                else goTo(path + Crumb(f.docId, f.name))
                            },
                            onNote = { n ->
                                if (selecting) pickedNotes = pickedNotes.toggle(n.docId)
                                else onOpenNote(n.docId, currentId)
                            },
                            onLongFolder = { f ->
                                selecting = true
                                pickedFolders = pickedFolders.toggle(f.docId)
                            },
                            onLongNote = { n ->
                                selecting = true
                                pickedNotes = pickedNotes.toggle(n.docId)
                            },
                        )
                    }
                }
            }
        }
        if (path.isEmpty() && !selecting) {
            DrawerEdge(onOpen = onMenu, modifier = if (LayoutSide.left) Modifier else Modifier.align(Alignment.TopEnd))
        }
        if (plusOpen) {
            TapOff(onDismiss = { plusOpen = false }) {
                GrayMenu(c, Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 137.dp, end = if (phone) 107.dp else 182.dp)) {
                    GrayMenuRow(SliverIcons.NewNote, "New note", c, onClick = { newNote() })
                    GrayMenuRow(SliverIcons.NewFolder, "New folder", c, onClick = {
                        plusOpen = false
                        box = HomeBox.NewFolder
                    })
                }
            }
        }
        if (moreOpen) {
            // Home 3-dot menu (item 55, sheet 01c): Select, New note, New folder, Sort.
            TapOff(onDismiss = { moreOpen = false }) {
                // Near the right edge, so it does not cover the tiles (the designer; it was 87 dp in).
                GrayMenu(c, Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 137.dp, end = 12.dp)) {
                    GrayMenuRow(SliverIcons.Select, "Select", c, onClick = {
                        moreOpen = false
                        selecting = true
                    })
                    GrayMenuRow(SliverIcons.NewNote, "New note", c, onClick = { newNote() })
                    GrayMenuRow(SliverIcons.NewFolder, "New folder", c, onClick = {
                        moreOpen = false
                        box = HomeBox.NewFolder
                    })
                    GrayMenuRow(SliverIcons.Sort, if (aToZ) "Sort: A to Z" else "Sort: Z to A", c, onClick = {
                        moreOpen = false
                        onFlipSort()
                    })
                    // The designer: looks in the folder again, for a note put there from another
                    // app while Sliver Notes stayed in front. "Refresh" on home, "Refresh folder"
                    // inside a folder.
                    GrayMenuRow(SliverIcons.Refresh, if (path.isEmpty()) "Refresh" else "Refresh folder", c, onClick = {
                        moreOpen = false
                        localRefresh++
                    })
                }
            }
        }
        when (box) {
            HomeBox.None -> Unit
            HomeBox.NewFolder -> NewFolderBox(c, onCancel = { box = HomeBox.None }, onCreate = ::makeFolder)
            HomeBox.MoveTo -> MoveToBox(
                tree = tree,
                skip = pickedFolders,
                c = c,
                onCancel = { box = HomeBox.None },
                onPick = { moveTo(it) },
            )
            HomeBox.RenameFolder -> {
                val f = pickedFolderItems.singleOrNull()
                if (f != null) RenameFolderBox(f.name, c, onCancel = { box = HomeBox.None }, onRename = { wanted ->
                    val parent = currentId
                    val font = nameFontId
                    work("The folder could not be renamed.") {
                        val clean = wanted.trim()
                        // Renaming gives the name the Fonts box's font of the moment, even when the
                        // words stay the same (the designer).
                        if (clean.isNotEmpty()) {
                            // The name also takes the "Folders and titles" color of the moment
                            // (the designer), unless the folder has a name color of its own.
                            val start = if (f.nameColor == null) NameDefaults.color else null
                            FolderSettings.write(context, tree, f.docId, FolderSettings.Values(f.color, f.starred, font, startNameColor = start))
                        }
                        if (clean.isNotEmpty() && clean != f.name) {
                            val free = if (clean.equals(f.name, ignoreCase = true)) clean
                            else Docs.uniqueBase(context, tree, parent, clean)
                            Docs.rename(context, tree, f.docId, free)
                        }
                    }
                })
            }
            HomeBox.FolderColor -> {
                val folders = pickedFolderItems
                var wheel by remember { mutableStateOf(false) }
                // A color applies to the picked folders and closes the box (item 47).
                fun applyColor(color: Int) {
                    work("The folder color could not be saved.") {
                        for (f in folders) {
                            FolderSettings.write(context, tree, f.docId, FolderSettings.Values(color, f.starred))
                        }
                    }
                }
                GrayBox("Folder color", c, onDismiss = { box = HomeBox.None }) {
                    FolderColorRows(picked = folders.singleOrNull()?.color, c = c, onPick = { applyColor(it) }, onWheel = { wheel = true })
                    androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
                    Pill("Cancel", c, Modifier.fillMaxWidth(), onClick = { box = HomeBox.None })
                }
                // The shared color picker, over the box (item 47): Cancel goes back to the box;
                // Done makes the color the newest recent, applies it and closes both.
                if (wheel) {
                    ColorPicker(
                        setName = ColorStore.PEN,
                        old = folders.singleOrNull()?.color ?: FolderSettings.DEFAULT_COLOR,
                        onEyedropper = null,
                        onDone = {
                            ColorStore.use(context, ColorStore.PEN, it)
                            wheel = false
                            applyColor(it)
                        },
                        onCancel = { wheel = false },
                    )
                }
            }
            HomeBox.PdfNotes -> GrayBox(
                "Make one note or separate notes?",
                c,
                onDismiss = { box = HomeBox.None },
                message = "${pickedPdfs.size} PDFs picked.",
            ) {
                PillPair(
                    "One note",
                    "Separate notes",
                    c,
                    onLeft = { makePdfNotes(pickedPdfs, oneNote = true) },
                    onRight = { makePdfNotes(pickedPdfs, oneNote = false) },
                )
            }
            HomeBox.SaveAs, HomeBox.Share -> HomeFormatBox(
                share = box == HomeBox.Share,
                c = c,
                onPdf = { startExport(ExportRun.Kind.Pdf, box == HomeBox.Share) },
                onPicture = { startExport(ExportRun.Kind.Picture, box == HomeBox.Share) },
                onDocx = { box = HomeBox.None; docxAsk = true },
                onText = { startExport(ExportRun.Kind.Text, box == HomeBox.Share) },
                onMarkdown = { startExport(ExportRun.Kind.Markdown, false) },
                onClose = { box = HomeBox.None },
            )
            HomeBox.Cover -> {
                pickedNoteItems.singleOrNull()?.let { note ->
                    CoverBox(
                        tree = tree,
                        note = note,
                        c = c,
                        onClose = { box = HomeBox.None },
                        onApplied = {
                            box = HomeBox.None
                            endSelect()
                            localRefresh++
                        },
                    )
                }
                // One folder picked: the folder's own Cover box (the designer).
                if (pickedNoteItems.isEmpty()) pickedFolderItems.singleOrNull()?.let { folder ->
                    FolderCoverBox(
                        tree = tree,
                        folder = folder,
                        c = c,
                        onClose = { box = HomeBox.None },
                        onApplied = {
                            box = HomeBox.None
                            endSelect()
                            localRefresh++
                        },
                    )
                }
            }
            HomeBox.Delete -> GrayBox(
                "Delete these items?",
                c,
                onDismiss = { box = HomeBox.None },
                deleteQuestion = true,
                message = "They move to Trash.",
            ) {
                PillPair("Yes", "No", c, onLeft = { deleteToTrash() }, onRight = { box = HomeBox.None })
            }
        }
        // The .docx properties box: Save goes on to the system's save screen with what it set.
        // Several notes: no Title line, each file is titled after its own note.
        if (docxAsk) {
            DocxBox(
                title = pickedNoteItems.singleOrNull()?.title,
                onSave = { props ->
                    docxAsk = false
                    docxProps = props
                    startExport(ExportRun.Kind.Docx, false)
                },
                onCancel = { docxAsk = false },
            )
        }
        // Saving or sharing picked notes: how far along, and Cancel (item 62).
        exportProgress?.let { progress ->
            GrayBox(exportTitle, c, onDismiss = {}, message = progress) {
                Pill("Cancel", c, Modifier.fillMaxWidth(), onClick = { exportJob?.cancel() })
            }
        }
        // While PDFs become notes: how far along, and Cancel, which makes nothing (item 58).
        pdfProgress?.let { progress ->
            GrayBox("Adding PDF", c, onDismiss = {}, message = progress) {
                Pill("Cancel", c, Modifier.fillMaxWidth(), onClick = { pdfJob?.cancel() })
            }
        }
    }
    BackHandler(enabled = pdfJob != null) { pdfJob?.cancel() }
    BackHandler(enabled = exportJob != null) { exportJob?.cancel() }
}

/**
 * The Save as and Share boxes on the home and folder screens (items 60, 64; sheet 05): the gray
 * box look (C.7), the title, then PDF file, Picture, for Save as .docx, Text file and, for Save
 * as, Markdown file, then Cancel. .docx, Text file and Markdown file save the typed text only.
 */
@Composable
private fun HomeFormatBox(
    share: Boolean,
    c: HomeColors,
    onPdf: () -> Unit,
    onPicture: () -> Unit,
    onDocx: () -> Unit,
    onText: () -> Unit,
    onMarkdown: () -> Unit,
    onClose: () -> Unit,
) {
    GrayBox(if (share) "Share" else "Save as", c, onDismiss = onClose, width = 380.dp) {
        FormatRow(SliverIcons.SaveAs, "PDF file", c, onPdf)
        FormatRow(SliverIcons.Cover, "Picture", c, onPicture)
        if (!share) FormatRow(SliverIcons.Rename, ".docx", c, onDocx)
        FormatRow(SliverIcons.Rename, "Text file", c, onText)
        if (!share) FormatRow(SliverIcons.Rename, "Markdown file", c, onMarkdown)
        Pill("Cancel", c, Modifier.fillMaxWidth().padding(top = 16.dp), onClick = onClose)
    }
}

@Composable
private fun FormatRow(icon: ImageVector, label: String, c: HomeColors, onTap: (() -> Unit)?) {
    val color = if (onTap == null) c.sub.copy(alpha = 0.6f) else c.menuWords
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = onTap != null) { onTap?.invoke() }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text(label, color = color, fontSize = 16.sp)
    }
}

private fun Set<String>.toggle(id: String): Set<String> = if (id in this) this - id else this + id

private fun crumbSaver() = listSaver<MutableState<List<Crumb>>, String>(
    save = { state -> state.value.flatMap { listOf(it.docId, it.name) } },
    restore = { saved -> mutableStateOf(saved.chunked(2).map { Crumb(it[0], it[1]) }) },
)

private fun setSaver() = listSaver<MutableState<Set<String>>, String>(
    save = { it.value.toList() },
    restore = { mutableStateOf(it.toSet()) },
)

@Composable
private fun Header(
    title: String,
    inFolder: Boolean,
    plusOpen: Boolean,
    c: HomeColors,
    onMenu: () -> Unit,
    onBack: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        // Drawn 40 dp lower than its place (the designer, item 621); nothing under it moves.
        modifier = Modifier.fillMaxWidth().height(64.dp).offset(y = TITLE_DROP).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // On the Right layout (item 58) the button is at the row's right end, the title beside it.
        val leftSide = LayoutSide.left
        val button: @Composable () -> Unit = {
            if (plusOpen) {
                CancelX(onClick = onCancel)
            } else if (inFolder) {
                // On the Right layout Back's arrow is turned around.
                if (leftSide) IconButton48(SliverIcons.Back, "Back", c.ink, iconSize = 36.dp, onClick = onBack)
                else BackTurned48(c.ink, onClick = onBack)
            } else {
                IconButton48(SliverIcons.Menu, "Menu", c.ink, onClick = onMenu)
            }
        }
        if (leftSide) {
        button()
        Text(
            text = title,
            color = c.title,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        } else {
            // The mirror image: the title ends right beside the button, at the row's right end.
            Text(
                text = title,
                color = c.title,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
            button()
        }
    }
}

/**
 * + (a 36 dp circle), open file and 3-dot (item 55), in their own row just above
 * the tiles (the designer). The open file button and the three dots are drawn as
 * 26 dp tall, inside the + circle's 36 (the designer), each in the middle of its button.
 */
@Composable
private fun HeaderButtons(
    c: HomeColors,
    onPlus: () -> Unit,
    onOpenFile: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // On the Right layout (item 58) the three are in mirror order: the dots, open file, then the +.
    if (!LayoutSide.left) {
        Row(modifier = modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onMore),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.MoreVertical, contentDescription = "More", tint = c.ink, modifier = Modifier.size(34.dp))
            }
            Box(
                modifier = Modifier.size(44.dp, 48.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpenFile),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.OpenFile, contentDescription = "Open file", tint = c.ink, modifier = Modifier.size(31.5.dp))
            }
            Spacer(Modifier.width(15.dp))
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onPlus),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(36.dp).background(c.plus, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Plus, contentDescription = "New", tint = Color.White, modifier = Modifier.size(23.4.dp))
                }
            }
        }
        return
    }
    Row(modifier = modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onPlus),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                // 36 dp, a tad smaller than the 40 it was (the designer, Buttons_closer_2.png).
                modifier = Modifier.size(36.dp).background(c.plus, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Plus, contentDescription = "New", tint = Color.White, modifier = Modifier.size(23.4.dp))
            }
        }
        // 34 dp between what is drawn, both gaps (they were 47).
        Spacer(Modifier.width(15.dp))
        // The page is drawn 18 x 26 dp in a 31.5 dp picture (the designer: 40 tall was too big,
        // then 29 still a little; Buttons_smaller_2.png, then Buttons_closer_2.png).
        Box(
            modifier = Modifier.size(44.dp, 48.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpenFile),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SliverIcons.OpenFile, contentDescription = "Open file", tint = c.ink, modifier = Modifier.size(31.5.dp))
        }
        // The dots are drawn 26 dp tall in a 34 dp picture, their place unchanged.
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onMore),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SliverIcons.MoreVertical, contentDescription = "More", tint = c.ink, modifier = Modifier.size(34.dp))
        }
    }
}

/** Home icon, then each folder level; tap any level to jump to it (sheet 04, pin 4). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Breadcrumbs(path: List<Crumb>, c: HomeColors, inRow: Boolean = false, onJump: (Int) -> Unit) {
    FlowRow(
        modifier = if (inRow) Modifier else Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(32.dp).clip(CircleShape).clickable { onJump(0) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(SliverIcons.Home, contentDescription = "Home", tint = c.ink, modifier = Modifier.size(18.dp))
        }
        path.forEachIndexed { i, crumb ->
            Box(modifier = Modifier.height(32.dp), contentAlignment = Alignment.Center) {
                Icon(SliverIcons.Chevron, contentDescription = null, tint = c.ink, modifier = Modifier.size(16.dp))
            }
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onJump(i + 1) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = crumb.name, color = c.ink, fontSize = 13.sp)
            }
        }
    }
}

/** Folders first, then notes, in one grid of 112 dp tiles, 16 apart (items 46, 49, 54). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Grid(
    contents: FolderContents,
    c: HomeColors,
    pickedFolders: Set<String>,
    pickedNotes: Set<String>,
    onFolder: (com.atlvscw.slivernotes.storage.FolderItem) -> Unit,
    onNote: (com.atlvscw.slivernotes.storage.NoteItem) -> Unit,
    onLongFolder: (com.atlvscw.slivernotes.storage.FolderItem) -> Unit,
    onLongNote: (com.atlvscw.slivernotes.storage.NoteItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        contents.folders.forEach { folder ->
            FolderTile(
                folder,
                onClick = { onFolder(folder) },
                onLongClick = { onLongFolder(folder) },
                picked = folder.docId in pickedFolders,
                dark = c.dark,
                nameFont = rememberSavedNameFont(folder.nameFont),
            )
        }
        contents.notes.forEach { note ->
            NoteTile(
                note,
                c,
                onClick = { onNote(note) },
                onLongClick = { onLongNote(note) },
                picked = note.docId in pickedNotes,
                nameFont = rememberSavedNameFont(note.nameFont),
            )
        }
    }
}

/**
 * The selection bar at the top middle, under the header (item 48, sheet 05). For notes: Move,
 * Star, Share, Save as, Print and Cover (one note only), Duplicate, Delete. With folders picked,
 * only what works for folders: Move, Star, Rename, Color, Delete.
 */
@Composable
private fun SelectionBar(
    c: HomeColors,
    folders: Int,
    notes: Int,
    onMove: () -> Unit,
    onStar: () -> Unit,
    onRename: () -> Unit,
    onColor: () -> Unit,
    onShare: () -> Unit,
    onSaveAs: () -> Unit,
    onPrint: () -> Unit,
    onCover: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    // The bar and everything in it are 20% bigger and it sits 12 dp lower (the designer: its
    // icons and words looked small; 4 dp in Build 227, 8 in Build 228, then 12).
    val shape = RoundedCornerShape(19.dp)
    Box(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .height(77.dp)
                .clip(shape)
                .background(c.screen)
                .border(2.dp, c.menuLine, shape)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarButton(SliverIcons.Move, "Move", c, onMove)
            BarButton(SliverIcons.StarOutline, "Star", c, onStar)
            if (folders > 0) {
                if (folders == 1 && notes == 0) BarButton(SliverIcons.Rename, "Rename", c, onRename)
                // One folder: Cover, which has the color in it (the designer). Several folders
                // keep Color, which colors them all at once.
                if (notes == 0) {
                    if (folders == 1) BarButton(SliverIcons.Cover, "Cover", c, onCover)
                    else BarButton(SliverIcons.Palette, "Color", c, onColor)
                }
            } else {
                BarButton(SliverIcons.Share, "Share", c, onShare)
                BarButton(SliverIcons.SaveAs, "Save as", c, onSaveAs)
                if (notes == 1) {
                    BarButton(SliverIcons.Print, "Print", c, onPrint)
                    BarButton(SliverIcons.Cover, "Cover", c, onCover)
                }
                BarButton(SliverIcons.Duplicate, "Duplicate", c, onDuplicate)
            }
            BarButton(SliverIcons.Trash, "Delete", c, onDelete)
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, c: HomeColors, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .widthIn(min = 67.dp)
            .height(67.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(26.4.dp))
        Text(text = label, color = c.menuWords, fontSize = 16.8.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** New folder (item 55, sheet 01d): a name and a color; Sliver purple if none is picked. */
@Composable
private fun NewFolderBox(c: HomeColors, onCancel: () -> Unit, onCreate: (String, Int) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var color by rememberSaveable { mutableStateOf<Int?>(null) }
    var wheel by remember { mutableStateOf(false) }
    fun create() {
        if (name.isNotBlank()) onCreate(name, color ?: FolderSettings.DEFAULT_COLOR)
    }
    GrayBox("New folder", c, onDismiss = onCancel) {
        NameField(name, { name = it }, c, onDone = { create() }, nameFont = LocalNameFont.current)
        androidx.compose.foundation.layout.Spacer(Modifier.height(18.dp))
        FolderColorRows(picked = color, c = c, onPick = { color = it }, onWheel = { wheel = true })
        androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
        PillPair("Cancel", "Create", c, rightIsAction = true, onLeft = onCancel, onRight = { create() })
    }
    // The shared color picker, over the box (item 47): Cancel goes back to the box; Done goes
    // back to it with that color picked, now the newest recent, and the name is kept.
    if (wheel) {
        val context = LocalContext.current
        ColorPicker(
            setName = ColorStore.PEN,
            old = color ?: FolderSettings.DEFAULT_COLOR,
            onEyedropper = null,
            onDone = {
                ColorStore.use(context, ColorStore.PEN, it)
                color = it
                wheel = false
            },
            onCancel = { wheel = false },
        )
    }
}

/** Rename folder (sheet 05): the name box starts with the folder's name. */
@Composable
private fun RenameFolderBox(current: String, c: HomeColors, onCancel: () -> Unit, onRename: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    GrayBox("Rename folder", c, onDismiss = onCancel) {
        NameField(name, { name = it }, c, onDone = { onRename(name) }, nameFont = LocalNameFont.current)
        androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
        PillPair("Cancel", "Rename", c, rightIsAction = true, onLeft = onCancel, onRight = { onRename(name) })
    }
}

/**
 * Move to (item 48, sheet 05): Home, then every folder with its subfolders under it. The picked
 * folders and everything inside them are left out, so a folder never moves into itself.
 */
@Composable
private fun MoveToBox(tree: Uri, skip: Set<String>, c: HomeColors, onCancel: () -> Unit, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val places by produceState<List<FolderPlace>?>(null, tree, skip) {
        value = withContext(Dispatchers.IO) { Library.allFolders(context, tree, skip) }
    }
    GrayBox("Move to", c, onDismiss = onCancel) {
        Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            GrayMenuRow(SliverIcons.Home, "Home (no folder)", c, onClick = { onPick(Library.rootDocId(tree)) })
            places?.forEach { place ->
                GrayMenuRow(SliverIcons.FolderOutline, place.name, c, indent = (place.depth * 20).dp, onClick = { onPick(place.docId) })
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
        Pill("Cancel", c, Modifier.fillMaxWidth(), onClick = onCancel)
    }
}

/**
 * How much lower the title row of the home and folder screens, and of the side drawer, sits
 * than it used to (the designer, item 621).
 */
internal val TITLE_DROP = 40.dp
