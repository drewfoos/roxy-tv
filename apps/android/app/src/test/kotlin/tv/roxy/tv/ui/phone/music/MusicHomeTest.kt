package tv.roxy.tv.ui.phone.music

import kotlinx.coroutines.cancel
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.ui.test.onNodeWithTag
import tv.roxy.tv.ui.theme.RoxyColors
import androidx.compose.ui.test.onRoot
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicCounts
import tv.roxy.tv.api.MusicEntry
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/** The music side's Home: what it draws for what was read (MusicHomeReadTest is how it is read). */
@RunWith(RobolectricTestRunner::class)
// A screen tall enough for the whole page: a list only makes the rows that are in view.
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicHomeTest {
    @get:Rule val compose = createComposeRule()

    private fun track(i: Int, title: String = "Song $i") = MusicTrack(id = "t$i", title = title, artist = "Artist $i", durationMs = 200_000)

    private val full = MusicHomeData(
        home = MusicHome(
            counts = MusicCounts(tracks = 816, albums = 57, artists = 300),
            recentlyAdded = listOf(MusicEntry(album = MusicAlbum(id = "al1", title = "Tidelands", artist = "Mara Voss")), MusicEntry(track = track(40, "A lone song"))),
            // The same song three times running, as a song on repeat is in the list of the last played.
            recentlyPlayed = listOf(track(1, "Blue Hour"), track(1, "Blue Hour"), track(1, "Blue Hour"), track(2, "Glasshouse")) + (3..9).map { track(it, "Played $it") },
            mostPlayed = (1..14).map { track(100 + it, "Loved $it") },
        ),
        playlists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24)),
        explore = listOf(MusicAlbum(id = "al7", title = "Lo-files", artist = "Various")),
        topArtists = listOf(MusicArtist(id = "ar1", name = "Kite", trackCount = 1)),
    )

    private var retried = 0

    private fun show(state: MusicHomeState) {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        compose.setContent { PhoneTheme { MusicHomeBody(state, bottomInset = 0.dp, onRetry = { retried++ }) } }
        compose.mainClock.advanceTimeBy(200)
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    // (A row draws only the cards that are on screen: a screen wide enough for every card of a row.)
    @Test @Config(qualifiers = "w1300dp-h915dp-land-xxhdpi") fun theLastPlayedAreSmallTilesAtTheTopASongOnRepeatOnce() {
        show(MusicHomeState.Ready(full))
        assertEquals("under a heading of their own, as every row has", 1, texts("Jump back in"))
        assertEquals("three plays of one song are one tile", 1, texts("Blue Hour"))
        assertEquals(1, texts("Glasshouse"))
        assertEquals("six tiles: the two, then four more", listOf(1, 1, 1, 1, 0), listOf(3, 4, 5, 6, 7).map { texts("Played $it") })
    }

    @Test fun theCountsAndTheRowsFollow() {
        show(MusicHomeState.Ready(full))
        assertEquals("the page begins with the app's name, and the side's is not said beside the hat", listOf(1, 0), listOf(texts("Roxy"), texts("Music")))
        // No line of what the library holds under the name: the owner did not want figures at the head of the page.
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("816 song", substring = true)).fetchSemanticsNodes().size)
        val name = compose.onNodeWithText("Roxy").getUnclippedBoundsInRoot()
        val first = compose.onNodeWithText("Jump back in").getUnclippedBoundsInRoot()
        assertTrue("the name, then the first row", name.bottom <= first.top)
        for (row in listOf("Recently added", "Your playlists", "Explore your albums", "Top artists", "Most played")) assertEquals(row, 1, texts(row))
        assertEquals(1, texts("Late drives"))
        assertEquals("a playlist says how many songs it has", 1, texts("24 songs"))
        assertEquals(1, texts("Kite"))
        assertEquals("one is not many", 1, texts("1 song"))
    }

    @Test fun anAlbumThatCameInIsOneTileAndALoneSongAnother() {
        show(MusicHomeState.Ready(full))
        assertEquals(1, texts("Tidelands"))
        assertEquals(1, texts("A lone song"))
    }

    @Test @Config(qualifiers = "w1300dp-h915dp-land-xxhdpi") fun theMostPlayedAreTenInTheirOrder() {
        show(MusicHomeState.Ready(full))
        assertEquals(listOf(1, 1, 1), listOf(1, 2, 10).map { texts("Loved $it") })
        assertEquals("the tenth is the last", 0, texts("Loved 11"))
        assertEquals("with its place in its cover's corner", 1, texts("10"))
    }

    @Test fun aRowWithNothingInItIsNotThere() {
        show(MusicHomeState.Ready(MusicHomeData(home = MusicHome(counts = MusicCounts(tracks = 3, albums = 1, artists = 1)))))
        for (row in listOf("Jump back in", "Recently added", "Your playlists", "Explore your albums", "Top artists", "Most played")) assertEquals(row, 0, texts(row))
        compose.onAllNodes(hasTestTag("music-quick")).assertCountEquals(0)
    }

    @Test fun beforeItIsReadThePageIsPlaceholdersNotWords() {
        show(MusicHomeState.Loading)
        compose.onAllNodes(hasTestTag("music-home-loading")).assertCountEquals(1)
        assertEquals(0, texts("Recently added"))
        compose.onAllNodes(hasTestTag("music-home")).assertCountEquals(0)
    }

    @Test fun aPageThatCouldNotBeReadSaysSoAndCanBeTriedAgain() {
        show(MusicHomeState.Failed("Couldn't load your music."))
        assertEquals(1, texts("Couldn't load your music."))
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    @Test fun aServerWithNoMusicYetSaysWhatToExpect() {
        show(MusicHomeState.Ready(MusicHomeData(MusicHome())))
        assertEquals(1, texts("No music yet"))
        assertEquals("no row of nothing", 0, texts("0 songs  ·  0 artists  ·  0 albums"))
    }

    @Test fun whileTheServerReadsItsFolderThePageSaysThat() {
        show(MusicHomeState.Ready(MusicHomeData(MusicHome(scanning = true))))
        assertEquals(1, texts("Reading your music…"))
    }

    @Test fun homeBeginsWithTheAppsNameAndTheWaysToTheFiguresAndToWhatItShows() {
        val went = ArrayList<MusicPlace>()
        var asked = 0
        var searched = 0
        val with = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalMusicGoTo provides if (with.value) ({ p: MusicPlace -> went += p; Unit }) else null, LocalMusicSearch provides if (with.value) ({ searched++; Unit }) else null) {
                    MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp, onConfigure = if (with.value) ({ asked++ }) else null)
                }
            }
        }
        // Drawn with nowhere to go: the name alone, and no head has an arrow.
        assertEquals(1, texts("Roxy"))
        compose.onAllNodes(hasTestTag("home-stats")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("home-configure")).assertCountEquals(0)
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("See all")).assertCountEquals(0)
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Search")).assertCountEquals(0)
        with.value = true
        compose.waitForIdle()
        compose.onNodeWithTag("home-stats").performClick()
        compose.onNodeWithTag("home-configure").performClick()
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Search")).performClick()
        assertEquals(listOf<Any>(listOf(MusicPlace.Stats), 1, 1), listOf(went.toList(), asked, searched))
        // A head's arrow leads to the whole of what its row shows a little of.
        went.clear()
        val arrows = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("See all"))
        arrows.assertCountEquals(6)
        // Every arrow stands at its row's end, one under the other, whatever the length of its head's words.
        val ends = arrows.fetchSemanticsNodes().map { it.boundsInRoot.right }
        assertEquals("one line down the page", 1, ends.map { Math.round(it) }.distinct().size)
        assertTrue("at the screen's edge", compose.onRoot().getUnclippedBoundsInRoot().right - arrows[0].getUnclippedBoundsInRoot().right <= 16.dp)
        for (i in 0 until 6) arrows[i].performClick()
        assertEquals(listOf(MusicPlace.History, MusicPlace.MostPlayed, MusicPlace.Added, MusicPlace.Albums, MusicPlace.Artists, MusicPlace.Playlists), went)
    }

    @Test fun theNameIsThereBeforeThePageIsRead() {
        show(MusicHomeState.Loading)
        assertEquals(1, texts("Roxy"))
    }

    @Test fun theHatsRowIsABarOfItsOwnAndTheNameStandsUnderItsEdge() {
        show(MusicHomeState.Ready(full))
        val bar = compose.onNodeWithTag("music-top").getUnclippedBoundsInRoot()
        val name = compose.onNodeWithTag("home-name").getUnclippedBoundsInRoot()
        assertEquals("the bar reaches the screen's top and both its sides", listOf(0f, 0f, 412f), listOf(bar.top.value, bar.left.value, bar.right.value))
        assertTrue("and the app's name begins under the bar's edge, with air between", name.top - bar.bottom >= 8.dp)
        // The bar is the bottom bar's colour, which is not the page's: that is the edge.
        for (seed in listOf(RoxyColors.accent, androidx.compose.ui.graphics.Color(0xFF9A4A32), androidx.compose.ui.graphics.Color(0xFF2A6B3F))) {
            val look = MusicLook(seed)
            assertTrue(look.bar != look.page)
        }
    }

    @Test fun aSectionLeftOutIsNotThereAndTheLastOneShownStays() {
        compose.setContent { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp, hidden = setOf("most", "explore")) } }
        assertEquals(listOf(1, 0, 1, 0, 1, 1), listOf("Jump back in", "Most played", "Recently added", "Explore your albums", "Top artists", "Your playlists").map { texts(it) })
        // The rule of a press on a section's name.
        assertEquals(setOf("most"), homeToggle(emptySet(), "most"))
        assertEquals(emptySet<String>(), homeToggle(setOf("most"), "most"))
        val allButOne = HOME_SECTIONS.map { it.key }.toSet() - "quick"
        assertEquals("the last one shown stays: a Home with nothing on it is nobody's choice", allButOne, homeToggle(allButOne, "quick"))
        // The choosing: each section with how it stands; a press turns it and asks again.
        var set: Set<String>? = null
        var again: Set<String>? = null
        val ask = homeSectionsAsk(setOf("most"), set = { set = it }, again = { again = it })
        assertEquals(HOME_SECTIONS.map { it.name }, ask.entries.map { it.label })
        assertEquals("Hidden", ask.entries.first { it.label == "Most played" }.detail)
        assertEquals(HOME_SECTIONS.size - 1, ask.entries.count { it.detail == "Shown" })
        ask.entries.first { it.label == "Top artists" }.onSelect()
        assertEquals(setOf("most", "artists"), set)
        assertEquals("asked again with the new choice, so several can be turned in one go", setOf("most", "artists"), again)
    }

    @Test @Config(qualifiers = "w1300dp-h915dp-land-xxhdpi") fun whatWasHeardLastSaysHowLongAgo() {
        val now = java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        val heard = full.copy(home = full.home.copy(recentlyPlayed = listOf(
            track(1, "Blue Hour").copy(lastPlayedAt = "2026-12-15T11:38:00Z"), track(2, "Glasshouse").copy(lastPlayedAt = "2026-12-15T07:10:00.5Z"), track(3, "Lanterns").copy(lastPlayedAt = "2026-12-12T12:00:00Z"),
        )))
        compose.setContent { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(heard), bottomInset = 0.dp, nowMs = now) } }
        assertEquals(listOf(1, 1, 1), listOf("22 min", "4 h", "3 d").map { texts(it) })
        // The words by themselves.
        assertEquals(listOf("now", "59 min", "1 h", "23 h", "1 d", "29 d", null, null, null, null), listOf(
            "2026-12-15T11:59:40Z", "2026-12-15T11:01:00Z", "2026-12-15T11:00:00Z", "2026-12-14T12:30:00Z", "2026-12-14T12:00:00Z", "2026-11-16T11:00:00Z",
            "2026-11-10T12:00:00Z", "2026-12-15T12:05:00Z", "not a time", null,
        ).map { ago(it, now) })
    }

    // ---- held down: the menu, to queue what was held

    private val radios = ArrayList<tv.roxy.tv.api.RadioOf>()
    private val sheet = SheetHost()
    private val menuScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
    private val menus = MusicMenus(
        PlayerHands(), sheet, NameHost(), ToastHost(), MusicGo(album = {}, artist = {}),
        object : tv.roxy.tv.api.MusicActions {
            override suspend fun playlists() = emptyList<MusicPlaylist>()
            override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "x", name = name)
            override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id, name = "x")
            override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
            override suspend fun deletePlaylist(id: String) = Unit
            override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id, name = "x")
            override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<MusicTrack> {
                radios += of
                return emptyList()
            }
        },
        menuScope,
    )

    @org.junit.After fun endMenus() = menuScope.cancel()

    private fun held(node: androidx.compose.ui.test.SemanticsNodeInteraction): SheetAsk? {
        sheet.close()
        compose.mainClock.advanceTimeBy(1_000)
        node.performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(1_000)
        return sheet.ask
    }

    @Test fun anythingOnHomeHeldDownOpensItsMenuToQueueIt() {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus) { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(500)
        fun queues(ask: SheetAsk?, title: String) {
            assertEquals(title, ask?.title)
            assertTrue("$title: ${ask?.entries?.map { it.label }}", ask!!.entries.map { it.label }.containsAll(listOf("Play next", "Add to queue")))
        }
        queues(held(compose.onAllNodes(hasTestTag("song-card"), useUnmergedTree = true)[0]), "Blue Hour")
        queues(held(compose.onNode(hasTestTag("added-song"), useUnmergedTree = true)), "A lone song")
        queues(held(compose.onAllNodes(hasText("Tidelands"), useUnmergedTree = true)[0]), "Tidelands")
        queues(held(compose.onAllNodes(hasText("Lo-files"), useUnmergedTree = true)[0]), "Lo-files")
        queues(held(compose.onAllNodes(hasText("Kite"), useUnmergedTree = true)[0]), "Kite")
        queues(held(compose.onAllNodes(hasText("Late drives"), useUnmergedTree = true)[0]), "Late drives")
        assertTrue("an album's menu can play it too", held(compose.onAllNodes(hasText("Tidelands"), useUnmergedTree = true)[0])!!.entries.any { it.label == "Play" })
    }

    // ---- Roxy Wrapped on Home: in its season, until it is put away

    @Test fun wrappedsSeasonIsDecemberAndTheFirstHalfOfJanuary() {
        fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)
        assertEquals(listOf(false, true, true, true, true, false), listOf(d(2026, 11, 30), d(2026, 12, 1), d(2026, 12, 31), d(2027, 1, 1), d(2027, 1, 15), d(2027, 1, 16)).map(WrappedSeason::onHome))
        assertEquals("December: this year", 2026, WrappedSeason.yearOf(d(2026, 12, 16)))
        assertEquals("early January: the year just ended", 2026, WrappedSeason.yearOf(d(2027, 1, 10)))
        assertEquals("out of season, from the Stats page: the year so far", 2027, WrappedSeason.yearOf(d(2027, 6, 1)))
    }

    private fun ms(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day).atStartOfDay(java.time.ZoneId.systemDefault()).plusHours(12).toInstant().toEpochMilli()

    private fun homeOn(nowMs: Long, closed: Set<Int> = emptySet(), onClose: ((Int) -> Unit)? = null) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMusicGoTo provides {}) {
                PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp, nowMs = nowMs, wrappedClosed = closed, onCloseWrapped = onClose) }
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    private fun wrappedShown() = compose.onAllNodes(hasTestTag("wrapped-card")).fetchSemanticsNodes().isNotEmpty()

    @Test fun inSeasonHomeShowsWrappedWithAnX() {
        var closed: Int? = null
        homeOn(ms(2026, 12, 16), onClose = { closed = it })
        assertTrue(wrappedShown())
        assertEquals(1, texts("Your 2026 in music"))
        compose.onNodeWithTag("wrapped-close").performClick()
        assertEquals("put away for its year", 2026, closed)
    }

    @Test fun inJanuaryItIsTheYearJustEnded() {
        homeOn(ms(2027, 1, 10))
        assertEquals(1, texts("Your 2026 in music"))
    }

    @Test fun outOfSeasonOrPutAwayHomeHasNone() {
        homeOn(ms(2027, 6, 1))
        assertTrue(!wrappedShown())
    }

    @Test fun putAwayItStaysAwayThatYear() {
        homeOn(ms(2026, 12, 20), closed = setOf(2026))
        assertTrue(!wrappedShown())
    }

    @Test fun aMixHeldDownOffersItsSongsAndItsArtist() {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus) { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(500)
        val ask = held(compose.onAllNodes(hasTestTag("mix-card"), useUnmergedTree = true)[0])
        assertEquals("Kite mix", ask?.title)
        assertTrue(ask!!.entries.map { it.label }.containsAll(listOf("Play", "Play next", "Add to queue", "Go to artist")))
    }

    @Test fun aMixIsTheSameSongsThroughADayAndAPressPlaysThatMix() {
        val day = java.time.LocalDate.of(2026, 12, 16)
        val a = mixOf("ar1", day)
        assertEquals("artist", a.kind)
        assertEquals("the same through the day", a.seed, mixOf("ar1", day).seed)
        assertTrue("another day, another mix", a.seed != mixOf("ar1", day.plusDays(1)).seed)
        assertTrue("another artist, another mix", a.seed != mixOf("ar2", day).seed)
        for (k in 0 until 400) assertTrue(mixOf("ar$k", day.plusDays(k.toLong())).seed!! in 0L until 2_147_483_647L)
        // A press on the card plays that very mix (the menu's entries ask for the same seed).
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus) { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp, day = day) } } }
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodes(hasTestTag("mix-card"), useUnmergedTree = true)[0].performClick()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("artist ar1 ${a.seed}"), radios.map { "${it.kind} ${it.id} ${it.seed}" })
    }

    @Test fun eachProfileHasItsOwnPutAwayWrapped() {
        assertTrue(wrappedClosedKey("p1") != wrappedClosedKey("p2"))
        assertEquals(wrappedClosedKey("p1"), wrappedClosedKey("p1"))
    }

    @Test fun theDayIsThePagesCalendarsWhenItHasOne() {
        // nowMs says June (no Wrapped); the page's calendar clock says December: the clock wins.
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalMusicGoTo provides {}) { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(full), bottomInset = 0.dp, nowMs = ms(2027, 6, 1), day = java.time.LocalDate.of(2026, 12, 16)) } } }
        compose.mainClock.advanceTimeBy(500)
        assertTrue(wrappedShown())
    }
}
