package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.DiscoverCalls
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverGet
import tv.roxy.tv.api.DiscoverLimits
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.GetState
import tv.roxy.tv.api.MusicTrack

/*
 * Music Discover as the app keeps it (docs/api/music-discover.md), by the web's rules
 * (apps/web/src/music/gets.ts, hidden.ts, pages/MusicDiscover.tsx): the profile's gets,
 * what it just said it is not interested in, and its rows. One of each for the whole app,
 * so a card on Home, the same song on an artist's page and in a search are the same get,
 * and all of them change together when it moves on.
 *
 * Everything here is called on the main thread. They are a profile's: [Discover.forget]
 * when the profile is another.
 */

/** How often the gets are asked about while one is waiting or being fetched. */
const val GETS_POLL_MS = 4_000L

/** The same while the source holds every one of them back. */
const val GETS_LATER_MS = 60_000L

/** And after the server did not answer. */
const val GETS_RETRY_MS = 15_000L

/** How often the rows are asked for again while the server says it is still making them. */
const val ROWS_POLL_MS = 2_000L

/** How long the words searched for must stand before the source is asked about them, and how few letters are no words yet. */
const val BEYOND_WAIT_MS = 600L
const val BEYOND_LEAST = 2

/** When the server is asked about the gets next, by what is under way (0: not at all). */
fun pollAfter(gets: List<DiscoverGet>): Long {
    var wait = 0L
    for (g in gets) {
        if (g.state == GetState.QUEUED || g.state == GetState.FETCHING) return GETS_POLL_MS
        if (g.state == GetState.LATER) wait = GETS_LATER_MS
    }
    return wait
}

/**
 * Something Discover says in passing. [play]: the song that arrived, for a "Play" beside
 * the words. [undo]: takes back what the words say was done.
 */
class DiscoverSaid(val text: String, val play: MusicTrack? = null, val undo: (() -> Unit)? = null)

/** What is said when a get that was waited for here ended; null when there is nothing to say of it. */
fun endedWords(get: DiscoverGet): DiscoverSaid? = when {
    get.arrived && get.track != null -> DiscoverSaid(get.title + " is in your library", play = get.track)
    get.failed -> DiscoverSaid(if (!get.message.isNullOrBlank()) get.title + ": " + get.message else get.title + " could not be fetched")
    else -> null
}

/** What a refused asking is told as: the server's own words where it named the refusal (they are written for people), else ours. */
fun refusedWords(e: Throwable, ours: String): String = (e as? ApiException)?.takeIf { it.errorCode != null }?.message?.takeIf { it.isNotBlank() } ?: ours

/**
 * The profile's gets: the songs it asked the music source for, and how each stands.
 *
 * The server is asked how they stand only while one is under way: every few seconds while
 * one is waiting or being fetched, once a minute while the source holds every one of them
 * back, and not at all otherwise. It goes on being asked when the page that started a get
 * is left, so the song's arrival is said wherever the listener is by then; with the app
 * out of sight ([looking] false) nothing is asked, and it is asked again on coming back.
 */
class Gets(private val scope: CoroutineScope, private val server: DiscoverCalls, /** The count that puts a question and a press in order (Hearts.tick). */ private val tick: () -> Long) {
    /** The list as it stands. [read]: the server's list has been read for this profile since the app started. */
    class Now(val list: List<DiscoverGet> = emptyList(), val limits: DiscoverLimits? = null, val read: Boolean = false) {
        // (The list is the newest first: a song asked for again after it failed is its newest get.)
        private val byKey: Map<String, DiscoverGet> = HashMap<String, DiscoverGet>().also { m -> for (g in list) if (g.key !in m) m[g.key] = g }

        /** The profile's get of the song a card is of: the store's word once it has the profile's list, the card's own until then. */
        fun of(card: DiscoverCard): DiscoverGet? = if (read) byKey[card.key] else card.get

        /** The ones a page lists with what can be done about them: under way, or failed. */
        val open: List<DiscoverGet> get() = list.filter { it.underWay || it.failed }
    }

    private val _now = MutableStateFlow(Now())
    val now: StateFlow<Now> = _now

