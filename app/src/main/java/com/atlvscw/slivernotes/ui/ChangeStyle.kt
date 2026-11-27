package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Pens
import com.atlvscw.slivernotes.storage.ColorStore
import kotlin.math.roundToInt

private val StyleFill = Color(0xFF2C2D36)
private val StyleWords = Color(0xFFEDEDF3)

/**
 * The lasso's Change style panel (item 35; the designer: the same panel as Width and color,
 * titled "Change style"): the Width slider (1 to 100, each pen's own range), a line showing the
 * width and color, then the quick color bar with the eyedropper and the color wheel. It sits
 * beside the selection ([box], window pixels), on the right when it fits, else on the left, else
 * under it. Width and color go on the selected Fountain, Ballpoint, Calligraphy, Highlighter and
 * Marker strokes live; closes with its X, Back, or a touch off the selection. Its own copy of the
 * Width and color panel's layout, so a change to one never changes the other.
 */
@Composable
fun ChangeStylePanel(
    box: Rect?,
    origin: Offset,
    level: Int,
    color: Int,
    onLevel: (Int) -> Unit,
    onColor: (Int) -> Unit,
    onEyedropper: () -> Unit,
    onWheel: () -> Unit,
    onClose: () -> Unit,
) {
    val ask = remember { QuickColorAsk() }
    BackHandler { onClose() }
    Column(
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val gap = 12.dp.roundToPx()
                val edge = 8.dp.roundToPx()
                val maxX = (constraints.maxWidth - placeable.width - edge).coerceAtLeast(edge)
                val maxY = (constraints.maxHeight - placeable.height - edge).coerceAtLeast(edge)
                var x: Int
                var y: Int
                if (box == null) {
                    x = edge
                    y = 120.dp.roundToPx()
                } else {
                    val l = (box.left - origin.x).roundToInt()
                    val r = (box.right - origin.x).roundToInt()
                    val t = (box.top - origin.y).roundToInt()
                    val b = (box.bottom - origin.y).roundToInt()
                    when {
                        r + gap + placeable.width <= constraints.maxWidth - edge -> {
                            x = r + gap
                            y = t
                        }
                        l - gap - placeable.width >= edge -> {
                            x = l - gap - placeable.width
                            y = t
                        }
                        b + gap + placeable.height <= constraints.maxHeight - edge -> {
                            x = (l + r) / 2 - placeable.width / 2
                            y = b + gap
                        }
                        else -> {
                            x = (l + r) / 2 - placeable.width / 2
                            y = t - gap - placeable.height
                        }
                    }
                }
                x = x.coerceIn(edge, maxX)
                y = y.coerceIn(edge, maxY)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
            .width(344.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(StyleFill)
            .quickColorAskGuard(ask)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Change style", color = StyleWords, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SliverIcons.Close, contentDescription = "Close", tint = StyleWords, modifier = Modifier.size(20.dp))
            }
        }
        Column(modifier = Modifier.padding(end = 8.dp)) {
            PenSliderRow("Width", level, 1, 100, "", { onLevel(it) }) { }
            // The width and color as a Ballpoint line, at the screen's size.
            Canvas(modifier = Modifier.fillMaxWidth().height(24.dp).padding(top = 6.dp)) {
                val w = Pens.widthDp(Pens.BALLPOINT, level).dp.toPx()
                drawLine(Color(color), Offset(w, size.height / 2f), Offset(size.width - w, size.height / 2f), w, cap = StrokeCap.Round)
            }
            QuickColorBar(
                setName = ColorStore.PEN,
                picked = color,
                ask = ask,
                onPick = { c -> onColor(c) },
                onEyedropper = onEyedropper,
                onWheel = onWheel,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}
