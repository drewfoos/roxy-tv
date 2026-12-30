package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import tv.roxy.tv.api.MediaSegment
import tv.roxy.tv.player.NextCard
import tv.roxy.tv.player.NextEpisodeCard
import tv.roxy.tv.player.PlayerActions
import tv.roxy.tv.player.PlayerControls
import tv.roxy.tv.player.PlayerPosition
import tv.roxy.tv.player.PlayerUiState
import tv.roxy.tv.player.Sheet
import java.io.File

/**
 * Skip and the next episode's card on the phone, with the controls and without them, in full
 * screen and in the page: ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*PhoneSkipShots*'
 * writes app/build/shots/phone-skip-*.png. Skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PhoneSkipShots {
    @get:Rule val compose = createComposeRule()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) {}
        override fun selectAudio(id: Int) {}
        override fun setSpeed(speed: Double) {}
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() {}
        override fun back() {}
    }

    private fun draw(name: String, full: Boolean, controls: Boolean, card: Boolean) {
        val state = PlayerUiState(title = "The First One", subtitle = "Some Show  S01E01", durationSec = 1440.0, fullscreen = full, hasNext = true, nextCardShown = card, segments = listOf(MediaSegment("intro", 90_000, 180_000)))
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box((if (full) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)).background(Brush.verticalGradient(listOf(Color(0xFF5B7C99), Color(0xFF8A7A5A))))) {
                    PlayerControls(state = state, position = { PlayerPosition(95.0) }, visible = controls, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
                    if (card) NextEpisodeCard(NextCard("S01E02  The Second One", null, 8), onPlayNow = {}, onDismiss = {}, compact = !full, controls = controls)
                }
            }
        }
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        File(dir, "phone-skip-$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun fullAlone() = draw("full-alone", full = true, controls = false, card = false)
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun fullControls() = draw("full-controls", full = true, controls = true, card = false)
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun fullCard() = draw("full-card", full = true, controls = false, card = true)
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun fullCardControls() = draw("full-card-controls", full = true, controls = true, card = true)
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi") fun pageAlone() = draw("page-alone", full = false, controls = false, card = false)
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi") fun pageControls() = draw("page-controls", full = false, controls = true, card = false)
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi") fun pageCard() = draw("page-card", full = false, controls = false, card = true)
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi") fun pageCardControls() = draw("page-card-controls", full = false, controls = true, card = true)
}
