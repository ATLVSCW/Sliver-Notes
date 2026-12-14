package com.atlvscw.slivernotes.note

import android.content.Context
import kotlin.math.min
import kotlin.math.roundToInt

/** The pens' size ranges and starting sizes (items 8.1, 8.2; Appendix B section 13). */
object Pens {
    class Spec(val id: String, val minDp: Float, val maxDp: Float, val defaultLevel: Int)

    const val FOUNTAIN = "fountain"
    const val BALLPOINT = "ballpoint"
    const val PENCIL = "pencil"
    const val CALLIGRAPHY = "calligraphy"
    const val BRUSH = "brush"
    /** The Highlighter tool's two tips (item 15): flat ends, and the round-ended Marker. */
    const val HIGHLIGHTER = "highlighter"
    const val MARKER = "marker"

    /** The Highlighter tip starts plain yellow (item 8.4). */
    const val HIGHLIGHTER_START_COLOR = 0xFFFFFF00.toInt()

    /** The Highlighter tool's tips draw behind every other pen's ink (item 15). */
    fun behind(tool: String): Boolean = tool == HIGHLIGHTER || tool == MARKER

    /** The pen panel's five pens, in order, with the names shown under them (item 8; sheet 08). */
    val panel = listOf(
        FOUNTAIN to "Fountain",
        BALLPOINT to "Ballpoint",
        PENCIL to "Pencil",
        CALLIGRAPHY to "Calligraphy",
        BRUSH to "Paintbrush",
    )

    /**
     * "Pressure changes width" is on every pen in the panel but the Ballpoint (item 19) and the
     * Pencil (the designer: taken off the Pencil) and the Paintbrush (the designer: sliders in
     * place of pressure and tilt).
     */
    fun hasPressureSwitch(id: String): Boolean = id != BALLPOINT && id != PENCIL && id != BRUSH

    val all = listOf(
        Spec(FOUNTAIN, 0.48f, 16.65f, 30),
        Spec(BALLPOINT, 0.41f, 13.30f, 30),
        Spec("pencil", 0.48f, 6.57f, 50),
        // Calligraphy's size 1 is as wide as the Fountain pen's size 5 (the designer, item 612).
        Spec("calligraphy", 1.13f, 17.43f, 30),
        Spec("brush", 6.57f, 22.00f, 30),
        Spec("highlighter", 2.54f, 26.97f, 50),
        Spec("marker", 2.54f, 26.97f, 50),
    )

    fun spec(id: String): Spec = all.firstOrNull { it.id == id } ?: all[1]

    /** Item 8.1: width dp = min + (max - min) x level / 100. */
    fun widthDp(id: String, level: Int): Float {
        val s = spec(id)
        return s.minDp + (s.maxDp - s.minDp) * level.coerceIn(1, 100) / 100f
    }

    /**
     * The Pencil's set sizes (the designer): ten, each one a level of the 1 to 100 scale above,
     * closer together at the small end. The Size slider shows 1 to 10 for the Pencil.
     */
    val PENCIL_LEVELS = intArrayOf(1, 3, 6, 10, 16, 25, 38, 55, 75, 100)

    /** The Pencil size, 1 to 10, nearest to [level] on the 1 to 100 scale. */
    fun pencilSize(level: Int): Int {
        var best = 0
        for (i in PENCIL_LEVELS.indices) {
            if (kotlin.math.abs(PENCIL_LEVELS[i] - level) < kotlin.math.abs(PENCIL_LEVELS[best] - level)) best = i
        }
        return best + 1
    }

    /** The level on the 1 to 100 scale of Pencil size [size], 1 to 10. */
    fun pencilLevel(size: Int): Int = PENCIL_LEVELS[size.coerceIn(1, PENCIL_LEVELS.size) - 1]

    /** The Pencil's Tilt slider goes from 1 (upright) to this (full shading) (the designer). */
    const val PENCIL_TILTS = 5

    /** The tilt amount, 0 to 1, of Tilt slider step [step]. */
    fun pencilTiltAmount(step: Int): Float = (step.coerceIn(1, PENCIL_TILTS) - 1) / (PENCIL_TILTS - 1).toFloat()

    /**
     * The Paintbrush's set sizes (the designer): fifteen, spread evenly over the 1 to 100 scale,
     * so the thickest is where it was and there are more sizes in between. The Size slider shows
     * 1 to 15 for the Paintbrush, both brush styles.
     */
    const val BRUSH_SIZES = 15

    /** The level on the 1 to 100 scale of Paintbrush size [size], 1 to 15. */
    fun brushLevel(size: Int): Int = 1 + ((size.coerceIn(1, BRUSH_SIZES) - 1) * 99f / (BRUSH_SIZES - 1)).roundToInt()

    /** The Paintbrush size, 1 to 15, nearest to [level] on the 1 to 100 scale. */
    fun brushSize(level: Int): Int = (1 + (level.coerceIn(1, 100) - 1) * (BRUSH_SIZES - 1) / 99f).roundToInt().coerceIn(1, BRUSH_SIZES)

    /**
     * The Smooth brush's Taper slider (the designer) goes 1 to this: 1 is the longest, finest
     * point at the start and end of the stroke, the top step an even stroke with round ends.
     */
    const val BRUSH_TAPERS = 5

    /** Starting color for every pen: plain black (item 8.4). */
    const val START_COLOR = 0xFF000000.toInt()

    /**
     * Pen sizes are in dp, as on the pen test page. Strokes are saved in points (Appendix B
     * section 5), so a dp is taken as the part of a Letter page's width it covers when the page
     * fills the screen's short side, which is how the page shows in portrait at 100%. On the test tablet
     * in portrait a stroke comes out exactly as wide as on the pen test page, and the size is the
     * same on the page whatever the rotation.
     */
    fun ptPerDp(context: Context): Float {
        val m = context.resources.displayMetrics
        val shortDp = min(m.widthPixels, m.heightPixels) / m.density
        return (NoteFormat.LETTER_WIDTH.toFloat() / shortDp).coerceIn(0.2f, 4f)
    }
}
