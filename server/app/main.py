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

from fastapi import Body, FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse

from . import emailer, google_auth, ytdlp_service
from .admin_page import ADMIN_HTML
from .cache import TTLCache
from .config import Settings
from .db import Database
from .jobs import JobManager, QueueFull
from .models import (
    ChangePasswordRequest,
    CrashReportRequest,
    DeleteAccountRequest,
    ForgotPasswordRequest,
    GoogleLoginRequest,
    JobRequest,
    LoginRequest,
    PushTokenDeleteRequest,
    PushTokenRequest,
    RefreshRequest,
    RegisterRequest,
    ResetPasswordRequest,
    ResolveRequest,
    SearchRequest,
    VerifyEmailRequest,
)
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
    # Injectable for tests; defaults to the real implementations.
    app.state.resolver = ytdlp_service.resolve
    app.state.searcher = ytdlp_service.search
    app.state.google_verifier = google_auth.verify_google_id_token
    app.state.send_password_reset_email = emailer.send_password_reset_email
    app.state.send_verification_email = emailer.send_verification_email

    if settings.cors_origins:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_origins,  # explicit list, never "*"
            allow_methods=["GET", "POST", "DELETE"],
            allow_headers=["Authorization", "Content-Type", "X-Device-Id",
                           "X-Session-Id", "X-Admin-Token"],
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
        # Playlist listing cap: 50 items signed-in, 20 for guests. The cap
        # is part of the cache key so a guest never receives a user-tier
        # cached playlist (and vice versa).
        playlist_limit = 50 if user_id else 20
        cache_key = f"resolve:{playlist_limit}:{sha256_hex(url)}"
        cached = cache.get(cache_key)
        if cached is not None:
            return {**cached, "cached": True}
        try:
            result = await app.state.resolver(
                url, platform, settings.resolve_timeout,
                playlist_limit=playlist_limit,
            )
        except ytdlp_service.ResolveError as exc:
            raise HTTPException(422, str(exc)) from None
        cache.set(cache_key, result)
        return {**result, "cached": False}

    @app.post("/api/search")
    async def search(payload: SearchRequest, request: Request):
        actor, user_id = actor_key(request)
        limit = settings.user_search_per_min if user_id else settings.guest_search_per_min
        enforce_limit(f"search:{actor}", limit, 60)
        query = " ".join(payload.query.split())
        if not query or any(ord(ch) < 32 for ch in query):
            raise HTTPException(422, "Enter a search query.")
        cache_key = f"search:{payload.limit}:{sha256_hex(query.lower())}"
        cached = cache.get(cache_key)
        if cached is not None:
            return {**cached, "cached": True}
        try:
            result = await app.state.searcher(
                query, payload.limit, settings.resolve_timeout
            )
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

    def _user_agent(request: Request) -> str:
        return request.headers.get("user-agent", "")[:256]

    def _device_name(raw: str | None) -> str | None:
        if not raw:
            return None
        # Strip control characters; the label is display-only.
        cleaned = "".join(ch for ch in raw if ch.isprintable()).strip()[:128]
        return cleaned or None

    def _audit(user_id, email, event, request, device_name=None):
        db.record_login_event(
            user_id, email, event,
            ip=_client_ip(request, settings),
            user_agent=_user_agent(request),
            device_name=_device_name(device_name),
        )

    def _issue_tokens(user_id: int, request: Request,
                      device_name: str | None = None,
                      email_verified: bool | None = None) -> dict:
        refresh = secrets.token_urlsafe(48)
        family_id = Database.new_family_id()
        db.store_refresh_token(
            user_id, refresh, family_id, settings.refresh_token_ttl,
            device_name=_device_name(device_name),
            ip=_client_ip(request, settings),
            user_agent=_user_agent(request),
        )
        tokens = {
            "access_token": create_access_token(settings.secret_key, user_id, settings.access_token_ttl),
            "refresh_token": refresh,
            # Lets the app mark "this device" in its session list.
            "session_id": family_id,
            "token_type": "bearer",
            "expires_in": settings.access_token_ttl,
        }
        if email_verified is not None:
            tokens["email_verified"] = bool(email_verified)
        return tokens

    def _is_production() -> bool:
        return settings.env == "production"

    async def _send_verification(user_id: int, email: str) -> str:
        """Create a verification token and email it; return the raw token.

        The raw token is only ever exposed to the caller in non-production
        responses (dev_* fields); in production it travels by email only.
        """
        token = secrets.token_urlsafe(32)
        await asyncio.to_thread(db.create_email_verification, user_id, token)
        await asyncio.to_thread(
            app.state.send_verification_email, settings, email, token
        )
        return token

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
        await asyncio.to_thread(
            _audit, user_id, email, "register", request, payload.device_name
        )
        # Email verification (does not block login; see /api/me).
        verify_token = await _send_verification(user_id, email)
        tokens = _issue_tokens(
            user_id, request, payload.device_name, email_verified=False
        )
        if not _is_production():
            tokens["dev_email_verification_token"] = verify_token
        return tokens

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
            await asyncio.to_thread(
                _audit, int(user["id"]) if user else None, email,
                "login_failed", request, payload.device_name,
            )
            raise HTTPException(401, "Invalid email or password.")
        login_guard.register_success(guard_key)
        await asyncio.to_thread(
            _audit, int(user["id"]), email, "login", request,
            payload.device_name,
        )
        return _issue_tokens(
            int(user["id"]), request, payload.device_name,
            email_verified=bool(user.get("email_verified")),
        )

    @app.post("/api/auth/refresh")
    async def refresh(payload: RefreshRequest, request: Request):
        enforce_limit(f"refresh:{_client_ip(request, settings)}", 60, 3600)
        new_refresh = secrets.token_urlsafe(48)
        user_id, info = await asyncio.to_thread(
            db.rotate_refresh_token, payload.refresh_token, new_refresh,
            settings.refresh_token_ttl,
            _client_ip(request, settings), _user_agent(request),
        )
        if user_id is None:
            if info and info.get("reused"):
                # A rotated/revoked token came back: possible theft.
                await asyncio.to_thread(
                    _audit, info["user_id"], info["email"], "refresh_reuse",
                    request, info.get("device_name"),
                )
            raise HTTPException(401, "Session expired. Sign in again.")
        return {
            "access_token": create_access_token(settings.secret_key, user_id, settings.access_token_ttl),
            "refresh_token": new_refresh,
            "session_id": info["family_id"] if info else None,
            "token_type": "bearer",
            "expires_in": settings.access_token_ttl,
        }

    @app.post("/api/auth/logout")
    async def logout(payload: RefreshRequest, request: Request):
        enforce_limit(f"logout:{_client_ip(request, settings)}", 60, 3600)
        info = await asyncio.to_thread(
            db.revoke_refresh_family, payload.refresh_token
        )
        if info:
            await asyncio.to_thread(
                _audit, info["user_id"], info["email"], "logout", request,
                info.get("device_name"),
            )
        return {"status": "signed_out"}

    # -- password reset / email verification / Google ----------------------
    @app.post("/api/auth/forgot-password")
    async def forgot_password(payload: ForgotPasswordRequest, request: Request):
        ip = _client_ip(request, settings)
        # Rate-limit per IP and per (IP + email) so neither mailbox
        # flooding nor address probing is cheap. The email is hashed into
        # the bucket key; it is never echoed back.
        enforce_limit(f"forgot-ip:{ip}", 10, 3600)
        enforce_limit(
            f"forgot:{ip}:{sha256_hex(payload.email.strip().lower())[:32]}",
            3, 3600,
        )
        # Always the same generic response: no user enumeration, even for
        # malformed addresses.
        response: dict = {
            "status": "ok",
            "message": "If an account exists for that email, a password "
                       "reset code has been sent.",
        }
        if not _is_production():
            response["dev_reset_token"] = None
        try:
            email = _normalize_email(payload.email)
        except HTTPException:
            return response
        user = await asyncio.to_thread(db.get_user_by_email, email)
        if user is None:
            return response
        token = secrets.token_urlsafe(32)
        await asyncio.to_thread(
            db.create_password_reset, int(user["id"]), token, 30 * 60
        )
        await asyncio.to_thread(
            app.state.send_password_reset_email, settings, email, token
        )
        await asyncio.to_thread(
            _audit, int(user["id"]), email, "password_reset_requested",
            request, None,
        )
        if not _is_production():
            # Testing only; never present in production.
            response["dev_reset_token"] = token
        return response

    @app.post("/api/auth/reset-password")
    async def reset_password(payload: ResetPasswordRequest, request: Request):
        enforce_limit(f"reset:{_client_ip(request, settings)}", 10, 3600)
        # Peek first so a weak-password rejection does not burn the token.
        user = await asyncio.to_thread(db.peek_password_reset, payload.token)
        if user is None:
            raise HTTPException(
                400, "This reset code is invalid or has expired."
            )
        problem = password_problem(payload.new_password, user["email"])
        if problem:
            raise HTTPException(422, problem)
        user_id = await asyncio.to_thread(
            db.consume_password_reset, payload.token
        )
        if user_id is None:
            raise HTTPException(
                400, "This reset code is invalid or has expired."
            )
        password_hash = await asyncio.to_thread(
            hash_password, payload.new_password
        )
        await asyncio.to_thread(db.update_password, user_id, password_hash)
        # A reset may mean the account was compromised: kill every session.
        await asyncio.to_thread(db.revoke_all_sessions, user_id)
        await asyncio.to_thread(
            _audit, user_id, user["email"], "password_reset", request, None
        )
        return {"status": "password_reset"}

    @app.post("/api/auth/verify-email")
    async def verify_email(payload: VerifyEmailRequest, request: Request):
        enforce_limit(f"verify:{_client_ip(request, settings)}", 20, 3600)
        user_id = await asyncio.to_thread(
            db.consume_email_verification, payload.token
        )
        if user_id is None:
            raise HTTPException(
                400, "This verification code is invalid or has expired."
            )
        await asyncio.to_thread(db.set_email_verified, user_id)
        user = await asyncio.to_thread(db.get_user_by_id, user_id)
        if user:
            await asyncio.to_thread(
                _audit, user_id, user["email"], "email_verified", request, None
            )
        return {"status": "verified", "email_verified": True}

    @app.post("/api/auth/resend-verification")
    async def resend_verification(request: Request):
        user_id = require_user_id(request)
        enforce_limit(f"resend-verify:{user_id}", 3, 3600)
        user = await asyncio.to_thread(db.get_user_by_id, user_id)
        if user is None:
            raise HTTPException(401, "Sign in required.")
        response: dict = {
            "status": "ok",
            "email_verified": bool(user.get("email_verified")),
        }
        if not user.get("email_verified"):
            token = await _send_verification(user_id, user["email"])
            if not _is_production():
                response["dev_email_verification_token"] = token
        return response

    @app.post("/api/auth/google")
    async def google_login(payload: GoogleLoginRequest, request: Request):
        enforce_limit(f"google:{_client_ip(request, settings)}", 30, 3600)
        if not settings.google_client_id:
            raise HTTPException(501, "Google sign-in is not configured.")
        try:
            claims = await asyncio.to_thread(
                app.state.google_verifier,
                payload.id_token, settings.google_client_id,
            )
        except Exception:
            raise HTTPException(401, "Google sign-in failed.") from None
        email = _normalize_email(str(claims.get("email", "")))
        google_sub = str(claims.get("sub", "")).strip()
        if not google_sub or not claims.get("email_verified"):
            raise HTTPException(401, "Google sign-in failed.")
        user = await asyncio.to_thread(db.get_user_by_google_sub, google_sub)
        if user is None:
            user = await asyncio.to_thread(db.get_user_by_email, email)
            if user is not None:
                # Same verified email: link Google to the existing account.
                await asyncio.to_thread(
                    db.link_google_account, int(user["id"]), google_sub
                )
            else:
                # Random unusable password: password login stays impossible
                # until the user sets one via forgot-password.
                unusable = await asyncio.to_thread(
                    hash_password, secrets.token_urlsafe(48)
                )
                new_id = await asyncio.to_thread(
                    db.create_user, email, unusable, True, google_sub
                )
                if new_id is None:  # raced with a register; re-read
                    user = await asyncio.to_thread(db.get_user_by_email, email)
                    if user is None:
                        raise HTTPException(401, "Google sign-in failed.")
                    await asyncio.to_thread(
                        db.link_google_account, int(user["id"]), google_sub
                    )
                else:
                    user = {"id": new_id, "email": email}
        user_id = int(user["id"])
        await asyncio.to_thread(
            _audit, user_id, email, "google_login", request,
            payload.device_name,
        )
        return _issue_tokens(
            user_id, request, payload.device_name, email_verified=True
        )

    @app.post("/api/auth/change-password")
    async def change_password(payload: ChangePasswordRequest, request: Request):
        user_id = require_user_id(request)
        enforce_limit(f"change-password:{user_id}", 10, 3600)
        user = await asyncio.to_thread(db.get_user_auth_by_id, user_id)
        if user is None:
            raise HTTPException(401, "Sign in required.")
        ok = await asyncio.to_thread(
            verify_password, payload.current_password, user["password_hash"]
        )
        if not ok:
            await asyncio.to_thread(
                _audit, user_id, user["email"],
                "password_change_failed", request, None,
            )
            raise HTTPException(401, "Current password is incorrect.")
        problem = password_problem(payload.new_password, user["email"])
        if problem:
            raise HTTPException(422, problem)
        if payload.new_password == payload.current_password:
            raise HTTPException(
                422, "New password must be different from the current one."
            )
        password_hash = await asyncio.to_thread(
            hash_password, payload.new_password
        )
        await asyncio.to_thread(db.update_password, user_id, password_hash)
        # Log out other devices; keep this one when it is identifiable via
        # the X-Session-Id header the app already sends for session lists.
        current_session = request.headers.get("x-session-id", "")
        keep = None
        if current_session and await asyncio.to_thread(
            db.session_belongs_to, user_id, current_session
        ):
            keep = current_session
        await asyncio.to_thread(db.revoke_all_sessions, user_id, keep)
        await asyncio.to_thread(
            _audit, user_id, user["email"], "password_changed", request, None
        )
        return {"status": "password_changed", "kept_current_session": bool(keep)}

    @app.get("/api/me")
    async def me(request: Request):
        user_id = require_user_id(request)
        user = await asyncio.to_thread(db.get_user_by_id, user_id)
        if user is None:
            raise HTTPException(401, "Sign in required.")
        return {
            "id": int(user["id"]),
            "email": user["email"],
            "email_verified": bool(user.get("email_verified")),
        }

    @app.delete("/api/me")
    async def delete_me(payload: DeleteAccountRequest, request: Request):
        user_id = require_user_id(request)
        enforce_limit(f"delete-account:{user_id}", 5, 3600)
        user = await asyncio.to_thread(db.get_user_auth_by_id, user_id)
        if user is None:
            raise HTTPException(401, "Sign in required.")
        ok = await asyncio.to_thread(
            verify_password, payload.password, user["password_hash"]
        )
        if not ok:
            raise HTTPException(401, "Password is incorrect.")
        # Deletes user, sessions, tokens and login events; crash reports
        # are anonymized. Google-only accounts first set a password via
        # forgot-password, then confirm with it here.
        await asyncio.to_thread(db.delete_user, user_id)
        return {"status": "deleted"}

    # -- push tokens (registration only; no FCM sending yet) ----------------
    @app.post("/api/me/push-token")
    async def register_push_token(payload: PushTokenRequest, request: Request):
        user_id = require_user_id(request)
        enforce_limit(f"push-token:{user_id}", 30, 3600)
        await asyncio.to_thread(
            db.upsert_push_token, user_id, payload.token, payload.platform
        )
        return {"status": "registered", "platform": payload.platform}

    @app.delete("/api/me/push-token")
    async def unregister_push_token(
        request: Request,
        payload: PushTokenDeleteRequest | None = Body(default=None),
        token: str = "",
    ):
        user_id = require_user_id(request)
        enforce_limit(f"push-token:{user_id}", 30, 3600)
        raw_token = payload.token if payload else token
        if not raw_token or len(raw_token) > 1024:
            raise HTTPException(422, "A push token is required.")
        await asyncio.to_thread(db.delete_push_token, user_id, raw_token)
        return {"status": "unregistered"}

    # -- crash reports -------------------------------------------------------
    def _clean_text(raw: str | None, limit: int) -> str | None:
        if raw is None:
            return None
        cleaned = "".join(
            ch for ch in raw if ch.isprintable() or ch in "\n\t"
        ).strip()[:limit]
        return cleaned or None

    @app.post("/api/crash-reports", status_code=201)
    async def create_crash_report(payload: CrashReportRequest, request: Request):
        actor, user_id = actor_key(request)
        enforce_limit(f"crash:{actor}", 20, 3600)
        enforce_limit(f"crash-ip:{_client_ip(request, settings)}", 60, 3600)
        report_id = await asyncio.to_thread(
            db.create_crash_report,
            user_id,
            _clean_text(payload.app_version, 64) or "unknown",
            _clean_text(payload.android_version, 64),
            _clean_text(payload.device_model, 128),
            # Stack trace keeps its newlines; size capped by the schema.
            payload.stack_trace[:16384],
            _clean_text(payload.message, 1024),
            _client_ip(request, settings),
            _user_agent(request),
        )
        return {"status": "received", "id": report_id}

    @app.get("/api/me/sessions")
    async def my_sessions(request: Request):
        """Devices currently signed in to this account."""
        user_id = require_user_id(request)
        current = request.headers.get("x-session-id", "")
        sessions = await asyncio.to_thread(db.list_sessions, user_id)
        for session in sessions:
            session["current"] = bool(current) and session["session_id"] == current
        return {"sessions": sessions, "count": len(sessions)}

    @app.delete("/api/me/sessions/{session_id}")
    async def revoke_my_session(session_id: str, request: Request):
        """Log out one of my own devices (by session/family id)."""
        user_id = require_user_id(request)
        enforce_limit(f"revoke-session:{user_id}", 30, 3600)
        revoked = await asyncio.to_thread(db.revoke_session, user_id, session_id)
        if not revoked:
            raise HTTPException(404, "Session not found.")
        user = await asyncio.to_thread(db.get_user_by_id, user_id)
        if user:
            await asyncio.to_thread(
                _audit, user_id, user["email"], "logout", request, None
            )
        return {"status": "revoked"}

    @app.get("/api/me/login-history")
    async def my_login_history(request: Request, limit: int = 50):
        user_id = require_user_id(request)
        limit = max(1, min(limit, 200))
        events = await asyncio.to_thread(db.login_history, user_id, limit)
        return {"events": events}

    # -- admin (locked; disabled unless LINKORA_ADMIN_TOKEN is set) --------
    def require_admin(request: Request) -> None:
        if not settings.admin_token:
            # Not configured: behave as if the endpoints do not exist.
            raise HTTPException(404, "Not found.")
        provided = request.headers.get("x-admin-token", "")
        if not secrets.compare_digest(provided, settings.admin_token):
            raise HTTPException(401, "Admin token required.")

    @app.get("/api/admin/overview")
    async def admin_overview(request: Request):
        require_admin(request)
        enforce_limit(f"admin:{_client_ip(request, settings)}", 60, 3600)
        overview = await asyncio.to_thread(db.admin_overview)
        overview["recent_logins"] = await asyncio.to_thread(
            db.recent_login_events, 20
        )
        return overview

    @app.get("/api/admin/login-events")
    async def admin_login_events(request: Request, limit: int = 50):
        require_admin(request)
        enforce_limit(f"admin:{_client_ip(request, settings)}", 60, 3600)
        limit = max(1, min(limit, 200))
        events = await asyncio.to_thread(db.recent_login_events, limit)
        return {"events": events}

    @app.get("/api/admin/crash-reports")
    async def admin_crash_reports(request: Request, limit: int = 50):
        require_admin(request)
        enforce_limit(f"admin:{_client_ip(request, settings)}", 60, 3600)
        limit = max(1, min(limit, 200))
        reports = await asyncio.to_thread(db.list_crash_reports, limit)
        return {"crash_reports": reports, "count": len(reports)}

    @app.get("/admin", response_class=HTMLResponse)
    async def admin_dashboard():
        # Public static shell with no data; the APIs it calls stay locked
        # behind X-Admin-Token (404 when the token env is unset).
        return HTMLResponse(ADMIN_HTML)

    return app


app = create_app()
