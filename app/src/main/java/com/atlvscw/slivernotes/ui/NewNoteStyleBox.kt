package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.NewNoteLook
import com.atlvscw.slivernotes.storage.AppSettings
import com.atlvscw.slivernotes.storage.ColorStore

/*
 * Page size and style for new notes (master item 41; the designer, mock New_note_popup_4.png):
 * a compact pop-up beside the open drawer, laid out like the in-note Note style box but in the
 * home look (HomeColors, so it follows light and dark mode). Template tiles in one row that scrolls sideways, Page size
 * and Orientation as small buttons, Page color and Line color as white, black, the starting gray
 * and the color wheel, with the colors picked on the wheel under them as Recent, then Margins.
 * Each pick is saved at once; a tap off the box, its X or Back closes it.
 */

private val NN_SIZES = listOf(
    "letter" to "Letter", "a4" to "A4", "a5" to "A5", "square" to "Square", "long" to "Long 1:2", "custom" to "Custom",
)

private val NN_TEMPLATES = listOf(
    "Blank" to "blank", "Lined" to "lined", "Lined narrow" to "lined_narrow", "Lined wide" to "lined_wide",
    "Grid" to "grid", "Grid narrow" to "grid_narrow", "Dots" to "dotted", "Cornell" to "cornell",
    "College" to "college", "Staffs" to "staffs", "Tablature" to "tablature",
) + com.atlvscw.slivernotes.note.ExtraTemplates.TILES

private fun parseHex(hex: String): Int = try {
    android.graphics.Color.parseColor(hex)
} catch (_: Exception) {
    0xFFB4B5CC.toInt()
}

/** The drawer row's second line, for example "Letter portrait, Lined, page #B4B5CC, lines #9FA1BA". */
fun newNoteSummary(look: NewNoteLook): String {
    val size = if (look.size == "custom") {
        "Custom ${trimNum(look.customW)} x ${trimNum(look.customH)} in"
    } else {
        NN_SIZES.firstOrNull { it.first == look.size }?.second ?: "Letter"
    }
    val tpl = NN_TEMPLATES.firstOrNull { it.second == look.template }?.first ?: "Lined"
    val page = "#" + look.pageColor.takeLast(6)
    val lines = if (look.template == "blank") "" else ", lines #" + look.lineColor.takeLast(6)
    return "$size ${if (look.landscape) "landscape" else "portrait"}, $tpl, page $page$lines"
}

