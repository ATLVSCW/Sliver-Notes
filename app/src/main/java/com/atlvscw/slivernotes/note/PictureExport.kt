package com.atlvscw.slivernotes.note

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Share and Save image for a locked picture (item 98; the designer).
 * Both give the full original picture, uncropped and untouched, with its hidden information
 * taken out as every export does (item 63; Appendix B section 11): see [MetaStrip].
 */
object PictureExport {

    /** The picture's bytes ready to leave the app, and its type. Null when it cannot be read. */
    private class Clean(val bytes: ByteArray, val mime: String)

    private fun clean(file: File, mime: String): Clean? {
        val raw = file.readBytes()
        val stripped = when (mime) {
            "image/jpeg" -> {
                val turn = runCatching {
                    ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                MetaStrip.jpeg(raw, turn)
            }
            "image/png" -> MetaStrip.png(raw)
            "image/webp" -> MetaStrip.webp(raw)
            // These hold no EXIF.
            "image/gif", "image/bmp", "image/x-ms-bmp" -> raw
            else -> null
        }
        if (stripped != null) return Clean(stripped, mime)
        // Any other kind (HEIC and the like), or a file that could not be read part by part:
        // the picture is drawn out once and written as a PNG, which loses nothing and carries
        // nothing hidden.
        return try {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            Clean(out.toByteArray(), "image/png")
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be read for export", e)
            null
        }
    }

    /** The note's title, safe as a file name (item 63: file name = the note title). */
    private fun fileName(title: String, mime: String): String {
        val base = title.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ").trim().ifEmpty { "Picture" }
        return "$base.${NoteFormat.assetExtension(mime)}"
    }

    /**
     * Save image: the picture goes into the tablet's Pictures folder, in "Sliver Notes", so it
     * shows in the gallery app. Android adds a number when the name is already there. True
     * when it was saved.
     */
    suspend fun saveImage(context: Context, session: NoteSession, sha: String): Boolean = withContext(NoteIO.dispatcher) {
        try {
            val source = session.imageFile(sha) ?: return@withContext false
            val mime = assetMime(session, sha) ?: return@withContext false
            val c = clean(source, mime) ?: return@withContext false
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName(session.title, c.mime))
                put(MediaStore.Images.Media.MIME_TYPE, c.mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sliver Notes")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: return@withContext false
            try {
                resolver.openOutputStream(uri)?.use { it.write(c.bytes) } ?: error("no output")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be saved", e)
            false
        }
    }

    /**
     * Share: Android's share sheet with the picture. The copy it sends is kept in the app's
     * cache, folder share/, until the next Share.
     */
    suspend fun share(context: Context, session: NoteSession, sha: String): Boolean {
        val file = withContext(NoteIO.dispatcher) {
            try {
                val source = session.imageFile(sha) ?: return@withContext null
                val mime = assetMime(session, sha) ?: return@withContext null
                val c = clean(source, mime) ?: return@withContext null
                val dir = File(context.cacheDir, "share")
                dir.deleteRecursively()
                dir.mkdirs()
                session.wipeWithNote(dir)
                val f = File(dir, fileName(session.title, c.mime))
                f.writeBytes(c.bytes)
                f to c.mime
            } catch (e: Exception) {
                Log.w("SliverNotes", "A picture could not be shared", e)
                null
            }
        } ?: return false
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file.first)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = file.second
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    /**
     * Clipboard (the designer): the full original picture, uncropped,
     * with its hidden information taken out as for Share, goes on Android's own clipboard, so it
     * pastes into other apps. It opens nothing; Android shows its own small "copied" preview.
     * The copy sits in the app's cache, clip/ (only the newest is kept), handed over by the
     * FileProvider.
     */
    suspend fun toClipboard(context: Context, session: NoteSession, sha: String): Boolean {
        val file = withContext(NoteIO.dispatcher) {
            try {
                val source = session.imageFile(sha) ?: return@withContext null
                val mime = assetMime(session, sha) ?: return@withContext null
                val c = clean(source, mime) ?: return@withContext null
                val dir = File(context.cacheDir, "clip")
                dir.deleteRecursively()
                dir.mkdirs()
                session.wipeWithNote(dir)
                val f = File(dir, fileName(session.title, c.mime))
                f.writeBytes(c.bytes)
                f
            } catch (e: Exception) {
                Log.w("SliverNotes", "A picture could not be put on the clipboard", e)
                null
            }
        } ?: return false
        return try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val board = context.getSystemService(android.content.ClipboardManager::class.java) ?: return false
            board.setPrimaryClip(android.content.ClipData.newUri(context.contentResolver, "Picture", uri))
            true
        } catch (e: Exception) {
            Log.w("SliverNotes", "A picture could not be put on the clipboard", e)
            false
        }
    }

    private fun assetMime(session: NoteSession, sha: String): String? = session.assetMime(sha)
}
