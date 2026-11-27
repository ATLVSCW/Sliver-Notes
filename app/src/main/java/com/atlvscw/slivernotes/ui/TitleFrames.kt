package com.atlvscw.slivernotes.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.PathParser

/**
 * The title frames of a folder's cover (the designer; handoff items 465 to 472): line work drawn
 * around the folder's name in the name's own color, never filled unless Fill is on, and then
 * filled in the color picked for it. The designer picked these fourteen from the sheets "Sliver Notes Title
 * Panels Sheet 1" (their numbers there are in each frame's comment).
 *
 * Each frame is drawn on a sheet 150 wide with the name's middle at (75, 100), in SVG path
 * words, and scaled to the cover's width. This file is written by a script from those sheets;
 * the shapes are original drawings.
 */
internal class TitleFrame(
    val id: String,
    val name: String,
    /** How much of the cover's width the name may take inside this frame. */
    val nameWidth: Float,
    private val lineWork: List<Triple<String, Float, Boolean>>,
    private val fillWork: List<String>,
) {
    /** The lines: a path, its line width (0 for a filled piece), and whether it is the lower mirror. */
    val lines: List<Triple<Path, Float, Boolean>> by lazy { lineWork.map { Triple(PathParser().parsePathString(it.first).toPath(), it.second, it.third) } }

    /** What Fill fills in. */
    val fills: List<Path> by lazy { fillWork.map { PathParser().parsePathString(it).toPath() } }
}

internal object TitleFrames {
    /** No panel at all: only the name on the cover. */
    const val NONE = "none"

    /** The soft dark band every picture cover had before title frames. */
    const val SOFT = "soft"

    /** The creamy white Fill starts with (the designer). */
    val CREAM = 0xFFF3EDDC.toInt()

    fun find(id: String?): TitleFrame? = ALL.firstOrNull { it.id == id }

    /**
     * Draws [frame] across this cover: its middle at ([size].width / 2, [middleY]), [stretch]
     * times as tall for a name of more than one line. The lines are [line]; [fill], when there
     * is one, is laid under them.
     */
    fun DrawScope.drawTitleFrame(frame: TitleFrame, line: Color, fill: Color?, middleY: Float = size.height / 2f, stretch: Float = 1f) {
        val k = size.width / 150f
        translate(size.width / 2f - 75f * k, middleY - 100f * k * stretch) {
            scale(k, k * stretch, pivot = Offset.Zero) {
                if (fill != null) for (path in frame.fills) drawPath(path, fill)
                for ((path, width, mirrored) in frame.lines) {
                    if (mirrored) {
                        scale(1f, -1f, pivot = Offset(75f, 100f)) { piece(path, width, line) }
                    } else {
                        piece(path, width, line)
                    }
                }
            }
        }
    }

