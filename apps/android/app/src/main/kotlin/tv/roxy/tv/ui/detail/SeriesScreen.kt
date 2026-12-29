package tv.roxy.tv.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.ItemsResponse
import tv.roxy.tv.api.RelatedEntry
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.Section
import tv.roxy.tv.api.SeriesPage
import tv.roxy.tv.ui.PageRef
import tv.roxy.tv.ui.Pages

data class SeriesUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val series: Item? = null,
    val seasons: List<Item> = emptyList(),
    val selectedSeason: Int = 0,
    val episodes: List<Item> = emptyList(),
    val episodesLoading: Boolean = false,
    /**
     * The shown entry's list could not be read whole (episodeRows): the screens say "Some
     * episodes could not be loaded (N of M)" with a retry, instead of a partial list passing
     * for the season. [episodesExpected] is M.
     */
    val episodesIncomplete: Boolean = false,
    val episodesExpected: Int = 0,
    /**
     * The list could not be read at all (a failed request): the screens say "Couldn't load
     * the episodes" with a retry. Three states: loaded, part loaded ([episodesIncomplete]),
     * failed (this); see withEpisodes.
     */
    val episodesError: String? = null,
    /** Movies / OVAs / side stories of this franchise the provider links (More like this). */
    val related: List<RelatedEntry> = emptyList(),
    /**
     * Episodes per entry of [seasons] that is not a season of its own (a group of
     * specials, a film), by its id: the season list shows them as counts.
     */
    val sectionCounts: Map<String, Int> = emptyMap(),
    /** What the season list says under such an entry instead of a count ("Film · 2014"). */
    val sectionLabels: Map<String, String> = emptyMap(),
    /** The show's trailers, featurettes and other extras. */
    val extras: List<Item> = emptyList(),
    /** The "Extras" entry is selected instead of a season. */
    val showExtras: Boolean = false,
    /** What Play plays, across all seasons (null until the episode list is in). */
    val upNext: Item? = null,
    /** The server has said what comes next (or that it cannot): until then Play's words are not final. */
    val upNextKnown: Boolean = false,
    /** Rows that do not show their own episode number (see [rowNumbersFor]): id -> number shown, null for none. */
    val rowNumbers: Map<String, Int?> = emptyMap(),
    /** How many episodes each season has, by its id, where the page came in one answer; empty: each is asked for. */
    val seasonCounts: Map<String, Int> = emptyMap(),
    /**
     * What is behind the page's other tabs and its season list, where it came with the page:
     * what is like it, who made it, the title as Discover has it. Null: not known, and asked
     * for where it is shown.
     */
    val similar: List<DiscoverItem>? = null,
    val details: ItemDetails? = null,
    val discover: DiscoverDetail? = null,
)

/** With what [page] says beside the episodes; a part it does not have yet leaves the one there was. */
private fun SeriesUiState.beside(page: SeriesPage?): SeriesUiState = if (page == null) this else copy(
    seasonCounts = page.counts, similar = page.similar ?: similar, details = page.details ?: details, discover = page.discover ?: discover,
)

/** The number a row shows: [SeriesUiState.rowNumbers] when it says, else the episode's own. */
fun SeriesUiState.rowNumber(ep: Item): Int? = if (rowNumbers.containsKey(ep.id)) rowNumbers[ep.id] else ep.indexAired ?: ep.indexAbsolute

/**
 * Rows numbered other than by their own episode number: a group of specials by place (1,
 * 2, 3: the TheTVDB numbers files carry, KonoSuba's 3 to 7, mean nothing on screen), a
 * film's row not at all. A season's rows keep their own numbers (empty map).
 */
fun rowNumbersFor(source: SectionSource?, rows: List<Item>): Map<String, Int?> = when (source) {
    is SectionSource.Specials -> rows.mapIndexed { i, ep -> ep.id to (i + 1) }.toMap()
    is SectionSource.Movie -> rows.associate { it.id to null }
    null -> emptyMap()
}

