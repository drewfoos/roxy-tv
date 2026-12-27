package tv.roxy.tv.data

import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.phone.music.BACKDROPS

/**
 * The open player's background until one is chosen: the bokeh, moving with the music (the
 * owner, 2026-12-27). One that was chosen stays, whatever the default is now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BackdropPrefsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)

    @After fun stop() {
        // As found: the store is one per process.
        runBlocking { prefs.setMusicBackdrop("bokeh"); prefs.setMusicBackdropMoves(true) }
        scope.cancel()
    }

    private fun nextStart() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).let { s -> Prefs(context, s).let { it.musicBackdrop.value to it.musicBackdropMoves.value }.also { s.cancel() } }

    @Test fun itIsTheBokehMovingWithTheMusicUntilAnotherIsChosen() {
        assertEquals("bokeh" to true, prefs.musicBackdrop.value to prefs.musicBackdropMoves.value)
        assertTrue("one of the list", BACKDROPS.any { it.first == prefs.musicBackdrop.value })
        runBlocking { prefs.setMusicBackdrop("cover"); prefs.setMusicBackdropMoves(false) }
        assertEquals("what was chosen stays", "cover" to false, nextStart())
    }
}
