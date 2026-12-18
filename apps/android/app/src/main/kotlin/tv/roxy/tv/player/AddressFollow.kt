package tv.roxy.tv.player

/**
 * The app moved to another of the server's addresses mid-episode (the phone left the home
 * Wi-Fi for Tailscale, or came home): whether the player reopens its stream there at once.
 *
 * The app's own calls follow the move (RoxyApi re-aims every request), the player did not:
 * mpv kept reading the address it was opened with, and its reconnects went to the same dead
 * one. Desktop mpv with the app's cache and reconnect options logged "Connection timed out"
 * to the old address for more than four minutes while the other one answered; in the app
 * that was minutes of the cache, then 45 s of spinner (the stall watch) before a reopen.
 * Kept apart from the session so it can be tested on the JVM.
 */
internal object AddressFollow {
    /** "scheme://host:port" of [url] (the port written out), or null: a file on the device, or no address at all. */
    fun originOf(url: String?): String? {
        val u = runCatching { java.net.URI(url?.trim() ?: return null) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
        val host = u.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val port = if (u.port > 0) u.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    /**
     * Reopen now: the player [streaming] from the server (not a file on the device) reads
     * [openUrl] from another place than the session's address [now], and nothing else is
     * opening it again already ([settled]: playing, not reconnecting, switching episode or
     * waiting for the server, which all open on the new address by themselves).
     */
    fun reopens(openUrl: String?, now: String, streaming: Boolean, settled: Boolean): Boolean {
        if (!streaming || !settled) return false
        val was = originOf(openUrl) ?: return false
        val goes = originOf(now) ?: return false
        return was != goes
    }
}
