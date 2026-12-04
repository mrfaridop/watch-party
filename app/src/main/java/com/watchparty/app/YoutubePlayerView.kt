package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener

/** YouTube embed URL. `origin`/`widget_referrer` are required since the 2025 referer change. */
fun embedUrl(videoId: String): String =
    "https://www.youtube.com/embed/$videoId" +
        "?autoplay=0&playsinline=1&rel=0&modestbranding=1&controls=1&fs=1&enablejsapi=1" +
        "&origin=https%3A%2F%2Fwww.youtube.com" +
        "&widget_referrer=https%3A%2F%2Fwww.youtube.com"

fun watchUrl(videoId: String): String = "https://m.youtube.com/watch?v=$videoId"

/**
 * Native wrapper around a single YouTube WebView.
 *
 * The real YouTube web player runs inside the WebView (Teleparty's hybrid
 * model) so BotGuard / 403 videos still play.
 *
 * Since late 2025 YouTube rejects embedded players that arrive without a valid
 * Referer/Origin (error 153). We therefore:
 *   1. load the embed with a youtube.com Referer + origin params, and
 *   2. automatically fall back to the full m.youtube.com watch page if the
 *      embed reports 153/150/101 or never creates a <video> element.
 */
@SuppressLint("SetJavaScriptEnabled")
class YoutubePlayerView(context: Context) {

    private var loaded = ""
    private var videoId = ""
    private var usingWatchPage = false

    // A play/pause/seek that arrives while YouTube is still creating its
    // <video> element is kept here and applied as soon as the player is ready.
    // Only the newest command matters, so play → pause ends paused.
    private var pendingAction: String? = null
    private var pendingVideoId = ""
    private var pollerRunning = false

    private val errorCheck = object : Runnable {
        override fun run() {
            if (usingWatchPage || videoId.isBlank()) return
            checkEmbedError(0)
        }
    }

    val webView: WebView = WebView(context).apply {
        setBackgroundColor(Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.allowFileAccess = false
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        try {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        } catch (_: Throwable) {
        }

        webChromeClient = WebChromeClient()
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                return !isAllowedUrl(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (usingWatchPage) {
                    view?.evaluateJavascript(WATCH_INJECT_JS, null)
                } else {
                    view?.evaluateJavascript(UNMUTE_JS, null)
                    // Some embed-restricted videos report the error as soon as the
                    // page finishes; check immediately instead of waiting for the
                    // delayed timer so the watch-page fallback starts sooner.
                    checkEmbedError(0)
                }
            }
        }
    }

    fun load(id: String) {
        if (id.isBlank() || id == loaded) return
        loaded = id
        videoId = id
        usingWatchPage = false
        cancelPending()
        webView.removeCallbacks(errorCheck)
        loadEmbed()
        webView.postDelayed(errorCheck, 4_500L)
    }

