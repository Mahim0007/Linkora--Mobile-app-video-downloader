"""Regression tests: previously fixed bugs / security audit findings.

Each test names the incident it locks in (see docs/security-checklist.md).
If one of these fails, a fix has been undone — do not delete the test,
fix the code.

Run:  pip install fastapi httpx pytest && python -m pytest tests/test_regression.py -q
"""
import os
import sys
import tempfile

_tmp = tempfile.mkdtemp(prefix="linkora-regression-")
os.environ.setdefault("LINKORA_SQLITE_PATH", os.path.join(_tmp, "import.db"))
os.environ.setdefault("LINKORA_DOWNLOAD_DIR", os.path.join(_tmp, "downloads"))

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.dirname(__file__))

import pytest  # noqa: E402

from app.config import Settings  # noqa: E402
from test_smoke import make_client  # noqa: E402

PASSWORD = "Tr0ub4dor&3-horse"


def _register(client, email="user@example.com"):
    response = client.post(
        "/api/auth/register", json={"email": email, "password": PASSWORD}
    )
    assert response.status_code == 201
    return response.json()


# --------------------------------------------------------------------------
# Audit #5: users see only their own data — job ownership
# --------------------------------------------------------------------------
def test_regression_job_not_visible_to_other_guest(tmp_path):
    with make_client(tmp_path) as client:
        created = client.post(
            "/api/jobs",
            json={"url": "https://www.youtube.com/watch?v=x",
                  "format_id": "137", "kind": "video"},
            headers={"X-Device-Id": "owner-device-1234"},
        )
        assert created.status_code == 202
        job_id = created.json()["job_id"]
        # Stranger gets 404 (not 403): existence itself must not leak.
        assert client.get(
            f"/api/jobs/{job_id}", headers={"X-Device-Id": "stranger-device-9"}
        ).status_code == 404
        assert client.get(f"/api/jobs/{job_id}").status_code == 404


def test_regression_job_not_visible_to_other_user(tmp_path):
    with make_client(tmp_path) as client:
        owner = _register(client, "owner@example.com")
        other = _register(client, "other@example.com")
        created = client.post(
            "/api/jobs",
            json={"url": "https://www.youtube.com/watch?v=x",
                  "format_id": "137", "kind": "video"},
            headers={"Authorization": f"Bearer {owner['access_token']}"},
        )
        assert created.status_code == 202
        job_id = created.json()["job_id"]
        assert client.get(
            f"/api/jobs/{job_id}",
            headers={"Authorization": f"Bearer {other['access_token']}"},
        ).status_code == 404


def test_regression_sessions_of_other_user_not_revocable(tmp_path):
    with make_client(tmp_path) as client:
        victim = _register(client, "victim@example.com")
        attacker = _register(client, "attacker@example.com")
        response = client.delete(
            f"/api/me/sessions/{victim['session_id']}",
            headers={"Authorization": f"Bearer {attacker['access_token']}"},
        )
        assert response.status_code == 404
        # Victim session still alive.
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": victim["refresh_token"]}
        ).status_code == 200


# --------------------------------------------------------------------------
# Audit #13: error responses must not echo submitted values / internals
# --------------------------------------------------------------------------
def test_regression_validation_error_does_not_echo_password(tmp_path):
    with make_client(tmp_path) as client:
        response = client.post(
            "/api/auth/register",
            json={"email": "not-an-email", "password": "Sup3rSecretValue!"},
        )
        assert response.status_code == 422
        assert "Sup3rSecretValue" not in response.text


def test_regression_unknown_fields_rejected(tmp_path):
    with make_client(tmp_path) as client:
        response = client.post(
            "/api/auth/register",
            json={"email": "a@example.com", "password": PASSWORD,
                  "is_admin": True},
        )
        assert response.status_code == 422


def test_regression_login_error_is_generic(tmp_path):
    """Unknown email and wrong password must look identical (no enumeration)."""
    with make_client(tmp_path) as client:
        _register(client)
        wrong_password = client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": "Wr0ng-Password!"},
        )
        unknown_email = client.post(
            "/api/auth/login",
            json={"email": "nobody@example.com", "password": "Wr0ng-Password!"},
        )
        assert wrong_password.status_code == unknown_email.status_code == 401
        assert wrong_password.json() == unknown_email.json()


def test_regression_oversized_and_malformed_requests(tmp_path):
    with make_client(tmp_path) as client:
        big = client.post(
            "/api/resolve", json={"url": "https://www.youtube.com/" + "a" * 70000}
        )
        assert big.status_code == 413
        malformed = client.post(
            "/api/resolve", content=b"{not json",
            headers={"Content-Type": "application/json"},
        )
        assert malformed.status_code == 422
        assert "Traceback" not in malformed.text


