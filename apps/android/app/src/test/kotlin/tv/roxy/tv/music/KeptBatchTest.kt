package tv.roxy.tv.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack

/**
 * A big batch of songs being kept, as a whole (offline audit 2026-12-20, OM-6): its
 * progress is the batch's (songs and bytes), not one song's bar; it can be paused where it
 * is, and goes on from there; and Cancel lets go of what has not come, while what came stays.
 */
class KeptBatchTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String) = MusicTrack(id = id, title = "Song $id", size = 100)

    /** Songs whose fetching waits here until let go. */
    private val holds = HashMap<String, CompletableDeferred<Unit>>()
    private val fetched = ArrayList<String>()

    private fun songs() = KeptSongs(
        folder.root, scope, io = Dispatchers.Unconfined,
        fetch = { t, to, progress ->
            fetched += t.id
            to.writeText("x".repeat(50))
            progress(50)
            holds[t.id]?.await()
            to.writeText("x".repeat(100))
        },
    )

    private val kept by lazy { songs() }
    private fun groupsOver(k: KeptSongs) = KeptGroups(folder.root, k, scope, read = { null }, track = { null }, profile = { "p1" }, io = Dispatchers.Unconfined)
    private fun state(id: String) = kept.index.value.songs[id]?.state

    @Test fun theProgressIsTheBatchsAsAWhole() {
        holds["c"] = CompletableDeferred()
        kept.keep(listOf(song("a"), song("b"), song("c"), song("d")))
        val p = kept.batch.value
        assertEquals("two here, the third coming, one waiting", BatchProgress(here = 2, songs = 4, hereBytes = 200, bytes = 400), p)
        assertEquals("Keeping 2 of 4 songs", KeptService.batchTitle(p))
        holds.getValue("c").complete(Unit)
        assertEquals(4, kept.batch.value.here)
        assertEquals("one song alone is said as before", "Keeping songs on this phone", KeptService.batchTitle(BatchProgress(0, 1)))
    }

    @Test fun pauseStopsWhereItIsAndResumeGoesOnFromThere() {
        holds["b"] = CompletableDeferred()
        kept.keep(listOf(song("a"), song("b"), song("c")))
        assertEquals(KeptState.Fetching, state("b"))
        kept.pause()
        assertTrue(kept.paused.value)
        assertEquals("what was coming in waits again", KeptState.Waiting, state("b"))
        assertEquals("and keeps what came of it", 50L, kept.index.value.songs["b"]?.bytes)
        kept.work()
        assertEquals("nothing is fetched while paused", listOf("a", "b"), fetched.toList())
        // Paused stays paused when the app starts again.
        assertTrue(songs().paused.value)
        holds.clear()
        kept.resume()
        assertEquals(listOf("a", "b", "b", "c"), fetched.toList())
        assertEquals(KeptState.Kept, state("c"))
        assertFalse(kept.paused.value)
    }

    @Test fun cancelLetsGoOfWhatHasNotComeAndWhatCameStays() {
        val groups = groupsOver(kept)
        holds["b"] = CompletableDeferred()
        groups.keep("playlist:pl1", "Flight", emptyList(), listOf(song("a"), song("b"), song("c")))
        assertTrue(groups.isKept("playlist:pl1"))
        assertEquals("one here, one coming, one waiting: the two not here go", 2, groups.cancelComing())
        assertEquals("the one that came stays, kept on its own", setOf(KEPT_ALONE), kept.index.value.songs["a"]?.groups)
        assertEquals(KeptState.Kept, state("a"))
        assertTrue("the others go", state("b") == null && state("c") == null)
        assertFalse("and the playlist is no longer followed (it would fetch them again)", groups.isKept("playlist:pl1"))
        assertFalse("its record is gone too", "playlist:pl1" in groups.records.value)
        assertEquals(0, kept.batch.value.left)
        // Done again from what was written down, if the app went before the index was written.
        assertEquals(setOf("a"), songs().index.value.songs.keys)
    }

    @Test fun theWordsOfCancelSayWhatGoesAndWhatStays() {
        assertEquals("103 songs not on the phone yet are let go, and the albums and playlists they came with are no longer kept up to date. The 37 songs here stay.", cancelWords(BatchProgress(here = 37, songs = 140)))
        assertTrue(KeptService.batchDetail(BatchProgress(1, 3, 1_000_000, 3_000_000), "Saltwater", 2), "Saltwater" in KeptService.batchDetail(BatchProgress(1, 3, 1_000_000, 3_000_000), "Saltwater", 2))
    }
}
