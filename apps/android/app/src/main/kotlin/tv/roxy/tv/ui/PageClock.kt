package tv.roxy.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * How long a page took from the press that opened it, a line in the app's log for every
 * opening, on whatever device it was: when its words were on screen, the big picture, the
 * logo, and each part that is read for it.
 *
 *     film page: words 38, picture 61, logo 44, cast 40, row 41, posters 120 (7) ms
 *     series page: words 40, picture 80, logo 61, seasons 41, play 41, episodes 41, stills 130 (3) ms
 *
 * `adb logcat | grep " page:"` reads it on the real TV, where nothing else measures it.
 */
internal object PageClock {
    /** A kind of page: its name, the parts it is whole with, and what its other pictures are called. */
    enum class Kind(val page: String, val parts: List<String>, val others: String?) {
        Film("film", listOf("words", "picture", "logo", "cast", "row"), "posters"),
        /** seasons: how many there are, and how many episodes each has, as the page goes on saying it; play: what Play plays. */
        Series("series", listOf("words", "picture", "logo", "seasons", "play", "episodes"), "stills"),
        /** A title of Discover's. more: an anime series' films, a film's cast and facts. */
        Title("title", listOf("words", "picture", "logo", "more"), null),
        Album("album", listOf("songs", "cover"), null),
    }

    private var now: Opening? = null
    private var job: Job? = null

    /** One opening's times, in ms from the press. */
    internal class Opening(val kind: Kind, val id: String, private val at: () -> Long) {
        private val from = at()
        private val marks = LinkedHashMap<String, Long>()
        /** What this one does not have (a film without a logo): nothing to wait for. */
        private val none = HashSet<String>()
        /** Its own pictures by address, where the address does not say it ([names]). */
        private val own = HashMap<String, String>()
        private var others = 0
        private var lastOther = 0L

        @Synchronized fun mark(what: String) { if (what !in marks) marks[what] = at() - from }

        /** The picture at [url] is this page's [what]; null: it has none. */
        @Synchronized fun names(what: String, url: String?) { if (url == null) none += what else { none -= what; own[url] = what } }

        /** A picture is in: this page's own, or one of the row's or the list's. */
        @Synchronized fun picture(url: String) {
            val mine = "/v1/items/$id/images/"
            when {
                url in own -> mark(own.getValue(url))
                mine !in url -> { others++; lastOther = at() - from }
                url.substringAfter(mine).startsWith("logo") -> mark("logo")
                else -> mark("picture")
            }
        }

        /** Everything has come, and no other picture in the last second. */
        @Synchronized fun whole(): Boolean = kind.parts.all { it in marks || it in none } && at() - from - lastOther > 1_000 && at() - from > 1_500

        @Synchronized fun line(): String {
            val said = kind.parts.map { "$it ${marks[it] ?: if (it in none) "none" else "-"}" }.toMutableList()
            if (kind.others != null) said += "${kind.others} ${if (others == 0) "-" else "$lastOther ($others)"}"
            return said.joinToString(", ", prefix = "${kind.page} page: ", postfix = " ms")
        }
    }

    /** The [kind] of page of [id] was chosen just now; its line is written when all of it is there, or after ten seconds. */
    fun open(kind: Kind, id: String, scope: CoroutineScope, at: () -> Long = android.os.SystemClock::elapsedRealtime) {
        job?.cancel()
        val o = Opening(kind, id, at)
        now = o
        job = scope.launch {
            var n = 0
            while (n++ < 40 && !o.whole()) delay(250)
            Timber.i(o.line())
            if (now === o) now = null
        }
    }

    fun mark(id: String, what: String) { now?.takeIf { it.id == id }?.mark(what) }
    fun names(id: String, what: String, url: String?) { now?.takeIf { it.id == id }?.names(what, url) }
    fun picture(url: String) { now?.picture(url) }
    /** The big cover of the album being opened is the one at [url] (its head is drawn for any page of songs). */
    fun cover(url: String?) { now?.takeIf { it.kind == Kind.Album }?.names("cover", url) }
}

/** Tells [PageClock] when each of [parts] of the page of [id] is on screen: the frame after it was laid out. */
@Composable
internal fun PageMarks(id: String, vararg parts: Pair<String, Boolean>) {
    for ((what, there) in parts) {
        LaunchedEffect(id, what, there) { if (there) { withFrameNanos { }; PageClock.mark(id, what) } }
    }
}
