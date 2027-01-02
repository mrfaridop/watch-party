package com.watchparty.app.core.dj

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Resolves verified non-music intro/outro skip segments (logos, talking, story scenes,
 * loud promo trailers, credits) for YouTube music videos using the free public
 * SponsorBlock `music_offtopic` API, with strict safety guards and an in-memory LRU cache.
 *
 * Returns empty windows on 404 or network failure so real music is never trimmed blindly.
 */
object SmartSkipResolver {

    data class SkipWindow(
        /** Non-music intro end in seconds (0.0 if none). */
        val introEndSec: Double = 0.0,
        /** Non-music outro start in seconds (0.0 if none). */
        val outroStartSec: Double = 0.0,
        /** Non-music outro end in seconds (0.0 if none). */
        val outroEndSec: Double = 0.0,
        val source: String = "",
    ) {
        val hasIntro: Boolean get() = introEndSec >= 3.0
        val hasOutro: Boolean get() = outroStartSec >= 35.0
    }

    private const val MAX_CACHE = 120
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, SkipWindow>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SkipWindow>?): Boolean {
            return size > MAX_CACHE
        }
    }

    private val YT_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val EMPTY_WINDOW = SkipWindow()

    fun getCached(videoId: String?): SkipWindow? {
        if (videoId.isNullOrBlank() || !YT_ID_REGEX.matches(videoId)) return null
        return synchronized(cacheLock) { cache[videoId] }
    }

    /** Returns safe non-music intro end timestamp (seconds), or 0.0 when no verified skip applies. */
    fun safeIntroSkipSec(videoId: String?, durationSec: Double): Double {
        val w = getCached(videoId) ?: return 0.0
        if (!w.hasIntro || w.introEndSec > 90.0) return 0.0
        if (durationSec > 0.0 && (durationSec - w.introEndSec) < 45.0) return 0.0
        return w.introEndSec
    }

    /**
     * Returns true when [posSec] has reached a verified SponsorBlock non-music outro
     * (including loud trailers/credits/talking), leaving [cfSec] lead-in for blending.
     */
    fun shouldTriggerOutroNow(
        videoId: String?,
        posSec: Double,
        durationSec: Double,
        cfSec: Double,
    ): Boolean {
        val w = getCached(videoId) ?: return false
        if (!w.hasOutro || durationSec < 60.0) return false
        if (w.outroStartSec < durationSec * 0.55) return false
        val tailLen = durationSec - w.outroStartSec
        if (tailLen !in 3.0..90.0) return false
        if (w.outroEndSec > 0.0 && w.outroEndSec < durationSec - 16.0) return false
        val leadIn = cfSec.coerceIn(0.0, 4.0)
        return posSec >= (w.outroStartSec - leadIn)
    }

    /** Prefetches SponsorBlock `music_offtopic` segments on IO; never throws or blocks playback. */
    suspend fun prefetch(videoId: String?): SkipWindow {
        if (videoId.isNullOrBlank() || !YT_ID_REGEX.matches(videoId)) return EMPTY_WINDOW
        synchronized(cacheLock) {
            cache[videoId]?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            val fetched = fetchFromSponsorBlock(videoId)
            synchronized(cacheLock) {
                cache[videoId] = fetched
            }
            fetched
        }
    }

    private fun fetchFromSponsorBlock(videoId: String): SkipWindow {
        var conn: HttpURLConnection? = null
        return try {
            val cats = URLEncoder.encode("""["music_offtopic"]""", "UTF-8")
            val url = URL("https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&categories=$cats")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2_500
                readTimeout = 2_500
                setRequestProperty("User-Agent", "WatchParty-Android/1.1")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return EMPTY_WINDOW
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            val arr = JSONArray(body)
            var introEnd = 0.0
            var outroStart = 0.0
            var outroEnd = 0.0
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (item.optString("category") != "music_offtopic") continue
                val seg = item.optJSONArray("segment") ?: continue
                if (seg.length() < 2) continue
                val start = seg.optDouble(0, -1.0)
                val end = seg.optDouble(1, -1.0)
                if (!start.isFinite() || !end.isFinite() || end <= start) continue

                if (start <= 6.0 && end in 3.0..90.0) {
                    if (end > introEnd) introEnd = end
                } else if (start >= 35.0 && (end - start) >= 3.0) {
                    // Pick the earliest tail segment near the end (outro/trailer/credits)
                    if (outroEnd == 0.0 || end > outroEnd || (absDiff(end, outroEnd) < 10.0 && start < outroStart)) {
                        outroStart = start
                        outroEnd = end
                    }
                }
            }
            if (introEnd <= 0.0 && outroStart <= 0.0) {
                EMPTY_WINDOW
            } else {
                SkipWindow(
                    introEndSec = introEnd,
                    outroStartSec = outroStart,
                    outroEndSec = outroEnd,
                    source = "SponsorBlock",
                )
            }
        } catch (_: Throwable) {
            EMPTY_WINDOW
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun absDiff(a: Double, b: Double): Double = kotlin.math.abs(a - b)
}
