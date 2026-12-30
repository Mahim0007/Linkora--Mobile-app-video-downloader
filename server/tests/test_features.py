"""Feature tests: password reset, email verification, change/delete
account, crash reports, search, playlist resolve, Google login, push
tokens, admin dashboard page.

Run:  pip install fastapi httpx pytest && python -m pytest tests/ -q
External services (yt-dlp, Google, SMTP) are stubbed via app.state.
"""
import asyncio
import json
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.dirname(__file__))

from app import ytdlp_service  # noqa: E402
from test_smoke import make_client  # noqa: E402

PASSWORD = "Tr0ub4dor&3-horse"
NEW_PASSWORD = "Correct-Horse9!Battery"


def _register(client, email="user@example.com"):
    response = client.post(
        "/api/auth/register", json={"email": email, "password": PASSWORD}
    )
    assert response.status_code == 201
    return response.json()


def _auth(tokens):
    return {"Authorization": f"Bearer {tokens['access_token']}"}


# --------------------------------------------------------------------------
# Forgot / reset password
# --------------------------------------------------------------------------
def test_forgot_and_reset_password_flow(tmp_path):
    with make_client(tmp_path) as client:
        tokens = _register(client)
        sent = []
        client.app.state.send_password_reset_email = (
            lambda settings, email, token: sent.append((email, token)) or True
        )

        # Unknown email: same generic 200, no token, no email sent.
        unknown = client.post(
            "/api/auth/forgot-password", json={"email": "ghost@example.com"}
        )
        assert unknown.status_code == 200
        assert unknown.json()["dev_reset_token"] is None
        assert sent == []

        # Malformed email is also generic (no enumeration signal).
        bad = client.post("/api/auth/forgot-password", json={"email": "nope"})
        assert bad.status_code == 200

        forgot = client.post(
            "/api/auth/forgot-password", json={"email": "user@example.com"}
        )
        assert forgot.status_code == 200
        reset_token = forgot.json()["dev_reset_token"]
        assert reset_token
        assert sent == [("user@example.com", reset_token)]

        # Weak password is rejected and does not burn the token.
        weak = client.post(
            "/api/auth/reset-password",
            json={"token": reset_token, "new_password": "password123"},
        )
        assert weak.status_code == 422

        reset = client.post(
            "/api/auth/reset-password",
            json={"token": reset_token, "new_password": NEW_PASSWORD},
        )
        assert reset.status_code == 200
        assert reset.json()["status"] == "password_reset"

        # Token is single-use.
        reuse = client.post(
            "/api/auth/reset-password",
            json={"token": reset_token, "new_password": NEW_PASSWORD},
        )
        assert reuse.status_code == 400

        # All old sessions are revoked; old password dead, new one works.
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        ).status_code == 401
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": PASSWORD},
        ).status_code == 401
        login = client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": NEW_PASSWORD},
        )
        assert login.status_code == 200
        events = [e["event"] for e in client.get(
            "/api/me/login-history", headers=_auth(login.json())
        ).json()["events"]]
        assert "password_reset" in events


def test_forgot_password_never_returns_token_in_production(tmp_path):
    with make_client(tmp_path, env="production") as client:
        registered = _register(client)
        assert "dev_email_verification_token" not in registered
        forgot = client.post(
            "/api/auth/forgot-password", json={"email": "user@example.com"}
        )
        assert forgot.status_code == 200
        assert "dev_reset_token" not in forgot.json()


def test_forgot_password_rate_limited(tmp_path):
    with make_client(tmp_path) as client:
        _register(client)
        for _ in range(3):
            assert client.post(
                "/api/auth/forgot-password",
                json={"email": "user@example.com"},
            ).status_code == 200
        limited = client.post(
            "/api/auth/forgot-password", json={"email": "user@example.com"}
        )
        assert limited.status_code == 429


# --------------------------------------------------------------------------
# Email verification
# --------------------------------------------------------------------------
def test_email_verification_flow(tmp_path):
    with make_client(tmp_path) as client:
        sent = []
        client.app.state.send_verification_email = (
            lambda settings, email, token: sent.append((email, token)) or True
        )
        tokens = _register(client)
        assert tokens["email_verified"] is False
        assert sent and sent[0][0] == "user@example.com"
        verify_token = tokens["dev_email_verification_token"]
        assert sent[0][1] == verify_token

        me = client.get("/api/me", headers=_auth(tokens))
        assert me.json()["email_verified"] is False

        # Login is not blocked while unverified.
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": PASSWORD},
        ).status_code == 200

        bad = client.post(
            "/api/auth/verify-email", json={"token": "not-a-real-token-123"}
        )
        assert bad.status_code == 400

        verified = client.post(
            "/api/auth/verify-email", json={"token": verify_token}
        )
        assert verified.status_code == 200
        assert verified.json()["email_verified"] is True
        me = client.get("/api/me", headers=_auth(tokens))
        assert me.json()["email_verified"] is True

        # Single-use.
        assert client.post(
            "/api/auth/verify-email", json={"token": verify_token}
        ).status_code == 400

        # Resend after verifying is a no-op that reports the state.
        resent = client.post(
            "/api/auth/resend-verification", headers=_auth(tokens)
        )
        assert resent.status_code == 200
        assert resent.json()["email_verified"] is True


