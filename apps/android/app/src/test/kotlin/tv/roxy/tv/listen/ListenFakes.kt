package tv.roxy.tv.listen

import kotlinx.coroutines.delay
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.EpisodesAsked
import tv.roxy.tv.api.FoundBook
import tv.roxy.tv.api.FoundShow
import tv.roxy.tv.api.ListedShow
import tv.roxy.tv.api.ListenCalls
import tv.roxy.tv.api.ListenChange
import tv.roxy.tv.api.ListenChapter
import tv.roxy.tv.api.ListenChoices
import tv.roxy.tv.api.ListenEpisodes
import tv.roxy.tv.api.ListenFile
import tv.roxy.tv.api.ListenFound
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.ListenShow
import tv.roxy.tv.api.ListenShowPage
import tv.roxy.tv.api.PlaceSaid
import java.io.IOException
import java.time.Instant

const val MIN = 60_000L

/** An engine without sound: its place moves on with the test's own clock while it plays. */
class FakeEngine(private val clock: () -> Long) : ListenEngine {
    override var told: ListenEngine.Told? = null
    var parts: List<SoundPart> = emptyList()
    var playing = false
    var loads = 0
    var volume = 1f
    var speed = 1f
    var released = false
    /** Nothing comes: it waits when it is asked to play. */
    var dry = false
    override var lengthMs = 0L
    private var at = 0L
    private var since = 0L

    override val positionMs: Long get() = if (playing && !dry) at + ((clock() - since) * speed).toLong() else at
    private fun settle() { at = positionMs; since = clock() }

    override fun load(parts: List<SoundPart>, atMs: Long) { loads++; playing = false; this.parts = parts; at = atMs; since = clock() }
    override fun play() {
        if (playing) return
        since = clock()
        playing = true
        if (dry) told?.waiting() else told?.sounding()
    }
    override fun pause() { settle(); playing = false }
    override fun seek(ms: Long) { at = ms; since = clock() }
    override fun empty() { settle(); playing = false; parts = emptyList(); at = 0 }
    override fun release() { released = true; playing = false }
    override fun speed(v: Float) { settle(); speed = v }
    override fun volume(v: Float) { volume = v }
    override fun skipSilence(on: Boolean) {}

    /** Something else took the sound. */
    fun takenAway() { pause(); told?.stopped() }
    fun fails() { settle(); playing = false; told?.failed(IOException("no more bytes")) }
    fun ends() { settle(); playing = false; told?.ended() }
}

/** A server with a few things to hear, that can be away. */
class FakeListen(private val clock: () -> Long = { 0L }) : ListenCalls {
    val items = LinkedHashMap<String, ListenItemPage>()
    var next: List<String> = emptyList()
    var away = false
    /** Every place it was told, in order. */
    val told = ArrayList<Pair<String, PlaceSaid>>()
    var refuses: ApiException? = null
    var answersAfter = 0L
    /** A choice is taken this long after it was sent; an item asked for meanwhile is answered as it was. */
    var choosesAfter = 0L
    val chosen = ArrayList<Pair<String, ListenChange>>()
    /** The profile each place and each choice was named for, in their order. */
    val toldFor = ArrayList<String>()
    val chosenFor = ArrayList<String?>()
    var asked = 0
    var home: ListenHome? = null
    var found = ListenFound()
    var shows = LinkedHashMap<String, ListenShowPage>()
    var episodesOf: (String, EpisodesAsked) -> ListenEpisodes = { _, _ -> ListenEpisodes() }
    val did = ArrayList<String>()

    private suspend fun answer() { if (answersAfter > 0) delay(answersAfter); if (away) throw IOException("no route to host") }

    fun place(id: String, ms: Long, agoMs: Long = 0, finished: Boolean = false) {
        items[id] = items.getValue(id).copy(place = ListenPlace(ms, finished = finished, heardAt = Instant.ofEpochMilli(clock() - agoMs).toString()))
    }

