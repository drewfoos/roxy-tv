package tv.roxy.tv.music

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Two steps of the player's sound path, after the levelling (Levelling.kt) and before the
 * player's own way out: one song running into the next (a crossfade), and the equalizer.
 * Both are layers over the audio sink, as the levelling is: the player's own audio
 * processors are passed by for float sound, which is how a song of 24 bits comes.
 *
 * In the order the sound goes through them: levelling, crossfade, equalizer. The
 * equalizer is last so that a change to it is heard at once: the crossfade holds some
 * seconds of sound back, and what stood before it would be heard that much later.
 */

/** How the samples of a stream come: 16-bit or float, how many channels, how many frames a second. */
data class Pcm(val encoding: Int, val channels: Int, val rate: Int) {
    val sampleBytes: Int get() = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
    val frameBytes: Int get() = sampleBytes * channels
    fun usOf(frames: Long): Long = frames * 1_000_000L / rate
    fun framesOf(ms: Int): Int = (rate.toLong() * ms / 1000).toInt()
}

/** The samples a stream of [format] brings, or null for sound these steps do not turn (it is not samples, or samples of a kind not read here). */
@OptIn(UnstableApi::class)
fun pcmOf(format: Format): Pcm? =
    if (format.sampleMimeType == MimeTypes.AUDIO_RAW && (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT) && format.channelCount in 1..8 && format.sampleRate > 0)
        Pcm(format.pcmEncoding, format.channelCount, format.sampleRate)
    else null

/** [len] bytes of [bytes] from [from], as samples between -1 and 1. */
fun samplesOf(bytes: ByteArray, from: Int, len: Int, pcm: Pcm): FloatArray {
    val b = ByteBuffer.wrap(bytes, from, len).order(ByteOrder.nativeOrder())
    return if (pcm.encoding == C.ENCODING_PCM_FLOAT) FloatArray(len / 4) { b.float } else FloatArray(len / 2) { b.short / 32768f }
}

