package tv.roxy.tv.ui

import android.content.Context
import kotlinx.coroutines.async
import tv.roxy.tv.api.RemoteCommand
import android.content.Intent
import android.app.Activity
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.player.PlayerActivity

/** Everything the player needs to start one item: the item, where its bytes are, and where to begin. */
data class PlayRequest(
    val item: Item,
    val url: String,
    val sourceId: String,
    val startSeconds: Int,
    /**
     * The requester chose [startSeconds] (Play from start, a "Play on" handover), so a
     * player that already has this item open jumps there. Otherwise the position is only
     * the saved one, and an open player keeps its own (fresher) place.
     */
    val explicitStart: Boolean = false,
    /** `url` is a downloaded file; segments and sniffed subtitle languages come from the download snapshot. */
    val local: Boolean,
    /** When Play was pressed (elapsedRealtime): the player's start is timed from it (StartTimeline). */
    val askedAt: Long = android.os.SystemClock.elapsedRealtime(),
    /**
     * The episodes between the one playing and this one that were passed over because they are
     * not on the phone (away from the server, the next downloaded one is taken): said, not
     * skipped without a word (offline audit OV-11). Empty otherwise.
     */
    val skipped: List<Item> = emptyList(),
) {
    val title: String get() = item.title.ifEmpty { item.displayLabel }
    val subtitleLine: String
        get() = when {
            item.isEpisode -> listOfNotNull(item.seriesTitle, item.episodeCode.takeIf { it.isNotEmpty() }).joinToString("  ")
            else -> item.year?.toString() ?: ""
        }
}

/**
 * Resolves an item into a [PlayRequest]. A finished download plays from disk (Netflix
 * behaviour: the local copy wins even on the home network), with the snapshot taken at
 * download time standing in for the server. Otherwise the item is fetched when it carries
 * no `mediaSources` (Home rows may omit them). Resumes from `userData.positionMs` unless
 * [fromStart] or the item already counts as watched.
 *
 * The position comes from the server whenever it answers: the [item] handed in may be a
 * cached copy (a row loaded an hour ago, another device watched since), so its userData is
 * only a fallback. A download asks briefly and plays from its snapshot when the server is
 * away; a position recorded offline and not yet sent is fresher than the server's.
 *
 * [askServer] false: a download as the phone knows it, at once (for the next episode, while
 * the server is asked behind it).
 */
suspend fun playRequest(context: Context, item: Item, fromStart: Boolean = false, startMs: Long? = null, askServer: Boolean = true): Result<PlayRequest> {
    val askedAt = android.os.SystemClock.elapsedRealtime()
    val app = RoxyApp.get(context)
    // The index says it is downloaded; the file is looked at here, off the main thread (it may
    // have gone behind the app's back: the server's copy plays then).
    val local = app.downloads.localFile(item.id)?.takeIf { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f.isFile } }
    val entry = if (local != null) app.downloads.entry(item.id) else null
    val explicit = fromStart || startMs != null
    // The server's current copy, when it is needed and reachable. A download never waits long
    // for it: offline playback must start at once.
    val fresh: Item? = when {
        // Known to be away: no wait at all (it is asked again in the background, so the next
        // play knows if it came back).
        entry != null && !app.server.online.value -> { app.server.checkSoon(); null }
        entry != null && !askServer -> null
        entry != null -> if (explicit || app.downloads.hasPendingProgress(item.id) || !app.prefs.session.value.isLoggedIn) null
            else {
                // The HTTP call blocks its thread and ignores cancellation, so it runs apart
                // and only the wait for it is cut short.
                val call = app.scope.async(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.api.item(item.id) }.getOrNull() }
                kotlinx.coroutines.withTimeoutOrNull(3_000) { call.await() }
            }
        item.mediaSources.isEmpty() -> runCatching { app.api.item(item.id) }.getOrElse { return Result.failure(it) }
        else -> runCatching { app.api.item(item.id) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
    }
    val full = when {
        // The snapshot's sources play from disk; the server's watch state (position,
        // subtitle choice) replaces the snapshot's when it answered.
        entry != null -> fresh?.userData?.let { entry.item.copy(userData = it) } ?: entry.item
        else -> fresh ?: item
    }
    val source = full.primarySource ?: return Result.failure(IllegalStateException("No media source for ${full.title}"))
    // The server's own answer of a moment ago: the player opens on it without asking again.
    if (fresh != null && local == null) app.fetchedSources.put(source.asMediaSource())
    // Where to start, from the newest information at hand, never the largest number: a
    // rewind or a restart is a smaller position that is still the latest. In order: the
    // server's watch state when it answered; for a download without it, the newest report
    // recorded offline and not yet sent, then the download's snapshot (updated by every
    // local playback); the passed item last, as it may be an old cached copy. Taking the
    // maximum of item and snapshot resumed at 45 min after a restart watched to 5 min.
    val pending = if (entry != null && fresh == null) app.downloads.latestPendingProgress(item.id) else null
    val snapshot = if (entry != null) entry.item.userData else null
    val watched: Boolean
    val position: Long
    when {
        fresh != null -> { watched = fresh.userData?.played == true; position = fresh.userData?.positionMs ?: 0L }
        pending != null -> { watched = pending.played; position = if (pending.played) 0L else pending.positionMs }
        snapshot != null -> { watched = snapshot.played; position = snapshot.positionMs }
        else -> { watched = item.userData?.played == true; position = item.userData?.positionMs ?: 0L }
    }
    // What this viewing knows of the item: its reports say so, and the server leaves an item
    // finished elsewhere meanwhile as it is (offline audit OA-1: a download's copy older than a
    // finish made at home offered that episode on the plane, and a minute of it undid the finish).
    app.downloads.playStarts(item.id, watched)
    val startAt = when {
        fromStart -> 0L
        startMs != null -> startMs
        else -> position
    }
    // A saved position in the last stretch (the credits; a Watch Next entry from before the
    // end was reported) starts over: resuming there ended the file, and the player closed
    // or moved on, at once.
    val lengthMs = source.durationMs ?: full.runtimeMs
    val resumeAt = if (!explicit && lengthMs != null && lengthMs > 0 && startAt >= lengthMs - END_STRETCH_MS) 0L else startAt
    val start = if (watched && resumeAt == 0L) 0 else (resumeAt / 1000).toInt()
    val url = local?.path ?: runCatching { app.api.streamUrl(source.id, app.api.mediaToken(source.id)) }.getOrElse { return Result.failure(it) }
    return Result.success(PlayRequest(item = full, url = url, sourceId = source.id, startSeconds = start, explicitStart = fromStart || startMs != null, local = local != null, askedAt = askedAt))
}

