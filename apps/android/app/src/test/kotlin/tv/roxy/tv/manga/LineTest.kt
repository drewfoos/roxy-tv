package tv.roxy.tv.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the web's lane.test.ts has for its line.ts. */
class LineTest {
    @Test fun `goes by the time in which anything came, side by side or not`() {
        val line = Line()
        assertNull(line.mbit())
        assertFalse(line.slow()) // nothing known: pages as they are
        line.add(0, 1000, 500_000)
        line.add(0, 1000, 500_000)
        assertEquals(8.0, line.mbit()!!, 0.01)
        assertTrue(line.slow())
        for (i in 0 until 8L) line.add(5000 + i * 100, 5020 + i * 100, 900_000)
        assertFalse(line.slow())
        line.add(9000, 9900, 900) // too small to say anything
        assertFalse(line.slow())
    }

    @Test fun `a phone told to save data counts as slow`() {
        val line = Line { true }
        line.add(0, 10, 900_000)
        assertTrue(line.slow())
    }

    @Test fun `a copy is asked for only where it is a good deal smaller`() {
        assertEquals(960, copyFor(700f, 2130))
        assertEquals(1280, copyFor(1170f, 2130))
        assertEquals(0, copyFor(700f, 784))
        assertEquals(0, copyFor(2400f, 4000)) // wider than the server makes them
        assertEquals(0, copyFor(700f, 0))
    }
}
