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
import kotlinx.coroutines.launch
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

    /** A song as big as the copy the stand-in fetch makes of it. */
    private fun song(id: String, size: Long = ("the whole of $id").length.toLong()) = MusicTrack(id = id, title = "Song $id", size = size)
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
            to.writeText(if (short) "" else ("the whole of " + track.id).padEnd(track.size.toInt()))
        },
        mayFetch = { wifi }, now = { clock }, io = io,
    )

    /** The stand-in fetch brings fewer bytes than the song has. */
    private var short = false
    /** Where the index is written down: at once, on the caller's thread, unless a test looks at that very thing. */
    private var io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined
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

    // ---- the review of 2026-12-15 (seven rows)

    @Test fun theLibrarysWordOnAKeptSongWhoseFileWasReplacedFetchesItAnew() {
        kept.keep(listOf(a))
        assertEquals(listOf("a"), fetched)
        // Nobody keeps it again: the library is only asked about the kept songs (the server is back), and says another file.
        kept.settle(mapOf("a" to a.copy(size = 40)))
        assertEquals("fetched again, by the ordinary look and not only by keeping it again", listOf("a", "a"), fetched)
        assertEquals(KeptState.Kept to 40L, kept.index.value.songs["a"]!!.let { it.state to it.size })
        assertEquals(40, kept.file("a")!!.readText().length)
        // The same file as before: nothing is fetched.
        kept.settle(mapOf("a" to a.copy(size = 40, title = "Another name for it")))
        assertEquals(2, fetched.size)
    }

    @Test fun aFileReplacedByOneOfTheSameSizeIsStillAnotherFile() {
        val first = a.copy(codec = "flac", bitrate = 900, durationMs = 180_000, loudness = -9.4, peak = 0.97)
        kept.keep(listOf(first))
        // As big to the byte, and another master: what was measured of its sound says so.
        kept.settle(mapOf("a" to first.copy(loudness = -12.1, peak = 0.81)))
        assertEquals(listOf("a", "a"), fetched)
        // A sound that was not measured yet when the copy was made tells nothing apart: no fetch for a figure that only arrived.
        val unmeasured = b.copy(codec = "mp3", bitrate = 320)
        kept.keep(listOf(unmeasured))
        kept.settle(mapOf("a" to first.copy(loudness = -12.1, peak = 0.81), "b" to unmeasured.copy(loudness = -8.0, peak = 1.0)))
        assertEquals(listOf("a", "a", "b"), fetched)
        // And a copy from before any of this was written down goes by its size, as it did.
        assertEquals(true, staleCopy(KeptSong(a, size = 14), a.copy(size = 15)))
        assertEquals(false, staleCopy(KeptSong(a, size = 14), a.copy(loudness = -3.0)))
    }

    @Test fun aSongDroppedAndKeptAgainWhileItIsFetchedIsFetchedFromItsStart() {
        hold = CompletableDeferred()
        kept.keep(listOf(a))
        assertEquals(KeptState.Fetching, states()["a"])
        kept.dropSong("a") // its fetching stops here
        kept.keep(listOf(a)) // and it is wanted again at once
        // What was let go of is nobody's: the first fetch does not finish into the new entry, and its half a file is gone.
        assertEquals(listOf("a", "a"), fetched)
        assertEquals(KeptState.Fetching, states()["a"])
        hold!!.complete(Unit)
        assertEquals(KeptState.Kept, states()["a"])
        assertEquals("the whole of a", kept.file("a")!!.readText())
        assertEquals(listOf("61.song"), files())
    }

    @Test fun aCallThatIsGivenUpEndsAtOnceAndDoesNotWaitOutASilentServer() {
        // A server that says a song is coming, sends some of it, and then says nothing more.
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val sending = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        server.createContext("/song") { ex ->
            ex.sendResponseHeaders(200, 1_000_000)
            ex.responseBody.write(ByteArray(4_096)); ex.responseBody.flush()
            sending.countDown()
            done.await(30, java.util.concurrent.TimeUnit.SECONDS)
            ex.close()
        }
        server.start()
        try {
            val http = okhttp3.OkHttpClient.Builder().readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build()
            val to = folder.newFile("part")
            val began = System.nanoTime()
            kotlinx.coroutines.runBlocking {
                val fetchingIt = launch(Dispatchers.Default) { fetchSong(http, "http://127.0.0.1:" + server.address.port + "/song", to) {} }
                sending.await(10, java.util.concurrent.TimeUnit.SECONDS)
                kotlinx.coroutines.delay(200)
                fetchingIt.cancel()
                kotlinx.coroutines.withTimeout(8_000) { fetchingIt.join() }
                assertTrue("it was given up, which is not a failure", fetchingIt.isCancelled)
            }
            val took = (System.nanoTime() - began) / 1_000_000
            assertTrue("given up after $took ms, not after the 30 s the read would have waited", took < 8_000)
        } finally {
            done.countDown()
            server.stop(0)
        }
    }

    @Test fun aFetchStopsWhenItMayNoLongerGoOnAndTheSongWaits() {
        var after = 0
        val store = KeptSongs(
            folder.root, scope,
            fetch = { track, to, progress ->
                fetched += track.id
                to.writeText("some of " + track.id)
                progress(1_000_000) // still on Wi-Fi
                wifi = after++ > 0 // the Wi-Fi goes (the first time through)
                progress(2_000_000)
                to.writeText("the whole of " + track.id)
            },
            mayFetch = { wifi }, io = Dispatchers.Unconfined,
        )
        store.keep(listOf(a, b))
        assertEquals("it waits; it has not failed, and b was not begun on the other connection", mapOf("a" to KeptState.Waiting, "b" to KeptState.Waiting), store.index.value.songs.mapValues { it.value.state })
        assertEquals(listOf("a"), fetched)
        assertEquals(emptyList<String>(), files())
        wifi = true
        store.work()
        assertEquals(listOf("a", "a", "b"), fetched)
        assertEquals(KeptState.Kept, store.index.value.songs["a"]!!.state)
    }

    @Test fun theIndexIsWrittenDownBehindTheCallerAndOnlyItsNewestForm() {
        // A place to write that does nothing until it is told to: what is handed to it is all that leaves the caller's thread.
        val waiting = ArrayList<Runnable>()
        io = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { waiting += block }
        }
        val index = java.io.File(folder.root, "index.json")
        kept.keep(listOf(a, b, c))
        assertEquals("three songs are kept and shown as kept", 3, kept.index.value.kept.size)
        assertEquals("and nothing was written on the caller's thread", false, index.exists())
        // The writer has its turn.
        while (waiting.isNotEmpty()) waiting.removeAt(0).run()
        val written = index.readText()
        assertTrue("the newest form is what is written", listOf("a", "b", "c").all { "\"Song $it\"" in written } && "Fetching" !in written && "Waiting" !in written)
    }

    @Test fun aWholeCopyWhoseLastWordWasNotWrittenDownIsFoundAgain() {
        // The app went between the copy being put in place and the index saying so (it is written behind the fetching).
        hold = CompletableDeferred()
        kept.keep(listOf(a)) // written down as being fetched
        java.io.File(folder.root, "61.song").writeText("the whole of a")
        hold = null
        val next = store()
        assertEquals(KeptState.Kept, next.index.value.songs["a"]!!.state)
        assertEquals("the whole of a", next.file("a")!!.readText())
        // Half a file under the final name (it cannot be, but) is not taken for a copy.
        java.io.File(folder.root, "61.song").writeText("half")
        assertEquals(KeptState.Waiting, store().index.value.songs["a"]!!.state)
    }

    @Test fun aCopyThatIsNotAsBigAsTheSongIsNoCopy() {
        short = true // the stream ended early, and said no length to hold it to
        kept.keep(listOf(a))
        assertEquals(KeptState.Failed, states()["a"])
        assertEquals("the copy is 0 bytes and the song is 14", kept.index.value.songs["a"]!!.error)
        assertNull(kept.file("a"))
        assertEquals(emptyList<String>(), files())
        short = false
        kept.retry()
        assertEquals(KeptState.Kept, states()["a"])
        // A song whose size the library did not say is held to nothing.
        kept.keep(listOf(song("z", size = 0)))
        assertEquals(KeptState.Kept, states()["z"])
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
