package tv.roxy.tv.ui.phone.music

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.music.CoverColour

/** The colours covers gave, kept while the app runs: a cover's colour does not change, and a list of songs asks for the same few again and again. */
internal object CoverSeeds {
    const val MOST = 300
    private val known = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > MOST
    }

    @Synchronized fun of(art: String): Int? = known[art]
    @Synchronized fun keep(art: String, colour: Int) { known[art] = colour }
    @Synchronized fun forget() = known.clear()
}

/**
 * The colour the side shows: the cover's of what plays once it is known; until then the
 * one it [had] (a song whose cover is still being read does not flash Roxy's blue between
 * two covers); Roxy's blue again when nothing is in the player.
 */
fun seedShown(had: Color, cover: Color?, playing: Boolean): Color = when {
    !playing -> tv.roxy.tv.ui.theme.RoxyColors.accent
    cover != null -> cover
    else -> had
}

/** A picture's pixels, made small: enough to say which colours it is made of. Null: no picture in [data]. */
internal fun pixelsOf(data: ByteArray, side: Int = 32): IntArray? {
    val whole = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
    val small = Bitmap.createScaledBitmap(whole, side, side, true)
    return IntArray(side * side).also { small.getPixels(it, 0, side, 0, 0, side, side) }
}

/**
 * The colour of the cover named [art] (CoverColour.mix), or null while it is not known
 * (no cover, not read yet, the server away): the side then keeps the colour it has. The
 * picture is asked for small, with the app's own client (the sign-in goes with it), once.
 */
@Composable
fun rememberCoverSeed(art: String?): Color? {
    val app = RoxyApp.get(LocalContext.current)
    return produceState(initialValue = art?.let(CoverSeeds::of)?.let { Color(it) }, art) {
        value = art?.let(CoverSeeds::of)?.let { Color(it) }
        // (A test run on a computer has no server to ask.)
        if (art == null || value != null || RoxyApp.underUnitTest()) return@produceState
        val url = app.api.music.artUrl(art, 96) ?: return@produceState
        val mix = withContext(Dispatchers.IO) {
            runCatching {
                app.api.http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (resp.isSuccessful) pixelsOf(resp.body.bytes())?.let(CoverColour::mix) else null
                }
            }.getOrNull()
        } ?: return@produceState
        CoverSeeds.keep(art, mix)
        value = Color(mix)
    }.value
}
