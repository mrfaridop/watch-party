package com.watchparty.app.core.keepalive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.firebase.firestore.ListenerRegistration
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.DeviceInstallTracker
import com.watchparty.app.IncomingRoomInvite
import com.watchparty.app.MainActivity
import com.watchparty.app.R
import com.watchparty.app.RoomInviteNotifier
import com.watchparty.app.ServerClock
import com.watchparty.app.core.push.FcmTokenManager
import com.watchparty.app.core.push.WatchPartyFirebase
import com.watchparty.app.core.sync.GroupRoomManager
import com.watchparty.app.core.sync.OutboxSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * DuoCall-style always-on background service for Watch Party:
 * - Runs as a silent low-importance `specialUse` foreground service with `START_STICKY`
 *   and `stopWithTask="false"`.
 * - Keeps `/deviceInstalls/{installId}` online via a 150s heartbeat (with a short 10s
 *   partial wake lock per tick so Doze does not drop the write).
 * - Keeps `pairInvites` and `groupInvites` Firestore listeners alive after Recents swipe
 *   so incoming calls still ring even before server-side FCM v1 is deployed.
 * - On task removal or unexpected destroy (OEM RAM boost / cleaner), schedules a 3-second
 *   exact alarm via [KeepAliveAlarm] plus the 15-minute [KeepAliveJobService] watchdog.
 */
class PresenceService : Service() {

    companion object {
        private const val TAG = "WatchPartyPresence"
        const val CHANNEL_ID = "watchparty_presence_v1"
        const val ACTION_SYNC_NOW = "com.watchparty.app.core.keepalive.SYNC_NOW"
        private const val NOTIF_ID = 4716
        private const val HEARTBEAT_INTERVAL_MS = 150_000L
        private const val TICK_WAKELOCK_MS = 10_000L
        private const val INVITE_TTL_MS = 120_000L
        private const val INVITE_FUTURE_SKEW_MS = 30_000L

        @Volatile
        private var sRunning = false

        private val _runningFlow = MutableStateFlow(false)
        val runningFlow: StateFlow<Boolean> = _runningFlow.asStateFlow()

        @Volatile
        var activeRoomCode: String? = null

        fun isRunning(): Boolean = sRunning

        fun start(context: Context) {
            if (sRunning) return
            val app = context.applicationContext
            val i = Intent(app, PresenceService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(i)
                } else {
                    app.startService(i)
                }
            } catch (t: Throwable) {
                try {
                    app.startService(i)
                } catch (inner: Throwable) {
                    Log.w(TAG, "PresenceService start deferred: ${inner.message ?: t.message}")
                }
            }
        }

