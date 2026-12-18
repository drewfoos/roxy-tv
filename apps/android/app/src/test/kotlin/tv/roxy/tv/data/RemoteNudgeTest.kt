package tv.roxy.tv.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RemoteCommand

/**
 * The server answers a player's "Play on" poll with watchState when its profile's watch
 * state changed on another device (an episode finished or marked on the phone): the app
 * reads its lists again (Home, Continue Watching), as after a change of its own. A TV left
 * on Home showed the phone's finished episode as next until something reloaded it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteNudgeTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Test fun aWatchStateNudgeReloadsTheLists() {
        val before = app.items.changes.value
        runBlocking { app.remote.handle(RemoteCommand(type = "watchState")) }
        assertTrue("the lists were not told", app.items.changes.value > before)
    }

    @Test fun anotherCommandDoesNot() {
        val before = app.items.changes.value
        runBlocking { app.remote.handle(RemoteCommand(type = "pause")) } // no player: nothing happens
        assertEquals(before, app.items.changes.value)
    }
}
