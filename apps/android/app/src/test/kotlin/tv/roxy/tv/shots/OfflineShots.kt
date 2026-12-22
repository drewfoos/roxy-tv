package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Link
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.TitleSnapshot
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.phone.BottomBar
import tv.roxy.tv.ui.phone.LocalBarsInset
import tv.roxy.tv.ui.phone.LocalOfflineNav
import tv.roxy.tv.ui.phone.LocalSideSwitch
import tv.roxy.tv.ui.phone.OfflineNav
import tv.roxy.tv.ui.phone.PhoneBrowse
import tv.roxy.tv.ui.phone.PhoneDiscover
import tv.roxy.tv.ui.phone.PhoneDiscoverDetail
import tv.roxy.tv.ui.phone.PhoneHome
import tv.roxy.tv.ui.phone.PhoneMovie
import tv.roxy.tv.ui.phone.PhonePerson
import tv.roxy.tv.ui.phone.PhoneSearch
import tv.roxy.tv.ui.phone.PhoneSeries
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.PhoneWatchlist
import tv.roxy.tv.ui.phone.Side
import tv.roxy.tv.ui.phone.SideSwitch
import tv.roxy.tv.ui.phone.Tab
import tv.roxy.tv.ui.phone.music.LocalKeptIds
import tv.roxy.tv.ui.phone.music.LocalOpenKept
import tv.roxy.tv.ui.phone.music.MusicAlbumPage
import tv.roxy.tv.ui.phone.music.MusicBottomBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.MusicHomePage
import tv.roxy.tv.ui.phone.music.MusicLibraryPage
import tv.roxy.tv.ui.phone.music.MusicPage
import tv.roxy.tv.ui.phone.music.MusicPlaylistsPage
import tv.roxy.tv.ui.phone.music.MusicSearchPage
import java.io.File

