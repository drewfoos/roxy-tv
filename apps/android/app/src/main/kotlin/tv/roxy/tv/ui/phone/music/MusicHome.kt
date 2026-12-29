package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.Close
import tv.roxy.tv.music.PlayedFrom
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
import tv.roxy.tv.ui.readsAlbum
import tv.roxy.tv.ui.components.RoxyImage
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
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
class MusicHomeViewModel(
    private val music: MusicApi, private val seed: Long = Random.nextLong(1, 1L shl 52),
    /** Home as it was read last while the app runs, shown until it is read again; and what keeps it. */
    last: MusicHomeData? = null, private val keep: (MusicHomeData) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(if (last == null) MusicHomeState.Loading else MusicHomeState.Ready(last))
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
            runCatching { readMusicHome(music, seed) }
                .onSuccess { keep(it); _state.value = MusicHomeState.Ready(it) }
                .onFailure { t ->
                    Timber.w(t, "music home")
                    _state.value = shown?.copy(refreshing = false) ?: MusicHomeState.Failed(tv.roxy.tv.data.friendlyError(t, "your music"))
                }
            loading = false
        }
    }
}

/** What Home is made of, read: the server's home answer, and beside it the rows whose failing only leaves them out. [seed]: see [MusicHomeViewModel]. (The TV's Home is made of the same.) */
suspend fun readMusicHome(music: MusicApi, seed: Long): MusicHomeData = coroutineScope {
    val home = async { music.home() }
    val playlists = async { runCatching { music.playlists() }.onFailure { Timber.w(it, "music home: playlists") }.getOrDefault(emptyList()) }
    val explore = async { runCatching { music.albums(AlbumsQuery(sort = "random", seed = seed, limit = HOME_ROW)).albums }.onFailure { Timber.w(it, "music home: albums") }.getOrDefault(emptyList()) }
    val artists = async { runCatching { music.artists(ArtistsQuery(sort = "tracks", limit = HOME_ROW)).artists }.onFailure { Timber.w(it, "music home: artists") }.getOrDefault(emptyList()) }
    MusicHomeData(home.await(), playlists.await(), explore.await(), artists.await())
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
    val vm: MusicHomeViewModel = viewModel { lastRead(app).let { last -> MusicHomeViewModel(app.api.music, last.seed, last.home, keep = { lastRead(app).home = it }) } }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    // What Home leaves out is the device's own choice. Choosing asks again after each press, so several sections can be turned in one go.
    val hidden by app.prefs.musicHomeHidden.collectAsStateWithLifecycle()
    // While Home is looked at: the covers of its rows further down, and then the Library's lists with those they open with.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val width = LocalConfiguration.current.screenWidthDp.dp
    val data = (state as? MusicHomeState.Ready)?.data
    val covers = androidx.compose.runtime.remember(data, hidden) { data?.let { homeCovers(it, hidden) }.orEmpty() }
    androidx.compose.runtime.LaunchedEffect(covers) { coversReady(app, covers, density) }
    androidx.compose.runtime.LaunchedEffect(data != null) {
        val songs = data?.home?.counts?.tracks ?: return@LaunchedEffect
        kotlinx.coroutines.delay(MusicLastRead.AHEAD_AFTER_MS)
        lastRead(app).readAhead(app.api.music, songs, if (paidLine(app)) MusicLastRead.SONGS_AHEAD_PAID else MusicLastRead.SONGS_AHEAD_MOST) { section, rows -> coversReady(app, libraryCovers(section, rows, width), density) }
    }
    val sheet = LocalSheet.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Discover's rows (songs the library does not have), on a server with a music source: read with the page, kept by the app while it runs.
    val discover = LocalDiscover.current
    val found = discover?.let { d ->
        val rows by d.store.rows.state.collectAsStateWithLifecycle()
        val gets by d.store.gets.now.collectAsStateWithLifecycle()
        val gone by d.store.hidden.version.collectAsStateWithLifecycle()
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { d.store.rows.want() }
        OnServerBack { d.store.rows.read() }
        // A song that arrived is in the library: what Home shows of the library is read again ("Recently added" has it).
        val arrivals by d.store.gets.arrivals.collectAsStateWithLifecycle()
        androidx.compose.runtime.LaunchedEffect(arrivals) { if (arrivals > 0) vm.load() }
        androidx.compose.runtime.remember(rows.page, gets, gone) { rows.page?.let { p -> DiscoverHome(shownRows(p.rows, d.store.hidden::shown), gets, p.source.canGet) } }
    }
    val sections = androidx.compose.runtime.remember(discover != null) { homeSections(discover != null) }
    fun ask(now: Set<String>): SheetAsk = homeSectionsAsk(now, set = { scope.launch { app.prefs.setMusicHomeHidden(it) } }, again = { sheet.show(ask(it)) }, sections = sections)
    // The years whose Wrapped card was put away on Home, each profile its own (they share the phone), kept beside Wrapped's own sound switch.
    val context = LocalContext.current
    val profile = app.prefs.session.collectAsStateWithLifecycle().value.profileId.orEmpty()
    val closedKey = wrappedClosedKey(profile)
    // (The app's context: an activity's looked at its folder on the main thread at every page, StrictMode's last disk read on Music Home.)
    val wrappedPrefs = androidx.compose.runtime.remember { context.applicationContext.getSharedPreferences("roxy-wrapped", android.content.Context.MODE_PRIVATE) }
    var wrappedClosed by androidx.compose.runtime.remember(closedKey) { androidx.compose.runtime.mutableStateOf(wrappedPrefs.getStringSet(closedKey, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()) }
    MusicHomeBody(
        state, bottomInset, onRetry = { vm.load() }, onPull = { vm.load(pulled = true); discover?.store?.rows?.read() }, onOpenAlbum = onOpenAlbum, onOpenArtist = onOpenArtist, onOpenPlaylist = onOpenPlaylist,
        hidden = hidden, onConfigure = { sheet.show(ask(hidden)) },
        wrappedClosed = wrappedClosed,
        onCloseWrapped = { year ->
            wrappedClosed = wrappedClosed + year
            wrappedPrefs.edit().putStringSet(closedKey, wrappedClosed.map { it.toString() }.toSet()).apply()
        },
        day = LocalTheme.current.now.toLocalDate(),
        discover = found,
        // The server away: Home is made of what is kept on the phone (OM-2).
        onPhone = rememberKeptLibrary().takeIf { rememberMusicAway() },
    )
}

/** The page for a [state], with nothing read by itself (the page above reads; a test or a drawing hands a state in). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicHomeBody(
    state: MusicHomeState, bottomInset: Dp, onRetry: () -> Unit = {}, onPull: () -> Unit = {}, onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {}, onOpenPlaylist: (MusicPlaylist) -> Unit = {},
    /** The sections left out (the keys of HOME_SECTIONS). */
    hidden: Set<String> = emptySet(),
    /** Opens the choosing of what Home shows; null: there is no such button (a drawing, a test of something else). */
    onConfigure: (() -> Unit)? = null,
    nowMs: Long = System.currentTimeMillis(),
    /** The years whose Wrapped card was put away on Home (its X), and the putting away; null: no X. */
    wrappedClosed: Set<Int> = emptySet(),
    onCloseWrapped: ((Int) -> Unit)? = null,
    /** The day it is (the page's calendar clock); null: the day of [nowMs] where the phone is. */
    day: java.time.LocalDate? = null,
    /** Discover's rows, on a server that has a music source (null: it has none, or they are not read yet). */
    discover: DiscoverHome? = null,
    /** What is kept on the phone, while the server is away (null: it is there): Home is made of that. */
    onPhone: tv.roxy.tv.music.KeptLibrary? = null,
) {
    MusicPage {
        Column(modifier = Modifier.fillMaxSize()) {
            // The bar at the top: the hat, and the way to the search at its end. No name beside the hat here: Home's own
            // head, under the bar's edge, is the app's name, as the reference's Home begins with its own.
            MusicTopBar("")
            if (onPhone != null && !onPhone.isEmpty) {
                AwayHome(onPhone, bottomInset, onOpenAlbum, onOpenArtist, onOpenPlaylist, onConfigure)
                return@Column
            }
            // Away with nothing on the phone: that alone, in the middle, whatever was read before it (none of it would play).
            if (onPhone != null) {
                MusicAwayPage(onRetry)
                return@Column
            }
            when (state) {
                MusicHomeState.Loading -> { HomeName(onConfigure); MusicHomeSkeleton() }
                is MusicHomeState.Failed -> MusicLoadError(state.message, onRetry = onRetry)
                is MusicHomeState.Ready ->
                    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onPull, modifier = Modifier.fillMaxSize()) {
                        if (state.data.home.counts.tracks == 0) NoMusicYet(scanning = state.data.home.scanning, bottomInset = bottomInset)
                        else MusicHomeRows(state.data, bottomInset, onOpenAlbum, onOpenArtist, onOpenPlaylist, hidden, onConfigure, nowMs, wrappedClosed, onCloseWrapped, day, discover)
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
internal val ArtistCardWidth = 86.dp

@Composable
private fun MusicHomeRows(
    d: MusicHomeData, bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit, onOpenPlaylist: (MusicPlaylist) -> Unit,
    hidden: Set<String> = emptySet(), onConfigure: (() -> Unit)? = null, nowMs: Long = System.currentTimeMillis(),
    wrappedClosed: Set<Int> = emptySet(), onCloseWrapped: ((Int) -> Unit)? = null, day: java.time.LocalDate? = null, discover: DiscoverHome? = null,
) {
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
    // The day, as the phone's clock and zone have it now (the page's calendar clock moves it at midnight and when the zone changes).
    val today = day ?: java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    // Anything on Home held down opens its menu (play next, add to queue, …): a song's own, or an album's, an artist's or a playlist's,
    // whose songs are read from the server only when an entry is chosen.
    val reads = RoxyApp.get(androidx.compose.ui.platform.LocalContext.current).api.music
    fun holdSong(t: MusicTrack): (() -> Unit)? = menus?.let { m -> { m.sheet.show(m.song(t)) } }
    fun holdAlbum(a: MusicAlbum): (() -> Unit)? = menus?.let { m -> { m.sheet.show(m.songsOf(a.title, a.artist, PlayedFrom.album(a.id), play = true) { reads.album(a.id).tracks }) } }
    fun holdArtist(a: MusicArtist): (() -> Unit)? = menus?.let { m -> { m.sheet.show(m.songsOf(a.name, null, PlayedFrom.artist(a.id), play = true) { reads.artist(a.id).tracks }) } }
    // A mix held down: its songs (the radio the server makes for it) to play, put next or add to the queue, and the way to its artist.
    fun holdMix(a: MusicArtist): (() -> Unit)? = menus?.let { m ->
        { m.sheet.show(m.songsOf(a.name + " mix", "Songs that go with " + a.name, null, play = true, extra = listOf(SheetEntry("Go to artist") { onOpenArtist(a) })) { reads.radio(mixOf(a.id, today)) }) }
    }
    fun holdPlaylist(p: MusicPlaylist): (() -> Unit)? = menus?.let { m -> { m.sheet.show(m.songsOf(p.name, null, PlayedFrom.playlist(p.id), play = true) { reads.playlist(p.id).tracks }) } }
    // A section's head has an arrow to the whole of what its row shows a little of, where there is a way there.
    val go = LocalMusicGoTo.current
    fun all(place: MusicPlace): (() -> Unit)? = go?.let { { it(place) } }
    val toDiscover = LocalDiscover.current?.go
    // Every section is a sideways row of small cards under its head, as the reference's Home is: nothing on it is a list.
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-home"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
        item(key = "name") { HomeName(onConfigure) }
        // The year in music (Roxy Wrapped), a card of its own at the head of Home.
        // Roxy Wrapped in its season only (Dec 1 - Jan 15), until it is put away (its X) for that year; out of it, on the Stats page.
        val wrappedYear = WrappedSeason.yearOf(today)
        if ("wrapped" !in hidden && go != null && WrappedSeason.onHome(today) && wrappedYear !in wrappedClosed) item(key = "wrapped") {
            WrappedCard(wrappedYear, onClose = onCloseWrapped?.let { close -> { close(wrappedYear) } }) { go(MusicPlace.Wrapped) }
        }
        // Mixes, as the reference's Home begins: large cards. Each is a radio the server makes from an artist the
        // profile plays most (songs that go with theirs), started by a press; it is not a list kept anywhere.
        if ("mixes" !in hidden && menus != null && d.topArtists.isNotEmpty()) item(key = "mixes") {
            CardRow("Mixes", Icons.Outlined.AutoAwesome, tag = "music-mixes", keys = d.topArtists.take(MIXES).map { it.id }) {
                items(d.topArtists.take(MIXES), key = { "mix" + it.id }) { a -> MixCard(a.name + " mix", "Songs that go with " + a.name, a.art, onHold = holdMix(a)) { menus.radio(mixOf(a.id, today)) } }
            }
        }
        if ("quick" !in hidden && quick.isNotEmpty()) item(key = "quick") {
            CardRow("Jump back in", Icons.Outlined.History, tag = "music-quick", onSeeAll = all(MusicPlace.History), keys = quick.map { it.id }) {
                // How long ago it was heard is a mark in its cover's corner, as the reference's "Recent listens" has.
                itemsIndexed(quick, key = { _, t -> t.id }) { i, t -> SongCard(t, mark = ago(t.lastPlayedAt, nowMs), playing = now.track?.id == t.id, onClick = { play(quick, i) }) }
            }
        }
        if ("most" !in hidden && most.isNotEmpty()) item(key = "most") {
            CardRow("Most played", Icons.AutoMirrored.Outlined.TrendingUp, tag = "music-most", onSeeAll = all(MusicPlace.MostPlayed), keys = most.map { it.id }) {
                // Its place among them is a mark in the cover's corner.
                itemsIndexed(most, key = { _, t -> "m" + t.id }) { i, t -> SongCard(t, mark = (i + 1).toString(), playing = now.track?.id == t.id, onClick = { play(most, i) }) }
            }
        }
        if ("added" !in hidden && d.home.recentlyAdded.isNotEmpty()) item(key = "added") {
            CardRow("Recently added", Icons.Outlined.LibraryAdd, onSeeAll = all(MusicPlace.Added), keys = d.home.recentlyAdded.map { it.album?.id ?: it.track?.id.orEmpty() }) {
                items(d.home.recentlyAdded, key = { it.album?.id?.let { id -> "a$id" } ?: "t" + it.track?.id }) { e ->
                    val album = e.album
                    val track = e.track
                    // (A lone song among albums is a card of their size: a smaller one beside them read as a mistake.)
                    if (album != null) AlbumTile(album, AlbumCardWidth, onOpenAlbum, holdAlbum(album))
                    else if (track != null) SquareTile(track.title, track.artist, AlbumCardWidth, modifier = Modifier.testTag("added-song"), onClick = { play(addedSongs, addedSongs.indexOf(track)) }, onHold = holdSong(track)) { Cover(track.art, track.title, it) }
                }
            }
        }
        // Discover: songs, albums and artists the library does not have, each row of the server's a section under what the
        // library itself last took in. A row's arrow leads to the Discover page, on that row; its cards are a few of it.
        if (discover != null) for (row in discover.rows) {
            if (discoverSection(row.key) in hidden || row.items.isEmpty()) continue
            item(key = "discover:" + row.key) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp).testTag("home-discover")) {
                    RowHead(row.title, discoverRowIcon(row.key), onSeeAll = toDiscover?.let { go -> { go.page(row.key) } })
                    DiscoverCards(row.items.take(DISCOVER_HOME_ROW), discover.gets, discover.canGet)
                }
            }
        }
        if ("explore" !in hidden && d.explore.isNotEmpty()) item(key = "explore") {
            CardRow("Explore your albums", Icons.Outlined.Album, onSeeAll = all(MusicPlace.Albums), keys = d.explore.map { it.id }) {
                items(d.explore, key = { it.id }) { AlbumTile(it, AlbumCardWidth, onOpenAlbum, holdAlbum(it)) }
            }
        }
        if ("artists" !in hidden && d.topArtists.isNotEmpty()) item(key = "artists") {
            CardRow("Top artists", Icons.Outlined.Person, onSeeAll = all(MusicPlace.Artists), keys = d.topArtists.map { it.id }) {
                items(d.topArtists, key = { it.id }) { a ->
                    SquareTile(a.name, plural(a.trackCount, "song"), ArtistCardWidth, round = true, onClick = { onOpenArtist(a) }, onHold = holdArtist(a)) { Cover(a.art, a.name, it, shape = CircleShape) }
                }
            }
        }
        if ("playlists" !in hidden && d.playlists.isNotEmpty()) item(key = "playlists") {
            CardRow("Your playlists", MusicIcons.Playlists, onSeeAll = all(MusicPlace.Playlists), keys = d.playlists.map { it.id }) {
                items(d.playlists, key = { it.id }) { p ->
                    SquareTile(p.name, plural(p.trackCount, "song"), AlbumCardWidth, onClick = { onOpenPlaylist(p) }, onHold = holdPlaylist(p)) { Collage(p.art, p.name, it) }
                }
            }
        }
    }
}

