package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.layout.fillMaxWidth

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.horizontalScroll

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.storage.Templates
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.asImageBitmap

/*
 * The Note style box (items 42, 44, 84; sheet 23; the designer), from the note's More menu, built
 * from the app prototype's noteStyleBox and its CSS (.panel.nstyle and the rest): 540 dp wide,
 * Basic and Custom tabs, the template tiles, Page color and Line color, and Apply to This page or
 * All pages. Custom shows its Add template tile; adding templates is not built yet.
 */

private val NsFill = Color(0xFF2C2D36)
private val NsText = Color(0xFFEDEDF3)
private val NsSub = Color(0xFFA9AABB)
private val NsField = Color(0xFF43444F)

/** The prototype's FAV6, after white. */
// Page color and Line color (the designer): white, black, the starting gray, the dropper, the wheel, then Recent.
private const val NS_BLACK = 0xFF000000.toInt()
private const val NS_PAGE_GRAY = 0xFFB4B5CC.toInt()
private const val NS_LINE_GRAY = 0xFF9FA1BA.toInt()
private const val NS_WHITE = 0xFFFFFFFF.toInt()

/** The Basic tiles, by name, and the template ID each saves (Appendix B section 4 field 3). */
private val NS_TILES = listOf(
    "Blank" to "blank", "Lined" to "lined", "Lined narrow" to "lined_narrow", "Lined wide" to "lined_wide",
    "Grid" to "grid", "Grid narrow" to "grid_narrow", "Dots" to "dotted", "Cornell" to "cornell",
    "College" to "college", "Staffs" to "staffs", "Tablature" to "tablature",
) + com.atlvscw.slivernotes.note.ExtraTemplates.TILES

/** The prototype's tile spacing (TPL_SPACING), in its own pixels, drawn at 0.28 as dp. */
private fun tileSpacing(id: String): Float = when (id) {
    "lined_narrow", "grid_narrow" -> 22f
    "lined_wide" -> 48f
    "college" -> 28f
    "staffs" -> 8f
    "tablature" -> 7f
    else -> 32f
}

