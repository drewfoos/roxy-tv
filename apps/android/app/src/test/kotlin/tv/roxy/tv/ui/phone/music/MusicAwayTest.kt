package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicActions
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptGroup
import tv.roxy.tv.music.KeptGroups
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptLibrary
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptSongs
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.groupKey
import tv.roxy.tv.music.GROUP_PLAYLIST
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * The music side with the server away (offline audit 2026-12-20, OM-2): its pages are made
 * of what is kept on the phone, with a line that says so, and offer nothing that needs the
 * server; a page with nothing kept for it is the music's own offline page, never the shows'
 * page with its way to the video downloads. (The library itself: KeptLibraryTest.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MusicAwayTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, title: String, albumId: String = "al1", album: String = "Tidelands", track: Int = 1) =
        MusicTrack(id = id, title = title, artist = "Kite", artistId = "ar-kite", albumId = albumId, album = album, track = track, durationMs = 180_000, size = 1_000)

    private val blue = song("t1", "Blue Hour", track = 2)
    private val salt = song("t2", "Saltwater", track = 1)
    private val zero = song("t4", "Zero", albumId = "al2", album = "Northern Line")

    private val index = KeptIndex(
        mapOf(
            "t1" to KeptSong(blue, setOf(KEPT_ALONE, "playlist:pl1"), KeptState.Kept, addedAt = 3),
            "t2" to KeptSong(salt, setOf("playlist:pl1"), KeptState.Kept, addedAt = 2),
            "t4" to KeptSong(zero, setOf(KEPT_ALONE), KeptState.Kept, addedAt = 1),
        ),
    )
    private val flight = KeptGroup(groupKey(GROUP_PLAYLIST, "pl1"), "Flight", profile = "p1", order = listOf("t2", "t1"))
    private val library = KeptLibrary(index, listOf(flight), "p1")

    private val kept by lazy { KeptSongs(folder.root, scope, fetch = { _, to, _ -> to.writeText("x") }) }
    private val groups by lazy { KeptGroups(folder.root, kept, scope, read = { null }, track = { null }, profile = { "p1" }, io = Dispatchers.Unconfined) }
    private val sheet = SheetHost()
    private val toast = ToastHost()
    private val actions = object : MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = emptyList()
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id)
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }
    private val menus by lazy { MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), actions, scope, kept = kept, groups = groups) }

    private fun page(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus, LocalSheet provides sheet, LocalToast provides toast, LocalOpenKept provides {}, LocalKeptIds provides index.songs.keys) { PhoneTheme { content() } } }
        compose.waitForIdle()
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun anAlbumAwayIsWhatOfItIsOnThePhoneAndSaysSo() {
        page { MusicAlbumBody(Read.Ready(library.album("al1")!!), 0.dp, onPhone = true) }
        assertTrue("the line that says the page is what is on the phone", has("music-away-note"))
        assertEquals(1, compose.onAllNodesWithText("Saltwater").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("Blue Hour").fetchSemanticsNodes().size)
        assertTrue("not kept from a page made of what is kept", !has("page-keep"))
    }

    @Test fun aPlaylistAwayOffersNothingThatNeedsTheServer() {
        page { MusicPlaylistBody(Read.Ready(library.playlist("pl1")!!), 0.dp, onPhone = true) }
        assertTrue(has("music-away-note"))
        assertTrue(!has("page-keep"))
        compose.onNodeWithTag("page-more").performClick()
        compose.waitForIdle()
        val offered = sheet.ask!!.entries.map { it.label }
        assertTrue("no Rename or Delete away: $offered", "Rename" !in offered && "Delete" !in offered)
    }

    @Test fun thePlaylistsTabAwayListsTheKeptPlaylists() {
        page { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = library.playlists)), 0.dp, readList = { emptyList() }, onPhone = true) }
        assertTrue(has("music-away-note"))
        assertEquals(1, compose.onAllNodesWithText("Flight").fetchSemanticsNodes().size)
        for (t in listOf("playlist-new", "playlists-keep", "playlist-history")) assertTrue("$t needs the server", !has(t))
    }

    @Test fun theLibraryAwayIsWhatIsOnThePhone() {
        page { MusicLibraryBody(LibrarySection.Songs, library.songs(), library.albums, library.artists, library.genres, onPhone = true) }
        assertTrue(has("music-away-note"))
        compose.onAllNodes(hasTestTag("library-songs")).assertCountEquals(1)
        assertEquals(1, compose.onAllNodesWithText("Zero").fetchSemanticsNodes().size)
    }

    @Test fun homeAwayIsMadeOfWhatIsKept() {
        page { MusicHomeBody(MusicHomeState.Failed("Can't reach Roxy"), 0.dp, onPhone = library) }
        assertTrue(has("music-home-away"))
        assertTrue(has("music-away-note"))
        assertTrue("the songs kept last", has("away-recent"))
        assertTrue("the kept playlists", has("away-playlists"))
        assertTrue("everything at a press", has("away-shuffle"))
        assertTrue("never the shows' offline page", compose.onAllNodes(hasText("Go to Downloads")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun thePageForNothingKeptIsTheMusicsOwn() {
        page { MusicAwayBody(tv.roxy.tv.data.Link.NoNetwork, kept = 3, onRetry = false to {}, open = {}) }
        compose.onNodeWithTag("music-away-title").assertExists()
        assertTrue(compose.onAllNodes(hasText("You're offline")).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the way to what is on the phone", has("music-away-kept"))
        assertTrue(compose.onAllNodes(hasText("Go to Downloads")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("Episodes and movies you download play without it.", substring = true)).fetchSemanticsNodes().isEmpty())
    }
}
