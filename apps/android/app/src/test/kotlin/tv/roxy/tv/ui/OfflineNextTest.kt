package tv.roxy.tv.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.player.NextCard
import tv.roxy.tv.player.NextEpisodeCard

/**
 * Offline audit OV-11 (2026-12-20): away from the server the next episode is the next one on
 * the phone, so with E2 and E4 downloaded, E2 was followed by E4 and the card said only "Next
 * episode". The episodes passed over are named: on the card, and as the next one starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class OfflineNextTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val app = RoxyApp.get(context)
    private val show = Item(id = "show", type = "series", title = "Show")
    private fun ep(n: Int, season: Int = 1) = Item(id = "e$n", type = "episode", title = "Episode $n", seriesId = "show", seasonAired = season, indexAired = n, hasMedia = true,
        mediaSources = listOf(Item.Source(id = "src$n", container = "mkv", size = 1_000, isPrimary = true)))

    @After fun stop() {
        app.downloads.deleteAll()
        runBlocking { app.prefs.clearSession() }
    }

    private fun onThePhone(vararg eps: Item) {
        // A server nobody answers at: away.
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "drew")) }
        app.downloads.enqueue(eps.toList(), show, "Season 1")
        for (e in eps) {
            app.downloads.update(e.id) { it.copy(state = DownloadState.Done, bytesDone = 1_000, bytesTotal = 1_000) }
            app.downloads.videoFile(app.downloads.entry(e.id)!!).apply { parentFile?.mkdirs(); writeBytes(ByteArray(1_000)) }
        }
    }

    @Test fun awayTheNextDownloadNamesTheEpisodesItPassesOver() {
        onThePhone(ep(2), ep(4))
        val next = runBlocking { nextEpisodeLookup(context, "e2").getOrThrow() }!!
        assertEquals("e4", next.item.id)
        assertEquals("S1 E3 isn't on this phone", skippedWords(next.skipped))
    }

    @Test fun nothingIsSaidWhenNothingWasPassedOver() {
        onThePhone(ep(2), ep(3))
        val next = runBlocking { nextEpisodeLookup(context, "e2").getOrThrow() }!!
        assertEquals("e3", next.item.id)
        assertNull(skippedWords(next.skipped))
    }

    @Test fun whatIsPassedOverIsCountedFromNumbersInOneSeason() {
        val onPhone = listOf(ep(2), ep(6))
        assertEquals(listOf(3, 4, 5), skippedOver(ep(2), ep(6), onPhone).map { it.indexAired })
        assertEquals("3 episodes before it aren't on this phone", skippedWords(skippedOver(ep(2), ep(6), onPhone)))
        assertEquals("S1 E3 and E4 aren't on this phone", skippedWords(skippedOver(ep(2), ep(5), onPhone)))
        assertEquals("into another season nothing is known of the gap", emptyList<Item>(), skippedOver(ep(12), ep(1, season = 2), onPhone))
        assertEquals("a special is no gap", emptyList<Item>(), skippedOver(ep(2, season = 0), ep(4, season = 0), onPhone))
    }

    @Test fun theCardSaysWhatWasPassedOver() {
        compose.setContent { NextEpisodeCard(NextCard("S01E04  Episode 4", null, 8, note = "S1 E3 isn't on this phone"), onPlayNow = {}, onDismiss = {}, compact = true) }
        compose.onNodeWithText("S1 E3 isn't on this phone").assertExists()
    }

    @Test fun theTvsCardSaysItToo() {
        compose.setContent { NextEpisodeCard(NextCard("S01E04  Episode 4", null, 8, note = "S1 E3 isn't on this phone"), onPlayNow = {}, onDismiss = {}) }
        compose.onNodeWithText("S1 E3 isn't on this phone").assertExists()
    }
}
