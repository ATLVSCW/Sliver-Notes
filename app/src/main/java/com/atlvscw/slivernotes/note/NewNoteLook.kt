package com.atlvscw.slivernotes.note

import org.json.JSONObject

/**
 * How a new note starts (master item 41, the drawer's "Page size and style for new notes"
 * screen; the designer): page size, orientation, template, page color and line color, each
 * picked on its own. Kept by storage/AppSettings; [current] is what Manifest.newNote uses.
 */
data class NewNoteLook(
    /** letter, a4, a5, square, long or custom. */
    val size: String = "letter",
    val landscape: Boolean = false,
    /** Custom's width and height in inches, 1 to 50. */
    val customW: Double = 8.5,
    val customH: Double = 11.0,
    val template: String = NoteFormat.DEFAULT_TEMPLATE,
    val pageColor: String = NoteFormat.DEFAULT_PAGE_COLOR,
    val lineColor: String = NoteFormat.DEFAULT_LINE_COLOR,
) {
    /** Width and height in points. */
    fun points(): Pair<Double, Double> {
        val (a, b) = when (size) {
            "a4" -> 8.27 to 11.69
            "a5" -> 5.83 to 8.27
            "square" -> 8.5 to 8.5
            "long" -> 8.5 to 17.0
            "custom" -> customW.coerceIn(1.0, 50.0) to customH.coerceIn(1.0, 50.0)
            else -> 8.5 to 11.0
        }
        val w = if (size == "custom") a else minOf(a, b)
        val h = if (size == "custom") b else maxOf(a, b)
        return if (landscape && size != "custom") h * 72.0 to w * 72.0 else w * 72.0 to h * 72.0
    }

    fun toJson(): JSONObject = JSONObject()
        .put("size", size).put("landscape", landscape).put("customW", customW).put("customH", customH)
        .put("template", template).put("pageColor", pageColor).put("lineColor", lineColor)

    companion object {
        @Volatile
        var current: NewNoteLook = NewNoteLook()

        fun parse(json: JSONObject?): NewNoteLook {
            if (json == null) return NewNoteLook()
            val d = NewNoteLook()
            return NewNoteLook(
                size = json.optString("size", d.size),
                landscape = json.optBoolean("landscape", d.landscape),
                customW = json.optDouble("customW", d.customW),
                customH = json.optDouble("customH", d.customH),
                template = json.optString("template", d.template),
                pageColor = json.optString("pageColor", d.pageColor),
                lineColor = json.optString("lineColor", d.lineColor),
            )
        }
    }
}
