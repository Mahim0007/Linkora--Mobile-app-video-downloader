"""Rate limiting: token buckets + login brute-force protection.

In-memory by design for a single instance (the free-hosting starting point).
When you scale to multiple API instances, move these counters to Redis —
the interfaces below are deliberately small to make that swap easy.
"""
from __future__ import annotations

import asyncio
import threading
import time


class TokenBucketLimiter:
    """Classic token bucket keyed by an arbitrary string (IP, device, user)."""

    def __init__(self) -> None:
        self._buckets: dict[str, tuple[float, float]] = {}  # key -> (tokens, updated)
        self._lock = threading.Lock()

    def allow(self, key: str, capacity: int, window_seconds: float) -> tuple[bool, float]:
        """Consume one token. Returns (allowed, retry_after_seconds)."""
        refill_rate = capacity / window_seconds
        now = time.monotonic()
        with self._lock:
            if len(self._buckets) > 10_000:
                self._buckets = {
                    k: v for k, v in self._buckets.items() if now - v[1] < 3600
                }
            tokens, updated = self._buckets.get(key, (float(capacity), now))
            tokens = min(float(capacity), tokens + (now - updated) * refill_rate)
            if tokens >= 1.0:
                self._buckets[key] = (tokens - 1.0, now)
                return True, 0.0
            self._buckets[key] = (tokens, now)
            retry_after = (1.0 - tokens) / refill_rate if refill_rate else window_seconds
            return False, retry_after

    def prune(self, max_age: float = 3600) -> None:
        now = time.monotonic()
        with self._lock:
            self._buckets = {
                k: v for k, v in self._buckets.items() if now - v[1] < max_age
            }


class LoginGuard:
    """Progressive delay + temporary lockout for password guessing.

    Failures are tracked per (email, IP). Each failure adds an exponentially
    growing delay before the response; after MAX_FAILURES within the window
    the pair is locked out for LOCKOUT_SECONDS. A successful login clears it.
    """

    MAX_FAILURES = 8
    WINDOW = 15 * 60
    LOCKOUT_SECONDS = 15 * 60

    def __init__(self) -> None:
        self._failures: dict[str, list[float]] = {}
        self._locked_until: dict[str, float] = {}
        self._lock = threading.Lock()

    def _recent(self, key: str, now: float) -> list[float]:
        return [t for t in self._failures.get(key, []) if now - t < self.WINDOW]

    def locked_for(self, key: str) -> float:
        with self._lock:
            remaining = self._locked_until.get(key, 0.0) - time.monotonic()
            return max(0.0, remaining)

    async def register_failure(self, key: str) -> None:
        now = time.monotonic()
        with self._lock:
            if len(self._failures) > 10_000:
                self._failures = {
                    k: [t for t in ts if now - t < self.WINDOW]
                    for k, ts in self._failures.items()
                }
                self._failures = {k: ts for k, ts in self._failures.items() if ts}
                self._locked_until = {
                    k: until for k, until in self._locked_until.items() if until > now
                }
            failures = self._recent(key, now) + [now]
            self._failures[key] = failures
            count = len(failures)
            if count >= self.MAX_FAILURES:
                self._locked_until[key] = now + self.LOCKOUT_SECONDS
        # Progressive delay: 0.5s, 1s, 2s, 4s ... capped at 8s. This makes
        # online guessing painfully slow without punishing a typo.
        await asyncio.sleep(min(8.0, 0.5 * (2 ** (count - 1))))

    def register_success(self, key: str) -> None:
        with self._lock:
            self._failures.pop(key, None)
            self._locked_until.pop(key, None)
