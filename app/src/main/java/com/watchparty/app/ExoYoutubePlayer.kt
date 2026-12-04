package com.watchparty.app

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native Media3 ExoPlayer wrapper for the Party tab.
 *
 * Resolves YouTube stream URLs on-device via [YoutubeResolver] (IOS_PRODUCER
 * first, then ANDROID / IOS / TVHTML5 / ANDROID_VR fallbacks), then plays:
 *   * a muxed progressive file (video+audio in one URL), or
 *   * an adaptive H.264 + AAC pair merged with MergingMediaSource.
 *
 * Exposes the same load/play/pause/seek/readState surface the old WebView
 * player had, so RoomScreen's sync logic keeps working unchanged.
 */
class ExoYoutubePlayer(context: Context) {

    private val ctx = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO)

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

    private var currentVideoId = ""
    private var mediaReady = false
    private var pendingAction: String? = null // "play:<t>" | "pause:<t>" | "seek:<t>"
    private var pendingTarget = ""

    fun load(videoId: String) {
        if (videoId.isBlank() || videoId == currentVideoId) return
        currentVideoId = videoId
        pendingTarget = videoId
        mediaReady = false
        pendingAction = null
        playerView.player = player
        player.stop()
        player.clearMediaItems()

        scope.launch {
            val streams = YoutubeResolver.resolveStreams(videoId)
            withContext(Dispatchers.Main) {
                if (pendingTarget != videoId) return@withContext // stale load
                if (!streams.error.isNullOrBlank() || !streams.playable()) {
                    // No playable stream — leave player empty; RoomScreen shows the placeholder.
                    mediaReady = false
                    applyPending()
                    return@withContext
                }
                val source: MediaSource = buildSource(streams)
                mediaReady = true
                player.setMediaSource(source)
                player.prepare()
                applyPending()
            }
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
            // audio-only fallback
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
            }
            "pause" -> {
                player.seekTo(tMs)
                player.playWhenReady = false
            }
            "seek" -> {
                player.seekTo(tMs)
            }
        }
    }

    fun play(t: Double) { queue("play:${t.toLong() * 1000}") }
    fun pause(t: Double) { queue("pause:${t.toLong() * 1000}") }
    fun seek(t: Double) { queue("seek:${t.toLong() * 1000}") }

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
