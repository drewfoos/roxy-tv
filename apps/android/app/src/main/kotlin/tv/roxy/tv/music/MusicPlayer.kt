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
import tv.roxy.tv.api.RadioOf
import kotlinx.coroutines.launch

/** What the music is doing, for the pages: the song, whether it sounds, where it stands in its queue. */
data class NowPlaying(
    val track: MusicTrack? = null,
    /** Sound is coming out. */
    val playing: Boolean = false,
    /** It is meant to play and is not yet: the song is being fetched. */
    val loading: Boolean = false,
    val index: Int = -1,
    val count: Int = 0,
    val shuffled: Boolean = false,
    val repeat: Repeat = Repeat.Off,
    /** What the queue was started from, when it is one thing (see [PlayedFrom]). */
    val from: PlayedFrom? = null,
) {
    /** There is a song in the player, playing or not: the bar shows. */
    val active: Boolean get() = track != null
}

/**
 * What the player says of itself, as the pages take it. [track]: the song its current item
 * is (null: none, or one the app does not know). It is "loading" while it is meant to play
 * and is still fetching: a paused player that buffers is paused, not loading. So is a player
 * that gave up on the song and is about to try it again, or to go on ([Recovery]): shown as
 * paused then, its button said Play over music that went on by itself a moment later.
 */
fun nowPlaying(track: MusicTrack?, isPlaying: Boolean, playWhenReady: Boolean, state: Int, index: Int, count: Int, shuffled: Boolean = false, repeat: Repeat = Repeat.Off, from: PlayedFrom? = null): NowPlaying =
    NowPlaying(track = track, playing = isPlaying, loading = playWhenReady && track != null && (state == Player.STATE_BUFFERING || state == Player.STATE_IDLE), index = index, count = count, shuffled = shuffled, repeat = repeat, from = from)

/**
 * What a queue counts as started from once the player is in [state]. A queue that has
 * played to its end is no longer "the album that plays": still marked so, its page's Play
 * was a "go on", and played the last song once more where the album should start.
 */
fun fromAfter(from: PlayedFrom?, state: Int): PlayedFrom? = if (state == Player.STATE_ENDED) null else from

/** Where a song's sound is asked for: the file as it is. */
fun streamUrl(baseUrl: String, songId: String): String = baseUrl + "/v1/music/tracks/" + Uri.encode(songId) + "/stream"

/**
 * Where the picture of the song that plays is asked for by what shows it outside the app
 * (a car's screen, a watch): the app's own cover address (CoverProvider), which what is
 * connected to the player's session may read. The server's address wants the sign-in: a
 * car asked there got nothing, and showed the song with no picture. Null for a song with
 * no picture, or a name that is no cover's.
 */
fun coverAddress(packageName: String, art: String?): String? = art?.takeIf(CoverProvider::artName)?.let { CoverProvider.uri(packageName, it).toString() }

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
                // The library's word on the song's length, for as long as the player has none of its own.
                .setDurationMs((t.measuredMs ?: t.durationMs).takeIf { it > 0 })
                // What the player's service levels the song by (Levelling.kt).
                .setExtras(levelExtras(t))
                .setIsPlayable(true)
                .build(),
        )
        .build()

/** The player's own name for what follows the queue's end. */
fun Repeat.asPlayerMode(): Int = when (this) {
    Repeat.Off -> Player.REPEAT_MODE_OFF
    Repeat.All -> Player.REPEAT_MODE_ALL
    Repeat.One -> Player.REPEAT_MODE_ONE
}

/**
 * Previous pressed further into a song than this starts the song over; sooner, it goes to
 * the song before (MusicService.previousStartsOver).
 */
const val RESTART_AFTER_MS = 3_000L

/**
 * The app's handle on the music: what the pages ask of the player and what they are told
 * of it. It talks to [MusicService] through its media session, as the system's own
 * controls do, so a song started here and paused from a headset are one and the same
 * state. The service is started by the first thing that needs it and not before.
 *
 * The queue is kept here ([queue], with the web's rules: PlayQueue) and the player is
 * handed the same order: what is on screen is what plays.
 *
 * Everything here is called on the main thread.
 */
