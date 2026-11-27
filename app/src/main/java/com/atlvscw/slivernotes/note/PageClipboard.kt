package com.atlvscw.slivernotes.note

/**
 * The pages copied or cut last in the page panel (item 88.3), kept while the app is open. Paste
 * in the + menu puts them right after the page in view (items 90, 91), in the note they came
 * from or any other: the pictures and PDFs on them are carried along (the designer).
 */
object PageClipboard {
    class Clip(val note: String, val pages: NoteSession.CopiedPages)

    @Volatile
    var clip: Clip? = null

    /** When [clip] was copied (System.currentTimeMillis), to tell which copy is the newest. */
    @Volatile
    var copiedAt: Long = 0L
}
