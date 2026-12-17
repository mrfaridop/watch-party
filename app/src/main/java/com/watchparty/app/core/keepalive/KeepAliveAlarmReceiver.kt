package com.watchparty.app.core.keepalive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.watchparty.app.core.sync.DeviceHeartbeatWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fires from [KeepAliveAlarm] to unfreeze or restart [PresenceService] after a Recents swipe
 * or HyperOS RAM boost, immediately refreshes `/deviceInstalls` + pending invites under `goAsync()`,
 * and arms the next watchdog alarm and WorkManager expedited fallback.
 */
class KeepAliveAlarmReceiver : BroadcastReceiver() {

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        KeepAliveAlarm.schedule(app, KeepAliveAlarm.PERIOD_MS)
        KeepAliveJobService.schedule(app)
        DeviceHeartbeatWorker.schedulePeriodic(app)

        try {
            PresenceService.start(app)
        } catch (_: Throwable) {
        }

        val pendingResult = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(8_500L) {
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
                pendingResult.finish()
            }
        }
    }
}