class MusicPlayer(
    private val context: Context, private val baseUrl: () -> String, private val music: () -> MusicApi,
    /** Where the queue is kept between starts of the app, and whose it is now. */
    private val kept: QueueFiles? = null, private val profile: () -> String? = { null },
    /** The songs of these ids as the server has them now (those it does not answer with are gone). */
    private val songsByIds: suspend (List<String>) -> List<MusicTrack> = { music().tracksByIds(it) },
    /** The player's session to connect to: the service's (a test hands one of its own). */
    private val session: () -> SessionToken = { SessionToken(context, ComponentName(context, MusicService::class.java)) },
    /**
     * Where the kept queue is written: off the main thread, one writing after another in
     * the order asked. A whole queue is written at every change of it (hundreds of
     * kilobytes for a library played whole) and waited for on the storage: on the main
     * thread that was a stall at every song moved, added or taken out. A test hands one that
     * writes at once.
     */
    private val disk: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "music-queue-disk").apply { isDaemon = true } },
    /** Whether songs like the last one go on when the queue runs out (the owner's setting; off where nobody says). */
    private val autoplay: () -> Boolean = { false },
    /** Songs that go with the song of this id (the server's radio of a song). */
    private val radio: suspend (songId: String) -> List<MusicTrack> = { id -> music().radio(RadioOf("track", id), AUTOPLAY_ASKED) },
    /** Where what waits for the server runs (the app's own; on the main thread). */
    private val scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.MainScope(),
) {
    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now

    private val _queue = MutableStateFlow(PlayQueue())
    val queue: StateFlow<PlayQueue> = _queue

    /** What the player has to tell the listener just now (a song that was passed over, a server that is away); null: nothing. */
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note

    /** The player's service says [text] to the listener (null: nothing more to say). */
    fun tell(text: String?) {
        _note.value = text
    }
    private var repeat = Repeat.Off
    private var from: PlayedFrom? = null

    /**
     * Where a queue kept from earlier stood, while the player has not been handed it yet
     * (it is, the first time the player is needed); null when nothing waits.
     */
    private var restoredAt: Long? = null

    /** The profile whose queue is in the player (or waits to be). */
    private var owner: String? = null

    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()

    /** Writes to the kept queue, after the ones asked before it. */
    private fun toDisk(write: QueueFiles.() -> Unit) {
        val files = kept ?: return
        disk.execute { files.write() }
    }

    /** Reads the kept queue once every writing asked before is done (rare: a start, a profile's change, a swipe). */
    private fun <T> fromDisk(read: QueueFiles.() -> T?): T? {
        val files = kept ?: return null
        val done = java.util.concurrent.CountDownLatch(1)
        disk.execute { done.countDown() }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        return files.read()
    }

    private fun items(entries: List<QueueEntry>): List<MediaItem> = entries.map { songItem(it.track, baseUrl(), coverAddress(context.packageName, it.track.art) ?: music().artUrl(it.track.art, COVER_PX)) }

    // ---- the queue kept between starts

    /**
     * Puts back the queue that was kept for the profile in use, paused, where it stood: the
     * bar is there when the app opens. The player's service is not started for it; it
     * starts when the queue is first played.
     */
    fun restore() {
        if (_now.value.active) return
        val whose = profile()
        show(fromDisk { read(whose) } ?: return)
    }

    /** A queue from earlier is the queue again, paused where it stood, without the player's service being started for it. */
    private fun show(saved: SavedQueue) {
        _queue.value = saved.queue
        repeat = saved.repeat
        from = saved.from
        restoredAt = saved.positionMs
        owner = saved.profileId
        _now.value = NowPlaying(track = saved.queue.current?.track, playing = false, loading = false, index = saved.queue.index, count = saved.queue.entries.size, shuffled = saved.queue.shuffled, repeat = repeat, from = from)
    }

    /**
     * Asks the server about the songs of a queue put back from earlier, while the player
     * has not been handed it yet: a song that is gone from the library meanwhile is left
     * out, and the others are what the server says of them today. The queue is on screen
     * before this (the phone may be away from its server when the app opens); whatever was
     * started meanwhile wins. A failed asking throws: it is asked again when the server is
     * back.
     */
    suspend fun lookAgain() {
        val was = _queue.value
        if (restoredAt == null || was.entries.isEmpty()) return
        val found = songsByIds((was.entries + was.unshuffled.orEmpty()).map { it.track.id }.distinct()).associateBy { it.id }
        if (restoredAt == null || _queue.value !== was) return
        val now = was.refreshed(found)
        if (now.queue.entries.isEmpty()) {
            // Every song of it is gone: there is no queue to put back.
            restoredAt = null
            _queue.value = PlayQueue()
            val whose = owner
            toDisk { forget(whose) }
            _now.value = NowPlaying()
            return
        }
        if (now.moved) restoredAt = 0
        _queue.value = now.queue
        keep()
        say()
    }

    /**
     * The profile in use is now [profileId]. Music is a profile's (its listens, its queue):
     * what another profile was playing ends, its queue and place kept for when it is back,
     * and the new profile gets its own back.
     */
    fun profileIs(profileId: String?) {
        // The Undo of a bar swiped away is that profile's own.
        if (putAway?.first != profileId) putAway = null
        if (_now.value.active && owner != profileId) {
            keepPlace()
            empty()
            repeat = Repeat.Off
        }
        if (profileId != null) restore()
    }

    /** Nobody is signed in any more: the music ends, and every profile's kept queue goes with the sign-in. */
    fun signedOut() {
        putAway = null
        empty()
        repeat = Repeat.Off
        toDisk { forgetAll() }
    }

    private fun empty() {
        controller?.run {
            // (Paused as well: an emptied player still "meant to play" would be so for the next queue it is handed.)
            pause()
            stop()
            clearMediaItems()
        }
        // What waited for the player to be reached belongs to the music that just ended (a start before the
        // first joining, then the bar swiped away): made after this, it played with no bar.
        waiting.clear()
        restoredAt = null
        owner = null
        from = null
        _queue.value = PlayQueue(lastKey = _queue.value.lastKey)
        _now.value = NowPlaying()
    }

    /**
     * Whether there is a queue [keptItems] would hand out: the one waiting on screen, or the one
     * kept on disk for the profile in use. Asked by a headset's Play that comes when the player's
     * session has ended (MusicButtonReceiver), before the player's service is started for it.
     */
    fun resumable(): Boolean {
        if (restoredAt != null && _queue.value.entries.isNotEmpty()) return true
        val whose = profile()
        return fromDisk { read(whose) } != null
    }

    /** The kept queue as the player takes it, for a start that does not come from the app's pages (the system's "resume" after a restart, a headset's button). */
    fun keptItems(): Triple<List<MediaItem>, Int, Long>? {
        val (q, at) = keptQueue() ?: return null
        val song = q.current?.track ?: return null
        // Handed out, the queue that waited is the player's: the app follows the player from here
        // (as after its own hand-over). Left waiting, it heard nothing of a player resumed from
        // outside it (a headset's button, the lock screen) and its Play paused the music.
        restoredAt = null
        return Triple(items(q.entries), q.index, resumeAt(at, song.measuredMs ?: song.durationMs))
    }

    /**
     * What the system asks to draw its "resume" card with (after a boot, Android's own media
     * controls ask which song would play, with no wish to play it: Media3's isForPlayback
     * false): the song the kept queue stands on, where it stands, and nothing changed. It once
     * went through [keptItems], whose hand-out made the app take the queue for the player's:
     * the player had nothing, the bar read 0:00, and Play started the song from its start
     * instead of where it was left.
     */
    fun resumeCard(): Pair<MediaItem, Long>? {
        val (q, at) = keptQueue() ?: return null
        val entry = q.current ?: return null
        return items(listOf(entry)).first() to resumeAt(at, entry.track.measuredMs ?: entry.track.durationMs)
    }

    /** The queue that waits for the player (on screen, or kept on disk for the profile in use) and where it stands; null: none. */
    private fun keptQueue(): Pair<PlayQueue, Long>? {
        val waits = restoredAt
        val whose = profile()
        return if (waits != null) _queue.value to waits else fromDisk { read(whose) }?.let { it.queue to it.positionMs }
    }

    /** The player's service has started: the app follows it from now on, whoever started it. */
    fun attach() = withController { }

    /** Writes down where the player stands (asked for every few seconds while a song plays, and when one ends or pauses). */
    fun keepPlace() {
        val c = controller ?: return
        if (restoredAt != null || c.mediaItemCount == 0) return
        val whose = owner
        val place = QueuePlace(c.currentMediaItemIndex, c.currentPosition.coerceAtLeast(0))
        toDisk { savePlace(whose, place) }
    }

    private fun keep() {
        val whose = owner; val q = _queue.value; val r = repeat; val at = positionMs; val f = from
        toDisk { save(whose, q, r, at, f) }
    }

    // ---- what the pages ask

    /**
     * Plays [tracks] from the one at [index]: they become the queue, in the order given.
     * With [shuffle] that song plays first and the rest follow in a random order. [from]:
     * what the songs are, when they are one thing (an album, an artist, a playlist).
     */
    fun play(tracks: List<MusicTrack>, index: Int, shuffle: Boolean = false, from: PlayedFrom? = null) {
        if (tracks.isEmpty()) return
        val q = queued(tracks, index, shuffle, from)
        withController { c ->
            c.setMediaItems(items(q.entries), q.index, 0L)
            c.repeatMode = repeat.asPlayerMode()
            c.prepare()
            c.play()
        }
    }

    /**
     * How many times songs were started. Songs that had to be asked for first look at it when
     * they come: another count than when they were asked for, and something else was started
     * since, which is what is wanted now.
     */
    var starts = 0
        private set

    /** [tracks] become the queue, here and on disk, and the pages are told at once: the bar is there before the player has answered. */
    private fun queued(tracks: List<MusicTrack>, index: Int, shuffle: Boolean, from: PlayedFrom?): PlayQueue {
        starts++
        val q = PlayQueue.start(tracks, index, shuffle, after = _queue.value.lastKey)
        restoredAt = null
        owner = profile()
        this.from = from
        _queue.value = q
        _now.value = NowPlaying(track = q.current?.track, playing = false, loading = true, index = q.index, count = q.entries.size, shuffled = q.shuffled, repeat = repeat, from = from)
        val whose = owner; val r = repeat
        toDisk { save(whose, q, r, 0, from) }
        return q
    }

    /**
     * Songs that something other than the app's pages asked the player's session to play (a
     * car's screen, a spoken request): they become the queue as a press on a row makes them
     * one, and are handed back as the player takes them. The session puts them into the
     * player itself; the app's pages and the kept queue follow from here.
     */
    fun adopt(tracks: List<MusicTrack>, index: Int, from: PlayedFrom?): List<MediaItem> = if (tracks.isEmpty()) emptyList() else items(queued(tracks, index, shuffle = false, from).entries)

    /** Plays [tracks] in a random order, a song of them picked by chance first ("Shuffle" on a page). */
    fun playShuffled(tracks: List<MusicTrack>, from: PlayedFrom? = null) {
        if (tracks.isNotEmpty()) play(tracks, kotlin.random.Random.nextInt(tracks.size), shuffle = true, from = from)
    }

    /** Play when it is paused, pause when it plays. A queue that ran out starts over at the song it is on. */
    fun toggle() = withController { c ->
        when {
            // Held back by a call or another app's short sound, it is still "meant to play", and the button says Play. (Pressed,
            // it was a Pause that nobody saw: nothing played, and the music did not come back after the call either.)
            c.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE && c.playbackState == Player.STATE_READY -> c.play()
            // (Idle too: given up on and about to be tried again, or the server being asked. It is shown as loading: a press is Pause.)
            c.playWhenReady && c.playbackState != Player.STATE_ENDED -> c.pause()
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(c.currentMediaItemIndex, 0L)
                c.play()
            }
        }
    }

    fun pause() { controller?.pause() }

    private val _gaveWay = MutableStateFlow(0)

    /**
     * How many times a video took the sound ([giveWay]). Music that starts only after a wait
     * (the server back, songs that had to be asked for) looks at it: another count than when
     * the wait began, and a video was opened since, which is what is wanted now.
     */
    val gaveWay: StateFlow<Int> = _gaveWay

    /**
     * A video is opened, or brought back to the front: the music stops for it, and what was
     * still to start music does not. A pause alone was not enough of that: a song pressed
     * while the player's service was starting began over the video, and the music that had
     * lost the server went on when it was back, up to nine minutes later. On the phone a song
     * that starts closes the video, so either ended what was being watched.
     */
    fun giveWay() {
        _gaveWay.value++
        when {
            controller != null -> pause()
            connecting != null -> waiting += { it.pause() } // after the song pressed before it: in the player, waiting for Play
        }
    }

    /**
     * The next song (a press always moves on, also on repeat-one), around the end when the
     * queue repeats. A paused player stays paused on it.
     */
    fun next() {
        val to = _queue.value.nextIndex(repeat, auto = false) ?: return
        withController { c ->
            if (to !in 0 until c.mediaItemCount) return@withController
            c.seekTo(to, 0L)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
        }
    }

    /**
     * The song before; or, further into a song than [RESTART_AFTER_MS] (or with no song
     * before it), this one from its start. The player's own rule (the session's player
     * does it, so the notification's button and a headset's do the same).
     */
    fun previous() = withController { it.seekToPrevious() }

    /** Plays the queue's song at [index] from its start. */
    fun jump(index: Int) = withController { c ->
        if (index !in 0 until c.mediaItemCount) return@withController
        c.seekTo(index, 0L)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    /**
     * The song goes on from [ms] (paused, it stands there). Media3 takes a song it has not
     * opened yet (the kept queue before the first Play, a song still on its way) for one that
     * cannot be moved in, and drops such a call without a word: the line went back by itself a
     * moment later. The song of the queue can be gone to at any place all the same.
     */
    fun seekTo(ms: Long) = withController { c ->
        val to = ms.coerceAtLeast(0)
        if (c.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) c.seekTo(to)
        else if (c.mediaItemCount > 0) c.seekTo(c.currentMediaItemIndex, to)
    }

    /** Shuffle on: what is still to come is shuffled. Off: the order from before, at the same song. */
    fun shuffle(on: Boolean) {
        val q = _queue.value.shuffle(on)
        if (q === _queue.value) return
        _queue.value = q
        keep()
        edit { c -> orderAround(c, q) }
        say()
    }

    /** What follows the queue's end goes to its next mode: off, all, one. */
    fun cycleRepeat() {
        repeat = repeat.next()
        keep()
        withController { it.repeatMode = repeat.asPlayerMode() }
        say()
    }

    /** [tracks] play right after the song that plays, or are the queue when there is none. */
    fun playNext(tracks: List<MusicTrack>) = add(tracks, next = true)

    /** [tracks] play after everything else. */
    fun playLast(tracks: List<MusicTrack>) = add(tracks, next = false)

    /** A song the queue holds is moved, not added twice ([PlayQueue.added]): the player is told the same. */
    private fun add(tracks: List<MusicTrack>, next: Boolean) {
        if (tracks.isEmpty()) return
        val was = _queue.value
        if (was.index < 0) return play(tracks.distinctBy { it.id }, 0)
        val a = was.added(tracks, next)
        if (a.queue === was) return
        _queue.value = a.queue
        keep()
        edit { c ->
            // The moved ones out of their places, the last first so the others keep theirs (the one that plays is never
            // among them), then the songs handed in put in together where the queue has them.
            for (i in a.moved.asReversed()) if (i < c.mediaItemCount) c.removeMediaItem(i)
            c.addMediaItems(a.at, items(a.queue.entries.subList(a.at, a.at + a.size)))
        }
        say()
    }

    /** The queue's entry at [at] is taken out; the last one leaves nothing, and the bar goes. */
    fun removeAt(at: Int) {
        val r = _queue.value.removeAt(at)
        if (r.queue === _queue.value) return
        if (r.queue.entries.isEmpty()) return stop()
        _queue.value = r.queue
        keep()
        edit { c ->
            if (at >= c.mediaItemCount) return@edit
            c.removeMediaItem(at)
            // The one that played was taken out: the player picks its next by its own repeat (repeat-one: itself,
            // so none) and fell back to the first song. The queue's rule is the song that followed it.
            if (r.changed && r.queue.index != c.currentMediaItemIndex) c.seekTo(r.queue.index, 0L)
        }
        say()
    }

    /** The queue's entry at [from] goes to [to]. */
    fun move(from: Int, to: Int) {
        val q = _queue.value.move(from, to)
        if (q === _queue.value) return
        _queue.value = q
        keep()
        edit { c -> if (from < c.mediaItemCount && to < c.mediaItemCount) c.moveMediaItem(from, to) }
        say()
    }

    /** Ends the music: the queue is emptied and the bar goes. */
    fun stop() {
        val whose = owner
        toDisk { forget(whose) }
        empty()
    }

    /** The queue as it stood when the bar was last swiped away, and whose it was: kept only while the app runs. */
    private var putAway: Pair<String?, SavedQueue>? = null

    /**
     * The bar was swiped away: the music ends and the bar goes, as [stop] does. But a swipe
     * is easily made by mistake, and a queue somebody built is not to be lost to one: the
     * queue as it stood (its order, its song, its place in it) is remembered for as long
     * as the app runs, and [bringBack] undoes the swipe. False: there was nothing to put away.
     */
    fun putAway(): Boolean {
        if (!_now.value.active) return false
        keepPlace()
        val whose = owner
        putAway = whose to (fromDisk { read(whose) } ?: SavedQueue(whose.orEmpty(), _queue.value, repeat, positionMs, from))
        stop()
        return true
    }

    /** Undoes [putAway]: the queue is back, paused where it stood. False: there is nothing to bring back, or something else is in the player by now. */
    fun bringBack(): Boolean {
        val (whose, saved) = putAway ?: return false
        putAway = null
        if (_now.value.active) return false
        show(saved)
        owner = whose
        keep()
        toDisk { savePlace(whose, QueuePlace(saved.queue.index, saved.positionMs)) }
        say()
        return true
    }

    /** Where the song is, in ms. Asked for by what draws it, while it is on screen. */
    val positionMs: Long
        get() = restoredAt?.let { at -> resumeAt(at, _queue.value.current?.track?.let { it.measuredMs ?: it.durationMs } ?: 0) } ?: controller?.currentPosition?.coerceAtLeast(0) ?: 0

    /** How long the song is: what the player found out, else what the library says. */
    val durationMs: Long
        get() = controller?.duration?.takeIf { restoredAt == null && it != C.TIME_UNSET && it > 0 } ?: _now.value.track?.let { it.measuredMs ?: it.durationMs } ?: 0

    // ---- the player behind it

    /**
     * Brings the player's items into [q]'s order without touching the one that plays:
     * everything around it is taken out and put back in the new order.
     */
    private fun orderAround(c: MediaController, q: PlayQueue) {
        val at = c.currentMediaItemIndex
        if (at + 1 < c.mediaItemCount) c.removeMediaItems(at + 1, c.mediaItemCount)
        if (at > 0) c.removeMediaItems(0, at)
        c.addMediaItems(0, items(q.entries.take(q.index)))
        c.addMediaItems(items(q.entries.drop(q.index + 1)))
    }

    /**
     * Hands the queue kept from earlier to the player, paused where it stood. A player that
     * has songs already (the system resumed it before the app's pages were there) keeps
     * them: they are that same queue.
     *
     * Not prepared: the first Play does that (the app's own [toggle], and the session's
     * Play for the system's controls and a headset, which prepare an idle player). The
     * player's service starts for many things that are not a listener pressing Play (the
     * system's "resume" card after a boot, a car or a watch looking at the library), and
     * prepared at each it fetched the song from the server with nobody listening, and held
     * the connection open for as long as it stood paused.
     */
    private fun handOver(c: MediaController) {
        if (restoredAt == null) return
        // A player with the songs of this very queue keeps them (and where it is in them); any other is handed the queue.
        val same = c.mediaItemCount == _queue.value.entries.size && (0 until c.mediaItemCount).all { c.getMediaItemAt(it).mediaId == _queue.value.entries[it].track.id }
        val items = if (!same) keptItems() else null
        restoredAt = null
        c.repeatMode = repeat.asPlayerMode()
        if (items != null) c.setMediaItems(items.first, items.second, items.third)
    }

    /**
     * A change of the queue's songs or order ([run]) made on the player too, unless the
     * player has not been handed the queue put back from earlier yet: it is handed the queue
     * as it stands by then, this change in it ([handOver]), and the change must not be made
     * on it a second time. It was: after the app was updated, the first song moved in the
     * queue was moved twice in the player, and from then on the page named one song while
     * another played (found on the phone, 2026-12-15).
     */
    private fun edit(run: (MediaController) -> Unit) {
        if (restoredAt != null) return
        withController(run)
    }

    private fun withController(run: (MediaController) -> Unit) {
        controller?.let { handOver(it); return run(it) }
        waiting += run
        if (connecting != null) return
        val future = MediaController.Builder(context, session())
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) = sessionEnded(controller)
            })
            .buildAsync()
        connecting = future
        future.addListener({
            connecting = null
            val c = runCatching { future.get() }.onFailure { Timber.e(it, "music: the player could not be reached") }.getOrNull()
            if (c == null) {
                waiting.clear()
                // The queue is in no player: emptied as the bar is, so the next "Add to queue" starts one (added to
                // songs the player never had, the two parted for good).
                if (restoredAt == null) { _queue.value = PlayQueue(lastKey = _queue.value.lastKey); _now.value = NowPlaying() }
                return@addListener
            }
            controller = c
            c.addListener(listener)
            handOver(c)
            waiting.toList().also { waiting.clear() }.forEach { it(c) }
            tell(c)
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * The player's session ended (MusicService.onDestroy released it): the handle on it is
     * dropped, so the next press starts the service again, and the queue is the queue kept
     * on disk, paused where it stood, handed to the next session as after a restart.
     */
    private fun sessionEnded(c: MediaController) {
        if (controller !== c) return
        controller = null
        main.removeCallbacks(mendLater)
        main.removeCallbacks(autoplayAgain)
        val whose = owner
        val saved = fromDisk { read(whose) }
        if (saved != null) show(saved) else {
            restoredAt = null
            _queue.value = PlayQueue(lastKey = _queue.value.lastKey)
            _now.value = NowPlaying()
        }
    }

    /** The last entry songs were asked for after (autoplay asks once for each). */
    private var autoplayedAfter: Long? = null
    private var autoplayAgainAt = 0L // after a server that did not answer (elapsedRealtime)
    private val autoplayAgain = Runnable { autoplayAtTheEnd() }

    /** Since when the queue stands played to its end (elapsedRealtime; 0: it does not). */
    private var endedAt = 0L

    /**
     * Whether autoplay is to put songs at the end of [q] now: its last song plays (or is
     * meant to), nothing follows it. A queue that ended a while ago is over: with the server
     * away (songs kept on the phone, on a flight) it was asked every half a minute without
     * end, and when it answered, hours later, the music began again out of nowhere (music
     * audit 2026-12-27, MA-8).
     */
    private fun autoplayWanted(q: PlayQueue, p: Player?): Boolean =
        q.index >= 0 && q.index == q.entries.lastIndex && repeat == Repeat.Off && restoredAt == null && p?.playWhenReady == true && autoplay() &&
            (endedAt == 0L || android.os.SystemClock.elapsedRealtime() - endedAt < AUTOPLAY_GOES_ON_MS)

    /**
     * YouTube Music's autoplay (the owner: "yt music keeps music going by playing similar
     * music at the end of your queue"): when the queue's last song plays and nothing
     * follows it (repeat off), songs like it are asked for (the server's radio of that song)
     * and those not in the queue already are put at its end, as "Add to queue" would; they
     * are seen there and can be taken out. Once for each last song, not while it is paused,
     * and only if, when they come, all of that still holds and the queue is still the one
     * they were asked for (autoplay turned off, repeat turned on, the queue changed in any
     * way: nothing is put). A song that ended before they came goes on with the first of
     * them. A queue autoplay would take past [AUTOPLAY_QUEUE_MAX] songs loses its oldest
     * played songs to make room: hours of autoplay grew it without end.
     */
    private fun autoplayAtTheEnd(p: Player? = controller) {
        val q = _queue.value
        val last = q.entries.lastOrNull() ?: return
        if (!autoplayWanted(q, p)) return
        val asked = autoplayedAfter == last.key
        if (asked && (autoplayAgainAt == 0L || android.os.SystemClock.elapsedRealtime() < autoplayAgainAt)) return
        autoplayedAfter = last.key
        autoplayAgainAt = 0L
        main.removeCallbacks(autoplayAgain)
        val keys = q.entries.map { it.key }
        scope.launch {
            val found = try {
                radio(last.track.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("music: autoplay could not ask for songs like the last (%s)", e.message)
                // Asked again once a while has gone by: then by itself, or at a word from the
                // player after it (every event of the player is a word, and a server away
                // was asked at each).
                if (autoplayedAfter == last.key) {
                    autoplayAgainAt = android.os.SystemClock.elapsedRealtime() + AUTOPLAY_AGAIN_MS
                    main.postDelayed(autoplayAgain, AUTOPLAY_AGAIN_MS)
                }
                return@launch
            }
            val now = _queue.value
            if (!autoplayWanted(now, controller) || now.entries.map { it.key } != keys) return@launch
            val have = now.entries.map { it.track.id }.toSet()
            val more = found.filter { it.id !in have }.distinctBy { it.id }.take(AUTOPLAY_ADDS)
            if (more.isEmpty()) return@launch
            Timber.i("music: autoplay put %d songs like the last at the queue's end", more.size)
            dropPlayed(now.entries.size + more.size - AUTOPLAY_QUEUE_MAX)
            val firstAdded = _queue.value.entries.size
            playLast(more)
            withController { c -> if (c.playbackState == Player.STATE_ENDED && c.playWhenReady && firstAdded < c.mediaItemCount) { c.seekTo(firstAdded, 0L); c.prepare() } }
        }
    }

    /** The queue's first [n] songs, played ones only, taken out (room for autoplay's). */
    private fun dropPlayed(n: Int) {
        val was = _queue.value
        val q = was.dropPlayed(n)
        if (q === was) return
        val gone = was.entries.size - q.entries.size
        _queue.value = q
        keep()
        edit { c -> if (gone <= c.mediaItemCount) c.removeMediaItems(0, gone) }
        say()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val mendLater = Runnable { controller?.let { c -> if (restoredAt == null && parted(c)) mend(c) } }

    /** The player's songs are not the queue's, one for one. */
    private fun parted(p: Player): Boolean {
        val entries = _queue.value.entries
        if (p.mediaItemCount != entries.size) return true
        return (0 until p.mediaItemCount).any { p.getMediaItemAt(it).mediaId != entries[it].track.id }
    }

    /**
     * Lays the player out in the queue's order again, around the song it plays (found in the
     * queue: the one of its id nearest the player's place), which goes on untouched; a song
     * the queue does not have at all, and the player is handed the queue. Found 2026-12-16:
     * a queue parted from its player stayed parted until the music was closed, every song on
     * the page another than the one heard.
     */
    private fun mend(c: MediaController) {
        val q = _queue.value
        if (q.entries.isEmpty()) return
        val playing = c.currentMediaItem?.mediaId
        val at = q.entries.indices.filter { q.entries[it].track.id == playing }.minByOrNull { kotlin.math.abs(it - c.currentMediaItemIndex) }
        Timber.w("music: the player's songs were not the queue's (%d against %d): put back in the queue's order", c.mediaItemCount, q.entries.size)
        if (at != null) {
            val now = q.at(at)
            _queue.value = now
            orderAround(c, now)
        } else c.setMediaItems(items(q.entries), q.index.coerceAtLeast(0), 0L)
        say()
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

    /** The pages are told what the player says of itself. */
    private fun tell(p: Player) {
        if (p.playbackState != Player.STATE_ENDED) endedAt = 0L else if (endedAt == 0L) endedAt = android.os.SystemClock.elapsedRealtime()
        // Until the player has taken the queue kept from earlier, that queue is what the pages see.
        if (restoredAt != null) return
        // The player moved on by itself: the queue follows. (While the queue is being put
        // in another order the two do not have the same songs for a moment: not then.)
        if (p.mediaItemCount == _queue.value.entries.size) _queue.value = _queue.value.at(p.currentMediaItemIndex)
        // The page names the queue's song at the player's place, so the two must hold the same songs in the same
        // order. Parted (whatever did it), they are put back together if they still are a moment later: a change
        // under way (the songs a car chose, on their way to the player) is not taken for it.
        main.removeCallbacks(mendLater)
        if (parted(p)) main.postDelayed(mendLater, MEND_AFTER_MS)
        autoplayAtTheEnd(p)
        if (fromAfter(from, p.playbackState) != from) {
            from = null
            keep()
        }
        say(p)
    }

    private fun say(p: Player? = controller) {
        val q = _queue.value
        // (A queue put back and not handed to the player yet is paused, whatever the player says of the one before it.)
        _now.value = if (p == null || restoredAt != null) _now.value.copy(track = q.current?.track, index = q.index, count = q.entries.size, shuffled = q.shuffled, repeat = repeat, from = from)
        else nowPlaying(q.current?.track, p.isPlaying, p.playWhenReady, p.playbackState, q.index, q.entries.size, q.shuffled, repeat, from)
    }

    private companion object {
        /** How long the player and the queue may hold other songs (a change on its way) before they are put back together. */
        const val MEND_AFTER_MS = 2_000L

        /** How long after the queue's end autoplay's songs may still come, for the music to go on with them by itself. */
        const val AUTOPLAY_GOES_ON_MS = 60_000L

        /** How many songs autoplay asks for, and puts at most (some are in the queue already). */
        const val AUTOPLAY_ASKED = 40
        const val AUTOPLAY_ADDS = 20
        const val AUTOPLAY_AGAIN_MS = 30_000L
        const val AUTOPLAY_QUEUE_MAX = 300

        /** The cover the system's controls are handed: one of the server's own widths. */
        const val COVER_PX = 640
    }
}
