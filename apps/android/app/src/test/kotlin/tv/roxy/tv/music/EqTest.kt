package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** The equalizer's setting and what its filters do: the web's eq.test.ts, case for case, and what the phone adds (a setting changed by hand). */
class EqTest {
    private val k702 = "Preamp: -6.1 dB\nFilter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70\nFilter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23\nFilter 3: ON PK Fc 9459 Hz Gain 3.2 dB Q 3.19"
    private fun peak(hz: Double, gain: Double, q: Double) = EqFilter(EqType.Peak, hz, gain, q)
    private fun at(f: EqFilter, hz: Double, rate: Double = 48_000.0) = filtersDb(listOf(f), hz, rate)

    // ---- an equalizer setting as text

    @Test fun aSettingIsReadAsAutoEqAndEqualizerApoWriteIt() {
        assertEquals(
            EqText(-6.1, listOf(EqFilter(EqType.LowShelf, 105.0, 7.1, 0.7), peak(119.0, -2.7, 0.23), peak(9459.0, 3.2, 3.19))),
            parseEq(k702),
        )
    }

    @Test fun whatIsSwitchedOffUnknownOrMakesNoFilterIsLeftOut() {
        val read = parseEq(
            listOf(
                "some words first",
                "Filter 1: OFF PK Fc 100 Hz Gain 3 dB Q 1",
                "Filter 2: ON NO Fc 100 Hz Q 1", // a notch: not a kind known here
                "Filter 3: ON PK Fc 0 Hz Gain 3 dB Q 1",
                "Filter 4: ON PK Fc 100 Hz Gain 90 dB Q 1",
                "Filter 5: ON PK Fc 100 Hz Gain 3 dB", // a peak needs its Q
                "Filter 6: ON PK Fc 100 Hz Gain 0 dB Q 1", // does nothing
                "Filter 7: ON HSC Fc 8000 Hz Gain -2 dB", // a shelf without one is the plain shelf
                "filter: on pk fc 1000,5 hz gain 2,5 db q 1,41", // no number, small letters, commas
            ).joinToString("\r\n"),
        )
        assertEquals(EqText(null, listOf(EqFilter(EqType.HighShelf, 8000.0, -2.0, sqrt(0.5)), peak(1000.5, 2.5, 1.41))), read)
        assertNull(parseEq("Preamp: -3 dB\nnothing else"))
        assertNull(parseEq(""))
    }

    @Test fun noMoreFiltersAreTakenThanASettingMayHave() {
        val many = (0 until 60).joinToString("\n") { "Filter ${it + 1}: ON PK Fc ${100 + it} Hz Gain 1 dB Q 1" }
        assertEquals(EQ_MAX_FILTERS, parseEq(many)!!.filters.size)
    }

    @Test fun aSettingIsWrittenBackTheWayItIsRead() {
        val read = parseEq(k702)!!
        assertEquals(read, parseEq(formatEq(read.preamp!!, read.filters)))
        assertEquals(k702, formatEq(read.preamp!!, read.filters))
    }

    // ---- what the filters do

    @Test fun aPeakAddsItsGainAtItsFrequencyAndNothingFarFromIt() {
        val p = peak(1000.0, 6.0, 2.0)
        for (rate in listOf(44_100.0, 48_000.0, 96_000.0)) assertEquals(6.0, at(p, 1000.0, rate), 1e-9)
        assertEquals(-4.5, at(p.copy(gain = -4.5), 1000.0), 1e-9)
        assertTrue(abs(at(p, 50.0)) < 0.05)
        assertTrue(abs(at(p, 15_000.0)) < 0.05)
        // A higher Q is a narrower peak.
        assertTrue(at(p.copy(q = 5.0), 1300.0) < at(p.copy(q = 1.0), 1300.0))
    }

    @Test fun aLowShelfAddsItsGainBelowHalfOfItAtItsFrequencyNothingAbove() {
        val shelf = EqFilter(EqType.LowShelf, 105.0, 7.1, 0.7)
        assertEquals(7.1, at(shelf, 2.0), 0.005)
        assertEquals(3.55, at(shelf, 105.0), 1e-9)
        assertTrue(abs(at(shelf, 8000.0)) < 0.01)
    }

    @Test fun aHighShelfAddsItsGainAboveHalfOfItAtItsFrequencyNothingBelow() {
        val shelf = EqFilter(EqType.HighShelf, 10_000.0, -1.7, 0.7)
        assertEquals(-1.7, at(shelf, 23_900.0), 0.005)
        assertEquals(-0.85, at(shelf, 10_000.0), 1e-9)
        assertTrue(abs(at(shelf, 100.0)) < 0.01)
    }

