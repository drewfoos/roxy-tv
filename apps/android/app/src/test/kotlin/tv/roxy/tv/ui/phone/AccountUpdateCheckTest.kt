package tv.roxy.tv.ui.phone

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.BuildConfig
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.AppUpdate
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.UpdateState
import tv.roxy.tv.data.Updates
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * "Check for updates" at the foot of the Account page, pressed with a newer build on the
 * server: the update card came in at the top of the page and pushed it down under the
 * finger, the row pressed (and what it said) out of sight, as the toast and the tab's dot
 * came (Drew 2026-12-17: "the settings page glitches out"). The page stays where it is and
 * the row offers the update.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class AccountUpdateCheckTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    @Volatile private var offered = BuildConfig.VERSION_CODE + 1
    @Volatile private var answerAfterMs = 0L
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = when (ex.requestURI.path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/apps/tv/latest" -> { Thread.sleep(answerAfterMs); """{"versionCode":$offered,"versionName":"9.9.9","notes":"Music","size":48000000}""" }
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    private fun setState(state: UpdateState) {
        val f = Updates::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.updates) as MutableStateFlow<UpdateState>).value = state
    }

    @After fun stop() {
        server.stop(0)
        setState(UpdateState.None)
        runBlocking { app.prefs.clearSession() }
    }

    private fun signIn() = runBlocking {
        app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1", profileName = "Drew", userName = "drew"))
    }

    private fun rowTop(): Float = compose.onAllNodesWithText("Check for updates").fetchSemanticsNodes().first().boundsInRoot.top
    private fun cards() = compose.onAllNodes(hasTestTag("update-card")).fetchSemanticsNodes().size
    private fun rowOffers() = compose.onAllNodes(hasTestTag("update-row-install")).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        if (System.getenv("ROXY_SHOTS") != "1") return
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun aNewerBuildFoundAtThePagesFootDoesNotPushThePage() {
        signIn()
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.onNodeWithText("Check for updates").performScrollTo()
        compose.waitForIdle()
        val before = rowTop()
        compose.onNodeWithText("Check for updates").performClick()
        waitChecked()
        compose.waitForIdle()
        shot("account-check-found")
        assertEquals("the row pressed stays where it was", before, rowTop(), 1f)
        assertEquals("no card comes in above what is being read", 0, cards())
        assertTrue("the row offers the update", rowOffers())
        assertTrue("the row says what it found", compose.onAllNodesWithText("Roxy TV 9.9.9 is available").fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun anUpdateThatComesWhileThePageIsAtItsTopShowsItsCard() {
        signIn()
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.waitForIdle()
        assertEquals(0, cards())
        setState(UpdateState.Available(AppUpdate(versionCode = offered, versionName = "9.9.9")))
        compose.waitForIdle()
        assertEquals(1, cards())
    }

    @Test fun thePageOpenedWithAnUpdateWaitingShowsItsCard() {
        signIn()
        setState(UpdateState.Available(AppUpdate(versionCode = offered, versionName = "9.9.9")))
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.waitForIdle()
        assertEquals(1, cards())
    }

    @Test fun theRuleForTheCard() {
        assertFalse(updateCardShown(waiting = false, shown = true, atTop = true))
        assertTrue("opened with it waiting", updateCardShown(waiting = true, shown = true, atTop = false))
        assertTrue("came at the top", updateCardShown(waiting = true, shown = false, atTop = true))
        assertFalse("came while scrolled down", updateCardShown(waiting = true, shown = false, atTop = false))
    }

    // Pressed while the build downloads, the check put the card back to "Update" (and a press
    // then started a second download); a newer build than the one on its way is still offered.
    @Test fun aCheckWhileTheBuildDownloadsLeavesTheDownload() {
        signIn()
        val build = AppUpdate(versionCode = offered, versionName = "9.9.9")
        setState(UpdateState.Downloading(build, 0.4f))
        app.updates.checkNow()
        waitChecked()
        assertTrue("still downloading: ${app.updates.state.value}", app.updates.state.value is UpdateState.Downloading)
        offered += 1
        app.updates.checkNow()
        waitChecked()
        assertTrue("a newer build is offered: ${app.updates.state.value}", app.updates.state.value is UpdateState.Available)
    }

    // Pressed with nothing newer on the server: the row went from its words (two lines) to "Checking…" and to "Up to
    // date" (one line each) in a blink, and the rows under it jumped up (Drew 2026-12-20: "clicking it causes a redraw").
    @Test fun aQuickCheckWithNothingNewMovesNothingAndDoesNotFlash() {
        offered = BuildConfig.VERSION_CODE
        signIn()
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.onNodeWithText("Terms of Use").performScrollTo()
        compose.waitForIdle()
        val under = top("Terms of Use")
        compose.onNodeWithText("Check for updates").performClick()
        assertFalse("no \"Checking…\" for an answer that comes at once", app.updates.checkNote.value == "Checking…")
        waitChecked(Updates.Checked.Current)
        assertTrue(compose.onAllNodesWithText("Up to date  ·  ${BuildConfig.VERSION_NAME}").fetchSemanticsNodes().isNotEmpty())
        assertEquals("the rows under it stay where they were", under, top("Terms of Use"), 0.5f)
    }

    @Test fun aSlowCheckSaysItIsChecking() {
        offered = BuildConfig.VERSION_CODE
        answerAfterMs = 1_500
        signIn()
        compose.setContent { RoxyTheme { PhoneAccount(bottomInset = 0.dp) } }
        compose.onNodeWithText("Check for updates").performScrollTo()
        compose.onNodeWithText("Check for updates").performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(tv.roxy.tv.data.CHECKING_SAID_AFTER_MS + 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Checking…", app.updates.checkNote.value)
        waitChecked(Updates.Checked.Current)
        assertEquals("Up to date  ·  ${BuildConfig.VERSION_NAME}", app.updates.checkNote.value)
    }

    private fun top(text: String): Float = compose.onAllNodesWithText(text).fetchSemanticsNodes().first().boundsInRoot.top

    /** Until the check asked for has its answer: the app's work comes back on the main thread, run here. */
    private fun waitChecked(wanted: Updates.Checked = Updates.Checked.Found) {
        val until = System.currentTimeMillis() + 10_000
        while (app.updates.checked.value != wanted && System.currentTimeMillis() < until) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(wanted, app.updates.checked.value)
        compose.waitForIdle()
    }
}
