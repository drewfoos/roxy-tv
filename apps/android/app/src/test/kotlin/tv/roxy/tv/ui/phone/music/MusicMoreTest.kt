package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.onRoot
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicPlay
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme

/** The pages Home's arrows and the Playlists tab's cards lead to: what was listened to, the most played, the last to come in, the library in figures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicMoreTest {
    @get:Rule val compose = createComposeRule()

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun top(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top
    private fun song(id: String, plays: Int = 0) = MusicTrack(id = id, title = "Song $id", artist = "Kite", durationMs = 200_000, playCount = plays)

    private val utc = java.time.ZoneId.of("UTC")
    private val now = java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli()
    private val log = listOf(
        MusicPlay("2026-12-15T11:40:00Z", song("a")), MusicPlay("2026-12-15T09:05:00Z", song("b")), MusicPlay("2026-12-14T23:10:00Z", song("a")), MusicPlay("2026-11-30T08:00:00Z", song("c")),
    )

    @Test fun listensStandUnderTheDayTheyWereOn() {
        assertEquals(listOf("Today", "Yesterday", "Mon, 30 Nov", "30 Nov 2025"), listOf("2026-12-15T00:10:00Z", "2026-12-14T23:10:00Z", "2026-11-30T08:00:00Z", "2025-11-30T08:00:00Z").map { dayOf(it, now, utc) })
        assertEquals(listOf("11:40", "9:05", null), listOf("2026-12-15T11:40:00Z", "2026-12-15T09:05:30.25Z", "soon").map { timeOf(it, utc) })
        assertEquals(
            listOf(
                HistoryRow.Day("Today", 2), HistoryRow.Listen(0, "11:40"), HistoryRow.Listen(1, "9:05"),
                HistoryRow.Day("Yesterday", 1), HistoryRow.Listen(2, "23:10"),
                HistoryRow.Day("Mon, 30 Nov", 1), HistoryRow.Listen(3, "8:00"),
            ),
            historyRows(log, now, utc),
        )
        assertEquals(emptyList<HistoryRow>(), historyRows(emptyList(), now, utc))
    }

    @Test fun thePageOfWhatWasListenedToPlaysFromTheListenPressed() {
        val played = ArrayList<String>()
        val hands = PlayerHands(play = { l, i, _ -> played += l.joinToString("") { it.id } + " from " + i })
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalPlayer provides hands) { MusicHistoryBody(Read.Ready(log), bottomInset = 0.dp, nowMs = now) } } }
        assertEquals(listOf(1, 1), listOf("History", "4 listens").map { texts(it) })
        assertEquals("a song heard twice is there twice, as it was heard", 2, texts("Song a"))
        compose.onAllNodes(hasTestTag("history-day")).fetchSemanticsNodes().let { assertTrue("a head a day", it.size >= 2) }
        assertTrue(top("Song b") < top("Song c"))
        compose.onNodeWithText("Song b").performClick()
        assertEquals(listOf("abac from 1"), played)
    }

    @Test fun aProfileThatHasHeardNothingIsToldWhatComesHere() {
        compose.setContent { PhoneTheme { MusicHistoryBody(Read.Ready(emptyList()), bottomInset = 0.dp) } }
        assertEquals(listOf(1, 1), listOf("0 listens", "Songs you listen to show up here, in the order you heard them.").map { texts(it) })
    }

    @Test fun theMostPlayedSayHowOftenAndTheLastToComeInDoNot() {
        val most = listOf(song("a", plays = 12), song("b", plays = 3))
        val what = androidx.compose.runtime.mutableStateOf("plays")
        compose.setContent { PhoneTheme { MusicSongsBody(what.value, Read.Ready(most), bottomInset = 0.dp) } }
        assertEquals(listOf(1, 1, 1, 1), listOf("Most played", "2 songs", "12\u00d7", "3\u00d7").map { texts(it) })
        what.value = "added"
        compose.waitForIdle()
        assertEquals(listOf(1, 0, 0), listOf("Recently added", "Most played", "12\u00d7").map { texts(it) })
    }

    @Test fun theLibraryInFigures() {
        val d = StatsData(songs = 816, albums = 57, artists = 300, genres = 41, playlists = 2, liked = 12, played = 205, most = listOf(song("a", plays = 12)))
        assertEquals(
            listOf("Songs" to 816, "Albums" to 57, "Artists" to 300, "Genres" to 41, "Playlists" to 2, "Liked songs" to 12, "Songs played" to 205, "On this phone" to 3),
            statFigures(d, kept = 3),
        )
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalKeptIds provides setOf("x", "y", "z")) { MusicStatsBody(Read.Ready(d), bottomInset = 0.dp) } } }
        assertEquals(listOf(1, 1, 1, 1, 1, 1), listOf("Stats", "Songs", "816", "On this phone", "Most played", "12\u00d7").map { texts(it) })
        assertEquals(8, compose.onAllNodes(hasTestTag("stat")).fetchSemanticsNodes().size)
        assertTrue("two across", top("Songs") == top("Albums") && top("Artists") > top("Songs"))
    }

    @Test fun wrappedStandsUnderTheFiguresAndAboveMostPlayedWithRoomAboutIt() {
        // Drew 2026-12-16: "on the stats page roxy wrapped should be above most played and have good spacing".
        val d = StatsData(songs = 816, albums = 57, artists = 300, genres = 41, playlists = 2, liked = 12, played = 205, most = listOf(song("a", plays = 12)))
        compose.setContent { PhoneTheme { CompositionLocalProvider(LocalMusicGoTo provides {}) { MusicStatsBody(Read.Ready(d), bottomInset = 0.dp) } } }
        val card = compose.onNode(hasTestTag("wrapped-card")).fetchSemanticsNode().boundsInRoot
        val lastFigure = compose.onAllNodes(hasTestTag("stat")).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        val most = compose.onNode(hasText("Most played")).fetchSemanticsNode().boundsInRoot
        assertTrue("under the figures", card.top > lastFigure)
        assertTrue("above Most played", card.bottom < most.top)
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        assertTrue("room above it: ${(card.top - lastFigure) / density} dp", (card.top - lastFigure) / density >= 20f)
        assertTrue("and under it: ${(most.top - card.bottom) / density} dp", (most.top - card.bottom) / density >= 20f)
    }
}