/**
 * The head of Home's own content: the app's name, large, as the reference's Home begins
 * with its own; at its end the way to the library in figures, and the choosing of what
 * Home shows. It is there in every state of the page, so nothing moves when the rows come.
 */
@Composable
private fun HomeName(onConfigure: (() -> Unit)?) {
    val look = LocalMusicLook.current
    val go = LocalMusicGoTo.current
    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad - 10.dp, top = 12.dp).testTag("home-name"), verticalAlignment = Alignment.CenterVertically) {
        Text("Roxy", fontSize = MusicType.brand, fontWeight = FontWeight.Bold, color = look.text, modifier = Modifier.weight(1f))
        if (go != null) HeadButton(MusicIcons.Chart, "Your music in figures", "home-stats") { go(MusicPlace.Stats) }
        if (onConfigure != null) HeadButton(MusicIcons.Sliders, "Choose what Home shows", "home-configure", onConfigure)
    }
}

/** A picture to press at the end of a head: a thumb's width, the picture itself small. */
@Composable
private fun HeadButton(icon: androidx.compose.ui.graphics.vector.ImageVector, says: String, tag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = LocalMusicLook.current.mid, modifier = Modifier.size(BAR_ICON)) }
}

/** How many mixes Home offers. */
private const val MIXES = 6

