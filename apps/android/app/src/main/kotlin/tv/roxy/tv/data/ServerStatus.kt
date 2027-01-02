package tv.roxy.tv.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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

    /** Whether airplane mode is on (Wi-Fi can be on in it, as on a plane that has some). */
    private val _airplane = MutableStateFlow(false)
    val airplane: StateFlow<Boolean> get() = _airplane

    /** Whether the system found the internet on a network the phone has (false: a plane's Wi-Fi before its sign-in page). */
    private val _internet = MutableStateFlow(true)
    val internet: StateFlow<Boolean> get() = _internet

    /** What stands between the phone and Roxy just now (see [Link]). */
    val link: Link get() = linkOf(_online.value, _hasNetwork.value, _airplane.value, _internet.value)

    private val networks = Networks<Network>()
    /** The server answered with no network the system tells of: its word is not gone by on this device. */
    private var trusted = true
    private var goneAt = 0L
    private var goneJob: Job? = null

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

    /** How [look] asks; a test answers in its place. */
    internal var asks: suspend () -> Boolean = { api.reachable() }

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
        scope.launch { prefs.session.map { it.isLoggedIn }.distinctUntilChanged().collect { if (!it) _compat.value = Compat.Verdict.Ok else if (!_hasNetwork.value) markDown() } }
        // With no network at all nothing is asked and nobody waits: a call fails as it is made.
        api.awayGate = { prefs.session.value.isLoggedIn && (!_hasNetwork.value || gate.failNow(away = !_online.value)) }
        watchNetwork()
    }

    /** Activities call this from onStart/onStop; the probe only repeats while something is on screen. */
    fun setForeground(on: Boolean) {
        foreground = (foreground + if (on) 1 else -1).coerceAtLeast(0)
        // What went by while the app was in the background (frozen, it hears of nothing).
        if (on) lookAtNetworks()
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

    /**
     * Asks now whether the server answers, for what has to know before it goes on (the music's
     * player, about a song that failed), and the whole app goes by the answer: calls are let
     * through again, or not. Asked past this, the server was "there" to the music while every
     * call it made was still refused unsent on the look before, and two good songs were passed
     * over as "could not be played" as the line came back (music audit 2026-12-27, MA-1).
     */
    suspend fun look(): Boolean {
        val answers = asks()
        gate.looked(answers)
        if (answers) markUp() else markDown()
        return answers && _online.value
    }

    /** The probe is waiting for its next look (main thread only). */
    private var resting = false

    private fun markUp() {
        if (!_hasNetwork.value) {
            // An answer that was on its way as the network went says nothing; one that comes
            // long after it does: the system does not tell of what this device goes by.
            if (android.os.SystemClock.elapsedRealtime() - goneAt < DISTRUST_MS) return
            trusted = false; _hasNetwork.value = true
            Timber.w("the server answers with no network the system tells of")
        }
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
            val answers = api.reachable()
            val wasOnline = _online.value
            if (answers) markUp()
            // (An answer that was on its way as the last network went is not gone by, see markUp: the looking goes on.)
            if (answers && _online.value) {
                gate.looked(true)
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

    /**
     * Asks the system which networks are up and whether airplane mode is on, and goes by it
     * at once: the app starting, or come back to the front.
     */
    private fun lookAtNetworks() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            @Suppress("DEPRECATION") // (its successor only tells of changes, and the start must not wait for one)
            val now = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.takeIf(::carries)?.let { n to it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } }.toMap<Network, Boolean?>()
            // The one in use counts whatever else the system says or leaves out about it, but for a VPN with nothing under it.
            val active = cm.activeNetwork
            networks.reset(if (now.isEmpty() && active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) mapOf(active to null) else now)
            _airplane.value = airplaneOn()
            networksChanged(settled = true)
        }.onFailure { Timber.w(it, "the networks that are up") }
    }

    private fun airplaneOn(): Boolean = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) != 0 }.getOrDefault(false)

    /**
     * Airplane mode with the Wi-Fi off as well: no network can take over from the one that
     * went. (Airplane mode by itself says nothing: Wi-Fi can be on in it, and Roxy is there
     * over it as ever. Drew 2026-12-22: "you can have airplane mode on and still have wifi".)
     */
    private fun radiosOff(): Boolean = _airplane.value &&
        runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.WIFI_ON, 0) }.getOrDefault(0) !in WIFI_IS_ON

    /**
     * The networks are others than they were. None left: the server is away, said at once and
     * not after asking it. Between a Wi-Fi that went and the network that takes over there can
     * be none for a moment ([GONE_AFTER_MS]); not with every radio off ([radiosOff]), and not
     * when the system was just asked ([settled]).
     */
    private fun networksChanged(settled: Boolean = false) {
        _internet.value = networks.internet
        goneJob?.cancel()
        if (networks.any) trusted = true
        if (networks.any || !trusted) { _hasNetwork.value = true; return }
        if (!_hasNetwork.value) return
        if (settled || radiosOff()) return networkGone()
        goneJob = scope.launch { delay(GONE_AFTER_MS); if (!networks.any) networkGone() }
    }

    private fun networkGone() {
        _hasNetwork.value = false
        goneAt = android.os.SystemClock.elapsedRealtime()
        gate.looked(false)
        Timber.i("no network%s", if (_airplane.value) " (airplane mode)" else "")
        if (prefs.session.value.isLoggedIn) markDown()
    }

    /** A new network (Wi-Fi back, a switch from cellular) is the moment to look again. */
    private fun watchNetwork() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        lookAtNetworks()
        // Airplane mode switched on: the networks go one by one after it, and each is then gone at once.
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) { _airplane.value = airplaneOn(); networksChanged() }
            }, IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { Timber.w(it, "airplane mode") }
        // (A request made so leaves VPNs out by itself.)
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching {
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    networks.up(network); scope.launch { networksChanged() }
                    // With more than one way to the server, a new network may bring a
                    // better one (home Wi-Fi after Tailscale on mobile data): look.
                    if (!_online.value || prefs.session.value.knownAddresses.size > 1) checkSoon()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    networks.internet(network, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)); scope.launch { networksChanged() }
                }
                override fun onLost(network: Network) {
                    networks.lost(network); scope.launch { networksChanged() }
                    // Wi-Fi gone with mobile data still up: is the server there that way?
                    if (networks.any) checkSoon()
                }
            })
        }.onFailure { Timber.w(it, "server status network callback") }
    }
}

