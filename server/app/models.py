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
