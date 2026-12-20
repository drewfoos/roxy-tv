package tv.roxy.tv.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a tick of the playhead composes again (measured on the TV, 0.8.20, controls up: each
 * half-second tick composed the whole layer again, 5-16 ms of the main thread on its 32-bit
 * cores, and drew all of it). The playhead is read only where it shows: a tick within the
 * same second composes nothing (the bar is drawn again, not composed), a new second only
 * the times. Counted on the TV's layout and on the phone's, as the X3 tests count the main
 * thread's calls into mpv.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ControlsTickTest {
    @get:Rule val compose = createComposeRule()

    private val actions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) {}
        override fun selectAudio(id: Int) {}
        override fun setSpeed(speed: Double) {}
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() {}
        override fun back() {}
    }

    /**
     * Counts the scopes a tick makes compose again: those it invalidates through a state, or
     * through a derived state whose value is not the one the scope read (Compose skips a
     * scope whose derived states still hold what it read). Counted from what Compose says it
     * invalidated: with an observer on, Compose runs every invalidated scope, so the scopes
     * entered would count the skipped ones too.
     */
    private class Counter : CompositionObserver {
        var armed = false
        var scopes = 0
        private var busy = false
        private val pending = ArrayList<Pair<RecomposeScope, State<*>>>()
        private val read = HashMap<Pair<RecomposeScope, State<*>>, Any?>()
        override fun onBeginComposition(composition: ObservableComposition) {}
        override fun onScopeEnter(scope: RecomposeScope) {}
        override fun onReadInScope(scope: RecomposeScope, value: Any) { if (!busy) derived(value)?.let { pending += scope to it } }
        override fun onScopeExit(scope: RecomposeScope) {}
        // What each scope read, once the composition is over (reading a derived state inside it reads again).
        override fun onEndComposition(composition: ObservableComposition) {
            busy = true
            try { for (p in pending) read[p] = p.second.value } finally { busy = false; pending.clear() }
        }
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) {
            if (!armed) return
            val d = derived(value)
            if (d != null && (scope to d) in read && read[scope to d] == d.value) return
            scopes++
        }
        override fun onScopeDisposed(scope: RecomposeScope) {}
    }

    private fun ticks(state: PlayerUiState) {
        var at by mutableStateOf(PlayerPosition(95.5, 120.0))
        val counter = Counter()
        compose.setContent {
            // Observed from the first composition on, so that what each scope read is known.
            val composition = currentComposer.composition
            androidx.compose.runtime.remember(composition) { composition.setObserver(counter) }
            Box(Modifier.fillMaxSize()) {
                PlayerControls(state = state, position = { at }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = actions)
            }
        }
        compose.waitForIdle()
        counter.armed = true

        // Ticks within one second of the time played (1:35) and of the time left (22:05).
        for (t in listOf(95.6, 95.7, 95.8)) { at = PlayerPosition(t, 125.0); compose.waitForIdle() }
        assertEquals("ticks within one second compose nothing", 0, counter.scopes)

        at = PlayerPosition(96.6, 126.0); compose.waitForIdle()
        assertTrue("a new second composes only the times (${counter.scopes} scopes)", counter.scopes in 1..TIMES_SCOPES)
        compose.onNodeWithText("1:36").assertIsDisplayed()
    }

    @Test fun onTheTv() = ticks(PlayerUiState(title = "T", subtitle = "S  S01E14", durationSec = 1421.0, fullscreen = null, hasNext = true))

    @Test fun onThePhonesPage() = ticks(PlayerUiState(title = "T", subtitle = "S  S01E14", durationSec = 1421.0, fullscreen = true, hasNext = true))

    @Test fun inThePhonesSmallPlayer() = ticks(PlayerUiState(title = "T", subtitle = "S  S01E14", durationSec = 1421.0, fullscreen = false, hasNext = true))

    private companion object {
        /** The times: one on the phone, two on the TV (played and left). */
        const val TIMES_SCOPES = 2

        /** A derived state (Compose keeps its type to itself). */
        fun derived(value: Any?): State<*>? = (value as? State<*>)?.takeIf { it.javaClass.name.endsWith(".DerivedSnapshotState") }
    }
}
