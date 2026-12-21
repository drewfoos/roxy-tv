package tv.roxy.tv.ui.login

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.LinkResult
import tv.roxy.tv.api.LinkStart
import tv.roxy.tv.api.User

/**
 * The TV's sign-in by phone asks the server for a code and waits for a phone to approve it.
 * It asked for as long as the page lived, with the app in the background too, and asked again
 * at once after an answer that changed nothing (it relied on the server holding each wait).
 * It now asks only while the page is on screen, and not twice within 2 s (six-area audit L,
 * the smaller items read).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkLoopTest {
    private val scope = TestScope()
    private val onScreen = MutableStateFlow(true)
    private var codes = 0
    private var waits = 0
    private var approveAt = Long.MAX_VALUE
    private val shown = mutableListOf<LinkStart?>()

    private val loop = LinkLoop(
        start = { codes++; LinkStart(code = "ABC$codes", secret = "s", url = "u", expiresIn = 600) },
        // A server that does not hold the wait: "pending" after a moment (a request's own time).
        wait = { waits++; kotlinx.coroutines.delay(5); if (scope.currentTime >= approveAt) LinkResult("done", token = "t", user = User("u1", "drew")) else LinkResult("pending") },
        onScreen = onScreen,
        now = { scope.currentTime },
        shown = { shown += it },
    )

    private fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }

    @Test fun anAnswerThatChangedNothingIsNotAskedAgainAtOnce() {
        scope.async { loop.run() }
        pass(10_000)
        assertTrue("$waits asks in 10 s", waits in 5..6)
    }

    @Test fun nothingIsAskedOffScreen() {
        scope.async { loop.run() }
        pass(1_000)
        val before = waits
        onScreen.value = false // the TV's Home button: the app in the background
        pass(30 * 60_000)
        assertEquals(before, waits)
        assertEquals("no fresh codes either", 1, codes)
        onScreen.value = true
        pass(0)
        assertEquals("back on screen: a fresh code (the old one ran out)", 2, codes)
        assertTrue(waits > before)
    }

    @Test fun anApprovedCodeEndsTheLoop() {
        approveAt = 5_000
        val r = scope.async { loop.run() }
        pass(10_000)
        assertTrue(r.isCompleted)
        assertEquals("drew", r.getCompleted().user?.name)
        val asked = waits
        pass(10_000)
        assertEquals(asked, waits)
    }

    // The server restarted (the deploy's ordinary path) and forgot the code: its wait answers
    // `link_expired`. The dead code stayed on screen until its own ten minutes ran out, asked
    // about some 210 times, with nothing to press (error audit TV-3).
    @Test fun aCodeTheServerForgotIsReplacedAtOnce() {
        var forgotten = false
        var expired = 0
        val loop = LinkLoop(
            start = { codes++; LinkStart(code = "ABC$codes", secret = "s", url = "u", expiresIn = 600) },
            wait = { link -> waits++; kotlinx.coroutines.delay(5)
                linkState { if (forgotten && link.code == "ABC1") throw tv.roxy.tv.api.ApiException(404, "This code has expired. Ask for a new one.", "link_expired") else LinkResult("pending") } },
            onScreen = onScreen, now = { scope.currentTime }, shown = { shown += it }, expired = { expired++ },
        )
        scope.async { loop.run() }
        pass(60_000)
        forgotten = true // the server restarts
        pass(5_000)
        assertEquals("a fresh code within 5 s", "ABC2", shown.last()?.code)
        assertEquals(1, expired)
        val asked = waits
        pass(60_000)
        assertTrue("the new code is the one waited on", waits > asked)
        assertEquals(2, codes)
    }

    @Test fun aWaitThatFailsOtherwiseIsAskedAgain() {
        // Not every failure is an expired code: the server away is asked again, the code kept.
        assertEquals(null, kotlinx.coroutines.runBlocking { linkState { throw java.io.IOException("Failed to connect") } })
        assertEquals(null, kotlinx.coroutines.runBlocking { linkState { throw tv.roxy.tv.api.ApiException(500, "boom") } })
        assertEquals(LinkLoop.EXPIRED, kotlinx.coroutines.runBlocking { linkState { throw tv.roxy.tv.api.ApiException(404, "code expired or unknown") } }?.status)
    }

    @Test fun aCodeThatRunsOutIsReplaced() {
        scope.async { loop.run() }
        pass(600_000)
        assertEquals(2, codes)
        assertEquals("ABC2", shown.last()?.code)
    }
}
