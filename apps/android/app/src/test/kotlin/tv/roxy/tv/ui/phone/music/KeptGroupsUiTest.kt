package tv.roxy.tv.ui.phone.music

import androidx.compose.material.icons.outlined.Close
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.MusicActions
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.music.GroupRead
import tv.roxy.tv.music.KeptGroups
import tv.roxy.tv.music.KeptSongs
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * Keeping a whole album, playlist or the liked songs, as the pages have it: the keep
 * button and how it stands, the question before a big batch and before letting go, the
 * Playlists tab's way to keep several, the groups on the page of what is on the phone, and
 * a playlist kept from a menu following an edit made in the app. (The store: KeptGroupsTest.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class KeptGroupsUiTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, size: Long = 1_000) = MusicTrack(id = id, title = "Song $id", artist = "Kite", artistId = "ar2", albumId = "al1", durationMs = 180_000, size = size)
    private val three = listOf(song("a"), song("b"), song("c"))

    /** A fetch that waits here on the song named, until let go. */
    private var holdOn: String? = null
    /** A song the server will not send. */
    private var failOn: String? = null
    private val held = CompletableDeferred<Unit>()
    private val kept by lazy {
        KeptSongs(folder.root, scope, fetch = { t, to, progress ->
            to.writeText("x")
            progress(1)
            if (t.id == holdOn) held.await()
            if (t.id == failOn) throw java.io.IOException("the server went away")
            to.writeText("x".repeat(t.size.toInt()))
        })
    }

    /** What the server has of each group. */
    private val server = HashMap<String, List<MusicTrack>>()
    private val groups by lazy {
        KeptGroups(
            folder.root, kept, scope, read = { key -> server[key]?.let { GroupRead("The $key", emptyList(), it) } },
            track = { id -> server.values.flatten().firstOrNull { it.id == id } }, profile = { "p1" }, io = Dispatchers.Unconfined,
        )
    }
    private val toast = ToastHost()
    private val sheet = SheetHost()
    private val actions = object : MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = listOf(MusicPlaylist(id = "pl1", name = "Late drives"))
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>): MusicPlaylist {
            server["playlist:$id"] = server["playlist:$id"].orEmpty() + trackIds.map { song(it) }
            return MusicPlaylist(id = id)
        }
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }
    private val menus by lazy { MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), actions, scope, kept = kept, groups = groups) }

    private fun drawn() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(200)
    }

    private fun page(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus, LocalSheet provides sheet, LocalToast provides toast) { PhoneTheme { content() } } }
        drawn()
    }

    private fun album(tracks: List<MusicTrack>) = Read.Ready(AlbumDetail(MusicAlbum(id = "al1", title = "Tidelands", artist = "Kite"), tracks))
    private fun choose(label: String) = sheet.ask!!.entries.first { it.label == label }.onSelect()
    private fun here() = kept.index.value.kept.map { it.track.id }.toSet()
    private fun says(words: String) = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription, listOf(words))

    @Test fun anAlbumsKeepButtonKeepsItWholeAndAsksBeforeLettingItGo() {
        page { MusicAlbumBody(album(three), bottomInset = 0.dp) }
        compose.onNode(hasTestTag("page-keep") and says("Keep on the phone")).performClick()
        drawn()
        assertEquals(setOf("a", "b", "c"), here())
        assertEquals("Keeping 3 songs, about 2 KB on the phone", toast.said?.second)
        assertEquals("written down whole, with its name", "Tidelands", groups.records.value["album:al1"]?.title)
        compose.onNode(hasTestTag("page-keep") and says("On this phone")).assertExists()
        compose.onNode(hasTestTag("page-kept") and hasText("On this phone")).assertExists()
        // Kept: a press asks first, and only the answer lets it go.
        compose.onNodeWithTag("page-keep").performClick()
        assertEquals("Remove Tidelands from the phone?", sheet.ask?.title)
        assertEquals(setOf("a", "b", "c"), here())
        choose("Remove from the phone")
        drawn()
        assertEquals(emptySet<String>(), here())
        assertFalse(groups.isKept("album:al1"))
        compose.onNode(hasTestTag("page-keep") and says("Keep on the phone")).assertExists()
    }

    @Test fun aBigBatchSaysHowManySongsAndHowMuchRoomBeforeAnythingIsFetched() {
        val forty = (1..40).map { song("s$it", size = 10L * 1024 * 1024) }
        page { MusicAlbumBody(album(forty), bottomInset = 0.dp) }
        compose.onNodeWithTag("page-keep").performClick()
        assertEquals("Keep Tidelands on the phone?", sheet.ask?.title)
        assertEquals("40 songs, about 400 MB to fetch. Songs added to it later are fetched too.", sheet.ask?.note)
        assertTrue("nothing yet", kept.index.value.songs.isEmpty())
        assertEquals("saying no is a cross, not a tick", androidx.compose.material.icons.Icons.Outlined.Close, sheet.ask!!.entries.first { it.label == "Not now" }.icon)
        choose("Not now")
        assertTrue(kept.index.value.songs.isEmpty())
        compose.onNodeWithTag("page-keep").performClick()
        choose("Keep them")
        assertEquals(40, here().size)
        // Big: more than 25 songs new to the phone, or more than 300 MB of them.
        assertEquals(listOf(false, true, true), listOf(bigBatch(25, 300L * 1024 * 1024), bigBatch(26, 0), bigBatch(1, 300L * 1024 * 1024 + 1)))
    }

    @Test fun whileItComesTheButtonIsARingOfHowManyAreHere() {
        holdOn = "b"
        page { MusicAlbumBody(album(three), bottomInset = 0.dp) }
        compose.onNodeWithTag("page-keep").performClick()
        drawn()
        compose.onNode(hasTestTag("page-keep") and says("Keeping on the phone: 1 of 3")).assertExists()
        compose.onAllNodes(hasTestTag("keep-ring"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("page-kept") and hasText("Keeping 1 of 3 on this phone")).assertExists()
        // A press while it comes asks too, and says how far it is.
        compose.onNodeWithTag("page-keep").performClick()
        assertEquals("1 of 3 songs are here and the rest are on their way. They go from the phone, unless kept otherwise.", sheet.ask?.note)
        sheet.close()
        held.complete(Unit)
        drawn()
        compose.onAllNodes(hasTestTag("keep-ring"), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("keep-done"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun aGroupWithASongThatCouldNotBeKeptIsNotShownAsWhole() {
        failOn = "c"
        page { MusicAlbumBody(album(three), bottomInset = 0.dp) }
        compose.onNodeWithTag("page-keep").performClick()
        drawn()
        compose.onNode(hasTestTag("page-keep") and says("On this phone: 2 of 3")).assertExists()
        compose.onAllNodes(hasTestTag("keep-ring"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("page-kept") and hasText("2 of 3 on this phone")).assertExists()
    }

    @Test fun theLikedSongsHaveTheButtonToo() {
        page { MusicLikedBody(Read.Ready(three), bottomInset = 0.dp) }
        compose.onNodeWithTag("page-keep").performClick()
        assertTrue(groups.isKept("liked:p1"))
        assertEquals(setOf("a", "b", "c"), here())
    }

    @Test fun thePlaylistsTabKeepsEveryPlaylistAtOnceAfterSayingHowMuch() {
        val lists = listOf(MusicPlaylist(id = "pl1", name = "Late drives", trackCount = 2), MusicPlaylist(id = "pl2", name = "Sunday", trackCount = 30))
        val songsOf = mapOf("pl1" to listOf(song("a"), song("b")), "pl2" to (1..30).map { song("s$it") })
        page { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = lists)), bottomInset = 0.dp, readList = { songsOf.getValue(it.id) }) }
        compose.onNodeWithTag("playlists-keep").performClick()
        assertEquals(listOf("Keep every playlist", "Late drives", "Sunday"), sheet.ask!!.entries.map { it.label })
        // One ticked: kept at once (small), and the list is there again to tick the next.
        choose("Late drives")
        assertEquals(setOf("a", "b"), here())
        assertEquals("Keep playlists on the phone", sheet.ask?.title)
        assertEquals("the rest only", listOf("Keep every playlist" to "1 playlist, and new ones"), sheet.ask!!.entries.take(1).map { it.label to it.detail })
        choose("Keep every playlist")
        assertEquals("Keep 1 playlist on the phone?", sheet.ask?.title)
        assertEquals("30 songs, about 29 KB to fetch. Songs added to them later are fetched too, and playlists made later.", sheet.ask?.note)
        choose("Keep them all")
        assertEquals(32, here().size)
        assertTrue(groups.isKept("playlist:pl2"))
        assertTrue("and those made later", groups.takesEveryPlaylist())
        // The same place now says so, and turns it off (what is kept stays).
        compose.onNodeWithTag("playlists-keep").performClick()
        assertEquals("New playlists are kept too", sheet.ask!!.entries[0].label)
        choose("New playlists are kept too")
        assertFalse(groups.takesEveryPlaylist())
        assertEquals(32, here().size)
        drawn()
        compose.onAllNodes(hasTestTag("list-kept"), useUnmergedTree = true).assertCountEquals(2)
    }

    private val lists = listOf(MusicPlaylist(id = "pl1", name = "Late drives", trackCount = 3), MusicPlaylist(id = "pl2", name = "Sunday", trackCount = 40), MusicPlaylist(id = "pl3", name = "Nothing yet", trackCount = 0))
    private fun row(says: String) = compose.onNode(hasTestTag("list-keep") and says(says))

    // "So you can easily download a playlist and not have to open it, and remove it by clicking the check" (the owner, 2026-12-27).
    @Test fun aPlaylistIsKeptAndLetGoFromItsRow() {
        val read = CompletableDeferred<List<MusicTrack>>()
        var asked = 0
        var opened = 0
        holdOn = "b"
        page { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = lists)), bottomInset = 0.dp, onOpenPlaylist = { opened++ }, readList = { asked++; read.await() }) }
        compose.onAllNodes(hasTestTag("list-not-kept"), useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodes(hasTestTag("list-keep")).assertCountEquals(2) // An empty list has nothing to keep.
        row("Keep Late drives on the phone").performClick()
        drawn()
        // Its songs are being read: the row says so, and a second press is not a second batch.
        compose.onAllNodes(hasTestTag("list-reading"), useUnmergedTree = true).assertCountEquals(1)
        row("Reading Late drives").performClick()
        assertEquals(1, asked)
        read.complete(three)
        drawn()
        compose.onAllNodes(hasTestTag("list-reading"), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("list-keeping"), useUnmergedTree = true).assertCountEquals(1)
        row("Keeping Late drives on the phone: 1 of 3").assertExists()
        held.complete(Unit)
        drawn()
        compose.onAllNodes(hasTestTag("list-kept"), useUnmergedTree = true).assertCountEquals(1)
        assertEquals(setOf("a", "b", "c"), here())
        assertEquals("written down with its name", "Late drives", groups.records.value["playlist:pl1"]?.title)
        // The check mark: asked first, and only the answer lets it go.
        row("Late drives is on this phone").performClick()
        assertEquals("Remove Late drives from the phone?", sheet.ask?.title)
        assertEquals(setOf("a", "b", "c"), here())
        choose("Remove from the phone")
        drawn()
        assertEquals(emptySet<String>(), here())
        row("Keep Late drives on the phone").assertExists()
        assertEquals("none of it opened the list", 0, opened)
    }

    @Test fun aLongPlaylistIsAskedAboutFirstAndOneThatCannotBeReadIsSaidAndCanBeTriedAgain() {
        var fails = true
        page { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = lists)), bottomInset = 0.dp, readList = { if (fails) throw java.io.IOException("timeout") else (1..40).map { song("s$it") } }) }
        row("Keep Sunday on the phone").performClick()
        drawn()
        assertEquals("That could not be read from the server", toast.said?.second)
        fails = false
        row("Keep Sunday on the phone").performClick()
        drawn()
        assertEquals("Keep Sunday on the phone?", sheet.ask?.title)
        assertEquals("nothing before it is answered", emptySet<String>(), here())
        choose("Keep them")
        drawn()
        assertEquals(40, here().size)
    }

    @Test fun withTheServerAwayOnlyWhatIsKeptHasAButtonAndItCanBeLetGo() {
        groups.keep("playlist:pl1", "Late drives", emptyList(), three)
        page { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = lists)), bottomInset = 0.dp, readList = { throw java.io.IOException("away") }, onPhone = true) }
        compose.onAllNodes(hasTestTag("list-keep")).assertCountEquals(1)
        row("Late drives is on this phone").performClick()
        choose("Remove from the phone")
        assertEquals(emptySet<String>(), here())
    }

    @Test fun theKeptPagesHeadSaysHowManySongsHowLongAndHowMuchRoom() {
        val big = listOf(song("a", size = 10L * 1024 * 1024), song("b", size = 10L * 1024 * 1024))
        kept.keep(big)
        assertEquals("2 songs  ·  6 min  ·  20 MB", keptSays(kept.index.value))
    }

    @Test fun theKeptPageShowsEachGroupWithHowFarItIsAndLetsItGoWhole() {
        holdOn = "c"
        groups.keep("album:al1", "Tidelands", emptyList(), three)
        var letGo: String? = null
        var opened: String? = null
        page { MusicKeptBody(kept.index.value, bottomInset = 0.dp, groups = groups.list(), onOpenGroup = { opened = it.key }, onLetGoGroup = { letGo = it.key }) }
        compose.onNode(hasTestTag("kept-group-says") and hasText("Album  ·  2 of 3 songs  ·  1 KB of 2 KB"), useUnmergedTree = true).assertExists()
        compose.onAllNodes(hasTestTag("kept-group-ring"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("kept-group-remove").performClick()
        assertEquals("album:al1", letGo)
        compose.onNodeWithTag("kept-group").performClick()
        assertEquals("album:al1", opened)
    }

    @Test fun aPlaylistKeptFromAMenuFollowsASongAddedInTheApp() {
        server["playlist:pl1"] = listOf(song("a"))
        menus.songsOf("Late drives", null, PlayedFrom.playlist("pl1"), play = false) { server.getValue("playlist:pl1") }.entries.first { it.label == "Keep on the phone" }.onSelect()
        assertEquals(setOf("a"), here())
        assertEquals("Late drives", groups.records.value["playlist:pl1"]?.title)
        // A song's menu: Add to playlist… → Late drives. The kept playlist fetches it.
        menus.song(song("z")).entries.first { it.label == "Add to playlist…" }.onSelect()
        choose("Late drives")
        assertEquals(setOf("a", "z"), here())
        // Its menu now lets it go, after asking.
        menus.songsOf("Late drives", null, PlayedFrom.playlist("pl1"), play = false) { emptyList() }.entries.first { it.label == "Remove from the phone" }.onSelect()
        assertEquals("Remove Late drives from the phone?", sheet.ask?.title)
        choose("Remove from the phone")
        assertEquals(emptySet<String>(), here())
        assertNull(groups.records.value["playlist:pl1"])
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi") fun theKeepButtonFitsANarrowPhoneAndTheLesserButtonsGiveWayToIt() {
        assertEquals(listOf(2, 1, 1, 0), listOf(394, 393, 340, 339).map { extraButtons(it, keep = true) })
        assertEquals("without it, as before", listOf(2, 2, 1, 1, 0), listOf(412, 340, 339, 286, 285).map { extraButtons(it) })
        page { MusicAlbumBody(album(three), bottomInset = 0.dp) }
        compose.onAllNodes(hasTestTag("page-next")).assertCountEquals(0)
        for (tag in listOf("page-play", "page-shuffle", "page-keep", "page-more")) {
            val box = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertEquals("$tag is a finger wide", 46f, (box.right - box.left).value, 2.6f)
            assertTrue("$tag is on the screen", box.right.value <= 320.5f && box.left.value >= 0f)
        }
    }

}
