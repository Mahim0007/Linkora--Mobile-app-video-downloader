# Linkora — Feature Gap Audit (Industry Standard vs বর্তমান অবস্থা)

**তারিখ:** ৩০ ডিসেম্বর ২০২৬ · **পদ্ধতি:** পুরো codebase পড়ে যাচাই (Android Kotlin/Compose app + `server/` FastAPI backend), server test চালানো হয়েছে — **12 passed**।

**Severity:** 🔴 must-have (না থাকলে user আটকে যাবে/বিশ্বাস হারাবে) · 🟡 should-have (industry standard, প্রতিযোগীরা সবাই দেয়) · 🟢 nice-to-have
**Effort:** S = ছোট (কয়েক ঘণ্টা) · M = মাঝারি (১–৩ দিন) · L = বড় (সপ্তাহ+)
**Server লাগবে?** = feature চালু করতে backend deploy আগে দরকার কিনা।

> ⚠️ সবচেয়ে বড় সত্য: **backend server এখনো deploy হয়নি**, অ্যাপ demo mode-এ চলে। নিচের অনেক feature-এর code তৈরি থাকলেও server ছাড়া আসল download/login কাজ করবে না। তাই priority list-এ server deploy সবার উপরে।

---

## ১. ✅ যা আছে (code-এ verified)

### Download core
- ৫ platform (YouTube/Facebook/Instagram/X/Reddit) link resolve — `server/app/ytdlp_service.py`, domain allowlist + SSRF guard `server/app/security.py`
- Clipboard auto-detect popup (একই link বারবার দেখায় না, settings-এ off করা যায়) — `MainActivity.kt:142`
- Share Intent (অন্য অ্যাপ থেকে share করে download) — `AndroidManifest.xml`
- Format/quality sheet: 4K/1080p/720p/360p MP4, MP3 320/128, M4A 256 — `ui/Home.kt` FormatSheet
- Crash-proof queue: ২০–৩০টা queue, low-RAM ফোনে ১টা / অন্যথায় ২টা parallel, pause/resume/cancel/retry, HTTP Range resume, অ্যাপ restart হলেও queue ফিরে আসে — `download/DownloadEngine.kt`
- Foreground service + progress/completion notification — `download/DownloadService.kt`
- Wi-Fi only downloads setting, default quality/audio setting — `ui/Account.kt` Settings
- Server-side queue + admission control (ভিড় হলে 503 + Retry-After, crash নয়), cache/dedupe — `server/app/jobs.py`, `cache.py`

### Account / Auth
- Email/password register+login, guest mode (login ছাড়া download) — `server/app/main.py`, `ui/Account.kt`
- **Stay logged in**: encrypted token (Android Keystore), auto-refresh, restart-এর পরও login থাকে — `data/Prefs.kt`, `net/Api.kt`
- Login history + devices/sessions list, অন্য device logout — `/api/me/sessions`, `/api/me/login-history`, Profile UI
- Locked admin API (মোট user, active device, recent login) — `/api/admin/overview` (token ছাড়া 404)
- Argon2id password hash, login rate-limit + progressive delay + lockout, refresh-token rotation + reuse detection — `server/app/security.py`, `ratelimit.py`
- SQL injection protection (parameterized query সব জায়গায়), HTTPS-only, error hiding — `docs/security-checklist.md`

### Library / Player
- On-phone history (SQLite), search, platform/kind filter, empty/no-results/error state — `ui/Library.kt`, `data/Db.kt`
- File options: play/share/rename/delete + confirm dialog
- Offline video player + studio audio player (waveform, seek, repeat, speed 1–2x, prev/next) — `ui/Player.kt` (Media3 ExoPlayer)
- Dark (Studio Graphite) + Light (Warm Paper) + System theme — `theme/Theme.kt`

### App basics / Distribution
- Splash screen, loading skeleton, error card (invalid/private/offline/server-busy আলাদা message)
- **Signed release APK (2.4 MB)** + GitHub Releases (v1.0.0/v1.0.1)
- **In-app update**: নতুন release এলে অ্যাপের ভিতরে popup, download+install, history থাকে — `update/Updater.kt`
- Aesthetic README, security checklist doc, master plan doc
- Low-end optimization: R8 shrinking, bounded thumbnail cache (Coil 12% heap), streaming download (পুরো file RAM-এ নয়)

