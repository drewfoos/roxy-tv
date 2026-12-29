package tv.roxy.tv.app

import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.MainActivity
import tv.roxy.tv.RoxyApp
import java.time.Duration

/** The app's screens say when they come and go, so that the music on a TV hears that the app was left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LeavingTest {
    @Test fun thePagesGoneFromTheScreenAreTheAppLeft() {
        val app = ApplicationProvider.getApplicationContext<RoxyApp>()
        var left = 0
        app.whileOpen.left = { left++ }
        fun rest() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val pages = Robolectric.buildActivity(MainActivity::class.java, Intent()).create().start()
        rest()
        assertEquals("on the screen", 0, left)
        pages.stop()
        rest()
        assertEquals("Home was pressed", 1, left)
        pages.restart()
        rest()
        assertEquals(1, left)
        // Gone for a moment (the page is built anew): it says that it is back, and nobody left.
        pages.stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        pages.restart()
        rest()
        assertEquals("back at once", 1, left)
        pages.stop().destroy()
        rest()
        assertEquals("told each time", 2, left)
    }
}
