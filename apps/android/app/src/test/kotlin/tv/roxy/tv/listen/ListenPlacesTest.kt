package tv.roxy.tv.listen

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.PlaceSaid
import java.io.IOException
import java.time.Instant

/** Where one is in what is heard, as the phone keeps it: written first, told when the server can be reached, and never the older of two. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ListenPlacesTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private var who: String? = "p1"
    private var now = 1_000_000_000L
    private val told = ArrayList<Triple<String, String, PlaceSaid>>()
    private var answer: suspend (String) -> Unit = {}
    private fun places() = ListenPlaces(
        context.getSharedPreferences("t-places", Context.MODE_PRIVATE), context.getSharedPreferences("t-last", Context.MODE_PRIVATE), { who },
        tell = { id, said, mine -> answer(id); told += Triple(mine, id, said); ListenPlace(said.positionMs) }, now = { now },
    )
    private val p = places()
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()

    @Test fun `every one that waits is told, with how long ago it was, and then none waits`() = runTest {
        p.write("e1", KeptPlace(60_000, 120_000, now - 5000)); p.write("e2", KeptPlace(120_000, 120_000, now, finished = true))
        assertTrue(p.tellUnsent())
        assertEquals(listOf("e1" to PlaceSaid(60_000, 120_000, agoMs = 5000), "e2" to PlaceSaid(120_000, 120_000, finished = true, agoMs = 0)), told.map { it.second to it.third }.sortedBy { it.first })
        assertNull("the server knows it", p.of("e1"))
        assertEquals("and the phone still does", 60_000, p.known("e1")!!.positionMs)
        told.clear(); p.tellUnsent(); assertEquals("nothing twice", 0, told.size)
    }

    @Test fun `with the server away they wait, over a restart too`() = runTest {
        p.write("e1", KeptPlace(60_000, 0, now)); answer = { throw IOException("no route") }
        assertFalse(p.tellUnsent())
        answer = {}
        assertTrue(places().tellUnsent())
        assertEquals(listOf("e1"), told.map { it.second })
    }

    @Test fun `one whose episode is gone is let go of, and the others are told all the same`() = runTest {
        p.write("e1", KeptPlace(60_000, 0, now)); p.write("e2", KeptPlace(70_000, 0, now))
        answer = { if (it == "e1") throw ApiException(404, "no such episode") }
        assertTrue(p.tellUnsent())
        assertEquals(listOf("e2"), told.map { it.second })
        assertNull(p.known("e1"))
    }

    @Test fun `one the server could not take just now is kept`() = runTest {
        p.write("e1", KeptPlace(60_000, 0, now)); answer = { throw ApiException(503, "busy") }
        assertFalse(p.tellUnsent())
        assertEquals(60_000, p.of("e1")!!.positionMs)
    }

    // The player writes the next place while the one before is on its way.
    @Test fun `one written while another is told still waits`() = runTest {
        val gate = CompletableDeferred<Unit>()
        p.write("e1", KeptPlace(60_000, 0, now)); answer = { gate.await() }
        launch { p.tellUnsent() }; runCurrent()
        p.write("e1", KeptPlace(70_000, 0, now + 1000))
        gate.complete(Unit); runCurrent()
        assertEquals(70_000, p.of("e1")!!.positionMs)
    }

    @Test fun `the later of two is the one that is known`() {
        fun server(ms: Long, at: Long?) = p.learn(episode("e1").item.copy(place = at?.let { ListenPlace(ms, heardAt = iso(it)) }))
        server(10_000, now - 9000)
        assertEquals("the server's, where the phone has none", 10_000, p.known("e1")!!.positionMs)
        server(5_000, now - 20_000)
        assertEquals("not an older one", 10_000, p.known("e1")!!.positionMs)
        server(15_000, now - 1000)
        assertEquals(15_000, p.known("e1")!!.positionMs)
        p.write("e1", KeptPlace(20_000, 0, now))
        server(1_000, now + 1000)
        assertEquals("one that was not told yet is the server's to weigh", 20_000, p.known("e1")!!.positionMs)
        p.told("p1", "e1", now)
        server(0, null)
        assertNull("begun anew on another device", p.known("e1"))
    }

    @Test fun `each profile has its own`() = runTest {
        p.write("e1", KeptPlace(60_000, 0, now)); p.last = KeptLast(episode("e1"), 60_000, now)
        who = "p2"
        assertNull(p.known("e1")); assertNull(p.last)
        assertTrue(p.tellUnsent()); assertEquals("nothing of the other one's is told as this one's", 0, told.size)
        who = null; p.write("e9", KeptPlace(1, 0, now)); assertNull(p.known("e9"))
        who = "p1"
        assertEquals(60_000, p.last!!.positionMs); assertEquals("e1", p.last!!.item.id)
        p.last = null; assertNull(places().last)
    }

    @Test fun `the oldest of many go, those that wait never`() {
        p.write("waits", KeptPlace(7, 0, 1))
        for (i in 1..450) p.learn(episode("x$i").item.copy(place = ListenPlace(i.toLong(), heardAt = iso(now + i * 1000L))))
        assertEquals(7, p.of("waits")!!.positionMs)
        assertNull("the oldest", p.known("x1"))
        assertEquals("the newest", 450, p.known("x450")!!.positionMs)
    }
}