private fun trimNum(d: Double): String = "%.2f".format(d).trimEnd('0').trimEnd('.')

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewNoteStyleBox(c: HomeColors, onMargins: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    var look by remember { mutableStateOf(settings.newNoteLook) }
    var wheel by remember { mutableStateOf<String?>(null) }
    val recent = remember { ColorStore.set(context, ColorStore.PAGE) }.recent
    fun set(next: NewNoteLook) {
        look = next
        settings.newNoteLook = next
    }
    BackHandler(enabled = wheel == null) { onClose() }

    // Beside the open drawer, near its row when the screen is tall enough; scrolls if it runs long.
    val tall = LocalConfiguration.current.screenHeightDp > 1000
    if (wheel == null) {
        TapOff(onClose) {
            Column(
                modifier = Modifier
                    .align(sided(Alignment.TopStart))
                    .safeDrawingPadding()
                    .sidedPadding(start = 312.dp, end = 12.dp, top = if (tall) 180.dp else 16.dp, bottom = 16.dp)
                    .widthIn(max = 476.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.screen)
                    .border(2.dp, c.boxLine, RoundedCornerShape(16.dp))
                    .pointerInput(Unit) { detectTapGestures { } }
                    .verticalScroll(rememberScrollState())
                    .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Page size and style for new notes",
                        color = c.boxTitle,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Box(modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                        Icon(SliverIcons.Close, contentDescription = "Close", tint = c.ink, modifier = Modifier.size(22.dp))
                    }
                }

                NnLabel("Template", c)
                // One row that scrolls sideways: the first seven, then Cornell, College, Staffs and
                // Tablature (the designer).
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((name, id) in NN_TEMPLATES) NnTile(name, id, look.template == id, c) { set(look.copy(template = id)) }
                }

                NnLabel("Page size", c)
                FlowRow(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((key, label) in NN_SIZES) if (key != "custom") NnChip(label, look.size == key, c) { set(look.copy(size = key)) }
                }
                // Customize page size (the designer, as in Note style): picked, a ring goes around just the
                // words and the width and height bubbles show to their right; the box does not grow.
                Row(
                    modifier = Modifier.padding(top = 8.dp).height(40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val ring = RoundedCornerShape(12.dp)
                    val custom = look.size == "custom"
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(ring)
                            .border(2.dp, if (custom) c.boxLine else Color.Transparent, ring)
                            .clickable { set(look.copy(size = "custom")) }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Customize page size", color = c.menuWords, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                    if (custom) {
                        NnInches(look.customW, c) { set(look.copy(customW = it)) }
                        Text("x", color = c.sub, fontSize = 12.sp)
                        NnInches(look.customH, c) { set(look.copy(customH = it)) }
                        Text("in", color = c.sub, fontSize = 12.sp)
                    } else {
                        Text("(Width x Height in)", color = c.sub, fontSize = 12.sp)
                    }
                }
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NnChip("Portrait", !look.landscape, c) { set(look.copy(landscape = false)) }
                    NnChip("Landscape", look.landscape, c) { set(look.copy(landscape = true)) }
                }

                NnColors("Page color", parseHex(look.pageColor), SliverColors.PageDefault.toArgbInt(), recent, c,
                    onPick = { set(look.copy(pageColor = colorHex(it or 0xFF000000.toInt()))) },
                    onWheel = { wheel = "page" })
                if (look.template != "blank") {
                    NnColors("Line color", parseHex(look.lineColor), SliverColors.LineDefault.toArgbInt(), recent, c,
                        onPick = { set(look.copy(lineColor = colorHex(it or 0xFF000000.toInt()))) },
                        onWheel = { wheel = "line" })
                }

                // Margins for new notes: opens the existing margins box over this one.
                val shape = RoundedCornerShape(12.dp)
                Row(
                    modifier = Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(shape)
                        .background(c.rowFill)
                        .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
                        .clickable(onClick = onMargins)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Margins for new notes", color = c.menuWords, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Icon(SliverIcons.Chevron, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(20.dp))
                }
                // Done closes the box (the designer); picks are already saved. Placed like Note style's Apply.
                Row(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Done",
                        color = c.boxLine,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClose).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
    wheel?.let { k ->
        val old = parseHex(if (k == "page") look.pageColor else look.lineColor)
        ColorPicker(
            setName = ColorStore.PAGE,
            old = old,
            white = k == "page",
            onEyedropper = null,
            onDone = {
                val color = it or 0xFF000000.toInt()
                // A color picked on the wheel joins Recent (the designer).
                ColorStore.use(context, ColorStore.PAGE, color)
                val hex = colorHex(color)
                set(if (k == "page") look.copy(pageColor = hex) else look.copy(lineColor = hex))
                wheel = null
            },
            onCancel = { wheel = null },
        )
    }
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt(),
)

@Composable
private fun NnLabel(text: String, c: HomeColors) {
    Text(text, color = c.menuWords, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
}

/**
 * A small button: 30 dp, rounded. The picked one is never filled (the designer: "I hate the filled
 * in buttons"); it gets a 2 dp outline in the same color as the drawer's
 * outlined row: Sliver purple, bright violet in dark mode (the designer).
 */
@Composable
private fun NnChip(label: String, picked: Boolean, c: HomeColors, onClick: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(c.rowFill)
            .then(
                when {
                    picked -> Modifier.border(2.dp, c.boxLine, shape)
                    c.dark -> Modifier
                    else -> Modifier.border(1.dp, c.rowLine, shape)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = c.menuWords, fontSize = 13.sp) }
}

/** A 56 x 76 template tile and its name; the picked one has a ring in the box line color (the designer). */
@Composable
private fun NnTile(name: String, id: String, picked: Boolean, c: HomeColors, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(60.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(60.dp, 80.dp)
                .then(if (picked) Modifier.border(2.dp, c.boxLine, RoundedCornerShape(8.dp)) else Modifier)
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(54.dp, 74.dp)) {
                drawRoundRect(Color(0xFFB4B5CC), cornerRadius = CornerRadius(6.dp.toPx()))
                nnDrawTile(id)
            }
        }
        Text(name, color = c.menuWords, fontSize = 10.sp, lineHeight = 11.sp, textAlign = TextAlign.Center)
    }
}

