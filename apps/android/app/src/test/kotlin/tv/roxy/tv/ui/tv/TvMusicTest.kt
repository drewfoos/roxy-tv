package tv.roxy.tv.ui.tv

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicEntry
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.music.QueueEntry
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.music.NameAsk
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.SHEET_ARMS_AFTER_MS
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.ToastHost

/**
 * Music on the TV (ui/tv/TvMusic.kt, and its entry on the rail): what the rail lists, what
 * a shelf holds, what OK on a tile, a row and a button does. The player, the queue, the
 * hearts and the menus' entries are the phone's and have their own tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi")
class TvMusicTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() { scope.cancel(); FocusMemory.muteUntil = 0L }

    private fun song(id: String, ms: Long = 180_000, album: String? = "al1", lyrics: String? = null) =
        MusicTrack(id = id, title = "Song $id", artist = "Kite", artistId = "ar1", albumId = album, album = album?.let { "Tidelands" }, durationMs = ms, lyrics = lyrics)
    private val a = song("a")
    private val b = song("b")
    private val c = song("c")
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artist = "Kite", year = 2019, favorite = true)
    private val artist = MusicArtist(id = "ar1", name = "Kite", trackCount = 3)
    private val list = MusicPlaylist(id = "pl1", name = "Late drives", trackCount = 2)

    private val did = ArrayList<String>()
    /** Where the song stands, as the player would say. */
    private var at = 65_000L
    private val opened = ArrayList<Route>()
    private fun ids(l: List<MusicTrack>) = l.joinToString("") { it.id }
    private val player = PlayerHands(
        toggle = { did += "toggle" }, next = { did += "next" }, previous = { did += "previous" }, seekTo = { did += "seek $it" }, position = { at }, duration = { 180_000 },
        play = { l, i, from -> did += "play ${ids(l)} from $i" + (from?.let { " of ${it.kind} ${it.id}" } ?: "") },
        shuffle = { l, from -> did += "shuffle ${ids(l)}" + (from?.let { " of ${it.kind} ${it.id}" } ?: "") },
        jump = { did += "jump $it" }, setShuffle = { did += "shuffle is $it" }, cycleRepeat = { did += "repeat" },
    )
    private val sheet = SheetHost()
    private val menus by lazy { tv.roxy.tv.ui.phone.music.MusicMenus(player, sheet, tv.roxy.tv.ui.phone.music.NameHost(), ToastHost(), tv.roxy.tv.ui.phone.music.MusicGo(), NoActions, scope) }
    private fun hands(hearts: Hearts? = null, reads: MusicBrowse? = null) = TvMusicHands(player, menus, sheet, hearts, open = { opened += it }, reads = reads, radio = { of -> radios += of.kind + " " + of.id; listOf(c) })
    private val radios = ArrayList<String>()

    private object NoActions : tv.roxy.tv.api.MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = emptyList()
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id)
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: tv.roxy.tv.api.RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }

    /** A library of three songs, one album, one artist and one playlist; it writes down what it was asked. */
    private inner class Library : MusicBrowse {
        val asked = ArrayList<String>()
        override suspend fun home() = MusicHome(recentlyPlayed = listOf(b, a, b), mostPlayed = listOf(c), recentlyAdded = listOf(MusicEntry(album = album), MusicEntry(track = c)))
        override suspend fun playlists() = listOf(list)
        override suspend fun playlist(id: String) = PlaylistDetail(list.copy(id = id), listOf(a, c))
        override suspend fun allAlbums(q: AlbumsQuery) = listOf(album).also { asked += "albums by ${q.sort}" }
        override suspend fun album(id: String) = AlbumDetail(album.copy(id = id), listOf(a, b, c))
        override suspend fun allArtists(q: ArtistsQuery) = listOf(artist).also { asked += "artists by ${q.sort}" }
        override suspend fun artist(id: String) = ArtistDetail(artist.copy(id = id), listOf(c, a))
        override suspend fun allTracks(q: TracksQuery) = listOf(a, b, c).also { asked += "songs by ${q.sort}" + (q.genre?.let { " of $it" } ?: "") + (if (q.favorite) " liked" else "") }
        override suspend fun search(words: String) = MusicSearch(artists = listOf(artist), albums = listOf(album), tracks = listOf(b))
    }

    // ---- the rail: music is one section of it

    @Test fun theRailHasMusicOnlyOnAServerThatHasAny() {
        assertEquals(listOf(RailPage.Search, RailPage.Home, RailPage.Watchlist, RailPage.Discover, RailPage.Browse, RailPage.Settings), railPages(music = false))
        assertEquals("one entry among the others, not a rail of its own", listOf(RailPage.Search, RailPage.Home, RailPage.Watchlist, RailPage.Discover, RailPage.Browse, RailPage.Music, RailPage.Settings), railPages(music = true))
    }

    @Test fun theRailWithMusicOnItStillFitsTheScreenAndItsEntryOpensTheMusic() {
        val chosen = ArrayList<RailPage>()
        val music = mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // The TV's screen: 960 x 540 dp.
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.requiredSize(960.dp, 540.dp)) {
                TvShell(current = RailPage.Home, onSelect = { chosen += it }, onSwitchProfile = {}, music = music.value) {}
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasTestTag("rail-Music")).assertCountEquals(0) // a server without music: the rail as it always was
        val before = compose.onNodeWithTag("rail-Settings").getUnclippedBoundsInRoot()
        val search = compose.onNodeWithTag("rail-Search").getUnclippedBoundsInRoot()
        assertEquals("with room to spare the gaps are the 39 dp they always were", 30f + 72f + 39f, search.top.value, 0.6f)
        music.value = true
        drawn()
        val top = compose.onRoot().getUnclippedBoundsInRoot().top
        val settings = compose.onNodeWithTag("rail-Settings").getUnclippedBoundsInRoot()
        assertEquals("the last row is whole", 52f, (settings.bottom - settings.top).value, 0.6f)
        assertTrue("and on the screen: its foot at " + (settings.bottom - top), (settings.bottom - top).value <= 540.5f)
        assertTrue(settings.top > before.top)
        compose.onNodeWithTag("rail-Music").performClick()
        assertEquals(listOf(RailPage.Music), chosen)
    }

    @Test fun aVideoThatStartsHoldsTheMusicFirst() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val order = ArrayList<String>()
        val intent = android.content.Intent("tv.roxy.test.VIDEO").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        tv.roxy.tv.ui.startVideo(context, intent, holdMusic = { order += if (org.robolectric.Shadows.shadowOf(context).peekNextStartedActivity() == null) "held before the video opened" else "held late" })
        assertEquals(listOf("held before the video opened"), order)
        assertEquals("tv.roxy.test.VIDEO", org.robolectric.Shadows.shadowOf(context).nextStartedActivity?.action)
    }

    // ---- shelves and tiles

    @Test fun theListIsSevenWaysAndTheGenresAreOneOfThem() = runBlocking {
        assertEquals(listOf("search", "home", "songs", "albums", "artists", "playlists", "genres"), shelves().map { it.key })
        val genres = suspend { listOf(MusicGenre("Ambient", trackCount = 3), MusicGenre("Rock", trackCount = 40), MusicGenre("Jazz", trackCount = 3)) }
        val tiles = readShelf("genres", Library(), genres = genres)
        assertEquals("the fullest first", listOf("Rock", "Ambient", "Jazz"), tiles.map { it.title })
        assertEquals(listOf(Route.MusicGenre("Rock"), "40 songs"), tiles[0].let { listOf(it.open, it.line) })
    }

    @Test fun aListIsReadInTheOrderChosenAndTheOrderChosenAgainTurnsItAround() = runBlocking {
        val lib = Library()
        assertEquals("sorted as the phone's lists are", listOf(true, true, true, false, false), listOf("songs", "albums", "artists", "playlists", "genres").map { sortsOf(it).isNotEmpty() })
        val set = ArrayList<tv.roxy.tv.ui.phone.music.Order>()
        val sorts = sortsOf("songs")
        val sheet = sortSheet(sorts, firstOrder("songs")) { set += it }
        assertEquals(sorts.map { it.label }, sheet.entries.map { it.label })
        sheet.entries[1].onSelect()
        sheet.entries[0].onSelect()
        assertEquals(listOf(sorts[1].id, sorts[0].id), set.map { it.sort })
        assertEquals("the one it has: turned around", !firstOrder("songs").down, set[1].down)
        readShelf("songs", lib, set[0])
        assertEquals(listOf("songs by " + sorts[1].id), lib.asked)
        assertTrue("each order is a list of its own among the kept ones", ShelfCache.keyOf("songs", set[0]) != ShelfCache.keyOf("songs", set[1]))
    }

    @Test fun aShelfHoldsSongsOrThingsThatOpenAPage() = runBlocking {
        val lib = Library()
        assertEquals(listOf("song:a", "song:b", "song:c"), readShelf("songs", lib).map { it.key })
        assertEquals(Route.MusicAlbum("al1"), readShelf("albums", lib).single().open)
        assertEquals(Route.MusicArtist("ar1"), readShelf("artists", lib).single().open)
        assertEquals("3 songs", readShelf("artists", lib).single().line)
        val lists = readShelf("playlists", lib)
        assertEquals("the liked songs are a playlist among the playlists", listOf(Route.MusicLiked, Route.MusicPlaylist("pl1")), lists.map { it.open })
        assertEquals(listOf("songs by title", "albums by artist", "artists by name", "artists by name"), lib.asked)
        assertEquals(emptyList<MusicTile>(), readShelf("nothing", lib))
    }

    @Test fun okOnASongPlaysTheShelfsSongsFromThereAndOnAnythingElseOpensItsPage() {
        val tiles = listOf(albumTile(album), songTile(a), artistTile(artist), songTile(b), songTile(c))
        pressTile(tiles, tiles[3], NowPlaying(), hands())
        assertEquals("the songs among the tiles are the queue, in their order", listOf("play abc from 1"), did)
        pressTile(tiles, tiles[0], NowPlaying(), hands())
        pressTile(tiles, tiles[2], NowPlaying(), hands())
        assertEquals(listOf<Route>(Route.MusicAlbum("al1"), Route.MusicArtist("ar1")), opened)
        assertEquals(1, did.size)
        // The song that plays: OK holds it, and does not start it over.
        pressTile(tiles, tiles[1], NowPlaying(track = a, playing = true, index = 0, count = 3), hands())
        // (OK on the song that plays begins it again in this shelf's songs, as OK on any song does.)
        assertEquals(listOf("play abc from 1", "play abc from 0"), did)
    }

    @Test fun holdingOkOnASongBringsItsMenu() {
        holdTile(albumTile(album), hands())
        assertNull("nothing to read its songs with: no menu", sheet.ask)
        holdTile(songTile(b), hands())
        assertEquals("Song b", sheet.ask?.title)
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist…", "Start radio", "Go to artist", "Go to album"), sheet.ask?.entries?.map { it.label })
    }

    @Test fun holdingOkOnAnAlbumBringsItsMenuAndItsSongsAreReadOnlyWhenOneIsChosen() {
        val lib = Library()
        val h = hands(reads = lib)
        assertTrue(holds(albumTile(album), h) && holds(artistTile(artist), h) && holds(playlistTile(list), h) && !holds(albumTile(album), hands()))
        holdTile(albumTile(album), h)
        assertEquals("Tidelands", sheet.ask?.title)
        assertEquals("the pair at the top, then the rest", listOf("Play next", "Add to queue"), tv.roxy.tv.ui.phone.music.sheetParts(sheet.ask!!.entries).second.map { it.label })
        assertEquals(emptyList<String>(), did)
        sheet.ask!!.entries.first { it.label == "Play" }.onSelect()
        assertEquals("played from the album, as its own page would", listOf("play abc from 0 of album al1"), did)
    }

    @Test fun aMixPlaysAndHeldHasItsMenu() {
        val mix = MusicTile("mix:ar1", "Kite", "Mix", radio = tv.roxy.tv.api.RadioOf("artist", "ar1"))
        val h = hands(reads = Library())
        holdTile(mix, h)
        assertEquals("Kite", sheet.ask?.title)
        sheet.ask!!.entries.first { it.label == "Go to artist" }.onSelect()
        assertEquals(listOf<Route>(Route.MusicArtist("ar1")), opened)
        assertEquals("the radio is asked for only when its songs are wanted", emptyList<String>(), radios)
        sheet.ask!!.entries.first { it.label == "Play" }.onSelect()
        assertEquals(listOf("artist ar1"), radios)
        assertEquals(listOf("play c from 0"), did)
    }

    @Test fun whatWasFoundIsSongsThenAlbumsThenArtistsEachUnderItsHead() = runBlocking {
        val found = foundTiles(Library().search("ki"))
        assertEquals(listOf("song:b", "album:al1", "artist:ar1"), found.map { it.key })
        assertEquals(listOf("Kite", "Kite", "3 songs"), found.map { it.line })
        val parts = foundParts(found)
        assertEquals(listOf("Songs" to TileForm.Row, "Albums" to TileForm.Cover, "Artists" to TileForm.Round), parts.map { it.head to it.form })
        assertEquals("a kind of which nothing was found has no head", listOf("Songs", "Artists"), foundParts(found.filter { it.open !is Route.MusicAlbum }).map { it.head })
    }

    @Test fun theCellsOfAGridBeginEachPartOnALineOfItsOwn() {
        fun songs(n: Int) = (1..n).map { songTile(song("s$it")) }
        val cells = cellsOf(listOf(TilePart("Songs", null, TileForm.Row, songs(3)), TilePart("Albums", null, TileForm.Cover, listOf(albumTile(album)))))
        assertEquals(listOf("#Songs", "song:s1", "song:s2", "song:s3", "#Albums", "album:al1"), cells.map { it.key })
        assertEquals(listOf(true, false, true), cells.subList(1, 4).map { it.first })
        assertEquals("Up from the first line of all is the way out", listOf(true, true, false, false), listOf(cells[1], cells[2], cells[3], cells[5]).map { it.top })
        assertEquals(listOf(SLOTS, SLOTS / 2, SLOTS / 2), cells.take(3).map { it.span })
    }

    @Test fun aPageOfSongsSaysWhatItIsAndWhereItsQueueComesFrom() = runBlocking {
        val lib = Library()
        val al = readSongs(Route.MusicAlbum("al1"), lib)!!
        assertEquals("Tidelands", al.title)
        assertEquals("Kite  ·  2019  ·  3 songs  ·  9:00", al.line)
        assertEquals(PlayedFrom.album("al1"), al.from)
        assertEquals(listOf("album", "al1", true), al.heart?.let { listOf(it.kind, it.id, it.loaded) })
        val ar = readSongs(Route.MusicArtist("ar1"), lib)!!
        assertEquals(listOf("Kite", "ca", true, PlayedFrom.artist("ar1")), listOf(ar.title, ids(ar.tracks), ar.round, ar.from))
        val pl = readSongs(Route.MusicPlaylist("pl1"), lib)!!
        assertEquals(listOf("Late drives", "2 songs  ·  6:00", PlayedFrom.playlist("pl1"), null), listOf(pl.title, pl.line, pl.from, pl.heart))
        assertEquals("Liked Songs", readSongs(Route.MusicLiked, lib)!!.title)
        assertEquals("Rock", readSongs(Route.MusicGenre("Rock"), lib)!!.title)
        assertEquals(listOf("songs by favorited liked", "songs by artist of Rock"), lib.asked)
        assertNull(readSongs(Route.Home, lib))
    }

    @Test fun comingBackToAPageFindsItAsItWasLeft() {
        // The grid of a shelf: at its top for another shelf, where it was for the same one.
        assertEquals(true, startsAtTop(before = "songs", now = "albums"))
        assertEquals(false, startsAtTop(before = "songs", now = "songs"))
        // A shelf kept from a moment ago shows at once; one not read yet waits for the remote to rest on it.
        assertEquals(false, shelfReadWaits(kept = true))
        assertEquals(true, shelfReadWaits(kept = false))
        // A page on screen does not give way to a read that failed (the server went away behind it).
        val page = Shown.Ready(TvSongs("Tidelands", "Kite", listOf(a)))
        assertEquals(page, afterRead<TvSongs>(page, Shown.Failed("Can't reach Roxy.")))
        assertEquals(Shown.Failed("Can't reach Roxy."), afterRead<TvSongs>(Shown.Reading, Shown.Failed("Can't reach Roxy.")))
        val newer = Shown.Ready(TvSongs("Tidelands", "Kite", listOf(a, b)))
        assertEquals(newer, afterRead<TvSongs>(page, newer))
    }

    @Test fun thePagesReadLastAreKeptForOneProfileOfOneServer() {
        ShelfCache.of("http://roxy\np-1")
        for (i in 1..14) ShelfCache.keep(Route.MusicAlbum("al$i"), TvSongs("Album $i", "", emptyList()))
        assertEquals(ShelfCache.PAGES_KEPT, ShelfCache.pages.size)
        assertNull("the oldest went", ShelfCache.pages[Route.MusicAlbum("al2")])
        ShelfCache.keep(Route.MusicAlbum("al3"), TvSongs("Album 3 again", "", emptyList()))
        ShelfCache.keep(Route.MusicAlbum("al15"), TvSongs("Album 15", "", emptyList()))
        assertEquals("one read again is the newest, and stays", "Album 3 again", ShelfCache.pages[Route.MusicAlbum("al3")]?.title)
        assertNull(ShelfCache.pages[Route.MusicAlbum("al4")])
        ShelfCache.of("http://roxy\np-1")
        assertEquals(ShelfCache.PAGES_KEPT, ShelfCache.pages.size)
        ShelfCache.of("http://roxy\np-2") // another profile: nothing of the first one's
        assertEquals(0, ShelfCache.pages.size)
    }

    @Test fun aTenSecondStepStaysInsideTheSong() {
        assertEquals(75_000L, steppedTo(65_000, 180_000, forward = true))
        assertEquals(55_000L, steppedTo(65_000, 180_000, forward = false))
        assertEquals(0L, steppedTo(4_000, 180_000, forward = false))
        assertEquals(180_000L, steppedTo(175_000, 180_000, forward = true))
        assertEquals("a length not known yet does not hold a step back", 185_000L, steppedTo(175_000, 0, forward = true))
    }

    // ---- the pages

    private fun drawn() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(300)
    }

    @Test fun theLibraryShowsAShelfsTilesAndMarksTheSongThatPlays() {
        val picked = ArrayList<String>()
        val state = mutableStateOf<Shown<List<MusicTile>>>(Shown.Reading)
        val now = mutableStateOf(NowPlaying())
        val shelf = mutableStateOf("songs")
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicLibraryBody(shelves(), shelf.value, state.value, now.value, hands(), onShelf = { picked += it }, onRetry = {}) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("music-reading").assertExists()
        compose.onNodeWithText("Albums").performClick()
        assertEquals(listOf("albums"), picked)
        state.value = Shown.Ready(listOf(songTile(a), songTile(b)))
        drawn()
        compose.onAllNodes(hasTestTag("music-tile")).assertCountEquals(2)
        compose.onAllNodes(hasTestTag("tile-plays"), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Song b").performClick()
        assertEquals(listOf("play ab from 1"), did)
        now.value = NowPlaying(track = b, playing = true, index = 1, count = 2)
        drawn()
        compose.onAllNodes(hasTestTag("tile-plays"), useUnmergedTree = true).assertCountEquals(1)
        shelf.value = "albums"
        state.value = Shown.Ready(listOf(albumTile(album)))
        drawn()
        compose.onNodeWithText("Tidelands").performClick()
        assertEquals(listOf<Route>(Route.MusicAlbum("al1")), opened)
        state.value = Shown.Ready(emptyList())
        drawn()
        compose.onNodeWithText("Nothing here yet.").assertExists()
        assertEquals("No playlists yet.", emptyShelfSays("playlists"))
    }

    @Test fun theMusicPageHasItsSearchAndItsWayToWhatPlays() {
        val now = mutableStateOf(NowPlaying())
        val found = mutableStateOf<Shown<List<MusicTile>>?>(null)
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicLibraryBody(shelves(), SEARCH_SHELF, Shown.Reading, now.value, hands(), onShelf = {}, onRetry = {}, words = "ki", found = found.value) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Type a song's, an album's or an artist's name.").assertExists()
        compose.onAllNodes(hasTestTag("music-reading")).assertCountEquals(0) // the search is no shelf that is read
        compose.onAllNodes(hasTestTag("music-playing-row")).assertCountEquals(0) // nothing in the player: no way to it
        found.value = Shown.Ready(listOf(songTile(b), albumTile(album), songTile(c)))
        drawn()
        compose.onNodeWithText("Song c").performClick()
        assertEquals("the songs found are the queue", listOf("play bc from 1"), did)
        found.value = Shown.Ready(emptyList())
        drawn()
        compose.onNodeWithText("Nothing in your library for “ki”.").assertExists()
        // A song in the player: the way to it is the list's first row.
        now.value = NowPlaying(track = a, playing = true, index = 0, count = 1)
        drawn()
        compose.onNodeWithTag("music-playing-row").performClick()
        assertEquals(listOf<Route>(Route.MusicPlaying), opened)
    }

    @Test fun anotherShelfStartsAtItsTop() {
        val songs = (1..60).map { songTile(song("s$it")) }
        val albums = (1..60).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it")) }
        val selected = mutableStateOf("songs")
        compose.setContent { TvMusicLibraryBody(shelves(), selected.value, Shown.Ready(if (selected.value == "songs") songs else albums), NowPlaying(), hands(), onShelf = {}, onRetry = {}) }
        compose.onNodeWithTag("music-tiles").performScrollToIndex(48)
        compose.onAllNodes(hasText("Song s1")).assertCountEquals(0)
        selected.value = "albums"
        compose.waitForIdle()
        compose.onNodeWithText("Album 1").assertExists()
    }

    // tv-jank.md: changing the shelf composed the whole new grid in one frame (50-111 ms on the TV, 4-8 ms a tile).
    @Test fun anotherShelfComesInAFewTilesAFrame() {
        // (Two shelves of the same tiles: the songs' are rows, more of them on a screen.)
        val songs = (1..60).map { albumTile(MusicAlbum(id = "s$it", title = "Song s$it")) }
        val albums = (1..60).map { albumTile(MusicAlbum(id = "al$it", title = "Album $it")) }
        val selected = mutableStateOf("playlists")
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicLibraryBody(shelves(), selected.value, Shown.Ready(if (selected.value == "playlists") songs else albums), NowPlaying(), hands(), onShelf = {}, onRetry = {}) }
        compose.mainClock.advanceTimeBy(1_000)
        val full = compose.onAllNodes(hasTestTag("music-tile")).fetchSemanticsNodes().size
        assertTrue("the screen holds rows of tiles ($full)", full >= 8)
        selected.value = "albums"
        Snapshot.sendApplyNotifications()
        // The frame the shelf changes in, and the one after (the grid follows its tiles a frame behind).
        compose.mainClock.advanceTimeBy(16)
        compose.mainClock.advanceTimeBy(16)
        val first = compose.onAllNodes(hasTestTag("music-tile")).fetchSemanticsNodes().size
        assertTrue("a new shelf's first frame composes $first tiles, at most $TILES_A_FRAME", first <= TILES_A_FRAME)
        compose.onAllNodes(hasText("Song s1")).assertCountEquals(0)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("then the screen is full again", full, compose.onAllNodes(hasTestTag("music-tile")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Album 1").assertExists()
        // A grid that only changes (a tile goes) is drawn whole at once.
        assertEquals(false, anotherGrid(albums, albums.drop(1), 4))
        assertEquals(true, anotherGrid(songs, albums, 4))
    }

    @Test fun aPageOfSongsPlaysShufflesAndHoldsWhatPlaysFromIt() {
        val saved = ArrayList<String>()
        val hearts = Hearts(scope) { kind, id, on -> saved += "$kind $id $on" }
        val songs = TvSongs("Tidelands", "Kite", listOf(a, b, c), from = PlayedFrom.album("al1"), heart = HeartOf("album", "al1", loaded = false))
        val now = mutableStateOf(NowPlaying())
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicSongsBody(songs, now.value, hands(hearts)) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNode(hasTestTag("songs-play") and hasText("Play")).assertExists()
        compose.onNodeWithTag("songs-play").performClick()
        compose.onNodeWithTag("songs-shuffle").performClick()
        compose.onNodeWithText("Song c").performClick()
        assertEquals(listOf("play abc from 0 of album al1", "shuffle abc of album al1", "play abc from 2 of album al1"), did)
        // It plays from here: the page's Play is a Pause, and OK on the row that plays holds it.
        did.clear()
        now.value = NowPlaying(track = c, playing = true, index = 2, count = 3, from = PlayedFrom.album("al1"))
        drawn()
        compose.onAllNodes(hasTestTag("row-plays"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("songs-play") and hasText("Pause")).assertExists()
        compose.onNodeWithTag("songs-play").performClick()
        compose.onNodeWithText("Song c").performClick()
        compose.onNodeWithText("Song a").performClick()
        assertEquals(listOf("toggle", "play abc from 2 of album al1", "play abc from 0 of album al1"), did)
        // The same song, but of another queue (a playlist's): this page did not start it.
        now.value = NowPlaying(track = c, playing = true, index = 0, count = 1, from = PlayedFrom.playlist("pl1"))
        drawn()
        compose.onNode(hasTestTag("songs-play") and hasText("Play")).assertExists()
        compose.onNode(hasTestTag("songs-heart") and hasContentDescription("Like")).assertExists()
        compose.onNodeWithTag("songs-heart").performClick()
        drawn()
        assertEquals(listOf("album al1 true"), saved)
        compose.onNode(hasTestTag("songs-heart") and hasContentDescription("Liked")).assertExists()
    }

    @Test fun whatPlaysHasItsButtonsItsQueueAndItsLyrics() {
        val sung = song("a", lyrics = "synced")
        val queue = PlayQueue(entries = listOf(QueueEntry(1, sung), QueueEntry(2, b), QueueEntry(3, c)), index = 0)
        val now = mutableStateOf(NowPlaying(track = sung, playing = true, index = 0, count = 3))
        val side = mutableStateOf(PlayerSide.None)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            TvNowPlaying(now.value, queue, note = "Can't reach Roxy. Waiting.", hands = hands(), side = side.value, onSide = { side.value = it }, lyrics = { Lyrics(source = "file", synced = true, lines = listOf(LyricLine(0, "first line"), LyricLine(60_000, "the line being sung"), LyricLine(120_000, "a later line"))) })
        }
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithText("Can't reach Roxy. Waiting.").assertExists()
        compose.onNode(hasTestTag("now-position") and hasText("1:05")).assertExists()
        at = 70_000
        compose.mainClock.advanceTimeBy(600)
        drawn()
        compose.onNode(hasTestTag("now-position") and hasText("1:10")).assertExists() // it follows the song
        at = 65_000
        for (says in listOf("Next", "Previous", "Pause", "Shuffle")) compose.onNode(hasContentDescription(says)).performClick()
        assertEquals(listOf("next", "previous", "toggle", "shuffle is true"), did)
        did.clear()
        // The queue stands beside the player when it is asked for: OK on another song goes to it; OK on the one that plays goes back to the player's buttons, on
        // Play/Pause, and does not pause it (Drew 2026-12-16).
        compose.onAllNodes(hasTestTag("now-queue")).assertCountEquals(0)
        compose.onNode(hasContentDescription("Queue")).performClick()
        drawn()
        compose.onNodeWithText("Song c").performClick()
        compose.onAllNodes(hasText("Song a")).onLast().performClick() // (the first is the page's own title)
        drawn()
        assertEquals(listOf("jump 2"), did)
        compose.onNode(hasContentDescription("Pause")).assertIsFocused()
        compose.onNode(hasContentDescription("Lyrics")).performClick()
        drawn()
        compose.onNodeWithTag("now-lyrics").assertExists()
        compose.onNodeWithText("the line being sung").assertExists()
        compose.onAllNodes(hasTestTag("now-queue")).assertCountEquals(0)
        compose.onNode(hasContentDescription("Queue")).performClick()
        drawn()
        compose.onNodeWithTag("now-queue").assertExists()
        // Held: the button offers Play.
        now.value = NowPlaying(track = sung, playing = false, index = 0, count = 3)
        drawn()
        compose.onNode(hasContentDescription("Play")).assertExists()
    }

    // Found in the audit of the queue: a row's menu and a row's press on the TV went by the queue as it was when the row
    // was drawn. With the queue changed under an open menu (a song taken out, another queue), "Remove" took out another.
    @Test fun aQueueRowActsOnTheQueueAsItIsWhenItIsChosen() {
        // (A row's menu opens on OK held down, which a test cannot press: what its entries do is queueEntries, tested on
        // the phone; here, that the TV hands them the queue as it is, and presses go by the entry.)
        val page = java.io.File("src/main/kotlin/tv/roxy/tv/ui/tv/TvMusicPlaying.kt").readText()
        val at = page.indexOf("fun QueueSide(")
        val body = page.substring(at, page.indexOf("\n}\n", at))
        assertTrue("val latestQueue by rememberUpdatedState(queue)" in body)
        assertTrue("queueEntries(e.key, { latestQueue }, hands.player)" in body)
        assertTrue("{ queue }" !in body)
        assertTrue("q.entries.indexOfFirst { it.key == e.key }" in body && "hands.player.jump(i)" !in body)
    }

    @Test fun withNothingInThePlayerThePageSaysSo() {
        compose.mainClock.autoAdvance = false
        compose.setContent { TvNowPlaying(NowPlaying(), PlayQueue(), note = null, hands = hands(), lyrics = { Lyrics() }) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Nothing is playing.").assertExists()
    }

    // ---- menus, a name, a word in passing

    @Test fun aMenuTakesItsEntriesAndASecondPressOnlyAfterAMoment() {
        var clock = 1_000L
        val picked = ArrayList<String>()
        val ask = SheetAsk("Late drives", "2 songs", listOf(SheetEntry("Play next") {}, SheetEntry("Delete it for good", danger = true, second = true) {}))
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicMenuBody(ask, onPick = { picked += it.label }, now = { clock }) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("Late drives").assertExists()
        compose.onNodeWithText("Delete it for good").performClick()
        assertEquals("the press that asked is not the press that answers", emptyList<String>(), picked)
        compose.onNodeWithText("Play next").performClick()
        clock += SHEET_ARMS_AFTER_MS
        compose.onNodeWithText("Delete it for good").performClick()
        assertEquals(listOf("Play next", "Delete it for good"), picked)
    }

    @Test fun aNameIsSentAndARefusalIsSaid() {
        val sent = ArrayList<String>()
        var done = 0
        var refuse = true
        val ask = NameAsk("New playlist", "Create", initial = "  Mix  ") { name -> if (refuse) throw IllegalStateException("There is a playlist of that name.") else sent += name }
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicNameBody(ask, scope, onDone = { done++ }, onCancel = {}) }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("name-send").performClick()
        drawn()
        compose.onNodeWithText("There is a playlist of that name.").assertExists()
        assertEquals(0, done)
        refuse = false
        compose.onNodeWithTag("name-send").performClick()
        drawn()
        assertEquals(listOf("Mix"), sent)
        assertEquals(1, done)
    }

    @Test fun whatTheMusicSaysInPassingShowsAndGoes() {
        val toast = ToastHost()
        compose.mainClock.autoAdvance = false
        compose.setContent { TvMusicToast(toast) }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("music-toast")).assertCountEquals(0)
        toast.show("Playing next")
        drawn()
        compose.onNodeWithText("Playing next").assertExists()
        compose.mainClock.advanceTimeBy(tv.roxy.tv.ui.phone.music.TOAST_SHOWN_MS + 100)
        drawn()
        compose.onAllNodes(hasTestTag("music-toast")).assertCountEquals(0)
    }
}
