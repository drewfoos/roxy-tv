package tv.roxy.tv.manga

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import java.io.IOException
import java.time.Instant

/** The same cases as the web's place.test.ts. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaceTest {
    private val kept = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("places", 0)
    private val told = ArrayList<String>()
    private var who = "p1"
    private var clock = 1_000_000L
    private var answer: Exception? = null

    private fun TestScope.places() = Places(kept, { who }, { clock + testScheduler.currentTime }) { id, page, at, profile ->
        told += "$id $page $at $profile"
        answer?.let { throw it }
    }
    private fun said() = told.map { it.split(" ").let { (id, page) -> "$id $page" } }
    private fun gone(code: Int) = ApiException(code, "no")

    @Before fun empty() { kept.edit().clear().commit() }

    @Test fun `told once the pages stop turning, not for each page`() = runTest {
        val p = places()
        val k = p.Keeper("v", 100, backgroundScope)
        k.reached(1)
        advanceTimeBy(SETTLE_MS / 2)
        k.reached(2)
        k.reached(3)
        advanceTimeBy(SETTLE_MS + 1)
        assertEquals(listOf("v 3"), said())
        assertNull(p.unsent("v"))
        k.close()
    }

    @Test fun `told at once on the last page, and when the reader closes`() = runTest {
        val k = places().Keeper("v", 10, backgroundScope)
        k.reached(9)
        runCurrent()
        assertEquals(listOf("v 9"), said())
        k.reached(4)
        k.close()
        runCurrent()
        assertEquals(listOf("v 9", "v 4"), said())
    }

    @Test fun `kept while the server is away, said once, and told again`() = runTest {
        val p = places()
        val trouble = ArrayList<Boolean>()
        answer = IOException("down")
        val k = p.Keeper("v", 100, backgroundScope) { trouble += it }
        k.reached(5)
        advanceTimeBy(SETTLE_MS + AGAIN_FIRST_MS + 1)
        assertEquals(2, told.size)
        assertEquals(listOf(true), trouble)
        assertEquals(5, p.unsent("v")?.page)
        answer = null
        advanceTimeBy(AGAIN_FIRST_MS * 2)
        assertEquals(listOf(true, false), trouble)
        assertNull(p.unsent("v"))
        k.close()
    }

    @Test fun `asked less and less often while the server stays away`() = runTest {
        answer = IOException("down")
        val k = places().Keeper("v", 100, backgroundScope)
        k.reached(5)
        advanceTimeBy(SETTLE_MS + 1)
        // After 4 s, 8 more, 16 more, then every 30.
        val after = listOf(4_000L, 8_000L, 16_000L, 30_000L, 30_000L).map { advanceTimeBy(it - 2); val before = told.size; advanceTimeBy(2); before to told.size }
        assertEquals(listOf(1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6), after)
        k.close()
    }

    @Test fun `told as soon as the server is back`() = runTest {
        answer = IOException("down")
        val k = places().Keeper("v", 100, backgroundScope)
        k.reached(5)
        advanceTimeBy(SETTLE_MS + 1)
        answer = null
        k.flush()
        runCurrent()
        assertEquals(listOf("v 5", "v 5"), said())
        advanceTimeBy(120_000)
        assertEquals(2, told.size)
    }

    @Test fun `not asked for ever when the volume is gone`() = runTest {
        answer = gone(404)
        val p = places()
        p.Keeper("v", 100, backgroundScope).reached(5)
        advanceTimeBy(120_000)
        assertEquals(1, told.size)
        assertNull(p.unsent("v"))
    }

    @Test fun `a sign-in that ran out does not lose the place`() = runTest {
        answer = gone(401)
        val p = places()
        p.Keeper("v", 100, backgroundScope).run { reached(5); close() }
        runCurrent()
        assertEquals(5, p.unsent("v")?.page)
    }

    @Test fun `left behind by an app that was closed, told with its time before a page shows it`() = runTest {
        answer = IOException("down")
        val at = clock
        places().Keeper("v", 100, backgroundScope).run { reached(7); close() }
        advanceTimeBy(60_000)
        told.clear()
        answer = null
        val order = ArrayList<String>()
        places().after { order += told; order += "read" } // (a new Places: the app was started again)
        assertEquals(listOf("v 7 ${Instant.ofEpochMilli(at)} p1", "read"), order)
    }

    @Test fun `one profile's place is not told as another's`() = runTest {
        answer = IOException("down")
        val p = places()
        p.Keeper("v", 100, backgroundScope).run { reached(7); close() }
        runCurrent()
        told.clear()
        who = "p2"
        p.tellUnsent()
        assertEquals(emptyList<String>(), told)
        assertNull(p.unsent("v"))
        who = "p1"
        assertEquals(7, p.unsent("v")?.page)
    }

    @Test fun `a reader's own profile is named, whoever is chosen meanwhile`() = runTest {
        val k = places().Keeper("v", 100, backgroundScope)
        who = "p2"
        k.reached(3)
        k.close()
        runCurrent()
        assertEquals(listOf("v 3 ${Instant.ofEpochMilli(clock)} p1"), told)
    }
}
