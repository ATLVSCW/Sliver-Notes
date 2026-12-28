package com.atlvscw.slivernotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val BoxFill = Color(0xFF2C2D36)
private val BoxWords = Color(0xFFEDEDF3)
private val BoxSub = Color(0xFFA9AABB)
private val BoxDim = Color(0xFF8D8E99)
private val BoxButton = Color(0xFF43444F)

/**
 * Where a box inside a note opens (the designer): right beside what opened it, and never over
 * it. From the page selection bar, just above the bar. From the More menu, beside the menu on
 * its left, with the menu still open behind it. From a page's own menu in the page panel, to
 * the right of the panel at that page's height ([BesidePanel.y], pixels from the screen's top).
 */
sealed class BoxSpot {
    object AboveBar : BoxSpot()
    object BesideMore : BoxSpot()

    /** Beside the More menu, level with its row number [row] (0 is the first): right beside what opened it. */
    class BesideMoreRow(val row: Int) : BoxSpot()
    class BesidePanel(val y: Int) : BoxSpot()
}

/** Puts a box at [spot]. On a screen too [narrow] to fit it beside a menu it goes in the middle. */
private fun BoxScope.at(spot: BoxSpot, narrow: Boolean): Modifier = when {
    spot is BoxSpot.AboveBar ->
        // As the Bake question: over the bar's left end, 88 dp up from the bottom.
        Modifier.align(Alignment.BottomStart).padding(start = 8.dp, end = 8.dp, bottom = 88.dp)
    narrow -> Modifier.align(Alignment.Center).padding(16.dp)
    spot is BoxSpot.BesideMore ->
        // The More menu is 225 dp wide, 12 dp from the right edge and 60 dp down.
        Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 60.dp, start = 8.dp, end = 245.dp)
    spot is BoxSpot.BesideMoreRow ->
        // The menu's rows are 44 dp tall and start 6 dp under its top; the box's top sits a
        // little above the row's, so its title is level with the row's words.
        Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 60.dp + 6.dp + 44.dp * spot.row - 8.dp, start = 8.dp, end = 245.dp)
    spot is BoxSpot.BesidePanel ->
        // The page panel is 120 dp wide. Kept on the screen when the page is near the bottom.
        Modifier.align(sided(Alignment.TopStart)).sidedPadding(start = 128.dp, end = 8.dp).layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val edge = 8.dp.roundToPx()
            val y = spot.y.coerceAtMost(constraints.maxHeight - placeable.height - edge).coerceAtLeast(edge)
            layout(placeable.width, constraints.maxHeight) { placeable.place(0, y) }
        }
    else -> Modifier.align(Alignment.Center).padding(16.dp)
}

/**
 * The note's More menu (item 84, sheet 22, prototype .moremenu): 225 x 452 dp at the top right
 * under the top bar, rows 44 dp, in this order: Save as, Print, Share, Favorite ("Remove
 * favorite" while the note is starred, as the prototype), Note style, Scroll direction, Add note
 * to (the home symbol after the words), Lock note right under it ("Note lock options" on a
 * [locked] note, item 735), one empty row space, Delete. A tap off it or Back closes it.
 */