    @Test fun aFilterAtOrPastHalfTheSampleRateIsNotMade() {
        val high = peak(23_000.0, 6.0, 1.0)
        assertNotNull(biquad(high, 48_000.0))
        assertNull(biquad(high, 44_100.0))
        assertNull(biquad(high.copy(hz = 22_050.0), 44_100.0))
        assertEquals(0.0, filtersDb(listOf(high), 1000.0, 44_100.0), 0.0)
    }

    @Test fun filtersAddUp() {
        val a = peak(500.0, 3.0, 1.0)
        val b = EqFilter(EqType.LowShelf, 200.0, -2.0, 0.7)
        assertEquals(at(a, 400.0) + at(b, 400.0), filtersDb(listOf(a, b), 400.0, 48_000.0), 1e-9)
    }

    @Test fun theCurveIsLookedAtFrom20HzTo20KHzEvenlyByPitch() {
        assertEquals(listOf(20L, 200L, 2000L, 20_000L), curveFrequencies(4).map { Math.round(it) })
    }

    // ---- room for what the filters add

    @Test fun theRoomIsAsMuchDownAsTheFiltersGoUpAtTheirHighest() {
        assertEquals(-6.0, safePreamp(listOf(peak(1000.0, 6.0, 2.0))), 0.0)
        assertEquals("only taking away needs none", 0.0, safePreamp(listOf(peak(1000.0, -6.0, 2.0))), 0.0)
        assertEquals("and it is a plain zero, not a minus one", "0.0", safePreamp(emptyList()).toString())
        assertEquals(5.0, peakDb(listOf(EqFilter(EqType.LowShelf, 100.0, 5.0, 0.7)), 48_000.0), 0.05)
    }

    // The proof that these are the filters AutoEq means: AutoEq gives each headphone the preamp that makes room for
    // its own filters' highest point, and the highest point worked out here is that number, for every one of them.
    @Test fun theRoomComesOutAsAutoEqsOwnPreampForEachOfItsHeadphones() {
        val phones = EQ_PRESETS.filter { it.headphone }
        assertTrue(phones.size >= 6)
        for (p in phones) {
            assertEquals(p.name, 10, p.filters.size)
            for (rate in listOf(44_100.0, 48_000.0, 96_000.0)) assertTrue("${p.name} at $rate", abs(peakDb(p.filters, rate) + p.preamp) < 0.06)
        }
    }

    // ---- the presets

    @Test fun theHeadphonesAreAutoEqsResultsWordForWordEachReadWhole() {
        for ((id, name, text) in EQ_PRESET_TEXT) {
            val read = parseEq(text)!!
            assertNotNull(read.preamp)
            assertEquals(text.split("\n").count { it.startsWith("Filter") }, read.filters.size)
            val p = eqPreset(id)!!
            assertEquals(listOf(id, name, read.preamp, read.filters), listOf(p.id, p.name, p.preamp, p.filters))
        }
        assertEquals(EqFilter(EqType.LowShelf, 105.0, 7.1, 0.7), eqPreset("akg-k702")!!.filters[0])
        assertEquals(-6.1, eqPreset("akg-k702")!!.preamp, 0.0)
        assertEquals(EQ_PRESETS.size, EQ_PRESETS.map { it.id }.toSet().size)
        assertNull(eqPreset("nope"))
    }

    @Test fun aPlainShapeHasTheRoomItsFiltersNeedAndAPresetPickedIsOn() {
        val bass = eqPreset("bass-boost")!!
        assertEquals(false, bass.headphone)
        assertEquals(safePreamp(bass.filters), bass.preamp, 0.0)
        assertTrue("it is turned down by what it adds", bass.preamp <= -4.9)
        for (p in EQ_PRESETS) assertTrue(p.name, p.filters.all(::validFilter) && p.preamp <= 0.0 && peakDb(p.filters, 48_000.0) + p.preamp < 0.11)
        val set = eqOf(eqPreset("akg-k702")!!)
        assertEquals(listOf<Any?>(true, "akg-k702", -6.1, "AKG K702", false), listOf(set.on, set.preset, set.preamp, set.name, set.auto))
    }

    // ---- a setting kept on the device

    @Test fun aSettingIsReadBackAndAnythingElseIsOff() {
        val kept = EqSetting(on = true, preset = "custom", preamp = -3.0, filters = listOf(peak(1000.0, 3.0, 1.0)), name = "Mine", auto = false)
        assertEquals(kept, eqFromText(eqToText(kept)))
        // The shape the web keeps (it has no "auto": the preamp it kept is held to what the filters leave room for, here worked out).
        val web = eqFromText("""{"on":true,"preset":"custom","name":"Mine","preamp":-3,"filters":[{"type":"peak","hz":1000,"gain":3,"q":1}]}""")
        assertEquals(listOf<Any?>(true, "custom", "Mine", listOf(peak(1000.0, 3.0, 1.0))), listOf(web.on, web.preset, web.name, web.filters))
        assertSame(EQ_OFF, eqFromText(null))
        assertSame(EQ_OFF, eqFromText(""))
        assertSame(EQ_OFF, eqFromText("on"))
        assertEquals(EqSetting(on = true), eqFromText("""{"on":true,"filters":[]}"""))
        assertSame(EQ_OFF, eqFromText("""{"on":true,"filters":"x"}"""))
    }

