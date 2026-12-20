package tv.roxy.tv.player

/**
 * The fonts libass is pointed at (through fontconfig aliases: [MpvPlayer]'s fonts.conf) for
 * the families a subtitle names when its file does not carry them.
 *
 * First the fonts made with the widths of the ones they stand in for: the same table as the
 * server's for the web (server/internal/api/standinfont.go; [FontAliasesTest] holds the two
 * alike), so a line is as wide in the app as on the web and as on Windows. Measured as
 * libass sizes a font (by its whole cell, win ascent + descent) over real tracks of the
 * library against the Windows originals other files carry (2026-12-20): Liberation Sans for
 * Arial, Helvetica and sans-serif 0.0%, for Trebuchet MS +2.3% (Fira Sans was -2.6%, but the
 * web has none to serve); Liberation Serif for Times New Roman 0.0%, Georgia -0.1%, Cambria
 * +1.1% (Caladea, Cambria's widths per em, is -13.4% per cell); Liberation Mono for Courier
 * New, Carlito for Calibri 0.0%; DejaVu Sans for Verdana +1.5%; Tahoma is Wine's, bundled
 * under its own name (-0.1%; DejaVu Sans was +18%). Every other family falls to sans-serif,
 * whose first font is Liberation Sans, as on the web: Open Sans (the first before) set a
 * line about a fifth narrower than the Arial-sized font a script expects.
 *
 * A face named with its family ("Arial Bold", which Windows finds by its full name) is
 * pointed at that face of the stand-in, by its full name.
 *
 * The families the app has fonts of its own for are in the table as themselves (Roboto, the
 * device's, with its Thin, Light, Medium and Black each a family as Android finds them by full
 * name; the bundled Lato, Cabin, Open Sans and Open Sans SemiBold): they make no alias, the app
 * finds them by their own names, and the server gives the web the same fonts (Debian's Roboto,
 * whose widths are Android's within 0.1% per cell; the app's own files of the others).
 *
 * Then look-alikes for families no font has the widths of: the app's own (the web, with
 * only the server's fonts, draws these in Liberation Sans).
 */
internal object FontAliases {
    /** The stand-in for every family not named here: sans-serif's first font. */
    const val GENERIC = "Liberation Sans"

    /** A stand-in: its family, the families it stands in for, and its faces' full names by the face asked for. */
    class StandIn(val family: String, val stands: List<String>, val faces: Map<String, String>)

    private fun liberation(family: String) =
        mapOf("Bold" to "$family Bold", "Italic" to "$family Italic", "Bold Italic" to "$family Bold Italic", "Oblique" to "$family Italic", "Bold Oblique" to "$family Bold Italic")

    val standIns = listOf(
        StandIn("Liberation Sans", listOf("Arial", "Helvetica", "Arial Unicode MS", "sans-serif", "Trebuchet MS"), liberation("Liberation Sans")),
        StandIn("Liberation Serif", listOf("Times New Roman", "Times", "serif", "Georgia", "Cambria"), liberation("Liberation Serif")),
        StandIn("Liberation Mono", listOf("Courier New", "Courier", "monospace"), liberation("Liberation Mono")),
        StandIn("Carlito", listOf("Calibri"), liberation("Carlito")),
        StandIn(
            "DejaVu Sans", listOf("Verdana"),
            mapOf("Bold" to "DejaVu Sans Bold", "Italic" to "DejaVu Sans Oblique", "Oblique" to "DejaVu Sans Oblique", "Bold Italic" to "DejaVu Sans Bold Oblique", "Bold Oblique" to "DejaVu Sans Bold Oblique"),
        ),
        // Wine's Tahoma (bundled: tahoma.ttf, tahomabd.ttf) is called Tahoma itself: found by its name.
        StandIn("Tahoma", listOf("Tahoma"), mapOf("Bold" to "Tahoma Bold")),
        // The app's own, found by their own names (the device's Roboto; the bundled others).
        StandIn("Roboto", listOf("Roboto"), emptyMap()),
        StandIn("Roboto Thin", listOf("Roboto Thin"), emptyMap()),
        StandIn("Roboto Light", listOf("Roboto Light"), emptyMap()),
        StandIn("Roboto Medium", listOf("Roboto Medium"), emptyMap()),
        StandIn("Roboto Black", listOf("Roboto Black"), emptyMap()),
        StandIn("Lato", listOf("Lato"), emptyMap()),
        StandIn("Cabin", listOf("Cabin"), emptyMap()),
        StandIn("Open Sans", listOf("Open Sans"), emptyMap()),
        StandIn("Open Sans SemiBold", listOf("Open Sans SemiBold"), emptyMap()),
    )

    /** Look-alikes, for families no font has the widths of. */
    private val lookAlikes = listOf(
        "Arial Narrow" to listOf("Liberation Sans Narrow", "Liberation Sans"),
        "Helvetica Neue" to listOf("Open Sans", "Liberation Sans"),
        "Segoe UI" to listOf("Open Sans", "Noto Sans"),
        "Myriad Pro" to listOf("Source Sans 3", "Open Sans"),
        "Cronos Pro" to listOf("Cabin", "Source Sans 3"),
        "Gill Sans" to listOf("Cabin", "Lato"),
        "Futura" to listOf("Montserrat"),
        "Century Gothic" to listOf("Montserrat"),
        "Roboto" to listOf("Roboto", "Open Sans"),
        "MS Gothic" to listOf("Noto Sans CJK JP"),
        "MS PGothic" to listOf("Noto Sans CJK JP"),
        "Meiryo" to listOf("Noto Sans CJK JP"),
        "Yu Gothic" to listOf("Noto Sans CJK JP"),
    )

    /**
     * The default family = the glyph-fallback chain libass walks for missing glyphs. Order:
     * the generic stand-in, other text fonts, then CJK, then the Noto symbol/emoji set
     * (cleaner outlines, newer emoji), then Symbola as the widest last-resort net, then
     * math/music.
     */
    private val sansSerif = listOf(GENERIC, "Open Sans", "Noto Sans", "DejaVu Sans", "Noto Sans CJK JP", "Noto Sans Symbols", "Noto Sans Symbols 2", "Noto Emoji", "Symbola", "Noto Sans Math", "Noto Music")

    /** Every alias, (the family asked for) to (the families to try, in order). */
    fun all(): List<Pair<String, List<String>>> {
        val out = mutableListOf<Pair<String, List<String>>>()
        for (st in standIns) for (asked in st.stands) {
            if (asked == "sans-serif") continue // the chain below, the stand-in first
            if (asked != st.family) out += asked to listOf(st.family)
            for ((face, full) in st.faces) if ("$asked $face" != full) out += "$asked $face" to listOf(full)
        }
        out += lookAlikes
        out += "sans-serif" to sansSerif
        return out
    }
}
