package tv.roxy.tv.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import tv.roxy.tv.api.FoundBy
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.SearchFound

/**
 * Asks the server what the library has for the words of a search, once the typing has
 * rested for [restMs]. The server knows more than a title: its other names, who is in it,
 * its episodes, and a word spelled wrong. What a page shows meanwhile, and when the server
 * cannot be asked, is [searched]'s to say. Shared by the phone's search and the TV's.
 *
 * [ask] answers null when there is nobody to ask: the server away, or older than its search.
 */
class LibrarySearch(private val restMs: Long = 200, private val waitMs: Long = 10_000, private val ask: suspend (words: String) -> SearchFound?) : ViewModel() {
    /** What the server said to [words]; no [found] when it could not be asked. */
    data class Answer(val words: String, val found: SearchFound?)

    private val _answer = MutableStateFlow<Answer?>(null)
    val answer: StateFlow<Answer?> = _answer
    private var asked = ""
    private var job: Job? = null

    /** The words as they stand in the field. The same words again ask nothing. */
    fun look(words: String) {
        val now = words.trim()
        if (now != asked) search(now, rest = true)
    }

    /** The same words once more: the server is back, or something was watched since. */
    fun again() { if (asked.isNotEmpty()) search(asked, rest = false) }

    private fun search(words: String, rest: Boolean) {
        job?.cancel()
        asked = words
        if (words.isEmpty()) { _answer.value = null; return }
        job = viewModelScope.launch {
            if (rest) delay(restMs)
            val found = try {
                withTimeout(waitMs) { ask(words) }
            } catch (e: Exception) {
                // (Newer words took this search's place; its own time running out is a server that did not answer.)
                if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                Timber.w(e, "library search")
                null
            }
            // An answer that was there for these very words is better than none.
            if (found == null && _answer.value?.let { it.words == words && it.found != null } == true) return@launch
            _answer.value = Answer(words, found)
        }
    }
}

/** What a search page shows: [titles] null while there is nothing to go by yet. [over]: nothing more is coming for these words. */
data class Searched(
    val titles: List<Item>?, val episodes: List<Item> = emptyList(), val why: Map<String, FoundBy> = emptyMap(), val corrected: String = "", val over: Boolean = true,
) {
    val isEmpty: Boolean get() = titles.isNullOrEmpty() && episodes.isEmpty()
}

/**
 * What the page shows for the [words] in the field, null with none. The server's answer to
 * them, best first. Until it is there: its answer to what stood in the field a letter ago,
 * so that what is on the screen changes once a pause and not twice a letter; and before the
 * first answer, or with nobody to ask, the titles of [all] (the library as the app has it)
 * that have the words themselves.
 */
fun searched(words: String, all: List<Item>?, answer: LibrarySearch.Answer?): Searched? {
    val w = words.trim()
    if (w.isEmpty()) return null
    val found = answer?.found
    val these = answer?.words == w
    val before = answer != null && (w.startsWith(answer.words) || answer.words.startsWith(w))
    if (found != null && (these || (before && !found.isEmpty))) return Searched(found.titles, found.episodes, found.why, found.corrected, over = these)
    return Searched(all?.filter { matchesSearch(w, it.title, it.genres) }, over = these)
}

/** Why a search found a title whose name does not say it: said under its poster, in the place of its year. Null for a reason this app does not know. */
fun whyLine(why: FoundBy?): String? = when (why?.by) {
    "otherName" -> "Also called ${why.text}"
    "character", "person" -> "With ${why.text}"
    else -> null
}
