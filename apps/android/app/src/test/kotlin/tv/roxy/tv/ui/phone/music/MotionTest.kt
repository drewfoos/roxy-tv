package tv.roxy.tv.ui.phone.music

import android.content.Intent
import android.os.PowerManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * What the music's pages move, and when (six-area audit L1, L8): the themes drew every
 * frame of the screen's, under the open player too and under Battery Saver, and what a
 * page looks at again and again went on with the app in the background.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h900dp-port-xxhdpi")
class MotionTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun theThemeBehindThePagesIsNotDrawnUnderTheOpenPlayer() {
        val covered = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            PhoneTheme { CompositionLocalProvider(LocalTheme provides ThemeChoice(behind = "particles", covered = covered.value)) { MusicPage { } } }
        }
        compose.onAllNodes(hasTestTag("theme-behind-particles")).assertCountEquals(1)
        covered.value = true
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("theme-behind-particles")).assertCountEquals(0)
    }

    /** A theme behind a page for [ms] of the frame clock: how often its field was stepped. */
    private fun stepsOver(fields: ThemeFields, ms: Long): Int {
        val before = fields.steps
        var gone = 0L
        while (gone < ms) {
            compose.mainClock.advanceTimeBy(16)
            gone += 16
        }
        return fields.steps - before
    }

    private fun theme(fields: ThemeFields) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme { CompositionLocalProvider(LocalThemeFields provides fields) { MusicColors { ThemeLayer("particles", over = false) } } }
        }
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun aThemeIsSteppedAtMostThirtyTimesASecond() {
        val fields = ThemeFields()
        theme(fields)
        val steps = stepsOver(fields, 2_000)
        assertTrue("$steps steps in two seconds: about thirty a second, not sixty", steps in 40..64)
    }

    @Test fun aFasterScreenStepsTheThemeNoOftener() {
        assertTrue(frameDue(0, 1))
        assertTrue("30 a second at 60 Hz", frameDue(1_000_000_000, 1_033_333_333))
        assertTrue("at 120 Hz the frame a little early is passed over", !frameDue(1_000_000_000, 1_025_000_000))
        assertTrue("and the next taken", frameDue(1_000_000_000, 1_033_333_333))
        assertTrue("at 90 Hz", !frameDue(1_000_000_000, 1_022_222_222) && frameDue(1_000_000_000, 1_033_333_333))
    }

    @Test fun batterySaverStopsTheThemeAsItIsTurnedOn() {
        val fields = ThemeFields()
        theme(fields)
        assertTrue(stepsOver(fields, 500) > 0)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        context.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        // (A state the receiver wrote, as one a test writes, is seen by a held clock only once it is applied.)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        assertEquals("nothing moves under Battery Saver", 0, stepsOver(fields, 1_000))
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(false)
        context.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("and moves again when it is off", stepsOver(fields, 500) > 0)
    }

    // (From Android 13 the change is told as it is made, ValueAnimator's listener, which the tests' Android does not
    // call; on any Android it is read again when the app comes back to the front, which is what this sees.)
    @Test fun animationsTurnedOffWhileAwayStopTheThemeWhenTheAppIsBack() {
        val fields = ThemeFields()
        val owner = Owner()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                PhoneTheme { CompositionLocalProvider(LocalThemeFields provides fields) { MusicColors { ThemeLayer("particles", over = false) } } }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        assertTrue(stepsOver(fields, 500) > 0)
        val resolver = context.contentResolver
        try {
            owner.registry.currentState = Lifecycle.State.STARTED // Settings opened over the app
            android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            owner.registry.currentState = Lifecycle.State.RESUMED
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(100)
            assertEquals("nothing moves with the phone's animations off", 0, stepsOver(fields, 1_000))
        } finally {
            android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    /** A page's own lifecycle, moved by the test (the app in front, or behind the launcher). */
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun whereTheSongIsIsNotLookedAtWithTheAppInTheBackground() {
        val owner = Owner()
        var asked = 0
        val hands = PlayerHands(position = { asked++; 1_000L }, duration = { 200_000L })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                PhoneTheme { MusicColors { MusicBar(NowPlaying(track = MusicTrack(id = "t1", title = "Song"), playing = true, index = 0, count = 1), hands) {} } }
            }
        }
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue("looked at once a second on screen ($asked)", asked >= 4)
        owner.registry.currentState = Lifecycle.State.CREATED // the app went behind the launcher
        compose.mainClock.advanceTimeBy(100)
        val then = asked
        compose.mainClock.advanceTimeBy(10_000)
        assertEquals("not looked at while the app is away", then, asked)
        owner.registry.currentState = Lifecycle.State.RESUMED
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue("and again when it is back", asked > then)
    }
}
