package tv.roxy.tv.music

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.JsonPrimitive

/**
 * A Google Takeout's listening history, read on the phone and sent to the server as the
 * file has it (the server reads what an entry means: music/imported.go; the web's page is
 * music/takeout.ts). The file may be picked as it came, the Takeout's zip, or as the
 * history file taken out of it, as a web page (Takeout's own default) or as JSON. A
 * history of years is a hundred megabytes: it is never read whole, but cut into pieces of
 * entries as it is read.
 */

/** Why a picked file is not a history: what it is not, said to the listener. */
class NotAHistory(message: String) : Exception(message)

/** The most entries one request sends (the server's importPiece). */
const val TAKEOUT_PIECE = 5000

/** The most entries of the history as a web page one request sends: each is about 1.5 KB of the page. */
const val TAKEOUT_PAGE_PIECE = 2000

/** What begins an entry of the history as a web page (the server's TakeoutPageEntry). */
const val TAKEOUT_PAGE_ENTRY = "<p class=\"mdl-typography--title\">"

/** The history file's names in a Takeout ("Takeout/YouTube and YouTube Music/history/watch-history.html"). */
private val HISTORY_FILES = setOf("watch-history.json", "watch-history.html")

/** Entries of a history, a piece at a time, each as JSON text to send as it is. */
interface TakeoutReader {
    /** How many entries a request takes of this kind. */
    val piece: Int

    /** The next entries, at most [max]; empty once the history has ended. */
    fun next(max: Int = piece): List<String>
}

/**
 * The history in [input]: the history file itself (as JSON or as a web page: Takeout's own
 * default), or the history file inside a Takeout's zip. The caller closes [input].
 */
fun takeoutEntriesOf(input: InputStream): TakeoutReader {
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
    if (!zip) return readerOf(InputStreamReader(buffered, Charsets.UTF_8))
    val entries = ZipInputStream(buffered)
    while (true) {
        val e = entries.nextEntry ?: break
        val name = e.name.substringAfterLast('/').lowercase()
        if (!e.isDirectory && name in HISTORY_FILES) return readerOf(InputStreamReader(entries, Charsets.UTF_8))
    }
    throw NotAHistory("This zip has no watch-history. If Takeout made several zips, pick the one with the history in it.")
}

/** A web page or a JSON list, by its first character. */
private fun readerOf(reader: Reader): TakeoutReader {
    val r = java.io.BufferedReader(reader, 64 * 1024)
    r.mark(4096)
    var first: Int
    var read = 0
    do {
        first = r.read()
        read++
    } while (first != -1 && (Character.isWhitespace(first) || first == 0xFEFF) && read < 4096)
    r.reset()
    return if (first == '<'.code) TakeoutPageEntries(r) else TakeoutEntries(r)
}

/**
 * Cuts the history as a web page into its entries: the page's text from each entry's head
 * to the next's, each sent as a JSON string for the server to read. Only the head is looked
 * for (a title on the page has its "<" written as "&lt;"), so a page of any size takes the
 * memory of one piece.
 */
class TakeoutPageEntries(reader: Reader) : TakeoutReader {
    private val r = reader as? java.io.BufferedReader ?: java.io.BufferedReader(reader, 64 * 1024)
    private var started = false
    private var ended = false
    override val piece = TAKEOUT_PAGE_PIECE

    /** Reads up to the next entry's head (true) or the end (false), keeping what it read in [into]. */
    private fun upToNext(into: StringBuilder?): Boolean {
        var matched = 0
        while (true) {
            val c = r.read()
            if (c == -1) return false
            into?.append(c.toChar())
            // ("<" stands only at the head's start, so a part matched that fails starts again here)
            matched = if (c == TAKEOUT_PAGE_ENTRY[matched].code) matched + 1 else if (c == '<'.code) 1 else 0
            if (matched == TAKEOUT_PAGE_ENTRY.length) {
                into?.setLength(into.length - TAKEOUT_PAGE_ENTRY.length)
                return true
            }
        }
    }

    override fun next(max: Int): List<String> {
        if (ended) return emptyList()
        if (!started) {
            if (!upToNext(null)) throw NotAHistory("This page holds no history. Pick watch-history.html from Takeout/YouTube and YouTube Music/history.")
            started = true
        }
        val out = ArrayList<String>(minOf(max, 1024))
        while (out.size < max) {
            val entry = StringBuilder(TAKEOUT_PAGE_ENTRY)
            val more = upToNext(entry)
            out += JsonPrimitive(entry.toString()).toString()
            if (!more) {
                ended = true
                break
            }
        }
        return out
    }
}

/**
 * Cuts a JSON list into its entries, each as its own text, a piece at a time: the text of
 * every entry exactly as the file has it, for the server to read. Only the list's own
 * shape is read here (brackets, braces, quoted text), so a file of any size takes the
 * memory of one piece.
 */
class TakeoutEntries(reader: Reader) : TakeoutReader {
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

    override val piece = TAKEOUT_PIECE

    override fun next(max: Int): List<String> {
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

/** Every remaining piece of a history, in order. */
fun TakeoutReader.pieces(max: Int = piece): Sequence<List<String>> = sequence {
    while (true) {
        val p = next(max)
        if (p.isEmpty()) break
        yield(p)
    }
}
