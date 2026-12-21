package tv.roxy.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.Comment
import tv.roxy.tv.api.CommentPart
import tv.roxy.tv.api.CommentsPage
import tv.roxy.tv.api.Item
import java.time.ZoneId
import java.util.Locale

/** The rules of the comments under an episode: where the row is, what it says, what stays covered. */
class CommentWordsTest {
    private val episode = Item(id = "e3", type = "episode", title = "Three")
    private fun page(vararg c: Comment, enabled: Boolean = true, known: Boolean = true, problem: String = "") =
        CommentsPage(enabled = enabled, known = known, problem = problem, comments = c.toList())
    private fun c(id: Long, vararg parts: CommentPart) = Comment(id = id, parts = parts.toList())

    @Test fun theRowIsThereForAnEpisodeOnAServerThatShowsCommentsAndCanBeReached() {
        assertTrue(CommentWords.shown(episode, serverShows = true, online = true))
        assertFalse("a server without a key", CommentWords.shown(episode, serverShows = false, online = true))
        assertFalse("a download played away from the server", CommentWords.shown(episode, serverShows = true, online = false))
        assertFalse("a download played on the phone, the server there or not (Drew 2026-12-21)", CommentWords.shown(episode, serverShows = true, online = true, downloaded = true))
        assertFalse("a film", CommentWords.shown(Item(id = "m", type = "movie", title = "Film"), serverShows = true, online = true))
        assertFalse("nothing read yet", CommentWords.shown(null, serverShows = true, online = true))
    }

    @Test fun aPageWithNothingToShowSaysWhy() {
        assertNull(CommentWords.line(page(c(1, CommentPart("Good."))), admin = false))
        assertEquals("Nobody has written about this episode at Trakt yet.", CommentWords.line(page(), admin = false))
        assertEquals("Trakt has no page for this episode, so there are no comments to show.", CommentWords.line(page(known = false), admin = false))
        assertEquals("Trakt asked for a pause. Comments are back in a minute or two.", CommentWords.line(page(known = false, problem = "busy"), admin = false))
        assertEquals("Trakt did not answer. Try again in a moment.", CommentWords.line(page(known = false, problem = "down"), admin = false))
        assertEquals("Comments are not available right now.", CommentWords.line(page(known = false, problem = "something new"), admin = false))
        assertEquals("the key was taken away since the app last heard", "Comments are not available right now.", CommentWords.line(page(enabled = false, known = false), admin = true))
    }

    // Trakt refusing the key is the owner's to mend: they are told what to do, a viewer is not.
    @Test fun aRefusedKeyIsExplainedToTheOwnerOnly() {
        val refused = page(known = false, problem = "key")
        assertEquals("Comments are not available right now.", CommentWords.line(refused, admin = false))
        assertTrue(CommentWords.line(refused, admin = true)!!.contains("enter it again"))
    }

    @Test fun aSpoilerPartIsNotInTheTextUntilItIsUncovered() {
        val parts = listOf(CommentPart("She is great. "), CommentPart("She wins in the end.", spoiler = true), CommentPart(""), CommentPart(" Good."))
        val covered = CommentWords.text(parts, uncovered = false)
        assertEquals(listOf("She is great. ", CommentWords.COVER, " Good."), covered.map { it.text })
        assertEquals(listOf(false, true, false), covered.map { it.covered })
        assertFalse(covered.joinToString("") { it.text }.contains("wins"))
        val open = CommentWords.text(parts, uncovered = true)
        assertEquals("She is great. She wins in the end. Good.", open.joinToString("") { it.text })
        assertEquals(listOf(false, true, false), open.map { it.wasSpoiler })
        assertTrue(CommentWords.hasSpoilerParts(c(1, *parts.toTypedArray())))
        assertFalse(CommentWords.hasSpoilerParts(c(2, CommentPart("Plain."), CommentPart("", spoiler = true))))
    }

