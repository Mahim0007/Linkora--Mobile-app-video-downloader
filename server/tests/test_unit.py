"""Unit tests: pure-logic pieces of the Linkora server.

No network, no database, no yt-dlp: DNS is stubbed, hashing uses whatever
hasher is installed (argon2 if present, else PBKDF2).

Run:  pip install fastapi httpx pytest && python -m pytest tests/test_unit.py -q
"""
import ipaddress
import os
import socket
import sys
import tempfile
import time

_tmp = tempfile.mkdtemp(prefix="linkora-unit-")
os.environ.setdefault("LINKORA_SQLITE_PATH", os.path.join(_tmp, "import.db"))
os.environ.setdefault("LINKORA_DOWNLOAD_DIR", os.path.join(_tmp, "downloads"))

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import pytest  # noqa: E402

from app import security  # noqa: E402
from app.ratelimit import LoginGuard, TokenBucketLimiter  # noqa: E402
from app.security import (  # noqa: E402
    InvalidURL,
    create_access_token,
    create_file_token,
    hash_password,
    password_problem,
    platform_for_host,
    validate_url,
    verify_access_token,
    verify_file_token,
    verify_password,
)
from app.ytdlp_service import (  # noqa: E402
    _shape_metadata,
    _shape_playlist,
    _video_label,
    is_playlist_url,
    valid_format_id,
)

SECRET = "unit-test-secret-key-at-least-32-chars!!"


# --------------------------------------------------------------------------
# URL allowlist + SSRF validation (DNS stubbed)
# --------------------------------------------------------------------------
@pytest.fixture
def public_dns(monkeypatch):
    """Every hostname resolves to a public IP."""
    def fake_getaddrinfo(host, port, proto=0):
        return [(socket.AF_INET, socket.SOCK_STREAM, proto, "", ("142.250.72.14", port))]
    monkeypatch.setattr(security.socket, "getaddrinfo", fake_getaddrinfo)


@pytest.mark.parametrize("url,platform", [
    ("https://www.youtube.com/watch?v=abc", "youtube"),
    ("https://youtu.be/abc", "youtube"),
    ("https://m.youtube.com/watch?v=abc", "youtube"),
    ("https://www.instagram.com/reel/abc/", "instagram"),
    ("https://www.facebook.com/watch/?v=1", "facebook"),
    ("https://fb.watch/abc/", "facebook"),
    ("https://x.com/user/status/1", "x"),
    ("https://twitter.com/user/status/1", "x"),
    ("https://www.reddit.com/r/videos/comments/1", "reddit"),
    ("https://redd.it/abc", "reddit"),
    ("https://www.tiktok.com/@user/video/7679483952507276558", "tiktok"),
    ("https://vt.tiktok.com/ZSabc123/", "tiktok"),
    ("http://www.youtube.com/watch?v=abc", "youtube"),
    ("https://www.youtube.com:443/watch?v=abc", "youtube"),
])
def test_validate_url_accepts_supported_platforms(public_dns, url, platform):
    normalized, found = validate_url(url)
    assert found == platform
    assert normalized.startswith(("http://", "https://"))


def test_validate_url_strips_fragment(public_dns):
    normalized, _ = validate_url("https://www.youtube.com/watch?v=abc#t=30")
    assert "#" not in normalized


@pytest.mark.parametrize("url", [
    "",                                            # empty
    "not a url",                                   # no host
    "javascript:alert(1)",                         # bad scheme
    "ftp://www.youtube.com/file",                  # bad scheme
    "file:///etc/passwd",                          # bad scheme
    "https://evil.example.com/watch?v=1",          # not allowlisted
    "https://youtube.com.evil.com/watch?v=1",      # lookalike suffix
    "https://notyoutube.com/watch?v=1",            # lookalike prefix
    "https://user:pass@www.youtube.com/watch?v=1",  # embedded credentials
    "https://www.youtube.com:8443/watch?v=1",      # non-standard port
    "https://127.0.0.1/admin",                     # loopback IP
    "https://10.0.0.5/internal",                   # private IP
    "https://192.168.1.1/router",                  # private IP
    "https://169.254.169.254/latest/meta-data/",   # cloud metadata IP
    "https://[::1]/admin",                         # IPv6 loopback
    "https://www.youtube.com/" + "a" * 3000,       # too long
])
def test_validate_url_rejects_bad_urls(public_dns, url):
    with pytest.raises(InvalidURL):
        validate_url(url)


