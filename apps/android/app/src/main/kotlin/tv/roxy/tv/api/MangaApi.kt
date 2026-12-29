package tv.roxy.tv.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The manga half of Roxy Server's API (docs/api/manga.md): what the library holds, how far
 * the caller's profile is in each volume and how it reads each series. Reached as
 * [RoxyApi.manga]; every call goes through that client, so it carries the same sign-in and
 * profile and fails with the same errors.
 *
 * Fields the server leaves out are null or empty here. A server from before manga answers
 * these addresses with 404 (see [MangaApi.hasAny]).
 */
class MangaApi(private val api: RoxyApi) : MangaCalls {
    override suspend fun home(): MangaHome = api.read("/v1/manga", MangaHome.serializer())

    /** The backs of every series' books, for the shelf. Asked for beside the home, which draws without it. */
    override suspend fun shelf(): List<ShelfSeries> = api.read("/v1/manga/shelf", ShelfList.serializer()).series

    override suspend fun series(id: String): MangaSeriesPage = api.read("/v1/manga/series/" + id.inPath(), MangaSeriesPage.serializer())

    override suspend fun volume(id: String): MangaVolumePage = api.read("/v1/manga/volumes/" + id.inPath(), MangaVolumePage.serializer())

    /** Changes only what [what] names, and answers with all of them. */
    override suspend fun choose(seriesId: String, what: MangaChange): MangaChoices =
        api.send("PATCH", "/v1/manga/series/" + seriesId.inPath() + "/choices", what.asJson(), MangaChoices.serializer())!!

    /** [readAt]: when the page was reached by this device's clock (an instant, ISO 8601): the server goes by it, so an old place never undoes a newer one. */
    override suspend fun progress(volumeId: String, page: Int, readAt: String, profileId: String) {
        val body = buildJsonObject { put("page", JsonPrimitive(page)); put("readAt", JsonPrimitive(readAt)) }
        api.send<Unit>("PUT", "/v1/manga/volumes/" + volumeId.inPath() + "/progress", body.toString(), null, profileId)
    }

    override suspend fun mark(volumeIds: List<String>, read: Boolean) {
        val body = buildJsonObject { put("volumes", JsonArray(volumeIds.map { JsonPrimitive(it) })); put("read", JsonPrimitive(read)) }
        api.send<Unit>("POST", "/v1/manga/read", body.toString(), null)
    }

    /**
     * Whether this server has any manga: what the app's manga side is offered for. A server
     * from before manga has none. A failure to ask is thrown: it says nothing either way.
     */
    suspend fun hasAny(): Boolean = try {
        home().series.isNotEmpty()
    } catch (e: ApiException) {
        if (e.code == 404) false else throw e
    }

    /** A cover or a banner, at the smallest width the server makes that covers [widthPx]. */
    fun artUrl(hash: String, widthPx: Int): String = api.baseUrl + "/v1/manga/art/" + hash.inPath() + "?w=" + serverWidth(widthPx)

    /** A sheet of [BACKS_A_SHEET] books' backs; [sharp]: twice as fine, for a dense screen. */
    fun backsUrl(name: String, sharp: Boolean): String = api.baseUrl + "/v1/manga/backs/" + name.inPath() + if (sharp) "?x=2" else ""

    /** A page of a volume: as it is in its file, or [width] wide when that is over 0. [version]: the volume's, so a replaced file's pages are asked for again. */
    override fun pageUrl(volumeId: String, page: Int, version: String, width: Int): String =
        api.baseUrl + "/v1/manga/volumes/" + volumeId.inPath() + "/pages/" + page + query("v" to version, "w" to width.takeIf { it > 0 })

    companion object {
        /** How many books' backs one sheet holds, side by side, each in a cell of 64 x 240 (see [backsUrl]). */
        const val BACKS_A_SHEET = 40
    }
}

/** What the pages of the manga side ask the server, for tests to answer in its place. */
interface MangaCalls {
    suspend fun home(): MangaHome
    suspend fun shelf(): List<ShelfSeries>
    suspend fun series(id: String): MangaSeriesPage
    suspend fun volume(id: String): MangaVolumePage
    suspend fun choose(seriesId: String, what: MangaChange): MangaChoices
    suspend fun progress(volumeId: String, page: Int, readAt: String, profileId: String)
    suspend fun mark(volumeIds: List<String>, read: Boolean)
    fun pageUrl(volumeId: String, page: Int, version: String, width: Int): String
}

private fun String.inPath(): String = java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")

@Serializable data class MangaAuthor(val name: String = "", val role: String = "")

@Serializable
data class MangaSeries(
    val id: String,
    val title: String = "",
    val otherTitle: String? = null,
    val year: Int? = null,
    val status: String? = null,
    /** Out of ten. */
    val score: Double? = null,
    val genres: List<String> = emptyList(),
    val authors: List<MangaAuthor> = emptyList(),
    val overview: String? = null,
    /** The cover's own colour, "#rrggbb". */
    val color: String? = null,
    val cover: String? = null,
    val banner: String? = null,
    val addedAt: String = "",
    val volumes: Int = 0,
    val read: Int = 0,
    val favorite: Boolean = false,
    val readAt: String? = null,
)

