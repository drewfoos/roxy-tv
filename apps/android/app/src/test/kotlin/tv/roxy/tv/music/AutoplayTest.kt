package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
 * YouTube Music's autoplay, as the owner asked (2026-12-16): when the queue's last song plays and
 * nothing follows it, songs like it go on at the queue's end. The app's player over a session of
 * the test's own, the server's radio a stand-in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoplayTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun song(n: Int) = MusicTrack(id = "t$n", title = "Song $n", durationMs = 100_000, art = "c$n")
    private val songs = (1..4).map(::song)
    private val exo = ExoPlayer.Builder(context).build()
    private val session = MediaSession.Builder(context, exo).setId("autoplay").build()
    private var on = true
    private val asked = ArrayList<String>()
    private var answer: suspend (String) -> List<MusicTrack> = { listOf(song(2), song(5), song(6)) }

    @After fun release() {
        session.release()
        exo.release()
    }

    private fun player(): MusicPlayer {
        QueueFiles(folder.root).save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 0, null)
        QueueFiles(folder.root).savePlace("p-1", QueuePlace(1, 0))
        return MusicPlayer(
            context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = QueueFiles(folder.root), profile = { "p-1" },
            songsByIds = { ids -> songs.filter { it.id in ids } }, session = { session.token }, disk = { it.run() },
            autoplay = { on }, radio = { id -> asked += id; answer(id) }, scope = CoroutineScope(Dispatchers.Main.immediate),
        ).apply { restore(); attach() }
    }

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
    private fun inQueue(p: MusicPlayer) = p.queue.value.entries.map { it.track.id }
    private fun inPlayer() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }

    @Test fun whenTheLastSongPlaysSongsLikeItGoOnAtTheQueuesEnd() {
        val p = player()
        idle()
        assertEquals("not before the last song", emptyList<String>(), asked)
        p.jump(3)
        idle()
        assertEquals("asked once, for the last song", listOf("t4"), asked)
        assertEquals("those not in the queue already", listOf("t1", "t2", "t3", "t4", "t5", "t6"), inQueue(p))
        assertEquals("and the player has them", inQueue(p), inPlayer())
    }

    @Test fun nothingWhenTheQueueRepeats() {
        val p = player()
        idle()
        p.cycleRepeat() // all
        p.jump(3)
        idle()
        assertEquals(emptyList<String>(), asked)
        assertEquals(4, inQueue(p).size)
    }

    @Test fun nothingWhenAutoplayIsOff() {
        on = false
        val p = player()
        idle()
        p.jump(3)
        idle()
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun askedOnceForALastSongEvenWhenNothingNewCame() {
        answer = { songs } // all in the queue already
        val p = player()
        idle()
        p.jump(3)
        idle()
        p.seekTo(10_000)
        p.toggle()
        idle()
        assertEquals(listOf("t4"), asked)
        assertEquals(4, inQueue(p).size)
    }

    @Test fun nothingIsPutWhenTheQueueChangedWhileItWasAsked() {
        val gate = CompletableDeferred<List<MusicTrack>>()
        answer = { gate.await() }
        val p = player()
        idle()
        p.jump(3)
        idle()
        p.playLast(listOf(song(9)))
        idle()
        gate.complete(listOf(song(5)))
        idle()
        assertEquals("what was added meanwhile stands; nothing of the radio", listOf("t1", "t2", "t3", "t4", "t9"), inQueue(p))
    }

    @Test fun aServerThatDidNotAnswerIsAskedAgainAfterAWhile() {
        var tries = 0
        answer = { tries++; if (tries == 1) throw java.io.IOException("away") else listOf(song(5)) }
        val p = player()
        idle()
        p.jump(3)
        idle()
        p.toggle() // the player's next words: not asked at each
        idle()
        p.toggle()
        idle()
        assertEquals("not asked again at once", listOf("t4"), asked)
        assertEquals(4, inQueue(p).size)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(31_000))
        p.toggle() // a word from the player (its play/pause)
        idle()
        assertEquals(listOf("t4", "t4"), asked)
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), inQueue(p))
    }
}
