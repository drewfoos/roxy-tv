package tv.roxy.tv.player

import android.content.Intent
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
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
import tv.roxy.tv.data.PlayerSettings
import java.time.Duration

/**
 * The app's main thread never calls into mpv, so it never waits for it (Kodi audit
 * 2026-12-19: about 32 reads a second, each answered only when mpv's core had a moment,
 * which while it opened a file was a third of a second and during a heavy seek more; Kodi's
 * rule is that the screen never waits for the player). The real player page runs here over
 * the tests' stand-in for libmpv, which notes every call and the thread that made it: a
 * film is opened, plays, is paused, sought, muted, sped up, its stats overlay shown, and
 * closed, and the main thread has made none of the calls. The controls still follow what
 * mpv reports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MainThreadMpvCallsTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var controller: ActivityController<PlayerActivity>? = null

    @Before fun signedOut() { kotlinx.coroutines.runBlocking { app.prefs.clearSession() } }
    @After fun tearDown() { runCatching { controller?.pause()?.stop()?.destroy() } }

    private fun intentFor(i: Int): Intent = PlayerActivity.intent(
        app, "http://127.0.0.1:9/v1/stream/00000000-0000-0000-0000-%012d?mt=x".format(i), "Episode $i", "item-$i",
        "00000000-0000-0000-0000-%012d".format(i), 0, PlayerSettings(), episode = true,
    )

    private fun sessionOf(a: PlayerActivity): PlayerSession =
        PlayerActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(a) as PlayerSession

    private fun surfaces(v: View, out: MutableList<SurfaceView> = mutableListOf()): List<SurfaceView> {
        if (v is SurfaceView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) surfaces(v.getChildAt(i), out)
        return out
    }

    /** Gives the page's video surface to its player (Robolectric's holders never make one). */
    private fun surfaceCreated(a: PlayerActivity) {
        val holder = FakeHolder()
        for (sv in surfaces(a.window.decorView)) for (cb in shadowOf(sv).fakeSurfaceHolder.callbacks.toList()) { cb.surfaceCreated(holder); cb.surfaceChanged(holder, 1, 1920, 1080) }
    }

    /** Time passes on the main thread ([ms] of it), with the player's own threads given theirs. */
    private fun idle(session: PlayerSession?, lib: MPVLib?, ms: Long) {
        var left = ms
        while (left > 0) {
            session?.player?.settled()
            lib?.takeIf { it.initialised && !it.destroyed }?.settle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
            Thread.sleep(2)
            left -= 250
        }
    }

    @Test fun theMainThreadNeverCallsIntoMpv() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(1)).setup().also { controller = it }
        val a = c.get()
        val session = sessionOf(a)
        val lib = MPVLib.newest()
        idle(session, lib, 500)
        surfaceCreated(a)
        idle(session, lib, 1_000)
        assertEquals("the film was opened", 1, lib.loads)

        // Twenty seconds of playing: mpv reports the picture's time as it moves, and nobody asks.
        for (i in 1..80) { lib.say("time-pos", i * 0.25); idle(session, lib, 250) }
        assertEquals("the controls follow what mpv reports", 20.0, session.position.positionSec, 0.3)
        assertEquals(1440.0, session.ui.durationSec, 0.0)
        assertEquals("its tracks are listed", listOf("jpn"), session.ui.audioTracks.map { it.lang })
        assertEquals(1, session.ui.currentAid)
        assertFalse(session.ui.paused)

        // What a viewer does.
        session.actions.togglePause(); idle(session, lib, 500)
        assertTrue("paused, as mpv reported back", session.ui.paused)
        session.actions.togglePause()
        session.actions.seekBy(10); idle(session, lib, 500)
        assertEquals(30.0, session.position.positionSec, 0.3)
        session.actions.toggleMute()
        assertTrue("a mute shows at once, before mpv has heard of it", session.ui.muted)
        session.actions.setSpeed(1.5)
        session.actions.selectSubtitle(1)
        assertEquals("so does a subtitle chosen", 1, session.ui.currentSid)
        session.actions.toggleFill()
        idle(session, lib, 500)
        assertEquals(listOf<Any?>(true), lib.sets("mute"))
        assertEquals(1.5, session.ui.speed, 0.0)
        assertTrue(session.ui.fillScreen)
        assertEquals(1, session.ui.currentSid)

        // The stats overlay: its figures are asked of mpv itself, by another thread.
        session.toggleStats()
        val began = System.currentTimeMillis()
        while (session.statsLines.isEmpty() && System.currentTimeMillis() - began < 10_000) idle(session, lib, 1_000)
        assertTrue("the overlay has its lines", session.statsLines.isNotEmpty())
        val reads = lib.calls.filter { it.kind == "get" }
        assertTrue("mpv was asked for them", reads.any { it.name == "frame-drop-count" })

        c.pause().stop().destroy(); controller = null
        idle(null, null, 500)
        assertTrue(session.player.settled())
        assertTrue("mpv ended with the player", lib.destroyed)

        assertEquals("calls into mpv made by the main thread", emptyList<MPVLib.Call>(), lib.onMain)
        assertTrue("and there were calls: ${lib.calls.size}", lib.calls.size > 100)
    }

    @Test fun aBusyMpvDoesNotHoldTheControls() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(2)).setup().also { controller = it }
        val a = c.get()
        val session = sessionOf(a)
        val lib = MPVLib.newest()
        idle(session, lib, 500); surfaceCreated(a); idle(session, lib, 1_000)
        lib.say("time-pos", 5.0); idle(session, lib, 500)

        // mpv's core answers nothing (a heavy seek, a file that opens, a decoder that stalls).
        lib.hold()
        try {
            val began = System.nanoTime()
            session.actions.seekBy(10)
            session.actions.togglePause()
            session.actions.toggleMute()
            session.refreshUi(forceGlue = true)
            // Two seconds of the page's own half-second look at the player.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
            val ms = (System.nanoTime() - began) / 1_000_000
            // (Had it called into mpv, the stand-in would have failed the test where it waited.)
            assertTrue("the main thread went on ($ms ms) while mpv answered nothing", ms < 4_000)
            assertTrue(session.ui.muted)
            assertEquals("the place it was sent to, shown before mpv has heard of it", 15.0, session.position.positionSec, 0.01)
        } finally {
            lib.release()
        }
        idle(session, lib, 500)
        assertEquals("mpv was told all of it once it answered", listOf("seek", "pause=true", "mute=true"), lib.told().takeLast(3))
        assertEquals(emptyList<MPVLib.Call>(), lib.onMain)
    }

    // Measured on the TV (0.8.20, controls up): every half-second tick of a playing video
    // made a new controls' state, so the whole layer was composed and drawn again (5-16 ms
    // of the main thread's 10-26 ms a frame). The playhead is its own state now: a tick
    // moves it, and the controls' state stays the one they were drawn from.
    @Test fun aTickMovesOnlyThePlayhead() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(3)).setup().also { controller = it }
        val a = c.get()
        val session = sessionOf(a)
        val lib = MPVLib.newest()
        idle(session, lib, 500); surfaceCreated(a); idle(session, lib, 1_000)
        lib.say("time-pos", 5.0); idle(session, lib, 1_000)
        val drawnFrom = session.ui
        for (i in 1..12) { lib.say("time-pos", 5.0 + i * 0.25); idle(session, lib, 250) }
        assertEquals("the playhead follows what mpv reports", 8.0, session.position.positionSec, 0.3)
        assertTrue("the controls' state is the one they were drawn from", drawnFrom === session.ui)
        session.actions.toggleMute(); idle(session, lib, 250)
        assertTrue("a change of the controls themselves still makes a new one", drawnFrom !== session.ui && session.ui.muted)
    }
}
