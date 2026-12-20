package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.log10

/**
 * The duck under another app's sound is a ramp to a fifth of the level, not a step to
 * almost nothing (Kodi audit 2026-12-19: -23.9 dB between two samples, and back the same way).
 */
class DuckTest {
    /** mpv's volume is cubic: the level of a volume, in dB. */
    private fun db(volume: Int) = 60 * log10(volume / 100.0)

    @Test fun downIsARampToAFifthOfTheLevel() {
        val ramp = Duck.ramp(Duck.FULL, Duck.LOW)
        assertEquals(Duck.STEPS, ramp.size)
        assertEquals(Duck.LOW, ramp.last())
        assertEquals("about -14 dB, as Android's own duck", -14.2, db(ramp.last()), 0.1)
        val levels = listOf(Duck.FULL) + ramp
        for ((a, b) in levels.zipWithNext()) {
            assertTrue("down all the way: $levels", b < a)
            assertTrue("no step of more than 3 dB (it was one of 24): ${db(a) - db(b)}", db(a) - db(b) < 3.0)
        }
        assertTrue("in about a quarter of a second", Duck.STEPS * Duck.STEP_MS in 150..400)
    }

    @Test fun upIsTheSameRampBack() {
        val ramp = Duck.ramp(Duck.LOW, Duck.FULL)
        assertEquals(Duck.STEPS, ramp.size)
        assertEquals(Duck.FULL, ramp.last())
        assertTrue((listOf(Duck.LOW) + ramp).zipWithNext().all { (a, b) -> b > a && db(b) - db(a) < 3.0 })
    }

    @Test fun aRampBegunPartOfTheWayIsShorterAndNoSteeper() {
        // The prompt ended while the sound was still on its way down.
        val part = Duck.ramp(79, Duck.FULL)
        assertEquals(3, part.size)
        assertEquals(Duck.FULL, part.last())
        assertTrue((listOf(79) + part).zipWithNext().all { (a, b) -> abs(db(b) - db(a)) < 3.0 })
        assertEquals("there already: nothing to set", emptyList<Int>(), Duck.ramp(Duck.FULL, Duck.FULL))
        assertEquals(listOf(Duck.LOW), Duck.ramp(60, Duck.LOW))
    }

    @Test fun theSessionDucksByTheRamp() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("override fun duck(on: Boolean) = this@PlayerSession.duck(on)" in session)
        val duck = session.substring(session.indexOf("    private fun duck(on: Boolean) {")).substringBefore("\n    }\n")
        assertTrue("from wherever the volume is", "Duck.ramp(volume, if (on) Duck.LOW else Duck.FULL)" in duck)
        assertTrue("a ramp under way gives way to the next", duck.indexOf("duckJob?.cancel()") in 0 until duck.indexOf("Duck.ramp("))
        assertTrue("step by step", "for (v in steps) { volume = v; player.setVolume(v); delay(Duck.STEP_MS) }" in duck)
        assertTrue("no step to 40 any more", "setVolume(if (on) 40 else 100)" !in session)
    }
}
