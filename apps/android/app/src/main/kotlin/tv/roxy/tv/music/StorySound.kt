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
 * The slides of a year's story that share a song (the web's music/wrapped.ts PARTS, the
 * same): a song plays on over the two or three slides of one part of the story (the owner:
 * "a lot of repeat songs, maybe stretch a song out over 2 to 3 cards"), and no song comes
 * twice while there are others. In the order the parts choose: the top song's part (that
 * song), the artists' (the top artist's song), the new artists' (the first one's), then the
 * others the next top songs not heard yet.
 */
private val PARTS: List<Pair<List<String>, String>> = listOf(
    listOf("TopSong", "TopSongs") to "top",
    listOf("Intro", "TopArtist", "TopArtists") to "artist",
    listOf("Found", "Days") to "new",
    listOf("Albums", "Genres", "When") to "",
    listOf("Missing", "Summary") to "",
)

/**
 * What plays under each slide: a song of the library by its id, null for none. [ours] the
 * top songs the library has, in order; [topArtist] and [newArtist] the songs played most of
 * the top artist and of the first new artist.
 */
fun storySoundtrack(slides: List<String>, ours: List<String>, topArtist: String?, newArtist: String?): List<String?> {
    val pool = (ours + listOfNotNull(topArtist, newArtist)).distinct()
    val used = HashSet<String>()
    fun take(want: String?): String? {
        val id = if (want != null && want !in used) want else pool.firstOrNull { it !in used } ?: want ?: pool.firstOrNull()
        if (id != null) used += id
        return id
    }
    val song = HashMap<String, String?>()
    for ((part, kind) in PARTS) {
        val here = part.filter { it in slides }
        if (here.isEmpty()) continue
        val id = take(
            when (kind) {
                "top" -> ours.firstOrNull()
                "artist" -> topArtist
                "new" -> newArtist
                else -> null
            },
        )
        for (s in here) song[s] = id
    }
    return slides.map { song[it] }
}
