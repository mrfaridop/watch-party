package com.watchparty.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/**
 * Shared bridge connecting the active [ExoPlayer] + room sync callbacks to
 * [PlaybackMediaService] so background audio, lock-screen controls, and Bluetooth
 * media buttons work seamlessly and stay synced between both phones.
 */
object ActivePlayerBridge {
    @Volatile var player: ExoPlayer? = null
    @Volatile var currentTitle: String = "Watch Party"
    @Volatile var currentArtist: String = "YouTube Sync"
    @Volatile var canNext: () -> Boolean = { false }
    @Volatile var canPrev: () -> Boolean = { false }
    @Volatile var onPlayRequested: (() -> Unit)? = null
    @Volatile var onPauseRequested: (() -> Unit)? = null
    @Volatile var onSeekRequested: ((Long) -> Unit)? = null
    @Volatile var onNextRequested: (() -> Unit)? = null
    @Volatile var onPrevRequested: (() -> Unit)? = null

    private var controllerFuture: ListenableFuture<MediaController>? = null
    @Volatile private var activeService: PlaybackMediaService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    internal fun registerService(service: PlaybackMediaService) {
        activeService = service
    }

    internal fun unregisterService(service: PlaybackMediaService) {
        if (activeService === service) {
            activeService = null
        }
    }

    fun attach(
        context: Context,
        exoPlayer: ExoPlayer,
        canNext: () -> Boolean,
        canPrev: () -> Boolean,
        onPlay: () -> Unit,
        onPause: () -> Unit,
        onSeek: (Long) -> Unit,
        onNext: () -> Unit,
        onPrev: () -> Unit,
    ) {
        player = exoPlayer
        this.canNext = canNext
        this.canPrev = canPrev
        onPlayRequested = onPlay
        onPauseRequested = onPause
        onSeekRequested = onSeek
        onNextRequested = onNext
        onPrevRequested = onPrev

        mainHandler.post {
            activeService?.bindCurrentPlayer()
        }

        val appCtx = context.applicationContext
        if (controllerFuture == null) {
            try {
                val token = SessionToken(appCtx, ComponentName(appCtx, PlaybackMediaService::class.java))
                controllerFuture = MediaController.Builder(appCtx, token).buildAsync()
            } catch (_: Throwable) {
            }
        }
    }

    fun updateMetadata(title: String?, artist: String?) {
        currentTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: "Watch Party"
        currentArtist = artist?.trim()?.takeIf { it.isNotBlank() } ?: "YouTube Sync"
    }

    fun detach(context: Context) {
        player = null
        canNext = { false }
        canPrev = { false }
        onPlayRequested = null
        onPauseRequested = null
        onSeekRequested = null
        onNextRequested = null
        onPrevRequested = null
        val f = controllerFuture
        controllerFuture = null
        if (f != null) {
            mainHandler.post {
                try {
                    MediaController.releaseFuture(f)
                } catch (_: Throwable) {
                }
            }
        }
        mainHandler.post {
            activeService?.releaseSessionAndStop()
        }
        try {
            context.applicationContext.stopService(Intent(context.applicationContext, PlaybackMediaService::class.java))
        } catch (_: Throwable) {
        }
    }
}

@OptIn(UnstableApi::class)
class PlaybackMediaService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var boundExoPlayer: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        ActivePlayerBridge.registerService(this)
        bindCurrentPlayer()
    }

    internal fun bindCurrentPlayer() {
        val exo = ActivePlayerBridge.player ?: return
        if (boundExoPlayer === exo && mediaSession != null) return
        boundExoPlayer = exo

        val forwarding = object : ForwardingPlayer(exo) {
            override fun getAvailableCommands(): Player.Commands {
                val builder = super.getAvailableCommands().buildUpon()
                if (ActivePlayerBridge.canNext()) {
                    builder.add(COMMAND_SEEK_TO_NEXT)
                    builder.add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                }
                if (ActivePlayerBridge.canPrev()) {
                    builder.add(COMMAND_SEEK_TO_PREVIOUS)
                    builder.add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
                return builder.build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> ActivePlayerBridge.canNext()
                    COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> ActivePlayerBridge.canPrev()
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun getMediaMetadata(): MediaMetadata {
                val base = super.getMediaMetadata()
                return base.buildUpon()
                    .setTitle(ActivePlayerBridge.currentTitle)
                    .setArtist(ActivePlayerBridge.currentArtist)
                    .build()
            }

            override fun play() {
                val cb = ActivePlayerBridge.onPlayRequested
                if (cb != null) {
                    mainHandler.post(cb)
                } else {
                    super.play()
                }
            }

            override fun pause() {
                val cb = ActivePlayerBridge.onPauseRequested
                if (cb != null) {
                    mainHandler.post(cb)
                } else {
                    super.pause()
                }
            }

            override fun setPlayWhenReady(playWhenReady: Boolean) {
                if (playWhenReady) play() else pause()
            }

            override fun seekTo(positionMs: Long) {
                val cb = ActivePlayerBridge.onSeekRequested
                if (cb != null) {
                    mainHandler.post { cb(positionMs) }
                } else {
                    super.seekTo(positionMs)
                }
            }

            override fun seekToNext() {
                val cb = ActivePlayerBridge.onNextRequested
                if (cb != null) mainHandler.post(cb)
            }

            override fun seekToNextMediaItem() {
                seekToNext()
            }

            override fun seekToPrevious() {
                val cb = ActivePlayerBridge.onPrevRequested
                if (cb != null) mainHandler.post(cb)
            }

            override fun seekToPreviousMediaItem() {
                seekToPrevious()
            }
        }

        val existing = mediaSession
        if (existing != null) {
            try {
                existing.player = forwarding
                return
            } catch (_: Throwable) {
                try {
                    existing.release()
                } catch (_: Throwable) {
                }
                mediaSession = null
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, forwarding)
            .setSessionActivity(sessionActivity)
            .build()
    }

    internal fun releaseSessionAndStop() {
        boundExoPlayer = null
        mediaSession?.run {
            try {
                release()
            } catch (_: Throwable) {
            }
            mediaSession = null
        }
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        if (mediaSession == null) bindCurrentPlayer()
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val exo = ActivePlayerBridge.player
        if (exo == null || !exo.playWhenReady) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        ActivePlayerBridge.unregisterService(this)
        boundExoPlayer = null
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