    override suspend fun home(): ListenHome { answer(); return home ?: ListenHome(next = next.mapNotNull { items[it]?.item }) }
    override suspend fun find(q: String): ListenFound { answer(); return found }
    override suspend fun addShow(url: String, follow: Boolean): String { answer(); did += "show $url"; return "s1" }
    override suspend fun show(id: String): ListenShowPage { answer(); return shows[id] ?: throw ApiException(404, "no such show") }
    override suspend fun episodes(showId: String, a: EpisodesAsked): ListenEpisodes { answer(); return episodesOf(showId, a) }
    override suspend fun refresh(showId: String, now: Boolean): ListenShow { answer(); return show(showId).show }
    override suspend fun follow(showId: String, on: Boolean) { answer(); did += "follow $showId $on" }
    override suspend fun addBook(ref: String): String { answer(); did += "book $ref"; return "b1" }
    override suspend fun removeBook(id: String) { answer(); did += "remove $id" }
    override suspend fun item(id: String): ListenItemPage { asked++; val as0 = items[id]; answer(); return as0 ?: throw ApiException(404, "no such episode or book") }
    override suspend fun place(id: String, p: PlaceSaid, profileId: String): ListenPlace {
        answer()
        refuses?.let { throw it }
        told += id to p
        toldFor += profileId
        val at = clock() - (p.agoMs ?: 0)
        val was = items[id]?.place
        // (A later word stays: the server's own rule.)
        if (was != null && instantMs(was.heardAt) > at) return was
        val now = ListenPlace(p.positionMs, p.ofMs, p.finished == true, Instant.ofEpochMilli(at).toString())
        items[id]?.let { items[id] = it.copy(place = now) }
        return now
    }
    override suspend fun forget(id: String) { answer(); did += "forget $id"; items[id]?.let { items[id] = it.copy(place = null) } }
    override suspend fun setNext(ids: List<String>): List<ListenItem> { answer(); next = ids; return home().next }
    override suspend fun addNext(id: String, first: Boolean): List<ListenItem> { answer(); next = if (first) listOf(id) + next else next + id; return home().next }
    override suspend fun removeNext(id: String): List<ListenItem> { answer(); next = next - id; return home().next }
    override suspend fun choose(about: String, what: ListenChange, profileId: String?): ListenChoices {
        answer()
        if (choosesAfter > 0) delay(choosesAfter)
        refuses?.let { throw it }
        chosen += about to what
        chosenFor += profileId
        for ((id, item) in items.entries.toList()) if (item.about == about) items[id] = item.copy(choices = what.on(item.choices))
        return items.values.firstOrNull { it.about == about }?.choices ?: what.on(ListenChoices())
    }
    override suspend fun readList(file: ByteArray): List<ListedShow> { answer(); return String(file).lines().filter { it.isNotBlank() }.map { ListedShow(it.substringBefore('='), it.substringAfter('=')) } }
    override fun fileUrl(fileId: String): String = "http://roxy.test/v1/listen/files/$fileId"
}

/** An hour's episode of the show s1, with three chapters. */
fun episode(id: String = "e1", lengthMs: Long = 60 * MIN, chapters: List<ListenChapter> = listOf(ListenChapter(0, "Hello"), ListenChapter(10 * MIN, "The middle"), ListenChapter(40 * MIN, "The end")), choices: ListenChoices = ListenChoices(), measured: Boolean = true) =
    ListenItemPage(id = id, kind = "episode", title = "Episode $id", showId = "s1", showTitle = "The Show", image = "pic1", publishedAt = "2026-12-30T08:00:00Z", lengthMs = lengthMs, measured = measured, files = listOf(ListenFile(id, 0, lengthMs, "audio/mpeg", 1000)), chapters = chapters, choices = choices)

/** A book of three files of twenty minutes. */
fun book(id: String = "b1") = ListenItemPage(
    id = id, kind = "book", title = "The Book", author = "A Writer", reader = "A Reader", lengthMs = 60 * MIN, measured = true,
    files = (0..2).map { ListenFile("$id.$it", it * 20 * MIN, 20 * MIN, "audio/mpeg") }, chapters = (0..2).map { ListenChapter(it * 20 * MIN, "Chapter ${it + 1}") },
)
