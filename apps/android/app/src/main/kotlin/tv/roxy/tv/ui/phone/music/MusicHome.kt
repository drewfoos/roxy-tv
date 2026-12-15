package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.TabHeader
import kotlin.random.Random

/** How many tiles a sideways row of Home asks the server for. */
private const val HOME_ROW = 12

/** How many of the songs played most Home lists. */
private const val MOST_PLAYED = 10

/** How many of the things last played stand at the top as small tiles (two across). */
private const val QUICK_TILES = 6

/** What the music Home is made of: the server's own home answer, and three rows asked for beside it. */
data class MusicHomeData(
    val home: MusicHome,
    val playlists: List<MusicPlaylist> = emptyList(),
    /** Some albums in no order, the same ones for as long as this Home lives. */
    val explore: List<MusicAlbum> = emptyList(),
    /** The artists with the most songs. */
    val topArtists: List<MusicArtist> = emptyList(),
)

sealed interface MusicHomeState {
    data object Loading : MusicHomeState
    data class Failed(val message: String) : MusicHomeState
    data class Ready(val data: MusicHomeData, val refreshing: Boolean = false) : MusicHomeState
}

/**
 * Reads the music Home. The server's home answer is the page; the playlists, the albums
 * to explore and the top artists are rows beside it, and one of them failing only leaves
 * its row out. [seed] draws the albums to explore: one number for the life of this Home,
 * so coming back to the page shows the same ones.
 */
class MusicHomeViewModel(private val music: MusicApi, private val seed: Long = Random.nextLong(1, 1L shl 52)) : ViewModel() {
    private val _state = MutableStateFlow<MusicHomeState>(MusicHomeState.Loading)
    val state: StateFlow<MusicHomeState> = _state
    private var loading = false

    /**
     * Reads the page. With a page already shown, that one stays while it is read again,
     * and a failure then changes nothing (an old page is better than none); [pulled]
     * shows the pull-down's circle meanwhile. With none, the placeholders show.
     */
    fun load(pulled: Boolean = false) {
        if (loading) return
        loading = true
        val shown = _state.value as? MusicHomeState.Ready
        _state.value = shown?.copy(refreshing = pulled) ?: MusicHomeState.Loading
        viewModelScope.launch {
            runCatching { read() }
                .onSuccess { _state.value = MusicHomeState.Ready(it) }
                .onFailure { t ->
                    Timber.w(t, "music home")
                    _state.value = shown?.copy(refreshing = false) ?: MusicHomeState.Failed(tv.roxy.tv.data.friendlyError(t, "your music"))
                }
            loading = false
        }
    }

    private suspend fun read(): MusicHomeData = coroutineScope {
        val home = async { music.home() }
        val playlists = async { runCatching { music.playlists() }.onFailure { Timber.w(it, "music home: playlists") }.getOrDefault(emptyList()) }
        val explore = async { runCatching { music.albums(AlbumsQuery(sort = "random", seed = seed, limit = HOME_ROW)).albums }.onFailure { Timber.w(it, "music home: albums") }.getOrDefault(emptyList()) }
        val artists = async { runCatching { music.artists(ArtistsQuery(sort = "tracks", limit = HOME_ROW)).artists }.onFailure { Timber.w(it, "music home: artists") }.getOrDefault(emptyList()) }
        MusicHomeData(home.await(), playlists.await(), explore.await(), artists.await())
    }
}

/**
 * The music side's Home: its name with what the library holds under it, the things last
 * played as small tiles ("Jump back in": one tap away, no scrolling past big covers), then
 * rows of covers (what came in, the profile's
 * playlists, albums to explore, the artists with the most songs) and the songs played
 * most. Pull down to read it again.
 */
@Composable
fun MusicHomePage(bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {}, onOpenPlaylist: (MusicPlaylist) -> Unit = {}) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: MusicHomeViewModel = viewModel { MusicHomeViewModel(app.api.music) }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    MusicHomeBody(state, bottomInset, onRetry = { vm.load() }, onPull = { vm.load(pulled = true) }, onOpenAlbum = onOpenAlbum, onOpenArtist = onOpenArtist, onOpenPlaylist = onOpenPlaylist)
}

/** The page for a [state], with nothing read by itself (the page above reads; a test or a drawing hands a state in). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicHomeBody(state: MusicHomeState, bottomInset: Dp, onRetry: () -> Unit = {}, onPull: () -> Unit = {}, onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {}, onOpenPlaylist: (MusicPlaylist) -> Unit = {}) {
    MusicPage {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            // The hat and the side's name, as every tab of the shows has its own.
            TabHeader("Music", cast = false)
            when (state) {
                MusicHomeState.Loading -> MusicHomeSkeleton()
                is MusicHomeState.Failed -> Column(modifier = Modifier.fillMaxSize()) {
                    KeptCard(Modifier.padding(horizontal = PhonePad))
                    LoadError(state.message, onRetry = onRetry)
                }
                is MusicHomeState.Ready ->
                    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onPull, modifier = Modifier.fillMaxSize()) {
                        if (state.data.home.counts.tracks == 0) NoMusicYet(scanning = state.data.home.scanning, bottomInset = bottomInset)
                        else MusicHomeRows(state.data, bottomInset, onOpenAlbum, onOpenArtist, onOpenPlaylist)
                    }
            }
        }
    }
}

/** A square tile's width: two and a half across the screen, as the shows' cards are. */
@Composable
private fun tileWidth(): Dp = (LocalConfiguration.current.screenWidthDp.dp - PhonePad - 12.dp * 2) / 2.5f

