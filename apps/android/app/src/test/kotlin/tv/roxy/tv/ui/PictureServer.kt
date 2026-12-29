package tv.roxy.tv.ui

import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.imageDecoderEnabled
import com.sun.net.httpserver.HttpServer
import tv.roxy.tv.RoxyApp
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A stand-in server for tests of pictures: any item's picture is a small real one ([slow] ms later), anything else is what [answer] says. */
class PictureServer(private val answer: (path: String) -> String? = { null }) : AutoCloseable {
    /** A picture asked for: whose, of which kind, and at what size. */
    data class Asked(val item: String, val type: String, val width: Int?, val height: Int?, val address: String)

    val pictures = CopyOnWriteArrayList<Asked>()
    val paths = CopyOnWriteArrayList<String>()
    @Volatile var slow = 0L
    @Volatile var fail = false
    private val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.query.orEmpty()
            fun number(name: String) = Regex("(?:^|&)$name=(\\d+)").find(query)?.groupValues?.get(1)?.toInt()
            // (A cover of the music's is of the thing it is named after.)
            val m = Regex("^/v1/items/([^/]+)/images/([a-z]+)$").find(path) ?: Regex("^/v1/music/(art)/([^/]+)$").find(path)
            val failing = fail
            if (m != null) {
                val (of, type) = m.destructured.let { (a, b) -> if (a == "art") b to "cover" else a to b }
                pictures += Asked(of, type, number("w"), number("h"), ex.requestURI.toString())
                if (slow > 0) Thread.sleep(slow)
            } else paths += path
            val body = when {
                m != null -> picture
                path == "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}""".toByteArray()
                else -> answer(path)?.toByteArray()
            }
            ex.responseHeaders.add("Content-Type", if (m != null) "image/jpeg" else "application/json")
            if (body == null || m != null && failing) { ex.sendResponseHeaders(if (body == null) 404 else 503, -1); ex.close(); return@createContext }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}"
    fun asked(item: String): Int = pictures.count { it.item == item }
    fun waitFor(item: String) {
        val until = System.currentTimeMillis() + 10_000
        while (asked(item) == 0) { if (System.currentTimeMillis() > until) throw AssertionError("no picture of $item was asked for"); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(5) }
    }

    override fun close() { server.stop(0); threads.shutdownNow() }

    companion object {
        /** The app's own loader, with the one of Android's two ways to read a picture that works on a computer (with `GraphicsMode.Mode.NATIVE`). */
        @OptIn(DelicateCoilApi::class)
        fun readPicturesHere(app: RoxyApp) = SingletonImageLoader.setUnsafe(app.newImageLoader(app).newBuilder().imageDecoderEnabled(false).build())
    }
}
