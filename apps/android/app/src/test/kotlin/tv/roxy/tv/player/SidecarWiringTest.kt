package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The player's side of the subtitle files beside a video needs a real libmpv to run, so
 * it is checked in the source (as MpvWiringTest does); what it decides is in SidecarsTest.
 */
class SidecarWiringTest {
    private val mpv = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
    private val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()

    /** The body that follows [name] in [src], by brace counting. */
    private fun body(src: String, name: String): String {
        val at = src.indexOf(name)
        assertTrue("$name found", at >= 0)
        val open = src.indexOf('{', at)
        var depth = 0
        for (i in open until src.length) {
            when (src[i]) { '{' -> depth++; '}' -> if (--depth == 0) return src.substring(open, i + 1) }
        }
        error("unbalanced $name")
    }

    // mpv drops added tracks with the file: a reconnect, another quality, the next episode
    // all come through here.
    @Test fun everyLoadedFileIsGivenItsSubtitleFiles() =
        assertTrue("the session's onFileLoaded adds them", "addSidecars()" in body(session, "override fun onFileLoaded()"))

    @Test fun theyAreAddedWithoutBeingShownAndNeverOnTheMainThread() {
        val adder = body(mpv, "fun sidecarAdder(")
        assertTrue("sub-add with the flags that do not select", """arrayOf("sub-add", sidecarSource(f.source, streamUrl, inHeader), sidecarFlags(f.forced), f.title, f.lang)""" in adder)
        assertTrue("a file is not added twice to one load", "mine.containsValue(f.streamIndex)" in adder)
        assertTrue("nor to a file loaded since", "addedSubs !== mine" in adder)
        val add = body(session, "private fun addSidecars()")
        assertTrue("sub-add waits for the file: off the main thread", "withContext(Dispatchers.IO) { add() }" in add)
    }

    @Test fun aNewLoadForgetsTheLastFilesAddedTracks() =
        assertTrue("addedSubs = java.util.concurrent.ConcurrentHashMap()" in body(mpv, "private fun loadPending()"))

    // The media token must not reach the log: the URL given to mpv is never printed.
    @Test fun theSubtitleUrlIsNotLogged() {
        val adder = body(mpv, "fun sidecarAdder(")
        val logged = adder.lines().filter { "Timber." in it }
        assertTrue("it logs", logged.isNotEmpty())
        assertFalse("no source in a log line: $logged", logged.any { "source" in it || "streamUrl" in it })
    }

    // destroy() runs on another thread: mpv must not go away under a sub-add.
    @Test fun mpvIsNotDestroyedUnderAnAdd() {
        val destroy = body(mpv, "fun destroy()")
        assertTrue("synchronized(subAddLock) { runCatching { m.destroy() }" in destroy)
        assertTrue("synchronized(subAddLock)" in body(mpv, "fun sidecarAdder("))
    }

    // Kodi #31289: an MP4's own text subtitles reach mpv only as the server's copy, so the
    // file's track is never selected (and never read back and forth through the stream);
    // everything else names the file's track (SidecarsTest has the rules).
    @Test fun anMp4sOwnTextSubtitlesReachMpvOnlyAsTheServersCopy() {
        val load = body(mpv, "private fun loadPending()")
        assertTrue("each load takes the item's copies: the file itself, streamed", "copies = SubtitleCopies.forLoad(url, pendingTranscode, subtitleCopies)" in load)
        assertTrue("and opens on none for them", "MpvTracks.loadTrackOptions(copies.loadSid(pendingSid), pendingAid)" in load)
        assertTrue("with the copies of this load", load.indexOf("copies = SubtitleCopies.forLoad(") < load.indexOf("copies.loadSid("))
        assertTrue("a track chosen before the load waits for its copy", "wantedCopy = pendingSid?.takeIf { it in copies }" in load)
        val set = body(mpv, "fun setSubtitleTrack(")
        assertTrue("a choice of the file's track gives mpv its copy", "val sid = c.sidFor(id, addedSubs)" in set)
        assertTrue("mpv's sid is set from that", "if (sid <= 0) mpv.setPropertyString(\"sid\", \"no\") else mpv.setPropertyInt(\"sid\", sid)" in set)
        assertEquals("nowhere else is mpv's sid set", 2, Regex("""setProperty\w+\("sid"""").findAll(mpv).count())
        assertTrue("what shows is the file's track", "copies.shown(id, addedSubs)" in body(mpv, "fun currentTrackId("))
        assertTrue("and is saved by its number", "copies.numberOf(currentTrackId(\"sub\"))" in body(mpv, "fun currentStreamIndex("))
        assertTrue("the menu lists it once", "copies.listed(mpvTracks(), addedSubs)" in body(mpv, "fun tracks()"))
        val adder = body(mpv, "fun sidecarAdder(")
        assertTrue("copies only for a load that reads them", "files.filter { it.copyOf == null || it.copyOf in copied }" in adder)
        assertTrue("one that could not be added is noted", "if (ids.isEmpty()) f.copyOf?.let { failed += it }" in adder)
        val add = body(session, "private fun addSidecars()")
        assertTrue("the session adds them with the files beside it", "player.sidecarAdder(files + itemCopies)" in add)
        assertTrue("and then shows the track waiting for its copy", add.indexOf("player.copiesAdded()") in add.indexOf("if (destroyed || player.destroyed || !added) return@launch") until add.indexOf("if (choices == trackChoices)"))
        assertTrue("a copy not added: the file's track after all", "copies = copies.without(failed)" in body(mpv, "fun copiesAdded()"))
        val prepare = body(session, "private fun prepareAndPlay(")
        assertTrue("each item starts with none", "player.subtitleCopies = emptyMap()" in prepare)
        assertTrue("a streamed one has its MP4's", "itemCopies = streamCopies(app.api.baseUrl, sourceId, subs, itemContainer)" in prepare &&
            "player.subtitleCopies = SubtitleCopies.of(itemCopies)" in prepare)
        assertEquals("only there (a download reads its own file)", 1, Regex("""itemCopies = streamCopies\(""").findAll(session).count())
    }

    // A switch of the audio re-runs the subtitle policy: with the same rule for added files.
    @Test fun theAudioSwitchUsesTheSameRuleForAddedFiles() {
        assertTrue("policySubtitle(all, lang)" in body(mpv, "fun setAudioTrack("))
        assertTrue("policyTakesSidecar(" in body(mpv, "private fun policySubtitle("))
    }
}
