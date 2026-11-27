package com.atlvscw.slivernotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Sliver's own simple line icons on a 24 x 24 grid. Tinted where they are used. */
object SliverIcons {
    private fun lineIcon(name: String, width: Float = 2f, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
        }.build()

    private fun solidIcon(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black), pathBuilder = draw)
        }.build()

    val Menu = lineIcon("menu") {
        moveTo(4f, 7f); lineTo(20f, 7f)
        moveTo(4f, 12f); lineTo(20f, 12f)
        moveTo(4f, 17f); lineTo(20f, 17f)
    }

    val Plus = lineIcon("plus", 2.4f) {
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(5f, 12f); lineTo(19f, 12f)
    }

    /** Open file: a page with a folded corner and an arrow coming in. */
    val OpenFile = lineIcon("open_file") {
        moveTo(14f, 3f); lineTo(6f, 3f); lineTo(6f, 21f); lineTo(18f, 21f); lineTo(18f, 7f); close()
        moveTo(14f, 3f); lineTo(14f, 7f); lineTo(18f, 7f)
        moveTo(9.5f, 11.5f); lineTo(14f, 16f)
        moveTo(10f, 16f); lineTo(14f, 16f); lineTo(14f, 12f)
    }

    /** A bookmark ribbon outline (page panel, item 88.5). */
    val BookmarkOutline = lineIcon("bookmark_outline", 1.8f) {
        moveTo(7f, 4f); lineTo(17f, 4f); lineTo(17f, 20f); lineTo(12f, 16f); lineTo(7f, 20f); close()
    }

    /** A filled bookmark ribbon: the page is bookmarked. */
    val Bookmark = solidIcon("bookmark") {
        moveTo(7f, 4f); lineTo(17f, 4f); lineTo(17f, 20f); lineTo(12f, 16f); lineTo(7f, 20f); close()
    }

    /** Copy: two pages, one over the other. */
    val Copy = lineIcon("copy", 1.7f) {
        moveTo(8f, 8f); lineTo(20f, 8f); lineTo(20f, 20f); lineTo(8f, 20f); close()
        moveTo(16f, 8f); lineTo(16f, 4f); lineTo(4f, 4f); lineTo(4f, 16f); lineTo(8f, 16f)
    }

    /** Cut: a pair of scissors. */
    val Cut = lineIcon("cut", 1.7f) {
        moveTo(6f, 4.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6f, y1 = 9.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6f, y1 = 4.5f)
        moveTo(6f, 14.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6f, y1 = 19.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6f, y1 = 14.5f)
        moveTo(8f, 8.5f); lineTo(20f, 18f)
        moveTo(8f, 15.5f); lineTo(20f, 6f)
    }

    val MoreVertical = solidIcon("more_vertical") {
        for (y in listOf(5f, 12f, 19f)) {
            moveTo(12f, y - 2f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = y + 2f)
            arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = y - 2f)
            close()
        }
    }

    val FolderOutline = lineIcon("folder", 1.8f) {
        moveTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f); lineTo(21f, 8f)
        lineTo(21f, 19f); lineTo(3f, 19f); close()
        moveTo(3f, 10f); lineTo(21f, 10f)
    }

    val Star = solidIcon("star") {
        moveTo(12f, 2.5f)
        lineTo(14.9f, 8.6f); lineTo(21.5f, 9.3f); lineTo(16.6f, 13.8f); lineTo(18f, 20.4f)
        lineTo(12f, 17f); lineTo(6f, 20.4f); lineTo(7.4f, 13.8f); lineTo(2.5f, 9.3f)
        lineTo(9.1f, 8.6f); close()
    }

    /**
     * The star badge's star (the designer): slimmer in the middle than [Star], five points with
     * the inner corners pulled in to 40% of the outer ones.
     */
    val StarSlim = solidIcon("star_slim") {
        val cx = 12f
        val cy = 12.8f
        val outer = 11f
        val inner = outer * 0.4f
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.toRadians(-90.0 + i * 36.0)
            val x = cx + (r * Math.cos(a)).toFloat()
            val y = cy + (r * Math.sin(a)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    val Back = lineIcon("back", 2.2f) {
        moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f)
    }

    val Home = lineIcon("home", 1.8f) {
        moveTo(4f, 11f); lineTo(12f, 4f); lineTo(20f, 11f)
        moveTo(6f, 9.5f); lineTo(6f, 20f); lineTo(10f, 20f); lineTo(10f, 14f)
        lineTo(14f, 14f); lineTo(14f, 20f); lineTo(18f, 20f); lineTo(18f, 9.5f)
    }

    val Chevron = lineIcon("chevron", 1.8f) {
        moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
    }

    /** The X inside the circled Cancel (item 48, sheet 01d). */
    val Close = lineIcon("close", 2f) {
        moveTo(7f, 7f); lineTo(17f, 17f)
        moveTo(17f, 7f); lineTo(7f, 17f)
    }

    /** + menu: a page with a small + at its bottom right (sheet 01d). */
    val NewNote = lineIcon("new_note", 1.6f) {
        moveTo(13f, 3f); lineTo(5f, 3f); lineTo(5f, 21f); lineTo(12f, 21f)
        moveTo(13f, 3f); lineTo(19f, 9f); lineTo(19f, 13f)
        moveTo(13f, 3f); lineTo(13f, 9f); lineTo(19f, 9f)
        moveTo(18f, 15f); lineTo(18f, 21f)
        moveTo(15f, 18f); lineTo(21f, 18f)
    }

    /** + menu: a folder with a small + at its bottom right (sheet 01d). */
    val NewFolder = lineIcon("new_folder", 1.6f) {
        moveTo(13f, 19f); lineTo(3f, 19f); lineTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f)
        lineTo(21f, 8f); lineTo(21f, 13f)
        moveTo(18f, 15f); lineTo(18f, 21f)
        moveTo(15f, 18f); lineTo(21f, 18f)
    }

    /** The save symbol shown on Back while the note file is written (item 4, sheet 32). */
    val Save = lineIcon("save", 1.8f) {
        moveTo(4f, 4f); lineTo(17f, 4f); lineTo(20f, 7f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(8f, 4f); lineTo(8f, 9f); lineTo(15f, 9f); lineTo(15f, 4f)
        moveTo(12f, 12.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 17.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 12.5f)
    }

    /** Drawer: Dark mode, a moon with a small sparkle. */
    val DarkMode = lineIcon("dark_mode", 1.8f) {
        moveTo(15f, 4.5f)
        arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, x1 = 19.5f, y1 = 15f)
        arcTo(6.5f, 6.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15f, y1 = 4.5f)
        close()
        moveTo(6f, 3f); lineTo(6f, 7f)
        moveTo(4f, 5f); lineTo(8f, 5f)
    }

    /** Trash can, used for Trash and Delete. */
    val Trash = lineIcon("trash", 1.8f) {
        moveTo(4f, 6f); lineTo(20f, 6f)
        moveTo(9f, 6f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 6f)
        moveTo(6f, 6f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 6f)
        moveTo(10f, 10f); lineTo(10f, 16.5f)
        moveTo(14f, 10f); lineTo(14f, 16.5f)
    }

    /** Empty trash bin: a can with an X inside. */
    val EmptyTrash = lineIcon("empty_trash", 1.8f) {
        moveTo(4f, 6f); lineTo(20f, 6f)
        moveTo(9f, 6f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 6f)
        moveTo(6f, 6f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 6f)
        moveTo(9.5f, 10.5f); lineTo(14.5f, 15.5f)
        moveTo(14.5f, 10.5f); lineTo(9.5f, 15.5f)
    }

    /** Restore: an arrow turning back around a clock face. */
    val Restore = lineIcon("restore", 1.8f) {
        // Most of a circle, open at the upper left, ending in an arrow tip.
        moveTo(5f, 12f)
        arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, x1 = 7.05f, y1 = 7.05f)
        moveTo(10.05f, 7.05f); lineTo(7.05f, 7.05f); lineTo(7.05f, 4.05f)
        // Clock hands.
        moveTo(12f, 8.5f); lineTo(12f, 12f); lineTo(14.5f, 13.5f)
    }

    /** Selection bar: Move, a folder with an arrow in. */
    val Move = lineIcon("move", 1.8f) {
        moveTo(3f, 6f); lineTo(9f, 6f); lineTo(11f, 8f); lineTo(21f, 8f)
        lineTo(21f, 19f); lineTo(3f, 19f); close()
        moveTo(8f, 13.5f); lineTo(15f, 13.5f)
        moveTo(12.5f, 11f); lineTo(15f, 13.5f); lineTo(12.5f, 16f)
    }

    /** Selection bar: Star, outlined. */
    val StarOutline = lineIcon("star_outline", 1.7f) {
        moveTo(12f, 3.5f)
        lineTo(14.6f, 8.9f); lineTo(20.5f, 9.5f); lineTo(16.1f, 13.5f); lineTo(17.3f, 19.4f)
        lineTo(12f, 16.4f); lineTo(6.7f, 19.4f); lineTo(7.9f, 13.5f); lineTo(3.5f, 9.5f)
        lineTo(9.4f, 8.9f); close()
    }

    val Share = lineIcon("share", 1.8f) {
        moveTo(17.5f, 4f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 17.5f, y1 = 9f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 17.5f, y1 = 4f)
        moveTo(6.5f, 9.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6.5f, y1 = 14.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6.5f, y1 = 9.5f)
        moveTo(17.5f, 15f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 17.5f, y1 = 20f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 17.5f, y1 = 15f)
        moveTo(8.7f, 10.8f); lineTo(15.3f, 7.7f)
        moveTo(8.7f, 13.2f); lineTo(15.3f, 16.3f)
    }

    val Print = lineIcon("print", 1.8f) {
        moveTo(7f, 8f); lineTo(7f, 3.5f); lineTo(17f, 3.5f); lineTo(17f, 8f)
        moveTo(7f, 17f); lineTo(4f, 17f); lineTo(4f, 8f); lineTo(20f, 8f); lineTo(20f, 17f); lineTo(17f, 17f)
        moveTo(7f, 13.5f); lineTo(17f, 13.5f); lineTo(17f, 20.5f); lineTo(7f, 20.5f); close()
    }

    /** Cover: a page with a pencil on it. */
    val Cover = lineIcon("cover", 1.7f) {
        moveTo(11f, 20f); lineTo(4f, 20f); lineTo(4f, 4f); lineTo(18f, 4f); lineTo(18f, 10f)
        moveTo(7.5f, 8f); lineTo(14.5f, 8f)
        moveTo(7.5f, 11.5f); lineTo(11f, 11.5f)
        moveTo(19.5f, 12.5f); lineTo(21f, 14f); lineTo(15f, 20f); lineTo(13f, 20.5f); lineTo(13.5f, 18.5f); close()
    }

    val Duplicate = lineIcon("duplicate", 1.7f) {
        moveTo(8f, 8f); lineTo(20f, 8f); lineTo(20f, 20f); lineTo(8f, 20f); close()
        moveTo(16f, 8f); lineTo(16f, 4f); lineTo(4f, 4f); lineTo(4f, 16f); lineTo(8f, 16f)
        moveTo(14f, 11f); lineTo(14f, 17f)
        moveTo(11f, 14f); lineTo(17f, 14f)
    }

    /** Rename: a text cursor in a box. */
    val Rename = lineIcon("rename", 1.7f) {
        moveTo(3f, 8f); lineTo(21f, 8f); lineTo(21f, 16f); lineTo(3f, 16f); close()
        moveTo(14f, 5f); lineTo(14f, 19f)
        moveTo(12f, 5f); lineTo(16f, 5f)
        moveTo(12f, 19f); lineTo(16f, 19f)
    }

    /** Color: a drop of paint. */
    val Palette = lineIcon("palette", 1.7f) {
        moveTo(12f, 3.5f)
        lineTo(17.5f, 11f)
        arcTo(6f, 6f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 6.5f, y1 = 11f)
        close()
    }

    /** Save as: a floppy disk, the same drawing as the save symbol. */
    val SaveAs = lineIcon("save_as", 1.7f) {
        moveTo(4f, 4f); lineTo(17f, 4f); lineTo(20f, 7f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(8f, 4f); lineTo(8f, 9f); lineTo(15f, 9f); lineTo(15f, 4f)
        moveTo(12f, 12.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 17.5f)
        arcTo(2.5f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 12.5f)
    }

    /** Bake (handoff item 249): layers pressed into one. Sliver's own drawing. */
    val Bake = lineIcon("bake", 1.7f) {
        moveTo(12f, 3.5f); lineTo(20f, 8f); lineTo(12f, 12.5f); lineTo(4f, 8f); close()
        moveTo(4f, 12.5f); lineTo(12f, 17f); lineTo(20f, 12.5f)
        moveTo(4f, 20.5f); lineTo(20f, 20.5f)
    }

    /** Check mark inside the badge on picked tiles (item 48). */
    val Check = lineIcon("check", 2.4f) {
        moveTo(6f, 12.5f); lineTo(10f, 16.5f); lineTo(18f, 8f)
    }

    /** Select, in the 3-dot menus. */
    val Select = lineIcon("select", 1.7f) {
        moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(8f, 12f); lineTo(11f, 15f); lineTo(16.5f, 9f)
    }

    /** Refresh, in the 3-dot menu: most of a circle, ending in an arrowhead. Sliver's own drawing. */
    val Refresh = lineIcon("refresh", 1.8f) {
        moveTo(19f, 12f)
        arcTo(7f, 7f, 0f, true, true, 16.95f, 7.05f)
        moveTo(17f, 3.4f); lineTo(17f, 7.1f); lineTo(13.3f, 7.1f)
    }

    /** Sort, in the 3-dot menu: lines getting shorter. */
    val Sort = lineIcon("sort", 1.8f) {
        moveTo(4f, 7f); lineTo(20f, 7f)
        moveTo(4f, 12f); lineTo(15f, 12f)
        moveTo(4f, 17f); lineTo(10f, 17f)
    }
}
