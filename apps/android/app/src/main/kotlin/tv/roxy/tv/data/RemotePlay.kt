package tv.roxy.tv.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RemoteCommand
import tv.roxy.tv.api.RemoteNow
import tv.roxy.tv.api.RemotePlayer
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.isTelevision
import tv.roxy.tv.player.PlayerSession
import tv.roxy.tv.ui.playItem
import java.util.Locale

/**
 * How long a handover waits for the other device to report the item really playing: its
 * own waits are up to 15 s for the player and [PLAYBACK_START_TIMEOUT_MS] for playback.
 */
private const val HANDOFF_CONFIRM_MS = 45_000L

/** How long a player waits for a handed-over play to really start before giving up on answering. */
private const val PLAYBACK_START_TIMEOUT_MS = 28_000L

/** A handed-over position counts as reached when playback is this close to it. */
private const val SEEK_TOLERANCE_BEFORE_MS = 5_000L
private const val SEEK_TOLERANCE_AFTER_MS = 30_000L

/** How long a "play" command waits for the new player to come up before the next command. */
private const val PLAYER_START_TIMEOUT_MS = 15_000L

/** How often the picked device's "now playing" is read again while the app is on screen. */
internal const val WATCH_EVERY_MS = 3_000L

/** A failed "Play on" status report is sent again after this long, doubling up to the max. */
private const val STATE_RETRY_MIN_MS = 5_000L
private const val STATE_RETRY_MAX_MS = 60_000L

/**
 * "Play on": this device as a player other devices can drive, and as a remote for them.
 *
 * As a player, while the app is on screen and signed in, it long-polls the server for
 * commands ("play this", pause, seek, next; and the server's own "watchState": reload the
 * lists) and reports what it is playing; the TV app is the main case. As a remote, the phone picks a [target] from the login's connected
 * players; every play then goes there instead of starting locally, and a bar above the
 * navigation drives it. Both sides are the same class because both apps are one APK.
 */
