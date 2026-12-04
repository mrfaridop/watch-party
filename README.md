# Watch Party

Private, 2-person YouTube watch-party app — native **Kotlin + Jetpack Compose**,
no HTML UI. Inspired by Teleparty's hybrid playback model, rebuilt from scratch.

## What it does

- **Create / join a room** with a 6-character code.
- **Watch YouTube together in sync** — play, pause and seek are mirrored to the
  other phone in under a second.
- **Chat** inside the room.
- **Presence** — both phones show each other as online.
- Works without an account, OTP, card, or paid backend.

## UI

The whole interface is native Jetpack Compose and follows DuoCall's WhatsApp-style
design language: light `#F0F2F5` home, dark `#0B141A` room, emerald `#00A884`
gradients, Plus Jakarta Sans, rounded cards, presence dots and chat bubbles.

The room has two tabs, Teleparty-style:

- **Browse** — the full YouTube website in a native `WebView`. The app watches
  the URL and shows a **Load in Party** bar for the current video.
- **Party** — the selected video plays in a **native ExoPlayer (Media3)** surface,
  synced across both phones.

## Architecture

| Layer | Choice |
|---|---|
| UI | Jetpack Compose (Material 3), fully native |
| Browse | One `WebView` running the real YouTube website |
| Party playback | Native **ExoPlayer (Media3)** with an on-device YouTube stream resolver |
| Sync / chat / presence | Public MQTT broker, chosen deterministically from the room code (`broker.emqx.io` or `broker.hivemq.com`) |
| MQTT client | `MqttMini` — a tiny hand-written MQTT 3.1.1 client, no third-party dependency |
| Transport topics | `watchparty/v1/<ROOM>/ev` and `watchparty/v1/<ROOM>/p/<clientId>` |

### How the Party tab gets YouTube streams

`YoutubeResolver` calls YouTube's `youtubei/v1/player` endpoint **on the device**
(phone IP, not a datacenter), trying IOS_PRODUCER → ANDROID → IOS → TVHTML5 →
ANDROID_VR clients. ExoPlayer then plays either a muxed progressive file or an
adaptive video+audio pair merged with `MergingMediaSource`.

This is the same approach DuoCall uses. It is not guaranteed for every video:
if YouTube refuses a stream URL (403 / BotGuard / SABR-only), that video can fail
to play in the Party tab while still working in the Browse tab's web player.

### Sync model

Every player action carries a timestamp and the current video position:

```
{"type":"load","vid":"dQw4w9WgXcQ"}
{"type":"play","t":42.3,"ts":…}
{"type":"pause","t":42.3,"ts":…}
{"type":"seek","t":90.0,"ts":…}
{"type":"state","vid":"…","t":42.3,"playing":true}   // heartbeat
```

- Events fired before MQTT finishes connecting are kept in an outbox and
  flushed on CONNACK.
- A phone that joins sends `syncreq`; the other side resends the video,
  position and play/pause state three times.
- The peer that performed the last action is the **leader** and broadcasts a
  `state` heartbeat every 2.5 s. Receivers apply commands and suppress their
  own echo for 1.5 s; drift above 2.5 s is corrected. Either person can take
  control by pressing Play/Pause/Seek.
- A play/pause/seek is retried for up to 40 s until the ExoPlayer/YouTube
  video is genuinely ready, so a slow stream resolve cannot swallow it.
- If the leader is silent for 8 s (offline or simultaneous action), the other
  peer takes over.

## Build

Requirements: JDK 17, Android SDK 34, Gradle 8.7+.

```bash
cp keystore.properties.example keystore.properties   # fill in the password
gradle assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

The release keystore (`app/watchparty.keystore`, alias `watchparty`) is kept in
the repository so every future update installs over the previous APK with the
same signature. The password lives in `keystore.properties` (git-ignored).

## Roadmap

- [x] Rooms, chat, presence
- [x] Synced YouTube playback (play / pause / seek + drift correction)
- [x] Browse full YouTube + native ExoPlayer party playback + skip 15s + system messages
- [ ] Voice chat
- [ ] Queue / next-video voting
- [ ] Netflix / Prime providers
