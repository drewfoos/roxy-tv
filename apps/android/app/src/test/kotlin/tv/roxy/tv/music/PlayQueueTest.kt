package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.MusicTrack
import kotlin.random.Random

/**
 * The queue's rules, the web's (apps/web/src/music/queue.test.ts) case for case: the phone
 * and the browser must not differ in what a queue does.
 */
class PlayQueueTest {
    private fun songs(vararg ids: String) = ids.map { MusicTrack(id = it, title = it) }
    private fun ids(q: PlayQueue) = q.entries.joinToString("") { it.track.id }
    private fun playing(q: PlayQueue) = q.current?.track?.id

    /**
     * A "random" that always answers 0, so that a shuffle is the same every run and is never
     * by chance the order it started from (with a seeded one, four songs once came out as
     * they went in): shuffled with it, b c d e is c d e b.
     */
    private val random = object : Random() {
        override fun nextBits(bitCount: Int) = 0
    }

    @Test fun startsAtTheChosenSongInOrder() {
        val q = PlayQueue.start(songs("a", "b", "c"), 1)
        assertEquals("abc" to "b", ids(q) to playing(q))
        assertNull(q.unshuffled)
        assertEquals("a place past the end is the last song", "c", playing(PlayQueue.start(songs("a", "b", "c"), 9)))
        assertEquals(PlayQueue(), PlayQueue.start(emptyList(), 0))
    }

    @Test fun shuffledStillPlaysTheChosenSongFirstAndEverySongOnce() {
        val q = PlayQueue.start(songs("a", "b", "c", "d", "e"), 2, shuffle = true, random = random)
        assertEquals("c" to 0, playing(q) to q.index)
        assertEquals("abcde", ids(q).toList().sorted().joinToString(""))
        assertEquals("the order from before is kept for turning shuffle off", "abcde", q.unshuffled!!.joinToString("") { it.track.id })
    }

    @Test fun shuffleOnMidQueueLeavesWhatWasPlayedAndMixesWhatIsToCome() {
        val q = PlayQueue.start(songs("a", "b", "c", "d", "e"), 1)
        val on = q.shuffle(true, random)
        assertEquals("ab", ids(on).take(2))
        assertEquals("cde", ids(on).drop(2).toList().sorted().joinToString(""))
        assertEquals(1, on.index)
        // Moved on by two songs, then shuffle off: the old order, on the song that plays.
        val later = on.at(3)
        val off = later.shuffle(false)
        assertEquals("abcde", ids(off))
        assertEquals(playing(later), playing(off))
        assertNull(off.unshuffled)
        // Turning it on twice, or off when it is off, changes nothing.
        assertSame(on, on.shuffle(true))
        assertSame(q, q.shuffle(false))
    }

    @Test fun shuffleOffAfterTheQueueWasEditedKeepsTheOrderAsItIs() {
        val on = PlayQueue.start(songs("a", "b", "c"), 0).shuffle(true, random)
        // One was added and one removed while shuffled: the two lists still fit, so the order goes back.
        val edited = on.playLast(songs("x")).removeAt(1).queue
        val back = edited.shuffle(false)
        assertNull(back.unshuffled)
        assertEquals("what was added goes to the end of the order from before", "x", ids(back).last().toString())
        // Songs added while shuffled go to the end of the order from before, so it can still be put back.
        val five = PlayQueue.start(songs("a", "b", "c", "d", "e"), 0).shuffle(true, random)
        assertEquals("(the shuffle did change the order)", "acdeb", ids(five))
        assertEquals("abcdex", ids(five.playLast(songs("x")).shuffle(false)))
        assertEquals("abcdex", ids(five.playNext(songs("x")).shuffle(false)))
        // The lists disagree: nothing is reordered.
        val longer = on.copy(unshuffled = on.unshuffled!! + QueueEntry(99, songs("zz").single()))
        assertEquals(ids(on), ids(longer.shuffle(false)))
        assertNull(longer.shuffle(false).unshuffled)
    }

