package tv.roxy.tv.listen

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenPlace
import java.io.File
import java.io.IOException

/** Episodes and books kept on the phone: fetched one file after the other, there at the next start, and gone whole. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ListenCopiesTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir by lazy { File(folder.root, "kept") }
    private val pages = HashMap<String, ListenItemPage>()
    private val fetched = ArrayList<String>()
    private val said = ArrayList<String>()
    private var may = true
    private var how: suspend (String, File, (Long) -> Unit) -> Unit = { id, to, progress -> to.writeText("sound of $id"); progress(to.length()) }

    private fun TestScope.copies() = ListenCopies(
        dir, backgroundScope, item = { pages[it] ?: throw ApiException(404, "no such episode or book") },
        fetch = { id, to, progress -> fetched += id; how(id, to, progress) }, fetchCover = { key, to -> to.writeText("cover $key") }, mayFetch = { may }, said = { said += it }, now = { 5 },
    )
    private fun there(vararg all: ListenItemPage) { for (p in all) pages[p.id] = p }
    private fun files() = dir.list().orEmpty().filter { it != "kept.json" }.sorted()

    @Test fun `a book is here when all of its files are, and plays from them`() = runTest {
        there(book("b1").copy(place = ListenPlace(5000), image = "cov"))
        val c = copies()
        assertTrue(c.keep("b1")); runCurrent()
        assertEquals(listOf("b1.0", "b1.1", "b1.2"), fetched)
        assertEquals(CopyState.Here, c.all.value["b1"]!!.state)
        assertNull("whose place it was is nobody's business in the copy", c.page("b1")!!.place)
        assertTrue(c.file("b1.1")!!.startsWith("file:")); assertNotNull(c.cover("cov"))
        assertEquals("sound of b1.0".length * 3L, c.bytes)
        assertFalse(c.working.value)
        // At the next start, with nothing asked.
        fetched.clear(); pages.clear()
        assertNotNull(copies().page("b1")); assertEquals(0, fetched.size)
    }

    @Test fun `one is no copy before it is whole, and what was cut off is fetched at the next start`() = runTest {
        there(book("b1"))
        how = { id, to, _ -> if (id == "b1.1") awaitCancellation() else to.writeText("x") }
        val c = copies(); c.keep("b1"); runCurrent()
        assertEquals(CopyState.Fetching, c.all.value["b1"]!!.state); assertNull(c.page("b1")); assertTrue(c.working.value)
        fetched.clear(); how = { _, to, _ -> to.writeText("x") }
        val next = copies(); assertEquals(CopyState.Waiting, next.all.value["b1"]!!.state)
        next.work(); runCurrent()
        assertEquals("the first is here already", listOf("b1.1", "b1.2"), fetched)
        assertEquals(CopyState.Here, next.all.value["b1"]!!.state)
    }

    // (The list is written down again for another one meanwhile, with the first as it stands.)
    @Test fun `one being fetched while another is kept is fetched at the next start too`() = runTest {
        there(episode("e1"), episode("e2"))
        how = { _, _, _ -> awaitCancellation() }
        val c = copies(); c.keep("e1"); runCurrent(); c.keep("e2"); runCurrent()
        assertEquals(CopyState.Fetching, c.all.value["e1"]!!.state)
        how = { _, to, _ -> to.writeText("x") }
        val next = copies(); next.work(); runCurrent()
        assertEquals(listOf(CopyState.Here, CopyState.Here), next.all.value.values.map { it.state })
    }

    @Test fun `a copy whose file is gone from the phone is fetched again`() = runTest {
        there(episode("e1")); copies().also { it.keep("e1") }; runCurrent()
        assertTrue(File(dir, "e1").delete())
        assertEquals(CopyState.Waiting, copies().all.value["e1"]!!.state)
    }

    @Test fun `one that fails says why and the next one is fetched, and it is tried again when the server is back`() = runTest {
        there(episode("e1"), episode("e2"))
        how = { id, to, _ -> if (id == "e1") throw IOException("no route to host") else to.writeText("x") }
        val c = copies(); c.keep("e1"); c.keep("e2"); runCurrent()
        assertEquals(CopyState.Failed, c.all.value["e1"]!!.state); assertTrue(c.all.value["e1"]!!.why!!.isNotEmpty())
        assertEquals(CopyState.Here, c.all.value["e2"]!!.state)
        how = { _, to, _ -> to.writeText("x") }
        c.retry(); runCurrent()
        assertEquals(CopyState.Here, c.all.value["e1"]!!.state); assertNull(c.all.value["e1"]!!.why)
    }

    @Test fun `without the Wi-Fi it waits, and a network lost in the middle is no failure`() = runTest {
        there(episode("e1")); may = false
        val c = copies(); assertTrue(c.keep("e1")); runCurrent()
        assertEquals(CopyState.Waiting, c.all.value["e1"]!!.state); assertEquals(0, fetched.size)
        may = true; how = { _, _, _ -> may = false; throw IOException("gone") }
        c.work(); runCurrent()
        assertEquals(CopyState.Waiting, c.all.value["e1"]!!.state); assertFalse(c.working.value)
    }

    @Test fun `removed, nothing of it is left, and a cover another one has stays`() = runTest {
        there(episode("e1"), episode("e2")) // (both with the picture pic1)
        val c = copies(); c.keep("e1"); c.keep("e2"); runCurrent()
        assertEquals(listOf("cover-pic1", "e1", "e2"), files())
        c.remove(listOf("e1")); assertEquals(listOf("cover-pic1", "e2"), files())
        c.remove(listOf("e2")); assertEquals(emptyList<String>(), files())
    }

    // The end of the one that was stopped said that nothing is fetched any more, with the next one in the middle of it:
    // its notification went, and with it what keeps the app up.
    @Test fun `the one being fetched is removed and the next is fetched, and that is still said`() = runTest {
        there(episode("e1"), episode("e2"))
        val second = CompletableDeferred<Unit>()
        how = { id, to, _ -> if (id == "e1") awaitCancellation() else { second.await(); to.writeText("x") } }
        val c = copies(); c.keep("e1"); c.keep("e2"); runCurrent()
        c.remove(listOf("e1")); runCurrent()
        assertEquals(CopyState.Fetching, c.all.value["e2"]!!.state); assertTrue("it is at work", c.working.value)
        second.complete(Unit); runCurrent()
        assertEquals(CopyState.Here, c.all.value["e2"]!!.state); assertFalse(c.working.value)
    }

    @Test fun `what cannot be had is not kept, and that is said`() = runTest {
        val c = copies(); assertFalse(c.keep("nothing"))
        assertEquals(1, said.size); assertEquals(0, c.all.value.size)
        there(episode("e1").copy(files = emptyList())); assertFalse(c.keep("e1")); assertEquals(2, said.size)
    }

    @Test fun `an id is no way out of the folder`() {
        for (id in listOf("../x", "..", "a/b", "", ".hidden")) { val f = File(dir, ListenCopies.safe(id)); assertEquals("$id", dir.canonicalFile, f.canonicalFile.parentFile) }
    }
}
