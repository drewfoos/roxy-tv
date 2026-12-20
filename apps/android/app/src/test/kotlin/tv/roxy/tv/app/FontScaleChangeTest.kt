package tv.roxy.tv.app

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import tv.roxy.tv.MainActivity

/**
 * A change of the system's font size keeps the app's activity (and so a playing video) and
 * still reaches what Compose draws: the words grow at once, as after a rebuild. See
 * ConfigChangesTest for why (six-area audit L9).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FontScaleChangeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var controller: ActivityController<MainActivity>

    @Before fun setUp() {
        // Signed out (the sign-in page), whatever ran before: see PipLeavingTest.
        kotlinx.coroutines.runBlocking { tv.roxy.tv.RoxyApp.get(context).prefs.clearSession() }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    @After fun tearDown() { controller.pause().stop().destroy() }

    private fun composeRoot(v: View): ViewRootForTest? = when (v) {
        is ViewRootForTest -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { composeRoot(v.getChildAt(it)) }
        else -> null
    }

    @Test fun theFontSizeChangesWithoutARebuild() {
        val before = controller.get()
        val bigger = Configuration(before.resources.configuration).apply { fontScale = 1.15f }
        controller.configurationChange(bigger)
        assertSame("the activity was rebuilt", before, controller.get())
        val root = composeRoot(controller.get().window.decorView) ?: error("no Compose view")
        assertEquals("Compose draws at the new size", 1.15f, root.density.fontScale, 0.001f)
    }
}
