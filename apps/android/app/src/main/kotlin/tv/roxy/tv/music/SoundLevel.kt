package tv.roxy.tv.music

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * How loud what plays is right now, 0 (silence, or under -50 dBFS) to 1 (full scale): what
 * the player's moving background follows (Namida's player background moves with the
 * music: namida-effects.md). Taken in the sound path itself (LevelSink sees every sample),
 * so no permission to record is asked for, as Android's own Visualizer would ask.
 *
 * It costs nothing while nobody looks ([watch]): the samples are not read.
 */
object SoundLevel {
    private val watchers = AtomicInteger()

    @Volatile private var said = 0f
    @Volatile private var saidAtNs = Long.MIN_VALUE

    /**
     * The level of the sound heard now (not of what was just handed to the player: that is
     * heard a little later). 0 when nothing was said for [STALE_NS]: the sound path says a
     * level only while sound goes through it, so a pause, a stop or the queue's end would
     * otherwise leave the last loud level standing.
     */
    fun now(atNs: Long = System.nanoTime()): Float = if (saidAtNs == Long.MIN_VALUE || atNs - saidAtNs > STALE_NS) 0f else said

    /** Whether anybody looks: the sound path measures only then. */
    val watched: Boolean get() = watchers.get() > 0

    /** Starts looking; the answer ends it. */
    fun watch(): () -> Unit {
        watchers.incrementAndGet()
        var ended = false
        return {
            if (!ended) {
                ended = true
                if (watchers.decrementAndGet() == 0) said = 0f
            }
        }
    }

    private val bandWatchers = AtomicInteger()

    @Volatile private var saidBands: FloatArray? = null
    @Volatile private var bandsAtNs = Long.MIN_VALUE

    /** Whether anybody looks at the bands (a visualiser): the sound path splits the sound only then (SoundBands). */
    val bandsWatched: Boolean get() = bandWatchers.get() > 0

    /** Starts looking at the bands as well; the answer ends it. */
    fun watchBands(): () -> Unit {
        bandWatchers.incrementAndGet()
        var ended = false
        return {
            if (!ended) {
                ended = true
                if (bandWatchers.decrementAndGet() == 0) saidBands = null
            }
        }
    }

    /** The bands of the sound heard now into [out] (SoundBands.COUNT values); false, and [out] left, when none were said for [STALE_NS]. */
    fun bandsNow(out: FloatArray, atNs: Long = System.nanoTime()): Boolean {
        val bands = saidBands ?: return false
        if (bandsAtNs == Long.MIN_VALUE || atNs - bandsAtNs > STALE_NS) return false
        bands.copyInto(out)
        return true
    }

    internal fun sayBands(bands: FloatArray, atNs: Long = System.nanoTime()) {
        saidBands = bands.copyOf()
        bandsAtNs = atNs
    }

    internal fun say(level: Float, atNs: Long = System.nanoTime()) {
        said = level
        saidAtNs = atNs
    }

    /** Forgets what was said (tests: this is one for the whole process). */
    internal fun forget() {
        said = 0f
        saidAtNs = Long.MIN_VALUE
        saidBands = null
        bandsAtNs = Long.MIN_VALUE
    }

    /** How long a level said stands: the sound path says one every 25 ms or so while it plays. */
    const val STALE_NS = 300_000_000L

    /** The level a buffer of samples comes to: its loudness (RMS) in dBFS, -50 to 0 put on 0 to 1. */
    fun of(samples: ByteBuffer, float: Boolean): Float {
        val from = samples.duplicate().order(samples.order())
        var sum = 0.0
        var n = 0
        if (float) {
            while (from.remaining() >= 4) {
                val v = from.float.toDouble()
                sum += v * v
                n++
            }
        } else {
            while (from.remaining() >= 2) {
                val v = from.short / 32768.0
                sum += v * v
                n++
            }
        }
        if (n == 0) return 0f
        val rms = sqrt(sum / n)
        if (rms <= 0.0) return 0f
        val db = 20 * log10(rms)
        return ((db + FLOOR_DB) / FLOOR_DB).toFloat().coerceIn(0f, 1f)
    }

    /** The quietest level that counts as sound, in dB under full scale. */
    private const val FLOOR_DB = 50.0
}

/**
 * The levels of the buffers handed to the player, each with the time it is heard at, so
 * that the level said is the one of the sound coming out now: the sink takes a buffer some
 * hundreds of milliseconds before it is heard. A ring: what is long heard is written over.
 */
internal class LevelTimeline(size: Int = 128) {
    private val times = LongArray(size) { Long.MIN_VALUE }
    private val levels = FloatArray(size)
    private var next = 0

    fun add(atUs: Long, level: Float) {
        times[next] = atUs
        levels[next] = level
        next = (next + 1) % times.size
    }

    /** The level of the latest buffer whose time has come by [nowUs], or null when none has. */
    fun at(nowUs: Long): Float? {
        var best = Long.MIN_VALUE
        var level: Float? = null
        for (i in times.indices) {
            val t = times[i]
            if (t != Long.MIN_VALUE && t <= nowUs && t > best) {
                best = t
                level = levels[i]
            }
        }
        return level
    }

    fun clear() {
        times.fill(Long.MIN_VALUE)
        next = 0
    }
}

/** The bands of the buffers handed to the player, each with the time it is heard at (as [LevelTimeline] does for the level). */
internal class BandTimeline(size: Int = 64) {
    private val times = LongArray(size) { Long.MIN_VALUE }
    private val bands = Array(size) { FloatArray(SoundBands.COUNT) }
    private var next = 0

    fun add(atUs: Long, of: FloatArray) {
        times[next] = atUs
        of.copyInto(bands[next])
        next = (next + 1) % times.size
    }

    /** The bands of the latest buffer whose time has come by [nowUs], or null when none has. */
    fun at(nowUs: Long): FloatArray? {
        var best = Long.MIN_VALUE
        var found: FloatArray? = null
        for (i in times.indices) {
            val t = times[i]
            if (t != Long.MIN_VALUE && t <= nowUs && t > best) {
                best = t
                found = bands[i]
            }
        }
        return found
    }

    fun clear() {
        times.fill(Long.MIN_VALUE)
        next = 0
    }
}
