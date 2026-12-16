package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/** The themes: the calendar, the presets and the field that moves them (Themes.kt, Field.kt). */
class ThemesTest {
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = LocalDateTime.of(y, m, d, h, 0)

    // ---- the calendar

    @Test fun theIslamicCalendarIsCountedAsTheReferenceCountsIt() {
        assertEquals(2451545, Hijri.julianDay(2000, 1, 1))
        // The tabular column of namida-themes.md §7.
        assertEquals(Hijri(1446, 9, 1), Hijri.of(LocalDate.of(2025, 3, 1)))
        assertEquals(Hijri(1446, 10, 1), Hijri.of(LocalDate.of(2025, 3, 31)))
        assertEquals(Hijri(1446, 12, 1), Hijri.of(LocalDate.of(2025, 5, 29)))
        assertEquals(Hijri(1447, 9, 1), Hijri.of(LocalDate.of(2026, 2, 18)))
        assertEquals(Hijri(1447, 10, 1), Hijri.of(LocalDate.of(2026, 3, 20)))
        assertEquals(Hijri(1449, 9, 1), Hijri.of(LocalDate.of(2028, 1, 28)))
        assertEquals(Hijri(1452, 9, 1), Hijri.of(LocalDate.of(2030, 12, 26)))
        assertEquals("the day before is the month before", 8, Hijri.of(LocalDate.of(2025, 2, 28)).month)
    }

    @Test fun theCalendarGivesTheSeasonsThemesFirstRuleFirst() {
        assertEquals("today", "christmas", Themes.season(at(2026, 12, 16)))
        assertEquals("fireworks", Themes.season(at(2026, 12, 31)))
        assertEquals("fireworks", Themes.season(at(2027, 1, 1)))
        assertEquals("christmas", Themes.season(at(2027, 1, 5)))
        assertEquals(Themes.NONE, Themes.season(at(2027, 1, 6)))
        assertEquals("halloween", Themes.season(at(2026, 10, 25)))
        assertEquals("halloween", Themes.season(at(2026, 11, 1)))
        assertEquals("sakura", Themes.season(at(2026, 3, 30)))
        assertEquals("galaxy", Themes.season(at(2026, 7, 7)))
        assertEquals(Themes.NONE, Themes.season(at(2026, 6, 1)))
        assertEquals("Eid al-Fitr", "fireworks", Themes.season(at(2026, 3, 20)))
        assertEquals("Ramadan, a day of slack before", "ramadan", Themes.season(at(2026, 2, 17)))
        assertEquals("ramadan", Themes.season(at(2026, 3, 1)))
        // 2030: Ramadan begins on Dec 26; with its slack Christmas Day is Ramadan, but Christmas Eve's night stays Christmas.
        assertEquals("christmas", Themes.season(at(2030, 12, 24, 17)))
        assertEquals("christmas", Themes.season(at(2030, 12, 24, 20)))
        assertEquals("christmas", Themes.season(at(2030, 12, 25, 5)))
        assertEquals("ramadan", Themes.season(at(2030, 12, 25, 7)))
    }

    @Test fun eachOccasionIsNamedOnceAndAnnouncedOnce() {
        assertEquals("newyear_2027", Themes.occasion(at(2026, 12, 31)))
        assertEquals("newyear_2027", Themes.occasion(at(2027, 1, 1)))
        assertEquals("christmas_2026", Themes.occasion(at(2026, 12, 16)))
        assertEquals("christmas_2026", Themes.occasion(at(2027, 1, 3)))
        assertEquals("eid_1447_10", Themes.occasion(at(2026, 3, 20)))
        assertEquals("ramadan_1447", Themes.occasion(at(2026, 2, 17)))
        assertEquals("halloween_2026", Themes.occasion(at(2026, 10, 30)))
        assertNull(Themes.occasion(at(2026, 6, 1)))
        assertEquals("christmas_2026", Themes.toAnnounce(Themes.AUTO, Themes.NONE, at(2026, 12, 16), emptySet()))
        assertNull("said already", Themes.toAnnounce(Themes.AUTO, Themes.NONE, at(2026, 12, 20), setOf("christmas_2026")))
        assertNull("no layer follows the calendar", Themes.toAnnounce("rain", Themes.NONE, at(2026, 12, 16), emptySet()))
        assertEquals("the layer over the app follows it", "christmas_2026", Themes.toAnnounce(Themes.NONE, Themes.AUTO, at(2026, 12, 16), emptySet()))
    }

