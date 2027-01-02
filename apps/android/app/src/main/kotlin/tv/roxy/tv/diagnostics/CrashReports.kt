package tv.roxy.tv.diagnostics

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.BuildConfig
import tv.roxy.tv.api.RoxyApi
import java.io.File

/**
 * Keeps the last crash: an uncaught exception's stack trace is written to a file before
 * the process dies, and the next launch sends it to the server (POST /v1/diagnostics/crash,
 * which logs it) and deletes it. Nothing leaves the home network.
 */
object CrashReports {
    private fun file(context: Context) = File(context.filesDir, "last-crash.txt")

    /** What was told of a crash before the app: told after it. Asked once, so that no handler of ours is ever behind another. */
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    /** (The process keeps what it is given here, so no app is in it: a unit-test run makes one for every test, and kept them all.) */
    fun install(context: Context) {
        val to = file(context)
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                to.writeText(
                    "Roxy TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.APPLICATION_ID}\n" +
                        "${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                        "thread ${thread.name}\n\n" + error.stackTraceToString().take(60_000),
                )
            }
            before?.uncaughtException(thread, error)
        }
    }

    /** Sends a crash saved by an earlier run, once the app knows its server. */
    fun sendPending(context: Context, api: RoxyApi, scope: CoroutineScope) {
        val f = file(context)
        if (!f.exists()) return
        scope.launch(Dispatchers.IO) {
            val text = runCatching { f.readText() }.getOrNull() ?: return@launch
            runCatching { api.reportCrash(text) }
                .onSuccess { f.delete(); Timber.i("crash report sent") }
                .onFailure { Timber.w("crash report not sent: %s", it.message) }
        }
    }
}
