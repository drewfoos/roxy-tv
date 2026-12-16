package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** The sound split into bands, the visualisers' driver, and their pieces (SoundBands.kt, Visualiser.kt, VisualiserParts.kt). */
class VisualiserTest {
    // ---- the bands

    private fun sine(hz: Float, rate: Int, amplitude: Float, frames: Int, channels: Int = 1): ByteBuffer {
        val b = ByteBuffer.allocate(frames * channels * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) repeat(channels) { b.putFloat(amplitude * sin(2 * PI * hz * i / rate).toFloat()) }
        b.flip()
        return b
    }

    private fun bandOf(hz: Float, rate: Int): Int {
        val edges = SoundBands.edges(rate)
        return (0 until SoundBands.COUNT).first { hz >= edges[it] && hz < edges[it + 1] }
    }

    @Test fun theBandsAreSpacedByPitchUpToHalfTheRate() {
        val edges = SoundBands.edges(44_100)
        assertEquals(17, edges.size)
        assertEquals(40f, edges.first(), 0.01f)
        assertEquals(16_000f, edges.last(), 1f)
        val steps = edges.toList().zipWithNext { a, b -> b / a }
        assertTrue("each a step of the same pitch: $steps", steps.all { abs(it - steps[0]) < 0.001f })
        assertEquals("a low rate's bands stop at half of it", 11_025f, SoundBands.edges(22_050).last(), 1f)
    }

    @Test fun aToneLightsItsOwnBand() {
        for (hz in listOf(60f, 130f, 440f, 1000f, 5000f, 12_000f)) {
            val split = SoundBands(48_000)
            split.take(sine(hz, 48_000, 0.5f, SoundBands.SIZE), float = true, channels = 1)
            val out = FloatArray(SoundBands.COUNT)
            assertTrue(split.bands(out))
            val own = bandOf(hz, 48_000)
            val loudest = out.indices.maxBy { out[it] }
            // The lowest bands are a step or two of the transform wide (a window of 2048 at 48 kHz): a low note lights its band or the one beside it.
            if (hz < 200f) {
                assertTrue("$hz Hz: ${out.toList()}", abs(loudest - own) <= 1)
                continue
            }
            assertEquals("$hz Hz: ${out.toList()}", own, loudest)
            // Half of full scale is -6 dB: 54 of the 60 dB the bands span.
            assertEquals("$hz Hz", 0.9f, out[own], 0.06f)
            for (b in out.indices) if (abs(b - own) > 2) assertTrue("$hz Hz leaves band $b dark: ${out[b]}", out[b] < out[own] - 0.3f)
        }
    }

    @Test fun silenceIsNothingAndNothingIsSaidBeforeTheWindowIsFull() {
        val split = SoundBands(44_100)
        val out = FloatArray(SoundBands.COUNT) { 0.5f }
        split.take(sine(440f, 44_100, 0.5f, SoundBands.SIZE - 1), float = true, channels = 1)
        assertFalse("one sample short", split.bands(out))
        assertEquals("and what was there is left", 0.5f, out[0], 0f)
        val quiet = SoundBands(44_100)
        quiet.take(ByteBuffer.allocate(SoundBands.SIZE * 2).order(ByteOrder.nativeOrder()), float = false, channels = 1)
        assertTrue(quiet.bands(out))
        assertTrue(out.all { it == 0f })
        split.take(sine(440f, 44_100, 0.5f, 1), float = true, channels = 1)
        assertTrue("full now", split.bands(out))
        split.clear()
        assertFalse("a seek starts the window again", split.bands(out))
    }

