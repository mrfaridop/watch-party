package com.watchparty.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * Material 3 Expressive ambient color tokens extracted from the active track's artwork.
 * Tuned strictly for high contrast & visual calm on dark OLED theater surfaces.
 */
data class AmbientPalette(
    val accent: Color,
    val surfaceTop: Color,
    val surfaceMid: Color,
    val container: Color,
    val border: Color,
) {
    companion object {
        val Default = AmbientPalette(
            accent = Wa.Accent,
            surfaceTop = Color(0xFF0E1622),
            surfaceMid = Color(0xFF0B1016),
            container = Color(0xFF142132),
            border = Color(0xFF24364E),
        )

        val SpotifyDefault = AmbientPalette(
            accent = Color(0xFF1DB954),
            surfaceTop = Color(0xFF0C2017),
            surfaceMid = Color(0xFF09120F),
            container = Color(0xFF12291E),
            border = Color(0xFF1E4432),
        )
    }
}

/**
 * Lightweight, dependency-free album-art color extractor using YouTube's small mqdefault
 * thumbnail (320x180 -> downsampled 40x22) with HSV vibrancy weighting and LRU caching.
 */
object AlbumColorExtractor {

    private val lock = Any()
    private val cache = LinkedHashMap<String, AmbientPalette>(48, 0.75f, true)

    suspend fun extractForVideo(videoId: String, isSpotify: Boolean): AmbientPalette {
        val cleanId = videoId.trim()
        val fallback = if (isSpotify) AmbientPalette.SpotifyDefault else AmbientPalette.Default
        if (cleanId.length != 11) return fallback

        val cacheKey = "$cleanId:$isSpotify"
        synchronized(lock) {
            cache[cacheKey]?.let { return it }
        }

        var failedFetch = false
        val extracted = withContext(Dispatchers.IO) {
            try {
                val bmp = downloadThumbnail(cleanId) ?: run {
                    failedFetch = true
                    return@withContext fallback
                }
                try {
                    paletteFromBitmap(bmp, fallback)
                } finally {
                    bmp.recycle()
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failedFetch = true
                fallback
            }
        }

        if (!failedFetch) {
            synchronized(lock) {
                if (cache.size >= 48) {
                    val first = cache.entries.iterator()
                    if (first.hasNext()) {
                        first.next()
                        first.remove()
                    }
                }
                cache[cacheKey] = extracted
            }
        }
        return extracted
    }

    private fun downloadThumbnail(videoId: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://i.ytimg.com/vi/$videoId/mqdefault.jpg")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 8 // ~40x22 px — ultra fast & <4 KB RAM
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun paletteFromBitmap(bmp: Bitmap, fallback: AmbientPalette): AmbientPalette {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return fallback

        val hsv = FloatArray(3)
        val hueBins = FloatArray(24)
        val hueSumSin = FloatArray(24)
        val hueSumCos = FloatArray(24)
        val satSum = FloatArray(24)
        val valSum = FloatArray(24)

        // Crop outer 12% letterbox margins so black YouTube bars don't skew sampling.
        val xStart = (w * 0.12f).toInt()
        val xEnd = (w * 0.88f).toInt().coerceAtLeast(xStart + 1)
        val yStart = (h * 0.12f).toInt()
        val yEnd = (h * 0.88f).toInt().coerceAtLeast(yStart + 1)

        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                val px = bmp.getPixel(x, y)
                android.graphics.Color.colorToHSV(px, hsv)
                val sat = hsv[1]
                val v = hsv[2]
                // Skip near-black, washed-out white, and dull grey pixels
                if (v < 0.16f || sat < 0.18f || (v > 0.94f && sat < 0.25f)) continue

                val bin = ((hsv[0] / 15f).toInt()).coerceIn(0, 23)
                val vibrancyWeight = (sat * sat) * (0.45f + 0.55f * (1f - abs(v - 0.62f)))
                hueBins[bin] += vibrancyWeight
                val rad = Math.toRadians(hsv[0].toDouble())
                hueSumSin[bin] += (kotlin.math.sin(rad) * vibrancyWeight).toFloat()
                hueSumCos[bin] += (kotlin.math.cos(rad) * vibrancyWeight).toFloat()
                satSum[bin] += sat * vibrancyWeight
                valSum[bin] += v * vibrancyWeight
            }
        }

        var bestBin = -1
        var bestWeight = 0f
        for (i in 0 until 24) {
            if (hueBins[i] > bestWeight) {
                bestWeight = hueBins[i]
                bestBin = i
            }
        }
        if (bestBin < 0 || bestWeight < 0.25f) return fallback

        var avgHue = Math.toDegrees(
            kotlin.math.atan2(hueSumSin[bestBin].toDouble(), hueSumCos[bestBin].toDouble()),
        ).toFloat()
        if (avgHue < 0f) avgHue += 360f
        val avgSat = (satSum[bestBin] / bestWeight).coerceIn(0.38f, 0.82f)
        val avgVal = (valSum[bestBin] / bestWeight).coerceIn(0.68f, 0.92f)

        // Build Material 3 Expressive dark-mode harmonious palette from dominant hue
        val accentInt = android.graphics.Color.HSVToColor(floatArrayOf(avgHue, (avgSat * 0.95f).coerceIn(0.42f, 0.78f), avgVal.coerceIn(0.76f, 0.94f)))
        val topInt = android.graphics.Color.HSVToColor(floatArrayOf(avgHue, (avgSat * 0.62f).coerceIn(0.28f, 0.56f), 0.16f))
        val midInt = android.graphics.Color.HSVToColor(floatArrayOf(avgHue, (avgSat * 0.45f).coerceIn(0.18f, 0.38f), 0.085f))
        val containerInt = android.graphics.Color.HSVToColor(floatArrayOf(avgHue, (avgSat * 0.52f).coerceIn(0.22f, 0.46f), 0.20f))
        val borderInt = android.graphics.Color.HSVToColor(floatArrayOf(avgHue, (avgSat * 0.58f).coerceIn(0.26f, 0.50f), 0.34f))

        return AmbientPalette(
            accent = Color(accentInt),
            surfaceTop = Color(topInt),
            surfaceMid = Color(midInt),
            container = Color(containerInt),
            border = Color(borderInt),
        )
    }
}

