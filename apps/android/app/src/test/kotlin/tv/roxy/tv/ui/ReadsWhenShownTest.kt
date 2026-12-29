package tv.roxy.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.detail.seriesPages
import tv.roxy.tv.ui.phone.PhoneMovie
import tv.roxy.tv.ui.phone.PhoneSeries
import tv.roxy.tv.ui.phone.music.MusicAlbumPage
import tv.roxy.tv.ui.phone.music.MusicArtistPage
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * A page is read as it is put up, not once it has slid in: Navigation keeps a page at
 * "started" until its way in has ended, and a series' page stood a third of a second
 * without the episodes that were at hand (measured 2026-12-28: 425 ms from the press,
 * whatever the line).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xhdpi")
class ReadsWhenShownTest {
    @get:Rule val compose = createComposeRule()

    /** A page as Navigation has it while it slides in. */
    private class Page : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }
        override val lifecycle: Lifecycle get() = registry
    }

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val show = """{"id":"s1","type":"series","title":"The Show"}"""
    private val film = """{"id":"f1","type":"movie","title":"The Film","overview":"What it is about."}"""
    private val server: PictureServer = PictureServer { path ->
        when (path) {
            "/v1/items/s1/page" -> """{"item":$show,"seasons":[{"id":"y1","type":"season","title":"Season 1","indexAired":1}],"sections":[],"counts":{"y1":1},"next":null,
                "episodes":{"parent":"y1","recursive":false,"items":[{"id":"e1","type":"episode","title":"Part 1","parentId":"y1","seasonAired":1,"indexAired":1}],"total":1},"related":[],"partOf":[],"extras":[],"similar":[],"details":{"item":$show}}"""
            "/v1/items/f1/page" -> """{"item":$film,"partOf":[],"extras":[],"similar":[],"details":{"item":$film}}"""
            "/v1/music/albums/al1" -> """{"album":{"id":"al1","title":"The Album","artist":"Someone"},"tracks":[{"id":"t1","title":"A song"}]}"""
            "/v1/music/artists/ar1" -> """{"artist":{"id":"ar1","name":"Someone"},"albums":[],"tracks":[{"id":"t1","title":"A song"}]}"""
            else -> null
        }
    }

    @Before fun signIn() {
        forget()
        PictureServer.readPicturesHere(app)
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) }
    }
    @After fun stop() { server.close(); forget(); runBlocking { app.prefs.clearSession() } }
    private fun forget() { movieSides.clear(); seriesPages.clear(); titlePages.clear(); albumPages.clear() }

    private fun settle() { ShadowLooper.idleMainLooper(); compose.waitForIdle(); Thread.sleep(10) }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) { settle(); if (ok()) return; if (System.currentTimeMillis() > until) throw AssertionError("$what; asked for ${server.paths}") }
    }
    private fun moves(page: Page, to: Lifecycle.State) { compose.runOnIdle { page.registry.currentState = to }; compose.waitForIdle() }

    @Test fun onceAtTheOpeningAndAgainAtEachReturn() {
        val page = Page()
        var reads = 0
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides page) { ReadsWhenShown { reads++ } } }
        compose.waitForIdle()
        assertEquals("read while the page slides in", 1, reads)
        moves(page, Lifecycle.State.RESUMED)
        assertEquals("it has slid in: nothing new", 1, reads)
        moves(page, Lifecycle.State.STARTED)
        moves(page, Lifecycle.State.RESUMED)
        assertEquals("back from the player", 2, reads)
        moves(page, Lifecycle.State.CREATED)
        moves(page, Lifecycle.State.RESUMED)
        assertEquals("back from another app", 3, reads)
    }

    /** With no slide (on the TV a page is there at once): the opening is still one reading. */
    @Test fun onceWhereThePageIsThereAtOnce() {
        val page = Page().apply { registry.currentState = Lifecycle.State.RESUMED }
        var reads = 0
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides page) { ReadsWhenShown { reads++ } } }
        compose.waitForIdle()
        assertEquals(1, reads)
        moves(page, Lifecycle.State.STARTED)
        moves(page, Lifecycle.State.RESUMED)
        assertEquals(2, reads)
    }

    /** The page [draw]s shows [words] while it still slides in, and [path] is asked for once until it is come back to. */
    private fun isThereWhileItSlidesIn(path: String, words: String, draw: @Composable () -> Unit) {
        val page = Page()
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides page) { RoxyTheme { draw() } } }
        waitFor("no \"$words\" while the page slides in") { compose.onAllNodes(hasText(words, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        fun asked() = server.paths.count { it == path }
        moves(page, Lifecycle.State.RESUMED)
        repeat(20) { settle() }
        assertEquals("read once for the opening", 1, asked())
        moves(page, Lifecycle.State.STARTED)
        moves(page, Lifecycle.State.RESUMED)
        waitFor("not read again on the way back") { asked() == 2 }
    }

    @Test fun aSeries() = isThereWhileItSlidesIn("/v1/items/s1/page", "Part 1") { PhoneSeries("s1", "The Show", onBack = {}, onOpenMovie = {}, onOpenSeries = {}) }
    @Test fun aFilm() = isThereWhileItSlidesIn("/v1/items/f1/page", "What it is about.") { PhoneMovie("f1", "The Film", onBack = {}, onOpenSeries = {}) }
    @Test fun anAlbum() = isThereWhileItSlidesIn("/v1/music/albums/al1", "A song") { MusicAlbumPage("al1", bottomInset = Dp(0f), onBack = {}, onOpenArtist = { _, _ -> }) }
    @Test fun anArtist() = isThereWhileItSlidesIn("/v1/music/artists/ar1", "A song") { MusicArtistPage("ar1", bottomInset = Dp(0f), onBack = {}, onOpenAlbum = {}) }
}
