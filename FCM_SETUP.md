# Watch Party — Firebase & FCM Integration Guide (Google AI Studio)

Everything safe for a public repository is already included here:
- `firebase-applet-config.json` — public client Firebase config
- `firestore.rules` — updated rules with `/fcmTokens/{uid}`, `/groupInvites/{groupId}`, and `1..12` member rooms
- `storage.rules` — rules for cloud-synced voice notes (`voice_notes/{roomCode}/{msgId}.m4a`, `audio/mp4`, max `8 MB`)
- `firebase.json` & `.firebaserc` — binds `firestore.rules` to the named Firestore database and `storage.rules` to Storage
- `app/watchparty.keystore` & `unifiedKeystoreB64` in `app/build.gradle.kts` — unified Android signing keystore (auto-generates `app/google-services.json` during builds)

> **Security Note:** Never commit a Firebase Admin **Service Account JSON private key** to this public GitHub repo. Configure it strictly in Firebase Console / Google AI Studio secrets.

## Identifiers
- **Firebase Project ID:** `gen-lang-client-0663837466`
- **Firestore Database ID:** `ai-studio-watchparty-722e2b2b-ae77-4686-af69-d4ad5a57caeb`
- **Storage Bucket:** `gen-lang-client-0663837466.firebasestorage.app`
- **FCM Sender ID / Project Number:** `342144960790`
- **Android Package Name:** `com.watchparty.app`
- **Android Firebase App ID:** `1:342144960790:android:39b1776b339e67ea4ce837`
- **Unified Signing SHA-1:** `46:27:C7:BD:FC:35:BC:1C:93:14:99:66:A3:16:B0:F3:FC:36:0D:4A`

## Deploy Rules
```bash
npx -y firebase-tools@latest login --no-localhost
npx -y firebase-tools@latest deploy --only firestore:rules,storage
```

## Firestore Collections Used by v1.1.0
- `/fcmTokens/{uid}` — `{ uid, token, platform: "android", appVersionCode, updatedAt }`
- `/groupInvites/{groupId}` — `3..12` member group rooms & ringing invites (`inviteStatus: "ringing"`)
- `/rooms/{roomCode}/messages/{msgId}` — chat & voice notes (`<<wp:vn:sec:label|https://...>>`)

## FCM Data Payload Schema (`WpFirebaseMessagingService.kt`)
Send **high-priority data-only** messages via FCM HTTP v1 API to the recipient's token from `/fcmTokens/{uid}`:

- **1-to-1 / Group Room Invite:**
  ```json
  {
    "type": "room_invite",
    "roomCode": "ABCDEFGHJKLM",
    "fromName": "Sender Name",
    "fromEmail": "sender@gmail.com",
    "inviteId": "inv-12345",
    "inviteAtMs": "1734400000000"
  }
  ```
  (Use `"type": "group_invite"` with optional `"groupTitle"` for group watch parties.)

- **Chat Message Alert:**
  ```json
  {
    "type": "chat_message",
    "roomCode": "ABCDEFGHJKLM",
    "title": "Sender Name",
    "body": "Message preview"
  }
  ```
