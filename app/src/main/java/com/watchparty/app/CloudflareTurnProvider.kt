package com.watchparty.app

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.net.HttpURLConnection
import java.net.URL

data class CloudflareTurnTestResult(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long = 0L,
    val turnServerCount: Int = 0,
    val stunServerCount: Int = 0,
    val edgeLabel: String = "",
)

/**
 * Dynamic ICE server provider combining Cloudflare Calls TURN (via a zero-secret Cloudflare Worker
 * endpoint) with Cloudflare/Google STUN and resilient OpenRelay TURN fallback.
 *
 * Security design:
 * - Cloudflare API tokens NEVER touch the Android client or Firestore.
 * - Admin configures only the HTTPS Cloudflare Worker URL in Admin Controls.
 * - The Worker calls Cloudflare's official `credentials/generate-ice-servers` endpoint server-side
 *   and returns ephemeral short-lived TURN credentials (cached in memory for 6 hours).
 */
object CloudflareTurnProvider {
    private const val TAG = "WatchPartyTurn"
    private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6h (Cloudflare default TTL is 24h)
    private const val FETCH_TIMEOUT_MS = 3_500
    private const val CALL_WAIT_BUDGET_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetchMutex = Mutex()

    @Volatile
    var configuredEndpointUrl: String = ""
        private set

    @Volatile
    private var cachedEndpoint: String = ""

    @Volatile
    private var cachedServers: List<PeerConnection.IceServer> = emptyList()

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    var lastFetchStatus: String = "Default STUN + Fallback TURN"
        private set

    @Volatile
    var lastEdgeLabel: String = ""
        private set

    val baseFallbackIceServers: List<PeerConnection.IceServer> = listOf(
        // Cloudflare global Anycast STUN (Mumbai / Delhi / Chennai edge nodes in India)
        PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun.cloudflare.com:443").createIceServer(),
        // Google STUN redundancy
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        // Resilient public TURN fallback for 5G/4G CGNAT when Cloudflare Worker URL isn't set yet
        PeerConnection.IceServer.builder("stun:openrelay.metered.ca:80").createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
    )

    fun isCloudflareTurnActive(): Boolean {
        val url = configuredEndpointUrl
        val now = System.currentTimeMillis()
        return url.isNotBlank() &&
            cachedEndpoint == url &&
            cachedServers.isNotEmpty() &&
            (now - cachedAtMs) < CACHE_TTL_MS
    }

    /** Forces next call/reconnect to fetch fresh ephemeral TURN credentials. */
    fun invalidateCache() {
        cachedEndpoint = ""
        cachedServers = emptyList()
        cachedAtMs = 0L
        if (configuredEndpointUrl.isNotBlank()) {
            lastFetchStatus = "Refreshing Cloudflare TURN…"
        }
    }

    fun updateEndpoint(rawUrl: String) {
        val normalized = normalizeEndpoint(rawUrl)
        if (normalized == configuredEndpointUrl) return
        configuredEndpointUrl = normalized
        if (normalized.isBlank()) {
            cachedEndpoint = ""
            cachedServers = emptyList()
            cachedAtMs = 0L
            lastEdgeLabel = ""
            lastFetchStatus = "Default STUN + Fallback TURN"
        } else {
            cachedEndpoint = ""
            cachedServers = emptyList()
            cachedAtMs = 0L
            lastEdgeLabel = ""
            lastFetchStatus = "Cloudflare TURN configured · prefetching…"
            prefetchAsync()
        }
    }

    fun prefetchAsync() {
        val url = configuredEndpointUrl
        if (url.isBlank()) return
        if (isCloudflareTurnActive()) return
        scope.launch {
            runCatching { fetchAndCache(url) }
        }
    }

