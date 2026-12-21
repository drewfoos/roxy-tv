package tv.roxy.tv.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.atomic.AtomicBoolean

/** A response read whole: its status, body text and headers (a refusal's code and reference ride in them too). */
class Fetched(val code: Int, val ok: Boolean, val text: String, val headers: okhttp3.Headers = okhttp3.Headers.headersOf())

/**
 * Runs [req] and reads its body, and stops the HTTP call when the coroutine is cancelled.
 * A blocking execute() went on to the end after its caller had given up (a season switched
 * away from, a page read replaced by a newer one): a 20000-episode list was still downloaded
 * and parsed for nothing. A watcher beside the call cancels it, which makes execute() and
 * the body read throw at once. Still execute(), not OkHttp's queue: the queue's per-host
 * limit is shared with images and would hold JSON calls behind them.
 */
suspend fun OkHttpClient.fetch(req: Request): Fetched = withContext(Dispatchers.IO) {
    val call = newCall(req)
    val done = AtomicBoolean(false)
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { if (!done.get()) call.cancel() }
    }
    try {
        call.execute().use { Fetched(it.code, it.isSuccessful, it.body.string(), it.headers) }
            .also { ensureActive() } // given up while the last bytes came in: not handed on
    } catch (e: java.io.IOException) {
        // Stopped because the caller gave up: that is a cancellation, not a network error
        // (as an error it would be shown, "Couldn't load", for a season already left).
        ensureActive()
        throw e
    } finally {
        done.set(true)
        watcher.cancel()
    }
}

/**
 * [parse] of a body, unless the caller has given up meanwhile: a cancel landing between the
 * read and the parse would otherwise parse (a long list: most of the work) for nothing. The
 * parse itself cannot be interrupted; this is the last point to skip it.
 */
suspend fun <T> parseUnlessCancelled(text: String, parse: (String) -> T): T {
    currentCoroutineContext().ensureActive()
    return parse(text)
}
