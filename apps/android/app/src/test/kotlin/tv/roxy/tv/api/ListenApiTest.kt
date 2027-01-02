package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/** Podcasts and audiobooks as the server sends them (docs/api/listen.md), and what the app sends back. The answers are made up, in the server's own shape. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ListenApiTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val one = """{"id":"e1","kind":"episode","title":"One","showId":"s1","showTitle":"Show","image":"pic","publishedAt":"2026-12-30T08:00:00Z","season":2,"number":"14","lengthMs":3600000,"measured":true,
        "place":{"positionMs":60000,"ofMs":3600000,"finished":false,"heardAt":"2026-12-31T08:00:00Z"},"mood":1}"""
    private val show = """{"id":"s1","title":"Show","serial":true,"episodes":9,"following":true,"new":2,"trouble":"gone"}"""
    private var refuse: Pair<Int, String>? = null
    private val server = RecordingServer { r ->
        refuse ?: when (r.path) {
            "/v1/listen" -> 200 to """{"continue":[$one],"next":[],"new":[$one],"shows":[$show],"books":[{"id":"b1","kind":"book","title":"Book","author":"W","reader":"R","year":1890}]}"""
            "/v1/listen/items/e1" -> 200 to one.dropLast(1) + ""","link":"https://a.test/1","files":[{"id":"f1","startMs":0,"lengthMs":3600000,"type":"audio/mpeg","size":9}],"chapters":[{"startMs":0,"title":"A"}],
                "notes":[{"kind":"li","spans":[{"text":"12:34","atMs":754000},{"text":"x","href":"https://a.test","bold":true}]}],"choices":{"speed":1.25,"skipStartMs":30000,"oldestFirst":false}}"""
            "/v1/listen/items/e1/place" -> if (r.method == "PUT") 200 to """{"positionMs":70000,"heardAt":"2026-12-31T09:00:00Z"}""" else 204 to ""
            "/v1/listen/shows" -> 200 to """{"id":"s9"}"""
            "/v1/listen/shows/s1" -> 200 to """{"show":$show,"about":[{"kind":"p","spans":[{"text":"About."}]}],"choices":{}}"""
            "/v1/listen/shows/s1/episodes" -> 200 to """{"episodes":[$one],"total":9}"""
            "/v1/listen/shows/s1/refresh" -> 200 to """{"show":$show}"""
            "/v1/listen/next", "/v1/listen/next/e1" -> 200 to """{"next":[$one]}"""
            "/v1/listen/choices/s1" -> 200 to """{"speed":1.1}"""
            "/v1/listen/import" -> 200 to """{"shows":[{"title":"A","url":"https://a.test/feed"}]}"""
            "/v1/listen/find" -> 200 to """{"shows":[{"title":"F","feed":"https://f.test/feed","showId":"s1"}],"books":[],"booksError":"The library of free books isn't answering."}"""
            "/v1/listen/books" -> 200 to """{"id":"b9"}"""
            else -> 204 to ""
        }
    }
    private val prefs = Prefs(context, scope).also { runBlocking { it.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) } }
    private val listen = RoxyApi(prefs).listen
    private val last get() = server.seen.last()

    @After fun close() { runBlocking { prefs.clearSession() }; server.close(); scope.cancel() }

    @Test fun `what there is, with what a later server adds left alone`() = runBlocking {
        val home = listen.home()
        assertEquals(60_000, home.`continue`.single().place!!.positionMs); assertEquals("14", home.new.single().number)
        assertTrue(home.shows.single().serial); assertEquals("gone", home.shows.single().trouble)
        assertTrue(home.books.single().isBook); assertNull("one that says no length", home.books.single().lengthMs)
        val page = listen.item("e1")
        assertEquals("s1", page.about); assertEquals(1.25f, page.choices.speed, 0f); assertEquals(false, page.choices.oldestFirst)
        assertEquals(754_000L, page.notes.single().spans[0].atMs); assertEquals("https://a.test", page.notes.single().spans[1].href)
        assertEquals(home.`continue`.single(), page.item)
        assertNull("nothing chosen is nothing said", listen.show("s1").choices.oldestFirst)
        assertEquals("The library of free books isn't answering.", listen.find(" kites ").booksError); assertEquals("q=kites", last.query)
        listen.find(""); assertEquals("", last.query)
    }

    @Test fun `a place goes with what is known of it and nothing more, under the profile it is of`() = runBlocking {
        listen.place("e1", PlaceSaid(61_500, 3_600_000, agoMs = 5000, state = "paused"), "p2")
        assertEquals("""{"positionMs":61500,"ofMs":3600000,"agoMs":5000,"state":"paused"}""", last.body)
        assertEquals("p2", last.header("X-Roxy-Profile") ?: last.headers.entries.first { "profile" in it.key }.value)
        listen.place("e1", PlaceSaid(0, 0, finished = true, agoMs = 0), "p1")
        assertEquals("""{"positionMs":0,"finished":true}""", last.body)
        listen.forget("e1"); assertEquals("DELETE /v1/listen/items/e1/place", last.method + " " + last.path)
    }

    @Test fun `only what is chosen is sent, as it was said`() = runBlocking {
        listen.choose("s1", ListenChange(speed = 1.1f)); assertEquals("""{"speed":1.1}""", last.body); assertEquals("PATCH", last.method)
        listen.choose("s1", ListenChange(skipStartMs = 30_000, oldestFirst = true)); assertEquals("""{"skipStartMs":30000,"oldestFirst":true}""", last.body)
        assertEquals(ListenChoices(1.1f, 30_000, 0, true), ListenChange(speed = 1.1f).on(ListenChoices(0f, 30_000, 0, true)))
    }

    @Test fun `shows, their episodes and what is next`() = runBlocking {
        assertEquals("s9", listen.addShow("https://a.test/feed?key=1")); assertEquals("""{"url":"https://a.test/feed?key=1","follow":true}""", last.body)
        listen.follow("s1", true); assertEquals("PUT /v1/listen/shows/s1/follow", last.method + " " + last.path)
        listen.follow("s1", false); assertEquals("DELETE", last.method)
        listen.episodes("s1", EpisodesAsked(50, 50, " a b ", "oldest", true)); assertEquals("offset=50&limit=50&q=a+b&order=oldest&unfinished=1", last.query)
        listen.episodes("s1", EpisodesAsked()); assertEquals("limit=50&order=newest", last.query)
        listen.refresh("s1", now = true); assertEquals("now=1", last.query); listen.refresh("s1", now = false); assertEquals("", last.query)
        listen.setNext(listOf("e1", "b1")); assertEquals("""{"ids":["e1","b1"]}""", last.body); assertEquals("PUT", last.method)
        listen.addNext("e1", first = true); assertEquals("""{"id":"e1","first":true}""", last.body)
        assertEquals("e1", listen.removeNext("e1").single().id); assertEquals("DELETE /v1/listen/next/e1", last.method + " " + last.path)
        assertEquals("b9", listen.addBook("free:7")); listen.removeBook("b9"); assertEquals("DELETE /v1/listen/books/b9", last.method + " " + last.path)
        assertEquals("https://a.test/feed", listen.readList("<opml/>".toByteArray()).single().url); assertEquals("<opml/>", last.body)
    }

    @Test fun `an id is part of the address, whatever is in it, and a refusal is the server's own`() = runBlocking {
        listen.removeBook("a/b c"); assertEquals("/v1/listen/books/a/b c", last.path)
        assertTrue(listen.fileUrl("a/b").endsWith("/v1/listen/files/a%2Fb")); assertTrue(listen.artUrl("k", 300).contains("/v1/listen/art/k?w="))
        refuse = 404 to """{"error":"no such endpoint"}"""
        try { listen.home(); fail("a refusal was taken for an answer") } catch (e: ApiException) { assertEquals(404, e.code) }
    }
}
