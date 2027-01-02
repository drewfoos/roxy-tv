package tv.roxy.tv.listen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ListenCalls
import tv.roxy.tv.api.ListenChange
import tv.roxy.tv.api.ListenChoices
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.PlaceSaid
import tv.roxy.tv.api.errorWords
import kotlin.math.abs

/** What stops it by itself: at a time (by the player's own clock), at the end of this chapter, or at its own end. */
sealed interface Sleep {
    data class At(val whenMs: Long) : Sleep
    data object Chapter : Sleep
    data object End : Sleep
}

/** What the pages are told of the player. Where it is, they ask ([ListenPlayer.positionMs]). */
data class ListenNow(
    val item: ListenItemPage? = null,
    /** It is meant to sound (it may still be [waiting] for its sound). */
    val playing: Boolean = false,
    val waiting: Boolean = false,
    /** A call or another app's short sound holds it back just now. */
    val held: Boolean = false,
    /** What was asked for and is not here yet: its button turns meanwhile. */
    val opening: String? = null,
    val error: String? = null,
    val speed: Float = 1f,
    val sleep: Sleep? = null,
) {
    val active: Boolean get() = item != null
    /** The button says Pause. */
    val pauses: Boolean get() = playing && !held
}

/**
 * The player of podcasts and audiobooks: one thing at a time, with a place that is never
 * lost. Apart from the music's player on purpose: another queue, other buttons (ten seconds
 * back, thirty on, the speed), other rules (docs/api/listen.md, "A player's rules"). They are
 * the web's (apps/web/src/listen/player.ts) and a change goes into both; what is only here is
 * what a phone adds: copies on it, the server away for hours, calls.
 *
 * Everything here is called on the main thread.
 */
