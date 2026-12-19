package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import tv.roxy.tv.api.MusicTrack

/**
 * Kodi #31350's question, asked of the music: what the app does with the player's session
 * once the service released it (MusicService.onDestroy: player.release(), then the
 * session's release()). Here the "service" is a session of the test's own, released as
 * onDestroy releases it, and a second one stands for the session of the service's next
 * start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionEndedTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val songs = (1..4).map { MusicTrack(id = "t$it", title = "Song $it", durationMs = 100_000, art = "c$it") }

    private val exo1 = ExoPlayer.Builder(context).build()
    private val first = MediaSession.Builder(context, exo1).setId("first-start").build()
    private var exo2: ExoPlayer? = null
    private var second: MediaSession? = null

    /** The session the app is pointed at: the service's, as it is now. */
    private var current: MediaSession = first

    @Before fun log() { ShadowLog.stream = System.out }

    @After fun release() {
        second?.release(); exo2?.release()
        first.release(); exo1.release()
    }

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }

    private fun player() = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, session = { current.token }, disk = { it.run() })

    /** What MusicService.onDestroy does to its session, in its order. */
    private fun endTheService() {
        exo1.release()
        first.release()
        idle()
    }

    /** The service started again (a press in the app binds it anew): a new player, a new session. */
    private fun startTheServiceAgain() {
        val exo = ExoPlayer.Builder(context).build()
        exo2 = exo
        second = MediaSession.Builder(context, exo).setId("second-start").build().also { current = it }
    }

    /** The control: while the session lives, a press reaches its player (the rig works). */
    @Test fun aSongPressedWhileTheSessionLivesReachesItsPlayer() {
        val p = player()
        p.play(songs, 0)
        idle()
        p.play(songs.take(3), 1)
        idle()
        assertEquals(3, exo1.mediaItemCount)
        assertEquals("t2", exo1.currentMediaItem?.mediaId)
    }

    @Test fun aSongPressedAfterTheSessionEndedReachesThePlayerOfTheNextOne() {
        val p = player()
        p.play(songs, 0)
        idle()
        assertEquals("the first session's player has the queue", 4, exo1.mediaItemCount)

        endTheService()
        startTheServiceAgain()

        p.play(songs, 2)
        idle()
        assertEquals("the song pressed reaches a player", 4, exo2!!.mediaItemCount)
    }

    @Test fun theQueueIsShownPausedOnItsSongAndPlayHandsItToTheNextSession() {
        val files = QueueFiles(folder.root)
        val p = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files, profile = { "p-1" }, session = { current.token }, disk = { it.run() })
        p.play(songs, 0)
        idle()
        // (Robolectric's player cannot load a song, so a place within one cannot be set: the song is what is asked here.)
        p.jump(1)
        p.pause()
        idle()
        p.keepPlace()

        endTheService()
        assertEquals("the bar is paused, not playing or loading a song no player has", false, p.now.value.playing || p.now.value.loading)
        assertEquals("on the song it stood on", "t2", p.now.value.track?.id)

        startTheServiceAgain()
        p.toggle()
        idle()
        val exo = exo2!!
        assertEquals("the next session is handed the queue", listOf("t1", "t2", "t3", "t4"), (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId })
        assertEquals("at the song", 1, exo.currentMediaItemIndex)
        assertEquals("and Play plays it", true, exo.playWhenReady)
    }

    @Test fun theBarDoesNotSpinForeverOverASessionThatEnded() {
        val p = player()
        p.play(songs, 0)
        idle()
        p.pause()
        idle()
        endTheService()
        startTheServiceAgain()

        p.play(songs, 1)
        idle()
        // Robolectric's player never loads the http song, so a player that took it says "loading" too; what is asked
        // here is only that the app's word comes from a player, not from a handle on a session that is gone.
        assertEquals("the pages are told by a player that has the song", exo2!!.mediaItemCount > 0, p.now.value.loading)
        assertEquals("song 2 is the song", "t2", p.now.value.track?.id)
    }
}
