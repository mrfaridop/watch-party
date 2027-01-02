package com.watchparty.app

import android.content.Context
import android.graphics.Color
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.watchparty.app.core.dj.SmartMixHistory
import com.watchparty.app.core.dj.SmartMixPlanner
import com.watchparty.app.core.dj.SmartSkipResolver
import com.watchparty.app.core.drive.GoogleDriveManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.pow

/**
 * Wraps [HttpDataSource] for YouTube `googlevideo.com` progressive streams so
 * open-ended GETs (especially at byte 0) are fetched as bounded 512 KB HTTP Range
 * chunks. YouTube's CDN often throttles or stalls un-ranged byte-0 adaptive requests
 * until a Range seek is issued; chunked Range requests stream immediately at full speed.
 */
@OptIn(UnstableApi::class)
private class YoutubeChunkedDataSource(
    private val upstream: HttpDataSource,
    private val chunkSizeBytes: Long = 512L * 1024L,
) : DataSource {

    private var baseSpec: DataSpec? = null
    private var currentPos: Long = 0L
    private var bytesRemainingInChunk: Long = 0L
    private var totalLength: Long = C.LENGTH_UNSET.toLong()
    private var chunkedMode: Boolean = false
    private var opened: Boolean = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        baseSpec = dataSpec
        val uriStr = dataSpec.uri.toString()
        val isGoogleVideo = uriStr.contains("googlevideo.com", ignoreCase = true)
        val isManifest = uriStr.contains(".m3u8", ignoreCase = true) ||
            uriStr.contains(".mpd", ignoreCase = true) ||
            uriStr.contains("/playlist/index.m3u8", ignoreCase = true)

        if (!isGoogleVideo || isManifest || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            chunkedMode = false
            val len = upstream.open(dataSpec)
            opened = true
            return len
        }

        chunkedMode = true
        currentPos = dataSpec.position
        totalLength = C.LENGTH_UNSET.toLong()
        openNextChunk()
        return if (totalLength != C.LENGTH_UNSET.toLong()) {
            (totalLength - dataSpec.position).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    private fun openNextChunk(): Boolean {
        val spec = baseSpec ?: return false
        if (totalLength != C.LENGTH_UNSET.toLong() && currentPos >= totalLength) {
            return false
        }
        val reqLen = if (totalLength != C.LENGTH_UNSET.toLong()) {
            minOf(chunkSizeBytes, totalLength - currentPos)
        } else {
            chunkSizeBytes
        }
        if (reqLen <= 0L) return false

        val chunkSpec = spec.buildUpon()
            .setPosition(currentPos)
            .setLength(reqLen)
            .build()

        val respLen = try {
            upstream.open(chunkSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 416 && currentPos > spec.position) {
                try {
                    upstream.close()
                } catch (_: Throwable) {
                }
                opened = false
                return false
            }
            throw e
        }
        opened = true

        if (upstream.responseCode == 200) {
            // Server ignored Range or returned full response; reopen unbounded so
            // DefaultHttpDataSource does not truncate playback at chunkSizeBytes.
            try {
                upstream.close()
            } catch (_: Throwable) {
            }
            opened = false
            chunkedMode = false
            val unboundedSpec = spec.buildUpon()
                .setPosition(currentPos)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
            val fullLen = upstream.open(unboundedSpec)
            opened = true
            if (totalLength == C.LENGTH_UNSET.toLong() && fullLen != C.LENGTH_UNSET.toLong()) {
                totalLength = currentPos + fullLen
            }
            bytesRemainingInChunk = fullLen
            return true
        }

        if (totalLength == C.LENGTH_UNSET.toLong()) {
            val contentRange = upstream.responseHeaders["Content-Range"]?.firstOrNull()
                ?: upstream.responseHeaders["content-range"]?.firstOrNull()
            if (contentRange != null) {
                val slashIdx = contentRange.lastIndexOf('/')
                if (slashIdx > 0 && slashIdx + 1 < contentRange.length) {
                    val parsed = contentRange.substring(slashIdx + 1).trim().toLongOrNull()
                    if (parsed != null && parsed > 0L) {
                        totalLength = parsed
                    }
                }
            }
            if (totalLength == C.LENGTH_UNSET.toLong()) {
                val clen = spec.uri.getQueryParameter("clen")?.toLongOrNull()
                if (clen != null && clen > 0L) {
                    totalLength = clen
                }
            }
        }

        bytesRemainingInChunk = if (respLen != C.LENGTH_UNSET.toLong()) respLen else reqLen
        return true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunkedMode) {
            return upstream.read(buffer, offset, length)
        }
        while (true) {
            val n = upstream.read(buffer, offset, length)
            if (n != C.RESULT_END_OF_INPUT) {
                if (n > 0) {
                    currentPos += n
                    if (bytesRemainingInChunk != C.LENGTH_UNSET.toLong()) {
                        bytesRemainingInChunk -= n
                    }
                }
                return n
            }
            try {
                upstream.close()
            } catch (_: Throwable) {
            }
            opened = false
            if (totalLength != C.LENGTH_UNSET.toLong() && currentPos >= totalLength) {
                return C.RESULT_END_OF_INPUT
            }
            if (totalLength == C.LENGTH_UNSET.toLong() && bytesRemainingInChunk > 0L) {
                return C.RESULT_END_OF_INPUT
            }
            if (!openNextChunk()) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        if (opened) {
            opened = false
            try {
                upstream.close()
            } catch (_: Throwable) {
            }
        }
        baseSpec = null
        chunkedMode = false
        bytesRemainingInChunk = 0L
        totalLength = C.LENGTH_UNSET.toLong()
    }
}

@OptIn(UnstableApi::class)
class ExoYoutubePlayer(context: Context) {

    // Keep Activity/UI context for Views (PlayerView, FrameLayout) so OEM ROMs
    // (MIUI/HyperOS, Android 14+) never fail inflating Views with an ApplicationContext.
    private val uiCtx = context
    private val appCtx = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile var onStatus: ((String) -> Unit)? = null
    @Volatile var onVideoEnded: (() -> Unit)? = null
    @Volatile var onTitleResolved: ((videoId: String, title: String) -> Unit)? = null
    @Volatile var onQualitiesChanged: ((qualitiesDesc: List<Int>, selectedHeight: Int, activeHeight: Int) -> Unit)? = null
    @Volatile var onAudioQualityChanged: ((selectedPreset: Int, activeKbps: Int, activeCodec: String, canSwitch: Boolean) -> Unit)? = null
    @Volatile var onCaptionsAvailabilityChanged: ((available: Boolean, enabled: Boolean) -> Unit)? = null
    @Volatile var onVideoAspectRatioChanged: ((width: Int, height: Int) -> Unit)? = null
    @Volatile var onActiveExoPlayerChanged: ((ExoPlayer) -> Unit)? = null
    @Volatile var onCrossfadeActiveChanged: ((Boolean) -> Unit)? = null

    @Volatile private var userMuted = false
    @Volatile private var voiceCallActive = false
    @Volatile private var musicVolume = 1.0f
    @Volatile private var voiceDuckFactor = 1.0f
    @Volatile private var targetDuckFactor = 1.0f
    private var duckRampJob: kotlinx.coroutines.Job? = null

    // Spotify-style Smart Volume Normalization (YouTube loudnessDb attenuation + safe LoudnessEnhancer)
    @Volatile private var volumeNormalizationEnabled = AppSettingsStore.getVolumeNormalizationEnabled(appCtx)
    @Volatile private var currentTrackLoudnessDb: Float? = null
    @Volatile private var loudnessAttenuationGain = 1.0f
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessEnhancerSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    // Dual-deck equal-power crossfade & DJ DSP state
    private var outgoingPlayer: ExoPlayer? = null
    private var outgoingListener: Player.Listener? = null
    private var outgoingDjProcessor: DjAudioProcessor? = null
    private var mainPlayerListener: Player.Listener? = null
    private var mainDjProcessor: DjAudioProcessor? = null
    private val mixHistory = SmartMixHistory()
    @Volatile private var crossfadeInGain = 1.0f
    @Volatile private var crossfadeOutGain = 0.0f
    @Volatile private var pendingCrossfadeSec = 0.0
    @Volatile private var djMixStyle = AppSettingsStore.getDjMixStyle(appCtx)
    @Volatile private var djBeatmatchEnabled = AppSettingsStore.getDjBeatmatchEnabled(appCtx)
    @Volatile private var djSmartSkipEnabled = AppSettingsStore.getDjSmartSkipEnabled(appCtx)
    @Volatile private var djBrakeEnabled = AppSettingsStore.getDjBrakeEnabled(appCtx)
    @Volatile private var djTempSpeedMultiplier = 1.0f
    @Volatile private var activeTransitionStyle = djMixStyle
    private var activeAdaptivePlan: com.watchparty.app.core.dj.AdaptiveMixPlan? = null
    @Volatile private var beatmatchStartMultiplier = 1.0f
    private var crossfadeRampJob: kotlinx.coroutines.Job? = null
    private var crossfadeTimeoutJob: kotlinx.coroutines.Job? = null
    private var beatmatchGlideJob: kotlinx.coroutines.Job? = null

    // Manual DJ Mix Deck (crossfader slider between Deck A = player and Deck B = standbyPlayer)
    data class DjDeckControls(
        val fader: Float = 1.0f,
        val lowDb: Float = 0f,
        val midDb: Float = 0f,
        val highDb: Float = 0f,
        val filter: Float = 0f,
        val echoOn: Boolean = false,
        val reverbOn: Boolean = false,
        val tempo: Float = 1.0f,
        val loopBeats: Int = 0,
        val loopStartMs: Long = 0L,
        val loopEndMs: Long = 0L,
    )

    var onManualMixStateChanged: ((active: Boolean, ready: Boolean, playingB: Boolean, gliding: Boolean, cuePending: Boolean, failedB: Boolean, pos: Float) -> Unit)? = null
    var onManualMixCompleted: ((videoId: String) -> Unit)? = null
    var onManualMixGlideStep: ((pos: Float, nextVideoId: String, gliding: Boolean) -> Unit)? = null
    @Volatile private var deckACtrl = DjDeckControls()
    @Volatile private var deckBCtrl = DjDeckControls()
    private var deckALoopJob: kotlinx.coroutines.Job? = null
    private var deckBLoopJob: kotlinx.coroutines.Job? = null
    private var deckABrakeJob: kotlinx.coroutines.Job? = null
    @Volatile private var manualMixActive = false
    @Volatile private var manualMixPos = 0f
    @Volatile private var manualGainA = 1.0f
    @Volatile private var manualGainB = 0.0f
    @Volatile private var manualMixVideoId = ""
    @Volatile private var manualDeckBPlaying = false
    @Volatile private var manualDeckBCueAudible = false
    @Volatile private var manualGliding = false
    @Volatile private var manualCuePending = false
    @Volatile private var manualDeckBFailed = false
    @Volatile private var manualMixStyle = djMixStyle
    @Volatile private var manualDeckBBeatmatchRatio = 1.0f
    private var manualGlideJob: kotlinx.coroutines.Job? = null

    // Pre-buffered standby deck (prepared ~20s before next song plays for 0ms crossfade start)
    private data class StandbyMediaInfo(
        val source: MediaSource,
        val audioUrl: String?,
        val audioKbps: Int,
        val audioCodec: String,
    )

    private data class PromotedStandbyDeck(
        val videoId: String,
        val trackSelector: DefaultTrackSelector?,
        val djProcessor: DjAudioProcessor,
        val player: ExoPlayer,
        val streams: YoutubeResolver.Streams?,
        val driveTitle: String?,
        val sourceName: String,
        val heightsDesc: List<Int>,
        val selectedHeight: Int,
        val activeLiveHeight: Int,
        val audioPreset: Int,
        val audioKbps: Int,
        val audioCodec: String,
        val audioUrl: String?,
        val isSpotify: Boolean,
    )

    private var standbyTrackSelector: DefaultTrackSelector? = null
    private var standbyDjProcessor: DjAudioProcessor? = null
    private var standbyPlayer: ExoPlayer? = null
    private var standbyListener: Player.Listener? = null
    @Volatile private var standbyVideoId: String = ""
    @Volatile private var standbyStreams: YoutubeResolver.Streams? = null
    @Volatile private var standbyDriveTitle: String? = null
    @Volatile private var standbySourceName: String = ""
    @Volatile private var standbyReady: Boolean = false
    @Volatile private var standbyHeightsDesc: List<Int> = emptyList()
    @Volatile private var standbySelectedHeight: Int = 0
    @Volatile private var standbyActiveHeight: Int = 0
    @Volatile private var standbyAudioPreset: Int = 0
    @Volatile private var standbyAudioKbps: Int = 0
    @Volatile private var standbyAudioCodec: String = ""
    @Volatile private var standbyAudioUrl: String? = null
    @Volatile private var standbyIsSpotify: Boolean = false
    @Volatile private var standbyGen: Long = 0L
    private var standbyJob: kotlinx.coroutines.Job? = null
    // Pinned only for automatic Highlight Mix; reset on standby replacement or manual seek.
    private var preparedHighlightCueMs: Long? = null

    private val root = FrameLayout(uiCtx)

    private val playerView: PlayerView? = try {
        (LayoutInflater.from(uiCtx).inflate(R.layout.exo_texture_player_view, root, false) as PlayerView).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setKeepContentOnPlayerReset(true)
            subtitleView?.apply {
                setStyle(
                    CaptionStyleCompat(
                        Color.WHITE,
                        Color.argb(175, 0, 0, 0),
                        Color.TRANSPARENT,
                        CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                        Color.BLACK,
                        null,
                    ),
                )
                setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            root.addView(
                this,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    } catch (_: Throwable) {
        null
    }

    private fun configureDjAnalysisFlags(proc: DjAudioProcessor?) {
        if (proc == null) return
        proc.smartSkipAnalysisEnabled = djSmartSkipEnabled
        proc.bpmAnalysisEnabled = djBeatmatchEnabled
    }

    private fun createDeck(isStandby: Boolean = false, highlightPreload: Boolean = false): Triple<DefaultTrackSelector?, ExoPlayer?, DjAudioProcessor> {
        val djProc = DjAudioProcessor().also { configureDjAnalysisFlags(it) }
        val ts = try {
            DefaultTrackSelector(appCtx).apply {
                parameters = buildUponParameters()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
                    .setPreferredAudioMimeTypes(
                        if (YoutubeResolver.preferOpusHigh) MimeTypes.AUDIO_OPUS else MimeTypes.AUDIO_AAC,
                        if (YoutubeResolver.preferOpusHigh) MimeTypes.AUDIO_AAC else MimeTypes.AUDIO_OPUS,
                    )
                    .build()
            }
        } catch (_: Throwable) {
            null
        }
        val exo = try {
            val renderersFactory = object : DefaultRenderersFactory(appCtx) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink {
                    return DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(true)
                        .setEnableAudioTrackPlaybackParams(true)
                        .setAudioProcessors(arrayOf(djProc))
                        .build()
                }
            }
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ if (isStandby && highlightPreload) 25_000 else 15_000,
                    /* maxBufferMs = */ if (isStandby) 45_000 else 60_000,
                    /* bufferForPlaybackMs = */ 1_000,
                    /* bufferForPlaybackAfterRebufferMs = */ 2_000,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
            val builder = ExoPlayer.Builder(appCtx, renderersFactory).setLoadControl(loadControl)
            if (ts != null) builder.setTrackSelector(ts)
            builder.build().apply {
                try {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                            .build(),
                        if (isStandby) false else !voiceCallActive,
                    )
                } catch (_: Throwable) {
                }
                try {
                    setHandleAudioBecomingNoisy(!isStandby)
                } catch (_: Throwable) {
                }
                try {
                    setWakeMode(C.WAKE_MODE_NETWORK)
                } catch (_: Throwable) {
                }
                repeatMode = Player.REPEAT_MODE_OFF
                if (isStandby) {
                    volume = 0f
                    playWhenReady = false
                }
            }
        } catch (_: Throwable) {
            null
        }
        return Triple(ts, exo, djProc)
    }

    private var trackSelector: DefaultTrackSelector? = null
    private var player: ExoPlayer? = null

    val exoPlayer: ExoPlayer? get() = player
    val view: View get() = root

    @Volatile private var crossfadeActiveNotified = false
    @Volatile private var pendingSurfaceSwap = false

    private fun setCrossfadeActive(active: Boolean) {
        if (crossfadeActiveNotified != active) {
            crossfadeActiveNotified = active
            onCrossfadeActiveChanged?.invoke(active)
        }
    }

    private fun swapSurfaceToMainPlayer() {
        pendingSurfaceSwap = false
        val p = player ?: return
        val pv = playerView ?: return
        if (pv.player !== p) {
            pv.player = p
        }
        pv.visibility = View.VISIBLE
    }

    fun ensureViewAttached() {
        val pv = playerView ?: return
        val desired = when {
            pendingSurfaceSwap && outgoingPlayer != null -> outgoingPlayer
            manualMixActive && manualMixPos >= 0.5f && standbyPlayer != null -> standbyPlayer
            else -> player
        }
        if (desired != null && pv.player !== desired) {
            pv.player = desired
        }
        pv.visibility = View.VISIBLE
    }

    @Volatile private var currentVideoId = ""
    @Volatile private var mediaReady = false
    private var pendingPlayState: Boolean? = null
    private var pendingSeekMs: Long? = null
    @Volatile private var pendingSeekAnchorMs: Long = 0L
    @Volatile private var recentInternalSeekMs: Long = -1L
    @Volatile private var recentInternalSeekAtMs: Long = 0L
    @Volatile private var pendingTarget = ""
    @Volatile private var resolveGen = 0L
    @Volatile private var appliedInitialTrackGen = -1L
    @Volatile private var appliedInitialAudioGen = -1L
    @Volatile private var endedGen = -1L

    @Volatile private var errorRetries = 0
    @Volatile private var retrySeq = 0
    @Volatile private var retrySeekMs = 0L
    @Volatile private var resumeAfterRetry = false
    @Volatile private var resolving = false
    @Volatile private var activeSource = ""
    @Volatile private var currentStreams: YoutubeResolver.Streams? = null
    @Volatile private var availableHeights: List<Int> = emptyList()
    // 0 = Auto (ABR), > 0 = manual height lock (persisted via Jetpack DataStore)
    @Volatile private var preferredHeight: Int = AppSettingsStore.getPreferredQuality(appCtx)
    @Volatile private var selectedHeight: Int = preferredHeight
    @Volatile private var activeLiveHeight: Int = 0
    @Volatile private var currentTrackIsSpotify: Boolean = false
    @Volatile private var preferredYoutubeAudioQuality: Int = AppSettingsStore.getPreferredAudioQuality(appCtx, isSpotify = false)
    @Volatile private var preferredSpotifyAudioQuality: Int = AppSettingsStore.getPreferredAudioQuality(appCtx, isSpotify = true)
    @Volatile private var selectedAudioPreset: Int = preferredYoutubeAudioQuality
    @Volatile private var activeAudioKbps: Int = 0
    @Volatile private var activeAudioCodec: String = ""
    @Volatile private var selectedAudioOptionUrl: String? = null
    @Volatile private var zoomFillEnabled: Boolean = true
    @Volatile private var forceCompactOrPipFit: Boolean = false
    @Volatile private var captionsEnabled: Boolean = false
    @Volatile private var hasCaptionsTrack: Boolean = false
    @Volatile private var playbackSpeed: Float = 1.0f
    @Volatile private var microSyncMultiplier: Float = 1.0f
    @Volatile private var lastVideoWidth: Int = 0
    @Volatile private var lastVideoHeight: Int = 0
    private val failedSources = Collections.synchronizedSet(HashSet<String>())

    private fun applyResizeMode() {
        val pv = playerView ?: return
        val isPortraitVideo = lastVideoHeight > lastVideoWidth && lastVideoWidth > 0
        pv.resizeMode = if (zoomFillEnabled && !isPortraitVideo && !forceCompactOrPipFit) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    fun setCompactOrPipFit(forceFit: Boolean) {
        if (forceCompactOrPipFit == forceFit) return
        forceCompactOrPipFit = forceFit
        playerView?.post { applyResizeMode() }
    }

    fun toggleZoomFill(): Boolean {
        zoomFillEnabled = !zoomFillEnabled
        applyResizeMode()
        return zoomFillEnabled
    }

    fun toggleCaptions(): Boolean {
        val p = player ?: return false
        captionsEnabled = !captionsEnabled
        val builder = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
        if (captionsEnabled) {
            val preferredLang = currentStreams?.captions?.firstOrNull()?.languageCode?.takeIf { it.isNotBlank() } ?: "en"
            builder.setPreferredTextLanguage(preferredLang)
        }
        p.trackSelectionParameters = builder.build()
        onCaptionsAvailabilityChanged?.invoke(hasCaptionsTrack, captionsEnabled)
        return captionsEnabled
    }

    private fun applyEffectivePlaybackSpeed() {
        val effective = (playbackSpeed * microSyncMultiplier * djTempSpeedMultiplier * deckACtrl.tempo).coerceIn(0.25f, 2.6f)
        try {
            // Keep pitch strictly at 1.0f so micro-speed drift catch-up & BPM beatmatch sound completely transparent.
            player?.playbackParameters = PlaybackParameters(effective, 1.0f)
        } catch (_: Throwable) {
        }
    }

    private fun applyDeckControlsToDsp(dj: DjAudioProcessor?, ctrl: DjDeckControls) {
        if (dj == null) return
        val hasBase = manualMixActive && manualMixPos > 0.01f
        val low = (if (hasBase) dj.lowGainDb else 0f) + ctrl.lowDb
        val mid = (if (hasBase) dj.midGainDb else 0f) + ctrl.midDb
        val high = (if (hasBase) dj.highGainDb else 0f) + ctrl.highDb
        dj.lowGainDb = low.coerceIn(-24f, 6f)
        dj.midGainDb = mid.coerceIn(-24f, 6f)
        dj.highGainDb = high.coerceIn(-24f, 6f)
        when {
            ctrl.filter < -0.04f -> {
                dj.lowPassCutoffHz = (19_000.0 * (0.012).pow((-ctrl.filter).toDouble())).toFloat().coerceIn(220f, 19_000f)
                dj.highPassCutoffHz = 0f
            }
            ctrl.filter > 0.04f -> {
                dj.highPassCutoffHz = (45.0 * (120.0).pow(ctrl.filter.toDouble())).toFloat().coerceIn(45f, 5_600f)
                dj.lowPassCutoffHz = 0f
            }
            !hasBase -> {
                dj.highPassCutoffHz = 0f
                dj.lowPassCutoffHz = 0f
            }
        }
        if (ctrl.echoOn) {
            dj.echoTimeMs = 360f
            dj.echoFeedback = 0.50f
            dj.echoMix = maxOf(if (hasBase) dj.echoMix else 0f, 0.46f)
        } else if (!hasBase) {
            dj.echoMix = 0f
        }
        if (ctrl.reverbOn) {
            dj.reverbMix = maxOf(if (hasBase) dj.reverbMix else 0f, 0.36f)
        } else if (!hasBase) {
            dj.reverbMix = 0f
        }
    }

    private fun reapplyStandaloneDeckDsp(deck: Int) {
        if (deck == 0) {
            val dj = mainDjProcessor ?: return
            if (!(manualMixActive && manualMixPos > 0.01f)) {
                dj.resetFx()
            }
            applyDeckControlsToDsp(dj, deckACtrl)
        } else {
            val dj = standbyDjProcessor ?: return
            if (!(manualMixActive && manualMixPos > 0.01f)) {
                dj.resetFx()
            }
            applyDeckControlsToDsp(dj, deckBCtrl)
        }
    }

    private fun overlayUserEqOnTransition() {
        applyDeckControlsToDsp(mainDjProcessor, deckACtrl)
        applyDeckControlsToDsp(standbyDjProcessor, deckBCtrl)
    }

    fun getDjDeckControls(deck: Int): DjDeckControls = if (deck == 0) deckACtrl else deckBCtrl

    fun setDjDeckFader(deck: Int, value: Float) {
        val c = value.coerceIn(0f, 1f)
        if (deck == 0) deckACtrl = deckACtrl.copy(fader = c)
        else deckBCtrl = deckBCtrl.copy(fader = c)
        applyVolume()
    }

    fun setDjDeckEq(deck: Int, band: Int, db: Float) {
        val c = db.coerceIn(-24f, 6f)
        val cur = if (deck == 0) deckACtrl else deckBCtrl
        val next = when (band) {
            0 -> cur.copy(lowDb = c)
            1 -> cur.copy(midDb = c)
            else -> cur.copy(highDb = c)
        }
        if (deck == 0) deckACtrl = next else deckBCtrl = next
        reapplyStandaloneDeckDsp(deck)
    }

    fun setDjDeckFilter(deck: Int, value: Float) {
        val c = value.coerceIn(-1f, 1f)
        val cur = if (deck == 0) deckACtrl else deckBCtrl
        val next = cur.copy(filter = if (kotlin.math.abs(c) < 0.04f) 0f else c)
        if (deck == 0) deckACtrl = next else deckBCtrl = next
        reapplyStandaloneDeckDsp(deck)
    }

    fun toggleDjDeckEcho(deck: Int) {
        val cur = if (deck == 0) deckACtrl else deckBCtrl
        val next = cur.copy(echoOn = !cur.echoOn)
        if (deck == 0) deckACtrl = next else deckBCtrl = next
        reapplyStandaloneDeckDsp(deck)
    }

    fun toggleDjDeckReverb(deck: Int) {
        val cur = if (deck == 0) deckACtrl else deckBCtrl
        val next = cur.copy(reverbOn = !cur.reverbOn)
        if (deck == 0) deckACtrl = next else deckBCtrl = next
        reapplyStandaloneDeckDsp(deck)
    }

    fun setDjDeckTempo(deck: Int, tempo: Float) {
        val c = tempo.coerceIn(0.80f, 1.20f)
        if (deck == 0) {
            deckACtrl = deckACtrl.copy(tempo = c)
            applyEffectivePlaybackSpeed()
        } else {
            deckBCtrl = deckBCtrl.copy(tempo = c)
            standbyPlayer?.let { bExo ->
                try {
                    bExo.playbackParameters = PlaybackParameters((manualDeckBBeatmatchRatio * c).coerceIn(0.5f, 1.8f), 1.0f)
                } catch (_: Throwable) {}
            }
        }
    }

    fun matchDeckBBpmToA(): Float {
        val outBpm = mainDjProcessor?.estimatedBpm ?: 0f
        val inBpm = standbyDjProcessor?.estimatedBpm ?: 0f
        if (outBpm !in 55f..210f || inBpm !in 55f..210f) return deckBCtrl.tempo
        val ratio = (outBpm / inBpm).coerceIn(0.80f, 1.20f)
        setDjDeckTempo(1, ratio)
        return ratio
    }

    fun triggerDjBassSwap() {
        val cutA = deckACtrl.lowDb > -12f
        deckACtrl = deckACtrl.copy(lowDb = if (cutA) -24f else 0f)
        deckBCtrl = deckBCtrl.copy(lowDb = if (cutA) 0f else -24f)
        reapplyStandaloneDeckDsp(0)
        reapplyStandaloneDeckDsp(1)
    }

    fun triggerDjBrakeStop(onPaused: (() -> Unit)? = null) {
        val p = player ?: return
        deckABrakeJob?.cancel()
        deckABrakeJob = scope.launch(Dispatchers.Main) {
            val steps = 18
            for (i in 1..steps) {
                val frac = i.toFloat() / steps.toFloat()
                val sp = (1.0f - 0.86f * frac).coerceIn(0.14f, 1.0f)
                val pt = (1.0f - 0.50f * frac).coerceIn(0.45f, 1.0f)
                try {
                    p.playbackParameters = PlaybackParameters(sp, pt)
                } catch (_: Throwable) {}
                delay(48L)
            }
            try {
                p.playWhenReady = false
            } catch (_: Throwable) {}
            applyEffectivePlaybackSpeed()
            onPaused?.invoke()
        }
    }

    fun toggleDjDeckLoop(deck: Int, beats: Int, bpmHint: Int) {
        val targetBeats = if (beats == 4 || beats == 8) beats else 0
        val p = if (deck == 0) player else standbyPlayer
        val cur = if (deck == 0) deckACtrl else deckBCtrl
        if (targetBeats == 0 || cur.loopBeats == targetBeats || p == null) {
            if (deck == 0) {
                deckALoopJob?.cancel(); deckALoopJob = null
                deckACtrl = deckACtrl.copy(loopBeats = 0, loopStartMs = 0L, loopEndMs = 0L)
            } else {
                deckBLoopJob?.cancel(); deckBLoopJob = null
                deckBCtrl = deckBCtrl.copy(loopBeats = 0, loopStartMs = 0L, loopEndMs = 0L)
            }
            return
        }
        val bpm = (if (bpmHint in 55..210) bpmHint else 120).toDouble()
        val loopLenMs = ((60_000.0 / bpm) * targetBeats).toLong().coerceIn(800L, 12_000L)
        val durMs = try { p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE } catch (_: Throwable) { Long.MAX_VALUE }
        val startMs = try { p.currentPosition.coerceAtLeast(0L) } catch (_: Throwable) { 0L }
        val endMs = (startMs + loopLenMs).coerceAtMost(durMs)
        if (endMs - startMs < 400L) return
        val next = cur.copy(loopBeats = targetBeats, loopStartMs = startMs, loopEndMs = endMs)
        if (deck == 0) {
            deckACtrl = next
            deckALoopJob?.cancel()
            deckALoopJob = scope.launch(Dispatchers.Main) {
                while (deckACtrl.loopBeats == targetBeats) {
                    val active = player ?: break
                    val pos = try { active.currentPosition } catch (_: Throwable) { break }
                    if (pos >= deckACtrl.loopEndMs) {
                        try { active.seekTo(deckACtrl.loopStartMs) } catch (_: Throwable) {}
                    }
                    delay(55L)
                }
            }
        } else {
            deckBCtrl = next
            deckBLoopJob?.cancel()
            deckBLoopJob = scope.launch(Dispatchers.Main) {
                while (deckBCtrl.loopBeats == targetBeats) {
                    val active = standbyPlayer ?: break
                    val pos = try { active.currentPosition } catch (_: Throwable) { break }
                    if (pos >= deckBCtrl.loopEndMs) {
                        try { active.seekTo(deckBCtrl.loopStartMs) } catch (_: Throwable) {}
                    }
                    delay(55L)
                }
            }
        }
    }

    fun nudgeDeckPosition(deck: Int, deltaMs: Long) {
        val p = (if (deck == 0) player else standbyPlayer) ?: return
        try {
            val dur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            val target = (p.currentPosition + deltaMs).coerceIn(0L, dur)
            p.seekTo(target)
        } catch (_: Throwable) {}
    }

    fun resetDjDeckControls(deck: Int = -1) {
        if (deck == -1 || deck == 0) {
            deckALoopJob?.cancel(); deckALoopJob = null
            deckABrakeJob?.cancel(); deckABrakeJob = null
            deckACtrl = DjDeckControls()
            reapplyStandaloneDeckDsp(0)
            applyEffectivePlaybackSpeed()
        }
        if (deck == -1 || deck == 1) {
            deckBLoopJob?.cancel(); deckBLoopJob = null
            deckBCtrl = DjDeckControls()
            reapplyStandaloneDeckDsp(1)
            standbyPlayer?.let { bExo ->
                try { bExo.playbackParameters = PlaybackParameters(manualDeckBBeatmatchRatio.coerceIn(0.5f, 1.8f), 1.0f) } catch (_: Throwable) {}
            }
        }
        applyVolume()
    }

    /** Returns live real peak levels (0..1) from Deck A and Deck B DSP processors. */
    fun readLiveMeters(): Pair<Float, Float> {
        val aPlaying = player?.playWhenReady == true && player?.playbackState == Player.STATE_READY
        val bPlaying = standbyPlayer?.playWhenReady == true && standbyPlayer?.playbackState == Player.STATE_READY
        val a = if (aPlaying) (mainDjProcessor?.livePeak ?: 0f).coerceIn(0f, 1f) else 0f
        val b = if (bPlaying) (standbyDjProcessor?.livePeak ?: 0f).coerceIn(0f, 1f) else 0f
        return a to b
    }

    fun readDeckAVideoId(): String = currentVideoId

    fun isDeckAPlaying(): Boolean = player?.playWhenReady == true && player?.playbackState == Player.STATE_READY

    fun setDjMixStyle(style: Int) {
        val coerced = DjMixStyle.coerce(style)
        djMixStyle = coerced
        if (manualMixActive) {
            manualMixStyle = coerced
            applyEffectivePlaybackSpeed()
            val (gainA, gainB) = applyDjTransitionAt(
                p = manualMixPos.toDouble(),
                style = coerced,
                outDj = mainDjProcessor,
                inDj = standbyDjProcessor,
                useBrake = false,
            )
            manualGainA = gainA
            manualGainB = gainB
            applyVolume()
        }
    }

    fun setDjBeatmatchEnabled(enabled: Boolean) {
        djBeatmatchEnabled = enabled
        configureDjAnalysisFlags(mainDjProcessor)
        configureDjAnalysisFlags(outgoingDjProcessor)
        configureDjAnalysisFlags(standbyDjProcessor)
    }

    fun setDjSmartSkipEnabled(enabled: Boolean) {
        djSmartSkipEnabled = enabled
        configureDjAnalysisFlags(mainDjProcessor)
        configureDjAnalysisFlags(outgoingDjProcessor)
        configureDjAnalysisFlags(standbyDjProcessor)
    }

    fun setDjBrakeEnabled(enabled: Boolean) {
        djBrakeEnabled = enabled
    }

    fun isCurrentTrackTrailingSilence(): Boolean =
        djSmartSkipEnabled && (mainDjProcessor?.trailingSilence == true || mainDjProcessor?.trailingLowEnergy == true)

    fun isCurrentTrackTrailingLowEnergy(): Boolean =
        djSmartSkipEnabled && (mainDjProcessor?.trailingSilence == true || mainDjProcessor?.trailingLowEnergy == true)

    internal fun recordSmartMixLevel() {
        val deck = player ?: return
        val dsp = mainDjProcessor ?: return
        if (deck.isPlaying && !deck.isCurrentMediaItemLive) {
            mixHistory.record(currentVideoId, deck.duration, deck.currentPosition, dsp.liveRms)
            mixHistory.recordGrid(currentVideoId, deck.duration, dsp.measuredBeatGrid(deck.currentPosition))
        }
    }

    internal fun queueStartMs(videoId: String, highlight: Boolean, skipVerifiedIntro: Boolean): Long {
        if (!highlight && !(skipVerifiedIntro && djSmartSkipEnabled)) return 0L
        val deck = standbyPlayer?.takeIf { standbyVideoId == videoId }
        if (highlight && deck != null && !manualMixActive && !manualDeckBPlaying && !manualCuePending && !manualGliding) {
            preparedHighlightCueMs?.let { return it }
        }
        if (deck != null && !deck.currentTimeline.isEmpty &&
            (deck.isCurrentMediaItemLive || !deck.isCurrentMediaItemSeekable)
        ) return 0L
        val next = mixHistory.track(videoId, deck?.duration ?: 0L)
        val introMs = if (djSmartSkipEnabled && (highlight || skipVerifiedIntro)) {
            (SmartSkipResolver.safeIntroSkipSec(videoId, next.durationMs / 1000.0) * 1000).toLong()
        } else 0L
        return SmartMixPlanner.cueMs(next, highlight, introMs)
    }

    /** Pick a cue once after standby duration is known, seek silently, and buffer there. */
    internal fun prepareHighlightQueueCue(videoId: String, sharedCueMs: Long? = null) {
        val deck = standbyPlayer?.takeIf { standbyVideoId == videoId } ?: return
        if (manualMixActive || manualGliding || manualDeckBPlaying || manualCuePending || deck.playWhenReady) return
        if (deck.currentTimeline.isEmpty || deck.duration <= 0L) return
        val cue = if (sharedCueMs != null) {
            if (deck.isCurrentMediaItemLive || !deck.isCurrentMediaItemSeekable || sharedCueMs >= deck.duration) 0L
            else sharedCueMs.coerceIn(0L, SmartMixPlanner.MAX_CUE_MS)
        } else preparedHighlightCueMs ?: queueStartMs(videoId, highlight = true, skipVerifiedIntro = true).let { base ->
            if (!djBeatmatchEnabled) base else com.watchparty.app.core.dj.AdaptiveMixPlanner.cue(
                base, deck.duration, currentMeasuredGrid(), incomingMeasuredGrid(videoId, deck.duration),
            )
        }
        if (preparedHighlightCueMs != cue || (deck.playbackState == Player.STATE_READY && kotlin.math.abs(deck.currentPosition - cue) > 50L)) {
            try {
                if (kotlin.math.abs(deck.currentPosition - cue) > 5L) {
                    standbyReady = false
                    deck.seekTo(cue)
                }
                preparedHighlightCueMs = cue
            } catch (_: Throwable) {
                preparedHighlightCueMs = null
            }
        }
    }

    /** When leaving Highlight Mix, discard its pinned cue without changing an active manual deck. */
    internal fun clearHighlightQueueCue() {
        val cue = preparedHighlightCueMs ?: return
        preparedHighlightCueMs = null
        val deck = standbyPlayer ?: return
        if (!manualMixActive && !manualGliding && !manualDeckBPlaying && !manualCuePending &&
            !deck.playWhenReady && cue > 0L && kotlin.math.abs(deck.currentPosition - cue) <= 50L
        ) {
            try { standbyReady = false; deck.seekTo(0L) } catch (_: Throwable) {}
        }
    }

    private fun currentMeasuredGrid(): com.watchparty.app.core.dj.BeatGrid? {
        val p = player ?: return null
        return mainDjProcessor?.measuredBeatGrid(p.currentPosition)
    }

    private fun incomingMeasuredGrid(videoId: String, durationMs: Long): com.watchparty.app.core.dj.BeatGrid? {
        val deck = standbyPlayer?.takeIf { standbyVideoId == videoId }
        return deck?.let { standbyDjProcessor?.measuredBeatGrid(it.currentPosition) }
            ?: mixHistory.beatGrid(videoId, durationMs)
    }

    internal fun adaptiveQueuePlan(videoId: String, durationMs: Long, overlapMs: Long, style: Int): com.watchparty.app.core.dj.AdaptiveMixPlan? {
        val cue = preparedHighlightQueueCue(videoId) ?: return null
        val deck = standbyPlayer?.takeIf { standbyVideoId == videoId } ?: return null
        if (overlapMs < 1000L || durationMs <= overlapMs) return null
        val a = if (djBeatmatchEnabled) currentMeasuredGrid() else null
        val b = if (djBeatmatchEnabled) incomingMeasuredGrid(videoId, deck.duration) else null
        return com.watchparty.app.core.dj.AdaptiveMixPlanner.plan(a, b, cue, durationMs, overlapMs, style)
    }

    internal fun preparedHighlightQueueCue(videoId: String): Long? =
        preparedHighlightCueMs.takeIf { standbyVideoId == videoId }

    internal fun isHighlightQueueCueBuffered(videoId: String?): Boolean {
        val deck = standbyPlayer?.takeIf { standbyVideoId == videoId } ?: return false
        val cue = preparedHighlightCueMs ?: return false
        return deck.playbackState == Player.STATE_READY &&
            SmartMixPlanner.bufferedAtCue(cue, deck.currentPosition, deck.bufferedPosition, deck.duration)
    }

    private fun resolveSmartIntroCueMs(videoId: String?, dj: DjAudioProcessor?): Long {
        if (!djSmartSkipEnabled) return 0L
        val sbMs = (com.watchparty.app.core.dj.SmartSkipResolver.safeIntroSkipSec(videoId, 0.0) * 1000.0).toLong()
        if (sbMs in 1_000L..90_000L) return sbMs
        val pcmMs = dj?.detectedIntroCueMs ?: 0L
        return if (pcmMs in 800L..28_000L) pcmMs else 0L
    }

    private fun computeBeatmatchMultiplier(outBpm: Float, inBpm: Float): Float {
        if (!djBeatmatchEnabled || outBpm < 60f || inBpm < 60f) return 1.0f
        val candidates = floatArrayOf(outBpm / inBpm, (outBpm * 2f) / inBpm, outBpm / (inBpm * 2f))
        val best = candidates.minByOrNull { kotlin.math.abs(it - 1.0f) } ?: 1.0f
        return if (best in 0.85f..1.18f) best.coerceIn(0.93f, 1.07f) else 1.0f
    }

    private fun startBeatmatchGlideBack() {
        beatmatchGlideJob?.cancel()
        val start = djTempSpeedMultiplier
        if (kotlin.math.abs(start - 1.0f) < 0.005f) {
            djTempSpeedMultiplier = 1.0f
            applyEffectivePlaybackSpeed()
            return
        }
        beatmatchGlideJob = scope.launch(Dispatchers.Main) {
            val steps = 16
            for (i in 1..steps) {
                val frac = i.toFloat() / steps.toFloat()
                djTempSpeedMultiplier = start + (1.0f - start) * frac
                applyEffectivePlaybackSpeed()
                delay(180L)
            }
            djTempSpeedMultiplier = 1.0f
            applyEffectivePlaybackSpeed()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 2.5f)
        playbackSpeed = clamped
        microSyncMultiplier = 1.0f
        applyEffectivePlaybackSpeed()
    }

    /**
     * Smoothly nudges ExoPlayer speed by [multiplier] (0.92f..1.08f) with preserved pitch
     * so small sync drift converges invisibly without hard-seek audio stutters.
     */
    fun setMicroSyncMultiplier(multiplier: Float) {
        val clamped = multiplier.coerceIn(0.90f, 1.10f)
        if (kotlin.math.abs(microSyncMultiplier - clamped) < 0.005f) return
        microSyncMultiplier = clamped
        applyEffectivePlaybackSpeed()
    }

    private fun pickSmartAutoHeight(heights: List<Int>): Int {
        if (heights.isEmpty()) return 0
        val bitrate = try {
            DefaultBandwidthMeter.getSingletonInstance(appCtx).bitrateEstimate
        } catch (_: Throwable) {
            -1L
        }
        val target = when {
            bitrate > 4_000_000L -> 720
            bitrate > 1_200_000L -> 480
            bitrate > 450_000L -> 360
            bitrate > 0L -> 240
            else -> 480
        }
        return heights.firstOrNull { it == target }
            ?: heights.filter { it <= target }.maxOrNull()
            ?: heights.firstOrNull { it == 360 }
            ?: heights.minOrNull()
            ?: heights.first()
    }

    private fun pickTargetMp4Height(heights: List<Int>): Int {
        if (heights.isEmpty()) return 0
        val pref = preferredHeight
        if (pref > 0) {
            return heights.minByOrNull { kotlin.math.abs(it - pref) } ?: heights.first()
        }
        return pickSmartAutoHeight(heights)
    }

    private fun isAdaptiveManifestStream(s: YoutubeResolver.Streams): Boolean =
        s.hasHls() || s.hasDash()

    private fun currentPreferredAudioPreset(): Int =
        if (currentTrackIsSpotify) preferredSpotifyAudioQuality else preferredYoutubeAudioQuality

    private fun canSwitchAudioFor(s: YoutubeResolver.Streams?): Boolean {
        if (s == null) return !GoogleDriveManager.isDriveVideoKey(currentVideoId)
        return isAdaptiveManifestStream(s) || s.audioOptions.size > 1 || s.hasAdaptivePair()
    }

    private fun notifyAudioQualityChanged(s: YoutubeResolver.Streams? = currentStreams) {
        onAudioQualityChanged?.invoke(
            selectedAudioPreset,
            activeAudioKbps,
            activeAudioCodec,
            canSwitchAudioFor(s),
        )
    }

    private fun codecNameFromMime(mime: String?): String {
        val m = mime?.lowercase().orEmpty()
        return when {
            m.contains("flac") -> "FLAC"
            m.contains("alac") -> "ALAC"
            m.contains("opus") -> "Opus"
            m.contains("mp4a") || m.contains("aac") -> "AAC"
            m.contains("mpeg") || m.contains("mp3") -> "MP3"
            m.contains("vorbis") -> "Vorbis"
            m.contains("wav") -> "WAV"
            m.contains("raw") || m.contains("lpcm") -> "PCM"
            m.contains("ac-3") || m.contains("ec-3") -> "Dolby"
            m.startsWith("audio/") -> "Audio"
            else -> ""
        }
    }

    private fun inferDriveCodecLabel(fileName: String, mimeType: String?): String {
        val fromMime = codecNameFromMime(mimeType)
        if (fromMime.isNotBlank() && fromMime != "Audio") return fromMime
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".flac") -> "FLAC"
            lower.endsWith(".wav") -> "WAV"
            lower.endsWith(".m4a") -> "AAC"
            lower.endsWith(".mp3") -> "MP3"
            lower.endsWith(".opus") || lower.endsWith(".ogg") -> "Opus"
            else -> fromMime
        }
    }

    private fun resolveAudioOptionForPreset(
        streams: YoutubeResolver.Streams,
        preset: Int,
    ): YoutubeResolver.AudioQualityOption? {
        val opts = streams.audioOptions
        if (opts.isEmpty()) return null
        return when (AudioQualityPreset.coerce(preset)) {
            AudioQualityPreset.LOW -> opts.minByOrNull { it.bitrateKbps }
            AudioQualityPreset.MEDIUM -> {
                val middle = if (opts.size >= 3) opts.drop(1).dropLast(1) else opts
                middle.minByOrNull { kotlin.math.abs(it.bitrateKbps - 72) }
                    ?: opts.minByOrNull { kotlin.math.abs(it.bitrateKbps - 72) }
            }
            AudioQualityPreset.HIGH -> {
                opts.firstOrNull { it.itag == 140 }
                    ?: opts.minByOrNull { kotlin.math.abs(it.bitrateKbps - 128) }
            }
            AudioQualityPreset.HIGHEST -> opts.maxByOrNull { it.bitrateKbps }
            else -> {
                val estBps = try {
                    DefaultBandwidthMeter.getSingletonInstance(appCtx).bitrateEstimate
                } catch (_: Throwable) {
                    -1L
                }
                if (estBps in 1L..95_000L) {
                    opts.minByOrNull { kotlin.math.abs(it.bitrateKbps - 128) } ?: opts.first()
                } else {
                    opts.firstOrNull { it.url == streams.audioUrl } ?: opts.first()
                }
            }
        }
    }

    init {
        AppSettingsStore.init(appCtx)
        // Pre-warm Cronet HTTP/3 engine and sync DataStore preferred qualities off main thread.
        scope.launch {
            CronetNetwork.getEngine(appCtx)
            AppSettingsStore.preferredQualityFlow.collect { q ->
                preferredHeight = q
            }
        }
        scope.launch {
            AppSettingsStore.preferredYoutubeAudioQualityFlow.collect { q ->
                preferredYoutubeAudioQuality = q
                if (!currentTrackIsSpotify) {
                    selectedAudioPreset = q
                }
            }
        }
        scope.launch {
            AppSettingsStore.preferredSpotifyAudioQualityFlow.collect { q ->
                preferredSpotifyAudioQuality = q
                if (currentTrackIsSpotify) {
                    selectedAudioPreset = q
                }
            }
        }
        val (initialTs, initialExo, initialDj) = createDeck()
        trackSelector = initialTs
        player = initialExo
        mainDjProcessor = initialDj
        if (initialExo != null) {
            playerView?.player = initialExo
            attachMainPlayerListener(initialExo)
        }
    }

    private fun attachMainPlayerListener(exo: ExoPlayer) {
        val listener = object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (exo === player) mainDjProcessor?.setBeatOrigin(newPosition.positionMs)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (exo !== player) return
                val vid = currentVideoId
                if (vid.isBlank()) return
                val src = activeSource
                if (src.isNotBlank()) failedSources.add(src)
                if (GoogleDriveManager.isDriveVideoKey(vid)) {
                    val httpCause = error.cause as? HttpDataSource.InvalidResponseCodeException
                    if (httpCause?.responseCode == 401) {
                        GoogleDriveManager.clearSession(sessionExpired = true)
                    }
                } else {
                    YoutubeResolver.invalidateCache(vid)
                }
                retrySeekMs = if (exo.currentPosition > 0) exo.currentPosition else retrySeekMs
                resumeAfterRetry = exo.playWhenReady || exo.isPlaying
                if (errorRetries < 6) {
                    errorRetries++
                    mediaReady = false
                    val nextAttempt = errorRetries
                    val errGen = resolveGen
                    onStatus?.invoke("Reconnecting stream… ($nextAttempt/6)")
                    scope.launch(Dispatchers.Main) {
                        delay(450L * nextAttempt.coerceAtMost(3))
                        if (pendingTarget != vid || resolveGen != errGen) return@launch
                        resolving = false
                        startLoad(vid, fresh = false, attempt = nextAttempt, useCache = false)
                    }
                } else {
                    mediaReady = false
                    cancelCrossfade(snapToFull = true)
                    onStatus?.invoke("Couldn't load playback stream. Tap Retry.")
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (exo !== player) return
                applyTrackLoudnessNormalization(currentTrackLoudnessDb)
            }

            override fun onRenderedFirstFrame() {
                if (exo !== player) return
                if (pendingSurfaceSwap) {
                    swapSurfaceToMainPlayer()
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (exo !== player) return
                if (state == Player.STATE_READY) {
                    errorRetries = 0
                    if (!mediaReady) {
                        mediaReady = true
                        val queuedPlay = pendingPlayState
                        val queuedSeek = pendingSeekMs
                        val seekAnchorMs = pendingSeekAnchorMs
                        pendingPlayState = null
                        pendingSeekMs = null
                        pendingSeekAnchorMs = 0L
                        if (queuedSeek != null) {
                            val elapsedWait = if (queuedPlay == true && seekAnchorMs > 0L) {
                                (android.os.SystemClock.elapsedRealtime() - seekAnchorMs).coerceIn(0L, 15_000L)
                            } else 0L
                            val targetMs = (queuedSeek + elapsedWait).coerceAtLeast(0L)
                            val dur = try { exo.duration } catch (_: Throwable) { C.TIME_UNSET }
                            val safeMs = if (dur > 1_000L) targetMs.coerceAtMost(dur - 500L) else targetMs
                            try {
                                if (kotlin.math.abs(exo.currentPosition - safeMs) > 5L) {
                                    exo.seekTo(safeMs.coerceAtLeast(0L))
                                }
                            } catch (_: Throwable) {
                            }
                        }
                        if (queuedPlay != null) {
                            exo.playWhenReady = queuedPlay
                            resumeAfterRetry = queuedPlay
                        }
                    }
                    if (pendingSurfaceSwap) {
                        swapSurfaceToMainPlayer()
                    }
                    val cfSec = pendingCrossfadeSec
                    if (cfSec > 0.0 && outgoingPlayer != null) {
                        pendingCrossfadeSec = 0.0
                        if (exo.playWhenReady) {
                            startEqualPowerCrossfadeRamp(cfSec)
                        } else {
                            cancelCrossfade(snapToFull = true)
                        }
                    } else if (outgoingPlayer == null && (crossfadeInGain < 0.99f || crossfadeActiveNotified)) {
                        pendingCrossfadeSec = 0.0
                        crossfadeInGain = 1.0f
                        applyVolume()
                        setCrossfadeActive(false)
                    }
                } else if (state == Player.STATE_ENDED) {
                    val gen = resolveGen
                    if (endedGen != gen) {
                        endedGen = gen
                        onVideoEnded?.invoke()
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (exo !== player) return

                val isDriveNow = activeSource == "gdrive" || GoogleDriveManager.isDriveVideoKey(currentVideoId)
                val (liveAudioKbps, liveAudioCodec) = readAudioTrackMeta(tracks, isDriveNow)

                val s = currentStreams
                if (s == null) {
                    if (liveAudioKbps > 0) activeAudioKbps = liveAudioKbps
                    if (liveAudioCodec.isNotBlank()) activeAudioCodec = liveAudioCodec
                    if (isDriveNow) {
                        val (driveHeights, driveSelectedH) = extractVideoHeights(tracks)
                        if (driveHeights.isNotEmpty()) {
                            availableHeights = driveHeights
                            if (driveSelectedH > 0) activeLiveHeight = driveSelectedH
                            onQualitiesChanged?.invoke(availableHeights, selectedHeight, activeLiveHeight)
                        }
                    }
                    notifyAudioQualityChanged(null)
                    return
                }

                if (!isAdaptiveManifestStream(s)) {
                    if (liveAudioKbps > 0) activeAudioKbps = liveAudioKbps
                    if (liveAudioCodec.isNotBlank()) activeAudioCodec = liveAudioCodec
                    notifyAudioQualityChanged(s)
                    return
                }

                val genNow = resolveGen
                if (appliedInitialAudioGen != genNow) {
                    val hasAudioTracks = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
                    if (hasAudioTracks) {
                        appliedInitialAudioGen = genNow
                        val audioPref = currentPreferredAudioPreset()
                        selectedAudioPreset = audioPref
                        val (appliedKbps, appliedCodec) = applyAdaptiveAudioPreset(exo, tracks, audioPref)
                        if (appliedKbps > 0) activeAudioKbps = appliedKbps
                        else if (liveAudioKbps > 0) activeAudioKbps = liveAudioKbps
                        if (appliedCodec.isNotBlank()) activeAudioCodec = appliedCodec
                        else if (liveAudioCodec.isNotBlank()) activeAudioCodec = liveAudioCodec
                        notifyAudioQualityChanged(s)
                    }
                } else {
                    if (liveAudioKbps > 0) activeAudioKbps = liveAudioKbps
                    if (liveAudioCodec.isNotBlank()) activeAudioCodec = liveAudioCodec
                    notifyAudioQualityChanged(s)
                }

                val supportedHeights = LinkedHashSet<Int>()
                val allHeights = LinkedHashSet<Int>()
                var currentSelectedH = 0
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        if (fmt.height > 0) {
                            val h = YoutubeResolver.normalizeHeight(fmt.height)
                            allHeights.add(h)
                            if (group.isTrackSupported(i)) {
                                supportedHeights.add(h)
                            }
                            if (group.isTrackSelected(i)) {
                                currentSelectedH = h
                            }
                        }
                    }
                }
                val heights = if (supportedHeights.isNotEmpty()) supportedHeights else allHeights
                if (heights.isNotEmpty()) {
                    val sortedDesc = heights.sortedDescending()
                    if (appliedInitialTrackGen != genNow) {
                        appliedInitialTrackGen = genNow
                        val pref = preferredHeight
                        if (pref > 0) {
                            val matchedH = applyAdaptiveManualHeight(exo, tracks, pref)
                            selectedHeight = if (matchedH > 0) matchedH else (sortedDesc.minByOrNull { kotlin.math.abs(it - pref) } ?: pref)
                            activeLiveHeight = selectedHeight
                        } else {
                            // True Auto ABR: clear locks & size caps so ExoPlayer switches seamlessly.
                            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .clearVideoSizeConstraints()
                                .setForceLowestBitrate(false)
                                .build()
                            selectedHeight = 0
                            activeLiveHeight = currentSelectedH
                        }
                    } else if (preferredHeight == 0 && currentSelectedH > 0) {
                        // Live ABR quality changed — update active height badge in UI!
                        activeLiveHeight = currentSelectedH
                    } else if (currentSelectedH > 0) {
                        activeLiveHeight = currentSelectedH
                    }
                    availableHeights = sortedDesc
                    onQualitiesChanged?.invoke(sortedDesc, selectedHeight, activeLiveHeight)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (exo !== player) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    lastVideoWidth = videoSize.width
                    lastVideoHeight = videoSize.height
                    if (preferredHeight == 0) {
                        val norm = YoutubeResolver.normalizeHeight(videoSize.height)
                        if (norm != activeLiveHeight) {
                            activeLiveHeight = norm
                            if (availableHeights.isNotEmpty()) {
                                onQualitiesChanged?.invoke(availableHeights, selectedHeight, activeLiveHeight)
                            }
                        }
                    }
                    applyResizeMode()
                    onVideoAspectRatioChanged?.invoke(videoSize.width, videoSize.height)
                }
            }
        }
        mainPlayerListener = listener
        exo.addListener(listener)
    }

    private fun releaseOutgoingPlayer() {
        val old = outgoingPlayer
        val oldListener = outgoingListener
        val oldDj = outgoingDjProcessor
        outgoingPlayer = null
        outgoingListener = null
        outgoingDjProcessor = null
        oldDj?.resetFx()
        crossfadeOutGain = 0.0f
        if (pendingSurfaceSwap || (old != null && playerView?.player === old)) {
            swapSurfaceToMainPlayer()
        }
        if (old != null) {
            try {
                if (oldListener != null) old.removeListener(oldListener)
            } catch (_: Throwable) {
            }
            try {
                old.stop()
            } catch (_: Throwable) {
            }
            try {
                old.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** Cancels any active dual-deck crossfade and optionally snaps the main player back to full volume. */
    fun cancelCrossfade(snapToFull: Boolean = true) {
        crossfadeRampJob?.cancel()
        crossfadeRampJob = null
        crossfadeTimeoutJob?.cancel()
        crossfadeTimeoutJob = null
        beatmatchGlideJob?.cancel()
        beatmatchGlideJob = null
        pendingCrossfadeSec = 0.0
        activeAdaptivePlan = null
        val wasActive = outgoingPlayer != null || crossfadeInGain < 0.99f || crossfadeActiveNotified
        releaseOutgoingPlayer()
        mainDjProcessor?.resetFx()
        if (snapToFull) {
            crossfadeInGain = 1.0f
            djTempSpeedMultiplier = 1.0f
            applyEffectivePlaybackSpeed()
            applyVolume()
        }
        if (wasActive) {
            setCrossfadeActive(false)
        }
    }

    /**
     * Applies the exact room-synced DJ transition curves at normalized progress [p] (0..1)
     * and returns Pair(outgoingGain, incomingGain). Shared by auto-crossfade & Manual Mix Deck.
     */
    private fun applyDjTransitionAt(
        p: Double,
        style: Int,
        outDj: DjAudioProcessor?,
        inDj: DjAudioProcessor?,
        outExo: ExoPlayer? = null,
        useBrake: Boolean = false,
    ): Pair<Float, Float> {
        val pc = p.coerceIn(0.0, 1.0)
        val pf = pc.toFloat()
        val angle = pc * (kotlin.math.PI / 2.0)
        var outGain: Float
        var inGain: Float

        when (DjMixStyle.coerce(style)) {
            DjMixStyle.BASS_SWAP -> {
                inGain = kotlin.math.sin(angle).toFloat().coerceIn(0f, 1f)
                outGain = kotlin.math.cos(angle).toFloat().coerceIn(0f, 1f)
                val outBass = when {
                    pf < 0.25f -> -4f * (pf / 0.25f)
                    pf < 0.55f -> -4f - 20f * ((pf - 0.25f) / 0.30f)
                    else -> -24f
                }
                val inBass = when {
                    pf < 0.42f -> -20f
                    pf < 0.72f -> -20f * (1f - (pf - 0.42f) / 0.30f)
                    else -> 0f
                }
                outDj?.lowGainDb = outBass
                outDj?.midGainDb = -3f * pf
                outDj?.highGainDb = 0f
                outDj?.highPassCutoffHz = 0f
                outDj?.lowPassCutoffHz = 0f
                outDj?.echoMix = 0f
                outDj?.reverbMix = 0f

                inDj?.lowGainDb = inBass
                inDj?.midGainDb = 0f
                inDj?.highGainDb = 0f
                inDj?.highPassCutoffHz = 0f
                inDj?.lowPassCutoffHz = 0f
                inDj?.echoMix = 0f
                inDj?.reverbMix = 0f
            }

            DjMixStyle.FILTER_SWEEP -> {
                inGain = kotlin.math.sin(angle).toFloat().coerceIn(0f, 1f)
                outGain = kotlin.math.cos(angle).toFloat().coerceIn(0f, 1f)
                val hpHz = (40.0 * (65.0).pow(pc)).toFloat().coerceIn(40f, 2_600f)
                outDj?.highPassCutoffHz = hpHz
                outDj?.lowPassCutoffHz = 0f
                outDj?.lowGainDb = -10f * pf
                outDj?.echoMix = 0.14f * pf
                outDj?.echoFeedback = 0.35f
                outDj?.reverbMix = 0f

                val lpHz = (750.0 * (25.5).pow(pc)).toFloat().coerceIn(750f, 19_200f)
                inDj?.lowPassCutoffHz = if (pf >= 0.96f) 0f else lpHz
                inDj?.highPassCutoffHz = 0f
                inDj?.lowGainDb = -6f * (1f - pf)
                inDj?.echoMix = 0f
                inDj?.reverbMix = 0f
            }

            DjMixStyle.ECHO_CUT -> {
                inGain = (if (pf < 0.22f) (pf / 0.22f) * 0.65f else (0.65f + 0.35f * ((pf - 0.22f) / 0.78f)))
                    .coerceIn(0f, 1f)
                outGain = (if (pf < 0.58f) 1.0f - 0.15f * (pf / 0.58f) else (0.85f * (1f - (pf - 0.58f) / 0.42f)))
                    .coerceIn(0f, 1f)
                outDj?.echoTimeMs = 360f
                outDj?.echoFeedback = 0.50f
                outDj?.echoMix = (0.58f * (pf / 0.55f).coerceIn(0f, 1f)) * (1f - 0.35f * ((pf - 0.70f).coerceAtLeast(0f) / 0.30f))
                outDj?.highPassCutoffHz = 120f + 950f * pf
                outDj?.lowGainDb = -14f * pf
                outDj?.reverbMix = 0f
                inDj?.resetFx()

                if (useBrake && outExo != null && pf >= 0.62f) {
                    val bp = ((pf - 0.62f) / 0.38f).coerceIn(0f, 1f)
                    val brakeSpeed = (1.0f - 0.88f * bp).coerceIn(0.12f, 1.0f)
                    val brakePitch = (1.0f - 0.52f * bp).coerceIn(0.45f, 1.0f)
                    try {
                        outExo.playbackParameters = PlaybackParameters(brakeSpeed, brakePitch)
                    } catch (_: Throwable) {
                    }
                }
            }

            DjMixStyle.SLOWED_REVERB -> {
                inGain = kotlin.math.sin(angle).toFloat().coerceIn(0f, 1f)
                outGain = kotlin.math.cos(angle).toFloat().coerceIn(0f, 1f)
                val revEnv = kotlin.math.sin(pc * kotlin.math.PI).toFloat().coerceIn(0f, 1f)
                outDj?.reverbMix = 0.46f * revEnv
                outDj?.lowPassCutoffHz = (16_000.0 * (0.20).pow(pc)).toFloat().coerceIn(2_400f, 16_000f)
                outDj?.highPassCutoffHz = 0f
                outDj?.lowGainDb = 2.0f * (1f - pf)

                inDj?.reverbMix = 0.42f * revEnv
                inDj?.lowGainDb = 2.4f * revEnv
                inDj?.highGainDb = -1.5f * revEnv
                inDj?.highPassCutoffHz = 0f
                inDj?.lowPassCutoffHz = 0f
            }

            else -> {
                inGain = kotlin.math.sin(angle).toFloat().coerceIn(0f, 1f)
                outGain = kotlin.math.cos(angle).toFloat().coerceIn(0f, 1f)
                outDj?.resetFx()
                inDj?.resetFx()
            }
        }
        return outGain to inGain
    }

    private fun notifyManualMixState() {
        val readyNow = standbyReady || standbyPlayer?.playbackState == Player.STATE_READY
        onManualMixStateChanged?.invoke(
            manualMixActive,
            readyNow,
            manualDeckBPlaying,
            manualGliding,
            manualCuePending,
            manualDeckBFailed,
            manualMixPos,
        )
    }

    /** Returns Deck A (main) and Deck B (standby) detected BPMs when Auto BPM is enabled. */
    fun readDeckBpms(): Pair<Int, Int> {
        val aBpm = if (djBeatmatchEnabled) (mainDjProcessor?.estimatedBpm?.toInt() ?: 0) else 0
        val bBpm = if (djBeatmatchEnabled) (standbyDjProcessor?.estimatedBpm?.toInt() ?: 0) else 0
        return (if (aBpm in 55..210) aBpm else 0) to (if (bBpm in 55..210) bBpm else 0)
    }

    /** Gently locks Deck B playback tempo to match Deck A's detected BPM when enabled. */
    private fun syncManualDeckBTempo(bExo: ExoPlayer?) {
        if (bExo == null) return
        val ratio = computeBeatmatchMultiplier(
            outBpm = mainDjProcessor?.estimatedBpm ?: 0f,
            inBpm = standbyDjProcessor?.estimatedBpm ?: 0f,
        )
        manualDeckBBeatmatchRatio = ratio
        try {
            bExo.playbackParameters = PlaybackParameters((ratio * deckBCtrl.tempo).coerceIn(0.5f, 1.8f), 1.0f)
        } catch (_: Throwable) {}
    }

    /** Returns Deck A (main) current position and duration in milliseconds. */
    fun readDeckATimeMs(): Pair<Long, Long> {
        val p = player ?: return 0L to 0L
        val pos = try { p.currentPosition.coerceAtLeast(0L) } catch (_: Throwable) { 0L }
        val dur = try { p.duration.takeIf { it > 0L } ?: 0L } catch (_: Throwable) { 0L }
        return pos to dur
    }

    /** Returns Deck B (standby) video ID currently buffered or being resolved. */
    fun readStandbyVideoId(): String = standbyVideoId

    /** Returns Deck B (standby) current position and duration in milliseconds. */
    fun readDeckBTimeMs(): Pair<Long, Long> {
        val p = standbyPlayer ?: return 0L to 0L
        val pos = try { p.currentPosition.coerceAtLeast(0L) } catch (_: Throwable) { 0L }
        val dur = try { p.duration.takeIf { it > 0L } ?: 0L } catch (_: Throwable) { 0L }
        return pos to dur
    }

    /** Returns preferred caption WebVTT URL for Deck A (main), if available. */
    fun readDeckACaptionUrl(): String? = currentStreams?.captions?.firstOrNull()?.url

    /** Returns preferred caption WebVTT URL for Deck B (standby), if available. */
    fun readDeckBCaptionUrl(): String? = standbyStreams?.captions?.firstOrNull()?.url

    /** Seeks Deck B directly to [positionMs] (optionally auto-starting Cue B preview). */
    fun seekManualDeckB(positionMs: Long, videoId: String, isSpotifyTrack: Boolean = false, autoCue: Boolean = false) {
        val bExo = standbyPlayer ?: return
        preparedHighlightCueMs = null
        val dur = try { bExo.duration.takeIf { it > 0L } ?: Long.MAX_VALUE } catch (_: Throwable) { Long.MAX_VALUE }
        val target = positionMs.coerceIn(0L, dur)
        try {
            bExo.seekTo(target)
        } catch (_: Throwable) {
            return
        }
        if (autoCue && !manualDeckBPlaying && videoId.isNotBlank() && videoId != currentVideoId) {
            manualCuePending = false
            manualDeckBFailed = false
            manualMixActive = true
            manualMixVideoId = videoId
            manualDeckBPlaying = true
            if (manualMixPos <= 0.01f) {
                manualDeckBCueAudible = true
                manualGainA = 0.72f
                manualGainB = 0.55f
            }
            syncManualDeckBTempo(bExo)
            try { bExo.playWhenReady = true } catch (_: Throwable) {}
            applyVolume()
            notifyManualMixState()
        }
    }

    fun isManualCueWanted(): Boolean = manualDeckBPlaying || manualCuePending

    private fun isSupportedPlaybackId(videoId: String?): Boolean {
        if (videoId.isNullOrBlank()) return false
        return videoId.length == 11 || GoogleDriveManager.isDriveVideoKey(videoId)
    }

    private fun readAudioTrackMeta(tracks: Tracks, isDriveTrack: Boolean): Pair<Int, String> {
        var kbps = 0
        var codec = ""
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val fmt = group.getTrackFormat(i)
                    if (fmt.bitrate > 0) {
                        kbps = ((fmt.bitrate + 500) / 1000).coerceIn(16, 12_000)
                    }
                    val baseCodec = codecNameFromMime(fmt.sampleMimeType ?: fmt.codecs)
                    codec = if (isDriveTrack && fmt.sampleRate > 0 && baseCodec.isNotBlank()) {
                        val srKHz = if (fmt.sampleRate % 1000 == 0) {
                            "${fmt.sampleRate / 1000} kHz"
                        } else {
                            String.format(java.util.Locale.US, "%.1f kHz", fmt.sampleRate / 1000.0)
                        }
                        "$baseCodec · $srKHz"
                    } else {
                        baseCodec
                    }
                    break
                }
            }
            if (kbps > 0 || codec.isNotBlank()) break
        }
        return kbps to codec
    }

    private fun extractVideoHeights(tracks: Tracks): Pair<List<Int>, Int> {
        val heights = LinkedHashSet<Int>()
        var selectedH = 0
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                val h = YoutubeResolver.normalizeHeight(group.getTrackFormat(i).height)
                if (h > 0) {
                    heights.add(h)
                    if (group.isTrackSelected(i)) selectedH = h
                }
            }
        }
        return heights.sortedDescending() to selectedH
    }

    private fun buildDriveMediaSource(stream: GoogleDriveManager.DrivePlayableStream): MediaSource {
        val httpFactory = CronetNetwork.buildHttpDataSourceFactory(
            context = appCtx,
            userAgent = if (stream.usedPublicFallback) {
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
            } else {
                "WatchParty/1.1.4 (Android)"
            },
            useWebHeaders = false,
            cookieHeader = null,
            extraHeaders = stream.headers,
        )
        val dsFactory = DefaultDataSource.Factory(appCtx, httpFactory)
        val itemMeta = MediaMetadata.Builder()
            .setTitle(stream.title)
            .setArtist("Google Drive")
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(stream.url)
            .setMediaMetadata(itemMeta)
            .build()
        return ProgressiveMediaSource.Factory(dsFactory).createMediaSource(mediaItem)
    }

    /** Pre-buffers Deck B immediately so the Manual Mix Deck slider responds with 0ms lag. */
    fun prepareManualDeckB(videoId: String, isSpotifyTrack: Boolean = false) {
        if (!isSupportedPlaybackId(videoId) || videoId == currentVideoId) {
            notifyManualMixState()
            return
        }
        if (standbyVideoId == videoId && (standbyPlayer != null || standbyJob?.isActive == true)) {
            manualDeckBFailed = false
            notifyManualMixState()
            return
        }
        manualDeckBFailed = false
        prebufferNext(videoId, isSpotifyTrack)
        notifyManualMixState()
    }

    /** Clears stream cache and retries resolving/buffering Deck B after a failed load. */
    fun retryManualDeckB(videoId: String, isSpotifyTrack: Boolean = false) {
        if (!isSupportedPlaybackId(videoId) || videoId == currentVideoId) return
        if (!GoogleDriveManager.isDriveVideoKey(videoId)) {
            YoutubeResolver.invalidateCache(videoId)
        }
        manualDeckBFailed = false
        clearStandbyDeck()
        prebufferNext(videoId, isSpotifyTrack)
        notifyManualMixState()
    }

    /** Restarts Deck B back to its intro cue (or 0:00) for easy re-cueing on the beat. */
    fun restartManualDeckB() {
        val bExo = standbyPlayer ?: return
        try {
            val cueMs = resolveSmartIntroCueMs(standbyVideoId, standbyDjProcessor)
            bExo.seekTo(cueMs)
        } catch (_: Throwable) {}
    }

    /** Toggles live Cue preview on Deck B; if still buffering, auto-starts once STATE_READY hits. */
    fun toggleManualDeckBCue(videoId: String, isSpotifyTrack: Boolean = false) {
        if (videoId.isBlank() || videoId == currentVideoId) return
        if (manualCuePending && standbyVideoId == videoId) {
            manualCuePending = false
            notifyManualMixState()
            return
        }
        if (standbyVideoId != videoId || standbyPlayer == null) {
            manualCuePending = true
            prepareManualDeckB(videoId, isSpotifyTrack)
            return
        }
        val bExo = standbyPlayer ?: return
        val isReadyNow = standbyReady || bExo.playbackState == Player.STATE_READY
        if (!isReadyNow) {
            manualCuePending = !manualCuePending
            notifyManualMixState()
            return
        }
        if (manualDeckBPlaying) {
            try { bExo.playWhenReady = false } catch (_: Throwable) {}
            manualDeckBPlaying = false
            manualDeckBCueAudible = false
            manualCuePending = false
            if (manualMixPos <= 0.01f) {
                manualMixActive = false
                manualGainA = 1.0f
                manualGainB = 0.0f
            }
        } else {
            manualCuePending = false
            manualDeckBFailed = false
            manualMixActive = true
            manualMixVideoId = videoId
            manualDeckBPlaying = true
            if (manualMixPos <= 0.01f) {
                manualDeckBCueAudible = true
                // Gently duck Deck A during Cue B so intro preview cuts cleanly through loud music.
                manualGainA = 0.72f
                manualGainB = 0.55f
            }
            syncManualDeckBTempo(bExo)
            try {
                val cueMs = resolveSmartIntroCueMs(standbyVideoId, standbyDjProcessor)
                if (cueMs > 0L && bExo.currentPosition < 200L) bExo.seekTo(cueMs)
                bExo.playWhenReady = true
            } catch (_: Throwable) {}
        }
        applyVolume()
        notifyManualMixState()
    }

    /** Moves the Deck A ↔ Deck B manual DJ crossfader live at [rawPos] (0f..1f). */
    fun setManualMixPosition(
        rawPos: Float,
        nextVideoId: String,
        isSpotifyTrack: Boolean = false,
        fromGlide: Boolean = false,
    ) {
        updateManualMixFader(
            rawPos = rawPos,
            nextVideoId = nextVideoId,
            isSpotifyTrack = isSpotifyTrack,
            fromLocalGlide = fromGlide,
            remoteGliding = false,
            overrideStyle = null,
        )
    }

    /** Remote DataStream mirror: prepares Deck B (and marks gliding indicator if starting glide). */
    fun applyRemoteManualPrep(
        nextVideoId: String,
        isSpotifyTrack: Boolean,
        style: Int,
        gliding: Boolean,
    ) {
        if (nextVideoId.isBlank() || nextVideoId == currentVideoId) return
        manualGlideJob?.cancel()
        manualGlideJob = null
        manualMixStyle = DjMixStyle.coerce(style)
        manualGliding = gliding
        prepareManualDeckB(nextVideoId, isSpotifyTrack)
    }

    /** Remote DataStream mirror: aligns Deck B Cue state without toggle inversion. */
    fun applyRemoteManualCue(
        videoId: String,
        isSpotifyTrack: Boolean,
        enable: Boolean,
        style: Int,
    ) {
        if (videoId.isBlank() || videoId == currentVideoId) return
        manualGlideJob?.cancel()
        manualGlideJob = null
        manualGliding = false
        manualMixStyle = DjMixStyle.coerce(style)
        if (enable == isManualCueWanted()) {
            notifyManualMixState()
            return
        }
        toggleManualDeckBCue(videoId, isSpotifyTrack)
    }

    /** Remote DataStream mirror: cancels local glide state cleanly without resetting position. */
    fun applyRemoteManualCancelGlide() {
        cancelManualMixGlide()
    }

    /** Remote DataStream mirror: mirrors the DJ crossfader without re-emitting queue pop locally. */
    fun applyRemoteManualMixPosition(
        rawPos: Float,
        nextVideoId: String,
        isSpotifyTrack: Boolean,
        style: Int,
        gliding: Boolean,
    ) {
        updateManualMixFader(
            rawPos = rawPos,
            nextVideoId = nextVideoId,
            isSpotifyTrack = isSpotifyTrack,
            fromLocalGlide = false,
            remoteGliding = gliding,
            overrideStyle = style,
        )
    }

    private fun updateManualMixFader(
        rawPos: Float,
        nextVideoId: String,
        isSpotifyTrack: Boolean,
        fromLocalGlide: Boolean,
        remoteGliding: Boolean,
        overrideStyle: Int?,
    ) {
        if (!fromLocalGlide && manualGlideJob != null) {
            manualGlideJob?.cancel()
            manualGlideJob = null
            applyEffectivePlaybackSpeed()
        }
        val activeGlide = fromLocalGlide || remoteGliding
        if (manualGliding != activeGlide) {
            manualGliding = activeGlide
        }
        val pos = rawPos.coerceIn(0f, 1f)
        if (nextVideoId.isBlank() || nextVideoId == currentVideoId) return

        val effectiveStyle = if (overrideStyle != null) DjMixStyle.coerce(overrideStyle) else djMixStyle
        if (pos <= 0.01f) {
            manualMixPos = 0f
            manualMixStyle = effectiveStyle
            manualGainA = if (manualDeckBCueAudible && manualDeckBPlaying) 0.72f else 1.0f
            manualGainB = if (manualDeckBCueAudible && manualDeckBPlaying) 0.55f else 0.0f
            mainDjProcessor?.resetFx()
            standbyDjProcessor?.resetFx()
            applyEffectivePlaybackSpeed()
            if (!manualDeckBCueAudible) {
                manualMixActive = false
                if (manualDeckBPlaying) {
                    try { standbyPlayer?.playWhenReady = false } catch (_: Throwable) {}
                    manualDeckBPlaying = false
                }
            }
            swapSurfaceToMainPlayer()
            applyVolume()
            notifyManualMixState()
            return
        }

        if (standbyVideoId != nextVideoId || (standbyPlayer == null && standbyJob?.isActive != true)) {
            prepareManualDeckB(nextVideoId, isSpotifyTrack)
        }

        if (!manualMixActive || manualMixPos <= 0.01f) {
            cancelCrossfade(snapToFull = true)
            manualMixActive = true
            manualMixVideoId = nextVideoId
            manualMixStyle = effectiveStyle
            manualDeckBCueAudible = false
            manualCuePending = false
        } else {
            manualMixStyle = effectiveStyle
        }
        manualMixPos = pos

        val bExo = standbyPlayer
        val bReady = bExo != null && (standbyReady || bExo.playbackState == Player.STATE_READY)
        if (bReady && bExo != null && !manualDeckBPlaying) {
            syncManualDeckBTempo(bExo)
            try {
                val cueMs = resolveSmartIntroCueMs(standbyVideoId, standbyDjProcessor)
                if (cueMs > 0L && bExo.currentPosition < 200L) bExo.seekTo(cueMs)
                bExo.playWhenReady = true
                manualDeckBPlaying = true
            } catch (_: Throwable) {}
        }

        val (gainA, gainB) = applyDjTransitionAt(
            p = pos.toDouble(),
            style = manualMixStyle,
            outDj = mainDjProcessor,
            inDj = standbyDjProcessor,
            outExo = if (activeGlide) player else null,
            useBrake = activeGlide && manualMixStyle == DjMixStyle.ECHO_CUT && djBrakeEnabled,
        )
        overlayUserEqOnTransition()
        manualGainA = gainA
        manualGainB = gainB
        applyVolume()

        // Switch video surface smoothly across the 50% midpoint
        try {
            if (pos >= 0.5f && bReady && bExo != null && playerView?.player !== bExo) {
                playerView?.player = bExo
            } else if (pos < 0.5f && player != null && playerView?.player !== player) {
                playerView?.player = player
            }
        } catch (_: Throwable) {}

        notifyManualMixState()

        if (fromLocalGlide && pos >= 0.99f && bReady && standbyVideoId == nextVideoId) {
            completeManualMix()
        }
    }

    /** Called on slider release: drops Deck B seamlessly when released at >= 90%. */
    fun finishManualMixIfReady(nextVideoId: String) {
        if (manualGliding) return
        val bExo = standbyPlayer
        val bReady = bExo != null && (standbyReady || bExo.playbackState == Player.STATE_READY)
        if (manualMixActive && manualMixPos >= 0.90f && bReady && standbyVideoId == nextVideoId) {
            completeManualMix()
        }
    }

    /** One-tap drop: promotes Deck B cleanly from mid-mix (or quick-glides in 1.2s). */
    fun forceDropManualMix(nextVideoId: String, isSpotifyTrack: Boolean = false) {
        if (nextVideoId.isBlank() || nextVideoId == currentVideoId) return
        val bExo = standbyPlayer
        val bReady = bExo != null && (standbyReady || bExo.playbackState == Player.STATE_READY)
        if (manualMixActive && manualMixPos >= 0.85f && bReady && standbyVideoId == nextVideoId) {
            completeManualMix()
        } else {
            startManualMixAutoGlide(nextVideoId, durationSec = 1.5, isSpotifyTrack = isSpotifyTrack)
        }
    }

    /** Promotes an active manual mix Deck B cleanly if Deck A hits natural track end mid-mix. */
    fun completeManualMixIfActive(): Boolean {
        val bExo = standbyPlayer
        val bReady = bExo != null && (standbyReady || bExo.playbackState == Player.STATE_READY)
        if (manualMixActive && bReady && standbyVideoId.isNotBlank()) {
            completeManualMix()
            return true
        }
        return false
    }

    /** Cancels an active Auto-Glide ramp without resetting your current slider position. */
    fun cancelManualMixGlide() {
        manualGlideJob?.cancel()
        manualGlideJob = null
        applyEffectivePlaybackSpeed()
        if (manualGliding) {
            manualGliding = false
            notifyManualMixState()
        }
    }

    /** Automatically glides the manual crossfader from current position to 100% Deck B. */
    fun startManualMixAutoGlide(
        nextVideoId: String,
        durationSec: Double = 4.0,
        isSpotifyTrack: Boolean = false,
    ) {
        if (nextVideoId.isBlank() || nextVideoId == currentVideoId) return
        manualGlideJob?.cancel()
        manualGliding = true
        prepareManualDeckB(nextVideoId, isSpotifyTrack)
        notifyManualMixState()
        val clampedMs = (durationSec.coerceIn(1.5, 12.0) * 1000.0).toLong()
        manualGlideJob = scope.launch(Dispatchers.Main) {
            val waitStart = android.os.SystemClock.elapsedRealtime()
            while (standbyVideoId != nextVideoId || !(standbyReady || standbyPlayer?.playbackState == Player.STATE_READY)) {
                if (manualDeckBFailed || android.os.SystemClock.elapsedRealtime() - waitStart > 6_000L) {
                    manualGliding = false
                    resetManualMix(keepStandby = true)
                    onStatus?.invoke("Deck B buffering failed — please try again")
                    return@launch
                }
                delay(60L)
            }
            val startPos = maxOf(manualMixPos, 0.02f).coerceIn(0.02f, 0.94f)
            val remainingMs = (clampedMs * (1f - startPos)).toLong().coerceAtLeast(600L)
            val rampStart = android.os.SystemClock.elapsedRealtime()
            while (true) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - rampStart).coerceAtLeast(0L)
                val t = (elapsed.toDouble() / remainingMs.toDouble()).coerceIn(0.0, 1.0)
                val pos = (startPos + (1f - startPos) * t.toFloat()).coerceIn(0f, 1f)
                setManualMixPosition(pos, nextVideoId, isSpotifyTrack, fromGlide = true)
                if (pos < 0.99f && manualMixActive && manualGliding) {
                    onManualMixGlideStep?.invoke(pos, nextVideoId, true)
                }
                if (!manualMixActive || !manualGliding || t >= 1.0) break
                delay(33L)
            }
            if (manualGliding) {
                manualGliding = false
                notifyManualMixState()
            }
        }
    }

    /** Resets the manual mix slider back to 100% Deck A without losing buffered Deck B. */
    fun resetManualMix(keepStandby: Boolean = true) {
        manualGlideJob?.cancel()
        manualGlideJob = null
        manualGliding = false
        manualCuePending = false
        manualMixActive = false
        manualMixPos = 0f
        manualGainA = 1.0f
        manualGainB = 0.0f
        manualDeckBCueAudible = false
        manualDeckBPlaying = false
        mainDjProcessor?.resetFx()
        standbyDjProcessor?.resetFx()
        manualDeckBBeatmatchRatio = 1.0f
        if (keepStandby) {
            try {
                standbyPlayer?.playWhenReady = false
                standbyPlayer?.volume = 0f
                standbyPlayer?.playbackParameters = PlaybackParameters.DEFAULT
            } catch (_: Throwable) {}
        }
        applyEffectivePlaybackSpeed()
        swapSurfaceToMainPlayer()
        applyVolume()
        notifyManualMixState()
    }

    /**
     * Promotes a remotely-mirrored Manual Mix Deck B seamlessly when `PlayerCmd.Load` arrives
     * from the leader/DJ, without re-buffering or triggering a redundant local queue pop.
     */
    fun promoteRemoteManualMixIfReady(videoId: String, targetPosMs: Long = 0L): Boolean {
        if (videoId.isBlank() || !(manualMixActive || manualDeckBPlaying)) return false
        val bExo = standbyPlayer ?: return false
        val bReady = standbyReady || bExo.playbackState == Player.STATE_READY
        if (standbyVideoId != videoId || !bReady) return false
        return completeManualMixInternal(
            expectedVideoId = videoId,
            notifyCompletion = false,
            seekToTargetMs = targetPosMs,
        )
    }

    private fun completeManualMix() {
        completeManualMixInternal(
            expectedVideoId = null,
            notifyCompletion = true,
            seekToTargetMs = null,
        )
    }

    private fun completeManualMixInternal(
        expectedVideoId: String?,
        notifyCompletion: Boolean,
        seekToTargetMs: Long?,
    ): Boolean {
        manualGlideJob?.cancel()
        manualGlideJob = null
        manualGliding = false
        manualCuePending = false
        manualDeckBFailed = false
        val targetVid = expectedVideoId ?: standbyVideoId
        if (targetVid.isBlank() || standbyVideoId != targetVid) {
            if (notifyCompletion) resetManualMix(keepStandby = true)
            return false
        }
        val promoted = detachStandbyForPromotion(targetVid) ?: run {
            if (notifyCompletion) resetManualMix(keepStandby = true)
            return false
        }
        val carryBeatmatch = if (djBeatmatchEnabled && kotlin.math.abs(manualDeckBBeatmatchRatio - 1.0f) >= 0.005f) {
            manualDeckBBeatmatchRatio
        } else 1.0f
        manualDeckBBeatmatchRatio = 1.0f
        val oldMain = player
        val oldListener = mainPlayerListener
        val oldDj = mainDjProcessor
        mainPlayerListener = null
        oldDj?.resetFx()
        if (oldMain != null) {
            try { if (oldListener != null) oldMain.removeListener(oldListener) } catch (_: Throwable) {}
            try { oldMain.stop() } catch (_: Throwable) {}
            try { oldMain.release() } catch (_: Throwable) {}
        }
        manualMixActive = false
        manualMixPos = 0f
        manualGainA = 1.0f
        manualGainB = 0.0f
        manualDeckBPlaying = false
        manualDeckBCueAudible = false
        manualMixVideoId = ""
        deckALoopJob?.cancel(); deckALoopJob = null
        deckBLoopJob?.cancel(); deckBLoopJob = null
        deckABrakeJob?.cancel(); deckABrakeJob = null
        deckACtrl = DjDeckControls()
        deckBCtrl = DjDeckControls()
        pendingSurfaceSwap = false
        crossfadeInGain = 1.0f
        crossfadeOutGain = 0.0f
        pendingCrossfadeSec = 0.0
        djTempSpeedMultiplier = carryBeatmatch
        promoted.djProcessor.resetFx()
        applyPromotedDeckAsMain(promoted, autoStartPlay = true, preservePosition = true)
        if (seekToTargetMs != null && seekToTargetMs >= 0L) {
            try {
                if (kotlin.math.abs(promoted.player.currentPosition - seekToTargetMs) > 1_500L) {
                    promoted.player.seekTo(seekToTargetMs)
                }
            } catch (_: Throwable) {}
        }
        swapSurfaceToMainPlayer()
        applyVolume()
        if (kotlin.math.abs(djTempSpeedMultiplier - 1.0f) >= 0.005f) {
            startBeatmatchGlideBack()
        }
        notifyManualMixState()
        if (notifyCompletion) {
            onManualMixCompleted?.invoke(targetVid)
        }
        return true
    }

    private fun startEqualPowerCrossfadeRamp(requestedSec: Double) {
        crossfadeRampJob?.cancel()
        crossfadeTimeoutJob?.cancel()
        crossfadeTimeoutJob = null
        beatmatchGlideJob?.cancel()
        beatmatchGlideJob = null
        swapSurfaceToMainPlayer()
        val out = outgoingPlayer ?: run {
            crossfadeInGain = 1.0f
            mainDjProcessor?.resetFx()
            applyVolume()
            setCrossfadeActive(false)
            return
        }
        val outDj = outgoingDjProcessor
        val inDj = mainDjProcessor
        val style = DjMixStyle.coerce(activeTransitionStyle)
        val useBrake = style == DjMixStyle.ECHO_CUT && djBrakeEnabled
        val outRemainingMs = if (out.duration > 0L) {
            (out.duration - out.currentPosition).coerceAtLeast(800L)
        } else {
            (requestedSec * 1000.0).toLong()
        }
        val durationMs = minOf(
            (requestedSec * 1000.0).toLong().coerceIn(1_000L, 15_000L),
            outRemainingMs.coerceAtLeast(1_000L),
        )
        // Compute optional rough BPM beatmatch multiplier once before ramping
        val targetBeatRatio = activeAdaptivePlan?.speed ?: computeBeatmatchMultiplier(
            outBpm = outDj?.estimatedBpm ?: 0f,
            inBpm = inDj?.estimatedBpm ?: 0f,
        )
        beatmatchStartMultiplier = targetBeatRatio
        if (kotlin.math.abs(targetBeatRatio - 1.0f) >= 0.005f) {
            djTempSpeedMultiplier = targetBeatRatio
            applyEffectivePlaybackSpeed()
        }

        crossfadeRampJob = scope.launch(Dispatchers.Main) {
            val myJob = coroutineContext[kotlinx.coroutines.Job]
            val startAt = android.os.SystemClock.elapsedRealtime()
            try {
                while (true) {
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - startAt).coerceAtLeast(0L)
                    val p = (elapsed.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
                    val pf = p.toFloat()
                    val (outGain, inGain) = applyDjTransitionAt(
                        p = p,
                        style = style,
                        outDj = outDj,
                        inDj = inDj,
                        outExo = out,
                        useBrake = useBrake,
                    )
                    val safeGains = if (activeAdaptivePlan != null)
                        com.watchparty.app.core.dj.AdaptiveMixPlanner.headroom(outGain, inGain)
                    else outGain to inGain
                    crossfadeOutGain = safeGains.first
                    crossfadeInGain = safeGains.second

                    // Gently relax BPM beatmatch multiplier in the second half so track returns seamlessly
                    if (activeAdaptivePlan?.aligned != true && kotlin.math.abs(beatmatchStartMultiplier - 1.0f) >= 0.005f && pf > 0.5f) {
                        val glide = ((pf - 0.5f) / 0.5f).coerceIn(0f, 1f)
                        djTempSpeedMultiplier = beatmatchStartMultiplier + (1.0f - beatmatchStartMultiplier) * glide * 0.65f
                        applyEffectivePlaybackSpeed()
                    }

                    applyVolume()
                    if (p >= 1.0) break
                    delay(33L)
                }
            } finally {
                if (crossfadeRampJob === myJob) {
                    crossfadeRampJob = null
                    crossfadeInGain = 1.0f
                    inDj?.resetFx()
                    releaseOutgoingPlayer()
                    applyVolume()
                    setCrossfadeActive(false)
                    if (kotlin.math.abs(djTempSpeedMultiplier - 1.0f) >= 0.005f) {
                        startBeatmatchGlideBack()
                    }
                }
            }
        }
    }

    private fun applyAdaptiveManualHeight(exo: ExoPlayer, tracks: Tracks, targetHeight: Int): Int {
        var matchedGroup: Tracks.Group? = null
        var matchedIdx = -1
        var matchedHeight = 0
        var bestDiff = Int.MAX_VALUE
        var bestSupported = false
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                val rawH = group.getTrackFormat(i).height
                if (rawH <= 0) continue
                val supported = group.isTrackSupported(i)
                val normH = YoutubeResolver.normalizeHeight(rawH)
                val diff = kotlin.math.abs(normH - targetHeight)
                val betterSupport = supported && !bestSupported
                val sameSupportAndCloser = (supported == bestSupported) && diff < bestDiff
                if (betterSupport || sameSupportAndCloser) {
                    bestSupported = supported
                    bestDiff = diff
                    matchedGroup = group
                    matchedIdx = i
                    matchedHeight = normH
                }
            }
        }
        if (matchedGroup == null || matchedIdx < 0) return 0
        val override = TrackSelectionOverride(matchedGroup.mediaTrackGroup, matchedIdx)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .setForceLowestBitrate(false)
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .addOverride(override)
            .build()
        return matchedHeight
    }

    private fun applyAdaptiveAudioPreset(
        exo: ExoPlayer,
        tracks: Tracks,
        preset: Int,
    ): Pair<Int, String> {
        data class AudioTrackCandidate(
            val group: Tracks.Group,
            val index: Int,
            val bitrateBps: Int,
            val codec: String,
            val supported: Boolean,
        )
        val all = ArrayList<AudioTrackCandidate>()
        var currentKbps = 0
        var currentCodec = ""
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val fmt = group.getTrackFormat(i)
                val bps = fmt.bitrate.takeIf { it > 0 } ?: 128_000
                val codec = codecNameFromMime(fmt.sampleMimeType ?: fmt.codecs)
                if (group.isTrackSelected(i)) {
                    currentKbps = ((bps + 500) / 1000).coerceIn(16, 512)
                    currentCodec = codec
                }
                all.add(
                    AudioTrackCandidate(
                        group = group,
                        index = i,
                        bitrateBps = bps,
                        codec = codec,
                        supported = group.isTrackSupported(i),
                    ),
                )
            }
        }
        val clamped = AudioQualityPreset.coerce(preset)
        if (all.isEmpty()) {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .setMaxAudioBitrate(Int.MAX_VALUE)
                .setPreferredAudioMimeTypes(
                    if (YoutubeResolver.preferOpusHigh) MimeTypes.AUDIO_OPUS else MimeTypes.AUDIO_AAC,
                    if (YoutubeResolver.preferOpusHigh) MimeTypes.AUDIO_AAC else MimeTypes.AUDIO_OPUS,
                )
                .build()
            return currentKbps to currentCodec
        }

        val pool = all.filter { it.supported }.ifEmpty { all }.sortedBy { it.bitrateBps }
        val chosen = when (clamped) {
            AudioQualityPreset.AUTO -> {
                val estBps = try {
                    DefaultBandwidthMeter.getSingletonInstance(appCtx).bitrateEstimate
                } catch (_: Throwable) {
                    -1L
                }
                if (estBps in 1L..95_000L) {
                    pool.minByOrNull { kotlin.math.abs(it.bitrateBps - 128_000) } ?: pool.last()
                } else {
                    pool.maxWithOrNull(
                        compareBy<AudioTrackCandidate> { it.bitrateBps }
                            .thenBy {
                                if (YoutubeResolver.preferOpusHigh) it.codec == "Opus" else it.codec == "AAC"
                            },
                    ) ?: pool.last()
                }
            }
            AudioQualityPreset.LOW -> pool.first()
            AudioQualityPreset.MEDIUM -> {
                val midPool = if (pool.size >= 3) pool.drop(1).dropLast(1) else pool
                midPool.minByOrNull { kotlin.math.abs(it.bitrateBps - 72_000) } ?: pool[pool.size / 3]
            }
            AudioQualityPreset.HIGH -> {
                pool.minByOrNull { kotlin.math.abs(it.bitrateBps - 128_000) }
                    ?: pool[((pool.size - 1) * 2) / 3]
            }
            else -> pool.last()
        }

        val override = TrackSelectionOverride(chosen.group.mediaTrackGroup, chosen.index)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setMaxAudioBitrate(Int.MAX_VALUE)
            .addOverride(override)
            .build()
        val chosenKbps = ((chosen.bitrateBps + 500) / 1000).coerceIn(16, 512)
        return chosenKbps to chosen.codec
    }

    /** Updates active track source (YouTube vs Spotify) and switches audio preference seamlessly. */
    fun setTrackSource(isSpotify: Boolean) {
        val changed = currentTrackIsSpotify != isSpotify
        currentTrackIsSpotify = isSpotify
        val targetPreset = currentPreferredAudioPreset()
        val presetChanged = selectedAudioPreset != targetPreset
        selectedAudioPreset = targetPreset
        if ((changed || presetChanged) && mediaReady && currentStreams != null) {
            applyAudioPresetLive(targetPreset)
        } else {
            notifyAudioQualityChanged()
        }
    }

    /** Switches audio quality live (Auto / Low / Normal / High / Highest) for YouTube or Spotify. */
    fun selectAudioQuality(preset: Int, isSpotify: Boolean) {
        val clamped = AudioQualityPreset.coerce(preset)
        currentTrackIsSpotify = isSpotify
        if (isSpotify) {
            preferredSpotifyAudioQuality = clamped
        } else {
            preferredYoutubeAudioQuality = clamped
        }
        selectedAudioPreset = clamped
        AppSettingsStore.setPreferredAudioQuality(appCtx, isSpotify, clamped)
        applyAudioPresetLive(clamped)
    }

    private fun applyAudioPresetLive(preset: Int) {
        val p = player
        val s = currentStreams
        if (p == null || s == null) {
            notifyAudioQualityChanged(s)
            return
        }
        if (isAdaptiveManifestStream(s)) {
            val (kbps, codec) = applyAdaptiveAudioPreset(p, p.currentTracks, preset)
            if (kbps > 0) activeAudioKbps = kbps
            if (codec.isNotBlank()) activeAudioCodec = codec
            notifyAudioQualityChanged(s)
            return
        }

        if (s.audioOptions.isNotEmpty()) {
            val chosenAudio = resolveAudioOptionForPreset(s, preset)
            val currentVideoOpt = s.qualities.firstOrNull {
                !it.videoUrl.isNullOrBlank() && (it.height == activeLiveHeight || it.height == selectedHeight)
            } ?: s.qualities.firstOrNull { !it.videoUrl.isNullOrBlank() }

            if (chosenAudio != null && currentVideoOpt != null && !currentVideoOpt.videoUrl.isNullOrBlank()) {
                if (chosenAudio.url == selectedAudioOptionUrl) {
                    activeAudioKbps = chosenAudio.bitrateKbps
                    activeAudioCodec = chosenAudio.codec
                    notifyAudioQualityChanged(s)
                    return
                }
                val resumeMs = p.currentPosition.coerceAtLeast(0L)
                val wasPlaying = p.playWhenReady
                try {
                    val newSource = buildSourceForOption(s, currentVideoOpt, preset)
                    if (resumeMs > 0L) {
                        p.setMediaSource(newSource, resumeMs)
                    } else {
                        p.setMediaSource(newSource, true)
                    }
                    p.playWhenReady = wasPlaying
                    p.prepare()
                    notifyAudioQualityChanged(s)
                } catch (_: Throwable) {
                    onStatus?.invoke("Couldn't switch audio quality — please try again")
                }
                return
            }
        }
        notifyAudioQualityChanged(s)
    }

    fun load(videoId: String) {
        if (videoId.isBlank()) return
        if (videoId == currentVideoId && (mediaReady || resolving)) return
        if (manualMixActive || manualGliding || manualCuePending) resetManualMix(keepStandby = true)
        cancelCrossfade(snapToFull = true)
        val promoted = detachStandbyForPromotion(videoId)
        if (promoted != null) {
            val oldMain = player
            val oldListener = mainPlayerListener
            mainPlayerListener = null
            if (oldMain != null) {
                try {
                    if (oldListener != null) oldMain.removeListener(oldListener)
                } catch (_: Throwable) {
                }
                try {
                    if (playerView?.player === oldMain) playerView.player = null
                } catch (_: Throwable) {
                }
                try {
                    oldMain.stop()
                } catch (_: Throwable) {
                }
                try {
                    oldMain.release()
                } catch (_: Throwable) {
                }
            }
            pendingSurfaceSwap = false
            crossfadeInGain = 1.0f
            crossfadeOutGain = 0.0f
            pendingCrossfadeSec = 0.0
            applyPromotedDeckAsMain(promoted, autoStartPlay = false)
            swapSurfaceToMainPlayer()
            return
        }
        clearStandbyDeck()
        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    /**
     * Loads [videoId] on a fresh ExoPlayer deck (or promotes the pre-buffered standby deck
     * immediately with 0ms buffering delay!) while keeping the current track playing
     * seamlessly in an audio-only outgoing deck and blending them with an equal-power
     * cosine/sine crossfade over [crossfadeSec] seconds.
     */
    internal fun loadWithCrossfade(videoId: String, crossfadeSec: Double, startAtMs: Long = 0L,
        adaptivePlan: com.watchparty.app.core.dj.AdaptiveMixPlan? = null) {
        if (videoId.isBlank()) return
        if (videoId == currentVideoId && (mediaReady || resolving)) return
        val currentExo = player
        val canOverlap = crossfadeSec >= 0.8 &&
            startAtMs <= 90_000L &&
            currentExo != null &&
            mediaReady &&
            currentExo.playWhenReady &&
            currentExo.playbackState == Player.STATE_READY

        if (!canOverlap) {
            load(videoId)
            return
        }

        // Release any older outgoing deck before promoting currentExo -> outgoingPlayer
        if (manualMixActive || manualGliding || manualCuePending) resetManualMix(keepStandby = true)
        cancelCrossfade(snapToFull = false)

        val promoted = detachStandbyForPromotion(videoId)
        val newTs: DefaultTrackSelector?
        val newExo: ExoPlayer?
        val newDj: DjAudioProcessor
        if (promoted != null) {
            newTs = promoted.trackSelector
            newExo = promoted.player
            newDj = promoted.djProcessor
        } else {
            clearStandbyDeck()
            val created = createDeck(isStandby = false)
            newTs = created.first
            newExo = created.second
            newDj = created.third
        }
        if (newExo == null) {
            load(videoId)
            return
        }

        // Detach main listener & audio focus from retiring deck so Android never pauses it
        // when the new deck claims audio focus.
        try {
            mainPlayerListener?.let { currentExo!!.removeListener(it) }
        } catch (_: Throwable) {
        }
        try {
            currentExo!!.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ false,
            )
        } catch (_: Throwable) {
        }

        outgoingPlayer = currentExo
        outgoingDjProcessor = mainDjProcessor
        activeAdaptivePlan = adaptivePlan?.takeIf { it.valid() }
        activeTransitionStyle = activeAdaptivePlan?.style ?: djMixStyle
        val finishEarlyOutgoing: () -> Unit = {
            crossfadeTimeoutJob?.cancel()
            crossfadeTimeoutJob = null
            crossfadeRampJob?.cancel()
            crossfadeRampJob = null
            pendingCrossfadeSec = 0.0
            releaseOutgoingPlayer()
            crossfadeInGain = 1.0f
            applyVolume()
            setCrossfadeActive(false)
        }
        val outListener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    finishEarlyOutgoing()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                finishEarlyOutgoing()
            }
        }
        outgoingListener = outListener
        try {
            currentExo!!.addListener(outListener)
        } catch (_: Throwable) {
        }

        crossfadeOutGain = 1.0f
        crossfadeInGain = 0.0f
        val clampedCfSec = crossfadeSec.coerceIn(1.0, 15.0)
        pendingCrossfadeSec = clampedCfSec
        // Keep the retiring video visible on PlayerView until the incoming deck hits STATE_READY,
        // avoiding a 1-2s black flash while resolving/buffering the next track.
        pendingSurfaceSwap = true

        if (promoted != null) {
            if (startAtMs > 0L) {
                recentInternalSeekMs = startAtMs.coerceAtLeast(0L)
                recentInternalSeekAtMs = android.os.SystemClock.elapsedRealtime()
                // Do not seek again when the standby is already positioned at the pinned cue.
                try {
                    if (kotlin.math.abs(newExo.currentPosition - recentInternalSeekMs) > 5L) {
                        newExo.seekTo(recentInternalSeekMs)
                    }
                } catch (_: Throwable) {}
            }
            applyPromotedDeckAsMain(promoted, autoStartPlay = true, preservePosition = startAtMs > 0L)
            setCrossfadeActive(true)
            val alreadyReady = newExo.playbackState == Player.STATE_READY
            if (alreadyReady) {
                // Zero-delay crossfade! Standby deck is already pre-buffered up to ~45s.
                pendingCrossfadeSec = 0.0
                startEqualPowerCrossfadeRamp(clampedCfSec)
                return
            }
            // Standby deck is partially buffered; safety watchdog covers slow networks.
            scheduleCrossfadeTimeoutWatchdog()
            return
        }

        trackSelector = newTs
        player = newExo
        mainDjProcessor = newDj
        attachMainPlayerListener(newExo)
        applyVolume()
        onActiveExoPlayerChanged?.invoke(newExo)
        setCrossfadeActive(true)
        scheduleCrossfadeTimeoutWatchdog()

        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    private fun scheduleCrossfadeTimeoutWatchdog() {
        crossfadeTimeoutJob?.cancel()
        crossfadeTimeoutJob = scope.launch(Dispatchers.Main) {
            delay(7_000L)
            if (outgoingPlayer != null && crossfadeRampJob?.isActive != true) {
                val steps = 12
                for (i in 1..steps) {
                    crossfadeOutGain = (1f - i.toFloat() / steps.toFloat()).coerceAtLeast(0f)
                    applyVolume()
                    delay(45L)
                }
                releaseOutgoingPlayer()
                crossfadeInGain = 1.0f
                pendingCrossfadeSec = 0.0
                applyVolume()
                setCrossfadeActive(false)
            }
        }
    }

    /** Pre-warms stream/metadata resolution for the next queued video or Drive file. */
    fun preloadNext(videoId: String?) {
        if (!isSupportedPlaybackId(videoId) || videoId == currentVideoId) return
        val nonNullId = videoId ?: return
        if (GoogleDriveManager.isDriveVideoKey(nonNullId)) {
            val fid = GoogleDriveManager.extractDriveFileId(nonNullId) ?: return
            if (GoogleDriveManager.getAccessTokenOrNull() != null &&
                GoogleDriveManager.getCachedFile(fid) == null
            ) {
                scope.launch(Dispatchers.IO) {
                    GoogleDriveManager.fetchFileMeta(fid)
                }
            }
            return
        }
        YoutubeResolver.preload(nonNullId)
    }

    private fun failStandbyBuffer(gen: Long, videoId: String) {
        if (standbyGen == gen && standbyVideoId == videoId) {
            standbyJob = null
            standbyVideoId = ""
            manualCuePending = false
            manualDeckBFailed = true
            notifyManualMixState()
        }
    }

    private fun createStandbyPlayerListener(
        sExo: ExoPlayer,
        gen: Long,
        isDrive: Boolean,
        adaptive: Boolean,
        prefH: Int,
        prefAudio: Int,
    ): Player.Listener = object : Player.Listener {
        private var appliedAdaptiveVideo = false
        private var appliedAdaptiveAudio = false

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (sExo === standbyPlayer && standbyGen == gen) standbyDjProcessor?.setBeatOrigin(newPosition.positionMs)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (sExo !== standbyPlayer || standbyGen != gen) return
            if (state == Player.STATE_READY) {
                standbyReady = true
                if (manualCuePending && standbyVideoId.isNotBlank()) {
                    manualCuePending = false
                    toggleManualDeckBCue(standbyVideoId, standbyIsSpotify)
                } else if (manualMixActive && manualMixPos > 0.01f && !manualDeckBPlaying) {
                    syncManualDeckBTempo(sExo)
                    try {
                        val cueMs = resolveSmartIntroCueMs(standbyVideoId, standbyDjProcessor)
                        if (cueMs > 0L && sExo.currentPosition < 200L) sExo.seekTo(cueMs)
                        sExo.playWhenReady = true
                        manualDeckBPlaying = true
                        if (manualMixPos >= 0.5f && playerView?.player !== sExo) {
                            playerView?.player = sExo
                        }
                    } catch (_: Throwable) {}
                    notifyManualMixState()
                } else {
                    notifyManualMixState()
                }
            } else if (state == Player.STATE_ENDED) {
                standbyReady = false
                manualDeckBPlaying = false
                if (manualDeckBCueAudible && !manualMixActive) {
                    manualDeckBCueAudible = false
                    manualGainA = 1.0f
                    manualGainB = 0.0f
                    applyVolume()
                }
                notifyManualMixState()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (sExo !== standbyPlayer || standbyGen != gen) return
            if (isDrive) {
                val (kbps, codec) = readAudioTrackMeta(tracks, isDriveTrack = true)
                if (kbps > 0) standbyAudioKbps = kbps
                if (codec.isNotBlank()) standbyAudioCodec = codec
                val (heights, selectedH) = extractVideoHeights(tracks)
                if (heights.isNotEmpty()) {
                    standbyHeightsDesc = heights
                    if (selectedH > 0) standbyActiveHeight = selectedH
                }
                return
            }
            if (!adaptive) return
            if (!appliedAdaptiveAudio) {
                val hasAudio = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
                if (hasAudio) {
                    appliedAdaptiveAudio = true
                    val (kbps, codec) = applyAdaptiveAudioPreset(sExo, tracks, prefAudio)
                    if (kbps > 0) standbyAudioKbps = kbps
                    if (codec.isNotBlank()) standbyAudioCodec = codec
                }
            }
            if (!appliedAdaptiveVideo) {
                val hSet = LinkedHashSet<Int>()
                for (g in tracks.groups) {
                    if (g.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until g.length) {
                        val h = g.getTrackFormat(i).height
                        if (h > 0) hSet.add(YoutubeResolver.normalizeHeight(h))
                    }
                }
                if (hSet.isNotEmpty()) {
                    appliedAdaptiveVideo = true
                    val sorted = hSet.sortedDescending()
                    standbyHeightsDesc = sorted
                    if (prefH > 0) {
                        val matchedH = applyAdaptiveManualHeight(sExo, tracks, prefH)
                        standbySelectedHeight = if (matchedH > 0) matchedH else (sorted.minByOrNull { kotlin.math.abs(it - prefH) } ?: prefH)
                        standbyActiveHeight = standbySelectedHeight
                    } else {
                        standbySelectedHeight = 0
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (sExo !== standbyPlayer || standbyGen != gen) return
            manualDeckBFailed = true
            manualCuePending = false
            clearStandbyDeck()
            notifyManualMixState()
        }
    }

    /**
     * Pre-downloads & buffers the next queued song (YouTube, Spotify, or Google Drive)
     * on a silent standby ExoPlayer deck ~20 seconds before crossfade/playback starts,
     * eliminating buffering lag during track switches and Manual Mix / Crossfade transitions.
     */
    fun prebufferNext(videoId: String?, isSpotifyTrack: Boolean = false, highlightPreload: Boolean = false) {
        if (!isSupportedPlaybackId(videoId)) {
            clearStandbyDeck()
            return
        }
        val nonNullId = videoId ?: return
        if (nonNullId == currentVideoId) return
        if (nonNullId == standbyVideoId && (standbyPlayer != null || standbyJob?.isActive == true)) {
            return
        }
        clearStandbyDeck()
        standbyVideoId = nonNullId
        standbyIsSpotify = isSpotifyTrack
        val isDrive = GoogleDriveManager.isDriveVideoKey(nonNullId)
        val gen = ++standbyGen
        standbyJob = scope.launch(Dispatchers.IO) {
            try {
                // Prefetch SponsorBlock music_offtopic segments in parallel so Deck B intro skip is ready before mixing
                if (djSmartSkipEnabled && !isDrive) {
                    launch {
                        com.watchparty.app.core.dj.SmartSkipResolver.prefetch(nonNullId)
                    }
                }
                AppSettingsStore.awaitLoaded()
                val prefH = AppSettingsStore.getPreferredQuality(appCtx)
                val prefAudio = AppSettingsStore.getPreferredAudioQuality(appCtx, isSpotify = isSpotifyTrack)
                if (standbyGen != gen || standbyVideoId != nonNullId || currentVideoId == nonNullId) return@launch

                if (isDrive) {
                    val driveId = GoogleDriveManager.extractDriveFileId(nonNullId)
                    val resolved = if (driveId != null) {
                        GoogleDriveManager.resolvePlayableStream(driveId).getOrNull()
                    } else null
                    if (driveId == null || resolved == null) {
                        withContext(Dispatchers.Main) { failStandbyBuffer(gen, nonNullId) }
                        return@launch
                    }
                    if (standbyGen != gen || standbyVideoId != nonNullId || currentVideoId == nonNullId) return@launch
                    val inferredCodec = inferDriveCodecLabel(resolved.title, resolved.mimeType)
                    val source = buildDriveMediaSource(resolved)
                    withContext(Dispatchers.Main) {
                        if (standbyGen != gen || standbyVideoId != nonNullId || currentVideoId == nonNullId) return@withContext
                        val (sTs, sExo, sDj) = createDeck(isStandby = true, highlightPreload = highlightPreload)
                        if (sExo == null) {
                            failStandbyBuffer(gen, nonNullId)
                            return@withContext
                        }
                        try {
                            sExo.trackSelectionParameters = sExo.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .clearVideoSizeConstraints()
                                .setForceLowestBitrate(false)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
                                .build()
                            val listener = createStandbyPlayerListener(
                                sExo = sExo,
                                gen = gen,
                                isDrive = true,
                                adaptive = false,
                                prefH = prefH,
                                prefAudio = prefAudio,
                            )
                            standbyTrackSelector = sTs
                            standbyDjProcessor = sDj
                            standbyPlayer = sExo
                            standbyListener = listener
                            standbyStreams = null
                            standbyDriveTitle = resolved.title
                            standbySourceName = "gdrive"
                            standbyReady = false
                            standbyHeightsDesc = emptyList()
                            standbySelectedHeight = 0
                            standbyActiveHeight = 0
                            standbyAudioPreset = prefAudio
                            standbyAudioKbps = 0
                            standbyAudioCodec = inferredCodec
                            standbyAudioUrl = null

                            sExo.addListener(listener)
                            sExo.volume = 0f
                            sExo.playWhenReady = false
                            sExo.setMediaSource(source, /* resetPosition = */ true)
                            sExo.prepare()
                        } catch (_: Throwable) {
                            try { sExo.release() } catch (_: Throwable) {}
                            if (standbyGen == gen) {
                                manualDeckBFailed = true
                                manualCuePending = false
                                clearStandbyDeck()
                                notifyManualMixState()
                            }
                        }
                    }
                    return@launch
                }

                val streams = try {
                    YoutubeResolver.resolveStreams(nonNullId)
                } catch (_: Throwable) {
                    null
                }
                if (streams == null || !streams.playable() || !streams.error.isNullOrBlank()) {
                    withContext(Dispatchers.Main) { failStandbyBuffer(gen, nonNullId) }
                    return@launch
                }
                if (standbyGen != gen || standbyVideoId != nonNullId || currentVideoId == nonNullId) return@launch

                withContext(Dispatchers.Main) {
                    if (standbyGen != gen || standbyVideoId != nonNullId || currentVideoId == nonNullId) return@withContext
                    val (sTs, sExo, sDj) = createDeck(isStandby = true, highlightPreload = highlightPreload)
                    if (sExo == null) return@withContext
                    try {
                        val heightsDesc = streams.qualities.map { it.height }
                        val initialHeight = pickTargetMp4Height(heightsDesc)
                        val initialOption = streams.qualities.firstOrNull { it.height == initialHeight }
                            ?: streams.qualities.minByOrNull { it.height }

                        val adaptive = isAdaptiveManifestStream(streams)
                        val chosenHeights = if (adaptive) emptyList() else heightsDesc
                        val chosenSelectedH = if (adaptive) {
                            prefH
                        } else {
                            if (prefH == 0) 0 else (initialOption?.height ?: 0)
                        }
                        val chosenActiveH = if (adaptive) 0 else (initialOption?.height ?: 0)

                        sExo.trackSelectionParameters = sExo.trackSelectionParameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                            .clearVideoSizeConstraints()
                            .setForceLowestBitrate(false)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
                            .build()

                        val mediaInfo = buildStandbySourceInfo(
                            streams = streams,
                            option = if (!adaptive) initialOption else null,
                            audioPreset = prefAudio,
                        )
                        val listener = createStandbyPlayerListener(
                            sExo = sExo,
                            gen = gen,
                            isDrive = false,
                            adaptive = adaptive,
                            prefH = prefH,
                            prefAudio = prefAudio,
                        )

                        standbyTrackSelector = sTs
                        standbyDjProcessor = sDj
                        standbyPlayer = sExo
                        standbyListener = listener
                        standbyStreams = streams
                        standbyDriveTitle = null
                        standbySourceName = streams.source
                        standbyReady = false
                        standbyHeightsDesc = chosenHeights
                        standbySelectedHeight = chosenSelectedH
                        standbyActiveHeight = chosenActiveH
                        standbyAudioPreset = prefAudio
                        standbyAudioKbps = mediaInfo.audioKbps
                        standbyAudioCodec = mediaInfo.audioCodec
                        standbyAudioUrl = mediaInfo.audioUrl

                        sExo.addListener(listener)
                        sExo.volume = 0f
                        sExo.playWhenReady = false
                        sExo.setMediaSource(mediaInfo.source, /* resetPosition = */ true)
                        sExo.prepare()
                    } catch (_: Throwable) {
                        try { sExo.release() } catch (_: Throwable) {}
                        if (standbyGen == gen) {
                            manualDeckBFailed = true
                            manualCuePending = false
                            clearStandbyDeck()
                            notifyManualMixState()
                        }
                    }
                }
            } catch (_: Throwable) {
                withContext(Dispatchers.Main) { failStandbyBuffer(gen, nonNullId) }
            }
        }
    }

    /** Releases the standby deck if the next queued song changed or was removed. */
    fun clearStandbyIfNot(expectedNextVideoId: String?) {
        // Never tear down an audible in-progress mix or active Auto-Glide on a queue flicker.
        if ((manualMixActive && manualMixPos > 0.05f) || manualGliding) {
            return
        }
        if (standbyVideoId != expectedNextVideoId) {
            manualDeckBFailed = false
        }
        if (standbyVideoId.isNotBlank() && standbyVideoId != expectedNextVideoId) {
            clearStandbyDeck()
        }
    }

    /** Stops and releases any pre-buffered standby ExoPlayer deck cleanly. */
    fun clearStandbyDeck() {
        preparedHighlightCueMs = null
        if (manualMixActive || manualGliding || manualCuePending) {
            resetManualMix(keepStandby = false)
        }
        standbyGen++
        standbyJob?.cancel()
        standbyJob = null
        val old = standbyPlayer
        val oldListener = standbyListener
        standbyPlayer = null
        standbyTrackSelector = null
        standbyDjProcessor = null
        standbyListener = null
        standbyVideoId = ""
        standbyStreams = null
        standbyDriveTitle = null
        standbySourceName = ""
        standbyReady = false
        standbyHeightsDesc = emptyList()
        standbySelectedHeight = 0
        standbyActiveHeight = 0
        standbyAudioPreset = 0
        standbyAudioKbps = 0
        standbyAudioCodec = ""
        standbyAudioUrl = null
        standbyIsSpotify = false
        if (old != null) {
            try {
                if (oldListener != null) old.removeListener(oldListener)
            } catch (_: Throwable) {
            }
            try {
                old.stop()
            } catch (_: Throwable) {
            }
            try {
                old.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun detachStandbyForPromotion(videoId: String): PromotedStandbyDeck? {
        val sExo = standbyPlayer ?: return null
        val isDrive = GoogleDriveManager.isDriveVideoKey(videoId)
        val sStreams = standbyStreams
        if (!isDrive && sStreams == null) return null
        if (standbyVideoId != videoId) return null
        if (sExo.playbackState == Player.STATE_IDLE || sExo.playbackState == Player.STATE_ENDED) {
            clearStandbyDeck()
            return null
        }
        val oldListener = standbyListener
        val promoted = PromotedStandbyDeck(
            videoId = videoId,
            trackSelector = standbyTrackSelector,
            djProcessor = standbyDjProcessor ?: DjAudioProcessor().also { configureDjAnalysisFlags(it) },
            player = sExo,
            streams = sStreams,
            driveTitle = standbyDriveTitle,
            sourceName = standbySourceName,
            heightsDesc = standbyHeightsDesc,
            selectedHeight = standbySelectedHeight,
            activeLiveHeight = standbyActiveHeight,
            audioPreset = standbyAudioPreset,
            audioKbps = standbyAudioKbps,
            audioCodec = standbyAudioCodec,
            audioUrl = standbyAudioUrl,
            isSpotify = standbyIsSpotify,
        )
        // Clear standby references without stopping/releasing sExo!
        preparedHighlightCueMs = null
        standbyGen++
        standbyJob?.cancel()
        standbyJob = null
        standbyPlayer = null
        standbyTrackSelector = null
        standbyDjProcessor = null
        standbyListener = null
        standbyVideoId = ""
        standbyStreams = null
        standbyDriveTitle = null
        standbySourceName = ""
        standbyReady = false
        standbyHeightsDesc = emptyList()
        standbySelectedHeight = 0
        standbyActiveHeight = 0
        standbyAudioPreset = 0
        standbyAudioKbps = 0
        standbyAudioCodec = ""
        standbyAudioUrl = null
        standbyIsSpotify = false
        try {
            if (oldListener != null) sExo.removeListener(oldListener)
        } catch (_: Throwable) {
        }
        return promoted
    }

    private fun applyPromotedDeckAsMain(
        promoted: PromotedStandbyDeck,
        autoStartPlay: Boolean,
        preservePosition: Boolean = false,
    ) {
        val sExo = promoted.player
        try {
            sExo.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                !voiceCallActive,
            )
        } catch (_: Throwable) {
        }
        try {
            sExo.setHandleAudioBecomingNoisy(true)
        } catch (_: Throwable) {
        }

        val gen = ++resolveGen
        endedGen = -1L
        resolving = false
        pendingTarget = promoted.videoId
        currentVideoId = promoted.videoId
        currentTrackIsSpotify = promoted.isSpotify
        currentStreams = promoted.streams
        activeSource = promoted.sourceName
        availableHeights = promoted.heightsDesc
        selectedHeight = promoted.selectedHeight
        activeLiveHeight = promoted.activeLiveHeight
        selectedAudioPreset = promoted.audioPreset
        activeAudioKbps = promoted.audioKbps
        activeAudioCodec = promoted.audioCodec
        selectedAudioOptionUrl = promoted.audioUrl
        hasCaptionsTrack = promoted.streams?.captions?.isNotEmpty() == true
        appliedInitialTrackGen = if (promoted.heightsDesc.isNotEmpty()) gen else -1L
        appliedInitialAudioGen = if (promoted.audioKbps > 0 || promoted.audioCodec.isNotBlank()) gen else -1L
        pendingPlayState = null
        pendingSeekMs = null
        pendingSeekAnchorMs = 0L
        errorRetries = 0
        retrySeq = 0
        retrySeekMs = 0L
        failedSources.clear()
        microSyncMultiplier = 1.0f
        mediaReady = sExo.playbackState == Player.STATE_READY

        releaseLoudnessEnhancer()
        trackSelector = promoted.trackSelector
        mainDjProcessor = promoted.djProcessor
        configureDjAnalysisFlags(mainDjProcessor)
        player = sExo
        attachMainPlayerListener(sExo)
        applyTrackLoudnessNormalization(promoted.streams?.loudnessDb)
        applyVolume()
        applyEffectivePlaybackSpeed()

        if (autoStartPlay) {
            if (!preservePosition) {
                try {
                    val cueMs = resolveSmartIntroCueMs(promoted.videoId, promoted.djProcessor)
                    if (cueMs > 0L) {
                        sExo.seekTo(cueMs)
                    } else if (sExo.currentPosition > 500L) {
                        sExo.seekTo(0L)
                    }
                } catch (_: Throwable) {
                }
            }
            sExo.playWhenReady = true
            resumeAfterRetry = true
        } else {
            resumeAfterRetry = false
        }

        onActiveExoPlayerChanged?.invoke(sExo)
        val resolvedTitle = promoted.streams?.title ?: promoted.driveTitle
        val resolvedAuthor = promoted.streams?.author ?: if (promoted.driveTitle != null) "Google Drive" else null
        resolvedTitle?.takeIf { it.isNotBlank() }?.let { title ->
            onTitleResolved?.invoke(promoted.videoId, title)
        }
        ActivePlayerBridge.updateMetadata(resolvedTitle, resolvedAuthor)
        onCaptionsAvailabilityChanged?.invoke(hasCaptionsTrack, captionsEnabled)
        onStatus?.invoke("")
        if (promoted.heightsDesc.isNotEmpty()) {
            onQualitiesChanged?.invoke(promoted.heightsDesc, selectedHeight, activeLiveHeight)
        } else if (promoted.streams == null) {
            onQualitiesChanged?.invoke(emptyList(), 0, 0)
        }
        notifyAudioQualityChanged(promoted.streams)
    }

    fun retry() {
        val vid = currentVideoId
        if (vid.isBlank()) return
        cancelCrossfade(snapToFull = true)
        if (!GoogleDriveManager.isDriveVideoKey(vid)) {
            YoutubeResolver.invalidateCache(vid)
            YoutubeResolver.rotateVisitorData()
        }
        failedSources.clear()
        retrySeq = (retrySeq + 1) % 6
        errorRetries = 0
        val curMs = player?.currentPosition?.takeIf { it > 0L } ?: retrySeekMs
        retrySeekMs = curMs
        resumeAfterRetry = true
        resolving = false
        startLoad(vid, fresh = false, attempt = retrySeq, useCache = false)
    }

    /**
     * Switches video quality: `height == 0` activates true Auto (ABR) mode;
     * `height > 0` locks to the selected resolution without losing playback position.
     */
    fun selectQuality(height: Int) {
        val p = player ?: return
        val s = currentStreams ?: return
        val targetPref = height.coerceAtLeast(0)
        preferredHeight = targetPref
        AppSettingsStore.setPreferredQuality(appCtx, targetPref)

        if (isAdaptiveManifestStream(s)) {
            if (targetPref == 0) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .clearVideoSizeConstraints()
                    .setForceLowestBitrate(false)
                    .build()
                selectedHeight = 0
                onQualitiesChanged?.invoke(availableHeights, 0, activeLiveHeight)
            } else {
                val matchedHeight = applyAdaptiveManualHeight(p, p.currentTracks, targetPref)
                if (matchedHeight > 0) {
                    selectedHeight = matchedHeight
                    activeLiveHeight = matchedHeight
                    onQualitiesChanged?.invoke(availableHeights, selectedHeight, activeLiveHeight)
                }
            }
            return
        }

        // MP4 fallback (Adaptive/Muxed): pick smart target if Auto (0), or exact option if manual.
        val resolvedHeight = if (targetPref == 0) {
            pickSmartAutoHeight(availableHeights)
        } else {
            s.qualities.minByOrNull { kotlin.math.abs(it.height - targetPref) }?.height ?: targetPref
        }
        val option = s.qualities.firstOrNull { it.height == resolvedHeight } ?: return

        val newSelectedState = if (targetPref == 0) 0 else option.height
        if (newSelectedState == selectedHeight && activeLiveHeight == option.height) return

        val resumeMs = p.currentPosition.coerceAtLeast(0L)
        val wasPlaying = p.playWhenReady
        try {
            val newSource = buildSourceForOption(s, option)
            selectedHeight = newSelectedState
            activeLiveHeight = option.height
            if (resumeMs > 0L) {
                p.setMediaSource(newSource, resumeMs)
            } else {
                p.setMediaSource(newSource, true)
            }
            p.playWhenReady = wasPlaying
            p.prepare()
            onQualitiesChanged?.invoke(availableHeights, selectedHeight, activeLiveHeight)
        } catch (_: Throwable) {
            onStatus?.invoke("Couldn't switch to ${option.height}p — try another quality")
        }
    }

    /** Must be called on the Main thread. */
    private fun startLoad(videoId: String, fresh: Boolean, attempt: Int, useCache: Boolean) {
        if (resolving && videoId == pendingTarget) return
        val newVideo = fresh || videoId != currentVideoId
        if (fresh) {
            errorRetries = 0
            retrySeekMs = 0L
            resumeAfterRetry = false
            failedSources.clear()
        }
        if (newVideo) {
            currentVideoId = videoId
            activeSource = ""
            currentStreams = null
            availableHeights = emptyList()
            selectedHeight = preferredHeight
            activeLiveHeight = 0
            appliedInitialAudioGen = -1L
            selectedAudioOptionUrl = null
            selectedAudioPreset = currentPreferredAudioPreset()
            activeAudioKbps = 0
            activeAudioCodec = ""
            hasCaptionsTrack = false
            pendingPlayState = null
            pendingSeekMs = null
            retrySeq = 0
            retrySeekMs = 0L
            resumeAfterRetry = false
            failedSources.clear()
            onQualitiesChanged?.invoke(emptyList(), selectedHeight, 0)
            notifyAudioQualityChanged(null)
            onCaptionsAvailabilityChanged?.invoke(false, captionsEnabled)
        }
        val p = player
        val pv = playerView
        if (p == null || pv == null) {
            cancelCrossfade(snapToFull = true)
            onStatus?.invoke("Couldn't initialize video player.")
            return
        }
        val gen = ++resolveGen
        endedGen = -1L
        resolving = true
        pendingTarget = videoId
        mediaReady = false
        onStatus?.invoke("Loading video…")
        pv.visibility = View.VISIBLE
        if (!pendingSurfaceSwap) {
            pv.player = p
        }
        p.stop()
        p.clearMediaItems()
        scope.launch { doResolve(videoId, attempt, useCache, gen) }
    }

    private suspend fun doResolve(videoId: String, attempt: Int, useCache: Boolean, gen: Long) {
        try {
            AppSettingsStore.awaitLoaded()
            preferredHeight = AppSettingsStore.getPreferredQuality(appCtx)
            preferredYoutubeAudioQuality = AppSettingsStore.getPreferredAudioQuality(appCtx, isSpotify = false)
            preferredSpotifyAudioQuality = AppSettingsStore.getPreferredAudioQuality(appCtx, isSpotify = true)
            selectedAudioPreset = currentPreferredAudioPreset()
            if (pendingTarget != videoId || resolveGen != gen) return
            if (GoogleDriveManager.isDriveVideoKey(videoId)) {
                resolveDriveMedia(videoId, gen)
                return
            }
            val skipSnapshot = synchronized(failedSources) { failedSources.toSet() }
            var streams: YoutubeResolver.Streams? = null
            var lastErr: String? = null
            val maxTries = if (useCache) 1 else 2
            for (tryN in 0 until maxTries) {
                if (pendingTarget != videoId || resolveGen != gen) return
                val a = attempt + tryN
                val s = try {
                    if (useCache && tryN == 0 && skipSnapshot.isEmpty()) {
                        YoutubeResolver.resolveStreams(videoId)
                    } else {
                        YoutubeResolver.resolveStreams(videoId, a, skipSnapshot)
                    }
                } catch (t: Throwable) {
                    lastErr = t.message
                    null
                }
                if (s != null && s.playable() && s.error.isNullOrBlank()) {
                    streams = s
                    break
                }
                lastErr = s?.error ?: lastErr
                if (tryN < maxTries - 1) delay(350L)
            }
            if (pendingTarget != videoId || resolveGen != gen) return

            if (streams != null) {
                val resolvedTitle = streams.title
                val resolvedSource = streams.source
                withContext(Dispatchers.Main) {
                    if (pendingTarget != videoId || resolveGen != gen) return@withContext
                    if (!resolvedTitle.isNullOrBlank()) {
                        onTitleResolved?.invoke(videoId, resolvedTitle)
                    }
                    ActivePlayerBridge.updateMetadata(streams.title, streams.author)
                    val p = player
                    if (p == null) {
                        cancelCrossfade(snapToFull = true)
                        onStatus?.invoke("Video player is not ready.")
                        return@withContext
                    }
                    try {
                        currentStreams = streams
                        activeSource = resolvedSource

                        hasCaptionsTrack = streams.captions.isNotEmpty()
                        onCaptionsAvailabilityChanged?.invoke(hasCaptionsTrack, captionsEnabled)

                        val heightsDesc = streams.qualities.map { it.height }
                        val initialHeight = pickTargetMp4Height(heightsDesc)
                        val initialOption = streams.qualities.firstOrNull { it.height == initialHeight }
                            ?: streams.qualities.minByOrNull { it.height }

                        if (isAdaptiveManifestStream(streams)) {
                            availableHeights = emptyList()
                            selectedHeight = preferredHeight
                            activeLiveHeight = 0
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .clearVideoSizeConstraints()
                                .setForceLowestBitrate(false)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
                                .build()
                        } else {
                            availableHeights = heightsDesc
                            selectedHeight = if (preferredHeight == 0) 0 else (initialOption?.height ?: 0)
                            activeLiveHeight = initialOption?.height ?: 0
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .clearVideoSizeConstraints()
                                .setForceLowestBitrate(false)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captionsEnabled)
                                .build()
                        }

                        val source = if (initialOption != null && !isAdaptiveManifestStream(streams)) {
                            buildSourceForOption(streams, initialOption)
                        } else {
                            buildSource(streams)
                        }

                        val queuedPlay = pendingPlayState
                        val queuedSeek = pendingSeekMs
                        val seekAnchorMs = pendingSeekAnchorMs
                        pendingPlayState = null
                        pendingSeekMs = null
                        pendingSeekAnchorMs = 0L
                        var startPosMs = (queuedSeek ?: retrySeekMs).coerceAtLeast(0L)
                        if (queuedSeek != null && queuedPlay == true && seekAnchorMs > 0L) {
                            startPosMs += (android.os.SystemClock.elapsedRealtime() - seekAnchorMs).coerceIn(0L, 15_000L)
                        }
                        retrySeekMs = 0L
                        var shouldPlay = queuedPlay ?: resumeAfterRetry
                        if (queuedPlay != null) {
                            resumeAfterRetry = queuedPlay
                        }

                        mediaReady = true
                        microSyncMultiplier = 1.0f
                        applyTrackLoudnessNormalization(streams.loudnessDb)
                        applyVolume()
                        applyEffectivePlaybackSpeed()
                        if (startPosMs > 0L) {
                            p.setMediaSource(source, startPosMs)
                        } else {
                            p.setMediaSource(source, /* resetPosition = */ true)
                        }
                        p.playWhenReady = shouldPlay
                        p.prepare()
                        onStatus?.invoke("")
                        if (heightsDesc.isNotEmpty()) {
                            onQualitiesChanged?.invoke(heightsDesc, selectedHeight, activeLiveHeight)
                        }
                        notifyAudioQualityChanged(streams)
                    } catch (_: Throwable) {
                        if (resolvedSource.isNotBlank()) failedSources.add(resolvedSource)
                        YoutubeResolver.invalidateCache(videoId)
                        errorRetries++
                        if (errorRetries < 6) {
                            val next = errorRetries
                            onStatus?.invoke("Reconnecting stream… ($next/6)")
                            resolving = false
                            startLoad(videoId, fresh = false, attempt = next, useCache = false)
                        } else {
                            mediaReady = false
                            cancelCrossfade(snapToFull = true)
                            onStatus?.invoke("Couldn't load playback stream. Tap Retry.")
                        }
                    }
                }
            } else {
                if (errorRetries < 2) {
                    errorRetries++
                    val next = errorRetries
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId || resolveGen != gen) return@withContext
                        onStatus?.invoke("Retrying stream… ($next/2)")
                    }
                    delay(500L)
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId || resolveGen != gen) return@withContext
                        resolving = false
                        startLoad(videoId, fresh = false, attempt = next, useCache = false)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId || resolveGen != gen) return@withContext
                        mediaReady = false
                        cancelCrossfade(snapToFull = true)
                        onStatus?.invoke(errorText(lastErr))
                    }
                }
            }
        } finally {
            if (resolveGen == gen) resolving = false
        }
    }

    private suspend fun resolveDriveMedia(videoId: String, gen: Long) {
        val driveId = GoogleDriveManager.extractDriveFileId(videoId)
        if (driveId == null) {
            withContext(Dispatchers.Main) {
                if (pendingTarget != videoId || resolveGen != gen) return@withContext
                mediaReady = false
                cancelCrossfade(snapToFull = true)
                onStatus?.invoke("Invalid Google Drive file link.")
            }
            return
        }

        // Brief retry window covers the ~250ms Drive auto-share permission call when owner plays a private file.
        var streamRes = GoogleDriveManager.resolvePlayableStream(driveId)
        if (streamRes.isFailure) {
            val retryDelays = longArrayOf(900L, 1_300L)
            for (waitMs in retryDelays) {
                if (pendingTarget != videoId || resolveGen != gen) return
                delay(waitMs)
                if (pendingTarget != videoId || resolveGen != gen) return
                streamRes = GoogleDriveManager.resolvePlayableStream(driveId)
                if (streamRes.isSuccess) break
            }
        }
        if (pendingTarget != videoId || resolveGen != gen) return

        val stream = streamRes.getOrNull()
        if (stream == null) {
            val msg = streamRes.exceptionOrNull()?.message.orEmpty()
            withContext(Dispatchers.Main) {
                if (pendingTarget != videoId || resolveGen != gen) return@withContext
                mediaReady = false
                cancelCrossfade(snapToFull = true)
                onStatus?.invoke(msg.ifBlank { "Couldn't load Google Drive file. Tap Retry." })
            }
            return
        }

        val title = stream.title.ifBlank { "Google Drive Media" }
        val inferredCodec = inferDriveCodecLabel(title, stream.mimeType)

        withContext(Dispatchers.Main) {
            if (pendingTarget != videoId || resolveGen != gen) return@withContext
            onTitleResolved?.invoke(videoId, title)
            ActivePlayerBridge.updateMetadata(title, "Google Drive")
            val p = player
            if (p == null) {
                cancelCrossfade(snapToFull = true)
                onStatus?.invoke("Video player is not ready.")
                return@withContext
            }
            try {
                currentStreams = null
                activeSource = "gdrive"
                availableHeights = emptyList()
                selectedHeight = 0
                activeLiveHeight = 0
                activeAudioKbps = 0
                activeAudioCodec = inferredCodec
                hasCaptionsTrack = false
                onCaptionsAvailabilityChanged?.invoke(false, captionsEnabled)
                notifyAudioQualityChanged(null)

                val source = buildDriveMediaSource(stream)

                val queuedPlay = pendingPlayState
                val queuedSeek = pendingSeekMs
                val seekAnchorMs = pendingSeekAnchorMs
                pendingPlayState = null
                pendingSeekMs = null
                pendingSeekAnchorMs = 0L
                var startPosMs = (queuedSeek ?: retrySeekMs).coerceAtLeast(0L)
                if (queuedSeek != null && queuedPlay == true && seekAnchorMs > 0L) {
                    startPosMs += (android.os.SystemClock.elapsedRealtime() - seekAnchorMs).coerceIn(0L, 15_000L)
                }
                retrySeekMs = 0L
                val shouldPlay = queuedPlay ?: resumeAfterRetry
                if (queuedPlay != null) {
                    resumeAfterRetry = queuedPlay
                }

                mediaReady = true
                microSyncMultiplier = 1.0f
                applyTrackLoudnessNormalization(null)
                applyVolume()
                applyEffectivePlaybackSpeed()
                if (startPosMs > 0L) {
                    p.setMediaSource(source, startPosMs)
                } else {
                    p.setMediaSource(source, /* resetPosition = */ true)
                }
                p.playWhenReady = shouldPlay
                p.prepare()
                onStatus?.invoke("")
            } catch (_: Throwable) {
                mediaReady = false
                cancelCrossfade(snapToFull = true)
                onStatus?.invoke("Couldn't start Google Drive stream. Tap Retry.")
            }
        }
    }

    private fun errorText(reason: String?): String {
        val r = reason ?: "Stream unavailable"
        return when {
            r.lowercase().contains("removed") || r.lowercase().contains("unavailable") ||
                r.lowercase().contains("private") ->
                "This video is unavailable. Try another video."
            YoutubeResolver.isBotBlock(r) ->
                "YouTube blocked playback on this network — tap Retry or sign in to YouTube once."
            else -> "Couldn't load video (${r.take(55)}). Tap Retry."
        }
    }

    private fun buildHttpFactory(streams: YoutubeResolver.Streams): HttpDataSource.Factory {
        return CronetNetwork.buildHttpDataSourceFactory(
            context = appCtx,
            userAgent = streams.userAgent,
            useWebHeaders = streams.useWebHeaders,
            cookieHeader = streams.cookieHeader,
        )
    }

    private fun buildChunkedDataSourceFactory(streams: YoutubeResolver.Streams): DataSource.Factory {
        val httpFactory = buildHttpFactory(streams)
        return DataSource.Factory { YoutubeChunkedDataSource(httpFactory.createDataSource()) }
    }

    private fun buildHlsDataSourceFactory(streams: YoutubeResolver.Streams): DataSource.Factory {
        return DefaultDataSource.Factory(appCtx, buildHttpFactory(streams))
    }

    private fun buildMediaItem(url: String, streams: YoutubeResolver.Streams): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(streams.title ?: "Watch Party")
            .setArtist(streams.author ?: "YouTube Sync")
            .build()
        return MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(meta)
            .build()
    }

    private fun attachCaptions(
        baseSource: MediaSource,
        streams: YoutubeResolver.Streams,
    ): MediaSource {
        if (streams.captions.isEmpty()) return baseSource
        val subFactory = SingleSampleMediaSource.Factory(buildHlsDataSourceFactory(streams))
            .setTreatLoadErrorsAsEndOfStream(true)
        val subtitleSources = streams.captions.map { cap ->
            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(cap.url))
                .setMimeType(MimeTypes.TEXT_VTT)
                .setLanguage(cap.languageCode)
                .setLabel(cap.label)
                .setSelectionFlags(0)
                .build()
            subFactory.createMediaSource(subConfig, C.TIME_UNSET)
        }
        return MergingMediaSource(
            /* adjustPeriodTimeOffsets = */ true,
            /* clipDurations = */ true,
            baseSource,
            *subtitleSources.toTypedArray(),
        )
    }

    private fun buildSourceForOption(
        streams: YoutubeResolver.Streams,
        option: YoutubeResolver.QualityOption,
        audioPreset: Int = selectedAudioPreset,
    ): MediaSource {
        val dsFactory = buildChunkedDataSourceFactory(streams)
        val chosenAudio = resolveAudioOptionForPreset(streams, audioPreset)
        val resolvedAudioUrl = chosenAudio?.url ?: streams.audioUrl
        val base = when {
            !option.videoUrl.isNullOrBlank() && !resolvedAudioUrl.isNullOrBlank() -> {
                selectedAudioOptionUrl = resolvedAudioUrl
                if (chosenAudio != null) {
                    activeAudioKbps = chosenAudio.bitrateKbps
                    activeAudioCodec = chosenAudio.codec
                }
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(option.videoUrl, streams))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(resolvedAudioUrl, streams))
                MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    video,
                    audio,
                )
            }
            !option.muxedUrl.isNullOrBlank() -> {
                selectedAudioOptionUrl = null
                ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(option.muxedUrl, streams))
            }
            else -> buildSource(streams, audioPreset)
        }
        return attachCaptions(base, streams)
    }

    private fun buildSource(
        streams: YoutubeResolver.Streams,
        audioPreset: Int = selectedAudioPreset,
    ): MediaSource {
        val hlsUrl = streams.hlsUrl?.takeIf { it.isNotBlank() }
        val dashUrl = streams.dashUrl?.takeIf { it.isNotBlank() }
        val videoUrl = streams.videoUrl?.takeIf { it.isNotBlank() }
        val chosenAudio = resolveAudioOptionForPreset(streams, audioPreset)
        val audioUrl = (chosenAudio?.url ?: streams.audioUrl)?.takeIf { it.isNotBlank() }
        val muxedUrl = streams.muxedUrl?.takeIf { it.isNotBlank() }
        val base = when {
            hlsUrl != null -> {
                selectedAudioOptionUrl = null
                val hlsFactory = buildHlsDataSourceFactory(streams)
                HlsMediaSource.Factory(hlsFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(buildMediaItem(hlsUrl, streams))
            }
            dashUrl != null -> {
                selectedAudioOptionUrl = null
                val dashFactory = buildHlsDataSourceFactory(streams)
                DashMediaSource.Factory(dashFactory)
                    .createMediaSource(buildMediaItem(dashUrl, streams))
            }
            videoUrl != null && audioUrl != null -> {
                selectedAudioOptionUrl = audioUrl
                if (chosenAudio != null) {
                    activeAudioKbps = chosenAudio.bitrateKbps
                    activeAudioCodec = chosenAudio.codec
                }
                val dsFactory = buildChunkedDataSourceFactory(streams)
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(videoUrl, streams))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(audioUrl, streams))
                MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    video,
                    audio,
                )
            }
            muxedUrl != null -> {
                selectedAudioOptionUrl = null
                val dsFactory = buildChunkedDataSourceFactory(streams)
                ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(muxedUrl, streams))
            }
            else -> throw IllegalStateException("No playable stream URL")
        }
        return attachCaptions(base, streams)
    }

    /**
     * Side-effect-free MediaSource builder for the standby pre-buffer deck so preparing
     * the upcoming track never mutates the currently playing track's audio/video badge state.
     */
    private fun buildStandbySourceInfo(
        streams: YoutubeResolver.Streams,
        option: YoutubeResolver.QualityOption?,
        audioPreset: Int,
    ): StandbyMediaInfo {
        val chosenAudio = resolveAudioOptionForPreset(streams, audioPreset)
        if (option != null) {
            val dsFactory = buildChunkedDataSourceFactory(streams)
            val resolvedAudioUrl = chosenAudio?.url ?: streams.audioUrl
            if (!option.videoUrl.isNullOrBlank() && !resolvedAudioUrl.isNullOrBlank()) {
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(option.videoUrl, streams))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(resolvedAudioUrl, streams))
                val merged = MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    video,
                    audio,
                )
                return StandbyMediaInfo(
                    source = attachCaptions(merged, streams),
                    audioUrl = resolvedAudioUrl,
                    audioKbps = chosenAudio?.bitrateKbps ?: 0,
                    audioCodec = chosenAudio?.codec.orEmpty(),
                )
            }
            if (!option.muxedUrl.isNullOrBlank()) {
                val muxed = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(option.muxedUrl, streams))
                return StandbyMediaInfo(
                    source = attachCaptions(muxed, streams),
                    audioUrl = null,
                    audioKbps = 0,
                    audioCodec = "",
                )
            }
        }
        val hlsUrl = streams.hlsUrl?.takeIf { it.isNotBlank() }
        val dashUrl = streams.dashUrl?.takeIf { it.isNotBlank() }
        val videoUrl = streams.videoUrl?.takeIf { it.isNotBlank() }
        val audioUrl = (chosenAudio?.url ?: streams.audioUrl)?.takeIf { it.isNotBlank() }
        val muxedUrl = streams.muxedUrl?.takeIf { it.isNotBlank() }
        return when {
            hlsUrl != null -> {
                val hls = HlsMediaSource.Factory(buildHlsDataSourceFactory(streams))
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(buildMediaItem(hlsUrl, streams))
                StandbyMediaInfo(attachCaptions(hls, streams), null, 0, "")
            }
            dashUrl != null -> {
                val dash = DashMediaSource.Factory(buildHlsDataSourceFactory(streams))
                    .createMediaSource(buildMediaItem(dashUrl, streams))
                StandbyMediaInfo(attachCaptions(dash, streams), null, 0, "")
            }
            videoUrl != null && audioUrl != null -> {
                val dsFactory = buildChunkedDataSourceFactory(streams)
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(videoUrl, streams))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(buildMediaItem(audioUrl, streams))
                val merged = MergingMediaSource(true, true, video, audio)
                StandbyMediaInfo(
                    source = attachCaptions(merged, streams),
                    audioUrl = audioUrl,
                    audioKbps = chosenAudio?.bitrateKbps ?: 0,
                    audioCodec = chosenAudio?.codec.orEmpty(),
                )
            }
            muxedUrl != null -> {
                val muxed = ProgressiveMediaSource.Factory(buildChunkedDataSourceFactory(streams))
                    .createMediaSource(buildMediaItem(muxedUrl, streams))
                StandbyMediaInfo(attachCaptions(muxed, streams), null, 0, "")
            }
            else -> throw IllegalStateException("No playable stream URL")
        }
    }

    private fun isReadyForControl(): Boolean = mediaReady && pendingTarget == currentVideoId

    fun play(t: Double, advanceWhileLoading: Boolean = true) {
        val tMs = (t * 1000.0).toLong().coerceAtLeast(0L)
        if (!isReadyForControl()) {
            pendingPlayState = true
            pendingSeekMs = tMs
            // Only compensate resolve elapsed time for mid-song resumes/joins;
            // fresh 0:00 loads start cleanly from 0:00 instead of skipping the intro or desyncing peers.
            pendingSeekAnchorMs = if (advanceWhileLoading && tMs >= 1_500L) android.os.SystemClock.elapsedRealtime() else 0L
            return
        }
        val p = player ?: return
        endedGen = -1L
        val recentlySoughtSame = recentInternalSeekMs >= 0L &&
            (android.os.SystemClock.elapsedRealtime() - recentInternalSeekAtMs) < 350L &&
            kotlin.math.abs(recentInternalSeekMs - tMs) <= 450L
        recentInternalSeekMs = -1L
        val deltaMs = kotlin.math.abs(p.currentPosition - tMs)
        if (!recentlySoughtSame && (deltaMs > 600L || (tMs == 0L && p.currentPosition > 500L))) {
            p.seekTo(tMs)
        }
        p.playWhenReady = true
        resumeAfterRetry = true
    }

    fun pause(t: Double) {
        val tMs = (t * 1000.0).toLong().coerceAtLeast(0L)
        microSyncMultiplier = 1.0f
        if (manualMixActive || manualGliding || manualCuePending) resetManualMix(keepStandby = true)
        cancelCrossfade(snapToFull = true)
        if (!isReadyForControl()) {
            pendingPlayState = false
            pendingSeekMs = tMs
            pendingSeekAnchorMs = 0L
            return
        }
        val p = player ?: return
        if (kotlin.math.abs(p.currentPosition - tMs) > 500L) {
            p.seekTo(tMs)
        }
        applyEffectivePlaybackSpeed()
        p.playWhenReady = false
        resumeAfterRetry = false
    }

    fun pauseAtEnd() {
        pendingPlayState = false
        pendingSeekAnchorMs = 0L
        resumeAfterRetry = false
        microSyncMultiplier = 1.0f
        if (manualMixActive || manualGliding || manualCuePending) resetManualMix(keepStandby = true)
        cancelCrossfade(snapToFull = true)
        try {
            applyEffectivePlaybackSpeed()
            player?.playWhenReady = false
        } catch (_: Throwable) {
        }
    }

    fun seek(t: Double) {
        val tMs = (t * 1000.0).toLong().coerceAtLeast(0L)
        microSyncMultiplier = 1.0f
        cancelCrossfade(snapToFull = true)
        if (!isReadyForControl()) {
            pendingSeekMs = tMs
            pendingSeekAnchorMs = if (pendingPlayState == true) android.os.SystemClock.elapsedRealtime() else 0L
            return
        }
        val p = player ?: return
        endedGen = -1L
        applyEffectivePlaybackSpeed()
        p.seekTo(tMs)
    }

    private fun applyVolume() {
        try {
            val normGain = if (volumeNormalizationEnabled) loudnessAttenuationGain else 1.0f
            val base = if (userMuted) 0f else (musicVolume * voiceDuckFactor * normGain).coerceIn(0f, 1f)
            val aGain = (if (manualMixActive) manualGainA else crossfadeInGain) * deckACtrl.fader
            player?.volume = (base * aGain).coerceIn(0f, 1f)
            outgoingPlayer?.volume = (base * crossfadeOutGain).coerceIn(0f, 1f)
            if (manualMixActive) {
                standbyPlayer?.volume = (base * manualGainB * deckBCtrl.fader).coerceIn(0f, 1f)
            }
        } catch (_: Throwable) {
        }
    }

    fun setVolumeNormalizationEnabled(enabled: Boolean) {
        volumeNormalizationEnabled = enabled
        applyTrackLoudnessNormalization(currentTrackLoudnessDb)
        applyVolume()
    }

    /**
     * Spotify-style LUFS Volume Normalization:
     * - Overly loud modern videos/trailers (loudnessDb > +0.5 dB) are smoothly attenuated so
     *   intros never blast or drown out live voice chat.
     * - Quiet older songs (loudnessDb < -1.5 dB) receive a clean, distortion-free boost via
     *   Android's native LoudnessEnhancer (capped at +4.5 dB).
     */
    private fun applyTrackLoudnessNormalization(loudnessDb: Float?) {
        currentTrackLoudnessDb = loudnessDb
        if (!volumeNormalizationEnabled || loudnessDb == null) {
            loudnessAttenuationGain = 1.0f
            applyLoudnessEnhancerGainMb(0)
            return
        }
        when {
            loudnessDb > 0.5f -> {
                loudnessAttenuationGain = 10.0.pow(-loudnessDb.toDouble() / 20.0).toFloat().coerceIn(0.75f, 1.0f)
                applyLoudnessEnhancerGainMb(0)
            }
            loudnessDb < -3.5f -> {
                loudnessAttenuationGain = 1.0f
                val boostMb = (((-loudnessDb) - 3.0f) * 75f).toInt().coerceIn(0, 250)
                applyLoudnessEnhancerGainMb(boostMb)
            }
            else -> {
                loudnessAttenuationGain = 1.0f
                applyLoudnessEnhancerGainMb(0)
            }
        }
    }

    private fun applyLoudnessEnhancerGainMb(targetGainMb: Int) {
        val p = player
        val sessionId = try {
            p?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
        } catch (_: Throwable) {
            C.AUDIO_SESSION_ID_UNSET
        }
        if (targetGainMb <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) {
            releaseLoudnessEnhancer()
            return
        }
        try {
            if (loudnessEnhancer == null || loudnessEnhancerSessionId != sessionId) {
                releaseLoudnessEnhancer()
                loudnessEnhancer = LoudnessEnhancer(sessionId)
                loudnessEnhancerSessionId = sessionId
            }
            loudnessEnhancer?.setTargetGain(targetGainMb)
            loudnessEnhancer?.enabled = true
        } catch (_: Throwable) {
            releaseLoudnessEnhancer()
        }
    }

    private fun releaseLoudnessEnhancer() {
        try {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = null
        loudnessEnhancerSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    fun setMusicVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        musicVolume = clamped
        userMuted = clamped <= 0.005f
        applyVolume()
    }

    /**
     * Smoothly ducks or restores local ExoPlayer music volume during live voice chat
     * without mutating the room-synced [musicVolume] level.
     */
    fun setVoiceDuckFactor(factor: Float) {
        val clamped = factor.coerceIn(0.18f, 1.0f)
        if (kotlin.math.abs(targetDuckFactor - clamped) < 0.02f) return
        targetDuckFactor = clamped
        duckRampJob?.cancel()
        duckRampJob = scope.launch(Dispatchers.Main) {
            val start = voiceDuckFactor
            val steps = if (clamped < start) 5 else 9
            val stepDelayMs = if (clamped < start) 26L else 36L
            for (i in 1..steps) {
                val t = i.toFloat() / steps.toFloat()
                voiceDuckFactor = start + (clamped - start) * t
                applyVolume()
                delay(stepDelayMs)
            }
            voiceDuckFactor = clamped
            applyVolume()
        }
    }

    fun setVoiceCallMode(active: Boolean) {
        if (voiceCallActive == active) return
        voiceCallActive = active
        if (!active) {
            setVoiceDuckFactor(1.0f)
        }
        val p = player ?: return
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                !active,
            )
        } catch (_: Throwable) {
        }
        applyVolume()
    }

    fun isBuffering(): Boolean {
        val p = player ?: return false
        return resolving || !mediaReady || p.playbackState == Player.STATE_BUFFERING
    }

    fun isReady(): Boolean {
        val p = player ?: return false
        return mediaReady && p.playbackState != Player.STATE_IDLE
    }

    fun readState(cb: (time: Double, duration: Double, buffered: Double, paused: Boolean) -> Unit) {
        val p = player ?: run {
            cb(0.0, 0.0, 0.0, true)
            return
        }
        val position = p.currentPosition.toDouble() / 1000.0
        val duration = p.duration.toDouble() / 1000.0
        val buffered = p.bufferedPosition.toDouble() / 1000.0
        val paused = if (resolving || !mediaReady) {
            !(pendingPlayState ?: resumeAfterRetry)
        } else {
            !p.playWhenReady || p.playbackState == Player.STATE_IDLE
        }
        cb(
            position,
            if (duration.isFinite() && duration > 0) duration else 0.0,
            if (buffered.isFinite() && buffered > 0) buffered else 0.0,
            paused,
        )
    }

    fun destroy() {
        resolveGen++
        deckALoopJob?.cancel(); deckALoopJob = null
        deckBLoopJob?.cancel(); deckBLoopJob = null
        deckABrakeJob?.cancel(); deckABrakeJob = null
        resetManualMix(keepStandby = false)
        clearStandbyDeck()
        cancelCrossfade(snapToFull = false)
        releaseLoudnessEnhancer()
        scope.cancel()
        try { playerView?.player = null } catch (_: Throwable) {}
        try { player?.release() } catch (_: Throwable) {}
        player = null
    }
}
