package tv.roxy.tv.ui.phone.music

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverNamed
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.DiscoverSource
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicPlay
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.music.Gets
import tv.roxy.tv.music.KeptGroup
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.ui.phone.BesideRail
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * Songs beside each other on a tablet (SongLines.kt): a song's row was as long as the tablet
 * is wide, its heart a screen away from its name. A phone and an open fold have one to a line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class SongLinesTest {
    @get:Rule val compose = createComposeRule()

    private fun song(i: Int, disc: Int? = null) = MusicTrack(id = "t$i", title = "Song $i.", artist = "Kite", durationMs = 200_000, entryId = 100L + i, disc = disc, playCount = 90 - i)
    private val songs = (1..40).map { song(it) }
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Kite", year = 2021)

    private val played = mutableListOf<String>()
    private val hands = PlayerHands(play = { l, i, _ -> played += l[i].id + " of " + l.size })

    private fun settle() { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(400) }
    private fun show(page: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalPlayer provides hands) { MusicColors { BesideRail { page() } } } } }
        settle()
    }
    private fun nodes(words: String) = compose.onAllNodes(hasText(words), useUnmergedTree = true)
    private fun there(words: String) = nodes(words).fetchSemanticsNodes().isNotEmpty()
    private fun at(words: String): DpRect = nodes(words)[0].getUnclippedBoundsInRoot()
    private fun beside(a: String, b: String) = at(a).top == at(b).top && at(a).right < at(b).left
    private fun under(a: String, b: String) = at(b).top > at(a).bottom && at(a).left == at(b).left

    private fun library() = show { MusicLibraryBody(LibrarySection.Songs, songs, emptyList(), emptyList(), emptyList()) }

    // ---- how many

    @Test fun eachIsAboutAsWideAsOnAPhone() {
        assertEquals("a tablet on its side, whole and beside its rail", listOf(3, 3, 3), listOf(1280, 1200, 1024).map { songsAcross(it) })
        assertEquals("a tablet held upright, a small one on its side", listOf(2, 2, 2), listOf(800, 720, 880).map { songsAcross(it) })
        assertEquals("an open fold, the smallest tablet, the phones", listOf(1, 1, 1, 1), listOf(627, 520, 384, 320).map { songsAcross(it) })
        for (w in 320..1600) assertTrue("at $w each keeps a phone's room", songsAcross(w) == 1 || w / songsAcross(w) >= 340)
    }

    private fun across(n: Int, left: Float, right: Float) {
        library()
        for (i in 2..n) assertTrue("song $i stands beside the one before it", beside("Song ${i - 1}.", "Song $i."))
        assertTrue("and the next under the first", under("Song 1.", "Song ${n + 1}."))
        assertEquals("the first begins at the page's edge", left + 12 + SongRowCover.value + 12, at("Song 1.").left.value, 0.5f)
        val lengths = compose.onAllNodes(hasTestTag("song-length"), useUnmergedTree = true)
        val last = lengths[n - 1].getUnclippedBoundsInRoot().right.value
        assertTrue("the line goes to the page's other edge: $last of $right", last > right - 40 && last <= right)
        assertTrue("its length stays near its name", lengths[0].getUnclippedBoundsInRoot().right.value - at("Song 1.").left.value <= (right - left) / n)
    }
    @Test fun threeOnATabletOnItsSide() = across(3, 80f, 1280f)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun twoOnATabletHeldUpright() = across(2, 80f, 800f)
    @Test @Config(qualifiers = "w707dp-h823dp-port-mdpi") fun oneOnAnOpenFold() = across(1, 80f, 707f)
    @Test @Config(qualifiers = "w384dp-h832dp-port-mdpi") fun oneOnAPhone() = across(1, 0f, 384f)
    /** A phone turns only for a video; where the system turns the app all the same, it stays a phone. */
    @Test @Config(qualifiers = "w832dp-h384dp-land-mdpi") fun oneOnAPhoneOnItsSide() = across(1, 0f, 832f)

    // ---- every page with songs

    private fun card(i: Int) = DiscoverCard(kind = "song", ref = "s$i", key = "k$i", title = "Song $i.", artists = listOf(DiscoverNamed("Kite", "a1")), seconds = 200)
    private val kept = KeptIndex(songs.take(6).mapIndexed { i, t -> t.id to KeptSong(t, setOf("album:al1"), KeptState.Kept, addedAt = 100L - i) }.toMap())
    private val pages: Map<String, @Composable () -> Unit> = mapOf(
        "an album" to { MusicAlbumBody(Read.Ready(AlbumDetail(album, songs)), bottomInset = 0.dp) },
        "an artist" to { MusicArtistBody(Read.Ready(ArtistDetail(MusicArtist(id = "ar1", name = "Kite"), tracks = songs, albums = emptyList())), bottomInset = 0.dp) },
        "a genre" to { MusicGenreBody("Shoegaze", Read.Ready(GenreDetail("Shoegaze", emptyList(), songs)), bottomInset = 0.dp) },
        "a playlist" to { MusicPlaylistBody(Read.Ready(PlaylistDetail(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 40, durationMs = 1), songs)), bottomInset = 0.dp) },
        "the liked songs" to { MusicLikedBody(Read.Ready(songs), bottomInset = 0.dp) },
        "the most played" to { MusicSongsBody("plays", Read.Ready(songs), bottomInset = 0.dp) },
        "the figures" to { MusicStatsBody(Read.Ready(StatsData(40, 1, 1, 1, 1, 1, 1, songs)), bottomInset = 0.dp) },
        "the history" to { MusicHistoryBody(Read.Ready(songs.map { MusicPlay("2026-12-15T11:40:00Z", it) }), bottomInset = 0.dp, nowMs = NOW) },
        "what is kept" to { MusicKeptBody(kept, bottomInset = 0.dp) },
        "what a search finds" to { MusicSearchBody("song", Found.Results("song", MusicSearch(tracks = songs)), bottomInset = 0.dp) },
    )
    private fun onPage(which: String, of: Int = 40, page: @Composable () -> Unit = pages.getValue(which)) {
        show(page)
        assertTrue("$which: three to a line", beside("Song 1.", "Song 2.") && beside("Song 2.", "Song 3.") && under("Song 1.", "Song 4."))
        nodes("Song 5.")[0].performClick()
        settle()
        assertEquals("$which: the song pressed is the one that plays", listOf("t5 of $of"), played)
    }
    @Test fun anAlbums() = onPage("an album")
    @Test fun anArtists() = onPage("an artist")
    @Test fun aGenres() = onPage("a genre")
    @Test fun aPlaylists() = onPage("a playlist")
    @Test fun theLiked() = onPage("the liked songs")
    @Test fun theMostPlayed() = onPage("the most played")
    @Test fun theFigures() = onPage("the figures")
    @Test fun theHistorys() = onPage("the history")
    @Test fun theKept() = onPage("what is kept", of = 6)
    @Test fun theFound() = onPage("what a search finds")

    private fun suggested(page: @Composable () -> Unit) {
        show(page)
        assertTrue("three to a line", beside("Song 1.", "Song 2.") && beside("Song 2.", "Song 3.") && under("Song 1.", "Song 4."))
    }
    private val source = DiscoverSource(name = "Stand-in", canGet = true, canSearch = true)
    @Test fun theSuggested() = suggested { MusicDiscoverBody(Read.Ready(DiscoverPage(source = source, rows = listOf(MusicDiscoverRow("history", "From your history", (1..5).map(::card))))), Gets.Now(read = true), bottomInset = 0.dp) }
    @Test fun thoseBeingFetched() = suggested {
        val gets = (1..5).map { DiscoverGet(id = "g$it", ref = "s$it", key = "k$it", title = "Song $it.", artist = "Kite", state = GetState.QUEUED) }
        MusicDiscoverBody(Read.Ready(DiscoverPage(source = source)), Gets.Now(gets, read = true), bottomInset = 0.dp)
    }
    @Test fun thoseThatCouldNotBeKept() = suggested { MusicKeptBody(KeptIndex(songs.take(5).associate { it.id to KeptSong(it, state = KeptState.Failed) }), bottomInset = 0.dp) }
    @Test fun theAlbumsKept() = suggested { MusicKeptBody(kept, bottomInset = 0.dp, groups = (1..5).map { KeptGroup("album:g$it", "Song $it.") }) }
    @Test fun thePlaylists() = suggested { MusicPlaylistsBody(Read.Ready(PlaylistsData(1, (1..5).map { MusicPlaylist(id = "p$it", name = "Song $it.", trackCount = it) })), bottomInset = 0.dp) }
    @Test fun theGenres() = suggested { MusicLibraryBody(LibrarySection.Genres, emptyList(), emptyList(), emptyList(), (1..5).map { MusicGenre("Song $it.", 3, 1) }) }

    // ---- runs: a disc of an album, a day of the history

    private val twoDiscs = (1..4).map { song(it, disc = 1) } + (5..9).map { song(it, disc = 2) }
    @Test fun aDiscBeginsALineOfItsOwn() {
        show { MusicAlbumBody(Read.Ready(AlbumDetail(album, twoDiscs)), bottomInset = 0.dp) }
        assertTrue("the first disc's last song is alone on its line", under("Song 1.", "Song 4.") && at("Disc 2").top > at("Song 4.").bottom)
        assertTrue("and no wider than the others", compose.onAllNodes(hasTestTag("song-length"), useUnmergedTree = true)[3].getUnclippedBoundsInRoot().right < at("Song 2.").left)
        assertTrue("the second disc's songs begin under its head, at the page's edge", at("Song 5.").top > at("Disc 2").bottom && at("Song 5.").left == at("Song 1.").left)
        assertTrue(beside("Song 5.", "Song 6.") && under("Song 5.", "Song 8."))
        nodes("Song 6.")[0].performClick()
        settle()
        assertEquals("and a song of the second disc plays from its own place", listOf("t6 of 9"), played)
    }
    @Test fun soDoesADay() {
        val log = (1..4).map { MusicPlay("2026-12-15T11:40:00Z", song(it)) } + (5..9).map { MusicPlay("2026-12-14T11:40:00Z", song(it)) }
        show { MusicHistoryBody(Read.Ready(log), bottomInset = 0.dp, nowMs = NOW) }
        assertEquals("a head a day", 2, compose.onAllNodes(hasTestTag("history-day")).fetchSemanticsNodes().size)
        assertTrue("yesterday's begin a line", under("Song 1.", "Song 4.") && at("Song 5.").left == at("Song 1.").left && at("Song 5.").top > at("Song 4.").bottom && beside("Song 5.", "Song 6."))
        nodes("Song 8.")[0].performClick()
        settle()
        assertEquals(listOf("t8 of 9"), played)
    }

    @Test fun theLineASongStandsIn() {
        val one = listOf(0)
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2), (0..6).map { lineOf(it, 3, one) })
        assertEquals("one to a line, its own place", (0..6).toList(), (0..6).map { lineOf(it, 1, one) })
        // Four songs, then five: lines of three, 1-3 | 4 | 5-7 | 8-9.
        assertEquals(listOf(0, 0, 0, 1, 2, 2, 2, 3, 3), (0..8).map { lineOf(it, 3, listOf(0, 4)) })
        assertEquals((0..8).toList(), (0..8).map { lineOf(it, 1, listOf(0, 4)) })
        assertEquals("which songs a list's lines hold", listOf(0..8, 6..11, 4..4), listOf(songsOn(0..2, 3), songsOn(3..5, 2), songsOn(4..4, 1)))
    }

    // ---- turned

    /** [page] on a tablet on its side, scrolled to [line]; then held upright, and back: what is then the first song on the screen. */
    private fun turned(tag: String, line: Int, page: @Composable () -> Unit): List<String> {
        var wide by mutableStateOf(true)
        show {
            val here = LocalConfiguration.current
            val screen = Configuration(here).apply { screenWidthDp = if (wide) 1200 else 720 }
            CompositionLocalProvider(LocalConfiguration provides screen) { page() }
        }
        compose.onNode(hasTestTag(tag)).performScrollToIndex(line)
        settle()
        fun first() = (1..40).map { "Song $it." }.filter { there(it) }.minWith(compareBy({ at(it).top }, { at(it).left }))
        val seen = mutableListOf(first())
        wide = false; settle(); seen += first()
        wide = true; settle(); seen += first()
        return seen
    }
    @Test fun turnedTheLibraryStaysAtItsSong() = assertEquals("the line with the song that was at the top, and that song again", listOf("Song 16.", "Song 15.", "Song 16."), turned("library-songs", 5) { MusicLibraryBody(LibrarySection.Songs, songs, emptyList(), emptyList(), emptyList()) })
    @Test fun turnedAPlaylistStaysAtItsSong() = assertEquals(listOf("Song 10.", "Song 9.", "Song 10."), turned("music-playlist", 4, pages.getValue("a playlist")))
    @Test fun turnedAnAlbumOfTwoDiscsStaysAtItsSong() {
        // The head, "Disc 1", its 10 songs on 4 lines, "Disc 2", and the second line of its songs: it begins with song 14.
        val discs = (1..10).map { song(it, disc = 1) } + (11..40).map { song(it, disc = 2) }
        assertEquals(listOf("Song 14.", "Song 13.", "Song 14."), turned("music-album", 8) { MusicAlbumBody(Read.Ready(AlbumDetail(album, discs)), bottomInset = 0.dp) })
    }

    private companion object { val NOW = java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli() }
}
