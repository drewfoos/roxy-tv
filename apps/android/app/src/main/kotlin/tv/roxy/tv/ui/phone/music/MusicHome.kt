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
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.ui.components.RoxyImage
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

/** The reference's sizes for Home's cards: a song 98 wide, an album or a playlist 106, an artist 86; 8 between cards and 12 at the row's ends. */
internal val SongCardWidth = 98.dp
internal val AlbumCardWidth = 106.dp
private val ArtistCardWidth = 86.dp

@Composable
private fun MusicHomeRows(d: MusicHomeData, bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit, onOpenPlaylist: (MusicPlaylist) -> Unit) {
    val look = LocalMusicLook.current
    // A song played three times in a row is one card.
    val quick = d.home.recentlyPlayed.distinctBy { it.id }.take(QUICK_TILES)
    val hands = LocalPlayer.current
    val now = LocalNowPlaying.current
    val play = { tracks: List<MusicTrack>, i: Int -> hands.press(tracks, i, markedRow(tracks, now, null), null) }
    // A press on a lone song among what came in plays the lone songs from there on.
    val addedSongs = d.home.recentlyAdded.mapNotNull { it.track }
    val most = d.home.mostPlayed.take(MOST_PLAYED)
    val menus = LocalMenus.current
    // Every section is a sideways row of small cards under its head, as the reference's Home is: nothing on it is a list.
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-home"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
        // Mixes, as the reference's Home begins: large cards. Each is a radio the server makes from an artist the
        // profile plays most (songs that go with theirs), started by a press; it is not a list kept anywhere.
        if (menus != null && d.topArtists.isNotEmpty()) item(key = "mixes") {
            CardRow("Mixes", Icons.Outlined.AutoAwesome, tag = "music-mixes") {
                items(d.topArtists.take(MIXES), key = { "mix" + it.id }) { a -> MixCard(a.name + " mix", "Songs that go with " + a.name, a.art) { menus.radio(RadioOf("artist", a.id)) } }
            }
        }
        if (quick.isNotEmpty()) item(key = "quick") {
            CardRow("Jump back in", Icons.Outlined.History, tag = "music-quick") {
                itemsIndexed(quick, key = { _, t -> t.id }) { i, t -> SongCard(t, playing = now.track?.id == t.id, onClick = { play(quick, i) }) }
            }
        }
        if (most.isNotEmpty()) item(key = "most") {
            CardRow("Most played", Icons.AutoMirrored.Outlined.TrendingUp, tag = "music-most") {
                // Its place among them is a mark in the cover's corner.
                itemsIndexed(most, key = { _, t -> "m" + t.id }) { i, t -> SongCard(t, mark = (i + 1).toString(), playing = now.track?.id == t.id, onClick = { play(most, i) }) }
            }
        }
        if (d.home.recentlyAdded.isNotEmpty()) item(key = "added") {
            CardRow("Recently added", Icons.Outlined.LibraryAdd) {
                items(d.home.recentlyAdded, key = { it.album?.id?.let { id -> "a$id" } ?: "t" + it.track?.id }) { e ->
                    val album = e.album
                    val track = e.track
                    // (A lone song among albums is a card of their size: a smaller one beside them read as a mistake.)
                    if (album != null) AlbumTile(album, AlbumCardWidth, onOpenAlbum)
                    else if (track != null) SquareTile(track.title, track.artist, AlbumCardWidth, modifier = Modifier.testTag("added-song"), onClick = { play(addedSongs, addedSongs.indexOf(track)) }) { Cover(track.art, track.title, it) }
                }
            }
        }
        if (d.explore.isNotEmpty()) item(key = "explore") {
            CardRow("Explore your albums", Icons.Outlined.Album) {
                items(d.explore, key = { it.id }) { AlbumTile(it, AlbumCardWidth, onOpenAlbum) }
            }
        }
        if (d.topArtists.isNotEmpty()) item(key = "artists") {
            CardRow("Top artists", Icons.Outlined.Person) {
                items(d.topArtists, key = { it.id }) { a ->
                    SquareTile(a.name, plural(a.trackCount, "song"), ArtistCardWidth, round = true, onClick = { onOpenArtist(a) }) { Cover(a.art, a.name, it, shape = CircleShape) }
                }
            }
        }
        if (d.playlists.isNotEmpty()) item(key = "playlists") {
            CardRow("Your playlists", Icons.AutoMirrored.Outlined.QueueMusic) {
                items(d.playlists, key = { it.id }) { p ->
                    SquareTile(p.name, plural(p.trackCount, "song"), AlbumCardWidth, onClick = { onOpenPlaylist(p) }) { Collage(p.art, p.name, it) }
                }
            }
        }
    }
}