class ListenPlayer(
    private val scope: CoroutineScope,
    private val calls: () -> ListenCalls,
    private val places: ListenPlaces,
    private val profile: () -> String?,
    /** Made with the first sound, and again after [letGo]. */
    private val makeEngine: () -> ListenEngine,
    /** The copies on the phone: an item's page as it was kept, and the file of one of its parts. */
    private val copies: Copies = Copies.None,
    /** Whether the server answers, asked now. */
    private val look: suspend () -> Boolean = { true },
    private val online: () -> Boolean = { true },
    private val hasNetwork: () -> Boolean = { true },
    /** What the server would say to handing over the file of this address; null: it would hand it over. */
    private val whyNot: suspend (fileId: String) -> Throwable? = { null },
    /** The speed of whatever has none of its own, on this phone. */
    private val usualSpeed: () -> Float = { 1f },
    private val skipSilence: () -> Boolean = { false },
    /** What is next in line, as it was known last: for when the server cannot be asked. */
    private val lineKnown: () -> List<ListenItem> = { emptyList() },
    /** Said in passing, with something that can be pressed or not. */
    private val say: (words: String, action: Pair<String, () -> Unit>?) -> Unit = { _, _ -> },
    /** Something the lists show is another: a place, what is next in line. */
    private val changed: () -> Unit = {},
    /** It begins to sound: what stands in the system's controls is there from now on. */
    private val begins: () -> Unit = {},
    /** The server is told the place this often while it plays. */
    private val sayEvery: () -> Long = { SAY_EVERY_MS },
    private val now: () -> Long = System::currentTimeMillis,
) {
    interface Copies {
        fun page(id: String): ListenItemPage?
        fun file(fileId: String): String?

        object None : Copies {
            override fun page(id: String): ListenItemPage? = null
            override fun file(fileId: String): String? = null
        }
    }

    private val _now = MutableStateFlow(ListenNow(speed = usualSpeed()))
    val state: StateFlow<ListenNow> = _now
    private val s: ListenNow get() = _now.value

    /** Where it is in the whole, and how long the whole is; 0 while that is not known. */
    val positionMs: Long get() { look0(); return at }
    val lengthMs: Long get() { look0(); return whole }
    private var at = 0L
    private var whole = 0L

    private var engine: ListenEngine? = null
    /** What is in the engine is not (or not any more) what it could play: loaded anew before it goes on. */
    private var broken = true
    /** Every opening, every press that changes what should happen: what was asked for before is let go. */
    private var turn = 0
    private var pausedAt = 0L
    private var heldAt = 0L
    /** Where the listener last went by hand: going on after a pause never begins before it. */
    private var floor = 0L
    /** Times it was moved by hand. */
    private var hands = 0
    private var tries = 0
    private var restarts = 0
    /** Where it was when it last failed. */
    private var failedAt = 0L

    private fun set(n: ListenNow) {
        _now.value = n
        watchStall()
        tick()
    }

    private fun length(item: ListenItemPage?): Long {
        val said = item?.lengthMs ?: 0
        if ((item?.files?.size ?: 0) > 1 || broken) return said.takeIf { it > 0 } ?: whole
        return engine?.lengthMs?.takeIf { it > 0 } ?: said
    }

    /** Reads where the engine is. */
    private fun look0() {
        val e = engine ?: return
        if (broken || s.item == null) return
        at = e.positionMs
        whole = length(s.item)
    }

    private val told = object : ListenEngine.Told {
        override fun sounding() {
            if (broken) return
            if (s.waiting || s.error != null) set(s.copy(waiting = false, error = null))
            measure()
        }

        override fun waiting() { if (!broken && s.playing && !s.waiting) set(s.copy(waiting = true)) }

        override fun stopped() { if (!broken && s.playing) stopHere() }

        override fun held(on: Boolean) {
            if (on == s.held) return
            if (on) heldAt = now()
            // The sentence one was in when the call came: a little of it again, as after a pause.
            else if (s.playing && !broken) backAfter(now() - heldAt).let { back -> if (back > 0) goTo(maxOf(minOf(floor, at), at - back)) }
            set(s.copy(held = on))
        }

        override fun ended() { if (!broken && s.item != null) scope.launch { finish() } }

        override fun failed(why: Throwable) { scope.launch { onError(why) } }
    }

    private fun engine(): ListenEngine = engine ?: makeEngine().also { engine = it; it.told = told; it.skipSilence(skipSilence()) }

    private fun partsOf(item: ListenItemPage): List<SoundPart> = item.files.map { f -> copies.file(f.id)?.let { SoundPart(it, f.startMs, here = true) } ?: SoundPart(calls().fileUrl(f.id), f.startMs) }

    /** Puts what is open into the engine, at the moment [ms] of it. */
    private fun load(ms: Long) {
        val item = s.item ?: return
        val e = engine()
        at = ms
        broken = false
        e.load(partsOf(item), ms)
        e.speed(s.speed)
        e.volume(1f)
    }

    /** Goes to a moment of the whole. */
    private fun goTo(ms: Long) {
        look0()
        val most = whole
        val to = (if (most > 0) minOf(ms, most - 500) else ms).coerceAtLeast(0)
        if (broken) { if (s.playing) { load(to); engine?.play() } else at = to } else engine?.seek(to)
        at = to
        // (A jump is not the time passing by: the end of the chapter it is now in counts.)
        chapterWas = chapterIn(s.item, to)
    }

    private fun start() {
        begins()
        engine().run { speed(s.speed); volume(1f); play() }
    }

    // ---- time passing

    private var chapterWas = -1
    private var toldAt = 0L
    private var wroteAt = 0L
    private var ticking: Job? = null

    private fun tick() {
        if (!s.playing) { ticking?.cancel(); ticking = null; return }
        if (ticking?.isActive == true) return
        ticking = scope.launch { while (true) { delay(TICK_MS); if (!s.playing) break; passing() } }
    }

    /** What the time passing brings: the end of a chapter, of the sleep timer, of what is to be heard of it, and a word to the server. */
    private fun passing() {
        val item = s.item ?: return
        sleepy()
        if (broken || s.waiting || s.held || !s.playing) return
        look0()
        val ms = at
        // Well past where it failed: what comes next is another failure. (Not at its first
        // sound: a file with a bad spot would be loaded again and again at it.)
        if ((tries > 0 || restarts > 0) && abs(ms - failedAt) > 10_000) { tries = 0; restarts = 0 }
        val chapter = chapterIn(item, ms)
        if (chapter != chapterWas) {
            // (By the time passing: a jump has set the chapter itself.)
            chapterWas = chapter
            if (s.sleep == Sleep.Chapter) {
                set(s.copy(sleep = null))
                pause()
                say("Stopped at the end of the chapter", null)
                return
            }
        }
        // What the listener leaves out at its end is its end.
        val end = item.choices.skipEndMs
        if (end > 0 && whole > 4 * end && ms >= whole - end) { scope.launch { finish() }; return }
        if (now() - toldAt >= sayEvery()) tellPlace(PLAYING)
        else if (now() - wroteAt >= WRITE_EVERY_MS) write()
    }

    /** It was heard to its end: said so, and the next in line begins. */
    private suspend fun finish() {
        val item = s.item ?: return
        val stops = s.sleep == Sleep.End || s.sleep == Sleep.Chapter
        // (Something was asked for by hand and is on its way: that comes now, not the next in line.)
        val other = s.opening != null
        val my = if (other) turn else ++turn
        look0()
        val all = length(item).coerceAtLeast(at)
        broken = true
        engine?.empty()
        at = all
        whole = all
        set(s.copy(waiting = false, playing = false, held = false, sleep = if (stops) null else s.sleep, item = item.copy(place = ListenPlace(all, all, finished = true, heardAt = ""))))
        places.write(item.id, KeptPlace(all, all, now(), finished = true))
        word(STOPPED, finished = true)?.let { sayNow(it) }
        if (my != turn) return
        keepLast()
        changed()
        if (stops || other) return
        val line = try {
            if (online()) calls().home().next else lineKnown()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lineKnown()
        }
        if (my != turn) return
        // (With the server away, the first of them that is on the phone.)
        val next = line.firstOrNull { it.id != item.id && (online() || copies.page(it.id) != null) } ?: return
        open(next.id, play = true)
    }

    // ---- telling the server

    /** The server is being asked whether another device went further: until it has answered, it is not told a place. */
    private var asking: Any? = null
    /** Something was to be told meanwhile. */
    private var unsaid = false
    /** The last place the server took, and of what. */
    private var taken: Taken? = null
    private class Taken(val id: String, val positionMs: Long, val how: String, val heardAt: Long)
    private var sending = false
    private var again: (suspend () -> Unit)? = null
    private var refusedSaid = false

    /** Written down on the phone, so that a place the server could not be told is not lost with the app. */
    private fun write() {
        val item = s.item ?: return
        if (asking != null || over()) return
        wroteAt = now()
        places.write(item.id, KeptPlace(at, whole, wroteAt))
    }

    /** What is in the player, to be there at the next start. */
    private fun keepLast() { s.item?.let { places.last = KeptLast(it, at, now()) } }

    /** Tells the server the place, unless it has it, or it is not known yet whether ours is the later one. */
    private fun tellPlace(how: String) {
        val item = s.item ?: return
        toldAt = now()
        if (asking != null) { unsaid = true; return }
        if (taken?.id == item.id && taken?.positionMs == at && taken?.how == how) return
        write()
        keepLast()
        word(how)?.let { scope.launch { sayNow(it) } }
    }

    /** Where it is, to be told: made at once, since something else may be in the player by the time it goes out. */
    private fun word(how: String, finished: Boolean = false): (suspend () -> Unit)? {
        val item = s.item ?: return null
        val mine = profile() ?: return null
        toldAt = now()
        val ms = at
        val of = whole
        val wrote = places.of(item.id)?.at ?: now()
        return word@{
            try {
                val answer = calls().place(item.id, PlaceSaid(ms, of, finished = true.takeIf { finished }, state = how), mine)
                places.told(mine, item.id, wrote)
                if (profile() != mine) return@word
                refusedSaid = false
                taken = Taken(item.id, ms, how, instantMs(answer.heardAt))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // A refusal is said, once.
                if (e.roxy && !refusedSaid) {
                    refusedSaid = true
                    say("Your place in \"${item.title}\" isn't being saved. ${errorWords(e).text}", null)
                }
            } catch (e: Exception) {
                // No answer: the app says so by itself, and the place goes with the next word, or when the server is back.
                Timber.i("listen: a place was not told (%s)", e.message)
            }
        }
    }

    /** One at a time, in order: only the newest of those that wait is sent. (One that is dropped so is written down, and goes with the next.) */
    private suspend fun sayNow(go: suspend () -> Unit) {
        if (sending) { again = go; return }
        sending = true
        try {
            var next: (suspend () -> Unit)? = go
            while (next != null) { next(); next = again; again = null }
        } finally {
            sending = false
        }
    }

    /** The server is back: what it was not told goes, and what stopped for it goes on. */
    fun serverBack() {
        if (profile() == null) return
        val goes = resumeWhenBack
        resumeWhenBack = false
        scope.launch {
            // (What plays here tells its own place; the others' first, and this one's with them while it does not play.)
            places.tellUnsent()
            if (goes && s.item != null && !s.playing) toggle()
        }
    }

    // ---- opening

    private suspend fun pageOf(id: String): ListenItemPage {
        // (A copy's page has nobody's place in it: what this phone knows of it is the place to go on from.)
        val here = copies.page(id)?.let { it.copy(place = places.known(id)?.asPlace()) }
        if (here != null && !online()) return here
        // (The place another phone could not tell before: the server says which of the two is the later one.)
        places.of(id)?.let { runCatching { places.tellUnsent(id) }.onFailure { if (it is CancellationException) throw it } }
        if (here == null) return calls().item(id)
        // A copy on the phone plays at once: the server has a moment to say where it is, and no longer.
        return kotlinx.coroutines.withTimeoutOrNull(KEPT_ASKS_MS) {
            try { calls().item(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        } ?: here
    }

    private suspend fun open(id: String, play: Boolean, atMs: Long? = null) {
        val my = ++turn
        measuring = null
        val mine = profile() ?: return
        set(s.copy(opening = id, error = null))
        // (Not any more once something else was asked for, or what plays was pressed again.)
        val wanted = { my == turn && s.opening == id }
        val were = HashMap(unsaved)
        val item = try {
            pageOf(id).asChosen(mine, were)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!wanted()) return
            set(s.copy(opening = null))
            say(if (e is ApiException && e.roxy) errorWords(e).text else if (!hasNetwork()) "No internet, and that isn't on this phone." else "Can't reach Roxy, and that isn't on this phone.", null)
            return
        }
        if (!wanted() || profile() != mine) return
        if (item.files.isEmpty()) {
            set(s.copy(opening = null))
            say("There's nothing to play in it.", null)
            return
        }
        // What the server could not be told yet stands; else what it says.
        val untold = places.of(id)
        val (from, since) = when {
            untold != null -> (if (untold.finished) 0 else untold.positionMs) to (now() - untold.at).coerceAtLeast(0)
            item.place == null || item.place.finished -> 0L to 0L
            else -> item.place.positionMs to (now() - instantMs(item.place.heardAt)).coerceAtLeast(0)
        }
        var ms = atMs ?: if (from > 0) (if (play) (from - backAfter(since)).coerceAtLeast(0) else from) else item.choices.skipStartMs
        val of = item.lengthMs ?: 0
        if (of > 0 && ms >= of - 1000) ms = 0
        // The one before is told where it was left.
        if (s.item != null && s.item?.id != item.id && !over()) { look0(); tellPlace(STOPPED) }
        put(item, ms, play, floor = atMs ?: 0, pausedFor = if (atMs == null) since else 0)
        taken = null
        keepLast()
        if (!play) return
        load(ms)
        start()
        changed()
    }

    /** [item] is what is in the player, at [ms], nothing of it loaded yet. */
    private fun put(item: ListenItemPage, ms: Long, play: Boolean, floor: Long, pausedFor: Long) {
        broken = true
        engine?.empty()
        tries = 0
        restarts = 0
        resumeWhenBack = false
        asking = null
        this.floor = floor
        pausedAt = if (play) 0 else now() - pausedFor
        toldAt = now()
        at = ms
        whole = item.lengthMs ?: 0
        chapterWas = chapterIn(item, ms)
        // (Heard to its end and begun again: it is not "heard" while it plays.)
        set(
            ListenNow(
                item = if (item.place?.finished == true) item.copy(place = null) else item, playing = play, waiting = play, speed = item.choices.speed.takeIf { it > 0 } ?: usualSpeed(),
                sleep = s.sleep.takeIf { play && it is Sleep.At },
            ),
        )
    }

    /** Before its first sound its length is the podcast's word for it, and it may have no chapters: the server measures the copy. */
    private var measuring: String? = null
    private fun measure() {
        val item = s.item ?: return
        if (item.measured || measuring == item.id || !online()) return
        measuring = item.id
        scope.launch {
            for (wait in MEASURE_MS) {
                delay(wait)
                if (measuring != item.id || s.item?.id != item.id) return@launch
                val page = try { calls().item(item.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { continue }
                val is0 = s.item
                if (measuring != item.id || is0?.id != item.id) return@launch
                if (!page.measured) continue
                measuring = null
                set(s.copy(item = page.copy(place = is0.place, choices = is0.choices)))
                look0()
                chapterWas = chapterIn(s.item, at)
                keepLast()
                return@launch
            }
        }
    }

    // ---- failures

    /** It stopped because the server was away: it goes on by itself when it is back. */
    private var resumeWhenBack = false
    private var stall: Job? = null

    private fun watchStall() {
        val on = s.playing && s.waiting && !s.held
        if (!on) { stall?.cancel(); stall = null; return }
        if (stall?.isActive == true) return
        stall = scope.launch {
            delay(STALL_MS)
            stall = null
            onStall()
        }
    }

    /** Loads it again where it is, and goes on. */
    private fun reload() {
        look0()
        failedAt = at
        load(at)
        start()
    }

    private suspend fun onStall() {
        val my = turn
        if (s.item == null || !s.playing || !s.waiting) return
        val up = look()
        if (my != turn || !s.playing || !s.waiting) return
        if (!up) return away()
        if (restarts < TRIES) {
            restarts++
            reload()
            watchStall()
            return
        }
        fail("It isn't coming through. Try again in a moment.")
    }

    private fun away() {
        // (As long as the bar has room for, in its two short lines.)
        fail(if (hasNetwork()) "Roxy isn't answering. It goes on by itself." else "No internet. It goes on by itself.")
        resumeWhenBack = true
    }

    private fun fail(words: String) {
        look0()
        broken = true
        engine?.empty()
        pausedAt = now()
        set(s.copy(playing = false, waiting = false, held = false, error = words))
        write()
        keepLast()
    }

    private suspend fun onError(why: Throwable) {
        val item = s.item ?: return
        if (broken) return
        // (The engine keeps its place after a failure.)
        look0()
        Timber.i("listen: it could not be played on (%s)", why.cause?.message ?: why.message)
        if (!s.playing) { broken = true; return } // (nobody waits for it: loaded anew at the next press)
        val my = turn
        broken = true
        if (!s.waiting) set(s.copy(waiting = true))
        val file = item.files.getOrNull(partAt(item.files.map { SoundPart("", it.startMs) }, at))
        val says: Throwable? = when {
            file == null || copies.file(file.id) != null || why.causes().any { it is OtherBytes } -> null
            else -> try {
                whyNot(file.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val up = look()
                if (my != turn || !s.playing) return
                if (!up) return away()
                null
            }
        }
        if (my != turn || !s.playing) return
        if (says == null && tries < TRIES) {
            tries++
            return reload()
        }
        fail(says?.let { errorWords(it).text } ?: "This can't be played on this phone.")
    }

    // ---- pausing and going on

    /** It stopped sounding: noted, told and remembered. */
    private fun stopHere() {
        turn++
        look0()
        pausedAt = now()
        set(s.copy(playing = false, waiting = false, held = false, opening = null))
        tellPlace(PAUSED)
    }

    /** Heard to its end, and nobody has gone back in it since. */
    private fun over(): Boolean = s.item?.place?.finished == true && !s.playing && whole > 0 && at >= whole - 1000

    private fun goOn() {
        val item = s.item ?: return
        turn++
        look0()
        val long = if (pausedAt > 0) (now() - pausedAt).coerceAtLeast(0) else 0
        val anew = over()
        val ms = if (anew) item.choices.skipStartMs else maxOf(minOf(floor, at), at - backAfter(long)).coerceAtLeast(0)
        set(s.copy(playing = true, waiting = true, opening = null, error = null, item = if (anew) item.copy(place = null) else item))
        if (anew) places.drop(item.id)
        if (broken) load(ms) else if (abs(ms - at) > 200) goTo(ms)
        start()
        pausedAt = 0
        if (long < ASK_AFTER_MS || anew) return
        // It was paused for a while: heard further on another device meanwhile? It plays at once
        // from here, and nothing is told to the server until it has said (the older place would win).
        val mine = Any()
        asking = mine
        unsaid = false
        val hand = hands
        val whose = profile()
        scope.launch {
            try {
                // (What this phone could not tell goes first: the server says which is the later one.)
                places.tellUnsent(item.id)
                val were = HashMap(unsaved)
                val page = calls().item(item.id).asChosen(whose, were)
                // (Closed, or moved by hand since: that is where it is to be.)
                if (asking !== mine || s.item?.id != item.id || hands != hand) return@launch
                val p = page.place
                val known = maxOf(taken?.takeIf { it.id == item.id }?.heardAt ?: 0, instantMs(item.place?.heardAt))
                if (p != null && !p.finished && instantMs(p.heardAt) > known + 1000 && places.of(item.id) == null && abs(p.positionMs - ms) > SAME_PLACE_MS) {
                    goTo(p.positionMs)
                    floor = p.positionMs
                    say("Moved to where you left off on another device", "Go back" to { seek(ms) })
                }
                set(s.copy(item = page))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("listen: whether it was heard elsewhere is not known (%s)", e.message)
            } finally {
                if (asking === mine) {
                    asking = null
                    if (unsaid) tellPlace(if (s.playing) PLAYING else PAUSED)
                }
            }
        }
    }

    // ---- the sleep timer

    private fun sleepy() {
        val sleep = s.sleep as? Sleep.At ?: return
        val left = sleep.whenMs - now()
        // The last seconds get quieter, so one is not woken by the silence.
        if (left > 0) { engine?.volume(if (left < FADE_MS) left.toFloat() / FADE_MS else 1f); return }
        set(s.copy(sleep = null))
        pause()
        engine?.volume(1f)
        say("The sleep timer stopped it", null)
    }

    // ---- what the pages may do

    /** Plays an item from its place, or from a moment of it. The one in the player goes on. */
    fun play(id: String, atMs: Long? = null) {
        if (s.item?.id == id) {
            stays()
            if (atMs != null) seek(atMs)
            if (!s.playing) goOn()
            return
        }
        scope.launch { open(id, play = true, atMs = atMs) }
    }

    /** What is in the player was pressed: another one that is on its way is not wanted any more. */
    private fun stays() { if (s.opening != null) set(s.copy(opening = null)) }

    fun toggle() {
        if (s.item == null) return
        // (Held back by a call, its button says Play: a press asks for the sound again.)
        if (s.playing && s.held) { stays(); engine?.play(); return }
        if (s.playing) pause() else goOn()
    }

    fun pause() {
        if (!s.playing) return
        resumeWhenBack = false
        stopHere()
        engine?.pause()
    }

    /** By hand, to a moment of the whole. */
    fun seek(ms: Long) {
        if (s.item == null) return
        hands++
        goTo(ms.coerceAtLeast(0))
        floor = at
        if (!s.playing) pausedAt = now()
        tellPlace(if (s.playing) PLAYING else PAUSED)
    }

    fun skip(by: Long) { look0(); seek(at + by) }

    /** To the chapter before or after; before its first seconds are over, to the one before. */
    fun chapter(by: Int) {
        val all = s.item?.chapters ?: return
        look0()
        val here = chapterIn(s.item, at)
        val to = if (by > 0) here + 1 else if (at - (all.getOrNull(here)?.startMs ?: 0) > 3000) here else here - 1
        all.getOrNull(to)?.let { seek(it.startMs) }
    }

    /** The speed that waits for another press, with the show and the profile it is for: both may be others by the time it goes. */
    private class Chosen(val about: String, val profile: String, val speed: Float, val waits: Job)
    private var choosing: Chosen? = null
    private var speedSent: Job? = null

    /** The last speed of each show (and profile) that the server has not answered for yet, waiting or on its way. */
    private val unsaved = HashMap<Pair<String?, String>, Chosen>()

    /**
     * An item as the server answered, with the speed chosen here where the answer may not know of it yet. [were]: what was
     * unsaved as the item was asked for (saved since, the answer can be from before). So nothing waits for a slow line, and no
     * old speed comes back by it.
     */
    private fun ListenItemPage.asChosen(whose: String?, were: Map<Pair<String?, String>, Chosen>): ListenItemPage {
        val c = unsaved[whose to about] ?: were[whose to about] ?: return this
        return copy(choices = choices.copy(speed = c.speed))
    }

    /** Sends the speed that waits, now, after those before it. */
    private fun sendSpeed() {
        val c = choosing ?: return
        choosing = null
        c.waits.cancel()
        if (profile() == null) { unsaved.remove(c.profile to c.about, c); return } // (signed out: there is nobody to save it for)
        val before = speedSent
        speedSent = scope.launch {
            before?.join()
            try {
                calls().choose(c.about, ListenChange(speed = c.speed), c.profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("The speed wasn't saved. ${errorWords(e).text}", null)
            } finally {
                unsaved.remove(c.profile to c.about, c)
            }
        }
    }

    /** Waits until the speed chosen here is saved: for a page about to change what else is chosen for the show, whose answer names them all. */
    suspend fun speedSaved() { sendSpeed(); speedSent?.join() }

    /** How fast this show or book is heard, from now on and on every device of the profile. */
    fun setSpeed(speed: Float) {
        val v = stepped(speed)
        val item = s.item ?: return
        if (v == s.speed) return
        set(s.copy(speed = v, item = item.copy(choices = item.choices.copy(speed = v))))
        engine?.speed(v)
        keepLast()
        val mine = profile() ?: return
        choosing?.let { if (it.about != item.about || it.profile != mine) sendSpeed() else it.waits.cancel() }
        choosing = Chosen(item.about, mine, v, scope.launch { delay(SPEED_WAIT_MS); sendSpeed() }).also { unsaved[mine to item.about] = it }
    }

    /** How a show or a book is heard was changed on its page: what is in the player of it follows. */
    fun chosen(about: String, choices: ListenChoices) {
        val item = s.item?.takeIf { it.about == about } ?: return
        set(s.copy(item = item.copy(choices = choices), speed = choices.speed.takeIf { it > 0 } ?: usualSpeed()))
        engine?.speed(s.speed)
    }

    fun silenceChosen() { engine?.skipSilence(skipSilence()) }

    fun setSleep(sleep: Sleep?) {
        set(s.copy(sleep = sleep))
        if (sleep !is Sleep.At) engine?.volume(1f)
    }

    /** [minutes] from now; what is left of it, [sleepLeftMs]. */
    fun sleepIn(minutes: Int) = setSleep(Sleep.At(now() + minutes * 60_000L))
    fun sleepLeftMs(): Long? = (s.sleep as? Sleep.At)?.let { (it.whenMs - now()).coerceAtLeast(0) }

    fun dismissError() {
        resumeWhenBack = false
        set(s.copy(error = null))
    }

    /** Stops and puts the player away; what was heard of it stays. Answers how to take that back. */
    fun close(): () -> Unit {
        val item = s.item ?: return {}
        look0()
        val (ms, mine) = at to profile()
        if (!over()) tellPlace(STOPPED)
        empty()
        places.last = null
        changed()
        return {
            if (s.item == null && profile() == mine) {
                put(item, ms, play = false, floor = ms, pausedFor = 0)
                keepLast()
            }
        }
    }

    /** It was marked heard (or not begun) in a list: the player does not say otherwise afterwards. */
    fun marked(id: String) {
        places.drop(id)
        if (s.item?.id != id) return
        empty()
        places.last = null
    }

    /** Empties the player. */
    private fun empty() {
        turn++
        measuring = null
        resumeWhenBack = false
        broken = true
        asking = null
        engine?.empty()
        at = 0
        whole = 0
        set(ListenNow(speed = usualSpeed()))
    }

    /** What was in the player when the app last went, and where it is to stand. Null: nothing, or it was heard to its end (no bar for it). */
    private fun left(): KeptLast? {
        val was = places.last ?: return null
        val untold = places.of(was.item.id)
        val ms = untold?.takeIf { it.at >= was.at && !it.finished }?.positionMs ?: was.positionMs
        val of = was.item.lengthMs ?: 0
        if (was.item.place?.finished == true || ms <= 0 || of in 1..ms) return null
        return KeptLast(was.item, ms, maxOf(was.at, untold?.at ?: 0))
    }

    /** Puts that back, paused where it was. The server is not waited for: it is there at once. */
    fun restore() {
        if (s.item != null || s.opening != null) return
        val was = left() ?: return
        put(was.item, was.positionMs, play = false, floor = 0, pausedFor = (now() - was.at).coerceAtLeast(0))
    }

    /** Something can be gone on with: for a headset's Play with the app gone. (Yes means [restore] puts it there: a service started for a press and with nothing to play is ended by Android, and the app with it.) */
    fun resumable(): Boolean = s.item != null || left() != null

    /** Another profile, or nobody: what one was hearing is not the other's. */
    fun profileIs(profileId: String?) {
        if (profileId == owner) return
        owner = profileId
        if (s.item != null || s.opening != null) empty()
        if (profileId != null) restore()
    }
    private var owner: String? = null

    /** The app goes, or its service: the engine with it. What was open stays, paused where it was. */
    fun letGo() {
        if (s.playing) pause()
        look0()
        broken = true
        engine?.release()
        engine = null
    }

    companion object {
        const val BACK_MS = 10_000L
        const val AHEAD_MS = 30_000L
        val SPEEDS = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2f, 2.5f, 3f, 3.5f)
        const val SAY_EVERY_MS = 10_000L
        /** With the screen off nobody looks, and each word wakes the phone's radio. */
        const val SAY_EVERY_DARK_MS = 30_000L
        const val WRITE_EVERY_MS = 4_000L
        /** A pause as long as this: the place is asked for before it goes on, it may have moved on another device. */
        const val ASK_AFTER_MS = 30_000L
        /** Places nearer to each other than this are the same place. */
        const val SAME_PLACE_MS = 5_000L
        /** No sound for this long while it should play: looked into. */
        const val STALL_MS = 30_000L
        const val FADE_MS = 10_000L
        /** When to look again whether the server has measured it, each after the one before. */
        private val MEASURE_MS = listOf(1500L, 3000, 6000, 12_000, 25_000, 45_000, 60_000, 60_000, 60_000)
        /** Times it is loaded again by itself before the failure is said. */
        const val TRIES = 2
        const val KEPT_ASKS_MS = 2_500L
        /** A speed waits this long for another press: what one goes through on the way to it is not sent. */
        private const val SPEED_WAIT_MS = 600L
        private const val TICK_MS = 500L
        const val PLAYING = "playing"
        const val PAUSED = "paused"
        const val STOPPED = "stopped"

        /** A speed as it can be chosen: in steps of 0.05, between half and three and a half times. */
        fun stepped(v: Float): Float = (Math.round(v * 20) / 20f).coerceIn(0.5f, 3.5f)
    }
}

/**
 * How far back it begins after a pause of [ms]: the sentence one was in was lost. The
 * longer ago, the more of it.
 */
fun backAfter(ms: Long): Long = when {
    ms >= 24 * 3600_000L -> 30_000
    ms >= 3600_000L -> 15_000
    ms >= 60_000L -> 3_000
    ms >= 2_000L -> 800
    else -> 0
}

/** The chapter a moment is in; -1 where it has none. */
fun chapterIn(item: ListenItemPage?, ms: Long): Int = item?.chapters?.indexOfLast { it.startMs <= ms } ?: -1

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(8)
