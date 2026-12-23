package com.atlvscw.slivernotes.note

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.storage.Library
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * A file handed over from a file manager's Open with list (Appendix B section 2 rules 1.1 to
 * 1.3). A .sliver note opens as before ([IncomingNote]). A PDF or a picture
 * becomes a new note exactly as the open file button makes one ([PdfNotes], [PictureNotes]), but
 * always as a loose note on home, "Name (1)" if the name is taken; the original is only read.
 * A .docx becomes a new note the same way ([DocxNotes]), named after the file.
 * Text files (.txt, .md) wait until typing is built (rule 1.3: a type is offered only once the app
 * can convert it).
 */
object IncomingFile {

    enum class Kind { NOTE, PDF, PICTURE, DOCX }

    /** What the file is, by its type and its first bytes; a file of no known kind is tried as a note. */
    fun kindOf(context: Context, incoming: Uri): Kind {
        val app = context.applicationContext
        val named: String? = try {
            app.contentResolver.getType(incoming)
        } catch (_: Exception) {
            null
        }
        val type = (named ?: "").lowercase(Locale.ROOT)
        val head = ByteArray(38)
        val n = try {
            app.contentResolver.openInputStream(incoming)?.use { input ->
                var got = 0
                while (got < head.size) {
                    val r = input.read(head, got, head.size - got)
                    if (r < 0) break
                    got += r
                }
                got
            } ?: 0
        } catch (_: Exception) {
            0
        }
        fun starts(vararg bytes: Int): Boolean =
            n >= bytes.size && bytes.indices.all { (head[it].toInt() and 0xFF) == bytes[it] }
        fun at(offset: Int, text: String): Boolean =
            n >= offset + text.length && text.indices.all { head[offset + it].toInt().toChar() == text[it] }
        return when {
            at(0, "%PDF") -> Kind.PDF
            // A .sliver note is a zip whose first file is named "mimetype"; a .docx is a zip too,
            // with its words in a file of a set name.
            at(0, "PK") && at(30, "mimetype") -> Kind.NOTE
            at(0, "PK") -> if (isDocx(app, incoming, type)) Kind.DOCX else Kind.NOTE
            starts(0xFF, 0xD8) || starts(0x89, 0x50, 0x4E, 0x47) || at(0, "GIF8") || at(0, "BM") ||
                (at(0, "RIFF") && at(8, "WEBP")) ||
                // HEIC, HEIF and AVIF pictures (a video starts the same way, with another name after it).
                (at(4, "ftyp") && (at(8, "hei") || at(8, "hev") || at(8, "mif1") || at(8, "msf1") || at(8, "avif"))) -> Kind.PICTURE
            type == "application/pdf" -> Kind.PDF
            type.startsWith("image/") -> Kind.PICTURE
            else -> Kind.NOTE
        }
    }

    private fun isDocx(app: Context, incoming: Uri, type: String): Boolean {
        if (type == Docx.MIME) return true
        return try {
            app.contentResolver.openInputStream(incoming)?.let { DocxRead.isDocx(it) } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /** Brings the file in. The file work runs on the note thread, so it never overlaps a note being saved. */
    suspend fun bring(context: Context, tree: Uri, incoming: Uri, kind: Kind, nameFont: String?): IncomingNote.Result {
        val app = context.applicationContext
        val root = Library.rootDocId(tree)
        return when (kind) {
            Kind.NOTE -> withContext(NoteIO.dispatcher) { IncomingNote.bring(app, tree, incoming) }
            Kind.PDF -> withContext(NoteIO.dispatcher) {
                try {
                    val pdf = PdfAssets.prepare(app, incoming)
                    IncomingNote.Result.Open(PdfNotes.create(app, tree, root, pdf.title, listOf(pdf), nameFont), root)
                } catch (_: PdfLockedException) {
                    IncomingNote.Result.Problem("This PDF has a password. Sliver Notes cannot add password PDFs.")
                } catch (_: Exception) {
                    IncomingNote.Result.Problem("This file is not a PDF Sliver Notes can open.")
                }
            }
            Kind.DOCX -> try {
                IncomingNote.Result.Open(DocxNotes.create(app, tree, root, incoming, nameFont), root)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                IncomingNote.Result.Problem("This file is not a .docx Sliver Notes can open.")
            }
            Kind.PICTURE -> {
                val pic = Pictures.prepare(app, incoming)
                    ?: return IncomingNote.Result.Problem("This picture could not be opened.")
                withContext(NoteIO.dispatcher) {
                    try {
                        IncomingNote.Result.Open(PictureNotes.create(app, tree, root, PictureNotes.TITLE, listOf(pic), nameFont), root)
                    } catch (_: Exception) {
                        IncomingNote.Result.Problem("The note could not be made.")
                    }
                }
            }
        }
    }
}
