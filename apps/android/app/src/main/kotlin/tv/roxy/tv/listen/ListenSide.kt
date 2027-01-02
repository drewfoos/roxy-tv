package tv.roxy.tv.listen

import android.content.Context
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.ListenShowPage
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.errorWords
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.ServerStatus
import tv.roxy.tv.music.fetchCoverInto
import tv.roxy.tv.music.fetchSong
import tv.roxy.tv.music.songHttp
import tv.roxy.tv.music.writeWhole
import java.io.File

/** What the listening side says in passing: words, and something to press or nothing. */
class ListenSaid(val words: String, val action: Pair<String, () -> Unit>? = null)

/**
 * What the listening side holds for the whole app (RoxyApp.listen): the player, the places
 * the server does not know yet, the copies on the phone, and the last answers, so a page
 * come back to is drawn at once and corrected when the server has answered.
 */
@OptIn(UnstableApi::class)
class ListenSide(private val context: Context, private val api: RoxyApi, private val prefs: Prefs, private val server: ServerStatus, private val scope: CoroutineScope, private val unmetered: () -> Boolean) {
    private val profile: () -> String? = { prefs.session.value.profileId }

    val places = ListenPlaces(
        context.getSharedPreferences("roxy-listen", Context.MODE_PRIVATE), context.getSharedPreferences("roxy-listen-last", Context.MODE_PRIVATE), profile,
        tell = { id, said, mine -> api.listen.place(id, said, mine) },
    )

    /** What is said in passing, to whoever shows it (the phone's shell); dropped while nobody does. */
    var hearer: ((ListenSaid) -> Unit)? = null
    private fun say(words: String, action: Pair<String, () -> Unit>? = null) { hearer?.invoke(ListenSaid(words, action)) }

    private val _version = MutableStateFlow(0)
    /** Another number: something the lists show has changed (a place, what is next), and they are to be read again. */
    val version: StateFlow<Int> = _version
    fun changed() { _version.value++ }

    val copies = ListenCopies(
        File(context.filesDir, "listen-kept"), scope,
        item = { api.listen.item(it) },
        // (Its name says nothing of the rest: what the server sends with its table in front is another validator, and begins anew: fetchSong.)
        fetch = { id, to, progress -> fetchSong(api.http, api.listen.fileUrl(id) + "?download=1&seek=frames", to, progress) },
        fetchCover = { key, to -> fetchCoverInto(api.http, api.listen.artUrl(key, KEPT_COVER_PX), to) },
        mayFetch = { prefs.session.value.isLoggedIn && server.hasNetwork.value && (!prefs.downloadsWifiOnly.value || unmetered()) },
        onWork = { ListenKeptService.start(context) },
        said = { say(it) },
    )

    /** What sounds in place of the device's own player, for tests. */
    internal var engineInTests: (() -> ListenEngine)? = null
    private val power = context.getSystemService(PowerManager::class.java)
    private var bound: ListenableFuture<MediaController>? = null

