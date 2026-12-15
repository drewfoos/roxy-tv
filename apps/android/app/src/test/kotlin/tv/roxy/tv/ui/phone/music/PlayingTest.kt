package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * What a press plays (the web's rules: apps/web/src/music/Parts.tsx, pages/Music.tsx): a
 * list's row plays the list from there and the row that plays pauses; a page's Play is a
 * Pause on the page of what plays; one row is marked, never two.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class PlayingTest {
    @get:Rule val compose = createComposeRule()

    private fun song(id: String) = MusicTrack(id = id, title = "Song $id", artist = "Kite", durationMs = 200_000)
    private val tracks = listOf(song("a"), song("b"), song("c"))
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Mara Voss")
    private val from = PlayedFrom.album("al1")

    private val did = ArrayList<String>()
    private val hands = PlayerHands(
        toggle = { did += "toggle" },
        play = { list, i, of -> did += "play " + list.joinToString("") { it.id } + " from " + i + " of " + (of?.let { it.kind + ":" + it.id } ?: "nothing") },
        shuffle = { list, of -> did += "shuffle " + list.joinToString("") { it.id } + " of " + (of?.let { it.kind + ":" + it.id } ?: "nothing") },
    )

    // ---- the rules by themselves

    @Test fun oneRowIsMarkedNeverTwo() {
        val twice = listOf(song("a"), song("b"), song("a")) // a playlist with a song in it twice
        assertEquals("nothing plays", -1, markedRow(twice, NowPlaying(), from))
        assertEquals("a song that is not in the list", -1, markedRow(twice, NowPlaying(song("z"), index = 0, count = 3, from = from), from))
        // The list is what plays: the queue's own place. (Both rows were marked, and a press on the other one paused.)
        assertEquals(2, markedRow(twice, NowPlaying(song("a"), index = 2, count = 3, from = from), from))
        // Played from somewhere else, or from nothing: the first row of that song.
        assertEquals(0, markedRow(twice, NowPlaying(song("a"), index = 2, count = 3, from = PlayedFrom.playlist("p9")), from))
        assertEquals(0, markedRow(twice, NowPlaying(song("a"), index = 2, count = 3), null))
        assertEquals("a list that is not one thing has no place of the queue's to go by", 0, markedRow(twice, NowPlaying(song("a"), index = 2, count = 3), null))
        // Shuffled, or not the same songs any more: the queue's place says nothing of this list's rows.
        assertEquals(0, markedRow(twice, NowPlaying(song("a"), index = 2, count = 3, shuffled = true, from = from), from))
        assertEquals(0, markedRow(twice, NowPlaying(song("a"), index = 2, count = 9, from = from), from))
        assertEquals(1, markedRow(twice, NowPlaying(song("b"), index = 2, count = 3, from = from), from))
    }

    @Test fun aPressOnARowPlaysTheListFromThereTheRowThatPlaysToo() {
        // The song that plays, pressed (in its own list or in another row of Home): it begins again, in that list.
        hands.press(tracks, 1, marked = 1, from = from)
        hands.press(tracks, 2, marked = 1, from = from)
        hands.press(tracks, 0, marked = -1, from = null)
        assertEquals(listOf("play abc from 1 of album:al1", "play abc from 2 of album:al1", "play abc from 0 of nothing"), did)
    }

    @Test fun aPagesPlayIsAPauseOnlyOnThePageOfWhatPlays() {
        assertTrue(pausesHere(NowPlaying(song("a"), playing = true, from = from), from))
        assertTrue("about to play counts: the button shows what was asked for", pausesHere(NowPlaying(song("a"), loading = true, from = from), from))
        assertFalse("paused: Play goes on", pausesHere(NowPlaying(song("a"), from = from), from))
        assertFalse("another album plays", pausesHere(NowPlaying(song("a"), playing = true, from = PlayedFrom.album("other")), from))
        assertFalse("a list that is not one thing never is what plays", pausesHere(NowPlaying(song("a"), playing = true), null))
    }

    // ---- on the pages

    private fun albumPage(now: NowPlaying) {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands, LocalNowPlaying provides now) { PhoneTheme { MusicAlbumBody(Read.Ready(AlbumDetail(album, tracks)), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
    }

    private fun marks() = compose.onAllNodes(hasTestTag("song-current"), useUnmergedTree = true)

    @Test fun onTheAlbumThatPlaysItsSongIsMarkedAndPlayIsAPauseThatGoesOn() {
        albumPage(NowPlaying(tracks[1], playing = true, index = 1, count = 3, from = from))
        marks().assertCountEquals(1)
        compose.onAllNodes(hasTestTag("song-current") and hasContentDescription("Playing"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("page-play") and hasContentDescription("Pause")).performClick()
        assertEquals("not started again from the top", listOf("toggle"), did)
        // The row that plays pauses too; any other plays the album from there.
        compose.onNodeWithText("Song b").performClick()
        compose.onNodeWithText("Song c").performClick()
        // (The page's Play is a Pause there; a press on the row that plays begins its song again, as a press on any row does.)
        assertEquals(listOf("toggle", "play abc from 1 of album:al1", "play abc from 2 of album:al1"), did)
    }

    @Test fun onAnAlbumThatDoesNotPlayPlayStartsItFromItsFirstSongAndShuffleMixesIt() {
        albumPage(NowPlaying(song("z"), playing = true, index = 0, count = 1, from = PlayedFrom.album("other")))
        marks().assertCountEquals(0)
        compose.onNode(hasTestTag("page-play") and hasContentDescription("Play")).performClick()
        compose.onNodeWithTag("page-shuffle").performClick()
        compose.onNodeWithText("Song a").performClick()
        assertEquals(listOf("play abc from 0 of album:al1", "shuffle abc of album:al1", "play abc from 0 of album:al1"), did)
    }

    @Test fun aPausedSongIsStillMarkedAndSaysSo() {
        albumPage(NowPlaying(tracks[0], playing = false, index = 0, count = 3, from = from))
        compose.onAllNodes(hasTestTag("song-current") and hasContentDescription("Paused"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("page-play") and hasContentDescription("Play")).performClick()
        assertEquals("Play goes on with it", listOf("toggle"), did)
    }

    @Test fun aListThatIsNotOneThingAlwaysStartsAnewButStillMarksTheSongThatPlays() {
        compose.mainClock.autoAdvance = false
        val now = NowPlaying(tracks[2], playing = true, index = 2, count = 3)
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands, LocalNowPlaying provides now) { PhoneTheme { MusicLikedBody(Read.Ready(tracks), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
        marks().assertCountEquals(1)
        compose.onNode(hasTestTag("page-play") and hasContentDescription("Play")).performClick()
        compose.onNodeWithText("Song c").performClick()
        assertEquals(listOf("play abc from 0 of nothing", "play abc from 2 of nothing"), did)
    }

    @Test fun aPlaylistPlaysAsItselfAndAnEmptyOneHasNothingToPlay() {
        compose.mainClock.autoAdvance = false
        val list = MusicPlaylist(id = "pl1", name = "Late drives")
        val twice = listOf(song("a").copy(entryId = 1), song("b").copy(entryId = 2), song("a").copy(entryId = 3))
        val now = NowPlaying(twice[2], playing = true, index = 2, count = 3, from = PlayedFrom.playlist("pl1"))
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands, LocalNowPlaying provides now) { PhoneTheme { MusicPlaylistBody(Read.Ready(PlaylistDetail(list, twice)), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
        marks().assertCountEquals(1)
        compose.onNodeWithTag("page-shuffle").performClick()
        assertEquals(listOf("shuffle aba of playlist:pl1"), did)
    }

    @Test fun aPageWithNoSongHasNoPlay() {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands) { PhoneTheme { MusicLikedBody(Read.Ready(emptyList()), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasTestTag("page-play")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("page-shuffle")).assertCountEquals(0)
    }
}
