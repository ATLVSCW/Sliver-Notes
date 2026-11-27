package com.atlvscw.slivernotes.ui

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.atlvscw.slivernotes.R
import com.atlvscw.slivernotes.storage.AppLockStore

/*
 * App lock (item 53; sheets 29 and 29b; prototype appLockScreen, appLockSettings, lockFlowScreen).
 * Everything for it is in this file, so nothing shared changes: the lock screen, the App lock
 * screen with its switch, Change PIN and Lock after, and the PIN pad they use.
 */

/** The two icons the prototype takes from Material Design Icons: backspace-outline and fingerprint. */
private object LockIcons {
    private fun mdi(name: String, data: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(data), fill = SolidColor(Color.Black))
            .build()

    val Backspace = mdi(
        "backspace_outline",
        "M19 15.59 17.59 17 14 13.41 10.41 17 9 15.59 12.59 12 9 8.41 10.41 7 14 10.59 17.59 7 19 8.41 15.41 12zM22 3a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H7c-.69 0-1.23-.36-1.59-.89L0 12l5.41-8.12C5.77 3.35 6.31 3 7 3zm0 2H7l-4.72 7L7 19h15z",
    )

    val Fingerprint = mdi(
        "fingerprint",
        "M17.81 4.47c-.08 0-.16-.02-.23-.06C15.66 3.42 14 3 12 3c-1.97 0-3.85.47-5.56 1.41-.24.13-.54.04-.68-.2a.506.506 0 0 1 .2-.68C7.82 2.5 9.86 2 12 2s4 .47 6.04 1.5c.25.15.34.45.21.69a.48.48 0 0 1-.44.28M3.5 9.72c-.1 0-.2-.03-.29-.09a.517.517 0 0 1-.12-.7c.99-1.4 2.25-2.5 3.75-3.27C10 4.04 14 4.03 17.15 5.65c1.5.77 2.76 1.85 3.75 3.25.16.22.1.54-.12.7-.23.16-.54.11-.7-.1a9.26 9.26 0 0 0-3.39-2.96c-2.87-1.47-6.54-1.47-9.4.01-1.36.7-2.5 1.7-3.4 2.95-.08.15-.23.22-.39.22m6.25 12.07c-.13 0-.25-.05-.35-.15-.87-.87-1.34-1.43-2.01-2.64-.69-1.23-1.05-2.73-1.05-4.34 0-2.97 2.54-5.39 5.66-5.39s5.66 2.42 5.66 5.39a.5.5 0 0 1-.5.5.5.5 0 0 1-.5-.5c0-2.42-2.09-4.39-4.66-4.39s-4.66 1.97-4.66 4.39c0 1.44.32 2.77.93 3.84.64 1.16 1.08 1.65 1.85 2.43.19.2.19.51 0 .71-.12.1-.24.15-.37.15m7.17-1.85c-1.19 0-2.24-.3-3.1-.89-1.49-1.01-2.38-2.65-2.38-4.39a.5.5 0 0 1 .5-.5.5.5 0 0 1 .5.5c0 1.41.72 2.74 1.94 3.56.71.48 1.54.71 2.54.71.24 0 .64-.03 1.04-.1.27-.05.54.13.58.41.05.26-.13.53-.41.58-.57.11-1.07.12-1.21.12M14.91 22h-.13c-1.59-.46-2.63-1.05-3.72-2.12a7.28 7.28 0 0 1-2.17-5.22c0-1.62 1.38-2.94 3.08-2.94s3.08 1.32 3.08 2.94c0 1.07.95 1.94 2.08 1.94 1.15 0 2.08-.87 2.08-1.94 0-3.77-3.25-6.83-7.25-6.83-2.84 0-5.46 1.58-6.61 4.03-.39.81-.59 1.76-.59 2.8 0 .78.07 2.01.67 3.61.1.26-.03.55-.29.64a.504.504 0 0 1-.64-.29c-.5-1.31-.73-2.62-.73-3.96 0-1.2.23-2.29.68-3.24 1.33-2.79 4.28-4.6 7.51-4.6 4.54 0 8.25 3.51 8.25 7.83 0 1.62-1.38 2.94-3.08 2.94s-3.08-1.32-3.08-2.94c0-1.07-.93-1.94-2.08-1.94s-2.08.87-2.08 1.94c0 1.71.66 3.31 1.87 4.51.95.94 1.86 1.46 3.27 1.84.27.08.42.36.35.62-.05.23-.26.38-.47.38",
    )
}

