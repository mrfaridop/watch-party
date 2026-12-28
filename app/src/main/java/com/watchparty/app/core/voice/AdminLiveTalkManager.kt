package com.watchparty.app.core.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import com.watchparty.app.AgoraTokenProvider
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.MainActivity
import com.watchparty.app.R
import com.watchparty.app.ServerClock
import com.watchparty.app.VoiceForegroundService
import com.watchparty.app.core.keepalive.PresenceService
import com.watchparty.app.core.push.WatchPartyFirebase
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.Executors

enum class AdminLiveTalkRole {
    NONE,
    CALLER,
    TARGET,
}

data class AdminLiveTalkState(
    val role: AdminLiveTalkRole = AdminLiveTalkRole.NONE,
    val active: Boolean = false,
    val callId: String = "",
    val channel: String = "",
    val peerUid: String = "",
    val peerName: String = "",
    val peerEmail: String = "",
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val remoteJoined: Boolean = false,
    val remoteSpeaking: Boolean = false,
    val remoteAudioLevel: Float = 0f,
    val selfMuted: Boolean = false,
    val speakerOn: Boolean = true,
    val targetConnected: Boolean = false,
    val targetMicActive: Boolean = false,
    val micBlockedInBackground: Boolean = false,
    val error: String? = null,
    val statusText: String = "",
)

/**
 * Direct 2-way live Agora HD voice talk initiated from the Admin Dashboard `Devices` tab.
 * - Admin taps Mic -> creates/updates `/liveVoiceCalls/{targetUid}` and joins Agora channel immediately.
 * - Target friend's `PresenceService` (or foreground app) receives the call signal in real time
 *   and auto-joins the Agora channel so both sides hear and talk live without opening the app.
 */
object AdminLiveTalkManager {

