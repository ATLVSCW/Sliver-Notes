package com.atlvscw.slivernotes.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Log
import com.atlvscw.slivernotes.note.NoteFormat
import com.atlvscw.slivernotes.note.Pictures
import com.atlvscw.slivernotes.note.PreparedPicture
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The templates the designer adds (item 42, Note style's Custom tab; the designer). Kept in the
 * app, in files/templates/, so every note's Custom tab shows them: the picture files by their
 * SHA-256, and list.json with each one's name in order. A PDF brings in up to 10 pages, each its
 * own template. When one is applied, a copy goes into the note as an asset (NoteSession.addImage),
 * so the note keeps its look if the template is deleted here later.
 */
object Templates {
    class Template(val sha: String, val name: String, val mime: String, val width: Int, val height: Int, val file: File)

    /** Item 42: PDF templates up to 10 pages. */
    private const val MOST_PDF_PAGES = 10

    /** A PDF page is drawn this many pixels wide. */
    private const val PDF_WIDTH_PX = 1700

    private fun dir(context: Context) = File(context.applicationContext.filesDir, "templates").also { it.mkdirs() }

    private fun listFile(context: Context) = File(dir(context), "list.json")

    @Synchronized
    fun list(context: Context): List<Template> {
        val out = ArrayList<Template>()
        try {
            val f = listFile(context)
            if (!f.exists()) return out
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val mime = o.optString("mime")
                val file = File(dir(context), "${o.optString("sha")}.${NoteFormat.assetExtension(mime)}")
                if (!file.exists()) continue
                out += Template(o.optString("sha"), o.optString("name"), mime, o.optInt("width"), o.optInt("height"), file)
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "The template list could not be read", e)
        }
        return out
    }

    @Synchronized
    private fun save(context: Context, list: List<Template>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(JSONObject().put("sha", t.sha).put("name", t.name).put("mime", t.mime).put("width", t.width).put("height", t.height))
        }
        val f = listFile(context)
        val tmp = File(f.path + ".part")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    /**
     * The templates are matched with the "Sliver Templates" folder in the notes folder (handoff
     * item 407; the designer), so they travel with the notes and a picture or PDF dropped into
     * that folder becomes a template, named by its file's name. See [FolderMirror].
     */
    @Volatile private var mirror: FolderMirror? = null

    private fun mirror(context: Context): FolderMirror = mirror ?: synchronized(this) {
        mirror ?: FolderMirror(context, Library.TEMPLATES_FOLDER, File(dir(context), "folder.json"), takesPdf = true, hidden = true).also { mirror = it }
    }

    /** Matches the templates with the Sliver Templates folder. True when the app's templates changed. */
    suspend fun sync(context: Context): Boolean {
        val app = context.applicationContext
        return mirror(app).sync(
            localIds = { list(app).map { it.sha } },
            bringIn = { uri, base ->
                val ids = ArrayList<String>()
                addLocal(app, uri, base, ids)
                ids
            },
            takeOut = { shas -> for (sha in shas) delete(app, sha) },
            fileOf = { sha -> list(app).firstOrNull { it.sha == sha }?.let { it.name to it.file } },
            fallback = "Template",
        )
    }

    /** A template was renamed in the app: its own file in the Sliver Templates folder takes the name. */
    suspend fun folderRenamed(context: Context, sha: String, name: String) {
        if (name.isBlank()) return
        mirror(context.applicationContext).renamed(sha, name.take(50), "Template")
    }

    /** A template was deleted in the app: its file in the Sliver Templates folder goes too. */
    suspend fun folderRemoved(context: Context, sha: String) {
        mirror(context.applicationContext).removed(listOf(sha))
    }

    /** Adds the picture or PDF at [uri]; returns how many templates were added (0 when it could not be read). */
    suspend fun add(context: Context, uri: Uri, baseName: String): Int {
        val added = addLocal(context, uri, baseName, null)
        if (added > 0) sync(context)
        return added
    }

    /** [add] without the folder; [ids] takes the template each page or picture gave, also one already here. */
    private suspend fun addLocal(context: Context, uri: Uri, baseName: String, ids: MutableList<String>?): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val type = (app.contentResolver.getType(uri) ?: "").lowercase(Locale.US)
        val list = ArrayList(list(app))
        var added = 0
        try {
            if (type == "application/pdf") {
                app.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                    PdfRenderer(fd).use { pdf ->
                        val n = minOf(pdf.pageCount, MOST_PDF_PAGES)
                        for (i in 0 until n) {
                            pdf.openPage(i).use { page ->
                                val w = PDF_WIDTH_PX
                                val h = maxOf(1, (PDF_WIDTH_PX.toFloat() * page.height / page.width).toInt())
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                                bmp.recycle()
                                val name = if (n > 1) "$baseName ${i + 1}" else baseName
                                if (keep(app, list, bytes, "image/png", w, h, name, ids)) added++
                            }
                        }
                    }
                }
            } else {
                val p = Pictures.prepare(app, uri) ?: return@withContext 0
                if (keep(app, list, p.file.readBytes(), p.mime, p.width, p.height, baseName, ids)) added++
            }
        } catch (e: Exception) {
            Log.w("SliverNotes", "A template could not be added", e)
        }
        if (added > 0) save(app, list)
        added
    }

    private fun keep(app: Context, list: ArrayList<Template>, bytes: ByteArray, mime: String, w: Int, h: Int, name: String, ids: MutableList<String>? = null): Boolean {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        ids?.add(sha)
        if (list.any { it.sha == sha }) return false
        val file = File(dir(app), "$sha.${NoteFormat.assetExtension(mime)}")
        if (!(file.exists() && file.length() == bytes.size.toLong())) file.writeBytes(bytes)
        list += Template(sha, name.ifBlank { "Template" }.take(50), mime, w, h, file)
        return true
    }

    fun rename(context: Context, sha: String, name: String) {
        val list = list(context).map { if (it.sha == sha) Template(it.sha, name.ifBlank { it.name }.take(50), it.mime, it.width, it.height, it.file) else it }
        save(context, list)
    }

    /** Removes it from the Custom tab; notes it was applied to keep their own copy. */
    fun delete(context: Context, sha: String) {
        val list = list(context)
        val gone = list.firstOrNull { it.sha == sha } ?: return
        save(context, list.filter { it.sha != sha })
        gone.file.delete()
    }

    /** The template ready to add to a note's assets. */
    fun prepared(t: Template): PreparedPicture = PreparedPicture(t.sha, t.mime, t.file, t.file.length(), t.width, t.height)

    /** A page's template ID for a picture template, and back. */
    const val PREFIX = "image:"

    fun shaOf(template: String): String? = if (template.startsWith(PREFIX)) template.removePrefix(PREFIX) else null
}