    @Test fun twoChannelsAreHeardAsOneAndSixteenBitAsFloat() {
        val stereo = SoundBands(48_000).apply { take(sine(1000f, 48_000, 0.5f, SoundBands.SIZE, channels = 2), float = true, channels = 2) }
        val mono = SoundBands(48_000).apply { take(sine(1000f, 48_000, 0.5f, SoundBands.SIZE), float = true, channels = 1) }
        val a = FloatArray(SoundBands.COUNT)
        val b = FloatArray(SoundBands.COUNT)
        stereo.bands(a)
        mono.bands(b)
        for (i in a.indices) assertEquals(b[i], a[i], 0.001f)
        val shorts = ByteBuffer.allocate(SoundBands.SIZE * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until SoundBands.SIZE) shorts.putShort((16384 * sin(2 * PI * 1000 * i / 48_000)).toInt().toShort())
        shorts.flip()
        val sixteen = SoundBands(48_000).apply { take(shorts, float = false, channels = 1) }
        val c = FloatArray(SoundBands.COUNT)
        sixteen.bands(c)
        for (i in c.indices) assertEquals(b[i], c[i], 0.01f)
    }

    @Test fun theTransformIsRight() {
        // A single impulse spreads evenly; a cosine of k cycles stands at k and n - k.
        val n = 16
        val re = FloatArray(n).also { it[0] = 1f }
        val im = FloatArray(n)
        SoundBands.fft(re, im)
        assertTrue(re.all { abs(it - 1f) < 1e-5f } && im.all { abs(it) < 1e-5f })
        val cos = FloatArray(n) { kotlin.math.cos(2 * PI * 3 * it / n).toFloat() }
        val im2 = FloatArray(n)
        SoundBands.fft(cos, im2)
        for (k in 0 until n) {
            val m = hypot(cos[k], im2[k])
            assertEquals("bin $k", if (k == 3 || k == n - 3) n / 2f else 0f, m, 1e-3f)
        }
    }

    // ---- the driver

    private fun bands(v: Float) = FloatArray(SoundBands.COUNT) { v }

    @Test fun theBandsRiseQuicklyAndFallSlowlyAboveTheirFloor() {
        val d = Visualiser()
        d.step(0.03f, playing = true, loudness = 0.5f, heard = bands(1f))
        assertEquals("a rise in one time constant", 1f - kotlin.math.exp(-1f), d.bands[0], 0.01f)
        repeat(40) { d.step(0.05f, true, 0.5f, bands(1f)) }
        assertEquals(1f, d.bands[0], 0.001f)
        d.step(0.03f, true, 0.5f, bands(Visualiser.BAND_FLOOR))
        assertTrue("a fall takes longer: ${d.bands[0]}", d.bands[0] > 0.8f)
        repeat(100) { d.step(0.05f, true, 0.5f, bands(Visualiser.BAND_FLOOR)) }
        assertEquals("the floor and under is nothing", 0f, d.bands[0], 0.001f)
        repeat(100) { d.step(0.05f, true, 0.5f, bands(0.675f)) }
        assertEquals("half way over the floor is half", 0.5f, d.bands[0], 0.001f)
    }

    @Test fun withNoBandsMeasuredTheyShimmerGently() {
        val d = Visualiser()
        repeat(100) { d.step(0.05f, true, 0.5f, heard = null) }
        assertTrue(d.bands.all { it in 0.03f..0.17f })
        repeat(100) { d.step(0.05f, playing = false, loudness = 0f, heard = null) }
        assertTrue("stopped: nothing", d.bands.all { it < 0.001f })
    }

