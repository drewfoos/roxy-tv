package tv.roxy.tv.music

import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack

/**
 * What the audit of the queue found (~/ops/roxy-audits/2026-12-16-music-queue/STATUS.md),
 * each seen failing before its fix: the app's player over a session of the test's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueAuditTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val songs = (1..4).map { MusicTrack(id = "t$it", title = "Song $it", durationMs = 100_000, art = "c$it") }
    private val exo = ExoPlayer.Builder(context).build()
    private val session = MediaSession.Builder(context, exo).setId("queue-audit").build()
    private var profile: String? = "p-1"

    @After fun release() {
        session.release()
        exo.release()
    }

    private fun files() = QueueFiles(folder.root)

    /** The app's player over this test's session; [keptQueue]: profile p-1 left the four songs, on the second. */
    private fun player(keptQueue: Boolean = true): MusicPlayer {
        if (keptQueue) {
            files().save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 0, null)
            files().savePlace("p-1", QueuePlace(1, 0))
        }
        return MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files(), profile = { profile }, songsByIds = { ids -> songs.filter { it.id in ids } }, session = { session.token }, disk = { it.run() })
    }

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
    private fun inPlayer() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }

    // 1. The bar swiped away and brought back (or another profile's queue put back) while the app is joined to the
    // player: the system's "resume" (a headset's button, the lock screen) hands the player the queue through the
    // service, and the app went on waiting to hand it over itself: it heard nothing of the player after that.
    @Test fun aQueuePutBackAndResumedFromOutsideTheAppIsFollowedByIt() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        assertTrue(p.putAway())
        idle()
        assertTrue(p.bringBack())
        val kept = p.keptItems()!!
        exo.setMediaItems(kept.first, kept.second, kept.third)
        idle()
        exo.seekTo(2, 0)
        idle()
        assertEquals("the page follows the player it handed its queue to", 2, p.now.value.index)
    }

    // 2. A song started before the app was first joined to the player, then the music ended (the bar swiped away, a
    // sign-out, another profile) before the joining was done: the waiting start was made all the same.
    @Test fun whatWaitedForThePlayerIsDroppedWhenTheMusicEnds() {
        val p = player(keptQueue = false)
        p.play(songs, 0)
        p.stop()
        idle()
        assertEquals("nothing plays with no bar", 0, exo.mediaItemCount)
    }

    // 3. Taking out the song that plays: the player chose the next by its own repeat (repeat-one: itself, so none) and
    // fell back to the first song; the queue's rule is the song that followed it.
    @Test fun takingOutTheSongThatPlaysGoesToTheOneThatFollowedEvenOnRepeatOne() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        p.cycleRepeat()
        p.cycleRepeat() // all, then one
        idle()
        p.removeAt(1)
        idle()
        assertEquals(listOf("t1", "t3", "t4"), inPlayer())
        assertEquals("the player is on the song that followed", 1, exo.currentMediaItemIndex)
        assertEquals("and so is the page", "t3", p.now.value.track?.id)
    }

    @Test fun takingOutTheLastSongWhileItPlaysGoesToTheOneBeforeIt() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        p.jump(3)
        idle()
        p.removeAt(3)
        idle()
        assertEquals("the queue's rule: the place stays on the last song there is", 2, exo.currentMediaItemIndex)
        assertEquals("t3", p.now.value.track?.id)
    }

    // 5. Every new queue numbered its entries from 1 again: a row's menu left open over another queue (a radio that
    // arrived, a car's choice) found an entry of the same number there and acted on another song.
    @Test fun aNewQueuesEntriesAreNumberedOnFromTheLastOnes() {
        val p = player(keptQueue = false)
        p.play(songs.take(2), 0)
        val first = p.queue.value.entries.map { it.key }.toSet()
        p.play(songs.drop(2), 0)
        assertTrue("no number of the queue before", p.queue.value.entries.none { it.key in first })
        p.stop()
        p.play(songs, 0)
        assertTrue("nor after the music was ended in between", p.queue.value.entries.none { it.key in first })
    }

    // 7. The player could not be reached: the bar went, but the queue stayed, numbered as playing; the next "Add to
    // queue" added to songs the player never had, and the two never matched again.
    @Test fun aQueueThePlayerCouldNotTakeIsNotAddedTo() {
        val gone = MediaSession.Builder(context, ExoPlayer.Builder(context).build()).setId("gone").build()
        val token = gone.token
        gone.release()
        val p = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files(), profile = { profile }, songsByIds = { emptyList() }, session = { token }, disk = { it.run() })
        p.play(songs, 1)
        repeat(50) { idle(); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200)) }
        assertEquals("the bar went", null, p.now.value.track)
        p.playLast(listOf(songs[0]))
        assertEquals("what is added is the queue now, as with nothing playing", listOf("t1"), p.queue.value.entries.map { it.track.id })
    }

    // Asked by Drew after the queue had parted from the player: a bad queue stayed until the music was closed. Whatever
    // parted them, the app sees the player's songs are not the queue's and, if they still are not a moment later (a
    // change under way passes), lays the player out in the queue's order again around the song that plays.
    @Test fun aPlayerThatPartedFromTheQueueIsPutBackInItsOrder() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        exo.seekTo(1, 30_000) // 30 s into the song that plays
        idle()
        exo.moveMediaItem(3, 0) // behind the app's back: the player's order is t4 t1 t2 t3, the queue's t1 t2 t3 t4
        idle()
        assertEquals("not at once: a change may be under way", listOf("t4", "t1", "t2", "t3"), inPlayer())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        idle()
        assertEquals("the queue's order again", listOf("t1", "t2", "t3", "t4"), inPlayer())
        assertEquals("on the song that played, untouched", "t2", exo.currentMediaItem?.mediaId)
        assertTrue("where it was in it", exo.currentPosition >= 30_000)
        assertEquals("t2", p.now.value.track?.id)
    }

    // The owner, 2026-12-20: "Play next" on a song already in the queue put it in twice. It is moved now, and the player
    // is told the same move: its songs are the queue's at once, with nothing left to mend, on the song that played.
    @Test fun aSongTheQueueHoldsIsMovedInThePlayerToo() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        exo.seekTo(1, 30_000)
        idle()
        p.playNext(listOf(songs[3]))
        idle()
        assertEquals(listOf("t1", "t2", "t4", "t3"), p.queue.value.entries.map { it.track.id })
        assertEquals(listOf("t1", "t2", "t4", "t3"), inPlayer())
        p.playLast(listOf(songs[0], songs[1]))
        idle()
        assertEquals(listOf("t2", "t4", "t3", "t1"), p.queue.value.entries.map { it.track.id })
        assertEquals(listOf("t2", "t4", "t3", "t1"), inPlayer())
        assertEquals("on the song that played, untouched", "t2", exo.currentMediaItem?.mediaId)
        assertTrue("where it was in it", exo.currentPosition >= 30_000)
    }

    @Test fun aPlayerHoldingASongTheQueueDoesNotHaveIsHandedTheQueue() {
        val p = player().apply { restore() }
        p.attach()
        idle()
        exo.replaceMediaItem(1, songItem(MusicTrack(id = "t9", title = "Song 9", art = "c9"), "http://roxy", null))
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        idle()
        assertEquals(listOf("t1", "t2", "t3", "t4"), inPlayer())
    }

    // 8. The Undo of a bar swiped away brought back one profile's queue under another, a profile that took over (or
    // nobody signed in) in the seconds it was offered.
    @Test fun anotherProfileCannotUndoTheBarSwipedAwayByTheOne() {
        val p = player().apply { restore() }
        assertTrue(p.putAway())
        profile = "p-2"
        p.profileIs("p-2")
        assertFalse(p.bringBack())
        assertEquals(null, p.now.value.track)
    }

    @Test fun noUndoAfterASignOut() {
        val p = player().apply { restore() }
        assertTrue(p.putAway())
        p.signedOut()
        assertFalse(p.bringBack())
    }
}
