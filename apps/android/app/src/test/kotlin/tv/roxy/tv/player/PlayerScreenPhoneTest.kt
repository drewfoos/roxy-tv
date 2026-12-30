package tv.roxy.tv.player

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.data.PlayerSettings

/** The phone's real player under a finger, in the moments between two states (see [PlayerScreen]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w915dp-h412dp-land-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerScreenPhoneTest {
    private val shows = PlayerScreen.Shows()
    private var screen: PlayerScreen? = null
    private fun screen(settings: PlayerSettings = PlayerSettings()) = PlayerScreen(shows, settings).also { screen = it }
    @After fun tearDown() { screen?.close() }

    // Taps on the panel's dark went to the video under it: a double tap flashed "10 s" over a
    // video that was not there and asked for the conversion again behind the panel.
    @Test fun aRefusedVideoIsNotSoughtByADoubleTap() {
        val s = screen(PlayerSettings(qualityWifi = "480", qualityMobile = "480")).phone(playing = false)
        s.lib.refuseLoads = 10_000
        s.lib.refusal = "http: HTTP error 503 Service Unavailable"
        s.surfaceMade()
        assertTrue("refused", s.until(180_000) { s.shows("player-refused") })
        s.pass(500)
        val loads = s.lib.loads
        s.doubleTap(s.at(0.1f, 0.5f))
        assertEquals("no flash of a seek", 0, s.session.doubleTapFlash)
        s.pass(3_000)
        assertEquals("nothing asked for behind the panel", loads, s.lib.loads)
        s.tap("player-refused-action")
        s.pass(2_000)
        assertTrue("Try again asks", s.lib.loads > loads)
    }

    // The test the audit's brief names: a finger on the seek bar while the quality changes.
    @Test fun aDragWhileTheQualityChanges() {
        val s = screen().phone()
        s.lib.say("time-pos", 300.0); s.pass(600)
        s.session.showControls(); s.pass(200)
        val bar = checkNotNull(s.node("seek-bar")).boundsInRoot
        val y = bar.center.y
        s.finger(MotionEvent.ACTION_DOWN, Offset(bar.width * 0.25f, y))
        for (x in listOf(0.3f, 0.4f, 0.5f)) { s.finger(MotionEvent.ACTION_MOVE, Offset(bar.width * x, y)); s.pass(50) }
        assertTrue(s.shows("seek-preview"))
        // (The app steps down by itself on a slow line: the finger is still on the bar.)
        s.session.actions.setQuality("480"); s.pass(1_500)
        s.finger(MotionEvent.ACTION_MOVE, Offset(bar.width * 0.6f, y)); s.finger(MotionEvent.ACTION_UP, Offset(bar.width * 0.6f, y))
        s.pass(3_000)
        assertFalse("the preview is gone", s.shows("seek-preview"))
        assertEquals("and the video went on by as much as the finger slid", 300.0 + 0.35 * PlayerScreen.EPISODE_SEC, s.session.position.positionSec, 40.0)
        s.pass(6_000)
        assertFalse("the controls go", s.session.controlsVisible)
    }

    // The next episode's card was laid over the settings: a press on Autoplay was "Play".
    @Test fun theCardWaitsForTheSettingsToClose() {
        val s = screen(PlayerSettings(nextCard = true)).phone(start = 1340)
        s.session.openSheet(Sheet.Settings)
        s.until(20_000) { s.session.nextCard != null }
        s.pass(500)
        assertTrue("the settings are up", s.shows("Playback speed"))
        assertFalse("nothing over them", s.shows("next-card"))
        s.session.openSheet(Sheet.None); s.pass(300)
        assertTrue("the card is there again", s.shows("next-card"))
    }

    // The card came over the controls' buttons. They make way for it, as on the TV, and a tap has both: the card over the bar.
    @Test fun theControlsMakeWayForTheCard() {
        val s = screen(PlayerSettings(nextCard = true)).phone(start = 1340)
        assertTrue(s.until(20_000) { (s.session.nextCard != null).also { if (!it) s.session.showControls() } })
        s.pass(400)
        assertFalse("the controls went", s.session.controlsVisible)
        val alone = checkNotNull(s.node("next-card")).boundsInRoot
        s.tap(s.at(0.1f, 0.5f)); s.pass(400)
        assertTrue("a tap has them back", s.session.controlsVisible)
        val over = checkNotNull(s.node("next-card")).boundsInRoot
        assertTrue("the card went up for them: $alone, $over", over.bottom < alone.bottom)
        assertTrue("clear of the bar", over.bottom <= checkNotNull(s.node("seek-bar")).boundsInRoot.top)
    }

    // Not from under a finger: the bar gone, its slide went nowhere.
    @Test fun aFingerOnTheBarKeepsItWhenTheCardComes() {
        val s = screen(PlayerSettings(nextCard = true)).phone(start = 1340)
        s.session.showControls(); s.pass(200)
        val bar = checkNotNull(s.node("seek-bar")).boundsInRoot
        s.finger(MotionEvent.ACTION_DOWN, Offset(bar.width * 0.8f, bar.center.y))
        for (x in listOf(0.7f, 0.6f)) { s.finger(MotionEvent.ACTION_MOVE, Offset(bar.width * x, bar.center.y)); s.pass(50) }
        assertTrue(s.shows("seek-preview"))
        assertTrue(s.until(20_000) { s.session.nextCard != null })
        s.pass(300)
        assertTrue("the bar is under the finger still", s.session.controlsVisible && s.shows("seek-preview"))
        assertTrue(s.session.sliding.value)
        s.finger(MotionEvent.ACTION_UP, Offset(bar.width * 0.6f, bar.center.y)); s.pass(500)
        assertFalse(s.session.sliding.value)
        assertTrue("it went back by as much as the finger did", s.session.position.positionSec < 1200.0)
    }

    // The bar went while a finger slid on it: Skip and the card, which make way for the slide, would have stayed away.
    @Test fun aSlideEndsWithItsBar() {
        val s = screen().phone(start = 300)
        s.session.showControls(); s.pass(200)
        val bar = checkNotNull(s.node("seek-bar")).boundsInRoot
        s.finger(MotionEvent.ACTION_DOWN, Offset(bar.width * 0.3f, bar.center.y))
        for (x in listOf(0.4f, 0.5f)) { s.finger(MotionEvent.ACTION_MOVE, Offset(bar.width * x, bar.center.y)); s.pass(50) }
        assertTrue(s.session.sliding.value)
        s.session.hideControls(); s.pass(300)
        assertFalse(s.shows("seek-bar"))
        assertFalse(s.session.sliding.value)
        s.finger(MotionEvent.ACTION_UP, Offset(bar.width * 0.5f, bar.center.y))
    }
}