/**
 * Episodes in play order: the order the series is watched in, which the server knows (each
 * episode's [Item.watchOrder]: the season list read from the top, so after a season's last
 * episode come the OVAs that came out before the next season, not that season's first).
 * Where an episode has no place (an older server, a download kept from before the server
 * gave places): by season with the specials last, then by number, for all of them.
 */
fun inPlayOrder(episodes: List<Item>): List<Item> =
    if (episodes.isNotEmpty() && episodes.all { it.watchOrder != null }) episodes.sortedBy { it.watchOrder }
    else episodes.sortedWith(compareBy({ (it.seasonAired ?: 0).let { s -> if (s == 0) Int.MAX_VALUE else s } }, { it.indexAired ?: it.indexAbsolute ?: 0 }))

/** A resume point this close to the end starts the item from the beginning (see [playRequest]). */
const val END_STRETCH_MS = 15_000L

/**
 * A play request for the item a player already shows ([playingId]): what that player does
 * instead of being replaced. Null: [itemId] is something else (or no player is up), open it.
 * Otherwise it carries on, after jumping to [SamePlayer.seekToSec] when the request chose a
 * position (Play from start, a "Play on" handover); a plain repeat keeps its own, fresher,
 * place. The TV's PlayerActivity.onNewIntent does the same for its Intents.
 */
data class SamePlayer(val seekToSec: Int?)

fun samePlayer(playingId: String?, itemId: String, fromStart: Boolean, startMs: Long?): SamePlayer? {
    if (playingId == null || playingId != itemId) return null
    return SamePlayer(seekToSec = when {
        fromStart -> 0
        startMs != null -> (startMs / 1000).toInt()
        else -> null
    })
}

/** Counts the plays asked for, so that one whose answer comes after a newer one was asked for knows it. */
private val asked = java.util.concurrent.atomic.AtomicInteger()

/**
 * Starts [PlayerActivity] for an item (see [playRequest]). The title asked for last is the
 * one that plays: on a slow line the one before it, answered later, opened over it, or said
 * over it that it could not be played.
 */