# --------------------------------------------------------------------------
# Change password / delete account
# --------------------------------------------------------------------------
def test_change_password_keeps_current_session(tmp_path):
    with make_client(tmp_path) as client:
        first = _register(client)
        second = client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": PASSWORD},
        ).json()
        headers = {**_auth(second), "X-Session-Id": second["session_id"]}

        wrong = client.post(
            "/api/auth/change-password",
            json={"current_password": "Wr0ng-Password!",
                  "new_password": NEW_PASSWORD},
            headers=headers,
        )
        assert wrong.status_code == 401
        assert client.post(
            "/api/auth/change-password",
            json={"current_password": PASSWORD, "new_password": "weak"},
            headers=headers,
        ).status_code == 422

        changed = client.post(
            "/api/auth/change-password",
            json={"current_password": PASSWORD, "new_password": NEW_PASSWORD},
            headers=headers,
        )
        assert changed.status_code == 200
        assert changed.json()["kept_current_session"] is True

        # Other device revoked, current device still refreshes.
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": first["refresh_token"]}
        ).status_code == 401
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": second["refresh_token"]}
        ).status_code == 200
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": NEW_PASSWORD},
        ).status_code == 200


def test_delete_account(tmp_path):
    with make_client(tmp_path) as client:
        tokens = _register(client)
        assert client.request(
            "DELETE", "/api/me", json={"password": "Wr0ng-Password!"},
            headers=_auth(tokens),
        ).status_code == 401
        deleted = client.request(
            "DELETE", "/api/me", json={"password": PASSWORD},
            headers=_auth(tokens),
        )
        assert deleted.status_code == 200
        assert deleted.json()["status"] == "deleted"
        assert client.get("/api/me", headers=_auth(tokens)).status_code == 401
        assert client.post(
            "/api/auth/login",
            json={"email": "user@example.com", "password": PASSWORD},
        ).status_code == 401
        assert client.post(
            "/api/auth/refresh", json={"refresh_token": tokens["refresh_token"]}
        ).status_code == 401


# --------------------------------------------------------------------------
# Crash reports + admin
# --------------------------------------------------------------------------
def test_crash_report_and_admin_list(tmp_path):
    with make_client(tmp_path, admin_token="test-admin-token-123456") as client:
        tokens = _register(client)
        guest = client.post(
            "/api/crash-reports",
            json={"app_version": "1.0.1", "android_version": "13",
                  "device_model": "Redmi Note 13",
                  "stack_trace": "java.lang.NullPointerException\n at Main.kt:1",
                  "message": "boom"},
        )
        assert guest.status_code == 201
        assert guest.json()["status"] == "received"
        signed = client.post(
            "/api/crash-reports",
            json={"app_version": "1.0.1", "stack_trace": "trace"},
            headers=_auth(tokens),
        )
        assert signed.status_code == 201

        # Oversized stack trace is rejected.
        huge = client.post(
            "/api/crash-reports",
            json={"app_version": "1.0.1", "stack_trace": "x" * 17000},
        )
        assert huge.status_code == 422

        assert client.get("/api/admin/crash-reports").status_code == 401
        listed = client.get(
            "/api/admin/crash-reports",
            headers={"X-Admin-Token": "test-admin-token-123456"},
        )
        assert listed.status_code == 200
        reports = listed.json()["crash_reports"]
        assert len(reports) == 2
        assert reports[0]["user_id"] is not None  # signed-in report first
        assert reports[1]["user_id"] is None
        assert reports[1]["device_model"] == "Redmi Note 13"

        overview = client.get(
            "/api/admin/overview",
            headers={"X-Admin-Token": "test-admin-token-123456"},
        ).json()
        assert overview["total_crash_reports"] == 2


def test_admin_crash_reports_disabled_without_token(tmp_path):
    with make_client(tmp_path) as client:
        assert client.get("/api/admin/crash-reports").status_code == 404


