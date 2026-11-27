package com.atlvscw.slivernotes.ui

import androidx.compose.ui.graphics.Color

/** Colors from master section C.1, C.2 and C.7. Add more here only as screens need them. */
object SliverColors {
    /** Home, folder and Trash screen background. */
    val HomeLight = Color(0xFFA6A9BA)
    val HomeDark = Color(0xFF121214)

    /** Sliver purple, the app's purple. */
    val SliverPurple = Color(0xFF4700B5)

    /** Bright violet, only where something must stand out. */
    val BrightViolet = Color(0xFF7F00FF)

    /** Words and icons in the home screens' boxes, light mode. */
    val Graphite = Color(0xFF2A2B31)

    /** Graphite words become this in dark mode. */
    val GraphiteDark = Color(0xFFEDEDF3)

    /** Dates under note tiles and small words. */
    val SubLight = Color(0xFF565970)
    val SubDark = Color(0xFFA9AABB)

    /** Seams, the thin outline around note tiles. */
    val SeamLight = Color(0xFF8E90A2)
    val SeamDark = Color(0xFF3A3B43)

    /** Default page and template line colors. Pages never change in dark mode (A6). */
    val PageDefault = Color(0xFFB4B5CC)
    val LineDefault = Color(0xFF9FA1BA)

    /** Text on silver. */
    val InkLight = Color(0xFF210452)
    val InkDark = Color(0xFFEDEDF3)
}