    val player = ListenPlayer(
        scope, { api.listen }, places, profile,
        makeEngine = { engineInTests?.invoke() ?: ExoListenEngine(context, OneFileSource.Factory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(songHttp(api.http))))) },
        copies = copies, look = server::look, online = { server.online.value }, hasNetwork = { server.hasNetwork.value },
        whyNot = ::whyNot, usualSpeed = { prefs.listenSpeed.value }, skipSilence = { prefs.listenSkipSilence.value },
        lineKnown = { line.value }, say = ::say, changed = ::changed, begins = ::begins,
        sayEvery = { if (power?.isInteractive == false) ListenPlayer.SAY_EVERY_DARK_MS else ListenPlayer.SAY_EVERY_MS },
    )

    private suspend fun whyNot(fileId: String): Throwable? = withContext(Dispatchers.IO) {
        api.http.newCall(okhttp3.Request.Builder().url(api.listen.fileUrl(fileId)).head().build()).execute().use { r -> if (r.isSuccessful) null else api.refusal(r.code, "", r.headers) }
    }

    /** It begins to sound: its service is bound (it comes to the front by itself), and the music gives way. */
    private fun begins() {
        scope.launch { prefs.setLastSound("listen") }
        if (bound == null && !tv.roxy.tv.RoxyApp.underUnitTest()) bound = ListenService.bind(context).also { b -> b.addListener({ runCatching { b.get() }.onFailure { Timber.w(it, "listen: the service could not be bound"); bound = null } }, context.mainExecutor) }
    }

    /** The player was emptied: its notification and its service go. */
    private fun ends() { bound?.let(MediaController::releaseFuture); bound = null }

    internal fun serviceGone() { player.letGo(); bound = null }

    fun serverBack() {
        player.serverBack()
        copies.retry()
        changed()
    }

    // ---- the last answers

    /** An answer as it was, for the profile it was given to. */
    inner class Last<T> {
        private val all = object : LinkedHashMap<String, T>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > 30
        }
        private fun mine(id: String) = (profile() ?: "-") + ":" + id
        operator fun get(id: String): T? = all[mine(id)]
        operator fun set(id: String, what: T) { all[mine(id)] = what }
        fun remove(id: String) { all.remove(mine(id)) }
    }

    val homes = Last<ListenHome>()

    private val _line = MutableStateFlow<List<ListenItem>>(emptyList())
    /** What is next in line, as it was known last. */
    val line: StateFlow<List<ListenItem>> = _line
    private fun homeIs(home: ListenHome) {
        homes[""] = home
        if (_line.value != home.next) _line.value = home.next
    }
    val shows = Last<ListenShowPage>()
    val items = Last<ListenItemPage>()

    /** What was found for the words typed ("": what is heard most): asked for again after a while, not at every look. */
    val found = Last<tv.roxy.tv.api.ListenFound>()
    private val foundAt = HashMap<String, Long>()
    fun foundNow(q: String) { foundAt[q] = System.currentTimeMillis() }
    /** (A place out there that did not answer is asked again.) */
    fun foundFresh(q: String): Boolean = found[q]?.let { it.showsError == null && it.booksError == null } == true && System.currentTimeMillis() - (foundAt[q] ?: 0) in 0 until FOUND_FRESH_MS

    private val lists = Last<Episodes>()
    /** The episodes of the podcast [showId] as its page shows them, kept for when it is come back to. */
    fun episodesOf(showId: String): Episodes = lists[showId] ?: Episodes(scope) { api.listen.episodes(showId, it) }.also { lists[showId] = it }

    /** Podcasts that were only looked at: the server's id for them, by their feed. */
    private val looked = HashMap<String, String>()
    fun shown(feed: String): String? = looked[feed]
    fun isShown(feed: String, id: String) { looked[feed] = id }

    private fun homeFile() = File(File(context.filesDir, "listen-last"), ListenCopies.safe(profile() ?: "-") + ".json")

    /** The Home as it was when it was last read, from the phone: with the server away there is still a page. */
    fun homeKept(): ListenHome? = homes[""] ?: runCatching { homeFile().takeIf { it.isFile }?.let { ListenPlaces.json.decodeFromString(ListenHome.serializer(), it.readText()) } }.getOrNull()?.also(::homeIs)

    /** Whether this server has podcasts and audiobooks at all. A failure to ask is thrown: it says nothing either way. */
    suspend fun there(): Boolean = try {
        readHome()
        true
    } catch (e: tv.roxy.tv.api.ApiException) {
        if (e.code == 404) false else throw e
    }

    suspend fun readHome(): ListenHome {
        // (What this phone has not told yet goes first, or the page would show the older places.)
        places.tellUnsent()
        val home = api.listen.home()
        seenHome(home)
        return home
    }

    fun seenHome(home: ListenHome) {
        if (homes[""] == home) return
        homeIs(home)
        for (i in home.`continue` + home.next + home.new + home.books) places.learn(i)
        val to = homeFile()
        scope.launch(Dispatchers.IO) { writeWhole(to, ListenPlaces.json.encodeToString(ListenHome.serializer(), home), sync = false) }
    }

    /** [item] with the place this phone knows of, where that is a later one than the server had said. */
    fun asKnown(item: ListenItem): ListenItem {
        val p = places.known(item.id)?.takeIf { !it.told || item.place != null } ?: return item
        return if (p.at > instantMs(item.place?.heardAt)) item.copy(place = p.asPlace()) else item
    }

    /** Where one is in [item] as far as this phone knows, of a copy that says nothing of it itself. */
    fun asKnownHere(item: ListenItem): ListenPlace? = places.known(item.id)?.asPlace()

    // ---- what the pages do

    /** Runs [what]; a failure is said as "[failed]. Why." and answers false. */
    suspend fun tried(failed: String, what: suspend () -> Unit): Boolean = try {
        what()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        say("$failed ${errorWords(e).text}")
        false
    }

    private fun lineIs(next: List<ListenItem>) {
        homeKept()?.let { seenHome(it.copy(next = next)) } ?: run { _line.value = next }
        changed()
    }

    fun addNext(item: ListenItem, first: Boolean) {
        scope.launch {
            if (!tried("That wasn't put in line.") { lineIs(api.listen.addNext(item.id, first)) }) return@launch
            say(if (first) "Plays next" else "Added to Up Next", "Undo" to { removeNext(item, quiet = true) })
        }
    }

    fun removeNext(item: ListenItem, quiet: Boolean = false) {
        val was = homes[""]?.next.orEmpty()
        scope.launch {
            if (!tried("That's still in Up Next.") { lineIs(api.listen.removeNext(item.id)) }) return@launch
            if (!quiet) say("Taken out of Up Next", "Undo" to { setNext(was.map { it.id }) })
        }
    }

    /** The line in this order. What it was is shown again when the server did not take it. */
    fun setNext(ids: List<String>) {
        val was = homes[""]
        val byId = was?.next.orEmpty().associateBy { it.id }
        if (was != null && ids.all { it in byId }) homeIs(was.copy(next = ids.mapNotNull { byId[it] }))
        scope.launch {
            if (tried("The order wasn't saved.") { lineIs(api.listen.setNext(ids)) }) return@launch
            if (was != null) homeIs(was)
        }
    }

    /** [item] was heard, or is not begun. */
    fun mark(item: ListenItem, heard: Boolean) {
        scope.launch {
            val ok = tried(if (heard) "That wasn't marked as played." else "That wasn't marked as not played.") {
                val mine = profile() ?: return@tried
                if (heard) api.listen.place(item.id, tv.roxy.tv.api.PlaceSaid(item.lengthMs ?: 0, item.lengthMs, finished = true), mine) else api.listen.forget(item.id)
            }
            if (!ok) return@launch
            player.marked(item.id)
            changed()
            if (heard) say("Marked as played", "Undo" to { unmark(item) })
        }
    }

    /** Takes a mark back: its place is what it was. */
    private fun unmark(item: ListenItem) {
        scope.launch {
            val p = item.place
            tried("That's still marked as played.") {
                val mine = profile() ?: return@tried
                if (p == null || p.positionMs <= 0) api.listen.forget(item.id) else api.listen.place(item.id, tv.roxy.tv.api.PlaceSaid(p.positionMs, p.ofMs, finished = p.finished), mine)
            }
            places.drop(item.id)
            changed()
        }
    }

    fun keep(item: ListenItem) { scope.launch { if (copies.keep(item.id)) say(if (server.hasNetwork.value && (unmetered() || !prefs.downloadsWifiOnly.value)) "Downloading to this phone" else "Downloads when there is Wi-Fi") } }
    fun removeHeard(ids: List<String>) {
        copies.remove(ids)
        say(if (ids.size == 1) "Removed from this phone" else "Removed ${ids.size} from this phone")
    }
    fun unkeep(item: ListenItem) { copies.remove(listOf(item.id)); say("Removed from this phone", "Undo" to { keep(item) }) }

    /** Follows a podcast, or no longer. False: it stayed as it was, and that was said. */
    suspend fun follow(showId: String, title: String, on: Boolean): Boolean {
        if (!tried(if (on) "$title isn't followed." else "$title is still followed.") { api.listen.follow(showId, on) }) return false
        changed()
        say(if (on) "Following $title" else "No longer following $title", if (on) null else "Undo" to { scope.launch { follow(showId, title, true) } })
        return true
    }

    /** Follows a podcast that was found out there. What goes wrong is thrown. */
    suspend fun followFound(f: tv.roxy.tv.api.FoundShow) {
        val id = f.showId ?: shown(f.feed)
        if (id != null) api.listen.follow(id, true) else isShown(f.feed, api.listen.addShow(f.feed))
        changed()
        say("Following ${f.title}")
    }

    /** Takes a free book out of the library again. */
    suspend fun removeBook(book: ListenItem): Boolean {
        if (!tried("${book.title} is still here.") { api.listen.removeBook(book.id) }) return false
        player.marked(book.id)
        copies.remove(listOf(book.id))
        changed()
        say("Removed ${book.title}")
        return true
    }

    // ---- podcasts out of another app's file

    private val _bringing = MutableStateFlow<Bringing?>(null)
    val bringing: StateFlow<Bringing?> = _bringing
    private var bringJob: Job? = null

    /**
     * Follows the podcasts [file] lists, one after the other: how far it is can be seen, and
     * which could not be added, and why. Stopped, those that were added stay, and the same file
     * taken again goes over them without harm.
     */
    fun bring(read: suspend () -> ByteArray) {
        bringJob?.cancel()
        bringJob = scope.launch {
            _bringing.value = Bringing(now = "")
            try {
                val file = try { read() } catch (e: CancellationException) { throw e } catch (e: Exception) { _bringing.value = Bringing(error = "That file couldn't be opened."); return@launch }
                val all = api.listen.readList(file)
                if (all.isEmpty()) { _bringing.value = Bringing(error = "There are no podcasts in that file."); return@launch }
                val failed = ArrayList<Pair<String, String>>()
                for ((i, s) in all.withIndex()) {
                    _bringing.value = Bringing(i, all.size, s.title.ifEmpty { s.url }, failed.toList())
                    try {
                        api.listen.addShow(s.url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += s.title.ifEmpty { "One without a name" } to errorWords(e).text
                        // The server is away: every other one would fail the same way.
                        if (e !is tv.roxy.tv.api.ApiException) { for (rest in all.drop(i + 1)) failed += rest.title.ifEmpty { "One without a name" } to "Not tried."; break }
                    }
                }
                _bringing.value = Bringing(all.size, all.size, null, failed.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _bringing.value = Bringing(error = errorWords(e).text)
            } finally {
                changed()
            }
        }
    }

    /** Stops it, or puts what it had to say away. */
    fun bringingSeen() { bringJob?.cancel(); bringJob = null; _bringing.value = null }

    // (Last in the class: what it starts may run at once, and the lines below it would not have their values yet.)
    init {
        scope.launch { player.state.map { it.active }.distinctUntilChanged().drop(1).collect { if (!it) ends() } }
        scope.launch { prefs.session.map { it.profileId }.distinctUntilChanged().collect { _line.value = homes[""]?.next.orEmpty(); player.profileIs(it); if (it != null) copies.work() } }
        scope.launch { prefs.listenSkipSilence.drop(1).collect { player.silenceChosen() } }
        scope.launch { prefs.downloadsWifiOnly.drop(1).collect { if (!it) copies.work() } }
        scope.launch { server.hasNetwork.drop(1).collect { if (it) copies.work() } }
    }

    companion object {
        /** A kept cover's width: the player's own (one of the server's). */
        const val KEPT_COVER_PX = 640
        private const val FOUND_FRESH_MS = 30 * 60_000L
    }
}

/** Podcasts being brought over: [done] [of] so many, the one being added [now] (null: it is over), and those that could not be, with the reason. */
data class Bringing(val done: Int = 0, val of: Int = 0, val now: String? = null, val failed: List<Pair<String, String>> = emptyList(), val error: String? = null) {
    val over: Boolean get() = now == null
    val added: Int get() = done - failed.size
}

/** A place this phone knows, as the server would say it. */
fun KeptPlace.asPlace() = ListenPlace(positionMs, ofMs.takeIf { it > 0 }, finished, java.time.Instant.ofEpochMilli(at).toString())
