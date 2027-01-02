package tv.roxy.tv.ui.phone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import tv.roxy.tv.api.Item
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.navigation.NavDestination
import androidx.navigation.NavBackStackEntry
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.toRoute
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.nav.openPage
import tv.roxy.tv.ui.nav.openTitleUnderPlayer
import androidx.compose.ui.layout.onSizeChanged
import tv.roxy.tv.ui.profiles.AvatarCircle
import tv.roxy.tv.ui.theme.RoxyColors
import kotlinx.coroutines.flow.MutableSharedFlow
import tv.roxy.tv.ui.components.LoadingCircle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class Tab(val label: String, val route: Route) {
    Home("Home", Route.Home),
    Discover("Discover", Route.Discover),
    Browse("Browse", Route.Browse),
    Watchlist("My Lists", Route.Watchlist),
    Account("Account", Route.Account),

    // The music side's tabs (Sides.kt says which side has which, and in what order).
    MusicHome("Home", Route.MusicHome),
    MusicLibrary("Library", Route.MusicLibrary),
    MusicPlaylists("Playlists", Route.MusicPlaylists),
    MusicSearch("Search", Route.MusicSearch),

    // The manga side's: its Home holds the whole library.
    MangaHome("Home", Route.MangaHome),

    // Podcasts' and audiobooks'.
    ListenHome("Home", Route.ListenHome),
    ListenNext("Up Next", Route.ListenNext),
    ListenLibrary("Library", Route.ListenLibrary),
    ListenFind("Find", Route.ListenFind),
}

/**
 * Every destination paints its own black page. The slide transitions put one page over
 * another, and a page that let the background colour show through from the host would
 * be see-through everywhere but its images.
 */
@Composable
private fun Page(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize().background(RoxyColors.background)) { content() }
}

/** A page with the tabs in reach: a tab's own, and on the music's side the pages behind its tiles ([tabs]: false where such a page is open on another side). Beside a tablet's rail. */
@Composable
private fun TabPage(tabs: Boolean = true, content: @Composable () -> Unit) = if (tabs) BesideRail { Page(content) } else Page(content)

private fun NavDestination.isTab() = Tab.entries.any { hasRoute(it.route::class) }

/** Push/pop slide timing: quick with a soft landing. */
private fun <T> pushSpec() = tween<T>(300, easing = FastOutSlowInEasing)

/** Both ends of a navigation are bottom-bar tabs, so the pages swap in place rather than push. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.tabToTab() = initialState.destination.isTab() && targetState.destination.isTab()

/** Height of the bottom bar's content (small, like most apps); the system inset is added on top. */
private val BarHeight = 56.dp

/** The music's bar over it: its card and the room around the card (MusicBar). */
private val MusicBarHeight = tv.roxy.tv.ui.phone.music.MusicBarHeight

/**
 * Phone shell: a compact bottom bar (Home, Watchlist, Browse, Account) over a Navigation
 * Compose graph. Tabs are top-level destinations with saved state; detail pages and
 * Search push on top and hide the bar. Tabs swap with a short fade; pushed pages slide
 * in from the right and the predictive back gesture drags them out the same way.
 *
 * The player is not one of those pages: it is a layer over all of them ([PlayerDock]),
 * open over the app or docked as a small floating picture while the pages are used.
 */
