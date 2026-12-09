package com.watchparty.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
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

/**
 * Full-duplex WebRTC P2P voice chat manager with software Acoustic Echo Cancellation (AEC3),
 * Noise Suppression (NS), Hi-Fi MODE_NORMAL/USAGE_MEDIA audio mixing (keeps music stereo),
 * glare-free deterministic offer/answer negotiation + answerer fallback watchdog over Firestore,
 * and STUN + TURN relay fallback for carrier 5G CGNAT networks.
 */
class VoiceCallManager(
    context: Context,
    private val myClientId: String,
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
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
    private var offerRetryCount = 0
    private var iceReconnectCount = 0

    private var lastSignalPeerId: String = ""
    private var lastSignalAtElapsedMs: Long = 0L
    private val confirmedRemoteVoicePeers = HashSet<String>()

    private val outgoingIceBuffer = ArrayList<String>()
    private val pendingRemoteIce = HashMap<String, MutableList<IceCandidate>>()
    private val bufferedPreEnableSignals = ArrayList<Pair<Long, VoiceSignal>>()

    // Direct STUN (Google + Cloudflare) + OpenRelay public TURN fallback for 5G/4G symmetric CGNAT.
    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
        PeerConnection.IceServer.builder("stun:openrelay.metered.ca:80").createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
    )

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
        try {
            localAudioTrack?.setEnabled(!selfMuted)
        } catch (_: Throwable) {
        }
        return selfMuted
    }

    fun retryVoice() {
        if (voiceEnabled) {
            offerRetryCount = 0
            iceReconnectCount = 0
            closePeerConnectionOnly()
            onSendVoiceActive(true, true)
            val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
            val remoteOnVoice = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
            if (remoteOnVoice != null) {
                sendOfferTo(remoteOnVoice)
            } else {
                voiceStatus = VoiceStatus.WAITING_FRIEND
                statusMessage = if (remotePeer == null) {
                    "Mic ON · Friend ke aane ka wait…"
                } else {
                    "Mic ON · ${remoteVoiceName.ifBlank { "Friend" }} ke mic ka wait…"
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
            if (peerConnection != null || answererWatchdogJob?.isActive == true) {
                closePeerConnectionOnly()
            }
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = if (remotePeer == null) {
                "Mic ON · Friend ke aane ka wait…"
            } else {
                "Mic ON · ${remoteVoiceName} ke mic ka wait…"
            }
            return
        }

        if (activeTargetClientId == remoteOnVoice.id &&
            (peerConnection != null || answererWatchdogJob?.isActive == true)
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

    private fun startVoiceMode() {
        try {
            ensureFactoryAndLocalAudio()
        } catch (_: Throwable) {
            voiceEnabled = false
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Mic start nahi ho paya"
            return
        }

        voiceEnabled = true
        selfMuted = false
        offerRetryCount = 0
        iceReconnectCount = 0
        try {
            localAudioTrack?.setEnabled(true)
        } catch (_: Throwable) {
        }
        VoiceForegroundService.start(appCtx)
        onVoiceCallModeChanged(true)
        configureAudioForVoiceCall(true)
        onSendVoiceActive(true, false)

        val now = System.currentTimeMillis()
        val pendingBuffered = bufferedPreEnableSignals
            .filter { now - it.first <= 15_000L }
            .map { it.second }
        bufferedPreEnableSignals.clear()

        val remotePeer = latestPeers.firstOrNull { it.id != myClientId }
        val remoteOnVoice = latestPeers.firstOrNull { it.id != myClientId && it.voiceActive }
        if (remoteOnVoice != null) {
            startNegotiationWith(remoteOnVoice)
        } else {
            voiceStatus = VoiceStatus.WAITING_FRIEND
            statusMessage = if (remotePeer == null) {
                "Mic ON · Friend ke aane ka wait…"
            } else {
                "Mic ON · ${remoteVoiceName.ifBlank { "Friend" }} ke mic ka wait…"
            }
        }

        // Replay any offer/ICE that arrived milliseconds before mic finished enabling.
        pendingBuffered.forEach { sig -> onIncomingSignal(sig) }
    }

    private fun stopVoiceMode() {
        voiceEnabled = false
        selfMuted = false
        offerRetryCount = 0
        iceReconnectCount = 0
        voiceStatus = VoiceStatus.OFF
        statusMessage = ""
        confirmedRemoteVoicePeers.clear()
        bufferedPreEnableSignals.clear()
        closePeerConnectionOnly()
        releaseLocalAudioOnly()
        VoiceForegroundService.stop(appCtx)
        onSendVoiceActive(false, false)
        onClearSignals()
        configureAudioForVoiceCall(false)
        onVoiceCallModeChanged(false)
    }

    private fun ensureFactoryAndLocalAudio() {
        ensureWebRtcInit(appCtx)
        if (factory == null) {
            // Keep music in original Hi-Fi stereo (A2DP / stereo speakers) instead of
            // Android's narrowband telephony/SCO voice-call mode:
            // - Output voice on USAGE_MEDIA so Android never downgrades or ducks ExoPlayer
            // - Capture mic with VOICE_RECOGNITION and run WebRTC's native software AEC3/NS/AGC
            val adm = JavaAudioDeviceModule.builder(appCtx)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                        Log.w(TAG, "AudioRecord init error: $errorMessage")
                    }

                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                        errorMessage: String?,
                    ) {
                        Log.w(TAG, "AudioRecord start error ($errorCode): $errorMessage")
                    }

                    override fun onWebRtcAudioRecordError(errorMessage: String?) {
                        Log.w(TAG, "AudioRecord error: $errorMessage")
                    }
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                        Log.w(TAG, "AudioTrack init error: $errorMessage")
                    }

                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                        errorMessage: String?,
                    ) {
                        Log.w(TAG, "AudioTrack start error ($errorCode): $errorMessage")
                    }

                    override fun onWebRtcAudioTrackError(errorMessage: String?) {
                        Log.w(TAG, "AudioTrack error: $errorMessage")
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
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            audioSource = pcf.createAudioSource(constraints)
        }
        if (localAudioTrack == null) {
            localAudioTrack = pcf.createAudioTrack("wp-voice-track", audioSource).apply {
                setEnabled(!selfMuted)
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
            statusMessage = "${remoteVoiceName} se connect ho raha hai…"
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
        val sessionId = "v-${System.currentTimeMillis()}-${myClientId.take(6)}"
        if (!createPeerConnection(remotePeer.id, sessionId)) {
            voiceStatus = VoiceStatus.ERROR
            statusMessage = "Voice connection error"
            return
        }

        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "${remoteVoiceName} se connect ho raha hai…"

        val pc = peerConnection ?: return
        val sdpConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                val offerDesc = sdp ?: return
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
                                        statusMessage = "Voice offer setup fail hua"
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
        if (!createPeerConnection(signal.senderClientId, signal.sessionId)) return
        val pc = peerConnection ?: return
        val expectedSession = signal.sessionId
        voiceStatus = VoiceStatus.CONNECTING
        statusMessage = "${remoteVoiceName} se connect ho raha hai…"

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
                                val answerDesc = sdp ?: return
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
                                                        statusMessage = "Voice answer setup fail hua"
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
                                        statusMessage = "Voice answer create fail hua"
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
                        statusMessage = "Voice offer apply nahi ho paya"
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
                        statusMessage = "Voice answer apply nahi ho paya"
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

    private fun createPeerConnection(targetClientId: String, sessionId: String): Boolean {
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
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }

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
                            statusMessage = "Voice Live · $remoteVoiceName"
                        }
                        PeerConnection.IceConnectionState.CHECKING -> {
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "${remoteVoiceName} se connect ho raha hai…"
                            scheduleIceCheckingTimeout(targetClientId, sessionId)
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "Voice reconnect ho raha hai…"
                            scheduleReconnect(targetClientId, sessionId, immediate = false)
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            voiceStatus = VoiceStatus.CONNECTING
                            statusMessage = "Voice reconnect ho raha hai…"
                            scheduleReconnect(targetClientId, sessionId, immediate = true)
                        }
                        PeerConnection.IceConnectionState.CLOSED -> {
                            if (voiceEnabled && activeSessionId == sessionId) {
                                voiceStatus = VoiceStatus.WAITING_FRIEND
                            }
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
                            delay(250L)
                            flushOutgoingIce(targetClientId, sessionId)
                        }
                    }
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                stream?.audioTracks?.forEach { track ->
                    try {
                        track.setEnabled(true)
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dataChannel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                val track = receiver?.track() as? AudioTrack
                try {
                    track?.setEnabled(true)
                } catch (_: Throwable) {
                }
            }
        }) ?: return false

        val track = localAudioTrack
        if (track != null) {
            pc.addTrack(track, listOf("wp-voice-stream"))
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
                statusMessage = "Voice connect nahi ho paya — Retry dabao"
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
            statusMessage = "Voice network drop hua — Retry dabao"
            return
        }
        val attempt = ++iceReconnectCount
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

    private fun configureAudioForVoiceCall(active: Boolean) {
        try {
            // Stay in MODE_NORMAL so Android keeps stereo speakers / Bluetooth A2DP
            // in original Hi-Fi music quality rather than switching to mono call audio.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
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
        iceReconnectJob?.cancel(); iceReconnectJob = null
        iceCheckingTimeoutJob?.cancel(); iceCheckingTimeoutJob = null
        iceFlushJob?.cancel(); iceFlushJob = null
        offerTimeoutJob?.cancel(); offerTimeoutJob = null
        answererWatchdogJob?.cancel(); answererWatchdogJob = null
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
        try {
            peerConnection?.close()
            peerConnection?.dispose()
        } catch (_: Throwable) {
        }
        peerConnection = null
    }

    private fun releaseLocalAudioOnly() {
        try {
            localAudioTrack?.dispose()
        } catch (_: Throwable) {
        }
        localAudioTrack = null
        try {
            audioSource?.dispose()
        } catch (_: Throwable) {
        }
        audioSource = null
    }

    fun destroy() {
        if (voiceEnabled) {
            stopVoiceMode()
        } else {
            closePeerConnectionOnly()
            releaseLocalAudioOnly()
            configureAudioForVoiceCall(false)
        }
        try {
            factory?.dispose()
        } catch (_: Throwable) {
        }
        factory = null
        try {
            audioDeviceModule?.release()
        } catch (_: Throwable) {
        }
        audioDeviceModule = null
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
