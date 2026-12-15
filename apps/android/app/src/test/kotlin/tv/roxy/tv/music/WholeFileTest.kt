package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** A kept file (the queue, the listens) is replaced whole or left as it was. */
class WholeFileTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file() = File(folder.root, "kept.json")

    @Test fun theTextBecomesTheFilesWholeContentAndNothingIsLeftBesideIt() {
        assertTrue(writeWhole(file(), "one"))
        assertTrue(writeWhole(file(), "two"))
        assertEquals("two", file().readText())
        assertEquals(listOf("kept.json"), folder.root.list()!!.toList())
        assertTrue("in a folder that is not there yet, too", writeWhole(File(folder.root, "sub/kept.json"), "x"))
    }

    @Test fun whenTheNewTextCannotBePutInPlaceWhatWasKeptStaysAsItWas() {
        writeWhole(file(), "the queue as it was")
        // The step that puts the new text in the file's place fails (a full disk, a folder gone read-only).
        assertFalse(writeWhole(file(), "the new queue") { _, _ -> throw IOException("no space left on device") })
        assertEquals("deleted first, to make way, it was gone and nothing had taken its place", "the queue as it was", file().readText())
        assertEquals("and no half of a file lies beside it", listOf("kept.json"), folder.root.list()!!.toList())
    }

    @Test fun aFileThatCannotBeWrittenAtAllIsAnAnswerNotACrash() {
        val inTheWay = File(folder.root, "a-file").apply { writeText("x") }
        assertFalse(writeWhole(File(inTheWay, "kept.json"), "text"))
        assertEquals("x", inTheWay.readText())
    }
}
