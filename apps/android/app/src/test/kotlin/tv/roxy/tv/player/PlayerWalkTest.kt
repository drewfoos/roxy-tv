package tv.roxy.tv.player

import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.random.Random

/**
 * A viewer who presses anything at any moment, on a line where anything can happen: random
 * walks over a player session, with what must hold after every step. The faults of
 * [PlayerMomentsTest] were all of one kind, two things meeting that nobody had thought of
 * together; this looks for the next ones.
 *
 * What holds after each step: the place shown is the one the viewer expects (it moves by
 * playing and by what they asked for, by nothing else, and is never 0:00 for a moment); every
 * stream asked for is of the episode they chose and begins there; every place reported to the
 * server is one the video was at; paused is paused. And at the end, with everything well
 * again: the video plays from that place, with its picture, at the quality and on the tracks
 * chosen, from the address in use, and nothing says otherwise any more.
 *
 * Each walk is made from its seed. A failure prints the seed and the steps;
 * `ROXY_PLAYER_WALK=<seed>` walks that one again, `ROXY_PLAYER_WALKS=<how many>` many more
 * (Gradle does not count these as inputs: `--rerun`).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerWalkTest(private val seed: Long) {
    // (A test a walk: each has an app of its own, or it would go by what the one before it left behind.)
    @Test fun whateverIsPressedWheneverThePlayerKeepsItsPlace() {
        val walk = Walk(seed)
        try { walk.go(steps = 30) } catch (e: Throwable) {
            throw AssertionError("seed $seed: ${e.message}\n    ${walk.steps.joinToString("\n    ")}", e.takeIf { it !is AssertionError })
        } finally { walk.close() }
    }

    private class Walk(private val seed: Long) {
        private val r = Random(seed)
        val steps = mutableListOf<String>()
        private val first = listOf(0, 40, 300, 700).random(r)
        private val startQuality = listOf("original", "original", "480").random(r)
        /** The episodes are on the phone: another quality comes from the server, and the file is there when that one goes. */
        private val phone = if (r.nextInt(3) == 0) listOf(setOf(1, 2, 3), setOf(1, 2, 3), setOf(1, 3), setOf(1, 2), setOf(1)).random(r).toMutableSet() else mutableSetOf()
        private val downloaded = phone.isNotEmpty()
        private val w = PlayerWorld(startQuality, start = first, settings = { it.copy(autoplay = true, nextCard = false) }, onPhone = phone.toSet(), beside = r.nextInt(4) != 0,
            // (Every other one as on a TV, whose player begins at once.)
            atHand = seed % 2 == 0L)
        private val s get() = w.session

        // ---- what the viewer knows ----
        private var item = 1
        private var at = first.toDouble()
        private var paused = false
        private var quality: String? = null
        private var sound: Int? = null
        private var subtitles: Int? = null
        private var speed = 1.0
        private var left = false
        /** Episodes whose own file has been open: until then the next one is on its way, and Next does nothing. */
        private val opened = mutableSetOf<Int>()
        /** Where each episode has been: a report may arrive later (sent once the server is back), never of another place. */
        private val been = mutableMapOf<Int, MutableList<ClosedFloatingPointRange<Double>>>()
        private var asks = 0
        private var reports = 0
        private var held = mutableSetOf<String>()
        private var elsewhere = false
        /** The server was away at some time: then nothing is asked of it for a while (what is reported waits in the queue, a stream stays on its address). */
        private var wasAway = false
        /** Episodes whose file was gone from the server at some time. */
        private val wereGone = mutableSetOf<Int>()
        /** Next was pressed: the player goes on now, or says that it looks for the next one and goes on once it has it. */
        private var wants = false
        private var wentAt = 0L

        fun close() = w.close()

        private fun ofItem(url: String) = "/s$item" in url || "/i$item/" in url

        private fun been(low: Double, high: Double) { been.getOrPut(item) { mutableListOf() } += (low - SLACK)..(high + SLACK) }
        private fun fail(what: String): Nothing = throw AssertionError("$what\n    (${w.mpv.asked.takeLast(4)}, mpv ${w.mpv.place}, says \"${s.osd}\", refused ${s.refused?.code})")
        private fun must(ok: Boolean, what: () -> String) { if (!ok) fail(what()) }

        /** One step: [what] is done, the server's answers come in, and all holds; the place goes from [at] to [to], by way of [through]. */
        private fun step(name: String, to: Double? = null, through: Double = 0.0, what: () -> Unit) {
            steps += name
            var before = at
            what()
            w.quiet()
            var want = to ?: at
            if (wants && s.itemId != "i$item") {
                val on = s.itemId!!.drop(1).toInt()
                must(on == item + 1 || (on in phone && (item + 1 until on).none { it in phone }) || (item + 1 until on).all { it in wereGone }) { "went from i$item to i$on, with $phone on the phone" }
                been(before, before + through)
                // (What was asked for before it went on was the last one's.)
                val asked = w.mpv.asked.drop(asks)
                val old = asked.takeWhile { "/s$on" !in it.url && "/i$on/" !in it.url }
                for (a in old) must(ofItem(a.url)) { "$a was opened, of another episode than i$item" }
                asks += old.size
                item = on; wants = false; paused = false; wentAt = android.os.SystemClock.elapsedRealtime()
                before = 0.0; want = 0.0
                w.mpv.asked.drop(asks).firstOrNull { ofItem(it.url) }?.let { must(it.url.startsWith("/") == (item in phone)) { "$it opened, with $phone on the phone" } }
            }
            steps[steps.size - 1] = "%-44s %s i$item %.1f%s".format(name, if (left) "away" else "    ", w.shown, if (w.pausedNow) " paused" else "")
            holds(before, want, want + through)
            at = w.shown
        }

        private fun holds(before: Double, low: Double, high: Double) {
            if (w.mpv.wereOpen.any { ofItem(it.url) }) opened += item
            must(s.itemId == "i$item") { "episode ${s.itemId} instead of i$item" }
            if (s.refused?.code == "file_gone") must(item in wereGone) { "says that i$item is gone from the server" }
            must(w.shown in (low - SLACK)..(high + SLACK)) { "shows %.1f, expected %.1f to %.1f".format(w.shown, low, high) }
            must(kotlin.math.abs(s.positionMs() / 1000.0 - w.shown) < SLACK) { "tells other devices ${s.positionMs()} ms, shows ${w.shown}" }
            been(minOf(before, low), maxOf(before, high))
            for (a in w.mpv.asked.drop(asks)) {
                must(ofItem(a.url)) { "$a was opened, of another episode than i$item" }
                // (A file may be on its way from where it was first asked for: the seek is made once it is open.)
                must(a.at in (minOf(before, low) - SLACK)..(maxOf(before, high) + SLACK) || (!a.conversion && been[item].orEmpty().any { a.at in it })) { "$a asked for from ${a.at}, the video is at %.1f to %.1f".format(low, high) }
                must("height=0" !in a.url) { "$a: a conversion to nothing" }
            }
            asks = w.mpv.asked.size
            val told = w.reports()
            for ((id, place) in told.drop(reports)) must(been[id.drop(1).toInt()].orEmpty().any { place in it }) { "$id reported at $place, where it never was" }
            reports = told.size
            if (paused && w.mpv.open && w.mpv.picture) must(w.pausedNow) { "plays, and was paused" }
        }

        // ---- the steps ----

        private fun hasFile() = w.mpv.open && !w.mpv.opening && ofItem(w.mpv.current?.url.orEmpty())

        private fun press(): Boolean {
            when (r.nextInt(12)) {
                0, 1, 2 -> { val t = r.nextInt(0, 1380).toDouble(); step("seek to $t", to = t) { s.actions.seekTo(t) } }
                3, 4 -> { val by = listOf(10, -10, 10, -10, 30).random(r); step("$by s", to = (at + by).coerceIn(0.0, 1439.0)) { s.actions.seekBy(by) } }
                5, 6 -> { val q = listOf("480", "720", "1080-light", "1080", "original").random(r); quality = q; step("quality $q") { s.actions.setQuality(q) } }
                7 -> { paused = !paused && ((s.refused == null && !waits()) || r.nextBoolean()); step(if (paused) "pause" else "play") { s.playPause(!paused) } }
                8 -> {
                    if (item >= 3 || !s.ui.hasNext) return false
                    if (item !in opened && wentAt > 0 && android.os.SystemClock.elapsedRealtime() - wentAt < 700) { step("next, again") { s.actions.next() }; return true }
                    been(at, at); wants = true
                    val was = item
                    step("next") { s.actions.next() }
                    must(item != was || s.osd in listOf(PlayerSession.FINDING_NEXT, PlayerSession.NEXT_NOT_KNOWN)) { "Next did nothing and said nothing" }
                }
                9 -> { if (!hasFile()) return false; val a = r.nextInt(1, 3); sound = a; subtitles = null; step("sound $a") { s.actions.selectAudio(a) } }
                10 -> { if (!hasFile()) return false; val n = r.nextInt(0, 3); subtitles = n; step("subtitles $n") { s.actions.selectSubtitle(n) } }
                11 -> { speed = listOf(1.0, 1.5, 2.0).random(r); step("speed $speed") { s.actions.setSpeed(speed) } }
            }
            return true
        }

        private fun waits() = s.osd.orEmpty().let { it.startsWith("Can't reach") || "press play" in it.lowercase() }

        /** The next thing mpv does with what it was asked for. */
        private fun mpvGoesOn(well: Boolean = false) {
            val no = if (w.mpv.opening) w.refusal() else null
            when {
                no != null -> step(if (no < 0) "the open fails (deleted)" else "the open fails ($no)") { w.mpv.refused(no.takeIf { it > 0 }) }
                w.mpv.opening && !well && w.mpv.current?.url?.startsWith("/") != true && r.nextInt(6) == 0 -> {
                    val status = listOf(null, null, 503, 500, 401, 403).random(r)
                    step("the open fails (${status ?: "nobody there"})") { w.mpv.refused(status) }
                }
                w.mpv.opening -> step("it opens") { w.mpv.opened() }
                w.mpv.open && !w.mpv.picture -> step("its picture") { w.mpv.picture() }
                else -> step("the old file is let go") { w.mpv.letGo() }
            }
        }

        private fun passes(ms: Long) {
            step("$ms ms", through = if (paused) 0.0 else ms / 1000.0) { w.idle(ms, step = 250) }
            if (ms >= 500) must(!w.mpv.moves || w.mpv.current?.let { ofItem(it.url) } == true) { "the episode before this one plays on" }
        }

        private fun around() {
            when (r.nextInt(14)) {
                0 -> if (w.mpv.picture && !w.mpv.current!!.url.startsWith("/")) step("the stream is lost") { w.mpv.lost() }
                1 -> { w.mpv.stall(true); step("nothing comes in") {} }
                2 -> step("it comes in again") { w.mpv.stall(false) }
                3 -> { val gone = !w.away; wasAway = true; step(if (gone) "the server is gone" else "the server is back") { w.away = gone } }
                4 -> { elsewhere = !elsewhere; step("another address") { moveTo(elsewhere) } }
                5 -> { step("the token is old") { for (n in 1..3) w.app.api.forgetMediaToken("s$n") } }
                6 -> { val p = listOf("/token", "/v1/sources/s1", "/v1/sources/s2", "/v1/stream/s1", "/v1/sources/s3", "/v1/items", "/v1/items", "/v1/items/i2", "/v1/items/i3").random(r); if (held.add(p)) step("no answer of $p") { w.hold(p) } }
                7 -> free()
                8 -> w.mpv.holdLetGo = !w.mpv.holdLetGo
                9 -> {
                    val n = r.nextInt(1, 4)
                    if (!downloaded) return
                    if (phone.remove(n)) step("i$n is deleted from the phone") { w.goesFromThePhone(n) } else { phone += n; step("i$n is on the phone") { w.comesToThePhone(n) } }
                }
                10, 11 -> {
                    val n = listOf(item, item, 1, 2, 3).random(r)
                    when (if (n in w.gone) 1 else r.nextInt(3)) {
                        0 -> { wereGone += n; step("i$n is deleted from the server") { w.goesFromTheServer(n) } }
                        1 -> { wereGone += n; step("i$n has another file on the server") { w.isReplaced(n) } }
                        2 -> step("i$n is written over on the server") { w.isReplaced(n, sameName = true) }
                    }
                }
                // (The other quality, opened beside what plays: see ChangeOver.)
                else -> if (w.lib.ahead != null) { val sec = listOf(-1.0, 0.0, 2.0, 5.0, 20.0).random(r); step(if (sec < 0) "the other one cannot be opened" else "$sec s of the other one are here") { w.lib.aheadHas(sec) } }
            }
        }

        private fun moveTo(other: Boolean) = runBlocking {
            w.app.prefs.saveSession(w.app.prefs.session.value.copy(serverUrl = if (other) w.server.url.replace("127.0.0.1", "localhost") else w.server.url))
        }

        private fun free() { if (held.isEmpty()) return; val p = held.toList(); held.clear(); step("the answers come") { p.forEach { w.free(it) } } }

        private fun leaves() {
            left = true; paused = true; wants = false // (nothing begins to play off screen)
            // As the page does it: its stop, then the surface goes.
            step("Home") { s.reportProgress("stop"); s.player.setPaused(true); s.hostStopped(); s.player.surfaceDestroyed(w.holder) }
        }

        private fun comesBack() {
            left = false
            step("back in the app") { s.hostStarted(); s.player.surfaceCreated(w.holder) }
        }

        fun go(steps: Int) {
            w.mpv.quickSeeks = r.nextBoolean()
            w.seeksGoByTheServer()
            w.mpv.refusalIsTheFile = seed % 2 == 0L
            w.lib.aheadHolds = listOf(0.0, 0.0, 20.0).random(r)
            step("opens at $first, $startQuality${if (downloaded) ", from the phone" else ""}") { s.player.surfaceCreated(w.holder) }
            repeat(steps) {
                when (r.nextInt(20)) {
                    in 0..6 -> if (left) passes(500) else press()
                    in 7..11 -> mpvGoesOn()
                    in 12..14 -> passes(listOf(100L, 700L, 3_000L, 9_000L, 22_000L).random(r))
                    15 -> if (left) comesBack() else if (r.nextInt(3) == 0) leaves()
                    16 -> if (left) comesBack() else { press(); press() }
                    else -> around()
                }
            }
            allIsWell()
        }

        /** Everything works again: the video has to end up where the viewer left it. */
        private fun allIsWell() {
            free()
            w.away = false; w.mpv.holdLetGo = false; w.mpv.quickSeeks = true
            w.lib.aheadHolds = 20.0; w.lib.aheadHas(20.0)
            for (n in w.gone.toList()) w.isReplaced(n)
            if (left) comesBack()
            step("all is well again") { w.mpv.letGo(); w.mpv.stall(false) }
            var good = 0
            var looks = 0
            while (good < 4) {
                // (Its file was looked for in vain: that is said, and the way is back.)
                if (s.refused?.code == "file_gone") { leavesAt(); return }
                must(looks++ < 400) { "it never plays again: spinner ${s.ui.buffering}, opening ${w.mpv.opening}, picture ${w.mpv.picture}, paused ${w.pausedNow} (wanted $paused)" }
                if (w.mpv.opening || (w.mpv.open && !w.mpv.picture)) { mpvGoesOn(well = true); good = 0; continue }
                if (s.refused != null || "press play" in s.osd.orEmpty().lowercase() && looks % 40 == 39) { paused = false; step("play") { s.playPause(true) }; good = 0; continue }
                passes(500)
                if (hasFile() && w.mpv.picture && !s.ui.buffering && s.osd == null && w.lib.ahead == null && (paused || !w.pausedNow)) good++ else good = 0
            }
            must(!w.mpv.black) { "the picture is black" }
            must(wasAway || w.mpv.current!!.url.startsWith("/") || w.app.prefs.session.value.serverUrl in w.mpv.current!!.url) { "plays from an address that is not in use any more" }
            val named = QualityOption.byKey(s.ui.qualityKey)
            must(w.mpv.current!!.url.let { if (w.mpv.current!!.conversion) "height=${named.height}&" in it && ("light=1" in it) == named.light else named.isOriginal }) { "the menu names ${s.ui.qualityKey}" }
            // (A download is played as it is once the server went, and a quality is not to be had from a server that is away.)
            quality?.takeIf { !downloaded }?.let { q -> must(s.ui.qualityKey == q || s.ui.qualityKey == "original") { "plays at ${s.ui.qualityKey}, chosen was $q" } }
            sound?.let { a -> must(s.ui.currentAid == a) { "sound ${s.ui.currentAid}, chosen was $a" } }
            subtitles?.let { n -> must(s.ui.currentSid == n) { "subtitles ${s.ui.currentSid}, chosen were $n" } }
            must(s.ui.speed == speed) { "speed ${s.ui.speed}, chosen was $speed" }
            if (!paused) {
                val from = at
                passes(3_000)
                must(at in (from + 2.0)..(from + 4.0)) { "three seconds on it went from $from to $at" }
            }
            leavesAt()
        }

        private fun leavesAt() {
            step("leaves") { s.reportProgress("stop") }
            // (An episode whose file was gone before it opened was never played: there is no place of it.)
            if (item !in opened && s.refused?.code == "file_gone") return
            // Sent, or in the queue on the phone that is sent when the server has been back for a while.
            fun saved() = w.queued().lastOrNull { it.first == "i$item" } ?: w.reports().lastOrNull { it.first == "i$item" }
            w.answers { at < 1.0 || saved()?.let { kotlin.math.abs(it.second - at) < SLACK } == true }
            if (at >= 1.0) must(saved()?.let { kotlin.math.abs(it.second - at) < SLACK } == true) { "saved ${saved()}, left at $at" }
        }
    }

    companion object {
        /** A file is opened at a whole second, and the clock of the page ticks twice a second. */
        private const val SLACK = 1.7

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "seed {0}")
        fun seeds(): List<Array<Any>> {
            System.getenv("ROXY_PLAYER_WALK")?.toLongOrNull()?.let { return listOf(arrayOf(it)) }
            val many = System.getenv("ROXY_PLAYER_WALKS")?.toLongOrNull() ?: 12L
            val from = System.getenv("ROXY_PLAYER_WALKS_FROM")?.toLongOrNull() ?: 1L
            return (from until from + many).map { arrayOf(it) }
        }
    }
}
