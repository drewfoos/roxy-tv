package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MAX_LYRIC_CHARS
import tv.roxy.tv.api.MAX_LYRIC_LINES
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.boundedLyrics
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.ui.phone.PhoneTheme
import java.io.IOException

/**
 * A song's words (the web's lyrics view: apps/web/src/music/MusicBar.tsx; the line being
 * sung: queue.test.ts "the lyrics line being sung").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class LyricsTest {
    @get:Rule val compose = createComposeRule()

    private val song = MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss", lyrics = "lrc", durationMs = 200_000)
    private val synced = Lyrics(source = "lrc", synced = true, lines = listOf(LyricLine(0, "The light goes down"), LyricLine(4_000, "over the water"), LyricLine(9_000, ""), LyricLine(15_000, "and we stay")))

    // ---- the rules by themselves

    /** What was read of a song's words is kept while the app runs: each test starts with nothing read. */
    @org.junit.Before fun nothingReadYet() = WordsRead.forget()

    @Test fun theLineBeingSungIsTheLastThatHasStarted() {
        val lines = synced.lines
        assertEquals(-1, lyricIndexAt(lines, -1))
        assertEquals(0, lyricIndexAt(lines, 0))
        assertEquals(0, lyricIndexAt(lines, 3_999))
        assertEquals(1, lyricIndexAt(lines, 4_000))
        assertEquals(3, lyricIndexAt(lines, 99_000))
        assertEquals(-1, lyricIndexAt(emptyList(), 5_000))
        assertEquals("before the first line of a song whose words start late", -1, lyricIndexAt(listOf(LyricLine(12_000, "late")), 11_000))
    }

    @Test fun aLineLightsUpAMomentBeforeItIsSungAndUntimedWordsLightNone() {
        assertEquals("the eye reads ahead of the ear", 1, litLine(synced, 3_750))
        assertEquals(0, litLine(synced, 3_749))
        assertEquals(-1, litLine(synced.copy(synced = false), 20_000))
    }

    @Test fun theViewIsLeftWhereAHandPutItForAWhile() {
        assertTrue(lyricsFollow(now = 10_000, handsOffUntil = 0))
        assertFalse(lyricsFollow(now = 10_000, handsOffUntil = 10_000 + LYRICS_HANDS_OFF_MS))
        assertTrue(lyricsFollow(now = 10_000 + LYRICS_HANDS_OFF_MS, handsOffUntil = 10_000 + LYRICS_HANDS_OFF_MS))
    }

    @Test fun wordsLongerThanAPageCanDrawAreCutAndSaySo() {
        assertSame("what fits is what was sent", synced, boundedLyrics(synced))
        val many = Lyrics(lines = List(MAX_LYRIC_LINES + 7) { LyricLine(it * 10L, "la") })
        assertEquals(MAX_LYRIC_LINES to true, boundedLyrics(many).let { it.lines.size to it.cut })
        val long = Lyrics(lines = List(3) { LyricLine(0, "x".repeat(MAX_LYRIC_CHARS / 2)) })
        assertEquals("the line that would go past the most is left out, with all after it", 2 to true, boundedLyrics(long).let { it.lines.size to it.cut })
    }

    // ---- the page

    private var sought = ArrayList<Long>()
    private var closed = 0

    private fun page(state: LyricsState, positionMs: Long = 0, track: MusicTrack = song) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { LyricsBody(track, state, positionMs, now = { 1_000_000 }, onSeek = { sought += it }, onClose = { closed++ }) } }
        compose.mainClock.advanceTimeBy(600)
    }

    @Test fun timedWordsShowTheLineBeingSungAndAPressOnALineGoesToIt() {
        page(LyricsState.Ready(synced), positionMs = 4_100)
        compose.onAllNodes(hasTestTag("lyrics-line")).assertCountEquals(4)
        compose.onAllNodes(hasTestTag("lyrics-line") and isSelected()).assertCountEquals(1)
        compose.onNode(hasTestTag("lyrics-line") and isSelected() and hasText("over the water")).assertExists()
        compose.onNode(hasTestTag("lyrics-line") and hasText("♪")).assertExists() // a line with no words: the music plays
        compose.onNodeWithText("and we stay").performClick()
        assertEquals(listOf(15_000L), sought)
        compose.onNodeWithTag("lyrics-close").performClick()
        assertEquals(1, closed)
    }

    @Test fun untimedWordsAreJustTheWordsAndAPressGoesNowhere() {
        page(LyricsState.Ready(synced.copy(synced = false, source = "txt")), positionMs = 4_100)
        compose.onAllNodes(hasTestTag("lyrics-line")).assertCountEquals(4)
        compose.onAllNodes(hasTestTag("lyrics-line") and isSelected()).assertCountEquals(0)
        compose.onNodeWithText("and we stay").performClick()
        assertEquals(emptyList<Long>(), sought)
        compose.onAllNodes(hasTestTag("lyrics-from")).assertCountEquals(0)
    }

    @Test fun wordsThatAreNotTheSongsOwnSayWhereTheyAreFromAndCutOnesSaySo() {
        page(LyricsState.Ready(synced.copy(source = "online", cut = true)))
        compose.onNode(hasTestTag("lyrics-from") and hasText("Lyrics from lrclib.net")).assertExists()
        compose.onNode(hasTestTag("lyrics-from") and hasText("The lyrics go on: only the start is shown.")).assertExists()
    }

    @Test fun aSongWithNoWordsSaysSoAndHowItGetsSome() {
        page(LyricsState.None, track = song.copy(lyrics = null))
        compose.onNodeWithText("No lyrics for this song").assertExists()
        compose.onNodeWithText("A file named like the song, ending in .lrc or .txt, beside it in the music folder gives it some.").assertExists()
        compose.onAllNodes(hasTestTag("lyrics-line")).assertCountEquals(0)
    }

    @Test fun wordsThatCouldNotBeReadSaySoAndEmptyOnesAreNone() {
        page(LyricsState.Failed)
        compose.onNodeWithText("The lyrics could not be read.").assertExists()
    }

    @Test fun wordsWithNoLineAreNoWords() {
        page(LyricsState.Ready(Lyrics(source = "lrc", synced = true)))
        compose.onNodeWithText("No lyrics for this song.").assertExists()
    }

    // ---- reading them, and the way there from the player

    private fun drawn(ms: Long = 300) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(ms)
    }

    @Test fun thePlayerOpensTheWordsOfItsSongAndTheServerIsAskedOnce() {
        val asked = ArrayList<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(position = { 4_100 }), lyrics = { id -> asked += id; synced }, onClose = { closed++ }) }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasTestTag("music-lyrics")).assertCountEquals(0)
        assertEquals("not asked for until they are looked at", emptyList<String>(), asked)
        compose.onNodeWithTag("now-playing-lyrics").performClick()
        drawn()
        drawn()
        compose.onNode(hasTestTag("lyrics-line") and isSelected() and hasText("over the water")).assertExists()
        assertEquals(listOf("t1"), asked)
        // They lie in the cover's place, on the player itself; the same button brings the cover back.
        compose.onNodeWithTag("now-playing").assertExists()
        compose.onNodeWithTag("now-playing-lyrics").performClick()
        drawn()
        compose.onAllNodes(hasTestTag("music-lyrics")).assertCountEquals(0)
        assertEquals("the player itself was not put away", 0, closed)
        // Looked at again: they are there at once, and the server is not asked a second time for the same song.
        compose.onNodeWithTag("now-playing-lyrics").performClick()
        drawn()
        compose.onNode(hasTestTag("lyrics-line") and isSelected() and hasText("over the water")).assertExists()
        assertEquals(listOf("t1"), asked)
    }

    @Test fun aSwipeOnTheWordsMovesTheWordsAndDoesNotPutThePlayerAway() {
        val many = Lyrics(source = "file", synced = true, lines = (0 until 60).map { tv.roxy.tv.api.LyricLine(it * 3_000L, "line $it") })
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(position = { 90_000 }), lyrics = { many }, onClose = { closed++ }) } }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("now-playing-lyrics").performClick()
        drawn()
        drawn()
        compose.onNodeWithTag("lyrics-lines").performTouchInput { swipeDown(startY = centerY - 120f, endY = centerY + 1400f, durationMillis = 300) }
        compose.mainClock.advanceTimeBy(800)
        assertEquals("the same swipe beside the words would have put the player away", 0, closed)
        compose.onNodeWithTag("music-lyrics").assertExists()
    }

    @Test fun aPlayerShrunkWithTheWordsUpOpensWithThemUpAgain() {
        val open = androidx.compose.runtime.mutableStateOf(true)
        val words = androidx.compose.runtime.mutableStateOf(false) // what the shell holds for the player
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme { if (open.value) NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(position = { 4_100 }), lyrics = { synced }, wordsShown = words, onClose = { open.value = false }) }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("now-playing-lyrics").performClick()
        drawn()
        drawn()
        compose.onNodeWithTag("music-lyrics").assertExists()
        // Shrunk (the page is gone), then opened again.
        open.value = false
        drawn()
        compose.onAllNodes(hasTestTag("now-playing")).assertCountEquals(0)
        open.value = true
        drawn()
        drawn()
        compose.onNodeWithTag("music-lyrics").assertExists()
    }

    @Test fun theLineBeingSungStandsInTheMiddleFromTheFirstLineToTheLast() {
        val many = Lyrics(source = "file", synced = true, lines = (0 until 40).map { tv.roxy.tv.api.LyricLine(it * 3_000L, if (it == 20) "a line that is long enough to run on to a second line of the box it is in" else "line $it") })
        val at = androidx.compose.runtime.mutableStateOf(0L)
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(320.dp, 300.dp)) { LyricsBody(song, LyricsState.Ready(many), at.value) } } }
        fun offMiddle(): Float {
            val box = compose.onNodeWithTag("lyrics-lines").getUnclippedBoundsInRoot()
            val line = compose.onNode(hasTestTag("lyrics-line") and isSelected()).getUnclippedBoundsInRoot()
            return kotlin.math.abs(((line.top + line.bottom) / 2 - (box.top + box.bottom) / 2).value)
        }
        for (ms in listOf(0L, 60_100L, 9_100L, 117_100L)) { // the first line, a long one in the middle, one near the start, the last
            at.value = ms
            repeat(4) { drawn(400) }
            assertTrue("the line sung at $ms ms is ${offMiddle()} dp off the middle", offMiddle() <= 6f)
        }
        assertEquals(20, lineOffset(40))
        assertEquals("a line 40 high whose top is 100 under the view's start, in a view of 300: 30 too low", 30, offMiddle(100, 40, -150, 150) - 90)
        assertEquals(0, offMiddle(-20, 40, -150, 150))
    }

    @Test fun theLineBeingSungComesToTheMiddleInOneEvenMove() {
        val many = Lyrics(source = "file", synced = true, lines = (0 until 40).map { tv.roxy.tv.api.LyricLine(it * 3_000L, "line $it") })
        val at = androidx.compose.runtime.mutableStateOf(30_100L)
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(320.dp, 300.dp)) { LyricsBody(song, LyricsState.Ready(many), at.value) } } }
        repeat(4) { drawn(400) }
        fun off(): Float {
            val box = compose.onNodeWithTag("lyrics-lines").getUnclippedBoundsInRoot()
            val line = compose.onAllNodes(hasTestTag("lyrics-line") and hasText("line 11"), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
            return ((line.top + line.bottom) / 2 - with(compose.density) { ((box.top + box.bottom) / 2).toPx() })
        }
        // The next line begins to be sung: it is one line's height under the middle, and comes up to it.
        at.value = 33_100L
        drawn(0)
        val start = off()
        assertTrue("it starts a line under the middle ($start)", start > 20f)
        val path = (1..12).map { drawn(50); off() }
        assertTrue("it moves towards the middle and never back: $path", (listOf(start) + path).zipWithNext().all { (was, now) -> now <= was + 0.5f })
        assertTrue("it is on its way at a quarter of the time, not there at once and not still waiting (${path[1]})", path[1] < start - 1f && path[1] > 2f)
        assertTrue("and there when the time is up (${path.last()})", kotlin.math.abs(path.last()) <= 2f)
        assertTrue("it is quick at first: more than half way after a third of its time (${path[1]} of $start)", path[1] < start / 2)
        assertTrue("and there within the glide's time (${path[6]})", kotlin.math.abs(path[6]) <= 2f)
        // The next line glides; a line far off travels longer, the further the longer.
        assertEquals(listOf(300, 300, 380, 460, 620, 620), listOf(0, 70, 75, 150, 300, 900).map { lyricsMoveMs(it, 300) })
        assertEquals(300, lyricsMoveMs(-70, 300))
        assertEquals(300, lyricsMoveMs(500, 0))
    }

    @Test fun aSongWithNoWordsIsNotAskedAboutAndOneThatFailsSaysSo() {
        val asked = ArrayList<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { LyricsPage(song.copy(id = "t2", lyrics = null), PlayerHands(), read = { asked += it; synced }, onClose = {}) } }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("No lyrics for this song").assertExists()
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun wordsTheServerDidNotSendAreSaidToHaveFailed() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { LyricsPage(song, PlayerHands(), read = { throw IOException("no route") }, onClose = {}) } }
        drawn(600)
        drawn()
        compose.onNodeWithText("The lyrics could not be read.").assertExists()
    }

    @Test fun aPlayerWithNoWayToReadWordsOffersNone() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(), onClose = {}) } }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasTestTag("now-playing-lyrics")).assertCountEquals(0)
    }
}
