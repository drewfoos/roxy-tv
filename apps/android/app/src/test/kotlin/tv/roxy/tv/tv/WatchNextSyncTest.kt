package tv.roxy.tv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.tv.WatchNextSync.Row
import tv.roxy.tv.tv.WatchNextSync.Want
import java.io.File

/**
 * The TV launcher's Watch Next row follows the server's Continue Watching. It was written
 * only by the TV's own player: an episode finished on the phone or the web kept its
 * "Continue at 12:03" card, and one started elsewhere never appeared (Jellyfin's TV app
 * rebuilds the row from the server every hour and at every stop of the app). No TV here:
 * the rule is tested, and the calls that do it are read in the source.
 */
class WatchNextSyncTest {
    private fun plan(wants: List<Want>, rows: List<Row>, dismissed: Map<String, Long> = emptyMap()) = WatchNextSync.plan(wants, rows, dismissed)

    @Test fun aTitleStartedElsewhereIsAdded() {
        val p = plan(listOf(Want("e1", 600_000, 1_400_000, 5)), emptyList())
        assertEquals(listOf("e1"), p.write.map { it.itemId })
        assertEquals(emptyList<Row>(), p.delete)
    }

    @Test fun aTitleFinishedElsewhereGoes() {
        val row = Row("e1", 11, browsable = true, positionMs = 723_000)
        val p = plan(emptyList(), listOf(row))
        assertEquals(listOf(row), p.delete)
        assertEquals(emptyList<Want>(), p.write)
    }

    @Test fun aRowFollowsTheServersPositionAndIsLeftAloneWhenItHasIt() {
        val row = Row("e1", 11, browsable = true, positionMs = 723_000)
        assertEquals("watched further on the phone", listOf(900_000L), plan(listOf(Want("e1", 900_000)), listOf(row)).write.map { it.positionMs })
        val same = plan(listOf(Want("e1", 723_000)), listOf(row))
        assertEquals("nothing to write (the launcher's order is not shuffled every hour)", emptyList<Want>(), same.write)
        assertEquals(emptyList<Row>(), same.delete)
    }

    @Test fun aSecondRowOfATitleGoes() {
        val a = Row("e1", 11, browsable = true, positionMs = 1)
        val b = Row("e1", 12, browsable = true, positionMs = 1)
        assertEquals(listOf(b), plan(listOf(Want("e1", 1)), listOf(a, b)).delete)
    }

    @Test fun aRowTheViewerRemovedIsNotPutBackUntilItIsWatchedAgain() {
        val removed = Row("e1", 11, browsable = false, positionMs = 723_000)
        val first = plan(listOf(Want("e1", 723_000)), listOf(removed))
        assertEquals("the removed row goes", listOf(removed), first.delete)
        assertEquals("and is not written back", emptyList<Want>(), first.write)
        assertEquals("where the title stood is remembered", mapOf("e1" to 723_000L), first.dismissed)

        val later = plan(listOf(Want("e1", 723_000)), emptyList(), first.dismissed)
        assertEquals("an hour later, still not", emptyList<Want>(), later.write)
        assertEquals(first.dismissed, later.dismissed)

        val again = plan(listOf(Want("e1", 1_000_000)), emptyList(), later.dismissed)
        assertEquals("watched again: back on the row", listOf("e1"), again.write.map { it.itemId })
        assertEquals(emptyMap<String, Long>(), again.dismissed)
    }

    @Test fun aRemovalIsForgottenOnceTheTitleIsNoLongerInProgress() {
        assertEquals(emptyMap<String, Long>(), plan(emptyList(), emptyList(), mapOf("e1" to 723_000L)).dismissed)
        assertEquals("a removed row of a finished title is simply gone", emptyMap<String, Long>(), plan(emptyList(), listOf(Row("e2", 3, browsable = false, positionMs = 5))).dismissed)
    }

    @Test fun nothingAtZeroIsInProgress() = assertEquals(emptyList<Want>(), plan(listOf(Want("e1", 0)), emptyList()).write)

    // The calls that do it on a TV.
    @Test fun theTvSyncsAtItsStopOnANudgeAndEveryHour() {
        fun read(path: String) = File("src/main/kotlin/tv/roxy/tv/$path").readText()
        val main = read("MainActivity.kt")
        val stop = main.substring(main.indexOf("override fun onStop()")).substringBefore("super.onStop()")
        assertTrue("at the app's stop: $stop", "WatchNext.sync(app)" in stop)
        val app = read("RoxyApp.kt")
        assertTrue("the hourly job is asked for", "tv.roxy.tv.tv.WatchNextJob.schedule(this)" in app)
        assertTrue("a nudge (watch state changed) syncs", "items.changes.drop(1).debounce(3_000).collect { tv.roxy.tv.tv.WatchNext.sync(this@RoxyApp) }" in app)
        assertTrue("the job syncs", "WatchNext.sync(app)" in read("tv/WatchNextJob.kt"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("the job is declared for the scheduler", Regex("""android:name="\.tv\.WatchNextJob"[^>]*android:permission="android\.permission\.BIND_JOB_SERVICE"""").containsMatchIn(manifest))
        assertTrue("from the server's Continue Watching", "app.api.resume(" in read("tv/WatchNext.kt"))
    }
}
