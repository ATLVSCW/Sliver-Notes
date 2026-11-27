package com.atlvscw.slivernotes.note

import com.atlvscw.slivernotes.proto.Item
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Width and color (the designer, a designer override; mocked and approved in the coding chat):
 * a toolbar tool whose swipe gives the pen strokes it touches the panel's width and color. The
 * pen stays the pen it was (a Ballpoint stroke stays a Ballpoint stroke); only its width and its
 * color change. The Pencil, the Paintbrush, the Marker and the Highlighter are left as they are.
 */
object WidthColor {
    /** The strokes a swipe changes: the Fountain, the Ballpoint and Calligraphy. */
    fun changes(item: Item): Boolean = item.kindCase == Item.KindCase.STROKE &&
        item.stroke.tool.let { it == Pens.FOUNTAIN || it == Pens.BALLPOINT || it == Pens.CALLIGRAPHY }

    /**
     * [item] with its own pen's width at [level] (1 to 100, item 8.1) and [color], as a new item
     * with the ID [id]. Its box grows with a wider line; it is never made smaller (a box a little
     * too big costs nothing). Null when nothing would change.
     */
    fun restyled(item: Item, level: Int, color: Int, ptPerDp: Float, id: Long): Item? {
        val s = item.stroke
        val width = (Pens.widthDp(s.tool, level) * ptPerDp * 100f).roundToInt() / 100f
        if (s.color == color && s.width == width) return null
        val b = s.toBuilder().setColor(color).setWidth(width)
        if (s.hasBounds() && width > s.width) {
            val grow = width - s.width
            val r = s.bounds
            b.setBounds(
                r.toBuilder().setX(r.x - grow).setY(r.y - grow)
                    .setW(max(0f, r.w + grow * 2f)).setH(max(0f, r.h + grow * 2f)),
            )
        }
        return item.toBuilder().setId(id).setStroke(b).build()
    }

    /**
     * The strokes the lasso's Change style changes (the designer): the Fountain, the Ballpoint,
     * Calligraphy, the Highlighter and the Marker. The Pencil and the Paintbrush are left as they are.
     */
    fun styles(item: Item): Boolean = item.kindCase == Item.KindCase.STROKE &&
        item.stroke.tool.let {
            it == Pens.FOUNTAIN || it == Pens.BALLPOINT || it == Pens.CALLIGRAPHY || it == HIGHLIGHTER || it == MARKER
        }

    const val HIGHLIGHTER = Pens.HIGHLIGHTER
    const val MARKER = Pens.MARKER

    /**
     * Change style (item 35): [item] with its own pen's width at [level] (1 to 100) when [level] is
     * not null, and [color] when [color] is not null, as a new item with the ID [id]. The
     * Highlighter keeps its own see-through amount: only the color's red, green and blue change.
     */
    fun styled(item: Item, level: Int?, color: Int?, ptPerDp: Float, id: Long): Item {
        val s = item.stroke
        val b = s.toBuilder()
        if (level != null) {
            val width = (Pens.widthDp(s.tool, level) * ptPerDp * 100f).roundToInt() / 100f
            b.setWidth(width)
            if (s.hasBounds() && width > s.width) {
                val grow = width - s.width
                val r = s.bounds
                b.setBounds(
                    r.toBuilder().setX(r.x - grow).setY(r.y - grow)
                        .setW(max(0f, r.w + grow * 2f)).setH(max(0f, r.h + grow * 2f)),
                )
            }
        }
        if (color != null) {
            b.setColor(if (s.tool == HIGHLIGHTER) (s.color and 0xFF000000.toInt()) or (color and 0x00FFFFFF) else color)
        }
        return item.toBuilder().setId(id).setStroke(b).build()
    }

    /** The 1 to 100 size level nearest to [item]'s width on its own pen's range. */
    fun levelOf(item: Item, ptPerDp: Float): Int {
        val spec = Pens.spec(item.stroke.tool)
        val dp = item.stroke.width / ptPerDp
        return (((dp - spec.minDp) / (spec.maxDp - spec.minDp)) * 100f).roundToInt().coerceIn(1, 100)
    }
}