/** The system's Wi-Fi setting while it is on: on, and on in airplane mode. (Off: 0, and 3 while airplane mode keeps it off.) */
private val WIFI_IS_ON = setOf(1, 2)

/** How long the phone is without a network before it is called offline: Wi-Fi left for mobile data has none for a moment. */
const val GONE_AFTER_MS = 1_200L

/** An answer sooner than this after the last network went was on its way before (a look takes 3.5 s at most). */
const val DISTRUST_MS = 10_000L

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

/** The words of the phone's offline notices: said in passing ([strip]), a page that cannot load ([title], [body]), a page made of what is on the phone ([short]). */
data class OfflineWords(val strip: String, val title: String, val body: String, val short: String)

/** What is wrong, by what it is ([Link]): its name and one line on it that says what helps. */
internal fun linkWords(link: Link): Pair<String, String> = when (link) {
    Link.Airplane -> "You're offline" to "Airplane mode is on, with no Wi-Fi."
    Link.NoNetwork -> "You're offline" to "This phone has no Wi-Fi or mobile data."
    Link.NoInternet -> "No internet" to "This network has no internet. It may want you to sign in first."
    Link.ServerAway, Link.Online -> "Can't reach your server" to "Roxy isn't answering. Away from home? Check that Tailscale is on."
}

/**
 * The shows side's words for [link] (the music's are musicAwayWords): what is wrong on one
 * line, and on the next what still works, the [downloads] finished on this phone.
 */
fun offlineWords(link: Link, downloads: Int): OfflineWords {
    val (title, why) = linkWords(link)
    val still = if (downloads > 0) "Your downloads are ready to watch." else "Nothing is downloaded on this phone yet."
    return OfflineWords(strip = if (link == Link.NoInternet) "This network has no internet" else if (link.none) "You're offline" else "Can't reach your Roxy server", title = title, body = "$why\n$still", short = "Showing what's downloaded")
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
