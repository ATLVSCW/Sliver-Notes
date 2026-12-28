package com.atlvscw.slivernotes.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Backups
import com.atlvscw.slivernotes.storage.FolderContents
import com.atlvscw.slivernotes.storage.Library
import com.atlvscw.slivernotes.storage.NoteItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backups (item 105, sheet 38): the on/off switch, then the folders and notes laid out like the
 * home screen. Tapping a note lists its backups; tapping one releases an exact copy of the note
 * beside it, named with -backup. The note itself never changes. Notes in Trash do not appear.
 */
@Composable
fun BackupsScreen(
    tree: Uri,
    dark: Boolean,
    aToZ: Boolean,
    backupsOn: Boolean,
    onBackupsOn: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = HomeColors(dark)
    val root = remember(tree) { Library.rootDocId(tree) }
    var path by rememberSaveable(saver = backupCrumbSaver()) { mutableStateOf(emptyList<Crumb>()) }
    val currentId = path.lastOrNull()?.docId ?: root
    var localRefresh by remember { mutableIntStateOf(0) }
    var openNote by remember { mutableStateOf<NoteItem?>(null) }
    var askTime by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A locked note (item 735): its password is asked before its backups show. The password and
    // the list it opened are kept only while that note's boxes are up.
    var askPassword by remember { mutableStateOf<NoteItem?>(null) }
    var wrongPassword by remember { mutableStateOf(false) }
    var tryingPassword by remember { mutableStateOf(false) }
    var lockedPassword by remember { mutableStateOf<String?>(null) }
    var lockedTimes by remember { mutableStateOf<List<String>?>(null) }

    val contents by produceState<FolderContents?>(null, tree, currentId, localRefresh, aToZ) {
        value = withContext(Dispatchers.IO) { Library.list(context, tree, currentId, aToZ) }
    }

    BackHandler { onBack() }
    BackHandler(enabled = path.isNotEmpty()) { path = path.dropLast(1) }
    BackHandler(enabled = openNote != null) { openNote = null; askTime = null }
    BackHandler(enabled = askTime != null) { askTime = null }

    fun release(note: NoteItem, time: String) {
        if (busy) return
        busy = true
        askTime = null
        openNote = null
        val parent = currentId
        val password = lockedPassword
        scope.launch {
            val made = withContext(Dispatchers.IO) {
                try {
                    // A locked note's copy comes out locked, under the same password.
                    if (note.locked) Backups.releaseLocked(context, tree, parent, note.docId, note.title, time, password.orEmpty())
                    else Backups.release(context, tree, parent, note.docId, note.title, time)
                } catch (_: Exception) {
                    null
                }
            }
            busy = false
            localRefresh++
            val message = if (made != null) "Released as \"$made\"." else "This backup could not be released."
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(c.screen).safeDrawingPadding()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // The Right layout (item 58): the title, then Back with its arrow turned, at the right end.
            val leftSide = LayoutSide.left
            Row(
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (leftSide) Arrangement.Start else Arrangement.End,
            ) {
                if (leftSide) {
                IconButton48(SliverIcons.Back, "Back", c.ink, iconSize = 36.dp, onClick = {
                    if (path.isNotEmpty()) path = path.dropLast(1) else onBack()
                })
                }
                Text(
                    text = path.lastOrNull()?.name ?: "Backups",
                    color = c.title,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (!leftSide) {
                    BackTurned48(c.ink, onClick = { if (path.isNotEmpty()) path = path.dropLast(1) else onBack() })
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 40.dp),
            ) {
                val shape = RoundedCornerShape(14.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(shape)
                        .background(c.rowFill)
                        .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
                        .clickable { onBackupsOn(!backupsOn) }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leftSide) {
                    Text(text = "Backups", color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    SliverSwitch(backupsOn, onBackupsOn)
                    } else {
                        // The switch at the card's left, the word at its right.
                        SliverSwitch(backupsOn, onBackupsOn)
                        Spacer(Modifier.weight(1f))
                        Text(text = "Backups", color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(Modifier.height(20.dp))
                val shown = contents
                if (shown != null) {
                    BackupsGrid(
                        shown,
                        c,
                        onFolder = { f -> path = path + Crumb(f.docId, f.name) },
                        onNote = { n ->
                            lockedPassword = null
                            lockedTimes = null
                            wrongPassword = false
                            if (n.locked) askPassword = n else openNote = n
                        },
                    )
                }
            }
        }
        val asked = askPassword
        LockedRecents(asked != null)
        // Once the locked note's boxes are closed its password is kept no longer.
        LaunchedEffect(asked, openNote) {
            if (asked == null && openNote == null) {
                lockedPassword = null
                lockedTimes = null
            }
        }
        if (asked != null) {
            LockPasswordBox(
                wrong = wrongPassword,
                busy = tryingPassword,
                onOpen = { typed ->
                    tryingPassword = true
                    scope.launch {
                        val list = withContext(Dispatchers.IO) {
                            Backups.listLocked(context, com.atlvscw.slivernotes.storage.Docs.uri(tree, asked.docId), typed)
                        }
                        tryingPassword = false
                        if (askPassword != asked) return@launch
                        if (list == null) {
                            wrongPassword = true
                        } else {
                            wrongPassword = false
                            lockedPassword = typed
                            lockedTimes = list
                            askPassword = null
                            openNote = asked
                        }
                    }
                },
                onCancel = { askPassword = null; wrongPassword = false },
            )
        }
        val note = openNote
        if (note != null && askTime == null) {
            BackupListBox(tree, note, c, onCancel = { openNote = null }, onPick = { askTime = it }, given = if (note.locked) lockedTimes else null)
        }
        val time = askTime
        if (note != null && time != null) {
            GrayBox("Release a backup of this note?", c, onDismiss = { askTime = null }) {
                PillPair("Yes", "No", c, onLeft = { release(note, time) }, onRight = { askTime = null })
            }
        }
    }
}

private fun backupCrumbSaver() = listSaver<MutableState<List<Crumb>>, String>(
    save = { state -> state.value.flatMap { listOf(it.docId, it.name) } },
    restore = { saved -> mutableStateOf(saved.chunked(2).map { Crumb(it[0], it[1]) }) },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupsGrid(
    contents: FolderContents,
    c: HomeColors,
    onFolder: (com.atlvscw.slivernotes.storage.FolderItem) -> Unit,
    onNote: (NoteItem) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        contents.folders.forEach { folder -> FolderTile(folder, onClick = { onFolder(folder) }, dark = c.dark) }
        contents.notes.forEach { note -> NoteTile(note, c, onClick = { onNote(note) }) }
    }
}

/** The note's backups by date and time, newest first, then Cancel (sheet 38). */
@Composable
private fun BackupListBox(
    tree: Uri,
    note: NoteItem,
    c: HomeColors,
    onCancel: () -> Unit,
    onPick: (String) -> Unit,
    given: List<String>? = null,
) {
    val context = LocalContext.current
    // [given]: a locked note's list, already read with its password.
    val times by produceState<List<String>?>(given, note.docId) {
        if (given == null) {
            value = withContext(Dispatchers.IO) {
                Backups.list(context, com.atlvscw.slivernotes.storage.Docs.uri(tree, note.docId))
            }
        }
    }
    GrayBox(note.title, c, onDismiss = onCancel) {
        val list = times
        if (list != null && list.isEmpty()) {
            Text(text = "No backups yet", color = c.sub, fontSize = 14.sp, modifier = Modifier.padding(bottom = 16.dp))
        } else if (list != null) {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (t in list) {
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(shape)
                            .background(c.rowFill)
                            .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
                            .clickable { onPick(t) }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(text = backupDate(t), color = c.menuWords, fontSize = 16.sp)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Pill("Cancel", c, Modifier.fillMaxWidth(), onClick = onCancel)
    }
}

/** "Nov 3, 2026, 5:45 PM" in the device's own time (sheet 38). */
private fun backupDate(time: String): String {
    val millis = Backups.millis(time) ?: return time
    return SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(millis))
}