    /** Counts the songs that arrived while they were waited for here: what shows the library reads itself again. */
    private val _arrivals = MutableStateFlow(0)
    val arrivals: StateFlow<Int> = _arrivals

    /** Told what there is to say (an arrival, a failure, a refusal). Set by whoever can say it; with nobody there it is not said. */
    var say: ((DiscoverSaid) -> Unit)? = null

    /** Told that what a page shows of the rows is no longer so (the library has a song after all, a suggestion is not known any more). */
    var stale: (() -> Unit)? = null

    private var list: List<DiscoverGet> = emptyList()
    private var limits: DiscoverLimits? = null
    private var read = false
    private var timer: Job? = null
    private var asking: Job? = null

    /** Counts the profiles there have been: an answer asked for the one since left is dropped. */
    private var profiles = 0

    /** When ([tick]) a press here last changed the list: a list asked for before it is the older word. */
    private var pressedAt = 0L

    /** The gets a press here asked for, or that were seen under way: their ending is said once. */
    private val awaited = HashSet<String>()
    private var looking = true

    /** The song's arrival (or its failing), said once for a get that was waited for here. */
    private fun sayEnded(was: DiscoverGet?, now: DiscoverGet) {
        if (now.id !in awaited || now.underWay) return
        awaited -= now.id
        if (was == null || !was.underWay) return // (it had ended before the app knew of it: old news)
        if (now.arrived && now.track != null) _arrivals.value++
        endedWords(now)?.let { say?.invoke(it) }
    }

    /** Takes the server's list as it is now. */
    private fun take(next: List<DiscoverGet>, nextLimits: DiscoverLimits? = null) {
        val before = list.associateBy { it.id }
        // (The same get, standing as it stood, stays the same object: whoever draws it need not draw it again.)
        list = next.map { g -> before[g.id]?.takeIf { it == g } ?: g }
        if (nextLimits != null) limits = nextLimits
        read = true
        for (g in list) if (g.underWay) awaited += g.id else sayEnded(before[g.id], g)
        // One that is gone from the list was taken off it (here or on another device).
        awaited.retainAll { id -> list.any { it.id == id } }
        _now.value = Now(list, limits, read)
        schedule()
    }

    private fun schedule(after: Long = pollAfter(list)) {
        timer?.cancel()
        timer = null
        if (after <= 0 || !looking) return
        timer = scope.launch {
            delay(after)
            timer = null
            refresh()
        }
    }

    /** The app is in front or not: out of sight nothing is asked, and it is asked at once on coming back while something is under way. */
    fun looking(on: Boolean) {
        if (looking == on) return
        looking = on
        if (!on) { timer?.cancel(); timer = null } else if (pollAfter(list) > 0) refresh()
    }