/** The colors as the page file saves them. */
fun colorHex(color: Int): String = String.format("#%08X", color)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoteStyleBox(
    template: String,
    pageColor: Int,
    lineColor: Int,
    /** The current page's size in points. */
    width: Float,
    height: Float,
    /** The last argument: the page size picked, in points, or null when it was not touched. */
    onApply: (template: String, pageColor: Int, lineColor: Int, allPages: Boolean, size: Pair<Double, Double>?) -> Unit,
    onClose: () -> Unit,
) {
    var tab by remember { mutableStateOf(if (template.startsWith(Templates.PREFIX)) "Custom" else "Basic") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // The templates the designer added (item 42; the designer), and the one long-pressed for Rename and Delete.
    var custom by remember { mutableStateOf(Templates.list(context)) }
    // Matched with the Sliver Templates folder when the box opens (handoff item 407).
    androidx.compose.runtime.LaunchedEffect(Unit) { if (Templates.sync(context)) custom = Templates.list(context) }
    var editing by remember { mutableStateOf<Templates.Template?>(null) }
    var editName by remember { mutableStateOf("") }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val base = nameOf(context, uri)
                if (Templates.add(context, uri, base) > 0) custom = Templates.list(context)
                else android.widget.Toast.makeText(context, "That file could not be used as a template.", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    var tpl by remember { mutableStateOf(template) }
    // Recent page and line colors, shared with the new notes pop-up (the designer).
    val recent = remember { ColorStore.set(context, ColorStore.PAGE) }.recent
    var page by remember { mutableIntStateOf(pageColor) }
    var line by remember { mutableIntStateOf(lineColor) }
    var all by remember { mutableStateOf(false) }
    // Page size (the designer): the size and orientation, picked from the current page.
    val startSize = remember { sizeOf(width, height) }
    var sizeName by remember { mutableStateOf(startSize.first) }
    var landscape by remember { mutableStateOf(width > height) }
    var customW by remember { mutableStateOf(inches(width)) }
    var customH by remember { mutableStateOf(inches(height)) }
    var sizeTouched by remember { mutableStateOf(false) }
    // Which color the wheel or the eyedropper is for: "page" or "line".
    var wheel by remember { mutableStateOf<String?>(null) }
    var dropper by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = wheel == null && dropper == null) { onClose() }

    if (dropper == null && wheel == null) {
        TapOff(onClose) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 40.dp, top = 70.dp)
                    .width(380.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(NsFill)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
            ) {
                Row(modifier = Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Note style", color = NsText, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Box(modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                        Icon(SliverIcons.Close, contentDescription = "Close", tint = NsText, modifier = Modifier.size(22.dp))
                    }
                }
                Row(modifier = Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in listOf("Basic", "Custom")) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(if (tab == t) NsField else Color.Transparent)
                                .clickable { tab = t }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) { Text(t, color = NsText, fontSize = 13.sp) }
                    }
                }
                // One row that scrolls sideways, on both tabs (the designer); the box is 380 dp wide.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (tab == "Basic") {
                        for ((name, id) in NS_TILES) NsTile(name, tpl == id, { drawTile(id) }) { tpl = id }
                    } else {
                        for (t in custom) {
                            val id = Templates.PREFIX + t.sha
                            NsPictureTile(t, tpl == id, onClick = { tpl = id }, onLongClick = {
                                editing = t
                                editName = t.name
                            })
                        }
                    }
                }
                // Custom: Add template sits under the row (the designer).
                if (tab == "Custom") {
                    Row(
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .height(32.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, NsSub, RoundedCornerShape(16.dp))
                            .clickable { pick.launch(arrayOf("image/*", "application/pdf")) }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("+", color = NsText, fontSize = 18.sp)
                        Text("Add template", color = NsText, fontSize = 13.sp)
                    }
                }
                // Rename and Delete for the template long-pressed.
                editing?.let { t ->
                    Row(
                        modifier = Modifier.padding(top = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        androidx.compose.foundation.text.BasicTextField(
                            value = editName,
                            onValueChange = { editName = it.replace('\n', ' ').take(50) },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = NsText, fontSize = 13.sp),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(NsText),
                            modifier = Modifier
                                .width(220.dp)
                                .height(30.dp)
                                .border(1.dp, NsSub, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                        Text("Rename", color = SliverColors.BrightViolet, fontSize = 13.sp, modifier = Modifier.clickable {
                            Templates.rename(context, t.sha, editName.trim())
                            val renamedSha = t.sha
                            val renamedTo = editName.trim()
                            scope.launch { Templates.folderRenamed(context, renamedSha, renamedTo) }
                            custom = Templates.list(context)
                            editing = null
                        }.padding(4.dp))
                        Text("Delete", color = SliverColors.BrightViolet, fontSize = 13.sp, modifier = Modifier.clickable {
                            Templates.delete(context, t.sha)
                            val deletedSha = t.sha
                            scope.launch { Templates.folderRemoved(context, deletedSha) }
                            custom = Templates.list(context)
                            editing = null
                        }.padding(4.dp))
                        Text("Cancel", color = NsSub, fontSize = 13.sp, modifier = Modifier.clickable { editing = null }.padding(4.dp))
                    }
                }
                // The Custom tab shows only its tiles and Apply (the designer): a picture template sets its own
                // shape and colors.
                if (tab == "Basic") {
                Text("Page size", color = NsSub, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
                FlowRow(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (name in NS_SIZES.map { it.first }) {
                        NsChip(name, sizeName == name) {
                            sizeName = name
                            sizeTouched = true
                        }
                    }
                }
                // Customize page size (the designer, mock Customize_size_4_after.png): its own row under the
                // sizes. Picked, a violet ring goes around just the words and the width and height bubbles
                // show to their right; the box does not grow.
                Row(
                    modifier = Modifier.padding(top = 8.dp).height(40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val ring = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clip(ring)
                            .border(2.dp, if (sizeName == "Custom") SliverColors.BrightViolet else Color.Transparent, ring)
                            .clickable {
                                sizeName = "Custom"
                                sizeTouched = true
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Customize page size", color = NsText, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                    if (sizeName == "Custom") {
                        NsInches(customW) {
                            customW = it
                            sizeTouched = true
                        }
                        Text("x", color = NsSub, fontSize = 12.sp)
                        NsInches(customH) {
                            customH = it
                            sizeTouched = true
                        }
                        Text("in", color = NsSub, fontSize = 12.sp)
                    } else {
                        Text("(Width x Height in)", color = NsSub, fontSize = 12.sp)
                    }
                }
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NsChip("Portrait", !landscape) {
                        landscape = false
                        sizeTouched = true
                    }
                    NsChip("Landscape", landscape) {
                        landscape = true
                        sizeTouched = true
                    }
                }
                NsColorRow("Page color", page, NS_PAGE_GRAY, recent, onPick = { page = it }, onDropper = { dropper = "page" }, onWheel = { wheel = "page" })
                NsColorRow("Line color", line, NS_LINE_GRAY, recent, dimmed = tpl.startsWith(Templates.PREFIX), onPick = { line = it }, onDropper = { dropper = "line" }, onWheel = { wheel = "line" })
                }
                Row(
                    modifier = Modifier.padding(top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Apply to", color = NsSub, fontSize = 13.sp)
                    // Looks like Portrait and Landscape: a violet ring when picked, no fill (the designer).
                    for ((label, value) in listOf("This page" to false, "All pages" to true)) {
                        NsChip(label, all == value) { all = value }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Apply",
                        color = SliverColors.BrightViolet,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            val size = if (!sizeTouched) {
                                null
                            } else {
                                val (w, h) = if (sizeName == "Custom") {
                                    (customW.toDoubleOrNull() ?: 8.5).coerceIn(1.0, 50.0) * 72.0 to
                                        (customH.toDoubleOrNull() ?: 11.0).coerceIn(1.0, 50.0) * 72.0
                                } else {
                                    val s = NS_SIZES.first { it.first == sizeName }.second
                                    s.first * 72.0 to s.second * 72.0
                                }
                                // Custom's boxes are width and height as typed; the others turn for Landscape.
                                if (sizeName != "Custom" && landscape) maxOf(w, h) to minOf(w, h)
                                else if (sizeName != "Custom") minOf(w, h) to maxOf(w, h)
                                else w to h
                            }
                            onApply(tpl, page, line, all, size)
                        }.padding(4.dp),
                    )
                }
            }
        }
    }
    wheel?.let { k ->
        val old = if (k == "page") page else line
        ColorPicker(
            setName = ColorStore.PAGE,
            old = old,
            white = k == "page",
            onEyedropper = {
                wheel = null
                dropper = k
            },
            onDone = {
                // A color picked on the wheel joins Recent (the designer).
                ColorStore.use(context, ColorStore.PAGE, it or 0xFF000000.toInt())
                if (k == "page") page = it else line = it
                wheel = null
            },
            onCancel = { wheel = null },
        )
    }
    dropper?.let { k ->
        EyedropperLayer(
            onPicked = {
                if (k == "page") page = it else line = it
                dropper = null
            },
            onCancel = { dropper = null },
        )
    }
}

