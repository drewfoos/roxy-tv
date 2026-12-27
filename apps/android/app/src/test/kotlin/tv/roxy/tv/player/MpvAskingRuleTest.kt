package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Who may ask mpv something and wait for its answer: a short list of places, none of them
 * on the main thread (MainThreadMpvCallsTest counts what the main thread really does; this
 * keeps the list short, so a new read is thought about). Everything else reads what mpv
 * last reported (MpvMirror) and tells mpv through the calls' thread (MpvCalls).
 */
class MpvAskingRuleTest {
    private val dir = File("src/main/kotlin/tv/roxy/tv/player")
    private val player = File(dir, "MpvPlayer.kt").readText()

    /** The member function of the player that holds the text at [at]. */
    private fun functionAt(at: Int): String {
        val before = player.substring(0, at)
        return Regex("""\n    (?:(?:private|internal|override) )*fun (\w+)\(""").findAll(before).last().groupValues[1]
    }

    @Test fun onlyTheseAskMpvAndWait() {
        val askers = Regex("""mpv\.now\b|\.commandNow\(|\bnow\.(?:string|int|double|bool)\(""").findAll(player).map { functionAt(it.range.first) }.toSet()
        assertEquals(setOf(
            "readStats", "snapshot",   // the stats overlay: a thread of the session's that may wait
            "readLoaded", "readEndBytes", "readShape", // mpv's own event thread: a file has loaded, has run out, its picture is known
            "trackAsked",               // the calls' thread, right after a track was set
            "openAhead",                // the calls' thread, right after a stream was opened beside the one that plays
            "sidecarAdder", "subtitleIdsNow", // the thread that adds subtitle files (it waits for the network anyway)
            "destroy",                  // the calls' thread, at the player's end
        ), askers)
    }

    @Test fun thePlayerHoldsTheLibraryOnlyThroughItsCalls() {
        // The library's class is named for its constants and its making, never called.
        val uses = Regex("""MPVLib\.(\w+)""").findAll(player).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("create", "MpvFormat", "MpvEvent", "MpvLogLevel", "EventObserver", "LogObserver"), uses)
        assertTrue("made into the calls at once", "MpvCalls(MPVLib.create(context.applicationContext) ?: error(\"MPVLib.create returned null\"), said)" in player)
        val others = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" && "MPVLib" in it.readText() }.map { it.name }.toSet()
        assertEquals("nothing else touches the library", setOf("MpvPlayer.kt", "MpvCalls.kt"), others)
    }

    @Test fun theGettersReadWhatMpvReported() {
        for (line in listOf(
            "private fun str(p: String) = if (destroyed) null else said.string(p)",
            "private fun int(p: String) = if (destroyed) null else said.long(p)?.toInt()",
            "private fun dbl(p: String) = if (destroyed) null else said.double(p)",
            "private fun bool(p: String) = if (destroyed) null else said.bool(p)",
        )) assertTrue(line, line in player)
        // Every name read that way is one mpv is asked to report (or a part of its track list).
        val observed = Regex(""""([a-z][a-z0-9/-]+)" to (?:FLAG|WHOLE|NUMBER|TEXT)""").findAll(player).map { it.groupValues[1] }.toSet() + "track-list"
        val read = Regex("""(?<![.\w])(?:str|int|dbl|bool)\("([^"$]+)"\)""").findAll(player).map { it.groupValues[1] }.toSet()
        val unknown = read.filter { it !in observed && !it.startsWith("track-list/") && !it.startsWith("current-tracks/") }
        assertEquals("read from the mirror but not observed", emptyList<String>(), unknown)
        assertTrue("some are read", read.size > 15)
    }

    @Test fun theSessionAsksOnlyOffTheMainThread() {
        val session = File(dir, "PlayerSession.kt").readText()
        assertEquals("the stats overlay's reads, once, on a thread that may wait", listOf("withContext(Dispatchers.IO) { runCatching { player.readStats() }"),
            session.lines().filter { "player.readStats()" in it }.map { it.trim().substringAfter("val read = ").substringBefore(".getOrNull()") })
        assertTrue("adding subtitle files", "withContext(Dispatchers.IO) { add() }" in session)
        for (f in dir.listFiles()!!.filter { it.extension == "kt" && it.name !in setOf("MpvPlayer.kt", "MpvCalls.kt") })
            assertTrue("${f.name} does not reach for mpv itself", !Regex("""\.now\.(string|int|double|bool)\(|commandNow\(""").containsMatchIn(f.readText()))
    }
}
