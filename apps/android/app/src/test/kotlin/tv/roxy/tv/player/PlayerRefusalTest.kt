package tv.roxy.tv.player

import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import java.time.Duration

/**
 * The TV's real player over the tests' stand-in for libmpv, with a stand-in server that is
 * there and refuses the stream (mpv's log names only the status; the server's HEAD of the
 * file says why). The player used to say "Lost connection to Roxy. Reconnecting…" for one to
 * two minutes, then "error 503, press play", and Play began it again (error audit TV-1, TV-2,
 * PV-2, EC-9). The phone's player is the same session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerRefusalTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var controller: ActivityController<PlayerActivity>? = null
    private val sid = "00000000-0000-0000-0000-000000000001"
    /** What the HEAD of the file answers: status, and the code and reference in its headers. */
    @Volatile private var head = Triple(200, null as String?, null as String?)
    @Volatile private var meReason: String? = null
    private val server = RecordingServer(answerHeaders = { s ->
        if (s.method == "HEAD" && s.path == "/v1/stream/$sid") listOfNotNull(head.second?.let { "X-Roxy-Code" to it }, head.third?.let { "X-Roxy-Ref" to it }).toMap() else emptyMap()
    }) { s ->
        when {
            // A server of today: it says its API level (an older one makes mpv try the token in the address first).
            s.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${tv.roxy.tv.data.Compat.CLIENT_LEVEL},"minClient":1}}"""
            s.method == "HEAD" && s.path == "/v1/stream/$sid" -> head.first to ""
            s.path == "/v1/auth/me" -> if (meReason != null) 401 to """{"error":"x","code":"unauthorized","reason":"$meReason"}""" else 200 to """{"id":"u","name":"drew"}"""
            s.path.endsWith("/token") -> 200 to """{"token":"mt","expiresAt":"2099-01-01T00:00:00Z"}"""
            else -> 200 to "{}"
        }
    }

    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", userName = "drew", profileId = "p")) }
    @After fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        runCatching { server.close() }
        runBlocking { app.prefs.clearSession() }
    }

    private fun sessionOf(a: PlayerActivity): PlayerSession =
        PlayerActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(a) as PlayerSession

    /** The player's clock goes on by [ms], and stands while the server answers: an answer takes real time, on a busy machine more than a step has. */
    private fun step(ms: Long = 250) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); Thread.sleep(6); answered() }

    private fun answered(done: () -> Boolean = { !server.answering }) {
        val until = System.nanoTime() + 5_000_000_000
        while (!done() && System.nanoTime() < until) { Thread.sleep(2); shadowOf(Looper.getMainLooper()).idle() }
    }

    private class Run(val s: PlayerSession, val lib: MPVLib, val osd: MutableList<String>)

    /** The player opened on a stream mpv is refused with [refusal]. */
    private fun open(refusal: String): Run {
        val intent = PlayerActivity.intent(app, "${server.url}/v1/stream/$sid?mt=mt", "The End of the World", "item-1", sid, 0, PlayerSettings(), subtitleLine = "Show  S01E14", episode = true)
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup().also { controller = it }
        repeat(4) { step() }
        val s = sessionOf(c.get())
        val lib = MPVLib.newest()
        lib.refuseLoads = 10_000
        lib.refusal = refusal
        s.player.surfaceCreated(FakeHolder())
        return Run(s, lib, mutableListOf())
    }

    /** Steps for [seconds] of the player's clock, noting each line it put up; [until] may still wait for an answer after them. */
    private fun Run.pass(seconds: Double, until: (() -> Boolean)? = null) {
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < seconds * 1000 && until?.invoke() != true) {
            step()
            s.osd?.let { if (osd.lastOrNull() != it) osd += it }
        }
        until?.let { answered(it) }
    }

    private fun startReports() = server.seen.filter { it.path == "/v1/diagnostics/start" }.map { it.body }

    @Test fun aFileThatIsGoneIsSaidAtOnceAndNotReopened() {
        head = Triple(404, "file_gone", "394a1e1e")
        val r = open("http: HTTP error 404 Not Found")
        r.pass(3.0) { r.s.refused != null }
        assertEquals("file_gone", r.s.refused?.code)
        assertEquals("This video is no longer on the server.", r.s.refused?.words?.text)
        assertEquals(RefusalAction.Back, r.s.refused?.action)
        r.pass(60.0)
        assertTrue("never a lost connection: ${r.osd}", r.osd.none { "Lost connection" in it || "Can't reach" in it })
        assertEquals("opened once, never again", 1, r.lib.loads)
        // Play does not open it again: asking again cannot help.
        r.s.playPause(true)
        r.pass(5.0)
        assertEquals(1, r.lib.loads)
        // The failed start is said, with the refusal's code and reference.
        val said = startReports()
        assertEquals(1, said.size)
        assertTrue(said.single(), "\"failed\":\"file_gone\"" in said.single() && "\"ref\":\"394a1e1e\"" in said.single())
    }

    @Test fun everyConversionPlaceTakenIsWaitedForSaidAndTriedAgainByHand() {
        head = Triple(200, null, null) // the file itself opens: the conversion was refused
        val r = open("http: HTTP error 503 Service Unavailable")
        r.pass(8.0) { r.s.osd == CONVERSIONS_FULL_WAITING }
        assertEquals(CONVERSIONS_FULL_WAITING, r.s.osd)
        r.pass(CONVERSION_TRIES * CONVERSIONS_FULL_WAIT_MS / 1000.0 + 5) { r.s.refused != null }
        assertEquals("conversions_full", r.s.refused?.code)
        assertEquals(RefusalAction.TryAgain, r.s.refused?.action)
        assertTrue("never a lost connection: ${r.osd}", r.osd.none { "Lost connection" in it })
        assertEquals("the first open and one a wait", 1 + CONVERSION_TRIES, r.lib.loads)
        // Try again works: asked again at once, and said again when refused again.
        r.s.refusalAction()
        r.pass(8.0) { r.s.osd == CONVERSIONS_FULL_WAITING }
        assertEquals(2 + CONVERSION_TRIES, r.lib.loads)
        assertEquals(CONVERSIONS_FULL_WAITING, r.s.osd)
    }

    @Test fun aSignedOutTvIsToldWhyAndSentToItsSignIn() {
        head = Triple(401, "unauthorized", null)
        meReason = "removed"
        val r = open("http: HTTP error 401 Unauthorized")
        r.pass(5.0) { r.s.refused != null }
        assertEquals(RefusalAction.SignIn, r.s.refused?.action)
        assertEquals("This device was signed out from another device. Sign in again.", r.s.refused?.words?.text)
        r.pass(2.0)
        assertFalse("the app goes to its sign-in", app.prefs.session.value.isLoggedIn)
        assertEquals("This device was signed out from another device. Sign in again.", app.prefs.signedOut.value)
        // Play does not start the minute of reconnects again.
        r.s.playPause(true)
        r.pass(10.0)
        assertEquals(1, r.lib.loads)
        assertTrue(r.osd.none { "Lost connection" in it })
    }

    @Test fun anUnreadableFileHasItsReference() {
        head = Triple(403, "file_unreadable", "ab12cd34")
        val r = open("http: HTTP error 403 Forbidden")
        r.pass(3.0) { r.s.refused != null }
        assertEquals("ab12cd34", r.s.refused?.words?.ref)
        assertEquals(RefusalAction.TryAgain, r.s.refused?.action)
        // Try again asks once more at once, with a fresh media token.
        val tokens = server.seen.count { it.path.endsWith("/token") }
        r.s.refusalAction()
        r.pass(3.0) { r.lib.loads >= 2 }
        assertEquals(2, r.lib.loads)
        assertTrue("a fresh token", server.seen.count { it.path.endsWith("/token") } > tokens)
    }

    @Test fun aServerThatIsAwayIsStillReconnectedTo() {
        val r = open("http: HTTP error 503 Service Unavailable")
        server.close() // nothing answers the HEAD: away, not a refusal
        r.pass(4.0)
        assertTrue("reconnecting: ${r.osd}", r.osd.any { "Lost connection" in it })
        assertEquals(null, r.s.refused)
    }
}
