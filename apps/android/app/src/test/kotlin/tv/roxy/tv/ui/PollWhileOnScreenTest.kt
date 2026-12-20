package tv.roxy.tv.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page's poll (the library page following a scan) runs while the page is on screen only:
 * its `delay()` loop went on with the app in the background, as long as the process ran
 * (six-area audit L, the smaller items read).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PollWhileOnScreenTest {
    @get:Rule val compose = createComposeRule()

    private class Page : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun thePollStopsWhileThePageIsOffScreenAndGoesOnAfter() {
        val page = Page().apply { registry.currentState = Lifecycle.State.RESUMED }
        var steps = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides page) { PollWhileOnScreen(on = true, everyMs = 3_000) { steps++ } } }
        compose.mainClock.advanceTimeBy(9_500)
        assertEquals(3, steps)
        compose.runOnIdle { page.registry.currentState = Lifecycle.State.CREATED } // the app left
        compose.mainClock.advanceTimeBy(60_000)
        assertEquals(3, steps)
        compose.runOnIdle { page.registry.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.advanceTimeBy(3_100)
        assertEquals(4, steps)
    }

    @Test fun nothingRunsWhenOff() {
        val page = Page().apply { registry.currentState = Lifecycle.State.RESUMED }
        var steps = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides page) { PollWhileOnScreen(on = false, everyMs = 3_000) { steps++ } } }
        compose.mainClock.advanceTimeBy(30_000)
        assertEquals(0, steps)
    }
}
