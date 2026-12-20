package tv.roxy.tv.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What mpv is told about a track's sound, in the order it is told (over the tests' stand-in
 * for libmpv): the fold of surround for a stereo output and the soundbar's level for a
 * decoded AC-3 track (Kodi audit 2026-12-19, audio 2 and 6; the rules are SoundWayTest's).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundCallsTest {
    private val fold = "af=format=channels=stereo,lavfi=[${Sound.LIMITER}]"
    private var made: PlayerOverStandIn? = null
    private fun player(out: SoundOutput) = PlayerOverStandIn(MpvPlayer.Options(sound = out)).also { made = it }

    @After fun tearDown() { made?.let { it.player.destroy(); it.player.settled() } }

    private fun List<String>.inOrder(vararg these: String) {
        val at = these.map { indexOf(it) }
        assertTrue("${these.toList()} in that order in $this", at.all { it >= 0 } && at == at.sorted())
    }

    @Test fun surroundForAStereoOutputIsFoldedBeforeTheFileIsOpened() {
        // A phone's speaker, Bluetooth, a TV's own speakers.
        val p = player(SoundOutput())
        p.lib.nextTracks = listOf(mapOf("id" to 1, "type" to "video", "codec" to "hevc"), mapOf("id" to 1, "type" to "audio", "codec" to "aac", "demux-channel-count" to 6))
        p.player.surfaceCreated(p.holder)
        p.player.play("http://127.0.0.1:9/v1/stream/one?mt=t", audio = Sound.Track("aac", 6))
        p.settle()
        p.lib.told().inOrder("audio-channels=stereo", fold, "loadfile")
        assertEquals("decoded sound goes out as floats", "float", p.lib.calls.first { it.kind == "option" && it.name == "audio-format" }.value)
    }

    @Test fun stereoIsLeftToTheDevice() {
        val p = player(SoundOutput())
        p.player.surfaceCreated(p.holder)
        p.player.play("http://127.0.0.1:9/v1/stream/one?mt=t", audio = Sound.Track("aac", 2))
        p.settle()
        assertEquals(emptyList<Any?>(), p.lib.sets("audio-channels"))
        assertEquals(emptyList<Any?>(), p.lib.sets("af"))
    }

    @Test fun anAc3TrackPlayedFasterOnASoundbarIsDecodedAtItsLevelAndFoldedAndGoesBackClean() {
        val soundbar = SoundOutput(passthrough = listOf("ac3", "dts"), raw = true, key = "test-bar")
        val p = player(soundbar)
        p.lib.nextTracks = listOf(mapOf("id" to 1, "type" to "video", "codec" to "h264"), mapOf("id" to 1, "type" to "audio", "codec" to "ac3", "demux-channel-count" to 6))
        p.player.surfaceCreated(p.holder)
        p.player.play("http://127.0.0.1:9/v1/stream/one?mt=t", audio = Sound.Track("ac3", 6))
        p.settle()
        assertEquals("passed through untouched: nothing of the decoded way is set", emptyList<Any?>(), p.lib.sets("ad-lavc-o") + p.lib.sets("af") + p.lib.sets("audio-channels"))

        p.lib.calls.clear()
        p.player.setSpeed(1.25)
        p.settle()
        // Decoded at the soundbar's level; the fold only once the track is decoded; then sped up.
        p.lib.told().inOrder("ad-lavc-o=target_level=-31", "audio-spdif=dts", "audio-channels=stereo", fold, "speed=1.25")

        p.lib.calls.clear()
        p.player.setSpeed(1.0)
        p.settle()
        // Back at its own speed: the fold is out of the chain before the stream is let through again.
        p.lib.told().inOrder("speed=1.0", "audio-channels=auto-safe", "af=", "ad-lavc-o=", "audio-spdif=ac3,dts")
    }
}
