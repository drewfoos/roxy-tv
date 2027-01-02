package tv.roxy.tv.listen

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.roxy.tv.api.EpisodesAsked
import tv.roxy.tv.api.ListenEpisodes
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.data.friendlyError

/** What of a podcast's episodes is looked at. */
data class EpisodesOf(val q: String = "", val oldest: Boolean = false, val unfinished: Boolean = false)

/**
 * A podcast's episodes as its page shows them: some at first, more as the end comes near
 * (there are podcasts with thousands). The web's rules (apps/web/src/listen/useEpisodes.ts).
 * It outlives the page: one that goes to an episode and comes back finds the list, and its
 * place in it, as they were.
 */
@Stable
class Episodes(private val scope: CoroutineScope, private val ask: suspend (EpisodesAsked) -> ListenEpisodes) {
    var of by mutableStateOf<EpisodesOf?>(null)
        private set
    /** Null: not read yet, as it is asked for now. */
    var list by mutableStateOf<List<ListenItem>?>(null)
        private set
    var total by mutableStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    val left: Boolean get() = (list?.size ?: 0) < total

    private suspend fun part(what: EpisodesOf, from: Int, count: Int) = ask(EpisodesAsked(from, count, what.q, if (what.oldest) "oldest" else "newest", what.unfinished))

    private fun reading(what: suspend () -> Unit) {
        job?.cancel()
        busy = true
        job = scope.launch {
            try {
                what()
                error = null
            } catch (e: CancellationException) {
                throw e // (another question took this one's place, and it is busy with that)
            } catch (e: Exception) {
                error = friendlyError(e, "its episodes")
            }
            busy = false
        }
    }

    /** Shows [what]: read from its beginning, unless that is what is here already. */
    fun show(what: EpisodesOf) {
        if (of == what && (list != null || busy)) return
        of = what
        list = null
        total = 0
        error = null
        again()
    }

    /** Reads again as many as are shown. */
    fun again() {
        val what = of ?: return
        reading {
            val want = maxOf(PAGE, list?.size ?: 0)
            var all = emptyList<ListenItem>()
            var there: Int
            do {
                val r = part(what, all.size, minOf(MOST, want - all.size))
                there = r.total
                if (r.episodes.isEmpty()) break
                all = (all + r.episodes).distinctBy { it.id }
            } while (all.size < minOf(want, there))
            total = if (all.isEmpty()) 0 else there
            list = all
        }
    }

    fun more() {
        val what = of ?: return
        val here = list ?: return
        if (busy || !left) return
        reading {
            val r = part(what, here.size, PAGE)
            // (One came or went meanwhile, and the parts moved by it: none is shown twice, and where the last of them
            // has been sent the list is as long as it gets, whatever the server counts: else its end asked without end.)
            val all = (here + r.episodes).distinctBy { it.id }
            total = if (all.size == here.size || here.size + r.episodes.size >= r.total) all.size else r.total
            list = all
        }
    }

    companion object {
        const val PAGE = 50
        /** The most the server sends at once. */
        const val MOST = 200
    }
}
