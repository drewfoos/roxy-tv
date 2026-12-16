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
        val pieces = TakeoutEntries(takeoutHistory(ByteArrayInputStream(z))).pieces(5).toList()
        assertEquals(listOf(entry(1), entry(2)), pieces.flatten())
        // The history file picked by itself.
        assertEquals(listOf(entry(1), entry(2)), TakeoutEntries(takeoutHistory(ByteArrayInputStream(history.toByteArray()))).pieces(5).toList().flatten())
    }

    @Test fun aZipWithoutTheHistorySaysWhy() {
        val page = assertThrows(NotAHistory::class.java) { takeoutHistory(ByteArrayInputStream(zip("Takeout/YouTube and YouTube Music/history/watch-history.html" to "<html>"))) }
        assertTrue(page.message!!.contains("JSON"))
        val none = assertThrows(NotAHistory::class.java) { takeoutHistory(ByteArrayInputStream(zip("Takeout/YouTube and YouTube Music/videos/a.mp4" to "x"))) }
        assertTrue(none.message!!.contains("no watch-history.json"))
    }
}