@Composable
fun MoreMenu(
    starred: Boolean,
    onSaveAs: () -> Unit,
    onPrint: () -> Unit,
    onShare: () -> Unit,
    onFavorite: () -> Unit,
    onAddNoteTo: () -> Unit,
    onNoteStyle: () -> Unit,
    onDelete: () -> Unit,
    /** Opens the Scroll direction box (item 93). */
    onScrollDirection: () -> Unit = {},
    /** True for a locked note: the lock row then says "Note lock options". */
    locked: Boolean = false,
    /** The lock row: opens the Lock note box, or on a locked note its small menu. */
    onLock: () -> Unit = {},
    onClose: () -> Unit,
) {
    TapOff(onClose) {
        Column(
            modifier = Modifier
                .align(sided(Alignment.TopEnd))
                .sidedPadding(top = 60.dp, end = 12.dp)
                .width(225.dp)
                .height(452.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(BoxFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(vertical = 6.dp),
        ) {
            MoreRow(SliverIcons.SaveAs, "Save as", onSaveAs)
            MoreRow(SliverIcons.Print, "Print", onPrint)
            MoreRow(SliverIcons.Share, "Share", onShare)
            MoreRow(SliverIcons.StarOutline, if (starred) "Remove favorite" else "Favorite", onFavorite)
            MoreRow(SliverIcons.Palette, "Note style", onNoteStyle)
            MoreRow(SliverIcons.Sort, "Scroll direction", onScrollDirection)
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp).clickable(onClick = onAddNoteTo).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Add note to", color = BoxWords, fontSize = 16.sp)
                Icon(SliverIcons.Home, contentDescription = null, tint = BoxWords, modifier = Modifier.size(22.dp))
            }
            MoreRow(NoteIcons.PageLock, if (locked) "Note lock options" else "Lock note", onLock)
            Spacer(Modifier.height(44.dp))
            MoreRow(SliverIcons.Trash, "Delete", onDelete)
        }
    }
}

@Composable
private fun MoreRow(icon: ImageVector, label: String, onTap: () -> Unit, dim: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(enabled = !dim, onClick = onTap)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (dim) BoxDim else BoxWords, modifier = Modifier.size(22.dp))
        Text(label, color = if (dim) BoxDim else BoxWords, fontSize = 16.sp)
    }
}

/**
 * The Save as box and the Share box (items 60, 64, 65; sheets 05, 22; prototype dialog "fmt"):
 * the title, then the rows PDF file, Picture, for Save as .docx, Text file and, for Save as,
 * Markdown file, then Cancel. From the page selection bar, Share has only PDF file and Picture. A tap off the box or Back closes it. It opens at [spot], beside what opened it.
 */
