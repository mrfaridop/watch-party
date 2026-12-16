// Watch Party — Agora RTC AccessToken2 Worker (100% Free Tier, Zero Dependencies)
//
// Setup in Cloudflare Workers (https://dash.cloudflare.com -> Workers & Pages):
// 1. Open your Worker -> Edit Code -> replace with this file -> Deploy.
// 2. Worker Settings -> Variables & Secrets -> add Secrets:
//      AGORA_APP_ID          = <your Agora App ID (32-char hex)>
//      AGORA_APP_CERTIFICATE = <your Agora Primary Certificate (32-char hex)>
// 3. In Watch Party -> Admin Dashboard -> Controls -> tap "Test Agora" to verify!
//
// Routes:
//   GET/POST /agora-token?channel=ROOM&uid=123&ttl=7200  -> Fresh Agora AccessToken2 ("007...")
//   GET      /                                           -> Worker health check

const AGORA_VERSION = '007';
const SERVICE_RTC = 1;
const PRIV_JOIN_CHANNEL = 1;
const PRIV_PUBLISH_AUDIO = 2;
const PRIV_PUBLISH_VIDEO = 3;
const PRIV_PUBLISH_DATA = 4;

const textEncoder = new TextEncoder();

class TokenByteBuf {
  constructor() {
    this.chunks = [];
    this.totalLen = 0;
  }

  putUint16(v) {
    const b = new Uint8Array(2);
    new DataView(b.buffer).setUint16(0, v & 0xffff, true);
    this.chunks.push(b);
    this.totalLen += 2;
    return this;
  }

  putUint32(v) {
    const b = new Uint8Array(4);
    new DataView(b.buffer).setUint32(0, v >>> 0, true);
    this.chunks.push(b);
    this.totalLen += 4;
    return this;
  }

  putBytes(bytes) {
    this.putUint16(bytes.length);
    this.chunks.push(bytes);
    this.totalLen += bytes.length;
    return this;
  }

  putString(str) {
    return this.putBytes(textEncoder.encode(str));
  }

  putTreeMapUint32(entries) {
    const sorted = [...entries].sort((a, b) => a[0] - b[0]);
    this.putUint16(sorted.length);
    for (const [k, v] of sorted) {
      this.putUint16(k);
      this.putUint32(v);
    }
    return this;
  }

  pack() {
    const out = new Uint8Array(this.totalLen);
    let offset = 0;
    for (const c of this.chunks) {
      out.set(c, offset);
      offset += c.length;
    }
    return out;
  }
}

async function hmacSha256(keyBytes, msgBytes) {
  const key = await crypto.subtle.importKey(
    'raw',
    keyBytes,
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign'],
  );
  const sig = await crypto.subtle.sign('HMAC', key, msgBytes);
  return new Uint8Array(sig);
}

async function zlibDeflate(bytes) {
  const cs = new CompressionStream('deflate');
  const writer = cs.writable.getWriter();
  writer.write(bytes);
  writer.close();
  const ab = await new Response(cs.readable).arrayBuffer();
  return new Uint8Array(ab);
}

