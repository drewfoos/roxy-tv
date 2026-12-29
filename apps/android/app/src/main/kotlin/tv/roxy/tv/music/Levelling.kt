package tv.roxy.tv.music

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import timber.log.Timber
import tv.roxy.tv.api.MusicTrack
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Songs brought to one loudness, by the web player's rule (`levelGain` and `inAlbumRun` in
 * apps/web/src/music/stream.ts; the cases of stream.test.ts are LevellingTest's). The
 * server measures each song and each album (EBU R 128); the player only turns the volume.
 */

/**
 * The loudness songs are brought to (LUFS): Normal. Drew 2026-12-17, after trying both:
 * -11 "sounds more similar to YT Music"; -14 (Spotify's and YouTube's stated figure) was
 * quiet beside other apps, the library being mastered at a median -8.2 LUFS (nearly every
 * song came down ~6 dB). -14 is the choice "Quiet".
 */
const val TARGET_LUFS = -11.0

/** The loudness of "Quiet" (LUFS): what Normal was before, 3 dB below it. */
const val QUIET_LUFS = -14.0

/** Levelling's choices (the setting, as on the web: Prefs.musicLevelling). */
const val LEVEL_OFF = "off"
const val LEVEL_QUIET = "quiet"
const val LEVEL_NORMAL = "normal"

/**
 * The setting as stored ([mode]), or as it was before it had choices ([wasOn]: on or off):
 * Normal until set. "loud" (-11, a choice for a day) is Normal now, and the Normal of before
 * (-14) became Normal at its new loudness, as Drew asked: the louder one is what plays.
 */
fun levellingMode(mode: String?, wasOn: Boolean?): String = when (mode) {
    LEVEL_OFF, LEVEL_QUIET, LEVEL_NORMAL -> mode
    "loud" -> LEVEL_NORMAL
    else -> if (wasOn == false) LEVEL_OFF else LEVEL_NORMAL
}

/** The most a quiet song is turned up, and a loud one down (dB). */
private const val MAX_BOOST = 9.0
private const val MAX_CUT = -18.0

/** Whether the song at [index] follows or precedes another song of its album in the queue. */
fun inAlbumRun(tracks: List<MusicTrack>, index: Int): Boolean {
    val t = tracks.getOrNull(index) ?: return false
    val album = t.albumId?.takeIf { it.isNotEmpty() } ?: return false
    fun beside(o: MusicTrack?) = o != null && o.id != t.id && o.albumId == album
    return beside(tracks.getOrNull(index - 1)) || beside(tracks.getOrNull(index + 1))
}

/**
 * How much to turn a song up or down (dB) so that songs are as loud as each other. Played
 * among other songs of its album ([amongItsAlbum]) the album's loudness is used, so the
 * quiet song of an album stays quieter than the loud one. Without a measurement the file's
 * ReplayGain tag is used (it says how far a song is from -18 LUFS); without either the
 * song is left alone. A song is never turned up so far that its peaks would clip; as part
 * of its album the room there is to turn it up is the album's (its highest peak), so that
 * every song of the album is turned by the same amount: by each song's own peak the loud
 * ones would be held back and the quiet ones not, and the album's balance would be gone.
 */
fun levelGain(t: MusicTrack, amongItsAlbum: Boolean, target: Double = TARGET_LUFS): Double {
    var peak = t.peak
    val loudness: Double? = when {
        amongItsAlbum && t.albumLoudness != null -> {
            peak = t.albumPeak ?: t.peak
            t.albumLoudness
        }
        t.loudness != null -> t.loudness
        // Held by the peak tagged with the gain, and never turned up without one (0 dBFS):
        // a tag gain alone turned loud masters up 9 dB, clipping.
        amongItsAlbum && t.gainAlbum != null -> {
            peak = t.gainAlbumPeak ?: 0.0
            -18 - t.gainAlbum
        }
        t.gainTrack != null -> {
            peak = t.gainTrackPeak ?: 0.0
            -18 - t.gainTrack
        }
        else -> null
    }
    if (loudness == null || loudness <= -70) return 0.0
    var gain = target - loudness
    if (peak != null && gain > -peak) gain = -peak
    return (gain.coerceIn(MAX_CUT, MAX_BOOST) * 10).roundToInt() / 10.0
}

/**
 * What the player's service knows of a song for its levelling: which song of which album, and
 * by how much it is turned alone and among its album (dB), to Normal and to Quiet.
 */
data class Level(
    val id: String, val albumId: String?, val alone: Double, val amongAlbum: Double,
    val aloneQuiet: Double = alone, val amongAlbumQuiet: Double = amongAlbum,
)

