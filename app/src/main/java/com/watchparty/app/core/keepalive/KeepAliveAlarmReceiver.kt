package com.watchparty.app.core.keepalive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.watchparty.app.core.sync.DeviceHeartbeatWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fires from [KeepAliveAlarm] to unfreeze or restart [PresenceService] after a Recents swipe
 * or HyperOS RAM boost, acquires a partial WakeLock synchronously before `goAsync()` so the CPU
 * cannot sleep mid-handoff, immediately refreshes `/deviceInstalls` + pending invites, and
 * re-arms the next watchdog alarm and WorkManager expedited fallback.
 */
class KeepAliveAlarmReceiver : BroadcastReceiver() {

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val RECEIVER_WAKELOCK_MS = 12_000L
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:AlarmReceiver")?.apply {
                setReferenceCounted(false)
                acquire(RECEIVER_WAKELOCK_MS)
            }
        } catch (_: Throwable) {
            null
        }

        KeepAliveAlarm.schedule(app, KeepAliveAlarm.PERIOD_MS)
        KeepAliveJobService.schedule(app)
        DeviceHeartbeatWorker.schedulePeriodic(app)

        if (!PresenceService.isRunning()) {
            try {
                PresenceService.start(app)
            } catch (_: Throwable) {
            }
        }

        val pendingResult = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(9_000L) {
                    BackgroundPresenceSync.syncAndCheckInvites(
                        context = app,
                        forceCheckin = true,
                        checkInvites = true,
                    )
                }
                if (!PresenceService.isRunning()) {
                    DeviceHeartbeatWorker.runExpeditedNow(app)
                }
            } finally {
                try {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                } catch (_: Throwable) {
                }
                pendingResult.finish()
            }
        }
    }
}
