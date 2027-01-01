package tv.roxy.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import tv.roxy.tv.data.downloads.DownloadService
import tv.roxy.tv.ui.CompatGate
import tv.roxy.tv.ui.Splash
import tv.roxy.tv.ui.components.ServerBanner
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.toRoute
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import kotlinx.coroutines.launch
import tv.roxy.tv.data.Paced
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.diagnostics.DeviceReport
import tv.roxy.tv.ui.tv.TvMovie
import tv.roxy.tv.ui.tv.TvDiscoverTitle
import tv.roxy.tv.ui.tv.TvSeries
import tv.roxy.tv.ui.tv.TvMyLists
import tv.roxy.tv.ui.tv.TvDiscover
import tv.roxy.tv.ui.tv.TvBrowse
import tv.roxy.tv.ui.tv.TvSearch
import tv.roxy.tv.ui.tv.TvSettings
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.tv.RailPage
import tv.roxy.tv.ui.tv.TvHome
import tv.roxy.tv.ui.tv.TvShell
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.compose.runtime.rememberCoroutineScope
import tv.roxy.tv.ui.login.LoginScreen
import tv.roxy.tv.tv.WatchNext
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.setup.SetupWizard
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.nav.openPage
import tv.roxy.tv.ui.phone.PhoneRoot
import tv.roxy.tv.ui.phone.Turning
import tv.roxy.tv.ui.phone.onBigScreen
import tv.roxy.tv.ui.profiles.ProfilePicker
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme

class MainActivity : ComponentActivity() {

    internal companion object {
        /** How long after the window lost the focus the app looks at who has it (see [onWindowFocusChanged]). */
        const val LEAVING_LOOK_MS = 50L
        /** How long a window the app has just opened is given to take the focus before it is no longer waited for (see [leavingLook]). */
        const val OPENING_MS = 500L
    }

    /** True while the activity is the floating picture-in-picture window (the episode page's player). */
    var inPip by mutableStateOf(false)
        private set

    /**
     * The app may be being left with a video playing: on its way into the PiP window, which
     * the system makes by shrinking the app's window AS IT IS, cropping it little by little
     * to where the picture is. Whatever lies OVER the picture would stay over it in the
     * small window, so while this is set the player's own layers are off (its controls, the
     * next-episode card) and the windows the page opened over itself close (a menu, File
     * info, a sheet).
     *
     * The page itself stays as it is. For a while it was made see-through here, so that the
     * video alone flew to its corner. But "may be" is all the app ever knows: the Home
     * gesture's only sign is the window losing the focus, and a screenshot, the notification
     * shade and the swipe to the recent apps look exactly the same. Each of them blanked the
     * page: a screenshot showed a video over nothing. The app whose way into its floating
     * window people know keeps its page and lets the system crop it, and so does this one.
     *
     * Set by whatever says so first: the window losing the focus to something that is not
     * the app's own ([leavingLook]: the Home gesture's only sign), the leave hint, Android
     * 15's "transitioning". Cleared when the app is back: the window has the focus again,
     * the activity resumes or pauses outside PiP, PiP begins or ends, or the page is touched.
     */
    var pipLeaving by mutableStateOf(false)
        private set

    override fun onPictureInPictureUiStateChanged(pipState: android.app.PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (android.os.Build.VERSION.SDK_INT >= 35 && pipState.isTransitioningToPip && pip.armed) pipLeaving = true
    }

    override fun onResume() {
        super.onResume()
        // Back from Android's window that asks to install an update, without installing: Install is offered again.
        RoxyApp.get(this).updates.appBack()
        pipByHand = false
        // Left towards PiP and back without one (the system did not make the window).
        if (!isInPictureInPictureMode) pipLeaving = false
    }

    /**
     * A window of the page's own (a menu, File info, a sheet) says that it has lost the
     * focus it had ([tv.roxy.tv.ui.phone.TellsWhenUnfocused], inside that window).
     *
     * With such a window open the page's own window hears nothing when the app is left:
     * the Home gesture takes the focus from the dialog, not from the page, and the app
     * shrank into the PiP window with the dialog over the picture. The window that loses
     * the focus is told, as every window is, and passes it on: an event, where there
     * used to be a look ten times a second for as long as the window was open.
     *
     * What it means is settled by [leavingLook] a moment later: the focus may have gone
     * to another of the app's windows, or back to the page.
     *
     * Should a phone not send this (or a window be opened without the teller in it), the
     * app is not told early, and that is all: once it is in the PiP window whatever the
     * page had open is closed (ClosedForPip goes by [inPip] as well).
     */
    fun ownWindowLostFocus(root: android.view.View?) {
        val decor = window?.decorView ?: return
        if (root != null && root !== decor) hadFocusOnce[root] = true
        if (!pip.armed || hasWindowFocus() || !inFront()) return
        ownWindowHadFocus = true
        ownWindowLostOnce = false
        decor.removeCallbacks(leavingLook)
        decor.postDelayed(leavingLook, LEAVING_LOOK_MS)
    }

