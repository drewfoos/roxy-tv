package tv.roxy.tv.player

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Wiring inside MpvPlayer that needs a real libmpv to run, so it is checked in the source
 * (as MpvInitOrderTest does): the pieces it wires (PassthroughWatch, FrameRateGate,
 * loadTrackOptions) are tested on their own.
 */
class MpvWiringTest {
    private val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()

    /** The body of `fun name(` (or of the `when` branch starting at [name]), by brace counting. */
    private fun body(name: String): String {
        val at = src.indexOf(name)
        assertTrue("$name found", at >= 0)
        val open = src.indexOf('{', at)
        var depth = 0
        for (i in open until src.length) {
            when (src[i]) { '{' -> depth++; '}' -> if (--depth == 0) return src.substring(open, i + 1) }
        }
        error("unbalanced $name")
    }

    @Test fun aNewFileStopsTheOldFilesPassthroughWatch() {
        assertTrue("loadPending cancels the passthrough watch", "stopPassthroughWatch()" in body("private fun loadPending()"))
    }

    // The watch can only catch a start that never ends if it is told of the start and of
    // what is read ahead; told "held" for every start, it was blind (0.5.0 to 0.6.66).
    @Test fun thePassthroughWatchIsToldOfTheStartAndOfWhatIsRead() {
        val b = body("private fun watchPassthrough()")
        assertTrue("the start", "starting = seekingFlag" in b)
        assertTrue("the viewer's pause", "paused = pausedFlag" in b)
        assertTrue("mpv waiting for the network", "buffering = cacheFlag" in b)
        assertTrue("seconds read ahead", "readAhead = dbl(\"demuxer-cache-duration\")" in b)
        assertTrue("the reader is done", "readDone = bool(\"demuxer-cache-idle\") == true" in b)
    }

    // Raw frames are for a device that takes nothing else: asked for only when the session
    // found it so, and never without a codec to pass through.
    @Test fun rawFramesAreAskedForOnlyWhenTheDeviceWasFoundToNeedThem() {
        assertTrue("if (spdif.isNotEmpty() && spdifRaw) opt(\"audiotrack-raw-passthrough\", \"yes\")" in src)
        assertTrue("?: options.spdifRaw" in src)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("spdifRaw = passthrough.raw," in session)
        assertTrue("the failure memory is kept apart for each way of sending",
            "AudioPassthrough.outputKey(context, passthrough.raw)" in session)
    }

    @Test fun aPassthroughFailureIsRememberedForTheSoundOutput() {
        assertTrue("passthroughMemory.remember(codec)" in body("private fun passthroughFailed("))
        assertTrue("the codecs tried are those that have not failed on this output",
            "options.spdif.filter { !passthroughMemory.failed(it) }" in src)
    }

    @Test fun thePassthroughReloadGoesThroughTheListener() {
        val b = body("private fun passthroughFailed(")
        val asked = b.indexOf("onPassthroughFailed")
        val played = b.indexOf("play(")
        assertTrue("the listener is asked first, the player reopens only if it declines", asked >= 0 && (played < 0 || asked < played))
    }

    // mpv keeps aid/sid for later files: a load that left either unset opened on the last
    // file's numbers. Both go in on every load (see loadTrackOptions).
    @Test fun everyLoadSetsBothTracks() {
        val b = body("private fun loadPending()")
        assertTrue("loadPending sets aid and sid from loadTrackOptions", Regex("""\n\s*for \(\(name, value\) in MpvTracks\.loadTrackOptions\(""").containsMatchIn(b))
        assertTrue("before the loadfile", b.indexOf("loadTrackOptions(") < b.indexOf("\"loadfile\""))
    }

    @Test fun theFrameRateGateIsResetOnStartFile() {
        assertTrue("START_FILE resets the gate", "frameRateGate.fileStarted()" in body("MPVLib.MpvEvent.MPV_EVENT_START_FILE ->"))
        val b = body("private fun loadPending()")
        assertTrue("the load is told to the gate only after the pending-URL check", b.indexOf("pendingUrl ?: return") in 0 until b.indexOf("frameRateGate.loadRequested()"))
    }
}
