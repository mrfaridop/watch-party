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
 * does NOT destroy/recreate it. The "Load" bar is shown ONLY when the current
 * WebView URL points to an individual YouTube video (has a valid 11-char
 * video id). Playlist/Mix pages do not show a Load bar because there is no
 * single video to load.
 */
@Composable
fun BrowseScreen(
    webView: WebView,
    detected: MutableStateFlow<String?>,
    onLoadVideo: (String) -> Unit,
) {
    val detectedVideoId by detected.collectAsState()

    // Always check the current WebView URL first. Only show Load bar if the
    // current page is an individual YouTube video with a valid 11-char id.
    val urlDetected = extractVideoId(webView.url ?: "")
    val urlVideoId = urlDetected?.takeIf { it.length == 11 }

    // Keep detected in sync with the current URL (used by other callers).
    DisposableEffect(webView, urlVideoId) {
        if (urlVideoId != null) {
            detected.value = urlVideoId
        }
        onDispose { }
    }

    // Only show Load bar when current URL has a valid video id.
    urlVideoId?.let { vid ->
        Row(
            modifier = Modifier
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
                    text = "Play this in Party",
                    color = Wa.DarkBg,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
                Text(
                    text = "Synced ExoPlayer on both phones",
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
                    text = "Load",
                    color = Wa.Green,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }
    }
}
