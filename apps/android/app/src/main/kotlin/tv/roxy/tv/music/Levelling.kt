package tv.roxy.tv.music

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import tv.roxy.tv.api.MusicTrack
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Songs brought to one loudness, by the web player's rule (`levelGain` and `inAlbumRun` in
 * apps/web/src/music/stream.ts; the cases of stream.test.ts are LevellingTest's). The
 * server measures each song and each album (EBU R 128); the player only turns the volume.
 */

/** The loudness songs are brought to (LUFS): what the streaming services use. */
const val TARGET_LUFS = -14.0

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
fun levelGain(t: MusicTrack, amongItsAlbum: Boolean): Double {
    var peak = t.peak
    val loudness: Double? = when {
        amongItsAlbum && t.albumLoudness != null -> {
            peak = t.albumPeak ?: t.peak
            t.albumLoudness
        }
        t.loudness != null -> t.loudness
        amongItsAlbum && t.gainAlbum != null -> -18 - t.gainAlbum
        t.gainTrack != null -> -18 - t.gainTrack
        else -> null
    }
    if (loudness == null || loudness <= -70) return 0.0
    var gain = TARGET_LUFS - loudness
    if (peak != null && gain > -peak) gain = -peak
    return (gain.coerceIn(MAX_CUT, MAX_BOOST) * 10).roundToInt() / 10.0
}

/** What the player's service knows of a song for its levelling: which song of which album, and by how much it is turned alone and among its album (dB). */
data class Level(val id: String, val albumId: String?, val alone: Double, val amongAlbum: Double)

private const val EXTRA_ALBUM = "roxy.album"
private const val EXTRA_LEVEL = "roxy.level"
private const val EXTRA_LEVEL_ALBUM = "roxy.level.album"

/** What a song's levelling goes by, as it travels with the song to the player ([levelOf] reads it back). */
fun levelExtras(t: MusicTrack): Bundle = Bundle().apply {
    t.albumId?.takeIf { it.isNotEmpty() }?.let { putString(EXTRA_ALBUM, it) }
    putDouble(EXTRA_LEVEL, levelGain(t, amongItsAlbum = false))
    putDouble(EXTRA_LEVEL_ALBUM, levelGain(t, amongItsAlbum = true))
}

fun levelOf(item: MediaItem): Level {
    val extras = item.mediaMetadata.extras
    return Level(item.mediaId, extras?.getString(EXTRA_ALBUM), extras?.getDouble(EXTRA_LEVEL) ?: 0.0, extras?.getDouble(EXTRA_LEVEL_ALBUM) ?: 0.0)
}

/**
 * By how much the song [own] is turned (dB) between the songs [before] and [after] it in
 * the queue: by its album's figure beside another song of that album, else by its own.
 * [on]: levelling is on (it is a setting; off, nothing is turned).
 */
fun gainFor(own: Level, before: Level?, after: Level?, on: Boolean): Double {
    if (!on) return 0.0
    fun beside(o: Level?) = o != null && own.albumId != null && o.id != own.id && o.albumId == own.albumId
    return if (beside(before) || beside(after)) own.amongAlbum else own.alone
}

/** A gain in dB as what a sample is multiplied by. */
fun gainFactor(db: Double): Float = 10.0.pow(db / 20.0).toFloat()

/** A 16-bit sample turned by [factor], kept inside what 16 bits hold (the peak guard keeps it there; this is for a figure that was wrong). */
fun scaled(sample: Short, factor: Float): Short = (sample * factor).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

/**
 * The step of the player's sound path that turns the volume of what plays by [factor]:
 * the levelling. It is there for the sound the player hands on as 16-bit samples or as
 * floats; anything else passes it by untouched. At 1 it changes nothing, bit for bit.
 * The factor is set when a song starts (MusicService), not at the very sample where one
 * song runs into the next: songs of one album played in a row are turned by the same
 * amount, so where a join has to be exact there is no step to hear.
 */
@OptIn(UnstableApi::class)
class GainProcessor : BaseAudioProcessor() {
    @Volatile var factor: Float = 1f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val by = factor
        val out = replaceOutputBuffer(inputBuffer.remaining())
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            while (inputBuffer.remaining() >= 4) out.putFloat(inputBuffer.float * by)
        } else {
            while (inputBuffer.remaining() >= 2) out.putShort(if (by == 1f) inputBuffer.short else scaled(inputBuffer.short, by))
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }
}
