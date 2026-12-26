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
 * 2026-12-26: changing the quality took the seek bar to the beginning for a moment, and the
 * Skip intro button came up. mpv says 0:00 of a conversion that has opened until its first
 * picture is there, and that was taken for the place; so did everything that asked where the
 * video was in that moment: a second change of quality, a stream lost right then. A player
 * session over the tests' stand-in for libmpv (which says 0:00 of a conversion as mpv does)
 * and a stand-in server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ReloadPlaceTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var scope: CoroutineScope? = null
    private var session: PlayerSession? = null
    private val source = """{"id":"s1","container":"matroska,webm","size":6000000000,"durationMs":1440000,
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

    /** The places the controls showed since the last look. */
    private val shown = mutableListOf<Double>()
    private fun watch(session: PlayerSession, ms: Long) = idleUntil(ms) { shown += session.position.positionSec; false }

    /** An episode opened at [quality], from [start], and playing at [at] (null: its first picture not there yet). */
    private fun playing(quality: String, start: Int = 0, at: Double? = 203.0): Pair<PlayerSession, MPVLib> {
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1", serverId = "srv-1"))
            app.prefs.saveSettings(app.prefs.settings.value.copy(qualityWifi = quality, qualityMobile = quality))
        }
        val host = object : PlayerSession.Host { override fun back() {} }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val params = PlayerSession.Params(url = "${server.url}/v1/stream/s1?mt=x", title = "Episode", subtitleLine = "", itemId = "i1", sourceId = "s1",
            startSeconds = start, local = false, hwdec = "auto", vo = "gpu", subMode = "full", forceSid = 0, audioLangs = listOf("jpn"), subLangs = listOf("eng"),
            anime = true, showStats = false)
        val session = PlayerSession(app, app, params, scope!!, host).also { this.session = it }
        val lib = MPVLib.newest()
        lib.holdsPicture = at == null
        session.player.surfaceCreated(FakeHolder())
        idleUntil(15_000) { loadfiles(lib).isNotEmpty() }
        if (at != null) {
            lib.say("time-pos", at)
            idleUntil(300) { session.position.positionSec == at }
            session.refreshUi()
            assertEquals(at, session.position.positionSec, 0.0)
        }
        return session to lib
    }

    private fun change(session: PlayerSession, lib: MPVLib, key: String) {
        val n = loadfiles(lib).size
        lib.holdsPicture = true
        session.actions.setQuality(key)
        idleUntil(2_000) { loadfiles(lib).size > n }
        assertEquals("asked for: ${loadfiles(lib)}", n + 1, loadfiles(lib).size)
    }

    @Test fun theBarStaysWhereItIsWhileAnotherQualityOpens() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        watch(session, 1_500) // open, its first picture not there for seconds: mpv says 0:00
        assertEquals("the stand-in says what mpv says", 0.0, session.player.timePosSeconds()!!, 0.0)
        assertTrue("$shown", shown.isNotEmpty() && shown.all { it == 203.0 })
        assertEquals("to the car, the remote and a page that is made again too", 203_000L, session.positionMs())

        lib.say("time-pos", 203.2)
        lib.send(MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
        idleUntil(300) { false }
        session.refreshUi()
        assertEquals("and goes on from there", 203.2, session.position.positionSec, 0.0)
        lib.say("time-pos", 40.0) // (gone back by hand)
        idleUntil(300) { false }
        session.refreshUi()
        assertEquals(40.0, session.position.positionSec, 0.0)
    }

    @Test fun aSecondChangeBeforeThePictureKeepsThePlace() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        watch(session, 300)
        change(session, lib, "720")
        assertTrue(loadfiles(lib).last(), "height=720" in loadfiles(lib).last() && "start=203.000" in loadfiles(lib).last())
    }

    @Test fun aStreamLostBeforeItsPictureIsAskedForWhereItWas() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        watch(session, 300)
        val n = loadfiles(lib).size
        lib.send(MPVLib.MpvEvent.MPV_EVENT_END_FILE)
        idleUntil(10_000) { loadfiles(lib).size > n }
        assertTrue(loadfiles(lib).last(), loadfiles(lib).size > n && "start=203.000" in loadfiles(lib).last())
    }

    @Test fun theAppBackBeforeThePictureIsAskedForWhereItWas() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        val holder = FakeHolder()
        session.player.surfaceDestroyed(holder)
        watch(session, 300)
        val n = loadfiles(lib).size
        session.player.surfaceCreated(holder)
        idleUntil(2_000) { loadfiles(lib).size > n }
        assertTrue(loadfiles(lib).last(), loadfiles(lib).size > n && "start=203.000" in loadfiles(lib).last())
    }

    // The app hears of a move once: the phone leaves the Wi-Fi with the new quality open and
    // its picture not there yet.
    @Test fun anotherAddressBeforeThePictureIsFollowedToWhereItWas() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        watch(session, 300)
        val n = loadfiles(lib).size
        runBlocking { app.prefs.saveSession(app.prefs.session.value.copy(serverUrl = server.url.replace("127.0.0.1", "localhost"))) }
        idleUntil(5_000) { loadfiles(lib).size > n }
        assertTrue(loadfiles(lib).last(), loadfiles(lib).size > n && "//localhost:" in loadfiles(lib).last() && "start=203.000" in loadfiles(lib).last())
    }

    // A server may begin a stream elsewhere (never past the end of a file cut short): once the
    // picture has been there a moment, what mpv says is the place.
    @Test fun aStreamThatBeginsElsewhereIsShownWhereItIs() {
        val (session, lib) = playing("720")
        change(session, lib, "480")
        lib.say("time-pos", 100.0)
        lib.send(MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
        idleUntil(8_000) { session.refreshUi(); session.position.positionSec == 100.0 }
        assertEquals(100.0, session.position.positionSec, 0.0)
    }

    // Resumed at 2:48 and gone back before the first picture: the stream begins at 2:48, so it is
    // asked for again (0:10 was taken for a place it held, by mpv's 0:00), and shown there.
    @Test fun goingBackBeforeTheFirstPictureAsksForThatPlace() {
        val (session, lib) = playing("480", start = 168, at = null)
        assertTrue(loadfiles(lib)[0], "start=168" in loadfiles(lib)[0])
        lib.say("demuxer-cache-time", 180.0)
        watch(session, 300)
        assertTrue("$shown", shown.all { it == 168.0 })
        session.actions.seekTo(10.0)
        idleUntil(2_000) { loadfiles(lib).size >= 2 }
        assertTrue(loadfiles(lib).last(), loadfiles(lib).size == 2 && "start=10.000" in loadfiles(lib).last())
        lib.say("time-pos", 10.1)
        idleUntil(300) { false }
        session.refreshUi()
        assertEquals("not back to where it was resumed", 10.1, session.position.positionSec, 0.0)
    }
}
