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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.watchparty.app.core.keepalive.PresenceService
import com.watchparty.app.core.voice.AdminLiveTalkManager
import java.util.concurrent.atomic.AtomicLong

/**
 * Hardened microphone foreground service with CPU WakeLock + Low-Latency Wi-Fi Lock so
 * Android 14+/HyperOS never silences or throttles active WebRTC voice chat when minimized,
 * in Picture-in-Picture, or screen-off.
 */
class VoiceForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "watchparty_voice_call"
        private const val NOTIF_ID = PresenceService.NOTIF_ID
        private const val EXTRA_GEN = "gen"
        private const val ACTION_TOGGLE_MUTE = "com.watchparty.app.VOICE_TOGGLE_MUTE"
        private const val MAX_WAKELOCK_MS = 12L * 60L * 60L * 1000L

        @Volatile
        var onToggleMuteFromNotification: (() -> Unit)? = null

        private val serviceGen = AtomicLong(0L)
        @Volatile private var activeGen = 0L
        @Volatile private var isForegroundStarted = false
        @Volatile private var stopRequested = false
        @Volatile private var sessionStartedAtMs = 0L

        fun isActive(): Boolean = isForegroundStarted && !stopRequested

        fun buildActiveRoomNotificationIfRunning(context: Context): android.app.Notification? {
            if (!isActive() || AdminLiveTalkManager.state.value.active) return null
            return buildRoomVoiceNotification(context.applicationContext)
        }

        private fun buildRoomVoiceNotification(context: Context): android.app.Notification {
            ensureChannelStatic(context)
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                102,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val muteIntent = Intent(context, VoiceForegroundService::class.java).apply {
                action = ACTION_TOGGLE_MUTE
            }
            val mutePi = PendingIntent.getService(
                context,
                103,
                muteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val whenMs = sessionStartedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_watchparty)
                .setColor(0xFF00A884.toInt())
                .setContentTitle("Watch Party Voice Active")
                .setContentText("Voice call active · Low-latency background mode")
                .setOngoing(true)
                .setSilent(true)
                .setUsesChronometer(true)
                .setWhen(whenMs)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(pi)
                .addAction(0, "Mute / Unmute", mutePi)
                .addAction(0, "Open", pi)
                .build()
        }

        private fun ensureChannelStatic(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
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

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireKeepAliveLocks() {
        if (wakeLock?.isHeld != true) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:VoiceCall")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKELOCK_MS)
                }
            } catch (_: Throwable) {
            }
        }
        if (wifiLock?.isHeld != true) {
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(lockMode, "WatchParty:VoiceWifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseKeepAliveLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Throwable) {
        }
        wifiLock = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // Do not resurrect a stale "Voice Active" notification/locks after process death.
            releaseKeepAliveLocks()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_TOGGLE_MUTE) {
            onToggleMuteFromNotification?.invoke()
            return START_NOT_STICKY
        }
        val intentGen = intent.getLongExtra(EXTRA_GEN, activeGen)
        if (sessionStartedAtMs <= 0L) {
            sessionStartedAtMs = System.currentTimeMillis()
        }
        ensureChannel()
        val notification = AdminLiveTalkManager.buildCurrentNotification(this)
            ?: buildRoomVoiceNotification(this)

        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPerm) {
                var mask = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                }
                mask
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
            isForegroundStarted = true
        } catch (_: Throwable) {
            try {
                val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPerm) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIF_ID, notification, fallback)
                isForegroundStarted = true
            } catch (_: Throwable) {
                isForegroundStarted = false
                releaseKeepAliveLocks()
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }

        val isStale = stopRequested || intentGen != activeGen
        if (!hasMicPerm || isStale) {
            releaseKeepAliveLocks()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        acquireKeepAliveLocks()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (stopRequested) {
            releaseKeepAliveLocks()
            stopSelf()
        }
    }

    private fun ensureChannel() = ensureChannelStatic(this)

    override fun onDestroy() {
        isForegroundStarted = false
        sessionStartedAtMs = 0L
        releaseKeepAliveLocks()
        try {
            if (PresenceService.isRunning()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                PresenceService.refreshNotification(this)
            } else {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
