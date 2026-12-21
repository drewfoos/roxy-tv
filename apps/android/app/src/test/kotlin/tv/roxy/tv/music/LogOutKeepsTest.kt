package tv.roxy.tv.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.logOutWords

/**
 * A log out keeps what is the phone's own (Drew's call D1, error audit 2026-12-20, PM-6):
 * its dialog said "Downloads stay until you remove them", and the songs kept on the phone
 * were deleted with the listens not sent yet (a flight's). Now the listens go to the server
 * first when it answers; when it does not they wait, and are sent when that login signs in
 * here again (never under another login, which would have them refused and let go). The
 * kept songs stay, whole and playable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogOutKeepsTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val song = MusicTrack(id = "k1", title = "Kept", size = 10)
    @Volatile private var away = false
    private val server = RecordingServer { r ->
        when {
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            // The server there, failing every call of the sign-in's (a full disk): what is not taken stays.
            away -> 503 to """{"error":"Something went wrong on the server (reference 0ff11ce5).","ref":"0ff11ce5"}"""
            r.path == "/v1/music/tracks/k1/stream" -> 200 to "0123456789"
            r.path.endsWith("/played") -> 200 to """{"playCount":1,"counted":true}"""
            else -> 200 to "{}"
        }
    }

    private fun session(user: String = "drew") = Session(serverUrl = server.url, token = "t-$user", userName = user, serverId = "srv-1", profileId = "p1", lastProfileId = "p1")
    private fun played() = server.seen.filter { it.path.endsWith("/played") }

    @After fun stop() {
        server.close()
        app.listens.clear()
        app.keptSongs.drop(KEPT_ALONE)
        runBlocking { app.prefs.clearSession() }
    }

    /** The main thread's queued work, done (the app's scope runs there). */
    private fun settle(until: () -> Boolean = { true }) {
        val end = System.currentTimeMillis() + 10_000
        do {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (until()) return
            Thread.sleep(20)
        } while (System.currentTimeMillis() < end)
        error("never")
    }

    private fun countThreeListens() {
        val me = loginOf(app.prefs.session.value)
        for (i in 1..3) app.listens.add(Listen("t$i", System.currentTimeMillis() - 60_000L * i, "p1", login = me))
    }

    @Test fun theListensGoFirstAndTheKeptSongsStay() {
        runBlocking { app.prefs.setDownloadsWifiOnly(false); app.prefs.saveSession(session()) }
        app.keptSongs.keep(listOf(song))
        settle { app.keptSongs.index.value.isKept("k1") }
        away = true // a flight: the listens wait
        countThreeListens()
        away = false // home again, and then the log out
        assertTrue(logOutWords(3).contains("3 listens not sent yet are sent to Roxy first"))
        runBlocking { app.logOut() }
        assertEquals("sent before the log out", 3, played().size)
        assertTrue("under the login's own sign-in", played().all { it.header("Authorization") == "Bearer t-drew" })
        assertEquals(0, app.listens.all().size)
        assertTrue(!app.prefs.session.value.isLoggedIn)
        settle()
        assertTrue("the kept song stays, as the dialog says", app.keptSongs.index.value.isKept("k1"))
        assertEquals("0123456789", app.keptSongs.file("k1")!!.readText())
    }

    @Test fun listensTheServerCouldNotTakeWaitForThatLoginToSignInAgain() {
        runBlocking { app.prefs.saveSession(session()) }
        away = true
        countThreeListens()
        runBlocking { app.logOut() }
        settle()
        assertTrue(!app.prefs.session.value.isLoggedIn)
        assertEquals("kept through the log out", 3, app.listens.all().size)
        away = false
        server.seen.clear() // (the three tries the failing server refused)
        // Another login signs in here: the listens are not its to send.
        runBlocking { app.prefs.saveSession(session(user = "guest")) }
        settle()
        app.sendListens()
        settle()
        assertEquals(0, played().size)
        assertEquals(3, app.listens.all().size)
        runBlocking { app.prefs.clearSession() }
        settle()
        // The login they were counted under signs in again: they go, under it.
        runBlocking { app.prefs.saveSession(session()) }
        settle { played().size == 3 }
        assertTrue(played().all { it.header("Authorization") == "Bearer t-drew" && it.header("X-Roxy-Profile") == "p1" })
        settle { app.listens.all().isEmpty() }
    }

    @Test fun theDialogSaysWhatStays() {
        assertEquals("Every profile on this login signs out of this device. Downloads and songs kept on this phone stay until you remove them.", logOutWords(0))
        assertTrue(logOutWords(1).endsWith("1 listen not sent yet is sent to Roxy first, or when you sign in again."))
    }
}
