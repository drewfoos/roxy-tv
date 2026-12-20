package tv.roxy.tv.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RemotePlayer

/**
 * "Play on": with a TV picked, the phone reads the TV's "now playing" every few seconds for
 * the bar that drives it, and only while the app is on screen. It used to go on in the
 * background for as long as the process ran: through a whole music session (whose service
 * keeps the process awake) that was 20 requests a minute, and the radio out of its
 * low-power state (six-area audit L2, measured with a counting relay).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteWatchTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val scope = TestScope()
    private var asked = 0
    private val tv = RemotePlayer(deviceId = "tv-1", name = "Living room TV")
    private lateinit var remote: RemotePlay

    @Before fun setUp() {
        // Signed out: this device's own command poll (which also runs on screen) then only waits.
        runBlocking { app.prefs.clearSession() }
        remote = RemotePlay(app, app.api, app.prefs, scope, listPlayers = { asked++; listOf(tv) })
    }

    @After fun tearDown() = scope.cancel()

    private fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }

    @Test fun thePickedDeviceIsWatchedOnlyWhileTheAppIsOnScreen() {
        remote.setForeground(true)
        remote.select(tv)
        pass(9_500)
        assertEquals("on screen: at once, then every 3 s", 4, asked)

        remote.setForeground(false) // Home pressed: music may play on in the background
        pass(5 * 60_000)
        assertEquals("nothing asked in the background", 4, asked)

        remote.setForeground(true)
        pass(0)
        assertEquals("back on screen it looks again at once", 5, asked)
        pass(3_000)
        assertEquals(6, asked)
    }

    @Test fun aDevicePickedOffScreenIsWatchedOnceTheAppIsBack() {
        remote.select(tv) // no activity started (a widget, a test): nothing on screen
        pass(30_000)
        assertEquals(0, asked)
        remote.setForeground(true)
        pass(0)
        assertEquals(1, asked)
    }

    @Test fun twoActivitiesOnScreenOneLeftStillWatches() {
        remote.setForeground(true) // the pages
        remote.setForeground(true) // the TV's player over them
        remote.select(tv)
        pass(0)
        remote.setForeground(false) // the player closed: the pages are still on screen
        pass(6_500)
        assertEquals(3, asked)
    }

    @Test fun thisPhonePickedEndsTheWatch() {
        remote.setForeground(true)
        remote.select(tv)
        pass(0)
        remote.select(null)
        pass(30_000)
        assertEquals(1, asked)
    }
}
