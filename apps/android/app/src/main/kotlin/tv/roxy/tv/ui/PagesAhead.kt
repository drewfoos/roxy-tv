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
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.ServerAddress
import tv.roxy.tv.ui.nav.Route

/** A kind of page the server answers whole ([Pages] has them all), and what is done with such an answer. */
class PageKind<T : Any>(
    val name: String,
    /** Asks for the page of [id]. [shown]: what of it is on the screen, for a page that is read again (a series' season). */
    val ask: suspend (id: String, shown: String?) -> T,
    /** Takes note of an answer the moment it comes, for the page that opens after it. */
    val keep: (id: String, page: T) -> Unit = { _, _ -> },
    /**
     * The pictures the page opens with, as this device draws them: address for address what
     * the page itself asks for, or each would be fetched twice. Without the [page], those
     * that are known from the lists; with it, all of them.
     */
    val pictures: (id: String, page: T?) -> List<PictureAsk> = { _, _ -> emptyList() },
    /** Servers from before 2026-12-28 answer 404: the page is then read in its parts. */
    val inParts: Boolean = true,
)

/** The page a card leads to. */
data class PageRef<T : Any>(val kind: PageKind<T>, val id: String) { internal val key get() = kind.name + ":" + id }

/**
 * Pages read before they are opened: when the remote rests on a card, when a finger is put
 * down on one, and at the latest at the press that opens it, so that the page is drawn with
 * what it shows and not a moment before it.
 *
 * A reading nobody waits for is a guess, and there is one guess at a time: the next one
 * ends it. (The app's calls run on their coroutines' own threads: the HTTP client's limits,
 * which are for the pictures, would let any number of them out.)
 *
 * Everything here is on the main thread.
 */
