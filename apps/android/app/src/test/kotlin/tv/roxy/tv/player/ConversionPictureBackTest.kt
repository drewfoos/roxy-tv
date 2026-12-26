package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import java.time.Duration

/**
 * 2026-12-26, a phone on a slow line: the player had gone down to 480p by itself, the app was
 * left and opened again, and the picture stayed black while the sound went on. The picture is
 * given up with its surface and asked for again on the next one; for a file mpv then goes back
 * and reads the picture anew, but a conversion cannot be gone back in, so its picture began
 * only after everything already read ahead (two and a half minutes on the emulator). The
 * conversion is asked for again from where it is. A player session over the tests' stand-in
 * for libmpv and a stand-in server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ConversionPictureBackTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var scope: CoroutineScope? = null
    private var session: PlayerSession? = null
    private val holder = FakeHolder()
    private val source = """{"id":"s1","container":"matroska,webm","size":600000000,"durationMs":1440000,
        "streams":[{"index":0,"type":"video","codec":"h264","width":1920,"height":1080},{"index":1,"type":"audio","codec":"aac","language":"jpn"}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1","api":{"level":1,"minClient":0}}"""
            "/v1/sources/s1" -> 200 to source
            "/v1/sources/s1/token" -> 200 to """{"token":"tok","expiresAt":"2099-01-01T00:00:00Z"}"""
            else -> 404 to """{"error":"no"}"""
        }
    }

    @After fun tearDown() {
        runCatching { session?.destroy(); scope?.cancel() }
        server.close()
        runBlocking { app.prefs.clearSession(); app.prefs.saveSettings(PlayerSettings()) }
    }

    private fun idleUntil(ms: Long, done: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < until) {
            MPVLib.made.lastOrNull()?.takeIf { it.initialised && !it.destroyed }?.settle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(20)
        }
    }

    private fun loadfiles(lib: MPVLib) = lib.calls.filter { it.kind == "command" && it.name == "loadfile" }.map { (it.value as List<*>)[1].toString() }

    /** An episode playing at [quality], 139 s in. */
    private fun playing(quality: String): Pair<PlayerSession, MPVLib> {
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1", serverId = "srv-1"))
            app.prefs.saveSettings(app.prefs.settings.value.copy(qualityWifi = quality, qualityMobile = quality))
        }
        val host = object : PlayerSession.Host { override fun back() {} }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val params = PlayerSession.Params(url = "${server.url}/v1/stream/s1?mt=x", title = "Episode", subtitleLine = "", itemId = "i1", sourceId = "s1",
            startSeconds = 0, local = false, hwdec = "auto", vo = "gpu", subMode = "full", forceSid = 0, audioLangs = listOf("jpn"), subLangs = listOf("eng"),
            anime = true, showStats = false)
        val session = PlayerSession(app, app, params, scope!!, host).also { this.session = it }
        val lib = MPVLib.newest()
        session.player.surfaceCreated(holder)
        idleUntil(15_000) { loadfiles(lib).isNotEmpty() }
        assertEquals("opened", 1, loadfiles(lib).size)
        lib.say("time-pos", 139.0)
        idleUntil(500) { false }
        return session to lib
    }

    /** Away and back, as the page does it: paused when stopped, the surface gone and a new one there. */
    private fun awayAndBack(session: PlayerSession) {
        session.player.setPaused(true)
        session.player.surfaceDestroyed(holder)
        idleUntil(500) { false }
        session.player.surfaceCreated(holder)
        idleUntil(2_000) { loadfiles(MPVLib.newest()).size >= 2 }
    }

    @Test fun aConversionIsAskedForAgainFromWhereItIsWhenItsPictureComesBack() {
        val (session, lib) = playing("480")
        assertTrue(loadfiles(lib)[0], "/transcode?" in loadfiles(lib)[0])
        awayAndBack(session)
        assertEquals("asked for again, once: ${loadfiles(lib)}", 2, loadfiles(lib).size)
        assertTrue(loadfiles(lib)[1], "/transcode?" in loadfiles(lib)[1] && "height=480" in loadfiles(lib)[1] && "start=139.000" in loadfiles(lib)[1])
        // With its picture (the option holds for the file), and paused as it was left.
        assertEquals("auto", lib.sets("vid").last())
        assertEquals(true, lib.sets("pause").last())
    }

    @Test fun aVideoThatPlaysOnComesBackPlaying() {
        val (session, lib) = playing("480")
        session.player.surfaceDestroyed(holder) // (the surface alone: nothing paused it)
        idleUntil(500) { false }
        session.player.surfaceCreated(holder)
        idleUntil(2_000) { loadfiles(lib).size >= 2 }
        assertEquals(2, loadfiles(lib).size)
        assertEquals(false, lib.sets("pause").last())
    }

    @Test fun aFilePlayedAsItIsIsLeftOpen() {
        val (session, lib) = playing("original")
        assertTrue(loadfiles(lib)[0], "/v1/stream/s1" in loadfiles(lib)[0])
        awayAndBack(session)
        assertEquals("mpv goes back in it by itself", 1, loadfiles(lib).size)
        assertEquals("auto", lib.sets("vid").last())
    }

    @Test fun aConversionStillWaitingForItsSurfaceIsAskedForOnce() {
        val (session, lib) = playing("480")
        session.player.surfaceDestroyed(holder)
        session.actions.seekTo(900.0) // asked for with no surface: it waits for one
        idleUntil(500) { false }
        assertEquals(1, loadfiles(lib).size)
        session.player.surfaceCreated(holder)
        idleUntil(1_500) { false }
        assertEquals("${loadfiles(lib)}", 2, loadfiles(lib).size)
        assertTrue(loadfiles(lib)[1], "start=900.000" in loadfiles(lib)[1])
    }
}
