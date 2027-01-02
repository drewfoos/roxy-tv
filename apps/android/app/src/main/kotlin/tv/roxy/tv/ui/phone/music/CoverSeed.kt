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
 * How light each cover is where words lie over it as the player's background: its
 * lightest patch at the top of the screen and in the player's lower part ([CoverLight]).
 * Kept while the app runs, as state, so the player lightens its shading the moment a
 * cover has been read (by rememberCoverSeed, in the same reading).
 */
internal object CoverLights {
    private val known = androidx.compose.runtime.mutableStateMapOf<String, CoverLight>()
    private val order = ArrayDeque<String>()

    fun of(art: String): CoverLight? = known[art]

    fun keep(art: String, light: CoverLight) {
        if (known.put(art, light) == null) {
            order.addLast(art)
            if (order.size > CoverSeeds.MOST) known.remove(order.removeFirst())
        }
    }

    fun forget() {
        known.clear()
        order.clear()
    }
}

/** A cover's lightest patch at the screen's top and in its lower part (the player's panel), as colours, and its own vivid colours (CoverColour.vivid). */
data class CoverLight(
    val top: Int, val low: Int, val vivid: List<Int> = emptyList(),
    /** The lightest of all that shows on a screen wider than high (the TV's), whose words lie all over it; null: not told apart. */
    val wide: Int? = null,
) {
    /** The cover's light as a screen wider than high shows it. */
    fun across(): CoverLight = CoverLight(wide ?: top, wide ?: low, vivid)

    companion object {
        /**
         * Of a cover's pixels ([side] by [side]; the picture is cut to a tall screen's shape,
         * so only its middle half across shows on a phone held upright, and of that, its
         * top third behind the album's name and its lower half behind the song's name, its
         * line and the buttons; the blur reaches a patch further each way).
         */
        fun of(pixels: IntArray, side: Int): CoverLight {
            val patches = side / 2
            val middle = patches / 4 until patches - patches / 4
            return CoverLight(
                top = CoverColour.lightest(pixels, side, 0 until patches / 3, middle),
                low = CoverColour.lightest(pixels, side, patches / 2 until patches, middle),
                vivid = CoverColour.vivid(pixels),
                // Cut to 16:9 all of its width shows, and of its height the middle 56%.
                wide = CoverColour.lightest(pixels, side, patches / 5 until (patches * 4 + 4) / 5, 0 until patches),
            )
        }
    }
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
 * picture is asked for small, with the app's own client (the sign-in goes with it), once; a
 * kept song's is the copy on the phone, with nothing asked for.
 */
@Composable
fun rememberCoverSeed(
    art: String?,
    /** Where the small picture is asked for, and the phone's own copy of it, where [art] is none of the music's (a podcast's). */
    address: ((String) -> String?)? = null, kept: ((String) -> java.io.File?)? = null,
): Color? {
    val app = RoxyApp.get(LocalContext.current)
    return produceState(initialValue = art?.let(CoverSeeds::of)?.let { Color(it) }, art) {
        value = art?.let(CoverSeeds::of)?.let { Color(it) }
        // (A test run on a computer has no server to ask.)
        if (art == null || (value != null && CoverLights.of(art) != null) || RoxyApp.underUnitTest()) return@produceState
        val url = (if (address != null) address(art) else app.api.music.artUrl(art, 96)) ?: return@produceState
        fun coloursOf(picture: ByteArray) = pixelsOf(picture)?.let { px -> CoverColour.mix(px)?.let { it to CoverLight.of(px, 32) } }
        val read = withContext(Dispatchers.IO) {
            (if (address != null) kept?.invoke(art) else app.keptSongs.extras?.cover(art))?.let { here -> runCatching { coloursOf(here.readBytes()) }.getOrNull() }
                ?: runCatching {
                    app.api.http.newCall(Request.Builder().url(url).build()).execute().use { resp -> if (resp.isSuccessful) coloursOf(resp.body.bytes()) else null }
                }.getOrNull()
        } ?: return@produceState
        CoverSeeds.keep(art, read.first)
        CoverLights.keep(art, read.second)
        value = Color(read.first)
    }.value
}
