package tv.roxy.tv.ui

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.DiscoverFilm
import tv.roxy.tv.api.DiscoverFilms
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.DiscoverTitlePage
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.SeriesPage
import tv.roxy.tv.data.ItemCache
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.nav.Route

/** A page is read before it opens, once, one guess at a time, and never handed over when it says what is no longer so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PagesAheadTest {
    @Volatile private var lacks = false
    @Volatile private var slow = 0L
    private val server = RecordingServer { r ->
        val id = r.path.split("/").getOrNull(3)
        when {
            r.path.startsWith("/v1/discover/") && r.path.endsWith("/page") && !lacks -> 200 to """{"title":{"tmdbId":7,"type":"$id","title":"Title $id"},"films":null,"details":null}"""
            r.path.startsWith("/v1/music/albums/") -> 200 to """{"album":{"id":"${r.path.substringAfterLast('/')}","title":"An album","art":"cover1"},"tracks":[]}"""
            r.path.endsWith("/page") && !lacks -> {
                if (slow > 0) Thread.sleep(slow)
                if (id.orEmpty().startsWith("s")) 200 to """{"item":{"id":"$id","type":"series","title":"Show $id"},"seasons":[],"sections":[],"counts":{},"next":null,"episodes":{"parent":"$id","recursive":true,"items":[],"total":0},"related":[],"partOf":[],"extras":[]}"""
                else 200 to """{"item":{"id":"$id","type":"movie","title":"Film $id","images":{"backdrop":"/b"}},"partOf":[],"similar":[],"extras":[]}"""
            }
            else -> 404 to "{}"
        }
    }
    private val prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<android.app.Application>(), prefsScope)
    private val api = RoxyApi(prefs)
    private val items = ItemCache()
    // One thread, as the app's main thread is.
    private val main = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    @Volatile private var clock = 0L
    @Volatile private var profile = "p"
    private val disk = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val memory = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** What the pages would draw, named by what it is of. */
    private object Drawn : PagePictures {
        private fun of(what: String) = listOf(PictureAsk(what, 1, 1))
        override fun film(film: Item) = of("banner/${film.id}")
        override fun filmRow(page: FilmPage) = of("poster/${page.item.id}")
        override fun series(series: Item) = of("art/${series.id}")
        override fun stills(page: SeriesPage) = of("still/${page.item.id}")
        override fun title(title: DiscoverDetail) = of("title/${title.tmdbId}")
        override fun album(album: MusicAlbum) = of("cover/${album.art}")
    }
    private val pages = Pages(
        api, items, scope, draw = Drawn, toDisk = { disk += it.url }, toMemory = { memory += it.url }, profile = { profile }, now = { clock },
    )
    private val ahead = pages.ahead

    @Before fun start() { forget(); runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) } }
    @After fun stop() {
        runBlocking { prefs.clearSession() }
        scope.cancel(); prefsScope.cancel(); main.shutdown(); server.close(); forget()
    }
    private fun forget() { movieSides.clear(); titlePages.clear(); albumPages.clear() }

    private fun film(id: String) = Item(id = id, type = "movie", title = "Film $id", images = mapOf("backdrop" to "/b"))
    private fun <T> onMain(what: suspend () -> T): T = runBlocking { withContext(scope.coroutineContext) { what() } }
    private fun asked(id: String) = server.seen.count { it.path == "/v1/items/$id/page" }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok()) { if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${server.seen.map { it.path }}"); Thread.sleep(5) }
    }
    /** (Its card is known, as every film's a list shows is.) */
    private fun ref(id: String): PageRef<FilmPage> { items.put(film(id)); return PageRef(pages.film, id) }
    private fun open(id: String): FilmPage? = onMain { ahead.opening(ref(id)); ahead.read(PageRef(pages.film, id), first = true) }

    @Test fun theRemoteRestingOnAFilmReadsItsPageAndPictures() {
        onMain { ahead.rest(ref("m1")) }
        waitFor("the page is read") { asked("m1") == 1 }
        waitFor("its pictures come") { disk.toList() == listOf("banner/m1", "poster/m1") }
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals("it opens with what was read", 1, asked("m1"))
        // (By another coroutine than the one that gives the page: perhaps a moment later.)
        waitFor("and its pictures are made ready") { memory.toList() == listOf("banner/m1", "poster/m1") }
    }

    // The remote rests on a card and the finger, or OK, comes to the same one: the guess is that page already.
    @Test fun theSamePageGuessedTwiceIsReadOnce() {
        slow = 400
        onMain { ahead.touch(ref("m1")) }
        waitFor("the page is asked for") { asked("m1") == 1 }
        onMain { ahead.touch(ref("m1")) }
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals("given up for itself, and asked for again", 1, asked("m1"))
    }

    @Test fun aRemoteOnItsWayThroughARowReadsNothing() {
        for (i in 1..6) { onMain { ahead.rest(ref("m$i")) }; Thread.sleep(30) }
        onMain { ahead.rest(pages.of(Item(id = "e1", type = "episode", title = "An episode"))) }
        Thread.sleep(PagesAhead.REST_MS + 200)
        assertEquals("nothing is asked for", emptyList<String>(), server.seen.map { it.path })
    }

    @Test fun awayFromHomeOnlyTheWordsAreReadAhead() {
        // (An address no home has; nobody answers there, and the page's words are all that is asked for.)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val far = Pages(api, items, scope, draw = object : PagePictures { override fun film(film: Item): List<PictureAsk> { asked.incrementAndGet(); return emptyList() } })
        runBlocking { prefs.saveSession(Session(serverUrl = "http://roxy.example.com:1", token = "t", profileId = "p", serverId = "srv1")) }
        items.put(film("m1"))
        onMain { far.ahead.touch(PageRef(far.film, "m1")) }
        assertEquals(0, asked.get())
    }

    @Test fun thePressAndThePageAskOnce() {
        slow = 150
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals(1, asked("m1"))
        onMain { ahead.read(ref("m1"), first = false) }
        assertEquals("a return from the player reads it again", 2, asked("m1"))
        onMain { ahead.touch(ref("m1")); ahead.read(ref("m1"), first = false) }
        assertEquals("whatever was begun before it", 4, asked("m1"))
    }

    @Test fun whatIsNoLongerSoIsReadAgain() {
        fun touched(id: String) { onMain { ahead.touch(ref(id)) }; waitFor("read") { asked(id) == 1 && movieSides.get(id) != null } }
        touched("m1")
        clock += PagesAhead.YOUNG_MS
        open("m1")
        assertEquals("old", 2, asked("m1"))
        touched("m2")
        items.userDataChanged()
        open("m2")
        assertEquals("something was marked watched", 2, asked("m2"))
        touched("m3")
        profile = "other"
        open("m3")
        assertEquals("another profile's", 2, asked("m3"))
    }

    @Test fun aMarkMadeWhileThePageWasOnItsWayIsNotTakenBack() {
        slow = 200
        onMain { ahead.touch(ref("m1")) }
        waitFor("under way") { asked("m1") == 1 }
        items.userDataChanged()
        items.put(film("m1").copy(title = "As marked"))
        waitFor("answered") { !server.answering }
        Thread.sleep(100)
        assertEquals("As marked", items["m1"]?.title)
    }

    @Test fun aServerWithoutItIsAskedOnce() {
        lacks = true
        assertNull(open("m1"))
        onMain { ahead.lacking(pages.film) }
        assertNull(onMain { ahead.read(ref("m2"), first = true) })
        assertEquals(0, asked("m2"))
        clock += 2 * 60 * 60_000L
        lacks = false
        assertTrue("an updated server is found within hours", onMain { ahead.read(ref("m2"), first = true) } != null)
    }

    @Test fun aServerWithoutItIsNotAskedAheadEither() {
        lacks = true
        open("m1")
        onMain { ahead.lacking(pages.film) }
        onMain { ahead.touch(ref("m2")); ahead.opening(ref("m3")); ahead.rest(ref("m4")) }
        Thread.sleep(PagesAhead.REST_MS + 200)
        assertEquals(listOf("/v1/items/m1/page"), server.seen.map { it.path })
    }

    @Test fun onlySoManyAreKept() {
        for (i in 1..9) { onMain { ahead.touch(ref("m$i")) }; waitFor("m$i is read") { movieSides.get("m$i") != null } }
        open("m9")
        assertEquals(1, asked("m9"))
        open("m1")
        assertEquals("the oldest went", 2, asked("m1"))
    }

    @Test fun thereIsOneGuessAtATime() {
        slow = 400
        for (i in 1..4) { onMain { ahead.touch(ref("m$i")) }; waitFor("m$i is asked for") { asked("m$i") == 1 } }
        waitFor("the last one is read") { movieSides.get("m4") != null }
        waitFor("nothing is under way") { !server.answering }
        Thread.sleep(100)
        assertEquals("the ones before it were given up", listOf(null, null, null), (1..3).map { movieSides.get("m$it") })
        open("m4")
        assertEquals("and it opens with what was read", 1, asked("m4"))
    }

    @Test fun aPageThatOpensEndsTheGuessAndIsNeverEndedByOne() {
        slow = 300
        onMain { ahead.touch(ref("m1")) }
        waitFor("the guess is out") { asked("m1") == 1 }
        onMain { ahead.opening(ref("m2")) }
        waitFor("the page is asked for") { asked("m2") == 1 }
        // (A finger that comes down on something else while the page opens.)
        onMain { ahead.touch(ref("m3")) }
        assertEquals("Film m2", onMain { ahead.read(ref("m2"), first = true) }?.item?.title)
        assertEquals("the page's own reading went on", 1, asked("m2"))
        assertNull("the guess was given up", movieSides.get("m1"))
    }

    @Test fun aGuessThatIsAskedForAgainIsTheSameOne() {
        slow = 200
        onMain { ahead.touch(ref("m1")); ahead.touch(ref("m1")) }
        assertEquals("Film m1", open("m1")?.item?.title)
        assertEquals(1, asked("m1"))
    }

    @Test fun everyKindOfPageIsReadBeforeItOpens() {
        fun rests(page: PageRef<*>?, asks: String, vararg pictures: String) {
            onMain { ahead.rest(page) }
            waitFor("$asks is read, with its pictures") { server.seen.count { it.path == asks } == 1 && disk.toList() == pictures.toList() }
            onMain { ahead.opening(page) }
            waitFor("made ready to draw at the press") { memory.toList() == pictures.toList() }
            assertEquals("it opens with what was read", 1, server.seen.count { it.path == asks })
            disk.clear(); memory.clear()
        }
        items.put(Item(id = "s1", type = "series", title = "Show s1", images = mapOf("backdrop" to "/b")))
        rests(pages.of(items["s1"]), "/v1/items/s1/page", "art/s1", "still/s1")
        rests(pages.of(DiscoverItem(tmdbId = 7, type = "tv")), "/v1/discover/tv/7/page", "title/7")
        assertEquals("Title tv", pages.remembered("tv:7")?.title?.title)
        rests(pages.at(Route.MusicAlbum("al1")), "/v1/music/albums/al1", "cover/cover1")
        assertEquals("An album", pages.rememberedAlbum("al1")?.album?.title)
        profile = "other"
        assertNull("what is remembered of a page is its profile's", pages.remembered("tv:7"))
        assertNull(pages.rememberedAlbum("al1"))
    }

    @Test fun aCardOfDiscoversLeadsToTheLibrarysPageOfWhatItHas() {
        val has = DiscoverItem(tmdbId = 7, type = "tv", libraryItemId = "s1")
        assertEquals(PageRef(pages.series, "s1"), pages.of(has))
        assertEquals("the phone's Discover opens its own", PageRef(pages.title, "tv:7"), pages.of(has, library = false))
        assertEquals(PageRef(pages.film, "m1"), pages.of(DiscoverItem(tmdbId = 8, type = "movie", libraryItemId = "m1")))
        assertEquals(PageRef(pages.title, "movie:8"), pages.of(DiscoverItem(tmdbId = 8, type = "movie", libraryItemId = "")))
        assertNull("nothing else has a page of its own", pages.at(Route.MusicLiked))
    }

    @Test fun whatATitleDidNotBringAlongStaysAsItWas() {
        val films = DiscoverFilms(films = listOf(DiscoverFilm(anilistId = 1, title = "A film")))
        pages.remember("tv:7", DiscoverTitlePage(DiscoverDetail(7, "tv"), films = films))
        onMain { ahead.read(pages.title("tv", 7), first = true) }
        assertEquals("Title tv", pages.remembered("tv:7")?.title?.title)
        assertEquals(films, pages.remembered("tv:7")?.films)
    }

    @Test fun aServerThatHasOneKindOfPageIsAskedForItWhereItLacksAnother() {
        onMain { ahead.lacking(pages.series) }
        assertEquals("Film m1", open("m1")?.item?.title)
        assertNull(onMain { ahead.read(PageRef(pages.series, "s1"), first = true) })
        // (Someone who opens a show every few minutes: the hour is counted from the first time.)
        repeat(2) { clock += 25 * 60_000L; onMain { ahead.lacking(pages.series) } }
        clock += 25 * 60_000L
        assertTrue("an updated server is found", onMain { ahead.read(PageRef(pages.series, "s1"), first = true) } != null)
    }
}
