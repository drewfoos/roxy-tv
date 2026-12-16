package tv.roxy.tv.music

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The sound split into [COUNT] bands, lowest first (what the player's visualisers move
 * by: namida-visualizers.md). Namida reads bands analysed from the song's file beforehand,
 * with an analyser not in its source; here they are measured as the sound goes by, in the
 * sound path (LevelSink), so no file is analysed and no permission is asked: the last
 * [SIZE] samples (one channel: the channels' mean) through a Hann window and a Fourier
 * transform, grouped into bands spaced evenly by pitch from [LOWEST] Hz to [HIGHEST] Hz
 * (or half the sample rate, whichever is lower), each band's loudness in dB put on 0-1
 * from [FLOOR_DB] to 0.
 */
class SoundBands(private val sampleRate: Int) {
    private val ring = FloatArray(SIZE)
    private var filled = 0
    private var at = 0
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val edges = edges(sampleRate)

    /** Takes a buffer of samples in ([channels] interleaved, 16-bit or [float]) into the window. */
    fun take(samples: ByteBuffer, float: Boolean, channels: Int) {
        val from = samples.duplicate().order(samples.order())
        val width = if (float) 4 else 2
        val frame = width * max(1, channels)
        while (from.remaining() >= frame) {
            var sum = 0f
            for (c in 0 until max(1, channels)) sum += if (float) from.float else from.short / 32768f
            ring[at] = sum / max(1, channels)
            at = (at + 1) % SIZE
            if (filled < SIZE) filled++
        }
    }

    /** The bands of the window as it stands, into [out] (COUNT values, 0-1); false (and [out] left) while the window is not full yet. */
    fun bands(out: FloatArray): Boolean {
        if (filled < SIZE) return false
        for (i in 0 until SIZE) {
            re[i] = ring[(at + i) % SIZE] * HANN[i]
            im[i] = 0f
        }
        fft(re, im)
        for (b in 0 until COUNT) {
            val lo = max(1, (edges[b] * SIZE / sampleRate).toInt())
            val hi = max(lo + 1, (edges[b + 1] * SIZE / sampleRate).toInt())
            var power = 0f
            for (k in lo until min(hi, SIZE / 2)) power += re[k] * re[k] + im[k] * im[k]
            // Amplitude of the band as a sine of full scale would give 1 (the window halves it, the transform's size scales it).
            val amplitude = sqrt(power) * 4f / SIZE
            val db = if (amplitude <= 0f) -1000.0 else 20 * log10(amplitude.toDouble())
            out[b] = ((db - FLOOR_DB) / -FLOOR_DB).toFloat().coerceIn(0f, 1f)
        }
        return true
    }

    fun clear() {
        filled = 0
        at = 0
    }

    companion object {
        const val COUNT = 16
        const val SIZE = 2048
        const val LOWEST = 40f
        const val HIGHEST = 16_000f
        const val FLOOR_DB = -60.0

        private val HANN = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1))).toFloat() }

        /** The bands' edges in Hz (COUNT + 1 of them), evenly spaced by pitch. */
        fun edges(sampleRate: Int): FloatArray {
            val top = min(HIGHEST, sampleRate / 2f)
            val span = ln(top / LOWEST)
            return FloatArray(COUNT + 1) { LOWEST * kotlin.math.exp(span * it / COUNT) }
        }

        /** An in-place radix-2 Fourier transform of ([re], [im]); their size a power of two. */
        fun fft(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val angle = -2 * PI / len
                val wr = cos(angle).toFloat()
                val wi = sin(angle).toFloat()
                var start = 0
                while (start < n) {
                    var cr = 1f
                    var ci = 0f
                    for (k in 0 until len / 2) {
                        val a = start + k
                        val b = a + len / 2
                        val tr = re[b] * cr - im[b] * ci
                        val ti = re[b] * ci + im[b] * cr
                        re[b] = re[a] - tr
                        im[b] = im[a] - ti
                        re[a] += tr
                        im[a] += ti
                        val ncr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = ncr
                    }
                    start += len
                }
                len = len shl 1
            }
        }
    }
}
