package com.atlvscw.slivernotes.note

/**
 * The color a new note's title starts in (the designer): the Fonts box's "Folders and titles"
 * color of the moment, set by the screens when the settings are read or changed. Null until a
 * color is picked there; then titles are shown in the app's own color, as before.
 */
object NameStart {
    @Volatile var color: Int? = null
}
