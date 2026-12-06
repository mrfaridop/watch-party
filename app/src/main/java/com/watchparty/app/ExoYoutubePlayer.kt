package com.watchparty.app

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections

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

        val respLen = upstream.open(chunkSpec)
        opened = true

        if (totalLength == C.LENGTH_UNSET.toLong()) {
            val contentRange = upstream.responseHeaders["Content-Range"]?.firstOrNull()
                ?: upstream.responseHeaders["content-range"]?.firstOrNull()
            val slashIdx = contentRange?.lastIndexOf('/') ?: -1
            if (slashIdx > 0 && slashIdx + 1 < contentRange!!.length) {
                val parsed = contentRange.substring(slashIdx + 1).trim().toLongOrNull()
                if (parsed != null && parsed > 0L) {
                    totalLength = parsed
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
        if (upstream.responseCode == 200) {
            chunkedMode = false
        }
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

    @Volatile
    var onStatus: ((String) -> Unit)? = null

    @Volatile
    var onVideoEnded: (() -> Unit)? = null

    @Volatile
    var onTitleResolved: ((videoId: String, title: String) -> Unit)? = null

    @Volatile
    var onQualitiesChanged: ((qualitiesDesc: List<Int>, selectedHeight: Int) -> Unit)? = null

    @Volatile
    private var userMuted = false

    private val root = FrameLayout(uiCtx)

    private val playerView: PlayerView? = try {
        PlayerView(uiCtx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            useController = false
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

    private val player: ExoPlayer? = try {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 45_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(appCtx)
            .setLoadControl(loadControl)
            .build()
            .apply {
                try {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(),
                        true,
                    )
                } catch (_: Throwable) {
                }
                try {
                    setHandleAudioBecomingNoisy(true)
                } catch (_: Throwable) {
                }
                try {
                    setWakeMode(C.WAKE_MODE_NETWORK)
                } catch (_: Throwable) {
                }
                repeatMode = Player.REPEAT_MODE_OFF
                playerView?.player = this
            }
    } catch (_: Throwable) {
        null
    }

    val view: View get() = root

    @Volatile private var currentVideoId = ""
    @Volatile private var mediaReady = false
    private var pendingAction: String? = null
    @Volatile private var pendingTarget = ""
    @Volatile private var resolveGen = 0L
    @Volatile private var startNudgedGen = -1L

    @Volatile private var errorRetries = 0
    @Volatile private var retrySeq = 0
    @Volatile private var retrySeekMs = 0L
    @Volatile private var resumeAfterRetry = false
    @Volatile private var resolving = false
    @Volatile private var activeSource = ""
    @Volatile private var currentStreams: YoutubeResolver.Streams? = null
    @Volatile private var availableHeights: List<Int> = emptyList()
    @Volatile private var selectedHeight: Int = 0
    private val failedSources = Collections.synchronizedSet(HashSet<String>())

    init {
        val exo = player
        exo?.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val vid = currentVideoId
                if (vid.isBlank()) return
                val src = activeSource
                if (src.isNotBlank()) failedSources.add(src)
                YoutubeResolver.invalidateCache(vid)
                retrySeekMs = if (exo.currentPosition > 0) exo.currentPosition else retrySeekMs
                resumeAfterRetry = exo.playWhenReady || exo.isPlaying
                if (errorRetries < 6) {
                    errorRetries++
                    val nextAttempt = errorRetries
                    onStatus?.invoke("Stream reconnect ho rahi hai… ($nextAttempt/6)")
                    scope.launch(Dispatchers.Main) {
                        delay(450L * nextAttempt.coerceAtMost(3))
                        if (pendingTarget != vid) return@launch
                        resolving = false
                        startLoad(vid, fresh = false, attempt = nextAttempt, useCache = false)
                    }
                } else {
                    mediaReady = false
                    onStatus?.invoke("ExoPlayer stream load nahi hui. Retry dabao.")
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    onVideoEnded?.invoke()
                } else if (state == Player.STATE_READY && exo.playWhenReady) {
                    val genSnap = resolveGen
                    if (startNudgedGen != genSnap && exo.currentPosition <= 50L) {
                        scope.launch(Dispatchers.Main) {
                            delay(1_800L)
                            if (resolveGen != genSnap || startNudgedGen == genSnap) return@launch
                            if (exo.playbackState == Player.STATE_READY &&
                                exo.playWhenReady &&
                                exo.currentPosition <= 50L &&
                                exo.duration > 3_000L
                            ) {
                                startNudgedGen = genSnap
                                exo.seekTo(250L)
                            }
                        }
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                val s = currentStreams ?: return
                if (!s.hasHls()) return
                val heights = LinkedHashSet<Int>()
                var currentSelectedH = 0
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        if (fmt.height > 0) {
                            val h = YoutubeResolver.normalizeHeight(fmt.height)
                            heights.add(h)
                            if (group.isTrackSelected(i)) {
                                currentSelectedH = h
                            }
                        }
                    }
                }
                if (heights.isNotEmpty()) {
                    val sortedDesc = heights.sortedDescending()
                    val effective = if (selectedHeight in sortedDesc) {
                        selectedHeight
                    } else if (currentSelectedH > 0) {
                        currentSelectedH
                    } else {
                        sortedDesc.last()
                    }
                    availableHeights = sortedDesc
                    selectedHeight = effective
                    onQualitiesChanged?.invoke(sortedDesc, effective)
                }
            }
        })
    }

    fun load(videoId: String) {
        if (videoId.isBlank()) return
        if (videoId == currentVideoId && (mediaReady || resolving)) return
        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    fun retry() {
        val vid = currentVideoId
        if (vid.isBlank()) return
        YoutubeResolver.invalidateCache(vid)
        failedSources.clear()
        retrySeq = (retrySeq + 1) % 7
        errorRetries = 0
        retrySeekMs = 0L
        resumeAfterRetry = true
        resolving = false
        startLoad(vid, fresh = false, attempt = retrySeq, useCache = false)
    }

    /** Switches video resolution seamlessly at the exact current timestamp. */
    fun selectQuality(height: Int) {
        val p = player ?: return
        val s = currentStreams ?: return
        if (height <= 0 || height == selectedHeight) return

        if (s.hasHls()) {
            val tracks = p.currentTracks
            var matchedGroup: Tracks.Group? = null
            var matchedTrackIdx = -1
            var bestDiff = Int.MAX_VALUE
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_VIDEO) continue
                for (i in 0 until group.length) {
                    val rawH = group.getTrackFormat(i).height
                    if (rawH <= 0) continue
                    val norm = YoutubeResolver.normalizeHeight(rawH)
                    val diff = kotlin.math.abs(norm - height)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        matchedGroup = group
                        matchedTrackIdx = i
                    }
                }
            }
            if (matchedGroup != null && matchedTrackIdx >= 0) {
                val override = TrackSelectionOverride(matchedGroup.mediaTrackGroup, matchedTrackIdx)
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setForceLowestBitrate(false)
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .addOverride(override)
                    .build()
                selectedHeight = height
                onQualitiesChanged?.invoke(availableHeights, selectedHeight)
            }
            return
        }

        val option = s.qualities.firstOrNull { it.height == height } ?: return
        val resumeMs = p.currentPosition.coerceAtLeast(0L)
        val wasPlaying = p.playWhenReady
        try {
            val newSource = buildSourceForOption(s, option)
            selectedHeight = height
            if (resumeMs > 0L) {
                p.setMediaSource(newSource, resumeMs)
            } else {
                p.setMediaSource(newSource, true)
            }
            p.playWhenReady = wasPlaying
            p.prepare()
            onQualitiesChanged?.invoke(availableHeights, selectedHeight)
        } catch (_: Throwable) {
            onStatus?.invoke("${height}p switch nahi ho paya — doosri quality try karo")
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
            selectedHeight = 0
            retrySeq = 0
            retrySeekMs = 0L
            resumeAfterRetry = false
            pendingAction = null
            failedSources.clear()
            onQualitiesChanged?.invoke(emptyList(), 0)
        }
        val p = player
        val pv = playerView
        if (p == null || pv == null) {
            onStatus?.invoke("Video player initialize nahi ho paya.")
            return
        }
        val gen = ++resolveGen
        startNudgedGen = -1L
        resolving = true
        pendingTarget = videoId
        mediaReady = false
        onStatus?.invoke("Video load ho rahi hai…")
        pv.visibility = View.VISIBLE
        pv.player = p
        p.stop()
        p.clearMediaItems()
        scope.launch { doResolve(videoId, attempt, useCache, gen) }
    }

    private suspend fun doResolve(videoId: String, attempt: Int, useCache: Boolean, gen: Long) {
        try {
            if (pendingTarget != videoId || resolveGen != gen) return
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
                    val p = player
                    if (p == null) {
                        onStatus?.invoke("Video player ready nahi hai.")
                        return@withContext
                    }
                    try {
                        currentStreams = streams
                        activeSource = resolvedSource

                        // Auto-select the LOWEST available quality by default!
                        val initialOption = streams.qualities.minByOrNull { it.height }
                        val heightsDesc = streams.qualities.map { it.height }
                        availableHeights = heightsDesc
                        selectedHeight = initialOption?.height ?: 0

                        if (streams.hasHls()) {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .setForceLowestBitrate(true)
                                .build()
                        } else {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .setForceLowestBitrate(false)
                                .build()
                        }

                        val source = if (initialOption != null && !streams.hasHls()) {
                            buildSourceForOption(streams, initialOption)
                        } else {
                            buildSource(streams)
                        }

                        // Consume any queued play/pause/seek BEFORE prepare() so we set
                        // the exact start position atomically without aborting byte-0 buffering.
                        val queuedAct = pendingAction
                        pendingAction = null
                        var startPosMs = retrySeekMs.coerceAtLeast(0L)
                        var shouldPlay = resumeAfterRetry
                        if (queuedAct != null) {
                            val parts = queuedAct.split(":")
                            val kind = parts[0]
                            val tMs = if (parts.size > 1) parts[1].toLongOrNull() ?: 0L else 0L
                            when (kind) {
                                "play" -> {
                                    startPosMs = tMs
                                    shouldPlay = true
                                    resumeAfterRetry = true
                                }
                                "pause" -> {
                                    startPosMs = tMs
                                    shouldPlay = false
                                    resumeAfterRetry = false
                                }
                                "seek" -> {
                                    startPosMs = tMs
                                }
                            }
                        }

                        mediaReady = true
                        p.volume = if (userMuted) 0f else 1f
                        if (startPosMs > 0L) {
                            p.setMediaSource(source, startPosMs)
                        } else {
                            p.setMediaSource(source, /* resetPosition = */ true)
                        }
                        p.playWhenReady = shouldPlay
                        p.prepare()
                        onStatus?.invoke("")
                        if (heightsDesc.isNotEmpty()) {
                            onQualitiesChanged?.invoke(heightsDesc, selectedHeight)
                        }
                    } catch (_: Throwable) {
                        if (resolvedSource.isNotBlank()) failedSources.add(resolvedSource)
                        YoutubeResolver.invalidateCache(videoId)
                        errorRetries++
                        if (errorRetries < 6) {
                            val next = errorRetries
                            onStatus?.invoke("Stream reconnect ho rahi hai… ($next/6)")
                            resolving = false
                            startLoad(videoId, fresh = false, attempt = next, useCache = false)
                        } else {
                            mediaReady = false
                            onStatus?.invoke("ExoPlayer stream load nahi hui. Retry dabao.")
                        }
                    }
                }
            } else {
                if (errorRetries < 2) {
                    errorRetries++
                    val next = errorRetries
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId || resolveGen != gen) return@withContext
                        onStatus?.invoke("Stream retry ho rahi hai… ($next/2)")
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
                        onStatus?.invoke(errorText(lastErr))
                    }
                }
            }
        } finally {
            if (resolveGen == gen) resolving = false
        }
    }

    private fun errorText(reason: String?): String {
        val r = reason ?: "Stream nahi mili"
        return when {
            r.lowercase().contains("removed") || r.lowercase().contains("unavailable") ||
                r.lowercase().contains("private") ->
                "Ye video available nahi hai. Doosri video try karo."
            YoutubeResolver.isBotBlock(r) ->
                "YouTube ne stream block ki — Retry dabao ya doosri video try karo."
            else -> "Video load nahi hui (${r.take(55)}). Retry dabao."
        }
    }

    private fun buildHttpFactory(streams: YoutubeResolver.Streams): DefaultHttpDataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(streams.userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        if (streams.useWebHeaders) {
            httpFactory.setDefaultRequestProperties(
                mapOf(
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/",
                    "Accept-Language" to "en-US,en;q=0.9",
                ),
            )
        }
        return httpFactory
    }

    private fun buildChunkedDataSourceFactory(streams: YoutubeResolver.Streams): DataSource.Factory {
        val httpFactory = buildHttpFactory(streams)
        return DataSource.Factory { YoutubeChunkedDataSource(httpFactory.createDataSource()) }
    }

    private fun buildHlsDataSourceFactory(streams: YoutubeResolver.Streams): DataSource.Factory {
        return DefaultDataSource.Factory(appCtx, buildHttpFactory(streams))
    }

    private fun buildSourceForOption(
        streams: YoutubeResolver.Streams,
        option: YoutubeResolver.QualityOption,
    ): MediaSource {
        val dsFactory = buildChunkedDataSourceFactory(streams)
        return when {
            !option.videoUrl.isNullOrBlank() && !streams.audioUrl.isNullOrBlank() -> {
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(option.videoUrl))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(streams.audioUrl))
                MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    video,
                    audio,
                )
            }
            !option.muxedUrl.isNullOrBlank() -> {
                ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(option.muxedUrl))
            }
            else -> buildSource(streams)
        }
    }

    private fun buildSource(streams: YoutubeResolver.Streams): MediaSource {
        return when {
            streams.hasAdaptivePair() -> {
                val dsFactory = buildChunkedDataSourceFactory(streams)
                val video = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(streams.videoUrl!!))
                val audio = ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(streams.audioUrl!!))
                MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    video,
                    audio,
                )
            }
            !streams.muxedUrl.isNullOrBlank() -> {
                val dsFactory = buildChunkedDataSourceFactory(streams)
                ProgressiveMediaSource.Factory(dsFactory)
                    .createMediaSource(MediaItem.fromUri(streams.muxedUrl))
            }
            streams.hasHls() -> {
                val hlsFactory = buildHlsDataSourceFactory(streams)
                HlsMediaSource.Factory(hlsFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(MediaItem.fromUri(streams.hlsUrl!!))
            }
            else -> throw IllegalStateException("No playable stream URL")
        }
    }

    private fun queue(action: String) {
        if (!mediaReady || pendingTarget != currentVideoId) {
            pendingAction = action
            return
        }
        apply(action)
    }

    private fun apply(action: String) {
        val p = player ?: return
        val parts = action.split(":")
        val kind = parts[0]
        val tMs = if (parts.size > 1) parts[1].toLongOrNull() ?: 0L else 0L
        when (kind) {
            "play" -> {
                if (tMs > 0L || p.currentPosition > 500L) {
                    p.seekTo(tMs)
                }
                p.playWhenReady = true
                resumeAfterRetry = true
            }
            "pause" -> {
                if (kotlin.math.abs(p.currentPosition - tMs) > 500L) {
                    p.seekTo(tMs)
                }
                p.playWhenReady = false
                resumeAfterRetry = false
            }
            "seek" -> {
                p.seekTo(tMs)
            }
        }
    }

    fun play(t: Double) { queue("play:${(t * 1000.0).toLong().coerceAtLeast(0L)}") }
    fun pause(t: Double) { queue("pause:${(t * 1000.0).toLong().coerceAtLeast(0L)}") }
    fun seek(t: Double) { queue("seek:${(t * 1000.0).toLong().coerceAtLeast(0L)}") }

    fun isMuted(): Boolean = userMuted

    fun setMuted(muted: Boolean) {
        userMuted = muted
        try {
            player?.volume = if (muted) 0f else 1f
        } catch (_: Throwable) {
        }
    }

    fun isBuffering(): Boolean {
        val p = player ?: return false
        return resolving || !mediaReady || p.playbackState == Player.STATE_BUFFERING
    }

    fun isReady(): Boolean {
        val p = player ?: return false
        return mediaReady && p.playbackState != Player.STATE_IDLE
    }

    fun isBusy(): Boolean = resolving

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        val p = player ?: run {
            cb(0.0, 0.0, true)
            return
        }
        val position = p.currentPosition.toDouble() / 1000.0
        val duration = p.duration.toDouble() / 1000.0
        val paused = !p.playWhenReady || p.playbackState == Player.STATE_IDLE
        cb(position, if (duration.isFinite() && duration > 0) duration else 0.0, paused)
    }

    fun destroy() {
        resolveGen++
        scope.cancel()
        try { playerView?.player = null } catch (_: Throwable) {}
        try { player?.release() } catch (_: Throwable) {}
    }
}
