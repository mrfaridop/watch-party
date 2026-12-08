package com.watchparty.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cronet.CronetDataSource
import org.chromium.net.CronetEngine
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Shared Chromium Cronet HTTP/3 (QUIC) + HTTP/2 + Brotli engine for Media3 ExoPlayer.
 * Speeds up YouTube stream handshake and reduces rebuffering on mobile 4G/5G networks,
 * with an automatic crash-safe fallback to [DefaultHttpDataSource] if native init fails.
 */
@OptIn(UnstableApi::class)
object CronetNetwork {

    @Volatile
    private var initialized = false

    @Volatile
    private var engine: CronetEngine? = null

    private val executor: ExecutorService by lazy {
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "wp-cronet").apply { isDaemon = true }
        }
    }

    fun getEngine(context: Context): CronetEngine? {
        if (initialized) return engine
        synchronized(this) {
            if (initialized) return engine
            engine = try {
                val app = context.applicationContext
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
                null
            }
            initialized = true
            return engine
        }
    }

    fun buildHttpDataSourceFactory(
        context: Context,
        userAgent: String,
        useWebHeaders: Boolean,
    ): HttpDataSource.Factory {
        val headers = if (useWebHeaders) {
            mapOf(
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/",
                "Accept-Language" to "en-US,en;q=0.9",
            )
        } else {
            emptyMap()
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
