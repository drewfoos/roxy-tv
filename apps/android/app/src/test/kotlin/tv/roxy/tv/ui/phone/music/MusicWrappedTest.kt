package tv.roxy.tv.ui.phone.music

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.Wrapped
import tv.roxy.tv.api.WrappedAlbum
import tv.roxy.tv.api.WrappedArtist
import tv.roxy.tv.api.WrappedCount
import tv.roxy.tv.api.WrappedDay
import tv.roxy.tv.api.WrappedFirst
import tv.roxy.tv.api.WrappedSong
import tv.roxy.tv.api.WrappedStreak
import tv.roxy.tv.ui.phone.PhoneTheme
import java.io.File

/** Roxy Wrapped on the phone: which slides a year has, what they say, and how the story is gone through. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class MusicWrappedTest {
    @get:Rule val compose = createComposeRule()

    private val year = Wrapped(
        year = 2025, years = listOf(2026, 2025, 2024), listens = 12539, minutes = 41938, days = 342, songs = 3210, artists = 1836, notInLibrary = 3875,
        topArtists = listOf(WrappedArtist("OneRepublic", "a1", null, 530, 1592, song = "t9"), WrappedArtist("Kocchi no Kento", "a2", null, 400, 1139), WrappedArtist("League of Legends", "a3", null, 386, 1367)),
        topSongs = listOf(WrappedSong("Jaka Jaan", "Zedd", "t1", null, 172, 600), WrappedSong("Your Love", "The Outfield", "t2", null, 154, 500), WrappedSong("Gone Song", "Gamma", null, null, 90, 300)),
        topAlbums = listOf(WrappedAlbum("Arcane League of Legends: Season 2", "Various Artists", "al1", null, 148)),
        topGenres = listOf(WrappedCount("Soundtrack", 2249), WrappedCount("Pop", 1847)),
        missing = listOf(WrappedSong("Gone Song", "Gamma", plays = 90)),
        months = listOf(704, 889, 1214, 1366, 829, 856, 827, 437, 1153, 1361, 1260, 1643),
        weekdays = listOf(1775, 2011, 1886, 1636, 1606, 1922, 1703),
        hours = listOf(436, 269, 243, 167, 93, 54, 40, 52, 68, 155, 206, 331, 321, 446, 654, 929, 1234, 1479, 1138, 858, 941, 923, 795, 707),
        newArtists = 1224, newArtistsTop = listOf(WrappedArtist("The Outfield", "a9", null, 154, 549)),
        biggestDay = WrappedDay("2025-12-15", 189), streak = WrappedStreak(67, "2025-01-25", "2025-04-01"), first = WrappedFirst("Otonoke", "Creepy Nuts", "2025-01-01T18:20:02Z"),
    )

    @Test fun aYearHasTheSlidesItHasSomethingFor() {
        assertEquals(WrappedSlide.entries.toList(), wrappedSlides(year))
        assertEquals(listOf(WrappedSlide.Intro), wrappedSlides(Wrapped(year = 2019)))
        val bare = year.copy(topAlbums = emptyList(), newArtists = 0, notInLibrary = 0, missing = emptyList(), topGenres = emptyList())
        assertEquals(listOf(WrappedSlide.Albums, WrappedSlide.Genres, WrappedSlide.Found, WrappedSlide.Missing), WrappedSlide.entries.filter { it !in wrappedSlides(bare) })
    }

    @Test fun hoursAndDaysAreSaidAsPeopleSayThem() {
        assertEquals(listOf("midnight", "9 am", "noon", "5 pm"), listOf(0, 9, 12, 17).map(::hourName))
        assertEquals(17, peakOf(year.hours))
        assertEquals(-1, peakOf(List(24) { 0 }))
        assertEquals("in the evening", partOfDay(year.hours))
        assertEquals("at night", partOfDay(List(24) { if (it == 2) 5 else 0 }))
        assertEquals("December 15", dayName("2025-12-15"))
    }

    @Test fun theStoryIsGoneThroughByPressesAndItsButtonsDoWhatTheySay() {
        var played: List<String>? = null
        var asked: Int? = null
        var closed = 0
        compose.setContent { PhoneTheme { MusicWrappedBody(Read.Ready(year), 0.dp, onBack = { closed++ }, onYear = { asked = it }, onPlay = { played = it }) } }
        compose.onNodeWithText("Your 2025 in music").assertIsDisplayed()
        compose.onNodeWithText("41,938").assertIsDisplayed()
        compose.onNodeWithTag("wrapped-year-2024").performClick()
        assertEquals(2024, asked)
        assertEquals(WrappedSlide.entries.size, compose.onNodeWithTag("wrapped-progress").fetchSemanticsNode().children.size)
        // A press at the right goes on, one at the left back.
        compose.onNodeWithTag("wrapped-slide-intro").performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
        compose.waitForIdle()
        compose.onNodeWithText("OneRepublic").assertIsDisplayed()
        compose.onNodeWithTag("wrapped-slide-topartist").performTouchInput { click(centerLeft.copy(x = width * 0.1f)) }
        compose.waitForIdle()
        compose.onNodeWithText("Your 2025 in music").assertIsDisplayed()
        // On to the top songs: "Play them" plays the library's among them, in their order.
        repeat(4) { i ->
            val tag = listOf("intro", "topartist", "topartists", "topsong")[i]
            compose.onNodeWithTag("wrapped-slide-$tag").performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
            compose.waitForIdle()
        }
        compose.onNodeWithTag("wrapped-play").performClick()
        assertEquals(listOf("t1", "t2"), played)
        compose.onNodeWithTag("wrapped-close").performClick()
        assertEquals(1, closed)
    }

    @Test fun songsPlayUnderTheSlidesAndASilencedStoryPlaysNone() {
        val heard = ArrayList<String?>()
        var muted by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { PhoneTheme { MusicWrappedBody(Read.Ready(year), 0.dp, onBack = {}, muted = muted, onMute = { muted = it }, onSong = { heard += it }) } }
        compose.waitForIdle()
        assertEquals("the top artist's song under the opening and the artists", "t9", heard.last())
        compose.onNodeWithTag("wrapped-slide-intro").performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
        compose.waitForIdle()
        assertEquals("it plays on", "t9", heard.last())
        repeat(2) {
            compose.onNodeWithTag("wrapped-pager").performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
            compose.waitForIdle()
        }
        assertEquals("the top song's part: its song", "t1", heard.last())
        compose.onNodeWithTag("wrapped-mute").performClick()
        compose.waitForIdle()
        assertEquals("silenced", null, heard.last())
    }

    @Test fun aSongPlaysOverAPartOfTheStoryAndNoneTwice() {
        val slides = WrappedSlide.entries.map { it.name }
        val songs = tv.roxy.tv.music.storySoundtrack(slides, listOf("s1", "s2", "s3", "s4", "s5"), topArtist = "s1", newArtist = "n1")
        val by = slides.zip(songs).toMap()
        assertEquals("the top song's part has the top song", listOf("s1", "s1"), listOf(by["TopSong"], by["TopSongs"]))
        assertEquals("the artists' part one song", 1, setOf(by["Intro"], by["TopArtist"], by["TopArtists"]).size)
        assertTrue("and not the top song again (the top artist's song is it)", by["Intro"] != "s1")
        assertEquals(listOf("n1", "n1"), listOf(by["Found"], by["Days"]))
        assertEquals(1, setOf(by["Albums"], by["Genres"], by["When"]).size)
        assertEquals(1, setOf(by["Missing"], by["Summary"]).size)
        assertEquals("five parts, five songs", 5, songs.toSet().size)
        assertEquals("a change of song at each part's start, not at every slide", 4, songs.zipWithNext().count { (a, b) -> a != b })
        // One song of the library: it all along; none: nothing.
        assertEquals(setOf("t1"), tv.roxy.tv.music.storySoundtrack(slides, listOf("t1"), null, null).toSet())
        assertEquals(setOf<String?>(null), tv.roxy.tv.music.storySoundtrack(slides, emptyList(), null, null).toSet())
    }

    @Test fun theSummaryIsDrawnIntoAPictureToSaveOrShare() {
        var saved: Pair<android.graphics.Bitmap, Int>? = null
        var shared = 0
        compose.setContent { PhoneTheme { MusicWrappedBody(Read.Ready(year), 0.dp, onBack = {}, onSaveImage = { b, y -> saved = b to y }, onShareImage = { _, _ -> shared++ }) } }
        repeat(wrappedSlides(year).size - 1) {
            compose.onNodeWithTag("wrapped-pager").performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
            compose.waitForIdle()
        }
        // (A device has drawn the card before it can be pressed; under Robolectric a capture draws it.)
        compose.onRoot().captureToImage()
        compose.onNodeWithTag("wrapped-save").performClick()
        compose.waitForIdle()
        val (bmp, y) = saved ?: error("nothing was saved")
        assertEquals(2025, y)
        assertTrue("a picture of the card: ${bmp.width}x${bmp.height}", bmp.width > 300 && bmp.height > 300)
        compose.onNodeWithTag("wrapped-share").performClick()
        compose.waitForIdle()
        assertEquals(1, shared)
    }

    @Test fun anotherYearCanBeChosenWhenThisOneHasNothingYet() {
        var asked: Int? = null
        compose.setContent { PhoneTheme { MusicWrappedBody(Read.Ready(Wrapped(year = 2026, years = listOf(2025))), 0.dp, onBack = {}, onYear = { asked = it }) } }
        compose.onNodeWithTag("wrapped-year-2025").performClick()
        assertEquals(2025, asked)
    }

    @Test fun aYearWithNothingSaysSo() {
        compose.setContent { PhoneTheme { MusicWrappedBody(Read.Ready(Wrapped(year = 2019, years = listOf(2025, 2019))), 0.dp, onBack = {}) } }
        compose.onNodeWithText("Nothing was played in 2019.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("wrapped-minutes").fetchSemanticsNodes().size)
    }

    /** Every slide drawn (ROXY_SHOTS=1), into build/shots/wrapped-*.png. */
    @Test fun drawEverySlide() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        compose.setContent {
            PhoneTheme {
                MusicWrappedBody(Read.Ready(year), 0.dp, onBack = {}, onSaveImage = { b, _ ->
                    File(dir, "wrapped-card.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                })
            }
        }
        val slides = wrappedSlides(year)
        slides.forEachIndexed { i, s ->
            compose.mainClock.advanceTimeBy(1500)
            compose.waitForIdle()
            val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
            File(dir, "wrapped-%02d-%s.png".format(i, s.name.lowercase())).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (i + 1 < slides.size) compose.onNodeWithTag("wrapped-slide-" + s.name.lowercase()).performTouchInput { click(centerRight.copy(x = width * 0.8f)) }
        }
        compose.onNodeWithTag("wrapped-save").performClick()
        compose.waitForIdle()
    }
}
