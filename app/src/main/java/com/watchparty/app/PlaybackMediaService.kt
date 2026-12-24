package com.watchparty.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
            val f = controllerFuture
            controllerFuture = null
            if (f != null) {
                try {
                    MediaController.releaseFuture(f)
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun notifyCommandsChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            activeService?.notifyCommandsChanged()
        } else {
            mainHandler.post { activeService?.notifyCommandsChanged() }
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

        if (Looper.myLooper() == Looper.getMainLooper()) {
            activeService?.bindCurrentPlayer()
        } else {
            mainHandler.post { activeService?.bindCurrentPlayer() }
        }

        val appCtx = context.applicationContext
        val existingFuture = controllerFuture
        val existingFailed = existingFuture != null &&
            existingFuture.isDone &&
            runCatching { existingFuture.get() }.isFailure
        if (existingFuture == null || existingFuture.isCancelled || existingFailed) {
            if (existingFailed && existingFuture != null) {
                try {
                    MediaController.releaseFuture(existingFuture)
                } catch (_: Throwable) {
                }
            }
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
        if (Looper.myLooper() == Looper.getMainLooper()) {
            activeService?.notifyMetadataChanged()
        } else {
            mainHandler.post { activeService?.notifyMetadataChanged() }
        }
    }

    fun detach(context: Context, expectedPlayer: ExoPlayer? = null) {
        if (expectedPlayer != null && player !== expectedPlayer) return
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
        val releaseWork: () -> Unit = {
            if (f != null) {
                try {
                    MediaController.releaseFuture(f)
                } catch (_: Throwable) {
                }
            }
            activeService?.releaseSessionAndStop(expectedPlayer)
            if (player == null) {
                try {
                    context.applicationContext.stopService(Intent(context.applicationContext, PlaybackMediaService::class.java))
                } catch (_: Throwable) {
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseWork()
        } else {
            mainHandler.post { releaseWork() }
        }
    }
}

@OptIn(UnstableApi::class)
class PlaybackMediaService : MediaSessionService() {

    private class SyncForwardingPlayer(
        exo: ExoPlayer,
        private val mainHandler: Handler,
    ) : ForwardingPlayer(exo) {
        private val listeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()

        override fun addListener(listener: Player.Listener) {
            listeners.add(listener)
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)
            super.removeListener(listener)
        }

        fun notifyMetadataChanged() {
            val meta = mediaMetadata
            listeners.forEach { listener ->
                try {
                    listener.onMediaMetadataChanged(meta)
                } catch (_: Throwable) {
                }
            }
        }

        fun notifyCommandsChanged() {
            val cmds = availableCommands
            listeners.forEach { listener ->
                try {
                    listener.onAvailableCommandsChanged(cmds)
                } catch (_: Throwable) {
                }
            }
        }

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
                mainHandler.post { cb(positionMs.coerceAtLeast(0L)) }
            } else {
                super.seekTo(positionMs)
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            val cb = ActivePlayerBridge.onSeekRequested
            if (cb != null) {
                mainHandler.post { cb(positionMs.coerceAtLeast(0L)) }
            } else {
                super.seekTo(mediaItemIndex, positionMs)
            }
        }

        override fun seekForward() {
            val cb = ActivePlayerBridge.onSeekRequested
            if (cb != null) {
                val dur = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                val target = (currentPosition + seekForwardIncrement).coerceIn(0L, dur)
                mainHandler.post { cb(target) }
            } else {
                super.seekForward()
            }
        }

        override fun seekBack() {
            val cb = ActivePlayerBridge.onSeekRequested
            if (cb != null) {
                val target = (currentPosition - seekBackIncrement).coerceAtLeast(0L)
                mainHandler.post { cb(target) }
            } else {
                super.seekBack()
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

    private var mediaSession: MediaSession? = null
    private var boundExoPlayer: ExoPlayer? = null
    private var activeForwarding: SyncForwardingPlayer? = null
    private var mediaWakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun acquireMediaWakeLock() {
        if (mediaWakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            mediaWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:MediaSync")?.apply {
                setReferenceCounted(false)
                acquire(12L * 60L * 60L * 1000L)
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseMediaWakeLock() {
        try {
            if (mediaWakeLock?.isHeld == true) mediaWakeLock?.release()
        } catch (_: Throwable) {
        }
        mediaWakeLock = null
    }

    override fun onCreate() {
        super.onCreate()
        ActivePlayerBridge.registerService(this)
        bindCurrentPlayer()
    }

    internal fun notifyMetadataChanged() {
        activeForwarding?.notifyMetadataChanged()
    }

    internal fun notifyCommandsChanged() {
        activeForwarding?.notifyCommandsChanged()
    }

    internal fun bindCurrentPlayer() {
        val exo = ActivePlayerBridge.player ?: return
        if (boundExoPlayer === exo && mediaSession != null) return
        boundExoPlayer = exo

        val forwarding = SyncForwardingPlayer(exo, mainHandler)
        activeForwarding = forwarding

        val existing = mediaSession
        if (existing != null) {
            try {
                existing.player = forwarding
                forwarding.notifyMetadataChanged()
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
        acquireMediaWakeLock()
    }

    internal fun releaseSessionAndStop(expectedPlayer: ExoPlayer? = null) {
        if (expectedPlayer != null && boundExoPlayer !== expectedPlayer) return
        boundExoPlayer = null
        activeForwarding = null
        releaseMediaWakeLock()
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
            releaseMediaWakeLock()
            stopSelf()
        }
    }

    override fun onDestroy() {
        ActivePlayerBridge.unregisterService(this)
        boundExoPlayer = null
        activeForwarding = null
        releaseMediaWakeLock()
        mediaSession?.run {
            try {
                release()
            } catch (_: Throwable) {
            }
            mediaSession = null
        }
        super.onDestroy()
    }
}