/**
 * A large card, for a mix: a wide picture with two paler, narrower layers peeping out over
 * it (a pile of covers), its name and a line under it. A press starts it.
 */
@Composable
internal fun MixCard(name: String, line: String, art: String?, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Column(modifier = Modifier.width(MixCardWidth).tile(onClick, onHold).testTag("mix-card")) {
        Box(modifier = Modifier.fillMaxWidth().height(MixCardWidth + 7.dp)) {
            Box(modifier = Modifier.align(Alignment.TopCenter).width(MixCardWidth - 36.dp).height(24.dp).clip(RoundedCornerShape(10.dp)).background(look.cardHigh.copy(alpha = 0.55f)))
            Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp).width(MixCardWidth - 22.dp).height(24.dp).clip(RoundedCornerShape(10.dp)).background(look.cardHigh))
            // The picture is a cover, and a cover is square: so is its place, and the whole of it shows. (The reference's
            // card is a wide one, for pictures that are wide; in that form a cover lost its top and its foot.)
            Box(modifier = Modifier.align(Alignment.BottomCenter).size(MixCardWidth).clip(MusicShape.smallCover).background(look.card).testTag("mix-cover"), contentAlignment = Alignment.Center) {
                val url = artAddress(art, tv.roxy.tv.ui.components.widthPx(MixCardWidth)) // drawn 172 dp square: 720 fetched twice its pixels
                if (url != null) RoxyImage(url, name, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
                else Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = look.soft, modifier = Modifier.size(44.dp))
                // What a press does, said in the picture's corner.
                Box(modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(34.dp).clip(CircleShape).background(look.page.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                    Icon(MusicIcons.Play, contentDescription = null, tint = look.text, modifier = Modifier.size(18.dp))
                }
            }
        }
        Text(name, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 2.dp).oneLine(17.sp))
        Text(line, fontSize = 11.sp, lineHeight = 14.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp).oneLine(14.sp))
    }
}

