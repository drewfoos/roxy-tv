package tv.roxy.tv.ui.phone

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.OrientationEventListener
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.MainActivity
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.CastMember
import tv.roxy.tv.player.PlayerSession
import tv.roxy.tv.player.PlayerSurface
import tv.roxy.tv.ui.CommentWords
import tv.roxy.tv.ui.PlayRequest
import tv.roxy.tv.ui.asCommentsSource
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.playRequest
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * Crunchyroll's episode page, in YouTube's place in the app. The one player
 * ([PlayerSession], the same as the full-screen activity's) sits in a box at the top; turn
 * the phone, or tap fullscreen, and that box fills the screen with playback carrying on.
 * Under it: the series name in the brand colour, "E3 - Title", "14+ ◆ Dub | Sub", download
 * and menu, the synopsis, one Next Episode row and an All Episodes link to the series.
 * When autoplay moves to the next episode, the text follows.
 *
 * It is not a page among the app's pages but a layer over them ([dock], [DockScaffold]):
 * Back, or a swipe down on the video, docks it as a small floating picture with the app in
 * use around it and the video playing on; a tap there opens it again and its close button
 * ends it. [rises]: it was opened over pages in use, and comes up from below. [bottomInset]:
 * what the app has along the bottom under the docked picture (its bottom bar), in pixels.
 */
@Composable
fun PhoneEpisode(
    episodeId: String, fallbackTitle: String, fromStart: Boolean = false, startMs: Long? = null,
    dock: PlayerDock, rises: Boolean = false, bottomInset: () -> Int = { 0 }, /** What stands along the left (a tablet's rail of tabs), in pixels. */ startInset: () -> Int = { 0 },
    onOpenEpisode: (Item) -> Unit, onOpenPerson: (CastMember) -> Unit = {}, onOpenTitle: (Item) -> Unit = {},
) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val scope = rememberCoroutineScope()
    val activity = remember(context) { context.findActivity() }
    val main = activity as? MainActivity
    // In the PiP window, and (as far as can be told) on the way into it. On the way the
    // window is still whole: the system shrinks it as it is, cropping to the picture as it
    // goes, so the page keeps its layout; only what lies over the picture goes (see
    // MainActivity.pipLeaving).
    val inPip = main?.inPip == true
    val goingToPip = main?.pipLeaving == true
    // Docked as the small floating picture, or open over the app.
    val mini = dock.mini
    val motion = remember { DockMotion(mini = dock.mini, rising = rises) }
    // Docked, and anywhere on the way there or back: nothing of the player's own lies over the picture.
    val small by remember { androidx.compose.runtime.derivedStateOf { motion.progress.value > 0f } }
    // Where the picture is in the window (see the PiP settings below). Not a state of the
    // page's: on the way to the dock it changes with every frame.
    val pictureBounds = remember { kotlinx.coroutines.flow.MutableStateFlow<android.graphics.Rect?>(null) }
    val view = LocalView.current
    // Fullscreen is the window lying sideways, except in the PiP window, which always is. Where
    // the window does not turn for us (a tablet, a window beside another app) it is what was
    // asked for here, [asked]: see Turning.
    val big = onBigScreen()
    var asked by rememberSaveable { mutableStateOf(false) }
    val sideways = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val windowLandscape = if (activity?.turnsWhenAsked() != false) sideways else asked
    // (A page that opens in the PiP window, by a link, starts as the upright page it will be.)
    // Docked, the picture floats over upright pages: there is no fullscreen to be in.
    val landscape = remember { tv.roxy.tv.player.FullscreenMemory(windowLandscape && !inPip) }.now(windowLandscape, inPip) && !mini

    // The episode playing here (autoplay moves it on) and whether the route's start was used:
    // kept with the page's saved state, so coming back to the page resumes that one.
    val start = rememberEpisodeStart(episodeId, fromStart, startMs)
    var episode by remember { mutableStateOf(app.items[start.currentId]) }
    val sessionHolder = remember { mutableStateOf<PlayerSession?>(null) }
    var session by sessionHolder
    var siblings by remember { mutableStateOf<List<Item>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var watchedKey by remember { mutableIntStateOf(0) }
    OnUserDataChanged { watchedKey++ }
    var expanded by rememberSaveable { mutableStateOf(false) }
    // The Comments row: closed until asked for, then kept as it is while the page is open.
    var commentsOpen by rememberSaveable { mutableStateOf(false) }
    val login by app.prefs.session.collectAsStateWithLifecycle()
    val serverThere by app.server.online.collectAsStateWithLifecycle()
    val onThePhone by app.downloads.settled.collectAsStateWithLifecycle()
    val commentsSource = remember(app) { app.api.asCommentsSource() }
    val pageScroll = rememberScrollState()

    fun setFullscreen(on: Boolean) {
        asked = on
        if (activity?.turnsWhenAsked() != false) activity?.requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }
    // Back (and a swipe down): to the dock, with the video playing on. With nothing to play
    // (an error to read) there is nothing to dock, and the player closes.
    fun leave() { if (session == null && error != null) dock.close() else dock.minimize() }

    // The open player follows the phone (within the system's rotation lock); docked, and
    // once it has gone, the app is upright as it always is (on a tablet: as that lies).
    DisposableEffect(activity) { onDispose { activity?.requestedOrientation = Turning.resting(activity.onBigScreen()) } }
    LaunchedEffect(activity, mini, big) { activity?.requestedOrientation = if (mini) Turning.resting(big) else ActivityInfo.SCREEN_ORIENTATION_FULL_USER }
    LaunchedEffect(mini) { if (mini) asked = false }
    // A fullscreen/exit button locks the orientation to get there. The lock is released
    // only once the phone is physically held the way the button asked AND the screen has
    // got there (YouTube's rule), and only with auto-rotate on. Two bugs before: the check
    // compared the sensor with the screen as it was, so pressing Fullscreen with the phone
    // upright (or flat on a table, the sensor flapping) "matched" at once and undid the
    // press; and with rotation lock on, releasing meant going back to portrait mid-video.
    val physical = rememberPhysicalOrientation()
    LaunchedEffect(landscape, physical) {
        val a = activity ?: return@LaunchedEffect
        val target = when (a.requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> true
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> false
            else -> return@LaunchedEffect // not locked
        }
        val autoRotate = android.provider.Settings.System.getInt(a.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        if (autoRotate && physical == target && landscape == target) a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }
    // System bars go with the orientation: hidden over the fullscreen video.
    LaunchedEffect(landscape) {
        val window = activity?.window ?: return@LaunchedEffect
        WindowInsetsControllerCompat(window, view).apply {
            if (landscape) { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE } else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val host = remember {
        object : PlayerSession.Host {
            var isLandscape = false
            var back: () -> Unit = {}
            var nowPlaying: (PlayRequest) -> Unit = {}
            var mainActivity: MainActivity? = null
            var bounds: () -> android.graphics.Rect? = { null }
            var cast: () -> Unit = {}
            var small: () -> Boolean = { false }
            var onPlaying: (Boolean) -> Unit = {}
            override fun back() = back.invoke() // the arrow docks the player; fullscreen ends by the button or by turning the phone
            override fun cast() = cast.invoke()
            override val fullscreen: Boolean get() = isLandscape
            override fun toggleFullscreen() = setFullscreen(!isLandscape)
            override fun nowPlaying(req: PlayRequest) = nowPlaying.invoke(req)
            override val pipSupported: Boolean get() = mainActivity?.pipSupported == true
            // The player's own layers (controls, cards) go as soon as the way in starts, and are off while it is docked.
            override val inPip: Boolean get() = mainActivity?.inPip == true || mainActivity?.pipLeaving == true || small()
            override fun leaving() { mainActivity?.pipLeavingNow(this) }
            override fun enterPip() { mainActivity?.enterPip() }
            override fun playingChanged(playing: Boolean) { onPlaying(playing); mainActivity?.updatePip(this, playing, bounds()) }
        }
    }
    host.mainActivity = main
    host.bounds = { pictureBounds.value }
    host.small = { small }
    // Kept with the page's state: rebuilt after Android ended the app, it comes back paused if it was left paused.
    host.onPlaying = { start.playing(it) }
    // The PiP settings are this page's from here on (before any effect below sends one), and
    // nobody's once it has gone, so other screens never shrink.
    val sessionNow = androidx.compose.runtime.rememberUpdatedState(session)
    DisposableEffect(main) {
        main?.claimPip(host) { sessionNow.value?.windowLostFocus() }
        onDispose { main?.clearPip(host) }
    }
    var castSheet by remember { mutableStateOf(false) }
    host.cast = { castSheet = true }
    if (castSheet) {
        ClosedForPip { castSheet = false }
        CastSheet(onDismiss = { castSheet = false })
    }
    // Playing state is reported on change only; the picture's place changes on rotation and
    // on the way to and from the dock, so push it as well when it moves. Once it has stopped
    // moving: every frame of the way was a call to the system. Docked, the place is the
    // small picture's: the window shrinks from there, and grows back to there.
    LaunchedEffect(session) {
        val s = session ?: return@LaunchedEffect
        pictureBounds.collectLatest { r ->
            kotlinx.coroutines.delay(120)
            main?.updatePip(host, !s.ui.paused, r)
        }
    }
    // Into the PiP window or the dock: nothing of the player's own over the picture. Back out
    // of either with the video paused (the window's own pause button, the card's): the
    // controls, so there is a Play.
    LaunchedEffect(inPip, goingToPip, small) {
        val s = session ?: return@LaunchedEffect
        if (inPip || goingToPip || small) s.hideControls() else if (s.ui.paused) s.showControls()
    }
    // Docked, the app's pages are in view again: they hear of what was watched meanwhile.
    LaunchedEffect(mini) { if (mini) session?.pagesInView() }
    host.isLandscape = landscape
    // Turning the phone moves the controls (and open settings) to the other layout at once,
    // not at the player's next half-second refresh: until then the settings of the old
    // layout showed over the new one.
    LaunchedEffect(landscape) { session?.refreshUi() }
    // The player's own arrow goes BACK: the player closes and the page it was opened from (the
    // episode list) is there, with no small player left over it. (It docked, as Back does, and
    // the owner found an arrow that does not go back weird.)
    host.back = { dock.close() }
    host.nowPlaying = { req -> episode = req.item; expanded = false; start.moved(req.item.id) }

    // The player let go after a long time off screen (see the stop below): made again, paused
    // where it was, when the page is back.
    var rebuilt by remember { mutableIntStateOf(0) }
    LaunchedEffect(episodeId, rebuilt) {
        // Back in the app after the system ended it: the player was dropped with the
        // composition, and this runs again. It plays what was on screen, from the server's
        // position: the request's episode and its explicit start (Play from start, a
        // handover's position) restarted episode 1 after autoplay had moved on, and its
        // reports overwrote the saved place.
        val args = start.args()
        val seed = app.items[args.id] ?: Item(id = args.id, type = "episode", title = if (args.id == episodeId) fallbackTitle else "")
        // Server away (restart, Wi-Fi drop): say so and keep trying, instead of a dead box.
        var wait = 3_000L
        while (true) {
            val r = playRequest(context, seed, args.fromStart, args.startMs)
            r.onSuccess { req ->
                start.started()
                error = null
                episode = req.item
                // (Its controls are laid out for this page from its first frame: until its own first look, half a second on, they were the TV's.)
                // A page rebuilt (Android ended the app meanwhile) starts as it was left: paused, if it was.
                if (session == null) session = PlayerSession(context, app, PlayerSession.Params.from(req, app.prefs.settings.value).copy(startPaused = args.paused), scope, host).also { it.refreshUi() }
            }
            val t = r.exceptionOrNull() ?: break
            Timber.w(t, "episode")
            val retry = t is java.io.IOException && t !is tv.roxy.tv.api.ApiException
            error = tv.roxy.tv.data.friendlyError(t) + if (retry) " Retrying…" else ""
            if (!retry) break
            kotlinx.coroutines.delay(wait)
            wait = (wait * 2).coerceAtMost(30_000L)
        }
    }
    var castOf by remember { mutableStateOf<tv.roxy.tv.api.ItemDetails?>(null) }
    LaunchedEffect(episode?.id, episode?.isMovie) {
        val m = episode?.takeIf { it.isMovie } ?: return@LaunchedEffect
        castOf = runCatching { app.api.itemDetails(m.id) }.getOrNull()
    }
    // Episodes carry no rating or advisories of their own; the series' stand for them.
    var series by remember { mutableStateOf<Item?>(null) }
    LaunchedEffect(episode?.seriesId) {
        val seriesId = episode?.seriesId ?: return@LaunchedEffect
        // Away from the server, the show as it was saved with the download.
        series = app.items[seriesId]
            ?: (if (app.server.online.value) runCatching { app.api.item(seriesId) }.getOrNull() else null)
            ?: app.downloads.title(seriesId)
    }
    val seriesRating = series?.officialRating
    // The page's own episode (or film) was loaded once, for the player; its watched state
    // changes under it (its menu, finishing or rewatching it here). Refresh just that, so
    // its menu offers the right "Mark as watched / unwatched".
    LaunchedEffect(watchedKey) {
        if (watchedKey == 0) return@LaunchedEffect
        val id = episode?.id ?: return@LaunchedEffect
        // Away from the server, a download's own record (a mark made offline is in it).
        val userData = (if (app.server.online.value) runCatching { app.api.item(id) }.getOrNull()?.userData else null) ?: app.downloads.entry(id)?.item?.userData ?: return@LaunchedEffect
        if (episode?.id == id) episode = episode?.copy(userData = userData)
    }
    // The server coming back refills the list (and going away is noticed by the first failure).
    val serverBack by app.server.backOnline.collectAsStateWithLifecycle()
    LaunchedEffect(episode?.seriesId, watchedKey, serverBack) {
        val seriesId = episode?.seriesId ?: return@LaunchedEffect
        // Next / previous only: no files needed. Away from the server the downloaded
        // episodes of the show are the list, so Next Episode offers the next one that plays.
        val online = if (app.server.online.value) runCatching { app.api.allItems(type = "episode", parent = seriesId, recursive = true, sort = "index").items }.getOrNull() else null
        online?.let { app.downloads.learnPlaces(it) }
        val eps = online ?: app.downloads.episodesOf(seriesId).takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        siblings = tv.roxy.tv.ui.inPlayOrder(eps)
        if (online != null) app.showOrders.learn(seriesId, siblings)
    }
    // Stopped means off screen: the PiP window was dismissed, or the app was left while
    // paused. Entering PiP never stops the activity, so this always pauses.
    // The page's saved state (written right after this, before the pause is heard back) says paused.
    // Off screen the session's looks and its wait for the server rest; after minutes of it the
    // player itself is let go (about 160 MB with its picture and read-ahead), its place kept
    // with the page: back on screen, the page opens it again, paused there (six-area audit L4).
    // From the stop itself, not from the page's composition, which does not run while stopped.
    var letGoJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var letGo by remember { mutableStateOf(false) }
    fun letGoLater(s: PlayerSession) {
        letGoJob?.cancel()
        letGoJob = scope.launch {
            kotlinx.coroutines.delay(tv.roxy.tv.player.Away.LET_GO_MS)
            if (main?.inPip == true || session !== s || s.destroyed) return@launch
            Timber.i("player let go after %d min off screen; its place is kept", tv.roxy.tv.player.Away.LET_GO_MS / 60_000)
            letGo = true
            s.destroy()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session?.let { start.playing(false); it.reportProgress("stop"); it.player.setPaused(true); it.hostStopped(); letGoLater(it) } }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        letGoJob?.cancel(); letGoJob = null
        if (letGo) { letGo = false; session = null; rebuilt++ } else session?.hostStarted()
    }
    // Back after a long time away (see Away): the player closes, docked or open, rather
    // than a video paused since yesterday. The activity's own stops only: the pages of the
    // app in use under a docked player are not time away.
    tv.roxy.tv.player.CloseAfterLongAbsence(owner = main ?: androidx.lifecycle.compose.LocalLifecycleOwner.current, inPip = { main?.inPip == true }, onClose = { dock.close() })
    // The system back gesture: from the open player to the dock (the app's pages are under
    // it); in fullscreen, out of fullscreen first. Docked, Back is the pages'.
    BackHandler(enabled = !mini && !landscape) { leave() }
    BackHandler(enabled = landscape) { setFullscreen(false) }
    // Pin the session the effect was keyed on: the lambda must not read the state delegate
    // at dispose time, or the effect for "no session yet" would destroy the one just made.
    // Closing the player (its card's button, another video opened) stops nothing: the final
    // position is reported here, or up to 10 s and any skip since the last tick were lost.
    // The page's state lets go of the session it ends: a press handler that reads it (the
    // docked card's Play) can outlive the page in Compose's accessibility cache, and held the
    // closed session, its player and its previews until the next close (six-area audit L11).
    DisposableEffect(session) {
        val s = session
        onDispose {
            s?.let { if (!it.destroyed) it.reportProgress("stop") }
            s?.destroy()
            if (s != null && session === s) session = null
        }
    }

    // A player made after the last frame of a page that goes (another episode pressed while
    // the making held the main thread) was never seen by the effect above: it ends here.
    DisposableEffect(Unit) { onDispose { sessionHolder.value?.destroy() } }

    val ep = episode
    val next = siblings.dropWhile { it.id != ep?.id }.drop(1).firstOrNull { it.isPlayable }
    val full = landscape || inPip
    // The box under the status bar takes the picture's shape, so a film wider than 16:9 has
    // no black bands above and below it (nor a 4:3 show at its sides). Known from the file
    // before it plays, so the box does not change size under the picture.
    val shape = playerBoxShape(ep?.primarySource?.streams?.firstOrNull { it.type == "video" })
    LaunchedEffect(shape) { main?.setPipShape(host, shape) }
    // The server is asked for the title before there is a player: on a slow line that is
    // seconds, with nothing on the page to say the video is coming.
    val asking = tv.roxy.tv.player.spinnerShown(session == null && error == null)
    DockScaffold(
        motion = motion, mini = mini, full = full, aspect = shape.first.toFloat() / shape.second,
        ground = RoxyColors.background, bottomInset = bottomInset, startInset = startInset,
        canDock = session != null || error == null,
        onMini = { docked -> if (docked) dock.minimize() else dock.expand() },
        // The player keeps its place in the tree open, docked, in both orientations and in
        // the PiP window, so the surface and the stream survive; only its box changes.
        // Fullscreen is the whole screen with the picture centred in it (pillars on this
        // phone's 21.7:9); the picture itself is one buffer of the picture's shape that
        // the system scales into each box (see PictureSurface), so no change of box
        // reaches mpv.
        video = {
            val s = session
            when {
                // Where the picture is in the whole window: what the system shrinks into the
                // PiP window, and where it grows back to. In the PiP window the picture is
                // the whole small window, which is not that place: the last one is kept.
                s != null -> PlayerSurface(s, modifier = Modifier.fillMaxSize(), shape = shape, turning = asking, onPictureBounds = { r ->
                    if (main?.inPip != true && main?.pipLeaving != true && activity?.isInPictureInPictureMode != true) pictureBounds.value = r
                })
                error != null -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(error ?: "", color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                }
                ep != null -> RoxyImage(app.downloads.image(app.api, ep, "thumb", widthPx(420.dp) * 2) ?: app.api.imageUrl(ep, "backdrop", widthPx(420.dp) * 2), ep.episodeCode, modifier = Modifier.fillMaxSize(), placeholderTextSize = 14)
                else -> Box(Modifier.fillMaxSize().background(Color.Black))
            }
            if (s == null) tv.roxy.tv.player.BufferingSpinner(asking && error == null, compact = true)
        },
        card = {
            val s = session
            DockCardParts(
                paused = s?.ui?.paused,
                fraction = s?.ui?.takeIf { it.durationSec > 0.0 }?.let { (s.position.positionSec / it.durationSec).toFloat() },
                // Found when pressed (not the session drawn now): see the session's effect above.
                onPlayPause = onPress(sessionHolder) { it.playPause() },
                // Off the screen first, then gone: the player ends with its page (see the session's effect above).
                onClose = { scope.launch { motion.leave(); dock.close() } },
            )
        },
        // (While the app is left for the PiP window this stays as it is: the system crops the
        // shrinking window to the picture. See MainActivity.pipLeaving.)
        page = {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(pageScroll).navigationBarsPadding().padding(bottom = 24.dp)) {
                if (ep != null) {
                    Column(modifier = Modifier.padding(horizontal = PhonePad, vertical = 14.dp)) {
                        // Series name over an episode; "Movie" over a film.
                        (ep.seriesTitle?.takeIf { it.isNotBlank() } ?: if (ep.isMovie) "Movie" else null)?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Text(
                            playingName(ep),
                            fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 4.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            val rating = ep.officialRating ?: seriesRating
                            val age = rating?.let { ageLabel(it) }
                            if (age != null) { AgePill(age, small = true) }
                            audioBadge(ep)?.let { badge -> Text(diamondJoined(listOfNotNull(if (age != null) "" else null, badge)), fontSize = 13.sp, color = Color.White.copy(alpha = 0.85f)) }
                        }
                        // The file's headline facts at the left (what differs between releases), the
                        // download and menu at the right.
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Text(fileFacts(ep), fontSize = 12.sp, color = RoxyColors.muted, maxLines = 2, lineHeight = 16.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                            val startDownload = rememberDownloadStarter()
                            if (ep.isPlayable) DownloadButton(ep, onDownload = { startDownload(listOf(ep), downloadTitle(ep, series), seasonName(ep)) }, size = 24.dp)
                            EpisodeMenu(ep, app.api, onMarkWatched = { on -> scope.launch { app.markWatched(ep.id, on) } })
                        }
                        ep.overview?.takeIf { it.isNotBlank() }?.let { ExpandableSynopsis(it, expanded, onToggle = { expanded = !expanded }) }
                        // Content advisory, Crunchyroll's row under the synopsis: the descriptors the
                        // server derived (TMDB's, or AniList's tags), else the rating's meaning.
                        (ep.officialRating ?: seriesRating)?.let { r ->
                            val descriptors = ep.advisories.ifEmpty { series?.advisories.orEmpty() }
                            val text = descriptors.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: advisoryFor(r)
                            if (text != null) {
                                Text("Content Advisory", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 22.dp))
                                Text(ageLabel(r), fontSize = 15.sp, lineHeight = 22.sp, color = AdvisoryGrey, modifier = Modifier.padding(top = 8.dp))
                                Text(text, fontSize = 15.sp, lineHeight = 22.sp, color = AdvisoryGrey)
                            }
                        }
                    }
                    if (next != null) {
                        Text("Next Episode", fontSize = 18.sp, color = RoxyColors.onBackground, modifier = Modifier.padding(horizontal = PhonePad, vertical = 6.dp))
                        val startDownload = rememberDownloadStarter()
                        PhoneEpisodeRow(
                            next, app.api,
                            onClick = { onOpenEpisode(next) },
                            onDownload = { startDownload(listOf(next), downloadTitle(next, series), seasonName(next)) },
                            onMarkWatched = { on -> scope.launch { app.markWatched(next.id, on) } },
                            name = playingName(next),
                        )
                    }
                    // A film's cast (the series page keeps it under More details): the player
                    // page is where someone wonders who that voice is.
                    castOf?.takeIf { ep.isMovie && it.item.id == ep.id }?.let { d ->
                        CastSection(d, onOpenPerson = onOpenPerson) { Text("Cast", fontSize = 18.sp, color = RoxyColors.onBackground, modifier = Modifier.padding(vertical = 6.dp)) }
                    }
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
                        // To the title's own page, with the player docked over it (see openTitleUnderPlayer).
                        val title = playerTitle(ep, series)
                        Text(if (ep.isMovie) "Back to the movie" else "All Episodes", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent, modifier = Modifier.testTag("to-title").clickable { if (title != null) onOpenTitle(title) else leave() }.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                    // What people wrote about the episode at Trakt, on a server whose owner turned
                    // that on. Under everything else: opened, it is as long as its comments.
                    if (CommentWords.shown(ep, login.comments, serverThere, downloaded = onThePhone.entries[ep.id]?.isDone == true)) {
                        PhoneComments(ep.id, commentsSource, admin = login.isAdmin, open = commentsOpen, onToggle = { commentsOpen = !commentsOpen }, modifier = Modifier.padding(top = 10.dp))
                    }
                } else if (error == null) {
                    Spacer(Modifier.height(1.dp))
                }
            }
        },
    )
}

/**
 * Three lines of synopsis with "...Read more" inline at the end of the third, the way
 * Crunchyroll does it; tapping anywhere expands, and a synopsis that fits gets no link.
 */
/** "S1 E3 - Its name", as an episode is called on the player's page; a film by its name. */
internal fun playingName(ep: Item): String = listOf(tv.roxy.tv.data.downloads.shortEpisode(ep), ep.title).filter { it.isNotBlank() }.joinToString(" - ")

/**
 * What an episode downloaded from its page is filed under: its series, never the episode
 * itself (filed under itself, it was a show of its own on the Downloads page and its "Find
 * more episodes" asked the server for a series by an episode's id: "not found", Drew
 * 2026-12-20). A film is its own title.
 */
internal fun downloadTitle(item: Item, series: Item?): Item = playerTitle(item, series) ?: item

/** The season an episode is downloaded under, named as the card's menu names it. */
internal fun seasonName(item: Item): String? = if (!item.isEpisode) null else item.seasonAired?.let { if (it == 0) "Specials" else "Season $it" }

/**
 * The title a player page belongs to: the film itself, an episode's series ([series]
 * when it has been read, else what the episode says of it); null for an episode that
 * names no series.
 */
internal fun playerTitle(playing: Item, series: Item?): Item? = when {
    playing.isMovie -> playing
    series != null && series.id == playing.seriesId -> series
    else -> playing.seriesId?.let { Item(id = it, type = "series", title = playing.seriesTitle.orEmpty()) }
}

@Composable
internal fun ExpandableSynopsis(text: String, expanded: Boolean, onToggle: () -> Unit) {
    val style = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = RoxyColors.onBackground.copy(alpha = 0.92f))
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onToggle)) {
        val widthPx = constraints.maxWidth
        val link = "Read more"
        val accent = ShowsColors.accent
        val shown: AnnotatedString = remember(text, expanded, widthPx, accent) {
            if (expanded) return@remember AnnotatedString(text)
            val full = measurer.measure(AnnotatedString(text), style = style, constraints = Constraints(maxWidth = widthPx))
            if (full.lineCount <= 3) return@remember AnnotatedString(text)
            // Cut the text so that "... Read more" fits on the third line.
            val suffix = "\u2026 "
            var end = full.getLineEnd(2, visibleEnd = true)
            while (end > 0) {
                val candidate = buildAnnotatedString {
                    append(text.substring(0, end).trimEnd()); append(suffix)
                    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(link) }
                }
                val m = measurer.measure(candidate, style = style, constraints = Constraints(maxWidth = widthPx))
                if (m.lineCount <= 3) return@remember candidate
                end = text.lastIndexOf(' ', end - 2).takeIf { it > 0 } ?: (end - 1)
            }
            AnnotatedString(text)
        }
        Text(shown, style = style)
    }
}

