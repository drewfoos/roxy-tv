package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.MusicTrack
import java.io.File

/**
 * The queue kept between starts of the app: it comes back paused, where it stood, for the
 * profile whose it is.
 */
class KeptQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private val songs = listOf(MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss", art = "0a1b", durationMs = 200_000, loudness = -10.5), MusicTrack(id = "t2", title = "Zero", artist = "Kite", durationMs = 100_000), MusicTrack(id = "t3", title = "Lanterns", artist = "Kite"))

    private fun files() = QueueFiles(folder.root)

    private fun queue(at: Int = 0) = PlayQueue.start(songs, at)

    @Test fun theQueueComesBackWithItsSongsAndWhereThePlayerStood() {
        files().save("p-1", queue(), Repeat.All, 0)
        files().savePlace("p-1", QueuePlace(1, 42_000))
        val back = files().read("p-1")!!
        assertEquals("the songs as they were, with what the player needs of them", songs, back.queue.entries.map { it.track })
        assertEquals("on the song it stood on, at its place in it", listOf<Any?>(1, 42_000L, "t2"), listOf(back.queue.index, back.positionMs, back.queue.current?.track?.id))
        assertEquals("and what follows its end", Repeat.All, back.repeat)
    }

    @Test fun whatTheQueueWasStartedFromIsKeptWithIt() {
        files().save("p-1", queue(), Repeat.Off, 0, PlayedFrom.album("al-1"))
        files().save("p-2", queue(), Repeat.Off, 0)
        assertEquals("its album's page still says Pause after the app was closed", PlayedFrom.album("al-1"), files().read("p-1")!!.from)
        assertNull("songs gathered otherwise were started from nothing", files().read("p-2")!!.from)
    }

    @Test fun aShuffledQueueComesBackInTheOrderItPlaysWithTheOrderFromBefore() {
        val shuffled = queue().shuffle(true, kotlin.random.Random(3))
        files().save("p-1", shuffled, Repeat.Off, 0)
        val back = files().read("p-1")!!.queue
        assertEquals(shuffled.entries, back.entries)
        assertEquals("so turning shuffle off still gives the old order back", songs, back.shuffle(false).entries.map { it.track })
        assertTrue("and a song added later gets a key nothing has", back.playLast(listOf(MusicTrack(id = "t9", title = "New"))).entries.map { it.key }.toSet().size == 4)
    }

    @Test fun aPlaceLeftFromTheQueueBeforeIsNoPlaceInThisQueue() {
        // An album, on its third song, two and a half minutes in.
        files().save("p-1", queue(), Repeat.Off, 0)
        files().savePlace("p-1", QueuePlace(2, 150_000))
        val place = folder.root.listFiles()!!.single { it.name.endsWith("-at.json") }
        val before = place.readText()
        // Another queue is started on its second song, and the app is stopped between the two files: the queue is the new one, the place still the old.
        files().save("p-1", PlayQueue.start(songs.reversed(), 1), Repeat.Off, 0)
        place.writeText(before)
        val back = files().read("p-1")!!
        assertEquals("the new queue, on the song it was started on, from its start", listOf<Any?>("t2", 1, 0L), listOf(back.queue.current?.track?.id, back.queue.index, back.positionMs))
        // The place written for the queue that is there counts, also from the next start of the app on.
        files().savePlace("p-1", QueuePlace(2, 61_000))
        assertEquals(listOf<Any?>("t1", 2, 61_000L), files().read("p-1")!!.let { listOf(it.queue.current?.track?.id, it.queue.index, it.positionMs) })
    }

    @Test fun aQueueThatCouldNotBeWrittenDownHasNoPlaceWrittenForIt() {
        // The disk is full when the next queue is to be written: queues are refused, the few bytes of a place still fit.
        var full = false
        val synced = ArrayList<String>()
        val files = QueueFiles(folder.root) { file, text, sync ->
            if (sync) synced += file.name
            if (full && !file.name.endsWith("-at.json")) false else writeWhole(file, text, sync)
        }
        files.save("p-1", queue(), Repeat.Off, 0)
        files.savePlace("p-1", QueuePlace(2, 150_000))
        full = true
        files.save("p-1", PlayQueue.start(songs.reversed(), 1), Repeat.Off, 0)
        files.savePlace("p-1", QueuePlace(1, 99_000)) // where the player stands in the queue that is not on disk
        val back = files().read("p-1")!!
        assertEquals(
            "written with the old queue's number, it was the old queue on its second song, 99 s in",
            listOf<Any?>(songs.map { it.id }, 2, 150_000L), listOf(back.queue.entries.map { it.track.id }, back.queue.index, back.positionMs),
        )
        // Room again: the next queue is written, and its places count from then on.
        full = false
        files.save("p-1", PlayQueue.start(songs.reversed(), 1), Repeat.Off, 0)
        files.savePlace("p-1", QueuePlace(1, 99_000))
        assertEquals(listOf<Any?>("t2", 1, 99_000L), files().read("p-1")!!.let { listOf(it.queue.current?.track?.id, it.queue.index, it.positionMs) })
        // Each of the three writings of a queue (the refused one too) asked for the disk itself; none of the places did.
        assertEquals("the queue is on the disk before it counts; the place in a song is not waited for", listOf(false, false, false), synced.map { it.endsWith("-at.json") })
    }

    @Test fun aPlaceIsNotWrittenForAQueueThatIsNotThere() {
        files().savePlace("p-1", QueuePlace(1, 42_000))
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test fun everyProfileHasAQueueOfItsOwn() {
        files().save("p-1", queue(2), Repeat.Off, 5_000)
        assertNull("another profile on the same phone has none yet", files().read("p-2"))
        // The other profile plays something: the first one's queue is still there when it comes back.
        files().save("p-2", PlayQueue.start(songs.take(1), 0), Repeat.One, 0)
        files().savePlace("p-2", QueuePlace(0, 77_000))
        assertEquals("kept as one for the whole phone, a child's hour of songs was the end of a parent's album", listOf<Any?>(3, 2, 5_000L, Repeat.Off), files().read("p-1")!!.let { listOf(it.queue.entries.size, it.queue.index, it.positionMs, it.repeat) })
        assertEquals(listOf<Any?>(1, 0, 77_000L, Repeat.One), files().read("p-2")!!.let { listOf(it.queue.entries.size, it.queue.index, it.positionMs, it.repeat) })
    }

    @Test fun withNobodyChosenNothingIsKeptAndNothingComesBack() {
        files().save(null, queue(), Repeat.Off, 0)
        files().savePlace(null, QueuePlace(1, 1_000))
        files().forget(null)
        assertNull(files().read(null))
        assertEquals("no file was written for nobody", emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test fun aProfilesIdCannotLeaveTheFolderWhateverItIsMadeOf() {
        files().save("../../up/and away", queue(), Repeat.Off, 0)
        assertEquals("the same queue comes back for the same id", 3, files().read("../../up/and away")!!.queue.entries.size)
        assertNull(files().read("../../up/and"))
        assertTrue("and its files lie in the folder, named in letters and digits", folder.root.list()!!.all { Regex("music-queue-[0-9a-f]+(-at)?\\.json").matches(it) })
        assertEquals(2, folder.root.list()!!.size)
    }

    @Test fun aNewQueueStartsAtItsOwnPlaceNotAtTheOldOnes() {
        files().save("p-1", queue(), Repeat.Off, 0)
        files().savePlace("p-1", QueuePlace(2, 90_000))
        files().save("p-1", PlayQueue.start(songs.take(2), 1), Repeat.Off, 0)
        assertEquals(1 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
    }

    @Test fun whatCannotBeReadIsNoQueueAndAPlacePastTheEndIsTheFirstSong() {
        assertNull("nothing was kept", files().read("p-1"))
        files().save("p-1", queue(), Repeat.Off, 0)
        val (place, list) = folder.root.listFiles()!!.partition { it.name.endsWith("-at.json") }.let { it.first.single() to it.second.single() }
        assertEquals("(the place is written with the number of the queue it is a place in)", true, place.readText().contains("\"of\""))
        // A place of this very queue that names a song it has not got (a file from a build that counted otherwise).
        val number = Regex(""""of":(-?\d+)""").find(place.readText())!!.groupValues[1]
        place.writeText("""{"index":7,"positionMs":3000,"of":$number}""")
        assertEquals(0 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
        place.writeText("not json")
        assertEquals("a place that cannot be read is the start", 0 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
        // Of a queue that was started on its third song: that song, not the first.
        files().save("p-2", queue(2), Repeat.Off, 0)
        folder.root.listFiles()!!.filter { it.name.endsWith("-at.json") }.forEach { it.writeText("not json") }
        assertEquals(2 to 0L, files().read("p-2")!!.let { it.queue.index to it.positionMs })
        list.writeText("""{"queue":{"entries":[{"key":1,"track":{"id":"t1"""")
        assertNull("a queue that cannot be read is no queue, not a crash", files().read("p-1"))
    }

    @Test fun anEmptiedPlayerBringsNothingBackAndLeavesTheOtherProfilesQueue() {
        files().save("p-1", queue(1), Repeat.Off, 9_000)
        files().save("p-2", queue(2), Repeat.Off, 0)
        files().forget("p-1")
        assertNull(files().read("p-1"))
        assertEquals(2, files().read("p-2")!!.queue.index)
        files().save("p-1", PlayQueue(), Repeat.Off, 0)
        assertNull("nor does a queue of no songs", files().read("p-1"))
    }

    @Test fun whenNobodyIsSignedInAnyMoreEveryProfilesQueueGoes() {
        files().save("p-1", queue(1), Repeat.Off, 9_000)
        files().save("p-2", queue(2), Repeat.Off, 0)
        File(folder.root, "something-else.json").writeText("{}")
        files().forgetAll()
        assertNull(files().read("p-1"))
        assertNull(files().read("p-2"))
        assertEquals("and nothing else in the folder is touched", listOf("something-else.json"), folder.root.list()!!.toList())
    }

    @Test fun theOneQueueOfAnEarlierBuildIsClearedAway() {
        File(folder.root, "music-queue.json").writeText("""{"profileId":"p-1","tracks":[]}""")
        File(folder.root, "music-queue-at.json").writeText("""{"index":0,"positionMs":0}""")
        files()
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test fun aSongKeptFromEarlierGoesOnWhereItStoodUnlessItWasAtItsEnd() {
        assertEquals(42_000, resumeAt(42_000, 200_000))
        assertEquals("the last seconds of a song are not where anyone left off", 0, resumeAt(197_000, 200_000))
        assertEquals("nor a place past its end", 0, resumeAt(260_000, 200_000))
        assertEquals("a song of unknown length goes on where it stood", 42_000, resumeAt(42_000, 0))
        assertEquals(0, resumeAt(-5, 200_000))
        assertFalse(resumeAt(194_000, 200_000) == 0L)
    }
}