    @Test fun knowsWhatFollows() {
        val q = PlayQueue.start(songs("a", "b", "c"), 0)
        assertEquals(1, q.nextIndex(Repeat.Off, auto = true))
        val last = q.at(2)
        assertNull("the end", last.nextIndex(Repeat.Off, auto = true))
        assertEquals(0, last.nextIndex(Repeat.All, auto = true))
        assertEquals("the same again, by itself", 2, last.nextIndex(Repeat.One, auto = true))
        assertEquals("Next pressed: on, around the end", 0, last.nextIndex(Repeat.One, auto = false))
        assertEquals(1, q.nextIndex(Repeat.One, auto = false))
        assertNull(PlayQueue().nextIndex(Repeat.All, auto = true))
    }

    @Test fun knowsWhatCameBefore() {
        val q = PlayQueue.start(songs("a", "b", "c"), 1)
        assertEquals(0, q.previousIndex(Repeat.Off))
        val first = q.at(0)
        assertNull(first.previousIndex(Repeat.Off))
        assertNull("repeat-one does not wrap", first.previousIndex(Repeat.One))
        assertEquals(2, first.previousIndex(Repeat.All))
        assertNull(PlayQueue().previousIndex(Repeat.All))
    }

    @Test fun playNextGoesRightAfterTheSongPlayingAndAddToQueueAtTheEnd() {
        val q = PlayQueue.start(songs("a", "b", "c"), 1)
        assertEquals("abxyc", ids(q.playNext(songs("x", "y"))))
        assertEquals(1, q.playNext(songs("x")).index)
        assertEquals("abcx", ids(q.playLast(songs("x"))))
        // Into an empty queue: they are the queue.
        assertEquals("x" to "x", ids(PlayQueue().playNext(songs("x"))) to playing(PlayQueue().playNext(songs("x"))))
        assertEquals(0, PlayQueue().playLast(songs("x", "y")).index)
        assertSame(q, q.playNext(emptyList()))
    }

    // The owner, 2026-12-20: "Play next" on a song that was in the queue already put it in twice. A song the queue
    // holds is moved, and keeps its key (its row is not made anew). The web's queue.test.ts, case for case.
    @Test fun playNextAndAddToQueueMoveASongTheQueueHoldsInsteadOfAddingItTwice() {
        val q = PlayQueue.start(songs("a", "b", "c", "d", "e"), 1)
        val d = q.entries[3]
        val next = q.playNext(songs("d"))
        assertEquals("abdce", ids(next))
        assertEquals(d, next.entries[2])
        assertEquals(1, next.index)
        assertEquals("abdec", ids(q.playLast(songs("c"))))
        // A song played already: it leaves its place behind, and the one that plays is still the one that plays.
        val played = q.playNext(songs("a"))
        assertEquals("bacde" to "b", ids(played) to playing(played))
        // The song that plays stays where it is: nothing to do.
        assertSame(q, q.playNext(songs("b")))
        assertSame(q, q.playLast(songs("b")))
        // Some held, some new, the one that plays among them: in the order handed, each once.
        assertEquals("abexcd", ids(q.playNext(songs("e", "x", "b", "x"))))
        assertEquals("bcdexa", ids(q.playLast(songs("x", "x", "a"))))
        // In a queue that holds a song twice (a playlist can) the one still to come moves.
        val twice = PlayQueue.start(songs("a", "b", "c", "a"), 1)
        assertEquals("abac", ids(twice.playNext(songs("a"))))
        assertEquals(twice.entries[3], twice.playNext(songs("a")).entries[2])
        // Into an empty queue each once too.
        assertEquals("xy", ids(PlayQueue().playNext(songs("x", "y", "x"))))
        // What the player is told: the moved entries' old places, then the block's place and size.
        val told = q.added(songs("e", "x", "a"), next = true)
        assertEquals(listOf(0, 4), told.moved)
        assertEquals(1 to 3, told.at to told.size)
        assertEquals("bexacd", ids(told.queue))
    }