/** The lock screens' own colors (prototype --lockaccent and --lockkey). */
private class LockColors(dark: Boolean) {
    val accent = if (dark) SliverColors.BrightViolet else SliverColors.SliverPurple
    val key = if (dark) Color(0xFF2A2B31) else Color(0xFFD6D8E2)
}

private fun toast(context: android.content.Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

private const val WAIT_TEXT = "Wait 30 seconds, then try again"
private const val FIFTH_TEXT = "5 wrong PINs: wait 30 seconds"
private const val WRONG_TEXT = "Wrong PIN"

/**
 * What is typed on the lock screen, kept by MainActivity so a keyboard's number keys reach it
 * too. A full PIN is checked at once; 5 wrong PINs start a 30 second wait.
 */
class LockEntry(private val store: AppLockStore, private val onUnlocked: () -> Unit) {
    var typed by mutableStateOf("")
        private set

    fun digit(context: android.content.Context, d: Char) {
        if (store.waitLeft() > 0) {
            toast(context, WAIT_TEXT)
            return
        }
        if (typed.length >= store.pinLength) return
        typed += d
        if (typed.length < store.pinLength) return
        val pin = typed
        typed = ""
        if (store.matches(pin)) {
            store.right()
            onUnlocked()
        } else {
            toast(context, if (store.wrong()) FIFTH_TEXT else WRONG_TEXT)
        }
    }

    fun delete() {
        typed = typed.dropLast(1)
    }

    fun clear() {
        typed = ""
    }

    /** Fingerprint: Android's own prompt (sheet 29 note 3); the PIN pad stays as the fallback. */
    fun fingerprint(activity: Activity) {
        val manager = activity.getSystemService(BiometricManager::class.java)
        val strong = BiometricManager.Authenticators.BIOMETRIC_STRONG
        if (manager == null || manager.canAuthenticate(strong) != BiometricManager.BIOMETRIC_SUCCESS) {
            toast(activity, "No fingerprint is set up on this device")
            return
        }
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Unlock Sliver Notes")
            .setAllowedAuthenticators(strong)
            .setNegativeButton("Use PIN", activity.mainExecutor) { _, _ -> }
            .build()
        prompt.authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    store.right()
                    typed = ""
                    onUnlocked()
                }
            },
        )
    }
}

@Composable
private fun PinDots(count: Int, filled: Int, accent: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(count) { i ->
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .then(if (i < filled) Modifier.background(accent) else Modifier)
                    .border(2.dp, accent, CircleShape),
            )
        }
    }
}

/** The PIN pad: 1 to 9, then 0 in the middle with the delete key on its right (sheets 29, 29b). */
@Composable
private fun PinPad(ink: Color, keyFill: Color, onDigit: (Char) -> Unit, onDelete: () -> Unit) {
    val noRipple = remember { MutableInteractionSource() }
    @Composable
    fun Key(d: Char) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(keyFill)
                .clickable { onDigit(d) },
            contentAlignment = Alignment.Center,
        ) {
            Text(text = d.toString(), color = ink, fontSize = 28.sp)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        for (row in listOf("123", "456", "789")) {
            Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                row.forEach { Key(it) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
            Spacer(Modifier.size(76.dp))
            Key('0')
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .clickable(interactionSource = noRipple, indication = null, onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(LockIcons.Backspace, contentDescription = "Delete a digit", tint = ink, modifier = Modifier.size(28.dp))
            }
        }
    }
}