def test_admin_dashboard_page(tmp_path):
    with make_client(tmp_path) as client:
        page = client.get("/admin")
        assert page.status_code == 200
        assert "text/html" in page.headers["content-type"]
        assert "sessionStorage" in page.text
        assert "/api/admin/crash-reports" in page.text
        # No external assets.
        assert 'src="http' not in page.text
        assert 'href="http' not in page.text


# --------------------------------------------------------------------------
# Search
# --------------------------------------------------------------------------
def test_search_stub_and_cache(tmp_path):
    with make_client(tmp_path) as client:
        calls = []

        async def fake_search(query, limit, timeout):
            calls.append((query, limit))
            return {"query": query, "count": 1, "items": [{
                "title": "Song", "url": "https://www.youtube.com/watch?v=x",
                "duration_seconds": 180, "thumbnail": None,
                "uploader": "Singer"}]}

        client.app.state.searcher = fake_search
        first = client.post("/api/search", json={"query": "lofi beats"})
        assert first.status_code == 200
        body = first.json()
        assert body["cached"] is False
        assert body["items"][0]["title"] == "Song"
        second = client.post("/api/search", json={"query": "lofi beats"})
        assert second.json()["cached"] is True
        assert calls == [("lofi beats", 10)]

        assert client.post(
            "/api/search", json={"query": "x", "limit": 21}
        ).status_code == 422
        assert client.post(
            "/api/search", json={"query": "   "}
        ).status_code == 422


def test_search_rate_limit_guest(tmp_path):
    with make_client(tmp_path, guest_search_per_min=2) as client:
        async def fake_search(query, limit, timeout):
            return {"query": query, "count": 0, "items": []}

        client.app.state.searcher = fake_search
        headers = {"X-Device-Id": "search-device-1234"}
        for query in ("a", "b"):
            assert client.post(
                "/api/search", json={"query": query}, headers=headers
            ).status_code == 200
        assert client.post(
            "/api/search", json={"query": "c"}, headers=headers
        ).status_code == 429


# --------------------------------------------------------------------------
# Playlist resolve
# --------------------------------------------------------------------------
def test_playlist_resolve_guest_and_user_caps(tmp_path):
    with make_client(tmp_path) as client:
        seen_caps = []

        async def fake_resolver(url, platform, timeout, playlist_limit=50):
            seen_caps.append(playlist_limit)
            return {"type": "playlist", "platform": platform,
                    "title": "Mix", "uploader": None, "count": 1,
                    "items": [{"title": "One",
                               "url": "https://www.youtube.com/watch?v=1",
                               "duration_seconds": 60, "thumbnail": None,
                               "uploader": None}]}

        client.app.state.resolver = fake_resolver
        payload = {"url": "https://www.youtube.com/playlist?list=PLabc"}
        guest = client.post("/api/resolve", json=payload)
        assert guest.status_code == 200
        assert guest.json()["type"] == "playlist"
        assert guest.json()["items"][0]["title"] == "One"

        tokens = _register(client)
        user = client.post("/api/resolve", json=payload, headers=_auth(tokens))
        assert user.status_code == 200
        assert seen_caps == [20, 50]


def test_ytdlp_playlist_and_search_shaping(monkeypatch):
    captured = {}

    async def fake_run(args, timeout):
        captured["args"] = args
        info = {"title": "PL", "entries": [
            {"id": f"v{i}", "title": f"Video {i}", "duration": 61,
             "thumbnails": [{"url": "https://img.example/t.jpg"}],
             "uploader": "Up"} for i in range(60)]}
        return 0, json.dumps(info).encode(), b""

    monkeypatch.setattr(ytdlp_service, "_run", fake_run)
    playlist = asyncio.run(ytdlp_service.resolve(
        "https://www.youtube.com/playlist?list=PLabc", "youtube", 10,
        playlist_limit=20))
    assert "--flat-playlist" in captured["args"]
    assert playlist["type"] == "playlist"
    assert playlist["count"] == 20
    assert playlist["items"][0]["url"] == "https://www.youtube.com/watch?v=v0"
    assert playlist["items"][0]["duration_seconds"] == 61
    assert playlist["items"][0]["thumbnail"] == "https://img.example/t.jpg"

    search = asyncio.run(ytdlp_service.search("lofi", 5, 10))
    assert captured["args"][-1] == "ytsearch5:lofi"
    assert search["count"] == 5


