package tv.roxy.tv.ui.phone

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.detail.seriesPages
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.titlePages

/**
 * A title's page on a tablet and a fold that is open: the wide picture whole at the right,
 * the words and buttons of an ordinary size at the left, the episodes as cards beside each
 * other. A phone keeps its own page, also while it lies on its side behind a video.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-xhdpi")
class TitleWideTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val show = """{"id":"s1","type":"series","title":"The Show","overview":"A story.","year":2021,"images":{"backdrop":"/b?v=1","hero":"/h?v=1"}}"""
    private val episodes = (1..13).joinToString(",") { """{"id":"e$it","type":"episode","title":"Part $it","parentId":"y1","seasonAired":1,"indexAired":$it}""" }
    private val film = """{"id":"m1","type":"movie","title":"The Film","overview":"What it is about.","runtimeMs":7800000,"images":{"backdrop":"/b?v=1"},"mediaSources":[{"id":"src","size":2147483648,"durationMs":7800000}]}"""
    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/items/s1/page" -> 200 to """{"item":$show,"seasons":[{"id":"y1","type":"season","title":"Season 1","indexAired":1}],"sections":[],"counts":{"y1":13},"next":null,
                "episodes":{"parent":"y1","recursive":false,"items":[$episodes],"total":13},"related":[],"partOf":[],"extras":[],"similar":[],"details":{"item":$show}}"""
            "/v1/items/m1/page" -> 200 to """{"item":$film,"partOf":[],"extras":[{"id":"x1","type":"extra","title":"How it was made"},{"id":"x2","type":"extra","title":"Trailer"}],"similar":[],"details":{"item":$film,"directors":["A Director"]}}"""
            "/v1/discover/movie/8/page" -> 200 to """{"title":{"tmdbId":8,"type":"movie","title":"The Wanted","overview":"A long story.","requestsEnabled":true},"films":null,"details":{"item":{"id":"","type":"movie","title":"The Wanted","overview":"A long story."},"directors":["A Director"]}}"""
            "/v1/discover/tv/7/page" -> 200 to """{"title":{"tmdbId":7,"type":"tv","title":"The Other","overview":"Another.","requestsEnabled":true,"seasons":[{"number":1,"name":"Season 1","episodes":13}]},"films":{"requestsEnabled":true,"films":[]},"details":null}"""
            else -> 404 to "{}"
        }
    }

    @Before fun signIn() { forget(); runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1")) } }
    @After fun stop() { server.close(); forget(); runBlocking { app.prefs.clearSession() } }
    private fun forget() { movieSides.clear(); seriesPages.clear(); titlePages.clear() }

    private fun settle() { ShadowLooper.idleMainLooper(); compose.waitForIdle() }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (true) { settle(); if (ok()) return; if (System.currentTimeMillis() > until) throw AssertionError("$what; asked: ${server.seen.map { it.path }}"); Thread.sleep(10) }
    }
    private fun all(which: SemanticsMatcher) = compose.onAllNodes(which, useUnmergedTree = true)
    private fun count(which: SemanticsMatcher) = all(which).fetchSemanticsNodes().size
    private fun has(text: String) = count(hasText(text)) > 0
    private fun at(which: SemanticsMatcher, n: Int = 0): DpRect = all(which)[n].getUnclippedBoundsInRoot()
    /** A button by its words: all of it, not the words alone. */
    private fun button(words: String): DpRect = compose.onNode(hasText(words) and hasClickAction()).getUnclippedBoundsInRoot()

    private val opened = mutableListOf<String>()
    private fun series() { compose.setContent { RoxyTheme { PhoneSeries("s1", "The Show", onBack = {}, onOpenMovie = {}, onOpenSeries = {}, onOpenEpisode = { opened += it.id }, onOpenDetails = { opened += "details" }) } }; waitFor("the episodes") { has("1. Part 1") } }
    private fun movie() { compose.setContent { RoxyTheme { PhoneMovie("m1", "The Film", onBack = {}, onOpenSeries = {}) } }; waitFor("the film") { has("Director: A Director") } }
    private fun wanted(type: String, id: Int, words: String) { compose.setContent { RoxyTheme { PhoneDiscoverDetail(type, id, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) } }; waitFor("the page") { has(words) } }

    @Test fun aSeriesOnATablet() {
        series()
        val picture = at(hasTestTag("title-banner"))
        assertEquals("the wide picture, whole", 16f / 9f, picture.width / picture.height, 0.01f)
        assertEquals("at the right", 1280f, picture.right.value, 1f)
        val play = button("Start watching S01E01")
        assertTrue("Play beside the picture, at the left: $play", play.left == 16.dp && play.bottom < picture.bottom)
        assertTrue("and no wider than a button is: $play", play.width in 200.dp..300.dp)
        assertEquals("and only there: no bar at the foot", 1, count(hasText("Start watching S01E01")))
        // The first line of episodes is on the screen the page opens with.
        val cards = (0..3).map { at(hasTestTag("episode-card"), it) }
        assertEquals("beside each other", 1, cards.map { it.top }.distinct().size)
        assertTrue("and begun on the first screen: ${cards[0]}", cards[0].top < 660.dp)
        assertTrue("the last is at the page's right", cards[3].right > 1250.dp && cards[3].right <= 1264.dp)
        all(hasTestTag("episode-card"))[2].performClick()
        all(hasText("More details"))[0].performClick()
        assertEquals(listOf("e3", "details"), opened)
    }

    @Test fun playIsInTheStripOnceItsOwnIsGone() {
        series()
        assertEquals(0, count(hasTestTag("strip-play")))
        compose.onNode(hasScrollToNodeAction()).performScrollToIndex(4)
        waitFor("Play in the strip") { count(hasTestTag("strip-play")) == 1 }
        assertTrue(at(hasTestTag("strip-play")).bottom < 60.dp)
    }

    @Test @Config(qualifiers = "w707dp-h823dp-port-xxhdpi") fun aSeriesOnAFold() {
        series()
        val picture = at(hasTestTag("title-banner"))
        assertEquals("the picture is the page's width", 707f, picture.width.value, 1f)
        assertTrue(picture.height <= 500.dp)
        val (one, two) = at(hasTestTag("episode-card"), 0) to at(hasTestTag("episode-card"), 1)
        assertTrue("two episodes across the page: $one $two", one.top == two.top && one.left == 16.dp && two.right == 691.dp)
    }

    /** What a series without a wide picture has stands whole at the right as well. */
    @Test fun anUprightPictureIsNotCutToAStrip() {
        assertEquals(1000f / 3 to 500f, TitleWide.across(1280f, 500f, 2f / 3f) to 500f)
        assertEquals("wide", 1280f, TitleWide.across(1280f, 800f, 16f / 9f))
    }

    private fun isAPhonesPage() {
        compose.setContent { RoxyTheme { PhoneSeries("s1", "The Show", onBack = {}, onOpenMovie = {}, onOpenSeries = {}) } }
        waitFor("the page") { count(hasTestTag("title-banner")) > 0 && has("Start watching S01E01") }
        assertEquals(0, count(hasTestTag("title-wide")) + count(hasTestTag("episode-card")))
        assertEquals("the phone's picture is across the page", at(hasTestTag("title-banner")).width.value, compose.onNode(hasScrollToNodeAction()).getUnclippedBoundsInRoot().width.value, 1f)
    }
    @Test @Config(qualifiers = "w384dp-h832dp-port-xxhdpi") fun aPhoneKeepsItsPage() = isAPhonesPage()
    @Test @Config(qualifiers = "w832dp-h384dp-land-xxhdpi") fun alsoLyingOnItsSideBehindAVideo() = isAPhonesPage()

    @Test fun aFilmsButtonsAreInOneLine() {
        movie()
        val (play, download) = at(hasTestTag("film-play")) to at(hasTestTag("film-download"))
        assertEquals("as wide as each other", play.width, download.width)
        assertTrue("no wider than a button is: ${play.width}", play.width <= 240.dp)
        assertEquals("beside each other", play.top, download.top)
        val share = at(hasContentDescription("Share"))
        assertTrue("and the signs beside them: $share", share.left > download.right && share.top < play.bottom && share.bottom > play.top)
        assertTrue(play.bottom < at(hasTestTag("title-wide")).bottom)
        all(hasText("Extras"))[0].performClick()
        waitFor("its extras as cards") { count(hasTestTag("episode-card")) == 2 }
        assertEquals(at(hasTestTag("episode-card"), 0).top, at(hasTestTag("episode-card"), 1).top)
    }

    @Test fun aFilmOneCanAskFor() {
        wanted("movie", 8, "A Director")
        assertEquals("its story is told once", 1, count(hasText("A long story.")))
        val request = button("Request")
        assertTrue("Request is beside the picture: $request", request.bottom < at(hasTestTag("title-wide")).bottom && request.right < 420.dp)
        assertEquals(1, count(hasText("Request")))
    }

    @Test fun aShowOneCanAskFor() {
        wanted("tv", 7, "Seasons")
        assertTrue(has("More details") && has("Another."))
        assertTrue("the seasons are under the picture", at(hasText("Seasons")).top >= at(hasTestTag("title-wide")).bottom)
    }

    @Test fun theFirstEpisodesAreOnTheScreenThePageOpensWith() {
        // (width, height) of a tablet on its side, upright, a fold, half a tablet, a small tablet both ways; the tabs and the season's line take 122 dp.
        for ((w, h) in listOf(1280 to 800, 800 to 1280, 707 to 823, 640 to 800, 800 to 640, 600 to 960, 960 to 600, 1024 to 768)) {
            val high = TitleWide.height(w.dp, h.dp)
            assertTrue("$w x $h: $high", high + 122.dp + 30.dp < h.dp && high >= 340.dp)
            assertTrue("$w x $h is a wide picture's", TitleWide.across(w.toFloat(), high.value, 16f / 9f) / high.value > 1.09f)
            val card = (w - 32f - 14 * (TitleWide.episodesAcross(w) - 1)) / TitleWide.episodesAcross(w)
            assertTrue("$w: a card of $card dp", card in 230f..350f)
        }
        // With and without the system's bars, as the two who ask for the picture may have it.
        assertEquals(TitleWide.height(1280.dp, 800.dp), TitleWide.height(1280.dp, 720.dp))
    }

    @Test fun theEpisodeAtTheTopStaysThereWhenThePageIsTurned() {
        val list = LazyListState()
        val eps = (1..100).map { Item(id = "e$it", type = "episode", title = "Part $it") }
        var across by mutableStateOf(3)
        compose.setContent {
            val across = across // (as on the page: the list's lines change with what is composed)
            EpisodesStay(list, eps, across)
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                item(key = "head") { Box(Modifier.fillMaxWidth().height(500.dp)) }
                items(eps.chunked(across), key = ::episodesKey) { Box(Modifier.fillMaxWidth().height(200.dp)) }
            }
        }
        compose.runOnIdle { runBlocking { list.scrollToItem(1 + 19) } } // the line of episodes 58 to 60
        across = 4
        compose.waitForIdle()
        assertEquals("58 is in the line of 57 to 60", 1 + 14, list.firstVisibleItemIndex)
        across = 3
        compose.waitForIdle()
        assertEquals("57 is in the line of 55 to 57", 1 + 18, list.firstVisibleItemIndex)
        compose.runOnIdle { runBlocking { list.scrollToItem(0) } }
        across = 4
        compose.waitForIdle()
        assertEquals("at the page's head it stays at its head", 0, list.firstVisibleItemIndex)
    }
}
