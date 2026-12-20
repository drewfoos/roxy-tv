package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import java.time.Duration

/**
 * The queue kept from earlier and the system's "resume" (six-area audit M2). After a boot
 * Android's own media controls ask the music's session which song WOULD resume, to draw
 * their card, with no wish to play it (Media3's onPlaybackResumption with isForPlayback
 * false). Answered as if it were played, the app took the queue for the player's: the bar
 * read 0:00 and Play started the song from its start. And the player's service, started
 * for that or for a car looking at the library, prepared the kept song at once: fetched
 * from the server with nobody listening. The player here is a session of the test's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResumptionTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val songs = (1..4).map { MusicTrack(id = "t$it", title = "Song $it", durationMs = 200_000, art = "c$it") }
    private val exo = ExoPlayer.Builder(context).build()
    private val session = MediaSession.Builder(context, exo).setId("resumption").build()

    @After fun release() {
        session.release()
        exo.release()
    }

    /** Profile p-1's kept queue: four songs, on the second, a minute into it. */
    private fun player(): MusicPlayer {
        QueueFiles(folder.root).save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 0, null)
        QueueFiles(folder.root).savePlace("p-1", QueuePlace(1, 60_000))
        return MusicPlayer(context, baseUrl = { "http://127.0.0.1:9" }, music = { error("not asked") }, kept = QueueFiles(folder.root), profile = { "p-1" }, songsByIds = { ids -> songs.filter { it.id in ids } }, session = { session.token }, disk = { it.run() })
    }

    private fun idle(ms: Long = 0) {
        repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
        if (ms > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun theSystemAskingWhatWouldResumeChangesNothing() {
        val p = player().apply { restore() }
        val card = MusicService.resumption(p, forPlayback = false)!!
        assertEquals("the card is the song the queue stands on, where it stands", listOf("t2"), card.mediaItems.map { it.mediaId })
        assertEquals(60_000L, card.startPositionMs)
        assertEquals("the page still stands where the queue was left", 60_000L, p.positionMs)
        p.attach()
        idle(3_000)
        assertEquals("the player was handed the queue", listOf("t1", "t2", "t3", "t4"), (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId })
        assertEquals(1, exo.currentMediaItemIndex)
        assertEquals("a minute into the song, not its start", 60_000L, exo.currentPosition)
        assertEquals(60_000L, p.positionMs)
        p.toggle()
        idle()
        assertEquals("Play goes on from where it was left", 60_000L, exo.currentPosition)
        assertEquals(1, exo.currentMediaItemIndex)
    }

    @Test fun askedToPlayTheKeptQueueIsHandedOut() {
        val p = player().apply { restore() }
        val all = MusicService.resumption(p, forPlayback = true)!!
        assertEquals(listOf("t1", "t2", "t3", "t4"), all.mediaItems.map { it.mediaId })
        assertEquals(1, all.startIndex)
        assertEquals(60_000L, all.startPositionMs)
    }

    @Test fun theKeptQueueHandedToThePlayerIsNotFetchedUntilPlay() {
        val p = player().apply { restore() }
        p.attach()
        idle(3_000)
        assertEquals("handed over", 4, exo.mediaItemCount)
        assertEquals("not prepared: nothing is asked of the server until Play", Player.STATE_IDLE, exo.playbackState)
        assertEquals(60_000L, exo.currentPosition)
        p.toggle()
        idle()
        assertEquals("Play prepares it, where it stood", Player.STATE_BUFFERING, exo.playbackState)
        assertEquals(60_000L, exo.currentPosition)
    }

    @Test fun nothingKeptNothingToResume() {
        val p = MusicPlayer(context, baseUrl = { "http://127.0.0.1:9" }, music = { error("not asked") }, kept = QueueFiles(folder.root), profile = { "p-1" }, session = { session.token }, disk = { it.run() })
        assertEquals(null, MusicService.resumption(p, forPlayback = false))
        assertEquals(null, MusicService.resumption(p, forPlayback = true))
    }
}
