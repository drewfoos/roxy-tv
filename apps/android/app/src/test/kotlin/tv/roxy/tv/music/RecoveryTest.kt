package tv.roxy.tv.music

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the player does about a song it gave up on. */
class RecoveryTest {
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
