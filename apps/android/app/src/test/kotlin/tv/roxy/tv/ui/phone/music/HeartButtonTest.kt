package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * Where hearts are drawn and what a press on one does (the web: on song rows, the bar,
 * now playing, an album's and an artist's page; apps/web/src/music/Parts.tsx).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class HeartButtonTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private val told = ArrayList<String>()
    private val hearts = Hearts(scope) { kind, id, on -> told += "$kind $id $on" }

    private val liked = MusicTrack(id = "a", title = "Song a", artist = "Kite", durationMs = 200_000, favorite = true)
    private val plain = MusicTrack(id = "b", title = "Song b", artist = "Kite", durationMs = 200_000)
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Mara Voss")

    private fun drawn() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    private fun says(text: String) = compose.onAllNodes(hasTestTag("heart") and hasContentDescription(text))

    private fun albumPage() {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalHearts provides hearts) { PhoneTheme { MusicAlbumBody(Read.Ready(AlbumDetail(album, listOf(liked, plain))), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun everySongOfAListHasItsHeartAndSoHasTheAlbum() {
        albumPage()
        says("Take the heart from Song a").assertCountEquals(1)
        says("Give Song b a heart").assertCountEquals(1)
        says("Give Tidelands a heart").assertCountEquals(1)
    }

    @Test fun aPressFillsTheHeartAtOnceAndTellsTheServerAndPlaysNothing() {
        val played = ArrayList<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalHearts provides hearts, LocalPlayer provides PlayerHands(play = { _, i, _ -> played += "play $i" }, toggle = { played += "toggle" })) {
                PhoneTheme { MusicAlbumBody(Read.Ready(AlbumDetail(album, listOf(liked, plain))), bottomInset = 0.dp) }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        says("Give Song b a heart").fetchSemanticsNodes().single()
        compose.onNode(hasTestTag("heart") and hasContentDescription("Give Song b a heart")).performClick()
        drawn()
        says("Take the heart from Song b").assertCountEquals(1)
        compose.onNode(hasTestTag("heart") and hasContentDescription("Take the heart from Song a")).performClick()
        compose.onNode(hasTestTag("heart") and hasContentDescription("Give Tidelands a heart")).performClick()
        drawn()
        says("Give Song a a heart").assertCountEquals(1)
        says("Take the heart from Tidelands").assertCountEquals(1)
        assertEquals(listOf("track b true", "track a false", "album al1 true"), told)
        assertEquals("a press on a row's heart is not a press on the row", emptyList<String>(), played)
        // The row itself still plays.
        compose.onNodeWithText("Song b").performClick()
        assertEquals(listOf("play 1"), played)
    }

    @Test fun aHeartPressedInOnePlaceShowsInEveryPlaceThatDrawsTheSong() {
        compose.mainClock.autoAdvance = false
        // The bar has the song that plays; the list under it has it too.
        compose.setContent {
            CompositionLocalProvider(LocalHearts provides hearts) {
                PhoneTheme {
                    androidx.compose.foundation.layout.Column {
                        MusicBar(NowPlaying(plain, playing = true, index = 0, count = 1), PlayerHands(), onOpen = {})
                        TrackCard(plain)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        says("Give Song b a heart").assertCountEquals(2)
        compose.onAllNodes(hasTestTag("heart") and hasContentDescription("Give Song b a heart"))[0].performClick()
        drawn()
        says("Take the heart from Song b").assertCountEquals(2)
        assertEquals(listOf("track b true"), told)
    }

    @Test fun thePlayerHasTheSongsHeartAndTheQueuesRowsHaveNone() {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalHearts provides hearts) { PhoneTheme { NowPlayingPage(NowPlaying(liked, playing = true, index = 0, count = 2), PlayerHands(), queue = PlayQueue.start(listOf(liked, plain), 0), onClose = {}) } } }
        compose.mainClock.advanceTimeBy(200)
        says("Take the heart from Song a").assertCountEquals(1)
        compose.onNode(hasTestTag("now-playing-queue")).performClick()
        drawn()
        compose.onAllNodes(hasTestTag("queue-row")).assertCountEquals(2)
        assertEquals("only the player's own, behind the queue: a queue's row has its handle and its menu", 1, compose.onAllNodes(hasTestTag("heart")).fetchSemanticsNodes().size)
    }

    @Test fun theAppsHeartsAreToldOfEveryAnswerItsMusicClientReads() {
        val app = tv.roxy.tv.RoxyApp.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        // A heart pressed and saved, then an answer asked for after it that says otherwise: the server's word is taken.
        repeat(3) { app.hearts.tick() }
        val first = app.api.music.tick()
        assertEquals("the client counts with the hearts' own count, not with one of its own", first + 1, app.hearts.tick())
        app.hearts.seen(0, "track", emptyList())
        assertEquals(true, app.api.music.rowsSeen != null)
    }

    @Test fun aPageDrawnWithNoHeartsToGoByDrawsNone() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { TrackCard(liked) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("heart")).assertCountEquals(0)
    }
}
