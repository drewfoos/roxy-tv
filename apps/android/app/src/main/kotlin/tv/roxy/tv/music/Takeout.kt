package tv.roxy.tv.music

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.util.zip.ZipInputStream

/**
 * A Google Takeout's listening history, read on the phone and sent to the server as the
 * file has it (the server reads what an entry means: music/imported.go; the web's page is
 * music/takeout.ts). The file may be picked as it came, the Takeout's zip, or as the
 * history file taken out of it. A history of years is tens of megabytes: it is never read
 * whole, but cut into pieces of entries as it is read.
 */

/** Why a picked file is not a history: what it is not, said to the listener. */
class NotAHistory(message: String) : Exception(message)

/** The most entries one request sends (the server's importPiece). */
const val TAKEOUT_PIECE = 5000

/** The history file's name in a Takeout ("Takeout/YouTube and YouTube Music/history/watch-history.json"). */
private const val HISTORY_FILE = "watch-history.json"

/**
 * The history's text in [input]: the file itself, or the history file inside a Takeout's
 * zip. The caller closes [input].
 */
fun takeoutHistory(input: InputStream): Reader {
    val buffered = BufferedInputStream(input)
    buffered.mark(4)
    val head = ByteArray(4)
    var n = 0
    while (n < 4) {
        val got = buffered.read(head, n, 4 - n)
        if (got < 0) break
        n += got
    }
    buffered.reset()
    val zip = n == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2] == 3.toByte() && head[3] == 4.toByte()
    if (!zip) return InputStreamReader(buffered, Charsets.UTF_8)
    val entries = ZipInputStream(buffered)
    var sawPage = false
    while (true) {
        val e = entries.nextEntry ?: break
        val name = e.name.substringAfterLast('/')
        if (!e.isDirectory && name.equals(HISTORY_FILE, ignoreCase = true)) return InputStreamReader(entries, Charsets.UTF_8)
        if (name.equals("watch-history.html", ignoreCase = true)) sawPage = true
    }
    throw NotAHistory(
        if (sawPage) "This Takeout has its history as a web page. Ask Takeout again with JSON as the history's format."
        else "This zip has no watch-history.json. If Takeout made several zips, pick the one with the history in it.",
    )
}

/**
 * Cuts a JSON list into its entries, each as its own text, a piece at a time: the text of
 * every entry exactly as the file has it, for the server to read. Only the list's own
 * shape is read here (brackets, braces, quoted text), so a file of any size takes the
 * memory of one piece.
 */
class TakeoutEntries(reader: Reader) {
    private val r = reader as? java.io.BufferedReader ?: java.io.BufferedReader(reader, 64 * 1024)
    private var state = BEFORE
    private var held = NONE // a character read and not used yet

    private fun read(): Int {
        if (held != NONE) return held.also { held = NONE }
        return r.read()
    }

    private fun skipSpace(): Int {
        while (true) {
            val c = read()
            if (c == -1 || !Character.isWhitespace(c)) return c
        }
    }

    /** The next entries, at most [max]; empty once the list has ended. */
    fun next(max: Int = TAKEOUT_PIECE): List<String> {
        if (state == ENDED) return emptyList()
        if (state == BEFORE) {
            var c = skipSpace()
            if (c == 0xFEFF) c = skipSpace() // a byte-order mark
            if (c != '['.code) throw NotAHistory("This is not a Takeout history file: watch-history.json is a list of what was played.")
            state = INSIDE
            val first = skipSpace()
            if (first == ']'.code) {
                state = ENDED
                return emptyList()
            }
            held = first
        }
        val out = ArrayList<String>(minOf(max, 1024))
        while (out.size < max) {
            val first = skipSpace()
            if (first == -1) throw truncated()
            if (first == ']'.code) { // (a comma before the end: taken as the end)
                state = ENDED
                break
            }
            out += value(first)
            when (skipSpace()) {
                ','.code -> {}
                ']'.code -> { state = ENDED; break }
                -1 -> throw truncated()
                else -> throw NotAHistory("This is not a Takeout history file: it is not a list of entries.")
            }
        }
        return out
    }

    /** Every remaining piece, in order. */
    fun pieces(max: Int = TAKEOUT_PIECE): Sequence<List<String>> = sequence {
        while (true) {
            val piece = next(max)
            if (piece.isEmpty()) break
            yield(piece)
        }
    }

    /** One value, starting with [first], as text; the character after it is not read. */
    private fun value(first: Int): String {
        val b = StringBuilder()
        b.append(first.toChar())
        when (first.toChar()) {
            '{', '[' -> {
                var depth = 1
                var inText = false
                var escaped = false
                while (depth > 0) {
                    val c = read()
                    if (c == -1) throw truncated()
                    val ch = c.toChar()
                    b.append(ch)
                    if (inText) {
                        when {
                            escaped -> escaped = false
                            ch == '\\' -> escaped = true
                            ch == '"' -> inText = false
                        }
                    } else when (ch) {
                        '"' -> inText = true
                        '{', '[' -> depth++
                        '}', ']' -> depth--
                    }
                }
            }
            '"' -> {
                var escaped = false
                while (true) {
                    val c = read()
                    if (c == -1) throw truncated()
                    val ch = c.toChar()
                    b.append(ch)
                    when {
                        escaped -> escaped = false
                        ch == '\\' -> escaped = true
                        ch == '"' -> break
                    }
                }
            }
            else -> while (true) { // a number, true, false, null
                val c = read()
                if (c == -1 || c == ','.code || c == ']'.code || c == '}'.code || Character.isWhitespace(c)) {
                    held = c
                    break
                }
                b.append(c.toChar())
            }
        }
        return b.toString()
    }

    private fun truncated() = NotAHistory("The file ends in the middle of the history: was it downloaded whole?")

    private companion object {
        const val BEFORE = 0
        const val INSIDE = 1
        const val ENDED = 2
        const val NONE = -2
    }
}
