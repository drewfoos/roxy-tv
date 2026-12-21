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

    @Test fun aPressThatWasNotSavedIsSaidOnceAndNeverSaidDone() {
        // (Error audit 2026-12-20, PM-1/TV-14: it went back with only a log line, and the song's menu had said "Added" already.)
        val said = ArrayList<String>()
        val failing = Hearts(scope, notSaved = { kind, on, e -> said += "$kind $on ${e.message}" }) { _, _, _ -> throw IOException("no route") }
        var done = 0
        val here = ArrayList<String>()
        failing.toggle("track", "t1", loaded = false, saved = { done++ }, failed = { here += it.message.orEmpty() })
        assertFalse("back to what it was", failing.isOn("track", "t1", loaded = false))
        assertEquals("said once, with what it was meant to do", listOf("track true no route"), said)
        assertEquals("and to what pressed it (the car)", listOf("no route"), here)
        assertEquals("never done", 0, done)
        failing.toggle("album", "a1", loaded = true)
        assertEquals(listOf("track true no route", "album false no route"), said)
        assertEquals("Couldn't add it to your liked songs", heartNotSaved("track", true))
        assertEquals("Couldn't take it from your liked albums", heartNotSaved("album", false))
    }

    @Test fun donIsSaidOnlyOnceTheServerHasIt() {
        held = true
        var done = 0
        val said = ArrayList<String>()
        val h = Hearts(scope, notSaved = { _, _, _ -> said += "not saved" }) { _, _, _ -> CompletableDeferred<Unit>().also { waiting += it }.await() }
        h.toggle("track", "t1", loaded = false, saved = { done++ })
        assertTrue("shown at once", h.isOn("track", "t1", loaded = false))
        assertEquals("but not said done while the server has not answered", 0, done)
        waiting.single().complete(Unit)
        assertEquals(1, done)
        assertTrue(said.isEmpty())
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
