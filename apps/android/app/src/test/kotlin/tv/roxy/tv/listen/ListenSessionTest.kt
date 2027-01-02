package tv.roxy.tv.listen

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.music.CoverProvider
import tv.roxy.tv.music.MusicButtonReceiver

/** What the lock screen, a headset and a car see of the listening player, and what their buttons do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ListenSessionTest {
    private fun rig(run: ListenPlayerTest.Rig.(ListenSessionPlayer) -> Unit) = runTest {
        val r = ListenPlayerTest.Rig(this)
        r.server.items["e1"] = episode("e1"); r.server.items["b1"] = book()
        val s = ListenSessionPlayer(r.player, Looper.getMainLooper()) { Uri.parse("content://covers/$it") }
        try { r.run(s) } finally { s.release(); r.scope.cancel() }
    }

    @Test fun `nothing open is nothing to control`() = rig { s ->
        assertEquals(Player.STATE_IDLE, s.playbackState); assertFalse(s.playWhenReady); assertEquals(0, s.mediaItemCount)
    }

    @Test fun `an episode is one thing, as long as the whole of it, with its show's name and its picture`() = rig { s ->
        player.play("e1", 20 * MIN); pass(0); s.changed()
        assertTrue(s.playWhenReady); assertEquals(Player.STATE_READY, s.playbackState); assertEquals(1, s.mediaItemCount)
        assertEquals(60 * MIN, s.duration)
        val m = s.mediaMetadata
        assertEquals("Episode e1", m.title); assertEquals("The Show", m.artist); assertEquals(Uri.parse("content://covers/pic1"), m.artworkUri)
        assertEquals(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, m.mediaType)
        player.play("b1", 0); pass(0); s.changed()
        assertEquals("a book of three files is one thing too", 60 * MIN, s.duration); assertEquals("A Writer", s.mediaMetadata.artist)
        assertEquals(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, s.mediaMetadata.mediaType)
    }

    // A press on the wheel threw one out of an hour's episode, if "next" were the next episode.
    @Test fun `next and previous are thirty on and ten back, wherever they are pressed`() = rig { s ->
        player.play("e1", 20 * MIN); pass(0); s.changed()
        for ((press, by) in listOf<Pair<() -> Unit, Long>>(s::seekForward to 30_000, s::seekToNext to 30_000, s::seekBack to -10_000, s::seekToPrevious to -10_000)) {
            val was = player.positionMs; press(); assertEquals(was + by, player.positionMs); s.changed()
        }
        s.seekTo(5 * MIN); assertEquals(5 * MIN, player.positionMs)
        assertEquals("still the same one", "e1", now.item!!.id)
    }

    @Test fun `play, pause and the speed go through the player's own rules`() = rig { s ->
        player.play("e1", 20 * MIN); pass(5 * MIN); s.changed()
        s.pause(); assertFalse(now.playing); s.changed(); assertFalse(s.playWhenReady)
        pass(20 * MIN); s.play(); pass(0); assertTrue(now.playing); assertTrue("a little back after a pause", player.positionMs in 24 * MIN until 25 * MIN)
        s.setPlaybackSpeed(1.5f); pass(0); assertEquals(1.5f, now.speed, 0f)
        s.changed(); s.stop(); assertFalse("put away by the system it is paused, and its place is kept", now.playing); assertEquals("e1", now.item!!.id)
    }

    @Test fun `held back by a call it is not said to play`() = rig { s ->
        player.play("e1", 0); pass(0); engine.told!!.held(true); s.changed()
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, s.playbackSuppressionReason); assertFalse(s.isPlaying)
        engine.told!!.held(false); s.changed(); assertTrue(s.isPlaying)
    }

    @Test fun `its length is not made up while nobody knows it`() = rig { s ->
        server.items["e1"] = episode("e1", lengthMs = 0, chapters = emptyList(), measured = false)
        player.play("e1", 0); pass(0); s.changed()
        assertEquals(C.TIME_UNSET, s.duration)
    }

    // ---- whose a headset's press is, and the pictures

    @Test fun `a headset's Play goes to what sounded last, where there is one to go on with`() {
        assertTrue(MusicButtonReceiver.forListening("listen", true))
        assertFalse("nothing to go on with: the music's", MusicButtonReceiver.forListening("listen", false))
        assertFalse(MusicButtonReceiver.forListening("music", true)); assertFalse(MusicButtonReceiver.forListening(null, null))
    }

    @Test fun `its pictures have addresses of their own, and no other address is one`() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>().packageName
        val uri = ListenCovers.uri(app, "ab12")!!
        assertEquals("ab12", ListenCovers.keyOf(uri, app))
        assertNull("nor is it taken for an album's", CoverProvider.artOf(uri, app))
        assertNull(ListenCovers.keyOf(CoverProvider.uri(app, "ab12"), app)); assertNull(ListenCovers.keyOf(uri, "another.app"))
        assertNull("no way out", ListenCovers.uri(app, "../x"))
        assertNull(ListenCovers.keyOf(Uri.parse("content://$app.covers/listen/..%2Fx"), app))
    }
}
