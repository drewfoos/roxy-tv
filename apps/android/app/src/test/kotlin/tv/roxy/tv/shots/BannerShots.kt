package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Session
import tv.roxy.tv.ui.phone.PhoneDiscoverDetail
import tv.roxy.tv.ui.phone.PhoneMovie
import tv.roxy.tv.ui.phone.PhoneSeries
import tv.roxy.tv.ui.theme.RoxyTheme
import java.io.File

/**
 * The phone's title pages with their banners (Drew 2026-12-21: "on the phone all banners
 * should be vertical"): a film's page with its vertical banner, the same film with none
 * (the backdrop cropped tall, as before), a series' page, and Discover's title page with
 * the vertical banner the server keeps.
 *
 * ROXY_SHOTS=1 ROXY_SHOT_ART=<folder> ./gradlew :app:testDebugUnitTest --tests '*BannerShots*' --rerun
 * writes PNGs to app/build/shots. The folder holds a title's pictures as the server keeps
 * them, in a folder each: `film/` and `series/`, each with hero.jpg, backdrop.jpg, logo.png
 * and poster.jpg. Nothing of it is in the repo.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class BannerShots {
    @get:Rule val compose = createComposeRule()

    private val art = System.getenv("ROXY_SHOT_ART")?.let(::File)?.takeIf { File(it, "film/hero.jpg").isFile }

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 and ROXY_SHOT_ART to draw the banners", System.getenv("ROXY_SHOTS") == "1" && art != null)

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    private fun images(dir: String, kinds: List<String>) = kinds.joinToString(",", "{", "}") { k ->
        val file = if (k == "logo") "logo.png" else "$k.jpg"
        """"$k":"/art/$dir/$file?v=1""""
    }

    private val film = """"type":"movie","title":"A Silent Voice","year":2016,"overview":"After transferring into a new school, a deaf girl, Shouko Nishimiya, is bullied by the popular Shouya Ishida. As Shouya continues to bully Shouko, the class turns its back on him.","genres":["Drama","Romance","Slice of Life"],"communityRating":8.8,"officialRating":"NR","runtimeMs":7782855"""
    private val series = """"type":"series","title":"Frieren: Beyond Journey’s End","year":2023,"overview":"The adventure is over but life goes on for an elf mage just beginning to learn what living is all about.","genres":["Adventure","Drama","Fantasy"],"communityRating":9.0,"officialRating":"TV-14","seasonCount":2"""

    private val episode = """{"id":"e1","type":"episode","title":"One","seriesId":"s2","seriesTitle":"A Silent Voice","indexAired":1,"seasonAired":1}"""

    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            val dir = art
            if (dir != null && (path.startsWith("/art/") || path.startsWith("/v1/discover/tv/1/images/hero"))) {
                val file = if (path.startsWith("/art/")) File(dir, path.removePrefix("/art/")) else File(dir, "series/hero.jpg")
                val picture = file.readBytes()
                ex.responseHeaders.add("Content-Type", if (file.name.endsWith(".png")) "image/png" else "image/jpeg")
                ex.sendResponseHeaders(200, picture.size.toLong())
                ex.responseBody.use { it.write(picture) }
                return@createContext
            }
            val base = "http://127.0.0.1:${address.port}"
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items/m1" -> """{"id":"m1",$film,"images":${images("film", listOf("poster", "backdrop", "logo", "hero"))}}"""
                "/v1/items/m2" -> """{"id":"m2",$film,"images":${images("film", listOf("poster", "backdrop", "logo"))}}"""
                "/v1/items/s1" -> """{"id":"s1",$series,"images":${images("series", listOf("poster", "backdrop", "logo", "hero"))}}"""
                // Home's carousel: a show with no vertical banner (the film's pictures but its keyart).
                "/v1/home" -> """{"rows":[{"key":"continue","title":"Continue Watching","items":[$episode]}]}"""
                "/v1/items/s2" -> """{"id":"s2","type":"series","title":"A Silent Voice","year":2016,"genres":["Drama"],"communityRating":8.8,"images":${images("film", listOf("poster", "backdrop", "logo"))}}"""
                "/v1/items/s2/next" -> """{"item":$episode}"""
                "/v1/discover/tv/1" -> """{"tmdbId":1,"type":"tv","title":"Frieren: Beyond Journey’s End","year":2023,"overview":"The adventure is over but life goes on for an elf mage.","genres":["Adventure","Drama","Fantasy"],"rating":8.8,""" +
                    """"poster":"$base/art/series/poster.jpg","backdrop":"$base/art/series/backdrop.jpg","logo":"$base/art/series/logo.png","hero":"/v1/discover/tv/1/images/hero?v=abc","officialRating":"TV-14","seasonCount":2}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Before fun signIn() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        // Robolectric's ImageDecoder decodes no file ("Only supported on Android"), which is
        // what Coil hands it once a picture is on disk: the pictures are decoded with
        // BitmapFactory here, through the app's own HTTP client.
        @OptIn(coil3.annotation.DelicateCoilApi::class)
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(app).diskCache { null }.components {
                add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { app.api.http }))
                add(coil3.decode.BitmapFactoryDecoder.Factory())
            }.build(),
        )
    }

    @After fun stop() {
        @OptIn(coil3.annotation.DelicateCoilApi::class)
        coil3.SingletonImageLoader.reset()
        server.stop(0)
        runBlocking { app.prefs.clearSession() }
    }

    /** The page's view model and the pictures come on the main thread: the clock is stepped until the drawing settles. */
    private fun settle() {
        repeat(60) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
            Thread.sleep(80)
        }
    }

    private fun shot(name: String) {
        settle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun filmWithItsVerticalBanner() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { PhoneMovie(movieId = "m1", fallbackTitle = "A Silent Voice", onBack = {}, onOpenSeries = {}, onOpenMovie = {}) } }
        shot("phone-banner-film-vertical")
    }

    @Test fun filmWithNoVerticalBanner() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { PhoneMovie(movieId = "m2", fallbackTitle = "A Silent Voice", onBack = {}, onOpenSeries = {}, onOpenMovie = {}) } }
        shot("phone-banner-film-backdrop")
    }

    @Test fun seriesWithItsVerticalBanner() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { PhoneSeries(seriesId = "s1", fallbackTitle = "Frieren", onBack = {}, onOpenMovie = {}, onOpenSeries = {}) } }
        shot("phone-banner-series-vertical")
    }

    @Test fun homeSlideWithNoVerticalBanner() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { tv.roxy.tv.ui.phone.PhoneHome(onOpenSeries = {}, onOpenMovie = {}, onSearch = {}, onDownloads = {}, onOpenDownloadedTitle = {}, onUnauthorized = {}, bottomInset = 0.dp) } }
        shot("phone-banner-home-backdrop")
    }

    @Test fun discoverWithItsVerticalBanner() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { PhoneDiscoverDetail(type = "tv", tmdbId = 1, onBack = {}, onOpenSeries = { _, _ -> }, onOpenMovie = { _, _ -> }) } }
        shot("phone-banner-discover-vertical")
    }
}
