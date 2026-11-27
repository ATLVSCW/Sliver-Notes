package com.atlvscw.slivernotes.ui

import android.view.Window
import android.view.WindowInsetsController
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.areNavigationBarsVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Navigation bar hiding (master item 5; the drawer's "Hide navigation bar while editing", item
 * 86). In a note, Android's bar with Home, Back and Recents is hidden, so Back is not pressed by
 * accident. It never hides at once (the designer, the designer's word over the master's): when a note
 * opens, and each time the bar is swiped up, it stays until 10 seconds or 4 pen strokes have
 * passed, whichever comes first, then hides. Leaving the note brings it back.
 */
object NavBarStrokes {
    /** Pen strokes finished anywhere in the app; MainActivity counts each pen lift. */
    val count = mutableIntStateOf(0)
}

private const val SHOWN_MS = 10_000L
private const val SHOWN_STROKES = 4

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NavBarHider(window: Window) {
    val bars = android.view.WindowInsets.Type.navigationBars()
    DisposableEffect(window) {
        val controller = window.insetsController
        // A swipe brings the bar back and it stays until this hides it again. Not hidden here:
        // the bar showing starts the 10 seconds or 4 pen strokes below.
        controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_DEFAULT
        onDispose { window.insetsController?.show(bars) }
    }
    if (WindowInsets.areNavigationBarsVisible) {
        LaunchedEffect(Unit) {
            val start = NavBarStrokes.count.intValue
            withTimeoutOrNull(SHOWN_MS) {
                snapshotFlow { NavBarStrokes.count.intValue }.first { it - start >= SHOWN_STROKES }
            }
            window.insetsController?.hide(bars)
        }
    }
}
