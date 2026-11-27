package com.atlvscw.slivernotes.note

import kotlin.math.floor

/**
 * Seeded randomness, the same numbers as the pen test page's rng() (pen_reference/Sliver_Pen_Test.html):
 * a 32 bit xorshift, so a texture made again from its seed comes out the same every time.
 */
class SeededRandom(seed: Int) {
    private var s = if (seed == 0) 1 else seed

    /** 0 up to (not including) 1, in steps of 1 / 100000, as the pen test gives. */
    fun next(): Double {
        s = s xor (s shl 13)
        s = s xor (s ushr 17)
        s = s xor (s shl 5)
        return ((s.toLong() and 0xFFFFFFFFL) % 100000L) / 100000.0
    }
}

/**
 * Sliver's own paper grain, made the same way as on the pen test page, value for value (the old
 * engine's Grain, commit cb94fde). It repeats across the page and is tied to the page, not to the
 * stroke, so a stroke drawn live and the same stroke on its page line up.
 */
object Grain {
    /** The Pencil's grain (pen test `grain`): 96 x 96 see-through values, 0 to 255, row by row, from seed 7. */
    val pencil: IntArray by lazy {
        val r = SeededRandom(7)
        // One random number per pixel, row by row, as the pen test fills its image data.
        IntArray(96 * 96) {
            val v = r.next()
            (if (v < 0.5) floor(255 * (0.5 - v) * 2 + 0.5).toInt() else 0).coerceIn(0, 255)
        }
    }
}
