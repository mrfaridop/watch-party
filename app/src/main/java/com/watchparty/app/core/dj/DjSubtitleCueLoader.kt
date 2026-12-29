package com.watchparty.app.core.dj

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

data class DjSubtitleCue(
    val startMs: Long,
    val text: String,
)

/**
 * Fetches and parses YouTube WebVTT caption cues for the Manual Mix Deck so users
 * can tap any lyric/subtitle line on Deck A or Deck B to jump straight to that timestamp.
 *
 * Security & memory guards: HTTPS-only Google/YouTube hosts, no redirects, no cookies,
 * 256 KB max download, capped at 250 deduplicated cues, and a small LRU cache.
 */
object DjSubtitleCueLoader {
    private const val MAX_BYTES = 256 * 1024
    private const val MAX_CUES = 250
    private const val MAX_CACHE_ENTRIES = 16

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, List<DjSubtitleCue>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<DjSubtitleCue>>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val TIME_RANGE_REGEX = Regex(
        """(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->""",
    )
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val SPACE_REGEX = Regex("""\s+""")

    private fun isAllowedCaptionHost(urlStr: String): Boolean {
        val uri = try {
            URI(urlStr)
        } catch (_: Throwable) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "googlevideo.com" ||
            host.endsWith(".googlevideo.com") ||
            host == "google.com" ||
            host.endsWith(".google.com")
    }

    suspend fun fetchCues(url: String?): List<DjSubtitleCue> {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty() || !isAllowedCaptionHost(clean)) return emptyList()
        synchronized(lock) {
            cache[clean]?.let { return it }
        }
        val parsed = withContext(Dispatchers.IO) {
            val conn = try {
                (URL(clean).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 5_000
                    readTimeout = 6_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "text/vtt,text/plain;q=0.9,*/*;q=0.1")
                }
            } catch (_: Throwable) {
                return@withContext emptyList()
            }
            try {
                if (conn.responseCode !in 200..299) return@withContext emptyList()
                val raw = conn.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < MAX_BYTES) {
                        val n = input.read(buf, 0, minOf(buf.size, MAX_BYTES - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString(Charsets.UTF_8.name())
                }
                parseVtt(raw)
            } catch (_: Throwable) {
                emptyList()
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        }
        if (parsed.isNotEmpty()) {
            synchronized(lock) { cache[clean] = parsed }
        }
        return parsed
    }

    internal fun parseVtt(raw: String): List<DjSubtitleCue> {
        val lines = raw.removePrefix("\uFEFF").split('\n')
        val out = ArrayList<DjSubtitleCue>(64)
        var i = 0
        var lastText = ""
        while (i < lines.size && out.size < MAX_CUES) {
            val line = lines[i].trimEnd('\r')
            val match = TIME_RANGE_REGEX.find(line)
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
                if (TIME_RANGE_REGEX.containsMatchIn(cueLine)) break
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
