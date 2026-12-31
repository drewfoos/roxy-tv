package tv.roxy.tv.ui.tv

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp

/** The names under the TV's posters at every text size a TV can be set to: whole lines, two where a name takes two. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvCaptionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun lines(text: String): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        // (With no picture the name stands in the picture's place too: the caption is the lower one.)
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().maxBy { it.positionInRoot.y }.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.single()
    }

    @Test fun aNameKeepsItsTwoLines() {
        val scale = androidx.compose.runtime.mutableStateOf(1f)
        val long = "The Fragrant Flower Blooms With Dignity"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, scale.value)) {
                Row {
                    UrlPosterCard(title = long, url = null, width = TvDims.PosterCardWidth, captionHeight = TvDims.PosterCaption, onClick = {})
                    UrlPosterCard(title = "$long, 2", url = null, width = TvDims.BrowseCardWidth, captionHeight = TvDims.BrowseCaption, onClick = {})
                    PosterCard(tv.roxy.tv.api.Item(id = "x", type = "movie", title = "$long, 3"), RoxyApp.get(compose.activity).api, width = TvDims.PosterCardWidth, captionHeight = TvDims.PosterCaption, onClick = {})
                }
            }
        }
        for (s in listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f)) {
            scale.value = s
            compose.waitForIdle()
            for (name in listOf(long, "$long, 2", "$long, 3")) {
                val l = lines(name)
                assertEquals("$name at $s", 2, l.lineCount)
                assertTrue("$name at $s: cut off", !l.didOverflowHeight || l.isLineEllipsized(1))
            }
        }
    }
}
