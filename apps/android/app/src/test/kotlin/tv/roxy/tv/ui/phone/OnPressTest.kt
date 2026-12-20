package tv.roxy.tv.ui.phone

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

/**
 * A press handler of the episode page (the docked card's Play) can outlive the page in
 * Compose's accessibility cache. Made with the session drawn at the time, it held the closed
 * player session, its player and its seek previews until the next close (a heap dump after
 * "Close the player": InputMethodManager, the Compose view, its accessibility delegate's
 * cached nodes, that handler, the session; six-area audit L11). It keeps only the page's
 * holder, which lets go of the session at the close.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnPressTest {
    private class Session { var pressed = 0 }

    private fun held(holder: MutableState<Session?>): WeakReference<Session> = Session().let { holder.value = it; WeakReference(it) }

    @Test fun aPressFindsTheSessionWhenPressed() {
        val holder = mutableStateOf<Session?>(null)
        val press = onPress(holder) { it.pressed++ }
        val s = Session()
        holder.value = s
        press()
        assertEquals(1, s.pressed)
    }

    @Test fun aPressHandlerKeptAfterThePageKeepsNoSession() {
        val holder = mutableStateOf<Session?>(null)
        val weak = held(holder)
        val press = onPress(holder) { it.pressed++ } // drawn while the session was there
        holder.value = null // the page ended it
        repeat(10) { if (weak.get() != null) { System.gc(); Thread.sleep(20) } }
        assertNull("the closed session is still held", weak.get())
        press() // a late press does nothing
    }
}
