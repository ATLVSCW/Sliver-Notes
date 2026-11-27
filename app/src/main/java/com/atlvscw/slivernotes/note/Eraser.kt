package com.atlvscw.slivernotes.note

/**
 * The Eraser panel's choices and the eraser's sizes (items 22 to 26; sheet 11). The erasing itself
 * is in [InkErase] (handoff item 105, step 3).
 */
object Eraser {
    const val STROKE = 0
    const val AREA = 1

    /** Area eraser sizes: 10 steps, about 6 dp across per step (item 23). */
    const val MIN_SIZE = 1
    const val MAX_SIZE = 10
    fun diameterDp(size: Int): Float = 6f * size.coerceIn(MIN_SIZE, MAX_SIZE)

    /** The stroke eraser's tip: a small round point, 1 dp from its middle to its edge. */
    const val STROKE_TIP_DP = 1f
}
