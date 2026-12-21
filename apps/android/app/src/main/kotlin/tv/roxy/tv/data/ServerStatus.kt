package tv.roxy.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.errorWords
import tv.roxy.tv.api.RoxyApi
import java.io.IOException

/**
 * Is Roxy Server answering? Every call to it reports in (see [RoxyApi.onReachability]);
 * a failed connection starts a probe, and while the server is away the probe repeats
 * (3 s, growing to 30 s, only while the app is on screen) until it answers again.
 *
 * [online] drives the "Can't reach Roxy" banner; [backOnline] counts the returns, so a
 * screen showing an error can reload by itself (see OnServerBack in the UI).
 */
class ServerStatus(private val context: Context, private val api: RoxyApi, private val prefs: Prefs, private val scope: CoroutineScope) {

    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> get() = _online

    private val _backOnline = MutableStateFlow(0)
    val backOnline: StateFlow<Int> get() = _backOnline

    /**
     * Counts the moments a page that failed to load should try again: each return of the
     * server ([backOnline]), and each call that failed while the server turned out to be
     * there all along (see [Blips]). Pages listen to this one (OnServerBack in the UI).
     */
    private val _reloads = MutableStateFlow(0)
    val reloads: StateFlow<Int> get() = _reloads
    private val blips = Blips(now = { android.os.SystemClock.elapsedRealtime() })

    /**
     * Whether the device has a network at all. With one and the server silent, the phone is
     * away from home (or the server is down), not offline: the notices say which.
     */
    private val _hasNetwork = MutableStateFlow(true)
    val hasNetwork: StateFlow<Boolean> get() = _hasNetwork

    /**
     * Whether this app and the server can work together (see [Compat]): what the server
     * said last. Not Ok puts the "Update needed" / "The server needs updating" page over
     * the app; the next look that finds them matching takes it away.
     */
    private val _compat = MutableStateFlow(Compat.Verdict.Ok)
    val compat: StateFlow<Compat.Verdict> get() = _compat

    /** True while a player page is up on the phone: it shows its own "reconnecting" message. */
    val playerActive = MutableStateFlow(false)

    /** Runs each time the server answers again after being away (sync offline progress, resume downloads). */
    @Volatile var onBack: (() -> Unit)? = null

    @Volatile private var foreground = 0

    /** Fails calls at once while the server is away, on a look no older than [AwayGate.FRESH_MS]. */
    private val gate = AwayGate(now = { android.os.SystemClock.elapsedRealtime() }, probe = { api.reachableNow().also { scope.launch { if (it) markUp() else markDown() } } })
    private var probeJob: Job? = null

    init {
        // Called on OkHttp's threads: state changes happen on the scope's (main) thread.
        // While away, an answer is not taken at its word: the probe asks whether it is Roxy
        // answering (see isRoxyInfo) before the app says the server is back.
        api.onReachability = { ok ->
            if (!ok || !_online.value) { if (!ok && _online.value) blips.failed(); checkSoon() }
            else { gate.looked(true); blips.answered() }
        }
        api.onCompat = { v ->
            if (_compat.value != v) Timber.i("app and server: %s", v)
            _compat.value = v
        }
        // Signed out: the next server is another question.
        scope.launch { prefs.session.map { it.isLoggedIn }.distinctUntilChanged().collect { if (!it) _compat.value = Compat.Verdict.Ok } }
        api.awayGate = { prefs.session.value.isLoggedIn && gate.failNow(away = !_online.value) }
        watchNetwork()
    }

    /** Activities call this from onStart/onStop; the probe only repeats while something is on screen. */
    fun setForeground(on: Boolean) {
        foreground = (foreground + if (on) 1 else -1).coerceAtLeast(0)
        if (foreground > 0 && !_online.value) checkSoon()
    }

    /** Check now (a Retry button, a network change). */
    fun checkSoon() {
        scope.launch {
            // A probe between two looks (up to 30 s apart) starts over: Retry, a new network
            // or a failed call means "look now", not "at the next turn".
            if (probeJob?.isActive == true && !resting) return@launch
            probeJob?.cancel()
            probeJob = scope.launch { probe() }
        }
    }