---

## ২. ❌ যা missing

### A. Account / Auth

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| **Forgot password** | 🔴 must | M | হ্যাঁ (+email) | UI-তে "Forgot password?" লেখা আছে (`Account.kt:123`) কিন্তু click-এ কিছু হয় না — dead button! Password ভুললে user চিরতরে আটকে যাবে |
| **Email sending** (SMTP/Resend ইত্যাদি) | 🔴 must | M | হ্যাঁ | Server-এ কোনো email পাঠানোর ব্যবস্থাই নেই — forgot password + verification দুটোরই ভিত্তি এটা |
| Email verification | 🟡 should | M | হ্যাঁ (+email) | ভুয়া email দিয়ে account খোলা যায় এখন |
| Change password (logged-in) | 🟡 should | S | হ্যাঁ | Endpoint-ই নেই |
| Delete account | 🟡 should | S | হ্যাঁ | Play Store-এ গেলে বাধ্যতামূলক; privacy-র জন্যও দরকার |
| Google login | 🟡 should | M | হ্যাঁ | Figma design-এ ছিল, code-এ নেই। Signup friction অনেক কমায় |
| Apple login | 🟢 nice | M | হ্যাঁ | iOS এলে লাগবে; Android-এ দরকার নেই |
| 2FA (TOTP) | 🟢 nice | M | হ্যাঁ | Downloader অ্যাপে কম প্রচলিত, পরে |
| Profile edit (নাম/avatar) | 🟢 nice | S | হ্যাঁ | এখন শুধু email-এর প্রথম অংশ নাম হিসেবে দেখায় |
| History sync across devices | 🟡 should | M | হ্যাঁ | Profile-এ "Synced across devices" লেখা আছে কিন্তু আসলে sync হয় না — history শুধু ফোনে। লেখাটা হয় ঠিক করতে হবে, নয় sync বানাতে হবে |

### B. Download core (SnapTube/VidMate-এর মূল শক্তি)

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| **Playlist / batch download** | 🟡 should | M | হ্যাঁ | Server-এ `--no-playlist` hard-coded (`ytdlp_service.py:78,208`) — playlist link দিলে শুধু একটা video আসবে। SnapTube-এর সবচেয়ে চাওয়া feature |
| Built-in search / browser | 🟡 should | L | আংশিক | SnapTube/VidMate-এ অ্যাপের ভিতরেই YouTube search করে download। Linkora-তে শুধু link paste — এটাই সবচেয়ে বড় UX gap প্রতিযোগীদের তুলনায় |
| Subtitle download (SRT) | 🟢 nice | S | হ্যাঁ | yt-dlp দিয়েই সহজে হয় |
| Thumbnail download | 🟢 nice | S | না | Thumbnail URL আছেই, save button যোগ করলেই হয় |
| Download speed limit | 🟢 nice | S | না | Engine-এ throttle যোগ করা সহজ |
| Scheduled downloads (রাতে Wi-Fi-তে) | 🟢 nice | M | না | WorkManager লাগবে |
| Format conversion (download-এর পর MP4→MP3 ইত্যাদি) | 🟢 nice | M | হ্যাঁ | Server-এ FFmpeg আছেই |
| Trending / home feed | 🟢 nice | L | হ্যাঁ | Content discovery; copyright/policy ঝুঁকি আছে |
| একাধিক link একসাথে paste (batch text) | 🟢 nice | S | না | Clipboard-এ অনেক link থাকলে সবগুলো queue |
| Download folder বেছে নেওয়া | 🟡 should | S | না | Settings-এ "/Downloads/Linkora" দেখায় কিন্তু click-এ কিছু হয় না (`Account.kt` CycleRow খালি) — dead row |

