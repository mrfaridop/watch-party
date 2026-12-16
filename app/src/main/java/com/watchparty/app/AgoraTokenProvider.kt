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

/**
 * Fetches ephemeral Agora AccessToken2 ("007...") RTC tokens from the Admin's
 * Cloudflare Worker (`/agora-token`), keeping `AGORA_APP_CERTIFICATE` 100% server-side.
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
    var configuredEndpointUrl: String = ""
        private set

    @Volatile
    var lastStatusLabel: String = "Not tested"
        private set

    @Volatile
    var lastEdgeLabel: String = ""
        private set

    fun isConfigured(): Boolean = configuredEndpointUrl.isNotBlank()

    fun updateEndpoint(rawUrl: String) {
        val clean = normalizeEndpoint(rawUrl)
        if (clean == configuredEndpointUrl) return
        configuredEndpointUrl = clean
        invalidateCache()
        lastEdgeLabel = ""
        lastStatusLabel = if (clean.isBlank()) "Worker URL not set" else "Worker URL configured"
    }

    private fun normalizeEndpoint(raw: String): String {
        val clean = raw.trim()
        if (clean.length < 8 || clean.length > 256) return ""
        return if (clean.startsWith("https://", ignoreCase = true)) clean else ""
    }

    fun deterministicUidFor(clientId: String): Int {
        val clean = clientId.trim()
        if (clean.isEmpty()) return 10001
        var hash = 0x811c9dc5.toInt()
        for (ch in clean) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        val positive = ((hash.toLong() and 0xFFFF_FFFFL) % 2_000_000_000L).toInt()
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

    fun hasValidCachedToken(channel: String, uid: Int): Boolean {
        val baseUrl = configuredEndpointUrl.trim()
        if (baseUrl.isBlank()) return false
        val cleanChannel = channel.trim().uppercase().replace(Regex("[^A-Z0-9_\\-]"), "").take(64)
        if (cleanChannel.isBlank()) return false
        val cacheKey = "$baseUrl|$cleanChannel|$uid"
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowEpochSec = System.currentTimeMillis() / 1000L
        synchronized(lock) {
            val hit = cache[cacheKey] ?: return false
            return (hit.bundle.expiresAtSec - nowEpochSec) > 300L &&
                (nowElapsed - hit.fetchedAtElapsedMs) < 3_600_000L
        }
    }

    suspend fun fetchToken(
        channel: String,
        uid: Int,
        forceRefresh: Boolean = false,
    ): AgoraTokenBundle? {
        val baseUrl = configuredEndpointUrl.trim()
        if (baseUrl.isBlank()) {
            lastStatusLabel = "Agora Worker URL not set"
            return null
        }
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
                if (colo.isNotBlank()) lastEdgeLabel = colo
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
        val cleanBase = normalizeEndpoint(baseWorkerUrl)
        if (cleanBase.isBlank()) {
            return@withContext AgoraTestResult(
                ok = false,
                configured = false,
                summary = "Enter a valid https:// Cloudflare Worker URL first",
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
                if (resolvedColo.isNotBlank()) lastEdgeLabel = resolvedColo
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

    const val WORKER_JS_TEMPLATE: String = """// Watch Party - Agora RTC Token Worker (100% Free Tier, Zero Dependencies)
// 1. Cloudflare Dashboard -> Workers & Pages -> open your Worker -> Edit Code -> paste -> Deploy
// 2. Settings -> Variables & Secrets -> Add Secrets:
//    AGORA_APP_ID          = <your 32-char Agora App ID>
//    AGORA_APP_CERTIFICATE = <your 32-char Agora Primary Certificate>
// 3. Watch Party -> Admin -> Controls -> tap "Test Agora"!

const AGORA_VERSION = '007';
const SERVICE_RTC = 1;
const te = new TextEncoder();

class TokenBuf {
  constructor() { this.c = []; this.n = 0; }
  u16(v) { const b = new Uint8Array(2); new DataView(b.buffer).setUint16(0, v & 0xffff, true); this.c.push(b); this.n += 2; return this; }
  u32(v) { const b = new Uint8Array(4); new DataView(b.buffer).setUint32(0, v >>> 0, true); this.c.push(b); this.n += 4; return this; }
  bytes(b) { this.u16(b.length); this.c.push(b); this.n += b.length; return this; }
  str(s) { return this.bytes(te.encode(s)); }
  map32(entries) {
    const sorted = [...entries].sort((a, b) => a[0] - b[0]);
    this.u16(sorted.length);
    for (const [k, v] of sorted) { this.u16(k); this.u32(v); }
    return this;
  }
  pack() {
    const out = new Uint8Array(this.n);
    let o = 0;
    for (const x of this.c) { out.set(x, o); o += x.length; }
    return out;
  }
}

async function hmac(keyBytes, msgBytes) {
  const k = await crypto.subtle.importKey('raw', keyBytes, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', k, msgBytes));
}

async function deflateZlib(bytes) {
  const cs = new CompressionStream('deflate');
  const w = cs.writable.getWriter();
  w.write(bytes);
  w.close();
  return new Uint8Array(await new Response(cs.readable).arrayBuffer());
}

function toB64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
  return btoa(s);
}

const isHex32 = (v) => typeof v === 'string' && /^[0-9a-fA-F]{32}${'$'}/.test(v.trim());

async function buildAgoraToken007(appId, cert, channel, uid, ttl) {
  const issueTs = Math.floor(Date.now() / 1000);
  const salt = Math.floor(Math.random() * 99999999) + 1;
  const uidStr = Number(uid) === 0 ? '' : String(uid);
  let signing = await hmac(new TokenBuf().u32(issueTs).pack(), te.encode(cert));
  signing = await hmac(new TokenBuf().u32(salt).pack(), signing);
  const svc = new TokenBuf().u16(SERVICE_RTC).map32([[1, ttl], [2, ttl], [3, ttl], [4, ttl]]).str(channel).str(uidStr).pack();
  const hdr = new TokenBuf().str(appId).u32(issueTs).u32(ttl).u32(salt).u16(1).pack();
  const info = new Uint8Array(hdr.length + svc.length);
  info.set(hdr, 0);
  info.set(svc, hdr.length);
  const sig = new TokenBuf().bytes(await hmac(signing, info)).pack();
  const body = new Uint8Array(sig.length + info.length);
  body.set(sig, 0);
  body.set(info, sig.length);
  return { token: AGORA_VERSION + toB64(await deflateZlib(body)), expiresAt: issueTs + ttl };
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') return new Response(null, { status: 204 });
    const url = new URL(request.url);
    const appId = (env.AGORA_APP_ID || '').trim();
    const cert = (env.AGORA_APP_CERTIFICATE || '').trim();
    if (!isHex32(appId) || !isHex32(cert)) {
      return Response.json({ configured: false, error: 'Missing AGORA_APP_ID or AGORA_APP_CERTIFICATE' }, { status: 503, headers: { 'Cache-Control': 'no-store' } });
    }
    const ch = (url.searchParams.get('channel') || '').trim().replace(/[^a-zA-Z0-9_\-]/g, '').slice(0, 64);
    if (!ch) {
      return Response.json({ configured: true, service: 'watchparty-agora-token', colo: request.cf?.colo || '' }, { headers: { 'Cache-Control': 'no-store' } });
    }
    const uid = Math.max(0, Math.min(2147483647, parseInt(url.searchParams.get('uid') || '0', 10) || 0));
    const ttl = Math.max(300, Math.min(86400, parseInt(url.searchParams.get('ttl') || '7200', 10) || 7200));
    const { token, expiresAt } = await buildAgoraToken007(appId, cert, ch, uid, ttl);
    return Response.json({ configured: true, appId, token, channel: ch, uid, ttl, expiresAt, colo: request.cf?.colo || '' }, { headers: { 'Cache-Control': 'no-store' } });
  },
};"""
}
