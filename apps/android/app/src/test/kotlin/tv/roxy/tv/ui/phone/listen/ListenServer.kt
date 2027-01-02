package tv.roxy.tv.ui.phone.listen

import tv.roxy.tv.ui.phone.StandInPages
import tv.roxy.tv.ui.phone.StandInServer
import tv.roxy.tv.ui.phone.manga.MangaServer
import org.junit.After
import kotlinx.coroutines.runBlocking

/**
 * A stand-in server with podcasts and audiobooks: what [answer] says, and where that is null
 * a small library of its own. What is next, what is followed and where one is in what are
 * kept as the real one keeps them, so a page that reads again sees what was pressed.
 */
class ListenServer(answer: (Asked) -> Any? = { null }) : StandInServer(answer) {
    private val cover = MangaServer.picture(300, 300)
    val next = ArrayList(listOf("e2", "b1"))
    val following = LinkedHashSet(listOf("s1"))
    val places = HashMap(mapOf("e1" to """{"positionMs":1500000,"ofMs":3600000,"heardAt":"2027-01-01T10:00:00Z"}"""))

    private fun item(id: String) = ITEMS.getValue(id).let { i -> places[id]?.let { i.dropLast(1) + ""","place":$it}""" } ?: i }
    private fun page(id: String): String = item(id).dropLast(1) + "," + PAGES.getValue(id) + "}"
    private fun show(id: String) = SHOWS.getValue(id).dropLast(1) + ""","following":${id in following}}"""
    private fun line() = """{"next":[${next.joinToString(",") { item(it) }}]}"""

    @Synchronized override fun own(a: Asked): Any? {
        if (a.path.startsWith("/v1/listen/art/")) return cover
        val p = a.path.removePrefix("/v1/listen").trim('/').split('/')
        if (p[0] == "files") return ByteArray(9000) { 7 }
        return when {
            !a.path.startsWith("/v1/listen") -> if (a.method == "GET") 404 else "{}"
            p == listOf("") -> """{"continue":[${places.keys.sorted().joinToString(",") { item(it) }}],"next":[${next.joinToString(",") { item(it) }}],"new":[${item("e2")}],"shows":[${following.joinToString(",", transform = ::show)}],"books":[${item("b1")}]}"""
            p[0] == "find" -> FOUND
            p[0] == "shows" && a.method == "POST" && p.size == 1 -> """{"id":"s2"}""".also { following += "s2" }
            p[0] == "shows" && p.last() == "episodes" -> """{"episodes":[${listOf("e2", "e1", "e3").filter { ITEMS.getValue(it).contains("\"showId\":\"${p[1]}\"") }.joinToString(",") { item(it) }}],"total":${if (p[1] == "s1") 3 else 0}}"""
            p[0] == "shows" && p.last() == "follow" -> { if (a.method == "PUT") following += p[1] else following -= p[1]; "" }
            p[0] == "shows" && p.last() == "refresh" -> """{"show":${show(p[1])}}"""
            p[0] == "shows" -> if (p[1] in SHOWS) """{"show":${show(p[1])},"about":[{"kind":"p","spans":[{"text":"Two people talk about kites, and nothing else."}]}],"choices":{}}""" else 404
            p[0] == "items" && p.last() == "place" -> if (a.method == "DELETE") { places -= p[1]; "" } else {
                val ms = Regex("\"positionMs\":(\\d+)").find(a.body)!!.groupValues[1]
                """{"positionMs":$ms,"finished":${"\"finished\":true" in a.body},"heardAt":"2027-01-02T10:00:00Z"}""".also { places[p[1]] = it }
            }
            p[0] == "items" -> if (p[1] in ITEMS) page(p[1]) else 404
            p[0] == "next" && a.method == "POST" -> { val id = Regex("\"id\":\"(\\w+)\"").find(a.body)!!.groupValues[1]; next -= id; if ("\"first\":true" in a.body) next.add(0, id) else next += id; line() }
            p[0] == "next" && a.method == "PUT" -> { next.clear(); next += Regex("\"(\\w+)\"").findAll(a.body.substringAfter('[')).map { it.groupValues[1] }; line() }
            p[0] == "next" -> { next -= p[1]; line() }
            p[0] == "choices" -> a.body
            p[0] == "books" -> """{"id":"b1"}"""
            p[0] == "import" -> """{"shows":[{"title":"Night Bus","url":"https://night.test/feed"},{"title":"Zebra","url":"https://zebra.test/feed"}]}"""
            else -> if (a.method == "GET") 404 else "{}"
        }
    }

