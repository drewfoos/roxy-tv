package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicTrack

/**
 * A card is as tall whatever its name is written in. Japanese and other scripts are drawn in
 * the system's fonts, whose letters stand taller than the side's own: a card with such a
 * name was taller, and a sideways row grew as it came into view.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w384dp-h2600dp-xxhdpi")
class CardHeightTest {
    @get:Rule val compose = createComposeRule()
    @Before fun ownFace() { musicFontInTests = true }
    @After fun theOther() { musicFontInTests = false }

    private val names = listOf("Kite", "インフェルノ", "青のすみか", "Zenzenzense 前前前世", "เพลง", "أغنية", "사랑")

    @Test fun aCardIsAsTallWhateverItsNameIsWrittenIn() {
        val kinds = listOf("song", "square", "round", "mix")
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme { MusicColors {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    names.forEachIndexed { i, n ->
                        Box(Modifier.testTag("song$i")) { SongCard(MusicTrack(id = "s$i", title = n, artist = n, artistId = "a", durationMs = 1)) {} }
                    }
                    names.forEachIndexed { i, n -> SquareTile(n, n, 60.dp, modifier = Modifier.testTag("square$i")) { Box(Modifier.size(it)) } }
                    names.forEachIndexed { i, n -> SquareTile(n, n, 60.dp, modifier = Modifier.testTag("round$i"), round = true) { Box(Modifier.size(it)) } }
                    names.forEachIndexed { i, n -> Box(Modifier.testTag("mix$i")) { MixCard(n, n, null) {} } }
                }
            } }
        }
        compose.waitForIdle()
        val tall = kinds.associateWith { k -> names.indices.map { compose.onNode(hasTestTag(k + it), useUnmergedTree = true).fetchSemanticsNode().size.height } }
        for ((k, hs) in tall) assertEquals("$k: $hs", 1, hs.distinct().size)
    }
}
