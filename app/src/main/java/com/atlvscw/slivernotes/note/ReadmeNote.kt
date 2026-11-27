package com.atlvscw.slivernotes.note

import android.content.Context
import com.atlvscw.slivernotes.proto.Item
import com.atlvscw.slivernotes.proto.Page
import com.atlvscw.slivernotes.proto.Paragraph
import com.atlvscw.slivernotes.proto.Rect
import com.atlvscw.slivernotes.proto.Run
import com.atlvscw.slivernotes.proto.TextBlock
import org.json.JSONArray

/*
 * The Readme note (the designer; handoff items 371 to 374, rule 22). The drawer's Readme row asks
 * "Put a Readme note about Sliver on your home screen?"; Yes makes a new note from this. Every Yes
 * makes a new one ("Readme", then "Readme (1)" and so on); a Readme already made is never changed.
 *
 * The words are in assets/readme_note.txt, the one copy kept matching the app (rule 22): "# " is
 * the big title, "## " a heading, a line in ** a bold line, "N. **Label:** rest" a numbered line.
 * Everything above the "## Start" line is a note for the coding chats and left out.
 *
 * Look (mocks Readme_Mock_1 to 7, then Readme_Mock_9, the designer): plain gray pages with no lines
 * (template blank), black typing in the app's own font, half inch margins. One continuous text:
 * a section that runs past the bottom of a page goes on at the top of the next, with no set page
 * breaks; a blank line between parts is a thin gap. Numbered lines use a hanging indent and a
 * Tab, so wrapped lines start under the words, not under the number.
 */
object ReadmeNote {
    const val TITLE = "Readme"
    private const val PAGE_COLOR = "#FFD9DAE0"
    private const val LINE_COLOR = "#FFD9DAE0"
    private const val INK = 0xFF000000.toInt()

    private const val TITLE_SIZE = 54f
    private const val LEAD_SIZE = 18f
    private const val HEADING_SIZE = 20f
    private const val BODY_SIZE = 13f
    private const val GAP_SIZE = 4f

    /** Half inch margins all round: it is not a paper (the designer). */
    private val SETUP = PageSetup(top = PageSetup.INCH / 2f, bottom = PageSetup.INCH / 2f, left = PageSetup.INCH / 2f, right = PageSetup.INCH / 2f)

    /** The note's .sliver file as bytes. */
    fun bytes(context: Context, writer: String): ByteArray {
        val text = context.assets.open("readme_note.txt").use { it.readBytes().toString(Charsets.UTF_8) }
        // One text, cut into pages where each page is full, the way typing runs on to the next
        // page (handoff item 269): every page after the first goes on from the one before.
        val all = TextBlock.newBuilder().addAllParagraphs(paragraphsOf(text)).setFrame(Rect.newBuilder()).build()
        val on = TypedText.On(NoteFormat.LETTER_WIDTH.toFloat(), NoteFormat.LETTER_HEIGHT.toFloat(), SETUP)
        var rest = TypedText.rich(all)
        var flows = false
        var mid = false
        val items = ArrayList<Item>()
        while (true) {
            val at = TypedText.fitAt(rest, on, mid)
            if (at < 0 || items.size >= 20) {
                items += TypedText.item(NoteFormat.newItemId(), null, rest, flows, mid)
                break
            }
            val cut = TypedText.cut(rest, at)
            items += TypedText.item(NoteFormat.newItemId(), null, cut.head, flows, mid)
            rest = cut.tail
            flows = true
            mid = cut.mid
        }
        val pages = items.map { Page.newBuilder().setFormatVersion(NoteFormat.FORMAT_VERSION).addItems(it).build().toByteArray() }
        val ids = pages.map { NoteFormat.newPageId() }
        val hashes = pages.map { NoteFormat.sha256(it) }
        val manifest = Manifest.newNote(writer, ids[0], hashes[0])
        val json = manifest.json
        json.put("pageSize", org.json.JSONObject().put("width", NoteFormat.LETTER_WIDTH).put("height", NoteFormat.LETTER_HEIGHT))
        json.put(
            "defaults",
            org.json.JSONObject().put("template", "blank").put("pageColor", PAGE_COLOR).put("lineColor", LINE_COLOR),
        )
        // The Readme always has its half inch margins, whatever new notes start with.
        json.put("margins", SETUP.toJson())
        val entries = JSONArray()
        for (i in pages.indices) {
            entries.put(
                Manifest.newPageEntry(ids[i], hashes[i])
                    .put("template", "blank").put("pageColor", PAGE_COLOR).put("lineColor", LINE_COLOR),
            )
        }
        json.put("pages", entries)
        json.optJSONObject("view")?.put("pageId", ids[0])

        val out = java.io.ByteArrayOutputStream()
        val zip = ZipWriter(out)
        zip.addStored(NoteFormat.MIMETYPE_ENTRY, NoteFormat.MIMETYPE.toByteArray(Charsets.US_ASCII))
        for (i in pages.indices) zip.addDeflated(NoteFormat.pageEntry(ids[i]), pages[i])
        zip.addDeflated(NoteFormat.MANIFEST_ENTRY, manifest.toBytes())
        zip.finish()
        return out.toByteArray()
    }

    /** The text's paragraphs, from the "## Start" line on. */
    private fun paragraphsOf(text: String): List<Paragraph> {
        val page = ArrayList<Paragraph>()
        var started = false
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line == START) {
                started = true
                continue
            }
            if (!started) continue
            when {
                // A blank line between parts is a thin gap, not a full line (the designer: too much empty space).
                line.isEmpty() -> if (page.isNotEmpty() && page.last().runsList.any { it.text.isNotEmpty() }) page += para(listOf(run("", GAP_SIZE)))
                line.startsWith("# ") -> page += para(listOf(run(line.removePrefix("# "), TITLE_SIZE, bold = true)))
                line.startsWith("## ") -> page += para(listOf(run(line.removePrefix("## "), HEADING_SIZE, bold = true)))
                line.startsWith("**") && line.endsWith("**") ->
                    page += para(listOf(run(line.removeSurrounding("**"), LEAD_SIZE, bold = true)))
                else -> {
                    val m = NUMBERED.matchEntire(line)
                    if (m != null) {
                        page += para(listOf(run(m.groupValues[1] + ".\t", BODY_SIZE)) + runs(m.groupValues[2]), hanging = true)
                    } else {
                        page += para(runs(line))
                    }
                }
            }
        }
        // No gap left hanging at the end.
        while (page.isNotEmpty() && page.last().runsList.all { it.text.isEmpty() }) page.removeAt(page.size - 1)
        return page
    }

    /** Body text with **bold** parts. */
    private fun runs(s: String): List<Run> {
        val out = ArrayList<Run>()
        val parts = s.split("**")
        for ((i, part) in parts.withIndex()) if (part.isNotEmpty()) out += run(part, BODY_SIZE, bold = i % 2 == 1)
        return out.ifEmpty { listOf(run("", BODY_SIZE)) }
    }

    private fun run(s: String, size: Float, bold: Boolean = false): Run =
        Run.newBuilder().setText(s).setSize(size).setColor(INK).setBold(bold).build()

    private fun para(runs: List<Run>, hanging: Boolean = false): Paragraph =
        Paragraph.newBuilder().addAllRuns(runs).setHanging(hanging).build()

    private const val START = "## Start"
    private val NUMBERED = Regex("""(\d+)\. (.*)""")
}
