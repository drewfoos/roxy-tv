package tv.roxy.tv.player

import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.data.PlayerSettings

/** The TV's real player and its remote, in the moments between two states (see [PlayerScreen]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerScreenTvTest {
    private val shows = PlayerScreen.Shows()
    private var screen: PlayerScreen? = null
    private fun screen(settings: PlayerSettings = PlayerSettings()) = PlayerScreen(shows, settings).also { screen = it }
    @After fun tearDown() { screen?.close() }

    @Test fun thePageIsReadAndPressed() {
        val s = screen().tv()
        s.pass(5_000)
        assertFalse("the controls go by themselves", s.shows("seek-bar"))
        s.key(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("${s.texts()}", s.shows("Go to Details") && s.shows("seek-bar"))
        assertEquals("seek-bar", s.focus())
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK on the bar pauses", s.session.ui.paused)
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        s.pass(5_000)
        assertFalse(s.shows("seek-bar"))
    }

    private fun refused(s: PlayerScreen, words: String = "http: HTTP error 503 Service Unavailable"): PlayerScreen {
        s.tv(playing = false)
        s.lib.refuseLoads = 10_000
        s.lib.refusal = words
        s.surfaceMade()
        assertTrue("refused", s.until(180_000) { s.shows("player-refused") })
        s.pass(500)
        return s
    }

    // The panel takes the controls' place, but the player still counted them as up: the
    // first Back closed controls nobody saw, and the panel stood there as before.
    @Test fun backLeavesARefusedVideoAtTheFirstPress() {
        shows.head = 403 to "file_unreadable"
        val s = refused(screen(), "http: HTTP error 403 Forbidden")
        assertTrue("Try again has the remote: ${s.focus()}", "TRY AGAIN" in s.focus().orEmpty())
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue("the first Back leaves", s.gone)
    }

    // CC over the panel opened a list nobody saw: Back then had two of them to close.
    @Test fun aListKeyOverARefusedVideoOpensNothing() {
        shows.head = 403 to "file_unreadable"
        val s = refused(screen(), "http: HTTP error 403 Forbidden")
        s.key(KeyEvent.KEYCODE_CAPTIONS)
        assertEquals(Sheet.None, s.session.sheet)
        assertTrue("Try again keeps the remote: ${s.focus()}", "TRY AGAIN" in s.focus().orEmpty())
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue(s.gone)
    }

    // A conversion refused for want of a place: rewind over the panel asked for it again by
    // itself, unseen, and "Try again" did nothing from then on.
    @Test fun tryAgainStillWorksAfterTheRewindKey() {
        val s = refused(screen(PlayerSettings(qualityWifi = "480", qualityMobile = "480")))
        val loads = s.lib.loads
        s.key(KeyEvent.KEYCODE_MEDIA_REWIND)
        s.pass(3_000)
        assertTrue("the panel stands", s.shows("player-refused"))
        assertEquals("and nothing was asked for behind it", loads, s.lib.loads)
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        s.pass(2_000)
        assertTrue("Try again asked for the video", s.lib.loads > loads)
    }

    // The credits begin: the next episode's card and Skip outro came up together, one on
    // the other, and Skip took the remote with it when it went.
    @Test fun theNextCardHasTheCornerAndTheRemote() {
        val s = screen(PlayerSettings(nextCard = true)).tv(start = 1340)
        s.pass(5_000)
        var both = 0
        s.pass(8_000) { if (s.shows("next-card") && s.shows("tv-skip")) both++ }
        assertTrue("the card is up at ${s.session.position} of ${s.session.ui.durationSec}: ${s.texts()}", s.shows("next-card"))
        assertEquals("never Skip and the card in one place", 0, both)
        assertTrue("the card has the remote: ${s.focus()}", "Play now" in s.focus().orEmpty())
        s.key(KeyEvent.KEYCODE_DPAD_CENTER)
        s.until(5_000) { s.session.itemId == "e2" }
        assertEquals("e2", s.session.itemId)
    }

    @Test fun nothingIsRefusedOfAVideoThatPlays() {
        val s = screen().tv()
        assertNull(s.session.refused)
        s.key(KeyEvent.KEYCODE_CAPTIONS)
        assertEquals(Sheet.Subtitles, s.session.sheet)
        s.key(KeyEvent.KEYCODE_BACK); s.key(KeyEvent.KEYCODE_BACK); s.key(KeyEvent.KEYCODE_BACK)
        assertFalse("the list, the settings, the controls", s.gone)
        s.key(KeyEvent.KEYCODE_BACK)
        assertTrue("then the player", s.gone)
    }
}
