package tv.roxy.tv.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack
import java.io.File
import java.io.IOException

/**
 * Songs kept on the phone: fetched once, whole or not at all, kept for as long as
 * something keeps them, and gone with their song.
 */
class KeptTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, size: Long = 100) = MusicTrack(id = id, title = "Song $id", size = size)
    private val a = song("a")
    private val b = song("b")
    private val c = song("c")

    private val fetched = ArrayList<String>()
    private var fails = setOf<String>()
    private var wifi = true

    /** A fetch that waits here until it is let go, for the tests that look at a copy being made. */
    private var hold: CompletableDeferred<Unit>? = null
    private var clock = 1_000L
    private fun store() = KeptSongs(
        folder.root, scope,
        fetch = { track, to, progress ->
            fetched += track.id
            to.writeText("half of " + track.id)
            progress(2_000_000)
            hold?.await()
            if (track.id in fails) throw IOException("the server went away")
            to.writeText("the whole of " + track.id)
        },
        mayFetch = { wifi }, now = { clock },
    )
    private val kept by lazy { store() }

    private fun states() = kept.index.value.songs.mapValues { it.value.state }
    private fun files() = folder.root.list()!!.filter { it != "index.json" }.sorted()

    @Test fun aKeptSongIsFetchedOnceAndPlayedFromThePhone() {
        assertNull(kept.file("a"))
        kept.keep(listOf(a))
        assertEquals(mapOf("a" to KeptState.Kept), states())
        assertEquals("the whole of a", kept.file("a")!!.readText())
        assertTrue(kept.index.value.isKept("a"))
        // Kept again changes nothing and fetches nothing.
        kept.keep(listOf(a))
        assertEquals(listOf("a"), fetched)
        // The next start of the app finds it.
        assertEquals("the whole of a", store().file("a")!!.readText())
    }

    @Test fun aCopyCutShortIsNeverPlayedAndIsFetchedAgainWhenAskedTo() {
        fails = setOf("a")
        kept.keep(listOf(a, b))
        assertEquals("the one behind it is still fetched", mapOf("a" to KeptState.Failed, "b" to KeptState.Kept), states())
        assertNull("half a song is no song", kept.file("a"))
        assertEquals("and no half of a file is left lying", 1, files().size)
        fails = emptySet()
        kept.retry()
        assertEquals(KeptState.Kept, states()["a"])
        assertEquals("the whole of a", kept.file("a")!!.readText())
    }

    @Test fun songsAreFetchedOneAtATimeInTheOrderAskedFor() {
        hold = CompletableDeferred()
        kept.keep(listOf(a, b, c))
        assertEquals(listOf("a"), fetched)
        assertEquals(mapOf("a" to KeptState.Fetching, "b" to KeptState.Waiting, "c" to KeptState.Waiting), states())
        assertNull("a copy being made is not played", kept.file("a"))
        assertFalse("nor said to be on the phone", kept.index.value.isKept("a"))
        assertEquals("how far it is, is shown", 2_000_000L, kept.index.value.songs["a"]!!.bytes)
        assertEquals("three copies are still to come, the one in the making among them", 3, kept.index.value.waiting)
        hold!!.complete(Unit)
        assertEquals(listOf("a", "b", "c"), fetched)
        assertTrue(states().values.all { it == KeptState.Kept })
    }

    @Test fun nothingIsFetchedWhileItMayNotBe() {
        wifi = false
        kept.keep(listOf(a))
        assertEquals(mapOf("a" to KeptState.Waiting) to emptyList<String>(), states() to fetched.toList())
        wifi = true
        kept.work()
        assertEquals(KeptState.Kept, states()["a"])
    }

    @Test fun aSongStaysForAsLongAsSomethingKeepsIt() {
        kept.keep(listOf(a, b), "album:al1")
        kept.keep(listOf(b))
        kept.keep(listOf(b, c), "playlist:pl1")
        assertTrue(kept.index.value.has("album:al1"))
        assertEquals(setOf("album:al1", KEPT_ALONE, "playlist:pl1"), kept.index.value.songs["b"]!!.groups)
        kept.drop("album:al1")
        assertEquals("a was the album's alone; b and c are still kept by other things", setOf("b", "c"), states().keys)
        assertNull(kept.file("a"))
        assertFalse(kept.index.value.has("album:al1"))
        kept.dropSong("b")
        assertNotNull("still in the kept playlist", kept.file("b"))
        kept.drop("playlist:pl1")
        assertEquals(emptyMap<String, KeptState>() to emptyList<String>(), states() to files())
    }

    @Test fun aSongNoLongerKeptForItselfLeavesTheOthersKeptForThemselves() {
        kept.keep(listOf(a, b))
        kept.dropSong("a")
        assertEquals(setOf("b"), states().keys)
        assertNotNull(kept.file("b"))
    }

    @Test fun aSongGoneFromTheLibraryGoesFromThePhoneAndTheOthersAreWhatTheLibrarySaysNow() {
        kept.keep(listOf(a, b))
        kept.settle(mapOf("b" to b.copy(title = "Song b (remaster)", favorite = true)))
        assertEquals(setOf("b"), states().keys)
        assertNull(kept.file("a"))
        assertEquals(1, files().size)
        assertEquals("Song b (remaster)", kept.index.value.songs["b"]!!.track.title)
        assertNotNull("its copy is still its copy", kept.file("b"))
    }

    @Test fun aSongWhoseFileWasReplacedInTheLibraryIsFetchedAnew() {
        kept.keep(listOf(a))
        kept.keep(listOf(a.copy(size = 250))) // the library has another file for it now
        assertEquals(listOf("a", "a"), fetched)
        assertEquals(250L, kept.index.value.songs["a"]!!.size)
    }

    @Test fun whatWasBeingFetchedWhenTheAppWentIsFetchedAgainAndACopyThatIsGoneIsNotSaidToBeKept() {
        hold = CompletableDeferred()
        kept.keep(listOf(a))
        // The app goes here, in the middle of the copy. The next start:
        hold = null
        val next = store()
        assertEquals(KeptState.Waiting, next.index.value.songs["a"]!!.state)
        next.work()
        assertEquals("the whole of a", next.file("a")!!.readText())
        // And a copy somebody deleted from the phone's storage is known to be gone.
        next.file("a")!!.delete()
        assertEquals(KeptState.Waiting, store().index.value.songs["a"]!!.state)
    }

    @Test fun aSongDroppedWhileItIsFetchedDoesNotComeBack() {
        hold = CompletableDeferred()
        kept.keep(listOf(a))
        kept.dropSong("a")
        hold!!.complete(Unit)
        assertEquals(emptyMap<String, KeptState>() to emptyList<String>(), states() to files())
    }

    @Test fun whenNobodyIsSignedInAnyMoreNoCopyStays() {
        kept.keep(listOf(a, b))
        kept.clear()
        assertEquals(emptyMap<String, KeptState>() to emptyList<String>(), states() to files())
        assertEquals(emptyMap<String, KeptSong>(), store().index.value.songs)
    }

    @Test fun aSongsIdCannotLeaveTheFolderAndTheLastKeptIsListedFirst() {
        val odd = song("../../up/and away")
        kept.keep(listOf(odd))
        assertNotNull(kept.file(odd.id))
        assertTrue(files().all { Regex("[0-9a-f]+\\.song").matches(it) })
        clock = 5_000
        kept.keep(listOf(b))
        assertEquals(listOf("b", odd.id), kept.index.value.kept.map { it.track.id })
        assertTrue(File(folder.root, "index.json").isFile)
    }
}
