package tv.roxy.tv.music

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** The steps of the player's sound path after the levelling: one song running into the next, and the equalizer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoundPathTest {
    // ---- the player's own way out, standing in

    /** What the way out was handed, as samples in the order it took them, and what it was told. */
    private val heard = ArrayList<Float>()
    private val told = ArrayList<String>()
    private val times = ArrayList<Long>()
    private val buffers = ArrayList<ByteBuffer>()

    /** How many bytes the way out still takes (a full pipe takes none); and the kind of sound it was last made for. */
    private var room = Int.MAX_VALUE
    private var float = false
    private var half: ByteBuffer? = null

    private val out: AudioSink = java.lang.reflect.Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        when (method.name) {
            "configure" -> { float = (args!![0] as AudioSink.AudioSinkConfig).format.pcmEncoding == C.ENCODING_PCM_FLOAT; told += "configure"; null }
            "handleBuffer" -> {
                val b = args!![0] as ByteBuffer
                // A buffer is a new one unless the last one was not taken whole (the step may fill the same one again once it was).
                if (b !== half) { buffers += b; times += args[1] as Long }
                val size = if (float) 4 else 2
                val n = minOf(b.remaining(), room) / size * size
                val d = b.duplicate().order(ByteOrder.nativeOrder())
                repeat(n / size) { heard += if (float) d.float else d.short / 32768f }
                b.position(b.position() + n)
                if (room != Int.MAX_VALUE) room -= n
                half = if (b.hasRemaining()) b else null
                !b.hasRemaining()
            }
            "handleDiscontinuity", "playToEndOfStream", "flush", "reset" -> { told += method.name; null }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    } as AudioSink

    private fun config(encoding: Int, channels: Int = 1, rate: Int = 1000, mime: String = MimeTypes.AUDIO_RAW) =
        AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(mime).setPcmEncoding(encoding).setSampleRate(rate).setChannelCount(channels).build()).build()

    private fun floats(vararg v: Float) = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).also { b -> v.forEach { b.putFloat(it) }; b.flip() }
    private fun floats(n: Int, of: (Int) -> Float) = floats(*FloatArray(n, of))
    private fun shorts(n: Int, of: (Int) -> Float) = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder()).also { b -> repeat(n) { b.putShort((of(it) * 32768f).toInt().toShort()) }; b.flip() }

    /** Hands [b] in until all of it is taken, as the player does. */
    private fun AudioSink.all(b: ByteBuffer, pts: Long = 0) { var tries = 0; while (!handleBuffer(b, pts, 1)) check(++tries < 1000) { "the buffer is never taken" } }

    // ---- the shapes of sound

    @Test fun soundOfOneShapeIsMadeIntoAnother() {
        val mono = Pcm(C.ENCODING_PCM_FLOAT, 1, 1000)
        val stereo = Pcm(C.ENCODING_PCM_FLOAT, 2, 1000)
        assertEquals("one channel becomes every channel", listOf(0.5f, 0.5f, -0.25f, -0.25f), reshaped(floatArrayOf(0.5f, -0.25f), mono, stereo).toList())
        assertEquals("several become one as their mean", listOf(0.25f, 0f), reshaped(floatArrayOf(0.5f, 0f, 0.25f, -0.25f), stereo, mono).toList())
        val same = floatArrayOf(1f)
        assertSame("the same shape is the same sound", same, reshaped(same, mono, mono))
        // Twice the rate: twice the frames, a line drawn between neighbours.
        val twice = reshaped(floatArrayOf(0f, 1f, 0f), mono, Pcm(C.ENCODING_PCM_FLOAT, 1, 2000))
        assertEquals(listOf(0f, 0.5f, 1f, 0.5f, 0f, 0f), twice.toList())
        assertEquals("half the rate: half the frames", 2, reshaped(floatArrayOf(0f, 1f, 0f, 1f), mono, Pcm(C.ENCODING_PCM_FLOAT, 1, 500)).size)
        // Samples as bytes and back, in both kinds; 16 bits hold what 16 bits hold.
        val sixteen = Pcm(C.ENCODING_PCM_16BIT, 1, 1000)
        val bytes = ByteArray(6)
        writeSamples(floatArrayOf(0.5f, -1f, 4f), bytes, 0, sixteen)
        assertEquals(listOf(0.5f, -1f, 32767 / 32768f), samplesOf(bytes, 0, 6, sixteen).toList())
        assertEquals(listOf<Any>(8, 2_000_000L, 100), listOf<Any>(Pcm(C.ENCODING_PCM_FLOAT, 2, 48_000).frameBytes, Pcm(C.ENCODING_PCM_FLOAT, 2, 48_000).usOf(96_000), sixteen.framesOf(100)))
    }

    @Test fun theSongThatBeginsComesUpAsTheOneThatEndsGoesDownAndTogetherTheyAreAsLoudAllTheWay() {
        assertEquals(listOf(0f, 1f), listOf(fadeIn(0f), fadeOut(0f)).map { Math.round(it * 1000) / 1000f })
        assertEquals(listOf(1f, 0f), listOf(fadeIn(1f), fadeOut(1f)).map { Math.round(it * 1000) / 1000f })
        for (t in listOf(0.1f, 0.25f, 0.5f, 0.8f)) assertEquals("the two together carry the power of one", 1f, fadeIn(t) * fadeIn(t) + fadeOut(t) * fadeOut(t), 1e-5f)
        // The end of one song laid under the beginning of the next.
        val head = FloatArray(6) { 1f }
        val mixed = mixUnder(head, FloatArray(4) { -1f }, tailAt = 0, channels = 1)
        assertEquals(4, mixed)
        assertTrue("it begins as the old song, mostly", head[0] < -0.7f)
        assertTrue("and ends as the new one, mostly", head[3] > 0.7f)
        assertEquals("what comes after the old song's end is the new song alone", listOf(1f, 1f), head.drop(4))
        assertEquals("a tail that is used up mixes nothing", 0, mixUnder(FloatArray(2), FloatArray(4), tailAt = 4, channels = 1))
    }

    // ---- one song running into the next

    private fun join(ms: Int, encoding: Int = C.ENCODING_PCM_FLOAT, channels: Int = 1, rate: Int = 1000) = CrossfadeSink(out).apply { fadeMs = ms; configure(config(encoding, channels, rate)) }

    @Test fun withNoCrossfadeTheSoundGoesStraightOn() {
        val step = join(0)
        val b = floats(0.1f, 0.2f)
        assertTrue(step.handleBuffer(b, 7, 1))
        assertSame("the very buffer, not a copy", b, buffers.single())
        assertEquals(listOf(0.1f, 0.2f) to 0, heard.toList() to step.heldFrames)
    }

    @Test fun whatIsHeldIsHandedOnAsSoonAsTheWayOutHasRoom() {
        val step = join(200) // 200 frames at this rate
        step.all(floats(50) { 0.5f }, pts = 1_000_000)
        assertEquals("a song starts as fast as without it: nothing waits while the way out takes sound", 50 to 0, heard.size to step.heldFrames)
        // The way out is full: now sound is held back, up to the fade's length and no further.
        room = 0
        val more = floats(500) { 0.25f }
        assertFalse("not all of it can come in", step.handleBuffer(more, 1_050_000, 1))
        assertFalse(step.handleBuffer(more, 1_050_000, 1))
        assertEquals("the hold is full, a piece is on its way out, and the rest waits with the player", 500 - 200 - 100, more.remaining() / 4)
        assertEquals(200, step.heldFrames)
        assertTrue(step.hasPendingData())
        // The way out has room again: everything goes on, in order.
        room = Int.MAX_VALUE
        step.all(more, 1_050_000)
        assertEquals(550, heard.size + step.heldFrames)
        assertTrue("held sound is not waiting for sound that is not coming: asked, the step hands it on", step.hasPendingData() || step.heldFrames == 0)
        assertEquals(550 to 0, heard.size to step.heldFrames)
        // Each piece is said to be for the time of its first frame.
        assertEquals(1_000_000L, times.first())
        assertEquals("the second buffer's first piece begins where it was said to", 1_050_000L, times[1])
        assertEquals("and the piece after it a tenth of a second on", 1_150_000L, times[2])
    }

    @Test fun aSongThatEndsByItselfRunsIntoTheNext() {
        val step = join(200)
        room = 0
        val a = floats(300) { 1f }
        step.handleBuffer(a, 0, 1) // 100 on their way out, 200 held: the old song's end
        step.handleDiscontinuity() // the stream changes with no emptying: the next song begins
        room = Int.MAX_VALUE
        step.all(a)
        step.all(floats(400) { -1f }, pts = 9_000_000)
        step.playToEndOfStream()
        // The old song's last 200 frames lie under the new one's first 200: 300 + 400 - 200 frames in all.
        assertEquals(500, heard.size)
        assertEquals("the old song alone, before the join", List(100) { 1f }, heard.take(100))
        assertTrue("the join begins as the old song", heard[100] > 0.9f)
        assertTrue("passes through both", abs(heard[200]) < 0.1f)
        assertTrue("and ends as the new one", heard[299] < -0.9f)
        assertEquals("then the new song alone", List(200) { -1f }, heard.drop(300))
        assertTrue("falling all the way", heard.subList(100, 300).zipWithNext().all { (x, y) -> y <= x })
        assertEquals("the way out is told of the break in time, and of the end", listOf("handleDiscontinuity", "playToEndOfStream"), told.filter { it != "configure" })
        assertTrue("the join's first piece is said to be for the new song's time", 9_000_000L in times)
    }

    @Test fun twoSongsThatBelongTogetherAreNotFadedAndNeitherIsASongChosenByHand() {
        // On their album one follows the other: the service says not to.
        val step = join(200)
        step.fadeNext = false
        room = 0
        val a = floats(300) { 1f }
        step.handleBuffer(a, 0, 1)
        step.handleDiscontinuity()
        room = Int.MAX_VALUE
        step.all(a)
        step.all(floats(100) { -1f })
        step.playToEndOfStream()
        assertEquals("every frame of both, one after the other", List(300) { 1f } + List(100) { -1f }, heard.toList())
        // A seek, or another song chosen: what was held goes with everything else, and what follows is not a song's end.
        heard.clear()
        step.fadeNext = true
        room = 0
        val c = floats(300) { 1f }
        step.handleBuffer(c, 0, 1)
        step.flush()
        assertEquals(0, step.heldFrames)
        step.handleDiscontinuity() // (the player says this after a seek too, before any sound: it is no song's end)
        room = Int.MAX_VALUE
        step.all(floats(100) { -1f })
        step.playToEndOfStream()
        assertEquals("the new sound alone, from its first frame", List(100) { -1f }, heard.toList())
    }

    @Test fun aSongOfAnotherShapeIsRunIntoAllTheSame() {
        // The old song: 16-bit, one channel, 1000 frames a second. The new one: float, two channels, 2000.
        val step = join(200, encoding = C.ENCODING_PCM_16BIT)
        room = 0
        val a = shorts(300) { 0.5f }
        step.handleBuffer(a, 0, 1)
        step.handleDiscontinuity()
        room = Int.MAX_VALUE
        step.all(a)
        step.configure(config(C.ENCODING_PCM_FLOAT, channels = 2, rate = 2000))
        step.all(floats(1200) { -0.5f }) // 600 frames of two channels
        step.playToEndOfStream()
        // (Of the old song the way out took its first 100 frames: its last 200 are what lies under the new one.)
        val joined = heard.drop(100) // what the way out took after it was made for the new shape
        assertEquals("all of the new song's frames: the old one's end lies under its first 400 (200 ms at the new rate)", 1200, joined.size)
        assertTrue("it begins as the old song, on both channels", joined[0] > 0.45f && joined[1] > 0.45f)
        assertTrue("and is the new one alone after the fade", joined.drop(800).all { it == -0.5f })
        assertTrue(joined.subList(0, 800).zipWithNext().count { (x, y) -> y > x + 1e-4f } == 0)
    }

    @Test fun soundThatIsNotSamplesPassesAndWhatWasHeldIsLetGo() {
        val step = join(200)
        room = 0
        step.handleBuffer(floats(150) { 1f }, 0, 1)
        room = Int.MAX_VALUE
        step.configure(config(Format.NO_VALUE, mime = MimeTypes.AUDIO_AC3))
        assertEquals(0, step.heldFrames)
    }

    // ---- the equalizer

    private fun sine(hz: Double, rate: Int, frames: Int, amp: Float = 0.25f) = FloatArray(frames) { (amp * sin(2 * PI * hz * it / rate)).toFloat() }
    private fun rms(v: List<Float>) = sqrt(v.sumOf { (it * it).toDouble() } / v.size).toFloat()
    private fun eq(setting: EqSetting, encoding: Int = C.ENCODING_PCM_FLOAT, channels: Int = 1, rate: Int = 48_000) = EqSink(out).apply { this.setting = setting; configure(config(encoding, channels, rate)) }
    private val boost = EqSetting(on = true, preset = "custom", preamp = -6.0, auto = false, filters = listOf(EqFilter(EqType.Peak, 1000.0, 6.0, 1.0)))

    @Test fun switchedOffOrFlatTheEqualizerHandsTheVeryBufferOn() {
        for (setting in listOf(EQ_OFF, boost.copy(on = false), EqSetting(on = true))) {
            buffers.clear()
            val b = floats(0.1f, 0.2f)
            assertTrue(eq(setting).handleBuffer(b, 0, 1))
            assertSame(b, buffers.single())
        }
    }

    @Test fun theFiltersDoToTheSoundWhatTheCurveSays() {
        // +6 dB at 1 kHz with 6 dB of room: a tone there comes out as loud as it went in, one far from it 6 dB lower.
        for ((hz, want) in listOf(1000.0 to 1.0f, 60.0 to 0.5f)) {
            heard.clear()
            val tone = sine(hz, 48_000, 9600)
            eq(boost).all(floats(*tone))
            assertEquals("a tone of $hz Hz", want, rms(heard.drop(4800)) / rms(tone.drop(4800)), 0.02f)
        }
        // The same on 16-bit sound, which is how most songs come.
        heard.clear()
        val tone = sine(60.0, 48_000, 9600)
        eq(boost, encoding = C.ENCODING_PCM_16BIT).all(shorts(tone.size) { tone[it] })
        assertEquals(0.5f, rms(heard.drop(4800)) / rms(tone.drop(4800)), 0.02f)
    }

    @Test fun eachChannelHasItsOwnMemoryAndAChangeIsTakenAtTheNextSound() {
        val tone = sine(1000.0, 48_000, 4800)
        val step = eq(boost.copy(preamp = 0.0), channels = 2)
        step.all(floats(tone.size * 2) { if (it % 2 == 0) tone[it / 2] else 0f })
        assertTrue("silence on one channel stays silence beside a tone on the other", heard.filterIndexed { i, _ -> i % 2 == 1 }.all { it == 0f })
        assertTrue("and the tone is turned up", rms(heard.filterIndexed { i, _ -> i % 2 == 0 }.drop(2400)) > rms(tone.drop(2400)) * 1.8f)
        // Switched off: the next buffer is the very one handed in.
        step.setting = EQ_OFF
        val b = floats(0.1f, 0.2f)
        step.all(b)
        assertSame(b, buffers.last())
    }

    @Test fun aFilterTheRateCannotCarryIsNotMadeAndAFlushEmptiesTheMemory() {
        // 23 kHz at 44.1 kHz is past half the rate: only the preamp is left of this setting.
        val high = EqSetting(on = true, preset = "custom", preamp = -6.0, auto = false, filters = listOf(EqFilter(EqType.Peak, 23_000.0, 6.0, 1.0)))
        eq(high, rate = 44_100).all(floats(0.5f, -0.5f))
        assertEquals(listOf(0.5f * gainFactor(-6.0), -0.5f * gainFactor(-6.0)), heard.toList())
        // A flush: what the filters remembered of the sound before it is gone.
        heard.clear()
        val step = eq(boost.copy(preamp = 0.0))
        step.all(floats(*sine(1000.0, 48_000, 480, amp = 0.9f)))
        step.flush()
        heard.clear()
        step.all(floats(64) { 0f })
        assertTrue("silence after a flush is silence", heard.all { it == 0f })
    }

    // ---- the levelling, where a song runs into the next

    @Test fun theNextSongsSoundIsTurnedByItsOwnFigureFromTheSampleWhereItBegins() {
        val step = LevelSink(out).apply { configure(config(C.ENCODING_PCM_FLOAT)); factor = 0.5f; nextFactor = 0.25f }
        step.all(floats(1f, 1f))
        step.handleDiscontinuity() // the next song's sound begins to come, seconds before it is heard
        step.all(floats(1f, 1f))
        assertEquals(listOf(0.5f, 0.5f, 0.25f, 0.25f), heard.toList())
        // The service hears of the song: its figure is the song's own from here, and the one after it is told.
        step.arrived()
        step.factor = 0.25f
        step.nextFactor = 0.75f
        step.all(floats(1f))
        assertEquals(0.25f, heard.last())
        // After a seek the player says "discontinuity" before any sound: that is no next song.
        step.flush()
        step.handleDiscontinuity()
        step.all(floats(1f))
        assertEquals(0.25f, heard.last())
    }

    @Test fun twoSongsThatFollowEachOtherOnTheirAlbumBelongTogether() {
        fun at(album: String?, disc: Int, track: Int, id: String = "x$disc$track") = Level(id, album, 0.0, 0.0, disc, track)
        assertTrue(followsOnAlbum(at("al", 1, 3), at("al", 1, 4)))
        assertTrue("the first of the next disc follows the last of this one", followsOnAlbum(at("al", 1, 9), at("al", 2, 1)))
        assertTrue("a disc that is not said is the first", followsOnAlbum(at("al", 0, 3), at("al", 1, 4)))
        assertFalse("another album", followsOnAlbum(at("al", 1, 3), at("other", 1, 4)))
        assertFalse("not the next number", followsOnAlbum(at("al", 1, 3), at("al", 1, 5)))
        assertFalse("the other way round", followsOnAlbum(at("al", 1, 4), at("al", 1, 3)))
        assertFalse("songs of no album, or with no number", followsOnAlbum(at(null, 1, 3), at(null, 1, 4)) || followsOnAlbum(at("al", 1, 0), at("al", 1, 1)))
        assertFalse(followsOnAlbum(at("al", 1, 3), null))
        // A song carries its place on its album to the player.
        val item = androidx.media3.common.MediaItem.Builder().setMediaId("s").setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder().setExtras(levelExtras(tv.roxy.tv.api.MusicTrack(id = "s", title = "S", albumId = "al", disc = 2, track = 7))).build(),
        ).build()
        assertEquals(listOf<Any?>("al", 2, 7), levelOf(item).let { listOf(it.albumId, it.disc, it.track) })
    }
}
