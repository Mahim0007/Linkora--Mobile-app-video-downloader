"""Linkora API — FastAPI application factory and routes.

Run locally:  uvicorn app.main:app --host 0.0.0.0 --port 8000
Production:   behind Cloudflare + a reverse proxy, multiple uvicorn workers
              only after moving rate-limit/job state to Redis (see README).
"""
from __future__ import annotations

import asyncio
import logging
import re
import secrets
import time
import uuid
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse

from . import ytdlp_service
from .cache import TTLCache
from .config import Settings
from .db import Database
from .jobs import JobManager, QueueFull
from .models import JobRequest, LoginRequest, RefreshRequest, RegisterRequest, ResolveRequest
from .ratelimit import LoginGuard, TokenBucketLimiter
from .security import (
    DUMMY_PASSWORD_HASH,
    InvalidURL,
    create_access_token,
    create_file_token,
    hash_password,
    password_problem,
    sha256_hex,
    validate_url,
    verify_access_token,
    verify_file_token,
    verify_password,
)

logger = logging.getLogger("linkora")
_EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")
_DEVICE_RE = re.compile(r"^[A-Za-z0-9._\-]{8,128}$")


def _client_ip(request: Request, settings: Settings) -> str:
    if settings.trust_proxy:
        forwarded = request.headers.get("x-forwarded-for", "")
        if forwarded:
            return forwarded.split(",")[0].strip()
        cf_ip = request.headers.get("cf-connecting-ip", "")
        if cf_ip:
            return cf_ip.strip()
    return request.client.host if request.client else "unknown"


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")

    db = Database(settings)
    cache = TTLCache(settings.redis_url, settings.resolve_cache_ttl)
    limiter = TokenBucketLimiter()
    login_guard = LoginGuard()
    job_manager = JobManager(settings)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        job_manager.start()
        yield
        await job_manager.stop()

    is_prod = settings.env == "production"
    app = FastAPI(title="Linkora API", version="1.0.0", lifespan=lifespan,
                  docs_url=None if is_prod else "/docs",
                  redoc_url=None,
                  openapi_url=None if is_prod else "/openapi.json")

    # Hide internals: validation errors must not echo submitted values
    # (FastAPI's default includes the raw input, e.g. a password), and
    # unexpected errors return a generic message, never a traceback.
    @app.exception_handler(RequestValidationError)
    async def _validation_error(_request: Request, _exc: RequestValidationError):
        return JSONResponse(
            {"detail": "Invalid request. Check the fields and try again."},
            status_code=422,
        )

    @app.exception_handler(Exception)
    async def _unhandled_error(request: Request, exc: Exception):
        logger.exception("unhandled error path=%s", request.url.path)
        return JSONResponse(
            {"detail": "Something went wrong. Please try again."},
            status_code=500,
        )
    app.state.settings = settings
    app.state.db = db
    app.state.cache = cache
    app.state.jobs = job_manager
    # Injectable for tests; defaults to the real yt-dlp resolver.
    app.state.resolver = ytdlp_service.resolve

    if settings.cors_origins:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_origins,  # explicit list, never "*"
            allow_methods=["GET", "POST"],
            allow_headers=["Authorization", "Content-Type", "X-Device-Id"],
            max_age=600,
        )

    # -- middleware: request id, size limit, security headers, logging ----
    @app.middleware("http")
    async def guardrails(request: Request, call_next):
        request_id = uuid.uuid4().hex[:16]
        started = time.monotonic()
        content_length = request.headers.get("content-length")
        try:
            declared = int(content_length) if content_length else 0
        except ValueError:
            return JSONResponse({"detail": "Bad request."}, status_code=400)
        if declared > settings.max_request_bytes:
            return JSONResponse({"detail": "Request too large."}, status_code=413)
        ip = _client_ip(request, settings)
        allowed, retry_after = limiter.allow(
            f"global:{ip}", settings.global_per_min, 60
        )
        if not allowed and request.url.path != "/health":
            return JSONResponse(
                {"detail": "Too many requests."},
                status_code=429,
                headers={"Retry-After": str(int(retry_after) + 1)},
            )
        response = await call_next(request)
        response.headers["X-Request-Id"] = request_id
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Cache-Control"] = "no-store"
        if settings.env == "production":
            response.headers["Strict-Transport-Security"] = "max-age=31536000; includeSubDomains"
        # Log path/status/timing only — never bodies, tokens, or full URLs.
        logger.info(
            "req id=%s method=%s path=%s status=%s ms=%d",
            request_id, request.method, request.url.path,
            response.status_code, int((time.monotonic() - started) * 1000),
        )
        return response

    # -- identity helpers ---------------------------------------------------
    def optional_user_id(request: Request) -> int | None:
        auth = request.headers.get("authorization", "")
        if auth.lower().startswith("bearer "):
            return verify_access_token(settings.secret_key, auth[7:].strip())
        return None

    def require_user_id(request: Request) -> int:
        user_id = optional_user_id(request)
        if user_id is None:
            raise HTTPException(401, "Sign in required.")
        return user_id

    def actor_key(request: Request) -> tuple[str, int | None]:
        """Stable rate-limit/ownership key for a user or a guest device."""
        user_id = optional_user_id(request)
        if user_id is not None:
            return f"user:{user_id}", user_id
        device = request.headers.get("x-device-id", "")
        if device and _DEVICE_RE.match(device):
            return f"guest-device:{sha256_hex(device)[:32]}", None
        return f"guest-ip:{_client_ip(request, settings)}", None

    def enforce_limit(key: str, capacity: int, window: float) -> None:
        allowed, retry_after = limiter.allow(key, capacity, window)
        if not allowed:
            raise HTTPException(
                429, "Too many requests. Please slow down.",
                headers={"Retry-After": str(int(retry_after) + 1)},
            )

    async def validated(url: str) -> tuple[str, str]:
        # DNS checks inside validate_url are blocking; keep them off the loop.
        try:
            return await asyncio.to_thread(validate_url, url)
        except InvalidURL as exc:
            raise HTTPException(422, str(exc)) from None

    # -- routes -------------------------------------------------------------
    @app.get("/health")
    async def health():
        return {"status": "ok", "cache": cache.backend}

    @app.post("/api/resolve")
    async def resolve(payload: ResolveRequest, request: Request):
        actor, user_id = actor_key(request)
        limit = settings.user_resolve_per_min if user_id else settings.guest_resolve_per_min
        enforce_limit(f"resolve:{actor}", limit, 60)
        url, platform = await validated(payload.url)

        cache_key = f"resolve:{sha256_hex(url)}"
        cached = cache.get(cache_key)
        if cached is not None:
            return {**cached, "cached": True}
        try:
            result = await app.state.resolver(url, platform, settings.resolve_timeout)
        except ytdlp_service.ResolveError as exc:
            raise HTTPException(422, str(exc)) from None
        cache.set(cache_key, result)
        return {**result, "cached": False}

    @app.post("/api/jobs", status_code=202)
    async def create_job(payload: JobRequest, request: Request):
        actor, user_id = actor_key(request)
        limit = settings.user_jobs_per_hour if user_id else settings.guest_jobs_per_hour
        enforce_limit(f"jobs:{actor}", limit, 3600)
        if not ytdlp_service.valid_format_id(payload.format_id):
            raise HTTPException(422, "Invalid format_id.")
        if payload.kind == "audio" and payload.format_id not in ytdlp_service.AUDIO_FORMAT_IDS:
            raise HTTPException(422, "Invalid audio format_id.")
        if payload.kind == "video" and payload.format_id in ytdlp_service.AUDIO_FORMAT_IDS:
            raise HTTPException(422, "Invalid video format_id.")
        url, platform = await validated(payload.url)
        try:
            job = job_manager.create(url, platform, payload.format_id, payload.kind, actor)
        except QueueFull:
            raise HTTPException(
                503, "Server is busy right now. Your link is kept ready — retry shortly.",
                headers={"Retry-After": "30"},
            ) from None
        return _job_view(job)

    def _job_view(job) -> dict:
        view = {
            "job_id": job.id,
            "status": job.status,
            "progress": round(job.progress, 1),
            "platform": job.platform,
            "kind": job.kind,
            "format_id": job.format_id,
            "queue_position": job_manager.queue_position(job),
            "error": job.error,
        }
        if job.status == "ready":
            token = create_file_token(settings.secret_key, job.id, settings.file_token_ttl)
            view.update(
                file_size=job.file_size,
                filename=job.filename,
                download_url=f"/api/jobs/{job.id}/file?token={token}",
                download_expires_in=settings.file_token_ttl,
            )
        return view

    @app.get("/api/jobs/{job_id}")
    async def job_status(job_id: str, request: Request):
        job = job_manager.get(job_id)
        actor, _ = actor_key(request)
        # Only actors who created this job (including via dedupe of an
        # identical request) may poll it — the response contains the signed
        # download URL. Everyone else gets 404, not 403, so job existence
        # is not confirmed to strangers.
        if job is None or actor not in job.owner_keys:
            raise HTTPException(404, "Job not found.")
        return _job_view(job)

    @app.get("/api/jobs/{job_id}/file")
    async def job_file(job_id: str, token: str = ""):
        job = job_manager.get(job_id)
        if job is None or job.status != "ready" or job.file_path is None:
            raise HTTPException(404, "File not found or expired.")
        if not verify_file_token(settings.secret_key, job_id, token):
            raise HTTPException(403, "Invalid or expired download link.")
        if not job.file_path.exists():
            raise HTTPException(404, "File not found or expired.")
        media_type = {
            ".mp4": "video/mp4", ".mp3": "audio/mpeg",
            ".m4a": "audio/mp4", ".webm": "video/webm",
        }.get(job.file_path.suffix.lower(), "application/octet-stream")
        return FileResponse(job.file_path, media_type=media_type, filename=job.filename)

    # -- auth ---------------------------------------------------------------
    def _normalize_email(email: str) -> str:
        email = email.strip().lower()
        if not _EMAIL_RE.match(email):
            raise HTTPException(422, "Enter a valid email address.")
        return email

    def _issue_tokens(user_id: int, family_id: str | None = None) -> dict:
        refresh = secrets.token_urlsafe(48)
        db.store_refresh_token(
            user_id, refresh, family_id or Database.new_family_id(),
            settings.refresh_token_ttl,
        )
        return {
            "access_token": create_access_token(settings.secret_key, user_id, settings.access_token_ttl),
            "refresh_token": refresh,
            "token_type": "bearer",
            "expires_in": settings.access_token_ttl,
        }

    @app.post("/api/auth/register", status_code=201)
    async def register(payload: RegisterRequest, request: Request):
        enforce_limit(f"register:{_client_ip(request, settings)}", 5, 3600)
        email = _normalize_email(payload.email)
        problem = password_problem(payload.password, email)
        if problem:
            raise HTTPException(422, problem)
        password_hash = await asyncio.to_thread(hash_password, payload.password)
        user_id = await asyncio.to_thread(db.create_user, email, password_hash)
        if user_id is None:
            # Generic message; do not confirm the email is registered.
            raise HTTPException(409, "Could not create account with those details.")
        return _issue_tokens(user_id)

    @app.post("/api/auth/login")
    async def login(payload: LoginRequest, request: Request):
        email = _normalize_email(payload.email)
        guard_key = f"{email}|{_client_ip(request, settings)}"
        locked = login_guard.locked_for(guard_key)
        if locked > 0:
            raise HTTPException(
                429, "Too many failed attempts. Try again later.",
                headers={"Retry-After": str(int(locked) + 1)},
            )
        user = await asyncio.to_thread(db.get_user_by_email, email)
        stored = user["password_hash"] if user else DUMMY_PASSWORD_HASH
        ok = await asyncio.to_thread(verify_password, payload.password, stored)
        if not user or not ok:
            await login_guard.register_failure(guard_key)
            raise HTTPException(401, "Invalid email or password.")
        login_guard.register_success(guard_key)
        return _issue_tokens(int(user["id"]))

    @app.post("/api/auth/refresh")
    async def refresh(payload: RefreshRequest, request: Request):
        enforce_limit(f"refresh:{_client_ip(request, settings)}", 60, 3600)
        new_refresh = secrets.token_urlsafe(48)
        user_id = await asyncio.to_thread(
            db.rotate_refresh_token, payload.refresh_token, new_refresh,
            settings.refresh_token_ttl,
        )
        if user_id is None:
            raise HTTPException(401, "Session expired. Sign in again.")
        return {
            "access_token": create_access_token(settings.secret_key, user_id, settings.access_token_ttl),
            "refresh_token": new_refresh,
            "token_type": "bearer",
            "expires_in": settings.access_token_ttl,
        }

    @app.post("/api/auth/logout")
    async def logout(payload: RefreshRequest, request: Request):
        enforce_limit(f"logout:{_client_ip(request, settings)}", 60, 3600)
        await asyncio.to_thread(db.revoke_refresh_family, payload.refresh_token)
        return {"status": "signed_out"}

    @app.get("/api/me")
    async def me(request: Request):
        user_id = require_user_id(request)
        user = await asyncio.to_thread(db.get_user_by_id, user_id)
        if user is None:
            raise HTTPException(401, "Sign in required.")
        return {"id": int(user["id"]), "email": user["email"]}

    return app


app = create_app()
