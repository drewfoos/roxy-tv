package tv.roxy.tv.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The listening half of Roxy Server's API (docs/api/listen.md): podcasts and audiobooks.
 * An episode and a book are one kind of thing here, an item: each has one place, kept by
 * the profile in milliseconds. Reached as [RoxyApi.listen]; every call goes through that
 * client, so it carries the same sign-in and profile and fails with the same errors.
 *
 * Fields the server leaves out are null or empty here. A server from before podcasts
 * answers these addresses with 404 (see ListenSide.there).
 */
class ListenApi(private val api: RoxyApi) : ListenCalls {
    override suspend fun home(): ListenHome = api.read("/v1/listen", ListenHome.serializer())

    override suspend fun find(q: String): ListenFound = api.read("/v1/listen/find" + query("q" to q.trim().ifEmpty { null }), ListenFound.serializer())

    override suspend fun addShow(url: String, follow: Boolean): String =
        api.send("POST", "/v1/listen/shows", buildJsonObject { put("url", JsonPrimitive(url)); put("follow", JsonPrimitive(follow)) }.toString(), MadeId.serializer())!!.id

    override suspend fun show(id: String): ListenShowPage = api.read("/v1/listen/shows/" + id.inPath(), ListenShowPage.serializer())

    override suspend fun episodes(showId: String, a: EpisodesAsked): ListenEpisodes = api.read(
        "/v1/listen/shows/" + showId.inPath() + "/episodes" +
            query("offset" to a.offset.takeIf { it > 0 }, "limit" to a.limit, "q" to a.q.trim().ifEmpty { null }, "order" to a.order, "unfinished" to if (a.unfinished) "1" else null),
        ListenEpisodes.serializer(),
    )

    override suspend fun refresh(showId: String, now: Boolean): ListenShow =
        api.send("POST", "/v1/listen/shows/" + showId.inPath() + "/refresh" + if (now) "?now=1" else "", null, ShowAlone.serializer())!!.show

    override suspend fun follow(showId: String, on: Boolean) {
        api.send<Unit>(if (on) "PUT" else "DELETE", "/v1/listen/shows/" + showId.inPath() + "/follow", null, null)
    }

    override suspend fun addBook(ref: String): String = api.send("POST", "/v1/listen/books", buildJsonObject { put("ref", JsonPrimitive(ref)) }.toString(), MadeId.serializer())!!.id

    override suspend fun removeBook(id: String) { api.send<Unit>("DELETE", "/v1/listen/books/" + id.inPath(), null, null) }

    override suspend fun item(id: String): ListenItemPage = api.read("/v1/listen/items/" + id.inPath(), ListenItemPage.serializer())

    override suspend fun place(id: String, p: PlaceSaid, profileId: String): ListenPlace =
        api.send("PUT", "/v1/listen/items/" + id.inPath() + "/place", p.asJson(), ListenPlace.serializer(), profileId)!!

    override suspend fun forget(id: String) { api.send<Unit>("DELETE", "/v1/listen/items/" + id.inPath() + "/place", null, null) }

    override suspend fun setNext(ids: List<String>): List<ListenItem> =
        api.send("PUT", "/v1/listen/next", buildJsonObject { put("ids", JsonArray(ids.map { JsonPrimitive(it) })) }.toString(), NextLine.serializer())!!.next

    override suspend fun addNext(id: String, first: Boolean): List<ListenItem> =
        api.send("POST", "/v1/listen/next", buildJsonObject { put("id", JsonPrimitive(id)); put("first", JsonPrimitive(first)) }.toString(), NextLine.serializer())!!.next

    override suspend fun removeNext(id: String): List<ListenItem> = api.send("DELETE", "/v1/listen/next/" + id.inPath(), null, NextLine.serializer())!!.next

    /** Changes only what [what] names, and answers with all of them. [about]: a show's id, or a book's. */
    override suspend fun choose(about: String, what: ListenChange, profileId: String?): ListenChoices = api.send("PATCH", "/v1/listen/choices/" + about.inPath(), what.asJson(), ListenChoices.serializer(), profileId)!!

    override suspend fun readList(file: ByteArray): List<ListedShow> = api.sendFile("/v1/listen/import", file, ListedShows.serializer()).shows

    override fun fileUrl(fileId: String): String = api.baseUrl + "/v1/listen/files/" + fileId.inPath()

    /** A cover, at the smallest width the server makes that covers [widthPx]. */
    fun artUrl(key: String, widthPx: Int): String = api.baseUrl + "/v1/listen/art/" + key.inPath() + "?w=" + serverWidth(widthPx)
}

