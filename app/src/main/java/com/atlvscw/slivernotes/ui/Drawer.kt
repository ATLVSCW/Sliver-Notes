package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import com.atlvscw.slivernotes.storage.AddedFont
import com.atlvscw.slivernotes.storage.FontStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the drawer shows and changes (items 57, 86, 103.2). */
class DrawerState(
    val folderName: String,
    val aToZ: Boolean,
    val hideNavBar: Boolean,
    val matchStyle: Boolean,
    val typing: TypingDefaults,
    /** The margins a new note starts with. */
    val newMargins: com.atlvscw.slivernotes.note.PageSetup,
    /** The layout switch (item 58): on is the Left layout. */
    val leftLayout: Boolean = true,
)

class DrawerActions(
    val onDarkMode: () -> Unit,
    val onTrash: () -> Unit,
    val onSort: (Boolean) -> Unit,
    val onHideNavBar: (Boolean) -> Unit,
    val onMatchStyle: (Boolean) -> Unit,
    val onNewMargins: (com.atlvscw.slivernotes.note.PageSetup) -> Unit,
    val onTypingFont: (String) -> Unit,
    val onTypingSize: (Int) -> Unit,
    val onTypingColor: (Int) -> Unit,
    val onChangeFolder: () -> Unit,
    val onBackups: () -> Unit,
    /** Yes to the Readme question: make a new Readme note on home. */
    val onReadme: () -> Unit,
    /** Opens the App lock screen full screen (item 53); with no PIN yet it starts at "Choose a PIN". */
    val onAppLock: () -> Unit = {},
    val onLeftLayout: (Boolean) -> Unit = {},
)

/**
 * A thin strip along the left edge: dragging right from it opens the drawer (item 103.2). On the
 * Right layout (item 58) the caller puts it at the right edge with [modifier], and dragging left opens.
 */
@Composable
fun DrawerEdge(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val openAfter = with(density) { 24.dp.toPx() }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(16.dp)
            .pointerInput(Unit) {
                var moved = 0f
                detectHorizontalDragGestures(
                    onDragStart = { moved = 0f },
                    onHorizontalDrag = { change, amount ->
                        moved += if (LayoutSide.left) amount else -amount
                        if (moved > openAfter) {
                            change.consume()
                            onOpen()
                        }
                    },
                )
            }
            .pointerInput(Unit) { detectTapGestures { onOpen() } },
    )
}

/**
 * The home screen's side drawer (items 57, 86, 103.2; sheets 00b, 01b): 300 dp, the home gray
 * with a 2 dp line on its top, bottom and right; Dark mode and Trash, a thin line, then every
 * setting, scrolling inside the drawer. The home screen is dimmed behind it.
 */