/** An entry's rows, how many it should have, and whether they are all there. */
data class EpisodeRows(val items: List<Item>, val expected: Int, val complete: Boolean)

/**
 * The rows of an entry from the episodes read for it: a season's (or a flat show's) in
 * order, as complete as the read was; a group of specials, the ones the section names, in
 * its order, complete only when the read was and every named one came (an id missing from
 * the read would otherwise just not be there, the group shorter with nothing said).
 */
fun episodeRows(source: SectionSource?, read: ItemsResponse): EpisodeRows = when (source) {
    is SectionSource.Specials -> {
        val byId = read.items.associateBy { it.id }
        val rows = source.episodeIds.mapNotNull { byId[it] }
        EpisodeRows(rows, source.episodeIds.size, read.complete && rows.size == source.episodeIds.size)
    }
    is SectionSource.Movie -> EpisodeRows(read.items, 1, read.complete && read.items.isNotEmpty())
    null -> EpisodeRows(
        read.items.sortedWith(compareBy({ it.seasonAired ?: 0 }, { it.indexAired ?: it.indexAbsolute ?: 0 })),
        maxOf(read.total, read.items.size), read.complete,
    )
}

/**
 * The page with an entry's list as it came: loaded (the rows), part loaded (the rows there
 * are, incomplete, of how many), or failed (no rows: the last entry's must not stay under
 * this one's name; an error to retry). A failed read used to leave the screen as it was,
 * with nothing to say it had failed.
 */
fun SeriesUiState.withEpisodes(result: Result<EpisodeRows>, numbers: (List<Item>) -> Map<String, Int?>): SeriesUiState =
    result.fold(
        onSuccess = { rows ->
            copy(
                episodes = rows.items, episodesLoading = false, rowNumbers = numbers(rows.items),
                episodesIncomplete = !rows.complete, episodesExpected = rows.expected, episodesError = null,
            )
        },
        onFailure = { t ->
            copy(
                episodes = emptyList(), episodesLoading = false, rowNumbers = emptyMap(),
                episodesIncomplete = false, episodesExpected = 0,
                episodesError = tv.roxy.tv.data.friendlyError(t, "the episodes"),
            )
        },
    )

/**
 * Try again pressed: the problem message gives way to the loading rows at once, rather than
 * staying up (looking ignored) until the page has been read again.
 */
fun SeriesUiState.retrying(): SeriesUiState = copy(episodesLoading = true, episodesError = null, episodesIncomplete = false)

/** The retry could not even read the page: the problem it was retrying is shown again. */
fun SeriesUiState.retryFailed(before: SeriesUiState): SeriesUiState =
    copy(episodesLoading = false, episodesError = before.episodesError, episodesIncomplete = before.episodesIncomplete, episodesExpected = before.episodesExpected)

/**
 * The page has been read. On the first read of a show with seasons the episodes come after
 * the show's next episode is known (the page opens on its season): they count as loading
 * until then, so "No episodes in this season" does not flash first.
 */
fun SeriesUiState.episodesPending(firstLoad: Boolean, hasSeasons: Boolean): SeriesUiState =
    if (firstLoad && hasSeasons) copy(episodesLoading = true) else this

/** Where an entry of the season list that is not a season gets its rows. */
sealed interface SectionSource {
    /** Some of the Specials season's episodes, in this order. */
    data class Specials(val seasonId: String, val episodeIds: List<String>) : SectionSource
    /** A film of the franchise: its one row. */
    data class Movie(val item: Item) : SectionSource
}

/**
 * The season list from the server's sections, in release order (Crunchyroll's): each
 * season as itself; a group of specials and a film each as an entry of their own, with an
 * id of its own ("section:N") and where its rows come from. Null when the sections cannot
 * be used (a season the server names is not among [seasons]): the plain list then.
 */
data class SectionList(
    val seasons: List<Item>,
    val sources: Map<String, SectionSource>,
    val counts: Map<String, Int>,
    val labels: Map<String, String>,
)

