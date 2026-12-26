package tv.roxy.tv.ui

import android.content.Context
import android.os.Looper
import android.widget.Toast
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Compat
import tv.roxy.tv.data.Session
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * On the TV a press of Play asks the server for the title before the player opens. On a slow
 * line a viewer who saw nothing happen chose another one, and the one whose answer came last
 * played: the first title took the second one's place seconds after it had begun, or its
 * "could not be reached" stood over the video that played (player audit 2026-12-26).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LastPressPlaysTest {
    private val app = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val slow = CountDownLatch(1)
    /** What the first title's question gets in the end. */
    private var late = 200
    private val server = RecordingServer { s ->
        val id = Regex("/v1/items/(\\w+)$").find(s.path)?.groupValues?.get(1)
        when {
            s.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${Compat.CLIENT_LEVEL},"minClient":1}}"""
            id == "first" -> { slow.await(10, TimeUnit.SECONDS); late to item(id) }
            id != null -> 200 to item(id)
            s.path.endsWith("/token") -> 200 to """{"token":"mt","expiresAt":"2099-01-01T00:00:00Z"}"""
            else -> 200 to "{}"
        }
    }

    private fun item(id: String) = """{"id":"$id","type":"movie","title":"$id","hasMedia":true,"mediaSources":[{"id":"src-$id","container":"mkv","size":1000,"durationMs":1000000,"isPrimary":true,"streams":[]}]}"""

    @After fun tearDown() {
        slow.countDown()
        runBlocking { app.prefs.clearSession() }
        server.close()
    }

    /** Signed in, once the app has read what it kept (its first look at the disk comes after a sign-in made at once, and undoes it for a moment). */
    private fun signedIn() {
        repeat(60) { idle(); Thread.sleep(5) }
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", userName = "viewer", profileId = "p", lastProfileId = "p", serverId = "srv")) }
        repeat(20) { idle(); Thread.sleep(5) }
    }
    private fun started(): String? = shadowOf(app as Context as android.app.Application).nextStartedActivity?.getStringExtra("itemId")
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Presses run off the test's thread, which is the app's main one and goes on meanwhile. */
    private fun press(id: String) = CoroutineScope(Dispatchers.IO).async { playItem(app, Item(id = id, type = "movie", title = id)) }
    private fun <T> Deferred<T>.done(): T {
        val until = System.nanoTime() + 20_000_000_000
        while (!isCompleted) { check(System.nanoTime() < until) { "no answer" }; idle(); Thread.sleep(5) }
        return runBlocking { await() }
    }

    private fun twoPresses(): Pair<Result<Unit>, Result<Unit>> {
        val first = press("first")
        val until = System.nanoTime() + 20_000_000_000
        while (server.seen.none { it.path.endsWith("/items/first") }) {
            check(System.nanoTime() < until && !first.isCompleted) { "the first title was not asked for: ${server.seen.map { it.path }} ${if (first.isCompleted) first.done() else ""}" }
            idle(); Thread.sleep(5)
        }
        val second = press("second").done()
        slow.countDown()
        return first.done() to second
    }

    @Test fun theTitlePressedLastPlaysWhicheverAnswersLast() {
        signedIn()
        val (first, second) = twoPresses()
        assertTrue(second.isSuccess)
        assertEquals("second", started())
        assertNull("and the first does not take its place", started())
        assertFalse("nor says it played", first.isSuccess)
    }

    @Test fun theFirstOnesFailureIsNotSaidOverTheSecond() {
        signedIn()
        late = 500
        twoPresses()
        idle()
        assertEquals("second", started())
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test fun aTitlePressedAloneStillSaysWhyItDoesNotPlay() {
        signedIn()
        late = 500
        slow.countDown()
        assertFalse(press("first").done().isSuccess)
        assertTrue(ShadowToast.getTextOfLatestToast().isNotEmpty())
        assertEquals(Toast.LENGTH_LONG, ShadowToast.getLatestToast().duration)
    }
}