private const val EXTRA_ALBUM = "roxy.album"
private const val EXTRA_LEVEL = "roxy.level"
private const val EXTRA_LEVEL_ALBUM = "roxy.level.album"
private const val EXTRA_LEVEL_QUIET = "roxy.level.quiet"
private const val EXTRA_LEVEL_ALBUM_QUIET = "roxy.level.album.quiet"

/** What a song's levelling goes by, as it travels with the song to the player ([levelOf] reads it back). */
fun levelExtras(t: MusicTrack): Bundle = Bundle().apply {
    t.albumId?.takeIf { it.isNotEmpty() }?.let { putString(EXTRA_ALBUM, it) }
    putDouble(EXTRA_LEVEL, levelGain(t, amongItsAlbum = false))
    putDouble(EXTRA_LEVEL_ALBUM, levelGain(t, amongItsAlbum = true))
    putDouble(EXTRA_LEVEL_QUIET, levelGain(t, amongItsAlbum = false, target = QUIET_LUFS))
    putDouble(EXTRA_LEVEL_ALBUM_QUIET, levelGain(t, amongItsAlbum = true, target = QUIET_LUFS))
}

fun levelOf(item: MediaItem): Level {
    val extras = item.mediaMetadata.extras
    val alone = extras?.getDouble(EXTRA_LEVEL) ?: 0.0
    val amongAlbum = extras?.getDouble(EXTRA_LEVEL_ALBUM) ?: 0.0
    // A song put in the player without Quiet's figures carries Normal's alone: those.
    val aloneQuiet = if (extras?.containsKey(EXTRA_LEVEL_QUIET) == true) extras.getDouble(EXTRA_LEVEL_QUIET) else alone
    val amongAlbumQuiet = if (extras?.containsKey(EXTRA_LEVEL_ALBUM_QUIET) == true) extras.getDouble(EXTRA_LEVEL_ALBUM_QUIET) else amongAlbum
    return Level(item.mediaId, extras?.getString(EXTRA_ALBUM), alone, amongAlbum, aloneQuiet, amongAlbumQuiet)
}

/**
 * By how much the song [own] is turned (dB) between the songs [before] and [after] it in
 * the queue: by its album's figure beside another song of that album, else by its own.
 * [mode]: the setting ([LEVEL_OFF]: nothing is turned; [LEVEL_QUIET]: Quiet's figures).
 */
fun gainFor(own: Level, before: Level?, after: Level?, mode: String): Double {
    if (mode == LEVEL_OFF) return 0.0
    val quiet = mode == LEVEL_QUIET
    fun beside(o: Level?) = o != null && own.albumId != null && o.id != own.id && o.albumId == own.albumId
    return if (beside(before) || beside(after)) (if (quiet) own.amongAlbumQuiet else own.amongAlbum) else (if (quiet) own.aloneQuiet else own.alone)
}

/**
 * The place in the queue of the song that follows the one at [at] by itself: that song again
 * while one song is repeated, else the player's next ([next]; null at the queue's end).
 */
fun followingIndex(at: Int, next: Int?, repeatOne: Boolean): Int? = if (repeatOne) at else next

/** A gain in dB as what a sample is multiplied by. */
fun gainFactor(db: Double): Float = 10.0.pow(db / 20.0).toFloat()

/** A 16-bit sample turned by [factor], kept inside what 16 bits hold (the peak guard keeps it there; this is for a figure that was wrong). */
fun scaled(sample: Short, factor: Float): Short = (sample * factor).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

/**
 * The step of the player's sound path that turns the volume of what plays by [factor]: the
 * levelling. It lies over the player's own way out (its audio sink) and scales the samples
 * handed to it, 16-bit ones and floats alike; sound that is not samples (handed on as it
 * was encoded) passes untouched. At 1 it changes nothing and copies nothing.
 *
 * It is here and not among the player's audio processors because those are passed by for
 * float sound, and float is how a song of 24 bits keeps its bits (measured on the S25
 * Ultra, 2026-12-15: the song reached the mixer as float, and a processor was never
 * given it).
 *
 * The service says the gain of the song that plays and of the one that follows it by itself
 * ([level]). Where one song runs into the next, the next one's gain is taken at its very
 * first sample ([handleDiscontinuity]: the player's renderer says there that a new stream
 * begins). It used to be set when the player said the next song had begun, which is when
 * that song is HEARD: by then half a second of it had been handed on (the player keeps
 * that much ahead), turned by the last song's gain, and the gain jumped half a second into
 * the song: by a median 1.8 dB on shuffle, by 3 dB or more at one change in four (Kodi
 * audit, 2026-12-19). Kodi and the web player give each song its gain from its first sample.
 */
