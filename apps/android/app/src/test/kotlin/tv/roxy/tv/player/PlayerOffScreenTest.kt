package tv.roxy.tv.player

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import java.io.File
import java.lang.ref.WeakReference
import java.time.Duration

/**
 * A player that is not seen does nothing (six-area audit L4): the phone's page left with its
 * video paused kept the session's half-second looks (frames asked of a stopped window, the
 * sound's route), and a wait for the server looked every 5 s for as long as the app was away.
 * And a closed session lets go of what it was on (L11): a press handler of its page can keep
 * it a while in Compose's accessibility cache, and it held the activity, its previews and lists.
 * The real player activity over the tests' stand-in for libmpv.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerOffScreenTest {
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

    private fun idle(ms: Long) {
        var left = ms
        while (left > 0) {
            MPVLib.made.lastOrNull()?.takeIf { it.initialised && !it.destroyed }?.settle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(2); left -= 250
        }
    }

    @Test fun offScreenTheSessionsLooksRest() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(1)).setup().also { controller = it }
        val s = sessionOf(c.get())
        idle(2_000)
        assertTrue("it looks twice a second: ${s.ticks}", s.ticks >= 3)
        s.hostStopped()
        idle(500)
        val at = s.ticks
        idle(5_000)
        assertEquals("no look while off screen", at, s.ticks)
        s.hostStarted()
        idle(1_500)
        assertTrue("looking again: ${s.ticks}", s.ticks >= at + 2)
    }

    @Test fun theWaitForTheServerGrowsLonger() {
        assertEquals(listOf(5_000L, 7_500L, 11_250L, 16_875L, 25_312L, 30_000L, 30_000L), (0..6).map { serverWaitMs(it) })
        assertEquals(30_000L, serverWaitMs(1_000))
    }

    /** A player activity opened and closed; its session, and the activity held weakly. Nothing here keeps the activity. */
    private fun closedSession(): Pair<PlayerSession, WeakReference<PlayerActivity>> {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(2)).setup()
        val s = sessionOf(c.get())
        idle(1_000)
        val activity = WeakReference(c.get())
        c.pause().stop().destroy()
        idle(1_000)
        return s to activity
    }

    // (Of the stand-in: a test that waited for its events just as the app ended it waited 10 s, and failed.)
    @Test fun aPlayerThatEndedHasNothingLeftToBeHeard() {
        closedSession()
        val ended = MPVLib.made.last()
        assertTrue("it has ended", ended.destroyed)
        ended.settle()
    }

    @Test fun aClosedSessionHoldsNothingOfItsActivity() {
        val (s, activity) = closedSession()
        assertTrue(s.destroyed)
        assertEquals("its host is no longer the activity", "Closed", s.host.javaClass.simpleName)
        assertNull(s.trickplay)
        // The session, still held as a press handler would hold it, reaches nothing of the activity.
        val a = activity.get() ?: return
        assertNull("the closed session keeps the activity alive", heldBy(s, a))
    }

    // The phone's page: off screen the session rests, and after minutes of it the player is let
    // go and made again, paused where it was, when the page is back. (Checked in its source: the
    // page needs the whole app around it.)
    @Test fun thePhonesPageRestsItsPlayerAndLetsItGoAfterMinutes() {
        val src = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneEpisode.kt").readText()
        val stop = src.lines().single { "LifecycleEventEffect(Lifecycle.Event.ON_STOP)" in it }
        assertTrue("it.hostStopped(); letGoLater(it)" in stop)
        val later = src.substring(src.indexOf("    fun letGoLater(s: PlayerSession) {")).substringBefore("\n    }\n")
        assertTrue("kotlinx.coroutines.delay(tv.roxy.tv.player.Away.LET_GO_MS)" in later)
        assertTrue("not the floating window", "if (main?.inPip == true || session !== s || s.destroyed) return@launch" in later)
        assertTrue("s.destroy()" in later)
        val start = src.substring(src.indexOf("LifecycleEventEffect(Lifecycle.Event.ON_START) {")).substringBefore("\n    }\n")
        assertTrue("if (letGo) { letGo = false; session = null; rebuilt++ } else session?.hostStarted()" in start)
        assertTrue("made again by the page's own start", "LaunchedEffect(episodeId, rebuilt) {" in src)
        assertEquals(5 * 60_000L, Away.LET_GO_MS)
    }
}
