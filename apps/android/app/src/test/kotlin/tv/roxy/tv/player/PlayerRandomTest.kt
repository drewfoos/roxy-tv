package tv.roxy.tv.player

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.data.PlayerSettings
import timber.log.Timber
import kotlin.random.Random

/**
 * The real player under a viewer who presses anything at any moment, on a line that does
 * anything: random steps (a key, a finger, a list, another quality, the stream lost, refused
 * or slow, the next episode), and after each what must always hold of the screen:
 *  - the TV's remote is on something while the controls, a list or the panel is up;
 *  - while the remote looks for a place on the bar the video stands, and the bar is there;
 *  - no preview stands on the bar without a finger or a scrub, and the controls go by
 *    themselves once the video plays and nobody touches it;
 *  - Skip and the next episode's card, the spinner and Pause, the refusal's panel and the
 *    controls are never there together;
 *  - Back always closes something that was seen, or leaves;
 *  - and once the line is well again the video plays, with no spinner and no line of trouble left.
 *
 * A run is made again from its seed, which a failure names with its steps:
 * `ROXY_PLAYER_SEED=<seed>[,<seed>…] ./gradlew :app:testDebugUnitTest --tests '*PlayerRandomTest*' --rerun`;
 * `ROXY_PLAYER_ROUNDS=<n>` makes n runs of each (a few without it).
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerRandomTest {
    private var screen: PlayerScreen? = null
    @After fun tearDown() { screen?.close() }

    private val rounds = System.getenv("ROXY_PLAYER_ROUNDS")?.toIntOrNull() ?: 3
    private val steps = System.getenv("ROXY_PLAYER_STEPS")?.toIntOrNull() ?: 40
    private val seeds: List<Int> = System.getenv("ROXY_PLAYER_SEED")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.ifEmpty { null } ?: (1..rounds).toList()

    /** One run: its steps so far, and what is held to be true after each. */
    private inner class Run(val seed: Int, val tv: Boolean) {
        val random = Random(seed * 2 + (if (tv) 1 else 0))
        val done = mutableListOf<String>()
        val settings = PlayerSettings(nextCard = random.nextBoolean(), autoSkip = random.nextInt(4) == 0, qualityWifi = if (random.nextInt(3) == 0) "480" else "original").let { it.copy(qualityMobile = it.qualityWifi) }
        val shows = PlayerScreen.Shows(chapters = random.nextBoolean())
        val s = PlayerScreen(shows, settings).also { screen = it; it.beside = random.nextBoolean() }
        var fingerAt: Offset? = null
        /** What the player said of itself, each line with the step it came in. */
        val log = mutableListOf<String>()
        private val listens = object : Timber.Tree() { override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { synchronized(log) { log += "${done.size}: $message" } } }.also { Timber.plant(it) }

        fun fail(what: String): Nothing = throw AssertionError("$what\n${if (tv) "TV" else "phone"}, seed $seed, $settings\n${done.joinToString("\n")}\nnow: phase=${s.session.let { "${it.controlsVisible} sheet=${it.sheet} refused=${it.refused?.code} osd=${it.osd} ui=${it.ui} at=${it.position}" }}\nshown: ${s.texts()}\nlog:\n${log.takeLast(60).joinToString("\n")}")
        fun must(ok: Boolean, what: () -> String) { if (!ok) fail(what()) }

        fun step(name: String, act: () -> Unit) { done += "${done.size + 1}. $name"; act(); holds() }

        fun holds() {
            if (s.gone || s.session.destroyed) return
            if (s.shows("player-refused")) must(!s.shows("seek-bar")) { "the panel and the controls together" }
            // (One fades out while the other comes.)
            if (s.shows("tv-skip") && s.shows("next-card")) { s.pass(300); must(!(s.shows("tv-skip") && s.shows("next-card"))) { "Skip and the card together" } }
            if (tv && s.shows("next-card") && s.session.sheet == Sheet.None && !s.session.scrubbing) must(!s.shows("seek-bar")) { "the card on the bar" }
            if (tv && s.session.sheet == Sheet.None && !s.shows("seek-bar") && (s.shows("tv-skip") || s.shows("next-card"))) {
                // It stands there by itself: the remote is on it (or it is on its way out).
                if (s.focus() == null) s.pass(350)
                if (!s.shows("seek-bar") && (s.shows("tv-skip") || s.shows("next-card"))) must(s.focus() != null) { "Skip or the card, and the remote is nowhere" }
            }
            must(!(s.shows("buffering") && (s.shows("Pause") || s.shows("Play")))) { "the spinner and Pause together" }
            if (fingerAt == null && s.session.position.scrubSec == null) { s.pass(LOOK_MS); if (s.session.position.scrubSec == null) must(!s.shows("seek-preview")) { "a preview left behind" } }
            if (s.session.scrubbing) must(s.shows("seek-bar") && s.lib.getPropertyBoolean("pause") == true) { "a place is looked for, and the video plays or the bar is away" }
            if (tv && (s.shows("seek-bar") || s.shows("player-refused") || s.session.sheet != Sheet.None)) {
                s.pass(150)
                // (A panel that came in the very last look has not asked for it yet.)
                if (s.focus() == null) s.pass(150)
                if (s.shows("seek-bar") || s.shows("player-refused")) must(s.focus() != null) { "nothing has the remote" }
            }
        }

        fun bar() = s.node("seek-bar")?.boundsInRoot

        fun back() {
            fun seen() = listOf(s.gone, s.session.sheet, s.shows("seek-bar"), s.shows("player-refused"), s.session.scrubbing, s.shows("tv-skip"), s.shows("next-card"))
            val before = seen()
            val stays = s.session.sheet != Sheet.None || s.session.scrubbing || s.shows("seek-bar") || s.shows("next-card") || (s.shows("tv-skip") && s.focus() != null)
            s.key(KeyEvent.KEYCODE_BACK); s.pass(350)
            must(!stays || !s.gone) { "Back left the player with something to put away: $before" }
            must(seen() != before) { "Back did nothing: $before" }
        }

        fun line() {
            when (random.nextInt(11)) {
                0 -> step("the stream drops") { s.streamDrops() }
                1 -> step("the next opens are refused: every conversion place taken") { s.lib.refusal = "http: HTTP error 503 Service Unavailable"; shows.head = 200 to null; s.lib.refuseLoads = random.nextInt(1, 12) }
                2 -> step("the next opens are refused: the file cannot be read") { s.lib.refusal = "http: HTTP error 403 Forbidden"; shows.head = 403 to "file_unreadable"; s.lib.refuseLoads = random.nextInt(1, 4) }
                3 -> step("the line is slow") { s.pictureAfterMs = 6_000 }
                4 -> step("the line is quick") { s.pictureAfterMs = 150 }
                5 -> step("the stream runs dry") { s.lib.say("paused-for-cache", true); s.playsOn = false }
                6 -> step("the stream is back") { s.lib.say("paused-for-cache", false); s.playsOn = true }
                7 -> step("the file is refused no more") { s.lib.refuseLoads = 0; shows.head = 200 to null }
                8, 9 -> step("another quality beside this one is quick, slow, or cannot be opened") { s.besideAfterMs = listOf(300L, 5_000L, -1L).random(random) }
                else -> step("paused or played from another device") { s.session.remotePause(random.nextBoolean()) }
            }
        }

        /** Not the viewer's nor the line's: the video comes to one of its places. */
        fun place() {
            val to = listOf(85.0, 100.0, 175.0, 700.0, 1345.0, 1425.0, 1437.0).random(random)
            step("the video comes to $to") { if (!s.session.ui.buffering && s.lib.getPropertyDouble("time-pos") != null) s.lib.say("time-pos", to); s.pass(600) }
        }

        fun timeGoesBy() { val ms = listOf(50L, 300L, 900L, 3_000L, 8_000L).random(random); step("$ms ms go by") { s.pass(ms) } }

        val keys = mapOf(
            "OK" to KeyEvent.KEYCODE_DPAD_CENTER, "Left" to KeyEvent.KEYCODE_DPAD_LEFT, "Right" to KeyEvent.KEYCODE_DPAD_RIGHT, "Up" to KeyEvent.KEYCODE_DPAD_UP, "Down" to KeyEvent.KEYCODE_DPAD_DOWN,
            "Play/Pause" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Rewind" to KeyEvent.KEYCODE_MEDIA_REWIND, "Forward" to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, "CC" to KeyEvent.KEYCODE_CAPTIONS,
            "Audio" to KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, "Next" to KeyEvent.KEYCODE_MEDIA_NEXT, "Previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Channel up" to KeyEvent.KEYCODE_CHANNEL_UP,
        )

        fun tvStep() {
            when (random.nextInt(10)) {
                in 0..5 -> keys.entries.random(random).let { (n, k) -> step("$n (the remote on ${s.focus()})") { s.key(k, held = if (random.nextInt(8) == 0) 5 else 0) } }
                6 -> if (!onlyLeavesNow()) step("Back") { back() }
                7 -> line()
                8 -> place()
                else -> timeGoesBy()
            }
        }

        /** Back would leave the player now: the run goes on without it. */
        fun onlyLeavesNow() = s.session.refused != null || (s.session.sheet == Sheet.None && !s.shows("seek-bar") && !s.shows("tv-skip") && !s.shows("next-card"))

        fun phoneStep() {
            when (random.nextInt(13)) {
                0 -> step("a tap") { s.tap(s.at(random.nextFloat(), 0.2f + random.nextFloat() * 0.6f)) }
                1 -> step("a double tap") { s.doubleTap(s.at(if (random.nextBoolean()) 0.1f else 0.9f, 0.5f)) }
                2, 3 -> bar()?.let { b -> if (fingerAt == null) step("a finger on the bar") {
                    val x = b.left + b.width * random.nextFloat(); val y = b.center.y
                    s.finger(MotionEvent.ACTION_DOWN, Offset(x, y)); val to = Offset((x + b.width * 0.1f).coerceAtMost(b.right - 1), y)
                    s.finger(MotionEvent.ACTION_MOVE, to); fingerAt = to
                } }
                4, 5 -> fingerAt?.let { f -> step("the finger lets go") { s.finger(MotionEvent.ACTION_UP, f); fingerAt = null; s.pass(100) } }
                6 -> if (s.shows("Settings") && fingerAt == null) step("Settings") { s.tap("Settings") }
                7 -> if (s.session.sheet != Sheet.None && fingerAt == null) {
                    val row = listOf("Audio", "Subtitles", "Quality", "Playback speed", "Off", "480p", "1080p light", "1080p", "Normal", "1.5×", "Back").filter { s.shows(it) }.randomOrNull(random)
                    if (row != null) step("the row \"$row\"") { s.tap(row) }
                }
                8 -> if (s.shows("Next episode") && fingerAt == null && random.nextInt(3) == 0) step("Next episode") { s.tap("Next episode") }
                9 -> step(if (s.inPip) "back from the small window" else "into the small window") { s.inPip = !s.inPip; if (s.inPip) { s.session.hideControls(); fingerAt?.let { f -> s.finger(MotionEvent.ACTION_CANCEL, f) }; fingerAt = null } else s.session.showControls(); s.session.refreshUi() }
                10 -> line()
                11 -> place()
                else -> timeGoesBy()
            }
        }

        /** The line is well and nobody touches anything: the video plays, and nothing of the trouble is left. */
        fun ends() {
            fingerAt?.let { f -> s.finger(MotionEvent.ACTION_UP, f); fingerAt = null }
            s.inPip = false; s.playsOn = true; s.pictureAfterMs = 150; s.besideAfterMs = 800
            s.lib.refuseLoads = 0; shows.head = 200 to null; s.lib.say("paused-for-cache", false)
            done += "the line is well again"
            s.session.openSheet(Sheet.None)
            s.pass(3_000)
            if (s.session.refused != null) { done += "try again"; s.session.refusalAction() }
            var tries = 0
            while (!s.gone && s.session.ui.paused && tries++ < 3) { done += "play"; s.session.playPause(true); s.pass(1_000) }
            s.until(90_000) { s.gone || (!s.session.ui.buffering && !s.session.ui.paused && s.session.osd == null && !s.shows("buffering")) }
            if (s.gone) return
            // (Near its end the next one opens: from there on it is a matter of time.)
            must(!s.session.ui.buffering && !s.shows("buffering")) { "a spinner that does not end" }
            must(s.session.osd == null) { "a line that does not go: ${s.session.osd}" }
            must(!s.session.ui.paused) { "it does not play" }
            if (s.session.position.positionSec > 1300) { s.session.actions.seekTo(600.0) }
            s.pass(9_000)
            if (s.gone) return
            must(!s.shows("seek-bar")) { "the controls do not go" }
            must(s.session.doubleTapFlash == 0) { "a flash that does not go" }
        }

        fun go() {
            if (tv) s.tv(start = listOf(0, 600).random(random)) else s.phone(start = listOf(0, 600).random(random))
            var n = 0
            while (n++ < steps && !s.gone) if (tv) tvStep() else phoneStep()
            val early = s.gone
            if (!early) ends()
            println("${if (tv) "TV" else "phone"} seed $seed: ${done.size} steps${if (early) ", left" else ""}, ${s.lib.loads} files opened, at ${s.session.itemId}")
            s.close(); screen = null; Timber.uproot(listens)
        }
    }

    @Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
    @Test fun theTv() { for (seed in seeds) Run(seed, tv = true).go() }

    @Config(sdk = [35], qualifiers = "w915dp-h412dp-land-xxhdpi")
    @Test fun thePhone() { for (seed in seeds) Run(seed, tv = false).go() }
}
