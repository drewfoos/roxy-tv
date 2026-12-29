package tv.roxy.tv.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.Alike
import tv.roxy.tv.ui.PageRef
import tv.roxy.tv.ui.Pages
import tv.roxy.tv.ui.alikeOf

data class MovieUiState(val loading: Boolean = true, val error: String? = null, val movie: Item? = null, val sides: MovieSides = MovieSides())

/**
 * What a title's page read last time, kept while the app runs (the last 40 titles): the
 * page opens with it in place and reads again behind it, so what was there a minute ago
 * does not arrive a moment after the page a second time.
 */
internal class PageMemory<T : Any>(private val keep: Int = 40) {
    private val map = object : LinkedHashMap<String, T>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > keep
    }
    @Synchronized fun get(id: String): T? = map[id]
    @Synchronized fun put(id: String, value: T) { map[id] = value }
    @Synchronized fun remove(id: String) { map.remove(id) }
    @Synchronized fun clear() = map.clear()
}

/**
 * What stands on a film's page beside the film: the series it belongs to, what is like it,
 * its extras, who made it. Null: not known yet.
 */
data class MovieSides(
    val partOf: List<Item>? = null,
    val similar: List<DiscoverItem>? = null,
    /** What is like it could not be read (its list then holds what the film belongs to alone). */
    val similarFailed: Boolean = false,
    val extras: List<Item> = emptyList(),
    val details: ItemDetails? = null,
    /** [details] were asked for and answered, or will not come: nothing holds a place for them any more. */
    val detailsKnown: Boolean = false,
) {
    /** "More like this" in its order, or null until both its halves are known: no card of it moves along when the second comes. */
    val alike: List<Alike>? by lazy { if (partOf == null || similar == null) null else alikeOf(partOf, similar) }
}

/** The sides as last read ([PageMemory]). */
internal val movieSides = PageMemory<MovieSides>()

/** This page laid over what was known of its sides: a part it does not have yet leaves the one there was. */
internal fun FilmPage.over(was: MovieSides?): MovieSides {
    val before = was ?: MovieSides()
    return before.copy(
        partOf = partOf, similar = similar ?: before.similar, similarFailed = similar == null && before.similarFailed,
        extras = extras, details = details ?: before.details, detailsKnown = details != null || before.detailsKnown,
    )
}

/** A film's page: read in one answer ([Pages], which has often begun before the page opened), or from an older server in five. */
class MovieViewModel(private val api: RoxyApi, private val movieId: String, private val pages: Pages, initial: Item? = null) : ViewModel() {
    private val _state = MutableStateFlow(MovieUiState(movie = initial, sides = movieSides.get(movieId) ?: MovieSides()))
    val state: StateFlow<MovieUiState> = _state

    /** The sides this page has asked for by themselves (they are read once a page, not at every return from the player); one that failed is asked for again. */
    private val asked = HashSet<String>()
    private var loads = 0

    fun load() {
        val first = loads++ == 0
        viewModelScope.launch {
            runCatching { pages.ahead.read(PageRef(pages.film, movieId), first) }
                .onSuccess { page -> if (page != null) put(page) else inParts() }
                .onFailure { failed(it) }
        }
    }

    private fun put(page: FilmPage) {
        val sides = page.over(_state.value.sides)
        _state.value = MovieUiState(loading = false, movie = page.item, sides = sides)
        movieSides.put(movieId, sides)
        // What the server had not read itself yet: these wait for it.
        if (page.similar == null) similar()
        if (page.details == null) details()
    }

    private suspend fun inParts() {
        runCatching { api.item(movieId) }
            .onSuccess { _state.value = _state.value.copy(loading = false, error = null, movie = it); pages.ahead.lacking(pages.film) }
            .onFailure { failed(it) }
        side("related", { api.related(movieId).partOf }) { r -> copy(partOf = r.getOrNull() ?: partOf ?: emptyList()) }
        similar()
        // Trailers, featurettes and the like (an older server has none to list).
        side("extras", { api.extras(movieId) }) { r -> copy(extras = r.getOrNull() ?: extras) }
        details()
    }

    /** A failed reload keeps the page; only a first load shows the error. */
    private fun failed(t: Throwable) {
        Timber.e(t, "movie load failed")
        if (_state.value.movie == null || _state.value.loading) _state.value = MovieUiState(loading = false, error = tv.roxy.tv.data.friendlyError(t, "this movie"), sides = _state.value.sides)
    }

    private fun similar() = side("similar", { api.similar(movieId) }) { r -> copy(similar = r.getOrNull() ?: similar ?: emptyList(), similarFailed = r.isFailure && similar.isNullOrEmpty()) }
    private fun details() = side("details", { api.itemDetails(movieId) }) { r -> copy(details = r.getOrNull() ?: details, detailsKnown = true) }

    private fun <T> side(what: String, ask: suspend () -> T, put: MovieSides.(Result<T>) -> MovieSides) {
        if (!asked.add(what)) return
        viewModelScope.launch {
            val answer = runCatching { ask() }.onFailure { Timber.w(it, "film: %s load failed", what); asked.remove(what) }
            val sides = _state.value.sides.put(answer)
            _state.value = _state.value.copy(sides = sides)
            movieSides.put(movieId, sides)
        }
    }
}
