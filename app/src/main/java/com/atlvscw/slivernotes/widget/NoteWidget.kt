package com.atlvscw.slivernotes.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import com.atlvscw.slivernotes.MainActivity
import com.atlvscw.slivernotes.R
import com.atlvscw.slivernotes.note.InkPages
import com.atlvscw.slivernotes.note.NoteExport
import com.atlvscw.slivernotes.note.NoteSession
import com.atlvscw.slivernotes.ui.SliverColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Add note to (item 66; the designer, a designer override): the note lands on the Home screen
 * as a resizable widget showing its first page, filling the widget's width and cut off at the
 * bottom when the widget is shorter than the page. It does not scroll; a tap opens the note.
 * It is a plain Android widget, so the Home screen can put it in a widget stack.
 *
 * Which note each widget shows is kept in the app's own small settings file (widgets), by widget
 * number, with the IDs of its first pages so it is found again wherever it goes ([locate]). The
 * picture is drawn again when the widget is resized, when the note closes after a change, and
 * when the note is renamed or moved.
 */
class NoteWidget : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_PINNED) {
            // Android says which widget number the new widget got; remember its note.
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            val tree = intent.getStringExtra(EXTRA_TREE)
            val doc = intent.getStringExtra(EXTRA_DOC)
            val parent = intent.getStringExtra(EXTRA_PARENT)
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID && tree != null && doc != null && parent != null) {
                val pages = intent.getStringArrayExtra(EXTRA_PAGES)?.toList().orEmpty()
                save(context, id, Target(tree, doc, parent, pages, intent.getStringExtra(EXTRA_TITLE).orEmpty()))
                redraw(context, intArrayOf(id), goAsync())
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        redraw(context, appWidgetIds, goAsync())
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        // Resized: the page is drawn again to the new shape.
        redraw(context, intArrayOf(appWidgetId), goAsync())
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = prefs(context).edit()
        for (id in appWidgetIds) prefs.remove(key(id))
        prefs.apply()
    }

    /**
     * The note a widget shows: the notes folder, the note's document ID, and its folder's. [pages]
     * holds the IDs of its first pages and [title] its name when last drawn, so the note can be
     * found again after it was moved or renamed anywhere, even in a file manager (the designer):
     * page IDs live inside the note's own file and never change.
     */
    data class Target(
        val tree: String,
        val doc: String,
        val parent: String,
        val pages: List<String> = emptyList(),
        val title: String = "",
    )

    companion object {
        const val ACTION_OPEN = "com.atlvscw.slivernotes.OPEN_NOTE"
        private const val ACTION_PINNED = "com.atlvscw.slivernotes.WIDGET_PINNED"
        const val EXTRA_TREE = "tree"
        const val EXTRA_DOC = "doc"
        const val EXTRA_PARENT = "parent"
        const val EXTRA_WIDGET = "widget"
        private const val EXTRA_PAGES = "pages"
        private const val EXTRA_TITLE = "title"

        /** The widest picture drawn, in pixels; plenty for a page on any Home screen. */
        private const val MAX_WIDTH_PX = 1000

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val drawing = Mutex()

        private fun prefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
        private fun key(id: Int) = "w$id"

        /** How many of a note's first page IDs are kept to find it again. */
        private const val KEPT_PAGE_IDS = 20

        private fun save(context: Context, id: Int, t: Target) {
            val json = JSONObject().put("tree", t.tree).put("doc", t.doc).put("parent", t.parent)
                .put("pages", org.json.JSONArray(t.pages)).put("title", t.title)
            prefs(context).edit().putString(key(id), json.toString()).apply()
        }

        private fun target(context: Context, id: Int): Target? {
            val text = prefs(context).getString(key(id), null) ?: return null
            return try {
                val j = JSONObject(text)
                val arr = j.optJSONArray("pages")
                val pages = if (arr == null) emptyList() else (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
                Target(j.getString("tree"), j.getString("doc"), j.getString("parent"), pages, j.optString("title"))
            } catch (_: Exception) {
                null
            }
        }

        /** Whether the note file [doc] is still there. */
        private fun exists(context: Context, tree: Uri, doc: String): Boolean = try {
            context.contentResolver.query(
                com.atlvscw.slivernotes.storage.Docs.uri(tree, doc),
                arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
            )?.use { c -> c.moveToFirst() && c.getString(0)?.endsWith(com.atlvscw.slivernotes.storage.Library.NOTE_EXTENSION) == true } == true
        } catch (_: Exception) {
            false
        }

        /** The page IDs in a note file's manifest, or null if it cannot be read. */
        private fun pageIdsIn(context: Context, uri: Uri): List<String>? {
            return try {
                com.atlvscw.slivernotes.note.FileSource.open(context, uri).use { src ->
                    val zip = com.atlvscw.slivernotes.note.ZipReader(src)
                    val entry = zip.entry(com.atlvscw.slivernotes.note.NoteFormat.MANIFEST_ENTRY)
                    if (entry == null) null
                    else com.atlvscw.slivernotes.note.Manifest.parse(zip.read(entry)).pages().map { it.optString("id") }
                }
            } catch (_: Exception) {
                null
            }
        }

        /**
         * A tap on a widget (MainActivity): where its note is now, searching for it if it moved.
         * Runs off the main thread.
         */
        fun find(context: Context, widgetId: Int?, tree: String, doc: String, parent: String): Target? {
            val given = Target(tree, doc, parent)
            val stored = widgetId?.let { target(context, it) }?.takeIf { it.tree == tree } ?: given
            return locate(context, widgetId, stored)
        }

        /**
         * Where the widget's note is now. If its file is still where it was, that. If not (moved,
         * renamed, restored from Trash, or changed in a file manager), the notes folder is
         * searched, Trash left out, for the note holding any of its page IDs; a note with the
         * same name wins over a copy made with Duplicate. The new place is saved for next time.
         * Null when it is nowhere (deleted or in Trash).
         */
        fun locate(context: Context, widgetId: Int?, given: Target): Target? {
            val tree = Uri.parse(given.tree)
            if (exists(context, tree, given.doc)) return given
            if (given.pages.isEmpty()) return null
            val wanted = given.pages.toHashSet()
            val root = com.atlvscw.slivernotes.storage.Library.rootDocId(tree)
            val ext = com.atlvscw.slivernotes.storage.Library.NOTE_EXTENSION
            var best: Target? = null
            val folders = ArrayDeque<String>().apply { add(root) }
            while (folders.isNotEmpty()) {
                val folder = folders.removeFirst()
                for (child in com.atlvscw.slivernotes.storage.Docs.children(context, tree, folder)) {
                    if (child.isFolder) {
                        if (child.name != com.atlvscw.slivernotes.storage.Trash.FOLDER) folders.add(child.docId)
                        continue
                    }
                    if (!child.name.endsWith(ext)) continue
                    val ids = pageIdsIn(context, com.atlvscw.slivernotes.storage.Docs.uri(tree, child.docId)) ?: continue
                    if (ids.none { it in wanted }) continue
                    val found = given.copy(doc = child.docId, parent = folder)
                    if (child.name.removeSuffix(ext) == given.title) {
                        best = found
                        folders.clear()
                        break
                    }
                    if (best == null) best = found
                }
            }
            val found = best ?: return null
            if (widgetId != null) save(context, widgetId, found)
            return found
        }

        /**
         * Asks Android to put [session]'s note on the Home screen as a widget; Android shows its
         * own prompt. False if this Home screen cannot take widgets from apps.
         */
        fun pin(context: Context, tree: Uri, session: NoteSession): Boolean {
            return try {
                val manager = AppWidgetManager.getInstance(context)
                if (!manager.isRequestPinAppWidgetSupported) return false
                val done = Intent(context, NoteWidget::class.java).apply {
                    action = ACTION_PINNED
                    putExtra(EXTRA_TREE, tree.toString())
                    putExtra(EXTRA_DOC, session.docId)
                    putExtra(EXTRA_PARENT, session.parentDocId)
                    putExtra(EXTRA_PAGES, session.pages.take(KEPT_PAGE_IDS).map { it.id }.toTypedArray())
                    putExtra(EXTRA_TITLE, session.title)
                }
                // Mutable, so Android can add the new widget's number to it.
                val callback = PendingIntent.getBroadcast(
                    context, session.docId.hashCode(), done,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                manager.requestPinAppWidget(ComponentName(context, NoteWidget::class.java), null, callback)
            } catch (e: Exception) {
                Log.w("SliverNotes", "The Home screen widget could not be asked for", e)
                false
            }
        }

        /** The note [docId] was closed after a change: its widgets show the new first page. */
        fun noteChanged(context: Context, docId: String) {
            val ids = idsFor(context) { it.doc == docId }
            if (ids.isNotEmpty()) redraw(context, ids, null)
        }

        /** The note was renamed, so its document ID changed: its widgets follow it. */
        fun noteRenamed(context: Context, oldDocId: String, newDocId: String) {
            if (oldDocId == newDocId) return
            val ids = idsFor(context) { it.doc == oldDocId }
            for (id in ids) target(context, id)?.let { save(context, id, it.copy(doc = newDocId)) }
            if (ids.isNotEmpty()) redraw(context, ids, null)
        }

        /** The note was moved to another folder from the home screen: its widgets follow it. */
        fun noteMoved(context: Context, oldDocId: String, newDocId: String, newParent: String) {
            val ids = idsFor(context) { it.doc == oldDocId }
            for (id in ids) target(context, id)?.let { save(context, id, it.copy(doc = newDocId, parent = newParent)) }
            if (ids.isNotEmpty()) redraw(context, ids, null)
        }

        private fun idsFor(context: Context, match: (Target) -> Boolean): IntArray {
            val manager = AppWidgetManager.getInstance(context)
            val all = manager.getAppWidgetIds(ComponentName(context, NoteWidget::class.java))
            return all.filter { id -> target(context, id)?.let(match) == true }.toIntArray()
        }

        private fun redraw(context: Context, ids: IntArray, pending: android.content.BroadcastReceiver.PendingResult?) {
            val app = context.applicationContext
            // Android gives a widget update about ten seconds. One page is far quicker; a search
            // for a moved note may take longer, so the update is let go then and the work goes on.
            val released = java.util.concurrent.atomic.AtomicBoolean(false)
            fun release() {
                if (released.compareAndSet(false, true)) pending?.finish()
            }
            val timer = scope.launch {
                kotlinx.coroutines.delay(9_000)
                release()
            }
            scope.launch {
                try {
                    drawing.withLock { for (id in ids) drawOne(app, id) }
                } finally {
                    timer.cancel()
                    release()
                }
            }
        }

        private suspend fun drawOne(context: Context, id: Int) {
            val manager = AppWidgetManager.getInstance(context)
            val views = RemoteViews(context.packageName, R.layout.note_widget)
            val saved = target(context, id)
            if (saved == null) {
                message(views, "Open a note, then More, then Add note to.")
                manager.updateAppWidget(id, views)
                return
            }
            val t = locate(context, id, saved) ?: saved
            // A tap opens the note (the same way back into the app as before, MainActivity).
            val open = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN
                putExtra(EXTRA_TREE, t.tree)
                putExtra(EXTRA_DOC, t.doc)
                putExtra(EXTRA_PARENT, t.parent)
                putExtra(EXTRA_WIDGET, id)
                data = Uri.parse("sliver-widget://$id")
            }
            views.setOnClickPendingIntent(
                android.R.id.background,
                PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            // A locked note (item 735): only a lock shows, and nothing of the note is read. The tap
            // above opens the app at the note's password box.
            val locked = NoteSession.isLocked(context, com.atlvscw.slivernotes.note.NoteDocs.uri(Uri.parse(t.tree), t.doc))
            val picture = try {
                if (locked) lockPicture(context, manager.getAppWidgetOptions(id))
                else pagePicture(context, t, manager.getAppWidgetOptions(id), id)
            } catch (e: Exception) {
                Log.w("SliverNotes", "A note widget could not be drawn", e)
                null
            }
            if (picture == null) {
                message(views, "This note was deleted or is in Trash.")
            } else {
                views.setViewVisibility(R.id.widget_message, View.GONE)
                views.setViewVisibility(R.id.widget_page, View.VISIBLE)
                views.setImageViewBitmap(R.id.widget_page, picture)
            }
            manager.updateAppWidget(id, views)
        }

        private fun message(views: RemoteViews, text: String) {
            views.setViewVisibility(R.id.widget_page, View.GONE)
            views.setViewVisibility(R.id.widget_message, View.VISIBLE)
            views.setTextViewText(R.id.widget_message, text)
        }

        /**
         * A locked note's widget: the widget's own gray with a filled lock in the app's purple in
         * its middle, the same lock as on the note's tile. Its own copy of the sizes below.
         */
        private fun lockPicture(context: Context, options: Bundle): Bitmap {
            val density = context.resources.displayMetrics.density
            val wDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: 160
            val hDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: 160
            val widthPx = min(MAX_WIDTH_PX, max(1, (wDp * density).roundToInt()))
            val heightPx = max(1, (widthPx * hDp.toFloat() / wDp).roundToInt())
            val out = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(context.getColor(R.color.home_silver))
            // The lock is drawn on a 24 by 24 grid, a little over a third of the widget's short
            // side as on the tile, and never bigger than 72 dp.
            val size = min(min(widthPx, heightPx) * 0.36f, 72f * widthPx / wDp)
            canvas.translate((widthPx - size) / 2f, (heightPx - size) / 2f)
            canvas.scale(size / 24f, size / 24f)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = SliverColors.SliverPurple.toArgb()
            // The bar: a line over the body.
            val bar = android.graphics.Path().apply {
                moveTo(8f, 11f); lineTo(8f, 7.5f)
                cubicTo(8f, 5f, 9.8f, 3f, 12f, 3f)
                cubicTo(14.2f, 3f, 16f, 5f, 16f, 7.5f)
                lineTo(16f, 11f)
            }
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2.4f
            canvas.drawPath(bar, paint)
            // The body, with the keyhole left open.
            val body = android.graphics.Path().apply {
                fillType = android.graphics.Path.FillType.EVEN_ODD
                moveTo(6.5f, 10f); lineTo(17.5f, 10f)
                cubicTo(18.3f, 10f, 19f, 10.7f, 19f, 11.5f)
                lineTo(19f, 19.5f)
                cubicTo(19f, 20.3f, 18.3f, 21f, 17.5f, 21f)
                lineTo(6.5f, 21f)
                cubicTo(5.7f, 21f, 5f, 20.3f, 5f, 19.5f)
                lineTo(5f, 11.5f)
                cubicTo(5f, 10.7f, 5.7f, 10f, 6.5f, 10f)
                close()
                moveTo(12f, 13.6f)
                cubicTo(11.1f, 13.6f, 10.4f, 14.3f, 10.4f, 15.2f)
                cubicTo(10.4f, 15.8f, 10.7f, 16.3f, 11.2f, 16.6f)
                lineTo(11.2f, 18.2f); lineTo(12.8f, 18.2f); lineTo(12.8f, 16.6f)
                cubicTo(13.3f, 16.3f, 13.6f, 15.8f, 13.6f, 15.2f)
                cubicTo(13.6f, 14.3f, 12.9f, 13.6f, 12f, 13.6f)
                close()
            }
            paint.style = android.graphics.Paint.Style.FILL
            canvas.drawPath(body, paint)
            return out
        }

        /**
         * The first page drawn to the widget's shape: as wide as the widget, cut off at the
         * bottom when the widget is shorter than the page (the designer). Read as in Trash, so
         * nothing is written to the note.
         */
        private suspend fun pagePicture(context: Context, t: Target, options: Bundle, widgetId: Int? = null): Bitmap? {
            val density = context.resources.displayMetrics.density
            // The widget's size in portrait: its narrowest width and its tallest height.
            val wDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: 160
            val hDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: 160
            val widthPx = min(MAX_WIDTH_PX, max(1, (wDp * density).roundToInt()))
            val heightPx = max(1, (widthPx * hDp.toFloat() / wDp).roundToInt())
            val tree = Uri.parse(t.tree)
            val session = NoteSession.open(context, tree, t.doc, t.parent, viewOnly = true)
            try {
                // Keep the page IDs up to date, so pages added or deleted never lose the note.
                widgetId?.let { save(context, it, t.copy(pages = session.pages.take(KEPT_PAGE_IDS).map { p -> p.id }, title = session.title)) }
                val info = session.pages.firstOrNull() ?: return null
                val page = session.readPage(info.id)
                val drawn = NoteExport.drawPage(session, info, page, widthPx).first
                // Always exactly the widget's shape, so the picture is never stretched: the page
                // at the top, cut off at the bottom, or with the widget's silver below a short page.
                val out = Bitmap.createBitmap(drawn.width, heightPx, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(out)
                canvas.drawColor(context.getColor(R.color.home_silver))
                canvas.drawBitmap(drawn, 0f, 0f, null)
                drawn.recycle()
                return out
            } finally {
                session.close()
                InkPages.closed(session.inkKey)
            }
        }
    }
}
