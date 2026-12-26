package com.atlvscw.slivernotes.storage

import android.content.Context
import android.net.Uri
import com.atlvscw.slivernotes.note.Eraser
import com.atlvscw.slivernotes.note.PageSetup
import com.atlvscw.slivernotes.note.Pens

/**
 * Settings saved in the app itself (item 103.8): which folder was picked, and the dark mode
 * choice (item 57). Clearing the app's data resets them, which brings back the first launch pop-up.
 */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    init {
        PageSetup.forNewNotes = newNoteMargins
        com.atlvscw.slivernotes.note.NewNoteLook.current = newNoteLook
    }

    /** Page size, orientation, template and colors for new notes (item 41; the designer). */
    var newNoteLook: com.atlvscw.slivernotes.note.NewNoteLook
        get() = try {
            com.atlvscw.slivernotes.note.NewNoteLook.parse(prefs.getString("new_note_look", null)?.let { org.json.JSONObject(it) })
        } catch (e: org.json.JSONException) {
            com.atlvscw.slivernotes.note.NewNoteLook()
        }
        set(value) {
            prefs.edit().putString("new_note_look", value.toJson().toString()).commit()
            com.atlvscw.slivernotes.note.NewNoteLook.current = value
        }

    /**
     * The margins a new note starts with (the designer): Top,
     * Bottom, Left, Right and the Equal margins switch, 1 inch all round until changed. Only
     * those are kept; Tab, line spacing and the page header are each note's own.
     */
    var newNoteMargins: PageSetup
        get() {
            val saved = prefs.getString(KEY_NEW_MARGINS, null) ?: return PageSetup.DEFAULT
            return try {
                PageSetup.parse(org.json.JSONObject(saved))
            } catch (e: org.json.JSONException) {
                PageSetup.DEFAULT
            }
        }
        set(value) {
            val kept = PageSetup(top = value.top, bottom = value.bottom, left = value.left, right = value.right, equal = value.equal)
            prefs.edit().putString(KEY_NEW_MARGINS, kept.toJson().toString()).commit()
            PageSetup.forNewNotes = kept
        }

    /** The chosen notes folder, or null if none has been chosen yet. */
    var notesFolder: Uri?
        get() = prefs.getString(KEY_FOLDER, null)?.let(Uri::parse)
        set(value) {
            prefs.edit().putString(KEY_FOLDER, value?.toString()).commit()
        }

    /**
     * The formatting bar's keyboard button (the designer): true keeps the on-screen keyboard
     * away while typing, whatever keyboard is connected. Remembered by the app.
     */
    var softKeyboardOff: Boolean
        get() = prefs.getBoolean(KEY_SOFT_KEYBOARD_OFF, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SOFT_KEYBOARD_OFF, value).commit()
        }

    /**
     * A fresh install starts in silver (light) mode, not the system setting. The mode picked with
     * the drawer's button stays until the button is used again (item 57).
     */
    var darkMode: Boolean
        get() = prefs.getBoolean(KEY_DARK_MODE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DARK_MODE, value).commit()
        }

    /** Sort A to Z (on) or Z to A (off), item 49. */
    var sortAToZ: Boolean
        get() = prefs.getBoolean(KEY_SORT_A_TO_Z, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SORT_A_TO_Z, value).commit()
        }

    /** The Backups switch, on by default; off stops new backups and keeps the old ones (item 105). */
    var backups: Boolean
        get() = prefs.getBoolean(KEY_BACKUPS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BACKUPS, value).commit()
        }

    /** Hide navigation bar while editing (items 5, 86): on unless turned off in the drawer. */
    var hideNavBar: Boolean
        get() = prefs.getBoolean(KEY_HIDE_NAV, true)
        set(value) {
            prefs.edit().putBoolean(KEY_HIDE_NAV, value).commit()
        }

    var matchStyle: Boolean
        get() = prefs.getBoolean(KEY_MATCH_STYLE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_MATCH_STYLE, value).commit()
        }

    /**
     * The drawer's layout switch (item 58): on is the Left layout, the app as it comes; off is
     * the Right layout, for the other hand. On until turned off.
     */
    var leftLayout: Boolean
        get() = prefs.getBoolean(KEY_LEFT_LAYOUT, true)
        set(value) {
            prefs.edit().putBoolean(KEY_LEFT_LAYOUT, value).commit()
        }

    /**
     * Export and bake quality, "High quality" (item 35): off, PDFs, pictures and bakes are made
     * at 300 dots to the inch; on, at 600. The note itself always keeps full quality.
     */
    var highQuality: Boolean
        get() = prefs.getBoolean(KEY_HIGH_QUALITY, false)
        set(value) {
            prefs.edit().putBoolean(KEY_HIGH_QUALITY, value).commit()
        }

    /**
     * Export and bake quality, "Original pictures" (item 36): on, each picture goes into a
     * saved PDF or a bake at its file's full sharpness, laid over the page.
     */
    var originalPictures: Boolean
        get() = prefs.getBoolean(KEY_ORIGINAL_PICTURES, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ORIGINAL_PICTURES, value).commit()
        }

    /**
     * Docx settings (item 702; the designer): the name that fills Author and Last modified by in
     * the .docx properties box, empty until typed.
     */
    var docxAuthor: String
        get() = prefs.getString(KEY_DOCX_AUTHOR, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_DOCX_AUTHOR, value).commit()
        }

    /** Docx settings: how the Keep page color switch starts in the .docx properties box. On until changed. */
    var docxKeepColor: Boolean
        get() = prefs.getBoolean(KEY_DOCX_KEEP_COLOR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DOCX_KEEP_COLOR, value).commit()
        }

    /**
     * Docx settings: the font name each of the three built-in fonts is saved under in a .docx.
     * They start as the fonts the built-in ones are drawn in; a name left empty is its start again.
     */
    var docxFontDefault: String
        get() = prefs.getString(KEY_DOCX_FONT_DEFAULT, null)?.trim()?.ifEmpty { null } ?: DOCX_FONT_DEFAULT
        set(value) {
            prefs.edit().putString(KEY_DOCX_FONT_DEFAULT, value).commit()
        }
    var docxFontSerif: String
        get() = prefs.getString(KEY_DOCX_FONT_SERIF, null)?.trim()?.ifEmpty { null } ?: DOCX_FONT_SERIF
        set(value) {
            prefs.edit().putString(KEY_DOCX_FONT_SERIF, value).commit()
        }
    var docxFontMono: String
        get() = prefs.getString(KEY_DOCX_FONT_MONO, null)?.trim()?.ifEmpty { null } ?: DOCX_FONT_MONO
        set(value) {
            prefs.edit().putString(KEY_DOCX_FONT_MONO, value).commit()
        }

    /**
     * The typing defaults from the drawer's Fonts box (item 86): every note types in them until
     * it picks its own (item 70). Saved now; the note screen uses them when typing comes.
     */
    var typingFont: String
        get() = prefs.getString(KEY_TYPING_FONT, FontStore.DEFAULT) ?: FontStore.DEFAULT
        set(value) {
            prefs.edit().putString(KEY_TYPING_FONT, value).commit()
        }

    /**
     * The font for folder names and note titles (the designer: the Fonts box's "Folders and
     * titles" side). Until it is picked there it is the typing font, as it was before the two
     * were told apart.
     */
    var nameFont: String
        get() = prefs.getString(KEY_NAME_FONT, null) ?: typingFont
        set(value) {
            prefs.edit().putString(KEY_NAME_FONT, value).commit()
        }

    /**
     * The color a new or renamed folder name or note title starts in (the designer), #AARRGGBB.
     * Null until one is picked: names are then shown in the app's own colors.
     */
    var nameColor: Int?
        get() = if (prefs.contains(KEY_NAME_COLOR)) prefs.getInt(KEY_NAME_COLOR, 0) or 0xFF000000.toInt() else null
        set(value) {
            if (value == null) prefs.edit().remove(KEY_NAME_COLOR).commit() else prefs.edit().putInt(KEY_NAME_COLOR, value).commit()
        }

    /** Points, 1 to 64, default 12 (item 70). */
    var typingSize: Int
        get() = prefs.getInt(KEY_TYPING_SIZE, 12).coerceIn(1, 64)
        set(value) {
            prefs.edit().putInt(KEY_TYPING_SIZE, value.coerceIn(1, 64)).commit()
        }

    /** #AARRGGBB, black by default. Picked with the shared color picker once it comes (phase 2). */
    var typingColor: Int
        get() = prefs.getInt(KEY_TYPING_COLOR, 0xFF000000.toInt())
        set(value) {
            prefs.edit().putInt(KEY_TYPING_COLOR, value).commit()
        }

    /**
     * Straighten lines for every pen and brush (item 75): the toolbar's first button and the Pen
     * panel's switch are this one setting. Off by default, as on sheet 08.
     */
    var straightenLines: Boolean
        get() = prefs.getBoolean(KEY_STRAIGHTEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_STRAIGHTEN, value).commit()
        }

    /** Finger drawing (item 80): off by default, so only the pen draws. */
    var fingerDrawing: Boolean
        get() = prefs.getBoolean(KEY_FINGER_DRAWING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_FINGER_DRAWING, value).commit()
        }

    /**
     * The pen last picked (items 85, 106): tapping Pen brings it back. The pen panel picks
     * another (sheet 08); a fresh install starts on the first pen, the Fountain.
     */
    var lastPen: String
        get() = prefs.getString(KEY_LAST_PEN, Pens.FOUNTAIN) ?: Pens.FOUNTAIN
        set(value) {
            prefs.edit().putString(KEY_LAST_PEN, value).commit()
        }

    /** Each pen's size level, 1 to 100, starting at its default (items 8.2, 106). */
    fun penLevel(pen: String): Int = prefs.getInt(KEY_PEN_LEVEL + pen, Pens.spec(pen).defaultLevel).coerceIn(1, 100)

    fun setPenLevel(pen: String, level: Int) {
        prefs.edit().putInt(KEY_PEN_LEVEL + pen, level.coerceIn(1, 100)).commit()
    }

    /**
     * "Pressure changes width" in the pen panel (item 19; sheet 08): off by default. One switch
     * for the pens that have it, as on the pen test page; the Ballpoint never uses it.
     */
    var pressureWidth: Boolean
        get() = prefs.getBoolean(KEY_PRESSURE_WIDTH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PRESSURE_WIDTH, value).commit()
        }

    /**
     * Calligraphy's "L/R" switch in the pen panel (item 18.1): true is L, the nib mirrored for a
     * left hand. R by default.
     */
    var calligraphyLeft: Boolean
        get() = prefs.getBoolean(KEY_CALLIGRAPHY_LEFT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CALLIGRAPHY_LEFT, value).commit()
        }

    /** Each pen's color, plain black to start (items 8.4, 106). */
    fun penColor(pen: String): Int = prefs.getInt(
        KEY_PEN_COLOR + pen,
        // The Highlighter tip starts plain yellow; every other pen and the Marker plain black (item 8.4).
        if (pen == Pens.HIGHLIGHTER) Pens.HIGHLIGHTER_START_COLOR else Pens.START_COLOR,
    )

    fun setPenColor(pen: String, color: Int) {
        prefs.edit().putInt(KEY_PEN_COLOR + pen, color).commit()
    }

    // The pen panel's other picks (items 8.3, 18.3 to 18.5, 106; sheets 08, 08b). Saved as they
    // change and kept for every note. The ink does not use them yet: line styles, the Pencil and
    // the Paintbrush come in the next pen batches.

    /** Line style of the Ballpoint or the Pencil: 0 solid, 1 thin tapered, 2 dashed, 3 dotted. */
    fun penLineStyle(pen: String): Int = prefs.getInt(KEY_PEN_LINE_STYLE + pen, 0).coerceIn(0, 3)

    fun setPenLineStyle(pen: String, style: Int) {
        prefs.edit().putInt(KEY_PEN_LINE_STYLE + pen, style.coerceIn(0, 3)).commit()
    }

    /** Paintbrush style: 0 Smooth (to start), 1 Textured (item 18.3). */
    var brushStyle: Int
        get() = prefs.getInt(KEY_BRUSH_STYLE, 0).coerceIn(0, 1)
        set(value) {
            prefs.edit().putInt(KEY_BRUSH_STYLE, value.coerceIn(0, 1)).commit()
        }

    /** Pencil opacity, 10 to 100%, starting at 63% (item 18.4). */
    var pencilOpacity: Int
        get() = prefs.getInt(KEY_PENCIL_OPACITY, 63).coerceIn(10, 100)
        set(value) {
            prefs.edit().putInt(KEY_PENCIL_OPACITY, value.coerceIn(10, 100)).commit()
        }

    /** Paintbrush opacity, 1 to 100%, starting at 100% (item 18.4). */
    var brushOpacity: Int
        get() = prefs.getInt(KEY_BRUSH_OPACITY, 100).coerceIn(1, 100)
        set(value) {
            prefs.edit().putInt(KEY_BRUSH_OPACITY, value.coerceIn(1, 100)).commit()
        }

    /** The Highlighter tool's tip (item 15): [Pens.HIGHLIGHTER] (flat ends) or [Pens.MARKER] (round ends). */
    var highlighterTip: String
        get() = prefs.getString(KEY_HIGHLIGHTER_TIP, Pens.HIGHLIGHTER).let { if (it == Pens.MARKER) Pens.MARKER else Pens.HIGHLIGHTER }
        set(value) {
            prefs.edit().putString(KEY_HIGHLIGHTER_TIP, value).commit()
        }

    /** Each Highlighter tool tip's opacity, 1 to 100%: the Highlighter starts at 45%, the Marker at 100% (item 15). */
    fun tipOpacity(tip: String): Int =
        prefs.getInt(KEY_TIP_OPACITY + tip, if (tip == Pens.MARKER) 100 else 45).coerceIn(1, 100)

    fun setTipOpacity(tip: String, value: Int) {
        prefs.edit().putInt(KEY_TIP_OPACITY + tip, value.coerceIn(1, 100)).commit()
    }

    /** The Highlighter tool's own Straighten lines switch (sheet 10), off to start (item 17). */
    var highlighterStraighten: Boolean
        get() = prefs.getBoolean(KEY_HIGHLIGHTER_STRAIGHTEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_HIGHLIGHTER_STRAIGHTEN, value).commit()
        }

    /**
     * The Pencil's Tilt slider (the designer): 1 is the upright pen, each step up is wider and
     * lighter, up to full shading. It takes the place of the pen's own lean.
     */
    var pencilTiltStep: Int
        get() = prefs.getInt(KEY_PENCIL_TILT_STEP, 1).coerceIn(1, Pens.PENCIL_TILTS)
        set(value) {
            prefs.edit().putInt(KEY_PENCIL_TILT_STEP, value.coerceIn(1, Pens.PENCIL_TILTS)).commit()
        }

    /**
     * The "Tilt starts at" angle of the Pencil's old pen tilt, 20 to 60 degrees (item 18.5). No
     * longer on the pen panel; kept so strokes drawn with pen tilt still say what they were drawn with.
     */
    var pencilTilt: Int
        get() = prefs.getInt(KEY_PENCIL_TILT, 58).coerceIn(20, 60)
        set(value) {
            prefs.edit().putInt(KEY_PENCIL_TILT, value.coerceIn(20, 60)).commit()
        }

    /** The Smooth brush's Taper slider, 1 to 5, starting at 3 (the designer). */
    var brushTaper: Int
        get() = prefs.getInt(KEY_BRUSH_TAPER, 3).coerceIn(1, Pens.BRUSH_TAPERS)
        set(value) {
            prefs.edit().putInt(KEY_BRUSH_TAPER, value.coerceIn(1, Pens.BRUSH_TAPERS)).commit()
        }

    /** The Paintbrush's Paint mixing switch, off to start (item 18.3.4). */
    var paintMixing: Boolean
        get() = prefs.getBoolean(KEY_PAINT_MIXING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PAINT_MIXING, value).commit()
        }

    /**
     * Customize toolbar (item 82): the order of the 13 buttons before Customize, by their keys
     * (ui/NoteToolbar.kt, ToolbarButtons), and the ones hidden. Both belong to the app's tool
     * settings (item 106). Keys missing from a saved order are put back at their usual place.
     */
    var toolbarOrder: List<String>
        get() {
            val all = com.atlvscw.slivernotes.ui.ToolbarButtons.ORDER
            val saved = prefs.getString(KEY_TOOLBAR_ORDER, null)?.split(',')?.filter { it in all }?.distinct() ?: return all
            val out = saved.toMutableList()
            for ((i, k) in all.withIndex()) if (k !in out) out.add(i.coerceAtMost(out.size), k)
            return out
        }
        set(value) {
            prefs.edit().putString(KEY_TOOLBAR_ORDER, value.joinToString(",")).commit()
        }

    var toolbarHidden: Set<String>
        get() = prefs.getString(KEY_TOOLBAR_HIDDEN, null)?.split(',')
            ?.filter { it.isNotEmpty() && it !in com.atlvscw.slivernotes.ui.ToolbarButtons.ALWAYS_SHOWN }?.toSet()
            ?: emptySet()
        set(value) {
            prefs.edit().putString(KEY_TOOLBAR_HIDDEN, value.joinToString(",")).commit()
        }

    /**
     * The eraser's settings (items 22 to 25, 106; sheet 11): Area eraser and size 4 to start, as
     * on sheet 11, both "only" switches off. They stay as last set, in every note.
     */
    /**
     * The lasso's settings (item 28): Lasso (not Rectangle) and "Include partially selected
     * objects" on to start. They stay as last set, in every note.
     */
    var lassoRect: Boolean
        get() = prefs.getBoolean(KEY_LASSO_RECT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LASSO_RECT, value).commit()
        }

    /**
     * Width and color (the designer): the width level (1 to 100, each pen's own range, item 8.1)
     * and the color its swipe gives pen strokes. Level 30 and black to start; they stay as last set.
     */
    var widthColorLevel: Int
        get() = prefs.getInt(KEY_WC_LEVEL, 30).coerceIn(1, 100)
        set(value) {
            prefs.edit().putInt(KEY_WC_LEVEL, value.coerceIn(1, 100)).commit()
        }

    var widthColorColor: Int
        get() = prefs.getInt(KEY_WC_COLOR, 0xFF000000.toInt())
        set(value) {
            prefs.edit().putInt(KEY_WC_COLOR, value).commit()
        }

    var lassoPartial: Boolean
        get() = prefs.getBoolean(KEY_LASSO_PARTIAL, true)
        set(value) {
            prefs.edit().putBoolean(KEY_LASSO_PARTIAL, value).commit()
        }

    var eraserMode: Int
        get() = prefs.getInt(KEY_ERASER_MODE, Eraser.AREA).coerceIn(Eraser.STROKE, Eraser.AREA)
        set(value) {
            prefs.edit().putInt(KEY_ERASER_MODE, value).commit()
        }

    var eraserSize: Int
        get() = prefs.getInt(KEY_ERASER_SIZE, 4).coerceIn(Eraser.MIN_SIZE, Eraser.MAX_SIZE)
        set(value) {
            prefs.edit().putInt(KEY_ERASER_SIZE, value.coerceIn(Eraser.MIN_SIZE, Eraser.MAX_SIZE)).commit()
        }

    var eraseHighlighterOnly: Boolean
        get() = prefs.getBoolean(KEY_ERASE_HIGHLIGHTER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ERASE_HIGHLIGHTER, value).commit()
        }

    var eraseTapeOnly: Boolean
        get() = prefs.getBoolean(KEY_ERASE_TAPE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ERASE_TAPE, value).commit()
        }

    // ---- Calculator (the designer) ----

    /** The Scientific switch, off to start; it stays as last set. */
    var calcScientific: Boolean
        get() = prefs.getBoolean("calc_scientific", false)
        set(value) {
            prefs.edit().putBoolean("calc_scientific", value).commit()
        }

    // ---- Laser pointer (item 79; the designer, Laser_Pointer_Mock_3) ----

    /** Rainbow (on to start) or one color. */
    var laserRainbow: Boolean
        get() = prefs.getBoolean("laser_rainbow", true)
        set(value) {
            prefs.edit().putBoolean("laser_rainbow", value).commit()
        }

    /** The Size slider, 1 to 100, 30 to start. */
    var laserSize: Int
        get() = prefs.getInt("laser_size", 30).coerceIn(1, 100)
        set(value) {
            prefs.edit().putInt("laser_size", value.coerceIn(1, 100)).commit()
        }

    /** The single color, red to start. */
    var laserColor: Int
        get() = prefs.getInt("laser_color", 0xFFFF2A2A.toInt())
        set(value) {
            prefs.edit().putInt("laser_color", value or 0xFF000000.toInt()).commit()
        }

    // ---- Tape (item 100; sheets 17, 34, 35; the designer) ----

    /** Thickness, 8 to 160 dp (sheet 17 shows 40). */
    var tapeThickness: Int
        get() = prefs.getInt("tape_thickness", 40).coerceIn(8, 160)
        set(value) {
            prefs.edit().putInt("tape_thickness", value.coerceIn(8, 160)).commit()
        }

    /** The Tape tool's own Straighten lines switch, on to start (item 100). */
    var tapeStraighten: Boolean
        get() = prefs.getBoolean("tape_straighten", true)
        set(value) {
            prefs.edit().putBoolean("tape_straighten", value).commit()
        }

    /**
     * "Adjust thickness to text", off to start: over typed text the tape fits the line under it
     * (the designer: no preset buttons).
     */
    var tapeAdjust: Boolean
        get() = prefs.getBoolean("tape_adjust", false)
        set(value) {
            prefs.edit().putBoolean("tape_adjust", value).commit()
        }

    /**
     * The Highlighter tool's "Adjust thickness to text" (item 15; the designer), for
     * both tips, off to start: a stroke started on a typed line is as thick as that line's letters.
     */
    var highlighterAdjust: Boolean
        get() = prefs.getBoolean("highlighter_adjust", false)
        set(value) {
            prefs.edit().putBoolean("highlighter_adjust", value).commit()
        }

    /**
     * The Highlighter tool's "Tint entire page" (the designer), for both tips, off to start:
     * while it is on, a touch on a page tints the whole page with the tip's color and opacity
     * and draws no stroke.
     */
    var highlighterTint: Boolean
        get() = prefs.getBoolean("highlighter_tint", false)
        set(value) {
            prefs.edit().putBoolean("highlighter_tint", value).commit()
        }

    /** The fine linen weave, a tap on, tap off switch (sheet 35). */
    var tapeLinen: Boolean
        get() = prefs.getBoolean("tape_linen", false)
        set(value) {
            prefs.edit().putBoolean("tape_linen", value).commit()
        }

    /** The tape's color, #74778C to start. */
    var tapeColor: Int
        get() = prefs.getInt("tape_color", 0xFF74778C.toInt())
        set(value) {
            prefs.edit().putInt("tape_color", value or 0xFF000000.toInt()).commit()
        }

    /** The Pattern tab's pick (Plain to start) and which tab shows. */
    var tapePattern: String
        get() = prefs.getString("tape_pattern", "plain") ?: "plain"
        set(value) {
            prefs.edit().putString("tape_pattern", value).commit()
        }

    var tapePatternTab: Boolean
        get() = prefs.getBoolean("tape_pattern_tab", false)
        set(value) {
            prefs.edit().putBoolean("tape_pattern_tab", value).commit()
        }

    internal companion object {
        const val KEY_ERASER_MODE = "eraser_mode"
        const val KEY_LASSO_RECT = "lasso_rect"
        const val KEY_LASSO_PARTIAL = "lasso_partial"
        const val KEY_WC_LEVEL = "width_color_level"
        const val KEY_WC_COLOR = "width_color_color"
        const val KEY_TOOLBAR_ORDER = "toolbar_order"
        const val KEY_TOOLBAR_HIDDEN = "toolbar_hidden"
        const val KEY_ERASER_SIZE = "eraser_size"
        const val KEY_ERASE_HIGHLIGHTER = "erase_highlighter_only"
        const val KEY_ERASE_TAPE = "erase_tape_only"
        const val FILE = "app_settings"
        const val KEY_LAST_PEN = "last_pen"
        const val KEY_PEN_LEVEL = "pen_level_"
        const val KEY_PEN_COLOR = "pen_color_"
        const val KEY_PRESSURE_WIDTH = "pressure_changes_width"
        const val KEY_CALLIGRAPHY_LEFT = "calligraphy_left_hand"
        const val KEY_PEN_LINE_STYLE = "pen_line_style_"
        const val KEY_BRUSH_STYLE = "brush_style"
        const val KEY_PENCIL_OPACITY = "pencil_opacity"
        const val KEY_HIGHLIGHTER_TIP = "highlighter_tip"
        const val KEY_TIP_OPACITY = "tip_opacity_"
        const val KEY_HIGHLIGHTER_STRAIGHTEN = "highlighter_straighten"
        const val KEY_BRUSH_OPACITY = "brush_opacity"
        const val KEY_PENCIL_TILT = "pencil_tilt_starts_at"
        const val KEY_PENCIL_TILT_STEP = "pencil_tilt_step"
        const val KEY_PAINT_MIXING = "paint_mixing"
        const val KEY_BRUSH_TAPER = "brush_taper"
        const val KEY_FOLDER = "notes_folder"
        const val KEY_DARK_MODE = "dark_mode"
        const val KEY_SORT_A_TO_Z = "sort_a_to_z"
        const val KEY_BACKUPS = "backups"
        const val KEY_HIDE_NAV = "hide_nav_bar"
        const val KEY_MATCH_STYLE = "match_style"
        const val KEY_LEFT_LAYOUT = "left_layout"
        const val KEY_HIGH_QUALITY = "export_high_quality"
        const val KEY_ORIGINAL_PICTURES = "export_original_pictures"
        const val KEY_DOCX_AUTHOR = "docx_author"
        const val KEY_DOCX_KEEP_COLOR = "docx_keep_page_color"
        const val KEY_DOCX_FONT_DEFAULT = "docx_font_default"
        const val KEY_DOCX_FONT_SERIF = "docx_font_serif"
        const val KEY_DOCX_FONT_MONO = "docx_font_mono"
        const val DOCX_FONT_DEFAULT = "Roboto"
        const val DOCX_FONT_SERIF = "Noto Serif"
        const val DOCX_FONT_MONO = "Droid Sans Mono"
        const val KEY_NEW_MARGINS = "new_note_margins"
        const val KEY_TYPING_FONT = "typing_font"
        const val KEY_NAME_FONT = "name_font"
        const val KEY_NAME_COLOR = "name_color"
        const val KEY_TYPING_SIZE = "typing_size"
        const val KEY_TYPING_COLOR = "typing_color"
        const val KEY_STRAIGHTEN = "straighten_lines"
        const val KEY_SOFT_KEYBOARD_OFF = "soft_keyboard_off"
        const val KEY_FINGER_DRAWING = "finger_drawing"
    }
}
