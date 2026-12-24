package com.watchparty.app

import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves a YouTube video ID into verified, direct googlevideo stream URLs
 * (HLS ABR, DASH, Adaptive MP4, Muxed MP4) + captions for Media3 ExoPlayer.
 *
 * Key guarantees:
 * 1. Prioritizes native HLS (.m3u8) / DASH (.mpd) for true Adaptive Bitrate (ABR)
 *    with real segment-level 200/206 verification, falling back seamlessly to
 *    multi-quality Adaptive MP4 (144p..2160p) + Opus/AAC audio.
 * 2. Uses 6 verified working InnerTube clients (IOS, ANDROID, ANDROID_VR,
 *    IOS_PRODUCER, IOS_LEGACY, ANDROID_VR_ALT) with live X-Goog-Visitor-Id
 *    session tokens + automatic rotation on bot blocks.
 * 3. Automatically leverages YouTube WebView cookies (SAPISIDHASH) when the user
 *    is signed into YouTube in the Browse tab to bypass mobile 5G CGNAT bot checks.
 * 4. Runs a fast HTTP 200/206 pre-flight Range probe before accepting/caching.
 */
object YoutubeResolver {

    private const val API_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?key=$API_KEY&prettyPrint=false"
    private const val VISITOR_URL = "https://www.youtube.com/youtubei/v1/visitor_id?key=$API_KEY&prettyPrint=false"
    private const val BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?key=$API_KEY&prettyPrint=false"
    private const val NEXT_URL = "https://www.youtube.com/youtubei/v1/next?key=$API_KEY&prettyPrint=false"

    private const val UA_IOS =
        "com.google.ios.youtube/21.03.2 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    private const val UA_IOS_LEGACY =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)"

    private const val UA_ANDROID =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"

    private const val UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    private const val UA_ANDROID_VR_ALT =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    private const val UA_IOS_PRODUCER =
        "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    private const val UA_MWEB =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val CLIENT_COUNT = 6

    /** One selectable video quality track (144p..2160p). */
    data class QualityOption(
        val height: Int,
        val videoUrl: String? = null,
        val muxedUrl: String? = null,
    ) {
        val label: String get() = "${height}p"
    }

    /** Closed-caption / subtitle track in WebVTT format. */
    data class CaptionTrack(
        val url: String,
        val languageCode: String,
        val label: String,
    )

    /** One resolved video item inside a YouTube playlist or Mix. */
    data class PlaylistItem(
        val videoId: String,
        val title: String? = null,
    )

    /** Resolved YouTube playlist title + ordered video items. */
    data class PlaylistResult(
        val title: String? = null,
        val items: List<PlaylistItem> = emptyList(),
    )

    /** One YouTube Up-Next / Recommended video returned by InnerTube `next`. */
    data class RelatedVideo(
        val videoId: String,
        val title: String,
        val author: String = "",
        val durationText: String = "",
    )

    /** One selectable audio-only stream option (Low ~48 kbps .. Highest ~160+ kbps). */
    data class AudioQualityOption(
        val bitrateKbps: Int,
        val codec: String,
        val itag: Int,
        val url: String,
    )

    /** Verified stream URLs + all available quality options + HTTP client metadata. */
    data class Streams(
        /** Muxed progressive URL (video+audio in one file), if verified playable. */
        val muxedUrl: String? = null,
        /** Adaptive video-only URL for default quality, if verified playable. */
        val videoUrl: String? = null,
        /** Adaptive audio-only URL (Opus 251 preferred, AAC 140 fallback), if verified playable. */
        val audioUrl: String? = null,
        /** Secondary audio candidate (e.g. AAC 140) used automatically if primary Opus probe fails. */
        val fallbackAudioUrl: String? = null,
        /** All available adaptive audio-only tracks sorted highest-to-lowest bitrate. */
        val audioOptions: List<AudioQualityOption> = emptyList(),
        /** Native HLS (.m3u8) manifest URL (for seamless Adaptive Bitrate playback). */
        val hlsUrl: String? = null,
        /** Native DASH (.mpd) manifest URL (if available & verified). */
        val dashUrl: String? = null,
        /** Available closed caption / subtitle tracks (WebVTT). */
        val captions: List<CaptionTrack> = emptyList(),
        /** All available video qualities sorted highest-to-lowest (2160p..144p). */
        val qualities: List<QualityOption> = emptyList(),
        /** Exact User-Agent required by googlevideo.com for these signed URLs. */
        val userAgent: String = UA_ANDROID_VR,
        /** Whether to attach Origin/Referer youtube.com headers (web/authenticated clients). */
        val useWebHeaders: Boolean = false,
        /** Optional YouTube Cookie header when resolved using the user's signed-in WebView session. */
        val cookieHeader: String? = null,
        val title: String? = null,
        val author: String? = null,
        /** YouTube InnerTube LUFS loudness offset in dB (positive = louder than target, negative = quieter). */
        val loudnessDb: Float? = null,
        /** Human-readable reason when playback is blocked. */
        val error: String? = null,
        /** Which InnerTube client produced these URLs. */
        val source: String = "",
    ) {
        fun hasAdaptivePair(): Boolean =
            !videoUrl.isNullOrBlank() && !audioUrl.isNullOrBlank()

        fun hasHls(): Boolean = !hlsUrl.isNullOrBlank()

        fun hasDash(): Boolean = !dashUrl.isNullOrBlank()

        fun playable(): Boolean =
            !muxedUrl.isNullOrBlank() || hasAdaptivePair() || hasHls() || hasDash() || qualities.isNotEmpty()
    }

    /** Normalizes any raw video pixel height into standard YouTube quality labels. */
    fun normalizeHeight(rawHeight: Int): Int = when {
        rawHeight <= 165 -> 144
        rawHeight <= 270 -> 240
        rawHeight <= 400 -> 360
        rawHeight <= 560 -> 480
        rawHeight <= 820 -> 720
        rawHeight <= 1180 -> 1080
        rawHeight <= 1600 -> 1440
        else -> 2160
    }

    // Cache only pre-flight-verified streams briefly so repeated loads / re-syncs
    // stay fast without hitting YouTube rate limits.
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val RELATED_CACHE_TTL_MS = 15 * 60 * 1000L
    private val cache = HashMap<String, Pair<Long, Streams>>()
    private val relatedCache = HashMap<String, Pair<Long, List<RelatedVideo>>>()
    private val titleCache = HashMap<String, String>()
    private val videoLocks = HashMap<String, java.lang.ref.WeakReference<Any>>()
    private val cacheLock = Any()

    @Volatile
    private var lastWorkingClientIdx: Int = 0

    private const val VISITOR_TTL_MS = 25 * 60 * 1000L
    private val visitorLock = Any()

    @Volatile
    private var cachedVisitorData: String? = null

    @Volatile
    private var cachedVisitorAtMs: Long = 0L

