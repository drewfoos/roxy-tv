package tv.roxy.tv.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the app keeps about its sides (ui/phone/Sides.kt): the side last used, which it
 * opens on, and whether the server has music, which the hat goes by before the server has
 * answered. What is on disk is read by a second [Prefs], as the next start would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SidePrefsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)

    @After fun stop() {
        // As found: the store is one per process, and other classes read it.
        runBlocking { prefs.setSide("video"); prefs.setHasMusic(false); prefs.setHasManga(false); prefs.setMangaLook(tv.roxy.tv.manga.MangaLook()); prefs.clearSession() }
        scope.cancel()
    }

    // Memory says so at once, not when the file has been read back: the hat must not offer
    // the old server's music on the sign-in page of the next.
    @Test fun signingOutForgetsTheMusicBeforeTheFileIsReadBack() {
        // A Prefs whose own scope never runs: nothing mirrors the file into memory.
        val idle = CoroutineScope(SupervisorJob() + kotlinx.coroutines.test.StandardTestDispatcher())
        val p = Prefs(context, idle)
        runBlocking { p.setHasMusic(true) }
        assertEquals(true, p.hasMusic.value)
        runBlocking { p.clearSession() }
        assertEquals(false, p.hasMusic.value)
        idle.cancel()
    }

    private fun <T> nextStart(read: (Prefs) -> T): T = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).let { s -> read(Prefs(context, s)).also { s.cancel() } }

    @Test fun anAppNeverSwitchedOpensOnTheShowsAndOffersNoMusic() {
        assertEquals("video" to false, prefs.side.value to prefs.hasMusic.value)
    }

    @Test fun theSideLastUsedIsWhereTheNextStartOpens() {
        runBlocking { prefs.setSide("music") }
        assertEquals("music", prefs.side.value)
        assertEquals("music", nextStart { it.side.value })
        runBlocking { prefs.setSide("video") }
        assertEquals("video", nextStart { it.side.value })
    }

    @Test fun whetherTheServerHasMusicIsKnownAtTheNextStartBeforeItAnswers() {
        runBlocking { prefs.setHasMusic(true) }
        assertEquals(true, nextStart { it.hasMusic.value })
        runBlocking { prefs.setHasMusic(false) }
        assertEquals(false, nextStart { it.hasMusic.value })
    }

    // Signed out and in to another server: whether there is music is that server's to say.
    @Test fun signingOutForgetsThatTheServerHadMusicAndKeepsTheSide() {
        runBlocking {
            prefs.saveSession(Session(serverUrl = "http://server.test", token = "t"))
            prefs.setHasMusic(true)
            prefs.setSide("music")
            prefs.clearSession()
        }
        assertEquals("on disk", false, nextStart { it.hasMusic.value })
        assertEquals("the side is the device's habit, not the server's: kept, and not shown while there is no music", "music", nextStart { it.side.value })
    }

    // Manga by the same rules, and how it is shown on this phone.
    @Test fun whetherTheServerHasMangaIsKnownAtTheNextStartAndForgottenAtASignOut() {
        assertEquals(false, prefs.hasManga.value)
        runBlocking { prefs.saveSession(Session(serverUrl = "http://server.test", token = "t")); prefs.setHasManga(true) }
        assertEquals(true, nextStart { it.hasManga.value })
        val idle = CoroutineScope(SupervisorJob() + kotlinx.coroutines.test.StandardTestDispatcher())
        val p = Prefs(context, idle)
        runBlocking { p.setHasManga(true); p.clearSession() }
        assertEquals("in memory at once", false, p.hasManga.value)
        idle.cancel()
        assertEquals("on disk", false, nextStart { it.hasManga.value })
    }

    @Test fun howMangaIsShownIsKeptOnThePhone() {
        val mine = tv.roxy.tv.manga.MangaLook(shelf = false, sort = "added", back = "white")
        runBlocking { prefs.setMangaLook(mine) }
        assertEquals(mine, nextStart { it.mangaLook.value })
        assertEquals("words of a later app", tv.roxy.tv.manga.MangaLook(shelf = false), tv.roxy.tv.manga.MangaLook.of("""{"shelf":false,"glow":{"a":1}}"""))
        assertEquals("nothing that can be read", tv.roxy.tv.manga.MangaLook(), tv.roxy.tv.manga.MangaLook.of("{"))
    }
}
