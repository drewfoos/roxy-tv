package tv.roxy.tv.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.ApiException
import java.io.File
import java.io.IOException

/**
 * What the music's player tells the server (docs/api/music.md): a listen once half a song
 * or four minutes of it was heard, kept until the server has it; and what plays now, as
 * it happens and in the order it happened. The rules are the web player's
 * (apps/web/src/music: player.test.ts, presence.test.ts), kept the same here.
 */
class ReportsTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private fun file() = File(folder.root, "music-listens.json")

    // ---- when a play is a listen

    @Test fun aPlayIsAListenAtHalfTheSongOrFourMinutes() {
        assertFalse(listenDue(99_999, 200_000))
        assertTrue("half of a song of 3:20", listenDue(100_000, 200_000))
        assertFalse("a long song: not yet at 3:59", listenDue(239_999, 1_200_000))
        assertTrue("four minutes of it", listenDue(240_000, 1_200_000))
        assertFalse("a song whose length is not known never counts, as on the web", listenDue(100_000, 0))
        assertFalse(listenDue(3_600_000, 0))
    }

    // ---- how much of a song was heard

    @Test fun whatWasHeardIsTheStretchesOfTheSongThatSoundedEachCountedOnce() {
        val heard = Heard()
        assertEquals(0L, heard.total())
        heard.open(0)
        assertEquals("a stretch still sounding counts up to where the sound is", 7_000L, heard.total(7_000))
        assertEquals("and is not there for who does not know where that is", 0L, heard.total())
        heard.close(10_000)
        assertEquals(10_000L, heard.total())
        // Dragged on to 1:00: the fifty seconds between were not heard.
        heard.open(60_000)
        heard.close(70_000)
        assertEquals(20_000L, heard.total())
        // Dragged back to 0:05 and played to 0:20: five of those seconds were heard already.
        heard.open(5_000)
        assertEquals(25_000L, heard.total(15_000))
        heard.close(20_000)
        assertEquals(30_000L, heard.total())
        // A stretch that joins two others makes them one.
        heard.open(15_000)
        heard.close(65_000)
        assertEquals(70_000L, heard.total())
    }

    @Test fun aStretchThatWentNowhereOrWasNeverOpenedIsNothingHeard() {
        val heard = Heard()
        heard.close(50_000)
        heard.open(30_000)
        heard.open(90_000) // sounding already: it began where it began
        heard.close(30_000)
        assertEquals(0L, heard.total())
        heard.open(30_000)
        heard.close(20_000) // the place went backwards: nothing was heard
        assertEquals(0L, heard.total(99_000))
    }

    // ---- the reports of one player

    private val said = ArrayList<String>()
    private var flushes = 0
    private var clock = 1_000_000L
    private var profile: String? = "p-1"
    private val log by lazy { ListenLog(file(), atOnce) { clock } }
    private val reports by lazy {
        PlayReports(scope, log, profile = { profile }, sendListens = { flushes++ }, sendPlaying = { id, state, at, name, seq -> said += "$seq $state ${id ?: "-"} $at $name" }, now = { clock }, name = "phone-test")
    }

    /** The song sounds from [from] to [to], asked about every second as the player does. */
    private fun plays(from: Long, to: Long, length: Long = 200_000) {
        var at = from
        while (at < to) {
            at += 1_000
            clock += 1_000
            reports.tick(at, length)
        }
    }

    private fun listens() = log.all().map { it.trackId }

    @Test fun aListenIsWrittenDownOnceHalfTheSongWasHeardAndOnlyOnce() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 99_000)
        assertEquals("not yet", emptyList<Listen>(), log.all())
        plays(99_000, 100_000)
        assertEquals("with the moment it counted and the profile that listened", listOf(Listen("t1", 1_100_000, "p-1")), log.all())
        assertEquals("and the app is asked to send it", 1, flushes)
        plays(100_000, 200_000)
        assertEquals("the rest of the song counts nothing more", 1, log.all().size)
    }

    @Test fun timeSkippedOverIsNotHeard() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 10_000)
        // Dragged to near the end: the song stands at 3:15 when it ends, fifteen seconds of it were heard.
        reports.moved(10_000, 190_000)
        plays(190_000, 195_000)
        assertEquals(emptyList<String>(), listens())
    }

    @Test fun aPartPlayedAgainIsHeardOnce() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 60_000)
        // The first minute, twice: two minutes by the clock, one minute of the song.
        reports.moved(60_000, 0)
        plays(0, 60_000)
        assertEquals("a minute of a song of 3:20 is not half of it", emptyList<String>(), listens())
        plays(60_000, 100_000)
        assertEquals(listOf("t1"), listens())
    }

    @Test fun timeSpentWaitingForTheSongIsNotHeard() {
        reports.started("t1", 0, sounding = false, meant = true) // being fetched
        repeat(300) { clock += 1_000; reports.tick(0, 200_000) }
        // It sounds for a while, stalls on the network for five minutes, and goes on.
        reports.state(sounding = true, meant = true, positionMs = 0)
        plays(0, 40_000)
        reports.state(sounding = false, meant = true, positionMs = 40_000)
        repeat(300) { clock += 1_000; reports.tick(40_000, 200_000) }
        assertEquals(emptyList<String>(), listens())
        reports.state(sounding = true, meant = true, positionMs = 40_000)
        plays(40_000, 100_000)
        assertEquals(listOf("t1"), listens())
    }

    @Test fun whatDidNotSoundWasNotHeardWhereverTheSongStandsWhenItGoesOn() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 40_000)
        // The sound stops at 0:40 and comes back at 2:00, with no word of a drag between.
        reports.state(sounding = false, meant = true, positionMs = 40_000)
        reports.state(sounding = true, meant = true, positionMs = 120_000)
        plays(120_000, 150_000)
        assertEquals("seventy seconds sounded, not two and a half minutes", emptyList<String>(), listens())
        plays(150_000, 180_000)
        assertEquals(listOf("t1"), listens())
    }

    // A play is looked at every second, and whenever its sound stops: a play that got to half
    // of the song in the second before a skip was no listen, since nobody had looked.

    @Test fun aListenEarnedInTheMomentBeforeTheNextSongIsCounted() {
        reports.started("t1", 0, sounding = true, meant = true, lengthMs = 200_000)
        plays(0, 99_000)
        reports.left(100_400) // skipped 0.4 s after half, before the next look
        reports.started("t2", 0, sounding = true, meant = true, lengthMs = 200_000)
        assertEquals(listOf("t1"), listens())
        // Left before half, it is no listen.
        plays(0, 30_000)
        reports.left(30_900)
        reports.started("t3", 0, sounding = true, meant = true, lengthMs = 200_000)
        assertEquals(listOf("t1"), listens())
    }

    @Test fun aListenEarnedInTheMomentBeforeAPauseOrADragIsCounted() {
        reports.started("t1", 0, sounding = true, meant = true, lengthMs = 200_000)
        plays(0, 99_000)
        reports.state(sounding = false, meant = false, positionMs = 100_200)
        assertEquals("paused and never gone on with: it was heard to half", listOf("t1"), listens())
        reports.started("t2", 0, sounding = true, meant = true, lengthMs = 200_000)
        plays(0, 99_000)
        reports.moved(100_300, 5_000)
        assertEquals(listOf("t1", "t2"), listens())
    }

    @Test fun aSongShorterThanTheTimeBetweenTwoLooksIsStillAListen() {
        // A second and a half of sound (an interlude): played through, with no look at all in between.
        reports.started("t1", 0, sounding = true, meant = true, lengthMs = 1_500)
        reports.left(1_500)
        reports.started("t2", 0, sounding = true, meant = true, lengthMs = 1_500)
        assertEquals(listOf("t1"), listens())
        // The last of the queue: its end is looked at too.
        reports.ended(1_500)
        assertEquals(listOf("t1", "t2"), listens())
    }

    @Test fun aSongBegunAgainIsAsLongAsItWas() {
        reports.started("t1", 0, sounding = true, meant = true, lengthMs = 1_500)
        reports.restarted()
        reports.moved(1_000, 0)
        reports.left(1_500)
        assertEquals("the first play was not heard to half, the second was", listOf("t1"), listens())
    }

    @Test fun theSameSongOnceMoreIsAListenOfItsOwnAndASongLeftEarlyIsNone() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 200_000)
        reports.started("t1", 0, sounding = true, meant = true) // on repeat: another round
        plays(0, 200_000)
        reports.started("t2", 0, sounding = true, meant = true)
        plays(0, 30_000) // skipped after half a minute
        reports.started("t3", 0, sounding = true, meant = true)
        assertEquals(listOf("t1" to 1_100_000L, "t1" to 1_300_000L), log.all().map { it.trackId to it.at })
    }

    @Test fun aSongBegunAgainByPreviousIsAPlayOfItsOwnAndOneOnlyDraggedBackIsNot() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 150_000)
        // Dragged back to the start: still the play that was counted.
        reports.moved(150_000, 0)
        plays(0, 150_000)
        assertEquals(listOf("t1"), listens())
        // Previous, this far in: the song from its start, to be heard and counted again.
        reports.restarted()
        reports.moved(150_000, 0)
        plays(0, 99_000)
        assertEquals("what was heard before the press does not count towards the new play", listOf("t1"), listens())
        plays(99_000, 100_000)
        assertEquals(listOf("t1", "t1"), listens())
    }

    @Test fun theLastSongPlayedAgainAfterTheQueueEndedIsAPlayOfItsOwn() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 200_000)
        reports.state(sounding = false, meant = false, positionMs = 200_000)
        reports.ended(200_000)
        // Play pressed: the player goes back to the song's start and plays it.
        reports.moved(200_000, 0)
        reports.state(sounding = true, meant = true, positionMs = 0)
        plays(0, 100_000)
        assertEquals("however often the last song of a queue was heard again, it was one listen", listOf("t1", "t1"), listens())
    }

    @Test fun nothingIsHeardWithNoSongInThePlayer() {
        reports.tick(300_000, 200_000)
        reports.moved(0, 100_000)
        reports.state(sounding = true, meant = true, positionMs = 0)
        reports.restarted()
        assertEquals(emptyList<Listen>(), log.all())
        assertEquals(emptyList<String>(), said)
    }

    // ---- what plays now

    @Test fun whatPlaysIsSaidWhenItStartsPausesGoesOnAndEnds() {
        reports.started("t1", 0, sounding = true, meant = true)
        reports.state(sounding = false, meant = false, positionMs = 42_000)
        reports.state(sounding = false, meant = false, positionMs = 42_000) // said once
        reports.state(sounding = true, meant = true, positionMs = 42_000)
        reports.started("t2", 0, sounding = true, meant = true)
        reports.stopped()
        reports.stopped() // said once
        assertEquals(
            listOf("1 playing t1 0 phone-test", "2 paused t1 42000 phone-test", "3 playing t1 42000 phone-test", "4 playing t2 0 phone-test", "5 stopped - 0 phone-test"),
            said,
        )
    }

    @Test fun whileASongPlaysTheServerIsToldEveryFifteenSeconds() {
        reports.started("t1", 0, sounding = true, meant = true)
        plays(0, 14_000, length = 600_000)
        assertEquals("not before", 1, said.size)
        plays(14_000, 15_000, length = 600_000)
        assertEquals("2 playing t1 15000 phone-test", said.last())
        plays(15_000, 30_000, length = 600_000)
        assertEquals(listOf(1L, 2L, 3L), said.map { it.substringBefore(' ').toLong() })
        // Paused, nothing is said however long it stays so.
        reports.state(sounding = false, meant = false, positionMs = 30_000)
        repeat(100) { clock += 1_000; reports.tick(30_000, 600_000) }
        assertEquals(4, said.size)
    }

    // Six-area audit M5: each "still playing" wakes the phone's radio; with the screen off, half as often.
    @Test fun withTheScreenOffThePlayerSaysItPlaysHalfAsOften() {
        var screenOn = false
        val dark = PlayReports(scope, log, profile = { profile }, sendListens = {}, sendPlaying = { id, state, at, name, seq -> said += "$seq $state ${id ?: "-"} $at $name" }, now = { clock }, name = "phone-test", every = { playingEvery(screenOn) })
        dark.started("t1", 0, sounding = true, meant = true)
        var at = 0L
        fun play(until: Long) { while (at < until) { at += 1_000; clock += 1_000; dark.tick(at, 600_000) } }
        play(29_000)
        assertEquals("not at fifteen seconds", 1, said.size)
        play(30_000)
        assertEquals("2 playing t1 30000 phone-test", said.last())
        screenOn = true
        play(45_000)
        assertEquals("with the screen on, every fifteen again", "3 playing t1 45000 phone-test", said.last())
        assertEquals(PLAYING_EVERY_MS, playingEvery(screenOn = true))
        assertEquals(2 * PLAYING_EVERY_MS, playingEvery(screenOn = false))
    }

    @Test fun aSongThatIsFetchedForLongGoesOnSayingThatItPlays() {
        // The network stalls for half a minute: nobody paused, and the server takes a player that says nothing for 35 s to be paused.
        reports.started("t1", 0, sounding = false, meant = true)
        repeat(30) { clock += 1_000; reports.tick(0, 200_000) }
        assertEquals(listOf("1 playing t1 0 phone-test", "2 playing t1 0 phone-test", "3 playing t1 0 phone-test"), said)
        assertEquals("and nothing of it was heard", emptyList<String>(), listens())
    }

    @Test fun aSongThatIsStillBeingFetchedPlaysToTheServerItIsNotPausedAndThenPlaying() {
        reports.started("t1", 0, sounding = false, meant = true)
        reports.state(sounding = true, meant = true, positionMs = 0)
        // The next song by a press: fetched for a moment, with no sound.
        reports.started("t2", 0, sounding = false, meant = true)
        reports.state(sounding = true, meant = true, positionMs = 0)
        assertEquals(listOf("1 playing t1 0 phone-test", "2 playing t2 0 phone-test"), said)
    }

    @Test fun nothingIsSaidOfAQueueThatWasPutBackAndNotPlayed() {
        reports.stopped()
        reports.started("t1", 30_000, sounding = false, meant = false) // the kept queue, handed to the player
        reports.state(sounding = false, meant = false, positionMs = 30_000)
        repeat(60) { clock += 1_000; reports.tick(30_000, 200_000) }
        reports.stopped()
        assertEquals("nobody is listening: no paused session on the owner's page, and nothing to call stopped", emptyList<String>(), said)
        // Played now: it is a session from here on, and a pause is said.
        reports.started("t1", 30_000, sounding = false, meant = false)
        reports.state(sounding = true, meant = true, positionMs = 30_000)
        reports.state(sounding = false, meant = false, positionMs = 31_000)
        assertEquals(listOf("1 playing t1 30000 phone-test", "2 paused t1 31000 phone-test"), said)
    }

    @Test fun theEndOfTheQueueIsPausedNotStopped() {
        reports.started("t1", 0, sounding = true, meant = true)
        reports.state(sounding = false, meant = false, positionMs = 200_000)
        reports.ended(200_000)
        assertEquals("2 paused t1 200000 phone-test", said.last())
    }

    // ---- the listens that wait

    @Test fun listensWaitInAFileAcrossAStartOfTheApp() {
        ListenLog(file(), atOnce).apply { add(Listen("t1", clock, "p")); add(Listen("t2", clock + 1, null)) }
        assertEquals(listOf(Listen("t1", clock, "p"), Listen("t2", clock + 1, null)), ListenLog(file(), atOnce) { clock }.all())
        ListenLog(file(), atOnce).remove(Listen("t1", clock, "p"))
        assertEquals(listOf(Listen("t2", clock + 1, null)), ListenLog(file(), atOnce) { clock }.all())
    }

    /** Writes the list at once, on the caller's thread (the app's own log writes on a thread of its own). */
    private val atOnce = java.util.concurrent.Executor { it.run() }

    // Six-area audit M8: every listen counted, sent or let go was written down and synced on the main thread (the player's
    // listener and the sending both run there): a pass that sent a flight's two hundred listens was two hundred syncs.
    @Test fun theListensAreWrittenOffTheCallersThreadAndAPassOfSendingIsNotAWritingAListen() {
        val threads = java.util.Collections.synchronizedList(ArrayList<String>())
        val disk = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "test-disk") }
        val gate = java.util.concurrent.CountDownLatch(1)
        // The disk is held up while the pass runs, as the storage is under a burst of writing (a song being kept):
        // what waits meanwhile is the newest list only.
        disk.execute { gate.await() }
        val waiting = ListenLog(file(), java.util.concurrent.Executor { r -> disk.execute { threads += Thread.currentThread().name; r.run() } }) { clock }
        (1..LISTENS_A_PROFILE).forEach { waiting.add(Listen("t$it", clock + it, "p-1")) }
        val (sent, _) = send(log = waiting)
        assertEquals(LISTENS_A_PROFILE, sent)
        gate.countDown()
        disk.shutdown()
        assertTrue(disk.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("written, and never on the caller's thread", threads.isNotEmpty() && threads.all { it == "test-disk" })
        assertTrue("a writing for the whole pass, not one for each listen (${threads.size})", threads.size <= 2)
        assertEquals("what is on disk is the list as it stands after the pass", emptyList<Listen>(), ListenLog(file(), atOnce) { clock }.all())
    }

    @Test fun signedOutWhileAWritingWaitsTheListensDoNotComeBack() {
        val disk = java.util.concurrent.Executors.newSingleThreadExecutor()
        val gate = java.util.concurrent.CountDownLatch(1)
        disk.execute { gate.await() }
        val waiting = ListenLog(file(), disk) { clock }
        waiting.add(Listen("t1", clock, "p-1"))
        waiting.clear()
        gate.countDown()
        disk.shutdown()
        assertTrue(disk.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(emptyList<Listen>(), ListenLog(file(), atOnce) { clock }.all())
    }

    @Test fun aFileThatCannotBeReadIsNoListens() {
        file().writeText("""[{"trackId":"t1","at":""")
        assertEquals(emptyList<Listen>(), ListenLog(file(), atOnce).all())
    }

    @Test fun aProfileKeepsItsNewestListensAndAnotherProfilesAreNotLetGoForThem() {
        val waiting = ListenLog(file(), atOnce) { clock }
        waiting.add(Listen("theirs", clock, "p-2"))
        (1..LISTENS_A_PROFILE + 5).forEach { waiting.add(Listen("t$it", clock + it, "p-1")) }
        val kept = ListenLog(file(), atOnce) { clock }.all()
        assertEquals(LISTENS_A_PROFILE + 1, kept.size)
        assertEquals("the oldest of the profile that has too many went", "t6", kept.first { it.profileId == "p-1" }.trackId)
        assertTrue("the other profile's one listen is still there", kept.any { it.trackId == "theirs" })
    }

    // Offline audit OM-12 (2026-12-20): at most 200 listens waited, so a 14-hour flight's first
    // listens were let go before it landed. A long trip's listens all wait now.
    @Test fun aLongFlightsListensAllWait() {
        val waiting = ListenLog(file(), atOnce) { clock }
        (1..600).forEach { waiting.add(Listen("t$it", clock + it, "p-1")) }
        val kept = ListenLog(file(), atOnce) { clock }.all()
        assertEquals("600 songs on a trip: none let go", 600, kept.size)
        assertEquals("t1", kept.first().trackId)
    }

    @Test fun aListenOlderThanThirtyDaysIsNotSentAnyMore() {
        ListenLog(file(), atOnce).apply { add(Listen("old", clock - LISTEN_KEPT_MS - 1)); add(Listen("new", clock - LISTEN_KEPT_MS)) }
        assertEquals(listOf("new"), ListenLog(file(), atOnce) { clock }.all().map { it.trackId })
    }

    @Test fun whenNobodyIsSignedInAnyMoreNothingWaits() {
        val waiting = ListenLog(file(), atOnce) { clock }
        waiting.add(Listen("t1", clock, "p-1"))
        waiting.clear()
        assertEquals(emptyList<Listen>(), waiting.all())
        assertEquals("nor after the next start", emptyList<Listen>(), ListenLog(file(), atOnce) { clock }.all())
    }

    private fun waiting(vararg ids: String) = ListenLog(file(), atOnce) { clock }.apply { ids.forEachIndexed { i, id -> add(Listen(id, clock + i)) } }

    /** One sending of what waits (in [log], or in the file as another start of the app finds it); the server answers as [answers] say, and takes every other listen. */
    private fun send(vararg answers: Pair<String, Throwable?>, log: ListenLog = ListenLog(file(), atOnce) { clock }): Pair<Int, List<String>> {
        val plan = answers.toMap()
        val asked = ArrayList<String>()
        val sent = runBlocking { sendListens(log) { asked += it.trackId; plan[it.trackId]?.let { e -> throw e } } }
        return sent to asked
    }

    private fun kept() = ListenLog(file(), atOnce) { clock }.all().map { it.trackId }

    @Test fun theWaitingListensGoOutOldestFirstAndThoseTheServerTookAreForgotten() {
        waiting("t1", "t2", "t3")
        assertEquals(3 to listOf("t1", "t2", "t3"), send())
        assertEquals(emptyList<String>(), kept())
    }

    @Test fun aServerThatIsAwayKeepsTheListenAndThoseBehindItInTheirOrder() {
        waiting("t1", "t2", "t3")
        assertEquals("nothing more is asked once the server did not answer", 1 to listOf("t1", "t2"), send("t2" to IOException("no route")))
        assertEquals(listOf("t2", "t3"), kept())
        assertEquals("a sign-in it did not take just now is the same", 0 to listOf("t2"), send("t2" to ApiException(401, "Not signed in.")))
        assertEquals("and too many requests", 0 to listOf("t2"), send("t2" to ApiException(429, "slow down")))
        assertEquals("and an app the server calls too old", 0 to listOf("t2"), send("t2" to ApiException(426, "update")))
        assertEquals(listOf("t2", "t3"), kept())
    }

    @Test fun aListenTheServerWillNotHaveIsLetGoAndTheRestGoOn() {
        waiting("gone", "theirs", "t3")
        assertEquals(
            "the song is no longer there, the profile it was for is no more: asking again changes nothing",
            1 to listOf("gone", "theirs", "t3"), send("gone" to ApiException(404, "No such song."), "theirs" to ApiException(409, "That profile no longer exists.")),
        )
        assertEquals(emptyList<String>(), kept())
    }

    @Test fun oneListenTheServerFailsOnDoesNotHoldTheOthersUp() {
        waiting("bad", "t2", "t3")
        assertEquals("sent first at every pass, it kept every later listen waiting behind it", 2 to listOf("bad", "t2", "t3"), send("bad" to ApiException(500, "oops")))
        assertEquals("it is kept, to be tried again", listOf("bad"), kept())
    }

    @Test fun aListenTheServerKeepsFailingOnIsGivenUpButOnlyWhileItTakesOthers() {
        val log = waiting("bad")
        // The server fails on everything (its database is locked for a while): it is the server, and nothing is given up.
        repeat(LISTEN_TRIES * 2) { send("bad" to ApiException(503, "busy"), log = log) }
        assertEquals(listOf("bad"), kept())
        // It takes the others and fails on this one: that is the listen's doing.
        repeat(LISTEN_TRIES - 1) { n ->
            log.add(Listen("ok$n", clock + 100 + n))
            send("bad" to ApiException(500, "oops"), log = log)
            assertEquals("still tried after ${n + 1}", listOf("bad"), kept())
        }
        log.add(Listen("last", clock + 999))
        send("bad" to ApiException(500, "oops"), log = log)
        assertEquals("let go after $LISTEN_TRIES such passes", emptyList<String>(), kept())
    }

    @Test fun aListenTheServerRefusedIsNoProofThatItTakesListens() {
        // The server can read (it knows a song is gone) and cannot write a listen down: every
        // pass has a listen it refuses and the one it fails on. Refusing is not taking.
        val log = waiting("bad")
        repeat(LISTEN_TRIES + 3) { n ->
            log.add(Listen("gone$n", clock + 100 + n))
            send("bad" to ApiException(500, "locked"), "gone$n" to ApiException(404, "No such song."), log = log)
            assertEquals("given up after five passes of a server that took none", listOf("bad"), kept())
        }
        assertEquals(0, log.all().single().tries)
        // It writes again: the listen counts.
        assertEquals(1 to listOf("bad"), send(log = log))
    }

    @Test fun aListenCountedWhileTheOthersAreSentGoesOutInTheSamePass() {
        val log = waiting("t1")
        val asked = ArrayList<String>()
        runBlocking { sendListens(log) { asked += it.trackId; if (it.trackId == "t1") log.add(Listen("t2", clock + 50)) } }
        assertEquals(listOf("t1", "t2"), asked)
        assertEquals(emptyList<Listen>(), log.all())
    }
}
