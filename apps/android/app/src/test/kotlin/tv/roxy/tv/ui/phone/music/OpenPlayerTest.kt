package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.Repeat
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The open player holds still and is of one piece (the owner, 2026-12-27: "the seek expanding
 * is honestly annoying", and of the buttons at its foot, "different colors when not
 * selected"): the song's line is there with the player and does not grow, and the buttons
 * that are off are of one tone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class OpenPlayerTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() {
        scope.cancel()
        ShapesRead.forget()
    }

    private fun song(id: String, lyrics: String? = "lrc") = MusicTrack(id = id, title = "Song $id", artist = "Kite", durationMs = 180_000, size = 10, lyrics = lyrics)
    private val levels = List(400) { 40 + (it * 37) % 200 }

    private fun picture(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap()

    @Test fun theLineStandsAsItIsFromTheMomentItsShapeIsThere() {
        compose.mainClock.autoAdvance = false
        var bars by mutableStateOf(waveBars(emptyList()))
        compose.setContent { PhoneTheme { MusicColors { WaveSeek(bars, 0.3f, true, {}, {}, Modifier.width(320.dp).height(64.dp).testTag("line")) } } }
        compose.mainClock.advanceTimeBy(1_000)
        val flat = picture("line")
        bars = waveBars(levels)
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(32)
        val first = picture("line")
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("the shape is drawn", !first.sameAs(flat))
        assertTrue("and does not grow into its place", first.sameAs(picture("line")))
    }

    @Test fun thePlayersFirstPictureHasTheSongsShape() {
        compose.mainClock.autoAdvance = false
        ShapesRead.keep(song("a"), levels)
        val asked = ArrayList<String>()
        compose.setContent { PhoneTheme { MusicColors { NowPlayingPage(NowPlaying(song("a"), playing = false, index = 0, count = 1), PlayerHands(), wave = { asked += it; levels }, onClose = {}) } } }
        val first = picture("now-playing-seek")
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("the same line from the first picture on", first.sameAs(picture("now-playing-seek")))
        assertEquals("nothing was asked for", emptyList<String>(), asked)
    }

    @Test fun theShapesOfTheSongThatPlaysAndOfTheNextAreReadBeforeTheyAreLookedAt() {
        val three = listOf(song("a"), song("b"), song("c"))
        val queue = MutableStateFlow(PlayQueue.start(three, 0))
        val now = MutableStateFlow(NowPlaying(three[0], playing = true, index = 0, count = 3))
        val asked = ArrayList<String>()
        var away = false
        val job = scope.launch { readShapesAhead(now, queue) { asked += it; if (away) throw java.io.IOException("no answer"); levels } }
        assertEquals(listOf("a", "b"), asked)
        now.value = now.value.copy(playing = false)
        assertEquals("a pause asks for nothing", listOf("a", "b"), asked)
        away = true
        queue.value = PlayQueue.start(three, 1)
        now.value = NowPlaying(three[1], playing = true, index = 1, count = 3)
        assertEquals("the one after it only; the song that plays is known", listOf("a", "b", "c"), asked.distinct())
        assertEquals(levels, ShapesRead.of(three[1]))
        assertEquals("not read is not kept as a song with no shape", null, ShapesRead.of(three[2]))
        away = false
        now.value = NowPlaying(three[2], playing = true, index = 2, count = 3)
        assertEquals("asked for again when it plays", levels, ShapesRead.of(three[2]))
        assertEquals("another file is another shape", null, ShapesRead.of(three[0].copy(size = 11)))
        job.cancel()
    }

    /** The tone a button's picture is drawn in: the colour farthest from what lies behind it (its corner). */
    private fun toneOf(tag: String): Int {
        val b = picture(tag)
        fun light(p: Int) = android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)
        var best = b.getPixel(0, 0)
        // The picture itself, not the dot of one that is on.
        for (y in 0 until b.height * 3 / 4) for (x in 0 until b.width) b.getPixel(x, y).let { if (light(it) > light(best)) best = it }
        return best
    }

    private fun near(a: Int, b: Int) = listOf(android.graphics.Color.red(a) - android.graphics.Color.red(b), android.graphics.Color.green(a) - android.graphics.Color.green(b), android.graphics.Color.blue(a) - android.graphics.Color.blue(b)).all { kotlin.math.abs(it) <= 6 }

    @Test fun theButtonsAtTheFootAreOfOneToneUntilTheyAreOn() {
        val foot = listOf("now-playing-shuffle", "now-playing-lyrics", "now-playing-queue", "now-playing-repeat")
        var now by mutableStateOf(NowPlaying(song("a", lyrics = null), playing = false, index = 0, count = 2))
        compose.setContent { PhoneTheme { MusicColors(seed = Color(0xFFC04030)) { NowPlayingPage(now, PlayerHands(), queue = PlayQueue.start(listOf(song("a"), song("b")), 0), lyrics = { tv.roxy.tv.api.Lyrics() }, onClose = {}) } } }
        compose.waitForIdle()
        val off = foot.associateWith(::toneOf)
        for ((tag, tone) in off) assertTrue("$tag is of another tone than the queue's button: %06x and %06x".format(tone and 0xFFFFFF, off.getValue("now-playing-queue") and 0xFFFFFF), near(tone, off.getValue("now-playing-queue")))
        fun on() = foot.filter { compose.onAllNodes(hasTestTag("$it-on"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<String>(), on())
        // On: in the song's colour, and with a dot, for a cover whose colour is hardly one.
        now = now.copy(shuffled = true, repeat = Repeat.All)
        compose.waitForIdle()
        assertEquals(listOf("now-playing-shuffle", "now-playing-repeat"), on())
        assertTrue("what is on is told from what is off", !near(toneOf("now-playing-shuffle"), off.getValue("now-playing-queue")))
    }
}
