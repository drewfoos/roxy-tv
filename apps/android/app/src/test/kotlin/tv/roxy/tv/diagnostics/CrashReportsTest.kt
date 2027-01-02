package tv.roxy.tv.diagnostics

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashReportsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val was = Thread.getDefaultUncaughtExceptionHandler()

    @After fun asItWas() = Thread.setDefaultUncaughtExceptionHandler(was)

    @Test fun aCrashIsWrittenDownWithItsThread() {
        CrashReports.install(app)
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread("the one that fell"), IllegalStateException("for the test"))
        val said = File(app.filesDir, "last-crash.txt").readText()
        assertTrue(said, "thread the one that fell" in said && "IllegalStateException: for the test" in said)
    }

    // The process keeps its handler for good. Each app made in a run of the unit tests put its own before the one that
    // was there, with itself in it: all of some two thousand were kept, and the run ended for want of memory (2027-01-02).
    @Test fun noAppIsKeptByIt() {
        val gone = WeakReference(installedFor())
        CrashReports.install(app)
        for (i in 1..50) { if (gone.get() == null) break; System.gc(); Thread.sleep(20) }
        assertNull("the handler before the last one, and the app in it", gone.get())
    }

    /** (In a function of its own: nothing of this test's holds it.) */
    private fun installedFor(): Context = object : ContextWrapper(app) {}.also { CrashReports.install(it) }
}