    @Test fun aSongMovedWhileShuffledKeepsItsPlaceInTheOrderFromBefore() {
        var q = PlayQueue.start(songs("a", "b", "c", "d"), 0).shuffle(true, random)
        val before = q.unshuffled!!.map { it.track.id }
        q = q.playNext(listOf(q.entries[3].track))
        assertEquals(before, q.unshuffled!!.map { it.track.id })
        assertEquals(4, q.entries.size)
        q = q.playNext(songs("x"))
        assertEquals(before + "x", q.unshuffled!!.map { it.track.id })
        assertEquals("abcdx", ids(q.shuffle(false)))
    }

    @Test fun removesASongWithoutLosingItsPlace() {
        val q = PlayQueue.start(songs("a", "b", "c", "d"), 2)
        val before = q.removeAt(0)
        assertEquals("bcd" to "c", ids(before.queue) to playing(before.queue))
        assertFalse(before.changed)
        val after = q.removeAt(3)
        assertEquals("c", playing(after.queue))
        assertFalse(after.changed)
        // The one playing: the song after it takes its place.
        val current = q.removeAt(2)
        assertEquals("d", playing(current.queue))
        assertTrue("the player must load another song", current.changed)
        // The last one playing: the one before it.
        assertEquals("c", playing(q.at(3).removeAt(3).queue))
        // The only one: nothing is left.
        val none = PlayQueue.start(songs("a"), 0).removeAt(0)
        assertEquals(emptyList<QueueEntry>() to -1, none.queue.entries to none.queue.index)
        assertTrue(none.changed)
        assertSame(q, q.removeAt(9).queue)
    }

    @Test fun aSongTakenOutWhileShuffledIsGoneFromTheOrderFromBeforeToo() {
        val on = PlayQueue.start(songs("a", "b", "c", "d"), 0).shuffle(true, random)
        val gone = on.entries[2]
        val left = on.removeAt(2).queue
        assertFalse(left.unshuffled!!.any { it.key == gone.key })
        assertEquals("and turning shuffle off still puts the rest back", 3, left.shuffle(false).entries.size)
        assertNull(left.shuffle(false).unshuffled)
    }

    // Each entry has a name of its own that stays with it: a song can be in the queue twice.
    @Test fun everyEntryHasAKeyOfItsOwnThatStaysWithIt() {
        val q = PlayQueue.start(songs("a", "a", "b"), 0)
        assertEquals("the same song twice is two entries", 3, q.entries.map { it.key }.toSet().size)
        val more = q.playNext(songs("x")).playLast(songs("y"))
        assertEquals(5, more.entries.map { it.key }.toSet().size)
        val first = more.entries[0].key
        assertEquals("moved, it is still itself", first, more.move(0, 3).entries[3].key)
        // Taking one copy out leaves the others, each still itself.
        val keys = more.entries.map { it.key }
        assertEquals(keys - keys[1], more.removeAt(1).queue.entries.map { it.key })
        assertTrue("a key is not given twice, also after one was taken out", more.removeAt(4).queue.playLast(songs("z")).entries.last().key !in keys)
        // Nor after the queue was emptied: a row made for the old entry must not be taken for the new one.
        val one = PlayQueue.start(songs("a"), 0)
        assertTrue(one.removeAt(0).queue.playLast(songs("b")).entries.single().key != one.entries.single().key)
    }

    @Test fun turningShuffleOffFindsTheSameCopyOfASongThatIsInTheQueueTwice() {
        val q = PlayQueue.start(songs("a", "b", "a", "c"), 2) // on the second "a"
        val on = q.shuffle(true, random)
        assertEquals("not the first copy, with what lay between to be played again", 2, on.shuffle(false).index)
    }

