package com.watchparty.app.core.keepalive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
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
import com.watchparty.app.core.sync.DeviceHeartbeatWorker
import com.watchparty.app.core.sync.GroupRoomManager
import com.watchparty.app.core.sync.OutboxSyncWorker
import com.watchparty.app.core.voice.AdminLiveTalkManager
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Always-on background service for Watch Party:
 * - Runs as a silent low-importance `specialUse` foreground service with `START_STICKY`
 *   and `stopWithTask="false"`.
 * - Keeps `/deviceInstalls/{installId}` online via a 60s heartbeat (well within the 4m
 *   online window) and re-arms the 2m [KeepAliveAlarm] on every tick.
 * - Listens to network reconnects + screen unlocks (`ACTION_USER_PRESENT`) so frozen
 *   Firestore gRPC streams reconnect immediately instead of staying stuck in HyperOS.
 * - Keeps `pairInvites` and `groupInvites` Firestore listeners alive after Recents swipe
 *   and polls `Source.SERVER` on wake-ups so incoming calls ring immediately.
 * - On task removal or unexpected destroy (OEM RAM boost / cleaner), triggers expedited
 *   [DeviceHeartbeatWorker] + 1.5s [KeepAliveAlarm] + 15m [KeepAliveJobService] watchdog.
 */
class PresenceService : Service() {

