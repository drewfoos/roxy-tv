package tv.roxy.tv.api

/**
 * TMDB's own sizes for a picture's address (`https://image.tmdb.org/t/p/<size>/<file>`),
 * as the web's `api/tmdbSizes.ts` has them (`TmdbSizesTest` holds the two together). The
 * server hands TMDB's pictures out at one size each (a poster as w342, whatever it is drawn
 * at): too small for a phone's card and larger than a TV's.
 */
val TMDB_WIDTHS = intArrayOf(92, 154, 185, 300, 342, 500, 780, 1280)

private val sized = Regex("^(https://image\\.tmdb\\.org/t/p/)([a-z0-9]+)(/)")

/** [url] at TMDB's size at or above [widthPx], at most w1280 unless the server sent the original; an address that is not TMDB's as it is. */
fun tmdbSized(url: String?, widthPx: Int): String? {
    if (url == null || widthPx <= 0) return url
    val w = TMDB_WIDTHS.firstOrNull { widthPx <= it } ?: if ("/t/p/original/" in url) return url else TMDB_WIDTHS.last()
    return sized.replace(url) { "${it.groupValues[1]}w$w${it.groupValues[3]}" }
}
