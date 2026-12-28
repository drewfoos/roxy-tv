package tv.roxy.tv.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.util.ReflectionHelpers

/**
 * Another quality while the film plays on (2026-12-26): the player over an mpv whose steps the
 * test makes. Before, the film was gone from the choice until the new stream had its first
 * picture; [PlayerMomentsTest] has that way, which is still a slow line's, a pause's and a seek's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerChangeOverTest {
    private var world: PlayerWorld? = null
    @After fun tearDown() { world?.close() }

    private fun playing(quality: String = "original", start: Int = 300, downloaded: Boolean = false, fileBytes: (Int) -> Long = { 6_000_000_000 }, signsOnly: Boolean = false, subMode: String = "full"): PlayerWorld {
        val w = PlayerWorld(quality, start, downloaded = downloaded, fileBytes = fileBytes, signsOnly = signsOnly, subMode = subMode, beside = true).also { world = it }
        w.lib.aheadHolds = 0.0
        return w.shown().plays(1.0)
    }

    /** A soundbar on HDMI that takes [encodings] in frames of their own, and nothing else but stereo. */
    private fun soundbar(vararg encodings: Int) {
        val film = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        for (e in encodings) for (mask in listOf(AudioFormat.CHANNEL_OUT_5POINT1, AudioFormat.CHANNEL_OUT_STEREO))
            ShadowAudioTrack.addDirectPlaybackSupport(AudioFormat.Builder().setEncoding(e).setSampleRate(48_000).setChannelMask(mask).build(), film)
        val audio = ApplicationProvider.getApplicationContext<Context>().getSystemService(AudioManager::class.java)
        val bar = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_HDMI_ARC).build()
        // (What the soundbar lists: the stand-in device leaves it null.)
        val port = ReflectionHelpers.getField<Any>(bar, "mPort")
        for ((name, value) in listOf("mFormats" to encodings, "mChannelMasks" to intArrayOf(), "mChannelIndexMasks" to intArrayOf()))
            port.javaClass.superclass!!.getDeclaredField(name).apply { isAccessible = true }.set(port, value)
        shadowOf(audio).setOutputDevices(listOf(bar))
        assertEquals(listOf("ac3", "dts"), AudioPassthrough.look(ApplicationProvider.getApplicationContext()).formats.map { it.mpv })
    }

    private val PlayerWorld.url get() = lib.ahead?.url.orEmpty()
    private val PlayerWorld.beginsAt get() = lib.ahead!!.from

    // ---- the change itself ----

    @Test fun theFilmPlaysOnUntilTheOtherQualityIsThere() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        assertEquals("what plays is left alone", 1, w.mpv.asked.size)
        assertTrue(w.url, "height=480" in w.url && "light=1" in w.url)
        assertFalse("the token goes beside the address, never in it", "mt=" in w.url)
        assertTrue("${w.beginsAt}", w.beginsAt in 303.5..309.5)
        assertEquals("the menu has the choice", "480", w.session.ui.qualityKey)
        assertEquals("Changing to 480p…", w.session.osd)
        val begins = w.beginsAt
        w.lib.aheadHas(5.0)
        var last = w.shown
        var moved = 0
        w.idle(12_000) {
            assertFalse("no spinner", w.session.ui.buffering)
            assertTrue("it never goes back: ${w.shown} after $last", w.shown >= last - 0.05)
            assertTrue("nor jumps: ${w.shown} after $last", w.shown <= last + 0.7)
            if (w.shown > last) moved++
            last = w.shown
        }
        assertEquals("asked for once more, with what is here", 2, w.mpv.asked.size)
        val taken = w.mpv.asked.last()
        assertTrue("$taken", taken.here && taken.conversion)
        assertEquals("from its first picture", begins, taken.at, 0.01)
        assertEquals(313.0, w.shown, 0.6)
        assertEquals("480", w.session.ui.qualityKey)
        assertNull(w.session.osd)
        assertTrue(w.reports().none { it.second !in 299.0..316.0 })
        // The conversion holds nothing from before it began: a seek back past that is a new one.
        w.session.actions.seekTo(begins - 20); w.quiet()
        assertEquals("${w.mpv.asked}", 3, w.mpv.asked.size)
        assertEquals(begins - 20, w.askedAt, 0.1)
    }

    @Test fun backToTheFileOnItsOwnTracks() {
        val w = playing("480")
        w.session.actions.setQuality("original"); w.quiet()
        assertTrue(w.url, "/v1/stream/s1" in w.url)
        w.lib.aheadHas(8.0)
        w.idle(9_000)
        val taken = w.mpv.asked.last()
        assertTrue("$taken", taken.here && !taken.conversion)
        // Its keyframes are where they are: the film was a second past one, and went over there and then.
        assertEquals(301.0, taken.at, 0.3)
        assertEquals("original", w.session.ui.qualityKey)
        assertEquals("the file is opened on the subtitles chosen for it", "1", w.lib.now("sid")?.toString())
        assertFalse(w.session.ui.buffering)
        w.session.actions.seekTo(100.0); w.settle()
        assertEquals("a file can be gone back in", 2, w.mpv.asked.size)
    }

    /**
     * On a soundbar that takes surround as Dolby Digital only: the file come back to has its
     * sound encoded from the start. Opened as if nothing were known of it, the sound began
     * decoded and was opened again once the file was: two gaps in it for one change.
     */
    @Test fun backToAFileWithSurroundItsSoundIsOpenedOnce() {
        soundbar(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DTS)
        val w = PlayerWorld("480", 300, beside = true, surround = true).also { world = it }
        w.lib.aheadHolds = 0.0
        // (A conversion's sound is one track, in stereo.)
        val ofTheFile = w.lib.nextTracks
        w.lib.nextTracks = listOf(ofTheFile[0], ofTheFile[1] + ("demux-channel-count" to 2))
        w.shown().plays(1.0)
        w.lib.nextTracks = ofTheFile
        w.lib.calls.clear()
        w.session.actions.setQuality("original"); w.quiet()
        w.lib.aheadHas(8.0)
        w.idle(9_000)
        assertFalse("${w.mpv.asked.last()}", w.mpv.asked.last().conversion)
        val told = w.lib.told()
        val load = told.indexOfLast { it.startsWith("loadfile") }
        val chain = told.withIndex().filter { it.value.startsWith("af=") }
        assertTrue("encoded before it is opened: $told", chain.any { it.index < load && "ac3" in it.value })
        assertEquals("and not changed after", emptyList<String>(), chain.filter { it.index > load }.map { it.value })
    }

    @Test fun fromOneConversionToAnother() {
        val w = playing("480")
        w.session.actions.setQuality("720"); w.quiet()
        val begins = w.beginsAt
        w.lib.aheadHas(20.0); w.idle(9_000)
        assertTrue("${w.mpv.asked}", w.mpv.asked.last().here && "height=720" in w.lastAsked)
        assertEquals("720", w.session.ui.qualityKey)
        assertEquals(310.0, w.shown, 0.7)
        // Where it begins is known: a blink before its first picture is that picture, and no third stream.
        w.session.actions.seekTo(begins - 0.2); w.quiet()
        assertEquals("${w.mpv.asked}", 2, w.mpv.asked.size)
    }

    // mpv has nothing for a moment while the one takes over from the other: no spinner for that, but for a wait that lasts.
    @Test fun aSpinnerOnlyWhereItLasts() {
        val w = playing()
        w.mpv.holdLetGo = true
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(8.0)
        for (i in 0 until 100) { if (w.mpv.asked.size == 2) break; w.idle(100); assertFalse(w.session.ui.buffering) }
        assertEquals(2, w.mpv.asked.size)
        w.idle(500) { assertFalse("a moment", w.session.ui.buffering) }
        w.idle(1_000)
        assertTrue("it lasts", w.session.ui.buffering)
        w.mpv.letGo(); w.idle(1_000)
        assertFalse(w.session.ui.buffering)
        assertEquals("480", w.session.ui.qualityKey)
    }

    // At home a stream is there in a third of a second: nobody waits eight for a change.
    @Test fun aQuickLineChangesInAFewSeconds() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.idle(200); w.lib.aheadHas(20.0); w.idle(9_000)
        val at = w.shown
        w.session.actions.setQuality("720"); w.quiet()
        assertEquals("three seconds ahead now", at + 3.0, w.beginsAt, 0.7)
    }

    // ---- what comes in between ----

    @Test fun oneThatCannotBeOpenedIsAskedForInTheFilmsPlace() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet()
        w.idle(2_000)
        w.lib.aheadHas(-1.0); w.idle(200); w.quiet()
        assertEquals(2, w.mpv.asked.size)
        assertFalse(w.mpv.asked.last().here)
        assertEquals("where the film is, not where the other one was to begin", 303.0, w.askedAt, 0.4)
        w.plays(1.0)
        assertEquals("480", w.session.ui.qualityKey)
        assertNull(w.session.osd)
    }

    @Test fun aPausedFilmChangesWhereItStands() {
        val w = playing()
        w.session.actions.togglePause(); w.idle(500)
        w.session.actions.setQuality("480"); w.quiet()
        assertNull("nothing plays on: nothing is opened beside it", w.lib.ahead)
        assertEquals(2, w.mpv.asked.size)
        w.plays(1.0)
        assertTrue(w.pausedNow)
    }

    @Test fun pausedMeanwhileItGoesOverWhenTheFilmGoesOn() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(20.0)
        w.idle(1_000); w.session.actions.togglePause(); w.idle(20_000)
        assertEquals(1, w.mpv.asked.size)
        assertTrue("paused is paused", w.pausedNow)
        w.session.actions.togglePause(); w.idle(9_000)
        assertTrue("${w.mpv.asked}", w.mpv.asked.size == 2 && w.mpv.asked.last().here)
        assertFalse(w.pausedNow)
    }

    @Test fun aSeekMeanwhileTakesTheChoiceAlong() {
        for ((from, to) in listOf("original" to "480", "480" to "original", "480" to "720")) {
            val w = playing(from)
            w.session.actions.setQuality(to); w.quiet(); w.lib.aheadHas(4.0)
            w.session.actions.seekTo(700.0); w.quiet()
            assertNull("the one that began near the old place is let go", w.lib.ahead)
            assertEquals("$from to $to: ${w.mpv.asked}", 2, w.mpv.asked.size)
            assertEquals(700.0, w.askedAt, 0.1)
            assertEquals(to != "original", w.mpv.asked.last().conversion)
            w.plays(1.0)
            assertEquals(to, w.session.ui.qualityKey)
            assertEquals(701.0, w.shown, 0.6)
            assertNull(w.session.osd)
            w.close(); world = null
        }
    }

    @Test fun anotherPickTakesItsPlace() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(4.0); w.idle(500)
        w.session.actions.setQuality("720"); w.quiet()
        assertTrue(w.url, "height=720" in w.url)
        // (mpv has not opened it: what was here of the other one is not this one's.)
        w.idle(1_000)
        assertEquals(1, w.mpv.asked.size)
        w.lib.aheadHas(20.0); w.idle(10_000)
        assertEquals(2, w.mpv.asked.size)
        assertTrue("height=720" in w.lastAsked)
        assertEquals("Changing to 720p…", listOf("Changing to 720p…", w.session.osd).first())
        assertNull(w.session.osd)
    }

    @Test fun backToWhatPlaysIsNoChange() {
        for (q in listOf("original", "480")) {
            val w = playing(q)
            w.session.actions.setQuality("720"); w.quiet(); w.lib.aheadHas(20.0); w.idle(500)
            w.session.actions.setQuality(q); w.quiet(); w.idle(12_000)
            assertNull(w.lib.ahead)
            assertEquals("it plays on: ${w.mpv.asked}", 1, w.mpv.asked.size)
            assertEquals(q, w.session.ui.qualityKey)
            assertNull(w.session.osd)
            w.close(); world = null
        }
    }

    @Test fun aStreamThatIsLostMeanwhileComesBackAsChosen() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(1.0); w.idle(1_000)
        w.mpv.lost(); w.settle(); w.quiet(); w.idle(300); w.quiet()
        assertNull(w.lib.ahead)
        assertTrue("${w.mpv.asked}", "height=480" in w.lastAsked)
        assertEquals(302.0, w.askedAt, 0.6)
        w.plays(1.0)
        assertEquals("480", w.session.ui.qualityKey)
        assertNull(w.session.osd)
    }

    @Test fun theNextEpisodePlaysAsChosen() {
        val w = playing()
        repeat(20) { if (!w.session.ui.hasNext) { w.quiet(); w.idle(500) } }
        w.session.actions.setQuality("480"); w.quiet(); w.idle(500)
        w.session.actions.next(); w.quiet()
        assertNull(w.lib.ahead)
        assertTrue("${w.mpv.asked}", "s2/transcode" in w.lastAsked && "height=480" in w.lastAsked)
        w.plays(1.0)
        assertEquals("480", w.session.ui.qualityKey)
        assertEquals("i2", w.session.itemId)
    }

    // Over a line that carries neither the one nor both: the film stands where the new one begins, and not longer than it must.
    @Test fun aFilmThatRunsOutGoesOnWithTheOtherAsSoonAsItCan() {
        val w = playing()
        w.mpv.ahead = 4.0; w.idle(200)
        w.session.actions.setQuality("480"); w.quiet()
        val begins = w.beginsAt
        assertTrue("no further than the old one lasts: $begins, at ${w.shown}", begins - w.shown <= 3.6)
        while (w.shown < begins) w.idle(100)
        w.mpv.stall(true); w.idle(1_500)
        assertEquals("it is waited for", 1, w.mpv.asked.size)
        w.lib.aheadHas(2.0); w.idle(300)
        assertTrue("${w.mpv.asked}", w.mpv.asked.last().here)
        w.mpv.stall(false); w.idle(2_000)
        assertEquals("480", w.session.ui.qualityKey)
        assertFalse(w.session.ui.buffering)
    }

    @Test fun oneThatRunsOutShortOfItIsNotLeftStanding() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.idle(500)
        w.mpv.stall(true); w.idle(2_500); w.quiet()
        assertNull(w.lib.ahead)
        assertEquals(2, w.mpv.asked.size)
        assertEquals("where it stood", w.shown, w.askedAt, 0.2)
    }

    @Test fun nearTheEndNothingIsOpenedBeside() {
        val w = playing(start = 1424)
        w.session.actions.setQuality("480"); w.quiet()
        assertNull(w.lib.ahead)
        assertEquals(2, w.mpv.asked.size)
    }

    @Test fun theAddressChangesMeanwhile() {
        val w = playing()
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(1.0); w.idle(500)
        kotlinx.coroutines.runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = w.server.url.replace("127.0.0.1", "localhost"))) }
        w.quiet(); w.idle(1_000); w.quiet()
        assertNull(w.lib.ahead)
        assertTrue("${w.mpv.asked}", "height=480" in w.lastAsked && "//localhost:" in w.lastAsked)
    }

    @Test fun aDownloadPlaysOnFromThisDeviceMeanwhile() {
        val w = playing(downloaded = true)
        w.idle(5_000) // (the server is known to be there)
        w.hold("/token")
        w.session.actions.setQuality("480"); w.settle()
        assertNull("no token yet", w.lib.ahead)
        w.idle(1_000)
        assertEquals("it plays on", 1, w.mpv.asked.size)
        w.free("/token"); w.quiet()
        assertTrue(w.url, "height=480" in w.url)
        w.lib.aheadHas(20.0); w.idle(9_000)
        assertTrue("${w.mpv.asked}", w.mpv.asked.last().here)
        w.session.actions.setQuality("original"); w.quiet()
        assertTrue("the file here: ${w.url}", w.url.startsWith("/"))
        w.lib.aheadHas(20.0); w.idle(9_000)
        assertEquals("original", w.session.ui.qualityKey)
        assertTrue(w.lastAsked.startsWith("/"))
    }

    // The app was left and come back to: the picture of the conversion it had is gone, and it
    // is asked for again; what was chosen meanwhile is what is asked for.
    @Test fun leftMeanwhile() {
        val w = playing("480")
        w.session.actions.setQuality("720"); w.quiet(); w.lib.aheadHas(20.0); w.idle(500)
        w.session.reportProgress("stop"); w.session.player.setPaused(true); w.session.hostStopped(); w.session.player.surfaceDestroyed(w.holder); w.idle(5_000)
        assertEquals("nothing goes over with nobody there", 1, w.mpv.asked.size)
        w.session.hostStarted(); w.session.player.surfaceCreated(w.holder); w.quiet(); w.idle(300); w.quiet()
        assertTrue("${w.mpv.asked}", "height=720" in w.lastAsked)
        w.plays(1.0)
        assertEquals("720", w.session.ui.qualityKey)
        assertFalse(w.mpv.black)
    }

    // The line has got slow while there is still something here: the step down is not seen either.
    @Test fun aSlowLineIsLeftForALighterStreamWithoutABreak() {
        val w = playing()
        w.idle(6_000)
        w.mpv.ahead = 6.0
        // (The file takes 33 Mbit/s; what comes in is a tenth of it.)
        w.lib.say("cache-speed", 400_000L)
        // (The server's answers take real time: the clock stands for them, or it is seconds on when they are in.)
        w.idle(21_000) { w.quiet(); if (w.lib.ahead != null && w.lib.ahead!!.held == 0.0) w.lib.aheadHas(20.0) }
        w.idle(9_000)
        assertTrue("${w.mpv.asked}", w.mpv.asked.size == 2 && w.mpv.asked.last().here && w.mpv.asked.last().conversion)
        assertTrue(w.session.ui.qualityKey, w.session.ui.qualityKey != "original")
    }

    // The full subtitles are a file beside the video: mpv drops it with the old stream. From the
    // server again it came a second or more after the picture.
    @Test fun aSubtitleFileIsKeptForTheStreamThatComes() {
        val w = playing(signsOnly = true)
        w.quiet(); w.idle(500)
        assertEquals("the file beside the video is shown", 1000, w.session.player.sidecarIndex(w.session.ui.currentSid))
        w.session.actions.setQuality("480"); w.quiet(); w.lib.aheadHas(20.0); w.idle(9_000); w.quiet()
        assertTrue(w.mpv.asked.last().here)
        val adds = w.lib.calls.filter { it.name == "sub-add" }.map { (it.value as List<*>)[1].toString() }
        assertEquals("$adds", 2, adds.size)
        assertTrue("read from this device: $adds", adds[0].startsWith("http") && java.io.File(adds[1]).readText() == "[Script Info]")
        assertEquals(1000, w.session.player.sidecarIndex(w.session.ui.currentSid))
    }
}
