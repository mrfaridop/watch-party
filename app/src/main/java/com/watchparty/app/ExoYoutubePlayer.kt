package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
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
import org.json.JSONObject
import org.json.JSONTokener

@OptIn(UnstableApi::class)
class ExoYoutubePlayer(context: Context) {

    // Keep Activity/UI context for Views (PlayerView, FrameLayout, WebView) so
    // OEM ROMs (MIUI/HyperOS, Android 14+) never fail inflating Views with an
    // ApplicationContext. Use applicationContext only for non-UI ExoPlayer/DataSource.
    private val uiCtx = context
    private val appCtx = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var onStatus: ((String) -> Unit)? = null

    @Volatile
    var onVideoEnded: (() -> Unit)? = null

    @Volatile
    var onTitleResolved: ((videoId: String, title: String) -> Unit)? = null

    @Volatile
    private var userMuted = false

    private val root = FrameLayout(uiCtx)

    private val playerView: PlayerView? = try {
        PlayerView(uiCtx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            useController = false
            root.addView(
                this,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
    } catch (_: Throwable) {
        null
    }

    private val player: ExoPlayer? = try {
        ExoPlayer.Builder(appCtx).build().apply {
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

    private val dataSourceFactory: DefaultDataSource.Factory = DefaultDataSource.Factory(
        appCtx,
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

    val view: View get() = root

    @Volatile private var currentVideoId = ""
    @Volatile private var mediaReady = false
    private var pendingAction: String? = null
    @Volatile private var pendingTarget = ""
    @Volatile private var resolveGen = 0L

    @Volatile private var errorRetries = 0
    @Volatile private var retrySeq = 0
    @Volatile private var retrySeekMs = 0L
    @Volatile private var resumeAfterRetry = false
    @Volatile private var resolving = false

    // ---- Web-player fallback state -----------------------------------------
    @Volatile private var fallbackActive = false
    @Volatile private var fbTime = 0.0
    @Volatile private var fbDuration = 0.0
    @Volatile private var fbPaused = true
    @Volatile private var fbMuted = false
    @Volatile private var fbEndedFired = false
    private var fbWebView: WebView? = null
    private var fbPending: String? = null
    private var fbAppliedOnce = false
    private var fbFallbackPageRunnable: Runnable? = null
    private var fbWatchdogRunnable: Runnable? = null

    init {
        val exo = player
        exo?.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val vid = currentVideoId
                if (vid.isBlank()) return
                YoutubeResolver.invalidateCache(vid)
                retrySeekMs = if (exo.currentPosition > 0) exo.currentPosition else retrySeekMs
                resumeAfterRetry = exo.playWhenReady || exo.isPlaying
                if (errorRetries < 5) {
                    errorRetries++
                    val nextAttempt = errorRetries
                    onStatus?.invoke("Reconnecting stream… ($nextAttempt/5)")
                    scope.launch(Dispatchers.Main) {
                        delay(700L * nextAttempt)
                        if (pendingTarget != vid) return@launch
                        resolving = false
                        startLoad(vid, fresh = false, attempt = nextAttempt, useCache = false)
                    }
                } else {
                    activateFallback(vid)
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    onVideoEnded?.invoke()
                }
            }
        })
    }

    fun load(videoId: String) {
        if (videoId.isBlank()) return
        if (videoId == currentVideoId && (mediaReady || resolving || fallbackActive)) return
        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    fun retry() {
        val vid = currentVideoId
        if (vid.isBlank()) return
        YoutubeResolver.invalidateCache(vid)
        destroyFallback()
        retrySeq = (retrySeq + 1) % 5
        errorRetries = 0
        retrySeekMs = 0L
        resumeAfterRetry = true
        resolving = false
        startLoad(vid, fresh = false, attempt = retrySeq, useCache = false)
    }

    /** Must be called on the Main thread. */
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
            destroyFallback()
        }
        val p = player
        val pv = playerView
        if (p == null || pv == null) {
            pendingTarget = videoId
            activateFallback(videoId)
            return
        }
        val gen = ++resolveGen
        resolving = true
        pendingTarget = videoId
        mediaReady = false
        onStatus?.invoke("Video load ho rahi hai…")
        pv.player = p
        p.stop()
        p.clearMediaItems()
        scope.launch { doResolve(videoId, attempt, useCache, gen) }
    }

    private suspend fun doResolve(videoId: String, attempt: Int, useCache: Boolean, gen: Long) {
        try {
            if (pendingTarget != videoId || resolveGen != gen) return
            var streams: YoutubeResolver.Streams? = null
            var lastErr: String? = null
            val maxTries = if (useCache) 1 else 3
            for (tryN in 0 until maxTries) {
                if (pendingTarget != videoId || resolveGen != gen) return
                val a = attempt + tryN
                val s = try {
                    if (useCache && tryN == 0) YoutubeResolver.resolveStreams(videoId)
                    else YoutubeResolver.resolveStreams(videoId, a)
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
                withContext(Dispatchers.Main) {
                    if (pendingTarget != videoId || resolveGen != gen) return@withContext
                    if (!resolvedTitle.isNullOrBlank()) {
                        onTitleResolved?.invoke(videoId, resolvedTitle)
                    }
                    val p = player
                    if (p == null) {
                        activateFallback(videoId)
                        return@withContext
                    }
                    try {
                        val source = buildSource(streams)
                        mediaReady = true
                        p.volume = if (userMuted) 0f else 1f
                        p.setMediaSource(source)
                        p.prepare()
                        if (retrySeekMs > 0) p.seekTo(retrySeekMs)
                        if (resumeAfterRetry) p.playWhenReady = true
                        applyPending()
                        onStatus?.invoke("")
                    } catch (_: Throwable) {
                        YoutubeResolver.invalidateCache(videoId)
                        errorRetries++
                        if (errorRetries < 5) {
                            val next = errorRetries
                            onStatus?.invoke("Reconnecting stream… ($next/5)")
                            resolving = false
                            startLoad(videoId, fresh = false, attempt = next, useCache = false)
                        } else {
                            activateFallback(videoId)
                        }
                    }
                }
            } else {
                if (errorRetries < 4) {
                    errorRetries++
                    val next = errorRetries
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId || resolveGen != gen) return@withContext
                        onStatus?.invoke("Reconnecting stream… ($next/5)")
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
                        onStatus?.invoke(errorText(lastErr))
                        activateFallback(videoId)
                    }
                }
            }
        } finally {
            if (resolveGen == gen) resolving = false
        }
    }