/** The way to the year in music: a card across Home in the story's own colours. */
@Composable
internal fun WrappedCard(year: Int, modifier: Modifier = Modifier.padding(top = 12.dp, bottom = 4.dp), onClose: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = PhonePad).clip(RoundedCornerShape(16.dp))
            .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(androidx.compose.ui.graphics.Color(0xFF4A1D96), androidx.compose.ui.graphics.Color(0xFFE0457B))))
            .tile(onClick).testTag("wrapped-card").padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("ROXY WRAPPED", fontSize = 12.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f))
            Text("Your $year in music", fontSize = 22.sp, fontWeight = FontWeight.Black, color = androidx.compose.ui.graphics.Color.White)
        }
        // On Home it can be put away for the season (an X); elsewhere it shines.
        if (onClose != null) {
            Box(
                modifier = Modifier.size(36.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClose)
                    .semantics { contentDescription = "Put Roxy Wrapped away until next season" }.testTag("wrapped-close"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Close, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f), modifier = Modifier.size(22.dp)) }
        } else {
            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(30.dp))
        }
    }
}

/**
 * When Roxy Wrapped is about which year, and when Home shows it (as the yearly recaps of
 * other apps come: through December and the first half of January). Out of its season it
 * is on the Stats page only.
 */
object WrappedSeason {
    /** The year Wrapped is about on [day]: the year that is ending, or in the first half of January the year just ended. */
    fun yearOf(day: java.time.LocalDate): Int = if (day.monthValue == 1 && day.dayOfMonth <= 15) day.year - 1 else day.year

