package tv.roxy.tv.listen

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.EpisodesAsked
import tv.roxy.tv.api.ListenEpisodes
import tv.roxy.tv.api.ListenItem
import java.io.IOException

/** A podcast's episodes, a part at a time. */
@OptIn(ExperimentalCoroutinesApi::class)
class EpisodesTest {
    private var all = List(130) { ListenItem("e$it", title = "Episode $it") }
    private val asked = ArrayList<EpisodesAsked>()
    private var before: suspend (EpisodesAsked) -> Unit = {}
    private val ask: suspend (EpisodesAsked) -> ListenEpisodes = { a -> asked += a; before(a); val of = all.filter { a.q.isEmpty() || a.q in it.title }; ListenEpisodes(of.drop(a.offset).take(a.limit), of.size) }

    @Test fun `some at first, more as the end comes near, and none twice`() = runTest {
        val e = Episodes(backgroundScope, ask)
        e.show(EpisodesOf()); assertNull("not read yet", e.list); assertTrue(e.busy); runCurrent()
        assertEquals(50, e.list!!.size); assertEquals(130, e.total); assertTrue(e.left)
        all = listOf(ListenItem("new")) + all // (a new one came: all others moved on by one)
        e.more(); runCurrent()
        assertEquals("the one that is at the seam is there once", e.list!!.size, e.list!!.map { it.id }.toSet().size)
        e.more(); runCurrent(); e.more(); runCurrent()
        assertEquals(130, e.list!!.size); assertFalse("its end is its end", e.left); val n = asked.size; e.more(); runCurrent(); assertEquals("nothing is asked past the end", n, asked.size)
    }

    @Test fun `come back to, it is as it was, and read again it is as long as it was`() = runTest {
        val e = Episodes(backgroundScope, ask)
        e.show(EpisodesOf()); runCurrent(); e.more(); runCurrent(); assertEquals(100, e.list!!.size)
        val n = asked.size; e.show(EpisodesOf()); runCurrent(); assertEquals(n, asked.size); assertEquals(100, e.list!!.size)
        e.again(); assertEquals("they stay while they are read", 100, e.list!!.size); runCurrent(); assertEquals(100, e.list!!.size)
    }

    @Test fun `of two questions the last one is answered`() = runTest {
        val e = Episodes(backgroundScope, ask)
        val slow = CompletableDeferred<Unit>()
        before = { if (it.q.isEmpty()) slow.await() }
        e.show(EpisodesOf()); runCurrent(); e.show(EpisodesOf("Episode 12")); runCurrent()
        assertEquals("12 and 120 to 129", 11, e.list!!.size); assertFalse(e.busy)
        slow.complete(Unit); runCurrent(); assertEquals(11, e.list!!.size)
        assertEquals("oldest", run { e.show(EpisodesOf(oldest = true, unfinished = true)); runCurrent(); asked.last().order }); assertTrue(asked.last().unfinished)
    }

    @Test fun `a failure is said, what is there stays, and it goes on afterwards`() = runTest {
        val e = Episodes(backgroundScope, ask)
        e.show(EpisodesOf()); runCurrent()
        before = { throw IOException("no route") }
        e.more(); runCurrent(); assertNotNull(e.error); assertEquals(50, e.list!!.size); assertFalse(e.busy)
        before = {}; e.more(); runCurrent(); assertNull(e.error); assertEquals(100, e.list!!.size)
    }
}
