package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

enum class BrowseProvider { YOUTUBE, YOUTUBE_MUSIC, SPOTIFY }
enum class SpotifyBrowseMode { WEB, QUICK_SYNC }

private val BROWSE_PLAYLIST_REGEX = Regex("[?&]list=([A-Za-z0-9_-]{10,})")
private val BROWSE_VL_PLAYLIST_REGEX = Regex("/browse/VL([A-Za-z0-9_-]{10,})")
private val YTM_ACCENT = Color(0xFFFF1E42)
private val YTM_ACCENT_LIGHT = Color(0xFFD50032)
private val SPOTIFY_GREEN = Color(0xFF1DB954)
private const val YT_HOME_URL = "https://m.youtube.com"
private const val YTM_HOME_URL = "https://music.youtube.com/"
private const val SPOTIFY_HOME_URL = "https://open.spotify.com/"
private const val SPOTIFY_LOGIN_URL = "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
private const val RESUME_WEBVIEW_MEDIA_GUARD_JS = "window.__wpBrowseInactive = false;"
private const val PAUSE_WEBVIEW_MEDIA_JS = """
(function(){
  window.__wpBrowseInactive = true;
  if (!window.__wpMediaGuard) {
    window.__wpMediaGuard = true;
    document.addEventListener('play', function(ev) {
      if (window.__wpBrowseInactive && ev && ev.target && typeof ev.target.pause === 'function') {
        try { ev.target.pause(); } catch(_){}
      }
    }, true);
  }
  try {
    var mp = document.getElementById('movie_player');
    if (mp && typeof mp.pauseVideo === 'function') mp.pauseVideo();
  } catch(_){}
  document.querySelectorAll('video,audio').forEach(function(e){
    try { e.pause(); } catch(_){}
  });
})();
"""

private const val YTM_STATE_EXTRACT_JS = """
(function(){
  try {
    var vid = '';
    var listId = '';
    var href = location.href || '';
    var mV = href.match(/[?&]v=([A-Za-z0-9_-]{11})/);
    var urlHasVideo = !!mV;
    if (mV) vid = mV[1];
    var mL = href.match(/[?&]list=([A-Za-z0-9_-]{10,})/) || href.match(/\/browse\/VL([A-Za-z0-9_-]{10,})/);
    if (mL) listId = mL[1];

    if (!vid) {
      try {
        var mp = document.getElementById('movie_player');
        if (mp && typeof mp.getVideoData === 'function') {
          var vd = mp.getVideoData();
          if (vd && typeof vd.video_id === 'string' && /^[A-Za-z0-9_-]{11}$/.test(vd.video_id)) {
            vid = vd.video_id;
          }
        }
      } catch(_){}
    }
    if (!vid) {
      try {
        var pEl = document.querySelector('ytmusic-player');
        var api = pEl && (pEl.playerApi || pEl.playerApi_);
        if (api && typeof api.getVideoData === 'function') {
          var vd2 = api.getVideoData();
          if (vd2 && typeof vd2.video_id === 'string' && /^[A-Za-z0-9_-]{11}$/.test(vd2.video_id)) {
            vid = vd2.video_id;
          }
        }
      } catch(_){}
    }
    if (!vid) {
      var bar = document.querySelector('ytmusic-player-bar, #movie_player');
      if (bar) {
        var a = bar.querySelector('a[href*="v="]');
        if (a && a.href) {
          var ma = a.href.match(/[?&]v=([A-Za-z0-9_-]{11})/);
          if (ma) vid = ma[1];
        }
        if (!vid) {
          var img = bar.querySelector('img[src*="/vi/"]');
          if (img && img.src) {
            var mi = img.src.match(/\/vi\/([A-Za-z0-9_-]{11})\//);
            if (mi) vid = mi[1];
          }
        }
      }
    }
    if (!listId && /^\/browse\/MPREb_/.test(location.pathname || '')) {
      var al = document.querySelector('ytmusic-responsive-header-renderer a[href*="list="], ytmusic-detail-header-renderer a[href*="list="], a[href*="playlist?list=OLAK"], a[href*="list=OLAK"]');
      if (al && al.href) {
        var ml = al.href.match(/[?&]list=([A-Za-z0-9_-]{10,})/);
        if (ml) listId = ml[1];
      }
    }
    return JSON.stringify({ videoId: vid, playlistId: listId, urlHasVideo: urlHasVideo });
  } catch (e) {
    return JSON.stringify({ videoId: '', playlistId: '', urlHasVideo: false });
  }
})();
"""

private fun extractBrowsePlaylistId(url: String): String? =
    BROWSE_PLAYLIST_REGEX.find(url)?.groupValues?.getOrNull(1)
        ?: BROWSE_VL_PLAYLIST_REGEX.find(url)?.groupValues?.getOrNull(1)

private fun buildCleanMobileUa(context: Context): String {
    val raw = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
    if (raw.isNotBlank()) {
        val cleaned = raw
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace("Version/4.0 ", "")
            .trim()
        if (cleaned.contains("Chrome/")) return cleaned
    }
    return "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
}

private fun buildCleanDesktopUa(context: Context): String {
    val raw = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
    val chromeVer = Regex("Chrome/([0-9.]+)").find(raw)?.groupValues?.getOrNull(1) ?: "134.0.0.0"
    return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/$chromeVer Safari/537.36"
}

/**
 * Fallback guard injected on open.spotify.com ONLY:
 * - Leaves native Widevine EME completely untouched whenever Android WebView grants it.
 * - ONLY if native requestMediaKeySystemAccess rejects (e.g. custom ROM / broken Widevine HAL),
 *   returns a minimal compliant stub so Spotify's UI never locks into "Playback disabled" and
 *   remains fully usable for login, browsing playlists/Liked Songs, and syncing into Watch Party.
 */
private const val SPOTIFY_EME_FALLBACK_JS = """
(function(){
  if (window.__wpEmeGuarded) return;
  window.__wpEmeGuarded = true;
  if (!navigator || typeof navigator.requestMediaKeySystemAccess !== 'function') return;
  var orig = navigator.requestMediaKeySystemAccess.bind(navigator);
  navigator.requestMediaKeySystemAccess = function(keySystem, configs) {
    return orig(keySystem, configs).catch(function() {
      var cfg = (Array.isArray(configs) && configs.length > 0) ? configs[0] : {};
      var fakeSession = {
        sessionId: 'wp-sync',
        expiration: NaN,
        closed: new Promise(function(){}),
        keyStatuses: new Map(),
        addEventListener: function(){},
        removeEventListener: function(){},
        generateRequest: function(){ return Promise.resolve(); },
        load: function(){ return Promise.resolve(false); },
        update: function(){ return Promise.resolve(); },
        close: function(){ return Promise.resolve(); },
        remove: function(){ return Promise.resolve(); }
      };
      var fakeKeys = {
        createSession: function(){ return fakeSession; },
        setServerCertificate: function(){ return Promise.resolve(true); }
      };
      return {
        keySystem: keySystem || 'com.widevine.alpha',
        getConfiguration: function(){ return cfg; },
        createMediaKeys: function(){ return Promise.resolve(fakeKeys); }
      };
    });
  };
})();
"""

/**
 * Extracts rendered Spotify track metadata (title + artists) directly from the logged-in
 * open.spotify.com DOM. Enables syncing Liked Songs (/collection/tracks), Daily Mixes,
 * Discover Weekly, and private playlists that public embed endpoints cannot access.
 */
