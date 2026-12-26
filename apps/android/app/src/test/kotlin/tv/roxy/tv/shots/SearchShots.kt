package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The search pages drawn without a phone or a TV, over what a real server answers: a
 * throwaway one on a copy of a library, never the one in use. ROXY_SHOTS=1
 * ROXY_SHOT_SERVER=<address> ROXY_SHOT_TOKEN=<token> ROXY_SHOT_PROFILE=<id>
 * [ROXY_SHOT_WORDS="a search|another"] ./gradlew :app:testDebugUnitTest --tests
 * '*SearchShots*' --rerun (pictures in app/build/shots/).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchShots {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val server = System.getenv("ROXY_SHOT_SERVER").orEmpty()
    private val words = (System.getenv("ROXY_SHOT_WORDS") ?: "apothacary|psych").split("|")

    @Before fun signIn() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        assumeTrue("set ROXY_SHOT_SERVER to a throwaway server", server.isNotEmpty())
        runBlocking { app.prefs.saveSession(Session(serverUrl = server, token = System.getenv("ROXY_SHOT_TOKEN"), profileId = System.getenv("ROXY_SHOT_PROFILE"))) }
    }

    @After fun signOut() = runBlocking { app.prefs.clearSession() }

    private fun draw(name: String, page: @Composable () -> Unit) {
        val typed = words[(System.getenv("ROXY_SHOT_INDEX") ?: "0").toInt()]
        compose.setContent { RoxyTheme { Box(Modifier.background(RoxyColors.background)) { page() } } }
        repeat(20) { Thread.sleep(50); compose.waitForIdle() }
        compose.onNode(hasSetTextAction()).performTextInput(typed)
        // The answer, and its pictures, come on threads of their own.
        repeat(60) { Thread.sleep(50); compose.waitForIdle() }
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        File(dir, "$name-${typed.replace(' ', '-')}.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun phone() = draw("search-phone") { tv.roxy.tv.ui.phone.PhoneSearch(onBack = {}, onOpenSeries = {}, onOpenMovie = {}, onDiscover = {}) }

    @Test fun phoneMusic() = draw("search-music") { tv.roxy.tv.ui.phone.music.MusicSearchPage(bottomInset = 0.dp, onOpenAlbum = {}, onOpenArtist = {}) }

    @Test @Config(qualifiers = "w960dp-h540dp-xhdpi") fun tv() = draw("search-tv") { tv.roxy.tv.ui.tv.TvSearch(onOpenSeries = {}, onOpenMovie = {}) }
}
