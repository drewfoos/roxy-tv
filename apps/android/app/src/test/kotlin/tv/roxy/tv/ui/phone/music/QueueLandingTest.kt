package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.ui.phone.PhoneTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
/**
 * Found on the phone (a screen recording, 2026-12-16): a song carried up to the head of a long queue and let go there
 * vanished from its row when the new order came, and a moment later flew up into it from where it had been, far down:
 * the list's own sliding of rows, which remembered its place from before the carry. Looked at frame by frame, as drawn.
 */
class QueueLandingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aSongLetGoAtTheHeadStaysDrawnInItsRowEveryFrame() {
        val many = (1..40).map { MusicTrack(id = "s$it", title = "Song s$it", artist = "Kite", durationMs = 180_000) }
        val live = mutableStateOf(PlayQueue.start(many, 20))
        val hands = PlayerHands(move = { a, b -> live.value = live.value.move(a, b) })
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalSheet provides SheetHost()) { PhoneTheme { QueuePage(live.value, NowPlaying(many[20], playing = true, index = live.value.index, count = 40), hands, onClose = {}) } } }
        compose.mainClock.advanceTimeBy(200)
        val row = with(compose.density) { QueueRowHeight.toPx() }
        val handle = compose.onNode(hasContentDescription("Move Song s21"), useUnmergedTree = true)
        handle.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(100)
        repeat(20) { handle.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, -6f * row / 20)) }; compose.mainClock.advanceTimeBy(100) }
        compose.mainClock.advanceTimeBy(12_000)
        val top = compose.onNode(hasText("Song s21"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val y = (top + row / 2).toInt()
        val drawn = ArrayList<String>()
        fun look(tag: String) {
            val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
            val c = bmp.getPixel(60, y)
            val bright = (android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c)) / 3
            val at = compose.onAllNodes(hasText("Song s21"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.top }
            if (at != listOf(top) || bright < 40) drawn += "$tag: at $at, brightness $bright"
        }
        look("held")
        handle.performTouchInput { up() }
        repeat(30) { i -> compose.mainClock.advanceTimeByFrame(); look("frame $i") }
        org.junit.Assert.assertEquals("the new order came", "s21", live.value.entries[0].track.id)
        org.junit.Assert.assertEquals("its row filled, in its place, at every frame", emptyList<String>(), drawn)
    }
}