@Composable
fun Drawer(c: HomeColors, state: DrawerState, actions: DrawerActions, onClose: () -> Unit) {
    var askFolder by remember { mutableStateOf(false) }
    // The Readme question (the designer; mock Readme_Mock_5): beside the drawer, lined up with
    // the Readme row. Where that row's middle is and where this screen starts, in pixels.
    var askReadme by remember { mutableStateOf(false) }
    // "Would you like to set an app PIN?" (item 53, sheet 29b), placed like the Readme question.
    var askLock by remember { mutableStateOf(false) }
    var lockRowMid by remember { mutableIntStateOf(0) }
    var lockBoxH by remember { mutableIntStateOf(0) }
    var readmeRowMid by remember { mutableIntStateOf(0) }
    var screenTop by remember { mutableIntStateOf(0) }
    var screenH by remember { mutableIntStateOf(0) }
    var readmeBoxH by remember { mutableIntStateOf(0) }
    var fontsOpen by rememberSaveable { mutableStateOf(false) }
    var marginsOpen by rememberSaveable { mutableStateOf(false) }
    // The Page size and style screen for new notes (item 41; the designer).
    var styleOpen by rememberSaveable { mutableStateOf(false) }
    var styleSummary by remember { mutableStateOf(newNoteSummary(com.atlvscw.slivernotes.note.NewNoteLook.current)) }
    // Export and bake quality (items 35, 36): a small pop-up beside the drawer, lined up with
    // its row like the App lock question. Each switch is saved the moment it flips.
    var qualityOpen by remember { mutableStateOf(false) }
    var qualityRowMid by remember { mutableIntStateOf(0) }
    var qualityBoxH by remember { mutableIntStateOf(0) }
    // The added fonts, for the Fonts row's second line and the Fonts box (item 86).
    val context = LocalContext.current
    val exportSettings = remember { com.atlvscw.slivernotes.storage.AppSettings(context) }
    var highQuality by remember { mutableStateOf(exportSettings.highQuality) }
    var originalPictures by remember { mutableStateOf(exportSettings.originalPictures) }
    // Docx settings (item 702): a pop-up beside the drawer, lined up with its row like the
    // quality one. Each line is saved the moment it changes.
    var docxOpen by remember { mutableStateOf(false) }
    var docxRowMid by remember { mutableIntStateOf(0) }
    var docxBoxH by remember { mutableIntStateOf(0) }
    var docxAuthor by remember { mutableStateOf(exportSettings.docxAuthor) }
    var docxKeepColor by remember { mutableStateOf(exportSettings.docxKeepColor) }
    var docxFontDefault by remember { mutableStateOf(exportSettings.docxFontDefault) }
    var docxFontSerif by remember { mutableStateOf(exportSettings.docxFontSerif) }
    var docxFontMono by remember { mutableStateOf(exportSettings.docxFontMono) }
    var fontsVersion by remember { mutableIntStateOf(0) }
    var addedFonts by remember { mutableStateOf<List<AddedFont>>(emptyList()) }
    LaunchedEffect(fontsVersion) {
        addedFonts = withContext(Dispatchers.IO) {
            // The Sliver Fonts folder in the notes folder is where the fonts live.
            FontStore(context).run {
                try {
                    sync()
                } catch (_: Exception) {
                    // The folder could not be read; the fonts the app already has still show.
                }
                list()
            }
        }
    }
    BackHandler { onClose() }
    BackHandler(enabled = askFolder) { askFolder = false }
    BackHandler(enabled = askReadme) { askReadme = false }
    BackHandler(enabled = askLock) { askLock = false }
    BackHandler(enabled = qualityOpen) { qualityOpen = false }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                screenTop = it.positionInRoot().y.roundToInt()
                screenH = it.size.height
            },
    ) {
        // The dimmed home screen; a tap on it closes the drawer.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.4f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
        val line = c.menuLine
        // The Right layout (item 58): the drawer sits at the right edge, its line on its left.
        val leftSide = LayoutSide.left
        Column(
            modifier = Modifier
                .align(sided(Alignment.TopStart))
                .fillMaxHeight()
                .width(300.dp)
                .background(c.screen)
                .drawBehind {
                    val w = 2.dp.toPx()
                    drawLine(line, Offset(0f, w / 2), Offset(size.width, w / 2), w)
                    drawLine(line, Offset(0f, size.height - w / 2), Offset(size.width, size.height - w / 2), w)
                    val x = if (leftSide) size.width - w / 2 else w / 2
                    drawLine(line, Offset(x, 0f), Offset(x, size.height), w)
                }
                .pointerInput(Unit) { detectTapGestures { } }
                .safeDrawingPadding(),
        ) {
            Row(
                // As low as the home screen's title (item 621).
                modifier = Modifier.fillMaxWidth().padding(top = TITLE_DROP).height(64.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // On the Right layout the row is the Left layout's mirror image, as home's is: the
                // title ends right beside the button, at the row's right end.
                if (leftSide) {
                IconButton48(SliverIcons.Menu, "Close menu", c.ink, onClick = onClose)
                Text(
                    text = "Sliver Notes",
                    color = c.title,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 4.dp),
                )
                } else {
                    Text(
                        text = "Sliver Notes",
                        color = c.title,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                    )
                    IconButton48(SliverIcons.Menu, "Close menu", c.ink, onClick = onClose)
                }
            }
            ThinLine(c)
            TopRow(SliverIcons.DarkMode, "Dark mode", c, actions.onDarkMode)
            TopRow(SliverIcons.Trash, "Trash", c, actions.onTrash)
            ThinLine(c)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Heading("Notes", c)
                // Opens the Page size and style pop-up beside the drawer (item 41; the designer),
                // outlined while it is open; the margins for new notes open from its Margins row.
                SettingRow(
                    "Page size and style for new notes",
                    styleSummary,
                    c,
                    chevron = true,
                    lit = styleOpen,
                    onClick = { styleOpen = true },
                )
                SettingSwitch("Sort", if (state.aToZ) "A to Z" else "Z to A", c, state.aToZ, actions.onSort)
                Heading("Writing", c)
                SettingSwitch("Hide navigation bar while editing", "After 10 seconds or 4 pen strokes", c, state.hideNavBar, actions.onHideNavBar)
                SettingSwitch("Match style when pasting", null, c, state.matchStyle, actions.onMatchStyle)
                SettingRow("Fonts", typingSummary(state.typing, addedFonts), c, chevron = true, onClick = { fontsOpen = true })
                Heading("Saving", c)
                SettingRow("Choose folder location", state.folderName, c, chevron = true, onClick = { askFolder = true })
                SettingRow("Backups", "Up to 30 per note", c, chevron = true, onClick = actions.onBackups)
                // Export and bake quality (items 35, 36): the small line says what is on.
                Box(
                    modifier = Modifier.onGloballyPositioned {
                        qualityRowMid = (it.positionInRoot().y + it.size.height / 2f).roundToInt()
                    },
                ) {
                    SettingRow(
                        "Export and bake quality",
                        (if (highQuality) "600 dots per inch" else "300 dots per inch") +
                            (if (originalPictures) ", original pictures" else ""),
                        c,
                        chevron = true,
                        lit = qualityOpen,
                        onClick = { qualityOpen = true },
                    )
                }
                // Docx settings (item 702): the small line says the author and the page color choice.
                Box(
                    modifier = Modifier.onGloballyPositioned {
                        docxRowMid = (it.positionInRoot().y + it.size.height / 2f).roundToInt()
                    },
                ) {
                    SettingRow(
                        "Docx settings",
                        (if (docxAuthor.isBlank()) "No author" else "Author ${docxAuthor.trim()}") +
                            (if (docxKeepColor) ", page color kept" else ", white page"),
                        c,
                        chevron = true,
                        lit = docxOpen,
                        onClick = { docxOpen = true },
                    )
                }
                Heading("App", c)
                // App lock (item 53): the first tap, before any PIN exists, asks first.
                Box(
                    modifier = Modifier.onGloballyPositioned {
                        lockRowMid = (it.positionInRoot().y + it.size.height / 2f).roundToInt()
                    },
                ) {
                    SettingRow("App lock", "PIN and fingerprint", c, chevron = true, lit = askLock, onClick = {
                        if (com.atlvscw.slivernotes.storage.AppLockStore(context).hasPin) actions.onAppLock() else askLock = true
                    })
                }
                // The layout switch (item 58): its words say which layout is on.
                SettingSwitch(if (state.leftLayout) "Left layout" else "Right layout", null, c, state.leftLayout, actions.onLeftLayout)
                Heading("About", c)
                SettingRow("Instant save", "Every change saved right away", c, trailing = "Always on", onClick = null)
                // The Readme row (the designer): it asks first, then makes a new Readme note on home.
                Box(
                    modifier = Modifier.onGloballyPositioned {
                        readmeRowMid = (it.positionInRoot().y + it.size.height / 2f).roundToInt()
                    },
                ) {
                    SettingRow("Readme", "Sliver Notes features, as a note on home", c, lit = askReadme, onClick = { askReadme = true })
                }
            }
        }
        if (askFolder) {
            // "Change folder location?" beside the open drawer, never covering it (item 103.2).
            GrayBox(
                "Change folder location?",
                c,
                onDismiss = { askFolder = false },
                width = 440.dp,
                align = sided(Alignment.CenterStart),
                outerPadding = Modifier.sidedPadding(start = 300.dp),
            ) {
                PillPair("Yes", "No", c, onLeft = {
                    askFolder = false
                    actions.onChangeFolder()
                }, onRight = { askFolder = false })
            }
        }
        if (askReadme) {
            // "Put a Readme note about Sliver on your home screen?" just right of the drawer, its
            // middle level with the Readme row, kept on the screen; the same box and outlined
            // pills as "Change folder location?" (light and dark mode).
            GrayBox(
                "Put a Readme note about Sliver on your home screen?",
                c,
                onDismiss = { askReadme = false },
                width = 440.dp,
                align = sided(Alignment.TopStart),
                outerPadding = Modifier
                    .sidedPadding(start = 300.dp)
                    .offset {
                        val y = readmeRowMid - screenTop - readmeBoxH / 2
                        IntOffset(0, y.coerceAtMost(screenH - readmeBoxH).coerceAtLeast(0))
                    }
                    .onSizeChanged { readmeBoxH = it.height },
            ) {
                PillPair("Yes", "No", c, onLeft = {
                    askReadme = false
                    actions.onReadme()
                }, onRight = { askReadme = false })
            }
        }
        if (askLock) {
            // Beside the drawer, level with the App lock row; Yes on the left, No on the right.
            GrayBox(
                "Would you like to set an app PIN?",
                c,
                onDismiss = { askLock = false },
                width = 440.dp,
                align = sided(Alignment.TopStart),
                outerPadding = Modifier
                    .sidedPadding(start = 300.dp)
                    .offset {
                        val y = lockRowMid - screenTop - lockBoxH / 2
                        IntOffset(0, y.coerceAtMost(screenH - lockBoxH).coerceAtLeast(0))
                    }
                    .onSizeChanged { lockBoxH = it.height },
            ) {
                PillPair("Yes", "No", c, onLeft = {
                    askLock = false
                    actions.onAppLock()
                }, onRight = { askLock = false })
            }
        }
        if (qualityOpen) {
            // Beside the drawer, level with its row, kept on the screen; a tap off it closes it.
            GrayBox(
                "Export and bake quality",
                c,
                onDismiss = { qualityOpen = false },
                width = 440.dp,
                align = sided(Alignment.TopStart),
                outerPadding = Modifier
                    .sidedPadding(start = 300.dp)
                    .offset {
                        val y = qualityRowMid - screenTop - qualityBoxH / 2
                        IntOffset(0, y.coerceAtMost(screenH - qualityBoxH).coerceAtLeast(0))
                    }
                    .onSizeChanged { qualityBoxH = it.height },
            ) {
                QualitySwitch(
                    "High quality",
                    if (highQuality) "600 dots per inch" else "300 dots per inch",
                    "Saves and prints PDFs, pictures and bakes at a higher quality. Files are bigger.",
                    c,
                    highQuality,
                ) {
                    highQuality = it
                    exportSettings.highQuality = it
                }
                Box(modifier = Modifier.padding(vertical = 10.dp).fillMaxWidth().height(1.dp).background(c.seam))
                QualitySwitch(
                    "Original pictures",
                    null,
                    "Puts each picture into PDFs and bakes at its full sharpness.",
                    c,
                    originalPictures,
                ) {
                    originalPictures = it
                    exportSettings.originalPictures = it
                }
            }
        }
        if (docxOpen) {
            BackHandler { docxOpen = false }
            // Beside the drawer, level with its row, kept on the screen and above the keyboard;
            // a tap off it closes it.
            val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
            // Kept this far up from the bottom of the screen, clear of the navigation buttons.
            val bottomGap = with(LocalDensity.current) { 160.dp.roundToPx() }
            GrayBox(
                "Docx settings",
                c,
                onDismiss = { docxOpen = false },
                width = 340.dp,
                align = sided(Alignment.TopStart),
                outerPadding = Modifier
                    .sidedPadding(start = 300.dp)
                    .offset {
                        val y = docxRowMid - screenTop - docxBoxH / 2
                        IntOffset(0, y.coerceAtMost(screenH - maxOf(keyboard, bottomGap) - docxBoxH).coerceAtLeast(0))
                    }
                    .onSizeChanged { docxBoxH = it.height },
            ) {
                DocxSettingField("Author", docxAuthor, c) {
                    docxAuthor = it
                    exportSettings.docxAuthor = it.trim()
                }
                Text(
                    text = "Fills in the Author and Last modified by lines of the .docx properties box. You can still change them there.",
                    color = c.sub,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Box(modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth().height(1.dp).background(c.seam))
                QualitySwitch(
                    "Keep page color",
                    if (docxKeepColor) "Starts on" else "Starts off",
                    "How the Keep page color switch starts in the .docx properties box. Off saves a white page.",
                    c,
                    docxKeepColor,
                ) {
                    docxKeepColor = it
                    exportSettings.docxKeepColor = it
                }
                Box(modifier = Modifier.padding(vertical = 12.dp).fillMaxWidth().height(1.dp).background(c.seam))
                Text(text = "Fonts in the .docx", color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = "Every time you save a .docx, Sliver's three built-in fonts are saved as the fonts named here. " +
                        "To change one, type the exact name of the font you want.",
                    color = c.sub,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                )
                DocxSettingField("Default", docxFontDefault, c) {
                    docxFontDefault = it
                    exportSettings.docxFontDefault = it.trim()
                }
                Spacer(Modifier.height(10.dp))
                DocxSettingField("Serif", docxFontSerif, c) {
                    docxFontSerif = it
                    exportSettings.docxFontSerif = it.trim()
                }
                Spacer(Modifier.height(10.dp))
                DocxSettingField("Mono", docxFontMono, c) {
                    docxFontMono = it
                    exportSettings.docxFontMono = it.trim()
                }
            }
        }
        if (fontsOpen) {
            FontsBox(
                c = c,
                typing = state.typing,
                added = addedFonts,
                onFont = actions.onTypingFont,
                onSize = actions.onTypingSize,
                onColor = actions.onTypingColor,
                onFontsChanged = { fontsVersion++ },
                onClose = { fontsOpen = false },
            )
        }
        if (styleOpen) {
            NewNoteStyleBox(c, onMargins = { marginsOpen = true }, onClose = {
                styleOpen = false
                styleSummary = newNoteSummary(com.atlvscw.slivernotes.note.NewNoteLook.current)
            })
        }
        if (marginsOpen) {
            // Beside the open drawer, never covering it; a tap off it closes it.
            TapOff({ marginsOpen = false }) {
                NewNoteMarginsBox(
                    setup = state.newMargins,
                    onChange = actions.onNewMargins,
                    onClose = { marginsOpen = false },
                    modifier = Modifier.align(sided(Alignment.CenterStart)).sidedPadding(start = 316.dp),
                )
            }
        }
    }
}

