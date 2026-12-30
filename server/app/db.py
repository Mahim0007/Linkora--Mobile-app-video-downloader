"""Database layer: SQLite by default, Postgres when DATABASE_URL is set.

All queries are parameterized — values are never string-formatted into SQL,
which is what prevents SQL injection. The app's DB account should also be
least-privilege in production (no DDL/superuser rights at runtime).
"""
from __future__ import annotations

import os
import sqlite3
import threading
import time
import uuid

from .config import Settings
from .security import sha256_hex

try:  # optional; only needed when DATABASE_URL points at Postgres
    import psycopg
except Exception:  # pragma: no cover
    psycopg = None  # type: ignore


class Database:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.is_postgres = settings.database_url.startswith(("postgres://", "postgresql://"))
        if self.is_postgres and psycopg is None:
            raise RuntimeError("DATABASE_URL is Postgres but psycopg is not installed")
        self._lock = threading.Lock()
        self._sqlite: sqlite3.Connection | None = None
        if not self.is_postgres:
            self._sqlite = sqlite3.connect(settings.sqlite_path, check_same_thread=False)
            self._sqlite.row_factory = sqlite3.Row
            self._sqlite.execute("PRAGMA journal_mode=WAL")
            self._sqlite.execute("PRAGMA foreign_keys=ON")
            # The DB holds password hashes + token hashes: owner-only file.
            try:
                os.chmod(settings.sqlite_path, 0o600)
            except OSError:
                pass
        self._init_schema()

    # -- low-level helpers -------------------------------------------------
    def _ph(self, sql: str) -> str:
        """Translate '?' placeholders to Postgres '%s' when needed."""
        return sql.replace("?", "%s") if self.is_postgres else sql

    def _execute(self, sql: str, params: tuple = ()) -> list[dict]:
        sql = self._ph(sql)
        if self.is_postgres:
            with psycopg.connect(self.settings.database_url) as conn:  # type: ignore[union-attr]
                with conn.cursor() as cur:
                    cur.execute(sql, params)
                    if cur.description:
                        columns = [d.name for d in cur.description]
                        return [dict(zip(columns, row)) for row in cur.fetchall()]
                    return []
        assert self._sqlite is not None
        with self._lock:
            cur = self._sqlite.execute(sql, params)
            rows = [dict(row) for row in cur.fetchall()] if cur.description else []
            self._sqlite.commit()
            return rows

    def _init_schema(self) -> None:
        id_type = "BIGSERIAL PRIMARY KEY" if self.is_postgres else "INTEGER PRIMARY KEY AUTOINCREMENT"
        self._execute(
            f"""CREATE TABLE IF NOT EXISTS users (
                id {id_type},
                email TEXT NOT NULL UNIQUE,
                password_hash TEXT NOT NULL,
                created_at BIGINT NOT NULL
            )"""
        )
        self._execute(
            f"""CREATE TABLE IF NOT EXISTS refresh_tokens (
                id {id_type},
                user_id BIGINT NOT NULL REFERENCES users(id),
                token_hash TEXT NOT NULL UNIQUE,
                family_id TEXT NOT NULL,
                expires_at BIGINT NOT NULL,
                revoked INTEGER NOT NULL DEFAULT 0,
                replaced_by TEXT,
                created_at BIGINT NOT NULL
            )"""
        )
        self._execute(
            "CREATE INDEX IF NOT EXISTS idx_refresh_family ON refresh_tokens(family_id)"
        )

    # -- users -------------------------------------------------------------
    def create_user(self, email: str, password_hash: str) -> int | None:
        """Insert a user; return id, or None if the email already exists."""
        try:
            if self.is_postgres:
                rows = self._execute(
                    "INSERT INTO users (email, password_hash, created_at) VALUES (?, ?, ?) "
                    "RETURNING id",
                    (email, password_hash, int(time.time())),
                )
                return int(rows[0]["id"])
            self._execute(
                "INSERT INTO users (email, password_hash, created_at) VALUES (?, ?, ?)",
                (email, password_hash, int(time.time())),
            )
            rows = self._execute("SELECT id FROM users WHERE email = ?", (email,))
            return int(rows[0]["id"])
        except Exception as exc:
            if "unique" in str(exc).lower() or "duplicate" in str(exc).lower():
                return None
            raise

    def get_user_by_email(self, email: str) -> dict | None:
        rows = self._execute(
            "SELECT id, email, password_hash FROM users WHERE email = ?", (email,)
        )
        return rows[0] if rows else None

    def get_user_by_id(self, user_id: int) -> dict | None:
        rows = self._execute("SELECT id, email FROM users WHERE id = ?", (user_id,))
        return rows[0] if rows else None

    # -- refresh tokens (rotating, with reuse detection) -------------------
    def store_refresh_token(self, user_id: int, raw_token: str, family_id: str, ttl: int) -> None:
        self._execute(
            "INSERT INTO refresh_tokens "
            "(user_id, token_hash, family_id, expires_at, created_at) VALUES (?, ?, ?, ?, ?)",
            (user_id, sha256_hex(raw_token), family_id, int(time.time()) + ttl, int(time.time())),
        )

    def rotate_refresh_token(self, raw_token: str, new_raw_token: str, ttl: int) -> int | None:
        """Consume a refresh token and issue its replacement.

        Returns the user id on success. If an already-rotated/revoked token
        is presented again (possible theft), the whole token family is
        revoked and None is returned.
        """
        token_hash = sha256_hex(raw_token)
        rows = self._execute(
            "SELECT user_id, family_id, expires_at, revoked FROM refresh_tokens "
            "WHERE token_hash = ?",
            (token_hash,),
        )
        if not rows:
            return None
        row = rows[0]
        if row["revoked"] or int(row["expires_at"]) <= int(time.time()):
            # Reuse of a dead token: kill the family to force re-login.
            self._execute(
                "UPDATE refresh_tokens SET revoked = 1 WHERE family_id = ?",
                (row["family_id"],),
            )
            return None
        self._execute(
            "UPDATE refresh_tokens SET revoked = 1, replaced_by = ? WHERE token_hash = ?",
            (sha256_hex(new_raw_token), token_hash),
        )
        self.store_refresh_token(int(row["user_id"]), new_raw_token, row["family_id"], ttl)
        return int(row["user_id"])

    def revoke_refresh_family(self, raw_token: str) -> None:
        rows = self._execute(
            "SELECT family_id FROM refresh_tokens WHERE token_hash = ?",
            (sha256_hex(raw_token),),
        )
        if rows:
            self._execute(
                "UPDATE refresh_tokens SET revoked = 1 WHERE family_id = ?",
                (rows[0]["family_id"],),
            )

    @staticmethod
    def new_family_id() -> str:
        return uuid.uuid4().hex