/**
 * An entry's id that stays the same when the list is read again: by what it holds, not by
 * its place ("section:3" became another entry when a new OVA came in before it, and the
 * page kept its selection by id). The place only tells apart two otherwise equal entries.
 */
fun sectionKey(sec: Section, i: Int): String = when (sec.kind) {
    "movie" -> sec.item?.id?.let { "film:$it" } ?: "section:$i"
    else -> sec.episodeIds.firstOrNull()?.let { "specials:${sec.seasonId}:$it:${sec.title}" } ?: "section:$i"
}

fun sectionEntries(sections: List<Section>, seasons: List<Item>): SectionList? {
    if (sections.isEmpty()) return null
    val byId = seasons.associateBy { it.id }
    val list = mutableListOf<Item>()
    val sources = mutableMapOf<String, SectionSource>()
    val counts = mutableMapOf<String, Int>()
    val labels = mutableMapOf<String, String>()
    sections.forEachIndexed { i, sec ->
        when (sec.kind) {
            "season" -> list += byId[sec.seasonId] ?: return null
            "specials" -> {
                val seasonId = sec.seasonId ?: return null
                val id = sectionKey(sec, i)
                list += Item(id = id, type = "season", title = sec.title)
                sources[id] = SectionSource.Specials(seasonId, sec.episodeIds)
                counts[id] = sec.episodes
            }
            "movie" -> {
                val film = sec.item ?: return@forEachIndexed
                val id = sectionKey(sec, i)
                list += Item(id = id, type = "season", title = sec.title.ifEmpty { film.title })
                sources[id] = SectionSource.Movie(film)
                counts[id] = 1
                labels[id] = listOfNotNull("Film", (sec.year ?: film.year)?.toString()).joinToString(" · ")
            }
        }
    }
    return SectionList(list, sources, counts, labels)
}

/**
 * Numbers the requests of one kind: only the latest one's answer counts. [now] is a token
 * for "none started since": a later [begin] makes it not the latest.
 */
class Latest {
    private var n = 0
    fun begin(): Int = ++n
    fun now(): Int = n
    fun isLatest(token: Int): Boolean = token == n
}

/** A Try again waiting on its page read: [restore] puts its problem back if that read fails, unless an episode read started since [episodesAt]. */
class PendingRetry(val restore: () -> Unit, val episodesAt: Int)

/** The show's next episode as far as the page's opening waits for it: [answered] false = no answer in time. */
data class NextWait(val next: Item?, val answered: Boolean)

/** How long a page's opening waits for /next (from its first lookup) before showing the first season anyway. */
const val OPENING_NEXT_WAIT_MS = 3_000L

/**
 * The season the page opens on: the entry holding the next episode, else the first (in the
 * list as it is now). In release order a special sits in an OVA/Specials entry and a film
 * in its own entry, neither of which is its parent season: they are found by the episode.
 */
fun openingSeason(seasons: List<Item>, wait: NextWait, sources: Map<String, SectionSource> = emptyMap()): Int {
    val next = wait.next ?: return 0
    val bySource = seasons.indexOfFirst { e ->
        when (val src = sources[e.id]) {
            is SectionSource.Specials -> next.id in src.episodeIds
            is SectionSource.Movie -> src.item.id == next.id
            null -> false
        }
    }
    if (bySource >= 0) return bySource
    return next.parentId?.let { pid -> seasons.indexOfFirst { it.id == pid } }?.takeIf { it >= 0 } ?: 0
}

/** What the series page reads from the server (the [RoxyApi] calls it makes; a fake in tests). */
interface SeriesSource {
    suspend fun item(id: String): Item
    suspend fun seasons(seriesId: String): List<Item>
    suspend fun sections(seriesId: String): List<Section>
    suspend fun next(seriesId: String): Item?
    suspend fun related(seriesId: String): List<RelatedEntry>
    suspend fun extras(seriesId: String): List<Item>
    /** Every episode under [parentId] (a season, or the show with [recursive]), with files. */
    suspend fun episodes(parentId: String, recursive: Boolean): ItemsResponse
}

