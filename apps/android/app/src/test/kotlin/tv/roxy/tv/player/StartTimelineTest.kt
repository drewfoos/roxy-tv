package tv.roxy.tv.player

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.StartReport
import java.io.File

/**
 * A video's start timed on the device (StartTimeline) and said to the server once it plays,
 * which writes it in its log ("player start"): from the press, each step once.
 */
class StartTimelineTest {
    private var clock = 1_000L

    @Test fun eachStepFromThePressAndOnce() {
        val t = StartTimeline(startAt = 400L, now = { clock })
        clock = 1_000; t.mark("facts")
        clock = 1_200; t.mark("load")
        clock = 1_300; t.mark("load") // a reload: the first is the start's
        clock = 2_000; t.mark("loaded")
        clock = 2_500; t.mark("playing")
        val r = t.report("ep", "apart", "home", "phone Pixel 7", 114)!!
        assertEquals(600L, r.factsMs)
        assertEquals(800L, r.loadMs)
        assertEquals(1_600L, r.loadedMs)
        assertEquals(2_100L, r.playingMs)
        assertNull("no fonts apart: no step for them", r.fontsMs)
        assertNull("said once", t.report("ep", "apart", "home", "phone", 114))
    }

    @Test fun withoutThePressFromWhenItBegan() {
        clock = 5_000
        val t = StartTimeline(now = { clock })
        clock = 5_250; t.mark("load")
        assertEquals(250L, t.report("ep", "file", "home", "tv", 0)!!.loadMs)
    }

    @Test fun howTheFileWasOpenedAndOverWhichAddress() {
        assertEquals("local", StartTimeline.wayOf(local = true, transcoded = false, fontsApart = false))
        assertEquals("transcode", StartTimeline.wayOf(local = false, transcoded = true, fontsApart = false))
        assertEquals("apart", StartTimeline.wayOf(local = false, transcoded = false, fontsApart = true))
        assertEquals("file", StartTimeline.wayOf(local = false, transcoded = false, fontsApart = false))
        assertEquals("home", StartTimeline.viaOf("http://192.168.1.125:8097"))
        assertEquals("tailscale", StartTimeline.viaOf("http://pookiebox.tailnet-example.ts.net:8097"))
        assertEquals("tailscale", StartTimeline.viaOf("http://100.64.0.7:8097"))
        assertEquals("other", StartTimeline.viaOf("https://roxy.example.com"))
    }

    // The names the server reads (api/diagnostics.go), and no step that did not happen.
    @Test fun theReportAsTheServerReadsIt() {
        val json = Json { explicitNulls = false }
        val s = json.encodeToString(StartReport.serializer(), StartReport("ep", "apart", "home", "phone X", 114, factsMs = 3, loadMs = 125, loadedMs = 840, playingMs = 1290))
        for (k in listOf("\"itemId\":\"ep\"", "\"way\":\"apart\"", "\"via\":\"home\"", "\"device\":\"phone X\"", "\"resumeSec\":114", "\"factsMs\":3", "\"loadMs\":125", "\"loadedMs\":840", "\"playingMs\":1290")) {
            assertTrue("$k in $s", k in s)
        }
        assertFalse("fontsMs left out: $s", "fontsMs" in s)
        val server = File("../../../server/internal/api/diagnostics.go").readText()
        for (k in listOf("itemId", "way", "via", "device", "resumeSec", "factsMs", "fontsMs", "loadMs", "loadedMs", "playingMs")) assertTrue("the server reads $k", "json:\"$k\"" in server)
    }

    // The session's wiring (it needs mpv, which cannot run here): the press reaches the
    // timeline, the load and the open are marked, and the moving picture says it.
    @Test fun theSessionTimesEachStart() {
        val src = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("timed from the press", "timeline = StartTimeline(askedAt)" in src && "askedAt = req.askedAt" in src && "askedAt = params.askedAt" in src)
        assertTrue("the open", "it.mark(\"loaded\")" in src)
        assertTrue("the moving picture says it", "if (!player.isPaused() && pos - prev in 0.1..2.0) sayStart()" in src)
        assertTrue("the press is noted when Play is asked", "val askedAt = android.os.SystemClock.elapsedRealtime()" in File("src/main/kotlin/tv/roxy/tv/ui/Playback.kt").readText())
    }
}