    override fun onPause() {
        RoxyApp.get(this).updates.appLeft()
        // On every way into the PiP window the app is in PiP by the time it is paused (the
        // system pins it first). Paused outside it, the app was left some other way: the
        // recent-apps overview, another app or a dialog over it, the screen going off. The
        // player has its own layers again, for the picture the system keeps of the page
        // there and for what still shows of it. (Android 11 and older enter by hand, and
        // may pause first.)
        if (!isInPictureInPictureMode && !pipByHand) {
            window?.decorView?.removeCallbacks(leavingLook)
            pipLeaving = false
        }
        super.onPause()
    }

    /** Android 11 and older: PiP was asked for by hand at the leave hint, and the pause may come before it. */
    private var pipByHand = false

    /** The page is in use after all: a touch in the app's own window. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && pipLeaving && !isInPictureInPictureMode) pipLeaving = false
        return super.dispatchTouchEvent(ev)
    }

    /** What the system is told about the PiP window; the page with the player sets it. */
    private val pip = tv.roxy.tv.player.PipSettings()

    val pipSupported: Boolean by lazy {
        !isTelevision(this) && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun pipParams(p: tv.roxy.tv.player.PipSettings.Params): android.app.PictureInPictureParams {
        val b = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(p.shape.first, p.shape.second))
            // The picture's place in the window: the system shrinks the window cropped to it,
            // and grows the PiP window back towards it.
            .setSourceRectHint(p.source)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            // Auto-enter makes the swipe-home transition a seamless shrink of the live
            // surface. Seamless resize: the video is one buffer that the system scales (see
            // PictureSurface), so the window can change size without a cross-fade.
            b.setAutoEnterEnabled(p.autoEnter).setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    /**
     * A video is playing in the phone's player: leaving the app now makes it the floating
     * window. For what the app itself decides by it (Back on its first page, with the
     * player docked: see PhoneRoot).
     */
    var pipArmed by mutableStateOf(false)
        private set

    private fun sendPip(p: tv.roxy.tv.player.PipSettings.Params?) {
        pipArmed = pip.armed
        if (p == null || !pipSupported || isDestroyed) return
        runCatching { setPictureInPictureParams(pipParams(p)) }.onFailure { Timber.w(it, "PiP settings refused") }
    }

    /** A page with a player takes the PiP settings over (see [tv.roxy.tv.player.PipSettings]); [onLeaving]: see [onWindowFocusChanged]. */
    fun claimPip(owner: Any, onLeaving: () -> Unit) { pip.claim(owner, onLeaving); pipArmed = pip.armed }

    /** The picture's shape (see playerBoxShape), so the PiP window has no bands either. */
    fun setPipShape(owner: Any, shape: Pair<Int, Int>) = sendPip(pip.shape(owner, shape))

    /** Called by the page's player: whether it plays, and where the picture is in the (whole) window. */
    fun updatePip(owner: Any, playing: Boolean, source: android.graphics.Rect?) {
        val decor = window?.decorView
        sendPip(pip.playing(owner, playing, source, decor?.width ?: 0, decor?.height ?: 0))
    }

    /** Leave PiP support behind when the page closes, so other screens never shrink. */
    fun clearPip(owner: Any) {
        if (!pip.clear(owner)) return
        pipArmed = false
        pipLeaving = false
        if (!pipSupported || isDestroyed) return
        runCatching { setPictureInPictureParams(android.app.PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()) }
    }

    /**
     * The Home gesture gives the app nothing to go by while the launcher shrinks its window
     * (about a second: no pause, no leave hint; Android 15's "transitioning" arrives when the
     * shrinking is over). The one thing that does change, a tenth of a second in, is the
     * window's focus. With a video playing that is taken as "may be being left for the PiP
     * window": the player's controls go at once, and what the page has open over itself a
     * moment later ([leavingLook]). It is also what a pulled-down notification shade, a
     * screenshot and the swipe to the recent apps look like: the same happens under them,
     * and is undone when the focus is back. The page itself is not touched (see [pipLeaving]).
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val decor = window?.decorView
        decor?.removeCallbacks(leavingLook)
        ownWindowHadFocus = false
        ownWindowLostOnce = false
        if (hasFocus) {
            if (!isInPictureInPictureMode) pipLeaving = false
            return
        }
        pip.leaving()
        // A menu or sheet of the page's own is a window too and takes the focus the same
        // way. With no such window in existence the focus has gone to something else, and
        // that is known now: the launcher is already shrinking the app, and every frame
        // counts. With one, its own "I have the focus" is a message or two behind this one:
        // a moment for it to arrive, and a second look for a slow one.
        if (inFront() && pip.leftByFocus(hasFocus = false, isInMultiWindowMode, if (hasOtherWindows() == false) false else null)) pipLeaving = true
        decor?.postDelayed(leavingLook, LEAVING_LOOK_MS)
        decor?.postDelayed(leavingLook, LEAVING_LOOK_MS * 5)
    }

    /** Whether the app has any window besides this one (a dialog, a menu, a sheet); null when it cannot be told. */
    private fun hasOtherWindows(): Boolean? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val decor = window?.decorView
        return runCatching { android.view.inspector.WindowInspector.getGlobalWindowViews().any { it !== decor } }.getOrNull()
    }

