# Linkora Backend

FastAPI service behind the Linkora Android app: resolves links from
**YouTube, Facebook, Instagram, X and Reddit** into downloadable video/audio
formats (yt-dlp + ffmpeg), runs downloads as queued jobs, and provides
optional accounts on top of a guest mode that needs no login.

Design goals from the product spec: maximum security (SQL-injection and
brute-force protection), no crashes under heavy load (queue + cache +
admission control), and free 24/7 hosting (Oracle Cloud Always Free +
Cloudflare).

## API

| Method | Path | Auth | Purpose |
|---|---|---|---|
| GET | `/health` | – | Liveness + cache backend |
| POST | `/api/resolve` | guest or user | `{url}` → single video (`type:"video"`, title/thumbnail/duration + qualities + MP3/M4A) or playlist (`type:"playlist"`, `count`, `items[]` of title/url/duration_seconds/thumbnail/uploader; capped 50 items signed-in, 20 guest) |
| POST | `/api/search` | guest or user | `{query, limit?≤20}` → YouTube search items (title/url/duration_seconds/thumbnail/uploader), cached |
| POST | `/api/jobs` | guest or user | `{url, format_id, kind}` → `202` + job (queued; identical requests dedupe) |
| GET | `/api/jobs/{id}` | creator only | Status, progress %, queue position; when `ready`, a signed `download_url`. Only the user/guest-device that created the job may poll it (others get 404) |
| GET | `/api/jobs/{id}/file?token=…` | signed token | Stream the finished file (token expires in 10 min by default) |
| POST | `/api/auth/register` | – | `{email, password, device_name?}` → tokens + `session_id` + `email_verified:false`; sends a verification code by email |
| POST | `/api/auth/login` | – | Login (rate-limited, progressive delay, lockout); optional `device_name`; response includes `email_verified` |
| POST | `/api/auth/google` | – | `{id_token, device_name?}` → tokens (501 until `GOOGLE_CLIENT_ID` is set) |
| POST | `/api/auth/forgot-password` | – | `{email}` → always generic `200` (no user enumeration); emails a single-use reset code (30 min) |
| POST | `/api/auth/reset-password` | reset code | `{token, new_password}` → sets password, revokes **all** sessions |
| POST | `/api/auth/verify-email` | verify code | `{token}` → `email_verified:true` (24 h, single-use; login is never blocked) |
| POST | `/api/auth/resend-verification` | access token | Re-email a verification code |
| POST | `/api/auth/change-password` | access token | `{current_password, new_password}`; other devices logged out (current kept when `X-Session-Id` is sent) |
| POST | `/api/auth/refresh` | refresh token | Rotate refresh token (reuse revokes the whole family) |
| POST | `/api/auth/logout` | refresh token | Revoke the session family |
| GET | `/api/me` | access token | Current user (`id`, `email`, `email_verified`) |
| DELETE | `/api/me` | access token | `{password}` → permanently delete account, sessions, tokens, login events (crash reports anonymized) |
| POST | `/api/me/push-token` | access token | `{token, platform: android\|ios\|web}` register a push token (registration only; no FCM sending yet) |
| DELETE | `/api/me/push-token` | access token | `{token}` unregister (idempotent) |
| GET | `/api/me/sessions` | access token | Devices signed in to my account (device, IP, signed-in/last-active; send `X-Session-Id` to mark "this device") |
| DELETE | `/api/me/sessions/{session_id}` | access token | Log out one of my own devices |
| GET | `/api/me/login-history` | access token | My recent login events (login / failed / logout / register / password reset / Google …) |
| POST | `/api/crash-reports` | guest or user | `{app_version, android_version?, device_model?, stack_trace ≤16 KB, message?}` → `201` |
| GET | `/api/admin/overview` | `X-Admin-Token` | Total/verified users, active sessions/devices, logins (24h), crash-report count, recent logins |
| GET | `/api/admin/login-events` | `X-Admin-Token` | Recent login events across all users |
| GET | `/api/admin/crash-reports` | `X-Admin-Token` | Recent crash reports |
| GET | `/admin` | – | Static dashboard page (no data; prompts for the admin token, kept in `sessionStorage` only) |

**Staying signed in:** access tokens last ~15 minutes, refresh tokens
~30 days and rotate on every use. The app stores both (Keystore-encrypted),
silently refreshes on a 401 and retries, so one login survives app restarts
for weeks. Every register / login / failed login / logout / token-reuse is
recorded in `login_events` with time, IP, user-agent and device name;
refresh-token families double as device sessions.

**Admin overview (locked):** set `LINKORA_ADMIN_TOKEN` in the server `.env`
(a long random value; never in the app or repo) to enable
`GET /api/admin/overview` and `GET /api/admin/login-events` with an
`X-Admin-Token` header — total users, how many devices are signed in, and
who logged in when, from which device/IP. If the variable is unset, those
endpoints return 404 as if they do not exist. Example:

```bash
curl -s https://api.example.com/api/admin/overview \
  -H "X-Admin-Token: $LINKORA_ADMIN_TOKEN"
```

Or open `GET /admin` in a browser: a single static page (no external
assets) that asks for the admin token, keeps it in `sessionStorage` only,
and renders the overview, login events and crash reports. The page itself
is public but contains no data; if `LINKORA_ADMIN_TOKEN` is unset the APIs
404 and the page says so.

**Password reset & email verification:** reset/verify codes are random,
single-use, stored only as SHA-256 hashes (`password_resets` /
`email_verifications` tables), expiring in 30 minutes / 24 hours; a new
code invalidates earlier unused ones. `forgot-password` always returns the
same generic 200 whether or not the account exists, and is rate-limited per
IP and per IP+email. A successful reset revokes every session. Email is
sent with stdlib `smtplib` + STARTTLS when `SMTP_HOST`/`SMTP_PORT`/
`SMTP_USER`/`SMTP_PASSWORD`/`SMTP_FROM` are set (see `.env.example`);
`LINKORA_PUBLIC_BASE_URL` adds a link to the email. Without SMTP the
message is only logged server-side (full body only in development) — set
SMTP before real launch, or users cannot recover accounts. In
non-production only, responses include `dev_reset_token` /
`dev_email_verification_token` for testing; they are never present when
`LINKORA_ENV=production`. Verification never blocks login; `email_verified`
is exposed in register/login/Google responses and `GET /api/me`.

**Google Sign-In:** set `GOOGLE_CLIENT_ID` to the OAuth *web* client id.
The app posts the Google ID token to `POST /api/auth/google`; the server
verifies it via Google's `tokeninfo` endpoint (audience must equal
`GOOGLE_CLIENT_ID`, email must be verified), then finds the account by
Google subject id, links it to an existing account with the same verified
email, or creates a verified account. Google-created accounts store a hash
of a random unusable password, so password login (and password-confirmed
account deletion) only works after setting a password via
forgot-password. Unset `GOOGLE_CLIENT_ID` → `501`.

**Search & playlists:** `POST /api/search` runs yt-dlp `ytsearch` (flat,
cached, guest limit lower). Playlist URLs (e.g. `youtube.com/playlist?list=…`)
resolve with `--flat-playlist` to `{type:"playlist", title, count, items}`;
a watch URL that merely carries `list=` still resolves as the single video.
Each playlist item's `url` can be fed back into `/api/resolve` / `/api/jobs`.

**Crash reports & push tokens:** the app posts crashes to
`POST /api/crash-reports` (no login needed; the user is recorded when a
token is present; stack trace capped at 16 KB; rate-limited). Read them via
`GET /api/admin/crash-reports` or the `/admin` page. Push tokens can be
registered/unregistered per user (`push_tokens` table); actually sending
via FCM is future work and needs a Firebase project + service-account key.

Guests should send a stable anonymous `X-Device-Id` header; it is used only
for rate limiting and job ownership. Logged-in users get higher limits.

Example:

```bash
curl -s localhost:8000/api/resolve -H 'Content-Type: application/json' \
  -H 'X-Device-Id: my-device-1234' \
  -d '{"url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ"}'

curl -s localhost:8000/api/jobs -H 'Content-Type: application/json' \
  -H 'X-Device-Id: my-device-1234' \
  -d '{"url":"https://www.youtube.com/watch?v=dQw4w9WgXcQ","format_id":"audio-mp3-320","kind":"audio"}'
# then poll GET /api/jobs/{job_id} until status == "ready" and GET the download_url
```

## Run locally (no Docker)

Requires Python 3.11+ and `ffmpeg` on PATH.

```bash
cd server
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8000
```

Defaults are dev-friendly: SQLite file DB, in-memory cache, ephemeral secret
(tokens reset on restart). Interactive docs at `http://localhost:8000/docs`
(disabled in production).

## Run with Docker Compose (recommended for the VM)

```bash
cd server
cp .env.example .env   # fill in LINKORA_SECRET_KEY and POSTGRES_PASSWORD
docker compose up -d --build
curl localhost:8000/health
```

This starts the API + Redis (resolve cache) + Postgres (accounts), with the
API bound to `127.0.0.1:8000` only — expose it through Cloudflare (below),
never directly.

## Tests

```bash
pip install fastapi httpx pytest
python -m pytest tests/ -q
```

The yt-dlp resolver is stubbed in tests, so no network is needed.

## Security design

- **SQL injection:** every query is parameterized (`app/db.py`); user input
  is never formatted into SQL. Use a least-privilege DB account in prod.
- **Passwords:** Argon2id when `argon2-cffi` is installed, else
  PBKDF2-HMAC-SHA256 at 600k iterations. Weak/common passwords rejected.
  Login verifies against a dummy hash for unknown emails (no user
  enumeration via timing) and returns one generic error.
