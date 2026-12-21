package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * The catch-up after a trip (offline audit 2026-12-20, OA-1), as the app's own client sends it
 * to a server on this machine that keeps the requests: a viewing's reports say what it knew of
 * the item's watched state when it began, so a minute played on the plane from a copy that
 * said "unwatched" does not undo a finish made at home meanwhile (the server's rule:
 * TestAPositionFromAViewerWhoDidNotKnowLeavesItWatched).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AwayCatchUpTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { 200 to "{}" }
    private val prefs = Prefs(context, scope)

    @After fun stop() { server.close(); scope.cancel() }

    private fun signIn(profile: String?) = runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "account-token", profileId = profile)) }
    private fun body(r: RecordingServer.Seen): JsonObject = Json.parseToJsonElement(r.body).jsonObject
    private fun knew(r: RecordingServer.Seen): Boolean? = body(r)["knewPlayed"]?.jsonPrimitive?.booleanOrNull
    private fun sync(d: Downloads) = assertNull(runBlocking { d.syncProgress(RoxyApi(prefs)) })

    // E1 finished at home minutes before the flight; the phone's copy still said unwatched, so it
    // offered E1, and a minute of it played away. The report says the phone did not know.
    @Test fun aViewingFromACopyThatSaidUnwatchedSaysSo() {
        val d = Downloads(context, prefs, scope)
        signIn("pA")
        d.playStarts("e1", played = false)
        d.recordProgress("e1", 77_435, reportedToServer = false)
        sync(d)
        assertEquals("/v1/me/progress", server.seen.single().path)
        assertEquals(false, knew(server.seen.single()))
    }

    // A rewatch of a download, online: the first tick (10 s, under the rewatch's minimum) goes at
    // once and leaves the server's row watched, while this phone's copy now says "in progress".
    // The next report must still say the viewing knew the item was watched, or the server would
    // take the rewatch for a stale copy's and leave it watched until half way.
    @Test fun aRewatchKnowsItWasWatchedToTheEndOfTheViewing() {
        val d = Downloads(context, prefs, scope)
        signIn("pA")
        d.playStarts("e1", played = true)
        d.recordProgress("e1", 10_000, reportedToServer = false)
        sync(d)
        d.recordProgress("e1", 40_000, reportedToServer = false)
        sync(d)
        assertEquals(listOf(true, true), server.seen.map { knew(it) })
    }

    // Played away, then played again (still away): the second viewing goes on from the first's
    // report, which is not sent yet. What the first knew stands, whatever the second began from.
    @Test fun aViewingThatGoesOnFromUnsentReportsKnowsWhatTheyKnew() {
        val d = Downloads(context, prefs, scope)
        signIn("pA")
        d.playStarts("e1", played = false)
        d.recordProgress("e1", 60_000, reportedToServer = false)
        d.playStarts("e1", played = true)
        d.recordProgress("e1", 120_000, reportedToServer = false)
        sync(d)
        assertEquals("one report, the newest", listOf(120_000L), server.seen.map { body(it).getValue("positionMs").jsonPrimitive.content.toLong() })
        assertEquals(false, knew(server.seen.single()))
    }

    // Finished on this phone, then begun again: the phone knows it was watched (its own mark).
    @Test fun aWatchedMarkOfThisPhonesOwnIsWhatItKnowsAfterwards() {
        val d = Downloads(context, prefs, scope)
        signIn("pA")
        d.playStarts("e1", played = false)
        d.recordProgress("e1", 1_380_000, reportedToServer = false)
        d.recordProgress("e1", 0, reportedToServer = false, played = true)
        sync(d) // sent: what the phone knows is no longer in the queue
        d.recordProgress("e1", 45_000, reportedToServer = false)
        sync(d)
        assertEquals(listOf("/v1/me/progress", "/v1/me/played/e1", "/v1/me/progress"), server.seen.map { it.path })
        assertEquals(listOf(false, null, true), server.seen.map { if (it.method == "POST" && it.path == "/v1/me/progress") knew(it) else null })
    }

    // A player started without a play request (adb, an older path) knows nothing: nothing is said,
    // and the server keeps its rule from before.
    @Test fun aViewingNobodyNotedSaysNothing() {
        val d = Downloads(context, prefs, scope)
        signIn("pA")
        d.recordProgress("e9", 60_000, reportedToServer = false)
        sync(d)
        assertTrue("no knewPlayed in " + server.seen.single().body, "knewPlayed" !in body(server.seen.single()))
    }

    @Test fun whatAViewingKnewIsReadFromTheQueueFirst() {
        val pos = PendingProgress("p", "e1", 60_000, at = 1, knewPlayed = false)
        assertEquals("nothing queued: what it began knowing", true, knewOf(emptyList(), "p", "e1", started = true))
        assertEquals("a report of its own queued: what that knew", false, knewOf(listOf(pos), "p", "e1", started = true))
        assertEquals("another profile's is not its own", true, knewOf(listOf(pos), "q", "e1", started = true))
        assertEquals("after a watched mark of its own", true, knewOf(listOf(pos, pos.copy(positionMs = 0, played = true, knewPlayed = null)), "p", "e1", started = false))
        assertEquals("an older build's entry: what it began knowing", true, knewOf(listOf(pos.copy(knewPlayed = null)), "p", "e1", started = true))
    }
}
