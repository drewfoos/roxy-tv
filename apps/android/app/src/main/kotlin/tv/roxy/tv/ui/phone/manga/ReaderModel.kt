package tv.roxy.tv.ui.phone.manga

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.roxy.tv.api.MangaChange
import tv.roxy.tv.api.MangaVolumePage
import tv.roxy.tv.api.PageSize
import tv.roxy.tv.manga.Line
import tv.roxy.tv.manga.PageLane
import tv.roxy.tv.manga.ReadMode
import tv.roxy.tv.manga.copyFor
import tv.roxy.tv.manga.lastOf
import tv.roxy.tv.manga.modeOf
import tv.roxy.tv.manga.openingOf
import tv.roxy.tv.manga.openings
import tv.roxy.tv.manga.rightToLeft
import tv.roxy.tv.manga.startPage
import tv.roxy.tv.manga.wanted

/** How many openings after the one on screen are fetched. */
private const val AHEAD = 4

/** So near a volume's end the next one's first pages are fetched too. */
private const val NEXT_WITHIN = 5
private const val NEXT_PAGES = 3

/**
 * An open volume: which page is on screen, how it lies, and which pages are fetched. The
 * pages themselves are drawn by Paged.kt and Strip.kt; both tell it where they are.
 *
 * [told]: the page reached, for the place. Never called for the page the volume was opened
 * at: opening a volume is not reading it.
 */
@Stable
internal class ReaderModel(
    val volume: MangaVolumePage,
    /** A place this phone has not been able to tell the server yet, later than the server's own. */
    unsent: Int?,
    private val line: Line,
    private val scope: CoroutineScope,
    fetch: suspend (String) -> Unit,
    private val urlOf: (volumeId: String, page: Int, version: String, width: Int) -> String,
    private val readNext: suspend (id: String) -> MangaVolumePage?,
    private val told: (page: Int) -> Unit,
) {
    val pages = volume.sizes.size
    val lane = PageLane(scope, fetch)
    var choices by mutableStateOf(volume.choices)
        private set

    /** The window, in pixels and in dp (the rules of how a book lies go by the latter). */
    private var window by mutableStateOf(Window(0f, 0f, 1f))
    private data class Window(val w: Float, val h: Float, val density: Float)

    val mode: ReadMode by derivedStateOf { modeOf(choices, volume.volume.strip, window.w / window.density, window.h / window.density) }
    val rtl: Boolean get() = rightToLeft(choices)
    val all: List<List<Int>> by derivedStateOf { openings(volume.sizes, mode == ReadMode.Double, choices.shifted) }

    /** The first page on screen; [pages] itself: what comes after the last page. */
    var page by mutableIntStateOf((unsent?.let { if (it >= pages - 1) 0 else it } ?: startPage(volume.volume)).coerceIn(0, maxOf(0, pages - 1)))
        private set
    val atEnd: Boolean get() = page >= pages
    val opening: List<Int> get() = if (atEnd) emptyList() else all.getOrElse(openingOf(all, page)) { emptyList() }

    /** The pages' sizes the server did not know, once they are here. */
    private val measured = mutableStateMapOf<Int, PageSize>()
    fun sizeOf(page: Int): PageSize? = volume.sizes.getOrNull(page)?.takeIf { it.known } ?: measured[page]
    fun measured(page: Int, size: PageSize) { measured[page] = size }

    fun choose(change: MangaChange) { choices = change.on(choices) }

    /** The width each page was asked for at (0: as it is in its file), so it is asked for once. */
    private val asked = HashMap<Int, Int>()

    /** The address of [page] to be drawn [px] wide. */
    fun url(page: Int, px: Float): String =
        urlOf(volume.volume.id, page, volume.version, asked.getOrPut(page) { if (line.slow()) copyFor(px, volume.sizes[page].w) else 0 })
    fun whole(page: Int): String = urlOf(volume.volume.id, page, volume.version, 0)
    fun small(page: Int): Boolean = (asked[page] ?: 0) > 0

    fun windowIs(w: Float, h: Float, density: Float) { window = Window(w, h, density) }

    /** Paged: this opening is on screen ([at] past the last: the end). [turned]: by the reader, and not because the volume was opened or the phone turned. */
    fun shows(at: Int, turned: Boolean, widthOf: (Int) -> Float) {
        page = all.getOrNull(at)?.first() ?: pages
        // (Whoever comes to the end has read the last page, however fast they came by it.)
        if (turned) told(if (atEnd) pages - 1 else lastOf(all.getOrNull(at)))
        val seen = all.getOrNull(at).orEmpty()
        want(seen, wanted(all, at, AHEAD) - seen.toSet(), widthOf)
    }

    /** A strip: [at] is on the reading line, [seen] in the window, [ahead] about it. */
    fun reads(at: Int, seen: List<Int>, ahead: List<Int>, turned: Boolean, widthOf: (Int) -> Float) {
        val moved = page != at
        page = at
        if (turned && moved) told(minOf(at, pages - 1))
        want(seen, ahead - seen.toSet(), widthOf)
    }

    private var wants: Triple<List<Int>, List<Int>, (Int) -> Float>? = null
    private fun want(seen: List<Int>, ahead: List<Int>, widthOf: (Int) -> Float) {
        val before = wants
        wants = Triple(seen, ahead, widthOf)
        if (before?.first == seen && before.second == ahead) return
        lane.want(seen.map { url(it, widthOf(it)) }, ahead.map { url(it, widthOf(it)) } + after(widthOf))
    }

    /** How often the server came back while the volume was open: what could not be opened is tried again then. */
    var returns by mutableIntStateOf(0)
        private set
    fun serverBack() { lane.again(); returns++ }

    // ---- the next volume, near the end

    private var next: MangaVolumePage? = null
    private var asking: Job? = null

    /** The next volume's first pages, once this one is nearly read. */
    private fun after(widthOf: (Int) -> Float): List<String> {
        val id = volume.next?.id ?: return emptyList()
        if (page < pages - NEXT_WITHIN) return emptyList()
        val n = next
        if (n == null) {
            if (asking == null) asking = scope.launch {
                next = readNext(id)
                asking = null
                if (next != null) wants?.let { (seen, ahead, width) -> wants = null; want(seen, ahead, width) }
            }
            return emptyList()
        }
        // (Asked for as the next reader will ask: at the width of a page of that size, about this one's.)
        return n.sizes.indices.take(NEXT_PAGES).map { i -> urlOf(id, i, n.version, if (line.slow()) copyFor(widthOf(0), n.sizes[i].w) else 0) }
    }
}