    @Test fun aSuddenLoudPartIsABeatButNotTwoTooClose() {
        val d = Visualiser()
        repeat(40) { d.step(0.05f, true, 0.2f, null) }
        // (The music starting is a rise too: counted from here.)
        val at = d.beats
        repeat(40) { d.step(0.05f, true, 0.2f, null) }
        assertEquals("steady: no beat", at, d.beats)
        d.step(0.016f, true, 0.9f, null)
        assertEquals("a jump well over the level so far", at + 1, d.beats)
        assertTrue(d.lastBeat > 0.3f)
        repeat(3) { d.step(0.016f, true, 0.2f, null) }
        d.step(0.016f, true, 0.95f, null)
        assertEquals("not 0.14 s after the last", at + 1, d.beats)
        repeat(30) { d.step(0.05f, true, 0.2f, null) }
        d.step(0.016f, true, 0.9f, null)
        assertEquals(at + 2, d.beats)
        // A moderate jump is a beat too (a hit is three times the jump over the level so far).
        val moderate = Visualiser()
        repeat(60) { moderate.step(0.05f, true, 0.3f, null) }
        val before = moderate.beats
        moderate.step(0.016f, true, 0.5f, null)
        assertEquals(before + 1, moderate.beats)
        // A slow swell is no beat: the beat rises, but never by much in one step.
        val swell = Visualiser()
        repeat(60) { swell.step(0.05f, true, 0.2f, null) }
        val swelling = swell.beats
        var loud = 0.2f
        while (loud < 0.95f) {
            loud += 0.02f
            swell.step(0.016f, true, loud, null)
        }
        assertEquals("a swell: ${swell.beats - swelling} beats", swelling, swell.beats)
        // Steady loud music is no beat.
        val steady = Visualiser()
        repeat(200) { steady.step(0.016f, true, 0.8f, null) }
        assertTrue("only the first rise: ${steady.beats}", steady.beats <= 1)
    }

    @Test fun itComesInWhenTheMusicPlaysAndSinksWhenItStops() {
        val d = Visualiser()
        assertFalse(d.shown)
        d.step(0.3f, true, 0.5f, null)
        assertTrue(d.shown)
        assertEquals(1f - kotlin.math.exp(-0.05f / 0.3f), d.presence, 0.01f)
        repeat(60) { d.step(0.05f, true, 0.5f, null) }
        assertTrue(d.presence > 0.99f)
        repeat(200) { d.step(0.05f, false, 0f, null) }
        assertEquals("sunk away for good", 0f, d.presence, 0f)
        assertFalse(d.shown)
    }

    @Test fun theBandsAreReadAcrossAndAveraged() {
        val d = Visualiser()
        val ramp = FloatArray(SoundBands.COUNT) { Visualiser.BAND_FLOOR + (1f - Visualiser.BAND_FLOOR) * it / 15f }
        repeat(200) { d.step(0.05f, true, 0.5f, ramp) }
        assertEquals(0f, d.levelAt(0f), 0.001f)
        assertEquals(1f, d.levelAt(1f), 0.001f)
        assertEquals("half way between bands 7 and 8", 7.5f / 15f, d.levelAt(0.5f), 0.001f)
        assertEquals((0 + 1 + 2 + 3 + 4) / 5f / 15f, d.averageOf(0, 5), 0.001f)
    }

    // ---- the pieces

    @Test fun barsFillTheWidthWithEvenGaps() {
        assertEquals(31, VisualiserParts.BARS)
        val width = 380f
        val first = VisualiserParts.bar(0, width)
        val last = VisualiserParts.bar(VisualiserParts.BARS - 1, width)
        val gap = VisualiserParts.bar(1, width).first - (first.first + first.second)
        assertEquals("the gap at the left as between", gap, first.first, 0.01f)
        assertEquals("and at the right", gap, width - (last.first + last.second), 0.01f)
        assertEquals("a bar 0.68 of its slot", 0.68f / 0.32f, first.second / gap, 0.01f)
        assertEquals(3f, VisualiserParts.barHeight(0f, 500f, 1f), 0f)
        assertEquals(3f + 0.22f * 500f, VisualiserParts.barHeight(1f, 500f, 1f), 0.01f)
        assertEquals("sunk with the presence", 3f, VisualiserParts.barHeight(1f, 500f, 0f), 0f)
    }

    @Test fun aSeekBarReachesOutWithTheMusic() {
        assertEquals("silence: the bar's own shape", 10f, VisualiserParts.mirroredReach(10f, 0f, 1f), 0f)
        assertEquals(32f, VisualiserParts.mirroredReach(10f, 1f, 1f), 0.001f)
        assertEquals("a bar shorter than its caps", 22f, VisualiserParts.mirroredReach(-2f, 1f, 1f), 0.001f)
    }

