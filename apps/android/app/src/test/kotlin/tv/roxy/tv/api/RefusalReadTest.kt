package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session

/**
 * The server's refusals as the app reads them, through every helper: the server's words,
 * its code, reference, reason and wait, from the body and from X-Roxy-Code / X-Roxy-Ref /
 * Retry-After. The three helpers that do not read an answer (`postNoBody`, `delete`,
 * `setImage`) put "HTTP 409 POST /v1/link/ABC/approve: {json}" in their messages, which a
 * dozen screens showed as it was (error audit EC-4, PV-3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RefusalReadTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var server: RecordingServer? = null

    private fun serve(headers: (RecordingServer.Seen) -> Map<String, String> = { emptyMap() }, answer: (RecordingServer.Seen) -> Pair<Int, String>): RecordingServer {
        // The server answers its look (the away gate asks it before a call); the rest as told.
        val s = RecordingServer(headers) { seen -> if (seen.path == "/v1/system/info") 200 to """{"product":"roxy","id":"srv"}""" else answer(seen) }
        server = s
        runBlocking { app.prefs.saveSession(Session(serverUrl = s.url, token = "t", userName = "drew", profileId = "p")) }
        return s
    }

    @After fun stop() { server?.close(); runBlocking { app.prefs.clearSession() } }

    private suspend fun failure(block: suspend () -> Unit): ApiException = try { block(); throw AssertionError("no failure") } catch (e: ApiException) { e }

    private fun assertPlain(s: String?) = assertFalse("raw text: $s", s == null || "HTTP " in s || "/v1/" in s || "{" in s || "<" in s)

    @Test fun aPostWhoseAnswerIsNotReadSaysTheServersWords() = runBlocking {
        serve { 409 to """{"error":"already approved"}""" }
        val e = failure { app.api.linkApprove("ABC123") }
        assertEquals("already approved", e.message)
        assertPlain(e.message)
        assertEquals("Already approved.", tv.roxy.tv.data.friendlyError(e))
    }

    @Test fun anExpiredCodeIsItsCodesWords() = runBlocking {
        serve { 404 to """{"error":"This code has expired. Ask the TV for a new one.","code":"link_expired"}""" }
        val e = failure { app.api.linkApprove("ABC123") }
        assertEquals("link_expired", e.errorCode)
        assertEquals("This code has expired. Ask the TV for a new one.", tv.roxy.tv.data.friendlyError(e))
    }

    @Test fun aDeleteKeepsTheReference() = runBlocking {
        serve { 500 to """{"error":"Something went wrong on the server (reference 5e6f7a8b). The server's log says what.","code":"server_error","ref":"5e6f7a8b"}""" }
        val e = failure { app.api.deleteRequest("req-1") }
        assertEquals("5e6f7a8b", e.ref)
        assertEquals("server_error", e.errorCode)
        assertPlain(e.message)
        assertEquals(ErrorWords("Roxy had a problem. Try again in a moment.", "5e6f7a8b"), errorWords(e))
    }

    @Test fun aPictureSavedBehindAProxyIsTheServerAway() = runBlocking {
        serve(headers = { mapOf("Content-Type" to "text/html") }) { 502 to "<html><head><title>502 Bad Gateway</title></head><body>nginx</body></html>" }
        val e = failure { app.api.setImage("i1", "poster", "https://image.tmdb.org/x.jpg") }
        assertFalse("not Roxy's answer", e.roxy)
        assertPlain(e.message)
        assertEquals(AWAY_WORDS, tv.roxy.tv.data.friendlyError(e))
    }

    @Test fun theHeadersSayWhatABodylessAnswerCannot() = runBlocking {
        serve(headers = { mapOf("X-Roxy-Code" to "file_gone", "X-Roxy-Ref" to "394a1e1e") }) { s -> if (s.method == "HEAD") 404 to "" else 200 to "{}" }
        val e = app.api.whyRefused("src-1")
        assertEquals(404, e?.code)
        assertEquals("file_gone", e?.errorCode)
        assertEquals("394a1e1e", e?.ref)
        assertEquals("This video is no longer on the server.", errorWords(e!!).text)
    }

    @Test fun aFileThatOpensIsNoRefusal() = runBlocking {
        val s = serve { 200 to "" }
        assertNull(app.api.whyRefused("src-1"))
        assertEquals("HEAD", s.seen.single { it.path == "/v1/stream/src-1" }.method)
        assertEquals("with the sign-in, never a media token", "Bearer t", s.seen.single { it.path == "/v1/stream/src-1" }.header("Authorization"))
    }

    @Test fun theThrottleSaysTheServersWait() = runBlocking {
        serve(headers = { mapOf("Retry-After" to "30") }) { 429 to """{"error":"Too many wrong passwords. Try again in 30 seconds.","code":"too_many_wrong_passwords"}""" }
        val e = failure { app.api.changePassword("old", "new-password") }
        assertEquals(30, e.retryAfterSec)
        assertEquals("Too many wrong passwords. Try again in 30 seconds.", errorWords(e).text)
    }

    @Test fun aCommandPollThatIsRefusedReadsAsTheRest() = runBlocking {
        serve { 409 to """{"error":"A newer poll took this one's place.","code":"poll_replaced"}""" }
        val e = failure { app.api.sessionCommands("TV", "Roxy TV", waitSec = 1) }
        assertEquals("poll_replaced", e.errorCode)
        assertPlain(e.message)
    }
}