@OptIn(UnstableApi::class)
class LevelSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    /** What the samples handed on now are turned by. */
    @Volatile var factor: Float = 1f

    private val lock = Any()
    /** The gain of the song that follows by itself; null: nothing follows, or it has been taken. */
    private var following: Float? = null
    /** [following] was taken at a change of stream, and the service has not yet heard that the song began: what it was, and the gain before it. */
    private var taken: Float? = null
    private var before = 1f
    /** Nothing was handed on since the way out was last emptied (or ever): the stream that starts now is the one the service set [factor] for. */
    @Volatile private var fresh = true

    /**
     * The gain of the song that plays ([now]) and of the one that follows it by itself
     * ([next]; null: none does). From the service, when a song begins, when the queue around
     * it changes and when the setting does. While the sound handed on is already the next
     * song's (the player says a song has begun when it is heard, half a second after its
     * first samples went out), [next] is what is being handed on, and stays.
     */
    fun level(now: Float, next: Float?) = synchronized(lock) {
        if (taken != null) {
            before = now
            if (next != null) { taken = next; factor = next }
        } else {
            factor = now
            following = next
        }
    }

    /** The player said another song has begun (it is heard now): what was taken ahead for it is simply its gain from here on. */
    fun arrived() = synchronized(lock) { taken = null }

    /**
     * A new stream begins with the next buffer. After the last song's samples, it is the song
     * that follows by itself: its gain from its first sample. Right after the way out was
     * emptied (a song pressed, a seek, the first song) it is the stream the service has
     * already set the gain for, and nothing is taken.
     */
    override fun handleDiscontinuity() {
        synchronized(lock) {
            val next = following
            if (!fresh && next != null) {
                before = factor
                taken = next
                following = null
                factor = next
            }
        }
        super.handleDiscontinuity()
    }

    /**
     * The way out was emptied (a seek, another song chosen). A gain taken ahead for a song
     * that was not heard yet is given back: what plays on from here is the song the player
     * was still on, unless the service says otherwise ([level], [arrived]).
     */
    private fun emptied() = synchronized(lock) {
        taken?.let { following = it; factor = before; taken = null }
        fresh = true
    }

    /** How loud the player wants it (another app's short sound lowers it), and whether it is held at nothing instead: paused. */
    private var volume = 1f
    private var hushed = false

    /**
     * Paused is silent. Once the last samples of a song are handed to the phone's sound output
     * it is told to play out what it holds (up to half a second), and from then on it cannot be
     * paused: the player leaves it alone, and the end of the song was heard under a pause, a
     * call or a video, or out of the phone itself when the headphones were pulled. So it was
     * at the end of the queue, and before any song of another sample rate, which gets an
     * output of its own. Its volume still counts while it plays out: that is taken away.
     *
     * (The player pauses here too when all of the queue was heard: nothing is left then, and
     * the very last of it, still on its way to the ear, is not cut.)
     */
    override fun pause() {
        if (hasPendingData()) { hushed = true; super.setVolume(0f) }
        super.pause()
    }

    override fun play() {
        if (hushed) { hushed = false; super.setVolume(volume) }
        super.play()
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        if (!hushed) super.setVolume(volume)
    }

    /** How the samples come: C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, or nothing this step turns. */
    private var encoding = Format.NO_VALUE

    /** The buffer being handed on in place of [of], turned: the sink may ask for the same one again until it has taken all of it. */
    private var turned: ByteBuffer? = null
    private var of: ByteBuffer? = null
    private var room: ByteBuffer? = null

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        val samples = format.sampleMimeType == MimeTypes.AUDIO_RAW && (format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT)
        encoding = if (samples) format.pcmEncoding else Format.NO_VALUE
        channels = format.channelCount.coerceAtLeast(1)
        split = if (samples && format.sampleRate > 0) SoundBands(format.sampleRate) else null
        heardBands.clear()
        // Said once a stream: which sound the step was given, for the log of a phone it is tried on.
        Timber.i("music: the levelling step %s (%s, %d Hz)", if (samples) "has the sound" else "is passed by", soundName(format), format.sampleRate)
        turned = null
        of = null
        super.configure(audioSinkConfig)
    }

    /** The levels of what was handed on, by when it is heard (SoundLevel: only while somebody looks). */
    private val heard = LevelTimeline()
    private var saidAtNs = 0L

    /** The sound split into bands for a visualiser (only while one looks: SoundLevel.bandsWatched), by when it is heard. */
    private var split: SoundBands? = null
    private var channels = 1
    private val heardBands = BandTimeline()
    private val bandsNow = FloatArray(SoundBands.COUNT)

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (fresh) fresh = false
        val by = factor
        if (of !== buffer) {
            // A new buffer: turned into a copy, unless there is nothing to turn.
            of = buffer
            turned = if (encoding == Format.NO_VALUE || by == 1f || !buffer.hasRemaining()) null else turn(buffer, by)
            // The level of what is heard: the levelled copy where there is one.
            if (SoundLevel.watched && encoding != Format.NO_VALUE) heard.add(presentationTimeUs, SoundLevel.of(turned ?: buffer, encoding == C.ENCODING_PCM_FLOAT))
            val bands = split
            if (bands != null && SoundLevel.bandsWatched) {
                bands.take(turned ?: buffer, encoding == C.ENCODING_PCM_FLOAT, channels)
                if (bands.bands(bandsNow)) heardBands.add(presentationTimeUs, bandsNow)
            }
        }
        sayLevel()
        val copy = turned ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { if (it) of = null }
        val taken = super.handleBuffer(copy, presentationTimeUs, encodedAccessUnitCount)
        if (taken) {
            // All of the copy went out: so did all of what it was made from.
            buffer.position(buffer.limit())
            turned = null
            of = null
        }
        return taken
    }

    /** Says the level of the sound heard now, at most every 25 ms (the player asks this step every 10 or so). */
    private fun sayLevel() {
        if (!SoundLevel.watched) return
        val now = System.nanoTime()
        if (now - saidAtNs < 25_000_000L) return
        saidAtNs = now
        val position = super.getCurrentPositionUs(false)
        heard.at(position)?.let { SoundLevel.say(it, now) }
        if (SoundLevel.bandsWatched) heardBands.at(position)?.let { SoundLevel.sayBands(it, now) }
    }

    private fun turn(buffer: ByteBuffer, by: Float): ByteBuffer {
        val from = buffer.duplicate().order(buffer.order())
        val out = (room?.takeIf { it.capacity() >= from.remaining() } ?: ByteBuffer.allocateDirect(from.remaining()).also { room = it }).apply { clear(); order(buffer.order()) }
        if (encoding == C.ENCODING_PCM_FLOAT) while (from.remaining() >= 4) out.putFloat(from.float * by)
        else while (from.remaining() >= 2) out.putShort(scaled(from.short, by))
        // (A buffer that does not end on a whole sample: what is left goes on as it is.)
        while (from.hasRemaining()) out.put(from.get())
        out.flip()
        return out
    }

    override fun flush() {
        emptied()
        turned = null
        of = null
        heard.clear()
        heardBands.clear()
        split?.clear()
        super.flush()
    }

    override fun reset() {
        emptied()
        turned = null
        of = null
        room = null
        super.reset()
    }

    private fun soundName(format: Format): String = when {
        format.sampleMimeType != MimeTypes.AUDIO_RAW -> format.sampleMimeType.orEmpty()
        format.pcmEncoding == C.ENCODING_PCM_16BIT -> "16-bit"
        format.pcmEncoding == C.ENCODING_PCM_FLOAT -> "float"
        else -> "samples of kind " + format.pcmEncoding
    }
}

