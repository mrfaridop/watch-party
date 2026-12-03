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

## Architecture

| Layer | Choice |
|---|---|
| UI | Jetpack Compose (Material 3), fully native |
| Video | One `WebView` running the real YouTube web player |
| Sync / chat / presence | Public MQTT broker (`broker.emqx.io`, fallback `broker.hivemq.com`) |
| MQTT client | `MqttMini` — a tiny hand-written MQTT 3.1.1 client, no third-party dependency |
| Transport topics | `watchparty/v1/<ROOM>/ev` and `watchparty/v1/<ROOM>/p/<clientId>` |

### Why a WebView for video?

YouTube's BotGuard / 403 protections cannot be solved by a pure native player.
Teleparty (and every watch-party app that supports "all" videos) runs the real
web player. Watch Party keeps that web player in a native Android `WebView`
widget and controls it through injected JavaScript — the app shell, chat, sync
and controls are 100% Compose. There is no bundled HTML web app.

### Sync model

Every player action carries a timestamp and the current video position:

```
{"type":"play","t":42.3,"ts":…}
{"type":"pause","t":42.3,"ts":…}
{"type":"seek","t":90.0,"ts":…}
```

Receivers apply the command and suppress their own echo for 1.5 s. While
playing, each side compares its position with the sender's projected position
and corrects drift above 2.5 s. The latest action wins, so either person can
control playback.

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
- [ ] Voice chat
- [ ] Queue / next-video voting
- [ ] Netflix / Prime providers
