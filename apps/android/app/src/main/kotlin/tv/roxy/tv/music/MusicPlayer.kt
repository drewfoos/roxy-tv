package tv.roxy.tv.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicTrack

/** What the music is doing, for the pages: the song, whether it sounds, where it stands in its queue. */
data class NowPlaying(
    val track: MusicTrack? = null,
    /** Sound is coming out. */
    val playing: Boolean = false,
    /** It is meant to play and is not yet: the song is being fetched. */
    val loading: Boolean = false,
    val index: Int = -1,
    val count: Int = 0,
) {
    /** There is a song in the player, playing or not: the bar shows. */
    val active: Boolean get() = track != null
}

/**
 * What the player says of itself, as the pages take it. [track]: the song its current item
 * is (null: none, or one the app does not know). It is "loading" while it is meant to play
 * and is still fetching: a paused player that buffers is paused, not loading.
 */
fun nowPlaying(track: MusicTrack?, isPlaying: Boolean, playWhenReady: Boolean, state: Int, index: Int, count: Int): NowPlaying =
    NowPlaying(track = track, playing = isPlaying, loading = playWhenReady && state == Player.STATE_BUFFERING, index = index, count = count)

/** Where a song's sound is asked for: the file as it is. */
fun streamUrl(baseUrl: String, songId: String): String = baseUrl + "/v1/music/tracks/" + Uri.encode(songId) + "/stream"

/**
 * A song as the player and the system's controls take it: its id (what the app knows it
 * by), where its sound is, and what the notification and the lock screen say of it.
 */
fun songItem(t: MusicTrack, baseUrl: String, artUrl: String?): MediaItem =
    MediaItem.Builder()
        .setMediaId(t.id)
        .setUri(streamUrl(baseUrl, t.id))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setAlbumTitle(t.album)
                .setArtworkUri(artUrl?.let(Uri::parse))
                .setIsPlayable(true)
                .build(),
        )
        .build()

/**
 * The app's handle on the music: what the pages ask of the player and what they are told
 * of it. It talks to [MusicService] through its media session, as the system's own
 * controls do, so a song started here and paused from a headset are one and the same
 * state. The service is started by the first thing that needs it and not before.
 *
 * Everything here is called on the main thread.
 */
