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
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Native Media3 ExoPlayer wrapper for the Party tab, with a hybrid fallback.
 *
 * Primary path: resolve YouTube stream URLs on-device via [YoutubeResolver] and
 * play either a muxed progressive file or a merged adaptive video+audio pair.
 *
 * Fallback path (same trick DuoCall uses): when YouTube blocks native InnerTube
 * clients ("Sign in to confirm you're not a bot" / 403), the real YouTube web
 * player is loaded inside a Chromium WebView. That player runs YouTube's own
 * BotGuard/PoToken and mints its own signed stream, so the video plays even when
 * every native client is blocked. The web player is kept in sync by driving its
 * <video> element with JavaScript (play / pause / seek / read currentTime).
 *
 * The fallback is only used when native playback fails; normal videos always
 * stay on native ExoPlayer.
 */
class ExoYoutubePlayer(context: Context) {

    private val ctx = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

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

    /** Container holding the native PlayerView and (when needed) the web player. */
    private val root = FrameLayout(ctx).apply {
        addView(
            playerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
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
    val view: View get() = root

    @Volatile private var currentVideoId = ""
    @Volatile private var mediaReady = false
    private var pendingAction: String? = null // "play:<ms>" | "pause:<ms>" | "seek:<ms>"
    @Volatile private var pendingTarget = ""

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
    private var fbWebView: WebView? = null
    private var fbPending: String? = null
    private var fbAppliedOnce = false

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val vid = currentVideoId
                if (vid.isBlank()) return
                retrySeekMs = if (player.currentPosition > 0) player.currentPosition else retrySeekMs
                resumeAfterRetry = player.playWhenReady || player.isPlaying
                if (errorRetries < 5) {
                    errorRetries++
                    onStatus?.invoke("Reconnecting stream… (${errorRetries}/5)")
                    // Fresh signed URLs / different client usually fixes 403/expired URLs.
                    scope.launch(Dispatchers.Main) {
                        delay(700L * errorRetries)
                        startLoad(vid, fresh = false, attempt = errorRetries, useCache = false)
                    }
                } else {
                    // Native keeps failing on every client — last resort only.
                    activateFallback(vid)
                }
            }
        })
    }

    fun load(videoId: String) {
        if (videoId.isBlank()) return
        // Already playing / already resolving / already on web player for this video.
        if (videoId == currentVideoId && (mediaReady || resolving || fallbackActive)) return
        startLoad(videoId, fresh = true, attempt = 0, useCache = true)
    }

    /** Manual Retry: leave the web fallback, rotate client, try native again. */
    fun retry() {
        val vid = currentVideoId
        if (vid.isBlank()) return
        destroyFallback()
        retrySeq = (retrySeq + 1) % 5
        retrySeekMs = 0L
        resumeAfterRetry = true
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
            destroyFallback()
        }
        resolving = true
        pendingTarget = videoId
        mediaReady = false
        onStatus?.invoke("Video load ho rahi hai…") // show activity, clear on success
        playerView.player = player
        player.stop()
        player.clearMediaItems()
        scope.launch { doResolve(videoId, attempt, useCache) }
    }

    private suspend fun doResolve(videoId: String, attempt: Int, useCache: Boolean) {
        try {
            if (pendingTarget != videoId) return
            // Try several client rotations before giving up on native playback.
            var streams: YoutubeResolver.Streams? = null
            var lastErr: String? = null
            val maxTries = if (useCache) 1 else 3
            for (tryN in 0 until maxTries) {
                if (pendingTarget != videoId) return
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
            if (pendingTarget != videoId) return
            if (streams != null) {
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
                    } catch (_: Throwable) {
                        // Build/prepare failed on this stream set — rotate client.
                        errorRetries++
                        if (errorRetries < 5) {
                            onStatus?.invoke("Reconnecting stream… (${errorRetries}/5)")
                            startLoad(videoId, fresh = false, attempt = errorRetries, useCache = false)
                        } else {
                            activateFallback(videoId)
                        }
                    }
                }
            } else {
                // Native resolve failed on all tried clients. Try one more fresh
                // rotation before falling back to the web player.
                if (errorRetries < 4) {
                    errorRetries++
                    val next = errorRetries
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId) return@withContext
                        onStatus?.invoke("Reconnecting stream… (${next}/5)")
                    }
                    delay(500L)
                    startLoad(videoId, fresh = false, attempt = next, useCache = false)
                } else {
                    withContext(Dispatchers.Main) {
                        if (pendingTarget != videoId) return@withContext
                        // Last resort only: web player.
                        onStatus?.invoke(errorText(lastErr))
                        activateFallback(videoId)
                    }
                }
            }
        } finally {
            if (pendingTarget == videoId) resolving = false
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
        fbPending = null
        fbAppliedOnce = false
        try { player.stop() } catch (_: Throwable) {}
        try { playerView.visibility = View.GONE } catch (_: Throwable) {}

        // Drop any previous web player before creating a new one.
        removeWebView()

        try {
            val w = WebView(ctx)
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
                // Real Chrome UA: YouTube blocks WebView ("wv") user agents.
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
            w.loadUrl(
                "https://www.youtube.com/embed/$videoId" +
                    "?autoplay=1&playsinline=1&rel=0&modestbranding=1&fs=1"
            )
            mainHandler.post(fbProbe)

            // Embed-disabled videos: after 6s with no media, try the full watch page.
            mainHandler.postDelayed(object : Runnable {
                override fun run() {
                    if (!fallbackActive || fbWebView == null) return
                    if (fbDuration <= 0.0 && fbTime <= 0.0) {
                        try {
                            fbWebView?.loadUrl("https://m.youtube.com/watch?v=$videoId")
                        } catch (_: Throwable) {}
                    }
                }
            }, 6000L)

            // Watchdog: still nothing after 22s -> surface a real error.
            mainHandler.postDelayed(object : Runnable {
                override fun run() {
                    if (!fallbackActive || fbWebView == null) return
                    if (fbDuration <= 0.0 && fbTime <= 0.0) {
                        onStatus?.invoke("Web player load nahi hua. Retry dabao.")
                    }
                }
            }, 22000L)
        } catch (t: Throwable) {
            fallbackActive = false
            mediaReady = false
            onStatus?.invoke(errorText(t.message))
        }
    }

    /** Force YouTube's <video> element to start (muted first, then unmute). */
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

    /** Poll the web player's <video> so sync/seek bar/button stay live. */
    private val fbProbe = object : Runnable {
        override fun run() {
            val w = fbWebView
            if (!fallbackActive || w == null) return
            try {
                val js = "(function(){try{var v=document.querySelector('video');" +
                    "if(!v)return '{\"no\":1}';" +
                    "return JSON.stringify({t:v.currentTime||0,d:v.duration||0," +
                    "p:!!v.paused,m:!!v.muted});}catch(e){return '{}'}})()"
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
                            if (fbDuration > 0.0 && !fbAppliedOnce) {
                                fbAppliedOnce = true
                                onStatus?.invoke("")
                                val pend = fbPending
                                if (pend != null) {
                                    fbPending = null
                                    applyFallback(pend)
                                }
                            }
                            // Autoplay may start muted; unmute as soon as it plays.
                            if (!fbPaused && fbMuted) {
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
        val w = fbWebView ?: return
        fbWebView = null
        mainHandler.removeCallbacks(fbProbe)
        try { (w.parent as? ViewGroup)?.removeView(w) } catch (_: Throwable) {}
        try { w.loadUrl("about:blank") } catch (_: Throwable) {}
        try { w.stopLoading() } catch (_: Throwable) {}
        try { w.destroy() } catch (_: Throwable) {}
    }

    private fun destroyFallback() {
        if (!fallbackActive && fbWebView == null) return
        fallbackActive = false
        fbTime = 0.0
        fbDuration = 0.0
        fbPaused = true
        fbMuted = false
        fbPending = null
        fbAppliedOnce = false
        removeWebView()
        try { playerView.visibility = View.VISIBLE } catch (_: Throwable) {}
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
        if (fallbackActive) {
            // Web player may not have a <video> element yet; remember the intent
            // and re-apply it once the probe sees a duration.
            if (fbDuration <= 0.0) fbPending = action
            applyFallback(action)
            return
        }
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

    fun isReady(): Boolean =
        if (fallbackActive) fbDuration > 0.0
        else mediaReady && player.playbackState != Player.STATE_IDLE

    fun isBusy(): Boolean = resolving

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        if (fallbackActive) {
            val d = if (fbDuration.isFinite() && fbDuration > 0.0) fbDuration else 0.0
            cb(fbTime, d, if (d <= 0.0) true else fbPaused)
            return
        }
        val p = player
        val position = p.currentPosition.toDouble() / 1000.0
        val duration = p.duration.toDouble() / 1000.0
        val paused = !p.playWhenReady || p.playbackState == Player.STATE_IDLE ||
            p.playbackState == Player.STATE_BUFFERING
        cb(position, if (duration.isFinite() && duration > 0) duration else 0.0, paused)
    }

    fun destroy() {
        scope.cancel()
        destroyFallback()
        playerView.player = null
        player.release()
    }
}
