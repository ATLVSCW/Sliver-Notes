package com.atlvscw.slivernotes.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.Trash
import com.atlvscw.slivernotes.storage.TrashItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class TrashBox { None, Empty, DeleteForGood }

/**
 * Trash (item 52, sheet 30): one shared Trash, opened from the drawer. Restore, Empty trash bin
 * (Delete these items once items are selected) and the 3-dot button sit in the top bar, grouped
 * on the left with safe gaps. Each tile shows the folder it came from. Notes open read-only.
 */
@Composable
fun TrashScreen(
    tree: Uri,
    dark: Boolean,
    refreshKey: Int,
    onBack: () -> Unit,
    onOpenNote: (docId: String, holderDocId: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = HomeColors(dark)
    var localRefresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf(TrashBox.None) }
    var moreOpen by remember { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable(saver = trashSetSaver()) { mutableStateOf(emptySet<String>()) }

    val items by produceState<List<TrashItem>?>(null, tree, refreshKey, localRefresh) {
        value = withContext(Dispatchers.IO) { Trash.list(context, tree) }
    }

    fun endSelect() {
        selecting = false
        picked = emptySet()
    }

    BackHandler { onBack() }
    BackHandler(enabled = selecting) { endSelect() }
    BackHandler(enabled = moreOpen) { moreOpen = false }
    BackHandler(enabled = box != TrashBox.None) { box = TrashBox.None }

    fun work(failMessage: String, block: () -> Unit) {
        if (busy) return
        busy = true
        box = TrashBox.None
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    block()
                    true
                } catch (_: Exception) {
                    false
                }
            }
            busy = false
            endSelect()
            localRefresh++
            if (!ok) Toast.makeText(context, failMessage, Toast.LENGTH_LONG).show()
        }
    }

    val pickedItems = items?.filter { it.holderDocId in picked }.orEmpty()

    // Where the 3-dot button is, so its menu opens right under it.
    var screenAt by remember { mutableStateOf(Offset.Zero) }
    var dotsAt by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.screen)
            .safeDrawingPadding()
            .onGloballyPositioned { screenAt = it.positionInRoot() },
    ) {
        val leftSide = LayoutSide.left
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                // The Right layout (item 58): the row is its mirror image, from the right end.
                horizontalArrangement = if (leftSide) Arrangement.Start else Arrangement.End,
            ) {
                val lead: @Composable () -> Unit = {
                if (selecting) {
                    CancelX(onClick = { endSelect() })
                    Text(
                        text = "${picked.size} selected",
                        color = c.ink,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                } else {
                    IconButton48(SliverIcons.Back, "Back", c.ink, iconSize = 36.dp, onClick = onBack)
                    Text(text = "Trash", color = c.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                }
                // The same on the Right layout: the words, then the X or Back with its arrow turned.
                val leadRight: @Composable () -> Unit = {
                    if (selecting) {
                        Text(
                            text = "${picked.size} selected",
                            color = c.ink,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        CancelX(onClick = { endSelect() })
                    } else {
                        Text(text = "Trash", color = c.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        BackTurned48(c.ink, onClick = onBack)
                    }
                }
                val restore: @Composable () -> Unit = {
                TrashButton(SliverIcons.Restore, "Restore", c) {
                    // Restore with nothing picked starts selecting, so items can be tapped (item 52).
                    if (pickedItems.isEmpty()) {
                        selecting = true
                    } else {
                        val chosen = pickedItems
                        work("Some items could not be restored.") {
                            for (item in chosen) Trash.restore(context, tree, item)
                        }
                    }
                }
                }
                val empty: @Composable () -> Unit = {
                if (pickedItems.isEmpty()) {
                    TrashButton(SliverIcons.EmptyTrash, "Empty trash bin", c) { box = TrashBox.Empty }
                } else {
                    TrashButton(SliverIcons.Trash, "Delete these items", c) { box = TrashBox.DeleteForGood }
                }
                }
                val dots: @Composable () -> Unit = {
                Box(modifier = Modifier.onGloballyPositioned { dotsAt = it.positionInRoot() }) {
                    // The same size as the home screen's three dots (the designer): a 34 dp picture.
                    IconButton48(SliverIcons.MoreVertical, "More", c.ink, iconSize = 34.dp, onClick = { moreOpen = true })
                }
                }
                if (leftSide) {
                    lead()
                    Spacer(Modifier.width(48.dp))
                    restore()
                    Spacer(Modifier.width(32.dp))
                    empty()
                    Spacer(Modifier.width(24.dp))
                    dots()
                } else {
                    dots()
                    Spacer(Modifier.width(24.dp))
                    empty()
                    Spacer(Modifier.width(32.dp))
                    restore()
                    Spacer(Modifier.width(48.dp))
                    leadRight()
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = selecting,
                        onClick = { endSelect() },
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 40.dp),
            ) {
                val list = items
                if (list != null && list.isEmpty()) {
                    Text(text = "Trash is empty.", color = c.sub, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                } else if (list != null) {
                    TrashGrid(
                        list,
                        c,
                        picked,
                        onTap = { item ->
                            if (selecting) {
                                picked = picked.toggle(item.holderDocId)
                            } else if (!item.isFolder) {
                                onOpenNote(item.itemDocId, item.holderDocId)
                            }
                        },
                        onLong = { item ->
                            selecting = true
                            picked = picked.toggle(item.holderDocId)
                        },
                    )
                }
            }
        }
        if (moreOpen) {
            // The menu opens right under the 3-dot button, with Select (item 52).
            TapOff(onDismiss = { moreOpen = false }) {
                val x = with(density) { (dotsAt.x - screenAt.x).coerceAtLeast(0f).toDp() }
                GrayMenu(c, Modifier.padding(top = 56.dp, start = x)) {
                    GrayMenuRow(SliverIcons.Select, "Select", c, onClick = {
                        moreOpen = false
                        selecting = true
                    })
                }
            }
        }
        when (box) {
            TrashBox.None -> Unit
            TrashBox.Empty -> GrayBox(
                "Empty trash bin?",
                c,
                onDismiss = { box = TrashBox.None },
                deleteQuestion = true,
                message = "Do you wish to delete everything in Trash forever?",
            ) {
                PillPair("Yes", "No", c, onLeft = {
                    work("Trash could not be emptied.") { Trash.empty(context, tree) }
                }, onRight = { box = TrashBox.None })
            }
            TrashBox.DeleteForGood -> GrayBox(
                "Delete these items?",
                c,
                onDismiss = { box = TrashBox.None },
                deleteQuestion = true,
                message = "They are deleted for good.",
            ) {
                PillPair("Yes", "No", c, onLeft = {
                    val chosen = pickedItems
                    work("Some items could not be deleted.") {
                        for (item in chosen) Trash.deleteForGood(context, tree, item)
                    }
                }, onRight = { box = TrashBox.None })
            }
        }
    }
}

private fun Set<String>.toggle(id: String): Set<String> = if (id in this) this - id else this + id

private fun trashSetSaver() = listSaver<MutableState<Set<String>>, String>(
    save = { it.value.toList() },
    restore = { mutableStateOf(it.toSet()) },
)

/** Restore and Empty trash bin look like the home menus (item 52). */
@Composable
private fun TrashButton(icon: ImageVector, label: String, c: HomeColors, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = Modifier
            .height(44.dp)
            .clip(shape)
            .background(c.screen)
            .border(2.dp, c.menuLine, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            color = c.menuWords,
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrashGrid(
    items: List<TrashItem>,
    c: HomeColors,
    picked: Set<String>,
    onTap: (TrashItem) -> Unit,
    onLong: (TrashItem) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        for (item in items) {
            val from = "from " + (item.from.lastOrNull() ?: "Home")
            val isPicked = item.holderDocId in picked
            val folder = item.folder
            val note = item.note
            if (folder != null) {
                FolderTile(folder, onClick = { onTap(item) }, onLongClick = { onLong(item) }, picked = isPicked, under = from, c = c)
            } else if (note != null) {
                NoteTile(note, c, onClick = { onTap(item) }, onLongClick = { onLong(item) }, picked = isPicked, under = from)
            }
        }
    }
}
