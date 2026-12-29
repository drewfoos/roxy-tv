package tv.roxy.tv.music

import androidx.compose.material.icons.filled.RadioButtonChecked

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import kotlinx.coroutines.cancel
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Songs brought to one loudness: the web player's rule (apps/web/src/music/stream.test.ts,
 * "levelling"), case for case, and the step of the phone's sound path that does the turning.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LevellingTest {
    private fun song(
        id: String = "t", loudness: Double? = null, peak: Double? = null, albumLoudness: Double? = null, albumPeak: Double? = null,
        gainTrack: Double? = null, gainAlbum: Double? = null, albumId: String? = null,
        gainTrackPeak: Double? = null, gainAlbumPeak: Double? = null,
    ) = MusicTrack(
        id = id, loudness = loudness, peak = peak, albumLoudness = albumLoudness, albumPeak = albumPeak, gainTrack = gainTrack, gainAlbum = gainAlbum, albumId = albumId,
        gainTrackPeak = gainTrackPeak, gainAlbumPeak = gainAlbumPeak,
    )

    @Test fun bringsASongToTheCommonLoudness() {
        assertEquals("a loud master comes down 3 dB", TARGET_LUFS + 8, levelGain(song(loudness = -8.0), false), 0.0)
        assertEquals("a quiet one goes up", 6.0, levelGain(song(loudness = -17.0, peak = -9.0), false), 0.0)
        assertEquals("not measured, not tagged: left alone", 0.0, levelGain(song(), false), 0.0)
    }

    @Test fun neverTurnsASongUpIntoClippingNorByMoreThanALimitEitherWay() {
        assertEquals("its peaks leave 2 dB", 2.0, levelGain(song(loudness = -20.0, peak = -2.0), false), 0.0)
        assertEquals("already over: brought under", -0.5, levelGain(song(loudness = -20.0, peak = 0.5), false), 0.0)
        assertEquals(9.0, levelGain(song(loudness = -40.0, peak = -30.0), false), 0.0)
        assertEquals(-18.0, levelGain(song(loudness = 10.0), false), 0.0)
        assertEquals("silence", 0.0, levelGain(song(loudness = -70.0), false), 0.0)
    }

    @Test fun usesTheAlbumsLoudnessAmongTheAlbumsSongs() {
        val quiet = song(loudness = -19.0, albumLoudness = -10.0)
        assertEquals("as the album: the quiet song stays quiet", -1.0, levelGain(quiet, true), 0.0)
        assertEquals("by itself: brought up", 8.0, levelGain(quiet, false), 0.0)
        assertEquals("album not measured yet: the song's own", -2.0, levelGain(song(loudness = -9.0), true), 0.0)
    }

    @Test fun turnsEverySongOfAnAlbumByTheSameAmount() {
        // A quiet album (-20 LUFS): 9 dB up would bring it to the common loudness. Its
        // loudest song peaks at -3 dBTP, so the album can go up 3 dB, all of it.
        val loudSong = song(loudness = -17.0, peak = -3.0, albumLoudness = -20.0, albumPeak = -3.0)
        val softSong = song(loudness = -27.0, peak = -14.0, albumLoudness = -20.0, albumPeak = -3.0)
        assertEquals(3.0, levelGain(loudSong, true), 0.0)
        assertEquals("by its own peak it would go up 6, and the balance would be gone", 3.0, levelGain(softSong, true), 0.0)
        // Each by itself is another matter: its own loudness, its own peak.
        assertEquals(9.0, levelGain(softSong, false), 0.0)
        assertEquals(3.0, levelGain(loudSong, false), 0.0)
        assertEquals("an album whose peak is not known yet: the song's own is the best there is", 6.0, levelGain(song(loudness = -27.0, peak = -6.0, albumLoudness = -20.0), true), 0.0)
        assertEquals("an album that is to come down is not held by any peak", -3.0, levelGain(song(loudness = -6.0, peak = 0.2, albumLoudness = -8.0, albumPeak = 0.8), true), 0.0)
    }

    @Test fun fallsBackOnTheReplayGainTag() {
        assertEquals("-18 - (-10) = -8 LUFS", -3.0, levelGain(song(gainTrack = -10.0), false), 0.0)
        assertEquals(-1.0, levelGain(song(gainTrack = -10.0, gainAlbum = -8.0), true), 0.0)
        assertEquals("the measurement wins", 0.0, levelGain(song(gainTrack = -10.0, loudness = -11.0), false), 0.0)
    }

    @Test fun isNotTurnedUpPastItsTagsPeakWhenLevelledFromItsTagAlone() {
        // +5 dB of tag gain is 12 dB up to Normal: a loud master turned up 9 dB, clipping.
        assertEquals("no peak tagged: not turned up at all", 0.0, levelGain(song(gainTrack = 5.0), false), 0.0)
        assertEquals(0.0, levelGain(song(gainTrack = 5.0), false, QUIET_LUFS), 0.0)
        assertEquals("its tag's peak leaves 4 dB", 4.0, levelGain(song(gainTrack = 5.0, gainTrackPeak = -4.0), false), 0.0)
        assertEquals("a cut is no matter of peaks", -5.0, levelGain(song(gainTrack = -12.0, gainTrackPeak = -4.0), false), 0.0)
        assertEquals("among its album: the album's tag and peak", 2.0,
            levelGain(song(gainTrack = 5.0, gainTrackPeak = -6.0, gainAlbum = 3.0, gainAlbumPeak = -2.0), true), 0.0)
        assertEquals(0.0, levelGain(song(gainTrack = 5.0, gainTrackPeak = -6.0, gainAlbum = 3.0), true), 0.0)
        assertEquals("measured, the measurement decides", 2.0, levelGain(song(gainTrack = 5.0, loudness = -20.0, peak = -2.0), false), 0.0)
    }

    @Test fun aSongIsAmongItsAlbumWhenAnotherSongOfThatAlbumIsBesideItInTheQueue() {
        val a1 = song("a1", albumId = "A")
        val a2 = song("a2", albumId = "A")
        val b1 = song("b1", albumId = "B")
        val loose = song("x")
        assertTrue(inAlbumRun(listOf(a1, a2, b1), 0))
        assertTrue("the one before counts as the one after does", inAlbumRun(listOf(b1, a1, a2), 2))
        assertFalse("alone among other albums' songs", inAlbumRun(listOf(a1, b1, a2), 0))
        assertFalse("a song with no album is among none", inAlbumRun(listOf(loose, loose.copy(id = "y")), 0))
        assertFalse("the same song twice is not two songs of an album", inAlbumRun(listOf(a1, a1), 0))
        assertFalse(inAlbumRun(listOf(a1), 0))
        assertFalse(inAlbumRun(emptyList(), 0))
    }

    @Test fun aGainInDecibelsIsAFactorOnTheSamples() {
        assertEquals(1f, gainFactor(0.0), 0f)
        assertEquals("6 dB down is about half", 0.501f, gainFactor(-6.0), 0.001f)
        assertEquals(2.818f, gainFactor(9.0), 0.001f)
        assertEquals(0.126f, gainFactor(-18.0), 0.001f)
    }

    @Test fun aSampleIsTurnedAndStaysWithinSixteenBits() {
        assertEquals(500.toShort(), scaled(1000, 0.5f))
        assertEquals((-500).toShort(), scaled(-1000, 0.5f))
        assertEquals("a wrong figure does not wrap a loud sample into its opposite", Short.MAX_VALUE, scaled(30000, 2f))
        assertEquals(Short.MIN_VALUE, scaled(-30000, 2f))
    }

    // ---- the step in the player's sound path

    /** The player's own way out, standing in: it keeps what it is handed, and takes a buffer only when told to. */
    private val handed = ArrayList<ByteBuffer>()
    private var takes = true
    /** How loud it was told to be, and whether it still holds something that was not heard. */
    private var loud = 1f
    private var pending = true
    private val out: AudioSink = java.lang.reflect.Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        when (method.name) {
            // Told not to take a buffer whole, it takes its first sample only, as a full pipe does.
            "setVolume" -> { loud = args!![0] as Float; null }
            "hasPendingData" -> pending
            "handleBuffer" -> (args!![0] as ByteBuffer).let { b -> handed += b; if (!takes && b.remaining() >= 2) b.position(b.position() + 2); takes }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    } as AudioSink

    private fun sink(encoding: Int, mime: String = MimeTypes.AUDIO_RAW) = LevelSink(out).apply {
        configure(AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(mime).setPcmEncoding(encoding).setSampleRate(96_000).setChannelCount(2).build()).build())
    }

    private fun buffer(fill: (ByteBuffer) -> Unit) = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).also { fill(it); it.flip() }
    private fun shorts(b: ByteBuffer) = b.duplicate().order(ByteOrder.nativeOrder()).let { d -> List(d.remaining() / 2) { d.short } }
    private fun floats(b: ByteBuffer) = b.duplicate().order(ByteOrder.nativeOrder()).let { d -> List(d.remaining() / 4) { d.float } }

    /** What the phone's output holds at a song's end plays on under a pause: paused, it is at volume 0 (MusicMomentsTest has it heard). */
    @Test fun pausedTheWayOutIsSilencedAndPlayedItIsAsLoudAsItWas() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.setVolume(0.8f)
        step.play()
        assertEquals(0.8f, loud, 0f)
        step.pause()
        assertEquals(0f, loud, 0f)
        // Another volume meanwhile: it counts, but not before the music plays.
        step.setVolume(0.6f)
        assertEquals("a volume set while paused is heard", 0f, loud, 0f)
        step.pause()
        step.play()
        assertEquals(0.6f, loud, 0f)
        step.setVolume(0.2f)
        assertEquals(0.2f, loud, 0f)
    }

    /** At the queue's end the player pauses the way out too: the last of the song, on its way to the ear, is not cut. */
    @Test fun allOfItHeardNothingIsSilenced() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.play()
        pending = false
        step.pause()
        assertEquals(1f, loud, 0f)
    }

    @Test fun sixteenBitSoundIsTurnedByTheFactor() {
        val step = sink(C.ENCODING_PCM_16BIT).apply { factor = 0.5f }
        val input = buffer { it.putShort(1000).putShort(-2000).putShort(0).putShort(32767) }
        assertTrue(step.handleBuffer(input, 0, 1))
        assertEquals(listOf<Short>(500, -1000, 0, 16384), shorts(handed.single()))
        assertEquals("all of what came in is said to be taken", 0, input.remaining())
    }

    @Test fun floatSoundIsTurnedTooWhichIsHowASongOf24BitsComes() {
        val step = sink(C.ENCODING_PCM_FLOAT).apply { factor = 2f }
        val input = buffer { it.putFloat(0.25f).putFloat(-0.5f) }
        assertTrue(step.handleBuffer(input, 0, 1))
        assertEquals(listOf(0.5f, -1f), floats(handed.single()))
    }

    @Test fun atOneNothingIsChangedAndNothingIsCopied() {
        val step = sink(C.ENCODING_PCM_16BIT)
        val input = buffer { it.putShort(1).putShort(-32768).putShort(32767) }
        assertTrue(step.handleBuffer(input, 0, 1))
        assertTrue("the very buffer that came in goes out", handed.single() === input)
    }

    @Test fun soundThatIsNotSamplesPassesUntouched() {
        val encoded = sink(Format.NO_VALUE, mime = MimeTypes.AUDIO_AC3).apply { factor = 0.5f }
        val input = buffer { it.putShort(1000) }
        assertTrue(encoded.handleBuffer(input, 0, 1))
        assertTrue(handed.single() === input)
        handed.clear()
        val odd = sink(C.ENCODING_PCM_24BIT).apply { factor = 0.5f }
        val other = buffer { it.putShort(1000) }
        assertTrue(odd.handleBuffer(other, 0, 1))
        assertTrue("samples of a kind it does not know are not its to touch", handed.single() === other)
    }

    @Test fun aBufferThePlayerDidNotTakeWholeIsHandedOnAgainAsTheSameTurnedOne() {
        val step = sink(C.ENCODING_PCM_16BIT).apply { factor = 0.5f }
        val input = buffer { it.putShort(1000).putShort(2000) }
        takes = false
        assertFalse(step.handleBuffer(input, 0, 1))
        assertEquals("what came in is not said to be taken", 4, input.remaining())
        step.factor = 0.25f // the next song's figure arrives in between
        takes = true
        assertTrue(step.handleBuffer(input, 0, 1))
        assertTrue("the player is given the buffer it began on, not another turning of it", handed[0] === handed[1])
        assertEquals("with what it had not taken yet still to take, and as it was turned when it began", listOf<Short>(1000), shorts(handed[1]))
        assertEquals(0, input.remaining())
        // The next buffer is turned by the factor as it stands now.
        val next = buffer { it.putShort(1000) }
        step.handleBuffer(next, 0, 1)
        assertEquals(listOf<Short>(250), shorts(handed[2]))
    }

    @Test fun afterAFlushABufferIsTurnedAfresh() {
        val step = sink(C.ENCODING_PCM_16BIT).apply { factor = 0.5f }
        val input = buffer { it.putShort(1000) }
        takes = false
        step.handleBuffer(input, 0, 1)
        step.flush() // a seek: what was being handed on is dropped
        step.factor = 0.25f
        takes = true
        // The decoder hands out the same buffer again, with other sound in it.
        input.clear()
        input.putShort(3000)
        input.flip()
        assertTrue(step.handleBuffer(input, 0, 1))
        assertEquals("not the turning from before the seek", listOf<Short>(750), shorts(handed.last()))
    }

    // ---- where one song runs into the next (Kodi audit 2026-12-19, audio 1): the gain was set
    // when the player said the next song had begun, which is when it is HEARD: half a second of
    // it had gone out by then at the last song's gain. On shuffle a median 1.8 dB off for that
    // half second, 3 dB or more at one change in four.

    private fun one(step: LevelSink, sample: Int): Short {
        handed.clear()
        assertTrue(step.handleBuffer(buffer { it.putShort(sample.toShort()) }, 0, 1))
        return shorts(handed.single()).single()
    }

    @Test fun theNextSongsGainStartsAtItsFirstSample() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 0.5f, next = 2f)
        step.handleDiscontinuity() // the first song begins
        assertEquals("the first song is not taken for the one after it", 500.toShort(), one(step, 1000))
        assertEquals(500.toShort(), one(step, 1000))
        step.handleDiscontinuity() // its last sample is handed on: the next song's stream begins
        assertEquals("the next song from its first sample", 2000.toShort(), one(step, 1000))
        // Half a second later the player says the song has begun, and the service says the songs' gains again.
        step.arrived()
        step.level(now = 2f, next = 0.25f)
        assertEquals(2000.toShort(), one(step, 1000))
        step.handleDiscontinuity()
        assertEquals("and so on down the queue", 250.toShort(), one(step, 1000))
    }

    @Test fun floatsToo() {
        val step = sink(C.ENCODING_PCM_FLOAT)
        step.level(now = 0.5f, next = 2f)
        assertTrue(step.handleBuffer(buffer { it.putFloat(0.25f) }, 0, 1))
        assertEquals(0.125f, floats(handed.last()).single(), 0f)
        step.handleDiscontinuity()
        assertTrue(step.handleBuffer(buffer { it.putFloat(0.25f) }, 0, 1))
        assertEquals(0.5f, floats(handed.last()).single(), 0f)
    }

    @Test fun aSongPressedIsNotGivenTheGainOfTheOneAfterIt() {
        // The service says the pressed song's gain; the player empties its way out and starts the song's stream.
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 1f, next = 4f)
        one(step, 100)
        step.level(now = 0.5f, next = 2f) // pressed: its gain, and its follower's
        step.flush()
        step.handleDiscontinuity()
        assertEquals(500.toShort(), one(step, 1000))
        // The same when the player was quicker than the service's word.
        step.flush()
        step.level(now = 0.25f, next = 2f)
        step.handleDiscontinuity()
        assertEquals(250.toShort(), one(step, 1000))
        step.handleDiscontinuity()
        assertEquals("the one after it, when its turn comes", 2000.toShort(), one(step, 1000))
    }

    @Test fun aSeekThatDoesNotChangeTheSongDoesNotHoldBackTheNextOnesGain() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 0.5f, next = 2f)
        one(step, 1000)
        step.flush() // a seek inside the song: no new stream begins
        assertEquals(500.toShort(), one(step, 1000))
        step.handleDiscontinuity()
        assertEquals(2000.toShort(), one(step, 1000))
    }

    @Test fun aSeekBackBeforeTheNextSongWasHeardPlaysOnAtTheOldSongsGain() {
        // The next song's first samples had gone out; the listener seeks back in the song still heard.
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 0.5f, next = 2f)
        one(step, 1000)
        step.handleDiscontinuity()
        assertEquals(2000.toShort(), one(step, 1000))
        step.flush()
        assertEquals("the song the player is still on", 500.toShort(), one(step, 1000))
        step.handleDiscontinuity()
        assertEquals("and its follower again when it comes", 2000.toShort(), one(step, 1000))
    }

    @Test fun theQueueChangingInThatHalfSecondKeepsTheNextSongsGain() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 0.5f, next = 2f)
        one(step, 1000)
        step.handleDiscontinuity()
        // The service looks again (a song added at the end): the player still names the old song as the one playing.
        step.level(now = 0.5f, next = 2f)
        assertEquals("what is handed on is the next song", 2000.toShort(), one(step, 1000))
        step.level(now = 0.5f, next = 4f) // the levelling setting changed meanwhile
        assertEquals(4000.toShort(), one(step, 1000))
    }

    @Test fun withNothingAfterItASongKeepsItsGain() {
        val step = sink(C.ENCODING_PCM_16BIT)
        step.level(now = 0.5f, next = null)
        one(step, 1000)
        step.handleDiscontinuity()
        assertEquals(500.toShort(), one(step, 1000))
    }

    @Test fun theSongThatFollowsByItself() {
        assertEquals(4, followingIndex(at = 3, next = 4, repeatOne = false))
        assertEquals("at the queue's end with all repeated: the first again (the player's word)", 0, followingIndex(at = 9, next = 0, repeatOne = false))
        assertEquals("nothing at the queue's end", null, followingIndex(at = 9, next = null, repeatOne = false))
        assertEquals("the same song while one is repeated (the player names the one after it)", 3, followingIndex(at = 3, next = 4, repeatOne = true))
    }

    @Test fun theServiceGivesTheNextSongsGainAhead() {
        val service = java.io.File("src/main/kotlin/tv/roxy/tv/music/MusicService.kt").readText()
        val level = service.substring(service.indexOf("        fun level() {")).substringBefore("\n        }\n")
        assertTrue("the song after this one, as the player will go to it",
            "val after = followingIndex(at, player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }, player.repeatMode == Player.REPEAT_MODE_ONE)" in level)
        assertTrue("both gains to the step", "gain?.level(factorAt(at), after?.takeIf { it in 0 until player.mediaItemCount }?.let(::factorAt))" in level)
        assertTrue("each by its own neighbours in the queue (an album's songs by the album's figure)",
            "fun factorAt(i: Int) = gainFactor(gainFor(levelOf(player.getMediaItemAt(i)), around(i - 1), around(i + 1), mode = app.prefs.musicLevelling.value))" in level)
        assertTrue("a song that began is said to the step, then the gains", "override fun onMediaItemTransition(item: MediaItem?, reason: Int) { gain?.arrived(); level() }" in service)
        assertTrue("override fun onTimelineChanged(timeline: Timeline, reason: Int) = level()" in service)
        assertTrue("repeat-one changes which song follows", "override fun onRepeatModeChanged(repeatMode: Int) = level()" in service)
        assertFalse("the gain is no longer set only when a song is heard", "gain?.factor = " in service)
    }

    // ---- the setting and its switch

    @Test fun levellingIsNormalUntilChangedAndItsListSaysHowItStands() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        try {
            val prefs = tv.roxy.tv.data.Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext(), scope)
            assertEquals("Normal by itself, as on the web", LEVEL_NORMAL, prefs.musicLevelling.value)
            for (m in listOf(LEVEL_QUIET, LEVEL_OFF, LEVEL_NORMAL)) { // Normal last: the store is the whole test run's
                kotlinx.coroutines.runBlocking { prefs.setMusicLevelling(m) }
                assertEquals(m, prefs.musicLevelling.value)
            }
        } finally {
            scope.cancel()
        }
        var opened = 0
        val entry = tv.roxy.tv.ui.phone.music.levellingEntry(LEVEL_QUIET) { opened++ }
        assertEquals("Volume levelling" to "Quiet", entry.label to entry.detail)
        entry.onSelect()
        assertEquals("a press opens the list", 1, opened)
        val set = ArrayList<String>()
        val list = tv.roxy.tv.ui.phone.music.levellingChoices(LEVEL_NORMAL) { set += it }
        assertEquals(listOf("Off", "Quiet", "Normal"), list.entries.map { it.label })
        assertEquals("the one in use is marked", listOf(false, false, true), list.entries.map { it.icon == androidx.compose.material.icons.Icons.Filled.RadioButtonChecked })
        list.entries.forEach { it.onSelect() }
        assertEquals(listOf(LEVEL_OFF, LEVEL_QUIET, LEVEL_NORMAL), set)
    }

    // What a phone had before keeps playing as loud as Drew wants: Off stays off; On, the
    // Normal of -14 and the day's Loud of -11 are all Normal now (-11).
    @Test fun whatWasChosenBeforeIsCarriedOver() {
        assertEquals(LEVEL_OFF, levellingMode(null, wasOn = false))
        assertEquals(LEVEL_NORMAL, levellingMode(null, wasOn = true))
        assertEquals(LEVEL_NORMAL, levellingMode(null, null))
        // Turned off in a version before the choices, then Loud chosen: the old flag still says
        // off, and what was chosen last, Loud, is Normal now.
        assertEquals(LEVEL_NORMAL, levellingMode("loud", wasOn = false))
        assertEquals(LEVEL_QUIET, levellingMode(LEVEL_QUIET, wasOn = false))
        assertEquals("anything else is Normal", LEVEL_NORMAL, levellingMode("louder", null))
    }

    // Drew 2026-12-17: -11 "sounds more similar to YT Music", so it is Normal; -14, which
    // sounded quiet (the library is mastered at a median -8.2 LUFS), is the choice Quiet.
    @Test fun normalIsElevenAndQuietIsFourteen() {
        assertEquals(-11.0, TARGET_LUFS, 0.0)
        assertEquals("a loud master comes down 3 dB", -3.0, levelGain(song(loudness = -8.0), false), 0.0)
        assertEquals("on Quiet, 6", -6.0, levelGain(song(loudness = -8.0), false, target = QUIET_LUFS), 0.0)
        assertEquals("a quiet one is still never turned up into clipping", 2.0, levelGain(song(loudness = -20.0, peak = -2.0), false), 0.0)
        assertEquals("nor past the limit", 9.0, levelGain(song(loudness = -40.0, peak = -30.0), false), 0.0)
    }

    @Test fun aSongCarriesItsQuietFiguresAndThePlayerTurnsByThemOnQuiet() {
        val t = MusicTrack(id = "t1", albumId = "al-1", loudness = -8.0, albumLoudness = -9.0)
        val level = levelOf(songItem(t, "http://roxy", null))
        assertEquals(listOf(-3.0, -2.0, -6.0, -5.0), listOf(level.alone, level.amongAlbum, level.aloneQuiet, level.amongAlbumQuiet))
        assertEquals(-3.0, gainFor(level, before = null, after = null, mode = LEVEL_NORMAL), 0.0)
        assertEquals(-6.0, gainFor(level, before = null, after = null, mode = LEVEL_QUIET), 0.0)
        assertEquals(0.0, gainFor(level, before = null, after = null, mode = LEVEL_OFF), 0.0)
        val sibling = Level("t2", "al-1", alone = 0.0, amongAlbum = -2.0, aloneQuiet = 0.0, amongAlbumQuiet = -5.0)
        assertEquals("beside its album: the album's Quiet figure", -5.0, gainFor(level, before = sibling, after = null, mode = LEVEL_QUIET), 0.0)
        // A song put in the player without Quiet's figures carries Normal's alone: Quiet turns it by those.
        val old = androidx.media3.common.MediaItem.Builder().setMediaId("t3").setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder().setExtras(android.os.Bundle().apply { putDouble("roxy.level", -3.0); putDouble("roxy.level.album", -2.0) }).build(),
        ).build()
        assertEquals(-3.0, gainFor(levelOf(old), before = null, after = null, mode = LEVEL_QUIET), 0.0)
    }

    // ---- what the player's service goes by

    @Test fun aSongCarriesWhatItIsTurnedByAloneAndAmongItsAlbumAndTheAlbumItIsOf() {
        val t = MusicTrack(id = "t1", albumId = "al-1", loudness = -19.0, albumLoudness = -10.0)
        val item = songItem(t, "http://roxy", null)
        val level = levelOf(item)
        assertEquals(listOf<Any?>("t1", "al-1", 8.0, -1.0), listOf(level.id, level.albumId, level.alone, level.amongAlbum))
        assertEquals("a song with no album and no measurement", listOf<Any?>("t2", null, 0.0, 0.0), levelOf(songItem(MusicTrack(id = "t2"), "http://roxy", null)).let { listOf(it.id, it.albumId, it.alone, it.amongAlbum) })
    }

    @Test fun thePlayerTurnsASongByItsAlbumsFigureOnlyBesideAnotherSongOfThatAlbum() {
        val quiet = Level("a1", "A", alone = 8.0, amongAlbum = -4.0)
        val sibling = Level("a2", "A", alone = 1.0, amongAlbum = -4.0)
        val other = Level("b1", "B", alone = -6.0, amongAlbum = -6.0)
        assertEquals("the album plays through: the quiet song stays quiet", -4.0, gainFor(quiet, before = null, after = sibling, mode = LEVEL_NORMAL), 0.0)
        assertEquals(-4.0, gainFor(quiet, before = sibling, after = other, mode = LEVEL_NORMAL), 0.0)
        assertEquals("among other albums' songs it is brought up by itself", 8.0, gainFor(quiet, before = other, after = other, mode = LEVEL_NORMAL), 0.0)
        assertEquals("the same song again is not a sibling", 8.0, gainFor(quiet, before = quiet, after = null, mode = LEVEL_NORMAL), 0.0)
        assertEquals("levelling turned off: nothing is turned", 0.0, gainFor(quiet, before = sibling, after = sibling, mode = LEVEL_OFF), 0.0)
        assertEquals(1.0, gainFor(sibling.copy(albumId = null), before = quiet, after = quiet, mode = LEVEL_NORMAL), 0.0)
        // Two songs of no album side by side are not an album.
        assertEquals(2.0, gainFor(Level("x", null, alone = 2.0, amongAlbum = 7.0), before = Level("y", null, alone = 0.0, amongAlbum = 0.0), after = null, mode = LEVEL_NORMAL), 0.0)
    }

    @Test fun aDecoderIsAskedForFloatsOnlyWhereTheSongHasMoreThan16Bits() {
        // A FLAC of 16 bits, asked for as floats, came back from the phone's own decoder at twice its speed.
        assertFalse("a song of 16 bits", floatsWanted(C.ENCODING_PCM_16BIT))
        assertFalse("a packing with no bits to speak of (MP3, AAC)", floatsWanted(Format.NO_VALUE))
        assertFalse(floatsWanted(C.ENCODING_PCM_8BIT))
        assertTrue("a song of 24 bits keeps its bits as floats", floatsWanted(C.ENCODING_PCM_24BIT))
        assertTrue(floatsWanted(C.ENCODING_PCM_32BIT) && floatsWanted(C.ENCODING_PCM_FLOAT) && floatsWanted(C.ENCODING_PCM_24BIT_BIG_ENDIAN))
        // What the decoder is asked: the player's own asking changed for a song of 16 bits, left as it is for one of 24.
        fun asked(bits: Int): Int {
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setSampleRate(44_100).setChannelCount(2).setPcmEncoding(bits).build()
            val media = android.media.MediaFormat.createAudioFormat("audio/flac", 44_100, 2).apply { setInteger(android.media.MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_FLOAT) }
            if (media.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING) && !floatsWanted(format.pcmEncoding)) media.setInteger(android.media.MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            return media.getInteger(android.media.MediaFormat.KEY_PCM_ENCODING)
        }
        assertEquals(listOf(android.media.AudioFormat.ENCODING_PCM_16BIT, android.media.AudioFormat.ENCODING_PCM_FLOAT), listOf(asked(C.ENCODING_PCM_16BIT), asked(C.ENCODING_PCM_24BIT)))
    }

    // ---- the level the player's moving background follows (SoundLevel)

    @Test fun theSoundPathSaysHowLoudItIsOnlyWhileSomebodyLooks() {
        SoundLevel.forget()
        try {
            val step = sink(C.ENCODING_PCM_16BIT)
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(if (it % 2 == 0) 3277 else -3277) } }, 0, 1))
            assertEquals("nobody looks: nothing is read", 0f, SoundLevel.now(), 0f)
            val stop = SoundLevel.watch()
            try {
                assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(if (it % 2 == 0) 3277 else -3277) } }, 0, 1))
                // -20 dBFS, heard at the stand-in's position (0): the buffer's time has come.
                assertEquals(0.6f, SoundLevel.now(), 0.01f)
            } finally {
                stop()
            }
        } finally {
            SoundLevel.forget()
        }
    }

    @Test fun theLevelSaidIsOfTheLevelledSound() {
        SoundLevel.forget()
        val stop = SoundLevel.watch()
        try {
            // Turned down by half: 6 dB less of the 50 the level spans.
            val step = sink(C.ENCODING_PCM_FLOAT).apply { factor = 0.5f }
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putFloat(if (it % 2 == 0) 0.1f else -0.1f) } }, 0, 1))
            assertEquals(0.6f - 6.02f / 50f, SoundLevel.now(), 0.01f)
        } finally {
            stop()
            SoundLevel.forget()
        }
    }

    @Test fun aLevelIsSaidWhenItsSoundIsHeardNotWhenItIsHandedOn() {
        SoundLevel.forget()
        val stop = SoundLevel.watch()
        try {
            val step = sink(C.ENCODING_PCM_16BIT)
            // Handed on now, heard in half a second (the stand-in is still at 0): not said yet.
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(32767) } }, 500_000, 1))
            assertEquals(0f, SoundLevel.now(), 0f)
        } finally {
            stop()
            SoundLevel.forget()
        }
    }

    @Test fun aLookEndedIsNotSpokenInto() {
        SoundLevel.forget()
        try {
            val step = sink(C.ENCODING_PCM_16BIT)
            val stop = SoundLevel.watch()
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(if (it % 2 == 0) 3277 else -3277) } }, 0, 1))
            assertEquals(0.6f, SoundLevel.now(), 0.01f)
            stop()
            Thread.sleep(40) // past the 25 ms between two sayings
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(0) } }, 1_000, 1))
            assertEquals("nobody looks: what was heard before is not said", 0f, SoundLevel.now(), 0f)
        } finally {
            SoundLevel.forget()
        }
    }

    @Test fun whatPlayedWhileNobodyLookedIsNotRead() {
        SoundLevel.forget()
        try {
            val step = sink(C.ENCODING_PCM_16BIT)
            // Loud, heard now, while nobody looks: not read (reading it would cost for nothing).
            assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(32767) } }, 0, 1))
            val stop = SoundLevel.watch()
            try {
                // Somebody looks: the next buffer is heard later, so there is no level of what is heard now.
                assertTrue(step.handleBuffer(buffer { b -> repeat(8) { b.putShort(3277) } }, 500_000, 1))
                assertEquals(0f, SoundLevel.now(), 0f)
            } finally {
                stop()
            }
        } finally {
            SoundLevel.forget()
        }
    }

    @Test fun theSoundIsSplitIntoBandsOnlyWhileAVisualiserLooks() {
        SoundLevel.forget()
        val stop = SoundLevel.watch()
        try {
            val step = sink(C.ENCODING_PCM_FLOAT)
            // 2048 samples of a 1 kHz tone at 96 kHz, two channels, in buffers of 64 bytes (8 frames).
            fun tone(frames: Int, from: Int) = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder()).also { b ->
                for (i in 0 until frames) repeat(2) { b.putFloat(0.5f * kotlin.math.sin(2 * Math.PI * 1000 * (from + i) / 96_000).toFloat()) }
                b.flip()
            }
            val out = FloatArray(SoundBands.COUNT)
            assertTrue(step.handleBuffer(tone(SoundBands.SIZE, 0), 0, 1))
            assertFalse("nobody looks at the bands: none said", SoundLevel.bandsNow(out))
            val bands = SoundLevel.watchBands()
            try {
                Thread.sleep(30)
                // What played while nobody looked was not gathered: a small buffer alone fills no window.
                assertTrue(step.handleBuffer(tone(64, SoundBands.SIZE), 0, 1))
                assertFalse("nothing gathered before", SoundLevel.bandsNow(out))
                Thread.sleep(30)
                assertTrue(step.handleBuffer(tone(SoundBands.SIZE, SoundBands.SIZE + 64), 0, 1))
                assertTrue(SoundLevel.bandsNow(out))
                val own = (0 until SoundBands.COUNT).first { 1000f >= SoundBands.edges(96_000)[it] && 1000f < SoundBands.edges(96_000)[it + 1] }
                assertEquals("the tone's band is the loudest: ${out.toList()}", own, out.indices.maxBy { out[it] })
            } finally {
                bands()
            }
            assertFalse("no longer looked at: none", SoundLevel.bandsNow(out))
            Thread.sleep(30)
            assertTrue(step.handleBuffer(tone(64, 3 * SoundBands.SIZE), 0, 1))
            assertFalse("and none said again from what was gathered", SoundLevel.bandsNow(out))
        } finally {
            stop()
            SoundLevel.forget()
        }
    }
}