    @Test fun theCalendarIsReadAgainWhenItsAnswerMayChange() {
        assertEquals(at(2026, 12, 24, 18), Themes.nextLook(at(2026, 12, 24, 10)))
        assertEquals(at(2026, 12, 25, 6), Themes.nextLook(at(2026, 12, 25, 2)))
        assertEquals(LocalDate.of(2026, 12, 17).atStartOfDay(), Themes.nextLook(at(2026, 12, 16, 15)))
        assertEquals("an auto layer shows the season, another its own", "christmas" to "rain", Themes.shown(Themes.AUTO, at(2026, 12, 16)) to Themes.shown("rain", at(2026, 12, 16)))
    }

    // ---- the presets

    @Test fun everyThemeHasBothLayersWithTheReferencesCounts() {
        val counts = mapOf(
            "particles" to (30 to 20), "fireflies" to (26 to 16), "starfield" to (81 to 42), "galaxy" to (428 to 189), "aurora" to (26 to 26), "deepOcean" to (77 to 27),
            "rain" to (70 to 44), "sakura" to (26 to 16), "fireworks" to (150 to 90), "christmas" to (64 to 37), "halloween" to (22 to 14), "ramadan" to (32 to 22),
        )
        assertEquals(counts.keys, Themes.ALL.map { it.first }.toSet())
        for ((theme, n) in counts) {
            assertEquals("$theme behind", n.first, Themes.preset(theme, over = false)!!.emitters.sumOf { it.count })
            assertEquals("$theme over", n.second, Themes.preset(theme, over = true)!!.emitters.sumOf { it.count })
        }
        assertNull(Themes.preset(Themes.NONE, false))
        assertEquals(Themes.Scenery.AURORA, Themes.preset("aurora", false)!!.scenery)
        assertEquals(Themes.Scenery.DEEP_WATER, Themes.preset("deepOcean", false)!!.scenery)
        assertEquals("over the app, no deep water", Themes.Scenery.NONE, Themes.preset("deepOcean", true)!!.scenery)
    }

    // ---- the field

    private fun emitter(motion: Motion, count: Int = 20, speed: ClosedFloatingPointRange<Float> = 40f..60f, rate: ClosedFloatingPointRange<Float> = 0.2f..0.2f, region: Region = Region.ALL, pause: Float = 0f, audio: Float = 0f, relocate: Boolean = false, burst: Int = 1, sway: Float = 0f) =
        Emitter(motion, listOf(Sprite.DOT), count, 10f..10f, speed, 0.5f..0.5f, rate, sway = sway, pause = pause, audio = audio, relocate = relocate, burstSize = burst, region = region)

    private fun run(field: Field, seconds: Float, level: Float = 0f, beat: Float = 0f) {
        var t = 0f
        while (t < seconds) {
            field.step(0.05f, 400f, 800f, level, beat)
            t += 0.05f
        }
    }

    @Test fun aFieldRunsAtFourTenthsOfRealTime() {
        val f = Field(listOf(emitter(Motion.WANDER)), Random(1))
        f.step(0.05f, 400f, 800f, 0f, 0f)
        assertEquals(0.02f, f.time, 1e-6f)
        f.step(1f, 400f, 800f, 0f, 0f)
        assertEquals("a long frame counts 0.05 s at most", 0.04f, f.time, 1e-6f)
    }

    @Test fun fallingFallsAndComesBackAtTheTop() {
        val f = Field(listOf(emitter(Motion.FALL, count = 1, speed = 100f..100f)), Random(2))
        val y0 = f.drawn(0f, 0f) { _, _ -> null }.single().y
        f.step(0.05f, 400f, 800f, 0f, 0f)
        val y1 = f.drawn(0f, 0f) { _, _ -> null }.single().y
        assertEquals("100 dp/s of field time, 0.02 s of it", 2f, y1 - y0, 0.01f)
        run(f, 600f)
        val ys = f.drawn(0f, 0f) { _, _ -> null }.single().y
        assertTrue("still on the screen or just above it: $ys", ys in -10f..810f)
        val rise = Field(listOf(emitter(Motion.RISE, count = 1, speed = 100f..100f)), Random(2))
        val r0 = rise.drawn(0f, 0f) { _, _ -> null }.single().y
        rise.step(0.05f, 400f, 800f, 0f, 0f)
        assertTrue(rise.drawn(0f, 0f) { _, _ -> null }.single().y < r0)
    }