### C. Library / Player

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| **Background audio playback** | 🟡 should | M | না | Player অ্যাপের ভিতরে; screen off/অন্য অ্যাপে গেলে গান বন্ধ। MediaSession + foreground service লাগবে (`media3-session` dependency-ই নেই)। Music downloader হিসেবে এটা বড় gap |
| Sort options (নতুন/পুরনো/নাম/size) | 🟡 should | S | না | এখন শুধু filter+search; sort নেই |
| Favorites / playlist (নিজের collection) | 🟡 should | M | না | DB schema-তে favorite column-ই নেই (`Db.kt`) |
| Storage manager | 🟡 should | M | না | Profile-এ "Storage & cache" row আছে কিন্তু click করলে history-তেই যায় — আসল manager (cache clear, বড় file list) নেই |
| Picture-in-Picture (PiP) | 🟢 nice | S | না | Video দেখতে দেখতে অন্য কাজ |
| Cast (Chromecast) | 🟢 nice | M | না | |
| Sleep timer | 🟢 nice | S | না | Audio player-এর standard feature |
| Equalizer / lyrics | 🟢 nice | M | না | |
| Multi-select (একসাথে অনেক file delete/share) | 🟡 should | S | না | Library বড় হলে দরকার |

### D. App basics (সব consumer app-এ থাকে)

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| **Crash reporting** (Sentry/Crashlytics) | 🔴 must | S | না | এখন user-এর ফোনে crash হলে আপনি জানতেই পারবেন না। কোনো dependency-ই নেই (`app/build.gradle.kts`) |
| **Privacy Policy / Terms / About screen** | 🔴 must | S | না | কোথাও নেই। Play Store-এর জন্য বাধ্যতামূলক, user trust-এর জন্যও |
| Onboarding (প্রথমবার guide) | 🟡 should | S | না | Splash-এর পর সরাসরি Home; clipboard feature-টা user নিজে আবিষ্কার করতে হবে |
| Push notifications (FCM) | 🟡 should | M | হ্যাঁ | এখন শুধু local notification (download complete)। Update/announcement পাঠানোর উপায় নেই |
| Help / FAQ screen | 🟡 should | S | না | "কীভাবে download করব" — নতুন user-এর প্রথম প্রশ্ন |
| Share app / Rate app prompt | 🟢 nice | S | না | Growth-এর জন্য |
| Multi-language (বাংলা!) | 🟡 should | M | না | সব লেখা hard-coded English (`strings.xml`-ই নেই)। বাংলাদেশি user-এর জন্য বাংলা UI বড় সুবিধা |
| Accessibility (TalkBack labels) | 🟡 should | S | না | মাত্র ৬ জায়গায় contentDescription, বাকি icon-এ null — screen reader-এ অ্যাপ প্রায় ব্যবহার-অযোগ্য |
| App shortcuts / widget | 🟢 nice | S | না | |
| Notification permission explanation | 🟢 nice | S | না | এখন সরাসরি system prompt |

### E. Server / Ops

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| **Server deploy (24/7 online)** | 🔴 must | M | — | এটাই মূল blocker: deploy না হলে আসল download/login কিছুই চলবে না, অ্যাপ demo mode-এ আটকে |
| Monitoring + alerts (down হলে জানা) | 🔴 must | S | হ্যাঁ | `/health` endpoint আছে, কিন্তু কেউ watch করে না — server পড়ে গেলে user-ই আগে জানবে |
| Admin dashboard UI | 🟡 should | M | হ্যাঁ | Admin API আছে, কিন্তু দেখতে হলে curl লাগে — browser page নেই |
| Backup automation চালু করা | 🟡 should | S | হ্যাঁ | `server/scripts/backup-db.sh` তৈরি, cron + off-box copy বসানো বাকি |
| CDN + object storage (R2) | 🟡 should | M | হ্যাঁ | এখন file server disk থেকে যায়; ১ লাখ user scale-এ CDN লাগবেই (design doc-এ পরিকল্পনা আছে) |
| Redis/Postgres production setup | 🟡 should | M | হ্যাঁ | Code ready, deploy-এর সময় বসাতে হবে; এখন in-process queue (১টা worker) |
| yt-dlp auto-update | 🟡 should | S | হ্যাঁ | YouTube প্রায়ই format বদলায়; yt-dlp পুরনো হলেই download ভাঙে — weekly update cron জরুরি |
| Log aggregation | 🟢 nice | S | হ্যাঁ | |

### F. Monetization (শুধু নোট)

| Feature | Severity | Effort | Server লাগবে? | মন্তব্য |
|---|---|---|---|---|
| Ads (AdMob) / Subscription | 🟢 পরে | M | আংশিক | SnapTube/VidMate ads দিয়েই চলে। এখন কিছুই নেই — user বাড়লে সিদ্ধান্ত। AdMob যোগ করলে APK size/RAM বাড়বে, low-end লক্ষ্যের সাথে মিলিয়ে ভাবতে হবে |