    private fun loadEmbed() {
        val url = embedUrl(videoId)
        try {
            webView.loadUrl(url, mapOf("Referer" to "https://www.youtube.com/"))
        } catch (_: Throwable) {
            try {
                webView.loadUrl(url)
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadWatchPage() {
        if (usingWatchPage) return
        usingWatchPage = true
        webView.removeCallbacks(errorCheck)
        try {
            webView.loadUrl(watchUrl(videoId), mapOf("Referer" to "https://www.youtube.com/"))
        } catch (_: Throwable) {
            try {
                webView.loadUrl(watchUrl(videoId))
            } catch (_: Throwable) {
            }
        }
    }

    private fun checkEmbedError(attempt: Int) {
        if (usingWatchPage || videoId.isBlank()) return
        try {
            webView.evaluateJavascript(ERROR_JS) { raw ->
                if (usingWatchPage || videoId.isBlank()) return@evaluateJavascript
                val o = parseJson(raw) ?: return@evaluateJavascript
                if (o.optBoolean("err", false)) {
                    loadWatchPage()
                } else if (!o.optBoolean("hasVideo", false)) {
                    if (attempt < 2) {
                        webView.postDelayed({ checkEmbedError(attempt + 1) }, 3_500L)
                    } else {
                        loadWatchPage()
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun play(t: Double) = runWhenReady(
        "v.muted=false;v.volume=1;v.currentTime=" + t + ";" +
            "var p=v.play();if(p&&p.catch)p.catch(function(){});",
    )

    fun pause(t: Double) = runWhenReady("v.currentTime=" + t + ";v.pause();")

    fun seek(t: Double) = runWhenReady("v.currentTime=" + t + ";")

    /**
     * Keeps the newest command until the YouTube player is genuinely ready.
     * The old implementation polled for only ~6 s, so a slow embed/fallback
     * swallowed the peer's play command and the second phone stayed paused.
     */
    private fun runWhenReady(action: String) {
        val target = videoId
        if (target.isBlank()) return
        pendingVideoId = target
        pendingAction = action
        if (pollerRunning) return
        pollerRunning = true
        val deadline = System.currentTimeMillis() + 40_000L

        val poll = object : Runnable {
            override fun run() {
                if (!pollerRunning) return
                if (videoId.isBlank() || pendingVideoId != videoId) {
                    cancelPending()
                    return
                }
                try {
                    webView.evaluateJavascript(READY_JS) { raw ->
                        if (!pollerRunning) return@evaluateJavascript
                        if (pendingVideoId != videoId) {
                            cancelPending()
                            return@evaluateJavascript
                        }
                        if (raw?.trim('"') == "1") {
                            val act = pendingAction
                            pendingAction = null
                            pollerRunning = false
                            if (act != null) {
                                js(
                                    "(function(){try{var v=document.querySelector('video');" +
                                        "if(!v)return;try{" + act + "}catch(e){}}catch(e){}})()",
                                )
                            }
                        } else if (System.currentTimeMillis() > deadline) {
                            cancelPending()
                        } else {
                            webView.postDelayed(this, 300L)
                        }
                    }
                } catch (_: Throwable) {
                    cancelPending()
                }
            }
        }
        webView.post(poll)
    }

    private fun cancelPending() {
        pendingAction = null
        pendingVideoId = ""
        pollerRunning = false
    }

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        try {
            webView.evaluateJavascript(STATE_JS) { raw ->
                val o = parseJson(raw) ?: return@evaluateJavascript
                if (o.has("no")) return@evaluateJavascript
                cb(o.optDouble("t", 0.0), o.optDouble("d", 0.0), o.optBoolean("p", true))
            }
        } catch (_: Throwable) {
        }
    }

    fun destroy() {
        cancelPending()
        webView.removeCallbacks(errorCheck)
        try {
            webView.loadUrl("about:blank")
        } catch (_: Throwable) {
        }
        try {
            webView.stopLoading()
        } catch (_: Throwable) {
        }
        try {
            webView.destroy()
        } catch (_: Throwable) {
        }
    }

    private fun parseJson(raw: String?): JSONObject? {
        if (raw == null || raw == "null") return null
        return try {
            val parsed = JSONTokener(raw).nextValue()
            val text = if (parsed is String) parsed else raw
            JSONObject(text)
        } catch (_: Throwable) {
            null
        }
    }

    private fun js(code: String) {
        try {
            webView.evaluateJavascript(code, null)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private fun isAllowedUrl(url: String): Boolean =
            url.startsWith("https://www.youtube.com/") ||
                url.startsWith("https://m.youtube.com/") ||
                url.startsWith("https://youtube.com/") ||
                url.startsWith("https://youtu.be/") ||
                url.startsWith("https://consent.youtube.com/") ||
                url.startsWith("https://accounts.google.com/")

        private const val STATE_JS =
            "(function(){try{var v=document.querySelector('video');if(!v)return '{\"no\":1}';" +
                "return JSON.stringify({t:v.currentTime||0,d:v.duration||0,p:!!v.paused});" +
                "}catch(e){return '{}'}})()"

        private const val READY_JS =
            "(function(){try{var v=document.querySelector('video');if(!v)return 0;" +
                "if(v.duration>0||v.readyState>0||v.currentSrc)return 1;return 0;" +
                "}catch(e){return 0}})()"

        private const val ERROR_JS =
            "(function(){try{var b=document.body?document.body.innerText:'';" +
                "var err=/Error\\s*1(?:52|53|50|01)|configuration error|Video unavailable|" +
                "This video is unavailable/i.test(b);" +
                "var e=!!document.querySelector('.ytp-error, .ytp-error-content-wrap, #error-screen');" +
                "var v=document.querySelector('video');" +
                "return JSON.stringify({err:!!(err||e),hasVideo:!!v});}catch(e){return '{}'}})()"

        private const val UNMUTE_JS =
            "(function(){var run=function(){var v=document.querySelector('video');" +
                "if(!v)return false;try{v.muted=false;v.volume=1;}catch(e){}return true;};" +
                "if(run())return;var n=0;var iv=setInterval(function(){" +
                "if(run()||++n>24)clearInterval(iv);},250);})()"

        private const val WATCH_INJECT_JS =
            "(function(){try{" +
                "var st=document.getElementById('wp-hide');" +
                "if(!st){st=document.createElement('style');st.id='wp-hide';" +
                "st.textContent=" +
                "'#masthead-container,ytm-header,#header,.ytp-pause-overlay,.ytp-chrome-top{display:none!important}'+" +
                "'html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important}'+" +
                "'ytm-player{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;z-index:9!important}'+" +
                "'video{object-fit:contain!important}';" +
                "document.head.appendChild(st);}" +
                "var bs=document.querySelectorAll('button');" +
                "for(var i=0;i<bs.length;i++){var t=(bs[i].innerText||'').toLowerCase();" +
                "if(t.indexOf('accept all')>=0||t.indexOf('reject all')>=0){bs[i].click();break;}}" +
                "var v=document.querySelector('video');if(v){v.muted=false;v.volume=1;}" +
                "}catch(e){}})()"
    }
}