/** [samples] written into [bytes] from [at], in the kind of [pcm]; 16-bit samples are held inside what 16 bits hold. */
fun writeSamples(samples: FloatArray, bytes: ByteArray, at: Int, pcm: Pcm) {
    val b = ByteBuffer.wrap(bytes, at, samples.size * pcm.sampleBytes).order(ByteOrder.nativeOrder())
    if (pcm.encoding == C.ENCODING_PCM_FLOAT) for (s in samples) b.putFloat(s)
    else for (s in samples) b.putShort((s * 32768f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
}

/**
 * Sound of one shape made into another: as many channels and as many frames a second as
 * [to] has. One channel becomes every channel; several become one as their mean; anything
 * else keeps the channels both have. Another rate is reached by drawing a line between
 * neighbouring samples: it is for a song's last seconds, fading under the next song, where
 * nothing finer would be heard.
 */
fun reshaped(samples: FloatArray, from: Pcm, to: Pcm): FloatArray {
    val frames = samples.size / from.channels
    val wide = if (from.channels == to.channels) samples else FloatArray(frames * to.channels).also { out ->
        for (f in 0 until frames) for (c in 0 until to.channels) {
            out[f * to.channels + c] = when {
                from.channels == 1 -> samples[f]
                to.channels == 1 -> { var sum = 0f; for (k in 0 until from.channels) sum += samples[f * from.channels + k]; sum / from.channels }
                c < from.channels -> samples[f * from.channels + c]
                else -> 0f
            }
        }
    }
    if (from.rate == to.rate || frames == 0) return wide
    val outFrames = (frames.toLong() * to.rate / from.rate).toInt()
    val out = FloatArray(outFrames * to.channels)
    val step = from.rate.toDouble() / to.rate
    for (f in 0 until outFrames) {
        val at = f * step
        val a = at.toInt().coerceAtMost(frames - 1)
        val b = (a + 1).coerceAtMost(frames - 1)
        val part = (at - a).toFloat()
        for (c in 0 until to.channels) out[f * to.channels + c] = wide[a * to.channels + c] * (1 - part) + wide[b * to.channels + c] * part
    }
    return out
}

/**
 * How loud the song that begins is ([t]: how far through the fade, 0 to 1), and how loud
 * the one that ends: a quarter of a circle each, so the two together are as loud all the
 * way through as either is alone (with a straight line the middle of a fade sags).
 */
fun fadeIn(t: Float): Float = sin(t.coerceIn(0f, 1f) * PI / 2).toFloat()
fun fadeOut(t: Float): Float = cos(t.coerceIn(0f, 1f) * PI / 2).toFloat()

/**
 * The end of the last song ([tail], from its frame [tailAt] on) laid under the beginning
 * of this one ([head], changed in place): the one fades in as the other fades out, over
 * the tail's whole length. Returns how many frames were mixed (fewer than [head] holds
 * when the tail ran out).
 */
fun mixUnder(head: FloatArray, tail: FloatArray, tailAt: Int, channels: Int): Int {
    val tailFrames = tail.size / channels
    val frames = min(head.size / channels, tailFrames - tailAt)
    for (f in 0 until frames) {
        val t = (tailAt + f + 0.5f) / tailFrames
        val up = fadeIn(t)
        val down = fadeOut(t)
        for (c in 0 until channels) head[f * channels + c] = head[f * channels + c] * up + tail[(tailAt + f) * channels + c] * down
    }
    return frames.coerceAtLeast(0)
}

/** The longest a crossfade may be: what is held back of every song is kept in memory. */
const val CROSSFADE_MAX_MS = 12_000

/**
 * One song running into the next. The step holds back the newest sound, up to the fade's
 * length ([fadeMs]); when a song ends and another begins with no break between them, what
 * is held is the ended song's last seconds, and they are laid under the first seconds of
 * the new one, fading out as it fades in. So the new song begins that much before the old
 * one is over, as a crossfade does, with one player and no second one to keep in step.
 *
 * What it holds back it hands on as soon as the player's way out has room for it: nothing
 * is heard later for it (a song starts as fast as without it, a seek too), and when no
 * more sound comes (the network stalls) what is held is still played to its end.
 *
 * It mixes only where the service says the two songs are to run into each other
 * ([fadeNext]: not between two songs that follow each other on their album, which belong
 * together as they are), and only when a song ends by itself: a seek, or a song chosen by
 * hand, empties what is held with everything else.
 */
@OptIn(UnstableApi::class)
class CrossfadeSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    /** How long one song runs into the next, in ms; 0: not at all (and nothing is held). */
    @Volatile var fadeMs: Int = 0

    /** Whether the song that plays is to run into the one after it. */
    @Volatile var fadeNext: Boolean = true

    private var pcm: Pcm? = null

    /** What is held back: [len] bytes of [ring] from [start], the oldest first; [ringPts]: when its first frame is to be heard. */
    private var ring = ByteArray(0)
    private var start = 0
    private var len = 0
    private var ringPts = 0L

    /** A piece of what was held, on its way out: the way out asks for the same buffer until it has taken all of it. */
    private var pending: ByteBuffer? = null
    private var pendingPts = 0L
    private var out: ByteBuffer? = null

    /** The last song's end, to lay under this one's beginning: as it came ([tailRaw] in [tailPcm]) until this song's shape is known, then as samples of that shape. */
    private var tailRaw: ByteArray? = null
    private var tailPcm: Pcm? = null
    private var tail: FloatArray? = null
    private var tailAt = 0

    /** The buffer being taken in, and how many of its frames were taken already (it comes again until all of it is). */
    private var taking: ByteBuffer? = null
    private var takenFrames = 0

    /** Whether sound was handed in since the last emptying: a stream that changes then is a song running into the next. */
    private var handed = false

    private fun holdBytes(p: Pcm?): Int = if (p == null) 0 else p.framesOf(fadeMs.coerceIn(0, CROSSFADE_MAX_MS)) * p.frameBytes

    /** How many frames are held back just now (for a test, and for the log). */
    val heldFrames: Int get() = pcm?.let { len / it.frameBytes } ?: 0

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val next = pcmOf(audioSinkConfig.format)
        val was = pcm
        if (next != was && len > 0 && was != null) {
            // Sound of another shape begins. What is held is of the old shape, and the way out is about to be made for
            // the new one: it is made into the new shape here (or let go, where the new sound is not samples).
            if (next == null) { start = 0; len = 0 } else {
                val turned = reshaped(samplesOf(ring, start, len, was), was, next)
                ring = ByteArray(turned.size * next.sampleBytes)
                writeSamples(turned, ring, 0, next)
                start = 0
                len = ring.size
            }
        }
        pcm = next
        super.configure(audioSinkConfig)
    }

    override fun handleDiscontinuity() {
        // The stream changed with no emptying in between and with sound handed in before it: a song ended by itself
        // and the next begins. What is held is the ended song's last seconds.
        val p = pcm
        if (handed && len > 0 && p != null && fadeMs > 0 && fadeNext) {
            tailRaw = ring.copyOfRange(start, start + len)
            tailPcm = p
            tail = null
            tailAt = 0
            start = 0
            len = 0
        }
        super.handleDiscontinuity()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val p = pcm
        val clear = drain()
        val into = if (buffer === taking) takenFrames else 0
        if (p == null || (holdBytes(p) == 0 && len == 0 && tailRaw == null && tail == null)) {
            // Nothing is held and nothing is to be: the buffer goes straight on (once what was on its way out is gone).
            if (!clear) return false
            val took = super.handleBuffer(buffer, if (p == null) presentationTimeUs else presentationTimeUs + p.usOf(into.toLong()), encodedAccessUnitCount)
            handed = true
            if (took) taking = null
            return took
        }
        if (buffer !== taking) { taking = buffer; takenFrames = 0 }
        while (true) {
            // How much may come in: what the hold has room for (a piece that is on its way out is not in the hold any
            // more). With the hold switched off meanwhile, nothing comes in until what was held is gone, except a
            // piece at a time to lay the last song's end under.
            val hold = holdBytes(p)
            val room = when {
                hold > 0 -> hold - len
                len == 0 && pending == null -> maxOf(p.framesOf(100), 1) * p.frameBytes
                else -> 0
            }
            val frames = min(buffer.remaining(), room.coerceAtLeast(0)) / p.frameBytes
            if (frames == 0) break
            if (len == 0) ringPts = presentationTimeUs + p.usOf(takenFrames.toLong())
            take(buffer, frames * p.frameBytes, p)
            takenFrames += frames
            handed = true
            drain()
        }
        if (buffer.remaining() < p.frameBytes) {
            // (A buffer that does not end on a whole frame: what is left over is let go.)
            buffer.position(buffer.limit())
            taking = null
            return true
        }
        return false
    }

    /** [n] bytes of [buffer] into what is held, the last song's end laid under them where there is one. */
    private fun take(buffer: ByteBuffer, n: Int, p: Pcm) {
        if (start + len + n > ring.size) {
            val grown = ByteArray(maxOf(len + n, holdBytes(p) + n))
            System.arraycopy(ring, start, grown, 0, len)
            ring = grown
            start = 0
        }
        val at = start + len
        buffer.get(ring, at, n)
        len += n
        val raw = tailRaw
        if (raw != null) {
            // This song's shape is known now: the last one's end is made into it.
            tail = tailPcm?.let { reshaped(samplesOf(raw, 0, raw.size, it), it, p) }
            tailRaw = null
        }
        val under = tail ?: return
        val head = samplesOf(ring, at, n, p)
        val mixed = mixUnder(head, under, tailAt, p.channels)
        if (mixed > 0) writeSamples(head, ring, at, p)
        tailAt += mixed
        if (tailAt * p.channels >= under.size) tail = null
    }

    /** Hands on what is held, the oldest first, as far as the way out takes it. True when nothing is left half taken. */
    private fun drain(): Boolean {
        while (true) {
            val b = pending
            if (b != null) {
                if (!super.handleBuffer(b, pendingPts, 1) && b.hasRemaining()) return false
                pending = null
            }
            val p = pcm
            if (len == 0 || p == null) return true
            // A piece at a time, a tenth of a second: what is half taken by the way out cannot be mixed any more.
            val n = min(len, maxOf(p.framesOf(100), 1) * p.frameBytes)
            val piece = (out?.takeIf { it.capacity() >= n } ?: ByteBuffer.allocateDirect(maxOf(n, 16 * 1024)).also { out = it }).apply { clear(); order(ByteOrder.nativeOrder()) }
            piece.put(ring, start, n)
            piece.flip()
            pending = piece
            pendingPts = ringPts
            ringPts += p.usOf((n / p.frameBytes).toLong())
            start += n
            len -= n
            if (len == 0) start = 0
        }
    }

    // What is held is played too: asked whether sound is still to come, the step hands on what it can first, so
    // that what it holds does not wait for sound that is not coming (a stall, the queue's end).
    override fun hasPendingData(): Boolean {
        val clear = drain()
        return !clear || len > 0 || super.hasPendingData()
    }

    override fun playToEndOfStream() {
        if (drain() && len == 0) super.playToEndOfStream()
    }

    override fun isEnded(): Boolean = pending == null && len == 0 && super.isEnded()

    override fun flush() {
        empty()
        super.flush()
    }

    override fun reset() {
        empty()
        ring = ByteArray(0)
        out = null
        super.reset()
    }

    private fun empty() {
        start = 0
        len = 0
        pending = null
        tailRaw = null
        tail = null
        tailAt = 0
        taking = null
        takenFrames = 0
        handed = false
    }
}