/** Crunchyroll's advisory grey: readable, clearly secondary. */
private val AdvisoryGrey = Color(0xFFA0A0A8)

/** Facts joined by a small diamond, Crunchyroll's separator, drawn smaller than the text. */
private fun diamondJoined(parts: List<String>) = buildAnnotatedString {
    parts.forEachIndexed { i, part ->
        if (i > 0) withStyle(SpanStyle(fontSize = 7.sp, color = Color.White.copy(alpha = 0.6f))) { append("  ◆  ") }
        append(part)
    }
}

/** The TV Parental Guidelines / MPAA wording for a rating; null for ratings we do not know. */
private fun advisoryFor(rating: String): String? = when (rating.uppercase().removePrefix("US-")) {
    "TV-Y" -> "Suitable for all children"
    "TV-Y7" -> "Directed to older children"
    "TV-G", "G" -> "Suitable for all ages"
    "TV-PG", "PG" -> "Parental guidance suggested"
    "TV-14", "PG-13" -> "May be unsuitable for children under 14"
    "TV-MA", "R", "NC-17" -> "Mature audiences only"
    else -> null
}

/** "1080p · HEVC 10-bit · 8.1 Mb/s · 1.2 GB": the facts that tell releases apart. */
private fun fileFacts(ep: Item): String {
    val src = ep.primarySource ?: return ""
    val v = src.streams.firstOrNull { it.type == "video" }
    val codec = when (v?.codec?.lowercase()) { "hevc", "h265" -> "HEVC"; "h264", "avc" -> "H.264"; "av1" -> "AV1"; "vp9" -> "VP9"; null, "" -> null; else -> v.codec.uppercase() }
    // Films are often cropped a few lines short of a standard height (1038p, 1072p); say what people call it.
    val res = v?.height?.takeIf { it > 0 }?.let { h -> listOf(2160, 1440, 1080, 720, 576, 480).firstOrNull { h >= it * 0.94 }?.let { "${it}p" } ?: "${h}p" }
    val depth = v?.bitDepth?.takeIf { it > 8 }?.let { "$it-bit" }
    val mbps = if (src.size > 0 && (src.durationMs ?: 0L) > 0) src.size * 8.0 / (src.durationMs!! / 1000.0) / 1_000_000 else 0.0
    return listOfNotNull(
        res,
        listOfNotNull(codec, depth).joinToString(" ").ifEmpty { null },
        mbps.takeIf { it > 0 }?.let { "%.1f Mb/s".format(it) },
    ).joinToString("  ·  ")
}

