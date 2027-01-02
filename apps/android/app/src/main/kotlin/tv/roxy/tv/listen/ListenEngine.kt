package tv.roxy.tv.listen

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import tv.roxy.tv.music.songBufferBytes
import tv.roxy.tv.music.songLoadControl

/** One of the files of what is heard, and where it begins in the whole. [here]: it is a copy on the phone. */
data class SoundPart(val uri: String, val startMs: Long, val here: Boolean = false)

/**
 * What makes the sound of podcasts and audiobooks, as far as [ListenPlayer] needs it: the
 * rules (where it goes on, what the server is told, what happens at the end) are the
 * player's and are tested without any sound.
 *
 * A place is a time in the whole: a book is several files, one after the other.
 */
interface ListenEngine {
    interface Told {
        /** Sound is coming out. */
        fun sounding()
        /** It should sound and has nothing to play yet. */
        fun waiting()
        /** Something else paused it for good: another app's sound, the headphones pulled out. */
        fun stopped()
        /** A call or another app's short sound holds it back; it goes on by itself after it. */
        fun held(on: Boolean)
        fun ended()
        fun failed(why: Throwable)
    }

    /** Takes [parts] in and goes to [atMs]; it makes no sound before [play]. */
    fun load(parts: List<SoundPart>, atMs: Long)
    fun play()
    fun pause()
    fun seek(ms: Long)
    /** Lets go of what it has. */
    fun empty()
    fun release()
    val positionMs: Long
    /** How long the one file is by itself; 0 while it is not known, or of several files. */
    val lengthMs: Long
    fun speed(v: Float)
    fun volume(v: Float)
    fun skipSilence(on: Boolean)
    var told: Told?
}

/** Which of [parts] holds the moment [ms] of the whole. */
fun partAt(parts: List<SoundPart>, ms: Long): Int = parts.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)

/** The engine on a device: a Media3 player of its own, apart from the music's (another queue, other rules, speech and not music to the system). */
@OptIn(UnstableApi::class)
class ExoListenEngine(context: Context, source: DataSource.Factory, private val bufferBytes: Int = songBufferBytes(0)) : ListenEngine {
    override var told: ListenEngine.Told? = null
    private var parts: List<SoundPart> = emptyList()

    private val player: ExoPlayer = ExoPlayer.Builder(context)
        // (A file with no table of its places is gone through by its steady bitrate: without it an .aac could not be moved in at all.)
        .setMediaSourceFactory(DefaultMediaSourceFactory(source, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)))
        .setLoadControl(songLoadControl(bufferBytes))
        // Speech: where another app would have music go quieter for a moment, this is paused, so no word is lost.
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), /* handleAudioFocus = */ true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) told?.sounding() }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> if (player.playWhenReady) told?.waiting()
                    Player.STATE_ENDED -> if (parts.isNotEmpty()) told?.ended()
                    else -> Unit
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) told?.stopped()
            }
            override fun onPlaybackSuppressionReasonChanged(reason: Int) { told?.held(reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) }
            override fun onPlayerError(error: PlaybackException) { told?.failed(error) }
        })
    }

    override fun load(parts: List<SoundPart>, atMs: Long) {
        this.parts = parts
        val at = partAt(parts, atMs)
        player.setWakeMode(if (parts.all { it.here }) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
        player.setMediaItems(parts.map { MediaItem.fromUri(Uri.parse(it.uri)) }, at, (atMs - parts[at].startMs).coerceAtLeast(0))
        player.prepare()
    }

    override fun play() { if (parts.isNotEmpty()) player.play() }
    override fun pause() = player.pause()

    override fun seek(ms: Long) {
        if (parts.isEmpty()) return
        val at = partAt(parts, ms)
        player.seekTo(at, (ms - parts[at].startMs).coerceAtLeast(0))
    }

    override fun empty() {
        parts = emptyList()
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    override fun release() {
        told = null
        parts = emptyList()
        player.release()
    }

    override val positionMs: Long get() {
        val at = player.currentMediaItemIndex
        val part = parts.getOrNull(at) ?: return 0
        val ms = part.startMs + player.currentPosition.coerceAtLeast(0)
        // (A book's file may sound a moment longer than the book says it is.)
        return parts.getOrNull(at + 1)?.let { minOf(ms, it.startMs) } ?: ms
    }

    override val lengthMs: Long get() = if (parts.size != 1) 0 else player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

    override fun speed(v: Float) = player.setPlaybackSpeed(v)
    override fun volume(v: Float) { player.volume = v }
    override fun skipSilence(on: Boolean) { player.skipSilenceEnabled = on }
}
