package tv.roxy.tv.data

import android.net.NetworkCapabilities

/**
 * What stands between this phone and Roxy, as the notices name it (Drew 2026-12-22, after a
 * flight: "if the phone has literally no wifi or mobile data it should be able to pick that
 * out"). Told apart because what helps differs, and because the first two need no asking:
 * with no network at all the server cannot be there.
 */
enum class Link {
    Online,
    /** No network, with airplane mode on (which by itself says nothing: Wi-Fi can be on in it). */
    Airplane,
    /** No Wi-Fi and no mobile data. */
    NoNetwork,
    /** A network the system itself got nowhere with (a plane's or a hotel's Wi-Fi before its sign-in page), and Roxy silent. */
    NoInternet,
    /** A network that works, and Roxy silent: away from home without Tailscale, or the server down. */
    ServerAway;

    /** The phone has no network at all: nothing is worth asking or waiting for. */
    val none: Boolean get() = this == Airplane || this == NoNetwork
}

/** The [Link] these add up to. */
fun linkOf(online: Boolean, hasNetwork: Boolean, airplane: Boolean, internet: Boolean): Link = when {
    online -> Link.Online
    !hasNetwork -> if (airplane) Link.Airplane else Link.NoNetwork
    !internet -> Link.NoInternet
    else -> Link.ServerAway
}

/**
 * The networks the phone has, as the system tells of them (by [N], the system's Network).
 * VPNs are not among them: Tailscale's stays up in airplane mode with nothing under it, and
 * the system calls it "the active network", so the app started on a plane believed it had one
 * and waited for the server at every page.
 */
internal class Networks<N : Any> {
    /** Each network and whether the system found the internet on it (null: it has not said yet). */
    private val up = LinkedHashMap<N, Boolean?>()

    @Synchronized fun up(n: N) { if (n !in up) up[n] = null }
    @Synchronized fun internet(n: N, found: Boolean) { up[n] = found }
    @Synchronized fun lost(n: N) { up.remove(n) }

    /** Everything that is up now, asked of the system anew: what was missed while the app was frozen in the background. */
    @Synchronized fun reset(now: Map<N, Boolean?>) { up.clear(); up.putAll(now) }

    @get:Synchronized val any: Boolean get() = up.isNotEmpty()

    /** Not until the system has said so of every one of them: one that has just come up is not called useless. */
    @get:Synchronized val internet: Boolean get() = up.isEmpty() || up.values.any { it != false }
}

/**
 * Whether a network with these capabilities can carry the app's calls by itself: not a VPN,
 * and not one for the phone's own use (IMS). The rule the system is asked by for the ones
 * that come and go too ([ServerStatus.watchNetwork]), so one counted here is heard going.
 */
internal fun carries(caps: NetworkCapabilities): Boolean =
    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
