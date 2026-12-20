package tv.roxy.tv.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.DiscoverAlbumPage
import tv.roxy.tv.api.DiscoverArtistPage
import tv.roxy.tv.api.DiscoverCalls
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverFound
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverGets
import tv.roxy.tv.api.DiscoverLimits
import tv.roxy.tv.api.DiscoverNamed
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.DiscoverSimilar
import tv.roxy.tv.api.DiscoverSource
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.MusicTrack
import java.io.IOException

/**
 * Music Discover as the app keeps it (the web's rules: apps/web/src/music/gets.ts,
 * hidden.ts, pages/MusicDiscover.tsx): the server is asked how the gets stand only while
 * one moves, an arrival is said once, a press here wins over an answer asked for before
 * it, what was hidden is gone at once and the rows are filled up after it, and the rows
 * are asked for again only while the server is still making them and somebody looks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverTest {
    private var ticks = 0L
    private val tick: () -> Long = { ++ticks }
    private val said = ArrayList<DiscoverSaid>()
    private fun words() = said.map { it.text }

    private fun song(n: String) = MusicTrack(id = "t-$n", title = "Song $n", artist = "Kite")
    private fun card(n: String, get: DiscoverGet? = null, kind: String = "song") =
        DiscoverCard(kind = kind, ref = "s-$n", key = "k-$n", title = "Song $n", artists = listOf(DiscoverNamed("Kite", "a-kite")), get = get)
    private fun get(n: String, state: String, id: String = "g-$n", track: MusicTrack? = null, message: String? = null) =
        DiscoverGet(id = id, ref = "s-$n", key = "k-$n", title = "Song $n", artist = "Kite", state = state, track = track, trackId = track?.id, message = message)

    /** The server: what it was asked, in order, and what it answers. [hold]: an answer it has not given yet. */
    private inner class Server : DiscoverCalls {
        val asked = ArrayList<String>()
        var gets: List<DiscoverGet> = emptyList()
        var limits: DiscoverLimits? = DiscoverLimits(atOnce = 3, perDay = 50, underWay = 0, today = 0)
        var page = DiscoverPage(source = DiscoverSource(canGet = true, canSearch = true))
        var fails: Map<String, Exception> = emptyMap()
        var hold: CompletableDeferred<Unit>? = null

        /** What the next asking for a song is answered with (null: the song, queued). */
        var got: DiscoverGet? = null
        private suspend fun call(name: String, what: String = name) {
            asked += what
            hold?.await()
            fails[name]?.let { throw it }
        }
        fun count(what: String) = asked.count { it == what }
        override suspend fun discover(): DiscoverPage { call("rows"); return page }
        override suspend fun discoverSearch(words: String) = DiscoverFound()
        override suspend fun discoverArtist(ref: String) = DiscoverArtistPage()
        override suspend fun discoverAlbum(ref: String) = DiscoverAlbumPage()
        override suspend fun discoverSimilar(ref: String) = DiscoverSimilar()
        override suspend fun discoverGets(): DiscoverGets { val now = gets; call("gets"); return DiscoverGets(now, limits) }
        override suspend fun discoverGet(card: DiscoverCard): DiscoverGet {
            call("get", "get " + card.ref)
            return got ?: DiscoverGet(id = "g-" + card.ref.removePrefix("s-"), ref = card.ref, key = card.key, title = card.title, artist = card.credit, state = GetState.QUEUED)
        }
        override suspend fun discoverGiveUp(id: String) = call("giveup", "giveup $id")
        override suspend fun discoverHide(card: DiscoverCard, undo: Boolean) = call(if (undo) "show" else "hide", (if (undo) "show " else "hide ") + card.kind + " " + card.title)
    }

    private val server = Server()
    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }
    private fun TestScope.gets() = Gets(backgroundScope, server, tick).also { it.say = { s -> said += s } }

    // ---- the gets

    @Test fun whenTheGetsAreAskedAboutGoesByWhatIsUnderWay() {
        assertEquals("nothing under way: not at all", 0L, pollAfter(emptyList()))
        assertEquals(0L, pollAfter(listOf(get("a", GetState.DONE), get("b", GetState.FAILED), get("c", GetState.FOUND))))
        assertEquals(GETS_POLL_MS, pollAfter(listOf(get("a", GetState.QUEUED))))
        assertEquals(GETS_POLL_MS, pollAfter(listOf(get("a", GetState.DONE), get("b", GetState.FETCHING))))
        assertEquals("the source holds every one of them back: once a minute", GETS_LATER_MS, pollAfter(listOf(get("a", GetState.LATER), get("b", GetState.FAILED))))
        assertEquals("one that is waiting among them: every few seconds", GETS_POLL_MS, pollAfter(listOf(get("a", GetState.LATER), get("b", GetState.QUEUED))))
        assertEquals(listOf(4_000L, 60_000L), listOf(GETS_POLL_MS, GETS_LATER_MS))
    }

    @Test fun theServerIsAskedOnlyWhileAGetMoves() = runTest {
        val gets = gets()
        pass(10 * 60_000)
        assertEquals("with nothing asked for, nothing is asked about", emptyList<String>(), server.asked)
        assertTrue(gets.ask(card("a")))
        assertEquals(listOf("get s-a"), server.asked)
        assertEquals(listOf(GetState.QUEUED), gets.now.value.list.map { it.state })
        server.gets = listOf(get("a", GetState.FETCHING))
        pass(GETS_POLL_MS - 1)
        assertEquals("not before its turn", 0, server.count("gets"))
        pass(1)
        assertEquals(1, server.count("gets"))
        assertEquals(GetState.FETCHING, gets.now.value.list.single().state)
        // The source holds it back: once a minute from then on.
        server.gets = listOf(get("a", GetState.LATER))
        pass(GETS_POLL_MS)
        assertEquals(2, server.count("gets"))
        pass(GETS_LATER_MS - 1)
        assertEquals(2, server.count("gets"))
        // It arrived: said, and nothing more is asked.
        server.gets = listOf(get("a", GetState.DONE, track = song("a")))
        pass(1)
        assertEquals(3, server.count("gets"))
        pass(60 * 60_000)
        assertEquals("nothing moves any more: nobody is asked", 3, server.count("gets"))
    }

    @Test fun anArrivalIsSaidOnceWithTheSongToPlay() = runTest {
        val gets = gets()
        gets.ask(card("a"))
        assertEquals("asking says nothing: the card shows it", emptyList<String>(), words())
        server.gets = listOf(get("a", GetState.DONE, track = song("a")))
        pass(GETS_POLL_MS)
        assertEquals(listOf("Song a is in your library"), words())
        assertEquals("the library's own song, for Play", "t-a", said.single().play?.id)
        assertEquals("what shows the library reads itself again", 1, gets.arrivals.value)
        // The same list read again (a page's answer brings it): old news.
        gets.seen(server.gets, null, tick())
        gets.refresh()
        runCurrent()
        assertEquals(1, said.size)
        assertEquals(1, gets.arrivals.value)
        // A song asked for that the server answers as there already (the library came to have it): the card shows it, and
        // nothing was waited for, so nothing is said.
        server.got = get("b", GetState.FOUND, track = song("b"))
        assertTrue(gets.ask(card("b")))
        assertEquals(1, said.size)
        assertEquals(1, gets.arrivals.value)
    }

    @Test fun aGetThatEndedBeforeTheAppKnewOfItIsNotSaid() = runTest {
        val gets = gets()
        gets.seen(listOf(get("a", GetState.DONE, track = song("a")), get("b", GetState.FAILED, message = "The source could not find this song.")), null, tick())
        assertEquals(emptyList<String>(), words())
        assertEquals(0, gets.arrivals.value)
        pass(10 * 60_000)
        assertEquals("and nothing is asked about a list that does not move", emptyList<String>(), server.asked)
    }

    @Test fun aGetSeenUnderWayIsWaitedForAndItsFailingSaidWithTheReason() = runTest {
        // Asked for before the app was started (or on another device): the rows' answer brings it, and its ending is said here.
        val gets = gets()
        gets.seen(listOf(get("a", GetState.FETCHING), get("b", GetState.QUEUED)), null, tick())
        server.gets = listOf(get("a", GetState.FAILED, message = "The source could not find this song."), get("b", GetState.FAILED))
        pass(GETS_POLL_MS)
        assertEquals(listOf("Song a: The source could not find this song.", "Song b could not be fetched"), words())
        assertNull("nothing to play", said.first().play)
        assertEquals(0, gets.arrivals.value)
    }

    @Test fun aRefusedAskingIsSaidInTheServersWordsAndTheListReadAgain() = runTest {
        val gets = gets()
        var stale = 0
        gets.stale = { stale++ }
        server.fails = mapOf("get" to ApiException(429, "3 songs are being fetched for you already. Wait for one to arrive.", "too_many_gets"))
        assertFalse(gets.ask(card("a")))
        runCurrent()
        assertEquals(listOf("3 songs are being fetched for you already. Wait for one to arrive."), words())
        assertEquals("the list as the server has it says the rest", listOf("get s-a", "gets"), server.asked)
        assertEquals("and the rows are no longer what they were", 1, stale)
        assertEquals(emptyList<DiscoverGet>(), gets.now.value.list)
        // No answer at all: our own words, and nothing to read again.
        said.clear(); server.asked.clear()
        server.fails = mapOf("get" to IOException("failed to connect to /10.0.0.5 (port 8096)"))
        assertFalse(gets.ask(card("a")))
        runCurrent()
        assertEquals(listOf("That song could not be asked for"), words())
        assertEquals(listOf("get s-a"), server.asked)
        assertEquals(1, stale)
        // Something else answered in the server's place (a proxy's page): its text is not for people.
        said.clear()
        server.fails = mapOf("get" to ApiException(502, "HTTP 502 POST /v1/music/discover/gets: <html>Bad Gateway</html>"))
        assertFalse(gets.ask(card("a")))
        assertEquals(listOf("That song could not be asked for"), words())
    }

    @Test fun anAnswerAskedForBeforeAPressIsTheOlderWord() = runTest {
        val gets = gets()
        gets.seen(listOf(get("b", GetState.FETCHING)), null, tick())
        // Its turn comes: the server is asked, and takes its time.
        server.gets = listOf(get("b", GetState.FETCHING))
        val held = CompletableDeferred<Unit>()
        server.hold = held
        pass(GETS_POLL_MS)
        assertEquals(listOf("gets"), server.asked)
        // Meanwhile a song is asked for here.
        server.hold = null
        assertTrue(gets.ask(card("a")))
        assertEquals(listOf("k-a", "k-b"), gets.now.value.list.map { it.key })
        // The old answer comes: it knows nothing of the press, and is left.
        held.complete(Unit)
        runCurrent()
        assertEquals("the song just asked for is still on the list", listOf("k-a", "k-b"), gets.now.value.list.map { it.key })
        // And the server is asked again in its turn.
        server.gets = listOf(get("a", GetState.FETCHING), get("b", GetState.FETCHING))
        pass(GETS_POLL_MS)
        assertEquals(2, server.count("gets"))
        assertEquals(listOf(GetState.FETCHING, GetState.FETCHING), gets.now.value.list.map { it.state })
        // The same holds for a page's answer asked for before a press.
        val asked = tick()
        gets.ask(card("c"))
        gets.seen(listOf(get("b", GetState.FETCHING)), null, asked)
        assertEquals(listOf("k-c", "k-a", "k-b"), gets.now.value.list.map { it.key })
    }

    @Test fun aGetIsTakenOffTheListAndOneAlreadyGoneIsAsGoodAsTakenOff() = runTest {
        val gets = gets()
        gets.ask(card("a")); gets.ask(card("b"))
        val a = gets.now.value.list.first { it.key == "k-a" }
        assertTrue(gets.giveUp(a))
        assertEquals("giveup g-a", server.asked.last())
        assertEquals(listOf("k-b"), gets.now.value.list.map { it.key })
        // Given up: its ending is not waited for any more.
        server.gets = listOf(get("b", GetState.QUEUED), get("a", GetState.FAILED))
        pass(GETS_POLL_MS)
        assertEquals(emptyList<String>(), words())
        // Not there any more (taken off on another device): as good as taken off.
        val b = gets.now.value.list.first { it.key == "k-b" }
        server.fails = mapOf("giveup" to ApiException(404, "No such request.", "not_found"))
        assertTrue(gets.giveUp(b))
        assertFalse(gets.now.value.list.any { it.key == "k-b" })
        assertEquals(emptyList<String>(), words())
        // The server away: it stays, and that is said.
        gets.ask(card("c"))
        server.fails = mapOf("giveup" to IOException("no route"))
        assertFalse(gets.giveUp(gets.now.value.list.first { it.key == "k-c" }))
        assertTrue(gets.now.value.list.any { it.key == "k-c" })
        assertEquals(listOf("That could not be taken off the list"), words())
    }

    @Test fun aSongAskedForAgainAfterItFailedHasItsNewGet() = runTest {
        val gets = gets()
        gets.seen(listOf(get("a", GetState.FAILED, id = "g1"), get("b", GetState.FAILED, id = "g7")), null, tick())
        server.got = get("a", GetState.QUEUED, id = "g2")
        assertTrue(gets.ask(card("a")))
        assertEquals("the failed get of that song gave way; another song's stays", listOf("g2", "g7"), gets.now.value.list.map { it.id })
        assertEquals("g2", gets.now.value.of(card("a"))?.id)
        // The newest of two gets of one song is the song's (the list is the newest first).
        gets.seen(listOf(get("a", GetState.FETCHING, id = "g3"), get("a", GetState.FAILED, id = "g1")), null, tick())
        assertEquals("g3", gets.now.value.of(card("a"))?.id)
        assertEquals("what a page lists: under way, or failed", listOf("g3", "g1"), gets.now.value.open.map { it.id })
    }

    @Test fun aCardGoesByItsOwnGetUntilTheListWasReadAndByTheListFromThenOn() = runTest {
        val gets = gets()
        val with = card("a", get = get("a", GetState.FETCHING))
        assertFalse(gets.now.value.read)
        assertEquals("the card's own word", GetState.FETCHING, gets.now.value.of(with)?.state)
        assertNull(gets.now.value.of(card("b")))
        // The list was read, and has no get of that song (it was taken off elsewhere): the card has none.
        gets.seen(listOf(get("b", GetState.QUEUED)), DiscoverLimits(3, 50, 1, 4), tick())
        assertTrue(gets.now.value.read)
        assertNull(gets.now.value.of(with))
        assertEquals(GetState.QUEUED, gets.now.value.of(card("b"))?.state)
        assertEquals(DiscoverLimits(3, 50, 1, 4), gets.now.value.limits)
        // A get that stands as it stood stays the same object: whoever draws it need not draw it again.
        val before = gets.now.value.list.single()
        gets.seen(listOf(get("b", GetState.QUEUED)), null, tick())
        assertSame(before, gets.now.value.list.single())
        assertEquals("limits the answer did not bring stay", DiscoverLimits(3, 50, 1, 4), gets.now.value.limits)
    }

    @Test fun aPageWithoutTheListHasItReadOnce() = runTest {
        val gets = gets()
        gets.want(); gets.want()
        runCurrent()
        assertEquals(listOf("gets"), server.asked)
        gets.want()
        runCurrent()
        assertEquals("read: not asked for again", listOf("gets"), server.asked)
    }

    @Test fun outOfSightNothingIsAskedAndBackInSightAtOnce() = runTest {
        val gets = gets()
        gets.ask(card("a"))
        gets.looking(false)
        pass(10 * 60_000)
        assertEquals("the app is not looked at: nobody is asked", 0, server.count("gets"))
        // (An answer that was on its way when the app was left brings the list: it starts no asking either.)
        gets.seen(listOf(get("a", GetState.QUEUED)), null, tick())
        pass(10 * 60_000)
        assertEquals(0, server.count("gets"))
        server.gets = listOf(get("a", GetState.DONE, track = song("a")))
        gets.looking(true)
        runCurrent()
        assertEquals("back: asked at once, not after another wait", 1, server.count("gets"))
        assertEquals(listOf("Song a is in your library"), words())
        // With nothing under way, coming back asks nothing.
        gets.looking(false); gets.looking(true)
        runCurrent()
        assertEquals(1, server.count("gets"))
    }

    @Test fun whenTheServerDoesNotAnswerItIsAskedAgainInAWhileAndNotWhenThereIsNoSource() = runTest {
        val gets = gets()
        gets.ask(card("a"))
        server.fails = mapOf("gets" to IOException("no route"))
        pass(GETS_POLL_MS)
        assertEquals(1, server.count("gets"))
        pass(GETS_RETRY_MS - 1)
        assertEquals(1, server.count("gets"))
        pass(1)
        assertEquals("asked again after a while, as long as something is under way", 2, server.count("gets"))
        assertEquals("what was known stays", listOf(GetState.QUEUED), gets.now.value.list.map { it.state })
        // No source any more: there is nothing to ask about.
        server.fails = mapOf("gets" to ApiException(404, "No music source is set up on this server.", "no_source"))
        pass(GETS_RETRY_MS)
        assertEquals(3, server.count("gets"))
        pass(60 * 60_000)
        assertEquals(3, server.count("gets"))
    }

    @Test fun anotherProfileHasNoneOfTheFirstOnesGets() = runTest {
        val gets = gets()
        gets.ask(card("a"))
        // An answer is on its way when the profile changes.
        server.gets = listOf(get("a", GetState.DONE, track = song("a")))
        val held = CompletableDeferred<Unit>()
        server.hold = held
        pass(GETS_POLL_MS)
        gets.forget()
        server.hold = null
        held.complete(Unit)
        runCurrent()
        assertEquals("the first one's answer is not the second one's list", emptyList<DiscoverGet>(), gets.now.value.list)
        assertFalse(gets.now.value.read)
        assertEquals("nor is the first one's song said to the second", emptyList<String>(), words())
        pass(60 * 60_000)
        assertEquals("and nothing of the first one's is asked about any more", 1, server.count("gets"))
        // An asking that was on its way is not the new profile's either.
        val waits = CompletableDeferred<Unit>()
        server.hold = waits
        var took: Boolean? = null
        backgroundScope.launch { took = gets.ask(card("b")) }
        runCurrent()
        gets.forget()
        waits.complete(Unit)
        runCurrent()
        assertEquals(false, took)
        assertEquals(emptyList<DiscoverGet>(), gets.now.value.list)
    }

    @Test fun whatAnEndingIsToldAs() {
        assertEquals("Song a is in your library", endedWords(get("a", GetState.FOUND, track = song("a")))?.text)
        assertNull("an arrival without its song has nothing to play, and is not said", endedWords(get("a", GetState.DONE)))
        assertNull(endedWords(get("a", GetState.FETCHING)))
        assertEquals("Song a could not be fetched", endedWords(get("a", GetState.FAILED, message = " "))?.text)
        // The server's own words where it named the refusal; ours where it did not, or nobody answered.
        assertEquals("That is 50 songs within a day. More tomorrow.", refusedWords(ApiException(429, "That is 50 songs within a day. More tomorrow.", "too_many_gets"), "ours"))
        assertEquals("ours", refusedWords(ApiException(500, "HTTP 500 POST /x: boom"), "ours"))
        assertEquals("ours", refusedWords(IOException("timeout"), "ours"))
    }

    // ---- not interested

    @Test fun whatWasHiddenIsGoneAtOnceAndCanBeTakenBack() = runTest {
        val hidden = Hidden(backgroundScope, server).also { it.say = { s -> said += s } }
        var saved = 0
        hidden.saved = { saved++ }
        val a = card("a")
        val held = CompletableDeferred<Unit>()
        server.hold = held
        hidden.hide(a)
        assertTrue("gone before the server has said anything", hidden.has(a))
        assertEquals(1, hidden.version.value)
        assertEquals(listOf(card("b")), hidden.shown(listOf(a, card("b"))))
        runCurrent()
        assertEquals(emptyList<String>(), words())
        assertEquals("the rows are not read again before the server has it", 0, saved)
        held.complete(Unit); server.hold = null
        runCurrent()
        assertEquals(listOf("hide song Song a"), server.asked)
        assertEquals(1, saved)
        assertEquals(listOf("“Song a” will not be suggested again"), words())
        // The words offer to take it back.
        said.single().undo!!.invoke()
        runCurrent()
        assertEquals("show song Song a", server.asked.last())
        assertFalse(hidden.has(a))
        assertEquals(2, hidden.version.value)
        assertEquals("shown again: the rows are read again too", 2, saved)
        // An artist is named without quotes; an album of the same key as a song is another thing.
        said.clear()
        val artist = DiscoverCard(kind = "artist", ref = "a-kite", key = "k-a", title = "Kite")
        hidden.hide(artist)
        runCurrent()
        assertEquals(listOf("Kite will not be suggested again"), words())
        assertFalse("a song of the same key is not hidden with it", hidden.has(a))
        hidden.forget()
        assertFalse(hidden.has(artist))
    }

    @Test fun aHidingThatWasNotSavedIsPutBackAndSaid() = runTest {
        val hidden = Hidden(backgroundScope, server).also { it.say = { s -> said += s } }
        var saved = 0
        hidden.saved = { saved++ }
        server.fails = mapOf("hide" to IOException("no route"))
        hidden.hide(card("a"))
        runCurrent()
        assertFalse(hidden.has(card("a")))
        assertEquals(listOf("That could not be saved"), words())
        assertNull(said.single().undo)
        assertEquals(0, saved)
        said.clear()
        server.fails = mapOf("hide" to ApiException(409, "That is as many suggestions as can be hidden.", "too_many_hidden"))
        hidden.hide(card("a"))
        runCurrent()
        assertEquals("the server's own words where it named the refusal", listOf("That is as many suggestions as can be hidden."), words())
        // A taking back that was not saved leaves it hidden.
        server.fails = emptyMap(); said.clear()
        hidden.hide(card("b"))
        runCurrent()
        server.fails = mapOf("show" to IOException("no route"))
        said.single().undo!!.invoke()
        runCurrent()
        assertTrue(hidden.has(card("b")))
        assertEquals("That could not be taken back", words().last())
    }

    // ---- the rows

    private fun row(key: String, vararg cards: DiscoverCard) = MusicDiscoverRow(key, "Row $key", cards.toList())

    @Test fun theRowsAreReadAndTheirGetsHandedToTheOneStore() = runTest {
        val gets = gets()
        val rows = DiscoverRows(backgroundScope, server, gets, tick) { true }
        assertEquals(DiscoverRows.State(), rows.state.value)
        server.page = DiscoverPage(rows = listOf(row("history", card("a"))), gets = listOf(get("b", GetState.FETCHING)), limits = DiscoverLimits(3, 50, 1, 2))
        rows.want()
        assertTrue(rows.state.value.reading)
        runCurrent()
        assertEquals(listOf("history"), rows.state.value.page?.rows?.map { it.key })
        assertFalse(rows.state.value.reading)
        assertEquals("every card reads the gets from the one store", listOf("k-b"), gets.now.value.list.map { it.key })
        assertEquals(DiscoverLimits(3, 50, 1, 2), gets.now.value.limits)
        assertTrue(gets.now.value.read)
        pass(ROWS_POLL_MS * 5)
        assertEquals("made already: not asked for again by itself", 1, server.count("rows"))
    }

    @Test fun whileTheServerIsStillMakingRowsItIsAskedAgainForAsLongAsSomebodyLooks() = runTest {
        var watched = true
        val rows = DiscoverRows(backgroundScope, server, gets(), tick) { watched }
        server.page = DiscoverPage(making = true)
        rows.want()
        runCurrent()
        assertEquals(1, server.count("rows"))
        pass(ROWS_POLL_MS - 1)
        assertEquals(1, server.count("rows"))
        pass(1)
        assertEquals(2, server.count("rows"))
        // Nobody looks any more: not asked.
        watched = false
        pass(ROWS_POLL_MS * 10)
        assertEquals(2, server.count("rows"))
        // A page that shows them comes to the front: asked, and again while they are being made.
        watched = true
        rows.want()
        runCurrent()
        assertEquals(3, server.count("rows"))
        server.page = DiscoverPage(making = false, rows = listOf(row("history", card("a"))))
        pass(ROWS_POLL_MS)
        assertEquals(4, server.count("rows"))
        pass(ROWS_POLL_MS * 10)
        assertEquals("they are made: no more asking", 4, server.count("rows"))
        assertEquals(2_000L, ROWS_POLL_MS)
    }

    // Found on the emulator: the throwaway server was started again, answered with no rows while it made them anew, and
    // Home's rows of Discover went and came back two seconds later (the page under them had moved meanwhile).
    @Test fun whileTheServerMakesTheRowsAgainTheRowsOfBeforeStayWhereTheyStood() = runTest {
        val rows = DiscoverRows(backgroundScope, server, gets(), tick) { true }
        server.page = DiscoverPage(rows = listOf(row("history", card("a")), row("because:x", card("b")), row("more", card("c", kind = "album"))))
        rows.read()
        runCurrent()
        // Made anew, none of them ready yet.
        server.page = DiscoverPage(making = true)
        rows.read()
        runCurrent()
        assertEquals("the rows of before stay while they are made again", listOf("history", "because:x", "more"), rows.state.value.page?.rows?.map { it.key })
        assertTrue(rows.state.value.page!!.making)
        // The first one is ready: it is the new one, in its old place; the others are still the ones of before.
        server.page = DiscoverPage(making = true, rows = listOf(row("history", card("a2")), row("like:z", card("d", kind = "artist"))))
        pass(ROWS_POLL_MS)
        assertEquals(listOf("history" to "Song a2", "because:x" to "Song b", "more" to "Song c", "like:z" to "Song d"), rows.state.value.page?.rows?.map { it.key to it.items.single().title })
        // Done making: the rows are exactly the server's (a row it no longer has is gone).
        server.page = DiscoverPage(rows = listOf(row("history", card("a2")), row("because:y", card("e"))))
        pass(ROWS_POLL_MS)
        assertEquals(listOf("history", "because:y"), rows.state.value.page?.rows?.map { it.key })
        // With no rows of before there is nothing to keep, and an answer that is not being made is taken as it is.
        val making = DiscoverPage(making = true, rows = listOf(row("history", card("a"))))
        assertEquals(making, keptWhileMaking(null, making))
        assertEquals(DiscoverPage(), keptWhileMaking(making, DiscoverPage()))
        // Another profile starts with none of the first one's rows, being made or not.
        rows.forget()
        server.page = DiscoverPage(making = true)
        rows.read()
        runCurrent()
        assertEquals(emptyList<String>(), rows.state.value.page?.rows?.map { it.key })
    }

    @Test fun rowsThatCouldNotBeReadSayWhyOnlyWhileThereAreNoneToShow() = runTest {
        val rows = DiscoverRows(backgroundScope, server, gets(), tick) { true }
        server.fails = mapOf("rows" to IOException("failed to connect"))
        rows.read()
        runCurrent()
        assertEquals(DiscoverRows.State(page = null, failed = "Can't reach Roxy right now."), rows.state.value)
        server.fails = emptyMap()
        server.page = DiscoverPage(rows = listOf(row("history", card("a"))))
        rows.read()
        runCurrent()
        assertNull(rows.state.value.failed)
        // Read again, and the server is away: the rows of before stay, and nothing is said of the failure.
        server.fails = mapOf("rows" to IOException("failed to connect"))
        rows.read()
        runCurrent()
        assertEquals(listOf("history"), rows.state.value.page?.rows?.map { it.key })
        assertNull("an old page is better than none", rows.state.value.failed)
        assertFalse(rows.state.value.reading)
    }

    @Test fun afterSomethingWasHiddenTheRowsAreReadAgainOnceTheServerHasIt() = runTest {
        val discover = Discover(backgroundScope, server, tick)
        server.page = DiscoverPage(rows = listOf(row("history", card("a"), card("b"))))
        discover.rows.want()
        runCurrent()
        server.asked.clear()
        discover.hidden.hide(card("a"))
        runCurrent()
        assertEquals("the hiding first, then the rows filled up from what is left", listOf("hide song Song a", "rows"), server.asked)
        // A read that was under way when the hiding was saved brings the older word: the rows are read once more after it.
        server.asked.clear()
        val held = CompletableDeferred<Unit>()
        server.hold = held
        discover.rows.read()
        runCurrent()
        assertEquals(listOf("rows"), server.asked)
        server.hold = null
        discover.hidden.hide(card("b"))
        runCurrent()
        assertEquals(listOf("rows", "hide song Song b"), server.asked)
        held.complete(Unit)
        runCurrent()
        assertEquals(listOf("rows", "hide song Song b", "rows"), server.asked)
        // A page that only comes to the front during a read does not ask for another.
        server.asked.clear()
        val again = CompletableDeferred<Unit>()
        server.hold = again
        discover.rows.want(); runCurrent(); discover.rows.want(); runCurrent()
        again.complete(Unit); server.hold = null
        runCurrent()
        assertEquals(listOf("rows"), server.asked)
    }

    @Test fun aRefusedAskingReadsTheRowsAgainAndAnotherProfileStartsWithNone() = runTest {
        val discover = Discover(backgroundScope, server, tick)
        discover.says { s -> said += s }
        server.page = DiscoverPage(rows = listOf(row("history", card("a"))))
        discover.rows.want()
        runCurrent()
        server.asked.clear()
        // The library has the song after all: the card is no suggestion any more.
        server.fails = mapOf("get" to ApiException(409, "That song is already in the library.", "in_library"))
        assertFalse(discover.gets.ask(card("a")))
        runCurrent()
        assertEquals(listOf("That song is already in the library."), words())
        assertEquals(setOf("get s-a", "gets", "rows"), server.asked.toSet())
        // What Discover says goes to whoever was named for it, from both stores.
        said.clear(); server.fails = emptyMap()
        discover.hidden.hide(card("a"))
        runCurrent()
        assertEquals(1, said.size)
        discover.forget()
        assertEquals(DiscoverRows.State(), discover.rows.state.value)
        assertFalse(discover.hidden.has(card("a")))
        assertFalse(discover.gets.now.value.read)
    }
}
