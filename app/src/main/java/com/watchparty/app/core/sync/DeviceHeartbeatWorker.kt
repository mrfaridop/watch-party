package com.watchparty.app.core.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.watchparty.app.R
import com.watchparty.app.core.keepalive.BackgroundPresenceSync
import com.watchparty.app.core.keepalive.KeepAliveAlarm
import com.watchparty.app.core.keepalive.KeepAliveJobService
import com.watchparty.app.core.keepalive.PresenceService
import java.util.concurrent.TimeUnit

/**
 * WorkManager heartbeat & expedited recovery worker:
 * - `schedulePeriodic`: 15-minute network-connected background safety net.
 * - `runExpeditedNow`: immediate high-priority recovery triggered after Recents swipe,
 *   RAM boost, reboot, or FCM wakeup so device status and pending invites recover even
 *   if `startForegroundService()` was temporarily denied by Android 16.
 */
class DeviceHeartbeatWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "DeviceHeartbeatWorker"
        private const val UNIQUE_WORK = "watchparty_device_heartbeat"
        private const val UNIQUE_EXPEDITED_WORK = "watchparty_device_heartbeat_now"
        private const val WORKER_NOTIF_ID = 4717

        fun schedulePeriodic(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<DeviceHeartbeatWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(UNIQUE_WORK, ExistingPeriodicWorkPolicy.KEEP, req)
            } catch (t: Throwable) {
                Log.w(TAG, "DeviceHeartbeatWorker schedule skipped: ${t.message}")
            }
        }

        fun runExpeditedNow(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<DeviceHeartbeatWorker>()
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_EXPEDITED_WORK, ExistingWorkPolicy.REPLACE, req)
            } catch (t: Throwable) {
                Log.w(TAG, "DeviceHeartbeatWorker expedited enqueue skipped: ${t.message}")
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val appCtx = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = appCtx.getSystemService(NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(PresenceService.CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    PresenceService.CHANNEL_ID,
                    "Watch Party Background",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps Watch Party online for incoming room invites"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
        val notif: Notification = NotificationCompat.Builder(appCtx, PresenceService.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setColor(0xFF00A884.toInt())
            .setContentTitle("Watch Party sync")
            .setContentText("Checking online presence & invites")
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(WORKER_NOTIF_ID, notif)
    }

    override suspend fun doWork(): Result {
        val appCtx = applicationContext
        return try {
            KeepAliveJobService.schedule(appCtx)
            KeepAliveAlarm.schedule(appCtx, KeepAliveAlarm.PERIOD_MS)
            PresenceService.start(appCtx, allowFallbackWorker = false)
            if (com.watchparty.app.core.push.WatchPartyFirebase.auth(appCtx)?.currentUser == null) {
                return Result.success()
            }
            val ok = BackgroundPresenceSync.syncAndCheckInvites(
                context = appCtx,
                forceCheckin = true,
                checkInvites = true,
            )
            if (ok) Result.success() else Result.retry()
        } catch (t: Throwable) {
            Log.w(TAG, "Heartbeat retry scheduled: ${t.message}")
            Result.retry()
        }
    }
}
