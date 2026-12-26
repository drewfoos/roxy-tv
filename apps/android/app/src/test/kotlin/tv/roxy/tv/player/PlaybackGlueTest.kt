package tv.roxy.tv.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A call, another app's sound and the headphones: what they do to a video, and what is left of them after. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackGlueTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(AudioManager::class.java)
    private var playing = true
    private var shown = true
    private val did = mutableListOf<String>()
    private val glue: PlaybackGlue = PlaybackGlue(context, object : PlaybackGlue.Controls {
        override fun play() { did += "play"; playing = true; update() }
        override fun pause() { did += "pause"; playing = false; update() }
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun next() {}
        override fun stop() {}
        override fun duck(on: Boolean) { did += if (on) "down" else "up" }
        override fun isPlaying() = playing
        override fun onScreen() = shown
    })

    init { update(); did.clear() }
    @After fun tearDown() = glue.release()

    private fun update(): Unit = glue.update("Episode", "", 1440.0, 300.0, playing, false, 1.0, false)
    private fun focus(change: Int) { shadowOf(audio).lastAudioFocusRequest.listener.onAudioFocusChange(change); shadowOf(Looper.getMainLooper()).idle() }
    private fun headphonesOut() { context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); shadowOf(Looper.getMainLooper()).idle() }
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun afterACallTheVideoGoesOn() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(false, playing)
        idle(60_000)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(true, playing)
    }

    // The call is over with the phone in a pocket or another app in front: the episode's sound
    // began there, with no picture.
    @Test fun afterACallNothingPlaysWithTheAppOffScreen() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        shown = false
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(false, playing)
        idle(60_000)
        shown = true; glue.cameBack()
        assertEquals("minutes later it is a paused video", false, playing)
    }

    // A call that takes the whole screen gives the sound back a moment before the app is back under it.
    @Test fun aCallThatEndsAsTheAppComesBackIsFollowedByTheVideo() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        shown = false
        focus(AudioManager.AUDIOFOCUS_GAIN)
        idle(1_000)
        shown = true; glue.cameBack()
        assertEquals(true, playing)
    }

    // Taken out during the call, the headphones no longer paused anything: it went on aloud after it.
    @Test fun headphonesOutDuringACallHolds() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        headphonesOut()
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(false, playing)
    }

    @Test fun whatTheViewerDidDuringACallHolds() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        playing = true; update()
        playing = false; update()
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals("played and paused again by hand", false, playing)
    }

    // Turned down for a spoken direction, then paused for good by another app: asked for again
    // by Play, the focus comes with no word of a gain, and the video stayed quiet.
    @Test fun playedAgainAfterAnotherAppItIsAsLoudAsBefore() {
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        focus(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf("down", "pause"), did)
        playing = true; update()
        assertEquals("up", did.last())
    }
}
