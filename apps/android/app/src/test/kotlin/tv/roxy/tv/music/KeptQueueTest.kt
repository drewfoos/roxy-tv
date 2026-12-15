package tv.roxy.tv.music

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack
import java.io.File

/**
 * The queue kept between starts of the app (it comes back paused, where it stood, for the
 * profile it was), and what the player does about a song it gave up on.
 */
class KeptQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private val songs = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss", art = "0a1b", durationMs = 200_000, loudness = -10.5), MusicTrack(id = "t2", title = "Zero", artist = "Kite", durationMs = 100_000), MusicTrack(id = "t3", title = "Lanterns", artist = "Kite"))

    private fun files() = QueueFiles(folder.root)

    private fun queue(at: Int = 0) = PlayQueue.start(songs, at)

    @Test fun theQueueComesBackWithItsSongsAndWhereThePlayerStood() {
        files().save("p-1", queue(), Repeat.All, 0)
        files().savePlace(QueuePlace(1, 42_000))
        val back = files().read("p-1")!!
        assertEquals("the songs as they were, with what the player needs of them", songs, back.queue.entries.map { it.track })
        assertEquals("on the song it stood on, at its place in it", listOf<Any?>(1, 42_000L, "t2"), listOf(back.queue.index, back.positionMs, back.queue.current?.track?.id))
        assertEquals("and what follows its end", Repeat.All, back.repeat)
    }

    @Test fun aShuffledQueueComesBackInTheOrderItPlaysWithTheOrderFromBefore() {
        val shuffled = queue().shuffle(true, kotlin.random.Random(3))
        files().save("p-1", shuffled, Repeat.Off, 0)
        val back = files().read("p-1")!!.queue
        assertEquals(shuffled.entries, back.entries)
        assertEquals("so turning shuffle off still gives the old order back", songs, back.shuffle(false).entries.map { it.track })
        assertTrue("and a song added later gets a key nothing has", back.playLast(songs.take(1)).entries.map { it.key }.toSet().size == 4)
    }

    @Test fun aQueueIsItsProfilesAndNobodyElses() {
        files().save("p-1", queue(2), Repeat.Off, 5_000)
        assertNull("another profile on the same phone", files().read("p-2"))
        assertNull("nobody chosen yet", files().read(null))
        assertEquals(2 to 5_000L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
    }

    @Test fun aNewQueueStartsAtItsOwnPlaceNotAtTheOldOnes() {
        files().save("p-1", queue(), Repeat.Off, 0)
        files().savePlace(QueuePlace(2, 90_000))
        files().save("p-1", PlayQueue.start(songs.take(2), 1), Repeat.Off, 0)
        assertEquals(1 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
    }

    @Test fun whatCannotBeReadIsNoQueueAndAPlacePastTheEndIsTheFirstSong() {
        assertNull("nothing was kept", files().read("p-1"))
        files().save("p-1", queue(), Repeat.Off, 0)
        File(folder.root, "music-queue-at.json").writeText("""{"index":7,"positionMs":3000}""") // written for a longer queue
        assertEquals(0 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
        File(folder.root, "music-queue-at.json").writeText("not json")
        assertEquals("a place that cannot be read is the start", 0 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
        File(folder.root, "music-queue.json").writeText("""{"profileId":"p-1","queue":{"entries":[{"key":1,"track":{"id":"t1"""")
        assertNull("a queue that cannot be read is no queue, not a crash", files().read("p-1"))
    }

    @Test fun anEmptiedPlayerBringsNothingBack() {
        files().save("p-1", queue(1), Repeat.Off, 9_000)
        files().forget()
        assertNull(files().read("p-1"))
        files().save("p-1", PlayQueue(), Repeat.Off, 0)
        assertNull("nor does a queue of no songs", files().read("p-1"))
    }

    @Test fun aSongKeptFromEarlierGoesOnWhereItStoodUnlessItWasAtItsEnd() {
        assertEquals(42_000, resumeAt(42_000, 200_000))
        assertEquals("the last seconds of a song are not where anyone left off", 0, resumeAt(197_000, 200_000))
        assertEquals("nor a place past its end", 0, resumeAt(260_000, 200_000))
        assertEquals("a song of unknown length goes on where it stood", 42_000, resumeAt(42_000, 0))
        assertEquals(0, resumeAt(-5, 200_000))
    }

    // ---- a song the player gave up on

    @Test fun aSongTheNetworkDroppedIsTriedAgainThenPassedOver() {
        val r = Recovery()
        assertEquals(listOf(Step.TryAgain, Step.TryAgain, Step.TryAgain, Step.NextSong), (1..4).map { r.gaveUp(network = true, hasNext = true) })
    }

    @Test fun aSongThatCannotBePlayedAtAllIsPassedOverAtOnce() {
        assertEquals("gone from the server, or a file nothing can read", Step.NextSong, Recovery().gaveUp(network = false, hasNext = true))
        assertEquals("the last of the queue: the end", Step.Stop, Recovery().gaveUp(network = false, hasNext = false))
    }

    @Test fun fourSongsFailingInARowIsNotTheSongs() {
        val r = Recovery()
        assertEquals("the player stops where it is and does not run through the whole queue", listOf(Step.NextSong, Step.NextSong, Step.NextSong, Step.Stop), (1..4).map { r.gaveUp(network = false, hasNext = true) })
    }

    @Test fun aSongThatSoundedPutsWhatWentWrongBehind() {
        val r = Recovery()
        repeat(3) { r.gaveUp(network = false, hasNext = true) }
        r.played()
        assertEquals(Step.NextSong, r.gaveUp(network = false, hasNext = true))
        repeat(3) { r.gaveUp(network = true, hasNext = true) }
        r.played()
        assertEquals("and a song gets its tries anew", Step.TryAgain, r.gaveUp(network = true, hasNext = true))
    }

    @Test fun whatIsTheNetworksDoingAndWhatIsTheSongs() {
        assertTrue(MusicService.networkFault(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(MusicService.networkFault(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertFalse("the server answered that it will not send it", MusicService.networkFault(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse("a file nothing can read", MusicService.networkFault(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }
}
