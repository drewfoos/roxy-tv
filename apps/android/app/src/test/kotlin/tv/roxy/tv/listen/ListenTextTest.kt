package tv.roxy.tv.listen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.ListenShow
import java.time.LocalDateTime
import java.time.ZoneId

/** The words of podcasts and audiobooks: the web's own cases (apps/web/src/listen/text.test.ts), so the two say the same. */
class ListenTextTest {
    private val zone = ZoneId.of("America/Chicago")
    private fun item(lengthMs: Long? = 3_600_000, place: ListenPlace? = null, season: Int? = null, number: String? = null, part: String? = null, kind: String = "episode", show: String? = null, author: String? = null, day: String? = null) =
        ListenItem("a", kind, "T", lengthMs = lengthMs, place = place, season = season, number = number, part = part, showTitle = show, author = author, publishedAt = day)
    private fun at(ms: Long, finished: Boolean = false) = ListenPlace(ms, finished = finished, heardAt = "2027-01-01T00:00:00Z")
    private fun ms(y: Int, m: Int, d: Int, h: Int, min: Int = 0) = LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant()

    @Test fun `times and lengths`() {
        assertEquals(listOf("0:00", "1:01", "1:15:30", "10:00:00"), listOf(0L, 61_000, 4_530_000, 36_000_000).map(::clockOf))
        assertEquals(listOf("under a minute", "34 min", "1 hr", "1 hr 12 min"), listOf(20_000L, 34 * 60_000, 3_600_000, 72 * 60_000).map(::lasts))
        assertEquals(listOf("1×", "1.25×", "0.9×", "1.1×", "3×"), listOf(1f, 1.25f, 0.9f, 1.1f, 3f).map(::speedText))
        assertEquals("1.5 times as fast", speedSaid(1.5f))
    }

    @Test fun `a day by its name within the week, and with its year only where it could be taken for another`() {
        val now = ms(2027, 1, 2, 9).toEpochMilli()
        fun day(y: Int, m: Int, d: Int) = dayOf(ms(y, m, d, 23, 30).toString(), now, zone)
        assertEquals("Today", day(2027, 1, 2))
        assertEquals("Yesterday", day(2027, 1, 1))
        assertEquals("Tuesday", day(2026, 12, 29))
        assertEquals("Dec 17", day(2026, 12, 17))
        assertEquals("Jan 20, 2026", day(2026, 1, 20))
        assertEquals("Dec 14, 2024", day(2024, 12, 14))
        assertEquals("", dayOf(null, now, zone))
        assertEquals("", dayOf("soon", now, zone))
    }

    @Test fun `which one it is, and whose`() {
        assertEquals("S2 E14", numberOf(item(season = 2, number = "14")))
        assertEquals("E186", numberOf(item(number = "186")))
        assertEquals("Trailer", numberOf(item(part = "trailer", number = "1")))
        assertEquals("Bonus", numberOf(item(part = "bonus")))
        assertEquals("", numberOf(item()))
        assertEquals("Show", byOf(item(show = "Show", author = "Host")))
        assertEquals("Writer", byOf(item(kind = "book", author = "Writer")))
    }

    @Test fun `how long it is, or what is left of it`() {
        assertEquals("1 hr", howLong(item()))
        assertEquals("50 min left", howLong(item(place = at(600_000))))
        assertEquals("Under a minute left", howLong(item(place = at(3_590_000))))
        assertEquals("Played", howLong(item(place = at(3_600_000, true))))
        assertEquals("", howLong(item(lengthMs = null)))
        assertEquals(0.25f, shareOf(item(place = at(900_000)))!!, 0f)
        assertNull("no length, no line", shareOf(item(lengthMs = null, place = at(900_000))))
        assertNull("nor for one that was heard", shareOf(item(place = at(3_600_000, true))))
    }

    // A phone's row has room for about half of it: what the cover does not say stands first.
    @Test fun `a row's line begins with what its cover does not say`() {
        val now = ms(2027, 1, 2, 9).toEpochMilli()
        val e = item(show = "A podcast with quite a long name", season = 2, number = "14", day = "2026-12-17T12:00:00Z")
        assertEquals("Dec 17 · 1 hr · A podcast with quite a long name", factsOf(e, nowMs = now))
        assertEquals("on the podcast's own page its number instead", "S2 E14 · Dec 17 · 1 hr", factsOf(e, withShow = false, nowMs = now))
        assertEquals("50 min left · Writer", factsOf(item(kind = "book", author = "Writer", place = at(600_000))))
    }

    @Test fun `what stands under a podcast`() {
        assertEquals("3 new", showFacts(ListenShow("s", new = 3, episodes = 90)))
        assertEquals("99+ new", showFacts(ListenShow("s", new = 250)))
        assertEquals("1 episode", showFacts(ListenShow("s", episodes = 1)))
        assertEquals("2,431 episodes", showFacts(ListenShow("s", episodes = 2431)))
        assertEquals("Host", showFacts(ListenShow("s", author = "Host")))
    }

    @Test fun `says each trouble of a feed, and one it does not know`() {
        val all = listOf("gone", "missing", "locked", "no_feed", "too_large", "away", "something new").map(::troubleOf)
        assertEquals(6, all.take(6).toSet().size)
        assertTrue(all.all { it.endsWith(".") })
        assertEquals("", troubleOf(null))
    }
}
