package tv.roxy.tv.api

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.launch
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
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session

/**
 * The server ended this device's sign-in (signed out from another device, the password
 * changed): any page or player that hears it sends the app to its sign-in, which says why,
 * with the user name kept. It was a dead end on each page ("Your session has expired" with
 * a Retry that failed again), the player said "error 401, press play", and the sign-in page
 * said nothing of why (error audit PV-11, TV-2, TV-7, PM-2, EC-10).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SignedOutTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var server: RecordingServer? = null

    @After fun stop() { runCatching { server?.close() }; settle(); runBlocking { app.prefs.clearSession() } }

    /** The sign-out's writes run on the app's scope, on the main thread: let them finish before the test writes. */
    private fun settle() {
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(15) }
    }

    private fun signedIn(answer: (RecordingServer.Seen) -> Pair<Int, String>): RecordingServer {
        val s = RecordingServer { seen -> if (seen.path == "/v1/system/info") 200 to """{"product":"roxy","id":"srv"}""" else answer(seen) }
        server = s
        runBlocking { app.prefs.saveSession(Session(serverUrl = s.url, token = "t", userName = "coffee", profileId = "p")) }
        return s
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > until) throw AssertionError(what)
            Thread.sleep(10)
        }
    }

    @Test fun aRequestTheServerAnswersSignedOutSendsTheAppToItsSignInSayingWhy() {
        signedIn { 401 to """{"error":"This device was signed out from another device. Sign in again.","code":"unauthorized","reason":"removed"}""" }
        runCatching { runBlocking { app.api.profiles() } }
        waitFor("the session goes") { !app.prefs.session.value.isLoggedIn }
        assertEquals("This device was signed out from another device. Sign in again.", app.prefs.signedOut.value)
        assertEquals("the user name stays for the form", "coffee", app.prefs.session.value.userName)
        assertNull("no token is kept", app.prefs.session.value.token)
    }

    @Test fun aSignInAgainForgetsWhy() {
        signedIn { 401 to """{"error":"Not signed in.","code":"unauthorized"}""" }
        runCatching { runBlocking { app.api.profiles() } }
        waitFor("the session goes") { !app.prefs.session.value.isLoggedIn }
        assertEquals("You're signed out. Sign in again.", app.prefs.signedOut.value)
        settle()
        val saving = app.scope.launch { app.prefs.saveSession(Session(serverUrl = "http://x", token = "new", userName = "coffee")) }
        waitFor("signed in again") { saving.isCompleted }
        assertNull(app.prefs.signedOut.value)
    }

    @Test fun aWrongPasswordIsNotASignOut() {
        val s = signedIn { 401 to """{"error":"invalid username or password"}""" }
        // The sign-in itself carries no token: its 401 is the password's.
        runCatching { runBlocking { app.api.login(s.url, "coffee", "wrong", device = "d", deviceId = "id", version = "1") } }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(app.prefs.session.value.isLoggedIn)
        assertNull(app.prefs.signedOut.value)
    }

    // A log out with the server away signed this device out and said nothing; the server
    // still lists it (error audit TV-20). The sign-in page says so now.
    @Test fun aLogOutTheServerDidNotHearIsSaid() {
        val s = signedIn { 200 to "{}" }
        s.close()
        val out = app.scope.launch { app.logOut() }
        waitFor("logged out") { out.isCompleted }
        assertFalse(app.prefs.session.value.isLoggedIn)
        assertEquals(tv.roxy.tv.LOGGED_OUT_UNTOLD, app.prefs.signedOut.value)
    }

    @Test fun anAnswerToAnEarlierSignInIsNotThisOnes() {
        signedIn { 401 to """{"error":"Not signed in.","code":"unauthorized"}""" }
        app.api.onSignedOut?.invoke("an-old-token", "removed")
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(app.prefs.session.value.isLoggedIn)
        assertFalse(app.prefs.signedOut.value != null)
    }
}
