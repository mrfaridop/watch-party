package com.watchparty.app.core.keepalive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Exact alarm watchdog matching DuoCall's survival architecture.
 * Lives in the system alarm queue, survives process death from OEM RAM boosters,
 * and brings [PresenceService] back in seconds ([QUICK_MS]) or on the 15-minute cycle.
 */
object KeepAliveAlarm {
    const val PERIOD_MS = 15L * 60L * 1000L
    const val QUICK_MS = 3_000L
    private const val REQ = 4715

    fun schedule(context: Context, delayMs: Long = PERIOD_MS) {
        try {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = pending(appCtx)
            val at = System.currentTimeMillis() + delayMs.coerceAtLeast(1_000L)
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (_: Throwable) {
        }
    }

    fun cancel(context: Context) {
        try {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            am.cancel(pending(appCtx))
        } catch (_: Throwable) {
        }
    }

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, KeepAliveAlarmReceiver::class.java)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(context, REQ, intent, flags)
    }
}