    private fun DrawScope.piece(path: Path, width: Float, line: Color) {
        if (width > 0f) {
            drawPath(path, line, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawPath(path, line)
        }
    }

    val ALL: List<TitleFrame> = listOf(
        // Sheet number 1.
        TitleFrame(
            "band", "Band", 0.82f,
            listOf(
                Triple("M0,82 H150 M0,118 H150", 1.4f, false),
            ),
            listOf(
                "M0,82 H150 V118 H0 Z",
            ),
        ),
        // Sheet number 3.
        TitleFrame(
            "plate", "Plate", 0.62f,
            listOf(
                Triple("M26,80 H124 A8,8 0 0 1 132,88 V112 A8,8 0 0 1 124,120 H26 A8,8 0 0 1 18,112 V88 A8,8 0 0 1 26,80 Z", 1.4f, false),
            ),
            listOf(
                "M26,80 H124 A8,8 0 0 1 132,88 V112 A8,8 0 0 1 124,120 H26 A8,8 0 0 1 18,112 V88 A8,8 0 0 1 26,80 Z",
            ),
        ),
        // Sheet number 4.
        TitleFrame(
            "pill", "Pill", 0.62f,
            listOf(
                Triple("M32,82 H118 A18,18 0 0 1 136,100 V100 A18,18 0 0 1 118,118 H32 A18,18 0 0 1 14,100 V100 A18,18 0 0 1 32,82 Z", 1.4f, false),
            ),
            listOf(
                "M32,82 H118 A18,18 0 0 1 136,100 V100 A18,18 0 0 1 118,118 H32 A18,18 0 0 1 14,100 V100 A18,18 0 0 1 32,82 Z",
            ),
        ),
        // Sheet number 5.
        TitleFrame(
            "oval", "Oval", 0.6f,
            listOf(
                Triple("M11,100 A64,26 0 1 0 139,100 A64,26 0 1 0 11,100 Z", 1.4f, false),
            ),
            listOf(
                "M11,100 A64,26 0 1 0 139,100 A64,26 0 1 0 11,100 Z",
            ),
        ),
        // Sheet number 6.
        TitleFrame(
            "ribbon", "Ribbon", 0.66f,
            listOf(
                Triple("M4,84 H146 L136,100 L146,116 H4 L14,100 Z", 1.4f, false),
            ),
            listOf(
                "M4,84 H146 L136,100 L146,116 H4 L14,100 Z",
            ),
        ),
        // Sheet number 7.
        TitleFrame(
            "folded", "Folded ribbon", 0.62f,
            listOf(
                Triple("M18,82 H132 V116 H18 Z", 1.4f, false),
                Triple("M18,90 H4 L12,107 L4,124 H26 V116 M18,116 L26,124 M132,90 H146 L138,107 L146,124 H124 V116 M132,116 L124,124", 1.4f, false),
            ),
            listOf(
                "M18,90 H4 L12,107 L4,124 H26 V116 Z M132,90 H146 L138,107 L146,124 H124 V116 Z",
                "M18,82 H132 V116 H18 Z",
            ),
        ),
        // Sheet number 8.
        TitleFrame(
            "tag", "Tag", 0.62f,
            listOf(
                Triple("M22,82 H128 L146,100 L128,118 H22 L4,100 Z", 1.4f, false),
            ),
            listOf(
                "M22,82 H128 L146,100 L128,118 H22 L4,100 Z",
            ),
        ),
        // Sheet number 9.
        TitleFrame(
            "cut", "Cut corners", 0.64f,
            listOf(
                Triple("M24,80 H126 L134,88 V112 L126,120 H24 L16,112 V88 Z", 1.4f, false),
            ),
            listOf(
                "M24,80 H126 L134,88 V112 L126,120 H24 L16,112 V88 Z",
            ),
        ),
        // Sheet number 12.
        TitleFrame(
            "ticket", "Ticket", 0.64f,
            listOf(
                Triple("M24,80 H126 A10,10 0 0 0 136,90 V110 A10,10 0 0 0 126,120 H24 A10,10 0 0 0 14,110 V90 A10,10 0 0 0 24,80 Z", 1.4f, false),
            ),
            listOf(
                "M24,80 H126 A10,10 0 0 0 136,90 V110 A10,10 0 0 0 126,120 H24 A10,10 0 0 0 14,110 V90 A10,10 0 0 0 24,80 Z",
            ),
        ),
        // Sheet number 14.
        TitleFrame(
            "diamond", "Diamond", 0.5f,
            listOf(
                Triple("M75,70 L146,100 L75,130 L4,100 Z", 1.4f, false),
            ),
            listOf(
                "M75,70 L146,100 L75,130 L4,100 Z",
            ),
        ),
        // Sheet number 21.
        TitleFrame(
            "flourish", "Flourish", 0.6f,
            listOf(
                Triple("M34,84 C48,77 62,89 75,84 C88,89 102,77 116,84 M34,84 c-7,3 -11,-5 -5,-8 c5,-2 7,4 3,5 M116,84 c7,3 11,-5 5,-8 c-5,-2 -7,4 -3,5", 1.6f, false),
                Triple("M75,80 l3.5,4 l-3.5,4 l-3.5,-4 Z", 0.0f, false),
                Triple("M34,116 C48,123 62,111 75,116 C88,111 102,123 116,116 M34,116 c-7,-3 -11,5 -5,8 c5,2 7,-4 3,-5 M116,116 c7,-3 11,5 5,8 c-5,2 -7,-4 -3,-5", 1.6f, false),
                Triple("M75,112 l3.5,4 l-3.5,4 l-3.5,-4 Z", 0.0f, false),
            ),
            listOf(
                "M34,80 H116 A8,8 0 0 1 124,88 V112 A8,8 0 0 1 116,120 H34 A8,8 0 0 1 26,112 V88 A8,8 0 0 1 34,80 Z",
            ),
        ),
        // Sheet number 24.
        TitleFrame(
            "looped", "Looped frame", 0.6f,
            listOf(
                Triple("M31,86 H119 M31,114 H119 M24,93 V107 M126,93 V107", 1.0f, false),
                Triple("M23.4,89 A3.6,3.6 0 1 0 30.6,89 A3.6,3.6 0 1 0 23.4,89 Z", 1.0f, false),
                Triple("M119.4,89 A3.6,3.6 0 1 0 126.6,89 A3.6,3.6 0 1 0 119.4,89 Z", 1.0f, false),
                Triple("M23.4,111 A3.6,3.6 0 1 0 30.6,111 A3.6,3.6 0 1 0 23.4,111 Z", 1.0f, false),
                Triple("M119.4,111 A3.6,3.6 0 1 0 126.6,111 A3.6,3.6 0 1 0 119.4,111 Z", 1.0f, false),
            ),
            listOf(
                "M24,82 H126 A4,4 0 0 1 130,86 V114 A4,4 0 0 1 126,118 H24 A4,4 0 0 1 20,114 V86 A4,4 0 0 1 24,82 Z",
            ),
        ),
        // Sheet number 36.
        TitleFrame(
            "crest", "Scroll crest", 0.56f,
            listOf(
                Triple("M75,78 C68,78 64,81 58,81 L30,81 C30,86 26,89 21,89 C17,93 17,107 21,111 C26,111 30,114 30,119 L58,119 C64,119 68,122 75,122", 1.5f, false),
                Triple("M 75.0,78.0 C 82.0,78.0 86.0,81.0 92.0,81.0 L 120.0,81.0 C 120.0,86.0 124.0,89.0 129.0,89.0 C 133.0,93.0 133.0,107.0 129.0,111.0 C 124.0,111.0 120.0,114.0 120.0,119.0 L 92.0,119.0 C 86.0,119.0 82.0,122.0 75.0,122.0", 1.5f, false),
                Triple("M75,82 C69,82 65,85 58,85 L34,85 C33,89 30,92 25,93 C22.5,96 22.5,104 25,107 C30,108 33,111 34,115 L58,115 C65,115 69,118 75,118", 0.8f, false),
                Triple("M 75.0,82.0 C 81.0,82.0 85.0,85.0 92.0,85.0 L 116.0,85.0 C 117.0,89.0 120.0,92.0 125.0,93.0 C 127.5,96.0 127.5,104.0 125.0,107.0 C 120.0,108.0 117.0,111.0 116.0,115.0 L 92.0,115.0 C 85.0,115.0 81.0,118.0 75.0,118.0", 0.8f, false),
                Triple("M75.0,77.0 Q78.2,72.0 75.0,66.0 Q71.8,72.0 75.0,77.0 Z", 0.0f, false),
                Triple("M75.0,78.0 Q74.1,73.7 69.1,72.6 Q70.6,77.5 75.0,78.0 Z", 0.0f, false),
                Triple("M75.0,78.0 Q79.4,77.5 80.9,72.6 Q75.9,73.7 75.0,78.0 Z", 0.0f, false),
                Triple("M72,79.0 C66,80.0 62,73.0 57,74.0 L57.0,74.0 L56.2,74.5 L55.5,75.2 L55.0,75.9 L54.7,76.8 L54.6,77.7 L54.6,78.5 L54.9,79.3 L55.3,80.0 L55.9,80.6 L56.5,81.0 L57.2,81.3 L57.9,81.4 L58.6,81.4 L59.3,81.2 L59.9,80.8 L60.3,80.4 L60.7,79.9 L60.9,79.3 L61.0,78.8 L61.0,78.2 L60.8,77.7 L60.6,77.2 L60.2,76.9 L59.8,76.6 L59.4,76.4 L59.0,76.4 L58.6,76.4 L58.2,76.5 L57.9,76.7 L57.7,77.0 L57.5,77.3 L57.4,77.5 L57.4,77.8 L57.4,78.1 L57.5,78.3 L57.7,78.5", 1.2f, false),
                Triple("M 78.0,79.0 C 84.0,80.0 88.0,73.0 93.0,74.0 L 93.0,74.0 L 93.8,74.5 L 94.5,75.2 L 95.0,75.9 L 95.3,76.8 L 95.4,77.7 L 95.4,78.5 L 95.1,79.3 L 94.7,80.0 L 94.1,80.6 L 93.5,81.0 L 92.8,81.3 L 92.1,81.4 L 91.4,81.4 L 90.7,81.2 L 90.1,80.8 L 89.7,80.4 L 89.3,79.9 L 89.1,79.3 L 89.0,78.8 L 89.0,78.2 L 89.2,77.7 L 89.4,77.2 L 89.8,76.9 L 90.2,76.6 L 90.6,76.4 L 91.0,76.4 L 91.4,76.4 L 91.8,76.5 L 92.1,76.7 L 92.3,77.0 L 92.5,77.3 L 92.6,77.5 L 92.6,77.8 L 92.6,78.1 L 92.5,78.3 L 92.3,78.5", 1.2f, false),
                Triple("M73.4,80.5 A1.6,1.6 0 1 0 76.6,80.5 A1.6,1.6 0 1 0 73.4,80.5 Z", 0.0f, false),
                Triple("M75.0,77.0 Q78.2,72.0 75.0,66.0 Q71.8,72.0 75.0,77.0 Z", 0.0f, true),
                Triple("M75.0,78.0 Q74.1,73.7 69.1,72.6 Q70.6,77.5 75.0,78.0 Z", 0.0f, true),
                Triple("M75.0,78.0 Q79.4,77.5 80.9,72.6 Q75.9,73.7 75.0,78.0 Z", 0.0f, true),
                Triple("M72,79.0 C66,80.0 62,73.0 57,74.0 L57.0,74.0 L56.2,74.5 L55.5,75.2 L55.0,75.9 L54.7,76.8 L54.6,77.7 L54.6,78.5 L54.9,79.3 L55.3,80.0 L55.9,80.6 L56.5,81.0 L57.2,81.3 L57.9,81.4 L58.6,81.4 L59.3,81.2 L59.9,80.8 L60.3,80.4 L60.7,79.9 L60.9,79.3 L61.0,78.8 L61.0,78.2 L60.8,77.7 L60.6,77.2 L60.2,76.9 L59.8,76.6 L59.4,76.4 L59.0,76.4 L58.6,76.4 L58.2,76.5 L57.9,76.7 L57.7,77.0 L57.5,77.3 L57.4,77.5 L57.4,77.8 L57.4,78.1 L57.5,78.3 L57.7,78.5", 1.2f, true),
                Triple("M 78.0,79.0 C 84.0,80.0 88.0,73.0 93.0,74.0 L 93.0,74.0 L 93.8,74.5 L 94.5,75.2 L 95.0,75.9 L 95.3,76.8 L 95.4,77.7 L 95.4,78.5 L 95.1,79.3 L 94.7,80.0 L 94.1,80.6 L 93.5,81.0 L 92.8,81.3 L 92.1,81.4 L 91.4,81.4 L 90.7,81.2 L 90.1,80.8 L 89.7,80.4 L 89.3,79.9 L 89.1,79.3 L 89.0,78.8 L 89.0,78.2 L 89.2,77.7 L 89.4,77.2 L 89.8,76.9 L 90.2,76.6 L 90.6,76.4 L 91.0,76.4 L 91.4,76.4 L 91.8,76.5 L 92.1,76.7 L 92.3,77.0 L 92.5,77.3 L 92.6,77.5 L 92.6,77.8 L 92.6,78.1 L 92.5,78.3 L 92.3,78.5", 1.2f, true),
                Triple("M73.4,80.5 A1.6,1.6 0 1 0 76.6,80.5 A1.6,1.6 0 1 0 73.4,80.5 Z", 0.0f, true),
                Triple("M17.5,100.0 Q14.3,97.6 10.5,100.0 Q14.3,102.4 17.5,100.0 Z", 0.0f, false),
                Triple("M132.5,100.0 Q135.7,102.4 139.5,100.0 Q135.7,97.6 132.5,100.0 Z", 0.0f, false),
                Triple("M59,113 L70,113 M80,113 L91,113", 0.9f, false),
                Triple("M75,110.4 L78,113 L75,115.6 L72,113 Z", 0.0f, false),
                Triple("M55.5,113 A1,1 0 1 0 57.5,113 A1,1 0 1 0 55.5,113 Z", 0.0f, false),
                Triple("M92.5,113 A1,1 0 1 0 94.5,113 A1,1 0 1 0 92.5,113 Z", 0.0f, false),
            ),
            listOf(
                "M75,78 C68,78 64,81 58,81 L30,81 C30,86 26,89 21,89 C17,93 17,107 21,111 C26,111 30,114 30,119 L58,119 C64,119 68,122 75,122 Z",
                "M 75.0,78 C 82.0,78 86.0,81 92.0,81 L 120.0,81 C 120.0,86 124.0,89 129.0,89 C 133.0,93 133.0,107 129.0,111 C 124.0,111 120.0,114 120.0,119 L 92.0,119 C 86.0,119 82.0,122 75.0,122 Z",
            ),
        ),
        // Sheet number 37.
        TitleFrame(
            "scrolls", "Corner scrolls", 0.56f,
            listOf(
                Triple("M 75.0,78.0 Q 52.0,78.0 34.0,82.0 L 34.0,82.0 L 32.2,80.8 L 30.2,80.1 L 28.2,79.9 L 26.2,80.2 L 24.4,81.0 L 22.8,82.1 L 21.6,83.5 L 20.8,85.1 L 20.3,86.8 L 20.4,88.5 L 20.7,90.1 L 21.5,91.6 L 22.5,92.7 L 23.8,93.6 L 25.2,94.2 L 26.6,94.4 L 27.9,94.2 L 29.2,93.7 L 30.3,93.0 L 31.1,92.1 L 31.7,91.1 L 32.0,90.0 L 32.0,88.9 L 31.7,87.8 L 31.3,86.9 L 30.6,86.2 L 29.9,85.7 L 29.1,85.4 L 28.3,85.3 L 27.5,85.4 L 26.8,85.7 L 26.3,86.1 L 25.9,86.6 L 25.7,87.2 L 25.6,87.7 L 25.7,88.2", 1.5f, false),
                Triple("M 75.0,122.0 Q 52.0,122.0 34.0,118.0 L 34.0,118.0 L 32.2,119.2 L 30.2,119.9 L 28.2,120.1 L 26.2,119.8 L 24.4,119.0 L 22.8,117.9 L 21.6,116.5 L 20.8,114.9 L 20.3,113.2 L 20.4,111.5 L 20.7,109.9 L 21.5,108.4 L 22.5,107.3 L 23.8,106.4 L 25.2,105.8 L 26.6,105.6 L 27.9,105.8 L 29.2,106.3 L 30.3,107.0 L 31.1,107.9 L 31.7,108.9 L 32.0,110.0 L 32.0,111.1 L 31.7,112.2 L 31.3,113.1 L 30.6,113.8 L 29.9,114.3 L 29.1,114.6 L 28.3,114.7 L 27.5,114.6 L 26.8,114.3 L 26.3,113.9 L 25.9,113.4 L 25.7,112.8 L 25.6,112.3 L 25.7,111.8", 1.5f, false),
                Triple("M 75.0,78.0 Q 98.0,78.0 116.0,82.0 L 116.0,82.0 L 117.8,80.8 L 119.8,80.1 L 121.8,79.9 L 123.8,80.2 L 125.6,81.0 L 127.2,82.1 L 128.4,83.5 L 129.2,85.1 L 129.7,86.8 L 129.6,88.5 L 129.3,90.1 L 128.5,91.6 L 127.5,92.7 L 126.2,93.6 L 124.8,94.2 L 123.4,94.4 L 122.1,94.2 L 120.8,93.7 L 119.7,93.0 L 118.9,92.1 L 118.3,91.1 L 118.0,90.0 L 118.0,88.9 L 118.3,87.8 L 118.7,86.9 L 119.4,86.2 L 120.1,85.7 L 120.9,85.4 L 121.7,85.3 L 122.5,85.4 L 123.2,85.7 L 123.7,86.1 L 124.1,86.6 L 124.3,87.2 L 124.4,87.7 L 124.3,88.2", 1.5f, false),
                Triple("M 75.0,122.0 Q 98.0,122.0 116.0,118.0 L 116.0,118.0 L 117.8,119.2 L 119.8,119.9 L 121.8,120.1 L 123.8,119.8 L 125.6,119.0 L 127.2,117.9 L 128.4,116.5 L 129.2,114.9 L 129.7,113.2 L 129.6,111.5 L 129.3,109.9 L 128.5,108.4 L 127.5,107.3 L 126.2,106.4 L 124.8,105.8 L 123.4,105.6 L 122.1,105.8 L 120.8,106.3 L 119.7,107.0 L 118.9,107.9 L 118.3,108.9 L 118.0,110.0 L 118.0,111.1 L 118.3,112.2 L 118.7,113.1 L 119.4,113.8 L 120.1,114.3 L 120.9,114.6 L 121.7,114.7 L 122.5,114.6 L 123.2,114.3 L 123.7,113.9 L 124.1,113.4 L 124.3,112.8 L 124.4,112.3 L 124.3,111.8", 1.5f, false),
                Triple("M 75.0,82.5 Q 54.0,82.5 39.0,86.0", 0.8f, false),
                Triple("M 75.0,117.5 Q 54.0,117.5 39.0,114.0", 0.8f, false),
                Triple("M 75.0,82.5 Q 96.0,82.5 111.0,86.0", 0.8f, false),
                Triple("M 75.0,117.5 Q 96.0,117.5 111.0,114.0", 0.8f, false),
                Triple("M19,93 Q15,100 19,107", 1.2f, false),
                Triple("M 131.0,93.0 Q 135.0,100.0 131.0,107.0", 1.2f, false),
                Triple("M12,100 A1.5,1.5 0 1 0 15,100 A1.5,1.5 0 1 0 12,100 Z", 0.0f, false),
                Triple("M135,100 A1.5,1.5 0 1 0 138,100 A1.5,1.5 0 1 0 135,100 Z", 0.0f, false),
                Triple("M75.0,77.0 Q77.6,73.0 75.0,68.2 Q72.4,73.0 75.0,77.0 Z", 0.0f, false),
                Triple("M75.0,78.0 Q74.3,74.5 70.2,73.7 Q71.5,77.6 75.0,78.0 Z", 0.0f, false),
                Triple("M75.0,78.0 Q78.5,77.6 79.8,73.7 Q75.7,74.5 75.0,78.0 Z", 0.0f, false),
                Triple("M72,79.0 C66,80.0 62,73.0 57,74.0 L57.0,74.0 L56.2,74.5 L55.5,75.2 L55.0,75.9 L54.7,76.8 L54.6,77.7 L54.6,78.5 L54.9,79.3 L55.3,80.0 L55.9,80.6 L56.5,81.0 L57.2,81.3 L57.9,81.4 L58.6,81.4 L59.3,81.2 L59.9,80.8 L60.3,80.4 L60.7,79.9 L60.9,79.3 L61.0,78.8 L61.0,78.2 L60.8,77.7 L60.6,77.2 L60.2,76.9 L59.8,76.6 L59.4,76.4 L59.0,76.4 L58.6,76.4 L58.2,76.5 L57.9,76.7 L57.7,77.0 L57.5,77.3 L57.4,77.5 L57.4,77.8 L57.4,78.1 L57.5,78.3 L57.7,78.5", 1.2f, false),
                Triple("M 78.0,79.0 C 84.0,80.0 88.0,73.0 93.0,74.0 L 93.0,74.0 L 93.8,74.5 L 94.5,75.2 L 95.0,75.9 L 95.3,76.8 L 95.4,77.7 L 95.4,78.5 L 95.1,79.3 L 94.7,80.0 L 94.1,80.6 L 93.5,81.0 L 92.8,81.3 L 92.1,81.4 L 91.4,81.4 L 90.7,81.2 L 90.1,80.8 L 89.7,80.4 L 89.3,79.9 L 89.1,79.3 L 89.0,78.8 L 89.0,78.2 L 89.2,77.7 L 89.4,77.2 L 89.8,76.9 L 90.2,76.6 L 90.6,76.4 L 91.0,76.4 L 91.4,76.4 L 91.8,76.5 L 92.1,76.7 L 92.3,77.0 L 92.5,77.3 L 92.6,77.5 L 92.6,77.8 L 92.6,78.1 L 92.5,78.3 L 92.3,78.5", 1.2f, false),
                Triple("M73.4,80.5 A1.6,1.6 0 1 0 76.6,80.5 A1.6,1.6 0 1 0 73.4,80.5 Z", 0.0f, false),
                Triple("M75.0,77.0 Q77.6,73.0 75.0,68.2 Q72.4,73.0 75.0,77.0 Z", 0.0f, true),
                Triple("M75.0,78.0 Q74.3,74.5 70.2,73.7 Q71.5,77.6 75.0,78.0 Z", 0.0f, true),
                Triple("M75.0,78.0 Q78.5,77.6 79.8,73.7 Q75.7,74.5 75.0,78.0 Z", 0.0f, true),
                Triple("M72,79.0 C66,80.0 62,73.0 57,74.0 L57.0,74.0 L56.2,74.5 L55.5,75.2 L55.0,75.9 L54.7,76.8 L54.6,77.7 L54.6,78.5 L54.9,79.3 L55.3,80.0 L55.9,80.6 L56.5,81.0 L57.2,81.3 L57.9,81.4 L58.6,81.4 L59.3,81.2 L59.9,80.8 L60.3,80.4 L60.7,79.9 L60.9,79.3 L61.0,78.8 L61.0,78.2 L60.8,77.7 L60.6,77.2 L60.2,76.9 L59.8,76.6 L59.4,76.4 L59.0,76.4 L58.6,76.4 L58.2,76.5 L57.9,76.7 L57.7,77.0 L57.5,77.3 L57.4,77.5 L57.4,77.8 L57.4,78.1 L57.5,78.3 L57.7,78.5", 1.2f, true),
                Triple("M 78.0,79.0 C 84.0,80.0 88.0,73.0 93.0,74.0 L 93.0,74.0 L 93.8,74.5 L 94.5,75.2 L 95.0,75.9 L 95.3,76.8 L 95.4,77.7 L 95.4,78.5 L 95.1,79.3 L 94.7,80.0 L 94.1,80.6 L 93.5,81.0 L 92.8,81.3 L 92.1,81.4 L 91.4,81.4 L 90.7,81.2 L 90.1,80.8 L 89.7,80.4 L 89.3,79.9 L 89.1,79.3 L 89.0,78.8 L 89.0,78.2 L 89.2,77.7 L 89.4,77.2 L 89.8,76.9 L 90.2,76.6 L 90.6,76.4 L 91.0,76.4 L 91.4,76.4 L 91.8,76.5 L 92.1,76.7 L 92.3,77.0 L 92.5,77.3 L 92.6,77.5 L 92.6,77.8 L 92.6,78.1 L 92.5,78.3 L 92.3,78.5", 1.2f, true),
                Triple("M73.4,80.5 A1.6,1.6 0 1 0 76.6,80.5 A1.6,1.6 0 1 0 73.4,80.5 Z", 0.0f, true),
                Triple("M61,113 L70,113 M80,113 L89,113", 0.9f, false),
                Triple("M75,110.4 L78,113 L75,115.6 L72,113 Z", 0.0f, false),
                Triple("M57.5,113 A1,1 0 1 0 59.5,113 A1,1 0 1 0 57.5,113 Z", 0.0f, false),
                Triple("M90.5,113 A1,1 0 1 0 92.5,113 A1,1 0 1 0 90.5,113 Z", 0.0f, false),
            ),
            listOf(
                "M75,78 Q52,78 34,82 L22,88 Q14,100 22,112 L34,118 Q52,122 75,122 Z",
                "M 75.0,78 Q 98.0,78 116.0,82 L 128.0,88 Q 136.0,100 128.0,112 L 116.0,118 Q 98.0,122 75.0,122 Z",
                "M20.5,88.5 A7,7 0 1 0 34.5,88.5 A7,7 0 1 0 20.5,88.5 Z",
                "M115.5,88.5 A7,7 0 1 0 129.5,88.5 A7,7 0 1 0 115.5,88.5 Z",
                "M20.5,111.5 A7,7 0 1 0 34.5,111.5 A7,7 0 1 0 20.5,111.5 Z",
                "M115.5,111.5 A7,7 0 1 0 129.5,111.5 A7,7 0 1 0 115.5,111.5 Z",
            ),
        ),
    )
}