    /**
     * In use, as far as the system has said: resumed and not the PiP window. The Home gesture
     * leaves the app resumed for as long as the launcher is shrinking it; an app that was
     * paused first lost its window's focus to whatever came over it, which is no way into PiP.
     */
    private fun inFront(): Boolean =
        !isInPictureInPictureMode && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    /**
     * Who has the focus, a moment after the page's window lost it.
     *
     * A window of the page's own (a menu, File info, a sheet): the page is in use. From
     * then on it is that window which says when the focus leaves it ([ownWindowLostFocus]),
     * and this is run again to see where it went.
     *
     * Nobody of the app's: it is being left. Two things look the same for a moment and
     * are not that:
     *  - a window the app has just opened and that has not the focus yet. The system takes
     *    the focus from the old window when the new one is asked for and gives it when the
     *    new one is drawn, frames later (the menu to File info; the page to a menu on a
     *    busy phone). Such a window is waited for, up to [OPENING_MS]; one that takes no
     *    focus at all (a tooltip) is not;
     *  - a window of the app's that has just closed, in the instant before the page's own
     *    window is told it has the focus back. So after one of the app's windows had the
     *    focus, "nobody" is believed only at a second look.
     */
    private val leavingLook: Runnable = Runnable {
        looksMade++
        if (!inFront()) return@Runnable
        val decor = window?.decorView
        val windows = ownWindows()
        val now = android.os.SystemClock.uptimeMillis()
        windows?.forEach { if (it.hasWindowFocus()) hadFocusOnce[it] = true else firstSeen.getOrPut(it) { now } }
        val own = windows?.any { it.hasWindowFocus() }
        fun again(ms: Long) { decor?.removeCallbacks(leavingLook); decor?.postDelayed(leavingLook, ms) }
        if (own == true) {
            pipLeaving = false
            ownWindowHadFocus = true
            ownWindowLostOnce = false
            return@Runnable
        }
        if (own == false && !hasWindowFocus() && pip.armed) {
            val opening = windows.orEmpty().any { takesFocus(it) && hadFocusOnce[it] != true && now - (firstSeen[it] ?: now) < OPENING_MS }
            if (opening) return@Runnable again(LEAVING_LOOK_MS)
            if (ownWindowHadFocus && !ownWindowLostOnce) {
                ownWindowLostOnce = true
                return@Runnable again(LEAVING_LOOK_MS)
            }
        }
        ownWindowHadFocus = false
        ownWindowLostOnce = false
        if (pip.leftByFocus(hasWindowFocus(), isInMultiWindowMode, own)) pipLeaving = true
    }

    /** How many looks were made (for tests: an open window must cost none while nothing happens). */
    internal var looksMade = 0
        private set

    /** A window of the page's own had the focus at the last look ([leavingLook]). */
    private var ownWindowHadFocus = false
    /** ... and at the look after that nobody of the app's had it: one more look decides. */
    private var ownWindowLostOnce = false
    /** The app's other windows that have had the focus at some look, and when each of the others was first seen without it. */
    private val hadFocusOnce = java.util.WeakHashMap<android.view.View, Boolean>()
    private val firstSeen = java.util.WeakHashMap<android.view.View, Long>()

    /** Whether a window is one that takes the focus when it opens (a dialog, a menu), by its root view. */
    private fun takesFocus(root: android.view.View): Boolean {
        val flags = (root.layoutParams as? android.view.WindowManager.LayoutParams)?.flags ?: return true
        return flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
    }

