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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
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
 * The WebView is created and owned by [RoomScreen] (hoisted via `remember`)
 * so that switching between Browse and Party tabs does NOT destroy and
 * recreate the WebView — which previously caused YouTube to reload every
 * time you opened the Browse tab.
 *
 * Watches the `detected` video id and shows a "Load in Party" bar so the
 * current video can be opened in the synced ExoPlayer Party tab.
 *
 * When Browse tab becomes visible, the current WebView URL is checked for a
 * video id so the "Load" bar reappears even if no navigation happened.
 */
@Composable
fun BrowseScreen(
    webView: WebView,
    detected: MutableStateFlow<String?>,
    onLoadVideo: (String) -> Unit,
    tab: Int,
) {
    val detectedVideoId by detected.collectAsState()

    // Re-detect video id whenever Browse tab becomes visible (tab == 0),
    // so the "Load" bar reappears after switching back from Party tab.
    DisposableEffect(tab) {
        if (tab == 0) {
            val url = webView.url
            if (url != null) extractVideoId(url)?.let { detected.value = it }
        }
        onDispose { }
    }

    Box(modifier = Modifier.fillMaxSize().background(Wa.DarkBg)) {
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
        )

        if (detectedVideoId != null) {
            val vid = detectedVideoId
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
                        .clickable { onLoadVideo(vid!!) }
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
