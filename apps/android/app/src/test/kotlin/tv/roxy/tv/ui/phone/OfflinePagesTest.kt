package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.music.LocalOpenKept
import tv.roxy.tv.ui.phone.music.MusicAlbumPage
import tv.roxy.tv.ui.phone.music.MusicHomePage
import tv.roxy.tv.ui.phone.music.MusicLibraryPage
import tv.roxy.tv.ui.phone.music.MusicPage
import tv.roxy.tv.ui.phone.music.MusicPlaylistsPage
import tv.roxy.tv.ui.phone.music.MusicSearchPage

/**
 * Every page of the phone with no network says so in the one way ([Scene]), at once, and in
 * the middle of what can be seen (Drew 2026-12-22: "the ui of the no connection isnt
 * consistent and not always centered", "I have to wait for the circle every time on a
 * flight"). They stood in five looks at five heights, some behind the bars, and each opened
 * on its circle or its grey blocks first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class OfflinePagesTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun <T> setFlow(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(owner) as MutableStateFlow<T>).value = value
    }

    @Before fun onAPlane() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p1", serverId = "srv")) }
        setFlow(app.server, "_airplane", true); setFlow(app.server, "_hasNetwork", false); setFlow(app.server, "_online", false)
    }
    @After fun landed() {
        runBlocking { app.prefs.clearSession() }
        setFlow(app.server, "_airplane", false); setFlow(app.server, "_hasNetwork", true); setFlow(app.server, "_online", true)
    }

    private val bar: Dp = 92.dp
    private fun show(bars: Boolean, music: Boolean = false, page: @Composable () -> Unit) {
        // Held: what is on the page is what it opened on, before anything could answer or fail.
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalBarsInset provides if (bars) bar else 0.dp, LocalOpenKept provides {}) { if (music) MusicPage { page() } else page() } } }
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun box(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
    private fun near(what: String, a: Dp, b: Dp, by: Float = 2f) = assertTrue("$what: $a, not $b", kotlin.math.abs(a.value - b.value) <= by)

    /** The page is the shared one, from its picture to its last button in the middle of the room between its top and the bars. */
    private fun isTheOfflinePage(tag: String, last: String, bars: Boolean) {
        assertTrue("the offline page, on the first frame", has(tag))
        val room = box(tag)
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val foot = screen.bottom - if (bars) bar else 0.dp
        near("it reaches down to the bars and no further", room.bottom, foot, by = 20f)
        val top = box("scene-picture").top; val end = box(last).bottom
        near("its middle is the room's", (top + end) / 2, (room.top + room.bottom) / 2)
        near("the picture stands in the middle across", (box("scene-picture").left + box("scene-picture").right) / 2, (screen.left + screen.right) / 2)
        assertTrue("and says why", compose.onAllNodesWithText("Airplane mode is on, with no Wi-Fi.", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun home() { show(true) { PhoneHome({}, {}, {}, {}, {}, {}, bottomInset = bar) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun browse() { show(true) { PhoneBrowse({}, {}, {}, bottomInset = bar) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun discover() { show(true) { PhoneDiscover({}, bottomInset = bar) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun search() { show(false) { PhoneSearch({}, {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun aSeries() { show(false) { PhoneSeries("s1", "A show", {}, {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun aFilm() { show(false) { PhoneMovie("m1", "A film", {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun aPerson() { show(false) { PhonePerson(1, "Somebody", {}, {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun aTitleOfDiscover() { show(false) { PhoneDiscoverDetail("series", 1, {}, { _, _ -> }, { _, _ -> }) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun musicHome() { show(true, music = true) { MusicHomePage(bottomInset = bar) }; isTheOfflinePage("music-away", "music-away-retry", true) }
    @Test fun musicLibrary() {
        show(true, music = true) { MusicLibraryPage(bottomInset = bar) }
        isTheOfflinePage("music-away", "music-away-retry", true)
        assertEquals("no count and no order of nothing", 0, compose.onAllNodesWithText("0 songs").fetchSemanticsNodes().size)
    }
    @Test fun musicPlaylists() { show(true, music = true) { MusicPlaylistsPage(bottomInset = bar, {}, {}) }; isTheOfflinePage("music-away", "music-away-retry", true) }
    @Test fun musicSearch() { show(true, music = true) { MusicSearchPage(bottomInset = bar, {}, {}) }; isTheOfflinePage("music-away", "music-away-retry", true) }
    @Test fun anAlbum() { show(true, music = true) { MusicAlbumPage("al1", bottomInset = bar, {}, { _, _ -> }) }; isTheOfflinePage("music-away", "music-away-retry", true) }

    @Test fun mangaHome() { show(true) { tv.roxy.tv.ui.phone.manga.MangaHomePage(bar, null, {}, {}, {}) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun aManga() { show(false) { tv.roxy.tv.ui.phone.manga.MangaSeriesView("m1", "A manga", {}, {}, {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }
    @Test fun aVolume() { show(false) { tv.roxy.tv.ui.phone.manga.MangaReaderPage("v1", {}, {}) }; isTheOfflinePage("offline", "offline-main", false) }

    @Test fun listenHome() { show(true) { tv.roxy.tv.ui.phone.listen.ListenHomePage(bar, {}, {}, {}) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun upNext() { show(true) { tv.roxy.tv.ui.phone.listen.ListenNextPage(bar, {}) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun listenLibrary() { show(true) { tv.roxy.tv.ui.phone.listen.ListenLibraryPage(bar, null, {}, {}) }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun aPodcast() { show(true) { tv.roxy.tv.ui.phone.listen.ListenShowView("s1") {} }; isTheOfflinePage("offline", "offline-main", true) }
    @Test fun anEpisode() { show(true) { tv.roxy.tv.ui.phone.listen.ListenItemView("e1") {} }; isTheOfflinePage("offline", "offline-main", true) }

    // ---- the page itself

    private fun scene(height: Dp, inset: Dp = 0.dp, onMain: () -> Unit = {}, onSecond: () -> Unit = {}) {
        compose.setContent {
            PhoneTheme {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().height(60.dp))
                    Box(Modifier.fillMaxWidth().height(height).testTag("room")) {
                        Scene(Icons.Outlined.CloudOff, "Can't reach your server", "A line.\nAnother.", bottomInset = inset,
                            main = SceneAction("One", Icons.Outlined.CloudOff, onClick = onMain), second = SceneAction("Two", Icons.Outlined.CloudOff, onClick = onSecond))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun theBarsAreLeftOutOfTheMiddle() {
        scene(700.dp, inset = 140.dp)
        near("the middle of the 560 that can be seen", (box("scene-picture").top + box("scene-second").bottom) / 2, 60.dp + 280.dp)
    }

    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi")
    fun sidewaysThePictureStandsBesideTheWordsAndAllOfItIsSeen() {
        var pressed = 0
        scene(300.dp, onSecond = { pressed++ })
        assertTrue("beside", box("scene-picture").right <= box("scene-title").left)
        val room = box("room")
        for (t in listOf("scene-picture", "scene-title", "scene-main", "scene-second")) assertTrue("$t is in the room: ${box(t)} $room", box(t).top >= room.top && box(t).bottom <= room.bottom)
        near("in the middle across", (box("scene-picture").left + maxOf(box("scene-body").right, box("scene-main").right)) / 2, 457.dp, by = 4f)
        compose.onNodeWithTag("scene-second").performClick()
        assertEquals(1, pressed)
    }

    @Test fun lookingIsShownByTheRingsAndMovesNothing() {
        compose.mainClock.autoAdvance = false
        val looking = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { PhoneTheme { Scene(Icons.Outlined.CloudOff, "Offline", "A line.", main = retryAction(looking.value) { looking.value = true }, looking = looking.value) } }
        compose.mainClock.advanceTimeByFrame()
        val before = box("scene-picture")
        assertTrue(!has("scene-looking"))
        compose.onNodeWithTag("scene-main").performClick()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(300)
        assertTrue(has("scene-looking"))
        assertEquals(before, box("scene-picture"))
        assertTrue(compose.onAllNodesWithText("Looking…").fetchSemanticsNodes().isNotEmpty())
    }
}
