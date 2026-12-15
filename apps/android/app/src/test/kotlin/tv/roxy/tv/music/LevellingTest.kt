package tv.roxy.tv.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import kotlinx.coroutines.cancel
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Songs brought to one loudness: the web player's rule (apps/web/src/music/stream.test.ts,
 * "levelling"), case for case, and the step of the phone's sound path that does the turning.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LevellingTest {
    private fun song(
        id: String = "t", loudness: Double? = null, peak: Double? = null, albumLoudness: Double? = null, albumPeak: Double? = null,
        gainTrack: Double? = null, gainAlbum: Double? = null, albumId: String? = null,
    ) = MusicTrack(id = id, loudness = loudness, peak = peak, albumLoudness = albumLoudness, albumPeak = albumPeak, gainTrack = gainTrack, gainAlbum = gainAlbum, albumId = albumId)

    @Test fun bringsASongToTheCommonLoudness() {
        assertEquals("a loud master comes down 6 dB", TARGET_LUFS + 8, levelGain(song(loudness = -8.0), false), 0.0)
        assertEquals("a quiet one goes up", 6.0, levelGain(song(loudness = -20.0, peak = -9.0), false), 0.0)
        assertEquals("not measured, not tagged: left alone", 0.0, levelGain(song(), false), 0.0)
    }

    @Test fun neverTurnsASongUpIntoClippingNorByMoreThanALimitEitherWay() {
        assertEquals("its peaks leave 2 dB", 2.0, levelGain(song(loudness = -20.0, peak = -2.0), false), 0.0)
        assertEquals("already over: brought under", -0.5, levelGain(song(loudness = -20.0, peak = 0.5), false), 0.0)
        assertEquals(9.0, levelGain(song(loudness = -40.0, peak = -30.0), false), 0.0)
        assertEquals(-18.0, levelGain(song(loudness = 10.0), false), 0.0)
        assertEquals("silence", 0.0, levelGain(song(loudness = -70.0), false), 0.0)
    }

    @Test fun usesTheAlbumsLoudnessAmongTheAlbumsSongs() {
        val quiet = song(loudness = -22.0, albumLoudness = -10.0)
        assertEquals("as the album: the quiet song stays quiet", -4.0, levelGain(quiet, true), 0.0)
        assertEquals("by itself: brought up", 8.0, levelGain(quiet, false), 0.0)
        assertEquals("album not measured yet: the song's own", -5.0, levelGain(song(loudness = -9.0), true), 0.0)
    }

    @Test fun turnsEverySongOfAnAlbumByTheSameAmount() {
        // A quiet album (-20 LUFS): 6 dB up would bring it to the common loudness. Its
        // loudest song peaks at -3 dBTP, so the album can go up 3 dB, all of it.
        val loudSong = song(loudness = -17.0, peak = -3.0, albumLoudness = -20.0, albumPeak = -3.0)
        val softSong = song(loudness = -27.0, peak = -14.0, albumLoudness = -20.0, albumPeak = -3.0)
        assertEquals(3.0, levelGain(loudSong, true), 0.0)
        assertEquals("by its own peak it would go up 6, and the balance would be gone", 3.0, levelGain(softSong, true), 0.0)
        // Each by itself is another matter: its own loudness, its own peak.
        assertEquals(9.0, levelGain(softSong, false), 0.0)
        assertEquals(3.0, levelGain(loudSong, false), 0.0)
        assertEquals("an album whose peak is not known yet: the song's own is the best there is", 6.0, levelGain(song(loudness = -27.0, peak = -14.0, albumLoudness = -20.0), true), 0.0)
        assertEquals("an album that is to come down is not held by any peak", -6.0, levelGain(song(loudness = -6.0, peak = 0.2, albumLoudness = -8.0, albumPeak = 0.8), true), 0.0)
    }

    @Test fun fallsBackOnTheReplayGainTag() {
        assertEquals("-18 - (-7) = -11 LUFS", -3.0, levelGain(song(gainTrack = -7.0), false), 0.0)
        assertEquals(-1.0, levelGain(song(gainTrack = -7.0, gainAlbum = -5.0), true), 0.0)
        assertEquals("the measurement wins", 0.0, levelGain(song(gainTrack = -7.0, loudness = -14.0), false), 0.0)
    }

    @Test fun aSongIsAmongItsAlbumWhenAnotherSongOfThatAlbumIsBesideItInTheQueue() {
        val a1 = song("a1", albumId = "A")
        val a2 = song("a2", albumId = "A")
        val b1 = song("b1", albumId = "B")
        val loose = song("x")
        assertTrue(inAlbumRun(listOf(a1, a2, b1), 0))
        assertTrue("the one before counts as the one after does", inAlbumRun(listOf(b1, a1, a2), 2))
        assertFalse("alone among other albums' songs", inAlbumRun(listOf(a1, b1, a2), 0))
        assertFalse("a song with no album is among none", inAlbumRun(listOf(loose, loose.copy(id = "y")), 0))
        assertFalse("the same song twice is not two songs of an album", inAlbumRun(listOf(a1, a1), 0))
        assertFalse(inAlbumRun(listOf(a1), 0))
        assertFalse(inAlbumRun(emptyList(), 0))
    }

    @Test fun aGainInDecibelsIsAFactorOnTheSamples() {
        assertEquals(1f, gainFactor(0.0), 0f)
        assertEquals("6 dB down is about half", 0.501f, gainFactor(-6.0), 0.001f)
        assertEquals(2.818f, gainFactor(9.0), 0.001f)
        assertEquals(0.126f, gainFactor(-18.0), 0.001f)
    }

    @Test fun aSampleIsTurnedAndStaysWithinSixteenBits() {
        assertEquals(500.toShort(), scaled(1000, 0.5f))
        assertEquals((-500).toShort(), scaled(-1000, 0.5f))
        assertEquals("a wrong figure does not wrap a loud sample into its opposite", Short.MAX_VALUE, scaled(30000, 2f))
        assertEquals(Short.MIN_VALUE, scaled(-30000, 2f))
    }

    // ---- the step in the player's sound path

    private fun run(processor: GainProcessor, format: AudioFormat, fill: (ByteBuffer) -> Unit): ByteBuffer {
        processor.configure(format)
        processor.flush()
        val input = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())
        fill(input)
        input.flip()
        processor.queueInput(input)
        assertEquals("all of what came in was taken", 0, input.remaining())
        return processor.output
    }

    @Test fun sixteenBitSoundIsTurnedByTheFactor() {
        val p = GainProcessor().apply { factor = 0.5f }
        val out = run(p, AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)) { it.putShort(1000).putShort(-2000).putShort(0).putShort(32767) }
        assertTrue(p.isActive)
        assertEquals(listOf<Short>(500, -1000, 0, 16384), List(4) { out.short })
        assertEquals(0, out.remaining())
    }

    @Test fun atOneNothingIsChangedBitForBit() {
        val p = GainProcessor()
        val samples = listOf<Short>(1, -1, 12345, -32768, 32767)
        val out = run(p, AudioFormat(96_000, 2, C.ENCODING_PCM_16BIT)) { b -> samples.forEach { b.putShort(it) } }
        assertEquals(samples, List(5) { out.short })
    }

    @Test fun floatSoundIsTurnedTooAndAnythingElsePassesItBy() {
        val p = GainProcessor().apply { factor = 2f }
        val out = run(p, AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)) { it.putFloat(0.25f).putFloat(-0.5f) }
        assertEquals(listOf(0.5f, -1f), List(2) { out.float })
        // Sound it does not know how to turn is not its to touch: the player leaves the step out.
        p.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
        assertFalse(p.isActive)
    }

    // ---- the setting and its switch

    @Test fun levellingIsOnUntilItIsTurnedOffAndTheSwitchSaysHowItStands() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        try {
            val prefs = tv.roxy.tv.data.Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext(), scope)
            assertTrue("on by itself, as on the web", prefs.musicLevelling.value)
            kotlinx.coroutines.runBlocking { prefs.setMusicLevelling(false) }
            assertFalse(prefs.musicLevelling.value)
            kotlinx.coroutines.runBlocking { prefs.setMusicLevelling(true) } // as it was: the store is the whole test run's
        } finally {
            scope.cancel()
        }
        val set = ArrayList<Boolean>()
        val on = tv.roxy.tv.ui.phone.music.levellingEntry(on = true) { set += it }
        val off = tv.roxy.tv.ui.phone.music.levellingEntry(on = false) { set += it }
        assertEquals(listOf("Volume levelling" to "On", "Volume levelling" to "Off"), listOf(on.label to on.detail, off.label to off.detail))
        on.onSelect()
        off.onSelect()
        assertEquals("a press turns it the other way", listOf(false, true), set)
    }

    // ---- what the player's service goes by

    @Test fun aSongCarriesWhatItIsTurnedByAloneAndAmongItsAlbumAndTheAlbumItIsOf() {
        val t = MusicTrack(id = "t1", albumId = "al-1", loudness = -22.0, albumLoudness = -10.0)
        val item = songItem(t, "http://roxy", null)
        val level = levelOf(item)
        assertEquals(listOf<Any?>("t1", "al-1", 8.0, -4.0), listOf(level.id, level.albumId, level.alone, level.amongAlbum))
        assertEquals("a song with no album and no measurement", listOf<Any?>("t2", null, 0.0, 0.0), levelOf(songItem(MusicTrack(id = "t2"), "http://roxy", null)).let { listOf(it.id, it.albumId, it.alone, it.amongAlbum) })
    }

    @Test fun thePlayerTurnsASongByItsAlbumsFigureOnlyBesideAnotherSongOfThatAlbum() {
        val quiet = Level("a1", "A", alone = 8.0, amongAlbum = -4.0)
        val sibling = Level("a2", "A", alone = 1.0, amongAlbum = -4.0)
        val other = Level("b1", "B", alone = -6.0, amongAlbum = -6.0)
        assertEquals("the album plays through: the quiet song stays quiet", -4.0, gainFor(quiet, before = null, after = sibling, on = true), 0.0)
        assertEquals(-4.0, gainFor(quiet, before = sibling, after = other, on = true), 0.0)
        assertEquals("among other albums' songs it is brought up by itself", 8.0, gainFor(quiet, before = other, after = other, on = true), 0.0)
        assertEquals("the same song again is not a sibling", 8.0, gainFor(quiet, before = quiet, after = null, on = true), 0.0)
        assertEquals("levelling turned off: nothing is turned", 0.0, gainFor(quiet, before = sibling, after = sibling, on = false), 0.0)
        assertEquals(1.0, gainFor(sibling.copy(albumId = null), before = quiet, after = quiet, on = true), 0.0)
        // Two songs of no album side by side are not an album.
        assertEquals(2.0, gainFor(Level("x", null, alone = 2.0, amongAlbum = 7.0), before = Level("y", null, alone = 0.0, amongAlbum = 0.0), after = null, on = true), 0.0)
    }
}