/** The page sizes of item 41, in inches, portrait. */
private val NS_SIZES = listOf(
    "Letter" to (8.5 to 11.0), "A4" to (8.27 to 11.69), "A5" to (5.83 to 8.27),
    "Square" to (8.5 to 8.5), "Long 1:2" to (8.5 to 17.0),
)

private fun inches(points: Float): String = "%.2f".format(points / 72f).trimEnd('0').trimEnd('.')

/** Which size [w] by [h] points is, or Custom. */
private fun sizeOf(w: Float, h: Float): Pair<String, Boolean> {
    val a = minOf(w, h) / 72f
    val b = maxOf(w, h) / 72f
    for ((name, s) in NS_SIZES) {
        if (kotlin.math.abs(a - s.first) < 0.02 && kotlin.math.abs(b - s.second) < 0.02) return name to (w > h)
    }
    return "Custom" to (w > h)
}

/** A choice button in the prototype's tab look: 30 dp, rounded, filled when picked. */
@Composable
private fun NsChip(label: String, picked: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            // Picked: a violet ring, no fill (the designer).
            .border(
                if (picked) 2.dp else 1.dp,
                if (picked) SliverColors.BrightViolet else NsSub.copy(alpha = 0.5f),
                RoundedCornerShape(15.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = NsText, fontSize = 13.sp) }
}

/** A small box for inches, 1 to 50, numbers only. */
@Composable
private fun NsInches(value: String, onChange: (String) -> Unit) {
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() || it == '.' }.take(5)) },
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(color = NsText, fontSize = 13.sp, textAlign = TextAlign.Center),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(NsText),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
        modifier = Modifier
            .width(44.dp)
            .height(28.dp)
            .border(1.dp, NsSub, RoundedCornerShape(8.dp))
            .padding(top = 5.dp),
    )
}

/** The file's name without its ending, for a new template's name. */
private fun nameOf(context: android.content.Context, uri: android.net.Uri): String = try {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
    } ?: "Template"
} catch (_: Exception) {
    "Template"
}

