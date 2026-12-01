package com.atlvscw.slivernotes.note

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * What Save as, Share and Print do with a note once its files are made (items 60 to 65): the
 * files are always made whole in the app's cache first (share/, only the newest export kept), then
 * copied into the place picked, handed to Android's share screen, or handed to the print screen.
 * Used by the note's More menu, the page selection bar and the home selection bar.
 */
object ExportRun {
    enum class Kind { Pdf, Picture }

    /** A file made for an export, and its type. */
    class Made(val file: File, val mime: String)

    /** The cache folder the files are made in, emptied first. */
    suspend fun freshDir(context: Context): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share")
        dir.deleteRecursively()
        dir.mkdirs()
        dir
    }

    /**
     * Makes the files for one note: one PDF, or one picture per page. [progress] gets the words
     * to show ("Saving page 3 of 10", "Writing the file"), after [label] when several notes go.
     * Returns null when they could not be made.
     */
    suspend fun make(
        context: Context,
        session: NoteSession,
        kind: Kind,
        pageIds: Set<String>?,
        dir: File,
        label: String,
        progress: (String) -> Unit,
    ): List<Made>? = when (kind) {
        Kind.Pdf -> {
            val file = File(dir, NoteExport.freeName(dir, NoteExport.fileName(session.title, "pdf")))
            val ok = NoteExport.pdf(context, session, pageIds, file) { n, of ->
                progress(label + if (of == 0) "Writing the file" else "Saving page $n of $of")
            }
            if (ok) listOf(Made(file, "application/pdf")) else null
        }
        Kind.Picture -> NoteExport.pictures(context, session, pageIds, dir) { n, of ->
            progress("${label}Saving page $n of $of")
        }?.map { Made(it.first, it.second) }
    }

    /** Copies [made] into the one file Android's save screen made ([to]). */
    suspend fun copyInto(context: Context, made: Made, to: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(to, "wt")?.use { out ->
            made.file.inputStream().use { it.copyTo(out, 256 * 1024) }
        } ?: throw java.io.IOException("The place picked could not be written to")
        made.file.delete()
    }

    /**
     * Puts every file of [made] into the folder picked with Android's folder screen ([tree]),
     * each under its own name (Android adds " (1)" when the folder already has one). A failure
     * or a cancel takes out the files already put there, so nothing half done is left.
     */
    suspend fun copyIntoFolder(context: Context, made: List<Made>, tree: Uri) {
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val placed = ArrayList<Uri>()
        var done = false
        try {
            withContext(Dispatchers.IO) {
                for (m in made) {
                    val doc = DocumentsContract.createDocument(resolver, folder, m.mime, m.file.name)
                        ?: throw java.io.IOException("A file could not be made in the folder picked")
                    placed += doc
                    resolver.openOutputStream(doc, "wt")?.use { out ->
                        m.file.inputStream().use { it.copyTo(out, 256 * 1024) }
                    } ?: throw java.io.IOException("The folder picked could not be written to")
                    m.file.delete()
                }
            }
            done = true
        } finally {
            if (!done) {
                withContext(NonCancellable + Dispatchers.IO) {
                    for (doc in placed) runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                }
            }
        }
    }

    /** Android's share screen with [made]: one file, or several at once. */
    fun share(context: Context, made: List<Made>) {
        if (made.isEmpty()) return
        val uris = ArrayList(made.map { FileProvider.getUriForFile(context, context.packageName + ".files", it.file) })
        val types = made.map { it.mime }.distinct()
        val type = types.singleOrNull() ?: if (types.all { it.startsWith("image/") }) "image/*" else "*/*"
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.type = type
        val clip = android.content.ClipData.newRawUri(null, uris[0])
        for (u in uris.drop(1)) clip.addItem(android.content.ClipData.Item(u))
        send.clipData = clip
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null))
    }

    /**
     * Print (item 60): Android's print screen with the note's pages, each made exactly as a PDF
     * export page (item 61), so everything prints where it sits. The PDF is made once, the first
     * time the print screen asks for it, and given to it at the pages' own sizes; Sliver never
     * resizes a page. [context] must be the activity. [onFinish] runs when the print screen is
     * gone (a note opened just to print is closed there).
     */
    fun print(context: Context, session: NoteSession, onFinish: () -> Unit) {
        val manager = context.getSystemService(PrintManager::class.java)
        if (manager == null) {
            onFinish()
            return
        }
        val app = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val dir = File(app.cacheDir, "print")
        val pdf = File(dir, "print.pdf")
        val name = NoteExport.fileName(session.title, "pdf").removeSuffix(".pdf")
        val adapter = object : PrintDocumentAdapter() {
            var making: Job? = null

            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal,
                callback: PrintDocumentAdapter.LayoutResultCallback,
                extras: Bundle?,
            ) {
                if (cancellationSignal.isCanceled) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder("$name.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(session.pages.size)
                    .build()
                // The pages never change with the paper picked: each keeps its own size.
                callback.onLayoutFinished(info, oldAttributes == null)
            }

            override fun onWrite(
                pages: Array<out PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal,
                callback: PrintDocumentAdapter.WriteResultCallback,
            ) {
                val job = scope.launch {
                    try {
                        if (!pdf.exists()) {
                            withContext(Dispatchers.IO) {
                                dir.deleteRecursively()
                                dir.mkdirs()
                            }
                            if (!NoteExport.pdf(app, session, null, pdf) { _, _ -> }) {
                                callback.onWriteFailed("The note could not be made ready to print.")
                                return@launch
                            }
                        }
                        withContext(Dispatchers.IO) {
                            FileOutputStream(destination.fileDescriptor).use { out ->
                                pdf.inputStream().use { it.copyTo(out, 256 * 1024) }
                            }
                        }
                        // Every page is written; the print screen picks the ones asked for.
                        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        callback.onWriteCancelled()
                    } catch (e: Exception) {
                        Log.w("SliverNotes", "Print could not be made", e)
                        callback.onWriteFailed("The note could not be made ready to print.")
                    }
                }
                making = job
                cancellationSignal.setOnCancelListener { job.cancel() }
            }

            override fun onFinish() {
                making?.cancel()
                scope.launch(NonCancellable) {
                    withContext(Dispatchers.IO) { dir.deleteRecursively() }
                    onFinish()
                    scope.cancel()
                }
            }
        }
        try {
            manager.print(name, adapter, null)
        } catch (e: Exception) {
            Log.w("SliverNotes", "The print screen could not be opened", e)
            scope.cancel()
            onFinish()
        }
    }
}