    /** The app's windows other than this one (dialogs, menus, sheets), by their root views; null when they cannot be listed (Android 9). */
    private fun ownWindows(): List<android.view.View>? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val decor = window?.decorView
        return runCatching { android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it !== decor } }.getOrNull()
    }

    /** The settings page (a window of its own) lost the focus with a video playing: it has closed itself, and the app is being left. */
    fun pipLeavingNow(owner: Any) {
        if (pip.owns(owner) && pip.armed && !isInPictureInPictureMode) pipLeaving = true
    }

    fun enterPip() {
        if (!pipSupported) return
        runCatching { enterPictureInPictureMode(pipParams(pip.params())) }.onFailure { Timber.w(it, "PiP failed") }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!pipSupported || !pip.armed) return
        // The app is being left with a video playing: it is about to shrink.
        pipLeaving = true
        // Android 12+ auto-enters through the params; older versions need the explicit call.
        if (android.os.Build.VERSION.SDK_INT < 31) { pipByHand = true; enterPip() }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // In the PiP window the page is the picture alone anyway; out of it, it is all there
        // again from the first frame (the system grows the window back with the page in it).
        pipLeaving = false
        pipByHand = false
        inPip = isInPictureInPictureMode
    }

    /** An item the launcher's Watch Next card asked for (roxytv://play/<id>); played once the app is signed in. */
    var pendingPlayId by mutableStateOf<String?>(null)

    /**
     * A TV's sign-in link (http://server/link/CODE, for the saved server only) opened in the
     * app: opens Account > Sign in a TV, where the code must still be typed from the TV.
     */
    var pendingLinkCode by mutableStateOf<String?>(null)

    /** A title's page the player asked for ("Go to Details", roxytv://open/<id>). */
    var pendingOpen by mutableStateOf<WatchNext.OpenDetails?>(null)

    /** The downloads' notification was pressed (roxytv://downloads): the phone opens its Downloads page. */
    var pendingDownloads by mutableStateOf(false)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        WatchNext.itemIdFrom(intent.data)?.let { pendingPlayId = it }
        WatchNext.detailsFrom(intent.data)?.let { pendingOpen = it }
        linkCodeFrom(intent.data)?.let { pendingLinkCode = it }
        if (DownloadService.opensDownloads(intent.data)) pendingDownloads = true
    }

    /**
     * The code from a sign-in link, only when the link points at the server this app uses
     * (same host, case-insensitive). A link to any other host, or with no server saved yet,
     * is ignored: anyone can send a link, and approving it would sign THEIR TV in to this
     * account. The code itself is never trusted either (PhoneLinkTv makes the person type
     * the code from the TV's screen).
     */
    private fun linkCodeFrom(uri: android.net.Uri?): String? {
        uri ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val segs = uri.pathSegments ?: return null
        if (segs.size < 2 || segs[segs.size - 2] != "link") return null
        val saved = tv.roxy.tv.data.ServerAddress.hostOf(RoxyApp.get(this).prefs.session.value.serverUrl)
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')
        if (saved == null || host == null || host != saved) {
            Timber.w("ignoring a sign-in link for another host")
            return null
        }
        return segs.last().uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length >= 6 }
    }

    override fun onStart() { super.onStart(); RoxyApp.get(this).setForeground(true) }
    override fun onStop() {
        val app = RoxyApp.get(this)
        app.setForeground(false)
        // The TV's launcher is what is in view now: its Watch Next row as the server has it (finished or started elsewhere).
        if (tv.roxy.tv.tv.WatchNext.supported(this) && !isChangingConfigurations) app.scope.launch { tv.roxy.tv.tv.WatchNext.sync(app) }
        super.onStop()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        drawAsTv(newBase)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (onAnotherTv()) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // MediaCodecList and display queries take a few hundred ms on a TV's SoC: not on the main thread.
        val ctx = this
        Thread({ runCatching { Timber.i("Device report:\n%s", DeviceReport.full(ctx)) } }, "device-report").start()
        val tv = isTelevision(this)
        // The link that launched the app, once. A rebuild (process death while the player was
        // up, a configuration change) gets the same launch Intent again: reading it then
        // replayed the Watch Next card, so Back from the player opened it once more.
        if (savedInstanceState == null) {
            WatchNext.itemIdFrom(intent?.data)?.let { pendingPlayId = it }
            WatchNext.detailsFrom(intent?.data)?.let { pendingOpen = it }
            linkCodeFrom(intent?.data)?.let { pendingLinkCode = it }
            if (DownloadService.opensDownloads(intent?.data)) pendingDownloads = true
        }
        // The TV UI is a landscape, D-pad layout; the phone browses in portrait like Netflix
        // (the player is landscape on both, set in the manifest). On a tablet: Turning.
        requestedOrientation = if (tv) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else Turning.resting(onBigScreen())
        if (!tv) enableEdgeToEdge(SystemBarStyle.dark(AndroidColor.TRANSPARENT), SystemBarStyle.dark(AndroidColor.TRANSPARENT))
        setContent {
            RoxyTheme {
                // The Surface paints the page colour itself; a second background modifier
                // would be another full-screen fill on every frame. (The page is drawn whole
                // whatever the window's focus: see pipLeaving.)
                Surface(modifier = Modifier.fillMaxSize(), colors = SurfaceDefaults.colors(containerColor = RoxyColors.background)) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                        CompatGate(tv) { AppRoot(tv) }
                        // Above every page: "Can't reach Roxy" while the server is away. The phone
                        // says it its own way (a strip over the bottom bar, offline pages).
                        if (tv) ServerBanner(tv)
                    }
                }
            }
        }
        // The content is opaque, so the window's own background is one more full-screen
        // fill the GPU can skip (a TV's fill rate is the frame budget's bottleneck).
        window.setBackgroundDrawable(null)
    }
}