class RemotePlay(
    private val app: RoxyApp, private val api: RoxyApi, private val prefs: Prefs, private val scope: CoroutineScope,
    /** The login's connected players, as the server lists them (tests: a stand-in that counts). */
    private val listPlayers: suspend () -> List<RemotePlayer> = { api.sessionPlayers() },
) {

    /** The player other devices see this one as. */
    val deviceName: String = run {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.titlecase(Locale.ROOT) }
        if (isTelevision(app)) "$maker TV" else "$maker ${Build.MODEL}"
    }
    private val client = if (isTelevision(app)) "Roxy TV" else "Roxy phone"

    /** The device the phone plays on, or null for this one. */
    val target = MutableStateFlow<RemotePlayer?>(null)

    /** Connected players (refreshed by the picker, and every few seconds while a target is set). */
    val players = MutableStateFlow<List<RemotePlayer>>(emptyList())

    /** The local player session that is up right now, which incoming commands drive. */
    @Volatile var activePlayer: PlayerSession? = null

    private var foreground = 0
    private var pollJob: Job? = null
    private var watchJob: Job? = null

    // ---- as a player ----

    /**
     * Activities call this from onStart/onStop; the poll runs while any is on screen, and so
     * does the watch of a picked device's "now playing" ([followTarget]).
     */
    fun setForeground(on: Boolean) {
        foreground = (foreground + if (on) 1 else -1).coerceAtLeast(0)
        if (foreground > 0 && pollJob?.isActive != true) pollJob = scope.launch { poll() }
        if (foreground == 0) { pollJob?.cancel(); pollJob = null }
        followTarget()
    }

    private suspend fun poll() {
        while (scope.isActive) {
            if (!prefs.session.value.isLoggedIn) { delay(5_000); continue }
            val cmd = runCatching { api.sessionCommands(deviceName, client) }
                .onFailure { Timber.d("remote poll: %s", it.message); delay(5_000) }
                .getOrNull() ?: continue
            Timber.i("remote command %s from %s", cmd.type, cmd.from)
            handle(cmd)
        }
    }

    /**
     * Commands are handled one at a time, in the order the poll receives them. "play" runs
     * here, not in a coroutine of its own, and returns only once the new player is up with
     * that item (or [PLAYER_START_TIMEOUT_MS] passed): it used to return at once, so a
     * pause, seek or stop sent right after it reached the previous player (or none) while
     * the item was still loading, and the new episode then started playing anyway. Until
     * this returns the poll is not asked again, so the commands sent meanwhile wait on the
     * server (well inside its 30 s CommandTTL) and then drive the new player.
     */
    internal suspend fun handle(cmd: RemoteCommand) {
        if (cmd.type == "play") {
            val itemId = runCatching {
                val item = api.item(cmd.itemId)
                // Handing over mid-episode: the sender's position becomes the saved one first.
                if (cmd.positionMs > 0) runCatching { api.progress(item.id, cmd.positionMs) }
                app.items.put(item)
                // A position or "from the start" is explicit: a player already showing this
                // item jumps there instead of carrying on where it was.
                playItem(app, item, fromStart = cmd.fromStart, startMs = cmd.positionMs.takeIf { it > 0 }).getOrThrow()
                item.id
            }.onFailure { Timber.w(it, "remote play") }.getOrNull() ?: return
            val up = withTimeoutOrNull(PLAYER_START_TIMEOUT_MS) {
                while (activePlayer?.itemId != itemId) delay(100)
            }
            if (up == null) {
                Timber.w("remote play: no player showing %s after %d ms; carrying on", itemId, PLAYER_START_TIMEOUT_MS)
            } else if (cmd.handoff.isNotEmpty()) {
                // Acknowledged on its own, so the next commands are not held up meanwhile
                // (they must reach this new player well within the server's 30 s TTL).
                val session = activePlayer
                if (session != null) scope.launch { acknowledge(session, itemId, cmd) }
            }
            return
        }
        val p = activePlayer
        when (cmd.type) {
            "pause" -> p?.remotePause(true)
            "resume" -> p?.remotePause(false)
            "toggle" -> p?.remoteToggle()
            "seek" -> p?.remoteSeekTo(cmd.seconds)
            "seekBy" -> p?.remoteSeekBy(cmd.seconds)
            "next" -> p?.remoteNext()
            "stop" -> p?.remoteStop()
            // Sent by the server, not a sender: this profile's watch state changed on another
            // device (finished, marked, taken off Continue Watching). Home and the lists read
            // it again, as after a change made here.
            "watchState" -> app.items.userDataChanged()
        }
    }

    // Every report is numbered (starting from the clock, so a restarted app keeps counting
    // up) and sent by one coroutine, in order, one at a time; the queue keeps only the
    // newest unsent report. Each used to be its own coroutine, so a "playing" report could
    // reach the server after the "stopped" sent later and show the episode playing again.
    // The server also drops a number older than the last it took (Hub.SetNowPlaying).
    private val stateSeq = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() * 1000)
    private val states = Channel<RemoteNow>(Channel.CONFLATED)

    // The newest state asked for. It is not "sent" until the request succeeds: a failed one
    // is sent again by itself (below) for as long as it is still the newest, so an identical
    // report meanwhile is left out (it is in flight or waiting for its retry), and a newer
    // one replaces it. Marking a state sent before the request (as this used to) left the
    // server showing the old state after a failed report, until the position or pause
    // changed; a paused or stopped player reports nothing more, so it could stay wrong.
    private var latest: RemoteNow? = null
    private var retryDelayMs = STATE_RETRY_MIN_MS
    // (item id, handoff id) of the last handed-over play this player started: reported back
    // while that item plays, so the sender sees its own request applied (handOver).
    private var handoffAck: HandoffAck? = null

    private data class HandoffAck(val itemId: String, val id: String, val error: String = "")

    /**
     * The handed-over play is answered only once playback has really started: frames shown
     * ([PlayerSession.StartState.Playing]) and, when the sender asked for a position, the
     * clock near it (a seek done). A failed first load is answered at once with an error, so
     * the sender takes playback back without waiting out its timeout. Neither within
     * [PLAYBACK_START_TIMEOUT_MS] (or the player replaced): no answer; the sender's own
     * timeout takes over.
     */
    private suspend fun acknowledge(session: PlayerSession, itemId: String, cmd: RemoteCommand) {
        val target = when {
            cmd.fromStart -> 0L
            cmd.positionMs > 0 -> cmd.positionMs
            else -> null
        }
        // "" = playing as asked, "failed" = could not play it, null = replaced meanwhile.
        suspend fun outcome(): String? {
            while (true) {
                if (activePlayer !== session) return null
                when (session.startState.value) {
                    PlayerSession.StartState.Failed -> return "failed"
                    PlayerSession.StartState.Playing ->
                        if (target == null || session.positionMs() - target in -SEEK_TOLERANCE_BEFORE_MS..SEEK_TOLERANCE_AFTER_MS) return ""
                    PlayerSession.StartState.Loading -> {}
                }
                delay(250)
            }
        }
        val result = withTimeoutOrNull(PLAYBACK_START_TIMEOUT_MS) { outcome() }
        if (result == null) { Timber.w("handover %s: playback not confirmed in time", cmd.handoff); return }
        synchronized(this) { handoffAck = HandoffAck(itemId, cmd.handoff, result) }
        session.reportStateNow()
    }

    init {
        scope.launch {
            for (s in states) {
                val ok = runCatching { api.sessionState(s) }.onFailure { Timber.d("remote state: %s", it.message) }.isSuccess
                sent(s, ok)
            }
        }
    }

    @Synchronized
    private fun sent(s: RemoteNow, ok: Boolean) {
        if (ok) { retryDelayMs = STATE_RETRY_MIN_MS; return }
        if (latest !== s) return // a newer state is already queued; it supersedes this one
        val wait = retryDelayMs
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(STATE_RETRY_MAX_MS)
        scope.launch {
            delay(wait)
            // Same report, same number: if the failed request did reach the server after all,
            // the server ignores the repeat.
            synchronized(this@RemotePlay) { if (latest === s && prefs.session.value.isLoggedIn) states.trySend(s) }
        }
    }

    /** Called by the local player on every progress report and on stop (itemId null). */
    @Synchronized
    fun reportState(itemId: String?, title: String, positionMs: Long, paused: Boolean) {
        if (!prefs.session.value.isLoggedIn) { latest = null; return }
        if (handoffAck?.itemId != itemId) handoffAck = null // another item, or stopped
        val ack = handoffAck
        val handoff = ack?.id.orEmpty()
        val handoffError = ack?.error.orEmpty()
        val cur = latest
        if (cur != null && cur.itemId == itemId.orEmpty() && cur.positionMs == positionMs && cur.paused == paused && cur.handoff == handoff && cur.handoffError == handoffError) return
        val s = RemoteNow(itemId.orEmpty(), title, positionMs, paused, seq = stateSeq.incrementAndGet(), handoff = handoff, handoffError = handoffError)
        latest = s
        states.trySend(s)
    }

    // ---- as a remote ----

    suspend fun refreshPlayers(): List<RemotePlayer> {
        val list = runCatching { listPlayers() }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Timber.w(it, "players"); emptyList() }
        players.value = list
        target.value?.let { t -> target.value = list.firstOrNull { it.deviceId == t.deviceId } ?: t }
        return list
    }

    /** Pick a device to play on (null = this one). A local playback in progress is handed over. */
    fun select(player: RemotePlayer?) {
        target.value = player
        watchJob?.cancel(); watchJob = null
        if (player == null) return
        activePlayer?.let { local -> local.itemId?.let { id -> scope.launch { handOver(player, local, id) } } }
        followTarget()
    }

    /**
     * Keeps the bar's "now playing" fresh while a device is picked, every [WATCH_EVERY_MS],
     * and only while the app is on screen: the bar is not seen otherwise. It used to go on in
     * the background for as long as the process ran, 20 requests a minute all through a
     * music session (the music's service keeps the process awake), and with them the phone's
     * radio out of its low-power state. Back on screen, it looks again at once.
     */
    private fun followTarget() {
        val wanted = foreground > 0 && target.value != null
        if (wanted && watchJob?.isActive != true) {
            watchJob = scope.launch { while (isActive && target.value != null) { refreshPlayers(); delay(WATCH_EVERY_MS) } }
        }
        if (!wanted) { watchJob?.cancel(); watchJob = null }
    }

    /**
     * Moves what [local] is playing to [to], in two stages. The command is sent first: if the
     * server does not take it (the TV is gone, no network) nothing changes here, the choice
     * of device is undone and this player keeps playing. Taken (202) only means queued, so
     * this player pauses and the TV's own report is watched until it shows the item; if it
     * never does within [HANDOFF_CONFIRM_MS], the device choice is undone and playback
     * resumes here. Picking another device meanwhile ends this handover: if [to] already
     * took the command it is told to stop, and if this phone was picked, playback resumes
     * here. It used to pause here first and send without looking at the answer, so a failed
     * handover left the phone paused.
     */
    private suspend fun handOver(to: RemotePlayer, local: PlayerSession, itemId: String) {
        fun stillTarget() = target.value?.deviceId == to.deviceId
        fun say(text: String) = android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
        // Superseded after [to] took the command: it would start playing for nobody, so stop
        // it; and if this phone was picked again, play on here. (A handover to yet another
        // device runs on its own and pauses here itself.)
        suspend fun superseded() {
            sendTo(to.deviceId, RemoteCommand(type = "stop"))
            if (target.value == null && activePlayer === local) local.remotePause(false)
        }
        // This request's own id. A player that lists "handoff" reports it back once it plays
        // for it, so the same episode already playing there is not taken for success (nor a
        // position not yet applied). Older apps do not, and are judged by the item alone.
        val handoff = java.util.UUID.randomUUID().toString()
        val byId = "handoff" in to.caps
        // Addressed to [to] itself, not to whichever device is picked when the request runs.
        if (!sendTo(to.deviceId, RemoteCommand(type = "play", itemId = itemId, positionMs = local.positionMs(), handoff = handoff))) {
            if (!stillTarget()) return // another device was picked while this was on its way
            target.value = null
            say("Couldn't reach ${to.name.ifBlank { "that device" }}. Still playing here.")
            return
        }
        // Checked again before touching this player: the send may have taken a while.
        if (!stillTarget()) return superseded()
        local.remotePause(true)
        var failed = false
        val deadline = android.os.SystemClock.elapsedRealtime() + HANDOFF_CONFIRM_MS
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            delay(1_000)
            if (!stillTarget()) return superseded()
            val now = refreshPlayers().firstOrNull { it.deviceId == to.deviceId }?.nowPlaying
            if (now?.itemId == itemId && (!byId || now.handoff == handoff)) {
                if (now.handoffError.isEmpty()) return // playing there: done
                failed = true // it said it could not play it: no need to wait any longer
                break
            }
        }
        if (!stillTarget()) return superseded()
        target.value = null
        // It may yet start late: stop it, so the episode doesn't play in two places.
        sendTo(to.deviceId, RemoteCommand(type = "stop"))
        if (activePlayer === local) local.remotePause(false)
        val name = to.name.ifBlank { "That device" }
        say(if (failed) "$name couldn't play it. Playing here again." else "$name didn't start playing. Playing here again.")
    }

    /** Sends [cmd] to the device picked right now (see [sendTo]). */
    suspend fun send(cmd: RemoteCommand): Boolean {
        val t = target.value ?: return false
        return sendTo(t.deviceId, cmd)
    }

    /**
     * Sends [cmd] to [deviceId], whichever device is picked by the time it goes out. When
     * the server says that device is gone, the choice is undone only if it is still the one
     * picked (a handover to another device may have replaced it meanwhile).
     */
    suspend fun sendTo(deviceId: String, cmd: RemoteCommand): Boolean =
        runCatching { api.sendSessionCommand(deviceId, cmd.copy(from = deviceName)); true }
            .getOrElse {
                Timber.w(it, "remote send")
                if (it is tv.roxy.tv.api.ApiException && it.code == 404 && target.value?.deviceId == deviceId) target.value = null
                false
            }

    companion object {
        fun get(context: Context): RemotePlay = RoxyApp.get(context).remote
    }
}