/**
 * The equalizer: the setting's filters, one after the other, on every channel of the
 * sound, and its preamp (Eq.kt). The filters are made for the rate of the sound that
 * plays, so a song of another rate has the same curve. A change of [setting] is taken up
 * at the next buffer, with the filters' memory kept: a band dragged about is heard as it
 * moves.
 */
@OptIn(UnstableApi::class)
class EqSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    @Volatile var setting: EqSetting = EQ_OFF

    private var pcm: Pcm? = null

    /** The filters as made for [made] at [pcm]'s rate: five numbers each (b0, b1, b2, a1, a2, all over a0), and two numbers of memory a filter and channel. */
    private var made: EqSetting? = null
    private var madeRate = 0
    private var numbers = DoubleArray(0)
    private var memory = DoubleArray(0)
    private var preamp = 1f

    private var turned: ByteBuffer? = null
    private var of: ByteBuffer? = null
    private var room: ByteBuffer? = null

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val next = pcmOf(audioSinkConfig.format)
        if (next != pcm) { made = null; memory = DoubleArray(0) }
        pcm = next
        Timber.i("music: the equalizer %s", if (next == null) "is passed by" else "has the sound (" + next.rate + " Hz, " + next.channels + " channels)")
        turned = null
        of = null
        super.configure(audioSinkConfig)
    }

    /** Whether there is anything to do to the sound of [p] just now; the filters are made, or made anew, on the way. */
    private fun ready(p: Pcm): Boolean {
        val s = setting
        if (!s.on || s.filters.isEmpty()) return false
        if (s !== made || madeRate != p.rate) {
            val stages = s.filters.mapNotNull { biquad(it, p.rate.toDouble()) }
            numbers = DoubleArray(stages.size * 5)
            stages.forEachIndexed { i, q ->
                numbers[i * 5] = q.b0 / q.a0; numbers[i * 5 + 1] = q.b1 / q.a0; numbers[i * 5 + 2] = q.b2 / q.a0
                numbers[i * 5 + 3] = q.a1 / q.a0; numbers[i * 5 + 4] = q.a2 / q.a0
            }
            // The filters' memory is kept while there are as many of them as before (a band being dragged); else it starts empty.
            if (memory.size != stages.size * p.channels * 2) memory = DoubleArray(stages.size * p.channels * 2)
            preamp = gainFactor(s.preamp)
            made = s
            madeRate = p.rate
        }
        return true
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val p = pcm
        if (of !== buffer) {
            of = buffer
            turned = if (p == null || !buffer.hasRemaining() || !ready(p)) null else turn(buffer, p)
        }
        val copy = turned ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { if (it) of = null }
        val taken = super.handleBuffer(copy, presentationTimeUs, encodedAccessUnitCount)
        if (taken) {
            buffer.position(buffer.limit())
            turned = null
            of = null
        }
        return taken
    }

    private fun turn(buffer: ByteBuffer, p: Pcm): ByteBuffer {
        val from = buffer.duplicate().order(buffer.order())
        val out = (room?.takeIf { it.capacity() >= from.remaining() } ?: ByteBuffer.allocateDirect(from.remaining()).also { room = it }).apply { clear(); order(buffer.order()) }
        val float = p.encoding == C.ENCODING_PCM_FLOAT
        val stages = numbers.size / 5
        val frames = from.remaining() / p.frameBytes
        for (f in 0 until frames) for (c in 0 until p.channels) {
            var x = (if (float) from.float else from.short / 32768f).toDouble() * preamp
            for (i in 0 until stages) {
                val n = i * 5
                val m = (i * p.channels + c) * 2
                val y = numbers[n] * x + memory[m]
                memory[m] = numbers[n + 1] * x - numbers[n + 3] * y + memory[m + 1]
                memory[m + 1] = numbers[n + 2] * x - numbers[n + 4] * y
                x = y
            }
            if (float) out.putFloat(x.toFloat()) else out.putShort((x * 32768.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        // A memory that has faded to nothing is set to nothing: numbers that small are slow to reckon with.
        for (i in memory.indices) if (memory[i] > -1e-20 && memory[i] < 1e-20) memory[i] = 0.0
        while (from.hasRemaining()) out.put(from.get())
        out.flip()
        return out
    }

    override fun flush() {
        turned = null
        of = null
        memory.fill(0.0)
        super.flush()
    }

    override fun reset() {
        turned = null
        of = null
        room = null
        made = null
        memory = DoubleArray(0)
        super.reset()
    }
}
