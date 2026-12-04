package com.watchparty.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native Media3 ExoPlayer wrapper for the Party tab.
 *
 * Resolves YouTube stream URLs on-device via [YoutubeResolver] and plays either
 * a muxed progressive file or a merged adaptive video+audio pair.
 *
 * Robustness:
 *  * Resolution is retried a few times (fresh signed URLs) if it initially fails.
 *  * A [Player.Listener] catches playback errors (googlevideo 401/403/expired
 *    URLs) and automatically re-resolves with fresh URLs, resuming at the same
 *    position. This is what makes the *follower* phone recover when its first
 *    stream URL is rejected.
 *  * [onStatus] surfaces a short message ("" = ok) so the UI can show why a load
 *    failed instead of a silent "No video loaded".
 */
class ExoYoutubePlayer(context: Context) {

    private val ctx = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO)

    /** Called on the main thread with a short status/error message ("" = ok). */
    @Volatile
    var onStatus: ((String) -> Unit)? = null

    private val playerView = PlayerView(ctx).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        useController = false
    }

    private val player: ExoPlayer = ExoPlayer.Builder(ctx).build().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_NETWORK)
        repeatMode = Player.REPEAT_MODE_OFF
        playerView.player = this
    }

    private val dataSourceFactory: DefaultDataSource.Factory = DefaultDataSource.Factory(
        ctx,
        DefaultHttpDataSource.Factory()
            .setUserAgent(
                "com.google.android.youtube/20.10.38 (Linux; U; Android 13) gzip"
            )
            .setDefaultRequestProperties(
                mapOf(
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/",
                    "Accept-Language" to "en-US,en;q=0.9"
                )
            )
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
    )

    /** The Android View to place in the Compose layout (AndroidView factory). */
    val view: View get() = playerView

    @Volatile private var currentVideoId = ""
    @Volatile private var mediaReady = false
    private var pendingAction: String? = null // "play:<ms>" | "pause:<ms>" | "seek:<ms>"
    @Volatile private var pendingTarget = ""

    @Volatile private var errorRetries = 0
    @Volatile private var retrySeq = 0
    @Volatile private var retrySeekMs = 0L
    @Volatile private var resumeAfterRetry = false
    @Volatile private var resolving = false

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val vid = currentVideoId
                if (vid.isBlank()) return
                retrySeekMs = if (player.currentPosition > 0) player.currentPosition else retrySeekMs
                resumeAfterRetry = player.playWhenReady || player.isPlaying
                if (errorRetries < 2) {
                    errorRetries++
                    onStatus?.invoke("Reconnecting stream…")
                    // Fresh signed URLs usually fix 401/403/expired googlevideo URLs.
                    scope.launch(Dispatchers.Main) {
                        delay(700L * errorRetries)
                        startLoad(vid, fresh = false, attempt = errorRetries, useCache = false)
                    }
                } else {
                    mediaReady = false
                    onStatus?.invoke("Playback failed. Retry dabao.")
                }
            }
        })
    }

    fun load(videoId: String) {
        if (videoId.isBlank()) return
        // Already playing / already resolving this exact video — nothing to do.
        if (videoId == currentVideoId && (mediaReady || resolving)) return
        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    /** Manual Retry: rotate the starting client and bypass the cache for fresh URLs. */
    fun retry() {
        val vid = currentVideoId
        if (vid.isBlank()) return
        retrySeq = (retrySeq + 1) % 5
        retrySeekMs = player.currentPosition
        resumeAfterRetry = player.playWhenReady
        startLoad(vid, fresh = false, attempt = retrySeq, useCache = false)
    }

    private fun startLoad(videoId: String, fresh: Boolean, attempt: Int, useCache: Boolean) {
        if (resolving && videoId == pendingTarget) return
        val newVideo = fresh || videoId != currentVideoId
        if (fresh) {
            errorRetries = 0
            retrySeekMs = 0L
            resumeAfterRetry = false
        }
        if (newVideo) {
            currentVideoId = videoId
            retrySeq = 0
            retrySeekMs = 0L
            resumeAfterRetry = false
            pendingAction = null
        }
        resolving = true
        pendingTarget = videoId
        mediaReady = false
        onStatus?.invoke("") // clear any previous error while loading
        playerView.player = player
        player.stop()
        player.clearMediaItems()
        scope.launch { doResolve(videoId, attempt, useCache) }
    }

    private suspend fun doResolve(videoId: String, attempt: Int, useCache: Boolean) {
        try {
            if (pendingTarget != videoId) return
            val streams = try {
                if (useCache) YoutubeResolver.resolveStreams(videoId)
                else YoutubeResolver.resolveStreams(videoId, attempt)
            } catch (_: Throwable) {
                null
            }
            if (pendingTarget != videoId) return
            if (streams != null && streams.playable() && streams.error.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    if (pendingTarget != videoId) return@withContext
                    try {
                        val source = buildSource(streams)
                        mediaReady = true
                        player.setMediaSource(source)
                        player.prepare()
                        if (retrySeekMs > 0) player.seekTo(retrySeekMs)
                        if (resumeAfterRetry) player.playWhenReady = true
                        applyPending()
                        onStatus?.invoke("")
                    } catch (t: Throwable) {
                        onStatus?.invoke("Player setup failed. Retry dabao.")
                    }
                }
            } else {
                withContext(Dispatchers.Main) {
                    if (pendingTarget != videoId) return@withContext
                    mediaReady = false
                    onStatus?.invoke(friendlyError(streams?.error))
                }
            }
        } finally {
            if (pendingTarget == videoId) resolving = false
        }
    }

    private fun friendlyError(reason: String?): String {
        val r = reason ?: "Unknown error"
        return when {
            YoutubeResolver.isBotBlock(r) ->
                "YouTube ne temporary block kiya. Airplane mode on/off karke (naya IP) ya WiFi par Retry dabao."
            r.lowercase().contains("removed") || r.lowercase().contains("unavailable") ->
                "Ye video available nahi hai. Doosri video try karo."
            else -> "Load failed: " + r.take(90)
        }
    }

    private fun buildSource(streams: YoutubeResolver.Streams): MediaSource {
        return if (!streams.muxedUrl.isNullOrBlank()) {
            singleSource(streams.muxedUrl)
        } else if (streams.hasAdaptivePair()) {
            val video = singleSource(streams.videoUrl!!)
            val audio = singleSource(streams.audioUrl!!)
            MergingMediaSource(video, audio)
        } else {
            singleSource(streams.audioUrl!!)
        }
    }

    private fun singleSource(url: String): MediaSource {
        return ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(url))
    }

    /** Queue a play/pause/seek; applied immediately if media is ready, else buffered. */
    private fun queue(action: String) {
        if (!mediaReady || pendingTarget != currentVideoId) {
            pendingAction = action
            return
        }
        apply(action)
    }

    private fun applyPending() {
        val act = pendingAction
        pendingAction = null
        if (act != null) apply(act)
    }

    private fun apply(action: String) {
        val parts = action.split(":")
        val kind = parts[0]
        val tMs = if (parts.size > 1) parts[1].toLongOrNull() ?: 0L else 0L
        when (kind) {
            "play" -> {
                player.seekTo(tMs)
                player.playWhenReady = true
                resumeAfterRetry = true
            }
            "pause" -> {
                player.seekTo(tMs)
                player.playWhenReady = false
                resumeAfterRetry = false
            }
            "seek" -> {
                player.seekTo(tMs)
            }
        }
    }

    fun play(t: Double) { queue("play:${t.toLong() * 1000}") }
    fun pause(t: Double) { queue("pause:${t.toLong() * 1000}") }
    fun seek(t: Double) { queue("seek:${t.toLong() * 1000}") }

    fun isReady(): Boolean = mediaReady && player.playbackState != Player.STATE_IDLE

    fun isBusy(): Boolean = resolving

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        val p = player
        val position = p.currentPosition.toDouble() / 1000.0
        val duration = p.duration.toDouble() / 1000.0
        val paused = !p.playWhenReady || p.playbackState == Player.STATE_IDLE ||
            p.playbackState == Player.STATE_BUFFERING
        cb(position, if (duration.isFinite() && duration > 0) duration else 0.0, paused)
    }

    fun destroy() {
        scope.cancel()
        playerView.player = null
        player.release()
    }
}
