package tv.roxy.tv.ui.phone.manga

import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.phone.PhoneRoot

/** The manga side in the phone app as it is really put together: from its Home to a book and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
class MangaSideTest : MangaPages() {
    @After fun sides() = runBlocking { app.prefs.setSide("video"); app.prefs.setHasManga(false); app.prefs.setHasMusic(false) }

    private fun start(side: String, hasManga: Boolean) {
        runBlocking { app.prefs.setHasManga(hasManga); app.prefs.setSide(side) }
        show { PhoneRoot(onUnauthorized = {}) }
    }
    private fun back() { compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }; pass(800) }
    private val bar = "bar-in-its-own-colours"

    @Test fun fromHomeToABookAndBack() {
        start("manga", hasManga = true)
        until("the side's Home") { has("manga-hero") }
        assertTrue("its bar", has(bar))
        tap("manga-hero", x = 0.95f, y = 0.2f); pass(800)
        until("the series") { has("manga-read") }
        press("manga-read"); pass(800)
        until("the reader") { has("manga-page-words") }
        assertFalse("nothing of the app's over the page", has(bar))
        back()
        assertTrue("back to the series", has("manga-read") && !has("manga-reader"))
        back()
        until("and to Home") { has("manga-hero") && has(bar) }
    }

    @Test fun aGenreLeadsToWhatHasItOnHome() {
        start("manga", hasManga = true)
        until("the side's Home") { has("manga-hero") }
        tap("manga-hero", x = 0.95f, y = 0.2f); pass(800)
        until("the series") { has("manga-read") }
        compose.onNode(androidx.compose.ui.test.hasText("Mystery") and androidx.compose.ui.test.hasClickAction()).performClick(); pass(800)
        until("the search for it") { has("manga-home") && !has("manga-hero") && !has("manga-read") && has("manga-search-clear") }
    }

    @Test fun theServerIsAskedWhetherItHasManga() {
        start("video", hasManga = false)
        until("the side offered") { app.prefs.hasManga.value }
    }

    @Test fun aServerWithoutMangaHasNoSuchSide() {
        says = { if (it.path == "/v1/manga") 404 else null }
        start("manga", hasManga = true)
        until("the side gone") { !app.prefs.hasManga.value && !has("manga-home") }
    }
}
