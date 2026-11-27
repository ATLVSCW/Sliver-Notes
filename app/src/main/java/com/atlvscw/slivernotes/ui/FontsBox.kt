package com.atlvscw.slivernotes.ui

import androidx.compose.ui.draw.drawBehind
import com.atlvscw.slivernotes.storage.ColorStore
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.graphics.Typeface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.AddedFont
import com.atlvscw.slivernotes.storage.FontStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The typing defaults the Fonts box sets (item 86): a font ID, a size in points, #AARRGGBB. */
class TypingDefaults(val font: String, val size: Int, val color: Int)

/** The Fonts row's second line, for example "Default, 12, black" (sheet 27b pin 1). */
fun typingSummary(typing: TypingDefaults, added: List<AddedFont>): String {
    val font = shownFont(typing.font, added)
    val name = added.firstOrNull { it.id == font }?.name ?: font
    val color = if (typing.color == BLACK) "black" else "#%06X".format(typing.color and 0xFFFFFF)
    return "$name, ${typing.size}, $color"
}

/** A default that points at a removed or missing font shows as Default. */
private fun shownFont(id: String, added: List<AddedFont>): String = when {
    id in FontStore.BUILT_IN -> id
    added.any { it.id == id } -> id
    else -> FontStore.DEFAULT
}

private const val BLACK = 0xFF000000.toInt()

/** The file picker shows font files (item 86); some file managers call them octet-stream. */
private val FONT_TYPES = arrayOf(
    "font/ttf", "font/otf", "font/collection", "font/sfnt",
    "application/x-font-ttf", "application/x-font-otf", "application/x-font-truetype",
    "application/x-font-opentype", "application/vnd.ms-opentype", "application/font-sfnt",
    "application/x-font-ttc", "application/octet-stream",
)

/**
 * The "Fonts" box over the drawer (item 86; sheets 27b, 27c; changed by the designer from
 * "Sliver Notes Fonts Box Mock 1", handoff items 457 to 461): close X on the left, the title on
 * the right; two options, "Folders and titles" (the font and color a new or renamed folder name
 * or note title gets: [NameDefaults]) and "Typing in a note" (the font, size and color typing
 * starts in: [typing]); "+ Add font" and "Favorites" side by side; the scrolling font list; then
 * Color, with Size before it on the typing side.
 *
 * The four bubbles are alike: a thin gray line and no fill, and a ring in the box line's color
 * (Sliver purple, bright violet in dark mode) on the one that is on. Nothing is filled (rule 24).
 *
 * Long-press a font to make it a favorite or take that back; a favorite has a star and stays in
 * its usual place in the list, and Favorites shows only the favorites. An added font's X asks "Remove this font?",
 * which takes the box's place (it was the long-press until then).
 *
 * Color shows black and waits for the shared color picker in phase 2 (the designer).
 */
