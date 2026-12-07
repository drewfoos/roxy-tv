package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.Comment
import tv.roxy.tv.api.CommentPart
import tv.roxy.tv.api.CommentsPage
import tv.roxy.tv.ui.CommentWords
import tv.roxy.tv.ui.CommentsSource

/**
 * The Comments row on a phone's episode page (what people wrote about the episode at
 * Trakt). Closed, nothing is asked; open, it lists a page, keeps spoilers off the screen
 * until they are tapped, and loads replies and further pages when asked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class PhoneCommentsTest {
    @get:Rule val compose = createComposeRule()

    private fun c(id: Long, text: String, likes: Int = 0, replies: Int = 0, spoiler: Boolean = false, parts: List<CommentPart>? = null, user: String = "user$id", rating: Int? = null) =
        Comment(id = id, parts = parts ?: listOf(CommentPart(text)), spoiler = spoiler, likes = likes, replies = replies, createdAt = "2019-01-25T08:30:00Z", user = user, rating = rating)

    private fun page(vararg comments: Comment, pages: Int = 1, total: Int = comments.size, known: Boolean = true, problem: String = "", url: String = "https://trakt.tv/shows/the-show/seasons/1/episodes/3") =
        CommentsPage(enabled = true, source = "trakt", url = url, known = known, problem = problem, sorts = CommentsPage.SORTS, page = 1, pages = pages, total = total, comments = comments.toList())

    /** A stand-in for the server: answers by "item/sort/page", and keeps what it was asked. */
    private class Fake : CommentsSource {
        val asked = mutableListOf<String>()
        val pages = mutableMapOf<String, CommentsPage>()
        val held = mutableMapOf<String, CompletableDeferred<CommentsPage>>()
        val replies = mutableMapOf<Long, CommentsPage>()
        var fail = false
        override suspend fun comments(itemId: String, sort: String, page: Int): CommentsPage {
            val key = "$itemId/$sort/$page"
            synchronized(asked) { asked += key }
            held[key]?.let { return it.await() }
            if (fail) throw java.io.IOException("no answer")
            return pages[key] ?: error("nothing set up for $key")
        }
        override suspend fun replies(commentId: Long): CommentsPage {
            synchronized(asked) { asked += "replies/$commentId" }
            if (fail) throw java.io.IOException("no answer")
            return replies[commentId] ?: error("no replies set up for $commentId")
        }
    }

    private val source = Fake()
    private var itemId by mutableStateOf("e3")
    private var open by mutableStateOf(false)

    private fun show(admin: Boolean = false, opened: Boolean = true) {
        open = opened
        compose.setContent {
            Box(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                PhoneComments(itemId, source, admin = admin, open = open, onToggle = { open = !open })
            }
        }
        compose.waitForIdle()
    }

    private fun there(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun onScreen(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick(); compose.waitForIdle() }

    // Opening an episode's comments is what tells Trakt which episode it is: a closed row asks nothing.
    @Test fun aClosedRowAsksForNothingAndOpeningItListsTheComments() {
        source.pages["e3/likes/1"] = page(c(8, "The best episode.", likes = 17, user = "Sean R", rating = 9), c(9, "Good one.", likes = 1), total = 42)
        show(opened = false)
        assertTrue(there("comments-toggle"))
        assertTrue("nothing was asked", source.asked.isEmpty())
        assertFalse(there("comment-8"))

        tap("comments-toggle")
        assertEquals(listOf("e3/likes/1"), source.asked)
        assertTrue(onScreen("Sean R") && onScreen("The best episode.") && onScreen("rated it 9/10"))
        // "When" is said as people say it; likes are a short number beside a thumb, read out in full.
        assertTrue(onScreen(CommentWords.ago("2019-01-25T08:30:00Z")) && CommentWords.ago("2019-01-25T08:30:00Z").endsWith("years ago"))
        compose.onNodeWithTag("comment-likes-8", useUnmergedTree = true).assertContentDescriptionEquals("17 likes")
        compose.onNodeWithTag("comment-likes-9", useUnmergedTree = true).assertContentDescriptionEquals("1 like")
        compose.onNodeWithTag("comments-count", useUnmergedTree = true).assertTextEquals("42")
        assertTrue(there("comments-from"))

        // Closed and opened again, what was read is still there and nothing is asked twice.
        tap("comments-toggle")
        assertFalse(there("comment-8"))
        tap("comments-toggle")
        assertTrue(there("comment-8"))
        assertEquals(listOf("e3/likes/1"), source.asked)
    }

    @Test fun spoilersAreNotOnTheScreenUntilTheyAreTapped() {
        source.pages["e3/likes/1"] = page(
            c(8, "", parts = listOf(CommentPart("She is great. "), CommentPart("She wins in the end.", spoiler = true))),
            c(9, "The twist is that they are twins.", spoiler = true),
        )
        show()
        assertTrue(onScreen("She is great."))
        assertFalse(onScreen("She wins in the end."))
        assertFalse(onScreen("twins"))
        tap("comment-spoiler-8")
        assertTrue(onScreen("She wins in the end."))
        assertFalse("the other comment stays covered", onScreen("twins"))
        assertFalse(there("comment-spoiler-8"))
        tap("comment-cover-9")
        assertTrue(onScreen("The twist is that they are twins."))
    }

    // Comments are strangers' writing: whatever it holds is shown as the characters it is.
    @Test fun textIsShownAsItIs() {
        val odd = "<b>bold</b> [link](https://example.com) **stars**"
        source.pages["e3/likes/1"] = page(c(8, odd))
        show()
        compose.onNodeWithTag("comment-text-8", useUnmergedTree = true).assertTextEquals(odd)
    }

    @Test fun repliesAreAskedForWhenTheirCountIsTapped() {
        source.pages["e3/likes/1"] = page(c(8, "First.", likes = 3, replies = 2), c(9, "Second."))
        source.replies[8] = page(c(11, "Agreed.", user = "Kim"), c(12, "", user = "Noor", parts = listOf(CommentPart("And then "), CommentPart("he leaves.", spoiler = true))))
        show()
        assertFalse(source.asked.contains("replies/8"))
        assertFalse("a comment nobody answered has no replies link", there("comment-replies-9"))
        tap("comment-replies-8")
        assertEquals(listOf("e3/likes/1", "replies/8"), source.asked)
        assertTrue(onScreen("Agreed.") && onScreen("Kim"))
        assertFalse("a reply's spoiler is covered too", onScreen("he leaves."))
        compose.onNodeWithTag("comment-likes-8", useUnmergedTree = true).assertContentDescriptionEquals("3 likes")

        // The same toggle folds the replies away, and unfolds them without asking again.
        tap("comment-replies-8")
        assertFalse(onScreen("Agreed.") || there("comment-11"))
        tap("comment-replies-8")
        assertTrue(onScreen("Agreed.") && there("comment-12"))
        assertEquals(listOf("e3/likes/1", "replies/8"), source.asked)
    }

    // A long comment shows four lines and "Read more"; "Show less" folds it again. (Real
    // text layout: whether a text is longer than four lines is what its layout says.)
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun aLongCommentIsFoldedToFourLinesAndUnfoldsWhenAsked() {
        val long = "A long review of the episode. ".repeat(40).trim()
        source.pages["e3/likes/1"] = page(c(1, long), c(2, "Short."))
        show()
        fun lines() = compose.onNodeWithTag("comment-text-1", useUnmergedTree = true).fetchSemanticsNode().let { n ->
            val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(out)
            out.first().lineCount
        }
        assertEquals(4, lines())
        compose.onNodeWithTag("comment-more-1", useUnmergedTree = true).assertTextEquals("Read more")
        assertFalse("a short comment has nothing to unfold", there("comment-more-2"))

        tap("comment-more-1")
        assertTrue("unfolded, it has every line", lines() > 4)
        compose.onNodeWithTag("comment-more-1", useUnmergedTree = true).assertTextEquals("Show less")

        tap("comment-more-1")
        assertEquals(4, lines())
        compose.onNodeWithTag("comment-more-1", useUnmergedTree = true).assertTextEquals("Read more")
    }

    @Test fun morePagesAreAddedAndAnotherOrderAsksAgain() {
        source.pages["e3/likes/1"] = page(c(1, "a"), c(2, "b"), pages = 2, total = 3)
        source.pages["e3/likes/2"] = page(c(2, "b"), c(3, "c"), pages = 2, total = 3) // (b slid onto page two meanwhile)
        source.pages["e3/newest/1"] = page(c(3, "c"), c(2, "b"), c(1, "a"), total = 3)
        show()
        compose.onNodeWithTag("comments-sort-likes", useUnmergedTree = true).assertIsSelected()
        tap("comments-more")
        assertEquals(listOf("e3/likes/1", "e3/likes/2"), source.asked)
        assertTrue(there("comment-1") && there("comment-2") && there("comment-3"))
        assertEquals("b is listed once", 1, compose.onAllNodesWithTag("comment-2", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertFalse("there is no third page", there("comments-more"))

        tap("comments-sort-newest")
        assertEquals("e3/newest/1", source.asked.last())
        compose.onNodeWithTag("comments-sort-newest", useUnmergedTree = true).assertIsSelected()
        compose.onNodeWithTag("comments-sort-likes", useUnmergedTree = true).assertIsNotSelected()
        assertFalse(there("comments-more"))
    }

    @Test fun aPageWithNothingSaysWhyAndTheOwnerIsToldAboutARefusedKey() {
        source.pages["e3/likes/1"] = page(known = false, url = "")
        show()
        compose.onNodeWithTag("comments-line", useUnmergedTree = true).assertTextEquals("Trakt has no page for this episode, so there are no comments to show.")
        assertFalse("no order to pick among no comments", there("comments-sort-likes"))
        assertFalse("and no link without Trakt's address", there("comments-from"))
    }

    @Test fun theOwnerIsToldAboutARefusedKey() {
        source.pages["e3/likes/1"] = page(known = false, problem = "key")
        show(admin = true)
        assertTrue(onScreen("enter it again"))
    }

    @Test fun aFailedAskCanBeTriedAgain() {
        source.fail = true
        show()
        assertTrue(there("comments-failed"))
        source.fail = false
        source.pages["e3/likes/1"] = page(c(1, "Back."), c(2, "Again."), pages = 2)
        tap("comments-retry")
        assertTrue(onScreen("Back."))
        assertFalse(there("comments-failed"))

        // A further page that fails leaves the list, says so, and is asked for again on a tap.
        source.fail = true
        tap("comments-more")
        assertTrue(there("comments-failed") && there("comment-1"))
        // (closing and opening the row does not ask by itself)
        tap("comments-toggle"); tap("comments-toggle")
        assertEquals(3, source.asked.size)
        source.fail = false
        source.pages["e3/likes/2"] = page(c(3, "More."), pages = 2)
        tap("comments-retry")
        assertTrue(there("comment-3"))
        assertEquals(listOf("e3/likes/1", "e3/likes/1", "e3/likes/2", "e3/likes/2"), source.asked)
    }

    // Autoplay moves the page to the next episode: the open list is the new episode's, not
    // the one that was read for the last.
    @Test fun theListIsTheEpisodesOnThePageNow() {
        source.pages["e3/likes/1"] = page(c(30, "Of episode three."), c(31, "Also three."), pages = 2)
        source.pages["e3/likes/2"] = page(c(32, "Three again."), pages = 2)
        source.pages["e4/likes/1"] = page(c(40, "Of episode four."))
        show()
        tap("comments-more")
        assertTrue(there("comment-32"))
        // While the new episode's are on their way, the last one's are already gone.
        val four = CompletableDeferred<CommentsPage>()
        source.held["e4/likes/1"] = four
        itemId = "e4"
        compose.waitForIdle()
        assertTrue(there("comments-loading"))
        assertFalse(onScreen("Of episode three.") || onScreen("Three again."))
        four.complete(source.pages.getValue("e4/likes/1"))
        compose.waitForIdle()
        assertTrue(onScreen("Of episode four."))
        assertFalse(onScreen("Of episode three.") || onScreen("Three again."))
        assertFalse("episode four has one page", there("comments-more"))
        assertEquals("e4/likes/1", source.asked.last())
    }

    // An answer about the episode left behind does not land in the new one's list.
    @Test fun theListFollowsTheEpisodeAndALateAnswerAboutTheLastOneIsDropped() {
        val late = CompletableDeferred<CommentsPage>()
        source.held["e3/likes/1"] = late
        source.pages["e4/likes/1"] = page(c(40, "Of episode four."))
        show()
        assertTrue(there("comments-loading"))
        itemId = "e4"
        compose.waitForIdle()
        assertTrue(onScreen("Of episode four."))
        late.complete(page(c(30, "Of episode three.")))
        compose.waitForIdle()
        assertFalse(onScreen("Of episode three."))
        assertTrue(onScreen("Of episode four."))
    }
}
