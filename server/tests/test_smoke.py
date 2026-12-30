"""Smoke tests: health, URL rejection, auth flow, refresh rotation, limits.

Run:  pip install fastapi httpx pytest && python -m pytest tests/ -q
The yt-dlp resolver is stubbed, so no network or yt-dlp install is needed.
"""
import os
import sys
import tempfile

# Point the module-level app (created on import) at throwaway paths.
_tmp = tempfile.mkdtemp(prefix="linkora-test-")
os.environ.setdefault("LINKORA_SQLITE_PATH", os.path.join(_tmp, "import.db"))
os.environ.setdefault("LINKORA_DOWNLOAD_DIR", os.path.join(_tmp, "downloads"))

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from fastapi.testclient import TestClient  # noqa: E402

from app.config import Settings  # noqa: E402
from app.main import create_app  # noqa: E402


def make_client(tmp_path, **overrides):
    env = overrides.pop("env", "test")
    settings = Settings(
        env=env,
        secret_key="test-secret-key-at-least-32-characters-long",
        sqlite_path=str(tmp_path / "test.db"),
        download_dir=str(tmp_path / "downloads"),
        **overrides,
    )
    app = create_app(settings)

    async def fake_resolver(url, platform, timeout, playlist_limit=50):
        return {
            "platform": platform,
            "title": "Test Video",
            "uploader": "Tester",
            "duration_seconds": 60,
            "thumbnail": None,
            "webpage_url": url,
            "video_formats": [
                {"format_id": "137", "kind": "video", "label": "Full HD",
                 "height": 1080, "ext": "mp4", "filesize": 10_000_000,
                 "has_audio": False, "recommended": True}
            ],
            "audio_formats": [
                {"format_id": "audio-mp3-320", "kind": "audio",
                 "label": "MP3 · 320 kbps", "ext": "mp3",
                 "bitrate_kbps": 320, "filesize": 2_400_000, "recommended": True}
            ],
        }

    app.state.resolver = fake_resolver
    return TestClient(app)


def test_health(tmp_path):
    with make_client(tmp_path) as client:
        response = client.get("/health")
        assert response.status_code == 200
        assert response.json()["status"] == "ok"
        assert response.headers["x-content-type-options"] == "nosniff"


def test_invalid_urls_rejected(tmp_path):
    with make_client(tmp_path) as client:
        for url in (
            "https://evil.example.com/watch?v=1",      # not allowlisted
            "javascript:alert(1)",                      # bad scheme
            "https://user:pass@www.youtube.com/watch?v=1",  # credentials
            "https://www.youtube.com:8443/watch?v=1",   # odd port
            "https://127.0.0.1/admin",                  # private IP / SSRF
            "not a url",
        ):
            response = client.post("/api/resolve", json={"url": url})
            assert response.status_code == 422, url


def test_resolve_and_cache(tmp_path):
    with make_client(tmp_path) as client:
        payload = {"url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ"}
        first = client.post("/api/resolve", json=payload)
        assert first.status_code == 200
        assert first.json()["platform"] == "youtube"
        assert first.json()["cached"] is False
        second = client.post("/api/resolve", json=payload)
        assert second.json()["cached"] is True


def test_auth_flow_and_refresh_rotation(tmp_path):
    with make_client(tmp_path) as client:
        weak = client.post(
            "/api/auth/register",
            json={"email": "a@example.com", "password": "password123"},
        )
        assert weak.status_code == 422

        registered = client.post(
            "/api/auth/register",
            json={"email": "User@Example.com", "password": "Tr0ub4dor&3-horse"},
        )
        assert registered.status_code == 201
        tokens = registered.json()

        me = client.get(
            "/api/me", headers={"Authorization": f"Bearer {tokens['access_token']}"}
        )
        assert me.status_code == 200
        assert me.json()["email"] == "user@example.com"

        wrong = client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": "Wr0ng-Password!"},
        )
        assert wrong.status_code == 401

        login = client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": "Tr0ub4dor&3-horse"},
        )
        assert login.status_code == 200
        refresh_token = login.json()["refresh_token"]

        rotated = client.post("/api/auth/refresh", json={"refresh_token": refresh_token})
        assert rotated.status_code == 200
        assert rotated.json()["refresh_token"] != refresh_token

        # Reusing the old (rotated) token must fail and kill the family.
        reuse = client.post("/api/auth/refresh", json={"refresh_token": refresh_token})
        assert reuse.status_code == 401
        family_dead = client.post(
            "/api/auth/refresh",
            json={"refresh_token": rotated.json()["refresh_token"]},
        )
        assert family_dead.status_code == 401


