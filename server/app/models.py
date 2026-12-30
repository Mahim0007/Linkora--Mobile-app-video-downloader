"""Request/response schemas. Strict length limits keep payloads tiny."""
from __future__ import annotations

from pydantic import BaseModel, Field


class ResolveRequest(BaseModel):
    url: str = Field(min_length=8, max_length=2048)


class JobRequest(BaseModel):
    url: str = Field(min_length=8, max_length=2048)
    format_id: str = Field(min_length=1, max_length=64)
    kind: str = Field(pattern="^(video|audio)$")


class RegisterRequest(BaseModel):
    email: str = Field(min_length=5, max_length=254)
    password: str = Field(min_length=1, max_length=256)


class LoginRequest(BaseModel):
    email: str = Field(min_length=5, max_length=254)
    password: str = Field(min_length=1, max_length=256)


class RefreshRequest(BaseModel):
    refresh_token: str = Field(min_length=10, max_length=512)