/** The tiles' line spacing, the Note style box's numbers drawn smaller for these tiles (its own copy). */
private fun nnSpacing(id: String): Float = when (id) {
    "lined_narrow", "grid_narrow" -> 22f
    "lined_wide" -> 48f
    "college" -> 28f
    "staffs" -> 8f
    "tablature" -> 7f
    else -> 32f
} * 0.2f

private fun DrawScope.nnDrawTile(id: String) {
    if (drawExtraTile(id)) return
    val line = Color(0xFF7A7D99)
    val one = 1.dp.toPx().coerceAtLeast(1f)
    val sp = nnSpacing(id).dp.toPx().coerceAtLeast(2f)
    val w = size.width
    val h = size.height
    fun across(y: Float) = drawRect(line, Offset(0f, y - one), androidx.compose.ui.geometry.Size(w, one))
    fun down(x: Float) = drawRect(line, Offset(x - one, 0f), androidx.compose.ui.geometry.Size(one, h))
    when (id) {
        "blank" -> {}
        "grid", "grid_narrow" -> {
            var y = sp
            while (y < h) { across(y); y += sp }
            var x = sp
            while (x < w) { down(x); x += sp }
        }
        "dotted" -> {
            var y = sp
            while (y < h) {
                var x = sp
                while (x < w) { drawCircle(line, one, Offset(x, y)); x += sp }
                y += sp
            }
        }
        "staffs", "tablature" -> {
            val first = if (id == "staffs") 4 else 3
            var top = 0f
            while (top < h) {
                for (k in first..8) if (top + k * sp < h) across(top + k * sp)
                top += 12 * sp
            }
        }
        else -> {
            var y = sp
            while (y < h) { across(y); y += sp }
            if (id == "cornell") down((70f * 0.2f).dp.toPx())
        }
    }
}

/** A color heading, then white (in its box), black, the starting gray and the wheel, then Recent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NnColors(
    label: String, now: Int, gray: Int, recent: List<Int>, c: HomeColors, onPick: (Int) -> Unit, onWheel: () -> Unit,
) {
    NnLabel(label, c)
    Row(
        modifier = Modifier.padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // No box around white (the designer).
        NnDot(0xFFFFFFFF.toInt(), now, c.boxLine, onPick)
        NnDot(0xFF000000.toInt(), now, c.boxLine, onPick)
        NnDot(gray, now, c.boxLine, onPick)
        Box(
            modifier = Modifier.padding(start = 4.dp).size(28.dp).clip(CircleShape).clickable(onClick = onWheel),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(24.dp)) { drawWheelButton() }
        }
    }
    if (recent.isNotEmpty()) {
        Text("Recent", color = c.sub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        FlowRow(modifier = Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (color in recent) NnDot(color, now, c.boxLine, onPick)
        }
    }
}

/** A 28 dp color dot (36 with room for its ring); the picked one has a 2 dp ring in the box line color (the designer). */
@Composable
private fun NnDot(color: Int, now: Int, ring: Color, onPick: (Int) -> Unit) {
    val picked = (color or 0xFF000000.toInt()) == (now or 0xFF000000.toInt())
    Box(
        modifier = Modifier
            .size(36.dp)
            .then(if (picked) Modifier.border(2.dp, ring, CircleShape) else Modifier)
            .padding(4.dp)
            .clip(CircleShape)
            .background(Color(color))
            .clickable { onPick(color) },
    )
}

/** Inches, 1 to 50; kept when it is a number in range. */
@Composable
private fun NnInches(value: Double, c: HomeColors, onChange: (Double) -> Unit) {
    var text by remember { mutableStateOf(trimNum(value)) }
    BasicTextField(
        value = text,
        onValueChange = { v ->
            text = v.filter { it.isDigit() || it == '.' }.take(5)
            text.toDoubleOrNull()?.takeIf { it in 1.0..50.0 }?.let(onChange)
        },
        singleLine = true,
        textStyle = TextStyle(color = c.menuWords, fontSize = 13.sp, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(c.menuWords),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier
            .width(44.dp)
            .height(28.dp)
            .border(1.dp, c.rowLine, RoundedCornerShape(8.dp))
            .padding(top = 5.dp),
    )
}
