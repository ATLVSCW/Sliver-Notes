package com.atlvscw.slivernotes.note

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.round
import kotlin.math.tan

/**
 * The ten page templates the designer picked from the approved mocks (Coordinate_Grid_Mock,
 * Monthly_Calendar_Mock_2, Vertical_Calendar_Mock_2, Isometric_Grid_Mock, First_Quadrant_Numbered_Mock,
 * First_Quadrant_Blank_Mock, Table_And_Graph_Mock_2, Four_Graphs_Mock, Weekly_Planner_Mock,
 * Checklist_Mock). Their own code and their own paints, so the older templates in PagePainter stay
 * exactly as they were. Sizes are in points, laid out for a Letter page (612 x 792) as in the mocks;
 * on other page sizes the grids keep their square size and the calendars and lists fill the page.
 *
 * Colors: every line, number and day name uses the note's line color exactly, and the page its
 * page color (the designer: the mocks' darker shades came out darker than the color picked).
 * Axes stay thicker than grid lines.
 */
object ExtraTemplates {

    /** Tile name and template ID, in the order the designer listed them. */
    val TILES = listOf(
        "Coordinate grid" to "coordinate",
        "Monthly calendar" to "calendar_month",
        "Vertical calendar" to "calendar_vertical",
        "Isometric" to "isometric",
        "L graph" to "quadrant",
        "L graph blank" to "quadrant_blank",
        "Table and graph" to "table_graph",
        "Four graphs" to "four_graphs",
        "Weekly planner" to "planner_week",
        "Checklist" to "checklist",
    )

    private val IDS = TILES.map { it.second }.toSet()

    fun has(id: String) = id in IDS

    /** The mocks' grid square: 50 squares across a Letter page with 18 pt margins. */
    private const val U = (612f - 36f) / 50f

    private const val GRID_PT = 0.6f
    private const val AXIS_PT = 1.1f

    private class Pen(val canvas: Canvas, val s: Float, val pageColor: Int, lineColor: Int) {
        val light = lineColor
        // Axes, numbers and day names use the line color exactly too (the designer).
        val strong = lineColor
        val text = lineColor
        private val rect = Paint()
        private val aa = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }

        private fun px(pt: Float) = max(1f, round(pt * s))

        /** A straight line along x or y, a whole number of pixels thick on whole pixels, like PagePainter's. */
        fun h(x0: Float, x1: Float, y: Float, color: Int, pt: Float) {
            val t = px(pt)
            val top = round(y * s - t / 2f)
            rect.color = color
            canvas.drawRect(round(x0 * s), top, round(x1 * s), top + t, rect)
        }

        fun v(x: Float, y0: Float, y1: Float, color: Int, pt: Float) {
            val t = px(pt)
            val left = round(x * s - t / 2f)
            rect.color = color
            canvas.drawRect(left, round(y0 * s), left + t, round(y1 * s), rect)
        }

        fun slant(x0: Float, y0: Float, x1: Float, y1: Float, color: Int, pt: Float) {
            aa.color = color
            aa.strokeWidth = max(1f, pt * s)
            canvas.drawLine(x0 * s, y0 * s, x1 * s, y1 * s, aa)
        }

        fun clear(x: Float, y: Float, w: Float, hgt: Float) {
            rect.color = pageColor
            canvas.drawRect(x * s, y * s, (x + w) * s, (y + hgt) * s, rect)
        }

        fun box(x: Float, y: Float, side: Float, color: Int, pt: Float) {
            aa.color = color
            aa.strokeWidth = max(1f, pt * s)
            canvas.drawRoundRect(RectF(x * s, y * s, (x + side) * s, (y + side) * s), 1.5f * s, 1.5f * s, aa)
        }