    @Test fun movingASongKeepsTheSongPlayingTheSongPlaying() {
        val q = PlayQueue.start(songs("a", "b", "c", "d"), 1)
        assertEquals("acdb" to "b", ids(q.move(1, 3)) to playing(q.move(1, 3)))
        assertEquals("bacd" to "b", ids(q.move(0, 1)) to playing(q.move(0, 1)))
        assertEquals("dabc" to "b", ids(q.move(3, 0)) to playing(q.move(3, 0)))
        assertEquals("abdc" to "b", ids(q.move(3, 2)) to playing(q.move(3, 2)))
    }

    @Test fun movingDoesNothingForAPlaceThatIsNotThereAndForgetsTheOrderFromBeforeShuffle() {
        val q = PlayQueue.start(songs("a", "b", "c"), 0)
        assertSame(q, q.move(0, 0))
        assertSame(q, q.move(0, 5))
        assertSame(q, q.move(-1, 1))
        val on = q.shuffle(true, random)
        assertNull("an order made by hand is the order", on.move(1, 2).unshuffled)
    }

    // ---- a queue put back from earlier, with its songs as the server has them now

    private fun found(vararg ids: String) = ids.associateWith { MusicTrack(id = it, title = it, favorite = true) }

    @Test fun aSongThatIsGoneIsLeftOutAndTheOthersAreWhatTheServerSaysOfThemNow() {
        val q = PlayQueue.start(songs("a", "b", "c", "d"), 2)
        val now = q.refreshed(found("a", "c", "d"))
        assertEquals("acd" to "c", ids(now.queue) to playing(now.queue))
        assertFalse("still on the song it stood on", now.moved)
        assertTrue("a heart given on another device is there", now.queue.entries.all { it.track.favorite })
        assertEquals("and every entry is still itself", listOf(1L, 3L, 4L), now.queue.entries.map { it.key })
    }

    @Test fun whenTheSongItStoodOnIsGoneTheQueueStandsOnItsFirst() {
        val now = PlayQueue.start(songs("a", "b", "c"), 1).refreshed(found("a", "c"))
        assertEquals("ac" to "a", ids(now.queue) to playing(now.queue))
        assertTrue("the place in the old song is no place in this one", now.moved)
    }

    @Test fun aQueueWithASongInItTwiceStaysOnTheCopyItWasOn() {
        val now = PlayQueue.start(songs("a", "b", "a", "c"), 2).refreshed(found("a", "c"))
        assertEquals("aac" to 1, ids(now.queue) to now.queue.index)
        assertFalse(now.moved)
    }

    @Test fun theOrderFromBeforeShuffleLosesTheGoneSongsTooSoItCanStillBePutBack() {
        val on = PlayQueue.start(songs("a", "b", "c", "d", "e"), 0).shuffle(true, random)
        val now = on.refreshed(found("a", "c", "d", "e")).queue
        assertEquals("abcde".filter { it != 'b' }, now.unshuffled!!.joinToString("") { it.track.id })
        assertEquals("acde", ids(now.shuffle(false)))
    }

    @Test fun aQueueWhoseSongsAreAllGoneIsNoQueue() {
        val q = PlayQueue.start(songs("a", "b"), 1)
        val now = q.refreshed(emptyMap())
        assertEquals(emptyList<QueueEntry>() to -1, now.queue.entries to now.queue.index)
        assertTrue(now.queue.playLast(songs("z")).entries.single().key !in q.entries.map { it.key })
    }

    @Test fun theRepeatButtonGoesThroughItsThreeModes() {
        assertEquals(listOf(Repeat.All, Repeat.One, Repeat.Off), listOf(Repeat.Off, Repeat.All, Repeat.One).map { it.next() })
    }

    // Room for autoplay's songs is made of songs already played, never of what is to come.
    @Test fun onlyPlayedSongsAreDropped() {
        val q = PlayQueue.start(songs("a", "b", "c", "d", "e"), 2)
        val two = q.dropPlayed(10)
        assertEquals("cde", ids(two))
        assertEquals("c", playing(two))
        assertEquals("bcde", ids(q.dropPlayed(1)))
        assertEquals(q, q.dropPlayed(0))
    }
}
