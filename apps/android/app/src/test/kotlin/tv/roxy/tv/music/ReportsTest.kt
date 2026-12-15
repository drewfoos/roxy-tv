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
 * it happens and in the order it happened.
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

    // ---- the reports of one player

    private val said = ArrayList<String>()
    private var flushes = 0
    private var clock = 1_000_000L
    private var profile: String? = "p-1"
    private val log by lazy { ListenLog(file()) }
    private val reports by lazy {
        PlayReports(scope, log, profile = { profile }, sendListens = { flushes++ }, sendPlaying = { id, state, at, name, seq -> said += "$seq $state ${id ?: "-"} $at $name" }, now = { clock }, name = "phone-test")
    }

    @Test fun aListenIsWrittenDownOnceHalfTheSongWasHeardAndOnlyOnce() {
        reports.started("t1", 0, nowPlaying = true)
        repeat(99) { reports.heard(1_000, it * 1_000L, 200_000) }
        assertEquals("not yet", emptyList<Listen>(), log.all())
        clock = 1_099_000
        reports.heard(1_000, 99_000, 200_000)
        assertEquals("with the moment it counted and the profile that listened", listOf(Listen("t1", 1_099_000, "p-1")), log.all())
        assertEquals("and the app is asked to send it", 1, flushes)
        repeat(100) { reports.heard(1_000, 100_000, 200_000) }
        assertEquals("the rest of the song counts nothing more", 1, log.all().size)
    }

    @Test fun timeSkippedOverIsNotHeard() {
        reports.started("t1", 0, nowPlaying = true)
        repeat(10) { reports.heard(1_000, 0, 200_000) }
        // Dragged to near the end: the song stands at 3:10, ten seconds of it were heard.
        repeat(5) { reports.heard(1_000, 190_000, 200_000) }
        assertEquals(emptyList<Listen>(), log.all())
    }

    @Test fun theSameSongOnceMoreIsAListenOfItsOwnAndASongLeftEarlyIsNone() {
        reports.started("t1", 0, nowPlaying = true)
        repeat(100) { reports.heard(1_000, 0, 200_000) }
        clock += 500_000
        reports.started("t1", 0, nowPlaying = true) // on repeat
        repeat(100) { reports.heard(1_000, 0, 200_000) }
        reports.started("t2", 0, nowPlaying = true)
        repeat(30) { reports.heard(1_000, 0, 200_000) } // skipped after half a minute
        reports.started("t3", 0, nowPlaying = true)
        assertEquals(listOf("t1" to 1_000_000L, "t1" to 1_500_000L), log.all().map { it.trackId to it.at })
    }

    @Test fun nothingIsHeardWithNoSongInThePlayer() {
        reports.heard(300_000, 0, 200_000)
        assertEquals(emptyList<Listen>(), log.all())
        assertEquals(emptyList<String>(), said)
    }

    @Test fun whatPlaysIsSaidWhenItStartsPausesGoesOnAndEnds() {
        reports.started("t1", 0, nowPlaying = true)
        reports.playing(false, 42_000)
        reports.playing(false, 42_000) // said once
        reports.playing(true, 42_000)
        reports.started("t2", 0, nowPlaying = true)
        reports.stopped()
        reports.stopped() // said once
        assertEquals(
            listOf("1 playing t1 0 phone-test", "2 paused t1 42000 phone-test", "3 playing t1 42000 phone-test", "4 playing t2 0 phone-test", "5 stopped - 0 phone-test"),
            said,
        )
    }

    @Test fun whileASongPlaysTheServerIsToldEveryFifteenSeconds() {
        reports.started("t1", 0, nowPlaying = true)
        repeat(14) { reports.heard(1_000, (it + 1) * 1_000L, 600_000) }
        assertEquals("not before", 1, said.size)
        reports.heard(1_000, 15_000, 600_000)
        assertEquals("2 playing t1 15000 phone-test", said.last())
        repeat(15) { reports.heard(1_000, 16_000L + it * 1_000, 600_000) }
        assertEquals(listOf(1L, 2L, 3L), said.map { it.substringBefore(' ').toLong() })
    }

    @Test fun aSongThatStartsPausedIsSaidPausedAndStoppingAnEmptyPlayerSaysNothing() {
        reports.stopped()
        assertEquals(emptyList<String>(), said)
        reports.started("t1", 30_000, nowPlaying = false) // a queue put back, not played yet
        assertEquals(listOf("1 paused t1 30000 phone-test"), said)
    }

    // ---- the listens that wait

    @Test fun listensWaitInAFileAcrossAStartOfTheApp() {
        ListenLog(file()).apply { add(Listen("t1", 1, "p")); add(Listen("t2", 2, null)) }
        assertEquals(listOf(Listen("t1", 1, "p"), Listen("t2", 2, null)), ListenLog(file()).all())
        ListenLog(file()).remove(Listen("t1", 1, "p"))
        assertEquals(listOf(Listen("t2", 2, null)), ListenLog(file()).all())
    }

    @Test fun aFileThatCannotBeReadIsNoListensAndTheOldestGoPastTheMost() {
        file().writeText("""[{"trackId":"t1","at":""")
        assertEquals(emptyList<Listen>(), ListenLog(file()).all())
        val small = ListenLog(file(), most = 3)
        (1..5).forEach { small.add(Listen("t$it", it.toLong())) }
        assertEquals(listOf("t3", "t4", "t5"), ListenLog(file()).all().map { it.trackId })
    }

    private fun send(vararg answers: Pair<String, Throwable?>): Pair<Int, List<String>> {
        val waiting = ListenLog(file())
        val plan = answers.toMap()
        val asked = ArrayList<String>()
        val sent = runBlocking { sendListens(waiting) { asked += it.trackId; plan[it.trackId]?.let { e -> throw e } } }
        return sent to asked
    }

    @Test fun theWaitingListensGoOutOldestFirstAndThoseTheServerTookAreForgotten() {
        ListenLog(file()).apply { add(Listen("t1", 1)); add(Listen("t2", 2)); add(Listen("t3", 3)) }
        assertEquals(3 to listOf("t1", "t2", "t3"), send())
        assertEquals(emptyList<Listen>(), ListenLog(file()).all())
    }

    @Test fun aServerThatIsAwayKeepsTheListenAndThoseBehindItInTheirOrder() {
        ListenLog(file()).apply { add(Listen("t1", 1)); add(Listen("t2", 2)); add(Listen("t3", 3)) }
        assertEquals("it stops at the first that has to wait", 1 to listOf("t1", "t2"), send("t2" to IOException("no route")))
        assertEquals(listOf("t2", "t3"), ListenLog(file()).all().map { it.trackId })
        assertEquals("a server that fails is the same", 0 to listOf("t2"), send("t2" to ApiException(503, "busy")))
        assertEquals("and so is a sign-in it did not take just now", 0 to listOf("t2"), send("t2" to ApiException(401, "Not signed in.")))
        assertEquals(listOf("t2", "t3"), ListenLog(file()).all().map { it.trackId })
    }

    @Test fun aListenTheServerWillNotHaveIsLetGoAndTheRestGoOn() {
        ListenLog(file()).apply { add(Listen("gone", 1)); add(Listen("t2", 2)) }
        assertEquals("the song is no longer there: asking again changes nothing", 1 to listOf("gone", "t2"), send("gone" to ApiException(404, "No such song.")))
        assertEquals(emptyList<Listen>(), ListenLog(file()).all())
    }
}
