package com.atlvscw.slivernotes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.note.Docx
import com.atlvscw.slivernotes.storage.AppSettings
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// The box's own copies of the dark boxes' colors, so a change here touches nothing else.
private val DocxFill = Color(0xFF2C2D36)
private val DocxWords = Color(0xFFEDEDF3)
private val DocxSub = Color(0xFFA9AABB)
private val DocxField = Color(0xFF3A3B45)
private val DocxPill = Color(0xFF43444F)
private val DocxTrack = Color(0xFF5A5B66)
private val DocxViolet = Color(0xFF7319FF)

private val MONTHS = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)
private const val FIRST_YEAR = 1990
private const val LAST_YEAR = 2100

/** The five lines whose value is picked with slide boxes; one is open at a time. */
private enum class DocxLine { Created, Modified, Printed, Time, Revision }

/**
 * The ".docx properties" box (item 702; the designer): asked on a tap of the .docx row, before
 * the system's save screen. A dark box in the middle of the screen, light words, nothing filled
 * purple but a switch that is on. Four typed lines (Title, Author, Last modified by, Template),
 * then five lines that show their value on the right and open their slide boxes underneath on a
 * tap, one at a time (Created, Modified, Last printed, Total editing time, Revision number),
 * then the Keep page color switch, and Save and Cancel at the bottom left. [title] is the
 * note's name, or null when several notes are saved at once: the Title line is left out and
 * each file is titled after its own note. Author and Last modified by start as the name in Docx
 * settings, and the switch as it is set there. Created and Modified start as [noteCreated] and
 * [noteModified], the note's own times; where those are not known here they read "The note's
 * own" and each file gets its note's times. A tap off the box does nothing, so typed words are
 * not lost by a slip; Cancel and Back close it.
 */
@Composable
fun DocxBox(
    title: String?,
    onSave: (Docx.Props) -> Unit,
    onCancel: () -> Unit,
    noteCreated: Long? = null,
    noteModified: Long? = null,
) {
    val now = remember { System.currentTimeMillis() }
    val context = LocalContext.current
    // Docx settings: the name that fills both lines, and how the switch starts.
    val settings = remember { AppSettings(context) }
    var titleWords by remember { mutableStateOf(title ?: "") }
    var author by remember { mutableStateOf(settings.docxAuthor) }
    var modifiedBy by remember { mutableStateOf(settings.docxAuthor) }
    var template by remember { mutableStateOf("") }
    // The note's own times until changed here; null: not known here, each file gets its note's own.
    var created by remember { mutableStateOf(noteCreated) }
    var modified by remember { mutableStateOf(noteModified) }
    var printed by remember { mutableStateOf<Long?>(null) }
    var minutes by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(1) }
    var keepColor by remember { mutableStateOf(settings.docxKeepColor) }
    var open by remember { mutableStateOf<DocxLine?>(null) }
    fun toggle(line: DocxLine) {
        // Opening Last printed while it is blank starts it at now; "Leave blank" clears it again.
        if (line == DocxLine.Printed && open != line && printed == null) printed = now
        // The same for a time that is not known here.
        if (line == DocxLine.Created && open != line && created == null) created = now
        if (line == DocxLine.Modified && open != line && modified == null) modified = now
        open = if (open == line) null else line
    }

    BackHandler { onCancel() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Taps off the box stop here: nothing under it is reached, and it stays open.
            .pointerInput(Unit) { detectTapGestures { } }
            .imePadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(DocxFill)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            Text(".docx properties", color = DocxWords, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (title != null) DocxTyped("Title", titleWords) { titleWords = it }
            DocxTyped("Author", author) { author = it }
            DocxTyped("Last modified by", modifiedBy) { modifiedBy = it }
            DocxTyped("Template", template) { template = it }

            DocxValue("Created", created?.let { dateWords(it) } ?: "The note's own", open == DocxLine.Created) { toggle(DocxLine.Created) }
            if (open == DocxLine.Created) DocxDateBoxes(created ?: now) { created = it }
            DocxValue("Modified", modified?.let { dateWords(it) } ?: "The note's own", open == DocxLine.Modified) { toggle(DocxLine.Modified) }
            if (open == DocxLine.Modified) DocxDateBoxes(modified ?: now) { modified = it }
            DocxValue("Last printed", printed?.let { dateWords(it) } ?: "Blank", open == DocxLine.Printed) { toggle(DocxLine.Printed) }
            if (open == DocxLine.Printed) {
                DocxDateBoxes(printed ?: now) { printed = it }
                Text(
                    "Leave blank",
                    color = DocxSub,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            printed = null
                            open = null
                        },
                )
            }
            val timeWords = "${minutes / 60} ${if (minutes / 60 == 1) "hour" else "hours"} ${minutes % 60} ${if (minutes % 60 == 1) "minute" else "minutes"}"
            DocxValue("Total editing time", timeWords, open == DocxLine.Time) { toggle(DocxLine.Time) }
            if (open == DocxLine.Time) {
                Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SlideBox(remember { List(1000) { "$it" } }, minutes / 60, 64.dp) { minutes = it * 60 + minutes % 60 }
                    Text("hours", color = DocxSub, fontSize = 14.sp)
                    SlideBox(remember { List(60) { "$it" } }, minutes % 60, 52.dp) { minutes = minutes / 60 * 60 + it }
                    Text("minutes", color = DocxSub, fontSize = 14.sp)
                }
            }
            DocxValue("Revision number", "$revision", open == DocxLine.Revision) { toggle(DocxLine.Revision) }
            if (open == DocxLine.Revision) {
                Row(modifier = Modifier.padding(top = 8.dp)) {
                    SlideBox(remember { List(999) { "${it + 1}" } }, revision - 1, 64.dp) { revision = it + 1 }
                }
            }

            // Keep page color: off saves a white page.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { keepColor = !keepColor },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Keep page color", color = DocxWords, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(40.dp, 22.dp)
                        .background(if (keepColor) DocxViolet else DocxTrack, RoundedCornerShape(11.dp))
                        .padding(3.dp),
                    contentAlignment = if (keepColor) Alignment.CenterEnd else Alignment.CenterStart,
                ) {
                    Box(modifier = Modifier.size(16.dp).background(Color.White, CircleShape))
                }
            }

            // Save and Cancel, bottom left: the dark question boxes' gray pills.
            Row(modifier = Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DocxPillButton("Save") {
                    onSave(
                        Docx.Props(
                            title = titleWords.trim(),
                            author = author.trim(),
                            lastModifiedBy = modifiedBy.trim(),
                            template = template.trim(),
                            created = created,
                            modified = modified,
                            lastPrinted = printed,
                            minutes = minutes,
                            revision = revision,
                            keepPageColor = keepColor,
                        ),
                    )
                }
                DocxPillButton("Cancel", onCancel)
            }
        }
    }
}