    /**
     * Returns the best available ICE server list for a new PeerConnection.
     * - If Cloudflare TURN credentials are already warm in cache -> returns immediately (0ms).
     * - If endpoint is configured and cache is cold -> waits up to 1.5s so India edge nodes
     *   (~40-150ms) succeed on the very first call, while never blocking offline/slow calls.
     * - Always appends fallback STUN/TURN entries so voice calls never fail if the Worker is down.
     */
    suspend fun getIceServersForCall(): List<PeerConnection.IceServer> {
        val url = configuredEndpointUrl
        if (url.isBlank()) {
            return baseFallbackIceServers
        }
        val now = System.currentTimeMillis()
        if (cachedEndpoint == url && cachedServers.isNotEmpty() && (now - cachedAtMs) < CACHE_TTL_MS) {
            return mergeWithFallback(cachedServers)
        }
        val fetched = withTimeoutOrNull(CALL_WAIT_BUDGET_MS) {
            fetchAndCache(url)
        }
        return if (!fetched.isNullOrEmpty()) {
            mergeWithFallback(fetched)
        } else {
            baseFallbackIceServers
        }
    }

    /** Synchronous snapshot for non-suspend callers (uses warm cache if present). */
    fun getCachedIceServersImmediate(): List<PeerConnection.IceServer> {
        val url = configuredEndpointUrl
        val now = System.currentTimeMillis()
        return if (url.isNotBlank() &&
            cachedEndpoint == url &&
            cachedServers.isNotEmpty() &&
            (now - cachedAtMs) < CACHE_TTL_MS
        ) {
            mergeWithFallback(cachedServers)
        } else {
            baseFallbackIceServers
        }
    }

    suspend fun testEndpoint(rawUrl: String): CloudflareTurnTestResult = withContext(Dispatchers.IO) {
        val url = normalizeEndpoint(rawUrl)
        if (url.isBlank()) {
            return@withContext CloudflareTurnTestResult(
                ok = false,
                message = "Enter a valid https:// Cloudflare Worker URL.",
            )
        }
        val start = System.currentTimeMillis()
        try {
            val parsed = fetchIceServersFromUrl(url)
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            if (parsed.servers.isEmpty()) {
                return@withContext CloudflareTurnTestResult(
                    ok = false,
                    message = "No valid iceServers found in response.",
                    latencyMs = elapsed,
                )
            }
            if (url == configuredEndpointUrl) {
                cachedEndpoint = url
                cachedServers = parsed.servers
                cachedAtMs = System.currentTimeMillis()
                lastEdgeLabel = parsed.edgeLabel
                val edgePart = if (parsed.edgeLabel.isNotBlank()) " · ${parsed.edgeLabel}" else ""
                lastFetchStatus = "Cloudflare TURN Active (${parsed.turnCount} relays$edgePart · ${elapsed}ms)"
            }
            val edgeSuffix = if (parsed.edgeLabel.isNotBlank()) " · ${parsed.edgeLabel}" else ""
            CloudflareTurnTestResult(
                ok = true,
                message = "Connected! ${parsed.turnCount} TURN + ${parsed.stunCount} STUN$edgeSuffix (${elapsed}ms)",
                latencyMs = elapsed,
                turnServerCount = parsed.turnCount,
                stunServerCount = parsed.stunCount,
                edgeLabel = parsed.edgeLabel,
            )
        } catch (t: Throwable) {
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            CloudflareTurnTestResult(
                ok = false,
                message = "Error: ${t.message?.take(100) ?: "Connection failed"}",
                latencyMs = elapsed,
            )
        }
    }

    private suspend fun fetchAndCache(url: String): List<PeerConnection.IceServer> = fetchMutex.withLock {
        val now = System.currentTimeMillis()
        if (cachedEndpoint == url && cachedServers.isNotEmpty() && (now - cachedAtMs) < CACHE_TTL_MS) {
            return cachedServers
        }
        return withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            try {
                val parsed = fetchIceServersFromUrl(url)
                if (parsed.servers.isNotEmpty()) {
                    cachedEndpoint = url
                    cachedServers = parsed.servers
                    cachedAtMs = System.currentTimeMillis()
                    lastEdgeLabel = parsed.edgeLabel
                    val elapsed = (cachedAtMs - start).coerceAtLeast(1L)
                    val edgePart = if (parsed.edgeLabel.isNotBlank()) " · ${parsed.edgeLabel}" else ""
                    lastFetchStatus = "Cloudflare TURN Active (${parsed.turnCount} relays$edgePart · ${elapsed}ms)"
                    Log.i(TAG, "Loaded ${parsed.servers.size} Cloudflare ICE entries$edgePart in ${elapsed}ms")
                    parsed.servers
                } else {
                    lastFetchStatus = "Cloudflare TURN empty · using fallback"
                    emptyList()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Cloudflare TURN fetch failed, using fallback: ${t.message}")
                lastFetchStatus = "Cloudflare TURN fallback (${t.message?.take(40) ?: "error"})"
                emptyList()
            }
        }
    }