@Composable
fun FontsBox(
    c: HomeColors,
    typing: TypingDefaults,
    added: List<AddedFont>,
    onFont: (String) -> Unit,
    onSize: (Int) -> Unit,
    onColor: (Int) -> Unit,
    onFontsChanged: () -> Unit,
    onClose: () -> Unit,
) {
    // The Color row's color wheel: the shared color picker over the box.
    var wheel by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val store = remember { FontStore(context) }
    val scope = rememberCoroutineScope()
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val settings = remember { com.atlvscw.slivernotes.storage.AppSettings(context) }
    // The favorite fonts, read from the Sliver Fonts folder; saved there with every change.
    var favorites by remember { mutableStateOf<List<String>>(emptyList()) }
    var favoritesRead by remember { mutableStateOf(false) }
    LaunchedEffect(added) {
        favorites = withContext(Dispatchers.IO) { store.favorites() }
        favoritesRead = true
    }
    fun saveFavorites(now: List<String>) {
        favorites = now
        scope.launch { withContext(Dispatchers.IO) { store.setFavorites(now) } }
    }
    // 0: Folders and titles. 1: Typing in a note.
    var side by rememberSaveable { mutableStateOf(0) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }

    // Each added font's own face, for showing its name in it.
    var families by remember { mutableStateOf<Map<String, FontFamily>>(emptyMap()) }
    LaunchedEffect(added) {
        families = withContext(Dispatchers.IO) {
            added.mapNotNull { font ->
                try {
                    font.id to FontFamily(Typeface.createFromFile(font.file))
                } catch (_: RuntimeException) {
                    null
                }
            }.toMap()
        }
    }

    val pickFont = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    store.add(context, uri)
                } catch (_: Exception) {
                    -1
                }
            }
            if (result < 0) {
                Toast.makeText(context, "This file is not a font Sliver Notes can use.", Toast.LENGTH_LONG).show()
            }
            if (result > 0) onFontsChanged()
        }
    }

    BackHandler { if (removing != null) removing = null else onClose() }

    // The drawer is dimmed under the box (sheets 27b, 27c).
    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))

    val removeId = removing
    val removeFont = added.firstOrNull { it.id == removeId }
    if (removeFont != null) {
        GrayBox(
            "Remove this font?",
            c,
            onDismiss = { removing = null },
            deleteQuestion = true,
            message = "${removeFont.name}. Notes that already use it keep their own copy.",
            width = 400.dp,
            align = Alignment.CenterStart,
            outerPadding = Modifier.padding(start = 300.dp),
        ) {
            PillPair("Yes", "No", c, onLeft = {
                val id = removeFont.id
                removing = null
                scope.launch {
                    withContext(Dispatchers.IO) { store.remove(id) }
                    forgetNameFont(id)
                    if (id in favorites) saveFavorites(favorites - id)
                    // A removed name font goes back to Default too.
                    if (NameDefaults.font == id) NameDefaults.pickFont(settings, FontStore.DEFAULT)
                    // A removed default goes back to Default (item 86).
                    if (typing.font == id) onFont(FontStore.DEFAULT)
                    onFontsChanged()
                }
            }, onRight = { removing = null })
        }
        return
    }

    val picked = shownFont(if (side == 0) NameDefaults.font else typing.font, added)
    val shape = RoundedCornerShape(16.dp)
    TapOff(onClose) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 300.dp)
                .padding(16.dp)
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(c.screen)
                .border(2.dp, c.boxLine, shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(16.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Close X on the left, in a 36 dp ring (item 86).
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .border(2.dp, c.boxLine, CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Close, contentDescription = "Close", tint = c.boxLine, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "Fonts",
                    color = c.boxTitle,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FontChip("Folders and titles", side == 0, c, Modifier.weight(1f)) { side = 0 }
                FontChip("Typing in a note", side == 1, c, Modifier.weight(1f)) { side = 1 }
            }
            Spacer(Modifier.height(8.dp))
            SmallLabel(
                if (side == 0) "The font and color for folder names and note titles." else "The font, size and color that typing starts in.",
                c,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FontChip("Add font", false, c, Modifier.weight(1f), icon = SliverIcons.Plus) { pickFont.launch(FONT_TYPES) }
                FontChip("Favorites", favoritesOnly, c, Modifier.weight(1f), icon = SliverIcons.Star, iconTint = c.boxLine) { favoritesOnly = !favoritesOnly }
            }
            Spacer(Modifier.height(6.dp))
            // The designer (handoff item 144): fonts can also be dropped into the folder.
            SmallLabel("You can also put .ttf or .otf files in the Sliver Fonts folder inside your notes folder.", c)
            Spacer(Modifier.height(10.dp))
            Divider(c)
            // Each side has its own place in the list, so each opens at its own picked font.
            androidx.compose.runtime.key(side, favoritesOnly, favoritesRead) {
                FontList(
                    c, added, families, picked, favorites, favoritesOnly,
                    onPick = { id -> if (side == 0) NameDefaults.pickFont(settings, id) else onFont(id) },
                    onFavorite = { id -> if (favoritesRead) saveFavorites(if (id in favorites) favorites - id else favorites + id) },
                    onRemove = { removing = it },
                )
            }
            Divider(c)
            Spacer(Modifier.height(10.dp))
            if (side == 1) {
                SmallLabel("Size", c)
                SizeRow(c, typing.size, onSize)
                Spacer(Modifier.height(6.dp))
            }
            SmallLabel("Color", c)
            Spacer(Modifier.height(8.dp))
            // The color typing starts in (item 86; the designer, handoff item 251), two rows of
            // seven, as many as fit the box. Top: a jet black button and a white button that are
            // always there, the color wheel, then the pens' four newest recent colors (a color
            // picked with the wheel becomes the newest). Bottom: the pens' first seven favorite
            // colors. A place with no color yet is a dashed ring. No eyedropper.
            val set = remember { ColorStore.set(context, ColorStore.PEN) }
            // The side's own color. Folders and titles: none picked yet shows no ring.
            val nameColor = NameDefaults.color
            val now = if (side == 0) nameColor ?: 0 else typing.color or 0xFF000000.toInt()
            val pick: (Int) -> Unit = { color -> if (side == 0) NameDefaults.pickColor(settings, color) else onColor(color) }
            val fixed = listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
            val favoriteColors = set.favorites.map { it or 0xFF000000.toInt() }.take(7)
            val recents = set.recent.map { it or 0xFF000000.toInt() }.filter { it !in fixed }.take(4)
            // The color picked now, when no other dot shows it, stands first among the recents.
            val after = if (now == 0 || now in fixed + recents + favoriteColors) recents else listOf(now) + recents.take(3)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (color in fixed) FontColorDot(color, now, c) { pick(color) }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { wheel = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.size(26.dp)) { drawWheelButton() }
                }
                // An empty recent place opens the color wheel, as the folder boxes' do.
                for (slot in 0 until 4) FontColorDot(after.getOrNull(slot), now, c) { after.getOrNull(slot)?.let(pick) ?: run { wheel = true } }
            }
            Spacer(Modifier.height(6.dp))
            SmallLabel("Favorites", c)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (slot in 0 until 7) FontColorDot(favoriteColors.getOrNull(slot), now, c) { favoriteColors.getOrNull(slot)?.let(pick) }
            }
        }
    }
    if (wheel) {
        ColorPicker(
            setName = ColorStore.PEN,
            old = if (side == 0) NameDefaults.color ?: SliverColors.SliverPurple.toArgb() else typing.color,
            onEyedropper = null,
            onDone = {
                ColorStore.use(context, ColorStore.PEN, it)
                if (side == 0) NameDefaults.pickColor(settings, it) else onColor(it or 0xFF000000.toInt())
                wheel = false
            },
            onCancel = { wheel = false },
        )
    }
}

