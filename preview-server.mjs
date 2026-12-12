import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const PORT = 3000;
const APK_PATH = path.join(ROOT, 'WatchParty.apk');
const DEBUG_APK_PATH = path.join(ROOT, '.build-outputs', 'app-debug.apk');
const ZIP_PATH = path.join(ROOT, '.build-outputs', 'WatchParty-Android.zip');
const VERSION = '0.3.79';
const BUILD_NUM = 93;
const GITHUB_APK_URL = 'https://github.com/mrfaridop/watch-party/raw/refs/heads/main/WatchParty.apk';
const RELEASE_NOTES = 'Android 10 & MediaTek/TECNO Mic Fix: fixed silent or blocked microphone capture on Android 10 (API 29) and MediaTek/Transsion devices by switching to universal AudioSource.MIC with WebRTC software AEC3/NS and standard latency, plus a self-healing dead-mic watchdog that automatically falls back to VOICE_RECOGNITION if an OEM HAL ever outputs silent PCM or fails AudioRecord.';

function fileSizeBytes(filePath) {
  try {
    return fs.statSync(filePath).size;
  } catch {
    return 0;
  }
}

function fileMb(filePath) {
  const bytes = fileSizeBytes(filePath);
  return bytes > 0 ? (bytes / (1024 * 1024)).toFixed(1) : '0.0';
}

