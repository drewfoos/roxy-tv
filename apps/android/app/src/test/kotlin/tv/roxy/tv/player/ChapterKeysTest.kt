package tv.roxy.tv.player

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Chapter
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import java.time.Duration

/**
 * The remote's chapter keys (channel up and down, page up and down), over the real player
 * activity and the tests' stand-in for libmpv: a scrub from chapter to chapter, with one
 * seek when OK (here Play) says so. A download's chapters come from its snapshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ChapterKeysTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private var controller: ActivityController<PlayerActivity>? = null

    private fun index(value: DownloadIndex) {
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.downloads) as MutableStateFlow<DownloadIndex>).value = value
    }

    @Before fun signedOut() { kotlinx.coroutines.runBlocking { app.prefs.clearSession() } }
    @After fun tearDown() { runCatching { controller?.pause()?.stop()?.destroy() }; index(DownloadIndex()) }

    private fun idle(ms: Long) {
        var left = ms
        while (left > 0) {
            MPVLib.newest().takeIf { it.initialised && !it.destroyed }?.settle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(1); left -= 50
        }
    }

    private fun playing(chapters: List<Chapter>): PlayerActivity {
        val item = Item(id = "item-1", type = "episode", title = "E", mediaSources = listOf(Item.Source(id = "src-1", isPrimary = true, durationMs = 1_400_000, chapters = chapters)))
        index(DownloadIndex(entries = mapOf("item-1" to DownloadEntry(itemId = "item-1", sourceId = "src-1", titleId = "show", state = DownloadState.Done, item = item))))
        val intent: Intent = PlayerActivity.intent(app, "/nowhere/e1.mkv", "E", "item-1", "src-1", 0, PlayerSettings(), local = true, episode = true)
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup().also { controller = it }
        val s = session(c.get())
        s.player.surfaceCreated(FakeHolder())
        idle(1_000)
        MPVLib.newest().say("duration", 1400.0)
        MPVLib.newest().say("time-pos", 30.0)
        idle(1_000)
        return c.get()
    }

    private fun session(a: PlayerActivity) = PlayerActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(a) as PlayerSession
    private fun press(a: PlayerActivity, key: Int) = a.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key))
    private fun seeks() = MPVLib.newest().calls.filter { it.kind == "command" && it.name == "seek" }.map { (it.value as List<*>)[1].toString() }

    private val four = listOf(Chapter(0, "Prologue"), Chapter(90_000, "OP"), Chapter(180_000, "Part A"), Chapter(700_000, "Part B"))

    @Test fun theyStepFromChapterToChapterAndSeekOnce() {
        val a = playing(four)
        val before = seeks().size
        assertTrue(press(a, KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals("the preview is at the next chapter", 90.0, session(a).position.scrubSec!!, 0.0)
        assertTrue(press(a, KeyEvent.KEYCODE_PAGE_UP))
        assertEquals("a second press goes on from there", 180.0, session(a).position.scrubSec!!, 0.0)
        assertTrue(press(a, KeyEvent.KEYCODE_CHANNEL_UP))
        assertTrue(press(a, KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertEquals("and back", 180.0, session(a).position.scrubSec!!, 0.0)
        idle(1_000)
        assertEquals("nothing sought before the viewer says so", before, seeks().size)
        assertTrue(press(a, KeyEvent.KEYCODE_MEDIA_PLAY))
        idle(100)
        assertEquals("one seek", listOf("180.000"), seeks().drop(before))
    }

    @Test fun nextInTheLastChapterStaysThereAndTheKeyIsStillThePlayers() {
        val a = playing(four)
        MPVLib.newest().say("time-pos", 900.0)
        idle(1_000)
        val before = seeks().size
        assertTrue(press(a, KeyEvent.KEYCODE_CHANNEL_UP))
        idle(1_000)
        assertEquals(before, seeks().size)
    }

    @Test fun withoutChaptersTheKeysAreNotThePlayers() {
        val a = playing(emptyList())
        assertFalse(session(a).scrubChapter(1))
        assertFalse(press(a, KeyEvent.KEYCODE_CHANNEL_UP))
    }

    @Test fun withAListOpenTheyDoNothingBehindIt() {
        val a = playing(four)
        session(a).openSheet(Sheet.Audio)
        assertFalse(session(a).scrubChapter(1))
        assertEquals(null, session(a).position.scrubSec)
    }
}