/**
 * One color of the Fonts box's Color row, in the home screens' style: a dot with a thin line
 * around it (so black and white show on any box), and a 2 dp bright violet ring when picked.
 */
@Composable
private fun FontColorDot(color: Int?, picked: Int, c: HomeColors, onClick: () -> Unit) {
    val on = color != null && (color or 0xFF000000.toInt()) == picked
    val line = c.menuWords.copy(alpha = 0.45f)
    Box(
        modifier = Modifier
            .size(34.dp)
            .border(2.dp, if (on) SliverColors.BrightViolet else Color.Transparent, CircleShape)
            .padding(4.dp)
            .clip(CircleShape)
            .then(
                if (color == null) {
                    // No color here yet: a dashed ring.
                    Modifier.drawBehind {
                        val dash = 3.dp.toPx()
                        drawCircle(
                            line,
                            size.minDimension / 2 - 0.75.dp.toPx(),
                            style = Stroke(1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
                        )
                    }
                } else {
                    Modifier.background(Color(color or 0xFF000000.toInt())).border(1.dp, line, CircleShape)
                },
            )
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    )
}

/**
 * One of the box's four bubbles (the designer), as the page style box's are: 36 dp, a thin gray
 * line, never filled; the one that is on has a 2 dp ring in the box line's color.
 */
@Composable
private fun FontChip(
    label: String,
    on: Boolean,
    c: HomeColors,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = c.menuWords,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(c.rowFill)
            .then(
                when {
                    on -> Modifier.border(2.dp, c.boxLine, shape)
                    c.dark -> Modifier
                    else -> Modifier.border(1.dp, c.rowLine, shape)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.padding(end = 6.dp).size(14.dp))
        }
        Text(text = label, color = c.menuWords, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Divider(c: HomeColors) {
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.seam))
}

@Composable
private fun SmallLabel(text: String, c: HomeColors) {
    Text(text = text, color = c.sub, fontSize = 13.sp)
}

/**
 * The list's rows in order, each its id, its name and whether it is an added font: the built-in
 * fonts, then the added ones, every font in its usual place (the designer, Build 339: favorites
 * do not sit at the top of the usual list). With [only] (the Favorites button on), just the
 * favorites, in the order they were made favorites.
 */
private fun fontRows(added: List<AddedFont>, favorites: List<String>, only: Boolean = false): List<Triple<String, String, Boolean>> {
    val all = FontStore.BUILT_IN.map { Triple(it, it, false) } + added.map { Triple(it.id, it.name, true) }
    return if (only) favorites.mapNotNull { id -> all.firstOrNull { it.first == id } } else all
}

/**
 * The built-in fonts, then the added ones, each name in its own font; the picked one is marked
 * and a favorite has a star. A long-press makes a font a favorite or takes that back.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FontList(
    c: HomeColors,
    added: List<AddedFont>,
    families: Map<String, FontFamily>,
    picked: String,
    favorites: List<String>,
    favoritesOnly: Boolean,
    onPick: (String) -> Unit,
    onFavorite: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    val scroll = rememberScrollState()
    val bar = c.seam
    // The box opens with the picked font in view, in the middle of the list where it can be
    // (the designer, Build 338: it always opened at the top). Once for each time the box is
    // opened, when the added fonts have been read; picking a font does not move the list.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var placed by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(added) {
        if (placed) return@LaunchedEffect
        val index = fontRows(added, favorites, favoritesOnly).indexOfFirst { it.first == picked }
        if (index < 0) return@LaunchedEffect
        placed = true
        androidx.compose.runtime.withFrameNanos { }
        val row = with(density) { 40.dp.toPx() }
        val shown = with(density) { 168.dp.toPx() }
        val top = with(density) { 4.dp.toPx() } + index * row
        scroll.scrollTo((top - (shown - row) / 2f).toInt().coerceAtLeast(0))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 168.dp)
            .drawWithContent {
                drawContent()
                // A thin scroll bar on the right when the list is longer than the box.
                if (scroll.maxValue > 0) {
                    val w = 3.dp.toPx()
                    val shown = size.height
                    val whole = shown + scroll.maxValue
                    val h = (shown * shown / whole).coerceAtLeast(24.dp.toPx())
                    val top = (shown - h) * scroll.value / scroll.maxValue
                    drawRoundRect(bar, Offset(size.width - w, top), Size(w, h), CornerRadius(w / 2))
                }
            }
            .verticalScroll(scroll)
            .padding(vertical = 4.dp, horizontal = 0.dp),
    ) {
        val rows = fontRows(added, favorites, favoritesOnly)
        if (rows.isEmpty()) {
            Text(
                text = "No favorite fonts yet. Press and hold a font to make it one.",
                color = c.sub,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            )
        }
        for ((id, name, isAdded) in rows) {
            val favorite = id in favorites
            val family = when (id) {
                "Serif" -> FontFamily.Serif
                "Mono" -> FontFamily.Monospace
                FontStore.DEFAULT -> FontFamily.Default
                else -> families[id] ?: FontFamily.Default
            }
            val on = id == picked
            val shape = RoundedCornerShape(8.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
                    .height(40.dp)
                    .clip(shape)
                    .background(if (on) pickedFill(c) else Color.Transparent)
                    .combinedClickable(
                        onClick = { onPick(id) },
                        onLongClick = { onFavorite(id) },
                        hapticFeedbackEnabled = false,
                    )
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (favorite) {
                    Icon(SliverIcons.Star, contentDescription = "Favorite", tint = c.title, modifier = Modifier.padding(end = 8.dp).size(14.dp))
                }
                Text(
                    text = name,
                    color = c.menuWords,
                    fontSize = 16.sp,
                    fontFamily = family,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isAdded) {
                    Text(text = "added", color = c.sub, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.weight(1f))
                if (on) {
                    Icon(SliverIcons.Check, contentDescription = "Picked", tint = c.title, modifier = Modifier.size(18.dp))
                }
                if (isAdded) {
                    // Built-in fonts cannot be removed. An added font's X asks first.
                    Box(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { onRemove(id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(SliverIcons.Close, contentDescription = "Remove this font", tint = c.sub, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

/** The picked font's gray box (sheet 27b). */
private fun pickedFill(c: HomeColors): Color = if (c.dark) Color(0xFF2A2B31) else Color(0xFF9497AB)

/** Size 1 to 64 (item 86): minus, a slider with the number over its knob, plus. */
@Composable
private fun SizeRow(c: HomeColors, start: Int, onSize: (Int) -> Unit) {
    var size by remember(start) { mutableIntStateOf(start) }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        StepButton("-", c) {
            if (size > 1) {
                size--
                onSize(size)
            }
        }
        SizeSlider(c, size, onChange = { size = it }, onDone = { onSize(size) }, modifier = Modifier.weight(1f))
        StepButton("+", c) {
            if (size < 64) {
                size++
                onSize(size)
            }
        }
    }
}

