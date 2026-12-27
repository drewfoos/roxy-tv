package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What each quality takes of the line, and which are worth offering. The web's rules are the
 * same, and so are its tests (player/quality.test.ts): change both.
 *
 * Before (2026-12-26 audit, KQ1 and KQ2) the menu listed 720p and 480p by their size alone:
 * of 1,893 files at 1080p, 720p was heavier than the file itself for 1,541, and 480p for 589.
 */
class QualityTest {
    private fun menu(height: Int, fileKbps: Int) = QualityOption.forSource(height, fileKbps).map { "${it.label}: ${it.rate}" }

    @Test fun eachIsListedWithWhatItTakes() {
        assertEquals(listOf("1080p: 6.5 Mbit/s", "1080p light: up to 2 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(1080, 6500))
        assertEquals(
            listOf("4K: 60 Mbit/s", "1440p: up to 16 Mbit/s", "1080p: up to 8.3 Mbit/s", "1080p light: up to 2 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"),
            menu(2160, 60_000),
        )
    }

    @Test fun nothingThatIsNotAFifthLighterThanTheFile() {
        assertEquals("a 4K film of 9 Mb/s", listOf("4K: 9 Mbit/s", "1080p light: up to 2 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(2160, 9000))
        assertEquals("a light one is held under the file", listOf("1080p: 1.9 Mbit/s", "1080p light: up to 1.5 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(1080, 1900))
        assertEquals("and not offered for too little", listOf("1080p: 1.5 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(1080, 1500))
        assertEquals(listOf("1080p: 0.5 Mbit/s"), menu(1080, 500))
    }

    @Test fun aSmallFileHasALightOneOfItsOwnSizeUnderItsOwnName() {
        assertEquals(listOf("720p: 3 Mbit/s", "720p light: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(720, 3000))
        assertEquals(listOf("480p: 2 Mbit/s", "480p light: up to 0.6 Mbit/s"), menu(480, 2000))
        assertEquals("smaller than all of them", listOf("360p: 2 Mbit/s"), menu(360, 2000))
    }

    @Test fun aFileOfUnknownRateIsOfferedThemByItsSize() {
        assertEquals(listOf("1080p: null", "1080p light: up to 2 Mbit/s", "720p: up to 1.2 Mbit/s", "480p: up to 0.6 Mbit/s"), menu(1080, 0))
    }

    @Test fun whatIsAskedForIsHeldUnderTheFile() {
        val light = QualityOption.byKey("1080-light")
        assertEquals(2000, light.forFile(6500).kbps)
        assertEquals(1520, light.forFile(1900).kbps)
        assertEquals("not known", 2000, light.forFile(0).kbps)
        assertEquals("a full one is asked for as it is", 8000, QualityOption.byKey("1080").forFile(3000).kbps)
        assertNull(light.within(1300))
    }

    @Test fun aChoiceSaysNoMoreThanThis() {
        val light = QualityOption.byKey("1080-light")
        assertTrue(light.worthIt(6500, 1080))
        assertFalse("a file that takes less already", light.worthIt(1900, 1080))
        assertFalse("a little more, for the settings' round figure", light.worthIt(2300, 1080, slack = 1.2))
        assertTrue("a pick is held to", light.worthIt(2300, 1080))
        assertTrue("rate not known: the same size may be heavy", light.worthIt(0, 1080))
        assertFalse(light.worthIt(0, 720))
        assertFalse("a full one of the same size is not", QualityOption.byKey("1080").worthIt(0, 1080))
        assertTrue(QualityOption.byKey("1080").worthIt(0, 2160))
        assertFalse(QualityOption.Original.worthIt(6500, 1080))
    }

    @Test fun whatPlaysIsInTheMenuWhateverTheFile() {
        fun keys(playing: QualityOption?, file: Int) = qualityMenu(1080, true, true, false, true, file, playing).options.filter { !it.isAuto }.map { "${it.key} ${it.rate}" }
        assertEquals(listOf("original 1 Mbit/s", "480 up to 0.6 Mbit/s"), keys(null, 1000))
        assertEquals(listOf("original 1 Mbit/s", "720 up to 1.2 Mbit/s", "480 up to 0.6 Mbit/s"), keys(QualityOption.byKey("720"), 1000))
        assertEquals("an interlaced file's stand-in", listOf("original 6.5 Mbit/s", "1080 up to 8.3 Mbit/s", "1080-light up to 2 Mbit/s", "720 up to 1.2 Mbit/s", "480 up to 0.6 Mbit/s"), keys(QualityOption.StandIns[1], 6500))
        assertEquals("at the rate it has", "1080-light up to 1.5 Mbit/s", keys(QualityOption.byKey("1080-light").copy(kbps = 1530), 6500)[1])
    }

    @Test fun theSettingsSayWhatEachTakes() {
        assertEquals(
            listOf("Best", "4K, up to 40 Mbit/s", "1440p, up to 16 Mbit/s", "1080p, up to 8.3 Mbit/s", "1080p light, up to 2 Mbit/s", "720p, up to 1.2 Mbit/s", "480p, up to 0.6 Mbit/s"),
            QualityOption.Presets.map { it.settingLabel },
        )
    }

    @Test fun theServerIsAskedForALightOneAsLight() {
        val api = java.io.File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("light = q.light" in api)
    }
}