/**
 * Every page of the phone with something in the way of the server, as the app draws it: the
 * real pages under their real bars, so one that has a look of its own again, or stands off
 * the middle, is seen beside the others. ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest
 * --tests '*OfflineShots*'; the pictures are app/build/shots/away-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
class OfflineShots {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
    @After fun signedOut() { runBlocking { app.prefs.clearSession() } }

    private fun <T> setFlow(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(owner) as MutableStateFlow<T>).value = value
    }

    private fun away(link: Link) {
        // Signed in at an address of this machine where nothing listens.
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p1", serverId = "srv")) }
        setFlow(app.server, "_airplane", link == Link.Airplane)
        setFlow(app.server, "_hasNetwork", !link.none)
        setFlow(app.server, "_internet", link != Link.NoInternet)
        setFlow(app.server, "_online", link == Link.Online)
    }

    private fun downloaded() {
        fun e(n: Int, title: String) = DownloadEntry(itemId = "kono-e$n", sourceId = "src", titleId = "kono", seasonNumber = 1, state = DownloadState.Done, bytesTotal = 310_000_000,
            item = Item(id = "kono-e$n", type = "episode", title = title, seriesId = "kono", seriesTitle = "KonoSuba", seasonAired = 1, indexAired = n, runtimeMs = 1_440_000))
        val all = listOf(e(1, "This Self-Proclaimed Goddess"), e(2, "An Explosion for This Chunchunmaru!"))
        setFlow(app.downloads, "_index", DownloadIndex(entries = all.associateBy { it.itemId }, titles = mapOf("kono" to TitleSnapshot(Item(id = "kono", type = "series", title = "KonoSuba")))))
    }

    /** [page] as the phone's shell has it: under the bar of its side when [tab] is given, alone else. */
    private fun draw(name: String, link: Link, tab: Tab? = null, side: Side = Side.Video, kept: Int = 0, downloads: Boolean = false, page: @Composable () -> Unit) {
        away(link)
        if (downloads) downloaded()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    LocalSideSwitch provides SideSwitch(side, listOf(Side.Video, Side.Music)) {}, LocalOfflineNav provides OfflineNav({}, {}),
                    LocalKeptIds provides (1..kept).map { "t$it" }.toSet(), LocalOpenKept provides {}, LocalBarsInset provides if (tab != null) BAR else 0.dp,
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        if (side == Side.Music) MusicPage { page() } else page()
                        if (tab != null) Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter)) {
                            if (side == Side.Music) MusicColors { MusicBottomBar(side.tabs, tab, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                            else BottomBar(current = tab, profileName = "Drew", avatarUrl = null, onSelect = {})
                        }
                    }
                }
            }
        }
        // Real time for what the page asks (refused at once), and the page's own.
        repeat(12) { compose.mainClock.advanceTimeBy(100); Thread.sleep(40); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "away-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val home: @Composable () -> Unit = { PhoneHome({}, {}, {}, {}, {}, {}, bottomInset = BAR) }

    @Test fun homeAirplane() = draw("home-airplane", Link.Airplane, Tab.Home, page = home)
    @Test fun homeNoNetwork() = draw("home-nonetwork", Link.NoNetwork, Tab.Home, page = home)
    @Test fun homeNoInternet() = draw("home-nointernet", Link.NoInternet, Tab.Home, page = home)
    @Test fun homeServerAway() = draw("home-server", Link.ServerAway, Tab.Home, page = home)
    @Test fun homeDownloads() = draw("home-downloads", Link.Airplane, Tab.Home, downloads = true, page = home)
    @Test fun browse() = draw("browse", Link.Airplane, Tab.Browse, downloads = true) { PhoneBrowse({}, {}, {}, bottomInset = BAR) }
    @Test fun lists() = draw("lists", Link.Airplane, Tab.Watchlist) { PhoneWatchlist({}, {}, bottomInset = BAR) }
    @Test fun discover() = draw("discover", Link.Airplane, Tab.Discover, downloads = true) { PhoneDiscover({}, bottomInset = BAR) }
    @Test fun discoverTitle() = draw("discover-title", Link.Airplane) { PhoneDiscoverDetail("series", 1, {}, { _, _ -> }, { _, _ -> }) }
    @Test fun search() = draw("search", Link.Airplane) { PhoneSearch({}, {}, {}) }
    @Test fun person() = draw("person", Link.Airplane) { PhonePerson(1, "Rie Takahashi", {}, {}, {}) }
    @Test fun series() = draw("series", Link.Airplane, downloads = true) { PhoneSeries("dress", "My Dress-Up Darling", {}, {}, {}) }
    @Test fun film() = draw("film", Link.ServerAway) { PhoneMovie("girl", "A film", {}, {}) }

    @Test fun musicHome() = draw("music-home", Link.Airplane, Tab.MusicHome, Side.Music) { MusicHomePage(bottomInset = BAR) }
    @Test fun musicLibrary() = draw("music-library", Link.Airplane, Tab.MusicLibrary, Side.Music) { MusicLibraryPage(bottomInset = BAR) }
    @Test fun musicPlaylists() = draw("music-playlists", Link.Airplane, Tab.MusicPlaylists, Side.Music) { MusicPlaylistsPage(bottomInset = BAR, {}, {}) }
    @Test fun musicSearch() = draw("music-search", Link.Airplane, Tab.MusicSearch, Side.Music) { MusicSearchPage(bottomInset = BAR, {}, {}) }
    @Test fun musicAlbum() = draw("music-album", Link.Airplane, Tab.MusicLibrary, Side.Music, kept = 10) { MusicAlbumPage("al9", bottomInset = BAR, {}, { _, _ -> }) }

    @Test @Config(qualifiers = "w915dp-h412dp-land-xhdpi") fun sideways() = draw("sideways", Link.Airplane, Tab.Browse, downloads = true) { PhoneBrowse({}, {}, {}, bottomInset = BAR) }
    @Test @Config(qualifiers = "w320dp-h568dp-port-xhdpi") fun small() = draw("small", Link.NoInternet, Tab.Home, downloads = false, page = home)

    private companion object { val BAR = 56.dp }
}