    private fun errorText(reason: String?): String {
        val r = reason ?: "Unknown error"
        return when {
            YoutubeResolver.isBotBlock(r) -> "YouTube ne block kiya — web player try ho raha hai"
            r.lowercase().contains("removed") || r.lowercase().contains("unavailable") ->
                "Ye video available nahi hai. Doosri video try karo."
            else -> r.take(90)
        }
    }

    // -----------------------------------------------------------------------
    // Web-player fallback
    // -----------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun activateFallback(videoId: String) {
        if (fallbackActive && currentVideoId == videoId) return
        if (currentVideoId.isBlank()) currentVideoId = videoId
        fallbackActive = true
        mediaReady = true
        resolving = false
        fbTime = 0.0
        fbDuration = 0.0
        fbPaused = true
        fbMuted = false
        fbEndedFired = false
        fbPending = null
        fbAppliedOnce = false
        try { player?.stop() } catch (_: Throwable) {}
        try { playerView?.visibility = View.GONE } catch (_: Throwable) {}

        removeWebView()

        try {
            val w = WebView(uiCtx)
            w.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                allowFileAccess = false
                allowContentAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
                try { mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW } catch (_: Throwable) {}
                userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            }
            try {
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(w, true)
                }
            } catch (_: Throwable) {}
            w.setWebChromeClient(WebChromeClient())
            w.setWebViewClient(object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    injectWebPlayer()
                }
            })
            root.addView(
                w,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            fbWebView = w
            onStatus?.invoke("Native stream block — web player load ho raha hai…")
            val embedUrl = "https://www.youtube.com/embed/$videoId" +
                "?autoplay=1&playsinline=1&rel=0&modestbranding=1&fs=1&enablejsapi=1" +
                "&origin=https%3A%2F%2Fwww.youtube.com" +
                "&widget_referrer=https%3A%2F%2Fwww.youtube.com"
            w.loadUrl(embedUrl, mapOf("Referer" to "https://www.youtube.com/"))
            mainHandler.post(fbProbe)

            val fbPageRun = Runnable {
                if (!fallbackActive || fbWebView == null || currentVideoId != videoId) return@Runnable
                if (fbDuration <= 0.0 && fbTime <= 0.0) {
                    try {
                        fbWebView?.loadUrl(
                            "https://m.youtube.com/watch?v=$videoId",
                            mapOf("Referer" to "https://www.youtube.com/")
                        )
                    } catch (_: Throwable) {}
                }
            }
            fbFallbackPageRunnable = fbPageRun
            mainHandler.postDelayed(fbPageRun, 6000L)

            val watchdogRun = Runnable {
                if (!fallbackActive || fbWebView == null || currentVideoId != videoId) return@Runnable
                if (fbDuration <= 0.0 && fbTime <= 0.0) {
                    onStatus?.invoke("Web player load nahi hua. Retry dabao.")
                }
            }
            fbWatchdogRunnable = watchdogRun
            mainHandler.postDelayed(watchdogRun, 22000L)
        } catch (t: Throwable) {
            fallbackActive = false
            mediaReady = false
            onStatus?.invoke(errorText(t.message))
        }
    }

    private fun injectWebPlayer() {
        val w = fbWebView ?: return
        val js = "(function(){try{" +
            "window.__wpStart=function(){try{var v=document.querySelector('video');" +
            "if(v){if(v.paused){v.muted=true;var p=v.play();" +
            "if(p&&p.then){p.then(function(){try{v.muted=false;v.volume=1;}catch(e){}})" +
            ".catch(function(){});}else{v.muted=false;v.volume=1;}}}}" +
            "catch(e){}};" +
            "window.__wpStart();" +
            "setTimeout(window.__wpStart,700);" +
            "setTimeout(window.__wpStart,1800);" +
            "setTimeout(window.__wpStart,3500);" +
            "try{var st=document.getElementById('wp-hide');" +
            "if(!st){st=document.createElement('style');st.id='wp-hide';" +
            "st.textContent='#masthead-container,ytm-header,#header,.ytp-pause-overlay{display:none!important}';" +
            "document.head.appendChild(st);}}catch(e){}" +
            "return 'ok';}catch(e){return '0';}})()"
        try { w.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }

    private val fbProbe = object : Runnable {
        override fun run() {
            val w = fbWebView
            if (!fallbackActive || w == null) return
            try {
                val js = "(function(){try{var v=document.querySelector('video');" +
                    "if(!v)return '{\"no\":1}';" +
                    "return JSON.stringify({t:v.currentTime||0,d:v.duration||0," +
                    "p:!!v.paused,m:!!v.muted,e:!!v.ended});}catch(e){return '{}'}})()"
                w.evaluateJavascript(js) { raw ->
                    try {
                        val parsed = JSONTokener(raw ?: "").nextValue()
                        val json = if (parsed is String) parsed else (raw ?: "{}")
                        val o = JSONObject(json)
                        if (!o.has("no")) {
                            fbTime = o.optDouble("t", 0.0)
                            fbDuration = o.optDouble("d", 0.0)
                            fbPaused = o.optBoolean("p", true)
                            fbMuted = o.optBoolean("m", false)
                            val ended = o.optBoolean("e", false) ||
                                (fbDuration > 1.0 && fbTime >= fbDuration - 0.35 && fbPaused)
                            if (ended && !fbEndedFired && fbDuration > 0.0) {
                                fbEndedFired = true
                                onVideoEnded?.invoke()
                            } else if (!ended) {
                                fbEndedFired = false
                            }
                            if (fbDuration > 0.0 && !fbAppliedOnce) {
                                fbAppliedOnce = true
                                onStatus?.invoke("")
                                val pend = fbPending
                                if (pend != null) {
                                    fbPending = null
                                    applyFallback(pend)
                                }
                            }
                            if (!fbPaused && fbMuted && !userMuted) {
                                fbWebView?.evaluateJavascript(
                                    "(function(){try{var v=document.querySelector('video');" +
                                        "if(v){v.muted=false;v.volume=1;}return '1';}catch(e){return '0';}})()",
                                    null
                                )
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
            mainHandler.postDelayed(this, 800L)
        }
    }

    private fun applyFallback(action: String) {
        val w = fbWebView ?: return
        val parts = action.split(":")
        val kind = parts[0]
        if (kind == "play" || kind == "seek") fbEndedFired = false
        val tMs = if (parts.size > 1) parts[1].toLongOrNull() ?: 0L else 0L
        val sec = (tMs / 1000.0)
        val js = when (kind) {
            "play" -> "(function(){try{var v=document.querySelector('video');" +
                "if(v){v.currentTime=$sec;if(v.paused){v.muted=true;var p=v.play();" +
                "if(p&&p.then){p.then(function(){try{v.muted=false;v.volume=1;}catch(e){}})" +
                ".catch(function(){});}else{v.muted=false;v.volume=1;}}" +
                "else{v.muted=false;v.volume=1;}}return '1';}" +
                "catch(e){return '0';}})()"
            "pause" -> "(function(){try{var v=document.querySelector('video');" +
                "if(v){v.currentTime=$sec;v.pause();}return '1';}catch(e){return '0';}})()"
            else -> "(function(){try{var v=document.querySelector('video');" +
                "if(v){v.currentTime=$sec;}return '1';}catch(e){return '0';}})()"
        }
        try { w.evaluateJavascript(js, null) } catch (_: Throwable) {}
    }

    private fun removeWebView() {
        mainHandler.removeCallbacks(fbProbe)
        fbFallbackPageRunnable?.let { mainHandler.removeCallbacks(it) }
        fbFallbackPageRunnable = null
        fbWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        fbWatchdogRunnable = null

        val w = fbWebView ?: return
        fbWebView = null
        try { (w.parent as? ViewGroup)?.removeView(w) } catch (_: Throwable) {}
        try { w.stopLoading() } catch (_: Throwable) {}
        try { w.onPause() } catch (_: Throwable) {}
        try { w.loadUrl("about:blank") } catch (_: Throwable) {}
        try { w.destroy() } catch (_: Throwable) {}
    }

    private fun destroyFallback() {
        if (!fallbackActive && fbWebView == null) return
        fallbackActive = false
        fbTime = 0.0
        fbDuration = 0.0
        fbPaused = true
        fbMuted = false
        fbEndedFired = false
        fbPending = null
        fbAppliedOnce = false
        removeWebView()
        try { playerView?.visibility = View.VISIBLE } catch (_: Throwable) {}
    }

    // -----------------------------------------------------------------------
    // Playback control (routes to native or web player)
    // -----------------------------------------------------------------------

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
        if (fallbackActive) {
            if (fbDuration <= 0.0) fbPending = action
            applyFallback(action)
            return
        }
        val p = player ?: return
        val parts = action.split(":")
        val kind = parts[0]
        val tMs = if (parts.size > 1) parts[1].toLongOrNull() ?: 0L else 0L
        when (kind) {
            "play" -> {
                p.seekTo(tMs)
                p.playWhenReady = true
                resumeAfterRetry = true
            }
            "pause" -> {
                p.seekTo(tMs)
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
        if (fallbackActive) {
            val m = if (muted) "true" else "false"
            val v = if (muted) "0" else "1"
            try {
                fbWebView?.evaluateJavascript(
                    "(function(){try{var v=document.querySelector('video');if(v){v.muted=$m;v.volume=$v;}}catch(e){}})()",
                    null,
                )
            } catch (_: Throwable) {
            }
        }
    }

    fun isBuffering(): Boolean {
        if (fallbackActive) return fbDuration <= 0.0
        val p = player ?: return false
        return resolving || p.playbackState == Player.STATE_BUFFERING
    }

    fun isReady(): Boolean {
        if (fallbackActive) return fbDuration > 0.0
        val p = player ?: return false
        return mediaReady && p.playbackState != Player.STATE_IDLE
    }

    fun isBusy(): Boolean = resolving

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        if (fallbackActive) {
            val d = if (fbDuration.isFinite() && fbDuration > 0.0) fbDuration else 0.0
            cb(fbTime, d, if (d <= 0.0) true else fbPaused)
            return
        }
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
        destroyFallback()
        try { playerView?.player = null } catch (_: Throwable) {}
        try { player?.release() } catch (_: Throwable) {}
    }
}
