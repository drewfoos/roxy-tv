package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The fontconfig file libass reads (S4, six-area audit). Its aliases were `prefer`, which puts
 * the stand-in before the family asked for; libass takes the first name of that list that any
 * font has, the file's own fonts included, so a font a file carries was passed over for the
 * stand-in whenever there was one for its name: 1,172 styled tracks in 356 files here carry
 * Trebuchet MS, Arial, Times New Roman, Verdana, Tahoma... and all were drawn in a stand-in
 * (seen with the app's libass and this fontconfig: an attached DejaVu Sans drawn in Liberation
 * Sans under `prefer`, itself under `accept`; under `default` the stand-in was lost and the
 * generic font drawn instead). `accept` keeps the file's font first and the stand-in next.
 */
class FontsConfTest {
    private val xml = fontsConf("/data/fonts", "/data/cache/fontconfig")

    @Test fun aFontTheFileCarriesComesBeforeItsStandIn() {
        assertFalse("no prefer: it puts the stand-in before the file's own font", "<prefer>" in xml)
        assertTrue("<alias binding=\"same\"><family>Arial</family><accept><family>Liberation Sans</family></accept></alias>" in xml)
        assertTrue("<alias binding=\"same\"><family>Trebuchet MS</family><accept><family>Liberation Sans</family></accept></alias>" in xml)
        // Every alias the table makes is there, as accept.
        assertEquals(FontAliases.all().size, Regex("<alias binding=\"same\"><family>[^<]+</family><accept>").findAll(xml).count())
    }

    @Test fun theFileIsWhatFontconfigReads() {
        assertTrue("the XML declaration first", xml.startsWith("<?xml version=\"1.0\"?>\n"))
        assertTrue("  <dir>/data/fonts</dir>" in xml)
        assertTrue("  <cachedir>/data/cache/fontconfig</cachedir>" in xml)
        assertTrue("    <glob>/system/fonts/NotoColorEmoji*.ttf</glob>" in xml)
        assertTrue(xml.trimEnd().endsWith("</fontconfig>"))
    }

    // Six-area audit L10: it was written at every player's open, on the main thread; it is
    // written by mpv's own thread before mpv starts, and only when it changed.
    @Test fun itIsWrittenOffTheMainThreadOnlyWhenItChanged() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        val start = src.substring(src.indexOf("    private fun start() {")).substringBefore("\n    }\n")
        assertTrue("useFontsConf(configDir, cacheDir)" in start)
        assertTrue("before mpv starts", start.indexOf("useFontsConf(") < start.indexOf("mpv.init()"))
        assertTrue("the player's making no longer writes it", "private val mpv: MpvCalls = MpvCalls(MPVLib.create(context.applicationContext)" in src)
        val use = src.substring(src.indexOf("    private fun useFontsConf(")).substringBefore("\n    }\n")
        assertTrue("if (fontsConfWritten != xml) {" in use)
        assertTrue("if (!conf.isFile || conf.readText() != xml) conf.writeText(xml)" in use)
    }
}
