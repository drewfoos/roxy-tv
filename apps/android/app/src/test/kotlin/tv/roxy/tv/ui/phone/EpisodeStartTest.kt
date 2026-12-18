package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The phone's episode page is dropped from the composition when another page is pushed
 * (a cast member, the Next Episode row) and rebuilt from its saved state on the way back.
 * It used to start again from its route: the route's episode (episode 1 after autoplay had
 * moved to episode 5) and its explicit start (Play from start, a handover's position),
 * restarting it and overwriting its saved place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EpisodeStartTest {
    @get:Rule val compose = createComposeRule()

    private fun page(fromStart: Boolean, startMs: Long?): Pair<StateRestorationTester, () -> EpisodeStart> {
        val tester = StateRestorationTester(compose)
        var holder: EpisodeStart? = null
        tester.setContent { holder = rememberEpisodeStart("e1", fromStart, startMs) }
        return tester to { holder!! }
    }

    @Test fun firstStartUsesTheRouteArguments() {
        val (_, start) = page(fromStart = true, startMs = null)
        assertEquals(EpisodeStart.Args("e1", fromStart = true, startMs = null), start().args())
    }

    @Test fun backOnThePageAfterAutoplayResumesTheEpisodeOnScreen() {
        val (tester, start) = page(fromStart = true, startMs = null)
        compose.runOnIdle { start().started(); start().moved("e5") }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(EpisodeStart.Args("e5", fromStart = false, startMs = null), start().args()) }
    }

    // Seen on the emulator: paused at 3:05, the app sent to the background and its process
    // ended (kill -9), opened again from Recents: the rebuilt page played by itself.
    @Test fun aPageLeftPausedComesBackPaused() {
        val (tester, start) = page(fromStart = false, startMs = null)
        compose.runOnIdle { start().started(); start().playing(true); start().playing(false) }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(EpisodeStart.Args("e1", fromStart = false, startMs = null, paused = true), start().args()) }
    }

    @Test fun aPageLeftPlayingComesBackPlaying() {
        val (tester, start) = page(fromStart = false, startMs = null)
        compose.runOnIdle { start().started(); start().playing(false); start().playing(true) }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(EpisodeStart.Args("e1", fromStart = false, startMs = null, paused = false), start().args()) }
    }

    @Test fun theRoutesOwnStartPlays() {
        val (_, start) = page(fromStart = true, startMs = null)
        compose.runOnIdle { start().playing(false) }
        assertEquals("only a start that was used had a player to pause", EpisodeStart.Args("e1", fromStart = true, startMs = null, paused = false), start().args())
    }

    // The parts that need a real player, read in their source (mpv cannot run here).
    @Test fun thePausedStartReachesThePlayer() {
        fun read(path: String) = java.io.File("src/main/kotlin/tv/roxy/tv/$path").readText()
        val page = read("ui/phone/PhoneEpisode.kt")
        assertTrue("the session is told", "Params.from(req, app.prefs.settings.value).copy(startPaused = args.paused)" in page)
        assertTrue("the player's pauses are kept", "host.onPlaying = { start.playing(it) }" in page)
        // The state is saved right after the stop, before mpv's own pause is heard back.
        assertTrue("a stop is written down as paused at once", page.lines().any { "Lifecycle.Event.ON_STOP" in it && "start.playing(false)" in it && it.indexOf("start.playing(false)") < it.indexOf("setPaused(true)") })
        assertTrue("the session holds its first file", "if (params.startPaused) player.startPaused()" in read("player/PlayerSession.kt"))
        val mpv = read("player/MpvPlayer.kt")
        val load = mpv.substring(mpv.indexOf("private fun loadPending()"))
        assertTrue("the load opens it paused, once", load.indexOf("mpv.setPropertyBoolean(\"pause\", holdStart)") in 0 until load.indexOf("fun togglePause()"))
    }

    @Test fun backOnThePageDoesNotRepeatAnExplicitStart() {
        val (tester, start) = page(fromStart = false, startMs = 600_000)
        compose.runOnIdle { start().started() }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(EpisodeStart.Args("e1", fromStart = false, startMs = null), start().args()) }
    }
}
