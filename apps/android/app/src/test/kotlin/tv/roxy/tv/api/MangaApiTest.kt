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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/** The manga library as the server sends it (docs/api/manga.md), and what the app sends back. The answers are made up, in the server's own shape. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MangaApiTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /** A series with everything the server can say of one, and a field of a later server's. */
    private val series = """{"id":"s1","title":"Harbour Lights","otherTitle":"Minato no Hi","year":2019,"status":"Finished","score":8.4,
        "genres":["Drama","Mystery"],"authors":[{"name":"Rin Asada","role":"Story & Art"}],"overview":"A town.","color":"#e46b5d",
        "cover":"c1","banner":"b1","anilistId":1,"addedAt":"2026-12-29T20:22:23.311Z","volumes":3,"read":1,"favorite":true,
        "readAt":"2026-12-29T21:57:40.479Z","mood":{"new":true}}"""
    private val half = """{"id":"v2","editionId":"e1","name":"Volume 2","unit":"volume","number":2,"chapterFrom":7,"chapterTo":12.5,"pages":180,
        "strip":false,"cover":"c2","addedAt":"2026-12-29T20:22:18.868Z","progress":{"page":11,"finished":false,"readAt":"2026-12-29T21:57:40.479Z"}}"""
    /** One with only what every volume has. */
    private val bare = """{"id":"v3","editionId":"e1","name":"Extra","pages":20,"strip":false,"addedAt":"2026-12-29T20:22:18.868Z"}"""

    private var refuse = 0
    private val server = RecordingServer { r ->
        if (refuse != 0) refuse to """{"error":"no such endpoint"}""" else when (r.path) {
            "/v1/manga" -> 200 to """{"continue":[{"series":$series,"volume":$half,"next":true}],"series":[$series]}"""
            "/v1/manga/shelf" -> 200 to """{"series":[{"id":"s1","title":"Harbour Lights","volumes":[$half,$bare],"backs":["n1"]}]}"""
            "/v1/manga/series/s1" -> 200 to """{"series":$series,"editions":[{"id":"e1","name":"Main edition","kind":"main","volumes":[$half,$bare],"backs":["n1"]}],
                "continue":{"volume":$half,"next":false},"choices":{"mode":"single","direction":"","shifted":true,"editionId":"e1","favorite":true},"anime":[{"id":"it","type":"series","title":"Harbour"}]}"""
            "/v1/manga/volumes/v2" -> 200 to """{"series":$series,"volume":$half,"edition":{"id":"e1","name":"Main edition","kind":"main","of":3},
                "pages":[[700,1000],[1400,1000],[0,0]],"chapters":[{"page":0,"name":"Chapter 7"},{"page":2,"name":"Chapter 8","title":"Rain"}],
                "choices":{"mode":"","direction":"ltr","shifted":false,"editionId":"","favorite":false},"version":"abc","next":$bare}"""
            "/v1/manga/series/s1/choices" -> 200 to """{"mode":"strip","direction":"","shifted":false,"editionId":"","favorite":true}"""
            "/v1/manga/volumes/v2/progress" -> 200 to """{"saved":true}"""
            "/v1/manga/read" -> 204 to ""
            else -> 404 to """{"error":"no such endpoint"}"""
        }
    }
    private val prefs = Prefs(context, scope).also { runBlocking { it.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) } }
    private val manga = RoxyApi(prefs).manga

    @After fun close() { runBlocking { prefs.clearSession() }; server.close(); scope.cancel() }

    @Test fun `the home, with what a later server adds left alone`() = runBlocking {
        val home = manga.home()
        val one = home.`continue`.single()
        assertTrue(one.next)
        assertEquals(listOf("Harbour Lights", "Minato no Hi", 2019, 8.4, "b1"), one.series.run { listOf(title, otherTitle, year, score, banner) })
        assertEquals(MangaProgress(11, false, "2026-12-29T21:57:40.479Z"), one.volume.progress)
        assertEquals("p1", server.seen.single().header("X-Roxy-Profile"))
        assertEquals(listOf("v2", "v3"), manga.shelf().single().volumes.map { it.id })
        Unit
    }

    @Test fun `a series and a volume`() = runBlocking {
        val page = manga.series("s1")
        assertEquals(12.5, page.editions.single().volumes.first().chapterTo!!, 0.0)
        assertNull(page.editions.single().volumes[1].progress)
        assertEquals(MangaChoices("single", "", true, "e1", true), page.choices)
        assertEquals("it", page.anime.single().id)
        val v = manga.volume("v2")
        assertEquals(listOf(PageSize(700, 1000), PageSize(1400, 1000), PageSize(0, 0)), v.sizes)
        assertEquals(listOf(false, true, false), v.sizes.map { it.wide })
        assertEquals("Rain", v.chapters[1].title)
        assertEquals("v3", v.next?.id)
        assertNull(v.previous)
    }

    @Test fun `only what was changed is sent`() = runBlocking {
        assertEquals("strip", manga.choose("s1", MangaChange(mode = "strip")).mode)
        assertEquals("PATCH" to """{"mode":"strip"}""", server.seen.last().let { it.method to it.body })
        manga.choose("s1", MangaChange(shifted = false, favorite = true, direction = ""))
        assertEquals("""{"direction":"","shifted":false,"favorite":true}""", server.seen.last().body)
        manga.mark(listOf("v2", "v3"), read = false)
        assertEquals("""{"volumes":["v2","v3"],"read":false}""", server.seen.last().body)
    }

    @Test fun `a place is told with its time and as its reader's`() = runBlocking {
        manga.progress("v2", 12, "2026-12-29T10:00:00Z", profileId = "p9")
        val r = server.seen.single()
        assertEquals("PUT /v1/manga/volumes/v2/progress", r.method + " " + r.path)
        assertEquals("""{"page":12,"readAt":"2026-12-29T10:00:00Z"}""", r.body)
        assertEquals("p9", r.header("X-Roxy-Profile"))
    }

    @Test fun `the addresses of pictures`() {
        assertEquals(server.url + "/v1/manga/art/c1?w=320", manga.artUrl("c1", 300))
        assertEquals(server.url + "/v1/manga/backs/n1?x=2", manga.backsUrl("n1", sharp = true))
        assertEquals(server.url + "/v1/manga/backs/n1", manga.backsUrl("n1", sharp = false))
        assertEquals(server.url + "/v1/manga/volumes/v2/pages/4?v=abc", manga.pageUrl("v2", 4, "abc", 0))
        assertEquals(server.url + "/v1/manga/volumes/v2/pages/4?v=abc&w=960", manga.pageUrl("v2", 4, "abc", 960))
    }

    @Test fun `a server from before manga has none, one that fails says nothing`() = runBlocking {
        assertTrue(manga.hasAny())
        refuse = 404
        assertFalse(manga.hasAny())
        refuse = 503
        assertEquals(503, runCatching { manga.hasAny() }.exceptionOrNull().let { (it as ApiException).code })
    }
}
