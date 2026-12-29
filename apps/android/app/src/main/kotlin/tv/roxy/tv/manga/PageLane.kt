package tv.roxy.tv.manga

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How many pages are fetched ahead at a time: an opening's two. */
private const val AT_ONCE = 2

enum class PageState { Coming, Here, Failed }

/**
 * The order pages are fetched in. What is on screen has the line to itself; when it is
 * there, what comes next follows, two at a time; and what is no longer wanted is stopped
 * ([fetch] is cancelled). All asked for together, the two pages looked at share the line
 * with the eight after them (the web's lane.ts, where it was measured: a volume took 4 s
 * to open at 10 Mbit/s, and 17 at 2). Used from the main thread, which [scope] runs on.
 */
class PageLane(private val scope: CoroutineScope, private val fetch: suspend (String) -> Unit) {
    private class One { var job: Job? = null }

    private val held = HashMap<String, One>()
    private var seen: List<String> = emptyList()
    private var ahead: List<String> = emptyList()
    private val states = mutableStateMapOf<String, PageState>()

    /** How [url] is doing, read by what draws it; null: not asked for. */
    fun state(url: String): PageState? = states[url]

    /** Whether it is here, or on its way. */
    fun has(url: String): Boolean = url in held

    fun want(seen: List<String>, ahead: List<String>) {
        this.seen = seen
        this.ahead = ahead
        for (url in held.keys.toList()) if (url !in seen && url !in ahead) drop(url)
        for (url in seen) {
            if (states[url] == PageState.Failed) drop(url) // looked at again: asked for again
            begin(url)
        }
        next()
    }

    /** Asks again for the pages on screen that did not come: the server is back. */
    fun again() {
        for (url in seen) if (states[url] == PageState.Failed) { drop(url); begin(url) }
        next()
    }

    /** Asks for [url] anew, whatever became of it. */
    fun again(url: String) {
        drop(url)
        begin(url)
    }

    fun close() {
        seen = emptyList()
        ahead = emptyList()
        for (url in held.keys.toList()) drop(url)
    }

    private fun next() {
        if (seen.any { states[it] == PageState.Coming }) return
        var coming = held.keys.count { states[it] == PageState.Coming }
        for (url in ahead) {
            if (coming >= AT_ONCE) break
            if (url in held) continue
            begin(url)
            if (states[url] == PageState.Coming) coming++
        }
    }

    private fun begin(url: String) {
        if (url in held) return
        val one = One()
        held[url] = one
        states[url] = PageState.Coming
        one.job = scope.launch {
            // (One that does not come says so where it is shown; the others need not wait for it.)
            val how = try { fetch(url); PageState.Here } catch (e: CancellationException) { throw e } catch (_: Exception) { PageState.Failed }
            if (held[url] === one) { states[url] = how; next() }
        }
    }

    private fun drop(url: String) {
        states.remove(url)
        held.remove(url)?.job?.cancel()
    }
}