    @Test fun datesCountsAndTheLinkOut() {
        val utc = ZoneId.of("UTC")
        assertEquals("Jan 25, 2019", CommentWords.date("2019-01-25T08:30:00Z", utc, Locale.US))
        assertEquals("a time with fractions of a second", "Nov 2, 2024", CommentWords.date("2024-11-02T10:00:00.123Z", utc, Locale.US))
        assertEquals("the reader's own day", "Jan 24, 2019", CommentWords.date("2019-01-25T03:00:00Z", ZoneId.of("America/Chicago"), Locale.US))
        assertEquals("", CommentWords.date("not a time", utc, Locale.US))
        assertEquals(listOf(null, "1 like", "17 likes"), listOf(0, 1, 17).map { CommentWords.likes(it) })
        assertEquals(listOf(null, "1 reply", "3 replies"), listOf(0, 1, 3).map { CommentWords.replies(it) })
        assertEquals("Most liked", CommentWords.sortLabel("likes"))
        // Only Trakt's own address is ever opened from a comment list.
        assertEquals("https://trakt.tv/shows/x/seasons/1/episodes/3", CommentWords.traktLink("https://trakt.tv/shows/x/seasons/1/episodes/3"))
        for (other in listOf("", "http://trakt.tv/x", "https://trakt.tv.example.com/x", "https://example.com/https://trakt.tv/", "intent://trakt.tv/")) assertNull(other, CommentWords.traktLink(other))
    }

    @Test fun whenACommentWasWrittenIsSaidTheWayPeopleSayIt() {
        val now = java.time.Instant.parse("2026-12-07T12:00:00Z").toEpochMilli()
        fun at(iso: String) = CommentWords.ago(iso, now)
        assertEquals("just now", at("2026-12-07T11:59:40Z"))
        assertEquals("1 minute ago", at("2026-12-07T11:59:00Z"))
        assertEquals("59 minutes ago", at("2026-12-07T11:01:00Z"))
        assertEquals("8 hours ago", at("2026-12-07T04:00:00Z"))
        assertEquals("1 day ago", at("2026-12-06T11:00:00Z"))
        assertEquals("6 days ago", at("2026-12-01T12:00:00Z"))
        assertEquals("2 weeks ago", at("2026-11-20T12:00:00Z"))
        assertEquals("3 months ago", at("2026-09-01T12:00:00Z"))
        assertEquals("1 year ago", at("2025-12-01T12:00:00Z"))
        assertEquals("7 years ago", at("2019-01-25T08:30:00Z"))
        assertEquals("a clock that is ahead is not a time to come", "just now", at("2027-01-01T00:00:00Z"))
        assertEquals("", at("not a time"))
    }

    @Test fun aCountIsShortAndAWriterHasALetterAndAColourOfTheirOwn() {
        assertEquals(listOf("0", "7", "999", "1K", "1.2K", "9.9K", "10K", "320K", "999K", "1M", "4.8M", "20M"),
            listOf(0, 7, 999, 1000, 1250, 9999, 10_000, 320_400, 999_999, 1_000_000, 4_850_000, 20_000_000).map { CommentWords.compact(it) })
        assertEquals("1.2K replies", CommentWords.replies(1250))
        assertEquals(listOf("S", "L", "4", "É", "?"), listOf("Sean R", "@lee", "_42_", "élodie", "***").map { CommentWords.avatar(it).letter })
        assertEquals(CommentWords.avatar("Sean R"), CommentWords.avatar("Sean R"))
        assertTrue(CommentWords.avatar("Sean R").hue != CommentWords.avatar("Kim").hue)
        for (name in listOf("Sean R", "Kim", "", "日本語", "😀😀")) assertTrue(name, CommentWords.avatar(name).hue in 0..359)
    }

    // Trakt's pages move as people write: a comment that slid onto the next page is listed once.
    @Test fun aCommentThatMovedOntoTheNextPageIsListedOnce() {
        val joined = CommentWords.joined(listOf(c(1), c(2)), listOf(c(2), c(3)))
        assertEquals(listOf(1L, 2L, 3L), joined.map { it.id })
    }
}
