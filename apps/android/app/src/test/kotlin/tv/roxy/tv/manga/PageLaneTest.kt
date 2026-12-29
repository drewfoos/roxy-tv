package tv.roxy.tv.manga

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The same cases as the web's lane.test.ts. */
class PageLaneTest {
    private val coming = LinkedHashMap<String, CompletableDeferred<Unit>>()
    private val asked = ArrayList<String>()
    private val lane = PageLane(CoroutineScope(Dispatchers.Unconfined)) { url ->
        asked += url
        val c = CompletableDeferred<Unit>()
        coming[url] = c
        try { c.await() } finally { coming.remove(url) }
    }
    private fun land(url: String, ok: Boolean = true) { coming.getValue(url).let { if (ok) it.complete(Unit) else it.completeExceptionally(IOException("damaged")) } }
    private fun now() = coming.keys.toList()

    @Test fun `what is on screen has the line to itself, the rest follows two at a time`() {
        lane.want(listOf("1", "2"), listOf("1", "2", "3", "4", "5", "6"))
        assertEquals(listOf("1", "2"), now())
        land("1")
        assertEquals(listOf("2"), now())
        assertFalse(lane.has("3"))
        land("2")
        assertEquals(listOf("3", "4"), now())
        land("3")
        assertEquals(listOf("4", "5"), now())
        land("4", ok = false) // a damaged page holds up none of the others
        assertEquals(listOf("5", "6"), now())
        assertEquals(PageState.Here, lane.state("3"))
        assertEquals(PageState.Failed, lane.state("4"))
    }

    @Test fun `a jump stops what is no longer wanted, and keeps what is`() {
        lane.want(listOf("1"), listOf("2", "3"))
        land("1")
        assertEquals(listOf("2", "3"), now())
        lane.want(listOf("3"), listOf("4"))
        assertEquals(listOf("3"), now())
        assertNull(lane.state("2"))
        lane.want(listOf("50"), listOf("51"))
        assertEquals(listOf("50"), now())
        lane.close()
        assertEquals(emptyList<String>(), now())
    }

    @Test fun `a page that did not come is asked for again by hand, and when it is looked at again`() {
        lane.want(listOf("1"), listOf("2"))
        land("1", ok = false)
        assertEquals(PageState.Failed, lane.state("1"))
        lane.again("1")
        assertEquals(PageState.Coming, lane.state("1"))
        land("1", ok = false)
        lane.want(listOf("2"), listOf("1"))
        assertFalse("1" in now()) // behind the page on screen it is not tried over and over
        lane.want(listOf("1"), listOf("2"))
        assertTrue("1" in now())
        assertEquals(3, asked.count { it == "1" })
    }
}
