package tv.roxy.tv.ui.phone.manga

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.ui.phone.PhoneTheme

/** What the tests of the manga pages share: the real app, signed in to a stand-in server, on a clock of the test's. */
abstract class MangaPages {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    protected val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    /** What the server says in place of its own small library. */
    protected var says: (MangaServer.Asked) -> Any? = { null }
    protected val server = MangaServer { says(it) }
    protected val said = ArrayList<String>()
    private var hearing: AutoCloseable? = null

    @Before fun signIn() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1")); app.prefs.setMangaLook(MangaLook()) }
        val h = app.saveFailures.hear { said += it.words }
        hearing = AutoCloseable { h.close() }
    }

    @After fun asFound() {
        hearing?.close()
        server.close()
        runBlocking { app.prefs.setMangaLook(MangaLook()); app.prefs.clearSession() }
    }

    protected fun show(page: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { page() } }
    }

    private fun turn(ms: Long = 40) {
        Snapshot.sendApplyNotifications()
        // (What waits on the main thread goes by the looper's clock, which stands still by itself.)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(ms)
    }
    protected fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (true) {
            turn()
            if (runCatching(condition).getOrDefault(false)) return
            if (System.currentTimeMillis() > end) fail("waited in vain for: $what; asked: ${server.asked.takeLast(12)}")
            Thread.sleep(5)
        }
    }
    /** Lets [ms] of the test's clock pass, with time for what runs beside it. */
    protected fun pass(ms: Long) { repeat((ms / 40).toInt()) { turn(); Thread.sleep(2) } }

    protected fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    protected fun reads(words: String) = compose.onAllNodesWithText(words, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    protected fun press(tag: String) { compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick); turn() }
    protected fun tap(tag: String, x: Float = 0.5f, y: Float = 0.5f) { compose.onNodeWithTag(tag).performTouchInput { click(Offset(width * x, height * y)) }; turn() }
    protected fun up(tag: String, by: Float = 0.6f) { compose.onNodeWithTag(tag).performTouchInput { swipeUp(height * 0.8f, height * (0.8f - by), 400) }; pass(800) }
}
