package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.NoteFiles
import com.atlvscw.slivernotes.note.PreparedPicture
import com.atlvscw.slivernotes.storage.ColorStore
import com.atlvscw.slivernotes.storage.Docs
import com.atlvscw.slivernotes.storage.FolderItem
import com.atlvscw.slivernotes.storage.FolderSettings
import com.atlvscw.slivernotes.storage.NoteItem
import com.atlvscw.slivernotes.storage.TileCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The quick colors of the Cover box (sheet 24; prototype FAV6). */
private val COVER_COLORS = listOf(0xFF000000, 0xFF4700B5, 0xFF7319FF, 0xFF1D9E75, 0xFF378ADD, 0xFFEF9F27).map { it.toInt() }

/** The square preview, 200 dp (prototype .covprev .nbox). */
private const val PREVIEW_DP = 200

/** The tile's saved picture for an image cover, in pixels each way (sharp on a 112 dp tile). */
private const val SQUARE_PX = 448

private enum class CoverKind { First, Image, Color }

/**
 * The Cover box (item 43, sheet 24; prototype dialog "cover"), opened from Cover in the home
 * selection bar with one note picked. The gray box look (C.7) with "Cover" and an X, the three
 * choices First page, Image and Color and text (the picked one in a 2 dp Sliver purple ring),
 * the 200 dp square preview, then only the picked choice's part: Image has its hint and Choose
 * image, and the picture can be pinched and dragged in the square; Color and text has the six
 * colors, the eyedropper and the color wheel, and one line of text (40 characters). Apply saves
 * the cover inside the note's file (NoteFiles.setCover); the note is never opened.
 */
