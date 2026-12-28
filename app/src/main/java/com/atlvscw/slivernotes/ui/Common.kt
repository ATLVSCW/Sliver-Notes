package com.atlvscw.slivernotes.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import com.atlvscw.slivernotes.storage.ColorStore
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Manifest
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.PageLook
import com.atlvscw.slivernotes.note.InkShapes
import com.atlvscw.slivernotes.note.PagePainter
import com.atlvscw.slivernotes.note.Pens
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.atlvscw.slivernotes.storage.FolderItem
import com.atlvscw.slivernotes.storage.NoteItem
import com.atlvscw.slivernotes.storage.TileCover
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Frame colors for the home, folder, Trash and Backups screens and the drawer (C.1, C.2, C.7). */
class HomeColors(val dark: Boolean) {
    val screen = if (dark) SliverColors.HomeDark else SliverColors.HomeLight
    val ink = if (dark) SliverColors.InkDark else SliverColors.InkLight
    val title = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val plus = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val sub = if (dark) SliverColors.SubDark else SliverColors.SubLight
    val seam = if (dark) SliverColors.SeamDark else SliverColors.SeamLight

    /** The + and 3-dot menus: the screen's gray, a 2 dp line, graphite words (item 55, C.1). */
    val menuLine = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val menuWords = if (dark) SliverColors.GraphiteDark else SliverColors.Graphite

    /** C.7 boxes: outer line and title; delete question titles are always bright violet. */
    val boxLine = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val boxTitle = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple

    /** C.7: pill and name box outlines stay Sliver purple in dark mode too. */
    val pillLine = SliverColors.SliverPurple

    /** Rename and Create words: Sliver purple, #EDEDF3 in dark mode (C.7). */
    val actionWords = if (dark) SliverColors.GraphiteDark else SliverColors.SliverPurple

    /** Settings rows (C.1): a thin #565970 outline and no fill; filled #1E1F24 in dark mode. */
    val rowLine = SliverColors.SubLight
    val rowFill = if (dark) Color(0xFF1E1F24) else Color.Transparent
}

/** A full-screen layer that closes whatever sits on it when tapped off (item 4). */
@Composable
fun TapOff(onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        content = content,
    )
}

/** A box that swallows taps, so tapping inside a box never counts as tapping off it. */
private fun Modifier.keepTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/**
 * A gray box on the home, folder, Trash and Backups screens (C.7): the screen's own gray with a
 * 2 dp line around it, centered, and closed by tapping off it.
 */