private const val SPOTIFY_DOM_EXTRACT_JS = """
(function(){
  try {
    var tracks = [];
    var seen = {};
    function pushTrack(title, artists, sid) {
      title = (title || '').replace(/\s+/g, ' ').trim();
      artists = (artists || '').replace(/\s+/g, ' ').trim();
      if (!title || title.length < 1) return;
      var key = (sid || (title.toLowerCase() + '|' + artists.toLowerCase()));
      if (seen[key]) return;
      seen[key] = true;
      tracks.push({ title: title, artists: artists, spotifyId: sid || '' });
    }
    var h1 = document.querySelector('h1');
    var pageTitle = h1 ? (h1.innerText || '').trim() : (document.title || '').replace(/\s*[-|•]\s*Spotify.*$/i, '').trim();

    // 1. Desktop & modern mobile tracklist rows
    var rows = document.querySelectorAll('[data-testid="tracklist-row"], [role="row"]');
    for (var i = 0; i < rows.length && tracks.length < 30; i++) {
      var row = rows[i];
      var tLink = row.querySelector('a[href*="/track/"]') || row.querySelector('[data-testid="internal-track-link"]');
      var titleEl = tLink || row.querySelector('div[dir="auto"]');
      var title = titleEl ? (titleEl.innerText || '').split('\n')[0].trim() : '';
      var sid = '';
      if (tLink && tLink.getAttribute('href')) {
        var m = tLink.getAttribute('href').match(/\/track\/([A-Za-z0-9]{10,})/);
        if (m) sid = m[1];
      }
      var artistEls = row.querySelectorAll('a[href*="/artist/"]');
      var artistNames = [];
      for (var j = 0; j < artistEls.length; j++) {
        var aName = (artistEls[j].innerText || '').trim();
        if (aName && artistNames.indexOf(aName) === -1) artistNames.push(aName);
      }
      if (title) pushTrack(title, artistNames.join(', '), sid);
    }

    // 2. Fallback for mobile web player track anchors
    if (tracks.length === 0) {
      var anchors = document.querySelectorAll('a[href*="/track/"]');
      for (var k = 0; k < anchors.length && tracks.length < 30; k++) {
        var a = anchors[k];
        var href = a.getAttribute('href') || '';
        var tm = href.match(/\/track\/([A-Za-z0-9]{10,})/);
        var sid2 = tm ? tm[1] : '';
        var text = (a.innerText || '').trim();
        if (!text) continue;
        var lines = text.split('\n').map(function(x){ return x.trim(); }).filter(Boolean);
        var tName = lines[0] || '';
        var aText = lines.length > 1 ? lines.slice(1).join(', ') : '';
        if (!aText && a.parentElement) {
          var sibArtists = a.parentElement.querySelectorAll('a[href*="/artist/"]');
          var arr = [];
          for (var z = 0; z < sibArtists.length; z++) {
            var nm = (sibArtists[z].innerText || '').trim();
            if (nm && arr.indexOf(nm) === -1) arr.push(nm);
          }
          aText = arr.join(', ');
        }
        pushTrack(tName, aText, sid2);
      }
    }

    // 3. Single track page fallback
    if (tracks.length === 0 && /\/track\/([A-Za-z0-9]{10,})/.test(location.pathname)) {
      var sm = location.pathname.match(/\/track\/([A-Za-z0-9]{10,})/);
      var singleArtists = [];
      var aNodes = document.querySelectorAll('a[href*="/artist/"]');
      for (var q = 0; q < aNodes.length && singleArtists.length < 3; q++) {
        var an = (aNodes[q].innerText || '').trim();
        if (an && singleArtists.indexOf(an) === -1) singleArtists.push(an);
      }
      if (pageTitle) pushTrack(pageTitle, singleArtists.join(', '), sm ? sm[1] : '');
    }

    return JSON.stringify({ collectionTitle: pageTitle || '', tracks: tracks });
  } catch (e) {
    return JSON.stringify({ collectionTitle: '', tracks: [] });
  }
})();
"""

data class ExtractedSpotifyDom(
    val collectionTitle: String,
    val tracks: List<SpotifyTrackMeta>,
)

@SuppressLint("SetJavaScriptEnabled")
class BrowseWebHolder(private val context: Context) {
    var provider by mutableStateOf(BrowseProvider.YOUTUBE)
        private set
    var spotifyMode by mutableStateOf(SpotifyBrowseMode.WEB)
        private set
    var spotifyDesktopMode by mutableStateOf(false)
        private set

    // YouTube state
    var detectedVideoId by mutableStateOf<String?>(null)
        private set
    var detectedPlaylistId by mutableStateOf<String?>(null)
        private set
    var ytCanGoBack by mutableStateOf(false)
        private set
    var ytFirstVisualReady by mutableStateOf(false)
        private set
    var ytLoadProgress by mutableIntStateOf(0)
        private set
    var ytLoadError by mutableStateOf<String?>(null)
        private set

    // YouTube Music state
    var detectedYtmVideoId by mutableStateOf<String?>(null)
        private set
    var detectedYtmPlaylistId by mutableStateOf<String?>(null)
        private set
    var ytmUrlHasVideo by mutableStateOf(false)
        private set
    var ytmCanGoBack by mutableStateOf(false)
        private set
    var ytmFirstVisualReady by mutableStateOf(false)
        private set
    var ytmLoadProgress by mutableIntStateOf(0)
        private set
    var ytmLoadError by mutableStateOf<String?>(null)
        private set

    // Spotify WebView state
    var detectedSpotifyLink by mutableStateOf<ParsedSpotifyLink?>(null)
        private set
    var detectedSpotifyLikedSongs by mutableStateOf(false)
        private set
    var spotifyCurrentUrl by mutableStateOf("")
        private set
    var spCanGoBack by mutableStateOf(false)
        private set
    var spFirstVisualReady by mutableStateOf(false)
        private set
    var spLoadProgress by mutableIntStateOf(0)
        private set
    var spLoadError by mutableStateOf<String?>(null)
        private set

    // Active OAuth popup WebView (e.g. "Continue with Google / Facebook / Apple" inside Spotify login)
    var popupWebView by mutableStateOf<WebView?>(null)
        private set
    var popupLoading by mutableStateOf(false)
        private set
    var popupLoadError by mutableStateOf<String?>(null)
        private set

    val canGoBack: Boolean
        get() = when {
            popupWebView != null -> true
            provider == BrowseProvider.YOUTUBE -> ytCanGoBack
            provider == BrowseProvider.YOUTUBE_MUSIC -> ytmCanGoBack
            provider == BrowseProvider.SPOTIFY && spotifyMode == SpotifyBrowseMode.WEB -> spCanGoBack
            else -> false
        }

    private val cleanMobileUa = buildCleanMobileUa(context)
    private val cleanDesktopUa = buildCleanDesktopUa(context)

    private var isActive = false
    private var ytStartedLoad = false
    private var ytmStartedLoad = false
    private var spStartedLoad = false
    private var destroyed = false