class MusicPlayer(
    private val context: Context, private val baseUrl: () -> String, private val music: () -> MusicApi,
    /** Where the queue is kept between starts of the app, and whose it is now. */
    private val kept: QueueFiles? = null, private val profile: () -> String? = { null },
) {
    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now

    /** A queue kept from earlier that the player has not been handed yet: it is, the first time the player is needed. */
    private var restored: SavedQueue? = null

    /** The profile whose queue is in the player (or waits to be). */
    private var owner: String? = null

    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()

    /** The songs in the player by their ids: the pages get the song back as they gave it. */
    private val songs = HashMap<String, MusicTrack>()

    /**
     * Puts back the queue that was kept for the profile in use, paused, where it stood: the
     * bar is there when the app opens. The player's service is not started for it; it
     * starts when the queue is first played.
     */
    fun restore() {
        if (_now.value.active) return
        val saved = kept?.read(profile()) ?: return
        restored = saved
        owner = saved.profileId
        songs.clear()
        saved.tracks.forEach { songs[it.id] = it }
        _now.value = NowPlaying(track = saved.tracks[saved.place.index], playing = false, loading = false, index = saved.place.index, count = saved.tracks.size)
    }

    /**
     * The profile in use is now [profileId]. Music is a profile's (its listens, its queue):
     * what another profile was playing ends, and its queue stays kept for when it is back;
     * the new profile gets its own back.
     */
    fun profileIs(profileId: String?) {
        if ((_now.value.active || restored != null) && owner != profileId) {
            controller?.run {
                stop()
                clearMediaItems()
            }
            restored = null
            songs.clear()
            _now.value = NowPlaying()
        }
        if (profileId != null) restore()
    }

    /** The kept queue as the player takes it, for a start that does not come from the app's pages (the system's "resume" after a restart, a headset's button). */
    fun keptItems(): Triple<List<MediaItem>, Int, Long>? {
        val saved = restored ?: kept?.read(profile()) ?: return null
        val song = saved.tracks[saved.place.index]
        return Triple(saved.tracks.map { songItem(it, baseUrl(), music().artUrl(it.art, COVER_PX)) }, saved.place.index, resumeAt(saved.place.positionMs, song.measuredMs ?: song.durationMs))
    }

    /** The player's service has started: the app follows it from now on, whoever started it. */
    fun attach() = withController { }

    /** Plays [tracks] from the one at [index]: they become the queue. */
    fun play(tracks: List<MusicTrack>, index: Int) {
        if (tracks.isEmpty()) return
        val start = index.coerceIn(tracks.indices)
        restored = null
        owner = profile()
        songs.clear()
        tracks.forEach { songs[it.id] = it }
        kept?.saveSongs(owner, tracks, QueuePlace(start, 0))
        val items = tracks.map { songItem(it, baseUrl(), music().artUrl(it.art, COVER_PX)) }
        // Said at once, before the service has answered: the bar is there with the press.
        _now.value = NowPlaying(track = tracks[start], playing = false, loading = true, index = start, count = tracks.size)
        withController { c ->
            c.setMediaItems(items, start, 0L)
            c.prepare()
            c.play()
        }
    }

    /** Play when it is paused, pause when it plays. A queue that ran out starts over at the song it is on. */
    fun toggle() = withController { c ->
        when {
            c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playbackState != Player.STATE_IDLE -> c.pause()
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(c.currentMediaItemIndex, 0L)
                c.play()
            }
        }
    }

    fun pause() { controller?.pause() }

    /** Writes down where the player stands (asked for every few seconds while a song plays, and when one ends or pauses). */
    fun keepPlace() {
        val c = controller ?: return
        if (c.mediaItemCount > 0) kept?.savePlace(QueuePlace(c.currentMediaItemIndex, c.currentPosition.coerceAtLeast(0)))
    }

    fun next() = withController { it.seekToNextMediaItem() }

    /** Back to the song's start, or to the song before when it has only just begun. */
    fun previous() = withController { it.seekToPrevious() }

    fun seekTo(ms: Long) = withController { it.seekTo(ms.coerceAtLeast(0)) }

    /** Ends the music: the queue is emptied and the bar goes. */
    fun stop() {
        controller?.run {
            stop()
            clearMediaItems()
        }
        songs.clear()
        restored = null
        kept?.forget()
        _now.value = NowPlaying()
    }

    /** Where the song is, in ms. Asked for by what draws it, while it is on screen. */
    val positionMs: Long get() = restored?.let { resumeAt(it.place.positionMs, it.tracks[it.place.index].let { t -> t.measuredMs ?: t.durationMs }) } ?: controller?.currentPosition?.coerceAtLeast(0) ?: 0

    /** How long the song is: what the player found out, else what the library says. */
    val durationMs: Long
        get() = controller?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: _now.value.track?.let { it.measuredMs ?: it.durationMs } ?: 0

    /**
     * Hands the queue kept from earlier to the player, prepared and paused where it stood.
     * A player that has songs already (the system resumed it before the app's pages were
     * there) keeps them: they are that same queue.
     */
    private fun handOver(c: MediaController) {
        if (restored == null) return
        val items = if (c.mediaItemCount == 0) keptItems() else null
        restored = null
        if (items != null) {
            c.setMediaItems(items.first, items.second, items.third)
            c.prepare()
        }
    }

    private fun withController(run: (MediaController) -> Unit) {
        controller?.let { handOver(it); return run(it) }
        waiting += run
        if (connecting != null) return
        val token = SessionToken(context, ComponentName(context, MusicService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        connecting = future
        future.addListener({
            connecting = null
            val c = runCatching { future.get() }.onFailure { Timber.e(it, "music: the player could not be reached") }.getOrNull()
            if (c == null) {
                waiting.clear()
                _now.value = NowPlaying()
                return@addListener
            }
            controller = c
            c.addListener(listener)
            handOver(c)
            waiting.toList().also { waiting.clear() }.forEach { it(c) }
            tell(c)
        }, ContextCompat.getMainExecutor(context))
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            tell(player)
            // Where the player stands is written down when a song ends or starts and when it pauses.
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)) keepPlace()
        }

        override fun onPlayerError(error: PlaybackException) {
            Timber.w(error, "music: the player gave up on a song (%s)", error.errorCodeName)
        }
    }

    private fun tell(p: Player) {
        // Until the player has taken the queue kept from earlier, that queue is what the pages see.
        if (restored != null) return
        _now.value = nowPlaying(songs[p.currentMediaItem?.mediaId], p.isPlaying, p.playWhenReady, p.playbackState, p.currentMediaItemIndex, p.mediaItemCount)
    }

    private companion object {
        /** The cover the system's controls are handed: one of the server's own widths. */
        const val COVER_PX = 640
    }
}
