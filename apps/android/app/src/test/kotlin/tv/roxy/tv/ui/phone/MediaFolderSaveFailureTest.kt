package tv.roxy.tv.ui.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MediaFolder
import java.io.File

/**
 * A media folder's rename or removal the server refuses: the window closed before the call,
 * the error flashed under the list and the list's reload wiped it within a round trip, and
 * the typed name was gone (error audit PV-19). Now the window stays until the server took
 * the change, says why in it, and keeps what was typed. (The window's body is drawn as it
 * is: a Dialog under Robolectric redraws only in a JVM's first test.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class MediaFolderSaveFailureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theWindowSaysWhyAndKeepsWhatWasTyped() {
        val f = MediaFolder(id = 1, name = "Anime", root = "/mnt/media/Anime", kind = "series", animeMode = true)
        compose.setContent {
            PhoneTheme { FolderEditBody(f, "Anime (old)", {}, "series", {}, true, {}, error = "A folder with that name already exists.", onRemoveAsked = {}) }
        }
        compose.onNodeWithTag("folder-edit-error").assertExists()
        compose.onNodeWithText("A folder with that name already exists.").assertExists()
        compose.onNodeWithText("Anime (old)").assertExists()
    }

    @Test fun theWindowClosesOnlyOnceTheServerTookTheChange() {
        val src = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneMediaFolders.kt").readText()
        val card = src.substring(src.indexOf("editing?.let { f ->"), src.indexOf("private fun KindChooser("))
        for (call in listOf("app.api.updateMediaFolder(", "app.api.removeMediaFolder(")) {
            val at = card.indexOf(call)
            val before = card.substring(card.lastIndexOf("onSave = {", at).coerceAtLeast(card.lastIndexOf("onRemove = {", at)), at)
            assertTrue("$call: the window is not closed before the server answers", "editing = null" !in before)
            val after = card.substring(at, card.indexOf("saving = false", at))
            assertTrue("$call: it closes on success", ".onSuccess { editing = null" in after)
            assertTrue("$call: a refusal is said in the window", "editError = tv.roxy.tv.data.adminError(it)" in after)
        }
    }
}
