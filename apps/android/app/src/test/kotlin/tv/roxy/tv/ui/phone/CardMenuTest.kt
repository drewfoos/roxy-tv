package tv.roxy.tv.ui.phone

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.UserData
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetLayer
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A card's menu on the shows' side is the music's sheet (Drew 2026-12-17: "make the menu for
 * the cards more similar to the music menu in style"): the title's picture and name at its
 * head, a picture before every entry, and it rises from the screen's foot, where the thumb is
 * ("doesn't have to be in the middle every time if it doesn't make sense to be there").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class CardMenuTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @After fun signOut() = runBlocking { app.prefs.clearSession() }

    private val done = ArrayList<String>()
    private val act = CardActions(
        watch = { done += "watch" }, download = { done += "download" }, deleteDownload = { done += "delete" },
        retryDownload = { done += "retry" }, cancelDownload = { done += "cancel" },
        watchlist = { done += "watchlist $it" }, markWatched = { done += "watched $it" }, share = { done += "share" },
    )
    private val film = Item(id = "m1", type = "movie", title = "Your Name", year = 2016)
    private val episode = Item(id = "e1", type = "episode", title = "Pilot", seriesId = "s1", seriesTitle = "Frieren", seasonAired = 1, indexAired = 3)
    private val series = Item(id = "s1", type = "series", title = "Frieren", year = 2023, hasMedia = false) // as the server sends a show: its episodes hold the files
    private fun entry(state: DownloadState, done: Long = 0, total: Long = 0) =
        DownloadEntry(itemId = "x", sourceId = "src", item = film, titleId = "x", state = state, bytesDone = done, bytesTotal = total)
    private fun labels(a: SheetAsk) = a.entries.map { it.label }

    @Test fun aFilmsMenu() {
        val a = cardMenuAsk(film, "http://roxy/poster", download = null, seriesHas = 0, saved = false, act = act)
        assertEquals(listOf("Watch now", "Download", "Add to Watchlist", "Mark as watched", "Share"), labels(a))
        assertEquals("Your Name" to "Movie  ·  2016", a.title to a.subtitle)
        assertEquals("its poster at the head", "http://roxy/poster", a.image)
        assertTrue("risen from the foot", a.atFoot)
        assertTrue("a poster, not a wide still", !a.imageWide)
        assertTrue("a picture before every entry", a.entries.all { it.icon != null })
        a.entries.forEach { it.onSelect() }
        assertEquals(listOf("watch", "download", "watchlist true", "watched true", "share"), done)
    }

    @Test fun anEpisodesMenuSavesItsShowAndKnowsItsDownload() {
        val a = cardMenuAsk(episode.copy(userData = UserData(played = true)), "http://roxy/still", entry(DownloadState.Done), seriesHas = 0, saved = true, act = act)
        assertEquals(listOf("Watch now", "Delete download", "Remove from Watchlist", "Mark as unwatched", "Share"), labels(a))
        assertEquals("its show, then which episode", "Frieren" to "S01E03  ·  Pilot", a.title to a.subtitle)
        assertTrue("an episode's still is wide", a.imageWide)
        a.entries[1].onSelect()
        a.entries[2].onSelect()
        assertEquals(listOf("delete", "watchlist false"), done)
        assertEquals(listOf("Retry download"), labels(cardMenuAsk(episode, null, entry(DownloadState.Failed), 0, false, act)).filter { "download" in it.lowercase() })
        val going = cardMenuAsk(episode, null, entry(DownloadState.Downloading, done = 40, total = 100), 0, false, act).entries.first { it.label == "Cancel download" }
        assertEquals("40%", going.detail)
    }

    @Test fun aShowsMenu() {
        assertEquals(
            listOf("Watch now", "Download remaining episodes", "Add to Watchlist", "Mark all as watched", "Mark all as unwatched", "Share"),
            labels(cardMenuAsk(series, null, download = null, seriesHas = 3, saved = false, act = act)),
        )
        assertEquals("Download all episodes", labels(cardMenuAsk(series, null, null, seriesHas = 0, saved = false, act = act))[1])
        assertEquals("Series  ·  2023", cardMenuAsk(series, null, null, 0, false, act).subtitle)
    }

    // Deleting is asked once more, the music's way: the second press waits a moment.
    @Test fun deletingADownloadIsAskedAgain() {
        var deleted = 0
        val a = deleteAsk("Frieren S01E03") { deleted++ }
        assertEquals(listOf("Delete from this phone", "Keep it"), labels(a))
        assertTrue(a.entries[0].danger && a.entries[0].second)
        a.entries[1].onSelect()
        assertEquals(0, deleted)
        a.entries[0].onSelect()
        assertEquals(1, deleted)
    }

    @Test fun aCardsThreeDotsShowTheSheet() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://roxy.example", token = "t", profileId = "p1")) }
        val sheet = SheetHost()
        val known = film.copy(userData = UserData(isFavorite = true))
        compose.setContent { RoxyTheme { CompositionLocalProvider(LocalSheet provides sheet) { TitleCard(known, app.api, width = 150.dp) {} } } }
        compose.onNodeWithTag("card-menu").performClick()
        compose.waitUntil(5_000) { sheet.ask != null }
        val a = sheet.ask!!
        assertEquals("Your Name", a.title)
        assertTrue("saved already: it offers to remove it", "Remove from Watchlist" in labels(a))
        assertTrue(a.atFoot)
    }

    @Test fun aSheetRisesFromTheFootOnlyWhenAsked() {
        val sheet = SheetHost()
        compose.setContent { RoxyTheme { tv.roxy.tv.ui.phone.music.MusicColors { SheetLayer(sheet) } } }
        sheet.show(SheetAsk("A song", entries = listOf(SheetEntry("Play") {})))
        compose.waitForIdle()
        assertEquals("the music's menus stand in the middle", 0, compose.onAllNodes(hasTestTag("sheet-at-foot")).fetchSemanticsNodes().size)
        sheet.show(SheetAsk("A film", entries = listOf(SheetEntry("Watch now") {}), atFoot = true))
        compose.waitForIdle()
        val window = compose.onNodeWithTag("sheet-at-foot").fetchSemanticsNode().boundsInRoot
        val screen = compose.onNodeWithTag("music-sheet").fetchSemanticsNode().boundsInRoot
        assertEquals("its foot is the screen's", screen.bottom, window.bottom, 2f)
    }
}