class ApiSeriesSource(private val api: RoxyApi) : SeriesSource {
    override suspend fun item(id: String) = api.item(id)
    override suspend fun seasons(seriesId: String) = api.items(type = "season", parent = seriesId, sort = "index").items
    override suspend fun sections(seriesId: String) = api.sections(seriesId)
    override suspend fun next(seriesId: String) = api.next(seriesId)
    override suspend fun related(seriesId: String) = api.related(seriesId).related
    override suspend fun extras(seriesId: String) = api.extras(seriesId)
    override suspend fun episodes(parentId: String, recursive: Boolean) =
        api.allItems(type = "episode", parent = parentId, recursive = recursive, includeSources = true, sort = "index")
}

/** A series' page that came in one answer, as what the page reads from: all it holds is at hand, and anything else (another season) is asked for. */
internal class OpenedSeries(val page: SeriesPage, private val api: SeriesSource) : SeriesSource {
    override suspend fun item(id: String) = if (id == page.item.id) page.item else page.episodes.items.singleOrNull()?.takeIf { it.id == id } ?: api.item(id)
    override suspend fun seasons(seriesId: String) = page.seasons
    override suspend fun sections(seriesId: String) = page.sections
    override suspend fun next(seriesId: String) = page.next
    override suspend fun related(seriesId: String) = page.related
    override suspend fun extras(seriesId: String) = page.extras
    override suspend fun episodes(parentId: String, recursive: Boolean): ItemsResponse {
        val here = page.episodes
        val whole = here.parent == parentId && here.recursive == recursive && here.items.size == here.total
        return if (whole) ItemsResponse(here.items, here.total) else api.episodes(parentId, recursive)
    }
}

/** A series page as it stood when it was last settled, and where its entries' rows come from ([PageMemory]). */
internal class SeriesAsLeft(val state: SeriesUiState, val sources: Map<String, SectionSource>)

/** Series pages by "profile:series" (watch state is a profile's own), while the app runs. */
internal val seriesPages = PageMemory<SeriesAsLeft>()

/**
 * A page that can be shown again as it is: read, nothing loading or failed, a season's own
 * rows on screen. Only such a page is remembered.
 */
internal fun SeriesUiState.settled(): Boolean =
    !loading && error == null && series != null && !episodesLoading && episodesError == null && !episodesIncomplete && !showExtras && upNextKnown

