package tv.roxy.tv.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.test.utils.FakeExtractorOutput
import androidx.media3.test.utils.FakeTrackOutput
import androidx.media3.test.utils.TestUtil
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/**
 * Seeks in real MP3s with the player's own extractor (Media3's Mp3Extractor), as the file
 * is and as the app is sent it (?seek=frames: a seek table at every frame in front, made by
 * the server's music/mp3seek.go). For each, the time the player NAMES for the first frame
 * after a seek against that frame's true time (counted from the song's start). Six-area
 * audit M1: the file as it is put seeks up to 1.8 s off in songs of varying bitrate.
 *
 * Run by hand over songs whose tables the server's test wrote (TestSeekHeadsOfAList):
 *
 *     ROXY_MP3_LIST=<"n<TAB>path" lines> ROXY_MP3_HEADS=<dir of n.head> [ROXY_MP3_OUT=<file>] \
 *       ./gradlew :app:testDebugUnitTest --tests '*RealMp3SeekTest*' --rerun
 *
 * What it writes names each song by its number only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RealMp3SeekTest {
    /** [head] in front of [file], as one file. */
    private class View(private val head: ByteArray, private val file: File) : BaseDataSource(false) {
        private var raf: RandomAccessFile? = null
        private var at = 0L
        private var left = 0L
        private var uri: Uri? = null
        override fun open(spec: DataSpec): Long {
            uri = spec.uri
            raf = RandomAccessFile(file, "r")
            at = spec.position
            val total = head.size + file.length()
            left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else total - at
            transferStarted(spec)
            return left
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left == 0L) return C.RESULT_END_OF_INPUT
            val want = minOf(length.toLong(), left).toInt()
            val n = if (at < head.size) {
                val k = minOf(want, (head.size - at).toInt())
                System.arraycopy(head, at.toInt(), buffer, offset, k)
                k
            } else {
                raf!!.seek(at - head.size)
                raf!!.read(buffer, offset, want).also { if (it < 0) return C.RESULT_END_OF_INPUT }
            }
            at += n
            left -= n
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = uri
        override fun close() {
            raf?.close()
            raf = null
            uri = null
        }
    }

    /** The claimed and the true time (µs) of the first frame after a seek to [target] µs. */
    private fun seek(source: () -> DataSource, uri: Uri, target: (Long) -> Long, frames: List<ByteArray>, times: List<Long>): Triple<Long, Long, Long>? {
        val ex = Mp3Extractor()
        val output = FakeExtractorOutput()
        val ds = source()
        val map = TestUtil.extractSeekMap(ex, output, ds, uri)
        val to = output.trackOutputs.valueAt(0) as FakeTrackOutput
        val at = target(map.durationUs)
        val idx = TestUtil.seekToTimeUs(ex, map, at, ds, to, uri)
        if (idx == C.INDEX_UNSET) return null
        val claimed = to.getSampleTimeUs(idx)
        val data = to.getSampleData(idx)
        val truth = frames.indices.filter { frames[it].contentEquals(data) }.minByOrNull { kotlin.math.abs(times[it] - claimed) }?.let { times[it] } ?: return null
        return Triple(at, claimed, truth)
    }

    @Test fun seeksInRealSongs() {
        val list = System.getenv("ROXY_MP3_LIST")?.let(::File)
        val heads = System.getenv("ROXY_MP3_HEADS")?.let(::File)
        assumeTrue("ROXY_MP3_LIST and ROXY_MP3_HEADS name songs and their tables", list?.isFile == true && heads?.isDirectory == true)
        val out = System.getenv("ROXY_MP3_OUT")?.let(::File)
        val lines = StringBuilder("n\tsent\tpct\ttarget_s\tclaimed_s\ttrue_s\terr_s\n")
        val worst = HashMap<String, Long>()
        list!!.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (n, path) = line.split('\t', limit = 2)
            val head = File(heads, "$n.head").takeIf { it.isFile }?.readBytes() ?: return@forEach
            val file = File(path)
            val uri = Uri.fromFile(file)
            val whole = TestUtil.extractAllSamplesFromFilePath(Mp3Extractor(), path).trackOutputs.valueAt(0) as FakeTrackOutput
            val frames = (0 until whole.sampleCount).map { whole.getSampleData(it) }
            val times = whole.sampleTimesUs
            for ((sent, source) in listOf<Pair<String, () -> DataSource>>("file" to { FileDataSource() }, "view" to { View(head, file) })) {
                for (pct in listOf(10, 25, 50, 75, 90)) {
                    val (at, claimed, truth) = seek(source, uri, { it * pct / 100 }, frames, times) ?: continue
                    val err = claimed - truth
                    worst[sent] = maxOf(worst[sent] ?: 0, kotlin.math.abs(err))
                    lines.append("$n\t$sent\t$pct\t${"%.3f".format(at / 1e6)}\t${"%.3f".format(claimed / 1e6)}\t${"%.3f".format(truth / 1e6)}\t${"%+.4f".format(err / 1e6)}\n")
                }
            }
        }
        out?.writeText(lines.toString())
        println("worst seek error: " + worst.entries.joinToString { "${it.key} ${"%.4f".format(it.value / 1e6)} s" })
        assertTrue("a seek in a song sent with its table is named within a millisecond (worst ${worst["view"]} µs)", (worst["view"] ?: Long.MAX_VALUE) <= 1_000)
    }
}
