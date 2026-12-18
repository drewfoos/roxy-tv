package tv.roxy.tv.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.FontFile
import java.io.IOException

/**
 * A file's fonts apart (Fonts.kt): fetched once by their content, handed to the player as a
 * folder of that file's fonts, and anything that goes wrong is "open it as before".
 */
class FontsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bytes = mapOf(1 to "OTTO one".toByteArray(), 2 to "OTTO two".toByteArray(), 3 to "OTTO three".toByteArray())
    private fun font(i: Int, name: String = "F$i.ttf", body: ByteArray = bytes.getValue(i)) = FontFile(i, name, body.size.toLong(), FontStore.sha256(body))

    private val fetched = mutableListOf<Pair<String, Int>>()
    private var lists = mapOf(
        "ep1" to listOf(font(1), font(2, "Two.otf")),
        "ep2" to listOf(font(1), font(3)), // shares font 1 with ep1
    )
    private fun store(max: Long = FontStore.MAX_BYTES) = FontStore(
        tmp.root,
        list = { lists[it] ?: throw IOException("HTTP 404") },
        fetch = { s, i -> synchronized(fetched) { fetched += s to i }; bytes.getValue(i) },
        maxBytes = max,
    )

    @Test fun aFilesFontsAreGivenAsAFolderOfThemOnly() = runBlocking {
        val dir = store().folderFor("ep1")
        assertNotNull(dir)
        val files = dir!!.listFiles()!!.sortedBy { it.name }
        assertEquals(listOf("000.ttf", "001.otf"), files.map { it.name })
        assertArrayEquals(bytes.getValue(1), files[0].readBytes())
        assertArrayEquals(bytes.getValue(2), files[1].readBytes())
    }

    @Test fun aFontIsFetchedOnceForEveryFileThatCarriesIt() = runBlocking {
        val s = store()
        s.folderFor("ep1")
        s.folderFor("ep2")
        s.folderFor("ep1")
        assertEquals("font 1 once, 2 once, 3 once", 3, fetched.size)
        assertEquals(listOf("000.ttf", "001.ttf"), s.folderFor("ep2")!!.listFiles()!!.map { it.name }.sorted())
    }

    @Test fun fontsFetchedAheadNeedNoFetchWhenTheFileOpens() = runBlocking {
        val s = store()
        s.fetchAhead("ep2")
        val before = fetched.size
        assertNotNull(s.folderFor("ep2"))
        assertEquals(before, fetched.size)
    }

    @Test fun aFontThatIsNotWhatItsNameSaysOpensTheFileAsBefore() = runBlocking {
        lists = mapOf("bad" to listOf(font(1), FontFile(2, "Two.otf", 8, FontStore.sha256("something else".toByteArray()))))
        assertNull(store().folderFor("bad"))
        assertFalse("not kept", tmp.root.resolve("kept").listFiles().orEmpty().any { it.name == FontStore.sha256("something else".toByteArray()) })
    }

    @Test fun anOlderServerOpensTheFileAsBefore() = runBlocking {
        assertNull(store().folderFor("a file the server has no font list for"))
    }

    @Test fun keptFontsBeyondTheirRoomGoTheOldestFirst() = runBlocking {
        val s = store(max = 10)
        val one = s.folderFor("ep1")!!
        Thread.sleep(20)
        s.folderFor("ep2")
        val kept = tmp.root.resolve("kept").listFiles()!!.filter { !it.name.startsWith(".") }
        assertTrue("within the room: ${kept.map { it.length() }}", kept.sumOf { it.length() } <= 10 || kept.size == 1)
        // The folder a file was given keeps its fonts whatever is let go.
        assertEquals(2, one.listFiles()!!.size)
    }

    @Test fun onlyTheLastFewFoldersAreKept() = runBlocking {
        val many = (1..10).associate { "f$it" to listOf(font(1)) }
        lists = many
        val s = store()
        for (k in many.keys) { s.folderFor(k); Thread.sleep(5) }
        val folders = tmp.root.resolve("now").listFiles()!!.filter { it.isDirectory }
        assertEquals(FontStore.FOLDERS_KEPT, folders.size)
        assertTrue("the newest is among them", folders.any { it.name == "f10" })
    }

    @Test fun whichFilesOpenWithTheirFontsApart() {
        assertTrue(fontsApartWanted("matroska,webm", 3, local = false, transcoded = false))
        assertTrue(fontsApartWanted("mkv", 1, local = false, transcoded = false))
        assertFalse("no attachments", fontsApartWanted("matroska,webm", 0, local = false, transcoded = false))
        assertFalse("a download", fontsApartWanted("matroska,webm", 3, local = true, transcoded = false))
        assertFalse("a conversion", fontsApartWanted("matroska,webm", 3, local = false, transcoded = true))
        assertFalse("an MP4", fontsApartWanted("mov,mp4,m4a,3gp,3g2,mj2", 3, local = false, transcoded = false))
    }

    @Test fun theAddressAFileOpensOn() {
        assertEquals("http://s/v1/stream/a?mt=t&attachments=apart", apartAddress("http://s/v1/stream/a?mt=t", "/f", transcoded = false))
        assertEquals("http://s/v1/stream/a?attachments=apart", apartAddress("http://s/v1/stream/a", "/f", transcoded = false))
        assertEquals("no folder: as it is", "http://s/v1/stream/a", apartAddress("http://s/v1/stream/a", null, transcoded = false))
        assertEquals("a conversion: as it is", "http://s/t?x=1", apartAddress("http://s/t?x=1", "/f", transcoded = true))
        assertEquals("a file on the device: as it is", "/data/ep.mkv", apartAddress("/data/ep.mkv", "/f", transcoded = false))
        assertEquals("not twice", "http://s/a?attachments=apart", apartAddress("http://s/a?attachments=apart", "/f", transcoded = false))
    }
}
