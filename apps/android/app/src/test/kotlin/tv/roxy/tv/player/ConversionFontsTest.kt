package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import java.io.File
import java.time.Duration

/**
 * Six-area audit N1: a conversion for the app carried every font of the file ahead of its
 * first picture, again at every restart (44 MB for Polar Opposites S01E02: 25.5 s to the
 * picture on 15 Mbit/s, 1.2 s without). The app now fetches the fonts as for a file played
 * as it is, asks the conversion for none (`attachments=apart`) and hands mpv the folder, at the
 * first open and at a far seek's restart alike. A player session signed in to a stand-in
 * server, over the tests' stand-in for libmpv; the quality set to 480p.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ConversionFontsTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var scope: kotlinx.coroutines.CoroutineScope? = null
    private var session: PlayerSession? = null
    private val font = "OTTO font".toByteArray()
    private val source = """{"id":"s1","container":"matroska,webm","size":600000000,"durationMs":1440000,
        "streams":[{"index":0,"type":"video","codec":"hevc","profile":"Main 10","bitDepth":10,"width":1920,"height":1080},
        {"index":1,"type":"audio","codec":"opus","language":"jpn"},{"index":2,"type":"subtitle","codec":"ass","language":"eng"}],
        "attachments":[{"index":3,"filename":"Font.ttf"}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1","api":{"level":1,"minClient":0}}"""
            "/v1/sources/s1" -> 200 to source
            "/v1/sources/s1/fonts" -> 200 to """{"fonts":[{"index":3,"filename":"Font.ttf","size":${font.size},"sha256":"${FontStore.sha256(font)}"}]}"""
            "/v1/sources/s1/attachments/3" -> 200 to String(font)
            "/v1/sources/s1/token" -> 200 to """{"token":"tok","expiresAt":"2099-01-01T00:00:00Z"}"""
            else -> 404 to """{"error":"no"}"""
        }
    }

    @After fun tearDown() {
        runCatching { session?.destroy(); scope?.cancel() }
        server.close()
        runBlocking { app.prefs.clearSession(); app.prefs.saveSettings(tv.roxy.tv.data.PlayerSettings()) }
    }

    private fun idleUntil(ms: Long, done: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < until) {
            MPVLib.made.lastOrNull()?.takeIf { it.initialised && !it.destroyed }?.settle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(20)
        }
    }

    private fun loadfiles(lib: MPVLib) = lib.calls.filter { it.kind == "command" && it.name == "loadfile" }.map { (it.value as List<*>)[1].toString() }

    /** What `sub-fonts-dir` held when each loadfile was made. */
    private fun fontsDirs(lib: MPVLib): List<String?> {
        var dir: String? = null
        val out = mutableListOf<String?>()
        for (c in lib.calls) {
            if (c.kind == "set" && c.name == "sub-fonts-dir") dir = c.value as String?
            if (c.kind == "command" && c.name == "loadfile") out += dir
        }
        return out
    }

    @Test fun aConversionAsksForItsFontsApartAndMpvReadsThemFromTheirFolder() {
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1", serverId = "srv-1"))
            app.prefs.saveSettings(app.prefs.settings.value.copy(qualityWifi = "480", qualityMobile = "480"))
        }
        // The session itself, on a host of its own (the activity's pages need not be drawn).
        val host = object : PlayerSession.Host { override fun back() {} }
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
        val params = PlayerSession.Params(url = "${server.url}/v1/stream/s1?mt=x", title = "Episode", subtitleLine = "", itemId = "i1", sourceId = "s1",
            startSeconds = 0, local = false, hwdec = "auto", vo = "gpu", subMode = "full", forceSid = 0, audioLangs = listOf("jpn"), subLangs = listOf("eng"),
            anime = true, showStats = false)
        val session = PlayerSession(app, app, params, scope!!, host).also { this.session = it }
        val lib = MPVLib.newest()
        session.player.surfaceCreated(FakeHolder())
        idleUntil(15_000) { loadfiles(lib).isNotEmpty() }

        val first = loadfiles(lib).firstOrNull()
        assertNotNull("the conversion was opened", first)
        assertTrue(first!!, "/v1/sources/s1/transcode?" in first && "height=480" in first)
        assertTrue("asked for with its fonts apart: $first", "attachments=apart" in first)
        val dir = fontsDirs(lib).first()
        assertTrue("mpv is given the fonts' folder: $dir", !dir.isNullOrEmpty())
        val inIt = File(dir!!).listFiles().orEmpty()
        assertEquals(1, inIt.size)
        assertEquals("the file's font", String(font), inIt[0].readText())
        assertEquals("fetched once", 1, server.seen.count { it.path == "/v1/sources/s1/attachments/3" })

        // A far seek restarts the conversion: its fonts again apart, from the same folder.
        session.actions.seekTo(900.0)
        idleUntil(10_000) { loadfiles(lib).size >= 2 }
        val second = loadfiles(lib)[1]
        assertTrue(second, "start=900.000" in second && "attachments=apart" in second)
        assertEquals(dir, fontsDirs(lib)[1])
        assertEquals("not fetched again", 1, server.seen.count { it.path == "/v1/sources/s1/attachments/3" })
    }
}
