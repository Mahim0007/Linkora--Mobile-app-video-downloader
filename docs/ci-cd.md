# Linkora CI/CD

প্রতিটা push-এ অটোমেটিক test, আর version tag দিলেই অটোমেটিক release —
এই দুইটাই এখন সেটআপ করা।

## CI — প্রতিটা push / PR-এ (`.github/workflows/ci.yml`)

তিনটা job প্যারালালে চলে:

| Job | কী করে |
|---|---|
| **Server tests** | Python 3.12-এ `server/tests/`-এর সব test (smoke + unit + regression) |
| **Docker test** | `scripts/docker-test.sh` — server image build করে container চালিয়ে `/health`, SSRF rejection, register/login, production hardening যাচাই করে |
| **Android unit tests** | `:app:testDebugUnitTest` — platform detection, formatBytes/Duration, update version compare |

একই branch-এ নতুন push এলে আগের অসমাপ্ত run বাতিল হয়ে যায়
(সবুজ/লাল অবস্থা GitHub repo-র **Actions** tab-এ দেখা যাবে)।

### Test suite গুলো

- `server/tests/test_smoke.py` — মূল flow: health, resolve, auth, sessions, admin
- `server/tests/test_unit.py` — pure logic: URL allowlist/SSRF, password rules +
  hashing, JWT, file token, rate limiter, format selection
- `server/tests/test_regression.py` — আগে ঠিক করা bug/security finding গুলো
  যেন ফিরে না আসে (job ownership, error-এ password echo না হওয়া, CORS/HTTPS
  guard, refresh-token reuse, SQLi, admin 404, rate limit)
- `app/src/test/` — Android JVM unit test

লোকালে চালানো:

```bash
cd server && pip install fastapi httpx pytest && python -m pytest tests/ -q
bash scripts/docker-test.sh          # Docker লাগবে
bash gradlew :app:testDebugUnitTest  # JDK 17 + Android SDK লাগবে
```

## CD — release প্রকাশ (`.github/workflows/android.yml`)

আগের মতোই: **version tag push করলেই release অটোমেটিক।**

1. `app/build.gradle.kts`-এ `versionCode` আর `versionName` বাড়ান
   (যেমন `1.0.1` → `1.1.0`)
2. GitHub-এ নতুন Release তৈরি করুন tag `v<versionName>` দিয়ে
   (যেমন `v1.1.0`) — অথবা tag push করুন
3. GitHub Actions signed release APK build করে ওই Release-এ attach করে দেয়
   (signing key আসে repo secrets থেকে: `KEYSTORE_BASE64`,
   `KEYSTORE_PASSWORD`, `KEY_PASSWORD` — key কখনো repo-তে থাকে না)
4. User-দের ফোনে অ্যাপ নিজে নতুন version দেখে **in-app update popup** দেখায়;
   download + install অ্যাপের ভিতরেই হয়, history/files থেকে যায়

সাধারণ push-এ (tag ছাড়া) `android.yml` debug + release APK build করে
`linkora-apks` artifact হিসেবে রাখে (সাথে `build.log`)।

## README badge

README-তে CI অবস্থা দেখাতে চাইলে এই line গুলো badge অংশে যোগ করুন:

```markdown
[![CI](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/ci.yml/badge.svg)](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/ci.yml)
[![Android Build](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/android.yml/badge.svg)](https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/actions/workflows/android.yml)
```

## নিয়ম

- CI লাল থাকলে release tag দেবেন না — আগে test ঠিক করুন।
- নতুন bug fix করলে `test_regression.py`-তে তার test যোগ করুন।
- Secret (keystore, admin token, SMTP password) শুধু GitHub Secrets /
  server `.env`-এ — কখনো code বা workflow ফাইলে নয়।
