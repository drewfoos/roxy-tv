package tv.roxy.tv.ui.phone.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.MusicActions
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.phone.PhoneTheme
import java.io.IOException

/**
 * The menus of the music's side (the web's: apps/web/src/music/Menus.tsx): what a song's
 * menu offers and does, the menu of an album, an artist and a playlist, adding to a
 * playlist and making one, a radio, and the words said in passing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2600dp-port-xxhdpi")
class MenusTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun song(id: String, album: String? = "al1") = MusicTrack(id = id, title = "Song $id", artist = "Kite", artistId = "ar2", albumId = album, durationMs = 200_000)
    private val a = song("a")
    private val three = listOf(song("a"), song("b"), song("c"))

    private val did = ArrayList<String>()
    private fun ids(list: List<MusicTrack>) = list.joinToString("") { it.id }
    private val hands = PlayerHands(
        play = { list, i, of -> did += "play " + ids(list) + " from " + i + " of " + (of?.let { it.kind + ":" + it.id } ?: "nothing") },
        shuffle = { list, of -> did += "shuffle " + ids(list) + " of " + (of?.let { it.kind + ":" + it.id } ?: "nothing") },
        playNext = { did += "next " + ids(it) }, playLast = { did += "last " + ids(it) },
        gaveWay = { videos }, starts = { started },
    )
    /** How many times something was started from elsewhere (MusicPlayer.starts). */
    private var started = 0
    /** The videos opened so far: each takes the sound (MusicPlayer.gaveWay). */
    private var videos = 0
    private val sheet = SheetHost()
    private val names = NameHost()
    private val toast = ToastHost()
    private val go = MusicGo(album = { did += "go album $it" }, artist = { did += "go artist $it" })

    /** The server: two playlists, a radio of three songs; [fails] makes a call of that name fail. */
    private var fails = setOf<String>()
    private var radioSongs = three
    private val server = object : MusicActions {
        override suspend fun playlists(): List<MusicPlaylist> {
            if ("playlists" in fails) throw IOException("no route")
            return listOf(MusicPlaylist(id = "pl2", name = "Late drives", trackCount = 12), MusicPlaylist(id = "pl1", name = "Mornings", trackCount = 1))
        }
        override suspend fun createPlaylist(name: String, trackIds: List<String>): MusicPlaylist {
            if ("create" in fails) throw ApiException(400, "You have as many playlists as a profile can have.", "too_many_playlists")
            did += "create $name with " + trackIds.joinToString("")
            return MusicPlaylist(id = "new", name = name, trackCount = trackIds.size)
        }
        override suspend fun addToPlaylist(id: String, trackIds: List<String>): MusicPlaylist {
            if ("add" in fails) throw IOException("no route")
            did += "add " + trackIds.joinToString("") + " to $id"
            return MusicPlaylist(id = id, name = "Late drives")
        }
        override suspend fun renamePlaylist(id: String, name: String): MusicPlaylist {
            if ("rename" in fails) throw ApiException(400, "A playlist needs a name.", null)
            did += "rename $id to $name"
            return MusicPlaylist(id = id, name = name)
        }
        override suspend fun deletePlaylist(id: String) {
            if ("delete" in fails) throw IOException("no route")
            did += "delete $id"
        }
        override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>): MusicPlaylist {
            if ("remove" in fails) throw IOException("no route")
            did += "remove " + entryIds.joinToString(",") + " from $id"
            return MusicPlaylist(id = id, name = "Late drives")
        }
        override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> {
            if ("radio" in fails) throw IOException("no route")
            did += "radio of ${of.kind}:${of.id} x$limit"
            return radioSongs
        }
    }
    private val menus = MusicMenus(hands, sheet, names, toast, go, server, scope)

    private fun SheetAsk.labels() = entries.map { it.label }
    private fun SheetAsk.choose(label: String) = entries.first { it.label == label }.onSelect()
    private fun said() = toast.said?.second

    // ---- a song's menu

    @Test fun aSongsMenuOffersTheWebsEntriesInItsOrder() {
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist…", "Start radio", "Go to artist", "Go to album"), menus.song(a).labels())
        assertEquals("a song with no album has none to go to", listOf("Play next", "Add to queue", "Add to playlist…", "Start radio", "Go to artist"), menus.song(song("x", album = null)).labels())
        assertEquals("the place's own come last", "Remove from the queue", menus.song(a, listOf(SheetEntry("Remove from the queue") {})).labels().last())
        assertEquals(listOf("Song a", "Kite"), menus.song(a).let { listOf(it.title, it.subtitle) })
    }

    @Test fun playNextAndAddToQueueDoItAndSaySo() {
        menus.song(a).choose("Play next")
        assertEquals(listOf("next a") to "Playing next", did.toList() to said())
        menus.song(a).choose("Add to queue")
        assertEquals(listOf("next a", "last a") to "Added to the queue", did.toList() to said())
    }

    @Test fun aLikeIsSaidAddedOnlyOnceSavedAndNotSavedWhenItWasNot() {
        // The shell says what the hearts could not save (SaysWhatWasNotSaved): here, the same toast.
        var saving: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var refuse = false
        val hearts = tv.roxy.tv.music.Hearts(
            scope,
            save = { _, _, _ -> saving?.await(); if (refuse) throw IOException("Failed to connect to /10.0.2.2:18240") },
            notSaved = { kind, on, e -> toast.show(tv.roxy.tv.data.notSavedWords(tv.roxy.tv.music.heartNotSaved(kind, on), e)) },
        )
        val liking = MusicMenus(hands, sheet, names, toast, go, server, scope, hearts = hearts)
        // Saved: said once the server has it, not before (error audit 2026-12-20, PM-1).
        saving = kotlinx.coroutines.CompletableDeferred()
        liking.song(a).choose("Like")
        assertTrue("the heart shows at once", hearts.isOn("track", "a", false))
        assertNull("nothing said while it is being saved", said())
        saving!!.complete(Unit)
        assertEquals("Added to your liked songs", said())

        // Not saved: the heart goes back, and that is what is said: never "Added".
        saving = null
        refuse = true
        liking.song(song("b")).choose("Like")
        assertFalse(hearts.isOn("track", "b", false))
        assertEquals("Couldn't add it to your liked songs. Roxy can't be reached right now.", said())
        assertFalse("no address on screen", said()!!.contains("10.0.2.2"))
    }

    @Test fun goToLeadsToTheSongsArtistAndAlbum() {
        menus.song(a).choose("Go to artist")
        menus.song(a).choose("Go to album")
        assertEquals(listOf("go artist ar2", "go album al1"), did)
    }

    @Test fun aRadioTakesTheQueuesPlaceAndSaysHowLongItIs() {
        menus.song(a).choose("Start radio")
        assertEquals(listOf("radio of track:a x50", "play abc from 0 of nothing"), did)
        assertEquals("Radio started: 3 songs", said())
    }

    @Test fun songsThatComeAfterAVideoWasOpenedDoNotStartOverIt() {
        // On a slow line: a radio is asked for, nothing comes, an episode is started; then the songs are there.
        val line = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : MusicActions by server {
            override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> { line.await(); return three }
        }
        val waiting = MusicMenus(hands, sheet, names, toast, go, slow, scope)
        waiting.song(a).choose("Start radio")
        val tile = waiting.songsOf("Morning light", "Kite", PlayedFrom.album("al1"), play = true) { line.await(); three }
        for (entry in listOf("Play", "Shuffle", "Add to queue")) tile.choose(entry)
        videos++
        line.complete(Unit)
        assertEquals("the video plays on: only what starts nothing was done", listOf("last abc"), did)
        assertEquals("3 songs added to the queue", said())

        // And asked for with the video there already: a song that starts takes its place, as it always has.
        did.clear()
        menus.song(a).choose("Start radio")
        assertEquals(listOf("radio of track:a x50", "play abc from 0 of nothing"), did)
    }

    @Test fun aRadioThatWasNotStartedSaysSo() {
        val line = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : MusicActions by server {
            override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> { line.await(); return three }
        }
        MusicMenus(hands, sheet, names, toast, go, slow, scope).song(a).choose("Start radio")
        videos++
        line.complete(Unit)
        assertEquals(emptyList<String>() to "The music was not started: a video plays", did.toList() to said())
    }

    @Test fun anEmptyRadioOrOneThatCouldNotBeMadeLeavesTheQueueAsItIs() {
        radioSongs = emptyList()
        menus.song(a).choose("Start radio")
        assertEquals(listOf("radio of track:a x50") to null, did.toList() to said())
        fails = setOf("radio")
        menus.song(a).choose("Start radio")
        assertEquals(listOf("radio of track:a x50") to "The radio could not be made", did.toList() to said())
    }

    // ---- the newest press is the one that plays (Drew 2026-12-27, on a slow connection)

    /** A server on a slow line: what is asked comes when its [answers] is completed. */
    private val answers = HashMap<String, kotlinx.coroutines.CompletableDeferred<List<MusicTrack>>>()
    private fun answer(of: String) = answers.getOrPut(of) { kotlinx.coroutines.CompletableDeferred() }
    private val slowly = object : MusicActions by server {
        override suspend fun radio(of: RadioOf, limit: Int) = answer("radio " + of.id).await()
        override suspend fun tracksByIds(ids: List<String>) = answer("song " + ids.single()).await()
    }

    @Test fun songsThatComeAfterAnotherWasPressedDoNotTakeItsPlace() {
        val m = MusicMenus(hands, sheet, names, toast, go, slowly, scope)
        m.radio(RadioOf("artist", "ar1"))
        started++ // a song on a page is pressed, and plays
        answer("radio ar1").complete(three)
        assertEquals(emptyList<String>() to null, did.toList() to said())
        // Of two asked for, the last one plays, whichever comes first; the other's failure is nobody's concern.
        m.playAgain("a"); m.playAgain("b")
        answer("song b").complete(listOf(song("b")))
        answer("song a").completeExceptionally(IOException("no route"))
        assertEquals(listOf("play b from 0 of nothing") to null, did.toList() to said())
        did.clear()
        m.playAgain("c"); m.radio(RadioOf("artist", "ar2"))
        answer("song c").complete(listOf(song("c")))
        assertEquals("the radio is what is wanted now", emptyList<String>(), did)
        answer("radio ar2").complete(three)
        assertEquals(listOf("play abc from 0 of nothing"), did)
    }

    @Test fun aSongKnownByItsIdPlaysAsTheServerHasItAndWhatIsInTheWayIsSaid() {
        val had = ArrayList<String>()
        val m = MusicMenus(hands, sheet, names, toast, go, slowly, scope)
        m.playAgain("a") { had += "a" }
        assertEquals("nothing yet", emptyList<String>() to emptyList<String>(), did.toList() to had.toList())
        answer("song a").complete(listOf(song("a")))
        assertEquals(listOf("play a from 0 of nothing") to listOf("a"), did.toList() to had.toList())
        // Gone from the library.
        m.playAgain("b") { had += "b" }
        answer("song b").complete(emptyList())
        assertEquals("That song is not in the library any more", said())
        // The connection: said as that, not as a song that is not on this phone.
        m.playAgain("c") { had += "c" }
        answer("song c").completeExceptionally(java.net.SocketTimeoutException())
        assertEquals(tv.roxy.tv.api.SLOW_WORDS, said())
        m.playAgain("d") { had += "d" }
        answer("song d").completeExceptionally(IOException("Failed to connect to /10.0.2.2:18240"))
        assertEquals(tv.roxy.tv.api.AWAY_WORDS, said())
        // The server known to be away: said at once, and it is not asked.
        MusicMenus(hands, sheet, names, toast, go, slowly, scope, away = { true }).playAgain("e") { had += "e" }
        assertEquals("That song is not on this phone", said())
        assertNull("asked for all the same", answers["song e"])
        assertEquals("none of them began", listOf("play a from 0 of nothing") to listOf("a"), did.toList() to had.toList())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aWaitThatLastsIsSaidUntilItIsOver() {
        val clock = kotlinx.coroutines.test.TestCoroutineScheduler()
        val m = MusicMenus(hands, sheet, names, toast, go, slowly, CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.test.StandardTestDispatcher(clock)))
        fun after(ms: Long) { clock.advanceTimeBy(ms); clock.runCurrent() }
        m.playAgain("a")
        after(SAID_AFTER_MS - 50)
        assertNull("an answer that comes soon says it itself", said())
        after(100)
        assertEquals("Loading the song…", said())
        after(20_000)
        assertEquals("for as long as it lasts", "Loading the song…" to true, said() to toast.held)
        answer("song a").complete(listOf(song("a")))
        after(1)
        assertEquals(listOf("play a from 0 of nothing") to null, did.toList() to said())
        // Pressed again on another: the first one's end is not the second one's.
        m.playAgain("x"); after(1_000); m.playAgain("y"); after(1_000)
        answer("song x").completeExceptionally(IOException("no route")); after(1)
        assertEquals("Loading the song…", said())
        answer("song y").complete(listOf(song("y"))); after(1)
        assertEquals("play y from 0 of nothing" to null, did.last() to said())
        // What is said meanwhile, or held (an update coming down), stays.
        m.playAgain("b")
        after(1_000)
        toast.show("Added to the queue")
        answer("song b").complete(listOf(song("b")))
        after(1)
        assertEquals("Added to the queue", said())
        toast.hold("Downloading the update")
        m.playAgain("c")
        after(1_000)
        assertEquals("Downloading the update", said())
        answer("song c").complete(listOf(song("c")))
        after(1)
        assertEquals("Downloading the update" to true, said() to toast.held)
    }

    // ---- adding to a playlist, and making one

    @Test fun addToPlaylistOffersANewOneFirstAndThenTheProfilesInTheServersOrder() {
        menus.song(a).choose("Add to playlist…")
        val pick = sheet.ask!!
        assertEquals("Add to playlist", pick.title)
        assertEquals(listOf("New playlist", "Late drives", "Mornings"), pick.labels())
        assertEquals("each says what it holds", listOf(null, "12 songs", "1 song"), pick.entries.map { it.detail })
    }

    @Test fun choosingAPlaylistAddsTheSongAndSaysSo() {
        menus.song(a).choose("Add to playlist…")
        sheet.ask!!.choose("Late drives")
        assertEquals(listOf("add a to pl2") to "Added 1 song to Late drives", did.toList() to said())
    }

    @Test fun whatCouldNotBeAddedOrReadIsSaid() {
        fails = setOf("add")
        menus.song(a).choose("Add to playlist…")
        sheet.ask!!.choose("Late drives")
        assertEquals("Could not add to Late drives", said())
        sheet.close()
        fails = setOf("playlists")
        menus.song(a).choose("Add to playlist…")
        assertNull("no list to pick from", sheet.ask)
        assertEquals("That could not be read from the server", said())
    }

    // The menu went, the page showed for a moment, and the list came up: three pictures for one press.
    @Test fun theMenuStaysUntilTheListOfPlaylistsIsThere() {
        val ask = menus.song(a)
        val opens = ask.entries.filter { it.opens }.map { it.label }
        assertEquals("only what is read from the server first", listOf("Add to playlist…"), opens)
        assertEquals(listOf("Add to playlist…"), menus.songsOf("Late drives", null, PlayedFrom.playlist("pl2"), play = true) { listOf(a) }.entries.filter { it.opens }.map { it.label })
        val slow = SheetHost()
        slow.show(SheetAsk("Song", null, listOf(SheetEntry("Later", opens = true) {}, SheetEntry("Now") {})))
        val menu = slow.ask
        slow.choose(menu!!.entries[0])
        assertEquals("up until another takes its place", menu, slow.ask)
        slow.choose(menu.entries[1])
        assertNull(slow.ask)
        // The list could not be read: the menu goes and what happened is said.
        fails = setOf("playlists")
        sheet.show(ask)
        sheet.choose(ask.entries.first { it.opens })
        assertNull(sheet.ask)
        assertEquals("That could not be read from the server", said())
    }

    @Test fun aMenuClosedWhileThePlaylistsAreReadStaysClosed() {
        val line = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : MusicActions by server {
            override suspend fun playlists(): List<MusicPlaylist> { line.await(); return server.playlists() }
        }
        val waiting = MusicMenus(hands, sheet, names, toast, go, slow, scope)
        fun press() { sheet.show(waiting.song(a)); sheet.choose(sheet.ask!!.entries.first { it.opens }) }
        press()
        assertEquals("up while they are read", "Song a", sheet.ask?.title)
        sheet.close()
        // Another menu, opened meanwhile, is not taken away either.
        press()
        val other = SheetAsk("Another song", null, listOf(SheetEntry("Play next") {}))
        sheet.show(other)
        line.complete(Unit)
        assertEquals("the menu that is up stays", other, sheet.ask)
        sheet.close()

        val again = kotlinx.coroutines.CompletableDeferred<Unit>()
        val later = object : MusicActions by server {
            override suspend fun playlists(): List<MusicPlaylist> { again.await(); return server.playlists() }
        }
        sheet.show(MusicMenus(hands, sheet, names, toast, go, later, scope).song(a))
        sheet.choose(sheet.ask!!.entries.first { it.opens })
        sheet.close()
        again.complete(Unit)
        assertNull("closed: nothing comes up over the page", sheet.ask)
    }

    @Test fun aNewPlaylistIsNamedAndMadeWithTheSongInIt() {
        menus.song(a).choose("Add to playlist…")
        sheet.ask!!.choose("New playlist")
        val ask = names.ask
        assertNotNull(ask)
        assertEquals(listOf("New playlist", "Create", ""), listOf(ask!!.title, ask.action, ask.initial))
        kotlinx.coroutines.runBlocking { ask.submit("Morning walks") }
        assertEquals(listOf("create Morning walks with a") to "Added 1 song to Morning walks", did.toList() to said())
    }

    // ---- a playlist's own: renamed, deleted, a song taken out, made on its tab, the queue saved as one

    private val drives = MusicPlaylist(id = "pl2", name = "Late drives", trackCount = 2)

    @Test fun aPlaylistIsRenamedThroughTheWindowThatAsksForANameWithItsOwnInIt() {
        val own = menus.playlistOwn(drives, changed = { did += "read again" }, gone = { did += "gone" })
        assertEquals(listOf("Rename", "Delete"), own.map { it.label })
        own.first().onSelect()
        assertEquals(listOf("Rename the playlist", "Rename", "Late drives"), names.ask!!.let { listOf(it.title, it.action, it.initial) })
        kotlinx.coroutines.runBlocking { names.ask!!.submit("Night drives") }
        assertEquals(listOf("rename pl2 to Night drives", "read again"), did)
    }

    @Test fun deletingAPlaylistAsksOnceMoreAndKeepItKeepsIt() {
        val own = menus.playlistOwn(drives, changed = { did += "read again" }, gone = { did += "gone" })
        own.last().onSelect()
        val sure = sheet.ask!!
        assertEquals(listOf("Delete Late drives?", "Its songs stay in the library."), listOf(sure.title, sure.subtitle))
        assertEquals("the one that keeps lies last, where Delete lay under the finger", listOf("Delete it for good", "Keep it"), sure.labels())
        assertEquals(listOf(true, false), sure.entries.map { it.danger })
        assertEquals("nothing is deleted by asking", emptyList<String>(), did)
        sure.choose("Keep it")
        assertEquals(emptyList<String>(), did)
        sure.choose("Delete it for good")
        assertEquals("deleted, its page is left", listOf("delete pl2", "gone"), did)
    }

    @Test fun aPlaylistThatCouldNotBeDeletedIsStillThereAndThatIsSaid() {
        fails = setOf("delete")
        menus.playlistOwn(drives, changed = {}, gone = { did += "gone" }).last().onSelect()
        sheet.ask!!.choose("Delete it for good")
        assertEquals(emptyList<String>() to "The playlist could not be deleted", did.toList() to said())
    }

    @Test fun aSongTakenOutOfAPlaylistIsGoneAtOnceAndBackIfTheServerSaysNo() {
        val steps = ArrayList<String>()
        val out = menus.takeOut("pl2", 32, removed = { steps += "gone from the page" }, back = { steps += "back" }, changed = { steps += "read again" })
        assertEquals("Remove from this playlist" to true, out.label to out.danger)
        out.onSelect()
        assertEquals(listOf("gone from the page", "read again") to listOf("remove 32 from pl2"), steps.toList() to did.toList())
        steps.clear()
        fails = setOf("remove")
        out.onSelect()
        assertEquals(listOf("gone from the page", "back") to "That change was not saved", steps.toList() to said())
    }

    @Test fun aNewPlaylistIsMadeEmptyFromThePlaylistsTabAndTheQueueIsSavedAsOne() {
        menus.newPlaylist(changed = { did += "read again" })
        assertEquals(listOf("New playlist", "Create"), names.ask!!.let { listOf(it.title, it.action) })
        kotlinx.coroutines.runBlocking { names.ask!!.submit("Mornings") }
        assertEquals(listOf("create Mornings with ", "read again") to "Made Mornings", did.toList() to said())
        did.clear()
        names.close()
        menus.saveQueue(three)
        assertEquals(listOf("Save the queue as a playlist", "Save"), names.ask!!.let { listOf(it.title, it.action) })
        kotlinx.coroutines.runBlocking { names.ask!!.submit("Tonight") }
        assertEquals(listOf("create Tonight with abc") to "Saved as Tonight", did.toList() to said())
        names.close()
        menus.saveQueue(emptyList())
        assertNull("an empty queue is nothing to save", names.ask)
    }

    @Test fun whatTakesSomethingAwayIsNotPressedByThePressThatOpenedTheSheet() {
        assertEquals(listOf(false, false, true), listOf(0L, SHEET_ARMS_AFTER_MS - 1, SHEET_ARMS_AFTER_MS).map { pressCounts(second = true, sinceShownMs = it) })
        assertEquals("anything else is pressed at once", true, pressCounts(second = false, sinceShownMs = 0))
        // The question a playlist's Delete asks is such a second press; a row's "Remove" is asked once and is not.
        menus.playlistOwn(drives, changed = {}, gone = {}).last().onSelect()
        assertEquals(listOf(true, false), sheet.ask!!.entries.map { it.second })
        assertEquals(false, menus.takeOut("pl2", 1, {}, {}, {}).second)
        var clock = 1_000L
        compose.mainClock.autoAdvance = false
        sheet.show(SheetAsk("Delete Late drives?", null, listOf(SheetEntry("Delete it for good", danger = true, second = true) { did += "deleted" }, SheetEntry("Keep it") { did += "kept" })))
        compose.setContent { PhoneTheme { SheetLayer(sheet, now = { clock }) } }
        compose.mainClock.advanceTimeBy(100)
        clock += 200 // the second press of a double press
        compose.onNode(hasText("Delete it for good")).performClick()
        assertEquals("a double press deleted", emptyList<String>(), did)
        assertNotNull("and the question is still there", sheet.ask)
        clock += SHEET_ARMS_AFTER_MS
        compose.onNode(hasText("Delete it for good")).performClick()
        assertEquals(listOf("deleted"), did)
    }

    private fun playlistPage(songs: List<MusicTrack>, left: ArrayList<String> = ArrayList()) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMenus provides menus, LocalPlayer provides hands) {
                PhoneTheme { MusicPlaylistBody(Read.Ready(tv.roxy.tv.api.PlaylistDetail(drives, songs)), bottomInset = 0.dp, onBack = { left += "left" }, onRetry = { did += "read again" }) }
            }
        }
        compose.mainClock.advanceTimeBy(200)
    }

    @Test fun aPlaylistsRowTakesItsSongOutAndTheRowGoesAtOnce() {
        playlistPage(listOf(song("a").copy(entryId = 31), song("b").copy(entryId = 32)))
        compose.onNode(hasTestTag("song-more") and hasContentDescription("More for Song b")).performClick()
        assertEquals("Remove from this playlist", sheet.ask!!.labels().last())
        sheet.ask!!.choose("Remove from this playlist")
        drawn()
        compose.onAllNodes(hasTestTag("song-more")).assertCountEquals(1)
        compose.onAllNodes(hasText("Song b")).assertCountEquals(0)
        assertEquals(listOf("remove 32 from pl2", "read again"), did)
    }

    @Test fun aSongThatCouldNotBeTakenOutIsBackOnThePage() {
        fails = setOf("remove")
        playlistPage(listOf(song("a").copy(entryId = 31), song("b").copy(entryId = 32)))
        compose.onNode(hasTestTag("song-more") and hasContentDescription("More for Song b")).performClick()
        sheet.ask!!.choose("Remove from this playlist")
        drawn()
        compose.onAllNodes(hasTestTag("song-more")).assertCountEquals(2)
        assertEquals("That change was not saved", said())
    }

    @Test fun aPlaylistWithNoSongCanStillBeRenamedAndDeletedFromItsMenu() {
        val left = ArrayList<String>()
        playlistPage(emptyList(), left)
        compose.onNodeWithTag("page-more").performClick()
        assertEquals(listOf("Rename", "Delete"), sheet.ask!!.labels())
        sheet.ask!!.choose("Rename")
        assertEquals("Late drives", names.ask?.initial)
        names.close()
        compose.onNodeWithTag("page-more").performClick()
        sheet.ask!!.choose("Delete")
        sheet.ask!!.choose("Delete it for good")
        assertEquals(listOf("delete pl2") to listOf("left"), did.toList() to left.toList())
    }

    @Test fun aPlaylistsRenameAndDeleteAreAtTheEndOfItsMenuNotARowOfTheirOwn() {
        val left = ArrayList<String>()
        playlistPage(listOf(song("a").copy(entryId = 31), song("b").copy(entryId = 32)), left)
        compose.onAllNodes(hasText("Rename")).assertCountEquals(0)
        compose.onAllNodes(hasText("Delete")).assertCountEquals(0)
        compose.onNodeWithTag("page-more").performClick()
        assertEquals(listOf("Rename", "Delete"), sheet.ask!!.labels().takeLast(2))
        assertEquals("the songs' own entries come first", "Play next", sheet.ask!!.labels().first())
        sheet.ask!!.choose("Delete")
        sheet.ask!!.choose("Delete it for good")
        assertEquals(listOf("delete pl2") to listOf("left"), did.toList() to left.toList())
    }

    @Test fun thePlaylistsTabMakesANewOneAndTheQueuesHeadSavesTheQueue() {
        compose.mainClock.autoAdvance = false
        val queue = PlayQueue.start(three, 0)
        compose.setContent {
            CompositionLocalProvider(LocalMenus provides menus) {
                PhoneTheme {
                    androidx.compose.foundation.layout.Column {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.height(900.dp)) { MusicPlaylistsBody(Read.Ready(PlaylistsData(liked = 0, playlists = emptyList())), bottomInset = 0.dp, onRetry = { did += "read again" }) }
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.height(900.dp)) { QueuePage(queue, NowPlaying(three[0], index = 0, count = 3), hands, onClose = {}) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("playlist-new").performClick()
        assertEquals("New playlist", names.ask?.title)
        names.close()
        compose.onNodeWithTag("queue-save").performClick()
        assertEquals("Save the queue as a playlist", names.ask?.title)
    }

    // ---- the menu of a thing made of songs

    @Test fun anAlbumsMenuOnItsPageHasNoPlayOfItsOwnAndATilesHas() {
        val page = menus.songsOf("Tidelands", "Mara Voss", PlayedFrom.album("al1"), play = false) { three }
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist…", "Start radio"), page.labels())
        val tile = menus.songsOf("Tidelands", "Mara Voss", PlayedFrom.album("al1"), play = true) { three }
        assertEquals(listOf("Play", "Shuffle", "Play next", "Add to queue", "Add to playlist…", "Start radio"), tile.labels())
        assertEquals("a radio is made of an album or an artist, not of a playlist", listOf("Play next", "Add to queue", "Add to playlist…"), menus.songsOf("Late drives", null, PlayedFrom.playlist("pl2"), play = false) { three }.labels())
    }

    @Test fun itsEntriesActOnAllItsSongsAndSayHowMany() {
        val tile = menus.songsOf("Tidelands", "Mara Voss", PlayedFrom.album("al1"), play = true) { three }
        tile.choose("Play")
        tile.choose("Shuffle")
        tile.choose("Play next")
        assertEquals("3 songs playing next", said())
        tile.choose("Add to queue")
        assertEquals("3 songs added to the queue", said())
        tile.choose("Start radio")
        assertEquals(listOf("play abc from 0 of album:al1", "shuffle abc of album:al1", "next abc", "last abc", "radio of album:al1 x50", "play abc from 0 of nothing"), did)
        tile.choose("Add to playlist…")
        sheet.ask!!.choose("Mornings")
        assertEquals("add abc to pl1" to "Added 3 songs to Mornings", did.last() to said())
    }

    @Test fun songsThatCouldNotBeReadAreSaidAndNothingIsDone() {
        val tile = menus.songsOf("Tidelands", null, PlayedFrom.album("al1"), play = true) { throw IOException("no route") }
        tile.choose("Play")
        tile.choose("Add to queue")
        assertEquals(emptyList<String>() to "That could not be read from the server", did.toList() to said())
        // An album with no song left: nothing to do, and nothing to say.
        toast.gone(toast.said!!.first)
        menus.songsOf("Tidelands", null, PlayedFrom.album("al1"), play = true) { emptyList() }.choose("Play next")
        assertEquals(emptyList<String>() to null, did.toList() to said())
    }

    // ---- on the pages

    private fun drawn(ms: Long = 100) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(ms)
    }

    @Test fun aSongsRowHasThreeDotsThatOpenItsMenuAndDoNotPlayIt() {
        compose.mainClock.autoAdvance = false
        val album = MusicAlbum(id = "al1", title = "Tidelands", artistId = "ar1", artist = "Mara Voss")
        compose.setContent { CompositionLocalProvider(LocalMenus provides menus, LocalPlayer provides hands) { PhoneTheme { MusicAlbumBody(Read.Ready(AlbumDetail(album, three)), bottomInset = 0.dp) } } }
        compose.mainClock.advanceTimeBy(200)
        compose.onAllNodes(hasTestTag("song-more")).assertCountEquals(3)
        compose.onNode(hasTestTag("song-more") and hasContentDescription("More for Song b")).performClick()
        assertEquals("Song b", sheet.ask?.title)
        assertEquals(emptyList<String>(), did)
        // The album's own three dots: its menu, with no Play of its own (the page has the buttons).
        compose.onNode(hasTestTag("page-more") and hasContentDescription("More for Tidelands")).performClick()
        assertEquals(listOf("Tidelands", "Mara Voss"), listOf(sheet.ask?.title, sheet.ask?.subtitle))
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist…", "Start radio"), sheet.ask!!.labels())
        sheet.ask!!.choose("Add to queue")
        assertEquals(listOf("last abc"), did)
    }

    @Test fun aQueueRowsMenuIsTheSongsWithTheQueuesOwnAtItsEndAndThePlayerHasTheSongsToo() {
        compose.mainClock.autoAdvance = false
        val queue = PlayQueue.start(three, 0)
        compose.setContent {
            CompositionLocalProvider(LocalMenus provides menus, LocalSheet provides sheet) { PhoneTheme { NowPlayingPage(NowPlaying(three[0], playing = true, index = 0, count = 3), hands, queue = queue, onClose = {}) } }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("now-playing-more").performClick()
        assertEquals(listOf("Play next", "Add to queue", "Add to playlist…", "Start radio", "Go to artist", "Go to album"), sheet.ask!!.labels())
        sheet.close()
        compose.onNodeWithTag("now-playing-queue").performClick()
        drawn()
        compose.onNode(hasTestTag("queue-more") and hasContentDescription("More for Song c")).performClick()
        assertEquals(
            listOf("Play next", "Add to queue", "Add to playlist…", "Start radio", "Go to artist", "Go to album", "Move to next", "Remove from the queue"),
            sheet.ask!!.labels(),
        )
    }

    @Test fun aPageDrawnWithNoMenusDrawsNoThreeDots() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { TrackCard(a) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("song-more")).assertCountEquals(0)
    }

    // ---- the sheet's count beside a name, the word said in passing, the window that asks for a name

    @Test fun aSheetsEntryCanSayWhatItHoldsBesideItsName() {
        compose.mainClock.autoAdvance = false
        sheet.show(SheetAsk("Add to playlist", null, listOf(SheetEntry("New playlist") {}, SheetEntry("Late drives", detail = "12 songs") {})))
        compose.setContent { PhoneTheme { SheetLayer(sheet) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasText("12 songs"), useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun aWordSaidInPassingGoesByItselfAndANewerOneTakesItsPlace() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { ToastLayer(toast, bottomInset = 0.dp) } }
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodes(hasTestTag("music-toast")).assertCountEquals(0)
        toast.show("Playing next")
        drawn()
        compose.onAllNodes(hasTestTag("music-toast") and hasText("Playing next")).assertCountEquals(1)
        drawn(1_500)
        toast.show("Added to the queue") // while the first is still up
        drawn()
        compose.onAllNodes(hasTestTag("music-toast")).assertCountEquals(1)
        compose.onAllNodes(hasTestTag("music-toast") and hasText("Added to the queue")).assertCountEquals(1)
        // The first one's time runs out: it does not take the second with it.
        drawn(1_200)
        compose.onAllNodes(hasTestTag("music-toast") and hasText("Added to the queue")).assertCountEquals(1)
        drawn(TOAST_SHOWN_MS)
        compose.onAllNodes(hasTestTag("music-toast")).assertCountEquals(0)
        assertNull(toast.said)
    }

    // Drew's phone, 2026-12-20: "<a long song's name> is in your library" with no Play beside it. The words were measured
    // first with no weight and took the whole width; the action was left none.
    // Measured with real text (the default graphics of the tests measure words as nothing).
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun aLongWordInPassingLeavesItsActionItsPlace() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { ToastLayer(toast, bottomInset = 0.dp) } }
        val action = compose.onNode(hasTestTag("music-toast-action"), useUnmergedTree = true)
        // How wide the action is beside a word that leaves it room.
        toast.show("Added", ToastAction("Play") {})
        drawn()
        val own = action.fetchSemanticsNode().size.width
        for (words in listOf("Summer Lights (Extended Night Mixes) is in your library", "Summer Lights (Extended Night Mixes) of a far longer name than any phone has room for on one line is in your library")) {
            toast.show(words, ToastAction("Play") {})
            drawn()
            action.assertIsDisplayed()
            action.assert(hasText("Play"))
            val shown = action.fetchSemanticsNode()
            assertEquals("the action keeps its whole width beside \"$words\"", own, shown.size.width)
            assertTrue("and stands inside the card (${shown.boundsInRoot})", shown.boundsInRoot.right <= compose.onNode(hasTestTag("music-toast")).fetchSemanticsNode().boundsInRoot.right + 0.5f)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun aShortWordInPassingStillHugsItsWords() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { ToastLayer(toast, bottomInset = 0.dp) } }
        toast.show("Added", ToastAction("Undo") {})
        drawn()
        val card = compose.onNode(hasTestTag("music-toast")).fetchSemanticsNode().size.width
        val screen = compose.onRoot().fetchSemanticsNode().size.width
        assertTrue("a short word is a small card ($card of $screen)", card < screen / 2)
        compose.onNode(hasTestTag("music-toast-action"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aWordsTimeRunningOutDoesNotTakeANewerWordWithIt() {
        toast.show("Playing next")
        val first = toast.said!!.first
        toast.show("Added to the queue")
        toast.gone(first)
        assertEquals("Added to the queue", said())
        toast.show("Added to the queue") // the same words again are another saying, with a time of its own
        val third = toast.said!!.first
        toast.gone(third - 1)
        assertEquals("Added to the queue", said())
        toast.gone(third)
        assertNull(said())
    }

    @Test fun aNameIsSentWithoutTheBlanksAroundItAndBlanksAloneAreNoName() {
        assertEquals("Morning walks", nameToSend("  Morning walks \n"))
        assertNull(nameToSend("   "))
        assertNull(nameToSend(""))
        assertEquals(NAME_MOST, nameToSend("x".repeat(500))!!.length)
    }

    private fun nameWindow(submit: suspend (String) -> Unit) {
        compose.mainClock.autoAdvance = false
        names.show(NameAsk("New playlist", "Create", submit = submit))
        compose.setContent { PhoneTheme { NameLayer(names, scope) } }
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun theWindowAsksForANameAndDoesItWhenOneIsTyped() {
        val made = ArrayList<String>()
        nameWindow { made += it }
        compose.onNodeWithTag("name-action").assertIsNotEnabled()
        compose.onNodeWithTag("name-field").performTextReplacement("   ")
        drawn()
        compose.onNodeWithTag("name-action").assertIsNotEnabled()
        compose.onNodeWithTag("name-field").performTextReplacement("  Morning walks ")
        drawn()
        compose.onNodeWithTag("name-action").performClick()
        drawn()
        assertEquals(listOf("Morning walks"), made)
        assertNull("done, it closes", names.ask)
    }

    @Test fun whatTheServerRefusesIsSaidInItsOwnWordsAndTheWindowStays() {
        nameWindow { throw ApiException(400, "You have as many playlists as a profile can have.", "too_many_playlists") }
        compose.onNodeWithTag("name-field").performTextReplacement("One more")
        drawn()
        compose.onNodeWithTag("name-action").performClick()
        drawn()
        compose.onNode(hasTestTag("name-refused") and hasText("You have as many playlists as a profile can have."), useUnmergedTree = true).assertExists()
        assertNotNull(names.ask)
        compose.onNodeWithTag("name-cancel").performClick()
        assertNull(names.ask)
    }
}
