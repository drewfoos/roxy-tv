package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import tv.roxy.tv.ui.phone.music.MusicBarHeight

/**
 * The phone's pages on other screens than the one they were made on (384 x 832 dp). Every
 * phone has the same columns and the same share of the screen for a card; a fold that is open
 * and a tablet have more of them, not larger ones; a low screen has a lower banner.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w384dp-h832dp-port-xxhdpi")
class AcrossTest {
    @get:Rule val compose = createComposeRule()

    @Test fun everyPhoneHasThePhonesColumns() {
        for (width in 300..Across.WIDEST_PHONE) for (columns in 1..4) assertEquals("$columns at $width dp", columns, Across.columns(columns, width))
        for (width in listOf(320, 344, 360, 384, 411, 448)) assertEquals(width.dp, Across.cardsFrom(width))
    }

    @Test fun aWideScreenHasMoreOfThemOfAboutTheSameSize() {
        for (width in listOf(600, 673, 707, 768, 800, 853, 1024, 1280)) for (columns in 2..3) {
            val n = Across.columns(columns, width)
            assertTrue("$n at $width dp", n > columns)
            val (here, phone) = width.toFloat() / n to 400f / columns
            assertTrue("$columns columns at $width dp are $here wide, on a phone $phone", here in phone * 0.75f..phone * 1.25f)
            assertTrue("a row's cards at $width dp", Across.cardsFrom(width) <= 448.dp)
        }
    }

    private fun drawn(): Triple<Int, Dp, Dp> {
        lateinit var out: Triple<Int, Dp, Dp>
        compose.setContent { out = Triple(columnsFor(3), rowWidth(), heroHeight(roomHeight())); Box(androidx.compose.ui.Modifier) }
        compose.waitForIdle()
        return out
    }

    @Test fun whereItWasMadeNothingChanges() = assertEquals(Triple(3, 384.dp, 640.dp), drawn())

    @Test @Config(qualifiers = "w448dp-h997dp-port-xxhdpi") fun orOnALargerPhone() = assertEquals(Triple(3, 448.dp, 640.dp), drawn())

    @Test @Config(qualifiers = "w360dp-h780dp-port-xxhdpi") fun aLowerScreenHasALowerBanner() = assertEquals(Triple(3, 360.dp, 636.dp), drawn()) // (a test's window has no navigation bar)

    @Test @Config(qualifiers = "w707dp-h823dp-port-xxhdpi") fun aFoldThatIsOpen() {
        val (columns, row, _) = drawn()
        assertEquals(5 to 448.dp, columns to row)
    }

    @Test fun theBannerIsNeverTooLowForWhatIsOnIt() {
        assertEquals(440.dp, heroHeight(480.dp))
        assertEquals(472.dp, heroHeight(616.dp))
    }

    /** The tabs (60 dp) and the bar of the song that plays (86) take 146 over the navigation bar; the timer bars end 8 above the banner's foot. */
    @Test fun theBannersFootIsSeenWhileASongPlays() {
        for ((screen, navigation) in listOf(832 to 24, 832 to 48, 780 to 24, 780 to 48, 640 to 24, 640 to 48, 693 to 27, 823 to 60, 923 to 24)) {
            val foot = heroHeight((screen - navigation).dp).value - 8
            assertTrue("$screen dp high, $navigation of it the navigation bar: the timer bars end at $foot", foot <= screen - navigation - MusicBarHeight.value - 60)
        }
        for (navigation in listOf(0, 24, 48)) assertEquals("where it was made, whatever the navigation", 640.dp, heroHeight((832 - navigation).dp))
    }

    @Test fun aTitlesBannerLeavesRoomForPlayOnALowScreen() {
        for (screen in listOf(693, 780, 823, 832, 882, 923, 997)) assertEquals("$screen dp high", 520.dp, bannerHeight(screen.dp))
        assertEquals("16:9", 420.dp, bannerHeight(640.dp))
        assertEquals("without the system's bars, as some phones say it", 420.dp, bannerHeight(592.dp))
        assertEquals("half a screen", 320.dp, bannerHeight(400.dp))
    }

    @Test fun anEpisodesPictureLeavesRoomForItsWords() {
        for (width in listOf(360, 384, 411, 448, 707)) assertEquals("$width dp", 150.dp, episodeThumb(width, 1f))
        assertEquals(133, episodeThumb(320, 1f).value.toInt())
        assertEquals(123, episodeThumb(384, 1.3f).value.toInt())
        assertEquals("never too small to see", 112.dp, episodeThumb(320, 2f))
    }

    /** A button that fills its row was as long as a tablet is wide. On a phone it fills it, as ever. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun aButtonIsNotATabletLong() = assertEquals(Across.Measure to 360.dp, buttons())

    @Test fun onAPhoneItFillsItsRow() = assertEquals(384.dp to 360.dp, buttons())

    /** How wide a button is that fills the page, and one in a place of 360 dp. */
    private fun buttons(): Pair<Dp, Dp> {
        compose.setContent { Column { PlayButton("Play", Modifier.fillMaxWidth()) {}; Row(Modifier.width(360.dp)) { PlayButton("Save", Modifier.weight(1f)) {} } } }
        fun wide(words: String) = compose.onNodeWithText(words).getBoundsInRoot().let { it.right - it.left }
        return wide("Play") to wide("Save")
    }

    /** The pages ask for their columns and never count on a phone's own. (A sign-in code in threes and figures in pairs are no columns of cards.) */
    @Test fun noPageCountsItsColumnsItself() {
        val pages = File("src/main/kotlin/tv/roxy/tv/ui/phone").walk().filter { it.extension == "kt" }.toList()
        assertTrue(pages.size > 30)
        val own = Regex("""GridCells\.Fixed\(\d+\)|\.chunked\([23]\)|screenWidthDp\.dp - PhonePad(?! \*)""")
        val found = pages.flatMap { f -> f.readLines().mapIndexedNotNull { i, line -> own.find(line)?.takeIf { "code.chunked" !in line && "statFigures(" !in line }?.let { "${f.name}:${i + 1} ${it.value}" } } }
        assertEquals("these do not follow the screen's width", emptyList<String>(), found)
    }
}
