package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.player.NextCard
import tv.roxy.tv.player.NextEpisodeCard
import java.io.File

/**
 * The next-episode card away from the server, naming the episode it passes over (offline audit
 * OV-11): ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*OfflineNextShots*' writes
 * app/build/shots/next-card-passed-over-*.png. Skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class OfflineNextShots {
    @get:Rule val compose = createComposeRule()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val card = NextCard("S01E04  The Fourth One", null, 8, note = "S1 E3 isn't on this phone")

    /** The phone's player in its page (16:9 box): the slim card. */
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phone() {
        compose.setContent {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF223344))) {
                NextEpisodeCard(card, onPlayNow = {}, onDismiss = {}, compact = true)
            }
        }
        shot("next-card-passed-over-phone")
    }

    /** Full screen (the phone turned, the TV): the large card. */
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi")
    fun fullScreen() {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF223344))) {
                NextEpisodeCard(card.copy(note = "3 episodes before it aren't on this phone"), onPlayNow = {}, onDismiss = {}, pageHost = true)
            }
        }
        shot("next-card-passed-over-full")
    }
}
