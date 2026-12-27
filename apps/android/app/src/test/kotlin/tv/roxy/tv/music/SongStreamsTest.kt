package tv.roxy.tv.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import java.io.File

/**
 * What the player reads when it opens a song (SongStreams), how far it reads ahead, what
 * it holds awake, and the client it fetches with (six-area audit M1, M4, M5, M6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SongStreamsTest {
    @get:Rule val folder = TemporaryFolder()

    private val flac = MusicTrack(id = "f", container = "flac", codec = "flac", lossless = true, bitrate = 2_900_000, bitDepth = 24, sampleRate = 96_000)
    private val mp3 = MusicTrack(id = "m", container = "mp3", codec = "mp3", bitrate = 320_000)
    private val aac = MusicTrack(id = "a", container = "m4a", codec = "aac", bitrate = 256_000)
    private val bigMp3 = MusicTrack(id = "b", container = "mp3", codec = "mp3", bitrate = 320_000)
    private val thin = MusicTrack(id = "t", container = "ogg", codec = "opus", bitrate = 70_000)
    private val songs = listOf(flac, mp3, aac, bigMp3, thin).associateBy { it.id }

    private var metered = false
    private var quality = MOBILE_QUALITY_AT_FIRST
    private val kept = HashMap<String, File>()
    private var clock = 1_000L
    private val streams = SongStreams(kept = { kept[it] }, trackOf = { songs[it] }, metered = { metered }, quality = { quality }, now = { clock })

    private fun open(id: String, at: Long = 0): Uri = streams.resolve(DataSpec.Builder().setUri(Uri.parse(streamUrl("http://roxy:8097", id))).setPosition(at).build()).uri

    @Test fun theWebsRuleForWhatIsConverted() {
        assertEquals("a lossless song at High: Opus at its best", Conversion("opus", 256), conversionFor(flac, "320"))
        assertEquals(Conversion("opus", 96), conversionFor(flac, "96"))
        assertNull("an MP3 at 320 is High already", conversionFor(mp3, "320"))
        assertEquals("but not Normal", Conversion("opus", 192), conversionFor(mp3, "192"))
        assertNull("a file at what is asked, with a little room", conversionFor(aac.copy(bitrate = 210_000), "192"))
        assertNull("the original is the file", conversionFor(flac, QUALITY_ORIGINAL))
        assertEquals("a setting kept that is not one is High", "320", songQuality("loud"))
        assertEquals("96", songQuality("96"))
    }

    @Test fun onWiFiASongIsTheFileAndAnMp3HasItsSeekTable() {
        assertEquals("http://roxy:8097/v1/music/tracks/f/stream", open("f").toString())
        assertEquals("frames", open("m").getQueryParameter("seek"))
        assertNull(open("a").query)
    }

    /** MA-9: on Wi-Fi every song was sent as it is, however slowly it came. */
    @Test fun aSongTheLineIsTooSlowForIsAskedForLighterAndSoAreTheNext() {
        open("f")
        assertTrue(streams.tooSlow("f", 0.6))
        assertTrue(streams.lighter)
        assertEquals("the opening in the middle of it is of the lighter one too", "256", open("f", at = 5_000).getQueryParameter("bitrate"))
        assertEquals("an MP3 at 320 fits what the line carries", "frames", open("m").getQueryParameter("seek"))
        // The lighter one is too much as well.
        open("f")
        assertTrue(streams.tooSlow("f", 0.7))
        assertEquals("128", open("f").getQueryParameter("bitrate"))
        assertEquals("128", open("m").getQueryParameter("bitrate"))
        // Mobile data's own setting, where that is lighter still.
        metered = true; quality = "96"
        assertEquals("96", open("f").getQueryParameter("bitrate"))
        clock += LINE_LIMIT_MS
        metered = false
        assertFalse(streams.lighter)
        assertNull("as it is again", open("f").query)
    }

    @Test fun whatCannotBeHadLighterIsNotOpenedAgain() {
        assertFalse("nothing was opened", streams.tooSlow("f", 0.5))
        kept["f"] = folder.newFile()
        open("f")
        assertFalse("it plays from the phone", streams.tooSlow("f", 0.5))
        kept.clear()
        open("f")
        streams.plainFor("f")
        open("f")
        assertFalse("the server could not convert it", streams.tooSlow("f", 0.5))
        assertFalse(streams.lighter)
        open("a")
        repeat(6) { streams.tooSlow("a", 0.3); open("a") }
        assertEquals("64", open("a").getQueryParameter("bitrate"))
        assertFalse("nothing lighter there", streams.tooSlow("a", 0.3))
        open("t")
        assertFalse("it would be sent as it is all the same", streams.tooSlow("t", 0.3))
    }

    @Test fun onMobileDataASongAboveTheQualityChosenComesConverted() {
        metered = true
        val f = open("f")
        assertEquals("opus", f.getQueryParameter("format"))
        assertEquals("256", f.getQueryParameter("bitrate"))
        assertTrue(streams.converted("f"))
        assertEquals("an MP3 at 320 comes as it is, with its table", "frames", open("m").getQueryParameter("seek"))
        quality = QUALITY_ORIGINAL
        assertNull("Original: the file", open("f").query)
    }

    @Test fun aSongKeptOnThePhoneIsItsCopyWhateverTheNetwork() {
        metered = true
        kept["f"] = folder.newFile("f.song")
        assertEquals("file", open("f").scheme)
        assertEquals(kept["f"]!!.path, open("f", at = 1_000).path)
    }

    // A place in the middle of a song is a place in the bytes the song was begun with: a seek, or the rest after a
    // dropped connection, must not ask a conversion for a byte of the file (or the file for one of its table in front).
    @Test fun aSongGoesOnAsItWasBegunAndTheNextStartIsChosenAgain() {
        metered = true
        assertEquals("opus", open("f").getQueryParameter("format"))
        metered = false // the Wi-Fi is back in the middle of the song
        assertEquals("the rest of it, converted as it began", "opus", open("f", at = 500_000).getQueryParameter("format"))
        assertNull("from its start again: as it is now", open("f").query)
        assertEquals("frames", open("m", at = 0).getQueryParameter("seek"))
        metered = true
        quality = "96"
        assertEquals("an MP3 begun with its table goes on with it", "frames", open("m", at = 9_000).getQueryParameter("seek"))
    }

    @Test fun aConversionThatFailedIsTheFileForAWhile() {
        metered = true
        open("f")
        streams.plainFor("f")
        assertNull(open("f").query)
        assertFalse(streams.converted("f"))
        clock += PLAIN_ONLY_MS
        assertEquals("opus", open("f").getQueryParameter("format"))
    }

    @Test fun aConversionTheServerRefusesIsPlayedAsTheFile() {
        assertTrue(MusicService.conversionRefused(androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, converted = true))
        assertFalse("the file itself refused: a song that cannot be played", MusicService.conversionRefused(androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, converted = false))
        assertFalse("the network: the server away", MusicService.conversionRefused(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, converted = true))
    }

    @Test fun whatIsNotASongsStreamIsLeftAlone() {
        val art = DataSpec(Uri.parse("http://roxy:8097/v1/music/art/abc?w=320"))
        assertEquals(art.uri, streams.resolve(art).uri)
        assertEquals("a song not in the queue is its plain stream", "http://roxy:8097/v1/music/tracks/zz/stream", open("zz").toString())
    }

    // ---- M5: reading ahead, and what is held awake

    private fun parameters(bufferedMs: Long): LoadControl.Parameters {
        val timeline = SinglePeriodTimeline(300_000_000L, true, false, false, null, MediaItem.fromUri("http://roxy/v1/music/tracks/f/stream"))
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        return LoadControl.Parameters(PlayerId.UNSET, timeline, period, 0, bufferedMs * 1000, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET)
    }

    @Test fun songsAreReadAheadWholeAndThenTheReadingRests() {
        val control = songLoadControl(songBufferBytes(256))
        control.onPrepared(PlayerId.UNSET)
        assertTrue(control.shouldContinueLoading(parameters(10_000)))
        assertTrue("past Media3's 50 s it reads on (a megabyte a burst there)", control.shouldContinueLoading(parameters(70_000)))
        assertTrue(control.shouldContinueLoading(parameters(300_000)))
        assertFalse("ten minutes ahead, it rests", control.shouldContinueLoading(parameters(600_000)))
        assertFalse("and goes on resting while more than a minute is left", control.shouldContinueLoading(parameters(200_000)))
        assertTrue("under a minute, it reads again", control.shouldContinueLoading(parameters(59_000)))
        val stock = DefaultLoadControl()
        stock.onPrepared(PlayerId.UNSET)
        assertTrue(stock.shouldContinueLoading(parameters(10_000)))
        assertFalse("(Media3's own stops at 50 s)", stock.shouldContinueLoading(parameters(50_000)))
    }

    @Test fun howMuchIsHeldReadAheadFollowsTheMemoryTheAppMayUse() {
        assertEquals(48 * 1024 * 1024, songBufferBytes(256))
        assertEquals(25 * 1024 * 1024, songBufferBytes(128))
        assertEquals(16 * 1024 * 1024, songBufferBytes(48))
        assertEquals(32 * 1024 * 1024, songBufferBytes(0))
    }

    @Test fun theWiFiIsHeldOnlyForSongsThatComeOverIt() {
        assertEquals(C.WAKE_MODE_NETWORK, wakeModeFor(keptNow = false, keptNext = null))
        assertEquals(C.WAKE_MODE_NETWORK, wakeModeFor(keptNow = true, keptNext = false))
        assertEquals(C.WAKE_MODE_LOCAL, wakeModeFor(keptNow = true, keptNext = true))
        assertEquals(C.WAKE_MODE_LOCAL, wakeModeFor(keptNow = true, keptNext = null))
    }

    // ---- M6: the song's own dispatcher

    @Test fun aSongsStartDoesNotWaitBehindCovers() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 64).apply {
            executor = java.util.concurrent.Executors.newFixedThreadPool(32)
            createContext("/") { ex ->
                val song = ex.requestURI.path.endsWith("/stream")
                if (!song) Thread.sleep(COVER_MS)
                val body = ByteArray(if (song) 64 * 1024 else 2048)
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                ex.close()
            }
            start()
        }
        try {
            // The app's client: six calls a host (RoxyApi), shared with the covers.
            val app = okhttp3.OkHttpClient.Builder().dispatcher(okhttp3.Dispatcher().apply { maxRequests = 12; maxRequestsPerHost = 6 }).build()
            val base = "http://127.0.0.1:" + server.address.port
            assertNotSame(app.dispatcher, songHttp(app).dispatcher)
            fun openMs(): Long {
                val ds = OkHttpDataSource.Factory(songHttp(app)).createDataSource()
                val t = System.nanoTime()
                ds.open(DataSpec(Uri.parse(streamUrl(base, "song-1"))))
                ds.close()
                return (System.nanoTime() - t) / 1_000_000
            }
            openMs() // the connection is made
            repeat(12) { i ->
                app.newCall(okhttp3.Request.Builder().url("$base/v1/music/art/c$i?w=320").build()).enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) = response.close()
                })
            }
            Thread.sleep(50)
            val took = openMs()
            assertTrue("a song's start took $took ms with twelve slow covers in flight (each $COVER_MS ms)", took < COVER_MS)
        } finally {
            server.stop(0)
        }
    }

    private companion object {
        const val COVER_MS = 1_500L
    }
}
