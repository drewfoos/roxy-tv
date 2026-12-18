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
