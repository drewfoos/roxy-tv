package tv.roxy.tv.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every code of the server's table (docs/api/errors.md) has its words in the app, once
 * (errorWords), and they are the table's: the same refusal reads the same on the web, the
 * phone and the TV. The server's own failure keeps its reference, shown under the words.
 * Before, the app read 3 of the server's codes, wrapped others in "HTTP 409 POST /v1/…:
 * {json}", and dropped every reference (error audit EC-3, EC-4, EC-7, PV-16, TV-13).
 */
class ErrorWordsTableTest {
    private data class Row(val code: String, val status: Int, val says: String)

    /** The table's rows: code, its status, and the "What a client says" column. */
    private val rows: List<Row> by lazy {
        val doc = File("../../../docs/api/errors.md").readText()
        doc.lines().filter { it.startsWith("| `") }.mapNotNull { line ->
            val cells = line.trim().trim('|').split(Regex("""(?<!\\)\|""")).map { it.trim() }
            val code = Regex("""^`([a-z_]+)`$""").find(cells[0])?.groupValues?.get(1) ?: return@mapNotNull null
            val status = Regex("""^(\d{3})""").find(cells.getOrElse(1) { "" })?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
            Row(code, status, cells.getOrElse(3) { "" })
        }
    }

    /** The reasons table: reason and its words. */
    private val reasons: Map<String, String> by lazy {
        val doc = File("../../../docs/api/errors.md").readText()
        val from = doc.indexOf("The `reason` of `unauthorized`")
        doc.substring(from).lines().drop(1).takeWhile { it.isBlank() || it.startsWith("|") }.filter { it.startsWith("| `") && !it.startsWith("| `reason`") }.associate { line ->
            val cells = line.trim().trim('|').split("|").map { it.trim() }
            cells[0].trim('`') to cells[2].trim().removeSurrounding("\"")
        }
    }

    private fun refusalOf(r: Row, admin: Boolean = false, upstream: String? = null) = errorWords(
        ApiException(r.status, "SERVER SENTENCE.", errorCode = r.code, ref = "abcd1234", retryAfterSec = 30, upstream = upstream), admin = admin,
    )

    @Test fun theTableIsRead() {
        assertTrue("the table has its rows (${rows.size})", rows.size >= 50)
        assertTrue("and its reasons (${reasons.size})", reasons.size == 6)
    }

    @Test fun everyCodeOfTheTableHasWordsAndNoOther() {
        val table = rows.map { it.code }.toSet()
        assertEquals("in the table, not in the app", emptySet<String>(), table - KNOWN_CODES)
        assertEquals("in the app, not in the table", emptySet<String>(), KNOWN_CODES - table)
    }

    @Test fun theWordsAreTheTables() {
        val wrong = mutableListOf<String>()
        for (r in rows) {
            val shown = refusalOf(r)
            val says = r.says
            when {
                says.startsWith("The server's `error`") -> if (shown.text != "SERVER SENTENCE.") wrong += "${r.code}: '${shown.text}', want the server's sentence"
                '"' in says -> {
                    // The person's words: the first quoted sentence (the phone's and the web's where the TV has its own first).
                    val quoted = Regex("\"([^\"]+)\"").findAll(says.substringAfter("Phone and web:")).map { it.groupValues[1] }.first()
                    val want = quoted.replace("{wait}", "30 seconds").replace("{ doing X}", "").replace("{Service}", "A service the server uses")
                    if (shown.text != want) wrong += "${r.code}: '${shown.text}', want '$want'"
                    if ("\"Reference R\"" in says.substringBefore("An admin") && shown.ref != "abcd1234") wrong += "${r.code}: no reference"
                }
                else -> {} // "Nothing": a client says nothing (it asks again by itself).
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun anAdminIsToldWhatAnAdminCanDo() {
        val byCode = rows.associateBy { it.code }
        assertEquals("Discover needs a TMDB key: add one under Account → Server.", refusalOf(byCode.getValue("discover_not_set_up"), admin = true).text)
        assertEquals("Sonarr isn't answering. Check its address under Account → Server.", refusalOf(byCode.getValue("upstream_away"), admin = true, upstream = "sonarr").text)
        assertEquals("Radarr isn't answering. Try again later.", refusalOf(byCode.getValue("upstream_away"), upstream = "radarr").text)
    }

    @Test fun everySignOutReasonHasTheTablesWords() {
        for ((reason, words) in reasons) {
            assertEquals(reason, words, errorWords(ApiException(401, "Not signed in.", "unauthorized", reason = reason)).text)
        }
        assertEquals("You're signed out. Sign in again.", errorWords(ApiException(401, "Not signed in.", "unauthorized")).text)
    }

    @Test fun theServersOwnFailureKeepsItsReference() {
        val e = ApiException(500, "Something went wrong on the server (reference d00dfeed). The server's log says what.", "server_error", ref = "d00dfeed")
        val w = errorWords(e, doing = "loading this movie")
        assertEquals("Roxy had a problem loading this movie. Try again in a moment.", w.text)
        assertEquals("d00dfeed", w.ref)
        // As one text (the shared friendlyError), on a line of its own, and back apart again.
        val shown = tv.roxy.tv.data.friendlyError(e, "this movie")
        assertEquals("Roxy had a problem loading this movie. Try again in a moment.\nReference d00dfeed", shown)
        assertEquals(w, ErrorWords.of(shown))
        // An older answer with the reference only in its words.
        assertEquals("c0ffee12", errorWords(ApiException(500, "Something went wrong on the server (reference c0ffee12).")).ref)
    }

    @Test fun noRequestLineBodyOrAddressEverReachesTheWords() {
        val cases = listOf(
            ApiException(502, "Can't reach Roxy right now.", roxy = false),
            ApiException(409, "already approved"),
            java.net.ConnectException("Failed to connect to /192.168.1.125:8097"),
            java.net.SocketTimeoutException("timeout"),
            java.io.IOException("unexpected end of stream on http://192.168.1.125:8097/..."),
            NotRoxyAnswer(),
        )
        for (t in cases) {
            val s = errorWords(t).toString()
            assertFalse(s, s.contains("HTTP ") || s.contains("/v1/") || s.contains("{") || s.contains("192.168") || s.contains("timeout"))
        }
        assertEquals("Already approved.", errorWords(ApiException(409, "already approved")).text)
        assertEquals(AWAY_WORDS, errorWords(ApiException(502, "x", roxy = false)).text)
        assertEquals(SLOW_WORDS, errorWords(java.net.SocketTimeoutException("timeout")).text)
        assertEquals(NO_ROOM_WORDS, errorWords(java.io.IOException("write failed: ENOSPC (No space left on device)")).text)
    }

    @Test fun waitsAreSaidAsPeopleSayThem() {
        assertEquals("30 seconds", waitWords(30))
        assertEquals("1 second", waitWords(1))
        assertEquals("a minute", waitWords(61))
        assertEquals("5 minutes", waitWords(300))
        assertEquals("a moment", waitWords(null))
    }
}
