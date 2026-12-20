package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * Music Discover as the server sends it (docs/api/music-discover.md): the app reads each
 * answer as it is, names a thing of the source's in an address without letting it be more
 * than a name, sends a get what the card shows, and tells the hearts of every song of the
 * library that comes inside a card or a get. The answers here are made up, in the
 * server's own shape.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicDiscoverApiTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun song(id: String, favorite: Boolean = false) =
        """{"id":"$id","title":"Song $id","artist":"Kite","artistId":"ar-2","durationMs":95000,"container":"opus","codec":"opus","lossless":false,"size":3800000,"favorite":$favorite,"playCount":0,"addedAt":"2026-12-19T07:08:09Z"}"""

    private val suggested = """{"kind":"song","ref":"s:one=1","key":"k-one","title":"One","artists":[{"name":"Mara Voss","ref":"a-mara"},{"name":"Kite"}],
        "album":{"title":"Tidelands","ref":"b-tide"},"seconds":201,"year":2021,"art":"p-one","why":"like Blue Hour"}"""
    private val getting = """{"kind":"song","ref":"s-two","key":"k-two","title":"Two","artists":[{"name":"Kite","ref":"a-kite"}],"seconds":180,"art":"p-two",
        "get":{"id":"g2","ref":"s-two","key":"k-two","title":"Two","artist":"Kite","state":"fetching","progress":0.4,"createdAt":"2026-12-19T20:00:00Z","updatedAt":"2026-12-19T20:00:05Z"}}"""
    private val arrived = """{"kind":"song","ref":"s-three","key":"k-three","title":"Three","artists":[{"name":"Kite"}],
        "get":{"id":"g3","ref":"s-three","key":"k-three","title":"Three","artist":"Kite","state":"done","trackId":"t-three","track":${song("t-three")},"createdAt":"2026-12-19T19:00:00Z","updatedAt":"2026-12-19T19:01:00Z"},
        "track":${song("t-three")}}"""
    private val album = """{"kind":"album","ref":"b-new","key":"k-new","title":"A New Single","artists":[{"name":"Joost","ref":"a-joost"}],"year":2026,"release":"single","songs":2,"art":"p-new","why":"new from Joost"}"""
    private val artist = """{"kind":"artist","ref":"a-other","key":"k-other","title":"Someone Else","art":"p-other","inLibrary":true}"""
    private val later = """{"id":"g9","ref":"s-nine","key":"k-nine","title":"Nine","artist":"Kite","album":"Tidelands","seconds":200,"art":"p-nine","state":"later","reason":"refused",
        "message":"The source is being held back where it gets songs. It will try again later.","retryAt":"2026-12-19T22:30:00Z","createdAt":"2026-12-19T20:00:00Z","updatedAt":"2026-12-19T20:01:00Z"}"""

    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/music/discover" -> 200 to """{"source":{"name":"Stand-in source","problem":"later","canGet":true,"canSearch":true},"making":true,
                "rows":[{"key":"history","title":"From your history","items":[$suggested,$getting,$arrived]},{"key":"more","title":"More from artists you play","items":[$album]},{"key":"like:ar-1","title":"Artists like Joost","items":[$artist]}],
                "gets":[$later],"limits":{"atOnce":3,"perDay":50,"underWay":1,"today":4}}"""
            "/v1/music/discover/search" -> 200 to (if (r.query.contains("only")) """{"songs":[$suggested],"albums":[],"artists":[],"canGet":false}""" else """{"songs":[$suggested],"albums":[$album],"artists":[$artist],"canGet":true}""")
            "/v1/music/discover/artists/a:b=c@d+e,f~g.h" -> 200 to """{"artist":$artist,"songs":[$suggested,$arrived],"albums":[],"singles":[$album],"similar":[$artist],"canGet":true}"""
            "/v1/music/discover/artists/nobody" -> 404 to """{"error":"The music source does not know that.","code":"not_found"}"""
            "/v1/music/discover/albums/b-new" -> 200 to """{"album":$album,"songs":[$arrived,$suggested],"canGet":false}"""
            "/v1/music/discover/songs/s:one=1/similar" -> 200 to """{"song":$suggested,"items":[$getting,$arrived],"canGet":false}"""
            "/v1/music/discover/gets" -> if (r.method == "POST") when {
                r.body.contains("\"s-full\"") -> 429 to """{"error":"3 songs are being fetched for you already. Wait for one to arrive.","code":"too_many_gets","limit":"at_once"}"""
                r.body.contains("\"s-has\"") -> 409 to """{"error":"That song is already in the library.","code":"in_library","trackId":"t-has"}"""
                else -> 202 to """{"id":"g1","ref":"s:one=1","key":"k-one","title":"One","artist":"Mara Voss, Kite","state":"queued","createdAt":"2026-12-19T21:00:00Z","updatedAt":"2026-12-19T21:00:00Z"}"""
            } else 200 to """{"gets":[$later,{"id":"g3","ref":"s-three","key":"k-three","title":"Three","artist":"Kite","state":"found","trackId":"t-found","track":${song("t-found", favorite = true)}}],"limits":{"atOnce":3,"perDay":50,"underWay":1,"today":4}}"""
            "/v1/music/discover/gets/g 1" -> 204 to ""
            "/v1/music/discover/hide" -> 204 to ""
            "/v1/auth/me" -> 200 to """{"id":"u1","name":"drew","isAdmin":true,"comments":false,"musicDiscover":true}"""
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private val music get() = api.music

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "account-token", profileId = "p-1")) }
    }

    // Signed out again: the store a sign-in is kept in outlives this class (one per process), and the next one would start on a server that is gone.
    @After fun stop() { runBlocking { prefs.clearSession() }; server.close(); scope.cancel() }

    @Test fun theRowsAreReadAsTheServerSendsThem() {
        val page = runBlocking { music.discover() }
        assertEquals(DiscoverSource(name = "Stand-in source", problem = "later", canGet = true, canSearch = true), page.source)
        assertTrue("the server is still making rows", page.making)
        assertEquals(listOf("history", "more", "like:ar-1"), page.rows.map { it.key })
        assertEquals(DiscoverLimits(atOnce = 3, perDay = 50, underWay = 1, today = 4), page.limits)
        val one = page.rows[0].items[0]
        assertEquals(listOf("song", "s:one=1", "k-one", "One"), listOf(one.kind, one.ref, one.key, one.title))
        assertEquals("an artist the source has no page for has no ref", listOf(DiscoverNamed("Mara Voss", "a-mara"), DiscoverNamed("Kite", null)), one.artists)
        assertEquals("Mara Voss, Kite", one.credit)
        assertEquals(listOf<Any?>(DiscoverAlbumOf("Tidelands", "b-tide"), 201, 2021, "p-one", "like Blue Hour"), listOf(one.album, one.seconds, one.year, one.art, one.why))
        assertNull("a suggestion is not a row of the library", one.track)
        assertNull(one.get)
        val two = page.rows[0].items[1].get!!
        assertEquals(listOf<Any?>("g2", "fetching", 0.4, true, false), listOf(two.id, two.state, two.progress, two.underWay, two.arrived))
        val three = page.rows[0].items[2]
        assertEquals("the song that arrived is the library's own", "t-three", three.track?.id)
        assertEquals(listOf<Any?>("done", true, "t-three"), listOf(three.get?.state, three.get?.arrived, three.get?.track?.id))
        val al = page.rows[1].items[0]
        assertEquals(listOf<Any?>("album", "single", 2, 2026, "new from Joost"), listOf(al.kind, al.release, al.songs, al.year, al.why))
        assertEquals(listOf<Any?>("artist", "Someone Else", true), page.rows[2].items[0].let { listOf(it.kind, it.title, it.inLibrary) })
        val held = page.gets.single()
        assertEquals(listOf<Any?>("later", "refused", "2026-12-19T22:30:00Z", true), listOf(held.state, held.reason, held.retryAt, held.underWay))
        assertEquals("The source is being held back where it gets songs. It will try again later.", held.message)
        assertEquals("a song and an album of one key are two things", listOf("song:k-one", "album:k-new"), listOf(one.name, al.name))
    }

    @Test fun whatTheServerLeavesOutIsNotMadeUp() {
        val found = runBlocking { music.discoverSearch("kite") }
        assertEquals("q=kite", server.seen.last().query)
        assertEquals(listOf(1, 1, 1), listOf(found.songs.size, found.albums.size, found.artists.size))
        val a = found.artists.single()
        assertEquals(listOf<Any?>(emptyList<DiscoverNamed>(), null, null, null, null, null), listOf(a.artists, a.album, a.seconds, a.year, a.why, a.get))
        assertFalse(found.isEmpty)
        assertTrue(DiscoverFound().isEmpty)
        // Every answer with cards says beside them whether the source fetches: where it does not, no Get is shown.
        assertTrue(found.canGet)
        assertFalse(runBlocking { music.discoverSearch("only suggests") }.canGet)
    }

    @Test fun aNameOfTheSourcesIsOnePartOfAnAddressWhateverItHolds() {
        // A ref is the source's to choose, of a few plain characters: each of them goes into the path as that character and no more.
        val page = runBlocking { music.discoverArtist("a:b=c@d+e,f~g.h") }
        assertEquals("/v1/music/discover/artists/a:b=c@d+e,f~g.h", server.seen.last().path)
        assertEquals(listOf(2, 0, 1, 1), listOf(page.songs.size, page.albums.size, page.singles.size, page.similar.size))
        assertTrue(page.canGet)
        val like = runBlocking { music.discoverSimilar("s:one=1") }
        assertEquals("/v1/music/discover/songs/s:one=1/similar", server.seen.last().path)
        assertEquals(listOf("One", "Two", "Three"), listOf(like.song.title) + like.items.map { it.title })
        assertFalse(like.canGet)
        val album = runBlocking { music.discoverAlbum("b-new") }
        assertEquals(listOf("Three", "One"), album.songs.map { it.title })
        assertFalse("a source that does not fetch", album.canGet)
        runBlocking { music.discoverGiveUp("g 1") }
        assertEquals(listOf("DELETE", "/v1/music/discover/gets/g 1"), server.seen.last().let { listOf(it.method, it.path) })
    }

    @Test fun aRefusalComesWithItsNameAndItsWordsForAPerson() {
        try {
            runBlocking { music.discoverArtist("nobody") }
            fail("an artist the source does not know is a refusal")
        } catch (e: ApiException) {
            assertEquals(listOf<Any?>(404, "not_found", "The music source does not know that."), listOf(e.code, e.errorCode, e.message))
        }
    }

    @Test fun aGetIsAskedForByItsRefWithWhatTheCardShows() {
        val card = runBlocking { music.discover() }.rows[0].items[0]
        val got = runBlocking { music.discoverGet(card) }
        val sent = server.seen.last { it.method == "POST" }
        assertEquals("/v1/music/discover/gets", sent.path)
        // What the card shows goes with its ref: the server uses it when it no longer remembers the card.
        assertEquals("""{"ref":"s:one=1","title":"One","artists":["Mara Voss","Kite"],"album":"Tidelands","seconds":201,"art":"p-one"}""", sent.body)
        assertEquals(listOf("g1", "queued", "k-one"), listOf(got.id, got.state, got.key))
        assertEquals("the profile's own", "p-1", sent.header("X-Roxy-Profile"))
        // A card that says little sends little, and nothing made up.
        runBlocking { music.discoverGet(DiscoverCard(ref = "s-bare", title = "Bare")) }
        assertEquals("""{"ref":"s-bare","title":"Bare","artists":[]}""", server.seen.last().body)
    }

    @Test fun aGetThatIsRefusedSaysWhichRefusalItIs() {
        for ((ref, want) in listOf("s-full" to listOf<Any?>(429, "too_many_gets", "3 songs are being fetched for you already. Wait for one to arrive."), "s-has" to listOf<Any?>(409, "in_library", "That song is already in the library."))) {
            try {
                runBlocking { music.discoverGet(DiscoverCard(ref = ref, title = "X")) }
                fail("$ref is refused")
            } catch (e: ApiException) {
                assertEquals(want, listOf(e.code, e.errorCode, e.message))
            }
        }
    }

    @Test fun notInterestedNamesTheThingAndUndoSaysSo() {
        val page = runBlocking { music.discover() }
        runBlocking { music.discoverHide(page.rows[0].items[0]) }
        assertEquals("""{"kind":"song","title":"One","artists":["Mara Voss","Kite"]}""", server.seen.last().body)
        runBlocking { music.discoverHide(page.rows[2].items[0], undo = true) }
        assertEquals("""{"kind":"artist","title":"Someone Else","artists":[],"undo":true}""", server.seen.last().body)
        assertEquals(listOf("POST", "/v1/music/discover/hide"), server.seen.last().let { listOf(it.method, it.path) })
    }

    @Test fun aPicturesAddressIsTheServersOwnCopyAtOneOfItsWidths() {
        assertEquals(server.url + "/v1/music/discover/art/p-one", music.discoverArtUrl("p-one"))
        assertEquals("the server's width at or above the one drawn", server.url + "/v1/music/discover/art/p-one?w=320", music.discoverArtUrl("p-one", 294))
        assertEquals(server.url + "/v1/music/discover/art/p-one?w=160", music.discoverArtUrl("p-one", 160))
        // A key is a name of the source's, with its few signs: one part of the address, each sign written so that it is nothing else.
        assertEquals(server.url + "/v1/music/discover/art/p%3Aa%3Db%40c%2Bd%2Ce%7Ef.g", music.discoverArtUrl("p:a=b@c+d,e~f.g"))
        assertNull("no picture", music.discoverArtUrl(null))
        // Anything that is no key is no picture: it would otherwise go into an address as it is.
        for (bad in listOf("", "../../etc/passwd", "p one", "p/one", "p?w=1", "p#x", ".hidden", "p%2Fone", "https://elsewhere.example/p.jpg", "p".repeat(201))) assertNull(bad, music.discoverArtUrl(bad, 320))
    }

    @Test fun theHeartsAreToldOfEveryLibrarySongThatComesInsideACardOrAGet() {
        // A song that arrived is a row of the library like any other: a heart pressed on it must give way to the server's word.
        val told = ArrayList<Pair<String, List<Pair<String, Boolean>>>>()
        var ticks = 0L
        music.tick = { ++ticks }
        music.rowsSeen = { _, kind, rows -> told += kind to rows }
        fun ids(read: suspend () -> Unit): List<String> { told.clear(); runBlocking { read() }; return told.filter { it.first == "track" }.flatMap { it.second }.map { it.first }.distinct() }
        assertEquals("the rows' cards and their gets", listOf("t-three"), ids { music.discover() })
        assertEquals(listOf("t-three"), ids { music.discoverArtist("a:b=c@d+e,f~g.h") })
        assertEquals(listOf("t-three"), ids { music.discoverAlbum("b-new") })
        assertEquals(listOf("t-three"), ids { music.discoverSimilar("s:one=1") })
        assertEquals("the list of gets", listOf("t-found"), ids { music.discoverGets() })
        assertEquals("with what the server says of its heart", listOf("t-found" to true), told.single().second)
        assertEquals("a search that found no song of the library tells of none", emptyList<String>(), ids { music.discoverSearch("kite") })
    }

    @Test fun theServerSaysWhetherItHasAMusicSource() {
        assertTrue(runBlocking { api.me() }.musicDiscover)
        // An older server says nothing of it: there is none.
        assertFalse(MeResponse(id = "u1").musicDiscover)
        // And the app keeps what it said with the sign-in, as it keeps the comments' switch.
        runBlocking { prefs.setMusicDiscover(true) }
        assertTrue(prefs.session.value.musicDiscover)
        runBlocking { prefs.clearSession() }
        assertFalse("another sign-in may be to a server with none", prefs.session.value.musicDiscover)
    }
}
