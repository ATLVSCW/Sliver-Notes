package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The note's Insert menu (item 90, sheet 19, prototype .insmenu): a dark box only as tall as its
 * rows, 225 dp wide, at the top right under the top bar; rows 44 dp with a 22 dp icon, 12 dp gap
 * and 16 dp sides, words #EDEDF3 on #2C2D36. A tap off it or Back closes it. Image, PDF and Paste
 * (pictures) work; the other rows are in place and only close the menu.
 */
@Composable
fun InsertMenu(
    onImage: () -> Unit,
    onPdf: () -> Unit,
    onPaste: () -> Unit,
    onClose: () -> Unit,
    onSticky: () -> Unit = onClose,
    onVoice: () -> Unit = onClose,
    onAudio: () -> Unit = onClose,
) {
    TapOff(onClose) {
        Column(
            modifier = Modifier
                .align(sided(Alignment.TopEnd))
                .sidedPadding(top = 60.dp, end = 12.dp)
                .width(225.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MenuFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(vertical = 6.dp),
        ) {
            MenuRow(InsertIcons.Image, "Image", onImage)
            MenuRow(InsertIcons.Pdf, "PDF", onPdf)
            MenuRow(InsertIcons.Sticky, "Sticky note", onSticky)
            MenuRow(InsertIcons.Voice, "Voice recording", onVoice)
            MenuRow(InsertIcons.Audio, "Audio file", onAudio)
            MenuRow(InsertIcons.Paste, "Paste", onPaste)
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, onTap: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(onClick = onTap)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MenuWords, modifier = Modifier.size(22.dp))
        Text(label, color = MenuWords, fontSize = 16.sp)
    }
}

/**
 * The box shown while PDF pages are added (item 58): the dark panel, what is happening, how far
 * along, and Cancel. The screen takes no other touches meanwhile.
 */
@Composable
fun AddingPdfBox(progress: String, onCancel: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(260.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MenuFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Text("Adding PDF", color = MenuWords, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(progress, color = MenuSub, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF43444F))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text("Cancel", color = MenuWords, fontSize = 15.sp)
            }
        }
    }
}

private val MenuFill = Color(0xFF2C2D36)
private val MenuWords = Color(0xFFEDEDF3)
private val MenuSub = Color(0xFFA9AABB)

/**
 * The Insert menu's icons, as the prototype shows them: open source Material Design Icons
 * (Apache License 2.0), from their path data.
 */
private object InsertIcons {
    private fun icon(name: String, data: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(pathData = addPathNodes(data), fill = SolidColor(Color.Black))
        }.build()

    val Image = icon(
        "image-outline",
        "M19 19H5V5h14m0-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2m-5.04 9.29-2.75 3.54-1.96-2.36L6.5 17h11z",
    )
    val Pdf = icon(
        "file-pdf-box",
        "M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2m-9.5 8.5c0 .8-.7 1.5-1.5 1.5H7v2H5.5V9H8c.8 0 1.5.7 1.5 1.5zm5 2c0 .8-.7 1.5-1.5 1.5h-2.5V9H13c.8 0 1.5.7 1.5 1.5zm4-3H17v1h1.5V13H17v2h-1.5V9h3zm-6.5 0h1v3h-1zm-5 0h1v1H7z",
    )
    val Sticky = icon(
        "sticker-text-outline",
        "M18.5 2h-13C3.6 2 2 3.6 2 5.5v13C2 20.4 3.6 22 5.5 22H16l6-6V5.5C22 3.6 20.4 2 18.5 2m1.6 13h-1.5c-1.9 0-3.5 1.6-3.5 3.5V20H5.8c-1 0-1.8-.8-1.8-1.8V5.8C4 4.8 4.8 4 5.8 4h12.5c1 0 1.8.8 1.8 1.8zM7 7h10v2H7zm0 4h10v2H7zm0 4h6v2H7z",
    )
    val Voice = icon(
        "microphone-outline",
        "M17.3 11c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.49 6-3.31 6-6.72m-8.2-6.1c0-.66.54-1.2 1.2-1.2s1.2.54 1.2 1.2l-.01 6.2c0 .66-.53 1.2-1.19 1.2s-1.2-.54-1.2-1.2M12 14a3 3 0 0 0 3-3V5a3 3 0 0 0-3-3 3 3 0 0 0-3 3v6a3 3 0 0 0 3 3",
    )
    val Audio = icon("music-note-outline", "M12 3v10.55A4 4 0 1 0 14 17V7h4V3m-8 16a2 2 0 1 1 2-2 2 2 0 0 1-2 2")
    val Paste = icon(
        "content-paste",
        "M19 20H5V4h2v3h10V4h2m-7-2a1 1 0 0 1 1 1 1 1 0 0 1-1 1 1 1 0 0 1-1-1 1 1 0 0 1 1-1m7 0h-4.18C14.4.84 13.3 0 12 0S9.6.84 9.18 2H5a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2",
    )
}
