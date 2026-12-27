package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Compat
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.RecentItem
import tv.roxy.tv.music.RecentSearch
import tv.roxy.tv.music.RecentSearches
import tv.roxy.tv.ui.phone.PhoneTheme
import java.io.File

/**
 * The search page over the app itself: what is opened from it goes to the front of the
 * recent searches once it was had, not when it was pressed. "If you press a song it skips to
 * the front of recent searches even if the song can't play due to connection" (Drew,
 * 2026-12-27).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h1600dp-port-xxhdpi")
class MusicSearchPageTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var line = true
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${Compat.CLIENT_LEVEL},"minClient":1}}"""
            !line -> 502 to "<html>"
            r.path == "/v1/music/tracks" -> r.query.substringAfter("ids=").substringBefore("&").let { 200 to """{"total":1,"tracks":[{"id":"$it","title":"Song $it","artist":"Kite"}]}""" }
            r.path == "/v1/music/albums/al" -> 200 to """{"album":{"id":"al","title":"Album al","artist":"Kite"},"tracks":[{"id":"n","title":"Blue Hour","artist":"Kite"}]}"""
            r.path == "/v1/music/search" -> 200 to """{"artists":[],"albums":[],"tracks":[{"id":"n","title":"Blue Hour","artist":"Kite"}]}"""
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val pressed = ArrayList<String>()
    private val toast = ToastHost()
    private val now by lazy {
        @Suppress("UNCHECKED_CAST") (app.musicPlayer.javaClass.getDeclaredField("_now").apply { isAccessible = true }.get(app.musicPlayer) as MutableStateFlow<NowPlaying>)
    }
    /** The player: what is pressed is in it at once, and is being fetched until the test says it sounds. */
    private val hands = PlayerHands(play = { list, i, _ -> pressed += list[i].id; now.value = NowPlaying(track = list[i], loading = true, index = i, count = list.size) })
    private val file by lazy { RecentSearches(File(app.filesDir, "recent-searches")) }

    @Before fun start() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", serverId = "srv")) }
        file.write("p1", RecentSearch(words = listOf("blue"), opened = listOf(RecentItem("track", "a", "Song a"), RecentItem("album", "al", "Album al"), RecentItem("track", "c", "Song c"))))
    }
    @After fun stop() {
        now.value = NowPlaying()
        runBlocking { app.prefs.clearSession() }
        file.write("p1", RecentSearch())
        scope.cancel(); server.close()
    }

    private val open = mutableStateOf(true)
    /** The album whose page stands over the search. */
    private val album = mutableStateOf<String?>(null)
    private fun show() {
        val menus = MusicMenus(hands, SheetHost(), NameHost(), toast, MusicGo(), app.api.music, scope)
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalPlayer provides hands, LocalMenus provides menus, LocalToast provides toast) {
                    val over = album.value
                    if (over != null) MusicAlbumPage(over, bottomInset = 0.dp, onBack = {}, onOpenArtist = { _, _ -> })
                    else if (open.value) MusicSearchPage(bottomInset = 0.dp, onOpenAlbum = { album.value = it.id }, onOpenArtist = {})
                }
            }
        }
        until("the recent searches") { tiles().size == 3 }
    }
    /** (Asking the page idles the main thread, where the answers come in.) */
    private fun until(what: String, done: () -> Boolean) = compose.waitUntil(what, 10_000) { compose.waitForIdle(); done() }
    private fun tiles(): List<String> = compose.onAllNodes(hasTestTag("recent-item")).fetchSemanticsNodes().sortedBy { it.positionInRoot.x }.map { n -> n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text.orEmpty() }
    private fun press(name: String) = compose.onNode(hasText(name) and hasTestTag("recent-item")).performClick()
    private fun sounds() { now.value = now.value.copy(playing = true, loading = false); compose.waitForIdle() }
    private val asItWas = listOf("Song a", "Album al", "Song c")

    @Test fun aRecentSongThatCannotBeHadStaysWhereItIs() {
        show()
        line = false
        press("Song c")
        until("what is wrong is said") { toast.said != null }
        compose.waitForIdle()
        assertEquals(asItWas, tiles())
        assertEquals("nothing was started", emptyList<String>(), pressed)
        assertEquals(asItWas, file.read("p1").opened.map { it.title })
        // The line is back: pressed again it is asked for, is in the player, and moves up once it sounds.
        line = true
        press("Song c")
        until("it is in the player") { pressed == listOf("c") }
        compose.waitForIdle()
        assertEquals("still being fetched", asItWas, tiles())
        sounds()
        until("it moved up") { tiles() == listOf("Song c", "Song a", "Album al") }
    }

    @Test fun aSongThatWasFoundIsAmongThemOnceItSoundsAlsoWithThePageLeft() {
        show()
        compose.onNodeWithTag("music-search-field").performTextReplacement("hour")
        until("the song is found") { compose.onAllNodes(hasText("Blue Hour"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("Blue Hour"), useUnmergedTree = true)[0].performClick()
        until("it is in the player") { pressed == listOf("n") }
        until("the words were meant") { file.read("p1").words == listOf("hour", "blue") }
        assertEquals("the song does not play yet", asItWas, file.read("p1").opened.map { it.title })
        open.value = false
        compose.waitForIdle()
        sounds()
        until("it is among them") { file.read("p1").opened.map { it.title } == listOf("Blue Hour") + asItWas }
    }

    @Test fun anAlbumMovesUpWithItsPageNotWithThePress() {
        show()
        line = false
        press("Album al")
        until("its page says it could not be read") { compose.onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
        album.value = null
        until("back at the search") { tiles().size == 3 }
        assertEquals(asItWas, tiles())
        line = true
        press("Album al")
        until("its page is there") { compose.onAllNodes(hasText("Blue Hour"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        album.value = null
        until("it moved up") { tiles() == listOf("Album al", "Song a", "Song c") }
    }
}
