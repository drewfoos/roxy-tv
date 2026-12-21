package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.Side
import tv.roxy.tv.ui.theme.RoxyColors
import kotlin.math.abs

/**
 * The music's bar lies on the page of the side it is on: the strip around its panel is that
 * page's colour, so the panel floats over the page on the shows' side as on the music's. It
 * was the music's page colour on both, and over the shows' black page that stood as a grey
 * band above the bottom bar (Drew 2026-12-21: "it isnt transparent like it is on music").
 * Drawn for real, as the shell draws it, and read back pixel by pixel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicBarGroundTest {
    @get:Rule val compose = createComposeRule()

    /** A warm cover's colour (the one BottomBarHighlightTest uses). */
    private val warm = Color(0xFF9A4A32)
    private val song = NowPlaying(track = MusicTrack(id = "t1", title = "Take Over", artist = "League of Legends"), playing = false, index = 0, count = 1)

    private fun near(a: Int, b: Int) = listOf(16, 8, 0).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) <= 3 }
    private fun hex(c: Int) = Integer.toHexString(c)

    /** The colour of the page above the bar and of the strip beside its panel, drawn as the shell draws it on [side] over a page of [page]. */
    private fun drawnOn(side: Side, page: (MusicLook) -> Color): Pair<Int, Int> {
        compose.mainClock.autoAdvance = false // the bar asks where the song is for as long as it is shown
        compose.setContent {
            PhoneTheme {
                MusicColors(warm) {
                    val look = LocalMusicLook.current
                    Column(Modifier.fillMaxWidth().background(page(look)).testTag("shell")) {
                        Spacer(Modifier.height(40.dp))
                        MusicBar(song, PlayerHands(), ground = musicBarGround(side, look), onOpen = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        val pixels = compose.onNodeWithTag("shell").captureToImage().toPixelMap()
        val panel = compose.onNodeWithTag("music-bar").getBoundsInRoot()
        val d = compose.density.density
        val above = pixels[(200 * d).toInt(), (20 * d).toInt()].toArgb()
        // In the strip to the left of the panel (6 dp wide), half way down it.
        val beside = pixels[(2 * d).toInt(), ((panel.top.value + panel.bottom.value) / 2f * d).toInt()].toArgb()
        return above to beside
    }

    @Test fun onTheShowsSideTheBarLiesOnTheirBlackPage() {
        val (page, strip) = drawnOn(Side.Video) { RoxyColors.background }
        assertTrue("the shows' page is their own black: ${hex(page)}", near(page, RoxyColors.background.toArgb()))
        assertTrue("the strip beside the panel is the page's colour, not a band of its own: ${hex(strip)} vs the page ${hex(page)}", near(strip, page))
    }

    @Test fun onTheMusicsSideItLiesOnTheMusicsPageAsBefore() {
        val (page, strip) = drawnOn(Side.Music) { it.page }
        assertTrue("the strip beside the panel is the music's page: ${hex(strip)} vs ${hex(page)}", near(strip, page))
    }

    @Test fun eachSideItsOwnPage() {
        val look = MusicLook(warm)
        assertEquals(RoxyColors.background, musicBarGround(Side.Video, look))
        assertEquals(look.page, musicBarGround(Side.Music, look))
        assertTrue("and under a cover the two are not the same colour", look.page != RoxyColors.background)
    }
}
