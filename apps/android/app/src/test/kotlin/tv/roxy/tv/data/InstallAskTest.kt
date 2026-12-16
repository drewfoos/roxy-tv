package tv.roxy.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * An update handed to Android stays "installing" until Android's window asking to install
 * it has come over the app and the person is back without installing (found on the phone
 * and the TV: Install was offered again, the progress gone, before the window opened).
 */
class InstallAskTest {
    private val ready = UpdateState.Ready(AppUpdate(versionCode = 300, versionName = "0.9.0"), File("x.apk"), installing = true)
    private val settled = ArrayList<UpdateState.Ready>()
    private val ask = InstallAsk { settled += it }

    @Test fun nothingIsOfferedAgainWhileTheWindowIsOnItsWay() {
        ask.opened(ready)
        ask.appBack() // a resume before the window came over the app
        assertEquals(emptyList<UpdateState.Ready>(), settled)
    }

    @Test fun backFromTheWindowWithoutInstallingInstallIsOfferedAgain() {
        ask.opened(ready)
        ask.appLeft()
        ask.appBack()
        assertEquals(listOf(ready), settled)
        ask.appBack()
        assertEquals("once", 1, settled.size)
    }

    @Test fun aWindowThatNeverCameIsGivenUp() {
        ask.opened(ready)
        ask.neverShown(ready)
        assertEquals(listOf(ready), settled)
    }

    @Test fun aWindowThatCameIsNotGivenUpByTheClock() {
        ask.opened(ready)
        ask.appLeft()
        ask.neverShown(ready)
        assertEquals(emptyList<UpdateState.Ready>(), settled)
    }

    @Test fun anAnswerFromAndroidEndsTheAsking() {
        ask.opened(ready)
        ask.appLeft()
        ask.over()
        ask.appBack()
        ask.neverShown(ready)
        assertEquals(emptyList<UpdateState.Ready>(), settled)
    }

    @Test fun leavingTheAppWithNothingAskedCountsForNothing() {
        ask.appLeft()
        ask.opened(ready)
        ask.appBack()
        assertEquals("the leaving was before the asking", emptyList<UpdateState.Ready>(), settled)
    }

    // How the parts are wired, where Android's installer cannot run.
    @Test fun androidsAnswerAsksAndTheAppsScreenSaysWhereItIs() {
        val updates = File("src/main/kotlin/tv/roxy/tv/data/Updates.kt").readText()
        val at = updates.indexOf("PackageInstaller.STATUS_PENDING_USER_ACTION -> {")
        val branch = updates.substring(at, updates.indexOf("PackageInstaller.STATUS_SUCCESS", at))
        assertEquals("not offered again when Android says it will ask", false, "\n                    settle(ready)\n" in branch)
        assertEquals(true, "ask.opened(ready)" in branch && "ask.neverShown(ready)" in branch)
        val activity = File("src/main/kotlin/tv/roxy/tv/MainActivity.kt").readText()
        assertEquals(true, "updates.appBack()" in activity.substring(activity.indexOf("override fun onResume()"), activity.indexOf("override fun onResume()") + 400))
        assertEquals(true, "updates.appLeft()" in activity.substring(activity.indexOf("override fun onPause()"), activity.indexOf("override fun onPause()") + 200))
    }
}
