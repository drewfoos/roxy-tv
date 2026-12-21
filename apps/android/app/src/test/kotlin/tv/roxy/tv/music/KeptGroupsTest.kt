package tv.roxy.tv.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.api.TracksQuery
import java.io.IOException

/**
 * Albums, playlists and the liked songs kept as a whole: they follow what they are in the
 * library (a song added is fetched, one taken out is let go unless kept otherwise), catch
 * up when asked, and never take a failed read for an empty list.
 */
class KeptGroupsTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String) = MusicTrack(id = id, title = "Song $id", size = ("the whole of $id").length.toLong())
    private val a = song("a")
    private val b = song("b")
    private val c = song("c")
    private val d = song("d")

    /** What the server has: each group's songs. A group not in it is not found (404). */
    private val server = HashMap<String, List<MusicTrack>>()
    private var away = false
    private val reads = ArrayList<String>()
    /** A read that waits here until it is let go. */
    private var hold: CompletableDeferred<Unit>? = null
    private var me: String? = "p1"

    private fun songs(io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined) = KeptSongs(
        folder.root, scope, fetch = { t, to, _ -> to.writeText(("the whole of " + t.id).padEnd(t.size.toInt())) }, io = io,
    )

    /** The profile's playlists, as the server lists them. */
    private val lists = ArrayList<String>()

    private fun groupsOver(kept: KeptSongs) = KeptGroups(
        folder.root, kept, scope, playlists = { if (away) throw IOException("Can't reach Roxy"); lists.map { tv.roxy.tv.api.MusicPlaylist(id = it, name = it) } },
        read = { key ->
            reads += key
            val list = server[key]
            hold?.await()
            if (away) throw IOException("Can't reach Roxy")
            if (list == null) null else GroupRead("The $key", emptyList(), list)
        },
        track = { id -> server.values.flatten().firstOrNull { it.id == id } },
        profile = { me }, now = { 5_000 }, io = Dispatchers.Unconfined,
    )

    private val kept by lazy { songs() }
    private val groups by lazy { groupsOver(kept) }

    private fun here() = kept.index.value.kept.map { it.track.id }.toSet()
    private fun groupsOf(id: String) = kept.index.value.songs[id]?.groups.orEmpty()

    @Test fun aKeptPlaylistFetchesWhatIsAddedAndLetsGoWhatIsTakenOut() {
        server["playlist:pl1"] = listOf(a, b)
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a, b))
        assertEquals(setOf("a", "b"), here())
        // Changed on the server (the web, another phone): c added, a taken out. Caught up, the phone follows.
        server["playlist:pl1"] = listOf(b, c)
        runBlocking { groups.catchUp() }
        assertEquals(setOf("b", "c"), here())
        assertNull("a song taken out goes, file and all", kept.file("a"))
        assertEquals(listOf("62.song", "63.song"), folder.root.list()!!.filter { it.endsWith(".song") }.sorted())
    }

    @Test fun aSongTakenOutOfAKeptPlaylistStaysWhenSomethingElseKeepsIt() {
        kept.keep(listOf(a))
        server["album:al1"] = listOf(a, b)
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a, b))
        groups.keep("album:al1", "Tidelands", emptyList(), listOf(a, b))
        groups.seen("playlist:pl1", GroupRead("Late drives", emptyList(), emptyList()))
        assertEquals("a is kept for itself, b for its album", setOf("a", "b"), here())
        assertEquals(setOf(KEPT_ALONE, "album:al1"), groupsOf("a"))
        assertEquals(setOf("album:al1"), groupsOf("b"))
        // The playlist is still kept, empty: a song put in it later is fetched.
        assertTrue(groups.isKept("playlist:pl1"))
        groups.seen("playlist:pl1", GroupRead("Late drives", emptyList(), listOf(c)))
        assertEquals(setOf("a", "b", "c"), here())
    }

    @Test fun whatAGroupFollowsIsWrittenDownTheMomentItIsAsked() {
        // The index is written behind the caller; the app goes before it is. What was asked is done again at the next start.
        val notYet = ArrayList<Runnable>()
        val later = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { notYet += block }
        }
        val first = songs(io = later)
        first.follow("playlist:pl1", listOf(a, b))
        first.follow("playlist:pl1", listOf(b, c))
        val again = songs()
        assertEquals(setOf("b", "c"), again.index.value.songs.keys)
        assertTrue(again.index.value.songs.values.all { "playlist:pl1" in it.groups })
    }

    @Test fun followingWhatAGroupHasAlreadyAsksNothing() {
        kept.follow("playlist:pl1", listOf(a, b))
        val asked = kept.index.value.asked
        kept.follow("playlist:pl1", listOf(b, a, b))
        assertEquals("the same songs (in another order, one twice) are no change", asked, kept.index.value.asked)
    }

    @Test fun aReadThatFailsLetsNothingGoAndEndsThePass() {
        server["playlist:pl1"] = listOf(a, b)
        server["album:al1"] = listOf(c)
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a, b))
        groups.keep("album:al1", "Tidelands", emptyList(), listOf(c))
        away = true
        reads.clear()
        runBlocking { groups.catchUp() }
        assertEquals(setOf("a", "b", "c"), here())
        assertEquals("the server is away: one read says so, the rest are not tried", 1, reads.size)
    }

    @Test fun aPlaylistThatIsNoMoreIsLetGoAndAnAlbumNotFoundKeepsItsSongs() {
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a))
        groups.keep("album:al1", "Tidelands", emptyList(), listOf(b))
        // Neither is on the server any more (404).
        runBlocking { groups.catchUp() }
        assertEquals(setOf("b"), here())
        assertFalse(groups.isKept("playlist:pl1"))
        assertTrue("an album's id can change while its songs stay: they go when they are gone", groups.isKept("album:al1"))
        assertNull(readGroupOf(ApiException(404, "not found")))
    }

    @Test fun anotherProfilesPlaylistAndLikedSongsAreNotReadAsThisOnes() {
        server["playlist:pl1"] = listOf(a)
        server[groups.likedKey()] = listOf(b)
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a))
        groups.keep(groups.likedKey(), "Liked songs", emptyList(), listOf(b))
        assertEquals("liked:p1", groups.likedKey())
        // Another profile takes over the phone: its playlists and its likes are not these.
        me = "p2"
        server.clear()
        reads.clear()
        runBlocking { groups.catchUp() }
        assertEquals(emptyList<String>(), reads)
        assertEquals(setOf("a", "b"), here())
    }

    @Test fun theKeptLikedSongsFollowTheHearts() {
        server["liked:p1"] = listOf(a)
        groups.keep(groups.likedKey(), "Liked songs", emptyList(), listOf(a))
        server["album:al1"] = listOf(b, c)
        groups.keep("album:al1", "Tidelands", emptyList(), listOf(b, c))
        groups.hearted("track", "d", on = false) // not kept: nothing
        server["more"] = listOf(d)
        groups.hearted("track", "d", on = true)
        assertEquals("a song liked is fetched at once", setOf("a", "b", "c", "d"), here())
        groups.hearted("track", "a", on = false)
        groups.hearted("track", "b", on = false)
        assertEquals("one unliked goes, unless something else keeps it", setOf("b", "c", "d"), here())
        groups.hearted("album", "al1", on = false)
        assertEquals(setOf("b", "c", "d"), here())
    }

    @Test fun aReadAskedBeforeANewerWordIsNotTaken() {
        server["liked:p1"] = listOf(a)
        groups.keep("liked:p1", "Liked songs", emptyList(), listOf(a))
        // A catching up reads the liked songs; while it waits, a song is liked here and saved.
        hold = CompletableDeferred()
        val pass = scope.launch { groups.catchUp() }
        server["more"] = listOf(b)
        groups.hearted("track", "b", on = true)
        // The read began before: it does not have b, and it is not taken.
        hold!!.complete(Unit)
        runBlocking { pass.join() }
        assertEquals(setOf("a", "b"), here())
    }

    @Test fun aGroupLetGoBySomethingElseIsNotBroughtBack() {
        server["playlist:pl1"] = listOf(a, b)
        groups.keep("playlist:pl1", "Late drives", emptyList(), listOf(a, b))
        // Every kept song went (KeptSongs.clear; a log out no longer does it: D1). The group is not fetched again at the next catching up.
        kept.clear()
        assertFalse(groups.isKept("playlist:pl1"))
        assertEquals(emptyList<KeptGroup>(), groups.list())
        runBlocking { groups.catchUp() }
        assertEquals(emptySet<String>(), here())
        assertEquals(emptyMap<String, KeptGroup>(), groups.records.value)
    }

    @Test fun groupsAreRememberedWithTheirNamesAndThoseKeptBeforeAreFoundFromTheirSongs() {
        groups.keep("playlist:pl1", "Late drives", listOf("x1", "x2"), listOf(a))
        // Kept from a menu by an older build: its songs name it, nothing else does.
        kept.keep(listOf(b.copy(album = "Tidelands", art = "cv")), "album:al1")
        val next = groupsOver(songs())
        assertEquals(listOf("Late drives" to listOf("x1", "x2"), "Tidelands" to listOf("cv")), next.list().map { it.title to it.art }.sortedBy { it.first })
        assertEquals("p1", next.records.value["playlist:pl1"]?.profile)
        assertTrue(next.isKept("album:al1"))
    }

    @Test fun everyPlaylistTakesThoseMadeLaterButNotOneLetGo() {
        server["playlist:pl1"] = listOf(a)
        server["playlist:pl2"] = listOf(b)
        lists += listOf("pl1", "pl2")
        groups.keep("playlist:pl1", "pl1", emptyList(), listOf(a))
        groups.keepEveryPlaylist(true)
        // Made later, on the server: taken at the next catching up.
        server["playlist:pl3"] = listOf(c)
        lists += "pl3"
        runBlocking { groups.catchUp() }
        assertEquals(setOf("a", "b", "c"), here())
        assertEquals("not a group of songs on the page", listOf("playlist:pl1", "playlist:pl2", "playlist:pl3"), groups.list().map { it.key }.sorted())
        // One let go is not taken again; one made in the app is taken at once.
        groups.letGo("playlist:pl2")
        runBlocking { groups.catchUp() }
        assertEquals(setOf("a", "c"), here())
        server["playlist:pl4"] = listOf(d)
        groups.madeHere("pl4")
        assertEquals(setOf("a", "c", "d"), here())
        // Turned off: those kept stay, and a new one is not taken.
        groups.keepEveryPlaylist(false)
        server["playlist:pl5"] = listOf(song("e"))
        lists += "pl5"
        runBlocking { groups.catchUp() }
        assertEquals(setOf("a", "c", "d"), here())
        // Another profile's word is not this one's.
        groups.keepEveryPlaylist(true)
        me = "p2"
        assertFalse(groups.takesEveryPlaylist())
    }

    @Test fun aGroupSaysHowFarItIsAndHowBigItIs() {
        val held = CompletableDeferred<Unit>()
        val slow = KeptSongs(folder.root, scope, fetch = { t, to, progress -> to.writeText("x"); progress(1); if (t.id == "b") held.await(); to.writeText("x".repeat(t.size.toInt())) })
        val g = groupsOver(slow)
        g.keep("album:al1", "Tidelands", emptyList(), listOf(a, b, c))
        val p = slow.index.value.progressOf("album:al1")
        assertEquals(GroupProgress(songs = 3, here = 1, waiting = 2, failed = 0), p.copy(bytes = 0, hereBytes = 0))
        assertEquals(a.size + b.size + c.size, p.bytes)
        assertTrue(p.moving)
        assertFalse(p.whole)
        held.complete(Unit)
        assertTrue(slow.index.value.progressOf("album:al1").whole)
        assertEquals("songs new to the phone, and their size", 1 to d.size, slow.index.value.newTo(listOf(a, d, d)))
    }

    /** What readGroup makes of the server's answer [e] to a read. */
    private fun readGroupOf(e: Exception): GroupRead? = runBlocking {
        readGroup(object : MusicBrowse {
            override suspend fun home(): MusicHome = throw e
            override suspend fun playlists(): List<MusicPlaylist> = throw e
            override suspend fun playlist(id: String): PlaylistDetail = throw e
            override suspend fun allAlbums(q: AlbumsQuery): List<MusicAlbum> = throw e
            override suspend fun album(id: String): AlbumDetail = throw e
            override suspend fun allArtists(q: ArtistsQuery): List<MusicArtist> = throw e
            override suspend fun artist(id: String): ArtistDetail = throw e
            override suspend fun allTracks(q: TracksQuery): List<MusicTrack> = throw e
            override suspend fun search(words: String): MusicSearch = throw e
        }, "playlist:pl1")
    }

    @Test fun aReadThatFailedIsNotAGroupThatIsNoMore() {
        val failed = runCatching { readGroupOf(ApiException(500, "boom")) }
        assertTrue(failed.exceptionOrNull() is ApiException)
        assertTrue(runCatching { readGroupOf(IOException("away")) }.exceptionOrNull() is IOException)
    }

}