    @Test fun theMusicPushesWhatItMoves() {
        val quiet = Field(listOf(emitter(Motion.FALL, count = 1, speed = 100f..100f, audio = 1f)), Random(3))
        val loud = Field(listOf(emitter(Motion.FALL, count = 1, speed = 100f..100f, audio = 1f)), Random(3))
        val q0 = quiet.drawn(0f, 0f) { _, _ -> null }.single().y
        val l0 = loud.drawn(0f, 0f) { _, _ -> null }.single().y
        quiet.step(0.05f, 400f, 800f, 0f, 0f)
        loud.step(0.05f, 400f, 800f, 1f, 0f)
        assertEquals("twice as fast at the loudest", 2f * (quiet.drawn(0f, 0f) { _, _ -> null }.single().y - q0), loud.drawn(1f, 0f) { _, _ -> null }.single().y - l0, 0.01f)
    }

    @Test fun wanderersStayOnTheScreenAndFadeInWhenPutBack() {
        val f = Field(listOf(emitter(Motion.WANDER, speed = 200f..300f)), Random(4))
        run(f, 300f)
        for (d in f.drawn(0f, 0f) { _, _ -> null }) assertTrue("(${d.x}, ${d.y})", d.x in 0f..400f && d.y in 0f..800f)
    }

    @Test fun aTwinklerBreathesAndOneThatMovesOnDoesSoBetweenItsCycles() {
        // (Still in place between cycles: one that floats, as a ghost does, moves without moving on.)
        val f = Field(listOf(emitter(Motion.TWINKLE, count = 1, speed = 0f..0f, rate = 1f..1f, relocate = true)), Random(5))
        val alphas = ArrayList<Float>()
        val places = HashSet<Pair<Int, Int>>()
        repeat(400) {
            f.step(0.05f, 400f, 800f, 0f, 0f)
            f.drawn(0f, 0f) { _, _ -> null }.firstOrNull()?.let { alphas += it.alpha; places += it.x.toInt() to it.y.toInt() }
        }
        assertTrue("it fades to nothing and back", alphas.min() < 0.05f && alphas.max() > 0.45f)
        assertTrue("and moves on: ${places.size} places", places.size >= 5)
    }

    @Test fun lanternsHangFromTheTopAndSwingALittle() {
        val e = Emitter(Motion.HANG, listOf(Sprite.LANTERN, Sprite.FANOUS), 4, 100f..100f, alpha = 0.8f..0.8f, rate = 0.15f..0.15f, sway = 0.10f, region = Region(0.05f, 0f, 0.72f, 0.2f))
        val f = Field(listOf(e), Random(6))
        repeat(100) {
            f.step(0.05f, 400f, 800f, 0f, 0f)
            val lines = f.lines()
            val drawn = f.drawn(0f, 0f) { _, _ -> null }
            assertEquals(4, lines.size)
            for ((line, d) in lines.zip(drawn)) {
                assertEquals("hung from the top", 0f, line.y1, 0f)
                assertEquals("its string ends where it hangs", line.x2, d.x, 0.01f)
                assertTrue("swinging 0.1 rad at most: ${d.angle}", abs(d.angle) <= 0.1001f)
                assertTrue("a string no longer than 20% of the height", d.y <= 0.2f * 800f + 0.01f)
            }
            assertEquals("the two kinds in turn", listOf(Sprite.LANTERN, Sprite.FANOUS, Sprite.LANTERN, Sprite.FANOUS), drawn.map { it.sprite })
        }
    }

    @Test fun bulbsHangOnTheWire() {
        val e = Emitter(Motion.STRING, listOf(Sprite.BULB), 14, 15f..15f, alpha = 0.55f..1f, rate = 0.25f..0.6f, audio = 1f)
        val f = Field(listOf(e), Random(7))
        f.step(0.05f, 400f, 800f, 0f, 0f)
        assertTrue(f.hasWire)
        val bulbs = f.drawn(0f, 0f) { _, _ -> null }
        assertEquals(14, bulbs.size)
        for (b in bulbs) {
            assertEquals(f.wireAt(b.x) + 0.3f * 15f, b.y, 0.01f)
            assertTrue(b.alpha in 0.549f..1.001f)
        }
        assertEquals("on a beat every bulb is lit", 14, f.drawn(0f, 1f) { _, _ -> null }.count { it.alpha > 0.999f })
        assertEquals("the wire 12 dp from the top at a swag's end", 12f, f.wireAt(0f), 0.01f)
    }