@Composable
private fun ThinLine(c: HomeColors) {
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.seam))
}

@Composable
private fun TopRow(icon: ImageVector, label: String, c: HomeColors, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (LayoutSide.left) Arrangement.Start else Arrangement.End,
    ) {
        if (LayoutSide.left) {
        Icon(icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(26.dp))
        Text(
            text = label,
            color = c.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 20.dp),
        )
        } else {
            // The Right layout (item 58): the icon at the row's right end, its words beside it.
            Text(
                text = label,
                color = c.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(end = 20.dp),
            )
            Icon(icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun Heading(text: String, c: HomeColors) {
    if (!LayoutSide.left) {
        // The Right layout (item 58): the Left layout's mirror, the word ending at the right.
        Text(
            text = text,
            color = c.title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 4.dp),
        )
        return
    }
    Text(
        text = text,
        color = c.title,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        // 6 dp above each heading (was 14), making up the room the lower title takes (item 621).
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}

@Composable
private fun SettingFrame(c: HomeColors, onClick: (() -> Unit)?, lit: Boolean = false, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(c.rowFill)
            .then(
                when {
                    // The row whose pop-up is open beside the drawer.
                    lit -> Modifier.border(2.dp, c.boxLine, shape)
                    c.dark -> Modifier
                    else -> Modifier.border(1.dp, c.rowLine, shape)
                },
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        content()
    }
}

@Composable
private fun SettingWords(title: String, sub: String?, c: HomeColors, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(text = title, color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        if (sub != null) {
            Text(text = sub, color = c.menuWords, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** A drawer card's words on the Right layout (item 58): the same words, each line ending at the right. */
@Composable
private fun SettingWordsEnd(title: String, sub: String?, c: HomeColors, modifier: Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.End) {
        Text(text = title, color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
        if (sub != null) {
            Text(text = sub, color = c.menuWords, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
private fun SettingRow(
    title: String,
    sub: String?,
    c: HomeColors,
    chevron: Boolean = false,
    trailing: String? = null,
    lit: Boolean = false,
    onClick: (() -> Unit)?,
) {
    SettingFrame(c, onClick, lit) {
        if (chevron && !LayoutSide.left) {
            // The Right layout (item 58): the arrow at the card's left, turned around, the words at its right.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    SliverIcons.Chevron,
                    contentDescription = null,
                    tint = c.menuWords,
                    modifier = Modifier.size(22.dp).graphicsLayer { scaleX = -1f },
                )
                if (trailing != null) {
                    Text(text = trailing, color = c.menuWords, fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
                }
                SettingWordsEnd(title, sub, c, Modifier.weight(1f))
            }
        } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingWords(title, sub, c, Modifier.weight(1f))
            if (trailing != null) {
                Text(text = trailing, color = c.menuWords, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
            }
            if (chevron) {
                Icon(SliverIcons.Chevron, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(22.dp))
            }
        }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, sub: String?, c: HomeColors, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingFrame(c, onClick = { onChange(!checked) }) {
        if (LayoutSide.left) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingWords(title, sub, c, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            SliverSwitch(checked, onChange)
        }
        } else {
            // The Right layout (item 58): the switch at the card's left, the words at its right.
            Row(verticalAlignment = Alignment.CenterVertically) {
                SliverSwitch(checked, onChange)
                Spacer(Modifier.width(8.dp))
                SettingWordsEnd(title, sub, c, Modifier.weight(1f))
            }
        }
    }
}

/**
 * One typed line of the Docx settings pop-up (item 702): its name on the left, and a box with a
 * thin outline and no fill to type in.
 */
@Composable
private fun DocxSettingField(label: String, value: String, c: HomeColors, onChange: (String) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, color = c.menuWords, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(84.dp))
        val shape = RoundedCornerShape(10.dp)
        Box(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .clip(shape)
                .border(2.dp, c.boxLine, shape)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { onChange(it.replace('\n', ' ').take(80)) },
                singleLine = true,
                textStyle = TextStyle(color = c.menuWords, fontSize = 16.sp),
                cursorBrush = SolidColor(c.boxLine),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * One switch of the Export and bake quality pop-up (items 35, 36): plain words on the box's own
 * background with the switch at the right, and what it does in small words under it.
 */
@Composable
private fun QualitySwitch(title: String, sub: String?, about: String, c: HomeColors, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingWords(title, sub, c, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        SliverSwitch(checked, onChange)
    }
    Text(text = about, color = c.sub, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
}