/** True when the phone is physically held landscape, false upright, null until the sensor says. */
@Composable
private fun rememberPhysicalOrientation(): Boolean? {
    val context = LocalContext.current
    var landscape by remember { mutableStateOf<Boolean?>(null) }
    DisposableEffect(context) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                // Dead bands around the diagonals keep a tilted phone from flapping.
                val l = when (degrees) { in 60..120, in 240..300 -> true; in 0..30, in 150..210, in 330..359 -> false; else -> return }
                if (landscape != l) landscape = l
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    return landscape
}


/**
 * What the episode page plays when it (re)starts: the route's episode with its start
 * arguments the first time; after that (autoplay moved on, or the page came back from
 * another one) the episode on screen, resumed where the server has it, and paused if it
 * was left paused. Saved with the page's state (see [rememberEpisodeStart]).
 *
 * Paused: a page left off screen is always paused (the page pauses its player when the app
 * is stopped), and the app coming back finds it so; rebuilt after Android ended the app
 * meanwhile, it used to start playing by itself, sound out of nowhere.
 */
internal class EpisodeStart(
    private val fromStart: Boolean,
    private val startMs: Long?,
    currentId: String,
    startUsed: Boolean = false,
    paused: Boolean = false,
) {
    data class Args(val id: String, val fromStart: Boolean, val startMs: Long?, val paused: Boolean = false)

    var currentId: String = currentId; private set
    var startUsed: Boolean = startUsed; private set
    /** The player was paused when last heard of (only a start that was used has a player to have paused). */
    var paused: Boolean = paused; private set

    fun args(): Args = if (startUsed) Args(currentId, fromStart = false, startMs = null, paused = paused) else Args(currentId, fromStart, startMs)
    /** The page's player is up: the route's start is spent. */
    fun started() { startUsed = true }
    /** Autoplay or Next took the player to [id]. */
    fun moved(id: String) { currentId = id; startUsed = true }
    /** The player paused or played (the viewer, the app sent away, "Play on"). */
    fun playing(playing: Boolean) { paused = !playing }
}