/**
 * Pure deterministic Micro-Speed Sync math (Google Cast / YouTube Watch Together style).
 * Eliminates audible seek stutters for small network drift (180ms–1500ms) by gently
 * nudging playback speed (0.92x–1.08x) with preserved pitch until phones lock together.
 */
object MicroSyncMath {

    enum class SyncAction {
        IN_SYNC,
        MICRO_SPEED,
        HARD_SEEK,
    }

    data class SyncDecision(
        val action: SyncAction,
        val speedMultiplier: Float,
        val driftMs: Long,
    )

    const val IN_SYNC_TOLERANCE_MS = 180L
    const val HARD_SEEK_THRESHOLD_MS = 1_500L

    /**
     * @param localPosSec Current ExoPlayer playback position in seconds.
     * @param targetPosSec Expected synced room position in seconds.
     * Positive [driftMs] means local playback is AHEAD of target (need to slow down slightly).
     * Negative [driftMs] means local playback is BEHIND target (need to speed up slightly).
     */
    fun evaluate(localPosSec: Double, targetPosSec: Double): SyncDecision {
        if (!localPosSec.isFinite() || !targetPosSec.isFinite()) {
            return SyncDecision(SyncAction.IN_SYNC, 1.0f, 0L)
        }
        val driftMs = ((localPosSec - targetPosSec) * 1000.0).toLong()
        val absDrift = abs(driftMs)
        return when {
            absDrift < IN_SYNC_TOLERANCE_MS -> SyncDecision(
                action = SyncAction.IN_SYNC,
                speedMultiplier = 1.0f,
                driftMs = driftMs,
            )
            absDrift <= HARD_SEEK_THRESHOLD_MS -> {
                // Smooth proportional ramp: 180ms -> ±2.5%, 600ms -> ±4.5%, 1500ms -> ±8.0%
                val frac = ((absDrift - IN_SYNC_TOLERANCE_MS).toFloat() /
                    (HARD_SEEK_THRESHOLD_MS - IN_SYNC_TOLERANCE_MS).toFloat()).coerceIn(0f, 1f)
                val delta = 0.025f + frac * 0.055f
                val mult = if (driftMs > 0L) {
                    (1.0f - delta).coerceIn(0.92f, 0.975f)
                } else {
                    (1.0f + delta).coerceIn(1.025f, 1.08f)
                }
                SyncDecision(
                    action = SyncAction.MICRO_SPEED,
                    speedMultiplier = mult,
                    driftMs = driftMs,
                )
            }
            else -> SyncDecision(
                action = SyncAction.HARD_SEEK,
                speedMultiplier = 1.0f,
                driftMs = driftMs,
            )
        }
    }
}
