package tv.roxy.tv.ui.phone

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A server of a test's own, which writes down what it was asked. What it says is [answer]'s
 * (a text, bytes of a picture, or a number: that code), and where that is null its [own].
 */
abstract class StandInServer(private val answer: (Asked) -> Any?) : AutoCloseable {
    data class Asked(val method: String, val path: String, val query: String, val body: String) {
        override fun toString() = "$method $path" + (if (query.isEmpty()) "" else "?$query") + if (body.isEmpty()) "" else " $body"
    }

    val asked = CopyOnWriteArrayList<Asked>()
    /** Every answer is this code while it is not null: the server has trouble. */
    @Volatile var failing: Int? = null
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { ex ->
            val a = Asked(ex.requestMethod, ex.requestURI.path, ex.requestURI.query.orEmpty(), ex.requestBody.readBytes().decodeToString())
            asked += a
            val known = if (a.path == "/v1/system/info") """{"product":"roxy","id":"srv-1"}""" else null
            val given = known ?: failing ?: answer(a) ?: own(a)
            val code = given as? Int ?: 200
            val body = when (given) { is ByteArray -> given; is String -> given.toByteArray(); else -> """{"error":"no"}""".toByteArray() }
            ex.responseHeaders.add("Content-Type", if (given is ByteArray) "image/webp" else "application/json")
            runCatching {
                ex.sendResponseHeaders(code, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        start()
    }
    val url: String get() = "http://127.0.0.1:${server.address.port}"
    /** What was asked at [path]. */
    fun at(path: String): List<Asked> = asked.filter { it.path == path }

    protected abstract fun own(a: Asked): Any?
    override fun close() { server.stop(0); threads.shutdownNow() }
}
