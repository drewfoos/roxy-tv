package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The slim bar over a list (the reference's form): how many there are as a chip at the
 * left, with shuffle and play before it where the list is songs; what it is sorted by
 * and which way as one pill of two halves at the right.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class ListBarTest {
    @get:Rule val compose = createComposeRule()
    private val did = ArrayList<String>()
    private val sorts = listOf(SortChoice("title", "Title"), SortChoice("added", "Date added"))

    @Test fun aListOfSongsIsPlayedAndShuffledFromItsBar() {
        var songs by mutableStateOf(true)
        compose.setContent {
            PhoneTheme {
                OrderRow(
                    sorts, Order("title"), count = "9 songs",
                    onPlay = if (songs) ({ did += "play" }) else null, onShuffle = if (songs) ({ did += "shuffle" }) else null,
                    onSort = { did += "sort $it" }, onTurn = { did += "turn" },
                )
            }
        }
        compose.onNodeWithTag("list-count").assertExists()
        compose.onNodeWithText("9 songs").assertExists()
        compose.onNodeWithTag("page-shuffle").performClick()
        compose.onNodeWithTag("page-play").performClick()
        compose.onNodeWithTag("order-turn").performClick()
        assertEquals(listOf("shuffle", "play", "turn"), did)
        // A list of albums or artists is not something to play: its bar has the count and the order alone.
        songs = false
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("page-play")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("page-shuffle")).assertCountEquals(0)
        compose.onNodeWithTag("list-count").assertExists()
    }

    @Test fun aPageOfSongsHasPlayNextAndAddToQueueAmongItsSmallButtons() {
        fun song(id: String) = tv.roxy.tv.api.MusicTrack(id = id, title = "Song $id", artist = "Kite")
        val toast = ToastHost()
        val hands = PlayerHands(playNext = { did += "next " + it.joinToString("") { t -> t.id } }, playLast = { did += "last " + it.joinToString("") { t -> t.id } })
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalPlayer provides hands, LocalToast provides toast) { PlayButtons(listOf(song("a"), song("b"), song("c")), tv.roxy.tv.music.PlayedFrom.album("al1")) }
            }
        }
        compose.onNodeWithTag("page-next").performClick()
        assertEquals("3 songs playing next", toast.said?.second)
        compose.onNodeWithTag("page-queue").performClick()
        assertEquals("3 songs added to the queue", toast.said?.second)
        assertEquals(listOf("next abc", "last abc"), did)
    }

    @Test fun everyTabOfTheMusicsBarSaysItsNameAsTheShowsBarDoes() {
        compose.setContent { PhoneTheme { MusicBottomBar(tv.roxy.tv.ui.phone.Side.Music.tabs, tv.roxy.tv.ui.phone.Tab.MusicHome, "Drew", null, onSelect = {}) } }
        for (name in listOf("Home", "Library", "Playlists", "Search", "Account")) compose.onAllNodes(androidx.compose.ui.test.hasText(name), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun whatIsSaidCanOfferOneThingToDoAndStaysLongEnoughToReachIt() {
        var undone = 0
        val toast = ToastHost()
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { ToastLayer(toast, bottomInset = 0.dp) } }
        toast.show("Music closed", ToastAction("Undo") { undone++ })
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(TOAST_SHOWN_MS + 400)
        compose.onNodeWithText("Music closed").assertExists() // a plain saying would be gone by now
        compose.onNodeWithTag("music-toast-action").performClick()
        assertEquals(1, undone)
        assertEquals("and it has been answered: it goes", null, toast.said)
        // Left alone, it goes by itself, and takes its offer with it.
        toast.show("Music closed", ToastAction("Undo") { undone++ })
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(TOAST_WITH_ACTION_MS + 400)
        assertEquals(listOf<Any?>(null, null), listOf(toast.said, toast.action))
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi") fun onANarrowPhoneTheLesserButtonsGiveWayAndEveryButtonIsAFingerWide() {
        assertEquals(listOf(2, 2, 1, 1, 0), listOf(412, 340, 339, 286, 285).map { extraButtons(it) })
        fun song(id: String) = tv.roxy.tv.api.MusicTrack(id = id, title = "Song $id", artist = "Kite")
        compose.setContent { PhoneTheme { PlayButtons(listOf(song("a")), tv.roxy.tv.music.PlayedFrom.album("al1")) } }
        compose.onNodeWithTag("page-next").assertExists()
        compose.onAllNodes(hasTestTag("page-queue")).assertCountEquals(0) // still in the page's menu
        for (tag in listOf("page-play", "page-shuffle", "page-next")) {
            val box = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertEquals("$tag is as tall as a finger", 48f, (box.bottom - box.top).value, 0.6f)
            assertEquals(48f, (box.right - box.left).value, 0.6f)
            assertEquals("and on the screen", true, box.right.value <= 320.5f && box.left.value >= 0f)
        }
    }

    @Test fun theShowsBarWearsTheMusicsColoursWhileTheMusicsBarLiesOnIt() {
        val music = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            PhoneTheme { tv.roxy.tv.ui.phone.BottomBar(tv.roxy.tv.ui.phone.Tab.Home, "Drew", null, look = if (music.value) MusicLook(androidx.compose.ui.graphics.Color(0xFF9A4A32)) else null, onSelect = {}) }
        }
        compose.onNodeWithTag("bar-in-its-own-colours").assertExists()
        music.value = true
        compose.waitForIdle()
        compose.onNodeWithTag("bar-in-music-colours").assertExists()
    }

    @Test fun whatWasFoundIsCountedOnChipsThatNarrowIt() {
        assertEquals(listOf(true, true, false), listOf(showsKind(null, "songs"), showsKind("songs", "songs"), showsKind("albums", "songs")))
        fun song(id: String) = tv.roxy.tv.api.MusicTrack(id = id, title = "Tune $id", artist = "Kite")
        val found = Found.Results("ki", tv.roxy.tv.api.MusicSearch(
            artists = listOf(tv.roxy.tv.api.MusicArtist(id = "ar1", name = "Kite", trackCount = 2)),
            albums = listOf(tv.roxy.tv.api.MusicAlbum(id = "al1", title = "Kites", artist = "Kite")),
            tracks = listOf(song("a"), song("b")),
        ))
        compose.setContent { PhoneTheme { MusicSearchBody("ki", found, bottomInset = 0.dp) } }
        fun texts(t: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(t), useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals("each kind says how many were found, on its chip and beside its head", listOf(1, 1, 1), listOf("Songs  2", "Albums  1", "Artists  1").map { texts(it) })
        assertEquals(listOf(1, 1, 1), listOf("Songs", "Albums", "Artists").map { texts(it) })
        compose.onNodeWithTag("found-albums").performClick()
        compose.waitForIdle()
        assertEquals("the albums alone", listOf(0, 1, 0), listOf("Songs", "Albums", "Artists").map { texts(it) })
        compose.onNodeWithTag("found-albums").performClick()
        compose.waitForIdle()
        assertEquals("pressed again: everything", listOf(1, 1, 1), listOf("Songs", "Albums", "Artists").map { texts(it) })
    }

    @Test fun homeBeginsWithLargeCardsOfMixesAndAPressStartsOne() {
        val asked = ArrayList<String>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val server = object : tv.roxy.tv.api.MusicActions {
            override suspend fun playlists(): List<tv.roxy.tv.api.MusicPlaylist> = emptyList()
            override suspend fun createPlaylist(name: String, trackIds: List<String>) = tv.roxy.tv.api.MusicPlaylist(id = "n", name = name)
            override suspend fun addToPlaylist(id: String, trackIds: List<String>) = tv.roxy.tv.api.MusicPlaylist(id = id)
            override suspend fun renamePlaylist(id: String, name: String) = tv.roxy.tv.api.MusicPlaylist(id = id, name = name)
            override suspend fun deletePlaylist(id: String) = Unit
            override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = tv.roxy.tv.api.MusicPlaylist(id = id)
            override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<tv.roxy.tv.api.MusicTrack> { asked += of.kind + " " + of.id; return listOf(tv.roxy.tv.api.MusicTrack(id = "r1", title = "From the radio")) }
        }
        val hands = PlayerHands(play = { l, i, _ -> did += "play " + l.joinToString("") { it.id } + " from " + i })
        val menus = MusicMenus(hands, SheetHost(), NameHost(), ToastHost(), MusicGo(), server, scope)
        val data = MusicHomeData(home = tv.roxy.tv.api.MusicHome(counts = tv.roxy.tv.api.MusicCounts(tracks = 3, albums = 1, artists = 1)), topArtists = listOf(tv.roxy.tv.api.MusicArtist(id = "ar1", name = "Kite", trackCount = 3)))
        val with = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            PhoneTheme { androidx.compose.runtime.CompositionLocalProvider(LocalMenus provides if (with.value) menus else null) { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) } }
        }
        compose.onAllNodes(hasTestTag("mix-card")).assertCountEquals(0) // a page drawn with nothing to start a radio with offers none
        with.value = true
        compose.waitForIdle()
        compose.onNodeWithText("Kite mix").assertExists()
        // Its picture's place is square, as a cover is: nothing of the cover is cut off. And it is a large card beside a song's.
        val picture = compose.onNodeWithTag("mix-cover", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("as high as it is wide", (picture.right - picture.left).value, (picture.bottom - picture.top).value, 0.6f)
        assertTrue("large beside a song's card", (picture.right - picture.left) > SongCardWidth * 1.5f)
        compose.onNodeWithTag("mix-card").performClick()
        compose.waitForIdle()
        assertEquals(listOf("artist ar1"), asked)
        assertEquals(listOf("play r1 from 0"), did)
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test fun aLoneSongAmongTheAlbumsThatCameInIsACardOfTheirSize() {
        val album = tv.roxy.tv.api.MusicAlbum(id = "al1", title = "An album", artist = "Kite")
        val song = tv.roxy.tv.api.MusicTrack(id = "s1", title = "A single", artist = "Kite")
        val data = MusicHomeData(home = tv.roxy.tv.api.MusicHome(
            counts = tv.roxy.tv.api.MusicCounts(tracks = 3, albums = 1, artists = 1),
            recentlyAdded = listOf(tv.roxy.tv.api.MusicEntry(album = album), tv.roxy.tv.api.MusicEntry(track = song)),
        ))
        compose.setContent { PhoneTheme { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) } }
        val a = compose.onNodeWithText("An album").getUnclippedBoundsInRoot()
        val s = compose.onNodeWithText("A single").getUnclippedBoundsInRoot()
        assertEquals("their names stand on one line across the row", a.top.value, s.top.value, 0.6f)
        val card = compose.onNodeWithTag("added-song").getUnclippedBoundsInRoot()
        assertEquals(AlbumCardWidth.value, (card.right - card.left).value, 0.6f)
    }

    @Test fun aSongsMenuAndHeartAreAThumbWide() {
        var opened = 0
        val hearts = tv.roxy.tv.music.Hearts(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) { _, _, _ -> }
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalHearts provides hearts) { TrackCard(tv.roxy.tv.api.MusicTrack(id = "a", title = "Song a", artist = "Kite"), onMore = { opened++ }) }
            }
        }
        val row = compose.onNodeWithTag("song-more").getUnclippedBoundsInRoot()
        assertEquals("what is pressed for the menu is the whole height of the row", SongRowHeight.value, (row.bottom - row.top).value, 0.6f)
        assertEquals(44f, (row.right - row.left).value, 0.6f)
        assertEquals("and it reaches the screen's edge", 412f, row.right.value, 0.6f)
        val heart = compose.onNodeWithTag("heart").getUnclippedBoundsInRoot()
        assertEquals(listOf(44f, 44f), listOf((heart.right - heart.left).value, (heart.bottom - heart.top).value))
        compose.onNodeWithTag("song-more").performClick()
        assertEquals(1, opened)
        // How long it is and its heart are one group in the row's middle: the heart's picture right under the figures.
        val length = compose.onNodeWithTag("song-length", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val mid = (heart.top + heart.bottom) / 2
        assertTrue("the heart's picture (20 high) begins within 8 dp of the figures' foot", (mid - 10.dp) - length.bottom in 0.dp..8.dp)
        assertEquals("and the two are centred on one line down the row", ((length.left + length.right) / 2).value, ((heart.left + heart.right) / 2).value, 1f)
    }

    @Test fun aSongHeldDownBringsItsMenuAndTheMenuCanGiveItAHeart() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val saved = ArrayList<String>()
        val hearts = tv.roxy.tv.music.Hearts(scope) { kind, id, on -> saved += "$kind $id $on" }
        val server = object : tv.roxy.tv.api.MusicActions {
            override suspend fun playlists(): List<tv.roxy.tv.api.MusicPlaylist> = emptyList()
            override suspend fun createPlaylist(name: String, trackIds: List<String>) = tv.roxy.tv.api.MusicPlaylist(id = "n", name = name)
            override suspend fun addToPlaylist(id: String, trackIds: List<String>) = tv.roxy.tv.api.MusicPlaylist(id = id)
            override suspend fun renamePlaylist(id: String, name: String) = tv.roxy.tv.api.MusicPlaylist(id = id, name = name)
            override suspend fun deletePlaylist(id: String) = Unit
            override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = tv.roxy.tv.api.MusicPlaylist(id = id)
            override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<tv.roxy.tv.api.MusicTrack> = emptyList()
        }
        val sheet = SheetHost()
        val toast = ToastHost()
        val menus = MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), server, scope, hearts = hearts)
        val song = tv.roxy.tv.api.MusicTrack(id = "a", title = "Song a", artist = "Kite")
        var pressed = 0
        compose.setContent {
            PhoneTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalMenus provides menus, LocalHearts provides hearts) {
                    androidx.compose.foundation.layout.Column {
                        TrackCard(song, onMore = { sheet.show(menus.song(song)) }, onClick = { pressed++ })
                        SongCard(song.copy(id = "b", title = "Song b"), onClick = { pressed++ })
                    }
                }
            }
        }
        // A row held down: its menu, and not a press.
        compose.onNodeWithText("Song a").performTouchInput { longClick() }
        assertEquals(listOf<Any?>("Song a", 0), listOf(sheet.ask?.title, pressed))
        // The menu can give the song a heart, and says so; given, it offers to take it back.
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist\u2026", "Like", "Start radio"), sheet.ask!!.entries.map { it.label })
        sheet.ask!!.entries.first { it.label == "Like" }.onSelect()
        assertEquals(listOf("track a true"), saved)
        assertEquals("Added to your liked songs", toast.said?.second)
        assertEquals(true, "Unlike" in menus.song(song).entries.map { it.label })
        // A card of Home held down: its song's menu too.
        sheet.close()
        compose.onNodeWithText("Song b").performTouchInput { longClick() }
        assertEquals("Song b", sheet.ask?.title)
        assertEquals(0, pressed)
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test fun aListThatCannotBeSortedHasItsCountAlone() {
        compose.setContent { PhoneTheme { OrderRow(emptyList(), Order("title"), count = "3 songs", onSort = {}, onTurn = {}) } }
        compose.onNodeWithTag("list-count").assertExists()
        compose.onNodeWithText("3 songs").assertExists()
        compose.onAllNodes(hasTestTag("order-sort")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("order-turn")).assertCountEquals(0)
    }
}