        /** Words are left out on tiny drawings (the tiles), where they would only be a smudge. */
        fun say(x: Float, y: Float, words: String, sizePt: Float, align: Paint.Align) {
            if (sizePt * s < 4f) return
            this.words.color = text
            this.words.textSize = sizePt * s
            this.words.textAlign = align
            canvas.drawText(words, x * s, y * s, this.words)
        }
    }

    /**
     * Draws template [id] on a page [pw] x [ph] points at [scale] pixels per point. Returns false
     * for an ID that is not one of these ten.
     */
    fun draw(canvas: Canvas, id: String, pageColor: Int, lineColor: Int, pw: Float, ph: Float, scale: Float): Boolean {
        if (!has(id)) return false
        val p = Pen(canvas, scale, pageColor, lineColor)
        // Nothing past the page's edges: the Isometric grid's slanted lines run longer than the
        // page, and the Note style tiles have no edge of their own (the designer).
        val save = canvas.save()
        canvas.clipRect(0f, 0f, pw * scale, ph * scale)
        when (id) {
            "coordinate" -> {
                val nx = floor((pw - 36f) / U / 2f).toInt()
                val ny = floor((ph - 36f) / U / 2f).toInt()
                cross(p, pw / 2f, ph / 2f, nx, ny, U, true, 5.5f)
            }
            "calendar_month" -> calendarMonth(p, pw, ph)
            "calendar_vertical" -> calendarVertical(p, pw, ph)
            "isometric" -> isometric(p, pw, ph)
            "quadrant" -> quadrant(p, pw, ph, 26f, 22f, true)
            "quadrant_blank" -> quadrant(p, pw, ph, 46f, 42f, false)
            "table_graph" -> tableGraph(p, pw, ph)
            "four_graphs" -> fourGraphs(p, pw, ph)
            "planner_week" -> plannerWeek(p, pw, ph)
            "checklist" -> checklist(p, pw, ph)
        }
        canvas.restoreToCount(save)
        return true
    }

    /** A grid with soft axes through ([cx], [cy]), [nx] and [ny] squares each way, a gap where they cross with the 0 in it. */
    private fun cross(p: Pen, cx: Float, cy: Float, nx: Int, ny: Int, u: Float, numbers: Boolean, fs: Float) {
        if (nx < 1 || ny < 1) return
        val left = cx - nx * u
        val right = cx + nx * u
        val top = cy - ny * u
        val bottom = cy + ny * u
        for (i in -nx..nx) p.v(cx + i * u, top, bottom, p.light, GRID_PT)
        for (j in -ny..ny) p.h(left, right, cy + j * u, p.light, GRID_PT)
        val r = 3.6f
        p.clear(cx - r, cy - r, 2 * r, 2 * r)
        p.h(left, cx - r, cy, p.strong, AXIS_PT)
        p.h(cx + r, right, cy, p.strong, AXIS_PT)
        p.v(cx, top, cy - r, p.strong, AXIS_PT)
        p.v(cx, cy + r, bottom, p.strong, AXIS_PT)
        if (!numbers) return
        // Each number sits in the square on the far side of its line from 0, never on a line, so
        // it reads in any line color, a little smaller than before (the designer, mock 4).
        val n = fs * 4.8f / 5.5f
        for (i in -nx..nx) {
            if (i > 0) p.say(cx + i * u + 1.3f, cy + 5.6f, i.toString(), n, Paint.Align.LEFT)
            if (i < 0) p.say(cx + i * u - 1.3f, cy + 5.6f, i.toString(), n, Paint.Align.RIGHT)
        }
        for (j in -ny..ny) {
            if (j > 0) p.say(cx + 1.6f, cy - j * u - 1.4f, j.toString(), n, Paint.Align.LEFT)
            if (j < 0) p.say(cx + 1.6f, cy - j * u + 4.9f, j.toString(), n, Paint.Align.LEFT)
        }
        p.say(cx, cy + 1.8f, "0", n, Paint.Align.CENTER)
    }

    private fun quadrant(p: Pen, pw: Float, ph: Float, left: Float, bottom: Float, numbers: Boolean) {
        val ox = left
        val oy = ph - bottom
        val nx = floor((pw - 18f - ox) / U).toInt()
        val ny = floor((oy - 18f) / U).toInt()
        if (nx < 1 || ny < 1) return
        for (i in 0..nx) p.v(ox + i * U, oy - ny * U, oy, p.light, GRID_PT)
        for (j in 0..ny) p.h(ox, ox + nx * U, oy - j * U, p.light, GRID_PT)
        p.h(ox, ox + nx * U, oy, p.strong, AXIS_PT)
        p.v(ox, oy - ny * U, oy, p.strong, AXIS_PT)
        if (!numbers) return
        for (i in 0..nx) p.say(ox + i * U, oy + 7f, i.toString(), 5.5f, Paint.Align.CENTER)
        for (j in 1..ny) p.say(ox - 2.5f, oy - j * U + 2f, j.toString(), 5.5f, Paint.Align.RIGHT)
    }

    private fun calendarMonth(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val top = 84f
        val bottom = ph - 8f
        val cw = (pw - 2 * m) / 7f
        val rh = (bottom - top) / 6f
        listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEachIndexed { i, d ->
            p.say(m + cw * i + cw / 2f, top - 12f, d, 11f, Paint.Align.CENTER)
        }
        for (i in 0..7) p.v(m + cw * i, top, bottom, p.light, 1f)
        for (j in 0..6) p.h(m, pw - m, top + rh * j, p.light, 1f)
    }

    private fun calendarVertical(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val top = 64f
        val bottom = ph - 8f
        val rh = (bottom - top) / 31f
        val numberLine = m + 30f
        val dayLine = numberLine + 70f
        for (i in 0..31) p.h(m, pw - m, top + rh * i, p.light, 0.8f)
        p.v(numberLine, top, bottom, p.light, 0.8f)
        p.v(dayLine, top, bottom, p.light, 1.1f)
        for (i in 1..31) p.say(m + 15f, top + rh * (i - 1) + rh / 2f + 4f, i.toString(), 11f, Paint.Align.CENTER)
    }

    private fun isometric(p: Pen, pw: Float, ph: Float) {
        val g = 18f
        val t = tan(Math.PI / 6).toFloat()
        val dx = g * cos(Math.PI / 6).toFloat()
        var x = 0f
        while (x <= pw) { p.v(x, 0f, ph, p.light, GRID_PT); x += dx }
        var y = -pw * t
        while (y <= ph + pw * t) {
            p.slant(0f, y, pw, y - pw * t, p.light, GRID_PT)
            p.slant(0f, y, pw, y + pw * t, p.light, GRID_PT)
            y += g
        }
    }

    private fun tableGraph(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val bottom = ph - 8f
        // A square grid as wide as the page allows, leaving room under it for at least a header and two rows.
        val byWidth = floor((pw - 2 * m) / U / 2f).toInt()
        val byHeight = floor((bottom - m - 14f - 3 * 2 * U) / U / 2f).toInt()
        val n = minOf(byWidth, byHeight)
        if (n < 1) return
        val cy = m + n * U
        cross(p, pw / 2f, cy, n, n, U, true, 5.5f)
        val ty = cy + n * U + 14f
        val rows = max(3, floor((bottom - ty) / (2 * U)).toInt())
        val rh = (bottom - ty) / rows
        val pairW = (pw - 2 * m) / 4f
        for (k in 0 until 4) {
            val x0 = m + k * pairW + if (k > 0) 6f else 0f
            val x1 = m + (k + 1) * pairW - if (k < 3) 6f else 0f
            val mid = (x0 + x1) / 2f
            for (i in 0..rows) p.h(x0, x1, ty + i * rh, p.light, 0.8f)
            p.v(x0, ty, bottom, p.light, 0.8f)
            p.v(x1, ty, bottom, p.light, 0.8f)
            p.v(mid, ty, bottom, p.light, 1.1f)
            p.say((x0 + mid) / 2f, ty + rh / 2f + 4f, "x", 11f, Paint.Align.CENTER)
            p.say((mid + x1) / 2f, ty + rh / 2f + 4f, "y", 11f, Paint.Align.CENTER)
        }
    }

    private fun fourGraphs(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val gap = 18f
        val gw = (pw - 2 * m - gap) / 2f
        val gh = (ph - 2 * m - gap) / 2f
        val u = gw / 21f
        for (c in 0..1) for (r in 0..1) {
            val x0 = m + c * (gw + gap)
            val y0 = m + r * (gh + gap)
            cross(p, x0 + gw / 2f, y0 + gh / 2f, floor(gw / 2f / u).toInt(), floor(gh / 2f / u).toInt(), u, true, 5f)
        }
    }

    private fun plannerWeek(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val top = 64f
        val bottom = ph - 8f
        val rh = (bottom - top) / 7f
        for (i in 0..7) p.h(m, pw - m, top + i * rh, p.light, 1f)
        p.v(m, top, bottom, p.light, 1f)
        p.v(pw - m, top, bottom, p.light, 1f)
        listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").forEachIndexed { i, d ->
            p.say(m + 6f, top + i * rh + 14f, d, 11f, Paint.Align.LEFT)
        }
    }

    private fun checklist(p: Pen, pw: Float, ph: Float) {
        val m = 18f
        val top = 64f
        val bottom = ph - 8f
        // 28 rows on a Letter page, about 25.7 pt each; other sizes keep about that height.
        val n = max(1, round((bottom - top) / 25.7f).toInt())
        val rh = (bottom - top) / n
        val b = 11f
        for (i in 0..n) p.h(m, pw - m, top + i * rh, p.light, 0.8f)
        for (i in 0 until n) p.box(m + 6f, top + i * rh + (rh - b) / 2f, b, p.light, 1f)
    }
}
