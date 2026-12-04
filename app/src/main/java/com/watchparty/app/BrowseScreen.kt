package com.watchparty.app

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Browse tab: full YouTube website (mobile) in a native WebView.
 *
 * The WebView is hoisted from [RoomScreen] via `remember` so switching tabs
 * does NOT destroy/recreate it. The "Load" bar is shown whenever the current
 * WebView URL (or a video detected via navigation callbacks) contains a
 * YouTube video id.
 */
@Composable
fun BrowseScreen(
    webView: WebView,
    detected: MutableStateFlow<String?>,
    onLoadVideo: (String) -> Unit,
) {
    val detectedVideoId by detected.collectAsState()

    // Re-detect whenever Browse tab becomes visible so the Load bar reappears
    // after switching back from Party tab.
    DisposableEffect(webView, detectedVideoId) {
        val url = webView.url
        if (url != null) {
            extractVideoId(url)?.let { detected.value = it }
        }
        onDispose { }
    }

    // Prefer the freshly-detected id from the current URL; fall back to the
    // retained id from WebView navigation callbacks. Only show Load bar if we
    // have a valid 11-char YouTube video id.
    val urlDetected = extractVideoId(webView.url ?: "")
    val effectiveDetected = detectedVideoId?.takeIf { it.length == 11 }
        ?: urlDetected?.takeIf { it.length == 11 }

    Box(modifier = Modifier.fillMaxSize().background(Wa.DarkBg)) {
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
        )

        effectiveDetected?.let { vid ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 18.dp)
                    .fillMaxWidth()
                    .shadow(10.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Wa.Green)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Wa.DarkBg)
                Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Play this in Party",
                        color = Wa.DarkBg,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Text(
                        "Synced ExoPlayer on both phones",
                        color = Wa.DarkBg.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wa.DarkBg)
                        .clickable { onLoadVideo(vid) }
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
            }
        }
    }
}
