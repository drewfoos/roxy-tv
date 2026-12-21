package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.KeptWait
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.ToastHost
import java.io.File

/**
 * What the error audit's round 1 changed that can be seen (2026-12-20), drawn without a
 * device: ROXY_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ErrorShots*' writes PNGs
 * to app/build/shots. Skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ErrorShots {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun only() {
        assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")
        tv.roxy.tv.ui.phone.music.musicFontInTests = true
    }

    @After fun plainAgain() {
        tv.roxy.tv.ui.phone.music.musicFontInTests = false
        runBlocking { app.prefs.clearSession() }
    }

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun song(id: String, title: String, artist: String, ms: Long = 200_000) = MusicTrack(id = id, title = title, artist = artist, durationMs = ms)

    /** PM-4, PM-5: the page of what is kept: what waits for Wi-Fi, and what could not be kept, each with why and Try again. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun keptPageWithWhatCouldNotBeKept() {
        val songs = listOf(
            KeptSong(song("a", "Blue Hour", "Mara Voss"), setOf(KEPT_ALONE), KeptState.Kept, addedAt = 3),
            KeptSong(song("b", "Lanterns", "Kite"), setOf(KEPT_ALONE), KeptState.Kept, addedAt = 2),
            KeptSong(song("c", "Glasshouse", "Mara Voss"), setOf(KEPT_ALONE), KeptState.Failed, addedAt = 1, why = "No room on this phone."),
            KeptSong(song("d", "Northern Line", "Mara Voss"), setOf("album:al1"), KeptState.Failed, addedAt = 0, why = "Roxy had a problem sending it."),
            KeptSong(song("e", "Low Tide", "Kite"), setOf("album:al1"), KeptState.Waiting, addedAt = 0),
            KeptSong(song("f", "Harbour Lights", "Kite"), setOf("album:al1"), KeptState.Waiting, addedAt = 0),
        )
        val index = KeptIndex(songs.associateBy { it.track.id })
        compose.setContent {
            PhoneTheme {
                CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalPlayer provides tv.roxy.tv.ui.phone.music.PlayerHands()) {
                    MusicColors { Box(Modifier.fillMaxSize().background(Color.Black)) { tv.roxy.tv.ui.phone.music.MusicKeptBody(index, bottomInset = 0.dp, waits = KeptWait.Wifi) } }
                }
            }
        }
        compose.waitForIdle()
        shot("errors-kept-page")
    }

    /** PM-1, PM-4: the side's toast: a like that was not saved, and songs that could not be kept (with Try again). */
    @Test @Config(qualifiers = "w412dp-h400dp-xxhdpi")
    fun toastsOfWhatWasNotSaved() {
        val a = ToastHost()
        val b = ToastHost()
        a.show(tv.roxy.tv.data.notSavedWords(tv.roxy.tv.music.heartNotSaved("track", true), java.net.ConnectException("x")))
        b.show(tv.roxy.tv.music.keptFailedWords(listOf(KeptSong(song("c", "Glasshouse", "Mara Voss"), why = "No room on this phone."))), tv.roxy.tv.ui.phone.music.ToastAction("Try again") {})
        compose.setContent {
            PhoneTheme {
                MusicColors {
                    Column(Modifier.fillMaxSize().background(Color(0xFF101010))) {
                        Box(Modifier.fillMaxWidth().height(200.dp)) { tv.roxy.tv.ui.phone.music.ToastLayer(a, bottomInset = 0.dp) }
                        Box(Modifier.fillMaxWidth().height(200.dp)) { tv.roxy.tv.ui.phone.music.ToastLayer(b, bottomInset = 0.dp) }
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(300)
        shot("errors-toasts")
    }

    /** PV-1: Edit details whose title could not be read: no form, a Retry. */
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun editDetailsThatCouldNotBeRead() {
        val server = RecordingServer { r ->
            when (r.path) {
                "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
                else -> 500 to """{"error":"Something went wrong on the server (reference 0ddba11e).","ref":"0ddba11e"}"""
            }
        }
        try {
            runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", isAdmin = true, profileId = "p1", lastProfileId = "p1")) }
            compose.setContent { PhoneTheme { Box(Modifier.fillMaxSize().background(Color.Black)) { tv.roxy.tv.ui.phone.PhoneEditMetadata("show-1", "The Show", onBack = {}) } } }
            compose.waitUntil(20_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Retry")).fetchSemanticsNodes().isNotEmpty() }
            shot("errors-edit-details-failed")
        } finally { server.close() }
    }

    /** PV-9: a season whose episodes wait for Wi-Fi says so, the long line and the short. */
    @Test @Config(qualifiers = "w412dp-h300dp-xxhdpi")
    fun aSeasonThatWaitsForWifi() {
        runBlocking { app.prefs.setDownloadsWifiOnly(true) }
        val eps = (1..3).map { n -> Item(id = "e$n", type = "episode", title = "Episode $n", seriesId = "show", hasMedia = true, mediaSources = listOf(Item.Source(id = "s$n", container = "mkv", size = 5_000_000, isPrimary = true))) }
        app.downloads.enqueue(eps, Item(id = "show", type = "series", title = "Show"))
        app.downloads.nextToFetch()
        try {
            compose.setContent {
                PhoneTheme {
                    Column(Modifier.fillMaxSize().background(Color.Black)) {
                        tv.roxy.tv.ui.phone.SeasonDownloadRow(eps, "Season 1", onDownloadAll = {})
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { tv.roxy.tv.ui.phone.SeasonDownloadRow(eps, "Season 1", onDownloadAll = {}, compact = true) }
                    }
                }
            }
            compose.waitForIdle()
            shot("errors-season-waits-for-wifi")
        } finally { eps.forEach { app.downloads.delete(it.id) } }
    }

    /** EC-1, TV-5: the TV's words at the foot of the screen for a watched mark the server refused. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvSaysWhatWasNotSaved() {
        val toast = ToastHost()
        toast.show(tv.roxy.tv.data.notSavedWords("Couldn't mark it as watched", tv.roxy.tv.api.ApiException(500, "Something went wrong on the server (reference c0ffee12). The server's log says what.")))
        compose.setContent { Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0B)), contentAlignment = Alignment.BottomCenter) { tv.roxy.tv.ui.tv.TvMusicToast(toast) } }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(300)
        shot("errors-tv-not-saved")
    }
}
