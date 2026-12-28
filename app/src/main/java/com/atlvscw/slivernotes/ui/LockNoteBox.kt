package com.atlvscw.slivernotes.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.storage.AppLockStore

// The boxes of a locked note (item 735): the Lock note box, the Enter password box, and the small
// menu behind "Note lock options". They are in the colors of the note's other dark boxes; these
// are their own copies of those colors.
private val LockFill = Color(0xFF2C2D36)
private val LockLine = Color(0xFF3A3B43)
private val LockWords = Color(0xFFEDEDF3)
private val LockSub = Color(0xFFA9AABB)
private val LockDim = Color(0xFF8D8E99)
private val LockPill = Color(0xFF43444F)

private fun lockLineIcon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        )
    }.build()

/** An open padlock: the closed one with its bar lifted off on one side. */
private val OpenLockIcon = lockLineIcon("lock_open") {
    moveTo(5f, 11f); lineTo(19f, 11f); lineTo(19f, 21f); lineTo(5f, 21f); close()
    moveTo(8f, 11f); lineTo(8f, 7.5f)
    curveTo(8f, 5f, 9.8f, 3f, 12f, 3f)
    curveTo(13.8f, 3f, 15.3f, 4.3f, 15.8f, 6f)
    moveTo(12f, 15f); lineTo(12f, 17f)
}

/** A key: a ring, a shaft and two teeth. */
private val KeyIcon = lockLineIcon("key") {
    moveTo(11f, 12f)
    curveTo(11f, 14.2f, 9.2f, 16f, 7f, 16f)
    curveTo(4.8f, 16f, 3f, 14.2f, 3f, 12f)
    curveTo(3f, 9.8f, 4.8f, 8f, 7f, 8f)
    curveTo(9.2f, 8f, 11f, 9.8f, 11f, 12f)
    lineTo(21f, 12f)
    moveTo(17f, 12f); lineTo(17f, 15f)
    moveTo(20f, 12f); lineTo(20f, 14.5f)
}

/**
 * The password of the locked note that is open on the screen, kept in memory only, so that
 * turning the tablet (which builds the screen again) does not ask for it a second time. It is
 * forgotten when the note is left, and it is gone with the app when the app is closed.
 */
object OpenLockedNote {
    private var note: String? = null
    private var password: String? = null

    private fun name(tree: Uri, docId: String) = "$tree|$docId"

    @Synchronized
    fun keep(tree: Uri, docId: String, password: String) {
        note = name(tree, docId)
        this.password = password
    }

    @Synchronized
    fun passwordFor(tree: Uri, docId: String): String? = if (note == name(tree, docId)) password else null

    @Synchronized
    fun forget() {
        note = null
        password = null
    }
}

/**
 * While [blank] is true the recent apps screen shows no picture of the app: a locked note is on
 * the screen, or its password is being asked. Afterwards it is as App lock wants it.
 */
@Composable
fun LockedRecents(blank: Boolean) {
    val context = LocalContext.current
    DisposableEffect(blank) {
        val activity = if (blank) context.activity() else null
        activity?.setRecentsScreenshotEnabled(false)
        onDispose { activity?.setRecentsScreenshotEnabled(!AppLockStore(context).on) }
    }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * While any password line is on the screen, the app's screen is marked as nothing for the
 * tablet's password filling to look at, so no password app offers to fill or save what is typed.
 * It is put back as it was when the last line goes.
 */
private object PasswordFill {
    private var lines = 0
    private var was = View.IMPORTANT_FOR_AUTOFILL_AUTO

    fun shown(view: View) {
        if (lines == 0) {
            was = view.importantForAutofill
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        lines++
    }

    fun gone(view: View) {
        lines--
        if (lines <= 0) {
            lines = 0
            view.importantForAutofill = was
        }
    }
}

/**
 * One line to type a password on. The words are always shown as typed, never as dots (the
 * designer). The keyboard is told it is a password, so it does not learn or suggest what is typed,
 * and no password app is offered the line ([PasswordFill]).
 */
@Composable
private fun PasswordLine(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    last: Boolean,
    onEnter: () -> Unit,
    focus: FocusRequester? = null,
) {
    val view = LocalView.current
    DisposableEffect(view) {
        PasswordFill.shown(view)
        onDispose { PasswordFill.gone(view) }
    }
    Text(label, color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(color = LockWords, fontSize = 16.sp),
        cursorBrush = SolidColor(LockWords),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { onEnter() }),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        decorationBox = { inner ->
            Column {
                Box(modifier = Modifier.fillMaxWidth().height(26.dp), contentAlignment = Alignment.CenterStart) { inner() }
                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(LockDim))
            }
        },
    )
}