    private fun createYoutubeFamilyWebView(
        targetProvider: BrowseProvider,
        label: String,
        onProgress: (Int) -> Unit,
        onFirstReady: () -> Unit,
        onError: (String?) -> Unit,
        onUrlUpdated: (WebView?, String?) -> Unit,
        onPageFinishedExtra: () -> Unit = {},
    ): WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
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
            userAgentString = cleanMobileUa
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                onProgress(newProgress)
                if (newProgress >= 55) {
                    onFirstReady()
                }
            }
        }

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                onError(null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                onFirstReady()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                onUrlUpdated(view, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                onFirstReady()
                onProgress(100)
                onUrlUpdated(view, url)
                onPageFinishedExtra()
                try {
                    cookieManager.flush()
                    if (url != null && url.contains("youtube.com", ignoreCase = true) &&
                        YoutubeResolver.hasSignedInYoutubeSession()
                    ) {
                        YoutubeResolver.onYoutubeWebSignedIn()
                    }
                } catch (_: Throwable) {
                }
                if ((!isActive || provider != targetProvider) && !destroyed) {
                    pauseWebViewMedia(this@apply)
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
                    onFirstReady()
                    onProgress(0)
                    onError("Couldn't load $label. Check your connection and tap Retry.")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                    onFirstReady()
                    onProgress(0)
                    onError("$label page error (${errorResponse?.statusCode}). Tap Retry.")
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return true
                val scheme = uri.scheme?.lowercase() ?: return true
                if (scheme == "http") {
                    if (request.isForMainFrame) {
                        val upgraded = uri.toString().replaceFirst("http://", "https://", ignoreCase = true)
                        view?.loadUrl(upgraded)
                    }
                    return true
                }
                if (scheme != "https") return true
                val host = uri.host?.lowercase().orEmpty()
                return host == "play.google.com" || host == "apps.apple.com"
            }
        }
    }

    val youtubeWebView: WebView = createYoutubeFamilyWebView(
        targetProvider = BrowseProvider.YOUTUBE,
        label = "YouTube",
        onProgress = { ytLoadProgress = it },
        onFirstReady = { if (!ytFirstVisualReady) ytFirstVisualReady = true },
        onError = { ytLoadError = it },
        onUrlUpdated = { view, url ->
            detectedVideoId = url?.let { extractVideoId(it) }
            detectedPlaylistId = url?.let { extractBrowsePlaylistId(it) }
            ytCanGoBack = view?.canGoBack() == true
        },
    )

    val ytMusicWebView: WebView = createYoutubeFamilyWebView(
        targetProvider = BrowseProvider.YOUTUBE_MUSIC,
        label = "YouTube Music",
        onProgress = { ytmLoadProgress = it },
        onFirstReady = { if (!ytmFirstVisualReady) ytmFirstVisualReady = true },
        onError = { ytmLoadError = it },
        onUrlUpdated = { view, url ->
            val urlVid = url?.let { extractVideoId(it) }
            val urlList = url?.let { extractBrowsePlaylistId(it) }
            ytmUrlHasVideo = urlVid != null
            if (urlVid != null) detectedYtmVideoId = urlVid
            detectedYtmPlaylistId = urlList
            ytmCanGoBack = view?.canGoBack() == true
            pollYtMusicDomState()
        },
        onPageFinishedExtra = { pollYtMusicDomState() },
    )

    val spotifyWebView: WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        setBackgroundColor(0xFF121212.toInt())

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            userAgentString = cleanMobileUa
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                spLoadProgress = newProgress
                if (newProgress >= 50 && !spFirstVisualReady) {
                    spFirstVisualReady = true
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                val req = request ?: return
                val protectedOnly = req.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }
                if (protectedOnly.isNotEmpty()) {
                    try {
                        req.grant(protectedOnly.toTypedArray())
                    } catch (_: Throwable) {
                    }
                } else {
                    try {
                        req.deny()
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                if (destroyed || resultMsg == null) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = createAuthPopupWebView()
                closePopup()
                popupWebView = popup
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (window == null || window === popupWebView) {
                    closePopup()
                }
            }
        }

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                spLoadError = null
                updateSpotifyUrlState(view, url)
                if (url != null && url.startsWith("https://open.spotify.com", ignoreCase = true)) {
                    try {
                        view?.evaluateJavascript(SPOTIFY_EME_FALLBACK_JS, null)
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                spFirstVisualReady = true
                if (url != null && url.startsWith("https://open.spotify.com", ignoreCase = true)) {
                    try {
                        view?.evaluateJavascript(SPOTIFY_EME_FALLBACK_JS, null)
                    } catch (_: Throwable) {
                    }
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                updateSpotifyUrlState(view, url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                spFirstVisualReady = true
                spLoadProgress = 100
                updateSpotifyUrlState(view, url)
                try {
                    cookieManager.flush()
                } catch (_: Throwable) {
                }
                if ((!isActive || provider != BrowseProvider.SPOTIFY || spotifyMode != SpotifyBrowseMode.WEB) && !destroyed) {
                    pauseWebViewMedia(this@apply)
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
                    spFirstVisualReady = true
                    spLoadProgress = 0
                    spLoadError = "Couldn't load Spotify. Check your connection and tap Retry."
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                    spFirstVisualReady = true
                    spLoadProgress = 0
                    spLoadError = "Spotify page error (${errorResponse?.statusCode}). Tap Retry."
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val uri = request?.url ?: return true
                val rawUrl = uri.toString()
                val scheme = uri.scheme?.lowercase() ?: return true
                if (scheme == "http") {
                    if (request.isForMainFrame) {
                        view?.loadUrl(rawUrl.replaceFirst("http://", "https://", ignoreCase = true))
                    }
                    return true
                }
                if (scheme != "https") {
                    // Block spotify://, intent://, market:// so Spotify stays inside Watch Party.
                    return true
                }
                val host = uri.host?.lowercase().orEmpty()
                if (host == "play.google.com" || host == "apps.apple.com") {
                    return true
                }
                if (host == "open.spotify.com" && uri.path?.startsWith("/download") == true) {
                    return true
                }
                return false
            }
        }
    }

    private fun createAuthPopupWebView(): WebView {
        return WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(0xFF121212.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                userAgentString = if (spotifyDesktopMode) cleanDesktopUa else cleanMobileUa
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onCloseWindow(window: WebView?) {
                    closePopup()
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    val req = request ?: return
                    val protectedOnly = req.resources.filter {
                        it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                    }
                    if (protectedOnly.isNotEmpty()) {
                        try {
                            req.grant(protectedOnly.toTypedArray())
                        } catch (_: Throwable) {
                        }
                    } else {
                        try {
                            req.deny()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    popupLoading = true
                    popupLoadError = null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    popupLoading = false
                    try {
                        cm.flush()
                    } catch (_: Throwable) {
                    }
                    if (url != null && url.startsWith("https://open.spotify.com", ignoreCase = true)) {
                        spotifyWebView.loadUrl(url)
                        closePopup()
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        popupLoading = false
                        popupLoadError = "Sign-in page couldn't load. Check your connection and retry."
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 400) {
                        popupLoading = false
                        popupLoadError = "Sign-in error (${errorResponse?.statusCode}). Tap Retry."
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val uri = request?.url ?: return true
                    val scheme = uri.scheme?.lowercase() ?: return true
                    if (scheme == "http") {
                        if (request.isForMainFrame) {
                            view?.loadUrl(uri.toString().replaceFirst("http://", "https://", ignoreCase = true))
                        }
                        return true
                    }
                    return scheme != "https"
                }
            }
        }
    }

    fun closePopup() {
        val pop = popupWebView ?: return
        popupWebView = null
        popupLoading = false
        popupLoadError = null
        try {
            pop.stopLoading()
            pop.onPause()
            (pop.parent as? ViewGroup)?.removeView(pop)
            pop.post {
                try {
                    pop.loadUrl("about:blank")
                    pop.destroy()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun updateSpotifyUrlState(view: WebView?, url: String?) {
        val clean = url.orEmpty()
        spotifyCurrentUrl = clean
        detectedSpotifyLink = if (clean.isNotBlank()) SpotifyResolver.parseSpotifyLink(clean) else null
        detectedSpotifyLikedSongs = clean.contains("open.spotify.com/collection/tracks", ignoreCase = true)
        spCanGoBack = view?.canGoBack() == true
    }

    fun switchProvider(target: BrowseProvider) {
        if (destroyed || provider == target) return
        provider = target
        syncActiveWebViews()
        resumeActiveMediaGuardIfNeeded()
    }

    fun switchSpotifyMode(target: SpotifyBrowseMode) {
        if (destroyed || spotifyMode == target) return
        spotifyMode = target
        syncActiveWebViews()
        resumeActiveMediaGuardIfNeeded()
    }

    fun toggleSpotifyDesktopMode() {
        if (destroyed) return
        spotifyDesktopMode = !spotifyDesktopMode
        try {
            spotifyWebView.settings.userAgentString =
                if (spotifyDesktopMode) cleanDesktopUa else cleanMobileUa
            val cur = spotifyWebView.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                spStartedLoad = true
                spotifyWebView.loadUrl(SPOTIFY_HOME_URL)
            } else {
                spotifyWebView.reload()
            }
        } catch (_: Throwable) {
        }
    }

    fun openSpotifyLogin() {
        if (destroyed) return
        spotifyMode = SpotifyBrowseMode.WEB
        spStartedLoad = true
        spLoadError = null
        syncActiveWebViews()
        try {
            spotifyWebView.loadUrl(SPOTIFY_LOGIN_URL)
        } catch (_: Throwable) {
        }
    }

    fun openYoutubeSignIn() {
        if (destroyed) return
        provider = BrowseProvider.YOUTUBE
        ytStartedLoad = true
        ytLoadError = null
        syncActiveWebViews()
        try {
            youtubeWebView.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F")
        } catch (_: Throwable) {
        }
    }

    private inline fun syncSingleWebView(
        wv: WebView,
        visible: Boolean,
        startedLoad: Boolean,
        preload: () -> Unit,
    ) {
        if (visible) {
            preload()
            try {
                wv.onResume()
                wv.resumeTimers()
            } catch (_: Throwable) {
            }
        } else if (startedLoad) {
            pauseWebViewMedia(wv)
            try {
                wv.onPause()
            } catch (_: Throwable) {
            }
        }
    }

    private fun syncActiveWebViews() {
        if (destroyed) return
        val ytVisible = isActive && provider == BrowseProvider.YOUTUBE
        val ytmVisible = isActive && provider == BrowseProvider.YOUTUBE_MUSIC
        val spVisible = isActive && provider == BrowseProvider.SPOTIFY && spotifyMode == SpotifyBrowseMode.WEB

        syncSingleWebView(youtubeWebView, ytVisible, ytStartedLoad) { preloadIfNeeded() }
        syncSingleWebView(ytMusicWebView, ytmVisible, ytmStartedLoad) { preloadYtMusicIfNeeded() }
        syncSingleWebView(spotifyWebView, spVisible, spStartedLoad) { preloadSpotifyIfNeeded() }
    }

    fun preloadIfNeeded() {
        if (destroyed || ytStartedLoad) return
        ytStartedLoad = true
        try {
            youtubeWebView.loadUrl(YT_HOME_URL)
        } catch (_: Throwable) {
        }
    }

    private fun preloadYtMusicIfNeeded() {
        if (destroyed || ytmStartedLoad) return
        ytmStartedLoad = true
        try {
            ytMusicWebView.loadUrl(YTM_HOME_URL)
        } catch (_: Throwable) {
        }
    }

    private fun preloadSpotifyIfNeeded() {
        if (destroyed || spStartedLoad) return
        spStartedLoad = true
        try {
            spotifyWebView.loadUrl(SPOTIFY_HOME_URL)
        } catch (_: Throwable) {
        }
    }

    fun onEnterBrowse() {
        isActive = true
        syncActiveWebViews()
        resumeActiveMediaGuardIfNeeded()
    }

    fun onLeaveBrowse() {
        isActive = false
        if (destroyed) return
        pauseWebView(youtubeWebView, ytStartedLoad)
        pauseWebView(ytMusicWebView, ytmStartedLoad)
        pauseWebView(spotifyWebView, spStartedLoad)
    }

    fun pauseYoutubeMedia() {
        if (!destroyed && ytStartedLoad) {
            pauseWebViewMedia(youtubeWebView)
        }
    }

    fun pauseYoutubeMusicMedia() {
        if (!destroyed && ytmStartedLoad) {
            pauseWebViewMedia(ytMusicWebView)
        }
    }

    fun pauseSpotifyMedia() {
        if (!destroyed && spStartedLoad) {
            pauseWebViewMedia(spotifyWebView)
        }
    }

    fun pauseAllMedia() {
        pauseYoutubeMedia()
        pauseYoutubeMusicMedia()
        pauseSpotifyMedia()
    }

    fun pollYtMusicDomState() {
        if (destroyed || !isActive || provider != BrowseProvider.YOUTUBE_MUSIC || !ytmStartedLoad) return
        try {
            ytMusicWebView.evaluateJavascript(YTM_STATE_EXTRACT_JS) { raw ->
                if (destroyed) return@evaluateJavascript
                try {
                    val unwrapped = JSONTokener(raw).nextValue() as? String ?: return@evaluateJavascript
                    val obj = JSONObject(unwrapped)
                    val vid = obj.optString("videoId").trim().takeIf { it.length == 11 }
                    val listId = obj.optString("playlistId").trim().takeIf { it.length >= 10 }
                    val urlHasVid = obj.optBoolean("urlHasVideo", false)
                    detectedYtmVideoId = vid
                    detectedYtmPlaylistId = listId
                    ytmUrlHasVideo = urlHasVid
                    ytmCanGoBack = ytMusicWebView.canGoBack()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun resumeActiveMediaGuardIfNeeded() {
        if (destroyed || !isActive) return
        val activeView = when (provider) {
            BrowseProvider.YOUTUBE -> if (ytStartedLoad) youtubeWebView else null
            BrowseProvider.YOUTUBE_MUSIC -> if (ytmStartedLoad) ytMusicWebView else null
            BrowseProvider.SPOTIFY -> if (spotifyMode == SpotifyBrowseMode.WEB && spStartedLoad) spotifyWebView else null
        } ?: return
        try {
            activeView.evaluateJavascript(RESUME_WEBVIEW_MEDIA_GUARD_JS, null)
        } catch (_: Throwable) {
        }
    }

    private fun shouldWebViewStayPaused(wv: WebView): Boolean =
        !isActive || when (wv) {
            youtubeWebView -> provider != BrowseProvider.YOUTUBE
            ytMusicWebView -> provider != BrowseProvider.YOUTUBE_MUSIC
            spotifyWebView -> provider != BrowseProvider.SPOTIFY || spotifyMode != SpotifyBrowseMode.WEB
            else -> true
        }

    private fun pauseWebView(wv: WebView, startedLoad: Boolean) {
        if (destroyed || !startedLoad) return
        pauseWebViewMedia(wv, callWebViewOnPauseAfter = true)
    }

    private fun pauseWebViewMedia(wv: WebView, callWebViewOnPauseAfter: Boolean = false) {
        var pausedNative = false
        fun invokeNativePauseIfInactive() {
            if (pausedNative || destroyed || !callWebViewOnPauseAfter || !shouldWebViewStayPaused(wv)) return
            pausedNative = true
            try {
                wv.onPause()
            } catch (_: Throwable) {
            }
        }
        try {
            wv.evaluateJavascript(PAUSE_WEBVIEW_MEDIA_JS) {
                invokeNativePauseIfInactive()
            }
            if (callWebViewOnPauseAfter) {
                Handler(Looper.getMainLooper()).postDelayed({ invokeNativePauseIfInactive() }, 120L)
            }
        } catch (_: Throwable) {
            invokeNativePauseIfInactive()
        }
    }

    /**
     * Extracts visible tracks & title from the logged-in Spotify WebView DOM so Liked Songs
     * and private playlists sync cleanly into Watch Party.
     */
    fun extractSpotifyDomTracks(onResult: (ExtractedSpotifyDom) -> Unit) {
        if (destroyed || !spStartedLoad) {
            onResult(ExtractedSpotifyDom("", emptyList()))
            return
        }
        try {
            spotifyWebView.evaluateJavascript(SPOTIFY_DOM_EXTRACT_JS) { raw ->
                val parsed = parseExtractedDomJson(raw)
                onResult(parsed)
            }
        } catch (_: Throwable) {
            onResult(ExtractedSpotifyDom("", emptyList()))
        }
    }

    private fun parseExtractedDomJson(raw: String?): ExtractedSpotifyDom {
        if (raw.isNullOrBlank() || raw == "null") return ExtractedSpotifyDom("", emptyList())
        return try {
            val unwrapped = JSONTokener(raw).nextValue() as? String ?: return ExtractedSpotifyDom("", emptyList())
            val obj = JSONObject(unwrapped)
            val title = obj.optString("collectionTitle").trim()
            val arr = obj.optJSONArray("tracks")
            val list = ArrayList<SpotifyTrackMeta>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val t = item.optString("title").trim()
                    if (t.isBlank()) continue
                    list.add(
                        SpotifyTrackMeta(
                            title = t,
                            artists = item.optString("artists").trim(),
                            spotifyId = item.optString("spotifyId").trim(),
                        ),
                    )
                }
            }
            ExtractedSpotifyDom(title, list)
        } catch (_: Throwable) {
            ExtractedSpotifyDom("", emptyList())
        }
    }

    fun reloadYoutube() {
        if (destroyed) return
        ytLoadError = null
        try {
            val cur = youtubeWebView.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                youtubeWebView.loadUrl(YT_HOME_URL)
            } else {
                youtubeWebView.reload()
            }
        } catch (_: Throwable) {
        }
    }

    fun reloadYoutubeMusic() {
        if (destroyed) return
        ytmLoadError = null
        try {
            val cur = ytMusicWebView.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                ytMusicWebView.loadUrl(YTM_HOME_URL)
            } else {
                ytMusicWebView.reload()
            }
        } catch (_: Throwable) {
        }
    }

    fun reloadSpotify() {
        if (destroyed) return
        spLoadError = null
        try {
            val cur = spotifyWebView.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                spotifyWebView.loadUrl(SPOTIFY_HOME_URL)
            } else {
                spotifyWebView.reload()
            }
        } catch (_: Throwable) {
        }
    }

    fun goBack() {
        if (destroyed) return
        if (popupWebView != null) {
            val pop = popupWebView
            if (pop != null && pop.canGoBack()) {
                pop.goBack()
            } else {
                closePopup()
            }
            return
        }
        when {
            provider == BrowseProvider.YOUTUBE && youtubeWebView.canGoBack() -> {
                youtubeWebView.goBack()
            }
            provider == BrowseProvider.YOUTUBE_MUSIC && ytMusicWebView.canGoBack() -> {
                ytMusicWebView.goBack()
            }
            provider == BrowseProvider.SPOTIFY && spotifyMode == SpotifyBrowseMode.WEB && spotifyWebView.canGoBack() -> {
                spotifyWebView.goBack()
            }
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        closePopup()
        listOf(youtubeWebView, ytMusicWebView, spotifyWebView).forEach { wv ->
            try {
                wv.stopLoading()
                wv.onPause()
                wv.loadUrl("about:blank")
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            } catch (_: Throwable) {
            }
        }
    }
}

@Composable
fun BrowseScreen(
    holder: BrowseWebHolder,
    isVisible: Boolean = true,
    onLoadVideo: (String) -> Unit,
    onAddToQueue: (String) -> Unit,
    onLoadPlaylist: (playlistId: String, seedVideoId: String?) -> Unit,
    onAddPlaylistToQueue: (playlistId: String, seedVideoId: String?) -> Unit,
    onLoadSpotifyLink: (ParsedSpotifyLink, List<SpotifyTrackMeta>, String?) -> Unit,
    onAddSpotifyLinkToQueue: (ParsedSpotifyLink, List<SpotifyTrackMeta>, String?) -> Unit,
    onLoadSpotifyTrackList: (List<SpotifyTrackMeta>, String) -> Unit,
    onAddSpotifyTrackListToQueue: (List<SpotifyTrackMeta>, String) -> Unit,
    onLoadSpotifyTrack: (SpotifyTrackMeta) -> Unit,
    onAddSpotifyTrackToQueue: (SpotifyTrackMeta) -> Unit,
    onLoadSearchSong: (MusicSearchResult) -> Unit,
    onAddSearchSongToQueue: (MusicSearchResult) -> Unit,
) {
    val wp = LocalWpColors.current
    val context = LocalContext.current
    val latestIsVisible by rememberUpdatedState(isVisible)

    LaunchedEffect(holder, isVisible) {
        if (isVisible) {
            holder.onEnterBrowse()
        } else {
            holder.onLeaveBrowse()
        }
    }

    LaunchedEffect(holder, isVisible, holder.provider, holder.ytmFirstVisualReady) {
        if (isVisible && holder.provider == BrowseProvider.YOUTUBE_MUSIC && holder.ytmFirstVisualReady) {
            while (true) {
                holder.pollYtMusicDomState()
                delay(750L)
            }
        }
    }

    val lifecycleOwner = remember(context) {
        (context.findActivity() as? LifecycleOwner) ?: (context as? LifecycleOwner)
    }
    DisposableEffect(lifecycleOwner, holder) {
        val owner = lifecycleOwner
        if (owner == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> holder.onLeaveBrowse()
                    Lifecycle.Event.ON_RESUME -> {
                        if (latestIsVisible) {
                            holder.onEnterBrowse()
                        } else {
                            holder.onLeaveBrowse()
                        }
                    }
                    else -> {}
                }
            }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
    }

    DisposableEffect(holder) {
        onDispose {
            holder.onLeaveBrowse()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(wp.bg)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        BrowseProviderBar(
            selected = holder.provider,
            onSelect = { holder.switchProvider(it) },
        )

        when (holder.provider) {
            BrowseProvider.SPOTIFY -> {
                SpotifyWebToolbar(
                    mode = holder.spotifyMode,
                    desktopMode = holder.spotifyDesktopMode,
                    isOnAuthPage = holder.spotifyCurrentUrl.contains("accounts.spotify.com", ignoreCase = true) ||
                        holder.spotifyCurrentUrl.contains("accounts.google.com", ignoreCase = true),
                    onSelectMode = { holder.switchSpotifyMode(it) },
                    onTapLogin = { holder.openSpotifyLogin() },
                    onToggleDesktop = { holder.toggleSpotifyDesktopMode() },
                )

                if (holder.spotifyMode == SpotifyBrowseMode.QUICK_SYNC) {
                    SpotifyBrowsePanel(
                        onLoadSpotifyLink = { sp -> onLoadSpotifyLink(sp, emptyList(), null) },
                        onAddSpotifyLinkToQueue = { sp -> onAddSpotifyLinkToQueue(sp, emptyList(), null) },
                        onLoadSpotifyTrack = onLoadSpotifyTrack,
                        onAddSpotifyTrackToQueue = onAddSpotifyTrackToQueue,
                        onLoadSearchSong = onLoadSearchSong,
                        onAddSearchSongToQueue = onAddSearchSongToQueue,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                } else {
                    SpotifyWebPanel(
                        holder = holder,
                        onLoadSpotifyLink = onLoadSpotifyLink,
                        onAddSpotifyLinkToQueue = onAddSpotifyLinkToQueue,
                        onLoadSpotifyTrackList = onLoadSpotifyTrackList,
                        onAddSpotifyTrackListToQueue = onAddSpotifyTrackListToQueue,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }

            BrowseProvider.YOUTUBE -> {
                YoutubeFamilyWebPanel(
                    webView = holder.youtubeWebView,
                    firstVisualReady = holder.ytFirstVisualReady,
                    loadProgress = holder.ytLoadProgress,
                    loadError = holder.ytLoadError,
                    detectedVideoId = holder.detectedVideoId,
                    detectedPlaylistId = holder.detectedPlaylistId,
                    playlistSeedVideoId = holder.detectedVideoId,
                    accentColor = wp.accent,
                    loadingLabel = "Opening YouTube…",
                    singleItemTitle = "Play this in Party",
                    onRetry = { holder.reloadYoutube() },
                    onPauseMedia = { holder.pauseYoutubeMedia() },
                    onLoadVideo = onLoadVideo,
                    onAddToQueue = onAddToQueue,
                    onLoadPlaylist = onLoadPlaylist,
                    onAddPlaylistToQueue = onAddPlaylistToQueue,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            }

            BrowseProvider.YOUTUBE_MUSIC -> {
                val ytmBannerAccent = YTM_ACCENT
                val ytmSeed = if (holder.ytmUrlHasVideo) holder.detectedYtmVideoId else null
                YoutubeFamilyWebPanel(
                    webView = holder.ytMusicWebView,
                    firstVisualReady = holder.ytmFirstVisualReady,
                    loadProgress = holder.ytmLoadProgress,
                    loadError = holder.ytmLoadError,
                    detectedVideoId = holder.detectedYtmVideoId,
                    detectedPlaylistId = holder.detectedYtmPlaylistId,
                    playlistSeedVideoId = ytmSeed,
                    accentColor = ytmBannerAccent,
                    loadingLabel = "Opening YouTube Music…",
                    singleItemTitle = "Play song in Party",
                    onRetry = { holder.reloadYoutubeMusic() },
                    onPauseMedia = { holder.pauseYoutubeMusicMedia() },
                    onLoadVideo = onLoadVideo,
                    onAddToQueue = onAddToQueue,
                    onLoadPlaylist = onLoadPlaylist,
                    onAddPlaylistToQueue = onAddPlaylistToQueue,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun YoutubeFamilyWebPanel(
    webView: WebView,
    firstVisualReady: Boolean,
    loadProgress: Int,
    loadError: String?,
    detectedVideoId: String?,
    detectedPlaylistId: String?,
    playlistSeedVideoId: String?,
    accentColor: Color,
    loadingLabel: String,
    singleItemTitle: String,
    onRetry: () -> Unit,
    onPauseMedia: () -> Unit,
    onLoadVideo: (String) -> Unit,
    onAddToQueue: (String) -> Unit,
    onLoadPlaylist: (playlistId: String, seedVideoId: String?) -> Unit,
    onAddPlaylistToQueue: (playlistId: String, seedVideoId: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    Box(
        modifier = modifier.background(wp.bg),
    ) {
        key(webView) {
            AndroidView(
                factory = {
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView
                },
                onRelease = { v ->
                    (v.parent as? ViewGroup)?.removeView(v)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!firstVisualReady) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(wp.bg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = accentColor,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = loadingLabel,
                        color = wp.muted,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }

        if (loadError != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(wp.bg)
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
                        text = loadError,
                        color = wp.ink,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Spacer(Modifier.height(14.dp))
                    GradientButton(
                        text = "Retry",
                        enabled = true,
                        onClick = onRetry,
                        dark = wp.isDark,
                        modifier = Modifier.width(120.dp),
                        height = 40.dp,
                    )
                }
            }
        }

        if (loadProgress in 1..99 && loadError == null) {
            val animProg by animateFloatAsState(
                targetValue = loadProgress / 100f,
                animationSpec = tween(180),
                label = "ytFamilyLoadProgress",
            )
            LinearProgressIndicator(
                progress = { animProg },
                color = accentColor,
                trackColor = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .align(Alignment.TopCenter),
            )
        }

        if ((detectedVideoId != null || detectedPlaylistId != null) && loadError == null) {
            BrowseActionBanner(
                accentColor = accentColor,
                title = if (detectedPlaylistId != null) "Play playlist in Party" else singleItemTitle,
                subtitle = if (detectedPlaylistId != null) {
                    "Loads full playlist to shared queue"
                } else {
                    "Synced ExoPlayer on both phones"
                },
                onLoad = {
                    onPauseMedia()
                    if (detectedPlaylistId != null) {
                        onLoadPlaylist(detectedPlaylistId, playlistSeedVideoId)
                    } else if (detectedVideoId != null) {
                        onLoadVideo(detectedVideoId)
                    }
                },
                onAdd = {
                    if (detectedPlaylistId != null) {
                        onAddPlaylistToQueue(detectedPlaylistId, playlistSeedVideoId)
                    } else if (detectedVideoId != null) {
                        onAddToQueue(detectedVideoId)
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun SpotifyWebToolbar(
    mode: SpotifyBrowseMode,
    desktopMode: Boolean,
    isOnAuthPage: Boolean,
    onSelectMode: (SpotifyBrowseMode) -> Unit,
    onTapLogin: () -> Unit,
    onToggleDesktop: () -> Unit,
) {
    val wp = LocalWpColors.current
    val modeDesktopLabel = stringResource(R.string.browse_toolbar_desktop)
    val modeMobileLabel = stringResource(R.string.browse_toolbar_mobile)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(wp.header)
            .horizontalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 12.dp, top = 5.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactModePill(
            label = "Spotify Web",
            selected = mode == SpotifyBrowseMode.WEB,
            accent = SPOTIFY_GREEN,
            onClick = { onSelectMode(SpotifyBrowseMode.WEB) },
        )
        CompactModePill(
            label = "Quick Sync",
            selected = mode == SpotifyBrowseMode.QUICK_SYNC,
            accent = SPOTIFY_GREEN,
            onClick = { onSelectMode(SpotifyBrowseMode.QUICK_SYNC) },
        )
        Spacer(Modifier.width(8.dp))
        if (mode == SpotifyBrowseMode.WEB) {
            if (!isOnAuthPage) {
                Box(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SPOTIFY_GREEN.copy(alpha = 0.16f))
                        .border(1.dp, SPOTIFY_GREEN.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .clickable(onClick = onTapLogin)
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Log in",
                        color = if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (desktopMode) SPOTIFY_GREEN.copy(alpha = 0.18f) else wp.card)
                    .border(
                        1.dp,
                        if (desktopMode) SPOTIFY_GREEN else wp.line,
                        RoundedCornerShape(8.dp),
                    )
                    .clickable(onClick = onToggleDesktop)
                    .padding(horizontal = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (desktopMode) modeDesktopLabel else modeMobileLabel,
                    color = if (desktopMode) (if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36)) else wp.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun CompactModePill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val wp = LocalWpColors.current
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent else wp.card)
            .border(1.dp, if (selected) accent else wp.line, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) accent.onAccentInk() else wp.muted,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontFamily = FontFamily.SansSerif,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SpotifyWebPanel(
    holder: BrowseWebHolder,
    onLoadSpotifyLink: (ParsedSpotifyLink, List<SpotifyTrackMeta>, String?) -> Unit,
    onAddSpotifyLinkToQueue: (ParsedSpotifyLink, List<SpotifyTrackMeta>, String?) -> Unit,
    onLoadSpotifyTrackList: (List<SpotifyTrackMeta>, String) -> Unit,
    onAddSpotifyTrackListToQueue: (List<SpotifyTrackMeta>, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(Color(0xFF121212)),
    ) {
        AndroidView(
            factory = {
                val v = holder.spotifyWebView
                (v.parent as? ViewGroup)?.removeView(v)
                v
            },
            onRelease = { v ->
                (v.parent as? ViewGroup)?.removeView(v)
            },
            modifier = Modifier.fillMaxSize(),
        )

        val wp = LocalWpColors.current
        if (!holder.spFirstVisualReady) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF121212))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = SPOTIFY_GREEN,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Opening Spotify…",
                        color = Wa.DarkMuted,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }

        val errMsg = holder.spLoadError
        if (errMsg != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF121212))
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
                        onClick = { holder.reloadSpotify() },
                        dark = true,
                        modifier = Modifier.width(120.dp),
                        height = 40.dp,
                    )
                }
            }
        }

        if (holder.spLoadProgress in 1..99 && errMsg == null) {
            val animSpProg by animateFloatAsState(
                targetValue = holder.spLoadProgress / 100f,
                animationSpec = tween(180),
                label = "spLoadProgress",
            )
            LinearProgressIndicator(
                progress = { animSpProg },
                color = SPOTIFY_GREEN,
                trackColor = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .align(Alignment.TopCenter),
            )
        }

        val spLink = holder.detectedSpotifyLink
        val isLiked = holder.detectedSpotifyLikedSongs
        if ((spLink != null || isLiked) && errMsg == null && holder.popupWebView == null) {
            val bannerTitle = when {
                isLiked -> "Play Liked Songs in Party"
                spLink?.type == SpotifyLinkType.PLAYLIST -> "Play Spotify playlist in Party"
                spLink?.type == SpotifyLinkType.ALBUM -> "Play Spotify album in Party"
                else -> "Play this Spotify song in Party"
            }
            val bannerSub = if (isLiked || spLink?.isCollection == true) {
                "Auto-matches tracks & syncs full queue on both phones"
            } else {
                "Auto-matches official audio & syncs on both phones"
            }
            BrowseActionBanner(
                accentColor = SPOTIFY_GREEN,
                title = bannerTitle,
                subtitle = bannerSub,
                onLoad = {
                    holder.pauseAllMedia()
                    holder.extractSpotifyDomTracks { dom ->
                        if (isLiked) {
                            onLoadSpotifyTrackList(
                                dom.tracks,
                                dom.collectionTitle.ifBlank { "Liked Songs" },
                            )
                        } else if (spLink != null) {
                            onLoadSpotifyLink(
                                spLink,
                                dom.tracks,
                                dom.collectionTitle.takeIf { it.isNotBlank() },
                            )
                        }
                    }
                },
                onAdd = {
                    holder.extractSpotifyDomTracks { dom ->
                        if (isLiked) {
                            onAddSpotifyTrackListToQueue(
                                dom.tracks,
                                dom.collectionTitle.ifBlank { "Liked Songs" },
                            )
                        } else if (spLink != null) {
                            onAddSpotifyLinkToQueue(
                                spLink,
                                dom.tracks,
                                dom.collectionTitle.takeIf { it.isNotBlank() },
                            )
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        // OAuth Sign-In popup overlay (e.g. Continue with Google / Facebook / Apple)
        val pop = holder.popupWebView
        if (pop != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(wp.bg),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(wp.header)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Spotify Sign In",
                        color = wp.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(wp.card)
                            .border(1.dp, wp.line, CircleShape)
                            .clickable { holder.closePopup() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close sign in",
                            tint = wp.ink,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    AndroidView(
                        factory = {
                            (pop.parent as? ViewGroup)?.removeView(pop)
                            pop
                        },
                        onRelease = { v ->
                            (v.parent as? ViewGroup)?.removeView(v)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (holder.popupLoading) {
                        LinearProgressIndicator(
                            color = SPOTIFY_GREEN,
                            trackColor = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp)
                                .align(Alignment.TopCenter),
                        )
                    }
                    val popErr = holder.popupLoadError
                    if (popErr != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF121212))
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = popErr,
                                    color = Wa.DarkText,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.SansSerif,
                                )
                                Spacer(Modifier.height(14.dp))
                                GradientButton(
                                    text = "Retry",
                                    enabled = true,
                                    onClick = { pop.reload() },
                                    dark = true,
                                    modifier = Modifier.width(120.dp),
                                    height = 40.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpotifyBrowsePanel(
    onLoadSpotifyLink: (ParsedSpotifyLink) -> Unit,
    onAddSpotifyLinkToQueue: (ParsedSpotifyLink) -> Unit,
    onLoadSpotifyTrack: (SpotifyTrackMeta) -> Unit,
    onAddSpotifyTrackToQueue: (SpotifyTrackMeta) -> Unit,
    onLoadSearchSong: (MusicSearchResult) -> Unit,
    onAddSearchSongToQueue: (MusicSearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val clipboard = LocalClipboardManager.current
    var query by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<MusicSearchResult>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchAttempted by remember { mutableStateOf(false) }
    var searchGen by remember { mutableIntStateOf(0) }

    var selectedPlaylist by remember { mutableStateOf(SpotifyResolver.featuredPlaylists.first()) }
    var playlistTracks by remember { mutableStateOf<List<SpotifyTrackMeta>>(emptyList()) }
    var playlistLoading by remember { mutableStateOf(false) }
    var playlistError by remember { mutableStateOf<String?>(null) }
    var playlistReloadTick by remember { mutableIntStateOf(0) }

    val parsedLink = remember(query) { SpotifyResolver.parseSpotifyLink(query.trim()) }

    // Live debounced song search when query is a song/artist name (with latest-generation guard)
    LaunchedEffect(query, parsedLink) {
        val trimmed = query.trim()
        if (trimmed.isBlank() || parsedLink != null) {
            searchGen++
            searchResults = emptyList()
            searching = false
            searchAttempted = false
            return@LaunchedEffect
        }
        val myGen = ++searchGen
        searching = true
        delay(360L)
        val found = withContext(Dispatchers.IO) {
            SpotifyResolver.searchMusicSongs(trimmed, limit = 18)
        }
        if (myGen == searchGen && query.trim() == trimmed) {
            searchResults = found
            searching = false
            searchAttempted = true
        }
    }

    // Load live tracks for the selected Spotify editorial playlist
    LaunchedEffect(selectedPlaylist.playlistId, playlistReloadTick) {
        playlistLoading = true
        playlistError = null
        val res = withContext(Dispatchers.IO) {
            SpotifyResolver.fetchMetadata(selectedPlaylist.toParsedLink(), maxTracks = 30)
        }
        playlistTracks = res.tracks
        playlistLoading = false
        if (res.tracks.isEmpty()) {
            playlistError = "Couldn't load Spotify chart. Check your connection and tap Retry."
        }
    }

    Column(
        modifier = modifier
            .background(wp.bg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                WaTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search song or paste Spotify link",
                    dark = wp.isDark,
                    height = 44.dp,
                    cornerRadius = 14.dp,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            parsedLink?.let { onLoadSpotifyLink(it) }
                        },
                    ),
                )
            }
            if (query.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(wp.card)
                        .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                        .clickable { query = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Clear",
                        tint = wp.muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SPOTIFY_GREEN.copy(alpha = 0.16f))
                        .border(1.dp, SPOTIFY_GREEN.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .clickable {
                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                            if (clip.isNotBlank()) query = clip
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Paste",
                        color = if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }

        if (parsedLink != null) {
            Spacer(Modifier.height(12.dp))
            val heading = when (parsedLink.type) {
                SpotifyLinkType.PLAYLIST -> "Spotify Playlist Ready"
                SpotifyLinkType.ALBUM -> "Spotify Album Ready"
                SpotifyLinkType.EPISODE -> "Spotify Episode Ready"
                SpotifyLinkType.SHORT -> "Spotify Share Link Ready"
                SpotifyLinkType.TRACK -> "Spotify Song Ready"
            }
            val sub = if (parsedLink.isCollection) {
                "Auto-matches tracks & syncs full queue on both phones"
            } else {
                "Auto-matches official audio & syncs on both phones"
            }
            BrowseActionBanner(
                accentColor = SPOTIFY_GREEN,
                title = heading,
                subtitle = sub,
                onLoad = {
                    onLoadSpotifyLink(parsedLink)
                    query = ""
                },
                onAdd = {
                    onAddSpotifyLinkToQueue(parsedLink)
                    query = ""
                },
                modifier = Modifier.fillMaxWidth(),
                edgePadding = 0.dp,
            )
            Spacer(Modifier.height(8.dp))
        }

        if (query.isNotBlank() && parsedLink == null) {
            Spacer(Modifier.height(8.dp))
            if (searching) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = SPOTIFY_GREEN,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Searching songs…",
                            color = wp.muted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            } else if (searchAttempted && searchResults.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No songs found. Try another search.",
                        color = wp.muted,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = searchResults,
                        key = { it.videoId },
                    ) { song ->
                        MusicTrackRow(
                            badge = "♪",
                            title = song.title,
                            subtitle = song.subtitle.ifBlank { "Official Audio · Free Sync" },
                            onPlay = { onLoadSearchSong(song) },
                            onAddToQueue = { onAddSearchSongToQueue(song) },
                        )
                    }
                }
            }
        } else {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Live Spotify Charts",
                color = wp.muted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.SansSerif,
            )
            Spacer(Modifier.height(6.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(
                    items = SpotifyResolver.featuredPlaylists,
                    key = { it.playlistId },
                ) { pl ->
                    val isSel = pl.playlistId == selectedPlaylist.playlistId
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isSel) SPOTIFY_GREEN else wp.card)
                            .border(
                                width = 1.dp,
                                color = if (isSel) SPOTIFY_GREEN else wp.line,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable { selectedPlaylist = pl }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = pl.title,
                            color = if (isSel) SPOTIFY_GREEN.onAccentInk() else wp.ink,
                            fontSize = 12.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(wp.card)
                    .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedPlaylist.title,
                        color = wp.ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (playlistTracks.isNotEmpty()) {
                            "${selectedPlaylist.subtitle} · ${playlistTracks.size} tracks"
                        } else {
                            selectedPlaylist.subtitle
                        },
                        color = wp.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Box(
                    modifier = Modifier
                        .hyperClickable(pressedScale = 0.93f) {
                            onLoadSpotifyLink(selectedPlaylist.toParsedLink())
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(SPOTIFY_GREEN)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "Play All",
                        color = SPOTIFY_GREEN.onAccentInk(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .hyperClickable(pressedScale = 0.92f) {
                            onAddSpotifyLinkToQueue(selectedPlaylist.toParsedLink())
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(wp.field)
                        .border(1.dp, SPOTIFY_GREEN.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "Add playlist to queue",
                        tint = if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (playlistLoading) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = SPOTIFY_GREEN,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Loading Spotify playlist…",
                            color = wp.muted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            } else if (playlistError != null) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = playlistError.orEmpty(),
                            color = wp.muted,
                            fontSize = 12.5.sp,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.height(10.dp))
                        GradientButton(
                            text = "Retry",
                            enabled = true,
                            onClick = { playlistReloadTick++ },
                            dark = wp.isDark,
                            modifier = Modifier.width(110.dp),
                            height = 36.dp,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        items = playlistTracks,
                        key = { idx, t -> "${t.spotifyId.ifBlank { t.title }}-$idx" },
                    ) { idx, track ->
                        val dur = if (track.durationMs > 0L) {
                            val totalSec = track.durationMs / 1000L
                            "${totalSec / 60}:${(totalSec % 60).toString().padStart(2, '0')}"
                        } else {
                            ""
                        }
                        val sub = buildString {
                            if (track.artists.isNotBlank()) append(track.artists)
                            if (dur.isNotBlank()) {
                                if (isNotEmpty()) append(" • ")
                                append(dur)
                            }
                        }
                        MusicTrackRow(
                            badge = "${idx + 1}",
                            title = track.title,
                            subtitle = sub.ifBlank { "Spotify Track" },
                            onPlay = { onLoadSpotifyTrack(track) },
                            onAddToQueue = { onAddSpotifyTrackToQueue(track) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicTrackRow(
    badge: String,
    title: String,
    subtitle: String,
    onPlay: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    val wp = LocalWpColors.current
    val spTint = if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(wp.card)
            .border(0.75.dp, wp.line.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(SPOTIFY_GREEN.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = badge,
                color = spTint,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = wp.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = wp.muted,
                fontSize = 11.sp,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(SPOTIFY_GREEN)
                .clickable(onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Play in Party",
                tint = SPOTIFY_GREEN.onAccentInk(),
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(wp.field)
                .border(1.dp, wp.line, CircleShape)
                .clickable(onClick = onAddToQueue),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "Add to queue",
                tint = spTint,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
private fun BrowseProviderBar(
    selected: BrowseProvider,
    onSelect: (BrowseProvider) -> Unit,
) {
    val wp = LocalWpColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(wp.header)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderOptionChip(
            label = "YouTube",
            selected = selected == BrowseProvider.YOUTUBE,
            accent = wp.accent,
            onClick = { onSelect(BrowseProvider.YOUTUBE) },
            modifier = Modifier.weight(0.95f),
        )
        ProviderOptionChip(
            label = "YouTube Music",
            selected = selected == BrowseProvider.YOUTUBE_MUSIC,
            accent = if (wp.isDark) YTM_ACCENT else YTM_ACCENT_LIGHT,
            onClick = { onSelect(BrowseProvider.YOUTUBE_MUSIC) },
            modifier = Modifier.weight(1.2f),
        )
        ProviderOptionChip(
            label = "Spotify",
            selected = selected == BrowseProvider.SPOTIFY,
            accent = if (wp.isDark) SPOTIFY_GREEN else Color(0xFF0E7A36),
            onClick = { onSelect(BrowseProvider.SPOTIFY) },
            modifier = Modifier.weight(0.95f),
        )
    }
}

@Composable
private fun ProviderOptionChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val bg = if (selected) accent.copy(alpha = 0.18f) else wp.card
    val border = if (selected) accent else wp.line
    val textColor = if (selected) accent else wp.muted
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontFamily = FontFamily.SansSerif,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BrowseActionBanner(
    accentColor: Color,
    title: String,
    subtitle: String,
    onLoad: () -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
    edgePadding: androidx.compose.ui.unit.Dp = 14.dp,
) {
    val ink = accentColor.onAccentInk()
    Row(
        modifier = modifier
            .padding(horizontal = edgePadding, vertical = if (edgePadding > 0.dp) 18.dp else 4.dp)
            .fillMaxWidth()
            .shadow(10.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(accentColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ink)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = ink.copy(alpha = 0.80f),
                fontSize = 11.sp,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .height(36.dp)
                .hyperClickable(pressedScale = 0.93f, onClick = onLoad)
                .clip(RoundedCornerShape(10.dp))
                .background(Wa.DarkBg)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Load",
                color = accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(width = 40.dp, height = 36.dp)
                .hyperClickable(pressedScale = 0.93f, onClick = onAdd)
                .clip(RoundedCornerShape(10.dp))
                .background(Wa.DarkBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = "Add to queue",
                tint = accentColor,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
