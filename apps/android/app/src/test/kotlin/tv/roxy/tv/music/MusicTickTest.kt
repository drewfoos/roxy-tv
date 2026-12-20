package tv.roxy.tv.music

import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.remember
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.MusicBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.NowPlayingPage
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.tv.TvMusicHands
import tv.roxy.tv.ui.tv.TvNowPlaying

/**
 * What a look at where the song is composes again, on the phone's player page and its bar and
 * on the TV's page of what plays (the same pattern the video's controls had: the place read
 * by the whole page, so the page composed again at every look, four times a second on the
 * phone's page). Counted as the scopes a look makes Compose run, beside what it shows.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class MusicTickTest {
    @get:Rule val compose = createComposeRule()

    private val song = MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss, Kite", album = "Tidelands", art = "0a1b", durationMs = 200_000)
    private var at = 50_000L
    private val hands = PlayerHands(position = { at }, duration = { 200_000 })

    /**
     * Counts the scopes a look at the song's place makes Compose run: a scope the place's state
     * invalidated, and every scope run inside it. (What else moves on the page, an animation,
     * is not counted.)
     */
    private class Counter : CompositionObserver {
        var armed = false
        var scopes = 0
        private val marked = HashSet<RecomposeScope>()
        private var inside = 0
        override fun onBeginComposition(composition: ObservableComposition) {}
        override fun onScopeEnter(scope: RecomposeScope) {
            if (inside > 0 || scope in marked) { inside++; if (armed) scopes++ }
        }
        override fun onReadInScope(scope: RecomposeScope, value: Any) {}
        override fun onScopeExit(scope: RecomposeScope) { if (inside > 0) inside-- }
        override fun onEndComposition(composition: ObservableComposition) { marked.clear() }
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) {
            // The place is kept in a long state (rememberPosition, the TV page's own).
            if (value is androidx.compose.runtime.MutableLongState) marked += scope
        }
        override fun onScopeDisposed(scope: RecomposeScope) {}
    }

    /** The scopes composed again per look at the song's place, [looks] looks [everyMs] apart, with [content] on screen. */
    private fun perLook(looks: Int, everyMs: Long, content: @androidx.compose.runtime.Composable () -> Unit): Double {
        val counter = Counter()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val composition = currentComposer.composition
            remember(composition) { composition.setObserver(counter) }
            content()
        }
        compose.mainClock.advanceTimeBy(10_000) // what the page animates as it opens is over
        counter.armed = true
        repeat(looks) { at += everyMs; compose.mainClock.advanceTimeBy(everyMs) }
        return counter.scopes.toDouble() / looks
    }

    @Test fun thePhonesPageComposesOnlyWhatShowsThePlace() {
        val n = perLook(8, 250) { PhoneTheme { MusicColors { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), hands, onClose = {}) } } }
        assertTrue("a look composes the line and the time, not the page ($n scopes a look)", n <= PAGE_MOST)
        assertTrue("and the time follows the song", compose.onAllNodes(hasText("0:52"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun thePhonesBarComposesOnlyItsLine() {
        val n = perLook(4, 1_000) { PhoneTheme { MusicColors { MusicBar(NowPlaying(song, playing = true, index = 0, count = 3), hands, onOpen = {}) } } }
        assertTrue("a look composes the bar's line, not the bar ($n scopes a look)", n <= BAR_MOST)
    }

    @Test fun theTvsPageComposesOnlyWhatShowsThePlace() {
        val tvHands = TvMusicHands(hands, menus = null, sheet = SheetHost(), hearts = null)
        val n = perLook(8, 500) { TvNowPlaying(NowPlaying(song, playing = true, index = 0, count = 1), PlayQueue(entries = listOf(QueueEntry(1, song)), index = 0), note = null, hands = tvHands, lyrics = { tv.roxy.tv.api.Lyrics() }) }
        assertTrue("a look composes the time and the line, not the page ($n scopes a look)", n <= TV_MOST)
        assertTrue("and the time follows the song", compose.onAllNodes(hasTestTag("now-position") and hasText("0:54"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    private companion object {
        // Measured: the phone's page 20.25 scopes a look before, 6.5 since; its bar 8, then 3; the TV's page 22.5, then 6.
        const val PAGE_MOST = 10.0
        const val BAR_MOST = 4.0
        const val TV_MOST = 10.0
    }
}
