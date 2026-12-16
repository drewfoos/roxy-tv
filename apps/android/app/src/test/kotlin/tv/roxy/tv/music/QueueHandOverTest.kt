package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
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

/**
 * The queue put back when the app opens is handed to the player when the player is first
 * reached, as it stands by then. Found on the phone after an update: a song moved before
 * that was moved again in the player, and from then on the page named one song while
 * another played. The player here is a session of the test's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueHandOverTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val songs = (1..4).map { MusicTrack(id = "t$it", title = "Song $it", durationMs = 100_000, art = "c$it") }
    private val exo = ExoPlayer.Builder(context).build()
    private val session = MediaSession.Builder(context, exo).setId("queue-hand-over").build()

    @After fun release() {
        session.release()
        exo.release()
    }

    /** The app's player over this test's session, with profile p-1's queue of the four songs kept, on the second. */
    private fun player(): MusicPlayer {
        QueueFiles(folder.root).save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 0, null)
        QueueFiles(folder.root).savePlace("p-1", QueuePlace(1, 0))
        return MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = QueueFiles(folder.root), profile = { "p-1" }, songsByIds = { ids -> songs.filter { it.id in ids } }, session = { session.token }, disk = { it.run() })
    }

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }

    private fun inPlayer() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }
    private fun inQueue(p: MusicPlayer) = p.queue.value.entries.map { it.track.id }

    @Test fun aSongMovedBeforeThePlayerHasTheQueueIsMovedOnce() {
        val p = player().apply { restore() }
        p.move(3, 0)
        p.attach()
        idle()
        assertEquals(listOf("t4", "t1", "t2", "t3"), inQueue(p))
        assertEquals("the player has the queue's order, the move made once", inQueue(p), inPlayer())
    }

    @Test fun songsAddedOrTakenOutBeforeThePlayerHasTheQueueAreSoOnce() {
        val p = player().apply { restore() }
        p.playNext(listOf(MusicTrack(id = "t9", title = "Song 9", art = "c9")))
        p.removeAt(3)
        p.attach()
        idle()
        assertEquals(listOf("t1", "t2", "t9", "t4"), inQueue(p))
        assertEquals(inQueue(p), inPlayer())
    }

    @Test fun afterTheHandOverEveryChangeIsMadeOnThePlayer() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        assertEquals(inQueue(p), inPlayer())
        p.move(3, 0)
        p.playNext(listOf(MusicTrack(id = "t9", title = "Song 9", art = "c9")))
        p.removeAt(4)
        idle()
        assertEquals(listOf("t4", "t1", "t2", "t9"), inQueue(p))
        assertEquals(inQueue(p), inPlayer())
    }

    @Test fun aPlayerThatHasOtherSongsIsHandedTheQueue() {
        exo.setMediaItems(listOf(songItem(songs[2], "http://roxy", null), songItem(songs[0], "http://roxy", null)))
        val p = player().apply { restore() }
        p.attach()
        idle()
        assertEquals(listOf("t1", "t2", "t3", "t4"), inPlayer())
    }

    // The queue is written down at every change of it, whole, and waited for on the storage: on the main thread that
    // was a stall at every song moved, added or taken out. It is written on a thread of its own, in the order asked,
    // and a reading of it waits for what was asked before.
    @Test fun theKeptQueueIsWrittenOffTheCallersThreadInTheOrderAsked() {
        val threads = java.util.Collections.synchronizedList(ArrayList<String>())
        val files = QueueFiles(folder.root) { file, text, sync -> threads += Thread.currentThread().name; writeWhole(file, text, sync) }
        files.save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 0, null)
        threads.clear()
        val p = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files, profile = { "p-1" }, songsByIds = { ids -> songs.filter { it.id in ids } }, session = { session.token })
        p.restore()
        p.move(3, 0)
        p.move(3, 1)
        p.putAway() // reads the queue kept: after the two writings, whatever thread they were on
        assertEquals("the second move's order is what was read back", listOf("t4", "t3", "t1", "t2"), p.let { it.bringBack(); inQueue(it) })
        idle()
        Thread.sleep(200)
        assertEquals("written, and never on the caller's thread", true, threads.isNotEmpty() && threads.none { it == Thread.currentThread().name })
    }
}
