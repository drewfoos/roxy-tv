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

    @Test fun aServerThatDidNotAnswerIsAskedAgainAfterAWhileByItself() {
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
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(31_000)) // and no word from the player
        idle()
        assertEquals(listOf("t4", "t4"), asked)
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), inQueue(p))
    }

    /** The radio answers when the test says, after [meanwhile]. */
    private fun answeredAfter(meanwhile: (MusicPlayer) -> Unit): MusicPlayer {
        val gate = CompletableDeferred<List<MusicTrack>>()
        answer = { gate.await() }
        val p = player()
        idle()
        p.jump(3)
        idle()
        assertEquals(listOf("t4"), asked)
        meanwhile(p)
        idle()
        gate.complete(listOf(song(5), song(6)))
        idle()
        return p
    }

    @Test fun autoplayTurnedOffWhileItAskedPutsNothing() {
        val p = answeredAfter { on = false }
        assertEquals(listOf("t1", "t2", "t3", "t4"), inQueue(p))
    }

    @Test fun repeatTurnedOnWhileItAskedPutsNothing() {
        val p = answeredAfter { it.cycleRepeat() }
        assertEquals(listOf("t1", "t2", "t3", "t4"), inQueue(p))
    }

    @Test fun aQueueChangedBeforeItsLastSongWhileItAskedGetsNothing() {
        val p = answeredAfter { it.move(0, 1) }
        assertEquals("the order made by hand, nothing of the radio", listOf("t2", "t1", "t3", "t4"), inQueue(p))
        val q = answeredAfterAgain { it.removeAt(0) }
        assertEquals(listOf("t2", "t3", "t4"), inQueue(q))
    }

    private fun answeredAfterAgain(meanwhile: (MusicPlayer) -> Unit): MusicPlayer {
        asked.clear()
        session.player.clearMediaItems()
        return answeredAfter(meanwhile)
    }

    @Test fun notAskedWhileTheLastSongIsPaused() {
        val p = player()
        idle()
        exo.playWhenReady = false
        exo.seekTo(3, 0L) // the last song, paused (as a car or the lock screen may leave it)
        idle()
        assertEquals("at the last song", 3, p.queue.value.index)
        assertEquals("paused: not asked", emptyList<String>(), asked)
        p.toggle()
        idle()
        assertEquals("played: asked", listOf("t4"), asked)
    }

    @Test fun aQueueAutoplayWouldGrowPastItsBoundLosesItsOldestPlayedSongs() {
        val many = (1..300).map(::song)
        QueueFiles(folder.root).save("p-1", PlayQueue.start(many, 1), Repeat.Off, 0, null)
        QueueFiles(folder.root).savePlace("p-1", QueuePlace(1, 0))
        answer = { listOf(song(301), song(302)) }
        val p = MusicPlayer(
            context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = QueueFiles(folder.root), profile = { "p-1" },
            songsByIds = { ids -> many.filter { it.id in ids } }, session = { session.token }, disk = { it.run() },
            autoplay = { on }, radio = { id -> asked += id; answer(id) }, scope = CoroutineScope(Dispatchers.Main.immediate),
        ).apply { restore(); attach() }
        idle()
        p.jump(299)
        idle()
        assertEquals(listOf("t300"), asked)
        val ids = inQueue(p)
        assertEquals("held to 300 songs", 300, ids.size)
        assertEquals("the two oldest played made room", "t3", ids.first())
        assertEquals(listOf("t299", "t300", "t301", "t302"), ids.takeLast(4))
        assertEquals("the song that plays is still the one that plays", "t300", p.queue.value.current?.track?.id)
        assertEquals(ids, inPlayer())
    }
}