def test_is_playlist_url():
    assert ytdlp_service.is_playlist_url(
        "https://www.youtube.com/playlist?list=PLx")
    assert ytdlp_service.is_playlist_url(
        "https://www.youtube.com/watch?list=PLx")
    # Shared single video that happens to carry a list stays a video.
    assert not ytdlp_service.is_playlist_url(
        "https://www.youtube.com/watch?v=x&list=PLx")
    assert not ytdlp_service.is_playlist_url("https://youtu.be/x")


# --------------------------------------------------------------------------
# Google login
# --------------------------------------------------------------------------
def test_google_login_not_configured(tmp_path):
    with make_client(tmp_path) as client:
        response = client.post(
            "/api/auth/google", json={"id_token": "x" * 32}
        )
        assert response.status_code == 501


def test_google_login_create_link_and_reject(tmp_path):
    with make_client(tmp_path, google_client_id="test-client-id") as client:
        def fake_verify(id_token, client_id):
            assert client_id == "test-client-id"
            if id_token == "bad-token-value-123":
                raise ValueError("invalid")
            email = ("user@example.com" if id_token == "link-token-value-1"
                     else "googler@example.com")
            return {"email": email, "sub": f"sub-{email}",
                    "email_verified": True}

        client.app.state.google_verifier = fake_verify
        assert client.post(
            "/api/auth/google", json={"id_token": "bad-token-value-123"}
        ).status_code == 401

        created = client.post(
            "/api/auth/google",
            json={"id_token": "good-token-value-12",
                  "device_name": "Pixel 8"},
        )
        assert created.status_code == 200
        assert created.json()["email_verified"] is True
        me = client.get("/api/me", headers=_auth(created.json()))
        assert me.json()["email"] == "googler@example.com"
        assert me.json()["email_verified"] is True
        google_id = me.json()["id"]

        # Second Google login lands on the same account.
        again = client.post(
            "/api/auth/google", json={"id_token": "good-token-value-12"}
        )
        me2 = client.get("/api/me", headers=_auth(again.json()))
        assert me2.json()["id"] == google_id
        events = [e["event"] for e in client.get(
            "/api/me/login-history", headers=_auth(again.json())
        ).json()["events"]]
        assert events.count("google_login") == 2

        # Password login is impossible for the Google-only account.
        assert client.post(
            "/api/auth/login",
            json={"email": "googler@example.com", "password": PASSWORD},
        ).status_code == 401

        # Linking: existing password account with the same verified email.
        existing = _register(client)
        linked = client.post(
            "/api/auth/google", json={"id_token": "link-token-value-1"}
        )
        assert linked.status_code == 200
        me3 = client.get("/api/me", headers=_auth(linked.json()))
        assert me3.json()["id"] == client.get(
            "/api/me", headers=_auth(existing)).json()["id"]
        assert me3.json()["email_verified"] is True


# --------------------------------------------------------------------------
# Push tokens
# --------------------------------------------------------------------------
def test_push_token_register_and_unregister(tmp_path):
    with make_client(tmp_path) as client:
        assert client.post(
            "/api/me/push-token",
            json={"token": "fcm-token-1234567890", "platform": "android"},
        ).status_code == 401
        tokens = _register(client)
        registered = client.post(
            "/api/me/push-token",
            json={"token": "fcm-token-1234567890", "platform": "android"},
            headers=_auth(tokens),
        )
        assert registered.status_code == 200
        assert registered.json()["status"] == "registered"
        # Re-registering the same token is idempotent.
        assert client.post(
            "/api/me/push-token",
            json={"token": "fcm-token-1234567890", "platform": "android"},
            headers=_auth(tokens),
        ).status_code == 200
        assert client.post(
            "/api/me/push-token",
            json={"token": "fcm-token-1234567890", "platform": "windows"},
            headers=_auth(tokens),
        ).status_code == 422

        removed = client.request(
            "DELETE", "/api/me/push-token",
            json={"token": "fcm-token-1234567890"}, headers=_auth(tokens),
        )
        assert removed.status_code == 200
        assert removed.json()["status"] == "unregistered"
        # Idempotent delete.
        assert client.request(
            "DELETE", "/api/me/push-token",
            json={"token": "fcm-token-1234567890"}, headers=_auth(tokens),
        ).status_code == 200
        # Query-param form also works for clients that cannot send a
        # DELETE body.
        client.post(
            "/api/me/push-token",
            json={"token": "fcm-token-1234567890", "platform": "android"},
            headers=_auth(tokens),
        )
        assert client.request(
            "DELETE", "/api/me/push-token?token=fcm-token-1234567890",
            headers=_auth(tokens),
        ).status_code == 200
