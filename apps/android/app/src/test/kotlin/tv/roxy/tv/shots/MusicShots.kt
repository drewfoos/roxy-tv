package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicCounts
import tv.roxy.tv.api.MusicEntry
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.LocalSideSwitch
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.Side
import tv.roxy.tv.ui.phone.SideSwitch
import tv.roxy.tv.ui.phone.Tab
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.music.MusicBottomBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.MusicHomeBody
import tv.roxy.tv.ui.phone.music.MusicHomeData
import tv.roxy.tv.ui.phone.music.MusicHomeState
import java.io.File

/**
 * The music side drawn without a device: ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest
 * --tests '*MusicShots*' writes PNGs to app/build/shots. Skipped otherwise. Covers do not
 * load here (no server): a tile with a picture's name shows the loading tile, one without
 * shows its note.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MusicShots {
    @get:Rule val compose = createComposeRule()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun track(i: Int, title: String, artist: String, ms: Long = 180_000L + i * 7_000) = MusicTrack(id = "t$i", title = title, artist = artist, durationMs = ms)
    private fun album(i: Int, title: String, artist: String) = MusicAlbum(id = "al$i", title = title, artist = artist, trackCount = 9 + i)
    private fun artist(i: Int, name: String) = MusicArtist(id = "ar$i", name = name, trackCount = 30 - i * 4, albumCount = 2)

    private val data = MusicHomeData(
        home = MusicHome(
            counts = MusicCounts(tracks = 816, albums = 57, artists = 300),
            recentlyAdded = listOf(MusicEntry(album = album(1, "Tidelands", "Mara Voss")), MusicEntry(track = track(9, "Untitled 4", "Kite")), MusicEntry(album = album(2, "A Much Longer Album Name Than Fits", "The Long Named Collective"))),
            recentlyPlayed = listOf(track(1, "Blue Hour", "Mara Voss"), track(2, "A Song With A Title That Runs To A Second Line", "Kite"), track(3, "1985", "Low Tide"), track(4, "Glasshouse", "Mara Voss"), track(5, "Lanterns", "Kite")),
            mostPlayed = listOf(track(1, "Blue Hour", "Mara Voss, Kite"), track(3, "1985", "Low Tide", ms = 3_725_000), track(6, "Northern Line", "Mara Voss")),
        ),
        playlists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24, art = listOf("a", "b", "c", "d")), MusicPlaylist(id = "p2", name = "Sunday", trackCount = 1)),
        explore = listOf(album(3, "Count Your Blessings", "Bring Me the Horizon"), album(4, "INSIDE", "Bo Burnham"), album(5, "Lo-files", "Various")),
        topArtists = listOf(artist(1, "Mara Voss"), artist(2, "Kite"), artist(3, "Low Tide")),
    )

    private fun phone(side: Side, tab: Tab, page: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalSideSwitch provides SideSwitch(side, listOf(Side.Video, Side.Music)) {}) {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.weight(1f)) { page() }
                        MusicColors { MusicBottomBar(Side.Music.tabs, tab, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                    }
                }
            }
        }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun musicHome() {
        phone(Side.Music, Tab.MusicHome) { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
        shot("music-home")
    }

    @Test @Config(qualifiers = "w412dp-h1900dp-xxhdpi")
    fun musicHomeWhole() {
        phone(Side.Music, Tab.MusicHome) { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
        shot("music-home-whole")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun musicHomeLoading() {
        compose.mainClock.autoAdvance = false // the placeholders shimmer for ever
        phone(Side.Music, Tab.MusicHome) { MusicHomeBody(MusicHomeState.Loading, bottomInset = 0.dp) }
        compose.mainClock.advanceTimeBy(300)
        shot("music-home-loading")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun musicHomeEmpty() {
        phone(Side.Music, Tab.MusicHome) { MusicHomeBody(MusicHomeState.Ready(MusicHomeData(MusicHome())), bottomInset = 0.dp) }
        shot("music-home-empty")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun theHatsMenu() {
        phone(Side.Music, Tab.MusicHome) { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
        compose.onNodeWithTag("side-hat").performClick()
        compose.waitForIdle()
        shot("music-hat-menu")
    }

    private fun library(section: tv.roxy.tv.ui.phone.music.LibrarySection, name: String) {
        val songs = (1..9).map { track(it, listOf("1985", "A Song With A Title That Runs Far Past The Edge Of Its Card", "Blue Hour", "Glasshouse", "Lanterns", "Northern Line", "Paper Boats", "Quiet Hours", "Zero")[it - 1], listOf("Low Tide", "Kite", "Mara Voss")[it % 3]) }
        val albums = listOf(album(1, "Tidelands", "Mara Voss").copy(year = 2021), album(2, "A Much Longer Album Name Than Fits", "The Long Named Collective"), album(3, "INSIDE", "Bo Burnham").copy(year = 2021), album(4, "Lo-files", "Various"), album(5, "Count Your Blessings", "Bring Me the Horizon").copy(year = 2006))
        val artists = (1..7).map { artist(it, listOf("Mara Voss", "Kite", "Low Tide", "The Long Named Collective", "Bo Burnham", "Various", "Zed")[it - 1]) }
        val genres = listOf(tv.roxy.tv.api.MusicGenre("Dream Pop", 31, 4), tv.roxy.tv.api.MusicGenre("Shoegaze", 9, 1), tv.roxy.tv.api.MusicGenre("Hip-Hop", 4, 0))
        phone(Side.Music, Tab.MusicLibrary) { tv.roxy.tv.ui.phone.music.MusicLibraryBody(section, songs, albums, artists, genres) }
        shot(name)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi") fun librarySongs() = library(tv.roxy.tv.ui.phone.music.LibrarySection.Songs, "music-library-songs")
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi") fun libraryAlbums() = library(tv.roxy.tv.ui.phone.music.LibrarySection.Albums, "music-library-albums")
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi") fun libraryArtists() = library(tv.roxy.tv.ui.phone.music.LibrarySection.Artists, "music-library-artists")
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi") fun libraryGenres() = library(tv.roxy.tv.ui.phone.music.LibrarySection.Genres, "music-library-genres")

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun albumPage() {
        val songs = listOf(track(1, "Blue Hour", "Mara Voss").copy(disc = 1, track = 1), track(2, "Glasshouse", "Mara Voss, Kite").copy(disc = 1, track = 2), track(3, "Lanterns", "Mara Voss").copy(disc = 2, track = 1), track(4, "Northern Line", "Mara Voss").copy(disc = 2, track = 2))
        phone(Side.Music, Tab.MusicLibrary) { tv.roxy.tv.ui.phone.music.MusicAlbumBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.AlbumDetail(album(1, "Tidelands", "Mara Voss").copy(year = 2021, artistId = "ar1"), songs)), bottomInset = 0.dp) }
        shot("music-album")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun artistPage() {
        phone(Side.Music, Tab.MusicHome) {
            tv.roxy.tv.ui.phone.music.MusicArtistBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.ArtistDetail(artist(1, "Mara Voss"), tracks = listOf(track(1, "Blue Hour", "Mara Voss"), track(2, "Glasshouse", "Mara Voss, Kite")), albums = listOf(album(1, "Tidelands", "Mara Voss").copy(year = 2021), album(2, "Paper Boats", "Mara Voss")))), bottomInset = 0.dp)
        }
        shot("music-artist")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun genrePage() {
        phone(Side.Music, Tab.MusicLibrary) {
            tv.roxy.tv.ui.phone.music.MusicGenreBody("Dream Pop", tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.GenreDetail("Dream Pop", listOf(album(1, "Tidelands", "Mara Voss").copy(year = 2021)), listOf(track(1, "Blue Hour", "Mara Voss"), track(2, "Glasshouse", "Kite")))), bottomInset = 0.dp)
        }
        shot("music-genre")
    }

    // The hat leads a tab's name on the shows' side too, where there is music to go to.
    @Test @Config(qualifiers = "w412dp-h200dp-xxhdpi")
    fun theHatOnATabsHeader() {
        compose.setContent {
            PhoneTheme {
                Column(Modifier.fillMaxWidth().background(Color.Black)) {
                    CompositionLocalProvider(LocalSideSwitch provides SideSwitch(Side.Video, listOf(Side.Video, Side.Music)) {}) { TabHeader("Browse", onSearch = {}) }
                    CompositionLocalProvider(LocalSideSwitch provides SideSwitch(Side.Video, listOf(Side.Video)) {}) { TabHeader("Browse", onSearch = {}) }
                }
            }
        }
        shot("music-hat-on-tab-header")
    }
}
