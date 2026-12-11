package com.atlvscw.slivernotes.storage

import kotlin.math.roundToInt
import android.content.Context
import android.net.Uri
import org.json.JSONObject

/**
 * The small settings file inside each folder that keeps that folder's color and star (item 103.6),
 * so they come back when the storage folder is picked again or copied.
 */
object FolderSettings {
    const val FILE_NAME = ".sliver-folder.json"

    /**
     * A folder's own cover picture (the designer), kept inside the folder next to its settings
     * file: 448 x 600, WebP. Like the settings file it is never shown as a note.
     */
    const val COVER_FILE = ".sliver-folder-cover.webp"

    /** Sliver purple, the color of a folder with none picked (item 55). */
    const val DEFAULT_COLOR = 0xFF4700B5.toInt()

    /**
     * [nameFont] is the font the folder's name is shown in (the designer): the Fonts box's font
     * when the folder was made or last renamed. Null means the app's own font when read, and
     * "leave it as it is" when written, so saving a color or star never changes it.
     */
    data class Values(
        val color: Int = DEFAULT_COLOR,
        val starred: Boolean = false,
        val nameFont: String? = null,
        /**
         * The folder's cover (the designer), as a note has one: [coverKind] "color" (the color
         * in [pattern], one of CoverPatterns' IDs, "plain" for none) or "image" (the picture in
         * [COVER_FILE]). Null when written means "leave it as it is", like [nameFont].
         */
        val coverKind: String? = null,
        val pattern: String? = null,
        /**
         * The color of the folder's name and folder symbol (the designer); null is the app's
         * own choice for the cover. It is written only together with a cover ([coverKind]).
         */
        val nameColor: Int? = null,
        /**
         * The Fonts box's "Folders and titles" color when the folder is made or renamed
         * (the designer): written as the folder's name color by itself, with no cover. Null
         * leaves the name color as it is.
         */
        val startNameColor: Int? = null,
        /**
         * The title panel on the cover (the designer): one of TitleFrames' IDs, "none" for no
         * panel, "soft" for the soft dark band. Null when read means it was never set (a picture
         * cover then has the soft dark band, as before); it is written only together with a
         * cover ([coverKind]).
         */
        val panel: String? = null,
        /** The color the title panel is filled in with; null is line work only. */
        val panelFill: Int? = null,
        /**
         * Where the name and its title panel sit on the cover, set with the Cover box's slider
         * (item 25): the name's middle as a part of the cover's height. Null is the middle.
         */
        val nameY: Float? = null,
    )

    /** Reads the settings file document. Missing or unreadable files give the defaults. */
    fun read(context: Context, settingsFile: Uri?): Values {
        if (settingsFile == null) return Values()
        return try {
            val text = context.contentResolver.openInputStream(settingsFile)?.use {
                it.readBytes().decodeToString()
            } ?: return Values()
            val json = JSONObject(text)
            Values(
                color = parseColor(json.optString("color")) ?: DEFAULT_COLOR,
                starred = json.optBoolean("starred", false),
                nameFont = json.optString("nameFont").takeIf { it.isNotEmpty() },
                coverKind = json.optJSONObject("cover")?.optString("kind")?.takeIf { it.isNotEmpty() },
                pattern = json.optJSONObject("cover")?.optString("pattern")?.takeIf { it.isNotEmpty() },
                nameColor = parseColor(json.optString("nameColor")),
                panel = json.optJSONObject("titlePanel")?.optString("frame")?.takeIf { it.isNotEmpty() },
                panelFill = json.optJSONObject("titlePanel")?.let { parseColor(it.optString("fill")) },
                nameY = json.optDouble("nameY").takeIf { !it.isNaN() }?.toFloat(),
            )
        } catch (_: Exception) {
            Values()
        }
    }

    /**
     * Saves the folder's color and star into its settings file, making the file if the folder has
     * none yet. Other fields already in the file are kept.
     */
    fun write(context: Context, tree: Uri, folderDocId: String, values: Values) {
        val existing = Docs.child(context, tree, folderDocId, FILE_NAME)
        val json = existing?.let {
            try {
                JSONObject(Docs.readBytes(context, Docs.uri(tree, it.docId)).decodeToString())
            } catch (_: Exception) {
                null
            }
        } ?: JSONObject()
        json.put("color", "#%06X".format(values.color and 0xFFFFFF))
        json.put("starred", values.starred)
        values.nameFont?.let { json.put("nameFont", it) }
        values.startNameColor?.let { json.put("nameColor", "#%06X".format(it and 0xFFFFFF)) }
        if (values.coverKind != null) {
            json.put("cover", JSONObject().put("kind", values.coverKind).put("pattern", values.pattern ?: "plain"))
            if (values.nameColor != null) json.put("nameColor", "#%06X".format(values.nameColor and 0xFFFFFF))
            else json.remove("nameColor")
            if (values.panel != null) {
                val panel = JSONObject().put("frame", values.panel)
                if (values.panelFill != null) panel.put("fill", "#%06X".format(values.panelFill and 0xFFFFFF))
                json.put("titlePanel", panel)
            } else {
                json.remove("titlePanel")
            }
            if (values.nameY != null) json.put("nameY", (values.nameY * 1000f).roundToInt() / 1000.0)
            else json.remove("nameY")
        }
        val docId = existing?.docId ?: Docs.createFile(context, tree, folderDocId, FILE_NAME)
        Docs.writeBytes(context, Docs.uri(tree, docId), json.toString(2).toByteArray(Charsets.UTF_8))
    }

    /**
     * Saves a folder's cover (the designer): its color, and either the color's [pattern] or its
     * own [picture]. A new picture is written into [COVER_FILE] first. With [kind] "image" and
     * no [picture], the picture the folder already has is kept.
     */
    fun writeCover(
        context: Context,
        tree: Uri,
        folderDocId: String,
        color: Int,
        starred: Boolean,
        kind: String,
        pattern: String,
        picture: ByteArray?,
        nameColor: Int? = null,
        panel: String? = null,
        panelFill: Int? = null,
        nameY: Float? = null,
    ) {
        if (picture != null) {
            val docId = Docs.child(context, tree, folderDocId, COVER_FILE)?.docId
                ?: Docs.createFile(context, tree, folderDocId, COVER_FILE)
            Docs.writeBytes(context, Docs.uri(tree, docId), picture)
        }
        write(context, tree, folderDocId, Values(color, starred, coverKind = kind, pattern = pattern, nameColor = nameColor, panel = panel, panelFill = panelFill, nameY = nameY))
    }

    /** Reads a folder's settings by its document ID. */
    fun readFolder(context: Context, tree: Uri, folderDocId: String): Values =
        read(context, Docs.child(context, tree, folderDocId, FILE_NAME)?.let { Docs.uri(tree, it.docId) })

    private fun parseColor(hex: String): Int? {
        val digits = hex.removePrefix("#")
        if (digits.length != 6) return null
        return digits.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
    }
}
