package tv.roxy.tv.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Auto: what a film begins with, when it goes down and when it is worth trying to go up. The
 * web's rules are the same, and so are its tests (player/autoQuality.test.ts): change both.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoQualityTest {
    private fun name(q: QualityOption?, kbps: Int = q?.streamKbps ?: 0) = if (q == null) "none" else if (q.isOriginal) "the file" else "${q.key} at $kbps"
    private val hd = AutoQuality.choices(1080, 6500)
    private val uhd = AutoQuality.choices(2160, 60_000)
    private val small = AutoQuality.choices(1080, 2200)
    private val noSize = AutoQuality.choices(1080, 0)

    // ---- what a film begins with ----

    private fun first(all: List<AutoQuality.Choice>, line: Int?, home: Boolean = false) =
        name(AutoQuality.firstChoice(all, line?.let { AutoQuality.Known(it, sure = true) }, home).quality)

    @Test fun atHomeItIsTheFileItselfWhateverItsSize() {
        for (all in listOf(hd, uhd, noSize)) assertEquals("the file", first(all, null, home = true))
    }

    @Test fun elsewhereItIs1080pLightWhileNothingIsKnownOfTheLine() {
        assertEquals("1080-light at 2000", first(hd, null))
        assertEquals("1080-light at 2000", first(uhd, null))
        assertEquals("1080-light at 2000", first(noSize, null))
        assertEquals("480 at 600", first(AutoQuality.choices(480, 3000), null))
        assertEquals("a file that takes little more plays as it is", "the file", first(small, null))
        assertTrue(AutoQuality.firstChoice(hd, null, false).guess)
        assertTrue(AutoQuality.firstChoice(small, null, false).guess)
        assertFalse(AutoQuality.firstChoice(hd, null, true).guess)
        assertFalse(AutoQuality.firstChoice(hd, AutoQuality.Known(3000, sure = true), false).guess)
    }

    @Test fun itIsTheBestThatThreeQuartersOfTheLineHasRoomFor() {
        assertEquals("the file", first(hd, 8700))
        assertEquals("1080-light at 2000", first(hd, 8600))
        assertEquals("1080-light at 2000", first(hd, 2700))
        assertEquals("a light one at a little less", "1080-light at 1500", first(hd, 2000))
        assertEquals("720 at 1200", first(hd, 1700))
        assertEquals("480 at 520", first(hd, 700))
        assertEquals("the lightest where nothing fits", "480 at 600", first(hd, 100))
        assertEquals("the file", first(uhd, 90_000))
        assertEquals("1440 at 16256", first(uhd, 30_000))
        assertEquals("1080 at 8256", first(uhd, 12_000))
    }

    @Test fun aLineAtHomeThatCouldNotKeepUpIsGoneByAsWell() {
        assertEquals("1440 at 16256", first(uhd, 30_000, home = true))
        assertEquals("the file", first(noSize, 30_000, home = true))
        assertEquals("1080-light at 2000", first(noSize, 30_000))
    }

    // 720p that played well says that the line carries 1.6 Mbit/s, not that it carries no more.
    @Test fun aLineThatCarriedSoMuchAtLeastIsNoWorseThanOneNothingIsKnownOf() {
        fun least(all: List<AutoQuality.Choice>, line: Int, home: Boolean = false) =
            AutoQuality.firstChoice(all, AutoQuality.Known(line, sure = false), home).let { name(it.quality) + if (it.guess) ", a guess" else "" }
        assertEquals("1080-light at 2000, a guess", least(hd, 1600))
        assertEquals("1080-light at 2000, a guess", least(hd, 8600))
        assertEquals("the file, a guess", least(hd, 8700))
        assertEquals("1080 at 8256, a guess", least(uhd, 12_000))
        assertEquals("at home", "the file", least(uhd, 12_000, home = true))
        assertEquals("the file, a guess", least(small, 700))
        assertEquals("1080-light at 2000, a guess", least(noSize, 90_000))
    }

    @Test fun theStandInOfAFileThisAppCannotShowIsCountedAsWhatItTakes() {
        val all = AutoQuality.choices(1080, 6500, standIn = QualityOption.byKey("1080"))
        assertEquals("1080 at 8256", first(all, null, home = true))
        assertEquals("1080-light at 2000", first(all, 9000))
        assertEquals(listOf(8256, 2000, 1200, 600), all.map { it.kbps })
    }

    // ---- when something better is tried ----

    /** What is tried after how many seconds of a film that plays well. */
    private fun watch(up: AutoUp, all: List<AutoQuality.Choice>, now: Int, line: Int?, seconds: Int, from: Double = 0.0, well: (Double) -> Boolean = { true }): String {
        for (half in 0..seconds * 2) {
            val s = half / 2.0
            up.look(((from + s) * 1000).toLong(), well(s), false, all, now, line)?.let { return "${name(it.quality, it.kbps)} after $s s" }
        }
        return "nothing"
    }

    @Test fun aMinuteWithoutTroubleOnALineWithHalfAsMuchAgainAsItTakes() {
        assertEquals("the file after 60.0 s", watch(AutoUp(false), hd, 2000, 9750, 90))
        assertEquals("1080-light at 2000 after 60.0 s", watch(AutoUp(false), hd, 600, 3100, 90))
        assertEquals("neither enough nor so fast that it cannot be told", "nothing", watch(AutoUp(false), hd, 2000, 4900, 90))
    }

    @Test fun soonerWhereTheFilmBeganWithAGuess() = assertEquals("the file after 15.0 s", watch(AutoUp(true), hd, 2000, 20_000, 90))

    @Test fun oneStepUpWhereTheStreamComesInSoFastThatTheLineIsNotWhatHoldsIt() {
        assertEquals("the file after 60.0 s", watch(AutoUp(false), hd, 2000, 5000, 90))
        assertEquals("720 at 1200 after 60.0 s", watch(AutoUp(false), uhd, 600, 1700, 90))
    }

    @Test fun nothingSoSoonOfALineNotMeasuredAndNothingWithNothingBetter() {
        assertEquals("nothing", watch(AutoUp(false), hd, 2000, null, 90))
        assertEquals("nothing", watch(AutoUp(false), hd, 6500, 90_000, 500))
    }

    // With enough read ahead a stream comes in as fast as it plays: a line that got better is not seen.
    @Test fun oneStepUpAfterThreeMinutesWhateverWasSeenOfTheLine() {
        assertEquals("1080-light at 2000 after 180.0 s", watch(AutoUp(false), hd, 1200, 1500, 500))
        assertEquals("the file after 180.0 s", watch(AutoUp(false), hd, 2000, null, 500))
        assertEquals("720 at 1200 after 180.0 s", watch(AutoUp(false), uhd, 600, 700, 500))
    }

    @Test fun oneStepUpAfterAGuessWhateverIsSeenAndTheNextAsSoon() {
        assertEquals("the file after 15.0 s", watch(AutoUp(true), hd, 2000, 3500, 90))
        val up = AutoUp(true)
        assertEquals("1080 at 8256 after 15.0 s", watch(up, uhd, 2000, null, 90))
        up.began()
        assertEquals("1440 at 16256 after 15.0 s", watch(up, uhd, 8256, null, 90, from = 15.0))
        up.slowed()
        assertEquals("not so soon where it had to go down", "1440 at 16256 after 180.0 s", watch(up, uhd, 8256, null, 500, from = 30.0))
        up.had()
        assertEquals("the file after 15.0 s", watch(up, uhd, 16_256, null, 90, from = 210.0))
        up.had()
        assertEquals("the device slept", "the file after 13.0 s", watch(up, uhd, 16_256, null, 90, from = 9_000.0))
    }

    @Test fun aFileWhoseSizeIsNotKnownIsTheLastToBeTried() {
        assertEquals("1080-light at 2000 after 60.0 s", watch(AutoUp(false), noSize, 600, 90_000, 90))
        assertEquals("the file after 60.0 s", watch(AutoUp(false), noSize, 2000, 90_000, 90))
    }

    @Test fun theTimePausedDoesNotCountAndTroubleStartsItAgain() {
        assertEquals("the file after 130.5 s", watch(AutoUp(false), hd, 2000, 9750, 170) { it < 30 || it > 100 })
        val up = AutoUp(false)
        assertEquals("nothing", watch(up, hd, 2000, 9750, 50))
        up.look(50_500, true, true, hd, 2000, 9750)
        assertEquals("the file after 59.5 s", watch(up, hd, 2000, 9750, 90, from = 51.0))
    }

    @Test fun notAgainOnceOneWasTriedInVainAndAMinuteAfterItWentDown() {
        val up = AutoUp(true)
        assertEquals("1080 at 8256 after 15.0 s", watch(up, uhd, 2000, 13_000, 20))
        up.slowed()
        assertEquals("the file after 60.0 s", watch(up, uhd, 8256, 90_000, 90, from = 15.0))
        up.failed()
        assertEquals("nothing", watch(up, uhd, 8256, 90_000, 500, from = 80.0))
    }

    @Test fun itIsGoneOverToOnlyWhereItCameInAThirdFasterThanItPlays() {
        // (A little of it at the first look, and nothing more once 20 s are here.)
        fun comes(pace: Double, sec: Int) = Trial().apply { for (i in 0..sec * 10) look(5000 + i * 100L, minOf(20.0, 0.1 + i / 10.0 * pace)) }
        assertTrue(comes(1.4, 8).fastEnough())
        assertFalse(comes(1.2, 8).fastEnough())
        assertTrue("and then waited", comes(3.0, 60).fastEnough())
        assertEquals(3.0, comes(3.0, 60).pace!!, 0.1)
        assertFalse("too little of it to say", comes(1.4, 1).fastEnough())
        assertFalse(comes(1.4, 1).tells)
        assertFalse("at twice the speed it has to come in twice as fast", comes(2.0, 8).fastEnough(2.0))
        assertTrue(comes(3.0, 6).fastEnough(2.0))
        assertFalse(Trial().fastEnough())
        assertNull(Trial().pace)
        assertNull(Trial().kbps)
    }

    @Test fun whatIsTriedIsMeasuredFromTheLookBeforeTheFirstOfIt() {
        val t = Trial()
        for (ms in listOf(0L, 500L, 1000L)) t.look(ms, 0.0, 50_000)
        t.look(1500, 1.0, 300_000)
        t.look(2000, 2.4, 550_000)
        assertEquals(2.4, t.pace!!, 0.01)
        assertFalse("too little of it to say", t.fastEnough())
        assertEquals("what came for both of them in that second", 4000, t.kbps)
        t.look(3000, 3.0, 800_000)
        assertEquals(1.5, t.pace!!, 0.01)
        assertTrue(t.fastEnough())
        assertEquals(3000, t.kbps)
        // Full: what comes from here on is what the film alone takes.
        t.look(9000, 3.0, 900_000)
        assertEquals(1.5, t.pace!!, 0.01)
        assertEquals(3000, t.kbps)
    }

    // ---- what is kept of the line ----

    private val day = 24 * 3600_000L

    @Test fun itIsKeptForADay() {
        val was = Carried(3000, 1000, short = true)
        assertEquals(AutoQuality.Known(3000, sure = true), was.known(1000 + day - 1))
        assertNull(was.known(1000 + day))
        assertNull("a clock put back", was.known(500))
    }

    @Test fun theMostItWasSeenToCarryUntilItCouldNotKeepUp() {
        val a = Carried.after(null, 6000, short = false, nowMs = 0)
        assertEquals(Carried(6000, 10, false), Carried.after(a, 4000, false, 10))
        assertEquals(Carried(9000, 10, false), Carried.after(a, 9000, false, 10))
        val low = Carried.after(a, 2500, true, 10)
        assertEquals(Carried(2500, 10, true), low)
        assertEquals("less was asked of it since", Carried(2500, 20, true), Carried.after(low, 1500, false, 20))
        assertEquals("it got better", Carried(4000, 20, false), Carried.after(low, 4000, false, 20))
        assertEquals(Carried(4000, day, false), Carried.after(a, 4000, false, day))
    }

    @Test fun eachWayToTheServerIsAnotherLine() {
        val store = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("lines-test", Context.MODE_PRIVATE)
        store.edit().clear().commit()
        val m = LineMemory(store)
        assertNull(m.known("tailscale mobile"))
        m.note("tailscale mobile", 2500, short = true, nowMs = 1000)
        m.note("home wifi", 90_000, short = false, nowMs = 1000)
        assertEquals(AutoQuality.Known(2500, sure = true), LineMemory(store).known("tailscale mobile", 2000))
        assertEquals(AutoQuality.Known(90_000, sure = false), LineMemory(store).known("home wifi", 2000))
        assertNull(m.known("tailscale wifi", 2000))
        assertNull(m.known("home wifi", 1000 + day))
        store.edit().putString("home wifi", "what is this").putString("other mobile", "").commit()
        assertNull("not one of ours", m.known("home wifi", 2000))
        assertNull(m.known("other mobile", 2000))
        m.note("home wifi", 3000, short = false, nowMs = 2000)
        assertNotNull(m.known("home wifi", 2000))
    }

    // ---- how fast the film comes in ----

    @Test fun theBestOfItIsKeptAndTheLastMomentsAreSeenAlone() {
        val line = LineRate()
        var t = 0L
        var total = 0L
        fun go(sec: Int, kbps: Int) { repeat(sec * 2) { t += 500; total += kbps * 1000L / 8 / 2; line.look(t, total) } }
        line.look(t, total)
        go(3, 3000)
        assertNull(line.best)
        go(3, 3000)
        assertEquals(3000, line.best)
        go(10, 0)
        assertNull("an outage has no pace", line.lately(t, 3_000))
        assertNotNull(line.kbps())
        go(10, 1000)
        assertEquals("what it carried once stays", 3000, line.best)
        assertEquals(1000, line.lately(t, 3_000))
        go(3, 6000)
        assertEquals("six in its last three seconds", 6000, line.lately(t, 3_000))
        assertTrue("${line.lately(t, 8_000)}", line.lately(t, 8_000)!! in 2500..3500)
        assertTrue("over four seconds: ${line.best}", line.best!! in 4500..5000)
        line.begin()
        assertNull(line.best)
        assertNull(line.kbps())
        line.look(t, total)
        go(5, 2000)
        assertEquals("nothing of before", 2000, line.best)
    }

    // ---- what the pages show ----

    @Test fun autoIsTheFirstRowOfWhatTheServerStreams() {
        fun menu(playing: QualityOption? = null, auto: Boolean = true, local: Boolean = false, signedIn: Boolean = true) =
            qualityMenu(1080, hasSource = true, signedIn = signedIn, local = local, serverOnline = true, fileKbps = 6500, playing = playing, auto = auto).options
        assertEquals(listOf("auto", "original", "1080-light", "720", "480"), menu().map { it.key })
        assertEquals("now 1080p", menu().first().rate)
        assertEquals("now 1080p light", menu(QualityOption.byKey("1080-light")).first().rate)
        assertEquals("the best your connection has room for", menu(QualityOption.byKey("720"), auto = false).first().rate)
        assertFalse("a download plays from here", menu(local = true).any { it.isAuto })
        assertFalse(menu(signedIn = false).any { it.isAuto })
        assertEquals("Auto (1080p light)", chosenQuality(menu(QualityOption.byKey("1080-light")), "auto"))
        assertEquals("1080p", chosenQuality(menu(auto = false), "original"))
        assertEquals("720p", chosenQuality(menu(QualityOption.byKey("720"), auto = false), "720"))
        assertEquals("not there yet", "Auto", chosenQuality(emptyList(), "auto"))
    }

    @Test fun autoIsNoRateOfItsOwn() {
        assertEquals("auto", QualityOption.byKey("auto").key)
        assertFalse(QualityOption.Auto.isOriginal)
        assertEquals(0, QualityOption.Auto.streamKbps)
        assertEquals(listOf("auto", "original"), QualityOption.Settings.take(2).map { it.key })
        assertEquals("Auto, follows your connection", QualityOption.Auto.settingLabel)
        assertFalse("never among what a file is converted to", QualityOption.forSource(2160, 60_000).any { it.isAuto })
    }
}
