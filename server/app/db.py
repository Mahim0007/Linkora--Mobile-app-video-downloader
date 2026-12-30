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
        # Device/session metadata on refresh tokens (added after first
        # release; migrate existing DBs in place, SQLite + Postgres).
        existing = self._columns("refresh_tokens")
        for column, ddl in (
            ("device_name", "TEXT"),
            ("ip", "TEXT"),
            ("user_agent", "TEXT"),
            ("last_used_at", "BIGINT"),
        ):
            if column not in existing:
                self._execute(f"ALTER TABLE refresh_tokens ADD COLUMN {column} {ddl}")
        # Audit trail: who logged in (or failed / logged out), when, from
        # which device/IP. Powers the user's own login history and the
        # locked admin overview.
        self._execute(
            f"""CREATE TABLE IF NOT EXISTS login_events (
                id {id_type},
                user_id BIGINT REFERENCES users(id),
                email TEXT NOT NULL,
                event TEXT NOT NULL,
                ip TEXT,
                user_agent TEXT,
                device_name TEXT,
                created_at BIGINT NOT NULL
            )"""
        )
        self._execute(
            "CREATE INDEX IF NOT EXISTS idx_login_events_user "
            "ON login_events(user_id, created_at)"
        )
        self._execute(
            "CREATE INDEX IF NOT EXISTS idx_login_events_created "
            "ON login_events(created_at)"
        )

    def _columns(self, table: str) -> set[str]:
        if self.is_postgres:
            rows = self._execute(
                "SELECT column_name FROM information_schema.columns "
                "WHERE table_name = ?",
                (table,),
            )
            return {str(row["column_name"]) for row in rows}
        rows = self._execute(f"PRAGMA table_info({table})")
        return {str(row["name"]) for row in rows}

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
    def store_refresh_token(
        self, user_id: int, raw_token: str, family_id: str, ttl: int,
        device_name: str | None = None, ip: str | None = None,
        user_agent: str | None = None,
    ) -> None:
        now = int(time.time())
        self._execute(
            "INSERT INTO refresh_tokens "
            "(user_id, token_hash, family_id, expires_at, created_at, "
            "device_name, ip, user_agent, last_used_at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (user_id, sha256_hex(raw_token), family_id, now + ttl, now,
             device_name, ip, user_agent, now),
        )

    def rotate_refresh_token(
        self, raw_token: str, new_raw_token: str, ttl: int,
        ip: str | None = None, user_agent: str | None = None,
    ) -> tuple[int | None, dict | None]:
        """Consume a refresh token and issue its replacement.

        Returns (user_id, session_info) on success. If an already-rotated
        or revoked token is presented again (possible theft), the whole
        token family is revoked and (None, info) is returned with
        info["reused"] = True so the caller can audit-log it. Unknown or
        merely expired tokens return (None, info_or_None) with reused False.
        """
        token_hash = sha256_hex(raw_token)
        rows = self._execute(
            "SELECT rt.user_id, rt.family_id, rt.expires_at, rt.revoked, "
            "rt.device_name, rt.ip, rt.user_agent, u.email "
            "FROM refresh_tokens rt JOIN users u ON u.id = rt.user_id "
            "WHERE rt.token_hash = ?",
            (token_hash,),
        )
        if not rows:
            return None, None
        row = rows[0]
        info = {
            "user_id": int(row["user_id"]),
            "email": row["email"],
            "family_id": row["family_id"],
            "device_name": row["device_name"],
            "ip": ip or row["ip"],
            "user_agent": user_agent or row["user_agent"],
            "reused": bool(row["revoked"]),
        }
        if row["revoked"] or int(row["expires_at"]) <= int(time.time()):
            # Reuse of a dead token: kill the family to force re-login.
            self._execute(
                "UPDATE refresh_tokens SET revoked = 1 WHERE family_id = ?",
                (row["family_id"],),
            )
            return None, info
        self._execute(
            "UPDATE refresh_tokens SET revoked = 1, replaced_by = ?, "
            "last_used_at = ? WHERE token_hash = ?",
            (sha256_hex(new_raw_token), int(time.time()), token_hash),
        )
        self.store_refresh_token(
            int(row["user_id"]), new_raw_token, row["family_id"], ttl,
            device_name=row["device_name"], ip=info["ip"],
            user_agent=info["user_agent"],
        )
        return int(row["user_id"]), info

    def revoke_refresh_family(self, raw_token: str) -> dict | None:
        """Revoke a session family; return its info (for audit) or None."""
        rows = self._execute(
            "SELECT rt.user_id, rt.family_id, rt.device_name, rt.ip, "
            "rt.user_agent, u.email "
            "FROM refresh_tokens rt JOIN users u ON u.id = rt.user_id "
            "WHERE rt.token_hash = ?",
            (sha256_hex(raw_token),),
        )
        if not rows:
            return None
        self._execute(
            "UPDATE refresh_tokens SET revoked = 1 WHERE family_id = ?",
            (rows[0]["family_id"],),
        )
        row = rows[0]
        return {
            "user_id": int(row["user_id"]), "email": row["email"],
            "family_id": row["family_id"], "device_name": row["device_name"],
            "ip": row["ip"], "user_agent": row["user_agent"],
        }

    # -- sessions / devices --------------------------------------------------
    def list_sessions(self, user_id: int) -> list[dict]:
        """One row per active device session (refresh-token family)."""
        rows = self._execute(
            "SELECT rt.family_id AS session_id, rt.device_name, rt.ip, "
            "rt.user_agent, fam.created_at AS created_at, "
            "COALESCE(rt.last_used_at, rt.created_at) AS last_used_at, "
            "rt.expires_at "
            "FROM refresh_tokens rt "
            "JOIN (SELECT family_id, MIN(created_at) AS created_at "
            "      FROM refresh_tokens WHERE user_id = ? GROUP BY family_id) fam "
            "  ON fam.family_id = rt.family_id "
            "WHERE rt.user_id = ? AND rt.revoked = 0 AND rt.expires_at > ? "
            "ORDER BY last_used_at DESC",
            (user_id, user_id, int(time.time())),
        )
        return [dict(row) for row in rows]

    def revoke_session(self, user_id: int, family_id: str) -> bool:
        """Log out one of the user's own devices. False if not theirs."""
        rows = self._execute(
            "SELECT family_id FROM refresh_tokens "
            "WHERE user_id = ? AND family_id = ? AND revoked = 0",
            (user_id, family_id),
        )
        if not rows:
            return False
        self._execute(
            "UPDATE refresh_tokens SET revoked = 1 "
            "WHERE user_id = ? AND family_id = ?",
            (user_id, family_id),
        )
        return True

    # -- login audit ---------------------------------------------------------
    def record_login_event(
        self, user_id: int | None, email: str, event: str,
        ip: str | None = None, user_agent: str | None = None,
        device_name: str | None = None,
    ) -> None:
        self._execute(
            "INSERT INTO login_events "
            "(user_id, email, event, ip, user_agent, device_name, created_at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?)",
            (user_id, email, event, ip, user_agent, device_name,
             int(time.time())),
        )

    def login_history(self, user_id: int, limit: int = 50) -> list[dict]:
        rows = self._execute(
            "SELECT event, email, ip, user_agent, device_name, created_at "
            "FROM login_events WHERE user_id = ? "
            "ORDER BY created_at DESC, id DESC LIMIT ?",
            (user_id, int(limit)),
        )
        return [dict(row) for row in rows]

    def recent_login_events(self, limit: int = 50) -> list[dict]:
        rows = self._execute(
            "SELECT user_id, event, email, ip, user_agent, device_name, "
            "created_at FROM login_events "
            "ORDER BY created_at DESC, id DESC LIMIT ?",
            (int(limit),),
        )
        return [dict(row) for row in rows]

    def admin_overview(self) -> dict:
        users = self._execute("SELECT COUNT(*) AS n FROM users")
        sessions = self._execute(
            "SELECT COUNT(DISTINCT family_id) AS n FROM refresh_tokens "
            "WHERE revoked = 0 AND expires_at > ?",
            (int(time.time()),),
        )
        logins_today = self._execute(
            "SELECT COUNT(*) AS n FROM login_events "
            "WHERE event IN ('login', 'register') AND created_at > ?",
            (int(time.time()) - 24 * 3600,),
        )
        return {
            "total_users": int(users[0]["n"]),
            "active_sessions": int(sessions[0]["n"]),
            "active_devices": int(sessions[0]["n"]),
            "logins_last_24h": int(logins_today[0]["n"]),
        }

    @staticmethod
    def new_family_id() -> str:
        return uuid.uuid4().hex
