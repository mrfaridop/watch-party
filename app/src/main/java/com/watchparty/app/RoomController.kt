package com.watchparty.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.watchparty.app.core.dj.AdaptiveMixPlan
import com.watchparty.app.core.dj.QueueAdvance
import com.watchparty.app.core.dj.SmartMixPlanner
import com.watchparty.app.core.voice.AgoraDataPacket
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Holds the active room's ExoPlayer, pre-warmed YouTube Browse WebView, MediaSession bridge,
 * and 2-phone playback sync state across Home <-> Room <-> PiP <-> Background transitions.
 */
class RoomPlaybackController(
    context: Context,
    val vm: MainViewModel,
    val roomCode: String,
    var myDisplayName: String,
) {
    internal val appContext: Context = context.applicationContext
    val player = ExoYoutubePlayer(context)
    val browseHolder = BrowseWebHolder(context)
    val voiceManager = VoiceCallManager(
        context = appContext,
        myClientId = vm.clientId,
        roomCode = roomCode,
        onSendVoiceActive = { active, force -> vm.setVoiceActive(active, force) },
        onVoiceCallModeChanged = { active -> player.setVoiceCallMode(active) },
        onMusicDuckChanged = { factor -> player.setVoiceDuckFactor(factor) },
        onDataStreamMessage = { raw -> vm.handleIncomingAgoraData(raw) },
    )
    private var lastDjPosSentAtMs = 0L
    private var lastDjPosSentPct = -1
    private var lastDjStyleSent = -1
    private val lastRemoteDjSeqByPeer = HashMap<String, Long>()
    private var remoteHighlightAnchor = ""
    private var remoteHighlightBy = ""
    private var remoteHighlightMode = false
    private var remoteHighlightNext = ""
    private var remoteHighlightCueMs: Long? = null
    private var remoteAdaptivePlan: AdaptiveMixPlan? = null
    private var localAdaptiveKey = ""
    private var localAdaptivePlan: AdaptiveMixPlan? = null

    internal fun plannedMix(anchor: String, next: String?, durationMs: Long, overlapMs: Long): AdaptiveMixPlan? {
        if (!highlightMixEnabled || next.isNullOrBlank() || overlapMs < 1000L) return null
        val cue = player.preparedHighlightQueueCue(next) ?: return null
        val key = "$anchor:$next:$cue:$durationMs:$overlapMs:$djMixStyle:$djBeatmatchEnabled"
        if (key != localAdaptiveKey) {
            localAdaptiveKey = key
            localAdaptivePlan = player.adaptiveQueuePlan(next, durationMs, overlapMs, djMixStyle)
        }
        return localAdaptivePlan
    }

    internal fun nearAlignedTransition(anchor: String): Boolean {
        val plan = localAdaptivePlan ?: return false
        return highlightMixEnabled && localAdaptiveKey.startsWith("$anchor:") && plan.aligned &&
            (plan.outgoingStartMs / 1000.0 - progress.position) in -0.5..1.5
    }

    internal fun remoteMixFor(anchor: String, next: String, cueSeconds: Double, sender: String): AdaptiveMixPlan? =
        remoteAdaptivePlan?.takeIf {
            remoteHighlightMode && remoteHighlightAnchor == anchor && remoteHighlightBy == sender &&
                remoteHighlightNext == next && kotlin.math.abs((remoteHighlightCueMs ?: -1L) - cueSeconds * 1000.0) <= 50.0
        }

    private var lastHighlightModeKey = ""
    private var lastHighlightModeSentAtMs = 0L
    private var lastHighlightModeRepeats = 0
    private var lastHighlightCueKey = ""
    private var lastHighlightCueSentAtMs = 0L
    private val hotCuesByVideoId = HashMap<String, LongArray>()
    private val fastDataSender: (String) -> Boolean = { json -> voiceManager.sendDataStreamMessage(json) }

    init {
        vm.attachFastDataBridge(
            roomCode = roomCode,
            sender = fastDataSender,
            pingMsProvider = { voiceManager.voicePingMs ?: 60 },
        )
        vm.onRemoteDjPacket = { pkt -> handleRemoteDjPacket(pkt) }
        vm.onRemoteVoiceQualityPacket = { mode -> voiceManager.applyRemoteVoiceQualityMode(mode) }
    }
    internal val progress = PlayerProgressState()

    var loadAt by mutableLongStateOf(0L)
    var suppressUntil by mutableLongStateOf(0L)
    var playerStatus by mutableStateOf("")
    var showReplay by mutableStateOf(false)
    var paused by mutableStateOf(true)
    var buffering by mutableStateOf(false)
    var muted by mutableStateOf(false)
    var musicVolume by mutableFloatStateOf(1.0f)
    var userAdjustingVolume by mutableStateOf(false)
    private var lastNonZeroVolume = 1.0f
    var isFullscreen by mutableStateOf(false)

    internal val floatingReactions = mutableStateListOf<FloatingReaction>()
    var lastT by mutableDoubleStateOf(0.0)
    var lastPaused by mutableStateOf(true)
    var refT by mutableDoubleStateOf(0.0)
    var refAt by mutableLongStateOf(0L)
    var refPlaying by mutableStateOf(false)
    var intendedPlaying by mutableStateOf(false)
    var pendingSince by mutableLongStateOf(0L)
    var loadedVideoId by mutableStateOf("")
    var leaderId by mutableStateOf("")
    var lastLeaderSeenAt by mutableLongStateOf(0L)

    var tab by mutableIntStateOf(1) // 0 = Browse, 1 = Party
    var unreadChatCount by mutableIntStateOf(0)
    internal val seenChatMessageIds = HashSet<String>()
    var availableQualities by mutableStateOf<List<Int>>(emptyList())
    var selectedQuality by mutableIntStateOf(0) // 0 = Auto (ABR)
    var activeQuality by mutableIntStateOf(0)   // Actual live height playing (e.g. 480, 720)
    var selectedAudioQuality by mutableIntStateOf(AudioQualityPreset.AUTO)
    var activeAudioKbps by mutableIntStateOf(0)
    var activeAudioCodec by mutableStateOf("")
    var audioSwitchAvailable by mutableStateOf(true)
    var zoomFill by mutableStateOf(true)
    var captionsAvailable by mutableStateOf(false)
    var captionsEnabled by mutableStateOf(false)
    var playbackSpeed by mutableFloatStateOf(1.0f)
    var tempBoost2x by mutableStateOf(false)
    var videoAspectNum by mutableIntStateOf(16)
    var videoAspectDen by mutableIntStateOf(9)
    var microSyncActive by mutableStateOf(false)
    var crossfadeMode by mutableIntStateOf(AppSettingsStore.getCrossfadeMode(appContext))
    var crossfadeSeconds by mutableIntStateOf(AppSettingsStore.getCrossfadeSeconds(appContext))
    var djMixStyle by mutableIntStateOf(AppSettingsStore.getDjMixStyle(appContext))
    var djBeatmatchEnabled by mutableStateOf(AppSettingsStore.getDjBeatmatchEnabled(appContext))
    var djSmartSkipEnabled by mutableStateOf(AppSettingsStore.getDjSmartSkipEnabled(appContext))
    var djBrakeEnabled by mutableStateOf(AppSettingsStore.getDjBrakeEnabled(appContext))
    var volumeNormalizationEnabled by mutableStateOf(AppSettingsStore.getVolumeNormalizationEnabled(appContext))
    var crossfadeActive by mutableStateOf(false)
    var highlightMixEnabled by mutableStateOf(false)
    var manualMixActive by mutableStateOf(false)
    var manualDeckBReady by mutableStateOf(false)
    var manualDeckBPlaying by mutableStateOf(false)
    var manualGliding by mutableStateOf(false)
    var manualCuePending by mutableStateOf(false)
    var manualDeckBFailed by mutableStateOf(false)
    var manualMixPos by mutableFloatStateOf(0f)
    internal var crossfadeTriggeredForVideoId = ""
    /** Cached last-vocal timestamp (ms) from synced lyrics for smart outro blending past trailers/credits. */
    @Volatile var currentTrackLastLyricMs: Long = -1L
    @Volatile var currentTrackLyricsForVideoId: String = ""
    @Volatile var introSkipAppliedForVideoId: String = ""
    var autoVoiceAttempted = false
    var endedAtEndWaitingLeader = false
    var awaitingInitialBuffer = false

    fun nowMs(): Long = SystemClock.elapsedRealtime()

    fun setVolumeNormalization(enabled: Boolean) {
        if (volumeNormalizationEnabled == enabled) return
        volumeNormalizationEnabled = enabled
        AppSettingsStore.setVolumeNormalizationEnabled(appContext, enabled)
        player.setVolumeNormalizationEnabled(enabled)
        sendCurrentAudioPrefs()
    }

    fun setAutoDuckPref(enabled: Boolean) {
        if (voiceManager.autoDuckEnabled == enabled) return
        voiceManager.setAutoDuck(enabled)
        sendCurrentAudioPrefs()
    }

    fun setBluetoothMicPref(enabled: Boolean) {
        if (voiceManager.bluetoothMicEnabled == enabled) return
        voiceManager.setBluetoothMic(enabled)
        sendCurrentAudioPrefs()
    }

    private fun sendCurrentAudioPrefs() {
        vm.sendAudioPrefs(
            autoDuck = voiceManager.autoDuckEnabled,
            volumeNorm = volumeNormalizationEnabled,
            bluetoothMic = voiceManager.bluetoothMicEnabled,
        )
    }

    fun applySyncedAudioPrefs(autoDuck: Boolean, volumeNorm: Boolean, bluetoothMic: Boolean) {
        if (voiceManager.autoDuckEnabled != autoDuck) {
            voiceManager.setAutoDuck(autoDuck)
        }
        if (volumeNormalizationEnabled != volumeNorm) {
            volumeNormalizationEnabled = volumeNorm
            AppSettingsStore.setVolumeNormalizationEnabled(appContext, volumeNorm)
            player.setVolumeNormalizationEnabled(volumeNorm)
        }
        if (voiceManager.bluetoothMicEnabled != bluetoothMic) {
            voiceManager.setBluetoothMic(bluetoothMic)
        }
    }

    fun setCrossfadeModePref(mode: Int) {
        val clamped = CrossfadeMode.coerce(mode)
        crossfadeMode = clamped
        AppSettingsStore.setCrossfadeMode(appContext, clamped)
        vm.sendCrossfade(clamped, crossfadeSeconds, djMixStyle)
    }

    fun setCrossfadeSecondsPref(seconds: Int) {
        val clamped = CrossfadeMode.clampSeconds(seconds)
        crossfadeSeconds = clamped
    }

    fun setDjMixStylePref(style: Int) {
        val clamped = DjMixStyle.coerce(style)
        djMixStyle = clamped
        AppSettingsStore.setDjMixStyle(appContext, clamped)
        player.setDjMixStyle(clamped)
        vm.sendCrossfade(crossfadeMode, crossfadeSeconds, clamped)
    }

    fun setDjBeatmatchPref(enabled: Boolean) {
        djBeatmatchEnabled = enabled
        AppSettingsStore.setDjBeatmatchEnabled(appContext, enabled)
        player.setDjBeatmatchEnabled(enabled)
    }

    fun setDjSmartSkipPref(enabled: Boolean) {
        djSmartSkipEnabled = enabled
        AppSettingsStore.setDjSmartSkipEnabled(appContext, enabled)
        player.setDjSmartSkipEnabled(enabled)
    }

    fun setDjBrakePref(enabled: Boolean) {
        djBrakeEnabled = enabled
        AppSettingsStore.setDjBrakeEnabled(appContext, enabled)
        player.setDjBrakeEnabled(enabled)
    }

    fun prepareManualDeckB(nextVideoId: String) {
        if (nextVideoId.isBlank()) return
        player.prepareManualDeckB(nextVideoId, isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value)
        vm.sendDjPacketFast("prep", nextVideoId, djMixStyle)
    }

    fun retryManualDeckB(nextVideoId: String) {
        if (nextVideoId.isBlank()) return
        player.retryManualDeckB(nextVideoId, isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value)
        vm.sendDjPacketFast("retry", nextVideoId, djMixStyle)
    }

    fun setManualMixPosition(pos: Float, nextVideoId: String) {
        player.setManualMixPosition(
            rawPos = pos,
            nextVideoId = nextVideoId,
            isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value,
        )
        emitDjPosFast(pos, nextVideoId, gliding = false)
    }

    fun emitDjPosFast(pos: Float, nextVideoId: String, gliding: Boolean) {
        if (nextVideoId.isBlank() || !voiceManager.canSendDataStream()) return
        val pct = (pos.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
        val now = nowMs()
        val atEdge = pct <= 1 || pct >= 90
        val styleChanged = djMixStyle != lastDjStyleSent
        if (!atEdge && !styleChanged) {
            if (pct == lastDjPosSentPct && now - lastDjPosSentAtMs < 250L) return
            if (now - lastDjPosSentAtMs < 40L) return
        }
        lastDjPosSentAtMs = now
        lastDjPosSentPct = pct
        lastDjStyleSent = djMixStyle
        vm.sendDjPacketFast(
            op = "pos",
            videoId = nextVideoId,
            style = djMixStyle,
            pos = pos,
            gliding = gliding,
        )
    }

    fun finishManualMix(nextVideoId: String) {
        player.finishManualMixIfReady(nextVideoId)
    }

    fun forceDropManualMix(nextVideoId: String) {
        if (nextVideoId.isBlank()) return
        val immediateDrop = manualMixActive && manualMixPos >= 0.85f && manualDeckBReady
        if (!immediateDrop) {
            vm.sendDjPacketFast("prep", nextVideoId, djMixStyle, gliding = true)
        }
        player.forceDropManualMix(
            nextVideoId = nextVideoId,
            isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value,
        )
    }

    fun restartManualDeckB() {
        player.restartManualDeckB()
        val targetVid = vm.videoQueue.value.firstOrNull().orEmpty()
        vm.sendDjPacketFast("restart", targetVid, djMixStyle)
    }

    fun readDeckATimeMs(): Pair<Long, Long> = player.readDeckATimeMs()

    fun readDeckBTimeMs(): Pair<Long, Long> = player.readDeckBTimeMs()

    fun readDeckBVideoId(): String = player.readStandbyVideoId()

    fun readDeckAVideoId(): String = player.readDeckAVideoId()

    fun isDeckAPlaying(): Boolean = player.isDeckAPlaying()

    fun readLiveMeters(): Pair<Float, Float> = player.readLiveMeters()

    fun getDjDeckControls(deck: Int): ExoYoutubePlayer.DjDeckControls = player.getDjDeckControls(deck)

    fun setDjDeckFader(deck: Int, value: Float) = player.setDjDeckFader(deck, value)

    fun setDjDeckEq(deck: Int, band: Int, db: Float) = player.setDjDeckEq(deck, band, db)

    fun setDjDeckFilter(deck: Int, value: Float) = player.setDjDeckFilter(deck, value)

    fun toggleDjDeckEcho(deck: Int) = player.toggleDjDeckEcho(deck)

    fun toggleDjDeckReverb(deck: Int) = player.toggleDjDeckReverb(deck)

    fun setDjDeckTempo(deck: Int, tempo: Float) = player.setDjDeckTempo(deck, tempo)

    fun matchDeckBBpmToA(): Float = player.matchDeckBBpmToA()

    fun triggerDjBassSwap() = player.triggerDjBassSwap()

    fun triggerDjBrakeStop() {
        player.triggerDjBrakeStop {
            val pos = progress.position
            doPause(pos)
            vm.sendPause(pos)
        }
    }

    fun toggleDjDeckLoop(deck: Int, beats: Int, bpmHint: Int) = player.toggleDjDeckLoop(deck, beats, bpmHint)

    fun nudgeDeckPosition(deck: Int, deltaMs: Long) {
        if (deck == 0) {
            val dur = if (progress.duration > 0.0) progress.duration else Double.MAX_VALUE
            val target = (progress.position + deltaMs / 1000.0).coerceIn(0.0, dur)
            seekTo(target)
        } else {
            player.nudgeDeckPosition(1, deltaMs)
        }
    }

    fun resetDjDeckControls(deck: Int = -1) = player.resetDjDeckControls(deck)

    fun getHotCues(videoId: String): List<Long> {
        if (videoId.isBlank()) return listOf(-1L, -1L, -1L)
        val arr = hotCuesByVideoId[videoId] ?: return listOf(-1L, -1L, -1L)
        return arr.toList()
    }

    fun setHotCue(videoId: String, slot: Int, posMs: Long) {
        if (videoId.isBlank() || slot !in 0..2) return
        val arr = hotCuesByVideoId.getOrPut(videoId) { longArrayOf(-1L, -1L, -1L) }
        arr[slot] = posMs.coerceAtLeast(0L)
    }

    fun clearHotCue(videoId: String, slot: Int) {
        if (videoId.isBlank() || slot !in 0..2) return
        hotCuesByVideoId[videoId]?.set(slot, -1L)
    }

    fun readDeckBpms(): Pair<Int, Int> = player.readDeckBpms()

    fun readDeckACaptionUrl(): String? = player.readDeckACaptionUrl()

    fun readDeckBCaptionUrl(): String? = player.readDeckBCaptionUrl()

    fun seekDeckA(positionMs: Long) {
        seekTo((positionMs.coerceAtLeast(0L)) / 1000.0)
    }

    fun seekDeckB(positionMs: Long, nextVideoId: String, autoCue: Boolean = false) {
        val wasCue = player.isManualCueWanted()
        player.seekManualDeckB(
            positionMs = positionMs,
            videoId = nextVideoId,
            isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value,
            autoCue = autoCue,
        )
        if (autoCue && !wasCue && player.isManualCueWanted() && nextVideoId.isNotBlank()) {
            vm.sendDjPacketFast(
                op = "cue",
                videoId = nextVideoId,
                style = djMixStyle,
                cueOn = true,
            )
        }
    }

    fun toggleManualDeckBCue(nextVideoId: String) {
        if (nextVideoId.isBlank()) return
        player.toggleManualDeckBCue(
            videoId = nextVideoId,
            isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value,
        )
        vm.sendDjPacketFast(
            op = "cue",
            videoId = nextVideoId,
            style = djMixStyle,
            cueOn = player.isManualCueWanted(),
        )
    }

    fun startManualMixAutoGlide(nextVideoId: String, durationSec: Double) {
        if (nextVideoId.isBlank()) return
        vm.sendDjPacketFast("prep", nextVideoId, djMixStyle, gliding = true)
        player.startManualMixAutoGlide(
            nextVideoId = nextVideoId,
            durationSec = durationSec.coerceIn(1.5, 12.0),
            isSpotifyTrack = nextVideoId in vm.spotifyVideoIds.value,
        )
    }

    fun cancelManualMixGlide() {
        player.cancelManualMixGlide()
        val targetVid = vm.videoQueue.value.firstOrNull().orEmpty()
        vm.sendDjPacketFast("cancel", targetVid, djMixStyle)
    }

    fun resetManualMix() {
        player.resetManualMix(keepStandby = true)
        val targetVid = vm.videoQueue.value.firstOrNull().orEmpty()
        vm.sendDjPacketFast("reset", targetVid, djMixStyle)
    }

    internal fun hasRemoteHighlightMode(anchorId: String): Boolean =
        remoteHighlightMode && anchorId.isNotBlank() && remoteHighlightAnchor == anchorId &&
            (leaderId.isBlank() || leaderId == remoteHighlightBy)

    internal fun remoteHighlightCue(anchorId: String, nextId: String?): Long? =
        remoteHighlightCueMs?.takeIf { hasRemoteHighlightMode(anchorId) && remoteHighlightNext == nextId }

    /** Leader repeats small cue packets for late joins or a missed DataStream message. */
    internal fun announceHighlightMode(anchorId: String) {
        if (anchorId.isBlank() || !voiceManager.canSendDataStream()) return
        val enabled = highlightMixEnabled
        if (!enabled && lastHighlightModeKey.isBlank()) return
        val key = "$anchorId:$enabled"
        val now = nowMs()
        if (key != lastHighlightModeKey) {
            lastHighlightModeKey = key
            lastHighlightModeRepeats = 0
        } else if ((!enabled && lastHighlightModeRepeats >= 3) || now - lastHighlightModeSentAtMs < 5_000L) return
        lastHighlightModeSentAtMs = now
        if (vm.sendDjPacketFast("highlight", "", djMixStyle, cueOn = enabled, anchorVideoId = anchorId)) {
            lastHighlightModeRepeats++
        }
    }

    internal fun announceHighlightCue(anchorId: String, nextId: String, plan: AdaptiveMixPlan? = null) {
        if (!highlightMixEnabled || !voiceManager.canSendDataStream()) return
        val cue = player.preparedHighlightQueueCue(nextId) ?: return
        val key = "$anchorId:$nextId:$cue:$plan"
        val now = nowMs()
        if (key == lastHighlightCueKey && now - lastHighlightCueSentAtMs < 2_500L) return
        lastHighlightCueKey = key
        lastHighlightCueSentAtMs = now
        vm.sendDjPacketFast("queuecue", nextId, plan?.style ?: djMixStyle, anchorVideoId = anchorId, queueCueMs = cue,
            mixDurationMs = plan?.durationMs, mixSpeedBasis = plan?.let { (it.speed * 10_000).toInt() },
            mixStartMs = plan?.outgoingStartMs, mixAligned = plan?.aligned ?: false)
    }

    fun handleRemoteDjPacket(pkt: AgoraDataPacket.Dj) {
        if (pkt.by == vm.clientId) return
        val prevSeq = lastRemoteDjSeqByPeer[pkt.by] ?: 0L
        if (pkt.seq <= prevSeq) return
        lastRemoteDjSeqByPeer[pkt.by] = pkt.seq
        val vid = pkt.videoId.ifBlank { vm.videoQueue.value.firstOrNull().orEmpty() }
        val isSpotify = pkt.isSpotify || (vid.isNotBlank() && vid in vm.spotifyVideoIds.value)
        when (pkt.op) {
            "highlight", "queuecue" -> {
                val anchor = vm.currentVideoId.value
                if (pkt.anchorVideoId != anchor || anchor.isBlank() ||
                    (leaderId.isNotBlank() && leaderId != pkt.by)
                ) return
                if (pkt.op == "highlight") {
                    if (remoteHighlightAnchor != anchor || remoteHighlightBy != pkt.by || !pkt.cueOn) {
                        remoteHighlightCueMs = null
                        remoteAdaptivePlan = null
                        remoteHighlightNext = ""
                    }
                    remoteHighlightAnchor = anchor
                    remoteHighlightBy = pkt.by
                    remoteHighlightMode = pkt.cueOn
                    return
                }
                val expectedNext = vm.videoQueue.value.firstOrNull { it.isNotBlank() && it != anchor }
                val cue = pkt.queueCueMs ?: return
                if (!SmartMixPlanner.matchesSharedCue(anchor, expectedNext, pkt.anchorVideoId, pkt.videoId, cue)) return
                remoteHighlightAnchor = anchor
                remoteHighlightBy = pkt.by
                remoteHighlightMode = true
                remoteHighlightNext = vid
                remoteHighlightCueMs = cue
                remoteAdaptivePlan = if (pkt.mixDurationMs != null && pkt.mixSpeedBasis != null && pkt.mixStartMs != null) {
                    AdaptiveMixPlan(pkt.mixDurationMs, pkt.mixSpeedBasis / 10_000f, pkt.style, pkt.mixStartMs, pkt.mixAligned).takeIf { it.valid() }
                } else null
                if (!manualMixActive && !manualGliding && !manualDeckBPlaying && !manualCuePending) {
                    player.prebufferNext(vid, isSpotify, highlightPreload = true)
                    player.prepareHighlightQueueCue(vid, sharedCueMs = cue)
                }
            }
            "prep" -> if (vid.isNotBlank()) player.applyRemoteManualPrep(vid, isSpotify, pkt.style, pkt.gliding)
            "retry" -> if (vid.isNotBlank()) player.retryManualDeckB(vid, isSpotifyTrack = isSpotify)
            "cue" -> if (vid.isNotBlank()) player.applyRemoteManualCue(vid, isSpotify, pkt.cueOn, pkt.style)
            "restart" -> player.restartManualDeckB()
            "pos" -> if (vid.isNotBlank()) player.applyRemoteManualMixPosition(pkt.pos, vid, isSpotify, pkt.style, pkt.gliding)
            "cancel" -> player.applyRemoteManualCancelGlide()
            "reset" -> player.resetManualMix(keepStandby = true)
        }
    }

    fun commitCrossfadeSettings() {
        val mode = CrossfadeMode.coerce(crossfadeMode)
        val sec = CrossfadeMode.clampSeconds(crossfadeSeconds)
        val style = DjMixStyle.coerce(djMixStyle)
        AppSettingsStore.setCrossfadeMode(appContext, mode)
        AppSettingsStore.setCrossfadeSeconds(appContext, sec)
        AppSettingsStore.setDjMixStyle(appContext, style)
        player.setDjMixStyle(style)
        vm.sendCrossfade(mode, sec, style)
    }

    fun applySyncedCrossfade(mode: Int, seconds: Int, style: Int = djMixStyle) {
        val clampedMode = CrossfadeMode.coerce(mode)
        val clampedSec = CrossfadeMode.clampSeconds(seconds)
        val clampedStyle = DjMixStyle.coerce(style)
        if (crossfadeMode != clampedMode) {
            crossfadeMode = clampedMode
            AppSettingsStore.setCrossfadeMode(appContext, clampedMode)
        }
        if (crossfadeSeconds != clampedSec) {
            crossfadeSeconds = clampedSec
            AppSettingsStore.setCrossfadeSeconds(appContext, clampedSec)
        }
        if (djMixStyle != clampedStyle) {
            djMixStyle = clampedStyle
            AppSettingsStore.setDjMixStyle(appContext, clampedStyle)
            player.setDjMixStyle(clampedStyle)
        }
    }

    fun computeCrossfadeSeconds(isSpotifyTrack: Boolean, isManualSkip: Boolean = false): Double {
        val base = CrossfadeMode.computeEffectiveSeconds(
            mode = crossfadeMode,
            manualSeconds = crossfadeSeconds,
            trackDurationSec = progress.duration,
            isSpotifyTrack = isSpotifyTrack,
        )
        if (base <= 0.0) return 0.0
        return if (isManualSkip) base.coerceAtMost(3.0) else base
    }

    fun peerName(id: String): String =
        vm.peers.value.firstOrNull { it.id == id }?.name
            ?: if (id == vm.clientId) myDisplayName else "Friend"

    fun resetForLoad() {
        progress.reset()
        paused = true
        buffering = true
        intendedPlaying = false
        lastPaused = true
        lastT = 0.0
        refT = 0.0
        pendingSince = 0L
        refPlaying = false
        playerStatus = ""
        showReplay = false
        endedAtEndWaitingLeader = false
        awaitingInitialBuffer = true
        crossfadeTriggeredForVideoId = ""
        progress.userSeeking = false
        if (tempBoost2x) {
            tempBoost2x = false
            player.setPlaybackSpeed(playbackSpeed)
        }
        suppressUntil = nowMs() + 1500
        loadAt = nowMs()
    }

    fun doPlay(t: Double, advanceWhileLoading: Boolean = true) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = true
        paused = false
        showReplay = false
        endedAtEndWaitingLeader = false
        lastT = t
        lastPaused = false
        refT = t
        refAt = nowMs()
        refPlaying = true
        player.play(t, advanceWhileLoading)
    }

    fun doPause(t: Double) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = false
        paused = true
        showReplay = false
        lastT = t
        lastPaused = true
        refPlaying = false
        player.pause(t)
    }

    fun doSeek(t: Double) {
        suppressUntil = nowMs() + 1500
        lastT = t
        refT = t
        refAt = nowMs()
        showReplay = false
        endedAtEndWaitingLeader = false
        progress.beginPendingSeek(t)
        player.seek(t)
    }

    fun markVideoEnded() {
        suppressUntil = nowMs() + 1500
        pendingSince = 0L
        intendedPlaying = false
        paused = true
        lastPaused = true
        refPlaying = false
        showReplay = true
        endedAtEndWaitingLeader = false
        progress.userSeeking = false
        player.pauseAtEnd()
    }

    internal fun advanceQueue(crossfadeSec: Double, skipVerifiedIntro: Boolean = false, adaptivePlan: AdaptiveMixPlan? = null): QueueAdvance? {
        val next = vm.playNextFromQueue { id ->
            player.queueStartMs(id, highlightMixEnabled, skipVerifiedIntro)
        } ?: return null
        startLocalPlayback(next.videoId, crossfadeSec, next.startSeconds, adaptivePlan)
        return next
    }

    internal fun startLocalPlayback(videoId: String, crossfadeSec: Double? = null, startPosSec: Double = 0.0, adaptivePlan: AdaptiveMixPlan? = null) {
        val safeStart = startPosSec.coerceAtLeast(0.0)
        val startAtMs = (safeStart * 1000.0).toLong().coerceAtLeast(0L)
        val prevVid = loadedVideoId
        if (prevVid == videoId && player.isReady()) {
            leaderId = vm.clientId
            player.cancelCrossfade(snapToFull = true)
            doPlay(safeStart)
            return
        }
        val wasPlayingDifferent = !paused && prevVid.isNotBlank() && prevVid != videoId
        val effectiveCf = crossfadeSec ?: if (wasPlayingDifferent) {
            computeCrossfadeSeconds(
                isSpotifyTrack = prevVid in vm.spotifyVideoIds.value,
                isManualSkip = true,
            )
        } else {
            0.0
        }
        leaderId = vm.clientId
        loadedVideoId = videoId
        if (safeStart >= 3.0) introSkipAppliedForVideoId = videoId
        resetForLoad()
        if (effectiveCf >= 0.8) {
            player.loadWithCrossfade(videoId, effectiveCf, startAtMs = startAtMs, adaptivePlan = adaptivePlan)
        } else {
            player.load(videoId)
        }
        doPlay(safeStart, advanceWhileLoading = false)
    }

    fun skipBy(delta: Double) {
        if (vm.currentVideoId.value.isBlank()) return
        val maxT = if (progress.duration > 0) progress.duration else Double.MAX_VALUE
        val t = (progress.position + delta).coerceIn(0.0, maxT)
        leaderId = vm.clientId
        doSeek(t)
        vm.sendSeek(t)
    }

    fun seekTo(t: Double) {
        leaderId = vm.clientId
        doSeek(t)
        vm.sendSeek(t)
    }

    fun replay() {
        showReplay = false
        endedAtEndWaitingLeader = false
        progress.userSeeking = false
        leaderId = vm.clientId
        doPlay(0.0)
        vm.sendPlay(0.0)
    }

    fun togglePlay() {
        leaderId = vm.clientId
        val pos = progress.position
        if (paused) {
            doPlay(pos)
            vm.sendPlay(pos)
        } else {
            doPause(pos)
            vm.sendPause(pos)
        }
    }

    fun setLocalMusicVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        val snapped = when {
            clamped <= 0.02f -> 0f
            clamped >= 0.98f -> 1f
            else -> clamped
        }
        musicVolume = snapped
        if (snapped > 0.02f) lastNonZeroVolume = snapped
        muted = snapped <= 0.005f
        player.setMusicVolume(snapped)
        if (userAdjustingVolume) {
            vm.sendLiveMusicVolumeFast(snapped)
        }
    }

    fun commitMusicVolume() {
        userAdjustingVolume = false
        vm.sendMusicVolume(musicVolume)
    }

    fun applySyncedMusicVolume(volume: Float) {
        if (userAdjustingVolume) return
        val clamped = volume.coerceIn(0f, 1f)
        musicVolume = clamped
        if (clamped > 0.02f) lastNonZeroVolume = clamped
        muted = clamped <= 0.005f
        player.setMusicVolume(clamped)
    }

    fun toggleMute() {
        val target = if (muted || musicVolume <= 0.005f) {
            lastNonZeroVolume.coerceIn(0.2f, 1.0f)
        } else {
            lastNonZeroVolume = musicVolume
            0f
        }
        setLocalMusicVolume(target)
        vm.sendMusicVolume(target)
    }

    fun toggleCaptions() {
        captionsEnabled = player.toggleCaptions()
    }

    fun setSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.25f, 2.5f)
        if (!tempBoost2x) {
            refT = progress.position
            refAt = nowMs()
            suppressUntil = nowMs() + 1_200L
            player.setPlaybackSpeed(playbackSpeed)
        }
    }

    fun setTempSpeedBoost2x(boost: Boolean) {
        if (tempBoost2x == boost) return
        tempBoost2x = boost
        refT = progress.position
        refAt = nowMs()
        suppressUntil = nowMs() + 1_200L
        player.setPlaybackSpeed(if (boost) 2.0f else playbackSpeed)
    }

    fun handlePrev() {
        val wasPlaying = !paused && loadedVideoId.isNotBlank()
        val isSpotify = loadedVideoId in vm.spotifyVideoIds.value
        val cfSec = if (wasPlaying) computeCrossfadeSeconds(isSpotify, isManualSkip = true) else 0.0
        val prev = vm.playPreviousFromHistory()
        if (prev != null) {
            startLocalPlayback(prev, crossfadeSec = cfSec)
            vm.addVideoSystemMessage(prev, "Previous")
        }
    }

    fun handleNext() {
        val wasPlaying = !paused && loadedVideoId.isNotBlank()
        val isSpotify = loadedVideoId in vm.spotifyVideoIds.value
        val cfSec = if (wasPlaying) computeCrossfadeSeconds(isSpotify, isManualSkip = true) else 0.0
        advanceQueue(cfSec)?.let { vm.addVideoSystemMessage(it.videoId, "Next") }
    }

    fun handleSelectQuality(height: Int) {
        suppressUntil = nowMs() + 5_000L
        player.selectQuality(height)
    }

    fun handleSelectAudioQuality(preset: Int, isSpotify: Boolean) {
        suppressUntil = nowMs() + 5_000L
        selectedAudioQuality = AudioQualityPreset.coerce(preset)
        player.selectAudioQuality(preset, isSpotify)
    }

    fun toggleScaleMode() {
        zoomFill = player.toggleZoomFill()
    }

    /** Syncs playback progress/clock state right after Deck B promotes seamlessly to main. */
    fun syncFromPromotedDeck(fallbackPosSec: Double = 0.0) {
        val activeExo = player.exoPlayer
        val posSec = ((activeExo?.currentPosition ?: (fallbackPosSec * 1000.0).toLong()) / 1000.0)
            .coerceAtLeast(0.0)
        val durSec = ((activeExo?.duration?.takeIf { it > 0L } ?: 0L) / 1000.0).coerceAtLeast(0.0)
        resetForLoad()
        awaitingInitialBuffer = false
        buffering = false
        progress.position = posSec
        progress.duration = durSec
        progress.bufferedPosition = posSec
        lastT = posSec
        paused = false
        lastPaused = false
        intendedPlaying = true
        refPlaying = true
        refT = posSec
        refAt = nowMs()
        showReplay = false
    }

    fun destroy() {
        vm.detachFastDataBridge(roomCode, fastDataSender)
        voiceManager.destroy()
        ActivePlayerBridge.detach(appContext, player.exoPlayer)
        player.destroy()
        browseHolder.destroy()
    }
}

