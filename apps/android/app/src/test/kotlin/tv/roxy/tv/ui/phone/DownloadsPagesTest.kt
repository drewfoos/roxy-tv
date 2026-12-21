package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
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
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.data.downloads.DownloadedTitle
import tv.roxy.tv.data.downloads.TitleSnapshot
import tv.roxy.tv.data.downloads.formatBytes
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.SheetHost
import tv.roxy.tv.ui.phone.music.SheetLayer
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * The Downloads pages as the offline audit asked them to manage what is on the phone
 * (2026-12-20, OV-9 and OV-10): "Delete watched" with the room it frees, several chosen at
 * once with a press held down, Pause all and Resume all, the room left once the queue is in,
 * and a show's page that marks only what is not done (no big blue check on every row).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2000dp-port-xxhdpi")
class DownloadsPagesTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private val mb = 1L shl 20

    private fun ep(show: String, name: String, n: Int, watched: Boolean = false, state: DownloadState = DownloadState.Done, size: Long = 300 * mb, done: Long = size) = DownloadEntry(
        itemId = "$show-e$n", sourceId = "src", titleId = show, seasonNumber = 1, state = state, bytesTotal = size, bytesDone = if (state == DownloadState.Done) size else done,
        item = Item(id = "$show-e$n", type = "episode", title = "Episode $n", seriesId = show, seriesTitle = name, seasonAired = 1, indexAired = n, runtimeMs = 1_440_000, userData = UserData(played = watched)),
    )
    private fun film(id: String, name: String, watched: Boolean = false, size: Long = 1_900 * mb) = DownloadEntry(
        itemId = id, sourceId = "src", titleId = id, state = DownloadState.Done, bytesTotal = size, bytesDone = size,
        item = Item(id = id, type = "movie", title = name, year = 2019, runtimeMs = 5_400_000, userData = UserData(played = watched)),
    )

    private fun index(entries: List<DownloadEntry>) {
        val titles = entries.associate { e ->
            e.titleId to TitleSnapshot(if (e.item.isMovie) e.item else Item(id = e.titleId, type = "series", title = e.item.seriesTitle ?: e.titleId))
        }
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>).value = DownloadIndex(entries = entries.associateBy { it.itemId }, titles = titles)
    }

    @After fun clean() = index(emptyList())

    private fun ids() = app.downloads.index.value.entries.keys

    /** The page as the shell draws it: with the side's sheet over it. */
    private fun page(content: @androidx.compose.runtime.Composable () -> Unit) {
        val sheet = SheetHost()
        compose.setContent { RoxyTheme { CompositionLocalProvider(LocalSheet provides sheet) { Box { content(); SheetLayer(sheet) } } } }
        compose.waitForIdle()
    }

    @Test fun whatThePagesSayAndCount() {
        val all = listOf(ep("kono", "KonoSuba", 1, watched = true), ep("kono", "KonoSuba", 2), ep("kono", "KonoSuba", 3, state = DownloadState.Downloading, done = 100 * mb), film("girl", "Rascal", watched = true))
        assertEquals("what is watched and here", listOf("kono-e1", "girl"), watchedOnThePhone(all).map { it.itemId })
        assertEquals("the room they take now", 300 * mb + 300 * mb + 100 * mb + 1_900 * mb, roomOf(all))
        assertEquals("what the queue still needs", 200 * mb, stillToCome(all))
        assertEquals("the room once it is in", 800 * mb, freeAfterQueue(1_000 * mb, all))
        assertEquals("1 episode and 1 movie", downloadsCounted(watchedOnThePhone(all)))
        val titles = listOf(DownloadedTitle("kono", Item(id = "kono", type = "series", title = "KonoSuba"), all.take(3)), DownloadedTitle("girl", all[3].item, listOf(all[3])))
        assertEquals("1 show  ·  1 movie  ·  ${formatBytes(roomOf(all))}\n1 downloading", downloadsSays(titles))
        assertEquals("1 downloading  ·  33%", titleState(all.take(3)))
        assertEquals("every one here: nothing to say", null, titleState(all.take(2)))
    }

    @Test fun deleteWatchedTakesTheWatchedOnesAndSaysTheRoom() {
        index(listOf(ep("kono", "KonoSuba", 1, watched = true), ep("kono", "KonoSuba", 2, watched = true), ep("kono", "KonoSuba", 3), film("girl", "Rascal Does Not Dream", watched = true), ep("dress", "My Dress-Up Darling", 1)))
        page { PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        compose.onNode(hasTestTag("delete-watched") and hasText("2 episodes and 1 movie watched  ·  ${formatBytes(2_500 * mb)} to free")).performClick()
        compose.onNode(hasText("2 episodes and 1 movie you have watched (${formatBytes(2_500 * mb)}) will be removed from this phone.")).assertExists()
        compose.onNode(hasText("Delete")).performClick()
        compose.waitForIdle()
        assertEquals(setOf("kono-e3", "dress-e1"), ids())
        assertEquals("nothing watched is left to offer", 0, compose.onAllNodes(hasTestTag("delete-watched")).fetchSemanticsNodes().size)
    }

    @Test fun aPressHeldDownChoosesSeveralToDelete() {
        index(listOf(ep("kono", "KonoSuba", 1), ep("kono", "KonoSuba", 2), ep("dress", "My Dress-Up Darling", 1), film("girl", "Rascal Does Not Dream")))
        var opened: String? = null
        page { PhoneDownloads(onBack = {}, onOpenTitle = { opened = it }, onBrowse = {}) }
        compose.onNode(hasTestTag("download-title") and hasText("KonoSuba")).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("downloads-choosing").assertExists()
        // While choosing, a press chooses (it does not open the show).
        compose.onNode(hasTestTag("download-title") and hasText("My Dress-Up Darling")).performClick()
        compose.waitForIdle()
        assertEquals(null, opened)
        compose.onNode(hasTestTag("downloads-chosen") and hasText("2 chosen  ·  ${formatBytes(900 * mb)}")).assertExists()
        compose.onNodeWithTag("chosen-delete").performClick()
        compose.onNode(hasText("Delete") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        compose.waitForIdle()
        assertEquals("the two shows went, the movie stays", setOf("girl"), ids())
        assertEquals("and the choosing ends", 0, compose.onAllNodes(hasTestTag("downloads-choosing")).fetchSemanticsNodes().size)
    }

    @Test fun choosingFromThePagesMenuGoesOnWhileADownloadMoves() {
        index(listOf(ep("kono", "KonoSuba", 1, state = DownloadState.Downloading, done = 100 * mb), ep("dress", "My Dress-Up Darling", 1)))
        page { PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        compose.onNodeWithTag("downloads-more").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("sheet-entry") and hasText("Choose several")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("downloads-chosen") and hasText("Choose what to delete")).assertExists()
        // The download moves on: the list of titles is another one at every tick.
        app.downloads.update("kono-e1") { it.copy(bytesDone = 200 * mb) }
        compose.waitForIdle()
        compose.onNodeWithTag("downloads-choosing").assertExists()
        compose.onNode(hasTestTag("download-title") and hasText("My Dress-Up Darling")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("downloads-chosen") and hasText("1 chosen  ·  ${formatBytes(300 * mb)}")).assertExists()
    }

    @Test fun pauseAllAndResumeAll() {
        index(listOf(ep("kono", "KonoSuba", 1, state = DownloadState.Downloading, done = 100 * mb), ep("kono", "KonoSuba", 2, state = DownloadState.Queued, done = 0), ep("dress", "My Dress-Up Darling", 1)))
        page { PhoneDownloads(onBack = {}, onOpenTitle = {}, onBrowse = {}) }
        // The room the queue still needs is said (how much is left once it is in, or that it will not fit: freeAfterQueue).
        compose.onNodeWithTag("downloads-after-queue").assertExists()
        compose.onNodeWithTag("downloads-pause-all").performClick()
        compose.waitForIdle()
        assertEquals(listOf(DownloadState.Paused, DownloadState.Paused), listOf("kono-e1", "kono-e2").map { app.downloads.entry(it)?.state })
        assertEquals("the one that was here is as it was", DownloadState.Done, app.downloads.entry("dress-e1")?.state)
        compose.onNodeWithTag("downloads-resume-all").performClick()
        compose.waitForIdle()
        assertEquals(listOf(DownloadState.Queued, DownloadState.Queued), listOf("kono-e1", "kono-e2").map { app.downloads.entry(it)?.state })
    }

    @Test fun aShowsPageMarksOnlyWhatIsNotDone() {
        index(listOf(ep("kono", "KonoSuba", 1, watched = true), ep("kono", "KonoSuba", 2), ep("kono", "KonoSuba", 3, state = DownloadState.Downloading, done = 120 * mb)))
        page { PhoneDownloadedTitle("kono", onBack = {}) }
        // Offline audit OV-10: every row ended in the same big blue "downloaded" check, beside the small white "watched" one.
        assertEquals("no 'downloaded' mark on a page where everything is downloaded", 0, compose.onAllNodes(hasContentDescription("Downloaded"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(3, compose.onAllNodes(hasTestTag("download-episode")).fetchSemanticsNodes().size)
        val said = compose.onAllNodes(hasTestTag("download-episode-state"), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("only the one coming in says how it stands", 1, said.size)
        compose.onNode(hasTestTag("download-episode-state") and hasText("Downloading  ·  40%"), useUnmergedTree = true).assertExists()
        // Its own Delete watched, with the room.
        compose.onNode(hasTestTag("title-delete-watched") and hasText("1 episode watched  ·  ${formatBytes(300 * mb)} to free")).performClick()
        compose.onNode(hasText("Delete")).performClick()
        compose.waitForIdle()
        assertEquals(setOf("kono-e2", "kono-e3"), ids())
    }

    @Test fun anEpisodesMenuRisesInTheSheetAndDeletesIt() {
        index(listOf(ep("kono", "KonoSuba", 1), ep("kono", "KonoSuba", 2)))
        page { PhoneDownloadedTitle("kono", onBack = {}) }
        compose.onNode(hasTestTag("episode-more") and hasContentDescription("More for 2. Episode 2")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("sheet-entry") and hasText("Delete download")).performClick()
        compose.onNode(hasText("Delete")).performClick()
        compose.waitForIdle()
        assertEquals(setOf("kono-e1"), ids())
        assertTrue(compose.onAllNodes(hasTestTag("music-sheet")).fetchSemanticsNodes().isEmpty())
    }
}
