package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

private val BROWSE_PLAYLIST_REGEX = Regex("[?&]list=([A-Za-z0-9_-]{10,})")

private fun extractBrowsePlaylistId(url: String): String? =
    BROWSE_PLAYLIST_REGEX.find(url)?.groupValues?.getOrNull(1)

@SuppressLint("SetJavaScriptEnabled")
class BrowseWebHolder(context: Context) {
    var detectedVideoId by mutableStateOf<String?>(null)
        private set
    var detectedPlaylistId by mutableStateOf<String?>(null)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var firstVisualReady by mutableStateOf(false)
        private set
    var loadProgress by mutableIntStateOf(0)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set

    private var isActive = false
    private var startedLoad = false
    private var destroyed = false

    val webView: WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // Match app dark background instead of harsh black so there is never a black flash
        setBackgroundColor(0xFF0B141A.toInt())

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            userAgentString =
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                loadProgress = newProgress
                if (newProgress >= 55 && !firstVisualReady) {
                    firstVisualReady = true
                }
            }
        }

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                loadError = null
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                firstVisualReady = true
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                detectedVideoId = url?.let { extractVideoId(it) }
                detectedPlaylistId = url?.let { extractBrowsePlaylistId(it) }
                canGoBack = view?.canGoBack() == true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                firstVisualReady = true
                loadProgress = 100
                detectedVideoId = url?.let { extractVideoId(it) }
                detectedPlaylistId = url?.let { extractBrowsePlaylistId(it) }
                canGoBack = view?.canGoBack() == true
                try {
                    cookieManager.flush()
                } catch (_: Throwable) {
                }
                if (!isActive && !destroyed) {
                    pausePageMedia()
                    try {
                        view?.onPause()
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    firstVisualReady = true
                    loadError = "YouTube load nahi ho paya. Internet check karke Retry dabao."
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                    firstVisualReady = true
                    loadError = "YouTube page error (${errorResponse?.statusCode}). Retry dabao."
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return true
                val scheme = uri.scheme?.lowercase() ?: return true
                if (scheme == "http") {
                    val upgraded = uri.toString().replaceFirst("http://", "https://", ignoreCase = true)
                    view?.loadUrl(upgraded)
                    return true
                }
                return scheme != "https"
            }
        }
    }

    fun preloadIfNeeded() {
        if (destroyed || startedLoad) return
        startedLoad = true
        try {
            webView.loadUrl("https://m.youtube.com")
        } catch (_: Throwable) {
        }
    }

    fun onEnterBrowse() {
        isActive = true
        if (destroyed) return
        preloadIfNeeded()
        try {
            webView.onResume()
            webView.resumeTimers()
        } catch (_: Throwable) {
        }
    }

    fun onLeaveBrowse() {
        isActive = false
        if (destroyed) return
        pausePageMedia()
        if (firstVisualReady) {
            try {
                webView.onPause()
            } catch (_: Throwable) {
            }
        }
    }

    private fun pausePageMedia() {
        if (destroyed || !startedLoad) return
        try {
            webView.evaluateJavascript(
                "document.querySelectorAll('video,audio').forEach(function(e){try{e.pause();}catch(_){}});",
                null,
            )
        } catch (_: Throwable) {
        }
    }

    fun reload() {
        if (destroyed) return
        loadError = null
        try {
            val cur = webView.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                webView.loadUrl("https://m.youtube.com")
            } else {
                webView.reload()
            }
        } catch (_: Throwable) {
        }
    }

    fun goBack() {
        if (!destroyed && webView.canGoBack()) {
            webView.goBack()
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        try {
            webView.stopLoading()
            webView.onPause()
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        } catch (_: Throwable) {
        }
    }
}

@Composable
fun BrowseScreen(
    holder: BrowseWebHolder,
    onLoadVideo: (String) -> Unit,
    onAddToQueue: (String) -> Unit,
    onLoadPlaylist: (playlistId: String, seedVideoId: String?) -> Unit,
    onAddPlaylistToQueue: (playlistId: String, seedVideoId: String?) -> Unit,
) {
    LaunchedEffect(holder) {
        holder.onEnterBrowse()
    }

    DisposableEffect(holder) {
        onDispose {
            holder.onLeaveBrowse()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Wa.DarkBg)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        AndroidView(
            factory = {
                val v = holder.webView
                (v.parent as? ViewGroup)?.removeView(v)
                v
            },
            onRelease = { v ->
                (v.parent as? ViewGroup)?.removeView(v)
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!holder.firstVisualReady) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Wa.DarkBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = Wa.Green,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "YouTube khul raha hai…",
                        color = Wa.DarkMuted,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }

        val errMsg = holder.loadError
        if (errMsg != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Wa.DarkBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp),
                ) {
                    Text(
                        text = errMsg,
                        color = Wa.DarkText,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Spacer(Modifier.height(14.dp))
                    GradientButton(
                        text = "Retry",
                        enabled = true,
                        onClick = { holder.reload() },
                        modifier = Modifier.width(120.dp),
                        height = 40.dp,
                    )
                }
            }
        }

        if (holder.loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { holder.loadProgress / 100f },
                color = Wa.Green,
                trackColor = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .align(Alignment.TopCenter),
            )
        }

        val id = holder.detectedVideoId
        val playlistId = holder.detectedPlaylistId
        if ((id != null || playlistId != null) && errMsg == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 18.dp)
                    .fillMaxWidth()
                    .shadow(10.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Wa.Green)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Wa.DarkBg)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (playlistId != null) "Play playlist in Party" else "Play this in Party",
                        color = Wa.DarkBg,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Text(
                        text = if (playlistId != null) {
                            "Loads full playlist to shared queue"
                        } else {
                            "Synced ExoPlayer on both phones"
                        },
                        color = Wa.DarkBg.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Box(
                    modifier = Modifier
                        .hyperClickable(pressedScale = 0.93f) {
                            if (playlistId != null) {
                                onLoadPlaylist(playlistId, id)
                            } else if (id != null) {
                                onLoadVideo(id)
                            }
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wa.DarkBg)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        "Load",
                        color = Wa.Green,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .hyperClickable(pressedScale = 0.93f) {
                            if (playlistId != null) {
                                onAddPlaylistToQueue(playlistId, id)
                            } else if (id != null) {
                                onAddToQueue(id)
                            }
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wa.DarkBg)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "Add to queue",
                        tint = Wa.Green,
                        modifier = Modifier.width(18.dp),
                    )
                }
            }
        }
    }
}
