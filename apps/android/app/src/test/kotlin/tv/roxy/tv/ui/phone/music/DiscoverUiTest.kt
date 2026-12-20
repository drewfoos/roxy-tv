package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.DiscoverAlbumOf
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
import tv.roxy.tv.api.MusicCounts
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Discover
import tv.roxy.tv.music.DiscoverRows
import tv.roxy.tv.music.Gets
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The music side's Discover on the phone (docs/api/music-discover.md; the web's rules,
 * apps/web/src/music/DiscoverParts.tsx and pages/MusicDiscover.tsx): what a suggestion's
 * card and row show and do in each state of its get, its menus, the rows on Home, the
 * Discover page, the pages of an artist and an album at the source, and what a search
 * finds beyond the library.
 */
@RunWith(RobolectricTestRunner::class)
// A screen tall enough for a whole page: a list only makes the rows that are in view.
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class DiscoverUiTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private val utc = java.time.ZoneId.of("UTC")
    private val noon = java.time.Instant.parse("2026-12-19T12:00:00Z").toEpochMilli()

    private fun song(n: String) = MusicTrack(id = "t-$n", title = "Song $n", artist = "Kite", artistId = "ar2", durationMs = 200_000)
    private val one = DiscoverCard(
        kind = "song", ref = "s-one", key = "k-one", title = "One", artists = listOf(DiscoverNamed("Mara Voss", "a-mara"), DiscoverNamed("Kite")),
        album = DiscoverAlbumOf("Tidelands", "b-tide"), seconds = 201, art = "p-one", why = "like Blue Hour",
    )
    private fun card(n: String, why: String? = null) = DiscoverCard(kind = "song", ref = "s-$n", key = "k-$n", title = "Song $n", artists = listOf(DiscoverNamed("Kite", "a-kite")), seconds = 180, why = why)
    private val album = DiscoverCard(kind = "album", ref = "b-new", key = "k-new", title = "A New Single", artists = listOf(DiscoverNamed("Joost", "a-joost")), year = 2026, release = "single", songs = 2, why = "new from Joost")
    private val artist = DiscoverCard(kind = "artist", ref = "a-other", key = "k-other", title = "Someone Else")
    private fun get(card: DiscoverCard, state: String, id: String = "g-" + card.key, progress: Double? = null, reason: String? = null, message: String? = null, retryAt: String? = null, track: MusicTrack? = null) =
        DiscoverGet(id = id, ref = card.ref, key = card.key, title = card.title, artist = card.credit, state = state, progress = progress, reason = reason, message = message, retryAt = retryAt, track = track, trackId = track?.id)

    /** The server: what it was asked, and a refusal for the next asking for a song. */
    private val asked = ArrayList<String>()
    private var refusal: Exception? = null
    private var hold: CompletableDeferred<Unit>? = null
    private val server = object : DiscoverCalls {
        override suspend fun discover() = DiscoverPage()
        override suspend fun discoverSearch(words: String) = DiscoverFound()
        override suspend fun discoverArtist(ref: String) = DiscoverArtistPage()
        override suspend fun discoverAlbum(ref: String) = DiscoverAlbumPage()
        override suspend fun discoverSimilar(ref: String) = DiscoverSimilar()
        override suspend fun discoverGets() = DiscoverGets().also { asked += "gets" }
        override suspend fun discoverGet(card: DiscoverCard): DiscoverGet {
            asked += "get " + card.ref
            hold?.await()
            refusal?.let { throw it }
            return get(card, GetState.QUEUED)
        }
        override suspend fun discoverGiveUp(id: String) { asked += "giveup $id" }
        override suspend fun discoverHide(card: DiscoverCard, undo: Boolean) { asked += (if (undo) "show " else "hide ") + card.kind + " " + card.title }
    }
    private var ticks = 0L
    private val store = Discover(scope, server) { ++ticks }
    private val said = ArrayList<String>()
    private val sheet = SheetHost()
    private val went = ArrayList<String>()
    private val hands = DiscoverHands(store, sheet, scope, DiscoverGo(page = { went += "page $it" }, artist = { went += "artist $it" }, album = { went += "album $it" }, like = { went += "like $it" }))
    private val did = ArrayList<String>()
    private val player = PlayerHands(play = { list, i, _ -> did += "play " + list.joinToString(",") { it.id } + " from " + i })

    init { store.says { said += it.text } }

    private fun show(discover: DiscoverHands? = hands, content: @Composable (Gets.Now) -> Unit) {
        compose.mainClock.autoAdvance = false // a ring turns for ever
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalDiscover provides discover, LocalSheet provides sheet, LocalPlayer provides player) {
                    val gets by store.gets.now.collectAsState()
                    MusicColors { content(gets) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(200)
    }

    private fun drawn() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(300)
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tags(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun says(words: String) = compose.onAllNodes(hasContentDescription(words), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun SheetAsk.labels() = entries.map { it.label }
    private fun SheetAsk.choose(label: String) = entries.first { it.label == label }.onSelect()

    // ---- words

    @Test fun howAGetStandsInWords() {
        fun words(state: String, progress: Double? = null, retryAt: String? = null, message: String? = null, reason: String? = null) = get(one, state, progress = progress, retryAt = retryAt, message = message, reason = reason).let { getWords(it, noon, utc) to getShort(it, noon, utc) }
        assertEquals("Waiting to be fetched" to "Waiting", words(GetState.QUEUED))
        assertEquals("Being fetched" to "Fetching", words(GetState.FETCHING))
        assertEquals("Being fetched: 40%" to "Fetching 40%", words(GetState.FETCHING, progress = 0.4))
        assertEquals("a part too small to say is not said as nothing", "Being fetched: 1%" to "Fetching 1%", words(GetState.FETCHING, progress = 0.001))
        assertEquals("Held back: tried again at 22:30" to "Later, 22:30", words(GetState.LATER, retryAt = "2026-12-19T22:30:00Z"))
        assertEquals("another day is named", "Held back: tried again at Sun 3:05" to "Later, Sun 3:05", words(GetState.LATER, retryAt = "2026-12-20T03:05:00Z"))
        assertEquals("no time, or one that cannot be read", listOf("Held back: tried again later" to "Later", "Held back: tried again later" to "Later"), listOf(words(GetState.LATER), words(GetState.LATER, retryAt = "soon")))
        assertEquals("The source could not find this song." to "Not found", words(GetState.FAILED, message = "The source could not find this song.", reason = "not_found"))
        assertEquals("It could not be fetched" to "Not fetched", words(GetState.FAILED))
        assertEquals("a card has room for a word or two", listOf("Held back", "Too long", "No room", "Source away", "Cannot be fetched", "Not fetched"), listOf("refused", "too_long", "no_room", "source_away", "unsupported", "a-new-word").map { words(GetState.FAILED, reason = it).second })
        assertEquals("In your library" to "In your library", words(GetState.DONE))
        // The time is the listener's own: the same moment an hour on, in a zone an hour ahead.
        assertEquals("23:30", retryWhen("2026-12-19T22:30:00Z", noon, java.time.ZoneId.of("Europe/Amsterdam")))
        assertEquals("", retryWhen(null, noon, utc))
    }

    @Test fun aSongIsTheLibrarysOnlyOnceItArrived() {
        val t = song("one")
        assertNull("a suggestion", songOf(one, null))
        assertEquals("the library has it after all (an artist's page)", t, songOf(one.copy(track = t), null))
        assertEquals(t, songOf(one, get(one, GetState.DONE, track = t)))
        assertEquals(t, songOf(one, get(one, GetState.FOUND, track = t)))
        assertNull("being got again while an old copy is known: not the library's until it arrives", songOf(one.copy(track = t), get(one, GetState.FETCHING)))
        assertNull(songOf(one, get(one, GetState.FAILED)))
    }

    // ---- the menus

    @Test fun aSuggestedSongsMenuGoesByHowItsGetStands() {
        val done = ArrayList<String>()
        val acts = DiscoverActs(get = { done += "get " + it.ref }, giveUp = { done += "give up " + it.id }, hide = { done += "hide " + it.title }, artist = { done += "artist $it" }, album = { done += "album $it" }, like = { done += "like $it" })
        fun menu(get: DiscoverGet? = null, canGet: Boolean = true, pages: Boolean = true, card: DiscoverCard = one) = discoverSongMenu(card, get, canGet, acts, pages, noon)
        assertEquals("the web's entries in its order", listOf("Get", "Go to artist", "Go to album", "More like this", "Not interested"), menu().labels())
        assertEquals(listOf("One", "Mara Voss, Kite  •  Tidelands", "p-one", true), menu().let { listOf(it.title, it.subtitle, it.art, it.suggested) })
        assertNull("nothing to say of a get it has not got", menu().note)
        assertEquals(listOf("Stop getting it", "Go to artist", "Go to album", "More like this", "Not interested"), menu(get(one, GetState.QUEUED)).labels())
        assertEquals("Stop getting it", menu(get(one, GetState.FETCHING)).labels().first())
        assertEquals("Stop waiting for it", menu(get(one, GetState.LATER)).labels().first())
        assertEquals(listOf("Try again", "Dismiss", "Go to artist", "Go to album", "More like this", "Not interested"), menu(get(one, GetState.FAILED)).labels())
        assertEquals("the whole of why it failed is read in its menu", "The source could not find this song.", menu(get(one, GetState.FAILED, message = "The source could not find this song.")).note)
        assertEquals("Being fetched: 40%", menu(get(one, GetState.FETCHING, progress = 0.4)).note)
        assertEquals("a source that does not fetch offers no Get", listOf("Go to artist", "Go to album", "More like this", "Not interested"), menu(canGet = false).labels())
        assertEquals("but one that is under way can still be stopped", "Stop getting it", menu(get(one, GetState.QUEUED), canGet = false).labels().first())
        assertEquals("where there are no pages to go to (the TV)", listOf("Get", "Not interested"), menu(pages = false).labels())
        assertEquals("a song with no page for its artist or album, and no name at the source", listOf("Get", "Not interested"), menu(card = DiscoverCard(title = "Bare", artists = listOf(DiscoverNamed("Kite")))).labels())
        for (ask in listOf(menu(), menu(get(one, GetState.QUEUED)), menu(get(one, GetState.FAILED)), discoverPlaceMenu(album, acts), discoverPlaceMenu(artist, acts))) {
            for (e in ask.entries) assertNotNull(ask.title + ": " + e.label + " has a picture of its own", e.icon)
        }
        menu().choose("Get"); menu(get(one, GetState.FAILED)).choose("Try again"); menu(get(one, GetState.QUEUED, id = "g1")).choose("Stop getting it"); menu(get(one, GetState.FAILED, id = "g2")).choose("Dismiss")
        menu().choose("Go to artist"); menu().choose("Go to album"); menu().choose("More like this"); menu().choose("Not interested")
        assertEquals(listOf("get s-one", "get s-one", "give up g1", "give up g2", "artist a-mara", "album b-tide", "like s-one", "hide One"), done)
    }

    @Test fun anAlbumsAndAnArtistsMenuLeadSomewhereOrHideIt() {
        val done = ArrayList<String>()
        val acts = DiscoverActs(hide = { done += "hide " + it.title }, artist = { done += "artist $it" }, album = { done += "album $it" })
        assertEquals(listOf("Go to album", "Go to artist", "Not interested"), discoverPlaceMenu(album, acts).labels())
        assertEquals("Joost  •  Single  ·  2026", discoverPlaceMenu(album, acts).subtitle)
        assertEquals(listOf("Go to artist", "Not interested"), discoverPlaceMenu(artist, acts).labels())
        assertEquals("a thing the source has no page for", listOf("Not interested"), discoverPlaceMenu(artist.copy(ref = ""), acts).labels())
        discoverPlaceMenu(album, acts).choose("Go to album"); discoverPlaceMenu(album, acts).choose("Go to artist"); discoverPlaceMenu(artist, acts).choose("Go to artist"); discoverPlaceMenu(artist, acts).choose("Not interested")
        assertEquals(listOf("album b-new", "artist a-joost", "artist a-other", "hide Someone Else"), done)
        assertEquals(listOf("Single  ·  2026", "EP", "Album  ·  2019"), listOf(album, album.copy(release = "ep", year = null), album.copy(release = null, year = 2019)).map { releaseFacts(it) })
    }

    // ---- a suggested song's card

    @Test fun aCardShowsTheSongAndItsPlusGetsItThenTheCornerSaysHowItStands() {
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        assertEquals("the cover's name, the artists, and why", listOf(1, 1, 1), listOf("One", "Mara Voss, Kite", "like Blue Hour").map { texts(it) })
        assertEquals(1, says("Get One"))
        compose.onNodeWithContentDescription("Get One").performClick()
        drawn()
        assertEquals(listOf("get s-one"), asked)
        // Asked for: a clock in the corner, and the line says it waits; there is nothing more to press there.
        assertEquals(listOf(0, 1, 0), listOf(says("Get One"), tags("discover-waiting"), tags("discover-fetching")))
        assertEquals(1, says("Waiting to be fetched"))
        assertEquals(listOf(1, 0), listOf(texts("Waiting"), texts("like Blue Hour")))
        // Being fetched: a ring that turns.
        store.gets.seen(listOf(get(one, GetState.FETCHING, progress = 0.4)), null, ++ticks)
        drawn()
        assertEquals(listOf(1, 1, 0), listOf(tags("discover-fetching"), tags("discover-ring"), tags("discover-waiting")))
        assertEquals(1, texts("Fetching 40%"))
        // Held back by the source: it waits again, and says until when.
        store.gets.seen(listOf(get(one, GetState.LATER)), null, ++ticks)
        drawn()
        assertEquals(listOf(1, 0, 1), listOf(tags("discover-waiting"), tags("discover-ring"), texts("Later")))
    }

    @Test fun aSongThatArrivedIsTheLibrarysOwnAndPlays() {
        store.gets.seen(listOf(get(one, GetState.FETCHING)), null, ++ticks)
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        assertEquals(listOf(1, 0), listOf(tags("discover-song"), tags("discover-arrived")))
        store.gets.seen(listOf(get(one, GetState.DONE, track = song("one"))), null, ++ticks)
        drawn()
        assertEquals("the same card, now the library's", listOf(0, 1), listOf(tags("discover-song"), tags("discover-arrived")))
        assertEquals(listOf(1, 1, 0), listOf(says("In your library"), texts("In your library"), says("Get One")))
        assertEquals("under the library's own name and artist", listOf(1, 1), listOf(texts("Song one"), texts("Kite")))
        compose.onNodeWithTag("discover-arrived").performClick()
        assertEquals(listOf("play t-one from 0"), did)
        assertNull("a press plays it: no menu of a suggestion", sheet.ask)
        assertEquals("its arrival was said once, for whoever waited for it", listOf("One is in your library"), said)
    }

    @Test fun aFailedGetOffersToTryAgainAndSaysWhyInAWord() {
        store.gets.seen(listOf(get(one, GetState.FAILED, reason = "not_found", message = "The source could not find this song.")), null, ++ticks)
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        assertEquals(listOf(1, 0, 1), listOf(says("Try again: One"), says("Get One"), texts("Not found")))
        compose.onNodeWithContentDescription("Try again: One").performClick()
        drawn()
        assertEquals(listOf("get s-one"), asked)
        assertEquals("asked for again: the failed get gave way", listOf(1, 0), listOf(tags("discover-waiting"), says("Try again: One")))
    }

    @Test fun aRefusedGetLeavesTheCardAsItWasAndSaysTheServersReason() {
        refusal = ApiException(429, "3 songs are being fetched for you already. Wait for one to arrive.", "too_many_gets")
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        compose.onNodeWithContentDescription("Get One").performClick()
        drawn()
        assertEquals(listOf("3 songs are being fetched for you already. Wait for one to arrive."), said)
        assertEquals("still a suggestion with its Get", listOf(1, 0), listOf(says("Get One"), tags("discover-waiting")))
        compose.onNodeWithContentDescription("Get One").assertExists()
    }

    @Test fun theGetIsBusyUntilTheServerHasSaidYesOrNo() {
        val waits = CompletableDeferred<Unit>()
        hold = waits
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        compose.onNodeWithContentDescription("Get One").performClick()
        drawn()
        compose.onNodeWithContentDescription("Get One").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Get One").performClick()
        assertEquals("a second press while the first is on its way asks nothing", listOf("get s-one"), asked)
        waits.complete(Unit)
        drawn()
        assertEquals(1, tags("discover-waiting"))
    }

    @Test fun aSourceThatDoesNotFetchShowsNoGet() {
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = false) }
        assertEquals(listOf(0, 0), listOf(tags("discover-get"), says("Get One")))
        compose.onNodeWithTag("discover-song").performClick()
        assertEquals(listOf("Go to artist", "Go to album", "More like this", "Not interested"), sheet.ask?.labels())
    }

    @Test fun aPressOnTheCardOpensItsMenuAndSoDoesHoldingIt() {
        show { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        compose.onNodeWithTag("discover-song").performClick()
        assertEquals(listOf("Get", "Go to artist", "Go to album", "More like this", "Not interested"), sheet.ask?.labels())
        sheet.close()
        compose.onNodeWithTag("discover-song").performTouchInput { longClick() }
        assertEquals("One", sheet.ask?.title)
        // What its entries do: where they lead, and "not interested" is gone at once and told to the server.
        sheet.ask!!.choose("Go to artist"); sheet.ask!!.choose("Go to album"); sheet.ask!!.choose("More like this")
        assertEquals(listOf("artist a-mara", "album b-tide", "like s-one"), went)
        sheet.ask!!.choose("Not interested")
        assertTrue(store.hidden.has(one))
        assertEquals(listOf("hide song One"), asked)
        assertEquals(listOf("“One” will not be suggested again"), said)
        // And its Get is the card's own.
        sheet.ask!!.choose("Get")
        assertEquals("get s-one", asked.last())
    }

    @Test fun aCardDrawnWithoutDiscoverIsOnlyLookedAt() {
        show(discover = null) { gets -> DiscoverSongCard(one, gets.of(one), canGet = true) }
        assertEquals("nothing to press: no Get, no menu", listOf(1, 0), listOf(texts("One"), tags("discover-get")))
    }

    // ---- albums and artists

    @Test fun anAlbumsAndAnArtistsCardOpenTheirPagesAndHeldTheirMenus() {
        show { _ ->
            androidx.compose.foundation.layout.Column {
                DiscoverPlaceCard(album)
                DiscoverPlaceCard(artist)
                DiscoverPlaceCard(artist.copy(key = "k-has", title = "In The Library", inLibrary = true))
                DiscoverPlaceCard(album.copy(key = "k-plain", title = "No Reason Given", why = null))
            }
        }
        assertEquals("an album's name, its artist (on both albums) and why it is suggested", listOf(1, 2, 1), listOf("A New Single", "Joost", "new from Joost").map { texts(it) })
        assertEquals("what an album says when nothing says why", 1, texts("Single  ·  2026"))
        assertEquals(listOf(1, 1), listOf(texts("Someone Else"), texts("Artist")))
        assertEquals("an artist the library has says so, with the mark", listOf(1, 1), listOf(texts("In your library"), tags("discover-has")))
        compose.onNodeWithText("A New Single").performClick()
        compose.onNodeWithText("Someone Else").performClick()
        assertEquals(listOf("album b-new", "artist a-other"), went)
        compose.onNodeWithText("A New Single").performTouchInput { longClick() }
        assertEquals(listOf("Go to album", "Go to artist", "Not interested"), sheet.ask?.labels())
        compose.onNodeWithText("Someone Else").performTouchInput { longClick() }
        assertEquals(listOf("Go to artist", "Not interested"), sheet.ask?.labels())
    }

    // ---- a suggested song as a row

    @Test fun aRowHasItsOwnGetItsStateInWholeWordsAndItsMenu() {
        show { gets -> DiscoverSongRow(one, gets.of(one), canGet = true, lead = "3") }
        assertEquals(listOf(1, 1, 1, 1, 1), listOf("One", "Mara Voss, Kite", "like Blue Hour", "3:21", "3").map { texts(it) })
        compose.onNodeWithTag("discover-more", useUnmergedTree = true).performClick()
        assertEquals("One", sheet.ask?.title)
        sheet.close()
        compose.onNodeWithContentDescription("Get One").performClick()
        drawn()
        assertEquals(listOf("get s-one"), asked)
        assertEquals("a row has room for whole words", listOf(1, 0), listOf(texts("Waiting to be fetched"), texts("like Blue Hour")))
        store.gets.seen(listOf(get(one, GetState.FAILED, message = "The source could not find this song.")), null, ++ticks)
        drawn()
        assertEquals(listOf(1, 1), listOf(texts("The source could not find this song."), says("Try again: One")))
        // A press on the row is its menu too.
        compose.onNodeWithTag("discover-row").performClick()
        assertEquals(listOf("Try again", "Dismiss", "Go to artist", "Go to album", "More like this", "Not interested"), sheet.ask?.labels())
    }

    @Test fun aRowOfASongTheLibraryHasIsTheLibrarysOwnRow() {
        // (On an artist's or an album's page nothing is left out: a song the library has is there, and plays.)
        show { gets -> DiscoverSongRow(one.copy(track = song("one")), gets.of(one), canGet = true) }
        assertEquals(listOf(1, 0, 0), listOf(tags("discover-row-has"), tags("discover-row"), says("Get One")))
        assertEquals("under the library's own name, with its own length", listOf(1, 1), listOf(texts("Song one"), texts("3:20")))
        compose.onNodeWithTag("discover-row-has").performClick()
        assertEquals(listOf("play t-one from 0"), did)
    }

    // ---- Home

    private val home = MusicHomeData(home = MusicHome(counts = MusicCounts(tracks = 3, albums = 1, artists = 1), recentlyAdded = listOf(tv.roxy.tv.api.MusicEntry(track = song("added")))), explore = listOf(tv.roxy.tv.api.MusicAlbum(id = "al1", title = "Lo-files", artist = "Various")))
    private val rows = listOf(
        MusicDiscoverRow("history", "From your history", (1..14).map { card("h$it", why = "played $it times") }),
        MusicDiscoverRow("because:t1", "Because you listened to Europapa", listOf(card("b1", why = "like Europapa"))),
        MusicDiscoverRow("more", "More from artists you play", listOf(album)),
        MusicDiscoverRow("like:ar1", "Artists like Joost", listOf(artist)),
    )

    private fun home(discover: DiscoverHome?, hidden: Set<String> = emptySet(), with: DiscoverHands? = hands) {
        show(with) { _ -> MusicHomeBody(MusicHomeState.Ready(home), bottomInset = 0.dp, hidden = hidden, discover = discover) }
    }

    // (A row draws only the cards that are on screen: a screen wide enough for every card of a row.)
    @Test @Config(qualifiers = "w1700dp-h1800dp-land-xxhdpi") fun homeShowsDiscoversRowsUnderWhatCameInAndAFewOfEach() {
        home(DiscoverHome(rows, store.gets.now.value, canGet = true))
        for (title in rows.map { it.title }) assertEquals(title, 1, texts(title))
        assertEquals("a few of a row: the arrow leads to the whole of it", listOf(1, 1, 0, 0), listOf(1, DISCOVER_HOME_ROW, 13, 14).map { texts("Song h$it") })
        val added = compose.onNodeWithText("Recently added").getUnclippedBoundsInRoot()
        val first = compose.onNodeWithText("From your history").getUnclippedBoundsInRoot()
        val last = compose.onNodeWithText("Artists like Joost").getUnclippedBoundsInRoot()
        val explore = compose.onNodeWithText("Explore your albums").getUnclippedBoundsInRoot()
        assertTrue("under what the library took in, over its own albums", added.bottom <= first.top && last.bottom <= explore.top)
        assertEquals(listOf(1, 1), listOf(texts("A New Single"), texts("Someone Else")))
        // A row's arrow leads to the Discover page, on that row.
        compose.onAllNodes(hasContentDescription("See all")).onFirst().performClick()
        assertEquals(listOf("page history"), went)
        assertEquals("every row of Discover has its arrow", rows.size, says("See all"))
    }

    @Test fun homeLeavesOutTheSectionsOfDiscoverThatWereTurnedOffAndAllOfItOnAServerWithNoSource() {
        home(DiscoverHome(rows, store.gets.now.value, canGet = true), hidden = setOf("d-because", "d-like"))
        assertEquals(listOf(1, 0, 1, 0), rows.map { texts(it.title) })
        assertEquals(listOf("d-history", "d-because", "d-more", "d-like", "d-other"), listOf("history", "because:t1", "more", "like:ar1", "something-new").map { discoverSection(it) })
    }

    @Test fun aServerWithNoMusicSourceHasNothingOfDiscoverOnHomeOrInItsChoosing() {
        home(discover = null, with = null)
        assertEquals(listOf(0, 0, 0, 0), rows.map { texts(it.title) })
        assertEquals(0, tags("home-discover"))
        assertEquals("the choosing of what Home shows lists Discover's sections only where there is a source", emptyList<String>(), homeSections(discover = false).map { it.key }.filter { it.startsWith("d-") })
        assertEquals(listOf("d-history", "d-because", "d-more", "d-like"), homeSections(discover = true).map { it.key }.filter { it.startsWith("d-") })
        // The last section shown stays, counted among the sections this server has: Discover's do not count where there are none.
        val without = homeSections(discover = false)
        val allButOne = without.map { it.key }.toSet() - "quick"
        assertEquals(allButOne, homeToggle(allButOne, "quick", without))
        assertEquals("with a source, Discover's rows are something to show", allButOne + "quick", homeToggle(allButOne, "quick", homeSections(discover = true)))
        val ask = homeSectionsAsk(emptySet(), set = {}, again = {}, sections = without)
        assertEquals(without.map { it.name }, ask.entries.map { it.label })
        assertFalse(ask.entries.any { it.label.startsWith("Discover") })
    }

    // ---- the Discover page

    private fun page(vararg r: MusicDiscoverRow, making: Boolean = false, problem: String? = null, limits: DiscoverLimits? = null) =
        DiscoverPage(source = DiscoverSource(name = "Stand-in", problem = problem, canGet = true, canSearch = true), making = making, rows = r.toList(), limits = limits)

    @Test fun theDiscoverPageShowsEveryRowWholeSongsAsRowsAndTheRestAsCards() {
        show { gets -> MusicDiscoverBody(Read.Ready(page(*rows.toTypedArray())), gets, bottomInset = 0.dp, nowMs = noon) }
        assertEquals(listOf(1, 1), listOf(texts("Discover"), texts("Songs you do not have yet")))
        for (title in rows.map { it.title }) assertEquals(title, 1, texts(title))
        assertEquals("every song of a row, each a row with its own Get", 15, tags("discover-row"))
        assertEquals(1, texts("Song h14"))
        assertEquals(listOf(1, 1), listOf(tags("discover-album"), tags("discover-artist")))
        assertEquals(0, tags("discover-get-row"))
        assertEquals(0, tags("discover-note"))
        // A chip for each row; a press on one shows that row alone, another press all of them again.
        assertEquals(listOf(1, 1, 1, 1), listOf("History  14", "Europapa  1", "Your artists  1", "Artists like Joost  1").map { texts(it) })
        compose.onNodeWithText("Europapa  1").performClick()
        drawn()
        assertEquals(listOf(0, 1, 0, 0), rows.map { texts(it.title) })
        assertEquals(1, tags("discover-row"))
        compose.onNodeWithText("Europapa  1").performClick()
        drawn()
        assertEquals(listOf(1, 1, 1, 1), rows.map { texts(it.title) })
    }

    @Test fun thePageOpensOnTheRowWhoseArrowLedToIt() {
        show { gets -> MusicDiscoverBody(Read.Ready(page(*rows.toTypedArray())), gets, bottomInset = 0.dp, row = "more") }
        assertEquals(listOf(0, 0, 1, 0), rows.map { texts(it.title) })
        assertEquals("the others are a chip away", 4, tags("discover-chip"))
    }

    @Test fun aRowThatIsNoLongerThereShowsAllOfThem() {
        // (The row the page was opened on was a day's: "because you listened to" another song by now.)
        show { gets -> MusicDiscoverBody(Read.Ready(page(*rows.toTypedArray())), gets, bottomInset = 0.dp, row = "because:gone") }
        assertEquals(listOf(1, 1, 1, 1), rows.map { texts(it.title) })
    }

    @Test fun theSongsBeingFetchedAreListedWithWhatCanBeDoneAboutEach() {
        val a = card("a"); val b = card("b"); val c = card("c")
        store.gets.seen(
            listOf(get(a, GetState.FETCHING, progress = 0.5), get(b, GetState.FAILED, message = "The source could not find this song."), get(c, GetState.DONE, track = song("c"))),
            DiscoverLimits(atOnce = 3, perDay = 50, underWay = 1, today = 4), ++ticks,
        )
        show { gets -> MusicDiscoverBody(Read.Ready(page(rows[2])), gets, bottomInset = 0.dp, nowMs = noon) }
        assertEquals("the ones under way and the ones that failed: one that arrived is the library's", 2, tags("discover-get-row"))
        assertEquals(listOf(1, 1), listOf(texts("Being fetched"), texts("1 of 3 at once  ·  4 of 50 today")))
        assertEquals(listOf(1, 1), listOf(texts("Being fetched: 50%"), texts("The source could not find this song.")))
        assertEquals("1 of 3 at once  ·  4 of 50 today", limitsWords(DiscoverLimits(3, 50, 1, 4)))
        compose.onNodeWithContentDescription("Stop getting Song a").performClick()
        compose.onNodeWithContentDescription("Try again: Song b").performClick()
        compose.onNodeWithContentDescription("Dismiss Song b").assertExists()
        assertEquals(listOf("giveup g-k-a", "get s-b"), asked)
        drawn()
        assertEquals("the one that was stopped is off the list; the one tried again waits", listOf(1, 1), listOf(tags("discover-get-row"), texts("Waiting to be fetched")))
        assertEquals(cardOf(get(b, GetState.FAILED).copy(album = "Tidelands", seconds = 180, art = "p-b")), DiscoverCard(kind = "song", ref = "s-b", key = "k-b", title = "Song b", artists = listOf(DiscoverNamed("Kite")), album = DiscoverAlbumOf("Tidelands"), seconds = 180, art = "p-b"))
    }

    @Test fun thePageSaysWhenTheSourceGaveNothingAndWhenThereIsNothingYet() {
        assertEquals(
            listOf("The music source is not answering. These are its suggestions from before.", "The music source refuses this server’s key. These are its suggestions from before.", "The music source is holding back for now. These are its suggestions from before.", null, null),
            listOf("away", "key", "later", null, "something-else").map { sourceWords(DiscoverSource(problem = it)) },
        )
        show { gets -> MusicDiscoverBody(Read.Ready(page(rows[0], problem = "away")), gets, bottomInset = 0.dp) }
        assertEquals(listOf(1, 1), listOf(texts("The music source is not answering. These are its suggestions from before."), texts("From your history")))
        assertEquals("one row needs no chips", 0, tags("discover-chips"))
    }

    @Test fun whileTheRowsAreBeingMadeThePageSaysSoAndWithNoneItSaysWhy() {
        show { gets -> MusicDiscoverBody(Read.Ready(page(making = true)), gets, bottomInset = 0.dp) }
        assertEquals(listOf(1, 1, 0), listOf(tags("discover-making"), texts("Looking for songs you do not have yet…"), texts("Nothing to suggest yet")))
    }

    @Test fun aPageWithNothingToSuggestSaysWhatSuggestionsAreMadeFrom() {
        show { gets -> MusicDiscoverBody(Read.Ready(page()), gets, bottomInset = 0.dp) }
        assertEquals(listOf(0, 1), listOf(tags("discover-making"), texts("Nothing to suggest yet")))
        assertEquals(1, compose.onAllNodes(hasText("Suggestions are made from what you listen to", substring = true)).fetchSemanticsNodes().size)
    }

    @Test fun aPageThatCouldNotBeReadSaysSoAndBeforeItIsReadItIsPlaceholders() {
        var retried = 0
        show { gets -> MusicDiscoverBody(Read.Failed("Can't reach Roxy right now."), gets, bottomInset = 0.dp, onRetry = { retried++ }) }
        assertEquals(1, texts("Can't reach Roxy right now."))
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
        assertEquals(Read.Loading, readOf(DiscoverRows.State()))
        assertEquals(Read.Failed("no"), readOf(DiscoverRows.State(failed = "no")))
        assertEquals("rows of before are shown whatever the last read came to", Read.Ready(DiscoverPage()), readOf(DiscoverRows.State(page = DiscoverPage(), failed = "no")))
    }

    // Found by reading the keys a source may send: an album and its other edition under one title and artist are one
    // key, and a lazy row takes a key once ("Key was already used": the app ended).
    @Test fun whatASourceSendsTwiceIsDrawnTwiceAndBreaksNothing() {
        val again = album.copy(ref = "b-new-deluxe", year = 2025)
        assertEquals(listOf("album:k-new", "album:k-new#2", "artist:k-other", "album:k-new#3"), cardKeys(listOf(album, again, artist, album)))
        assertEquals("cards of names of their own keep them", listOf("song:k-one", "album:k-new"), cardKeys(listOf(one, album)))
        val twice = MusicDiscoverRow("more", "More from artists you play", listOf(album, again))
        // A row's key that comes again is one section of the page, the first.
        show { gets -> MusicDiscoverBody(Read.Ready(page(twice, twice.copy(title = "The Same Row Again"), rows[0])), gets, bottomInset = 0.dp) }
        assertEquals("both editions are there", 2, tags("discover-album"))
        assertEquals(listOf(1, 0, 1), listOf(texts("More from artists you play"), texts("The Same Row Again"), texts("From your history")))
        assertEquals(listOf("more", "history"), shownRows(listOf(twice, twice, rows[0])) { it }.map { it.key })
    }

    @Test fun anArtistsPageWithAReleaseListedTwiceShowsBoth() {
        val again = album.copy(ref = "b-new-deluxe")
        show { gets -> MusicDiscoverArtistBody(Read.Ready(DiscoverArtistPage(artist = artist, singles = listOf(album, again), songs = listOf(card("x"), card("x")))), gets, bottomInset = 0.dp) }
        assertEquals(listOf(2, 2), listOf(tags("discover-album"), tags("discover-row")))
    }

    @Test fun whatWasHiddenHereIsLeftOutAndARowWithNothingLeftIsNotThere() {
        val a = card("a"); val b = card("b")
        store.hidden.hide(a); store.hidden.hide(artist)
        val left = shownRows(listOf(MusicDiscoverRow("history", "H", listOf(a, b)), MusicDiscoverRow("like:x", "L", listOf(artist)), MusicDiscoverRow("more", "M", emptyList())), store.hidden::shown)
        assertEquals(listOf("history" to listOf("Song b")), left.map { it.key to it.items.map { c -> c.title } })
        assertEquals(listOf("History", "Europapa", "Your artists", "Artists like Joost", "A Row Of Tomorrow"), (rows + MusicDiscoverRow("new-kind", "A Row Of Tomorrow")).map { discoverChip(it) })
    }

    // ---- an artist, an album and "more like this" at the source

    @Test fun anArtistsPageShowsTheirSongsEachWithItsOwnGetTheirReleasesAndArtistsLikeThem() {
        val d = DiscoverArtistPage(
            artist = artist.copy(title = "Joost", inLibrary = true),
            songs = listOf(card("top1"), card("top2").copy(track = song("top2"))), singles = listOf(album), albums = listOf(album.copy(key = "k-lp", ref = "b-lp", title = "An Album", release = "album", why = null)),
            similar = listOf(artist, artist.copy(key = "k-hid", title = "Hidden One")),
        )
        store.hidden.hide(artist.copy(key = "k-hid", title = "Hidden One"))
        show { gets -> MusicDiscoverArtistBody(Read.Ready(d), gets, bottomInset = 0.dp, shown = store.hidden::shown) }
        assertEquals("their name at the page's head (and under each of their releases)", listOf(3, 1), listOf(texts("Joost"), texts("Some of their songs are in your library")))
        assertEquals(listOf(1, 1, 1, 1), listOf("Top songs", "Singles and EPs", "Albums", "Artists like Joost").map { texts(it) })
        assertEquals("a song the library lacks has its Get; one it has is the library's own row", listOf(1, 1, 1), listOf(tags("discover-row"), tags("discover-row-has"), says("Get Song top1")))
        assertEquals("their top songs are numbered", listOf(1, 1), listOf(texts("1"), texts("2")))
        assertEquals("nothing of theirs is left out; among the artists like them, what was hidden is", listOf(1, 1, 1, 0), listOf("A New Single", "An Album", "Someone Else", "Hidden One").map { texts(it) })
        compose.onNodeWithText("An Album").performClick()
        assertEquals(listOf("album b-lp"), went)
    }

    @Test fun anArtistTheSourceHasNothingOfSaysSo() {
        show { gets -> MusicDiscoverArtistBody(Read.Ready(DiscoverArtistPage(artist = artist)), gets, bottomInset = 0.dp) }
        assertEquals(listOf(1, 1, 0), listOf(texts("Not in your library"), texts("The music source has nothing of this artist."), texts("Top songs")))
    }

    @Test fun anAlbumsPageListsItsSongsInOrderEachWithItsOwnGet() {
        val d = DiscoverAlbumPage(album = album, songs = listOf(card("x"), card("y").copy(track = song("y")), card("z")))
        assertEquals("Single  ·  2026  ·  3 songs, 1 in your library", discoverAlbumFacts(d))
        assertEquals("Album  ·  1 song", discoverAlbumFacts(DiscoverAlbumPage(album = album.copy(release = "album", year = null), songs = listOf(card("x")))))
        show { gets -> MusicDiscoverAlbumBody(Read.Ready(d), gets, bottomInset = 0.dp) }
        assertEquals(listOf(1, 1, 1), listOf(texts("A New Single"), texts("Joost"), texts("Single  ·  2026  ·  3 songs, 1 in your library")))
        assertEquals("there is no getting of an album: the page says how it is done", 1, texts("Songs are fetched one at a time: each has its own Get."))
        assertEquals(listOf(2, 1, 2), listOf(tags("discover-row"), tags("discover-row-has"), tags("discover-get")))
        assertEquals(listOf(1, 1, 1), listOf("1", "2", "3").map { texts(it) })
        val tops = listOf("Song x", "Song y", "Song z").map { compose.onAllNodes(hasText(it), useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot().top }
        assertEquals("in the album's order", tops.sorted(), tops)
        // Its artist's name leads to the artist at the source.
        compose.onNodeWithTag("page-second", useUnmergedTree = true).performClick()
        assertEquals(listOf("artist a-joost"), went)
    }

    @Test fun anAlbumWhoseSongsTheLibraryHasOrThatCannotBeFetchedSaysNothingOfGetting() {
        show { gets -> MusicDiscoverAlbumBody(Read.Ready(DiscoverAlbumPage(album = album, songs = listOf(card("x")), canGet = false)), gets, bottomInset = 0.dp) }
        assertEquals(listOf(0, 0, 1), listOf(texts("Songs are fetched one at a time: each has its own Get."), tags("discover-get"), tags("discover-row")))
    }

    @Test fun moreLikeASongListsTheSongsLikeItThatTheLibraryLacks() {
        store.hidden.hide(card("hid"))
        show { gets -> MusicDiscoverLikeBody(Read.Ready(DiscoverSimilar(song = one, items = listOf(card("l1"), card("hid"), card("l2")))), gets, bottomInset = 0.dp, shown = store.hidden::shown) }
        assertEquals(listOf(1, 1, 2), listOf(texts("More like One"), texts("2 songs"), tags("discover-row")))
        assertEquals(0, texts("Song hid"))
    }

    @Test fun moreLikeASongWithNothingLeftSaysSo() {
        show { gets -> MusicDiscoverLikeBody(Read.Ready(DiscoverSimilar(song = one)), gets, bottomInset = 0.dp) }
        assertEquals(listOf(1, 1, 0), listOf(texts("More like One"), texts("Nothing more like it that you do not have"), tags("page-holds")))
    }

    // ---- what a search finds beyond the library

    private val beyond = DiscoverFound(songs = listOf(card("far1"), card("far2")), albums = listOf(album), artists = listOf(artist))
    private fun search(found: Found, more: Beyond) {
        show { gets -> MusicSearchBody("kite", found, bottomInset = 0.dp, beyond = more, gets = gets) }
    }
    private val inLibrary = MusicSearch(tracks = listOf(song("near")))

    @Test fun underTheLibrarysResultsIsWhatTheSourceHasThatTheLibraryLacks() {
        search(Found.Results("kite", inLibrary), Beyond.Results("kite", beyond))
        assertEquals("a chip beside the others, with how many", listOf(1, 1), listOf(texts("Songs  1"), texts("Not in your library  4")))
        assertEquals(1, tags("found-beyond-head"))
        val own = compose.onAllNodes(hasText("Song near"), useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val head = compose.onNodeWithTag("found-beyond-head").getUnclippedBoundsInRoot()
        assertTrue("under the library's own", own.bottom <= head.top)
        assertEquals("songs each with their own Get, an album and an artist that lead to their pages", listOf(2, 2, 1, 1), listOf(tags("discover-row"), tags("discover-get"), tags("discover-album"), tags("discover-artist")))
        // The chip shows that kind alone.
        compose.onNodeWithTag("found-$BEYOND_KIND").performClick()
        drawn()
        assertEquals(listOf(0, 2), listOf(texts("Song near"), tags("discover-row")))
        compose.onNodeWithTag("found-songs").performClick()
        drawn()
        assertEquals(listOf(1, 0), listOf(texts("Song near"), tags("discover-row")))
    }

    @Test fun whatASourceThatDoesNotFetchFoundHasNoGet() {
        search(Found.Results("kite", inLibrary), Beyond.Results("kite", beyond.copy(canGet = false)))
        assertEquals("its songs are listed, to look at and to hide; there is nothing to get", listOf(2, 0), listOf(tags("discover-row"), tags("discover-get")))
    }

    @Test fun whatTheSourceFoundForOtherWordsIsNotShownUnderThese() {
        search(Found.Results("kite", inLibrary), Beyond.Results("kit", beyond))
        assertEquals(listOf(0, 0), listOf(tags("found-beyond-head"), tags("discover-row")))
    }

    @Test fun withNothingInTheLibraryThePageWaitsForTheSourceBeforeItSaysNothingWasFound() {
        search(Found.Results("kite", MusicSearch()), Beyond.Asking("kite"))
        assertEquals("not \"nothing found\" and then something after all", listOf(1, 0, 1), listOf(texts("Nothing in your library"), texts("Nothing found"), tags("found-beyond-asking")))
    }

    @Test fun whatOnlyTheSourceHasIsShownAndWhatNobodyHasIsSaid() {
        search(Found.Results("kite", MusicSearch()), Beyond.Results("kite", beyond))
        assertEquals(listOf(0, 1, 2), listOf(texts("Nothing found"), tags("found-beyond-head"), tags("discover-row")))
    }

    @Test fun whenTheSourceHasNothingEitherThePageSaysNothingWasFound() {
        search(Found.Results("kite", MusicSearch()), Beyond.Results("kite", DiscoverFound()))
        assertEquals(listOf(1, 0, 0), listOf(texts("Nothing found"), tags("found-beyond-asking"), tags("found-beyond-head")))
    }

    @Test fun aSearchOnAServerWithNoSourceIsAsItAlwaysWas() {
        search(Found.Results("kite", inLibrary), Beyond.Nothing)
        assertEquals(listOf(1, 0, 0), listOf(texts("Songs  1"), tags("found-$BEYOND_KIND"), tags("found-beyond-head")))
    }
}
