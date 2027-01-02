package tv.roxy.tv.music

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The moments the audit of the phone's music (2026-12-27) found something wrong in, each as
 * the listener has it: the app's queue, the player's service, a server and a line to it, and
 * what comes out of the loudspeaker ([MusicWorld]). [MusicWalkTest] looks for more of them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PacedAudioTrack::class, MusicClock::class])
class MusicMomentsTest {
    private fun world(count: Int = 5, seconds: (Int) -> Int = { 40 }, autoplay: Boolean = false, samples: (Int) -> Int = { SongServer.RATE }, test: MusicWorld.() -> Unit) = MusicWorld(count, seconds, autoplay, samples).use { it.startService(); it.test() }

    /** The songs heard, each with the seconds of it that were, in the order they were. */
    private fun heard(): List<Pair<Int, List<Int>>> = Speaker.heard.fold(mutableListOf<Pair<Int, MutableList<Int>>>()) { all, s ->
        if (all.lastOrNull()?.first != s.song) all += s.song to mutableListOf()
        all.last().second += (s.from..s.to).filter { it != all.last().second.lastOrNull() }
        all
    }
    private val whole = (0 until 40).toList()
    /** How long nothing was heard between the first sound after [ms] and the last one, in all. */
    private fun silence(ms: Long = 0) = Speaker.since(ms).zipWithNext { a, b -> b.began - a.ended }.sum()
    private val MusicWorld.playing get() = music.now.value.playing
    private val MusicWorld.song get() = music.now.value.track?.id
    private fun MusicWorld.play(vararg n: Int) { music.play(n.map { songs[it - 1] }, 0); settle() }
    private val note get() = tv.roxy.tv.RoxyApp.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).musicPlayer.note.value

    @Test fun songsAreHeardWholeOneAfterAnother() = world {
        play(1, 2, 3)
        run(125_000)
        assertEquals(listOf(1 to whole, 2 to whole, 3 to whole), heard())
        assertEquals(listOf("t1", "t2", "t3"), server.listens.map { it.first })
        assertEquals(emptyList<String>(), notes)
        assertTrue("silent for ${silence()} ms", silence() < 200)
    }

    // ---- a TV that is turned off ----

    private fun kind(mode: Int) = shadowOf(ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).setCurrentModeType(mode)
    private fun MusicWorld.screenOff() { app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)); settle() }

    /** Turned off by its button, a TV went on playing music nobody heard, song after song, each counted as listened to (seen 2026-12-29). */
    @Test fun turnedOffATvPausesTheMusic() {
        kind(Configuration.UI_MODE_TYPE_TELEVISION)
        world {
            play(1, 2)
            run(10_000)
            screenOff()
            assertFalse("paused", playing)
            val at = music.positionMs
            run(60_000)
            assertEquals("and it stays where it was", at, music.positionMs)
            assertEquals("t1", song)
            // On again, Play goes on from there.
            Speaker.forget()
            music.toggle()
            run(3_000)
            assertEquals(1 to (at / 1000).toInt(), heard().first().let { it.first to it.second.first() })
        }
    }

    /** …also while it waits for a server that is away: back, it does not begin to play in a TV that is off. */
    @Test fun turnedOffATvDoesNotGoOnWhenTheServerIsBack() {
        kind(Configuration.UI_MODE_TYPE_TELEVISION)
        world {
            server.line = SongServer.Line.Dead
            play(1, 2)
            run(5_000)
            screenOff()
            server.line = SongServer.Line.Well
            run(60_000)
            assertFalse(playing)
            assertEquals(emptyList<Pair<Int, List<Int>>>(), heard())
        }
    }

    private fun MusicWorld.said(action: String) { app.sendBroadcast(Intent(action)); settle() }

    /** Home was pressed on a TV and the music played on under whatever came next. */
    @Test fun leftOnATvTheMusicPausesAndGoesOnFromThereWhenAskedTo() {
        kind(Configuration.UI_MODE_TYPE_TELEVISION)
        world {
            app.setForeground(true)
            play(1, 2)
            run(10_000)
            app.setForeground(false)
            run(2_000)
            assertFalse("paused", playing)
            val at = music.positionMs
            assertTrue("soon: at $at", at in 10_000..11_500)
            app.setForeground(true)
            run(5_000)
            assertFalse("opened again, it waits to be asked", playing)
            music.toggle()
            run(3_000)
            assertTrue(playing)
            assertEquals("t1", song)
        }
    }

    /** One of the app's screens in another's place (a video's page opened and closed), and a page built anew, is not leaving. */
    @Test fun aTvsMusicPlaysOnWhileTheAppsScreensChange() {
        kind(Configuration.UI_MODE_TYPE_TELEVISION)
        world {
            app.setForeground(true)
            play(1, 2)
            run(5_000)
            app.setForeground(false); run(300); app.setForeground(true)
            run(3_000)
            app.setForeground(true); run(1_000); app.setForeground(false)
            run(3_000)
            assertTrue(playing)
            assertTrue("silent for ${silence()} ms", silence() < 200)
        }
    }

    /** The screensaver comes over the app of somebody who listens; what follows it says whether the app was left. */
    @Test fun aTvsMusicPlaysOnUnderTheScreensaver() {
        kind(Configuration.UI_MODE_TYPE_TELEVISION)
        world {
            app.setForeground(true)
            play(1, 2)
            run(5_000)
            app.setForeground(false); run(300); said(Intent.ACTION_DREAMING_STARTED)
            run(5_000)
            assertTrue("under the screensaver", playing)
            said(Intent.ACTION_DREAMING_STOPPED); run(300); app.setForeground(true)
            run(3_000)
            assertTrue("a key pressed: the app is back", playing)
            app.setForeground(false); run(300); said(Intent.ACTION_DREAMING_STARTED)
            run(3_000)
            said(Intent.ACTION_DREAMING_STOPPED)
            run(2_000)
            assertFalse("the screensaver left for something else", playing)
        }
    }

    /** A phone is put away with its music playing. */
    @Test fun leftOnAPhoneTheMusicPlaysOn() {
        kind(Configuration.UI_MODE_TYPE_NORMAL)
        world {
            app.setForeground(true)
            play(1, 2)
            run(5_000)
            app.setForeground(false)
            run(5_000)
            assertTrue(playing)
            assertTrue("silent for ${silence()} ms", silence() < 200)
        }
    }

    /** A phone's screen goes off while its music plays: that is how it is listened to. */
    @Test fun aPhonesScreenGoesOffAndTheMusicPlaysOn() {
        kind(Configuration.UI_MODE_TYPE_NORMAL)
        world {
            play(1, 2)
            run(10_000)
            screenOff()
            run(5_000)
            assertTrue(playing)
            assertTrue("silent for ${silence()} ms", silence() < 200)
        }
    }

    // ---- a place gone to before the song is there ----

    /** The app opened again, its song paused where it was left and not fetched yet: a drag along its line went back by itself a moment later (seen on a TV, 2026-12-29). */
    @Test fun aDragAlongTheLineOfASongNotFetchedYetHolds() = world {
        play(1, 2)
        run(10_000)
        music.toggle()
        run(1_000)
        endService()
        startService()
        Speaker.forget()
        val asked = server.asked.size
        music.seekTo(25_000)
        run(1_000)
        assertEquals("where it stands", 25_000, music.positionMs)
        assertEquals("nothing is fetched for it before Play", asked, server.asked.size)
        // (Closed again before Play: the next time it stands there too.)
        endService()
        assertEquals("kept", 25_000, music.positionMs)
        startService()
        music.toggle()
        run(5_000)
        assertEquals("and where it plays from", listOf(1 to 25), heard().map { it.first to it.second.first() })
    }

    /** …and so did one along the line of a song that was still on its way. */
    @Test fun aDragWhileTheSongIsStillOnItsWayHolds() = world {
        server.line = SongServer.Line.Dead
        play(1, 2)
        run(500)
        music.seekTo(20_000)
        run(1_000)
        assertEquals("where it stands", 20_000, music.positionMs)
        server.line = SongServer.Line.Well
        assertTrue(until(60_000) { Speaker.heard.isNotEmpty() })
        run(3_000)
        assertEquals("and where it plays from", 1 to 20, heard().first().let { it.first to it.second.first() })
    }

    /** …to its very start too. */
    @Test fun aDragToTheStartOfASongNotFetchedYetHolds() = world {
        play(1)
        run(25_000)
        music.toggle()
        run(500)
        endService()
        startService()
        music.seekTo(0)
        run(500)
        assertTrue("it stands at ${music.positionMs}", music.positionMs < 10)
        music.toggle()
        run(5_000)
        assertEquals(0, Speaker.since(now - 4_900).first().from)
    }

    // ---- the line gone, and back ----

    /** MA-1: with the line back, the app still took the server for away for some seconds and refused its own calls: two songs were passed over as "could not be played". */
    @Test fun aServerThatWasAwayIsPlayedOnFromWhereTheSongStood() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Away
        run(60_000)
        assertFalse(playing)
        assertEquals(NOTE_SERVER_AWAY, note)
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        run(30_000)
        assertEquals(listOf(1, 2), heard().map { it.first })
        assertEquals(whole, heard()[0].second)
        assertNull(note)
        assertFalse(notes.toString(), notes.any(::saysNotPlayed))
    }

    /**
     * …also when it is known at once that it is gone: the answer was then dealt with inside the player's own word of the
     * failed song, and the pause made there was taken for the listener's. The music never went on by itself ("Press Play to
     * try again"); seen now and then on a busy machine, 2027-01-02.
     */
    @Test fun aServerGoneWithoutAMomentsDoubtIsWaitedForToo() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Away
        app.server.asks = { false }
        run(60_000)
        assertFalse(playing)
        assertEquals(NOTE_SERVER_AWAY, note)
        app.server.asks = { app.api.reachable() }
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        assertNull(note)
    }

    /** …what the music sees of the server is so for every call of the app: it had just been seen away, which holds for ten seconds. */
    @Test fun aServerTheMusicFindsIsThereForEveryCall() = world {
        play(1)
        run(3_000)
        server.line = SongServer.Line.Away
        run(20_000)
        app.server.checkSoon()
        run(200)
        server.line = SongServer.Line.Well
        kotlinx.coroutines.runBlocking {
            assertTrue(app.server.look())
            assertEquals(1, app.api.music.tracksByIds(listOf("t1")).size)
        }
        assertTrue(app.server.online.value)
    }

    /** The app has looked for the server in vain and waits for its next look. */
    private val MusicWorld.looksLater get() = app.server.let { it.javaClass.getDeclaredField("resting").apply { isAccessible = true }.getBoolean(it) }

    /** …and Play pressed as it comes back asks it at once. */
    @Test fun playPressedAsTheLineComesBackPlaysAtOnce() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Away
        run(40_000)
        // A look that has just come back empty: the next one by itself is seconds away. (Its answer takes real
        // time: with the line back before it came, that look was still under way as Play was pressed.)
        app.server.checkSoon(); settle()
        assertTrue(until(10_000) { looksLater })
        server.line = SongServer.Line.Well
        val asked = server.asked.size
        music.toggle()
        assertTrue("the song is not asked for", until(2_500) { server.asked.size > asked })
        assertTrue(until(15_000) { playing })
        assertFalse(notes.toString(), NOTE_POOR_LINE in notes)
    }

    /** MA-4: Next on the lock screen with the server away moved the player and fetched nothing, and the music never went on. */
    @Test fun nextOnTheLockScreenWhileTheServerIsAwayPlaysTheNextSongWhenItIsBack() = nextWhileAway { controls.seekToNext() }
    @Test fun nextOnAHeadsetWhileTheServerIsAwayPlaysTheNextSongWhenItIsBack() = nextWhileAway { controls.seekToNextMediaItem() }
    @Test fun nextInTheAppWhileTheServerIsAwayPlaysTheNextSongWhenItIsBack() = nextWhileAway { music.next() }
    private fun nextWhileAway(next: MusicWorld.() -> Unit) = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Away
        run(40_000)
        next()
        run(5_000)
        assertEquals("t2", song)
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        run(3_000)
        assertEquals(listOf(1, 2), heard().map { it.first })
        assertEquals(0, heard()[1].second.first())
    }

    /** …and so it was where the song was only waiting to be tried again: silent for good. */
    @Test fun nextOnTheLockScreenWhileASongIsTriedAgainPlaysTheNext() = afterADrop { controls.seekToNext() }
    @Test fun nextOnAHeadsetWhileASongIsTriedAgainPlaysTheNext() = afterADrop { controls.seekToNextMediaItem() }
    private fun afterADrop(next: MusicWorld.() -> Unit) = world {
        server.drops += "t1"
        play(1, 2, 3)
        // (The player itself asks for a song four times over some seconds before it gives up on it.)
        assertTrue(until(30_000) { note == NOTE_POOR_LINE })
        next()
        assertTrue(until(2_000) { playing })
        assertEquals("t2", song)
    }

    @Test fun previousOnTheLockScreenWhileASongIsTriedAgainPlaysTheOneBefore() = world {
        server.drops += "t2"
        play(1, 2, 3)
        run(1_000)
        music.next()
        assertTrue(until(30_000) { note == NOTE_POOR_LINE })
        controls.seekToPrevious()
        assertTrue(until(2_000) { playing })
        assertEquals("t1", song)
    }

    /** The song that waits for the server is taken out of the queue: the one that takes its place plays when it is back. */
    @Test fun aSongTakenOutWhileTheServerIsAwayLeavesTheMusicWaiting() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Away
        run(40_000)
        music.removeAt(0); settle()
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        assertEquals("t2", song)
    }

    @Test fun previousOnTheLockScreenWhileTheServerIsAwayPlaysThatSongWhenItIsBack() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(5_000)
        server.line = SongServer.Line.Away
        music.jump(2); run(5_000)
        assertEquals("t3", song)
        controls.seekToPrevious()
        run(5_000)
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        assertEquals("t2", song)
    }

    /** Pause pressed while the server is being asked: the music does not begin again by itself when it answers. */
    @Test fun pausedWhileTheServerIsAskedItStaysPaused() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Dead
        assertTrue(until(60_000) { note == NOTE_SERVER_AWAY })
        // Play: it is asked for again. And Pause, before anything came.
        music.toggle()
        run(5_000)
        assertTrue(music.now.value.loading)
        music.toggle()
        run(1_000)
        assertFalse(music.now.value.loading)
        server.line = SongServer.Line.Well
        run(60_000)
        assertFalse(playing)
        assertEquals(1, heard().size)
    }

    // ---- a poor line ----

    /** MA-2: a song whose connection dropped twice was passed over, and the third stopped the music, though each try brought more of it. */
    @Test fun aLineThatDropsEverySongAgainAndAgainPlaysThemAllTheSame() = world {
        server.rate = 20_000; server.cutEvery = 60_000
        play(1, 2, 3)
        run(180_000)
        assertEquals(listOf(1 to whole, 2 to whole, 3 to whole), heard())
        assertFalse(notes.toString(), notes.any(::saysNotPlayed))
    }

    /** MA-3: a line that let nothing through any more: "loading" for over two minutes, and not a word. */
    @Test fun aLineThatStopsSayingAnythingIsSaidAndWaitedFor() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Dead
        assertTrue("it plays on what it has", until(20_000) { !playing })
        assertTrue("nothing was said", until(20_000) { note != null })
        run(60_000)
        server.line = SongServer.Line.Well
        assertTrue(until(BACK_WITHIN_MS) { playing })
        run(60_000)
        assertEquals(whole, heard()[0].second)
        assertNull(note)
    }

    /** …and a song that is on the phone is gone on to. */
    @Test fun aLineThatStopsGivesWayToASongOnThePhone() = world {
        app.keptSongs.keep(listOf(songs[2]))
        assertTrue(until(5_000) { app.keptSongs.index.value.isKept("t3") })
        server.rate = 20_000
        play(1, 2, 3)
        run(10_000)
        server.line = SongServer.Line.Dead
        assertTrue(until(60_000) { song == "t3" && playing })
        assertEquals(NOTE_SKIPPING, notes.first { it == NOTE_SKIPPING })
    }

    /** MA-9: a song that comes slower than it plays was played in pieces to its end, and so was the next. */
    @Test fun aLineTooSlowForTheSongPlaysItLighterAndWithoutABreak() = world {
        server.rate = 11_000 // two thirds of what the song takes
        play(1, 2, 3)
        run(30_000)
        assertEquals(listOf("t1" to 64), server.lighter.distinct())
        assertTrue(notes.toString(), NOTE_LIGHTER in notes)
        assertTrue("silent for ${silence()} ms", silence() < 8_000)
        val since = now
        run(110_000)
        assertTrue("silent again for ${silence(since)} ms", silence(since) < 300)
        assertEquals(listOf(1 to whole, 2 to whole, 3 to whole), heard())
        assertEquals("the ones after it are asked for lighter at once", listOf("t1", "t2", "t3"), server.lighter.map { it.first }.distinct())
        assertEquals("said once", 1, notes.count { it == NOTE_LIGHTER })
        assertEquals(listOf("t1", "t2", "t3"), server.listens.map { it.first })
    }

    /** A line that gets worse still: lighter again, and nothing more is said of it. */
    @Test fun aLineThatGetsSlowerStillIsSaidOnce() = world(seconds = { 150 }, samples = { 16_000 }) {
        server.rate = 22_000 // 176 kbit/s, and the song takes 256
        play(1)
        assertTrue(until(30_000) { server.lighter.isNotEmpty() })
        assertEquals("t1" to 128, server.lighter.first())
        run(10_000)
        server.rate = 11_000
        assertTrue(until(60_000) { "t1" to 64 in server.lighter })
        run(8_000)
        assertTrue(playing)
        assertEquals(1, notes.count { it == NOTE_LIGHTER })
    }

    @Test fun aLineThatIsFastEnoughIsSentTheSongsAsTheyAre() = world {
        server.rate = 17_000
        play(1, 2, 3)
        run(20_000)
        server.line = SongServer.Line.Dead; run(8_000); server.line = SongServer.Line.Well
        run(90_000)
        assertEquals(emptyList<Pair<String, Int>>(), server.lighter)
        assertEquals(whole, heard()[0].second)
    }

    // ---- what else has the sound ----

    private fun MusicWorld.focus(change: Int) {
        val q: AudioFocusRequest = shadowOf(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).lastAudioFocusRequest.audioFocusRequest
        (AudioFocusRequest::class.java.getMethod("getOnAudioFocusChangeListener").invoke(q) as AudioManager.OnAudioFocusChangeListener).onAudioFocusChange(change)
        settle()
    }

    /** MA-5: a song that failed during a call: the next one began over it. */
    @Test fun aSongThatFailsDuringACallBeginsNothingOverIt() = world {
        server.rate = 20_000
        play(1, 2, 3)
        run(5_000)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val since = now
        // (A place that is not here yet: a song with some of it in hand fails only once it sounds again.)
        server.refused["t1"] = 404
        music.seekTo(35_000)
        run(60_000)
        assertEquals(emptyList<Sounded>(), Speaker.since(since + 200))
    }

    /** Held back by a call or a voice message, the button says Play: pressed, it was a Pause nobody saw, and the music did not come back after the call either (the walk of seed 243). */
    @Test fun playPressedWhileAnotherAppHoldsTheMusicPlays() = world {
        play(1)
        run(5_000)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        run(3_000)
        val shown = music.now.value
        assertFalse("the button says Pause", shown.playing || shown.loading)
        val since = now
        music.toggle()
        assertTrue("Play did not play", until(3_000) { playing })
        run(2_000)
        assertTrue(Speaker.since(since).isNotEmpty())
        // And Pause after it is a Pause.
        music.toggle(); settle(); run(300)
        assertFalse(playing)
    }

    /** …left alone, the music comes back when the call is over. */
    @Test fun heldBackByACallTheMusicGoesOnAfterIt() = world {
        play(1)
        run(5_000)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        run(3_000)
        assertFalse(playing)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(until(1_000) { playing })
    }

    // ---- paused is silent, at a song's very end too ----

    /** Paused with [left] ms of song [n] to go, by [pause]: nothing is heard from there on, and Play goes on. */
    private fun MusicWorld.pausedBeforeTheEndOf(n: Int, left: Long, pause: MusicWorld.() -> Unit) {
        // (By what is heard, as a listener presses: the song began when its first second did.)
        assertTrue(until(60_000) { Speaker.heard.lastOrNull()?.song == n })
        val ends = Speaker.heard.last().began + server.seconds(n) * 1000L
        assertTrue(until(60_000) { now >= ends - left })
        pause(); settle()
        val at = now
        run(3_000)
        assertEquals("heard after the pause", emptyList<Sounded>(), Speaker.since(at + 60))
        assertFalse(playing)
    }

    /** The last song of the queue: its last half second was with the phone's sound output already, which cannot be paused any more then, and played on under the pause (found by the walk of seed 5). */
    @Test fun pausedInTheLastMomentOfTheQueueItIsSilentAtOnce() = world(seconds = { 20 }) {
        play(1)
        pausedBeforeTheEndOf(1, left = 400) { music.toggle() }
        // Play goes over that last moment and the queue is at its end; Play once more, and it begins again, as loud as ever.
        music.toggle()
        run(2_000)
        assertFalse(playing)
        assertEquals(Player.STATE_ENDED, exo.playbackState)
        val since = now
        music.toggle()
        run(5_000)
        assertTrue(playing)
        assertEquals(listOf(1), Speaker.since(since).map { it.song }.distinct())
        assertTrue("${Speaker.since(since)}", Speaker.since(since).flatMap { it.from..it.to }.containsAll((0..3).toList()))
    }

    /** …and between two songs where the next is of another sample rate (it gets a sound output of its own once this one has played out). Then the next one is played. */
    @Test fun pausedInTheLastMomentBeforeASongOfAnotherSampleRateItIsSilentAtOnce() = world(seconds = { 20 }, samples = { if (it == 2) 6_000 else SongServer.RATE }) {
        play(1, 2, 3)
        pausedBeforeTheEndOf(1, left = 400) { music.toggle() }
        val since = now
        music.toggle()
        run(25_000)
        assertEquals("the next song whole, and the one after it", listOf(2 to (0..19).toList(), 3 to (0..2).toList()),
            Speaker.since(since).groupBy { it.song }.map { (song, parts) -> song to parts.flatMap { it.from..it.to }.distinct() }.map { (song, s) -> song to if (song == 3) s.take(3) else s })
    }

    /** …whoever pauses it: headphones pulled (the rest came out of the phone itself), a call, another app, a video. */
    @Test fun headphonesPulledInTheLastMomentAreSilentAtOnce() = world(seconds = { 20 }) {
        play(1)
        pausedBeforeTheEndOf(1, left = 400) { app.sendBroadcast(android.content.Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) }
    }
    @Test fun aCallInTheLastMomentIsNotTalkedOver() = world(seconds = { 20 }, samples = { if (it == 2) 6_000 else SongServer.RATE }) {
        play(1, 2)
        pausedBeforeTheEndOf(1, left = 400) { focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) }
        // The call over, the music goes on by itself.
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(until(3_000) { playing })
        run(5_000)
        assertEquals(2, heard().last().first)
        assertTrue(heard().last().second.containsAll((0..3).toList()))
    }
    @Test fun aVideoOpenedInTheLastMomentHasTheSoundToItself() = world(seconds = { 20 }) {
        play(1)
        pausedBeforeTheEndOf(1, left = 400) { music.giveWay() }
    }

    /** Paused and played again within that moment, the rest of it is heard. */
    @Test fun playPressedRightAfterAPauseInTheLastMomentIsHeard() = world(seconds = { 20 }) {
        play(1)
        assertTrue(until(60_000) { Speaker.heard.lastOrNull()?.song == 1 })
        val ends = Speaker.heard.last().began + 20_000
        assertTrue(until(60_000) { now >= ends - 450 })
        music.toggle(); run(100)
        val again = now
        music.toggle(); settle(); run(1_000)
        assertTrue("silent though it plays: ${Speaker.heard}", Speaker.since(again + 50).isNotEmpty())
    }

    /** Songs of several sample rates one after another: each is heard to its last moment. */
    @Test fun songsOfOtherSampleRatesAreHeardWhole() = world(seconds = { 20 }, samples = { if (it % 2 == 0) 6_000 else SongServer.RATE }) {
        play(1, 2, 3)
        run(65_000)
        assertEquals((1..3).map { it to (0..19).toList() }, heard())
        for (n in 1..3) assertEquals("song $n", 20_000.0, Speaker.heard.filter { it.song == n }.sumOf { it.ended - it.began }.toDouble(), 60.0)
    }

    /** The bar swiped away and brought back: its Play plays. (The emptied player still "meant to play", and the button was a Pause.) */
    @Test fun undoAfterTheBarWasSwipedAwayWaitsForPlay() = world {
        play(1, 2, 3)
        run(10_000)
        music.putAway(); settle()
        run(1_000)
        music.bringBack(); settle()
        run(1_000)
        music.now.value.let { assertFalse("the button is not Play", it.playing || it.loading) }
        music.toggle()
        assertTrue(until(3_000) { playing })
        assertEquals("t1", song)
    }

    // ---- the queue's end ----

    /** MA-6: with "repeat one" on, Next on the lock screen did nothing on the queue's last song; the app's own goes to the first. */
    @Test fun nextOnTheLockScreenOnTheLastSongThatRepeatsGoesToTheFirst() = nextOnTheLast { controls.seekToNext() }
    @Test fun nextOnAHeadsetOnTheLastSongThatRepeatsGoesToTheFirst() = nextOnTheLast { controls.seekToNextMediaItem() }
    @Test fun nextInTheAppOnTheLastSongThatRepeatsGoesToTheFirst() = nextOnTheLast { music.next() }
    private fun nextOnTheLast(next: MusicWorld.() -> Unit) = world {
        play(1, 2)
        run(1_000)
        music.jump(1); settle()
        repeat(2) { music.cycleRepeat() }; settle()
        assertEquals(Player.REPEAT_MODE_ONE, controls.repeatMode)
        run(2_000)
        assertTrue(controls.hasNextMediaItem())
        assertTrue(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) && controls.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        next()
        run(2_000)
        assertEquals("t1", song)
        assertTrue(playing)
    }

    /** What listens to the session's player hears that Next can be pressed there, last. */
    @Test fun theSystemIsToldThatNextCanBePressedOnTheLastSongThatRepeats() = world {
        play(1)
        run(1_000)
        var can: Player.Commands? = null
        val l = object : Player.Listener { override fun onAvailableCommandsChanged(c: Player.Commands) { can = c } }
        controls.addListener(l)
        music.cycleRepeat(); settle()
        assertTrue(can!!.contains(Player.COMMAND_SEEK_TO_NEXT))
        music.cycleRepeat(); settle()
        assertTrue(can!!.contains(Player.COMMAND_SEEK_TO_NEXT))
        controls.removeListener(l)
        can = null
        repeat(3) { music.cycleRepeat(); settle() }
        assertNull(can)
    }

    /** MA-7: a song begun again by Next, or by its own row of the queue, was still "the play that was counted". */
    @Test fun aSongBegunAgainByNextOnTheLockScreenIsAListenOfItsOwn() = begunAgain { controls.seekToNext() }
    @Test fun aSongBegunAgainByNextInTheAppIsAListenOfItsOwn() = begunAgain { music.next() }
    @Test fun aSongBegunAgainByItsRowIsAListenOfItsOwn() = begunAgain { music.jump(0) }
    private fun begunAgain(again: MusicWorld.() -> Unit) = world {
        play(1)
        music.cycleRepeat(); settle()
        run(25_000)
        assertEquals(1, server.listens.size)
        again()
        run(25_000)
        assertEquals(2, server.listens.size)
    }

    @Test fun aSongDraggedBackIsStillTheSameListen() = world {
        play(1)
        run(25_000)
        music.seekTo(0); settle()
        run(25_000)
        assertEquals(1, server.listens.size)
    }

    /** Autoplay's songs that come a little late are gone on with… */
    @Test fun autoplaysSongsThatComeSoonAfterTheEndPlay() = world(autoplay = true) {
        server.radio = listOf(4)
        app.keptSongs.keep(listOf(songs[0]))
        assertTrue(until(5_000) { app.keptSongs.index.value.isKept("t1") })
        server.line = SongServer.Line.Away
        play(1)
        run(50_000)
        assertFalse(playing)
        server.line = SongServer.Line.Well
        assertTrue(until(45_000) { playing })
        assertEquals("t4", song)
    }

    /** …and MA-8: they came hours later too, out of nowhere, when the server was next there (a queue of songs on the phone that ended on a flight). */
    @Test fun aQueueThatEndedLongAgoDoesNotBeginAgainByItself() = world(autoplay = true) {
        server.radio = listOf(4)
        app.keptSongs.keep(listOf(songs[0]))
        assertTrue(until(5_000) { app.keptSongs.index.value.isKept("t1") })
        server.line = SongServer.Line.Away
        play(1)
        run(45_000)
        assertFalse(playing)
        run(90_000)
        server.line = SongServer.Line.Well
        run(90_000)
        assertFalse(playing)
        assertEquals(listOf("t1"), inQueue())
        // Play plays it again, and the songs like it are asked for once more.
        music.toggle()
        assertTrue(until(3_000) { playing })
        assertTrue(until(10_000) { inQueue() == listOf("t1", "t4") })
    }

    private companion object {
        /** While the server is away it is looked for once in thirty seconds at the longest; then the song has to come. */
        const val BACK_WITHIN_MS = 45_000L
    }
}