/** "December 22, 2026, 2:30 PM" */
private fun dateWords(time: Long): String =
    SimpleDateFormat("MMMM d, yyyy, h:mm a", Locale.US).format(Date(time))

/** A gray pill with a word on it, as on the dark question boxes. */
@Composable
private fun DocxPillButton(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(84.dp, 42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(DocxPill)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = DocxWords, fontSize = 15.sp)
    }
}

/** A typed line: its name on the left, a flat box to type in on the right. */
@Composable
private fun DocxTyped(label: String, value: String, onChange: (String) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = DocxWords, fontSize = 14.sp, modifier = Modifier.width(132.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(32.dp)
                .background(DocxField, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            // The cursor's handle is Sliver purple, as in the other dark boxes.
            val handles = TextSelectionColors(
                handleColor = SliverColors.SliverPurple,
                backgroundColor = LocalTextSelectionColors.current.backgroundColor,
            )
            CompositionLocalProvider(LocalTextSelectionColors provides handles) {
                BasicTextField(
                    value = value,
                    onValueChange = { onChange(it.replace('\n', ' ').take(120)) },
                    singleLine = true,
                    textStyle = TextStyle(color = DocxWords, fontSize = 14.sp),
                    cursorBrush = SolidColor(DocxWords),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** A picked line: its name on the left, its value on the right; a tap opens or closes its slide boxes. */
@Composable
private fun DocxValue(label: String, value: String, open: Boolean, onTap: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .height(32.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = DocxWords, fontSize = 14.sp, modifier = Modifier.width(132.dp))
        Text(
            value,
            color = if (open) DocxWords else DocxSub,
            fontSize = 14.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * The slide boxes for a date and time (the designer: no typing and no calendar): month, day,
 * year, then hour, minute, AM or PM, side by side. A day the month does not have becomes the
 * month's last day.
 */
@Composable
private fun DocxDateBoxes(time: Long, onChange: (Long) -> Unit) {
    val cal = remember(time) { Calendar.getInstance().apply { timeInMillis = time } }
    fun set(day: Int? = null, change: (Calendar) -> Unit = {}) {
        val next = Calendar.getInstance().apply { timeInMillis = time }
        // The day is put back after the month or year is set, held to the month's length.
        val wanted = day ?: next.get(Calendar.DAY_OF_MONTH)
        next.set(Calendar.DAY_OF_MONTH, 1)
        change(next)
        next.set(Calendar.DAY_OF_MONTH, wanted.coerceIn(1, next.getActualMaximum(Calendar.DAY_OF_MONTH)))
        next.set(Calendar.SECOND, 0)
        next.set(Calendar.MILLISECOND, 0)
        onChange(next.timeInMillis)
    }
    val year = cal.get(Calendar.YEAR).coerceIn(FIRST_YEAR, LAST_YEAR)
    val hour = cal.get(Calendar.HOUR)
    Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SlideBox(MONTHS, cal.get(Calendar.MONTH), 104.dp) { m -> set { it.set(Calendar.MONTH, m) } }
        // Only the days the month has.
        val days = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        SlideBox(remember(days) { List(days) { "${it + 1}" } }, cal.get(Calendar.DAY_OF_MONTH) - 1, 42.dp) { d -> set(day = d + 1) }
        SlideBox(remember { List(LAST_YEAR - FIRST_YEAR + 1) { "${FIRST_YEAR + it}" } }, year - FIRST_YEAR, 58.dp) { y -> set { it.set(Calendar.YEAR, FIRST_YEAR + y) } }
        SlideBox(remember { List(12) { "${if (it == 0) 12 else it}" } }, hour, 42.dp) { h -> set { it.set(Calendar.HOUR, h) } }
        SlideBox(remember { List(60) { if (it < 10) "0$it" else "$it" } }, cal.get(Calendar.MINUTE), 42.dp) { m -> set { it.set(Calendar.MINUTE, m) } }
        SlideBox(remember { listOf("AM", "PM") }, cal.get(Calendar.AM_PM), 46.dp) { a -> set { it.set(Calendar.AM_PM, a) } }
    }
}

/**
 * One slide box (the designer): a flat rectangle three rows tall where the words slide up and
 * down; the middle row is the one picked, shown in the light color, the rows beside it dimmer.
 * When the sliding stops it settles on the nearest word and reports it. A tap on the row above
 * or below slides to it.
 */
@Composable
private fun SlideBox(words: List<String>, picked: Int, width: Dp, onPick: (Int) -> Unit) {
    val row = 30.dp
    val rowPx = with(LocalDensity.current) { row.toPx() }
    val start = picked.coerceIn(0, words.size - 1)
    // An empty row before the first word and after the last, so each can sit in the middle.
    // With them, the row at the top of the box has the picked word's own number.
    val state = rememberLazyListState(initialFirstVisibleItemIndex = start)
    val scope = rememberCoroutineScope()
    val latestStart by rememberUpdatedState(start)
    val latestPick by rememberUpdatedState(onPick)
    fun middle(): Int {
        val over = if (state.firstVisibleItemScrollOffset > rowPx / 2f) 1 else 0
        return (state.firstVisibleItemIndex + over).coerceIn(0, words.size - 1)
    }
    // The value was changed from outside (the day held to a shorter month): slide to it.
    LaunchedEffect(start, words.size) {
        if (!state.isScrollInProgress && middle() != start) state.scrollToItem(start)
    }
    LaunchedEffect(state.isScrollInProgress) {
        if (!state.isScrollInProgress) {
            val at = middle()
            if (state.firstVisibleItemIndex != at || state.firstVisibleItemScrollOffset != 0) state.animateScrollToItem(at)
            if (at != latestStart) latestPick(at)
        }
    }
    val shown by remember(words.size) { derivedStateOf { middle() } }
    Box(
        modifier = Modifier
            .size(width, row * 3)
            .clip(RoundedCornerShape(6.dp))
            .background(DocxField),
    ) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(words.size + 2) { i ->
                val word = i - 1
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(row)
                        .then(
                            if (word in words.indices) {
                                Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                    scope.launch { state.animateScrollToItem(word) }
                                }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (word in words.indices) {
                        Text(
                            words[word],
                            color = if (word == shown) DocxWords else DocxSub.copy(alpha = 0.55f),
                            fontSize = 14.sp,
                            fontWeight = if (word == shown) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
