package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptSongs
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.music.songOfStream
import tv.roxy.tv.ui.phone.PhoneTheme

/**
 * Songs kept on the phone, as the pages have them: the menus' entries, the mark on a row,
 * the page of what is here and the ways to it. (The store itself: KeptTest.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class KeptUiTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, ms: Long = 180_000) = MusicTrack(id = id, title = "Song $id", artist = "Kite", artistId = "ar2", albumId = "al1", durationMs = ms)
    private val three = listOf(song("a"), song("b"), song("c"))

    private val kept by lazy { KeptSongs(folder.root, scope, fetch = { t, to, _ -> to.writeText(t.id) }) }
    private val toast = ToastHost()
    private val sheet = SheetHost()
    private val did = ArrayList<String>()
    private val hands = PlayerHands(play = { list, i, _ -> did += "play " + list.joinToString("") { it.id } + " from " + i }, toggle = { did += "toggle" })
    private val server = object : MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = emptyList()
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>) = MusicPlaylist(id = id)
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }
    private val menus by lazy { MusicMenus(hands, sheet, NameHost(), toast, MusicGo(), server, scope, kept = kept) }

    private fun SheetAsk.labels() = entries.map { it.label }
    private fun SheetAsk.choose(label: String) = entries.first { it.label == label }.onSelect()

    // ---- the menus

    @Test fun aSongsMenuKeepsItOnThePhoneAndThenOffersToLetItGo() {
        assertEquals("after the playlists' entry, as the web has its Download", listOf("Play next", "Add to queue", "Add to playlist…", "Keep on the phone", "Start radio", "Go to artist", "Go to album"), menus.song(three[0]).labels())
        menus.song(three[0]).choose("Keep on the phone")
        assertEquals("Keeping it on the phone", toast.said?.second)
        assertEquals("a", kept.file("a")?.readText())
        assertEquals(true, "Remove from the phone" in menus.song(three[0]).labels())
        menus.song(three[0]).choose("Remove from the phone")
        assertNull(kept.file("a"))
        assertEquals("Removed from the phone", toast.said?.second)
    }

    @Test fun anAlbumIsKeptAsItsSongsAndLetGoAsOne() {
        val album = PlayedFrom.album("al1")
        menus.songsOf("Tidelands", null, album, play = false) { three }.choose("Keep on the phone")
        assertEquals("Keeping 3 songs on the phone", toast.said?.second)
        assertEquals(setOf("a", "b", "c"), kept.index.value.kept.map { it.track.id }.toSet())
        // A song of it that is also kept for itself stays when the album goes. (Kept with the album, its own menu offers to keep
        // it on its own too, not "Keep on the phone" as if it were not there: offline audit OM-11.)
        menus.song(three[1]).choose("Keep on its own too")
        menus.songsOf("Tidelands", null, album, play = false) { three }.choose("Remove from the phone")
        assertEquals(setOf("b"), kept.index.value.songs.keys)
        assertEquals(setOf(KEPT_ALONE), kept.index.value.songs["b"]!!.groups)
    }

    @Test fun anArtistIsNotOneThingToKeepAndWithNoStoreNothingSpeaksOfKeeping() {
        assertEquals(false, menus.songsOf("Mara Voss", null, PlayedFrom.artist("ar1"), play = false) { three }.labels().any { "phone" in it })
        assertEquals(true, "Keep on the phone" in menus.songsOf("Late drives", null, PlayedFrom.playlist("pl1"), play = false) { three }.labels())
        val without = MusicMenus(hands, sheet, NameHost(), toast, MusicGo(), server, scope)
        assertEquals(false, without.song(three[0]).labels().any { "phone" in it })
    }

    /** Asked for first, a song whose copy is here waited out the whole of a bad connection before it played. */
    @Test fun aSongThatIsOnThePhonePlaysAtOnceWhateverTheConnection() {
        menus.song(three[0]).choose("Keep on the phone")
        var began = 0
        menus.playAgain("a") { began++ } // (this server cannot say what the song is: it would throw)
        assertEquals(listOf("play a from 0") to 1, did.toList() to began)
        assertEquals("a", menus.onPhone("a")?.id)
        assertNull(menus.onPhone("b"))
    }

    // ---- which address is a song's

    @Test fun aKeptCopyStandsInForTheSongsStreamAndForNothingElse() {
        assertEquals("t-1", songOfStream(listOf("v1", "music", "tracks", "t-1", "stream"), null))
        assertEquals("a server under a path of its own", "t-1", songOfStream(listOf("roxy", "v1", "music", "tracks", "t-1", "stream"), ""))
        assertNull("a converted stream is not the file a copy is", songOfStream(listOf("v1", "music", "tracks", "t-1", "stream"), "format=opus&bitrate=128"))
        assertNull(songOfStream(listOf("v1", "music", "tracks", "t-1", "lyrics"), null))
        assertNull(songOfStream(listOf("v1", "music", "art", "0a1b"), null))
        assertNull(songOfStream(listOf("v1", "stream", "t-1"), null))
        assertNull("a stream of something that is no song of the music's", songOfStream(listOf("v1", "music", "albums", "al-1", "stream"), null))
        assertNull(songOfStream(listOf("v1", "video", "tracks", "t-1", "stream"), null))
        assertNull(songOfStream(emptyList(), null))
    }

    // ---- on the pages

    private fun drawn() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    private fun index(vararg songs: Pair<MusicTrack, KeptState>) = KeptIndex(songs.mapIndexed { i, (t, state) -> t.id to KeptSong(t, setOf(KEPT_ALONE), state, addedAt = i.toLong()) }.toMap())

    @Test fun thePageListsWhatIsHereAndSaysWhatIsStillToCome() {
        val now = index(three[0] to KeptState.Kept, three[1] to KeptState.Kept, three[2] to KeptState.Fetching, song("d") to KeptState.Failed)
        assertEquals("2 songs  ·  6 min\n1 more is being fetched\n1 could not be kept", keptSays(now))
        assertEquals("0 songs", keptSays(KeptIndex()))
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands) { PhoneTheme { MusicKeptBody(now, bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasText("Song c")).assertCountEquals(0) // not here yet: not to be played
        compose.onNodeWithText("Song a").performClick()
        assertEquals("what is here, the one kept last first", listOf("play ba from 1"), did)
    }

    // ---- what waits, and what could not be kept (error audit 2026-12-20, PM-4, PM-5)

    @Test fun songsThatWaitForWifiSaySoNotThatTheyAreBeingFetched() {
        val waits = index(three[0] to KeptState.Waiting, three[1] to KeptState.Waiting, three[2] to KeptState.Waiting)
        assertEquals("0 songs\n3 more wait for Wi-Fi", keptSays(waits, tv.roxy.tv.music.KeptWait.Wifi))
        assertEquals("0 songs\n3 more wait for you to sign in", keptSays(waits, tv.roxy.tv.music.KeptWait.SignIn))
        assertEquals("one coming in now is being fetched", "0 songs\n2 more are being fetched", keptSays(index(three[0] to KeptState.Fetching, three[1] to KeptState.Waiting), tv.roxy.tv.music.KeptWait.Wifi))
        // And when they are kept on mobile data with "Wi-Fi only" on, the words say when they will come.
        val onMobile = KeptSongs(folder.root, scope, fetch = { t, to, _ -> to.writeText(t.id) }, mayFetch = { false })
        val m = MusicMenus(hands, sheet, NameHost(), toast, MusicGo(), server, scope, kept = onMobile)
        m.songsOf("Tidelands", null, PlayedFrom.album("al1"), play = false) { three }.choose("Keep on the phone")
        assertEquals("Keeping 3 songs on the phone when you're on Wi-Fi", toast.said?.second)
        assertEquals(tv.roxy.tv.music.KeptWait.Wifi, onMobile.waiting.value)
        assertEquals("0 songs\n3 more wait for Wi-Fi", keptSays(onMobile.index.value, onMobile.waiting.value))
        // The same through the kept groups (an album's or a playlist's page, the menus with groups).
        val groups = tv.roxy.tv.music.KeptGroups(folder.root, onMobile, scope, read = { null }, track = { null }, profile = { "p1" }, io = Dispatchers.Unconfined)
        KeepHands(groups, sheet, toast, scope).keep(GroupRef("album:al2", "Night Shift"), listOf(song("d"), song("e")))
        assertEquals(true, toast.said?.second?.endsWith(" on the phone when you're on Wi-Fi"))
    }

    @Test fun aSongThatCouldNotBeKeptIsNamedWithWhyAndCanBeTriedAgain() {
        var refuse = true
        val k = KeptSongs(folder.root, scope, fetch = { t, to, _ -> if (refuse) throw tv.roxy.tv.music.Refused(500) else to.writeText(t.id) })
        val m = MusicMenus(hands, sheet, NameHost(), toast, MusicGo(), server, scope, kept = k)
        m.song(three[0]).choose("Keep on the phone")
        assertEquals(KeptState.Failed, k.index.value.songs["a"]!!.state)
        assertEquals("its menu tries again, not \"Remove\" a song that is not there", true, "Try keeping again" in m.song(three[0]).labels())
        var tried = ""
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalPlayer provides hands) { PhoneTheme { MusicKeptBody(k.index.value, bottomInset = 0.dp, onTryAgain = { tried = it }) } } }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithText("Could not be kept").assertExists()
        compose.onNodeWithTag("kept-failed-row").assertExists()
        compose.onNodeWithText("Song a").assertExists()
        compose.onNodeWithTag("kept-failed-why", useUnmergedTree = true).assertTextEquals("Roxy had a problem sending it.")
        compose.onNodeWithTag("kept-again", useUnmergedTree = true).performClick()
        assertEquals("a", tried)
        refuse = false
        m.song(three[0]).choose("Try keeping again")
        assertEquals(KeptState.Kept, k.index.value.songs["a"]!!.state)
        assertNull(k.index.value.songs["a"]!!.why)
    }

    @Test fun aSongsRowSaysItIsOnThePhoneAndTheWayToThePageIsThereWhileSomethingIs() {
        var opened = 0
        val shown = androidx.compose.runtime.mutableStateOf(emptySet<String>())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalKeptIds provides shown.value, LocalOpenKept provides { opened++ }) {
                PhoneTheme { androidx.compose.foundation.layout.Column { KeptCard(); TrackCard(three[0]); TrackCard(three[1]) } }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("kept-card")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("song-kept"), useUnmergedTree = true).assertCountEquals(0)
        shown.value = setOf("a")
        drawn()
        compose.onAllNodes(hasTestTag("song-kept"), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(hasTestTag("kept-card") and hasText("1 song")).assertExists()
        compose.onNodeWithTag("kept-card").performClick()
        assertEquals(1, opened)
    }

    @Test fun aPageThatCouldNotBeReadStillLeadsToWhatIsOnThePhone() {
        var opened = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalKeptIds provides setOf("a", "b"), LocalOpenKept provides { opened++ }) {
                PhoneTheme { MusicPlaylistsBody(Read.Failed("Can't reach Roxy."), bottomInset = 0.dp) }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("music-away-kept").performClick()
        assertEquals("with the server away it is the music there is", 1, opened)
        compose.onNodeWithText("Can't reach Roxy.").assertExists()
    }
}
