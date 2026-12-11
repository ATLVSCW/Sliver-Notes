package com.atlvscw.slivernotes.note

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import java.io.ByteArrayOutputStream

/**
 * Draws a page's color and template lines (items 1, 41, 42). One drawing for the open note, the
 * page thumbnails in the file, and the home screen tiles, so they always match. Pages never
 * change in dark mode (hard rule A6).
 */
object PagePainter {

    /**
     * Item 42, spacing reference: Medium (Lined) is 22.95u. u is taken from a Letter page
     * (612 pt / 360, item 1) so lines sit the same distance apart on every note, as item 42 says.
     * The designer confirmed this for every page size.
     */
    private const val LINED_U = 22.95f
    private const val U_POINTS = 612f / 360f

    /** Template line thickness in points. */
    private const val LINE_POINTS = 0.6f

    private val fill = Paint()
    private val pdfPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Draws [look] at [scale] pixels per point, from the canvas origin, with its template's
     * pattern (Lined as before; the others added later). An unknown template draws blank.
     */
    fun draw(canvas: Canvas, look: PageLook, scale: Float) {
        val w = look.width * scale
        val h = look.height * scale
        synchronized(this) {
            // A PDF page is white under the PDF, with no template lines: page and line colors
            // never change imported PDF pages (item 45).
            fill.color = if (look.pdf != null) android.graphics.Color.WHITE else look.pageColor
            canvas.drawRect(0f, 0f, w, h, fill)
            if (look.template == "lined" && look.pdf == null) {
                // Each line is a whole number of pixels thick and starts on a whole pixel, so
                // every line looks the same. A line thinner than a pixel, or one that falls between
                // two pixels, gets smeared across them and looks fainter than its neighbors.
                fill.color = look.lineColor
                val thickness = maxOf(1f, Math.round(LINE_POINTS * scale).toFloat())
                val gap = LINED_U * U_POINTS * scale
                var y = gap
                while (y < h) {
                    val top = Math.round(y - thickness / 2f).toFloat()
                    canvas.drawRect(0f, top, w, top + thickness, fill)
                    y += gap
                }
            } else if (look.pdf == null && look.template.startsWith("image:")) {
                // A picture template the designer added (item 42; the designer): the page has the picture's
                // shape, so it covers the whole page, over the page color. Drawn once it is loaded.
                val bmp = Pictures.cached(look.template.removePrefix("image:"))
                if (bmp != null && !bmp.isRecycled) {
                    canvas.drawBitmap(bmp, null, android.graphics.RectF(0f, 0f, w, h), pdfPaint)
                }
            } else if (look.pdf == null && ExtraTemplates.has(look.template)) {
                // The ten added templates, in their own code (ExtraTemplates.kt).
                ExtraTemplates.draw(canvas, look.template, look.pageColor, look.lineColor, look.width, look.height, scale)
            } else if (look.pdf == null && look.template != "blank") {
                drawTemplate(canvas, look.template, look.lineColor, w, h, scale)
            }
        }
    }

    private val tintPaint = Paint().apply { blendMode = android.graphics.BlendMode.MULTIPLY }

    /**
     * The page's tint ("Tint entire page", the designer), over what the canvas holds: the page
     * and, on a PDF page, its PDF. Multiplied with them as the Highlighter's ink is, so dark print
     * stays dark and white becomes the tint's color. Drawn before the page's pictures, so they
     * keep their own colors. Nothing when the page has no tint.
     */
    fun tint(canvas: Canvas, look: PageLook, scale: Float) {
        if (look.tint == 0) return
        synchronized(this) {
            tintPaint.color = look.tint
            canvas.drawRect(0f, 0f, look.width * scale, look.height * scale, tintPaint)
        }
    }

    /** One template's pattern (item 42, Note style; the designer), in u from the page's top left. */
    private fun spacingOf(template: String): Float = when (template) {
        "lined_narrow", "grid_narrow" -> 16.2f
        "lined_wide" -> 37.8f
        // Oxford, the fourth spacing item 42 lists (the choice made for College).
        "college" -> 14.85f
        // A staff's and a tab's own lines, close together (the prototype's tiles: a quarter and a
        // little less of Lined's gap).
        "staffs" -> 22.95f * 0.25f
        "tablature" -> 22.95f * 7f / 32f
        else -> LINED_U
    }

    /** The patterns other than Blank and Lined (item 42; the designer), drawn the way Lined is. */
    private fun drawTemplate(canvas: Canvas, template: String, color: Int, w: Float, h: Float, scale: Float) {
        fill.color = color
        val thickness = maxOf(1f, Math.round(LINE_POINTS * scale).toFloat())
        val gap = spacingOf(template) * U_POINTS * scale
        if (gap < 1f) return
        fun across(y: Float) {
            val top = Math.round(y - thickness / 2f).toFloat()
            canvas.drawRect(0f, top, w, top + thickness, fill)
        }
        fun down(x: Float) {
            val left = Math.round(x - thickness / 2f).toFloat()
            canvas.drawRect(left, 0f, left + thickness, h, fill)
        }
        when (template) {
            "lined_narrow", "lined_wide", "college", "cornell" -> {
                var y = gap
                while (y < h) { across(y); y += gap }
                // Cornell's cue column: a line down the page 2.5 inches in (a starting number).
                if (template == "cornell") down(180f * scale)
            }
            "grid", "grid_narrow" -> {
                var y = gap
                while (y < h) { across(y); y += gap }
                var x = gap
                while (x < w) { down(x); x += gap }
            }
            "dotted" -> {
                val r = maxOf(1f, 0.9f * scale)
                fill.isAntiAlias = true
                var y = gap
                while (y < h) {
                    var x = gap
                    while (x < w) { canvas.drawCircle(x, y, r, fill); x += gap }
                    y += gap
                }
                fill.isAntiAlias = false
            }
            // Five lines for a staff, six for a tab, in blocks 12 gaps tall, as the prototype draws them.
            "staffs", "tablature" -> {
                val first = if (template == "staffs") 4 else 3
                var top = 0f
                while (top < h) {
                    for (k in first..8) {
                        val y = top + k * gap
                        if (y < h) across(y)
                    }
                    top += 12 * gap
                }
            }
            else -> {}
        }
    }

    /**
     * A page thumbnail for cache/thumbs/ (Appendix B section 3), as WebP. It has no ink: the
     * drawing engine is taken out, and the new engine draws the ink on it again.
     */
    fun thumbnail(
        look: PageLook,
        widthPx: Int = 264,
        pdf: Bitmap? = null,
    ): ByteArray {
        val scale = widthPx / look.width
        val heightPx = maxOf(1, (look.height * scale).toInt())
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            draw(canvas, look, scale)
            // An imported PDF page (item 58).
            if (pdf != null) {
                canvas.drawBitmap(pdf, null, android.graphics.RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), pdfPaint)
            }
            val out = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            bitmap.compress(format, 85, out)
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
