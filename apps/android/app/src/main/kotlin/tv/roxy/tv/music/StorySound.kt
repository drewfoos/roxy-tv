package tv.roxy.tv.music

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * The songs under a story's slides (Roxy Wrapped): a part of each, a third of the way in,
 * fading from one to the next, as the services' stories have songs under theirs. A player
 * of its own, not the music's: nothing is queued, kept or counted as a listen, and the
 * music that played is the page's to pause and take up again.
 */
interface StorySound {
    /** Plays the song (by its id; null: none) under the slide that shows; the same song plays on. */
    fun play(song: String?)
    fun mute(on: Boolean)
    fun release()
}

/** The phone's: ExoPlayer, the song fetched as the music's are ([http]: the sign-in and profile come with it). */
class ExoStorySound(context: Context, http: OkHttpClient, private val baseUrl: () -> String) : StorySound {
    private val exo = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http)))
        // Not the focus's: the page pauses the music itself, and this stops when the page goes.
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fading: Job? = null
    private var current: String? = null
    private var muted = false
    private var seekOnReady = false

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                // A third of the way in, once the song's length is known: the part most people know.
                if (state == Player.STATE_READY && seekOnReady) {
                    seekOnReady = false
                    val length = exo.duration
                    if (length != C.TIME_UNSET && length > 30_000) exo.seekTo(length / 3)
                }
            }
        })
    }

    private fun ramp(to: Float, then: () -> Unit = {}) {
        fading?.cancel()
        fading = scope.launch {
            val from = exo.volume
            val steps = 12
            for (i in 1..steps) {
                exo.volume = from + (to - from) * i / steps
                delay(FADE_MS / steps)
            }
            then()
        }
    }

    override fun play(song: String?) {
        if (muted || song == null) {
            ramp(0f) { exo.pause() }
            return
        }
        if (song == current) {
            if (!exo.isPlaying) exo.play()
            ramp(VOLUME)
            return
        }
        val start = {
            current = song
            exo.volume = 0f
            seekOnReady = true
            exo.setMediaItem(MediaItem.fromUri(streamUrl(baseUrl(), song)))
            exo.prepare()
            exo.play()
            ramp(VOLUME)
        }
        if (current != null && exo.isPlaying) ramp(0f) { start() } else start()
    }

    override fun mute(on: Boolean) {
        muted = on
        if (on) {
            current = null
            ramp(0f) { exo.pause() }
        }
    }

    override fun release() {
        scope.cancel()
        exo.release()
    }

    private companion object {
        const val VOLUME = 0.7f
        const val FADE_MS = 500L
    }
}

/**
 * What plays under each slide of a year's story (the web's music/wrapped.ts `soundtrack`,
 * the same): a song of the library by its id, null for none. [ours] the top songs the library
 * has, in order; [topArtists] and [newArtist] the songs played most of the top artists and of
 * the first new artist. The top song under the opening, the top song's slide and the
 * summary; an artist's slide their song; the others the next top songs in turn.
 */
fun storySoundtrack(slides: List<String>, ours: List<String>, topArtists: List<String?>, newArtist: String?): List<String?> {
    fun pick(i: Int) = if (ours.isEmpty()) null else ours[i % ours.size]
    var next = 2
    return slides.map { s ->
        when (s) {
            "Intro", "TopSong", "Summary" -> pick(0)
            "TopArtist" -> topArtists.getOrNull(0) ?: pick(0)
            "TopArtists" -> topArtists.getOrNull(1) ?: pick(1)
            "TopSongs" -> pick(1)
            "Found" -> newArtist ?: pick(next++)
            else -> pick(next++)
        }
    }
}
