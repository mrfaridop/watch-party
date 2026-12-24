package com.watchparty.app.core.keepalive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.watchparty.app.core.sync.DeviceHeartbeatWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Periodic JobScheduler watchdog (minimum 15 minutes) that restarts [PresenceService]
 * and immediately runs [BackgroundPresenceSync] even if background FGS start is deferred.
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    @Volatile private var jobStopped = false

    override fun onStartJob(params: JobParameters?): Boolean {
        val appCtx = applicationContext
        jobStopped = false
        KeepAliveAlarm.schedule(appCtx, KeepAliveAlarm.PERIOD_MS)
        DeviceHeartbeatWorker.schedulePeriodic(appCtx)
        PresenceService.start(appCtx, allowFallbackWorker = false)
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                withTimeoutOrNull(12_000L) {
                    BackgroundPresenceSync.syncAndCheckInvites(
                        context = appCtx,
                        forceCheckin = true,
                        checkInvites = true,
                    )
                }
            } finally {
                if (!jobStopped) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        jobStopped = true
        activeJob?.cancel()
        activeJob = null
        return false
    }

    override fun onDestroy() {
        jobStopped = true
        activeJob?.cancel()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}
