package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicEntry
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.QueueEntry
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.BackdropChoice
import tv.roxy.tv.ui.phone.music.CoverLight
import tv.roxy.tv.ui.phone.music.LocalBackdrop
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.MusicGo
import tv.roxy.tv.ui.phone.music.MusicHomeData
import tv.roxy.tv.ui.phone.music.MusicMenus
import tv.roxy.tv.ui.phone.music.NameAsk
import tv.roxy.tv.ui.phone.music.NameHost
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.ToastHost
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.HeartOf
import tv.roxy.tv.ui.tv.PlayerSide
import tv.roxy.tv.ui.tv.RailPage
import tv.roxy.tv.ui.tv.SEARCH_SHELF
import tv.roxy.tv.ui.tv.Shown
import tv.roxy.tv.ui.tv.TvMusicColors
import tv.roxy.tv.ui.tv.TvMusicHands
import tv.roxy.tv.ui.tv.TvMusicLibraryBody
import tv.roxy.tv.ui.tv.TvMusicMenuBody
import tv.roxy.tv.ui.tv.TvMusicNameBody
import tv.roxy.tv.ui.tv.TvMusicPage
import tv.roxy.tv.ui.tv.TvMusicSongsBody
import tv.roxy.tv.ui.tv.TvMusicToast
import tv.roxy.tv.ui.tv.TvNowPlaying
import tv.roxy.tv.ui.tv.TvShell
import tv.roxy.tv.ui.tv.TvSongs
import tv.roxy.tv.ui.tv.albumTile
import tv.roxy.tv.ui.tv.artistTile
import tv.roxy.tv.ui.tv.foundTiles
import tv.roxy.tv.ui.tv.genreTile
import tv.roxy.tv.ui.tv.homeRows
import tv.roxy.tv.ui.tv.shelves
import tv.roxy.tv.ui.tv.songTile
import java.io.File

