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

    def _execute_count(self, sql: str, params: tuple = ()) -> int:
        """Run a write and return affected row count (atomic token consume)."""
        sql = self._ph(sql)
        if self.is_postgres:
            with psycopg.connect(self.settings.database_url) as conn:  # type: ignore[union-attr]
                with conn.cursor() as cur:
                    cur.execute(sql, params)
                    return int(cur.rowcount or 0)
        assert self._sqlite is not None
        with self._lock:
            cur = self._sqlite.execute(sql, params)
            count = int(cur.rowcount or 0)
            self._sqlite.commit()
            return count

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
        # Email verification + Google identity on users (migrate in place).
        # password_hash stays NOT NULL: Google-created accounts store a hash
        # of a random unusable password, so password login simply fails
        # until the user sets one via the forgot-password flow.
        user_columns = self._columns("users")
        for column, ddl in (
            ("email_verified", "INTEGER NOT NULL DEFAULT 0"),
            ("google_sub", "TEXT"),
        ):
            if column not in user_columns:
                self._execute(f"ALTER TABLE users ADD COLUMN {column} {ddl}")
        self._execute(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_users_google_sub "
            "ON users(google_sub)"
        )
        # Single-use, hashed, expiring tokens. Only SHA-256 hashes are
        # stored, so a DB leak does not hand out usable reset links.
        for table in ("password_resets", "email_verifications"):
            self._execute(
                f"""CREATE TABLE IF NOT EXISTS {table} (
                    id {id_type},
                    user_id BIGINT NOT NULL REFERENCES users(id),
                    token_hash TEXT NOT NULL UNIQUE,
                    expires_at BIGINT NOT NULL,
                    used_at BIGINT,
                    created_at BIGINT NOT NULL
                )"""
            )
            self._execute(
                f"CREATE INDEX IF NOT EXISTS idx_{table}_user ON {table}(user_id)"
            )
        # App crash reports (guest or signed-in; user_id recorded if known).
        self._execute(
            f"""CREATE TABLE IF NOT EXISTS crash_reports (
                id {id_type},
                user_id BIGINT REFERENCES users(id),
                app_version TEXT NOT NULL,
                android_version TEXT,
                device_model TEXT,
                stack_trace TEXT NOT NULL,
                message TEXT,
                ip TEXT,
                user_agent TEXT,
                created_at BIGINT NOT NULL
            )"""
        )
        self._execute(
            "CREATE INDEX IF NOT EXISTS idx_crash_reports_created "
            "ON crash_reports(created_at)"
        )
        # Push tokens (registration only for now; no FCM sending yet).
        self._execute(
            f"""CREATE TABLE IF NOT EXISTS push_tokens (
                id {id_type},
                user_id BIGINT NOT NULL REFERENCES users(id),
                token TEXT NOT NULL UNIQUE,
                platform TEXT NOT NULL,
                created_at BIGINT NOT NULL,
                updated_at BIGINT NOT NULL
            )"""
        )
        self._execute(
            "CREATE INDEX IF NOT EXISTS idx_push_tokens_user ON push_tokens(user_id)"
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
    def create_user(
        self, email: str, password_hash: str,
        email_verified: bool = False, google_sub: str | None = None,
    ) -> int | None:
        """Insert a user; return id, or None if the email already exists."""
        params = (email, password_hash, int(time.time()),
                  1 if email_verified else 0, google_sub)
        try:
            if self.is_postgres:
                rows = self._execute(
                    "INSERT INTO users (email, password_hash, created_at, "
                    "email_verified, google_sub) VALUES (?, ?, ?, ?, ?) "
                    "RETURNING id",
                    params,
                )
                return int(rows[0]["id"])
            self._execute(
                "INSERT INTO users (email, password_hash, created_at, "
                "email_verified, google_sub) VALUES (?, ?, ?, ?, ?)",
                params,
            )
            rows = self._execute("SELECT id FROM users WHERE email = ?", (email,))
            return int(rows[0]["id"])
        except Exception as exc:
            if "unique" in str(exc).lower() or "duplicate" in str(exc).lower():
                return None
            raise

    def get_user_by_email(self, email: str) -> dict | None:
        rows = self._execute(
            "SELECT id, email, password_hash, email_verified, google_sub "
            "FROM users WHERE email = ?", (email,)
        )
        return rows[0] if rows else None

    def get_user_by_id(self, user_id: int) -> dict | None:
        rows = self._execute(
            "SELECT id, email, email_verified, google_sub "
            "FROM users WHERE id = ?", (user_id,)
        )
        return rows[0] if rows else None

    def get_user_auth_by_id(self, user_id: int) -> dict | None:
        """Like get_user_by_id but includes the password hash (internal)."""
        rows = self._execute(
            "SELECT id, email, password_hash, email_verified "
            "FROM users WHERE id = ?", (user_id,)
        )
        return rows[0] if rows else None

    def get_user_by_google_sub(self, google_sub: str) -> dict | None:
        rows = self._execute(
            "SELECT id, email, email_verified, google_sub "
            "FROM users WHERE google_sub = ?", (google_sub,)
        )
        return rows[0] if rows else None

    def link_google_account(self, user_id: int, google_sub: str) -> None:
        """Attach a Google identity; Google already verified the email."""
        self._execute(
            "UPDATE users SET google_sub = ?, email_verified = 1 WHERE id = ?",
            (google_sub, user_id),
        )

    def set_email_verified(self, user_id: int) -> None:
        self._execute(
            "UPDATE users SET email_verified = 1 WHERE id = ?", (user_id,)
        )

    def update_password(self, user_id: int, password_hash: str) -> None:
        self._execute(
            "UPDATE users SET password_hash = ? WHERE id = ?",
            (password_hash, user_id),
        )

    def delete_user(self, user_id: int) -> None:
        """Erase the account and everything tied to it.

        Crash reports are anonymized (user_id -> NULL) rather than deleted
        so stability data survives; login events are deleted with the user.
        """
        self._execute(
            "UPDATE crash_reports SET user_id = NULL WHERE user_id = ?",
            (user_id,),
        )
        for table in ("push_tokens", "password_resets", "email_verifications",
                      "refresh_tokens", "login_events"):
            self._execute(f"DELETE FROM {table} WHERE user_id = ?", (user_id,))
        self._execute("DELETE FROM users WHERE id = ?", (user_id,))

    # -- single-use tokens (password reset / email verification) -----------
    # Table names come only from the two literal callers below, never input.
    def _create_auth_token(self, table: str, user_id: int, raw: str, ttl: int) -> None:
        now = int(time.time())
        # A fresh token invalidates earlier unused ones for this user.
        self._execute(
            f"UPDATE {table} SET used_at = ? WHERE user_id = ? AND used_at IS NULL",
            (now, user_id),
        )
        self._execute(
            f"INSERT INTO {table} (user_id, token_hash, expires_at, created_at) "
            "VALUES (?, ?, ?, ?)",
            (user_id, sha256_hex(raw), now + ttl, now),
        )

    def _peek_auth_token(self, table: str, raw: str) -> dict | None:
        """User row for a valid unused token, without consuming it."""
        rows = self._execute(
            f"SELECT u.id, u.email, u.email_verified FROM {table} t "
            "JOIN users u ON u.id = t.user_id "
            "WHERE t.token_hash = ? AND t.used_at IS NULL AND t.expires_at > ?",
            (sha256_hex(raw), int(time.time())),
        )
        return rows[0] if rows else None

    def _consume_auth_token(self, table: str, raw: str) -> int | None:
        """Atomically mark a token used; return user_id or None."""
        user = self._peek_auth_token(table, raw)
        if user is None:
            return None
        changed = self._execute_count(
            f"UPDATE {table} SET used_at = ? "
            "WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?",
            (int(time.time()), sha256_hex(raw), int(time.time())),
        )
        return int(user["id"]) if changed == 1 else None

    def create_password_reset(self, user_id: int, raw: str, ttl: int = 30 * 60) -> None:
        self._create_auth_token("password_resets", user_id, raw, ttl)

    def peek_password_reset(self, raw: str) -> dict | None:
        return self._peek_auth_token("password_resets", raw)

    def consume_password_reset(self, raw: str) -> int | None:
        return self._consume_auth_token("password_resets", raw)

    def create_email_verification(self, user_id: int, raw: str, ttl: int = 24 * 3600) -> None:
        self._create_auth_token("email_verifications", user_id, raw, ttl)

    def consume_email_verification(self, raw: str) -> int | None:
        return self._consume_auth_token("email_verifications", raw)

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

    def revoke_all_sessions(
        self, user_id: int, except_family_id: str | None = None
    ) -> None:
        """Revoke every session, optionally keeping the current device."""
        if except_family_id:
            self._execute(
                "UPDATE refresh_tokens SET revoked = 1 "
                "WHERE user_id = ? AND family_id != ?",
                (user_id, except_family_id),
            )
        else:
            self._execute(
                "UPDATE refresh_tokens SET revoked = 1 WHERE user_id = ?",
                (user_id,),
            )

    def session_belongs_to(self, user_id: int, family_id: str) -> bool:
        rows = self._execute(
            "SELECT family_id FROM refresh_tokens "
            "WHERE user_id = ? AND family_id = ? AND revoked = 0",
            (user_id, family_id),
        )
        return bool(rows)

    # -- crash reports -------------------------------------------------------
    def create_crash_report(
        self, user_id: int | None, app_version: str,
        android_version: str | None, device_model: str | None,
        stack_trace: str, message: str | None,
        ip: str | None = None, user_agent: str | None = None,
    ) -> int:
        params = (user_id, app_version, android_version, device_model,
                  stack_trace, message, ip, user_agent, int(time.time()))
        sql = (
            "INSERT INTO crash_reports (user_id, app_version, android_version, "
            "device_model, stack_trace, message, ip, user_agent, created_at) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
        )
        if self.is_postgres:
            rows = self._execute(sql + " RETURNING id", params)
            return int(rows[0]["id"])
        self._execute(sql, params)
        rows = self._execute("SELECT MAX(id) AS id FROM crash_reports")
        return int(rows[0]["id"])

    def list_crash_reports(self, limit: int = 50) -> list[dict]:
        rows = self._execute(
            "SELECT id, user_id, app_version, android_version, device_model, "
            "stack_trace, message, ip, user_agent, created_at "
            "FROM crash_reports ORDER BY created_at DESC, id DESC LIMIT ?",
            (int(limit),),
        )
        return [dict(row) for row in rows]

    # -- push tokens (registration only; sending is future work) -------------
    def upsert_push_token(self, user_id: int, token: str, platform: str) -> None:
        now = int(time.time())
        # A device token belongs to whoever registered it last (shared
        # phones / account switch), so re-registering reassigns it.
        self._execute_count(
            "UPDATE push_tokens SET user_id = ?, platform = ?, updated_at = ? "
            "WHERE token = ?",
            (user_id, platform, now, token),
        )
        rows = self._execute(
            "SELECT id FROM push_tokens WHERE token = ?", (token,)
        )
        if not rows:
            self._execute(
                "INSERT INTO push_tokens (user_id, token, platform, "
                "created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                (user_id, token, platform, now, now),
            )

    def delete_push_token(self, user_id: int, token: str) -> bool:
        changed = self._execute_count(
            "DELETE FROM push_tokens WHERE user_id = ? AND token = ?",
            (user_id, token),
        )
        return changed > 0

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
            "WHERE event IN ('login', 'register', 'google_login') "
            "AND created_at > ?",
            (int(time.time()) - 24 * 3600,),
        )
        crashes = self._execute("SELECT COUNT(*) AS n FROM crash_reports")
        verified = self._execute(
            "SELECT COUNT(*) AS n FROM users WHERE email_verified = 1"
        )
        return {
            "total_users": int(users[0]["n"]),
            "verified_users": int(verified[0]["n"]),
            "active_sessions": int(sessions[0]["n"]),
            "active_devices": int(sessions[0]["n"]),
            "logins_last_24h": int(logins_today[0]["n"]),
            "total_crash_reports": int(crashes[0]["n"]),
        }

    @staticmethod
    def new_family_id() -> str:
        return uuid.uuid4().hex
