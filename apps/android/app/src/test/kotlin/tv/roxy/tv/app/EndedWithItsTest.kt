package tv.roxy.tv.app

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp

/**
 * The app of a test does nothing any more once the test is over. The settings are one file for
 * the whole run: an app still at work signed a later test's app out (seen in CI, where the
 * tests come in another order, 2027-01-02).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EndedWithItsTest {
    @Test fun a_oneApp() {
        before = ApplicationProvider.getApplicationContext<RoxyApp>().scope
        assertTrue(before!!.isActive)
    }

    @Test fun b_isOverWhenTheNextTestBegins() = assertFalse(before!!.isActive)

    private companion object { var before: CoroutineScope? = null }
}
