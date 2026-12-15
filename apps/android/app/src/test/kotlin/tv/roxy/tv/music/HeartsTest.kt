package tv.roxy.tv.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The hearts pressed on this phone (the web's rule, apps/web/src/music/Parts.tsx): shown
 * at once, told to the server, and winning over what a list says only until the server's
 * word is the later one.
 */
class HeartsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private val told = ArrayList<String>()

    /** The answers the server has not given yet, in the order they were asked for; empty: it answers at once. */
    private val waiting = ArrayList<CompletableDeferred<Unit>>()
    private var held = false
    private val hearts = Hearts(scope) { kind, id, on ->
        told += "$kind $id $on"
        if (held) CompletableDeferred<Unit>().also { waiting += it }.await()
    }

    private fun on(id: String = "t1", loaded: Boolean = false) = hearts.isOn("track", id, loaded)

    @Test fun aPressShowsAtOnceAndIsToldToTheServer() {
        assertFalse(on())
        assertTrue("what its list was loaded with, while nothing was pressed", on(loaded = true))
        val before = hearts.version.value
        hearts.toggle("track", "t1", loaded = false)
        assertTrue(on())
        assertTrue("what draws hearts is told to look again", hearts.version.value > before)
        hearts.toggle("track", "t1", loaded = false) // the list still says "not liked": the press goes by what is shown
        assertFalse(on())
        assertEquals(listOf("track t1 true", "track t1 false"), told)
    }

    @Test fun aPressThatWasNotSavedGoesBackToWhatItWas() {
        val failing = Hearts(scope) { _, _, _ -> throw IOException("no route") }
        failing.toggle("track", "t1", loaded = false)
        assertFalse(failing.isOn("track", "t1", loaded = false))
        failing.toggle("album", "a1", loaded = true)
        assertTrue("a like that could not be taken back is still a like", failing.isOn("album", "a1", loaded = true))
        assertTrue("and stays what it was when its list is read anew with the old word", failing.isOn("album", "a1", loaded = true))
    }

    @Test fun aPressThatFailsDoesNotUndoAPressMadeSince() {
        held = true
        hearts.toggle("track", "t1", loaded = false) // on, being told
        hearts.toggle("track", "t1", loaded = false) // off again, being told
        hearts.toggle("track", "t1", loaded = false) // and on once more
        waiting[0].completeExceptionally(IOException("the first press was not saved"))
        assertTrue("the last press stands: the first one's failing is not its business", on())
        waiting[1].complete(Unit)
        waiting[2].complete(Unit)
        assertTrue(on())
    }

    @Test fun thePressedWordWinsOverAListReadBeforeItAndGivesWayToOneAskedAfter() {
        val askedBefore = hearts.tick() // a list is asked for
        hearts.toggle("track", "t1", loaded = false) // pressed, and saved
        // That list arrives, with the word from before the press.
        hearts.seen(askedBefore, "track", listOf("t1" to false))
        assertTrue("the older word does not take the heart back", on())
        // Taken back on another device; a list asked for after says so.
        val before = hearts.version.value
        hearts.seen(hearts.tick(), "track", listOf("t9" to true, "t1" to false))
        assertFalse("a like taken back elsewhere stayed a like here, whatever was read", on())
        assertTrue(hearts.version.value > before)
        // And from then on the server's word is what counts, each time it is read.
        hearts.seen(hearts.tick(), "track", listOf("t1" to true))
        assertTrue(on())
    }

    @Test fun anAnswerThatComesWhileThePressIsStillBeingToldDoesNotTakeItBack() {
        held = true
        hearts.toggle("track", "t1", loaded = false)
        hearts.seen(hearts.tick(), "track", listOf("t1" to false))
        assertTrue("nobody knows yet whether that answer had the press in it", on())
        waiting[0].complete(Unit)
        assertTrue(on())
    }

    @Test fun anAnswerThatAgreesChangesNothingAndTellsNobody() {
        hearts.toggle("track", "t1", loaded = false)
        val before = hearts.version.value
        hearts.seen(hearts.tick(), "track", listOf("t1" to true, "t2" to true))
        assertEquals("nothing drawn needs to be drawn again", before, hearts.version.value)
        assertTrue("and a song nobody pressed is what its list says", on("t2", loaded = true))
    }

    @Test fun aSongAndAnAlbumWithTheSameIdAreTwoHearts() {
        hearts.toggle("album", "x", loaded = false)
        assertTrue(hearts.isOn("album", "x", loaded = false))
        assertFalse(hearts.isOn("track", "x", loaded = false))
        hearts.seen(hearts.tick(), "track", listOf("x" to false))
        assertTrue(hearts.isOn("album", "x", loaded = false))
    }

    @Test fun anotherProfileStartsWithNoneOfThem() {
        hearts.toggle("track", "t1", loaded = false)
        val before = hearts.version.value
        hearts.forget()
        assertFalse("what was pressed was the other profile's", on())
        assertTrue(hearts.version.value > before)
    }
}
