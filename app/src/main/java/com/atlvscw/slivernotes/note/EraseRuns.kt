package com.atlvscw.slivernotes.note

/**
 * The passes one touch of the area eraser left on a carved stroke (Pencil, Smooth Paintbrush),
 * put together when the touch ends (handoff item 445: the eraser used to write every touched
 * stroke out again on every move, each copy with the whole path so far, until memory ran out).
 *
 * The passes are joined exactly as they were when each was written out the moment it happened:
 * a pass that carries on from where the stroke's last pass ended, with the same eraser size, is
 * added to that pass, so one touch of the eraser is one path; any other pass starts a new one.
 *
 * Plain numbers only, nothing from Android, so it can be checked on its own. A pass is the
 * radius, then x, y pairs.
 */
internal object EraseRuns {
    /**
     * [grown]: the stroke's last pass from before the touch with this touch's first passes added
     * to it, or null when it stays as it was. [runs]: the passes to add after it, in order.
     */
    class Joined(val grown: FloatArray?, val runs: List<FloatArray>)

    /** A pass being added to; its numbers are copied once, when it is finished. */
    private class Run(first: FloatArray) {
        var a: FloatArray = first.copyOf(maxOf(first.size * 2, 64))
        var size = first.size

        fun add(pass: FloatArray, from: Int) {
            val more = pass.size - from
            if (more <= 0) return
            if (size + more > a.size) a = a.copyOf(maxOf(a.size * 2, size + more))
            System.arraycopy(pass, from, a, size, more)
            size += more
        }

        fun done(): FloatArray = a.copyOf(size)
    }

    /**
     * [last] is the stroke's last pass before the touch (null when it has none); [passes] are the
     * touch's passes that took ink off the stroke, in order.
     */
    fun join(last: FloatArray?, passes: List<FloatArray>): Joined {
        var grown: Run? = null
        val runs = ArrayList<Run>()
        // The last pass as it stands: its size, radius and end, wherever its numbers are kept.
        var curSize = last?.size ?: 0
        var curRadius = if (last != null && last.isNotEmpty()) last[0] else 0f
        var endX = if (last != null && last.size >= 3) last[last.size - 2] else 0f
        var endY = if (last != null && last.size >= 3) last[last.size - 1] else 0f
        var cur: Run? = null
        var have = last != null
        for (pass in passes) {
            val joins = have && pass.size >= 3 && curSize >= 3 && curRadius == pass[0] && endX == pass[1] && endY == pass[2]
            if (joins) {
                val run = cur ?: Run(last!!).also {
                    grown = it
                    cur = it
                }
                run.add(pass, 3)
                curSize = run.size
            } else {
                val run = Run(pass)
                runs.add(run)
                cur = run
                curSize = run.size
                curRadius = if (pass.isNotEmpty()) pass[0] else 0f
                have = true
            }
            if (curSize >= 3) {
                val run = cur!!
                endX = run.a[run.size - 2]
                endY = run.a[run.size - 1]
            }
        }
        return Joined(grown?.done(), runs.map { it.done() })
    }
}
