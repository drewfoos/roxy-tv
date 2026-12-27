package tv.roxy.tv.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack
import java.io.File

/** What a profile searched the music for on this phone: the latest first, each once, a dozen kept, a file a profile. */
class RecentSearchesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun wordsSearchedAgainMoveUpAndAreKeptOnce() {
        var r = RecentSearch()
        for (w in listOf("ready or not", "zenzenzense", "  Ready   or NOT ", "", "dream lantern")) r = r.searched(w)
        assertEquals(listOf("dream lantern", "Ready or NOT", "zenzenzense"), r.words)
    }

    @Test fun aDozenOfEachAreKept() {
        var r = RecentSearch()
        for (i in 1..20) r = r.searched("w$i").opened(RecentItem("track", "t$i", "Song $i"))
        assertEquals(RecentSearch.KEPT, r.words.size)
        assertEquals("w20", r.words.first())
        assertEquals(RecentSearch.KEPT, r.opened.size)
        assertEquals("t20", r.opened.first().id)
    }

    @Test fun somethingOpenedAgainMovesUpAndOneOfAnotherKindIsAnother() {
        val r = RecentSearch()
            .opened(RecentItem("album", "x", "Album X"))
            .opened(RecentItem("artist", "x", "Artist X"))
            .opened(RecentItem("album", "x", "Album X, renamed"))
        assertEquals(listOf("album:x", "artist:x"), r.opened.map { it.kind + ":" + it.id })
        assertEquals("Album X, renamed", r.opened.first().title)
        assertEquals(listOf("artist:x"), r.withoutItem(RecentItem("album", "x", "")).opened.map { it.kind + ":" + it.id })
        assertTrue(r.withoutItem(RecentItem("album", "x", "")).withoutItem(RecentItem("artist", "x", "")).searched("").isEmpty)
    }

    @Test fun eachProfileHasItsOwnAndAFileThatCannotBeReadIsNone() {
        val store = RecentSearches(folder.root)
        store.write("p-1", RecentSearch().searched("one"))
        store.write("p-2", RecentSearch().searched("two"))
        assertEquals(listOf("one"), store.read("p-1").words)
        assertEquals(listOf("two"), store.read("p-2").words)
        assertEquals(RecentSearch(), store.read("p-3"))
        assertEquals(RecentSearch(), store.read(null))
        File(folder.root, "p-1.json").writeText("{not json")
        assertEquals(RecentSearch(), store.read("p-1"))
        // A profile's id is never a way out of the folder.
        val inside = File(folder.root, "sub").apply { mkdirs() }
        RecentSearches(inside).write("../escape", RecentSearch().searched("x"))
        assertTrue("kept inside its folder", File(inside, "escape.json").exists())
        assertTrue("and nowhere above it", !File(folder.root, "escape.json").exists())
    }

    // ---- what was opened counts once it was had (Drew 2026-12-27)

    private val now = MutableStateFlow(NowPlaying())
    private var profile: String? = "p-1"
    private val files by lazy { RecentSearches(folder.root) }
    private val searched by lazy { SearchedMusic(files, now, { profile }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), io = Dispatchers.Unconfined) }
    private fun song(id: String) = RecentItem("track", id, "Song $id")
    /** The player as it is after a press on the song: it is the player's, and is being fetched. */
    private fun press(id: String) {
        now.value = NowPlaying(track = MusicTrack(id = id), loading = true, index = 0, count = 1)
        searched.opened(song(id))
    }
    private fun sounds(id: String) { now.value = NowPlaying(track = MusicTrack(id = id), playing = true, index = 0, count = 1) }
    private fun order() = searched.recent(profile).value.opened.map { it.id }.also { assertEquals("and so on the phone", it, files.read(profile).opened.map { o -> o.id }) }
    private fun had(vararg items: RecentItem) = files.write(profile, items.reversed().fold(RecentSearch()) { r, i -> r.opened(i) })

    @Test fun aSongPressedMovesUpWhenItSoundsNotBefore() {
        had(song("a"), song("b"), song("c"))
        press("c")
        assertEquals("it is only being fetched", listOf("a", "b", "c"), order())
        now.value = NowPlaying(track = MusicTrack(id = "c"), index = 0, count = 1) // the server is away: it waits, or is paused
        assertEquals(listOf("a", "b", "c"), order())
        sounds("c")
        assertEquals(listOf("c", "a", "b"), order())
    }

    @Test fun aSongThatNeverPlayedLeavesTheListAsItWas() {
        had(song("a"), song("b"), song("c"))
        press("c")
        sounds("d") // the player went on without it
        sounds("c") // and it comes by later, in a list of something else
        assertEquals(listOf("a", "b", "c"), order())
        press("b")
        now.value = NowPlaying() // the music was put away while it was still being fetched
        sounds("b")
        assertEquals(listOf("a", "b", "c"), order())
    }

    @Test fun ofTwoPressedTheOneThatPlaysMovesUp() {
        had(song("a"), song("b"), song("c"))
        press("b"); press("c")
        sounds("c")
        assertEquals(listOf("c", "a", "b"), order())
    }

    @Test fun anAlbumMovesUpWhenItsPageIsThere() {
        val album = RecentItem("album", "x", "Album X"); val artist = RecentItem("artist", "x", "Artist X")
        had(song("a"), album, artist)
        searched.opened(album)
        assertEquals("the page is only being read", listOf("a", "x", "x"), order())
        searched.shown("artist", "x"); searched.shown("album", "y")
        assertEquals("another page than the one it opened", listOf("track", "album", "artist"), searched.recent(profile).value.opened.map { it.kind })
        searched.shown("album", "x")
        assertEquals(listOf("album", "track", "artist"), searched.recent(profile).value.opened.map { it.kind })
        searched.opened(artist)
        press("a") // its page never came, and something else was pressed
        searched.shown("artist", "x")
        assertEquals(listOf("album", "track", "artist"), searched.recent(profile).value.opened.map { it.kind })
    }

    @Test fun whatIsOpenedIsTheProfilesThatOpenedIt() {
        val album = RecentItem("album", "x", "Album X")
        searched.opened(album)
        profile = "p-2"
        searched.shown("album", "x")
        assertEquals(emptyList<String>(), order())
        profile = "p-1"
        assertEquals(emptyList<String>(), order())
        press("a"); sounds("a")
        profile = "p-2"
        press("b"); sounds("b")
        assertEquals(listOf("b"), order())
        profile = "p-1"
        assertEquals(listOf("a"), order())
    }

    /** A search made while the file is still being read was written over what the file held, and all of it was lost. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aSearchMadeBeforeTheFileIsReadIsAddedToWhatItHolds() {
        files.write("p-1", RecentSearch().searched("old").opened(song("a")))
        val disk = TestCoroutineScheduler()
        val s = SearchedMusic(files, now, { "p-1" }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), io = StandardTestDispatcher(disk))
        s.change { it.searched("one") }
        s.change { it.searched("two") }
        assertEquals("nothing is changed before it is read", RecentSearch(), s.recent("p-1").value)
        disk.advanceUntilIdle()
        assertEquals(listOf("two", "one", "old"), s.recent("p-1").value.words)
        assertEquals(s.recent("p-1").value, files.read("p-1"))
        assertEquals(listOf("a"), files.read("p-1").opened.map { it.id })
    }
}