@Composable
fun CoverBox(
    tree: Uri,
    note: NoteItem,
    c: HomeColors,
    onClose: () -> Unit,
    onApplied: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val old = note.cover
    var kind by remember {
        mutableStateOf(
            when {
                old == null -> CoverKind.First
                old.isImage -> CoverKind.Image
                else -> CoverKind.Color
            },
        )
    }
    var color by remember { mutableStateOf(old?.color ?: COVER_COLORS[1]) }
    var text by remember { mutableStateOf(old?.text.orEmpty()) }
    var pattern by remember { mutableStateOf(old?.pattern ?: "plain") }
    // A newly chosen picture, shown smaller for the crop, and where it sits in the square.
    var picked by remember { mutableStateOf<PreparedPicture?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var wheel by remember { mutableStateOf(false) }
    var eyedropper by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val squarePx = with(density) { PREVIEW_DP.dp.toPx() }

    /** The scale of the shown picture in the square, and its top left kept so it covers the square. */
    fun baseScale(b: Bitmap) = squarePx / min(b.width, b.height)
    fun clamp(b: Bitmap, o: Offset, z: Float): Offset {
        val s = baseScale(b) * z
        val w = b.width * s
        val h = b.height * s
        return Offset(o.x.coerceIn(squarePx - w, 0f), o.y.coerceIn(squarePx - h, 0f))
    }

    // Choose image: the gallery apps themselves, as Insert does (the designer).
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val p = com.atlvscw.slivernotes.note.Pictures.prepare(context, uri)
            val b = p?.let { decode(it, 1024) }
            if (p == null || b == null) {
                Toast.makeText(context, "This picture could not be opened.", Toast.LENGTH_LONG).show()
                return@launch
            }
            picked = p
            shown = b
            zoom = 1f
            val s = baseScale(b)
            offset = clamp(b, Offset((squarePx - b.width * s) / 2f, (squarePx - b.height * s) / 2f), 1f)
        }
    }

    fun apply() {
        if (saving) return
        val chosenKind = kind
        val p = picked
        val b = shown
        val cover = when (chosenKind) {
            CoverKind.First -> JSONObject().put("kind", "firstPage")
            CoverKind.Color -> JSONObject().put("kind", "colorText")
                .put("color", "#%08X".format(color))
                .put("text", text.take(40))
                .put("pattern", pattern)
            CoverKind.Image -> {
                if (p == null || b == null) {
                    if (old?.isImage != true) {
                        Toast.makeText(context, "Choose an image first.", Toast.LENGTH_SHORT).show()
                        return
                    }
                    // The image cover the note already has keeps its picture; only its text changes.
                    val kept = JSONObject(old.json.toString()).put("text", text.take(40))
                    saving = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                NoteFiles.setCover(context, Docs.uri(tree, note.docId), kept, null, null, keepPicture = true)
                                true
                            } catch (e: Exception) {
                                android.util.Log.w("SliverNotes", "The cover could not be saved", e)
                                false
                            }
                        }
                        saving = false
                        if (ok) onApplied() else Toast.makeText(context, "The cover could not be saved.", Toast.LENGTH_LONG).show()
                    }
                    return
                }
                val s = baseScale(b) * zoom
                val crop = listOf(
                    -offset.x / (b.width * s),
                    -offset.y / (b.height * s),
                    squarePx / (b.width * s),
                    squarePx / (b.height * s),
                ).map { (it.coerceIn(0f, 1f) * 10000f).roundToInt() / 10000.0 }
                JSONObject().put("kind", "image").put("asset", p.sha).put("crop", JSONArray(crop)).put("text", text.take(40))
            }
        }
        saving = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val square = if (chosenKind == CoverKind.Image && p != null) squarePicture(p, cover.getJSONArray("crop")) else null
                    if (chosenKind == CoverKind.Image && square == null) throw java.io.IOException("No cover picture")
                    NoteFiles.setCover(context, Docs.uri(tree, note.docId), cover, if (chosenKind == CoverKind.Image) p else null, square)
                    true
                } catch (e: Exception) {
                    android.util.Log.w("SliverNotes", "The cover could not be saved", e)
                    false
                }
            }
            saving = false
            if (ok) onApplied() else Toast.makeText(context, "The cover could not be saved.", Toast.LENGTH_LONG).show()
        }
    }

    BackHandler(enabled = !wheel && !eyedropper) { onClose() }

    val shape = RoundedCornerShape(16.dp)
    TapOff(onClose) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(16.dp)
                .widthIn(max = 500.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(c.screen)
                .border(2.dp, c.boxLine, shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(22.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cover", color = c.boxTitle, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Icon(
                    SliverIcons.Close, contentDescription = "Close", tint = c.menuWords,
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose).padding(9.dp),
                )
            }
            Row(modifier = Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CoverTab("First page", kind == CoverKind.First, c) { kind = CoverKind.First }
                CoverTab("Image", kind == CoverKind.Image, c) { kind = CoverKind.Image }
                CoverTab("Color and pattern", kind == CoverKind.Color, c) { kind = CoverKind.Color }
            }
            // The preview: the square tile as it will look, in the middle. With Color and pattern,
            // the pattern list scrolls in the space on its right (the designer's sketch).
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                val square = RoundedCornerShape(16.dp)
                Box(
                    modifier = Modifier
                        .size(PREVIEW_DP.dp)
                        .border(2.dp, Color.White, square)
                        .clip(square),
                ) {
                    when (kind) {
                        CoverKind.First -> FirstPageCover(note)
                        CoverKind.Color -> ColorCover(color, text, PREVIEW_DP.dp, pattern)
                        CoverKind.Image -> {
                            val b = shown
                            if (b != null) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(b) {
                                            detectTransformGestures { centroid, pan, change, _ ->
                                                val z = (zoom * change).coerceIn(1f, 8f)
                                                val k = z / zoom
                                                // Zoom about the fingers, then follow the drag.
                                                val moved = Offset(
                                                    centroid.x - (centroid.x - offset.x) * k + pan.x,
                                                    centroid.y - (centroid.y - offset.y) * k + pan.y,
                                                )
                                                zoom = z
                                                offset = clamp(b, moved, z)
                                            }
                                        },
                                ) {
                                    val s = baseScale(b) * zoom
                                    drawIntoCanvasCompat(b, offset, s)
                                }
                                // The optional text, as the tile will show it.
                                if (text.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(Color.Black.copy(alpha = 0.38f))
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        Text(text, color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold, maxLines = 4)
                                    }
                                }
                            } else if (old?.image != null) {
                                NoteCover(note, PREVIEW_DP.dp, TileCover(old.image, null, text, old.json))
                            } else {
                                Box(Modifier.fillMaxSize().background(c.seam))
                            }
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                    if (kind == CoverKind.Color) PatternList(pattern, c) { pattern = it }
                }
            }
            when (kind) {
                CoverKind.First -> Unit
                CoverKind.Image -> {
                    Text(
                        "Pinch to zoom, drag to position",
                        color = c.sub,
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                        val ring = RoundedCornerShape(18.dp)
                        Box(
                            modifier = Modifier
                                .clip(ring)
                                .border(2.dp, SliverColors.SliverPurple, ring)
                                .clickable {
                                    choose.launch(
                                        android.content.Intent(android.content.Intent.ACTION_PICK)
                                            .setDataAndType(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*"),
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text("Choose image", color = c.menuWords, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    // The optional line of text over the picture (the designer).
                    TypingBar(text, c) { text = it }
                }
                CoverKind.Color -> {
                    Row(
                        modifier = Modifier.padding(top = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (dot in COVER_COLORS) {
                            val ring = if (dot == color) SliverColors.BrightViolet else Color.Transparent
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .border(2.dp, ring, CircleShape)
                                    .padding(4.dp)
                                    .clip(CircleShape)
                                    .background(Color(dot))
                                    .clickable { color = dot },
                            )
                        }
                        Box(
                            modifier = Modifier.size(32.dp).clip(CircleShape).clickable { eyedropper = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.size(24.dp)) { drawDropper(c.menuWords) }
                        }
                        Box(
                            modifier = Modifier.size(32.dp).padding(4.dp).clip(CircleShape).clickable { wheel = true },
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) { drawWheelButton() }
                        }
                    }
                    TypingBar(text, c) { text = it }
                }
            }
            Spacer(Modifier.height(16.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Pill(if (saving) "Saving" else "Apply", c, Modifier.width(110.dp), action = true) { apply() }
            }
        }
    }
    if (eyedropper) {
        EyedropperLayer(
            onPicked = {
                color = it
                eyedropper = false
            },
            onCancel = { eyedropper = false },
        )
    }
    if (wheel) {
        ColorPicker(
            setName = ColorStore.PEN,
            old = color,
            onEyedropper = {
                wheel = false
                eyedropper = true
            },
            onDone = {
                color = it
                wheel = false
            },
            onCancel = { wheel = false },
        )
    }
}

/** A folder's cover in its Cover box: 150 x 200 dp, a folder tile's own shape. */
private const val FOLDER_W_DP = 150
private const val FOLDER_H_DP = 200

/** A folder's saved cover picture, in pixels (sharp on a 112 dp wide tile). */
private const val FOLDER_W_PX = 448
private const val FOLDER_H_PX = 600

/**
 * A folder's Cover box (the designer: "add the cover function to the folders themselves",
 * using what the notes' box already has), opened from Cover in the home selection bar with one
 * folder picked. The same gray box, its own copy so the notes' box is not touched: Image
 * (Choose image, pinch and drag in the folder's shape) and Color and pattern (the folder colors'
 * own rows and wheel, and the notes' pattern list). There is no First page and no line of text:
 * a folder shows its name in the middle of its cover. Apply saves into the folder's settings
 * file, and a picture into a file beside it (FolderSettings.writeCover).
 */
@Composable
fun FolderCoverBox(
    tree: Uri,
    folder: FolderItem,
    c: HomeColors,
    onClose: () -> Unit,
    onApplied: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val oldPicture = folder.image
    var kind by remember { mutableStateOf(if (oldPicture != null) CoverKind.Image else CoverKind.Color) }
    var color by remember { mutableStateOf(folder.color) }
    var pattern by remember { mutableStateOf(folder.pattern) }
    // The color of the name and the folder symbol (the designer); null is the app's own choice.
    var nameColor by remember { mutableStateOf(folder.nameColor) }
    // Which of the two the color rows are setting: the name (true) or the cover.
    var forName by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<PreparedPicture?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var wheel by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // The title panel (the designer): a TitleFrames ID, "none", "soft", or null for never set
    // (a picture cover then has the soft dark band, as before). [panelFill] null is line work only.
    var panel by remember { mutableStateOf(folder.panel) }
    var panelFill by remember { mutableStateOf(folder.panelFill) }
    // The Title panel part of the box is showing, in place of Image or Color and pattern.
    var panelOpen by remember { mutableStateOf(false) }
    // The color rows are setting the panel's fill.
    var forFill by remember { mutableStateOf(false) }
    // Where the name and its title panel sit: the name's middle as a part of the cover's height,
    // set with the slider on the cover's left (item 25). 0.5 is the middle.
    var nameY by remember { mutableFloatStateOf(folder.nameY ?: 0.5f) }

    val wPx = with(density) { FOLDER_W_DP.dp.toPx() }
    val hPx = with(density) { FOLDER_H_DP.dp.toPx() }

    /** The scale at which the shown picture just covers the folder's shape, and its top left kept so it does. */
    fun baseScale(b: Bitmap) = max(wPx / b.width, hPx / b.height)
    fun clamp(b: Bitmap, o: Offset, z: Float): Offset {
        val s = baseScale(b) * z
        return Offset(
            o.x.coerceIn(min(wPx - b.width * s, 0f), 0f),
            o.y.coerceIn(min(hPx - b.height * s, 0f), 0f),
        )
    }

    val choose = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val p = com.atlvscw.slivernotes.note.Pictures.prepare(context, uri)
            val b = p?.let { decode(it, 1024) }
            if (p == null || b == null) {
                Toast.makeText(context, "This picture could not be opened.", Toast.LENGTH_LONG).show()
                return@launch
            }
            picked = p
            shown = b
            zoom = 1f
            val s = baseScale(b)
            offset = clamp(b, Offset((wPx - b.width * s) / 2f, (hPx - b.height * s) / 2f), 1f)
        }
    }

    fun apply() {
        if (saving) return
        val chosen = kind
        val p = picked
        val b = shown
        if (chosen == CoverKind.Image && (p == null || b == null) && oldPicture == null) {
            Toast.makeText(context, "Choose an image first.", Toast.LENGTH_SHORT).show()
            return
        }
        val crop = if (chosen == CoverKind.Image && p != null && b != null) {
            val s = baseScale(b) * zoom
            JSONArray(
                listOf(
                    -offset.x / (b.width * s),
                    -offset.y / (b.height * s),
                    wPx / (b.width * s),
                    hPx / (b.height * s),
                ).map { (it.coerceIn(0f, 1f) * 10000f).roundToInt() / 10000.0 },
            )
        } else {
            null
        }
        saving = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val picture = if (crop != null && p != null) {
                        squarePicture(p, crop, FOLDER_W_PX, FOLDER_H_PX) ?: throw java.io.IOException("No cover picture")
                    } else {
                        null
                    }
                    FolderSettings.writeCover(
                        context, tree, folder.docId, color, folder.starred,
                        kind = if (chosen == CoverKind.Image) "image" else "color",
                        pattern = pattern,
                        picture = picture,
                        nameColor = nameColor,
                        panel = panel,
                        panelFill = if (TitleFrames.find(panel) != null) panelFill else null,
                        nameY = if (nameY == 0.5f) null else nameY,
                    )
                    true
                } catch (e: Exception) {
                    android.util.Log.w("SliverNotes", "The folder cover could not be saved", e)
                    false
                }
            }
            saving = false
            if (ok) onApplied() else Toast.makeText(context, "The cover could not be saved.", Toast.LENGTH_LONG).show()
        }
    }

    BackHandler(enabled = !wheel) { onClose() }

    val shape = RoundedCornerShape(16.dp)
    TapOff(onClose) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(16.dp)
                .widthIn(max = 500.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(c.screen)
                .border(2.dp, c.boxLine, shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(22.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cover", color = c.boxTitle, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Icon(
                    SliverIcons.Close, contentDescription = "Close", tint = c.menuWords,
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose).padding(9.dp),
                )
            }
            Row(modifier = Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CoverTab("Image", kind == CoverKind.Image && !panelOpen, c) {
                    kind = CoverKind.Image
                    panelOpen = false
                    forFill = false
                    // Over a picture the color rows set the name. They go on setting it back in
                    // Color and pattern, so the name's color does not seem to go away there
                    // (the designer: "It shouldn't disappear"); Cover color is one tap beside it.
                    forName = true
                }
                CoverTab("Color and pattern", kind == CoverKind.Color && !panelOpen, c) {
                    kind = CoverKind.Color
                    panelOpen = false
                    forFill = false
                }
                // The title panel around the name (the designer), for either kind of cover.
                CoverTab("Title panel", panelOpen, c) { panelOpen = true }
            }
            // The preview: the folder as it will look, in the middle, with the pattern list
            // in the space on its right, as in the notes' box.
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // The slider on the cover's left (item 25): slide it to move the name and its
                // title panel up or down. It catches a little at the middle, so centering is easy.
                Box(modifier = Modifier.weight(1f).padding(end = 10.dp), contentAlignment = Alignment.CenterEnd) {
                    NameSlider(nameY, c) { nameY = it }
                }
                val tile = RoundedCornerShape(8.dp)
                val ownNameColor = nameColor
                val nameWords = when {
                    ownNameColor != null -> Color(ownNameColor)
                    kind == CoverKind.Image -> Color.White
                    pattern != "plain" -> if (CoverPatterns.darkText(pattern)) CoverPatterns.BandWords else Color.White
                    else -> folderWordColor(color)
                }
                Box(
                    modifier = Modifier
                        .size(FOLDER_W_DP.dp, FOLDER_H_DP.dp)
                        .border(2.dp, Color.White, tile)
                        .clip(tile),
                ) {
                    when (kind) {
                        CoverKind.Color -> Canvas(modifier = Modifier.fillMaxSize()) {
                            with(CoverPatterns) { drawCoverPattern(pattern, Color(color)) }
                        }
                        else -> {
                            val b = shown
                            if (b != null) {
                                Canvas(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(b) {
                                            detectTransformGestures { centroid, pan, change, _ ->
                                                val z = (zoom * change).coerceIn(1f, 8f)
                                                val k = z / zoom
                                                val moved = Offset(
                                                    centroid.x - (centroid.x - offset.x) * k + pan.x,
                                                    centroid.y - (centroid.y - offset.y) * k + pan.y,
                                                )
                                                zoom = z
                                                offset = clamp(b, moved, z)
                                            }
                                        },
                                ) {
                                    drawIntoCanvasCompat(b, offset, baseScale(b) * zoom)
                                }
                            } else if (oldPicture != null) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val k = max(size.width / oldPicture.width, size.height / oldPicture.height)
                                    drawIntoCanvasCompat(
                                        oldPicture,
                                        Offset((size.width - oldPicture.width * k) / 2f, (size.height - oldPicture.height * k) / 2f),
                                        k,
                                    )
                                }
                            } else {
                                Box(Modifier.fillMaxSize().background(c.seam))
                            }
                        }
                    }
                    // The folder's name, in the middle as on its tile, with its title panel: a
                    // frame in the name's color, nothing, or the soft dark band (also what a
                    // picture cover has when no panel was ever picked).
                    val frame = TitleFrames.find(panel)
                    val soft = panel == TitleFrames.SOFT || (panel == null && kind == CoverKind.Image)
                    val fillNow = if (frame != null) panelFill?.let { Color(it or 0xFF000000.toInt()) } else null
                    val shownWords = if (fillNow != null && hardToSee(nameWords.copy(alpha = 1f), fillNow)) {
                        if (fillNow.luminance() > 0.35f) Color(0xFF2A2B31) else Color.White
                    } else {
                        nameWords
                    }
                    var lines by remember(panel) { androidx.compose.runtime.mutableIntStateOf(1) }
                    // The name in the folder's own font and sized as on its tile, so the
                    // preview and the home screen agree (the designer: "it squishes it").
                    val previewFont = rememberSavedNameFont(folder.nameFont)
                    val previewSize = if (frame != null) framedNameSize(folder.name, previewFont, 17f, FOLDER_W_DP.dp * frame.nameWidth) else 17f
                    val shift = with(density) { (nameY - 0.5f) * FOLDER_H_DP.dp.toPx() }
                    if (frame != null) {
                        Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { translationY = shift }) {
                            with(TitleFrames) { drawTitleFrame(frame, shownWords, fillNow, stretch = frameStretch(lines, previewSize / 17f)) }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .graphicsLayer { translationY = shift }
                            .then(if (frame != null) Modifier.width(FOLDER_W_DP.dp * frame.nameWidth) else Modifier.fillMaxWidth())
                            .background(if (soft) Color.Black.copy(alpha = 0.38f) else Color.Transparent)
                            .padding(horizontal = if (frame != null) 0.dp else 13.dp, vertical = 5.dp),
                    ) {
                        Text(
                            folder.name,
                            color = shownWords,
                            fontSize = previewSize.sp,
                            fontFamily = previewFont,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (previewSize * 1.235f).sp,
                            maxLines = 3,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            onTextLayout = { lines = it.lineCount },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                    if (kind == CoverKind.Color && !panelOpen) PatternList(pattern, c) { pattern = it }
                }
            }
            if (panelOpen) {
                // The title panels to pick from: None, the soft band, then the frames, four in a row.
                // Four rows show; the rest scroll, so the box keeps its size.
                val choices = listOf(TitleFrames.NONE to "None", TitleFrames.SOFT to "Soft band") + TitleFrames.ALL.map { it.id to it.name }
                val pickedNow = panel ?: if (kind == CoverKind.Image) TitleFrames.SOFT else TitleFrames.NONE
                Column(
                    modifier = Modifier
                        .padding(top = 14.dp)
                        .heightIn(max = (52 * 4 + 8 * 3).dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (row in choices.chunked(4)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((id, name) in row) {
                                val cell = RoundedCornerShape(8.dp)
                                val f = TitleFrames.find(id)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp)
                                        .clip(cell)
                                        .border(if (id == pickedNow) 2.dp else 1.dp, if (id == pickedNow) c.boxLine else c.rowLine, cell)
                                        .clickable {
                                            panel = id
                                            if (TitleFrames.find(id) == null) forFill = false
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (f != null) {
                                        Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
                                            with(TitleFrames) { drawTitleFrame(f, c.menuWords, null) }
                                        }
                                    } else {
                                        Text(name, color = c.menuWords, fontSize = 13.sp)
                                    }
                                }
                            }
                            // An unfinished last row keeps its cells the same width.
                            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            if (kind == CoverKind.Image && !panelOpen) {
                Text(
                    "Pinch to zoom, drag to position",
                    color = c.sub,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Box(modifier = Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                    val ring = RoundedCornerShape(18.dp)
                    Box(
                        modifier = Modifier
                            .clip(ring)
                            .border(2.dp, SliverColors.SliverPurple, ring)
                            .clickable {
                                choose.launch(
                                    android.content.Intent(android.content.Intent.ACTION_PICK)
                                        .setDataAndType(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*"),
                                )
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("Choose image", color = c.menuWords, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            // The folder colors' own rows (Favorites, Recent and the wheel), as in the Folder
            // color box, so no color is lost. They set the cover's color or, with Name color
            // picked, the color of the name and the folder symbol; Automatic gives the name
            // back to the app's own choice. Over a picture only the name has a color.
            // In the Title panel part they set the name's color or, with Fill, the color a
            // frame is filled in with; No fill takes the fill away (line work only).
            val canFill = panelOpen && TitleFrames.find(panel) != null
            val settingFill = canFill && forFill
            val settingName = !settingFill && (forName || kind == CoverKind.Image || panelOpen)
            Row(modifier = Modifier.padding(top = 16.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind == CoverKind.Color && !panelOpen) CoverTab("Cover color", !settingName, c) { forName = false }
                CoverTab("Name color", settingName, c) {
                    forName = true
                    forFill = false
                }
                if (settingName) CoverTab("Automatic", nameColor == null, c) { nameColor = null }
                if (canFill) {
                    CoverTab("Fill", settingFill, c) {
                        forFill = true
                        if (panelFill == null) panelFill = TitleFrames.CREAM
                    }
                    if (panelFill != null) {
                        CoverTab("No fill", false, c) {
                            panelFill = null
                            forFill = false
                        }
                    }
                }
            }
            FolderColorRows(
                picked = if (settingFill) panelFill else if (settingName) nameColor else color,
                c = c,
                onPick = { if (settingFill) panelFill = it else if (settingName) nameColor = it else color = it },
                onWheel = { wheel = true },
            )
            Spacer(Modifier.height(16.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                Pill(if (saving) "Saving" else "Apply", c, Modifier.width(110.dp), action = true) { apply() }
            }
        }
    }
    if (wheel) {
        ColorPicker(
            setName = ColorStore.PEN,
            old = when {
                panelOpen && forFill && TitleFrames.find(panel) != null -> panelFill ?: TitleFrames.CREAM
                forName || kind == CoverKind.Image || panelOpen -> nameColor ?: Color.White.toArgb()
                else -> color
            },
            onEyedropper = null,
            onDone = {
                ColorStore.use(context, ColorStore.PEN, it)
                when {
                    panelOpen && forFill && TitleFrames.find(panel) != null -> panelFill = it
                    forName || kind == CoverKind.Image || panelOpen -> nameColor = it
                    else -> color = it
                }
                wheel = false
            },
            onCancel = { wheel = false },
        )
    }
}

@Composable
private fun CoverTab(label: String, on: Boolean, c: HomeColors, onTap: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .border(2.dp, if (on) SliverColors.SliverPurple else Color.Transparent, shape)
            .clickable(onClick = onTap)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, color = c.menuWords, fontSize = 13.sp)
    }
}

/** Draws [b] with its top left at [o], scaled by [s]. */
private fun DrawScope.drawIntoCanvasCompat(b: Bitmap, o: Offset, s: Float) {
    drawContext.canvas.nativeCanvas.drawBitmap(
        b, null,
        android.graphics.RectF(o.x, o.y, o.x + b.width * s, o.y + b.height * s),
        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
    )
}

/** The Cover box's own copy of the eyedropper symbol (QuickColorBar), in the box's word color. */
internal fun DrawScope.drawDropper(color: Color) {
    val u = size.width / 22f
    val tube = Path().apply {
        moveTo(12.2f * u, 7.6f * u)
        lineTo(4.4f * u, 15.4f * u)
        lineTo(3.4f * u, 18.6f * u)
        lineTo(6.6f * u, 17.6f * u)
        lineTo(14.4f * u, 9.8f * u)
    }
    drawPath(tube, color, style = Stroke(1.6f * u, cap = StrokeCap.Round))
    drawLine(color, Offset(10.8f * u, 6.2f * u), Offset(15.8f * u, 11.2f * u), 2f * u, cap = StrokeCap.Round)
    drawLine(color, Offset(15.2f * u, 6.8f * u), Offset(17.6f * u, 4.4f * u), 4.4f * u, cap = StrokeCap.Round)
}

/** The picture read at most [longSide] pixels on its long side, turned by its EXIF. */
private suspend fun decode(p: PreparedPicture, longSide: Int): Bitmap? = withContext(Dispatchers.IO) {
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(p.file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val f = min(1f, longSide.toFloat() / max(w, h))
            if (f < 1f) decoder.setTargetSize(max(1, (w * f).roundToInt()), max(1, (h * f).roundToInt()))
        }
    } catch (e: Exception) {
        android.util.Log.w("SliverNotes", "A cover picture could not be read", e)
        null
    }
}

/**
 * The tile's square picture: the crop ([x, y, w, h] as fractions of the picture) read sharp and
 * made 448 x 448, as WebP with nothing hidden in it (item 63 keeps exports clean; this one never
 * leaves the note, but there is no reason to carry anything).
 */
private suspend fun squarePicture(p: PreparedPicture, crop: JSONArray, outW: Int = SQUARE_PX, outH: Int = SQUARE_PX): ByteArray? {
    val full = decode(p, 2048) ?: return null
    return try {
        val x = (crop.getDouble(0) * full.width).roundToInt().coerceIn(0, full.width - 1)
        val y = (crop.getDouble(1) * full.height).roundToInt().coerceIn(0, full.height - 1)
        val w = (crop.getDouble(2) * full.width).roundToInt().coerceIn(1, full.width - x)
        val h = (crop.getDouble(3) * full.height).roundToInt().coerceIn(1, full.height - y)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).drawBitmap(
            full,
            android.graphics.Rect(x, y, x + w, y + h),
            android.graphics.Rect(0, 0, outW, outH),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
        )
        val bytes = java.io.ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, bytes)
        out.recycle()
        bytes.toByteArray()
    } finally {
        full.recycle()
    }
}

/** The typing bar (item 43): no line, a little darker than the screen, one line of 40 characters. */
@Composable
private fun TypingBar(text: String, c: HomeColors, onText: (String) -> Unit) {
    BasicTextField(
        value = text,
        onValueChange = { onText(it.replace("\n", "").take(40)) },
        singleLine = true,
        textStyle = TextStyle(color = c.menuWords, fontSize = 16.sp),
        cursorBrush = SolidColor(c.menuWords),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (c.dark) Color(0xFF1E1F24) else Color(0xFF979AAC))
            .padding(horizontal = 12.dp),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.fillMaxSize()) {
                if (text.isEmpty()) Text("One line of text", color = c.sub, fontSize = 16.sp)
                inner()
            }
        },
    )
}

