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
 * How long a film's page took from the press that opened it, a line in the app's log for
 * every opening, on whatever device it was: the words on screen, the big picture, the logo,
 * who is in it, the row of what is like it, and the last poster of that row that shows.
 *
 *     film page: words 38, picture 61, logo 44, cast 40, row 41, posters 120 (7) ms
 *
 * `adb logcat | grep "film page:"` reads it on the real TV, where nothing else measures it.
 */
internal object FilmClock {
    private var now: Opening? = null
    private var job: Job? = null

    /** One opening's times, in ms from the press. */
    internal class Opening(val id: String, private val at: () -> Long) {
        private val from = at()
        private val marks = LinkedHashMap<String, Long>()
        private var posters = 0
        private var lastPoster = 0L

        @Synchronized fun mark(what: String) { if (what !in marks) marks[what] = at() - from }

        /** A picture is in: this film's own by its kind, anything else is a poster of the row. */
        @Synchronized fun picture(url: String) {
            val own = "/v1/items/$id/images/"
            when {
                own !in url -> { posters++; lastPoster = at() - from }
                url.substringAfter(own).startsWith("logo") -> mark("logo")
                else -> mark("picture")
            }
        }

        /** Everything has come, and no poster in the last second. */
        @Synchronized fun whole(): Boolean = WANTED.all { it in marks } && at() - from - lastPoster > 1_000 && at() - from > 1_500

        @Synchronized fun line(): String =
            (WANTED.map { "$it ${marks[it] ?: "-"}" } + "posters ${if (posters == 0) "-" else "$lastPoster ($posters)"}").joinToString(", ", prefix = "film page: ", postfix = " ms")
    }

    private val WANTED = listOf("words", "picture", "logo", "cast", "row")

    /** The film with [id] was chosen just now; its line is written when all of it is there, or after ten seconds. */
    fun open(id: String, scope: CoroutineScope, at: () -> Long = android.os.SystemClock::elapsedRealtime) {
        job?.cancel()
        val o = Opening(id, at)
        now = o
        job = scope.launch {
            var n = 0
            while (n++ < 40 && !o.whole()) delay(250)
            Timber.i(o.line())
            if (now === o) now = null
        }
    }

    fun mark(id: String, what: String) { now?.takeIf { it.id == id }?.mark(what) }
    fun picture(url: String) { now?.picture(url) }
}

/** Tells [FilmClock] when a part of the film's page is on screen: the frame after it was laid out. */
@Composable
internal fun FilmMarks(id: String, words: Boolean, cast: Boolean, row: Boolean) {
    for ((what, there) in listOf("words" to words, "cast" to cast, "row" to row)) {
        LaunchedEffect(id, what, there) { if (there) { withFrameNanos { }; FilmClock.mark(id, what) } }
    }
}
