package com.watchparty.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

enum class SpotifyLinkType { TRACK, PLAYLIST, ALBUM, EPISODE, SHORT }

data class ParsedSpotifyLink(
    val type: SpotifyLinkType,
    val id: String,
    val matchedUrl: String,
) {
    val isCollection: Boolean
        get() = type == SpotifyLinkType.PLAYLIST || type == SpotifyLinkType.ALBUM
}

data class SpotifyTrackMeta(
    val title: String,
    val artists: String,
    val durationMs: Long = 0L,
    val spotifyId: String = "",
) {
    val displayLabel: String
        get() = if (artists.isNotBlank()) "$title — $artists" else title
}

data class SpotifyCollectionResult(
    val collectionTitle: String? = null,
    val tracks: List<SpotifyTrackMeta> = emptyList(),
)

data class MatchedSpotifyTrack(
    val videoId: String,
    val displayTitle: String,
)

data class MusicSearchResult(
    val videoId: String,
    val title: String,
    val subtitle: String,
)

data class FeaturedSpotifyPlaylist(
    val title: String,
    val subtitle: String,
    val playlistId: String,
) {
    fun toParsedLink(): ParsedSpotifyLink = ParsedSpotifyLink(
        type = SpotifyLinkType.PLAYLIST,
        id = playlistId,
        matchedUrl = "https://open.spotify.com/playlist/$playlistId",
    )
}

/**
 * Resolves public Spotify track, album, playlist, episode, and short share links
 * (`open.spotify.com/...`, `spotify.link/...`, `spoti.fi/...`) without requiring
 * Spotify login or Premium, powers live native song search via YouTube Music
 * InnerTube, and matches Spotify tracks to official audio/video streams for
 * 100% synced ExoPlayer playback.
 */
object SpotifyResolver {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val YTM_SONGS_FILTER_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"

    val featuredPlaylists: List<FeaturedSpotifyPlaylist> = listOf(
        FeaturedSpotifyPlaylist("Top 50 India", "Spotify India Chart", "37i9dQZEVXbLZ52XmnySJg"),
        FeaturedSpotifyPlaylist("Hot Hits Hindi", "Bollywood & Hindi", "37i9dQZF1DX0XUfTFmNBRM"),
        FeaturedSpotifyPlaylist("Punjabi 101", "Punjabi Bangers", "37i9dQZF1DX5cZuAHLNjGz"),
        FeaturedSpotifyPlaylist("New Music Hindi", "Fresh Releases", "37i9dQZF1DXd8cOUiye1o2"),
        FeaturedSpotifyPlaylist("Today's Top Hits", "Global Pop Hits", "37i9dQZF1DXcBWIGoYBM5M"),
        FeaturedSpotifyPlaylist("Lofi Beats", "Chill & Study", "37i9dQZF1DWWQRwui0ExPn"),
    )

    private val SPOTIFY_URL_REGEX = Regex(
        "(?:https?://)?(?:open\\.spotify\\.com(?:/intl-[a-z]{2}(?:-[a-z]{2})?)?/(?:embed/)?(?:track|playlist|album|episode)/[A-Za-z0-9]+|(?:spotify\\.link|spoti\\.fi)/[A-Za-z0-9_-]+)\\S*",
        RegexOption.IGNORE_CASE,
    )

    private val CANONICAL_PATH_REGEX = Regex(
        "open\\.spotify\\.com(?:/intl-[a-z]{2}(?:-[a-z]{2})?)?(?:/embed)?/(track|playlist|album|episode)/([A-Za-z0-9]{10,32})",
        RegexOption.IGNORE_CASE,
    )

