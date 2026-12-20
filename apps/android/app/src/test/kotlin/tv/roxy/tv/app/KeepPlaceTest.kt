package tv.roxy.tv.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.roxy.tv.keepPlaceWhilePlaying

/**
 * Where the music stands is written down every 10 s while a song plays (a kill keeps it).
 * The loop that did it woke every 10 s for as long as the process lived, music or not
 * (six-area audit L8, "the app-wide 10 s keep-place loop"): now nothing wakes while nothing plays.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KeepPlaceTest {
    private val scope = TestScope()
    private val playing = MutableStateFlow(false)
    private var kept = 0
    private var sleeps = 0

    private fun pass(ms: Long) { scope.advanceTimeBy(ms); scope.runCurrent() }

    @Test fun thePlaceIsKeptWhilePlayingAndNothingWakesOtherwise() {
        val job = scope.launch { keepPlaceWhilePlaying(playing, sleep = { sleeps++; kotlinx.coroutines.delay(it) }) { kept++ } }
        pass(60_000)
        assertEquals("nothing playing: nothing wakes", 0, sleeps)
        playing.value = true
        pass(25_000)
        assertEquals(2, kept)
        playing.value = false
        pass(0)
        val woke = sleeps
        pass(60_000)
        assertEquals("paused: nothing wakes", woke, sleeps)
        assertEquals(2, kept)
        job.cancel()
    }
}