- **Brute force:** per (email + IP) progressive delay (0.5s → 8s) and a
  15-minute lockout after 8 failures in 15 minutes.
- **Tokens:** 15-minute HS256 access JWTs; opaque rotating refresh tokens
  stored only as SHA-256 hashes, with reuse detection that revokes the
  whole token family. Download links are HMAC-signed and short-lived.
  Password-reset / email-verification codes are likewise hashed,
  single-use and short-lived; forgot-password answers generically (no
  user enumeration) and a reset revokes all sessions. Note access JWTs
  are stateless: after a password change/reset/delete, an already-issued
  access token can live out its ≤15-minute life for non-account
  endpoints (`/api/me` re-checks the user row).
- **SSRF / hostile URLs:** http/https only, no embedded credentials, ports
  80/443 only, strict five-platform domain allowlist, and hostnames must
  resolve exclusively to public IPs. yt-dlp runs as a subprocess with an
  argument list (no shell), strict `format_id` validation, hard timeouts,
  and its own process group. *Residual risk:* yt-dlp follows redirects and
  re-resolves DNS itself, so also block egress to RFC1918 and cloud-metadata
  ranges (169.254.169.254) in the VM firewall for defence in depth.
- **Abuse limits:** token-bucket rate limits per IP/device/user (guests
  stricter), global per-IP cap, 64 KB request-size limit, bounded download
  concurrency + bounded queue with `503 + Retry-After` admission control,
  max file size, auto-expiring job files.
- **Headers/CORS:** `nosniff`, `DENY` framing, `no-referrer`, `no-store`,
  HSTS in production. CORS is off unless `LINKORA_CORS_ORIGINS` lists exact
  origins (the mobile app does not need CORS).
- **Secrets:** environment only; production refuses to boot without a strong
  `LINKORA_SECRET_KEY`. Logs contain method/path/status/timing only — never
  passwords, tokens, or full URLs.

## Scale design (100k concurrent users, no crash)

- Resolve results are cached (Redis, 15 min default): 100k users opening the
  same link cause one yt-dlp run, not 100k.
- Downloads run in a bounded worker pool; identical url+format requests
  dedupe onto one job and one file. Excess load queues, then gets a fast
  `503 + Retry-After` instead of exhausting RAM/disk — graceful slowdown,
  not a crash. (100k × 50 MB ≈ 5 TB; no free tier serves that instantly, so
  queueing is the honest mechanism.)
- **Current limits:** job registry and rate-limit counters are in-process,
  so run **one** uvicorn worker. To scale horizontally: move jobs/limits to
  Redis, accounts already support Postgres, and put finished files in
  object storage (Cloudflare R2 has free egress) behind CDN signed URLs;
  then run N API instances behind a load balancer and separate worker
  containers. The API contract does not change.

## Deployment: Oracle Cloud Always Free + Cloudflare

1. Create an Always Free ARM VM (Ubuntu). Note: Oracle signup usually needs
   card verification even for free tier, capacity varies by region, and
   idle instances can be reclaimed — keep the service actually running.
2. Install Docker, clone the repo, `cp .env.example .env`, set secrets,
   `docker compose up -d --build`.
3. Put Cloudflare in front: either a **Cloudflare Tunnel** (no open inbound
   ports — preferred) or DNS + reverse proxy (Caddy/Nginx) with HTTPS.
   Enable Cloudflare WAF/bot rules and rate-limiting rules on `/api/auth/*`
   and `/api/resolve` as an outer layer. `LINKORA_TRUST_PROXY=true` is set
   in compose so rate limits see the real client IP — only safe because
   the API port is bound to localhost behind the proxy/tunnel.
4. Firewall: allow SSH (key-only) and, if not using a tunnel, 80/443.
   Block outbound traffic to private/metadata ranges from the containers.
5. Backups: install the daily cron from `scripts/backup-db.sh` (14-day
   retention), copy `backups/` off the VM, and test a restore once.
   Job files are disposable by design.
6. Keeping packages fresh: yt-dlp extractors break when platforms change,
   so bump `yt-dlp` in `requirements.txt` often and rebuild
   (`docker compose build --no-cache api`) on a schedule; review the other
   pins monthly. Full audit: `../docs/security-checklist.md`.

## Configuration

All settings are environment variables; see `.env.example` and
`app/config.py` for the full list (worker counts, queue size, rate limits,
token TTLs, cache TTL, max download size, timeouts).

## Honest limitations

- Public content only: private, age-gated, login-walled or DRM content
  cannot be fetched, and platform terms/store policies may restrict
  distribution of a downloader app (direct APK / own website may be needed).
- Free hosting will queue under real load; the architecture is built to
  degrade gracefully and to scale out later without API changes.
