package tv.roxy.tv.player

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * From one episode to the next, with episodes on the phone and with the server slow, away
 * or gone in the middle (audit of 2026-12-27). It began with the Next button, which went
 * away when it was pressed and was back only once the server had been asked for the whole
 * show again: on a slow line for seconds, for episodes on the phone too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class NextEpisodeTest {
    private var world: PlayerWorld? = null
    @After fun over() { world?.close() }
    private fun world(onPhone: Set<Int> = emptySet(), start: Int = 100, episode: Int = 1) =
        PlayerWorld(start = start, episode = episode, onPhone = onPhone, fullscreen = true, settings = { it.copy(autoplay = true, nextCard = false) }).also { world = it }

    private val PlayerWorld.now get() = session.itemId
    private fun local(w: PlayerWorld) = w.lastAsked.startsWith("/")

    @Test fun theButtonStaysWhileTheServerIsAskedWhatFollows() {
        val w = world().shown().plays()
        assertTrue(w.session.ui.hasNext)
        w.hold("/v1/items")
        w.session.actions.next()
        w.quiet()
        assertEquals("i2", w.now)
        assertTrue("gone while the show is asked for", w.session.ui.hasNext)
        w.plays()
        assertTrue("gone while the show is asked for", w.session.ui.hasNext)
    }

    @Test fun theButtonStaysForEpisodesOnThePhone() {
        val w = world(onPhone = setOf(1, 2, 3)).shown().plays()
        w.hold("/v1/items")
        w.session.actions.next()
        w.quiet(); w.plays()
        assertEquals("i2", w.now)
        assertTrue("gone while the show is asked for", w.session.ui.hasNext)
        w.idle(1_500)
        w.session.actions.next()
        w.quiet()
        assertEquals("the one after it is on the phone: no server is needed for it", "i3", w.now)
        assertTrue(local(w))
    }

    @Test fun onePressedBeforeTheAnswerIsNotLost() {
        val w = world().shown().plays()
        w.hold("/v1/items"); w.hold("/v1/items/i3")
        w.session.actions.next()
        w.quiet(); w.plays(); w.idle(1_500)
        assertTrue("no button for an episode the app knows of", w.session.ui.hasNext)
        w.session.actions.next()
        w.idle(2_000)
        w.free("/v1/items"); w.free("/v1/items/i3")
        w.quiet(); w.idle(500); w.quiet()
        assertEquals("i3", w.now)
        assertFalse("nothing follows the last one", w.session.ui.hasNext)
    }

    @Test fun oneThatCameToThePhoneMeanwhilePlaysFromThere() {
        val w = world(onPhone = setOf(1)).shown().plays()
        w.comesToThePhone(2)
        w.quiet(); w.idle(1_000)
        w.session.actions.next()
        w.quiet()
        assertEquals("i2", w.now)
        assertTrue("streamed: ${w.lastAsked}", local(w))
    }

    @Test fun oneThatCameToThePhonePlaysFromThereWithoutAsking() {
        val w = world(onPhone = setOf(1)).shown().plays()
        w.hold("/v1/items"); w.hold("/v1/items/i2")
        w.comesToThePhone(2)
        w.quiet(); w.idle(1_000)
        w.session.actions.next()
        w.quiet()
        assertEquals("i2", w.now)
        assertTrue("streamed, on a line where nothing is answered: ${w.lastAsked}", local(w))
    }

    @Test fun oneThatCameToThePhoneWhileTheOneBeforeItOpened() {
        val w = world(onPhone = setOf(1, 2)).shown().plays()
        w.hold("/v1/items")
        w.session.actions.next()
        w.quiet() // on its way: not open yet
        w.comesToThePhone(3)
        w.quiet(); w.plays(); w.idle(1_000)
        w.session.actions.next()
        w.quiet()
        assertEquals("i3", w.now)
        assertTrue("streamed: ${w.lastAsked}", local(w))
    }

    @Test fun oneDeletedMeanwhileComesFromTheServer() {
        val w = world(onPhone = setOf(1, 2)).shown().plays()
        w.goesFromThePhone(2)
        w.quiet(); w.idle(1_000)
        w.session.actions.next()
        w.quiet()
        assertEquals("i2", w.now)
        assertFalse("a file that is not there: ${w.lastAsked}", local(w))
    }

    @Test fun oneDeletedMeanwhileIsNotOpenedWhileTheServerIsAsked() {
        val w = world(onPhone = setOf(1, 2)).shown().plays()
        w.hold("/v1/items"); w.hold("/v1/items/i2")
        w.goesFromThePhone(2)
        w.quiet(); w.idle(1_000)
        w.session.actions.next()
        w.quiet(); w.idle(500)
        assertEquals("a file that is not there: ${w.lastAsked}", "i1", w.now)
        w.free("/v1/items"); w.free("/v1/items/i2")
        w.quiet(); w.idle(500); w.quiet()
        assertEquals("i2", w.now)
        assertFalse(local(w))
    }

    @Test fun withTheServerGoneTheNextIsTheNextOnThePhone() {
        val w = world(onPhone = setOf(1, 3)).shown().plays()
        w.away = true
        w.idle(30_000, step = 500); w.quiet()
        w.session.actions.next()
        w.quiet(); w.plays()
        assertEquals("i3", w.now)
        assertTrue(local(w))
        assertTrue("says \"${w.session.osd}\"", w.session.osd.orEmpty().contains("isn't on this phone"))
    }

    @Test fun aBlipAtTheStartIsNoEpisodeWithoutNext() {
        val w = world()
        w.away = true
        w.shown().plays()
        assertFalse(w.session.ui.hasNext)
        w.away = false
        w.idle(90_000, step = 500); w.quiet()
        assertTrue("never asked again", w.session.ui.hasNext)
    }

    @Test fun oneAnswerThatFailedIsAskedForAgain() {
        val w = world()
        w.failing += "/v1/items"
        w.shown().plays()
        w.quiet()
        assertFalse(w.session.ui.hasNext)
        w.failing.clear()
        repeat(15) { w.idle(1_000, step = 250); w.quiet() }
        assertTrue("never asked again, with the server there all along", w.session.ui.hasNext)
    }

    @Test fun theNextOneComesFromTheAddressInUse() {
        val w = world().shown().plays()
        val other = w.server.url.replace("127.0.0.1", "localhost")
        runBlocking { w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = other)) }
        w.quiet(); w.plays()
        w.session.actions.next()
        w.quiet()
        assertEquals("i2", w.now)
        assertTrue("asked of ${w.lastAsked}", w.lastAsked.startsWith(other))
    }

    @Test fun theEndOfADownloadIsNotTheEndOfTheShowWhileTheServerIsSlow() {
        val w = world(onPhone = setOf(1, 2, 3), start = 1_425)
        w.hold("/v1/items")
        w.shown().plays()
        w.idle(20_000, step = 500)
        w.idle(10_000, step = 500)
        assertFalse("closed, with the next episode on the phone", "ended" in w.hostCalls)
        assertEquals("i2", w.now)
    }

    // Which of the two follows is the server's to say (episode 2 may be there), and it says nothing.
    @Test fun oneFurtherOnPlaysAtTheEndWhenTheServerDoesNotAnswer() {
        val w = world(onPhone = setOf(1, 3), start = 1_425)
        w.hold("/v1/items")
        w.shown().plays()
        w.idle(20_000, step = 500)
        w.idle(12_000, step = 500)
        assertFalse("closed, with an episode on the phone", "ended" in w.hostCalls)
        assertEquals("i3", w.now)
    }
}
