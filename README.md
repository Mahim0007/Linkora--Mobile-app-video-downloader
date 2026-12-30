# Linkora — Mobile App Video Downloader

Save video & audio from any link: **YouTube, Facebook, Instagram, X, Reddit**.

Copy a link, open Linkora — resolutions and MP3 options appear instantly.
Guest mode works without an account; history and files stay on the phone.

## Highlights

- **Clipboard auto-detect** popup + Share Intent from other apps
- **Video** 4K/1080p/720p/360p and **audio** MP3 320/128 kbps, M4A
- **Download queue** built for 20–30 queued items without crashing:
  bounded parallelism (1 on low-RAM devices, 2 otherwise), streaming to
  disk (never whole file in RAM), persisted queue with pause/resume and
  HTTP Range resume after process death
- **On-device history** (SQLite): offline play, search, filters,
  share/rename/delete — works in guest mode
- **Studio players**: offline video player + audio player with waveform
- **Dark (Studio Graphite) + Light (Warm Paper)** themes from the Figma
  design system, 21 screens each
- **Low-end friendly**: heavy extraction/conversion runs on the server,
  bounded thumbnail cache, lazy lists, R8 shrinking, split ABIs

## Architecture

```
Android app (Kotlin + Jetpack Compose)
  → Cloudflare (WAF/DDoS/HTTPS)
  → API server (FastAPI, stateless)
  → Redis queue/cache → workers (yt-dlp + FFmpeg)
  → object storage + CDN signed links → phone Downloads folder
```

Design target: 100,000 concurrent users without crashing (queue +
admission control + cache/dedupe + autoscaling + CDN). Security:
parameterized queries, Argon2id/PBKDF2 password hashing, login rate
limiting with progressive delay, domain allowlist + SSRF protection,
sandboxed workers, signed short-lived download URLs, HTTPS only.

Full master plan: [`docs/linkora-master-plan.html`](docs/linkora-master-plan.html)

## Project layout

- `app/` — Android app (Kotlin, Jetpack Compose, Media3, OkHttp, Coil)
- `server/` — backend API (Python FastAPI + yt-dlp)
- `docs/` — master plan and design references

## Build the app

Requirements: JDK 17, Android SDK 34.

```bash
./gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/
```

## Run the server

See [`server/README.md`](server/README.md). Until a server URL is set in
the app (Settings → Server), the app runs in demo mode with sample
formats so the full UI/queue/history flow can be tested.

## Notes

- Positioned for your own, permitted, or public-domain content. The app
  has no login or age gate of its own, but it cannot bypass a platform's
  own login, age verification, private content, or DRM.
- iOS is planned later (shared logic can move to Kotlin Multiplatform;
  UI in SwiftUI).

## Publishing an update (in-app update)

Installed apps check GitHub Releases on launch. To ship an update:
1. Bump `versionCode`/`versionName` in `app/build.gradle.kts`.
2. Push to `main` (CI builds the APK artifact), or build locally.
3. Create a GitHub Release with tag `v<versionName>` (e.g. `v1.1.0`)
   and attach the release APK.
Users then see "Update available" inside the app; the APK downloads
in-app and installs over the existing app, keeping history and files.