def test_validate_url_rejects_host_resolving_to_private_ip(monkeypatch):
    """SSRF: an allowlisted-looking name that resolves inside the LAN."""
    def fake_getaddrinfo(host, port, proto=0):
        return [(socket.AF_INET, socket.SOCK_STREAM, proto, "", ("192.168.0.10", port))]
    monkeypatch.setattr(security.socket, "getaddrinfo", fake_getaddrinfo)
    with pytest.raises(InvalidURL):
        validate_url("https://www.youtube.com/watch?v=abc")


def test_validate_url_rejects_unresolvable_host(monkeypatch):
    def fake_getaddrinfo(host, port, proto=0):
        raise socket.gaierror("nope")
    monkeypatch.setattr(security.socket, "getaddrinfo", fake_getaddrinfo)
    with pytest.raises(InvalidURL):
        validate_url("https://www.youtube.com/watch?v=abc")


@pytest.mark.parametrize("host,platform", [
    ("youtube.com", "youtube"),
    ("www.youtube.com", "youtube"),
    ("music.youtube.com", "youtube"),
    ("youtu.be", "youtube"),
    ("instagram.com", "instagram"),
    ("x.com", "x"),
    ("old.reddit.com", "reddit"),
    ("tiktok.com", "tiktok"),
    ("vm.tiktok.com", "tiktok"),
    ("youtube.com.", "youtube"),          # trailing dot
    ("WWW.YouTube.COM", "youtube"),       # case-insensitive
    ("evil-youtube.com", None),
    ("youtube.com.evil.com", None),
    ("example.com", None),
    ("", None),
])
def test_platform_for_host(host, platform):
    assert platform_for_host(host) == platform


@pytest.mark.parametrize("ip,blocked", [
    ("8.8.8.8", False),
    ("142.250.72.14", False),
    ("198.18.0.5", False),      # synthetic proxy answers stay allowed
    ("127.0.0.1", True),
    ("10.1.2.3", True),
    ("172.16.0.1", True),
    ("172.31.255.255", True),
    ("172.32.0.1", False),      # just outside RFC1918 /12
    ("192.168.1.1", True),
    ("169.254.169.254", True),  # metadata
    ("100.64.0.1", True),       # CGNAT
    ("224.0.0.1", True),        # multicast
    ("0.0.0.0", True),
    ("::1", True),
    ("fe80::1", True),
    ("fd00::1", True),
    ("2606:4700:4700::1111", False),
    ("::ffff:127.0.0.1", True),  # IPv4-mapped loopback
])
def test_blocked_address_ranges(ip, blocked):
    assert security._is_blocked_address(ipaddress.ip_address(ip)) is blocked


# --------------------------------------------------------------------------
# Password rules + hashing
# --------------------------------------------------------------------------
@pytest.mark.parametrize("password,email", [
    ("short1!", "a@example.com"),                    # too short
    ("password123", "a@example.com"),                # common
    ("linkora123", "a@example.com"),                 # common (app name)
    ("alllowercase1", "a@example.com"),              # <3 classes, short
    ("MahimRocks2026!", "mahim@example.com"),        # contains email name
    ("x" * 300, "a@example.com"),                    # too long
])
def test_password_problem_rejects_weak(password, email):
    assert password_problem(password, email) is not None


@pytest.mark.parametrize("password", [
    "Tr0ub4dor&3-horse",
    "correct horse battery staple",   # long passphrase, fewer classes
    "Dhaka!Rain#2026",
])
def test_password_problem_accepts_strong(password):
    assert password_problem(password, "user@example.com") is None


def test_password_hash_roundtrip():
    stored = hash_password("Tr0ub4dor&3-horse")
    assert stored != "Tr0ub4dor&3-horse"
    assert verify_password("Tr0ub4dor&3-horse", stored) is True
    assert verify_password("wrong-password", stored) is False


def test_password_hash_is_salted():
    assert hash_password("same-password-123!") != hash_password("same-password-123!")


@pytest.mark.parametrize("stored", ["", "garbage", "pbkdf2_sha256$bad", "$argon2broken"])
def test_verify_password_rejects_malformed_hash(stored):
    assert verify_password("whatever", stored) is False


# --------------------------------------------------------------------------
# JWT access tokens
# --------------------------------------------------------------------------
def test_jwt_roundtrip():
    token = create_access_token(SECRET, user_id=42, ttl=900)
    assert verify_access_token(SECRET, token) == 42