def test_sql_injection_attempt_is_inert(tmp_path):
    with make_client(tmp_path) as client:
        response = client.post(
            "/api/auth/login",
            json={"email": "x@example.com' OR '1'='1", "password": "whatever123!"},
        )
        assert response.status_code in (401, 422)


def test_guest_resolve_rate_limit(tmp_path):
    with make_client(tmp_path, guest_resolve_per_min=2) as client:
        payload = {"url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ"}
        headers = {"X-Device-Id": "test-device-1234"}
        assert client.post("/api/resolve", json=payload, headers=headers).status_code == 200
        assert client.post("/api/resolve", json=payload, headers=headers).status_code == 200
        limited = client.post("/api/resolve", json=payload, headers=headers)
        assert limited.status_code == 429
        assert "retry-after" in limited.headers


def test_job_validation(tmp_path):
    with make_client(tmp_path) as client:
        bad_format = client.post(
            "/api/jobs",
            json={"url": "https://www.youtube.com/watch?v=x",
                  "format_id": "--exec=evil", "kind": "video"},
        )
        assert bad_format.status_code == 422
        mismatch = client.post(
            "/api/jobs",
            json={"url": "https://www.youtube.com/watch?v=x",
                  "format_id": "audio-mp3-320", "kind": "video"},
        )
        assert mismatch.status_code == 422


def test_job_ownership_and_error_hiding(tmp_path):
    with make_client(tmp_path) as client:
        owner = {"X-Device-Id": "owner-device-1234"}
        stranger = {"X-Device-Id": "stranger-device-99"}
        created = client.post(
            "/api/jobs",
            json={"url": "https://www.youtube.com/watch?v=x",
                  "format_id": "137", "kind": "video"},
            headers=owner,
        )
        assert created.status_code == 202
        job_id = created.json()["job_id"]
        # Owner can poll; a stranger cannot even confirm the job exists.
        assert client.get(f"/api/jobs/{job_id}", headers=owner).status_code == 200
        assert client.get(f"/api/jobs/{job_id}", headers=stranger).status_code == 404
        # Validation errors must not echo submitted values back.
        bad = client.post(
            "/api/auth/register",
            json={"email": "not-an-email", "password": "Sup3rSecretValue!"},
        )
        assert "Sup3rSecretValue" not in bad.text
        # Unknown fields are rejected.
        extra = client.post(
            "/api/resolve",
            json={"url": "https://www.youtube.com/watch?v=x", "admin": True},
        )
        assert extra.status_code == 422


def _register(client, email="user@example.com", device="Xiaomi Redmi Note 13"):
    response = client.post(
        "/api/auth/register",
        json={"email": email, "password": "Tr0ub4dor&3-horse",
              "device_name": device},
    )
    assert response.status_code == 201
    return response.json()


