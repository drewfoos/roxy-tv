package tv.roxy.tv.ui.phone

import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.tmdbSized
import tv.roxy.tv.ui.components.ImageMemo
import kotlin.math.ceil

/**
 * Which picture a phone banner takes: ONE rule for every full-width title banner of the
 * phone (Home's carousel, a series' page, a film's page, Discover's title page). Drew
 * 2026-12-21: "on the phone all banners should be vertical while the others shouldn't be".
 *
 * The vertical banner ("hero": a poster with no words on it, Kodi's keyart beside the
 * media, else TMDB's or fanart.tv's; the logo is drawn over it) when the title has one,
 * else the backdrop cropped tall (as before), else the poster. A poster with the title on
 * it is not a vertical banner: the logo over it would name the title twice.
 *
 * That is for a banner that stands upright, as every phone's does. On a tablet or an open
 * fold it lies: a vertical picture across it showed a strip of its middle, without the
 * heads. There the backdrop comes first ([wide]).
 *
 * The TV and the web keep the backdrop: nothing of theirs reads this
 * (`PhoneBannerTest`, `TvBannersTest`).
 */
internal object PhoneBanner {
    /** The kinds of a title's pictures a phone banner tries, in this order. */
    val KINDS = listOf("hero", "backdrop", "poster")

    private val KINDS_WIDE = listOf("backdrop", "hero", "poster")

    /** Whether a banner of this size shows more of a wide picture than of a tall one (from 1.09 times as wide as it is high). */
    fun wide(boxW: Int, boxH: Int): Boolean = boxW > boxH * 1.09f

    /** Width over height of a kind's pictures (posters 2:3, backdrops 16:9). */
    fun aspect(kind: String): Float = if (kind == "backdrop") 16f / 9f else 2f / 3f

    /**
     * The width in px a picture of [aspect] is drawn at when it fills a [boxW] x [boxH] px
     * banner (cropped, as every banner is): the box's width, or its height's at that
     * aspect when that is wider. A banner 520 dp tall draws a backdrop 924 dp wide.
     */
    fun drawnWidth(boxW: Int, boxH: Int, aspect: Float): Int = maxOf(boxW, ceil(boxH * aspect).toInt())

    /** The kind of picture a title's banner is, or null for none. */
    fun kindOf(item: Item, wide: Boolean = false): String? = (if (wide) KINDS_WIDE else KINDS).firstOrNull { item.images[it] != null }

    /** The kind a title of Discover has for a [TitleWide] page: its wide picture, else an upright one. */
    fun kindOf(d: DiscoverDetail): String = if (!d.backdrop.isNullOrBlank()) "backdrop" else "hero"

    /** A library title's banner in a [boxW] x [boxH] px box, asked for at the width it is drawn. */
    fun of(api: RoxyApi, item: Item, boxW: Int, boxH: Int): String? =
        kindOf(item, wide(boxW, boxH))?.let { api.imageUrl(item, it, drawnWidth(boxW, boxH, aspect(it))) }

    /**
     * What stands in while a title's banner loads: a rendition of its own picture another
     * view loaded already (Home's slide), else the card's poster it was opened from, else
     * any of its pictures seen. Never a grey box mid-slide.
     */
    fun warm(api: RoxyApi, item: Item, wide: Boolean = false): String? {
        val own = kindOf(item, wide)
        return (listOfNotNull(own) + listOf("poster") + KINDS).distinct().firstNotNullOfOrNull { ImageMemo.lastFor(api.imageUrl(item, it)) }
    }

    /**
     * Discover's title page: its vertical banner (the server's copy of TMDB's poster with
     * no words on it) at the width it is drawn, else TMDB's backdrop, else its poster (the
     * first two the other way round in a [wide] banner).
     */
    fun ofDiscover(api: RoxyApi, d: DiscoverDetail, boxW: Int, boxH: Int): String? {
        val tall = api.absoluteImage(d.hero?.takeIf { it.isNotBlank() }, drawnWidth(boxW, boxH, aspect("hero")))
        val backdrop = tmdbSized(d.backdrop, drawnWidth(boxW, boxH, aspect("backdrop")))
        return (if (wide(boxW, boxH)) backdrop ?: tall else tall ?: backdrop) ?: d.poster
    }
}
