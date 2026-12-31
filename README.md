<div align="center">

# 🔗 Linkora

### Save video & audio from any link

**YouTube · Instagram · Facebook · X · Reddit**

Copy a link, open Linkora — thumbnail and title appear in about a second, resolutions and MP3 options right after.
Downloads run **on-device** (bundled yt-dlp + FFmpeg engine, SnapTube-style) — no server needed.
No account needed. History and files stay on your phone.

[![Android Build](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/android.yml/badge.svg)](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/android.yml)
[![Website](https://img.shields.io/badge/website-Download%20Linkora-E0342B?logo=googlechrome&logoColor=white)](https://mahim0007.github.io/Linkora--Mobile-app-video-downloader/)
![Platform](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![APK size](https://img.shields.io/badge/release%20APK-~55%20MB-E1306C)
![Min Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84?logo=android&logoColor=white)
![Min RAM](https://img.shields.io/badge/runs%20on-2%20GB%20RAM-101012)

[**🌐 Download Page & App Preview**](https://mahim0007.github.io/Linkora--Mobile-app-video-downloader/)

</div>

---

## ✨ Highlights

| | |
|---|---|
| 📋 **Clipboard popup** | Copy a link, open the app — thumbnail, resolutions and MP3 options show up instantly. Share Intent from other apps works too. |
| 🎬 **Video** | 4K / 1080p / 720p / 360p MP4 |
| 🎵 **Audio** | MP3 320 / 128 kbps, M4A 256 kbps extraction |
| 🧵 **Crash-proof queue** | Queue 20–30 downloads: bounded parallelism (1 on low-RAM phones, 2 otherwise), streaming to disk, pause/resume, survives app restart |
| 🗂️ **On-device history** | Every download saved on the phone — offline play, search, filters, share/rename/delete. Works in guest mode. |
| 🎧 **Studio players** | Offline video player + audio player with waveform, speed control, repeat. Audio plays in the **background** (Media3 session: notification + lock-screen/headset play-pause-next-previous over your downloaded songs) |
| ⚡ **Instant preview** | Paste a link → thumbnail + title in ~1 second while formats load in the background; repeat links resolve instantly from cache |
| 🔎 **Search** | In-app **YouTube** search runs on-device — tap a result for the usual format sheet. Other platforms are link-paste only |
| 📃 **Playlists** | Paste a playlist link → pick items with checkboxes (select all/none) → queue as best video (up to 1080p) or MP3 320. Resolved on-device, up to 50 items |
| 🔐 **Account recovery** | Forgot/reset password, email verification, change password (logs out other devices), delete account — all in-app. Reset/verification codes are emailed, so the server needs SMTP configured (below) |
| 💥 **Crash reports** | No third-party SDK: a crash is stored on-device (app/Android version, device model, stack trace — no personal data) and uploaded to your own server on next launch |
| 🌗 **Two themes** | Studio Graphite (dark) + Warm Paper (light), 21 screens each from the Figma design system |
| 🔄 **In-app updates** | New GitHub Release → "Update available" popup inside the app → downloads and installs over the existing app, keeping history and files |
| 🪶 **Low-end friendly** | Runs smoothly on **2 GB RAM** phones: bounded thumbnail cache, lazy lists, R8 shrinking, 1 parallel download on low-RAM devices. Release APK **~55 MB** (arm64-v8a only — the on-device yt-dlp + FFmpeg engine is bundled inside) |
| 🎨 **Figma-exact design** | Every screen matches the Figma design file (dark + light, extractors, players, auth, settings, error states) with Instrument Sans + JetBrains Mono |
| 🧪 **Emulator-tested** | Every build is launch-tested on a real Android emulator in CI before release — a crashing build never ships |

## 📋 Requirements

| | Minimum |
|---|---|
| 📱 **Android version** | **Android 7.0 (Nougat, API 24)** or newer — Android 7 through 15+ |
| 🧠 **Processor** | **64-bit ARM (arm64-v8a)** — virtually every phone since ~2016. Very old 32-bit-only phones are not supported |
| 🪶 **RAM** | **2 GB** minimum (4 GB recommended for the full experience) |
| 💾 **Storage** | **~55 MB** APK download + room for your downloaded files |

## 📱 Screens

Splash · Onboarding · Home + clipboard card + YouTube search · Format & Quality sheet ·
Playlist picker · Instagram / Facebook / X / Reddit extractors ·
Library & Downloads · Downloading + queue · Studio audio/video players ·
Sign in / forgot password / Profile (user & guest) · Settings · Storage ·
About/Privacy/Terms · Error / empty / loading states

## 🏗️ Architecture

```text
Android app (Kotlin + Jetpack Compose)
  → on-device engine (bundled yt-dlp + FFmpeg) — resolve + download on the phone
  → phone Downloads folder + on-device history
  → optional server (FastAPI) — only for accounts, Google sign-in,
    admin dashboard and login history
```

**Design target:** 100,000 concurrent users without crashing — queue +
admission control + cache/dedupe + autoscaling workers + CDN delivery.
The system slows down gracefully instead of falling over.

**Security:** parameterized queries (SQL-injection safe) · Argon2id password
hashing · login rate-limiting with progressive delay + lockout · domain
allowlist + SSRF protection · sandboxed workers · signed short-lived
download URLs · HTTPS only · encrypted tokens on device.
Full audit: [`docs/security-checklist.md`](docs/security-checklist.md)

## 🚀 Releases & updates

Every version is published on the
[**Releases**](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/releases)
page — `v1.0.0`, `v1.1.0`, `v1.2.0`, … — with the APK attached for direct
download. Installed apps check for a new release on launch and offer the
update in-app; no manual re-download needed.

### Publishing a new version

1. Bump `versionCode` / `versionName` in `app/build.gradle.kts`
2. Push a tag: `v<versionName>` (e.g. `v1.1.0`)
3. GitHub Actions builds the APK and publishes the Release automatically
4. Users get the in-app update popup

## 🛠️ Build from source

Requirements: JDK 17, Android SDK 35.

```bash
bash gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/
```

Backend: see [`server/README.md`](server/README.md). The app downloads
fully on-device with no server configured. Setting a server URL
(Settings → Server) enables accounts, Google sign-in, password reset,
crash-report upload and the admin dashboard; those features say so
in-app when no server is configured.

## 🔑 Optional setup (Google sign-in, email, push)

These need accounts/keys only the project owner can create; the app and
server code for them is ready and stays honestly disabled until then.

**Password-reset / verification emails (SMTP).** Set the server's SMTP
environment variables (see `server/.env.example`). Without SMTP, reset
and verification codes cannot be emailed; a non-production server
returns the code in the API response (`dev_*_token`) and the app
prefills it, so the flow can be tested end to end.

**Google sign-in.** Fully wired in the app (Credential Manager →
`Api.googleLogin(idToken)` → server `POST /api/auth/google`, which
verifies the ID token and creates/links the account). It only needs
OAuth client IDs, which only the project owner can create; until then
tapping "Continue with Google" explains the missing setup instead of
faking success. To enable:

1. In [Google Cloud Console](https://console.cloud.google.com/apis/credentials),
   create an OAuth consent screen and two OAuth client IDs:
   a **Web application** client (its ID is the audience the server
   verifies and the one the app requests tokens for) and an **Android**
   client (package `app.linkora` + your signing certificate SHA-1 —
   add both the debug and release keystore SHA-1 fingerprints).
2. Server: set `GOOGLE_CLIENT_ID=<web client ID>`.
3. App build: set env `GOOGLE_CLIENT_ID=<web client ID>` (or
   `-PgoogleClientId=...`; in GitHub Actions, add it as a repository
   variable/secret and pass it to the build step) so
   `BuildConfig.GOOGLE_CLIENT_ID` is filled, then rebuild/re-release.

**Push notifications (FCM).** Not bundled: no Firebase dependency in
the app. The server already accepts device-token registration
(`POST/DELETE /api/me/push-token`) and the app has
`Api.registerPushToken/unregisterPushToken` ready. To enable later:
create a Firebase project, add `google-services.json` + the
`firebase-messaging` dependency, register the FCM token after sign-in,
and add server-side sending. Download-complete and playback
notifications are local and already work without FCM.

## 📁 Project layout

```text
app/      Android app — Kotlin, Jetpack Compose, Media3, OkHttp, Coil
server/   Backend API — Python FastAPI + yt-dlp, Redis, Postgres
docs/     Master plan, security checklist, design references
```

## 📝 Notes

- Positioned for your own, permitted, or public-domain content. The app has
  no login or age gate of its own, but it cannot bypass a platform's own
  login, age verification, private content, or DRM.
- iOS is planned later (shared logic can move to Kotlin Multiplatform;
  UI in SwiftUI).

<div align="center">

**Linkora v1.0 · Studio Edition** — made with ❤️ in Dhaka, Bangladesh 🇧🇩

</div>