    /** Whether Home shows the Wrapped card on [day]: from December 1 to January 15. */
    fun onHome(day: java.time.LocalDate): Boolean = day.monthValue == 12 || (day.monthValue == 1 && day.dayOfMonth <= 15)

}

/** Where a profile's put-away Wrapped years are kept: one key a profile, so one listener's X does not hide another's card. */
fun wrappedClosedKey(profile: String): String = "closed:$profile"

/**
 * A mix: the radio of songs that go with an artist, the same through a day (its seed: the
 * artist and the day), so a press that plays it and each entry of its menu (Play next, Add
 * to queue, …) are the same songs; a new day, a new mix.
 */
fun mixOf(artistId: String, day: java.time.LocalDate): RadioOf =
    RadioOf("artist", artistId, seed = ((artistId.hashCode().toLong() and 0x7fffffff) * 40_009 + day.toEpochDay()).mod(2_147_483_647L))

/** How wide a mix's card is, and how high its picture: two stand whole on a phone and a third looks in. */
val MixCardWidth = 172.dp

/** A section of Home: its head, and its cards in a row that scrolls sideways. */
@Composable
private fun CardRow(
    title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String? = null, onSeeAll: (() -> Unit)? = null,
    /** Its cards' keys, in order: a row at its start stays there when they change (tv.roxy.tv.ui.phone.KeepsItsStart). */
    keys: List<Any>,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
        RowHead(title, icon, onSeeAll = onSeeAll)
        val state = androidx.compose.foundation.lazy.rememberLazyListState()
        tv.roxy.tv.ui.phone.KeepsItsStart(state, keys)
        LazyRow(
            state = state,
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
        Text(track.title, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = if (playing) look.accent else look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp).oneLine(14.sp))
        Text(track.artist, fontSize = 10.sp, lineHeight = 13.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp).oneLine(13.sp))
    }
}