    @Test fun fireworksGoOffInShellsThatSpreadAndFall() {
        val e = Emitter(Motion.BURST, listOf(Sprite.GLOW), 60, 10f..10f, 100f..100f, 1f..1f, audio = 1f, pause = 3.5f, burstSize = 30, region = Region(0.12f, 0.08f, 0.88f, 0.55f))
        // So long a pause that none goes off by time: only a beat sets one off.
        val f = Field(listOf(e.copy(pause = 10_000f)), Random(8))
        assertTrue("nothing at first", f.drawn(0f, 0f) { _, _ -> null }.isEmpty())
        repeat(40) { f.step(0.05f, 400f, 800f, 0.5f, 0f) }
        assertTrue("no beat, nothing", f.drawn(0f, 0f) { _, _ -> null }.isEmpty())
        // A strong beat sets one off within a quarter of a second of field time.
        repeat(40) { f.step(0.05f, 400f, 800f, 0.5f, 1f) }
        val shells = f.drawn(0f, 0f) { _, _ -> 0xFFFFFFFF.toInt() }
        assertTrue("a shell's worth out: ${shells.size}", shells.size >= 30)
        // A shell's sparks lie round one point.
        val first = shells.take(30)
        val cx = first.map { it.x }.average().toFloat()
        val cy = first.map { it.y }.average().toFloat()
        assertTrue(first.all { hypot(it.x - cx, it.y - cy) < 200f })
        // Timed: with no beat they still go off, a little after the pause.
        val timed = Field(listOf(e), Random(9))
        var seen = false
        repeat(1000) { timed.step(0.05f, 400f, 800f, 0f, 0f); if (timed.drawn(0f, 0f) { _, _ -> null }.isNotEmpty()) seen = true }
        assertTrue(seen)
    }

    @Test fun theGalaxyTurnsAsOneTiltedDisc() {
        val e = Emitter(Motion.ORBIT, listOf(Sprite.DOT), 200, 2f..2f, alpha = 1f..1f, rate = 0.008f..0.008f, region = Region(0.02f, 0.36f, 0.98f, 0.36f))
        val f = Field(listOf(e), Random(10))
        f.step(0.05f, 400f, 800f, 0f, 0f)
        val stars = f.drawn(0f, 0f) { _, _ -> null }
        val reach = 0.96f * 0.5f * 400f * 1.2f
        var outside = 0f
        for (s in stars) {
            // Turned back by the tilt (25.8 degrees), the disc is flattened to 0.42 of its width.
            val dx = s.x - 200f
            val dy = s.y - 288f
            val x = 0.9004f * dx - 0.4350f * dy
            val y = 0.4350f * dx + 0.9004f * dy
            assertTrue("inside the flattened disc: ($x, $y)", hypot(x, y / 0.42f) <= reach)
            outside = maxOf(outside, abs(x))
        }
        assertTrue("and wider than its flattening would allow upright: $outside", outside > 0.42f * reach)
    }

    @Test fun aParticlesColourIsItsEmittersOrTheAppsShaded() {
        val own = Emitter(Motion.WANDER, listOf(Sprite.DOT), 1, 1f..1f, alpha = 1f..1f, colours = listOf(0x112233, 0x445566))
        assertEquals(0xFF445566.toInt(), Field.colourOf(own, 3, 0xFF808080.toInt()))
        val plain = Emitter(Motion.WANDER, listOf(Sprite.DOT), 1, 1f..1f, alpha = 1f..1f)
        assertEquals(0xFF808080.toInt(), Field.colourOf(plain, 3, 0xFF808080.toInt()))
        val shaded = plain.copy(shades = 0.35f)
        val dark = Field.colourOf(shaded, 0, 0xFF808080.toInt())
        val light = Field.colourOf(shaded, 255, 0xFF808080.toInt())
        assertTrue("index 0 darker, 255 lighter", (dark and 0xFF) < 0x80 && (light and 0xFF) > 0x80)
    }

    @Test fun drawnFromFirstEmitterBackToLastFront() {
        val f = Field(listOf(emitter(Motion.WANDER, count = 3).copy(sprites = listOf(Sprite.GLOW)), emitter(Motion.WANDER, count = 2).copy(sprites = listOf(Sprite.FLAKE))), Random(11))
        f.step(0.05f, 400f, 800f, 0f, 0f)
        val drawn = f.drawn(0f, 0f) { _, _ -> null }.map { it.sprite }
        assertNotNull(drawn)
        assertEquals(drawn.sortedBy { if (it == Sprite.GLOW) 0 else 1 }, drawn)
    }
}
