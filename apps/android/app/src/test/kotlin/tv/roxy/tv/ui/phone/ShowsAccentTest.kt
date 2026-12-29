package tv.roxy.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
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
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.phone.music.LocalMusicSeed
import tv.roxy.tv.ui.phone.music.MusicLook
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.theme.ShowsAccent
import tv.roxy.tv.ui.theme.ShowsColors
import tv.roxy.tv.ui.theme.ShowsGround

/**
 * The shows side's controls follow the music's colour while its small player is on the
 * screen (Drew 2026-12-21: "I'd make the video controls follow the music player's active
 * color theme whenever the mini-player is visible"), and wear Roxy's blue otherwise. Words
 * on them stay readable whatever the cover, as MusicLookTest holds the music side's.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class ShowsAccentTest {
    @get:Rule val compose = createComposeRule()

    /** MusicLookTest's covers: full colours, pale and dark ones, and those with no colour at all. */
    private val seeds = mapOf(
        "Roxy's blue" to RoxyColors.accent,
        "red" to Color(0xFFFF0000), "yellow" to Color(0xFFFFFF00), "green" to Color(0xFF00FF00), "cyan" to Color(0xFF00FFFF), "blue" to Color(0xFF0000FF), "magenta" to Color(0xFFFF00FF),
        "white" to Color.White, "black" to Color.Black, "grey" to Color(0xFF808080),
        "a dark brown" to Color(0xFF3A2416), "a pale pink" to Color(0xFFF6D5DE), "a deep navy" to Color(0xFF060B2A),
    )

    /** The shows' own surfaces words in the accent lie on: the page, a card, a raised card, the bars. */
    private val surfaces = mapOf("the page" to RoxyColors.background, "a card" to RoxyColors.surface, "a raised card" to RoxyColors.surfaceHigh, "the bar" to NavBarGrey)

    /** The tracks the accent fills (a progress ring's, the room bar's, a switch that is off): a drawing on them needs 3. */
    private val tracks = mapOf("a chip's grey" to ChipGrey, "a grey button" to ButtonGrey)

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun theControlsAreReadableWhateverTheCover() {
        for ((name, seed) in seeds) for (own in listOf(0f, 0.5f)) {
            // A cover's colour, and half way into it (the fade when the bar comes or goes).
            val a = showsAccentOf(MusicLook(seed, own = if (seed == RoxyColors.accent) 1f else own))
            for ((what, surface) in surfaces) {
                assertTrue("$name ($own): a link or a mark on $what (${contrast(a.accent, surface)})", contrast(a.accent, surface) >= 4.5f)
                // A breath of the accent behind a chip's words (white, as the chips write them).
                val chip = a.accent.copy(alpha = 0.18f).compositeOver(surface)
                assertTrue("$name ($own): a chip's words on $what", contrast(Color.White.copy(alpha = 0.92f).compositeOver(chip), chip) >= 4.5f)
            }
            for ((what, track) in tracks) assertTrue("$name ($own): the accent on $what (${contrast(a.accent, track)})", contrast(a.accent, track) >= 3f)
            assertTrue("$name ($own): words on a button filled with it (${contrast(a.onAccent, a.accent)})", contrast(a.onAccent, a.accent) >= 4.5f)
            if (seed != RoxyColors.accent) assertTrue("$name ($own): a switch's knob on its track (${contrast(a.mark, a.accent)})", contrast(a.mark, a.accent) >= 3f)
        }
    }

    @Test fun withoutTheMusicsBarTheyAreTheShowsOwn() {
        assertEquals("nothing playing: Roxy's blue, its dark words and white knobs, as before", ShowsAccent.Own, showsAccentOf(MusicLook.Resting))
        assertEquals(RoxyColors.accent, ShowsAccent.Own.accent)
        val warm = MusicLook(Color(0xFF9A4A32))
        val a = showsAccentOf(warm)
        assertEquals("a song's: the music's own accent, the same the music's bars wear", warm.accent, a.accent)
        assertEquals(warm.onAccent, a.onAccent)
        assertTrue("and not the blue", a.accent != RoxyColors.accent)
    }

    /** Account and what opens from it lie on the song's colour on the music's side: their words stay readable on it, whatever the cover. */
    @Test fun theWordsOfTheSharedPagesAreReadableWhateverTheCover() {
        for ((name, seed) in seeds) for (own in listOf(0f, 0.5f, 1f)) {
            val g = showsGroundOf(MusicLook(seed, own))
            for ((what, under) in mapOf("the page" to g.page, "a card" to g.card, "a raised card" to g.cardHigh)) {
                for ((words, colour) in mapOf("a name" to RoxyColors.onBackground, "a second line" to RoxyColors.muted, "Log out" to RoxyColors.error))
                    assertTrue("$name ($own): $words on $what (${contrast(colour, under)})", contrast(colour, under) >= 4.5f)
            }
            assertTrue("$name ($own): a card can be told from the page", g.card != g.page && g.cardHigh != g.card)
        }
        assertEquals("nothing playing: the shows' own", ShowsGround.Own, showsGroundOf(MusicLook.Resting))
    }

    /** What a page both sides have lies on, opened on [side] while [seed] is what the music's side wears. */
    private fun shared(side: () -> Side, seed: () -> Color) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme {
                CompositionLocalProvider(LocalMusicSeed provides seed()) {
                    SharedPage(side()) {
                        Column {
                            Box(Modifier.width(60.dp).height(60.dp).testTag("page"))
                            Box(Modifier.width(60.dp).height(60.dp).background(ShowsColors.card).testTag("card"))
                            Box(Modifier.width(60.dp).height(60.dp).background(ShowsColors.cardHigh).testTag("raised"))
                            Box(Modifier.width(120.dp).testTag("progress")) { ProgressBar(1f) }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }
    private fun change(what: () -> Unit) { what(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeBy(1_000) }
    private fun worn(want: ShowsGround, accent: Color, why: String) {
        for ((tag, colour) in mapOf("page" to want.page, "card" to want.card, "raised" to want.cardHigh, "progress" to accent))
            assertTrue("$why: the $tag is ${middle(tag)}, want $colour", near(colour, middle(tag)))
    }

    @Test fun aSharedPageFollowsTheSongOnTheMusicsSideAndStaysBlackOnTheShows() {
        val warm = MusicLook(Color(0xFF9A4A32))
        val green = MusicLook(Color(0xFF2E8B57))
        var side by mutableStateOf(Side.Music)
        var seed by mutableStateOf(warm.seed)
        shared({ side }, { seed })
        worn(showsGroundOf(warm), warm.accent, "a song plays")
        change { seed = green.seed }
        worn(showsGroundOf(green), green.accent, "the next song")
        change { seed = RoxyColors.accent }
        worn(ShowsGround.Own, RoxyColors.accent, "the music ended")
        change { seed = warm.seed; side = Side.Video }
        assertTrue("on the shows' side the page is black, whatever plays (${middle("page")})", near(RoxyColors.background, middle("page")))
        assertTrue("and its cards are the shows'", near(RoxyColors.surface, middle("card")))
    }

    /** A page that opens from Account names no ground of its own: it would stand black on the music's side. */
    @Test fun noSharedPageNamesTheShowsBlack() {
        val root = java.io.File("src/main/kotlin/tv/roxy/tv/ui/phone")
        val pages = Regex("SharedPage\\(shown\\) \\{\\s*(?:val r = .*\\s*)?(\\w+)\\(").findAll(root.resolve("PhoneRoot.kt").readText()).map { it.groupValues[1] }.toList()
        assertTrue("the pages were found: $pages", pages.size >= 18 && "PhoneAccount" in pages)
        val files = root.listFiles { f -> f.extension == "kt" }!!.map { it to it.readText() }
        for (page in pages) {
            val (file, text) = files.single { (_, t) -> "fun $page(" in t }
            if (file.name == "PhoneUi.kt") continue
            val own = Regex("\\bRoxyColors\\.(background|surface|surfaceHigh)\\b").findAll(text).map { it.value }.toList()
            assertEquals("${file.name} takes its ground from ShowsColors", emptyList<String>(), own)
        }
    }

    /** The colour drawn in the middle of the node tagged [tag]. */
    private fun middle(tag: String): Color {
        val bmp = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        return Color(bmp.getPixel(bmp.width / 2, bmp.height / 2))
    }

    private fun near(want: Color, got: Color) = listOf(want.red - got.red, want.green - got.green, want.blue - got.blue).all { kotlin.math.abs(it) < 0.02f }

    @Test fun aShowsControlWearsTheSongsColourWhileTheMusicsBarShowsAndTheBlueOtherwise() {
        val warm = Color(0xFF9A4A32)
        var bar by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RoxyTheme {
                // As the phone's shell decides it (PhoneRoot): the music's colour while its bar is on the screen.
                val look = rememberShowsLook(warm, bar)
                ShowsColorsOf(look) {
                    // A watch-progress bar (the cards' and the episode rows'), full.
                    Box(Modifier.width(120.dp).testTag("progress")) { ProgressBar(1f) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        val music = MusicLook(warm).accent
        assertTrue("the progress bar is the song's colour (${middle("progress")} for $music)", near(music, middle("progress")))
        bar = false
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue("with the bar gone, Roxy's blue again (${middle("progress")})", near(RoxyColors.accent, middle("progress")))
    }
}