@Composable
private fun AlbumTile(a: MusicAlbum, width: Dp, onOpen: (MusicAlbum) -> Unit, onHold: (() -> Unit)? = null) = SquareTile(a.title, a.artist, width, modifier = Modifier.readsAlbum(a.id), onClick = { onOpen(a) }, onHold = onHold) { Cover(a.art, a.title, it) }

/** How many songs a row of Home away holds. */
private const val AWAY_ROW = 12

/**
 * Home with the server away (offline audit 2026-12-20, OM-2), made of what is kept on the
 * phone: a quiet line that says so, the way to all of it, the albums and playlists kept, the
 * songs kept last, and those played most among them. Every card plays from the phone.
 */
@Composable
private fun AwayHome(
    kept: tv.roxy.tv.music.KeptLibrary, bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit, onOpenPlaylist: (MusicPlaylist) -> Unit, onConfigure: (() -> Unit)?,
) {
    val hands = LocalPlayer.current
    val now = LocalNowPlaying.current
    val play = { tracks: List<MusicTrack>, i: Int -> hands.press(tracks, i, markedRow(tracks, now, null), null) }
    val recent = kept.tracks.take(AWAY_ROW)
    val most = kept.songs("plays").filter { it.playCount > 0 }.take(AWAY_ROW)
    val playlists = kept.playlists
    val albums = kept.albums("added")
    val artists = kept.artists("tracks").take(AWAY_ROW)
    LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-home-away"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
        item(key = "name") { HomeName(onConfigure) }
        item(key = "away") { AwayNote(Modifier.padding(top = 2.dp, bottom = 8.dp)) }
        item(key = "kept") {
            Row(modifier = Modifier.padding(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                KeptCard(Modifier.weight(1f))
                // All of it, in a new order each time: the one-press way to music on a plane.
                Box(
                    modifier = Modifier.size(52.dp).clip(MusicShape.card).background(LocalMusicLook.current.fill).tile { hands.shuffle(kept.tracks, null) }
                        .semantics { contentDescription = "Shuffle what's on this phone" }.testTag("away-shuffle"),
                    contentAlignment = Alignment.Center,
                ) { Icon(MusicIcons.Shuffle, contentDescription = null, tint = LocalMusicLook.current.onFill, modifier = Modifier.size(24.dp)) }
            }
        }
        if (playlists.isNotEmpty()) item(key = "playlists") {
            CardRow("Playlists on this phone", MusicIcons.Playlists, tag = "away-playlists", keys = playlists.map { it.id }) {
                items(playlists, key = { it.id }) { p -> SquareTile(p.name, plural(p.trackCount, "song"), AlbumCardWidth, onClick = { onOpenPlaylist(p) }) { Collage(p.art, p.name, it) } }
            }
        }
        if (recent.isNotEmpty()) item(key = "recent") {
            CardRow("Kept last", Icons.Outlined.History, tag = "away-recent", keys = recent.map { it.id }) {
                itemsIndexed(recent, key = { _, t -> t.id }) { i, t -> SongCard(t, playing = now.track?.id == t.id, onClick = { play(recent, i) }) }
            }
        }
        if (most.isNotEmpty()) item(key = "most") {
            CardRow("Played most", Icons.AutoMirrored.Outlined.TrendingUp, tag = "away-most", keys = most.map { it.id }) {
                itemsIndexed(most, key = { _, t -> "m" + t.id }) { i, t -> SongCard(t, mark = (i + 1).toString(), playing = now.track?.id == t.id, onClick = { play(most, i) }) }
            }
        }
        if (albums.isNotEmpty()) item(key = "albums") {
            CardRow("Albums", Icons.Outlined.Album, tag = "away-albums", keys = albums.map { it.id }) {
                items(albums, key = { it.id }) { AlbumTile(it, AlbumCardWidth, onOpenAlbum) }
            }
        }
        if (artists.isNotEmpty()) item(key = "artists") {
            CardRow("Artists", Icons.Outlined.Person, tag = "away-artists", keys = artists.map { it.id }) {
                items(artists, key = { it.id }) { a -> SquareTile(a.name, plural(a.trackCount, "song"), ArtistCardWidth, round = true, onClick = { onOpenArtist(a) }) { Cover(a.art, a.name, it, shape = CircleShape) } }
            }
        }
    }
}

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