/**
 * The pattern list beside the preview (the designer): one word per pattern, scrolling, 200 dp
 * tall on the typing bar's color; the picked one in the tabs' 2 dp Sliver purple ring.
 */
@Composable
private fun PatternList(picked: String, c: HomeColors, onPick: (String) -> Unit) {
    androidx.compose.foundation.lazy.LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .height(PREVIEW_DP.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (c.dark) Color(0xFF1E1F24) else Color(0xFF979AAC))
            .padding(vertical = 4.dp),
    ) {
        items(CoverPatterns.all.size) { i ->
            val (id, word) = CoverPatterns.all[i]
            val shape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .fillMaxWidth()
                    .clip(shape)
                    .border(2.dp, if (id == picked) SliverColors.SliverPurple else Color.Transparent, shape)
                    .clickable { onPick(id) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(word, color = c.menuWords, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

/** How far up and down the slider moves the name: its middle from this part of the cover's height to one minus it. */
private const val NAME_Y_EDGE = 0.2f

/**
 * The slider on the folder cover's left (item 25): a thin line as tall as the cover with a small
 * round knob. Dragging or tapping it moves the name and its title panel up or down. Near the
 * middle it catches, so the name centers easily. Plain line and knob, no fill (rule: no buttons).
 */
@Composable
private fun NameSlider(value: Float, c: HomeColors, onChange: (Float) -> Unit) {
    val density = LocalDensity.current
    val knobPx = with(density) { 14.dp.toPx() }
    fun pick(y: Float, h: Float): Float {
        val part = ((y - knobPx / 2f) / (h - knobPx)).coerceIn(0f, 1f)
        val v = NAME_Y_EDGE + part * (1f - 2f * NAME_Y_EDGE)
        // The soft catch at the middle.
        return if (kotlin.math.abs(v - 0.5f) < 0.03f) 0.5f else v
    }
    Canvas(
        modifier = Modifier
            .size(28.dp, FOLDER_H_DP.dp)
            .pointerInput(Unit) { detectTapGestures { onChange(pick(it.y, size.height.toFloat())) } }
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, _ -> onChange(pick(change.position.y, size.height.toFloat())) }
            },
    ) {
        val x = size.width / 2f
        val top = knobPx / 2f
        val bottom = size.height - knobPx / 2f
        drawLine(c.menuWords.copy(alpha = 0.45f), Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
        // A short mark at the middle.
        val mid = (top + bottom) / 2f
        drawLine(c.menuWords.copy(alpha = 0.7f), Offset(x - 6.dp.toPx(), mid), Offset(x + 6.dp.toPx(), mid), strokeWidth = 1.5.dp.toPx())
        val part = (value - NAME_Y_EDGE) / (1f - 2f * NAME_Y_EDGE)
        drawCircle(c.menuWords, radius = knobPx / 2f, center = Offset(x, top + part.coerceIn(0f, 1f) * (bottom - top)))
    }
}
