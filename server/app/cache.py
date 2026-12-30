"""Resolve-result cache: Redis when REDIS_URL is set, else in-memory TTL.

Caching resolve metadata is a major scale lever: popular links are resolved
once and served from cache, so 100k users asking for the same video do not
mean 100k yt-dlp runs.
"""
from __future__ import annotations

import json
import threading
import time
from typing import Any

try:  # optional
    import redis
except Exception:  # pragma: no cover
    redis = None  # type: ignore


class TTLCache:
    def __init__(self, redis_url: str = "", default_ttl: int = 900):
        self.default_ttl = default_ttl
        self._memory: dict[str, tuple[float, Any]] = {}
        self._lock = threading.Lock()
        self._redis = None
        if redis_url and redis is not None:
            try:
                client = redis.Redis.from_url(redis_url, socket_timeout=2)
                client.ping()
                self._redis = client
            except Exception:
                self._redis = None  # fall back to memory; never crash on cache

    @property
    def backend(self) -> str:
        return "redis" if self._redis is not None else "memory"

    def get(self, key: str) -> Any | None:
        if self._redis is not None:
            try:
                raw = self._redis.get(key)
                return json.loads(raw) if raw else None
            except Exception:
                return None
        with self._lock:
            entry = self._memory.get(key)
            if not entry:
                return None
            expires, value = entry
            if expires <= time.time():
                self._memory.pop(key, None)
                return None
            return value

    def set(self, key: str, value: Any, ttl: int | None = None) -> None:
        ttl = ttl or self.default_ttl
        if self._redis is not None:
            try:
                self._redis.set(key, json.dumps(value), ex=ttl)
                return
            except Exception:
                pass
        with self._lock:
            # Opportunistic cleanup keeps the dict bounded under churn.
            if len(self._memory) > 5000:
                now = time.time()
                self._memory = {k: v for k, v in self._memory.items() if v[0] > now}
            self._memory[key] = (time.time() + ttl, value)