class PagesAhead(
    private val scope: CoroutineScope,
    private val server: () -> String,
    /** Whose pages they are: what is watched, what is on a list and what was asked for is the profile's. */
    private val profile: () -> String? = { null },
    /** Grows when something was changed that pages show: what was read before that is old. */
    private val version: () -> Long = { 0 },
    /** Fetch a picture to the disk alone, or make it ready to draw ([PicturesAhead]). */
    private val toDisk: (PictureAsk) -> Unit = {}, private val toMemory: (PictureAsk) -> Unit = {},
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Reading(val key: String, val answer: Deferred<Any>, val at: Long, val version: Long, val profile: String?) {
        /** A page waits for it. */
        var wanted = false
    }

    private val young = LinkedHashMap<String, Reading>()
    private var guess: Reading? = null
    private var resting: Job? = null
    /** The kinds a server does not have, by its address, and when that was found. */
    private val older = HashMap<String, Long>()

    /** The remote stands on the card of [page] (null: on something that leads to none). Read after a moment: a remote on its way through a row stands on every card of it. */
    fun rest(page: PageRef<*>?) {
        resting?.cancel()
        resting = null
        if (page == null || lacks(page.kind)) return
        resting = scope.launch {
            delay(REST_MS)
            restingOn(page)
        }
    }

    private suspend fun <T : Any> restingOn(page: PageRef<T>) {
        val answer = answerOf(page, begin(page, wanted = false)) ?: return
        // Pictures for a page that may never be opened, only where they cost nobody anything.
        if (atHome()) page.kind.pictures(page.id, answer).forEach(toDisk)
    }

    /** A finger was put down on the card of [page]: it is asked for, and is there a tenth of a second sooner. */
    fun touch(page: PageRef<*>) {
        if (lacks(page.kind)) return
        begin(page, wanted = false)
        if (atHome()) page.kind.pictures(page.id, null).forEach(toDisk)
    }

    /** [page] is opening (null: a page of another sort is). */
    fun opening(page: PageRef<*>?) {
        resting?.cancel()
        resting = null
        if (page != null) open(page)
    }

    private fun <T : Any> open(page: PageRef<T>) {
        val known = page.kind.pictures(page.id, null)
        known.forEach(toMemory)
        if (lacks(page.kind)) return
        val reading = begin(page, wanted = true)
        // (The rest as soon as their addresses are known, not when the page is laid out.)
        scope.launch {
            val answer = answerOf(page, reading) ?: return@launch
            (page.kind.pictures(page.id, answer) - known.toSet()).forEach(toMemory)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> answerOf(page: PageRef<T>, reading: Reading): T? = try { reading.answer.await() as T } catch (e: CancellationException) { null } catch (e: Exception) { null }

    /**
     * [page]'s answer: with [first] (it opens) from the reading begun before it, when there
     * is a young one; otherwise asked for now, with what is [shown] of it. Null when this
     * server has no such answer: ask for its parts, and say so if they are there ([lacking]).
     */
    suspend fun <T : Any> read(page: PageRef<T>, first: Boolean, shown: String? = null): T? {
        if (lacks(page.kind)) return null
        val begun = young.remove(page.key)?.takeIf { first && fresh(it) }?.also { it.wanted = true }
        return try {
            // One that was begun and did not come (the line, a moment ago) is asked for once more.
            begun?.let { r -> runCatching { @Suppress("UNCHECKED_CAST") (r.answer.await() as T) }.getOrElse { e -> if (e is CancellationException || e is ApiException && e.code == 404) throw e else null } }
                ?: asked(page, shown)
        } catch (e: ApiException) { if (e.code == 404 && page.kind.inParts) null else throw e }
    }

    private suspend fun <T : Any> asked(page: PageRef<T>, shown: String?): T {
        val before = version()
        val whose = profile()
        // (Something was marked watched meanwhile: this is what it was before.)
        return page.kind.ask(page.id, shown).also { if (version() == before && profile() == whose) page.kind.keep(page.id, it) }
    }

    /** The server has what [kind]'s page is about and not the page: it is from before there was one. */
    fun lacking(kind: PageKind<*>) { if (!lacks(kind)) older[at(kind)] = now() }
    private fun lacks(kind: PageKind<*>): Boolean = older[at(kind)]?.let { now() - it < OLDER_MS } == true
    private fun at(kind: PageKind<*>) = kind.name + "@" + server()

    private fun fresh(r: Reading) = now() - r.at < YOUNG_MS && r.version == version() && r.profile == profile() && !(r.answer.isCompleted && r.answer.isCancelled)

    private fun <T : Any> begin(page: PageRef<T>, wanted: Boolean): Reading {
        val key = page.key
        val reading = young[key]?.takeIf(::fresh) ?: Reading(key, scope.async { asked(page, null) }, now(), version(), profile()).also {
            young.remove(key)
            young[key] = it
        }
        val other = guess?.takeIf { it !== reading && !it.wanted && it.answer.isActive }
        if (other != null) {
            other.answer.cancel()
            young.remove(other.key, other)
        }
        if (wanted) reading.wanted = true
        guess = reading.takeIf { !it.wanted }
        while (young.size > KEPT) young.remove(young.keys.first())
        return reading
    }

    private fun atHome(): Boolean {
        val host = ServerAddress.hostOf(server()) ?: return false
        return ServerAddress.isHomeNetwork(host) && !ServerAddress.isTailnet(host)
    }

    companion object {
        /** How long the remote stands on a card before its page is read. */
        const val REST_MS = 200L
        /** A page read this long ago is opened with as it is; an older one is read again. */
        const val YOUNG_MS = 10_000L
        private const val OLDER_MS = 60 * 60_000L
        private const val KEPT = 6
    }
}

/** A finger held on the card of [page] for a moment asks for it ([PagesAhead.touch]); one that is on its way to scroll does not. */
@Composable
fun Modifier.readsAhead(page: PageRef<*>?): Modifier {
    val ahead = pages()?.ahead
    if (page == null || ahead == null) return this
    return pointerInput(page) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var ended = false
            withTimeoutOrNull(TOUCH_MS) { waitForUpOrCancellation(); ended = true }
            if (!ended) ahead.touch(page)
        }
    }
}

@Composable fun Modifier.readsAhead(item: Item?): Modifier = readsAhead(pages()?.of(item))
@Composable fun Modifier.readsAlbum(id: String): Modifier = readsAhead(pages()?.at(Route.MusicAlbum(id)))

/** The app's [Pages]; none in a test that draws a card without the app around it. */
@Composable
fun pages(): Pages? = (LocalContext.current.applicationContext as? RoxyApp)?.pages

/** As long as Android waits before a finger on something in a list counts as pressing it. */
private const val TOUCH_MS = 40L
