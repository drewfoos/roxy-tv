package tv.roxy.tv.ui.tv

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.DiscoverAlbumPage
import tv.roxy.tv.api.DiscoverArtistPage
import tv.roxy.tv.api.DiscoverCalls
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverFound
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverGets
import tv.roxy.tv.api.DiscoverNamed
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.DiscoverSimilar
import tv.roxy.tv.api.DiscoverSource
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Discover
import tv.roxy.tv.music.DiscoverRows
import tv.roxy.tv.music.Gets
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost

/**
 * Music Discover on the TV (ui/tv/TvMusic.kt): one more way of looking at the music, whose
 * tiles are songs the library does not have. OK gets one; the tile says how its get stands
 * and becomes the library's song when it arrives; Hold OK brings its menu; and the remote's
 * focus stays on the tile through all of it, and goes to its neighbour when the tile goes.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMusicDiscoverTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(n: String) = MusicTrack(id = "t-$n", title = "Song $n", artist = "Kite", durationMs = 180_000)
    private fun card(n: String, why: String? = "like Europapa", kind: String = "song") = DiscoverCard(kind = kind, ref = "s-$n", key = "k-$n", title = "Song $n", artists = listOf(DiscoverNamed("Kite", "a-kite")), art = "p-$n", why = why)
    private fun get(card: DiscoverCard, state: String, progress: Double? = null, reason: String? = null, track: MusicTrack? = null) =
        DiscoverGet(id = "g-" + card.key, ref = card.ref, key = card.key, title = card.title, artist = card.credit, state = state, progress = progress, reason = reason, track = track, trackId = track?.id)
    private val a = card("a"); private val b = card("b"); private val c = card("c")

    private val asked = ArrayList<String>()
    private val server = object : DiscoverCalls {
        // (The rows come with the profile's gets, as the server sends them: here, the ones the store has.)
        override suspend fun discover() = DiscoverPage(source = DiscoverSource(canGet = true), gets = store.gets.now.value.list)
        override suspend fun discoverSearch(words: String) = DiscoverFound()
        override suspend fun discoverArtist(ref: String) = DiscoverArtistPage()
        override suspend fun discoverAlbum(ref: String) = DiscoverAlbumPage()
        override suspend fun discoverSimilar(ref: String) = DiscoverSimilar()
        override suspend fun discoverGets() = DiscoverGets()
        override suspend fun discoverGet(card: DiscoverCard): DiscoverGet { asked += "get " + card.ref; return get(card, GetState.QUEUED) }
        override suspend fun discoverGiveUp(id: String) { asked += "giveup $id" }
        override suspend fun discoverHide(card: DiscoverCard, undo: Boolean) { asked += "hide " + card.title }
    }
    private var ticks = 0L
    private val store: Discover = Discover(scope, server) { ++ticks }
    private val sheet = SheetHost()
    private val did = ArrayList<String>()
    private val player = PlayerHands(play = { l, i, _ -> did += "play " + l.joinToString(",") { it.id } + " from " + i })
    private val discover = TvDiscover(store, sheet, scope)
    private val hands = TvMusicHands(player, menus = null, sheet = sheet, hearts = null, discover = discover)
    private fun page(vararg cards: DiscoverCard, making: Boolean = false) = DiscoverPage(source = DiscoverSource(canGet = true), making = making, rows = listOf(MusicDiscoverRow("history", "From your history", cards.toList())))
    private fun tiles(vararg cards: DiscoverCard) = (discoverShelf(DiscoverRows.State(page(*cards)), store.gets.now.value, store.hidden::has) as Shown.Ready).data

    // ---- the list, the shelf and its tiles

    @Test fun theListHasDiscoverOnlyOnAServerWithAMusicSource() {
        val genres = listOf(MusicGenre("Rock", trackCount = 40))
        assertEquals(listOf("search", "played", "added", "most", "songs", "albums", "artists", "playlists", "genre:Rock"), shelves(genres).map { it.key })
        val with = shelves(genres, discover = true)
        assertEquals("one more way of looking, after what was played and before the library's own lists", listOf("search", "played", "added", "most", DISCOVER_SHELF, "songs", "albums", "artists", "playlists", "genre:Rock"), with.map { it.key })
        assertEquals("Discover", with[4].label)
        // The source is taken away while the page is on its shelf: the page is on the library's first shelf, not on one that is gone.
        assertEquals(listOf("played", DISCOVER_SHELF, "albums", "albums"), listOf(shelfShown(DISCOVER_SHELF, discover = false), shelfShown(DISCOVER_SHELF, discover = true), shelfShown("albums", discover = false), shelfShown("albums", discover = true)))
    }

    @Test fun theShelfHoldsTheSongsOfEveryRowEachOnce() {
        val p = DiscoverPage(rows = listOf(
            MusicDiscoverRow("history", "From your history", listOf(a, b)), MusicDiscoverRow("because:t1", "Because you listened to X", listOf(b.copy(ref = "another-ref"), c)),
            MusicDiscoverRow("more", "More", listOf(card("album", kind = "album"))), MusicDiscoverRow("like:x", "Like", listOf(card("artist", kind = "artist"))),
        ))
        val t = discoverTiles(p)
        assertEquals("songs only (an album and an artist have no page on the TV), a song suggested twice once", listOf("discover:k-a", "discover:k-b", "discover:k-c"), t.map { it.key })
        assertEquals(listOf("Song a", "Kite", "p-a", "like Europapa", false), t[0].let { listOf(it.title, it.line, it.art, it.note, it.noted) })
        assertNull("no song of the library yet", t[0].track)
        assertEquals("a suggestion with no reason given keeps the note's place", "", suggestionTile(card("x", why = null)).note)
    }

    @Test fun aTileSaysHowItsGetStandsAndIsTheLibrarysSongOnceItArrived() {
        val tile = suggestionTile(a)
        fun now(vararg gets: DiscoverGet) = tileNow(tile, Gets.Now(gets.toList(), read = true))
        assertEquals("not asked for: why it is suggested", listOf("like Europapa", false), now().let { listOf(it.note, it.noted) })
        assertEquals(listOf("Getting…", true), now(get(a, GetState.QUEUED)).let { listOf(it.note, it.noted) })
        assertEquals("Getting…", now(get(a, GetState.FETCHING)).note)
        assertEquals("Getting… 40%", now(get(a, GetState.FETCHING, progress = 0.4)).note)
        assertEquals("Later", now(get(a, GetState.LATER)).note)
        assertEquals("Not found", now(get(a, GetState.FAILED, reason = "not_found")).note)
        assertNull(now(get(a, GetState.FAILED)).track)
        val arrived = now(get(a, GetState.DONE, track = song("a")))
        assertEquals(listOf("t-a", "In your library", true), listOf(arrived.track?.id, arrived.note, arrived.noted))
        assertEquals("the same tile, so the focus stays on it", tile.key, arrived.key)
        assertEquals("a tile that is no suggestion is as it is", songTile(song("x")), tileNow(songTile(song("x")), Gets.Now(listOf(get(a, GetState.QUEUED)), read = true)))
    }

    @Test fun whatTheShelfShowsWhileItIsReadMadeOrEmpty() {
        val none = Gets.Now()
        assertEquals(Shown.Reading, discoverShelf(DiscoverRows.State(), none, { false }))
        assertEquals(Shown.Failed("Can't reach Roxy right now."), discoverShelf(DiscoverRows.State(failed = "Can't reach Roxy right now."), none, { false }))
        assertEquals("still being made, with nothing to show yet", Shown.Reading, discoverShelf(DiscoverRows.State(page(making = true)), none, { false }))
        assertEquals("made, and nothing to suggest", Shown.Ready(emptyList<MusicTile>()), discoverShelf(DiscoverRows.State(page()), none, { false }))
        assertEquals("what is there shows while more is being made", listOf("discover:k-a"), (discoverShelf(DiscoverRows.State(page(a, making = true)), none, { false }) as Shown.Ready).data.map { it.key })
        assertEquals("what was hidden here is left out", listOf("discover:k-a", "discover:k-c"), (discoverShelf(DiscoverRows.State(page(a, b, c)), none, { it.key == "k-b" }) as Shown.Ready).data.map { it.key })
        assertEquals("Nothing to suggest yet. Suggestions are made from what you listen to.", emptyShelfSays(DISCOVER_SHELF))
    }

    // ---- OK and Hold OK

    @Test fun okOnASuggestionGetsItAndOnOneBeingGotBringsItsMenu() {
        pressTile(tiles(a, b), tiles(a, b)[0], NowPlaying(), hands)
        assertEquals(listOf("get s-a"), asked)
        assertEquals("Getting…", tiles(a, b)[0].note)
        assertNull(sheet.ask)
        // Being got: there is nothing to ask for again. OK brings its menu, where it can be stopped.
        pressTile(tiles(a, b), tiles(a, b)[0], NowPlaying(), hands)
        assertEquals(listOf("get s-a"), asked)
        assertEquals(listOf("Stop getting it", "Not interested"), sheet.ask?.entries?.map { it.label })
        sheet.ask!!.entries.first().onSelect()
        assertEquals(listOf("get s-a", "giveup g-k-a"), asked)
        assertEquals("like Europapa", tiles(a, b)[0].note)
        // One that failed: OK tries again.
        store.gets.seen(listOf(get(a, GetState.FAILED, reason = "not_found")), null, ++ticks)
        assertEquals("Not found", tiles(a, b)[0].note)
        pressTile(tiles(a, b), tiles(a, b)[0], NowPlaying(), hands)
        assertEquals("get s-a", asked.last())
        assertEquals(3, asked.size)
    }

    @Test fun okOnASongThatArrivedPlaysItAmongTheOnesThatArrived() {
        store.gets.seen(listOf(get(a, GetState.DONE, track = song("a")), get(c, GetState.FOUND, track = song("c"))), null, ++ticks)
        val t = tiles(a, b, c)
        pressTile(t, t[2], NowPlaying(), hands)
        assertEquals("the songs among the tiles are the queue: a suggestion that has not arrived is no song", listOf("play t-a,t-c from 1"), did)
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun holdingOkOnASuggestionBringsItsMenuWithoutPagesToGoTo() {
        holdTile(tiles(a, b)[1], hands)
        assertEquals("Song b", sheet.ask?.title)
        assertEquals("the TV has no pages for an artist or an album at the source", listOf("Get", "Not interested"), sheet.ask?.entries?.map { it.label })
        sheet.ask!!.entries.last().onSelect()
        assertEquals(listOf("hide Song b"), asked)
        assertEquals("gone from the shelf at once", listOf("discover:k-a"), tiles(a, b).map { it.key })
        sheet.close()
        holdTile(tiles(a)[0], hands)
        sheet.ask!!.entries.first().onSelect()
        assertEquals("get s-a", asked.last())
    }

    // ---- where the remote's focus goes

    @Test fun whenTheFocusedTileGoesTheFocusGoesToTheTileInItsPlace() {
        val was = listOf(suggestionTile(a), suggestionTile(b), suggestionTile(c))
        fun after(now: List<MusicTile>, focused: String?) = tileAfter(was, now, focused)?.key
        assertEquals("the tile that takes its place", "discover:k-c", after(listOf(was[0], was[2]), "discover:k-b"))
        assertEquals("the last one goes: the one that is last then", "discover:k-b", after(listOf(was[0], was[1]), "discover:k-c"))
        assertEquals("the first one goes", "discover:k-b", after(listOf(was[1], was[2]), "discover:k-a"))
        assertNull("the focused tile stays (another one goes)", after(listOf(was[0], was[1]), "discover:k-a"))
        assertNull("no tile is left: the focus goes back to the list", after(emptyList(), "discover:k-b"))
        assertNull("the focus is not in the grid", after(listOf(was[0]), null))
        // Its place among the tiles that stay, when more than one goes at once.
        assertEquals("discover:k-c", after(listOf(was[2]), "discover:k-b"))
    }

    private fun press(keys: List<Key>) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle() } }

    @Test fun theRemoteGetsASuggestionAndTheFocusStaysOnItsTileAndMovesOnWhenTheTileGoes() {
        var selected by mutableStateOf("played")
        val rows = DiscoverRows.State(page(a, b, c))
        compose.setContent {
            val gets by store.gets.now.collectAsState()
            val gone by store.hidden.version.collectAsState()
            val state = if (selected == DISCOVER_SHELF) androidx.compose.runtime.remember(gets, gone) { discoverShelf(rows, gets, store.hidden::has) } else Shown.Ready(emptyList())
            TvMusicLibraryBody(shelves(emptyList(), discover = true), selected, state, NowPlaying(), hands, onShelf = { selected = it }, onRetry = {})
        }
        compose.waitForIdle()
        // Into the list (its first row), then down it to Discover: the list is walked with the remote.
        press(listOf(Key.DirectionDown))
        var guard = 0
        while (selected != DISCOVER_SHELF && guard++ < 8) press(listOf(Key.DirectionDown))
        assertEquals(DISCOVER_SHELF, selected)
        compose.onAllNodes(hasTestTag("music-tile")).assertCountEquals(3)
        // Right: onto the first tile. OK gets it; the tile says so, and the focus has not moved.
        press(listOf(Key.DirectionRight, Key.DirectionCenter))
        assertEquals(listOf("get s-a"), asked)
        compose.onNodeWithText("Getting…").assertExists()
        // Right again is the next tile: OK there gets that one.
        press(listOf(Key.DirectionRight, Key.DirectionCenter))
        assertEquals(listOf("get s-a", "get s-b"), asked)
        // The first one arrives while the focus is on the second: nothing moves, and OK on the second is still the second's.
        store.gets.seen(listOf(get(b, GetState.QUEUED), get(a, GetState.DONE, track = song("a"))), null, ++ticks)
        Snapshot.sendApplyNotifications(); compose.waitForIdle()
        compose.onNodeWithText("In your library").assertExists()
        press(listOf(Key.DirectionCenter))
        assertEquals("the one being got: its menu", "Song b", sheet.ask?.title)
        // "Not interested": the tile goes, and the focus is on the tile that took its place (OK gets that one).
        sheet.ask!!.entries.first { it.label == "Not interested" }.onSelect()
        sheet.close()
        Snapshot.sendApplyNotifications(); compose.waitForIdle()
        compose.onAllNodes(hasTestTag("music-tile")).assertCountEquals(2)
        press(listOf(Key.DirectionCenter))
        assertEquals("OK is on the third song's tile, not nowhere", "get s-c", asked.last())
        // Left is the song that arrived: OK plays it.
        press(listOf(Key.DirectionLeft, Key.DirectionCenter))
        assertEquals(listOf("play t-a from 0"), did)
    }

    @Test fun theShelfDrawsEachTilesNoteAndSaysWhatItIsDoingWhenItHasNone() {
        var state by mutableStateOf<Shown<List<MusicTile>>>(Shown.Reading)
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicLibraryBody(shelves(emptyList(), discover = true), DISCOVER_SHELF, state, NowPlaying(), hands, onShelf = {}, onRetry = {}) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Looking for songs you do not have yet…").assertExists()
        store.gets.seen(listOf(get(b, GetState.FETCHING, progress = 0.4)), null, ++ticks)
        state = Shown.Ready(tiles(a, b))
        Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(300)
        compose.onAllNodes(hasTestTag("tile-note"), useUnmergedTree = true).assertCountEquals(2)
        assertTrue(compose.onAllNodes(hasText("like Europapa"), useUnmergedTree = true).fetchSemanticsNodes().size == 1)
        compose.onNodeWithText("Getting… 40%", useUnmergedTree = true).assertExists()
        state = Shown.Ready(emptyList())
        Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Nothing to suggest yet. Suggestions are made from what you listen to.").assertExists()
        // A tile of the library has no note under it: a shelf of the library's own is as it was.
        state = Shown.Ready(listOf(songTile(song("x"))))
        Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(300)
        compose.onAllNodes(hasTestTag("tile-note"), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("music-tiles").assertExists()
    }
}