    private const val TAG = "WatchPartyLiveTalk"
    private const val COLLECTION = "liveVoiceCalls"
    private const val PREFS_NAME = "wp_agora_cache"
    private const val PREF_WORKER_URL = "worker_url"
    private const val NOTIF_CHANNEL_ID = "watchparty_admin_live_talk_v1"
    private const val NOTIF_ID = PresenceService.NOTIF_ID
    private const val CALL_FRESHNESS_MS = 120_000L
    private const val CALL_FUTURE_SKEW_MS = 45_000L
    private const val MAX_WAKELOCK_MS = 30L * 60L * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val agoraExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wp-admin-live-talk").apply { isDaemon = true }
    }
    private val agoraDispatcher = agoraExecutor.asCoroutineDispatcher()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(AdminLiveTalkState())
    val state: StateFlow<AdminLiveTalkState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var incomingListener: ListenerRegistration? = null
    private var outgoingListener: ListenerRegistration? = null
    private var listeningUid: String = ""

    @Volatile
    private var agoraEngine: RtcEngine? = null
    @Volatile
    private var agoraGeneration: Long = 0L
    @Volatile
    private var activeCallDocTargetUid: String = ""
    @Volatile
    private var activeAgoraLocalUid: Int = 0
    @Volatile
    private var activeRole: AdminLiveTalkRole = AdminLiveTalkRole.NONE
    @Volatile
    private var activeCallId: String = ""
    @Volatile
    private var activeChannel: String = ""

    private var tokenJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt: Int = 0
    private val maxAutoReconnectAttempts = 4
    private val qualityController = AdaptiveVoiceQualityController(VoiceQualityTier.SAVER)
    @Volatile
    private var activePublishMic: Boolean = false
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var audioDeviceDebounceJob: Job? = null
    private var bluetoothMicSyncJob: Job? = null
    private var lastHeadsetConnected: Boolean = false
    private var userManualSpeakerOverride: Boolean? = null
    private var remoteSpeechWatchdogJob: Job? = null
    private var remoteDisconnectWatchdogJob: Job? = null
    private var lastRemoteSpeechElapsedMs: Long = 0L
    private var lastHandledEndedCallId: String = ""
    @Volatile
    private var targetCallStartedAtWallMs: Long = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun cacheWorkerEndpointIfConfigured(context: Context) {
        val url = AgoraTokenProvider.configuredEndpointUrl.trim()
        if (url.startsWith("https://", ignoreCase = true)) {
            try {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(PREF_WORKER_URL, url)
                    .apply()
            } catch (_: Throwable) {
            }
        }
    }

    private suspend fun ensureAgoraWorkerConfigured(
        context: Context,
        firestore: FirebaseFirestore?,
    ): Boolean {
        if (AgoraTokenProvider.isConfigured()) {
            cacheWorkerEndpointIfConfigured(context)
            return true
        }
        val appCtx = context.applicationContext
        val cached = try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(PREF_WORKER_URL, "")
                .orEmpty()
                .trim()
        } catch (_: Throwable) {
            ""
        }
        if (cached.startsWith("https://", ignoreCase = true)) {
            AgoraTokenProvider.updateEndpoint(cached)
            if (AgoraTokenProvider.isConfigured()) return true
        }
        if (firestore == null) return false
        val remoteUrl = withTimeoutOrNull(4_500L) {
            try {
                val snap = try {
                    firestore.collection("appConfig").document("adminSettings").get(Source.SERVER).await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    firestore.collection("appConfig").document("adminSettings").get().await()
                }
                snap.getString("cloudflareTurnEndpoint").orEmpty().trim()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ""
            }
        }.orEmpty()
        if (remoteUrl.startsWith("https://", ignoreCase = true)) {
            AgoraTokenProvider.updateEndpoint(remoteUrl)
            cacheWorkerEndpointIfConfigured(appCtx)
        }
        return AgoraTokenProvider.isConfigured()
    }

    private fun buildChannelName(targetUid: String): String {
        val clean = targetUid.trim().uppercase().replace(Regex("[^A-Z0-9_\\-]"), "").take(28)
        return "WPLIVE_${clean.ifBlank { "ROOM" }}".take(64)
    }

    fun startListening(
        context: Context,
        firestore: FirebaseFirestore?,
        myUid: String,
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        cacheWorkerEndpointIfConfigured(appCtx)
        val cleanUid = myUid.trim()
        if (firestore == null || cleanUid.isBlank()) {
            stopListening()
            return
        }
        if (listeningUid == cleanUid && incomingListener != null) return
        stopIncomingListenerOnly()
        listeningUid = cleanUid
        try {
            incomingListener = firestore.collection(COLLECTION)
                .document(cleanUid)
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null) return@addSnapshotListener
                    handleIncomingSnapshot(appCtx, firestore, cleanUid, snap)
                }
        } catch (t: Throwable) {
            Log.w(TAG, "LiveTalk listener skipped: ${t.message}")
        }
    }

    suspend fun pollServerCall(
        context: Context,
        firestore: FirebaseFirestore?,
        myUid: String,
    ) {
        val cleanUid = myUid.trim()
        if (firestore == null || cleanUid.isBlank()) return
        val appCtx = context.applicationContext
        appContext = appCtx
        val snap = withTimeoutOrNull(4_500L) {
            try {
                firestore.collection(COLLECTION)
                    .document(cleanUid)
                    .get(Source.SERVER)
                    .await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        } ?: return
        handleIncomingSnapshot(appCtx, firestore, cleanUid, snap)
    }

    fun stopListening() {
        stopIncomingListenerOnly()
    }

    private fun stopIncomingListenerOnly() {
        try {
            incomingListener?.remove()
        } catch (_: Throwable) {
        }
        incomingListener = null
        listeningUid = ""
    }

    private fun stopOutgoingListenerOnly() {
        try {
            outgoingListener?.remove()
        } catch (_: Throwable) {
        }
        outgoingListener = null
    }

    fun startCall(
        context: Context,
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        targetUid: String,
        targetName: String,
        targetEmail: String,
        callerName: String,
    ) {
        val appCtx = context.applicationContext
        appContext = appCtx
        val actor = auth?.currentUser
        val cleanTargetUid = targetUid.trim()
        val cleanTargetName = targetName.trim().ifBlank { "Friend" }.take(48)
        val cleanTargetEmail = targetEmail.trim().lowercase()
        val cleanCallerName = callerName.trim().ifBlank {
            actor?.displayName?.trim().orEmpty().ifBlank { "Admin" }
        }.take(48)
        val callerEmail = actor?.email?.trim()?.lowercase().orEmpty()

        if (firestore == null || actor == null || !actor.isEmailVerified || callerEmail.isBlank()) {
            _state.value = AdminLiveTalkState(
                error = "Verify your Google sign-in first.",
                statusText = "Sign-in required",
            )
            return
        }
        if (cleanTargetUid.isBlank() || cleanTargetUid == actor.uid) {
            _state.value = AdminLiveTalkState(
                error = "Cannot call this device.",
                statusText = "Invalid target device",
            )
            return
        }
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            _state.value = AdminLiveTalkState(
                error = "Microphone permission is required.",
                statusText = "Mic permission required",
            )
            return
        }

        // Cleanly replace any prior talk session.
        teardownSessionOnly(appCtx, stopFgs = false)

        val callId = "lt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().replace("-", "").take(6)}"
        val channel = buildChannelName(cleanTargetUid)
        val localUid = AgoraTokenProvider.deterministicUidFor("${actor.uid}_caller")
        val gen = ++agoraGeneration

        activeRole = AdminLiveTalkRole.CALLER
        activeCallId = callId
        activeChannel = channel
        activeCallDocTargetUid = cleanTargetUid
        activeAgoraLocalUid = localUid

        _state.value = AdminLiveTalkState(
            role = AdminLiveTalkRole.CALLER,
            active = true,
            callId = callId,
            channel = channel,
            peerUid = cleanTargetUid,
            peerName = cleanTargetName,
            peerEmail = cleanTargetEmail,
            connecting = true,
            connected = false,
            remoteJoined = false,
            selfMuted = false,
            speakerOn = !hasHeadsetConnected(appCtx),
            targetConnected = false,
            targetMicActive = false,
            statusText = "Connecting live voice to $cleanTargetName…",
        )

        acquireLocks(appCtx)
        VoiceForegroundService.start(appCtx)

        tokenJob = scope.launch {
            val workerReady = ensureAgoraWorkerConfigured(appCtx, firestore)
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.CALLER) return@launch
            if (!workerReady) {
                failSession(appCtx, firestore, auth, "Agora Worker URL not set in Admin -> Controls.")
                return@launch
            }

            // Write active call document so friend's background PresenceService joins immediately.
            val docWriteError = withContext(Dispatchers.IO) {
                try {
                    val payload = hashMapOf<String, Any>(
                        "callId" to callId,
                        "channel" to channel,
                        "targetUid" to cleanTargetUid,
                        "callerUid" to actor.uid,
                        "callerEmail" to callerEmail,
                        "callerName" to cleanCallerName,
                        "status" to "active",
                        "callerMuted" to false,
                        "targetConnected" to false,
                        "targetMicActive" to false,
                        "startedAtMs" to ServerClock.nowMs(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                    firestore.collection(COLLECTION).document(cleanTargetUid).set(payload).await()
                    null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (fe: FirebaseFirestoreException) {
                    Log.w(TAG, "Failed writing liveVoiceCall (${fe.code}): ${fe.message}")
                    when (fe.code) {
                        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                            "Permission denied (PERMISSION_DENIED). Update app or check admin access."
                        FirebaseFirestoreException.Code.UNAVAILABLE,
                        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                            "Couldn't reach friend's device. Check connection."
                        else ->
                            "Couldn't start call (${fe.code.name})."
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed writing liveVoiceCall: ${t.message}")
                    "Couldn't reach friend's device. Check connection."
                }
            }
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.CALLER) return@launch
            if (docWriteError != null) {
                failSession(appCtx, firestore, auth, docWriteError)
                return@launch
            }

            attachOutgoingCallListener(appCtx, firestore, cleanTargetUid, callId, gen)

            val bundle = AgoraTokenProvider.fetchToken(
                channel = channel,
                uid = localUid,
            )
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.CALLER) return@launch
            if (bundle == null) {
                failSession(appCtx, firestore, auth, "Agora token error. Check Controls -> Test Agora.")
                return@launch
            }

            val joined = joinAgoraChannel(
                appCtx = appCtx,
                firestore = firestore,
                bundle = bundle,
                localUid = localUid,
                publishMic = true,
                speakerDefault = _state.value.speakerOn,
                gen = gen,
            )
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.CALLER) return@launch
            if (!joined) {
                failSession(appCtx, firestore, auth, "Couldn't start live audio engine.")
            }
        }
    }

    private fun attachOutgoingCallListener(
        appCtx: Context,
        firestore: FirebaseFirestore,
        targetUid: String,
        callId: String,
        gen: Long,
    ) {
        stopOutgoingListenerOnly()
        try {
            outgoingListener = firestore.collection(COLLECTION)
                .document(targetUid)
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                    if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.CALLER) return@addSnapshotListener
                    val docCallId = snap.getString("callId").orEmpty()
                    if (docCallId != callId) {
                        // Superseded by another call
                        teardownSessionOnly(appCtx, stopFgs = true)
                        _state.value = AdminLiveTalkState()
                        return@addSnapshotListener
                    }
                    val status = snap.getString("status").orEmpty()
                    if (status == "ended") {
                        teardownSessionOnly(appCtx, stopFgs = true)
                        _state.value = AdminLiveTalkState()
                        return@addSnapshotListener
                    }
                    val tConn = snap.getBoolean("targetConnected") ?: false
                    val tMic = snap.getBoolean("targetMicActive") ?: false
                    val cur = _state.value
                    val nextStatus = when {
                        tConn && tMic -> "Live · ${cur.peerName}'s mic active"
                        tConn -> "${cur.peerName} listening · Friend mic off/tap notif"
                        cur.remoteJoined -> "Live · ${cur.peerName} connected"
                        cur.connected -> "Calling ${cur.peerName}'s phone…"
                        else -> cur.statusText
                    }
                    _state.value = cur.copy(
                        targetConnected = tConn,
                        targetMicActive = tMic,
                        statusText = nextStatus,
                    )
                }
        } catch (_: Throwable) {
        }
    }

    private fun handleIncomingSnapshot(
        appCtx: Context,
        firestore: FirebaseFirestore,
        myUid: String,
        snap: DocumentSnapshot,
    ) {
        if (!snap.exists()) {
            if (activeRole == AdminLiveTalkRole.TARGET) {
                teardownSessionOnly(appCtx, stopFgs = true)
                _state.value = AdminLiveTalkState()
            }
            return
        }
        val status = snap.getString("status")?.trim().orEmpty()
        val callId = snap.getString("callId")?.trim().orEmpty()
        val channel = snap.getString("channel")?.trim().orEmpty()
        val targetUid = snap.getString("targetUid")?.trim().orEmpty()
        val callerUid = snap.getString("callerUid")?.trim().orEmpty()
        val callerEmail = snap.getString("callerEmail")?.trim()?.lowercase().orEmpty()
        val callerName = snap.getString("callerName")?.trim().orEmpty().ifBlank { "Admin" }
        val startedAtMs = snap.getLong("startedAtMs") ?: 0L
        val updatedAtMs = snap.getTimestamp("updatedAt")?.toDate()?.time ?: 0L

        if (status != "active") {
            if (callId.isNotBlank()) lastHandledEndedCallId = callId
            if (activeRole == AdminLiveTalkRole.TARGET && (activeCallId == callId || callId.isBlank())) {
                teardownSessionOnly(appCtx, stopFgs = true)
                _state.value = AdminLiveTalkState()
            }
            return
        }

        if (callId.isBlank() || channel.isBlank() || targetUid != myUid || callerUid.isBlank() || callerUid == myUid) {
            return
        }
        if (callId == lastHandledEndedCallId) return

        // If already in this exact active call as TARGET, ignore duplicate snapshots.
        if (activeRole == AdminLiveTalkRole.TARGET && activeCallId == callId) {
            return
        }

        // Freshness check so stale leftover documents don't trigger hours later.
        val nowMs = ServerClock.nowMs()
        val ageMs = nowMs - startedAtMs
        val freshStart = startedAtMs > 0L && ageMs in -CALL_FUTURE_SKEW_MS..CALL_FRESHNESS_MS
        val freshDoc = !ServerClock.calibrated || updatedAtMs <= 0L || (nowMs - updatedAtMs) <= 180_000L
        if (!freshStart || !freshDoc) return

        // Don't interrupt an active outgoing admin call.
        if (activeRole == AdminLiveTalkRole.CALLER) {
            return
        }

        acceptIncomingCallInBackground(
            appCtx = appCtx,
            firestore = firestore,
            myUid = myUid,
            callId = callId,
            channel = channel,
            callerUid = callerUid,
            callerEmail = callerEmail,
            callerName = callerName,
        )
    }

    private fun acceptIncomingCallInBackground(
        appCtx: Context,
        firestore: FirebaseFirestore,
        myUid: String,
        callId: String,
        channel: String,
        callerUid: String,
        callerEmail: String,
        callerName: String,
    ) {
        teardownSessionOnly(appCtx, stopFgs = false)

        val localUid = AgoraTokenProvider.deterministicUidFor("${myUid}_target")
        val gen = ++agoraGeneration
        val hasMicPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val speakerDefault = !hasHeadsetConnected(appCtx)

        activeRole = AdminLiveTalkRole.TARGET
        activeCallId = callId
        activeChannel = channel
        activeCallDocTargetUid = myUid
        activeAgoraLocalUid = localUid
        targetCallStartedAtWallMs = System.currentTimeMillis()

        _state.value = AdminLiveTalkState(
            role = AdminLiveTalkRole.TARGET,
            active = true,
            callId = callId,
            channel = channel,
            peerUid = callerUid,
            peerName = callerName,
            peerEmail = callerEmail,
            connecting = true,
            connected = false,
            remoteJoined = false,
            selfMuted = !hasMicPerm,
            speakerOn = speakerDefault,
            targetConnected = false,
            targetMicActive = false,
            micBlockedInBackground = !hasMicPerm,
            statusText = "$callerName connecting live…",
        )

        acquireLocks(appCtx)
        // Try launching mic foreground service; safe on Android 14-16 if denied while backgrounded.
        VoiceForegroundService.start(appCtx)
        updateTargetNotification(
            appCtx = appCtx,
            callerName = callerName,
            micActive = hasMicPerm,
            muted = !hasMicPerm,
        )

        tokenJob = scope.launch {
            val workerReady = ensureAgoraWorkerConfigured(appCtx, firestore)
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.TARGET || activeCallId != callId) return@launch
            if (!workerReady) {
                reportTargetDocState(firestore, myUid, connected = false, micActive = false)
                teardownSessionOnly(appCtx, stopFgs = true)
                _state.value = AdminLiveTalkState()
                return@launch
            }
            val bundle = AgoraTokenProvider.fetchToken(
                channel = channel,
                uid = localUid,
            )
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.TARGET || activeCallId != callId) return@launch
            if (bundle == null) {
                reportTargetDocState(firestore, myUid, connected = false, micActive = false)
                teardownSessionOnly(appCtx, stopFgs = true)
                _state.value = AdminLiveTalkState()
                return@launch
            }
            val joined = joinAgoraChannel(
                appCtx = appCtx,
                firestore = firestore,
                bundle = bundle,
                localUid = localUid,
                publishMic = hasMicPerm,
                speakerDefault = speakerDefault,
                gen = gen,
            )
            if (gen != agoraGeneration || activeRole != AdminLiveTalkRole.TARGET || activeCallId != callId) return@launch
            if (!joined) {
                reportTargetDocState(firestore, myUid, connected = false, micActive = false)
                teardownSessionOnly(appCtx, stopFgs = true)
                _state.value = AdminLiveTalkState()
            }
        }
    }

    fun retryTargetMicOnForeground(
        context: Context,
        firestore: FirebaseFirestore?,
    ) {
        val cur = _state.value
        if (!cur.active || cur.role != AdminLiveTalkRole.TARGET) return
        val appCtx = context.applicationContext
        val hasMicPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) return
        VoiceForegroundService.start(appCtx)
        val engine = agoraEngine ?: return
        try {
            if (!cur.selfMuted || cur.micBlockedInBackground) {
                _state.value = _state.value.copy(selfMuted = false, micBlockedInBackground = false)
                engine.enableLocalAudio(true)
                engine.muteLocalAudioStream(false)
                val opts = ChannelMediaOptions().apply {
                    autoSubscribeAudio = true
                    publishMicrophoneTrack = true
                    clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
                }
                engine.updateChannelMediaOptions(opts)
                val docUid = activeCallDocTargetUid
                if (firestore != null && docUid.isNotBlank()) {
                    scope.launch {
                        reportTargetDocState(firestore, docUid, connected = _state.value.connected, micActive = true)
                    }
                }
                updateTargetNotification(appCtx, cur.peerName, micActive = true, muted = false)
            }
        } catch (_: Throwable) {
        }
    }

    fun toggleSelfMute(firestore: FirebaseFirestore?): Boolean {
        val cur = _state.value
        if (!cur.active) return false
        val appCtx = appContext
        val nextMuted = !cur.selfMuted
        if (!nextMuted && appCtx != null &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            return cur.selfMuted
        }
        val nextMicActive = !nextMuted && (nextMuted || !cur.micBlockedInBackground)
        _state.value = cur.copy(
            selfMuted = nextMuted,
            micBlockedInBackground = if (nextMuted) false else cur.micBlockedInBackground,
            targetMicActive = if (cur.role == AdminLiveTalkRole.TARGET) nextMicActive else cur.targetMicActive,
        )
        runOnAgoraThread { eng ->
            eng.enableLocalAudio(nextMicActive)
            eng.muteLocalAudioStream(!nextMicActive)
            if (nextMicActive) {
                val opts = ChannelMediaOptions().apply {
                    autoSubscribeAudio = true
                    publishMicrophoneTrack = true
                    clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
                }
                eng.updateChannelMediaOptions(opts)
            }
        }
        val docUid = activeCallDocTargetUid
        if (firestore != null && docUid.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                try {
                    if (cur.role == AdminLiveTalkRole.CALLER) {
                        firestore.collection(COLLECTION).document(docUid).update(
                            mapOf(
                                "callerMuted" to nextMuted,
                                "updatedAt" to FieldValue.serverTimestamp(),
                            ),
                        ).await()
                    } else if (cur.role == AdminLiveTalkRole.TARGET) {
                        reportTargetDocState(
                            firestore = firestore,
                            myUid = docUid,
                            connected = _state.value.connected,
                            micActive = nextMicActive,
                        )
                    }
                } catch (_: Throwable) {
                }
            }
        }
        if (cur.role == AdminLiveTalkRole.TARGET && appCtx != null) {
            updateTargetNotification(
                appCtx = appCtx,
                callerName = cur.peerName,
                micActive = nextMicActive,
                muted = !nextMicActive,
            )
        }
        return nextMuted
    }

    fun toggleSpeaker(): Boolean {
        val cur = _state.value
        if (!cur.active) return true
        val next = !cur.speakerOn
        userManualSpeakerOverride = next
        _state.value = cur.copy(speakerOn = next)
        runOnAgoraThread { eng ->
            eng.setEnableSpeakerphone(next)
        }
        return next
    }

    fun endCall(
        context: Context,
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        val appCtx = context.applicationContext
        val docUid = activeCallDocTargetUid
        val role = activeRole
        val endedCallId = activeCallId
        if (endedCallId.isNotBlank()) {
            lastHandledEndedCallId = endedCallId
        }
        teardownSessionOnly(appCtx, stopFgs = true)
        _state.value = AdminLiveTalkState()

        if (firestore != null && docUid.isNotBlank() && role != AdminLiveTalkRole.NONE) {
            scope.launch(Dispatchers.IO) {
                try {
                    val payload = if (role == AdminLiveTalkRole.TARGET) {
                        mapOf(
                            "status" to "ended",
                            "targetConnected" to false,
                            "targetMicActive" to false,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        )
                    } else {
                        val actor = auth?.currentUser
                        val email = actor?.email?.trim()?.lowercase().orEmpty()
                        if (actor != null && email.isNotBlank()) {
                            mapOf(
                                "callerUid" to actor.uid,
                                "callerEmail" to email,
                                "status" to "ended",
                                "updatedAt" to FieldValue.serverTimestamp(),
                            )
                        } else {
                            mapOf(
                                "status" to "ended",
                                "updatedAt" to FieldValue.serverTimestamp(),
                            )
                        }
                    }
                    firestore.collection(COLLECTION).document(docUid).update(payload).await()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun failSession(
        appCtx: Context,
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        message: String,
    ) {
        val docUid = activeCallDocTargetUid
        val role = activeRole
        teardownSessionOnly(appCtx, stopFgs = true)
        _state.value = AdminLiveTalkState(
            active = false,
            error = message,
            statusText = message,
        )
        if (firestore != null && docUid.isNotBlank() && role == AdminLiveTalkRole.CALLER) {
            scope.launch(Dispatchers.IO) {
                try {
                    val actor = auth?.currentUser
                    val email = actor?.email?.trim()?.lowercase().orEmpty()
                    if (actor != null && email.isNotBlank()) {
                        firestore.collection(COLLECTION).document(docUid).update(
                            mapOf(
                                "callerUid" to actor.uid,
                                "callerEmail" to email,
                                "status" to "ended",
                                "updatedAt" to FieldValue.serverTimestamp(),
                            ),
                        ).await()
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun runOnAgoraThread(
        expectedGen: Long = agoraGeneration,
        action: (RtcEngine) -> Unit,
    ) {
        try {
            agoraExecutor.execute {
                val eng = agoraEngine ?: return@execute
                if (agoraGeneration != expectedGen) return@execute
                try {
                    action(eng)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun dismissError() {
        val cur = _state.value
        if (!cur.active && cur.error != null) {
            _state.value = AdminLiveTalkState()
        }
    }

    private suspend fun reportTargetDocState(
        firestore: FirebaseFirestore,
        myUid: String,
        connected: Boolean,
        micActive: Boolean,
    ) {
        try {
            firestore.collection(COLLECTION).document(myUid).update(
                mapOf(
                    "targetConnected" to connected,
                    "targetMicActive" to micActive,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } catch (_: Throwable) {
        }
    }

    private suspend fun joinAgoraChannel(
        appCtx: Context,
        firestore: FirebaseFirestore?,
        bundle: AgoraTokenProvider.AgoraTokenBundle,
        localUid: Int,
        publishMic: Boolean,
        speakerDefault: Boolean,
        gen: Long,
    ): Boolean = withContext(agoraDispatcher) {
        activePublishMic = publishMic
        var created: RtcEngine? = null
        try {
            try {
                agoraEngine?.leaveChannel()
            } catch (_: Throwable) {
            }
            if (agoraEngine != null) {
                agoraEngine = null
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
            }

            val handler = object : IRtcEngineEventHandler() {
                override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        reconnectJob?.cancel(); reconnectJob = null
                        reconnectAttempt = 0
                        if (qualityController.currentTier != VoiceQualityTier.SAVER) {
                            qualityController.reset(VoiceQualityTier.SAVER)
                            runOnAgoraThread(expectedGen = gen) { eng ->
                                eng.setAudioProfile(VoiceQualityTier.SAVER.agoraProfile)
                            }
                        } else {
                            qualityController.reset(VoiceQualityTier.SAVER)
                        }
                        startAudioDeviceCallback(appCtx)
                        val cur = _state.value
                        val status = if (cur.role == AdminLiveTalkRole.CALLER) {
                            when {
                                cur.targetMicActive -> "Live · ${cur.peerName}'s mic active"
                                cur.targetConnected -> "${cur.peerName} listening…"
                                else -> "Calling ${cur.peerName}'s phone…"
                            }
                        } else {
                            if (cur.selfMuted || cur.micBlockedInBackground) {
                                "${cur.peerName} speaking · Tap notif for your mic"
                            } else {
                                "2-way live voice with ${cur.peerName}"
                            }
                        }
                        _state.value = cur.copy(
                            connecting = false,
                            connected = true,
                            statusText = status,
                        )
                        runOnAgoraThread(expectedGen = gen) { eng ->
                            eng.setEnableSpeakerphone(cur.speakerOn)
                        }
                        if (cur.role == AdminLiveTalkRole.TARGET && firestore != null) {
                            val myUid = activeCallDocTargetUid
                            if (myUid.isNotBlank()) {
                                scope.launch {
                                    reportTargetDocState(
                                        firestore = firestore,
                                        myUid = myUid,
                                        connected = true,
                                        micActive = cur.targetMicActive && !cur.selfMuted,
                                    )
                                }
                            }
                        }
                    }
                }

                override fun onUserJoined(uid: Int, elapsed: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        remoteDisconnectWatchdogJob?.cancel()
                        remoteDisconnectWatchdogJob = null
                        val cur = _state.value
                        _state.value = cur.copy(
                            remoteJoined = true,
                            connecting = false,
                            connected = true,
                            statusText = if (cur.role == AdminLiveTalkRole.CALLER) {
                                if (cur.targetMicActive) "Live · ${cur.peerName}'s mic active" else "Live · ${cur.peerName} connected"
                            } else {
                                "2-way live voice with ${cur.peerName}"
                            },
                        )
                    }
                }

                override fun onUserOffline(uid: Int, reason: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        remoteSpeechWatchdogJob?.cancel()
                        remoteSpeechWatchdogJob = null
                        val cur = _state.value
                        _state.value = cur.copy(
                            remoteJoined = false,
                            remoteSpeaking = false,
                            remoteAudioLevel = 0f,
                            statusText = if (cur.role == AdminLiveTalkRole.CALLER) {
                                "${cur.peerName} disconnected · Waiting…"
                            } else {
                                "${cur.peerName} paused / reconnecting…"
                            },
                        )
                        if (cur.role == AdminLiveTalkRole.TARGET) {
                            remoteDisconnectWatchdogJob?.cancel()
                            remoteDisconnectWatchdogJob = scope.launch {
                                delay(20_000L)
                                val nowState = _state.value
                                if (gen == agoraGeneration && nowState.active && !nowState.remoteJoined) {
                                    endCall(appCtx, firestore, WatchPartyFirebase.auth(appCtx))
                                }
                            }
                        }
                    }
                }

                override fun onLocalAudioStateChanged(state: Int, reason: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        val cur = _state.value
                        if (cur.role != AdminLiveTalkRole.TARGET) return@post
                        when (state) {
                            Constants.LOCAL_AUDIO_STREAM_STATE_RECORDING -> {
                                if (!cur.targetMicActive || cur.micBlockedInBackground) {
                                    _state.value = cur.copy(
                                        targetMicActive = true,
                                        micBlockedInBackground = false,
                                        statusText = "2-way live voice with ${cur.peerName}",
                                    )
                                    updateTargetNotification(appCtx, cur.peerName, micActive = true, muted = cur.selfMuted)
                                    if (firestore != null && activeCallDocTargetUid.isNotBlank()) {
                                        scope.launch {
                                            reportTargetDocState(firestore, activeCallDocTargetUid, connected = true, micActive = !cur.selfMuted)
                                        }
                                    }
                                }
                            }
                            Constants.LOCAL_AUDIO_STREAM_STATE_FAILED -> {
                                if (!cur.selfMuted) {
                                    _state.value = cur.copy(
                                        targetMicActive = false,
                                        micBlockedInBackground = true,
                                        statusText = "Listening live · Tap notif to turn on your mic",
                                    )
                                    updateTargetNotification(appCtx, cur.peerName, micActive = false, muted = false)
                                    if (firestore != null && activeCallDocTargetUid.isNotBlank()) {
                                        scope.launch {
                                            reportTargetDocState(firestore, activeCallDocTargetUid, connected = true, micActive = false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                override fun onAudioVolumeIndication(
                    speakers: Array<out AudioVolumeInfo>?,
                    totalVolume: Int,
                ) {
                    if (speakers == null) return
                    var remoteVol = -1
                    for (s in speakers) {
                        if (s.uid != 0 && s.uid != localUid && s.volume > remoteVol) {
                            remoteVol = s.volume
                        }
                    }
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        val now = SystemClock.elapsedRealtime()
                        if (remoteVol >= 10) {
                            lastRemoteSpeechElapsedMs = now
                            _state.value = _state.value.copy(
                                remoteSpeaking = true,
                                remoteAudioLevel = (remoteVol / 180f).coerceIn(0.08f, 1f),
                            )
                            remoteSpeechWatchdogJob?.cancel()
                            remoteSpeechWatchdogJob = scope.launch {
                                delay(650L)
                                if (gen == agoraGeneration &&
                                    SystemClock.elapsedRealtime() - lastRemoteSpeechElapsedMs > 550L
                                ) {
                                    _state.value = _state.value.copy(
                                        remoteSpeaking = false,
                                        remoteAudioLevel = 0f,
                                    )
                                }
                            }
                        } else if (_state.value.remoteSpeaking && now - lastRemoteSpeechElapsedMs > 550L) {
                            _state.value = _state.value.copy(
                                remoteSpeaking = false,
                                remoteAudioLevel = 0f,
                            )
                        }
                    }
                }

                override fun onNetworkQuality(uid: Int, txQuality: Int, rxQuality: Int) {
                    if (uid != 0) return
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        val next = qualityController.onNetworkQuality(txQuality, rxQuality)
                        if (next != null) {
                            applyAdaptiveQualityTier(next)
                        }
                    }
                }

                override fun onRtcStats(stats: RtcStats?) {
                    val s = stats ?: return
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        val next = qualityController.onRtcStats(s.lastmileDelay, s.txPacketLossRate, s.rxPacketLossRate)
                        if (next != null) {
                            applyAdaptiveQualityTier(next)
                        }
                    }
                }

                override fun onTokenPrivilegeWillExpire(token: String?) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        scope.launch {
                            val fresh = AgoraTokenProvider.fetchToken(
                                channel = bundle.channel,
                                uid = localUid,
                                forceRefresh = true,
                            )
                            if (fresh != null && gen == agoraGeneration && _state.value.active) {
                                runOnAgoraThread(expectedGen = gen) { eng ->
                                    eng.renewToken(fresh.token)
                                }
                            }
                        }
                    }
                }

                override fun onConnectionStateChanged(state: Int, reason: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        when (state) {
                            Constants.CONNECTION_STATE_RECONNECTING -> {
                                _state.value = _state.value.copy(statusText = "Reconnecting live voice…")
                            }
                            Constants.CONNECTION_STATE_CONNECTED -> {
                                reconnectJob?.cancel(); reconnectJob = null
                                reconnectAttempt = 0
                                val cur = _state.value
                                val status = if (cur.role == AdminLiveTalkRole.CALLER) {
                                    when {
                                        cur.targetMicActive -> "Live · ${cur.peerName}'s mic active"
                                        cur.targetConnected -> "${cur.peerName} listening…"
                                        else -> "Calling ${cur.peerName}'s phone…"
                                    }
                                } else {
                                    if (cur.selfMuted || cur.micBlockedInBackground) {
                                        "${cur.peerName} speaking · Tap notif for your mic"
                                    } else {
                                        "2-way live voice with ${cur.peerName}"
                                    }
                                }
                                _state.value = cur.copy(connecting = false, connected = true, statusText = status)
                            }
                            Constants.CONNECTION_STATE_FAILED -> {
                                scheduleAutoReconnect(appCtx, firestore, "Connection failed", forceRefreshToken = true)
                            }
                        }
                    }
                }

                override fun onError(err: Int) {
                    mainHandler.post {
                        if (gen != agoraGeneration || !_state.value.active) return@post
                        Log.w(TAG, "Agora LiveTalk error=$err")
                        if (err == Constants.ERR_INVALID_APP_ID) {
                            AgoraTokenProvider.invalidateCache()
                            if (_state.value.role == AdminLiveTalkRole.CALLER) {
                                failSession(appCtx, firestore, WatchPartyFirebase.auth(appCtx), "Voice error ($err)")
                            } else {
                                endCall(appCtx, firestore, WatchPartyFirebase.auth(appCtx))
                            }
                        } else if (
                            err == Constants.ERR_INVALID_TOKEN ||
                            err == Constants.ERR_TOKEN_EXPIRED ||
                            err == Constants.ERR_JOIN_CHANNEL_REJECTED ||
                            err == Constants.ERR_LOAD_MEDIA_ENGINE
                        ) {
                            scheduleAutoReconnect(appCtx, firestore, "Voice error ($err)", forceRefreshToken = true)
                        }
                    }
                }
            }

            val config = RtcEngineConfig().apply {
                mContext = appCtx
                mAppId = bundle.appId
                mAreaCode = RtcEngineConfig.AreaCode.AREA_CODE_IN
                mAudioScenario = Constants.AUDIO_SCENARIO_GAME_STREAMING
                mEventHandler = handler
            }
            val engine = RtcEngine.create(config) ?: return@withContext false
            created = engine
            agoraEngine = engine

            // Match VoiceCallManager exactly so Android/HyperOS and Bluetooth headsets
            // keep clean, unbroken audio instead of narrowband COMMUNICATION gating.
            engine.setChannelProfile(Constants.CHANNEL_PROFILE_LIVE_BROADCASTING)
            engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
            engine.setAudioProfile(qualityController.currentTier.agoraProfile)
            engine.setAudioScenario(Constants.AUDIO_SCENARIO_GAME_STREAMING)
            engine.enableAudio()
            try {
                // Keep AI NS disabled (Balance mode 0) by default so re-including the .so for
                // optional room-call Voice Lab never activates aggressive mode-1 clipping here.
                engine.setAINSMode(false, 0)
            } catch (_: Throwable) {
            }
            for (param in arrayOf(
                "{\"che.audio.enable.ns\":true}",
                "{\"che.audio.enable.aec\":true}",
                "{\"che.audio.enable.agc\":true}",
                "{\"che.audio.opus.fec\":true}",
                "{\"che.audio.opus.dtx\":false}",
            )) {
                try {
                    engine.setParameters(param)
                } catch (_: Throwable) {
                }
            }
            engine.enableAudioVolumeIndication(250, 3, true)
            val btConnected = hasBluetoothAudioOutputDevice(appCtx)
            val btMicEnabled = AppSettingsStore.getBluetoothMicEnabled(appCtx)
            try {
                engine.setParameters(
                    if (btConnected && !btMicEnabled) {
                        "{\"che.audio.force_bluetooth_a2dp\":true}"
                    } else {
                        "{\"che.audio.force_bluetooth_a2dp\":false}"
                    },
                )
            } catch (_: Throwable) {
            }
            engine.setDefaultAudioRoutetoSpeakerphone(speakerDefault)
            engine.adjustPlaybackSignalVolume(150)
            engine.enableLocalAudio(publishMic)
            engine.muteLocalAudioStream(!publishMic)

            val mediaOpts = ChannelMediaOptions().apply {
                autoSubscribeAudio = true
                publishMicrophoneTrack = publishMic
                clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
            }
            val rc = engine.joinChannel(bundle.token, bundle.channel, localUid, mediaOpts)
            if (rc != 0) {
                if (agoraEngine === engine) agoraEngine = null
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
                return@withContext false
            }
            if (gen != agoraGeneration || !_state.value.active) {
                if (agoraEngine === engine) agoraEngine = null
                try {
                    engine.leaveChannel()
                } catch (_: Throwable) {
                }
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
                return@withContext false
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "AdminLiveTalk Agora join failed", t)
            val failed = created
            if (failed != null) {
                if (agoraEngine === failed) agoraEngine = null
                try {
                    failed.leaveChannel()
                } catch (_: Throwable) {
                }
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
            }
            false
        }
    }

    private fun teardownSessionOnly(appCtx: Context, stopFgs: Boolean) {
        agoraGeneration++
        tokenJob?.cancel(); tokenJob = null
        remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        qualityController.reset(VoiceQualityTier.SAVER)
        stopAudioDeviceCallback()
        userManualSpeakerOverride = null
        activePublishMic = false
        remoteDisconnectWatchdogJob?.cancel(); remoteDisconnectWatchdogJob = null
        stopOutgoingListenerOnly()
        activeRole = AdminLiveTalkRole.NONE
        activeCallId = ""
        activeChannel = ""
        activeCallDocTargetUid = ""
        activeAgoraLocalUid = 0
        targetCallStartedAtWallMs = 0L
        val engine = agoraEngine
        agoraEngine = null
        if (engine != null) {
            try {
                agoraExecutor.execute {
                    try {
                        engine.leaveChannel()
                    } catch (_: Throwable) {
                    }
                    try {
                        RtcEngine.destroy()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (stopFgs) {
            VoiceForegroundService.stop(appCtx)
        }
        cancelTargetNotification(appCtx)
        releaseLocks()
    }

    private fun scheduleAutoReconnect(
        appCtx: Context,
        firestore: FirebaseFirestore?,
        reason: String,
        forceRefreshToken: Boolean = true,
    ) {
        if (!_state.value.active || activeChannel.isBlank() || activeAgoraLocalUid == 0) return
        if (reconnectAttempt >= maxAutoReconnectAttempts) {
            if (_state.value.role == AdminLiveTalkRole.CALLER) {
                failSession(appCtx, firestore, WatchPartyFirebase.auth(appCtx), "Connection lost")
            } else {
                endCall(appCtx, firestore, WatchPartyFirebase.auth(appCtx))
            }
            return
        }
        val attempt = ++reconnectAttempt
        val delayMs = when (attempt) {
            1 -> 1_200L
            2 -> 2_500L
            3 -> 4_500L
            else -> 7_000L
        }
        val channel = activeChannel
        val localUid = activeAgoraLocalUid
        val publishMic = activePublishMic && !_state.value.selfMuted
        val speakerNow = _state.value.speakerOn
        val gen = ++agoraGeneration
        Log.w(TAG, "Auto-reconnecting LiveTalk ($attempt/$maxAutoReconnectAttempts) after: $reason")
        _state.value = _state.value.copy(
            connecting = true,
            statusText = "Reconnecting ($attempt/$maxAutoReconnectAttempts)…",
        )
        if (forceRefreshToken) {
            AgoraTokenProvider.invalidateCache()
        }
        val deadEngine = agoraEngine
        agoraEngine = null
        if (deadEngine != null) {
            try {
                agoraExecutor.execute {
                    try {
                        deadEngine.leaveChannel()
                    } catch (_: Throwable) {
                    }
                    try {
                        RtcEngine.destroy()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (gen != agoraGeneration || !_state.value.active) return@launch
            val bundle = AgoraTokenProvider.fetchToken(
                channel = channel,
                uid = localUid,
                forceRefresh = forceRefreshToken,
            )
            if (gen != agoraGeneration || !_state.value.active) return@launch
            if (bundle == null) {
                scheduleAutoReconnect(appCtx, firestore, "Token refresh failed", forceRefreshToken = true)
                return@launch
            }
            val joined = joinAgoraChannel(
                appCtx = appCtx,
                firestore = firestore,
                bundle = bundle,
                localUid = localUid,
                publishMic = publishMic,
                speakerDefault = speakerNow,
                gen = gen,
            )
            if (gen != agoraGeneration || !_state.value.active) return@launch
            if (!joined) {
                scheduleAutoReconnect(appCtx, firestore, "Rejoin failed", forceRefreshToken = true)
            }
        }
    }

    private fun applyAdaptiveQualityTier(tier: VoiceQualityTier) {
        runOnAgoraThread { eng ->
            eng.setAudioProfile(tier.agoraProfile)
            Log.i(TAG, "LiveTalk adaptive voice quality -> ${tier.label} (~${tier.approxKbps} kbps)")
        }
    }

    private fun startAudioDeviceCallback(appCtx: Context) {
        if (bluetoothMicSyncJob?.isActive != true) {
            var lastBtMic = AppSettingsStore.getBluetoothMicEnabled(appCtx)
            bluetoothMicSyncJob = scope.launch {
                AppSettingsStore.bluetoothMicEnabledFlow.collect { enabled ->
                    if (!_state.value.active || enabled == lastBtMic) return@collect
                    lastBtMic = enabled
                    val btConnected = hasBluetoothAudioOutputDevice(appCtx)
                    if (!btConnected) return@collect
                    val forceA2dp = !enabled
                    runOnAgoraThread { eng ->
                        eng.setParameters(
                            if (forceA2dp) {
                                "{\"che.audio.force_bluetooth_a2dp\":true}"
                            } else {
                                "{\"che.audio.force_bluetooth_a2dp\":false}"
                            },
                        )
                    }
                }
            }
        }
        if (audioDeviceCallback != null) return
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        lastHeadsetConnected = hasHeadsetConnected(appCtx)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (!addedDevices.isNullOrEmpty()) scheduleAudioRoutingRefresh(appCtx)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (!removedDevices.isNullOrEmpty()) scheduleAudioRoutingRefresh(appCtx)
            }
        }
        try {
            am.registerAudioDeviceCallback(cb, mainHandler)
            audioDeviceCallback = cb
        } catch (_: Throwable) {
        }
    }

    private fun stopAudioDeviceCallback() {
        audioDeviceDebounceJob?.cancel(); audioDeviceDebounceJob = null
        bluetoothMicSyncJob?.cancel(); bluetoothMicSyncJob = null
        val cb = audioDeviceCallback ?: return
        audioDeviceCallback = null
        try {
            val am = appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.unregisterAudioDeviceCallback(cb)
        } catch (_: Throwable) {
        }
    }

    private fun scheduleAudioRoutingRefresh(appCtx: Context) {
        audioDeviceDebounceJob?.cancel()
        audioDeviceDebounceJob = scope.launch {
            delay(250L)
            if (!_state.value.active) return@launch
            val connected = hasHeadsetConnected(appCtx)
            if (connected == lastHeadsetConnected) return@launch
            lastHeadsetConnected = connected
            val expectedGen = agoraGeneration
            if (connected) {
                userManualSpeakerOverride = null
                _state.value = _state.value.copy(speakerOn = false)
                val btConnected = hasBluetoothAudioOutputDevice(appCtx)
                val btMicEnabled = AppSettingsStore.getBluetoothMicEnabled(appCtx)
                val forceA2dp = btConnected && !btMicEnabled
                runOnAgoraThread(expectedGen = expectedGen) { eng ->
                    eng.setParameters(
                        if (forceA2dp) {
                            "{\"che.audio.force_bluetooth_a2dp\":true}"
                        } else {
                            "{\"che.audio.force_bluetooth_a2dp\":false}"
                        },
                    )
                    eng.setEnableSpeakerphone(false)
                }
            } else {
                val targetSpeaker = userManualSpeakerOverride ?: true
                _state.value = _state.value.copy(speakerOn = targetSpeaker)
                runOnAgoraThread(expectedGen = expectedGen) { eng ->
                    eng.setParameters("{\"che.audio.force_bluetooth_a2dp\":false}")
                    eng.setEnableSpeakerphone(targetSpeaker)
                }
            }
        }
    }

    private fun hasBluetoothAudioOutputDevice(appCtx: Context): Boolean = try {
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { info ->
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        } == true
    } catch (_: Throwable) {
        false
    }

    private fun hasHeadsetConnected(appCtx: Context): Boolean = try {
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { info ->
            info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                info.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        } == true
    } catch (_: Throwable) {
        false
    }

    private fun acquireLocks(appCtx: Context) {
        try {
            if (wakeLock?.isHeld != true) {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:AdminLiveTalk")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKELOCK_MS)
                }
            }
        } catch (_: Throwable) {
        }
        try {
            if (wifiLock?.isHeld != true) {
                val wm = appCtx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "WatchParty:AdminLiveTalkWifi")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseLocks() {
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

    private fun ensureTargetChannel(appCtx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(NOTIF_CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            NOTIF_CHANNEL_ID,
            "Direct Admin Live Voice",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "2-way live voice talk initiated from Admin Dashboard"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 120L, 80L, 120L)
        }
        nm.createNotificationChannel(ch)
    }

    /** Builds the single shared notification while this device is the target of an active Live Talk. */
    fun buildCurrentNotification(appCtx: Context): Notification? {
        val cur = _state.value
        if (!cur.active || cur.role != AdminLiveTalkRole.TARGET) return null
        return buildTargetNotification(
            appCtx = appCtx.applicationContext,
            callerName = cur.peerName.ifBlank { "Admin" },
            micActive = cur.targetMicActive && !cur.micBlockedInBackground,
            muted = cur.selfMuted,
        )
    }

    private fun buildTargetNotification(
        appCtx: Context,
        callerName: String,
        micActive: Boolean,
        muted: Boolean,
    ): Notification {
        ensureTargetChannel(appCtx)
        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            appCtx,
            720,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val muteIntent = Intent(appCtx, PresenceService::class.java).apply {
            action = PresenceService.ACTION_LIVE_TALK_MUTE
        }
        val mutePi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                appCtx,
                721,
                muteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getService(
                appCtx,
                721,
                muteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val endIntent = Intent(appCtx, PresenceService::class.java).apply {
            action = PresenceService.ACTION_LIVE_TALK_END
        }
        val endPi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                appCtx,
                722,
                endIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getService(
                appCtx,
                722,
                endIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val safeCallerName = callerName.ifBlank { "Admin" }
        val subtitle = when {
            muted -> "You are muted · Tap Unmute or Open"
            micActive -> "2-way live talk · Both can speak now"
            else -> "Listening live · Tap to turn on your mic"
        }

        return NotificationCompat.Builder(appCtx, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setColor(0xFF38BDF8.toInt())
            .setContentTitle("$safeCallerName · Live Voice")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setWhen(targetCallStartedAtWallMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(openPi)
            .addAction(0, if (muted) "Unmute" else "Mute", mutePi)
            .addAction(0, "End", endPi)
            .build()
    }

    private fun updateTargetNotification(
        appCtx: Context,
        callerName: String,
        micActive: Boolean,
        muted: Boolean,
    ) {
        try {
            val notif = buildTargetNotification(
                appCtx = appCtx,
                callerName = callerName,
                micActive = micActive,
                muted = muted,
            )
            val nm = appCtx.getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, notif)
        } catch (_: Throwable) {
        }
    }

    private fun cancelTargetNotification(appCtx: Context) {
        try {
            if (PresenceService.isRunning()) {
                val nm = appCtx.getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIF_ID, PresenceService.buildIdleNotification(appCtx))
            } else {
                val nm = appCtx.getSystemService(NotificationManager::class.java)
                nm?.cancel(NOTIF_ID)
            }
        } catch (_: Throwable) {
        }
    }
}
