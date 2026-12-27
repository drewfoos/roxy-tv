package tv.roxy.tv.player

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import dev.jdtech.mpv.MPVLib
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

/**
 * The phone's player as a layer over the app, and a viewer who opens, docks, closes and
 * opens another in any order while the server takes its time: one player at a time, none
 * once it is closed, nothing of the open player over the small picture and the other way
 * round. Rounds, steps and seeds as [PlayerRandomTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class PlayerPageRandomTest {
    private val rounds = System.getenv("ROXY_PLAYER_ROUNDS")?.toInt() ?: 3
    private val steps = System.getenv("ROXY_PLAYER_STEPS")?.toInt() ?: 40
    private val seeds = System.getenv("ROXY_PLAYER_SEED")?.split(",")?.map { it.trim().toInt() } ?: (1..rounds).toList()
    private var screen: PlayerScreen? = null
    @After fun tearDown() { screen?.close() }

    @Test fun thePage() { for (seed in seeds) Run(seed).go() }

    private inner class Run(val seed: Int) {
        val random = Random(seed)
        val shows = PlayerScreen.Shows()
        val s = PlayerScreen(shows).also { screen = it; it.beside = true }
        val done = mutableListOf("0. episode 1 is pressed")
        val before = MPVLib.made.size
        fun players() = MPVLib.made.drop(before).count { !it.destroyed }

        fun fail(what: String): Nothing = throw AssertionError("$what\nseed $seed\n${done.joinToString("\n")}\nnow: open=${s.dock.request} mini=${s.dock.mini} player=${s.app.remote.activePlayer?.let { "${it.itemId} destroyed=${it.destroyed} controls=${it.controlsVisible} osd=${it.osd} ui=${it.ui.copy(qualityOptions = emptyList(), segments = emptyList())}" }}\nshown: ${s.said()}")
        fun must(ok: Boolean, what: String) { if (!ok) fail(what) }

        fun step(name: String, act: () -> Unit) { done += "${done.size}. $name"; act(); s.follow(); holds() }

        fun holds() {
            s.pass(1_000) // (the way to the dock and back)
            s.follow()
            val most = if (s.dock.request == null) 0 else 1
            s.until(5_000) { players() <= most } // (mpv ends on a thread of its own, by the wall's clock)
            must(players() <= most, "${players()} players where there is one at most, and none once it is closed")
            val active = s.app.remote.activePlayer
            if (s.dock.request == null) {
                must(active == null, "closed, and it is still the one \"Play on\" speaks to")
                must(!s.shows("dock-video"), "closed, and still drawn")
                return
            }
            must(active == null || !active.destroyed, "the player on the page has ended")
            if (s.dock.mini) {
                must(!s.shows("seek-bar") && !s.shows("player-refused") && !s.shows("next-card"), "the open player's parts over the small picture")
                must(s.shows("dock-close"), "a small picture without its X")
            } else must(!s.shows("dock-card"), "the small picture's parts over the open player")
            must(!(s.shows("buffering") && (s.shows("Pause") || s.shows("Play")) && !s.dock.mini), "the spinner and Pause together")
        }

        fun swipeDown() {
            val from = s.middle("dock-video")
            s.finger(MotionEvent.ACTION_DOWN, from)
            val far = random.nextInt(4, 16)
            for (i in 1..far) { s.finger(MotionEvent.ACTION_MOVE, from + Offset(0f, i * 80f)); s.pass(LOOK_MS) }
            s.finger(MotionEvent.ACTION_UP, from + Offset(0f, far * 80f))
        }

        fun one() {
            s.follow()
            val open = s.dock.request != null
            when (random.nextInt(12)) {
                0, 1 -> { val n = random.nextInt(1, 5); step("episode $n is pressed") { s.dock.open("e$n", "Episode $n") } }
                2 -> if (shows.facts == null) step("the server takes its time") { shows.facts = CountDownLatch(1) }
                3, 4 -> shows.facts?.let { f -> step("the server has answered") { shows.facts = null; f.countDown() } }
                5 -> if (open && !s.dock.mini) step("Back") { s.key(KeyEvent.KEYCODE_BACK) }
                6 -> if (open && !s.dock.mini) step("a swipe down") { swipeDown() }
                7 -> if (open && s.dock.mini) step("a press on the small picture") { s.tap("dock-card") }
                8 -> if (open && s.dock.mini) step("its X") { s.tap("dock-close") }
                9 -> if (open && s.dock.mini && s.shows("dock-play")) step("its Pause or Play") { s.tap("dock-play") }
                10 -> if (s.app.remote.activePlayer != null) when (random.nextInt(8)) {
                    0 -> step("the stream drops") { s.streamDrops() }
                    1 -> step("the line is slow") { s.pictureAfterMs = 5_000 }
                    2 -> step("the line is quick") { s.pictureAfterMs = 150 }
                    3 -> step("the next opens are refused") { s.lib.refusal = "http: HTTP error 403 Forbidden"; shows.head = 403 to "file_unreadable"; s.lib.refuseLoads = 2 }
                    4, 5 -> { val q = listOf("480", "720", "original").random(random); step("quality $q") { s.app.remote.activePlayer?.actions?.setQuality(q) } }
                    else -> step("a tap on the picture") { if (!s.dock.mini) s.tap("dock-video") }
                }
                else -> { val ms = listOf(100L, 1_000L, 5_000L).random(random); step("$ms ms go by") { s.pass(ms) } }
            }
        }

        fun go() {
            s.page(1)
            repeat(steps) { one() }
            shows.facts?.countDown(); shows.facts = null; s.pictureAfterMs = 150; shows.head = 200 to null
            done += "all is well again, and episode 5 (not pressed so far) is"
            s.dock.open("e5", "Episode 5")
            s.until(20_000) { s.follow(); s.app.remote.activePlayer?.let { it.itemId == "e5" && it.position.positionSec > 0 && !it.ui.buffering } == true }
            s.pass(1_500)
            must(s.app.remote.activePlayer?.itemId == "e5", "the last one pressed is not the one that plays")
            must(s.session.position.positionSec > 0 && !s.shows("buffering") && s.session.refused == null, "it does not play")
            println("page seed $seed: ${done.size} steps, ${MPVLib.made.size - before} players")
            s.close(); screen = null
        }
    }
}