    /** Asks the server how the gets stand. One question at a time. */
    fun refresh() {
        if (asking != null) return
        val of = profiles
        val asked = tick()
        // (Made before it runs: where the answer comes at once, the body must find itself in [asking] to take itself out.)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val answer = try {
                server.discoverGets()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (of != profiles) return@launch
                asking = null
                // No source any more (or signed out): nothing to ask about. Else it is asked again in a while, as long as something is under way.
                if (e is ApiException && (e.code == 404 || e.code == 401)) return@launch
                if (pollAfter(list) > 0) schedule(GETS_RETRY_MS)
                return@launch
            }
            if (of != profiles) return@launch
            asking = null
            // Asked before a press here changed the list: the older word. Asked again in its turn.
            if (asked < pressedAt) schedule() else take(answer.gets, answer.limits)
        }
        asking = job
        job.start()
    }

    /**
     * A page's answer came with the profile's gets. [asked]: when ([tick]) the answer was
     * asked for; one asked for before the last press here is the older word, and left.
     */
    fun seen(next: List<DiscoverGet>, nextLimits: DiscoverLimits?, asked: Long) {
        if (asked >= pressedAt) take(next, nextLimits)
    }

    /** A page that shows cards without the list (an artist's, an album's, a search) has it read, once. */
    fun want() {
        if (!read) refresh()
    }

    /**
     * Asks for a card's song. Says what came of it when it is refused; the arrival is said
     * later, by whoever is asking then. True when the song is being got.
     */
    suspend fun ask(card: DiscoverCard): Boolean {
        val of = profiles
        val got = try {
            server.discoverGet(card)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.i("music discover: a song was not asked for (%s)", e.message)
            if (of != profiles) return false
            say?.invoke(DiscoverSaid(refusedWords(e, "That song could not be asked for")))
            // "It is in the library already", "too many": the list as the server has it says the rest, and the rows are no longer what they were.
            if (e is ApiException) { refresh(); stale?.invoke() }
            return false
        }
        if (of != profiles) return false
        pressedAt = tick()
        awaited += got.id
        take(listOf(got) + list.filter { it.id != got.id && !(it.key == got.key && it.failed) })
        return true
    }

    /** Takes a get off the list (one under way is given up). A song that arrived stays in the library. */
    suspend fun giveUp(get: DiscoverGet): Boolean {
        val of = profiles
        try {
            server.discoverGiveUp(get.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // (Not there any more is as good as taken off.)
            if (!(e is ApiException && e.code == 404)) {
                if (of == profiles) say?.invoke(DiscoverSaid("That could not be taken off the list"))
                return false
            }
        }
        if (of != profiles) return false
        pressedAt = tick()
        awaited -= get.id
        take(list.filter { it.id != get.id })
        return true
    }

    /** The profile is another (or nobody is signed in): the gets were the other's. */
    fun forget() {
        profiles++
        timer?.cancel(); timer = null
        asking?.cancel(); asking = null
        list = emptyList(); limits = null; read = false; pressedAt = 0
        awaited.clear()
        _now.value = Now()
    }
}

/**
 * "Not interested": what the profile just said it does not want suggested is gone from
 * every page at once, before any of them is read again; the server leaves it out from then
 * on. The words that say so offer to take it back.
 */
class Hidden(private val scope: CoroutineScope, private val server: DiscoverCalls) {
    private val hidden = HashSet<String>()
    private val _version = MutableStateFlow(0)

    /** Counts the changes: whoever shows suggestions is drawn again, and reads its rows again. */
    val version: StateFlow<Int> = _version

    var say: ((DiscoverSaid) -> Unit)? = null

    /** Told once the server has a hiding or its taking back: what it answers from now on is without the thing, or with it again. */
    var saved: (() -> Unit)? = null

    fun has(card: DiscoverCard): Boolean = card.name in hidden

    /** [cards] without what was hidden here. */
    fun shown(cards: List<DiscoverCard>): List<DiscoverCard> = if (hidden.isEmpty()) cards else cards.filter { it.name !in hidden }

    /** Hides a card from the profile's suggestions, and says so with a way back. */
    fun hide(card: DiscoverCard) {
        hidden += card.name
        _version.value++
        scope.launch {
            try {
                server.discoverHide(card)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (hidden.remove(card.name)) _version.value++
                say?.invoke(DiscoverSaid(refusedWords(e, "That could not be saved")))
                return@launch
            }
            saved?.invoke()
            say?.invoke(DiscoverSaid(if (card.kind == "artist") card.title + " will not be suggested again" else "“" + card.title + "” will not be suggested again", undo = { show(card) }))
        }
    }

