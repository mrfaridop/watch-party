package com.watchparty.app.core.dj

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs

data class DjSubtitleCue(
    val startMs: Long,
    val text: String,
)

data class DjSubtitleResult(
    val cues: List<DjSubtitleCue>,
    val source: String, // "YouTube" | "LRCLIB" | ""
)

/**
 * Fetches timestamped cues for the Manual Mix Deck so users can tap any lyric/subtitle line
 * on Deck A or Deck B to jump straight to that timestamp.
 *
 * 1) Tries YouTube WebVTT captions first (HTTPS Google/YouTube hosts only, no cookies, safe redirects).
 * 2) If missing/empty, falls back to LRCLIB (`https://lrclib.net/api/search`) synced LRC lyrics,
 *    with a 2 MB JSON cap (popular Hindi searches return 300–900 KB), gzip handling,
 *    multi-query smart fallback (incl. Devanagari -> Latin), and duration-closest matching.
 *
 * Note: Applies automatically to BOTH YouTube and Spotify tracks (Spotify songs play via resolved
 * YouTube Music metadata with clean English titles).
 */
object DjSubtitleCueLoader {
    private const val MAX_VTT_BYTES = 256 * 1024
    private const val MAX_JSON_BYTES = 2 * 1024 * 1024
    private const val MAX_CUES = 280
    private const val MAX_CACHE_ENTRIES = 24
    private const val USER_AGENT = "WatchParty/1.1.41 (Android)"

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, DjSubtitleResult>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DjSubtitleResult>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    // All literal closing ']' and '}' outside character classes MUST be escaped for Android ICU regex.
    private val VTT_TIME_REGEX = Regex("""(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->""")
    private val LRC_TIME_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?\]""")
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val SPACE_REGEX = Regex("""\s+""")
    private val BRACKET_NOISE_REGEX = Regex("""\([^)]*\)|\[[^\]]*\]|\{[^}]*\}""")
    private val TITLE_NOISE_REGEX = Regex(
        """\b(official\s*(music\s*)?(video|audio|lyric(al)?|visualizer)|full\s*(video|audio|song)|lyrical(\s*video)?|video\s*song|hd|4k|8d|slowed|reverb|remastered|bass\s*boosted|status|shorts?|mp3|jukebox|ft\.?|feat\.?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LEADING_FILLER_REGEX = Regex("""^(o|oh|ae|ey|aye|hey|are|ye)\s+""", RegexOption.IGNORE_CASE)
    private val NON_WORD_SPLIT_REGEX = Regex("""\s*(?:\|\||\||–|—| - |:|/)\s*""")
    private val HAS_DEVANAGARI_REGEX = Regex("""[\u0900-\u097F]""")
    private val LATIN_WORD_CLEAN_REGEX = Regex("""[^A-Za-z0-9' ]+""")

    private fun isAllowedCaptionHost(urlStr: String): Boolean {
        val uri = try { URI(urlStr) } catch (_: Throwable) { return false }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "googlevideo.com" ||
            host.endsWith(".googlevideo.com") ||
            host == "google.com" ||
            host.endsWith(".google.com")
    }

    suspend fun fetchCuesWithFallback(
        captionUrl: String?,
        trackTitle: String,
        trackDurationMs: Long = 0L,
    ): DjSubtitleResult {
        val cleanUrl = captionUrl?.trim().orEmpty()
        val queries = buildSearchQueries(trackTitle)
        val cacheKey = "$cleanUrl|${queries.firstOrNull().orEmpty()}"
        if (cleanUrl.isEmpty() && queries.isEmpty()) return DjSubtitleResult(emptyList(), "")
        synchronized(lock) {
            cache[cacheKey]?.let { return it }
        }

        val result = withContext(Dispatchers.IO) {
            if (cleanUrl.isNotEmpty()) {
                val ytCues = fetchYoutubeVtt(cleanUrl)
                if (ytCues.isNotEmpty()) {
                    return@withContext DjSubtitleResult(ytCues, "YouTube")
                }
            }
            for (q in queries) {
                val lrcCues = fetchLrclibSyncedLyrics(q, trackDurationMs)
                if (lrcCues.isNotEmpty()) {
                    return@withContext DjSubtitleResult(lrcCues, "LRCLIB")
                }
            }
            DjSubtitleResult(emptyList(), "")
        }

        if (result.cues.isNotEmpty()) {
            synchronized(lock) { cache[cacheKey] = result }
        }
        return result
    }

    private fun fetchYoutubeVtt(initialUrl: String): List<DjSubtitleCue> {
        var current = initialUrl
        for (hop in 0..2) {
            if (!isAllowedCaptionHost(current)) return emptyList()
            val conn = try {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 5_000
                    readTimeout = 6_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/vtt,text/plain;q=0.9,*/*;q=0.1")
                }
            } catch (_: Throwable) {
                return emptyList()
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (loc.isEmpty()) return emptyList()
                    current = try { URL(URL(current), loc).toString() } catch (_: Throwable) { return emptyList() }
                    continue
                }
                if (code !in 200..299) return emptyList()
                val raw = readCappedUtf8(conn, MAX_VTT_BYTES)
                return parseVtt(raw)
            } catch (_: Throwable) {
                return emptyList()
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        }
        return emptyList()
    }

    private fun fetchLrclibSyncedLyrics(query: String, trackDurationMs: Long): List<DjSubtitleCue> {
        val encoded = try { URLEncoder.encode(query, Charsets.UTF_8.name()) } catch (_: Throwable) { return emptyList() }
        val url = "https://lrclib.net/api/search?q=$encoded"
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 8_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Encoding", "gzip")
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        try {
            if (conn.responseCode !in 200..299) return emptyList()
            val body = readCappedUtf8(conn, MAX_JSON_BYTES)
            if (body.length < 3) return emptyList()
            val arr = JSONArray(body)
            val targetSec = if (trackDurationMs > 0L) trackDurationMs / 1000.0 else 0.0
            var bestSynced = ""
            var bestScore = Double.MAX_VALUE
            for (i in 0 until arr.length().coerceAtMost(20)) {
                val obj = arr.optJSONObject(i) ?: continue
                val synced = obj.optString("syncedLyrics", "").trim()
                if (synced.isEmpty()) continue
                val dur = obj.optDouble("duration", 0.0)
                val score = if (targetSec > 0.0 && dur > 0.0) abs(dur - targetSec) else i.toDouble()
                if (score < bestScore) {
                    bestScore = score
                    bestSynced = synced
                }
            }
            if (bestSynced.isEmpty()) return emptyList()
            return parseLrc(bestSynced)
        } catch (_: Throwable) {
            return emptyList()
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun readCappedUtf8(conn: HttpURLConnection, maxBytes: Int): String {
        val rawStream = conn.inputStream
        val stream = if (conn.contentEncoding.equals("gzip", ignoreCase = true)) {
            GZIPInputStream(rawStream)
        } else {
            rawStream
        }
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    internal fun buildSearchQueries(rawTitle: String): List<String> {
        val candidates = LinkedHashSet<String>()
        val baseClean = rawTitle
            .replace("…", " ")
            .replace("...", " ")
            .replace(BRACKET_NOISE_REGEX, " ")
            .replace(TITLE_NOISE_REGEX, " ")

        val segments = baseClean.split(NON_WORD_SPLIT_REGEX)
            .map { it.replace(SPACE_REGEX, " ").trim(' ', '-', '–', '—', '_', ':', ',', '.') }
            .filter { it.length >= 3 }

        fun addVariants(seg: String) {
            val trimmed = seg.take(64)
            if (trimmed.length >= 3) candidates.add(trimmed)

            val working = if (HAS_DEVANAGARI_REGEX.containsMatchIn(trimmed)) {
                transliterateDevanagari(trimmed)
            } else {
                trimmed
            }
            val cleanedLatin = working
                .replace(LATIN_WORD_CLEAN_REGEX, " ")
                .replace(SPACE_REGEX, " ")
                .trim()
            if (cleanedLatin.length >= 3) candidates.add(cleanedLatin.take(64))

            val noFiller = cleanedLatin.replace(LEADING_FILLER_REGEX, "").trim()
            if (noFiller.length >= 3) candidates.add(noFiller.take(64))

            val words = noFiller.split(' ').filter { it.isNotBlank() }
            if (words.size > 5) {
                candidates.add(words.take(5).joinToString(" "))
            }
            if (words.size >= 4) {
                // Helps when the opening word has alternate Hindi transliteration (e.g. Awara vs Aawara).
                candidates.add(words.drop(1).take(3).joinToString(" "))
                candidates.add(words.take(4).joinToString(" "))
            }
        }

        // Try segments (if "Artist - Song", try both; typically the first non-artist song phrase hits fast).
        segments.take(2).forEach { addVariants(it) }
        return candidates.filter { it.length >= 3 && !HAS_DEVANAGARI_REGEX.containsMatchIn(it) || candidates.size == 1 }.take(5)
    }

    private fun transliterateDevanagari(input: String): String {
        val matras = mapOf(
            'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
            'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
            'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to "", '़' to "",
        )
        val vowels = mapOf(
            'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
            'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au",
        )
        val consonants = mapOf(
            'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
            'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
            'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
            'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
            'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
            'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "w", 'श' to "sh",
            'ष' to "sh", 'स' to "s", 'ह' to "h", 'ळ' to "l",
        )
        val sb = StringBuilder(input.length * 2)
        for (idx in input.indices) {
            val ch = input[idx]
            when {
                vowels.containsKey(ch) -> sb.append(vowels[ch])
                matras.containsKey(ch) -> sb.append(matras[ch])
                consonants.containsKey(ch) -> {
                    sb.append(consonants[ch])
                    val next = input.getOrNull(idx + 1)
                    val nextIsMatraOrHalant = next != null && matras.containsKey(next)
                    val nextIsEndOrSpace = next == null || next.isWhitespace() || !consonants.containsKey(next)
                    if (!nextIsMatraOrHalant && !nextIsEndOrSpace) {
                        sb.append('a')
                    }
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun parseLrc(raw: String): List<DjSubtitleCue> {
        val out = ArrayList<DjSubtitleCue>(64)
        for (rawLine in raw.split('\n')) {
            val line = rawLine.trimEnd('\r').trim()
            if (line.isEmpty()) continue
            val matches = LRC_TIME_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val textStart = matches.last().range.last + 1
            val text = line.substring(textStart).replace(SPACE_REGEX, " ").trim().take(120)
            if (text.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val ms = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val startMs = (min * 60L + sec) * 1000L + ms
                out.add(DjSubtitleCue(startMs, text))
            }
        }
        return out.sortedBy { it.startMs }.take(MAX_CUES)
    }

    internal fun parseVtt(raw: String): List<DjSubtitleCue> {
        val lines = raw.removePrefix("\uFEFF").split('\n')
        val out = ArrayList<DjSubtitleCue>(64)
        var i = 0
        var lastText = ""
        while (i < lines.size && out.size < MAX_CUES) {
            val line = lines[i].trimEnd('\r')
            val match = VTT_TIME_REGEX.find(line)
            if (match == null) {
                i++
                continue
            }
            val hrs = match.groupValues[1].toLongOrNull() ?: 0L
            val mins = match.groupValues[2].toLongOrNull() ?: 0L
            val secs = match.groupValues[3].toLongOrNull() ?: 0L
            val ms = match.groupValues[4].toLongOrNull() ?: 0L
            val startMs = ((hrs * 3600L) + (mins * 60L) + secs) * 1000L + ms

            val textBuf = StringBuilder()
            i++
            while (i < lines.size) {
                val cueLine = lines[i].trimEnd('\r')
                if (cueLine.isBlank()) break
                if (VTT_TIME_REGEX.containsMatchIn(cueLine)) break
                val stripped = cueLine.replace(TAG_REGEX, "")
                if (stripped.isNotBlank()) {
                    if (textBuf.isNotEmpty()) textBuf.append(' ')
                    textBuf.append(stripped)
                }
                i++
            }
            val cleaned = decodeEntities(textBuf.toString())
                .replace(SPACE_REGEX, " ")
                .trim()
                .take(120)
            if (cleaned.isNotEmpty() && !cleaned.equals(lastText, ignoreCase = true)) {
                val prev = out.lastOrNull()
                if (prev != null && startMs - prev.startMs < 350L && cleaned.startsWith(prev.text)) {
                    out[out.lastIndex] = DjSubtitleCue(prev.startMs, cleaned)
                } else {
                    out.add(DjSubtitleCue(startMs, cleaned))
                }
                lastText = cleaned
            }
        }
        return out
    }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
}