/** A template the designer added: its picture, small, in the tile; long-press for Rename and Delete. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun NsPictureTile(t: Templates.Template, picked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    var thumb by remember(t.sha) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    androidx.compose.runtime.LaunchedEffect(t.sha) {
        thumb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(t.file.path, o)
                var k = 1
                while (o.outWidth / (k * 2) >= 200 && o.outHeight / (k * 2) >= 200) k *= 2
                android.graphics.BitmapFactory.decodeFile(t.file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = k })
                    ?.asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }
    }
    Column(
        modifier = Modifier.width(80.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(80.dp, 108.dp)
                .then(if (picked) Modifier.border(2.dp, SliverColors.BrightViolet, RoundedCornerShape(8.dp)) else Modifier)
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(modifier = Modifier.size(76.dp, 104.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFB4B5CC))) {
                thumb?.let {
                    androidx.compose.foundation.Image(
                        it, contentDescription = null, modifier = Modifier.matchParentSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    )
                }
            }
        }
        Text(t.name, color = NsText, fontSize = 11.sp, lineHeight = 12.sp, textAlign = TextAlign.Center, maxLines = 2)
    }
}

/** One tile: a 76 x 104 picture, its name under it; [draw] null is the dashed Add template tile. */
@Composable
private fun NsTile(name: String, picked: Boolean, draw: (DrawScope.() -> Unit)?, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(80.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(80.dp, 108.dp)
                .then(if (picked) Modifier.border(2.dp, SliverColors.BrightViolet, RoundedCornerShape(8.dp)) else Modifier)
                .padding(2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(76.dp, 104.dp)) {
                if (draw != null) {
                    drawRoundRect(Color(0xFFB4B5CC), cornerRadius = CornerRadius(6.dp.toPx()))
                    draw()
                } else {
                    drawRoundRect(
                        NsSub,
                        cornerRadius = CornerRadius(6.dp.toPx()),
                        style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                    )
                }
            }
            if (draw == null) Text("+", color = NsText, fontSize = 28.sp)
        }
        Text(name, color = NsText, fontSize = 11.sp, lineHeight = 12.sp, textAlign = TextAlign.Center)
    }
}

/** A tile's picture, close to the real page but not at real spacing (item 42), as the prototype draws it. */
private fun DrawScope.drawTile(id: String) {
    if (drawExtraTile(id)) return
    val line = Color(0xFF7A7D99)
    val one = 1.dp.toPx().coerceAtLeast(1f)
    val sp = (tileSpacing(id) * 0.28f).dp.toPx().coerceAtLeast(2f)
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
            if (id == "cornell") down((70f * 0.28f).dp.toPx())
        }
    }
}

/** "Page color" or "Line color": white, black, the starting [gray], the eyedropper, the wheel, then Recent under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NsColorRow(
    label: String, now: Int, gray: Int, recent: List<Int>, dimmed: Boolean = false,
    onPick: (Int) -> Unit, onDropper: () -> Unit, onWheel: () -> Unit,
) {
    // [dimmed]: a picture template has its own lines (the designer); shown in place, not used.
    val fade = Modifier.alpha(if (dimmed) 0.35f else 1f)
    Text(label, color = NsSub, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).then(fade))
    Row(
        modifier = Modifier.padding(top = 6.dp).then(fade).then(
            if (dimmed) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); e.changes.forEach { it.consume() } } } } else Modifier,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // No box around white (the designer).
        NsDot(NS_WHITE, now, onPick)
        NsDot(NS_BLACK, now, onPick)
        NsDot(gray, now, onPick)
        Box(modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onDropper), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(22.dp)) { drawDropper(NsText) }
        }
        Box(modifier = Modifier.size(24.dp).clip(CircleShape).clickable(onClick = onWheel)) {
            Canvas(modifier = Modifier.size(24.dp)) { drawWheelButton() }
        }
    }
    if (recent.isNotEmpty()) {
        Text("Recent", color = NsSub, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp).then(fade))
        FlowRow(
            modifier = Modifier.padding(top = 2.dp).then(fade).then(
                if (dimmed) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); e.changes.forEach { it.consume() } } } } else Modifier,
            ),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (c in recent) NsDot(c, now, onPick)
        }
    }
}

/** A 28 dp color dot (36 with room for its ring); the picked one has a 2 dp bright violet ring 2 dp out. */
@Composable
private fun NsDot(color: Int, now: Int, onPick: (Int) -> Unit) {
    val picked = (color or 0xFF000000.toInt()) == (now or 0xFF000000.toInt())
    Box(
        modifier = Modifier
            .size(36.dp)
            .then(if (picked) Modifier.border(2.dp, SliverColors.BrightViolet, CircleShape) else Modifier)
            .padding(4.dp)
            .clip(CircleShape)
            .background(Color(color))
            .clickable { onPick(color) },
    )
}

/**
 * A tile for one of the ten templates of 2026-11-21 (note/ExtraTemplates.kt): the real page drawing,
 * shrunk to the tile, with the tiles' line color. Used by this box and the new notes pop-up. Returns
 * false for any other template, which keeps its own tile drawing.
 */
internal fun DrawScope.drawExtraTile(id: String): Boolean {
    if (!com.atlvscw.slivernotes.note.ExtraTemplates.has(id)) return false
    val scale = size.width / 612f
    drawContext.canvas.nativeCanvas.let { c ->
        com.atlvscw.slivernotes.note.ExtraTemplates.draw(
            c, id, 0xFFB4B5CC.toInt(), 0xFF7A7D99.toInt(), 612f, size.height / scale, scale,
        )
    }
    return true
}
