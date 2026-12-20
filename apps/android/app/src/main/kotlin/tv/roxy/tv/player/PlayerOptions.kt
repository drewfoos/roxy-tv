package tv.roxy.tv.player

// What the player asks of mpv and of the display, as rules apart from the player (MpvPlayer
// uses them; tests ask them directly).

/**
 * The fontconfig file libass reads ([fontsDir]: the bundled fonts; [cacheDir]: fontconfig's
 * cache). Aliases point the families subtitles ask for (Arial, Calibri, ...) at the bundled
 * font of the same widths, or the closest ([FontAliases]), so libass does not fall through
 * to whatever the OS has.
 *
 * Each alias is fontconfig's `accept`, not `prefer`: `prefer` puts the stand-in BEFORE the
 * family asked for, and libass takes the first name of that list any font has, the file's
 * own fonts included, so a font the file carries was passed over for the stand-in whenever a
 * stand-in existed for its name: 1,172 styled tracks in 356 files here carry Trebuchet MS
 * (717), Arial (532), Times New Roman (462), Verdana, Tahoma (+18% wide in DejaVu Sans),
 * Roboto, Calibri, Myriad Pro, Futura, ... and all were drawn in a stand-in (found 2026-12-20,
 * with the app's libass and this file: `accept` keeps the file's font first and the stand-in
 * next; `default` puts it after the end of the list libass reads, and it is lost).
 */
internal fun fontsConf(fontsDir: String, cacheDir: String): String {
    fun alias(from: String, to: List<String>) =
        "<alias binding=\"same\"><family>$from</family><accept>" + to.joinToString("") { "<family>$it</family>" } + "</accept></alias>"
    val aliases = FontAliases.all().map { (from, to) -> alias(from, to) }
    // Colour bitmap emoji fonts (CBDT/sbix) cannot be rasterised by libass; if
    // fontconfig offers one for a missing glyph the glyph is lost. Hide them so
    // fallback reaches the bundled monochrome Noto Emoji / Symbols fonts instead.
    val reject = listOf(
        "/system/fonts/NotoColorEmoji*.ttf",
        "/system/fonts/*ColorEmoji*.ttf",
        "/system/fonts/*Emoji*.ttf",
        // The OS CJK collection sorts its SC/TC faces ahead of our JP one for kana and
        // CJK punctuation; anime subs want Japanese glyph forms, so use the bundled JP.
        "/system/fonts/NotoSansCJK*.ttc",
        "/system/fonts/NotoSerifCJK*.ttc",
    )
    // Assembled line by line: the XML declaration must be the first byte of the file,
    // and a trimIndent'ed template with multi-line insertions does not guarantee that.
    return buildString {
        appendLine("<?xml version=\"1.0\"?>")
        appendLine("<!DOCTYPE fontconfig SYSTEM \"fonts.dtd\">")
        appendLine("<fontconfig>")
        appendLine("  <dir>$fontsDir</dir>")
        appendLine("  <dir>/system/fonts</dir>")
        appendLine("  <cachedir>$cacheDir</cachedir>")
        appendLine("  <selectfont><rejectfont>")
        reject.forEach { appendLine("    <glob>$it</glob>") }
        appendLine("  </rejectfont></selectfont>")
        aliases.forEach { appendLine("  $it") }
        appendLine("</fontconfig>")
    }
}
