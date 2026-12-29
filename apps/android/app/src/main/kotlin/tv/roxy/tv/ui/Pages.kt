package tv.roxy.tv.ui

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.DiscoverTitlePage
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.SeriesPage
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.ui.detail.PageMemory
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.detail.over
import tv.roxy.tv.ui.detail.seriesPages
import tv.roxy.tv.ui.nav.Route

/** The pictures this device's pages open with, each as the page itself asks for it. */
interface PagePictures {
    fun film(film: Item): List<PictureAsk> = emptyList()
    /** The posters of a film's first row that show when the page opens. */
    fun filmRow(page: FilmPage): List<PictureAsk> = emptyList()
    fun series(series: Item): List<PictureAsk> = emptyList()
    /** The first episodes' stills. */
    fun stills(page: SeriesPage): List<PictureAsk> = emptyList()
    fun title(title: DiscoverDetail): List<PictureAsk> = emptyList()
    fun album(album: MusicAlbum): List<PictureAsk> = emptyList()

    object None : PagePictures
}

/** The pages that are read before they open ([PagesAhead]): the server answers each of them whole. */
class Pages(
    api: RoxyApi, items: ItemCache, scope: CoroutineScope,
    draw: PagePictures = PagePictures.None,
    toDisk: (PictureAsk) -> Unit = {}, toMemory: (PictureAsk) -> Unit = {},
    private val profile: () -> String? = { null },
    /** Reads an album (one kept on the phone follows what is read of it). */
    readAlbum: suspend (id: String) -> AlbumDetail = { api.music.album(it) },
    now: () -> Long = SystemClock::elapsedRealtime,
) {
    val ahead = PagesAhead(scope, server = { api.baseUrl }, profile = profile, version = { items.version }, toDisk = toDisk, toMemory = toMemory, now = now)

    val film = PageKind(
        "film", ask = { id, _ -> api.filmPage(id) },
        keep = { id, page -> items.put(page.item); movieSides.put(id, page.over(movieSides.get(id))) },
        pictures = { id, page -> (page?.item ?: items[id])?.let(draw::film).orEmpty() + page?.let(draw::filmRow).orEmpty() },
    )
    val series = PageKind(
        "series", ask = { id, season -> api.seriesPage(id, season) },
        keep = { _, page -> items.put(page.item) },
        pictures = { id, page -> (page?.item ?: items[id])?.let(draw::series).orEmpty() + page?.let(draw::stills).orEmpty() },
    )

    /** A title of Discover's, named "tv:<tmdb id>" or "movie:<tmdb id>". */
    val title = PageKind(
        "title", ask = { id, _ -> api.discoverPage(id.substringBefore(':'), id.substringAfter(':').toInt()) },
        // (What was not asked for yet leaves what there was.)
        keep = { id, page -> val was = titlePages.get(mine(id)); titlePages.put(mine(id), page.copy(films = page.films ?: was?.films, details = page.details ?: was?.details)) },
        pictures = { _, page -> page?.title?.let(draw::title).orEmpty() },
    )
    val album = PageKind<AlbumDetail>(
        "album", ask = { id, _ -> readAlbum(id) },
        keep = { id, page -> albumPages.put(mine(id), page) },
        pictures = { _, page -> page?.album?.let(draw::album).orEmpty() },
        inParts = false,
    )

    /** What is remembered of a page is its profile's: the requests, the hearts. */
    private fun mine(id: String) = (profile() ?: "-") + ":" + id
    fun remembered(title: String): DiscoverTitlePage? = titlePages.get(mine(title))
    fun remember(title: String, page: DiscoverTitlePage) = titlePages.put(mine(title), page)
    fun rememberedAlbum(id: String): AlbumDetail? = albumPages.get(mine(id))
    /** What the "More details" of a title says, where its page brought it along. */
    fun rememberedDetails(itemId: String, discover: Pair<String, Int>?): ItemDetails? =
        if (discover != null) remembered("${discover.first}:${discover.second}")?.details else movieSides.get(itemId)?.details ?: seriesPages.get(mine(itemId))?.state?.details

    /** The page of a film or a series; anything else has none. */
    fun of(item: Item?): PageRef<*>? = when {
        item == null -> null
        item.isMovie -> PageRef(film, item.id)
        item.type == "series" -> PageRef(series, item.id)
        else -> null
    }

    fun title(type: String, tmdbId: Int) = PageRef(title, "$type:$tmdbId")
    fun album(id: String) = PageRef(album, id)

    /** What a card of Discover's opens: the library's page of a title it has ([library]), else Discover's. */
    fun of(card: DiscoverItem, library: Boolean = true): PageRef<*> {
        val here = card.libraryItemId?.takeIf { library && it.isNotEmpty() } ?: return title(card.type, card.tmdbId)
        return if (card.isMovie) PageRef(film, here) else PageRef(series, here)
    }

    /** What a card of "More like this" opens. */
    fun of(alike: Alike): PageRef<*>? = of(alike.here) ?: alike.found?.let { of(it) }

    /** The page a route leads to. */
    fun at(route: Any?): PageRef<*>? = when (route) {
        is Route.Movie -> PageRef(film, route.id)
        is Route.Series -> PageRef(series, route.id)
        is Route.DiscoverDetail -> title(route.type, route.tmdbId)
        is Route.MusicAlbum -> album(route.id)
        else -> null
    }
}

/** The titles of Discover's and the albums read last, by profile, while the app runs: opened again, a page is there at once and is read again behind it. */
internal val titlePages = PageMemory<DiscoverTitlePage>()
internal val albumPages = PageMemory<AlbumDetail>()
