package tv.roxy.tv.music

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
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
import tv.roxy.tv.api.MusicTrack
import java.io.IOException

/**
 * The queue put back when the app opens (the web's rule, apps/web/src/music/player.ts
 * "restore"): there at once, paused, and its songs asked for again from the server, so
 * that one that is gone meanwhile is not in it. None of this starts the player's service.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeptQueuePlayerTest {
    @get:Rule val folder = TemporaryFolder()

    private val songs = listOf(MusicTrack(id = "t1", title = "Blue Hour", durationMs = 200_000), MusicTrack(id = "t2", title = "Zero", durationMs = 100_000), MusicTrack(id = "t3", title = "Lanterns", durationMs = 150_000))
    private var profile: String? = "p-1"
    private val asked = ArrayList<List<String>>()
    private var answer: suspend (List<String>) -> List<MusicTrack> = { ids -> songs.filter { it.id in ids } }

    private fun files() = QueueFiles(folder.root)
    private val player by lazy {
        MusicPlayer(ApplicationProvider.getApplicationContext(), baseUrl = { "http://roxy" }, music = { error("this test asks the server through songsByIds") }, kept = files(), profile = { profile }, songsByIds = { ids -> asked += ids; answer(ids) }, disk = { it.run() })
    }

    /** Profile p-1 left a queue of the three songs, on the second, 42 s in, repeating. */
    private fun kept(queue: PlayQueue = PlayQueue.start(songs, 1), profileId: String = "p-1", at: Long = 42_000, from: PlayedFrom? = null) {
        files().save(profileId, queue, Repeat.All, 0, from)
        files().savePlace(profileId, QueuePlace(queue.index, at))
    }

    private fun shown() = player.now.value.let { listOf(it.track?.id, it.index, it.count, it.playing, it.repeat) }

    @Test fun theKeptQueueIsThereAtOncePausedWhereItStood() {
        kept()
        player.restore()
        assertEquals(listOf<Any?>("t2", 1, 3, false, Repeat.All), shown())
        assertEquals(42_000L, player.positionMs)
        assertEquals("the server was not needed for it", emptyList<List<String>>(), asked)
    }

    @Test fun aBarSwipedAwayByMistakeDoesNotLoseItsQueue() {
        assertEquals("nothing in the player: nothing to put away", false, player.putAway())
        kept()
        player.restore()
        assertEquals(true, player.putAway())
        assertEquals("the music is over and the bar gone", listOf<Any?>(null, false), player.now.value.let { listOf(it.track, it.active) })
        assertEquals("and the queue is not kept for the next start: it was closed", null, files().read("p-1"))
        // One Undo: the queue is back as it stood, paused, and kept again.
        assertEquals(true, player.bringBack())
        assertEquals(listOf<Any?>("t2", 1, 3, false, Repeat.All), shown())
        assertEquals(42_000L, player.positionMs)
        assertEquals(listOf("t1", "t2", "t3"), files().read("p-1")?.queue?.entries?.map { it.track.id })
        assertEquals(42_000L, files().read("p-1")?.positionMs)
        assertEquals("there is one Undo, not two", false, player.bringBack())
    }

    @Test fun aSongThatIsGoneFromTheLibraryIsLeftOutOfTheQueuePutBack() {
        kept()
        player.restore()
        answer = { listOf(songs[0].copy(favorite = true), songs[1], songs[2].copy(measuredMs = 151_000)).filter { it.id != "t1" } }
        runBlocking { player.lookAgain() }
        assertEquals(listOf("t2", "t3"), player.queue.value.entries.map { it.track.id })
        assertEquals("still on the song it stood on, at its place", listOf<Any?>("t2", 0, 2, false, Repeat.All), shown())
        assertEquals(42_000L, player.positionMs)
        assertEquals("with what the server says of the songs today", 151_000L, player.queue.value.entries[1].track.measuredMs)
        assertEquals("and it is written down so: the next start has it", listOf("t2", "t3") to 42_000L, files().read("p-1")!!.let { it.queue.entries.map { e -> e.track.id } to it.positionMs })
    }

    @Test fun whenTheSongItStoodOnIsGoneItStandsOnTheFirstFromItsStart() {
        kept()
        player.restore()
        answer = { songs.filter { it.id != "t2" } }
        runBlocking { player.lookAgain() }
        assertEquals(listOf<Any?>("t1", 0, 2, false, Repeat.All), shown())
        assertEquals("42 s was a place in the song that is gone", 0L, player.positionMs)
        assertEquals(0 to 0L, files().read("p-1")!!.let { it.queue.index to it.positionMs })
    }

    @Test fun aQueueWhoseSongsAreAllGoneIsNotPutBack() {
        kept()
        player.restore()
        answer = { emptyList() }
        runBlocking { player.lookAgain() }
        assertFalse(player.now.value.active)
        assertNull("nor at the next start", files().read("p-1"))
    }

    @Test fun everySongIsAskedForOnceAndTheOnesOfTheOrderFromBeforeShuffleToo() {
        kept(PlayQueue.start(songs + songs[0], 0).shuffle(true, kotlin.random.Random(1)))
        player.restore()
        runBlocking { player.lookAgain() }
        assertEquals(listOf(listOf("t1", "t2", "t3")), asked.map { it.sorted() })
        assertEquals("and both copies of the song that is in twice are still there", 4, player.queue.value.entries.size)
    }

    @Test fun aServerThatDoesNotAnswerLeavesTheQueueAsItWasKept() {
        kept()
        player.restore()
        answer = { throw IOException("no route") }
        assertTrue(runCatching { runBlocking { player.lookAgain() } }.isFailure)
        assertEquals(listOf<Any?>("t2", 1, 3, false, Repeat.All), shown())
        // Asked again when the server is back.
        answer = { songs.take(2) }
        runBlocking { player.lookAgain() }
        assertEquals(listOf("t1", "t2"), player.queue.value.entries.map { it.track.id })
    }

    @Test fun whateverTookTheQueuesPlaceWhileTheServerWasAskedWins() {
        kept()
        kept(PlayQueue.start(songs.take(1), 0), profileId = "p-2", at = 9_000)
        player.restore()
        // The answer about p-1's songs arrives after another profile took the phone over.
        answer = { profile = "p-2"; player.profileIs("p-2"); songs.drop(1) }
        runBlocking { player.lookAgain() }
        assertEquals("p-2's queue, untouched by the answer about p-1's", listOf("t1"), player.queue.value.entries.map { it.track.id })
        assertEquals(3, files().read("p-1")!!.queue.entries.size)
    }

    @Test fun nothingIsAskedWhenNoQueueWasPutBack() {
        player.restore()
        runBlocking { player.lookAgain() }
        assertEquals(emptyList<List<String>>(), asked)
        assertFalse(player.now.value.active)
    }

    @Test fun anotherProfileGetsItsOwnQueueAndTheFirstFindsItsOwnAgain() {
        kept()
        player.restore()
        profile = "p-2"
        player.profileIs("p-2")
        assertFalse("p-2 kept nothing: no bar, and not p-1's songs", player.now.value.active)
        profile = "p-1"
        player.profileIs("p-1")
        assertEquals(listOf<Any?>("t2", 1, 3, false, Repeat.All), shown())
        assertEquals(42_000L, player.positionMs)
    }

    @Test fun whatFollowsTheQueuesEndIsAProfilesTooAndDoesNotGoWithToTheNext() {
        kept() // p-1's queue repeats
        player.restore()
        profile = "p-2"
        player.profileIs("p-2")
        player.play(songs, 0)
        assertEquals("p-2's first queue does not repeat because p-1's did", listOf<Any?>("t1", 0, 3, false, Repeat.Off), shown())
        assertEquals("and is kept as p-2's own, beside p-1's", listOf(Repeat.Off, Repeat.All), listOf(files().read("p-2")!!.repeat, files().read("p-1")!!.repeat))
    }

    @Test fun whatAQueueWasStartedFromIsToldToThePagesAndKept() {
        player.play(songs, 1, from = PlayedFrom.album("al-1"))
        assertEquals(PlayedFrom.album("al-1"), player.now.value.from)
        assertEquals(PlayedFrom.album("al-1"), files().read("p-1")!!.from)
        // Songs played from a list that is not one thing take its place: started from nothing.
        player.play(songs, 0)
        assertNull(player.now.value.from)
        assertNull(files().read("p-1")!!.from)
    }

    @Test fun aQueuePutBackStillKnowsWhatItWasStartedFromAndAnotherProfileDoesNotInheritIt() {
        kept(from = PlayedFrom.playlist("pl-7"))
        player.restore()
        assertEquals(PlayedFrom.playlist("pl-7"), player.now.value.from)
        runBlocking { player.lookAgain() }
        assertEquals("also after its songs were asked for again", PlayedFrom.playlist("pl-7"), player.now.value.from)
        profile = "p-2"
        player.profileIs("p-2")
        player.play(songs, 0)
        assertNull(player.now.value.from)
    }

    @Test fun shuffleOnAPagePlaysEverySongOnceInARandomOrder() {
        player.playShuffled(songs, PlayedFrom.artist("ar-1"))
        val now = player.now.value
        assertEquals(listOf<Any?>(0, 3, true, PlayedFrom.artist("ar-1")), listOf(now.index, now.count, now.shuffled, now.from))
        assertEquals(songs.map { it.id }.sorted(), player.queue.value.entries.map { it.track.id }.sorted())
        assertEquals("and turning shuffle off gives the order of the page", songs, player.queue.value.unshuffled!!.map { it.track })
        player.playShuffled(emptyList())
        assertEquals("nothing to shuffle leaves what plays", 3, player.now.value.count)
    }

    @Test fun aQueueThatHasPlayedToItsEndIsNoLongerTheAlbumThatPlays() {
        val from = PlayedFrom.album("al-1")
        assertNull("still marked so, its page's Play was a go-on and played the last song once more", fromAfter(from, androidx.media3.common.Player.STATE_ENDED))
        assertEquals(from, fromAfter(from, androidx.media3.common.Player.STATE_READY))
        assertEquals(from, fromAfter(from, androidx.media3.common.Player.STATE_BUFFERING))
        assertEquals("a song that failed is not the end of the album", from, fromAfter(from, androidx.media3.common.Player.STATE_IDLE))
        assertNull(fromAfter(null, androidx.media3.common.Player.STATE_READY))
    }

    @Test fun signingOutEndsTheMusicAndForgetsEveryProfilesQueue() {
        kept()
        kept(profileId = "p-2")
        player.restore()
        profile = null
        player.signedOut()
        assertFalse(player.now.value.active)
        assertNull(files().read("p-1"))
        assertNull("the next to sign in here is someone else", files().read("p-2"))
    }
}
