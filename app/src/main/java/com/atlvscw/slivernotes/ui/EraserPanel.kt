package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Eraser
import com.atlvscw.slivernotes.storage.AppSettings
import kotlin.math.roundToInt

private val PanelFill = Color(0xFF2C2D36)
private val PanelWords = Color(0xFFEDEDF3)
private val PanelSub = Color(0xFFA9AABB)
private val PanelButton = Color(0xFF43444F)
private val PanelTrack = Color(0xFF5A5C68)

/**
 * The Eraser panel (items 22 to 26; sheet 11), opened by tapping the Eraser again while it is on.
 * No star (item 9). It sits just under the Eraser button, 300 dp wide, #2C2D36 with a 16 dp
 * radius (C.4), and closes with its X, a second tap on the Eraser, Back, or a touch on the page.
 * Every setting is saved as it changes and stays for every note (item 106).
 */
@Composable
fun EraserPanel(
    settings: AppSettings,
    under: Rect,
    origin: Offset,
    onClose: () -> Unit,
    onEraseAll: (allPages: Boolean) -> Unit,
) {
    var mode by remember { mutableIntStateOf(settings.eraserMode) }
    var size by remember { mutableIntStateOf(settings.eraserSize) }
    var highlighterOnly by remember { mutableStateOf(settings.eraseHighlighterOnly) }
    var tapeOnly by remember { mutableStateOf(settings.eraseTapeOnly) }
    var asking by remember { mutableStateOf(false) }
    // Back closes the "Erase all handwriting on" question first, then the panel (item 4).
    BackHandler(enabled = !asking) { onClose() }
    BackHandler(enabled = asking) { asking = false }

    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val edge = 8.dp.roundToPx()
                val wanted = (under.center.x - origin.x).roundToInt() - 96.dp.roundToPx()
                val x = wanted.coerceAtMost(constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                val y = (under.bottom - origin.y).roundToInt() + 10.dp.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(300.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(PanelFill)
                // Touches on the panel stay on the panel.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Eraser", color = PanelWords, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Close, contentDescription = "Close", tint = PanelWords, modifier = Modifier.size(20.dp))
                }
            }
            RadioRow("Stroke eraser", mode == Eraser.STROKE) {
                mode = Eraser.STROKE
                settings.eraserMode = mode
            }
            RadioRow("Area eraser", mode == Eraser.AREA) {
                mode = Eraser.AREA
                settings.eraserMode = mode
            }
            if (mode == Eraser.AREA) {
                Text(
                    "Area eraser size (10 steps)",
                    color = PanelSub,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Row(modifier = Modifier.padding(end = 8.dp), verticalAlignment = Alignment.Bottom) {
                    StepSign(plus = false) {
                        if (size > Eraser.MIN_SIZE) {
                            size--
                            settings.eraserSize = size
                        }
                    }
                    StepSlider(
                        value = size,
                        onChange = { size = it },
                        onDone = { settings.eraserSize = size },
                        modifier = Modifier.weight(1f),
                    )
                    StepSign(plus = true) {
                        if (size < Eraser.MAX_SIZE) {
                            size++
                            settings.eraserSize = size
                        }
                    }
                }
            }
            SwitchRow("Erase highlighter only", highlighterOnly) {
                highlighterOnly = it
                settings.eraseHighlighterOnly = it
            }
            SwitchRow("Erase tape only", tapeOnly) {
                tapeOnly = it
                settings.eraseTapeOnly = it
            }
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, end = 8.dp)
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(PanelButton)
                    .clickable { asking = true },
                contentAlignment = Alignment.Center,
            ) {
                Text("Erase all handwriting", color = PanelWords, fontSize = 15.sp)
            }
        }
        // Erase all handwriting asks first (item 26; sheet 11).
        if (asking) {
            Column(
                modifier = Modifier
                    .padding(start = 40.dp, top = 8.dp)
                    .width(252.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelFill)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    "Erase all handwriting on",
                    color = PanelSub,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                )
                AskRow("All pages", PanelWords) {
                    asking = false
                    onEraseAll(true)
                }
                AskRow("Current page", PanelWords) {
                    asking = false
                    onEraseAll(false)
                }
                AskRow("Cancel", PanelSub) { asking = false }
            }
        }
    }
}

@Composable
private fun RadioRow(label: String, picked: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(40.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .border(2.dp, if (picked) SliverColors.BrightViolet else PanelSub, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (picked) Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(SliverColors.BrightViolet))
        }
        Text(label, color = PanelWords, fontSize = 15.sp, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = PanelWords, fontSize = 15.sp, modifier = Modifier.weight(1f))
        SliverSwitch(checked, onChange)
    }
}

@Composable
private fun AskRow(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().height(40.dp).clickable(onClick = onClick).padding(horizontal = 18.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(label, color = color, fontSize = 15.sp)
    }
}

@Composable
private fun StepSign(plus: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (plus) {
            Icon(SliverIcons.Plus, contentDescription = "Bigger", tint = PanelWords, modifier = Modifier.size(16.dp))
        } else {
            Canvas(modifier = Modifier.size(16.dp)) {
                val y = size.height / 2
                drawLine(PanelWords, Offset(size.width * 0.1f, y), Offset(size.width * 0.9f, y), 2.dp.toPx())
            }
        }
    }
}

/**
 * The size slider, 1 to 10, with the number over its knob. While dragging, the knob follows the
 * finger smoothly and only the number snaps to whole steps, as in the Fonts box.
 */
@Composable
private fun StepSlider(value: Int, onChange: (Int) -> Unit, onDone: () -> Unit, modifier: Modifier) {
    val density = LocalDensity.current
    val knob = with(density) { 11.dp.toPx() }
    val steps = Eraser.MAX_SIZE - Eraser.MIN_SIZE
    var width by remember { mutableIntStateOf(0) }
    fun valueAt(x: Float): Int {
        val span = (width - 2 * knob).coerceAtLeast(1f)
        return (Eraser.MIN_SIZE + ((x - knob) / span * steps).roundToInt()).coerceIn(Eraser.MIN_SIZE, Eraser.MAX_SIZE)
    }
    var dragX by remember { mutableStateOf<Float?>(null) }
    val knobX = dragX?.coerceIn(knob, (width - knob).coerceAtLeast(knob))
        ?: (knob + (width - 2 * knob).coerceAtLeast(0f) * (value - Eraser.MIN_SIZE) / steps)
    Column(modifier = modifier) {
        Spacer(modifier = Modifier.height(4.dp))
        Box(modifier = Modifier.fillMaxWidth().height(16.dp)) {
            Text(
                text = "$value",
                color = PanelWords,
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
            drawLine(PanelTrack, Offset(knob, y), Offset(size.width - knob, y), 3.dp.toPx())
            drawCircle(Color.White, knob, Offset(knobX, y))
            drawCircle(PanelTrack, knob, Offset(knobX, y), style = Stroke(1.dp.toPx()))
        }
    }
}

/**
 * Shown while Erase all handwriting is still working after a moment (item 26): it works one page
 * at a time, so the screen never freezes, and Cancel puts every page back as it was.
 */
@Composable
fun ErasingBox(progress: String, onCancel: () -> Unit) {
    // The whole screen takes touches while it works, so nothing is drawn or erased meanwhile.
    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(260.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PanelFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Text("Erasing handwriting", color = PanelWords, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(progress, color = PanelSub, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(PanelButton)
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text("Cancel", color = PanelWords, fontSize = 15.sp)
            }
        }
    }
}
