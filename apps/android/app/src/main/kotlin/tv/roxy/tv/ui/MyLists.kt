package tv.roxy.tv.ui

import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.detail.PageMemory

/**
 * My Lists as last read (the Watchlist, History), per profile, while the app runs: shown at
 * once when the page, or on the TV one of its tabs, is shown again, and read again behind
 * it (the new answer replaces it; a failed one leaves it). Each visit used to begin with
 * nothing, the phone's History with placeholders and the TV's lists blank, and wait for
 * the server, though the server answers in a few milliseconds: the wait was the device's
 * own round trip and its reading of up to 200 entries, every time, and on the TV every
 * time the focus moved from one tab to the other.
 */
internal object MyLists {
    private val kept = PageMemory<List<Item>>(8)

    /** The key of [list] ("watchlist", "history:200") for the profile signed in now. */
    fun key(app: RoxyApp, list: String): String = "${app.prefs.session.value.profileId ?: "-"}:$list"

    fun get(key: String): List<Item>? = kept.get(key)
    fun put(key: String, items: List<Item>) = kept.put(key, items)

    /**
     * Reads a list the page does not show yet (History while the Watchlist is shown), so
     * that the first move to it in a run is at once too. Not when it is kept already: the
     * tab reads it again itself when it is shown. A failure is left for the tab to say.
     */
    suspend fun readAhead(key: String, read: suspend () -> List<Item>) {
        if (get(key) != null) return
        runCatching { read() }.onSuccess { if (get(key) == null) put(key, it) }
    }

    /** For tests: every list forgotten. */
    fun forget() = kept.clear()
}
