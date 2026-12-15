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

    @Test fun theQueueComesBackWithItsSongsAndWhereThePlayerStood() {
        files().saveSongs("p-1", songs, QueuePlace(0, 0))
        files().savePlace(QueuePlace(1, 42_000))
        val back = files().read("p-1")!!
        assertEquals("the songs as they were, with what the player needs of them", songs, back.tracks)
        assertEquals(QueuePlace(1, 42_000), back.place)
    }

    @Test fun aQueueIsItsProfilesAndNobodyElses() {
        files().saveSongs("p-1", songs, QueuePlace(2, 5_000))
        assertNull("another profile on the same phone", files().read("p-2"))
        assertNull("nobody chosen yet", files().read(null))
        assertEquals(2, files().read("p-1")!!.place.index)
    }

    @Test fun aNewQueueStartsAtItsOwnPlaceNotAtTheOldOnes() {
        files().saveSongs("p-1", songs, QueuePlace(0, 0))
        files().savePlace(QueuePlace(2, 90_000))
        files().saveSongs("p-1", songs.take(2), QueuePlace(1, 0))
        assertEquals(QueuePlace(1, 0), files().read("p-1")!!.place)
    }

    @Test fun whatCannotBeReadIsNoQueueAndAPlacePastTheEndIsTheFirstSong() {
        assertNull("nothing was kept", files().read("p-1"))
        files().saveSongs("p-1", songs, QueuePlace(0, 0))
        File(folder.root, "music-queue-at.json").writeText("""{"index":7,"positionMs":3000}""") // written for a longer queue
        assertEquals(QueuePlace(0, 0), files().read("p-1")!!.place)
        File(folder.root, "music-queue-at.json").writeText("not json")
        assertEquals("a place that cannot be read is the start", QueuePlace(0, 0), files().read("p-1")!!.place)
        File(folder.root, "music-queue.json").writeText("""{"profileId":"p-1","tracks":[{"id":"t1"""")
        assertNull("songs that cannot be read are no queue, not a crash", files().read("p-1"))
    }

    @Test fun anEmptiedPlayerBringsNothingBack() {
        files().saveSongs("p-1", songs, QueuePlace(1, 9_000))
        files().forget()
        assertNull(files().read("p-1"))
        files().saveSongs("p-1", emptyList(), QueuePlace())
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
