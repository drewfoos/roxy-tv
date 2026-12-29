package tv.roxy.tv.ui.phone.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * How the Library and the pages behind its tiles read the server: each list as the server
 * sorts it, read again only when the server's counters say the library has moved, and a
 * page already shown kept when reading it again fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicLibraryReadTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var counters = """{"version":10,"shape":4,"marks":2,"scanning":false}"""
    @Volatile private var albumAnswer = 200 to """{"album":{"id":"al1","title":"Tidelands"},"tracks":[{"id":"t1","title":"Blue Hour"}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            "/v1/music/version" -> 200 to counters
            "/v1/music/tracks" -> 200 to """{"total":2,"tracks":[{"id":"t1","title":"Blue Hour"},{"id":"t2","title":"Glasshouse"}],"shape":4}"""
            "/v1/music/albums" -> 200 to """{"total":1,"albums":[{"id":"al1","title":"Tidelands"}],"shape":4}"""
            "/v1/music/artists" -> 200 to """{"total":1,"artists":[{"id":"ar1","name":"Kite"}],"shape":4}"""
            "/v1/music/genres" -> 200 to """{"genres":[{"name":"Ambient","trackCount":2,"albumCount":0},{"name":"dream pop","trackCount":31,"albumCount":4},{"name":"Blues","trackCount":2,"albumCount":1}]}"""
            "/v1/music/albums/al1" -> albumAnswer
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val music by lazy { RoxyApi(prefs).music }
    private val vm by lazy { MusicLibraryViewModel(music) }

    @Before fun start() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        // Signed out again: the store a sign-in is kept in outlives this class (one per process).
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked(path: String) = server.seen.filter { it.path == path }.map { it.query }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("$what; the server saw ${server.seen.map { it.path + "?" + it.query }}")
            Thread.sleep(10)
        }
    }

    /** A look at the server as the page makes when it comes to the front, and the time for what it starts. */
    private fun look() {
        val looks = asked("/v1/music/version").size
        vm.lookAgain()
        waitFor("the counters are asked for") { asked("/v1/music/version").size == looks + 1 }
        Thread.sleep(250)
    }

    @Test fun eachListIsAskedForAsTheServerSortsIt() {
        for (section in LibrarySection.entries) {
            vm.section = section
            vm.show()
        }
        waitFor("the four lists are read") { vm.songs.list.value.rows != null && vm.albums.list.value.rows != null && vm.artists.list.value.rows != null && vm.genres.list.value.rows != null }
        assertEquals("by title, the server's own way", listOf("sort=title&limit=1000&offset=0"), asked("/v1/music/tracks"))
        assertEquals(listOf("sort=artist&limit=1000&offset=0"), asked("/v1/music/albums"))
        assertEquals(listOf("sort=name&limit=1000&offset=0"), asked("/v1/music/artists"))
        assertEquals("the genres with the most songs first, then by name whatever its capitals", listOf("dream pop", "Ambient", "Blues"), vm.genres.list.value.rows!!.map { it.name })
    }

    @Test fun anOrderTurnedIsAskedForTurned() {
        vm.songs.show(Order("added").turned())
        waitFor("the list is read") { vm.songs.list.value.rows != null }
        assertEquals(listOf("sort=added&dir=asc&limit=1000&offset=0"), asked("/v1/music/tracks"))
    }

    @Test fun comingBackToALibraryThatHasNotMovedReadsNothingAgain() {
        look()
        waitFor("the songs are read") { vm.songs.list.value.rows != null }
        look()
        look()
        assertEquals("one read of the songs", 1, asked("/v1/music/tracks").size)
    }

    /** The lists read while Home was looked at: the page opens with them, and asks the server only whether anything moved. */
    @Test fun thePageOpensWithWhatWasReadBeforeIt() {
        val last = MusicLastRead()
        runBlocking { last.readAhead(music, songs = 2) }
        assertEquals("each list once", listOf(1, 1, 1, 1), listOf("tracks", "albums", "artists", "genres").map { asked("/v1/music/$it").size })
        val vm = MusicLibraryViewModel(music, last = { last })
        for (section in LibrarySection.entries) { vm.section = section; vm.show() }
        assertEquals("at once", listOf("Blue Hour", "Glasshouse"), vm.songs.list.value.rows?.map { it.title })
        assertEquals(listOf(1, 1, 3), listOf(vm.albums.list.value.rows?.size, vm.artists.list.value.rows?.size, vm.genres.list.value.rows?.size))
        vm.lookAgain()
        waitFor("the counters are asked for") { asked("/v1/music/version").size == 2 }
        Thread.sleep(250)
        assertEquals("and nothing moved: nothing is read again", listOf(1, 1, 1, 1), listOf("tracks", "albums", "artists", "genres").map { asked("/v1/music/$it").size })
        // Another order is another list: that one is read.
        vm.songs.show(Order("added"))
        waitFor("the list in another order") { asked("/v1/music/tracks").size == 2 }
        // …and the first order again is there at once.
        waitFor("it is in") { vm.songs.list.value.rows != null }
        vm.songs.show(Order("title"))
        assertEquals(2, vm.songs.list.value.rows?.size)
        assertEquals(2, asked("/v1/music/tracks").size)
    }

    /** The library moved since: what was read before is shown, and read again behind it. */
    @Test fun whatWasReadBeforeAndMovedSinceIsReadAgainBehindThePage() {
        val last = MusicLastRead()
        runBlocking { last.readAhead(music, songs = 2) }
        counters = """{"version":11,"shape":5,"marks":2,"scanning":false}"""
        val vm = MusicLibraryViewModel(music, last = { last })
        vm.show()
        assertEquals(2, vm.songs.list.value.rows?.size)
        vm.lookAgain()
        waitFor("the songs are read again") { asked("/v1/music/tracks").size == 2 }
        assertEquals("the page kept them meanwhile", 2, vm.songs.list.value.rows?.size)
        assertEquals("the other lists are not taken for the library's now", null, last.list<Any>(LibrarySection.Albums))
        // Another listener's lists are nobody else's.
        waitFor("kept again") { last.list<Any>(LibrarySection.Songs) != null }
        assertEquals(null, last.of("somebody else").list<Any>(LibrarySection.Songs))
    }

    /** With more songs than a phone reads without being asked, they wait; the other lists come. */
    @Test fun aVeryLargeLibrarysSongsWait() {
        val last = MusicLastRead()
        runBlocking { last.readAhead(music, songs = 40_000) }
        assertEquals(listOf(0, 1), listOf("tracks", "albums").map { asked("/v1/music/$it").size })
    }

    @Test fun aLibraryWhoseRowsMovedIsReadAgain() {
        look()
        waitFor("the songs are read") { vm.songs.list.value.rows != null }
        counters = """{"version":11,"shape":5,"marks":2,"scanning":false}"""
        look()
        waitFor("the songs are read again") { asked("/v1/music/tracks").size == 2 }
        assertEquals("and only the list on screen: the others when they are shown", 0, asked("/v1/music/albums").size)
        vm.section = LibrarySection.Albums
        vm.show()
        waitFor("the albums are read") { vm.albums.list.value.rows != null }
        assertEquals(1, asked("/v1/music/albums").size)
    }

    // A listen moves a list sorted by plays, a favourite one sorted by when it was marked.
    @Test fun whatTheProfileNotedMovesTheListsToo() {
        look()
        waitFor("the songs are read") { vm.songs.list.value.rows != null }
        counters = """{"version":10,"shape":4,"marks":3,"scanning":false}"""
        look()
        waitFor("the songs are read again") { asked("/v1/music/tracks").size == 2 }
    }

    // A measuring pass moves "version" several times a second and changes no list.
    @Test fun aSongBeingMeasuredMovesNoList() {
        look()
        waitFor("the songs are read") { vm.songs.list.value.rows != null }
        counters = """{"version":99,"shape":4,"marks":2,"scanning":true}"""
        look()
        assertEquals(1, asked("/v1/music/tracks").size)
    }

    // ---- a page that reads one thing (an album, an artist, a genre)

    @Test fun aPageIsReadAndStaysWhenReadingItAgainFails() {
        val page = ReadViewModel("the album") { music.album("al1") }
        assertEquals(Read.Loading, page.state.value)
        page.load()
        waitFor("the album is read") { page.state.value is Read.Ready }
        albumAnswer = 500 to """{"error":"Something went wrong.","ref":"abc"}"""
        page.load()
        waitFor("it is asked for again") { asked("/v1/music/albums/al1").size == 2 }
        Thread.sleep(250)
        assertEquals("an old page is better than none", "Tidelands", (page.state.value as Read.Ready).value.album.title)
    }

    @Test fun aPageThatCannotBeReadSaysSoAndIsReadWhenAskedAgain() {
        albumAnswer = 404 to """{"error":"No such album.","code":"not_found"}"""
        val page = ReadViewModel("the album") { music.album("al1") }
        page.load()
        waitFor("it says so") { page.state.value is Read.Failed }
        assertTrue((page.state.value as Read.Failed).message.isNotBlank())
        albumAnswer = 200 to """{"album":{"id":"al1","title":"Tidelands"},"tracks":[]}"""
        page.load()
        waitFor("the album is read") { page.state.value is Read.Ready }
    }
}
