package com.watchparty.app.core.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.DeviceInstallTracker
import com.watchparty.app.core.push.FcmTokenManager
import com.watchparty.app.core.push.WatchPartyFirebase
import java.util.concurrent.TimeUnit

/**
 * Android-safe 15-minute periodic background heartbeat (WorkManager minimum interval).
 * Refreshes `/deviceInstalls/{installId}` and FCM registration even after the app is
 * swiped from Recents or the phone reboots, without running an idle foreground service.
 */
class DeviceHeartbeatWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "DeviceHeartbeatWorker"
        private const val UNIQUE_WORK = "watchparty_device_heartbeat"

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
    }

    override suspend fun doWork(): Result {
        val appCtx = applicationContext
        return try {
            AppSettingsStore.init(appCtx)
            AppSettingsStore.awaitLoaded()
            val auth = WatchPartyFirebase.auth(appCtx)
            val firestore = WatchPartyFirebase.firestore(appCtx)
            if (auth?.currentUser == null || firestore == null) {
                return Result.success()
            }
            val ok = DeviceInstallTracker.checkInNow(
                appContext = appCtx,
                firestore = firestore,
                auth = auth,
                force = true,
            )
            FcmTokenManager.refreshAndSync(appCtx)
            if (ok) Result.success() else Result.retry()
        } catch (t: Throwable) {
            Log.w(TAG, "Heartbeat retry scheduled: ${t.message}")
            Result.retry()
        }
    }
}
