package tv.roxy.tv.manga

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Pages kept on the phone: fetched once, stopped when nobody waits, and never half a file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val asked = AtomicInteger()
    private val begun = CountDownLatch(1)
    private val cutOff = CountDownLatch(1)
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { ex ->
            asked.incrementAndGet()
            when (ex.requestURI.path) {
                "/gone" -> ex.sendResponseHeaders(422, -1)
                "/trouble" -> ex.sendResponseHeaders(503, -1)
                "/slow" -> {
                    ex.sendResponseHeaders(200, 0)
                    begun.countDown()
                    try { while (true) { ex.responseBody.write(ByteArray(64 * 1024)); ex.responseBody.flush(); Thread.sleep(5) } } catch (_: IOException) { cutOff.countDown() }
                }
                else -> { val b = ByteArray(100_000) { 7 }; ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            }
            ex.close()
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val line = Line()
    private val dir by lazy { File(tmp.root, "pages") }
    private fun files(most: Long = 1 shl 20) = PageFiles(dir, { OkHttpClient() }, line, keyOf = { it.substringAfter("//").substringAfter("/") }, most = most)

    @After fun stop() { server.stop(0); threads.shutdownNow() }

    @Test fun `a page is fetched once, whichever of the server's addresses it is asked at`() = runBlocking {
        val f = files()
        assertEquals(100_000L, f.file("$url/a").length())
        f.file("$url/a")
        f.file("http://another.example/a")
        assertEquals(1, asked.get())
        assertTrue("and says how fast the line is", line.mbit()!! > 0)
        f.forget("$url/a")
        f.file("$url/a")
        assertEquals("forgotten, it is fetched anew", 2, asked.get())
    }

    @Test fun `a page nobody waits for is stopped at once and leaves nothing`() = runBlocking {
        val job = launch(Dispatchers.Default) { files().file("$url/slow") }
        assertTrue(begun.await(10, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue("the server is told", cutOff.await(10, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun `a damaged page is told from a server in trouble, and neither is kept`() = runBlocking {
        val f = files()
        try { f.file("$url/gone"); fail() } catch (e: PageDamaged) { /* so */ }
        try { f.file("$url/trouble"); fail() } catch (e: IOException) { assertFalse(e is PageDamaged) }
        assertFalse(f.has("$url/gone") || f.has("$url/trouble"))
    }

    @Test fun `when there is too much the pages not looked at for longest go`() = runBlocking {
        val f = files(most = 250_000)
        for ((i, n) in listOf("a", "b", "c").withIndex()) f.file("$url/$n").setLastModified(1_000_000L + i * 1000)
        f.file("$url/a") // looked at again
        f.trim()
        assertEquals(listOf(true, false, true), listOf("a", "b", "c").map { f.has("$url/$it") })
    }
}