### G. Distribution

| Feature | অবস্থা | মন্তব্য |
|---|---|---|
| Signed release + GitHub Releases | ✅ done | v1.0.1 signed, 2.4 MB |
| In-app update | ✅ done | GitHub Releases check করে |
| Play Store readiness | ❌ | YouTube downloader Play Store policy-তে সাধারণত reject হয় — direct APK-ই বাস্তব পথ (আগেই আলোচনা হয়েছে)। গেলে privacy policy, data-safety form, delete-account লাগবে |
| Landing page / website | 🟡 should | APK download-এর সুন্দর page; GitHub release page সাধারণ user-এর জন্য কঠিন |
| Repo private করা | ⚠️ বাকি | এখনো Public — তবে private করলে in-app update-এর GitHub API check ভাঙবে; আলাদা public update host লাগবে। সিদ্ধান্ত দরকার |
| আসল logo icon | 🟡 should | এখন vector placeholder icon; Kaiser's আসল logo PNG binary বলে repo-তে ওঠেনি — CI-তে বসানোর ব্যবস্থা করা যায় |

---

## ৩. 🎯 Priority order — Top 10 (Kaiser's জন্য)

1. **Server deploy (Oracle Always Free + Cloudflare)** — 🔴 এটা ছাড়া অ্যাপটা demo-ই থেকে যাবে; আসল download, login, history sync সব এর উপর দাঁড়িয়ে। বাকি সব এর পরে।
2. **Crash reporting (Sentry)** — 🔴 ছোট কাজ, কিন্তু এটা ছাড়া user-দের ফোনে কী ভাঙছে অন্ধকারে থাকবেন।
3. **Forgot password + email sending** — 🔴 dead button এখন; password ভুললেই user হারাবেন। Email infra একবার বসালে verification-ও আসবে।
4. **Privacy/Terms/About + Help/FAQ screen** — 🔴 ছোট কাজ, trust ও ভবিষ্যৎ Play Store-এর জন্য বাধ্যতামূলক।
5. **Monitoring/alert + yt-dlp auto-update + backup cron** — 🔴 server deploy-এর সাথেই; down হলে আগে আপনি জানবেন, user নয়।
6. **Background audio playback (MediaSession)** — 🟡 গান download করা user-এর সবচেয়ে বড় প্রত্যাশা; SnapTube-এর সাথে মূল পার্থক্য এখানেই।
7. **Playlist/batch download** — 🟡 সবচেয়ে বেশি চাওয়া downloader feature; server-এ `--no-playlist` সরিয়ে queue-তে ফেললেই অনেকটা হয়।
8. **বাংলা ভাষা (multi-language)** — 🟡 আপনার user বাংলাদেশি; hard-coded English থেকে strings.xml-এ নেওয়া মাঝারি কাজ, কিন্তু আলাদা পরিচিতি দেবে।
9. **Library sort + favorites + multi-select + storage manager** — 🟡 ছোট ছোট কাজ, library বড় হলেই user এগুলো খুঁজবে। Dead "Storage & cache"/folder row-গুলোও ঠিক হবে।
10. **Onboarding + Google login** — 🟡 নতুন user ধরে রাখা ও signup সহজ করা; server deploy-এর পর।

**এর পরে:** push notification (FCM), admin dashboard UI, CDN/R2 scale-up, PiP, subtitle/thumbnail download, landing page, monetization সিদ্ধান্ত।

---

## সারসংক্ষেপ

Linkora-র **core engine শক্তিশালী**: queue, security, stay-logged-in, login history/devices, in-app update, 2.4 MB signed APK — এগুলো অনেক mature অ্যাপের চেয়েও ভালো। Gap মূলত তিন জায়গায়: **(১) server deploy হয়নি** বলে আসল feature চালু নেই, **(২) account recovery** (forgot password/email) নেই, **(৩) consumer-app polish** (crash reporting, privacy/help screen, background audio, playlist, বাংলা ভাষা) বাকি। Top 10 শেষ হলে এটা SnapTube-class অ্যাপের সাথে সত্যিকার অর্থে তুলনীয় হবে।