suspend fun playItem(context: Context, item: Item, fromStart: Boolean = false, startMs: Long? = null): Result<Unit> {
    val app = RoxyApp.get(context)
    // A target device is set ("Play on"): the play happens there, this device stays a remote.
    app.remote.target.value?.let { t ->
        if (fromStart) runCatching { app.api.progress(item.id, 0) }
        val ok = app.remote.send(RemoteCommand(type = "play", itemId = item.id, positionMs = startMs ?: 0, fromStart = fromStart))
        return if (ok) Result.success(Unit) else Result.failure(IllegalStateException("${t.name} is not connected any more"))
    }
    // The phone has one player, the page's; the TV keeps the full-screen activity.
    // The explicit start goes along: a "Play on" handover is acknowledged only once the
    // player is at the position the sender asked for.
    app.openPlayerPage?.let { open -> open(item, fromStart, startMs); return Result.success(Unit) }
    val mine = asked.incrementAndGet()
    fun overtaken(): Result<Unit>? = if (asked.get() == mine) null else Result.failure<Unit>(IllegalStateException("another title was asked for since")).also { Timber.i("play %s: another title was asked for since", item.id) }
    val req = playRequest(context, item, fromStart, startMs).getOrElse { t ->
        overtaken()?.let { return it }
        // Server away: say so, rather than a Play button that does nothing.
        if (t !is kotlinx.coroutines.CancellationException) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            android.widget.Toast.makeText(context.applicationContext, tv.roxy.tv.data.friendlyError(t), android.widget.Toast.LENGTH_LONG).show()
        }
        return Result.failure(t)
    }
    overtaken()?.let { return it }
    Timber.i("play %s item=%s source=%s start=%ds local=%s", req.item.displayLabel, req.item.id, req.sourceId, req.startSeconds, req.local)
    val intent = PlayerActivity.intent(context, req, app.prefs.settings.value)
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // started from the command poll, not a screen
    startVideo(context, intent, holdMusic = app.musicPlayer::giveWay)
    return Result.success(Unit)
}

/**
 * Opens the full-screen player (the TV's). One thing plays at a time: the music is held
 * first, and is where it was when the video is over. (On the phone the player is a layer
 * of the page, and the page holds the music: PhoneRoot.)
 */
internal fun startVideo(context: Context, intent: Intent, holdMusic: () -> Unit) {
    holdMusic()
    context.startActivity(intent)
}

/**
 * The episode after [itemId] in its series (season order, specials last), as a
 * [PlayRequest]. It tells "nothing follows" (success, null: a movie, the last episode,
 * nothing playable after it) from "could not find out"
 * (failure): the server not answering while a streamed episode plays. The player closes on
 * the first and asks again on the second; a Wi-Fi blip at the start of an episode closed
 * the player at its end instead of playing the next one. Away from the server, playing a
 * download, the downloads are the answer.
 *
 * [have]: the request made already for what the app took to follow ([followingAtHand]): kept
 * when that is what follows, and it is a stream (a download's is made again, with the
 * place the server has for it).
 */
suspend fun nextEpisodeLookup(context: Context, itemId: String, have: () -> PlayRequest? = { null }): Result<PlayRequest?> {
    val app = RoxyApp.get(context)
    val download = app.downloads.entry(itemId)?.item
    val current = download ?: app.showOrders.with(itemId)?.first { it.id == itemId } ?: runCatching { app.api.item(itemId) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; return Result.failure(it) }
    if (!current.isEpisode) return Result.success(null)
    val seriesId = current.seriesId ?: return Result.success(null)
    // Order and playability only: playRequest fetches the one episode it plays, files and
    // all (with every episode's files a long show's list was megabytes for the TV to parse).
    // A download with the server known to be away does not ask it: on a network that drops
    // the packets (hotel Wi-Fi, mobile data without Tailscale) the answer "nobody there"
    // took the whole connect timeout, and Next stayed hidden until then. The player asks
    // again when the server is back.
    val onlineRead = if (download != null && !app.server.online.value) null
        else runCatching { app.api.allItems(type = "episode", parent = seriesId, recursive = true, sort = "index").items }
    onlineRead?.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it; if (download == null) return Result.failure(it) }
    val online = onlineRead?.getOrNull()
    // The show's downloads learn their places from the list, for the days without the server.
    online?.let { app.downloads.learnPlaces(it) }
    val ordered = inPlayOrder(online ?: app.downloads.episodesOf(seriesId))
    if (online != null) app.showOrders.learn(seriesId, ordered)
    val at = ordered.indexOfFirst { it.id == current.id }
    val after = when {
        at >= 0 -> ordered.drop(at + 1)
        online == null -> return Result.success(null)
        else -> {
            // The library has it under another id by now: its file was replaced (an import deletes
            // the old one first, and the item goes with it and is made anew). The old id still
            // names it there. "Nothing follows" closed the player at the episode's end.
            val now = runCatching { app.api.item(itemId) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                if ((it as? tv.roxy.tv.api.ApiException)?.code != 404) return Result.failure(it)
                null
            }
            val there = ordered.indexOfFirst { it.id == now?.id }
            if (there >= 0) ordered.drop(there + 1) else afterNumber(ordered, current)
        }
    }
    val next = after.firstOrNull { it.isPlayable && (online != null || app.downloads.localFile(it.id) != null) } ?: return Result.success(null)
    // Away, the list is the downloads': the show's own episodes in between are not in it. They
    // are its regular episodes that come after this one and before the next (the specials
    // between are left out: they were never offered next on the way).
    val skipped = if (online != null) emptyList() else skippedOver(current, next, app.downloads.episodesOf(seriesId))
    have()?.let { h -> if (h.item.id == next.id && !h.local && app.downloads.localFile(next.id) == null) return Result.success(h.copy(skipped = skipped)) }
    return playRequest(context, next).map { it.copy(skipped = skipped) }
}

