package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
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
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.detail.movieSides
import tv.roxy.tv.ui.phone.PhoneMovie
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.RoxyTheme
import tv.roxy.tv.ui.tv.TvMovie
import java.io.File

/**
 * A film's page, on the phone and the TV, as it opens, begun, and further down.
 *
 * ROXY_SHOTS=1 ROXY_SHOT_ART=<folder> ./gradlew :app:testDebugUnitTest --tests '*FilmShots*' --rerun
 * writes PNGs to app/build/shots. The folder holds `film/` and `bright/` (a film with a light
 * picture), each with hero.jpg, backdrop.jpg, logo.png and poster.jpg, and `more/` with
 * posters 1.jpg, 2.jpg and on. Nothing of it is in the repo.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class FilmShots {
    @get:Rule val compose = createComposeRule()

    private val art = System.getenv("ROXY_SHOT_ART")?.let(::File)?.takeIf { File(it, "film/hero.jpg").isFile }
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    /** Milliseconds into the film. */
    private var at = 0L
    /** Whose pictures it wears. */
    private var dir = "film"

    private val overview = "A boy who bullied a deaf girl until she changed schools is shut out by everyone in his turn. Years later he looks for her, to give back a notebook, and to learn how to say that he is sorry. What the two of them find is slower and harder than forgiveness, and it does not only concern them."

    private val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val path = ex.requestURI.path
            if (path.startsWith("/art/")) {
                val file = art?.let { File(it, path.removePrefix("/art/")) }?.takeIf { it.isFile }
                val picture = file?.readBytes() ?: ByteArray(0)
                ex.responseHeaders.add("Content-Type", if (path.endsWith(".png")) "image/png" else "image/jpeg")
                ex.sendResponseHeaders(if (file == null) 404 else 200, picture.size.toLong().takeIf { it > 0 } ?: -1)
                if (picture.isNotEmpty()) ex.responseBody.use { it.write(picture) }
                ex.close()
                return@createContext
            }
            val base = "http://127.0.0.1:${address.port}"
            val names = listOf("The Moving House", "Upside Down", "The Neighbour", "A Ghost in It", "The Dragon", "The Last of Four", "The Dreaming One", "Two Springs")
            val body = when (path) {
                "/v1/system/info" -> """{"product":"roxy","id":"srv-1"}"""
                "/v1/items/m1" -> """{"id":"m1","type":"movie","title":"A Voice","year":2016,"overview":"$overview","genres":["Drama","Romance","Animation"],"communityRating":8.4,"ratingCount":4200,"officialRating":"PG-13","runtimeMs":7782855,"studio":"A Studio",
                    "audioLanguages":["en","ja"],"userData":{"positionMs":$at},
                    "mediaSources":[{"id":"src","size":2147483648,"durationMs":7782855,"streams":[{"type":"video","codec":"hevc","width":1920,"height":1080},{"type":"audio","language":"eng"},{"type":"audio","language":"jpn"}]}],
                    "images":{"hero":"/art/$dir/hero.jpg?v=1","backdrop":"/art/$dir/backdrop.jpg?v=1","logo":"/art/$dir/logo.png?v=1","poster":"/art/$dir/poster.jpg?v=1"}}"""
                "/v1/items/m1/similar" -> names.mapIndexed { i, n -> """{"tmdbId":${i + 1},"type":"movie","title":"$n","poster":"$base/art/more/${i + 1}.jpg"${if (i % 3 == 0) ""","libraryItemId":"l$i"""" else ""}}""" }.joinToString(",", """{"items":[""", "]}")
                "/v1/items/m1/extras" -> """{"items":[{"id":"x1","type":"extra","title":"How it was drawn","extraType":"behindthescenes","runtimeMs":560000,"images":{"thumb":"/art/$dir/backdrop.jpg?v=2"}},{"id":"x2","type":"extra","title":"Trailer","extraType":"trailer","runtimeMs":95000,"images":{"thumb":"/art/$dir/hero.jpg?v=2"}}]}"""
                "/v1/items/m1/details" -> """{"item":{"id":"m1","type":"movie","title":"A Voice"},"directors":["Naoko Example"],"writers":["Reiko Sample"],"cast":[{"name":"Miyu Sample"},{"name":"Saori Example"},{"name":"Aoi Somebody"},{"name":"Yui Another"},{"name":"Kenji Else"}],
                    "facts":{"audio":["en","ja"],"subtitles":["en"]},"tmdb":{"firstAired":"2016-09-17"}}"""
                else -> "{}"
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        start()
    }

    @Before fun only() {
        assumeTrue("set ROXY_SHOTS=1 to draw the film's page", System.getenv("ROXY_SHOTS") == "1")
        movieSides.clear()
        runBlocking { app.prefs.saveSession(Session(serverUrl = "http://127.0.0.1:${server.address.port}", token = "t", profileId = "p1")) }
        // (Coil's own decoder reads no file under Robolectric: see BannerShots.)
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
        movieSides.clear()
        runBlocking { app.prefs.clearSession() }
    }

    private fun settle(times: Int = 40) = repeat(times) { compose.mainClock.advanceTimeBy(100); compose.waitForIdle(); Thread.sleep(60) }

    private fun open(page: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { RoxyTheme { Box(Modifier.background(RoxyColors.background)) { page() } } }
        settle()
    }

    private fun shot(name: String) {
        val out = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable private fun Phone() = PhoneMovie("m1", "A Voice", onBack = {}, onOpenSeries = {})
    @Composable private fun Tv() = TvMovie("m1", "A Voice", onOpenSeries = {}, onOpenMovie = {})
    private fun press(vararg keys: String) { for (k in keys) { compose.onRoot().performKeyInput { pressKey(if (k == "down") Key.DirectionDown else if (k == "up") Key.DirectionUp else Key.DirectionRight) }; settle(8) } }

    @Test fun phone() { open { Phone() }; shot("film-phone"); compose.onNode(hasScrollToNodeAction()).performScrollToIndex(2); settle(10); shot("film-phone-below") }

    @Test fun phoneBegun() {
        at = 4_020_000; dir = "bright"
        val film = tv.roxy.tv.api.Item(id = "m1", type = "movie", title = "A Voice")
        app.downloads.enqueue(listOf(film.copy(mediaSources = listOf(tv.roxy.tv.api.Item.Source(id = "src", size = 1_000)))), title = film)
        app.downloads.update("m1") { it.copy(state = DownloadState.Paused, bytesDone = 430, bytesTotal = 1_000) }
        open { Phone() }
        shot("film-phone-begun")
        app.downloads.delete("m1")
    }

    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tv() { open { Tv() }; shot("film-tv"); press("down", "right"); shot("film-tv-alike"); press("down"); shot("film-tv-extras"); press("down"); shot("film-tv-about") }

    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    @Test fun tvBegun() { at = 4_020_000; dir = "bright"; open { Tv() }; press("right"); shot("film-tv-begun") }
}
