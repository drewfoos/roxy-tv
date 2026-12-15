package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/** The pages behind the music side's tiles: an album, an artist, a genre. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicPagesTest {
    @get:Rule val compose = createComposeRule()

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun top(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top

    private fun song(i: Int, title: String, disc: Int? = null, track: Int? = null, ms: Long = 200_000) = MusicTrack(id = "t$i", title = title, artist = "Mara Voss", disc = disc, track = track, durationMs = ms)
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Mara Voss", year = 2021)

    @Test fun howLongAnAlbumIsIsSaidInMinutesAndHours() {
        assertEquals("under a minute", longDuration(20_000))
        assertEquals("1 min", longDuration(45_000))
        assertEquals("40 min", longDuration(40 * 60_000L + 10_000))
        assertEquals("1 h", longDuration(60 * 60_000L))
        assertEquals("1 h 12 min", longDuration(72 * 60_000L))
    }

    // ---- an album

    private var artistOpened: String? = null

    private fun albumPage(state: Read<AlbumDetail>) {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        compose.setContent { PhoneTheme { MusicAlbumBody(state, bottomInset = 0.dp, onOpenArtist = { id, _ -> artistOpened = id }) } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun anAlbumSaysWhatItIsAndListsItsSongsByTheirNumbers() {
        albumPage(Read.Ready(AlbumDetail(album, listOf(song(1, "Blue Hour", disc = 1, track = 1), song(2, "Glasshouse", disc = 1, track = 2), song(3, "Lanterns", disc = 1, track = 4, ms = 205_000)))))
        assertEquals(1, texts("Tidelands"))
        assertEquals("its year, how many songs it has here and how long they are", 1, texts("2021  ·  3 songs  ·  10 min"))
        assertEquals("a song's own number on the album, not its place in this list", listOf(1, 1, 0, 1), listOf("1", "2", "3", "4").map { texts(it) })
        assertEquals("no discs said on an album of one", 0, texts("Disc 1"))
    }

    @Test fun aPressOnAnAlbumsArtistGoesToTheArtist() {
        albumPage(Read.Ready(AlbumDetail(album, listOf(song(1, "Blue Hour", track = 1)))))
        compose.onNodeWithTag("page-second", useUnmergedTree = true).performClick()
        assertEquals("ar1", artistOpened)
    }

    @Test fun anAlbumOfSeveralDiscsSaysWhereEachStarts() {
        albumPage(Read.Ready(AlbumDetail(album, listOf(song(1, "One", disc = 1, track = 1), song(2, "Two", disc = 1, track = 2), song(3, "Three", disc = 2, track = 1)))))
        assertEquals(listOf(1, 1), listOf("Disc 1", "Disc 2").map { texts(it) })
        assertTrue("Disc 2 stands between the second song and the third", top("Two") < top("Disc 2") && top("Disc 2") < top("Three"))
    }

    @Test fun aSongWithNoNumberTakesItsPlaceInTheList() {
        albumPage(Read.Ready(AlbumDetail(album, listOf(song(1, "One"), song(2, "Two")))))
        assertEquals(listOf(1, 1), listOf("1", "2").map { texts(it) })
    }

    @Test fun beforeAnAlbumIsReadItsPageIsPlaceholdersAndOneThatFailsCanBeTriedAgain() {
        albumPage(Read.Loading)
        compose.onAllNodes(hasTestTag("music-page-loading")).assertCountEquals(1)
        compose.onAllNodes(hasTestTag("music-album")).assertCountEquals(0)
    }

    @Test fun anAlbumThatCouldNotBeReadSaysSoAndCanBeTriedAgain() {
        var retried = 0
        compose.setContent { PhoneTheme { MusicAlbumBody(Read.Failed("Couldn't load the album."), bottomInset = 0.dp, onRetry = { retried++ }) } }
        assertEquals(1, texts("Couldn't load the album."))
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    // ---- an artist

    private fun artistPage(d: ArtistDetail) {
        compose.setContent { PhoneTheme { MusicArtistBody(Read.Ready(d), bottomInset = 0.dp) } }
        compose.waitForIdle()
    }

    @Test fun anArtistHasTheirAlbumsInARowAndTheirSongsUnderIt() {
        artistPage(ArtistDetail(MusicArtist(id = "ar1", name = "Mara Voss"), tracks = listOf(song(1, "Blue Hour"), song(2, "Glasshouse")), albums = listOf(album)))
        assertEquals(1, texts("2 songs  ·  1 album"))
        assertEquals(listOf(1, 1, 1, 1), listOf("Albums", "Tidelands", "Songs", "Blue Hour").map { texts(it) })
        assertEquals("an album in the row says its year", 1, texts("2021"))
    }

    @Test fun anArtistWithNoListedAlbumHasNoAlbumsRow() {
        artistPage(ArtistDetail(MusicArtist(id = "ar2", name = "Kite"), tracks = listOf(song(1, "Untitled 4"))))
        assertEquals("only the songs are counted", 1, texts("1 song"))
        assertEquals(0, texts("Albums"))
        assertEquals(1, texts("Songs"))
    }

    // ---- a genre

    private fun genrePage(state: Read<GenreDetail>) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicGenreBody("Dream Pop", state, bottomInset = 0.dp) } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun aGenresNameIsThereBeforeItsListsAre() {
        genrePage(Read.Loading)
        assertEquals("known from the tile that was pressed", 1, texts("Dream Pop"))
        compose.onAllNodes(hasTestTag("music-page-loading")).assertCountEquals(1)
    }

    @Test fun aGenreHasItsAlbumsAndItsSongs() {
        genrePage(Read.Ready(GenreDetail("Dream Pop", albums = listOf(album), tracks = listOf(song(1, "Blue Hour"), song(2, "Glasshouse")))))
        assertEquals(1, texts("2 songs  ·  1 album"))
        assertEquals(listOf(1, 1, 1), listOf("Albums", "Songs", "Glasshouse").map { texts(it) })
    }

    @Test fun aGenreNothingIsLeftOfSaysSo() {
        genrePage(Read.Ready(GenreDetail("Dream Pop", emptyList(), emptyList())))
        assertEquals(1, texts("No song of this genre is in the library any more."))
        assertEquals(listOf(0, 0), listOf("Albums", "Songs").map { texts(it) })
    }
}
