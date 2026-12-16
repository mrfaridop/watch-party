package com.watchparty.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

enum class VoiceStatus {
    OFF,
    WAITING_FRIEND,
    CONNECTING,
    CONNECTED,
    ERROR,
}

enum class MicCaptureProfile(val label: String) {
    MODERN_VOIP("VoIP Fast (Normal)"),
    COMPAT_MIC("Compat MIC (Normal)"),
    FALLBACK_VOICE_REC("Voice Rec (Normal)"),
    COMM_MODE("Bluetooth / Call"),
}

data class VoiceDiagnosticsSnapshot(
    val micProfileLabel: String = "",
    val micPermissionGranted: Boolean = false,
    val audioRecordRunning: Boolean = false,
    val localMicLevelPct: Int = 0,
    val localNonZeroFrames: Long = 0L,
    val localZeroFrames: Long = 0L,
    val outboundPacketsSent: Long = 0L,
    val outboundBytesSent: Long = 0L,
    val inboundPacketsReceived: Long = 0L,
    val inboundAudioLevelPct: Int = 0,
    val packetLossPct: Int = 0,
    val jitterMs: Int = 0,
    val activeBitrateKbps: Int = 40,
    val audioRedActive: Boolean = false,
    val iceState: String = "NONE",
    val iceRoute: String = "—",
    val pingMs: Int? = null,
    val audioModeLabel: String = "NORMAL",
    val systemMicMuted: Boolean = false,
    val trackEnabled: Boolean = false,
    val micSilencedBySystem: Boolean = false,
    val activeRecCount: Int = 0,
    val micInputDevice: String = "—",
    val lastError: String = "None",
    val deviceSummary: String = "${Build.MANUFACTURER} ${Build.MODEL} · API ${Build.VERSION.SDK_INT}",
) {
    fun toCopyableText(): String {
        val pingPart = pingMs?.let { "${it}ms" } ?: "—"
        val redPart = if (audioRedActive) "RED+FEC" else "FEC"
        return buildString {
            appendLine("Watch Party Voice Diagnostics")
            appendLine("Device: $deviceSummary")
            appendLine("Mic Mode: $micProfileLabel | AudioMode: $audioModeLabel")
            appendLine("Mic Perm: ${if (micPermissionGranted) "OK" else "DENIED"} | Track: ${if (trackEnabled) "ON" else "OFF"} | SysMute: ${if (systemMicMuted) "YES" else "No"}")
            appendLine("Mic Silenced: ${if (micSilencedBySystem) "YES (Another app/call!)" else "No"} | ActiveRecs: $activeRecCount | Input: $micInputDevice")
            appendLine("AudioRecord: ${if (audioRecordRunning) "RUNNING" else "STOPPED"} | Local Mic: ${localMicLevelPct}% (ok=$localNonZeroFrames, zero=$localZeroFrames)")
            appendLine("RTP Sent: $outboundPacketsSent pkts (${outboundBytesSent / 1024} KB) | Recv: $inboundPacketsReceived pkts (lvl=${inboundAudioLevelPct}%)")
            appendLine("Voice Codec: Opus ${activeBitrateKbps} kbps ($redPart) | Loss: ${packetLossPct}% | Jitter: ${jitterMs}ms")
            appendLine("ICE: $iceState | Route: $iceRoute | Ping: $pingPart")
            append("Last Error: $lastError")
        }
    }
}

/**
 * Full-duplex WebRTC P2P voice chat manager with software Acoustic Echo Cancellation (AEC3),
 * Noise Suppression (NS), Hi-Fi MODE_NORMAL/USAGE_MEDIA audio mixing (keeps music stereo),
 * glare-free deterministic offer/answer negotiation + answerer fallback watchdog over Firestore,
 * and STUN + TURN relay fallback for carrier 5G CGNAT networks.
 */