/**
 * The TV's music drawn without a TV: ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests
 * '*TvMusicShots*' writes PNGs to app/build/shots. Skipped otherwise. With ROXY_SHOT_MUSIC
 * naming a folder of covers (<name>.jpg) and a library.json of songs, albums and artists,
 * they show those; without it, made-up names and painted covers (none are in the repo).
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMusicShots {
    @get:Rule val compose = createComposeRule()
    private val folder = System.getenv("ROXY_SHOT_MUSIC")?.takeIf { it.isNotBlank() }?.let(::File)

    @Before fun only() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        tv.roxy.tv.ui.phone.music.musicFontInTests = true
    }

    @org.junit.After fun plainAgain() { tv.roxy.tv.ui.tv.FocusMemory.muteUntil = 0L; tv.roxy.tv.ui.phone.music.musicFontInTests = false }

    private fun JsonObject.s(k: String): String? = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
    private fun JsonObject.n(k: String): Long = s(k)?.toLongOrNull() ?: 0
    private val library: JsonObject? = folder?.let { kotlinx.serialization.json.Json.parseToJsonElement(File(it, "library.json").readText()).jsonObject }
    private fun song(o: JsonObject) = MusicTrack(id = "t" + o.s("id"), title = o.s("title").orEmpty(), artist = o.s("artist").orEmpty(), artistId = "ar" + o.s("artistId"), albumId = "al" + o.s("albumId"), album = o.s("album"), durationMs = o.n("ms"), art = o.s("art"), lyrics = o.s("lyrics"), track = o.n("track").toInt(), disc = o.n("disc").toInt())

    private val names = listOf("Blue Hour" to "Mara Voss", "A Song With A Title That Runs Far Past The Edge Of Its Card" to "Kite", "1985" to "Low Tide", "Glasshouse" to "Mara Voss", "Lanterns" to "Kite", "Northern Line" to "Mara Voss, Kite", "Paper Boats" to "The Long Named Collective", "Quiet Hours" to "Low Tide", "Zero" to "Zed")
    private val songs: List<MusicTrack> = library?.get("songs")?.jsonArray?.map { song(it.jsonObject) }
        ?: (0 until 40).map { i -> names[i % names.size].let { (t, a) -> MusicTrack(id = "t$i", title = t + (if (i >= names.size) " ${i / names.size + 1}" else ""), artist = a, artistId = "ar${a.length}", albumId = "al${i % 7}", album = "Tidelands", durationMs = 170_000L + i * 7_300, art = "cover$i", lyrics = if (i % 3 == 0) "synced" else null) } }
    private val albums: List<MusicAlbum> = library?.get("albums")?.jsonArray?.map { it.jsonObject.let { o -> MusicAlbum(id = "al" + o.s("id"), title = o.s("title").orEmpty(), artist = o.s("artist").orEmpty(), year = o.n("year").toInt().takeIf { y -> y > 0 }, trackCount = o.n("n").toInt(), art = o.s("art")) } }
        ?: (0 until 16).map { i -> MusicAlbum(id = "al$i", title = listOf("Tidelands", "A Much Longer Album Name Than Fits", "INSIDE", "Lo-files")[i % 4], artist = names[i % names.size].second, year = 2010 + i, trackCount = 9 + i, art = "album$i") }
    private val artists: List<MusicArtist> = library?.get("artists")?.jsonArray?.map { it.jsonObject.let { o -> MusicArtist(id = "ar" + o.s("id"), name = o.s("name").orEmpty(), trackCount = o.n("n").toInt(), art = o.s("art") ?: songs.firstOrNull { s -> s.artistId == "ar" + o.s("id") }?.art) } }
        ?: names.map { it.second }.distinct().mapIndexed { i, n -> MusicArtist(id = "ar$i", name = n, trackCount = 30 - i * 4, art = "artist$i") }
    private val lists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24, art = songs.take(4).mapNotNull { it.art }), MusicPlaylist(id = "p2", name = "Sunday", trackCount = 1, art = songs.drop(5).take(1).mapNotNull { it.art }))
    private val nowMs = 1_800_000_000_000L
    private val home = MusicHomeData(
        MusicHome(
            recentlyPlayed = songs.drop(6).take(12).mapIndexed { i, t -> t.copy(lastPlayedAt = java.time.Instant.ofEpochMilli(nowMs - (i * i * 40L + 3) * 60_000).toString()) },
            mostPlayed = songs.take(10), recentlyAdded = albums.drop(4).take(6).map { MusicEntry(album = it) } + songs.drop(20).take(4).map { MusicEntry(track = it) },
        ),
        playlists = lists, explore = albums.drop(10).take(8), topArtists = artists.take(8),
    )

    private object NoActions : tv.roxy.tv.api.MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = emptyList()
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id)
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val sheet = SheetHost()
    private val player = PlayerHands(position = { 83_000 }, duration = { playing.durationMs })
    private val hearts = Hearts(scope) { _, _, _ -> }
    private val hands = TvMusicHands(player, MusicMenus(player, sheet, NameHost(), ToastHost(), MusicGo(), NoActions, scope, hearts = hearts), sheet, hearts)
    /** The song that plays: the first one of the library with words to show, else its second. */
    private val playing: MusicTrack = (System.getenv("ROXY_SHOT_SONG")?.let { w -> songs.firstOrNull { it.title.contains(w, ignoreCase = true) } } ?: songs[1]).copy(lyrics = "synced")
    private val now = NowPlaying(track = playing, playing = true, index = 2, count = 24, shuffled = true)

    // ---- covers

    private fun painted(key: String): ByteArray {
        val bmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val hue = ((key.hashCode() and 0x7fffffff) % 360).toFloat()
        val (top, low) = when ((key.hashCode() and 0x7fffffff) % 5) {
            0 -> floatArrayOf(hue, 0.08f, 0.98f) to floatArrayOf(hue, 0.18f, 0.90f)
            1 -> floatArrayOf(hue, 0.6f, 0.16f) to floatArrayOf(hue, 0.5f, 0.05f)
            else -> floatArrayOf(hue, 0.55f, 0.85f) to floatArrayOf((hue + 40) % 360, 0.7f, 0.35f)
        }
        val paint = android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, 320f, 320f, android.graphics.Color.HSVToColor(top), android.graphics.Color.HSVToColor(low), android.graphics.Shader.TileMode.CLAMP) }
        android.graphics.Canvas(bmp).drawRect(0f, 0f, 320f, 320f, paint)
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
    private fun cover(name: String): ByteArray = folder?.let { File(it, "$name.jpg") }?.takeIf { it.exists() }?.readBytes() ?: painted(name)

    @OptIn(coil3.annotation.DelicateCoilApi::class)
    private fun withCovers(draw: (settle: () -> Unit) -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = java.util.concurrent.Executors.newFixedThreadPool(4)
            createContext("/") { ex ->
                val path = ex.requestURI.path
                val (type, body) = if (path.startsWith("/v1/music/art/")) "image/jpeg" to cover(path.substringAfterLast('/')) else "application/json" to """{"product":"roxy","id":"srv-1"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", type)
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<tv.roxy.tv.RoxyApp>()
        kotlinx.coroutines.runBlocking { app.prefs.saveSession(tv.roxy.tv.data.Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(app).diskCache { null }.components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { app.api.http })); add(coil3.decode.BitmapFactoryDecoder.Factory()) }.build())
        try {
            draw { repeat(25) { Thread.sleep(60); compose.mainClock.advanceTimeBy(50); compose.waitForIdle() } }
        } finally {
            coil3.SingletonImageLoader.reset()
            kotlinx.coroutines.runBlocking { app.prefs.clearSession() }
            server.stop(0)
        }
    }

    private fun save(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val small by lazy { tv.roxy.tv.ui.phone.music.pixelsOf(cover(playing.art.orEmpty()))!! }
    private val seed by lazy { Color(tv.roxy.tv.music.CoverColour.mix(small)!!) }

    /** [page] as the TV shows it, with the remote's [keys] pressed on it. [tinted]: a song plays, and the page wears its colour. */
    private fun drawn(name: String, keys: List<Key> = emptyList(), rail: Boolean = true, tinted: Boolean = true, page: @Composable () -> Unit) = withCovers { settle ->
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme {
                CompositionLocalProvider(LocalMusicSeed provides if (tinted) seed else RoxyColors.accent) {
                    TvShell(current = if (rail) RailPage.Music else null, onSelect = {}, onSwitchProfile = {}, music = true) { page() }
                }
            }
        }
        settle()
        // (As one comes to it: OK on the rail's Music.)
        if (rail) { compose.onNodeWithTag("rail-Music").performClick(); compose.mainClock.advanceTimeBy(700); compose.waitForIdle() }
        for (k in keys) { compose.onRoot().performKeyInput { pressKey(k) }; compose.mainClock.advanceTimeBy(400); compose.waitForIdle() }
        settle()
        save(name)
    }

    private fun shelf(name: String, key: String, tiles: List<tv.roxy.tv.ui.tv.MusicTile>, keys: List<Key> = listOf(Key.DirectionRight), playing: NowPlaying = now, words: String = "", found: Shown<List<tv.roxy.tv.ui.tv.MusicTile>>? = null) = drawn(name, keys) {
        TvMusicPage { TvMusicLibraryBody(shelves(discover = true), key, Shown.Ready(tiles), playing, hands, onShelf = {}, onRetry = {}, words = words, found = found, home = Shown.Ready(homeRows(home, nowMs = nowMs))) }
    }

    @Test fun home() = shelf("tv-music-home", "home", emptyList())
    @Test fun homeFurtherDown() = shelf("tv-music-home-down", "home", emptyList(), listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionRight, Key.DirectionRight, Key.DirectionDown, Key.DirectionDown))
    @Test fun homeOnItsList() = shelf("tv-music-home-side", "home", emptyList(), emptyList())
    @Test fun homeWithNothingPlaying() = drawn("tv-music-home-quiet", listOf(Key.DirectionRight), tinted = false) {
        TvMusicPage { TvMusicLibraryBody(shelves(), "home", Shown.Reading, NowPlaying(), hands, onShelf = {}, onRetry = {}, home = Shown.Ready(homeRows(home, nowMs = nowMs))) }
    }
    @Test fun homeBeingRead() = drawn("tv-music-home-reading") { TvMusicPage { TvMusicLibraryBody(shelves(), "home", Shown.Reading, now, hands, onShelf = {}, onRetry = {}) } }
    @Test fun songs() = shelf("tv-music-songs", "songs", listOf(playing).map(::songTile) + songs.filter { it.id != playing.id }.map(::songTile), listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionRight))
    @Test fun albums() = shelf("tv-music-albums", "albums", albums.map(::albumTile), listOf(Key.DirectionRight, Key.DirectionRight))
    @Test fun artists() = shelf("tv-music-artists", "artists", artists.map(::artistTile), listOf(Key.DirectionRight, Key.DirectionRight))
    @Test fun genres() = shelf("tv-music-genres", "genres", listOf("Pop", "Rock", "Hip-Hop", "Soundtrack", "J-Pop", "Electronic", "Metal", "Comedy", "Dance").mapIndexed { i, n -> genreTile(MusicGenre(n, 120 - i * 11)) })
    @Test fun search() = shelf(
        "tv-music-search", SEARCH_SHELF, emptyList(), listOf(Key.DirectionRight, Key.DirectionDown), words = "bl",
        found = Shown.Ready(foundTiles(tv.roxy.tv.api.MusicSearch(artists = artists.take(5), albums = albums.take(3), tracks = songs.drop(3).take(5)))),
    )

    @Test fun searchOnItsField() = shelf(
        "tv-music-search-field", SEARCH_SHELF, emptyList(), listOf(Key.DirectionRight), words = "bl",
        found = Shown.Ready(foundTiles(tv.roxy.tv.api.MusicSearch(artists = artists.take(5), albums = albums.take(3), tracks = songs.drop(3).take(5)))),
    )
    @Test fun searchTypedIn() = shelf("tv-music-search-typing", SEARCH_SHELF, emptyList(), listOf(Key.DirectionRight, Key.DirectionCenter), words = "blue ho", found = Shown.Ready(albums.take(4).map(::albumTile)))
    @Test fun searchWithNothingTyped() = shelf("tv-music-search-empty", SEARCH_SHELF, emptyList(), listOf(Key.DirectionRight))

    private val page = library?.get("page")?.jsonObject
    private val album = page?.let { p -> TvSongs(p.s("title").orEmpty(), "${p.s("artist")}  ·  ${p.s("year")}  ·  ${p["songs"]!!.jsonArray.size} songs  ·  46:12", p["songs"]!!.jsonArray.map { song(it.jsonObject) }, art = p.s("art"), heart = HeartOf("album", "x", loaded = true)) }
        ?: TvSongs("Tidelands", "Mara Voss  ·  2021  ·  12 songs  ·  42:10", songs.take(12).mapIndexed { i, t -> t.copy(track = i + 1, disc = 1, art = "album0") }, art = "album0", heart = HeartOf("album", "x", loaded = true))

    @Test fun anAlbum() = drawn("tv-music-album", rail = false) { TvMusicPage(coverSeed(album.art)) { TvMusicSongsBody(album, now.copy(track = album.tracks[2]), hands) } }
    @Test fun anAlbumFurtherDown() = drawn("tv-music-album-down", listOf(Key.DirectionRight) + List(4) { Key.DirectionDown }, rail = false) { TvMusicPage(coverSeed(album.art)) { TvMusicSongsBody(album, now.copy(track = album.tracks[2]), hands) } }
    @Test fun anArtist() = drawn("tv-music-artist", listOf(Key.DirectionRight), rail = false) {
        val a = artists.first()
        TvMusicPage(coverSeed(a.art)) { TvMusicSongsBody(TvSongs(a.name, "14 songs  ·  51:03", songs.take(14), art = a.art, round = true, heart = HeartOf("artist", "x", loaded = false), albums = albums.take(6)), now, hands) }
    }
    private fun coverSeed(art: String?): Color = tv.roxy.tv.ui.phone.music.pixelsOf(cover(art.orEmpty()))?.let { tv.roxy.tv.music.CoverColour.mix(it) }?.let { Color(it) } ?: seed

    private val queue = PlayQueue(entries = (songs.drop(3).take(2) + playing + songs.drop(8).take(20)).mapIndexed { i, t -> QueueEntry(i + 1L, t) }, index = 2)
    private val words = Lyrics(source = "file", synced = true, lines = listOf("I saw the light go down", "Over the harbour wall", "And nobody made a sound", "Nobody at all", "", "Hold the line, hold the line for me", "Till the morning comes around again", "Hold the line, hold the line for me", "I will be there by then", "", "Seven boats and a quiet tide", "Seven names on the door").mapIndexed { i, l -> LyricLine(35_000L + i * 9_000, l) })

    private fun player(name: String, kind: String, keys: List<Key> = emptyList(), side: PlayerSide = PlayerSide.None, note: String? = null, playing: NowPlaying = now) = drawn(name, keys, rail = false) {
        val bitmap = cover(this.playing.art.orEmpty()).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() }
        val choice = BackdropChoice(kind, moves = false, picture = { _ -> androidx.compose.foundation.Image(bitmap, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }, light = CoverLight.of(small, 32))
        val beside = androidx.compose.runtime.remember { mutableStateOf(side) }
        CompositionLocalProvider(LocalBackdrop provides choice) {
            TvNowPlaying(playing, queue, note, hands, lyrics = { words }, side = beside.value, onSide = { beside.value = it }, wave = { List(400) { i -> (60 + 150 * kotlin.math.abs(kotlin.math.sin(i / 23.0)) * (0.55 + 0.45 * kotlin.math.sin(i / 3.1))).toInt().coerceIn(8, 255) } })
        }
    }

    @Test fun whatPlays() = player("tv-music-now", "bokeh")
    @Test fun whatPlaysOverItsCover() = player("tv-music-now-cover", "cover", listOf(Key.DirectionUp))
    @Test fun whatPlaysOverItsColours() = player("tv-music-now-mesh", "mesh", listOf(Key.DirectionLeft), note = "Can't reach Roxy. Waiting.")
    @Test fun whatPlaysOverLights() = player("tv-music-now-lights", "lights")
    @Test fun whatPlaysPlain() = player("tv-music-now-plain", "off", playing = now.copy(playing = false, loading = false))
    @Test fun whatPlaysWithItsQueue() = player("tv-music-now-queue", "bokeh", List(4) { Key.DirectionRight } + Key.DirectionCenter + Key.DirectionDown)
    @Test fun whatPlaysWithItsWords() = player("tv-music-now-words", "bokeh", side = PlayerSide.Lyrics)
    @Test fun whatPlaysWithItsWordsOverItsCover() = player("tv-music-now-words-cover", "cover", side = PlayerSide.Lyrics)
    @Test fun whatPlaysAndHasNoWords() = player("tv-music-now-no-words", "bokeh", side = PlayerSide.Lyrics, playing = now.copy(track = playing.copy(lyrics = null)))

    private fun over(name: String, content: @Composable () -> Unit) = drawn(name, rail = false) {
        TvMusicColors { Box(Modifier.fillMaxSize().background(RoxyColors.background), contentAlignment = Alignment.Center) { content() } }
    }
    @Test fun aSongsMenu() {
        hands.menus!!.let { m -> sheet.show(m.song(playing, listOf(tv.roxy.tv.ui.phone.music.levellingEntry("on") {}, tv.roxy.tv.ui.phone.music.autoplayEntry(true) {}, tv.roxy.tv.ui.phone.music.backdropEntry("bokeh") {}, tv.roxy.tv.ui.phone.music.SheetEntry("Clear the queue", danger = true) {}))) }
        over("tv-music-menu") { TvMusicMenuBody(sheet.ask!!, onPick = {}) }
    }
    @Test fun aListOfChoices() = over("tv-music-choices") { TvMusicMenuBody(tv.roxy.tv.ui.phone.music.backdropChoices("bokeh", hasPicture = false, set = {}, pickPicture = null), onPick = {}) }
    @Test fun aNameAskedFor() = over("tv-music-name") { TvMusicNameBody(NameAsk("New playlist", "Create", initial = "Late drives") {}, scope, onDone = {}, onCancel = {}) }
    @Test fun whatIsSaidInPassing() {
        val toast = ToastHost().apply { show("Added to the queue") }
        over("tv-music-toast") { TvMusicToast(toast) }
    }
}