/** How many mixes Home offers. */
private const val MIXES = 6

/**
 * A large card, for a mix: a wide picture with two paler, narrower layers peeping out over
 * it (a pile of covers), its name and a line under it. A press starts it.
 */
@Composable
internal fun MixCard(name: String, line: String, art: String?, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Column(modifier = Modifier.width(MixCardWidth).tile(onClick).testTag("mix-card")) {
        Box(modifier = Modifier.fillMaxWidth().height(MixCardWidth + 7.dp)) {
            Box(modifier = Modifier.align(Alignment.TopCenter).width(MixCardWidth - 36.dp).height(24.dp).clip(RoundedCornerShape(10.dp)).background(look.cardHigh.copy(alpha = 0.55f)))
            Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp).width(MixCardWidth - 22.dp).height(24.dp).clip(RoundedCornerShape(10.dp)).background(look.cardHigh))
            // The picture is a cover, and a cover is square: so is its place, and the whole of it shows. (The reference's
            // card is a wide one, for pictures that are wide; in that form a cover lost its top and its foot.)
            Box(modifier = Modifier.align(Alignment.BottomCenter).size(MixCardWidth).clip(MusicShape.smallCover).background(look.card).testTag("mix-cover"), contentAlignment = Alignment.Center) {
                val url = RoxyApp.get(LocalContext.current).api.music.artUrl(art, 720)
                if (url != null) RoxyImage(url, name, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
                else Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = look.soft, modifier = Modifier.size(44.dp))
                // What a press does, said in the picture's corner.
                Box(modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(34.dp).clip(CircleShape).background(look.page.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                    Icon(MusicIcons.Play, contentDescription = null, tint = look.text, modifier = Modifier.size(18.dp))
                }
            }
        }
        Text(name, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp))
        Text(line, fontSize = 11.sp, lineHeight = 14.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp))
    }
}

/** How wide a mix's card is, and how high its picture: two stand whole on a phone and a third looks in. */
val MixCardWidth = 172.dp

/** A section of Home: its head, and its cards in a row that scrolls sideways. */
@Composable
private fun CardRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String? = null, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
        RowHead(title, icon)
        LazyRow(
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
            contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content,
        )
    }
}

/**
 * A song as a small card of a row on Home: its cover across the top, its name and its
 * artist under it. [mark]: a word in the cover's corner (its place among the most played).
 * [playing]: it is the song in the player; its name takes the look's pale tone.
 */
@Composable
internal fun SongCard(track: MusicTrack, mark: String? = null, playing: Boolean = false, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    // Held down: the song's menu, as a row's is.
    val menus = LocalMenus.current
    Column(modifier = Modifier.width(SongCardWidth).tile(onClick, onHold = menus?.let { m -> { m.sheet.show(m.song(track)) } }).clip(RoundedCornerShape(10.dp)).background(look.card).testTag("song-card")) {
        Box(contentAlignment = Alignment.TopEnd) {
            Cover(track.art, track.title, SongCardWidth, shape = MusicShape.smallCover)
            if (mark != null) Text(
                mark, fontSize = 9.5.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, color = look.text, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(bottomStart = 6.dp, topEnd = 8.dp)).background(look.card.copy(alpha = 0.86f)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        Text(track.title, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = if (playing) look.accent else look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp))
        Text(track.artist, fontSize = 10.sp, lineHeight = 13.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp))
    }
}

@Composable
private fun AlbumTile(a: MusicAlbum, width: Dp, onOpen: (MusicAlbum) -> Unit) = SquareTile(a.title, a.artist, width, onClick = { onOpen(a) }) { Cover(a.art, a.title, it) }

/** Home before it is read: the header's place is taken already; then three rows of small cards. */
@Composable
private fun MusicHomeSkeleton() {
    Column(modifier = Modifier.fillMaxSize().testTag("music-home-loading")) {
        repeat(3) { TileRowSkeleton(AlbumCardWidth, modifier = Modifier.padding(top = 14.dp)) }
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
