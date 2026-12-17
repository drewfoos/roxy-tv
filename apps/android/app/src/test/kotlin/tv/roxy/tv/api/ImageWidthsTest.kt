package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import java.io.File

/**
 * Pictures are asked for at the server's own widths, so everything sent the same copy asks
 * the same address: one download, one copy on disk. Asked at its own width each, one cover
 * was fetched and decoded three times (the mini-player's 163 px, the blurred background's
 * 240 px, a car's 320 px: all the server's 320 px copy).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageWidthsTest {
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @After fun signOut() = runBlocking { app.prefs.clearSession() }

    @Test fun theWidthsAreTheServers() {
        // The server's list, as its source has it (the app's tests run in apps/android/app).
        val source = File("../../../server/internal/imaging/widths.go").readText()
        val listed = Regex("""var Widths = \[]int\{([^}]*)}""").find(source)?.groupValues?.get(1)
            ?: error("Widths not found in the server's imaging/widths.go")
        assertEquals(listed.split(",").map { it.trim().toInt() }, SERVER_IMAGE_WIDTHS.toList())
    }

    @Test fun widthsThatGetTheSameCopyAskTheSameAddress() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://roxy.example", token = "t", profileId = "p1")) }
        val music = app.api.music
        val art = "4e9b258371eb147185f6489d7aa5f204653ebc42"
        val covers = listOf(163, 240, 320).map { music.artUrl(art, it) }
        assertEquals("the mini-player's, the background's and a car's cover", 1, covers.toSet().size)
        assertEquals("http://roxy.example/v1/music/art/$art?w=320", covers.first())
        assertEquals("http://roxy.example/v1/music/art/$art?w=160", music.artUrl(art, 96))
        assertEquals("past the largest: the largest", "http://roxy.example/v1/music/art/$art?w=3840", music.artUrl(art, 5000))
        val item = Item(id = "i1", type = "series", title = "Show", images = mapOf("poster" to "/v1/items/i1/images/poster?v=1"))
        val posters = listOf(360, 451, 480).map { app.api.imageUrl(item, "poster", it) }
        assertEquals("Browse's, Home's and the server's 480", 1, posters.toSet().size)
        assertEquals("http://roxy.example/v1/items/i1/images/poster?v=1&w=480", posters.first())
    }
}
