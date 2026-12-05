package com.watchparty.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Resolves a YouTube video ID into direct googlevideo stream URLs.
 *
 * Runs on the device (phone IP), not on a datacenter: YouTube flags
 * Vercel/datacenter IPs with LOGIN_REQUIRED ("not a bot"), while a mobile IP
 * gets a normal player response. Uses the public youtubei/v1/player endpoint
 * with Android/iOS/TV clients — no API key beyond YouTube's own public web
 * key, no login, no cookies.
 *
 * ExoPlayer (Media3) can merge a separate adaptive video track and audio
 * track, so [resolveStreams] returns both when available — that is how the
 * Party tab can play videos that only expose DASH-style adaptive formats.
 *
 * Ported from DuoCall's YouTubeResolver.java.
 */
object YoutubeResolver {

    private const val API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?key=$API_KEY&prettyPrint=false"

    private const val UA_ANDROID =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 13) gzip"

    // IOS_PRODUCER / IOS expose adaptive tracks only; used as fallbacks when
    // ANDROID does not offer a muxed progressive format.
    private const val UA_IOS_PRODUCER =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    private const val CLIENT_COUNT = 6

    /** Resolved stream URLs + metadata for one video. */
    data class Streams(
        /** Muxed progressive URL (video+audio in one file), if YouTube offered one. */
        val muxedUrl: String? = null,
        /** Adaptive video-only URL (H.264 preferred), if available. */
        val videoUrl: String? = null,
        /** Adaptive audio-only URL (AAC preferred), if available. */
        val audioUrl: String? = null,
        val title: String? = null,
        val author: String? = null,
        /** Human-readable reason when playback is blocked. */
        val error: String? = null,
        /** Which InnerTube client produced these URLs (diagnostics). */
        val source: String = ""
    ) {
        fun playable(): Boolean =
            muxedUrl.isNullOrEmpty().not() ||
            (videoUrl.isNullOrEmpty().not() && audioUrl.isNullOrEmpty().not())

        fun hasVideo(): Boolean =
            muxedUrl.isNullOrEmpty().not() ||
            (videoUrl.isNullOrEmpty().not() && audioUrl.isNullOrEmpty().not())

        fun hasAdaptivePair(): Boolean =
            videoUrl.isNullOrEmpty().not() && audioUrl.isNullOrEmpty().not()
    }

    // Cache resolved streams briefly so repeated loads / re-syncs of the same
    // video do not hit YouTube again (avoids rate-limit / "not a bot" blocks).
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private val cache = HashMap<String, Pair<Long, Streams>>()
    private val titleCache = HashMap<String, String>()
    private val cacheLock = Any()

    fun getCachedTitle(videoId: String): String? = synchronized(cacheLock) { titleCache[videoId] }

    private fun rememberTitle(videoId: String, title: String?) {
        val clean = title?.trim()?.take(120) ?: return
        if (clean.isBlank()) return
        synchronized(cacheLock) {
            if (titleCache.size > 200) titleCache.clear()
            titleCache[videoId] = clean
        }
    }

    /** Lightweight YouTube oEmbed lookup for readable queue / history song titles. */
    fun fetchVideoTitle(videoId: String): String? {
        if (videoId.length != 11) return null
        getCachedTitle(videoId)?.let { return it }
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json")
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
            if (conn.responseCode == 200) {
                val raw = readAll(conn.inputStream)
                val title = JSONObject(raw).optString("title", "").trim().take(120)
                if (title.isNotBlank()) {
                    rememberTitle(videoId, title)
                    title
                } else null
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun invalidateCache(videoId: String) {
        synchronized(cacheLock) {
            cache.remove(videoId)
        }
    }

    /**
     * Cache-aware resolve used for a fresh load. Returns a recently resolved
     * result when available so the app makes far fewer YouTube requests.
     */
    fun resolveStreams(videoId: String): Streams {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val c = cache[videoId]
            if (c != null) {
                if (now - c.first < CACHE_TTL_MS) return c.second
                cache.remove(videoId)
            }
        }
        val s = resolveStreams(videoId, 0)
        rememberTitle(videoId, s.title)
        if (s.playable() && s.error.isNullOrBlank()) {
            synchronized(cacheLock) { cache[videoId] = now to s }
        }
        return s
    }

    /**
     * Resolve starting from a specific client (bypasses the cache).
     *
     * Order: 0 = ANDROID (best muxed source), 1 = IOS_PRODUCER, 2 = IOS,
     * 3 = ANDROID_VR, 4 = TVHTML5. Higher attempts rotate the starting client,
     * so a manual Retry can try a different client / refresh signed URLs.
     */
    fun resolveStreams(videoId: String, attempt: Int): Streams {
        val none = Streams(error = "No playable stream")
        if (videoId.isBlank() || videoId.length != 11) {
            return Streams(error = "Invalid video id")
        }

        // Muxed (single .mp4: video+audio in one URL) is directly playable by
        // ExoPlayer's ProgressiveMediaSource. Adaptive DASH formats are merged
        // video+audio as a fallback.
        var bestMuxed: Streams? = null
        var bestAdaptive: Streams? = null
        var lastError: Streams? = null
        val start = Math.max(0, attempt)
        for (i in 0 until CLIENT_COUNT) {
            val idx = (start + i) % CLIENT_COUNT
            val s = tryClientIndex(videoId, idx) ?: continue
            if (bestMuxed == null && s.muxedUrl.isNullOrEmpty().not()) {
                bestMuxed = s
                break // muxed found — directly playable, stop trying clients
            }
            if (bestAdaptive == null && s.hasAdaptivePair()) bestAdaptive = s
            if (lastError == null && !s.error.isNullOrBlank()) lastError = s
        }
        return bestMuxed ?: bestAdaptive ?: lastError ?: none
    }

    fun isBotBlock(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        val e = error.lowercase()
        return e.contains("not a bot") || e.contains("login_required") ||
            e.contains("sign in") || e.contains("bot")
    }

    private fun tryClientIndex(videoId: String, idx: Int): Streams? {
        return try {
            when (idx) {
                0 -> withSource(tryAndroid(videoId), "ANDROID")
                1 -> withSource(tryAndroidVr(videoId), "ANDROID_VR")
                2 -> withSource(tryIos(videoId), "IOS")
                3 -> withSource(tryIosProducer(videoId), "IOS_PRODUCER")
                4 -> withSource(tryTv(videoId), "TVHTML5")
                5 -> withSource(tryMweb(videoId), "MWEB")
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun tryAndroid(videoId: String): Streams =
        tryClient(videoId, "ANDROID", "20.10.38", 35, null, UA_ANDROID, 3)

    private fun withSource(s: Streams?, source: String): Streams? {
        return s?.copy(source = source)
    }

    private fun tryIosProducer(videoId: String): Streams {
        val extra = JSONObject()
        extra.put("deviceMake", "Apple")
        extra.put("deviceModel", "iPhone16,2")
        extra.put("osName", "iPhone")
        extra.put("osVersion", "18.3.2.22D82")
        return tryClient(videoId, "IOS_PRODUCER", "0.147.945", 0, extra, UA_IOS_PRODUCER, 92)
    }

    private fun tryIos(videoId: String): Streams {
        val extra = JSONObject()
        extra.put("deviceMake", "Apple")
        extra.put("deviceModel", "iPhone16,2")
        extra.put("osName", "iPhone")
        extra.put("osVersion", "18.3.1.22D72")
        return tryClient(
            videoId, "IOS", "20.10.4", 0, extra,
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)", 5
        )
    }

    private fun tryTv(videoId: String): Streams {
        val extra = JSONObject()
        extra.put("clientName", "TVHTML5")
        extra.put("clientVersion", "7.20251113")
        return tryClient(
            videoId, "TVHTML5", "7.20251113", 0, extra,
            "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36", 97
        )
    }

    /**
     * VR/Oculus client. Often still hands out plain googlevideo URLs (no SABR /
     * no PO token) when phone clients get 403, so try it early.
     */
    private fun tryAndroidVr(videoId: String): Streams {
        val extra = JSONObject()
        extra.put("deviceMake", "Oculus")
        extra.put("deviceModel", "Quest 3")
        extra.put("osName", "Android")
        extra.put("osVersion", "12L")
        extra.put("androidSdkVersion", 32)
        return tryClient(
            videoId, "ANDROID_VR", "1.62.27", 32, extra,
            "com.google.android.apps.youtube.vr.oculus/1.62.27 " +
            "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", 28
        )
    }

    /** Mobile web client as a final native fallback (may return direct URLs). */
    private fun tryMweb(videoId: String): Streams {
        return tryClient(
            videoId, "MWEB", "2.20250101.00.00", 0, null,
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36", 2
        )
    }

    private fun tryClient(
        videoId: String,
        name: String,
        version: String,
        sdk: Int,
        extra: JSONObject?,
        ua: String,
        clientId: Int
    ): Streams {
        var conn: HttpURLConnection? = null
        return try {
            val gl = Locale.getDefault().country.uppercase(Locale.US).takeIf { it.length == 2 } ?: "IN"
            val client = JSONObject()
            client.put("clientName", name)
            client.put("clientVersion", version)
            client.put("hl", "en")
            client.put("gl", gl)
            if (sdk > 0) client.put("androidSdkVersion", sdk)
            if (extra != null) {
                val keys = extra.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    client.put(k, extra.get(k))
                }
            }
            val context = JSONObject()
            context.put("client", client)
            val body = JSONObject()
            body.put("context", context)
            body.put("videoId", videoId)
            body.put("contentCheckOk", true)
            body.put("racyCheckOk", true)

            val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn = URL(PLAYER_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("X-Youtube-Client-Name", clientId.toString())
            conn.setRequestProperty("X-Youtube-Client-Version", version)
            conn.setFixedLengthStreamingMode(payload.size)

            conn.outputStream.use { it.write(payload) }

            val code = conn.responseCode
            if (code != 200) {
                Streams(error = "Resolver HTTP $code")
            } else {
                val response = readAll(conn.inputStream)
                val root = JSONObject(response)
                parseStreams(root)
            }
        } catch (t: Throwable) {
            Streams(error = "Resolver exception: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseStreams(root: JSONObject): Streams {
        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title")?.ifBlank { null }
        val author = details?.optString("author")?.ifBlank { null }

        val status = root.optJSONObject("playabilityStatus")
        val state = status?.optString("status") ?: ""
        if (state != "OK") {
            val reason = status?.optString("reason")
            return Streams(
                error = if (reason.isNullOrBlank()) "Blocked: $state" else reason,
                title = title,
                author = author,
            )
        }

        val streaming = root.optJSONObject("streamingData")
            ?: return Streams(error = "No streaming data", title = title, author = author)

        val formats = streaming.optJSONArray("formats")
        val adaptive = streaming.optJSONArray("adaptiveFormats")

        var muxed = pickMuxed(formats)?.optString("url")
        if (muxed.isNullOrBlank()) muxed = pickMuxed(adaptive)?.optString("url")

        var video = pickVideo(adaptive)?.optString("url")
        if (video.isNullOrBlank()) video = pickVideo(formats)?.optString("url")

        var audio = pickAudio(adaptive) ?: pickAudio(formats)
        val audioUrl = audio?.optString("url")

        return Streams(
            muxedUrl = muxed,
            videoUrl = video,
            audioUrl = audioUrl,
            title = title,
            author = author,
        )
    }

    /** Prefer AAC (itag 140) for maximum Android compatibility, then Opus. */
    private fun pickAudio(formats: JSONArray?): JSONObject? {
        if (formats == null) return null
        var aac: JSONObject? = null
        var opus: JSONObject? = null
        var best: JSONObject? = null
        var bestBitrate = -1L
        for (i in 0 until formats.length()) {
            try {
                val f = formats.getJSONObject(i)
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isBlank() || !mime.startsWith("audio/")) continue
                val itag = f.optInt("itag", 0)
                val bitrate = f.optLong("bitrate", 0)
                if (itag == 140) aac = f
                if (itag == 251) opus = f
                if (bitrate > bestBitrate) {
                    bestBitrate = bitrate
                    best = f
                }
            } catch (_: Throwable) {}
        }
        if (aac != null) return aac
        if (opus != null) return opus
        return if (best != null && bestBitrate > 0) best else null
    }

    /** Prefer itag 22 (720p) → 18 (360p) → 37 (1080p) muxed formats. */
    private fun pickMuxed(formats: JSONArray?): JSONObject? {
        if (formats == null) return null
        val preferredItags = intArrayOf(22, 18, 37)
        for (itag in preferredItags) {
            for (i in 0 until formats.length()) {
                try {
                    val f = formats.getJSONObject(i)
                    val url = f.optString("url", "")
                    val mime = f.optString("mimeType", "")
                    val fItag = f.optInt("itag", 0)
                    if (url.isNotBlank() && fItag == itag && mime.startsWith("video/")) {
                        return f
                    }
                } catch (_: Throwable) {}
            }
        }
        for (i in 0 until formats.length()) {
            try {
                val f = formats.getJSONObject(i)
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isNotBlank() && mime.startsWith("video/") && mime.contains("mp4a")) {
                    return f
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    /**
     * Best adaptive video-only format for ExoPlayer.
     * Prefers H.264 (avc1) for hardware decoder compatibility, then highest
     * resolution up to 1080p, then bitrate.
     */
    private fun pickVideo(formats: JSONArray?): JSONObject? {
        if (formats == null) return null
        var best: JSONObject? = null
        var bestScore = -1
        for (i in 0 until formats.length()) {
            try {
                val f = formats.getJSONObject(i)
                val url = f.optString("url", "")
                val mime = f.optString("mimeType", "")
                if (url.isBlank() || !mime.startsWith("video/")) continue
                if (mime.contains("mp4a")) continue // muxed; handled by pickMuxed
                var height = f.optInt("height", 0)
                if (height <= 0) {
                    height = parseHeight(f.optString("qualityLabel", ""))
                }
                if (height <= 0) height = 360
                if (height > 1080) height = 1080
                val h264 = mime.contains("avc1")
                val bitrate = f.optLong("bitrate", 0)
                val score = height * 1000 + (if (h264) 500000 else 0) + (bitrate / 100000).coerceAtMost(999).toInt()
                if (score > bestScore) {
                    bestScore = score
                    best = f
                }
            } catch (_: Throwable) {}
        }
        return best
    }

    private fun parseHeight(label: String?): Int {
        if (label.isNullOrBlank()) return 0
        return try {
            val m = "(\\d{3,4})p".toRegex().find(label)
            if (m != null) m.groupValues[1].toInt() else 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun readAll(inputStream: InputStream): String {
        return inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var n: Int
            while (input.read(buf).also { n = it } != -1) {
                out.write(buf, 0, n)
            }
            String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }
}
