package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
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
import tv.roxy.tv.api.ErrorWords
import tv.roxy.tv.data.Session
import tv.roxy.tv.player.DockNotice
import tv.roxy.tv.player.Refusal
import tv.roxy.tv.player.RefusalAction
import tv.roxy.tv.player.RefusedPanel
import tv.roxy.tv.player.dockLine
import tv.roxy.tv.ui.components.TvErrorPanel
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.tv.PageTitle
import java.io.File

/**
 * What the error audit's round 2 changed that can be seen (2026-12-21), drawn without a
 * device: ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ErrorShots2*' writes PNGs
 * to app/build/shots. Skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ErrorShots2 {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun only() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p")) }
    }

    @After fun plainAgain() { runBlocking { app.prefs.clearSession() } }

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** TV-10, TV-13: Browse with the library refused: the panel, the reference small, Try again focused. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvErrorPanel() {
        compose.setContent {
            Column(Modifier.fillMaxSize().background(RoxyColors.background)) {
                PageTitle("Browse")
                TvErrorPanel("Roxy had a problem loading the library. Try again in a moment.\nReference 7f3a9c21", onRetry = {})
            }
        }
        shot("errors2-tv-error-panel")
    }

    /** TV-1, TV-2: the TV's player refused: the words, the reference, the button focused. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerRefused() {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF203040))) {
                RefusedPanel(Refusal(ErrorWords("The server can't read this file. The server's owner can see why.", "ab12cd34"), RefusalAction.TryAgain, "file_unreadable"), tv = true, onAction = {}, onClose = {})
            }
        }
        shot("errors2-tv-player-refused")
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerSignedOut() {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF203040))) {
                RefusedPanel(Refusal(ErrorWords("This device was signed out from another device. Sign in again."), RefusalAction.SignIn, "unauthorized"), tv = true, onAction = {}, onClose = {})
            }
        }
        shot("errors2-tv-player-signed-out")
    }

    /** PV-2, PV-10: the phone's player refused, and the docked card's line. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun phonePlayerRefusedAndDocked() {
        val gone = Refusal(ErrorWords("This video is no longer on the server."), RefusalAction.Back, "file_gone")
        compose.setContent {
            PhoneTheme {
                Column(Modifier.fillMaxSize().background(RoxyColors.background)) {
                    Box(Modifier.padding(top = 40.dp).width(412.dp).height(232.dp).background(Color(0xFF203040))) {
                        RefusedPanel(Refusal(ErrorWords("The server is converting as many videos as it can. Try again when one ends, or choose Original quality."), RefusalAction.TryAgain, "conversions_full"), tv = false, onAction = {}, onClose = {})
                    }
                    Box(Modifier.padding(start = 180.dp, top = 40.dp).size(220.dp, 124.dp).background(Color.Black)) { DockNotice(dockLine(gone, null)!!) }
                }
            }
        }
        shot("errors2-phone-player-refused-and-docked")
    }
}