/** What the listening side asks the server, for tests to answer in its place. */
interface ListenCalls {
    suspend fun home(): ListenHome
    suspend fun find(q: String): ListenFound
    suspend fun addShow(url: String, follow: Boolean = true): String
    suspend fun show(id: String): ListenShowPage
    suspend fun episodes(showId: String, a: EpisodesAsked): ListenEpisodes
    suspend fun refresh(showId: String, now: Boolean): ListenShow
    suspend fun follow(showId: String, on: Boolean)
    suspend fun addBook(ref: String): String
    suspend fun removeBook(id: String)
    suspend fun item(id: String): ListenItemPage
    suspend fun place(id: String, p: PlaceSaid, profileId: String): ListenPlace
    suspend fun forget(id: String)
    suspend fun setNext(ids: List<String>): List<ListenItem>
    suspend fun addNext(id: String, first: Boolean): List<ListenItem>
    suspend fun removeNext(id: String): List<ListenItem>
    /** [profileId]: the profile it is for; null: the one in use. */
    suspend fun choose(about: String, what: ListenChange, profileId: String? = null): ListenChoices
    /** The podcasts another app's file (OPML) lists. Nothing is added by it. */
    suspend fun readList(file: ByteArray): List<ListedShow>
    fun fileUrl(fileId: String): String
}

private fun String.inPath(): String = java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")

@Serializable private data class MadeId(val id: String)
@Serializable private data class ShowAlone(val show: ListenShow)
@Serializable private data class ListedShows(val shows: List<ListedShow> = emptyList())
@Serializable private data class NextLine(val next: List<ListenItem> = emptyList())

/** [heardAt]: an instant, ISO 8601, by the server's clock. */
@Serializable data class ListenPlace(val positionMs: Long = 0, val ofMs: Long? = null, val finished: Boolean = false, val heardAt: String = "")

/** An episode ("episode") or a book ("book"). */
@Serializable
data class ListenItem(
    val id: String,
    val kind: String = "episode",
    val title: String = "",
    val showId: String? = null,
    val showTitle: String? = null,
    val author: String? = null,
    val reader: String? = null,
    val series: String? = null,
    val seriesPart: String? = null,
    val year: Int? = null,
    val language: String? = null,
    val image: String? = null,
    val publishedAt: String? = null,
    val addedAt: String? = null,
    val season: Int? = null,
    val number: String? = null,
    /** "trailer" or "bonus". */
    val part: String? = null,
    /** The file's own once [measured]; what the podcast says of it before that. */
    val lengthMs: Long? = null,
    val measured: Boolean = false,
    val place: ListenPlace? = null,
) {
    val isBook: Boolean get() = kind == "book"
}

/** A piece of a note's line. [atMs]: a time written in the notes ("12:34"), to go to by a press. */
@Serializable data class ListenSpan(val text: String = "", val href: String? = null, val atMs: Long? = null, val bold: Boolean = false)

/** [kind]: "p", "h" or "li". */
@Serializable data class ListenBlock(val kind: String = "p", val spans: List<ListenSpan> = emptyList())

/** How a profile hears a show or a book; what it has not chosen is 0 or false. */
@Serializable data class ListenChoices(val speed: Float = 0f, val skipStartMs: Long = 0, val skipEndMs: Long = 0, val oldestFirst: Boolean? = null)

/** A podcast as another app's file names it. */
@Serializable data class ListedShow(val title: String = "", val url: String = "")

/** What to change of [ListenChoices]; what is null stays as it is. */
data class ListenChange(val speed: Float? = null, val skipStartMs: Long? = null, val skipEndMs: Long? = null, val oldestFirst: Boolean? = null) {
    fun asJson(): String = buildJsonObject {
        fun put(name: String, value: JsonElement?) { if (value != null) this.put(name, value) }
        // (As it is said, not as a float is: 1.1, not 1.100000023841858.)
        put("speed", speed?.let { JsonPrimitive(it.toString().toBigDecimal()) })
        put("skipStartMs", skipStartMs?.let(::JsonPrimitive)); put("skipEndMs", skipEndMs?.let(::JsonPrimitive)); put("oldestFirst", oldestFirst?.let(::JsonPrimitive))
    }.toString()

    /** [c] as it will be: what a page shows before the server has answered. */
    fun on(c: ListenChoices) = ListenChoices(speed ?: c.speed, skipStartMs ?: c.skipStartMs, skipEndMs ?: c.skipEndMs, oldestFirst ?: c.oldestFirst)
}

