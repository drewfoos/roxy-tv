package tv.roxy.tv.ui.phone.manga

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A stand-in server with manga: the JSON is what [answer] says (a text, or bytes; null: its
 * own small library, below), its pages are real pictures of the size the volume gives them.
 */
class MangaServer(private val answer: (Asked) -> Any? = { null }) : AutoCloseable {
    data class Asked(val method: String, val path: String, val query: String, val body: String) {
        override fun toString() = "$method $path" + (if (query.isEmpty()) "" else "?$query") + if (body.isEmpty()) "" else " $body"
    }

    val asked = CopyOnWriteArrayList<Asked>()
    /** Every answer is this code while it is not null: the server has trouble. */
    @Volatile var failing: Int? = null
    // (Drawn here, on the test's own thread: Android's drawing first touched from another one ends the process.)
    private val pages = List(12) { picture(200, 300, it) }
    private val strips = List(12) { picture(400, 1600, it) }
    private val backs = picture(128 * 3, 480)
    private val cover = picture(200, 300)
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
    /** What was asked at [path], beside the pictures. */
    fun at(path: String): List<Asked> = asked.filter { it.path == path }
    /** The pages of [volume] asked for, in the order they were. */
    fun pages(volume: String): List<Int> = asked.mapNotNull { Regex("^/v1/manga/volumes/$volume/pages/(\\d+)$").find(it.path)?.groupValues?.get(1)?.toInt() }

    override fun close() { server.stop(0); threads.shutdownNow() }

    private fun own(a: Asked): Any? {
        if (Regex("/pages/|/art/|/backs/").containsMatchIn(a.path)) {
            val page = a.path.substringAfterLast('/').toIntOrNull()
            return if ("/backs/" in a.path) backs else if (page == null || "/pages/" !in a.path) cover else (if ("vStrip" in a.path) strips else pages)[page % 12]
        }
        return when (a.path) {
            "/v1/manga" -> HOME
            "/v1/manga/shelf" -> SHELF
            "/v1/manga/series/s1" -> SERIES
            "/v1/manga/volumes/v1" -> volume("v1", 1, 12, next = "v2")
            "/v1/manga/volumes/v2" -> volume("v2", 2, 12, previous = "v1", progress = """{"page":4,"readAt":"2026-12-01T10:00:00Z"}""")
            "/v1/manga/volumes/v3" -> volume("v3", 3, 3, previous = "v2")
            "/v1/manga/volumes/vStrip" -> volume("vStrip", 1, 10, strip = true)
            else -> if (a.method == "GET") 404 else "{}"
        }
    }

    companion object {
        /** A plain picture; a page's shade says which it is. */
        fun picture(w: Int, h: Int, page: Int? = null): ByteArray = ByteArrayOutputStream().also {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { drawColor(shade(page)); drawRect(4f, 4f, 20f, 20f, Paint().apply { color = Color.RED }) }
            b.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        fun shade(page: Int?): Int = if (page == null) Color.rgb(40, 60, 120) else Color.rgb(20 * page % 256, 200 - 10 * page % 200, 90)

        fun one(id: String, n: Int, pages: Int = 12, progress: String? = null) =
            """{"id":"$id","editionId":"e1","name":"Volume $n","unit":"volume","number":$n,"pages":$pages,"chapterFrom":${n * 5 - 4},"chapterTo":${n * 5},"cover":"c$n","addedAt":"2026-12-0${n}T10:00:00Z"${if (progress != null) ""","progress":$progress""" else ""}}"""
        fun series(id: String, title: String, more: String = "") = """{"id":"$id","title":"$title","volumes":3,"read":1,"cover":"c$id","year":2001,"genres":["Drama","Mystery"],"authors":[{"name":"A. Writer","role":"story"}],"overview":"They fly kites.","score":8.4$more}"""
        private const val HALF = """{"page":4,"readAt":"2026-12-01T10:00:00Z"}"""
        private const val DONE = """{"page":11,"finished":true,"readAt":"2026-11-01T10:00:00Z"}"""
        val VOLUMES = listOf(one("v1", 1, progress = DONE), one("v2", 2, progress = HALF), one("v3", 3, 3)).joinToString(",")
        val HOME = """{"continue":[{"series":${series("s1", "Kite Club")},"volume":${one("v2", 2, progress = HALF)}},{"series":${series("s2", "Night Bus")},"volume":${one("w1", 1)},"next":true}],
            "series":[${series("s1", "Kite Club")},${series("s2", "Night Bus", ""","favorite":true""")},${series("s3", "Zebra Crossing")}]}"""
        val SHELF = """{"series":[{"id":"s1","title":"Kite Club","volumes":[$VOLUMES],"backs":["b1"]},{"id":"s2","title":"Night Bus","volumes":[${one("w1", 1)}],"backs":["b2"]},{"id":"s3","title":"Zebra Crossing","volumes":[${one("z1", 1)}]}]}"""
        val SERIES = """{"series":${series("s1", "Kite Club")},"editions":[{"id":"e1","name":"Main edition","kind":"main","volumes":[$VOLUMES],"backs":["b1"]},{"id":"e2","name":"Colour","kind":"other","volumes":[${one("k1", 1)}]}],
            "continue":{"volume":${one("v2", 2, progress = HALF)}},"choices":{"mode":"","direction":"","shifted":false,"editionId":"","favorite":false},"anime":[{"id":"a1","type":"series","title":"Kite Club TV"}]}"""

        fun volume(id: String, n: Int, pages: Int, previous: String? = null, next: String? = null, progress: String? = null, strip: Boolean = false, choices: String = "{}", sizes: String? = null): String {
            val size = if (strip) "[400,1600]" else "[200,300]"
            return """{"series":${series("s1", "Kite Club")},"volume":${one(id, n, pages, progress).dropLast(1)},"strip":$strip},"edition":{"id":"e1","name":"Main edition","kind":"main","of":3},
                "pages":[${sizes ?: List(pages) { size }.joinToString(",")}],"chapters":[{"page":0,"name":"Chapter 1","title":"The string"},{"page":${pages / 2},"name":"Chapter 2"}],"choices":$choices,"version":"x"
                ${if (previous != null) ""","previous":${one(previous, n - 1)}""" else ""}${if (next != null) ""","next":${one(next, n + 1)}""" else ""}}"""
        }
    }
}
