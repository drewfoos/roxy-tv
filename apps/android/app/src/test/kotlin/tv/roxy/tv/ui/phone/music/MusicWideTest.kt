package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.BesideRail
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The music on a tablet and an open fold: an album, an artist and a playlist have their
 * picture whole at the left with the words and the buttons beside it; the open player has its
 * cover beside the song while the tablet lies on its side. A phone has each as it was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class MusicWideTest {
    @get:Rule val compose = createComposeRule()

    private fun song(i: Int) = MusicTrack(id = "t$i", title = "Song $i", artist = "Kite", durationMs = 200_000, entryId = i.toLong())
    private val songs = (1..12).map(::song)
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Kite", year = 2021)

    private fun count(which: SemanticsMatcher) = compose.onAllNodes(which, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun at(which: SemanticsMatcher, n: Int = 0): DpRect = compose.onAllNodes(which, useUnmergedTree = true)[n].getUnclippedBoundsInRoot()
    private fun at(tag: String) = at(hasTestTag(tag))

    private fun show(page: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { BesideRail { page() } } } }
        compose.mainClock.advanceTimeBy(300)
    }
    private val anAlbum = @Composable { MusicAlbumBody(Read.Ready(AlbumDetail(album, songs)), bottomInset = 0.dp) }
    private val pages: Map<String, Pair<String, @Composable () -> Unit>> = mapOf(
        "an album" to ("Tidelands" to anAlbum),
        "an artist" to ("Mara Voss" to @Composable { MusicArtistBody(Read.Ready(ArtistDetail(MusicArtist(id = "ar1", name = "Mara Voss"), tracks = songs, albums = listOf(album))), bottomInset = 0.dp) }),
        "a playlist" to ("Late drives" to @Composable { MusicPlaylistBody(Read.Ready(PlaylistDetail(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 12, durationMs = 1), songs)), bottomInset = 0.dp) }),
        "the liked songs" to ("Liked songs" to @Composable { MusicLikedBody(Read.Ready(songs), bottomInset = 0.dp) }),
    )

    private fun hasItsHead(which: String, right: Float) {
        val (name, page) = pages.getValue(which)
        show(page)
        assertEquals("one head", 1, count(hasTestTag("wide-head")))
        val (head, play, title) = Triple(at("wide-head"), at("page-play"), at(hasText(name)))
        assertEquals("one row of buttons", 1, count(hasTestTag("page-play")))
        assertEquals("the words stand beside the picture", 80f + 16 + WideCover.value + 24, title.left.value, 0.5f)
        assertEquals("and the buttons under them", title.left.value, play.left.value, 0.5f)
        assertTrue("in the head: $play in $head", play.top > title.bottom && play.bottom < head.bottom)
        assertEquals("the head is as high as its picture", WideCover.value, head.height.value, 1f)
        val last = listOf("page-next", "page-queue", "page-keep", "page-more").filter { count(hasTestTag(it)) > 0 }.maxOfOrNull { at(it).right.value } ?: play.right.value
        assertTrue("every button is on the page: $last", last <= right - 16)
        // (Two of them are in the page's menu too, and give way where the row has no room: beside the picture it has less than the page.)
        assertEquals("how many", extraButtons((right - 80).toInt() - WIDE_HEAD_TAKES, keep = false), count(hasTestTag("page-next")) + count(hasTestTag("page-queue")))
    }
    @Test fun anAlbumsHead() = hasItsHead("an album", 1280f)
    @Test fun anArtistsHead() = hasItsHead("an artist", 1280f)
    @Test fun aPlaylistsHead() = hasItsHead("a playlist", 1280f)
    @Test fun theLikedSongsHead() = hasItsHead("the liked songs", 1280f)
    @Test @Config(qualifiers = "w707dp-h823dp-port-mdpi") fun anAlbumsHeadOnAFold() = hasItsHead("an album", 707f)
    @Test @Config(qualifiers = "w600dp-h960dp-port-mdpi") fun anAlbumsHeadOnTheSmallestTablet() = hasItsHead("an album", 600f)

    @Test fun beforeItIsReadThePlacesAreWhereTheyWillBe() {
        show { MusicAlbumBody(Read.Loading, bottomInset = 0.dp) }
        assertEquals(1, count(hasTestTag("music-page-loading")))
    }

    private fun isAPhonesAlbum() {
        show(anAlbum)
        assertEquals(0, count(hasTestTag("wide-head")))
        val title = at(hasText("Tidelands"))
        assertTrue("the buttons are at the right, under the words", at("page-play").top > title.bottom && at("page-play").left > title.left + 40.dp)
    }
    @Test @Config(qualifiers = "w384dp-h832dp-port-mdpi") fun aPhonesAlbumIsAsItWas() = isAPhonesAlbum()
    @Test @Config(qualifiers = "w832dp-h384dp-land-mdpi") fun alsoHeldOnItsSide() = isAPhonesAlbum()

    // ---- the open player

    private fun player() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { NowPlayingPage(NowPlaying(song(1).copy(art = "cover"), playing = false, index = 0, count = 1), PlayerHands(), onClose = {}) } } }
        compose.mainClock.advanceTimeBy(1_000)
    }
    private val cover get() = at(hasContentDescription("Song 1"))

    private fun under(high: Int) {
        player()
        val (cover, line) = cover to at("now-playing-seek")
        assertTrue("the song is under its cover: $cover, $line", line.top > cover.bottom && at("now-playing-toggle").bottom < high.dp)
        assertTrue("the line is across the page", line.left < 30.dp)
    }
    @Test fun onATabletOnItsSideTheCoverIsBesideTheSong() {
        player()
        val (cover, line, play) = Triple(cover, at("now-playing-seek"), at("now-playing-toggle"))
        assertTrue("the cover is large: $cover", cover.width > 500.dp && cover.width == cover.height)
        assertTrue("the song's line is at its right, not under it: $line", line.left > cover.right && line.top > cover.top && play.bottom < 800.dp)
        assertTrue("its name is above its line", at(hasText("Song 1")).let { it.left == line.left && it.bottom < line.top })
        assertTrue("the panel's edge crosses the cover and not the song: ${at("now-playing-panel")}", at("now-playing-panel").top.let { it > cover.top && it < at(hasText("Song 1")).top })
        assertTrue("the ways out are over both", at("now-playing-close").let { it.bottom < cover.top && it.left < 40.dp })
    }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun heldUprightItIsUnderIt() = under(1280)
    @Test @Config(qualifiers = "w707dp-h823dp-port-mdpi") fun alsoOnAFold() = under(823)
    @Test @Config(qualifiers = "w384dp-h832dp-port-mdpi") fun andOnAPhone() = under(832)
    /** A phone turns only for a video; where a system turns the app all the same, the player is the phone's. */
    @Test @Config(qualifiers = "w832dp-h384dp-land-mdpi") fun aPhoneOnItsSideHasThePhonesPlayer() {
        player()
        assertTrue(at("now-playing-seek").left < 30.dp)
    }
}
