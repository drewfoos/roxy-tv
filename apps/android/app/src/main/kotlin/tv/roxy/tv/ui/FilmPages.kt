package tv.roxy.tv.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.data.ServerAddress
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.detail.over

/**
 * The films' pages, read before they are opened: when the remote rests on a film's card,
 * when a finger is put down on one, and at the latest at the press that opens it, so that
 * the page is drawn with what it shows and not a moment before it. Everything here is on
 * the main thread.
 */
class FilmPages(
    private val api: RoxyApi, private val items: ItemCache, private val scope: CoroutineScope,
    /** The page's own pictures, as this device draws them. */
    private val pictures: (Item) -> List<PictureAsk> = { emptyList() },
    /** The posters of the page's first row that show when it opens. */
    private val posters: (FilmPage) -> List<PictureAsk> = { emptyList() },
    /** Fetch a picture to the disk alone, or make it ready to draw ([PicturesAhead]). */
    private val toDisk: (PictureAsk) -> Unit = {}, private val toMemory: (PictureAsk) -> Unit = {},
    /** Whose pages they are: what is watched and what is on a list is the profile's. */
    private val profile: () -> String? = { null },
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Reading(val answer: Deferred<FilmPage>, val at: Long, val version: Long, val profile: String?)

    private val young = LinkedHashMap<String, Reading>()
    private var resting: Job? = null
    /** Servers without the page in one answer (from before 2026-12-28), and when that was found. */
    private val older = HashMap<String, Long>()

    /** The remote stands on [item] (null: on something that is no film). Read after a moment: a remote on its way through a row stands on every card of it. */
    fun rest(item: Item?) {
        resting?.cancel()
        resting = null
        if (item == null || !item.isMovie || lacksIt()) return
        resting = scope.launch {
            delay(REST_MS)
            val page = runCatching { begin(item.id).answer.await() }.getOrNull() ?: return@launch
            // Pictures for a page that may never be opened, only where they cost nobody anything.
            if (atHome()) (pictures(page.item) + posters(page)).forEach(toDisk)
        }
    }

    /** A finger was put down on [item]: its page is asked for, and it is there a tenth of a second sooner. */
    fun touch(item: Item) {
        if (!item.isMovie || lacksIt()) return
        begin(item.id)
        if (atHome()) pictures(item).forEach(toDisk)
    }

    /** [item]'s page is opening. */
    fun opening(item: Item) {
        resting?.cancel()
        resting = null
        items.put(item)
        val page = if (lacksIt()) null else begin(item.id).answer
        pictures(item).forEach(toMemory)
        // (The row's posters as soon as their addresses are known, not when the row is laid out.)
        if (page != null) scope.launch { runCatching { page.await() }.onSuccess { posters(it).forEach(toMemory) } }
    }

    /**
     * The page of film [id]: with [first] (the page opens) the reading begun before it, when
     * there is a young one. Null when this server has no such answer: ask for its parts.
     */
    suspend fun read(id: String, first: Boolean): FilmPage? {
        if (lacksIt()) return null
        val begun = young.remove(id)?.takeIf { first && fresh(it) }
        return try {
            // One that was begun and did not come (the line, a moment ago) is asked for once more.
            begun?.answer?.let { runCatching { it.await() }.getOrElse { e -> if (e is CancellationException || e is ApiException && e.code == 404) throw e else null } }
                ?: begin(id).answer.await()
        } catch (e: ApiException) { if (e.code == 404) null else throw e } finally { young.remove(id) }
    }

    /** The server at this address has the film and not its page: it is from before there was one. */
    fun lacking() { older[api.baseUrl] = now() }
    private fun lacksIt(): Boolean = older[api.baseUrl]?.let { now() - it < OLDER_MS } == true

    private fun fresh(r: Reading) = now() - r.at < YOUNG_MS && r.version == items.version && r.profile == profile() && !(r.answer.isCompleted && r.answer.isCancelled)

    private fun begin(id: String): Reading {
        young[id]?.let { if (fresh(it)) return it }
        val version = items.version
        val reading = Reading(scope.async {
            api.filmPage(id).also {
                // (A film marked watched meanwhile: this is what it was before.)
                if (items.version == version) { items.put(it.item); movieSides.put(id, it.over(movieSides.get(id))) }
            }
        }, now(), version, profile())
        young.remove(id)
        young[id] = reading
        while (young.size > KEPT) young.remove(young.keys.first())
        return reading
    }

    private fun atHome(): Boolean {
        val host = ServerAddress.hostOf(api.baseUrl) ?: return false
        return ServerAddress.isHomeNetwork(host) && !ServerAddress.isTailnet(host)
    }

    companion object {
        /** How long the remote stands on a card before its page is read. */
        const val REST_MS = 200L
        /** A page read this long ago is opened with as it is; an older one is shown and read again behind it. */
        const val YOUNG_MS = 10_000L
        private const val OLDER_MS = 60 * 60_000L
        private const val KEPT = 6
    }
}

/** A finger held on [item]'s card for a moment asks for its page ([FilmPages.touch]); one that is on its way to scroll does not. */
@Composable
fun Modifier.readsAhead(item: Item?): Modifier {
    val pages = filmPages()
    if (item == null || !item.isMovie || pages == null) return this
    return pointerInput(item.id) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var ended = false
            withTimeoutOrNull(TOUCH_MS) { waitForUpOrCancellation(); ended = true }
            if (!ended) pages.touch(item)
        }
    }
}

/** The app's [FilmPages]; none in a test that draws a card without the app around it. */
@Composable
fun filmPages(): FilmPages? = (LocalContext.current.applicationContext as? RoxyApp)?.filmPages

/** As long as Android waits before a finger on something in a list counts as pressing it. */
private const val TOUCH_MS = 40L
