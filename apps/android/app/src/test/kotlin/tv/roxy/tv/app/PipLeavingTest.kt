package tv.roxy.tv.app

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import tv.roxy.tv.MainActivity
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Going into the PiP window, the system shrinks the app's whole window and crops it to the
 * picture only gradually: whatever lies over the picture stays over it on the way. While
 * the app may be being left with a video playing ([MainActivity.pipLeaving]) the player's
 * own layers are off and the windows the page opened over itself close. The Home gesture
 * says nothing to the app but "your window lost the focus", which a screenshot, the
 * notification shade and the swipe to the recent apps say too: so the page itself is left
 * as it is (PageStaysDrawnTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PipLeavingTest {
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private val page = Any()
    private val box = Rect(0, 128, 1440, 938)
    private var controlsHidden = 0

    @Before fun setUp() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        // Signed out, whatever ran before this class: the store a sign-in is kept in is one
        // per process, so a test that signed in to its stand-in server leaves the app
        // signed in to a server that is gone. Its Home then draws a loading circle for
        // good, and setup() below, which runs the main thread until nothing is left to
        // do, never came back (seen 2026-12-14: this class after ReachabilityTest).
        kotlinx.coroutines.runBlocking { tv.roxy.tv.RoxyApp.get(context).prefs.clearSession() }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity = controller.get()
        activity.claimPip(page) { controlsHidden++ }
    }

    private fun playing(on: Boolean) = activity.updatePip(page, on, box)
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    /** The launcher is already shrinking the app when this arrives: no waiting when nothing of the app's own can have the focus. */
    @Test fun theWindowLosingTheFocusWithAVideoPlayingIsLeaving() {
        playing(true)
        controller.windowFocusChanged(false)
        assertTrue("the controls go at once", controlsHidden == 1)
        assertTrue("and so does the page", activity.pipLeaving)
        pass(500)
        assertTrue(activity.pipLeaving)
        // Not left after all (the gesture was called off, the notification shade closed).
        controller.windowFocusChanged(true)
        assertFalse(activity.pipLeaving)
        pass(500)
        assertFalse("no late look undoes that", activity.pipLeaving)
    }

    @Test fun pausedThereIsNoPipWindowToLeaveFor() {
        playing(false)
        controller.windowFocusChanged(false)
        pass(500)
        assertFalse(activity.pipLeaving)
        assertTrue("nor do the controls go", controlsHidden == 0)
        controller.pause()
        assertFalse(activity.pipLeaving)
    }

    /** A menu, a sheet or the settings page of the app's own is a window too: the page is still in use, and must not blink. */
    @Test fun aWindowOfTheAppsOwnTakingTheFocusIsNotLeaving() {
        playing(true)
        val dialog = android.app.Dialog(activity)
        dialog.setContentView(android.view.View(activity))
        dialog.show()
        shadowOf(Looper.getMainLooper()).idle()
        controller.windowFocusChanged(false)
        assertFalse("not even for a moment", activity.pipLeaving)
        // The system hands the focus to the dialog's window (Robolectric does not by itself).
        val root = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(dialog.window!!.decorView, "getViewRootImpl")
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any?>(root, "windowFocusChanged", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the test's dialog has the focus", dialog.window!!.decorView.hasWindowFocus())
        pass(500)
        assertFalse(activity.pipLeaving)
        dialog.dismiss()
    }

    /**
     * With a window of the app's own up beside the page, one that takes no focus (a
     * tooltip), the focus going to something else is seen at the look a moment later: it
     * is not a window on its way to having the focus, and is not waited for.
     */
    @Test fun withAWindowOfTheAppsOwnUpLeavingIsSeenAMomentLater() {
        playing(true)
        val dialog = android.app.Dialog(activity)
        dialog.window!!.addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dialog.setContentView(android.view.View(activity))
        dialog.show()
        shadowOf(Looper.getMainLooper()).idle()
        controller.windowFocusChanged(false) // the launcher has it
        assertFalse(activity.pipLeaving)
        pass(60)
        assertTrue(activity.pipLeaving)
        dialog.dismiss()
    }

    /** Gives a window the focus, or takes it away, as the system does (Robolectric does not by itself). */
    private fun focus(dialog: android.app.Dialog, has: Boolean) {
        val root = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(dialog.window!!.decorView, "getViewRootImpl")
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any?>(root, "windowFocusChanged", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, has))
        shadowOf(Looper.getMainLooper()).idle()
        // What the teller inside one of the app's windows does when the window loses the
        // focus it had (TellsWhenUnfocused; it has a test of its own, TellsWhenUnfocusedTest).
        if (has) hadFocus += dialog
        else if (dialog in telling && hadFocus.remove(dialog)) activity.ownWindowLostFocus(dialog.window!!.decorView)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val telling = mutableSetOf<android.app.Dialog>()
    private val hadFocus = mutableSetOf<android.app.Dialog>()

    /**
     * A window the page opens over itself, as the app's are: with the teller in it, which
     * passes on to the activity that the window has lost the focus it had (see [focus]).
     */
    private fun shown(): android.app.Dialog = android.app.Dialog(activity).also {
        it.setContentView(android.view.View(activity))
        it.show()
        telling += it
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** One that says nothing (a window of some library's, a phone that does not tell). */
    private fun silent(): android.app.Dialog = android.app.Dialog(activity).also {
        it.setContentView(android.view.View(activity))
        it.show()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * File info open over a playing video, then the Home gesture: the focus goes from the
     * DIALOG to the launcher, and the page's own window, which lost it to the dialog long
     * before, hears nothing. The app went into the PiP window with the dialog over the
     * picture. It keeps looking while a window of its own holds the focus.
     */
    @Test fun leftWithAWindowOfTheAppsOwnOpenIsSeen() {
        playing(true)
        val info = shown()
        controller.windowFocusChanged(false) // the page's window, to the dialog
        focus(info, true)
        pass(2000) // read for a while
        assertFalse(activity.pipLeaving)
        focus(info, false) // the Home gesture
        pass(40)
        assertFalse("not at the first sight of it: see the next test", activity.pipLeaving)
        pass(260)
        assertTrue("the app is being left, and knows", activity.pipLeaving)
        info.dismiss()
    }

    /**
     * The menu to the dialog it opens ("File info"): the system takes the focus from the
     * menu when the dialog is asked for and gives it to the dialog once that is drawn,
     * frames later. Nobody of the app's has it in between, and that is not being left:
     * the page must not blink, and the dialog must not be closed as it opens.
     */
    @Test fun aWindowThatIsStillOpeningIsWaitedFor() {
        playing(true)
        val menu = shown()
        controller.windowFocusChanged(false)
        focus(menu, true)
        pass(300)
        val info = shown() // made, not drawn yet
        focus(menu, false)
        repeat(18) { pass(10); assertFalse("no look in between takes it for leaving", activity.pipLeaving) } // a slow one: 180 ms
        focus(info, true)
        menu.dismiss()
        pass(1000)
        assertFalse(activity.pipLeaving)
        // And from there the app can still be left.
        focus(info, false)
        pass(300)
        assertTrue(activity.pipLeaving)
        info.dismiss()
    }

    /** The page to a menu that is slow to come up: the same wait, where the page used to go blank until the menu had the focus. */
    @Test fun aMenuSlowToOpenDoesNotBlankThePage() {
        playing(true)
        val menu = shown()
        controller.windowFocusChanged(false)
        repeat(20) { pass(10); assertFalse(activity.pipLeaving) }
        focus(menu, true)
        pass(500)
        assertFalse(activity.pipLeaving)
        menu.dismiss()
    }

    /** A window that never gets the focus it should is not waited for for ever: the app is left with it open, and knows. */
    @Test fun aWindowThatNeverGetsTheFocusDoesNotHoldItUp() {
        playing(true)
        val info = shown()
        controller.windowFocusChanged(false)
        focus(info, true)
        pass(300)
        val late = shown() // asked for at the very moment of the Home gesture: the launcher has the focus, it never will
        focus(info, false)
        pass(MainActivity.OPENING_MS - 100)
        assertFalse("waited for", activity.pipLeaving)
        pass(400)
        assertTrue("but not for ever", activity.pipLeaving)
        late.dismiss(); info.dismiss()
    }

    /** A window of the app's closes: for an instant nobody has the focus, before the page's own window is told it has it back. */
    @Test fun aWindowClosingIsNotLeaving() {
        playing(true)
        val info = shown()
        controller.windowFocusChanged(false)
        focus(info, true)
        pass(340) // the next look is 10 ms off
        info.dismiss()
        pass(20) // it falls here
        assertFalse(activity.pipLeaving)
        controller.windowFocusChanged(true)
        pass(500)
        assertFalse(activity.pipLeaving)
    }

    /** Away to the recent apps and back with File info still open: the dialog has the focus again, the page's window is told nothing. */
    @Test fun backWithAWindowStillOpenTheLookingGoesOn() {
        playing(true)
        val info = shown()
        controller.windowFocusChanged(false)
        focus(info, true)
        pass(300)
        focus(info, false)
        controller.pause()
        pass(1000)
        assertFalse("paused outside PiP: not on the way into it", activity.pipLeaving)
        controller.resume()
        focus(info, true)
        pass(1000)
        assertFalse(activity.pipLeaving)
        focus(info, false) // now the Home gesture
        pass(300)
        assertTrue(activity.pipLeaving)
        info.dismiss()
    }

    /**
     * An open window costs nothing while nothing happens: the app is told by the window
     * when the focus leaves it. (It used to look ten times a second for as long as a
     * menu or File info was open over a playing video.)
     */
    @Test fun anOpenWindowIsNotWatchedByTheClock() {
        playing(true)
        val info = shown()
        controller.windowFocusChanged(false)
        focus(info, true)
        pass(500) // the looks that follow the page's own window losing the focus
        val looks = activity.looksMade
        pass(5000)
        assertTrue("no look while the window is simply open (${activity.looksMade - looks} were made)", activity.looksMade == looks)
        focus(info, false) // and still the app knows at once when it is left
        pass(300)
        assertTrue(activity.pipLeaving)
        info.dismiss()
    }

    /** Nothing is looked for under an open window while the video is paused: there is no PiP window to leave for. */
    @Test fun pausedUnderAWindowOfTheAppsOwnNothingIsLookedFor() {
        playing(false)
        val info = shown()
        controller.windowFocusChanged(false)
        focus(info, true)
        pass(300)
        val looks = activity.looksMade
        focus(info, false)
        pass(1000)
        assertFalse(activity.pipLeaving)
        assertTrue("not even a look: there is no PiP window to leave for", activity.looksMade == looks)
        // It starts to play under the open window (the next episode): now it is.
        focus(info, true)
        playing(true)
        pass(300)
        focus(info, false)
        pass(300)
        assertTrue(activity.pipLeaving)
        info.dismiss()
    }

    /**
     * On every way into PiP the app is in PiP by the time it is paused. Paused outside it,
     * the app was left some other way (the recent-apps overview, a dialog of another app, the
     * screen off): the page is itself again. The overview's card for the app showed a video
     * over nothing.
     */
    @Test fun pausedOutsidePipThePageIsItselfAgain() {
        playing(true)
        controller.windowFocusChanged(false)
        assertTrue(activity.pipLeaving)
        controller.pause()
        assertFalse(activity.pipLeaving)
        pass(500)
        assertFalse("no late look sets it again", activity.pipLeaving)
        controller.resume()
        assertFalse(activity.pipLeaving)
    }

    /** Another app or a dialog coming over this one pauses it first; the focus goes after. That is not the Home gesture. */
    @Test fun aFocusLostAfterThePauseIsNotLeaving() {
        playing(true)
        controller.pause()
        controller.windowFocusChanged(false)
        pass(500)
        assertFalse(activity.pipLeaving)
        assertTrue("the controls still go: the page is not in use", controlsHidden == 1)
    }

    @Test fun aTouchOnThePageMeansItIsInUse() {
        playing(true)
        controller.windowFocusChanged(false)
        assertTrue(activity.pipLeaving)
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        activity.dispatchTouchEvent(down)
        down.recycle()
        assertFalse(activity.pipLeaving)
    }

    /** Out of the PiP window the page is all there again from the first frame: the system grows the window back with the page in it. */
    @Test fun leavingEndsWithThePipWindow() {
        playing(true)
        controller.windowFocusChanged(false)
        assertTrue(activity.pipLeaving)
        activity.onPictureInPictureModeChanged(true, Configuration(activity.resources.configuration))
        assertFalse("in the PiP window the page is the picture alone anyway", activity.pipLeaving)
        activity.onPictureInPictureModeChanged(false, Configuration(activity.resources.configuration))
        assertFalse(activity.pipLeaving)
    }

    @Test fun aPageThatHasGoneLeavesNothingSet() {
        playing(true)
        controller.windowFocusChanged(false)
        assertTrue(activity.pipLeaving)
        activity.clearPip(page)
        assertFalse(activity.pipLeaving)
    }

    /** What the app goes by for Back on its first page with the player docked (PhoneRoot): a video is playing. */
    @Test fun theActivitySaysWhetherAVideoIsPlaying() {
        assertFalse(activity.pipArmed)
        playing(true)
        assertTrue(activity.pipArmed)
        playing(true) // said again, with nothing new to send to the system
        assertTrue(activity.pipArmed)
        playing(false)
        assertFalse("paused", activity.pipArmed)
        playing(true)
        activity.clearPip(page)
        assertFalse("the player has gone", activity.pipArmed)
        playing(true)
        assertFalse("and its last words are not heard", activity.pipArmed)
        // Another page's player takes the settings over: nothing is playing until it says so.
        activity.claimPip(page) {}
        playing(true)
        activity.claimPip(Any()) {}
        assertFalse(activity.pipArmed)
    }

    // ---- the page (it needs the app's server and player to run: its source is read) ----

    private val pageSource = File("src/main/kotlin/tv/roxy/tv/ui/phone/PhoneEpisode.kt").readText()

    /** What lies over the picture goes; the page does not (that it stays drawn: PageStaysDrawnTest). */
    @Test fun thePlayersOwnLayersGoWhileLeaving() {
        assertTrue("goingToPip is the activity's word", "val goingToPip = main?.pipLeaving == true" in pageSource)
        assertTrue("the player's own layers go at once", "override val inPip: Boolean get() = mainActivity?.inPip == true || mainActivity?.pipLeaving == true" in pageSource)
    }

    /** The layout is not what changes: the system crops the shrinking window to where the picture is in it. */
    @Test fun thePageKeepsItsLayoutWhileLeaving() {
        assertTrue("val full = landscape || inPip" in pageSource)
        assertTrue("val inPip = main?.inPip == true\n" in pageSource)
    }
}
