package tv.roxy.tv.music

import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.random.Random

/**
 * A listener who presses anything at any moment, on a line where anything can happen: random
 * walks over the phone's music whole ([MusicWorld]: the app's queue, the player's service, a
 * server, a loudspeaker), with what must hold all along.
 *
 * What holds: what is heard is the song the page names, at the place it says; a song is heard
 * from where it was left on, nothing of it left out or twice, and the one after it is the
 * queue's next; paused (by a press, a call, headphones pulled, a video) is silent at once; the queue
 * changes by presses only and the player has the same one. And at the end, with everything
 * well again: the music that is meant to play sounds, Play and Pause do what they say,
 * nothing is still said to be wrong, and each play heard for half its song or more is one
 * listen, no other is.
 *
 * Each walk is made from its seed. A failure prints the seed and the steps;
 * `ROXY_MUSIC_WALK=<seed>` walks that one again (with `ROXY_MUSIC_LOG=1`, its log),
 * `ROXY_MUSIC_WALKS=<how many>` or `=<from>-<to>` many more (Gradle does not count these as inputs: `--rerun`).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PacedAudioTrack::class, MusicClock::class])
@LooperMode(LooperMode.Mode.PAUSED)
class MusicWalkTest(private val seed: Long) {
    @Test fun whateverIsPressedWheneverTheMusicIsWhatThePageSays() {
        val walk = Walk(seed)
        try { walk.go(steps = 40) } catch (e: Throwable) {
            throw AssertionError("seed $seed: ${e.message}\n    ${walk.steps.joinToString("\n    ")}", e.takeIf { it !is AssertionError })
        } finally { walk.close() }
    }

    /** One play of a song: which seconds of it were heard. */
    private class Play(val song: Int) { val seconds = sortedSetOf<Int>() }

    private class Walk(seed: Long) {
        private val r = Random(seed)
        val steps = mutableListOf<String>()
        private val count = 3 + r.nextInt(7)
        private val lengths = (0..count).map { 6 + r.nextInt(40) }
        private val autoplay = r.nextInt(4) == 0
        /** In every second walk some songs are of another sample rate: each change of it is a sound output of its own. */
        private val rates = (0..count).map { if (seed % 2 == 0L && it % 3 == 0) 6_000 else SongServer.RATE }
        private val w = MusicWorld(count, { lengths[it] }, autoplay, { rates[it] }).also { it.server.radio = (1..count).shuffled(r) }
        private val m get() = w.music
        fun close() = w.close()

        // ---- what the listener knows ----
        /** The music is meant to play. */
        private var wants = false
        /** Since when that (or what plays) was changed by hand. */
        private var pressedAt = 0L
        /** A call (or another app for a moment) has the sound. */
        private var held = false
        private var queue: List<Long> = emptyList()
        private val plays = mutableListOf<Play>()
        /** The entry of the queue that was heard last. */
        private var playedKey: Long? = null
        /** The songs the server would not send at some time, and since when. */
        private val goneAt = mutableMapOf<String, Long>()
        /** When the server could last not be reached. */
        private var badLineAt = -1_000_000L
        /** The song is on the phone (or was a moment ago: what plays from its copy plays on). */
        private fun here(id: String) = w.app.keptSongs.index.value.isKept(id) || w.now - (letGoAt[id] ?: -1_000_000L) < 60_000
        private val letGoAt = mutableMapOf<String, Long>()
        private var newPlay = false
        private var other = false
        /** What was heard was taken in up to here. */
        private var takenIn = 0L
        private var lastSong = 0
        private var lastSecond = -1
        /** The last thing heard may be followed by something else than its next second. */
        private var jumped = true
        private var waitsSince = 0L
        /** The queue played to its end. */
        private var ended = false
        private var endedAt = 0L

        private fun fail(what: String): Nothing {
            val n = m.now.value
            throw AssertionError("$what, at ${w.now / 1000.0}\n    page: ${n.track?.id} ${if (n.playing) "playing" else if (n.loading) "loading" else "paused"} ${n.index + 1}/${n.count} at ${m.positionMs}, wants=$wants held=$held note=${m.note.value}" +
                "\n    queue ${w.inQueue()} player ${if (w.serviceUp) w.inPlayer() else "none"}\n    heard ${Speaker.heard.takeLast(40)}\n    plays ${plays.map { "${it.song}: ${it.seconds.size}" }}\n    listens ${w.server.listens.map { it.first }} waiting ${w.app.listens.all().map { it.trackId }}")
        }

        private fun step(name: String, what: () -> Unit) {
            steps += "%8.1f  # %s".format(w.now / 1000.0, name)
            Speaker.catchUp(); listen()
            // (What still came out of the loudspeaker while it was done is of the music as it was before.)
            val before = jumped to newPlay
            jumped = false; newPlay = false
            what()
            w.settle(); Speaker.catchUp()
            val after = jumped to newPlay
            jumped = before.first; newPlay = before.second
            listen()
            jumped = jumped || after.first; newPlay = newPlay || after.second
            pressedAt = w.now
            // (At the queue's end it stands ready to play: dragged back, or gone back a song, it does.)
            if (ended && w.serviceUp && w.exo.playbackState != androidx.media3.common.Player.STATE_ENDED) { ended = false; wants = wants || w.exo.playWhenReady; newPlay = true }
            queue = m.queue.value.entries.map { it.key }
        }

        /** Takes in what was heard since the last look. */
        private fun listen() {
            val all = Speaker.since(takenIn)
            for (s in all) {
                val from = if (s.began < takenIn) lastSecond.takeIf { it in s.from..s.to } ?: s.from else s.from
                val follows = s.song == lastSong && (from == lastSecond || from == lastSecond + 1)
                // (The last of what played before the press still comes out of the loudspeaker.)
                if ((jumped || newPlay) && follows && s.ended < pressedAt + 300) { plays.lastOrNull()?.seconds?.addAll(from..s.to); lastSecond = s.to; continue }
                val begins = from == 0 && s.song != lastSong
                val again = from == 0 && s.song == lastSong && lastSecond >= lengths[s.song] - 1
                if (!jumped && !newPlay && !follows && !begins && !again) fail("song $lastSong was at second $lastSecond, then song ${s.song} was heard from second $from")
                if (!jumped && !newPlay && begins && !again) wentOn(s.song)
                if (newPlay || plays.isEmpty() || plays.last().song != s.song || (again && !follows)) { plays += Play(s.song); newPlay = false }
                plays.last().seconds += (from..s.to)
                playedKey = m.queue.value.current?.key.takeIf { m.queue.value.current?.track?.id == "t${s.song}" }
                lastSong = s.song; lastSecond = s.to; jumped = false
            }
            takenIn = w.now
        }

        /**
         * By itself the music went on to song [to]: the one before was heard to its end, or is one
         * the server will not send (or cannot, and [to] is on the phone), and so is every song
         * between the two in the queue.
         */
        private fun wentOn(to: Int) {
            val withoutTheServer = here("t$to") && w.now - badLineAt < 60_000
            fun gone(id: String) = !w.app.keptSongs.index.value.isKept(id) && (id in goneAt || withoutTheServer)
            if (lastSecond < lengths[lastSong] - 1 && !gone("t$lastSong")) fail("song $lastSong was left at second $lastSecond of ${lengths[lastSong]} for song $to, by itself")
            val q = m.queue.value
            val was = q.entries.indexOfFirst { it.key == playedKey }
            if (was < 0) return
            var i = was
            repeat(q.entries.size) {
                i = (i + 1) % q.entries.size
                if (q.entries[i].track.id == "t$to") return
                if (!gone(q.entries[i].track.id)) fail("song $to was gone to by itself, past ${q.entries[i].track.id}")
            }
        }

        /** [ms] go by, with all that holds held at every quarter of a second. */
        private fun time(ms: Long) {
            var gone = 0L
            while (gone < ms) {
                w.run(250); gone += 250
                look()
            }
        }

        /** A song that failed while a call held the music gave the sound up: nothing begins over the call, or after it, until Play (MA-5). */
        private fun lostInTheCall() { if (held && w.serviceUp && w.exo.playbackState == androidx.media3.common.Player.STATE_IDLE) { wants = false; held = false } }

        private fun look() {
            lostInTheCall()
            val since = w.now - pressedAt
            if (w.server.line != SongServer.Line.Well) badLineAt = w.now
            val sound = Speaker.since(w.now - 100).lastOrNull()
            val n = m.now.value
            listen()
            // (Autoplay's songs may come a little after the queue's end, and the music goes on with them.)
            if (sound != null && ended && autoplay && w.now - endedAt < 62_000 && w.exo.playbackState != androidx.media3.common.Player.STATE_ENDED) { ended = false; wants = true }
            if (sound != null) {
                if ((!wants || held) && since > 200) fail("there is sound though nothing is meant to play")
                if (since > 500 && "t${sound.song}" != n.track?.id && Speaker.since(w.now - 1000).map { it.song }.distinct().size == 1 && sound.to < lengths[sound.song] - 1) fail("song ${sound.song} is heard and the page names ${n.track?.id}")
                if (since > 500 && "t${sound.song}" == n.track?.id && kotlin.math.abs(m.positionMs / 1000 - sound.to) > 1 && lengths[sound.song] - sound.to > 1 && sound.to > 1) fail("song ${sound.song} is heard at ${sound.to} s and the page says ${m.positionMs} ms")
            }
            val keys = m.queue.value.entries.map { it.key }
            if (if (autoplay) keys.take(queue.size) != queue else keys != queue) fail("the queue changed by itself")
            queue = keys
            // It waits, and nothing says for what.
            val waits = wants && !held && sound == null
            if (!waits || m.note.value != null) waitsSince = w.now
            else if (w.now - maxOf(waitsSince, pressedAt) > 30_000) fail("nothing is heard for half a minute and nothing says why")
            // It stopped after songs that could not be played, and said so.
            if (wants && !n.playing && !n.loading && saysNotPlayed(m.note.value.orEmpty())) wants = false
            // The music stopped by itself: at the queue's end.
            if (wants && w.serviceUp && w.exo.playbackState == androidx.media3.common.Player.STATE_ENDED) { wants = false; ended = true; endedAt = w.now }
        }

        private fun some(): List<tv.roxy.tv.api.MusicTrack> = w.songs.shuffled(r).take(1 + r.nextInt(count))
        private fun begun() { wants = true; newPlay = true; jumped = true }

        /** Another app's sound: the music hears of it only while the sound is its own. */
        private fun focus(change: Int): Boolean {
            val a = shadowOf(w.app.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            val q: AudioFocusRequest = a.lastAudioFocusRequest?.audioFocusRequest ?: return false
            if (q === a.lastAbandonedAudioFocusRequest) return false
            val listener = AudioFocusRequest::class.java.getMethod("getOnAudioFocusChangeListener").invoke(q) as AudioManager.OnAudioFocusChangeListener
            listener.onAudioFocusChange(change)
            return true
        }

        private val sounding get() = m.now.value.playing

        fun go(steps: Int) {
            // Some have songs on the phone.
            if (r.nextBoolean()) some().let { l -> step("${l.map { it.id }} are on the phone") { w.app.keptSongs.keep(l); w.until(5_000) { l.all { here(it.id) } } } }
            w.startService()
            repeat(steps) {
                if (!w.serviceUp) w.startService()
                val n = m.now.value
                val q = m.queue.value.entries
                when (r.nextInt(if (n.active) 39 else 3)) {
                    0, 1, 2 -> some().let { l -> val i = r.nextInt(l.size); step("press ${l[i].id} of ${l.map { it.id }}") { m.play(l, i); begun(); held = false } }
                    3, 4 -> { val on = m.queue.value.nextIndex(n.repeat, auto = false) != null; step("next") { m.next(); if (on) { jumped = true; newPlay = true } } }
                    5 -> { val on = m.queue.value.nextIndex(n.repeat, auto = false) != null; step("next on the lock screen") { w.controls.seekToNext(); if (on) { jumped = true; newPlay = true } } }
                    6 -> step("previous") { m.previous(); jumped = true; newPlay = true }
                    7 -> step("previous on the lock screen") { w.controls.seekToPrevious(); jumped = true; newPlay = true }
                    8, 9, 10 -> toggle()
                    11 -> { val at = r.nextLong(lengths[n.track!!.id.drop(1).toInt()] * 1000L); step("drag to ${at / 1000} s") { m.seekTo(at); jumped = true }
                        // It stands there, whatever the song was doing: playing, paused, on its way, not asked for yet.
                        if (m.now.value.track?.id == n.track.id && kotlin.math.abs(m.positionMs - at) > 1_500) fail("dragged to $at, and it stands at ${m.positionMs}") }
                    12 -> { val i = r.nextInt(q.size); step("row ${i + 1} of the queue") { m.jump(i); newPlay = true; jumped = true; wants = true; held = false } }
                    13 -> step("shuffle ${!n.shuffled}") { m.shuffle(!n.shuffled) }
                    14 -> step("repeat") { m.cycleRepeat() }
                    15 -> some().let { l -> step("play next ${l.map { it.id }}") { m.playNext(l) } }
                    16 -> some().let { l -> step("add ${l.map { it.id }}") { m.playLast(l) } }
                    17 -> { val i = r.nextInt(q.size); step("take out ${i + 1}") { m.removeAt(i); if (i == n.index) { jumped = true; newPlay = true }; if (!m.now.value.active) wants = false } }
                    18 -> { val a = r.nextInt(q.size); val b = r.nextInt(q.size); step("move ${a + 1} to ${b + 1}") { m.move(a, b) } }
                    19 -> step("a call") { if (focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) && wants) held = true }
                    20 -> if (held) step("the call ends") { lostInTheCall(); focus(AudioManager.AUDIOFOCUS_GAIN); held = false }
                    21 -> step("another app plays") { if (focus(AudioManager.AUDIOFOCUS_LOSS)) { wants = false; held = false } }
                    22 -> step("headphones pulled") { w.app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); if (wants && !held) wants = false }
                    23 -> step("a video") { m.giveWay(); wants = false }
                    24 -> step("the bar swiped away") { m.putAway(); wants = false; held = false; jumped = true; newPlay = true }.also { if (r.nextBoolean()) { time(r.nextLong(3_000)); step("undo") { m.bringBack() } } }
                    25 -> step("the system ends the service") { w.endService(); wants = false; held = false; jumped = true; newPlay = true }
                    26, 27 -> { val k = listOf(6_000, 12_000, 20_000, 40_000, 0).random(r); step("a line of $k") { w.server.rate = k } }
                    28 -> step("no line") { w.server.line = SongServer.Line.Away }
                    29 -> step("a dead line") { w.server.line = SongServer.Line.Dead }
                    30, 31 -> if (w.server.line != SongServer.Line.Well) step("the line is back") { w.server.line = SongServer.Line.Well }
                    32 -> { val c = listOf(0, 30_000, 100_000).random(r); step("cut every $c") { w.server.cutEvery = c } }
                    33 -> w.songs.random(r).id.let { id -> if (w.server.refused.remove(id) == null) step("$id is gone") { w.server.refused[id] = 404; goneAt.putIfAbsent(id, w.now) } else step("$id is back") { } }
                    34 -> some().let { l -> step("keep ${l.map { it.id }} on the phone") { w.app.keptSongs.keep(l) } }
                    35 -> w.songs.random(r).id.let { id -> if (w.app.keptSongs.index.value.songs[id] != null) step("let $id go from the phone") { if (here(id)) letGoAt[id] = w.now; w.app.keptSongs.dropSong(id) } }
                    36 -> step("another profile") { other = !other; w.profile(if (other) "q" else "p"); wants = false; held = false; ended = false; jumped = true; newPlay = true }
                    37, 38 -> some().let { l -> val i = r.nextInt(l.size); step("the car plays ${l[i].id} of ${l.map { it.id }}") { w.car(l, i); begun(); held = false; ended = false } }
                }
                time(listOf(0L, 250, 1_000, 3_000, 8_000, 20_000).random(r))
            }
            end()
        }

        private fun toggle() {
            // (While the music waits for the server the button says Play.)
            val shows = m.now.value.let { it.playing || it.loading }
            step(if (shows) "pause" else "play") {
                m.toggle()
                wants = !shows
                if (wants) { held = false; if (ended) { jumped = true; newPlay = true } }
                ended = false
            }
        }

        /** Everything is well again: what is meant to play sounds, and all that was heard was counted. */
        private fun end() {
            step("all is well") { w.server.apply { line = SongServer.Line.Well; rate = 0; cutEvery = 0; refused.clear() } }
            if (held) step("the call ends") { lostInTheCall(); focus(AudioManager.AUDIOFOCUS_GAIN); held = false }
            if (!w.serviceUp) w.startService()
            time(40_000)
            if (!m.now.value.active) return
            well()
            counted()
            // And Play and Pause do what they say.
            toggle(); time(3_000); well()
            toggle(); time(3_000); well()
        }

        /** Each play heard for half its song is one listen. (Within a second of the half, either is right.) */
        private fun counted() {
            // (One that has just reached the server may still stand in the phone's list.)
            val counted = (w.server.listens + w.app.listens.all().map { it.trackId to it.at }).distinct().groupingBy { it.first }.eachCount()
            for (song in 1..count) {
                val heard = plays.filter { it.song == song }.map { it.seconds.size }
                val sure = heard.count { it - 1 >= lengths[song] / 2.0 + 1 }
                val most = heard.count { it >= lengths[song] / 2.0 - 1 }
                val n = counted["t$song"] ?: 0
                if (n !in sure..most) fail("song $song of ${lengths[song]} s was heard for $heard s in its plays, and counted $n times")
            }
        }

        private fun well() {
            if (wants && !sounding) fail("the music does not play though it is meant to")
            m.note.value?.let { fail("still said: $it") }
            // (A queue put back is handed to the player at its first Play.)
            if (w.inPlayer() != w.inQueue() && (wants || w.inPlayer().isNotEmpty())) fail("the player has other songs than the queue")
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "seed {0}")
        fun seeds(): List<Array<Any>> = System.getenv("ROXY_MUSIC_WALK")?.let { listOf(arrayOf<Any>(it.toLong())) }
            ?: (System.getenv("ROXY_MUSIC_WALKS") ?: "12").split("-").map { it.toLong() }.let { (if (it.size > 1) it[0]..it[1] else 1..it[0]).map { n -> arrayOf<Any>(n) } }
    }
}
