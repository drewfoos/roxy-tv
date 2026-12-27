package tv.roxy.tv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kodi audit K16 (player 1): a file that ends before its header says (cut short) was taken
 * for a dropped connection: twelve reopens over two minutes, each ending at once at the same
 * byte, "Lost connection", "Can't reach Roxy", then "keeps failing", and never the end of
 * the episode. Kodi decides the end by bytes. The numbers are the reproduction's: a 600 s
 * file cut to 55%, mpv at its end 6,559 bytes short of the stream's length.
 */
class CutFileEndTest {
    @Test fun aStreamReadToItsLastBytesHasEnded() {
        assertFalse("the file's own end", PlayerSession.droppedStream(329.7, 600.0, fromDisk = false, bytes = 67_507_336L to 67_513_895L))
        assertTrue("dropped far from its end", PlayerSession.droppedStream(329.7, 600.0, fromDisk = false, bytes = 40_000_000L to 67_513_895L))
        assertTrue("not known (a conversion has no length): by its time, as before", PlayerSession.droppedStream(329.7, 600.0, fromDisk = false, bytes = null))
        assertTrue(PlayerSession.droppedStream(329.7, 600.0, fromDisk = false, bytes = 67_000_000L to 0L))
        // Measured 2026-12-27: a seek answered with 404, its 86 bytes of words taken for the file.
        assertTrue("the length of the server's refusal", PlayerSession.droppedStream(127.3, 150.0, fromDisk = false, bytes = 11_789_526L to 86L))
        assertTrue("with next to nothing read", PlayerSession.droppedStream(1.3, 150.0, fromDisk = false, bytes = 40_000L to 86L))
        assertFalse("near its time's end: the end anyway", PlayerSession.droppedStream(595.0, 600.0, fromDisk = false, bytes = 1L to 67_513_895L))
    }

    @Test fun theEndIsTakenThereAndCountsAsWatched() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val eof = session.substring(session.indexOf("private fun handleEof()")).substringBefore("\n    }\n")
        assertTrue("by bytes, and by the server's playable length", "droppedStream(pos, playableSec ?: dur, fromDisk, bytes)" in eof)
        assertTrue("mpv's own counts", "val bytes = player.streamBytes()" in eof)
        assertTrue("its end from then on", "cutEnd = pos" in eof)
        assertTrue("watched", "if (cut) itemId?.let { markWatched(it) }" in eof)
        assertTrue("the next-episode wait looks for that end", "private fun stillAtEnd(): Boolean = stillAtEnd(player.timePosSeconds(), endOfFile())" in session)
        val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        // Asked of mpv where the file runs out, on mpv's own thread: the main thread, which decides, asks mpv nothing.
        assertTrue("mpv.now.double(\"stream-pos\")" in mpv && "mpv.now.double(\"stream-end\")" in mpv)
        assertTrue("read when the file runs out, before the main thread hears of it",
            "\"eof-reached\" -> { ended = value; if (value) { readEndBytes(); postOfFile { listener?.onEofReached() } } }" in mpv)
        assertTrue("fun streamBytes(): Pair<Long, Long>? = if (destroyed) null else endBytes" in mpv)
    }
}