@Composable
fun RoomSyncEffects(controller: RoomPlaybackController) {
    val vm = controller.vm
    val player = controller.player
    val browseHolder = controller.browseHolder
    val currentVideoId by vm.currentVideoId.collectAsState()
    val videoQueue by vm.videoQueue.collectAsState()
    val connection by vm.connection.collectAsState()
    val messages by vm.messages.collectAsState()
    val peers by vm.peers.collectAsState()
    val screen by vm.screen.collectAsState()
    val videoTitles by vm.videoTitles.collectAsState()
    val spotifyVideoIds by vm.spotifyVideoIds.collectAsState()
    val syncedMusicVolume by vm.musicVolume.collectAsState()
    val syncedCrossfade by vm.roomCrossfade.collectAsState()
    val syncedAudioPrefs by vm.roomAudioPrefs.collectAsState()
    val videoHistory by vm.videoHistory.collectAsState()
    val isSpotifyTrack = currentVideoId.isNotBlank() && currentVideoId in spotifyVideoIds

    LaunchedEffect(player, currentVideoId, isSpotifyTrack) {
        player.setTrackSource(isSpotifyTrack)
    }

    LaunchedEffect(syncedMusicVolume) {
        controller.applySyncedMusicVolume(syncedMusicVolume)
    }

    LaunchedEffect(syncedCrossfade) {
        syncedCrossfade?.let { (mode, sec, style) ->
            controller.applySyncedCrossfade(mode, sec, style)
        }
    }

    LaunchedEffect(syncedAudioPrefs) {
        syncedAudioPrefs?.let { (autoDuck, volumeNorm, bluetoothMic) ->
            controller.applySyncedAudioPrefs(autoDuck, volumeNorm, bluetoothMic)
        }
    }

    LaunchedEffect(peers) {
        controller.voiceManager.onPeersUpdated(peers)
    }

    LaunchedEffect(browseHolder) {
        delay(250L)
        browseHolder.preloadIfNeeded()
    }

    LaunchedEffect(currentVideoId, videoTitles[currentVideoId]) {
        val t = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() }
        if (t != null) {
            ActivePlayerBridge.updateMetadata(t, "Watch Party")
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.volumeNormalizationEnabledFlow.collect { enabled ->
            if (controller.volumeNormalizationEnabled != enabled) {
                controller.volumeNormalizationEnabled = enabled
                player.setVolumeNormalizationEnabled(enabled)
            }
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.crossfadeModeFlow.collect { mode ->
            controller.crossfadeMode = mode
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.crossfadeSecondsFlow.collect { sec ->
            controller.crossfadeSeconds = sec
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.djMixStyleFlow.collect { style ->
            controller.djMixStyle = style
            player.setDjMixStyle(style)
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.djBeatmatchEnabledFlow.collect { enabled ->
            controller.djBeatmatchEnabled = enabled
            player.setDjBeatmatchEnabled(enabled)
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.djSmartSkipEnabledFlow.collect { enabled ->
            controller.djSmartSkipEnabled = enabled
            player.setDjSmartSkipEnabled(enabled)
        }
    }

    LaunchedEffect(controller) {
        AppSettingsStore.djBrakeEnabledFlow.collect { enabled ->
            controller.djBrakeEnabled = enabled
            player.setDjBrakeEnabled(enabled)
        }
    }

    LaunchedEffect(player) {
        fun attachBridge(exo: androidx.media3.exoplayer.ExoPlayer) {
            ActivePlayerBridge.attach(
                context = controller.appContext,
                exoPlayer = exo,
                canNext = { vm.videoQueue.value.isNotEmpty() },
                canPrev = { vm.videoHistory.value.isNotEmpty() },
                onPlay = { if (controller.paused) controller.togglePlay() },
                onPause = { if (!controller.paused) controller.togglePlay() },
                onSeek = { ms -> controller.seekTo(ms / 1000.0) },
                onNext = { controller.handleNext() },
                onPrev = { controller.handlePrev() },
            )
        }
        player.exoPlayer?.let { attachBridge(it) }
        player.onActiveExoPlayerChanged = { newExo -> attachBridge(newExo) }
        player.onCrossfadeActiveChanged = { active -> controller.crossfadeActive = active }
        player.onManualMixStateChanged = { active, ready, playingB, gliding, cuePending, failedB, pos ->
            controller.manualMixActive = active
            controller.manualDeckBReady = ready
            controller.manualDeckBPlaying = playingB
            controller.manualGliding = gliding
            controller.manualCuePending = cuePending
            controller.manualDeckBFailed = failedB
            controller.manualMixPos = pos
        }
        player.onManualMixGlideStep = { pos, nextVid, gliding ->
            controller.emitDjPosFast(pos, nextVid, gliding)
        }
        player.onManualMixCompleted = { vid ->
            controller.leaderId = vm.clientId
            controller.loadedVideoId = vid
            controller.syncFromPromotedDeck(fallbackPosSec = 0.0)
            vm.playFromQueue(vid, startPosSec = controller.progress.position)
            vm.addVideoSystemMessage(vid, "Mixed in · ${DjMixStyle.shortLabel(controller.djMixStyle)}")
        }
        player.onStatus = { msg -> controller.playerStatus = msg }
        player.onTitleResolved = { vid, title -> vm.cacheVideoTitle(vid, title) }
        player.onQualitiesChanged = { list, sel, live ->
            controller.availableQualities = list
            controller.selectedQuality = sel
            controller.activeQuality = live
        }
        player.onAudioQualityChanged = { preset, kbps, codec, canSwitch ->
            controller.selectedAudioQuality = preset
            controller.activeAudioKbps = kbps
            controller.activeAudioCodec = codec
            controller.audioSwitchAvailable = canSwitch
        }
        player.onCaptionsAvailabilityChanged = { avail, enabled ->
            controller.captionsAvailable = avail
            controller.captionsEnabled = enabled
        }
        player.onVideoAspectRatioChanged = { w, h ->
            controller.videoAspectNum = w
            controller.videoAspectDen = h
        }
        player.onVideoEnded = {
            // If Deck A finishes naturally during an active manual mix, seamlessly promote Deck B
            if (!player.completeManualMixIfActive()) {
                val currentPeers = vm.peers.value
                val friendOnline = currentPeers.any { it.id != vm.clientId }
                val isLeaderOrSolo = controller.leaderId.isBlank() ||
                    controller.leaderId == vm.clientId ||
                    !friendOnline
                if (isLeaderOrSolo) {
                    val next = controller.advanceQueue(crossfadeSec = 0.0)
                    if (next != null) {
                        vm.addVideoSystemMessage(next.videoId, "Next from queue")
                    } else {
                        controller.markVideoEnded()
                    }
                } else if (vm.videoQueue.value.isEmpty()) {
                    controller.markVideoEnded()
                } else {
                    controller.endedAtEndWaitingLeader = true
                }
            }
        }
    }

    LaunchedEffect(player) {
        vm.playerCmd.collect { cmd ->
            when (cmd) {
                is PlayerCmd.Load -> {
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    if (cmd.videoId != controller.loadedVideoId) {
                        val wasPlaying = !controller.paused && controller.loadedVideoId.isNotBlank()
                        val rawCf = if (wasPlaying) {
                            controller.computeCrossfadeSeconds(
                                isSpotifyTrack = controller.loadedVideoId in vm.spotifyVideoIds.value,
                                isManualSkip = true,
                            )
                        } else 0.0
                        // If Leader dropped in mid-song (e.g. Manual Mix Drop), keep transition crisp so beats align quickly
                        val cfSec = if (cmd.t >= 2.0) rawCf.coerceAtMost(1.5) else rawCf
                        val startAtMs = (cmd.t * 1000.0).toLong().coerceAtLeast(0L)
                        controller.loadedVideoId = cmd.videoId
                        if (player.promoteRemoteManualMixIfReady(cmd.videoId, targetPosMs = startAtMs)) {
                            controller.syncFromPromotedDeck(fallbackPosSec = cmd.t)
                        } else {
                            controller.resetForLoad()
                            if (cfSec >= 0.8) {
                                player.loadWithCrossfade(cmd.videoId, cfSec, startAtMs = startAtMs)
                            } else {
                                player.load(cmd.videoId)
                            }
                            controller.doPlay(cmd.t)
                        }
                        if (cmd.by != vm.clientId) {
                            vm.addVideoSystemMessage(cmd.videoId, "${controller.peerName(cmd.by)} loaded")
                        }
                    } else {
                        controller.showReplay = false
                        controller.doPlay(cmd.t)
                    }
                }
                is PlayerCmd.Play -> {
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    if (controller.paused || !controller.intendedPlaying || abs(controller.progress.position - cmd.t) > 2.5) {
                        controller.doPlay(cmd.t)
                    }
                }
                is PlayerCmd.Pause -> {
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    if (!controller.paused || controller.intendedPlaying || abs(controller.progress.position - cmd.t) > 2.5) {
                        controller.doPause(cmd.t)
                    }
                }
                is PlayerCmd.Seek -> {
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    controller.doSeek(cmd.t)
                }
                is PlayerCmd.Previous -> {
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    if (cmd.videoId != controller.loadedVideoId) {
                        val wasPlaying = !controller.paused && controller.loadedVideoId.isNotBlank()
                        val cfSec = if (wasPlaying) {
                            controller.computeCrossfadeSeconds(
                                isSpotifyTrack = controller.loadedVideoId in vm.spotifyVideoIds.value,
                                isManualSkip = true,
                            )
                        } else 0.0
                        controller.loadedVideoId = cmd.videoId
                        controller.resetForLoad()
                        if (cfSec >= 0.8) player.loadWithCrossfade(cmd.videoId, cfSec) else player.load(cmd.videoId)
                        controller.doPlay(0.0)
                        vm.addVideoSystemMessage(cmd.videoId, "Previous")
                    } else {
                        controller.doPlay(0.0)
                    }
                }
                is PlayerCmd.Next -> {
                    val sharedMix = controller.remoteMixFor(controller.loadedVideoId, cmd.videoId, cmd.t, cmd.by)
                    controller.leaderId = cmd.by
                    controller.lastLeaderSeenAt = controller.nowMs()
                    if (cmd.videoId != controller.loadedVideoId) {
                        val wasPlaying = !controller.paused && controller.loadedVideoId.isNotBlank()
                        val cfSec = if (wasPlaying) {
                            val isSp = controller.loadedVideoId in vm.spotifyVideoIds.value
                            val fullCf = controller.computeCrossfadeSeconds(
                                isSpotifyTrack = isSp,
                                isManualSkip = false,
                            )
                            val dur = controller.progress.duration
                            val pos = controller.progress.position
                            val nearEnd = dur > 15.0 && (dur - pos) <= (fullCf + 3.0)
                            if (nearEnd) {
                                fullCf
                            } else {
                                controller.computeCrossfadeSeconds(
                                    isSpotifyTrack = isSp,
                                    isManualSkip = true,
                                )
                            }
                        } else 0.0
                        controller.loadedVideoId = cmd.videoId
                        controller.resetForLoad()
                        val startAtMs = (cmd.t * 1000.0).toLong().coerceAtLeast(0L)
                        val plannedCf = sharedMix?.durationMs?.div(1000.0) ?: cfSec
                        if (wasPlaying && plannedCf >= 0.8) player.loadWithCrossfade(cmd.videoId, plannedCf, startAtMs = startAtMs, adaptivePlan = sharedMix)
                        else player.load(cmd.videoId)
                        controller.doPlay(cmd.t)
                        vm.addVideoSystemMessage(cmd.videoId, "Next")
                    } else {
                        controller.doPlay(cmd.t)
                    }
                }
                is PlayerCmd.Sync -> {
                    if (cmd.newVideo) {
                        controller.leaderId = cmd.by
                        controller.lastLeaderSeenAt = controller.nowMs()
                        controller.loadedVideoId = cmd.videoId
                        controller.resetForLoad()
                        player.load(cmd.videoId)
                        if (cmd.playing) controller.doPlay(cmd.t) else controller.doPause(cmd.t)
                    } else if (controller.nowMs() > controller.suppressUntil) {
                        controller.leaderId = cmd.by
                        controller.lastLeaderSeenAt = controller.nowMs()
                        val dur = controller.progress.duration
                        val pos = controller.progress.position
                        if (cmd.playing) {
                            controller.refT = cmd.t
                            controller.refAt = controller.nowMs()
                            controller.refPlaying = true
                            if (controller.paused) {
                                controller.microSyncActive = false
                                controller.doPlay(cmd.t)
                            } else if (dur > 0.0 && !player.isBuffering()) {
                                val decision = MicroSyncMath.evaluate(pos, cmd.t)
                                when (decision.action) {
                                    MicroSyncMath.SyncAction.IN_SYNC -> {
                                        controller.microSyncActive = false
                                        player.setMicroSyncMultiplier(1.0f)
                                    }
                                    MicroSyncMath.SyncAction.MICRO_SPEED -> {
                                        controller.microSyncActive = true
                                        player.setMicroSyncMultiplier(decision.speedMultiplier)
                                    }
                                    MicroSyncMath.SyncAction.HARD_SEEK -> {
                                        controller.microSyncActive = false
                                        player.setMicroSyncMultiplier(1.0f)
                                        controller.doSeek(cmd.t)
                                    }
                                }
                            }
                        } else {
                            val djBusy = controller.manualMixActive ||
                                controller.manualGliding ||
                                controller.manualDeckBPlaying ||
                                controller.manualCuePending
                            if (!djBusy) {
                                controller.microSyncActive = false
                                player.setMicroSyncMultiplier(1.0f)
                                if (!controller.paused) controller.doPause(cmd.t)
                                else if (dur > 0.0 && abs(pos - cmd.t) > 1.5) controller.doSeek(cmd.t)
                            }
                        }
                    }
                }
            }
        }
    }

    // Prefetch SponsorBlock music_offtopic skip segments + last synced lyric end for smart intro/outro trimming
    LaunchedEffect(currentVideoId, controller.djSmartSkipEnabled, videoTitles[currentVideoId]) {
        controller.currentTrackLastLyricMs = -1L
        controller.currentTrackLyricsForVideoId = currentVideoId
        if (!controller.djSmartSkipEnabled || currentVideoId.isBlank()) return@LaunchedEffect
        com.watchparty.app.core.dj.SmartSkipResolver.prefetch(currentVideoId)
        // Only leader/solo auto-skips the fresh intro when a verified non-music intro segment exists
        val isLeaderOrSolo = controller.leaderId.isBlank() ||
            controller.leaderId == vm.clientId ||
            vm.peers.value.none { it.id != vm.clientId }
        val introSkipSec = com.watchparty.app.core.dj.SmartSkipResolver.safeIntroSkipSec(
            currentVideoId,
            controller.progress.duration,
        )
        if (
            isLeaderOrSolo &&
            introSkipSec >= 3.0 &&
            controller.introSkipAppliedForVideoId != currentVideoId &&
            controller.progress.position < (introSkipSec - 2.0) &&
            controller.progress.position < 8.0 &&
            !controller.paused &&
            !controller.manualMixActive
        ) {
            controller.introSkipAppliedForVideoId = currentVideoId
            controller.seekTo(introSkipSec)
            vm.addSystemMessage("Auto-skipped ${introSkipSec.toInt()}s non-music intro")
        }
        val title = videoTitles[currentVideoId].orEmpty()
        if (title.isNotBlank()) {
            val durMs = (controller.progress.duration * 1000.0).toLong().coerceAtLeast(0L)
            val cuesRes = com.watchparty.app.core.dj.DjSubtitleCueLoader.fetchCuesWithFallback(
                captionUrl = controller.readDeckACaptionUrl(),
                trackTitle = title,
                trackDurationMs = durMs,
            )
            if (controller.currentTrackLyricsForVideoId == currentVideoId && cuesRes.cues.size >= 8) {
                controller.currentTrackLastLyricMs = cuesRes.cues.last().startMs
            }
        }
    }

    // Fallback: if initial room snapshot populated currentVideoId before playerCmd collector started,
    // make sure ExoPlayer loads the synced video immediately.
    LaunchedEffect(player, currentVideoId) {
        if (currentVideoId.isNotBlank() && controller.loadedVideoId != currentVideoId) {
            delay(250L)
            if (currentVideoId.isNotBlank() && controller.loadedVideoId != currentVideoId) {
                controller.loadedVideoId = currentVideoId
                controller.resetForLoad()
                player.load(currentVideoId)
            }
        }
    }

    LaunchedEffect(currentVideoId, videoQueue.firstOrNull()) {
        val nextId = videoQueue.firstOrNull()
        val djHold = controller.manualMixActive ||
            controller.manualGliding ||
            controller.manualDeckBPlaying ||
            controller.manualCuePending
        if (nextId.isNullOrBlank() && djHold) {
            // Protect live Deck B from transient empty queue snapshots during sync.
            delay(2_000L)
            val stillProtected = (controller.manualMixActive && controller.manualMixPos > 0.05f) ||
                controller.manualGliding ||
                controller.manualDeckBPlaying
            if (vm.videoQueue.value.firstOrNull().isNullOrBlank() && !stillProtected) {
                player.clearStandbyIfNot(null)
            }
            return@LaunchedEffect
        }
        player.clearStandbyIfNot(nextId)
        if (currentVideoId.isNotBlank() && !nextId.isNullOrBlank()) {
            delay(1_200L)
            player.preloadNext(nextId)
            // Let active song finish loading first so standby pre-buffer doesn't compete for bandwidth,
            // then pre-buffer next track on BOTH phones shortly after playback starts.
            var waitedMs = 0L
            while (!player.isReady() && controller.intendedPlaying && waitedMs < 8_000L) {
                delay(250L)
                waitedMs += 250L
            }
            delay(1_500L)
            // Highlight Mix buffers actual media near the transition (metadata may warm early).
            if (!controller.highlightMixEnabled && !controller.hasRemoteHighlightMode(currentVideoId) &&
                (!controller.paused || controller.intendedPlaying) && nextId != currentVideoId
            ) {
                player.prebufferNext(
                    videoId = nextId,
                    isSpotifyTrack = nextId in vm.spotifyVideoIds.value,
                )
            }
        }
    }

    LaunchedEffect(videoQueue.isNotEmpty(), videoHistory.isNotEmpty()) {
        ActivePlayerBridge.notifyCommandsChanged()
    }

    LaunchedEffect(controller) {
        var lastStatePushAt = 0L
        vm.peerJoined.collectLatest {
            val vid = vm.currentVideoId.value
            val isLeaderOrSolo = controller.leaderId.isBlank() || controller.leaderId == vm.clientId
            val playerHasState = player.isReady() && !player.isBuffering() && controller.progress.duration > 0.0
            if (vid.isNotBlank() && isLeaderOrSolo && playerHasState) {
                val n = controller.nowMs()
                if (n - lastStatePushAt < 5_000L) return@collectLatest
                lastStatePushAt = n
                val playing = if (controller.paused != !controller.intendedPlaying) {
                    controller.intendedPlaying
                } else {
                    !controller.paused
                }
                vm.sendState(vid, controller.progress.position, playing)
            }
        }
    }

    LaunchedEffect(player, currentVideoId, connection, controller.leaderId) {
        var firstSync = true
        var waitingInitialReady = false
        while (true) {
            // Quick initial sync (~3.2s) once Leader finishes resolving & buffering,
            // then every 4.5s over Agora DataStream (0 Firestore writes) or 7s over Firestore.
            val intervalMs = when {
                waitingInitialReady -> 800L
                firstSync -> 3_200L
                controller.voiceManager.canSendDataStream() -> 4_500L
                else -> 7_000L
            }
            delay(intervalMs)
            if (currentVideoId.isBlank() || connection != "Connected") {
                firstSync = false
                waitingInitialReady = false
                continue
            }
            if (controller.leaderId != vm.clientId) {
                firstSync = false
                waitingInitialReady = false
                continue
            }
            val n = controller.nowMs()
            val dur = controller.progress.duration
            val readyAndPlaying = player.isReady() && !player.isBuffering() && dur > 0.0
            if (!controller.intendedPlaying) {
                firstSync = false
                waitingInitialReady = false
                continue
            }
            if (!readyAndPlaying) {
                // Never broadcast a stale 0.0s sync while Leader is still resolving/buffering,
                // which would otherwise rewind a faster-loading Follower back to 0:00 after ~2-3s.
                if (firstSync) waitingInitialReady = true
                continue
            }
            if (controller.paused || controller.paused != !controller.intendedPlaying) {
                firstSync = false
                waitingInitialReady = false
                continue
            }
            val loadGrace = n - controller.loadAt <= 12_000L
            if (n <= controller.suppressUntil && !loadGrace) {
                firstSync = false
                waitingInitialReady = false
                continue
            }
            firstSync = false
            waitingInitialReady = false
            vm.sendSync(currentVideoId, controller.progress.position, true)
        }
    }

    LaunchedEffect(currentVideoId, controller.leaderId, connection) {
        while (true) {
            delay(5_000L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            val leader = controller.leaderId
            if (leader.isBlank() || leader == vm.clientId) continue
            val leaderStillInRoom = vm.peers.value.any { it.id == leader }
            val playingTimedOut = !controller.paused &&
                controller.intendedPlaying &&
                !controller.showReplay &&
                controller.nowMs() - controller.lastLeaderSeenAt > 35_000L
            if (!leaderStillInRoom || playingTimedOut) {
                controller.leaderId = vm.clientId
                if (controller.endedAtEndWaitingLeader) {
                    controller.endedAtEndWaitingLeader = false
                    val next = controller.advanceQueue(crossfadeSec = 0.0)
                    if (next != null) {
                        vm.addVideoSystemMessage(next.videoId, "Next from queue")
                    } else {
                        controller.markVideoEnded()
                    }
                }
            }
        }
    }

    // Buffering-safe local playback monitor & drift correction
    LaunchedEffect(player, currentVideoId) {
        var lastTickMs = controller.nowMs()
        while (true) {
            delay(if (controller.nearAlignedTransition(currentVideoId)) 33L else 500L)
            if (currentVideoId.isBlank()) {
                controller.buffering = false
                lastTickMs = controller.nowMs()
                continue
            }
            val isBuf = player.isBuffering()
            controller.buffering = isBuf
            player.readState { t, d, buf, p ->
                val pendingTarget = controller.progress.pendingSeekTarget
                val pendingUntil = controller.progress.pendingSeekUntilMs
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                val effectiveT = if (
                    pendingTarget >= 0.0 &&
                    nowElapsed < pendingUntil &&
                    kotlin.math.abs(t - pendingTarget) > 1.2
                ) {
                    pendingTarget
                } else {
                    if (pendingTarget >= 0.0) {
                        controller.progress.pendingSeekTarget = -1.0
                        controller.progress.pendingSeekUntilMs = 0L
                    }
                    t
                }
                if ((controller.highlightMixEnabled || controller.hasRemoteHighlightMode(currentVideoId)) && !p && !isBuf) player.recordSmartMixLevel()
                controller.progress.position = effectiveT
                if (d.isFinite() && d > 0.0) controller.progress.duration = d
                controller.progress.bufferedPosition = buf
                controller.paused = p
                val dur = controller.progress.duration
                val n = controller.nowMs()
                val rawGapMs = n - lastTickMs
                val dtSec = (rawGapMs.coerceIn(0L, 4_000L)) / 1000.0
                lastTickMs = n
                if (rawGapMs > 4_000L) {
                    // Coroutine stalled/backgrounded >4s; resync local reference clock instead of false seeking.
                    controller.lastT = t
                    if (controller.refPlaying) {
                        controller.refT = t
                        controller.refAt = n
                    }
                    return@readState
                }
                val isFollower = controller.leaderId.isNotBlank() && controller.leaderId != vm.clientId
                if (n <= controller.suppressUntil || isBuf) {
                    controller.lastT = t
                    // Keep ref clock anchored while buffering on Leader or during initial load on any peer.
                    if (isBuf && controller.refPlaying && (!isFollower || controller.awaitingInitialBuffer)) {
                        controller.refT = t
                        controller.refAt = n
                    }
                    return@readState
                }
                if (controller.awaitingInitialBuffer) {
                    controller.awaitingInitialBuffer = false
                    controller.lastT = t
                    controller.refT = t
                    controller.refAt = n
                    if (controller.intendedPlaying && !p) {
                        controller.pendingSince = 0L
                    }
                    controller.suppressUntil = maxOf(controller.suppressUntil, n + 700L)
                    return@readState
                }
                // Pre-download & buffer the next queued song on a silent standby deck ~20s before
                // it starts playing (crossfade lead-in + 20s), on BOTH host and friend devices!
                val friendOnlinePre = vm.peers.value.any { it.id != vm.clientId }
                val leaderForCue = !friendOnlinePre || controller.leaderId == vm.clientId ||
                    (controller.leaderId.isBlank() && !controller.hasRemoteHighlightMode(currentVideoId))
                val localHighlight = controller.highlightMixEnabled && leaderForCue
                val remoteHighlight = !leaderForCue && controller.hasRemoteHighlightMode(currentVideoId)
                val highlightPreload = localHighlight || remoteHighlight
                if (leaderForCue && friendOnlinePre) controller.announceHighlightMode(currentVideoId)
                val nextQueuedId = if (highlightPreload) {
                    vm.videoQueue.value.firstOrNull { it.isNotBlank() && it != currentVideoId }
                } else vm.videoQueue.value.firstOrNull()
                if (!highlightPreload) player.clearHighlightQueueCue()
                if (
                    !p &&
                    !controller.showReplay &&
                    dur > 10.0 &&
                    t > 1.0 &&
                    !nextQueuedId.isNullOrBlank() &&
                    nextQueuedId != currentVideoId
                ) {
                    val trackIsSpotifyPre = currentVideoId in vm.spotifyVideoIds.value
                    val cfSecPre = controller.computeCrossfadeSeconds(trackIsSpotifyPre, isManualSkip = false)
                    val remainingSecPre = dur - t
                    val prebufferLeadSec = cfSecPre + if (highlightPreload) 30.0 else 20.0
                    val manualBusy = controller.manualMixActive || controller.manualGliding ||
                        controller.manualDeckBPlaying || controller.manualCuePending
                    if (remainingSecPre <= prebufferLeadSec && remainingSecPre > 0.5 &&
                        (!highlightPreload || !manualBusy)
                    ) {
                        player.prebufferNext(
                            videoId = nextQueuedId,
                            isSpotifyTrack = nextQueuedId in vm.spotifyVideoIds.value,
                            highlightPreload = highlightPreload,
                        )
                        if (localHighlight) {
                            player.prepareHighlightQueueCue(nextQueuedId)
                            val plan = controller.plannedMix(currentVideoId, nextQueuedId, (dur * 1000).toLong(), (cfSecPre * 1000).toLong())
                            if (friendOnlinePre) controller.announceHighlightCue(currentVideoId, nextQueuedId, plan)
                        } else if (remoteHighlight) {
                            controller.remoteHighlightCue(currentVideoId, nextQueuedId)?.let { cue ->
                                player.prepareHighlightQueueCue(nextQueuedId, sharedCueMs = cue)
                            }
                        }
                    }
                }
                // Automatic Apple Music-style crossfade lead-in trigger when a queued track is up next
                val friendOnline = vm.peers.value.any { it.id != vm.clientId }
                val isLeaderOrSoloNow = controller.leaderId.isBlank() ||
                    controller.leaderId == vm.clientId ||
                    !friendOnline
                val manualDjBusy = controller.manualMixActive ||
                    controller.manualGliding ||
                    controller.manualDeckBPlaying ||
                    controller.manualCuePending
                if (
                    isLeaderOrSoloNow &&
                    !remoteHighlight &&
                    !manualDjBusy &&
                    !p &&
                    !controller.showReplay &&
                    dur > 15.0 &&
                    t > 3.0 &&
                    vm.videoQueue.value.isNotEmpty() &&
                    controller.crossfadeTriggeredForVideoId != currentVideoId
                ) {
                    val trackIsSpotify = currentVideoId in vm.spotifyVideoIds.value
                    val cfSec = controller.computeCrossfadeSeconds(trackIsSpotify, isManualSkip = false)
                    val remainingSec = dur - t
                    val sbOutroReady = controller.djSmartSkipEnabled &&
                        com.watchparty.app.core.dj.SmartSkipResolver.shouldTriggerOutroNow(
                            videoId = currentVideoId,
                            posSec = t,
                            durationSec = dur,
                            cfSec = cfSec,
                        )
                    val lastLyricMs = if (controller.currentTrackLyricsForVideoId == currentVideoId) {
                        controller.currentTrackLastLyricMs
                    } else -1L
                    val lyricTailReady = controller.djSmartSkipEnabled &&
                        dur >= 90.0 &&
                        lastLyricMs > 30_000L &&
                        ((dur * 1000.0) - lastLyricMs) in 18_000.0..70_000.0 &&
                        t >= ((lastLyricMs / 1000.0) + 6.0)
                    val lowEnergyOutroReady = controller.djSmartSkipEnabled &&
                        dur >= 60.0 &&
                        remainingSec in 0.4..(cfSec + 32.0) &&
                        player.isCurrentTrackTrailingLowEnergy()
                    val adaptivePlan = controller.plannedMix(currentVideoId, nextQueuedId, (dur * 1000).toLong(), (cfSec * 1000).toLong())
                    val aligned = adaptivePlan?.aligned == true
                    // Wait for the measured outgoing beat, preserving the selected overlap length.
                    // If buffering runs late retain natural-end fallback instead of blocking playback.
                    val triggerReady = cfSec >= 1.0 && if (aligned && adaptivePlan != null) {
                        t * 1000 >= adaptivePlan.outgoingStartMs - 20L
                    } else (
                        remainingSec in 0.4..(cfSec + 0.35) ||
                            sbOutroReady || lyricTailReady || lowEnergyOutroReady
                        )
                    // Do not take an early Smart Skip transition until the pinned B cue has
                    // enough buffered audio. At the natural tail retain the original fallback.
                    val cueReady = !controller.highlightMixEnabled ||
                        player.isHighlightQueueCueBuffered(nextQueuedId) ||
                        remainingSec <= cfSec + 0.35
                    if (triggerReady && cueReady) {
                        controller.crossfadeTriggeredForVideoId = currentVideoId
                        val actualPlan = adaptivePlan?.let { plan ->
                            // An early smart skip or a late buffer must not pretend to be phase aligned.
                            if (plan.aligned && kotlin.math.abs(t * 1000 - plan.outgoingStartMs) > 100.0)
                                plan.copy(aligned = false, speed = 1f)
                            else plan
                        }
                        if (actualPlan != null && !nextQueuedId.isNullOrBlank() && friendOnline)
                            controller.announceHighlightCue(currentVideoId, nextQueuedId, actualPlan)
                        val next = controller.advanceQueue(cfSec, skipVerifiedIntro = true, adaptivePlan = actualPlan)
                        if (next != null) {
                            val nextIntroSec = next.startSeconds
                            val mixNote = when {
                                controller.highlightMixEnabled && next.startMs > 0L ->
                                    "Highlight mix (started at ${next.startMs / 1000}s)"
                                sbOutroReady && nextIntroSec >= 3.0 ->
                                    "Seamless mix (skipped ${remainingSec.toInt()}s outro + ${nextIntroSec.toInt()}s intro)"
                                sbOutroReady ->
                                    "Seamless mix (skipped ${remainingSec.toInt()}s non-music outro)"
                                lyricTailReady ->
                                    "Seamless mix (blended past ${remainingSec.toInt()}s outro tail)"
                                lowEnergyOutroReady ->
                                    "Seamless mix (blended fade-out tail)"
                                nextIntroSec >= 3.0 ->
                                    "Seamless mix (skipped ${nextIntroSec.toInt()}s intro)"
                                else ->
                                    "Mixing (${DjMixStyle.shortLabel(controller.djMixStyle)})"
                            }
                            vm.addVideoSystemMessage(next.videoId, mixNote)
                            return@readState
                        }
                    }
                }
                val isLeader = controller.leaderId == vm.clientId
                val rate = if (controller.tempBoost2x) 2.0 else controller.playbackSpeed.toDouble()
                val expectedStep = if (!p) dtSec * rate else 0.0
                if (p != controller.lastPaused) {
                    val wantedPaused = !controller.intendedPlaying
                    val waiting = p != wantedPaused && (
                        (controller.pendingSince > 0L && n - controller.pendingSince < 12_000L) ||
                            (controller.intendedPlaying && p && dur <= 0.0)
                        )
                    if (waiting) {
                        controller.lastT = t
                    } else {
                        if (p == wantedPaused) {
                            controller.pendingSince = 0L
                        }
                        controller.lastPaused = p
                        controller.lastT = t
                        if (isLeader) {
                            controller.intendedPlaying = !p
                            controller.pendingSince = 0L
                            if (p) {
                                controller.refPlaying = false
                                vm.sendPause(t)
                            } else {
                                controller.refT = t
                                controller.refAt = n
                                controller.refPlaying = true
                                vm.sendPlay(t)
                            }
                        } else {
                            // Follower had external pause (e.g. phone call / Bluetooth disconnect):
                            // keep reference clock from falsely seeking until leader sync or resume.
                            controller.refPlaying = !p
                            controller.refT = t
                            controller.refAt = n
                        }
                    }
                } else if (dur > 0.0 && abs((t - controller.lastT) - expectedStep) > 2.2) {
                    controller.lastT = t
                    controller.refT = t
                    controller.refAt = n
                    if (isLeader) vm.sendSeek(t)
                } else if (controller.refPlaying && !controller.showReplay && !p && dur > 0.0 && t > 0.5) {
                    val expected = (controller.refT + ((n - controller.refAt) / 1000.0) * rate)
                        .coerceIn(0.0, dur)
                    if (!isLeader && expected < dur - 0.5) {
                        val decision = MicroSyncMath.evaluate(t, expected)
                        when (decision.action) {
                            MicroSyncMath.SyncAction.IN_SYNC -> {
                                controller.microSyncActive = false
                                player.setMicroSyncMultiplier(1.0f)
                                controller.lastT = t
                            }
                            MicroSyncMath.SyncAction.MICRO_SPEED -> {
                                controller.microSyncActive = true
                                player.setMicroSyncMultiplier(decision.speedMultiplier)
                                controller.lastT = t
                            }
                            MicroSyncMath.SyncAction.HARD_SEEK -> {
                                controller.microSyncActive = false
                                player.setMicroSyncMultiplier(1.0f)
                                controller.suppressUntil = n + 1200
                                controller.lastT = expected
                                player.seek(expected)
                            }
                        }
                    } else if (abs(t - expected) > 2.5 && expected < dur - 0.5) {
                        controller.microSyncActive = false
                        player.setMicroSyncMultiplier(1.0f)
                        controller.suppressUntil = n + 1200
                        controller.lastT = expected
                        player.seek(expected)
                    } else {
                        controller.microSyncActive = false
                        player.setMicroSyncMultiplier(1.0f)
                        controller.lastT = t
                    }
                } else {
                    controller.microSyncActive = false
                    player.setMicroSyncMultiplier(1.0f)
                    controller.lastT = t
                }
            }
        }
    }

    LaunchedEffect(controller) {
        vm.reactions.collect { ev ->
            val item = FloatingReaction(
                id = ev.id,
                emoji = ev.emoji,
                sender = if (ev.mine) "You" else ev.name,
                mine = ev.mine,
                xFraction = 0.14f + Random.nextFloat() * 0.72f,
                swaySign = if (Random.nextBoolean()) 1f else -1f,
            )
            if (controller.floatingReactions.size >= 18) controller.floatingReactions.removeAt(0)
            controller.floatingReactions.add(item)
            launch {
                delay(2_200L)
                controller.floatingReactions.removeAll { it.id == item.id }
            }
        }
    }

    val viewingPartyChat = screen is Screen.Room && controller.tab == 1
    LaunchedEffect(messages, viewingPartyChat) {
        if (viewingPartyChat) {
            controller.unreadChatCount = 0
            messages.forEach { controller.seenChatMessageIds.add(it.id) }
        } else {
            var addedFriendMsgs = 0
            for (msg in messages) {
                if (controller.seenChatMessageIds.add(msg.id)) {
                    if (!msg.mine && msg.name != "System") {
                        addedFriendMsgs++
                    }
                }
            }
            if (addedFriendMsgs > 0) {
                controller.unreadChatCount += addedFriendMsgs
            }
        }
        if (controller.seenChatMessageIds.size > 600) {
            val currentIds = messages.mapTo(HashSet(messages.size)) { it.id }
            controller.seenChatMessageIds.retainAll(currentIds)
        }
    }
}
