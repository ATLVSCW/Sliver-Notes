package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.proto.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Bake (the designer, a designer override; handoff item 249): what is on a page becomes part of
 * the page's deepest layer, as one picture, "PDF imaging a page of a note in place instead of
 * sending it away".
 *
 * 1. A whole page (the page panel's Bake button): the page, its PDF, its pictures and all its ink
 *    on top, as Save as PDF draws it, become the page's background. Nothing baked can be erased,
 *    selected or moved after that.
 * 2. Some ink (the lasso's Bake ink): only the selected strokes are baked, onto the page and its
 *    PDF. Pictures are not baked and stay above; the other ink stays as it is.
 *
 * How: the picture is made as a one-page PDF ([NoteExport.bakedPage]) and stored like any
 * imported PDF. A new page with that PDF as its background, holding whatever was not baked, takes
 * the old page's place, and the old page is taken out exactly as Delete takes a page out, so Undo
 * can put it back with everything on it ([NoteHistory.PageBake]).
 */
object Bake {

    /** One baked page: the new page's ID and the old page as it was taken out. */
    class Done(val newId: String, val old: NoteSession.DeletedPage)

    /**
     * Bakes the page [pageId]: all of it when [only] is null, otherwise just the strokes whose
     * IDs are in [only]. Null when there was nothing to bake or it could not be done; the page is
     * then as it was.
     */
    suspend fun page(context: Context, session: NoteSession, pageId: String, only: Set<Long>?): Done? {
        if (session.readOnly) return null
        val app = context.applicationContext
        val info = session.pages.firstOrNull { it.id == pageId } ?: return null
        val page = InkPages.page(session.inkKey, pageId) ?: session.readPage(pageId) ?: return null
        val baked = ArrayList<Item>()
        for (item in page.itemsList) {
            val goes = if (only == null) {
                item.kindCase == Item.KindCase.STROKE || item.kindCase == Item.KindCase.IMAGE
            } else {
                item.kindCase == Item.KindCase.STROKE && item.id in only
            }
            if (goes) baked += item
        }
        if (baked.isEmpty()) return null
        val file = File(app.cacheDir, "bake-${System.nanoTime()}.pdf")
        try {
            val picture = page.toBuilder().clearItems().addAllItems(baked).build()
            if (!NoteExport.bakedPage(app, session, info, picture, file)) return null
            val pdf = withContext(Dispatchers.IO) {
                try {
                    PdfAssets.prepare(app, Uri.fromFile(file))
                } catch (_: Exception) {
                    null
                }
            } ?: return null
            // The new page goes in right after the old one, then the old one is taken out, so
            // the note is never without the page.
            // Making the picture takes a moment. Anything written on the page meanwhile is not
            // in the picture, so it stays on the new page as it is: no stroke is lost (rule A2).
            val now = InkPages.page(session.inkKey, pageId) ?: session.readPage(pageId) ?: page
            val bakedIds = HashSet<Long>(baked.size * 2)
            for (item in baked) bakedIds += item.id
            val left = now.itemsList.filter { it.id !in bakedIds }
            val newId = session.insertPdfs(listOf(pdf), pageId) ?: return null
            if (left.isNotEmpty()) session.savePage(newId, now.toBuilder().clearItems().addAllItems(left).build())
            if (info.bookmarked) session.setBookmarked(newId, true)
            val old = session.deletePage(pageId)
            if (old == null) {
                // The old page could not be taken out: the new one goes again, nothing changed.
                session.deletePage(newId)
                InkPages.forget(session.inkKey, newId)
                return null
            }
            InkPages.forget(session.inkKey, pageId)
            return Done(newId, old)
        } finally {
            file.delete()
        }
    }
}