    private val NEXT_DATA_REGEX = Regex(
        """<script\s+id="__NEXT_DATA__"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private val matchCacheLock = Any()
    private val trackMatchCache = LinkedHashMap<String, MatchedSpotifyTrack>(128, 0.75f, true)
    private val playlistCache = LinkedHashMap<String, SpotifyCollectionResult>(24, 0.75f, true)

    fun parseSpotifyLink(input: String): ParsedSpotifyLink? {
        val m = SPOTIFY_URL_REGEX.find(input) ?: return null
        val rawUrl = m.value.trimEnd('.', ',', ')', ']', '>', '"', '\'')
        val canonical = CANONICAL_PATH_REGEX.find(rawUrl)
        if (canonical != null) {
            val kind = when (canonical.groupValues[1].lowercase()) {
                "track" -> SpotifyLinkType.TRACK
                "playlist" -> SpotifyLinkType.PLAYLIST
                "album" -> SpotifyLinkType.ALBUM
                "episode" -> SpotifyLinkType.EPISODE
                else -> return null
            }
            val id = canonical.groupValues[2]
            return ParsedSpotifyLink(type = kind, id = id, matchedUrl = rawUrl)
        }
        return ParsedSpotifyLink(
            type = SpotifyLinkType.SHORT,
            id = rawUrl.substringAfterLast('/').substringBefore('?'),
            matchedUrl = rawUrl,
        )
    }

    /** Expands `spotify.link` / `spoti.fi` short URLs to a canonical `open.spotify.com` link. */
    fun expandIfShort(link: ParsedSpotifyLink): ParsedSpotifyLink {
        if (link.type != SpotifyLinkType.SHORT) return link
        val target = if (link.matchedUrl.startsWith("http", ignoreCase = true)) {
            link.matchedUrl
        } else {
            "https://${link.matchedUrl}"
        }
        var current = target
        repeat(5) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = 6000
                    readTimeout = 7000
                    setRequestProperty("User-Agent", UA)
                }
                val code = conn.responseCode
                val loc = conn.getHeaderField("Location")?.trim()
                if (code in 300..399 && !loc.isNullOrBlank()) {
                    current = URL(URL(current), loc).toString()
                    parseSpotifyLink(current)?.takeIf { it.type != SpotifyLinkType.SHORT }?.let {
                        return it.copy(matchedUrl = link.matchedUrl)
                    }
                } else {
                    if (code == 200) {
                        val body = readBody(conn)
                        parseSpotifyLink(body)?.takeIf { it.type != SpotifyLinkType.SHORT }?.let {
                            return it.copy(matchedUrl = link.matchedUrl)
                        }
                    }
                    return link
                }
            } catch (_: Throwable) {
                return link
            } finally {
                conn?.disconnect()
            }
        }
        return link
    }

    /** Fetches metadata for a Spotify track, episode, playlist, or album via public embed JSON. */
    fun fetchMetadata(rawLink: ParsedSpotifyLink, maxTracks: Int = 25): SpotifyCollectionResult {
        val link = expandIfShort(rawLink)
        if (link.type == SpotifyLinkType.SHORT) return SpotifyCollectionResult()
        val limit = maxTracks.coerceIn(1, 50)
        val cacheKey = "${link.type.name}:${link.id}:$limit"
        synchronized(matchCacheLock) {
            playlistCache[cacheKey]?.let { return it }
        }

        val pathSegment = when (link.type) {
            SpotifyLinkType.TRACK -> "track"
            SpotifyLinkType.PLAYLIST -> "playlist"
            SpotifyLinkType.ALBUM -> "album"
            SpotifyLinkType.EPISODE -> "episode"
            SpotifyLinkType.SHORT -> return SpotifyCollectionResult()
        }
        val embedUrl = "https://open.spotify.com/embed/$pathSegment/${link.id}"
        val html = httpGet(embedUrl)
        if (!html.isNullOrBlank()) {
            val nextJson = NEXT_DATA_REGEX.find(html)?.groupValues?.getOrNull(1)
            if (!nextJson.isNullOrBlank()) {
                val parsed = parseEmbedEntity(nextJson, link, limit)
                if (parsed.tracks.isNotEmpty()) {
                    synchronized(matchCacheLock) {
                        if (playlistCache.size > 24) {
                            val it = playlistCache.entries.iterator()
                            if (it.hasNext()) {
                                it.next()
                                it.remove()
                            }
                        }
                        playlistCache[cacheKey] = parsed
                    }
                    return parsed
                }
            }
        }

        // Fallback for single tracks: Spotify public oEmbed endpoint
        if (link.type == SpotifyLinkType.TRACK || link.type == SpotifyLinkType.EPISODE) {
            val oembedUrl = "https://open.spotify.com/oembed?url=" +
                URLEncoder.encode("https://open.spotify.com/$pathSegment/${link.id}", "UTF-8")
            val body = httpGet(oembedUrl)
            if (!body.isNullOrBlank()) {
                try {
                    val obj = JSONObject(body)
                    val title = cleanText(obj.optString("title", ""))
                    if (title.isNotBlank()) {
                        return SpotifyCollectionResult(
                            collectionTitle = title,
                            tracks = listOf(SpotifyTrackMeta(title = title, artists = "", spotifyId = link.id)),
                        )
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return SpotifyCollectionResult()
    }

    /**
     * Live native song search powered by YouTube Music InnerTube (studio-clean songs,
     * zero ads/DRM/login, instant videoId for direct synced playback), with regular
     * YouTube fallback.
     */
    fun searchMusicSongs(query: String, limit: Int = 18): List<MusicSearchResult> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()
        val ytm = searchYoutubeMusicSongs(clean, limit = limit)
        if (ytm.isNotEmpty()) {
            return ytm.map {
                MusicSearchResult(
                    videoId = it.videoId,
                    title = it.title,
                    subtitle = it.channel,
                )
            }
        }
        val ytFallback = searchYoutubeInnerTube("$clean song")
        return ytFallback.take(limit).map { c ->
            val sub = buildString {
                if (c.channel.isNotBlank()) append(c.channel)
                if (c.durationSec != null && c.durationSec > 0L) {
                    if (isNotEmpty()) append(" • ")
                    append(formatSec(c.durationSec))
                }
            }
            MusicSearchResult(
                videoId = c.videoId,
                title = c.title,
                subtitle = sub,
            )
        }
    }

    /** Searches YouTube directly for an exact video/song title when replaying song history. */
    fun searchYoutubeVideos(query: String, limit: Int = 5): List<MusicSearchResult> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()
        return searchYoutubeInnerTube(clean).take(limit).map { c ->
            MusicSearchResult(
                videoId = c.videoId,
                title = c.title,
                subtitle = c.channel,
            )
        }
    }

    private fun parseEmbedEntity(
        nextDataRaw: String,
        link: ParsedSpotifyLink,
        maxTracks: Int,
    ): SpotifyCollectionResult {
        return try {
            val root = JSONObject(nextDataRaw)
            val entity = root
                .optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?.optJSONObject("state")
                ?.optJSONObject("data")
                ?.optJSONObject("entity")
                ?: return SpotifyCollectionResult()

            val entityName = cleanText(entity.optString("name", "").ifBlank { entity.optString("title", "") })

            if (link.type == SpotifyLinkType.TRACK || link.type == SpotifyLinkType.EPISODE) {
                val artistsArr = entity.optJSONArray("artists")
                val artists = extractArtists(artistsArr).ifBlank {
                    cleanText(entity.optString("subtitle", ""))
                }
                val durationMs = entity.optLong("duration", 0L).coerceAtLeast(0L)
                if (entityName.isBlank()) return SpotifyCollectionResult()
                return SpotifyCollectionResult(
                    collectionTitle = entityName,
                    tracks = listOf(
                        SpotifyTrackMeta(
                            title = entityName,
                            artists = artists,
                            durationMs = durationMs,
                            spotifyId = link.id,
                        ),
                    ),
                )
            }

            val trackList = entity.optJSONArray("trackList") ?: return SpotifyCollectionResult()
            val out = ArrayList<SpotifyTrackMeta>(minOf(trackList.length(), maxTracks))
            for (i in 0 until trackList.length()) {
                if (out.size >= maxTracks) break
                val item = trackList.optJSONObject(i) ?: continue
                val title = cleanText(item.optString("title", "").ifBlank { item.optString("name", "") })
                if (title.isBlank()) continue
                val subtitle = cleanText(item.optString("subtitle", ""))
                val durationMs = item.optLong("duration", 0L).coerceAtLeast(0L)
                val uri = item.optString("uri", "")
                val tid = uri.substringAfterLast(':', "").take(32)
                out.add(
                    SpotifyTrackMeta(
                        title = title,
                        artists = subtitle,
                        durationMs = durationMs,
                        spotifyId = tid,
                    ),
                )
            }
            SpotifyCollectionResult(
                collectionTitle = entityName.ifBlank { null },
                tracks = out,
            )
        } catch (_: Throwable) {
            SpotifyCollectionResult()
        }
    }

    private fun extractArtists(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        val names = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val n = cleanText(arr.optJSONObject(i)?.optString("name", "").orEmpty())
            if (n.isNotBlank()) names.add(n)
        }
        return names.take(3).joinToString(", ")
    }

    /** Matches a single Spotify track to the best official YouTube audio/video ID. */
    fun matchTrackToYoutube(track: SpotifyTrackMeta): MatchedSpotifyTrack? {
        val cacheKey = track.spotifyId.ifBlank { "${track.title}|${track.artists}".lowercase() }
        synchronized(matchCacheLock) {
            trackMatchCache[cacheKey]?.let { return it }
        }

        val primaryArtist = track.artists.split(',', '&').firstOrNull()?.trim().orEmpty()
        val baseQuery = buildString {
            append(track.title)
            if (primaryArtist.isNotBlank()) {
                append(' ')
                append(primaryArtist)
            }
        }.trim()

        // 1. Prefer YouTube Music official studio Songs search first
        var candidates = searchYoutubeMusicSongs(baseQuery, limit = 8)
        // 2. Fallback to regular YouTube search
        if (candidates.isEmpty()) {
            candidates = searchYoutubeInnerTube("$baseQuery official audio")
        }
        if (candidates.isEmpty() && primaryArtist.isNotBlank()) {
            candidates = searchYoutubeInnerTube(baseQuery)
        }
        if (candidates.isEmpty()) {
            candidates = searchYoutubeInnerTube(track.title)
        }

        val best = pickBestCandidate(track, candidates) ?: return null
        val matched = MatchedSpotifyTrack(
            videoId = best.videoId,
            displayTitle = track.displayLabel.take(120),
        )
        synchronized(matchCacheLock) {
            if (trackMatchCache.size > 200) {
                val it = trackMatchCache.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            trackMatchCache[cacheKey] = matched
        }
        return matched
    }

    /** Matches a list of Spotify tracks in parallel (preserving exact playlist order). */
    fun matchTracksParallel(tracks: List<SpotifyTrackMeta>): List<MatchedSpotifyTrack> {
        if (tracks.isEmpty()) return emptyList()
        if (tracks.size == 1) {
            return listOfNotNull(matchTrackToYoutube(tracks.first()))
        }
        val pool = Executors.newFixedThreadPool(minOf(4, tracks.size))
        return try {
            val tasks = tracks.map { track ->
                Callable {
                    try {
                        matchTrackToYoutube(track)
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            val futures = pool.invokeAll(tasks, 20L, java.util.concurrent.TimeUnit.SECONDS)
            val seen = HashSet<String>()
            val results = ArrayList<MatchedSpotifyTrack>(tracks.size)
            for (f in futures) {
                if (f.isCancelled) continue
                val item = try {
                    f.get()
                } catch (_: Throwable) {
                    null
                }
                if (item != null && seen.add(item.videoId)) {
                    results.add(item)
                }
            }
            results
        } finally {
            pool.shutdownNow()
        }
    }

    private data class YtSearchCandidate(
        val videoId: String,
        val title: String,
        val channel: String,
        val durationSec: Long?,
        val fromYtmSongs: Boolean = false,
    )

    private fun searchYoutubeMusicSongs(query: String, limit: Int): List<YtSearchCandidate> {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Origin", "https://music.youtube.com")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            val bodyJson = JSONObject().apply {
                put(
                    "context",
                    JSONObject().apply {
                        put(
                            "client",
                            JSONObject().apply {
                                put("clientName", "WEB_REMIX")
                                put("clientVersion", "1.20250401.01.00")
                                put("hl", "en")
                                put("gl", "IN")
                            },
                        )
                    },
                )
                put("query", query)
                put("params", YTM_SONGS_FILTER_PARAMS)
            }.toString()
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyJson) }
            if (conn.responseCode !in 200..299) return emptyList()
            val raw = readBody(conn)
            val root = JSONObject(raw)
            val results = ArrayList<YtSearchCandidate>(limit)
            collectYtmSongs(root, results, max = limit)
            results
        } catch (_: Throwable) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    private fun collectYtmSongs(node: Any?, out: MutableList<YtSearchCandidate>, max: Int) {
        if (node == null || out.size >= max) return
        when (node) {
            is JSONObject -> {
                val item = node.optJSONObject("musicResponsiveListItemRenderer")
                if (item != null) {
                    val vid = item.optJSONObject("playlistItemData")?.optString("videoId", "").orEmpty().trim()
                    if (vid.length == 11 && out.none { it.videoId == vid }) {
                        val flexCols = item.optJSONArray("flexColumns")
                        val title = flexCols?.optJSONObject(0)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.let { extractRunsText(it) }
                            .orEmpty()
                        val subtitle = flexCols?.optJSONObject(1)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.let { extractRunsText(it) }
                            .orEmpty()
                        val durSec = subtitle.split('•').lastOrNull()?.let { parseDurationSeconds(it) }
                        if (title.isNotBlank()) {
                            out.add(
                                YtSearchCandidate(
                                    videoId = vid,
                                    title = title,
                                    channel = subtitle,
                                    durationSec = durSec,
                                    fromYtmSongs = true,
                                ),
                            )
                        }
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < max) {
                    val k = keys.next()
                    collectYtmSongs(node.opt(k), out, max)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= max) break
                    collectYtmSongs(node.opt(i), out, max)
                }
            }
        }
    }

    private fun searchYoutubeInnerTube(query: String): List<YtSearchCandidate> {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            val bodyJson = JSONObject().apply {
                put(
                    "context",
                    JSONObject().apply {
                        put(
                            "client",
                            JSONObject().apply {
                                put("clientName", "WEB")
                                put("clientVersion", "2.20250401.00.00")
                                put("hl", "en")
                                put("gl", "IN")
                            },
                        )
                    },
                )
                put("query", query)
            }.toString()
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyJson) }
            if (conn.responseCode !in 200..299) return emptyList()
            val raw = readBody(conn)
            val root = JSONObject(raw)
            val results = ArrayList<YtSearchCandidate>(10)
            collectVideoRenderers(root, results, max = 10)
            results
        } catch (_: Throwable) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    private fun collectVideoRenderers(node: Any?, out: MutableList<YtSearchCandidate>, max: Int) {
        if (node == null || out.size >= max) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val vid = vr.optString("videoId", "").trim()
                    if (vid.length == 11 && out.none { it.videoId == vid }) {
                        val title = extractRunsText(vr.optJSONObject("title"))
                        val channel = extractRunsText(vr.optJSONObject("ownerText"))
                            .ifBlank { extractRunsText(vr.optJSONObject("longBylineText")) }
                        val lenText = vr.optJSONObject("lengthText")?.optString("simpleText", "").orEmpty()
                        out.add(
                            YtSearchCandidate(
                                videoId = vid,
                                title = title,
                                channel = channel,
                                durationSec = parseDurationSeconds(lenText),
                            ),
                        )
                    }
                    return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < max) {
                    val k = keys.next()
                    collectVideoRenderers(node.opt(k), out, max)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= max) break
                    collectVideoRenderers(node.opt(i), out, max)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "").trim()
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        return sb.toString().trim()
    }

    private fun parseDurationSeconds(text: String): Long? {
        val clean = text.trim()
        if (clean.isBlank() || !clean.contains(':')) return null
        val parts = clean.split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            else -> null
        }
    }

    private fun formatSec(sec: Long): String {
        val m = sec / 60L
        val s = sec % 60L
        return "$m:${s.toString().padStart(2, '0')}"
    }

    private fun pickBestCandidate(
        track: SpotifyTrackMeta,
        candidates: List<YtSearchCandidate>,
    ): YtSearchCandidate? {
        if (candidates.isEmpty()) return null
        val targetTitle = track.title.lowercase()
        val targetArtists = track.artists.lowercase()
            .split(',', '&')
            .map { it.trim() }
            .filter { it.length >= 2 }
        val targetSec = if (track.durationMs > 5_000L) track.durationMs / 1000L else null

        val badKeywords = listOf(
            "reaction", "karaoke", "8d audio", "slowed", "reverb",
            "nightcore", "cover", "instrumental", "tutorial", "piano version",
            "1 hour", "10 hours", "full album", "jukebox",
        )

        var best: YtSearchCandidate? = null
        var bestScore = Int.MIN_VALUE

        candidates.forEachIndexed { idx, c ->
            val t = c.title.lowercase()
            val ch = c.channel.lowercase()
            var score = (10 - idx) * 2
            if (c.fromYtmSongs) score += 20

            if (ch.endsWith("- topic") || ch.contains("vevo")) score += 26
            if (t.contains("official audio")) score += 24
            else if (t.contains("official music video") || t.contains("official video")) score += 16
            else if (t.contains("audio") || t.contains("lyrics")) score += 8

            if (targetArtists.any { a -> ch.contains(a) || t.contains(a) }) score += 15
            val titleTokens = targetTitle.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
            if (titleTokens.isNotEmpty()) {
                val hits = titleTokens.count { t.contains(it) }
                score += (hits * 14) / titleTokens.size
            }

            if (targetSec != null && c.durationSec != null) {
                val diff = kotlin.math.abs(c.durationSec - targetSec)
                when {
                    diff <= 5L -> score += 28
                    diff <= 15L -> score += 18
                    diff <= 35L -> score += 6
                    diff > 180L -> score -= 45
                    else -> score -= 12
                }
            } else if (c.durationSec != null && c.durationSec > 900L && !targetTitle.contains("mix")) {
                score -= 35
            }

            for (bad in badKeywords) {
                if (t.contains(bad) && !targetTitle.contains(bad)) {
                    score -= 30
                }
            }
            if (t.contains("live") && !targetTitle.contains("live")) {
                score -= 14
            }

            if (score > bestScore) {
                bestScore = score
                best = c
            }
        }
        return best
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            if (conn.responseCode in 200..299) readBody(conn) else null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readBody(conn: HttpURLConnection): String {
        val stream = conn.inputStream ?: return ""
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }

    private fun cleanText(s: String): String =
        s.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
}