    private data class ParsedIceResult(
        val servers: List<PeerConnection.IceServer>,
        val turnCount: Int,
        val stunCount: Int,
        val edgeLabel: String = "",
    )

    private fun parseCloudflareEdgeFromRay(cfRay: String?): String {
        val raw = cfRay?.trim().orEmpty()
        val colo = raw.substringAfterLast('-', "").uppercase()
        if (colo.length != 3 || !colo.all { it in 'A'..'Z' }) return ""
        val city = when (colo) {
            "BOM" -> "Mumbai"
            "DEL" -> "New Delhi"
            "MAA" -> "Chennai"
            "BLR" -> "Bengaluru"
            "HYD" -> "Hyderabad"
            "CCU" -> "Kolkata"
            "AMD" -> "Ahmedabad"
            "PNQ" -> "Pune"
            "COK" -> "Kochi"
            "KNU" -> "Kanpur"
            "NAG" -> "Nagpur"
            "PAT" -> "Patna"
            "CNN" -> "Kannur"
            "SIN" -> "Singapore"
            "DXB" -> "Dubai"
            "DOH" -> "Doha"
            "MCT" -> "Muscat"
            "FRA" -> "Frankfurt"
            "LHR" -> "London"
            "AMS" -> "Amsterdam"
            "NRT" -> "Tokyo"
            "HKG" -> "Hong Kong"
            "SJC" -> "San Jose"
            "LAX" -> "Los Angeles"
            "IAD" -> "Ashburn"
            "EWR" -> "Newark"
            else -> ""
        }
        return if (city.isNotEmpty()) "$city ($colo)" else "Edge ($colo)"
    }

