package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Compat
import tv.roxy.tv.data.Session
import java.time.Duration

/**
 * A video that is opened has the sound, whatever the music was still waiting for (player
 * audit 2026-12-26). On the phone a song that starts closes the video, so music that
 * started by itself a while later ended what was being watched: a song pressed a moment
 * before the episode, with the player's service still starting; and, for nine minutes, the
 * music that had lost the server and goes on when it is back (a download started meanwhile
 * was closed as the Wi-Fi returned). On the TV the episode stopped and music played under it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GivesWayTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val songs = (1..3).map { MusicTrack(id = "t$it", title = "Song $it", durationMs = 100_000, art = "c$it") }
    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }

    @Test fun aSongPressedAMomentBeforeTheVideoDoesNotStartOverIt() {
        val exo = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, exo).setId("gives-way").build()
        try {
            val music = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, session = { session.token }, disk = { it.run() })
            music.play(songs, 0) // the service is only starting: nothing plays yet
            music.giveWay()
            idle()
            assertEquals("the song is in the player", "t1", exo.currentMediaItem?.mediaId)
            assertFalse("and waits for Play", exo.playWhenReady)
            music.toggle()
            idle()
            assertTrue("which starts it", exo.playWhenReady)
        } finally {
            session.release(); exo.release()
        }
    }

    /** What songs asked for on a slow line go by when they come: whether something else was started since (MusicMenus.Start). */
    @Test fun whatIsStartedIsCountedAndNothingElseIs() {
        val exo = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, exo).setId("starts").build()
        try {
            val music = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, session = { session.token }, disk = { it.run() })
            music.play(songs, 0); idle()
            assertEquals(1, music.starts)
            music.next(); music.toggle(); music.jump(0); music.playLast(listOf(songs[0].copy(id = "t9"))); music.shuffle(true); music.giveWay(); idle()
            assertEquals("the same music goes on", 1, music.starts)
            music.playShuffled(songs); idle()
            music.adopt(songs, 1, null) // a car's screen
            assertEquals(3, music.starts)
        } finally {
            session.release(); exo.release()
        }
    }

    @Test fun aVideoOpenedWithNoMusicStartsNoPlayer() {
        var asked = 0
        val music = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, session = { asked++; error("the music's service was started for a video") }, disk = { it.run() })
        music.giveWay()
        idle()
        assertEquals(0, asked)
    }

    /** The service itself: a song whose server goes away, comes back, and is [meanwhile] in between. */
    private fun serverGoesAndComes(whileAsked: Boolean = false, meanwhile: (MusicPlayer, Player) -> Unit) {
        var there = false
        val server = RecordingServer { s ->
            if (!there) { if (whileAsked && s.path == "/v1/system/info") Thread.sleep(700); 502 to "{}" }
            else if (s.path == "/v1/system/info") 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${Compat.CLIENT_LEVEL},"minClient":1}}"""
            else 200 to "{}"
        }
        val app = ApplicationProvider.getApplicationContext<RoxyApp>()
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", userName = "viewer", profileId = "p", lastProfileId = "p", serverId = "srv")) }
        // (The app's own handle on the service is left out: Robolectric binds a service to nothing.)
        shadowOf(app).apply { declareActionUnbindable(MediaLibraryService.SERVICE_INTERFACE); declareActionUnbindable(androidx.media3.session.MediaSessionService.SERVICE_INTERFACE); declareActionUnbindable("android.media.browse.MediaBrowserService") }
        val service = Robolectric.buildService(MusicService::class.java).create()
        try {
            val session = MusicService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(service.get()) as MediaLibraryService.MediaLibrarySession
            val player = session.player
            fun until(ms: Long, done: () -> Boolean): Boolean {
                var gone = 0L
                while (gone < ms && !done()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(2); gone += 100 }
                return done()
            }
            player.setMediaItems(songs.map { songItem(it, server.url, null) })
            player.prepare(); player.play()
            if (whileAsked) {
                // (By its own error, or stopped because nothing of the song came for a while: it stands idle either way.)
                assertTrue("the player gave up on the song", until(120_000) { player.playbackState == Player.STATE_IDLE })
                assertTrue("and the server is only being asked", player.playWhenReady)
                meanwhile(app.musicPlayer, player)
            }
            assertTrue("the song's server is away: it waits, paused", until(120_000) { player.playbackState == Player.STATE_IDLE && !player.playWhenReady })
            until(3_000) { false }
            if (!whileAsked) meanwhile(app.musicPlayer, player)
            there = true
            until(40_000) { player.playWhenReady }
            playsOn = player.playWhenReady
        } finally {
            service.destroy()
            runBlocking { app.prefs.clearSession() }
            server.close()
        }
    }
    private var playsOn = false

    @Test fun theMusicGoesOnWhenTheServerIsBack() {
        serverGoesAndComes { _, _ -> }
        assertTrue(playsOn)
    }

    @Test fun butNotOverAVideoOpenedMeanwhile() {
        serverGoesAndComes { music, _ -> music.giveWay() }
        assertFalse(playsOn)
    }

    /** On a slow line the answer "nobody there" takes seconds: a video opened in them, or Pause pressed, was forgotten when it came. */
    @Test fun norOverOneOpenedWhileTheServerWasStillBeingAsked() {
        serverGoesAndComes(whileAsked = true) { music, player -> music.giveWay(); player.pause() }
        assertFalse(playsOn)
    }
}
