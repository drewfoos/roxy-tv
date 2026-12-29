package tv.roxy.tv.ui

import android.content.Context
import coil3.Extras
import coil3.SingletonImageLoader
import coil3.decode.BlackholeDecoder
import coil3.getExtra
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.crossfade
import coil3.size.Scale
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap

/** A picture as a page is about to draw it: its address and the box it stands in, in px. [fills]: cut to the box, as a banner is; otherwise whole in it, as a logo. */
data class PictureAsk(val url: String, val width: Int, val height: Int, val fills: Boolean = true)

/**
 * Pictures fetched before the page that draws them asks for them, each once: whoever asks
 * for one that is on its way waits for it ([load]) and does not fetch it a second time,
 * which over a slow line made both late. That holds both ways: one being drawn already is
 * waited for by the fetch ahead of it.
 */
class PicturesAhead(private val context: Context) {
    /** One fetch; [after] is the one of the same picture before it, which it waits for. */
    internal class Fetch(val after: Fetch?) { @Volatile var job: Job? = null }

    private val under = ConcurrentHashMap<String, Fetch>()

    /** To the disk alone: the page may never be opened, and pictures held in memory push the list's own posters out of it. */
    fun toDisk(ask: PictureAsk): Unit = fetch(ask) { memoryCachePolicy(CachePolicy.DISABLED).decoderFactory(BlackholeDecoder.Factory()) }

    /** Made ready to draw: the page is opening. */
    fun toMemory(ask: PictureAsk): Unit = fetch(ask) { size(ask.width, ask.height).scale(if (ask.fills) Scale.FILL else Scale.FIT) }

    private fun fetch(ask: PictureAsk, how: ImageRequest.Builder.() -> Unit) {
        val fetch = Fetch(after = under[ask.url])
        under[ask.url] = fetch
        val job = SingletonImageLoader.get(context).enqueue(ImageRequest.Builder(context).data(ask.url).crossfade(false).apply { extras[AHEAD] = fetch }.apply(how).build()).job
        fetch.job = job
        job.invokeOnCompletion { under.remove(ask.url, fetch) }
    }

    /** The pictures being drawn that are on their way. */
    private val drawn = ConcurrentHashMap<String, CompletableJob>()

    /** Every picture the image loader is asked for goes through here (its interceptor); [go] fetches it. */
    suspend fun load(request: ImageRequest, go: suspend () -> ImageResult): ImageResult {
        waitFor(request)
        val url = request.data.toString()
        if (isAhead(request)) {
            drawn[url]?.join()
            return go()
        }
        val mine = Job()
        val first = drawn.putIfAbsent(url, mine) == null
        try { return go() } finally { if (first) drawn.remove(url, mine); mine.complete() }
    }

    /** Waits for the fetch ahead of [request]'s picture that is under way, if there is one. */
    suspend fun waitFor(request: ImageRequest) {
        if (under.isEmpty()) return
        val own = request.getExtra(AHEAD)
        val other = if (own != null) own.after else under[request.data.toString()]
        other?.job?.join()
    }

    companion object {
        private val AHEAD = Extras.Key<Fetch?>(default = null)
        /** Whether [request] is one of these fetches, and not a picture being drawn. */
        fun isAhead(request: ImageRequest): Boolean = request.getExtra(AHEAD) != null
    }
}