@Composable
private fun MusicHomeRows(d: MusicHomeData, bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit, onOpenPlaylist: (MusicPlaylist) -> Unit) {
    val look = LocalMusicLook.current
    val width = tileWidth()
    // A song played three times in a row is one tile.
    val quick = d.home.recentlyPlayed.distinctBy { it.id }.take(QUICK_TILES)
    val hands = LocalPlayer.current
    val play = { tracks: List<MusicTrack>, i: Int -> hands.play(tracks, i, null) }
    // A press on a lone song among what came in plays the lone songs from there on.
    val addedSongs = d.home.recentlyAdded.mapNotNull { it.track }
    val most = d.home.mostPlayed.take(MOST_PLAYED)
    val markedMost = rememberMarked(most, null)
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-home"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
        // What the library holds, under the page's name: it is what "Music" is here.
        item(key = "counts") {
            val c = d.home.counts
            Text(
                listOf(plural(c.tracks, "song"), plural(c.artists, "artist"), plural(c.albums, "album")).joinToString("  ·  "),
                fontSize = 13.sp, color = look.soft, modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 4.dp),
            )
        }
        if (quick.isNotEmpty()) item(key = "quick") {
            Column(modifier = Modifier.padding(top = 18.dp)) {
                RowHead("Jump back in", Icons.Outlined.History)
                QuickTiles(quick, onPlay = { play(quick, it) })
            }
        }
        if (d.home.recentlyAdded.isNotEmpty()) item(key = "added") {
            TileRow("Recently added", Icons.Outlined.LibraryAdd) {
                items(d.home.recentlyAdded, key = { it.album?.id?.let { id -> "a$id" } ?: "t" + it.track?.id }) { e ->
                    val album = e.album
                    val track = e.track
                    if (album != null) AlbumTile(album, width, onOpenAlbum) else if (track != null) SongTile(track, width, onPlay = { play(addedSongs, addedSongs.indexOf(track)) })
                }
            }
        }
        if (d.playlists.isNotEmpty()) item(key = "playlists") {
            TileRow("Your playlists", Icons.AutoMirrored.Outlined.QueueMusic) {
                items(d.playlists, key = { it.id }) { p ->
                    SquareTile(p.name, plural(p.trackCount, "song"), width, onClick = { onOpenPlaylist(p) }) { Collage(p.art, p.name, it) }
                }
            }
        }
        if (d.explore.isNotEmpty()) item(key = "explore") {
            TileRow("Explore your albums", Icons.Outlined.Album) {
                items(d.explore, key = { it.id }) { AlbumTile(it, width, onOpenAlbum) }
            }
        }
        if (d.topArtists.isNotEmpty()) item(key = "artists") {
            TileRow("Top artists", Icons.Outlined.Person) {
                items(d.topArtists, key = { it.id }) { a ->
                    SquareTile(a.name, plural(a.trackCount, "song"), width, round = true, onClick = { onOpenArtist(a) }) { Cover(a.art, a.name, it, shape = CircleShape) }
                }
            }
        }
        if (most.isNotEmpty()) {
            item(key = "most-head") { RowHead("Most played", Icons.AutoMirrored.Outlined.TrendingUp, modifier = Modifier.padding(top = 30.dp)) }
            itemsIndexed(most, key = { _, t -> "m" + t.id }) { i, _ ->
                SongRow(most, i, markedMost, null, lead = (i + 1).toString(), modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 8.dp))
            }
        }
    }
}

/** The things last played, two across. */
@Composable
private fun QuickTiles(tracks: List<MusicTrack>, onPlay: (Int) -> Unit) {
    Column(modifier = Modifier.padding(horizontal = PhonePad).testTag("music-quick"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tracks.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEachIndexed { col, t ->
                    QuickTile(t.title, modifier = Modifier.weight(1f), onClick = { onPlay(row * 2 + col) }) { Cover(t.art, t.title, it, shape = RoundedCornerShape(0.dp)) }
                }
                // An odd one out keeps its half of the row.
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TileRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 30.dp)) {
        RowHead(title, icon)
        LazyRow(contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun AlbumTile(a: MusicAlbum, width: Dp, onOpen: (MusicAlbum) -> Unit) = SquareTile(a.title, a.artist, width, onClick = { onOpen(a) }) { Cover(a.art, a.title, it) }

@Composable
private fun SongTile(t: MusicTrack, width: Dp, onPlay: () -> Unit) = SquareTile(t.title, t.artist, width, onClick = onPlay) { Cover(t.art, t.title, it) }

/** Home before it is read: the header's place is taken already; small tiles, then two rows of squares. */
@Composable
private fun MusicHomeSkeleton() {
    val width = tileWidth()
    Column(modifier = Modifier.fillMaxSize().testTag("music-home-loading")) {
        Bone(Modifier.padding(start = PhonePad, bottom = 4.dp).width(190.dp).height(13.dp), shape = RoundedCornerShape(4.dp))
        Bone(Modifier.padding(start = PhonePad, top = 22.dp, bottom = 14.dp).width(150.dp).height(18.dp), shape = RoundedCornerShape(5.dp))
        Column(modifier = Modifier.padding(horizontal = PhonePad), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(2) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(2) { Bone(Modifier.weight(1f).height(QuickTileHeight), shape = RoundedCornerShape(12.dp)) }
                }
            }
        }
        TileRowSkeleton(width, modifier = Modifier.padding(top = 30.dp))
        TileRowSkeleton(width, modifier = Modifier.padding(top = 30.dp))
    }
}

/** A server whose music folder has nothing in it (yet): what to expect. */
@Composable
private fun NoMusicYet(scanning: Boolean, bottomInset: Dp) {
    MusicEmpty(
        if (scanning) "Reading your music…" else "No music yet",
        if (scanning) "The server is going through its music folder. Songs show up here as it finds them." else "Songs show up here once the server has some in its music folder.",
        modifier = Modifier.padding(bottom = bottomInset),
    )
}
