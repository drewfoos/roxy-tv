package tv.roxy.tv.player

import android.content.Intent
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.job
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
import tv.roxy.tv.data.PlayerSettings
import java.lang.ref.WeakReference
import java.time.Duration

/**
 * A session that ended leaves nothing running on its host. A TV's player takes every new
 * title asked of it while it is open (a Watch Next card, "Play on" from the phone, a new
 * pick): each ends the session that was playing and makes another on the same activity. The
 * ended ones stayed alive, with their players, until the activity closed: two coroutines of
 * each waited on for good on the activity's scope (41 sessions after 40 requests: Kodi audit,
 * 2026-12-19). The real activity, over the tests' stand-in for libmpv.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class SessionEndTest {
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
        while (left > 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(2); left -= 250 }
    }

    private fun gc() { repeat(5) { System.gc(); System.runFinalization(); Thread.sleep(40) } }

    @Test fun aPlayerAskedForAnotherTitleKeepsNothingOfTheLast() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intentFor(0)).setup().also { controller = it }
        val a = c.get()
        idle(1_000)
        val sessions = mutableListOf(WeakReference(sessionOf(a)))
        val running = a.lifecycleScope.coroutineContext.job.children.count()
        repeat(8) { i ->
            c.newIntent(intentFor(i + 1))
            idle(1_000)
            assertTrue("a new session for the new title", sessions.none { it.get() === sessionOf(a) })
            sessions += WeakReference(sessionOf(a))
        }
        assertEquals("what runs on the activity's scope is what one session runs", running, a.lifecycleScope.coroutineContext.job.children.count())
        assertTrue("the ended sessions are ended", sessions.dropLast(1).all { it.get()?.destroyed != false })
        idle(1_000)
        gc()
        // (What the collector has let go of by now is not exact: all of them were held before, to the last.)
        val alive = sessions.count { it.get() != null }
        assertTrue("of 9 sessions $alive are still held: the ended ones are free to go", alive <= 4)
    }
}
