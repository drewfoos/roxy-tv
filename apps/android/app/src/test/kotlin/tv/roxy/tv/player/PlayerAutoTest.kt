package tv.roxy.tv.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import kotlin.random.Random

/**
 * Auto ([AutoQuality]) in the player: a line that carries so much, and a film on it. What is
 * opened, what is seen of it, and what the next film begins with. mpv and the server are
 * stand-ins ([PlayerWorld]); the line is [Line], below. The web's player has the same tests
 * (Player.auto.test.tsx).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerAutoTest {
    private var line: Line? = null
    @After fun tearDown() { line?.w?.close() }

    /** How far the reader goes ahead (mpv's options), and how much of the old stream is still read while another is opened (mpv/0022). */
    private companion object {
        const val READS_AHEAD = 60.0
        const val READS_BESIDE = 3.0
        const val OPENS_AHEAD = 20.0
        /** A file read again from where it is begins at the keyframe before it: they are up to ten seconds apart. */
        const val KEY_BEFORE = 5.0
        /** The server makes a conversion so many times faster than it plays. */
        const val MADE_AT = 4.0
        const val FILE_KBPS = 6500
    }

    /** An episode on a line; each half second everything that is read gets its share of it. */
    private inner class Line(val w: PlayerWorld) {
        private var brought = 0L
        /** Up to where the stream on the screen is here, in the film. */
        private var upTo = 0.0
        private var front: SlowMpv.Asked? = null
        private var asideUpTo = 0.0
        private var aside: String? = null
        private var idle = false
        private var readAgain = 0
        /** Seconds of the film that are read once more before anything new comes (see [KEY_BEFORE]). */
        private var again = 0.0
        var spinner = 0
        var jumps = 0
        val notes = linkedSetOf<String>()

        init { w.session.receivedBytes = { brought }; w.lib.aheadHolds = 0.0; line = this }

        private fun takes(url: String): Int {
            if ("/transcode?" !in url) return FILE_KBPS
            return url.substringAfter("bitrate=").substringBefore('&').toInt() + if ("light=1" in url) 0 else QualityOption.SOUND_KBPS
        }

        fun forget() { spinner = 0; jumps = 0; notes.clear() }
        /** This one is done with; another begins in the same test. */
        fun ends() { w.close(); line = null }
        val here: Double get() = upTo - (w.mpv.place ?: upTo)

        fun over(kbps: Int, seconds: Int) = repeat(seconds * 2) { half(kbps) }

        private fun half(kbps: Int) {
            val f = w.mpv.current
            val beside = w.lib.ahead
            if (f !== front) {
                // (One that was opened beside is here as far as it had come.)
                upTo = if (f?.here == true) asideUpTo else f?.at ?: 0.0
                front = f; idle = false; again = 0.0; readAgain = w.mpv.readAgain
            }
            if (beside?.url != aside) { aside = beside?.url; if (beside != null) asideUpTo = beside.from }
            val at = w.mpv.place ?: f?.at ?: 0.0
            // What was read ahead was dropped, and it is asked for anew: nothing comes for a moment.
            val askedAnew = w.mpv.readAgain != readAgain
            if (askedAnew) { readAgain = w.mpv.readAgain; upTo = at; again = KEY_BEFORE }
            if (upTo < at || upTo > at + READS_AHEAD + 5) upTo = at // (it was sent somewhere else)
            val want = if (beside != null) READS_BESIDE else READS_AHEAD
            idle = if (idle) upTo - at > want - 5 && upTo - at > want * .8 else upTo - at >= want - 0.01
            val reads = f != null && !idle && w.mpv.current != null && !askedAnew
            val asideReads = beside != null && asideUpTo - beside.from < OPENS_AHEAD - 0.01
            val share = kbps.toDouble() / maxOf(1, (if (reads) 1 else 0) + (if (asideReads) 1 else 0))
            fun come(url: String): Double = (share / takes(url)).coerceAtMost(if ("/transcode?" in url) MADE_AT else 1000.0) * 0.5
            var bytes = 0.0
            if (reads) { val s = come(f!!.url).coerceAtMost(want - (upTo - at) + again).coerceAtLeast(0.0); upTo += (s - again).coerceAtLeast(0.0); again = (again - s).coerceAtLeast(0.0); bytes += s * takes(f.url) * 125 }
            if (asideReads) { val s = come(beside!!.url).coerceAtMost(OPENS_AHEAD - (asideUpTo - beside.from)); asideUpTo += s; bytes += s * takes(beside.url) * 125 }
            brought += bytes.toLong()
            if (f != null && w.mpv.opening && kbps > 0) w.mpv.opened()
            if (f != null && w.mpv.open && !w.mpv.picture && upTo - at >= 0.5) w.mpv.picture()
            w.lib.say("demuxer-cache-idle", !reads && !askedAnew)
            w.lib.say("cache-speed", (bytes * 2).toLong())
            if (beside != null) w.lib.aheadHas(asideUpTo - beside.from)
            if (w.mpv.stalled && upTo - at >= 1.0) w.mpv.stall(false)
            val was = w.shown
            val step = if (beside != null || upTo - at < 2) 100L else 500L
            w.mpv.ahead = (upTo - at).coerceAtLeast(0.0)
            w.idle(500, step) {
                val now = w.mpv.place ?: return@idle
                if (w.mpv.current === front) {
                    w.mpv.ahead = (upTo - now).coerceAtLeast(0.0)
                    w.lib.say("demuxer-cache-duration", w.mpv.ahead)
                    if (upTo - now <= 0.05 && w.mpv.moves && upTo < w.mpv.length - 1) w.mpv.stall(true)
                }
            }
            w.answered()
            if (w.session.ui.buffering) spinner++
            w.session.osd?.let { notes += it }
            if (kotlin.math.abs(w.shown - was) > 1.3) jumps++
        }

        val plays: String get() = w.mpv.current!!.url.let { u ->
            if ("/transcode?" !in u) "the file" else u.substringAfter("height=").substringBefore('&') + if ("light=1" in u) " light" else ""
        }
        val menu: String get() = w.session.ui.let { ui -> ui.qualityOptions.first { it.key == ui.qualityKey }.let { "${it.label}: ${it.rate}" } }
        val opened: Int get() = w.mpv.asked.size
        fun until(kbps: Int, seconds: Int = 60, there: () -> Boolean): Line { repeat(seconds * 2) { if (!there()) half(kbps) }; assertTrue("it came to that", there()); return this }
        fun tried(kbps: Int) = until(kbps) { w.lib.ahead != null }
        fun unseen(why: String = "") { assertEquals("$why spinner", 0, spinner); assertEquals("$why jumps", 0, jumps); assertEquals("$why notes", emptySet<String>(), notes) }
    }

    /** An episode that has begun on a line of [kbps], reached over [way]. */
    private fun watch(kbps: Int, seconds: Int, way: String = "tailscale mobile", quality: String = "auto", interlaced: Boolean = false, downloaded: Boolean = false, fileKbps: (Int) -> Int = { FILE_KBPS }): Line {
        val w = PlayerWorld(quality, start = 200, fileBytes = { fileKbps(it) * 180_000L }, beside = true, way = way, interlaced = interlaced, downloaded = downloaded)
        w.app.getSharedPreferences("roxy-lines", Context.MODE_PRIVATE).edit().clear().commit()
        val l = Line(w)
        w.shown()
        l.over(kbps, 3); l.forget(); l.over(kbps, seconds - 3)
        return l
    }

    private fun PlayerWorld.kept(way: String = "tailscale mobile") = LineMemory(app.getSharedPreferences("roxy-lines", Context.MODE_PRIVATE)).known(way)

    private fun Line.nextEpisode(kbps: Int): Line {
        repeat(20) { if (!w.session.ui.hasNext) { w.quiet(); over(kbps, 1) } }
        w.session.actions.next(); w.quiet(); over(kbps, 3)
        assertEquals("i2", w.session.itemId)
        return this
    }

    @Test fun atHomeItPlaysTheFileAsItIsAndLeavesItSo() {
        val l = watch(90_000, 150, way = "home wifi")
        assertEquals("the file", l.plays)
        assertEquals(1, l.opened)
        l.unseen()
        assertEquals("Auto: now 1080p", l.menu)
        assertTrue("${l.w.kept("home wifi")}", l.w.kept("home wifi")!!.kbps > 20_000)
    }

    @Test fun awayItBeginsWith1080pLightAndGoesUpUnseenOnceTheLineHasRoom() {
        val l = watch(30_000, 12)
        assertEquals("1080 light", l.plays)
        assertEquals("Auto: now 1080p light", l.menu)
        l.over(30_000, 30)
        assertEquals("the file", l.plays)
        assertEquals("Auto: now 1080p", l.menu)
        assertEquals("went over, not opened again", 2, l.opened)
        l.unseen()
        l.nextEpisode(30_000)
        assertEquals("the next one begins with it", "the file", l.plays)
    }

    @Test fun onALineWithoutRoomForTheFileItStaysWhereItIs() {
        val l = watch(3_500, 200)
        assertEquals("1080 light", l.plays)
        assertEquals(1, l.opened)
        l.unseen()
    }

    // The server makes a conversion only so fast: that the line carries four times what it takes
    // does not say that it carries the file. Trying says it.
    @Test fun whatDoesNotComeInFastEnoughIsLetGoOfAndNobodyHasSeenAnything() {
        val l = watch(7_000, 12).tried(7_000)
        assertTrue(l.w.lib.ahead!!.url, "/v1/stream/" in l.w.lib.ahead!!.url)
        l.until(7_000) { l.w.lib.ahead == null }
        val asked = l.w.lib.aheads.size
        l.over(7_000, 300)
        assertEquals("once an episode", asked, l.w.lib.aheads.size)
        assertEquals("1080 light", l.plays)
        assertEquals(1, l.opened)
        l.unseen()
        l.nextEpisode(7_000)
        assertEquals("and the next one knows", "1080 light", l.plays)
    }

    /** The viewer turns to another track, and back, [times] times; each is looked at for [seconds]. */
    private fun Line.backAndForth(kbps: Int, times: Int, seconds: Int, turn: PlayerActions.(Int) -> Unit) = repeat(times) { n ->
        w.session.actions.turn(if (n % 2 == 0) 2 else 1); w.answered()
        over(kbps, seconds)
    }

    // mpv drops all it has read ahead when a track of the file is turned on, and reads it again:
    // on most lines the film stands for that moment. Two of those in five minutes were taken for
    // a slow line, and the file went to 1080p light on the home network.
    @Test fun anotherSubtitleOrSoundIsNotASlowLine() {
        for ((what, turn) in listOf<Pair<String, PlayerActions.(Int) -> Unit>>("subtitles" to { selectSubtitle(it) }, "sound" to { selectAudio(it) }))
            for ((kbps, seconds) in listOf(90_000 to 2, 90_000 to 12, 15_000 to 7, 8_500 to 30)) {
                val l = watch(kbps, 60, way = "home wifi")
                val before = l.w.mpv.readAgain
                l.backAndForth(kbps, 8, seconds, turn)
                val why = "$what, every $seconds s at $kbps kb/s"
                l.over(kbps, 30)
                assertEquals(why, "the file", l.plays)
                assertEquals(why, "Auto: now 1080p", l.menu)
                assertEquals(why, 1, l.opened)
                assertEquals(why, emptySet<String>(), l.notes)
                assertTrue("$why: it was read again (${l.w.mpv.readAgain - before})", l.w.mpv.readAgain >= before + 7)
                assertFalse("$why: ${l.w.kept("home wifi")}", l.w.kept("home wifi")!!.sure)
                l.ends()
            }
    }

    // The player made small and large again while it plays: its picture is given up and had back.
    @Test fun thePictureHadBackIsNotASlowLine() {
        val l = watch(15_000, 60, way = "home wifi")
        repeat(4) {
            l.w.session.player.surfaceDestroyed(l.w.holder); l.w.settle(); l.w.session.player.surfaceCreated(l.w.holder)
            l.over(15_000, 7)
        }
        assertTrue("it was read again (${l.w.mpv.readAgain})", l.w.mpv.readAgain >= 4)
        assertEquals("the file", l.plays)
        assertEquals(emptySet<String>(), l.notes)
    }

    // However long it takes: the server's disk sleeps, the line is only just fast enough.
    @Test fun aLongWaitAfterASeekIsNotASlowLine() {
        val l = watch(90_000, 30, way = "home wifi")
        for (to in listOf(900.0, 400.0, 1100.0, 600.0)) {
            l.w.session.actions.seekTo(to); l.w.answered()
            l.over(0, 7)
            l.over(90_000, 20)
        }
        assertEquals("the file", l.plays)
        assertEquals(emptySet<String>(), l.notes)
        // Where the film played and then stood, it is.
        repeat(2) { l.over(0, 70); l.over(90_000, 10) }
        assertEquals(setOf("Slow connection: playing at 1080p light"), l.notes.filter { "Slow" in it }.toSet())
    }

    @Test fun aLineThatIsSlowIsSeenToBeWhateverTracksAreTurnedTo() {
        for (turn in listOf<PlayerActions.(Int) -> Unit>({ selectSubtitle(it) }, { selectAudio(it) })) {
            val l = watch(30_000, 20, way = "home wifi")
            l.over(3_000, 2)
            l.backAndForth(3_000, 2, 3, turn)
            l.over(3_000, 60)
            assertEquals("1080 light", l.plays)
            assertEquals(setOf("Slow connection: playing at 1080p light"), l.notes)
            l.ends()
        }
    }

    // What is tried is judged by the film not running short meanwhile: that it was read again is no such thing.
    @Test fun anotherSubtitleWhileSomethingIsTriedLetsGoOfItAndItIsTriedAgain() {
        val l = watch(30_000, 5).tried(30_000)
        l.w.session.actions.selectSubtitle(2); l.w.answered()
        l.over(30_000, 60)
        assertEquals("the file", l.plays)
        assertEquals(emptySet<String>(), l.notes)
    }

    @Test fun itGoesDownToWhatTheLineCarriesSaysSoAndComesBack() {
        val l = watch(30_000, 20, way = "home wifi")
        assertEquals("the file", l.plays)
        l.over(1_500, 120)
        assertEquals("720 light", l.plays)
        assertEquals(setOf("Slow connection: playing at 720p"), l.notes)
        assertEquals("Auto: now 720p", l.menu)
        assertEquals("the film played on", 0, l.spinner)
        l.forget()
        l.over(30_000, 40)
        assertEquals("not at once", "720 light", l.plays)
        l.over(30_000, 300)
        assertEquals("the file", l.plays)
        l.unseen()
    }

    // Opened three seconds ahead, as on the fast line of before, the lighter one had too little time (real Chrome, 2026-12-26).
    @Test fun theLighterOneGetsAsLongAsTheFilmLasts() {
        val l = watch(30_000, 12)
        l.until(30_000) { l.plays == "the file" } // (what that one took to be there is known now)
        l.over(30_000, 5)
        l.until(1_500, 200) { l.w.lib.ahead != null }
        val lead = l.w.lib.ahead!!.from - l.w.shown
        assertTrue("$lead of ${l.here}", lead > 4.0 && lead < l.here + 0.5)
        l.over(1_500, 20)
        assertEquals("720 light", l.plays)
        assertEquals("the film played on", 0, l.spinner)
    }

    @Test fun anOutageOrTwoAreNotTheEndOfIt() {
        val l = watch(30_000, 20, way = "home wifi")
        // (An outage says nothing of the line, but that it had the film stand twice.)
        l.until(0, 90) { l.w.mpv.stalled }
        l.over(0, 3); l.over(30_000, 40)
        assertEquals("once is no slow line", "the file", l.plays)
        l.until(0, 90) { l.w.mpv.stalled }
        l.over(0, 3); l.over(30_000, 10)
        assertEquals("1080 light", l.plays)
        assertEquals(setOf("Slow connection: playing at 1080p light"), l.notes.filter { "Slow" in it }.toSet())
    }

    @Test fun itIsOverWithAPickByHandAndHadAgainFromTheMenu() {
        val l = watch(30_000, 8)
        l.w.session.actions.setQuality("720"); l.w.quiet()
        l.over(30_000, 200)
        assertEquals("720 light", l.plays)
        assertEquals("720p: up to 1.2 Mbit/s", l.menu)
        l.over(300, 120)
        assertEquals("and nothing steps down after it", "720 light", l.plays)
        l.over(30_000, 20)
        l.w.session.actions.setQuality("auto"); l.w.quiet()
        assertTrue(l.menu, l.menu.startsWith("Auto: now "))
        l.over(30_000, 260)
        assertEquals("the file", l.plays)
        assertEquals("Auto: now 1080p", l.menu)
    }

    @Test fun pickedWhereNothingIsKnownOfTheLineItLeavesWhatPlays() {
        val l = watch(30_000, 4, quality = "original")
        l.w.app.getSharedPreferences("roxy-lines", Context.MODE_PRIVATE).edit().clear().commit()
        l.w.session.actions.setQuality("auto"); l.w.quiet(); l.over(30_000, 20)
        assertEquals("the file", l.plays)
        assertEquals(1, l.opened)
        assertEquals(emptyList<String>(), l.w.lib.aheads)
        assertEquals("Auto: now 1080p", l.menu)
    }

    @Test fun aSeekWhileSomethingIsTriedGoesOnWithWhatPlays() {
        val l = watch(30_000, 5).tried(30_000)
        l.w.session.actions.seekBy(10); l.w.quiet()
        assertNull(l.w.lib.ahead)
        assertEquals("1080 light", l.plays)
        l.over(30_000, 100)
        assertEquals("and it is tried again", "the file", l.plays)
    }

    @Test fun aPauseAndTheNextEpisodeLetItGo() {
        val l = watch(30_000, 5).tried(30_000)
        l.w.session.actions.togglePause(); l.over(30_000, 2)
        assertNull(l.w.lib.ahead)
        assertTrue(l.w.pausedNow)
        assertEquals(1, l.opened)
        l.w.session.actions.togglePause(); l.over(30_000, 2)
        l.tried(30_000).nextEpisode(30_000)
        assertNull(l.w.lib.ahead)
        l.forget(); l.over(30_000, 60)
        assertEquals("the file", l.plays)
        l.unseen()
    }

    @Test fun whatIsTriedIsGivenUpWhenTheFilmItselfRunsShort() {
        val l = watch(30_000, 5).tried(30_000)
        l.until(300) { l.w.lib.ahead == null }
        assertTrue("while there is still some of it: ${l.here}", l.here > 0.9)
        assertFalse(l.w.mpv.stalled)
        assertEquals(1, l.opened)
        assertEquals("1080 light", l.plays)
    }

    // It never comes to that by itself (two seconds are left when the film is there), but what is read ahead is mpv's to say.
    @Test fun norDoesTheFilmStandForIt() {
        val l = watch(30_000, 5).tried(30_000)
        val begins = l.w.lib.ahead!!.from
        l.w.mpv.ahead = 1.0; l.w.idle(300)
        assertNull(l.w.lib.ahead)
        assertTrue(l.w.shown < begins - 5)
        assertEquals("1080 light", l.plays)
    }

    // Nobody chose what is only tried: what opens again is what played.
    @Test fun theStreamLostWhileSomethingIsTriedComesBackAsItWas() {
        val l = watch(30_000, 5).tried(30_000)
        assertTrue("/v1/stream/" in l.w.lib.ahead!!.url)
        l.w.mpv.lost(); l.w.settle(); l.w.quiet(); l.w.idle(300); l.w.quiet()
        assertNull(l.w.lib.ahead)
        assertEquals("${l.w.mpv.asked}", 2, l.opened)
        assertEquals("1080 light", l.plays)
        assertTrue(l.menu, l.menu.startsWith("Auto: now 1080p light"))
    }

    // What plays was read from a line that was fast then. What was tried since shows what it
    // carries now: that, and what the film took beside it.
    @Test fun theNextOneBeginsWithWhatWasSeenOfTheLineWhenItWasTried() {
        val l = watch(30_000, 8).tried(2_500)
        assertTrue(l.w.kept()!!.let { !it.sure && it.kbps > 6_000 })
        l.until(2_500) { l.w.lib.ahead == null }
        assertTrue("${l.w.kept()}", l.w.kept()!!.let { it.sure && it.kbps in 1_500..3_000 })
        // Nor is it gone back on for what the film had come in with before.
        l.over(2_500, 100)
        assertEquals("1080 light", l.plays)
        assertTrue("${l.w.kept()}", l.w.kept()!!.kbps < 3_500)
        l.nextEpisode(2_500)
        assertTrue(l.plays, l.plays.endsWith("light"))
    }

    @Test fun theStandInOfAnInterlacedFileIsWhatIsBest() {
        val l = watch(90_000, 10, way = "home wifi", interlaced = true)
        assertEquals("1080", l.plays)
        assertEquals("Auto: now 1080p", l.menu)
        l.over(3_000, 120)
        assertEquals("1080 light", l.plays)
        l.over(90_000, 260)
        assertEquals("never the file itself", "1080", l.plays)
        val away = l.also { it.w.close() }.let { watch(30_000, 40, interlaced = true) }
        assertEquals("1080", away.plays)
        away.unseen()
    }

    @Test fun whatWasSeenOfTheLineIsKeptWhateverWasChosen() {
        val l = watch(30_000, 20, quality = "original")
        assertTrue("${l.w.kept()}", l.w.kept()!!.kbps > 20_000)
        assertNull("another network is another line", l.w.kept("tailscale wifi"))
    }

    @Test fun theServerBusyWithOthersTheFilmPlaysOn() {
        val l = watch(12_000, 5, fileKbps = { 60_000 })
        l.until(12_000) { l.w.lib.ahead != null }
        l.w.lib.aheadHas(-1.0); l.w.idle(200)
        assertNull(l.w.lib.ahead)
        l.over(12_000, 100)
        assertEquals("1080 light", l.plays)
        assertEquals(1, l.opened)
        l.unseen()
    }

    // Auto's first choice is not the viewer's: refused for want of a place, the file plays, and nothing is said.
    @Test fun refusedAtTheStartTheFilePlaysAndNothingIsSaid() {
        val w = PlayerWorld("auto", start = 200, fileBytes = { 1_170_000_000 }, beside = true, way = "tailscale mobile")
        val l = Line(w)
        w.shown()
        assertTrue(w.lastAsked, "height=1080&bitrate=2000" in w.lastAsked)
        w.head = 503 to "conversions_full"
        w.mpv.refused(503); w.settle(); w.quiet(); w.idle(500); w.quiet()
        w.head = 200 to null
        assertTrue(w.lastAsked, "/v1/stream/s1" in w.lastAsked)
        assertEquals(200.0, w.askedAt, 0.5)
        l.over(30_000, 60)
        assertEquals("the file", l.plays)
        assertEquals(emptyList<String>(), l.notes.toList())
        assertEquals("Auto: now 1080p", l.menu)
    }

    @Test fun aDownloadPlaysFromThePhoneAndHasNoAutoRow() {
        val w = PlayerWorld("auto", start = 200, downloaded = true, beside = true, way = "tailscale mobile").also { Line(it) }.shown().plays(1.0)
        assertFalse(w.lastAsked, "http" in w.lastAsked)
        assertEquals("original", w.session.ui.qualityKey)
        assertFalse(w.session.ui.qualityOptions.any { it.isAuto })
        w.idle(60_000)
        assertEquals(1, w.mpv.asked.size)
        assertEquals(emptyList<String>(), w.lib.aheads)
        w.session.actions.setQuality("720"); w.quiet()
        assertNotNull(w.lib.ahead)
    }

    // The same address is another line on mobile data, a VPN's too: the system names what is under it.
    @Test fun theWayIsTheAddressAndTheNetworkUnderIt() {
        val w = PlayerWorld("auto", start = 200, beside = true).also { Line(it) }.shown()
        val cm = w.app.getSystemService(ConnectivityManager::class.java)
        fun on(vararg transports: Int) = shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, ShadowNetworkCapabilities.newInstance().also { c -> transports.forEach { shadowOf(c).addTransportType(it) } })
        on(NetworkCapabilities.TRANSPORT_WIFI)
        assertEquals("home wifi", w.session.lineWay())
        on(NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_CELLULAR)
        assertEquals("home mobile", w.session.lineWay())
        on(NetworkCapabilities.TRANSPORT_ETHERNET)
        assertEquals("home ethernet", w.session.lineWay())
        shadowOf(cm).setDefaultNetworkActive(false); shadowOf(cm).setActiveNetworkInfo(null)
        assertEquals("home none", w.session.lineWay())
    }

    // At twice the speed everything takes twice the line.
    @Test fun atTwiceTheSpeedItTakesTwice() {
        val l = watch(3_000, 20)
        l.w.session.actions.setSpeed(2.0); l.w.settle()
        val from = l.w.lib.aheads.size
        l.over(3_000, 40)
        assertTrue("${l.w.lib.aheads.drop(from)}", l.w.lib.aheads.drop(from).none { "/v1/stream/" in it })
    }

    // Lines and viewers by chance (ROXY_AUTO_WALKS=<n> for more of them): whatever the line did, the
    // film is where the viewer left it, nothing is said but that it went down, and it plays on.
    @Test fun anyLineAnyViewer() {
        val walks = System.getenv("ROXY_AUTO_WALKS")?.toInt() ?: 4
        for (seed in 1..walks) {
            val r = Random(seed)
            val lines = listOf(0, 300, 900, 1_500, 2_500, 4_000, 8_000, 12_000, 30_000, 90_000)
            val told = mutableListOf<String>()
            val l = watch(lines[2 + r.nextInt(8)], 12, way = if (r.nextBoolean()) "home wifi" else "other wifi", interlaced = r.nextInt(4) == 0)
            try {
                for (step in 0 until 10) {
                    if (l.w.shown > 1_150) break
                    val kbps = lines[r.nextInt(lines.size)]
                    val what = r.nextInt(8)
                    told += "$kbps ${listOf("paused ", "back ", "subtitles ", "sound ").getOrElse(what) { "" }}(${l.plays})"
                    if (what == 0) l.w.session.actions.togglePause()
                    if (what == 1) l.w.session.actions.seekBy(-10)
                    if (what == 2) l.w.session.actions.selectSubtitle(r.nextInt(3))
                    if (what == 3) l.w.session.actions.selectAudio(1 + r.nextInt(2))
                    l.w.settle(); if (what == 1) l.w.quiet()
                    l.jumps = 0
                    l.over(kbps, 5 + r.nextInt(35))
                    assertEquals("$seed: $told", 0, l.jumps)
                    assertEquals("$seed: $told", what == 0, l.w.pausedNow)
                    if (what == 0) { l.w.session.actions.togglePause(); l.w.settle() }
                }
                assertEquals("$seed: $told", emptyList<String>(), l.notes.filter { !it.startsWith("Slow connection: playing at ") && "Lost connection" !in it && "Still waiting" !in it })
                l.over(90_000, 20)
                assertFalse("$seed: $told", l.w.session.ui.buffering)
                val from = l.w.shown
                l.over(90_000, 10)
                assertEquals("$seed: $told", from + 10, l.w.shown, 1.0)
                assertTrue("$seed: $told: ${l.menu}", l.menu.startsWith("Auto: now "))
            } finally { l.w.close(); line = null }
        }
    }
}