function sendFileWithRange(req, res, filePath, contentType, downloadName) {
  if (!fs.existsSync(filePath)) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end('File not found');
    return;
  }
  const stat = fs.statSync(filePath);
  const total = stat.size;
  const headers = {
    'Content-Type': contentType,
    'Accept-Ranges': 'bytes',
    'Cache-Control': 'no-store',
    'Content-Disposition': `attachment; filename="${downloadName}"`,
  };
  const range = req.headers.range;
  if (range) {
    const match = /^bytes=(\d*)-(\d*)$/.exec(range.trim());
    let start = NaN;
    let end = NaN;
    if (match && (match[1] !== '' || match[2] !== '')) {
      if (match[1] === '') {
        // Suffix byte range: bytes=-N (last N bytes)
        const suffixLen = Number(match[2]);
        if (Number.isFinite(suffixLen) && suffixLen > 0 && total > 0) {
          start = Math.max(0, total - suffixLen);
          end = total - 1;
        }
      } else {
        start = Number(match[1]);
        end = match[2] !== '' ? Math.min(Number(match[2]), total - 1) : total - 1;
      }
    }
    if (!Number.isFinite(start) || !Number.isFinite(end) || start < 0 || start > end || start >= total) {
      res.writeHead(416, {
        'Content-Range': `bytes */${total}`,
        'Cache-Control': 'no-store',
      });
      res.end();
      return;
    }
    headers['Content-Range'] = `bytes ${start}-${end}/${total}`;
    headers['Content-Length'] = String(end - start + 1);
    res.writeHead(206, headers);
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    const stream = fs.createReadStream(filePath, { start, end });
    stream.on('error', () => {
      if (!res.headersSent) res.writeHead(500);
      res.destroy();
    });
    res.on('close', () => stream.destroy());
    stream.pipe(res);
    return;
  }
  headers['Content-Length'] = String(total);
  res.writeHead(200, headers);
  if (req.method === 'HEAD') {
    res.end();
    return;
  }
  const stream = fs.createReadStream(filePath);
  stream.on('error', () => {
    if (!res.headersSent) res.writeHead(500);
    res.destroy();
  });
  res.on('close', () => stream.destroy());
  stream.pipe(res);
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];

  if (urlPath === '/version.json') {
    const rawProto = req.headers['x-forwarded-proto'];
    const proto = (rawProto || (req.socket?.encrypted ? 'https' : 'http')).toString().split(',')[0].trim();
    const host = (req.headers['x-forwarded-host'] || req.headers.host || '').toString().split(',')[0].trim();
    const origin = host ? `${proto}://${host}` : 'https://ais-pre-atvpwphc26widgg4hoqxw2-699899147517.asia-southeast1.run.app';
    const payload = JSON.stringify({
      versionCode: BUILD_NUM,
      versionName: VERSION,
      apkUrl: GITHUB_APK_URL,
      downloadPageUrl: GITHUB_APK_URL,
      releaseNotes: RELEASE_NOTES,
      apkSizeBytes: fileSizeBytes(APK_PATH),
    });
    res.writeHead(200, {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      'Access-Control-Allow-Origin': '*',
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    res.end(payload);
    return;
  }

  if (urlPath === '/WatchParty.apk' || urlPath === `/WatchParty-v${VERSION}.apk`) {
    return sendFileWithRange(
      req,
      res,
      APK_PATH,
      'application/vnd.android.package-archive',
      `WatchParty-v${VERSION}.apk`,
    );
  }

  if (urlPath === '/app-debug.apk' || urlPath === '/WatchParty-debug.apk' || urlPath === `/WatchParty-debug-v${VERSION}.apk`) {
    return sendFileWithRange(
      req,
      res,
      DEBUG_APK_PATH,
      'application/vnd.android.package-archive',
      `WatchParty-debug-v${VERSION}.apk`,
    );
  }

  if (urlPath === '/WatchParty-Android.zip') {
    return sendFileWithRange(
      req,
      res,
      ZIP_PATH,
      'application/zip',
      `WatchParty-Android-v${VERSION}.zip`,
    );
  }

  const apkSize = fileMb(APK_PATH);
  const debugApkSize = fileMb(DEBUG_APK_PATH);
  const zipSize = fileMb(ZIP_PATH);
  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>Watch Party Android — v${VERSION}</title>
<style>
  * { box-sizing: border-box; }
  body {
    margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
    background: #0b141a; color: #e9edef; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    padding: 20px;
  }
  .card {
    width: 100%; max-width: 420px; background: #111b21; border: 1px solid #233138;
    border-radius: 20px; padding: 24px; box-shadow: 0 18px 40px rgba(0,0,0,0.45);
  }
  .badge {
    display: inline-block; padding: 5px 11px; border-radius: 999px; font-size: 12px; font-weight: 600;
    background: rgba(0,168,132,0.16); color: #25d366; border: 1px solid rgba(37,211,102,0.3);
  }
  h1 { margin: 14px 0 6px; font-size: 24px; }
  p { margin: 0 0 18px; color: #8696a0; font-size: 14px; line-height: 1.5; }
  .btn {
    display: block; width: 100%; text-align: center; text-decoration: none; cursor: pointer;
    padding: 13px 16px; border-radius: 12px; font-size: 15px; font-weight: 600; border: 0; margin-bottom: 10px;
  }
  .primary { background: #00a884; color: #06130f; }
  .secondary { background: #202c33; color: #e9edef; border: 1px solid #2a3942; }
  .copy { background: transparent; color: #25d366; border: 1px solid rgba(37,211,102,0.35); font-size: 13px; padding: 10px; }
  .note { margin-top: 8px; font-size: 12px; color: #8696a0; text-align: center; }
</style>
</head>
<body>
  <div class="card">
    <div class="badge">v${VERSION} (Build ${BUILD_NUM}) · Native Android APK</div>
    <h1>Watch Party</h1>
    <p>Synced YouTube ExoPlayer, live 2-person voice chat, synced music volume slider, PiP &amp; background playback.</p>
    <a class="btn primary" href="/WatchParty.apk" download="WatchParty-v${VERSION}.apk">Download Release APK (${apkSize} MB)</a>
    <a class="btn secondary" href="/WatchParty-debug.apk" download="WatchParty-debug-v${VERSION}.apk">Download Debug APK (${debugApkSize} MB)</a>
    <a class="btn secondary" href="/WatchParty-Android.zip" download="WatchParty-Android-v${VERSION}.zip">Download Source ZIP (${zipSize} MB)</a>
    <button class="btn copy" id="copyBtn" type="button">Copy Direct APK Link</button>
    <div class="note" id="copyNote">Direct download works on Android Chrome &amp; desktop.</div>
  </div>
  <script>
    document.getElementById('copyBtn').addEventListener('click', async () => {
      const url = '${GITHUB_APK_URL}';
      try {
        await navigator.clipboard.writeText(url);
        document.getElementById('copyNote').textContent = 'Copied: ' + url;
      } catch {
        document.getElementById('copyNote').textContent = url;
      }
    });
  </script>
</body>
</html>`;

  res.writeHead(200, {
    'Content-Type': 'text/html; charset=utf-8',
    'Cache-Control': 'no-store',
  });
  res.end(html);
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`Watch Party APK preview server listening on http://0.0.0.0:${PORT}`);
});