# --------------------------------------------------------------------------
# Audit #8/#12: HTTPS-only + debug/docs off in production, CORS guards
# --------------------------------------------------------------------------
def test_regression_production_requires_strong_secret(tmp_path):
    with pytest.raises(RuntimeError):
        Settings(env="production", secret_key="",
                 sqlite_path=str(tmp_path / "a.db"),
                 download_dir=str(tmp_path / "dl"))
    with pytest.raises(RuntimeError):
        Settings(env="production", secret_key="short",
                 sqlite_path=str(tmp_path / "a.db"),
                 download_dir=str(tmp_path / "dl"))
    with pytest.raises(RuntimeError):  # .env.example placeholder
        Settings(env="production",
                 secret_key="replace-me-with-a-real-secret-key-123456",
                 sqlite_path=str(tmp_path / "a.db"),
                 download_dir=str(tmp_path / "dl"))


def test_regression_cors_wildcard_and_http_refused(tmp_path):
    with pytest.raises(RuntimeError):
        Settings(env="test", secret_key="x" * 40, cors_origins=["*"],
                 sqlite_path=str(tmp_path / "a.db"),
                 download_dir=str(tmp_path / "dl"))
    with pytest.raises(RuntimeError):
        Settings(env="production", secret_key="x" * 40,
                 cors_origins=["http://example.com"],
                 sqlite_path=str(tmp_path / "a.db"),
                 download_dir=str(tmp_path / "dl"))


def test_regression_production_docs_disabled_and_hsts(tmp_path):
    from fastapi.testclient import TestClient

    from app.main import create_app

    settings = Settings(
        env="production",
        secret_key="test-secret-key-at-least-32-characters-long",
        sqlite_path=str(tmp_path / "prod.db"),
        download_dir=str(tmp_path / "downloads"),
    )
    with TestClient(create_app(settings)) as client:
        assert client.get("/docs").status_code == 404
        assert client.get("/openapi.json").status_code == 404
        health = client.get("/health")
        assert health.status_code == 200
        assert "strict-transport-security" in health.headers
        assert health.headers["x-content-type-options"] == "nosniff"
        assert health.headers["x-frame-options"] == "DENY"


# --------------------------------------------------------------------------
# Auth hardening: refresh reuse, SQLi, rate limits, admin lock
# --------------------------------------------------------------------------
def test_regression_refresh_reuse_revokes_whole_family(tmp_path):
    with make_client(tmp_path) as client:
        tokens = _register(client)
        rotated = client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        )
        assert rotated.status_code == 200
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        ).status_code == 401
        # The legitimately rotated token is dead too (theft assumed).
        assert client.post(
            "/api/auth/refresh",
            json={"refresh_token": rotated.json()["refresh_token"]},
        ).status_code == 401


@pytest.mark.parametrize("email", [
    "x@example.com' OR '1'='1",
    "x@example.com'; DROP TABLE users; --",
    "' UNION SELECT * FROM users --",
])
def test_regression_sql_injection_is_inert(tmp_path, email):
    with make_client(tmp_path) as client:
        _register(client)
        response = client.post(
            "/api/auth/login", json={"email": email, "password": PASSWORD}
        )
        assert response.status_code in (401, 422)
        # Table still there: normal login still works.
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": PASSWORD},
        ).status_code == 200


def test_regression_guest_rate_limit_with_retry_after(tmp_path):
    with make_client(tmp_path, guest_resolve_per_min=2) as client:
        payload = {"url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ"}
        headers = {"X-Device-Id": "rate-limit-device-1"}
        assert client.post("/api/resolve", json=payload, headers=headers).status_code == 200
        assert client.post("/api/resolve", json=payload, headers=headers).status_code == 200
        limited = client.post("/api/resolve", json=payload, headers=headers)
        assert limited.status_code == 429
        assert int(limited.headers["retry-after"]) >= 1


def test_regression_admin_endpoints_404_when_token_unset(tmp_path):
    with make_client(tmp_path) as client:
        for path in ("/api/admin/overview", "/api/admin/login-events"):
            assert client.get(path).status_code == 404
            assert client.get(
                path, headers={"X-Admin-Token": "guessed-token"}
            ).status_code == 404


def test_regression_admin_wrong_token_rejected(tmp_path):
    with make_client(tmp_path, admin_token="real-admin-token-123456") as client:
        assert client.get("/api/admin/overview").status_code == 401
        assert client.get(
            "/api/admin/overview", headers={"X-Admin-Token": "real-admin-token-12345"}
        ).status_code == 401


def test_regression_format_id_flag_injection_rejected(tmp_path):
    with make_client(tmp_path) as client:
        for format_id in ("--exec=evil", "-o/tmp/pwn", "137;id"):
            response = client.post(
                "/api/jobs",
                json={"url": "https://www.youtube.com/watch?v=x",
                      "format_id": format_id, "kind": "video"},
            )
            assert response.status_code == 422, format_id


def test_regression_ssrf_urls_rejected(tmp_path):
    with make_client(tmp_path) as client:
        for url in (
            "https://127.0.0.1/admin",
            "https://169.254.169.254/latest/meta-data/",
            "https://user:pass@www.youtube.com/watch?v=1",
            "https://www.youtube.com:8443/watch?v=1",
        ):
            assert client.post(
                "/api/resolve", json={"url": url}
            ).status_code == 422, url
