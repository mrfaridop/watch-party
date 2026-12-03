package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener

/** YouTube embed URL. The web player solves BotGuard/403 for every video. */
fun embedUrl(videoId: String): String =
    "https://www.youtube.com/embed/$videoId" +
        "?autoplay=0&playsinline=1&rel=0&modestbranding=1&controls=1&fs=1&enablejsapi=1"

/**
 * Native wrapper around a single YouTube WebView.
 *
 * The real YouTube web player runs inside the WebView (exactly the hybrid
 * approach Teleparty uses) so blocked / BotGuard videos still play. Compose
 * draws the surrounding UI and the player is controlled through injected JS.
 */
@SuppressLint("SetJavaScriptEnabled")
class YoutubePlayerView(context: Context) {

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
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        try {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        } catch (_: Throwable) {
        }

        webChromeClient = WebChromeClient()
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(UNMUTE_JS, null)
            }
        }
    }

    private var loaded = ""

    fun load(videoId: String) {
        if (videoId.isBlank() || videoId == loaded) return
        loaded = videoId
        try {
            webView.loadUrl(embedUrl(videoId))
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
     * Runs [action] as soon as a <video> element exists. YouTube's embed takes
     * a moment to create the element, so a play/pause command that arrives
     * right after a load must wait instead of being dropped.
     */
    private fun runWhenReady(action: String) {
        val script = "(function(){var run=function(){var v=document.querySelector('video');" +
            "if(!v)return false;try{" + action + "}catch(e){}return true;};" +
            "if(run())return;var n=0;var iv=setInterval(function(){" +
            "if(run()||++n>24)clearInterval(iv);},250);})()"
        js(script)
    }

    fun readState(cb: (time: Double, duration: Double, paused: Boolean) -> Unit) {
        try {
            webView.evaluateJavascript(STATE_JS) { raw ->
                try {
                    if (raw == null || raw == "null") return@evaluateJavascript
                    val parsed = JSONTokener(raw).nextValue()
                    val text = if (parsed is String) parsed else raw
                    val o = JSONObject(text)
                    if (o.has("no")) return@evaluateJavascript
                    cb(o.optDouble("t", 0.0), o.optDouble("d", 0.0), o.optBoolean("p", true))
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun destroy() {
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

    private fun js(code: String) {
        try {
            webView.evaluateJavascript(code, null)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val STATE_JS =
            "(function(){try{var v=document.querySelector('video');if(!v)return '{\"no\":1}';" +
                "return JSON.stringify({t:v.currentTime||0,d:v.duration||0,p:!!v.paused});" +
                "}catch(e){return '{}'}})()"

        private const val UNMUTE_JS =
            "(function(){var run=function(){var v=document.querySelector('video');" +
                "if(!v)return false;try{v.muted=false;v.volume=1;}catch(e){}return true;};" +
                "if(run())return;var n=0;var iv=setInterval(function(){" +
                "if(run()||++n>24)clearInterval(iv);},250);})()"
    }
}
