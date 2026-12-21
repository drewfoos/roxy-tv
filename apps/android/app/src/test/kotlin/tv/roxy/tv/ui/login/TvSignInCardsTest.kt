package tv.roxy.tv.ui.login

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.FoundServer

/**
 * The TV's sign-in when nothing answers at the server's address (error audit TV-4): its one
 * button had no focus, and picking the same server again (the address unchanged) never
 * looked again. The button has the focus, and a pick asks for a fresh look.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvSignInCardsTest {
    @get:Rule val compose = createComposeRule()

    private fun card(reachable: Boolean?, servers: List<FoundServer> = emptyList(), onRecheck: () -> Unit = {}) {
        compose.setContent {
            TvLogin(
                state = LoginUiState(servers = servers), serverUrl = "http://192.168.1.125:8097", onServerUrl = {}, serverName = null, serverReachable = reachable,
                username = "", onUsername = {}, password = "", onPassword = {}, agreed = false, onAgreed = {}, canConnect = false, onConnect = {},
                needsSetup = false, setupAllowed = false, setupName = null, onOpenSetup = {}, onRescan = {}, onShowTerms = {}, onRecheck = onRecheck,
                signedOut = "This device was signed out from another device. Sign in again.",
            )
        }
        compose.waitForIdle()
    }

    private val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)

    @Test fun cantReachTheServerHasItsButtonFocused() {
        card(reachable = false)
        val holder = compose.onAllNodes(focused and hasAnyDescendant(hasText("Choose another server")), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("the button has the focus", 1, holder.size)
    }

    @Test fun theSameServerPickedAgainIsLookedAtAgain() {
        var looks = 0
        card(reachable = false, servers = listOf(FoundServer(id = "srv", name = "Home", url = "http://192.168.1.125:8097", version = "1")), onRecheck = { looks++ })
        compose.onNodeWithText("Choose another server").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Home").performClick()
        compose.waitForIdle()
        assertEquals(2, looks) // "Choose another server", then the pick
    }

    @Test fun whyTheServerSignedThisTvOutIsSaid() {
        card(reachable = true)
        compose.onNodeWithText("This device was signed out from another device. Sign in again.").assertExists()
    }
}
