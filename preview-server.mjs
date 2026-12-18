import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const PORT = 3000;
const GRADLE_RELEASE_UNIVERSAL = path.join(ROOT, 'app', 'build', 'outputs', 'apk', 'release', 'app-release.apk');
const GRADLE_RELEASE_ARM64 = path.join(ROOT, 'app', 'build', 'outputs', 'apk', 'release', 'app-arm64-v8a-release.apk');
const PREVIEW_APK_PATH = path.join(ROOT, '.build-outputs', 'WatchParty.apk');
const APK_PATH = path.join(ROOT, 'WatchParty.apk');
const ZIP_PATH = path.join(ROOT, '.build-outputs', 'WatchParty-Android.zip');
const GRADLE_FILE = path.join(ROOT, 'app', 'build.gradle.kts');
const FALLBACK_VERSION = '1.1.11';
const FALLBACK_BUILD_NUM = 127;
const FALLBACK_GITHUB_APK_URL = 'https://github.com/mrfaridop/watch-party/releases/latest/download/WatchParty.apk';
const FALLBACK_RELEASE_NOTES = 'Watch Party v1.1.11 (Build 127): Migrated from embedded Cronet to Google Play Services Cronet to reduce APK size by ~5.4 MB with automatic DefaultHttpDataSource fallback, and updated preview-server.mjs to read version metadata from Gradle.';

function readAppMeta() {
  try {
    const text = fs.readFileSync(GRADLE_FILE, 'utf8');
    const verMatch = /versionName\s*=\s*"([^"]+)"/.exec(text);
    const codeMatch = /versionCode\s*=\s*(\d+)/.exec(text);
    const urlMatch = /resValue\(\s*"string"\s*,\s*"wp_default_apk_url"\s*,\s*"([^"]+)"\s*\)/.exec(text);
    const notesMatch = /resValue\(\s*"string"\s*,\s*"wp_release_notes"\s*,\s*"([^"]*)"\s*\)/.exec(text);
    return {
      version: verMatch ? verMatch[1].trim() : FALLBACK_VERSION,
      buildNum: codeMatch ? Number(codeMatch[1]) : FALLBACK_BUILD_NUM,
      githubApkUrl: urlMatch ? urlMatch[1].trim() : FALLBACK_GITHUB_APK_URL,
      releaseNotes: notesMatch ? notesMatch[1].trim() : FALLBACK_RELEASE_NOTES,
    };
  } catch {
    return {
      version: FALLBACK_VERSION,
      buildNum: FALLBACK_BUILD_NUM,
      githubApkUrl: FALLBACK_GITHUB_APK_URL,
      releaseNotes: FALLBACK_RELEASE_NOTES,
    };
  }
}

function pickExistingFile(...candidates) {
  for (const p of candidates) {
    try {
      if (fs.existsSync(p) && fs.statSync(p).size > 0) return p;
    } catch {
      // try next
    }
  }
  return candidates[candidates.length - 1];
}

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
    'X-Content-Type-Options': 'nosniff',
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
  const { version: VERSION, buildNum: BUILD_NUM, githubApkUrl: GITHUB_APK_URL, releaseNotes: RELEASE_NOTES } = readAppMeta();
  const activeReleaseApk = pickExistingFile(GRADLE_RELEASE_UNIVERSAL, PREVIEW_APK_PATH, APK_PATH, GRADLE_RELEASE_ARM64);

  if (urlPath === '/version.json') {
    const payload = JSON.stringify({
      versionCode: BUILD_NUM,
      versionName: VERSION,
      apkUrl: GITHUB_APK_URL,
      downloadPageUrl: GITHUB_APK_URL,
      releaseNotes: RELEASE_NOTES,
      apkSizeBytes: fileSizeBytes(activeReleaseApk),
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
      activeReleaseApk,
      'application/vnd.android.package-archive',
      `WatchParty-v${VERSION}.apk`,
    );
  }

  if (urlPath === '/WatchParty-v7a.apk' || urlPath === `/WatchParty-v7a-v${VERSION}.apk`) {
    return sendFileWithRange(
      req,
      res,
      activeReleaseApk,
      'application/vnd.android.package-archive',
      `WatchParty-v${VERSION}.apk`,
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

  const apkSize = fileMb(activeReleaseApk);
  const hasZip = fs.existsSync(ZIP_PATH);
  const zipSize = hasZip ? fileMb(ZIP_PATH) : '0.0';
  const zipButton = hasZip
    ? `<a class="btn secondary" href="/WatchParty-Android.zip" download="WatchParty-Android-v${VERSION}.zip">Download Source ZIP (${zipSize} MB)</a>`
    : '';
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
    <p>Agora HD Voice (India), synced YouTube &amp; Google Drive ExoPlayer, live music volume balance, PiP &amp; background playback.</p>
    <a class="btn primary" href="/WatchParty.apk" download="WatchParty-v${VERSION}.apk">Download Release APK (${apkSize} MB)</a>
    ${zipButton}
    <button class="btn copy" id="copyBtn" type="button">Copy Direct APK Link</button>
    <div class="note" id="copyNote">Universal APK (works on all 64-bit &amp; 32-bit Android phones).</div>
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
