package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.theme.RoxyTheme

/**
 * Browse's head and chips (Drew 2026-12-16): the page's name in its head; under it the
 * kinds as chips and a Filter of the genres; the bar's count and sort words. Over a
 * stand-in library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class BrowseGenresTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val items = """{"id":"i1","type":"series","title":"Bocchi the Rock!","year":2022,"genres":["Comedy","Music"]},""" +
        """{"id":"i2","type":"series","title":"Frieren","year":2023,"genres":["Fantasy"]},{"id":"i3","type":"movie","title":"Perfect Blue","year":1997,"genres":["Thriller"]}"""
    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = when (ex.requestURI.path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items" -> """{"items":[$items],"total":3}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @After fun stop() {
        server.stop(0)
        runBlocking { app.prefs.clearSession() }
    }

    private fun shown(title: String) = compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()

    @Test fun theGenresAreAFilterOfChipsThatNarrowsTheGrid() {
        // Drew 2026-12-16: "drop down should probably be a filter instead there's a lot of genres too long".
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) } }
        compose.waitUntil(15_000) { shown("Frieren") }
        for (kind in listOf("all", "series", "movies")) compose.onNodeWithTag("browse-$kind").assertExists()
        assertEquals("no genre on the page itself", 0, compose.onAllNodes(hasTestTag("browse-genre:Comedy")).fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("browse-filter") and hasText("Filter")).performClick()
        compose.waitForIdle()
        for (g in listOf("Comedy", "Fantasy", "Music", "Thriller")) compose.onNodeWithTag("browse-genre:$g").assertExists()
        compose.onNode(hasTestTag("browse-filter-show") and hasAnyDescendant(hasText("Show 3 titles")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("browse-genre:Comedy").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("browse-filter-show") and hasAnyDescendant(hasText("Show 1 title")), useUnmergedTree = true).assertExists()
        assertEquals("nothing changes until it is shown", true, shown("Perfect Blue"))
        compose.onNodeWithTag("browse-filter-show").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("browse-filter") and hasText("Filter · 1")).assertExists()
        // The grid is narrowed off the main thread (the view model's Dispatchers.Default), which
        // waitForIdle does not wait for: wait for the grid itself (CI once read it a moment early).
        fun grid(want: List<Boolean>) = compose.waitUntil(5_000) { listOf("Bocchi the Rock!", "Frieren", "Perfect Blue").map(::shown) == want }
        grid(listOf(true, false, false))
        assertEquals("the grid is the genre's", listOf(true, false, false), listOf("Bocchi the Rock!", "Frieren", "Perfect Blue").map(::shown))
        // A kind goes with it: Comedy among the movies is nothing.
        compose.onNodeWithTag("browse-movies").performClick()
        compose.waitForIdle()
        grid(listOf(false, false, false))
        assertEquals(listOf(false, false, false), listOf("Bocchi the Rock!", "Frieren", "Perfect Blue").map(::shown))
        compose.onNodeWithTag("browse-all").performClick()
        compose.waitForIdle()
        // Cleared: everything again.
        compose.onNodeWithTag("browse-filter").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("browse-filter-clear").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("browse-filter-show").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("browse-filter") and hasText("Filter")).assertExists()
        grid(listOf(true, true, true))
        assertEquals(listOf(true, true, true), listOf("Bocchi the Rock!", "Frieren", "Perfect Blue").map(::shown))
    }

    @Test fun theBarSaysHowManyAndItsWordsSortTheGrid() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) } }
        compose.waitUntil(15_000) { shown("Frieren") }
        compose.onNode(hasTestTag("list-count") and hasAnyDescendant(hasText("3 titles")), useUnmergedTree = true).assertExists()
        assertEquals("no dropdown for the sort", 0, compose.onAllNodes(hasTestTag("order-sort"), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("browse-sort-added").assertIsSelected()
        fun order() = compose.onAllNodes(hasTestTag("browse-tile"), useUnmergedTree = true).fetchSemanticsNodes().sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).map { n ->
            listOf("Bocchi the Rock!", "Frieren", "Perfect Blue").first { t -> compose.onAllNodes(hasText(t) and hasAnyAncestor(hasTestTag("browse-tile")), useUnmergedTree = true).fetchSemanticsNodes().any { n.boundsInRoot.contains(it.boundsInRoot.center) } }
        }
        // The list is sorted off the main thread (the view model's Dispatchers.Default), which
        // waitForIdle does not wait for: wait for the order itself (CI once read the grid
        // before the new sort was drawn).
        val byTitle = listOf("Bocchi the Rock!", "Frieren", "Perfect Blue")
        val byYear = listOf("Frieren", "Bocchi the Rock!", "Perfect Blue")
        compose.onNodeWithTag("browse-sort-title").performClick()
        compose.waitUntil(5_000) { order() == byTitle }
        compose.onNodeWithTag("browse-sort-title").assertIsSelected()
        assertEquals(byTitle, order())
        compose.onNodeWithTag("browse-sort-year").performClick()
        compose.waitUntil(5_000) { order() == byYear }
        assertEquals("the newest first", byYear, order())
    }

    @Test fun theHeadNamesThePageAndTheCategoriesStandUnderIt() {
        // Drew 2026-12-16: "I don't think the categories should be in the header".
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        compose.setContent { RoxyTheme { PhoneBrowse(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, bottomInset = 0.dp) } }
        compose.waitUntil(15_000) { shown("Frieren") }
        val head = compose.onNodeWithTag("browse-top").fetchSemanticsNode().boundsInRoot
        val name = compose.onNode(hasText("Browse") and hasAnyAncestor(hasTestTag("browse-top")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the page's name is in the head", head.contains(name.center))
        for (tag in listOf("browse-all", "browse-series", "browse-movies", "browse-filter")) {
            val chip = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            assertTrue("$tag stands under the head", chip.top >= head.bottom)
        }
        assertEquals("no chip in the head", 0, compose.onAllNodes(hasAnyAncestor(hasTestTag("browse-top")) and hasTestTag("browse-all")).fetchSemanticsNodes().size)
    }
}
