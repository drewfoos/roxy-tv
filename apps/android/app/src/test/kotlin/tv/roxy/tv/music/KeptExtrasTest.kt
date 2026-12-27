package tv.roxy.tv.music

import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.LyricLine
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicTrack
import java.io.File
import java.io.IOException

/**
 * What travels with a song kept on the phone beside its sound (offline audit 2026-12-20,
 * OM-4): its cover, its words and its shape are kept with it, once each (an album's songs
 * share one cover), go when nothing kept needs them, and are what the lock screen, the
 * notification, a car and the player read with the server away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeptExtrasTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private val asked = ArrayList<String>()
    @Volatile private var away = false
    private val words = Lyrics("lrc", synced = true, lines = listOf(LyricLine(1_000, "Under the blue hour")))

    /** A small real picture, as a cover's bytes. */
    private fun png(): ByteArray {
        val b = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        b.eraseColor(0xFF3366CC.toInt())
        return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val extras by lazy {
        KeptExtras(
            folder.root,
            fetchCover = { art, to -> asked += "cover:$art"; if (away) throw IOException("no answer"); to.writeBytes(png()) },
            fetchLyrics = { id -> asked += "words:$id"; if (away) throw IOException("no answer"); if (id == "t3") throw ApiException(404, "none") else words },
            fetchWave = { id -> asked += "shape:$id"; if (away) throw IOException("no answer"); listOf(1, 200, 30) },
        )
    }
    private val kept by lazy { KeptSongs(File(folder.root, "songs"), scope, fetch = { t, to, _ -> to.writeText("x".repeat(t.size.toInt())) }, io = Dispatchers.Unconfined, extras = extras) }

    private fun song(id: String, art: String? = "alb1", lyrics: String? = "lrc") = MusicTrack(id = id, title = "Song $id", art = art, lyrics = lyrics, size = 10)

    @Test fun aKeptSongKeepsItsCoverWordsAndShape() {
        kept.keep(listOf(song("t1"), song("t2")))
        assertEquals("the album's cover once for both, the words and the shape of each", listOf("cover:alb1", "words:t1", "shape:t1", "words:t2", "shape:t2"), asked.toList())
        assertNotNull(extras.cover("alb1"))
        assertEquals(words.lines, extras.lyrics("t1")?.lines)
        assertEquals(listOf(1, 200, 30), extras.wave("t2"))
        // A song the library says has no words is not asked about them.
        kept.keep(listOf(song("t4", art = null, lyrics = null)))
        assertEquals("shape:t4", asked.last())
    }

    // Kept away from home with "Wi-Fi only" on, a song's missing cover was asked about at the app's next start only.
    @Test fun whatCouldNotBeFetchedIsFetchedWhenTheNetworkAllowsIt() {
        var wifi = true
        val songs = KeptSongs(File(folder.root, "later"), scope, fetch = { t, to, _ -> to.writeText("x".repeat(t.size.toInt())) }, io = Dispatchers.Unconfined, extras = extras, mayFetch = { wifi })
        away = true
        songs.keep(listOf(song("t1")))
        assertEquals("the song is here, its cover did not come", listOf("cover:alb1"), asked.toList())
        asked.clear(); away = false; wifi = false
        songs.fillExtrasOwed()
        assertEquals("not allowed yet", emptyList<String>(), asked.toList())
        wifi = true
        songs.fillExtrasOwed()
        assertEquals("the Wi-Fi came: it is made up for", listOf("cover:alb1", "words:t1", "shape:t1"), asked.toList())
        asked.clear()
        // Nothing owed: a network that changes all day long asks for nothing and looks over nothing.
        extras.gone("t1")
        songs.fillExtrasOwed()
        assertEquals(emptyList<String>(), asked.toList())
    }

    @Test fun whatNoKeptSongNeedsGoesWithIt() {
        kept.keep(listOf(song("t1"), song("t2")))
        kept.dropSong("t1")
        assertNull("its words go with it", extras.lyrics("t1"))
        assertNull(extras.wave("t1"))
        assertNotNull("the cover stays while another kept song shows it", extras.cover("alb1"))
        kept.dropSong("t2")
        assertNull("and goes with the last of them", extras.cover("alb1"))
    }

    @Test fun aSongWithNoneIsNoFailureAndTheServerAwayStopsTheLookOver() = runBlocking {
        assertTrue("a song with no words (404) is kept all the same", extras.keep(song("t3")))
        assertNull(extras.lyrics("t3"))
        away = true
        asked.clear()
        extras.fill(listOf(song("t5", art = "alb2"), song("t6", art = "alb3")))
        assertEquals("the server not there: the look over stops at the first song", listOf("cover:alb2"), asked.toList())
        away = false
        extras.fill(listOf(song("t5", art = "alb2"), song("t6", art = "alb3")))
        assertNotNull("and the next look over fetches what is missing", extras.cover("alb3"))
    }

    @Test fun theSessionsAndTheCarsCoverIsTheKeptOneWithTheServerAway() {
        kept.keep(listOf(song("t1")))
        // The server cannot be reached: the lock screen's and the notification's picture comes from the phone.
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { throw IOException("no answer") }.build()
        val covers = CoverLoader(http, local = { uri -> CoverProvider.artOf(uri, "tv.roxy.app")?.let { extras.cover(it) } }) { uri -> CoverProvider.artOf(uri, "tv.roxy.app")?.let { "http://roxy.test/v1/music/art/$it?w=640" } }
        val bitmap = covers.loadBitmap(Uri.parse("content://tv.roxy.app.covers/alb1")).get(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(8, bitmap.width)
        assertTrue("a cover not kept is still the server's", runCatching { covers.loadBitmap(Uri.parse("content://tv.roxy.app.covers/zz9")).get(5, java.util.concurrent.TimeUnit.SECONDS) }.isFailure)
        covers.close()
    }
}
