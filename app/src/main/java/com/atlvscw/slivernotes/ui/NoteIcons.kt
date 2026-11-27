package com.atlvscw.slivernotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Sliver's own line icons for the note's top bar and toolbar (items 74, 75; sheet 06a), on a
 * 24 x 24 grid and tinted where they are used. Kept apart from [SliverIcons] so the home icons
 * stay exactly as they are.
 */
object NoteIcons {
    private fun lineIcon(name: String, width: Float = 1.8f, draw: PathBuilder.() -> Unit): ImageVector =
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

    /** An icon from SVG path data on the 24 x 24 grid, filled. */
    private fun pathIcon(name: String, data: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(pathData = addPathNodes(data), fill = SolidColor(Color.Black))
        }.build()

    /** Read mode: an open book, a page on each side. */
    val ReadMode = lineIcon("read_mode") {
        moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 19f); lineTo(3f, 19f); close()
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(14.5f, 9f); lineTo(18.5f, 9f)
        moveTo(14.5f, 12f); lineTo(18.5f, 12f)
        moveTo(14.5f, 15f); lineTo(18.5f, 15f)
    }

    /** Page panel: two pages, one behind the other. */
    val PagePanel = lineIcon("page_panel") {
        moveTo(9f, 3f); lineTo(15f, 3f); lineTo(19f, 7f); lineTo(19f, 18f); lineTo(9f, 18f); close()
        moveTo(15f, 3f); lineTo(15f, 7f); lineTo(19f, 7f)
        moveTo(6f, 6f); lineTo(6f, 21f); lineTo(16f, 21f)
    }

    /** Full screen: four corners pointing out. */
    val FullScreen = lineIcon("full_screen", 2f) {
        moveTo(5f, 9f); lineTo(5f, 5f); lineTo(9f, 5f)
        moveTo(15f, 5f); lineTo(19f, 5f); lineTo(19f, 9f)
        moveTo(19f, 15f); lineTo(19f, 19f); lineTo(15f, 19f)
        moveTo(9f, 19f); lineTo(5f, 19f); lineTo(5f, 15f)
    }

    /** Exit full screen: four corners pointing in. */
    val ExitFullScreen = lineIcon("exit_full_screen", 2f) {
        moveTo(5f, 9f); lineTo(9f, 9f); lineTo(9f, 5f)
        moveTo(15f, 5f); lineTo(15f, 9f); lineTo(19f, 9f)
        moveTo(19f, 15f); lineTo(15f, 15f); lineTo(15f, 19f)
        moveTo(9f, 19f); lineTo(9f, 15f); lineTo(5f, 15f)
    }

    /** Straighten lines: a straight line between two small squares. */
    val Straighten = lineIcon("straighten") {
        moveTo(7.5f, 16.5f); lineTo(16.5f, 7.5f)
        moveTo(4f, 17f); lineTo(7f, 17f); lineTo(7f, 20f); lineTo(4f, 20f); close()
        moveTo(17f, 4f); lineTo(20f, 4f); lineTo(20f, 7f); lineTo(17f, 7f); close()
    }

    /** Keyboard: a key board with rows of keys and a space bar. */
    val Keyboard = lineIcon("keyboard", 1.6f) {
        moveTo(2.5f, 6f); lineTo(21.5f, 6f); lineTo(21.5f, 18f); lineTo(2.5f, 18f); close()
        for (x in listOf(6f, 9f, 12f, 15f, 18f)) {
            moveTo(x, 9.5f); lineTo(x + 0.01f, 9.5f)
            moveTo(x, 12.5f); lineTo(x + 0.01f, 12.5f)
        }
        moveTo(8f, 15.2f); lineTo(16f, 15.2f)
    }

    /**
     * Pen: the prototype's nib (the designer), the open source Material Design Icon
     * "fountain-pen-tip" (Apache License 2.0), filled, so it can show the pen's color.
     */
    val Pen = pathIcon(
        "pen",
        "m15.54 3.5 4.96 4.97-1.43 1.41-4.95-4.95zM3.5 19.78l6.5-6.47c-.1-.31-.03-.7.23-.96.39-.39 1.03-.39 1.42 0" +
            " .39.4.39 1.03 0 1.42-.26.26-.65.33-.96.23l-6.47 6.5 10.61-3.55 3.53-6.36-4.94-4.95-6.37 3.53z",
    )

    /**
     * The Pen's outline (the designer, mocked and approved): the same shape as [Pen], stroked
     * only, drawn under the Pen so the icon shows on the dark toolbar and the purple circle
     * whatever the pen's color. 1.2 wide, so 0.6 shows outside the shape.
     */
    val PenOutline: ImageVector =
        ImageVector.Builder("pen_outline", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = addPathNodes(
                    "m15.54 3.5 4.96 4.97-1.43 1.41-4.95-4.95zM3.5 19.78l6.5-6.47c-.1-.31-.03-.7.23-.96.39-.39 1.03-.39 1.42 0" +
                        " .39.4.39 1.03 0 1.42-.26.26-.65.33-.96.23l-6.47 6.5 10.61-3.55 3.53-6.36-4.94-4.95-6.37 3.53z",
                ),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.2f,
                strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
            )
        }.build()

    /** Highlighter: a chisel tip marker, filled, so it can show its color. */
    val Highlighter = solidIcon("highlighter") {
        moveTo(15f, 3f); lineTo(21f, 9f); lineTo(12f, 18f); lineTo(6f, 12f); close()
        moveTo(5f, 13f); lineTo(11f, 19f); lineTo(9f, 21f); lineTo(3f, 21f); lineTo(3f, 15f); close()
    }

    /**
     * The Highlighter's outline (the designer, built 2026-11-25): the same shape as [Highlighter],
     * stroked only, drawn under it as [PenOutline] is under the Pen, so the icon shows on the dark
     * toolbar whatever the Highlighter's color.
     */
    val HighlighterOutline: ImageVector =
        ImageVector.Builder("highlighter_outline", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = addPathNodes("M15 3L21 9L12 18L6 12ZM5 13L11 19L9 21L3 21L3 15Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.2f,
                strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
            )
        }.build()

    /**
     * Eraser: the prototype's (the designer), the open source Material Design Icon "eraser"
     * (Apache License 2.0), filled.
     */
    val Eraser = pathIcon(
        "eraser",
        "m16.24 3.56 4.95 4.94c.78.79.78 2.05 0 2.84L12 20.53a4.01 4.01 0 0 1-5.66 0L2.81 17c-.78-.79-.78-2.05 0-2.84" +
            "l10.6-10.6c.79-.78 2.05-.78 2.83 0M4.22 15.58l3.54 3.53c.78.79 2.04.79 2.83 0l3.53-3.53-4.95-4.95z",
    )

    /**
     * Width and color (the designer, mocked and approved): three lines, thin to thick, beside an
     * outlined paint palette with four paint dots. Drawn from the mock's 28 x 24 drawing, made
     * 6/7 as large and set in the middle of the 24 x 24 grid.
     */
    val WidthColor: ImageVector = run {
        val k = 24f / 28f
        val oy = (24f - 24f * k) / 2f
        fun x(v: Float) = v * k
        fun y(v: Float) = v * k + oy
        ImageVector.Builder("width_color", 24.dp, 24.dp, 24f, 24f).apply {
            for ((ly, w) in listOf(7f to 0.9f, 12f to 1.8f, 17.6f to 3f)) {
                path(stroke = SolidColor(Color.Black), strokeLineWidth = w * k, strokeLineCap = StrokeCap.Round) {
                    moveTo(x(2f), y(ly)); lineTo(x(11f), y(ly))
                }
            }
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.2f * k, strokeLineJoin = StrokeJoin.Round) {
                moveTo(x(21f), y(5.8f))
                curveTo(x(16.6f), y(5.8f), x(14f), y(8.9f), x(14f), y(12.2f))
                curveTo(x(14f), y(15.8f), x(16.9f), y(18.2f), x(19.8f), y(18.2f))
                curveTo(x(21f), y(18.2f), x(21.3f), y(17.4f), x(20.9f), y(16.6f))
                curveTo(x(20.5f), y(15.7f), x(21f), y(14.8f), x(22f), y(14.8f))
                lineTo(x(23.9f), y(14.8f))
                curveTo(x(25.6f), y(14.8f), x(26.6f), y(13.6f), x(26.6f), y(11.8f))
                curveTo(x(26.6f), y(8.4f), x(24.1f), y(5.8f), x(21f), y(5.8f))
                close()
            }
            for ((cx, cy) in listOf(17.1f to 11.9f, 18.9f to 8.8f, 22.4f to 8.6f, 24.4f to 11.4f)) {
                path(fill = SolidColor(Color.Black)) {
                    val r = 1f * k
                    moveTo(x(cx) - r, y(cy))
                    arcTo(r, r, 0f, true, true, x(cx) + r, y(cy))
                    arcTo(r, r, 0f, true, true, x(cx) - r, y(cy))
                    close()
                }
            }
        }.build()
    }

    /** The lasso panel's Rectangle mode: a dashed square with a plus at its corner (prototype "selection-drag"). */
    val SelectRect = pathIcon(
        "select_rect",
        "M14 17h3v-3h2v3h3v2h-3v3h-2v-3h-3zm-2 0v2H9v-2zm-5 0v2H3v-4h2v2zm-4-4v-3h2v3zm0-5V4h4v2H5v2zm6-4h3v2H9zm6 0h4v4h-2V6h-2zm4 6v2h-2v-2z",
    )

    /** Lasso: a loose loop with a tail. */
    val Lasso = lineIcon("lasso") {
        moveTo(12f, 4f)
        curveTo(17f, 4f, 21f, 6.5f, 21f, 9.5f)
        curveTo(21f, 12.5f, 17f, 15f, 12f, 15f)
        curveTo(7f, 15f, 3f, 12.5f, 3f, 9.5f)
        curveTo(3f, 6.5f, 7f, 4f, 12f, 4f)
        moveTo(8f, 14f)
        curveTo(6f, 16f, 7f, 19f, 10f, 18.5f)
        curveTo(12f, 18f, 12f, 21f, 9f, 21f)
    }

    /**
     * Tape (item 75, sheet 17b, prototype B42): Sliver's own short horizontal strip of tape with
     * three torn teeth at each end, outline only, 1.6 wide with round joins, so the button's own
     * color shows inside. The exact path from the master.
     */
    val Tape = ImageVector.Builder("tape", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            pathData = addPathNodes(
                "M2 7 L22 7 L19.8 8.67 L22 10.33 L19.8 12 L22 13.67 L19.8 15.33 L22 17 " +
                    "L2 17 L4.2 15.33 L2 13.67 L4.2 12 L2 10.33 L4.2 8.67 Z",
            ),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

    /** Undo: an arrow curving back to the left. */
    val Undo = lineIcon("undo", 2f) {
        moveTo(8f, 6f); lineTo(4f, 10f); lineTo(8f, 14f)
        moveTo(4f, 10f); lineTo(14f, 10f)
        curveTo(17.5f, 10f, 20f, 12.5f, 20f, 15f)
        curveTo(20f, 17f, 19f, 18.5f, 18f, 19f)
    }

    /** Redo: the Undo arrow turned the other way. */
    val Redo = lineIcon("redo", 2f) {
        moveTo(16f, 6f); lineTo(20f, 10f); lineTo(16f, 14f)
        moveTo(20f, 10f); lineTo(10f, 10f)
        curveTo(6.5f, 10f, 4f, 12.5f, 4f, 15f)
        curveTo(4f, 17f, 5f, 18.5f, 6f, 19f)
    }

    /** Page lock: a padlock. */
    val PageLock = lineIcon("page_lock") {
        moveTo(5f, 11f); lineTo(19f, 11f); lineTo(19f, 21f); lineTo(5f, 21f); close()
        moveTo(8f, 11f); lineTo(8f, 7.5f)
        curveTo(8f, 5f, 9.8f, 3f, 12f, 3f)
        curveTo(14.2f, 3f, 16f, 5f, 16f, 7.5f)
        lineTo(16f, 11f)
        moveTo(12f, 15f); lineTo(12f, 17f)
    }

    /**
     * Laser pointer and Finger drawing use the same shapes as the app prototype (the designer:
     * Pen, Eraser and these two should look like the prototype's): the open source Material Design Icons
     * "laser-pointer" and "gesture-tap" (Apache License 2.0), filled.
     */
    val Laser = pathIcon(
        "laser",
        "m9 13-4 3c-1 .88-1.14 2.12-1 3 .13 1 .91 2.22 2 2.68 1.57.67 3.09.22 4.04-.76L19 13c1.86-1.38 1-4-1-4h-6l7.46-4.39" +
            "c.44-.32.62-.79.6-1.24C20 2.67 19.46 2 18.6 2h-.06c-.35 0-.68.11-.98.29L5 9c-.81.46-1.06 1.24-1 2 .05 1.03.74 2 2 2" +
            "m-1 5.5a2.5 2.5 0 0 1 5 0 2.5 2.5 0 0 1-5 0",
    )

    /**
     * The Stickers button (the designer, picked from the mocks as number 24): a burst-edged
     * sticker with a face sticking its tongue out to the right. Sliver's own drawing.
     */
    val Stickers = lineIcon("stickers", 1.6f) {
        moveTo(12.0f, 2.4f); lineTo(14.4f, 4.5f); lineTo(17.6f, 4.2f); lineTo(18.4f, 7.4f); lineTo(21.1f, 9.0f)
        lineTo(19.9f, 12.0f); lineTo(21.1f, 15.0f); lineTo(18.4f, 16.6f); lineTo(17.6f, 19.8f); lineTo(14.4f, 19.5f)
        lineTo(12.0f, 21.6f); lineTo(9.6f, 19.5f); lineTo(6.4f, 19.8f); lineTo(5.6f, 16.6f); lineTo(2.9f, 15.0f)
        lineTo(4.1f, 12.0f); lineTo(2.9f, 9.0f); lineTo(5.6f, 7.4f); lineTo(6.4f, 4.2f); lineTo(9.6f, 4.5f); close()
        // The eyes: two round dots (a line this short is a dot with round ends).
        moveTo(9.5f, 9.9f); lineTo(9.5f, 10.1f)
        moveTo(14.5f, 9.9f); lineTo(14.5f, 10.1f)
        // The smile, and the tongue off to the right.
        moveTo(8.6f, 12.8f); curveToRelative(1.6f, 2.2f, 5.2f, 2.2f, 6.8f, 0f)
        moveTo(12.4f, 14.4f); lineToRelative(0.5f, 1.3f); arcToRelative(1.06f, 1.06f, 0f, false, false, 2f, -0.7f); lineToRelative(-0.5f, -1.3f)
    }

    /** The calculator button (handoff item 362): Material Design Icons "calculator" (Apache License 2.0). */
    val Calculator = pathIcon(
        "calculator",
        "M7 2h10a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2m0 2v4h10V4H7m0 6v2h2v-2H7m4 0v2h2v-2h-2" +
            "m4 0v2h2v-2h-2m-8 4v2h2v-2H7m4 0v2h2v-2h-2m4 0v4h2v-4h-2m-8 4v2h2v-2H7m4 0v2h2v-2h-2z",
    )

    val Finger = pathIcon(
        "finger",
        "M10 9a1 1 0 0 1 1-1 1 1 0 0 1 1 1v4.47l1.21.13 4.94 2.19c.53.24.85.77.85 1.35v4.36c-.03.82-.68 1.47-1.5 1.5H11" +
            "c-.38 0-.74-.15-1-.43l-4.9-4.2.74-.77c.19-.21.46-.32.74-.32h.22L10 19zm1-4a4 4 0 0 1 4 4c0 1.5-.8 2.77-2 3.46v-1.22" +
            "c.61-.55 1-1.35 1-2.24a3 3 0 0 0-3-3 3 3 0 0 0-3 3c0 .89.39 1.69 1 2.24v1.22C7.8 11.77 7 10.5 7 9a4 4 0 0 1 4-4",
    )

    /** Customize toolbar: three squares and a plus. */
    val Customize = lineIcon("customize") {
        moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close()
        moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
        moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close()
        moveTo(17f, 14f); lineTo(17f, 20f)
        moveTo(14f, 17f); lineTo(20f, 17f)
    }
}