@Composable
fun PhoneRoot(onUnauthorized: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val session by app.prefs.session.collectAsStateWithLifecycle()
    // The side the app is on (Sides.kt): shows and movies, or music. It opens on the one
    // last used, when this server still has it; after that the hat says where it goes.
    // Each side has pages of its own, and [nav] is those of the side the app is on.
    val navs = rememberSideNavs()
    var sideKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(sideShown(app.prefs.side.value, sidesOffered(app.prefs.hasMusic.value, app.prefs.hasManga.value, app.prefs.hasListen.value)).key) }
    val side = Side.entries.firstOrNull { it.key == sideKey } ?: Side.Video
    val nav = navs.getValue(side)
    // The player: kept with the activity's saved state, so it is back where it was (open or
    // docked) when the system ended the app meanwhile.
    val dock = androidx.compose.runtime.saveable.rememberSaveable(saver = PlayerDock.Saver) { PlayerDock() }
    // Upright on a phone; a tablet's pages lie as it does (Turning). A fold that opens or shuts
    // changes between the two. (First of the effects: an open video or book asks for its own after it.)
    val big = onBigScreen()
    val turned = LocalContext.current.findActivity()
    androidx.compose.runtime.DisposableEffect(big) { turned?.requestedOrientation = Turning.resting(big); onDispose { } }
    // A TV's sign-in link opened in the app goes to Account > Sign in a TV; the code is NOT filled
    // in (PhoneLinkTv asks for the one on the TV's screen), only the "opened from a link" note.
    val linkActivity = LocalContext.current as? tv.roxy.tv.MainActivity
    val pendingLink = linkActivity?.pendingLinkCode
    LaunchedEffect(pendingLink) {
        val c = pendingLink ?: return@LaunchedEffect
        linkActivity.pendingLinkCode = null
        // (Under an open player the page would open unseen: the player goes to its dock.)
        dock.minimize()
        nav.navigate(Route.LinkTv(c))
    }
    // The downloads' notification pressed: its Downloads page, over whatever was open.
    val pendingDownloads = linkActivity?.pendingDownloads == true
    LaunchedEffect(pendingDownloads) {
        if (!pendingDownloads) return@LaunchedEffect
        linkActivity?.pendingDownloads = false
        dock.minimize()
        nav.navigate(Route.Downloads) { launchSingleTop = true }
    }
    val scope = rememberCoroutineScope()
    val hasMusic by app.prefs.hasMusic.collectAsStateWithLifecycle()
    val hasManga by app.prefs.hasManga.collectAsStateWithLifecycle()
    val hasListen by app.prefs.hasListen.collectAsStateWithLifecycle()
    val offered = remember(hasMusic, hasManga, hasListen) { sidesOffered(hasMusic, hasManga, hasListen) }
    val goToSide: (Side) -> Unit = remember {
        { to ->
            if (to.key != sideKey) {
                sideKey = to.key
                scope.launch { app.prefs.setSide(to.key) }
            }
        }
    }
    val sideSwitch = remember(side, offered) {
        SideSwitch(side, offered, opened = { if (side != Side.Music && Side.Music in offered) scope.launch { tv.roxy.tv.ui.phone.music.readMusicHomeAhead(app) } }, pick = goToSide)
    }
    // The music or the manga went (another server, an emptied folder) while the app was on its side: back to the shows.
    LaunchedEffect(offered) { if (side !in offered) goToSide(Side.Video) }
    // Does this server have music? Asked when a profile is chosen and when the server is
    // back; until it answers, what it said last time holds (Prefs.hasMusic), so the hat
    // does not gain or lose its arrow a moment after the app opened.
    suspend fun askForMusic() {
        runCatching { app.api.music.home().counts.tracks > 0 }
            .onSuccess { app.prefs.setHasMusic(it) }
            .onFailure { timber.log.Timber.i("whether the server has music: %s", it.message) }
    }
    LaunchedEffect(session.profileId, session.serverUrl) { if (session.profileId != null) askForMusic() }
    tv.roxy.tv.ui.components.OnServerBack { scope.launch { askForMusic() } }
    // The same for manga.
    suspend fun askForManga() {
        runCatching { app.api.manga.hasAny() }
            .onSuccess { app.prefs.setHasManga(it) }
            .onFailure { timber.log.Timber.i("whether the server has manga: %s", it.message) }
    }
    LaunchedEffect(session.profileId, session.serverUrl) { if (session.profileId != null) askForManga() }
    tv.roxy.tv.ui.components.OnServerBack { scope.launch { askForManga() } }
    // And for podcasts: there wherever the server knows of them. The answer is the side's Home, kept for when it is opened.
    suspend fun askForListen() {
        runCatching { app.listen.there() }
            .onSuccess { app.prefs.setHasListen(it) }
            .onFailure { timber.log.Timber.i("whether the server has podcasts: %s", it.message) }
    }
    LaunchedEffect(session.profileId, session.serverUrl) { if (session.profileId != null) askForListen() }
    tv.roxy.tv.ui.components.OnServerBack { scope.launch { askForListen() } }
    // (Asked of the controller too: the state is a frame behind when the side has just changed.)
    val entryNow by nav.currentBackStackEntryAsState()
    val entry = entryNow ?: nav.currentBackStackEntry
    val homeRetaps = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    var homeReloading by remember { mutableStateOf(false) }
    val dest = entry?.destination
    // The tab the page on top is, or null: a page pushed over the tabs, which has no bar.
    // A side with no page yet (the frame it is first shown in) is about to show its Home.
    val currentTab = if (dest == null) side.home else Tab.entries.firstOrNull { dest.hasRoute(it.route::class) }
    // The pages behind the music side's tiles (an album, an artist, a genre) keep that side's
    // bar: music is gone through page by page with something playing, and the bar is the
    // way around. The tab they were opened from stays marked, and a press on it goes back to it.
    val musicPage = dest != null && (dest.hasRoute<Route.MusicAlbum>() || dest.hasRoute<Route.MusicArtist>() || dest.hasRoute<Route.MusicGenre>() || dest.hasRoute<Route.MusicPlaylist>() || dest.hasRoute<Route.MusicLiked>() || dest.hasRoute<Route.MusicKept>() ||
        dest.hasRoute<Route.MusicStats>() || dest.hasRoute<Route.MusicHistory>() || dest.hasRoute<Route.MusicSongs>() ||
        dest.hasRoute<Route.MusicDiscover>() || dest.hasRoute<Route.MusicDiscoverArtist>() || dest.hasRoute<Route.MusicDiscoverAlbum>() || dest.hasRoute<Route.MusicDiscoverLike>())
    val listenPage = dest != null && (dest.hasRoute<Route.ListenShow>() || dest.hasRoute<Route.ListenItem>())
    val barTab = rememberBarTab(nav, side, onTab = currentTab, keepsBar = musicPage && side == Side.Music || listenPage && side == Side.Listen)
    val online by app.server.online.collectAsStateWithLifecycle()
    // The music. Its bar shows over the bottom bar on every side while a song is in the
    // player, and only one playback bar is ever on screen: a video's player (open or docked)
    // pauses the music and takes its bar's place, and a song that starts closes a docked video.
    val music = app.musicPlayer
    val nowPlaying by music.now.collectAsStateWithLifecycle()
    val musicNote by music.note.collectAsStateWithLifecycle()
    // The music side's menus rise in one sheet over everything of the app's (music/Sheet.kt).
    val sheet = remember { tv.roxy.tv.ui.phone.music.SheetHost() }
    // Podcasts and audiobooks have a player and a bar of their own; the bar on the screen is the one of what sounded last.
    val listenNow by app.listen.player.state.collectAsStateWithLifecycle()
    val lastSound by app.prefs.lastSound.collectAsStateWithLifecycle()
    val listenBar = tv.roxy.tv.ui.phone.listen.listenBarShown(listenNow, nowPlaying.active, lastSound, videoOpen = dock.isOpen)
    val musicBar = !listenBar && tv.roxy.tv.ui.phone.music.musicBarShown(nowPlaying, videoOpen = dock.isOpen)
    val anyBar = musicBar || listenBar
    var listenOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var playerOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Whether the player shows the song's words in its cover's place: kept here, so the player shrunk and opened again is as it was left.
    val musicWords = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val hands = remember(music) {
        tv.roxy.tv.ui.phone.music.PlayerHands(
            toggle = music::toggle, next = music::next, previous = music::previous, seekTo = music::seekTo, position = { music.positionMs }, duration = { music.durationMs },
            play = { tracks, index, from -> music.play(tracks, index, from = from) }, shuffle = music::playShuffled, playNext = music::playNext, playLast = music::playLast,
            jump = music::jump, move = music::move, remove = music::removeAt, clear = music::stop, setShuffle = music::shuffle, cycleRepeat = music::cycleRepeat,
            gaveWay = { music.gaveWay.value }, starts = { music.starts },
        )
    }
    // The menus of the music's side (music/Menus.kt): what they say in passing, the window
    // that asks for a name, and where "Go to" leads: the player is put away and the page
    // opens on the music's side, once that side's pages are there.
    val toast = remember { tv.roxy.tv.ui.phone.music.ToastHost() }
    val names = remember { tv.roxy.tv.ui.phone.music.NameHost() }
    var musicGoTo by remember { mutableStateOf<Any?>(null) }
    val menus = remember(music) {
        val go = tv.roxy.tv.ui.phone.music.MusicGo(album = { musicGoTo = Route.MusicAlbum(it) }, artist = { musicGoTo = Route.MusicArtist(it) })
        tv.roxy.tv.ui.phone.music.MusicMenus(hands, sheet, names, toast, go, app.api.music, scope, kept = app.keptSongs, hearts = app.hearts, groups = app.keptGroups, later = app.later, away = { !app.server.online.value })
    }
    // Music Discover (music/Discover.kt): there only while the server says it has a music source. Its cards and menus lead to
    // pages of the music's side, each pushed over the one it was opened from (an artist like an artist like an artist: Back
    // goes through them); what it has to say (a song arrived, a refusal, "not interested") is said in the side's passing words.
    val discover = remember(session.musicDiscover, navs) {
        if (!session.musicDiscover) null else {
            val pages = navs.getValue(Side.Music)
            tv.roxy.tv.ui.phone.music.DiscoverHands(
                app.discover, sheet, scope,
                tv.roxy.tv.ui.phone.music.DiscoverGo(
                    page = { row -> pages.navigate(Route.MusicDiscover(row.orEmpty())) { launchSingleTop = true } },
                    artist = { pages.navigate(Route.MusicDiscoverArtist(it)) }, album = { pages.navigate(Route.MusicDiscoverAlbum(it)) }, like = { pages.navigate(Route.MusicDiscoverLike(it)) },
                ),
            )
        }
    }
    DisposableEffect(app.discover, toast, hands) {
        app.discover.says { said ->
            toast.show(said.text, said.play?.let { song -> tv.roxy.tv.ui.phone.music.ToastAction("Play") { hands.play(listOf(song), 0, null) } } ?: said.undo?.let { undo -> tv.roxy.tv.ui.phone.music.ToastAction("Undo", undo) })
        }
        onDispose { app.discover.says(null) }
    }
    // With the app out of sight nobody is asked how the gets stand; back in sight, at once.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) { app.discover.gets.looking(true) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { app.discover.gets.looking(false) }
    // The listening side's presses (listen/ListenParts.kt), and where they lead: a page of that side, the player put away.
    var listenGoTo by remember { mutableStateOf<Any?>(null) }
    val listenHands = remember(app.listen) { tv.roxy.tv.ui.phone.listen.listenHands(app.listen, app.prefs, scope) { listenGoTo = it } }
    DisposableEffect(app.listen, toast) {
        app.listen.hearer = { said -> toast.show(said.words, said.action?.let { (label, what) -> tv.roxy.tv.ui.phone.music.ToastAction(label, what) }) }
        onDispose { app.listen.hearer = null }
    }
    LaunchedEffect(listenGoTo) {
        val to = listenGoTo ?: return@LaunchedEffect
        listenOpen = false
        goToSide(Side.Listen)
        val pages = navs.getValue(Side.Listen)
        pages.currentBackStackEntryFlow.first()
        if (to is Tab) pages.openTab(to, Side.Listen, asLeft = false) else pages.navigate(to) { launchSingleTop = true }
        listenGoTo = null
    }
    val listenLine by app.listen.line.collectAsStateWithLifecycle()
    val listenLined = remember(listenLine) { listenLine.map { it.id }.toSet() }
    // (How each stands, not how far it is: a download moves many times a second, and every row would be drawn again.)
    val listenCopies by remember(app.listen) { app.listen.copies.all.map { all -> all.mapValues { it.value.state } }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(app.listen.copies.all.value.mapValues { it.value.state })
    // The part of its library a "See all" asked for.
    val listenAsks = remember { mutableStateOf<tv.roxy.tv.ui.phone.listen.LibraryPart?>(null) }
    // Which songs have their copy on the phone: rows mark them, and the way to their page shows while there are any.
    val keptIndex by app.keptSongs.index.collectAsStateWithLifecycle()
    val keptIds = remember(keptIndex.songs.count { it.value.state == tv.roxy.tv.music.KeptState.Kept }, keptIndex.songs.size) { keptIndex.kept.map { it.track.id }.toSet() }
    // The side's colour is the cover's of what plays; while nothing plays, or its cover is not read yet, the colour it had (Roxy's blue at first).
    // (Of what sounded last: with a podcast's bar on the screen it is the podcast's.)
    val coverSeed = if (listenBar) tv.roxy.tv.ui.phone.music.rememberCoverSeed(listenNow.item?.image, address = { app.api.listen.artUrl(it, 96) }, kept = app.listen.copies::cover)
        else tv.roxy.tv.ui.phone.music.rememberCoverSeed(nowPlaying.track?.art)
    val sounding = nowPlaying.active || listenNow.active
    var musicSeed by remember { mutableStateOf(tv.roxy.tv.ui.theme.RoxyColors.accent) }
    LaunchedEffect(coverSeed, sounding) { musicSeed = tv.roxy.tv.ui.phone.music.seedShown(musicSeed, coverSeed, sounding) }
    // The shows side's controls wear that colour too while the music's bar is on the screen, and Roxy's blue while it is
    // not: decided here for every page (ShowsLook.kt), never by a page.
    val showsLook = rememberShowsLook(musicSeed, anyBar)
    val openKept = remember(side) { { navs.getValue(Side.Music).navigate(Route.MusicKept) { launchSingleTop = true } } }
    // The music's places a head's arrow, a card or a button leads to (MusicPlace), and its search from a tab's head.
    val libraryAsks = remember { mutableStateOf<tv.roxy.tv.ui.phone.music.LibrarySection?>(null) }
    // Words the library's search found nothing for, on their way to Discover's.
    val discoverAsks = remember { mutableStateOf<String?>(null) }
    // A genre pressed on a manga's page, on its way to the search of that side's Home.
    val mangaAsks = remember { mutableStateOf<String?>(null) }
    val musicGo = remember(navs) {
        { place: tv.roxy.tv.ui.phone.music.MusicPlace ->
            val pages = navs.getValue(Side.Music)
            fun page(route: Any) = pages.navigate(route) { launchSingleTop = true }
            when (place) {
                tv.roxy.tv.ui.phone.music.MusicPlace.Stats -> page(Route.MusicStats)
                tv.roxy.tv.ui.phone.music.MusicPlace.Wrapped -> page(Route.MusicWrapped)
                tv.roxy.tv.ui.phone.music.MusicPlace.History -> page(Route.MusicHistory)
                tv.roxy.tv.ui.phone.music.MusicPlace.MostPlayed -> page(Route.MusicSongs("plays"))
                tv.roxy.tv.ui.phone.music.MusicPlace.Added -> page(Route.MusicSongs("added"))
                tv.roxy.tv.ui.phone.music.MusicPlace.Liked -> page(Route.MusicLiked)
                tv.roxy.tv.ui.phone.music.MusicPlace.Kept -> page(Route.MusicKept)
                tv.roxy.tv.ui.phone.music.MusicPlace.Playlists -> pages.openTab(Tab.MusicPlaylists, Side.Music)
                tv.roxy.tv.ui.phone.music.MusicPlace.Albums -> { libraryAsks.value = tv.roxy.tv.ui.phone.music.LibrarySection.Albums; pages.openTab(Tab.MusicLibrary, Side.Music) }
                tv.roxy.tv.ui.phone.music.MusicPlace.Artists -> { libraryAsks.value = tv.roxy.tv.ui.phone.music.LibrarySection.Artists; pages.openTab(Tab.MusicLibrary, Side.Music) }
                tv.roxy.tv.ui.phone.music.MusicPlace.Discover -> page(Route.MusicDiscover())
            }
        }
    }
    val musicSearch = remember(navs) { { navs.getValue(Side.Music).openTab(Tab.MusicSearch, Side.Music) } }
    LaunchedEffect(musicGoTo) {
        val to = musicGoTo ?: return@LaunchedEffect
        playerOpen = false
        goToSide(Side.Music)
        val pages = navs.getValue(Side.Music)
        pages.currentBackStackEntryFlow.first()
        pages.openPage(app, to, onTop = true)
        musicGoTo = null
    }
    LaunchedEffect(dock.isOpen) { if (dock.isOpen) { playerOpen = false; listenOpen = false; sheet.close(); names.close() } }
    // At every opening, and when a docked video is brought back to the front: music asked for before that and still on its way does not end it.
    LaunchedEffect(dock.request?.key, dock.mini) { if (dock.isOpen && !dock.mini) { music.giveWay(); app.listen.player.pause() } }
    LaunchedEffect(nowPlaying.playing) { if (nowPlaying.playing && dock.isOpen) dock.close() }
    LaunchedEffect(listenNow.playing) { if (listenNow.playing && dock.isOpen) dock.close() }
    LaunchedEffect(nowPlaying.active) { if (!nowPlaying.active) playerOpen = false }
    LaunchedEffect(listenNow.active) { if (!listenNow.active) listenOpen = false }
    // The shapes of the song that plays and of the one after it are read now, so the player's line is there when it is opened and when the song changes.
    LaunchedEffect(music) { tv.roxy.tv.ui.phone.music.readShapesAhead(music.now, music.queue) { app.api.music.waveform(it) } }
    // The music's bar lies on the bottom bar, and so does a remote's while one is chosen: the tab pages end above them.
    // What is known before anything is drawn, or what the bars measured when they are taller than that (the remote's bar).
    var barsHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    // On a tablet the tabs are a rail at the side (TabRail), and only those bars are at the foot.
    val rail = railWidth()
    val bottomInset = maxOf(
        (if (rail > 0.dp) 0.dp else BarHeight) + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + (if (anyBar) MusicBarHeight else 0.dp),
        with(density) { barsHeight.toDp() },
    )
    val offlineNav = remember(nav) {
        OfflineNav(
            downloads = { nav.navigate(Route.Downloads) { launchSingleTop = true } },
            title = { nav.navigate(Route.DownloadedTitle(it)) },
        )
    }

    // The tapped item goes into the cache first, so the page can paint its header from it
    // while it slides in.
    fun openSeries(item: Item) { app.items.put(item); nav.openPage(app, Route.Series(item.id, item.title)) }
    fun openMovie(item: Item) { app.items.put(item); nav.openPage(app, Route.Movie(item.id, item.title)) }
    // Every play on the phone (hero, Resume pill, downloads, episode rows, "Play on" from
    // another device) lands in the player.
    fun openEpisode(item: Item, fromStart: Boolean = false, startMs: Long? = null) {
        // The player already plays it (its own row or the page's Resume tapped under the
        // docked player, "Play on" for the same item): that player seeks, carries on and
        // comes to the front. Another player in its place started the episode again from
        // the place last sent to the server, seconds back; and while a "Play on" answer
        // waited on the old one, which matched at once and was then destroyed, the sender
        // was left without an answer until it timed out.
        val player = app.remote.activePlayer?.takeIf { !it.destroyed && dock.isOpen }
        val same = player?.let { tv.roxy.tv.ui.samePlayer(it.itemId, item.id, fromStart, startMs) }
        if (player != null && same != null) {
            timber.log.Timber.i("play request for the item already playing here: %s", same.seekToSec?.let { "jump to ${it}s" } ?: "resume it")
            same.seekToSec?.let { player.remoteSeekTo(it) }
            player.remotePause(false)
            dock.expand()
            return
        }
        app.items.put(item)
        dock.open(item.id, item.title, fromStart, startMs)
    }
    DisposableEffect(nav, dock) {
        app.openPlayerPage = { item, fromStart, startMs -> openEpisode(item, fromStart, startMs) }
        app.openArrSettings = { nav.navigate(Route.ArrSettings) }
        app.openTitleAdmin = { item, action ->
            if (action == "identify") nav.navigate(Route.Identify(item.id, item.title, if (item.isMovie) "movie" else "series"))
            else nav.navigate(Route.EditMetadata(item.id, item.title))
        }
        onDispose { app.openPlayerPage = null; app.openArrSettings = null; app.openTitleAdmin = null }
    }

    // The themes (music/Themes.kt): chosen in the player's menu, read against the calendar now.
    val themeBehind by app.prefs.musicThemeBehind.collectAsStateWithLifecycle()
    val themeOver by app.prefs.musicThemeOver.collectAsStateWithLifecycle()
    val calendarNow = tv.roxy.tv.ui.phone.music.rememberCalendarNow()
    // The theme behind the pages is not drawn while the open player or a video lies over them (six-area audit L1).
    val themes = tv.roxy.tv.ui.phone.music.ThemeChoice(themeBehind, themeOver, calendarNow, covered = (playerOpen && musicBar) || (listenOpen && listenBar) || dock.isOpen)
    val themeFields = remember { tv.roxy.tv.ui.phone.music.ThemeFields() }
    // A season the calendar brings is said once, a little after the app opens, with a way to turn it off.
    LaunchedEffect(themeBehind, themeOver, calendarNow) {
        val occasion = tv.roxy.tv.music.Themes.toAnnounce(themeBehind, themeOver, calendarNow, app.prefs.musicThemesAnnounced.value) ?: return@LaunchedEffect
        kotlinx.coroutines.delay(8_000)
        app.prefs.setMusicThemesAnnounced(app.prefs.musicThemesAnnounced.value + occasion)
        toast.show("${tv.roxy.tv.music.Themes.nameOf(tv.roxy.tv.music.Themes.season(calendarNow))} theme for the season", tv.roxy.tv.ui.phone.music.ToastAction("Turn off") {
            scope.launch {
                if (app.prefs.musicThemeBehind.value == tv.roxy.tv.music.Themes.AUTO) app.prefs.setMusicThemeBehind(tv.roxy.tv.music.Themes.NONE)
                if (app.prefs.musicThemeOver.value == tv.roxy.tv.music.Themes.AUTO) app.prefs.setMusicThemeOver(tv.roxy.tv.music.Themes.NONE)
            }
        })
    }

    PhoneTheme {
        androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalTheme provides themes, tv.roxy.tv.ui.phone.music.LocalThemeFields provides themeFields, tv.roxy.tv.ui.phone.music.LocalMusicPlaying provides nowPlaying.playing, LocalOfflineNav provides offlineNav, LocalSideSwitch provides sideSwitch, tv.roxy.tv.ui.phone.music.LocalPlayer provides hands, tv.roxy.tv.ui.phone.music.LocalNowPlaying provides nowPlaying, tv.roxy.tv.ui.phone.music.LocalSheet provides sheet, tv.roxy.tv.ui.phone.music.LocalHearts provides app.hearts, tv.roxy.tv.ui.phone.music.LocalMenus provides menus, tv.roxy.tv.ui.phone.music.LocalToast provides toast, tv.roxy.tv.ui.phone.music.LocalNames provides names, tv.roxy.tv.ui.phone.music.LocalKeptIds provides keptIds, tv.roxy.tv.ui.phone.music.LocalOpenKept provides openKept, tv.roxy.tv.ui.phone.music.LocalMusicSeed provides musicSeed,
            tv.roxy.tv.ui.phone.music.LocalMusicGoTo provides musicGo, tv.roxy.tv.ui.phone.music.LocalMusicSearch provides musicSearch, tv.roxy.tv.ui.phone.music.LocalLibraryAsk provides libraryAsks,
            tv.roxy.tv.ui.phone.music.LocalDiscover provides discover,
            tv.roxy.tv.ui.phone.listen.LocalListen provides listenHands, tv.roxy.tv.ui.phone.listen.LocalListenNow provides listenNow,
            tv.roxy.tv.ui.phone.listen.LocalListenLine provides listenLined, tv.roxy.tv.ui.phone.listen.LocalListenKept provides listenCopies,
            LocalBarsInset provides if (barTab != null) bottomInset else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            tv.roxy.tv.ui.theme.LocalShowsAccent provides showsAccentOf(showsLook), tv.roxy.tv.ui.phone.music.LocalMusicLook provides showsLook,
        ) {
        Box(modifier = Modifier.fillMaxSize().background(RoxyColors.background)) {
            val update by app.updates.state.collectAsStateWithLifecycle()
            val updateDot = updateWaiting(update)
            val profileName = session.profileName.ifEmpty { session.userName }
            val avatarUrl = session.profileId?.takeIf { session.profileHasAvatar }?.let { app.api.profileAvatarUrl(it, widthPx(22.dp) * 3, session.profileAvatarKey.ifEmpty { session.profileAvatarVersion.toString() }) }
            val select = { tab: Tab ->
                when {
                    // On a page opened from this tab: back to the tab itself.
                    currentTab == null && tab == barTab -> { nav.popBackStack(tab.route, inclusive = false); Unit }
                    else -> when (tabTap(currentTab, tab)) {
                        TabTap.Stay -> Unit
                        TabTap.ReloadHome -> { homeRetaps.tryEmit(Unit); Unit }
                        TabTap.Go -> nav.openTab(tab, side)
                    }
                }
            }
            // A tablet's tabs, under the pages: a page pushed over them covers them as it slides in.
            if (rail > 0.dp) tv.roxy.tv.ui.phone.music.MusicColors {
                TabRail(side, barTab ?: rememberTabUnder(nav, side), covered = barTab == null, profileName, avatarUrl, homeReloading = homeReloading, updateDot = updateDot, look = railLook(side, anyBar), onSelect = select)
            }
            // The pages of the side the app is on. Every page there is can be reached on either
            // side (Account leads to the server's settings, a docked video to its title's page),
            // so both sides are given the same pages and differ in where they start.
            SidePages(side, navs, modifier = Modifier.fillMaxSize()) { shown, pagesOf ->
            NavHost(
                pagesOf, startDestination = shown.home.route, modifier = Modifier.fillMaxSize(),
                // Tab to tab: a short fade. Pushing a page (series, movie, search, details):
                // it slides in from the right over the page beneath, which stays put, like
                // Crunchyroll. Back slides it out to the right again. The predictive back
                // gesture gets the same slide explicitly, otherwise Navigation's default
                // shrinks the page while the finger moves.
                enterTransition = { if (tabToTab()) fadeIn(tween(160)) else slideInHorizontally(pushSpec()) { it } },
                exitTransition = { if (tabToTab()) fadeOut(tween(160)) else ExitTransition.KeepUntilTransitionsFinished },
                popEnterTransition = { if (tabToTab()) fadeIn(tween(160)) else EnterTransition.None },
                popExitTransition = { if (tabToTab()) fadeOut(tween(160)) else slideOutHorizontally(pushSpec()) { it } },
                predictivePopEnterTransition = { _ -> EnterTransition.None },
                predictivePopExitTransition = { _ -> slideOutHorizontally(pushSpec()) { it } },
            ) {
                composable<Route.Home> {
                    TabPage {
                        PhoneHome(
                            onOpenSeries = { openSeries(it) },
                            onOpenMovie = { openMovie(it) },
                            onSearch = { nav.navigate(Route.Search) },
                            onDownloads = { nav.navigate(Route.Downloads) },
                            onOpenDownloadedTitle = { nav.navigate(Route.DownloadedTitle(it)) },
                            onUnauthorized = onUnauthorized,
                            bottomInset = bottomInset,
                            retaps = homeRetaps,
                            onReloadingByTab = { homeReloading = it },
                            onOpenDiscover = { nav.openTab(Tab.Discover, Side.Video) },
                            onOpenLibrarySettings = { nav.navigate(Route.LibrarySettings) },
                            onAddFolder = { nav.navigate(Route.AddMediaFolder) },
                        )
                    }
                }
                composable<Route.Downloads> {
                    SharedPage(shown) {
                        PhoneDownloads(
                            onBack = { nav.popBackStack() },
                            onOpenTitle = { nav.navigate(Route.DownloadedTitle(it)) },
                            onBrowse = { nav.openTab(Tab.Browse, Side.Video) },
                        )
                    }
                }
                composable<Route.DownloadedTitle> { e ->
                    Page {
                        PhoneDownloadedTitle(
                            titleId = e.toRoute<Route.DownloadedTitle>().id, onBack = { nav.popBackStack() },
                            onOpenFull = { t -> if (t.isMovie) openMovie(t) else openSeries(t) },
                        )
                    }
                }
                composable<Route.Discover> {
                    TabPage {
                        PhoneDiscover(onOpen = { nav.openPage(app, Route.DiscoverDetail(it.type, it.tmdbId)) }, bottomInset = bottomInset, asked = discoverAsks.value, onAsked = { discoverAsks.value = null })
                    }
                }
                composable<Route.DiscoverDetail> { e ->
                    Page {
                        val r = e.toRoute<Route.DiscoverDetail>()
                        PhoneDiscoverDetail(
                            type = r.type, tmdbId = r.tmdbId,
                            onBack = { nav.popBackStack() },
                            onOpenSeries = { id, title -> nav.openPage(app, Route.Series(id, title)) }, // Discover has no library item to seed from
                            onOpenMovie = { id, title -> nav.openPage(app, Route.Movie(id, title)) },
                            onMoreDetails = { title -> nav.navigate(Route.DiscoverMoreDetails(r.type, r.tmdbId, title)) },
                            onOpenPerson = { c -> nav.navigate(Route.Person(c.tmdbId, c.name)) },
                            onOpenDiscover = { t, id -> nav.openPage(app, Route.DiscoverDetail(t, id)) },
                        )
                    }
                }
                composable<Route.DiscoverMoreDetails> { e ->
                    Page {
                        val r = e.toRoute<Route.DiscoverMoreDetails>()
                        PhoneDetails(itemId = "", fallbackTitle = r.title, onBack = { nav.popBackStack() }, discover = r.type to r.tmdbId,
                            onOpenPerson = { c -> nav.navigate(Route.Person(c.tmdbId, c.name)) })
                    }
                }
                composable<Route.Watchlist> {
                    TabPage {
                        PhoneWatchlist(
                            onOpenSeries = { openSeries(it) }, onOpenMovie = { openMovie(it) }, bottomInset = bottomInset, onSearch = { nav.navigate(Route.Search) },
                            onOpenDownloadedTitle = { nav.navigate(Route.DownloadedTitle(it)) },
                            onBrowse = { nav.openTab(Tab.Browse, Side.Video) },
                        )
                    }
                }
                composable<Route.Browse> {
                    TabPage {
                        PhoneBrowse(onOpenSeries = { openSeries(it) }, onOpenMovie = { openMovie(it) }, onSearch = { nav.navigate(Route.Search) }, bottomInset = bottomInset)
                    }
                }
                composable<Route.MusicHome> {
                    TabPage {
                        tv.roxy.tv.ui.phone.music.MusicHomePage(
                            bottomInset = bottomInset,
                            onOpenAlbum = { nav.openPage(app, Route.MusicAlbum(it.id)) }, onOpenArtist = { nav.openPage(app, Route.MusicArtist(it.id)) },
                            onOpenPlaylist = { nav.openPage(app, Route.MusicPlaylist(it.id)) },
                        )
                    }
                }
                composable<Route.MangaHome> {
                    TabPage {
                        tv.roxy.tv.ui.phone.manga.MangaHomePage(
                            bottomInset, asked = mangaAsks.value, onAsked = { mangaAsks.value = null },
                            onOpenSeries = { nav.openPage(app, Route.MangaSeries(it.id, it.title)) }, onRead = { nav.openPage(app, Route.MangaReader(it)) },
                        )
                    }
                }
                composable<Route.MangaSeries> { e ->
                    Page {
                        val r = e.toRoute<Route.MangaSeries>()
                        tv.roxy.tv.ui.phone.manga.MangaSeriesView(
                            r.id, r.title, onBack = { nav.popBackStack() }, onRead = { nav.openPage(app, Route.MangaReader(it)) },
                            onOpenAnime = { nav.openPage(app, if (it.type == "movie") Route.Movie(it.id, it.title) else Route.Series(it.id, it.title)) },
                            onGenre = { mangaAsks.value = it; if (!nav.popBackStack(Route.MangaHome, inclusive = false)) nav.navigate(Route.MangaHome) },
                        )
                    }
                }
                composable<Route.MangaReader> { e ->
                    Page {
                        tv.roxy.tv.ui.phone.manga.MangaReaderPage(
                            e.toRoute<Route.MangaReader>().volumeId, onBack = { nav.popBackStack() },
                            onSeries = { id -> if (nav.previousBackStackEntry?.destination?.hasRoute<Route.MangaSeries>() == true) nav.popBackStack() else nav.navigate(Route.MangaSeries(id)) { popUpTo<Route.MangaReader> { inclusive = true } } },
                        )
                    }
                }
                composable<Route.ListenHome> {
                    TabPage {
                        tv.roxy.tv.ui.phone.listen.ListenHomePage(
                            bottomInset, onFind = { nav.openTab(Tab.ListenFind, Side.Listen) }, onAddress = { names.show(tv.roxy.tv.ui.phone.listen.addressAsk(app, "", listenHands.openShow)) },
                            onLibrary = { listenAsks.value = it; nav.openTab(Tab.ListenLibrary, Side.Listen) },
                        )
                    }
                }
                composable<Route.ListenNext> {
                    TabPage { tv.roxy.tv.ui.phone.listen.ListenNextPage(bottomInset, onHome = { nav.openTab(Tab.ListenHome, Side.Listen) }) }
                }
                composable<Route.ListenLibrary> {
                    TabPage { tv.roxy.tv.ui.phone.listen.ListenLibraryPage(bottomInset, asked = listenAsks.value, onAsked = { listenAsks.value = null }, onFind = { nav.openTab(Tab.ListenFind, Side.Listen) }) }
                }
                composable<Route.ListenFind> {
                    TabPage { tv.roxy.tv.ui.phone.listen.ListenFindPage(bottomInset, onAddress = { names.show(tv.roxy.tv.ui.phone.listen.addressAsk(app, it, listenHands.openShow)) }) }
                }
                composable<Route.ListenShow> { e ->
                    TabPage(shown == Side.Listen) { tv.roxy.tv.ui.phone.listen.ListenShowView(e.toRoute<Route.ListenShow>().id, onBack = { nav.popBackStack() }) }
                }
                composable<Route.ListenItem> { e ->
                    TabPage(shown == Side.Listen) { tv.roxy.tv.ui.phone.listen.ListenItemView(e.toRoute<Route.ListenItem>().id, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicPlaylists> {
                    TabPage { tv.roxy.tv.ui.phone.music.MusicPlaylistsPage(bottomInset, onOpenPlaylist = { nav.openPage(app, Route.MusicPlaylist(it.id)) }, onOpenLiked = { nav.navigate(Route.MusicLiked) }) }
                }
                composable<Route.MusicPlaylist> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicPlaylistPage(e.toRoute<Route.MusicPlaylist>().id, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicLiked> {
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicLikedPage(bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicKept> {
                    TabPage(shown == Side.Music) {
                        tv.roxy.tv.ui.phone.music.MusicKeptPage(bottomInset, onBack = { nav.popBackStack() }, onOpenGroup = { g ->
                            val id = tv.roxy.tv.music.groupId(g.key)
                            when (tv.roxy.tv.music.groupKind(g.key)) {
                                tv.roxy.tv.music.GROUP_ALBUM -> nav.openPage(app, Route.MusicAlbum(id))
                                tv.roxy.tv.music.GROUP_PLAYLIST -> nav.openPage(app, Route.MusicPlaylist(id))
                                tv.roxy.tv.music.GROUP_LIKED -> nav.navigate(Route.MusicLiked)
                            }
                        })
                    }
                }
                composable<Route.MusicStats> {
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicStatsPage(bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicWrapped> {
                    Page { tv.roxy.tv.ui.phone.music.MusicWrappedPage(bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicHistory> {
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicHistoryPage(bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicSongs> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicSongsPage(e.toRoute<Route.MusicSongs>().what, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicDiscover> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicDiscoverPage(e.toRoute<Route.MusicDiscover>().row.ifEmpty { null }, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicDiscoverArtist> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicDiscoverArtistPage(e.toRoute<Route.MusicDiscoverArtist>().ref, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicDiscoverAlbum> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicDiscoverAlbumPage(e.toRoute<Route.MusicDiscoverAlbum>().ref, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicDiscoverLike> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicDiscoverLikePage(e.toRoute<Route.MusicDiscoverLike>().ref, bottomInset, onBack = { nav.popBackStack() }) }
                }
                composable<Route.MusicSearch> {
                    TabPage {
                        tv.roxy.tv.ui.phone.music.MusicSearchPage(
                            bottomInset,
                            onOpenAlbum = { nav.openPage(app, Route.MusicAlbum(it.id)) }, onOpenArtist = { nav.openPage(app, Route.MusicArtist(it.id)) },
                        )
                    }
                }
                composable<Route.MusicLibrary> {
                    TabPage {
                        tv.roxy.tv.ui.phone.music.MusicLibraryPage(
                            bottomInset = bottomInset,
                            onOpenAlbum = { nav.openPage(app, Route.MusicAlbum(it.id)) }, onOpenArtist = { nav.openPage(app, Route.MusicArtist(it.id)) },
                            onOpenGenre = { nav.navigate(Route.MusicGenre(it.name)) },
                        )
                    }
                }
                composable<Route.MusicAlbum> { e ->
                    TabPage(shown == Side.Music) {
                        tv.roxy.tv.ui.phone.music.MusicAlbumPage(
                            e.toRoute<Route.MusicAlbum>().id, bottomInset, onBack = { nav.popBackStack() },
                            onOpenArtist = { id, _ -> nav.openPage(app, Route.MusicArtist(id)) },
                        )
                    }
                }
                composable<Route.MusicArtist> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicArtistPage(e.toRoute<Route.MusicArtist>().id, bottomInset, onBack = { nav.popBackStack() }, onOpenAlbum = { nav.openPage(app, Route.MusicAlbum(it.id)) }) }
                }
                composable<Route.MusicGenre> { e ->
                    TabPage(shown == Side.Music) { tv.roxy.tv.ui.phone.music.MusicGenrePage(e.toRoute<Route.MusicGenre>().name, bottomInset, onBack = { nav.popBackStack() }, onOpenAlbum = { nav.openPage(app, Route.MusicAlbum(it.id)) }) }
                }
                composable<Route.Account> {
                    BesideRail { SharedPage(shown) {
                        PhoneAccount(bottomInset = bottomInset, onOpenDownloads = { nav.navigate(Route.Downloads) }, onLinkTv = { nav.navigate(Route.LinkTv()) }, onOpenArrSettings = { nav.navigate(Route.ArrSettings) }, onOpenFanart = { nav.navigate(Route.FanartSettings) }, onOpenTranscoding = { nav.navigate(Route.TranscodingSettings) }, onOpenWebhooks = { nav.navigate(Route.Webhooks) }, onOpenAddresses = { nav.navigate(Route.ServerAddresses) }, onOpenLegal = { nav.navigate(Route.Legal(it)) }, onOpenLibrary = { nav.navigate(Route.LibrarySettings) }, onChangePassword = { nav.navigate(Route.ChangePassword) }, onOpenUsers = { nav.navigate(Route.Users) }, onOpenRequests = { nav.navigate(Route.AdminRequests) }, onOpenListeningHistory = { nav.navigate(Route.ListeningHistory) })
                    } }
                }
                composable<Route.ArrSettings> {
                    SharedPage(shown) {
                        PhoneArrSettings(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.LibrarySettings> {
                    SharedPage(shown) {
                        PhoneLibrarySettings(
                            onBack = { nav.popBackStack() },
                            onIdentify = { t -> nav.navigate(Route.Identify(t.id, t.title, t.type)) },
                            onEdit = { t -> nav.navigate(Route.EditMetadata(t.id, t.title)) },
                            onOpen = { t -> if (t.type == "movie") nav.openPage(app, Route.Movie(t.id, t.title)) else nav.openPage(app, Route.Series(t.id, t.title)) },
                            onPickTitles = { nav.navigate(Route.LibraryRefreshPick) },
                            onAddFolder = { nav.navigate(Route.AddMediaFolder) },
                        )
                    }
                }
                composable<Route.AdminRequests> {
                    SharedPage(shown) { PhoneRequests(onBack = { nav.popBackStack() }, onOpen = { type, id -> nav.openPage(app, Route.DiscoverDetail(type, id)) }) }
                }
                composable<Route.Users> {
                    SharedPage(shown) { PhoneUsers(onBack = { nav.popBackStack() }) }
                }
                composable<Route.ChangePassword> {
                    SharedPage(shown) { PhoneChangePassword(onBack = { nav.popBackStack() }) }
                }
                composable<Route.LinkTv> { entry ->
                    val r = entry.toRoute<Route.LinkTv>()
                    SharedPage(shown) { PhoneLinkTv(onBack = { nav.popBackStack() }, initialCode = r.code) }
                }
                composable<Route.AddMediaFolder> {
                    SharedPage(shown) { PhoneAddFolder(onBack = { nav.popBackStack() }) }
                }
                composable<Route.LibraryRefreshPick> {
                    SharedPage(shown) { PhoneRefreshPicker(onBack = { nav.popBackStack() }) }
                }
                composable<Route.Identify> { e ->
                    SharedPage(shown) {
                        val r = e.toRoute<Route.Identify>()
                        PhoneIdentify(itemId = r.id, title = r.title, type = r.type, onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.EditMetadata> { e ->
                    SharedPage(shown) {
                        val r = e.toRoute<Route.EditMetadata>()
                        PhoneEditMetadata(itemId = r.id, fallbackTitle = r.title, onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.TranscodingSettings> {
                    SharedPage(shown) {
                        PhoneTranscodingSettings(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.FanartSettings> {
                    SharedPage(shown) {
                        PhoneFanartSettings(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.ServerAddresses> {
                    SharedPage(shown) {
                        PhoneServerAddresses(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.Webhooks> {
                    SharedPage(shown) {
                        PhoneWebhooks(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.ListeningHistory> {
                    SharedPage(shown) {
                        PhoneListeningHistory(onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.Legal> { e ->
                    SharedPage(shown) {
                        PhoneLegal(doc = e.toRoute<Route.Legal>().doc, onBack = { nav.popBackStack() })
                    }
                }
                composable<Route.Search> {
                    Page {
                        PhoneSearch(
                            onBack = { nav.popBackStack() }, onOpenSeries = { openSeries(it) }, onOpenMovie = { openMovie(it) }, onOpenEpisode = { openEpisode(it) },
                            onDiscover = { words -> discoverAsks.value = words; nav.openTab(Tab.Discover, Side.Video, asLeft = false) },
                        )
                    }
                }
                composable<Route.Series> { e ->
                    Page {
                        val r = e.toRoute<Route.Series>()
                        PhoneSeries(
                            seriesId = r.id, fallbackTitle = r.title,
                            onBack = { nav.popBackStack() },
                            onOpenMovie = { openMovie(it) },
                            onOpenSeries = { openSeries(it) },
                            onOpenDetails = { nav.navigate(Route.Details(it.id, it.title)) },
                            onOpenEpisode = { openEpisode(it) },
                            onOpenDiscover = { nav.openPage(app, Route.DiscoverDetail(it.type, it.tmdbId)) },
                        )
                    }
                }
                composable<Route.Episode> { e ->
                    // The player was a page here once. A stack of pages kept from then (the app
                    // was updated with the player open) may still name one: it opens the
                    // player where it now lives and takes itself off the stack.
                    val r = e.toRoute<Route.Episode>()
                    LaunchedEffect(Unit) {
                        dock.open(r.id, r.title, r.fromStart, r.startMs.takeIf { it >= 0 })
                        nav.popBackStack()
                    }
                    Page { }
                }
                composable<Route.Movie> { e ->
                    Page {
                        val r = e.toRoute<Route.Movie>()
                        PhoneMovie(movieId = r.id, fallbackTitle = r.title, onBack = { nav.popBackStack() }, onOpenSeries = { openSeries(it) }, onOpenDetails = { nav.navigate(Route.Details(it.id, it.title)) }, onOpenMovie = { openMovie(it) }, onOpenDiscover = { nav.openPage(app, Route.DiscoverDetail(it.type, it.tmdbId)) })
                    }
                }
                composable<Route.Details> { e ->
                    Page {
                        val r = e.toRoute<Route.Details>()
                        PhoneDetails(itemId = r.id, fallbackTitle = r.title, onBack = { nav.popBackStack() }, onOpenPerson = { nav.navigate(Route.Person(it.tmdbId, it.name)) })
                    }
                }
                composable<Route.Person> { e ->
                    Page {
                        val r = e.toRoute<Route.Person>()
                        PhonePerson(
                            tmdbId = r.tmdbId, fallbackName = r.name, onBack = { nav.popBackStack() },
                            onOpenLibrary = { c -> val id = c.libraryItemId ?: return@PhonePerson; if (c.isMovie) nav.openPage(app, Route.Movie(id, c.title)) else nav.openPage(app, Route.Series(id, c.title)) },
                            onOpenDiscover = { c -> nav.openPage(app, Route.DiscoverDetail(c.type, c.tmdbId)) },
                        )
                    }
                }
            }
            }
            // Back on the app's first page leaves the app, and the player with it. With a video
            // playing in the docked player that is what the Home gesture is too: the video goes
            // on in the floating window, instead of ending because Back was pressed once too often.
            BackHandler(enabled = dock.isOpen && dock.mini && entry != null && nav.previousBackStackEntry == null && linkActivity?.pipSupported == true && linkActivity.pipArmed) {
                linkActivity?.enterPip()
            }
            // How much of the screen's foot the bottom bar (and the bars on it) takes: the
            // docked player rests above it. Pages without the bar give it the screen's foot,
            // and it glides between the two.
            val dockStart = androidx.compose.animation.core.animateIntAsState(if (barTab != null) with(density) { rail.roundToPx() } else 0, tween(200), label = "dock start")
            val dockFoot = androidx.compose.animation.core.animateIntAsState(if (barTab != null) barsHeight else 0, tween(200), label = "dock foot")
            // The server away and an update offered are said in passing and marked in the tabs' heads and
            // on the Account tab (Notices.kt), not by strips of their own on the bottom bar.
            ShellNotices(toast)
            if (barTab != null) {
                // Every touch on the bars is theirs (takesTouches): on their margins and the strip over the system's bar a
                // press went through to the row scrolled under them, and played a song (Drew 2026-12-16, the music's Library).
                Column(modifier = Modifier.align(Alignment.BottomCenter).padding(start = rail).onSizeChanged { barsHeight = it.height }.takesTouches()) {
                    RemoteBar(atFoot = rail > 0.dp && !anyBar)
                    if (musicBar) tv.roxy.tv.ui.phone.music.MusicColors {
                        // On the page of the side it is on: the shows' black there, the music's own page on the music's side.
                        val ground = tv.roxy.tv.ui.phone.music.musicBarGround(side, tv.roxy.tv.ui.phone.music.LocalMusicLook.current)
                        tv.roxy.tv.ui.phone.music.MusicBar(nowPlaying, hands, note = musicNote, onDismiss = { if (music.putAway()) toast.show("Music closed", tv.roxy.tv.ui.phone.music.ToastAction("Undo") { music.bringBack() }) }, ground = ground, onOpen = { playerOpen = true })
                        if (rail > 0.dp) Box(modifier = Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars).background(ground))
                    }
                    if (listenBar) tv.roxy.tv.ui.phone.music.MusicColors {
                        val ground = tv.roxy.tv.ui.phone.music.musicBarGround(side, tv.roxy.tv.ui.phone.music.LocalMusicLook.current)
                        tv.roxy.tv.ui.phone.listen.ListenBar(
                            listenNow, ground, onOpen = { listenOpen = true },
                            onDismiss = { app.listen.player.close().let { back -> toast.show("Stopped. Your place is kept.", tv.roxy.tv.ui.phone.music.ToastAction("Undo", back)) } },
                        )
                        if (rail > 0.dp) Box(modifier = Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars).background(ground))
                    }
                    // On a tablet the tabs are at the side: what stands here is the last thing over the system's bar.
                    if (rail > 0.dp) Unit
                    // Each side has its own bar: the shows' grey one, and the music's in the music's colours.
                    else if (side == Side.Music) tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.MusicBottomBar(side.tabs, barTab, profileName, avatarUrl, updateDot = updateDot, onSelect = select) }
                    // The shows' own bar: grey with Roxy's blue. While the music's bar lies on it, it wears the music's colours, so the two are one piece
                    // (the owner's word, after seeing both: "i liked the bottom bar following the song").
                    else if (anyBar) tv.roxy.tv.ui.phone.music.MusicColors {
                        BottomBar(current = barTab, homeReloading = homeReloading, profileName = profileName, avatarUrl = avatarUrl, updateDot = updateDot, onSelect = select, look = tv.roxy.tv.ui.phone.music.LocalMusicLook.current, tabs = side.tabs)
                    }
                    else BottomBar(
                        current = barTab,
                        tabs = side.tabs,
                        homeReloading = homeReloading,
                        profileName = profileName,
                        avatarUrl = avatarUrl,
                        updateDot = updateDot,
                        onSelect = select,
                    )
                }
            }
            // A picture of the listener's own for the player's background: Android's photo picker (no permission), kept on the phone only.
            val pickBackdrop = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri != null) {
                    scope.launch {
                        if (tv.roxy.tv.music.BackdropPicture.take(app, uri)) app.prefs.setMusicBackdrop(tv.roxy.tv.ui.phone.music.IMAGE)
                        else toast.show("That picture could not be read")
                    }
                }
            }
            // The music's now-playing page lies over the pages and the bar; Back puts it away.
            if (playerOpen && musicBar) {
                BackHandler { playerOpen = false }
                // The queue is read only while the page that can show it is open.
                val queue by music.queue.collectAsStateWithLifecycle()
                val levelling by app.prefs.musicLevelling.collectAsStateWithLifecycle()
                val autoplay by app.prefs.musicAutoplay.collectAsStateWithLifecycle()
                val mobileQuality by app.prefs.musicMobileQuality.collectAsStateWithLifecycle()
                val backdrop by app.prefs.musicBackdrop.collectAsStateWithLifecycle()
                val backdropMoves by app.prefs.musicBackdropMoves.collectAsStateWithLifecycle()
                val visualisers by app.prefs.musicVisualisers.collectAsStateWithLifecycle()
                // A change from the list shows the list again with it, so several can be ticked in a row.
                fun showVisualisers(choice: tv.roxy.tv.ui.phone.music.VisualiserChoice) {
                    sheet.show(tv.roxy.tv.ui.phone.music.visualiserChoices(choice) { next -> scope.launch { app.prefs.setMusicVisualisers(next.on) }; showVisualisers(next) })
                }
                val playback = listOf(
                    tv.roxy.tv.ui.phone.music.levellingEntry(levelling) {
                        sheet.show(tv.roxy.tv.ui.phone.music.levellingChoices(levelling) { scope.launch { app.prefs.setMusicLevelling(it) } })
                    },
                    tv.roxy.tv.ui.phone.music.mobileQualityEntry(mobileQuality) {
                        sheet.show(tv.roxy.tv.ui.phone.music.mobileQualityChoices(mobileQuality) { scope.launch { app.prefs.setMusicMobileQuality(it) } })
                    },
                    tv.roxy.tv.ui.phone.music.autoplayEntry(autoplay) { scope.launch { app.prefs.setMusicAutoplay(it) } },
                    tv.roxy.tv.ui.phone.music.backdropEntry(backdrop) {
                        sheet.show(
                            tv.roxy.tv.ui.phone.music.backdropChoices(
                                backdrop, tv.roxy.tv.music.BackdropPicture.has(app),
                                set = { scope.launch { app.prefs.setMusicBackdrop(it) } },
                                pickPicture = { pickBackdrop.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            ),
                        )
                    },
                ) + (if (backdrop != "off") listOf(tv.roxy.tv.ui.phone.music.backdropMovesEntry(backdropMoves) { scope.launch { app.prefs.setMusicBackdropMoves(it) } }) else emptyList()) +
                    tv.roxy.tv.ui.phone.music.visualiserEntry(tv.roxy.tv.ui.phone.music.VisualiserChoice(visualisers)) { showVisualisers(tv.roxy.tv.ui.phone.music.VisualiserChoice(visualisers)) } +
                    tv.roxy.tv.ui.phone.music.themeEntry(themeBehind, calendarNow, over = false) { sheet.show(tv.roxy.tv.ui.phone.music.themeChoices(themeBehind, over = false) { scope.launch { app.prefs.setMusicThemeBehind(it) } }) } +
                    tv.roxy.tv.ui.phone.music.themeEntry(themeOver, calendarNow, over = true) { sheet.show(tv.roxy.tv.ui.phone.music.themeChoices(themeOver, over = true) { scope.launch { app.prefs.setMusicThemeOver(it) } }) }
                androidx.compose.runtime.CompositionLocalProvider(
                    tv.roxy.tv.ui.phone.music.LocalBackdrop provides tv.roxy.tv.ui.phone.music.BackdropChoice(backdrop, backdropMoves),
                    tv.roxy.tv.ui.phone.music.LocalVisualiser provides tv.roxy.tv.ui.phone.music.VisualiserChoice(visualisers),
                ) {
                tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.NowPlayingPage(nowPlaying, hands, note = musicNote, queue = queue, lyrics = { app.api.music.lyrics(it) }, playback = playback, wave = { app.api.music.waveform(it) }, wordsShown = musicWords, onClose = { playerOpen = false }) }
                }
            }
            // The open player of a podcast or a book, in the same place.
            if (listenOpen && listenBar) {
                BackHandler { listenOpen = false }
                val usual by app.prefs.listenSpeed.collectAsStateWithLifecycle()
                val skipsSilence by app.prefs.listenSkipSilence.collectAsStateWithLifecycle()
                tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.listen.ListenPlayerPage(listenNow, usual, skipsSilence, onClose = { listenOpen = false }) }
            }
            // The theme over the whole app: under the menus and what is said, away while a video plays.
            if (themes.overShown != tv.roxy.tv.music.Themes.NONE && !dock.isOpen) tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.ThemeLayer(themes.overShown, over = true) }
            tv.roxy.tv.ui.phone.music.MusicColors {
                tv.roxy.tv.ui.phone.music.SheetLayer(sheet)
                tv.roxy.tv.ui.phone.music.NameLayer(names, scope)
                // Just above what is at the screen's foot just then (toastFoot).
                tv.roxy.tv.ui.phone.music.ToastLayer(toast, toastFoot(barShown = barTab != null, musicPlayerOpen = playerOpen && musicBar || listenOpen && listenBar, bars = bottomInset, system = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()))
            }
            // The player, over everything: open it covers the pages and the bar; docked it is
            // a small picture above the bar, and the rest of the screen is the app's.
            dock.request?.let { r ->
                androidx.compose.runtime.key(r.key) {
                    PhoneEpisode(
                        episodeId = r.id, fallbackTitle = r.title, fromStart = r.fromStart, startMs = r.startMs.takeIf { it >= 0 },
                        dock = dock, rises = remember { dock.rises(r.key) }, bottomInset = { dockFoot.value }, startInset = { dockStart.value },
                        onOpenEpisode = { openEpisode(it) },
                        onOpenPerson = { nav.navigate(Route.Person(it.tmdbId, it.name)); dock.minimize() },
                        onOpenTitle = { t -> app.items.put(t); nav.openTitleUnderPlayer(t, online = app.server.online.value, downloaded = app.downloads.title(t.id) != null); dock.minimize() },
                    )
                }
            }
        }
        }
    }
}

/**
 * How high the words said in passing ("Back online", an update) stand: just above what is
 * at the screen's foot. On a page with the bottom bar, above the bars ([bars]: the bar,
 * and the music's bar on it while a song is in the player). On a page without it, or with
 * the music's player open over everything, only the system's own bar ([system]) is
 * there: they stood two bars up all the same, over the player's buttons.
 */
internal fun toastFoot(barShown: Boolean, musicPlayerOpen: Boolean, bars: androidx.compose.ui.unit.Dp, system: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp =
    if (barShown && !musicPlayerOpen) bars else system

internal val NavBarGrey = Color(0xFF23252B)

internal enum class TabTap { Go, Stay, ReloadHome }

/**
 * What a tap in the bottom bar does: another tab opens; Home tapped while Home is the
 * page reloads it (as the big apps do); any other tab tapped again does nothing.
 */
internal fun tabTap(current: Tab?, tapped: Tab): TabTap = when {
    tapped != current -> TabTap.Go
    tapped == Tab.Home -> TabTap.ReloadHome
    else -> TabTap.Stay
}

/**
 * Compact bottom bar: 26 dp icons, 11 sp labels, white tabs with the selected one in Roxy blue, the Account tab as the profile avatar.
 * While the music's bar lies on it ([look]) it wears the music's colours AND its mark of the tab the app is on: a pill
 * behind the icon, the icon and name in the song's accent, the other tabs in its quieter tone. (The accent alone was
 * the mark at first, and on many covers it is close to the bar's own colour: Drew 2026-12-18, "otherwise there's no
 * highlight".)
 */
@Composable
internal fun BottomBar(
    current: Tab, profileName: String, avatarUrl: String?, modifier: Modifier = Modifier, homeReloading: Boolean = false, tabs: List<Tab> = Side.Video.tabs,
    /** An app update waits: the Account tab carries a dot (Notices.kt). */
    updateDot: Boolean = false,
    /** The music's colours, while its bar lies on this one (null: the bar's own grey and Roxy's blue). */
    look: tv.roxy.tv.ui.phone.music.MusicLook? = null,
    onSelect: (Tab) -> Unit,
) {
    Row(
        // Crunchyroll-style gray bar over the black page, so the tabs read at a glance; the accent stays Roxy blue.
        modifier = modifier.fillMaxWidth().background(look?.bar ?: NavBarGrey).navigationBarsPadding().height(BarHeight).then(androidx.compose.ui.Modifier.semantics { testTag = if (look != null) "bar-in-music-colours" else "bar-in-its-own-colours" }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab -> ShowsTab(tab, tab == current, profileName, avatarUrl, homeReloading, updateDot, look, Modifier.weight(1f).fillMaxSize(), onSelect = onSelect) }
    }
}

/** A tab of the shows' and the manga's sides, in the bar at the foot and in a tablet's rail ([TabRail]). */
@Composable
internal fun ShowsTab(
    tab: Tab, selected: Boolean, profileName: String, avatarUrl: String?, homeReloading: Boolean, updateDot: Boolean, look: tv.roxy.tv.ui.phone.music.MusicLook?,
    modifier: Modifier, enabled: Boolean = true, onSelect: (Tab) -> Unit,
) {
    val tint = if (selected) (look?.accent ?: RoxyColors.accent) else (look?.mid ?: Color.White)
    // The music's mark of the tab the app is on (MusicBottomBar): a pill behind its picture, in the same place.
    val pill = if (selected && look != null) look.pill else Color.Transparent
    Column(
        modifier = modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled) { onSelect(tab) }.semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (tab == Tab.Account && look != null) {
            // As on the music's bar: the avatar inside the pill.
            Box(modifier = Modifier.width(54.dp).height(26.dp)) {
                Box(modifier = Modifier.matchParentSize().clip(CircleShape).background(pill).then(if (selected) Modifier.semantics { testTag = "tab-pill" } else Modifier), contentAlignment = Alignment.Center) {
                    AvatarCircle(name = profileName, imageUrl = avatarUrl, size = tv.roxy.tv.ui.phone.music.BAR_AVATAR)
                }
                if (updateDot) UpdateDot(ring = look.bar, modifier = Modifier.align(Alignment.TopCenter).offset(x = 10.dp, y = (-2).dp))
            }
        } else if (tab == Tab.Account) {
            Box(modifier = Modifier.size(28.dp)) {
                Box(modifier = Modifier.size(28.dp).clip(CircleShape).background(if (selected) RoxyColors.accent else Color.Transparent), contentAlignment = Alignment.Center) {
                    AvatarCircle(name = profileName, imageUrl = avatarUrl, size = if (selected) 24.dp else 26.dp)
                }
                if (updateDot) UpdateDot(ring = NavBarGrey, modifier = Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp))
            }
        } else if (tab == Tab.Home && selected && homeReloading) {
            // Home tapped while on Home: its icon is the reload circle until the rows are in.
            Box(modifier = Modifier.width(54.dp).height(26.dp).clip(CircleShape).background(pill), contentAlignment = Alignment.Center) {
                LoadingCircle(size = 20.dp, tag = "home-tab-reloading")
            }
        } else {
            val icon: ImageVector = when (tab) {
                Tab.Home, Tab.MangaHome, Tab.ListenHome -> if (selected) Icons.Filled.Home else Icons.Outlined.Home
                Tab.Discover -> if (selected) Icons.Filled.Explore else Icons.Outlined.Explore
                Tab.Watchlist -> Icons.Outlined.Bookmark
                Tab.ListenNext -> Icons.AutoMirrored.Outlined.PlaylistPlay
                Tab.ListenFind -> Icons.Outlined.Search
                else -> Icons.Outlined.GridView
            }
            Box(
                modifier = Modifier.width(54.dp).height(26.dp).clip(CircleShape).background(pill).then(if (selected && look != null) Modifier.semantics { testTag = "tab-pill" } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = tab.label, tint = tint, modifier = Modifier.size(tv.roxy.tv.ui.phone.music.BAR_ICON))
            }
        }
        Text(tab.label, fontSize = 11.sp, color = tint, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