function bytesToBase64(bytes) {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

function isAgoraUuid(val) {
  return typeof val === 'string' && /^[0-9a-fA-F]{32}$/.test(val.trim());
}

export async function buildAgoraRtcToken007({
  appId,
  appCertificate,
  channelName,
  uid = 0,
  expireSeconds = 3600,
  issueTs = Math.floor(Date.now() / 1000),
  salt = Math.floor(Math.random() * 99999999) + 1,
}) {
  const cleanAppId = String(appId || '').trim();
  const cleanCert = String(appCertificate || '').trim();
  if (!isAgoraUuid(cleanAppId) || !isAgoraUuid(cleanCert)) {
    throw new Error('Invalid AGORA_APP_ID or AGORA_APP_CERTIFICATE (expected 32-char hex)');
  }
  const cleanChannel = String(channelName || '').trim().slice(0, 64);
  if (!cleanChannel) {
    throw new Error('Missing channel name');
  }
  const uidStr = Number(uid) === 0 ? '' : String(uid);
  const ttl = Math.max(60, Math.min(86400, Number(expireSeconds) || 3600));

  const issueBuf = new TokenByteBuf().putUint32(issueTs).pack();
  const saltBuf = new TokenByteBuf().putUint32(salt).pack();
  let signing = await hmacSha256(issueBuf, textEncoder.encode(cleanCert));
  signing = await hmacSha256(saltBuf, signing);

  const serviceBuf = new TokenByteBuf()
    .putUint16(SERVICE_RTC)
    .putTreeMapUint32([
      [PRIV_JOIN_CHANNEL, ttl],
      [PRIV_PUBLISH_AUDIO, ttl],
      [PRIV_PUBLISH_VIDEO, ttl],
      [PRIV_PUBLISH_DATA, ttl],
    ])
    .putString(cleanChannel)
    .putString(uidStr)
    .pack();

  const headerBuf = new TokenByteBuf()
    .putString(cleanAppId)
    .putUint32(issueTs)
    .putUint32(ttl)
    .putUint32(salt)
    .putUint16(1)
    .pack();

  const signingInfo = new Uint8Array(headerBuf.length + serviceBuf.length);
  signingInfo.set(headerBuf, 0);
  signingInfo.set(serviceBuf, headerBuf.length);

  const signature = await hmacSha256(signing, signingInfo);
  const sigPrefixed = new TokenByteBuf().putBytes(signature).pack();
  const content = new Uint8Array(sigPrefixed.length + signingInfo.length);
  content.set(sigPrefixed, 0);
  content.set(signingInfo, sigPrefixed.length);

  const compressed = await zlibDeflate(content);
  return AGORA_VERSION + bytesToBase64(compressed);
}

async function handleAgoraToken(request, env, url) {
  const appId = (env.AGORA_APP_ID || '').trim();
  const appCert = (env.AGORA_APP_CERTIFICATE || '').trim();
  if (!isAgoraUuid(appId) || !isAgoraUuid(appCert)) {
    return Response.json(
      {
        configured: false,
        error: 'Missing AGORA_APP_ID or AGORA_APP_CERTIFICATE Worker secrets',
      },
      { status: 503, headers: { 'Cache-Control': 'no-store' } },
    );
  }

  let channel = (url.searchParams.get('channel') || '').trim();
  let uidRaw = url.searchParams.get('uid');
  let ttlRaw = url.searchParams.get('ttl');

  if (request.method === 'POST') {
    try {
      const body = await request.json();
      if (!channel && body?.channel) channel = String(body.channel).trim();
      if (uidRaw == null && body?.uid != null) uidRaw = body.uid;
      if (ttlRaw == null && body?.ttl != null) ttlRaw = body.ttl;
    } catch {
      // Ignore empty/non-JSON POST bodies and rely on query params
    }
  }

  channel = channel.replace(/[^a-zA-Z0-9_\-]/g, '').slice(0, 64);
  if (!channel) {
    return Response.json(
      {
        configured: true,
        service: 'watchparty-agora-token',
        colo: request.cf?.colo || '',
      },
      { headers: { 'Cache-Control': 'no-store' } },
    );
  }

  const uid = Math.max(0, Math.min(2147483647, Number.parseInt(String(uidRaw ?? '0'), 10) || 0));
  const ttl = Math.max(300, Math.min(86400, Number.parseInt(String(ttlRaw ?? '7200'), 10) || 7200));
  const nowSec = Math.floor(Date.now() / 1000);

  const token = await buildAgoraRtcToken007({
    appId,
    appCertificate: appCert,
    channelName: channel,
    uid,
    expireSeconds: ttl,
    issueTs: nowSec,
  });

  return Response.json(
    {
      configured: true,
      appId,
      token,
      channel,
      uid,
      ttl,
      expiresAt: nowSec + ttl,
      colo: request.cf?.colo || '',
    },
    { headers: { 'Cache-Control': 'no-store' } },
  );
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204 });
    }
    const url = new URL(request.url);
    return handleAgoraToken(request, env, url);
  },
};
