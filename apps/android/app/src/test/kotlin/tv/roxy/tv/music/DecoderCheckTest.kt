package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bench tool's own arithmetic: how one decoding of a song is measured against another. */
class DecoderCheckTest {
    private fun steps(vararg s: Int) = FloatArray(s.size) { s[it] / 32768f }

    @Test fun theSameSamplesDifferByNothing() {
        val d = difference(steps(0, 100, -200, 32767), steps(0, 100, -200, 32767))
        assertEquals(Difference(4, 0.0, 0.0, 0.0, 0), d)
    }

    @Test fun aFinerDecodingOfTheSameSoundIsWithinAStepAndSaysItIsFiner() {
        // 24-bit sound as floats: each sample within a 16-bit step of its 16-bit self, and most of them between two steps.
        val fine = floatArrayOf(100.4f / 32768, -200.5f / 32768, 3000.25f / 32768, 7f / 32768)
        val d = difference(fine, steps(100, -200, 3000, 7))
        assertTrue("within a step", d.worst <= 0.51)
        assertEquals("three of the four lie between two 16-bit steps", 0.75, d.finerThan16Bit, 0.0)
        assertEquals(0, d.outOfRange)
    }

    @Test fun aBrokenDecodingIsThousandsOfStepsAway() {
        val broken = floatArrayOf(0.9f, -0.9f, 1.5f, Float.NaN)
        val d = difference(broken, steps(100, -200, 3000, 7))
        assertTrue(d.worst > 20_000)
        assertTrue(d.rms > 10_000)
        assertEquals("beyond full scale, and what is no number at all", 2, d.outOfRange)
    }

    @Test fun onlyWhatBothHaveIsCompared() {
        assertEquals(2, difference(steps(1, 2, 3), steps(1, 2)).compared)
        assertEquals(Difference(0, 0.0, 0.0, 0.0, 0), difference(FloatArray(0), steps(1)))
    }
}
