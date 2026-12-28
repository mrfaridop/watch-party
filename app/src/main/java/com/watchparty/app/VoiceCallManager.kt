package com.watchparty.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.watchparty.app.core.voice.AdaptiveVoiceQualityController
import com.watchparty.app.core.voice.AgoraDataSyncCodec
import com.watchparty.app.core.voice.VoiceQualityTier
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.DataStreamConfig
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.roundToInt

enum class VoiceStatus {
    OFF,
    WAITING_FRIEND,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/**
 * Pure Agora HD Voice manager for Watch Party.
 *
 * Uses Agora Voice-Only SDK (`AUDIO_SCENARIO_GAME_STREAMING`) so music playback stays
 * crystal-clear in stereo while voice runs over low-latency APAC/India SD-RTN edges
 * with automatic Wi-Fi <-> 5G roaming, Bluetooth headset hot-swap, external phone-call
 * auto-pause, live volume-indication waveforms, and smooth music auto-ducking.
 */
class VoiceCallManager(
    context: Context,
    private val myClientId: String,
    private val roomCode: String = "",
    private val onSendVoiceActive: (active: Boolean, force: Boolean) -> Unit,
    private val onVoiceCallModeChanged: (Boolean) -> Unit,
    private val onMusicDuckChanged: (Float) -> Unit = {},
    private val onDataStreamMessage: (String) -> Unit = {},
) {
    companion object {
        private const val TAG = "WatchPartyAgora"
    }

    private val appCtx = context.applicationContext
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val agoraLifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "wp-agora-lifecycle").apply { isDaemon = true }
    }
    private val agoraDispatcher = agoraLifecycleExecutor.asCoroutineDispatcher()

    var voiceEnabled by mutableStateOf(false)
        private set
    var selfMuted by mutableStateOf(false)
        private set
    var voiceStatus by mutableStateOf(VoiceStatus.OFF)
        private set
    var remoteVoiceName by mutableStateOf("")
        private set
    var statusMessage by mutableStateOf("")
        private set
    var remoteFriendWaiting by mutableStateOf(false)
        private set
    var voiceBoostEnabled by mutableStateOf(AppSettingsStore.getVoiceBoostEnabled(appCtx))
        private set
    var voiceGain by mutableStateOf(AppSettingsStore.getVoiceGain(appCtx))
        private set
    var autoDuckEnabled by mutableStateOf(AppSettingsStore.getAutoDuckEnabled(appCtx))
        private set
    var bluetoothHeadsetConnected by mutableStateOf(false)
        private set
    var remoteSpeaking by mutableStateOf(false)
        private set
    var remoteAudioLevel by mutableStateOf(0f)
        private set
    var voicePingMs by mutableStateOf<Int?>(null)
        private set
    var voicePacketLossPct by mutableStateOf(0)
        private set
    var voiceQualityMode by mutableStateOf("auto")
        private set
    var voiceQualityTier by mutableStateOf(VoiceQualityTier.SAVER)
        private set
    var studioVoiceEqEnabled by mutableStateOf(false)
        private set
    var ainsEnabled by mutableStateOf(AppSettingsStore.getVoiceAinsEnabled(appCtx))
        private set
    var rawMicModeEnabled by mutableStateOf(AppSettingsStore.getVoiceRawMicEnabled(appCtx))
        private set
    var chatroomScenarioEnabled by mutableStateOf(AppSettingsStore.getVoiceChatroomScenario(appCtx))
        private set
    var micGainPercent by mutableStateOf(AppSettingsStore.getVoiceMicGainPercent(appCtx))
        private set
    var aecEnabled by mutableStateOf(AppSettingsStore.getVoiceAecEnabled(appCtx))
        private set
    var agcEnabled by mutableStateOf(AppSettingsStore.getVoiceAgcEnabled(appCtx))
        private set
    var voiceCheckPhase by mutableStateOf("idle")
        private set
    var voiceCheckProgress by mutableStateOf(0f)
        private set
    var voiceCheckMessage by mutableStateOf("")
        private set
    var pausedForExternalCall by mutableStateOf(false)
        private set
    var bluetoothMicEnabled by mutableStateOf(AppSettingsStore.getBluetoothMicEnabled(appCtx))
        private set

    @Volatile
    private var agoraEngine: RtcEngine? = null
    @Volatile
    private var agoraDataStreamId: Int = -1
    @Volatile
    private var agoraActive: Boolean = false
    @Volatile
    private var agoraConnecting: Boolean = false
    @Volatile
    private var agoraReconnecting: Boolean = false
    @Volatile
    private var lastForceBtA2dp: Boolean? = null
    @Volatile
    private var lastSpeakerRoute: Boolean? = null
    private var agoraTokenJob: Job? = null
    private var agoraPrefetchJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt: Int = 0
    private val maxAutoReconnectAttempts = 4
    private val qualityController = AdaptiveVoiceQualityController(VoiceQualityTier.SAVER)
    private var remoteSpeechWatchdogJob: Job? = null
    private var audioDeviceDebounceJob: Job? = null
    private var voiceCheckJob: Job? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var audioModeListener: AudioManager.OnModeChangedListener? = null
    @Volatile private var latestPeers: List<Peer> = emptyList()
    @Volatile private var remoteAgoraUid: Int = 0
    private val agoraLocalUid: Int = AgoraTokenProvider.deterministicUidFor(myClientId)
    @Volatile private var agoraGeneration: Long = 0L
    private var lastRemoteSpeechAtMs: Long = 0L

    init {
        AppSettingsStore.init(appCtx)
        hasBluetoothAudioOutputDevice()
        scope.launch {
            AppSettingsStore.voiceGainFlow.collect { gain ->
                if (kotlin.math.abs(voiceGain - gain) > 0.01f) {
                    voiceGain = gain
                    applyRemoteVoiceGain()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceBoostEnabledFlow.collect { enabled ->
                if (voiceBoostEnabled != enabled) {
                    voiceBoostEnabled = enabled
                    applyRemoteVoiceGain()
                    updateMusicDuckState()
                }
            }
        }
        scope.launch {
            AppSettingsStore.autoDuckEnabledFlow.collect { enabled ->
                if (autoDuckEnabled != enabled) {
                    autoDuckEnabled = enabled
                    updateMusicDuckState()
                }
            }
        }
        scope.launch {
            AppSettingsStore.bluetoothMicEnabledFlow.collect { enabled ->
                if (bluetoothMicEnabled != enabled) {
                    bluetoothMicEnabled = enabled
                    refreshAudioRouting()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceAinsEnabledFlow.collect { enabled ->
                if (ainsEnabled != enabled) {
                    ainsEnabled = enabled
                    applyVoiceProcessingLive()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceRawMicEnabledFlow.collect { enabled ->
                if (rawMicModeEnabled != enabled) {
                    rawMicModeEnabled = enabled
                    applyVoiceProcessingLive()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceChatroomScenarioFlow.collect { enabled ->
                if (chatroomScenarioEnabled != enabled) {
                    chatroomScenarioEnabled = enabled
                    applyVoiceProcessingLive()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceMicGainPercentFlow.collect { pct ->
                if (micGainPercent != pct) {
                    micGainPercent = pct
                    runOnAgoraThread { eng ->
                        eng.adjustRecordingSignalVolume(pct.coerceIn(50, 200))
                    }
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceAecEnabledFlow.collect { enabled ->
                if (aecEnabled != enabled) {
                    aecEnabled = enabled
                    applyVoiceProcessingLive()
                }
            }
        }
        scope.launch {
            AppSettingsStore.voiceAgcEnabledFlow.collect { enabled ->
                if (agcEnabled != enabled) {
                    agcEnabled = enabled
                    applyVoiceProcessingLive()
                }
            }
        }
        prefetchToken()
    }

    fun prefetchToken() {
        if (roomCode.isBlank() || !AgoraTokenProvider.isConfigured()) return
        if (AgoraTokenProvider.hasValidCachedToken(roomCode, agoraLocalUid)) return
        if (agoraPrefetchJob?.isActive == true) return
        agoraPrefetchJob = scope.launch(Dispatchers.IO) {
            AgoraTokenProvider.fetchToken(
                channel = roomCode,
                uid = agoraLocalUid,
            )
        }
    }

    fun setVoiceCallEnabled(enabled: Boolean) {
        if (voiceEnabled == enabled) return
        if (enabled) startVoiceMode() else stopVoiceMode()
    }

    private fun runOnAgoraThread(
        expectedGen: Long = agoraGeneration,
        action: (RtcEngine) -> Unit,
    ) {
        try {
            agoraLifecycleExecutor.execute {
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

    private fun applyLocalMicState(engine: RtcEngine? = agoraEngine) {
        val micActive = !selfMuted && !pausedForExternalCall
        if (engine != null && Thread.currentThread().name == "wp-agora-lifecycle") {
            try {
                // Release Android AudioRecord when muted so the OS mic privacy dot turns off.
                engine.enableLocalAudio(micActive)
                engine.muteLocalAudioStream(!micActive)
            } catch (_: Throwable) {
            }
            return
        }
        runOnAgoraThread { eng ->
            // Release Android AudioRecord when muted so the OS mic privacy dot turns off.
            eng.enableLocalAudio(micActive)
            eng.muteLocalAudioStream(!micActive)
        }
    }

    fun toggleMute(): Boolean {
        if (!voiceEnabled) return false
        selfMuted = !selfMuted
        applyLocalMicState()
        return selfMuted
    }

    fun toggleVoiceBoost(): Boolean {
        voiceBoostEnabled = !voiceBoostEnabled
        AppSettingsStore.setVoiceBoostEnabled(appCtx, voiceBoostEnabled)
        applyRemoteVoiceGain()
        updateMusicDuckState()
        return voiceBoostEnabled
    }

    fun setVoiceGainLevel(gain: Float) {
        val clamped = gain.coerceIn(0.2f, 2.0f)
        voiceGain = clamped
        AppSettingsStore.setVoiceGain(appCtx, clamped)
        applyRemoteVoiceGain()
    }

    fun setAutoDuck(enabled: Boolean) {
        if (autoDuckEnabled == enabled) return
        autoDuckEnabled = enabled
        AppSettingsStore.setAutoDuckEnabled(appCtx, enabled)
        updateMusicDuckState()
    }

    fun setBluetoothMic(enabled: Boolean) {
        if (bluetoothMicEnabled == enabled) return
        bluetoothMicEnabled = enabled
        AppSettingsStore.setBluetoothMicEnabled(appCtx, enabled)
        refreshAudioRouting(forceReapplyMic = true)
    }

    fun refreshAudioRouting(forceReapplyMic: Boolean = false) {
        val btConnected = hasBluetoothAudioOutputDevice()
        bluetoothHeadsetConnected = btConnected
        if (!voiceEnabled || (!agoraActive && !agoraConnecting)) return
        val useSpeaker = !btConnected && !hasWiredOrUsbAudioOutputDevice()
        val forceA2dp = btConnected && !bluetoothMicEnabled
        val updateA2dp = forceA2dp != lastForceBtA2dp
        val updateSpeaker = useSpeaker != lastSpeakerRoute
        if (updateA2dp || updateSpeaker || forceReapplyMic) {
            lastForceBtA2dp = forceA2dp
            lastSpeakerRoute = useSpeaker
            val micActive = !selfMuted && !pausedForExternalCall
            runOnAgoraThread { eng ->
                if (updateA2dp) {
                    eng.setParameters(
                        if (forceA2dp) {
                            "{\"che.audio.force_bluetooth_a2dp\":true}"
                        } else {
                            "{\"che.audio.force_bluetooth_a2dp\":false}"
                        },
                    )
                }
                if (updateSpeaker) {
                    eng.setEnableSpeakerphone(useSpeaker)
                }
                if (forceReapplyMic) {
                    eng.enableLocalAudio(micActive)
                    eng.muteLocalAudioStream(!micActive)
                }
            }
        }
        applyRemoteVoiceGain()
        updateMusicDuckState()
    }

    fun retryVoice() {
        AgoraTokenProvider.invalidateCache()
        if (voiceEnabled) {
            stopVoiceMode(stopForegroundService = true)
        }
        startVoiceMode()
    }

    fun clearError() {
        if (!voiceEnabled && voiceStatus == VoiceStatus.ERROR) {
            voiceStatus = VoiceStatus.OFF
            statusMessage = ""
        }
    }

    private fun hasMultipleJoinedUsers(): Boolean =
        latestPeers.size >= 2 && latestPeers.any { it.id != myClientId }

    fun onPeersUpdated(peers: List<Peer>) {
        latestPeers = peers
        val remotePeer = peers.firstOrNull { it.id != myClientId }
        val remoteOnVoice = peers.firstOrNull { it.id != myClientId && it.voiceActive }
        remoteFriendWaiting = remoteOnVoice != null
        remoteVoiceName = (remoteOnVoice ?: remotePeer)?.name?.takeIf { it.isNotBlank() } ?: "Friend"
        if (!voiceEnabled || !hasMultipleJoinedUsers()) {
            prefetchToken()
        }

        if (!voiceEnabled) return

        // Never open or hold an Agora RTC channel while alone in the room (saves Agora minutes).
        if (!hasMultipleJoinedUsers()) {
            if (agoraActive || agoraConnecting || reconnectJob != null) {
                pauseAgoraForWaitingFriend()
            } else if (voiceStatus != VoiceStatus.ERROR) {
                voiceStatus = VoiceStatus.WAITING_FRIEND
                statusMessage = "Voice ready · Waiting for friend…"
            }
            return
        }

        // 2+ users are now joined in the room: join the Agora channel immediately if waiting.
        if (!agoraActive && !agoraConnecting && reconnectJob == null && voiceStatus != VoiceStatus.ERROR) {
            connectAgoraChannel()
            return
        }

        if (!agoraActive || agoraReconnecting) return
        if (remoteAgoraUid != 0) {
            voiceStatus = VoiceStatus.CONNECTED
            statusMessage = if (pausedForExternalCall) {
                "Phone call · Mic paused"
            } else {
                formatConnectedStatus()
            }
        } else {
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = "Voice ready · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}'s mic…"
        }
    }

    private fun startVoiceMode() {
        stopVoiceCheck()
        if (roomCode.isBlank() || !AgoraTokenProvider.isConfigured()) {
            voiceEnabled = false
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Voice worker not configured in Admin"
            return
        }

        agoraGeneration++
        agoraTokenJob?.cancel()
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        voiceQualityMode = "auto"
        voiceQualityTier = VoiceQualityTier.SAVER
        qualityController.reset(VoiceQualityTier.SAVER)
        agoraActive = false
        agoraConnecting = false
        agoraReconnecting = false
        lastForceBtA2dp = null
        lastSpeakerRoute = null
        agoraDataStreamId = -1
        remoteAgoraUid = 0
        voicePingMs = null
        voicePacketLossPct = 0
        remoteSpeaking = false
        remoteAudioLevel = 0f

        voiceEnabled = true
        selfMuted = false
        pausedForExternalCall = isExternalPhoneCallActive()
        onSendVoiceActive(true, true)

        if (!hasMultipleJoinedUsers()) {
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = "Voice ready · Waiting for friend…"
            prefetchToken()
            return
        }

        connectAgoraChannel()
    }

    private fun connectAgoraChannel() {
        if (!voiceEnabled || !hasMultipleJoinedUsers()) return
        val gen = ++agoraGeneration
        agoraTokenJob?.cancel()
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        voiceQualityMode = "auto"
        voiceQualityTier = VoiceQualityTier.SAVER
        qualityController.reset(VoiceQualityTier.SAVER)
        agoraActive = false
        agoraConnecting = true
        agoraReconnecting = false
        lastForceBtA2dp = null
        lastSpeakerRoute = null
        agoraDataStreamId = -1
        remoteAgoraUid = 0
        voicePingMs = null
        voicePacketLossPct = 0
        remoteSpeaking = false
        remoteAudioLevel = 0f
        pausedForExternalCall = isExternalPhoneCallActive()
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting Agora HD…"

        startSystemCallbacks()
        VoiceForegroundService.start(appCtx)
        onVoiceCallModeChanged(true)

        agoraTokenJob = scope.launch {
            val bundle = AgoraTokenProvider.fetchToken(
                channel = roomCode,
                uid = agoraLocalUid,
            )
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!hasMultipleJoinedUsers()) {
                pauseAgoraForWaitingFriend()
                return@launch
            }
            if (bundle == null) {
                scheduleAutoReconnect("Token error", forceRefreshToken = true)
                return@launch
            }
            val joined = startAgoraEngineSuspend(bundle, gen)
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!hasMultipleJoinedUsers()) {
                pauseAgoraForWaitingFriend()
                return@launch
            }
            if (!joined) {
                scheduleAutoReconnect("Voice connect failed", forceRefreshToken = true)
            }
        }
    }

    private fun pauseAgoraForWaitingFriend() {
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
        teardownAgoraEngineAsync(cancelReconnect = true)
        stopSystemCallbacks()
        agoraDataStreamId = -1
        voicePingMs = null
        voicePacketLossPct = 0
        remoteSpeaking = false
        remoteAudioLevel = 0f
        voiceStatus = VoiceStatus.WAITING_FRIEND
        statusMessage = "Voice ready · Waiting for friend…"
        VoiceForegroundService.stop(appCtx)
        onVoiceCallModeChanged(false)
        onMusicDuckChanged(1.0f)
        prefetchToken()
    }

    private fun scheduleAutoReconnect(reason: String, forceRefreshToken: Boolean = true) {
        if (!voiceEnabled) return
        if (!hasMultipleJoinedUsers()) {
            pauseAgoraForWaitingFriend()
            return
        }
        if (reconnectAttempt >= maxAutoReconnectAttempts) {
            failVoice("Connection lost · Tap to retry")
            return
        }
        val attempt = ++reconnectAttempt
        val delayMs = when (attempt) {
            1 -> 1_200L
            2 -> 2_500L
            3 -> 4_500L
            else -> 7_000L
        }
        Log.w(TAG, "Auto-reconnecting Agora voice ($attempt/$maxAutoReconnectAttempts) after: $reason")
        clearRemoteSpeaking()
        teardownAgoraEngineAsync(cancelReconnect = false)
        val gen = agoraGeneration
        agoraConnecting = true
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Reconnecting ($attempt/$maxAutoReconnectAttempts)…"
        if (forceRefreshToken) {
            AgoraTokenProvider.invalidateCache()
        }
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!hasMultipleJoinedUsers()) {
                pauseAgoraForWaitingFriend()
                return@launch
            }
            val bundle = AgoraTokenProvider.fetchToken(
                channel = roomCode,
                uid = agoraLocalUid,
                forceRefresh = forceRefreshToken,
            )
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!hasMultipleJoinedUsers()) {
                pauseAgoraForWaitingFriend()
                return@launch
            }
            if (bundle == null) {
                scheduleAutoReconnect("Token refresh failed", forceRefreshToken = true)
                return@launch
            }
            val joined = startAgoraEngineSuspend(bundle, gen)
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!hasMultipleJoinedUsers()) {
                pauseAgoraForWaitingFriend()
                return@launch
            }
            if (!joined) {
                scheduleAutoReconnect("Rejoin failed", forceRefreshToken = true)
            }
        }
    }

    private fun failVoice(message: String) {
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
        teardownAgoraEngineAsync(cancelReconnect = true)
        stopSystemCallbacks()
        voiceEnabled = false
        selfMuted = false
        pausedForExternalCall = false
        voiceStatus = VoiceStatus.ERROR
        statusMessage = message
        voicePingMs = null
        voicePacketLossPct = 0
        remoteSpeaking = false
        remoteAudioLevel = 0f
        VoiceForegroundService.stop(appCtx)
        onSendVoiceActive(false, false)
        onVoiceCallModeChanged(false)
        onMusicDuckChanged(1.0f)
    }

    private fun stopVoiceMode(stopForegroundService: Boolean = true) {
        reconnectJob?.cancel(); reconnectJob = null
        reconnectAttempt = 0
        remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
        teardownAgoraEngineAsync(cancelReconnect = true)
        stopSystemCallbacks()
        voiceEnabled = false
        selfMuted = false
        pausedForExternalCall = false
        voiceStatus = VoiceStatus.OFF
        statusMessage = ""
        voicePingMs = null
        voicePacketLossPct = 0
        remoteSpeaking = false
        remoteAudioLevel = 0f
        if (stopForegroundService) {
            VoiceForegroundService.stop(appCtx)
        }
        onSendVoiceActive(false, false)
        onVoiceCallModeChanged(false)
        onMusicDuckChanged(1.0f)
    }

    private suspend fun startAgoraEngineSuspend(
        bundle: AgoraTokenProvider.AgoraTokenBundle,
        gen: Long,
    ): Boolean = withContext(agoraDispatcher) {
        var createdEngine: RtcEngine? = null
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

            val eventHandler = object : IRtcEngineEventHandler() {
                override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        if (!hasMultipleJoinedUsers()) {
                            pauseAgoraForWaitingFriend()
                            return@post
                        }
                        reconnectJob?.cancel(); reconnectJob = null
                        reconnectAttempt = 0
                        agoraConnecting = false
                        agoraReconnecting = false
                        agoraActive = true
                        try {
                            agoraLifecycleExecutor.execute {
                                val eng = agoraEngine
                                if (eng != null && voiceEnabled && agoraGeneration == gen && agoraDataStreamId < 0) {
                                    val cfg = DataStreamConfig().apply {
                                        syncWithAudio = false
                                        ordered = true
                                    }
                                    val sid = try {
                                        eng.createDataStream(cfg)
                                    } catch (_: Throwable) {
                                        -1
                                    }
                                    if (voiceEnabled && agoraGeneration == gen) {
                                        agoraDataStreamId = if (sid >= 0) sid else -1
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        if (remoteAgoraUid != 0) {
                            voiceStatus = VoiceStatus.CONNECTED
                            statusMessage = if (pausedForExternalCall) "Phone call · Mic paused" else formatConnectedStatus()
                        } else {
                            voiceStatus = VoiceStatus.WAITING_FRIEND
                            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
                            statusMessage = if (remotePeer == null) {
                                "Voice ready · Waiting for friend…"
                            } else {
                                "Voice ready · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}'s mic…"
                            }
                        }
                        refreshAudioRouting()
                    }
                }

                override fun onUserJoined(uid: Int, elapsed: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        remoteAgoraUid = uid
                        voiceStatus = VoiceStatus.CONNECTED
                        statusMessage = if (pausedForExternalCall) "Phone call · Mic paused" else formatConnectedStatus()
                        refreshAudioRouting()
                    }
                }

                override fun onStreamMessage(uid: Int, streamId: Int, data: ByteArray?) {
                    val bytes = data ?: return
                    if (bytes.isEmpty() || bytes.size > 1024 || uid == 0 || uid == agoraLocalUid) return
                    val payload = try {
                        String(bytes, Charsets.UTF_8)
                    } catch (_: Throwable) {
                        return
                    }
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        onDataStreamMessage(payload)
                    }
                }

                override fun onUserOffline(uid: Int, reason: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        if (remoteAgoraUid == uid) {
                            remoteAgoraUid = 0
                            voicePingMs = null
        voicePacketLossPct = 0
                            remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            voiceStatus = VoiceStatus.WAITING_FRIEND
                            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
                            statusMessage = if (remotePeer == null) {
                                "Voice ready · Waiting for friend…"
                            } else {
                                "Voice ready · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}'s mic…"
                            }
                            updateMusicDuckState()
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
                        if (s.uid != 0 && s.uid != agoraLocalUid && s.volume > remoteVol) {
                            remoteVol = s.volume
                        }
                    }
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        val now = SystemClock.elapsedRealtime()
                        if (remoteVol >= 12) {
                            lastRemoteSpeechAtMs = now
                            remoteAudioLevel = (remoteVol / 180f).coerceIn(0f, 1f)
                            if (!remoteSpeaking) {
                                remoteSpeaking = true
                                updateMusicDuckState()
                            }
                            armRemoteSpeechWatchdog()
                        } else if (remoteSpeaking && now - lastRemoteSpeechAtMs > 550L) {
                            clearRemoteSpeaking()
                        }
                    }
                }

                override fun onNetworkQuality(uid: Int, txQuality: Int, rxQuality: Int) {
                    if (uid != 0) return
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        if (voiceQualityMode != "auto") return@post
                        val next = qualityController.onNetworkQuality(txQuality, rxQuality)
                        if (next != null) {
                            applyAdaptiveQualityTier(next)
                        }
                    }
                }

                override fun onRtcStats(stats: RtcStats?) {
                    val s = stats ?: return
                    val rtt = s.lastmileDelay
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        if (rtt > 0) {
                            voicePingMs = rtt.coerceIn(1, 2000)
                        }
                        voicePacketLossPct = maxOf(s.txPacketLossRate, s.rxPacketLossRate).coerceIn(0, 100)
                        if (voiceQualityMode != "auto") return@post
                        val next = qualityController.onRtcStats(rtt, s.txPacketLossRate, s.rxPacketLossRate)
                        if (next != null) {
                            applyAdaptiveQualityTier(next)
                        }
                    }
                }

                override fun onTokenPrivilegeWillExpire(token: String?) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        scope.launch {
                            val fresh = AgoraTokenProvider.fetchToken(
                                channel = bundle.channel,
                                uid = agoraLocalUid,
                                forceRefresh = true,
                            )
                            if (fresh != null && voiceEnabled && gen == agoraGeneration) {
                                runOnAgoraThread(expectedGen = gen) { eng ->
                                    eng.renewToken(fresh.token)
                                }
                            }
                        }
                    }
                }

                override fun onConnectionStateChanged(state: Int, reason: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        when (state) {
                            Constants.CONNECTION_STATE_RECONNECTING -> {
                                agoraReconnecting = true
                                voicePingMs = null
        voicePacketLossPct = 0
                                clearRemoteSpeaking()
                                voiceStatus = VoiceStatus.CONNECTING
                                statusMessage = "Reconnecting Agora HD…"
                            }
                            Constants.CONNECTION_STATE_CONNECTED -> {
                                reconnectJob?.cancel(); reconnectJob = null
                                reconnectAttempt = 0
                                agoraReconnecting = false
                                applyLocalMicState()
                                if (remoteAgoraUid != 0) {
                                    voiceStatus = VoiceStatus.CONNECTED
                                    statusMessage = if (pausedForExternalCall) "Phone call · Mic paused" else formatConnectedStatus()
                                }
                            }
                            Constants.CONNECTION_STATE_FAILED -> {
                                agoraReconnecting = false
                                voicePingMs = null
        voicePacketLossPct = 0
                                scheduleAutoReconnect("Connection failed", forceRefreshToken = true)
                            }
                        }
                    }
                }

                override fun onError(err: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        Log.w(TAG, "Agora RTC error code=$err")
                        if (err == Constants.ERR_INVALID_APP_ID) {
                            AgoraTokenProvider.invalidateCache()
                            failVoice("Voice error ($err) · Retry")
                        } else if (
                            err == Constants.ERR_INVALID_TOKEN ||
                            err == Constants.ERR_TOKEN_EXPIRED ||
                            err == Constants.ERR_NOT_INITIALIZED ||
                            err == Constants.ERR_JOIN_CHANNEL_REJECTED ||
                            err == Constants.ERR_LOAD_MEDIA_ENGINE
                        ) {
                            scheduleAutoReconnect("Voice error ($err)", forceRefreshToken = true)
                        }
                    }
                }
            }

            val initialScenario = if (chatroomScenarioEnabled) {
                Constants.AUDIO_SCENARIO_CHATROOM
            } else {
                Constants.AUDIO_SCENARIO_GAME_STREAMING
            }
            val config = RtcEngineConfig().apply {
                mContext = appCtx
                mAppId = bundle.appId
                mAreaCode = RtcEngineConfig.AreaCode.AREA_CODE_IN
                mAudioScenario = initialScenario
                mEventHandler = eventHandler
            }
            val engine = RtcEngine.create(config) ?: return@withContext false
            createdEngine = engine
            // Publish the engine immediately so join callbacks (which post to the main thread)
            // can apply mute/speaker routing instead of racing a null agoraEngine.
            agoraEngine = engine
            // Use LIVE_BROADCASTING + GAME_STREAMING (or optional CHATROOM) so Android keeps
            // media/A2DP stereo audio quality intact instead of narrowband VOICE_COMMUNICATION DSP.
            engine.setChannelProfile(Constants.CHANNEL_PROFILE_LIVE_BROADCASTING)
            engine.setClientRole(Constants.CLIENT_ROLE_BROADCASTER)
            engine.setAudioProfile(qualityController.currentTier.agoraProfile)
            engine.enableAudio()
            applyVoiceProcessingToEngine(engine)
            engine.enableAudioVolumeIndication(250, 3, true)
            val btConnected = hasBluetoothAudioOutputDevice()
            val useSpeaker = !btConnected && !hasWiredOrUsbAudioOutputDevice()
            val forceA2dp = btConnected && !bluetoothMicEnabled
            lastForceBtA2dp = forceA2dp
            lastSpeakerRoute = useSpeaker
            engine.setParameters(
                if (forceA2dp) {
                    "{\"che.audio.force_bluetooth_a2dp\":true}"
                } else {
                    "{\"che.audio.force_bluetooth_a2dp\":false}"
                },
            )
            engine.setDefaultAudioRoutetoSpeakerphone(useSpeaker)
            engine.adjustPlaybackSignalVolume(desiredAgoraPlaybackVolume())
            if (studioVoiceEqEnabled) {
                applyStudioVoiceEqToEngine(engine, true)
            }
            applyLocalMicState(engine)

            val mediaOpts = ChannelMediaOptions().apply {
                autoSubscribeAudio = true
                publishMicrophoneTrack = !selfMuted && !pausedForExternalCall
                clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
            }
            val rc = engine.joinChannel(bundle.token, bundle.channel, agoraLocalUid, mediaOpts)
            if (rc != 0) {
                Log.w(TAG, "Agora joinChannel returned $rc")
                if (agoraEngine === engine) agoraEngine = null
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
                return@withContext false
            }
            if (!voiceEnabled || gen != agoraGeneration || !hasMultipleJoinedUsers()) {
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
            Log.e(TAG, "Agora engine start failed", t)
            val failed = createdEngine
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

    private fun teardownAgoraEngineAsync(cancelReconnect: Boolean = true) {
        agoraGeneration++
        agoraTokenJob?.cancel(); agoraTokenJob = null
        if (cancelReconnect) {
            reconnectJob?.cancel(); reconnectJob = null
        }
        agoraActive = false
        agoraConnecting = false
        agoraReconnecting = false
        lastForceBtA2dp = null
        lastSpeakerRoute = null
        agoraDataStreamId = -1
        remoteAgoraUid = 0
        val engineToStop = agoraEngine
        agoraEngine = null
        if (engineToStop != null) {
            try {
                agoraLifecycleExecutor.execute {
                    try {
                        engineToStop.leaveChannel()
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
    }

    fun canSendDataStream(): Boolean =
        voiceEnabled &&
            agoraActive &&
            hasMultipleJoinedUsers() &&
            remoteAgoraUid != 0 &&
            agoraDataStreamId >= 0 &&
            agoraEngine != null

    /**
     * Transmits an ephemeral or fast-lane sync packet over the active Agora RTC `DataStream`
     * (~30–60 ms). Returns `true` only when a live 2+ peer Agora stream accepted the enqueue.
     */
    fun sendDataStreamMessage(payload: String): Boolean {
        if (!canSendDataStream()) return false
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > 960) return false
        val expectedGen = agoraGeneration
        return try {
            agoraLifecycleExecutor.execute {
                val eng = agoraEngine
                val sid = agoraDataStreamId
                if (eng != null && sid >= 0 && voiceEnabled && agoraActive && agoraGeneration == expectedGen) {
                    try {
                        eng.sendStreamMessage(sid, bytes)
                    } catch (_: Throwable) {
                    }
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun desiredAgoraPlaybackVolume(): Int {
        val boost = if (voiceBoostEnabled) 1.18f else 1.0f
        return (voiceGain * 110f * boost).toInt().coerceIn(20, 200)
    }

    private fun applyRemoteVoiceGain() {
        val vol = desiredAgoraPlaybackVolume()
        runOnAgoraThread { eng ->
            eng.adjustPlaybackSignalVolume(vol)
        }
    }

    private fun armRemoteSpeechWatchdog() {
        remoteSpeechWatchdogJob?.cancel()
        remoteSpeechWatchdogJob = scope.launch {
            delay(650L)
            if (voiceEnabled && agoraActive && remoteSpeaking &&
                SystemClock.elapsedRealtime() - lastRemoteSpeechAtMs > 550L
            ) {
                clearRemoteSpeaking()
            }
        }
    }

    private fun clearRemoteSpeaking() {
        remoteSpeechWatchdogJob?.cancel()
        remoteSpeechWatchdogJob = null
        if (remoteSpeaking || remoteAudioLevel > 0f) {
            remoteSpeaking = false
            remoteAudioLevel = 0f
            updateMusicDuckState()
        }
    }

    private fun updateMusicDuckState() {
        val factor = when {
            !voiceEnabled || voiceStatus != VoiceStatus.CONNECTED -> 1.0f
            !autoDuckEnabled || !remoteSpeaking -> 1.0f
            voiceBoostEnabled -> 0.48f
            else -> 0.62f
        }
        onMusicDuckChanged(factor)
    }

    private fun normalizeVoiceQualityMode(raw: String): String = when (raw.trim().lowercase()) {
        "saver", "hd", "studio" -> raw.trim().lowercase()
        else -> "auto"
    }

    private fun tierForVoiceQualityMode(mode: String): VoiceQualityTier? = when (mode) {
        "saver" -> VoiceQualityTier.SAVER
        "hd" -> VoiceQualityTier.BALANCED
        "studio" -> VoiceQualityTier.STUDIO
        else -> null
    }

    fun selectVoiceQualityMode(mode: String) {
        val clean = normalizeVoiceQualityMode(mode)
        applyVoiceQualityModeInternal(clean)
        // Immediate 0 ms enqueue over live Agora DataStream (~15–60 ms real network delivery).
        sendDataStreamMessage(AgoraDataSyncCodec.encodeVoiceQuality(clean, myClientId))
    }

    fun applyRemoteVoiceQualityMode(mode: String) {
        val clean = normalizeVoiceQualityMode(mode)
        mainHandler.post {
            if (!voiceEnabled) return@post
            applyVoiceQualityModeInternal(clean)
        }
    }

    private fun applyVoiceQualityModeInternal(clean: String) {
        voiceQualityMode = clean
        val lockedTier = tierForVoiceQualityMode(clean)
        if (lockedTier != null) {
            qualityController.reset(lockedTier)
            applyAdaptiveQualityTier(lockedTier)
        } else {
            // Returning to Auto: keep current tier smoothly and resume adaptive switching (12s cooldown).
            qualityController.reset(voiceQualityTier)
            if (voiceStatus == VoiceStatus.CONNECTED && !pausedForExternalCall) {
                statusMessage = formatConnectedStatus()
            }
        }
    }

    private fun applyStudioVoiceEqToEngine(engine: RtcEngine, enabled: Boolean) {
        val bands = arrayOf(
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_31 to if (enabled) -6 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_62 to if (enabled) -4 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_125 to if (enabled) 2 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_250 to if (enabled) 1 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_500 to if (enabled) -2 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_1K to 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_2K to if (enabled) 1 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_4K to if (enabled) 3 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_8K to if (enabled) 2 else 0,
            Constants.AUDIO_EQUALIZATION_BAND_FREQUENCY.AUDIO_EQUALIZATION_BAND_16K to 0,
        )
        for ((band, gainDb) in bands) {
            try {
                engine.setLocalVoiceEqualization(band, gainDb)
            } catch (_: Throwable) {
            }
        }
        Log.i(TAG, "Studio Voice EQ -> ${if (enabled) "ON" else "OFF"}")
    }

    fun selectStudioVoiceEq(enabled: Boolean) {
        studioVoiceEqEnabled = enabled
        runOnAgoraThread { eng ->
            applyStudioVoiceEqToEngine(eng, enabled)
        }
        // Immediate 0 ms enqueue over live Agora DataStream (~15–60 ms real network delivery).
        sendDataStreamMessage(AgoraDataSyncCodec.encodeVoiceEq(enabled, myClientId))
    }

    fun applyRemoteStudioVoiceEq(enabled: Boolean) {
        mainHandler.post {
            if (!voiceEnabled) return@post
            studioVoiceEqEnabled = enabled
            runOnAgoraThread { eng ->
                applyStudioVoiceEqToEngine(eng, enabled)
            }
        }
    }

    private fun applyVoiceProcessingToEngine(engine: RtcEngine) {
        val scenario = if (chatroomScenarioEnabled) {
            Constants.AUDIO_SCENARIO_CHATROOM
        } else {
            Constants.AUDIO_SCENARIO_GAME_STREAMING
        }
        val effectiveAins = ainsEnabled && !rawMicModeEnabled
        val effectiveNs = !rawMicModeEnabled
        val effectiveAec = if (rawMicModeEnabled) false else aecEnabled
        val effectiveAgc = agcEnabled
        val gainPct = micGainPercent.coerceIn(50, 200)
        try {
            engine.setAudioScenario(scenario)
        } catch (_: Throwable) {
        }
        try {
            // Always Balance mode (0) to keep voice natural; never Aggressive mode (1).
            engine.setAINSMode(effectiveAins, 0)
        } catch (_: Throwable) {
        }
        for (param in arrayOf(
            "{\"che.audio.enable.ns\":$effectiveNs}",
            "{\"che.audio.enable.aec\":$effectiveAec}",
            "{\"che.audio.enable.agc\":$effectiveAgc}",
            "{\"che.audio.opus.fec\":true}",
            "{\"che.audio.opus.dtx\":false}",
        )) {
            try {
                engine.setParameters(param)
            } catch (_: Throwable) {
            }
        }
        try {
            engine.adjustRecordingSignalVolume(gainPct)
        } catch (_: Throwable) {
        }
        Log.i(
            TAG,
            "Voice Lab applied -> scenario=${if (chatroomScenarioEnabled) "CHATROOM" else "GAME_STREAMING"} " +
                "ains=$effectiveAins(mode=0) ns=$effectiveNs aec=$effectiveAec agc=$effectiveAgc gain=$gainPct%",
        )
    }

    private fun applyVoiceProcessingLive() {
        runOnAgoraThread { eng ->
            applyVoiceProcessingToEngine(eng)
        }
    }

    private fun broadcastVoiceLabState() {
        // Immediate 0 ms enqueue over live Agora DataStream (~15–60 ms real network delivery).
        sendDataStreamMessage(
            AgoraDataSyncCodec.encodeVoiceLab(
                ains = ainsEnabled,
                raw = rawMicModeEnabled,
                chatroom = chatroomScenarioEnabled,
                micGainPercent = micGainPercent,
                aec = aecEnabled,
                agc = agcEnabled,
                by = myClientId,
            ),
        )
    }

    fun applyRemoteVoiceLab(
        ains: Boolean,
        raw: Boolean,
        chatroom: Boolean,
        gainPct: Int,
        aec: Boolean,
        agc: Boolean,
    ) {
        mainHandler.post {
            if (!voiceEnabled) return@post
            val nextRaw = raw
            val nextAins = if (nextRaw) false else ains
            val nextAec = if (nextRaw) false else aec
            val nextGain = gainPct.coerceIn(50, 200)
            ainsEnabled = nextAins
            rawMicModeEnabled = nextRaw
            chatroomScenarioEnabled = chatroom
            micGainPercent = nextGain
            aecEnabled = nextAec
            agcEnabled = agc
            AppSettingsStore.setVoiceAinsEnabled(appCtx, nextAins)
            AppSettingsStore.setVoiceRawMicEnabled(appCtx, nextRaw)
            AppSettingsStore.setVoiceChatroomScenario(appCtx, chatroom)
            AppSettingsStore.setVoiceMicGainPercent(appCtx, nextGain)
            AppSettingsStore.setVoiceAecEnabled(appCtx, nextAec)
            AppSettingsStore.setVoiceAgcEnabled(appCtx, agc)
            applyVoiceProcessingLive()
        }
    }

    fun selectAinsEnabled(enabled: Boolean) {
        ainsEnabled = enabled
        AppSettingsStore.setVoiceAinsEnabled(appCtx, enabled)
        if (enabled && rawMicModeEnabled) {
            rawMicModeEnabled = false
            AppSettingsStore.setVoiceRawMicEnabled(appCtx, false)
            if (!aecEnabled) {
                aecEnabled = true
                AppSettingsStore.setVoiceAecEnabled(appCtx, true)
            }
        }
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun selectRawMicMode(enabled: Boolean) {
        rawMicModeEnabled = enabled
        AppSettingsStore.setVoiceRawMicEnabled(appCtx, enabled)
        if (enabled) {
            if (ainsEnabled) {
                ainsEnabled = false
                AppSettingsStore.setVoiceAinsEnabled(appCtx, false)
            }
            aecEnabled = false
            AppSettingsStore.setVoiceAecEnabled(appCtx, false)
        } else {
            aecEnabled = true
            AppSettingsStore.setVoiceAecEnabled(appCtx, true)
        }
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun selectChatroomScenario(enabled: Boolean) {
        chatroomScenarioEnabled = enabled
        AppSettingsStore.setVoiceChatroomScenario(appCtx, enabled)
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun selectMicGainPercent(percent: Int) {
        val clamped = percent.coerceIn(50, 200)
        if (micGainPercent == clamped) return
        micGainPercent = clamped
        AppSettingsStore.setVoiceMicGainPercent(appCtx, clamped)
        runOnAgoraThread { eng ->
            eng.adjustRecordingSignalVolume(clamped)
        }
        broadcastVoiceLabState()
    }

    fun selectAecEnabled(enabled: Boolean) {
        if (rawMicModeEnabled) return
        aecEnabled = enabled
        AppSettingsStore.setVoiceAecEnabled(appCtx, enabled)
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun selectAgcEnabled(enabled: Boolean) {
        agcEnabled = enabled
        AppSettingsStore.setVoiceAgcEnabled(appCtx, enabled)
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun applyVoiceLabPreset(preset: String) {
        when (preset) {
            "quiet" -> {
                ainsEnabled = false
                rawMicModeEnabled = true
                chatroomScenarioEnabled = false
                aecEnabled = false
                agcEnabled = false
                micGainPercent = 110
            }
            "noisy" -> {
                ainsEnabled = true
                rawMicModeEnabled = false
                chatroomScenarioEnabled = true
                aecEnabled = true
                agcEnabled = true
                micGainPercent = 100
            }
            "chat" -> {
                ainsEnabled = false
                rawMicModeEnabled = false
                chatroomScenarioEnabled = true
                aecEnabled = true
                agcEnabled = true
                micGainPercent = 100
            }
            else -> {
                ainsEnabled = false
                rawMicModeEnabled = false
                chatroomScenarioEnabled = false
                aecEnabled = true
                agcEnabled = true
                micGainPercent = 100
            }
        }
        AppSettingsStore.setVoiceAinsEnabled(appCtx, ainsEnabled)
        AppSettingsStore.setVoiceRawMicEnabled(appCtx, rawMicModeEnabled)
        AppSettingsStore.setVoiceChatroomScenario(appCtx, chatroomScenarioEnabled)
        AppSettingsStore.setVoiceAecEnabled(appCtx, aecEnabled)
        AppSettingsStore.setVoiceAgcEnabled(appCtx, agcEnabled)
        AppSettingsStore.setVoiceMicGainPercent(appCtx, micGainPercent)
        applyVoiceProcessingLive()
        broadcastVoiceLabState()
    }

    fun toggleVoiceCheck() {
        if (voiceCheckJob?.isActive == true) {
            stopVoiceCheck()
            return
        }
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            voiceCheckPhase = "blocked"
            voiceCheckProgress = 0f
            voiceCheckMessage = "Allow microphone permission first"
            return
        }
        if (voiceEnabled && (agoraActive || agoraConnecting)) {
            voiceCheckPhase = "blocked"
            voiceCheckProgress = 0f
            voiceCheckMessage = "Stop live call first to test mic"
            return
        }

        val gainMultiplier = micGainPercent.coerceIn(50, 200) / 100f
        voiceCheckPhase = "recording"
        voiceCheckProgress = 0f
        voiceCheckMessage = "Recording 3s · speak softly or whisper into phone mic"

        voiceCheckJob = scope.launch(Dispatchers.IO) {
            var recorder: AudioRecord? = null
            var player: AudioTrack? = null
            try {
                val sampleRates = intArrayOf(48000, 44100, 16000)
                var chosenRate = 16000
                var minBuf = 0
                for (rate in sampleRates) {
                    val bufSize = AudioRecord.getMinBufferSize(
                        rate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    if (bufSize <= 0) continue
                    val candidate = try {
                        AudioRecord(
                            MediaRecorder.AudioSource.MIC,
                            rate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize * 2,
                        )
                    } catch (_: Throwable) {
                        null
                    }
                    if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                        recorder = candidate
                        chosenRate = rate
                        minBuf = bufSize
                        break
                    } else {
                        try {
                            candidate?.release()
                        } catch (_: Throwable) {
                        }
                    }
                }
                val rec = recorder
                if (rec == null) {
                    mainHandler.post {
                        voiceCheckPhase = "blocked"
                        voiceCheckProgress = 0f
                        voiceCheckMessage = "Mic busy or unavailable"
                    }
                    return@launch
                }

                val totalSamples = chosenRate * 3
                val recorded = ShortArray(totalSamples)
                val readChunk = ShortArray((minBuf / 2).coerceIn(256, 2048))
                var offset = 0
                rec.startRecording()
                while (isActive && offset < totalSamples) {
                    val toRead = minOf(readChunk.size, totalSamples - offset)
                    val n = rec.read(readChunk, 0, toRead)
                    if (n <= 0) {
                        if (n < 0) break
                        continue
                    }
                    for (i in 0 until n) {
                        val scaled = (readChunk[i] * gainMultiplier).roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        recorded[offset + i] = scaled.toShort()
                    }
                    offset += n
                    val p = (offset.toFloat() / totalSamples.toFloat()) * 0.5f
                    mainHandler.post {
                        if (voiceCheckPhase == "recording") voiceCheckProgress = p
                    }
                }
                try {
                    rec.stop()
                } catch (_: Throwable) {
                }
                try {
                    rec.release()
                } catch (_: Throwable) {
                }
                recorder = null

                if (!isActive || offset <= 0) {
                    mainHandler.post {
                        voiceCheckPhase = "idle"
                        voiceCheckProgress = 0f
                        voiceCheckMessage = ""
                    }
                    return@launch
                }

                mainHandler.post {
                    voiceCheckPhase = "playing"
                    voiceCheckProgress = 0.5f
                    voiceCheckMessage = "Playing back your mic (${micGainPercent}% gain)…"
                }

                val outMinBuf = AudioTrack.getMinBufferSize(
                    chosenRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(2048)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(chosenRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(outMinBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                player = track
                track.play()

                var written = 0
                val chunk = 1024
                while (isActive && written < offset) {
                    val count = minOf(chunk, offset - written)
                    val w = track.write(recorded, written, count)
                    if (w <= 0) break
                    written += w
                    val p = 0.5f + (written.toFloat() / offset.toFloat()) * 0.5f
                    mainHandler.post {
                        if (voiceCheckPhase == "playing") voiceCheckProgress = p
                    }
                }
                delay(180L)
                mainHandler.post {
                    voiceCheckPhase = "done"
                    voiceCheckProgress = 0f
                    voiceCheckMessage = "Test complete · Tap Test 3s to check again"
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Voice check failed", t)
                mainHandler.post {
                    voiceCheckPhase = "blocked"
                    voiceCheckProgress = 0f
                    voiceCheckMessage = "Mic test failed · Try again"
                }
            } finally {
                try {
                    recorder?.stop()
                } catch (_: Throwable) {
                }
                try {
                    recorder?.release()
                } catch (_: Throwable) {
                }
                try {
                    player?.stop()
                } catch (_: Throwable) {
                }
                try {
                    player?.release()
                } catch (_: Throwable) {
                }
                if (voiceCheckJob === this.coroutineContext[Job]) {
                    voiceCheckJob = null
                }
            }
        }
    }

    fun stopVoiceCheck() {
        val job = voiceCheckJob
        voiceCheckJob = null
        job?.cancel()
        if (voiceCheckPhase == "recording" || voiceCheckPhase == "playing") {
            voiceCheckPhase = "idle"
            voiceCheckProgress = 0f
            voiceCheckMessage = ""
        }
    }

    private fun applyAdaptiveQualityTier(tier: VoiceQualityTier) {
        voiceQualityTier = tier
        runOnAgoraThread { eng ->
            eng.setAudioProfile(tier.agoraProfile)
            Log.i(TAG, "Voice quality -> ${tier.label} (~${tier.approxKbps} kbps, mode=$voiceQualityMode)")
        }
        if (voiceStatus == VoiceStatus.CONNECTED && !pausedForExternalCall) {
            statusMessage = formatConnectedStatus()
        }
    }

    private fun formatConnectedStatus(): String {
        val friend = remoteVoiceName.ifBlank { "Friend" }
        return "Agora ${qualityController.currentTier.label} · $friend"
    }

    private fun startSystemCallbacks() {
        stopSystemCallbacks()
        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (!addedDevices.isNullOrEmpty()) scheduleAudioRoutingRefresh()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (!removedDevices.isNullOrEmpty()) scheduleAudioRoutingRefresh()
            }
        }
        try {
            audioManager.registerAudioDeviceCallback(devCb, mainHandler)
            audioDeviceCallback = devCb
        } catch (_: Throwable) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = AudioManager.OnModeChangedListener { mode ->
                mainHandler.post {
                    if (!voiceEnabled) return@post
                    // Only pause for active OS-level cellular calls (MODE_IN_CALL).
                    // Never pause for MODE_RINGTONE or other apps' MODE_IN_COMMUNICATION.
                    val externalCall = mode == AudioManager.MODE_IN_CALL
                    if (externalCall && !pausedForExternalCall) {
                        pausedForExternalCall = true
                        applyLocalMicState()
                        if (voiceStatus == VoiceStatus.CONNECTED) {
                            statusMessage = "Phone call · Mic paused"
                        }
                    } else if (!externalCall && pausedForExternalCall) {
                        pausedForExternalCall = false
                        applyLocalMicState()
                        applyRemoteVoiceGain()
                        if (voiceStatus == VoiceStatus.CONNECTED) {
                            statusMessage = formatConnectedStatus()
                        }
                    }
                }
            }
            try {
                audioManager.addOnModeChangedListener(appCtx.mainExecutor, modeListener)
                audioModeListener = modeListener
            } catch (_: Throwable) {
            }
        }
    }

    private fun stopSystemCallbacks() {
        audioDeviceDebounceJob?.cancel(); audioDeviceDebounceJob = null
        val devCb = audioDeviceCallback
        audioDeviceCallback = null
        if (devCb != null) {
            try {
                audioManager.unregisterAudioDeviceCallback(devCb)
            } catch (_: Throwable) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = audioModeListener
            audioModeListener = null
            if (modeListener != null) {
                try {
                    audioManager.removeOnModeChangedListener(modeListener)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun scheduleAudioRoutingRefresh() {
        audioDeviceDebounceJob?.cancel()
        audioDeviceDebounceJob = scope.launch {
            delay(250L)
            if (voiceEnabled && !pausedForExternalCall) {
                refreshAudioRouting()
            }
        }
    }

    private fun isExternalPhoneCallActive(): Boolean = try {
        audioManager.mode == AudioManager.MODE_IN_CALL
    } catch (_: Throwable) {
        false
    }

    private fun hasBluetoothAudioOutputDevice(): Boolean {
        val out = try {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } catch (_: Throwable) {
            emptyArray()
        }
        val connected = out.any { info ->
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        bluetoothHeadsetConnected = connected
        return connected
    }

    private fun hasWiredOrUsbAudioOutputDevice(): Boolean = try {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { info ->
            info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                info.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                info.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
    } catch (_: Throwable) {
        false
    }

    fun destroy() {
        stopVoiceCheck()
        remoteSpeechWatchdogJob?.cancel(); remoteSpeechWatchdogJob = null
        agoraPrefetchJob?.cancel(); agoraPrefetchJob = null
        if (voiceEnabled) {
            stopVoiceMode()
        } else {
            teardownAgoraEngineAsync()
            stopSystemCallbacks()
        }
        try {
            agoraLifecycleExecutor.shutdown()
        } catch (_: Throwable) {
        }
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
    }
}
