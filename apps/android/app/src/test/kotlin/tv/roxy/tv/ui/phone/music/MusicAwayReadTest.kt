package tv.roxy.tv.ui.phone.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptLibrary
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptState

/**
 * How the Library's lists and the search read with the server away (offline audit
 * 2026-12-20, OM-2): what is kept on the phone, at once and without asking the server, in
 * place of what the server gave before; and the server's own again once it is back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicAwayReadTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv1"}"""
            "/v1/music/tracks" -> 200 to """{"total":2,"tracks":[{"id":"t1","title":"Blue Hour"},{"id":"t9","title":"Glasshouse"}]}"""
            "/v1/music/search" -> 200 to """{"artists":[],"albums":[],"tracks":[{"id":"t9","title":"Glasshouse"}]}"""
            "/v1/music/tracks/t1/lyrics" -> 200 to """{"source":"lrc","synced":false,"lines":[{"ms":0,"text":"From the server"}]}"""
            "/v1/music/tracks/t2/lyrics" -> 404 to """{"error":"none"}"""
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    @Volatile private var away = false
    private val kept = KeptLibrary(KeptIndex(mapOf("t1" to KeptSong(MusicTrack(id = "t1", title = "Blue Hour", artist = "Kite"), setOf(KEPT_ALONE), KeptState.Kept))))

    @Before fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p", serverId = "srv1")) }
    }

    @After fun stop() {
        runBlocking { prefs.clearSession() }
        Dispatchers.resetMain(); server.close(); scope.cancel()
    }

    private fun asked(path: String) = server.seen.count { it.path == path }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError(what)
            Thread.sleep(10)
        }
    }

    @Test fun theLibraryAwayIsWhatIsOnThePhoneNotWhatTheServerGaveBefore() {
        val vm = MusicLibraryViewModel(RoxyApi(prefs).music, away = { away }, kept = { kept })
        vm.show()
        waitFor("the server's songs") { vm.songs.list.value.rows?.size == 2 }
        away = true
        vm.show(again = true)
        val list = vm.songs.list.value
        assertEquals("only what is kept: Glasshouse cannot play on a plane", listOf("t1"), list.rows?.map { it.id })
        assertTrue("and it says so", list.onPhone)
        assertEquals("the server was not waited for", 1, asked("/v1/music/tracks"))
        // A list read while the server was there and shown again away without asking for it anew (the page's chips): the same.
        away = false
        vm.show(again = true)
        waitFor("the server's songs") { vm.songs.list.value.rows?.size == 2 && !vm.songs.list.value.onPhone }
        away = true
        vm.show()
        assertEquals("shown again away, it is what is on the phone", listOf("t1"), vm.songs.list.value.rows?.map { it.id })
        // Back: the server's own list again.
        away = false
        vm.show(again = true)
        waitFor("the server's songs again") { vm.songs.list.value.rows?.size == 2 && !vm.songs.list.value.onPhone }
    }

    @Test fun theSearchAwayLooksAmongWhatIsOnThePhone() {
        val vm = MusicSearchViewModel(RoxyApi(prefs).music, restMs = 10, away = { away }, kept = { kept })
        away = true
        vm.type("blue")
        val found = vm.found.value as Found.Results
        assertTrue(found.onPhone)
        assertEquals(listOf("t1"), found.found.tracks.map { it.id })
        Thread.sleep(100)
        assertEquals("nobody was asked", 0, asked("/v1/music/search"))
        away = false
        vm.again()
        waitFor("the server's answer once it is back") { (vm.found.value as? Found.Results)?.let { !it.onPhone && it.found.tracks.firstOrNull()?.id == "t9" } == true }
    }

    // OM-4: a kept song's words and shape are kept with it, and read with the server away.
    @Test fun aKeptSongsWordsAreTheServersAndWithTheServerAwayItsKeptOnes() = runBlocking {
        val music = RoxyApi(prefs).music
        music.keptLyrics = { id -> if (id == "t1" || id == "t2") tv.roxy.tv.api.Lyrics("lrc", lines = listOf(tv.roxy.tv.api.LyricLine(0, "Kept"))) else null }
        assertEquals("the server's while it answers", "From the server", music.lyrics("t1").lines.single().text)
        assertTrue("a refusal is the server's word, not a reason for the kept words", runCatching { music.lyrics("t2") }.exceptionOrNull() is tv.roxy.tv.api.ApiException)
        server.close()
        assertEquals("no answer: the words kept with it", "Kept", music.lyrics("t1").lines.single().text)
        assertTrue("and none kept: the failure stands", runCatching { music.lyrics("t3") }.isFailure)
    }
}
