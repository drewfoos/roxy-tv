package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.Chapter
import tv.roxy.tv.api.Item

/** A file's chapters as the player offers them: the web's rules (apps/web/src/player/chapters.test.ts), case for case. */
class ChaptersTest {
    private val four = Chapters.of(listOf(Chapter(0, "Prologue"), Chapter(90_000), Chapter(180_000, "Part A"), Chapter(700_000, "Part B")), 1400.0)
    private val late = Chapters.of(listOf(Chapter(10_000, "a"), Chapter(20_000, "b")), 60.0)

    @Test fun aChapterTheFileDoesNotNameIsNamedByItsPlace() {
        assertEquals(listOf("Prologue", "Chapter 2", "Part A", "Part B"), four.map { it.name })
        assertEquals(listOf(0.0, 90.0, 180.0, 700.0), four.map { it.startSec })
    }

    @Test fun noneAreOfferedWithoutThemWithOneOrWithOneLeftInTheFile() {
        assertTrue(Chapters.of(emptyList(), 1400.0).isEmpty())
        assertTrue(Chapters.of(null, 1400.0).isEmpty())
        assertTrue(Chapters.of(listOf(Chapter(0, "All")), 1400.0).isEmpty())
        assertTrue(Chapters.of(listOf(Chapter(0, "a"), Chapter(1_500_000, "b")), 1400.0).isEmpty())
        assertEquals("a length not known leaves none out", 2, Chapters.of(listOf(Chapter(0, "a"), Chapter(1_500_000, "b")), null).size)
    }

    @Test fun aTimeIsInItsChapterAFrameBeforeItsStartIncluded() {
        assertEquals(0, Chapters.at(four, 0.0))
        assertEquals(0, Chapters.at(four, 89.0))
        assertEquals("a seek to 90 that landed a frame early", 1, Chapters.at(four, 89.96))
        assertEquals(1, Chapters.at(four, 90.0))
        assertEquals(3, Chapters.at(four, 1399.0))
        assertEquals(-1, Chapters.at(late, 3.0))
    }

    @Test fun nextGoesToTheNextOneAndFromTheLastNowhere() {
        assertEquals(90.0, Chapters.step(four, 30.0, 1)!!.startSec, 0.0)
        assertEquals("not to where it already is", 180.0, Chapters.step(four, 89.96, 1)!!.startSec, 0.0)
        assertNull(Chapters.step(four, 800.0, 1))
    }

    @Test fun previousGoesBackToThisOnesStartAndInItsFirstSecondsToTheOneBefore() {
        assertEquals(180.0, Chapters.step(four, 200.0, -1)!!.startSec, 0.0)
        assertEquals(180.0, Chapters.step(four, 185.1, -1)!!.startSec, 0.0)
        assertEquals(90.0, Chapters.step(four, 184.0, -1)!!.startSec, 0.0)
        assertEquals(0.0, Chapters.step(four, 2.0, -1)!!.startSec, 0.0)
        assertNull(Chapters.step(late, 3.0, -1))
        assertEquals(10.0, Chapters.step(late, 3.0, 1)!!.startSec, 0.0)
    }

    // The play request reads the item and hands its file on as a source: the chapters go with it.
    @Test fun theItemsChaptersReachThePlayerWithItsFile() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val item = json.decodeFromString(Item.serializer(), """{"id":"e1","type":"episode","title":"E","mediaSources":[{"id":"s1","isPrimary":true,"durationMs":1400000,
            "chapters":[{"startMs":0,"title":"Prologue"},{"startMs":90000,"title":""}]}]}""")
        assertEquals(listOf(Chapter(0, "Prologue"), Chapter(90_000, "")), item.primarySource!!.asMediaSource().chapters)
        val before = json.decodeFromString(Item.serializer(), """{"id":"e1","type":"episode","title":"E","mediaSources":[{"id":"s1"}]}""")
        assertTrue("a server that sends none", before.primarySource!!.asMediaSource().chapters.isEmpty())
    }
}
