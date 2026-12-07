package tv.roxy.tv.ui

import tv.roxy.tv.api.Comment
import tv.roxy.tv.api.CommentPart
import tv.roxy.tv.api.CommentsPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Where a page of comments comes from: the server (which reads them from Trakt), or a
 * test's stand-in.
 */
interface CommentsSource {
    suspend fun comments(itemId: String, sort: String, page: Int): CommentsPage
    suspend fun replies(commentId: Long): CommentsPage
}

fun RoxyApi.asCommentsSource(): CommentsSource = object : CommentsSource {
    override suspend fun comments(itemId: String, sort: String, page: Int) = this@asCommentsSource.comments(itemId, sort, page)
    override suspend fun replies(commentId: Long) = commentReplies(commentId)
}

/**
 * The words and rules of the comments under an episode (what people wrote about it at
 * Trakt), shared by the pages that show them. The same lines as the web's
 * (apps/web/src/api/comments.ts).
 */
object CommentWords {
    private val sortLabels = mapOf("likes" to "Most liked", "newest" to "Newest", "oldest" to "Oldest", "replies" to "Most replies")

    fun sortLabel(sort: String): String = sortLabels[sort] ?: sort

    /**
     * An episode's page has a Comments row: only for an episode, on a server that shows
     * comments ([serverShows], from auth/me), and while that server can be reached (a
     * downloaded episode played away from it has nobody to ask).
     */
    fun shown(item: Item?, serverShows: Boolean, online: Boolean): Boolean = serverShows && online && item?.type == "episode"

    /** One line for a page of comments that has none to show; null when it has some (or the server shows none at all). */
    fun line(page: CommentsPage, admin: Boolean): String? = when {
        !page.enabled -> "Comments are not available right now."
        page.problem == "key" ->
            if (admin) "Trakt refuses this server's key. It may have been deleted for not being used: enter it again in the web app under Account, Keys."
            else "Comments are not available right now."
        page.problem == "busy" -> "Trakt asked for a pause. Comments are back in a minute or two."
        page.problem == "down" -> "Trakt did not answer. Try again in a moment."
        page.problem.isNotEmpty() -> "Comments are not available right now."
        !page.known -> "Trakt has no page for this episode, so there are no comments to show."
        page.comments.isEmpty() -> "Nobody has written about this episode at Trakt yet."
        else -> null
    }

    /** "Jan 25, 2019": comments are years old as often as hours, so the day says more than "ago". */
    fun date(iso: String, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        runCatching { DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(Instant.parse(iso).atZone(zone)) }.getOrDefault("")

    fun likes(n: Int): String? = when { n <= 0 -> null; n == 1 -> "1 like"; else -> "$n likes" }
    fun replies(n: Int): String? = when { n <= 0 -> null; n == 1 -> "1 reply"; else -> "$n replies" }

    /** The episode's page at Trakt, when the address is Trakt's own (the only one a tap opens). */
    fun traktLink(url: String): String? = url.takeIf { it.startsWith("https://trakt.tv/") }

    /** A comment has text that is still covered: one of its parts is a spoiler. */
    fun hasSpoilerParts(c: Comment): Boolean = c.parts.any { it.spoiler && it.text.isNotEmpty() }

    /**
     * The text of a comment as it is shown: its parts in order, a spoiler part as [COVER]
     * until [uncovered]. The covered words are not in what comes back, so they are not on
     * the screen, in a screen reader's reading of it, or in a copy of it.
     */
    fun text(parts: List<CommentPart>, uncovered: Boolean): List<Shown> =
        parts.filter { it.text.isNotEmpty() }.map { p -> if (p.spoiler && !uncovered) Shown(COVER, covered = true) else Shown(p.text, wasSpoiler = p.spoiler) }

    const val COVER = " spoiler "

    /** A stretch as drawn: [covered] = the marker in place of a spoiler; [wasSpoiler] = a spoiler now shown. */
    data class Shown(val text: String, val covered: Boolean = false, val wasSpoiler: Boolean = false)

    /** Pages of one list joined: a comment Trakt moved onto the next page meanwhile is listed once. */
    fun joined(first: List<Comment>, more: List<Comment>): List<Comment> {
        val seen = HashSet<Long>()
        return (first + more).filter { seen.add(it.id) }
    }
}
