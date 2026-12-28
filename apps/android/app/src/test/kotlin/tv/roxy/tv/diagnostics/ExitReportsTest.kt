package tv.roxy.tv.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset

/**
 * Exits that leave no crash file (an ANR, a native crash in libmpv, a kill for memory while
 * the app was in use, Android 17's memory limiter) reach the server with the next start, as
 * one report through the crash report's way, each once (six-area audit L6). Ordinary ends
 * (the person's swipe, an update, a cached app put away for memory) are left out, and a Java
 * crash is the crash file's. (Not in the app itself: signed in, it sends its own exits at its
 * start, and an exit's trace can be read once: the app now and then had it before the test.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ExitReportsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val am = context.getSystemService(ActivityManager::class.java)
    private val now = 1_800_000_000_000L
    private val sent = mutableListOf<String>()

    private fun add(minutesAgo: Long, reason: Int, importance: Int = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, description: String? = null, trace: ByteArray? = null, pssKb: Long = 0) {
        shadowOf(am).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.packageName).setPid(4000 + sent.size)
                .setTimestamp(now - minutesAgo * 60_000).setReason(reason).setImportance(importance).setPss(pssKb)
                .apply { if (description != null) setDescription(description) }
                .apply { if (trace != null) setTraceInputStream(trace.inputStream()) }
                .build(),
        )
    }

    private fun send(at: Long = now, fail: Boolean = false): Int = runBlocking {
        ExitReports.sendNew(context, now = at) { if (fail) throw java.io.IOException("HTTP 429") else sent += it }
    }

    @Test fun whatWentWrongIsReportedOnceAsOneReport() {
        add(50, ApplicationExitInfo.REASON_USER_REQUESTED)
        add(40, ApplicationExitInfo.REASON_ANR, description = "Input dispatching timed out", trace = ANR_DUMP.toByteArray())
        add(30, ApplicationExitInfo.REASON_LOW_MEMORY, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE, pssKb = 265 * 1024)
        add(25, ApplicationExitInfo.REASON_LOW_MEMORY, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        add(20, ApplicationExitInfo.REASON_CRASH)
        add(10, ApplicationExitInfo.REASON_OTHER, importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED, description = "MemoryLimiter:AnonSwap 512MB")
        add(5, ApplicationExitInfo.REASON_PACKAGE_UPDATED)

        assertEquals(3, send())
        val report = sent.single()
        assertTrue(report, report.contains("not responding (ANR)"))
        assertTrue("the main thread's stack", report.contains("at tv.roxy.tv.player.MpvCalls.ask"))
        assertFalse("not the other threads", report.contains("OkHttp"))
        assertTrue(report, report.contains("killed for low memory, foreground service, pss 265 MB"))
        assertTrue(report, report.contains("killed by the memory limiter"))
        assertEquals("only the three", 3, report.lines().count { it.startsWith("- ") })

        assertEquals("each once", 0, send(at = now + 60_000))
        assertEquals(1, sent.size)
    }

    @Test fun aReportTheServerDidNotTakeIsSentAtTheNextStart() {
        add(5, ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(0, send(fail = true))
        assertEquals(1, send())
        assertTrue(sent.single().contains("native crash"))
    }

    @Test fun theFirstLookGoesBackAWeek() {
        add(8 * 24 * 60, ApplicationExitInfo.REASON_ANR)
        add(6 * 24 * 60, ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(1, send())
        assertFalse(sent.single().contains("ANR"))
    }

    @Test fun nothingToSayNothingSent() {
        add(5, ApplicationExitInfo.REASON_USER_REQUESTED)
        add(4, ApplicationExitInfo.REASON_EXIT_SELF)
        assertEquals(0, send())
        assertTrue(sent.isEmpty())
    }

    // ---- the rules, by themselves

    private fun exit(reason: Int, importance: Int = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, description: String? = null) =
        ExitReports.Exit(at = now, reason = reason, importance = importance, description = description)

    @Test fun whichExitsAreReported() {
        val cached = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        val service = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
        assertTrue(ExitReports.reportable(exit(ApplicationExitInfo.REASON_ANR, cached)))
        assertTrue(ExitReports.reportable(exit(ApplicationExitInfo.REASON_CRASH_NATIVE, cached)))
        assertTrue(ExitReports.reportable(exit(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE)))
        assertTrue(ExitReports.reportable(exit(ExitReports.REASON_MEMORY_LIMITER, cached)))
        assertTrue(ExitReports.reportable(exit(ApplicationExitInfo.REASON_OTHER, cached, "MemoryLimiter:AnonSwap")))
        assertFalse("a swipe from the recent apps", ExitReports.reportable(exit(ApplicationExitInfo.REASON_OTHER, cached, "remove task")))
        assertTrue("music playing in the background", ExitReports.reportable(exit(ApplicationExitInfo.REASON_LOW_MEMORY, service)))
        assertFalse("a cached app put away", ExitReports.reportable(exit(ApplicationExitInfo.REASON_LOW_MEMORY, cached)))
        assertTrue(ExitReports.reportable(exit(ApplicationExitInfo.REASON_SIGNALED, service)))
        assertFalse(ExitReports.reportable(exit(ApplicationExitInfo.REASON_SIGNALED, cached)))
        assertFalse("the crash file's", ExitReports.reportable(exit(ApplicationExitInfo.REASON_CRASH)))
        assertFalse(ExitReports.reportable(exit(ApplicationExitInfo.REASON_USER_STOPPED)))
        assertFalse(ExitReports.reportable(exit(ApplicationExitInfo.REASON_PACKAGE_UPDATED)))
        assertTrue("a reason a newer Android added", ExitReports.reportable(exit(18, cached)))
    }

    @Test fun anAnrSendsItsSubjectAndTheMainThreadOnly() {
        val head = ExitReports.anrHead(ANR_DUMP.lineSequence())
        assertTrue(head, head.startsWith("Subject: Input dispatching timed out"))
        assertTrue(head.contains("\"main\" prio=5 tid=1 Blocked"))
        assertTrue(head.contains("held by thread 23"))
        assertFalse(head.contains("Signal Catcher"))
        assertFalse(head.contains("OkHttp"))
    }

    @Test fun anAnrsSubjectIsSaidOnce() {
        // As Android 14 wrote it on the emulator: the description holds the subject the dump begins with.
        val subject = "Input dispatching timed out (8f1 tv.roxy.tv.debug/tv.roxy.tv.MainActivity is not responding. Waited 5001ms for MotionEvent)"
        val e = ExitReports.Exit(at = now, reason = ApplicationExitInfo.REASON_ANR, description = "user request after error: $subject", trace = { ANR_DUMP.byteInputStream() })
        val text = ExitReports.describe(e, ZoneOffset.UTC)
        assertEquals(text, 1, Regex.fromLiteral("Waited 5001ms").findAll(text).count())
        assertTrue(text.contains("\"main\" prio=5 tid=1 Blocked"))
    }

    @Test fun noSignInLeavesInAReport() {
        val text = ExitReports.scrub("GET http://host/v1/stream/x?token=abc123&x=1 Authorization: Bearer eyJhbGci.x-y_z")
        assertFalse(text, text.contains("abc123"))
        assertFalse(text, text.contains("eyJhbGci"))
        assertTrue(text.contains("x=1"))
    }

    @Test fun aNativeCrashSaysWhereFromItsTombstone() {
        val summary = ExitReports.Tombstone.summary(tombstone())
        assertNotNull(summary)
        val s = summary!!
        assertTrue(s, s.startsWith("signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x10"))
        assertTrue(s, s.contains("cause: null pointer dereference"))
        assertTrue("the crashing thread, not another", s.contains("thread \"mpv/vo\" (tid 1234):"))
        assertTrue(s, s.contains("#00 pc 000000000012ab34  libmpv.so (vo_thread+52)"))
        assertTrue(s, s.contains("#01 pc 0000000000000abc  libc.so"))
        assertFalse(s.contains("RenderThread"))
    }

    @Test fun aTombstoneThatIsNotOneSaysNothing() {
        assertEquals(null, ExitReports.Tombstone.summary(byteArrayOf(0x0a, 0x7f, 0x01)))
        assertEquals(null, ExitReports.Tombstone.summary(ByteArray(0)))
    }

    @Test fun theReportNamesTheTimeInTheDevicesZone() {
        val text = ExitReports.report(listOf(exit(ApplicationExitInfo.REASON_ANR)), since = now - 60_000, zone = ZoneOffset.ofHours(-6))
        assertTrue(text, text.contains("- 2027-01-15 02:00:00 -06:00: not responding (ANR), on screen"))
    }

    // ---- a tombstone as Android writes it (debuggerd's tombstone.proto), with fields the reader steps over

    private fun varint(v: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var x = v
        while (true) {
            if (x and 0x7fL.inv() == 0L) { out.write(x.toInt()); return out.toByteArray() }
            out.write(((x and 0x7f) or 0x80).toInt())
            x = x ushr 7
        }
    }
    private fun key(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
    private fun num(field: Int, v: Long) = key(field, 0) + varint(v)
    private fun msg(field: Int, body: ByteArray) = key(field, 2) + varint(body.size.toLong()) + body
    private fun str(field: Int, s: String) = msg(field, s.toByteArray())
    private fun fixed64(field: Int) = key(field, 1) + ByteArray(8) { 7 }

    private fun frame(relPc: Long, file: String, function: String = "", offset: Long = 0) =
        num(1, relPc) + num(2, relPc + 0x7000000000) + num(3, 0x7fff0000) + (if (function.isNotEmpty()) str(4, function) else ByteArray(0)) +
            num(5, offset) + str(6, file) + num(7, 0) + str(8, "0123456789abcdef")
    private fun thread(id: Long, name: String, vararg frames: ByteArray) =
        msg(16, num(1, id) + msg(2, num(1, id) + str(2, name) + msg(3, str(1, "x0") + num(2, 5)) + frames.fold(ByteArray(0)) { a, f -> a + msg(4, f) } + num(6, 0)))

    private fun tombstone(): ByteArray =
        num(1, 3) + str(2, "samsung/pa3q/pa3q:17/BP4A/1:user/release-keys") + str(3, "0") + str(4, "2026-12-20 05:14:03") +
            num(5, 1200) + num(6, 1234) + num(7, 10234) + str(8, "u:r:untrusted_app:s0") + str(9, "tv.roxy.tv") + num(20, 812) +
            msg(10, num(1, 11) + str(2, "SIGSEGV") + num(3, 1) + str(4, "SEGV_MAPERR") + num(8, 1) + num(9, 0x10)) +
            str(14, "") + msg(15, str(1, "null pointer dereference")) +
            thread(1200, "RenderThread", frame(0x99, "/system/lib64/libhwui.so", "draw", 4)) +
            thread(1234, "mpv/vo",
                frame(0x12ab34, "/data/app/~~abc==/tv.roxy.tv-def==/lib/arm64/libmpv.so", "vo_thread", 52),
                frame(0xabc, "/apex/com.android.runtime/lib64/bionic/libc.so")) +
            msg(17, str(1, "mapping")) + fixed64(99) + num(22, 4096)

    companion object {
        val ANR_DUMP = """
            ----- pid 4242 at 2026-12-20 05:14:03.123-0800 -----
            Cmd line: tv.roxy.tv.debug
            Subject: Input dispatching timed out (8f1 tv.roxy.tv.debug/tv.roxy.tv.MainActivity is not responding. Waited 5001ms for MotionEvent)
            Build fingerprint: 'google/sdk_gphone64_x86_64'

            DALVIK THREADS (60):
            "Signal Catcher" daemon prio=10 tid=2 Runnable
              at java.lang.Object.wait(Native method)

            "main" prio=5 tid=1 Blocked
              | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72a6c4b8 self=0xb400007
              at tv.roxy.tv.player.MpvCalls.ask(MpvCalls.kt:90)
              - waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 23
              at tv.roxy.tv.player.PlayerSession.refreshUi(PlayerSession.kt:661)

            "OkHttp http://192.168.1.125:8097/v1/stream/x" prio=5 tid=23 Native
              at java.net.SocketInputStream.read(Native method)
        """.trimIndent()
    }
}
