package tv.roxy.tv.listen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import timber.log.Timber
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.errorWords
import tv.roxy.tv.music.writeWhole
import java.io.File

/** How a copy on the phone stands. */
enum class CopyState { Waiting, Fetching, Here, Failed }

/** An episode or a book kept on the phone: its page as it was (nobody's place in it), and how much of its sound is here. */
@Serializable
data class Copy(
    val page: ListenItemPage, val state: CopyState = CopyState.Waiting,
    /** Bytes here and bytes there are, as far as either is known. */
    val got: Long = 0, val of: Long = 0,
    /** Why it could not be fetched, in words. */
    val why: String? = null, val keptAt: Long = 0,
) {
    val part: Float? get() = if (of > 0) (got.toFloat() / of).coerceIn(0f, 1f) else null
}

/**
 * Episodes and books whose sound is on the phone: a flight, a train, the car. Fetched one
 * file at a time, from where it was cut off, and played without asking the server. They are
 * the phone's, whoever of the house kept them; where one is in them is each profile's own
 * ([ListenPlaces]).
 *
 * All of it on the main thread but the fetching itself.
 */
class ListenCopies(
    private val dir: File, private val scope: CoroutineScope,
    private val item: suspend (String) -> ListenItemPage,
    /** Brings a file's sound into the file, going on with what is there. */
    private val fetch: suspend (fileId: String, to: File, progress: (Long) -> Unit) -> Unit,
    private val fetchCover: suspend (key: String, to: File) -> Unit,
    /** Whether something may be fetched now: signed in, a network, and the Wi-Fi where only that is allowed. */
    private val mayFetch: () -> Boolean = { true },
    /** Fetching begins: what keeps the app up while it does. */
    private val onWork: () -> Unit = {},
    private val said: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) : ListenPlayer.Copies {
    private val _all = MutableStateFlow(read())
    /** Every one of them, in the order they were kept. */
    val all: StateFlow<Map<String, Copy>> = _all
    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working
    private var job: Job? = null
    /** Which fetching is going on: the end of one that was stopped says nothing of the one after it. */
    private var turn = 0

    private val index get() = File(dir, "kept.json")
    private fun soundOf(fileId: String) = File(dir, safe(fileId))
    private fun partOf(fileId: String) = File(dir, safe(fileId) + ".part")
    private fun coverOf(key: String) = File(dir, "cover-" + safe(key))

    private fun read(): Map<String, Copy> = runCatching {
        if (!index.isFile) emptyMap()
        else ListenPlaces.json.decodeFromString(ListSerializer(Copy.serializer()), index.readText())
            // (Cut off in the middle when the app went: it waits. Said to be here with a file gone: fetched again.)
            .map { c -> if (c.state == CopyState.Fetching || c.state == CopyState.Here && c.page.files.any { !soundOf(it.id).isFile }) c.copy(state = CopyState.Waiting) else c }
            .associateBy { it.page.id }
    }.onFailure { Timber.w(it, "listen: what is kept on the phone could not be read") }.getOrDefault(emptyMap())

    private fun put(all: Map<String, Copy>, write: Boolean = true) {
        _all.value = all
        if (write && !writeWhole(index, ListenPlaces.json.encodeToString(ListSerializer(Copy.serializer()), all.values.toList()))) said("This phone is full: what is kept on it couldn't be written down.")
    }

    private fun change(id: String, write: Boolean = true, what: (Copy) -> Copy) { _all.value[id]?.let { put(_all.value + (id to what(it)), write) } }

    /** Keeps the item [id] on the phone. False: its page could not be had, so there is nothing to keep. */
    suspend fun keep(id: String): Boolean {
        _all.value[id]?.let { if (it.state == CopyState.Failed) { change(id) { c -> c.copy(state = CopyState.Waiting, why = null) }; work() }; return true }
        val page = try {
            item(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            said("That couldn't be kept on this phone. ${errorWords(e).text}")
            return false
        }
        if (page.files.isEmpty()) { said("There's nothing to keep in it."); return false }
        put(_all.value + (id to Copy(page.copy(place = null), of = page.files.sumOf { it.size ?: 0 }, keptAt = now())))
        work()
        return true
    }

    fun remove(ids: Collection<String>) {
        val gone = ids.mapNotNull { _all.value[it] }
        if (gone.isEmpty()) return
        val wasFetched = gone.any { it.state == CopyState.Fetching }
        if (wasFetched) { job?.cancel(); job = null; turn++; _working.value = false }
        val left = _all.value - gone.map { it.page.id }.toSet()
        put(left)
        for (c in gone) for (f in c.page.files) { soundOf(f.id).delete(); partOf(f.id).delete(); File(partOf(f.id).path + ".etag").delete() }
        val covers = left.values.mapNotNull { it.page.image }.toSet()
        for (key in gone.mapNotNull { it.page.image }) if (key !in covers) coverOf(key).delete()
        if (wasFetched) work()
    }

    /** The server is back: what could not be fetched is tried again. */
    fun retry() {
        val failed = _all.value.filterValues { it.state == CopyState.Failed }.keys
        if (failed.isNotEmpty()) put(_all.value.mapValues { (id, c) -> if (id in failed) c.copy(state = CopyState.Waiting, why = null) else c })
        work()
    }

    /** Fetches what waits, one after the other, as long as it may. */
    fun work() {
        if (job?.isActive == true || !mayFetch() || _all.value.values.none { it.state == CopyState.Waiting }) return
        _working.value = true
        onWork()
        val mine = ++turn
        job = scope.launch {
            try {
                while (mayFetch()) { one(_all.value.values.firstOrNull { it.state == CopyState.Waiting }?.page?.id ?: break) }
            } finally {
                if (mine == turn) _working.value = false
            }
        }
    }

    private suspend fun one(id: String) {
        change(id, write = false) { it.copy(state = CopyState.Fetching, why = null) }
        val page = _all.value[id]?.page ?: return
        try {
            dir.mkdirs()
            page.image?.let { key -> if (!coverOf(key).isFile) runCatching { val to = File(coverOf(key).path + ".part"); fetchCover(key, to); to.renameTo(coverOf(key)) }.onFailure { if (it is CancellationException) throw it } }
            var before = 0L
            var shown = 0L
            for (f in page.files) {
                val done = soundOf(f.id)
                if (!done.isFile) {
                    val part = partOf(f.id)
                    fetch(f.id, part) { got ->
                        // (Said about every half megabyte: each word draws the rows again.)
                        val now = before + got
                        if (now - shown >= 512 * 1024 || now < shown) { shown = now; scope.launch { change(id, write = false) { it.copy(got = now, of = maxOf(it.of, now)) } } }
                    }
                    if (!part.renameTo(done)) throw java.io.IOException("the copy could not be put in its place")
                }
                before += done.length()
            }
            // Its length and its chapters as the server measured them from the copy it just sent, where it had not before.
            val now = if (page.measured) page else runCatching { item(id).copy(place = null) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(page)
            change(id) { it.copy(page = if (now.files.map { f -> f.id } == page.files.map { f -> f.id }) now else page, state = CopyState.Here, got = before, of = before) }
        } catch (e: CancellationException) {
            change(id, write = false) { it.copy(state = CopyState.Waiting) }
            throw e
        } catch (e: Exception) {
            Timber.i("listen: a copy could not be fetched (%s)", e.message)
            // (No network any more: it waits for one. Else it is said, and tried again when the server is back.)
            if (!mayFetch()) change(id) { it.copy(state = CopyState.Waiting) }
            else change(id) { it.copy(state = CopyState.Failed, why = if (e is tv.roxy.tv.music.Refused) "Its server doesn't hand it over." else errorWords(e).text) }
        }
    }

    // ---- what is here

    override fun page(id: String): ListenItemPage? = _all.value[id]?.takeIf { it.state == CopyState.Here }?.page
    override fun file(fileId: String): String? = soundOf(fileId).takeIf { it.isFile }?.let { android.net.Uri.fromFile(it).toString() }
    fun cover(key: String?): File? = key?.let(::coverOf)?.takeIf { it.isFile }

    /** What they all take of the phone. */
    val bytes: Long get() = _all.value.values.sumOf { it.got }

    companion object {
        /** An id as a file's name: the server's are letters, digits and dots, and nothing else gets through. */
        fun safe(id: String): String = id.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == '.') it else '_' }.joinToString("").trimStart('.').ifEmpty { "_" }
    }
}