    @Test fun filtersThatAreNoneAreDroppedAndRoomIsMadeWhereNoPreampWasKept() {
        val read = readEq(EqSetting(on = false, preset = "", preamp = Double.NaN, auto = false, filters = listOf(peak(1000.0, 4.0, 1.0), peak(1e9, 4.0, 1.0), peak(1000.0, 99.0, 1.0), peak(1000.0, 4.0, 0.0))))
        assertEquals(EqSetting(on = false, preset = "custom", preamp = -4.0, filters = listOf(peak(1000.0, 4.0, 1.0)), auto = false), read)
        assertEquals(-30.0, readEq(EqSetting(on = true, preamp = -99.0, auto = false, filters = listOf(peak(1000.0, 4.0, 1.0)))).preamp, 0.0)
        assertEquals("a name is held short", 80, readEq(EqSetting(on = true, name = "n".repeat(200), filters = listOf(peak(1000.0, 4.0, 1.0)))).name!!.length)
    }

    // ---- a preamp somebody gave

    @Test fun aPreampGivenIsNeverMoreThanLeavesRoomForTheFilters() {
        val loud = listOf(peak(1000.0, 30.0, 0.05))
        val mild = listOf(peak(1000.0, 4.0, 1.0))
        // "Preamp: 30 dB" with a +30 dB filter was sixty decibels over whatever the volume was set to.
        assertEquals(safePreamp(loud), boundedPreamp(30.0, loud), 0.0)
        assertTrue(boundedPreamp(30.0, loud) + peakDb(loud, 48_000.0) <= 0.05)
        assertEquals(-4.0, boundedPreamp(0.0, mild), 0.0)
        assertEquals("no filters: nothing to make room for, and nothing added", 0.0, boundedPreamp(6.0, emptyList()), 0.0)
        // It may be lower than that (a quieter setting is the listener's to choose), down to -30.
        assertEquals(-10.0, boundedPreamp(-10.0, mild), 0.0)
        assertEquals(-30.0, boundedPreamp(-99.0, mild), 0.0)
        // And it is bounded when a kept setting is read back, too.
        assertEquals(safePreamp(loud), readEq(EqSetting(on = true, preset = "custom", preamp = 30.0, auto = false, filters = loud)).preamp, 0.0)
        assertEquals(-7.0, readEq(EqSetting(on = true, preset = "custom", preamp = -7.0, auto = false, filters = mild)).preamp, 0.0)
    }

    // ---- what the phone adds: a setting changed by hand

    @Test fun aSettingChangedByHandIsTheListenersOwnAndItsRoomFollowsItsFilters() {
        val picked = eqOf(eqPreset("bass-boost")!!)
        val more = withFilters(picked.copy(auto = true), picked.filters + peak(3000.0, 8.0, 1.0))
        assertEquals(listOf<Any?>("custom", null, true), listOf(more.preset, more.name, more.on))
        assertEquals("the worked-out preamp makes room for the new filter", safePreamp(more.filters), more.preamp, 0.0)
        assertTrue(more.preamp <= -8.0)
        // One set by hand stays where it was put, unless the filters no longer leave it that much room.
        val byHand = withFilters(EqSetting(on = true, preset = "custom", preamp = -12.0, auto = false, filters = listOf(peak(1000.0, 3.0, 1.0))), listOf(peak(1000.0, 6.0, 1.0)))
        assertEquals(-12.0, byHand.preamp, 0.0)
        assertEquals(-6.0, withFilters(byHand.copy(preamp = -2.0), listOf(peak(1000.0, 6.0, 1.0))).preamp, 0.0)
        // With its last filter gone it is flat, and is still switched on or off as it was.
        assertEquals(EqSetting(on = true), withFilters(picked, emptyList()))
        assertEquals(EQ_MAX_FILTERS, withFilters(EQ_OFF, List(40) { peak(100.0 + it, 1.0, 1.0) }).filters.size)
    }

    @Test fun aFrequencyAndAGainInAFewSigns() {
        assertEquals(listOf("31.5 Hz", "62 Hz", "105 Hz", "1 kHz", "1.25 kHz", "9.46 kHz", "10 kHz", "16.5 kHz"), listOf(31.5, 62.0, 105.0, 1000.0, 1250.0, 9459.0, 10_000.0, 16_500.0).map(::hzWords))
        assertEquals(listOf("+3.0 dB", "-2.5 dB", "0.0 dB", "0.0 dB", "+0.1 dB"), listOf(3.0, -2.5, 0.0, -0.04, 0.06).map(::dbWords))
    }
}
