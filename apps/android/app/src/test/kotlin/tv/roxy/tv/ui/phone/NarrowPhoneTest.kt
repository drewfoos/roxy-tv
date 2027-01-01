package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.music.BlockCard
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.NowPlayingPage
import tv.roxy.tv.ui.phone.music.PlayerHands

/** What was cut, or broke in two, on a phone with its screen zoomed all the way in (320 dp), and is as it was on any other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h693dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrowPhoneTest {
    @get:Rule val compose = createComposeRule()

    private fun SemanticsNodeInteraction.laidOut(): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        return out.first()
    }

    private fun whole(words: String): TextLayoutResult = compose.onNodeWithText(words, useUnmergedTree = true).laidOut().also {
        assertFalse("\"$words\" is cut", it.isLineEllipsized(0))
        assertEquals("\"$words\" is on one line", 1, it.lineCount)
    }

    @Test fun aButtonsWordsAreSmallerBeforeTheyAreCut() {
        val (button, plain) = besidePlain(184)
        assertTrue("$button dp of $plain", button < plain)
    }

    @Test fun andAsLargeAsEverWithRoom() {
        val (button, plain) = besidePlain(260)
        assertEquals(plain, button, 0.5f)
    }

    /** How wide the words of a button [width] dp wide are, and the same words by themselves as large as a button has them. */
    private fun besidePlain(width: Int): Pair<Float, Float> {
        compose.setContent { PhoneTheme { Column { PlayButton("Continue Volume 12", Modifier.width(width.dp)) {}; Text("Continue Volume 12", Modifier.testTag("plain"), fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) } } }
        val plain = hasTestTag("plain")
        val button = compose.onNode(hasText("Continue Volume 12") and !plain, useUnmergedTree = true).laidOut()
        assertFalse("cut at $width dp", button.isLineEllipsized(0))
        return button.getLineRight(0) to compose.onNode(plain).laidOut().getLineRight(0)
    }

    @Test fun aListsCardSaysItsNameAndItsCount() {
        largeText { MusicColors { BlockCard("Most played", null, Icons.AutoMirrored.Outlined.TrendingUp, Color.Green, Modifier.width(139.dp), count = 756) {} } }
        whole("Most played"); whole("756")
    }

    @Test fun aButtonsWordsAreWholeWithLargeTextToo() {
        largeText { PlayButton("Continue Volume 12", Modifier.width(184.dp)) {} }
        whole("Continue Volume 12")
    }

    private fun largeText(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) { PhoneTheme { content() } }
    }

    @Test fun theSongsLengthIsOnOneLine() {
        compose.mainClock.autoAdvance = false
        val song = MusicTrack(id = "a", title = "Low Tide", artist = "Mara Voss", durationMs = 3_753_000)
        compose.setContent { PhoneTheme { MusicColors { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 3), PlayerHands(duration = { 3_753_000L })) {} } } }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, compose.onNode(hasTestTag("now-playing-length"), useUnmergedTree = true).laidOut().lineCount)
    }

    /** "1" stood at the end of a line and "Season" under it. */
    @Test fun theFactsUnderATitleAreOnOneLine() {
        largeText { Box(Modifier.width(288.dp)) { FactsLine(listOf("2021", "12 Seasons"), age = "TV-14", audio = "Dub | Sub") } }
        whole("Dub | Sub  ·  2021  ·  12 Seasons")
    }

    /** With large text too: three tabs are wider than the screen, and the last stood in a column of its letters. */
    @Test fun aTabsNameIsOnOneLineAndCanBeReached() {
        var open by mutableStateOf(0)
        largeText { SectionTabs(listOf("Watchlist", "History", "Downloads"), open) { open = it } }
        for (tab in listOf("Watchlist", "History", "Downloads")) whole(tab)
        compose.onNodeWithText("Downloads").performScrollTo().performClick()
        assertEquals(2, open)
    }
}
