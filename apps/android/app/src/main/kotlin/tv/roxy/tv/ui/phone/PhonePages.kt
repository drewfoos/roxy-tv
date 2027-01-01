package tv.roxy.tv.ui.phone

import android.util.DisplayMetrics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.PagePictures
import tv.roxy.tv.ui.PictureAsk
import tv.roxy.tv.ui.phone.music.WideCover
import tv.roxy.tv.ui.phone.music.artFrom
import java.io.File
import kotlin.math.roundToInt

/** How tall an album's cover stands across the top of its page. */
internal fun albumBannerHeight(screenWidth: Dp, screenHeight: Dp): Dp = (screenWidth * 0.6f).coerceIn(160.dp, maxOf(160.dp, screenHeight * 0.35f))

/**
 * The pictures the phone's pages open with, as the pages ask for them (fetched at the press
 * that opens one). A series' episodes are under the fold, and their stills wait for the page.
 */
class PhonePagePictures(private val api: RoxyApi, private val screen: () -> DisplayMetrics, /** A kept song's cover, by its name. */ private val kept: (String?) -> File?) : PagePictures {
    override fun film(film: Item) = titlePictures(film)
    override fun series(series: Item) = titlePictures(series)

    private fun titlePictures(item: Item): List<PictureAsk> {
        val s = screen()
        val (w, h) = titleLogoBox(s)
        val (across, high) = bannerBox(s) { PhoneBanner.kindOf(item, wide = true) }
        return listOfNotNull(
            PhoneBanner.of(api, item, across, high)?.let { PictureAsk(it, across, high) },
            api.imageUrl(item, "logo", w, h)?.let { PictureAsk(it, w, h, fills = false) },
        )
    }

    override fun title(title: DiscoverDetail): List<PictureAsk> {
        val s = screen()
        val (w, h) = titleLogoBox(s)
        val (across, high) = bannerBox(s) { PhoneBanner.kindOf(title) }
        return listOfNotNull(
            PhoneBanner.ofDiscover(api, title, across, high)?.let { PictureAsk(it, across, high) },
            title.logo?.let { PictureAsk(it, w, h, fills = false) },
        )
    }

    override fun album(album: MusicAlbum): List<PictureAsk> {
        val s = screen()
        // (On a tablet it stands whole beside the words: WideHead.)
        val (across, high) = with(Density(s.density)) { if (wide(s)) WideCover.roundToPx() to WideCover.roundToPx() else s.widthPixels to albumBannerHeight(s.widthPixels.toDp(), s.heightPixels.toDp()).roundToPx() }
        return listOfNotNull(artFrom(album.art, across, online = true, kept = kept, server = api.music::artUrl).address?.let { PictureAsk(it, across, high) })
    }

    /** The box a title's picture stands in, in px: the page's width, or on a wide one what its [kind] of picture takes ([TitleWide]). */
    private fun bannerBox(s: DisplayMetrics, kind: () -> String?): Pair<Int, Int> =
        if (wide(s)) TitleWide.box(s, PhoneBanner.aspect(kind() ?: "backdrop")) else s.widthPixels to tall(s)

    private fun wide(s: DisplayMetrics) = TitleWide.on(minOf(s.widthPixels, s.heightPixels) / s.density)

    private fun tall(s: DisplayMetrics) = (bannerHeight((s.heightPixels / s.density).dp).value * s.density).roundToInt()
}
