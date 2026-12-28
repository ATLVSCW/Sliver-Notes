package com.atlvscw.slivernotes

import android.graphics.Color as AndroidColor
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.atlvscw.slivernotes.note.IncomingNote
import com.atlvscw.slivernotes.note.NoteDocs
import com.atlvscw.slivernotes.note.NoteIO
import com.atlvscw.slivernotes.note.ReadmeNote
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.Library
import com.atlvscw.slivernotes.storage.NotesFolder
import com.atlvscw.slivernotes.ui.BackupsScreen
import com.atlvscw.slivernotes.ui.Drawer
import com.atlvscw.slivernotes.ui.DrawerActions
import com.atlvscw.slivernotes.ui.DrawerState
import com.atlvscw.slivernotes.ui.FolderPopup
import com.atlvscw.slivernotes.ui.HomeColors
import com.atlvscw.slivernotes.ui.HomeScreen
import com.atlvscw.slivernotes.ui.LocalNameFont
import com.atlvscw.slivernotes.ui.LocalNameFontId
import com.atlvscw.slivernotes.ui.NoteScreen
import com.atlvscw.slivernotes.ui.TrashScreen
import com.atlvscw.slivernotes.ui.TypingDefaults
import com.atlvscw.slivernotes.ui.rememberNameFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var crashText by mutableStateOf<String?>(null)

    private enum class FolderState { NotChosen, Missing, Ready }

    private lateinit var settings: AppSettings

    /** App lock (item 53): its settings, what is typed on the lock screen, and whether it shows. */
    private lateinit var lockStore: com.atlvscw.slivernotes.storage.AppLockStore
    private lateinit var lockEntry: com.atlvscw.slivernotes.ui.LockEntry
    private var locked by mutableStateOf(false)
    private var folderState by mutableStateOf(FolderState.NotChosen)

    /** The picked folder, as state so the screens follow a change of folder (item 103.4). */
    private var tree by mutableStateOf<Uri?>(null)

    /** Item 57: switched from the drawer at once; nothing moves. */
    private var dark by mutableStateOf(false)
    private var aToZ by mutableStateOf(true)
    private var backupsOn by mutableStateOf(true)
    private var hideNavBar by mutableStateOf(true)
    private var matchStyle by mutableStateOf(true)
    private var leftLayout by mutableStateOf(true)
    private var newMargins by mutableStateOf(com.atlvscw.slivernotes.note.PageSetup.DEFAULT)
    private var typingFont by mutableStateOf("Default")
    private var typingSize by mutableIntStateOf(12)
    private var typingColor by mutableIntStateOf(0xFF000000.toInt())

    /**
     * A .sliver file tapped in a file manager, waiting to open (Appendix B section 2 rule 1). It
     * waits through the first launch pop-up until a folder is chosen.
     */
    private var incoming by mutableStateOf<Uri?>(null)

    /** Bumped each time the app comes back, so the grid shows changes made outside it. */
    private var refreshKey by mutableIntStateOf(0)

    /** Android's own folder picker (item 103.1). Cancelling it leaves the pop-up up. */
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked: Uri? ->
            if (picked == null) return@registerForActivityResult
            try {
                NotesFolder.keepAccess(this, picked)
            } catch (_: SecurityException) {
                return@registerForActivityResult
            }
            val old = settings.notesFolder
            if (old != null && old != picked) NotesFolder.giveUpAccess(this, old)
            settings.notesFolder = picked
            tree = picked
            folderState = FolderState.Ready
            refreshKey++
            // A folder that already holds a settings file brings its settings with it.
            readSettingsFile()
        }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeIncoming(intent)
    }

    private fun takeIncoming(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { incoming = it }
        // A tap on a note widget made with Add note to (item 66), or an earlier shortcut: open that note.
        if (intent?.action == com.atlvscw.slivernotes.widget.NoteWidget.ACTION_OPEN) {
            val t = intent.getStringExtra(com.atlvscw.slivernotes.widget.NoteWidget.EXTRA_TREE)
            val d = intent.getStringExtra(com.atlvscw.slivernotes.widget.NoteWidget.EXTRA_DOC)
            val p = intent.getStringExtra(com.atlvscw.slivernotes.widget.NoteWidget.EXTRA_PARENT)
            val w = intent.getIntExtra(com.atlvscw.slivernotes.widget.NoteWidget.EXTRA_WIDGET, -1)
            if (t != null && d != null && p != null) shortcutNote = listOf(t, d, p, w.toString())
        }
    }

    /** The note a Home screen shortcut asks for: notes folder, document ID, its folder's. */
    private var shortcutNote by mutableStateOf<List<String>?>(null)

    override fun onResume() {
        super.onResume()
        refreshKey++
    }

    /**
     * App lock (item 53): back from the background after the Lock after time shows the lock
     * screen. A trip to one of Android's own screens that the app opened itself (a file or folder
     * picker, Share) does not count as leaving.
     */
    override fun onStart() {
        super.onStart()
        val away = LockSession.awayAt
        LockSession.awayAt = 0L
        LockSession.toOwnScreen = false
        if (away > 0L && !locked && lockStore.on && SystemClock.elapsedRealtime() - away >= lockStore.lockAfterMs) lockNow()
    }

    @Deprecated("Overridden only to notice the app opening another screen itself.")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        LockSession.toOwnScreen = true
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    private fun lockNow() {
        locked = true
        LockSession.locked = true
        lockEntry.clear()
        // Nothing typed on a keyboard reaches a note under the lock screen.
        currentFocus?.clearFocus()
        window.insetsController?.hide(WindowInsets.Type.ime())
    }

    /** The recent apps preview is blank while App lock is on (sheet 29 note 5). */
    private fun applyRecents() {
        setRecentsScreenshotEnabled(!lockStore.on)
    }

    /** Each pen lift counts as a pen stroke, for navigation bar hiding (master item 5). */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            val tool = ev.getToolType(ev.actionIndex)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                com.atlvscw.slivernotes.ui.NavBarStrokes.count.intValue++
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** While locked, a keyboard's number keys type the PIN and every other key is held back. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!locked || event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            when {
                code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> lockEntry.digit(this, '0' + (code - KeyEvent.KEYCODE_0))
                code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> lockEntry.digit(this, '0' + (code - KeyEvent.KEYCODE_NUMPAD_0))
                code == KeyEvent.KEYCODE_DEL -> lockEntry.delete()
            }
        }
        return true
    }

    /** The app going to the background repacks any open note, with nothing shown (Appendix B section 7). */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) NoteIO.repackOpenNotesInBackground()
        // App lock: when the app went to the background (item 53).
        if (!isChangingConfigurations && !LockSession.toOwnScreen) LockSession.awayAt = SystemClock.elapsedRealtime()
    }


    /** Android low on memory while running: the open notes drop their oldest Undo steps (item 27). */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            com.atlvscw.slivernotes.note.InkHistory.lowMemory()
            com.atlvscw.slivernotes.note.PencilTexture.lowMemory()
            com.atlvscw.slivernotes.note.TexturedInk.lowMemory()
            com.atlvscw.slivernotes.note.SmoothKept.lowMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.atlvscw.slivernotes.note.InkHistory.lowMemory()
        com.atlvscw.slivernotes.note.PencilTexture.lowMemory()
        com.atlvscw.slivernotes.note.TexturedInk.lowMemory()
        com.atlvscw.slivernotes.note.SmoothKept.lowMemory()
    }

    /** The drawer's settings, as the app holds them now, onto the screens. */
    private fun showSettings() {
        dark = settings.darkMode
        aToZ = settings.sortAToZ
        backupsOn = settings.backups
        hideNavBar = settings.hideNavBar
        matchStyle = settings.matchStyle
        leftLayout = settings.leftLayout
        com.atlvscw.slivernotes.ui.LayoutSide.left = leftLayout
        newMargins = settings.newNoteMargins
        typingFont = settings.typingFont
        typingSize = settings.typingSize
        typingColor = settings.typingColor
        com.atlvscw.slivernotes.ui.NameDefaults.load(settings)
    }

    /** Reads the settings file kept with the notes, off the main thread, and shows what it changed. */
    private fun readSettingsFile() {
        val app = applicationContext
        kotlin.concurrent.thread {
            if (com.atlvscw.slivernotes.storage.DataFolder.Settings.read(app)) {
                runOnUiThread {
                    showSettings()
                    applyBars()
                    refreshKey++
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The crash catcher (the designer): a crash saves its error text for the next launch.
        CrashLog.install(this)
        crashText = CrashLog.read(this)
        // The cache's PDF copies are brought under 4 GB, oldest used first (the designer).
        com.atlvscw.slivernotes.note.NoteIO.trimPdfCache(applicationContext)
        // The size of a dp on the page, for pen shapes with a length in dp (the Fountain's taper).
        com.atlvscw.slivernotes.note.InkShapes.ptPerDp = com.atlvscw.slivernotes.note.Pens.ptPerDp(this)
        // The Textured brush's paper grain is one screen pixel a value at 100%.
        com.atlvscw.slivernotes.note.TexturedInk.pxPerDp = resources.displayMetrics.density
        settings = AppSettings(this)
        showSettings()
        tree = settings.notesFolder
        applyBars()
        // The drawer's settings also live in a file with the notes (the designer): a change is
        // written there, and the file is read once now.
        com.atlvscw.slivernotes.storage.DataFolder.Settings.watch(this)
        if (savedInstanceState == null) readSettingsFile()
        // App lock (item 53): on launch the lock screen shows before anything else. Turning the
        // tablet keeps whatever it was.
        lockStore = com.atlvscw.slivernotes.storage.AppLockStore(this)
        lockEntry = com.atlvscw.slivernotes.ui.LockEntry(lockStore) {
            locked = false
            LockSession.locked = false
        }
        locked = LockSession.locked ?: lockStore.on
        LockSession.locked = locked
        applyRecents()

        folderState = when (val folder = settings.notesFolder) {
            null -> FolderState.NotChosen
            else -> if (NotesFolder.isReachable(this, folder)) FolderState.Ready else FolderState.Missing
        }

        if (savedInstanceState == null) takeIncoming(intent)

        // Notes that were not closed cleanly are finished quietly first (Appendix B section 8).
        if (savedInstanceState == null) {
            val app = applicationContext
            NoteIO.post {
                // Nothing of a locked note stays readable past the app's start.
                NoteIO.wipeLockedScratch(app)
                val messages = NoteIO.recoverAll(app)
                runOnUiThread {
                    messages.forEach { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
                    refreshKey++
                }
            }
        }

        setContent {
            // No vibration anywhere in the app (the designer): every built-in vibration, such
            // as on a long-press or when selecting text, goes to one that does nothing.
            // No tap sound either: Compose plays Android's click sound on taps unless it is told
            // not to for everything inside.
            CompositionLocalProvider(LocalHapticFeedback provides NoHaptics) {
                SoundEffectOnInteraction(enabled = false) {
                    App()
                    // After a crash: the error text, to copy; Close deletes it.
                    crashText?.let { text ->
                        CrashBox(
                            text,
                            onCopy = {
                                CrashLog.copy(this@MainActivity, text)
                                Toast.makeText(this@MainActivity, "Copied", Toast.LENGTH_SHORT).show()
                            },
                            onClose = {
                                CrashLog.clear(this@MainActivity)
                                crashText = null
                            },
                        )
                    }
                    // The lock screen over everything (item 53, sheet 29); Back leaves the app.
                    if (locked) {
                        com.atlvscw.slivernotes.ui.LockScreen(
                            dark = dark,
                            entry = lockEntry,
                            pinLength = lockStore.pinLength,
                            onLeave = { moveTaskToBack(true) },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun App() {
        // No sound on any tap (the designer): Android's own touch sound is turned off for the
        // whole app. Recordings playing back on the page (items 101, 102) are not touch sounds.
        val view = LocalView.current
        SideEffect {
            view.isSoundEffectsEnabled = false
            view.rootView.isSoundEffectsEnabled = false
        }
        val dark = dark
        when (folderState) {
            FolderState.NotChosen -> FolderPopup(
                title = stringResource(R.string.first_launch_title),
                buttonText = stringResource(R.string.open_files),
                darkMode = dark,
                onOpenFiles = { pickFolder.launch(null) },
                note = stringResource(R.string.first_launch_note),
            )
            FolderState.Missing -> FolderPopup(
                title = stringResource(R.string.reselect_folder_title),
                buttonText = stringResource(R.string.open_files),
                darkMode = dark,
                onOpenFiles = { pickFolder.launch(settings.notesFolder) },
            )
            FolderState.Ready -> tree?.let { tree ->
                // Note and folder names use the Fonts box's "Folders and titles" font (item 86; its
                // own setting since the designer). Each name keeps the font it was made or last
                // renamed in (the designer).
                CompositionLocalProvider(
                    LocalNameFont provides rememberNameFont(com.atlvscw.slivernotes.ui.NameDefaults.font),
                    LocalNameFontId provides com.atlvscw.slivernotes.ui.NameDefaults.font,
                ) {
                    key(tree) { Ready(tree, dark) }
                }
            }
        }
    }

    private fun applyBars() {
        val bars = if (dark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    }

    /** The app once a folder is chosen: home with its drawer, Trash, Backups, and an open note. */
    @Composable
    private fun Ready(tree: Uri, dark: Boolean) {
        // The open note: its document ID, its folder's, and whether it came from Trash (read-only).
        var openNote by rememberSaveable { mutableStateOf<List<String>?>(null) }
        var screen by rememberSaveable { mutableStateOf(SCREEN_HOME) }
        var drawerOpen by rememberSaveable { mutableStateOf(false) }
        val homeState = rememberSaveableStateHolder()
        val context = LocalContext.current
        val folderName by produceState("", tree) {
            value = withContext(Dispatchers.IO) {
                NoteDocs.displayName(context, NoteDocs.uri(tree, Library.rootDocId(tree))) ?: ""
            }
        }

        // A tapped .sliver file: an open note saves and closes first, then the file opens
        // (Appendix B section 2 rule 1). Runs on the note thread, after any save in progress.
        val waiting = incoming
        LaunchedEffect(waiting, openNote == null) {
            if (waiting == null || openNote != null) return@LaunchedEffect
            // A PDF or a picture from a file manager's Open with list becomes a new note on
            // home (Appendix B section 2 rule 1.3). A big PDF takes a while with nothing to see.
            val kind = withContext(Dispatchers.IO) { com.atlvscw.slivernotes.note.IncomingFile.kindOf(context, waiting) }
            if (kind == com.atlvscw.slivernotes.note.IncomingFile.Kind.PDF) {
                Toast.makeText(context, "Making a note from the PDF", Toast.LENGTH_SHORT).show()
            }
            val result = com.atlvscw.slivernotes.note.IncomingFile.bring(context, tree, waiting, kind, com.atlvscw.slivernotes.ui.NameDefaults.font)
            incoming = null
            when (result) {
                is IncomingNote.Result.Open -> {
                    refreshKey++
                    openNote = listOf(result.docId, result.parentDocId, "rw")
                }
                is IncomingNote.Result.Problem -> Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }

        // A Home screen shortcut (item 66): an open note saves and closes first, as for a tapped
        // file, then the shortcut's note opens. A note that was moved, renamed or deleted since
        // the shortcut was made cannot be found by it.
        val wanted = shortcutNote
        LaunchedEffect(wanted, openNote == null) {
            if (wanted == null) return@LaunchedEffect
            val open = openNote
            if (open != null && open[0] == wanted[1] && open[2] == "rw") {
                shortcutNote = null
                return@LaunchedEffect
            }
            if (open != null) return@LaunchedEffect
            if (wanted[0] != tree.toString()) {
                shortcutNote = null
                Toast.makeText(context, "This shortcut is for a note in another notes folder.", Toast.LENGTH_LONG).show()
                return@LaunchedEffect
            }
            // shortcutNote is cleared only once the note is found: clearing it earlier restarts
            // this effect and cancels the search, and the app stayed on the home screen (the designer's
            // Build 164 report).
            // Found where it is now, even if it was moved or renamed since (searched for if needed).
            val widget = wanted.getOrNull(3)?.toIntOrNull()?.takeIf { it >= 0 }
            val found = withContext(Dispatchers.IO) {
                runCatching { com.atlvscw.slivernotes.widget.NoteWidget.find(context, widget, wanted[0], wanted[1], wanted[2]) }.getOrNull()
            }
            shortcutNote = null
            if (found != null) {
                screen = SCREEN_HOME
                drawerOpen = false
                openNote = listOf(found.doc, found.parent, "rw")
            } else {
                Toast.makeText(context, "This note was deleted or is in Trash.", Toast.LENGTH_LONG).show()
            }
        }

        val note = openNote
        if (note != null) {
            // In a note, Android's navigation bar hides (master item 5), if the drawer's switch is on.
            if (hideNavBar && note[2] != "ro") com.atlvscw.slivernotes.ui.NavBarHider(window)
            NoteScreen(
                tree = tree,
                docId = note[0],
                parentDocId = note[1],
                dark = dark,
                readOnly = note[2] == "ro",
                onClose = {
                    openNote = null
                    refreshKey++
                },
                onDocChanged = { newId -> openNote = listOf(newId, note[1], note[2]) },
                leaveNow = incoming != null || (shortcutNote != null && shortcutNote?.getOrNull(1) != note[0]),
            )
            return
        }
        when (screen) {
            SCREEN_TRASH -> TrashScreen(
                tree = tree,
                dark = dark,
                refreshKey = refreshKey,
                // Back returns to the open drawer (item 86).
                onBack = {
                    screen = SCREEN_HOME
                    drawerOpen = true
                },
                onOpenNote = { docId, holder -> openNote = listOf(docId, holder, "ro") },
            )
            // App lock (item 53, sheet 29b), full screen; Back returns to the open drawer.
            SCREEN_APPLOCK -> com.atlvscw.slivernotes.ui.AppLockScreen(
                dark = dark,
                store = lockStore,
                onBack = {
                    screen = SCREEN_HOME
                    drawerOpen = true
                },
                onLockChanged = { applyRecents() },
            )
            SCREEN_BACKUPS -> BackupsScreen(
                tree = tree,
                dark = dark,
                aToZ = aToZ,
                backupsOn = backupsOn,
                onBackupsOn = {
                    backupsOn = it
                    settings.backups = it
                },
                onBack = {
                    screen = SCREEN_HOME
                    drawerOpen = true
                    refreshKey++
                },
            )
            else -> Box(modifier = Modifier.fillMaxSize()) {
                val readmeScope = androidx.compose.runtime.rememberCoroutineScope()
                homeState.SaveableStateProvider("home") {
                    HomeScreen(
                        tree = tree,
                        dark = dark,
                        refreshKey = refreshKey,
                        aToZ = aToZ,
                        onFlipSort = {
                            aToZ = !aToZ
                            settings.sortAToZ = aToZ
                        },
                        onMenu = { drawerOpen = true },
                        onOpenNote = { docId, parentDocId -> openNote = listOf(docId, parentDocId, "rw") },
                    )
                }
                if (drawerOpen) {
                    Drawer(
                        c = HomeColors(dark),
                        state = DrawerState(
                            folderName, aToZ, hideNavBar, matchStyle,
                            TypingDefaults(typingFont, typingSize, typingColor),
                            newMargins,
                            leftLayout = leftLayout,
                        ),
                        actions = DrawerActions(
                            onLeftLayout = {
                                leftLayout = it
                                settings.leftLayout = it
                                com.atlvscw.slivernotes.ui.LayoutSide.left = it
                            },
                            onDarkMode = {
                                this@MainActivity.dark = !dark
                                settings.darkMode = !dark
                                applyBars()
                            },
                            onTrash = {
                                drawerOpen = false
                                screen = SCREEN_TRASH
                            },
                            onSort = {
                                aToZ = it
                                settings.sortAToZ = it
                            },
                            onHideNavBar = {
                                hideNavBar = it
                                settings.hideNavBar = it
                            },
                            onMatchStyle = {
                                matchStyle = it
                                settings.matchStyle = it
                            },
                            onNewMargins = {
                                settings.newNoteMargins = it
                                newMargins = settings.newNoteMargins
                            },
                            onTypingFont = {
                                typingFont = it
                                settings.typingFont = it
                            },
                            onTypingSize = {
                                typingSize = it
                                settings.typingSize = it
                            },
                            onTypingColor = {
                                typingColor = it
                                settings.typingColor = it
                            },
                            onChangeFolder = { pickFolder.launch(settings.notesFolder) },
                            onBackups = {
                                drawerOpen = false
                                screen = SCREEN_BACKUPS
                            },
                            onAppLock = {
                                drawerOpen = false
                                screen = SCREEN_APPLOCK
                            },
                            // A new Readme note on home, never opened by itself.
                            onReadme = {
                                drawerOpen = false
                                readmeScope.launch {
                                    val made = withContext(Dispatchers.IO) {
                                        try {
                                            val root = Library.rootDocId(tree)
                                            val title = NoteDocs.uniqueTitle(context, tree, root, ReadmeNote.TITLE)
                                            val docId = NoteDocs.createFile(context, tree, root, title)
                                            NoteDocs.overwrite(
                                                context,
                                                NoteDocs.uri(tree, docId),
                                                ReadmeNote.bytes(context, NoteDocs.writer(context)),
                                            )
                                            true
                                        } catch (_: Exception) {
                                            false
                                        }
                                    }
                                    refreshKey++
                                    if (!made) Toast.makeText(context, "The Readme could not be made.", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ),
                        onClose = { drawerOpen = false },
                    )
                }
            }
        }
    }

    private object NoHaptics : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
    }

    private companion object {
        const val SCREEN_HOME = "home"
        const val SCREEN_TRASH = "trash"
        const val SCREEN_BACKUPS = "backups"
        const val SCREEN_APPLOCK = "applock"
    }
}

/**
 * App lock for as long as the app's process lives (item 53): whether the lock screen is up, when
 * the app went to the background, and whether it only opened one of Android's own screens.
 */
private object LockSession {
    var locked: Boolean? = null
    var awayAt = 0L
    var toOwnScreen = false
}