@Composable
fun GrayBox(
    title: String,
    c: HomeColors,
    onDismiss: () -> Unit,
    deleteQuestion: Boolean = false,
    message: String? = null,
    width: Dp = 400.dp,
    align: Alignment = Alignment.Center,
    outerPadding: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    TapOff(onDismiss) {
        Column(
            modifier = Modifier
                .align(align)
                .then(outerPadding)
                .padding(16.dp)
                .widthIn(max = width)
                .fillMaxWidth()
                .clip(shape)
                .background(c.screen)
                .border(2.dp, c.boxLine, shape)
                .keepTaps()
                .padding(24.dp),
        ) {
            Text(
                text = title,
                color = if (deleteQuestion) SliverColors.BrightViolet else c.boxTitle,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            if (message != null) {
                Text(text = message, color = c.sub, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            content()
        }
    }
}

/** Outlined pill (C.7): Cancel, No, Yes, Rename, Create. No fill in either mode. */
@Composable
fun Pill(
    text: String,
    c: HomeColors,
    modifier: Modifier = Modifier,
    action: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .border(2.dp, c.pillLine, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (action) c.actionWords else c.menuWords,
            fontSize = 16.sp,
            fontWeight = if (action) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** Two pills side by side, the left one first: Yes and No, or Cancel and Rename (C.7). */
@Composable
fun PillPair(
    left: String,
    right: String,
    c: HomeColors,
    rightIsAction: Boolean = false,
    onLeft: () -> Unit,
    onRight: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Pill(left, c, Modifier.weight(1f), onClick = onLeft)
        Pill(right, c, Modifier.weight(1f), action = rightIsAction, onClick = onRight)
    }
}

/** The name box (C.7): a rounded pill with one 2 dp Sliver purple outline, no focus ring. */
@Composable
fun NameField(
    value: String,
    onChange: (String) -> Unit,
    c: HomeColors,
    onDone: () -> Unit,
    nameFont: FontFamily? = null,
) {
    Text(text = "Name", color = c.sub, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
    val shape = RoundedCornerShape(24.dp)
    // The box keeps its own cursor, so a pen tap can place it (below). The words still come
    // from [value]; anything typed goes back through [onChange] as before.
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    val shown = if (field.text == value) field else TextFieldValue(value)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val focusRequester = remember { FocusRequester() }
    BasicTextField(
        value = shown,
        onValueChange = { typed ->
            val clean = cleanName(typed.text)
            field = if (clean == typed.text) typed else TextFieldValue(clean, TextRange(clean.length))
            onChange(clean)
        },
        singleLine = true,
        textStyle = TextStyle(color = c.menuWords, fontSize = 17.sp, fontFamily = nameFont),
        cursorBrush = SolidColor(SliverColors.SliverPurple),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .border(2.dp, c.pillLine, shape)
            .focusRequester(focusRequester),
        decorationBox = { inner ->
            // The typing area fills the box's width, so a tap anywhere along it (even past the
            // last letter) places the cursor; before, only the letters themselves took the tap.
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Pen taps: Android's text box does not move the cursor for them, so a
                        // pen tap places it at the nearest edge of the letter tapped (left half
                        // in front of it, right half after it), or after the last one when tapped
                        // past the end. The pen's whole touch is kept from the text box, which
                        // otherwise took some quick taps as its own and left the cursor where it
                        // was. Every tap counts, however fast. Finger taps are left to the text box.
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (down.type != PointerType.Stylus && down.type != PointerType.Eraser) return@awaitEachGesture
                                down.consume()
                                var last = down
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    last = change
                                    if (!change.pressed) break
                                }
                                if (last.pressed) return@awaitEachGesture
                                val text = layout ?: return@awaitEachGesture
                                val at = text.getOffsetForPosition(last.position)
                                val words = text.layoutInput.text.text
                                field = TextFieldValue(words, TextRange(at.coerceIn(0, words.length)))
                                focusRequester.requestFocus()
                            }
                        },
                    propagateMinConstraints = true,
                ) { inner() }
            }
        },
    )
}

/** Names become file and folder names, so the few characters files cannot have are left out. */
fun cleanName(text: String, max: Int = 50): String =
    text.filterNot { it in "/\\:*?\"<>|\n\r\t" }.take(max)

/**
 * The colors of the Folder color and New folder boxes (the designer, a designer override of
 * item 47's 12 fixed colors): two rows from the pens' own colors ([ColorStore.PEN]), both always
 * shown. Favorites on top, as many slots as the pens have ([ColorStore.FAVORITE_SLOTS]); Recent
 * under it ([ColorStore.RECENT_SLOTS]), then the color wheel button. A slot with no color yet is
 * a dashed ring. A tap on a color calls [onPick]; a tap on an empty slot or on the wheel calls
 * [onWheel], which opens the shared color picker, and the color picked there becomes the newest
 * recent. [picked] gets a 2 dp bright violet ring.
 */
@Composable
fun FolderColorRows(picked: Int?, c: HomeColors, onPick: (Int) -> Unit, onWheel: () -> Unit) {
    val context = LocalContext.current
    val set = remember { ColorStore.set(context, ColorStore.PEN) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Favorites", color = c.menuWords, fontSize = 13.sp)
        FolderColorRow(set.favorites, ColorStore.FAVORITE_SLOTS, picked, onPick, onWheel, wheel = false)
        Text("Recent", color = c.menuWords, fontSize = 13.sp)
        FolderColorRow(set.recent, ColorStore.RECENT_SLOTS, picked, onPick, onWheel, wheel = true)
    }
}

