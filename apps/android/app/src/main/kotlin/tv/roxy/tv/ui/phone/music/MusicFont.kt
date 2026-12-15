package tv.roxy.tv.ui.phone.music

import android.content.Context
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import tv.roxy.tv.RoxyApp

/**
 * The music side's typeface: Lexend Deca, the face the reference's look is drawn in (an
 * open typeface of its own, under the SIL Open Font License, not a part of that player).
 * It is a file beside the app's other local files (assets/ui-fonts, kept out of the
 * repository as every font is, its licence beside it): a build that has it draws the
 * music's side in it, one that has not draws in the app's own face. One file holds every
 * weight.
 */
internal const val MUSIC_FONT_FOLDER = "ui-fonts"
internal const val MUSIC_FONT_FILE = "LexendDeca.ttf"

/** A test run on a computer draws in the app's own face (it need not have the file) unless it says otherwise: the drawings do. */
@Volatile internal var musicFontInTests = false

private val looked = java.util.concurrent.atomic.AtomicBoolean(false)
@Volatile private var found: FontFamily? = null

/** The weights the side writes in. */
internal val MUSIC_WEIGHTS = listOf(400, 500, 600, 700)

fun musicFont(context: Context): FontFamily? {
    if (RoxyApp.underUnitTest() && !musicFontInTests) return null
    if (looked.compareAndSet(false, true)) {
        found = runCatching {
            val assets = context.applicationContext.assets
            if (assets.list(MUSIC_FONT_FOLDER)?.contains(MUSIC_FONT_FILE) != true) null
            else FontFamily(MUSIC_WEIGHTS.map { Font(MUSIC_FONT_FOLDER + "/" + MUSIC_FONT_FILE, assets, weight = FontWeight(it)) })
        }.getOrNull()
    }
    return found
}