/** True on Android TV / Google TV (leanback), false on phones and tablets. */
fun isTelevision(context: Context): Boolean {
    val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
    return uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}

/** How often, at most, a running app asks the server again what it says of this login. */
private const val LOGIN_LOOK_GAP_MS = 10 * 60_000L

/**
 * Splash (hat breathing while the stored session is checked), then Login (which has the
 * Terms of Use checkbox), then "Who's watching?", then the TV or phone graph. The stored token is validated with
 * GET /v1/auth/me.
 */
@Composable
private fun AppRoot(tv: Boolean) {
    val app = RoxyApp.get(LocalContext.current)
    val session by app.prefs.session.collectAsStateWithLifecycle()
    var splash by remember { mutableStateOf(true) }

    LaunchedEffect(session.token) {
        val started = System.currentTimeMillis()
        val token = session.token
        if (token != null) {
            runCatching { app.api.me() }
                .onSuccess {
                    Timber.i("session ok: %s @ %s", it.name ?: "api-key", session.serverUrl)
                    app.prefs.setAdmin(it.isAdmin)
                    app.prefs.setComments(it.comments)
                    app.prefs.setMusicDiscover(it.musicDiscover)
                    // Where else the server answers (home address, Tailscale): the app moves between them.
                    if (app.prefs.setAddresses(it.addresses, it.serverId)) app.server.checkSoon()
                    // Terms are agreed by the checkbox on the sign-in screen; record that with the
                    // server once (it keeps the version per login), and mirror what it knows.
                    runCatching { app.api.legalStatus() }.onSuccess { st ->
                        if (st.accepted) app.prefs.setAcceptedTerms(st.version)
                        else if (session.acceptedTerms.isNotEmpty()) runCatching { app.api.acceptLegal(st.version) }.onSuccess { app.prefs.setAcceptedTerms(st.version) }
                    }
                    // Positions watched offline (downloads) reach the server now; queued downloads resume.
                    app.downloads.syncProgress(app.api)
                    app.downloads.kick()
                    app.updates.check()
                    // Subtitle files a download could not get are asked for again (last: nothing waits on it).
                    app.downloads.retryMissingSidecars(app.api)
                }
                .onFailure { t ->
                    if (t is ApiException && t.isUnauthorized) {
                        Timber.w("stored token rejected (401); logging out")
                        app.prefs.clearSession(signedOutWhy = signedOutWordsOf(t))
                    } else Timber.w("auth/me check failed (%s); keeping session", t.message)
                }
            Timber.d("token check done")
        }
        // At least a beat of the hat, so a warm start never flashes from the icon into Home.
        val remaining = 1200 - (System.currentTimeMillis() - started)
        if (remaining > 0) delay(remaining)
        splash = false
    }

    // What the server says of this login (an admin or not, episode comments on or off) is
    // read again when the app is come back to, at most every ten minutes. It was read at
    // start-up only: an app left open for days never heard that its owner turned comments on.
    val looks = rememberCoroutineScope()
    val loginLooks = remember { Paced(LOGIN_LOOK_GAP_MS, android.os.SystemClock.elapsedRealtime()) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        if (session.token != null && app.server.online.value && loginLooks.due(android.os.SystemClock.elapsedRealtime())) looks.launch {
            runCatching { app.api.me() }.onSuccess { app.prefs.setAdmin(it.isAdmin); app.prefs.setComments(it.comments); app.prefs.setMusicDiscover(it.musicDiscover) }
        }
    }

    if (splash) {
        Splash()
        return
    }
    if (!session.isLoggedIn) {
        LoginScreen()
        return
    }
    // Signed in by the setup wizard, which isn't finished: carry on where it was.
    if (session.setupInProgress) {
        SetupWizard(serverUrl = session.serverUrl, serverName = "")
        return
    }
    // "Who's watching?" until a profile is chosen (and again after Switch profile).
    if (!session.hasProfile) {
        ProfilePicker()
        return
    }

    val onUnauthorized = { app.scope.launch { app.prefs.clearSession() }; Unit }
    // The launcher's Watch Next card: resume that title now that the session is ready.
    val activity = LocalContext.current as? MainActivity
    val pendingPlay = activity?.pendingPlayId
    LaunchedEffect(pendingPlay) {
        if (activity == null || pendingPlay == null) return@LaunchedEffect
        // Clearing the id restarts this effect, so the play runs on the app's scope, not here.
        activity.pendingPlayId = null
        app.scope.launch {
            val item = app.items[pendingPlay] ?: runCatching { app.api.item(pendingPlay) }.getOrNull() ?: return@launch
            playItem(activity, item).onFailure { Timber.w(it, "watch next play failed") }
        }
    }
    // Launcher Watch Next rows are per profile: another profile's go when this one is in use.
    LaunchedEffect(session.profileId) { WatchNext.keepFor(app, session.profileId) }
    // Keyed by profile so every screen's ViewModel starts fresh after a switch.
    key(session.profileId) {
        if (tv) TvRoot(onUnauthorized) else PhoneRoot(onUnauthorized)
    }
}

