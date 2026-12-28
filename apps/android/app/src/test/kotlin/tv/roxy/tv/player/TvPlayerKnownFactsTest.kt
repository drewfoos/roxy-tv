package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import tv.roxy.tv.api.MediaSource
import tv.roxy.tv.api.MediaStream
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import java.io.File
import java.time.Duration

/**
 * The TV's player opened on a video whose file is known already: the page that was pressed
 * read it with the item, which is how every play from Home or a series' page begins. Nothing
 * is waited for then, and on the TV the work begun while the session is being made runs at
 * once (its scope is the activity's, Main.immediate; the phone's waits for the next frame):
 * everything it needs has to be there. With "Auto" it was not, and the app of 0.8.41 to 0.8.43
 * crashed at every play on a TV.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TvPlayerKnownFactsTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var controller: ActivityController<PlayerActivity>? = null
    private val sid = "00000000-0000-0000-0000-000000000001"
    private val server = RecordingServer { s ->
        when {
            s.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${tv.roxy.tv.data.Compat.CLIENT_LEVEL},"minClient":1}}"""
            s.path.endsWith("/token") -> 200 to """{"token":"mt","expiresAt":"2099-01-01T00:00:00Z"}"""
            else -> 200 to "{}"
        }
    }

    private val before = Thread.getDefaultUncaughtExceptionHandler()
    private val crashes = mutableListOf<Throwable>()

    @Before fun animationsStand() {
        // The loading circle turns for ever, and a clock moved by hand would never be done with its frames.
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        // What closes the app on a device: work of the session that throws, which nobody catches.
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
    }
    @Before fun signIn() = runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", userName = "u", profileId = "p")) }
    @After fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        runCatching { server.close() }
        Thread.setDefaultUncaughtExceptionHandler(before)
        runBlocking { app.prefs.clearSession() }
    }

    private fun opened(settings: PlayerSettings): PlayerSession {
        app.fetchedSources.put(MediaSource(
            id = sid, container = "matroska,webm", size = 1_400_000_000, durationMs = 1_421_000,
            streams = listOf(MediaStream(index = 0, type = "video", codec = "h264", width = 1920, height = 1080), MediaStream(index = 1, type = "audio", codec = "aac", language = "jpn")),
        ))
        val intent = PlayerActivity.intent(app, "${server.url}/v1/stream/$sid?mt=mt", "The End of the World", "item-1", sid, 0, settings, subtitleLine = "Show  S01E14", episode = true)
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup().also { controller = it }
        val s = PlayerActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(c.get()) as PlayerSession
        s.player.surfaceCreated(FakeHolder())
        val until = System.nanoTime() + 5_000_000_000
        while (MPVLib.newest().loads == 0 && crashes.isEmpty() && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(5) }
        crashes.firstOrNull()?.let { throw AssertionError("the app would have closed here: $it", it) }
        return s
    }

    @Test fun itOpensWithAuto() {
        val s = opened(PlayerSettings())
        assertEquals("the file is asked for", 1, MPVLib.newest().loads)
        // And what was worked out while the session was being made is still there after it.
        val choices = PlayerSession::class.java.getDeclaredField("autoAll").apply { isAccessible = true }.get(s) as List<*>
        assertTrue("Auto has something to choose from", choices.isNotEmpty())
    }

    @Test fun itOpensAsTheFileIs() {
        opened(PlayerSettings(qualityWifi = "original", qualityMobile = "original"))
        assertEquals(1, MPVLib.newest().loads)
    }

    /** Whatever the start touches is there when it runs: nothing of the session gets its value after its init block. */
    @Test fun nothingIsSetUpAfterTheStart() {
        val lines = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readLines()
        val init = lines.indexOf("    init {")
        val over = (init until lines.size).first { lines[it] == "    }" }
        val end = (over until lines.size).first { lines[it] == "}" }
        assertTrue(init > 0 && end > over)
        val late = (over until end).filter { Regex("""^ {4}(@\S+ )*((private|internal|override|public|lateinit) )*(val|var) .*( =( |$)| by )""").containsMatchIn(lines[it]) && "get() =" !in lines[it] }
        assertEquals("put these above the init block", emptyList<String>(), late.map { "${it + 1}: ${lines[it].trim()}" })
    }
}
