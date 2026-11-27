package com.atlvscw.slivernotes.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/** Access to the notes folder the user picked with Android's folder picker (item 103). */
object NotesFolder {
    private const val ACCESS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /** Keeps access to the picked folder after the app closes. */
    fun keepAccess(context: Context, folder: Uri) {
        context.contentResolver.takePersistableUriPermission(folder, ACCESS)
    }

    /** Gives up access to a folder no longer used. Nothing in it is moved or deleted (item 103.4). */
    fun giveUpAccess(context: Context, folder: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(folder, ACCESS)
        } catch (_: SecurityException) {
            // Access was already gone.
        }
    }

    /**
     * True when the folder can be found and opened right now. False when, for example, the SD card
     * is out or the folder was deleted (item 103.9).
     */
    fun isReachable(context: Context, folder: Uri): Boolean {
        val stillAllowed = context.contentResolver.persistedUriPermissions.any {
            it.uri == folder && it.isReadPermission && it.isWritePermission
        }
        if (!stillAllowed) return false
        return try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(
                folder,
                DocumentsContract.getTreeDocumentId(folder),
            )
            context.contentResolver.query(
                doc,
                arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),
                null,
                null,
                null,
            )?.use { cursor ->
                cursor.moveToFirst() &&
                    cursor.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR
            } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