    /** Takes a hiding back. */
    fun show(card: DiscoverCard) {
        scope.launch {
            try {
                server.discoverHide(card, undo = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say?.invoke(DiscoverSaid("That could not be taken back"))
                return@launch
            }
            if (hidden.remove(card.name)) _version.value++
            saved?.invoke()
        }
    }

    fun forget() {
        if (hidden.isEmpty()) return
        hidden.clear()
        _version.value++
    }
}

/**
 * The rows to show for an answer of the server's: its own; but while it says it is still
 * making them, a row of before that it has not made yet stays where it stood. A server
 * that was started again makes every row anew and answers with none meanwhile: the rows
 * went from the page and came back seconds later, and the page under them moved. Once the
 * server is done making, the rows are exactly its own.
 */
fun keptWhileMaking(before: DiscoverPage?, now: DiscoverPage): DiscoverPage {
    if (!now.making || before == null) return now
    val made = now.rows.associateBy { it.key }
    val stood = before.rows.map { it.key }.toSet()
    return now.copy(rows = before.rows.map { made[it.key] ?: it } + now.rows.filter { it.key !in stood })
}

/**
 * The profile's rows. Read when a page that shows them comes to the front ([want]) and
 * kept while the app runs, so Home and the Discover page draw them at once and read them
 * again behind that. The server never keeps the request waiting for the source: while it
 * is still making rows it says so ([DiscoverPage.making]), and is asked again every
 * [ROWS_POLL_MS] for as long as somebody looks at them ([watched]).
 */
class DiscoverRows(
    private val scope: CoroutineScope, private val server: DiscoverCalls, private val gets: Gets, private val tick: () -> Long,
    /** Whether a page shows the rows just now; null: whether anybody reads [state]. */
    watched: (() -> Boolean)? = null,
) {
    /** [page]: the rows as last read (null: not read yet). [failed]: why they could not be read, while there are none to show. */
    data class State(val page: DiscoverPage? = null, val failed: String? = null, val reading: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val watched: () -> Boolean = watched ?: { _state.subscriptionCount.value > 0 }
    private var reading: Job? = null
    private var timer: Job? = null
    private var profiles = 0

    /** Something changed while a read was under way (a thing was hidden): what that read brings is the older word, and they are read once more. */
    private var older = false

    /** A page that shows the rows came to the front: they are read (again), unless they are being read just now. */
    fun want() {
        if (reading == null) read()
    }

    /**
     * Reads the rows, because what they show changed (or a page wants them). One read at a
     * time: asked for during one, they are read once more after it. What is shown stays
     * while it is read again, and stays when that read fails.
     */
    fun read() {
        if (reading != null) { older = true; return }
        timer?.cancel(); timer = null
        val of = profiles
        _state.value = _state.value.copy(reading = true)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val asked = tick()
            val page = try {
                server.discover()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (of != profiles) return@launch
                reading = null
                older = false
                Timber.i("music discover: the rows could not be read (%s)", e.message)
                val shown = _state.value.page
                _state.value = State(shown, if (shown == null) tv.roxy.tv.data.friendlyError(e, "Discover") else null)
                // (Still being made when they were last read: asked again in its turn, the server being back or not.)
                if (shown?.making == true) again()
                return@launch
            }
            if (of != profiles) return@launch
            reading = null
            // The profile's gets came with the rows: every card reads them from the one store.
            gets.seen(page.gets, page.limits, asked)
            _state.value = State(keptWhileMaking(_state.value.page, page))
            if (older) { older = false; read() } else if (page.making) again()
        }
        reading = job
        job.start()
    }

    private fun again() {
        timer?.cancel()
        timer = scope.launch {
            delay(ROWS_POLL_MS)
            timer = null
            // Nobody looks: not asked. The page that shows them next asks (want).
            if (watched()) read()
        }
    }

    fun forget() {
        profiles++
        reading?.cancel(); reading = null
        timer?.cancel(); timer = null
        older = false
        _state.value = State()
    }
}

/** Music Discover's three stores, made together: the rows read themselves again when something was hidden or shown again, and when an asking showed them to be stale. */
class Discover(scope: CoroutineScope, server: DiscoverCalls, tick: () -> Long) {
    val gets = Gets(scope, server, tick)
    val hidden = Hidden(scope, server)
    val rows = DiscoverRows(scope, server, gets, tick)

    init {
        gets.stale = { rows.read() }
        // Hidden, or shown again: the rows are read again, filled up from what is left.
        hidden.saved = { rows.read() }
    }

    /** Who says what Discover has to say (the shell's words in passing); null: nobody is there. */
    fun says(say: ((DiscoverSaid) -> Unit)?) {
        gets.say = say
        hidden.say = say
    }

    /** The profile is another (or nobody is signed in). */
    fun forget() {
        gets.forget()
        hidden.forget()
        rows.forget()
    }
}