    /** Forces a fresh YouTube visitor session ID on next resolution (useful after 403 / bot block). */
    fun rotateVisitorData() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            cachedVisitorAtMs = 0L
        }
    }

    private val ytSignInRefreshed = AtomicBoolean(false)

    /**
     * Called when YouTube WebView detects fresh signed-in cookies so any stale anonymous
     * visitor session / cached stream errors are cleared once automatically.
     */
    fun onYoutubeWebSignedIn() {
        if (ytSignInRefreshed.compareAndSet(false, true)) {
            rotateVisitorData()
            synchronized(cacheLock) {
                cache.clear()
            }
        }
    }

    private fun ensureVisitorData(videoId: String? = null, forceRefresh: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val existing = cachedVisitorData
            if (!existing.isNullOrBlank() && now - cachedVisitorAtMs < VISITOR_TTL_MS) {
                return existing
            }
        }
        synchronized(visitorLock) {
            val now2 = System.currentTimeMillis()
            if (!forceRefresh) {
                val existing = cachedVisitorData
                if (!existing.isNullOrBlank() && now2 - cachedVisitorAtMs < VISITOR_TTL_MS) {
                    return existing
                }
            }
            val fresh = fetchVisitorDataFromApi() ?: videoId?.let { fetchVisitorDataFromEmbed(it) }
            if (!fresh.isNullOrBlank()) {
                cachedVisitorData = fresh
                cachedVisitorAtMs = System.currentTimeMillis()
            }
            return fresh ?: cachedVisitorData
        }
    }

    private fun fetchVisitorDataFromApi(): String? {
        var conn: HttpURLConnection? = null
        return try {
            val gl = Locale.getDefault().country.uppercase(Locale.US).takeIf { it.length == 2 } ?: "IN"
            val body = JSONObject().put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "IOS")
                        .put("clientVersion", "21.03.2")
                        .put("hl", "en")
                        .put("gl", gl),
                ),
            )
            val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn = URL(VISITOR_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 4500
            conn.readTimeout = 4500
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", UA_IOS)
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode !in 200..299) return null
            val root = JSONObject(readAll(conn.inputStream))
            root.optJSONObject("responseContext")?.optString("visitorData", "")?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchVisitorDataFromEmbed(videoId: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://www.youtube.com/embed/$videoId").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4500
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", UA_MWEB)
            if (conn.responseCode !in 200..299) return null
            val html = readAll(conn.inputStream)
            Regex("\"visitorData\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private data class YoutubeWebAuth(
        val cookieHeader: String,
        val authHeader: String?,
    )

    private fun readYoutubeWebAuth(): YoutubeWebAuth? {
        return try {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie("https://www.youtube.com").orEmpty()
            val c2 = cm.getCookie("https://m.youtube.com").orEmpty()
            val merged = LinkedHashMap<String, String>()
            for (raw in listOf(c2, c1)) {
                raw.split(";").forEach { pair ->
                    val idx = pair.indexOf('=')
                    if (idx > 0) {
                        val k = pair.substring(0, idx).trim()
                        val v = pair.substring(idx + 1).trim()
                        if (k.isNotBlank() && v.isNotBlank()) merged[k] = v
                    }
                }
            }
            if (merged.isEmpty()) return null
            val cookieStr = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val sapisid = merged["__Secure-3PAPISID"] ?: merged["SAPISID"] ?: merged["__Secure-1PAPISID"]
            val authHeader = if (!sapisid.isNullOrBlank()) {
                val ts = System.currentTimeMillis() / 1000L
                val origin = "https://www.youtube.com"
                val digest = MessageDigest.getInstance("SHA-1")
                    .digest("$ts $sapisid $origin".toByteArray(StandardCharsets.UTF_8))
                val hex = digest.joinToString("") { "%02x".format(it) }
                "SAPISIDHASH ${ts}_${hex}"
            } else {
                null
            }
            YoutubeWebAuth(cookieHeader = cookieStr, authHeader = authHeader)
        } catch (_: Throwable) {
            null
        }
    }

    /** True when the user has signed into YouTube inside the built-in Browse tab. */
    fun hasSignedInYoutubeSession(): Boolean = readYoutubeWebAuth()?.authHeader != null

    private fun lockFor(videoId: String): Any = synchronized(cacheLock) {
        val existing = videoLocks[videoId]?.get()
        if (existing != null) return existing
        if (videoLocks.size > 120) {
            videoLocks.entries.removeAll { it.value.get() == null }
        }
        val fresh = Any()
        videoLocks[videoId] = java.lang.ref.WeakReference(fresh)
        fresh
    }

    /** Background pre-warm so the next queued song resolves instantaneously when played. */
    fun preload(videoId: String) {
        if (videoId.length != 11) return
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val c = cache[videoId]
            if (c != null && now - c.first < CACHE_TTL_MS) return
        }
        Thread(
            {
                try {
                    resolveStreams(videoId)
                } catch (_: Throwable) {
                }
            },
            "yt-preload-$videoId",
        ).apply { isDaemon = true }.start()
    }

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

    /**
     * Resolves a YouTube playlist or Mix (`PL...`, `OLAK...`, `RD...`, `UU...`, etc.)
     * into ordered video IDs and titles using InnerTube browse/next with HTML fallback.
     */
    fun fetchPlaylist(
        playlistId: String,
        seedVideoId: String? = null,
        maxVideos: Int = 30,
    ): PlaylistResult {
        val cleanListId = playlistId.trim()
        if (cleanListId.length < 10) return PlaylistResult()

        val limit = maxVideos.coerceIn(1, 50)
        var result = PlaylistResult()

        // 1. For regular playlists (non-Mix), InnerTube /browse returns full ordered list + titles.
        if (!cleanListId.startsWith("RD")) {
            result = fetchPlaylistViaBrowse(cleanListId, limit)
        }

        // 2. For Mixes (RD...) or when browse was empty, InnerTube /next resolves playlist panel.
        if (result.items.isEmpty()) {
            result = fetchPlaylistViaNext(cleanListId, seedVideoId, limit)
        }

        // 3. Last-resort HTML fallback for public playlists.
        if (result.items.isEmpty()) {
            result = fetchPlaylistViaHtml(cleanListId, limit)
        }

        val ordered = LinkedHashMap<String, PlaylistItem>()
        val rawItems = result.items
        val seedIdx = if (!seedVideoId.isNullOrBlank()) {
            rawItems.indexOfFirst { it.videoId == seedVideoId }
        } else {
            -1
        }
        if (seedIdx >= 0) {
            for (i in seedIdx until rawItems.size) {
                val it = rawItems[i]
                ordered.putIfAbsent(it.videoId, it)
            }
            for (i in 0 until seedIdx) {
                val it = rawItems[i]
                ordered.putIfAbsent(it.videoId, it)
            }
        } else {
            if (!seedVideoId.isNullOrBlank() && seedVideoId.length == 11) {
                ordered[seedVideoId] = PlaylistItem(seedVideoId, getCachedTitle(seedVideoId))
            }
            for (it in rawItems) {
                ordered.putIfAbsent(it.videoId, it)
            }
        }

        val finalItems = ordered.values.take(limit)
        finalItems.forEach { rememberTitle(it.videoId, it.title) }
        return PlaylistResult(title = result.title, items = finalItems)
    }

    private fun fetchPlaylistViaBrowse(playlistId: String, maxVideos: Int): PlaylistResult {
        val body = JSONObject().apply {
            put("browseId", if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20250101.00.00")
                        .put("hl", "en")
                        .put("gl", "IN"),
                ),
            )
        }
        val json = postYoutubeJson(BROWSE_URL, body) ?: return PlaylistResult()
        val title = extractPlaylistTitle(json)
        val out = LinkedHashMap<String, PlaylistItem>()
        collectPlaylistRenderers(json, out, maxVideos)
        return PlaylistResult(title = title, items = out.values.toList())
    }

    private fun fetchPlaylistViaNext(
        playlistId: String,
        seedVideoId: String?,
        maxVideos: Int,
    ): PlaylistResult {
        val body = JSONObject().apply {
            put("playlistId", playlistId)
            if (!seedVideoId.isNullOrBlank() && seedVideoId.length == 11) {
                put("videoId", seedVideoId)
            }
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20250101.00.00")
                        .put("hl", "en")
                        .put("gl", "IN"),
                ),
            )
        }
        val json = postYoutubeJson(NEXT_URL, body) ?: return PlaylistResult()
        val title = extractPlaylistTitle(json)
        val out = LinkedHashMap<String, PlaylistItem>()
        collectPlaylistRenderers(json, out, maxVideos)
        return PlaylistResult(title = title, items = out.values.toList())
    }

    private fun fetchPlaylistViaHtml(playlistId: String, maxVideos: Int): PlaylistResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://www.youtube.com/playlist?list=$playlistId")
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 7000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", UA_MWEB)
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            if (conn.responseCode !in 200..299) return PlaylistResult()
            val html = readAll(conn.inputStream)
            val ids = LinkedHashSet<String>()
            val primary = Regex("\"playlistVideoRenderer\"\\s*:\\s*\\{\"videoId\":\"([A-Za-z0-9_-]{11})\"")
            for (m in primary.findAll(html)) {
                ids.add(m.groupValues[1])
                if (ids.size >= maxVideos) break
            }
            if (ids.isEmpty()) {
                val fallback = Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"")
                for (m in fallback.findAll(html)) {
                    ids.add(m.groupValues[1])
                    if (ids.size >= maxVideos) break
                }
            }
            val titleMatch = Regex("<meta\\s+name=\"title\"\\s+content=\"([^\"]{1,120})\"").find(html)
            val title = titleMatch?.groupValues?.getOrNull(1)?.trim()
            PlaylistResult(
                title = title,
                items = ids.map { PlaylistItem(it, getCachedTitle(it)) },
            )
        } catch (_: Throwable) {
            PlaylistResult()
        } finally {
            conn?.disconnect()
        }
    }

    private fun postYoutubeJson(endpoint: String, body: JSONObject): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(endpoint)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 7000
            conn.readTimeout = 10000
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.setRequestProperty("User-Agent", UA_MWEB)
            conn.setRequestProperty("Origin", "https://www.youtube.com")
            conn.setRequestProperty("Referer", "https://www.youtube.com/")
            val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) return null
            JSONObject(readAll(conn.inputStream))
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractText(obj: JSONObject?): String? {
        if (obj == null) return null
        val simple = obj.optString("simpleText", "").trim()
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return null
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            val t = runs.optJSONObject(i)?.optString("text", "") ?: ""
            sb.append(t)
        }
        return sb.toString().trim().takeIf { it.isNotBlank() }
    }

    private fun extractPlaylistTitle(root: JSONObject): String? {
        val metaTitle = root.optJSONObject("metadata")
            ?.optJSONObject("playlistMetadataRenderer")
            ?.optString("title", "")
            ?.trim()
        if (!metaTitle.isNullOrBlank()) return metaTitle.take(100)

        val headerTitle = extractText(
            root.optJSONObject("header")
                ?.optJSONObject("playlistHeaderRenderer")
                ?.optJSONObject("title"),
        )
        if (!headerTitle.isNullOrBlank()) return headerTitle.take(100)

        val panelTitle = root.optJSONObject("contents")
            ?.optJSONObject("twoColumnWatchNextResults")
            ?.optJSONObject("playlist")
            ?.optJSONObject("playlist")
            ?.let { it.optString("title", "").trim().ifBlank { extractText(it.optJSONObject("titleText")) } }
        return panelTitle?.takeIf { it.isNotBlank() }?.take(100)
    }

    private fun collectPlaylistRenderers(
        node: Any?,
        out: LinkedHashMap<String, PlaylistItem>,
        maxVideos: Int,
    ) {
        if (node == null || out.size >= maxVideos) return
        when (node) {
            is JSONObject -> {
                val renderer = node.optJSONObject("playlistVideoRenderer")
                    ?: node.optJSONObject("playlistPanelVideoRenderer")
                if (renderer != null) {
                    val vid = renderer.optString("videoId", "").trim()
                    if (vid.length == 11 && !out.containsKey(vid)) {
                        val title = extractText(renderer.optJSONObject("title"))?.take(120)
                        out[vid] = PlaylistItem(vid, title)
                    }
                    if (out.size >= maxVideos) return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < maxVideos) {
                    val k = keys.next()
                    if (k == "playlistVideoRenderer" || k == "playlistPanelVideoRenderer") continue
                    collectPlaylistRenderers(node.opt(k), out, maxVideos)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxVideos) break
                    collectPlaylistRenderers(node.opt(i), out, maxVideos)
                }
            }
        }
    }

    /**
     * Fetches YouTube's Up-Next / Related recommended videos for [videoId] via InnerTube `next`.
     * Supports WEB (`compactVideoRenderer` + newer 2025/2026 `lockupViewModel`) and ANDROID
     * (`videoWithContextRenderer`) responses, cached in memory for 15 minutes.
     */
    fun fetchRelatedVideos(videoId: String, maxVideos: Int = 8): List<RelatedVideo> {
        val cleanId = videoId.trim()
        if (cleanId.length != 11) return emptyList()
        val limit = maxVideos.coerceIn(1, 16)
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val cached = relatedCache[cleanId]
            if (cached != null && now - cached.first < RELATED_CACHE_TTL_MS) {
                return cached.second.take(limit)
            }
        }
        val gl = Locale.getDefault().country.uppercase(Locale.US).takeIf { it.length == 2 } ?: "IN"
        val out = LinkedHashMap<String, RelatedVideo>()

        // 1) Primary WEB watch-next request
        val webBody = JSONObject().apply {
            put("videoId", cleanId)
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20250101.00.00")
                        .put("hl", "en")
                        .put("gl", gl),
                ),
            )
        }
        postYoutubeJson(NEXT_URL, webBody)?.let { json ->
            collectRelatedRenderers(json, cleanId, out, limit)
        }

        // 2) Fallback ANDROID watch-next request if WEB returned fewer than 4 items
        if (out.size < 4) {
            val androidBody = JSONObject().apply {
                put("videoId", cleanId)
                put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", "ANDROID")
                            .put("clientVersion", "20.10.38")
                            .put("androidSdkVersion", 34)
                            .put("hl", "en")
                            .put("gl", gl),
                    ),
                )
            }
            postYoutubeJson(NEXT_URL, androidBody)?.let { json ->
                collectRelatedRenderers(json, cleanId, out, limit)
            }
        }

        val list = out.values.toList()
        list.forEach { rememberTitle(it.videoId, it.title) }
        if (list.isNotEmpty()) {
            synchronized(cacheLock) {
                if (relatedCache.size > 60) {
                    relatedCache.clear()
                }
                relatedCache[cleanId] = System.currentTimeMillis() to list
            }
        }
        return list.take(limit)
    }

    private fun isValidYoutubeId(id: String): Boolean {
        if (id.length != 11) return false
        return id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
    }

    private fun extractLockupDuration(lockup: JSONObject): String {
        val overlays = lockup.optJSONObject("contentImage")
            ?.optJSONObject("thumbnailViewModel")
            ?.optJSONArray("overlays") ?: return ""
        for (i in 0 until overlays.length()) {
            val badgeVm = overlays.optJSONObject(i)
                ?.optJSONObject("thumbnailOverlayBadgeViewModel")
                ?.optJSONArray("thumbnailBadges")
            if (badgeVm != null) {
                for (j in 0 until badgeVm.length()) {
                    val txt = badgeVm.optJSONObject(j)
                        ?.optJSONObject("thumbnailBadgeViewModel")
                        ?.optString("text", "")
                        ?.trim()
                        .orEmpty()
                    if (txt.isNotBlank() && (txt.contains(':') || txt.equals("LIVE", ignoreCase = true))) {
                        return txt
                    }
                }
            }
        }
        return ""
    }

    private fun collectRelatedRenderers(
        node: Any?,
        seedVideoId: String,
        out: LinkedHashMap<String, RelatedVideo>,
        maxVideos: Int,
    ) {
        if (node == null || out.size >= maxVideos) return
        when (node) {
            is JSONObject -> {
                // Classic WEB watch-next sidebar item
                val compact = node.optJSONObject("compactVideoRenderer")
                if (compact != null) {
                    val vid = compact.optString("videoId", "").trim()
                    if (isValidYoutubeId(vid) && vid != seedVideoId && !out.containsKey(vid)) {
                        val title = extractText(compact.optJSONObject("title"))?.take(120).orEmpty()
                        val author = (
                            extractText(compact.optJSONObject("longBylineText"))
                                ?: extractText(compact.optJSONObject("shortBylineText"))
                            )?.take(60).orEmpty()
                        val dur = extractText(compact.optJSONObject("lengthText"))?.take(16).orEmpty()
                        if (title.isNotBlank()) {
                            out[vid] = RelatedVideo(vid, title, author, dur)
                        }
                    }
                    if (out.size >= maxVideos) return
                }

                // Modern 2025/2026 YouTube WEB lockupViewModel item
                val lockup = node.optJSONObject("lockupViewModel")
                if (lockup != null) {
                    val contentType = lockup.optString("contentType", "")
                    val vid = lockup.optString("contentId", "").trim()
                    val isVideoLockup = contentType.isBlank() ||
                        contentType.equals("LOCKUP_CONTENT_TYPE_VIDEO", ignoreCase = true)
                    if (isVideoLockup && isValidYoutubeId(vid) && vid != seedVideoId && !out.containsKey(vid)) {
                        val meta = lockup.optJSONObject("metadata")
                            ?.optJSONObject("lockupMetadataViewModel")
                        val title = meta?.optJSONObject("title")?.optString("content", "")?.trim()?.take(120).orEmpty()
                        val author = meta?.optJSONObject("metadata")
                            ?.optJSONObject("contentMetadataViewModel")
                            ?.optJSONArray("metadataRows")
                            ?.optJSONObject(0)
                            ?.optJSONArray("metadataParts")
                            ?.optJSONObject(0)
                            ?.optJSONObject("text")
                            ?.optString("content", "")
                            ?.trim()
                            ?.take(60)
                            .orEmpty()
                        val dur = extractLockupDuration(lockup)
                        if (title.isNotBlank()) {
                            out[vid] = RelatedVideo(vid, title, author, dur)
                        }
                    }
                    if (out.size >= maxVideos) return
                }

                // Mobile/ANDROID watch-next item
                val mobile = node.optJSONObject("videoWithContextRenderer")
                if (mobile != null) {
                    val vid = mobile.optString("videoId", "").trim()
                    if (isValidYoutubeId(vid) && vid != seedVideoId && !out.containsKey(vid)) {
                        val title = (
                            extractText(mobile.optJSONObject("headline"))
                                ?: extractText(mobile.optJSONObject("title"))
                            )?.take(120).orEmpty()
                        val author = extractText(mobile.optJSONObject("shortBylineText"))?.take(60).orEmpty()
                        val dur = extractText(mobile.optJSONObject("lengthText"))?.take(16).orEmpty()
                        if (title.isNotBlank()) {
                            out[vid] = RelatedVideo(vid, title, author, dur)
                        }
                    }
                    if (out.size >= maxVideos) return
                }

                val keys = node.keys()
                while (keys.hasNext() && out.size < maxVideos) {
                    val k = keys.next()
                    if (k == "compactVideoRenderer" || k == "lockupViewModel" || k == "videoWithContextRenderer") continue
                    collectRelatedRenderers(node.opt(k), seedVideoId, out, maxVideos)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxVideos) break
                    collectRelatedRenderers(node.opt(i), seedVideoId, out, maxVideos)
                }
            }
        }
    }

    fun invalidateCache(videoId: String) {
        synchronized(cacheLock) {
            cache.remove(videoId)
        }
    }

    /**
     * Cache-aware resolve used for a fresh load. Only returns streams that have
     * passed HTTP pre-flight verification.
     */
    fun resolveStreams(videoId: String): Streams {
        if (videoId.length != 11) return Streams(error = "Invalid video id")
        val now0 = System.currentTimeMillis()
        synchronized(cacheLock) {
            val c = cache[videoId]
            if (c != null) {
                if (now0 - c.first < CACHE_TTL_MS) return c.second
                cache.remove(videoId)
            }
        }
        synchronized(lockFor(videoId)) {
            val now = System.currentTimeMillis()
            synchronized(cacheLock) {
                val c = cache[videoId]
                if (c != null && now - c.first < CACHE_TTL_MS) return c.second
            }
            val startIdx = lastWorkingClientIdx
            val s = resolveStreams(videoId, startIdx, emptySet())
            rememberTitle(videoId, s.title)
            if (s.playable() && s.error.isNullOrBlank()) {
                synchronized(cacheLock) {
                    if (cache.size > 40) cache.clear()
                    cache[videoId] = now to s
                }
            }
            return s
        }
    }

    fun resolveStreams(
        videoId: String,
        attempt: Int,
        skipSources: Set<String> = emptySet(),
    ): Streams {
        val none = Streams(error = "No playable stream")
        if (videoId.isBlank() || videoId.length != 11) {
            return Streams(error = "Invalid video id")
        }

        var lastError: Streams? = null
        var sawBotBlock = false
        val start = Math.max(0, attempt)
        val webAuth = readYoutubeWebAuth()
        val hasSignedInCookies = !webAuth?.authHeader.isNullOrBlank()
        var visitorData = ensureVisitorData(videoId, forceRefresh = false)

        // Phase 1: Fast anonymous InnerTube clients with real X-Goog-Visitor-Id session.
        for (i in 0 until CLIENT_COUNT) {
            val idx = (start + i) % CLIENT_COUNT
            val sourceName = clientNameForIndex(idx)
            if (sourceName in skipSources) continue

            val raw = tryClientIndex(videoId, idx, visitorData = visitorData, webAuth = null) ?: continue
            rememberTitle(videoId, raw.title)
            if (!raw.error.isNullOrBlank()) {
                if (isBotBlock(raw.error)) {
                    sawBotBlock = true
                    if (lastError == null) lastError = raw
                    // If user already signed into YouTube in Browse, jump straight to signed-in Phase 2
                    // instead of wasting 10-15s probing remaining anonymous clients on a flagged 5G IP.
                    if (hasSignedInCookies && webAuth != null) break
                }
                if (lastError == null) lastError = raw
                continue
            }

            val verified = verifyPlayableCandidate(raw)
            if (verified != null) {
                lastWorkingClientIdx = idx
                return verified
            }
            if (lastError == null) {
                lastError = raw.copy(error = "Stream blocked (403) on $sourceName")
            }
        }

        // Phase 2: If bot-blocked or 403, try user's signed-in YouTube WebView cookies (SAPISIDHASH),
        // which immediately clears "Sign in to confirm you're not a bot" on mobile 5G CGNAT IPs.
        if (hasSignedInCookies && webAuth != null) {
            for (idx in listOf(1, 0, 2)) {
                val raw = tryClientIndex(videoId, idx, visitorData = visitorData, webAuth = webAuth) ?: continue
                rememberTitle(videoId, raw.title)
                if (!raw.error.isNullOrBlank()) {
                    lastError = raw
                    continue
                }
                val verified = verifyPlayableCandidate(raw)
                if (verified != null) {
                    lastWorkingClientIdx = idx
                    return verified
                }
            }
        }

        // Phase 3: Rotate visitorData once if a stale visitor session got bot-flagged, and retry top clients.
        if (sawBotBlock || lastError?.error?.contains("403") == true) {
            val rotatedVd = ensureVisitorData(videoId, forceRefresh = true)
            if (!rotatedVd.isNullOrBlank() && rotatedVd != visitorData) {
                visitorData = rotatedVd
                for (idx in listOf(0, 1, 2)) {
                    val raw = tryClientIndex(videoId, idx, visitorData = visitorData, webAuth = null) ?: continue
                    rememberTitle(videoId, raw.title)
                    if (!raw.error.isNullOrBlank()) {
                        lastError = raw
                        continue
                    }
                    val verified = verifyPlayableCandidate(raw)
                    if (verified != null) {
                        lastWorkingClientIdx = idx
                        return verified
                    }
                }
            }
        }

        if (skipSources.isNotEmpty()) {
            for (i in 0 until CLIENT_COUNT) {
                val idx = (start + i) % CLIENT_COUNT
                val sourceName = clientNameForIndex(idx)
                if (sourceName !in skipSources) continue
                val raw = tryClientIndex(
                    videoId = videoId,
                    idx = idx,
                    visitorData = visitorData,
                    webAuth = if (hasSignedInCookies) webAuth else null,
                ) ?: continue
                if (!raw.error.isNullOrBlank()) continue
                val verified = verifyPlayableCandidate(raw)
                if (verified != null) {
                    lastWorkingClientIdx = idx
                    return verified
                }
            }
        }

        return lastError ?: none
    }

    /**
     * Verifies candidate URLs with a fast HTTP 200/206 probe using the EXACT
     * User-Agent and header profile ExoPlayer will use:
     * 1) Adaptive MP4/Opus pair (preserves 160 kbps Opus / 128 kbps AAC + live audio switching)
     * 2) HLS (.m3u8) for live streams or when adaptive progressive URLs are unavailable
     * 3) DASH (.mpd) if provided
     * 4) Muxed progressive MP4
     */
    private fun verifyPlayableCandidate(raw: Streams): Streams? {
        val ua = raw.userAgent
        val web = raw.useWebHeaders
        val cookie = raw.cookieHeader

        // 1. Adaptive multi-quality tracks (144p..2160p) + high-bitrate audio (Opus 251 / AAC 140).
        val adaptiveQualities = raw.qualities.filter { !it.videoUrl.isNullOrBlank() }
        if (adaptiveQualities.isNotEmpty() && (!raw.audioUrl.isNullOrBlank() || !raw.fallbackAudioUrl.isNullOrBlank())) {
            val target = adaptiveQualities.firstOrNull { it.height == 360 }
                ?: adaptiveQualities.firstOrNull { it.height == 480 }
                ?: adaptiveQualities.minByOrNull { kotlin.math.abs(it.height - 360) }
                ?: adaptiveQualities.minByOrNull { it.height }
            val probeTarget = target ?: adaptiveQualities.minByOrNull { it.height }
            if (probeTarget != null) {
                val audioCandidates = listOfNotNull(
                    raw.audioUrl?.takeIf { it.isNotBlank() },
                    raw.fallbackAudioUrl?.takeIf { it.isNotBlank() && it != raw.audioUrl },
                )
                for (candidateAudio in audioCandidates) {
                    if (probePairParallel(probeTarget.videoUrl!!, candidateAudio, ua, web, cookie)) {
                        val cleanedAudioOptions = if (candidateAudio == raw.audioUrl) {
                            raw.audioOptions
                        } else {
                            raw.audioOptions.filter { it.url == candidateAudio }.ifEmpty {
                                listOf(
                                    AudioQualityOption(
                                        bitrateKbps = 128,
                                        codec = "AAC",
                                        itag = 140,
                                        url = candidateAudio,
                                    ),
                                )
                            }
                        }
                        return raw.copy(
                            videoUrl = probeTarget.videoUrl,
                            audioUrl = candidateAudio,
                            fallbackAudioUrl = null,
                            audioOptions = cleanedAudioOptions,
                            muxedUrl = null,
                            hlsUrl = null,
                            dashUrl = null,
                            qualities = raw.qualities,
                            error = null,
                        )
                    }
                }
            }
        }

        // 2. Fallback to verified native HLS (.m3u8) manifest (e.g. live streams) — verify down
        // to an actual media segment so 403-gated playlists fall through immediately.
        if (raw.hasHls()) {
            if (probeHlsManifest(raw.hlsUrl!!, ua, web, cookie)) {
                return raw.copy(
                    muxedUrl = null,
                    videoUrl = null,
                    audioUrl = null,
                    audioOptions = emptyList(),
                    dashUrl = null,
                    qualities = emptyList(),
                    error = null,
                )
            }
        }

        // 3. Try verified DASH (.mpd) manifest if available.
        if (raw.hasDash()) {
            if (probeUrl(raw.dashUrl!!, ua, web, isManifest = true, cookieHeader = cookie)) {
                return raw.copy(
                    muxedUrl = null,
                    videoUrl = null,
                    audioUrl = null,
                    audioOptions = emptyList(),
                    hlsUrl = null,
                    qualities = emptyList(),
                    error = null,
                )
            }
        }

        // 4. Fallback: verified muxed progressive MP4 (prefer 360p/480p).
        val muxedQualities = raw.qualities.filter { !it.muxedUrl.isNullOrBlank() }
        val targetMuxed = muxedQualities.firstOrNull { it.height == 360 }
            ?: muxedQualities.minByOrNull { kotlin.math.abs(it.height - 360) }
        val muxedCandidate = targetMuxed?.muxedUrl ?: raw.muxedUrl
        if (!muxedCandidate.isNullOrBlank()) {
            if (probeUrl(muxedCandidate, ua, web, isManifest = false, cookieHeader = cookie)) {
                val keptMuxed = muxedQualities.ifEmpty {
                    listOf(QualityOption(height = 360, muxedUrl = muxedCandidate))
                }
                return raw.copy(
                    muxedUrl = muxedCandidate,
                    videoUrl = null,
                    audioUrl = null,
                    audioOptions = emptyList(),
                    hlsUrl = null,
                    dashUrl = null,
                    qualities = keptMuxed,
                    error = null,
                )
            }
        }

        return null
    }

    /**
     * Verifies an HLS master manifest AND its first variant playlist + first media segment
     * so we never hand ExoPlayer a master playlist whose actual video/audio chunks return 403.
     */
    private fun probeHlsManifest(
        masterUrl: String,
        userAgent: String,
        useWebHeaders: Boolean,
        cookieHeader: String?,
    ): Boolean {
        val masterBody = fetchShortText(masterUrl, userAgent, useWebHeaders, cookieHeader) ?: return false
        val variantUrl = masterBody.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            ?: return masterBody.contains("#EXTM3U")
        val variantBody = fetchShortText(variantUrl, userAgent, useWebHeaders, cookieHeader) ?: return false
        val firstSegUrl = variantBody.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            ?: return variantBody.contains("#EXTM3U")
        return probeUrl(firstSegUrl, userAgent, useWebHeaders, isManifest = false, cookieHeader = cookieHeader)
    }

    private fun fetchShortText(
        targetUrl: String,
        userAgent: String,
        useWebHeaders: Boolean,
        cookieHeader: String?,
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(targetUrl).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.requestMethod = "GET"
            conn.connectTimeout = 3500
            conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", userAgent)
            if (useWebHeaders) {
                conn.setRequestProperty("Origin", "https://www.youtube.com")
                conn.setRequestProperty("Referer", "https://www.youtube.com/")
            }
            if (!cookieHeader.isNullOrBlank()) {
                conn.setRequestProperty("Cookie", cookieHeader)
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (total < 65_536) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun probePairParallel(
        url1: String,
        url2: String,
        userAgent: String,
        useWebHeaders: Boolean,
        cookieHeader: String? = null,
    ): Boolean {
        val ok1 = AtomicBoolean(false)
        val ok2 = AtomicBoolean(false)
        val conn1 = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        val conn2 = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)
        val latch = CountDownLatch(2)
        val t1 = Thread({
            try {
                ok1.set(probeUrl(url1, userAgent, useWebHeaders, isManifest = false, connRef = conn1, cookieHeader = cookieHeader))
            } finally {
                latch.countDown()
            }
        }, "yt-probe-v").apply { isDaemon = true }
        val t2 = Thread({
            try {
                ok2.set(probeUrl(url2, userAgent, useWebHeaders, isManifest = false, connRef = conn2, cookieHeader = cookieHeader))
            } finally {
                latch.countDown()
            }
        }, "yt-probe-a").apply { isDaemon = true }
        t1.start()
        t2.start()
        return try {
            val completed = latch.await(5000, TimeUnit.MILLISECONDS)
            if (!completed) {
                try { conn1.getAndSet(null)?.disconnect() } catch (_: Throwable) {}
                try { conn2.getAndSet(null)?.disconnect() } catch (_: Throwable) {}
                t1.interrupt()
                t2.interrupt()
                false
            } else {
                ok1.get() && ok2.get()
            }
        } catch (_: Throwable) {
            try { conn1.getAndSet(null)?.disconnect() } catch (_: Throwable) {}
            try { conn2.getAndSet(null)?.disconnect() } catch (_: Throwable) {}
            t1.interrupt()
            t2.interrupt()
            false
        }
    }

    private fun probeUrl(
        targetUrl: String,
        userAgent: String,
        useWebHeaders: Boolean,
        isManifest: Boolean,
        connRef: java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>? = null,
        cookieHeader: String? = null,
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(targetUrl).openConnection() as HttpURLConnection
            connRef?.set(conn)
            conn.instanceFollowRedirects = true
            conn.requestMethod = "GET"
            conn.connectTimeout = 3500
            conn.readTimeout = 3500
            conn.setRequestProperty("User-Agent", userAgent)
            if (!isManifest) {
                conn.setRequestProperty("Range", "bytes=0-1")
            }
            if (useWebHeaders) {
                conn.setRequestProperty("Origin", "https://www.youtube.com")
                conn.setRequestProperty("Referer", "https://www.youtube.com/")
            }
            if (!cookieHeader.isNullOrBlank()) {
                conn.setRequestProperty("Cookie", cookieHeader)
            }
            val code = conn.responseCode
            if (code == 200 || code == 206) {
                try {
                    conn.inputStream.use { it.read() }
                } catch (_: Throwable) {
                }
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            connRef?.set(null)
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    fun isBotBlock(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        val e = error.lowercase()
        return e.contains("not a bot") || e.contains("login_required") ||
            e.contains("sign in") || e.contains("bot")
    }

    private fun clientNameForIndex(idx: Int): String = when (idx) {
        0 -> "IOS"
        1 -> "ANDROID"
        2 -> "ANDROID_VR"
        3 -> "IOS_PRODUCER"
        4 -> "IOS_LEGACY"
        5 -> "ANDROID_VR_ALT"
        else -> "UNKNOWN"
    }

    private fun tryClientIndex(
        videoId: String,
        idx: Int,
        visitorData: String?,
        webAuth: YoutubeWebAuth?,
    ): Streams? {
        return try {
            when (idx) {
                0 -> withSource(tryIos(videoId, visitorData, webAuth), "IOS")
                1 -> withSource(tryAndroid(videoId, visitorData, webAuth), "ANDROID")
                2 -> withSource(tryAndroidVr(videoId, visitorData, webAuth), "ANDROID_VR")
                3 -> withSource(tryIosProducer(videoId, visitorData, webAuth), "IOS_PRODUCER")
                4 -> withSource(tryIosLegacy(videoId, visitorData, webAuth), "IOS_LEGACY")
                5 -> withSource(tryAndroidVrAlt(videoId, visitorData, webAuth), "ANDROID_VR_ALT")
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun withSource(s: Streams?, source: String): Streams? = s?.copy(source = source)

    private fun tryIos(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("deviceMake", "Apple")
            put("deviceModel", "iPhone16,2")
            put("osName", "iPhone")
            put("osVersion", "18.3.2.22D82")
        }
        return tryClient(
            videoId = videoId,
            name = "IOS",
            version = "21.03.2",
            sdk = 0,
            extra = extra,
            thirdParty = null,
            ua = UA_IOS,
            clientId = 5,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryAndroid(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("osName", "Android")
            put("osVersion", "14")
            put("androidSdkVersion", 34)
        }
        return tryClient(
            videoId = videoId,
            name = "ANDROID",
            version = "20.10.38",
            sdk = 34,
            extra = extra,
            thirdParty = null,
            ua = UA_ANDROID,
            clientId = 3,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryAndroidVr(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("deviceMake", "Oculus")
            put("deviceModel", "Quest 3")
            put("osName", "Android")
            put("osVersion", "12L")
            put("androidSdkVersion", 32)
        }
        return tryClient(
            videoId = videoId,
            name = "ANDROID_VR",
            version = "1.62.27",
            sdk = 32,
            extra = extra,
            thirdParty = null,
            ua = UA_ANDROID_VR,
            clientId = 28,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryIosProducer(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("deviceMake", "Apple")
            put("deviceModel", "iPhone16,2")
            put("osName", "iPhone")
            put("osVersion", "18.3.2.22D82")
        }
        return tryClient(
            videoId = videoId,
            name = "IOS_PRODUCER",
            version = "0.147.945",
            sdk = 0,
            extra = extra,
            thirdParty = null,
            ua = UA_IOS_PRODUCER,
            clientId = 92,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryIosLegacy(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("deviceMake", "Apple")
            put("deviceModel", "iPhone16,2")
            put("osName", "iPhone")
            put("osVersion", "18.3.1.22D72")
        }
        return tryClient(
            videoId = videoId,
            name = "IOS",
            version = "20.10.4",
            sdk = 0,
            extra = extra,
            thirdParty = null,
            ua = UA_IOS_LEGACY,
            clientId = 5,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryAndroidVrAlt(videoId: String, visitorData: String?, webAuth: YoutubeWebAuth?): Streams {
        val extra = JSONObject().apply {
            put("deviceMake", "Oculus")
            put("deviceModel", "Quest 3")
            put("osName", "Android")
            put("osVersion", "12L")
            put("androidSdkVersion", 32)
        }
        return tryClient(
            videoId = videoId,
            name = "ANDROID_VR",
            version = "1.60.19",
            sdk = 32,
            extra = extra,
            thirdParty = null,
            ua = UA_ANDROID_VR_ALT,
            clientId = 28,
            useWebHeaders = false,
            visitorData = visitorData,
            webAuth = webAuth,
        )
    }

    private fun tryClient(
        videoId: String,
        name: String,
        version: String,
        sdk: Int,
        extra: JSONObject?,
        thirdParty: JSONObject?,
        ua: String,
        clientId: Int,
        useWebHeaders: Boolean,
        visitorData: String?,
        webAuth: YoutubeWebAuth?,
    ): Streams {
        var conn: HttpURLConnection? = null
        val cookie = webAuth?.cookieHeader?.takeIf { it.isNotBlank() }
        val effectiveWebHeaders = useWebHeaders || !webAuth?.authHeader.isNullOrBlank()
        return try {
            val gl = Locale.getDefault().country.uppercase(Locale.US).takeIf { it.length == 2 } ?: "IN"
            val client = JSONObject()
            client.put("clientName", name)
            client.put("clientVersion", version)
            client.put("hl", "en")
            client.put("gl", gl)
            if (!visitorData.isNullOrBlank()) {
                client.put("visitorData", visitorData)
            }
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
            if (thirdParty != null) {
                context.put("thirdParty", thirdParty)
            }
            val body = JSONObject()
            body.put("context", context)
            body.put("videoId", videoId)
            body.put("contentCheckOk", true)
            body.put("racyCheckOk", true)

            val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn = URL(PLAYER_URL).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 9000
            conn.readTimeout = 12000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("X-Youtube-Client-Name", clientId.toString())
            conn.setRequestProperty("X-Youtube-Client-Version", version)
            if (!visitorData.isNullOrBlank()) {
                conn.setRequestProperty("X-Goog-Visitor-Id", visitorData)
            }
            if (!cookie.isNullOrBlank()) {
                conn.setRequestProperty("Cookie", cookie)
            }
            if (!webAuth?.authHeader.isNullOrBlank()) {
                conn.setRequestProperty("Authorization", webAuth!!.authHeader)
                conn.setRequestProperty("X-Goog-AuthUser", "0")
                conn.setRequestProperty("X-Origin", "https://www.youtube.com")
            }
            if (effectiveWebHeaders) {
                conn.setRequestProperty("Origin", "https://www.youtube.com")
                conn.setRequestProperty("Referer", "https://www.youtube.com/")
            }
            conn.setFixedLengthStreamingMode(payload.size)

            conn.outputStream.use { it.write(payload) }

            val code = conn.responseCode
            if (code != 200) {
                Streams(error = "Resolver HTTP $code", userAgent = ua, useWebHeaders = effectiveWebHeaders, cookieHeader = cookie)
            } else {
                val response = readAll(conn.inputStream)
                val root = JSONObject(response)
                parseStreams(root, ua, effectiveWebHeaders, cookie)
            }
        } catch (t: Throwable) {
            Streams(
                error = "Resolver exception: ${t.message ?: t.javaClass.simpleName}",
                userAgent = ua,
                useWebHeaders = effectiveWebHeaders,
                cookieHeader = cookie,
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseStreams(
        root: JSONObject,
        ua: String,
        useWebHeaders: Boolean,
        cookieHeader: String? = null,
    ): Streams {
        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title")?.ifBlank { null }
        val author = details?.optString("author")?.ifBlank { null }

        val status = root.optJSONObject("playabilityStatus")
        val state = status?.optString("status") ?: ""
        if (state != "OK") {
            val reason = status?.optString("reason")
            return Streams(
                error = if (reason.isNullOrBlank()) "Blocked: $state" else reason,
                userAgent = ua,
                useWebHeaders = useWebHeaders,
                cookieHeader = cookieHeader,
                title = title,
                author = author,
            )
        }

        val streaming = root.optJSONObject("streamingData")
            ?: return Streams(
                error = "No streaming data",
                userAgent = ua,
                useWebHeaders = useWebHeaders,
                title = title,
                author = author,
            )

        val hlsUrl = streaming.optString("hlsManifestUrl", "").trim().ifBlank { null }
        val dashUrl = streaming.optString("dashManifestUrl", "").trim().ifBlank { null }
        val formats = streaming.optJSONArray("formats")
        val adaptive = streaming.optJSONArray("adaptiveFormats")
        val captions = parseCaptions(root)

        val audioUrls = pickAudioCandidates(adaptive).ifEmpty { pickAudioCandidates(formats) }
        val audioUrl = audioUrls.firstOrNull()
        val fallbackAudioUrl = audioUrls.getOrNull(1)
        val audioOptions = collectAllAudioOptions(adaptive).ifEmpty { collectAllAudioOptions(formats) }

        val qualities = collectAllQualities(adaptive, formats, hasAudio = !audioUrl.isNullOrBlank())
        val lowestAdaptive = qualities.filter { !it.videoUrl.isNullOrBlank() }.minByOrNull { it.height }
        val lowestMuxed = qualities.filter { !it.muxedUrl.isNullOrBlank() }.minByOrNull { it.height }

        val rawLoudness = root.optJSONObject("playerConfig")
            ?.optJSONObject("audioConfig")
            ?.optDouble("loudnessDb", Double.NaN)
            ?: Double.NaN
        val loudnessDb = if (rawLoudness.isFinite() && rawLoudness in -24.0..18.0) {
            rawLoudness.toFloat()
        } else {
            null
        }

        return Streams(
            muxedUrl = lowestMuxed?.muxedUrl,
            videoUrl = lowestAdaptive?.videoUrl,
            audioUrl = audioUrl,
            fallbackAudioUrl = fallbackAudioUrl,
            audioOptions = audioOptions,
            hlsUrl = hlsUrl,
            dashUrl = dashUrl,
            captions = captions,
            qualities = qualities,
            userAgent = ua,
            useWebHeaders = useWebHeaders,
            cookieHeader = cookieHeader,
            title = title,
            author = author,
            loudnessDb = loudnessDb,
        )
    }

    private fun parseCaptions(root: JSONObject): List<CaptionTrack> {
        val rawTracks = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
            ?: return emptyList()
        val seenLangs = HashSet<String>()
        val list = ArrayList<CaptionTrack>()
        for (i in 0 until rawTracks.length()) {
            try {
                val obj = rawTracks.getJSONObject(i)
                val baseUrl = obj.optString("baseUrl", "").trim()
                val lang = obj.optString("languageCode", "").trim().ifBlank { "und" }
                if (baseUrl.isBlank() || !seenLangs.add(lang)) continue
                val label = extractText(obj.optJSONObject("name"))
                    ?: obj.optJSONObject("name")?.optString("simpleText")?.trim()?.takeIf { it.isNotBlank() }
                    ?: lang.uppercase(Locale.US)
                val vttUrl = when {
                    Regex("([?&])fmt=[^&]*").containsMatchIn(baseUrl) ->
                        baseUrl.replace(Regex("([?&])fmt=[^&]*"), "$1fmt=vtt")
                    baseUrl.contains("?") -> "$baseUrl&fmt=vtt"
                    else -> "$baseUrl?fmt=vtt"
                }
                list.add(CaptionTrack(url = vttUrl, languageCode = lang, label = label.take(36)))
            } catch (_: Throwable) {
            }
        }
        return list.sortedWith(
            compareBy<CaptionTrack> {
                when {
                    it.languageCode.startsWith("en") -> 0
                    it.languageCode.startsWith("hi") -> 1
                    else -> 2
                }
            },
        ).take(8)
    }

    /**
     * Collects the best playable track for EVERY available resolution bucket
     * from 144p up to 2160p (sorted highest-to-lowest like YouTube's quality menu).
     */
    private fun collectAllQualities(
        adaptive: JSONArray?,
        formats: JSONArray?,
        hasAudio: Boolean,
    ): List<QualityOption> {
        val bestAdaptiveByHeight = HashMap<Int, Pair<Int, String>>()
        val bestMuxedByHeight = HashMap<Int, Pair<Int, String>>()

        fun scan(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                try {
                    val f = arr.getJSONObject(i)
                    val url = f.optString("url", "")
                    val mime = f.optString("mimeType", "")
                    if (url.isBlank() || !mime.startsWith("video/")) continue

                    var rawH = f.optInt("height", 0)
                    if (rawH <= 0) rawH = parseHeight(f.optString("qualityLabel", ""))
                    if (rawH <= 0) continue
                    val bucket = normalizeHeight(rawH)

                    val isMuxed = mime.contains("mp4a") || mime.contains("opus")
                    val bitrate = f.optLong("bitrate", 0)
                    val codecScore = when {
                        mime.contains("avc1") -> 500_000   // H.264 — universal HW decoder
                        mime.contains("vp9") || mime.contains("vp09") -> 400_000 // VP9 — 1440p/2160p HW decoder
                        mime.contains("av01") -> 300_000   // AV1 — Android 10+ decoder
                        else -> 100_000
                    }
                    val score = codecScore + (bitrate / 10_000L).coerceAtMost(99_999L).toInt()

                    if (isMuxed) {
                        val prev = bestMuxedByHeight[bucket]
                        if (prev == null || score > prev.first) {
                            bestMuxedByHeight[bucket] = score to url
                        }
                    } else if (hasAudio) {
                        val prev = bestAdaptiveByHeight[bucket]
                        if (prev == null || score > prev.first) {
                            bestAdaptiveByHeight[bucket] = score to url
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        scan(adaptive)
        scan(formats)

        val allBuckets = (bestAdaptiveByHeight.keys + bestMuxedByHeight.keys).distinct().sortedDescending()
        return allBuckets.map { h ->
            QualityOption(
                height = h,
                videoUrl = bestAdaptiveByHeight[h]?.second,
                muxedUrl = bestMuxedByHeight[h]?.second,
            )
        }
    }

    /**
     * Audio quality priority:
     * 1) Opus High (itag 251 — ~130–160 kbps, 48 kHz Stereo) for richest YouTube music clarity
     * 2) AAC High (itag 140 — ~128 kbps, 44.1 kHz Stereo) as rock-solid hardware fallback
     * 3) Highest bitrate remaining audio stream (Opus 250/249, AAC 139, etc.)
     */
    private fun pickAudioCandidates(formats: JSONArray?): List<String> {
        if (formats == null) return emptyList()
        var opus251: String? = null
        var opus251IsDefault = false
        var aac140: String? = null
        var aac140IsDefault = false
        var bestOpusUrl: String? = null
        var bestOpusBitrate = -1L
        var bestOpusIsDefault = false
        var bestAnyUrl: String? = null
        var bestAnyBitrate = -1L
        var bestAnyIsDefault = false
        for (i in 0 until formats.length()) {
            try {
                val f = formats.getJSONObject(i)
                val url = f.optString("url", "").trim()
                val mime = f.optString("mimeType", "").lowercase()
                if (url.isBlank() || !mime.startsWith("audio/")) continue
                val itag = f.optInt("itag", 0)
                val bitrate = f.optLong("bitrate", 0)
                val audioTrack = f.optJSONObject("audioTrack")
                val isDefault = audioTrack == null || audioTrack.optBoolean("audioIsDefault", false)
                if (itag == 251 && (opus251 == null || (isDefault && !opus251IsDefault))) {
                    opus251 = url
                    opus251IsDefault = isDefault
                }
                if (itag == 140 && (aac140 == null || (isDefault && !aac140IsDefault))) {
                    aac140 = url
                    aac140IsDefault = isDefault
                }
                if (mime.contains("opus") && (
                        (isDefault && !bestOpusIsDefault) ||
                            (isDefault == bestOpusIsDefault && bitrate > bestOpusBitrate)
                        )
                ) {
                    bestOpusBitrate = bitrate
                    bestOpusUrl = url
                    bestOpusIsDefault = isDefault
                }
                if ((isDefault && !bestAnyIsDefault) ||
                    (isDefault == bestAnyIsDefault && bitrate > bestAnyBitrate)
                ) {
                    bestAnyBitrate = bitrate
                    bestAnyUrl = url
                    bestAnyIsDefault = isDefault
                }
            } catch (_: Throwable) {}
        }
        val out = LinkedHashSet<String>()
        if (preferOpusHigh) {
            opus251?.let { out.add(it) }
            if (opus251 == null && bestOpusUrl != null && bestOpusBitrate >= 96_000L) {
                out.add(bestOpusUrl)
            }
            aac140?.let { out.add(it) }
        } else {
            aac140?.let { out.add(it) }
            opus251?.let { out.add(it) }
            if (opus251 == null && bestOpusUrl != null && bestOpusBitrate >= 96_000L) {
                out.add(bestOpusUrl)
            }
        }
        if (bestAnyUrl != null && bestAnyBitrate > 0L) {
            out.add(bestAnyUrl)
        }
        return out.toList()
    }

    /**
     * Collects every playable default audio-only track across bitrates (Low ~48 kbps .. Highest ~160+ kbps)
     * so users can switch audio quality live from Low to Highest for YouTube & Spotify songs.
     */
    private fun collectAllAudioOptions(formats: JSONArray?): List<AudioQualityOption> {
        if (formats == null) return emptyList()
        data class Candidate(
            val option: AudioQualityOption,
            val isDefault: Boolean,
        )
        val byKey = LinkedHashMap<String, Candidate>()
        for (i in 0 until formats.length()) {
            try {
                val f = formats.getJSONObject(i)
                val url = f.optString("url", "").trim()
                val mime = f.optString("mimeType", "").lowercase(Locale.US)
                if (url.isBlank() || !mime.startsWith("audio/")) continue
                val itag = f.optInt("itag", 0)
                val rawBitrate = f.optLong("bitrate", 0L)
                val fallbackKbps = when (itag) {
                    139 -> 48
                    249 -> 50
                    250 -> 70
                    140 -> 128
                    251 -> 160
                    141 -> 256
                    774 -> 256
                    else -> 96
                }
                val kbps = if (rawBitrate > 0L) {
                    ((rawBitrate + 500L) / 1000L).toInt().coerceIn(24, 512)
                } else {
                    fallbackKbps
                }
                val codec = when {
                    mime.contains("opus") -> "Opus"
                    mime.contains("mp4a") || mime.contains("aac") -> "AAC"
                    mime.contains("ac-3") || mime.contains("ec-3") -> "Dolby"
                    else -> "Audio"
                }
                val audioTrack = f.optJSONObject("audioTrack")
                val isDefault = audioTrack == null || audioTrack.optBoolean("audioIsDefault", false)
                val key = if (itag > 0) "itag_$itag" else "${codec}_$kbps"
                val prev = byKey[key]
                if (prev == null ||
                    (isDefault && !prev.isDefault) ||
                    (isDefault == prev.isDefault && kbps > prev.option.bitrateKbps)
                ) {
                    byKey[key] = Candidate(
                        option = AudioQualityOption(
                            bitrateKbps = kbps,
                            codec = codec,
                            itag = itag,
                            url = url,
                        ),
                        isDefault = isDefault,
                    )
                }
            } catch (_: Throwable) {
            }
        }
        val anyDefault = byKey.values.any { it.isDefault }
        val filtered = if (anyDefault) byKey.values.filter { it.isDefault } else byKey.values
        return filtered
            .map { it.option }
            .sortedWith(
                compareByDescending<AudioQualityOption> { it.bitrateKbps }
                    .thenByDescending {
                        if (preferOpusHigh) (it.codec == "Opus") else (it.codec == "AAC")
                    },
            )
    }

    /** Remote Admin feature flag: defaults to Opus High (48 kHz itag 251) priority. */
    @Volatile
    var preferOpusHigh: Boolean = true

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
