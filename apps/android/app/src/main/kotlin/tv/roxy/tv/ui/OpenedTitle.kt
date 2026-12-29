package tv.roxy.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.DiscoverFilms
import tv.roxy.tv.api.DiscoverTitlePage
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.RoxyApi

/**
 * What a title's page on Discover shows, on the TV and on the phone: its facts with where a
 * request stands, an anime series' films, and with [withDetails] a film's cast and studio.
 * They come in one answer, often begun before the page opened ([Pages.title]); what is not
 * in it yet is asked for by itself. A title seen before is there at once, as it was, and
 * read again behind.
 */
@Stable
internal class OpenedTitle(private val api: RoxyApi, private val pages: Pages, private val type: String, private val tmdbId: Int, private val withDetails: Boolean = false) {
    private val page = pages.title(type, tmdbId)
    private val before = pages.remembered(page.id)

    var detail by mutableStateOf(before?.title)
        private set

    /** The films among the seasons; which of them the Request button brings is the server's word. */
    var films by mutableStateOf(before?.films)
        private set

    /** The look came back (with films, with none, or failed), or took too long ([FilmsWaitMs]). */
    private var filmsAnswered by mutableStateOf(before?.films != null)

    var details by mutableStateOf(before?.details)
        private set
    var detailsAnswered by mutableStateOf(before?.details != null || !withDetails || type != "movie")
        private set

    /** The page has been read, or could not be. */
    private var opened by mutableStateOf(false)
    /** One more look for the films: a request was sent, or one of them was asked for. */
    private var looks by mutableStateOf(0)
    /** The request's state and the look [films] were read at. */
    private var filmsAt: String? = null

    val wantsFilms: Boolean get() = type == "tv" && detail?.isAnime == true
    val filmsPending: Boolean get() = filmsPending(wantsFilms, filmsAnswered)

    private fun at() = "${detail?.request?.id}/${detail?.request?.status}/$looks"

    /** Reads the page. What went wrong is returned: it matters where there is nothing to show. */
    suspend fun open(): Throwable? {
        val failed = attempt {
            val read = pages.ahead.read(page, first = true)
            if (read == null) {
                detail = api.discoverDetail(type, tmdbId)
                pages.ahead.lacking(page.kind)
            } else {
                detail = read.title
                read.films?.let { films = it; filmsAnswered = true; filmsAt = at() }
                read.details?.let { details = it; detailsAnswered = true }
            }
            note()
        }
        opened = true
        // Hours old: shown, and asked for again (that answer waits for the new facts).
        return if (failed == null && detail?.stale == true) { load(); null } else failed
    }

    /** The facts and the request again. */
    suspend fun load(): Throwable? = attempt { detail = api.discoverDetail(type, tmdbId); note() }

    fun lookAgain() { looks++ }

    private fun note() { detail?.let { pages.remember(page.id, DiscoverTitlePage(it, films, details)) } }

    /** The parts that did not come with the page, and the films again whenever the request moves. */
    @Composable
    fun Rest(onFailure: (Throwable) -> Unit = {}) {
        LaunchedEffect(this, opened, wantsFilms, detail?.request?.id, detail?.request?.status, looks) {
            val now = at()
            if (!opened || !wantsFilms || films != null && filmsAt == now) return@LaunchedEffect
            lookForFilms(onFailure) { api.discoverFilms(tmdbId) }?.let { films = it; filmsAt = now; note() }
            filmsAnswered = true
        }
        LaunchedEffect(this, wantsFilms) { if (wantsFilms) { delay(FilmsWaitMs); filmsAnswered = true } }
        if (withDetails && type == "movie") LaunchedEffect(this, opened) {
            if (!opened || details != null) return@LaunchedEffect
            attempt { details = api.discoverMoreDetails(type, tmdbId); note() }?.let(onFailure)
            detailsAnswered = true
        }
    }

    private suspend fun attempt(block: suspend () -> Unit): Throwable? = try { block(); null } catch (e: CancellationException) { throw e } catch (e: Throwable) { e }
}

@Composable
internal fun rememberTitle(app: tv.roxy.tv.RoxyApp, type: String, tmdbId: Int, withDetails: Boolean = false): OpenedTitle =
    remember(type, tmdbId) { OpenedTitle(app.api, app.pages, type, tmdbId, withDetails) }
