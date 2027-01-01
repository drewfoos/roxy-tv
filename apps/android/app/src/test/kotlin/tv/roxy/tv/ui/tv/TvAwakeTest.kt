package tv.roxy.tv.ui.tv

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying

/** Music on the TV: its screensaver came over it after a quarter of an hour, and then the TV turned itself off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvAwakeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun theTvStaysOnWhileMusicPlaysAndRestsWhenItDoesNot() {
        val song = MusicTrack(id = "t1", title = "A song")
        var now by mutableStateOf(NowPlaying())
        var there by mutableStateOf(true)
        lateinit var view: View
        compose.setContent { view = LocalView.current; if (there) TvAwakeForMusic(now) }
        fun on(): Boolean { compose.waitForIdle(); return view.keepScreenOn }
        assertEquals("nothing plays", false, on())
        now = NowPlaying(song, playing = true)
        assertEquals("a song plays", true, on())
        now = NowPlaying(song, loading = true)
        assertEquals("the next one is fetched", true, on())
        now = NowPlaying(song)
        assertEquals("paused, or at its end", false, on())
        now = NowPlaying(song, playing = true); on()
        there = false
        assertEquals("the pages are gone", false, on())
    }

    @Test fun theTvsPagesAskForIt() {
        val main = File("src/main/kotlin/tv/roxy/tv/MainActivity.kt").readText()
        val pages = main.substringAfter("val page = RailPage.entries.firstOrNull { routeName == it.routeName }")
        assertTrue("with what plays, whatever page is open", pages.contains("TvAwakeForMusic(nowPlaying)"))
    }
}
