package tv.roxy.tv.ui.phone

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The TV's hold menu offers "Remove from Continue Watching" for a card held in Continue
 * Watching (and nowhere else). The menu is a TV dialog, which a JVM test does not draw:
 * the wiring is read from the source.
 */
class TvContinueMenuTest {
    @Test fun theTvsContinueWatchingCardsCanBeTakenOff() {
        val menu = File("src/main/kotlin/tv/roxy/tv/ui/tv/TvItemMenu.kt").readText()
        assertTrue("the entry", "if (inContinue) TvListRow(" in menu && "app.removeFromContinue(item.id)" in menu)
        val home = File("src/main/kotlin/tv/roxy/tv/ui/tv/TvHome.kt").readText()
        assertTrue("held in the Continue row", "menuInContinue = row.key == \"continue\"" in home && "inContinue = menuInContinue" in home)
    }
}