def test_login_history_sessions_and_revoke(tmp_path):
    with make_client(tmp_path) as client:
        first = _register(client)
        assert first["session_id"]
        # Failed then successful login from a second device.
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": "Wr0ng-Password!",
                  "device_name": "Samsung Galaxy A15"},
        ).status_code == 401
        second = client.post(
            "/api/auth/login",
            json={"email": "user@example.com",
                  "password": "Tr0ub4dor&3-horse",
                  "device_name": "Samsung Galaxy A15"},
        ).json()

        headers = {"Authorization": f"Bearer {second['access_token']}",
                   "X-Session-Id": second["session_id"]}
        sessions = client.get("/api/me/sessions", headers=headers)
        assert sessions.status_code == 200
        body = sessions.json()
        assert body["count"] == 2
        devices = {s["device_name"]: s for s in body["sessions"]}
        assert devices["Samsung Galaxy A15"]["current"] is True
        assert devices["Xiaomi Redmi Note 13"]["current"] is False
        assert devices["Xiaomi Redmi Note 13"]["ip"]
        assert devices["Xiaomi Redmi Note 13"]["created_at"] > 0
        assert devices["Xiaomi Redmi Note 13"]["last_used_at"] > 0

        history = client.get("/api/me/login-history", headers=headers).json()
        events = [e["event"] for e in history["events"]]
        assert events[:3] == ["login", "login_failed", "register"]
        assert history["events"][0]["device_name"] == "Samsung Galaxy A15"

        # Revoke the first device: its refresh token must stop working.
        first_session = devices["Xiaomi Redmi Note 13"]["session_id"]
        revoked = client.delete(
            f"/api/me/sessions/{first_session}", headers=headers
        )
        assert revoked.status_code == 200
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": first["refresh_token"]}
        ).status_code == 401
        remaining = client.get("/api/me/sessions", headers=headers).json()
        assert remaining["count"] == 1

        # A stranger cannot see or revoke sessions; unknown id 404s.
        assert client.get("/api/me/sessions").status_code == 401
        assert client.get("/api/me/login-history").status_code == 401
        assert client.delete(
            "/api/me/sessions/nope", headers=headers
        ).status_code == 404

        # Logout is audit-logged too.
        assert client.post(
            "/api/auth/logout", json={"refresh_token": second["refresh_token"]}
        ).status_code == 200
        events = [e["event"] for e in
                  client.get("/api/me/login-history", headers=headers)
                  .json()["events"]]
        assert "logout" in events


def test_refresh_reuse_is_audit_logged(tmp_path):
    with make_client(tmp_path) as client:
        tokens = _register(client, email="reuse@example.com")
        rotated = client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        )
        assert rotated.status_code == 200
        assert rotated.json()["session_id"] == tokens["session_id"]
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        ).status_code == 401
        headers = {"Authorization": f"Bearer {tokens['access_token']}"}
        events = [e["event"] for e in
                  client.get("/api/me/login-history", headers=headers)
                  .json()["events"]]
        assert "refresh_reuse" in events


def test_admin_disabled_without_token(tmp_path):
    with make_client(tmp_path) as client:
        assert client.get("/api/admin/overview").status_code == 404
        assert client.get(
            "/api/admin/overview", headers={"X-Admin-Token": "anything"}
        ).status_code == 404
        assert client.get("/api/admin/login-events").status_code == 404


def test_admin_overview_and_login_events(tmp_path):
    with make_client(tmp_path, admin_token="test-admin-token-123456") as client:
        _register(client, email="one@example.com", device="Pixel 8")
        _register(client, email="two@example.com", device="iPhone 15")
        client.post(
            "/api/auth/login",
            json={"email": "one@example.com", "password": "Wr0ng-Password!"},
        )
        # Wrong / missing token is rejected.
        assert client.get("/api/admin/overview").status_code == 401
        assert client.get(
            "/api/admin/overview", headers={"X-Admin-Token": "wrong"}
        ).status_code == 401
        assert client.get(
            "/api/admin/login-events", headers={"X-Admin-Token": "wrong"}
        ).status_code == 401

        headers = {"X-Admin-Token": "test-admin-token-123456"}
        overview = client.get("/api/admin/overview", headers=headers)
        assert overview.status_code == 200
        body = overview.json()
        assert body["total_users"] == 2
        assert body["active_sessions"] == 2
        assert body["active_devices"] == 2
        assert body["logins_last_24h"] == 2
        recent = body["recent_logins"]
        assert recent[0]["event"] == "login_failed"
        assert recent[0]["email"] == "one@example.com"
        assert {r["device_name"] for r in recent} >= {"Pixel 8", "iPhone 15"}

        events = client.get(
            "/api/admin/login-events?limit=2", headers=headers
        ).json()["events"]
        assert len(events) == 2
