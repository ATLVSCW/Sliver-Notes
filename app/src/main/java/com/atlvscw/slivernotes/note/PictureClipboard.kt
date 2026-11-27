package com.atlvscw.slivernotes.note

/**
 * The picture copied or cut last (items 90, 95, 98), kept while the app is open. It pastes into
 * the note it came from or any other: its file sits in the app's cache, so it is still there
 * after its note is closed or the picture is cut.
 */
object PictureClipboard {
    /** The picture as it sat when copied ([pic]), and its file ([file]). */
    class Clip(val pic: Pic, val file: PreparedPicture)

    @Volatile
    var clip: Clip? = null

    /**
     * When [clip] was copied (System.currentTimeMillis), to tell whether it or Android's
     * clipboard holds the newest copy (Paste, design repo issue #42).
     */
    @Volatile
    var copiedAt: Long = 0L

    /**
     * Whether the long-press Paste bubble is offered (the designer): only for a picture copied or
     * cut in Sliver Notes that has not been pasted yet. Any paste turns it off; the next Copy or
     * Cut turns it on again. The + button's Paste does not depend on it.
     */
    @Volatile
    var bubbleReady: Boolean = false
}