/**
 * What comes after an episode the library does not have any more: what stands after its number
 * in [ordered]. Nothing for a special, whose number says nothing of where it is watched.
 */
internal fun afterNumber(ordered: List<Item>, gone: Item): List<Item> {
    val season = gone.seasonAired?.takeIf { it > 0 } ?: return emptyList()
    val number = gone.indexAired ?: return emptyList()
    val before = ordered.indexOfLast { it.seasonAired == season && (it.indexAired ?: Int.MAX_VALUE) <= number }
    if (before >= 0) return ordered.drop(before + 1)
    val first = ordered.indexOfFirst { it.seasonAired == season && (it.indexAired ?: 0) > number }
    return if (first >= 0) ordered.drop(first) else emptyList()
}

/**
 * What follows an episode as far as the app knows without asking (see [followingAtHand]).
 * [skipped]: the ones between that are not on the phone. [sure]: it can be opened before the
 * server has answered; otherwise there is an episode between that the server may have.
 */
data class Following(val item: Item, val skipped: List<Item>, val sure: Boolean)

/**
 * The episode after [itemId] from the show's order as last read from the server
 * ([tv.roxy.tv.data.ShowOrders]), or from the downloads; away from the server only one that
 * is on the phone. Null: nothing follows that the app knows of (the server may).
 */
fun followingAtHand(app: RoxyApp, itemId: String): Following? {
    val there = app.server.online.value
    val read = app.showOrders.with(itemId)
    val current = read?.firstOrNull { it.id == itemId } ?: app.downloads.entry(itemId)?.item ?: return null
    val seriesId = current.seriesId?.takeIf { current.isEpisode } ?: return null
    val onPhone = app.downloads.episodesOf(seriesId)
    val ordered = read ?: inPlayOrder(onPhone)
    val next = ordered.drop(ordered.indexOfFirst { it.id == itemId } + 1)
        .firstOrNull { it.isPlayable && ((there && read != null) || app.downloads.localFile(it.id) != null) } ?: return null
    if (there && read != null) return Following(next, emptyList(), sure = true)
    val skipped = skippedOver(current, next, onPhone)
    // (Known from the downloads alone, one of another season may have others before it.)
    val directly = skipped.isEmpty() && (next.seasonAired == current.seasonAired || (current.watchOrder != null && next.watchOrder == current.watchOrder + 1))
    return Following(next, skipped, sure = !there || directly)
}

/**
 * The regular episodes between [from] and [to] (same show) that are not among [onPhone]: by
 * season and number, as far as the two numbers tell (episodes of another season between them
 * are not known away). Past two, the gap is counted, not named one by one ([skippedWords]).
 */
internal fun skippedOver(from: Item, to: Item, onPhone: List<Item>): List<Item> {
    val fs = from.seasonAired ?: return emptyList()
    val fe = from.indexAired ?: return emptyList()
    val ts = to.seasonAired ?: return emptyList()
    val te = to.indexAired ?: return emptyList()
    if (fs != ts || fs == 0 || te <= fe + 1) return emptyList() // another season, a special, or nothing between
    val here = onPhone.filter { it.seasonAired == fs }.mapNotNull { it.indexAired }.toSet()
    return (fe + 1 until te).filter { it !in here }.map { n -> Item(id = "", type = "episode", seriesId = from.seriesId, seasonAired = fs, indexAired = n) }
}

/** "S1 E3 isn't on this phone", "S1 E3 and E4 aren't on this phone", "3 episodes before it aren't on this phone"; null for none. */
fun skippedWords(skipped: List<Item>): String? = when (skipped.size) {
    0 -> null
    1 -> "${tv.roxy.tv.data.downloads.shortEpisode(skipped[0])} isn't on this phone"
    2 -> "${tv.roxy.tv.data.downloads.shortEpisode(skipped[0])} and E${skipped[1].indexAired} aren't on this phone"
    else -> "${skipped.size} episodes before it aren't on this phone"
}
