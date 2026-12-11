package com.watchparty.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight microphone foreground service so Android 14+ (targetSdk 34) never silences
 * active WebRTC voice chat when the app is minimized, in Picture-in-Picture, or screen-off.
 */
class VoiceForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "watchparty_voice_call"
        private const val NOTIF_ID = 4102
        private const val EXTRA_GEN = "gen"

        private val serviceGen = AtomicLong(0L)
        @Volatile private var activeGen = 0L
        @Volatile private var isForegroundStarted = false
        @Volatile private var stopRequested = false

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val gen = serviceGen.incrementAndGet()
            activeGen = gen
            stopRequested = false
            val intent = Intent(appCtx, VoiceForegroundService::class.java).apply {
                putExtra(EXTRA_GEN, gen)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            serviceGen.incrementAndGet()
            stopRequested = true
            if (!isForegroundStarted) {
                return
            }
            try {
                appCtx.stopService(Intent(appCtx, VoiceForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val intentGen = intent?.getLongExtra(EXTRA_GEN, activeGen) ?: activeGen
        ensureChannel()
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            102,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setContentTitle("Watch Party Voice Active")
            .setContentText("Mic active for Watch Party voice chat")
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pi)
            .build()

        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPerm) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
            isForegroundStarted = true
        } catch (_: Throwable) {
            isForegroundStarted = false
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val isStale = stopRequested || intentGen < serviceGen.get()
        if (!hasMicPerm || isStale) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Watch Party Voice",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps microphone active during Watch Party voice chat"
                    setSound(null, null)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    override fun onDestroy() {
        isForegroundStarted = false
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