    @Test fun wavesStandAtTheirRestAndRiseWithTheirBands() {
        for (w in VisualiserParts.WAVES) {
            assertEquals(w.rest, VisualiserParts.waveHeight(w, 100f, 400f, 3f) { 0f }, 0.0001f)
            val loud = VisualiserParts.waveHeight(w, 100f, 400f, 3f) { 1f }
            assertTrue(loud in (w.rest + 0.45f - 0.001f)..(w.rest + 1f + 0.001f))
        }
        // The second reads the bands the other way round.
        val second = VisualiserParts.WAVES[1]
        assertEquals(VisualiserParts.waveHeight(VisualiserParts.WAVES[0], 0f, 400f, 0f) { if (it < 0.5f) 1f else 0f } > VisualiserParts.WAVES[0].rest, true)
        assertEquals("highs at the left", second.rest, VisualiserParts.waveHeight(second, 0f, 400f, 0f) { if (it < 0.5f) 1f else 0f }, 0.0001f)
    }

    @Test fun theEdgesFollowTheLowsMidsAndHighs() {
        val d = Visualiser()
        val lows = FloatArray(SoundBands.COUNT) { if (it < 5) 1f else Visualiser.BAND_FLOOR }
        repeat(200) { d.step(0.05f, true, 0.5f, lows) }
        val e = VisualiserParts.edges(d, 1f)
        assertTrue("the foot lit: ${e.foot}", e.foot > 0.35f)
        assertEquals(0f, e.sides, 0.001f)
        assertEquals(0f, e.top, 0.001f)
    }

    @Test fun theOutlineGoesRoundTheCoverMirroredLowsAtItsFoot() {
        val w = 300f
        val h = 300f
        val r = 16f
        val spokes = VisualiserParts.spokes(w, h, r)
        assertEquals("in pairs", 0, spokes.size % 2)
        for (i in spokes.indices step 2) {
            val (a, b) = spokes[i] to spokes[i + 1]
            assertEquals(-a.x, b.x, 0.001f)
            assertEquals(a.y, b.y, 0.001f)
            assertEquals(a.reads, b.reads, 0f)
            assertEquals("pointing out", 1f, hypot(a.nx, a.ny), 0.001f)
            // On the cover's outline: on a flat side, or at the corner's radius from its middle.
            val cx = (abs(a.x) - (w / 2 - r)).coerceAtLeast(0f)
            val cy = (abs(a.y) - (h / 2 - r)).coerceAtLeast(0f)
            if (cx > 0f && cy > 0f) assertEquals(r, hypot(cx, cy), 0.01f) else assertTrue(abs(abs(a.x) - w / 2) < 0.01f || abs(abs(a.y) - h / 2) < 0.01f)
        }
        val lowest = spokes.minBy { it.reads }
        val highest = spokes.maxBy { it.reads }
        assertTrue("the lows at the foot's middle", lowest.y > 0f && abs(lowest.x) < 10f)
        assertTrue("the highs at the top's middle", highest.y < 0f && abs(highest.x) < 10f)
        val gaps = spokes.filterIndexed { i, _ -> i % 2 == 0 }.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
        assertTrue("about 9 dp apart: $gaps", gaps.all { it in 4f..14f })
    }

