package com.atlvscw.slivernotes.ui

import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import com.atlvscw.slivernotes.storage.FontStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The font for note and folder names (item 86, issue #9): the font picked in the Fonts box, never
 * its size or color. Used for tile names on home and in folders, the note title at the top of a
 * note and the Rename folder box. The breadcrumb, drawer and menus keep the app's own font.
 * Null means the app's own font, the same as before a font is picked.
 */
val LocalNameFont = compositionLocalOf<FontFamily?> { null }

/**
 * The ID of the font picked in the Fonts box. Since the designer's change of 2026-11-08 each name keeps the
 * font it had when it was made or last renamed: this is the font a new or renamed name gets, and
 * [LocalNameFont] is that font, shown while the name is being typed.
 */
val LocalNameFontId = compositionLocalOf { FontStore.DEFAULT }

/**
 * The Fonts box's "Folders and titles" side (the designer): the font and the color a new or
 * renamed folder name or note title gets. Kept in the app's settings; read once when the app
 * starts ([load]) and changed from the Fonts box.
 */
object NameDefaults {
    var font by mutableStateOf(FontStore.DEFAULT)
        private set
    var color by mutableStateOf<Int?>(null)
        private set

    fun load(settings: com.atlvscw.slivernotes.storage.AppSettings) {
        font = settings.nameFont
        color = settings.nameColor
        com.atlvscw.slivernotes.note.NameStart.color = color
    }

    fun pickFont(settings: com.atlvscw.slivernotes.storage.AppSettings, id: String) {
        settings.nameFont = id
        font = id
    }

    fun pickColor(settings: com.atlvscw.slivernotes.storage.AppSettings, argb: Int) {
        val solid = argb or 0xFF000000.toInt()
        settings.nameColor = solid
        color = solid
        com.atlvscw.slivernotes.note.NameStart.color = solid
    }
}

/** Added fonts already loaded, so a grid of names does not read each font file again. */
private val loadedFonts = java.util.concurrent.ConcurrentHashMap<String, FontFamily>()

/** Goes up each time an added font is removed, so every name on screen looks its font up again. */
private val removedFonts = mutableIntStateOf(0)

/** Call after an added font is removed: names in it switch to the app's own font (item 86). */
fun forgetNameFont(id: String) {
    loadedFonts.remove(id)
    removedFonts.intValue++
}

/** A saved name font, or the app's own font (null) for a name saved before names kept fonts. */
@Composable
fun rememberSavedNameFont(id: String?): FontFamily? = rememberNameFont(id ?: FontStore.DEFAULT)

/** Turns the Fonts box pick into a font. An added font that is gone falls back to the app's font. */
@Composable
fun rememberNameFont(id: String): FontFamily? {
    val context = LocalContext.current
    val removed = removedFonts.intValue
    val font by produceState(builtInNameFont(id) ?: loadedFonts[id], id, removed) {
        value = builtInNameFont(id) ?: if (id in FontStore.BUILT_IN) null else withContext(Dispatchers.IO) {
            loadedFonts[id] ?: try {
                FontStore(context).find(id)?.let { FontFamily(Typeface.createFromFile(it.file)) }
                    ?.also { loadedFonts[id] = it }
            } catch (_: RuntimeException) {
                null
            }
        }
    }
    return font
}

private fun builtInNameFont(id: String): FontFamily? = when (id) {
    "Serif" -> FontFamily.Serif
    "Mono" -> FontFamily.Monospace
    else -> null
}
