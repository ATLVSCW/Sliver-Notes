package com.atlvscw.slivernotes.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/**
 * The color cover's patterns (the designer, a designer override of master section B item 14;
 * mocked in the coding chat and approved): Sliver's own drawings, all drawn from the one picked
 * color. Every length is in tile units: 112 units is the width of a home tile, so a pattern looks
 * the same on a tile and, larger, in the Cover box's preview.
 *
 * 1. The bands: the picked color across the top of a light body (#DFE0E8); the cover's text is
 *    dark there ([darkText]).
 * 2. Leaves and Flowers: simple black line drawings (the designer: the leaves like the flowers,
 *    no yellow); white on very dark colors so they stay visible.
 * 4. The rest: a lighter shade of the color (a darker one on light colors), so the color leads.
 */
object CoverPatterns {
    /** The ID saved in the note (manifest cover field "pattern") and the word in the list. */
    val all: List<Pair<String, String>> = listOf(
        "plain" to "Plain",
        "band" to "Band",
        "splitband" to "Split band",
        "curveband" to "Curve band",
        "leaves" to "Leaves",
        "flowers" to "Flowers",
        "stripes" to "Stripes",
        "pinstripe" to "Pinstripe",
        "dots" to "Dots",
        "polka" to "Polka",
        "checks" to "Checks",
        "grid" to "Grid",
        "lined" to "Lined",
        "diagonal" to "Diagonal",
        "waves" to "Waves",
        "zigzag" to "Zigzag",
        "scallops" to "Scallops",
        "diamonds" to "Diamonds",
        "linen" to "Linen",
    )

    /** The light body under a band. */
    private val BandBody = Color(0xFFDFE0E8)

    /** Words on a band cover's light body: graphite, as the home menus' words. */
    val BandWords = Color(0xFF2A2B31)

    /** Whether the cover's text sits on the light body (the band patterns). */
    fun darkText(pattern: String): Boolean = pattern == "band" || pattern == "splitband" || pattern == "curveband"

