package tv.roxy.tv.ui.phone

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The marks in a poster's corner (Drew 2026-12-16: "I prefer only a check", "we should have
 * a check from music"): a download on the phone wears the music's "on this phone" check and
 * the library's own titles on Discover a plain check, neither on a disc; what is under way
 * keeps its small round badge.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class MarksTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun index(entries: List<DownloadEntry>) {
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>).value = DownloadIndex(entries = entries.associateBy { it.itemId })
    }

    @After fun clean() = index(emptyList())

    private val film = Item(id = "girl", type = "movie", title = "Rascal Does Not Dream of a Dreaming Girl", year = 2019)
    private val halfway = Item(id = "half", type = "movie", title = "Buddy", year = 2026)

    @Test fun aDownloadOnThePhoneWearsTheMusicsCheckAndOneUnderWayItsRing() {
        index(listOf(
            DownloadEntry(itemId = "girl", sourceId = "src", titleId = "girl", state = DownloadState.Done, bytesTotal = 1_000, item = film),
            DownloadEntry(itemId = "half", sourceId = "src", titleId = "half", state = DownloadState.Downloading, bytesTotal = 1_000, bytesDone = 400, item = halfway),
        ))
        compose.setContent { RoxyTheme { Row { DownloadCorner(film); DownloadCorner(halfway) } } }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(hasTestTag("download-done"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("said once (its shadow says nothing)", 1, compose.onAllNodes(hasContentDescription("Downloaded"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals("the one under way says so", 1, compose.onAllNodes(hasContentDescription("Downloading"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // Offline audit OV-10: a show's card carried nothing ("Shows have no corner"), so away from the Downloads pages
    // nothing said which shows were on the phone.
    @Test fun aShowsCardSaysHowManyOfItsEpisodesAreOnThePhone() {
        val show = Item(id = "kono", type = "series", title = "KonoSuba")
        val other = Item(id = "dress", type = "series", title = "My Dress-Up Darling")
        fun ep(n: Int, state: DownloadState) = DownloadEntry(itemId = "kono-e$n", sourceId = "src", titleId = "kono", state = state, bytesTotal = 1_000, item = Item(id = "kono-e$n", type = "episode", title = "e$n", seriesId = "kono"))
        index(listOf(ep(1, DownloadState.Done), ep(2, DownloadState.Done), ep(3, DownloadState.Downloading)))
        compose.setContent { RoxyTheme { Row { DownloadCorner(show); DownloadCorner(other) } } }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("download-done-count")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("one show with something on the phone, the other with nothing", 1, compose.onAllNodes(hasTestTag("download-done-count")).fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("download-done-count") and hasContentDescription("2 episodes downloaded")).assertExists()
        compose.onNode(hasTestTag("download-done-count") and androidx.compose.ui.test.hasText("2")).assertExists()
    }

    @Test fun everyBadgeSaysWhatItMeans() {
        assertEquals("Requested", badgeOf("pending", null)?.third)
        assertEquals("Request failed", badgeOf("failed", null)?.third)
        assertEquals("Request declined", badgeOf("declined", null)?.third)
        assertEquals("The download needs attention", badgeOf("sent", "attention")?.third)
        assertEquals("Downloading", badgeOf("sent", "downloading")?.third)
        assertEquals(null, badgeOf(null, null))
        compose.setContent { RoxyTheme { StatusBadge(inLibrary = false, requestStatus = "pending") } }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(hasContentDescription("Requested"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun theLibrarysOwnWearAPlainCheckAndTheRestTheirBadge() {
        compose.setContent { RoxyTheme { Row { StatusBadge(inLibrary = true, requestStatus = null); StatusBadge(inLibrary = false, requestStatus = "pending") } } }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(hasTestTag("in-library"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasContentDescription("In the library"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** The marks on posters, light and dark, drawn (ROXY_SHOTS=1): to look at them. */
    @Test fun drawn() {
        org.junit.Assume.assumeTrue(System.getenv("ROXY_SHOTS") == "1")
        index(listOf(DownloadEntry(itemId = "girl", sourceId = "src", titleId = "girl", state = DownloadState.Done, bytesTotal = 1_000, item = film)))
        compose.setContent {
            RoxyTheme {
                Row(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).background(Color(0xFF0B0C10)).padding(16.dp).testTag("marks"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (poster in listOf(Color(0xFF1E2A3A), Color(0xFFE8E0D0), Color(0xFF7A3E9C))) {
                        Box(Modifier.size(60.dp, 90.dp).background(poster)) { DownloadCorner(film, Modifier.align(Alignment.TopEnd).padding(6.dp)) }
                        Box(Modifier.size(60.dp, 90.dp).background(poster)) { StatusBadge(true, null, Modifier.align(Alignment.TopEnd).padding(5.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        File(dir, "phone-marks.png").outputStream().use { compose.onNode(hasTestTag("marks")).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