@Composable
private fun StepButton(sign: String, c: HomeColors, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (sign == "+") {
            Icon(SliverIcons.Plus, contentDescription = "Bigger", tint = c.menuWords, modifier = Modifier.size(16.dp))
        } else {
            Canvas(modifier = Modifier.size(16.dp)) {
                val y = size.height / 2
                drawLine(c.menuWords, Offset(size.width * 0.1f, y), Offset(size.width * 0.9f, y), 2.dp.toPx())
            }
        }
    }
}

@Composable
private fun SizeSlider(
    c: HomeColors,
    value: Int,
    onChange: (Int) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val knob = with(density) { 11.dp.toPx() }
    var width by remember { mutableIntStateOf(0) }
    fun valueAt(x: Float): Int {
        val span = (width - 2 * knob).coerceAtLeast(1f)
        return (1 + ((x - knob) / span * 63f).roundToInt()).coerceIn(1, 64)
    }
    // While dragging, the knob follows the finger smoothly; only the number snaps to whole sizes.
    var dragX by remember { mutableStateOf<Float?>(null) }
    val track = if (c.dark) Color(0xFF5A5C68) else Color(0xFF7D8094)
    val knobX = dragX?.coerceIn(knob, (width - knob).coerceAtLeast(knob))
        ?: (knob + (width - 2 * knob).coerceAtLeast(0f) * (value - 1) / 63f)
    Column(modifier = modifier) {
        Box(modifier = Modifier.fillMaxWidth().height(18.dp)) {
            Text(
                text = "$value",
                color = c.menuWords,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.offset { IntOffset((knobX - with(density) { 12.dp.toPx() }).roundToInt(), 0) }.width(24.dp),
            )
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .onSizeChanged { width = it.width }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onChange(valueAt(offset.x))
                        onDone()
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragX = it.x
                            onChange(valueAt(it.x))
                        },
                        onDragEnd = {
                            dragX = null
                            onDone()
                        },
                        onDragCancel = {
                            dragX = null
                            onDone()
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragX = change.position.x
                            onChange(valueAt(change.position.x))
                        },
                    )
                },
        ) {
            val y = size.height / 2
            drawLine(track, Offset(knob, y), Offset(size.width - knob, y), 3.dp.toPx())
            drawCircle(Color.White, knob, Offset(knobX, y))
            drawCircle(track, knob, Offset(knobX, y), style = Stroke(1.dp.toPx()))
        }
    }
}
