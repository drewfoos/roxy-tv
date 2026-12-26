package tv.roxy.tv.player

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/**
 * A resume on the TV starts at the keyframe at or before its place (six-area audit N6): the
 * TV's decoder decoded and dropped every frame from that keyframe to the place first, 1.0-1.1 s
 * of a 1.4-1.5 s start at a place 7 s past its keyframe (measured 2026-12-20). Only the item's
 * own first open: a reconnect or a reload goes on exactly where the picture is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ResumeAtKeyframeTest {
    /** What mpv's `hr-seek` was set to around the last loadfile: before it, and the last after it. */
    private fun hrSeek(r: PlayerOverStandIn): Pair<String?, String?> {
        val told = r.lib.told()
        val load = told.lastIndexOf("loadfile")
        val before = told.subList(0, load).lastOrNull { it.startsWith("hr-seek=") }?.removePrefix("hr-seek=")
        val after = told.subList(load, told.size).lastOrNull { it.startsWith("hr-seek=") }?.removePrefix("hr-seek=")
        return before to after
    }

    private fun open(tv: Boolean, resume: Boolean): PlayerOverStandIn {
        val r = PlayerOverStandIn(MpvPlayer.Options(tv = tv))
        r.player.surfaceCreated(r.holder)
        r.player.play("http://127.0.0.1:9/v1/stream/one?mt=t", 300, resume = resume)
        r.settle()
        return r
    }

    @Test fun aResumeOnTheTvStartsAtTheKeyframeThenSeeksExactly() {
        val r = open(tv = true, resume = true)
        assertEquals("no" to "default", hrSeek(r))
        assertTrue(r.player.startedAtKeyframe)
        // No second seek to the exact place when the file opens a little before it.
        assertFalse(r.lib.calls.any { it.kind == "command" && it.name == "seek" })
        r.player.destroy(); r.settle()
    }

    @Test fun aReloadGoesOnExactly() {
        val r = open(tv = true, resume = false)
        assertEquals("default", hrSeek(r).first)
        assertFalse(r.player.startedAtKeyframe)
        r.player.destroy(); r.settle()
    }

    @Test fun aPhoneResumesExactly() {
        val r = open(tv = false, resume = true)
        assertEquals("default", hrSeek(r).first)
        r.player.destroy(); r.settle()
    }

    /**
     * A soundbar takes the track as it is, and the file's keyframe lies [keyframe] seconds
     * before the saved place: what the player reports of the sound that never started, while
     * all of it plays.
     */
    private fun soundThatNeverStarted(keyframe: Double): List<Double> {
        val failed = mutableListOf<Double>()
        val r = PlayerOverStandIn(MpvPlayer.Options(tv = true, sound = SoundOutput(passthrough = listOf("ac3"), key = "soundbar")))
        r.lib.nextTracks = listOf(
            mapOf("id" to 1, "type" to "video", "codec" to "h264"),
            mapOf("id" to 1, "type" to "audio", "codec" to "ac3", "lang" to "jpn", "demux-channel-count" to 6, "demux-samplerate" to 48000),
        )
        val mpv = SlowMpv(r.lib)
        mpv.keyframe = keyframe
        r.player.listener = object : MpvPlayer.Listener {
            override fun onPassthroughFailed(atSec: Double): Boolean { failed += atSec; return true }
        }
        r.player.surfaceCreated(r.holder)
        r.player.play("http://127.0.0.1:9/v1/stream/one?mt=t", 300, resume = true)
        r.settle()
        mpv.opened(); r.settle()
        mpv.picture(); r.settle()
        assertEquals("it begins at the keyframe", 300.0 - keyframe, mpv.place!!, 0.01)
        repeat(120) { mpv.plays(0.1); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); r.settle() }
        r.player.destroy(); r.settle()
        return failed
    }

    /**
     * An encoder's keyframes are up to 10 s apart. The watch over the soundbar's sound looked
     * for the clock past the place asked for: begun more than 5 s before it, the sound that
     * was playing was taken for one that never started, the file was opened again and its
     * surround was decoded to stereo from then on.
     */
    @Test fun aSoundbarsSoundThatPlaysFromTheKeyframeHasStarted() {
        assertEquals("the keyframe 2 s before", emptyList<Double>(), soundThatNeverStarted(2.0))
        assertEquals("the keyframe 8 s before", emptyList<Double>(), soundThatNeverStarted(8.0))
    }

    @Test fun theRules() {
        assertTrue(resumeAtKeyframe(tv = true, bench = null))
        assertFalse(resumeAtKeyframe(tv = false, bench = null))
        assertTrue("the bench switch", resumeAtKeyframe(tv = false, bench = "keyframe"))
        assertFalse(resumeAtKeyframe(tv = true, bench = "exact"))
        // The place shown is the file's own from the keyframe on, not the saved place for seconds.
        assertTrue(startReached(want = 60.0, at = 52.93, atKeyframe = true))
        assertFalse("exactly started: not yet", startReached(want = 60.0, at = 52.93, atKeyframe = false))
        assertTrue(startReached(want = 60.0, at = 58.0, atKeyframe = false))
        assertFalse("a GOP's length at most", startReached(want = 60.0, at = 30.0, atKeyframe = true))
    }
}
