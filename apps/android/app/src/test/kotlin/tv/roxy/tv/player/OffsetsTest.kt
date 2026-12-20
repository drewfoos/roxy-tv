package tv.roxy.tv.player

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Kodi audit K7: the viewer's own timing offsets, kept on the device. The sound's belongs
 * to the sound output (a soundbar's delay is its own, not a file's) and to the way the
 * track is sent there (a passthrough stream's delay through the device is not counted by
 * the player, decoded sound's is); a subtitle's to the title and the track it was set for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class OffsetsTest {
    private val prefs: SharedPreferences =
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("player-offsets", Context.MODE_PRIVATE)
    private var clock = 1_000L
    private val store = OffsetStore(prefs) { clock }

    @Before fun clean() { prefs.edit().clear().commit() }

    @Test fun theSoundsOffsetIsKeptPerOutputAndPerWayOfSending() {
        val bar = "10:HW-B6"
        val dolby = Offsets.audioKey(bar, SoundWay.Untouched)
        assertEquals("passed through, encoded or its core: one", dolby, Offsets.audioKey(bar, SoundWay.AsDolbyDigital))
        assertEquals(dolby, Offsets.audioKey(bar, SoundWay.Core))
        assertNotEquals("decoded sound is counted otherwise", dolby, Offsets.audioKey(bar, SoundWay.Decoded))
        assertNotEquals("another output", dolby, Offsets.audioKey("2:speaker", SoundWay.Untouched))
        store.setAudio(dolby, -100)
        assertEquals(-100, store.audio(dolby))
        assertEquals(0, store.audio(Offsets.audioKey(bar, SoundWay.Decoded)))
        store.setAudio(dolby, 0)
        assertEquals("0 is no entry", emptySet<String>(), prefs.all.keys)
    }

    @Test fun stepsStayInTheirRange() {
        assertEquals(25, Offsets.stepped(0, Offsets.AUDIO_STEP_MS, Offsets.AUDIO_MAX_MS))
        assertEquals(Offsets.AUDIO_MAX_MS, Offsets.stepped(1_990, 25, Offsets.AUDIO_MAX_MS))
        assertEquals(-Offsets.SUB_MAX_MS, Offsets.stepped(-59_500, -1_000, Offsets.SUB_MAX_MS))
    }

    @Test fun anOffsetIsSaidInMillisecondsOrSeconds() {
        assertEquals("0", Offsets.label(0))
        assertEquals("+25 ms", Offsets.label(25))
        assertEquals("−150 ms", Offsets.label(-150))
        assertEquals("+1.2 s", Offsets.label(1_200))
        assertEquals("−2 s", Offsets.label(-2_000))
    }

    // Kodi (2012): an offset belongs to the subtitle it was set for; another starts at 0.
    @Test fun aSubtitlesOffsetIsKeptForItsTitleAndTrack() {
        val dialogue = Offsets.subtitleKey(null, "eng", "Full Dialogue")
        val file = Offsets.subtitleKey(1000, "eng", "")
        assertNotEquals(dialogue, file)
        assertEquals("a track of the file by language and title, whatever the case", dialogue, Offsets.subtitleKey(null, "ENG", "Full Dialogue"))
        store.setSubtitle("ep1", dialogue, 1_500)
        assertEquals(1_500, store.subtitle("ep1", dialogue))
        assertEquals("another track of the title", 0, store.subtitle("ep1", file))
        assertEquals("another title", 0, store.subtitle("ep2", dialogue))
        store.setSubtitle("ep1", file, -300)
        assertEquals("the title's offset is now the other track's", -300, store.subtitle("ep1", file))
        assertEquals(0, store.subtitle("ep1", dialogue))
        store.setSubtitle("ep1", file, 0)
        assertEquals(0, store.subtitle("ep1", file))
    }

    @Test fun onlyTheNewestTitlesAreKept() {
        for (i in 1..Offsets.SUB_KEPT + 5) { clock++; store.setSubtitle("ep$i", "track:eng|", 100) }
        assertEquals(Offsets.SUB_KEPT, prefs.all.keys.count { it.startsWith("sub|") })
        assertEquals("the oldest went", 0, store.subtitle("ep1", "track:eng|"))
        assertEquals(100, store.subtitle("ep${Offsets.SUB_KEPT + 5}", "track:eng|"))
    }

    // Wiring that needs mpv (checked in the source): `audio-delay` before mpv starts and
    // whenever the way or the output changes; another output of the same kind (headphones
    // for the speaker) moves the offset without opening the file again; the subtitle's
    // offset follows the title and track with the controls.
    @Test fun theOffsetsReachMpv() {
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        assertTrue("before mpv starts", mpv.indexOf("opt(\"audio-delay\"") in 0 until mpv.indexOf("mpv.init()"))
        val setSound = mpv.substring(mpv.indexOf("private fun setSound(")).substringBefore("\n    }\n")
        assertTrue("a new way", "followAudioDelay()" in setSound)
        val changed = mpv.substring(mpv.indexOf("fun soundOutputChanged(")).substringBefore("\n    }\n")
        assertTrue("another output of the same kind: its offset, no reopen",
            changed.indexOf("if (now.device != output.device) { output = output.copy(device = now.device); followAudioDelay() }") in 0 until changed.indexOf("if (now == output) return false"))
        assertTrue("mpv's own property: the viewer's offset with what the display's queue holds the sound back", "mpv.setPropertyDouble(\"audio-delay\", (audioDelaySet + syncDelayMs) / 1000.0)" in mpv)
        assertTrue("applyAudioDelay()" in mpv.substring(mpv.indexOf("private fun followAudioDelay()")).substringBefore("\n    }\n"))
        assertTrue("mpv.setPropertyDouble(\"sub-delay\", ms / 1000.0)" in mpv)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val refresh = session.substring(session.indexOf("fun refreshUi(")).substringBefore("\n    }\n")
        assertTrue("with the controls", "followSubtitleOffset()" in refresh)
        assertTrue("the output is the sound's whatever it takes", "device = deviceKey(to ?: hdmi)" in File("src/main/kotlin/tv/roxy/tv/player/AudioPassthrough.kt").readText())
    }
}
