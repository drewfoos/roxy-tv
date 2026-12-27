package tv.roxy.tv.player

import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * The moments between two states of the player: what is asked for while something else is
 * still on its way. Each test is a fault found in the audit of 2026-12-26 (a slow line makes
 * these moments seconds long). A session over [SlowMpv], which says what mpv says in between.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerMomentsTest {
    private var world: PlayerWorld? = null
    @After fun tearDown() { world?.close() }

    private fun world(quality: String = "original", start: Int = 0, episode: Int = 1, settings: (tv.roxy.tv.data.PlayerSettings) -> tv.roxy.tv.data.PlayerSettings = { it },
                      audioIndex: Int? = null, subtitleIndex: Int? = null, fullscreen: Boolean? = null) =
        PlayerWorld(quality, start, episode, settings = settings, audioIndex = audioIndex, subtitleIndex = subtitleIndex, fullscreen = fullscreen).also { world = it }

    /** Playing at [start] and a second, as a conversion or as the file it is. */
    private fun playing(quality: String = "original", start: Int = 300, episode: Int = 1) = world(quality, start, episode).shown().plays(1.0)

    /** The episode after this one has been found. */
    private fun PlayerWorld.knowsNext(): PlayerWorld {
        repeat(20) { if (!session.ui.hasNext) { quiet(); idle(500) } }
        assertTrue("the next episode was found", session.ui.hasNext)
        return this
    }

    private fun PlayerWorld.shows(at: Double, why: String = "") = assertEquals(why, at, shown, 1.1)

    // ---- a stream that is slow to begin ----

    // Within three seconds of where it was to begin, the 0:00 mpv says of a conversion before its first picture was believed.
    @Test fun aConversionFromTheFirstSecondsKeepsThePlace() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.plays(1.0)
        w.session.actions.seekTo(2.0); w.quiet()
        w.mpv.opened(); w.idle(4_000)
        w.shows2("it has opened, and its picture is on its way")
        w.mpv.picture(); w.settle()
        w.shows2("its picture is there")
    }

    private fun PlayerWorld.shows2(why: String) = assertEquals(why, 2.0, shown, 0.6)

    // The server begins a conversion within 30 s at worst; after 20 the player had taken the
    // place back to 0:00, and said there was no such quality while it was on its way.
    @Test fun aConversionThatTakesHalfAMinuteToBeginKeepsThePlace() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(25_000) { w.shows(301.0, "while it is waited for") }
        assertEquals(301.0, w.session.positionMs() / 1000.0, 1.1)
        w.mpv.opened(); w.idle(3_000) { w.shows(301.0, "open, no picture yet") }
        w.mpv.picture(); w.idle(2_000)
        w.shows(303.0)
    }

    @Test fun aSlowConversionThatIsRefusedInTheEndIsAskedForWhereItWas() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(21_000)
        w.mpv.refused(); w.idle(200); w.quiet(); w.idle(200)
        assertEquals("asked for again where it was: ${w.mpv.asked}", 301.0, w.askedAt, 1.1)
        assertTrue(w.reports().none { it.second in 0.0..290.0 })
    }

    // Two changes with the place standing still between them: the first one's 20 seconds ran out on the second.
    @Test fun theWaitForOneStreamIsNotCountedOnTheNext() {
        val w = playing()
        w.session.actions.togglePause(); w.idle(500)
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(15_000)
        w.session.actions.setQuality("720"); w.quiet()
        w.idle(6_000)
        assertNull("six seconds after it was asked for", w.session.osd)
        w.shows(301.0)
        assertTrue("still on its way", w.session.ui.qualityKey == "720")
    }

    // Paused in the pocket, the phone leaves the Wi-Fi: the stream is to be opened at the other
    // address, once there is a surface for it. That wait is not the stream's.
    @Test fun aStreamThatWaitsForTheAppToComeBackIsNotGivenUp() {
        for (quality in listOf("480", "original")) {
            val w = playing(quality)
            w.session.reportProgress("stop"); w.session.player.setPaused(true); w.session.hostStopped(); w.session.player.surfaceDestroyed(w.holder); w.idle(500)
            runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = w.server.url.replace("127.0.0.1", "localhost"))) }
            w.idle(60_000, step = 1_000)
            assertEquals("nothing is opened for nobody", 1, w.mpv.asked.size)
            w.session.hostStarted(); w.session.player.surfaceCreated(w.holder); w.quiet()
            val said = mutableSetOf<String>()
            w.idle(2_000) { w.session.osd?.let { said += it }; w.shows(301.0, quality) }
            assertEquals("asked for once: ${w.mpv.asked}", 2, w.mpv.asked.size)
            assertTrue(w.lastAsked, "//localhost:" in w.lastAsked)
            assertEquals("nothing went wrong", emptySet<String>(), said)
            w.mpv.opened(); w.mpv.picture(); w.idle(1_000)
            assertTrue("$quality: paused, as it was left", w.pausedNow)
            w.shows(301.0, quality)
            w.close(); world = null
        }
    }

    // ---- waiting for the server ----

    private fun PlayerWorld.serverGone() {
        away = true
        mpv.lost(); settle()
        // Every attempt fails: nobody is there.
        var tries = 0
        while (session.osd?.startsWith("Can't reach") != true && tries++ < 400) { idle(500); if (mpv.opening) mpv.refused() }
        assertTrue("it waits: ${session.osd}", session.osd.orEmpty().startsWith("Can't reach"))
    }

    @Test fun waitingForTheServerThePlaceStands() {
        val w = playing()
        w.serverGone()
        w.shows(301.0, "the bar")
        assertEquals("a remote and a page made again", 301.0, w.session.positionMs() / 1000.0, 1.1)
        w.away = false
        w.idle(40_000, step = 500); w.quiet()
        assertEquals("goes on by itself where it was", 301.0, w.askedAt, 1.1)
        w.plays(1.0)
        assertFalse(w.pausedNow)
        assertTrue("${w.reports()}", w.reports().none { it.second < 290 })
    }

    @Test fun anotherQualityWhileWaitingIsAskedForWhereItWas() {
        val w = playing()
        w.serverGone()
        w.session.actions.setQuality("480"); w.quiet()
        w.shows(301.0)
        w.idle(3_000) { w.shows(301.0) }
        w.away = false
        w.idle(40_000, step = 500); w.quiet()
        assertTrue("${w.mpv.asked}", "height=480" in w.lastAsked)
        assertEquals(301.0, w.askedAt, 1.1)
        // It opens: nothing is left of the wait.
        w.plays(2.0)
        w.shows(303.0)
        assertNull(w.session.osd)
        assertFalse(w.pausedNow)
    }

    @Test fun aSeekWhileWaitingIsWhereItGoesOn() {
        for (quality in listOf("original", "480")) {
            val w = playing(quality)
            w.serverGone()
            w.session.actions.seekTo(700.0); w.idle(1_000)
            w.shows(700.0, "$quality: the bar stays where it was let go")
            if (w.mpv.opening) w.mpv.refused()
            w.away = false
            w.idle(90_000, step = 500) { if (w.mpv.opening && w.mpv.current?.begins == 0.0 && quality == "480") w.mpv.refused() }
            w.quiet()
            assertEquals("$quality: ${w.mpv.asked}", 700.0, w.askedAt, 1.1)
            w.close(); world = null
        }
    }

    // The server does not answer for the token of the quality that was picked: the old stream
    // played on under a spinner, and then the menu named a quality nobody had asked for.
    @Test fun aQualityWhoseTokenDoesNotComeIsAskedForAgain() {
        val w = playing()
        w.app.api.forgetMediaToken("s1")
        w.away = true
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(300)
        assertTrue("said at once: ${w.session.osd}", w.session.osd.orEmpty().startsWith("Lost connection"))
        w.away = false
        // (A server that was away is asked again after ten seconds: AwayGate. What was open plays on until then.)
        var picture = 301.0
        w.idle(20_000) { if (w.mpv.asked.size == 1) picture = w.mpv.place!! }
        w.quiet()
        assertTrue("${w.mpv.asked}", "height=480" in w.lastAsked)
        assertEquals(picture, w.askedAt, 1.1)
        w.plays(1.0)
        assertNull(w.session.osd)
        w.shows(picture + 1.0)
    }

    // The Pause key of a remote or a headset, with the server away: it asked for the video again.
    @Test fun pauseWhileTheServerIsAwayStartsNothing() {
        val w = playing("480")
        w.serverGone()
        val asked = w.mpv.asked.size
        w.session.playPause(play = false); w.quiet(); w.idle(1_000)
        assertEquals("nothing is asked for", asked, w.mpv.asked.size)
        assertTrue(w.session.osd, w.session.osd.orEmpty().startsWith("Can't reach Roxy"))
        w.away = false
        w.idle(60_000, step = 500) { if (w.mpv.opening) { w.mpv.opened(); w.mpv.picture() } }
        assertTrue("it is back, and paused", w.mpv.picture && w.pausedNow)
        w.shows(301.0)
    }

    // ---- paused stays paused ----

    @Test fun aPausedVideoStaysPausedAtAnotherQuality() {
        val w = playing()
        w.session.actions.togglePause(); w.idle(500)
        w.session.actions.setQuality("480"); w.quiet()
        w.plays(2.0)
        assertTrue(w.pausedNow)
        w.shows(301.0)
        w.session.actions.togglePause(); w.idle(2_000)
        w.shows(303.0, "and plays when asked to")
    }

    @Test fun aPausedConversionStaysPausedAfterAFarSeek() {
        val w = playing("480")
        w.session.actions.togglePause(); w.idle(500)
        w.session.actions.seekTo(900.0); w.quiet()
        w.plays(2.0)
        assertTrue(w.pausedNow)
        w.shows(900.0)
        // And one a little back, past where this one began.
        w.session.actions.seekBy(-10); w.quiet(); w.plays(2.0)
        assertEquals("${w.mpv.asked}", 890.0, w.askedAt, 0.1)
        assertTrue(w.pausedNow)
        w.shows(890.0)
    }

    // A server error of a moment is asked again quietly: for the video as it was left.
    @Test fun aPausedVideoStaysPausedWhenTheOpenIsAskedAgain() {
        val w = playing()
        w.session.actions.togglePause(); w.idle(500)
        w.session.actions.setQuality("480"); w.quiet()
        w.mpv.refused(500); w.quiet(); w.idle(3_000); w.quiet()
        assertEquals("${w.mpv.asked}", 3, w.mpv.asked.size)
        w.plays(2.0)
        assertTrue(w.pausedNow)
        w.shows(301.0)
    }

    // What the player does by itself while there is no stream is not the viewer's pause.
    @Test fun aPausedVideoStaysPausedWhenTheServerIsBackAndAPlayingOnePlays() {
        for (paused in listOf(true, false)) {
            val w = playing()
            w.away = true; w.mpv.lost(); w.settle()
            if (paused) w.session.playPause(false)
            w.serverGone()
            w.away = false
            w.idle(60_000, step = 500); w.quiet()
            w.plays(2.0)
            assertEquals("paused: $paused ${w.mpv.asked}", paused, w.pausedNow)
            w.close(); world = null
        }
    }

    // "Play" from another device or a remote, with the player stopped on a refusal: it did nothing.
    @Test fun playFromAnotherDeviceTriesAgainAfterARefusal() {
        val w = playing()
        w.head = 500 to "unreadable"
        w.mpv.lost(); w.settle(); w.idle(100); w.mpv.refused(500); w.quiet(); w.idle(3_000); w.quiet()
        if (w.mpv.opening) { w.mpv.refused(500); w.quiet(); w.idle(500) }
        assertTrue("refused", w.session.refused != null)
        w.head = 200 to null
        val n = w.mpv.asked.size
        w.session.remotePause(false); w.settle(); w.quiet()
        assertEquals("${w.mpv.asked}", n + 1, w.mpv.asked.size)
        w.plays(1.0)
        assertFalse(w.pausedNow)
        w.shows(302.0)
    }

    @Test fun aPlayerMadeAgainPausedOpensPaused() {
        for (quality in listOf("original", "480")) {
            val w = PlayerWorld(quality, start = 300, fullscreen = false, startPaused = true).also { world = it }.shown().plays(2.0)
            assertTrue(quality, w.pausedNow)
            w.shows(300.0)
            w.session.actions.togglePause(); w.idle(2_000)
            w.shows(302.0)
            w.close(); world = null
        }
    }

    // Headphones out, a call, or the pause key, with the next picture still on its way: the
    // sound came on by itself, out of the phone.
    @Test fun aPauseWhileAFileOpensHolds() {
        val w = world(start = 300)
        w.session.player.surfaceCreated(w.holder)
        w.session.playPause(false) // before the file was even asked of mpv
        w.quiet(); w.plays(2.0)
        assertTrue(w.pausedNow)
        w.shows(300.0)
    }

    @Test fun aPauseWhileItReconnectsHolds() {
        val w = playing()
        w.mpv.lost(); w.settle()
        w.session.playPause(false); w.idle(100)
        w.quiet(); w.idle(500); w.plays(2.0)
        assertTrue("${w.mpv.asked}", w.mpv.asked.size == 2 && w.pausedNow)
    }

    @Test fun aLostStreamGoesOnPlayingByItself() {
        val w = playing()
        w.mpv.lost(); w.quiet(); w.idle(500); w.plays(2.0)
        assertFalse("mpv's own pause at the end of what came is not the viewer's", w.pausedNow)
        w.shows(303.0)
    }

    @Test fun aPauseWhileTheNextEpisodeOpensHolds() {
        val w = playing().knowsNext()
        w.session.actions.next()
        w.session.playPause(false)
        w.quiet(); w.plays(2.0)
        assertEquals("i2", w.session.itemId)
        assertTrue(w.pausedNow)
    }

    @Test fun theNextEpisodeOfAPausedOnePlays() {
        val w = playing().knowsNext()
        w.session.playPause(false); w.idle(300)
        w.session.actions.next(); w.quiet(); w.plays(2.0)
        assertEquals("i2", w.session.itemId)
        assertFalse(w.pausedNow)
    }

    // ---- seeks ----

    // Let go of at 12:00, the dot went back to where the video was for up to half a second.
    @Test fun aSeekIsShownAtOnce() {
        val w = playing()
        w.mpv.quickSeeks = false
        w.session.actions.seekTo(720.0)
        w.shows(720.0, "at once")
        w.session.actions.seekBy(10)
        w.shows(730.0, "and from there on")
        w.session.actions.seekBy(-30); w.session.actions.seekBy(-30)
        w.shows(670.0)
        w.idle(1_000)
        w.mpv.picture(); w.idle(500)
        w.shows(670.0)
    }

    @Test fun aSeekBeforeTheFileIsOpenIsMade() {
        val w = world(start = 300)
        w.session.player.surfaceCreated(w.holder)
        w.session.actions.seekTo(700.0) // its facts are still asked for
        w.shows(700.0)
        w.quiet()
        w.session.actions.seekBy(10) // asked of mpv, not open yet
        w.shows(710.0)
        w.plays(1.0)
        w.shows(711.0)
        assertEquals("nothing mpv would not take", emptyList<String>(), w.mpv.refusedSeeks)
    }

    // mpv's first word of a file is where it was asked for: with that heard before the file was
    // said to be open (paused, the page looks at once), the way back was taken for made.
    @Test fun aSeekBackInAPausedFileThatOpensIsMade() {
        val w = world(start = 300).shown()
        w.session.actions.seekTo(158.0); w.quiet()
        w.session.playPause(false); w.quiet()
        w.mpv.opened(); w.quiet()
        w.shows(158.0)
        assertEquals("mpv", 158.0, w.mpv.place!!, 0.1)
    }

    // The other way about: mpv takes the seek made at the open a moment later, and until then the
    // bar went back to where the file had been asked for.
    @Test fun theSeekMadeAtTheOpenIsShownAtOnce() {
        val w = world(start = 300).shown()
        w.session.actions.seekTo(158.0); w.quiet()
        w.mpv.opened(); w.lib.settle()
        w.lib.hold() // mpv is busy
        shadowOf(Looper.getMainLooper()).idle()
        w.shows(158.0, "mpv has not taken it yet")
        w.lib.release(); w.settle()
        w.plays(1.0)
        w.shows(159.0)
    }

    // A step of two seconds: where the video had been was taken for where it was sent.
    @Test fun aSmallStepMadeAtTheOpenIsShownAtOnce() {
        val w = world(start = 300).shown()
        w.session.actions.seekTo(302.0); w.quiet()
        w.mpv.opened(); w.lib.settle()
        w.lib.hold() // mpv is busy
        shadowOf(Looper.getMainLooper()).idle()
        w.shows(302.0, "mpv has not taken it yet")
        w.lib.release(); w.settle()
        w.plays(1.0)
        w.shows(303.0)
    }

    // A file that takes more than twenty seconds to open: the player no longer waited for it, and
    // sent the seek to an mpv that had nothing open.
    @Test fun aSeekWhileAFileIsOverdueIsMadeWhenItComes() {
        val w = playing("480")
        w.session.actions.setQuality("original"); w.quiet()
        w.idle(22_000)
        w.session.actions.seekTo(171.0); w.quiet()
        w.shows(171.0)
        w.idle(5_000) { w.shows(171.0, "while it is waited for") }
        w.plays(1.0)
        w.shows(172.0)
        assertEquals("nothing mpv would not take", emptyList<String>(), w.mpv.refusedSeeks)
    }

    @Test fun aSeekWhileItReconnectsIsWhereItGoesOn() {
        for (quality in listOf("original", "480")) {
            val w = playing(quality)
            w.away = true
            w.mpv.lost(); w.settle(); w.idle(100)
            w.answers { w.mpv.opening }; w.mpv.refused() // the first attempt; the next is two seconds away
            w.idle(200)
            w.session.actions.seekTo(700.0)
            w.shows(700.0)
            w.away = false
            w.idle(5_000); w.quiet()
            assertEquals("$quality: ${w.mpv.asked}", 700.0, w.askedAt, 1.1)
            w.plays(1.0)
            w.shows(701.0)
            w.close(); world = null
        }
    }

    // ---- back in a conversion ----

    /** At [at], in a 480p conversion that was asked to begin at [begins]. */
    private fun converted(begins: Int, at: Double): PlayerWorld {
        val w = playing(start = begins - 1)
        w.session.actions.setQuality("480"); w.quiet()
        assertEquals(begins.toDouble(), w.askedAt, 0.05)
        w.plays(at - begins)
        w.shows(at)
        return w
    }
    private fun PlayerWorld.seeksToldMpv() = lib.told().count { it == "seek" }

    // 2026-12-26, on a phone: 480p picked at 0:18, and "Back 10 seconds" went back to 0:18,
    // every time. A conversion holds nothing from before it began.
    @Test fun backPastAConversionsBeginningIsANewConversion() {
        val w = converted(begins = 18, at = 20.0)
        w.session.actions.seekBy(-10); w.quiet()
        w.shows(10.0, "at once")
        assertEquals("${w.mpv.asked}", 10.0, w.askedAt, 0.2)
        w.session.actions.seekBy(-10); w.quiet()
        assertEquals("and again, before that one is there: ${w.mpv.asked}", 0.0, w.askedAt, 0.2)
        assertEquals("nothing for mpv to seek", 0, w.seeksToldMpv())
        w.plays(3.0)
        w.shows(3.0)
        assertEquals("${w.mpv.asked}", 4, w.mpv.asked.size)
    }

    @Test fun backInsideAConversionIsASeekInIt() {
        val w = converted(begins = 600, at = 625.0)
        w.session.actions.seekBy(-10); w.quiet(); w.idle(600)
        w.shows(615.0)
        assertEquals("one seek, no new conversion: ${w.mpv.asked}", 1 to 2, w.seeksToldMpv() to w.mpv.asked.size)
        // Just before its first picture is its first picture: not worth another conversion.
        w.session.actions.seekTo(599.8); w.quiet(); w.idle(600)
        w.shows(600.0)
        assertEquals("${w.mpv.asked}", 2 to 2, w.seeksToldMpv() to w.mpv.asked.size)
    }

    // What lies behind the picture is held by its size (16 or 32 MiB): 15 s of 480p, less of
    // a high bitrate, minutes of a low one.
    @Test fun howFarBackAConversionCanBeSoughtIsWhatMpvHolds() {
        val w = playing(start = 599)
        w.mpv.behind = 5.0
        w.session.actions.setQuality("480"); w.quiet()
        w.plays(40.0)
        w.session.actions.seekBy(-10); w.quiet()
        assertEquals("only 5 s are held: ${w.mpv.asked}", 630.0, w.askedAt, 0.3)
        w.mpv.behind = 90.0
        w.plays(80.0)
        w.session.actions.seekBy(-60); w.quiet(); w.idle(600)
        w.shows(650.0)
        assertEquals("a minute is held: ${w.mpv.asked}", 3, w.mpv.asked.size)
        assertEquals(emptyList<String>(), w.mpv.refusedSeeks)
    }

    // However the conversion that is open was asked for: the player's first, one that was
    // reopened after a lost connection, one asked for again for its picture, and by a remote,
    // the headphones or the bar.
    @Test fun everyConversionKnowsItsBeginning() {
        val ways = mapOf<String, (PlayerWorld) -> Unit>(
            "opened as one" to {},
            "reconnected" to { it.mpv.lost(); it.settle(); it.idle(300); it.quiet(); it.plays(2.0) },
            "its picture back" to { it.session.player.surfaceDestroyed(it.holder); it.settle(); it.session.player.surfaceCreated(it.holder); it.quiet(); it.plays(2.0) },
            "sought far ahead" to { it.session.actions.seekTo(900.0); it.quiet(); it.plays(2.0) },
        )
        for ((way, make) in ways) {
            val w = world("480", start = 300).shown().plays(2.0)
            make(w)
            val began = w.askedAt
            val at = w.shown
            assertTrue("$way: $began to $at", at - began in 1.0..4.0)
            val n = w.mpv.asked.size
            w.session.remoteSeekBy(-10); w.settle(); w.quiet()
            assertEquals("$way: ${w.mpv.asked}", n + 1, w.mpv.asked.size)
            assertEquals(way, at - 10, w.askedAt, 0.6) // (the page looks at the clock twice a second)
            w.shows(at - 10, way)
            w.close(); world = null
        }
    }

    @Test fun backInAFileIsASeekInIt() {
        val w = playing(start = 17).also { it.idle(2_000) }
        w.session.actions.seekBy(-10); w.quiet(); w.idle(600)
        w.shows(10.0)
        assertEquals("${w.mpv.asked}", 1 to 1, w.seeksToldMpv() to w.mpv.asked.size)
        // And after a conversion: its beginning is not the file's.
        w.session.actions.setQuality("480"); w.quiet(); w.plays(2.0)
        w.session.actions.setQuality("original"); w.quiet(); w.plays(1.0)
        w.session.actions.seekBy(-10); w.quiet(); w.idle(600)
        w.shows(3.6)
        assertEquals("${w.mpv.asked}", 2 to 3, w.seeksToldMpv() to w.mpv.asked.size)
    }

    // ---- two streams asked for quickly ----

    // mpv never begins a file that another took the place of before it could: the count of
    // files on their way never came down again, and a stream that then would not open was not
    // noticed: the spinner stood for good.
    @Test fun aStreamThatNeverBeganIsNotWaitedFor() {
        val w = playing()
        w.mpv.holdLetGo = true
        w.session.actions.setQuality("480"); w.quiet()
        w.session.actions.setQuality("720"); w.quiet()
        w.mpv.letGo(); w.quiet(); w.mpv.letGo(); w.quiet()
        w.mpv.holdLetGo = false
        assertTrue("the one asked for last: ${w.mpv.current}", "height=720" in w.mpv.current?.url.orEmpty())
        w.mpv.refused(); w.idle(500); w.quiet()
        w.mpv.opened(); w.mpv.picture(); w.idle(2_000)
        w.shows(303.0, "asked for again, and playing: ${w.mpv.asked}")
        assertFalse(w.session.ui.buffering)
    }

    // The first quality opens in the very moment another is picked: taken for the new one,
    // its end was a lost connection.
    @Test fun aStreamThatWasReplacedAsItOpenedSaysNothing() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.mpv.opened() // on its way to the main thread
        w.mpv.holdLetGo = true
        w.session.actions.setQuality("720"); w.settle()
        val said = mutableSetOf<String>()
        w.idle(300) { w.session.osd?.let { said += it } }
        w.mpv.letGo(); w.mpv.holdLetGo = false; w.quiet()
        w.idle(1_000) { w.session.osd?.let { said += it }; w.shows(301.0) }
        assertEquals(emptySet<String>(), said)
        assertEquals("${w.mpv.asked}", 3, w.mpv.asked.size)
    }

    // ---- answers that come too late ----

    @Test fun nextWhileTheFirstFileIsStillAskedAboutPlaysTheNext() {
        val w = world(start = 300)
        w.hold("/v1/sources/s1")
        w.session.player.surfaceCreated(w.holder)
        w.knowsNext()
        w.session.actions.next(); w.quiet()
        w.free("/v1/sources/s1"); w.quiet()
        assertEquals("i2", w.session.itemId)
        assertEquals("only the next one is opened: ${w.mpv.asked}", listOf("stream/s2"), w.mpv.asked.map { it.toString().substringBefore('?') })
    }

    @Test fun aQualityPickedWhileTheFileIsStillAskedAboutIsWhatPlays() {
        val w = world(start = 300)
        w.hold("/v1/sources/s1")
        w.session.player.surfaceCreated(w.holder); w.settle()
        w.session.actions.setQuality("480"); w.quiet()
        w.free("/v1/sources/s1"); w.quiet()
        assertTrue("${w.mpv.asked}", "height=480" in w.lastAsked)
        assertEquals("${w.mpv.asked}", 1, w.mpv.asked.size)
        w.plays(1.0)
        assertEquals("480", w.session.ui.qualityKey)
        w.shows(301.0)
        // What the server said of the file is known all the same.
        assertTrue(w.session.ui.segments.isNotEmpty() && w.session.ui.durationSec == 1440.0)
    }

    @Test fun aTokenThatComesAfterTheViewerWentBackToTheOriginalIsForNothing() {
        val w = playing()
        w.app.api.forgetMediaToken("s1")
        w.hold("/token")
        w.session.actions.setQuality("480"); w.settle()
        w.session.actions.setQuality("original"); w.settle()
        w.free("/token"); w.quiet()
        assertTrue("${w.mpv.asked}", "/stream/s1" in w.lastAsked)
        w.plays(1.0)
        assertEquals("original", w.session.ui.qualityKey)
    }

    // A stream needs a media token first, and over a slow line (or once the last one ran out)
    // that takes its time. What was open plays on meanwhile, and its clock was taken for the
    // new one's: the bar went back from where the viewer had just gone, and to 0:00 after that.
    @Test fun aSeekWhoseTokenTakesItsTimeHolds() {
        val w = playing("480")
        w.app.api.forgetMediaToken("s1")
        w.hold("/token")
        w.session.actions.seekTo(900.0); w.settle()
        w.shows(900.0)
        w.idle(22_000)
        w.shows(900.0, "the old stream plays on")
        w.session.actions.seekBy(-10); w.idle(1_000)
        w.shows(890.0)
        w.free("/token"); w.quiet()
        assertEquals(w.lastAsked, 890.0, w.askedAt, 0.1)
        w.shows(890.0, "asked for")
        w.mpv.opened(); w.idle(4_000)
        w.shows(890.0, "open, with no picture yet")
    }

    // The same with a file mpv cannot be told of yet, because it is still letting the last one
    // go: the next episode was shown at the place of the one before it.
    @Test fun aStreamThatWaitsBehindTheLastOneIsWhereItBegins() {
        val w = playing("480", start = 700).knowsNext()
        w.mpv.holdLetGo = true
        w.session.actions.setQuality("720"); w.quiet()
        w.session.actions.next(); w.quiet()
        w.session.actions.seekTo(578.0); w.quiet()
        w.idle(22_000)
        w.shows(578.0)
        w.mpv.holdLetGo = false
        w.mpv.letGo(); w.quiet()
        w.plays(1.0)
        assertTrue(w.lastAsked, "/s2/" in w.lastAsked)
        w.shows(579.0)
    }

    // Another quality: the picture goes on until the token is there, and the new stream from it.
    @Test fun aQualityWhoseTokenTakesItsTimeGoesOnFromThePicture() {
        val w = playing()
        w.app.api.forgetMediaToken("s1")
        w.hold("/token")
        w.session.actions.setQuality("480"); w.settle()
        w.shows(301.0)
        w.idle(4_000)
        w.shows(305.0, "it plays on")
        w.free("/token"); w.quiet()
        assertEquals(w.lastAsked, 305.0, w.askedAt, 1.1)
        w.shows(305.0, "asked for")
        w.mpv.opened(); w.idle(4_000)
        w.shows(305.0, "open, with no picture yet")
    }

    // Two streams on their way and a third picked, for which no token came: the second opened
    // after all, and played under the third one's name.
    @Test fun theQualityNamedIsTheOneThatPlays() {
        val w = playing("480")
        w.mpv.holdLetGo = true
        w.session.actions.setQuality("1080"); w.quiet()
        w.session.actions.seekTo(900.0); w.quiet() // waits for the first of them
        w.app.api.forgetMediaToken("s1"); w.away = true
        w.session.actions.setQuality("720"); w.quiet()
        w.mpv.holdLetGo = false
        w.mpv.letGo(); w.quiet()
        w.away = false
        w.idle(60_000, step = 500) { if (w.mpv.opening) w.mpv.opened(); w.mpv.picture() }
        w.quiet()
        assertEquals("720", w.session.ui.qualityKey)
        assertTrue("${w.mpv.asked}", "height=720" in w.mpv.current!!.url)
        assertTrue("it plays on from there: ${w.shown}", w.shown > 900.0)
    }

    @Test fun aRefusalOfAStreamNobodyWantsAnyMoreIsNotShown() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.head = 404 to "file_gone"
        w.hold("/v1/stream/s1")
        w.mpv.refused(500); w.settle()
        w.session.actions.setQuality("720"); w.quiet()
        w.plays(1.0)
        w.free("/v1/stream/s1"); w.quiet(); w.idle(500)
        assertNull(w.session.refused)
        assertFalse(w.pausedNow)
        w.shows(302.0)
    }

    // The app hears of a move once. What is in flight then is lost on the old address.
    @Test fun aMoveToAnotherAddressWhileAStreamOpensIsFollowed() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = w.server.url.replace("127.0.0.1", "localhost"))) }
        w.idle(200); w.quiet()
        w.mpv.opened(); w.mpv.picture(); w.idle(500); w.quiet()
        assertTrue("${w.mpv.asked}", "//localhost:" in w.lastAsked)
        assertEquals(301.0, w.askedAt, 1.6)
    }

    @Test fun aSeekWhileTheMoveIsPreparedIsKept() {
        val w = playing()
        w.app.api.forgetMediaToken("s1")
        w.hold("/token")
        runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = w.server.url.replace("127.0.0.1", "localhost"))) }
        w.idle(300)
        w.session.actions.seekTo(700.0); w.idle(500)
        w.free("/token"); w.quiet()
        assertTrue(w.lastAsked, "//localhost:" in w.lastAsked)
        assertEquals(700.5, w.askedAt, 1.1)
    }

    // ---- the next episode ----

    @Test fun nextInTheCreditsFinishesTheEpisodeAlsoWhileAnotherQualityOpens() {
        val w = playing(start = 1400).knowsNext()
        w.session.actions.setQuality("480"); w.quiet()
        w.mpv.opened(); w.idle(300) // open, and mpv says 0:00
        w.session.actions.next(); w.quiet()
        assertTrue("marked watched: ${w.server.seen.map { it.path }.filter { "/me/" in it }}", w.server.seen.any { it.path.startsWith("/v1/me/played/i1") })
        assertEquals("i2", w.session.itemId)
    }

    // "Play on" another device, pressed while the next episode opens at a lower quality: it was
    // told 0:00, and began there.
    @Test fun aSeekWhileTheNextEpisodeOpensIsWhatOtherDevicesAreTold() {
        val w = playing("480").knowsNext()
        w.session.actions.next(); w.quiet()
        assertEquals("the next one, at its beginning", 0L, w.session.positionMs())
        w.session.actions.seekTo(600.0); w.quiet()
        w.shows(600.0)
        assertEquals(600_000.0, w.session.positionMs().toDouble(), 1000.0)
    }

    // The same once that one was refused: the page said 10:00 and Try again, the other device 0:00.
    @Test fun aRefusedNextEpisodeIsWhereItWasLeft() {
        val w = playing("480").knowsNext()
        w.session.actions.next(); w.quiet()
        w.session.actions.seekTo(600.0); w.quiet()
        w.mpv.refused(500); w.quiet()
        w.mpv.refused(500); w.quiet()
        w.idle(30_000, step = 500) { if (w.mpv.opening) w.mpv.refused(500) }
        assertTrue("refused", w.session.refused != null)
        w.shows(600.0)
        assertEquals(600_000.0, w.session.positionMs().toDouble(), 1000.0)
    }

    // Over a slow line the next one's file is asked for only seconds after the press: the old one
    // played on under the new one's name, and nothing said that anything was coming.
    @Test fun nextIsAnsweredAtOnce() {
        val w = playing("480").knowsNext()
        w.app.api.forgetMediaToken("s2")
        w.hold("/token")
        w.session.actions.next(); w.settle()
        assertEquals("i2", w.session.itemId)
        w.shows(0.0)
        w.idle(500)
        val left = w.mpv.place!!
        w.idle(5_000) {
            w.shows(0.0, "its own place")
            assertTrue("something is coming", w.session.ui.buffering && !w.session.ui.paused)
        }
        assertEquals("the old one has stopped", left, w.mpv.place!!, 0.05)
        assertEquals("told once where it was left", 1, w.reports().filter { it.first == "i1" }.map { it.second }.distinct().count { it > 300.0 })
        w.free("/token"); w.quiet()
        assertTrue(w.lastAsked, "/s2/" in w.lastAsked)
        w.plays(1.0)
        w.shows(1.0)
        assertFalse(w.pausedNow || w.session.ui.paused || w.session.ui.buffering)
    }

    @Test fun aPauseWhileTheNextOneComesIsForThatOne() {
        val w = playing("480").knowsNext()
        w.app.api.forgetMediaToken("s2")
        w.hold("/token")
        w.session.actions.next(); w.settle(); w.idle(1_000)
        w.session.playPause(); w.settle()
        assertTrue("paused", w.session.ui.paused && !w.session.ui.buffering)
        w.session.playPause(); w.settle()
        assertTrue("and not", !w.session.ui.paused && w.session.ui.buffering)
        w.session.playPause(); w.settle()
        w.free("/token"); w.quiet()
        w.plays(1.0)
        assertTrue(w.pausedNow && w.session.ui.paused)
        w.shows(0.0)
        w.session.playPause(); w.settle(); w.idle(1_000)
        w.shows(1.0)
    }

    // The next one cannot be had: what is said then is said of that one, and the old one stays where it stopped.
    @Test fun nextWithTheServerAwayWaitsForTheNextOne() {
        val w = playing("480").knowsNext()
        w.app.api.forgetMediaToken("s2")
        w.away = true
        w.session.actions.next(); w.quiet(); w.idle(500)
        val left = w.mpv.place
        var said = false
        w.idle(150_000, step = 500) {
            said = said || w.session.osd.orEmpty().startsWith("Can't reach Roxy")
            assertEquals("i2", w.session.itemId)
            w.shows(0.0)
            if (w.mpv.opening) w.mpv.refused() else if (w.mpv.current?.url.orEmpty().contains("/s1/")) assertEquals("the old one has stopped", left!!, w.mpv.place!!, 0.05)
        }
        assertTrue("the waiting line: ${w.session.osd}", said)
        assertFalse(w.session.ui.buffering)
        w.away = false
        w.idle(90_000, step = 500) { if (w.mpv.opening) { w.mpv.opened(); w.mpv.picture() } }
        assertTrue("${w.mpv.asked}", "s2" in w.mpv.current!!.url)
        assertNull(w.session.osd)
        assertFalse(w.pausedNow)
    }

    // Over a slow line another quality takes its time: Next was not taken until it was open.
    @Test fun nextWhileAnotherQualityOpensPlaysTheNext() {
        val w = playing().knowsNext()
        w.session.actions.setQuality("480"); w.quiet()
        w.hold("/v1/sources/s2")
        w.session.actions.next(); w.settle()
        assertEquals("i2", w.session.itemId)
        w.mpv.refused(500); w.settle(); w.idle(500) // what was on its way for the episode left behind
        w.free("/v1/sources/s2"); w.quiet()
        w.plays(1.0)
        assertEquals("${w.mpv.asked}", 3, w.mpv.asked.size)
        assertTrue("${w.mpv.asked}", "s2" in w.lastAsked)
        assertNull(w.session.refused)
        w.shows(1.0)
        assertTrue("the first was left at its place, not watched: ${w.reports()}", w.reports().any { it.first == "i1" && it.second in 300.0..303.0 } && w.server.seen.none { "/me/played/" in it.path })
    }

    @Test fun nextWhileTheStreamIsLostPlaysTheNext() {
        val w = playing().knowsNext()
        w.mpv.lost(); w.settle(); w.idle(100); w.mpv.refused(); w.idle(300)
        assertTrue(w.session.osd.orEmpty().startsWith("Lost connection"))
        w.session.actions.next(); w.quiet()
        w.plays(1.0)
        assertEquals("i2", w.session.itemId)
        assertTrue("${w.mpv.asked}", "s2" in w.lastAsked)
        w.idle(10_000); w.quiet()
        assertTrue("nothing goes back to the first: ${w.mpv.asked}", "s2" in w.lastAsked)
        assertNull(w.session.osd)
    }

    // The card counts down to 0 while the stream is being opened again: Next was not taken
    // then, and the card stood at 0.
    @Test fun aCountdownThatEndsWhileTheStreamOpensGoesOn() {
        val w = world(start = 1427, settings = { it.copy(nextCard = true, autoplay = true) }).shown().plays(1.0)
        w.knowsNext()
        w.idle(500)
        assertTrue("the card is up", w.session.nextCard != null)
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(12_000); w.quiet()
        assertEquals("went on", "i2", w.session.itemId)
    }

    @Test fun gonebackFromTheEndTheStreamIsLookedAfterAgain() {
        val w = world(start = 1420, episode = 3, settings = { it.copy(autoplay = false) }).shown().plays(25.0)
        w.quiet()
        assertTrue("${w.reports()} ${w.server.seen.map { it.method + " " + it.path }}", w.reports().isNotEmpty() && w.reports().last().second >= 1439.0)
        val ends = w.reports().size
        w.session.actions.seekTo(1300.0); w.idle(500)
        w.session.playPause(true); w.idle(1_000)
        w.shows(1301.0)
        runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = w.server.url.replace("127.0.0.1", "localhost"))) }
        w.idle(300); w.quiet()
        assertTrue("the stream follows the address: ${w.mpv.asked}", "//localhost:" in w.lastAsked)
        w.plays(145.0); w.quiet()
        assertTrue("its end is told again: ${w.reports()}", w.reports().size > ends && w.reports().last().second >= 1439.0)
    }

    // ---- which tracks play ----

    // The dub was saved for this episode; at 480p (a slow line steps down by itself) it was
    // the settings' language again.
    @Test fun theSavedSoundAndSubtitlesPlayInAConversionToo() {
        val w = world("480", start = 300, audioIndex = 2, subtitleIndex = 4).shown().plays(1.0)
        assertEquals("sound", 2, w.session.ui.currentAid)
        assertEquals("subtitles", 2, w.session.ui.currentSid)
    }

    // A slow line steps down by itself, in the middle of the dub that was saved for it.
    @Test fun anotherQualityGoesOnInTheSavedSound() {
        val w = world(start = 300, audioIndex = 2, subtitleIndex = 4).shown().plays(1.0)
        assertEquals("the file", 2, w.session.ui.currentAid)
        w.session.actions.setQuality("480"); w.quiet()
        w.plays(1.0)
        assertEquals("sound", 2, w.session.ui.currentAid)
        assertEquals("subtitles", 2, w.session.ui.currentSid)
    }

    // Picked at 480p, the dub was not there the next time: nothing was saved of a conversion.
    @Test fun aTrackPickedInAConversionIsSaved() {
        val w = playing("480")
        w.session.actions.selectAudio(2); w.session.actions.selectSubtitle(2); w.quiet()
        w.session.reportProgress("stop"); w.quiet()
        val last = w.server.seen.last { it.path == "/v1/me/progress" }.body
        assertTrue(last, "\"audioIndex\":2" in last && "\"subtitleIndex\":4" in last)
    }

    // A dub whose own subtitles are signs only, with the full ones beside it: the app stayed on the
    // signs, whatever the setting said ("Always full dialogue"), and the website showed the dialogue.
    @Test fun theFullSubtitlesBesideASignsTrackAreShown() = fullSubtitlesShown("original")

    @Test fun theFullSubtitlesBesideASignsTrackAreShownInAConversionToo() = fullSubtitlesShown("480")

    private fun fullSubtitlesShown(quality: String) {
        val w = PlayerWorld(quality, start = 300, signsOnly = true).also { world = it }.shown().plays(1.0)
        w.answers { w.lib.now("sid").toString() == "2" }
        assertEquals("the file beside it, added as the second", "2", w.lib.now("sid").toString())
    }

    @Test fun signsAreStillWhatADubHasWhereTheSettingSaysSo() {
        val w = PlayerWorld(start = 300, signsOnly = true, subMode = "signs").also { world = it }.shown().plays(1.0)
        w.answers { "sub-add" in w.lib.told() }
        w.idle(1_000)
        assertEquals("1", w.lib.now("sid").toString())
    }

    // ---- a slow start ----

    // A heavy file on a slow line: mpv reads from the keyframe before the place and throws that away, 8-9 s
    // in which its read-ahead's end stands though the line is full. It was opened again, and again, for ever.
    @Test fun aStartThatStillLoadsIsNotBegunAnew() {
        val w = PlayerWorld(start = 700, fileBytes = { 900_000_000 }).also { world = it }.shown()
        w.mpv.opened(); w.settle()
        w.lib.say("paused-for-cache", true); w.lib.say("cache-speed", 350_000L)
        var brought = 0L
        w.session.receivedBytes = { brought }
        repeat(30) { brought += 175_000; w.idle(500) } // (after 20 s a lower quality is tried, and sooner on a line that carries not even half: SlowLink)
        assertEquals("asked for once: ${w.mpv.asked}", 1, w.mpv.asked.size)
        assertNull(w.session.osd)
        w.mpv.picture(); w.settle(); w.idle(1_000)
        w.shows(701.0)
    }

    // A connection that died: mpv's speed stands at what its last second brought, and only the app's own questions are answered.
    @Test fun aStartWhoseConnectionDiedIsBegunAnew() {
        val w = world(start = 700).shown()
        w.mpv.opened(); w.settle()
        w.lib.say("paused-for-cache", true)
        w.lib.say("cache-speed", 350_000L)
        var brought = 0L
        w.session.receivedBytes = { brought }
        var tries = 0
        while (w.mpv.asked.size < 2 && tries++ < 30) { brought += 900; w.idle(500) }
        assertEquals("opened again", 2, w.mpv.asked.size)
        assertEquals(700.0, w.askedAt, 0.5)
    }

    // ---- a slow line ----

    /** The line carries [kbps] and mpv never has enough, for [ms]: each half second a look. */
    private fun PlayerWorld.starvedAt(kbps: Long, ms: Long) {
        var brought = 0L
        session.receivedBytes = { brought }
        mpv.ahead = 1.0; lib.say("cache-speed", kbps * 1000 / 8)
        repeat((ms / 500).toInt()) { brought += kbps * 1000 / 8 / 2; idle(500) }
    }

    // 2026-12-26: a 6.5 Mb/s episode at 3 Mb/s went to 720p, which took 4.3, and then to 480p: 40 s for 28 s of film.
    @Test fun aSlowLineGoesOnceAndToTheBestItCarries() {
        val w = PlayerWorld(start = 300, fileBytes = { 1_170_000_000 }).also { world = it }.shown().plays(16.0)
        w.starvedAt(3000, 9_000)
        assertEquals("one other stream: ${w.mpv.asked}", 2, w.mpv.asked.size)
        assertTrue(w.lastAsked, "height=1080&bitrate=2000" in w.lastAsked && "light=1" in w.lastAsked)
        assertEquals("Slow connection: playing at 1080p light", w.session.osd)
        w.plays(1.0)
        assertEquals("1080-light", w.session.ui.qualityKey)
        assertEquals("up to 2 Mbit/s", w.session.ui.qualityOptions.first { it.key == "1080-light" }.rate)
    }

    // What the line was found to carry holds for the next episode, and a light one is asked for at that.
    @Test fun aLineALittleShortOfItHasItAtLess() {
        val w = PlayerWorld(start = 300, fileBytes = { 1_170_000_000 }).also { world = it }.shown().plays(16.0)
        w.starvedAt(1700, 24_000)
        // (After three seconds of it, not after four: of a stream with a second left. Not at the 2,000 it is offered at.)
        assertTrue(w.lastAsked, Regex("height=1080&bitrate=1[45][0-9]0&").containsMatchIn(w.lastAsked))
        w.plays(1.0)
        assertEquals("up to 1.5 Mbit/s", w.session.ui.qualityOptions.first { it.key == "1080-light" }.rate)
        w.knowsNext(); w.session.actions.next(); w.quiet()
        assertTrue(w.lastAsked, "s2/transcode" in w.lastAsked && Regex("height=1080&bitrate=1[45][0-9]0&").containsMatchIn(w.lastAsked))
    }

    // Two stalls right after the start: the line was not measured yet, and what plays best on one of 3 was tried on 1.7.
    @Test fun aLineTooSlowFromTheStartIsKnownByThen() {
        val w = PlayerWorld(start = 300, fileBytes = { 1_170_000_000 }).also { world = it }.shown().plays(0.1)
        var brought = 0L
        w.session.receivedBytes = { brought }
        fun waits(ms: Int, stalled: Boolean) { w.mpv.ahead = 1.0; w.mpv.stall(stalled); repeat(ms / 500) { brought += 1700 * 1000 / 8 / 2; w.idle(500) } }
        waits(5_500, true); waits(500, false); waits(1_000, true); waits(500, false); waits(1_000, true); w.quiet()
        assertEquals("${w.mpv.asked}", 2, w.mpv.asked.size)
        assertTrue(w.lastAsked, Regex("height=1080&bitrate=1[45][0-9]0&").containsMatchIn(w.lastAsked))
    }

    @Test fun aFileFarTooHeavyForTheLineIsNotWaitedFor() {
        val w = PlayerWorld(start = 300, fileBytes = { 1_550_000_000 }).also { world = it }.shown().plays(0.1)
        w.starvedAt(1700, 12_000); w.quiet()
        assertEquals("${w.mpv.asked}", 2, w.mpv.asked.size)
        assertTrue(w.lastAsked, Regex("height=1080&bitrate=1[45][0-9]0&").containsMatchIn(w.lastAsked))
    }

    // A quality says "no more than this": the next episode's file takes less as it is, and is the better picture.
    @Test fun anEpisodeLighterThanThePickPlaysAsItIs() {
        val w = PlayerWorld(start = 300, fileBytes = { if (it == 2) 270_000_000 else 1_170_000_000 }).also { world = it }.shown().plays(1.0)
        w.session.actions.setQuality("1080-light"); w.quiet(); w.plays(1.0)
        w.knowsNext(); w.session.actions.next(); w.quiet()
        assertTrue("1.5 Mb/s of its own: ${w.lastAsked}", "/v1/stream/s2" in w.lastAsked)
        w.plays(1.0)
        assertEquals("original", w.session.ui.qualityKey)
        w.knowsNext(); w.session.actions.next(); w.quiet()
        assertTrue("and the one after it is what was picked: ${w.lastAsked}", "s3/transcode?height=1080&bitrate=2000" in w.lastAsked)
    }

    // The original played, the pick before it not being worth it for this file. Picked in the
    // menu it was already ticked, and nothing was made of it: the next one was the light one again.
    @Test fun theOriginalPickedWhereItPlaysAlreadyIsWhatIsPicked() {
        val w = PlayerWorld(start = 300, fileBytes = { if (it == 2) 270_000_000 else 1_170_000_000 }).also { world = it }.shown().plays(1.0)
        w.session.actions.setQuality("1080-light"); w.quiet(); w.plays(1.0)
        w.knowsNext(); w.session.actions.next(); w.quiet(); w.plays(1.0)
        val asked = w.mpv.asked.size
        w.session.actions.setQuality("original"); w.quiet()
        assertEquals("nothing is opened for it", asked, w.mpv.asked.size)
        w.knowsNext(); w.session.actions.next(); w.quiet()
        assertTrue(w.lastAsked, "/v1/stream/s3" in w.lastAsked)
    }

    // The settings' figure is a round one: a file of 2.3 Mb/s is not converted for "up to 2".
    @Test fun aFileALittlePastTheSettingsPlaysAsItIs() {
        fun ofRate(kbps: Long) = PlayerWorld(quality = "1080-light", start = 300, fileBytes = { kbps * 180_000 })
        ofRate(2300).also { world = it }.shown().plays(1.0).let { w -> assertTrue(w.lastAsked, "/v1/stream/s1" in w.lastAsked); w.close() }
        ofRate(2600).also { world = it }.shown().plays(1.0).let { w -> assertTrue(w.lastAsked, "height=1080&bitrate=2000" in w.lastAsked) }
    }

    // A light one of a light file: not at as much as the file itself takes.
    @Test fun aLightOneIsAskedForAtLessThanTheFile() {
        val w = PlayerWorld(start = 300, fileBytes = { 1900L * 180_000 }).also { world = it }.shown().plays(1.0)
        assertEquals("up to 1.5 Mbit/s", w.session.ui.qualityOptions.first { it.key == "1080-light" }.rate)
        w.session.actions.setQuality("1080-light"); w.quiet()
        assertTrue(w.lastAsked, "height=1080&bitrate=15" in w.lastAsked && "light=1" in w.lastAsked)
    }

    // ---- what is said over the picture ----

    // Another quality picked under "Lost connection": the words stood over the video from then on.
    @Test fun lostConnectionGoesWhenAnotherStreamPlays() {
        val w = playing("480")
        w.away = true
        w.mpv.stall(true)
        var tries = 0
        while (w.session.osd?.startsWith("Lost connection") != true && tries++ < 60) w.idle(500)
        assertTrue("it says so: ${w.session.osd}", w.session.osd.orEmpty().startsWith("Lost connection"))
        w.away = false
        w.session.actions.setQuality("720"); w.quiet()
        w.plays(3.0)
        assertNull(w.session.osd)
    }

    // ---- the picture ----

    // The surface comes back in the moment the conversion has opened without it.
    @Test fun aConversionThatOpenedWithoutItsPictureIsAskedForAgain() {
        val w = playing("480")
        w.session.actions.seekTo(900.0); w.quiet()
        w.session.player.surfaceDestroyed(w.holder)
        w.session.player.settled()
        w.mpv.opened() // the app is still away: it opens with no picture
        w.lib.settle() // (the player has heard of it, the page has not)
        w.session.player.surfaceCreated(w.holder)
        w.quiet()
        w.plays(1.0)
        assertFalse("${w.mpv.asked}", w.mpv.black)
        w.shows(901.0)
    }
}
