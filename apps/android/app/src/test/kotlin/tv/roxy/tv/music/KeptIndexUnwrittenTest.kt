package tv.roxy.tv.music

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
import java.io.File

/**
 * The kept songs' index that cannot be written down (error audit 2026-12-20, EC-2): the
 * writing failed, it was taken as done all the same, the list of what was asked since was
 * deleted at the next asking, and a start of the app after that forgot every song kept
 * since the last index that was written (their copies stayed on the phone, unlisted). Now
 * a failed writing is a failure: the list stays until an index is really written, the songs
 * come back whole after a start, and it is told once.
 */
class KeptIndexUnwrittenTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String) = MusicTrack(id = id, title = "Song $id", size = ("the whole of $id").length.toLong())
    private var told = 0
    private fun store() = KeptSongs(
        folder.root, scope,
        fetch = { track, to, _ -> to.writeText("the whole of " + track.id) },
        io = Dispatchers.Unconfined, unwritten = { told++ },
    )

    private fun groups(k: KeptSongs) = k.index.value.songs.mapValues { it.value.groups }
    private fun states(k: KeptSongs) = k.index.value.songs.mapValues { it.value.state }

    /** The index can no longer be written: its new copy cannot be made beside it (as on a full phone). */
    private fun phoneIsFull() {
        File(folder.root, "index.json.new").mkdirs()
        File(folder.root, "index.json.new/in-the-way").writeText("x")
    }

    private fun phoneHasRoom() {
        File(folder.root, "index.json.new").deleteRecursively()
    }

    @Test fun songsKeptWhileTheIndexCannotBeWrittenAreKeptAfterAStart() {
        val kept = store()
        kept.keep(listOf(song("a")))
        assertTrue("written down", File(folder.root, "index.json").readText().contains("\"a\""))

        phoneIsFull()
        kept.keep(listOf(song("b")), "album:al1")
        kept.keep(listOf(song("c")))
        kept.keep(listOf(song("d")), "playlist:pl1")
        assertEquals(mapOf("a" to KeptState.Kept, "b" to KeptState.Kept, "c" to KeptState.Kept, "d" to KeptState.Kept), states(kept))
        assertEquals("told once, not at every writing", 1, told)
        assertTrue("what was asked since the last index stays listed", File(folder.root, "index.asked").isFile)

        // The app goes and comes back, the phone still full: every song, and why it is kept (and this run says it once too).
        val again = store()
        assertEquals(2, told)
        assertEquals(mapOf("a" to setOf(KEPT_ALONE), "b" to setOf("album:al1"), "c" to setOf(KEPT_ALONE), "d" to setOf("playlist:pl1")), groups(again))
        assertTrue(again.index.value.songs.values.all { it.state == KeptState.Kept && !it.found })
        assertEquals("the whole of b", again.file("b")!!.readText())

        // Room again: the next writing goes through, and the list may begin anew from then on.
        phoneHasRoom()
        again.dropSong("c")
        again.keep(listOf(song("e")))
        assertFalse("the index holds everything now", File(folder.root, "index.json").readText().contains("\"c\""))
        val third = store()
        assertEquals(setOf("a", "b", "d", "e"), third.index.value.songs.keys)
        assertEquals("nothing failed since", 2, told)
        // Full again: said again (once), as it is news again.
        phoneIsFull()
        third.keep(listOf(song("f")))
        third.keep(listOf(song("g")))
        assertEquals(3, told)
    }

    @Test fun anIndexThatCannotBeReadIsKeptAsideAndTheCopiesOnThePhoneAreFoundAgain() {
        val kept = store()
        kept.keep(listOf(song("a"), song("b")), "album:al1")
        File(folder.root, "index.asked").delete()
        File(folder.root, "index.json").writeText("{\"songs\": {\"a\": [this is not")
        val again = store()
        assertEquals(mapOf("a" to KeptState.Kept, "b" to KeptState.Kept), states(again))
        assertTrue("found from their files", again.index.value.songs.values.all { it.found })
        assertEquals("and they play", "the whole of a", again.file("a")!!.readText())
        assertTrue("the index that could not be read is kept as it was", File(folder.root, "index.json.bad").readText().startsWith("{\"songs\": {\"a\": [this"))
        // The library's word on them (the server back) makes them songs like the others: not fetched again.
        again.settle(mapOf("a" to song("a").copy(title = "Alpha"), "b" to song("b")))
        assertEquals("Alpha", again.index.value.songs["a"]!!.track.title)
        assertTrue(again.index.value.songs.values.none { it.found } && states(again).values.all { it == KeptState.Kept })
        assertEquals("the whole of a", again.file("a")!!.readText())
    }
}
