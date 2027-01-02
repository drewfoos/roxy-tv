package tv.roxy.tv.listen

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ListenChoices
import tv.roxy.tv.api.ListenItemPage

/** The listening player's rules, without a sound: the web's (apps/web/src/listen/player.test.ts), and what a phone adds. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ListenPlayerTest {
    class Rig(val test: TestScope) {
        val clock = { START + test.testScheduler.currentTime }
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + Job())
        val server = FakeListen(clock)
        val engines = ArrayList<FakeEngine>()
        val engine: FakeEngine get() = engines.last()
        val said = ArrayList<Pair<String, (() -> Unit)?>>()
        var profile: String? = "p1"
        var network = true
        var usual = 1f
        var whyNot: Throwable? = null
        val kept = HashMap<String, ListenItemPage>()
        var changes = 0
        var began = 0
        private val context = ApplicationProvider.getApplicationContext<Context>()
        val places = ListenPlaces(context.getSharedPreferences("a", 0), context.getSharedPreferences("b", 0), { profile }, { id, p, mine -> server.place(id, p, mine) }, clock)
        fun player() = ListenPlayer(
            scope, { server }, places, { profile }, makeEngine = { FakeEngine(clock).also { engines += it } },
            copies = object : ListenPlayer.Copies {
                override fun page(id: String) = kept[id]
                override fun file(fileId: String) = kept.values.firstOrNull { k -> k.files.any { it.id == fileId } }?.let { "file:///kept/$fileId" }
            },
            look = { !server.away }, online = { !server.away }, hasNetwork = { network }, whyNot = { if (server.away) throw java.io.IOException("away"); whyNot },
            usualSpeed = { usual }, lineKnown = { server.next.mapNotNull { server.items[it]?.item } },
            say = { words, action -> said += words to action?.second }, changed = { changes++ }, begins = { began++ }, now = clock,
        )
        val player = player()
        fun pass(ms: Long) { test.advanceTimeBy(ms); test.runCurrent() }
        val now get() = player.state.value
        fun lastTold() = server.told.last()
    }

    private fun rig(run: Rig.() -> Unit) = runTest {
        val r = Rig(this)
        r.server.items["e1"] = episode("e1")
        r.server.items["e2"] = episode("e2")
        r.server.items["b1"] = book()
        try { r.run() } finally { r.scope.cancel() }
    }

    private fun near(want: Long, got: Long, by: Long = 1100) = assertTrue("$got is not near $want", kotlin.math.abs(want - got) <= by)

    // ---- where it begins

    @Test fun `at its beginning when it was never heard, or after the jingle where that is left out`() = rig {
        player.play("e1")
        assertTrue(now.playing)
        assertFalse(now.waiting)
        assertEquals(1, began)
        near(0, player.positionMs)
        server.items["e2"] = episode("e2", choices = ListenChoices(skipStartMs = 30_000))
        player.play("e2")
        near(30_000, player.positionMs)
    }

    @Test fun `a little before where it was left, the longer ago the more`() = rig {
        for ((ago, back) in listOf(1000L to 0L, 10_000L to 800L, 5 * MIN to 3000L, 120 * MIN to 15_000L, 30 * 60 * MIN to 30_000L)) {
            server.place("e1", 20 * MIN, agoMs = ago)
            player.play("e1")
            near(20 * MIN - back, player.positionMs, by = 50)
            player.close()
            places.drop("e1")
        }
    }

    @Test fun `at its beginning again when it was heard to its end, and where it is asked for`() = rig {
        server.place("e1", 60 * MIN, finished = true)
        player.play("e1")
        near(0, player.positionMs)
        assertNull("heard, while it plays again", now.item?.place)
        player.close()
        player.play("e1", atMs = 15 * MIN)
        near(15 * MIN, player.positionMs)
    }

    @Test fun `a book begins in the file the place is in, and every file is handed over`() = rig {
        server.place("b1", 25 * MIN)
        player.play("b1")
        assertEquals(listOf(0L, 20 * MIN, 40 * MIN), engine.parts.map { it.startMs })
        assertEquals(1, partAt(engine.parts, player.positionMs))
        near(25 * MIN, player.positionMs)
    }

    // ---- the place

    @Test fun `is told every ten seconds and at a pause, as it was then`() = rig {
        player.play("e1")
        pass(10_600)
        assertEquals("e1", lastTold().first)
        assertEquals("playing", lastTold().second.state)
        near(10_000, lastTold().second.positionMs)
        val had = server.told.size
        pass(5_000)
        assertEquals("told again before its time", had, server.told.size)
        player.pause()
        assertEquals("paused", lastTold().second.state)
        near(15_600, lastTold().second.positionMs)
        assertEquals(60 * MIN, lastTold().second.ofMs)
    }

    @Test fun `goes with what stops it from outside`() = rig {
        player.play("e1")
        pass(7_000)
        engine.takenAway()
        assertFalse(now.playing)
        assertEquals("paused", lastTold().second.state)
        near(7_000, lastTold().second.positionMs)
    }

    @Test fun `of the one before is told when another is played`() = rig {
        player.play("e1")
        pass(4_000)
        player.play("e2")
        assertEquals("e1" to "stopped", server.told.last { it.first == "e1" }.let { it.first to it.second.state })
        assertEquals("e2", now.item?.id)
    }

    @Test fun `is kept on the phone while the server is away, for each thing heard, and told when it is back`() = rig {
        kept["e1"] = episode("e1")
        kept["e2"] = episode("e2")
        server.away = true
        player.play("e1")
        assertTrue("a copy on the phone plays with the server away", now.playing)
        assertEquals("file:///kept/e1", engine.parts.single().uri)
        pass(5 * MIN)
        player.play("e2")
        pass(3 * MIN)
        player.pause()
        assertEquals(0, server.told.size)
        assertNotNull(places.of("e1"))
        pass(60 * MIN)
        server.away = false
        player.serverBack()
        val e1 = server.told.single { it.first == "e1" }.second
        near(5 * MIN, e1.positionMs)
        near(63 * MIN, e1.agoMs!!)
        near(3 * MIN, server.told.single { it.first == "e2" }.second.positionMs)
        assertNull("still waits to be told", places.of("e1"))
    }

    @Test fun `of a copy is the last one known with the server away, heard here or elsewhere`() = rig {
        kept["e1"] = episode("e1")
        server.place("e1", 30 * MIN)
        places.learn(server.items.getValue("e1").item)
        server.away = true
        player.play("e1")
        near(30 * MIN, player.positionMs)
        player.close()
        pass(1000)
        player.play("e1")
        near(30 * MIN, player.positionMs)
    }

    @Test fun `is there again at the next start, paused, with the server away too`() = rig {
        player.play("e1")
        pass(12 * MIN)
        server.away = true
        val next = player()
        next.profileIs("p1")
        assertEquals("e1", next.state.value.item?.id)
        assertFalse(next.state.value.playing)
        near(12 * MIN, next.positionMs, by = 11_000)
    }

    // A headset's Play with the app gone starts its service, and one that then has nothing to play is ended by Android, the app with it.
    @Test fun `can be gone on with at the next start only where it is put back then`() = rig {
        assertFalse("nothing was ever heard", player.resumable())
        player.play("e1")
        pass(12 * MIN)
        assertTrue(player.resumable())
        assertTrue("in the middle of it", player().resumable())
        player.seek(59 * MIN)
        pass(MIN)
        engine.ends()
        assertTrue("here it begins anew", player.resumable())
        val next = player()
        next.restore()
        assertNull("heard to its end: no bar for it", next.state.value.item)
        assertFalse(next.resumable())
    }

    @Test fun `told long ago gives way to the one of another device`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.pause()
        player.close()
        pass(10 * MIN)
        server.place("e1", 40 * MIN)
        player.play("e1")
        near(40 * MIN, player.positionMs)
    }

    @Test fun `a refusal to save it is said once, not every ten seconds`() = rig {
        server.refuses = ApiException(507, "full", errorCode = "disk_full")
        player.play("e1")
        pass(45_000)
        assertEquals(1, said.size)
        assertTrue(said.single().first.startsWith("Your place in \"Episode e1\" isn't being saved."))
    }

    @Test fun `what is left out at its end counts as its end`() = rig {
        server.items["e1"] = episode("e1", choices = ListenChoices(skipEndMs = 2 * MIN))
        player.play("e1", atMs = 57 * MIN)
        pass(62_000)
        assertFalse(now.playing)
        assertEquals(true, lastTold().second.finished)
        assertTrue(now.item!!.place!!.finished)
    }

    @Test fun `of what was marked as heard in a list is not said otherwise`() = rig {
        player.play("e1")
        pass(5_000)
        val had = server.told.size
        player.marked("e1")
        assertNull(now.item)
        pass(60_000)
        assertEquals(had, server.told.size)
        assertNull(places.known("e1"))
    }

    // ---- after a pause

    @Test fun `a long one begins a few seconds before, never before where one went by hand`() = rig {
        player.play("e1", atMs = 20 * MIN)
        pass(5 * MIN)
        player.pause()
        pass(5 * MIN)
        player.toggle()
        near(25 * MIN - 3000, player.positionMs, by = 50)
        player.pause()
        player.seek(30 * MIN)
        pass(90 * MIN)
        player.toggle()
        near(30 * MIN, player.positionMs, by = 50)
    }

    @Test fun `goes to where another device left it, says so, and can be put back`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.pause()
        pass(5 * MIN)
        server.place("e1", 30 * MIN)
        player.toggle()
        near(30 * MIN, player.positionMs)
        assertEquals("Moved to where you left off on another device", said.single().first)
        said.single().second!!()
        near(5 * MIN - 3000, player.positionMs)
    }

    @Test fun `an older place the server still says is not gone to`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.pause()
        pass(5 * MIN)
        server.place("e1", 30 * MIN, agoMs = 6 * MIN)
        player.toggle()
        near(5 * MIN - 3000, player.positionMs)
        assertEquals(0, said.size)
    }

    @Test fun `tells no place while the server is being asked, and the one it has then afterwards`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.pause()
        pass(5 * MIN)
        server.answersAfter = 15_000
        val had = server.told.size
        player.toggle()
        pass(12_000)
        assertEquals("told a place while asking", had, server.told.size)
        server.answersAfter = 0
        pass(5_000)
        assertTrue(server.told.size > had)
        near(5 * MIN + 12_000, lastTold().second.positionMs, by = 4000)
    }

    @Test fun `moved by hand while the server is being asked stays there`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.pause()
        pass(5 * MIN)
        server.place("e1", 30 * MIN)
        server.answersAfter = 3_000
        player.toggle()
        player.seek(50 * MIN)
        pass(4_000)
        near(50 * MIN + 4_000, player.positionMs)
        assertEquals(0, said.size)
    }

    @Test fun `a call holds it back, and it goes on a little before`() = rig {
        player.play("e1")
        pass(5 * MIN)
        engine.pause()
        engine.told!!.held(true)
        assertTrue(now.playing)
        assertFalse("the button says Pause over silence", now.pauses)
        pass(10 * MIN)
        engine.play()
        engine.told!!.held(false)
        near(5 * MIN - 3000, player.positionMs, by = 50)
        assertTrue(now.pauses)
    }

    // ---- moving in it

    @Test fun `ten back, thirty on, and never past either end`() = rig {
        player.play("e1", atMs = 5_000)
        player.skip(-ListenPlayer.BACK_MS)
        near(0, player.positionMs, by = 0)
        player.skip(ListenPlayer.AHEAD_MS)
        near(30_000, player.positionMs, by = 0)
        player.seek(59 * MIN + 50_000)
        player.skip(ListenPlayer.AHEAD_MS)
        near(60 * MIN - 500, player.positionMs, by = 0)
    }

    @Test fun `a chapter back is this one's beginning, and before its first seconds are over the one before`() = rig {
        player.play("e1", atMs = 12 * MIN)
        player.chapter(-1)
        near(10 * MIN, player.positionMs, by = 0)
        player.chapter(-1)
        near(0, player.positionMs, by = 0)
        player.chapter(1)
        player.chapter(1)
        near(40 * MIN, player.positionMs, by = 0)
        player.chapter(1)
        near(40 * MIN, player.positionMs, by = 0)
    }

    @Test fun `while paused it stays paused`() = rig {
        player.play("e1")
        player.pause()
        player.skip(ListenPlayer.AHEAD_MS)
        assertFalse(engine.playing)
        near(30_000, player.positionMs)
        assertEquals("paused", lastTold().second.state)
    }

    // ---- at its end

    @Test fun `is heard, and the next in line plays`() = rig {
        server.next = listOf("e1", "e2")
        player.play("e1", atMs = 59 * MIN)
        pass(MIN)
        engine.ends()
        assertEquals(true, server.told.first { it.second.finished == true }.let { it.first == "e1" })
        assertEquals("e2", now.item?.id)
        assertTrue(now.playing)
    }

    @Test fun `stops when nothing is in line, and begins anew at the next press`() = rig {
        player.play("e1", atMs = 59 * MIN)
        pass(MIN)
        engine.ends()
        assertFalse(now.playing)
        assertEquals("e1", now.item?.id)
        pass(MIN)
        player.toggle()
        near(0, player.positionMs)
        assertTrue(now.playing)
        assertNull(now.item?.place)
    }

    @Test fun `with the server away the next that is on the phone plays`() = rig {
        server.items["e3"] = episode("e3")
        server.next = listOf("e2", "e3")
        kept["e1"] = episode("e1")
        kept["e3"] = episode("e3")
        server.away = true
        player.play("e1", atMs = 59 * MIN)
        pass(MIN)
        engine.ends()
        assertEquals("e3", now.item?.id)
        assertTrue(places.of("e1")!!.finished)
    }

    // ---- the sleep timer

    @Test fun `gets quieter in its last seconds, stops it, and the next press is as loud as before`() = rig {
        player.play("e1")
        player.sleepIn(15)
        pass(15 * MIN - 5_000)
        assertTrue("it is at ${engine.volume}", engine.volume in 0.3f..0.7f)
        assertTrue(now.playing)
        pass(6_000)
        assertFalse(now.playing)
        assertNull(now.sleep)
        assertEquals("The sleep timer stopped it", said.last().first)
        player.toggle()
        assertEquals(1f, engine.volume)
    }

    @Test fun `at the end of the chapter, not at a jump into another`() = rig {
        player.play("e1", atMs = 9 * MIN)
        player.setSleep(Sleep.Chapter)
        player.chapter(1)
        pass(5_000)
        assertTrue("a jump by hand stopped it", now.playing)
        player.seek(39 * MIN)
        pass(MIN + 1000)
        assertFalse(now.playing)
        assertEquals("Stopped at the end of the chapter", said.last().first)
    }

    @Test fun `at its end the next in line does not play`() = rig {
        server.next = listOf("e2")
        player.play("e1")
        player.setSleep(Sleep.End)
        engine.ends()
        assertEquals("e1", now.item?.id)
        assertFalse(now.playing)
        assertNull(now.sleep)
    }

    // ---- the speed

    @Test fun `is the show's own, kept for it, and the usual one where it has none`() = rig {
        usual = 1.2f
        player.play("e1")
        assertEquals(1.2f, engine.speed)
        player.setSpeed(1.5f)
        player.setSpeed(1.75f)
        pass(1000)
        assertEquals(listOf("s1" to 1.75f), server.chosen.map { it.first to it.second.speed })
        assertEquals(1.75f, engine.speed)
        server.items["e2"] = episode("e2", choices = ListenChoices(speed = 2f))
        player.play("e2")
        assertEquals(2f, engine.speed)
        assertEquals("""{"speed":1.1}""", tv.roxy.tv.api.ListenChange(speed = ListenPlayer.stepped(1.1f)).asJson())
    }

    private fun Rig.speeds() = server.chosen.mapIndexed { i, (about, what) -> Triple(about, what.speed, server.chosenFor[i]) }

    @Test fun `it waits for the last press, not for the first`() = rig {
        player.play("e1")
        for (v in listOf(1.3f, 1.4f, 1.5f)) { player.setSpeed(v); pass(400) }
        assertEquals(0, server.chosen.size)
        pass(300)
        assertEquals(listOf(Triple("s1", 1.5f, "p1")), speeds())
    }

    @Test fun `chosen just before the profile is switched it is saved for the one who chose it`() = rig {
        player.profileIs("p1")
        player.play("e1")
        player.setSpeed(1.5f)
        profile = "p2"
        player.profileIs("p2")
        pass(1000)
        assertEquals(listOf(Triple("s1", 1.5f, "p1")), speeds())
    }

    @Test fun `of one show it is not lost when another one's is chosen right after it`() = rig {
        player.play("e1")
        player.setSpeed(1.5f)
        player.play("b1")
        player.setSpeed(2f)
        pass(1000)
        assertEquals(listOf(Triple("s1", 1.5f, "p1"), Triple("b1", 2f, "p1")), speeds())
    }

    @Test fun `two profiles one after the other, each with its own in the player, keep what each chose`() = rig {
        player.profileIs("p2").also { profile = "p2" }
        player.play("b1")
        pass(5 * MIN)
        profile = "p1"
        player.profileIs("p1")
        player.play("e1")
        player.setSpeed(1.5f)
        profile = "p2"
        player.profileIs("p2") // (puts the book back, without a word to the server)
        assertEquals("b1", now.item?.id)
        player.setSpeed(2f)
        pass(1000)
        assertEquals(listOf(Triple("s1", 1.5f, "p1"), Triple("b1", 2f, "p2")), speeds())
    }

    @Test fun `chosen just before another episode of the show is played it is that one's too`() = rig {
        player.play("e1")
        player.setSpeed(1.5f)
        player.play("e2")
        assertEquals("e2", now.item?.id)
        assertEquals(1.5f, now.speed)
        assertEquals(1.5f, engine.speed)
    }

    @Test fun `still on its way it is the next episode's too, which does not wait for it`() = rig {
        server.choosesAfter = 20_000
        player.play("e1")
        player.setSpeed(1.5f)
        pass(5_000) // (sent, and not answered for)
        assertEquals(0, server.chosen.size)
        player.play("e2")
        assertEquals("at once", "e2", now.item?.id)
        assertEquals(1.5f, now.speed)
        assertEquals(1.5f, engine.speed)
        assertEquals(1.5f, now.item?.choices?.speed)
        pass(20_000)
        assertEquals(1, server.chosen.size)
        assertEquals(1.5f, now.speed)
        player.play("b1")
        assertEquals("another one is heard as it was chosen for that one", 1f, now.speed)
    }

    @Test fun `an answer made before the speed was saved, and come after it, does not bring the old one back`() = rig {
        server.choosesAfter = 2_000
        player.play("e1")
        player.setSpeed(1.5f)
        pass(1_000)
        server.answersAfter = 5_000
        player.play("e2")
        pass(3_000)
        assertEquals("saved meanwhile", 1, server.chosen.size)
        assertEquals("e1", now.item?.id)
        pass(3_000)
        assertEquals("e2", now.item?.id)
        assertEquals(1.5f, now.speed)
    }

    @Test fun `chosen while the server is asked for the place after a pause it stays, also at the next start`() = rig {
        player.play("e1")
        pass(10_000)
        player.pause()
        pass(60_000)
        server.answersAfter = 3_000
        player.toggle()
        player.setSpeed(1.5f)
        pass(3_500)
        assertEquals(1.5f, now.item?.choices?.speed)
        pass(1_000)
        player.pause()
        val next = player()
        next.restore()
        assertEquals(1.5f, next.state.value.speed)
    }

    @Test fun `once saved, what another device chooses after it counts`() = rig {
        player.play("e1")
        player.setSpeed(1.5f)
        pass(1_000)
        assertEquals(listOf(Triple("s1", 1.5f, "p1")), speeds())
        server.items["e2"] = episode("e2", choices = ListenChoices(speed = 2f))
        player.play("e2")
        assertEquals(2f, now.speed)
    }

    @Test fun `the answer to an earlier choice does not let go of a later one that waits`() = rig {
        server.choosesAfter = 2_000
        player.play("e1")
        player.setSpeed(1.5f)
        pass(2_200)
        player.setSpeed(1.6f)
        pass(500)
        assertEquals("the first is answered for, the second not sent yet", listOf(Triple("s1", 1.5f, "p1")), speeds())
        player.play("e2")
        assertEquals("e2", now.item?.id)
        assertEquals(1.6f, now.speed)
    }

    @Test fun `not saved it is said, and the next episode is as the server has it`() = rig {
        player.play("e1")
        player.setSpeed(1.5f)
        server.refuses = ApiException(500, "It broke.")
        pass(1_000)
        assertEquals(0, server.chosen.size)
        assertTrue(said.map { it.first }.toString(), said.single().first.startsWith("The speed wasn't saved."))
        server.refuses = null
        player.play("e2")
        assertEquals("e2", now.item?.id)
        assertEquals(1f, now.speed)
    }

    @Test fun `it goes out in the order it was chosen, and a page can wait for it`() = rig {
        player.play("e1")
        server.answersAfter = 3_000
        player.setSpeed(1.5f)
        pass(700)
        player.setSpeed(1.6f)
        var saved = false
        scope.launch { player.speedSaved(); saved = true }
        pass(2_000)
        assertEquals("nothing answered yet", 0, server.chosen.size)
        pass(1_000)
        assertEquals(listOf(1.5f), server.chosen.map { it.second.speed })
        assertFalse(saved)
        pass(3_000)
        assertEquals(listOf(1.5f, 1.6f), server.chosen.map { it.second.speed })
        assertTrue(saved)
    }

    @Test fun `chosen just before signing out it is nobody's any more, and no failure is said`() = rig {
        player.profileIs("p1")
        player.play("e1")
        player.setSpeed(1.5f)
        profile = null
        player.profileIs(null)
        pass(1000)
        assertEquals(0, server.chosen.size)
        assertEquals(0, said.size)
    }

    // ---- when it will not play

    @Test fun `is tried again by itself where nothing is wrong with the file, and given up at the same spot, with the place kept`() = rig {
        player.play("e1", atMs = 20 * MIN)
        pass(30_000)
        engine.fails()
        assertTrue(now.playing)
        assertEquals(2, engine.loads)
        near(20 * MIN + 30_000, player.positionMs)
        engine.fails()
        engine.fails()
        assertFalse(now.playing)
        assertEquals("This can't be played on this phone.", now.error)
        near(20 * MIN + 30_000, player.positionMs)
        near(20 * MIN + 30_000, places.known("e1")!!.positionMs)
        player.toggle()
        assertNull(now.error)
        assertTrue(now.playing)
    }

    @Test fun `a bad spot that sounds for a moment each time is given up too`() = rig {
        player.play("e1", atMs = 20 * MIN)
        pass(30_000)
        engine.fails()
        pass(3_000)
        engine.fails()
        pass(3_000)
        assertTrue(now.playing)
        engine.fails()
        assertFalse(now.playing)
        assertEquals("This can't be played on this phone.", now.error)
    }

    @Test fun `failures minutes apart are each tried again`() = rig {
        player.play("e1")
        for (i in 1..6) {
            pass(2 * MIN)
            engine.fails()
            assertTrue("the ${i}th, two minutes after the one before", now.playing)
        }
        assertNull(now.error)
    }

    @Test fun `says what the server says of it`() = rig {
        player.play("e1")
        whyNot = ApiException(502, "gone", errorCode = "listen_gone")
        engine.fails()
        assertEquals("Its server doesn't have this any more.", now.error)
    }

    @Test fun `with the server away it says so, and goes on by itself when it is back`() = rig {
        player.play("e1")
        pass(5_000)
        server.away = true
        engine.fails()
        assertFalse(now.playing)
        assertEquals("Roxy isn't answering. It goes on by itself.", now.error)
        pass(MIN)
        server.away = false
        player.serverBack()
        assertTrue(now.playing)
        assertNull(now.error)
    }

    @Test fun `paused by hand meanwhile, it does not go on when the server is back`() = rig {
        player.play("e1")
        server.away = true
        engine.fails()
        player.dismissError()
        server.away = false
        player.serverBack()
        assertFalse(now.playing)
    }

    @Test fun `no sound for half a minute is looked into, and not waited for without end`() = rig {
        player.play("e1")
        player.close()
        engine.dry = true
        player.play("e2")
        assertTrue(now.waiting)
        pass(31_000)
        assertEquals("it was not loaded again", 3, engine.loads)
        pass(3 * MIN)
        assertFalse(now.playing)
        assertEquals("It isn't coming through. Try again in a moment.", now.error)
    }

    @Test fun `what is gone is said, and nothing hangs`() = rig {
        player.play("nothing")
        assertNull(now.opening)
        assertEquals(1, said.size)
        server.away = true
        player.play("e1")
        assertNull(now.opening)
        assertEquals("Can't reach Roxy, and that isn't on this phone.", said.last().first)
    }

    // ---- putting it away

    @Test fun `put away it keeps the place, and can be taken back`() = rig {
        player.play("e1")
        pass(5 * MIN)
        val back = player.close()
        assertNull(now.item)
        assertEquals("stopped", lastTold().second.state)
        assertNull(places.last)
        back()
        assertEquals("e1", now.item?.id)
        assertFalse(now.playing)
        near(5 * MIN, player.positionMs)
    }

    @Test fun `another profile does not go on with it, and the first one gets it back`() = rig {
        player.profileIs("p1")
        player.play("e1")
        pass(5 * MIN)
        profile = "p2"
        player.profileIs("p2")
        assertNull(now.item)
        assertFalse(engine.playing)
        profile = "p1"
        player.profileIs("p1")
        assertEquals("e1", now.item?.id)
        near(5 * MIN, player.positionMs, by = 11_000)
    }

    @Test fun `of two presses the last one is what plays, whichever answer comes first`() = rig {
        server.answersAfter = 5_000
        player.play("e1")
        pass(1_000)
        server.answersAfter = 0
        player.play("e2")
        pass(10_000)
        assertEquals("e2", now.item?.id)
        assertNull(now.opening)
    }

    @Test fun `the one that plays, pressed again while another is on its way, plays on`() = rig {
        for (there in listOf(true, false)) {
            player.play("e1")
            server.answersAfter = 5_000
            player.play(if (there) "e2" else "gone")
            pass(1_000)
            assertNotNull(now.opening)
            player.play("e1", atMs = 10 * MIN)
            assertNull(now.opening)
            pass(10_000)
            assertEquals("e1", now.item?.id)
            assertTrue(now.playing && engine.playing)
            near(10 * MIN + 10_000, player.positionMs)
            assertEquals("and nobody is told of what became of the other", 0, said.size)
            server.answersAfter = 0
        }
        assertEquals("loaded once", 1, engine.loads)
    }

    @Test fun `held by a call, its Play pressed while another is on its way is for it`() = rig {
        player.play("e1")
        pass(5_000)
        server.answersAfter = 5_000
        player.play("e2")
        engine.told?.held(true)
        player.toggle()
        pass(10_000)
        assertEquals("e1", now.item?.id)
    }

    @Test fun `there and back and there again the last one plays`() = rig {
        player.play("e1")
        server.answersAfter = 5_000
        player.play("e2")
        player.play("e1")
        player.play("e2")
        pass(10_000)
        assertEquals("e2", now.item?.id)
        assertTrue(now.playing)
    }

    @Test fun `pressed twice for two moments of it, it begins at the second`() = rig {
        server.answersAfter = 2_000
        player.play("e1")
        pass(1_000)
        player.play("e1", atMs = 10 * MIN)
        pass(1_500)
        assertNull("the first press plays nothing any more", now.item)
        pass(5_000)
        near(10 * MIN + 4_500, player.positionMs)
        assertEquals(1, engine.loads)
    }

    @Test fun `what was asked for plays, also when the one before ends meanwhile`() = rig {
        server.items["e3"] = episode("e3")
        server.next = listOf("e3")
        player.play("e1", atMs = 59 * MIN)
        server.answersAfter = 5_000
        player.play("e2")
        pass(1_000)
        engine.ends()
        assertEquals("e2", now.opening)
        pass(20_000)
        assertEquals("e2", now.item?.id)
        assertTrue(now.playing)
        assertTrue("the first was heard to its end", server.told.any { it.first == "e1" && it.second.finished == true })
    }

    @Test fun `takes the chapters and the length once the server has measured them, without a stop`() = rig {
        server.items["e1"] = episode("e1", lengthMs = 50 * MIN, chapters = emptyList(), measured = false)
        player.play("e1")
        pass(2_000)
        server.items["e1"] = episode("e1").copy(place = server.items["e1"]!!.place)
        pass(5_000)
        assertEquals(3, now.item?.chapters?.size)
        assertEquals(60 * MIN, now.item?.lengthMs)
        assertEquals(1, engine.loads)
        assertTrue(now.playing)
    }

    @Test fun `its service gone, what was open stays, and plays on at the next press`() = rig {
        player.play("e1")
        pass(5 * MIN)
        player.letGo()
        assertTrue(engine.released)
        assertFalse(now.playing)
        player.toggle()
        assertEquals(2, engines.size)
        near(5 * MIN, player.positionMs)
        assertTrue(engine.playing)
    }

    companion object {
        private const val START = 1_798_800_000_000L
    }
}
