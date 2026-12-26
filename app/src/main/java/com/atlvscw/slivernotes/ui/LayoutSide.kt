package com.atlvscw.slivernotes.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Which side the app's panels and buttons sit on (item 58): the drawer's layout switch. [left]
 * is true for the Left layout, the app as it comes, and false for the Right layout. A screen
 * that can sit on either side reads it here; with [left] true it must be exactly as it was.
 */
object LayoutSide {
    var left by mutableStateOf(true)
}

/** [a] on the Left layout; on the Right layout its mirror image, left for right. */
fun sided(a: Alignment): Alignment = if (LayoutSide.left) a else when (a) {
    Alignment.TopStart -> Alignment.TopEnd
    Alignment.CenterStart -> Alignment.CenterEnd
    Alignment.BottomStart -> Alignment.BottomEnd
    Alignment.TopEnd -> Alignment.TopStart
    Alignment.CenterEnd -> Alignment.CenterStart
    Alignment.BottomEnd -> Alignment.BottomStart
    else -> a
}

/** Padding as given on the Left layout; on the Right layout its two sides change places. */
fun Modifier.sidedPadding(start: Dp = 0.dp, top: Dp = 0.dp, end: Dp = 0.dp, bottom: Dp = 0.dp): Modifier =
    if (LayoutSide.left) padding(start = start, top = top, end = end, bottom = bottom)
    else padding(start = end, top = top, end = start, bottom = bottom)

/** Back on the Right layout: the same 48 dp button, its arrow turned around so it points right. */
@Composable
fun BackTurned48(tint: Color, iconSize: Dp = 36.dp, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(SliverIcons.Back, contentDescription = "Back", tint = tint, modifier = Modifier.size(iconSize).graphicsLayer { scaleX = -1f })
    }
}
