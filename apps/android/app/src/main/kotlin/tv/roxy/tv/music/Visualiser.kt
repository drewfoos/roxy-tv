package tv.roxy.tv.music

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * What the player's visualisers move by, after Namida's driver and pulse
 * (namida-visualizers.md §1; rebuilt from its numbers): the sound's [bands] eased (quick up,
 * slower down), its [level], a [beat] that jumps and dies away, beats counted ([beats]),
 * and a [presence] that comes in when the music plays and sinks when it stops. Fed each
 * frame from what the sound path measured (SoundLevel); pure numbers, so a test runs it.
 */
class Visualiser {
    val bands = FloatArray(SoundBands.COUNT)
    var level = 0f
        private set
    var beat = 0f
        private set
    var presence = 0f
        private set

    /** Beats counted so far: a visualiser that reacts to a beat looks for this to change. */
    var beats = 0
        private set

    /** How strong the last counted beat was (0-1). */
    var lastBeat = 0f
        private set

    private var time = 0f
    private var lastBeatAt = -10f
    private var before = 0f

    /**
     * One frame: [dt] seconds since the last (held to 0-0.05), whether the music [playing],
     * how loud it is now ([loudness], 0-1) and its bands now ([heard], null while none are
     * measured: a gentle shimmer stands in).
     */
    fun step(dt: Float, playing: Boolean, loudness: Float, heard: FloatArray?) {
        val d = dt.coerceIn(0f, MOST_STEP)
        time += d
        for (b in bands.indices) {
            val target = when {
                !playing -> 0f
                heard != null -> max(0f, (heard[b] - BAND_FLOOR) / (1f - BAND_FLOOR))
                else -> 0.10f + 0.06f * sin(1.3f * time + 0.8f * b)
            }
            val tau = if (target > bands[b]) BAND_RISE else BAND_FALL
            bands[b] = target + (bands[b] - target) * exp(-d / tau)
        }
        // A hit is how far this moment is above the level so far (Namida's way without an analysed beat).
        val loud = if (playing) loudness.coerceIn(0f, 1f) else 0f
        val hit = if (playing) ((loud - level) * 3f).coerceIn(0f, 1f) else 0f
        level += (loud - level) * (1f - exp(-d / LEVEL_TAU))
        beat = max(hit, beat * exp(-d / BEAT_TAU))
        if (beat - before > BEAT_RISE && beat > BEAT_LEAST && time - lastBeatAt >= BEAT_APART) {
            beats++
            lastBeat = beat
            lastBeatAt = time
        }
        before = beat
        presence += ((if (playing) 1f else 0f) - presence) * (1f - exp(-d / PRESENCE_TAU))
        if (!playing && presence < 0.004f) presence = 0f
    }

    /** Whether there is anything to draw (playing, or still sinking after it stopped). */
    val shown: Boolean get() = presence > 0f

    /** The bands read at [p] (0: the lowest, 1: the highest), straight between two bands. */
    fun levelAt(p: Float): Float {
        val x = p.coerceIn(0f, 1f) * (bands.size - 1)
        val i = x.toInt().coerceAtMost(bands.size - 2)
        val f = x - i
        return bands[i] + (bands[i + 1] - bands[i]) * f
    }

    /** The mean of bands [from] to [until] (not counting [until]). */
    fun averageOf(from: Int, until: Int): Float {
        var sum = 0f
        for (b in from until until) sum += bands[b]
        return sum / (until - from)
    }

    companion object {
        const val MOST_STEP = 0.05f
        const val BAND_FLOOR = 0.35f
        const val BAND_RISE = 0.03f
        const val BAND_FALL = 0.16f
        const val LEVEL_TAU = 0.12f
        const val BEAT_TAU = 0.2f
        const val BEAT_RISE = 0.12f
        const val BEAT_LEAST = 0.3f
        const val BEAT_APART = 0.14f
        const val PRESENCE_TAU = 0.3f
    }
}