    /** The probe is waiting for its next look (main thread only). */
    private var resting = false

    private fun markUp() {
        if (_online.value) return
        _online.value = true
        _backOnline.value++
        blips.forget()
        _reloads.value++
        Timber.i("server reachable again")
        runCatching { onBack?.invoke() }.onFailure { Timber.w(it, "server back handler") }
    }

    /** A look made for a call found the server gone: say so, and keep looking for it. */
    private fun markDown() {
        if (!_online.value) return
        _online.value = false
        Timber.w("server unreachable")
        checkSoon()
    }

    private suspend fun probe() {
        var wait = 3_000L
        while (scope.isActive) {
            if (!prefs.session.value.isLoggedIn) return
            if (api.reachable()) {
                gate.looked(true)
                val wasOnline = _online.value
                markUp()
                // A call failed, yet the server is there (the phone changed network or
                // address under it, a relayed link dropped it): nothing "came back", so the
                // page would keep its error until someone pressed Retry. Tell it to try
                // again. The short wait lets the page show its error first, or it would
                // not be listening yet.
                if (wasOnline && blips.retry()) { delay(RETRY_AFTER_MS); _reloads.value++; Timber.i("a call failed with the server there: pages retry") }
                return
            }
            gate.looked(false)
            if (_online.value) { _online.value = false; Timber.w("server unreachable") }
            // Off screen: stop; the next onStart (or a network change) checks again.
            if (foreground == 0) return
            resting = true
            try { delay(wait) } finally { resting = false }
            wait = (wait * 2).coerceAtMost(30_000L)
        }
    }

    /** A new network (Wi-Fi back, a switch from cellular) is the moment to look again. */
    private fun watchNetwork() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching {
            // The networks that are up now: none left means offline (asking the system for
            // "the active one" inside onLost can still name the one just lost).
            val up = java.util.Collections.synchronizedSet(HashSet<Network>())
            _hasNetwork.value = cm.activeNetwork != null
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    up += network; _hasNetwork.value = true
                    // With more than one way to the server, a new network may bring a
                    // better one (home Wi-Fi after Tailscale on mobile data): look.
                    if (!_online.value || prefs.session.value.knownAddresses.size > 1) checkSoon()
                }
                override fun onLost(network: Network) {
                    up -= network
                    _hasNetwork.value = up.isNotEmpty()
                    // Wi-Fi gone with mobile data still up (or nothing): find out which at once.
                    checkSoon()
                }
            })
        }.onFailure { Timber.w(it, "server status network callback") }
    }
}

/** How long after a failed call its page is told to try again (see [ServerStatus.reloads]). */
const val RETRY_AFTER_MS = 400L

/**
 * Calls that failed although the server is there. A phone that leaves Wi-Fi for mobile
 * data (or moves between the server's addresses) loses the calls in flight; the look that
 * follows finds the server, so it never counts as away and never "comes back": the page
 * that asked kept "Can't reach Roxy" until someone pressed Retry.
 *
 * [retry] says whether pages should try again by themselves: once per failure, and not
 * again until a call has been answered and [GAP_MS] has passed, so a call that fails
 * every time (and takes its page with it) is not asked for in a loop.
 */
class Blips(private val now: () -> Long) {
    private var pending = false
    private var answeredSince = true
    private var retriedAt = Long.MIN_VALUE

    /** A call to the server failed while the server was believed to be there. */
    @Synchronized fun failed() { pending = true }

    /** A call to the server was answered. */
    @Synchronized fun answered() { answeredSince = true }

    /** The server went away and came back: every page reloads for that anyway. */
    @Synchronized fun forget() { pending = false }

    /** A look found the server there: should the pages that failed try again? */
    @Synchronized fun retry(): Boolean {
        if (!pending) return false
        pending = false
        if (!answeredSince || (retriedAt != Long.MIN_VALUE && now() - retriedAt < GAP_MS)) return false
        answeredSince = false
        retriedAt = now()
        return true
    }

    companion object { const val GAP_MS = 15_000L }
}

