package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.UserData
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.TitleSnapshot
import tv.roxy.tv.ui.phone.BottomBar
import tv.roxy.tv.ui.phone.LocalSideSwitch
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.ShowsColorsOf
import tv.roxy.tv.ui.phone.Side
import tv.roxy.tv.ui.phone.SideSwitch
import tv.roxy.tv.ui.phone.Tab
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.MusicBottomBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetLayer
import tv.roxy.tv.ui.theme.RoxyColors
import java.io.File

/**
 * The shows side's pages drawn without a device, as the music's are (ROXY_SHOTS=1): the
 * Downloads pages in the music's structure, and the shows' controls in a song's colour
 * while the music's small player is on the screen (and in Roxy's blue when it is not).
 * Pictures do not load here: posters and stills show their placeholders.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class DownloadsShots {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    @After fun clean() {
        index(emptyList())
        runBlocking { app.prefs.clearSession() }
    }

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The music's warm cover (MusicShots' "warm"): what plays while the music's bar is on the screen. */
    private val warm = Color(0xFF9A4A32)
    private val song = MusicTrack(id = "t2", title = "Glasshouse", artist = "Mara Voss, Kite", album = "Tidelands", durationMs = 194_000)

    private val mb = 1L shl 20
    private fun ep(show: String, name: String, n: Int, title: String, state: DownloadState = DownloadState.Done, pos: Long = 0, played: Boolean = false, done: Long = 0, error: String? = null) = DownloadEntry(
        itemId = "$show-e$n", sourceId = "src", titleId = show, seasonNumber = 1, state = state, bytesTotal = 310 * mb, bytesDone = if (state == DownloadState.Done) 310 * mb else done, error = error,
        item = Item(id = "$show-e$n", type = "episode", title = title, seriesId = show, seriesTitle = name, seasonAired = 1, indexAired = n, runtimeMs = 1_440_000, userData = UserData(positionMs = pos, played = played)),
    )
    private fun film(id: String, title: String, year: Int, state: DownloadState = DownloadState.Done, played: Boolean = false, error: String? = null) = DownloadEntry(
        itemId = id, sourceId = "src", titleId = id, state = state, bytesTotal = 1_900 * mb, bytesDone = if (state == DownloadState.Done) 1_900 * mb else 0, error = error,
        item = Item(id = id, type = "movie", title = title, year = year, runtimeMs = 5_400_000, userData = UserData(played = played)),
    )

    private val seeded = listOf(
        ep("kono", "KonoSuba", 1, "This Self-Proclaimed Goddess and Reincarnation in Another World!", played = true),
        ep("kono", "KonoSuba", 2, "An Explosion for This Chunchunmaru!", pos = 600_000),
        ep("kono", "KonoSuba", 3, "A Panty Treasure in This Right Hand!", state = DownloadState.Downloading, done = 124 * mb),
        ep("dress", "My Dress-Up Darling", 1, "Someone Who Lives in the Exact Opposite World as Me", played = true),
        ep("dress", "My Dress-Up Darling", 2, "Wanna Hurry Up, and Do It?", state = DownloadState.WaitingForWifi),
        film("girl", "Rascal Does Not Dream of a Dreaming Girl", 2019, played = true),
        film("perfect", "Perfect Blue", 1997),
    )

    private fun index(entries: List<DownloadEntry>) {
        val titles = entries.associate { e -> e.titleId to TitleSnapshot(if (e.item.isMovie) e.item else Item(id = e.titleId, type = "series", title = e.item.seriesTitle ?: e.titleId)) }
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>).value = DownloadIndex(entries = entries.associateBy { it.itemId }, titles = titles)
    }

    /**
     * [content] as the phone's shell draws a shows page: the bottom bar at its foot, and with
     * [music] the music's small player over it, the bars and the shows' controls in the song's
     * colour (as PhoneRoot decides it); the side's sheet over everything.
     */
    private fun shell(music: Boolean, tab: Tab = Tab.Watchlist, sheet: SheetHost = SheetHost(), content: @Composable () -> Unit) {
        val look = if (music) MusicLook(warm) else MusicLook.Resting
        val now = tv.roxy.tv.music.NowPlaying(track = song, playing = true, index = 1, count = 9)
        val hands = tv.roxy.tv.ui.phone.music.PlayerHands(position = { 65_000 }, duration = { 194_000 })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    LocalSheet provides sheet, LocalMusicSeed provides (if (music) warm else RoxyColors.accent),
                    LocalSideSwitch provides SideSwitch(Side.Video, listOf(Side.Video, Side.Music)) {},
                ) {
                    ShowsColorsOf(look) {
                        Box(Modifier.fillMaxSize().background(RoxyColors.background)) {
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f)) { content() }
                                if (music) MusicColors { tv.roxy.tv.ui.phone.music.MusicBar(now, hands, ground = tv.roxy.tv.ui.phone.music.musicBarGround(Side.Video, tv.roxy.tv.ui.phone.music.LocalMusicLook.current), onOpen = {}) }
                                BottomBar(current = tab, profileName = "Drew", avatarUrl = null, look = if (music) look else null, onSelect = {})
                            }
                            MusicColors { SheetLayer(sheet) }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_200)
    }

    private fun downloadsPage(music: Boolean, name: String) {
        index(seeded)
        shell(music) { tv.roxy.tv.ui.phone.PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        shot(name)
    }

    @Test fun downloadsPage() = downloadsPage(false, "downloads-page")
    @Test fun downloadsPageUnderASong() = downloadsPage(true, "downloads-page-music")

    @Test fun downloadsInMyLists() {
        index(seeded)
        // The server away: My Lists opens on the list that works, its Downloads.
        val f = app.server.javaClass.getDeclaredField("_online").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.server) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = false
        shell(true) { tv.roxy.tv.ui.phone.PhoneWatchlist(onOpenSeries = {}, onOpenMovie = {}, bottomInset = 0.dp) }
        shot("downloads-mylists-music")
    }

    private fun showPage(music: Boolean, name: String) {
        index(seeded)
        shell(music) { tv.roxy.tv.ui.phone.PhoneDownloadedTitle("kono", onBack = {}, onOpenFull = {}) }
        shot(name)
    }

    @Test fun aShowsDownloads() = showPage(false, "downloads-show")
    @Test fun aShowsDownloadsUnderASong() = showPage(true, "downloads-show-music")

    /** Several chosen with a press held down: the bar says how many and how big, and offers Pause and Delete. */
    @Test fun choosingSeveral() {
        index(seeded)
        shell(false) { tv.roxy.tv.ui.phone.PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        compose.onNode(hasTestTag("download-title") and hasText("KonoSuba")).performTouchInput { longClick() }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(hasTestTag("download-title") and hasText("Perfect Blue")).performClick()
        compose.mainClock.advanceTimeBy(600)
        shot("downloads-choosing")
    }

    /**
     * A show's menu: the cards' drop-down at its dots. It is a window of its own, which these
     * drawings (the page's root) do not take in, so its entries are checked instead.
     */
    @Test fun aShowsMenu() {
        index(seeded)
        shell(true) { tv.roxy.tv.ui.phone.PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        compose.onNode(hasTestTag("title-more") and hasContentDescription("More for KonoSuba")).performClick()
        compose.mainClock.advanceTimeBy(800)
        for (entry in listOf("Open", "Choose several", "Delete downloads")) compose.onNode(androidx.compose.ui.test.hasText(entry)).assertExists()
    }

    /** Nothing on the phone. */
    @Test fun nothingDownloaded() {
        index(emptyList())
        shell(true) { tv.roxy.tv.ui.phone.PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        shot("downloads-empty-music")
    }

    /** A show's card says how many of its episodes are on the phone (and a film's its check). */
    @Test fun showCards() {
        index(seeded)
        shell(false, tab = Tab.Browse) {
            Row(Modifier.padding(16.dp)) {
                for (t in listOf(Item(id = "kono", type = "series", title = "KonoSuba", year = 2016), Item(id = "girl", type = "movie", title = "Rascal Does Not Dream of a Dreaming Girl", year = 2019), Item(id = "frieren", type = "series", title = "Frieren", year = 2023))) {
                    tv.roxy.tv.ui.phone.PosterTile(t, app.api, modifier = Modifier.width(118.dp).padding(end = 10.dp)) {}
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        shot("downloads-show-cards")
    }

    // ---- The shows' controls in a song's colour, on the pages Drew found odd under tinted bars: Account and its settings.

    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            if (ex.requestURI.path.startsWith("/img/")) {
                val picture = painted(ex.requestURI.path.removePrefix("/img/"))
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val body = when (ex.requestURI.path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1","version":"0.9.0"}"""
                "/v1/auth/me" -> """{"id":"u1","name":"drew","isAdmin":true}"""
                "/v1/items" -> """{"items":[{"id":"kono","type":"series","title":"KonoSuba","year":2016,"genres":["Comedy"]},{"id":"frieren","type":"series","title":"Frieren","year":2023,"genres":["Fantasy"]},{"id":"girl","type":"movie","title":"Rascal Does Not Dream of a Dreaming Girl","year":2019,"genres":["Drama"]}],"total":3}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @After fun stop() = server.stop(0)

    private fun signIn() = runBlocking {
        app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1", profileName = "Drew", userName = "drew"))
    }

    private fun account(music: Boolean, name: String) {
        signIn()
        shell(music, tab = Tab.Account) { tv.roxy.tv.ui.phone.PhoneAccount(bottomInset = 0.dp) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        shot(name)
    }

    @Test fun accountPage() = account(false, "account-own")
    @Test fun accountPageUnderASong() = account(true, "account-music")

    @Test fun browseUnderASong() {
        signIn()
        index(seeded)
        shell(true, tab = Tab.Browse) { tv.roxy.tv.ui.phone.PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) }
        compose.mainClock.autoAdvance = true
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Frieren")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag("browse-downloaded")).performClick()
        compose.waitForIdle()
        Thread.sleep(500)
        compose.waitForIdle()
        shot("browse-downloaded-music")
    }

    /** A painted stand-in for a picture: a wide one for a backdrop or a still, a tall one for a poster. */
    private fun painted(key: String): ByteArray {
        val tall = key.startsWith("p")
        val (w, h) = if (tall) 300 to 450 else 640 to 360
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val hue = ((key.hashCode() and 0x7fffffff) % 360).toFloat()
        val top = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.85f))
        val low = android.graphics.Color.HSVToColor(floatArrayOf((hue + 50) % 360, 0.7f, 0.30f))
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), top, low, android.graphics.Shader.TileMode.CLAMP) })
        c.drawCircle(w * 0.68f, h * 0.36f, minOf(w, h) * 0.18f, android.graphics.Paint().apply { color = android.graphics.Color.HSVToColor(floatArrayOf((hue + 180) % 360, 0.3f, 0.97f)); isAntiAlias = true })
        c.drawRect(0f, h * 0.7f, w.toFloat(), h.toFloat(), android.graphics.Paint().apply { color = android.graphics.Color.argb(150, 10, 20, 40) })
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /** The show's page with its pictures (the server's, as before they are saved): the banner across the head, the framed poster, the stills. */
    @OptIn(coil3.annotation.DelicateCoilApi::class)
    private fun showWithPictures(music: Boolean, name: String) {
        signIn()
        val pictured = seeded.map { e -> e.copy(item = e.item.copy(images = mapOf((if (e.item.isMovie) "poster" else "thumb") to "/img/${if (e.item.isMovie) "p" else "t"}${e.itemId}"))) }
        index(pictured)
        // The shows' snapshots with their own pictures.
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val flow = f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>
        flow.value = flow.value.copy(titles = flow.value.titles.mapValues { (id, t) -> t.copy(item = t.item.copy(images = mapOf("poster" to "/img/p$id", "backdrop" to "/img/b$id"))) })
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(app).diskCache { null }.components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { app.api.http })); add(coil3.decode.BitmapFactoryDecoder.Factory()) }.build())
        try {
            shell(music) { tv.roxy.tv.ui.phone.PhoneDownloadedTitle("kono", onBack = {}, onOpenFull = {}) }
            repeat(30) { Thread.sleep(80); compose.mainClock.advanceTimeBy(50); compose.waitForIdle() }
            shot(name)
        } finally {
            coil3.SingletonImageLoader.reset()
        }
    }

    @Test fun aShowsDownloadsWithPictures() = showWithPictures(false, "downloads-show-pictures")
    @Test fun aShowsDownloadsWithPicturesUnderASong() = showWithPictures(true, "downloads-show-pictures-music")

    @OptIn(coil3.annotation.DelicateCoilApi::class)
    @Test fun downloadsWithPicturesUnderASong() {
        signIn()
        index(seeded)
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val flow = f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>
        flow.value = flow.value.copy(titles = flow.value.titles.mapValues { (id, t) -> t.copy(item = t.item.copy(images = mapOf("poster" to "/img/p$id"))) })
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(app).diskCache { null }.components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { app.api.http })); add(coil3.decode.BitmapFactoryDecoder.Factory()) }.build())
        try {
            shell(true) { tv.roxy.tv.ui.phone.PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
            repeat(30) { Thread.sleep(80); compose.mainClock.advanceTimeBy(50); compose.waitForIdle() }
            shot("downloads-page-pictures-music")
        } finally {
            coil3.SingletonImageLoader.reset()
        }
    }

    // ---- For the sheet that puts the Downloads pages beside the music's: a playlist's page, as the music draws it.

    @Test fun aPlaylistForComparison() {
        val songs = listOf("Blue Hour", "Glasshouse", "Lanterns", "Northern Line", "Paper Boats").mapIndexed { i, t -> MusicTrack(id = "t$i", title = t, artist = "Mara Voss", album = "Tidelands", year = 2021, durationMs = 180_000L + i * 7_000) }
        val now = tv.roxy.tv.music.NowPlaying(track = song, playing = true, index = 1, count = 9)
        val hands = tv.roxy.tv.ui.phone.music.PlayerHands(position = { 65_000 }, duration = { 194_000 })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalMusicSeed provides warm, LocalSideSwitch provides SideSwitch(Side.Music, listOf(Side.Video, Side.Music)) {}) {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.weight(1f)) { tv.roxy.tv.ui.phone.music.MusicPlaylistBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.PlaylistDetail(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 5, art = listOf("a", "b", "c", "d")), songs)), bottomInset = 0.dp) }
                        MusicColors { tv.roxy.tv.ui.phone.music.MusicBar(now, hands, onOpen = {}) }
                        MusicColors { MusicBottomBar(Side.Music.tabs, Tab.MusicPlaylists, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_200)
        shot("compare-music-playlist")
    }
}
