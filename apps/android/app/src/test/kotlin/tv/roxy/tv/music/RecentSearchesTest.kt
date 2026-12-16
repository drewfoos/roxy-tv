package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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
}
