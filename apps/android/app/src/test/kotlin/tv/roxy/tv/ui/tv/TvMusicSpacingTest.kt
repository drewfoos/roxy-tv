package tv.roxy.tv.ui.tv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost

/**
 * The spacing of the TV's music, measured: what stands under each other has its edges on one
 * line, what stands beside each other is as far apart everywhere, and the remote's highlight
 * changes neither. (Found by the owner looking for it: a search field's ring ate into the
 * field, its edges were not the cards' under it, and the cards found stood 9, 9 and 4 pixels apart.)
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMusicSpacingTest {
    @get:Rule val compose = createComposeRule()
    @After fun after() { FocusMemory.muteUntil = 0L }

    private val hands = TvMusicHands(PlayerHands(), menus = null, sheet = SheetHost(), hearts = null)
    private fun song(i: Int) = MusicTrack(id = "s$i", title = "Song $i", artist = "Kite", artistId = "ar1", durationMs = 180_000)
    private val songs = (1..8).map { songTile(song(it)) }
    private val albums = (1..8).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it", artist = "Kite")) }
    private val artists = (1..10).map { artistTile(MusicArtist(id = "ar$it", name = "Artist $it")) }
    /** 2 dp are 4 pixels here; the frame about a card is 6. */
    private val frame = 6f

    private fun page(shelf: String, tiles: List<MusicTile> = emptyList(), found: Shown<List<MusicTile>>? = null, now: NowPlaying = NowPlaying()) {
        compose.setContent { TvMusicPage { TvMusicLibraryBody(shelves(), shelf, Shown.Ready(tiles), now, hands, onShelf = {}, onRetry = {}, words = "ki", found = found) } }
        compose.waitForIdle()
    }

    private fun boxes(tag: String): List<Rect> = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
    private fun box(tag: String): Rect = boxes(tag).single()

    /** The cards of [tag] without the room of their frames: what is seen of them. */
    private fun cards(): List<Rect> = boxes("music-tile").map { Rect(it.left + frame, it.top + frame, it.right - frame, it.bottom - frame) }

    private fun even(cards: List<Rect>, what: String): Float {
        val lines = cards.groupBy { it.top }.toSortedMap().values.map { l -> l.sortedBy { it.left } }
        val gaps = lines.flatMap { l -> l.zipWithNext { a, b -> b.left - a.right } }
        assertTrue("$what: the cards beside each other are as far apart everywhere: $gaps", gaps.isNotEmpty() && gaps.max() - gaps.min() <= 1.01f)
        return gaps.average().toFloat()
    }

    @Test fun whatASearchFindsStandsOnTheFieldsOwnEdges() {
        page(SEARCH_SHELF, found = Shown.Ready(albums.take(4) + songs.take(4)))
        val field = box("music-search")
        val cards = cards()
        assertEquals("the first card begins where the field does", field.left, cards.minOf { it.left }, 0.6f)
        assertEquals("the last card ends where the field does", field.right, cards.maxOf { it.right }, 1.1f)
        val gap = even(cards, "found")
        // Down as across: the songs found are two lines of rows.
        val rows = cards.filter { it.width > 2 * it.height }.sortedWith(compareBy({ it.top }, { it.left }))
        assertEquals("as far apart down as across", gap, rows[2].top - rows[0].bottom, 1.1f)
    }

    @Test fun aShelfsTilesStandAsFarApartDownAsAcross() {
        page("albums", albums)
        val cards = cards()
        val gap = even(cards, "albums")
        val tops = cards.map { it.top }.distinct().sorted()
        assertTrue(tops.size >= 2)
        assertEquals("as far apart down as across", gap, tops[1] - cards.first { it.top == tops[0] }.bottom, 1.1f)
        assertEquals("the order's button ends where the tiles do", cards.maxOf { it.right }, box("head-sort").right, 1.1f)
    }

    @Test fun theClosedPlayersCardIsAsWideAsTheListOverIt() {
        page("albums", albums, now = NowPlaying(track = song(1), playing = false, index = 0, count = 1))
        val row = box("shelf-albums")
        val card = box("music-playing-row")
        assertEquals(row.left, card.left + frame, 0.6f)
        assertEquals(row.right, card.right - frame, 0.6f)
    }

    private fun middle(r: Rect) = r.center.y

    @Test fun aPagesFirstLineIsOneLine() {
        val shelf = androidx.compose.runtime.mutableStateOf("albums")
        compose.setContent { TvMusicPage { TvMusicLibraryBody(shelves(), shelf.value, Shown.Ready(albums), NowPlaying(), hands, onShelf = {}, onRetry = {}, home = Shown.Ready(listOf(MusicRow("mixes", "Mixes", null, TileForm.Cover, albums)))) } }
        compose.waitForIdle()
        val name = middle(box("music-name-of-all"))
        assertEquals("a list's name beside the side list's", name, middle(box("head-name")), 1.1f)
        assertEquals("and its button", name, middle(box("head-sort")), 1.1f)
        shelf.value = SEARCH_SHELF
        compose.waitForIdle()
        assertEquals("the search's field", name, middle(box("music-search")), 1.1f)
        shelf.value = HOME_SHELF
        compose.waitForIdle()
        assertEquals("Home's first head", name, middle(compose.onNodeWithText("Mixes", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot), 1.1f)
    }

    // Seen by the owner on the TV: the frame about a mix stood right under the word "Mixes".
    @Test fun theFrameStandsClearOfTheHeadOverItAndNearerToItThanToTheRowAbove() {
        val mix = MusicTile("mix:1", "Kite mix", "Songs like theirs", null)
        val rows = listOf(MusicRow("mixes", "Mixes", null, TileForm.Mix, listOf(mix)), MusicRow("quick", "Jump back in", null, TileForm.Song, songs))
        compose.setContent { TvMusicPage { TvMusicLibraryBody(shelves(), HOME_SHELF, Shown.Ready(emptyList()), NowPlaying(), hands, onShelf = {}, onRetry = {}, home = Shown.Ready(rows)) } }
        compose.waitForIdle()
        fun head(words: String) = compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val tiles = boxes("music-tile").sortedBy { it.top } // as large as their frames
        val under = listOf(tiles.first().top - head("Mixes").bottom, tiles.last().top - head("Jump back in").bottom)
        assertEquals("under each head alike", under[0], under[1], 1.1f)
        assertTrue("clear of the head: ${under[0] / 2} dp", under[0] >= 24)
        val over = head("Jump back in").top - tiles.first().bottom
        assertTrue("nearer to its own cards (${under[0]}) than to the row above ($over)", over >= under[0] + 8)
    }

    // A name in Japanese is drawn in the system's letters, whose lines are taller: its card was taller, and the row grew as it came into view.
    @Test fun aCardIsAsTallWhateverItsNameIsWrittenIn() {
        val names = listOf("Kite", "\u30a4\u30f3\u30d5\u30a7\u30eb\u30ce", "Zenzenzense \u524d\u524d\u524d\u4e16", "\u0e40\u0e1e\u0e25\u0e07", "\u0623\u063a\u0646\u064a\u0629")
        compose.setContent {
            TvMusicPage {
                androidx.compose.foundation.layout.Row {
                    for (form in listOf(TileForm.Song, TileForm.Cover, TileForm.Round, TileForm.Mix)) androidx.compose.foundation.layout.Column {
                        for (n in names) Box(Modifier.testTag("as-$form")) { TvMusicTile(MusicTile("k$n", n, n, null, note = if (form == TileForm.Cover) n else null), playing = false, onClick = {}, width = 40.dp, form = form) }
                    }
                }
            }
        }
        compose.waitForIdle()
        for (form in listOf(TileForm.Song, TileForm.Cover, TileForm.Round, TileForm.Mix)) {
            val tall = boxes("as-$form").map { it.height }
            assertEquals(names.size, tall.size)
            assertEquals("$form: $tall", 1, tall.distinct().size)
        }
    }

    @Test fun anAlbumsSongsBeginWhereItsCoverDoes() {
        compose.setContent { TvMusicPage { TvMusicSongsBody(TvSongs("Tidelands", "Kite", (1..9).map(::song)), NowPlaying(), hands) } }
        compose.waitForIdle()
        assertEquals(box("songs-cover").top, boxes("music-row").minOf { it.top } + frame, 0.6f)
    }

    @Test fun whatIsLitInAMenuStandsAsFarFromEverySideOfIt() {
        val ask = tv.roxy.tv.ui.phone.music.SheetAsk("Song 1", "Kite", listOf("Play next", "Add to queue", "Like", "Go to album").map { tv.roxy.tv.ui.phone.music.SheetEntry(it) {} })
        compose.setContent { TvMusicPage { TvMusicMenuBody(ask, onPick = {}) } }
        compose.waitForIdle()
        val menu = box("music-menu")
        val entries = boxes("menu-entry")
        assertEquals(4, entries.size)
        val left = entries.filter { it.left < menu.center.x }.map { it.left - menu.left }
        val right = entries.filter { it.right > menu.center.x }.map { menu.right - it.right }
        assertEquals("at the left the pair and the entries under it alike", setOf(24f), left.toSet())
        assertEquals("at the right", setOf(24f), right.toSet())
        assertEquals("at the foot", 24f, menu.bottom - entries.maxOf { it.bottom }, 0.6f)
    }

    @Test fun thePlayersButtonsStandClearOfTheLineOverThem() {
        val queue = tv.roxy.tv.music.PlayQueue(entries = listOf(tv.roxy.tv.music.QueueEntry(1, song(1))), index = 0)
        compose.mainClock.autoAdvance = false
        compose.setContent { TvNowPlaying(NowPlaying(track = song(1), playing = true, index = 0, count = 1), queue, null, hands, lyrics = { error("none asked for") }) }
        compose.mainClock.advanceTimeBy(500)
        val line = box("now-seek") // as large as its highlight
        val play = compose.onNode(androidx.compose.ui.test.hasContentDescription("Pause")).fetchSemanticsNode().boundsInRoot
        assertEquals("between the line and Play", 24f, play.top - line.bottom, 0.6f)
        // With its times it is three quarters of the screen (all of it was too wide on a large TV, two thirds looked cut short), in the middle, and the buttons end where it does.
        val time = box("now-position")
        assertEquals("the line and its times", 1440f, 2 * (960f - time.left), 0.6f)
        assertEquals("in the middle", 960f, line.center.x, 2f)
        fun button(says: String) = compose.onNode(androidx.compose.ui.test.hasContentDescription(says)).fetchSemanticsNode().boundsInRoot
        assertEquals("the last button ends with it", 1920f - time.left, button("Queue").right, 0.6f)
        assertTrue("and all of it is on the screen, with room under it", box("now-caption").bottom <= 1080 - 40)
    }

    @Test fun theSongAndWhatStandsBesideItShareTheScreen() {
        val queue = tv.roxy.tv.music.PlayQueue(entries = (1..9).map { tv.roxy.tv.music.QueueEntry(it.toLong(), song(it)) }, index = 0)
        compose.mainClock.autoAdvance = false
        compose.setContent { TvNowPlaying(NowPlaying(track = song(1), playing = true, index = 0, count = 9), queue, null, hands, lyrics = { error("none asked for") }, side = PlayerSide.Lyrics) }
        compose.mainClock.advanceTimeBy(500)
        val card = box("now-beside")
        val time = box("now-position")
        val line = box("now-seek")
        fun button(says: String) = compose.onNode(androidx.compose.ui.test.hasContentDescription(says)).fetchSemanticsNode().boundsInRoot
        assertEquals("as far from the edge at the right as at the left", time.left, 1920f - card.right, 0.6f)
        assertTrue("the buttons end where the line does, clear of the card", button("Queue").right <= card.left - 48 && button("Queue").right > line.right)
        // What it is for: less than an eighth of the screen's width has nothing on it.
        val empty = 1920f - (button("Queue").right - time.left) - card.width
        assertTrue("$empty", empty < 1920f / 8)
        assertTrue("all of it on the screen, with room under it", box("now-caption").bottom <= 1080 - 40)
    }

    // ---- the highlight

    private fun pixels(): android.graphics.Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

    /** The pixels of [colour] on the line through [y], as stretches. */
    private fun android.graphics.Bitmap.stretches(y: Int, colour: Color): List<IntRange> {
        val want = colour.value.shr(32).toInt()
        val at = (0 until width).filter { getPixel(it, y) == want }
        return at.fold(ArrayList<IntRange>()) { l, x -> if (l.isNotEmpty() && l.last().last == x - 1) l[l.lastIndex] = l.last().first..x else l += x..x; l }
    }

    private fun aField() {
        compose.setContent {
            Box(Modifier.padding(40.dp)) {
                TvTextField("", {}, placeholder = "Search", shape = RoundedCornerShape(50), background = Color.Blue, accent = Color.Red, textColor = Color.White, placeholderColor = Color.White, inset = 18.dp, modifier = Modifier.testTag("field").width(300.dp))
            }
        }
        compose.waitForIdle()
    }

    // Found beside it: a playlist's new name was typed in front of its old one.
    @Test fun aFieldWithWordsInItIsTypedOnFromTheirEnd() {
        val said = androidx.compose.runtime.mutableStateOf("Late drives")
        compose.setContent { TvTextField(said.value, { said.value = it.take(20) }, placeholder = "Name", editRequest = 1) }
        compose.waitForIdle()
        val field = compose.onNode(androidx.compose.ui.test.hasSetTextAction())
        field.performTextInput(" home")
        compose.waitForIdle()
        assertEquals("Late drives home", said.value)
        // Words cut by the page (a name has a longest length): the cursor stays behind them.
        field.performTextInput(" again")
        compose.waitForIdle()
        assertEquals("Late drives home aga", said.value)
        // Changed from outside (cleared): from there on.
        said.value = ""
        compose.waitForIdle()
        field.performTextInput("New")
        compose.waitForIdle()
        assertEquals("New", said.value)
    }

    @Test fun wordsThePageChangesAsTheyAreTypedAreTypedOnFromTheirEnd() {
        val said = androidx.compose.runtime.mutableStateOf("")
        compose.setContent { TvTextField(said.value, { said.value = it.uppercase() }, placeholder = "Name", editRequest = 1) }
        for (c in listOf("a", "b", "c")) { compose.waitForIdle(); compose.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput(c) }
        compose.waitForIdle()
        assertEquals("ABC", said.value)
    }

    @Test fun aFieldIsAsLargeWithTheRemoteOnItAndItsRingStandsAboutIt() {
        aField()
        val field = box("field")
        val words = compose.onNodeWithText("Search", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val y = field.center.y.toInt()
        // At rest: the field alone, from edge to edge (a pixel at a round end is a blend of the two sides).
        assertEquals(emptyList<IntRange>(), pixels().stretches(y, Color.Red))
        val rest = pixels().stretches(y, Color.Blue).let { it.first().first to it.last().last }
        assertEquals(field.left, rest.first.toFloat(), 1f)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        val on = pixels()
        assertEquals("the field is as wide as it was", rest, on.stretches(y, Color.Blue).let { it.first().first to it.last().last })
        val ring = on.stretches(y, Color.Red)
        assertEquals("a ring at each end", 2, ring.size)
        assertTrue("and it stands about the field: $ring, $field", ring[0].last < field.left + 1 && ring[1].first > field.right - 2 && ring.all { it.last - it.first in 3..6 })
        assertEquals("its words stand where they stood", words, compose.onNodeWithText("Search", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)
        // OK, and it is typed in: the same ring.
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals("typed in: as before", field, box("field"))
        assertTrue("the same ring", pixels().stretches(y, Color.Red).containsAll(ring))
    }
}