@Composable
private fun FolderColorRow(colors: List<Int>, slots: Int, picked: Int?, onPick: (Int) -> Unit, onWheel: () -> Unit, wheel: Boolean) {
    Row(
        modifier = Modifier.height(38.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (slot in 0 until slots) {
            val color = colors.getOrNull(slot)
            Canvas(
                modifier = Modifier
                    .size(30.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        if (color == null) onWheel() else onPick(color)
                    },
            ) {
                val r = size.minDimension / 2
                if (color == null) {
                    val dash = 3.dp.toPx()
                    drawCircle(
                        FolderEmptySlot,
                        r - 0.75.dp.toPx(),
                        style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                    )
                } else {
                    drawCircle(Color(color), r)
                    if (picked != null && (color or 0xFF000000.toInt()) == (picked or 0xFF000000.toInt())) {
                        drawCircle(SliverColors.BrightViolet, r + 3.dp.toPx(), style = Stroke(2.dp.toPx()))
                    }
                }
            }
        }
        if (wheel) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onWheel),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(26.dp)) { drawWheelButton() }
            }
        }
    }
}

/** The dashed ring of a folder color slot with no color yet (the quick color bar's own gray). */
private val FolderEmptySlot = Color(0xFF5A5B66)

/** A gray menu on the home, folder and Trash screens (item 55): 225 wide, rows 44 dp. */
@Composable
fun GrayMenu(c: HomeColors, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .width(225.dp)
            .clip(shape)
            .background(c.screen)
            .border(2.dp, c.menuLine, shape)
            .keepTaps(),
        content = content,
    )
}

@Composable
fun GrayMenuRow(icon: ImageVector?, label: String, c: HomeColors, indent: Dp = 0.dp, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp + indent, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(22.dp))
        }
        Text(
            text = label,
            color = c.menuWords,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = if (icon != null) 12.dp else 0.dp),
        )
    }
}