/**
 * Whether a call to the server should fail without being sent. While the server is away a
 * call is refused at once if the last look ([probe], 3 s at most) was under [FRESH_MS] ago;
 * otherwise it waits for one new look, shared by every call that arrives meanwhile. So a
 * page opened away from home says "Can't reach Roxy" at once (3 s at worst) instead of
 * after the connect timeout, and a server that came back is noticed by the next call.
 *
 * A server believed to be there is looked at too, when nothing has been heard from it for
 * [TRUST_MS] or since the app started: the app opened away from home last saw the server
 * at home, and its first page otherwise waits out the connect timeout on its skeleton.
 * At home that look is one small request before the first call.
 */
class AwayGate(private val now: () -> Long, private val probe: () -> Boolean) {
    private var lookedAt = Long.MIN_VALUE
    private var answered = true

    /** The background probe's result, so a call right after it does not look again. */
    @Synchronized fun looked(ok: Boolean) { lookedAt = now(); answered = ok }

    @Synchronized fun failNow(away: Boolean): Boolean {
        val trust = if (away) FRESH_MS else TRUST_MS
        if (lookedAt == Long.MIN_VALUE || now() - lookedAt >= trust) looked(probe())
        return !answered
    }

    companion object {
        const val FRESH_MS = 10_000L
        /** How long an answer from the server is taken to mean it is still there. */
        const val TRUST_MS = 60_000L
    }
}

/** The words of the phone's offline notices: the strip over the bottom bar, and a page that cannot load. */
data class OfflineWords(val strip: String, val title: String, val body: String, /** One line for the notice over a Home made of downloads. */ val short: String)

/**
 * No network at all reads "You're offline"; a network with the server silent says so
 * instead (away from home, Tailscale off, the server down), since the fix differs. Either
 * way the last sentence says what still works: the [downloads] finished on this phone.
 */
fun offlineWords(hasNetwork: Boolean, downloads: Int): OfflineWords {
    val still = if (downloads > 0) "Your downloads still play." else "Episodes and movies you download play without it."
    return if (hasNetwork) OfflineWords(
        strip = "Can't reach your Roxy server",
        title = "Can't reach your server",
        body = "This phone has a connection, but your Roxy server isn't answering. You may be away from your home network or Tailscale. $still",
        short = "Showing what's downloaded on this phone.",
    ) else OfflineWords(
        strip = "No network connection",
        title = "You're offline",
        body = "Connect to Wi-Fi or mobile data to browse your library. $still",
        short = "Showing what's downloaded on this phone.",
    )
}

/** The words of the TV's notices while the server is away: the pill at the top, and a page that cannot load. */
data class TvOfflineWords(val pill: String, val title: String, val body: String)

/**
 * The TV has no downloads, so its notices only say what is wrong and what to check: the
 * TV's own connection when it has no network, the server when it has one.
 */
fun tvOfflineWords(hasNetwork: Boolean): TvOfflineWords = if (hasNetwork) TvOfflineWords(
    pill = "Can't reach your Roxy server  ·  Reconnecting…",
    title = "Can't reach your Roxy server",
    body = "This TV has a connection, but your Roxy server isn't answering. Check that the server is on and on the same network. This page loads by itself when it's back.",
) else TvOfflineWords(
    pill = "No network connection",
    title = "This TV is offline",
    body = "Check the TV's Wi-Fi or network cable. Roxy comes back by itself once it's connected.",
)

/**
 * Words for an error shown to people, as one text (see [errorWords], the one mapping of
 * docs/api/errors.md): a connection failure reads "Can't reach Roxy right now." instead
 * of "failed to connect to /192.168.1.50 (port 8096)…"; a refusal the server explains
 * reads in its words or the table's; a failure of the server's own reads "Roxy had a
 * problem loading [what]" with its reference on a line of its own (error audit PV-16,
 * TV-13: the reference used to be dropped, so nobody could find the cause in the log).
 */
fun friendlyError(t: Throwable, what: String? = null): String = errorWords(t, doing = what?.let { "loading $it" }).toString()

/** [friendlyError] for an admin's pages: the table's words an admin can act on ("Sonarr isn't answering. Check its address…"). */
fun adminError(t: Throwable, what: String? = null): String = errorWords(t, doing = what?.let { "loading $it" }, admin = true).toString()
