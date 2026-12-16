package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A Takeout's history read on the phone: found in the zip as it came, and cut into pieces
 * of entries, each the file's own text, without the file being read whole.
 */
class TakeoutTest {
    /** Entries as Takeout writes them, with what could fool a reader of the list's shape in their text. */
    private fun entry(i: Int) =
        """{"header":"YouTube Music","title":"Watched Song $i [live], \"quoted\" {x}","titleUrl":"https://music.youtube.com/watch?v=abcdefghij$i","subtitles":[{"name":"A\\B - Topic"}],"time":"2024-03-01T12:00:0${i % 10}Z","products":["YouTube"],"note":"one \" } quote, and ] } [ alone"}"""

    private fun read(text: String, max: Int) = TakeoutEntries(StringReader(text)).pieces(max).toList()

    private fun of(bytes: ByteArray) = takeoutEntriesOf(ByteArrayInputStream(bytes))

    @Test fun aListIsCutIntoPiecesOfItsEntriesAsTheFileHasThem() {
        val entries = (0 until 12).map(::entry)
        val pieces = read("[" + entries.joinToString(",") + "]", 5)
        assertEquals(listOf(5, 5, 2), pieces.map { it.size })
        assertEquals(entries, pieces.flatten())
    }

    @Test fun aFileWrittenOutOverLinesReadsTheSame() {
        // Takeout writes its history with a line and an indent for every field.
        val pretty = "﻿[ {\n  \"header\" : \"YouTube Music\",\n  \"title\" : \"Watched A\"\n}, {\n  \"header\" : \"YouTube\"\n} ]\n"
        val pieces = read(pretty, 5)
        assertEquals(2, pieces.single().size)
        assertTrue(pieces.single()[0].startsWith("{") && pieces.single()[0].endsWith("}") && pieces.single()[0].contains("Watched A"))
    }

    @Test fun aListThatEndsOnAFullPieceHasNoEmptyPieceAfterIt() {
        assertEquals(listOf(2, 2), read("[" + (0 until 4).joinToString(",") { entry(it) } + "]", 2).map { it.size })
        assertEquals(emptyList<List<String>>(), read("[ ]", 5))
    }

    @Test fun whatIsNotAHistoryIsSaidToBeNot() {
        for (text in listOf("""{"a":1}""", "<html>")) {
            val not = assertThrows(NotAHistory::class.java) { read(text, 5) }
            assertTrue(not.message!!, not.message!!.contains("watch-history.json is a list"))
        }
        // Whole entries, and no end to the list (a download that stopped between two).
        val open = assertThrows(NotAHistory::class.java) { read("[" + entry(1) + "," + entry(2), 5) }
        assertTrue(open.message!!.contains("ends in the middle"))
        // Cut short (a download that stopped).
        val cut = assertThrows(NotAHistory::class.java) { read("[" + entry(1) + "," + entry(2).take(40), 5) }
        assertTrue(cut.message!!.contains("ends in the middle"))
        assertThrows(NotAHistory::class.java) { read("[" + entry(1) + " x " + entry(2) + "]", 5) }
    }

    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun theZipAsItCameIsReadForItsHistory() {
        val history = "[" + entry(1) + "," + entry(2) + "]"
        val z = zip(
            "Takeout/archive_browser.html" to "<html></html>",
            "Takeout/YouTube and YouTube Music/playlists/Liked videos-videos.csv" to "Video ID,Time Added",
            "Takeout/YouTube and YouTube Music/history/search-history.json" to "[]",
            "Takeout/YouTube and YouTube Music/history/watch-history.json" to history,
        )
        assertEquals(listOf(entry(1), entry(2)), of(z).pieces(5).toList().flatten())
        // The history file picked by itself.
        assertEquals(listOf(entry(1), entry(2)), of(history.toByteArray()).pieces(5).toList().flatten())
    }

    /** The history as a web page, as Takeout writes it by default: a head, then entries each begun by its site's name. */
    private fun page(n: Int) = "<html><head><style>p { color: red }</style></head><body><div class=\"mdl-grid\">" +
        (0 until n).joinToString("") { i -> "<div class=\"outer-cell\"><div class=\"header-cell\">$TAKEOUT_PAGE_ENTRY" + "YouTube Music<br></p></div><div class=\"content-cell mdl-typography--body-1\">Watched&nbsp;<a href=\"https://music.youtube.com/watch?v=abcdefghij$i\">Song &lt;p class=&quot;x&quot;&gt; $i</a><br>Dec 15, 2025, 6:45:12 PM CST<br></div></div>" } +
        "</div></body></html>"

    @Test fun theHistoryAsAWebPageIsCutAtEachEntryAndSentAsText() {
        val got = of(page(5).toByteArray())
        assertEquals(TAKEOUT_PAGE_PIECE, got.piece)
        val pieces = got.pieces(2).toList()
        assertEquals(listOf(2, 2, 1), pieces.map { it.size })
        val texts = pieces.flatten().map { kotlinx.serialization.json.Json.decodeFromString<String>(it) }
        for ((i, t) in texts.withIndex()) {
            assertTrue(t, t.startsWith(TAKEOUT_PAGE_ENTRY + "YouTube Music<br>") && t.contains("abcdefghij$i") && t.indexOf(TAKEOUT_PAGE_ENTRY, 1) == -1)
        }
        assertTrue(texts.last().endsWith("</html>"))
        // Inside the zip as it came, too.
        assertEquals(5, of(zip("Takeout/YouTube and YouTube Music/history/watch-history.html" to page(5))).pieces().toList().flatten().size)
    }

    @Test fun aPageWithNoHistorySaysSo() {
        val none = assertThrows(NotAHistory::class.java) { of("<html><body>nothing here</body></html>".toByteArray()).next() }
        assertTrue(none.message!!.contains("holds no history"))
    }

    @Test fun aZipWithoutTheHistorySaysWhy() {
        val none = assertThrows(NotAHistory::class.java) { of(zip("Takeout/YouTube and YouTube Music/videos/a.mp4" to "x")) }
        assertTrue(none.message!!.contains("no watch-history"))
    }
}