class SeriesViewModel internal constructor(
    private val api: SeriesSource, private val seriesId: String, initial: Item? = null,
    /** Where the page is remembered between visits, and under what name; null: it is not. */
    private val memory: PageMemory<SeriesAsLeft>? = null, private val memoryKey: String = seriesId,
    /** Where the page is read in one answer, often begun before it opened ([Pages]); null, or a server without it: in its parts. */
    private val pages: Pages? = null,
) : ViewModel() {
    constructor(api: SeriesSource, seriesId: String, initial: Item? = null) : this(api, seriesId, initial, null)
    /** The app's pages: remembered per profile, so a title opened again is there at once. */
    constructor(api: RoxyApi, seriesId: String, initial: Item? = null, profile: String? = null, pages: Pages? = null) :
        this(ApiSeriesSource(api), seriesId, initial, seriesPages, "${profile ?: "-"}:$seriesId", pages)

    private val remembered = memory?.get(memoryKey)

    // Opened before: the page as it stood then (season, episodes, Play's words), read again
    // behind it the way a return from the player is. Otherwise seeded from the list that
    // opened the page, so the header paints at once and only the episode rows wait on the
    // network.
    private val _state = MutableStateFlow(remembered?.state ?: SeriesUiState(series = initial, episodesLoading = initial != null))
    val state: StateFlow<SeriesUiState> = _state


    fun load() = load(onFailed = null)

    /** The page in one answer: the one begun before it opened, when this is its [first] read. */
    private suspend fun opened(first: Boolean): OpenedSeries? {
        val from = pages ?: return null
        val shown = _state.value.let { it.seasons.getOrNull(it.selectedSeason) }?.takeIf { !opening }
        val season = when (val rows = shown?.let { sources[it.id] }) {
            is SectionSource.Specials -> rows.seasonId
            is SectionSource.Movie -> null
            null -> shown?.id
        }
        return from.ahead.read(PageRef(from.series, seriesId), first, season)?.let { OpenedSeries(it, api) }
    }

    private fun load(onFailed: (() -> Unit)?) {
        val first = loads++ == 0
        // Episode reads started after this point (a season picked while the page is read
        // again) are newer than anything this read would do to the episodes.
        val gen = episodeReads.now()
        // Only the latest page read counts (back from the player, a watched mark, Try
        // again: they overlap). The older one is cancelled; one whose answer comes anyway
        // (an HTTP call does not stop mid-way) is dropped by its number, so an older season
        // list or sections never replace newer ones. A Try again it replaces is carried
        // over: the newer read's failure still brings the problem back.
        val page = pageReads.begin()
        // The error page's Try again: back to loading while it reads.
        if (_state.value.series == null && _state.value.error != null) _state.value = _state.value.copy(loading = true, error = null)
        if (onFailed != null) pendingRetry = PendingRetry(onFailed, gen)
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            var from: SeriesSource = api
            var whole: SeriesPage? = null
            runCatching {
                opened(first)?.let { from = it; whole = it.page }
                val series = from.item(seriesId)
                // Specials (season 0) go last, like Jellyfin; regular seasons in order.
                val plain = from.seasons(seriesId)
                    .sortedBy { val n = it.indexAired ?: Int.MAX_VALUE; if (n == 0) Int.MAX_VALUE - 1 else n }
                // In release order with the specials between the seasons and the franchise's
                // films as entries of their own; the plain list from an older server.
                val ordered = runCatching { sectionEntries(from.sections(seriesId), plain) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Timber.w(it, "sections") }.getOrNull()
                Triple(series, plain, ordered)
            }.onSuccess { (series, plain, ordered) ->
                if (!pageReads.isLatest(page)) return@launch // a newer page read is on its way or done
                if (whole == null) pages?.let { it.ahead.lacking(it.series) } // (the series is there, its page in one answer is not)
                pendingRetry = null
                val seasons = ordered?.seasons ?: plain
                sources = ordered?.sources ?: emptyMap()
                // The entry on screen, by id: the list read again may be ordered differently
                // (the release-order sections answering this time put an OVA before it).
                val was = _state.value.let { it.seasons.getOrNull(it.selectedSeason)?.id }
                val keep = seasons.indexOfFirst { it.id == was }.takeIf { it >= 0 }
                    ?: _state.value.selectedSeason.coerceIn(0, (seasons.size - 1).coerceAtLeast(0))
                val newerPick = !episodeReads.isLatest(gen)
                // A reload (after marking watched, say) keeps the episodes and related rows on
                // screen until the fresh ones land, so the list doesn't empty and jump to the top.
                _state.value = _state.value.copy(loading = false, error = null, series = series, seasons = seasons, selectedSeason = keep, sectionCounts = ordered?.counts ?: emptyMap(), sectionLabels = ordered?.labels ?: emptyMap())
                    .beside(whole).episodesPending(opening, seasons.isNotEmpty())
                // A season picked meanwhile is already being read (or is read): not again.
                if (newerPick) Unit
                // While the opening is undecided its /next picks the season (see loadUpNext).
                else if (seasons.isNotEmpty() && !opening) loadEpisodes(seasons[keep].id, from = from)
                else if (seasons.isEmpty()) { opening = false; loadEpisodes(seriesId, recursive = true, from = from) } // flat series without season folders
                loadUpNext(seasons, from)
                // Related titles do not change while you watch: once per page, not on every return
                // (unless they came along).
                if (!relatedLoaded || whole != null) loadRelated(from)
            }.onFailure { t ->
                if (t is kotlinx.coroutines.CancellationException) throw t
                if (!pageReads.isLatest(page)) return@launch
                val retry = pendingRetry.also { pendingRetry = null }
                Timber.e(t, "series load failed")
                // The server says there is no such series (deleted since the page was last
                // read): a kept page would go on offering episodes that cannot play, on every
                // visit. Any other failure keeps what is showing, as below.
                if (t is tv.roxy.tv.api.ApiException && t.isNotFound) {
                    memory?.remove(memoryKey)
                    _state.value = SeriesUiState(loading = false, error = tv.roxy.tv.data.friendlyError(t, "this series"))
                    return@launch
                }
                // A reload that fails (back from the player during a Wi-Fi drop) keeps the
                // page that is showing; only a first load turns into the error.
                // A retry's failure brings its problem back, unless a season was picked
                // meanwhile: that season's own read decides what the list says.
                if (_state.value.series != null) {
                    _state.value = _state.value.copy(loading = false)
                    if (retry != null) { if (episodeReads.isLatest(retry.episodesAt)) retry.restore() }
                    // Opened from a list (the header drawn from its card), the first read
                    // failed: no episode read was ever started, so say so with Try again
                    // rather than loading rows that never end.
                    else if (opening && _state.value.episodes.isEmpty()) _state.value = _state.value.copy(
                        episodesLoading = false, episodesError = tv.roxy.tv.data.friendlyError(t, "the episodes"),
                    )
                }
                else _state.value = SeriesUiState(loading = false, error = tv.roxy.tv.data.friendlyError(t, "this series"))
            }
        }
    }

    /** Entries of the season list that are not seasons: where their rows come from. */
    private var sources: Map<String, SectionSource> = remembered?.sources ?: emptyMap()

    /**
     * The page has not chosen its opening season yet (the next episode's: Crunchyroll). One
     * decision for the page, made by the LATEST /next lookup only: a page read that lands
     * while the first lookup runs starts a newer one, and the older answer (perhaps from
     * before a watch elsewhere, about a season list since replaced) is not acted on.
     */
    private var opening = remembered == null // a remembered page made its choice the first time
    private var loads = 0
    private var relatedLoaded = false

    /**
     * The show's next episode (the server's /next), for [SeriesUiState.upNext]. On the first load the page then
     * opens on that episode's season (Crunchyroll), so Play and the list agree.
     */
    private fun loadUpNext(seasons: List<Item>, from: SeriesSource) {
        val mine = lookups.begin()
        // The opening waits OPENING_NEXT_WAIT_MS from its first lookup, however many page
        // reads land meanwhile: each newer lookup used to start a fresh 3 s, so reloads in a
        // row (back from the player, watched marks) kept pushing the episodes back.
        if (opening && seasons.isNotEmpty() && openingTimer == null) openingTimer = viewModelScope.launch {
            delay(OPENING_NEXT_WAIT_MS)
            if (opening) {
                Timber.w("up next: no answer in %d ms; opening the first season", OPENING_NEXT_WAIT_MS)
                openOn(NextWait(null, answered = false), from)
            }
        }
        viewModelScope.launch {
            // The server works it out: the page used to load every episode of the show for it.
            val next = runCatching { from.next(seriesId) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Timber.w(it, "up next") }.getOrNull()
            // A newer lookup started meanwhile: its answer is the one used (for the opening
            // too). A season picked meanwhile (the user) has ended the opening.
            if (!lookups.isLatest(mine)) return@launch
            if (opening && _state.value.seasons.isNotEmpty()) openOn(NextWait(next, answered = true), from)
            // Play's target, whenever it comes (after the episodes when /next was slow).
            _state.value = _state.value.copy(upNext = next, upNextKnown = true)
        }
    }

    /** Make the opening: the entry of [wait]'s episode in the list on screen now, by id. */
    private fun openOn(wait: NextWait, from: SeriesSource) {
        opening = false
        openingTimer?.cancel()
        val now = _state.value.seasons
        val at = openingSeason(now, wait, sources)
        if (at in now.indices) {
            _state.value = _state.value.copy(selectedSeason = at)
            loadEpisodes(now[at].id, from = from)
        }
    }

    private var openingTimer: Job? = null

    private fun loadRelated(from: SeriesSource) {
        viewModelScope.launch {
            runCatching { from.related(seriesId) }
                .onSuccess { rel -> relatedLoaded = true; _state.value = _state.value.copy(related = rel) }
                .onFailure { Timber.w(it, "related load failed") } // older server: no row, nothing else breaks
            runCatching { from.extras(seriesId) }
                .onSuccess { x -> _state.value = _state.value.copy(extras = x) }
                .onFailure { Timber.w(it, "extras load failed") }
        }
    }

    fun selectSeason(index: Int) {
        val s = _state.value
        if (index !in s.seasons.indices) return
        // The season on screen again: nothing to do while its rows are shown or on their way
        // (during the opening that would also have cancelled the opening's own choice).
        if (index == s.selectedSeason && !s.showExtras && (s.episodes.isNotEmpty() || s.episodesLoading)) return
        opening = false
        // A different season empties the list until its episodes land, so the old season's
        // episodes are never shown (or played) under the new season's name.
        val other = index != s.selectedSeason
        _state.value = s.copy(selectedSeason = index, showExtras = false, episodes = if (other) emptyList() else s.episodes)
        if (other || s.episodes.isEmpty()) loadEpisodes(s.seasons[index].id)
    }

    private var episodesJob: Job? = null
    // Three kinds of request, each numbered on its own: only the latest of a kind counts.
    /** Page reads (see [load]). */
    private val pageReads = Latest()
    private var pageJob: Job? = null
    /** /next lookups: an older answer never replaces a newer one. */
    private val lookups = Latest()
    /** Episode reads: a page read leaves the episodes alone when one started after it. */
    private val episodeReads = Latest()
    /** A Try again whose page read has not answered yet: what its failure puts back. */
    private var pendingRetry: PendingRetry? = null

    fun selectExtras() {
        _state.value = _state.value.copy(showExtras = true)
    }

    /** The incomplete-list message's Retry: the whole page again (sections too, which name the specials). */
    fun retryEpisodes() {
        val before = _state.value
        _state.value = before.retrying()
        load(onFailed = { _state.value = _state.value.retryFailed(before) })
    }

    private fun loadEpisodes(parentId: String, recursive: Boolean = false, from: SeriesSource = api) {
        _state.value = _state.value.copy(episodesLoading = true, episodesIncomplete = false, episodesError = null)
        // Only the latest request counts: two quick season picks cannot land out of order.
        episodesJob?.cancel()
        episodeReads.begin()
        val source = sources[parentId]
        episodesJob = viewModelScope.launch {
            val started = System.nanoTime()
            runCatching {
                // The read as it came (complete or not): episodeRows makes the rows of it.
                val read = when (source) {
                    // A film of the franchise: its one row (with its file, to play and download).
                    is SectionSource.Movie -> from.item(source.item.id).let { ItemsResponse(listOf(it), 1) }
                    // Some of the Specials season: episodeRows picks the section's, in its order.
                    is SectionSource.Specials -> from.episodes(source.seasonId, recursive = false)
                    null -> from.episodes(parentId, recursive)
                }
                episodeRows(source, read)
            }
                .onSuccess { rows ->
                    // Read by ops' tv-measure.sh (load time of a long list on the device).
                    Timber.i("episodes: %d loaded in %d ms", rows.items.size, (System.nanoTime() - started) / 1_000_000)
                    if (!rows.complete) Timber.w("episodes: %d of %d loaded; the list is incomplete", rows.items.size, rows.expected)
                }
                .onFailure { t ->
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Timber.e(t, "episodes load failed")
                }
                .let { result -> _state.value = _state.value.withEpisodes(result) { eps -> rowNumbersFor(source, eps) } }
        }
    }

    // Last, once every field above is set: each settled page is what the next visit opens with.
    init {
        if (memory != null) viewModelScope.launch {
            _state.collect { s -> if (s.settled()) memory.put(memoryKey, SeriesAsLeft(s, sources)) }
        }
    }
}