/** The app icon on the lock screen (master section on the launcher icon; sheet 29). */
@Composable
private fun LockAppIcon() {
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(colorResource(R.color.ic_launcher_background)),
        contentAlignment = Alignment.Center,
    ) {
        // The adaptive icon shows the middle 72 of its 108 dp canvas.
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(144.dp),
        )
    }
}

/**
 * The lock screen (sheet 29): over everything, before anything else shows, taking every touch.
 * Back leaves the app.
 */
@Composable
fun LockScreen(dark: Boolean, entry: LockEntry, pinLength: Int, onLeave: () -> Unit) {
    val c = HomeColors(dark)
    val l = LockColors(dark)
    val context = LocalContext.current
    BackHandler { onLeave() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(c.screen)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
    ) {
        val top = if (maxHeight > 940.dp) 160.dp else 40.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(top = top, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LockAppIcon()
            Text(
                text = "Sliver Notes is locked",
                color = c.ink,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 18.dp),
            )
            Spacer(Modifier.height(28.dp))
            PinDots(pinLength, entry.typed.length, l.accent)
            Spacer(Modifier.height(40.dp))
            PinPad(c.ink, l.key, onDigit = { entry.digit(context, it) }, onDelete = { entry.delete() })
            Row(
                modifier = Modifier
                    .padding(top = 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { (context as? Activity)?.let { entry.fingerprint(it) } }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(LockIcons.Fingerprint, contentDescription = null, tint = l.accent, modifier = Modifier.size(40.dp))
                Text(text = "Use fingerprint", color = c.ink, fontSize = 16.sp, modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
}

private const val MODE_SETTINGS = ""
private const val MODE_SET = "set"
private const val MODE_OFF = "off"
private const val MODE_CHANGE = "change"

/**
 * The App lock screen (sheet 29b): the App lock switch, Change PIN and Lock after. With no PIN
 * yet it starts at "Choose a PIN". [onLockChanged] runs whenever the switch or the PIN changes,
 * so the recent apps preview follows (sheet 29 note 5).
 */
@Composable
fun AppLockScreen(dark: Boolean, store: AppLockStore, onBack: () -> Unit, onLockChanged: () -> Unit) {
    val c = HomeColors(dark)
    val l = LockColors(dark)
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(if (store.hasPin) MODE_SETTINGS else MODE_SET) }
    var on by remember { mutableStateOf(store.on) }
    var after by remember { mutableIntStateOf(store.lockAfter) }
    var askAfter by remember { mutableStateOf(false) }
    // The flow's step and digits start over with each flow (and after a turn of the tablet).
    var step by remember(mode) { mutableStateOf(if (mode == MODE_SET) "choose" else "current") }
    var typed by remember(mode) { mutableStateOf("") }
    var first by remember(mode) { mutableStateOf("") }

    fun backFromFlow() {
        if (mode == MODE_SET) onBack() else mode = MODE_SETTINGS
    }
    BackHandler {
        when {
            askAfter -> askAfter = false
            mode == MODE_SETTINGS -> onBack()
            else -> backFromFlow()
        }
    }

    fun digit(d: Char) {
        when (step) {
            "current" -> {
                if (store.waitLeft() > 0) {
                    toast(context, WAIT_TEXT)
                    return
                }
                if (typed.length >= store.pinLength) return
                typed += d
                if (typed.length < store.pinLength) return
                val pin = typed
                typed = ""
                if (store.matches(pin)) {
                    store.right()
                    if (mode == MODE_OFF) {
                        store.on = false
                        on = false
                        mode = MODE_SETTINGS
                        onLockChanged()
                    } else {
                        step = "choose"
                    }
                } else {
                    toast(context, if (store.wrong()) FIFTH_TEXT else WRONG_TEXT)
                }
            }
            "choose" -> if (typed.length < 8) typed += d
            else -> {
                if (typed.length >= first.length) return
                typed += d
                if (typed.length < first.length) return
                if (typed == first) {
                    store.setPin(first)
                    // Setting the first PIN turns App lock on; Change PIN leaves the switch as it was.
                    if (mode == MODE_SET) {
                        store.on = true
                        on = true
                    }
                    first = ""
                    typed = ""
                    mode = MODE_SETTINGS
                    onLockChanged()
                } else {
                    first = ""
                    typed = ""
                    step = "choose"
                    toast(context, "PINs did not match. Choose a PIN again.")
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.screen)
            .safeDrawingPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton48(SliverIcons.Back, "Back", c.ink, iconSize = 36.dp) {
                    if (mode == MODE_SETTINGS) onBack() else backFromFlow()
                }
                if (mode == MODE_SETTINGS) {
                    Text(text = "App lock", color = c.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (mode == MODE_SETTINGS) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 24.dp, end = 24.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LockRow(c, onClick = {
                        // Off asks for the PIN first; on asks for nothing (item 53).
                        if (on) mode = MODE_OFF else {
                            store.on = true
                            on = true
                            onLockChanged()
                        }
                    }) {
                        Text(text = "App lock", color = c.menuWords, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        SliverSwitch(on) {
                            if (on) mode = MODE_OFF else {
                                store.on = true
                                on = true
                                onLockChanged()
                            }
                        }
                    }
                    LockRow(c, onClick = { mode = MODE_CHANGE }) {
                        Text(text = "Change PIN", color = c.menuWords, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(SliverIcons.Chevron, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(22.dp))
                    }
                    LockRow(c, onClick = { askAfter = true }) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "Lock after", color = c.menuWords, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            Text(text = AppLockStore.LOCK_AFTER[after], color = c.menuWords, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                        Icon(SliverIcons.Chevron, contentDescription = null, tint = c.menuWords, modifier = Modifier.size(22.dp))
                    }
                }
            } else {
                val title = when (step) {
                    "current" -> "Type your PIN"
                    "choose" -> "Choose a PIN"
                    else -> "Type it again"
                }
                val dots = when (step) {
                    "current" -> store.pinLength
                    "choose" -> maxOf(4, typed.length)
                    else -> first.length
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 40.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = title, color = c.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(28.dp))
                    PinDots(dots, typed.length, l.accent)
                    Spacer(Modifier.height(40.dp))
                    PinPad(c.ink, l.key, onDigit = { digit(it) }, onDelete = { typed = typed.dropLast(1) })
                    if (step == "choose") {
                        val ready = typed.length >= 4
                        val shape = RoundedCornerShape(22.dp)
                        Box(
                            modifier = Modifier
                                .padding(top = 28.dp)
                                .size(width = 160.dp, height = 44.dp)
                                .alpha(if (ready) 1f else 0.45f)
                                .clip(shape)
                                .border(2.dp, SliverColors.SliverPurple, shape)
                                .clickable(enabled = ready) {
                                    first = typed
                                    typed = ""
                                    step = "again"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Next",
                                color = if (dark) c.ink else SliverColors.SliverPurple,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
        if (askAfter) {
            // Lock after: immediately, 1 minute or 5 minutes, then Cancel (prototype "lockafter").
            GrayBox("Lock after", c, onDismiss = { askAfter = false }) {
                AppLockStore.LOCK_AFTER.forEachIndexed { i, label ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clickable {
                                store.lockAfter = i
                                after = i
                                askAfter = false
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(text = label, color = c.menuWords, fontSize = 16.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Pill("Cancel", c, Modifier.fillMaxWidth()) { askAfter = false }
            }
        }
    }
}

/** One App lock row: outlined, not filled (C.1), filled #1E1F24 in dark mode, like the drawer's rows. */
@Composable
private fun LockRow(c: HomeColors, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(c.rowFill)
            .then(if (c.dark) Modifier else Modifier.border(1.dp, c.rowLine, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 17.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
