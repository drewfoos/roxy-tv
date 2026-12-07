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

/**
 * An episode's comments as the server sends them (it reads them from Trakt): the app asks
 * for a page in an order the server has, and reads the answer as it is. Whether a server
 * shows comments at all is in what it says of the login, and is kept with the login.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class CommentsApiTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    @Volatile private var commentsOn = true
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/auth/me" -> 200 to (if (commentsOn) """{"id":"u","name":"somebody","comments":true}""" else """{"id":"u","name":"somebody"}""")
            "/v1/items/e3/comments" -> 200 to """{"enabled":true,"source":"trakt","url":"https://trakt.tv/shows/the-show/seasons/1/episodes/3","known":true,
                "sort":"likes","sorts":["likes","newest","oldest","replies"],"page":1,"pages":3,"total":42,
                "comments":[{"id":8,"parts":[{"text":"The best one. "},{"text":"She wins.","spoiler":true}],"spoiler":false,"likes":17,"replies":2,
                  "createdAt":"2019-01-25T08:30:00Z","user":"Sean R","rating":9},
                 {"id":9,"parts":[{"text":"All of it."}],"spoiler":true,"review":true,"likes":0,"replies":0,"createdAt":"2020-02-02T00:00:00Z","user":"A Trakt user"}]}"""
            "/v1/items/off/comments" -> 200 to """{"enabled":false,"known":false,"page":0,"pages":0,"total":0,"comments":[]}"""
            "/v1/items/busy/comments" -> 200 to """{"enabled":true,"known":false,"problem":"busy","page":1,"pages":0,"total":0,"comments":[]}"""
            "/v1/comments/8/replies" -> 200 to """{"enabled":true,"known":true,"page":1,"pages":1,"total":1,"comments":[{"id":11,"parts":[{"text":"Agreed."}],"spoiler":false,"likes":1,"replies":0,"createdAt":"2019-01-25T09:00:00Z","user":"Kim"}]}"""
            "/v1/settings/trakt" -> when {
                r.method == "GET" -> 200 to """{"clientId":"••••••••","enabled":true}"""
                r.body.contains("refused") -> 400 to """{"error":"Trakt refused this key.","code":"trakt_key"}"""
                else -> 200 to """{"clientId":"••••••••","enabled":true}"""
            }
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "account-token")) }
    }

    @After fun stop() { server.close(); scope.cancel() }

    private fun asked(path: String) = server.seen.last { it.path == path }.query

    @Test fun aPageOfCommentsIsReadAsTheServerSendsIt() {
        val p = runBlocking { api.comments("e3") }
        assertEquals("the default is the most liked first", "sort=likes&page=1", asked("/v1/items/e3/comments"))
        assertTrue(p.enabled && p.known)
        assertEquals(listOf(3, 42), listOf(p.pages, p.total))
        assertEquals("https://trakt.tv/shows/the-show/seasons/1/episodes/3", p.url)
        val c = p.comments.first()
        assertEquals(listOf(CommentPart("The best one. "), CommentPart("She wins.", spoiler = true)), c.parts)
        assertEquals(listOf<Any?>(8L, 17, 2, "Sean R", 9, false, false), listOf(c.id, c.likes, c.replies, c.user, c.rating, c.spoiler, c.review))
        val whole = p.comments[1]
        assertTrue(whole.spoiler && whole.review)
        assertNull("a comment whose writer gave no rating", whole.rating)
    }

    @Test fun theOrderAndPageAskedForAreOnesTheServerHas() {
        runBlocking { api.comments("e3", sort = "newest", page = 2) }
        assertEquals("sort=newest&page=2", asked("/v1/items/e3/comments"))
        // Whatever reaches the call, the address holds one of the four orders and a real page.
        runBlocking { api.comments("e3", sort = "likes&x=1", page = -4) }
        assertEquals("sort=likes&page=1", asked("/v1/items/e3/comments"))
    }

    @Test fun aServerWithoutAKeyAndATraktThatAsksForAPauseAreAnswersNotErrors() {
        val off = runBlocking { api.comments("off") }
        assertFalse(off.enabled)
        assertTrue(off.comments.isEmpty())
        val busy = runBlocking { api.comments("busy") }
        assertEquals("busy", busy.problem)
        assertFalse(busy.known)
    }

    @Test fun repliesAreRead() {
        val r = runBlocking { api.commentReplies(8) }
        assertEquals("page=1", asked("/v1/comments/8/replies"))
        assertEquals(listOf("Agreed."), r.comments.map { it.parts.single().text })
    }

    // The owner's key: read as on or off (the key itself comes back as dots), saved as the
    // server expects it, and a key Trakt refuses comes back as the server's own words.
    @Test fun theKeysSettingIsReadAndSaved() {
        assertTrue(runBlocking { api.traktSettings() }.enabled)
        assertTrue(runBlocking { api.saveTraktSettings("my-client-id") }.enabled)
        val put = server.seen.last { it.path == "/v1/settings/trakt" }
        assertEquals("PUT", put.method)
        assertEquals("""{"clientId":"my-client-id"}""", put.body)
        val refused = runCatching { runBlocking { api.saveTraktSettings("refused-key") } }.exceptionOrNull() as ApiException
        assertEquals("Trakt refused this key.", refused.message)
        assertEquals("trakt_key", refused.errorCode)
    }

    // Whether the server shows comments is what it says of the login; kept with the login,
    // so the next start knows before the server has answered, and gone with it at sign-out.
    @Test fun whetherTheServerShowsCommentsIsKeptWithTheLogin() {
        assertFalse("a login that has not heard yet", prefs.session.value.comments)
        runBlocking { prefs.setComments(api.me().comments) }
        assertTrue(prefs.session.value.comments)
        assertTrue("read back from the file", fromFile().comments)

        commentsOn = false // an older server says nothing: that is "no"
        runBlocking { prefs.setComments(api.me().comments) }
        assertFalse(prefs.session.value.comments)

        runBlocking { prefs.setComments(true); prefs.clearSession() }
        assertFalse("signed out", prefs.session.value.comments)
        assertFalse("and the file says so too: the next login starts without it", fromFile().comments)
    }

    /** The session as a newly started app reads it from the file. */
    private fun fromFile(): Session {
        val other = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        return Prefs(context, other).session.value.also { other.cancel() }
    }
}