/**
 * Whether a decoder is asked to hand a song's sound over as floats: only where the song
 * has more than 16 bits ([pcmEncoding]: how its samples are said to come, as the player's
 * format of the song says). A song of 16 bits, and one of a packing that has no bits to
 * speak of (MP3, AAC), loses nothing as 16-bit samples, and the plain way is the one every
 * decoder gets right: asked for floats for a FLAC of 16 bits, the Galaxy S25 Ultra's own
 * decoder handed back half of every block, and the song played at twice its speed
 * (measured there 2026-12-15: the song's place moved 39.7 s in 19.9 s).
 */
fun floatsWanted(pcmEncoding: Int): Boolean =
    pcmEncoding == C.ENCODING_PCM_24BIT || pcmEncoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || pcmEncoding == C.ENCODING_PCM_32BIT || pcmEncoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN || pcmEncoding == C.ENCODING_PCM_FLOAT

/** The player's audio renderer, which asks a decoder for floats only where [floatsWanted] (the player's own asks every decoder, whatever the song). */
@OptIn(UnstableApi::class)
internal class SongRenderer(
    context: android.content.Context, codecs: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory, selector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, fallback: Boolean,
    handler: android.os.Handler?, listener: androidx.media3.exoplayer.audio.AudioRendererEventListener?, sink: AudioSink,
) : androidx.media3.exoplayer.audio.MediaCodecAudioRenderer(context, codecs, selector, fallback, handler, listener, sink) {
    override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int, codecOperatingRate: Float): android.media.MediaFormat =
        super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate).also { asked ->
            if (asked.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING) && !floatsWanted(format.pcmEncoding)) asked.setInteger(android.media.MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
        }
}

