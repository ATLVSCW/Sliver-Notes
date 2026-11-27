package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.storage.Docs
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Changes made to a closed note's file from the home or folder screen. */
object NoteFiles {

    /**
     * Stars or unstars a note (item 50). The star is saved inside the note's file (item 103.6), so
     * only manifest.json is written again; every other entry is copied as it is.
     */
    fun setStarred(context: Context, uri: Uri, starred: Boolean) {
        rewriteManifest(context, uri) { it.starred = starred }
    }

    /**
     * Cover (item 43, sheet 24): saves the note's cover inside its file (item 103.6). [cover] is
     * the manifest's cover field (Appendix B section 4 field 9). For a new image cover, [image] is
     * the picture, added to the note's assets once (section 6 rule 2), and [square] the tile's
     * picture already cropped, kept as cache/cover.webp so tiles never read the whole picture
     * (section 9, loading rule 4). Any other cover drops cache/cover.webp. An image cover kept as
     * it was passes [keepPicture], so the cached picture stays.
     */
    fun setCover(
        context: Context,
        uri: Uri,
        cover: org.json.JSONObject,
        image: PreparedPicture?,
        square: ByteArray?,
        keepPicture: Boolean = false,
    ) {
        var assetName: String? = null
        rewriteManifest(context, uri, skip = { name -> name == NoteFormat.COVER_ENTRY && !keepPicture }, add = { zw, existing ->
            assetName?.let { name -> if (name !in existing) zw.addStoredFile(name, image!!.file) }
            if (square != null) zw.addStored(NoteFormat.COVER_ENTRY, square)
        }) { m ->
            if (image != null) {
                m.addImageAsset(image.sha, image.mime, image.bytes, image.width, image.height)
                assetName = "assets/${image.sha}.${NoteFormat.assetExtension(image.mime)}"
            }
            m.cover = cover
        }
    }

    /**
     * Writes the note file again with [edit] applied to its manifest: a full new file is made
     * and checked first, then it replaces the original and is checked again (section 7, note 4).
     * Entries for which [skip] is true are left out; [add] writes new entries, told which names
     * the file already has.
     */
    private fun rewriteManifest(
        context: Context,
        uri: Uri,
        skip: (String) -> Boolean = { false },
        add: (ZipWriter, Set<String>) -> Unit = { _, _ -> },
        edit: (Manifest) -> Unit,
    ) {
        val out = File(context.cacheDir, "manifest-${System.nanoTime()}.sliver")
        try {
            FileSource.open(context, uri).use { src ->
                val zip = ZipReader(src)
                val manifest = Manifest.parse(zip.read(zip.entry(NoteFormat.MANIFEST_ENTRY) ?: throw IOException("No manifest")))
                edit(manifest)
                FileOutputStream(out).use { fos ->
                    val bos = BufferedOutputStream(fos, 64 * 1024)
                    val zw = ZipWriter(bos)
                    val written = HashSet<String>()
                    for (e in zip.entries) {
                        if (e.name == NoteFormat.MANIFEST_ENTRY || skip(e.name)) continue
                        zip.copyRaw(e, zw)
                        written += e.name
                    }
                    add(zw, written)
                    zw.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
                    zw.finish()
                    bos.flush()
                    fos.fd.sync()
                }
            }
            if (!NoteDocs.isValidNote(out)) throw IOException("The note file did not check out")
            NoteDocs.overwrite(context, uri, out)
            if (!NoteDocs.isValidNote(context, uri)) throw IOException("The note file did not check out after writing")
        } finally {
            out.delete()
        }
    }

    /**
     * Duplicate (item 51): a copy of the whole note in the same folder. The file name is the title,
     * so the copy follows the name clash rule: "Name (1)", "Name (2)".
     */
    fun duplicate(context: Context, tree: Uri, parentDocId: String, docId: String, title: String) {
        val newTitle = Docs.uniqueBase(context, tree, parentDocId, title, NoteDocs.EXTENSION)
        val newDoc = Docs.createFile(context, tree, parentDocId, "$newTitle${NoteDocs.EXTENSION}")
        val newUri = Docs.uri(tree, newDoc)
        try {
            Docs.copyFileBytes(context, Docs.uri(tree, docId), newUri)
            if (!NoteDocs.isValidNote(context, newUri)) throw IOException("The copy did not check out")
        } catch (e: Exception) {
            Docs.delete(context, tree, newDoc)
            throw e
        }
    }
}