@Composable
fun FormatBox(
    share: Boolean,
    pages: Boolean,
    spot: BoxSpot,
    onPdf: () -> Unit,
    onPicture: () -> Unit,
    onDocx: () -> Unit,
    onText: () -> Unit,
    onMarkdown: () -> Unit,
    onClose: () -> Unit,
) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onClose) {
        Column(
            modifier = at(spot, narrow)
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(BoxFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(20.dp),
        ) {
            Text(if (share) "Share" else "Save as", color = BoxWords, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            MoreRow(SliverIcons.SaveAs, "PDF file", onPdf)
            MoreRow(SliverIcons.Cover, "Picture", onPicture)
            if (!(share && pages)) {
                if (!share) MoreRow(SliverIcons.Rename, ".docx", onDocx)
                MoreRow(SliverIcons.Rename, "Text file", onText)
                if (!share) MoreRow(SliverIcons.Rename, "Markdown file", onMarkdown)
            }
            Box(
                modifier = Modifier
                    .padding(top = 16.dp)
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(BoxButton)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Text("Cancel", color = BoxWords, fontSize = 15.sp)
            }
        }
    }
}

/**
 * A Yes or No question asked inside a note (the designer: "Delete this page?", "Delete this
 * note?" and "Add note to Home screen?" were in the home screen's colors): the same size as
 * the home screen's question box, in the colors of the Save as and Share box, at [spot],
 * beside what opened it. Dark
 * fill, no line around it, light words, and two filled pills, Yes on the left and No on the
 * right. A tap off the box is No.
 */
@Composable
fun NoteAskBox(title: String, spot: BoxSpot, onYes: () -> Unit, onNo: () -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onNo) {
        Column(
            modifier = at(spot, narrow)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(BoxFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(24.dp),
        ) {
            Text(title, color = BoxWords, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                NoteAskPill("Yes", Modifier.weight(1f), onYes)
                NoteAskPill("No", Modifier.weight(1f), onNo)
            }
        }
    }
}

/**
 * "Delete this note?" and "Add note to Home screen?" (the designer): the Bake question's small dark box (its own copy of
 * PageBakeAsk's look, a little bigger), beside the More menu, bottom edges level, not up at the top.
 * The other questions keep [NoteAskBox].
 */
@Composable
fun NoteMenuAsk(title: String, onYes: () -> Unit, onNo: () -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onNo) {
        androidx.activity.compose.BackHandler { onNo() }
        // Its own copy of the Bake box's look, a little bigger (the designer: "a wee bit bigger").
        Column(
            modifier = (
                if (narrow) Modifier.align(Alignment.Center).padding(16.dp)
                // Beside the More menu, its bottom edge level with the menu's bottom edge
                // (the designer): the menu is 60 dp down and 452 dp tall.
                else Modifier.align(sided(Alignment.TopEnd)).sidedPadding(start = 8.dp, end = 245.dp).layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val y = ((60 + 452).dp.roundToPx() - placeable.height).coerceAtLeast(0)
                    layout(placeable.width, constraints.maxHeight) { placeable.place(0, y) }
                }
                )
                .pointerInput(Unit) { detectTapGestures { } }
                .width(320.dp)
                .shadow(4.dp, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF2C2D36))
                .border(1.dp, Color(0xFF3A3B43), RoundedCornerShape(12.dp))
                .padding(16.dp),
        ) {
            Text(title, color = Color(0xFFEDEDF3), fontSize = 16.sp)
            Row(modifier = Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((label, action) in listOf("Yes" to onYes, "No" to onNo)) {
                    Box(
                        modifier = Modifier
                            .size(84.dp, 42.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF43444F))
                            .clickable(
                                interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = action,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = Color(0xFFEDEDF3), fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

/** One filled pill of [NoteAskBox], in the Cancel button's gray. */
@Composable
private fun NoteAskPill(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(BoxButton)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = BoxWords, fontSize = 16.sp)
    }
}

/**
 * The box shown while a PDF is being saved (item 62): what is happening, how far along ("Saving
 * page 312 of 900"), and Cancel. The screen takes no other touches meanwhile.
 */
@Composable
fun SavingBox(title: String, progress: String, onCancel: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(260.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(BoxFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Text(title, color = BoxWords, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(progress, color = BoxSub, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(BoxButton)
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text("Cancel", color = BoxWords, fontSize = 15.sp)
            }
        }
    }
}

/**
 * The Scroll direction box (item 93; sheet 23; Scroll_Direction_Mock_1): beside the More menu on
 * its left, level with the Scroll direction row, with the menu still open behind it (the designer),
 * and only as wide as it needs. Vertical or Horizontal; a tap switches the note at once and is saved
 * with it. The X, a tap off it or Back closes it.
 */
@Composable
fun ScrollDirectionBox(horizontal: Boolean, onPick: (Boolean) -> Unit, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler { onClose() }
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onClose) {
        Column(
            // Scroll direction is the menu's sixth row (the designer: "beside its actual trigger").
            modifier = at(BoxSpot.BesideMoreRow(5), narrow)
                .clip(RoundedCornerShape(16.dp))
                .background(BoxFill)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Scroll direction", color = BoxWords, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(24.dp))
                Box(
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(18.dp)).clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(SliverIcons.Close, contentDescription = "Close", tint = BoxWords, modifier = Modifier.size(22.dp))
                }
            }
            Text("Direction", color = BoxSub, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            Row(modifier = Modifier.padding(top = 8.dp, end = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, value) in listOf("Vertical" to false, "Horizontal" to true)) {
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(RoundedCornerShape(17.dp))
                            .background(if (horizontal == value) BoxButton else Color.Transparent)
                            .clickable { onPick(value) }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(label, color = BoxWords, fontSize = 13.sp) }
                }
            }
        }
    }
}
