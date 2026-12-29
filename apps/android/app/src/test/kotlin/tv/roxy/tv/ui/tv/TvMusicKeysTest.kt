package tv.roxy.tv.ui.tv

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.QueueEntry
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost

/** The TV's music by the remote's keys: every key goes where the eye says it will, and none of them leaves the remote on nothing. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMusicKeysTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    /** A TV, to Compose too: there a list keeps what the remote is on well up the screen, and so runs on to its very end. */
    @Before fun aTv() { shadowOf(compose.activity.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true) }
    @After fun after() { FocusMemory.muteUntil = 0L }

    private val did = ArrayList<String>()
    private val opened = ArrayList<Route>()
    private var at = 60_000L
    private val player = PlayerHands(
        toggle = { did += "toggle" }, next = { did += "next" }, previous = { did += "previous" }, seekTo = { did += "seek ${it / 1000}"; at = it }, position = { at }, duration = { 200_000 },
        play = { l, i, _ -> did += "play ${l[i].title} of ${l.size}" }, shuffle = { l, _ -> did += "shuffle ${l.size}" }, jump = { did += "jump $it" },
    )
    private val hands = TvMusicHands(player, menus = null, sheet = SheetHost(), hearts = null, open = { opened += it })
    private fun song(i: Int) = MusicTrack(id = "s$i", title = "Song $i", artist = "Kite", artistId = "ar1", durationMs = 200_000, lyrics = "synced")
    private val songs = (1..30).map(::song)
    private val albums = (1..12).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it", artist = "Kite")) }

    // ---- the remote

    private fun settle(ms: Long = 400) = repeat((ms / 50).toInt()) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(50)
        compose.waitForIdle()
    }
    private fun goBack() { compose.activity.onBackPressedDispatcher.onBackPressed(); settle() }
    private fun press(vararg keys: Long) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(Key(k)) }; settle() } }
    private val up = Key.DirectionUp.keyCode
    private val down = Key.DirectionDown.keyCode
    private val left = Key.DirectionLeft.keyCode
    private val right = Key.DirectionRight.keyCode
    private val Right = Key.DirectionRight
    private val ok = Key.DirectionCenter.keyCode

    /** What the remote is on: its first words, else what it is called, else its tag. "nothing" when it is on nothing. */
    private fun on(): String {
        val n = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull() ?: return "nothing"
        fun words(n: SemanticsNode): String? = n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: n.children.firstNotNullOfOrNull(::words)
        return n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: words(n) ?: n.config.getOrNull(SemanticsProperties.TestTag) ?: "?"
    }
    private fun goes(key: Long, to: String) { val from = on(); press(key); assertEquals("from “$from”", to, on()) }

    private fun library(first: String, now: NowPlaying = NowPlaying(), found: Shown<List<MusicTile>>? = null, rows: List<MusicRow>? = null, albums: List<MusicTile> = this.albums) {
        val shelf = mutableStateOf(first)
        compose.mainClock.autoAdvance = false
        show(rail = true) {
            TvMusicLibraryBody(
                shelves(), shelf.value, Shown.Ready(if (shelf.value == "songs") songs.map(::songTile) else albums), now, hands, onShelf = { shelf.value = it }, onRetry = {}, words = "ki", found = found,
                home = Shown.Ready(rows ?: listOf(MusicRow("quick", "Jump back in", null, TileForm.Song, songs.take(12).map(::songTile)), MusicRow("explore", "Explore", null, TileForm.Cover, albums), MusicRow("most", "Most played", null, TileForm.Song, songs.drop(12).take(10).map(::songTile)))),
            )
        }
    }
    private fun show(rail: Boolean, page: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { TvShell(current = if (rail) RailPage.Music else null, onSelect = {}, onSwitchProfile = {}, music = true) { TvMusicPage { page() } } }
        settle(700)
        if (rail) { compose.onNodeWithTag("rail-Music").performClick(); settle(700) }
    }

    // ---- the library

    @Test fun theListAtTheSideAndWhatItShows() {
        library("home", now = NowPlaying(track = song(1), playing = false, index = 0, count = 3))
        assertEquals("the page opens on its list", "Home", on())
        goes(up, "Search")
        goes(up, "Search")
        for (s in listOf("Home", "Songs", "Albums", "Artists", "Playlists", "Genres")) goes(down, s)
        press(down)
        compose.onNodeWithTag("music-playing-row").let { assertEquals("the song in the player is the list's foot", "Song 1", on()) }
        press(ok)
        assertEquals(listOf<Route>(Route.MusicPlaying), opened)
        goes(down, "Song 1")
        for (s in listOf("Genres", "Playlists", "Artists", "Albums")) goes(up, s)
        goes(right, "Album 1")
        goes(right, "Album 2")
        goes(down, "Album 6")
        goes(up, "Album 2")
        goes(up, "Sorted by Artist. Choose another order")
        goes(up, "Sorted by Artist. Choose another order")
        goes(down, "Album 2")
        goes(left, "Album 1")
        goes(left, "Albums")
        // In again: where it was.
        goes(right, "Album 1")
    }

    @Test fun theSongsAndTheirButtons() {
        library("songs")
        goes(right, "Song 1")
        goes(right, "Song 2")
        goes(up, "Play")
        goes(right, "Shuffle")
        goes(right, "Sorted by Title. Choose another order")
        press(left, ok, left, ok)
        assertEquals(listOf("shuffle 30", "play Song 1 of 30"), did)
        goes(left, "Songs")
        did.clear()
        goes(right, "Song 2")
        press(down, down, ok)
        assertEquals(listOf("play Song 6 of 30"), did)
    }

    /** Down past the last row went over to the song in the player, at the foot of the list on the left, and OK then opened its page. */
    @Test fun downAtTheEndOfAListStaysThere() {
        val now = NowPlaying(track = song(1), playing = false, index = 0, count = 3)
        fun toTheEnd(last: String) { repeat(20) { press(down) }; assertEquals(last, on()) }
        library("albums", now, albums = (1..65).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it", artist = "Kite")) })
        goes(right, "Album 1")
        toTheEnd("Album 65")
        goes(up, "Album 61")
        goes(right, "Album 62")
        // The other lists, and Home, whose last row ends the page.
        press(left)
        goes(left, "Albums")
        goes(up, "Songs")
        goes(right, "Song 1")
        toTheEnd("Song 29")
        goes(left, "Songs")
        press(up)
        assertEquals("Home", on())
        press(right, down, down, down, down)
        assertEquals("Song 13", on())
    }

    /** Held down, the remote came out in another column than it went in (GridKeys). */
    @Test fun aHeldKeyKeepsItsColumnInTheAlbums() {
        library("albums", albums = (1..64).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it", artist = "Kite")) })
        press(right, right, right)
        assertEquals("Album 3", on())
        fun held(key: Long, n: Int) = List(n) { compose.onRoot().performKeyInput { pressKey(Key(key), 0) }; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(16); compose.waitForIdle(); on() }
        assertEquals((1..15).map { "Album ${3 + 4 * it}" }, held(down, 15))
        settle()
        assertEquals((14 downTo 0).map { "Album ${3 + 4 * it}" }, held(up, 15))
    }

    @Test fun homeGoesByRowsAndEachIsAsItWasLeft() {
        library("home")
        goes(right, "Song 1")
        press(right, right)
        assertEquals("Song 3", on())
        goes(down, "Album 1")
        goes(right, "Album 2")
        goes(down, "Song 13")
        goes(down, "Song 13")
        goes(up, "Album 2")
        goes(up, "Song 3")
        goes(up, "Song 3")
        press(left, left)
        assertEquals("Song 1", on())
        goes(left, "Home")
        goes(right, "Song 1")
        // To a row's end: there it ends.
        press(*LongArray(14) { right })
        assertEquals("Song 12", on())
        press(ok)
        assertEquals(listOf("play Song 12 of 12"), did)
    }

    // A row of two cards over a long one: past its end there are cards further right, but not in it, and over the first row there is the list at the side.
    @Test fun aShortRowEndsWhereItsLastCardDoes() {
        library("home", rows = listOf(MusicRow("mixes", "Mixes", null, TileForm.Cover, albums.take(2)), MusicRow("quick", "Jump back in", null, TileForm.Song, songs.take(12).map(::songTile))))
        goes(right, "Album 1")
        goes(up, "Album 1")
        goes(right, "Album 2")
        goes(right, "Album 2")
        goes(up, "Album 2")
        goes(down, "Song 1")
    }

    @Test fun theSearchAndWhatItFound() {
        library(SEARCH_SHELF, found = Shown.Ready(songs.take(3).map(::songTile) + albums.take(2)))
        settle()
        press(right)
        assertTrue("the field first: ${on()}", compose.onNodeWithTag("music-search").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
        goes(down, "Song 1")
        goes(right, "Song 2")
        press(down, down)
        assertTrue(on(), on().startsWith("Album"))
        press(up, up, up)
        assertTrue("and up to the field again: ${on()}", compose.onNodeWithTag("music-search").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true)
        goes(left, "Search")
    }

    // ---- a page of songs

    @Test fun aPageOfSongs() {
        show(rail = false) { TvMusicSongsBody(TvSongs("Tidelands", "Kite", songs), NowPlaying(), hands) }
        assertEquals("the page opens on its Play", "Play", on())
        goes(up, "Play")
        goes(left, "Play")
        goes(right, "Shuffle")
        goes(right, "1") // (the first song, whose cover says its place)
        press(down, down, ok)
        assertEquals(listOf("play Song 3 of 30"), did)
        goes(left, "Shuffle")
        goes(right, "3")
        goes(left, "Shuffle")
        goes(down, "3")
    }

    // A song or two end above the buttons beside them: Down went back to those.
    @Test fun aShortPageOfSongsEndsAtItsLast() {
        show(rail = false) { TvMusicSongsBody(TvSongs("Tidelands", "Kite", songs.take(2)), NowPlaying(), hands) }
        press(right)
        goes(right, "1")
        goes(down, "2")
        goes(down, "2")
        goes(up, "1")
        goes(left, "Shuffle")
    }

    // The same with the search's field and what it found.
    @Test fun downAtTheEndOfWhatASearchFoundStaysThere() {
        library("search", NowPlaying(track = song(1), playing = false, index = 0, count = 3), found = Shown.Ready(albums))
        press(right, down)
        repeat(8) { press(down) }
        assertTrue(on(), on() in setOf("Album 9", "Album 10", "Album 11", "Album 12"))
    }

    // ---- what plays

    private val now = mutableStateOf(NowPlaying(track = song(1), playing = true, index = 0, count = 5))
    private val queue = mutableStateOf(PlayQueue(entries = songs.take(5).mapIndexed { i, t -> QueueEntry(i + 1L, t) }, index = 0))
    private val side = mutableStateOf(PlayerSide.None)
    private fun player() = show(rail = false) {
        TvNowPlaying(now.value, queue.value, null, hands, side = side.value, onSide = { side.value = it }, lyrics = { Lyrics(source = "file", synced = true, lines = (0 until 20).map { LyricLine(it * 10_000L, "Line $it") }) })
    }
    private fun caption() = compose.onNodeWithTag("now-caption").fetchSemanticsNode().config[SemanticsProperties.Text].first().text

    @Test fun thePlayersButtonsAndItsLine() {
        player()
        assertEquals("Pause", on())
        press(ok)
        goes(right, "Next")
        goes(right, "Repeat is off")
        goes(right, "Lyrics")
        goes(right, "Queue")
        goes(right, "Queue")
        goes(down, "Queue")
        goes(up, "Where the song is")
        assertEquals("Left and Right move through the song", caption())
        goes(down, "Queue")
        press(left, left, left, left, left, left)
        assertEquals("Shuffle", on())
        goes(left, "Shuffle")
        assertEquals(listOf("toggle"), did)
    }

    @Test fun severalPressesOnTheLineAreOneMove() {
        player()
        press(up)
        repeat(3) { compose.onRoot().performKeyInput { pressKey(this@TvMusicKeysTest.Right) }; settle(150) }
        assertEquals("nothing yet: the presses may go on", emptyList<String>(), did)
        settle()
        assertEquals(listOf("seek 90"), did)
        press(left)
        assertEquals(listOf("seek 90", "seek 80"), did)
        assertEquals("the remote stays on the line", "Where the song is", on())
        // To the end: the line stops short of it, so the next song does not begin by itself.
        did.clear()
        repeat(16) { compose.onRoot().performKeyInput { pressKey(this@TvMusicKeysTest.Right) }; settle(50) }
        settle()
        assertEquals(listOf("seek 198"), did)
        press(ok)
        assertEquals(listOf("seek 198", "toggle"), did)
    }

    @Test fun theQueueBesideThePlayer() {
        player()
        press(right, right, right, right)
        press(ok)
        settle()
        assertEquals("opened, the remote is in it, on the song that plays", "Song 1", name())
        press(down, down)
        assertEquals("Song 3", name())
        press(ok)
        assertEquals(listOf("jump 2"), did)
        goes(left, "Queue")
        press(right)
        assertEquals("in again: the row it was on", "Song 3", name())
        // A row taken out with the remote on it: the one in its place has the remote.
        queue.value = queue.value.copy(entries = queue.value.entries.filter { it.key != 3L })
        settle()
        assertEquals("Song 4", name())
        goBack()
        assertEquals("Back leads out of the queue, to its button", "Queue", on())
        compose.onNodeWithTag("now-queue").assertExists()
        press(ok)
        assertEquals("and that puts it away", PlayerSide.None, side.value)
        assertEquals("Queue", on())
        compose.onAllNodes(hasTestTag("now-queue")).assertCountEquals(0)
    }

    @Test fun backFromTheButtonsLeavesThePlayerWithWhatStandsBesideIt() {
        side.value = PlayerSide.Lyrics
        player()
        assertEquals("opened, the remote is on Pause", "Pause", on())
        assertFalse("nothing of the page's takes Back", compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        press(right, right, right, right, right)
        assertEquals("Line 6", on())
        assertTrue(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        goBack()
        assertEquals("Lyrics", on())
        assertFalse(compose.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        assertEquals("what was chosen stands", PlayerSide.Lyrics, side.value)
    }

    // The words are what stands there at first; a song that has none left that half of the screen saying so.
    @Test fun aSongWithoutWordsHasTheQueueThere() {
        side.value = PlayerSide.Lyrics
        val sung = now.value
        now.value = sung.copy(track = song(1).copy(lyrics = null))
        player()
        compose.onNodeWithTag("now-queue").assertExists()
        assertEquals("the choice is as it was: the next song with words shows them", PlayerSide.Lyrics, side.value)
        now.value = sung
        settle()
        compose.onNodeWithTag("now-lyrics").assertExists()
        compose.onAllNodes(hasTestTag("now-queue")).assertCountEquals(0)
    }

    @Test fun theQueueDoesNotGoFromUnderTheRemoteWhenASongWithWordsBegins() {
        side.value = PlayerSide.Lyrics
        val sung = now.value
        now.value = sung.copy(track = song(1).copy(lyrics = null))
        player()
        press(right, right, right, right, right, down)
        assertEquals("Song 2", name())
        now.value = sung.copy(track = song(2), index = 1)
        settle()
        assertEquals("the remote is where it was", "Song 2", name())
        press(left)
        compose.onNodeWithTag("now-lyrics").assertExists()
    }

    @Test fun theWordsBesideThePlayer() {
        player()
        press(right, right, right, ok)
        settle()
        assertEquals("opened, the remote stays on the button: they are read, not pressed", "Lyrics", on())
        press(right, right)
        assertEquals("the line being sung", "Line 6", on())
        press(down, ok)
        assertEquals(listOf("seek 70"), did)
        goes(left, "Lyrics")
        press(ok)
        assertEquals("Lyrics", on())
        compose.onAllNodes(hasTestTag("now-lyrics")).assertCountEquals(0)
    }

    /** A queue's row by its song (its first words are its place). */
    private fun name(): String {
        val n = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().lastOrNull() ?: return "nothing"
        fun all(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() + n.children.flatMap(::all)
        return all(n).firstOrNull { it.startsWith("Song") } ?: "nothing of a song"
    }
}
