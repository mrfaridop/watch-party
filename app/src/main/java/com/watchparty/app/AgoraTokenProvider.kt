package com.watchparty.app

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Fetches ephemeral Agora AccessToken2 ("007...") RTC tokens from the user's
 * Cloudflare Worker (`/agora-token`), keeping `AGORA_APP_CERTIFICATE` 100% server-side.
 *
 * When the Worker does not have Agora secrets configured (HTTP 503 `configured: false`),
 * [fetchToken] returns `null` so VoiceCallManager seamlessly falls back to free WebRTC.
 */
object AgoraTokenProvider {

    data class AgoraTokenBundle(
        val appId: String,
        val token: String,
        val channel: String,
        val uid: Int,
        val expiresAtSec: Long,
        val edgeColo: String = "",
    )

    data class AgoraTestResult(
        val ok: Boolean,
        val configured: Boolean,
        val summary: String,
        val latencyMs: Long = 0L,
        val appIdPreview: String = "",
        val edgeColo: String = "",
    )

    private data class CachedToken(
        val bundle: AgoraTokenBundle,
        val fetchedAtElapsedMs: Long,
    )

    private val lock = Any()
    private val cache = HashMap<String, CachedToken>()

    @Volatile
    var lastStatusLabel: String = "Not tested"
        private set

    fun deterministicUidFor(clientId: String): Int {
        val clean = clientId.trim()
        if (clean.isEmpty()) return 10001
        var hash = 0x811c9dc5.toInt()
        for (ch in clean) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        val positive = abs(hash) % 2_000_000_000
        return if (positive == 0) 10001 else positive
    }

    fun buildAgoraTokenEndpoint(baseWorkerUrl: String): String {
        val clean = baseWorkerUrl.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        return if (clean.endsWith("/agora-token", ignoreCase = true)) {
            clean
        } else {
            "$clean/agora-token"
        }
    }

    fun invalidateCache() {
        synchronized(lock) {
            cache.clear()
        }
    }

    suspend fun fetchToken(
        channel: String,
        uid: Int,
        forceRefresh: Boolean = false,
    ): AgoraTokenBundle? {
        val baseUrl = CloudflareTurnProvider.configuredEndpointUrl.trim()
        if (baseUrl.isBlank()) return null
        val cleanChannel = channel.trim().uppercase().replace(Regex("[^A-Z0-9_\\-]"), "").take(64)
        if (cleanChannel.isBlank()) return null

        val cacheKey = "$baseUrl|$cleanChannel|$uid"
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowEpochSec = System.currentTimeMillis() / 1000L
        if (!forceRefresh) {
            synchronized(lock) {
                val hit = cache[cacheKey]
                if (hit != null &&
                    (hit.bundle.expiresAtSec - nowEpochSec) > 300L &&
                    (nowElapsed - hit.fetchedAtElapsedMs) < 3_600_000L
                ) {
                    return hit.bundle
                }
            }
        }

        return withContext(Dispatchers.IO) {
            val endpoint = buildAgoraTokenEndpoint(baseUrl)
            val fullUrl = "$endpoint?channel=${URLEncoder.encode(cleanChannel, "UTF-8")}&uid=$uid&ttl=7200"
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
                if (code !in 200..299) {
                    lastStatusLabel = if (code == 503) {
                        "Agora Worker secrets not added yet"
                    } else {
                        "Agora token HTTP $code"
                    }
                    return@withContext null
                }
                val obj = JSONObject(raw)
                val configured = obj.optBoolean("configured", false)
                val appId = obj.optString("appId", "").trim()
                val token = obj.optString("token", "").trim()
                val expiresAt = obj.optLong("expiresAt", nowEpochSec + 7200L)
                val colo = obj.optString("colo", "").trim().ifBlank {
                    conn.getHeaderField("cf-ray")?.substringAfterLast('-')?.trim().orEmpty()
                }
                if (!configured || appId.length != 32 || !token.startsWith("007")) {
                    lastStatusLabel = "Invalid Agora token response"
                    return@withContext null
                }
                val bundle = AgoraTokenBundle(
                    appId = appId,
                    token = token,
                    channel = cleanChannel,
                    uid = uid,
                    expiresAtSec = expiresAt,
                    edgeColo = colo,
                )
                synchronized(lock) {
                    cache[cacheKey] = CachedToken(bundle, SystemClock.elapsedRealtime())
                }
                lastStatusLabel = "Agora Ready (${appId.take(6)}…)"
                bundle
            } catch (t: Throwable) {
                lastStatusLabel = "Agora fetch error: ${t.message?.take(48) ?: "network"}"
                null
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
    }

    suspend fun testEndpoint(baseWorkerUrl: String): AgoraTestResult = withContext(Dispatchers.IO) {
        val cleanBase = baseWorkerUrl.trim()
        if (cleanBase.isBlank()) {
            return@withContext AgoraTestResult(
                ok = false,
                configured = false,
                summary = "Enter your Cloudflare Worker URL first",
            )
        }
        val endpoint = buildAgoraTokenEndpoint(cleanBase)
        val fullUrl = "$endpoint?channel=WPTEST000001&uid=10001&ttl=600"
        val startMs = SystemClock.elapsedRealtime()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val latencyMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.use { BufferedReader(InputStreamReader(it)).readText() }.orEmpty()
            val colo = conn.getHeaderField("cf-ray")?.substringAfterLast('-')?.trim().orEmpty()
            val obj = try {
                JSONObject(raw)
            } catch (_: Throwable) {
                null
            }
            if (code == 503 && obj?.optBoolean("configured", true) == false) {
                return@withContext AgoraTestResult(
                    ok = false,
                    configured = false,
                    latencyMs = latencyMs,
                    edgeColo = colo,
                    summary = "Add AGORA_APP_ID & AGORA_APP_CERTIFICATE in Cloudflare Worker Secrets",
                )
            }
            if (code !in 200..299 || obj == null) {
                return@withContext AgoraTestResult(
                    ok = false,
                    configured = false,
                    latencyMs = latencyMs,
                    edgeColo = colo,
                    summary = "Update your Cloudflare Worker code first (HTTP $code)",
                )
            }
            val appId = obj.optString("appId", "").trim()
            val token = obj.optString("token", "").trim()
            val resolvedColo = obj.optString("colo", "").trim().ifBlank { colo }
            if (appId.length == 32 && token.startsWith("007")) {
                val preview = "${appId.take(6)}…${appId.takeLast(4)}"
                val coloPart = if (resolvedColo.isNotBlank()) " · Edge $resolvedColo" else ""
                lastStatusLabel = "Agora Ready ($preview)"
                AgoraTestResult(
                    ok = true,
                    configured = true,
                    latencyMs = latencyMs,
                    appIdPreview = preview,
                    edgeColo = resolvedColo,
                    summary = "Agora HD Ready · App $preview · Token 007 OK (${latencyMs}ms$coloPart)",
                )
            } else {
                AgoraTestResult(
                    ok = false,
                    configured = false,
                    latencyMs = latencyMs,
                    edgeColo = resolvedColo,
                    summary = obj.optString("error", "Worker did not return a valid Agora 007 token"),
                )
            }
        } catch (t: Throwable) {
            AgoraTestResult(
                ok = false,
                configured = false,
                summary = "Connection failed: ${t.message?.take(64) ?: "unknown error"}",
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }
}