def test_jwt_rejects_wrong_secret():
    token = create_access_token(SECRET, user_id=42, ttl=900)
    assert verify_access_token("other-secret-key-at-least-32-chars!!", token) is None


def test_jwt_rejects_expired():
    token = create_access_token(SECRET, user_id=42, ttl=-10)
    assert verify_access_token(SECRET, token) is None


def test_jwt_rejects_tampered_payload():
    token = create_access_token(SECRET, user_id=42, ttl=900)
    head, payload, sig = token.split(".")
    forged = create_access_token(SECRET, user_id=1, ttl=900).split(".")[1]
    assert verify_access_token(SECRET, f"{head}.{forged}.{sig}") is None
    assert verify_access_token(SECRET, f"{head}.{payload}.{sig[:-2]}xx") is None


@pytest.mark.parametrize("token", ["", "abc", "a.b", "a.b.c.d", "..", "!!!.@@@.###"])
def test_jwt_rejects_garbage(token):
    assert verify_access_token(SECRET, token) is None


def test_jwt_unique_per_issue():
    assert create_access_token(SECRET, 1, 900) != create_access_token(SECRET, 1, 900)


# --------------------------------------------------------------------------
# Signed file tokens
# --------------------------------------------------------------------------
def test_file_token_roundtrip():
    token = create_file_token(SECRET, "job-123", ttl=600)
    assert verify_file_token(SECRET, "job-123", token) is True


def test_file_token_bound_to_job_and_secret():
    token = create_file_token(SECRET, "job-123", ttl=600)
    assert verify_file_token(SECRET, "job-999", token) is False
    assert verify_file_token("other-secret-key-at-least-32-chars!!", "job-123", token) is False


def test_file_token_expires():
    token = create_file_token(SECRET, "job-123", ttl=-1)
    assert verify_file_token(SECRET, "job-123", token) is False


@pytest.mark.parametrize("token", ["", "abc", "job-123.9999999999.deadbeef"])
def test_file_token_rejects_garbage(token):
    assert verify_file_token(SECRET, "job-123", token) is False


# --------------------------------------------------------------------------
# Rate limiter buckets + login guard
# --------------------------------------------------------------------------
def test_token_bucket_allows_capacity_then_blocks():
    limiter = TokenBucketLimiter()
    for _ in range(3):
        allowed, retry = limiter.allow("k", capacity=3, window_seconds=60)
        assert allowed and retry == 0.0
    allowed, retry = limiter.allow("k", capacity=3, window_seconds=60)
    assert not allowed
    assert 0 < retry <= 60


def test_token_bucket_keys_are_independent():
    limiter = TokenBucketLimiter()
    assert limiter.allow("a", 1, 60)[0]
    assert not limiter.allow("a", 1, 60)[0]
    assert limiter.allow("b", 1, 60)[0]


def test_token_bucket_refills_over_time(monkeypatch):
    limiter = TokenBucketLimiter()
    now = [1000.0]
    monkeypatch.setattr("app.ratelimit.time.monotonic", lambda: now[0])
    assert limiter.allow("k", capacity=2, window_seconds=60)[0]
    assert limiter.allow("k", capacity=2, window_seconds=60)[0]
    assert not limiter.allow("k", capacity=2, window_seconds=60)[0]
    now[0] += 30  # half the window -> one token back
    assert limiter.allow("k", capacity=2, window_seconds=60)[0]
    assert not limiter.allow("k", capacity=2, window_seconds=60)[0]


def test_login_guard_lockout_and_reset():
    import asyncio

    guard = LoginGuard()
    key = "user@example.com|1.2.3.4"
    assert guard.locked_for(key) == 0.0

    async def fail(n):
        # Patch out the progressive sleep: we test counting, not timing.
        for _ in range(n):
            await guard.register_failure(key)

    original_sleep = asyncio.sleep

    async def no_sleep(_):
        return None

    asyncio.sleep = no_sleep
    try:
        asyncio.run(fail(LoginGuard.MAX_FAILURES - 1))
        assert guard.locked_for(key) == 0.0
        asyncio.run(fail(1))
        assert guard.locked_for(key) > 0.0
    finally:
        asyncio.sleep = original_sleep

    guard.register_success(key)
    assert guard.locked_for(key) == 0.0