    companion object {
        private fun episode(id: String, title: String, n: Int, min: Int, day: String) =
            """{"id":"$id","kind":"episode","title":"$title","showId":"s1","showTitle":"Kite Club","image":"ks1","publishedAt":"${day}T08:00:00Z","season":2,"number":"$n","lengthMs":${min * 60_000},"measured":true}"""
        val ITEMS = mapOf(
            "e1" to episode("e1", "The string", 1, 60, "2026-12-20"),
            "e2" to episode("e2", "The wind", 2, 45, "2026-12-27"),
            "e3" to episode("e3", "The very beginning", 0, 30, "2026-11-01"),
            "b1" to """{"id":"b1","kind":"book","title":"The Sea Captain","author":"A. Writer","reader":"B. Reader","image":"kb1","lengthMs":36000000,"measured":true}""",
        )
        private val PAGES = mapOf(
            "e1" to """"files":[{"id":"f1","startMs":0,"lengthMs":3600000,"type":"audio/mpeg","size":9000}],"chapters":[{"startMs":0,"title":"Hello"},{"startMs":900000,"title":"Knots"},{"startMs":2400000,"title":"Goodbye"}],"notes":[{"kind":"p","spans":[{"text":"We talk about string. "},{"text":"15:00","atMs":900000},{"text":" is where the knots are."}]}],"choices":{}""",
            "e2" to """"files":[{"id":"f2","startMs":0,"lengthMs":2700000,"type":"audio/mpeg","size":9000}],"choices":{}""",
            "e3" to """"files":[{"id":"f3","startMs":0,"lengthMs":1800000,"type":"audio/mpeg","size":9000}],"choices":{}""",
            "b1" to """"free":true,"files":[{"id":"g1","startMs":0,"lengthMs":18000000,"type":"audio/mpeg","size":9000},{"id":"g2","startMs":18000000,"lengthMs":18000000,"type":"audio/mpeg","size":9000}],"chapters":[{"startMs":0,"title":"Chapter 1"},{"startMs":18000000,"title":"Chapter 2"}],"choices":{}""",
        )
        val SHOWS = mapOf(
            "s1" to """{"id":"s1","title":"Kite Club","author":"The Kite People","image":"ks1","episodes":3,"latestAt":"2026-12-27T08:00:00Z","new":1}""",
            "s2" to """{"id":"s2","title":"Night Bus","author":"The Driver","image":"ks2","episodes":0}""",
        )
        const val FOUND = """{"shows":[{"title":"Night Bus","author":"The Driver","genre":"Stories","episodes":12,"feed":"https://night.test/feed"},{"title":"Kite Club","author":"The Kite People","feed":"https://kites.test/feed","showId":"s1"}],
            "books":[{"title":"The Lighthouse","author":"C. Keeper","lengthMs":7200000,"language":"English","ref":"free:7"}]}"""
    }
}

/** What the tests of the listening pages share: the real app, signed in to a [ListenServer], on a clock of the test's. */
abstract class ListenPages : StandInPages<ListenServer>() {
    override val server = ListenServer { says(it) }
    @After fun sidesAsFound() = runBlocking { app.prefs.setSide("video"); app.prefs.setHasListen(false); app.prefs.setHasManga(false); app.prefs.setHasMusic(false); app.prefs.setLastSound("music") }
}