    private fun fetchIceServersFromUrl(endpointUrl: String): ParsedIceResult {
        val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = FETCH_TIMEOUT_MS
            readTimeout = FETCH_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "WatchParty-Android")
        }
        try {
            val code = conn.responseCode
            val edgeLabel = parseCloudflareEdgeFromRay(conn.getHeaderField("CF-RAY") ?: conn.getHeaderField("cf-ray"))
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty().trim()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ${body.take(80)}")
            }
            return parseIceServersJson(body, edgeLabel)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseIceServersJson(body: String, edgeLabel: String = ""): ParsedIceResult {
        if (body.isBlank()) return ParsedIceResult(emptyList(), 0, 0, edgeLabel)
        val entries = JSONArray()
        if (body.startsWith("[")) {
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) entries.put(arr.get(i))
        } else {
            val root = JSONObject(body)
            val rawIce = root.opt("iceServers")
            when (rawIce) {
                is JSONArray -> {
                    for (i in 0 until rawIce.length()) entries.put(rawIce.get(i))
                }
                is JSONObject -> {
                    entries.put(rawIce)
                }
            }
        }

        val servers = ArrayList<PeerConnection.IceServer>()
        var turnCount = 0
        var stunCount = 0
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            val urls = extractUrls(obj)
            if (urls.isEmpty()) continue
            val username = obj.optString("username", "").trim()
            val credential = obj.optString("credential", "").trim()
            val builder = PeerConnection.IceServer.builder(urls)
            if (username.isNotEmpty()) builder.setUsername(username)
            if (credential.isNotEmpty()) builder.setPassword(credential)
            servers.add(builder.createIceServer())
            urls.forEach { u ->
                val lower = u.lowercase()
                if (lower.startsWith("turn:") || lower.startsWith("turns:")) {
                    turnCount++
                } else if (lower.startsWith("stun:") || lower.startsWith("stuns:")) {
                    stunCount++
                }
            }
        }
        return ParsedIceResult(servers, turnCount, stunCount, edgeLabel)
    }

    private fun extractUrls(obj: JSONObject): List<String> {
        val raw = obj.opt("urls") ?: obj.opt("url") ?: return emptyList()
        val out = ArrayList<String>()
        when (raw) {
            is String -> {
                val u = raw.trim()
                if (isValidIceUrl(u)) out.add(u)
            }
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    val u = raw.optString(i, "").trim()
                    if (isValidIceUrl(u)) out.add(u)
                }
            }
        }
        return out
    }

    private fun isValidIceUrl(u: String): Boolean {
        val lower = u.lowercase()
        return lower.startsWith("stun:") ||
            lower.startsWith("stuns:") ||
            lower.startsWith("turn:") ||
            lower.startsWith("turns:")
    }

    private fun mergeWithFallback(cfServers: List<PeerConnection.IceServer>): List<PeerConnection.IceServer> {
        val out = ArrayList<PeerConnection.IceServer>(cfServers.size + baseFallbackIceServers.size)
        // Cloudflare TURN/STUN goes FIRST so ICE prefers India Anycast edge relays
        out.addAll(cfServers)
        // Keep Google STUN + OpenRelay as resilient backup
        out.addAll(baseFallbackIceServers)
        return out
    }

    private fun normalizeEndpoint(raw: String): String {
        val clean = raw.trim()
        if (clean.length < 8 || clean.length > 256) return ""
        return if (clean.startsWith("https://", ignoreCase = true)) clean else ""
    }

    const val WORKER_JS_TEMPLATE: String = """// Watch Party - Unified Cloudflare Worker (Agora RTC Token + Cloudflare TURN)
// 100% Free Tier - Single-file deploy (zero external dependencies)
// 1. Cloudflare Dashboard -> Workers & Pages -> open your Worker -> Edit Code -> paste -> Deploy
// 2. Settings -> Variables & Secrets -> Add Secrets:
//    AGORA_APP_ID          = <your 32-char Agora App ID>
//    AGORA_APP_CERTIFICATE = <your 32-char Agora Primary Certificate>
//    CF_TURN_KEY_ID        = <your Cloudflare TURN Key ID>
//    CF_TURN_API_TOKEN     = <your Cloudflare TURN API Token>
// 3. Watch Party -> Admin -> Controls -> tap "Test Agora" & "Test TURN"!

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

async function handleAgoraToken(request, env, url) {
  const appId = (env.AGORA_APP_ID || '').trim();
  const cert = (env.AGORA_APP_CERTIFICATE || '').trim();
  if (!isHex32(appId) || !isHex32(cert)) {
    return Response.json({ configured: false, error: 'Missing AGORA_APP_ID or AGORA_APP_CERTIFICATE' }, { status: 503, headers: { 'Cache-Control': 'no-store' } });
  }
  let ch = (url.searchParams.get('channel') || '').trim().replace(/[^a-zA-Z0-9_\-]/g, '').slice(0, 64);
  if (!ch) return Response.json({ configured: true, error: 'Missing channel' }, { status: 400 });
  const uid = Math.max(0, Math.min(2147483647, parseInt(url.searchParams.get('uid') || '0', 10) || 0));
  const ttl = Math.max(300, Math.min(86400, parseInt(url.searchParams.get('ttl') || '7200', 10) || 7200));
  const { token, expiresAt } = await buildAgoraToken007(appId, cert, ch, uid, ttl);
  return Response.json({ configured: true, appId, token, channel: ch, uid, ttl, expiresAt, colo: request.cf?.colo || '' }, { headers: { 'Cache-Control': 'no-store' } });
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') return new Response(null, { status: 204 });
    const url = new URL(request.url);
    if (url.pathname.replace(/\/+${'$'}/, '') === '/agora-token') {
      return handleAgoraToken(request, env, url);
    }
    const keyId = env.CF_TURN_KEY_ID;
    const token = env.CF_TURN_API_TOKEN;
    if (!keyId || !token) {
      return Response.json({ error: 'Missing CF_TURN_KEY_ID or CF_TURN_API_TOKEN' }, { status: 500 });
    }
    const resp = await fetch(
      `https://rtc.live.cloudflare.com/v1/turn/keys/${'$'}{keyId}/credentials/generate-ice-servers`,
      {
        method: 'POST',
        headers: { Authorization: `Bearer ${'$'}{token}`, 'Content-Type': 'application/json' },
        body: JSON.stringify({ ttl: 86400 }),
      }
    );
    return new Response(await resp.text(), {
      status: resp.status,
      headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
    });
  },
};"""
}
