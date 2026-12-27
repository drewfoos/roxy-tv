package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.player.ChangeOver.Act
import tv.roxy.tv.player.ChangeOver.Look
import tv.roxy.tv.player.ChangeOver.Why

/** When the film goes over to the stream opened beside it, and when it is not waited for any more. */
class ChangeOverTest {
    private val over = ChangeOver(begins = 108.0)
    private fun Act.take() = (this as? Act.Take) ?: throw AssertionError("$this")

    /** A film at 100 s and on, looked at ten times a second, until something is to be done; what it is, and where the film was. */
    private fun plays(from: Double = 100.0, seconds: Double = 60.0, look: (Double, Long) -> Look): Pair<Act, Double> {
        var t = 0L
        while (t <= seconds * 1000) {
            val l = look(from + t / 1000.0, t)
            val act = over.look(l)
            if (act != Act.Wait) return act to l.place
            t += 100
        }
        return Act.Wait to from + seconds
    }

    @Test fun theFilmGoesOverWhereTheOtherStreamBegins() {
        val (act, at) = plays { p, t -> Look(t, p, held = 6.0, last = 108.0.takeIf { p >= 108 }, next = 108.0.takeIf { p < 108 }) }
        // A little past the keyframe: from before it, mpv would begin at the one before.
        assertEquals(108.002, act.take().at, 1e-6)
        assertTrue("just before it: at $at, in ${act.take().inMs} ms", at < 108.0 && at + act.take().inMs / 1000.0 in 107.95..108.0)
    }

    @Test fun atTwiceTheSpeedItIsThereInHalfTheTime() {
        val act = over.look(Look(0, 107.9, speed = 2.0, held = 10.0, next = 108.0)).take()
        assertTrue("$act", act.inMs in 20..50)
    }

    // Two and a half seconds of it, or mpv stands and waits as soon as it has it.
    @Test fun notBeforeEnoughOfItIsHere() {
        val here = { p: Double -> if (p < 108.4) 1.0 else 5.0 }
        val (act, at) = plays { p, t -> Look(t, p, held = here(p), last = 108.0.takeIf { p >= 108 }, next = 108.0.takeIf { p < 108 }) }
        assertEquals("a moment late it is begun where the film is", at, act.take().at, 1e-6)
        assertEquals(108.4, at, 0.11)
        assertEquals(0L, act.take().inMs)
    }

    // What lies between the keyframe and the place is decoded first, with the picture standing:
    // seconds of it are worth waiting for the next one.
    @Test fun farPastAKeyframeTheNextOneIsWaitedFor() {
        val (act, at) = plays(from = 111.0) { p, t -> Look(t, p, held = 14.0, last = if (p < 118) 108.0 else 118.0, next = 118.0.takeIf { p < 118 }) }
        assertEquals(118.002, act.take().at, 1e-6)
        assertTrue("$at", at > 117.8)
    }

    @Test fun aFilmThatStandsForWantOfItsOldStreamGoesOverAsSoonAsItCan() {
        val (act, at) = plays(from = 111.0) { _, t -> Look(t, 111.0, starved = true, held = if (t < 5_000) 3.5 else 4.5, last = 108.0) }
        assertEquals(111.0, act.take().at, 0.0)
        assertEquals(111.0, at, 0.0)
    }

    @Test fun oneThatStandsShortOfItIsNotLeftStanding() {
        val (act, _) = plays { _, t -> Look(t, 104.0, starved = t >= 1_000, held = 9.0, next = 108.0) }
        assertEquals(Act.GiveUp(Why.Dry), act)
        // A moment's want of data is none.
        val other = ChangeOver(108.0)
        for (t in 0L..30_000L step 100) assertEquals("at $t", if (t < 30_000) Act.Wait else Act.GiveUp(Why.Late), other.look(Look(t, 104.0, starved = t % 1_000 < 500)))
    }

    @Test fun oneThatCannotBeOpenedIsGivenUpAtOnce() = assertEquals(Act.GiveUp(Why.Failed), over.look(Look(0, 100.0, held = -1.0)))

