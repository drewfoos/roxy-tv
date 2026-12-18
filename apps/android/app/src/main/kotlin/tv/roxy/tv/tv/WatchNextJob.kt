package tv.roxy.tv.tv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp

/**
 * The launcher's Watch Next row brought in line with the server every hour while the TV is
 * on a network, whether the app runs or not: what was watched on the phone or the web
 * meanwhile shows there (WatchNext.sync). Android runs it, and backs off when it fails.
 * Not kept across a restart of the TV (that would need the boot permission): the app's next
 * start makes it again.
 */
class WatchNextJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = RoxyApp.get(this)
        work = app.scope.launch {
            var stopped = false
            try {
                WatchNext.sync(app)
            } catch (t: kotlinx.coroutines.CancellationException) {
                stopped = true
                throw t
            } catch (t: Throwable) {
                Timber.w("watch next: hourly sync failed (%s)", t.message)
            } finally {
                if (!stopped) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true // asked again later
    }

    companion object {
        /** The job's number with Android's scheduler ("WN"). */
        const val JOB_ID = 0x574E
        const val EVERY_MS = 60 * 60_000L

        /** Asked for once (a job that is there already is left as it is: asking again would restart its hour). TV only. */
        fun schedule(context: Context) {
            if (!WatchNext.supported(context)) return
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (runCatching { jobs.getPendingJob(JOB_ID) }.getOrNull() != null) return
            runCatching {
                jobs.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(context, WatchNextJob::class.java))
                        .setPeriodic(EVERY_MS)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .build(),
                )
            }.onFailure { Timber.w("watch next: hourly sync not scheduled (%s)", it.message) }
        }
    }
}
