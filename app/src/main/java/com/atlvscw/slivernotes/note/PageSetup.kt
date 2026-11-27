package com.atlvscw.slivernotes.note

import org.json.JSONObject

/**
 * What a note picked for its own typing (master item 70; Appendix B section 4, "typing"): a font
 * ID, a size in points, #AARRGGBB. An empty font, a size of 0 or a null color was never picked
 * in this note and follows the drawer's Fonts box.
 */
data class TypingPick(val font: String = "", val size: Int = 0, val color: Int? = null)

/**
 * A note's page setup for typed text (the designer, design repo issue #51; the Margins box):
 * the four margins and how far Tab goes, in points, the line spacing (1.0 is the font's own),
 * and the page header. Saved in the note's manifest under "margins".
 */
data class PageSetup(
    val top: Float = INCH,
    val bottom: Float = INCH,
    val left: Float = INCH,
    val right: Float = INCH,
    /** Equal margins: Left and Right move together, and Top and Bottom. */
    val equal: Boolean = true,
    val tab: Float = INCH / 2f,
    val spacing: Float = 1f,
    /** The name and page number at the top right of every page (issue #51 point 11). */
    val header: Boolean = false,
    val headerName: String = "",
    val headerSkipFirst: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("top", top.toDouble())
        .put("bottom", bottom.toDouble())
        .put("left", left.toDouble())
        .put("right", right.toDouble())
        .put("equal", equal)
        .put("tab", tab.toDouble())
        .put("lineSpacing", spacing.toDouble())
        .put("header", header)
        .put("headerName", headerName)
        .put("headerSkipFirst", headerSkipFirst)

    companion object {
        /** Points to the inch. */
        const val INCH = 72f

        /** What a note without the field uses: 1 inch all round, Tab half an inch, single spacing. */
        val DEFAULT = PageSetup()

        /**
         * What a new note starts with (the designer; handoff 258.8): the four
         * margins and the Equal margins switch from the drawer's box for new notes. Set by
         * storage/AppSettings when the app starts and when the box changes them.
         */
        @Volatile
        var forNewNotes: PageSetup = DEFAULT

        /** Margins go from 0 to 3 inches, Tab from a tenth of an inch to 2, line spacing from 1.0 to 3.0. */
        fun parse(json: JSONObject?): PageSetup {
            if (json == null) return DEFAULT
            fun points(key: String, fallback: Float, min: Float, max: Float): Float {
                val v = json.optDouble(key, fallback.toDouble()).toFloat()
                return if (v.isNaN()) fallback else v.coerceIn(min, max)
            }
            return PageSetup(
                top = points("top", INCH, 0f, 3f * INCH),
                bottom = points("bottom", INCH, 0f, 3f * INCH),
                left = points("left", INCH, 0f, 3f * INCH),
                right = points("right", INCH, 0f, 3f * INCH),
                equal = json.optBoolean("equal", true),
                tab = points("tab", INCH / 2f, INCH / 10f, 2f * INCH),
                spacing = points("lineSpacing", 1f, 1f, 3f),
                header = json.optBoolean("header", false),
                headerName = json.optString("headerName", ""),
                headerSkipFirst = json.optBoolean("headerSkipFirst", false),
            )
        }
    }
}
