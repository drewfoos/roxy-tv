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
        return listOfNotNull(
            PhoneBanner.of(api, item, s.widthPixels, tall(s))?.let { PictureAsk(it, s.widthPixels, tall(s)) },
            api.imageUrl(item, "logo", w, h)?.let { PictureAsk(it, w, h, fills = false) },
        )
    }

    override fun title(title: DiscoverDetail): List<PictureAsk> {
        val s = screen()
        val (w, h) = titleLogoBox(s)
        return listOfNotNull(
            PhoneBanner.ofDiscover(api, title, s.widthPixels, tall(s))?.let { PictureAsk(it, s.widthPixels, tall(s)) },
            title.logo?.let { PictureAsk(it, w, h, fills = false) },
        )
    }

    override fun album(album: MusicAlbum): List<PictureAsk> {
        val s = screen()
        val high = with(Density(s.density)) { albumBannerHeight(s.widthPixels.toDp(), s.heightPixels.toDp()).roundToPx() }
        return listOfNotNull(artFrom(album.art, s.widthPixels, online = true, kept = kept, server = api.music::artUrl).address?.let { PictureAsk(it, s.widthPixels, high) })
    }

    private fun tall(s: DisplayMetrics) = (bannerHeight((s.heightPixels / s.density).dp).value * s.density).roundToInt()
}
