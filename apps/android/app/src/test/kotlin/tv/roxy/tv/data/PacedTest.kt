package tv.roxy.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** "At most once in ten minutes", and not at the very start (start-up has just looked). */
class PacedTest {
    @Test fun itIsDueOnceAGapAndNotAtTheStart() {
        val p = Paced(gapMs = 600_000, start = 1_000)
        val at = listOf(1_000L, 300_000L, 600_999L, 601_000L, 601_001L, 1_200_999L, 1_201_000L)
        assertEquals(listOf(false, false, false, true, false, false, true), at.map { p.due(it) })
    }
}