/**
 * The TV graph: the rail's pages (Home, Watchlist, History, Browse, Search, Settings) are
 * switched by the rail and keep Home under them, so Back from any of them is Home; title
 * pages (series, movie) push on top and have no rail, as on Crunchyroll.
 */
@Composable
private fun TvRoot(onUnauthorized: () -> Unit) {
    val nav = rememberNavController()
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val entry by nav.currentBackStackEntryAsState()
    // Matched by the route's serial name (what Navigation stores for a typed route); a class
    // name would not survive R8.
    val routeName = entry?.destination?.route
    val page = RailPage.entries.firstOrNull { routeName == it.routeName }
    var homeTick by remember { mutableStateOf(0) }
    // Music is one section of the rail, on a server that has any.
    val hasMusic by app.prefs.hasMusic.collectAsStateWithLifecycle()
    val session by app.prefs.session.collectAsStateWithLifecycle()
    LaunchedEffect(session.profileId, session.serverUrl) {
        if (session.profileId == null) return@LaunchedEffect
        tv.roxy.tv.ui.tv.askForMusic(app)
        kotlinx.coroutines.delay(tv.roxy.tv.ui.tv.HOME_AHEAD_AFTER_MS)
        tv.roxy.tv.ui.tv.readTvMusicHomeAhead(app)
    }
    tv.roxy.tv.ui.components.OnServerBack { scope.launch { tv.roxy.tv.ui.tv.askForMusic(app) } }
    // The phone's own player, queue, hearts and menus (music/), drawn for a remote (ui/tv/TvMusic.kt).
    val music = app.musicPlayer
    val nowPlaying by music.now.collectAsStateWithLifecycle()
    tv.roxy.tv.ui.tv.TvAwakeForMusic(nowPlaying)
    val musicQueue by music.queue.collectAsStateWithLifecycle()
    val musicNote by music.note.collectAsStateWithLifecycle()
    val musicSheet = remember { tv.roxy.tv.ui.phone.music.SheetHost() }
    val musicToast = remember { tv.roxy.tv.ui.phone.music.ToastHost() }
    val musicNames = remember { tv.roxy.tv.ui.phone.music.NameHost() }
    // Music Discover's stores are the app's (music/Discover.kt): what they say (a song arrived, a refusal) is said in the music's passing words.
    androidx.compose.runtime.DisposableEffect(app.discover, musicToast) {
        app.discover.says { said -> musicToast.show(said.text) }
        onDispose { app.discover.says(null) }
    }
    // A save the server did not take (a heart, the Watchlist, a watched mark, Continue Watching): it went back, and it is
    // said at the foot of the screen, over whatever page is there (SaveFailures; the menus that asked have closed).
    tv.roxy.tv.ui.phone.SaysWhatWasNotSaved(musicToast)
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) { app.discover.gets.looking(true) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { app.discover.gets.looking(false) }
    val musicHands = remember(music, nav, session.musicDiscover) {
        // Something chosen to play is shown playing: its page opens over the one it was chosen on, and Back returns there.
        val openPlaying = { nav.navigate(Route.MusicPlaying) { launchSingleTop = true } }
        val player = tv.roxy.tv.ui.phone.music.PlayerHands(
            toggle = music::toggle, next = music::next, previous = music::previous, seekTo = music::seekTo, position = { music.positionMs }, duration = { music.durationMs },
            play = { tracks, index, from -> music.play(tracks, index, from = from); openPlaying() }, shuffle = { tracks, from -> music.playShuffled(tracks, from); openPlaying() },
            playNext = music::playNext, playLast = music::playLast,
            jump = music::jump, move = music::move, remove = music::removeAt, clear = music::stop, setShuffle = music::shuffle, cycleRepeat = music::cycleRepeat,
            gaveWay = { music.gaveWay.value }, starts = { music.starts },
        )
        val go = tv.roxy.tv.ui.phone.music.MusicGo(album = { nav.openPage(app, Route.MusicAlbum(it)) }, artist = { nav.openPage(app, Route.MusicArtist(it)) })
        tv.roxy.tv.ui.tv.TvMusicHands(
            player, tv.roxy.tv.ui.phone.music.MusicMenus(player, musicSheet, musicNames, musicToast, go, app.api.music, scope, hearts = app.hearts), musicSheet, app.hearts, open = { nav.openPage(app, it, onTop = true) },
            reads = app.api.music, radio = { app.api.music.radio(it) },
            // Discover, on a server that has a music source: one more way of looking at the music.
            discover = if (session.musicDiscover) tv.roxy.tv.ui.tv.TvDiscover(app.discover, musicSheet, scope) else null,
        )
    }
    // The music's colour is the cover's of what plays, as on the phone; while nothing plays, or its cover is not read yet, the colour it had.
    val coverSeed = tv.roxy.tv.ui.phone.music.rememberCoverSeed(nowPlaying.track?.art)
    var musicSeed by remember { mutableStateOf(tv.roxy.tv.ui.theme.RoxyColors.accent) }
    LaunchedEffect(coverSeed, nowPlaying.active) { musicSeed = tv.roxy.tv.ui.phone.music.seedShown(musicSeed, coverSeed, nowPlaying.active) }
    // The shapes of the song that plays and of the one after it are read now, so the player's line is there when its page opens and when the song changes.
    LaunchedEffect(music) { tv.roxy.tv.ui.phone.music.readShapesAhead(music.now, music.queue) { app.api.music.waveform(it) } }
    // What stands beside the player (its queue, its song's words): as it was chosen last on this TV.
    val playerSide by app.prefs.musicTvBeside.collectAsStateWithLifecycle()
    fun go(p: RailPage) {
        // Read the page at call time: the rail's click handlers can outlive a composition.
        val now = nav.currentBackStackEntry?.destination?.route?.let { r -> RailPage.entries.firstOrNull { it.routeName == r } }
        if (p == now) { if (p == RailPage.Home) homeTick++; return }
        nav.navigate(p.route) { popUpTo(nav.graph.findStartDestination().id) { inclusive = false }; launchSingleTop = true }
    }
    val openSeries = { it: Item -> app.items.put(it); nav.openPage(app, Route.Series(it.id, it.title)) }
    val openMovie = { it: Item -> app.items.put(it); nav.openPage(app, Route.Movie(it.id, it.title)) }
    val openDiscover = { type: String, tmdbId: Int -> nav.openPage(app, Route.DiscoverDetail(type, tmdbId)) }
    // The player's "Go to Details": the page under the player is usually that title's
    // already (it was played from there), and then closing the player was enough.
    val activity = LocalContext.current as? MainActivity
    val open = activity?.pendingOpen
    LaunchedEffect(open) {
        if (activity == null || open == null) return@LaunchedEffect
        activity.pendingOpen = null
        val here = nav.currentBackStackEntry
        val showing = here?.arguments?.getString("id") == open.id && (here.destination.route?.let { r -> r.contains(if (open.movie) "Movie" else "Series") } == true)
        if (!showing) nav.openPage(app, if (open.movie) Route.Movie(open.id, open.title) else Route.Series(open.id, open.title))
    }
    // The music went (another server, an emptied folder) while its page was open: back to Home.
    LaunchedEffect(hasMusic) { if (!hasMusic && page == RailPage.Music) go(RailPage.Home) }
    androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicSeed provides musicSeed) {
    TvShell(current = page, onSelect = ::go, onSwitchProfile = { scope.launch { app.prefs.clearProfile() } }, music = hasMusic) {
        // No page transitions on the TV: navigation-compose's default is a 700 ms crossfade,
        // two full pages blended for ~40 frames on every page change (measured: p90 40 ms).
        NavHost(
            nav, startDestination = Route.Home,
            enterTransition = { androidx.compose.animation.EnterTransition.None },
            exitTransition = { androidx.compose.animation.ExitTransition.None },
            popEnterTransition = { androidx.compose.animation.EnterTransition.None },
            popExitTransition = { androidx.compose.animation.ExitTransition.None },
        ) {
            composable<Route.Home> { TvHome(onOpenSeries = openSeries, onOpenMovie = openMovie, onUnauthorized = onUnauthorized, refreshTick = homeTick) }
            composable<Route.Series> { entry ->
                val r = entry.toRoute<Route.Series>()
                TvSeries(r.id, r.title, onOpenSeries = openSeries, onOpenMovie = openMovie, onOpenDiscover = openDiscover)
            }
            composable<Route.Movie> { entry ->
                val r = entry.toRoute<Route.Movie>()
                TvMovie(r.id, r.title, onOpenSeries = openSeries, onOpenMovie = openMovie, onOpenDiscover = openDiscover)
            }
            composable<Route.DiscoverDetail> { entry ->
                val r = entry.toRoute<Route.DiscoverDetail>()
                TvDiscoverTitle(r.type, r.tmdbId, onOpenSeries = openSeries, onOpenMovie = openMovie, onOpenDiscover = openDiscover)
            }
            composable<Route.Watchlist> { TvMyLists(onOpenSeries = openSeries, onOpenMovie = openMovie) }
            composable<Route.Discover> { TvDiscover(onOpenSeries = openSeries, onOpenMovie = openMovie, onOpenDiscover = { type, tmdbId -> openDiscover(type, tmdbId) }) }
            composable<Route.Browse> { TvBrowse(onOpenSeries = openSeries, onOpenMovie = openMovie) }
            composable<Route.Search> { TvSearch(onOpenSeries = openSeries, onOpenMovie = openMovie) }
            composable<Route.Settings> {
                TvSettings(onSwitchProfile = { scope.launch { app.prefs.clearProfile() } }, onLoggedOut = { nav.popBackStack(Route.Home, inclusive = false) })
            }
            composable<Route.MusicLibrary> { tv.roxy.tv.ui.tv.TvMusicLibrary(nowPlaying, musicHands) }
            composable<Route.MusicPlaying> {
                val levelling by app.prefs.musicLevelling.collectAsStateWithLifecycle()
                val autoplay by app.prefs.musicAutoplay.collectAsStateWithLifecycle()
                val backdrop by app.prefs.musicBackdrop.collectAsStateWithLifecycle()
                val backdropMoves by app.prefs.musicBackdropMoves.collectAsStateWithLifecycle()
                // How it plays and what its page wears, in its song's menu as on the phone; then the queue's own.
                val playback = listOf(
                    tv.roxy.tv.ui.phone.music.levellingEntry(levelling) { musicSheet.show(tv.roxy.tv.ui.phone.music.levellingChoices(levelling) { scope.launch { app.prefs.setMusicLevelling(it) } }) },
                    tv.roxy.tv.ui.phone.music.autoplayEntry(autoplay) { scope.launch { app.prefs.setMusicAutoplay(it) } },
                    tv.roxy.tv.ui.phone.music.backdropEntry(backdrop) {
                        musicSheet.show(tv.roxy.tv.ui.phone.music.backdropChoices(backdrop, hasPicture = false, set = { scope.launch { app.prefs.setMusicBackdrop(it) } }, pickPicture = null))
                    },
                ) + (if (backdrop != "off") listOf(tv.roxy.tv.ui.phone.music.backdropMovesEntry(backdropMoves) { scope.launch { app.prefs.setMusicBackdropMoves(it) } }) else emptyList()) +
                    tv.roxy.tv.ui.phone.music.SheetEntry("Save the queue as a playlist") { musicHands.menus?.saveQueue(music.queue.value.entries.map { it.track }) } +
                    // The music ends with its queue: back to the page the player was opened from.
                    tv.roxy.tv.ui.phone.music.SheetEntry("Clear the queue", danger = true) { nav.popBackStack(Route.MusicPlaying, inclusive = true); music.stop() }
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalBackdrop provides tv.roxy.tv.ui.phone.music.BackdropChoice(backdrop, backdropMoves)) {
                    tv.roxy.tv.ui.tv.TvNowPlaying(nowPlaying, musicQueue, musicNote, musicHands, lyrics = { app.api.music.lyrics(it) }, playback = playback, side = tv.roxy.tv.ui.tv.PlayerSide.of(playerSide), onSide = { scope.launch { app.prefs.setMusicTvBeside(it.key) } }, wave = { app.api.music.waveform(it) })
                }
            }
            composable<Route.MusicAlbum> { e -> tv.roxy.tv.ui.tv.TvMusicSongs(e.toRoute<Route.MusicAlbum>(), nowPlaying, musicHands) }
            composable<Route.MusicArtist> { e -> tv.roxy.tv.ui.tv.TvMusicSongs(e.toRoute<Route.MusicArtist>(), nowPlaying, musicHands) }
            composable<Route.MusicPlaylist> { e -> tv.roxy.tv.ui.tv.TvMusicSongs(e.toRoute<Route.MusicPlaylist>(), nowPlaying, musicHands) }
            composable<Route.MusicGenre> { e -> tv.roxy.tv.ui.tv.TvMusicSongs(e.toRoute<Route.MusicGenre>(), nowPlaying, musicHands) }
            composable<Route.MusicLiked> { tv.roxy.tv.ui.tv.TvMusicSongs(Route.MusicLiked, nowPlaying, musicHands) }
        }
        // The music's menus and what it says in passing, over whatever page is there.
        tv.roxy.tv.ui.tv.TvMusicColors {
        tv.roxy.tv.ui.tv.TvMusicMenu(musicSheet)
        tv.roxy.tv.ui.tv.TvMusicName(musicNames, scope)
        androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.BottomCenter) { tv.roxy.tv.ui.tv.TvMusicToast(musicToast) }
        }
    }
    }
}

/** The sign-in page's words for a start whose stored sign-in the server refused ([t]: its 401). */
private fun signedOutWordsOf(t: tv.roxy.tv.api.ApiException): String = tv.roxy.tv.api.signedOutWords(t.reason)