class VoiceCallManager(
    context: Context,
    private val myClientId: String,
    private val roomCode: String = "",
    private val onSendVoiceActive: (active: Boolean, force: Boolean) -> Unit,
    private val onSendSignal: (
        targetClientId: String,
        sessionId: String,
        type: String,
        sdp: String,
        candidates: List<String>,
    ) -> Unit,
    private val onClearSignals: () -> Unit,
    private val onVoiceCallModeChanged: (Boolean) -> Unit,
    private val onMusicDuckChanged: (Float) -> Unit = {},
) {
    companion object {
        private const val TAG = "WatchPartyVoice"

        @Volatile
        private var webrtcInitialized = false

        private fun ensureWebRtcInit(appContext: Context) {
            if (webrtcInitialized) return
            synchronized(this) {
                if (webrtcInitialized) return
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
                webrtcInitialized = true
            }
        }
    }

    private val appCtx = context.applicationContext
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager =
        appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val webrtcDisposeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "wp-webrtc-dispose").apply { isDaemon = true }
    }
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
    var voiceBoostEnabled by mutableStateOf(true)
        private set
    var voiceGain by mutableStateOf(AppSettingsStore.getVoiceGain(appCtx))
        private set
    var autoDuckEnabled by mutableStateOf(AppSettingsStore.getAutoDuckEnabled(appCtx))
        private set
    var agoraVoiceEnabled by mutableStateOf(AppSettingsStore.getAgoraVoiceEnabled(appCtx))
        private set
    var activeVoiceEngineLabel by mutableStateOf("WebRTC")
        private set
    var bluetoothMicEnabled by mutableStateOf(true)
        private set
    var bluetoothHeadsetConnected by mutableStateOf(false)
        private set
    var remoteSpeaking by mutableStateOf(false)
        private set
    var remoteAudioLevel by mutableStateOf(0f)
        private set
    var voicePingMs by mutableStateOf<Int?>(null)
        private set
    var pausedForExternalCall by mutableStateOf(false)
        private set
    var diagnostics by mutableStateOf(VoiceDiagnosticsSnapshot())
        private set

    @Volatile
    private var agoraEngine: RtcEngine? = null
    @Volatile
    private var agoraActive: Boolean = false
    @Volatile
    private var agoraConnecting: Boolean = false
    private var agoraTokenJob: Job? = null
    private var remoteAgoraUid: Int = 0
    private var agoraEdgeLabel: String = ""
    private val agoraLocalUid: Int = AgoraTokenProvider.deterministicUidFor(myClientId)
    private var agoraGeneration: Long = 0L

    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var peerConnection: PeerConnection? = null

    private var latestPeers: List<Peer> = emptyList()
    private var activeTargetClientId: String = ""
    private var activeSessionId: String = ""
    private var hasRemoteDescription = false
    private var localSdpSent = false
    private var iceReconnectJob: Job? = null
    private var iceCheckingTimeoutJob: Job? = null
    private var iceFlushJob: Job? = null
    private var offerTimeoutJob: Job? = null
    private var answererWatchdogJob: Job? = null
    private var voiceLevelMonitorJob: Job? = null
    private var turnPrepJob: Job? = null
    private var networkSwitchReconnectJob: Job? = null
    private var audioDeviceDebounceJob: Job? = null
    private var lastRemoteSpeechAtMs: Long = 0L
    private var lastPingUiUpdateMs: Long = 0L
    private var offerRetryCount = 0
    private var iceReconnectCount = 0

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastActiveNetworkHandle: Long = -1L
    private var networkWasLost = false
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var audioModeListener: AudioManager.OnModeChangedListener? = null
    private var btScoReceiver: BroadcastReceiver? = null
    private var btScoStarted: Boolean = false
    private var btScoRetryCount: Int = 0
    private var commModeScoRebindAttempted: Boolean = false
    private var manualCommModeOverride: Boolean = false

    private var lastSignalPeerId: String = ""
    private var lastSignalAtElapsedMs: Long = 0L
    private val confirmedRemoteVoicePeers = HashSet<String>()

    private val outgoingIceBuffer = ArrayList<String>()
    private val pendingRemoteIce = HashMap<String, MutableList<IceCandidate>>()
    private val bufferedPreEnableSignals = ArrayList<Pair<Long, VoiceSignal>>()

    private var activeMicProfile: MicCaptureProfile = initialMicCaptureProfile()
    @Volatile
    private var micCaptureStartedAtMs: Long = 0L
    @Volatile
    private var micNonZeroSampleSeen: Boolean = false
    @Volatile
    private var audioRecordRunningFlag: Boolean = false
    @Volatile
    private var latestLocalMicPeakPct: Int = 0
    @Volatile
    private var localNonZeroFrameCount: Long = 0L
    @Volatile
    private var localZeroFrameCount: Long = 0L
    @Volatile
    private var lastDiagnosticError: String = "None"
    private var lastOutboundPacketsSent: Long = 0L
    private var lastOutboundBytesSent: Long = 0L
    private var lastInboundPacketsReceived: Long = 0L
    private var lastInboundLevelPct: Int = 0
    private var lastIceRouteLabel: String = "—"
    private var lastPacketLossPct: Int = 0
    private var lastJitterMs: Int = 0
    private var prevInboundPktsForLoss: Long = 0L
    private var prevInboundLostForLoss: Long = 0L
    private var currentTargetBitrateBps: Int = 40_000
    private var cleanBitrateStreak: Int = 0
    private var lastBitrateAdaptMs: Long = 0L
    private var audioRedNegotiated: Boolean = false
    private var localAudioSender: RtpSender? = null
    private var micFallbackJob: Job? = null
    private var micProfileFallbackInProgress: Boolean = false

    private fun baseNonBtCaptureProfile(): MicCaptureProfile {
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        val hardware = Build.HARDWARE.orEmpty().lowercase()
        val isLegacyMtkOrTranssion = manufacturer.contains("tecno") ||
            manufacturer.contains("infinix") ||
            manufacturer.contains("itel") ||
            manufacturer.contains("transsion") ||
            brand.contains("tecno") ||
            brand.contains("infinix") ||
            brand.contains("itel") ||
            hardware.startsWith("mt")
        // Android 8-10 (API 26-29) and older MediaTek/Transsion HALs frequently silence or reject
        // VOICE_COMMUNICATION + hardware AEC/NS + low-latency AudioRecord while in MODE_NORMAL.
        // Using AudioSource.MIC with WebRTC's built-in software AEC3/NS works reliably like Snapchat.
        return if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q ||
            (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R && isLegacyMtkOrTranssion)
        ) {
            MicCaptureProfile.COMPAT_MIC
        } else {
            MicCaptureProfile.MODERN_VOIP
        }
    }

    private fun initialMicCaptureProfile(): MicCaptureProfile {
        val btReady = hasBluetoothMicCapableHeadset()
        return if (AppSettingsStore.getBluetoothMicEnabled(appCtx) && btReady) {
            MicCaptureProfile.COMM_MODE
        } else {
            baseNonBtCaptureProfile()
        }
    }

    init {
        AppSettingsStore.init(appCtx)
        hasBluetoothMicCapableHeadset()
        scope.launch {
            AppSettingsStore.voiceGainFlow.collect { gain ->
                if (kotlin.math.abs(voiceGain - gain) > 0.01f) {
                    voiceGain = gain
                    applyRemoteVoiceGain()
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
            AppSettingsStore.agoraVoiceEnabledFlow.collect { enabled ->
                if (agoraVoiceEnabled != enabled) {
                    agoraVoiceEnabled = enabled
                }
            }
        }
    }

    fun setAgoraVoicePreference(enabled: Boolean) {
        if (agoraVoiceEnabled == enabled) return
        agoraVoiceEnabled = enabled
        AppSettingsStore.setAgoraVoiceEnabled(appCtx, enabled)
        if (voiceEnabled) {
            stopVoiceMode()
            startVoiceMode()
        }
    }

    fun refreshAudioRouting() {
        val btHeadset = hasBluetoothMicCapableHeadset()
        if (!voiceEnabled) {
            if (!manualCommModeOverride) {
                activeMicProfile = if (bluetoothMicEnabled && btHeadset) {
                    MicCaptureProfile.COMM_MODE
                } else {
                    baseNonBtCaptureProfile()
                }
            }
            refreshDiagnosticsSnapshot()
            return
        }
        if (agoraActive || agoraConnecting) {
            val useSpeaker = !hasBluetoothAudioOutputDevice() && !hasWiredOrUsbAudioOutputDevice()
            try {
                agoraEngine?.setEnableSpeakerphone(useSpeaker)
            } catch (_: Throwable) {
            }
            applyRemoteVoiceGain()
            updateMusicDuckState()
            refreshDiagnosticsSnapshot()
            return
        }
        if (bluetoothMicEnabled && btHeadset && activeMicProfile != MicCaptureProfile.COMM_MODE) {
            manualCommModeOverride = false
            switchToMicCaptureProfile(MicCaptureProfile.COMM_MODE, reason = "bt_auto_connected")
            return
        }
        if (!btHeadset && activeMicProfile == MicCaptureProfile.COMM_MODE && !manualCommModeOverride) {
            switchToMicCaptureProfile(baseNonBtCaptureProfile(), reason = "bt_auto_disconnected")
            return
        }
        configureAudioForVoiceCall(true)
        applyRemoteVoiceGain()
        updateMusicDuckState()
    }

    fun setVoiceCallEnabled(enabled: Boolean) {
        if (voiceEnabled == enabled) return
        if (enabled) {
            startVoiceMode()
        } else {
            stopVoiceMode()
        }
    }

    fun toggleMute(): Boolean {
        if (!voiceEnabled) return false
        selfMuted = !selfMuted
        val micActive = !selfMuted && !pausedForExternalCall
        try {
            if (agoraActive || agoraConnecting) {
                agoraEngine?.muteLocalAudioStream(!micActive)
            } else {
                localAudioTrack?.setEnabled(micActive)
                audioDeviceModule?.setMicrophoneMute(!micActive)
            }
        } catch (_: Throwable) {
        }
        refreshDiagnosticsSnapshot()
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
        manualCommModeOverride = false
        AppSettingsStore.setBluetoothMicEnabled(appCtx, enabled)
        val btHeadset = hasBluetoothMicCapableHeadset()
        if (!voiceEnabled) {
            activeMicProfile = if (enabled && btHeadset) MicCaptureProfile.COMM_MODE else baseNonBtCaptureProfile()
            refreshDiagnosticsSnapshot()
            return
        }
        if (enabled && btHeadset) {
            if (activeMicProfile != MicCaptureProfile.COMM_MODE) {
                switchToMicCaptureProfile(MicCaptureProfile.COMM_MODE, reason = "bt_mic_on")
            } else {
                configureAudioForVoiceCall(true)
            }
        } else if (activeMicProfile == MicCaptureProfile.COMM_MODE) {
            switchToMicCaptureProfile(
                baseNonBtCaptureProfile(),
                reason = if (enabled) "bt_mic_no_headset" else "bt_mic_off",
            )
        }
    }

    private fun desiredRemoteVoiceVolume(): Double {
        // Keep gain in a clean, distortion-free telephony range (avoiding 5x-7x PCM clipping).
        // COMM_MODE already runs through Android's VOICE_COMMUNICATION loudness pipeline;
        // MODE_NORMAL mixes over stereo media so it needs slightly higher headroom.
        val base = when {
            activeMicProfile == MicCaptureProfile.COMM_MODE -> if (voiceBoostEnabled) 1.35 else 1.0
            voiceBoostEnabled -> 1.75
            else -> 1.25
        }
        val maxCap = if (activeMicProfile == MicCaptureProfile.COMM_MODE) 2.6 else 3.2
        return (base * voiceGain.toDouble()).coerceIn(0.3, maxCap)
    }

    private fun desiredAgoraPlaybackVolume(): Int {
        // Agora adjustPlaybackSignalVolume accepts 0..400 (100 = original gain).
        // Map voiceGain (0.2..2.0) cleanly without clipping, with gentle boost option.
        val boost = if (voiceBoostEnabled) 1.18f else 1.0f
        return (voiceGain * 110f * boost).toInt().coerceIn(20, 260)
    }

    private fun applyRemoteVoiceGain() {
        try {
            if (agoraActive || agoraConnecting) {
                agoraEngine?.adjustPlaybackSignalVolume(desiredAgoraPlaybackVolume())
            } else {
                remoteAudioTrack?.setEnabled(true)
                remoteAudioTrack?.setVolume(desiredRemoteVoiceVolume())
            }
        } catch (_: Throwable) {
        }
    }

    private fun updateMusicDuckState() {
        val factor = when {
            !voiceEnabled || voiceStatus != VoiceStatus.CONNECTED -> 1.0f
            !autoDuckEnabled -> 1.0f
            remoteSpeaking && voiceBoostEnabled -> 0.32f
            remoteSpeaking -> 0.48f
            voiceBoostEnabled -> 0.78f
            else -> 0.88f
        }
        onMusicDuckChanged(factor)
    }

    private fun formatConnectedStatus(): String {
        val friend = remoteVoiceName.ifBlank { "Friend" }
        return if (agoraActive) "Agora HD · $friend" else "Voice · $friend"
    }

    private fun readAudioModeLabel(): String = try {
        when (audioManager.mode) {
            AudioManager.MODE_NORMAL -> "NORMAL"
            AudioManager.MODE_IN_COMMUNICATION -> "IN_COMM"
            AudioManager.MODE_IN_CALL -> "IN_CALL"
            AudioManager.MODE_RINGTONE -> "RINGTONE"
            else -> "MODE_${audioManager.mode}"
        }
    } catch (_: Throwable) {
        "UNKNOWN"
    }

    private data class RecordingHealthInfo(
        val silencedBySystem: Boolean,
        val activeCount: Int,
        val inputDeviceLabel: String,
    )

    private fun currentAudioSourceInt(): Int = when (activeMicProfile) {
        MicCaptureProfile.MODERN_VOIP,
        MicCaptureProfile.COMM_MODE -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
        MicCaptureProfile.COMPAT_MIC -> MediaRecorder.AudioSource.MIC
        MicCaptureProfile.FALLBACK_VOICE_REC -> MediaRecorder.AudioSource.VOICE_RECOGNITION
    }

    private fun readRecordingHealthInfo(): RecordingHealthInfo {
        return try {
            val list = audioManager.activeRecordingConfigurations
            if (list.isEmpty()) {
                return RecordingHealthInfo(false, 0, "—")
            }
            val expectedSource = currentAudioSourceInt()
            val ownCfg = list.firstOrNull { it.clientAudioSource == expectedSource }
                ?: list.firstOrNull()
            val dev = ownCfg?.audioDevice
            val devLabel = when (dev?.type) {
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Builtin Mic"
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Mic"
                AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Headset"
                else -> dev?.productName?.toString()?.take(20)?.takeIf { it.isNotBlank() } ?: "Mic (${dev?.type ?: "?"})"
            }
            val silenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ownCfg?.isClientSilenced == true
            } else {
                false
            }
            RecordingHealthInfo(
                silencedBySystem = silenced,
                activeCount = list.size,
                inputDeviceLabel = devLabel,
            )
        } catch (_: Throwable) {
            RecordingHealthInfo(false, 0, "—")
        }
    }

    fun refreshDiagnosticsSnapshot() {
        hasBluetoothMicCapableHeadset()
        val permGranted = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val sysMuted = try {
            audioManager.isMicrophoneMute
        } catch (_: Throwable) {
            false
        }
        val isAgora = agoraActive || agoraConnecting
        val trackOn = try {
            if (isAgora) {
                voiceEnabled && !selfMuted && !pausedForExternalCall
            } else {
                localAudioTrack?.enabled() == true
            }
        } catch (_: Throwable) {
            false
        }
        val iceStr = try {
            if (isAgora) {
                when {
                    agoraActive && remoteAgoraUid != 0 -> "AGORA_CONNECTED"
                    agoraActive -> "AGORA_WAITING"
                    else -> "AGORA_CONNECTING"
                }
            } else {
                peerConnection?.iceConnectionState()?.name ?: if (voiceEnabled) "IDLE" else "OFF"
            }
        } catch (_: Throwable) {
            "NONE"
        }
        val recHealth = readRecordingHealthInfo()
        val effectiveRoute = if (isAgora) {
            if (agoraEdgeLabel.isNotBlank()) "Agora SD-RTN ($agoraEdgeLabel)" else "Agora SD-RTN (APAC)"
        } else {
            lastIceRouteLabel
        }
        diagnostics = VoiceDiagnosticsSnapshot(
            micProfileLabel = if (isAgora) "Agora HD · Game Streaming" else activeMicProfile.label,
            micPermissionGranted = permGranted,
            audioRecordRunning = if (isAgora) trackOn else audioRecordRunningFlag,
            localMicLevelPct = if ((if (isAgora) trackOn else audioRecordRunningFlag) && !recHealth.silencedBySystem) latestLocalMicPeakPct else 0,
            localNonZeroFrames = localNonZeroFrameCount,
            localZeroFrames = localZeroFrameCount,
            outboundPacketsSent = lastOutboundPacketsSent,
            outboundBytesSent = lastOutboundBytesSent,
            inboundPacketsReceived = lastInboundPacketsReceived,
            inboundAudioLevelPct = lastInboundLevelPct,
            packetLossPct = lastPacketLossPct,
            jitterMs = lastJitterMs,
            activeBitrateKbps = (currentTargetBitrateBps / 1000).coerceIn(16, 64),
            audioRedActive = if (isAgora) true else audioRedNegotiated,
            iceState = iceStr,
            iceRoute = effectiveRoute,
            pingMs = voicePingMs,
            audioModeLabel = readAudioModeLabel(),
            systemMicMuted = sysMuted,
            trackEnabled = trackOn,
            micSilencedBySystem = recHealth.silencedBySystem,
            activeRecCount = recHealth.activeCount,
            micInputDevice = recHealth.inputDeviceLabel,
            lastError = lastDiagnosticError,
        )
    }

    fun cycleMicCaptureProfile() {
        val next = when (activeMicProfile) {
            MicCaptureProfile.COMPAT_MIC -> MicCaptureProfile.FALLBACK_VOICE_REC
            MicCaptureProfile.FALLBACK_VOICE_REC -> MicCaptureProfile.COMM_MODE
            MicCaptureProfile.COMM_MODE -> MicCaptureProfile.MODERN_VOIP
            MicCaptureProfile.MODERN_VOIP -> MicCaptureProfile.COMPAT_MIC
        }
        manualCommModeOverride = next == MicCaptureProfile.COMM_MODE
        if (!voiceEnabled) {
            activeMicProfile = next
            refreshDiagnosticsSnapshot()
            return
        }
        switchToMicCaptureProfile(next, reason = "manual_switch")
    }

    private fun startVoiceLevelMonitor(pc: PeerConnection, sessionId: String) {
        voiceLevelMonitorJob?.cancel()
        lastRemoteSpeechAtMs = 0L
        lastPingUiUpdateMs = 0L
        lastOutboundPacketsSent = 0L
        lastOutboundBytesSent = 0L
        lastInboundPacketsReceived = 0L
        lastInboundLevelPct = 0
        lastIceRouteLabel = "—"
        lastPacketLossPct = 0
        lastJitterMs = 0
        prevInboundPktsForLoss = 0L
        prevInboundLostForLoss = 0L
        currentTargetBitrateBps = 40_000
        cleanBitrateStreak = 0
        lastBitrateAdaptMs = 0L
        remoteSpeaking = false
        remoteAudioLevel = 0f
        voicePingMs = null
        updateMusicDuckState()
        voiceLevelMonitorJob = scope.launch {
            while (voiceEnabled && activeSessionId == sessionId && peerConnection === pc) {
                try {
                    pc.getStats { report ->
                        var peakLevel = 0.0
                        var measuredRttMs: Int? = null
                        var rttFromNominated = false
                        var outPackets = 0L
                        var outBytes = 0L
                        var inPackets = 0L
                        var inPacketsLost = 0L
                        var inJitterSec = 0.0
                        var remoteLossFraction: Double? = null
                        var redDetected = false
                        var selectedLocalCandId: String? = null
                        var selectedRemoteCandId: String? = null
                        var selectedPairNominated = false
                        for (stat in report.statsMap.values) {
                            val t = stat.type
                            if (t == "inbound-rtp" || t == "track" || t == "media-source") {
                                val kind = (stat.members["kind"] ?: stat.members["mediaType"])?.toString()
                                val isRemote = t == "inbound-rtp" ||
                                    (t == "track" && stat.members["remoteSource"] == true)
                                if (isRemote && (kind == null || kind == "audio")) {
                                    val lvl = (stat.members["audioLevel"] as? Number)?.toDouble() ?: 0.0
                                    if (lvl > peakLevel) peakLevel = lvl
                                }
                                if (t == "inbound-rtp" && (kind == null || kind == "audio")) {
                                    val pkts = (stat.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                                    if (pkts > inPackets) inPackets = pkts
                                    val lost = (stat.members["packetsLost"] as? Number)?.toLong() ?: 0L
                                    if (lost > inPacketsLost) inPacketsLost = lost
                                    val jit = (stat.members["jitter"] as? Number)?.toDouble() ?: 0.0
                                    if (jit > inJitterSec) inJitterSec = jit
                                }
                            } else if (t == "remote-inbound-rtp") {
                                val kind = (stat.members["kind"] ?: stat.members["mediaType"])?.toString()
                                if (kind == null || kind == "audio") {
                                    val fl = (stat.members["fractionLost"] as? Number)?.toDouble()
                                    if (fl != null && fl in 0.0..1.0) {
                                        remoteLossFraction = fl
                                    }
                                    val rttSec = (stat.members["roundTripTime"] as? Number)?.toDouble()
                                    if (measuredRttMs == null && rttSec != null && rttSec > 0.0 && rttSec < 5.0) {
                                        measuredRttMs = (rttSec * 1000.0).toInt().coerceIn(1, 2000)
                                    }
                                }
                            } else if (t == "codec") {
                                val mime = stat.members["mimeType"]?.toString()?.lowercase().orEmpty()
                                if (mime == "audio/red") {
                                    redDetected = true
                                }
                            } else if (t == "outbound-rtp") {
                                val kind = (stat.members["kind"] ?: stat.members["mediaType"])?.toString()
                                if (kind == null || kind == "audio") {
                                    val pkts = (stat.members["packetsSent"] as? Number)?.toLong() ?: 0L
                                    val bytes = (stat.members["bytesSent"] as? Number)?.toLong() ?: 0L
                                    if (pkts > outPackets) outPackets = pkts
                                    if (bytes > outBytes) outBytes = bytes
                                }
                            } else if (t == "candidate-pair") {
                                val state = stat.members["state"]?.toString()
                                val nominated = stat.members["nominated"] == true
                                val writable = stat.members["writable"] == true
                                if (state == "succeeded" && (nominated || writable)) {
                                    val rttSec = (stat.members["currentRoundTripTime"] as? Number)?.toDouble()
                                    if (rttSec != null && rttSec > 0.0 && rttSec < 5.0) {
                                        val ms = (rttSec * 1000.0).toInt().coerceIn(1, 2000)
                                        if (measuredRttMs == null || (nominated && !rttFromNominated)) {
                                            measuredRttMs = ms
                                            rttFromNominated = nominated
                                        }
                                    }
                                    if (selectedLocalCandId == null || (nominated && !selectedPairNominated)) {
                                        selectedLocalCandId = stat.members["localCandidateId"]?.toString()
                                        selectedRemoteCandId = stat.members["remoteCandidateId"]?.toString()
                                        selectedPairNominated = nominated
                                    }
                                }
                            }
                        }
                        val localType = selectedLocalCandId?.let { report.statsMap[it]?.members?.get("candidateType")?.toString() }
                        val remoteType = selectedRemoteCandId?.let { report.statsMap[it]?.members?.get("candidateType")?.toString() }
                        val routeLabel = when {
                            localType == "relay" || remoteType == "relay" -> "TURN Relay"
                            localType == "host" && remoteType == "host" -> "Direct LAN"
                            localType != null || remoteType != null -> "Direct P2P (${localType ?: "?"}/${remoteType ?: "?"})"
                            else -> "—"
                        }
                        val measuredJitterMs = (inJitterSec * 1000.0).toInt().coerceIn(0, 999)
                        mainHandler.post {
                            if (!voiceEnabled || activeSessionId != sessionId || peerConnection !== pc) return@post
                            lastOutboundPacketsSent = outPackets
                            lastOutboundBytesSent = outBytes
                            lastInboundPacketsReceived = inPackets
                            lastIceRouteLabel = routeLabel
                            lastJitterMs = measuredJitterMs
                            if (redDetected) audioRedNegotiated = true
                            val normalized = (peakLevel * 5.0).toFloat().coerceIn(0f, 1f)
                            lastInboundLevelPct = (normalized * 100f).toInt().coerceIn(0, 100)
                            if (kotlin.math.abs(remoteAudioLevel - normalized) >= 0.04f ||
                                (normalized == 0f && remoteAudioLevel != 0f)
                            ) {
                                remoteAudioLevel = normalized
                            }
                            val now = SystemClock.elapsedRealtime()
                            if (measuredRttMs != null &&
                                (voicePingMs == null || (now - lastPingUiUpdateMs) >= 1_200L)
                            ) {
                                voicePingMs = measuredRttMs
                                lastPingUiUpdateMs = now
                                if (voiceStatus == VoiceStatus.CONNECTED && !pausedForExternalCall) {
                                    statusMessage = formatConnectedStatus()
                                }
                            }
                            // Adaptive Opus bitrate controller (WhatsApp/Telegram-style weak-network scaling):
                            // Every ~1.8s, evaluate rolling downlink + uplink packet loss, jitter, and RTT.
                            if ((now - lastBitrateAdaptMs) >= 1_800L) {
                                lastBitrateAdaptMs = now
                                val deltaRecv = (inPackets - prevInboundPktsForLoss).coerceAtLeast(0L)
                                val deltaLost = (inPacketsLost - prevInboundLostForLoss).coerceAtLeast(0L)
                                prevInboundPktsForLoss = inPackets
                                prevInboundLostForLoss = inPacketsLost
                                val downLossPct = if (deltaRecv + deltaLost >= 10L) {
                                    ((deltaLost * 100L) / (deltaRecv + deltaLost)).toInt().coerceIn(0, 100)
                                } else {
                                    lastPacketLossPct
                                }
                                val upLossPct = remoteLossFraction?.let { (it * 100.0).toInt().coerceIn(0, 100) } ?: 0
                                val effectiveLossPct = maxOf(downLossPct, upLossPct)
                                lastPacketLossPct = effectiveLossPct
                                adaptVoiceBitrate(
                                    lossPct = effectiveLossPct,
                                    rttMs = measuredRttMs ?: voicePingMs ?: 60,
                                    jitterMs = measuredJitterMs,
                                )
                            }
                            if (peakLevel >= 0.012) {
                                lastRemoteSpeechAtMs = now
                                if (!remoteSpeaking) {
                                    remoteSpeaking = true
                                    updateMusicDuckState()
                                }
                            } else if (remoteSpeaking && (now - lastRemoteSpeechAtMs) >= 900L) {
                                remoteSpeaking = false
                                updateMusicDuckState()
                            }
                            refreshDiagnosticsSnapshot()
                            if (diagnostics.micSilencedBySystem && voiceStatus == VoiceStatus.CONNECTED) {
                                statusMessage = "Microphone is in use by another app"
                            }
                            // Self-healing dead-mic watchdog: if AudioRecord is running unmuted for 6s
                            // with >=250 all-zero frames (and NOT silenced by an external VoIP app),
                            // switch to a safer mic capture profile automatically.
                            val captureStart = micCaptureStartedAtMs
                            if (!selfMuted &&
                                !pausedForExternalCall &&
                                !micProfileFallbackInProgress &&
                                !diagnostics.micSilencedBySystem &&
                                captureStart > 0L &&
                                !micNonZeroSampleSeen &&
                                localZeroFrameCount >= 250L &&
                                (now - captureStart) >= 6_000L
                            ) {
                                triggerMicProfileFallback("silent_pcm")
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                delay(350L)
            }
        }
    }

    private fun adaptVoiceBitrate(lossPct: Int, rttMs: Int, jitterMs: Int) {
        val targetBps = when {
            lossPct >= 6 || rttMs >= 320 || jitterMs >= 60 -> {
                cleanBitrateStreak = 0
                20_000
            }
            lossPct >= 2 || rttMs >= 200 || jitterMs >= 35 -> {
                cleanBitrateStreak = 0
                28_000
            }
            lossPct == 0 && rttMs < 170 && jitterMs < 25 -> {
                cleanBitrateStreak++
                if (cleanBitrateStreak >= 3) {
                    cleanBitrateStreak = 0
                    when {
                        currentTargetBitrateBps < 28_000 -> 28_000
                        currentTargetBitrateBps < 40_000 -> 40_000
                        else -> 40_000
                    }
                } else {
                    currentTargetBitrateBps
                }
            }
            else -> currentTargetBitrateBps
        }
        if (targetBps != currentTargetBitrateBps) {
            currentTargetBitrateBps = targetBps
            applyAudioSenderBitrate(targetBps)
        }
    }

    private fun applyAudioSenderBitrate(maxBitrateBps: Int) {
        val sender = localAudioSender ?: return
        try {
            val params = sender.parameters ?: return
            val encodings = params.encodings ?: return
            if (encodings.isNotEmpty()) {
                for (enc in encodings) {
                    enc.maxBitrateBps = maxBitrateBps
                }
                sender.parameters = params
            }
        } catch (_: Throwable) {
        }
    }

    private fun tuneOpusSdp(rawSdp: String): String {
        val opusPayload = Regex("a=rtpmap:(\\d+) opus/48000", RegexOption.IGNORE_CASE)
            .find(rawSdp)?.groupValues?.getOrNull(1) ?: return rawSdp
        // Speech-optimized 48 kHz mono VBR Opus (40 kbps + in-band FEC, 20ms framing):
        // VoLTE/WhatsApp-grade clarity with low uplink packet loss on Indian 4G/5G.
        val desiredParams =
            "maxaveragebitrate=40000;stereo=0;sprop-stereo=0;cbr=0;usedtx=0;useinbandfec=1;maxplaybackrate=48000;sprop-maxcapturerate=48000;minptime=10;ptime=20;maxptime=40"
        var sdp = rawSdp
            .replace(Regex("a=(?:max)?ptime:\\d+\\r?\\n", RegexOption.IGNORE_CASE), "")

        // RFC 2198 Audio RED prioritization (native in WebRTC M150):
        // Prefer red/48000 wrapping Opus ahead of bare Opus so burst packet loss on 4G/5G
        // recovers cleanly without robotic voice glitches.
        val redPayload = Regex("a=rtpmap:(\\d+) red/48000", RegexOption.IGNORE_CASE)
            .find(sdp)?.groupValues?.getOrNull(1)
        val hasOpusRedFmtp = redPayload != null &&
            Regex("a=fmtp:$redPayload\\s+$opusPayload/$opusPayload", RegexOption.IGNORE_CASE).containsMatchIn(sdp)
        audioRedNegotiated = hasOpusRedFmtp
        if (redPayload != null && hasOpusRedFmtp) {
            val mAudioRegex = Regex("^(m=audio \\d+ [A-Z/]+ )(.+)$", RegexOption.MULTILINE)
            val match = mAudioRegex.find(sdp)
            if (match != null) {
                val prefix = match.groupValues[1]
                val payloads = match.groupValues[2].trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                if (redPayload in payloads && opusPayload in payloads) {
                    val reordered = buildList {
                        add(redPayload)
                        add(opusPayload)
                        payloads.forEach { if (it != redPayload && it != opusPayload) add(it) }
                    }
                    sdp = sdp.replaceRange(match.range, prefix + reordered.joinToString(" "))
                }
            }
        }

        val fmtpMatch = Regex("a=fmtp:$opusPayload ([^\\r\\n]+)").find(sdp)
        return if (fmtpMatch != null) {
            val existing = fmtpMatch.groupValues[1].trim().trimEnd(';')
            val filtered = existing.split(';')
                .map { it.trim() }
                .filter {
                    it.isNotBlank() &&
                        !it.startsWith("maxaveragebitrate=") &&
                        !it.startsWith("stereo=") &&
                        !it.startsWith("sprop-stereo=") &&
                        !it.startsWith("cbr=") &&
                        !it.startsWith("usedtx=") &&
                        !it.startsWith("useinbandfec=") &&
                        !it.startsWith("maxplaybackrate=") &&
                        !it.startsWith("sprop-maxcapturerate=") &&
                        !it.startsWith("ptime=") &&
                        !it.startsWith("minptime=") &&
                        !it.startsWith("maxptime=")
                }
                .joinToString(";")
            val fmtpLine = if (filtered.isNotBlank()) {
                "a=fmtp:$opusPayload $filtered;$desiredParams"
            } else {
                "a=fmtp:$opusPayload $desiredParams"
            }
            sdp.replaceRange(fmtpMatch.range, "$fmtpLine\r\na=ptime:20\r\na=maxptime:40")
        } else {
            val rtpmapMatch = Regex("a=rtpmap:$opusPayload opus/48000[^\\r\\n]*", RegexOption.IGNORE_CASE)
                .find(sdp) ?: return sdp
            sdp.replaceRange(
                rtpmapMatch.range,
                "${rtpmapMatch.value}\r\na=fmtp:$opusPayload $desiredParams\r\na=ptime:20\r\na=maxptime:40",
            )
        }
    }

    fun retryVoice() {
        if (voiceEnabled) {
            if (agoraActive || agoraConnecting || shouldAttemptAgora()) {
                AgoraTokenProvider.invalidateCache()
                stopVoiceMode()
                startVoiceMode()
                return
            }
            offerRetryCount = 0
            iceReconnectCount = 0
            if (voiceStatus == VoiceStatus.ERROR) {
                CloudflareTurnProvider.invalidateCache()
            }
            closePeerConnectionOnly()
            onSendVoiceActive(true, true)
            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
            val remoteOnVoice = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
            if (remoteOnVoice != null) {
                sendOfferTo(remoteOnVoice)
            } else {
                voiceStatus = VoiceStatus.WAITING_FRIEND
                statusMessage = if (remotePeer == null) {
                    "Mic on · Waiting for friend…"
                } else {
                    "Mic on · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}…"
                }
            }
        } else {
            startVoiceMode()
        }
    }

    fun clearError() {
        if (!voiceEnabled && voiceStatus == VoiceStatus.ERROR) {
            voiceStatus = VoiceStatus.OFF
            statusMessage = ""
        }
    }

    fun onPeersUpdated(peers: List<Peer>) {
        latestPeers = peers
        val remotePeer = peers.firstOrNull { it.id != myClientId }
        val remoteOnVoice = peers.firstOrNull { it.id != myClientId && it.voiceActive }
        val activeIds = peers.mapTo(HashSet(peers.size)) { it.id }
        confirmedRemoteVoicePeers.retainAll(activeIds)
        if (remoteOnVoice != null) {
            confirmedRemoteVoicePeers.add(remoteOnVoice.id)
        }

        remoteFriendWaiting = remoteOnVoice != null
        remoteVoiceName = (remoteOnVoice ?: remotePeer)?.name?.takeIf { it.isNotBlank() } ?: "Friend"

        if (!voiceEnabled) return

        // While Agora HD Voice is active or connecting, Agora SD-RTN manages peer join/leave directly.
        if (agoraActive || agoraConnecting) {
            if (agoraActive) {
                if (remoteAgoraUid != 0) {
                    voiceStatus = VoiceStatus.CONNECTED
                    statusMessage = if (pausedForExternalCall) {
                        "Phone call · Mic paused"
                    } else {
                        formatConnectedStatus()
                    }
                } else {
                    voiceStatus = VoiceStatus.WAITING_FRIEND
                    statusMessage = if (remotePeer == null) {
                        "Agora HD · Waiting for friend…"
                    } else {
                        "Agora HD · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}…"
                    }
                }
            }
            return
        }

        if (remoteOnVoice == null) {
            // Guard against signaling-vs-presence race: if we already have a live/recent call
            // with a peer still in the room whose `voiceActive` flag hasn't propagated yet, keep it alive.
            val targetStillInRoom = activeTargetClientId.isNotBlank() && activeTargetClientId in activeIds
            val recentSignal = activeTargetClientId == lastSignalPeerId &&
                (SystemClock.elapsedRealtime() - lastSignalAtElapsedMs) < 20_000L
            val keepInFlightCall = peerConnection != null &&
                targetStillInRoom &&
                activeTargetClientId !in confirmedRemoteVoicePeers &&
                (voiceStatus == VoiceStatus.CONNECTED || recentSignal)
            if (keepInFlightCall) {
                return
            }

            offerRetryCount = 0
            iceReconnectCount = 0
            if (peerConnection != null || answererWatchdogJob?.isActive == true || turnPrepJob?.isActive == true) {
                closePeerConnectionOnly()
            }
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = if (remotePeer == null) {
                "Mic on · Waiting for friend…"
            } else {
                "Mic on · Waiting for ${remoteVoiceName}…"
            }
            return
        }

        if (activeTargetClientId == remoteOnVoice.id &&
            (peerConnection != null || answererWatchdogJob?.isActive == true || turnPrepJob?.isActive == true)
        ) {
            return
        }

        if (activeTargetClientId != remoteOnVoice.id) {
            offerRetryCount = 0
            iceReconnectCount = 0
        }
        startNegotiationWith(remoteOnVoice)
    }

    fun onIncomingSignal(signal: VoiceSignal) {
        if (signal.senderClientId == myClientId || signal.targetClientId != myClientId) return
        if (!voiceEnabled) {
            val now = System.currentTimeMillis()
            bufferedPreEnableSignals.removeAll { now - it.first > 15_000L }
            if (bufferedPreEnableSignals.size >= 24) {
                bufferedPreEnableSignals.removeAt(0)
            }
            bufferedPreEnableSignals.add(now to signal)
            return
        }

        // Seamless backwards-compatibility: if we are waiting alone on Agora and a friend
        // on WebRTC (older app version or Agora disabled) sends a WebRTC offer, switch to WebRTC!
        if (agoraActive || agoraConnecting) {
            if (remoteAgoraUid == 0 && signal.type == "offer") {
                fallbackFromAgoraToWebRtc(
                    reason = "Friend on WebRTC",
                    replaySignal = signal,
                )
            }
            return
        }

        lastSignalPeerId = signal.senderClientId
        lastSignalAtElapsedMs = SystemClock.elapsedRealtime()

        val remote = latestPeers.firstOrNull { it.id == signal.senderClientId }
        if (remote != null) {
            remoteVoiceName = remote.name.takeIf { it.isNotBlank() } ?: "Friend"
        }

        when (signal.type) {
            "offer" -> handleOffer(signal)
            "answer" -> handleAnswer(signal)
            "ice_batch" -> handleRemoteIceBatch(signal)
        }
    }

    private fun shouldAttemptAgora(): Boolean {
        return agoraVoiceEnabled &&
            roomCode.isNotBlank() &&
            CloudflareTurnProvider.configuredEndpointUrl.isNotBlank()
    }

    private fun startVoiceMode() {
        commModeScoRebindAttempted = false
        manualCommModeOverride = false
        lastDiagnosticError = "None"
        if (shouldAttemptAgora()) {
            startAgoraPipeline()
            return
        }
        startWebRtcPipeline()
    }

    private fun startAgoraPipeline() {
        val gen = ++agoraGeneration
        agoraTokenJob?.cancel()
        agoraActive = false
        agoraConnecting = true
        remoteAgoraUid = 0
        agoraEdgeLabel = ""
        activeVoiceEngineLabel = "Agora HD"

        voiceEnabled = true
        selfMuted = false
        pausedForExternalCall = isExternalPhoneCallActive()
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting Agora HD…"

        startSystemCallbacks()
        VoiceForegroundService.start(appCtx)
        onVoiceCallModeChanged(true)
        onSendVoiceActive(true, true)
        CloudflareTurnProvider.prefetchAsync()

        agoraTokenJob = scope.launch {
            val bundle = AgoraTokenProvider.fetchToken(
                channel = roomCode,
                uid = agoraLocalUid,
            )
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (bundle == null) {
                Log.i(TAG, "Agora token unavailable (${AgoraTokenProvider.lastStatusLabel}); falling back to WebRTC")
                fallbackFromAgoraToWebRtc(reason = "Agora unavailable")
                return@launch
            }
            agoraEdgeLabel = bundle.edgeColo
            val joined = startAgoraEngineSuspend(bundle, gen)
            if (!voiceEnabled || gen != agoraGeneration) return@launch
            if (!joined) {
                fallbackFromAgoraToWebRtc(reason = "Agora init failed")
            }
        }
    }

    private suspend fun startAgoraEngineSuspend(
        bundle: AgoraTokenProvider.AgoraTokenBundle,
        gen: Long,
    ): Boolean = withContext(agoraDispatcher) {
        try {
            // Ensure any previous instance is cleanly torn down on this sequential thread first.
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
                        agoraConnecting = false
                        agoraActive = true
                        activeVoiceEngineLabel = "Agora HD"
                        if (remoteAgoraUid != 0) {
                            voiceStatus = VoiceStatus.CONNECTED
                            statusMessage = formatConnectedStatus()
                        } else {
                            voiceStatus = VoiceStatus.WAITING_FRIEND
                            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
                            statusMessage = if (remotePeer == null) {
                                "Agora HD · Waiting for friend…"
                            } else {
                                "Agora HD · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}…"
                            }
                        }
                        applyRemoteVoiceGain()
                        updateMusicDuckState()
                        refreshDiagnosticsSnapshot()
                    }
                }

                override fun onUserJoined(uid: Int, elapsed: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        remoteAgoraUid = uid
                        voiceStatus = VoiceStatus.CONNECTED
                        statusMessage = if (pausedForExternalCall) {
                            "Phone call · Mic paused"
                        } else {
                            formatConnectedStatus()
                        }
                        applyRemoteVoiceGain()
                        updateMusicDuckState()
                        refreshDiagnosticsSnapshot()
                    }
                }

                override fun onUserOffline(uid: Int, reason: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        if (remoteAgoraUid == uid) {
                            remoteAgoraUid = 0
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            voiceStatus = VoiceStatus.WAITING_FRIEND
                            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
                            statusMessage = if (remotePeer == null) {
                                "Agora HD · Waiting for friend…"
                            } else {
                                "Agora HD · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}…"
                            }
                            updateMusicDuckState()
                            refreshDiagnosticsSnapshot()
                        }
                    }
                }

                override fun onAudioVolumeIndication(
                    speakers: Array<out AudioVolumeInfo>?,
                    totalVolume: Int,
                ) {
                    if (speakers == null) return
                    var localVol = -1
                    var remoteVol = -1
                    for (s in speakers) {
                        if (s.uid == 0 || s.uid == agoraLocalUid) {
                            localVol = s.volume
                        } else {
                            if (s.volume > remoteVol) remoteVol = s.volume
                        }
                    }
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        if (localVol >= 0) {
                            val pct = ((localVol / 255f) * 100f).toInt().coerceIn(0, 100)
                            latestLocalMicPeakPct = pct
                            if (pct > 0) localNonZeroFrameCount++ else localZeroFrameCount++
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (remoteVol >= 0) {
                            val level = (remoteVol / 180f).coerceIn(0f, 1f)
                            remoteAudioLevel = level
                            lastInboundLevelPct = (level * 100f).toInt().coerceIn(0, 100)
                            if (remoteVol >= 12) {
                                lastRemoteSpeechAtMs = now
                                if (!remoteSpeaking) {
                                    remoteSpeaking = true
                                    updateMusicDuckState()
                                }
                            }
                        }
                        if (remoteSpeaking && now - lastRemoteSpeechAtMs > 550L) {
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            updateMusicDuckState()
                        }
                    }
                }

                override fun onRtcStats(stats: RtcStats?) {
                    if (stats == null) return
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration || !agoraActive) return@post
                        val rtt = stats.lastmileDelay
                        if (rtt > 0) {
                            voicePingMs = rtt.coerceIn(1, 2000)
                        }
                        lastPacketLossPct = maxOf(stats.txPacketLossRate, stats.rxPacketLossRate).coerceIn(0, 100)
                        lastOutboundBytesSent = stats.txAudioBytes.toLong().coerceAtLeast(0L)
                        lastOutboundPacketsSent = (stats.txAudioBytes / 96).toLong().coerceAtLeast(0L)
                        lastInboundPacketsReceived = (stats.rxAudioBytes / 96).toLong().coerceAtLeast(0L)
                        currentTargetBitrateBps = (stats.txAudioKBitRate * 1000).coerceIn(16_000, 64_000)
                        refreshDiagnosticsSnapshot()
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
                                try {
                                    agoraEngine?.renewToken(fresh.token)
                                } catch (_: Throwable) {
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
                                voiceStatus = VoiceStatus.CONNECTING
                                statusMessage = "Reconnecting Agora HD…"
                            }
                            Constants.CONNECTION_STATE_CONNECTED -> {
                                if (remoteAgoraUid != 0) {
                                    voiceStatus = VoiceStatus.CONNECTED
                                    statusMessage = formatConnectedStatus()
                                }
                            }
                            Constants.CONNECTION_STATE_FAILED -> {
                                lastDiagnosticError = "Agora connection failed ($reason)"
                                fallbackFromAgoraToWebRtc("Agora connection lost")
                            }
                        }
                        refreshDiagnosticsSnapshot()
                    }
                }

                override fun onError(err: Int) {
                    mainHandler.post {
                        if (!voiceEnabled || gen != agoraGeneration) return@post
                        lastDiagnosticError = "Agora err $err"
                        Log.w(TAG, "Agora RTC error code=$err")
                        // Fatal auth/token/appId/quota errors -> immediately fall back to WebRTC so voice never dies
                        if (err == Constants.ERR_INVALID_APP_ID ||
                            err == Constants.ERR_INVALID_TOKEN ||
                            err == Constants.ERR_TOKEN_EXPIRED ||
                            err == Constants.ERR_NOT_INITIALIZED ||
                            err == Constants.ERR_JOIN_CHANNEL_REJECTED ||
                            err == Constants.ERR_LOAD_MEDIA_ENGINE
                        ) {
                            AgoraTokenProvider.invalidateCache()
                            fallbackFromAgoraToWebRtc("Agora err $err")
                        }
                        refreshDiagnosticsSnapshot()
                    }
                }
            }

            val config = RtcEngineConfig().apply {
                mContext = appCtx
                mAppId = bundle.appId
                mAreaCode = RtcEngineConfig.AreaCode.AREA_CODE_GLOB
                mAudioScenario = Constants.AUDIO_SCENARIO_GAME_STREAMING
                mEventHandler = eventHandler
            }
            val engine = RtcEngine.create(config) ?: return@withContext false
            engine.setChannelProfile(Constants.CHANNEL_PROFILE_COMMUNICATION)
            engine.setAudioProfile(Constants.AUDIO_PROFILE_DEFAULT)
            engine.setAudioScenario(Constants.AUDIO_SCENARIO_GAME_STREAMING)
            engine.enableAudio()
            engine.enableAudioVolumeIndication(250, 3, true)
            val useSpeaker = !hasBluetoothAudioOutputDevice() && !hasWiredOrUsbAudioOutputDevice()
            engine.setDefaultAudioRoutetoSpeakerphone(useSpeaker)
            engine.adjustPlaybackSignalVolume(desiredAgoraPlaybackVolume())
            engine.muteLocalAudioStream(selfMuted || pausedForExternalCall)

            val mediaOpts = ChannelMediaOptions().apply {
                autoSubscribeAudio = true
                publishMicrophoneTrack = true
                clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
            }
            val rc = engine.joinChannel(bundle.token, bundle.channel, agoraLocalUid, mediaOpts)
            if (rc != 0) {
                Log.w(TAG, "Agora joinChannel returned $rc")
                try {
                    RtcEngine.destroy()
                } catch (_: Throwable) {
                }
                return@withContext false
            }
            agoraEngine = engine
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Agora engine start failed", t)
            lastDiagnosticError = "Agora init: ${t.message?.take(48) ?: "error"}"
            false
        }
    }

    private fun teardownAgoraEngineAsync() {
        agoraGeneration++
        agoraTokenJob?.cancel(); agoraTokenJob = null
        agoraActive = false
        agoraConnecting = false
        remoteAgoraUid = 0
        agoraEdgeLabel = ""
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

    private fun fallbackFromAgoraToWebRtc(reason: String, replaySignal: VoiceSignal? = null) {
        if (!voiceEnabled) return
        Log.i(TAG, "Switching from Agora to WebRTC ($reason)")
        teardownAgoraEngineAsync()
        activeVoiceEngineLabel = "WebRTC"
        remoteSpeaking = false
        remoteAudioLevel = 0f
        voicePingMs = null
        onMusicDuckChanged(1.0f)
        startWebRtcPipeline(replaySignal = replaySignal)
    }

    private fun startWebRtcPipeline(replaySignal: VoiceSignal? = null) {
        activeVoiceEngineLabel = "WebRTC"
        val btHeadset = hasBluetoothMicCapableHeadset()
        if (bluetoothMicEnabled && btHeadset) {
            activeMicProfile = MicCaptureProfile.COMM_MODE
        } else if (!btHeadset && activeMicProfile == MicCaptureProfile.COMM_MODE) {
            activeMicProfile = baseNonBtCaptureProfile()
        }
        startSystemCallbacks()
        if (activeMicProfile == MicCaptureProfile.COMM_MODE) {
            // Start Bluetooth SCO / MODE_IN_COMMUNICATION early so AudioRecord attaches to BT cleanly.
            configureAudioForVoiceCall(true)
        }
        try {
            ensureFactoryAndLocalAudio()
        } catch (_: Throwable) {
            stopSystemCallbacks()
            configureAudioForVoiceCall(false)
            voiceEnabled = false
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Couldn't start microphone"
            return
        }

        voiceEnabled = true
        selfMuted = false
        pausedForExternalCall = isExternalPhoneCallActive()
        offerRetryCount = 0
        iceReconnectCount = 0
        try {
            localAudioTrack?.setEnabled(!pausedForExternalCall)
            audioDeviceModule?.setMicrophoneMute(pausedForExternalCall)
        } catch (_: Throwable) {
        }
        VoiceForegroundService.start(appCtx)
        onVoiceCallModeChanged(true)
        configureAudioForVoiceCall(true)
        CloudflareTurnProvider.prefetchAsync()
        onSendVoiceActive(true, false)

        val now = System.currentTimeMillis()
        val pendingBuffered = bufferedPreEnableSignals
            .filter { now - it.first <= 15_000L }
            .map { it.second }
        bufferedPreEnableSignals.clear()

        val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
        val remoteOnVoice = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
        if (replaySignal != null) {
            onIncomingSignal(replaySignal)
        } else if (remoteOnVoice != null) {
            startNegotiationWith(remoteOnVoice)
        } else {
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = if (remotePeer == null) {
                "Mic on · Waiting for friend…"
            } else {
                "Mic on · Waiting for ${remoteVoiceName.ifBlank { "Friend" }}…"
            }
        }

        // Replay any offer/ICE that arrived milliseconds before mic finished enabling.
        pendingBuffered.forEach { sig -> onIncomingSignal(sig) }
    }

    private fun stopVoiceMode() {
        micFallbackJob?.cancel(); micFallbackJob = null
        micProfileFallbackInProgress = false
        micCaptureStartedAtMs = 0L
        micNonZeroSampleSeen = false
        teardownAgoraEngineAsync()
        activeVoiceEngineLabel = if (shouldAttemptAgora()) "Agora HD" else "WebRTC"
        voiceEnabled = false
        selfMuted = false
        pausedForExternalCall = false
        offerRetryCount = 0
        iceReconnectCount = 0
        voiceStatus = VoiceStatus.OFF
        statusMessage = ""
        voicePingMs = null
        remoteSpeaking = false
        remoteAudioLevel = 0f
        stopSystemCallbacks()
        confirmedRemoteVoicePeers.clear()
        bufferedPreEnableSignals.clear()
        closePeerConnectionOnly()
        releaseLocalAudioOnly()
        VoiceForegroundService.stop(appCtx)
        onSendVoiceActive(false, false)
        onClearSignals()
        configureAudioForVoiceCall(false)
        onVoiceCallModeChanged(false)
        onMusicDuckChanged(1.0f)
    }

    private fun startSystemCallbacks() {
        stopSystemCallbacks()

        // 1. Instant Wi-Fi <-> 5G network switch recovery
        val cm = connectivityManager
        if (cm != null) {
            lastActiveNetworkHandle = -1L
            networkWasLost = false
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    mainHandler.post {
                        if (!voiceEnabled) return@post
                        val prev = lastActiveNetworkHandle
                        lastActiveNetworkHandle = handle
                        val switched = (prev != -1L && prev != handle) || networkWasLost
                        networkWasLost = false
                        if (switched) {
                            handleNetworkSwitchRecovery()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    val handle = network.networkHandle
                    mainHandler.post {
                        if (!voiceEnabled) return@post
                        if (lastActiveNetworkHandle == handle) {
                            networkWasLost = true
                        }
                    }
                }
            }
            try {
                cm.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            } catch (_: Throwable) {
            }
        }

        // 2. Mid-call Bluetooth earbuds / wired earphone hot-swap audio routing refresh
        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (addedDevices.isNullOrEmpty() || !addedDevices.any(::isVoiceRelevantAudioDevice)) return
                scheduleAudioRoutingRefresh()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (removedDevices.isNullOrEmpty() || !removedDevices.any(::isVoiceRelevantAudioDevice)) return
                scheduleAudioRoutingRefresh()
            }
        }
        try {
            audioManager.registerAudioDeviceCallback(devCb, mainHandler)
            audioDeviceCallback = devCb
        } catch (_: Throwable) {
        }

        // 3. Pause Watch Party mic cleanly during incoming SIM / WhatsApp phone calls (API 31+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val modeListener = AudioManager.OnModeChangedListener { mode ->
                mainHandler.post {
                    if (!voiceEnabled) return@post
                    val externalCall = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
                    if (externalCall && !pausedForExternalCall) {
                        pausedForExternalCall = true
                        stopBluetoothScoIfNeeded()
                        try {
                            if (agoraActive || agoraConnecting) {
                                agoraEngine?.muteLocalAudioStream(true)
                            } else {
                                localAudioTrack?.setEnabled(false)
                                audioDeviceModule?.setMicrophoneMute(true)
                            }
                        } catch (_: Throwable) {
                        }
                        if (voiceStatus == VoiceStatus.CONNECTED) {
                            statusMessage = "Phone call · Mic paused"
                        }
                    } else if (!externalCall && mode == AudioManager.MODE_NORMAL && pausedForExternalCall) {
                        pausedForExternalCall = false
                        try {
                            if (agoraActive || agoraConnecting) {
                                agoraEngine?.muteLocalAudioStream(selfMuted)
                            } else {
                                localAudioTrack?.setEnabled(!selfMuted)
                                audioDeviceModule?.setMicrophoneMute(selfMuted)
                                configureAudioForVoiceCall(true)
                            }
                        } catch (_: Throwable) {
                        }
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

        // 4. Legacy Bluetooth SCO audio connection state updates (Android 8-11)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action != AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) return
                    val state = intent.getIntExtra(
                        AudioManager.EXTRA_SCO_AUDIO_STATE,
                        AudioManager.SCO_AUDIO_STATE_ERROR,
                    )
                    mainHandler.post {
                        if (!voiceEnabled) return@post
                        when (state) {
                            AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                                btScoRetryCount = 0
                                if (!pausedForExternalCall && activeMicProfile == MicCaptureProfile.COMM_MODE) {
                                    try {
                                        @Suppress("DEPRECATION")
                                        audioManager.isBluetoothScoOn = true
                                    } catch (_: Throwable) {
                                    }
                                    applyPreferredInputDevice(findBluetoothInputDevice())
                                }
                                refreshDiagnosticsSnapshot()
                            }
                            AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> {
                                if (!pausedForExternalCall &&
                                    activeMicProfile == MicCaptureProfile.COMM_MODE &&
                                    hasBluetoothAudioOutputDevice() &&
                                    btScoRetryCount < 1
                                ) {
                                    btScoRetryCount++
                                    btScoStarted = false
                                    mainHandler.postDelayed({
                                        if (voiceEnabled &&
                                            !pausedForExternalCall &&
                                            activeMicProfile == MicCaptureProfile.COMM_MODE
                                        ) {
                                            configureAudioForVoiceCall(true)
                                        }
                                    }, 500L)
                                }
                                refreshDiagnosticsSnapshot()
                            }
                        }
                    }
                }
            }
            try {
                val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    appCtx.registerReceiver(receiver, filter)
                }
                btScoReceiver = receiver
            } catch (_: Throwable) {
            }
        }
    }

    private fun stopSystemCallbacks() {
        networkSwitchReconnectJob?.cancel(); networkSwitchReconnectJob = null
        audioDeviceDebounceJob?.cancel(); audioDeviceDebounceJob = null

        val netCb = networkCallback
        networkCallback = null
        if (netCb != null) {
            try {
                connectivityManager?.unregisterNetworkCallback(netCb)
            } catch (_: Throwable) {
            }
        }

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

        val scoRec = btScoReceiver
        btScoReceiver = null
        if (scoRec != null) {
            try {
                appCtx.unregisterReceiver(scoRec)
            } catch (_: Throwable) {
            }
        }
    }

    private fun isVoiceRelevantAudioDevice(info: AudioDeviceInfo): Boolean {
        return when (info.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> true
            else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        }
    }

    private fun scheduleAudioRoutingRefresh() {
        commModeScoRebindAttempted = false
        audioDeviceDebounceJob?.cancel()
        audioDeviceDebounceJob = scope.launch {
            delay(250L)
            if (voiceEnabled && !pausedForExternalCall) {
                refreshAudioRouting()
            }
        }
    }

    private fun handleNetworkSwitchRecovery() {
        if (agoraActive || agoraConnecting) {
            // Agora SD-RTN natively handles Wi-Fi <-> 5G roaming without tearing down the channel.
            return
        }
        networkSwitchReconnectJob?.cancel()
        networkSwitchReconnectJob = scope.launch {
            delay(600L)
            if (!voiceEnabled || agoraActive || agoraConnecting) return@launch
            val remote = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
                ?: latestPeers.firstOrNull { it.id == activeTargetClientId }
                ?: return@launch

            val iceState = peerConnection?.iceConnectionState()
            val needsRecovery = voiceStatus == VoiceStatus.ERROR ||
                peerConnection == null ||
                iceState == PeerConnection.IceConnectionState.DISCONNECTED ||
                iceState == PeerConnection.IceConnectionState.FAILED ||
                iceState == PeerConnection.IceConnectionState.CHECKING ||
                iceState == PeerConnection.IceConnectionState.NEW
            if (!needsRecovery) return@launch

            if (voiceStatus == VoiceStatus.ERROR) {
                CloudflareTurnProvider.invalidateCache()
            } else {
                CloudflareTurnProvider.prefetchAsync()
            }
            offerRetryCount = 0
            iceReconnectCount = 0

            val isPrimaryCaller = myClientId < remote.id
            if (isPrimaryCaller || voiceStatus == VoiceStatus.ERROR) {
                closePeerConnectionOnly()
                sendOfferTo(remote)
            } else {
                // Give primary caller a brief head-start on network switch to avoid glare, then take over.
                delay(1_200L)
                if (!voiceEnabled || voiceStatus == VoiceStatus.CONNECTED) return@launch
                val freshRemote = latestPeers.firstOrNull { it.id == remote.id && it.voiceActive } ?: remote
                closePeerConnectionOnly()
                sendOfferTo(freshRemote)
            }
        }
    }

    private fun isExternalPhoneCallActive(): Boolean {
        return try {
            val mode = audioManager.mode
            mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureFactoryAndLocalAudio() {
        ensureWebRtcInit(appCtx)
        if (factory == null) {
            // Audio capture strategy:
            // - MODERN_VOIP (Android 11+ modern HALs): VOICE_COMMUNICATION + HW AEC/NS + 48 kHz fast path.
            // - COMPAT_MIC (Android <= 10, TECNO/Infinix/Itel/MediaTek legacy HALs, or fallback):
            //   AudioSource.MIC + WebRTC software AEC3/NS + standard latency + native default sample rate,
            //   avoiding broken OEM DSP / silent-buffer bugs in MODE_NORMAL.
            // - FALLBACK_VOICE_REC (emergency fallback): AudioSource.VOICE_RECOGNITION + software AEC3/NS.
            val profile = activeMicProfile
            val useModernVoip = profile == MicCaptureProfile.MODERN_VOIP
            val useCommMode = profile == MicCaptureProfile.COMM_MODE
            val supportsModernDsp = useModernVoip ||
                (useCommMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            val audioSourceType = when (profile) {
                MicCaptureProfile.MODERN_VOIP,
                MicCaptureProfile.COMM_MODE -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                MicCaptureProfile.COMPAT_MIC -> MediaRecorder.AudioSource.MIC
                MicCaptureProfile.FALLBACK_VOICE_REC -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val useHwAec = supportsModernDsp && try {
                JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported()
            } catch (_: Throwable) {
                false
            }
            val useHwNs = supportsModernDsp && try {
                JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported()
            } catch (_: Throwable) {
                false
            }
            val nativeSampleRate = if (supportsModernDsp) {
                try {
                    audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            val supports48kFastPath = supportsModernDsp && nativeSampleRate == 48_000
            micCaptureStartedAtMs = 0L
            micNonZeroSampleSeen = false
            audioRecordRunningFlag = false
            latestLocalMicPeakPct = 0
            localNonZeroFrameCount = 0L
            localZeroFrameCount = 0L

            val outputUsage = if (useCommMode) {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            } else {
                AudioAttributes.USAGE_MEDIA
            }
            val admBuilder = JavaAudioDeviceModule.builder(appCtx)
                .setAudioSource(audioSourceType)
                .setUseHardwareAcousticEchoCanceler(useHwAec)
                .setUseHardwareNoiseSuppressor(useHwNs)
                // Only enable Android's low-latency fast-mixer path on Android 11+ when hardware
                // natively runs at 48 kHz (Opus's native rate) to prevent Android 10 / 44.1 kHz
                // AudioRecord failures and buffer underruns.
                .setUseLowLatency(supports48kFastPath)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(outputUsage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                    override fun onWebRtcAudioRecordStart() {
                        audioRecordRunningFlag = true
                        micCaptureStartedAtMs = SystemClock.elapsedRealtime()
                        micNonZeroSampleSeen = false
                    }

                    override fun onWebRtcAudioRecordStop() {
                        audioRecordRunningFlag = false
                        micCaptureStartedAtMs = 0L
                        latestLocalMicPeakPct = 0
                    }
                })
                .setSamplesReadyCallback { samples ->
                    val data = samples.data ?: return@setSamplesReadyCallback
                    var i = 0
                    val len = data.size - 1
                    var maxAbs = 0
                    while (i < len) {
                        val lo = data[i].toInt() and 0xFF
                        val hi = data[i + 1].toInt()
                        val pcm = (hi shl 8) or lo
                        val absVal = if (pcm < 0) -pcm else pcm
                        if (absVal > maxAbs) maxAbs = absVal
                        i += 16
                    }
                    if (maxAbs > 0) {
                        micNonZeroSampleSeen = true
                        localNonZeroFrameCount++
                        // Scale normal speech peaks (~8000-20000) cleanly onto 1..100%.
                        latestLocalMicPeakPct = ((maxAbs * 100) / 16_000).coerceIn(1, 100)
                    } else {
                        localZeroFrameCount++
                        latestLocalMicPeakPct = 0
                    }
                }
            if (supports48kFastPath) {
                admBuilder.setSampleRate(48_000)
            }
            val adm = admBuilder
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                        val msg = "RecordInit($profile): ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                        mainHandler.post {
                            refreshDiagnosticsSnapshot()
                            triggerMicProfileFallback("init_error")
                        }
                    }

                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                        errorMessage: String?,
                    ) {
                        val msg = "RecordStart($profile, $errorCode): ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                        mainHandler.post {
                            refreshDiagnosticsSnapshot()
                            triggerMicProfileFallback("start_error_$errorCode")
                        }
                    }

                    override fun onWebRtcAudioRecordError(errorMessage: String?) {
                        val msg = "RecordErr($profile): ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                        mainHandler.post {
                            refreshDiagnosticsSnapshot()
                            triggerMicProfileFallback("record_error")
                        }
                    }
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                        val msg = "TrackInit: ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                    }

                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                        errorMessage: String?,
                    ) {
                        val msg = "TrackStart($errorCode): ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                    }

                    override fun onWebRtcAudioTrackError(errorMessage: String?) {
                        val msg = "TrackErr: ${errorMessage ?: "unknown"}"
                        lastDiagnosticError = msg.take(120)
                        Log.w(TAG, msg)
                        CrashReporter.recordNonFatal("VoiceAudio", IllegalStateException(msg))
                    }
                })
                .createAudioDeviceModule()
            audioDeviceModule = adm
            factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .createPeerConnectionFactory()
        }
        val pcf = factory ?: throw IllegalStateException("PeerConnectionFactory null")
        if (audioSource == null) {
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation2", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl2", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression2", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googTypingNoiseDetection", "true"))
            }
            audioSource = pcf.createAudioSource(constraints)
        }
        if (localAudioTrack == null) {
            localAudioTrack = pcf.createAudioTrack("wp-voice-track", audioSource).apply {
                setEnabled(!selfMuted && !pausedForExternalCall)
            }
        }
    }

    private fun triggerMicProfileFallback(reason: String) {
        if (!voiceEnabled || micProfileFallbackInProgress) return
        val btConnected = hasBluetoothAudioOutputDevice() || findBluetoothInputDevice() != null
        val nextProfile = when (activeMicProfile) {
            MicCaptureProfile.MODERN_VOIP -> MicCaptureProfile.COMPAT_MIC
            MicCaptureProfile.COMPAT_MIC -> {
                if (btConnected) MicCaptureProfile.COMM_MODE else MicCaptureProfile.FALLBACK_VOICE_REC
            }
            MicCaptureProfile.FALLBACK_VOICE_REC -> MicCaptureProfile.COMM_MODE
            MicCaptureProfile.COMM_MODE -> {
                // On Android 10, Bluetooth SCO can finish connecting after AudioRecord already opened.
                // Perform one clean AudioRecord re-bind in COMM_MODE if BT is connected and frames are silent.
                if (btConnected && !commModeScoRebindAttempted) {
                    commModeScoRebindAttempted = true
                    MicCaptureProfile.COMM_MODE
                } else {
                    return
                }
            }
        }
        switchToMicCaptureProfile(nextProfile, reason)
    }

    private fun switchToMicCaptureProfile(nextProfile: MicCaptureProfile, reason: String) {
        if (!voiceEnabled || micProfileFallbackInProgress) return
        micProfileFallbackInProgress = true
        activeMicProfile = nextProfile
        micCaptureStartedAtMs = 0L
        micNonZeroSampleSeen = false
        audioRecordRunningFlag = false
        latestLocalMicPeakPct = 0
        localNonZeroFrameCount = 0L
        localZeroFrameCount = 0L
        val isExpectedSwitch = reason in setOf(
            "manual_switch",
            "bt_mic_on",
            "bt_mic_off",
            "bt_mic_no_headset",
            "bt_mic_pref",
            "bt_mic_pref_off",
            "bt_auto_connected",
            "bt_auto_disconnected",
        )
        if (!isExpectedSwitch) {
            lastDiagnosticError = "Fallback -> ${nextProfile.label} ($reason)".take(120)
            CrashReporter.recordNonFatal(
                "VoiceMicFallback",
                IllegalStateException("Mic fallback -> $nextProfile ($reason) on ${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT}"),
            )
        } else {
            lastDiagnosticError = when (reason) {
                "bt_auto_connected" -> "Auto -> Bluetooth Earbuds Mic"
                "bt_auto_disconnected" -> "Auto -> Phone Mic (BT disconnected)"
                else -> "Switch -> ${nextProfile.label}"
            }.take(120)
        }
        Log.w(TAG, "Switching voice mic profile to $nextProfile (reason=$reason)")
        refreshDiagnosticsSnapshot()

        micFallbackJob?.cancel()
        val prevTargetId = activeTargetClientId
        micFallbackJob = scope.launch {
            try {
                closePeerConnectionOnly()
                releaseFactoryAndAudioModule()
                // Wait for off-main-thread WebRTC & AudioRecord native release to finish cleanly
                // so Android 10 / MediaTek AudioHAL does not reject the new AudioRecord open.
                val disposeBarrier = CompletableDeferred<Unit>()
                try {
                    webrtcDisposeExecutor.execute { disposeBarrier.complete(Unit) }
                } catch (_: Throwable) {
                    disposeBarrier.complete(Unit)
                }
                withTimeoutOrNull(2_000L) { disposeBarrier.await() }
                delay(150L)
                if (!voiceEnabled) return@launch
                if (nextProfile == MicCaptureProfile.COMM_MODE) {
                    configureAudioForVoiceCall(true)
                } else {
                    stopBluetoothScoIfNeeded()
                }
                ensureFactoryAndLocalAudio()
                configureAudioForVoiceCall(true)
                try {
                    localAudioTrack?.setEnabled(!selfMuted && !pausedForExternalCall)
                    audioDeviceModule?.setMicrophoneMute(selfMuted || pausedForExternalCall)
                } catch (_: Throwable) {
                }
                refreshDiagnosticsSnapshot()
                val remote = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
                    ?: latestPeers.firstOrNull { prevTargetId.isNotBlank() && it.id == prevTargetId }
                if (remote != null) {
                    offerRetryCount = 0
                    iceReconnectCount = 0
                    sendOfferTo(remote)
                }
            } catch (t: Throwable) {
                lastDiagnosticError = "Switch fail: ${t.message?.take(80) ?: "error"}"
                Log.w(TAG, "Mic profile switch failed: ${t.message}")
            } finally {
                micProfileFallbackInProgress = false
                refreshDiagnosticsSnapshot()
            }
        }
    }

    private fun releaseFactoryAndAudioModule() {
        val oldTrack = localAudioTrack
        localAudioTrack = null
        val oldSource = audioSource
        audioSource = null
        val oldFactory = factory
        factory = null
        val oldAdm = audioDeviceModule
        audioDeviceModule = null
        if (oldTrack != null || oldSource != null || oldFactory != null || oldAdm != null) {
            try {
                webrtcDisposeExecutor.execute {
                    try { oldTrack?.dispose() } catch (_: Throwable) {}
                    try { oldSource?.dispose() } catch (_: Throwable) {}
                    try { oldFactory?.dispose() } catch (_: Throwable) {}
                    try { oldAdm?.release() } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun startNegotiationWith(remotePeer: Peer) {
        // Deterministic glare avoidance: smaller clientId initiates first.
        // Larger clientId waits briefly, then re-announces & initiates a glare-safe fallback offer
        // so it can NEVER get stuck forever on "connect ho raha hai…".
        val shouldOffer = myClientId < remotePeer.id
        activeTargetClientId = remotePeer.id
        remoteVoiceName = remotePeer.name.takeIf { it.isNotBlank() } ?: "Friend"

        if (!shouldOffer) {
            voiceStatus = VoiceStatus.CONNECTING
            statusMessage = "Connecting to ${remoteVoiceName}…"
            scheduleAnswererWatchdog(remotePeer)
            return
        }

        sendOfferTo(remotePeer)
    }

    private fun scheduleAnswererWatchdog(remotePeer: Peer) {
        answererWatchdogJob?.cancel()
        val targetId = remotePeer.id
        answererWatchdogJob = scope.launch {
            // Step 1: After 3.5s with no incoming offer, force re-broadcast our voiceActive presence
            // in case the offerer missed our first presence update.
            delay(3_500L)
            if (!voiceEnabled || activeTargetClientId != targetId || peerConnection != null) return@launch
            onSendVoiceActive(true, true)

            // Step 2: After 8s total with still no incoming offer, take over and initiate a
            // glare-safe fallback offer so voice never stalls indefinitely.
            delay(4_500L)
            if (!voiceEnabled || activeTargetClientId != targetId || peerConnection != null) return@launch
            val freshRemote = latestPeers.firstOrNull { it.id == targetId && it.voiceActive } ?: remotePeer
            sendOfferTo(freshRemote)
        }
    }

    private fun sendOfferTo(remotePeer: Peer) {
        answererWatchdogJob?.cancel(); answererWatchdogJob = null
        turnPrepJob?.cancel(); turnPrepJob = null
        val sessionId = "v-${System.currentTimeMillis()}-${myClientId.take(6)}"
        if (CloudflareTurnProvider.configuredEndpointUrl.isBlank() ||
            CloudflareTurnProvider.isCloudflareTurnActive()
        ) {
            sendOfferToWithIce(remotePeer, sessionId, CloudflareTurnProvider.getCachedIceServersImmediate())
            return
        }
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting to ${remoteVoiceName}…"
        activeTargetClientId = remotePeer.id
        activeSessionId = sessionId
        turnPrepJob = scope.launch {
            val resolvedIce = CloudflareTurnProvider.getIceServersForCall()
            turnPrepJob = null
            if (!voiceEnabled || activeSessionId != sessionId) return@launch
            sendOfferToWithIce(remotePeer, sessionId, resolvedIce)
        }
    }

    private fun sendOfferToWithIce(
        remotePeer: Peer,
        sessionId: String,
        iceServers: List<PeerConnection.IceServer>,
    ) {
        if (!createPeerConnection(remotePeer.id, sessionId, iceServers)) {
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Voice connection error"
            return
        }

        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting to ${remoteVoiceName}…"

        val pc = peerConnection ?: return
        val sdpConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                val rawOffer = sdp ?: return
                val offerDesc = SessionDescription(rawOffer.type, tuneOpusSdp(rawOffer.description))
                mainHandler.post {
                    if (activeSessionId == sessionId && voiceEnabled && peerConnection === pc) {
                        pc.setLocalDescription(object : SimpleSdpObserver() {
                            override fun onSetSuccess() {
                                mainHandler.post {
                                    if (activeSessionId == sessionId && voiceEnabled) {
                                        onSendSignal(
                                            remotePeer.id,
                                            sessionId,
                                            "offer",
                                            offerDesc.description,
                                            emptyList(),
                                        )
                                        localSdpSent = true
                                        flushOutgoingIce(remotePeer.id, sessionId)
                                        scheduleOfferRetryWatchdog(remotePeer.id, sessionId)
                                    }
                                }
                            }

                            override fun onSetFailure(error: String?) {
                                mainHandler.post {
                                    if (activeSessionId == sessionId && voiceEnabled) {
                                        closePeerConnectionOnly()
                                        voiceStatus = VoiceStatus.ERROR
                                        statusMessage = "Voice setup failed"
                                    }
                                }
                            }
                        }, offerDesc)
                    }
                }
            }

            override fun onCreateFailure(error: String?) {
                mainHandler.post {
                    if (activeSessionId == sessionId) {
                        closePeerConnectionOnly()
                        voiceStatus = VoiceStatus.ERROR
                        statusMessage = "Voice offer failed"
                    }
                }
            }
        }, sdpConstraints)
    }

    private fun handleOffer(signal: VoiceSignal) {
        if (signal.sessionId == activeSessionId && peerConnection != null && hasRemoteDescription) {
            return
        }

        // Deterministic glare resolution: if both sides sent offers simultaneously,
        // the smaller clientId wins and ignores the larger clientId's colliding offer.
        val currentPc = peerConnection
        val isMidLocalOffer = currentPc != null && (
            currentPc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER ||
                (offerTimeoutJob?.isActive == true && !hasRemoteDescription)
            )
        if (isMidLocalOffer &&
            activeTargetClientId == signal.senderClientId &&
            myClientId < signal.senderClientId
        ) {
            return
        }

        answererWatchdogJob?.cancel(); answererWatchdogJob = null
        turnPrepJob?.cancel(); turnPrepJob = null
        if (CloudflareTurnProvider.configuredEndpointUrl.isBlank() ||
            CloudflareTurnProvider.isCloudflareTurnActive()
        ) {
            handleOfferWithIce(signal, CloudflareTurnProvider.getCachedIceServersImmediate())
            return
        }
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting to ${remoteVoiceName}…"
        activeTargetClientId = signal.senderClientId
        activeSessionId = signal.sessionId
        turnPrepJob = scope.launch {
            val resolvedIce = CloudflareTurnProvider.getIceServersForCall()
            turnPrepJob = null
            if (!voiceEnabled || activeSessionId != signal.sessionId) return@launch
            handleOfferWithIce(signal, resolvedIce)
        }
    }

    private fun handleOfferWithIce(
        signal: VoiceSignal,
        iceServers: List<PeerConnection.IceServer>,
    ) {
        if (!createPeerConnection(signal.senderClientId, signal.sessionId, iceServers)) return
        val pc = peerConnection ?: return
        val expectedSession = signal.sessionId
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "Connecting to ${remoteVoiceName}…"

        val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, signal.sdp)
        pc.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                mainHandler.post {
                    if (activeSessionId == expectedSession && voiceEnabled && peerConnection === pc) {
                        hasRemoteDescription = true
                        flushPendingRemoteIce(expectedSession)
                        val answerConstraints = MediaConstraints().apply {
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
                        }
                        pc.createAnswer(object : SimpleSdpObserver() {
                            override fun onCreateSuccess(sdp: SessionDescription?) {
                                val rawAnswer = sdp ?: return
                                val answerDesc = SessionDescription(rawAnswer.type, tuneOpusSdp(rawAnswer.description))
                                mainHandler.post {
                                    if (activeSessionId == expectedSession && voiceEnabled && peerConnection === pc) {
                                        pc.setLocalDescription(object : SimpleSdpObserver() {
                                            override fun onSetSuccess() {
                                                mainHandler.post {
                                                    if (activeSessionId == expectedSession && voiceEnabled) {
                                                        onSendSignal(
                                                            signal.senderClientId,
                                                            expectedSession,
                                                            "answer",
                                                            answerDesc.description,
                                                            emptyList(),
                                                        )
                                                        localSdpSent = true
                                                        flushOutgoingIce(signal.senderClientId, expectedSession)
                                                        scheduleIceCheckingTimeout(signal.senderClientId, expectedSession)
                                                    }
                                                }
                                            }

                                            override fun onSetFailure(error: String?) {
                                                mainHandler.post {
                                                    if (activeSessionId == expectedSession && voiceEnabled) {
                                                        closePeerConnectionOnly()
                                                        voiceStatus = VoiceStatus.ERROR
                                                        statusMessage = "Voice setup failed"
                                                    }
                                                }
                                            }
                                        }, answerDesc)
                                    }
                                }
                            }

                            override fun onCreateFailure(error: String?) {
                                mainHandler.post {
                                    if (activeSessionId == expectedSession && voiceEnabled) {
                                        closePeerConnectionOnly()
                                        voiceStatus = VoiceStatus.ERROR
                                        statusMessage = "Voice answer failed"
                                    }
                                }
                            }
                        }, answerConstraints)
                    }
                }
            }

            override fun onSetFailure(error: String?) {
                mainHandler.post {
                    if (activeSessionId == expectedSession && voiceEnabled) {
                        closePeerConnectionOnly()
                        voiceStatus = VoiceStatus.ERROR
                        statusMessage = "Couldn't apply voice offer"
                    }
                }
            }
        }, remoteOffer)
    }

    private fun handleAnswer(signal: VoiceSignal) {
        if (signal.sessionId != activeSessionId || hasRemoteDescription) return
        val pc = peerConnection ?: return
        val expectedSession = signal.sessionId
        offerTimeoutJob?.cancel(); offerTimeoutJob = null
        val remoteAnswer = SessionDescription(SessionDescription.Type.ANSWER, signal.sdp)
        pc.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                mainHandler.post {
                    if (activeSessionId != expectedSession || !voiceEnabled || peerConnection !== pc) return@post
                    hasRemoteDescription = true
                    flushPendingRemoteIce(expectedSession)
                    scheduleIceCheckingTimeout(signal.senderClientId, expectedSession)
                }
            }

            override fun onSetFailure(error: String?) {
                mainHandler.post {
                    if (activeSessionId == expectedSession && voiceEnabled) {
                        closePeerConnectionOnly()
                        voiceStatus = VoiceStatus.ERROR
                        statusMessage = "Couldn't apply voice answer"
                    }
                }
            }
        }, remoteAnswer)
    }

    private fun handleRemoteIceBatch(signal: VoiceSignal) {
        val parsed = signal.candidates.mapNotNull { raw ->
            val p1 = raw.indexOf("::")
            val p2 = if (p1 >= 0) raw.indexOf("::", p1 + 2) else -1
            if (p1 < 0 || p2 < 0) return@mapNotNull null
            val sdpMid = raw.substring(0, p1)
            val mLine = raw.substring(p1 + 2, p2).toIntOrNull() ?: 0
            val sdp = raw.substring(p2 + 2)
            if (sdp.isBlank()) return@mapNotNull null
            IceCandidate(sdpMid, mLine, sdp)
        }
        if (parsed.isEmpty()) return

        val pc = peerConnection
        if (pc != null && signal.sessionId == activeSessionId && hasRemoteDescription) {
            parsed.forEach { cand ->
                try {
                    pc.addIceCandidate(cand)
                } catch (_: Throwable) {
                }
            }
        } else {
            val bucket = pendingRemoteIce.getOrPut(signal.sessionId) { ArrayList() }
            if (bucket.size < 40) {
                bucket.addAll(parsed.take(40 - bucket.size))
            }
        }
    }

    private fun flushPendingRemoteIce(sessionId: String) {
        val pc = peerConnection ?: return
        val list = pendingRemoteIce.remove(sessionId) ?: return
        list.forEach { cand ->
            try {
                pc.addIceCandidate(cand)
            } catch (_: Throwable) {
            }
        }
    }

    private fun createPeerConnection(
        targetClientId: String,
        sessionId: String,
        iceServers: List<PeerConnection.IceServer>,
    ): Boolean {
        closePeerConnectionOnly(preserveRemoteIceForSession = sessionId)
        val pcf = factory ?: return false

        activeTargetClientId = targetClientId
        activeSessionId = sessionId
        hasRemoteDescription = false
        localSdpSent = false

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            // Balanced NetEQ jitter buffer smooths mobile 4G/5G jitter bursts without robotic audio stretching.
            audioJitterBufferMaxPackets = 80
            audioJitterBufferFastAccelerate = false
            enableDscp = true
            iceCandidatePoolSize = 2
        }

        var createdPc: PeerConnection? = null
        val pc = pcf.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                mainHandler.post {
                    if (!voiceEnabled || activeSessionId != sessionId) return@post
                    when (newState) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            iceReconnectJob?.cancel(); iceReconnectJob = null
                            iceCheckingTimeoutJob?.cancel(); iceCheckingTimeoutJob = null
                            offerTimeoutJob?.cancel(); offerTimeoutJob = null
                            answererWatchdogJob?.cancel(); answererWatchdogJob = null
                            offerRetryCount = 0
                            iceReconnectCount = 0
                            voiceStatus = VoiceStatus.CONNECTED
                            statusMessage = if (pausedForExternalCall) {
                                "Phone call · Mic paused"
                            } else {
                                formatConnectedStatus()
                            }
                            applyRemoteVoiceGain()
                            val activePc = peerConnection
                            if (activePc != null) {
                                startVoiceLevelMonitor(activePc, sessionId)
                            } else {
                                updateMusicDuckState()
                            }
                        }
                        PeerConnection.IceConnectionState.CHECKING -> {
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "Connecting to ${remoteVoiceName}…"
                            scheduleIceCheckingTimeout(targetClientId, sessionId)
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            voiceLevelMonitorJob?.cancel(); voiceLevelMonitorJob = null
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            voicePingMs = null
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "Reconnecting voice…"
                            updateMusicDuckState()
                            scheduleReconnect(targetClientId, sessionId, immediate = false)
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            voiceLevelMonitorJob?.cancel(); voiceLevelMonitorJob = null
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            voicePingMs = null
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "Reconnecting voice…"
                            updateMusicDuckState()
                            scheduleReconnect(targetClientId, sessionId, immediate = true)
                        }
                        PeerConnection.IceConnectionState.CLOSED -> {
                            voiceLevelMonitorJob?.cancel(); voiceLevelMonitorJob = null
                            remoteSpeaking = false
                            remoteAudioLevel = 0f
                            voicePingMs = null
                            if (voiceEnabled && activeSessionId == sessionId) {
                                voiceStatus = VoiceStatus.WAITING_FRIEND
                            }
                            updateMusicDuckState()
                        }
                        else -> Unit
                    }
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                if (newState == PeerConnection.IceGatheringState.COMPLETE) {
                    mainHandler.post { flushOutgoingIce(targetClientId, sessionId) }
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                val wire = "${candidate.sdpMid ?: "0"}::${candidate.sdpMLineIndex}::${candidate.sdp}"
                if (wire.length > 512) return
                mainHandler.post {
                    if (!voiceEnabled || activeSessionId != sessionId) return@post
                    outgoingIceBuffer.add(wire)
                    if (!localSdpSent) return@post
                    if (outgoingIceBuffer.size >= 12) {
                        flushOutgoingIce(targetClientId, sessionId)
                    } else if (iceFlushJob?.isActive != true) {
                        iceFlushJob = scope.launch {
                            delay(90L)
                            flushOutgoingIce(targetClientId, sessionId)
                        }
                    }
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                val tracks = stream?.audioTracks?.toList().orEmpty()
                if (tracks.isEmpty()) return
                mainHandler.post {
                    if (!voiceEnabled || activeSessionId != sessionId || peerConnection !== createdPc) return@post
                    tracks.forEach { track ->
                        try {
                            remoteAudioTrack = track
                            track.setEnabled(true)
                            track.setVolume(desiredRemoteVoiceVolume())
                        } catch (_: Throwable) {
                        }
                    }
                }
            }

            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dataChannel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                val track = receiver?.track() as? AudioTrack ?: return
                mainHandler.post {
                    if (!voiceEnabled || activeSessionId != sessionId || peerConnection !== createdPc) return@post
                    remoteAudioTrack = track
                    try {
                        track.setEnabled(true)
                        track.setVolume(desiredRemoteVoiceVolume())
                    } catch (_: Throwable) {
                    }
                }
            }
        }) ?: return false

        createdPc = pc
        localAudioSender = null
        val track = localAudioTrack
        if (track != null) {
            localAudioSender = pc.addTrack(track, listOf("wp-voice-stream"))
            currentTargetBitrateBps = 40_000
            applyAudioSenderBitrate(currentTargetBitrateBps)
        }
        peerConnection = pc
        return true
    }

    private fun scheduleOfferRetryWatchdog(targetClientId: String, sessionId: String) {
        offerTimeoutJob?.cancel()
        offerTimeoutJob = scope.launch {
            delay(6_500L)
            if (!voiceEnabled || activeSessionId != sessionId || hasRemoteDescription) return@launch
            if (offerRetryCount >= 3) {
                closePeerConnectionOnly()
                voiceStatus = VoiceStatus.ERROR
                statusMessage = "Voice couldn't connect — tap Retry"
                return@launch
            }
            val remote = latestPeers.firstOrNull { it.id == targetClientId && it.voiceActive }
                ?: latestPeers.firstOrNull { it.id == targetClientId }
                ?: return@launch
            offerRetryCount++
            onSendVoiceActive(true, true)
            closePeerConnectionOnly()
            sendOfferTo(remote)
        }
    }

    private fun scheduleIceCheckingTimeout(targetClientId: String, sessionId: String) {
        iceCheckingTimeoutJob?.cancel()
        iceCheckingTimeoutJob = scope.launch {
            delay(14_000L)
            if (!voiceEnabled || activeSessionId != sessionId) return@launch
            if (voiceStatus == VoiceStatus.CONNECTED) return@launch
            scheduleReconnect(targetClientId, sessionId, immediate = true)
        }
    }

    private fun scheduleReconnect(
        targetClientId: String,
        sessionId: String,
        immediate: Boolean = false,
    ) {
        if (iceReconnectJob?.isActive == true) return
        if (iceReconnectCount >= 4) {
            closePeerConnectionOnly()
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Voice network dropped — tap Retry"
            return
        }
        val attempt = ++iceReconnectCount
        if (attempt >= 2) {
            // Force fresh ephemeral Cloudflare TURN credentials after repeated ICE failures.
            CloudflareTurnProvider.invalidateCache()
        }
        val isPrimaryCaller = myClientId < targetClientId
        val baseBackoffMs = when {
            immediate && attempt == 1 -> 1_200L
            attempt == 1 -> 2_800L
            attempt == 2 -> 4_500L
            attempt == 3 -> 6_500L
            else -> 8_500L
        }
        // Let the primary caller (smaller clientId) re-offer first; answerer waits slightly longer
        // so both sides don't collide, but answerer STILL recovers if caller stalled.
        val backoffMs = if (isPrimaryCaller) baseBackoffMs else baseBackoffMs + 2_200L
        iceReconnectJob = scope.launch {
            delay(backoffMs)
            if (!voiceEnabled || activeSessionId != sessionId) return@launch
            if (voiceStatus == VoiceStatus.CONNECTED) return@launch
            val remote = latestPeers.firstOrNull { it.id == targetClientId && it.voiceActive }
                ?: latestPeers.firstOrNull { it.id == targetClientId }
            if (remote != null) {
                closePeerConnectionOnly()
                sendOfferTo(remote)
            }
        }
    }

    private fun flushOutgoingIce(targetClientId: String, sessionId: String) {
        iceFlushJob?.cancel(); iceFlushJob = null
        if (!localSdpSent || outgoingIceBuffer.isEmpty() || !voiceEnabled || activeSessionId != sessionId) return
        while (outgoingIceBuffer.isNotEmpty()) {
            val count = minOf(40, outgoingIceBuffer.size)
            val batch = ArrayList<String>(count)
            for (i in 0 until count) {
                batch.add(outgoingIceBuffer[i])
            }
            outgoingIceBuffer.subList(0, count).clear()
            onSendSignal(targetClientId, sessionId, "ice_batch", "", batch)
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun findBluetoothInputDevice(): AudioDeviceInfo? {
        if (!hasBluetoothConnectPermission()) return null
        return try {
            val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                    ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            } else {
                inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasBluetoothMicCapableHeadset(): Boolean {
        val connected = if (!hasBluetoothConnectPermission()) {
            false
        } else if (findBluetoothInputDevice() != null) {
            true
        } else {
            val hasCommBt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    audioManager.availableCommunicationDevices.any { info ->
                        info.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    }
                } catch (_: Throwable) {
                    false
                }
            } else {
                false
            }
            if (hasCommBt) {
                true
            } else {
                try {
                    audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { info ->
                        info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    }
                } catch (_: Throwable) {
                    false
                }
            }
        }
        if (bluetoothHeadsetConnected != connected) {
            bluetoothHeadsetConnected = connected
        }
        return connected
    }

    private fun hasBluetoothAudioOutputDevice(): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return try {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { info ->
                info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasWiredOrUsbAudioOutputDevice(): Boolean {
        return try {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { info ->
                info.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    info.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    info.type == AudioDeviceInfo.TYPE_USB_DEVICE
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun applyPreferredInputDevice(device: AudioDeviceInfo?) {
        try {
            audioDeviceModule?.setPreferredInputDevice(device)
        } catch (_: Throwable) {
        }
    }

    private fun stopBluetoothScoIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audioManager.clearCommunicationDevice()
            } catch (_: Throwable) {
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                if (btScoStarted || audioManager.isBluetoothScoOn) {
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = false
                    @Suppress("DEPRECATION")
                    audioManager.stopBluetoothSco()
                }
            } catch (_: Throwable) {
            } finally {
                btScoStarted = false
                btScoRetryCount = 0
            }
        }
    }

    private fun configureAudioForVoiceCall(active: Boolean) {
        try {
            // Never hijack an active SIM or WhatsApp phone call.
            if (isExternalPhoneCallActive()) return
            if (active && activeMicProfile == MicCaptureProfile.COMM_MODE) {
                // WhatsApp-style VoIP + Bluetooth SCO/BLE mode (works even when phone built-in mic is broken).
                if (audioManager.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                }
                val btInput = findBluetoothInputDevice()
                val hasBt = btInput != null || hasBluetoothMicCapableHeadset() || hasBluetoothAudioOutputDevice()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val commDevices = try {
                        audioManager.availableCommunicationDevices
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    val targetDevice = when {
                        hasBluetoothConnectPermission() -> {
                            commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        }
                        else -> {
                            commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                                ?: commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        }
                    }
                    if (targetDevice != null) {
                        try {
                            audioManager.setCommunicationDevice(targetDevice)
                        } catch (_: Throwable) {
                        }
                    }
                    applyPreferredInputDevice(if (hasBt) btInput else null)
                } else {
                    if (hasBt && audioManager.isBluetoothScoAvailableOffCall) {
                        @Suppress("DEPRECATION")
                        audioManager.isSpeakerphoneOn = false
                        if (!btScoStarted) {
                            try {
                                @Suppress("DEPRECATION")
                                audioManager.startBluetoothSco()
                                btScoStarted = true
                            } catch (_: Throwable) {
                            }
                        }
                        @Suppress("DEPRECATION")
                        audioManager.isBluetoothScoOn = true
                        applyPreferredInputDevice(btInput)
                    } else {
                        stopBluetoothScoIfNeeded()
                        @Suppress("DEPRECATION")
                        audioManager.isSpeakerphoneOn = !hasWiredOrUsbAudioOutputDevice()
                        applyPreferredInputDevice(null)
                    }
                }
                audioManager.isMicrophoneMute = false
                refreshDiagnosticsSnapshot()
                return
            }
            // Stay in MODE_NORMAL so Android keeps stereo speakers / Bluetooth A2DP
            // in original Hi-Fi music quality rather than switching to mono call audio.
            stopBluetoothScoIfNeeded()
            applyPreferredInputDevice(null)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
            if (active) {
                // Ensure media stream stays unmuted and active for mixed music + voice.
                audioManager.isMicrophoneMute = false
            }
        } catch (_: Throwable) {
        }
    }

    private fun closePeerConnectionOnly(preserveRemoteIceForSession: String? = null) {
        turnPrepJob?.cancel(); turnPrepJob = null
        iceReconnectJob?.cancel(); iceReconnectJob = null
        iceCheckingTimeoutJob?.cancel(); iceCheckingTimeoutJob = null
        iceFlushJob?.cancel(); iceFlushJob = null
        offerTimeoutJob?.cancel(); offerTimeoutJob = null
        answererWatchdogJob?.cancel(); answererWatchdogJob = null
        voiceLevelMonitorJob?.cancel(); voiceLevelMonitorJob = null
        remoteSpeaking = false
        remoteAudioLevel = 0f
        voicePingMs = null
        remoteAudioTrack = null
        localAudioSender = null
        audioRedNegotiated = false
        onMusicDuckChanged(1.0f)
        outgoingIceBuffer.clear()
        if (preserveRemoteIceForSession != null) {
            val keep = pendingRemoteIce[preserveRemoteIceForSession]
            pendingRemoteIce.clear()
            if (keep != null) {
                pendingRemoteIce[preserveRemoteIceForSession] = keep
            }
        } else {
            pendingRemoteIce.clear()
        }
        hasRemoteDescription = false
        localSdpSent = false
        activeTargetClientId = ""
        activeSessionId = ""
        val oldPc = peerConnection
        peerConnection = null
        if (oldPc != null) {
            try {
                webrtcDisposeExecutor.execute {
                    try {
                        oldPc.close()
                    } catch (_: Throwable) {
                    }
                    try {
                        oldPc.dispose()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseLocalAudioOnly() {
        val oldTrack = localAudioTrack
        localAudioTrack = null
        val oldSource = audioSource
        audioSource = null
        if (oldTrack != null || oldSource != null) {
            try {
                webrtcDisposeExecutor.execute {
                    try {
                        oldTrack?.dispose()
                    } catch (_: Throwable) {
                    }
                    try {
                        oldSource?.dispose()
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun destroy() {
        micFallbackJob?.cancel(); micFallbackJob = null
        micProfileFallbackInProgress = false
        if (voiceEnabled) {
            stopVoiceMode()
        } else {
            teardownAgoraEngineAsync()
            stopSystemCallbacks()
            closePeerConnectionOnly()
            releaseLocalAudioOnly()
            configureAudioForVoiceCall(false)
        }
        val oldFactory = factory
        factory = null
        val oldAdm = audioDeviceModule
        audioDeviceModule = null
        try {
            webrtcDisposeExecutor.execute {
                try {
                    oldFactory?.dispose()
                } catch (_: Throwable) {
                }
                try {
                    oldAdm?.release()
                } catch (_: Throwable) {
                }
            }
            webrtcDisposeExecutor.shutdown()
            agoraLifecycleExecutor.shutdown()
        } catch (_: Throwable) {
        }
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}
