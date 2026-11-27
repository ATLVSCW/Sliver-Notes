package com.atlvscw.slivernotes.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt

/**
 * The eyedropper (sheet 09, item 3): after a tap on the eyedropper button, the next touch on the
 * screen picks the color under where the finger or pen lifts, exactly as it shows, and nothing
 * else happens with that touch: no ink, no scrolling. Back leaves it without picking.
 */
@Composable
fun EyedropperLayer(onPicked: (Int) -> Unit, onCancel: () -> Unit) {
    val view = LocalView.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    BackHandler { onCancel() }

    fun pick(p: Offset) {
        val window = view.context.findActivity()?.window
        val x = p.x.roundToInt().coerceIn(0, (view.width - 1).coerceAtLeast(0))
        val y = p.y.roundToInt().coerceIn(0, (view.height - 1).coerceAtLeast(0))
        if (window == null) {
            onCancel()
            return
        }
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(
                window,
                android.graphics.Rect(x, y, x + 1, y + 1),
                pixel,
                { result ->
                    if (result == PixelCopy.SUCCESS) onPicked(pixel.getPixel(0, 0) or 0xFF000000.toInt()) else onCancel()
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: Exception) {
            onCancel()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var last = down.position
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach {
                            last = it.position
                            it.consume()
                        }
                    } while (event.changes.any { it.pressed })
                    pick(last + origin)
                }
            },
    )
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
