package tv.roxy.tv.ui

import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkInfo
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.music.LibrarySection
import tv.roxy.tv.ui.phone.music.MusicHomePage
import tv.roxy.tv.ui.phone.music.MusicLibraryPage
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.lastRead
import tv.roxy.tv.ui.phone.music.rowsAhead
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.ShelfCache
import tv.roxy.tv.ui.tv.TvMusicHands
import tv.roxy.tv.ui.tv.TvMusicLibrary

/**
 * The music's lists are read while its Home is looked at, with the covers they open with,
 * so a list gone to is there with its pictures, and none of it is fetched twice.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MusicAheadTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var albumCount = 60
    private fun rows(n: Int, row: (Int) -> String) = (1..n).joinToString(",") { row(it) }
    private val server = PictureServer { path ->
        when (path) {
            "/v1/music" -> """{"counts":{"tracks":40,"albums":$albumCount,"artists":30},"recentlyPlayed":[],"mostPlayed":[],"recentlyAdded":[]}"""
            "/v1/music/version" -> """{"version":10,"shape":4,"marks":2}"""
            "/v1/music/tracks" -> """{"total":40,"shape":4,"tracks":[${rows(40) { """{"id":"t$it","title":"Song $it","artist":"Someone","art":"song$it"}""" }}]}"""
            "/v1/music/albums" -> """{"total":$albumCount,"shape":4,"albums":[${rows(albumCount) { """{"id":"al$it","title":"Album $it","artist":"Someone","art":"album$it"}""" }}]}"""
            "/v1/music/artists" -> """{"total":30,"shape":4,"artists":[${rows(30) { """{"id":"ar$it","name":"Artist $it","art":"artist$it"}""" }}]}"""
            "/v1/music/playlists" -> """{"playlists":[{"id":"p1","name":"Late drives","trackCount":4,"art":["one","two","three","four"]}]}"""
            "/v1/music/genres" -> """{"genres":[{"name":"Ambient","trackCount":2}]}"""
            else -> null
        }
    }

    @Before fun signIn() {
        forget()
        PictureServer.readPicturesHere(app)
        line(ConnectivityManager.TYPE_WIFI)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    }
    @After fun stop() { server.close(); forget(); runBlocking { app.prefs.clearSession() } }
    /** (The TV's memory of its lists is one per process.) */
    private fun forget() { ShelfCache.of("nobody"); ShelfCache.of("") }

    /** (What a page waits for itself goes by the test's clock, the server's answers by the real one.) */
    private fun settle() { compose.mainClock.advanceTimeBy(20); ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); compose.waitForIdle(); Thread.sleep(3) }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!ok()) { settle(); if (System.currentTimeMillis() > until) throw AssertionError("$what; asked for ${server.pictures.map { it.address }} and ${server.paths}") }
    }
    /** Time goes by for whatever would still be asked for. */
    private fun rest() { val until = System.currentTimeMillis() + 700; while (System.currentTimeMillis() < until) settle() }
    private fun there(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun lists() = server.paths.filter { it in listOf("/v1/music/tracks", "/v1/music/genres") || it == "/v1/music/artists" }
    @Suppress("DEPRECATION") private fun line(kind: Int) = Shadows.shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        .setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, kind, 0, true, NetworkInfo.State.CONNECTED))
    private fun aTv() = Shadows.shadowOf(app.getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
    private fun covers(of: String) = server.pictures.filter { it.item.matches(Regex("$of\\d+")) }
    private fun eachOnce() = assertEquals("no cover is fetched twice at one width", emptyList<String>(), server.pictures.groupBy { it.address }.filter { it.value.size > 1 }.keys.toList())

    // ---- the TV ----

    private fun tv() {
        aTv()
        compose.setContent { RoxyTheme { TvMusicLibrary(NowPlaying(), TvMusicHands(PlayerHands(), menus = null, sheet = SheetHost(), hearts = null)) } }
        waitFor("Home") { there("music-home") }
    }
    /** (The remote on a way of looking at the music shows it: nothing is pressed.) */
    private fun choose(shelf: String) { compose.onNodeWithTag("shelf-$shelf").performSemanticsAction(SemanticsActions.RequestFocus) }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun theTvsListsAreThereWithTheirCoversWhenTheyAreGoneTo() {
        tv()
        waitFor("every list is read while Home is looked at") { "/v1/music/genres" in server.paths }
        waitFor("the albums' covers") { covers("album").size >= 12 && covers("artist").size >= 15 }
        rest()
        val ahead = covers("album").map { it.address }.toSet()
        val read = server.paths.toList()
        choose("albums")
        compose.waitForIdle()
        assertTrue("the albums are there at once", there("music-tile") && !there("music-reading"))
        rest()
        assertEquals("and are not read a second time", read.filter { it != "/v1/music" }, server.paths.filter { it != "/v1/music" })
        eachOnce()
        // What the page draws is what was made ready: address for address.
        val onScreen = compose.onAllNodes(hasContentDescription("Album ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n -> n.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.first() }.map { it.replace("Album ", "album") }.toSet()
        assertTrue("some albums are on the screen: $onScreen", onScreen.size >= 8)
        assertEquals("each was fetched before the list was gone to", emptySet<String>(), onScreen - ahead.map { it.substringAfterLast('/').substringBefore('?') }.toSet())
    }

    /** With tens of thousands of songs, their list is seconds of work for a TV: it is read when it is looked at. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun aVeryLargeLibrarysSongsWaitUntilTheyAreLookedAt() = runBlocking {
        val asked = mutableListOf<String>()
        val music = object : tv.roxy.tv.api.MusicBrowse by app.api.music {
            override suspend fun allTracks(q: tv.roxy.tv.api.TracksQuery): List<tv.roxy.tv.api.MusicTrack> { asked += "songs"; return emptyList() }
            override suspend fun allAlbums(q: tv.roxy.tv.api.AlbumsQuery): List<tv.roxy.tv.api.MusicAlbum> { asked += "albums"; return emptyList() }
            override suspend fun allArtists(q: tv.roxy.tv.api.ArtistsQuery): List<tv.roxy.tv.api.MusicArtist> { asked += "artists"; return emptyList() }
            override suspend fun playlists(): List<tv.roxy.tv.api.MusicPlaylist> { asked += "playlists"; return emptyList() }
        }
        ShelfCache.of("me")
        tv.roxy.tv.ui.tv.readShelvesAhead("me", 40_000, music, genres = { emptyList() }, covers = {})
        assertEquals(listOf("albums", "artists", "playlists"), asked)
        // …and what is there already is not read again.
        asked.clear()
        tv.roxy.tv.ui.tv.readShelvesAhead("me", 40, music, genres = { emptyList() }, covers = {})
        assertEquals(listOf("songs"), asked)
    }

    // ---- the phone ----

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun thePhonesLibraryIsThereWithItsCoversWhenItIsGoneTo() {
        var page by mutableStateOf("home")
        compose.setContent { RoxyTheme { if (page == "home") MusicHomePage(bottomInset = Dp(0f)) else MusicLibraryPage(bottomInset = Dp(0f)) } }
        waitFor("Home") { there("music-home") }
        waitFor("every list is read while Home is looked at") { lists().size >= 3 && covers("song").size >= 10 }
        waitFor("kept") { lastRead(app).list<Any>(LibrarySection.Genres) != null }
        rest()
        val ahead = covers("song").map { it.item }.toSet()
        val read = lists()
        page = "library"
        compose.waitForIdle()
        assertTrue("the songs are there at once", there("library-songs") && !there("library-loading"))
        rest()
        assertEquals("and are not read a second time", read, lists())
        eachOnce()
        val drawn = compose.onAllNodes(hasContentDescription("Song ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n -> n.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.first() }.filter { it.matches(Regex("Song \\d+")) }.map { it.replace("Song ", "song") }.toSet()
        assertTrue("some songs are on the screen: $drawn", drawn.size >= 8)
        assertEquals("each cover was fetched before the page was gone to", emptySet<String>(), drawn - ahead)
        // Home come back to is there at once too, though its page is a new one.
        page = "home"
        compose.waitForIdle()
        assertTrue("Home", there("music-home"))
    }

    /** On mobile data the lists are read ahead (some 100 KB), and no picture that may never be looked at is. */
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun overALineThatIsPaidForNoCoverIsFetchedForAPageThatIsNotOpen() {
        line(ConnectivityManager.TYPE_MOBILE)
        compose.setContent { RoxyTheme { MusicHomePage(bottomInset = Dp(0f)) } }
        waitFor("every list is read while Home is looked at") { lastRead(app).list<Any>(LibrarySection.Genres) != null }
        rest()
        assertEquals(emptyList<String>(), covers("song").map { it.item })
    }

    // ---- a list that moves ----

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun theCoversPastTheScreenAreFetchedTheWayTheListIsMoved() {
        lastRead(app).apply { moved(4L to 2L) }
        compose.setContent { RoxyTheme { MusicLibraryPage(bottomInset = Dp(0f)) } }
        waitFor("the songs") { there("library-songs") }
        rest()
        val list = compose.onNodeWithTag("library-songs")
        val first = covers("song").map { it.item.removePrefix("song").toInt() }.max()
        assertTrue("a screen shows some nine rows, and the covers of a screen more are fetched: $first", first >= 16)
        list.performScrollToIndex(10)
        rest()
        assertTrue("the next ones as it is moved", covers("song").map { it.item.removePrefix("song").toInt() }.max() >= first + 8)
        eachOnce()
    }

    @Test fun theRowsAheadAreThoseTheListComesToNext() {
        assertEquals(listOf(8, 9, 10), rowsAhead(3..7, up = false, count = 40, reach = 3).toList())
        assertEquals("the nearest first", listOf(2, 1, 0), rowsAhead(3..7, up = true, count = 40, reach = 5).toList())
        assertEquals("the list ends", listOf(39), rowsAhead(30..38, up = false, count = 40, reach = 5).toList())
        assertEquals(emptyList<Int>(), rowsAhead(30..39, up = false, count = 40, reach = 5).toList())
        assertEquals(emptyList<Int>(), rowsAhead(0..9, up = true, count = 40, reach = 5).toList())
    }
}
