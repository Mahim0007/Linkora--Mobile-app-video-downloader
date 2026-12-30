"""Environment-driven configuration. No secrets live in code.

Every value can be overridden with an environment variable (see .env.example).
In production (LINKORA_ENV=production) a strong LINKORA_SECRET_KEY is
mandatory; the app refuses to boot without one instead of silently using a
guessable default.
"""
from __future__ import annotations

import os
import secrets
from dataclasses import dataclass, field
from pathlib import Path


def _int(name: str, default: int) -> int:
    try:
        return int(os.environ.get(name, default))
    except ValueError:
        return default


def _csv(name: str) -> list[str]:
    raw = os.environ.get(name, "")
    return [item.strip() for item in raw.split(",") if item.strip()]


@dataclass
class Settings:
    env: str = field(default_factory=lambda: os.environ.get("LINKORA_ENV", "development"))
    secret_key: str = field(default_factory=lambda: os.environ.get("LINKORA_SECRET_KEY", ""))
    # Optional admin overview (who logged in when / how many devices).
    # Empty = admin endpoints disabled entirely (404). Set a long random
    # value in the server .env only; never ship it in the app or repo.
    admin_token: str = field(default_factory=lambda: os.environ.get("LINKORA_ADMIN_TOKEN", ""))

    # Storage / infra
    database_url: str = field(default_factory=lambda: os.environ.get("DATABASE_URL", ""))
    sqlite_path: str = field(
        default_factory=lambda: os.environ.get("LINKORA_SQLITE_PATH", "linkora.db")
    )
    redis_url: str = field(default_factory=lambda: os.environ.get("REDIS_URL", ""))
    download_dir: str = field(
        default_factory=lambda: os.environ.get("LINKORA_DOWNLOAD_DIR", "downloads")
    )

    # CORS: the Android/iOS app does not need CORS at all. Only list origins
    # here if you also serve a web client. Empty = no cross-origin browser use.
    cors_origins: list[str] = field(default_factory=lambda: _csv("LINKORA_CORS_ORIGINS"))
    # Behind Cloudflare/a reverse proxy, set to "true" so X-Forwarded-For is
    # trusted for rate limiting. Never enable when clients can reach the app
    # directly, or they can spoof their IP.
    trust_proxy: bool = field(
        default_factory=lambda: os.environ.get("LINKORA_TRUST_PROXY", "").lower() == "true"
    )

    # Auth token lifetimes (seconds)
    access_token_ttl: int = field(default_factory=lambda: _int("LINKORA_ACCESS_TTL", 15 * 60))
    refresh_token_ttl: int = field(
        default_factory=lambda: _int("LINKORA_REFRESH_TTL", 30 * 24 * 3600)
    )
    file_token_ttl: int = field(default_factory=lambda: _int("LINKORA_FILE_TOKEN_TTL", 10 * 60))

    # Worker pool / admission control. These bounds are what keep a traffic
    # spike from turning into a crash: excess work is queued or rejected
    # with 503 + Retry-After instead of exhausting RAM/CPU.
    max_concurrent_downloads: int = field(
        default_factory=lambda: _int("LINKORA_MAX_CONCURRENT_DOWNLOADS", 3)
    )
    max_queued_jobs: int = field(default_factory=lambda: _int("LINKORA_MAX_QUEUED_JOBS", 100))
    job_file_ttl: int = field(default_factory=lambda: _int("LINKORA_JOB_FILE_TTL", 3600))
    max_download_bytes: int = field(
        default_factory=lambda: _int("LINKORA_MAX_DOWNLOAD_BYTES", 2 * 1024**3)
    )

    # yt-dlp subprocess guards
    resolve_timeout: int = field(default_factory=lambda: _int("LINKORA_RESOLVE_TIMEOUT", 45))
    download_timeout: int = field(
        default_factory=lambda: _int("LINKORA_DOWNLOAD_TIMEOUT", 30 * 60)
    )
    resolve_cache_ttl: int = field(default_factory=lambda: _int("LINKORA_RESOLVE_CACHE_TTL", 900))

    # Email (password reset + verification). Empty SMTP_HOST = email
    # sending disabled: reset/verify tokens are still created, the message
    # is only logged server-side (body only in development), and in
    # non-production the token is returned in the API response for testing.
    # Never put real SMTP credentials in the repo; .env only.
    smtp_host: str = field(default_factory=lambda: os.environ.get("SMTP_HOST", ""))
    smtp_port: int = field(default_factory=lambda: _int("SMTP_PORT", 587))
    smtp_user: str = field(default_factory=lambda: os.environ.get("SMTP_USER", ""))
    smtp_password: str = field(default_factory=lambda: os.environ.get("SMTP_PASSWORD", ""))
    smtp_from: str = field(default_factory=lambda: os.environ.get("SMTP_FROM", ""))
    # Optional public base URL used to build links inside emails,
    # e.g. https://api.example.com (no trailing slash needed).
    public_base_url: str = field(
        default_factory=lambda: os.environ.get("LINKORA_PUBLIC_BASE_URL", "").rstrip("/")
    )

    # Google Sign-In: the OAuth *web* client id the Android app requests
    # ID tokens for. Empty = POST /api/auth/google returns 501.
    google_client_id: str = field(
        default_factory=lambda: os.environ.get("GOOGLE_CLIENT_ID", "")
    )

    # Rate limits (token bucket: capacity per refill window in seconds)
    guest_resolve_per_min: int = field(default_factory=lambda: _int("LINKORA_GUEST_RESOLVE_PM", 10))
    user_resolve_per_min: int = field(default_factory=lambda: _int("LINKORA_USER_RESOLVE_PM", 30))
    guest_search_per_min: int = field(default_factory=lambda: _int("LINKORA_GUEST_SEARCH_PM", 10))
    user_search_per_min: int = field(default_factory=lambda: _int("LINKORA_USER_SEARCH_PM", 30))
    guest_jobs_per_hour: int = field(default_factory=lambda: _int("LINKORA_GUEST_JOBS_PH", 20))
    user_jobs_per_hour: int = field(default_factory=lambda: _int("LINKORA_USER_JOBS_PH", 100))
    global_per_min: int = field(default_factory=lambda: _int("LINKORA_GLOBAL_PM", 240))

    max_request_bytes: int = field(default_factory=lambda: _int("LINKORA_MAX_REQUEST_BYTES", 65536))

    def __post_init__(self) -> None:
        if not self.secret_key:
            if self.env == "production":
                raise RuntimeError(
                    "LINKORA_SECRET_KEY must be set in production "
                    "(generate one: python3 -c \"import secrets; print(secrets.token_urlsafe(48))\")"
                )
            # Dev convenience only: ephemeral key, tokens die on restart.
            self.secret_key = secrets.token_urlsafe(48)
        if self.env == "production" and len(self.secret_key) < 32:
            raise RuntimeError("LINKORA_SECRET_KEY is too short (need >= 32 chars)")
        if self.env == "production" and "replace" in self.secret_key.lower():
            raise RuntimeError("LINKORA_SECRET_KEY is still the .env.example placeholder")
        if "*" in self.cors_origins:
            raise RuntimeError("LINKORA_CORS_ORIGINS must list exact origins, never '*'")
        if self.env == "production" and any(
            not origin.startswith("https://") for origin in self.cors_origins
        ):
            raise RuntimeError("Production CORS origins must be https://")
        Path(self.download_dir).mkdir(parents=True, exist_ok=True)
