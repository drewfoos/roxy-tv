package tv.roxy.tv.ui.tv

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.SeriesPage
import tv.roxy.tv.ui.PagePictures
import tv.roxy.tv.ui.PictureAsk

/*
 * The pictures the TV's pages open with, each named here once: the page that draws it and
 * what fetches it ahead of the page take its address from the same function, or it would be
 * fetched twice, at two widths.
 */

/** A series' picture fills the screen's width over its tabs; its logo stands in this box. */
internal val SeriesArtWidth = 960.dp
internal val SeriesLogoWidth = 240.dp
internal val SeriesLogoHeight = 125.dp
internal val EpisodeThumbWidth = 192.dp
/** The cover beside an album's songs. */
internal val AlbumCoverSize = 190.dp
/** The box a Discover title's logo stands in. */
internal val DiscoverLogoWidth = 280.dp
internal val DiscoverLogoHeight = 110.dp

/** The rows of episodes that show once the page folds up to them. */
private const val STILLS_SHOWN = 4

internal fun seriesArt(api: RoxyApi, series: Item, widthPx: Int): String? = api.imageUrl(series, "backdrop", widthPx)
internal fun seriesLogo(api: RoxyApi, series: Item, density: Density): String? = with(density) { api.imageUrl(series, "logo", SeriesLogoWidth.roundToPx(), SeriesLogoHeight.roundToPx()) }

/** An episode's still; an extra's frame (its "thumb", made on request) before any backdrop; a film's backdrop. Extras asked for a backdrop only and showed none. */
internal fun episodeStill(api: RoxyApi, episode: Item, widthPx: Int): String? = api.imageUrl(episode, if (episode.isEpisode || episode.images["thumb"] != null) "thumb" else "backdrop", widthPx)

internal fun discoverArt(title: DiscoverDetail): String? = title.backdrop ?: title.poster

class TvPagePictures(private val api: RoxyApi, private val density: () -> Density) : PagePictures {
    override fun film(film: Item) = tvFilmPictures(api, film, density())
    override fun filmRow(page: FilmPage) = tvFilmPosters(api, page, density())

    override fun series(series: Item): List<PictureAsk> = with(density()) {
        val width = SeriesArtWidth.roundToPx()
        listOfNotNull(
            seriesArt(api, series, width)?.let { PictureAsk(it, width, TopBlockHeight.roundToPx()) },
            seriesLogo(api, series, this)?.let { PictureAsk(it, SeriesLogoWidth.roundToPx(), SeriesLogoHeight.roundToPx(), fills = false) },
        )
    }

    override fun stills(page: SeriesPage): List<PictureAsk> = with(density()) {
        val width = EpisodeThumbWidth.roundToPx()
        page.episodes.items.take(STILLS_SHOWN).mapNotNull { ep -> episodeStill(api, ep, width)?.let { PictureAsk(it, width, width * 9 / 16) } }
    }

    override fun title(title: DiscoverDetail): List<PictureAsk> = with(density()) {
        listOfNotNull(
            discoverArt(title)?.let { PictureAsk(it, 960.dp.roundToPx(), 540.dp.roundToPx()) },
            title.logo?.let { PictureAsk(it, DiscoverLogoWidth.roundToPx(), DiscoverLogoHeight.roundToPx(), fills = false) },
        )
    }

    override fun album(album: MusicAlbum): List<PictureAsk> = with(density()) {
        val size = AlbumCoverSize.roundToPx()
        listOfNotNull(api.music.artUrl(album.art, size)?.let { PictureAsk(it, size, size) })
    }
}
