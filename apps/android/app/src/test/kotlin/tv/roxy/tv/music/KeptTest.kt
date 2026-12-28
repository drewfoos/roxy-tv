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
    private fun files() = folder.root.list()!!.filter { it != "index.json" && it != "index.asked" }.sorted()

    /** A place to write the index that does nothing until it is told to: the app can "go" with the index not written. */
    private val notYet = ArrayList<Runnable>()
    private val later = object : kotlinx.coroutines.CoroutineDispatcher() {
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { notYet += block }
    }
    private fun writerHasItsTurn() { while (notYet.isNotEmpty()) notYet.removeAt(0).run() }

    /** The lines of the list of what was asked. */
    private fun asked() = File(folder.root, "index.asked").takeIf { it.isFile }?.readLines().orEmpty().filter { it.isNotBlank() }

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
        // What was fetched of it before the server went is kept beside it, to be gone on from, and never played.
        assertEquals(listOf("61.song.part", "62.song"), files())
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
        assertEquals("what it had is kept, to be gone on from", listOf("61.song.part"), files())
        assertNull(store.file("a"))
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

    // ---- the review of the kept songs, the third (five rows)

    @Test fun aSignInRightAfterASignOutWaitsForTheFetchThatWasStopped() {
        // A fetch as a real one is: it writes into the one file it opened, and when it is told to stop it is a moment about it.
        val events = ArrayList<String>()
        val stopped = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        var first = true
        val songs = KeptSongs(folder.root, scope, fetch = { track, to, _ ->
            val mine = first
            first = false
            events += if (mine) "the first begins" else "the second begins"
            to.outputStream().use { out ->
                out.write("the whole ".toByteArray())
                try {
                    if (mine) kotlinx.coroutines.awaitCancellation() else second.await()
                } finally {
                    if (mine) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { stopped.await(); events += "the first has stopped" }
                }
                out.write(("of " + track.id).toByteArray())
            }
        })
        songs.keep(listOf(a))
        songs.clear() // signed out: the fetch is told to stop, and has not stopped yet
        songs.keep(listOf(a)) // signed in again, and the same song is wanted at once
        assertEquals("the new fetch does not begin beside the old one", listOf("the first begins"), events)
        stopped.complete(Unit) // the old one puts its half a file away: the file of the very name the new one writes
        assertEquals(listOf("the first begins", "the first has stopped", "the second begins"), events)
        second.complete(Unit)
        assertEquals("and nothing of the old one's end fell on the new copy", KeptState.Kept, songs.index.value.songs["a"]!!.state)
        assertEquals("the whole of a", songs.file("a")!!.readText())
    }

    @Test fun aFileReplacedInTheLibraryWhileItsCopyIsMadeIsFetchedFromItsStart() {
        hold = CompletableDeferred()
        kept.keep(listOf(a)) // being fetched: a copy of the file as it was
        hold = null
        val other = a.copy(size = 30)
        kept.settle(mapOf("a" to other)) // the library has another file for the song now
        assertEquals("the copy that was coming in is given up and the song fetched as it is", listOf("a", "a"), fetched)
        assertEquals(KeptState.Kept, states()["a"])
        assertEquals(30L, kept.index.value.songs["a"]!!.of!!.size)
        assertEquals(30L, kept.file("a")!!.length())
        // What the library only knows more of now (its sound was measured meanwhile) is the same file: nothing starts over.
        hold = CompletableDeferred()
        kept.keep(listOf(b))
        kept.settle(mapOf("a" to other, "b" to b.copy(loudness = -9.5, peak = -0.3)))
        assertEquals(listOf("a", "a", "b"), fetched)
        hold!!.complete(Unit)
        assertEquals(KeptState.Kept, states()["b"])
    }

    @Test fun aCopyOfAFileThatIsNoMoreIsNotTakenAtTheLastMoment() {
        // The library's word comes between the fetch's end and the look at what it brought: a thread of our own to walk through it.
        val steps = ArrayList<Runnable>()
        val hand = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { steps += block }
        }
        val own = CoroutineScope(SupervisorJob() + hand)
        val songs = KeptSongs(folder.root, own, fetch = { track, to, _ -> fetched += track.id; to.writeText(("the whole of " + track.id).padEnd(track.size.toInt())) }, io = Dispatchers.Unconfined)
        songs.keep(listOf(a))
        while (fetched.isEmpty()) steps.removeAt(0).run() // the fetch has brought the whole file; nobody has looked at it yet
        songs.settle(mapOf("a" to a.copy(size = 30))) // and here the library says it has another file for the song
        while (steps.isNotEmpty()) steps.removeAt(0).run()
        assertEquals(listOf("a", "a"), fetched)
        assertEquals(KeptState.Kept, songs.index.value.songs["a"]!!.state)
        assertEquals(30L, songs.file("a")!!.length())
        own.cancel()
    }

    @Test fun whatWasAskedIsNotLostWhenTheAppGoesBeforeTheIndexIsWritten() {
        io = later
        kept.keep(listOf(a), "album:1")
        kept.keep(listOf(b))
        assertEquals("the index is not written yet", false, File(folder.root, "index.json").exists())
        // The app goes here. The next start knows what was asked, and why.
        io = Dispatchers.Unconfined
        val next = store()
        assertEquals(mapOf("a" to setOf("album:1"), "b" to setOf(KEPT_ALONE)), next.index.value.songs.mapValues { it.value.groups })
        next.work()
        assertEquals("the whole of b", next.file("b")!!.readText())
    }

    @Test fun aSongLetGoStaysGoneWhenTheAppGoesBeforeTheIndexIsWritten() {
        io = later
        kept.keep(listOf(a, b))
        writerHasItsTurn() // the index says both are kept
        kept.dropSong("a")
        // The app goes before the index says so. Without what was asked written down, the next start would find
        // "a" kept with its file gone, and fetch it again.
        io = Dispatchers.Unconfined
        val next = store()
        assertEquals(setOf("b"), next.index.value.songs.keys)
        next.work()
        assertEquals(listOf("a", "b"), fetched)
    }

    @Test fun aSignOutHoldsWhenTheAppGoesBeforeTheIndexIsWritten() {
        io = later
        kept.keep(listOf(a, b))
        writerHasItsTurn()
        kept.clear()
        io = Dispatchers.Unconfined
        assertEquals("the next to sign in is not shown what the last one kept", emptyMap<String, KeptSong>(), store().index.value.songs)
        assertEquals(emptyList<String>(), files())
    }

    @Test fun whatTheIndexHoldsAlreadyIsNotDoneAgainAndTheListOfWhatWasAskedStaysShort() {
        // The writer is behind all three askings, so the list of what was asked holds them all when the index is written at last.
        io = later
        kept.keep(listOf(a))
        kept.dropSong("a")
        kept.keep(listOf(a)) // let go and kept again: its copy was made after the last of these
        assertEquals(listOf("a", "a"), fetched)
        assertEquals("all three are on the list", 3, asked().size)
        writerHasItsTurn() // and now the index holds all three, and the copy
        // The next start reads the list of what was asked; all of it is in the index. Done again, the letting go would take the copy.
        io = Dispatchers.Unconfined
        val next = store()
        assertEquals(KeptState.Kept, next.index.value.songs["a"]!!.state)
        assertEquals("the whole of a", next.file("a")!!.readText())
        assertEquals(listOf("a", "a"), fetched)
        // The list begins anew once the index holds what is in it: it does not grow with every asking.
        val list = File(folder.root, "index.asked")
        next.keep(listOf(b))
        assertEquals(1, asked().size)
        next.keep(listOf(c))
        assertEquals(1, asked().size)
        // And a line the app's end cut short is no line.
        list.appendText("{\"seq\":99,\"what\":\"cle")
        assertEquals(setOf("a", "b", "c"), store().index.value.songs.keys)
    }

    @Test fun aKeptCopyThatIsNoLongerAsLongAsItWasIsNotPlayedAndIsFetchedAgain() {
        kept.keep(listOf(a))
        File(folder.root, "61.song").writeText("the who") // cut short by something outside the app
        val next = store()
        assertEquals(KeptState.Waiting, next.index.value.songs["a"]!!.state)
        assertNull("it is not played", next.file("a"))
        assertEquals("and what was left of it is gone", emptyList<String>(), files())
        next.work()
        assertEquals("the whole of a", next.file("a")!!.readText())
    }

    @Test fun whereTheLibrarySaysWhichFileASongIsItsWordAloneDecides() {
        val was = a.copy(rev = "r1", loudness = -9.0)
        kept.keep(listOf(was))
        val copy = kept.index.value.songs["a"]!!
        assertEquals("r1", copy.of!!.rev)
        // Alike in everything that can be seen of a file from outside, and another file all the same.
        assertTrue(staleCopy(copy, was.copy(rev = "r2")))
        // The same file, measured again: nothing to fetch.
        assertFalse(staleCopy(copy, was.copy(loudness = -9.4)))
        // A server that does not say it: as far as both say, as before.
        assertFalse(staleCopy(copy, was.copy(rev = null)))
        assertTrue(staleCopy(copy, was.copy(rev = null, loudness = -9.4)))
        // A copy made before the library said which file it is takes the library's word when it first hears it, and is held to it from then on.
        kept.keep(listOf(b))
        kept.settle(mapOf("a" to was, "b" to b.copy(rev = "r7")))
        assertEquals("r7", kept.index.value.songs["b"]!!.of!!.rev)
        kept.settle(mapOf("a" to was, "b" to b.copy(rev = "r8")))
        assertEquals("another file now: fetched anew", listOf("a", "b", "b"), fetched)
    }

    // ---- the review of the list of what was asked (four rows)

    @Test fun aLineTheAppsEndCutShortDoesNotTakeTheNextAskingWithIt() {
        kept.keep(listOf(a))
        // The app ended in the middle of writing a line: the list ends without a line's end.
        File(folder.root, "index.asked").appendText("{\"seq\":99,\"what\":\"cle")
        // The next run asks for something more, and ends before its index is written.
        io = later
        store().keep(listOf(b))
        io = Dispatchers.Unconfined
        assertEquals("what was asked after the damaged line is not lost with it", setOf("a", "b"), store().index.value.songs.keys)
    }

    @Test fun aLongListIsWrittenDownBehindTheCallerAndAShortOneAtOnce() {
        io = later
        val many = (1..NOTE_AT_ONCE + 10).map { song("m$it") }
        kept.keep(many, "playlist:big")
        assertEquals("a large playlist's line is not written on the caller's thread", 0, asked().size)
        kept.keep(listOf(a))
        assertEquals("a short asking is", 1, asked().size)
        writerHasItsTurn()
        assertEquals(2, asked().size)
        // Written in another order than asked, they are done in the order asked: the next start has both.
        io = Dispatchers.Unconfined
        File(folder.root, "index.json").delete()
        val next = store()
        assertEquals(NOTE_AT_ONCE + 11, next.index.value.songs.size)
        assertEquals("the playlist's songs first, as they were asked for first", "m1", next.index.value.songs.keys.first())
    }

    @Test fun whatWasAskedIsDoneAgainInTheOrderItWasAsked() {
        folder.root.mkdirs()
        // Written in another order than asked (a long line is written behind a short one): the first asking stands second.
        val first = """{"seq":1,"what":"keep","group":"song","tracks":[{"id":"a","title":"Song a","size":14}]}"""
        val second = """{"seq":2,"what":"keep","group":"song","tracks":[{"id":"b","title":"Song b","size":14}]}"""
        File(folder.root, "index.asked").writeText(second + "\n" + first + "\n")
        assertEquals("both are done, the one asked first first (gone through as written, the first would be taken for done already)", listOf("a", "b"), store().index.value.songs.keys.toList())
    }

    // ---- six-area audit M3: fetching goes on at the next start, under a service of its own, from where it stopped

    @Test fun whatWasWaitingWhenTheAppWentIsFetchedAtTheNextStartByItself() {
        hold = CompletableDeferred()
        kept.keep(listOf(a, b))
        // The app goes here, in the middle of the first copy. At its next start with somebody signed in:
        hold = null
        val next = KeptSongs(folder.root, scope, fetch = { track, to, _ -> fetched += track.id; to.writeText("the whole of " + track.id) }, io = Dispatchers.Unconfined, startNow = true)
        assertEquals("both are fetched with nothing more asked", "the whole of a", next.file("a")?.readText())
        assertEquals("the whole of b", next.file("b")?.readText())
        // And with nobody signed in, nothing is.
        val quiet = KeptSongs(folder.newFolder("other"), scope, fetch = { _, _, _ -> error("not asked") }, io = Dispatchers.Unconfined)
        assertTrue(quiet.index.value.songs.isEmpty())
    }

    @Test fun theAppIsToldWhenFetchingBeginsAndSeesWhenItEnds() {
        var told = 0
        hold = CompletableDeferred()
        val songs = KeptSongs(folder.root, scope, fetch = { _, to, _ -> hold?.await(); to.writeText("the whole of a") }, io = Dispatchers.Unconfined, onWork = { told++ })
        assertFalse(songs.working.value)
        songs.keep(listOf(a))
        assertEquals("told once, as the fetching began", 1, told)
        assertTrue(songs.working.value)
        hold!!.complete(Unit)
        assertFalse("and it is over", songs.working.value)
        songs.work()
        assertEquals("nothing waits: nothing begins, nobody is told", 1, told)
    }

    @Test fun whereNothingMayBeFetchedNobodyIsToldToWork() {
        var told = 0
        var mayGo = false
        val songs = KeptSongs(folder.root, scope, fetch = { _, to, _ -> to.writeText("the whole of a") }, io = Dispatchers.Unconfined, mayFetch = { mayGo }, onWork = { told++ })
        songs.keep(listOf(a))
        assertEquals("on mobile data with Wi-Fi only on: no service is started for it", 0, told)
        assertFalse(songs.working.value)
        mayGo = true
        songs.work()
        assertEquals("the whole of a", songs.file("a")?.readText())
    }

    @Test fun aSongTheServerWillNotSendLeavesNothingOfItBehind() {
        val songs = KeptSongs(folder.root, scope, fetch = { _, to, _ -> to.writeText("an error page"); throw Refused(404) }, io = Dispatchers.Unconfined)
        songs.keep(listOf(a))
        assertEquals(KeptState.Failed, songs.index.value.songs["a"]!!.state)
        assertEquals(emptyList<String>(), files())
    }

    /** A server that sends [body] with ranges and an ETag of [tag], and drops the first answer after [cut] bytes (0: never). */
    private class SongServer(var body: ByteArray, var tag: String, var cut: Int) : AutoCloseable {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var sent = 0L
        private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/song") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                val ifRange = ex.requestHeaders.getFirst("If-Range")
                asked += "${range ?: "-"} ${ifRange ?: "-"}"
                ex.responseHeaders.add("ETag", tag)
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                val from = if (range != null && (ifRange == null || ifRange == tag)) range.removePrefix("bytes=").substringBefore('-').toInt() else 0
                if (from > 0) ex.responseHeaders.add("Content-Range", "bytes $from-${body.size - 1}/${body.size}")
                ex.sendResponseHeaders(if (from > 0) 206 else 200, (body.size - from).toLong())
                val out = ex.responseBody
                val rest = body.copyOfRange(from, body.size)
                if (cut > 0) {
                    out.write(rest, 0, cut); out.flush(); sent += cut; cut = 0
                    ex.close() // the connection drops in the middle
                    return@createContext
                }
                out.write(rest); sent += rest.size
                ex.close()
            }
            start()
        }
        val url get() = "http://127.0.0.1:" + server.address.port + "/song"
        override fun close() = server.stop(0)
    }

    @Test fun aFetchCutOffGoesOnFromWhereItStopped() {
        val song = ByteArray(3_000_000) { (it % 251).toByte() }
        SongServer(song, "\"v1\"", cut = 1_200_000).use { server ->
            val http = okhttp3.OkHttpClient()
            val to = File(folder.root, "x.song.part")
            val first = runCatching { kotlinx.coroutines.runBlocking { fetchSong(http, server.url, to) {} } }
            assertTrue("the first answer was cut off", first.isFailure)
            assertTrue("what came is kept (${to.length()} bytes)", to.length() in 1..1_200_000)
            val had = to.length()
            kotlinx.coroutines.runBlocking { fetchSong(http, server.url, to) {} }
            assertTrue("the whole song", song.contentEquals(to.readBytes()))
            assertEquals("the rest was asked for, of the same bytes", "bytes=$had- \"v1\"", server.asked.last())
            assertEquals("and only the rest was sent again", song.size.toLong() + (1_200_000 - had), server.sent)
            assertFalse("the validator beside it is gone with the fetch", File(to.path + ".etag").exists())
        }
    }

    @Test fun aFetchCutOffWhoseFileChangedMeanwhileStartsOver() {
        val old = ByteArray(2_000_000) { 1 }
        val now = ByteArray(2_500_000) { 2 }
        SongServer(old, "\"v1\"", cut = 700_000).use { server ->
            val http = okhttp3.OkHttpClient()
            val to = File(folder.root, "y.song.part")
            runCatching { kotlinx.coroutines.runBlocking { fetchSong(http, server.url, to) {} } }
            server.body = now
            server.tag = "\"v2\""
            kotlinx.coroutines.runBlocking { fetchSong(http, server.url, to) {} }
            assertTrue("the new file whole, nothing of the old in it", now.contentEquals(to.readBytes()))
        }
    }

    @Test fun anMp3IsKeptWithItsSeekTableAndACopyLargerThanTheFileIsWhole() {
        // (Where it is fetched from: SongStreamsTest.)
        val songs = KeptSongs(folder.root, scope, fetch = { track, to, _ -> to.writeText("TABLE" + "the whole of " + track.id) }, io = Dispatchers.Unconfined)
        songs.keep(listOf(a))
        assertEquals(KeptState.Kept, songs.index.value.songs["a"]!!.state)
        assertEquals("TABLEthe whole of a", songs.file("a")!!.readText())
        assertEquals("the next start finds it whole", KeptState.Kept, KeptSongs(folder.root, scope, fetch = { _, _, _ -> error("not asked") }, io = Dispatchers.Unconfined).index.value.songs["a"]!!.state)
    }
}