# --------------------------------------------------------------------------
# Format selection helpers (yt-dlp shaping, no subprocess)
# --------------------------------------------------------------------------
@pytest.mark.parametrize("format_id,ok", [
    ("137", True),
    ("audio-mp3-320", True),
    ("audio-mp3-128", True),
    ("audio-m4a-best", True),
    ("248+251", True),
    ("--exec=evil", False),       # flag injection
    ("-o/tmp/x", False),
    ("137; rm -rf /", False),     # shell metachars
    ("$(reboot)", False),
    ("", False),
    ("a" * 100, False),           # too long
])
def test_valid_format_id(format_id, ok):
    assert valid_format_id(format_id) is ok


@pytest.mark.parametrize("height,label", [
    (2160, "4K Ultra HD"), (1440, "2K QHD"), (1080, "Full HD"),
    (720, "HD"), (480, "SD"), (360, "Low data"), (999, "999p"),
])
def test_video_label(height, label):
    assert _video_label(height) == label


def _fmt(fid, height, ext="mp4", vcodec="avc1", acodec="none", size=1_000_000, tbr=1000):
    return {"format_id": fid, "height": height, "ext": ext, "vcodec": vcodec,
            "acodec": acodec, "filesize": size, "tbr": tbr, "width": height * 16 // 9}


def test_shape_metadata_picks_best_per_height_and_recommends_1080():
    info = {
        "title": "Song", "uploader": "Artist", "duration": 200,
        "thumbnail": "https://i.ytimg.com/x.jpg",
        "webpage_url": "https://www.youtube.com/watch?v=x",
        "formats": [
            _fmt("137", 1080, size=100_000_000),
            _fmt("248", 1080, ext="webm", size=90_000_000),   # loses to mp4
            _fmt("136", 720, size=50_000_000),
            _fmt("18", 360, acodec="mp4a", size=20_000_000),  # combined
            {"format_id": "140", "vcodec": "none", "acodec": "mp4a",
             "filesize": 3_000_000, "ext": "m4a"},              # audio-only
            {"format_id": "sb0", "vcodec": "none", "acodec": "none",
             "filesize": 1000},                                  # storyboard
        ],
    }
    shaped = _shape_metadata(info, "youtube")
    assert shaped["type"] == "video"
    heights = [f["height"] for f in shaped["video_formats"]]
    assert heights == [1080, 720, 360]  # sorted desc, storyboard dropped
    top = shaped["video_formats"][0]
    assert top["format_id"] == "137" and top["recommended"] is True
    # Video-only stream size includes the merged best-audio estimate.
    assert top["filesize"] == 103_000_000
    assert shaped["video_formats"][2]["has_audio"] is True

    audio = {a["format_id"]: a for a in shaped["audio_formats"]}
    assert audio["audio-mp3-320"]["filesize"] == 200 * 320 * 1000 // 8
    assert audio["audio-mp3-320"]["recommended"] is True
    assert audio["audio-m4a-best"]["filesize"] == 3_000_000


def test_shape_metadata_without_1080_recommends_middle():
    info = {"title": "Clip", "duration": 60, "formats": [
        _fmt("136", 720), _fmt("135", 480), _fmt("134", 360),
    ]}
    shaped = _shape_metadata(info, "youtube")
    recommended = [f for f in shaped["video_formats"] if f["recommended"]]
    assert len(recommended) == 1


def test_shape_metadata_no_formats():
    shaped = _shape_metadata({"title": "Live", "duration": None, "formats": []}, "x")
    assert shaped["video_formats"] == []
    assert shaped["audio_formats"][0]["filesize"] is None  # unknown duration


@pytest.mark.parametrize("url,is_playlist", [
    ("https://www.youtube.com/playlist?list=PLabc", True),
    ("https://www.youtube.com/watch?v=x&list=PLabc", False),  # shared video
    ("https://www.youtube.com/watch?v=x", False),
    ("https://soundcloud.com/user/sets/mix", False),
])
def test_is_playlist_url(url, is_playlist):
    assert is_playlist_url(url) is is_playlist


def test_shape_playlist_caps_and_skips_junk():
    entries = [
        {"id": f"v{i}", "title": f"Video {i}", "duration": 60,
         "webpage_url": f"https://www.youtube.com/watch?v=v{i}"}
        for i in range(10)
    ] + [{"id": None, "title": None}, "not-a-dict"]
    info = {"title": "My Playlist", "entries": entries}
    shaped = _shape_playlist(info, "youtube", limit=5)
    assert shaped["type"] == "playlist"
    assert len(shaped["items"]) == 5
    assert shaped["items"][0]["url"].endswith("v0")