/** Circled Cancel X, circle and X bright violet, 44 dp with a 2 dp outline (C.4, item 48). */
@Composable
fun CancelX(onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(56.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(44.dp).border(2.dp, SliverColors.BrightViolet, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(SliverIcons.Close, contentDescription = "Cancel", tint = SliverColors.BrightViolet, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
fun IconButton48(icon: ImageVector, label: String, tint: Color, iconSize: Dp = 24.dp, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** Every on/off switch: bright violet when on (C.1). */
@Composable
fun SliverSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedTrackColor = SliverColors.BrightViolet,
            checkedThumbColor = Color.White,
            checkedBorderColor = SliverColors.BrightViolet,
            uncheckedTrackColor = Color(0xFF5A5C68),
            uncheckedThumbColor = Color.White,
            uncheckedBorderColor = Color(0xFF5A5C68),
        ),
    )
}

/**
 * The star badge on starred notes and folders, top left (item 50; the designer): the same on
 * both, a slim Sliver purple star in a soft off-white #DFE0E8 circle drawn close around it, edged with a thin line
 * in the home 3-dot button's color (#210452), or the home screen black (#121214) in dark mode.
 */
/** The star badge's circle: a soft bluish off-white, gentler on the eyes than white (the designer). */
private val STAR_CIRCLE = Color(0xFFDFE0E8)

@Composable
private fun StarBadge(dark: Boolean) {
    val edge = if (dark) SliverColors.HomeDark else SliverColors.InkLight
    Box(
        modifier = Modifier
            .padding(6.dp)
            .size(20.dp)
            .background(STAR_CIRCLE, CircleShape)
            .border(1.dp, edge, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(SliverIcons.StarSlim, contentDescription = "Starred", tint = SliverColors.SliverPurple, modifier = Modifier.size(15.dp))
    }
}

/** A picked tile gets a 3 dp bright violet ring and a check badge (item 48). */
@Composable
private fun BoxScope.PickedBadge() {
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(6.dp)
            .size(22.dp)
            .background(SliverColors.SliverPurple, CircleShape)
            .border(1.5.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(SliverIcons.Check, contentDescription = "Picked", tint = Color.White, modifier = Modifier.size(15.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
/** No vibration and no sound anywhere in the app (the designer). */
private fun Modifier.tileTaps(onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier =
    if (onLongClick == null) clickable(onClick = onClick)
    else combinedClickable(onClick = onClick, onLongClick = onLongClick, hapticFeedbackEnabled = false)

@Composable
fun FolderTile(
    folder: FolderItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    picked: Boolean = false,
    under: String? = null,
    c: HomeColors? = null,
    dark: Boolean = c?.dark ?: false,
    nameFont: FontFamily? = null,
) {
    val fill = Color(folder.color)
    // The cover (the designer): the folder's own picture, or its color in a pattern, as a
    // note's cover; the plain color as before when it has neither. The name is white over a
    // picture and graphite on a band pattern's light body.
    val picture = folder.image
    // A name color picked in the Cover box (the designer) colors the name and the folder symbol.
    val picked0 = folder.nameColor
    val words = when {
        // A name color that cannot be seen on a plain cover gives way (the designer).
        picked0 != null -> if (picture == null && folder.pattern == "plain" && hardToSee(Color(picked0 or 0xFF000000.toInt()), fill.copy(alpha = 1f))) {
            folderWordColor(folder.color)
        } else {
            Color(picked0)
        }
        picture != null -> Color.White
        folder.pattern != "plain" -> if (CoverPatterns.darkText(folder.pattern)) CoverPatterns.BandWords else Color.White
        else -> folderWordColor(folder.color)
    }
    // Every folder has a thin line around it (the designer, mocked and approved), so a folder
    // colored like the screen behind it (the app's own gray) never disappears: the toolbar's
    // dark gray in light mode, the small words' light gray in dark mode.
    // In dark mode the line is the note tiles' own dim gray (the designer: the pale line looked
    // like a glitch on the dark screen).
    val line = if (c?.dark ?: dark) SliverColors.SeamDark else FolderLineLight
    // The title panel (the designer): a frame of line work around the name, in the name's own
    // color, filled in only when a fill color was picked; "none" for nothing; the soft dark
    // band when picked, and on a picture cover whose panel was never set, as before.
    val frame = TitleFrames.find(folder.panel)
    val softBand = folder.panel == TitleFrames.SOFT || (folder.panel == null && picture != null)
    val panelFill = if (frame != null) folder.panelFill?.let { Color(it or 0xFF000000.toInt()) } else null
    // On a fill it could not be read on, the name turns dark or white.
    val nameWords = if (panelFill != null && hardToSee(words.copy(alpha = 1f), panelFill)) {
        if (panelFill.luminance() > 0.35f) Color(0xFF2A2B31) else Color.White
    } else {
        words
    }
    var nameLines by androidx.compose.runtime.remember(folder.name, folder.panel) { androidx.compose.runtime.mutableIntStateOf(1) }
    // The name and its title panel move up or down together, as set with the Cover box's
    // slider (item 25): this part of the cover's height away from the middle.
    val nameShift = (folder.nameY ?: 0.5f) - 0.5f
    var coverH by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Inside a frame the name is made smaller until it fits on one line, down to 9 sp, and only
    // then goes onto more lines (the designer, Build 341: "it squishes it").
    val nameSize = if (frame != null) framedNameSize(folder.name, nameFont, 13f, 112.dp * frame.nameWidth) else 13f
    Column(modifier = Modifier.width(112.dp)) {
      // The cover is longer than it is wide, like a notebook (the designer, from the designer's own
      // mock-up): as tall as a note's square with its name and date under it, so a
      // row of folders and notes ends on one line. The unseen words below are a note tile's
      // own lines and give the cover that height. With [under] (Trash, Backups) the cover ends
      // where a note's name ends and the words go under it, as under a note.
      Box {
        Column(modifier = Modifier.alpha(0f)) {
            Spacer(Modifier.size(112.dp))
            Text("A", fontSize = 13.sp, lineHeight = 15.6.sp, maxLines = 1, modifier = Modifier.padding(top = if (under == null) 6.dp else 0.dp))
            if (under == null) Text("A", fontSize = 11.sp, maxLines = 1)
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                // Corners only slightly rounded, 6 dp, like a book's (the designer, picked from
                // Tiles_slight_corners_3.png; they were 16 dp).
                .then(if (picked) Modifier.border(3.dp, SliverColors.BrightViolet, RoundedCornerShape(TILE_CORNER)) else Modifier)
                .then(if (!picked) Modifier.border(1.5.dp, line, RoundedCornerShape(TILE_CORNER)) else Modifier)
                .padding(if (picked) 3.dp else 0.dp)
                .clip(RoundedCornerShape(if (picked) TILE_CORNER - 3.dp else TILE_CORNER))
                .background(fill)
                .onSizeChanged { coverH = it.height }
                .tileTaps(onClick, onLongClick),
        ) {
            if (picture != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Filled edge to edge, cut evenly at the sides or at the top and bottom.
                    val k = maxOf(size.width / picture.width, size.height / picture.height)
                    val w = picture.width * k
                    val h = picture.height * k
                    val left = (size.width - w) / 2f
                    val top = (size.height - h) / 2f
                    drawIntoCanvas {
                        it.nativeCanvas.drawBitmap(picture, null, android.graphics.RectF(left, top, left + w, top + h), CoverPaint)
                    }
                }
            } else if (folder.pattern != "plain") {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    with(CoverPatterns) { drawCoverPattern(folder.pattern, fill) }
                }
            }
            if (softBand) {
                // A soft dark band behind the name, so it reads on any picture.
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer { translationY = nameShift * coverH }
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.38f)),
                ) {
                    Text(
                        text = folder.name,
                        color = Color.Transparent,
                        fontSize = 13.sp,
                        fontFamily = nameFont,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 15.6.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            if (frame != null) {
                // The title frame, a little taller for each further line of the name.
                Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { translationY = nameShift * coverH }) {
                    with(TitleFrames) { drawTitleFrame(frame, nameWords, panelFill, stretch = frameStretch(nameLines, nameSize / 13f)) }
                }
            }
            if (folder.starred) StarBadge(dark)
            Box(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                if (!picked) {
                    Icon(
                        SliverIcons.FolderOutline,
                        contentDescription = null,
                        tint = words,
                        modifier = Modifier.align(Alignment.TopEnd).offset(2.dp, (-2).dp).size(22.dp),
                    )
                }
                Text(
                    text = folder.name,
                    color = nameWords,
                    fontSize = nameSize.sp,
                    fontFamily = nameFont,
                    fontWeight = FontWeight.Bold,
                    lineHeight = (nameSize * 1.2f).sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    // In the middle of the cover, centered (the designer), not at the bottom.
                    textAlign = TextAlign.Center,
                    onTextLayout = { nameLines = it.lineCount },
                    // Inside a title frame the name keeps to the frame's own width.
                    modifier = Modifier.align(Alignment.Center)
                        .graphicsLayer { translationY = nameShift * coverH }
                        .then(if (frame != null) Modifier.width(112.dp * frame.nameWidth) else Modifier),
                )
            }
            if (picked) PickedBadge()
        }
      }
        if (under != null && c != null) {
            Text(text = under, color = c.sub, fontSize = 11.sp, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/**
 * The size, in sp, a folder's name is written in inside a title frame (the designer): [base]
 * when the name fits [inner] on one line, smaller until it does, never under 9 sp (it then goes
 * onto more lines). The cover's tile and the Cover box's preview both use it, so they agree.
 */
@Composable
internal fun framedNameSize(name: String, font: FontFamily?, base: Float, inner: androidx.compose.ui.unit.Dp): Float {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(name, font, base, inner, density) {
        val room = with(density) { inner.toPx() }
        val wide = measurer.measure(
            text = androidx.compose.ui.text.AnnotatedString(name),
            style = androidx.compose.ui.text.TextStyle(fontSize = base.sp, fontFamily = font, fontWeight = FontWeight.Bold),
            softWrap = false,
            maxLines = 1,
        ).size.width.toFloat()
        if (wide <= room || wide <= 0f) base else (base * room / wide).coerceAtLeast(9f)
    }
}

/**
 * How much taller a title frame is drawn for a name of [lines] lines written at [scale] of its
 * usual size: one line fits as drawn; each further line adds its share. Never more than 1.9
 * times, so a frame stays on its cover.
 */
internal fun frameStretch(lines: Int, scale: Float): Float = (1f + 0.45f * (lines - 1) * scale).coerceIn(1f, 1.9f)

/** The corners of folder and note tiles (the designer). */
private val TILE_CORNER = 6.dp

/** The line around a folder tile in light mode: the note toolbar's dark gray. */
private val FolderLineLight = Color(0xFF2C2D36)

/**
 * Whether words in [words] could not be read on [ground] (the designer): the two are nearly as
 * light as each other (a contrast under 1.5 to 1).
 */
fun hardToSee(words: Color, ground: Color): Boolean {
    val a = words.luminance() + 0.05f
    val b = ground.luminance() + 0.05f
    return (if (a > b) a / b else b / a) < 1.5f
}

/** Words on a folder tile turn dark or white to stay readable on its color (item 47). */
fun folderWordColor(color: Int): Color =
    FOLDER_WORDS[color and 0xFFFFFF]?.let { Color(0xFF000000 or it.toLong()) }
        ?: if (Color(color).luminance() > 0.35f) Color(0xFF2A2B31) else Color.White

/** The 12 folder colors and their word colors, as the prototype draws them (item 47). */
private val FOLDER_WORDS: Map<Int, Int> = mapOf(
    0x4700B5 to 0xFFFFFF, 0x7319FF to 0xFFFFFF, 0xAFA9EC to 0x26215C, 0x5DCAA5 to 0x04342C,
    0x97C459 to 0x173404, 0xFAC775 to 0x412402, 0xED93B1 to 0x4B1528, 0x85B7EB to 0x042C53,
    0xF0997B to 0x4A1B0C, 0xB4B2A9 to 0x2C2C2A, 0xCECBF6 to 0x26215C, 0x1D9E75 to 0xFFFFFF,
)

@Composable
fun NoteTile(
    note: NoteItem,
    c: HomeColors,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    picked: Boolean = false,
    under: String? = null,
    nameFont: FontFamily? = null,
) {
    // The same slightly rounded corners as a folder's (the designer; they were 12 dp).
    val ringShape = RoundedCornerShape(TILE_CORNER)
    Column(
        modifier = Modifier
            .width(112.dp)
            .tileTaps(onClick, onLongClick),
    ) {
        Box(
            modifier = Modifier
                .size(112.dp)
                .then(if (picked) Modifier.border(3.dp, SliverColors.BrightViolet, ringShape).padding(3.dp) else Modifier)
                .clip(RoundedCornerShape(if (picked) TILE_CORNER - 3.dp else TILE_CORNER))
                .border(1.dp, c.seam, RoundedCornerShape(if (picked) TILE_CORNER - 3.dp else TILE_CORNER)),
        ) {
            if (note.locked) LockedCover(c) else NoteCover(note, 112.dp)
            if (note.starred) StarBadge(c.dark)
            if (picked) PickedBadge()
        }
        // The title's own color (the designer), unless it cannot be seen on this screen.
        val own = note.nameColor?.let { Color(it) }
        Text(
            text = note.title,
            color = if (own != null && !hardToSee(own, c.screen)) own else c.title,
            fontSize = 13.sp,
            fontFamily = nameFont,
            lineHeight = 15.6.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (under != null) {
            Text(text = under, color = c.sub, fontSize = 11.sp, maxLines = 2)
        } else if (note.lastChanged > 0) {
            Text(text = shortDate(note.lastChanged), color = c.sub, fontSize = 11.sp)
        }
    }
}

/** A filled padlock with a keyhole, for a locked note's tile. */
private val LockedTileIcon: ImageVector =
    ImageVector.Builder("locked_tile", 24.dp, 24.dp, 24f, 24f).apply {
        // The bar: a line over the body.
        addPath(
            pathData = androidx.compose.ui.graphics.vector.addPathNodes("M8 11 V7.5 C8 5 9.8 3 12 3 C14.2 3 16 5 16 7.5 V11"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.4f,
        )
        // The body, with the keyhole left open.
        addPath(
            pathData = androidx.compose.ui.graphics.vector.addPathNodes(
                "M6.5 10 H17.5 C18.3 10 19 10.7 19 11.5 V19.5 C19 20.3 18.3 21 17.5 21 H6.5 C5.7 21 5 20.3 5 19.5 V11.5 C5 10.7 5.7 10 6.5 10 Z " +
                    "M12 13.6 C11.1 13.6 10.4 14.3 10.4 15.2 C10.4 15.8 10.7 16.3 11.2 16.6 V18.2 H12.8 V16.6 C13.3 16.3 13.6 15.8 13.6 15.2 C13.6 14.3 12.9 13.6 12 13.6 Z",
            ),
            fill = SolidColor(Color.Black),
            pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd,
        )
    }.build()

/**
 * A locked note's tile (item 735): the screen's own gray with a filled lock in the app's purple
 * in its middle (the designer). Nothing of the note shows.
 */
@Composable
private fun LockedCover(c: HomeColors) {
    Box(modifier = Modifier.fillMaxSize().background(c.screen), contentAlignment = Alignment.Center) {
        Icon(LockedTileIcon, contentDescription = "Locked note", tint = SliverColors.SliverPurple, modifier = Modifier.size(40.dp))
    }
}

/**
 * A note's cover (item 43), filling a square [size] wide: its image cover, its color and text
 * cover, or else the live first page. Used by note tiles and the Cover box's preview.
 */
@Composable
fun NoteCover(note: NoteItem, size: Dp, cover: TileCover? = note.cover) {
    when {
        cover?.image != null -> ImageCover(cover.image, cover.text, size)
        cover?.color != null -> ColorCover(cover.color, cover.text, size, cover.pattern)
        else -> FirstPageCover(note)
    }
}

/**
 * The image cover (item 43): the square picture, and the optional line of text over it (the designer)
 * in white bold at the bottom left on a soft dark band, so it reads on any picture.
 */
@Composable
fun ImageCover(picture: android.graphics.Bitmap, text: String, size: Dp) {
    val k = size.value / 112f
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawIntoCanvas {
                it.nativeCanvas.drawBitmap(picture, null, android.graphics.RectF(0f, 0f, this.size.width, this.size.height), CoverPaint)
            }
        }
        if (text.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.38f))
                    .padding(horizontal = (8 * k).dp, vertical = (6 * k).dp),
            ) {
                CoverText(text, Color.White, k)
            }
        }
    }
}

/**
 * The color and pattern cover (item 43; the designer): the color in its pattern
 * ([CoverPatterns]), and the one line of text in bold at the bottom left, 15 sp with 10 dp around
 * it on a 112 dp tile, larger in step on a larger square. White, or graphite on a band's light body.
 */
@Composable
fun ColorCover(color: Int, text: String, size: Dp, pattern: String = "plain") {
    val k = size.value / 112f
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            with(CoverPatterns) { drawCoverPattern(pattern, Color(color)) }
        }
        Box(modifier = Modifier.fillMaxSize().padding((10 * k).dp), contentAlignment = Alignment.BottomStart) {
            CoverText(text, if (CoverPatterns.darkText(pattern)) CoverPatterns.BandWords else Color.White, k)
        }
    }
}

@Composable
private fun CoverText(text: String, color: Color, k: Float) {
    Text(
        text = text,
        color = color,
        fontSize = (15 * k).sp,
        fontWeight = FontWeight.Bold,
        lineHeight = (18 * k).sp,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Live first-page cover (item 43): the first page drawn at its square's own size, top of the
 * page at the top, so its lines stay sharp. A saved thumbnail shrunk to the tile blurred the
 * lines together, so the page's ink is drawn the same way, from its page file, at the square's
 * own size.
 */
@Composable
fun FirstPageCover(note: NoteItem) {
    val look = note.firstPage ?: DEFAULT_LOOK
    val pdfCover = if (look.pdf != null) note.thumb else null
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawIntoCanvas {
            val scale = size.width / look.width
            if (pdfCover != null) {
                // A note that starts with a PDF page shows its saved first-page picture,
                // which has the PDF page and its ink, top of the page at the top (item 43).
                val h = size.width * pdfCover.height / pdfCover.width
                it.nativeCanvas.drawBitmap(pdfCover, null, android.graphics.RectF(0f, 0f, size.width, h), CoverPaint)
            } else {
                PagePainter.draw(it.nativeCanvas, look, scale)
                // The page's tint: over the page, under its pictures.
                PagePainter.tint(it.nativeCanvas, look, scale)
                // The page's pictures, under its ink as on the page (the designer).
                note.pictures?.forEach { (pic, small) ->
                    com.atlvscw.slivernotes.note.Pictures.draw(it.nativeCanvas, pic, small, scale, TilePicturePaint)
                }
                // The page's typed text, over its pictures and under its ink, as on the page (item 69).
                com.atlvscw.slivernotes.note.TypedFonts.loaded.intValue
                note.typed?.let { typed ->
                    com.atlvscw.slivernotes.note.TypedText.draw(
                        it.nativeCanvas, typed, scale,
                        com.atlvscw.slivernotes.note.TypedText.On(look.width, look.height, note.typedSetup),
                    )
                }
                // The page's ink, from its kept shapes, at the square's own size.
                note.ink?.let { ink -> InkShapes.drawWhole(it.nativeCanvas, ink, scale, TileInkPaint) }
            }
        }
    }
}

/** A plain tile for a note file that cannot be read: a blank default Letter page. */
private val DEFAULT_LOOK = PageLook(
    width = NoteFormat.LETTER_WIDTH.toFloat(),
    height = NoteFormat.LETTER_HEIGHT.toFloat(),
    template = NoteFormat.DEFAULT_TEMPLATE,
    pageColor = Manifest.parseColor(NoteFormat.DEFAULT_PAGE_COLOR)!!,
    lineColor = Manifest.parseColor(NoteFormat.DEFAULT_LINE_COLOR)!!,
)

/** Last changed date under a note tile, like "Oct 15" (item 56). */
fun shortDate(millis: Long): String =
    SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(millis))

/** Smooths a saved cover picture drawn at the tile's size. */
private val CoverPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

/** Fills a tile's ink shapes. Used only while drawing, on the main thread. */
private val TileInkPaint = InkShapes.fillPaint()

/** Smooths a tile's pictures, which are shown smaller than they are kept. */
private val TilePicturePaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
