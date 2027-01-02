package tv.roxy.tv.ui.phone.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.ListenShow
import tv.roxy.tv.api.ListenChoices
import tv.roxy.tv.api.ListenChange
import tv.roxy.tv.listen.Copy
import tv.roxy.tv.listen.CopyState
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.listen.episode
import tv.roxy.tv.ui.phone.music.SheetAsk
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the listening pages decide, without a page: what opens first, what a press offers, what was typed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ListenPartsTest {
    private fun item(id: String, place: ListenPlace? = null, part: String? = null, show: String? = "s1") = ListenItem(id, title = id, showId = show, showTitle = "Show", lengthMs = 3_600_000, place = place, part = part)
    private fun at(ms: Long, day: Int = 1, finished: Boolean = false) = ListenPlace(ms, finished = finished, heardAt = "2027-01-0${day}T00:00:00Z")

    // (The web's own cases: Podcasts.test.tsx, PodcastShow.test.tsx.)
    @Test fun `an address is told from words to look for`() {
        for (a in listOf("https://x.test/feed", "feed://x.test/a", "x.test/feed.xml", "feeds.x.test")) assertTrue(a, isAddress(a))
        for (a in listOf("the daily", "S.T.O.P", "99% invisible", "a/b testing", "")) assertFalse(a, isAddress(a))
    }

    @Test fun `what is here is found by any of its words, without its marks`() {
        assertTrue(named("cafe noir", "Café Noir", null)); assertTrue(named("doyle holmes", "The Adventures of Sherlock Holmes", "Sir Arthur Conan Doyle"))
        assertFalse(named("doyle watson", "The Adventures of Sherlock Holmes", "Sir Arthur Conan Doyle"))
    }

    @Test fun `the Home opens with what was heard last, else what is next, else the newest`() {
        assertEquals("a" to "Continue listening", opensWith(ListenHome(listOf(item("a")), listOf(item("b")), listOf(item("c"))))!!.let { it.first.id to it.second })
        assertEquals("b" to "Up next", opensWith(ListenHome(next = listOf(item("b")), new = listOf(item("c"))))!!.let { it.first.id to it.second })
        assertEquals("c" to "New", opensWith(ListenHome(new = listOf(item("c"))))!!.let { it.first.id to it.second }); assertNull(opensWith(ListenHome()))
    }

    @Test fun `Play on a podcast's page begins where one goes on`() {
        val begun = listOf(item("new"), item("half", at(600_000, 1)), item("later", at(60_000, 2)))
        assertEquals("the one heard last", "later" to "Continue", firstOf(begun, oldest = false, new = 1))
        assertEquals("a trailer is no episode", "e9" to "Play latest", firstOf(listOf(item("t", part = "trailer"), item("e9")), oldest = false, new = 0))
        assertEquals("a story is heard from its beginning", "e1" to "Play", firstOf(listOf(item("e1"), item("e2")), oldest = true, new = 0))
        assertEquals("only a trailer", "t", firstOf(listOf(item("t", part = "trailer")), oldest = false, new = 0)!!.first); assertNull(firstOf(emptyList(), oldest = false, new = 0))
    }

    private val did = ArrayList<String>()
    private val hands = ListenHands(
        addNext = { i, first -> did += "next ${i.id} $first" }, removeNext = { did += "out ${it.id}" }, keep = { did += "keep ${it.id}" }, unkeep = { did += "unkeep ${it.id}" }, mark = { i, h -> did += "mark ${i.id} $h" },
        play = { id, ms -> did += "play $id $ms" }, openShow = { did += "show $it" }, setSleep = { did += "sleep $it" }, seek = { did += "seek $it" },
    )
    private fun SheetAsk.labels() = entries.map { it.label }
    private fun SheetAsk.press(label: String) = entries.first { it.label == label }.onSelect()

    @Test fun `an episode's menu offers what can be done with it as it is`() {
        val fresh = itemMenu(item("e1"), lined = false, kept = null, ofShow = false, hands = hands)
        assertEquals(listOf("Play next", "Add to Up Next", "Keep on this phone", "Mark as played", "Go to the podcast"), fresh.labels())
        for (e in fresh.entries) e.onSelect()
        assertEquals(listOf("next e1 true", "next e1 false", "keep e1", "mark e1 true", "show s1"), did)
        val half = itemMenu(item("e1", at(60_000)), lined = true, kept = CopyState.Here, ofShow = true, hands = hands)
        assertEquals(listOf("Play next", "Take out of Up Next", "Remove from this phone", "Mark as played", "Start over"), half.labels())
        assertTrue("Mark as not played" in itemMenu(item("e1", at(60_000, finished = true)), lined = false, kept = CopyState.Fetching, ofShow = true, hands = hands).labels())
        assertTrue("Stop the download" in itemMenu(item("e1"), lined = false, kept = CopyState.Waiting, ofShow = true, hands = hands).labels())
        assertEquals("Try again", itemMenu(item("e1"), lined = false, kept = CopyState.Failed, ofShow = true, hands = hands).entries.first { it.label == "Keep on this phone" }.detail)
    }

    @Test fun `what is chosen of a podcast is marked in its list, and one thing is changed at a time`() {
        var shown: SheetAsk? = null; val chosen = ArrayList<ListenChange>()
        val menu = showMenu(ListenShow("s1", "Show", link = "https://show.test"), ListenChoices(1.25f, 25_000, 0), oldest = false, { shown = it }, { chosen += it }, {}, {})
        assertEquals(listOf("1.25×", "25 seconds", "Nothing"), menu.entries.take(3).map { it.detail })
        menu.press("Skip at the start")
        assertEquals("one that is none of the usual ones is there too", "Now", shown!!.entries.first { it.label == "25 seconds" }.detail); assertEquals(1, shown!!.entries.count { it.detail == "Now" })
        shown!!.press("1 min 30 s"); menu.press("Speed"); assertEquals("Now", shown!!.entries.first { it.label == "1.25×" }.detail); shown!!.press("As usual"); menu.press("Oldest first")
        assertEquals(listOf(ListenChange(skipStartMs = 90_000), ListenChange(speed = 0f), ListenChange(oldestFirst = true)), chosen)
        assertFalse("a link that is none is no way", "Its website" in showMenu(ListenShow("s1", link = "javascript:x"), ListenChoices(), true, {}, {}, {}, {}).labels())
    }

    @Test fun `the timer offers a few minutes more while it counts`() {
        val now = ListenNow(item = episode("e1"), playing = true, sleep = Sleep.At(1_000_000))
        sleepMenu(now, hands).press("5 minutes more"); assertEquals("sleep ${Sleep.At(1_300_000)}", did.single())
        assertFalse("5 minutes more" in sleepMenu(now.copy(sleep = Sleep.End), hands).labels())
        assertFalse("no chapters, no end of one", "The end of this chapter" in sleepMenu(now.copy(item = episode("e1", chapters = emptyList())), hands).labels())
        assertEquals("Stops in 1:30", sleepSays(Sleep.At(0), 89_500)); assertEquals("Sleep timer", sleepSays(null, null))
    }

    @Test fun `a copy says how it stands until it is all here`() {
        val c = Copy(episode("e1"), got = 30_000_000, of = 60_000_000)
        assertEquals("Waiting · 50% here", copyFacts(c)); assertEquals("Waiting", copyFacts(c.copy(got = 0))); assertEquals("Downloading · 50%", copyFacts(c.copy(state = CopyState.Fetching)))
        assertEquals("Downloading", copyFacts(c.copy(state = CopyState.Fetching, of = 0))); assertEquals("No room.", copyFacts(c.copy(state = CopyState.Failed, why = "No room.")))
        assertTrue(copyFacts(c.copy(state = CopyState.Here)).endsWith(" · 30 MB"))
        assertEquals(listOf("0 kB", "1 kB", "512 kB", "57 MB", "1.2 GB"), listOf(0L, 20, 512_000, 57_300_000, 1_234_000_000).map(::sizeText))
    }
}