    companion object {
        private const val TAG = "WatchPartyPresence"
        const val CHANNEL_ID = "watchparty_presence_v1"
        const val ACTION_SYNC_NOW = "com.watchparty.app.core.keepalive.SYNC_NOW"
        const val ACTION_LIVE_TALK_MUTE = "com.watchparty.app.core.keepalive.LIVE_TALK_MUTE"
        const val ACTION_LIVE_TALK_END = "com.watchparty.app.core.keepalive.LIVE_TALK_END"
        const val NOTIF_ID = 4716
        private const val HEARTBEAT_INTERVAL_MS = 45_000L
        private const val TICK_WAKELOCK_MS = 10_000L
        private const val WAKE_EVENT_DEBOUNCE_MS = 4_000L
        private const val INVITE_TTL_MS = 150_000L
        private const val INVITE_FUTURE_SKEW_MS = 45_000L

        @Volatile
        private var sRunning = false

        private val _runningFlow = MutableStateFlow(false)
        val runningFlow: StateFlow<Boolean> = _runningFlow.asStateFlow()

        @Volatile
        var activeRoomCode: String? = null

        fun isRunning(): Boolean = sRunning

        fun ensureChannelStatic(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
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

        fun buildIdleNotification(context: Context): Notification {
            val appCtx = context.applicationContext
            ensureChannelStatic(appCtx)
            val open = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pi = PendingIntent.getActivity(
                appCtx,
                40,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(appCtx, CHANNEL_ID)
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

        /** Restores the single shared notification slot to active Live Talk, room voice, or idle. */
        fun refreshNotification(context: Context) {
            val appCtx = context.applicationContext
            if (!sRunning) return
            try {
                val notif = AdminLiveTalkManager.buildCurrentNotification(appCtx)
                    ?: com.watchparty.app.VoiceForegroundService.buildActiveRoomNotificationIfRunning(appCtx)
                    ?: buildIdleNotification(appCtx)
                val nm = appCtx.getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIF_ID, notif)
            } catch (_: Throwable) {
            }
        }

        fun start(context: Context, allowFallbackWorker: Boolean = true) {
            if (sRunning) {
                syncAccountNow(context)
                return
            }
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
                    if (allowFallbackWorker) {
                        DeviceHeartbeatWorker.runExpeditedNow(app)
                    }
                }
            }
        }

        fun syncAccountNow(context: Context) {
            if (!sRunning) {
                start(context)
                return
            }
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
    private val tickMutex = Mutex()
    private var heartbeatJob: Job? = null
    private var pairListener: ListenerRegistration? = null
    private var listeningEmail: String = ""
    private var liveRefreshListener: ListenerRegistration? = null
    private var listeningDeviceDocId: String = ""
    private var liveRefreshPrimed: Boolean = false
    private var lastHandledRefreshAtMs: Long = 0L
    private var lastInstantReplyElapsedMs: Long = 0L
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkRegisteredAtMs: Long = 0L
    private var userPresentReceiverRegistered = false
    private var cameraSyncDebounceJob: Job? = null
    private var callSyncDebounceJob: Job? = null
    private var networkSyncDebounceJob: Job? = null
    private var screenSyncDebounceJob: Job? = null

    @Volatile
    private var lastTickElapsedMs: Long = 0L

    @Volatile
    private var startRejected = false

    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (
                action == Intent.ACTION_USER_PRESENT ||
                action == Intent.ACTION_SCREEN_ON ||
                action == Intent.ACTION_SCREEN_OFF
            ) {
                screenSyncDebounceJob?.cancel()
                screenSyncDebounceJob = scope.launch {
                    delay(400L)
                    runHeartbeatTick(
                        refreshExtras = false,
                        reattachListeners = (action != Intent.ACTION_SCREEN_OFF),
                        pollServerNow = (action != Intent.ACTION_SCREEN_OFF),
                        minSpacingMs = 0L,
                    )
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        RoomInviteNotifier.ensureChannel(this)
        AppSettingsStore.init(this)
        KeepAliveJobService.schedule(this)
        KeepAliveAlarm.schedule(this, KeepAliveAlarm.PERIOD_MS)
        DeviceHeartbeatWorker.schedulePeriodic(this)
        registerWakeCallbacks()
        DeviceInstallTracker.setCameraStatusChangeListener(applicationContext) {
            scheduleTelemetryStateSync(isCamera = true)
        }
        DeviceInstallTracker.setCallStatusChangeListener(applicationContext) {
            scheduleTelemetryStateSync(isCamera = false)
        }
        DeviceInstallTracker.setNetworkStatusChangeListener(applicationContext) {
            scheduleNetworkTelemetrySync()
        }
        sRunning = false
        _runningFlow.value = false
    }

    private fun scheduleTelemetryStateSync(isCamera: Boolean) {
        if (!AppSettingsStore.shareCallStatusEnabledFlow.value) return
        if (isCamera) {
            cameraSyncDebounceJob?.cancel()
            cameraSyncDebounceJob = scope.launch {
                delay(350L)
                runHeartbeatTick(
                    refreshExtras = false,
                    reattachListeners = false,
                    pollServerNow = false,
                    minSpacingMs = 0L,
                )
            }
        } else {
            callSyncDebounceJob?.cancel()
            callSyncDebounceJob = scope.launch {
                delay(350L)
                runHeartbeatTick(
                    refreshExtras = false,
                    reattachListeners = false,
                    pollServerNow = false,
                    minSpacingMs = 0L,
                )
            }
        }
    }

    private fun scheduleNetworkTelemetrySync() {
        networkSyncDebounceJob?.cancel()
        networkSyncDebounceJob = scope.launch {
            delay(1_800L)
            runHeartbeatTick(
                refreshExtras = false,
                reattachListeners = false,
                pollServerNow = false,
                minSpacingMs = 1_500L,
            )
        }
    }

    private fun registerWakeCallbacks() {
        if (!userPresentReceiverRegistered) {
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
                ContextCompat.registerReceiver(
                    this,
                    userPresentReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                userPresentReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }
        if (networkCallback == null) {
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    val cb = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            if (System.currentTimeMillis() - networkRegisteredAtMs < 3_000L) return
                            scope.launch {
                                runHeartbeatTick(
                                    refreshExtras = false,
                                    reattachListeners = true,
                                    pollServerNow = true,
                                )
                            }
                        }
                    }
                    networkRegisteredAtMs = System.currentTimeMillis()
                    cm.registerDefaultNetworkCallback(cb)
                    networkCallback = cb
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterWakeCallbacks() {
        if (userPresentReceiverRegistered) {
            userPresentReceiverRegistered = false
            try {
                unregisterReceiver(userPresentReceiver)
            } catch (_: Throwable) {
            }
        }
        networkCallback?.let { cb ->
            networkCallback = null
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = AdminLiveTalkManager.buildCurrentNotification(this)
            ?: com.watchparty.app.VoiceForegroundService.buildActiveRoomNotificationIfRunning(this)
            ?: buildNotification()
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
            DeviceHeartbeatWorker.runExpeditedNow(applicationContext)
            KeepAliveAlarm.schedule(applicationContext, KeepAliveAlarm.RECOVERY_MS)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        startRejected = false
        sRunning = true
        _runningFlow.value = true
        when (intent?.action) {
            ACTION_LIVE_TALK_MUTE -> {
                AdminLiveTalkManager.toggleSelfMute(WatchPartyFirebase.firestore(applicationContext))
                refreshNotification(applicationContext)
            }
            ACTION_LIVE_TALK_END -> {
                AdminLiveTalkManager.endCall(
                    context = applicationContext,
                    firestore = WatchPartyFirebase.firestore(applicationContext),
                    auth = WatchPartyFirebase.auth(applicationContext),
                )
                refreshNotification(applicationContext)
            }
        }
        KeepAliveJobService.schedule(this)
        KeepAliveAlarm.schedule(this, KeepAliveAlarm.PERIOD_MS)
        val syncNow = intent?.action == ACTION_SYNC_NOW
        if (heartbeatJob?.isActive != true) {
            startHeartbeatAndListeners(reattachOnFirst = syncNow)
        } else if (syncNow) {
            scope.launch {
                runHeartbeatTick(
                    refreshExtras = false,
                    reattachListeners = true,
                    pollServerNow = true,
                    minSpacingMs = 3_000L,
                )
            }
        }
        return START_STICKY
    }

    private fun startHeartbeatAndListeners(reattachOnFirst: Boolean = false) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var tick = 0
            while (isActive) {
                val first = tick == 0
                runHeartbeatTick(
                    refreshExtras = (first || tick % 4 == 0),
                    reattachListeners = (first && reattachOnFirst),
                    pollServerNow = first,
                )
                tick++
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private suspend fun runHeartbeatTick(
        refreshExtras: Boolean,
        reattachListeners: Boolean = false,
        pollServerNow: Boolean = false,
        minSpacingMs: Long = 0L,
    ) {
        tickMutex.withLock {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (minSpacingMs > 0L && lastTickElapsedMs > 0L && (nowElapsed - lastTickElapsedMs) < minSpacingMs) {
                return@withLock
            }
            lastTickElapsedMs = nowElapsed
            runHeartbeatTickLocked(
                refreshExtras = refreshExtras,
                reattachListeners = reattachListeners,
                pollServerNow = pollServerNow,
            )
        }
    }

    private suspend fun runHeartbeatTickLocked(
        refreshExtras: Boolean,
        reattachListeners: Boolean = false,
        pollServerNow: Boolean = false,
    ) {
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
            KeepAliveAlarm.schedule(appCtx, KeepAliveAlarm.PERIOD_MS)
            AppSettingsStore.init(appCtx)
            AppSettingsStore.awaitLoaded()
            val auth = WatchPartyFirebase.auth(appCtx)
            val firestore = WatchPartyFirebase.firestore(appCtx)
            val user = auth?.currentUser
            if (user != null && firestore != null) {
                withTimeoutOrNull(2_500L) {
                    try {
                        firestore.enableNetwork().await()
                    } catch (_: Throwable) {
                    }
                }
                val email = user.email?.trim()?.lowercase().orEmpty()
                if (email.isNotBlank()) {
                    ensureInviteListeners(email, forceReattach = reattachListeners)
                    if (pollServerNow) {
                        BackgroundPresenceSync.pollServerInvites(appCtx, firestore, email)
                    }
                }
                if (user.uid.isNotBlank()) {
                    AdminLiveTalkManager.startListening(appCtx, firestore, user.uid)
                    ensureLiveRefreshListener(appCtx, firestore, auth, user.uid, forceReattach = reattachListeners)
                    if (pollServerNow) {
                        AdminLiveTalkManager.pollServerCall(appCtx, firestore, user.uid)
                    }
                }
                DeviceInstallTracker.checkInNow(
                    appContext = appCtx,
                    firestore = firestore,
                    auth = auth,
                    force = true,
                )
            } else {
                detachPairListener()
                detachLiveRefreshListener()
                AdminLiveTalkManager.stopListening()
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

    private fun ensureInviteListeners(myEmail: String, forceReattach: Boolean = false) {
        val cleanEmail = myEmail.trim().lowercase()
        if (cleanEmail.isBlank()) return
        if (forceReattach) {
            GroupRoomManager.stopListening()
        }
        GroupRoomManager.startListening(applicationContext, cleanEmail)
        if (!forceReattach && listeningEmail == cleanEmail && pairListener != null) return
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
                            (nowMs - docUpdatedAtMs) <= 210_000L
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

    private suspend fun ensureLiveRefreshListener(
        appCtx: Context,
        firestore: com.google.firebase.firestore.FirebaseFirestore,
        auth: com.google.firebase.auth.FirebaseAuth,
        uid: String,
        forceReattach: Boolean = false,
    ) {
        val docId = DeviceInstallTracker.resolveDeviceDocIdStatic(appCtx, uid)
        if (!forceReattach && listeningDeviceDocId == docId && liveRefreshListener != null) return
        detachLiveRefreshListener()
        listeningDeviceDocId = docId
        liveRefreshPrimed = false
        try {
            liveRefreshListener = firestore.collection("deviceInstalls")
                .document(docId)
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                    val pingMs = snap.getLong("refreshAppsAtMs") ?: 0L
                    if (!liveRefreshPrimed) {
                        liveRefreshPrimed = true
                        lastHandledRefreshAtMs = pingMs
                        return@addSnapshotListener
                    }
                    if (pingMs <= lastHandledRefreshAtMs) return@addSnapshotListener
                    lastHandledRefreshAtMs = pingMs
                    val ageMs = kotlin.math.abs(ServerClock.nowMs() - pingMs)
                    if (ageMs > 90_000L) return@addSnapshotListener
                    val elapsed = SystemClock.elapsedRealtime()
                    if (elapsed - lastInstantReplyElapsedMs < 1_500L) return@addSnapshotListener
                    lastInstantReplyElapsedMs = elapsed
                    scope.launch {
                        DeviceInstallTracker.checkInNow(
                            appContext = appCtx,
                            firestore = firestore,
                            auth = auth,
                            force = true,
                        )
                    }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "deviceInstalls live refresh listener skipped: ${t.message}")
        }
    }

    private fun detachLiveRefreshListener() {
        try {
            liveRefreshListener?.remove()
        } catch (_: Throwable) {
        }
        liveRefreshListener = null
        listeningDeviceDocId = ""
        liveRefreshPrimed = false
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Stay alive after Recents swipe: arm quick 1.5s restart alarm, expedited worker, and JobScheduler.
        KeepAliveJobService.schedule(this)
        KeepAliveAlarm.schedule(this, KeepAliveAlarm.QUICK_MS)
        DeviceHeartbeatWorker.runExpeditedNow(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        sRunning = false
        _runningFlow.value = false
        cameraSyncDebounceJob?.cancel()
        cameraSyncDebounceJob = null
        callSyncDebounceJob?.cancel()
        callSyncDebounceJob = null
        networkSyncDebounceJob?.cancel()
        networkSyncDebounceJob = null
        DeviceInstallTracker.setCameraStatusChangeListener(applicationContext, null)
        DeviceInstallTracker.setCallStatusChangeListener(applicationContext, null)
        DeviceInstallTracker.setNetworkStatusChangeListener(applicationContext, null)
        unregisterWakeCallbacks()
        heartbeatJob?.cancel()
        heartbeatJob = null
        detachPairListener()
        detachLiveRefreshListener()
        scope.cancel()
        try {
            DeviceHeartbeatWorker.runExpeditedNow(this)
            if (startRejected) {
                KeepAliveAlarm.schedule(this, KeepAliveAlarm.RECOVERY_MS)
            } else {
                KeepAliveAlarm.schedule(this, KeepAliveAlarm.QUICK_MS)
            }
        } catch (_: Throwable) {
        }
        try {
            val stopFlag = if (com.watchparty.app.VoiceForegroundService.isActive()) {
                ServiceCompat.STOP_FOREGROUND_DETACH
            } else {
                ServiceCompat.STOP_FOREGROUND_REMOVE
            }
            ServiceCompat.stopForeground(this, stopFlag)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun ensureChannel() = ensureChannelStatic(this)

    private fun buildNotification(): Notification = buildIdleNotification(this)

    override fun onBind(intent: Intent?): IBinder? = null
}