    @Test fun thirtySecondsAreEnough() {
        val (act, at) = plays { p, t -> Look(t, p, held = 0.0) }
        assertEquals(Act.GiveUp(Why.Late), act)
        assertEquals(130.0, at, 0.2)
    }

    // The time a film is paused is not the stream's.
    @Test fun aPausedFilmWaits() {
        for (t in 0L..59_000L step 100) assertEquals(Act.Wait, over.look(Look(t, 107.9, plays = false, held = 20.0, next = 108.0)))
        assertEquals("and goes over once it plays", 108.002, over.look(Look(59_100, 107.95, held = 20.0, next = 108.0)).take().at, 1e-6)
        val slow = ChangeOver(108.0)
        for (t in 0L..40_000L step 100) slow.look(Look(t, 100.0, plays = false, held = 0.0))
        assertEquals("nor does it count for a stream that takes its time", Act.Wait, slow.look(Look(40_100, 100.1, held = 0.0)))
        val other = ChangeOver(108.0)
        for (t in 0L..59_900L step 100) other.look(Look(t, 100.0, plays = false, held = 20.0, next = 108.0))
        assertEquals("a minute of it is worth no second connection", Act.GiveUp(Why.Stood), other.look(Look(60_000, 100.0, plays = false, held = 20.0, next = 108.0)))
    }

    // ---- how far ahead it begins ----

    @Test fun asFarAheadAsAStreamTakesOnThisLine() {
        assertEquals("not known", 8.0, ChangeOver.lead(null, 30.0, 1000.0)!!, 1e-9)
        assertEquals("at home", 3.0, ChangeOver.lead(300, 30.0, 1000.0)!!, 1e-9)
        assertEquals(6.5, ChangeOver.lead(1_500, 30.0, 1000.0)!!, 1e-9)
        assertEquals("a very slow one", 8.0, ChangeOver.lead(9_000, 30.0, 1000.0)!!, 1e-9)
        assertEquals("twice as fast, twice as far", 16.0, ChangeOver.lead(null, 30.0, 1000.0, speed = 2.0)!!, 1e-9)
    }

    // With two streams on the line the old one gets little more than it has.
    @Test fun noFurtherThanTheOldStreamLasts() {
        assertEquals(4.5, ChangeOver.lead(null, 5.0, 1000.0)!!, 1e-9)
        assertNull("nothing of it is here: the film stands either way", ChangeOver.lead(null, 1.2, 1000.0))
        assertEquals("a file on this device is all here", 8.0, ChangeOver.lead(null, null, 1000.0)!!, 1e-9)
    }

    @Test fun notInTheLastSeconds() {
        assertNull(ChangeOver.lead(null, 30.0, 20.0))
        assertNotNull(ChangeOver.lead(null, 30.0, 23.5))
        assertNotNull("a length nobody knows", ChangeOver.lead(null, 30.0, null))
    }

    @Test fun whatIsReadAtTheOpeningIsTheStreamsOwn() {
        fun of(bytes: Long, http: Boolean, conversion: Boolean) = openAheadOptions(bytes, http, conversion).toMap()
        assertEquals("10", of(0, http = true, conversion = false)["network-timeout"])
        assertEquals("a conversion may take half a minute to begin", "60", of(0, http = true, conversion = true)["network-timeout"])
        assertEquals("0.50", of(8L shl 20, http = true, conversion = false)["demuxer-mkv-subtitle-preroll-secs"])
        assertEquals("1.0", of(0, http = true, conversion = true)["demuxer-mkv-subtitle-preroll-secs"])
        // The same names as the load's own, or one of them would keep what the last file had.
        val load = loadfileOptions(false, 8L shl 20, http = true, conversion = false)!!.split(',').map { it.substringBefore('=') }.toSet()
        assertEquals(load, of(8L shl 20, http = true, conversion = false).keys)
    }

    @Test fun aPlaceIsSaidToTheMillisecond() {
        assertEquals("300", startOption(300.0))
        assertEquals("108.002", startOption(108.002))
        assertEquals("0", startOption(0.0))
    }
}
