"""Request/response schemas. Strict length limits keep payloads tiny."""
from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field


class _Strict(BaseModel):
    # Unknown/extra fields are rejected, not silently ignored.
    model_config = ConfigDict(extra="forbid")


class ResolveRequest(_Strict):
    url: str = Field(min_length=8, max_length=2048)


class JobRequest(_Strict):
    url: str = Field(min_length=8, max_length=2048)
    format_id: str = Field(min_length=1, max_length=64)
    kind: str = Field(pattern="^(video|audio)$")


class RegisterRequest(_Strict):
    email: str = Field(min_length=5, max_length=254)
    password: str = Field(min_length=1, max_length=256)
    # Optional human-readable device label, e.g. "Xiaomi Redmi Note 13".
    # Shown in the user's own session list / admin overview only.
    device_name: str | None = Field(default=None, max_length=128)


class LoginRequest(_Strict):
    email: str = Field(min_length=5, max_length=254)
    password: str = Field(min_length=1, max_length=256)
    device_name: str | None = Field(default=None, max_length=128)


class RefreshRequest(_Strict):
    refresh_token: str = Field(min_length=10, max_length=512)


class ForgotPasswordRequest(_Strict):
    # Deliberately loose: the route always answers generically, so a
    # malformed address must not produce a distinguishable error.
    email: str = Field(min_length=1, max_length=254)


class ResetPasswordRequest(_Strict):
    token: str = Field(min_length=10, max_length=512)
    new_password: str = Field(min_length=1, max_length=256)


class VerifyEmailRequest(_Strict):
    token: str = Field(min_length=10, max_length=512)


class ChangePasswordRequest(_Strict):
    current_password: str = Field(min_length=1, max_length=256)
    new_password: str = Field(min_length=1, max_length=256)


class DeleteAccountRequest(_Strict):
    password: str = Field(min_length=1, max_length=256)


class GoogleLoginRequest(_Strict):
    id_token: str = Field(min_length=10, max_length=8192)
    device_name: str | None = Field(default=None, max_length=128)


class CrashReportRequest(_Strict):
    app_version: str = Field(min_length=1, max_length=64)
    android_version: str | None = Field(default=None, max_length=64)
    device_model: str | None = Field(default=None, max_length=128)
    # 16 KB cap (chars); the global request-size limit also applies.
    stack_trace: str = Field(min_length=1, max_length=16384)
    message: str | None = Field(default=None, max_length=1024)


class SearchRequest(_Strict):
    query: str = Field(min_length=1, max_length=200)
    limit: int = Field(default=10, ge=1, le=20)


class PushTokenRequest(_Strict):
    token: str = Field(min_length=10, max_length=1024)
    platform: str = Field(pattern="^(android|ios|web)$")


class PushTokenDeleteRequest(_Strict):
    token: str = Field(min_length=10, max_length=1024)