    /** Draws [pattern] in [color] over the whole square. */
    fun DrawScope.drawCoverPattern(pattern: String, color: Color) {
        val u = size.width / 112f
        val light = color.luminance() > 0.55f
        // The pattern's own shade: a lighter one, or a darker one on light colors.
        val ink = if (light) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.25f)
        when (pattern) {
            "band" -> {
                drawRect(BandBody)
                drawRect(color, size = Size(size.width, 34f * u))
            }
            "splitband" -> {
                drawRect(BandBody)
                drawRect(color, size = Size(size.width, 34f * u))
                drawRect(lerp(color, Color.White, 0.3f), size = Size(38f * u, 34f * u))
            }
            "curveband" -> {
                drawRect(BandBody)
                val p = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width, 22f * u)
                    cubicTo(80f * u, 22f * u, 70f * u, 44f * u, 0f, 44f * u)
                    close()
                }
                drawPath(p, color)
            }
            else -> {
                drawRect(color)
                when (pattern) {
                    "leaves" -> {
                        val line = if (color.luminance() < 0.12f) Color.White else Color(0xFF111111)
                        tile(28f * u) { t -> leaves(t, u, line) }
                    }
                    "flowers" -> {
                        val line = if (color.luminance() < 0.12f) Color.White else Color(0xFF111111)
                        tile(36f * u) { t -> flowers(t, u, line) }
                    }
                    "stripes" -> tile(20f * u) { t -> drawRect(ink, t, Size(10f * u, 20f * u)) }
                    "pinstripe" -> tile(10f * u) { t -> drawRect(ink, t, Size(1.5f * u, 10f * u)) }
                    "dots" -> tile(10f * u) { t -> drawCircle(ink, 1.4f * u, t + Offset(5f * u, 5f * u)) }
                    "polka" -> tile(22f * u) { t ->
                        drawCircle(ink, 4f * u, t + Offset(5.5f * u, 5.5f * u))
                        drawCircle(ink, 4f * u, t + Offset(16.5f * u, 16.5f * u))
                    }
                    "checks" -> tile(20f * u) { t ->
                        drawRect(ink, t, Size(10f * u, 10f * u))
                        drawRect(ink, t + Offset(10f * u, 10f * u), Size(10f * u, 10f * u))
                    }
                    "grid" -> tile(12f * u) { t ->
                        drawRect(ink, t, Size(12f * u, 1f * u))
                        drawRect(ink, t, Size(1f * u, 12f * u))
                    }
                    "lined" -> tile(12f * u) { t -> drawRect(ink, t + Offset(0f, 11f * u), Size(12f * u, 1f * u)) }
                    "diagonal" -> rotate(45f) {
                        // Wide enough to cover the square at any turn.
                        val reach = size.width * 1.5f
                        var x = -reach
                        while (x < reach) {
                            drawRect(ink, Offset(x, -reach), Size(3f * u, reach * 2f))
                            x += 10f * u
                        }
                    }
                    "waves" -> tile(24f * u, 12f * u) { t ->
                        val p = Path().apply {
                            moveTo(t.x, t.y + 6f * u)
                            quadraticTo(t.x + 6f * u, t.y, t.x + 12f * u, t.y + 6f * u)
                            quadraticTo(t.x + 18f * u, t.y + 12f * u, t.x + 24f * u, t.y + 6f * u)
                        }
                        drawPath(p, ink, style = Stroke(1.5f * u))
                    }
                    "zigzag" -> tile(16f * u, 10f * u) { t ->
                        val p = Path().apply {
                            moveTo(t.x, t.y + 8f * u)
                            lineTo(t.x + 8f * u, t.y + 2f * u)
                            lineTo(t.x + 16f * u, t.y + 8f * u)
                        }
                        drawPath(p, ink, style = Stroke(1.5f * u))
                    }
                    "scallops" -> tile(16f * u, 10f * u) { t ->
                        drawArc(
                            ink, 180f, 180f, false,
                            topLeft = t + Offset(0f, 2f * u),
                            size = Size(16f * u, 16f * u),
                            style = Stroke(1.5f * u),
                        )
                    }
                    "diamonds" -> tile(16f * u) { t ->
                        val p = Path().apply {
                            moveTo(t.x + 8f * u, t.y + 1f * u)
                            lineTo(t.x + 15f * u, t.y + 8f * u)
                            lineTo(t.x + 8f * u, t.y + 15f * u)
                            lineTo(t.x + 1f * u, t.y + 8f * u)
                            close()
                        }
                        drawPath(p, ink)
                    }
                    "linen" -> tile(4f * u) { t ->
                        drawRect(ink.copy(alpha = ink.alpha * 0.7f), t, Size(4f * u, 1f * u))
                        drawRect(ink.copy(alpha = ink.alpha * 0.55f), t, Size(1f * u, 4f * u))
                    }
                    else -> Unit // plain
                }
            }
        }
    }

    /** Repeats [cell] over the square, every [w] by [h], each told its top left. */
    private inline fun DrawScope.tile(w: Float, h: Float = w, cell: (Offset) -> Unit) {
        clipRect {
            var y = 0f
            while (y < size.height) {
                var x = 0f
                while (x < size.width) {
                    cell(Offset(x, y))
                    x += w
                }
                y += h
            }
        }
    }

    /** One 28-unit cell of leaves: four line-drawn leaves at different turns, each with a center vein and three side veins. */
    private fun DrawScope.leaves(t: Offset, u: Float, line: Color) {
        fun leaf(cx: Float, cy: Float, turn: Float, k: Float) {
            translate(t.x + cx * u, t.y + cy * u) {
                rotate(turn, pivot = Offset.Zero) {
                    val s = u * k
                    val p = Path().apply {
                        moveTo(0f, -9f * s)
                        cubicTo(6f * s, -5f * s, 6f * s, 5f * s, 0f, 9f * s)
                        cubicTo(-6f * s, 5f * s, -6f * s, -5f * s, 0f, -9f * s)
                        close()
                    }
                    drawPath(p, line, style = Stroke(1.3f * s, cap = StrokeCap.Round))
                    drawLine(line, Offset(0f, -8f * s), Offset(0f, 8f * s), 1f * s)
                    val vein = 0.9f * s
                    drawLine(line, Offset(0f, -2f * s), Offset(3f * s, -5f * s), vein, cap = StrokeCap.Round)
                    drawLine(line, Offset(0f, 2f * s), Offset(-3f * s, -1f * s), vein, cap = StrokeCap.Round)
                    drawLine(line, Offset(0f, 5f * s), Offset(3f * s, 2f * s), vein, cap = StrokeCap.Round)
                }
            }
        }
        leaf(7f, 7f, 35f, 1f)
        leaf(21f, 21f, -30f, 1f)
        leaf(21f, 6f, 100f, 0.7f)
        leaf(6f, 22f, 80f, 0.7f)
    }

    /** One 36-unit cell of flowers: a four-petal flower, a tulip on a stem, two dots. Lines only. */
    private fun DrawScope.flowers(t: Offset, u: Float, line: Color) {
        val w = Stroke(1.3f * u, cap = StrokeCap.Round)
        // The four-petal flower.
        translate(t.x + 9f * u, t.y + 10f * u) {
            drawOval(line, Offset(-2.6f * u, -9f * u), Size(5.2f * u, 8f * u), style = w)
            drawOval(line, Offset(-2.6f * u, 1f * u), Size(5.2f * u, 8f * u), style = w)
            drawOval(line, Offset(-9f * u, -2.6f * u), Size(8f * u, 5.2f * u), style = w)
            drawOval(line, Offset(1f * u, -2.6f * u), Size(8f * u, 5.2f * u), style = w)
            drawCircle(line, 1.8f * u, Offset.Zero, style = w)
        }
        // The tulip: a stem, a leaf, and the cup.
        translate(t.x + 27f * u, t.y + 26f * u) {
            val stem = Path().apply {
                moveTo(0f, 10f * u)
                cubicTo(0f, 4f * u, 1f * u, 0f, 0f, -3f * u)
            }
            drawPath(stem, line, style = w)
            val leaf = Path().apply {
                moveTo(0f, 4f * u)
                cubicTo(3f * u, 2f * u, 5f * u, 3f * u, 6f * u, 1f * u)
            }
            drawPath(leaf, line, style = w)
            val cup = Path().apply {
                moveTo(-4f * u, -6f * u)
                cubicTo(-4f * u, -10f * u, 4f * u, -10f * u, 4f * u, -6f * u)
                cubicTo(4f * u, -2f * u, -4f * u, -2f * u, -4f * u, -6f * u)
                close()
            }
            drawPath(cup, line, style = w)
        }
        drawCircle(line, 1.2f * u, t + Offset(27f * u, 8f * u))
        drawCircle(line, 1.2f * u, t + Offset(8f * u, 28f * u))
    }
}