        fun syncAccountNow(context: Context) {
            if (!sRunning) return
            val app = context.applicationContext
            try {
                app.startService(
                    Intent(app, PresenceService::class.java).setAction(ACTION_SYNC_NOW),
                )
            } catch (_: Throwable) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var pairListener: ListenerRegistration? = null
    private var listeningEmail: String = ""
    @Volatile
    private var startRejected = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        RoomInviteNotifier.ensureChannel(this)
        AppSettingsStore.init(this)
        KeepAliveJobService.schedule(this)
        KeepAliveAlarm.schedule(this)
        sRunning = false
        _runningFlow.value = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = buildNotification()
        var foregroundStarted = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                ServiceCompat.startForeground(this, NOTIF_ID, notification, 0)
            }
            foregroundStarted = true
        } catch (_: Throwable) {
            try {
                startForeground(NOTIF_ID, notification)
                foregroundStarted = true
            } catch (t: Throwable) {
                Log.w(TAG, "startForeground failed: ${t.message}")
            }
        }
        if (!foregroundStarted) {
            startRejected = true
            sRunning = false
            _runningFlow.value = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startRejected = false
        sRunning = true
        _runningFlow.value = true
        KeepAliveJobService.schedule(this)
        if (intent?.action == ACTION_SYNC_NOW || heartbeatJob?.isActive != true) {
            startHeartbeatAndListeners()
        }
        return START_STICKY
    }

    private fun startHeartbeatAndListeners() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive) {
                runHeartbeatTick(refreshExtras = (tick == 0 || tick % 4 == 0))
                tick++
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private suspend fun runHeartbeatTick(refreshExtras: Boolean) {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:PresenceTick")?.apply {
                setReferenceCounted(false)
                acquire(TICK_WAKELOCK_MS)
            }
        } catch (_: Throwable) {
            null
        }
        try {
            val appCtx = applicationContext
            AppSettingsStore.init(appCtx)
            AppSettingsStore.awaitLoaded()
            val auth = WatchPartyFirebase.auth(appCtx)
            val firestore = WatchPartyFirebase.firestore(appCtx)
            val user = auth?.currentUser
            if (user != null && firestore != null) {
                val email = user.email?.trim()?.lowercase().orEmpty()
                if (email.isNotBlank()) {
                    ensureInviteListeners(email)
                }
                DeviceInstallTracker.checkInNow(
                    appContext = appCtx,
                    firestore = firestore,
                    auth = auth,
                    force = true,
                )
            } else {
                detachPairListener()
            }
            if (refreshExtras) {
                OutboxSyncWorker.enqueue(appCtx)
                FcmTokenManager.refreshAndSync(appCtx)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Heartbeat tick error: ${t.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureInviteListeners(myEmail: String) {
        val cleanEmail = myEmail.trim().lowercase()
        if (cleanEmail.isBlank()) return
        GroupRoomManager.startListening(applicationContext, cleanEmail)
        if (listeningEmail == cleanEmail && pairListener != null) return
        detachPairListener()
        val firestore = WatchPartyFirebase.firestore(applicationContext) ?: return
        listeningEmail = cleanEmail
        try {
            pairListener = firestore.collection("pairInvites")
                .whereArrayContains("memberEmails", cleanEmail)
                .limit(20)
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null) return@addSnapshotListener
                    val nowMs = ServerClock.nowMs()
                    for (doc in snap.documents) {
                        val roomCode = doc.getString("roomCode")?.trim()?.uppercase().orEmpty()
                        if (roomCode.length != 12) continue
                        val inviteStatus = doc.getString("inviteStatus")?.trim().orEmpty()
                        val inviteId = doc.getString("inviteId")?.trim().orEmpty()
                        val inviteByEmail = doc.getString("inviteByEmail")?.trim()?.lowercase().orEmpty()
                        val inviteByName = doc.getString("inviteByName")?.trim().orEmpty().ifBlank { "Friend" }
                        val inviteAtMs = doc.getLong("inviteAtMs") ?: 0L
                        val docUpdatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L

                        val ageMs = nowMs - inviteAtMs
                        val notStaleByDoc = !ServerClock.calibrated || docUpdatedAtMs <= 0L ||
                            (nowMs - docUpdatedAtMs) <= 180_000L
                        val fresh = inviteStatus == "ringing" &&
                            inviteId.isNotBlank() &&
                            inviteByEmail.isNotBlank() &&
                            inviteByEmail != cleanEmail &&
                            inviteAtMs > 0L &&
                            ageMs in -INVITE_FUTURE_SKEW_MS..INVITE_TTL_MS &&
                            notStaleByDoc &&
                            activeRoomCode != roomCode

                        if (fresh && RoomInviteNotifier.claimInviteNotification(roomCode, inviteId)) {
                            RoomInviteNotifier.showIncomingInviteNotification(
                                context = applicationContext,
                                invite = IncomingRoomInvite(
                                    inviteId = inviteId,
                                    roomCode = roomCode,
                                    fromEmail = inviteByEmail,
                                    fromName = inviteByName,
                                    inviteAtMs = inviteAtMs,
                                    isGroup = false,
                                ),
                            )
                        } else if (inviteStatus != "ringing" &&
                            RoomInviteNotifier.releaseInviteNotification(roomCode, inviteId)
                        ) {
                            RoomInviteNotifier.cancelNotification(applicationContext, roomCode)
                        }
                    }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "pairInvites background listener skipped: ${t.message}")
        }
    }

    private fun detachPairListener() {
        try {
            pairListener?.remove()
        } catch (_: Throwable) {
        }
        pairListener = null
        listeningEmail = ""
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Stay alive after Recents swipe: arm quick 3s restart alarm + backup JobScheduler watchdog.
        KeepAliveJobService.schedule(this)
        KeepAliveAlarm.schedule(this, KeepAliveAlarm.QUICK_MS)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        sRunning = false
        _runningFlow.value = false
        heartbeatJob?.cancel()
        heartbeatJob = null
        detachPairListener()
        scope.cancel()
        // If an OEM cleaner / RAM boost killed us (and FGS was not rejected), come back in ~3 seconds.
        try {
            if (startRejected) {
                KeepAliveAlarm.schedule(this, KeepAliveAlarm.PERIOD_MS)
            } else {
                KeepAliveAlarm.schedule(this, KeepAliveAlarm.QUICK_MS)
            }
        } catch (_: Throwable) {
        }
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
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

    private fun buildNotification(): Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            40,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setColor(0xFF00A884.toInt())
            .setContentTitle("Watch Party active")
            .setContentText("Ready for room invites & background sync")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
