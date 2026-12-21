package tv.roxy.tv.ui

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.UserData
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadState

/**
 * Offline audit OA-1 (2026-12-20), through the app's own play request: what a viewing knew of
 * the item when it began is what its reports say (knewPlayed). Away, that is the download's
 * copy; with the server there, the server's answer, so a rewatch of an episode finished
 * elsewhere is taken for one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewingKnowsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val app = RoxyApp.get(context)

    /** The server's word on E1: finished at home. Null: it does not answer for items (away, as far as the play is concerned). */
    @Volatile private var serverSays: Boolean? = null
    // A stand-in answers as Roxy: the app asks who the server is before it asks for anything.
    private val server = RecordingServer { seen ->
        when {
            seen.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            seen.path == "/v1/items/e1" && serverSays != null -> 200 to """{"id":"e1","type":"episode","title":"One","userData":{"played":$serverSays}}"""
            seen.path.startsWith("/v1/items/") -> 503 to """{"error":"away"}"""
            else -> 200 to "{}"
        }
    }

    private val e1 = Item(id = "e1", type = "episode", title = "One", seriesId = "show", hasMedia = true,
        mediaSources = listOf(Item.Source(id = "src1", container = "mkv", size = 1_000, isPrimary = true)),
        userData = UserData(played = false)) // the copy made before the finish at home
    private val show = Item(id = "show", type = "series", title = "Show")

    private fun downloaded() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "drew")) }
        app.downloads.enqueue(listOf(e1), show)
        app.downloads.update("e1") { it.copy(state = DownloadState.Done, bytesDone = 1_000, bytesTotal = 1_000) }
        app.downloads.videoFile(app.downloads.entry("e1")!!).apply { parentFile?.mkdirs(); writeBytes(ByteArray(1_000)) }
    }

    @After fun stop() {
        app.downloads.deleteAll()
        runBlocking { app.prefs.clearSession() }
        server.close()
    }

    private fun knewOfTheReport(): Boolean? {
        val failure = runBlocking { app.downloads.syncProgress(app.api) }
        val report = server.seen.lastOrNull { it.path == "/v1/me/progress" }
            ?: error("no report: $failure; asked ${server.seen.map { it.method + " " + it.path }}; waiting ${app.downloads.index.value.pendingProgress}")
        return Json.parseToJsonElement(report.body).jsonObject["knewPlayed"]?.jsonPrimitive?.booleanOrNull
    }

    @Test fun awayTheDownloadsCopyIsWhatTheViewingKnew() {
        downloaded()
        serverSays = null
        runBlocking { playRequest(context, e1).getOrThrow() }
        app.downloads.recordProgress("e1", 77_435, reportedToServer = false)
        assertEquals("the copy said unwatched: the server leaves the finish made at home as it is", false, knewOfTheReport())
    }

    @Test fun withTheServerThereItsAnswerIsWhatTheViewingKnew() {
        downloaded()
        serverSays = true
        runBlocking { playRequest(context, e1).getOrThrow() }
        app.downloads.recordProgress("e1", 77_435, reportedToServer = false)
        assertEquals("the server said watched: this is a rewatch", true, knewOfTheReport())
    }
}