    @Test fun aBeatSetsOffARingThatGrowsAndFades() {
        val rings = VisualiserParts.Rings()
        assertTrue("none at first", rings.rings.all { VisualiserParts.ringAlpha(it, 1f, 1f) == 0f })
        rings.beat(1f)
        val r = rings.rings[0]
        val first = VisualiserParts.ringAlpha(r, 1f, 1f)
        assertEquals(0.6f, first, 0.001f)
        assertEquals(0f, VisualiserParts.ringGrowth(r, 400f), 0f)
        rings.step(0.45f)
        rings.step(0.45f)
        assertTrue("grown, thinner, fainter", VisualiserParts.ringGrowth(r, 400f) > 0f && VisualiserParts.ringAlpha(r, 1f, 1f) < first)
        repeat(30) { rings.step(0.05f) }
        assertEquals("gone after 0.9 s", 0f, VisualiserParts.ringAlpha(r, 1f, 1f), 0f)
        assertEquals("grown to 14% of the width", 0.14f * 400f, VisualiserParts.ringGrowth(r, 400f), 0.01f)
        rings.beat(1f)
        rings.beat(1f)
        assertEquals("two beats, two rings", 2, rings.rings.count { it.age < VisualiserParts.LIFE })
        repeat(7) { rings.beat(0.5f) }
        assertEquals("six at most, the oldest made over", 6, rings.rings.size)
    }

    @Test fun aBeatThrowsTwelveSparksFromTheCoversEdgeOutward() {
        val sparks = VisualiserParts.Sparks(Random(3))
        sparks.beat(1f, halfW = 150f, halfH = 150f, colours = 3)
        val thrown = sparks.sparks.filter { it.alive }
        assertEquals(12, thrown.size)
        for (s in thrown) {
            assertTrue("on the box's edge", abs(abs(s.x) - 150f) < 0.01f || abs(abs(s.y) - 150f) < 0.01f)
            assertTrue("outward", s.x * s.vx + s.y * s.vy > 0f)
            assertTrue(s.colour in 0..2)
        }
        val before = thrown.map { hypot(it.vx, it.vy) }
        repeat(10) { sparks.step(0.05f) }
        assertTrue("slowing", thrown.zip(before).all { (s, v) -> hypot(s.vx, s.vy) < v })
        repeat(40) { sparks.step(0.05f) }
        assertTrue("all gone by 1.5 s", sparks.sparks.none { it.alive })
        repeat(9) { sparks.beat(0.5f, 150f, 150f, 1) }
        assertEquals("96 at most, reused", 96, sparks.sparks.count { it.alive })
    }

    @Test fun theParticlesRushWhenItIsLoudAndComeBackInside() {
        val quiet = VisualiserParts.Motes(Random(5))
        val loud = VisualiserParts.Motes(Random(5))
        quiet.step(0.001f, 400f, 900f, 0f)
        loud.step(0.001f, 400f, 900f, 1f)
        assertEquals(50, quiet.motes.size)
        val q0 = quiet.motes.map { it.x to it.y }
        val l0 = loud.motes.map { it.x to it.y }
        quiet.step(0.05f, 400f, 900f, 0f)
        loud.step(0.05f, 400f, 900f, 1f)
        val qMoved = quiet.motes.indices.sumOf { hypot(quiet.motes[it].x - q0[it].first, quiet.motes[it].y - q0[it].second).toDouble() }
        val lMoved = loud.motes.indices.sumOf { hypot(loud.motes[it].x - l0[it].first, loud.motes[it].y - l0[it].second).toDouble() }
        assertTrue("loud moves further: $lMoved vs $qMoved", lMoved > qMoved * 2)
        repeat(2000) { loud.step(0.05f, 400f, 900f, 1f) }
        assertTrue("always inside, or just leaving", loud.motes.all { it.x in -10f..410f && it.y in -10f..910f })
    }

    @Test fun theCoversColoursAreMadeVividAndLight() {
        val made = VisualiserParts.coverColours(listOf(0xFF402020.toInt(), 0xFF6080A0.toInt(), 0xFFF0F0E0.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()))
        assertEquals("four at most", 4, made.size)
        for (c in made) {
            val (_, s, l) = CoverColour.hsl(c)
            assertTrue("vivid: $s", s >= 0.59f)
            assertTrue("light: $l", l in 0.49f..0.76f)
        }
    }
}
