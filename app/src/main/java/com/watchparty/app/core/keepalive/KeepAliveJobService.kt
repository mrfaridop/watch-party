package com.watchparty.app.core.keepalive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Periodic JobScheduler watchdog (minimum 15 minutes) that restarts [PresenceService]
 * if killed, persisted across reboots via `RECEIVE_BOOT_COMPLETED`.
 * Checks `getPendingJob(JOB_ID)` before scheduling so it never cancels itself into a busy loop.
 */
class KeepAliveJobService : JobService() {

    companion object {
        private const val JOB_ID = 4714
        private const val PERIOD_MS = 15L * 60L * 1000L

        fun schedule(context: Context) {
            try {
                val appCtx = context.applicationContext
                val js = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (js.getPendingJob(JOB_ID) != null) return
                val info = JobInfo.Builder(
                    JOB_ID,
                    ComponentName(appCtx, KeepAliveJobService::class.java),
                )
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .build()
                js.schedule(info)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        PresenceService.start(this)
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