@Serializable data class MangaProgress(val page: Int = 0, val finished: Boolean = false, val readAt: String = "")

@Serializable
data class MangaVolume(
    val id: String,
    val editionId: String = "",
    val name: String = "",
    val title: String? = null,
    /** "volume", "chapter", or left out when the file does not say. */
    val unit: String? = null,
    val number: Double? = null,
    val numberEnd: Double? = null,
    val chapterFrom: Double? = null,
    val chapterTo: Double? = null,
    val pages: Int = 0,
    /** Its pages are the pieces of one long strip. */
    val strip: Boolean = false,
    val cover: String? = null,
    val addedAt: String = "",
    val progress: MangaProgress? = null,
)

/** A volume to read on with. [next]: it is the one after the last read, not one that was left half way. */
@Serializable data class MangaContinue(val volume: MangaVolume, val next: Boolean = false)

@Serializable data class ContinueReading(val series: MangaSeries, val volume: MangaVolume, val next: Boolean = false)

@Serializable data class MangaHome(val `continue`: List<ContinueReading> = emptyList(), val series: List<MangaSeries> = emptyList())

@Serializable data class ShelfSeries(val id: String, val title: String = "", val volumes: List<MangaVolume> = emptyList(), val backs: List<String> = emptyList())

@Serializable private data class ShelfList(val series: List<ShelfSeries> = emptyList())

/** [kind]: "main", "other" (another translation, or colour) or "extra". */
@Serializable data class MangaEdition(val id: String, val name: String = "", val kind: String = "main", val volumes: List<MangaVolume> = emptyList(), val backs: List<String> = emptyList())

/** How a profile reads a series. Empty words: not chosen. */
@Serializable
data class MangaChoices(
    /** "single", "double" or "strip". */
    val mode: String = "",
    /** "rtl" or "ltr". */
    val direction: String = "",
    val shifted: Boolean = false,
    val editionId: String = "",
    val favorite: Boolean = false,
)

/** What to change of [MangaChoices]; what is null stays as it is. */
data class MangaChange(val mode: String? = null, val direction: String? = null, val shifted: Boolean? = null, val editionId: String? = null, val favorite: Boolean? = null) {
    fun asJson(): String = buildJsonObject {
        fun put(name: String, value: JsonElement) { if (value != JsonNull) this.put(name, value) }
        put("mode", JsonPrimitive(mode)); put("direction", JsonPrimitive(direction)); put("shifted", JsonPrimitive(shifted))
        put("editionId", JsonPrimitive(editionId)); put("favorite", JsonPrimitive(favorite))
    }.toString()

    /** [c] as it will be: what a page shows before the server has answered. */
    fun on(c: MangaChoices) = MangaChoices(mode ?: c.mode, direction ?: c.direction, shifted ?: c.shifted, editionId ?: c.editionId, favorite ?: c.favorite)
}

/** An anime made of a series that is in the library. [type]: "series" or "movie". */
@Serializable data class MangaAnime(val id: String, val type: String = "", val title: String = "")

@Serializable
data class MangaSeriesPage(
    val series: MangaSeries,
    val editions: List<MangaEdition> = emptyList(),
    val `continue`: MangaContinue? = null,
    val choices: MangaChoices = MangaChoices(),
    val anime: List<MangaAnime> = emptyList(),
)

/** Where a chapter begins. */
@Serializable data class MangaChapter(val page: Int = 0, val name: String = "", val title: String? = null)

/** The edition a volume is in; [of]: how many volumes it has. */
@Serializable data class VolumeEdition(val id: String = "", val name: String = "", val kind: String = "main", val of: Int = 0)

/** A page's width and height in its file; 0 and 0 when they are not known. */
data class PageSize(val w: Int, val h: Int) {
    /** Wider than tall: two pages of the book scanned as one, or a drawing across both. */
    val wide: Boolean get() = w > h
    val known: Boolean get() = w > 0 && h > 0
}

@Serializable
data class MangaVolumePage(
    val series: MangaSeries,
    val volume: MangaVolume,
    val edition: VolumeEdition = VolumeEdition(),
    val pages: List<List<Int>> = emptyList(),
    val chapters: List<MangaChapter> = emptyList(),
    val choices: MangaChoices = MangaChoices(),
    val version: String = "",
    val previous: MangaVolume? = null,
    val next: MangaVolume? = null,
) {
    val sizes: List<PageSize> by lazy(LazyThreadSafetyMode.PUBLICATION) { pages.map { PageSize(it.getOrElse(0) { 0 }, it.getOrElse(1) { 0 }) } }
}
