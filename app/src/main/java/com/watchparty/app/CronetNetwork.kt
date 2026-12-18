package com.watchparty.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cronet.CronetDataSource
import com.google.android.gms.net.CronetProviderInstaller
import org.chromium.net.CronetEngine
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Shared Google Play Services Cronet HTTP/3 (QUIC) + HTTP/2 + Brotli engine for Media3 ExoPlayer.
 * Speeds up YouTube stream handshake and reduces rebuffering on mobile 4G/5G networks without
 * bundling the ~5.5 MB embedded Chromium binary, with an automatic crash-safe fallback to
 * [DefaultHttpDataSource] while installing or if unavailable.
 */
@OptIn(UnstableApi::class)
object CronetNetwork {

    @Volatile
    private var installAttempted = false

    @Volatile
    private var installFailedPermanently = false

    @Volatile
    private var engine: CronetEngine? = null

    private val executor: ExecutorService by lazy {
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "wp-cronet").apply { isDaemon = true }
        }
    }

    private fun ensureProviderInstall(app: Context) {
        if (installAttempted) return
        synchronized(this) {
            if (installAttempted) return
            installAttempted = true
            try {
                if (CronetProviderInstaller.isInstalled()) return
                CronetProviderInstaller.installProvider(app)
                    .addOnCompleteListener(executor) { task ->
                        if (task.isSuccessful && CronetProviderInstaller.isInstalled()) {
                            getEngine(app)
                        } else {
                            installFailedPermanently = true
                        }
                    }
            } catch (_: Throwable) {
                installFailedPermanently = true
            }
        }
    }

    fun getEngine(context: Context): CronetEngine? {
        engine?.let { return it }
        val app = context.applicationContext
        val installed = try {
            CronetProviderInstaller.isInstalled()
        } catch (_: Throwable) {
            false
        }
        if (!installed) {
            if (!installFailedPermanently) {
                ensureProviderInstall(app)
            }
            return null
        }
        synchronized(this) {
            engine?.let { return it }
            engine = try {
                val cacheDir = File(app.cacheDir, "cronet_http_cache").apply { mkdirs() }
                CronetEngine.Builder(app)
                    .enableHttp2(true)
                    .enableQuic(true)
                    .enableBrotli(true)
                    .setStoragePath(cacheDir.absolutePath)
                    .enableHttpCache(
                        CronetEngine.Builder.HTTP_CACHE_DISK_NO_HTTP,
                        4L * 1024L * 1024L,
                    )
                    .addQuicHint("googlevideo.com", 443, 443)
                    .addQuicHint("www.youtube.com", 443, 443)
                    .addQuicHint("youtubei.googleapis.com", 443, 443)
                    .build()
            } catch (_: Throwable) {
                installFailedPermanently = true
                null
            }
            return engine
        }
    }

    fun buildHttpDataSourceFactory(
        context: Context,
        userAgent: String,
        useWebHeaders: Boolean,
        cookieHeader: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpDataSource.Factory {
        val headers = LinkedHashMap<String, String>()
        if (useWebHeaders) {
            headers["Origin"] = "https://www.youtube.com"
            headers["Referer"] = "https://www.youtube.com/"
            headers["Accept-Language"] = "en-US,en;q=0.9"
        }
        if (!cookieHeader.isNullOrBlank()) {
            headers["Cookie"] = cookieHeader
        }
        if (extraHeaders.isNotEmpty()) {
            headers.putAll(extraHeaders)
        }

        val cronet = getEngine(context)
        if (cronet != null) {
            val factory = CronetDataSource.Factory(cronet, executor)
                .setUserAgent(userAgent)
                .setConnectionTimeoutMs(15_000)
                .setReadTimeoutMs(20_000)
                .setResetTimeoutOnRedirects(true)
                .setHandleSetCookieRequests(true)
            if (headers.isNotEmpty()) {
                factory.setDefaultRequestProperties(headers)
            }
            return factory
        }

        val fallback = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        if (headers.isNotEmpty()) {
            fallback.setDefaultRequestProperties(headers)
        }
        return fallback
    }
}
