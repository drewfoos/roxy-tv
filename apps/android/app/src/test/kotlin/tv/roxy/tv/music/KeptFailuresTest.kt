package tv.roxy.tv.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack
import java.io.File
import java.io.IOException

/**
 * A song that cannot be kept on the phone says so (error audit 2026-12-20, PM-4): it failed
 * with a log line only, its reason ("HTTP 401", "ENOSPC") kept and never shown, nothing to
 * try again with, and no look at the room on the phone before a fetch (a full phone kept
 * half a song beside the index).
 */
class KeptFailuresTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, size: Long = 1_000) = MusicTrack(id = id, title = "Song $id", size = size)
    private val told = ArrayList<List<KeptSong>>()
    private var room = Long.MAX_VALUE
    private var fetch: suspend (MusicTrack, File) -> Unit = { t, to -> to.writeText("x".repeat(t.size.toInt())) }
    private val kept by lazy {
        KeptSongs(folder.root, scope, fetch = { t, to, _ -> fetch(t, to) }, io = Dispatchers.Unconfined, room = { room }, couldNotKeep = { told += it })
    }
    private fun parts() = folder.root.list()!!.filter { it.endsWith(".part") }

    @Test fun aFullPhoneIsSaidAndLeavesNoHalfASong() {
        fetch = { _, to -> to.writeText("x".repeat(400)); throw IOException("write failed: ENOSPC (No space left on device)") }
        kept.keep(listOf(song("a")))
        val s = kept.index.value.songs.getValue("a")
        assertEquals(KeptState.Failed, s.state)
        assertEquals("No room on this phone.", s.why)
        assertTrue("what there was of it is given back", parts().isEmpty())
        assertEquals("said once", listOf(listOf("a")), told.map { l -> l.map { it.track.id } })
        assertEquals("Couldn't keep \"Song a\". No room on this phone.", keptFailedWords(told.single()))
    }

    @Test fun withoutRoomForItASongIsNotBegun() {
        var asked = 0
        fetch = { _, to -> asked++; to.writeText("x".repeat(1_000)) }
        room = KEEP_FREE_BYTES + 999
        kept.keep(listOf(song("a")))
        assertEquals("not fetched at all", 0, asked)
        assertEquals("No room on this phone.", kept.index.value.songs.getValue("a").why)
        room = KEEP_FREE_BYTES + 1_000
        kept.retry("a")
        assertEquals(1, asked)
        assertEquals(KeptState.Kept, kept.index.value.songs.getValue("a").state)
    }

    @Test fun aPassThatFailsForManySongsSaysItOnce() {
        fetch = { _, _ -> throw Refused(401) }
        kept.keep(listOf(song("a"), song("b"), song("c")), "album:al1")
        assertEquals("one notice for the pass, not one a song", 1, told.size)
        assertEquals("Couldn't keep 3 songs. This phone was signed out of Roxy.", keptFailedWords(told.single()))
        assertTrue(kept.index.value.songs.values.all { it.why == "This phone was signed out of Roxy." })
    }

    @Test fun eachReasonInAPersonsWords() {
        assertEquals("It is no longer in the library.", keptWhy(Refused(404)))
        assertEquals("Roxy had a problem sending it.", keptWhy(Refused(502)))
        assertEquals("Roxy would not send it.", keptWhy(Refused(403)))
        assertEquals("It came incomplete.", keptWhy(NotACopy("short")))
        assertEquals("Roxy could not be reached.", keptWhy(java.net.ConnectException("Failed to connect to /10.0.2.2:18240")))
        assertFalse(listOf(Refused(500), IOException("x")).any { "HTTP" in keptWhy(it) })
    }
}
