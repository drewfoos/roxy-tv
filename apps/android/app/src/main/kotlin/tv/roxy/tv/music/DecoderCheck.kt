package tv.roxy.tv.music

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/*
 * A bench tool for the sound path, run by hand; nothing in the app calls it by itself.
 *
 * The question it answers: the library has songs of 24 bits, and the player hands them on
 * as 16 unless it asks the decoder for floats. A phone has more than one FLAC decoder (the
 * maker's and Android's own), and a decoder asked for floats may get them wrong. So the
 * start of one song is decoded by each decoder, as 16-bit samples and as floats, and each
 * result is compared sample for sample with the plainest one (Android's own, 16-bit).
 *
 *   adb shell setprop debug.roxy.flaccheck <song id>     then play any song (the player's service starts)
 *   adb logcat -s Roxy | grep flaccheck
 *   adb shell setprop debug.roxy.flaccheck '""'           to turn it off again
 */

/** What decoding gave: the samples as fractions of full scale, and how they came. */
class Decoded(val decoder: String, val asked: String, val got: String, val sampleRate: Int, val channels: Int, val samples: FloatArray)

/** How one decoding differs from the one it is measured against, in steps of a 16-bit sample. */
data class Difference(val compared: Int, val worst: Double, val rms: Double, val finerThan16Bit: Double, val outOfRange: Int)

/**
 * [a] against [reference], over the samples both have. [Difference.worst] and [Difference.rms]
 * are in 16-bit steps: a float decoding of 24-bit sound differs from the 16-bit one by up
 * to one step and no more; one that is broken differs by thousands. [Difference.finerThan16Bit]:
 * the share of [a]'s samples that lie between two 16-bit steps, which says whether more
 * than 16 bits came out. [Difference.outOfRange]: samples beyond full scale, or not numbers.
 */
fun difference(a: FloatArray, reference: FloatArray): Difference {
    val n = minOf(a.size, reference.size)
    var worst = 0.0
    var sum = 0.0
    var finer = 0
    var out = 0
    for (i in 0 until n) {
        val x = a[i]
        if (x.isNaN() || abs(x) > 1.0001f) out++
        val d = abs((x - reference[i]) * 32768.0)
        if (!d.isNaN()) {
            if (d > worst) worst = d
            sum += d * d
        }
        val steps = x * 32768.0
        if (abs(steps - Math.rint(steps)) > 0.01) finer++
    }
    return Difference(n, worst, if (n == 0) 0.0 else sqrt(sum / n), if (n == 0) 0.0 else finer.toDouble() / n, out)
}

object DecoderCheck {
    private const val MOST_BYTES = 8L * 1024 * 1024
    private const val MOST_SAMPLES = 96_000 * 2 * 8 // eight seconds of the largest thing there is here

    /** Fetches the start of the song at [url] and decodes it every way; what it finds goes to the log, each line beginning "flaccheck:". */
    suspend fun run(http: OkHttpClient, url: String, cacheDir: File) = withContext(Dispatchers.IO) {
        val file = File(cacheDir, "flaccheck.bin")
        try {
            http.newCall(Request.Builder().url(url).header("Range", "bytes=0-" + (MOST_BYTES - 1)).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext Timber.w("flaccheck: the song could not be fetched (HTTP %d)", resp.code)
                file.writeBytes(readAtMost(resp.body.source(), MOST_BYTES))
            }
            val results = ArrayList<Decoded>()
            for (decoder in listOf("c2.android.flac.decoder", "c2.sec.flac.decoder")) for (float in listOf(false, true)) {
                runCatching { decode(file, decoder, float) }
                    .onSuccess { results += it }
                    .onFailure { Timber.w("flaccheck: %s asked for %s: could not decode (%s)", decoder, if (float) "float" else "16-bit", it.message) }
            }
            val reference = results.firstOrNull { it.asked == "16-bit" && it.got == "16-bit" } ?: return@withContext Timber.w("flaccheck: no plain 16-bit decoding to measure against")
            Timber.i("flaccheck: measured against %s 16-bit, %d Hz, %d channels, %d samples", reference.decoder, reference.sampleRate, reference.channels, reference.samples.size)
            for (r in results) {
                val d = difference(r.samples, reference.samples)
                Timber.i(
                    "flaccheck: %s asked %s gave %s: %d samples, worst %.2f and rms %.3f of a 16-bit step from the reference, %.0f%% finer than 16 bits, %d out of range",
                    r.decoder, r.asked, r.got, r.samples.size, d.worst, d.rms, d.finerThan16Bit * 100, d.outOfRange,
                )
            }
        } catch (e: Exception) {
            Timber.w(e, "flaccheck: failed")
        } finally {
            file.delete()
        }
    }

    private fun decode(file: File, decoder: String, float: Boolean): Decoded {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        if (float) format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        val codec = MediaCodec.createByCodecName(decoder)
        val out = FloatArray(MOST_SAMPLES)
        var n = 0
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var fed = false
            var done = false
            var idle = 0
            while (!done && n < MOST_SAMPLES && idle < 200) {
                if (!fed) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { f ->
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    o >= 0 -> {
                        idle = 0
                        val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                        b.position(info.offset).limit(info.offset + info.size)
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) while (b.remaining() >= 4 && n < MOST_SAMPLES) out[n++] = b.float
                        else while (b.remaining() >= 2 && n < MOST_SAMPLES) out[n++] = b.short / 32768f
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                    }
                    else -> idle++
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
        return Decoded(decoder, if (float) "float" else "16-bit", if (encoding == AudioFormat.ENCODING_PCM_FLOAT) "float" else "16-bit", rate, channels, out.copyOf(n))
    }
}
