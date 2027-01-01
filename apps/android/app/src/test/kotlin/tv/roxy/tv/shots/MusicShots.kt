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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap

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

    @Before fun only() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        // The drawings show the side in its own typeface, where this checkout has the file.
        tv.roxy.tv.ui.phone.music.musicFontInTests = true
    }

    @org.junit.After fun plainAgain() { tv.roxy.tv.ui.phone.music.musicFontInTests = false }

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
                CompositionLocalProvider(
                    LocalSideSwitch provides SideSwitch(side, listOf(Side.Video, Side.Music)) {},
                    tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides { _: tv.roxy.tv.ui.phone.music.MusicPlace -> }, tv.roxy.tv.ui.phone.music.LocalMusicSearch provides {},
                ) {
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
        val heard = data.copy(home = data.home.copy(recentlyPlayed = data.home.recentlyPlayed.mapIndexed { i, t -> t.copy(lastPlayedAt = java.time.Instant.ofEpochMilli(1_800_000_000_000L - (i * i * 40L + 3) * 60_000).toString()) }))
        phone(Side.Music, Tab.MusicHome) { CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides {}) { MusicHomeBody(MusicHomeState.Ready(heard), bottomInset = 0.dp, onConfigure = {}, nowMs = 1_800_000_000_000L, onCloseWrapped = {}) } }
        shot("music-home")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun theFigures() {
        val d = tv.roxy.tv.ui.phone.music.StatsData(songs = 816, albums = 57, artists = 300, genres = 41, playlists = 2, liked = 12, played = 205, most = data.home.mostPlayed.mapIndexed { i, t -> t.copy(playCount = 40 - i * 9) })
        phone(Side.Music, Tab.MusicHome) { CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalKeptIds provides setOf("t1", "t2", "t3"), tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides {}) { tv.roxy.tv.ui.phone.music.MusicStatsBody(tv.roxy.tv.ui.phone.music.Read.Ready(d), bottomInset = 0.dp) } }
        shot("music-stats")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun whatWasListenedTo() {
        val now = java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
        val log = data.home.recentlyPlayed.mapIndexed { i, t -> tv.roxy.tv.api.MusicPlay(java.time.Instant.ofEpochMilli(now - (i * i * 400L + 20) * 60_000).toString(), t) }
        phone(Side.Music, Tab.MusicPlaylists) { tv.roxy.tv.ui.phone.music.MusicHistoryBody(tv.roxy.tv.ui.phone.music.Read.Ready(log), bottomInset = 0.dp, nowMs = now) }
        shot("music-history")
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

    /** A cover's colour for the drawings that show the side tinted by a song (no picture loads here). */
    private val warm = Color(0xFF9A4A32)

    /** Menus that ask nothing of a server (the drawings). */
    private object noActions : tv.roxy.tv.api.MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = emptyList()
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id)
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun nowPlaying() = nowPlayingWith(tv.roxy.tv.ui.phone.music.BackdropChoice(), "music-now")

    /** The open player over its cover, blurred and dimmed (a painted stand-in for the cover: no picture loads here). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun nowPlayingOverItsCover() = nowPlayingWith(tv.roxy.tv.ui.phone.music.BackdropChoice("cover", moves = false, picture = { _ -> paintedCover() }, light = tv.roxy.tv.ui.phone.music.CoverLight(top = 0xFFE08A4E.toInt(), low = 0xFF1C3550.toInt())), "music-now-cover")

    /** The open player over a picture of the listener's own (a painted stand-in). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun nowPlayingOverYourPicture() = nowPlayingWith(tv.roxy.tv.ui.phone.music.BackdropChoice("image", moves = false, picture = { _ -> paintedCover() }, light = tv.roxy.tv.ui.phone.music.CoverLight(top = 0xFFE08A4E.toInt(), low = 0xFF1C3550.toInt())), "music-now-picture")

    /**
     * The player over real covers, any background (ROXY_SHOT_KIND): local files named in ROXY_SHOT_COVERS
     * (paths, comma between), read as the app reads a cover (its colour, its light, its
     * vivid colours). Nothing is drawn without it: the covers are not in the repo.
     */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun nowPlayingOverRealCovers() {
        val paths = System.getenv("ROXY_SHOT_COVERS")?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        org.junit.Assume.assumeTrue("no covers named", paths.isNotEmpty())
        val kind = System.getenv("ROXY_SHOT_KIND") ?: "cover"
        val path = paths[(System.getenv("ROXY_SHOT_INDEX") ?: "0").toInt()]
        val bytes = File(path).readBytes()
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
        val small = tv.roxy.tv.ui.phone.music.pixelsOf(bytes)!!
        val seed = Color(tv.roxy.tv.music.CoverColour.mix(small)!!)
        val light = tv.roxy.tv.ui.phone.music.CoverLight.of(small, 32)
        val choice = tv.roxy.tv.ui.phone.music.BackdropChoice(kind, moves = false, picture = { _ ->
            androidx.compose.foundation.Image(bitmap, null, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        }, light = light)
        nowPlayingWith(choice, "music-real-$kind-${File(path).nameWithoutExtension}", advance = 9_000, seed = seed, settle = 4_000)
    }

    /** The open player over its cover's colours, drifting. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun nowPlayingOverItsColours() = nowPlayingWith(tv.roxy.tv.ui.phone.music.BackdropChoice("mesh", moves = false), "music-now-mesh", advance = 9_000)

    /**
     * The player with visualisers [on], driven by hand: music-like bands (the lows strongest),
     * a steady level, then a beat a little before the picture, so rings and sparks are out.
     */
    private fun visualiserShot(on: Set<String>, name: String, backdrop: tv.roxy.tv.ui.phone.music.BackdropChoice = tv.roxy.tv.ui.phone.music.BackdropChoice()) {
        val running = tv.roxy.tv.ui.phone.music.VisualiserState()
        val choice = tv.roxy.tv.ui.phone.music.VisualiserChoice(on, running)
        val song = track(1, "Blue Hour", "Mara Voss").copy(album = "Tidelands", lyrics = "synced", art = "abc123")
        val hands = tv.roxy.tv.ui.phone.music.PlayerHands(position = { 65_000 }, duration = { 187_000 })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    tv.roxy.tv.ui.phone.music.LocalHearts provides tv.roxy.tv.music.Hearts(kotlinx.coroutines.MainScope()) { _, _, _ -> },
                    tv.roxy.tv.ui.phone.music.LocalBackdrop provides backdrop,
                    tv.roxy.tv.ui.phone.music.LocalVisualiser provides choice,
                ) {
                    MusicColors(seed = Color(0xFF6A60C8)) {
                        tv.roxy.tv.ui.phone.music.NowPlayingPage(tv.roxy.tv.music.NowPlaying(track = song, playing = true, index = 2, count = 9), hands, note = null, queue = tv.roxy.tv.music.PlayQueue(), lyrics = { tv.roxy.tv.api.Lyrics() }, playback = emptyList(), wave = { List(400) { i -> (60 + 150 * kotlin.math.abs(kotlin.math.sin(i / 23.0)) * (0.55 + 0.45 * kotlin.math.sin(i / 3.1))).toInt().coerceIn(8, 255) } }, onClose = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1500)
        val bands = FloatArray(tv.roxy.tv.music.SoundBands.COUNT) { b -> (0.95f - b * 0.025f + 0.06f * kotlin.math.sin(b * 1.7f)).coerceIn(0f, 1f) }
        repeat(60) { running.step(0.05f, playing = true, loudness = 0.45f, bands = bands, motesOn = true) }
        running.step(0.016f, true, 0.95f, bands, true)
        repeat(8) { running.step(0.05f, true, 0.6f, bands, true) }
        compose.mainClock.advanceTimeBy(100)
        shot(name)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun visualiserBarsAndTheExtras() = visualiserShot(setOf("bars", "glow", "rings", "burst", "particles"), "music-vis-bars")

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun visualiserWavesAndEdges() = visualiserShot(setOf("waves", "edges"), "music-vis-waves")

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun visualiserMirroredBars() = visualiserShot(setOf("mirrored", "glow"), "music-vis-mirrored")

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun visualiserOutline() = visualiserShot(setOf("outline", "rings", "burst", COLOURS_FROM_COVER), "music-vis-outline")

    private val COLOURS_FROM_COVER = tv.roxy.tv.ui.phone.music.COVER_COLOURS

    /** Every theme behind a music page (an empty one, so the theme shows), after some seconds of it. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun themesBehindAPage() {
        var theme by androidx.compose.runtime.mutableStateOf("particles")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalTheme provides tv.roxy.tv.ui.phone.music.ThemeChoice(behind = theme, now = java.time.LocalDateTime.of(2026, 6, 1, 12, 0))) {
                    MusicColors(seed = Color(0xFF6A60C8)) { tv.roxy.tv.ui.phone.music.MusicPage { } }
                }
            }
        }
        for ((t, _) in tv.roxy.tv.music.Themes.ALL) {
            theme = t
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(12_000)
            shot("music-theme-$t")
        }
    }

    /** A cover to blur: warm sky over a dark sea, a pale sun. */
    @androidx.compose.runtime.Composable
    private fun paintedCover() {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFFE08A4E), Color(0xFF9A4A32), Color(0xFF2B2440))))
            drawCircle(Color(0xFFFFE3B0), radius = size.minDimension * 0.18f, center = androidx.compose.ui.geometry.Offset(size.width * 0.66f, size.height * 0.38f))
            drawRect(Color(0xFF1C3550), topLeft = androidx.compose.ui.geometry.Offset(0f, size.height * 0.62f), size = androidx.compose.ui.geometry.Size(size.width, size.height * 0.38f))
        }
    }

    private fun nowPlayingWith(backdrop: tv.roxy.tv.ui.phone.music.BackdropChoice, name: String, advance: Long = 1500, seed: Color = warm, settle: Long = 0) {
        val song = track(1, "Blue Hour", "Mara Voss").copy(album = "Tidelands", lyrics = "synced", art = "abc123")
        val hands = tv.roxy.tv.ui.phone.music.PlayerHands(position = { 65_000 }, duration = { 187_000 })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalHearts provides tv.roxy.tv.music.Hearts(kotlinx.coroutines.MainScope()) { _, _, _ -> }, tv.roxy.tv.ui.phone.music.LocalBackdrop provides backdrop) {
                    MusicColors(seed = seed) {
                        tv.roxy.tv.ui.phone.music.NowPlayingPage(tv.roxy.tv.music.NowPlaying(track = song, playing = true, index = 2, count = 9, shuffled = true), hands, note = null, queue = tv.roxy.tv.music.PlayQueue(), lyrics = { tv.roxy.tv.api.Lyrics() }, playback = emptyList(), wave = { List(400) { i -> (60 + 150 * kotlin.math.abs(kotlin.math.sin(i / 23.0)) * (0.55 + 0.45 * kotlin.math.sin(i / 3.1))).toInt().coerceIn(8, 255) } }, onClose = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(advance)
        // A scene's shading is worked out off the main thread: given time, then eased in.
        if (settle > 0) {
            repeat((settle / 100).toInt()) {
                compose.mainClock.advanceTimeBy(100)
                Thread.sleep(30)
            }
        }
        shot(name)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun aSongPlaysFromItsAlbum() {
        val songs = listOf(track(1, "Blue Hour", "Mara Voss").copy(disc = 1, track = 1, album = "Tidelands", year = 2021), track(2, "Glasshouse", "Mara Voss, Kite").copy(disc = 1, track = 2, album = "Tidelands", year = 2021, favorite = true), track(3, "Lanterns", "Mara Voss").copy(disc = 1, track = 3, album = "Tidelands", year = 2021), track(4, "Northern Line", "Mara Voss").copy(disc = 1, track = 4, album = "Tidelands", year = 2021))
        val from = tv.roxy.tv.music.PlayedFrom.album("al1")
        val now = tv.roxy.tv.music.NowPlaying(track = songs[1], playing = true, index = 1, count = 4, from = from)
        val hands = tv.roxy.tv.ui.phone.music.PlayerHands(position = { 65_000 }, duration = { 187_000 })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    tv.roxy.tv.ui.phone.music.LocalNowPlaying provides now, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm, tv.roxy.tv.ui.phone.music.LocalKeptIds provides setOf("t1", "t3"),
                    tv.roxy.tv.ui.phone.music.LocalHearts provides tv.roxy.tv.music.Hearts(kotlinx.coroutines.MainScope()) { _, _, _ -> },
                    LocalSideSwitch provides SideSwitch(Side.Music, listOf(Side.Video, Side.Music)) {},
                ) {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.weight(1f)) { tv.roxy.tv.ui.phone.music.MusicAlbumBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.AlbumDetail(album(1, "Tidelands", "Mara Voss").copy(year = 2021, artistId = "ar1"), songs)), bottomInset = 0.dp) }
                        MusicColors { tv.roxy.tv.ui.phone.music.MusicBar(now, hands, onOpen = {}) }
                        MusicColors { MusicBottomBar(Side.Music.tabs, Tab.MusicLibrary, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1200)
        shot("music-playing-album")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun aSongsMenu() {
        val host = tv.roxy.tv.ui.phone.music.SheetHost()
        host.show(tv.roxy.tv.ui.phone.music.SheetAsk("Blue Hour", "Mara Voss", listOf("Play next", "Add to queue", "Add to playlist\u2026", "Keep on the phone", "Start radio", "Go to artist", "Go to album").map { tv.roxy.tv.ui.phone.music.SheetEntry(it) {} } + tv.roxy.tv.ui.phone.music.SheetEntry("Volume levelling", detail = "On") {}, art = "cover"))
        val toast = tv.roxy.tv.ui.phone.music.ToastHost().apply { show("Playing next") }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm) {
                    tv.roxy.tv.ui.phone.music.MusicPage { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
                    MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(host); tv.roxy.tv.ui.phone.music.ToastLayer(toast, bottomInset = 420.dp) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        shot("music-menu")
    }

    /** The volume levelling's choices: each name whole, what it does beside it or under it (SheetRowTest). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun theLevellingList() {
        val host = tv.roxy.tv.ui.phone.music.SheetHost()
        host.show(tv.roxy.tv.ui.phone.music.levellingChoices(tv.roxy.tv.music.LEVEL_NORMAL) {})
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm) {
                    tv.roxy.tv.ui.phone.music.MusicPage { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
                    MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(host) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        shot("music-levelling")
    }

    /** A list longer than its window: a bar at its right and its last row fading say that there is more (ScrollHint.kt). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun aLongList() {
        val host = tv.roxy.tv.ui.phone.music.SheetHost()
        host.show(tv.roxy.tv.ui.phone.music.themeChoices("auto", over = false) {})
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm) {
                    tv.roxy.tv.ui.phone.music.MusicPage { MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp) }
                    MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(host) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        shot("music-long-list")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun theQueue() {
        val songs = listOf(track(1, "Blue Hour", "Mara Voss"), track(2, "Glasshouse", "Mara Voss, Kite"), track(3, "Lanterns", "Mara Voss"), track(4, "Northern Line", "Low Tide"), track(5, "1985", "Low Tide"), track(6, "Quiet Hours", "Kite")).map { it.copy(album = "Tidelands", year = 2021) }
        val queue = tv.roxy.tv.music.PlayQueue.start(songs, 1)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicColors(seed = warm) {
                    Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.phone.music.LocalMusicLook.current.page)) {
                        tv.roxy.tv.ui.phone.music.QueuePage(queue, tv.roxy.tv.music.NowPlaying(track = songs[1], playing = true, index = 1, count = 6), tv.roxy.tv.ui.phone.music.PlayerHands(), onClose = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        shot("music-queue")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun playlistsTab() {
        val lists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 24, durationMs = 5_400_000, art = listOf("a", "b", "c", "d")), MusicPlaylist(id = "p2", name = "Sunday", trackCount = 1, durationMs = 200_000), MusicPlaylist(id = "p3", name = "2020 vibes", trackCount = 36, durationMs = 6_540_000, art = listOf("a", "b", "c", "d")))
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    LocalSideSwitch provides SideSwitch(Side.Music, listOf(Side.Video, Side.Music)) {}, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm,
                    tv.roxy.tv.ui.phone.music.LocalKeptIds provides setOf("t1", "t2", "t3"), tv.roxy.tv.ui.phone.music.LocalOpenKept provides {},
                    tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides { _: tv.roxy.tv.ui.phone.music.MusicPlace -> }, tv.roxy.tv.ui.phone.music.LocalMusicSearch provides {},
                ) {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.weight(1f)) { tv.roxy.tv.ui.phone.music.MusicPlaylistsBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.PlaylistsData(liked = 12, playlists = lists, played = 205)), bottomInset = 0.dp) }
                        MusicColors { MusicBottomBar(Side.Music.tabs, Tab.MusicPlaylists, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                    }
                }
            }
        }
        shot("music-playlists")
    }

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

    // ---- music Discover (ui/phone/music/Discover.kt, DiscoverPages.kt; the TV's shelf in ui/tv/TvMusic.kt)
    //
    // Its marks lie on covers, so these are drawn over pictures: a stand-in server answers every cover asked for with a
    // painted one (each key its own colours, light ones and dark ones among them).

    private fun painted(key: String): ByteArray {
        val bmp = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val hue = ((key.hashCode() and 0x7fffffff) % 360).toFloat()
        // Some covers are nearly white and some nearly black: a mark must read on both.
        val (top, low) = when ((key.hashCode() and 0x7fffffff) % 5) {
            0 -> android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.08f, 0.98f)) to android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.18f, 0.90f))
            1 -> android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.16f)) to android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.5f, 0.05f))
            else -> android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.85f)) to android.graphics.Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.7f, 0.35f))
        }
        val paint = android.graphics.Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, 320f, 320f, top, low, android.graphics.Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, 320f, 320f, paint)
        c.drawCircle(210f, 120f, 56f, android.graphics.Paint().apply { color = android.graphics.Color.HSVToColor(floatArrayOf((hue + 180) % 360, 0.35f, 0.95f)); isAntiAlias = true })
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /**
     * Draws with a server behind the app that has a picture for every cover; [settle] gives the pictures time to arrive.
     * (On a computer the pictures are read by Android's older reader: the one the app's loader picks is a device's own.)
     */
    @OptIn(coil3.annotation.DelicateCoilApi::class)
    private fun withCovers(draw: (settle: () -> Unit) -> Unit) {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val path = ex.requestURI.path
                val (type, body) = if (path.startsWith("/v1/music/")) "image/jpeg" to painted(path.substringAfterLast('/')) else "application/json" to """{"product":"roxy","id":"srv-1"}""".toByteArray()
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
            // (Pictures are fetched and decoded on threads of their own; the page's clock is held, for the ring that turns.)
            draw { repeat(25) { Thread.sleep(80); compose.mainClock.advanceTimeBy(50); compose.waitForIdle() } }
        } finally {
            coil3.SingletonImageLoader.reset()
            kotlinx.coroutines.runBlocking { app.prefs.clearSession() }
            server.stop(0)
        }
    }

    private fun named(name: String, ref: String? = "a-" + name.lowercase().replace(' ', '-')) = tv.roxy.tv.api.DiscoverNamed(name, ref)
    private fun suggestion(n: Int, title: String, artist: String, why: String? = null, album: String? = null) = tv.roxy.tv.api.DiscoverCard(
        kind = "song", ref = "s-$n", key = "k-$n", title = title, artists = listOf(named(artist)), album = album?.let { tv.roxy.tv.api.DiscoverAlbumOf(it, "b-$n") }, seconds = 170 + n * 9, art = "cover$n", why = why,
    )
    private fun getOf(c: tv.roxy.tv.api.DiscoverCard, state: String, progress: Double? = null, reason: String? = null, message: String? = null, track: MusicTrack? = null, retryAt: String? = null) =
        tv.roxy.tv.api.DiscoverGet(id = "g-" + c.key, ref = c.ref, key = c.key, title = c.title, artist = c.credit, art = c.art, state = state, progress = progress, reason = reason, message = message, track = track, trackId = track?.id, retryAt = retryAt)

    private val fromHistory = listOf(
        suggestion(1, "Heavy Is the Crown", "Linkin Park", "played 19 times", "From Zero"), suggestion(2, "Bling-Bang-Bang-Born", "Creepy Nuts", "played 14 times"), suggestion(3, "Everybody (Backstreet's Back)", "Backstreet Boys", "played 11 times"),
        suggestion(4, "A Song With A Title That Runs Long", "An Artist With A Long Name", "played 9 times"), suggestion(5, "Luna", "Joost", "played 7 times"), suggestion(6, "Northern Line", "Mara Voss", "played 5 times"),
    )
    private val becauseOf = listOf(suggestion(11, "Gabberland", "Joost", "like Europapa"), suggestion(12, "Friesenjung", "Ski Aggu", "like Europapa"), suggestion(13, "Doe Maar Lekker Gek", "Kris Kross Amsterdam", "like Europapa"), suggestion(14, "Wachtmuziek", "Joost", "like Europapa"))
    private val newAlbums = listOf(
        tv.roxy.tv.api.DiscoverCard(kind = "album", ref = "b-1", key = "ka-1", title = "Unity", artists = listOf(named("Joost")), year = 2026, release = "album", songs = 12, art = "album1", why = "new from Joost"),
        tv.roxy.tv.api.DiscoverCard(kind = "album", ref = "b-2", key = "ka-2", title = "Up From the Bottom", artists = listOf(named("Linkin Park")), year = 2026, release = "single", songs = 1, art = "album2", why = "new from Linkin Park"),
        tv.roxy.tv.api.DiscoverCard(kind = "album", ref = "b-3", key = "ka-3", title = "Legacy", artists = listOf(named("Creepy Nuts")), year = 2025, release = "ep", songs = 5, art = "album3"),
    )
    private val likeArtists = listOf("Ski Aggu", "Käärijä", "Flemming", "Bizzey", "Tommy Cash").mapIndexed { i, n -> tv.roxy.tv.api.DiscoverCard(kind = "artist", ref = "a-$i", key = "kr-$i", title = n, art = "artist$i", inLibrary = i == 3) }
    private val discoverRows = listOf(
        tv.roxy.tv.api.MusicDiscoverRow("history", "From your history", fromHistory), tv.roxy.tv.api.MusicDiscoverRow("because:t1", "Because you listened to Europapa", becauseOf),
        tv.roxy.tv.api.MusicDiscoverRow("more", "More from artists you play", newAlbums), tv.roxy.tv.api.MusicDiscoverRow("like:ar1", "Artists like Joost", likeArtists),
    )
    private val arrivedSong = track(71, "Everybody (Backstreet's Back)", "Backstreet Boys").copy(art = "cover3")

    /** How the profile's gets stand in these drawings: one waiting, one being fetched, one arrived, one failed, one held back. */
    private val getsNow = tv.roxy.tv.music.Gets.Now(
        listOf(
            getOf(fromHistory[1], tv.roxy.tv.api.GetState.FETCHING, progress = 0.4), getOf(fromHistory[2], tv.roxy.tv.api.GetState.DONE, track = arrivedSong), getOf(fromHistory[3], tv.roxy.tv.api.GetState.FAILED, reason = "not_found", message = "The source could not find this song."),
            getOf(fromHistory[4], tv.roxy.tv.api.GetState.QUEUED), getOf(becauseOf[1], tv.roxy.tv.api.GetState.LATER, reason = "refused", retryAt = "2026-12-19T22:30:00Z"),
        ),
        tv.roxy.tv.api.DiscoverLimits(atOnce = 3, perDay = 50, underWay = 3, today = 7), read = true,
    )
    private val shotNow = java.time.Instant.parse("2026-12-19T18:00:00Z").toEpochMilli()

    /** Discover's hands for a drawing: the Get is there to be seen, and nothing answers a press. */
    private fun discoverHands(host: tv.roxy.tv.ui.phone.music.SheetHost = tv.roxy.tv.ui.phone.music.SheetHost()): tv.roxy.tv.ui.phone.music.DiscoverHands {
        val scope = kotlinx.coroutines.MainScope()
        val nobody = object : tv.roxy.tv.api.DiscoverCalls {
            override suspend fun discover() = tv.roxy.tv.api.DiscoverPage()
            override suspend fun discoverSearch(words: String) = tv.roxy.tv.api.DiscoverFound()
            override suspend fun discoverArtist(ref: String) = tv.roxy.tv.api.DiscoverArtistPage()
            override suspend fun discoverAlbum(ref: String) = tv.roxy.tv.api.DiscoverAlbumPage()
            override suspend fun discoverSimilar(ref: String) = tv.roxy.tv.api.DiscoverSimilar()
            override suspend fun discoverGets() = tv.roxy.tv.api.DiscoverGets()
            override suspend fun discoverGet(card: tv.roxy.tv.api.DiscoverCard) = getOf(card, tv.roxy.tv.api.GetState.QUEUED)
            override suspend fun discoverGiveUp(id: String) = Unit
            override suspend fun discoverHide(card: tv.roxy.tv.api.DiscoverCard, undo: Boolean) = Unit
        }
        return tv.roxy.tv.ui.phone.music.DiscoverHands(tv.roxy.tv.music.Discover(scope, nobody) { 0 }, host, scope)
    }

    private fun discoverShot(name: String, tab: Tab = Tab.MusicHome, seed: Color? = null, host: tv.roxy.tv.ui.phone.music.SheetHost? = null, page: @androidx.compose.runtime.Composable () -> Unit) = withCovers { settle ->
        compose.mainClock.autoAdvance = false // the ring of a song being fetched turns for ever
        val hands = discoverHands(host ?: tv.roxy.tv.ui.phone.music.SheetHost())
        phone(Side.Music, tab) {
            CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalDiscover provides hands, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides (seed ?: tv.roxy.tv.ui.theme.RoxyColors.accent), tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides {}) {
                page()
                if (host != null) MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(host) }
            }
        }
        compose.mainClock.advanceTimeBy(400)
        settle()
        shot(name)
    }

    // ---- a tablet, beside its rail: songs lie beside each other there (ui/phone/music/SongLines.kt)

    private fun tabletShot(name: String, tab: Tab = Tab.MusicLibrary, page: @androidx.compose.runtime.Composable () -> Unit) = withCovers { settle ->
        compose.mainClock.autoAdvance = false
        val hands = discoverHands()
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    LocalSideSwitch provides SideSwitch(Side.Music, listOf(Side.Video, Side.Music)) {}, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm,
                    tv.roxy.tv.ui.phone.music.LocalHearts provides tv.roxy.tv.music.Hearts(kotlinx.coroutines.MainScope()) { _, _, _ -> },
                    tv.roxy.tv.ui.phone.music.LocalNowPlaying provides tv.roxy.tv.music.NowPlaying(track = manySongs[1], playing = true, index = 1, count = manySongs.size, from = tv.roxy.tv.music.PlayedFrom.album("al1")),
                    tv.roxy.tv.ui.phone.music.LocalDiscover provides hands, tv.roxy.tv.ui.phone.music.LocalKeptIds provides setOf("t1", "t5"),
                    tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides { _: tv.roxy.tv.ui.phone.music.MusicPlace -> }, tv.roxy.tv.ui.phone.music.LocalMusicSearch provides {},
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        MusicColors { tv.roxy.tv.ui.phone.TabRail(Side.Music, tab, covered = false, profileName = "Sam", avatarUrl = null, look = tv.roxy.tv.ui.phone.music.LocalMusicLook.current, onSelect = {}) }
                        tv.roxy.tv.ui.phone.BesideRail { page() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(900)
        settle()
        shot(name)
    }

    private val manySongs = (1..40).map { i ->
        track(i, listOf("Blue Hour", "Glasshouse", "A Song With A Title That Runs To A Second Line", "Lanterns", "1985", "Northern Line", "Quiet Hours")[i % 7], listOf("Mara Voss", "Kite", "Low Tide", "The Long Named Collective")[i % 4])
            .copy(art = "cover${i % 9}", album = listOf("Tidelands", "Paper Boats")[i % 2], year = 2021, favorite = i % 3 == 0, disc = if (i <= 10) 1 else 2, track = if (i <= 10) i else i - 10, playCount = 60 - i)
    }
    private val tidelands = album(1, "Tidelands", "Mara Voss").copy(year = 2021, artistId = "ar1", art = "cover1")
    private fun songsPage(name: String) = tabletShot(name) { tv.roxy.tv.ui.phone.music.MusicLibraryBody(tv.roxy.tv.ui.phone.music.LibrarySection.Songs, manySongs, emptyList(), emptyList(), emptyList()) }
    private fun albumOf(name: String) = tabletShot(name) { tv.roxy.tv.ui.phone.music.MusicAlbumBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.AlbumDetail(tidelands, manySongs.take(17))), bottomInset = 0.dp) }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun songsOnATablet() = songsPage("tablet-songs")
    @Test @Config(qualifiers = "w800dp-h1280dp-port-hdpi") fun songsOnATabletUpright() = songsPage("tablet-songs-up")
    @Test @Config(qualifiers = "w707dp-h823dp-port-hdpi") fun songsOnAFold() = songsPage("fold-songs")
    @Test @Config(qualifiers = "w384dp-h832dp-port-xxhdpi") fun songsOnAPhone() = songsPage("phone-songs")
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun anAlbumOnATablet() = albumOf("tablet-album")
    @Test @Config(qualifiers = "w800dp-h1280dp-port-hdpi") fun anAlbumOnATabletUpright() = albumOf("tablet-album-up")
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun playlistsOnATablet() = tabletShot("tablet-playlists", Tab.MusicPlaylists) {
        val lists = listOf("Late drives", "Sunday", "2020 vibes", "A Playlist With A Name That Runs Far Past Its Card", "Rain").mapIndexed { i, n -> MusicPlaylist(id = "p$i", name = n, trackCount = 24 + i, durationMs = 5_400_000, art = listOf("cover1", "cover2", "cover3", "cover4").map { it + i }) }
        tv.roxy.tv.ui.phone.music.MusicPlaylistsBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.PlaylistsData(liked = 12, playlists = lists, played = 205)), bottomInset = 0.dp)
    }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun discoverOnATablet() = tabletShot("tablet-discover", Tab.MusicHome) { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(), getsNow, bottomInset = 0.dp, nowMs = shotNow) }

    /** Home with Discover's rows under what the library took in: a card in each state of its get. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverOnHome() = discoverShot("music-discover-home") {
        MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp, hidden = setOf("mixes", "quick", "most", "wrapped", "added", "explore", "artists", "playlists"), discover = tv.roxy.tv.ui.phone.music.DiscoverHome(discoverRows, getsNow, canGet = true))
    }

    /** The same under a cover's colour (a song plays): the marks' discs and the Get take the song's colour. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverOnHomeWhileASongPlays() = discoverShot("music-discover-home-warm", seed = warm) {
        MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp, hidden = setOf("mixes", "quick", "most", "wrapped", "added", "explore", "artists", "playlists"), discover = tv.roxy.tv.ui.phone.music.DiscoverHome(discoverRows, getsNow, canGet = true))
    }

    /** The whole of Home on a server with a music source: where Discover's rows stand among the library's. */
    @Test @Config(qualifiers = "w412dp-h2300dp-xxhdpi")
    fun discoverOnHomeWhole() = discoverShot("music-discover-home-whole") {
        MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp, discover = tv.roxy.tv.ui.phone.music.DiscoverHome(discoverRows, getsNow, canGet = true))
    }

    private fun discoverPageOf(rows: List<tv.roxy.tv.api.MusicDiscoverRow> = discoverRows, making: Boolean = false, problem: String? = null) =
        tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.DiscoverPage(source = tv.roxy.tv.api.DiscoverSource(name = "Stand-in", problem = problem, canGet = true, canSearch = true), making = making, rows = rows))

    /** The Discover page: the songs being fetched, the chips, then every row whole. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverPage() = discoverShot("music-discover-page") { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(), getsNow, bottomInset = 0.dp, nowMs = shotNow) }

    @Test @Config(qualifiers = "w412dp-h2600dp-xxhdpi")
    fun discoverPageWhole() = discoverShot("music-discover-page-whole") { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(problem = "away"), getsNow, bottomInset = 0.dp, nowMs = shotNow) }

    /** Opened from a row's arrow on Home: that row alone, the others a chip away. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverPageOnARow() = discoverShot("music-discover-page-row") { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(), tv.roxy.tv.music.Gets.Now(read = true), bottomInset = 0.dp, row = "because:t1", nowMs = shotNow) }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverPageBeingMade() = discoverShot("music-discover-page-making") { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(emptyList(), making = true), tv.roxy.tv.music.Gets.Now(read = true), bottomInset = 0.dp) }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverPageWithNothing() = discoverShot("music-discover-page-none") { tv.roxy.tv.ui.phone.music.MusicDiscoverBody(discoverPageOf(emptyList()), tv.roxy.tv.music.Gets.Now(read = true), bottomInset = 0.dp) }

    /** A suggested song's menu, over Home: every entry with its picture, the suggestion's own cover in its head. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverSongMenu() {
        val host = tv.roxy.tv.ui.phone.music.SheetHost()
        host.show(tv.roxy.tv.ui.phone.music.discoverSongMenu(fromHistory[0], null, canGet = true, acts = tv.roxy.tv.ui.phone.music.DiscoverActs(), nowMs = shotNow))
        discoverShot("music-discover-menu", host = host) {
            MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp, hidden = setOf("mixes", "quick", "most", "wrapped", "added"), discover = tv.roxy.tv.ui.phone.music.DiscoverHome(discoverRows, getsNow, canGet = true))
        }
    }

    /** The menu of one that failed: why, in whole words, and what can be done about it. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverFailedMenu() {
        val host = tv.roxy.tv.ui.phone.music.SheetHost()
        host.show(tv.roxy.tv.ui.phone.music.discoverSongMenu(fromHistory[3], getsNow.of(fromHistory[3]), canGet = true, acts = tv.roxy.tv.ui.phone.music.DiscoverActs(), nowMs = shotNow))
        discoverShot("music-discover-menu-failed", host = host) {
            MusicHomeBody(MusicHomeState.Ready(data), bottomInset = 0.dp, hidden = setOf("mixes", "quick", "most", "wrapped", "added"), discover = tv.roxy.tv.ui.phone.music.DiscoverHome(discoverRows, getsNow, canGet = true))
        }
    }

    @Test @Config(qualifiers = "w412dp-h1500dp-xxhdpi")
    fun discoverArtist() = discoverShot("music-discover-artist") {
        tv.roxy.tv.ui.phone.music.MusicDiscoverArtistBody(
            tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.DiscoverArtistPage(
                artist = tv.roxy.tv.api.DiscoverCard(kind = "artist", ref = "a-joost", key = "kr-j", title = "Joost", art = "artistj", inLibrary = true),
                songs = listOf(becauseOf[0], suggestion(21, "Europapa", "Joost").copy(track = track(72, "Europapa", "Joost").copy(art = "cover21", album = "Unity", year = 2026)), becauseOf[3], fromHistory[4]),
                singles = newAlbums.drop(1), albums = newAlbums.take(1), similar = likeArtists,
            )),
            getsNow, bottomInset = 0.dp,
        )
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverAlbum() = discoverShot("music-discover-album") {
        tv.roxy.tv.ui.phone.music.MusicDiscoverAlbumBody(
            tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.DiscoverAlbumPage(album = newAlbums[0], songs = listOf(becauseOf[0], suggestion(21, "Europapa", "Joost").copy(track = track(72, "Europapa", "Joost").copy(art = "cover21", album = "Unity", year = 2026)), becauseOf[3], fromHistory[4], suggestion(22, "Why Not???", "Joost")))),
            getsNow, bottomInset = 0.dp,
        )
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverMoreLikeASong() = discoverShot("music-discover-like") {
        tv.roxy.tv.ui.phone.music.MusicDiscoverLikeBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.DiscoverSimilar(song = fromHistory[0], items = becauseOf + fromHistory.drop(4))), getsNow, bottomInset = 0.dp)
    }

    /** A search: the library's own results, and under them what the music source has that the library lacks. */
    @Test @Config(qualifiers = "w412dp-h1300dp-xxhdpi")
    fun discoverInASearch() = discoverShot("music-discover-search", tab = Tab.MusicSearch) {
        tv.roxy.tv.ui.phone.music.MusicSearchBody(
            "joost", tv.roxy.tv.ui.phone.music.Found.Results("joost", tv.roxy.tv.api.MusicSearch(artists = listOf(artist(1, "Joost")), tracks = listOf(track(72, "Europapa", "Joost"), track(73, "Luna", "Joost")))), bottomInset = 0.dp,
            beyond = tv.roxy.tv.ui.phone.music.Beyond.Results("joost", tv.roxy.tv.api.DiscoverFound(songs = listOf(becauseOf[0], becauseOf[3]), albums = newAlbums.take(2), artists = likeArtists.take(3))), gets = getsNow,
        )
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun discoverInASearchWhileTheSourceIsAsked() = discoverShot("music-discover-search-asking", tab = Tab.MusicSearch) {
        tv.roxy.tv.ui.phone.music.MusicSearchBody("gabberland", tv.roxy.tv.ui.phone.music.Found.Results("gabberland", tv.roxy.tv.api.MusicSearch()), bottomInset = 0.dp, beyond = tv.roxy.tv.ui.phone.music.Beyond.Asking("gabberland"))
    }

    /** The TV's music page on its Discover shelf: a tile in each state, the note under each. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvDiscoverShelf() = withCovers { settle ->
        val tiles = (tv.roxy.tv.ui.tv.discoverShelf(tv.roxy.tv.music.DiscoverRows.State(tv.roxy.tv.api.DiscoverPage(rows = discoverRows)), getsNow, { false }, shotNow) as tv.roxy.tv.ui.tv.Shown.Ready).data
        compose.setContent {
            Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                tv.roxy.tv.ui.tv.TvMusicLibraryBody(
                    tv.roxy.tv.ui.tv.shelves(discover = true), tv.roxy.tv.ui.tv.DISCOVER_SHELF,
                    tv.roxy.tv.ui.tv.Shown.Ready(tiles), tv.roxy.tv.music.NowPlaying(), tv.roxy.tv.ui.tv.TvMusicHands(tv.roxy.tv.ui.phone.music.PlayerHands(), null, tv.roxy.tv.ui.phone.music.SheetHost(), null), onShelf = {}, onRetry = {},
                )
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(300)
        settle()
        shot("tv-music-discover")
    }

    /** A suggestion's menu on the TV: no pages to go to there. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvDiscoverMenu() {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background), contentAlignment = androidx.compose.ui.Alignment.Center) {
                tv.roxy.tv.ui.tv.TvMusicMenuBody(tv.roxy.tv.ui.phone.music.discoverSongMenu(fromHistory[1], getsNow.of(fromHistory[1]), canGet = true, acts = tv.roxy.tv.ui.phone.music.DiscoverActs(), pages = false, nowMs = shotNow), onPick = {})
            }
        }
        shot("tv-music-discover-menu")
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

    // ---- keeping a whole album, playlist or the liked songs on the phone (music/KeptGroups.kt, ui/phone/music/KeptGroups.kt)

    /** A store of kept songs in a folder of its own, its groups, and menus that keep them; [slow]: the song whose fetching never ends (one still on its way). */
    private class KeepWorld(slow: String? = null) {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val dir: java.io.File = java.nio.file.Files.createTempDirectory("keep-shots").toFile()
        val never = kotlinx.coroutines.CompletableDeferred<Unit>()
        // A whole copy is as long as its song (a file of that length, nothing written in it).
        val songs = tv.roxy.tv.music.KeptSongs(dir, scope, fetch = { t, to, _ -> to.writeText("x"); if (t.id == slow) never.await(); java.io.RandomAccessFile(to, "rw").use { it.setLength(t.size) } })
        val groups = tv.roxy.tv.music.KeptGroups(dir, songs, scope, read = { null }, track = { null }, profile = { "p1" }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val sheet = tv.roxy.tv.ui.phone.music.SheetHost()
        val toast = tv.roxy.tv.ui.phone.music.ToastHost()
        val menus = tv.roxy.tv.ui.phone.music.MusicMenus(tv.roxy.tv.ui.phone.music.PlayerHands(), sheet, tv.roxy.tv.ui.phone.music.NameHost(), toast, tv.roxy.tv.ui.phone.music.MusicGo(), noActions, scope, kept = songs, groups = groups)
    }

    private fun keepShot(w: KeepWorld, name: String, tab: Tab, page: @androidx.compose.runtime.Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(
                    LocalSideSwitch provides SideSwitch(Side.Music, listOf(Side.Video, Side.Music)) {}, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides warm,
                    tv.roxy.tv.ui.phone.music.LocalMenus provides w.menus, tv.roxy.tv.ui.phone.music.LocalSheet provides w.sheet, tv.roxy.tv.ui.phone.music.LocalToast provides w.toast,
                    tv.roxy.tv.ui.phone.music.LocalKeptIds provides w.songs.index.value.kept.map { it.track.id }.toSet(), tv.roxy.tv.ui.phone.music.LocalOpenKept provides {},
                    tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides { _: tv.roxy.tv.ui.phone.music.MusicPlace -> }, tv.roxy.tv.ui.phone.music.LocalMusicSearch provides {},
                ) {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.weight(1f)) { page() }
                        MusicColors { MusicBottomBar(Side.Music.tabs, tab, profileName = "Drew", avatarUrl = null, onSelect = {}) }
                    }
                    MusicColors { tv.roxy.tv.ui.phone.music.SheetLayer(w.sheet); tv.roxy.tv.ui.phone.music.ToastLayer(w.toast, bottomInset = 80.dp) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(900)
        shot(name)
    }

    private fun keepSong(i: Int, title: String, mb: Long = 9) = track(i, title, "Mara Voss").copy(disc = 1, track = i, album = "Tidelands", size = mb * 1024 * 1024)
    private val keepAlbum = listOf(keepSong(1, "Blue Hour"), keepSong(2, "Glasshouse"), keepSong(3, "Lanterns"), keepSong(4, "Northern Line"), keepSong(5, "Paper Boats"), keepSong(6, "Quiet Hours"))

    /** An album on its way to the phone: the button a ring of how many are here, the head saying so. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keepAnAlbumOnItsWay() {
        val w = KeepWorld(slow = "t3")
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum)
        keepShot(w, "music-keep-album-coming", Tab.MusicLibrary) {
            tv.roxy.tv.ui.phone.music.MusicAlbumBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.AlbumDetail(album(1, "Tidelands", "Mara Voss").copy(year = 2021, artistId = "ar1"), keepAlbum)), bottomInset = 0.dp)
        }
    }

    /** An album not kept, then kept: the button's two other states. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keepAnAlbumKept() {
        val w = KeepWorld()
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum)
        keepShot(w, "music-keep-album-kept", Tab.MusicLibrary) {
            tv.roxy.tv.ui.phone.music.MusicAlbumBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.AlbumDetail(album(1, "Tidelands", "Mara Voss").copy(year = 2021, artistId = "ar1"), keepAlbum)), bottomInset = 0.dp)
        }
    }

    /** Before a big batch: how many songs and how much room, and nothing fetched until it is answered. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keepABigPlaylistAsksFirst() {
        val w = KeepWorld()
        val many = (1..120).map { track(it, "Song $it", "Kite").copy(size = 9L * 1024 * 1024) }
        w.menus.keep!!.keep(tv.roxy.tv.ui.phone.music.GroupRef("playlist:p1", "Late drives", listOf("a", "b", "c", "d")), many)
        keepShot(w, "music-keep-ask", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicPlaylistBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.api.PlaylistDetail(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 120, art = listOf("a", "b", "c", "d")), many)), bottomInset = 0.dp)
        }
    }

    /** The Playlists tab: Keep at its head, each kept playlist marked, and the list to keep several at once. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keepSeveralPlaylists() {
        val w = KeepWorld(slow = "t12")
        val lists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 3, durationMs = 600_000, art = listOf("a", "b", "c", "d")), MusicPlaylist(id = "p2", name = "Sunday", trackCount = 3, durationMs = 540_000), MusicPlaylist(id = "p3", name = "2020 vibes", trackCount = 36, durationMs = 6_540_000, art = listOf("a", "b", "c", "d")))
        w.groups.keep("playlist:p1", "Late drives", emptyList(), keepAlbum.take(3))
        w.groups.keep("playlist:p2", "Sunday", emptyList(), listOf(track(11, "Eleven", "Kite").copy(size = 1000), track(12, "Twelve", "Kite").copy(size = 1000), track(13, "Thirteen", "Kite").copy(size = 1000)))
        w.menus.keep!!.choosePlaylists(lists) { emptyList() }
        keepShot(w, "music-keep-playlists", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicPlaylistsBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.PlaylistsData(liked = 12, playlists = lists, played = 205)), bottomInset = 0.dp, readList = { emptyList() })
        }
    }

    /** The same tab with nothing asked: the Keep pill beside Add, the marks at the rows' ends. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keepPlaylistsTab() {
        val w = KeepWorld(slow = "t12")
        val lists = listOf(MusicPlaylist(id = "p1", name = "Late drives", trackCount = 3, durationMs = 600_000, art = listOf("a", "b", "c", "d")), MusicPlaylist(id = "p2", name = "Sunday", trackCount = 3, durationMs = 540_000), MusicPlaylist(id = "p3", name = "2020 vibes", trackCount = 36, durationMs = 6_540_000, art = listOf("a", "b", "c", "d")))
        w.groups.keep("playlist:p1", "Late drives", emptyList(), keepAlbum.take(3))
        w.groups.keep("playlist:p2", "Sunday", emptyList(), listOf(track(11, "Eleven", "Kite").copy(size = 1000), track(12, "Twelve", "Kite").copy(size = 1000), track(13, "Thirteen", "Kite").copy(size = 1000)))
        keepShot(w, "music-keep-playlists-tab", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicPlaylistsBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.PlaylistsData(liked = 12, playlists = lists, played = 205)), bottomInset = 0.dp, readList = { emptyList() })
        }
    }

    /** "On this phone": each group kept whole with how far it is and how big, and a way to let it go; then the songs. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keptGroupsOnThePhone() {
        val w = KeepWorld(slow = "t12")
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum)
        w.groups.keep("playlist:p2", "Sunday", listOf("a", "b", "c", "d"), listOf(track(11, "Eleven", "Kite").copy(size = 4L * 1024 * 1024), track(12, "Twelve", "Kite").copy(size = 6L * 1024 * 1024), track(13, "Thirteen", "Kite").copy(size = 5L * 1024 * 1024)))
        w.groups.keep("liked:p1", "Liked songs", emptyList(), listOf(keepAlbum[0], keepAlbum[3]))
        keepShot(w, "music-kept-groups", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicKeptBody(w.songs.index.value, bottomInset = 0.dp, groups = w.groups.list())
        }
    }

    // ---- the music side with the server away (offline audit 2026-12-20, OM-1, OM-2, OM-6, OM-11, OA-3)

    /** A world with a kept playlist and album, some songs kept on their own, for the pages made of what is kept. */
    private fun awayWorld(slow: String? = null): KeepWorld {
        val w = KeepWorld(slow = slow)
        w.groups.keep("playlist:p1", "Flight", listOf("a", "b", "c", "d"), listOf(keepAlbum[0], keepAlbum[2], track(21, "Night Swim", "Kite").copy(size = 7L * 1024 * 1024, album = "Night Shift", albumId = "al2", artistId = "ar2"), track(22, "Europapa", "Joost").copy(size = 6L * 1024 * 1024, album = "Unity", albumId = "al3", artistId = "ar3")))
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum.map { it.copy(albumId = "al1", artistId = "ar1") })
        w.songs.keep(listOf(track(23, "Low Tide", "Mara Voss").copy(size = 5L * 1024 * 1024, playCount = 12, artistId = "ar1"), track(24, "Lanterns", "Kite").copy(size = 5L * 1024 * 1024, playCount = 4, artistId = "ar2")))
        return w
    }

    private fun library(w: KeepWorld) = tv.roxy.tv.music.KeptLibrary(w.songs.index.value, w.groups.list(), "p1")

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayHome() {
        val w = awayWorld()
        keepShot(w, "music-away-home", Tab.MusicHome) { MusicHomeBody(MusicHomeState.Failed("Can't reach Roxy"), bottomInset = 0.dp, onPhone = library(w)) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayLibraryAlbums() {
        val w = awayWorld()
        val lib = library(w)
        keepShot(w, "music-away-library", Tab.MusicLibrary) { tv.roxy.tv.ui.phone.music.MusicLibraryBody(tv.roxy.tv.ui.phone.music.LibrarySection.Albums, lib.songs(), lib.albums(), lib.artists(), lib.genres, onPhone = true) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayLibrarySongs() {
        val w = awayWorld()
        val lib = library(w)
        keepShot(w, "music-away-library-songs", Tab.MusicLibrary) { tv.roxy.tv.ui.phone.music.MusicLibraryBody(tv.roxy.tv.ui.phone.music.LibrarySection.Songs, lib.songs(), lib.albums(), lib.artists(), lib.genres, onPhone = true) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awaySearch() {
        val w = awayWorld()
        val lib = library(w)
        keepShot(w, "music-away-search", Tab.MusicSearch) { tv.roxy.tv.ui.phone.music.MusicSearchBody("mara", tv.roxy.tv.ui.phone.music.Found.Results("mara", lib.search("mara"), onPhone = true), bottomInset = 0.dp) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayPlaylist() {
        val w = awayWorld()
        keepShot(w, "music-away-playlist", Tab.MusicPlaylists) { tv.roxy.tv.ui.phone.music.MusicPlaylistBody(tv.roxy.tv.ui.phone.music.Read.Ready(library(w).playlist("p1")!!), bottomInset = 0.dp, onPhone = true) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayPlaylistsTab() {
        val w = awayWorld()
        val lib = library(w)
        keepShot(w, "music-away-playlists-tab", Tab.MusicPlaylists) { tv.roxy.tv.ui.phone.music.MusicPlaylistsBody(tv.roxy.tv.ui.phone.music.Read.Ready(tv.roxy.tv.ui.phone.music.PlaylistsData(liked = lib.liked().size, playlists = lib.playlists)), bottomInset = 0.dp, readList = { emptyList() }, onPhone = true) }
    }

    /** The music's own page for the server away, with no network (nothing kept stands in for the page asked for). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun awayPage() {
        val w = awayWorld()
        keepShot(w, "music-away-page", Tab.MusicLibrary) {
            tv.roxy.tv.ui.phone.music.MusicPage { tv.roxy.tv.ui.phone.music.MusicAwayBody(tv.roxy.tv.data.Link.Airplane, kept = 10, onRetry = false to {}, open = {}) }
        }
    }

    /** "On this phone" while a batch comes: the batch as a whole, Pause and Cancel (OM-6). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keptBatch() {
        val w = KeepWorld(slow = "t3")
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum)
        keepShot(w, "music-kept-batch", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicKeptBody(w.songs.index.value, bottomInset = 0.dp, groups = w.groups.list(), batch = w.songs.batch.value)
        }
    }

    /** The same, paused by hand. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keptBatchPaused() {
        val w = KeepWorld(slow = "t3")
        w.groups.keep("album:al1", "Tidelands", emptyList(), keepAlbum)
        w.songs.pause()
        keepShot(w, "music-kept-batch-paused", Tab.MusicPlaylists) {
            tv.roxy.tv.ui.phone.music.MusicKeptBody(w.songs.index.value, bottomInset = 0.dp, groups = w.groups.list(), batch = w.songs.batch.value, paused = true)
        }
    }

    /** A song kept with a playlist: its menu says why it is on the phone, and offers to keep it on its own (OM-11). */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keptSongsMenuSaysWhy() {
        val w = awayWorld()
        w.sheet.show(w.menus.song(keepAlbum[2]))
        keepShot(w, "music-kept-why", Tab.MusicPlaylists) { tv.roxy.tv.ui.phone.music.MusicKeptBody(w.songs.index.value, bottomInset = 0.dp, groups = w.groups.list()) }
    }
}
