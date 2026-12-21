package tv.roxy.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where the comments are wired into pages that cannot be run in a test (the episode page
 * holds the player; the app's root signs in): checked in the source, as MpvWiringTest
 * does. The pieces themselves (CommentWords, PhoneComments, Paced) have tests of their own.
 */
class CommentsWiringTest {
    private val episode = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneEpisode.kt").readText()
    private val root = File("src/main/kotlin/tv/roxy/tv/MainActivity.kt").readText()

    // The row is on the page only by the rule (an episode, a server that shows comments and
    // is there), and starts closed: a closed row asks nothing of Trakt.
    @Test fun theEpisodePageHasTheRowOnlyByTheRuleAndClosed() {
        // The row's rule with whether this episode plays from its download (no comments then: Drew 2026-12-21).
        assertTrue(Regex("""if \(CommentWords\.shown\(ep, login\.comments, serverThere, downloaded = onThePhone\.entries\[ep\.id]\?\.isDone == true\)\) \{\r?\n\s+PhoneComments\(""").containsMatchIn(episode))
        assertTrue("val onThePhone by app.downloads.settled.collectAsStateWithLifecycle()" in episode)
        assertEquals("the one place the row is made", 1, Regex("PhoneComments\\(").findAll(episode).count())
        assertTrue("var commentsOpen by rememberSaveable { mutableStateOf(false) }" in episode)
        assertTrue("open = commentsOpen" in episode)
    }

    // What the server says of the login is taken at start-up and again when the app is come
    // back to (paced): both keep whether it shows comments.
    @Test fun whetherTheServerShowsCommentsIsReadAtStartAndWhenTheAppIsComeBackTo() {
        assertEquals(2, Regex("app\\.prefs\\.setComments\\(it\\.comments\\)").findAll(root).count())
        assertTrue("loginLooks.due(" in root)
        assertTrue("LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START)" in root)
    }
}