/** One of an item's files; [startMs]: where it begins in the whole. */
@Serializable data class ListenFile(val id: String, val startMs: Long = 0, val lengthMs: Long? = null, val type: String? = null, val size: Long? = null)

@Serializable data class ListenChapter(val startMs: Long = 0, val title: String = "")

/** An item as its page and the player have it: all of [ListenItem], and what is in it. */
@Serializable
data class ListenItemPage(
    val id: String,
    val kind: String = "episode",
    val title: String = "",
    val showId: String? = null,
    val showTitle: String? = null,
    val author: String? = null,
    val reader: String? = null,
    val series: String? = null,
    val seriesPart: String? = null,
    val year: Int? = null,
    val language: String? = null,
    val image: String? = null,
    val publishedAt: String? = null,
    val addedAt: String? = null,
    val season: Int? = null,
    val number: String? = null,
    val part: String? = null,
    val lengthMs: Long? = null,
    val measured: Boolean = false,
    val place: ListenPlace? = null,
    val link: String? = null,
    /** A book that was taken in from the free ones, and can be taken out again. */
    val free: Boolean = false,
    val files: List<ListenFile> = emptyList(),
    val chapters: List<ListenChapter> = emptyList(),
    val notes: List<ListenBlock> = emptyList(),
    val choices: ListenChoices = ListenChoices(),
) {
    val item: ListenItem by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ListenItem(id, kind, title, showId, showTitle, author, reader, series, seriesPart, year, language, image, publishedAt, addedAt, season, number, part, lengthMs, measured, place)
    }
    val isBook: Boolean get() = kind == "book"

    /** What its choices are kept under: the show of an episode, the book itself. */
    val about: String get() = showId ?: id
}

/** [trouble]: why its feed could not be read the last time ("gone", "missing", "locked", "no_feed", "too_large", "away"). */
@Serializable
data class ListenShow(
    val id: String,
    val title: String = "",
    val author: String? = null,
    val link: String? = null,
    val language: String? = null,
    val image: String? = null,
    /** It is heard from its beginning. */
    val serial: Boolean = false,
    val episodes: Int = 0,
    val latestAt: String? = null,
    val following: Boolean = false,
    val new: Int = 0,
    val trouble: String? = null,
    val readAt: String? = null,
)

@Serializable data class ListenShowPage(val show: ListenShow, val about: List<ListenBlock> = emptyList(), val choices: ListenChoices = ListenChoices())

@Serializable
data class ListenHome(
    val `continue`: List<ListenItem> = emptyList(),
    val next: List<ListenItem> = emptyList(),
    val new: List<ListenItem> = emptyList(),
    val shows: List<ListenShow> = emptyList(),
    val books: List<ListenItem> = emptyList(),
) {
    val empty: Boolean get() = `continue`.isEmpty() && next.isEmpty() && new.isEmpty() && shows.isEmpty() && books.isEmpty()
}

@Serializable data class ListenEpisodes(val episodes: List<ListenItem> = emptyList(), val total: Int = 0)

data class EpisodesAsked(val offset: Int = 0, val limit: Int = 50, val q: String = "", /** "oldest" or "newest". */ val order: String = "newest", val unfinished: Boolean = false)

@Serializable
data class FoundShow(
    val title: String = "", val author: String? = null, val image: String? = null, val genre: String? = null, val episodes: Int? = null, val latestAt: String? = null,
    val feed: String = "", /** The show's own id, where it is here already. */ val showId: String? = null,
)

@Serializable
data class FoundBook(
    val title: String = "", val author: String? = null, val image: String? = null, val lengthMs: Long? = null, val language: String? = null,
    val ref: String = "", val bookId: String? = null,
)

/** [showsError], [booksError]: the place asked did not answer, in words. */
@Serializable data class ListenFound(val shows: List<FoundShow> = emptyList(), val books: List<FoundBook> = emptyList(), val showsError: String? = null, val booksError: String? = null)

/** Where the listener is, told to the server. [agoMs]: how long ago that was (a phone that was away); [state]: "playing", "paused" or "stopped". */
data class PlaceSaid(val positionMs: Long, val ofMs: Long? = null, val finished: Boolean? = null, val agoMs: Long? = null, val state: String? = null) {
    fun asJson(): String = buildJsonObject {
        put("positionMs", JsonPrimitive(positionMs))
        ofMs?.takeIf { it > 0 }?.let { put("ofMs", JsonPrimitive(it)) }
        finished?.let { put("finished", JsonPrimitive(it)) }
        agoMs?.takeIf { it > 0 }?.let { put("agoMs", JsonPrimitive(it)) }
        state?.let { put("state", JsonPrimitive(it)) }
    }.toString()
}
