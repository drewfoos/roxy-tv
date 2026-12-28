package tv.roxy.tv.api

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A stand-in for Roxy Server on this machine, for tests of what the app really sends: it
 * keeps every request (method, path, query, headers, body) and answers with what [answer]
 * says (status and body; 200 and `{}` unless told otherwise). A status of 0 is no answer
 * at all: the connection is closed, as when nobody is there.
 */
class RecordingServer(
    /** Headers to answer with, beside Content-Type. */
    private val answerHeaders: (Seen) -> Map<String, String> = { emptyMap() },
    private val answer: (Seen) -> Pair<Int, String> = { 200 to "{}" },
) : AutoCloseable {
    data class Seen(val method: String, val path: String, val query: String, val headers: Map<String, String>, val body: String) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    val seen = CopyOnWriteArrayList<Seen>()
    private val underWay = java.util.concurrent.atomic.AtomicInteger()
    /** Something was asked and is not answered yet: a test whose clock runs by itself holds it meanwhile. */
    val answering: Boolean get() = underWay.get() > 0
    /** Many at once, as Roxy answers: one at a time, an answer that waits held up every request that came after it. */
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            underWay.incrementAndGet()
            try { answerTo(ex) } finally { underWay.decrementAndGet() }
        }
        executor = threads
        start()
    }

    private fun answerTo(ex: com.sun.net.httpserver.HttpExchange) {
        val s = Seen(
            ex.requestMethod, ex.requestURI.path, ex.requestURI.query.orEmpty(),
            ex.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.joinToString(",") },
            ex.requestBody.readBytes().decodeToString(),
        )
        seen += s
        val (code, body) = answer(s)
        if (code == 0) { ex.close(); return }
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        answerHeaders(s).forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        ex.sendResponseHeaders(code, bytes.size.toLong().takeIf { it > 0 } ?: -1)
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
        ex.close()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }
}
