package tv.roxy.tv.ui.phone.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.MusicActions
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptGroups
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptSongs
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.KeptWait
import tv.roxy.tv.music.Later
import tv.roxy.tv.music.Mark
import tv.roxy.tv.music.MarksLog
import tv.roxy.tv.music.keptReason
import tv.roxy.tv.music.marksSentWords
import tv.roxy.tv.music.sendMarks
import java.io.File
import java.io.IOException
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline

/**
 * What is made while the server cannot be reached (offline audit 2026-12-20, OA-3): a heart
 * and songs added to a playlist are kept on the phone and sent when it is back, not refused;
 * their words blame nobody (OA-6). And a song kept with a playlist says why it is on the
 * phone in its menu (OM-11).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MadeAwayTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private var network = false
    private val log by lazy { MarksLog(File(folder.root, "marks.json"), disk = { it.run() }) }
    private val later by lazy { Later(log, profile = { "p1" }, login = { "srv|drew" }, hasNetwork = { network }, playlists = { listOf(MusicPlaylist(id = "pl1", name = "Flight", trackCount = 3)) }, now = { 42 }) }

    // ---- hearts

    @Test fun aHeartPressedWithNoAnswerIsKeptAndStaysAsPressed() {
        val said = ArrayList<String>()
        val hearts = Hearts(scope, notSaved = { _, _, _ -> said += "not saved" }, later = { kind, id, on -> later.heart(kind, id, on); said += later.heartWords(kind, on); true }) { _, _, _ -> throw IOException("Can't reach Roxy") }
        hearts.toggle("track", "t1", loaded = false)
        assertTrue("it stays given: it was not refused", hearts.isOn("track", "t1", loaded = false))
        assertEquals(listOf("Liked on this phone. It goes to Roxy when the phone is connected again."), said)
        assertEquals(listOf(Mark(Mark.HEART, "track", "t1", on = true, at = 42, profile = "p1", login = "srv|drew")), log.all())
        // The app starts again on the plane: the heart is still shown as given.
        val again = Hearts(scope) { _, _, _ -> }
        again.pending(MarksLog(File(folder.root, "marks.json")).hearts("p1"))
        assertTrue(again.isOn("track", "t1", loaded = false))
    }

    @Test fun aHeartTheServerRefusedStillGoesBack() {
        val said = ArrayList<String>()
        val hearts = Hearts(scope, notSaved = { _, _, _ -> said += "not saved" }, later = { _, _, _ -> said += "later"; true }) { _, _, _ -> throw ApiException(500, "Something went wrong (reference ab12cd34)") }
        hearts.toggle("track", "t1", loaded = false)
        assertFalse(hearts.isOn("track", "t1", loaded = false))
        assertEquals("a refusal is not kept for later", listOf("not saved"), said)
    }

    @Test fun theLaterHeartReplacesTheEarlierAndATakenOneUndoesNoneLater() {
        later.heart("track", "t1", true)
        later.heart("track", "t1", false)
        assertEquals("one heart a thing: the phone's last word", mapOf("track:t1" to false), log.hearts("p1"))
        assertEquals("and only that one waits (the first would be sent, then undone)", 1, log.all().size)
        later.settled("track", "t1")
        assertTrue("the server took a newer one: nothing waits to undo it", log.all().isEmpty())
    }

    @Test fun whatWaitsIsSentInOrderAndStopsWhereTheServerIsAway() = runBlocking {
        later.heart("track", "t1", true)
        later.add("pl1", "Flight", listOf("t2", "t3"))
        later.heart("album", "al1", true)
        later.heart("track", "t2", true)
        val sent = ArrayList<String>()
        var away = false
        val first = sendMarks(log, later::mine, heart = { m -> if (m.id == "al1") throw IOException("no answer"); sent += "heart ${m.what}:${m.id}" }, add = { m -> sent += "add ${m.tracks} to ${m.id}" })
        assertEquals(listOf("heart track:t1", "add [t2, t3] to pl1"), sent)
        assertEquals("the album's waits for the next time, and what came after it is not sent before it", 2, log.all().size)
        assertEquals("1 heart and 1 playlist change made away sent to Roxy", marksSentWords(first))
        val refused = sendMarks(log, later::mine, heart = { throw ApiException(404, "gone") }, add = {})
        assertEquals("a refusal waits no more, and is said", 2, refused.refused.size)
        assertTrue(log.all().isEmpty())
        assertNull(marksSentWords(refused))
        assertFalse("another profile's waits for it", later.mine(Mark(Mark.HEART, "track", "t9", profile = "p2", login = "srv|drew")))
    }

    // ---- adding to a playlist

    private val toast = ToastHost()
    private val sheet = SheetHost()
    private val added = ArrayList<String>()
    private var serverAway = true
    private val server = object : MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> = if (serverAway) throw IOException("Can't reach Roxy") else listOf(MusicPlaylist(id = "pl1", name = "Flight"))
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = MusicPlaylist(id = "n", name = name)
        override suspend fun addToPlaylist(id: String, trackIds: List<String>): MusicPlaylist { if (serverAway) throw IOException("Can't reach Roxy"); added += "$trackIds to $id"; return MusicPlaylist(id = id) }
        override suspend fun renamePlaylist(id: String, name: String) = MusicPlaylist(id = id, name = name)
        override suspend fun deletePlaylist(id: String) = Unit
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>) = MusicPlaylist(id = id)
        override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> = emptyList()
    }
    private val song = MusicTrack(id = "t7", title = "Blue Hour", artist = "Kite")

    @Test fun addingToAPlaylistAwayIsKeptAndSaidWithoutBlamingTheServer() {
        val menus = MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), server, scope, later = later)
        menus.song(song).entries.first { it.label == "Add to playlist…" }.onSelect()
        val ask = sheet.ask!!
        assertEquals("the playlists on the phone", listOf("Flight"), ask.entries.map { it.label })
        assertTrue(ask.note!!, "connected again" in ask.note!!)
        ask.entries.first().onSelect()
        assertEquals(listOf("t7"), log.all().single().tracks)
        val words = toast.said!!.second
        assertEquals("Added 1 song to Flight on this phone. It goes to Roxy when the phone is connected again.", words)
        assertFalse(words, "server" in words.lowercase() || "could not" in words.lowercase())
        // With a network but the server away, it says so without blame either.
        network = true
        assertEquals("It goes to Roxy when Roxy can be reached.", tv.roxy.tv.music.whenSent(network))
    }

    @Test fun withoutTheLaterStoreItIsRefusedAsBefore() {
        val menus = MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), server, scope)
        menus.song(song).entries.first { it.label == "Add to playlist…" }.onSelect()
        assertNull(sheet.ask)
        assertTrue(log.all().isEmpty())
    }

    // ---- why a song is on the phone (OM-11)

    @Test fun aSongKeptWithAPlaylistSaysWhyAndCanBeKeptOnItsOwn() {
        val kept = KeptSongs(File(folder.root, "kept"), scope, fetch = { _, to, _ -> to.writeText("x") }, io = Dispatchers.Unconfined)
        val groups = KeptGroups(File(folder.root, "kept"), kept, scope, read = { null }, track = { null }, profile = { "p1" }, io = Dispatchers.Unconfined)
        groups.keep("playlist:pl1", "Flight", emptyList(), listOf(song))
        val menus = MusicMenus(PlayerHands(), sheet, NameHost(), toast, MusicGo(), server, scope, kept = kept, groups = groups)
        val ask = menus.song(song)
        assertEquals("On this phone with the playlist Flight.", ask.note)
        assertTrue("not \"Keep on the phone\", as if it were not there", "Keep on the phone" !in ask.entries.map { it.label })
        ask.entries.first { it.label == "Keep on its own too" }.onSelect()
        assertEquals(setOf("playlist:pl1", KEPT_ALONE), kept.index.value.songs["t7"]?.groups)
        assertEquals("On this phone, on its own and with the playlist Flight.", menus.song(song).note)
        assertEquals("an icon of its own", Icons.Outlined.DownloadForOffline, entryIcon(SheetEntry("Keep on its own too") {}))
    }

    @Test fun theReasonsInWords() {
        val names = mapOf("album:al1" to "Tidelands", "playlist:pl1" to "Flight")
        fun s(state: KeptState, vararg groups: String) = KeptSong(song, groups.toSet(), state, why = "Roxy could not be reached.")
        assertEquals("On this phone, on its own.", keptReason(s(KeptState.Kept, KEPT_ALONE), names))
        assertEquals("Coming to this phone with the album Tidelands and the playlist Flight.", keptReason(s(KeptState.Waiting, "playlist:pl1", "album:al1"), names))
        assertEquals("On this phone with your liked songs.", keptReason(s(KeptState.Kept, "liked:p1"), names))
        assertEquals("Couldn't be kept. Roxy could not be reached.", keptReason(s(KeptState.Failed, KEPT_ALONE), names))
    }

    // ---- with no network at all (OA-6)

    @Test fun keptSongsWaitForANetworkAndSaySo() {
        assertEquals("Keeping it on the phone when the phone is connected", keepingWords("it", KeptWait.Network))
        val idx = tv.roxy.tv.music.KeptIndex(mapOf("t7" to KeptSong(song, setOf(KEPT_ALONE), KeptState.Waiting)))
        assertTrue(keptSays(idx, KeptWait.Network), "1 more waits for a network connection" in keptSays(idx, KeptWait.Network))
        assertTrue("paused by hand is said as paused, not as being fetched (OM-6)", "1 more waits: paused" in keptSays(idx, null, paused = true))
        for (w in listOf(later.heartWords("track", true), later.addWords(2, "Flight"), later.pickWords())) assertFalse(w, "server" in w.lowercase())
        assertEquals("a heart pressed on the TV is the TV's", "Liked on this TV. It goes to Roxy when the TV is connected again.", tv.roxy.tv.music.heartKeptWords("track", true, hasNetwork = false, place = "TV"))
    }

    @Test fun aHeartTheServerTookIsWrittenOnTheKeptSong() {
        val kept = KeptSongs(File(folder.root, "kept2"), scope, fetch = { _, to, _ -> to.writeText("x") }, io = Dispatchers.Unconfined)
        kept.keep(listOf(song))
        kept.hearted("t7", true)
        assertTrue("so a page made of what is kept shows it after the app starts again away", kept.index.value.songs["t7"]!!.track.favorite)
        assertTrue(KeptSongs(File(folder.root, "kept2"), scope, fetch = { _, _, _ -> }, io = Dispatchers.Unconfined).index.value.songs["t7"]!!.track.favorite)
    }
}
