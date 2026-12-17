package com.watchparty.app.core.keepalive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Fires from [KeepAliveAlarm] to restart [PresenceService] after an OEM cleaner/RAM boost,
 * then re-arms the next periodic alarm and ensures [KeepAliveJobService] is queued.
 */
class KeepAliveAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        try {
            PresenceService.start(app)
        } catch (_: Throwable) {
        }
        KeepAliveAlarm.schedule(app)
        KeepAliveJobService.schedule(app)
    }
}