@Composable
internal fun rememberEpisodeStart(episodeId: String, fromStart: Boolean, startMs: Long?): EpisodeStart =
    rememberSaveable(
        episodeId,
        saver = androidx.compose.runtime.saveable.listSaver(
            save = { listOf(it.currentId, it.startUsed, it.paused) },
            restore = { EpisodeStart(fromStart, startMs, currentId = it[0] as String, startUsed = it[1] as Boolean, paused = it.getOrNull(2) as? Boolean ?: false) },
        ),
    ) { EpisodeStart(fromStart, startMs, currentId = episodeId) }

/**
 * The shape (width to height) of the player's box on the portrait episode page: the
 * picture's own as it is shown, so it fills the box. Kept between 4:3 and 2.39:1: a taller box would push
 * the page off the screen, a flatter one leaves no room for the controls (and the system
 * takes no flatter picture-in-picture window). 16:9 when the size is not known.
 * As shown, not as stored: a DVD's 720x480 is 15:11 or 4:3 on screen, and its box was 3:2.
 */
internal fun playerBoxShape(video: tv.roxy.tv.api.MediaStream?): Pair<Int, Int> =
    video?.shownSize?.let { (w, h) -> playerBoxShape(w, h) } ?: playerBoxShape(0, 0)

internal fun playerBoxShape(width: Int, height: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 16 to 9
    return when {
        width * 3L < height * 4L -> 4 to 3
        width * 100L > height * 239L -> 239 to 100
        else -> width to height
    }
}

/**
 * A press handler that finds what it acts on when it is pressed, through [holder], and keeps
 * nothing else. Compose's accessibility cache can keep the last press handlers of a page that
 * is gone until it next looks: the docked card's Play, made with the session drawn then, held
 * the closed player session, its player and its previews until the next close (six-area
 * audit L11). The page lets go of the session in [holder] when it ends it.
 */
internal fun <T : Any> onPress(holder: androidx.compose.runtime.State<T?>, act: (T) -> Unit): () -> Unit = { holder.value?.let(act) }