/** The two gray pills at the bottom of a box: [yes] on the left, Cancel on the right. */
@Composable
private fun LockPills(yes: String, onYes: () -> Unit, onCancel: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((label, action) in listOf(yes to onYes, "Cancel" to onCancel)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(LockPill)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = action,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = LockWords, fontSize = 15.sp)
            }
        }
    }
}

private fun Modifier.lockBoxLook(): Modifier = this
    .pointerInput(Unit) { detectTapGestures { } }
    .width(320.dp)
    .shadow(4.dp, RoundedCornerShape(12.dp))
    .clip(RoundedCornerShape(12.dp))
    .background(LockFill)
    .border(1.dp, LockLine, RoundedCornerShape(12.dp))
    .padding(16.dp)

/**
 * The Lock note box: beside the More menu, bottom edges level, with the menu still open behind
 * it. The password is typed twice; Lock goes on only when both are the same and not empty.
 * Cancel, a tap off the box or Back closes it.
 */
@Composable
fun LockNoteBox(onLock: (String) -> Unit, onClose: () -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var differ by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun go() {
        if (first.isEmpty()) return
        if (first != second) differ = true else onLock(first)
    }
    TapOff(onClose) {
        BackHandler { onClose() }
        Column(
            modifier = (
                if (narrow) Modifier.align(Alignment.Center).padding(16.dp)
                // The menu is 60 dp down and 452 dp tall. With the keyboard up the box stays
                // above it.
                else Modifier.align(sided(Alignment.TopEnd)).sidedPadding(start = 8.dp, end = 245.dp).layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val bottom = minOf((60 + 452).dp.roundToPx(), constraints.maxHeight)
                    val y = (bottom - placeable.height).coerceAtLeast(0)
                    layout(placeable.width, constraints.maxHeight) { placeable.place(0, y) }
                }
                ).lockBoxLook(),
        ) {
            Text("Lock note", color = LockWords, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            PasswordLine("Password", first, { first = it; differ = false }, last = false, onEnter = {}, focus = focus)
            PasswordLine("Type it again", second, { second = it; differ = false }, last = true, onEnter = { go() })
            if (differ) Text("The two are not the same", color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            LockPills("Lock", onYes = { go() }, onCancel = onClose)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * The Enter password box of a locked note: in the middle of the empty note screen. [wrong] shows
 * "Wrong password" under the line after a wrong try. While [busy] the password is being tried
 * and Open does nothing. Cancel or Back leaves the note; a tap off the box does nothing. With
 * [clearOnWrong] the line is emptied after each wrong try.
 */
@Composable
fun LockPasswordBox(wrong: Boolean, busy: Boolean, onOpen: (String) -> Unit, onCancel: () -> Unit, clearOnWrong: Boolean = false) {
    var typed by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    // After a wrong try the line is emptied, so another can be typed at once.
    if (clearOnWrong) LaunchedEffect(busy) { if (!busy && wrong) typed = "" }
    fun go() {
        if (!busy && typed.isNotEmpty()) onOpen(typed)
    }
    Box(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        BackHandler { onCancel() }
        Column(modifier = Modifier.padding(16.dp).lockBoxLook()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(NoteIcons.PageLock, contentDescription = null, tint = LockWords, modifier = Modifier.size(20.dp))
                Text("Enter password", color = LockWords, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            PasswordLine("Password", typed, { typed = it }, last = true, onEnter = { go() }, focus = focus)
            if (wrong) Text("Wrong password", color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            LockPills("Open", onYes = { go() }, onCancel = onCancel)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * A box beside the More menu, bottom edges level, with the menu still open behind it: the place
 * of the Lock note box, as its own copy for the two boxes of a locked note. Cancel, a tap off
 * the box or Back closes it.
 */
@Composable
private fun LockSideBox(onClose: () -> Unit, content: @Composable () -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onClose) {
        BackHandler { onClose() }
        Column(
            modifier = (
                if (narrow) Modifier.align(Alignment.Center).padding(16.dp)
                else Modifier.align(sided(Alignment.TopEnd)).sidedPadding(start = 8.dp, end = 245.dp).layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val bottom = minOf((60 + 452).dp.roundToPx(), constraints.maxHeight)
                    val y = (bottom - placeable.height).coerceAtLeast(0)
                    layout(placeable.width, constraints.maxHeight) { placeable.place(0, y) }
                }
                ).lockBoxLook(),
        ) {
            content()
        }
    }
}

/**
 * The Unlock note box: the note's password is typed once more before its lock is taken off.
 * [wrong] shows "Wrong password" after a wrong try; while [busy] the password is being tried.
 */
@Composable
fun UnlockNoteBox(wrong: Boolean, busy: Boolean, onUnlock: (String) -> Unit, onClose: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun go() {
        if (!busy && typed.isNotEmpty()) onUnlock(typed)
    }
    LockSideBox(onClose) {
        Text("Unlock note", color = LockWords, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        PasswordLine("Password", typed, { typed = it }, last = true, onEnter = { go() }, focus = focus)
        if (wrong) Text("Wrong password", color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        LockPills("Unlock", onYes = { go() }, onCancel = onClose)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * The Change password box: the password the note has now, then the new one typed twice. Change
 * goes on only when the two new ones are the same and not empty. [wrong] shows "Wrong password"
 * when the first line is not the note's password.
 */
@Composable
fun ChangePasswordBox(wrong: Boolean, busy: Boolean, onChange: (old: String, new: String) -> Unit, onClose: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var differ by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun go() {
        if (busy || old.isEmpty() || first.isEmpty()) return
        if (first != second) differ = true else onChange(old, first)
    }
    LockSideBox(onClose) {
        Text("Change password", color = LockWords, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        PasswordLine("Password now", old, { old = it }, last = false, onEnter = {}, focus = focus)
        if (wrong) Text("Wrong password", color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        PasswordLine("New password", first, { first = it; differ = false }, last = false, onEnter = {})
        PasswordLine("Type it again", second, { second = it; differ = false }, last = true, onEnter = { go() })
        if (differ) Text("The two are not the same", color = LockSub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        LockPills("Change", onYes = { go() }, onCancel = onClose)
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * The small menu behind "Note lock options" on a locked note: beside the More menu on its left,
 * level with that row, with the menu still open behind it. Its two rows are Unlock note and
 * Change password. A tap off it or Back closes it.
 */
@Composable
fun LockOptionsMenu(onUnlock: () -> Unit, onChange: () -> Unit, onClose: () -> Unit) {
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    TapOff(onClose) {
        BackHandler { onClose() }
        Column(
            modifier = (
                if (narrow) Modifier.align(Alignment.Center).padding(16.dp)
                // "Note lock options" is the menu's eighth row: rows are 44 dp tall and start
                // 6 dp under the menu's top, which is 60 dp down.
                else Modifier.align(sided(Alignment.TopEnd)).sidedPadding(top = 60.dp + 6.dp + 44.dp * 7 - 6.dp, start = 8.dp, end = 245.dp)
                )
                .pointerInput(Unit) { detectTapGestures { } }
                .width(220.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(LockFill)
                .padding(vertical = 6.dp),
        ) {
            LockOptionRow(OpenLockIcon, "Unlock note", onUnlock)
            LockOptionRow(KeyIcon, "Change password", onChange)
        }
    }
}

/** One row of the small menu: an icon and its words, plain on the menu's own gray. */
@Composable
private fun LockOptionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = LockWords, modifier = Modifier.size(22.dp))
        Text(label, color = LockWords, fontSize = 16.sp)
    }
}
