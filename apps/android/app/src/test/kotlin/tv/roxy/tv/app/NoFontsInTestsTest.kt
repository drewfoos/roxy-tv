package tv.roxy.tv.app

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import java.io.File

/**
 * An app started by a unit test installs no fonts. Each test has an app of its own, and
 * its folder is kept until the whole run is over: where the fonts are there to be
 * installed (they are not in the repository; a developer's machine has them) every test
 * left 39 MB behind, 12 GB a run, in the machine's temporary space, and a run that no
 * longer fitted ended in "Disk quota exceeded" in whichever tests came last.
 *
 * On a machine without the fonts this passes either way: there is nothing to install.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoFontsInTestsTest {
    @Test fun anAppUnderTestCopiesNoFonts() {
        val app = RoxyApp.get(ApplicationProvider.getApplicationContext())
        assertTrue("this is such an app", RoxyApp.underUnitTest())
        val copied = File(app.filesDir, "fonts").listFiles().orEmpty().filter { it.extension in setOf("ttf", "ttc", "otf") }
        assertEquals("fonts in the test's own folder", emptyList<String>(), copied.map { it.name })
        assertEquals("the player is still told where they would be", File(app.filesDir, "fonts"), app.fontsDir)
    }
}
