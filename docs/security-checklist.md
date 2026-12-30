# Linkora Security Checklist

Audit date: 2026-12-30. Scope: Android app (`app/`), FastAPI backend
(`server/`), repo hygiene. Each item from Kaiser's checklist mapped to its
status and the evidence in code.

| # | Checklist item | Status | Evidence / notes |
|---|---|---|---|
| 1 | Hide API keys | ✅ Done | No API keys anywhere in the repo (grepped). Server secrets come only from environment variables (`server/app/config.py`); production refuses to boot without a strong `LINKORA_SECRET_KEY` and rejects the `.env.example` placeholder. Android app contains no secrets at all. |
| 2 | Passwords off GitHub | ✅ Done, ⚠️ repo is public | No real passwords/keys in code or history files. `.env`, `*.jks`, `*.keystore`, `key.properties`, `*.db`, `backups/` are gitignored. **Action for Kaiser: the GitHub repo is currently Public — make it Private** (Settings → General → Danger Zone → Change visibility). Test-only passwords in `server/tests/test_smoke.py` are fake. |
| 3 | Lock the admin page | ✅ Done (none exists) | There is no admin page/endpoint. FastAPI interactive docs (`/docs`) **and** the OpenAPI schema (`/openapi.json`) are disabled when `LINKORA_ENV=production` (`server/app/main.py`). |
| 4 | Add a proper login | ✅ Done + fixed | Email/password register/login/refresh/logout + `/api/me`. Access JWT 15 min, rotating refresh tokens with reuse detection. Fixed in this audit: the Android app no longer fakes a local login when no server is configured — it says accounts need the server and offers guest mode. UI password minimum now matches the server (10). |
| 5 | Users see only their own data | ✅ Fixed in this audit | **Gap found:** any client who knew/guessed a job id could poll it and receive the signed download URL. Now only the actor(s) who created the job (user, or guest device; deduped creators included) can poll it — everyone else gets 404 (`server/app/jobs.py` `owner_keys`, `server/app/main.py` `job_status`). Android polls with the same device/auth identity. `/api/me` returns only the token owner's record. History/files stay on the phone. Regression test added. |
| 6 | Check every form for bad input | ✅ Done + hardened | Pydantic length limits on every field; unknown/extra fields now rejected (`extra="forbid"`, `server/app/models.py`); 64 KB request cap; malformed `Content-Length` handled; URL allowlist + SSRF guard; strict `format_id` validation; email format + password policy. Android validates platform before sending. |
| 7 | Stop bots spamming the login | ✅ Done | Per (email+IP) progressive delay 0.5s→8s, 15-min lockout after 8 failures; register 5/hour/IP; refresh/logout now also rate-limited (60/hour/IP); global per-IP cap; guest/user token buckets on resolve/jobs. Cloudflare WAF/rate rules documented as the outer layer (`server/README.md`). |
| 8 | HTTPS everywhere | ✅ Done + fixed | Android: `usesCleartextTraffic=false` + network security config (system CAs only). Fixed: the app now only ever contacts an `https://` server URL (a typed `http://` URL is ignored). Server: HSTS in production, API bound to `127.0.0.1` behind Cloudflare Tunnel/reverse proxy, CORS origins must be https in production, wildcard CORS refused at boot. |
| 9 | Hash passwords | ✅ Done | Argon2id when `argon2-cffi` is installed (it is in `requirements.txt`), else PBKDF2-HMAC-SHA256 600k iterations. Weak/common passwords rejected; dummy-hash verify prevents user enumeration; refresh tokens stored only as SHA-256 hashes. Android stores auth tokens AES-256-GCM-encrypted with an Android Keystore key (fixed in this audit — was plaintext SharedPreferences). |
| 10 | Lock down the database | ✅ Done + hardened | Parameterized queries only (SQL-injection safe). Postgres/Redis publish **no ports** in compose (compose-network only); API container drops all capabilities + `no-new-privileges`. SQLite file chmod `0600` (added). Backup rules exclude the local DB and token prefs from Android cloud backup/device transfer (added). Production DB account should stay least-privilege (documented). |
| 11 | Back it up every day | ✅ Added | `server/scripts/backup-db.sh`: daily Postgres `pg_dump` (or SQLite online backup), gzip, `chmod 600`, 14-day retention, cron example in the script header. **Action for Kaiser:** install the cron line on the VM and copy `backups/` off-box (R2/Drive); test one restore. |
| 12 | Turn off debug mode | ✅ Done | Release build: `isDebuggable=false` (explicit), R8 minify + resource shrinking. Server: no `--reload` in Docker CMD, docs/openapi off in production, `LINKORA_ENV=production` in the image. |
| 13 | Hide error messages | ✅ Fixed in this audit | Validation errors no longer echo submitted values (FastAPI default echoed input, including passwords); unhandled errors return a generic 500 with details only in server logs; job failures expose only curated messages, never paths/tracebacks; login/register errors are generic (no user enumeration); yt-dlp errors are sanitized. Logs contain method/path/status/timing only. |
| 14 | Update old packages | ✅ Bumped, keep cadence | Android: AGP 8.5.2→8.7.3, Kotlin 2.0.20→2.0.21, Compose BOM 2024.09→2024.12, Media3 1.4.1→1.5.1, core-ktx/activity/lifecycle patch bumps (OkHttp 4.12 / Coil 2.7 are current for their lines). Python: upper bounds added to every requirement so majors can't slip in silently; `psycopg` moved into `requirements.txt`. **Cadence:** bump yt-dlp frequently (extractors break), review the rest monthly, rebuild the Docker image on a schedule. Verify the Android bump with the next CI build. |
| 15 | Delete unused code | ✅ Done | Removed unused `DownloadEngine` companion/`Build` import, broad ProGuard keep, over-broad FileProvider paths (was exposing all internal/cache files — now only `Download/Linkora/`), local build artifacts (`.gradle/`, `local.properties`) from the working tree. |
| 16 | Run a full security check | ✅ Done (this audit) | Grepped for secrets/admin/debug/cleartext; reviewed auth, jobs, DB, config, manifest, compose, Dockerfile. Also fixed an app↔server contract mismatch found on the way (resolve response parsing + async job polling in `Api.kt`). Server tests: **8 passed** (incl. new ownership/error-hiding test). Not covered: live yt-dlp extraction, Android compile (CI), penetration test of the deployed server. |

## Still needs Kaiser

1. **Make the GitHub repo private** (it is public right now).
2. **Production secrets:** set a real `LINKORA_SECRET_KEY` and
   `POSTGRES_PASSWORD` in `server/.env` on the VM (never commit `.env`).
   The app now refuses to boot in production with placeholder values.
3. **Install the daily backup cron** and arrange off-box copies + one
   restore test.
4. **Cloudflare** in front of the API (Tunnel preferred) with WAF/bot and
   rate-limit rules on `/api/auth/*` and `/api/resolve`; VM firewall
   egress block for private/metadata ranges.
5. Confirm the next **GitHub Actions build** passes with the bumped
   Android dependencies.
