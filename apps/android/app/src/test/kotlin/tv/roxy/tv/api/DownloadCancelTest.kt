package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * A font's download is handed over as it comes and stops when its caller gives up (six-area
 * audit N4): a blocking read went on to its end after the player had stopped waiting, and
 * four such fonts ran on beside the stream they were meant to spare.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DownloadCancelTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)

    @After fun stop() { scope.cancel() }

    // A server that sends the head and a first part of the body, then nothing: cancelling the
    // caller closes the connection at once (the server sees the end of the stream).
    @Test(timeout = 20_000) fun cancellingTheCallerStopsTheDownload() = runBlocking {
        ServerSocket(0).use { server ->
            var closedAfterMs = -1L
            var cancelledAt = 0L
            val side = thread {
                server.accept().use { sock ->
                    val input = sock.getInputStream().bufferedReader()
                    while (input.readLine().orEmpty().isNotEmpty()) Unit
                    sock.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\n".toByteArray()); write(ByteArray(1000)); flush() }
                    // Then wait for the client to hang up.
                    while (sock.getInputStream().read() >= 0) Unit
                    closedAfterMs = System.currentTimeMillis() - cancelledAt
                }
            }
            prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.localPort}", token = "t", profileId = "p"))
            var got = 0
            val job = async(Dispatchers.Default) { api.download("http://127.0.0.1:${server.localPort}/v1/sources/s/attachments/1") { _, n -> got += n } }
            withTimeout(5_000) { while (got < 1000) delay(20) }
            cancelledAt = System.currentTimeMillis()
            job.cancel()
            withTimeout(5_000) { job.join() }
            side.join(5_000)
            assertEquals("the first part came as it came", 1000, got)
            assertTrue("the server should see the connection closed; took $closedAfterMs ms", closedAfterMs in 0..3_000)
        }
    }
}
