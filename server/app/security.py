"""Security primitives: passwords, JWT, signed file tokens, URL/SSRF checks.

Only the standard library is required. If argon2-cffi is installed it is used
for password hashing (preferred); otherwise PBKDF2-HMAC-SHA256 with 600k
iterations (OWASP recommendation) is used. Both formats verify transparently.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import ipaddress
import json
import re
import secrets
import socket
import time
from urllib.parse import urlsplit, urlunsplit

try:  # optional, preferred password hasher
    from argon2 import PasswordHasher
    from argon2.exceptions import VerifyMismatchError

    _argon2 = PasswordHasher()  # Argon2id with library defaults
except Exception:  # pragma: no cover - depends on environment
    _argon2 = None
    VerifyMismatchError = Exception  # type: ignore


# --------------------------------------------------------------------------
# Passwords
# --------------------------------------------------------------------------
_COMMON_PASSWORDS = {
    "password", "password1", "password123", "12345678", "123456789", "1234567890",
    "qwerty123", "letmein123", "iloveyou", "admin123", "welcome123", "football",
    "baseball", "dragon123", "monkey123", "sunshine", "princess", "superman",
    "trustno1", "starwars", "whatever", "freedom1", "killer123", "charlie1",
    "aa123456", "donald123", "login123", "passw0rd", "shadow123", "master123",
    "michael1", "jennifer", "computer", "internet", "samsung1", "bangladesh",
    "dhaka123", "linkora123",
}


def password_problem(password: str, email: str = "") -> str | None:
    """Return a human-readable rejection reason, or None if acceptable."""
    if len(password) < 10:
        return "Password must be at least 10 characters long."
    if len(password) > 256:
        return "Password is too long."
    lowered = password.lower()
    if lowered in _COMMON_PASSWORDS:
        return "That password is too common. Choose a less predictable one."
    local = email.split("@", 1)[0].lower()
    if local and len(local) >= 4 and local in lowered:
        return "Password must not contain your email name."
    classes = sum(
        bool(re.search(pattern, password))
        for pattern in (r"[a-z]", r"[A-Z]", r"\d", r"[^A-Za-z0-9]")
    )
    # Long passphrases are fine with fewer character classes.
    if classes < 3 and len(password) < 16:
        return "Use a mix of letters, numbers and symbols, or a longer passphrase."
    return None


_PBKDF2_ITERATIONS = 600_000


def hash_password(password: str) -> str:
    if _argon2 is not None:
        return _argon2.hash(password)
    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, _PBKDF2_ITERATIONS)
    return "pbkdf2_sha256${}${}${}".format(
        _PBKDF2_ITERATIONS,
        base64.b64encode(salt).decode(),
        base64.b64encode(digest).decode(),
    )


def verify_password(password: str, stored: str) -> bool:
    try:
        if stored.startswith("$argon2"):
            if _argon2 is None:
                return False
            try:
                return _argon2.verify(stored, password)
            except VerifyMismatchError:
                return False
        if stored.startswith("pbkdf2_sha256$"):
            _, iterations, salt_b64, digest_b64 = stored.split("$", 3)
            digest = hashlib.pbkdf2_hmac(
                "sha256", password.encode(), base64.b64decode(salt_b64), int(iterations)
            )
            return hmac.compare_digest(digest, base64.b64decode(digest_b64))
    except Exception:
        return False
    return False


# A real hash of a throwaway password, verified against when the account does
# not exist, so login timing does not reveal which emails are registered.
DUMMY_PASSWORD_HASH = hash_password(secrets.token_urlsafe(24))


# --------------------------------------------------------------------------
# JWT (HS256, stdlib) for short-lived access tokens
# --------------------------------------------------------------------------
def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def _b64url_decode(data: str) -> bytes:
    return base64.urlsafe_b64decode(data + "=" * (-len(data) % 4))


def create_access_token(secret: str, user_id: int, ttl: int) -> str:
    now = int(time.time())
    header = {"alg": "HS256", "typ": "JWT"}
    payload = {
        "sub": str(user_id),
        "iss": "linkora",
        "aud": "linkora-app",
        "typ": "access",
        "iat": now,
        "exp": now + ttl,
        "jti": secrets.token_urlsafe(12),
    }
    signing_input = f"{_b64url(json.dumps(header).encode())}.{_b64url(json.dumps(payload).encode())}"
    signature = hmac.new(secret.encode(), signing_input.encode(), hashlib.sha256).digest()
    return f"{signing_input}.{_b64url(signature)}"


def verify_access_token(secret: str, token: str) -> int | None:
    """Return the user id, or None for any invalid/expired token."""
    try:
        header_b64, payload_b64, signature_b64 = token.split(".")
        signing_input = f"{header_b64}.{payload_b64}"
        expected = hmac.new(secret.encode(), signing_input.encode(), hashlib.sha256).digest()
        if not hmac.compare_digest(expected, _b64url_decode(signature_b64)):
            return None
        header = json.loads(_b64url_decode(header_b64))
        if header.get("alg") != "HS256":  # never honour attacker-chosen alg
            return None
        payload = json.loads(_b64url_decode(payload_b64))
        if payload.get("iss") != "linkora" or payload.get("aud") != "linkora-app":
            return None
        if payload.get("typ") != "access" or int(payload.get("exp", 0)) <= int(time.time()):
            return None
        return int(payload["sub"])
    except Exception:
        return None


# --------------------------------------------------------------------------
# Signed, short-lived download-file tokens
# --------------------------------------------------------------------------
def create_file_token(secret: str, job_id: str, ttl: int) -> str:
    expires = int(time.time()) + ttl
    body = f"{job_id}.{expires}"
    signature = hmac.new(secret.encode(), f"file:{body}".encode(), hashlib.sha256).hexdigest()
    return f"{body}.{signature}"


def verify_file_token(secret: str, job_id: str, token: str) -> bool:
    try:
        token_job, expires_s, signature = token.rsplit(".", 2)
        if token_job != job_id or int(expires_s) <= int(time.time()):
            return False
        expected = hmac.new(
            secret.encode(), f"file:{job_id}.{expires_s}".encode(), hashlib.sha256
        ).hexdigest()
        return hmac.compare_digest(expected, signature)
    except Exception:
        return False


def sha256_hex(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


# --------------------------------------------------------------------------
# URL validation: platform allowlist + SSRF protection
# --------------------------------------------------------------------------
ALLOWED_DOMAINS = {
    "youtube": ("youtube.com", "youtu.be", "youtube-nocookie.com"),
    "facebook": ("facebook.com", "fb.watch", "fb.com"),
    "instagram": ("instagram.com",),
    "x": ("x.com", "twitter.com"),
    "reddit": ("reddit.com", "redd.it"),
    "tiktok": ("tiktok.com",),
}
_ALL_DOMAINS = tuple(d for domains in ALLOWED_DOMAINS.values() for d in domains)


class InvalidURL(ValueError):
    pass


def platform_for_host(host: str) -> str | None:
    host = host.lower().rstrip(".")
    for platform, domains in ALLOWED_DOMAINS.items():
        for domain in domains:
            if host == domain or host.endswith("." + domain):
                return platform
    return None


def validate_url(raw_url: str) -> tuple[str, str]:
    """Validate a user-supplied URL. Returns (normalized_url, platform).

    Rejects non-http(s) schemes, embedded credentials, non-standard ports,
    hosts outside the six-platform allowlist, and hostnames that resolve to
    private/loopback/link-local/reserved addresses (SSRF guard).

    Note: yt-dlp performs its own fetching and follows redirects, so a DNS
    rebinding race cannot be fully closed here. Defence in depth: run the
    worker with egress firewall rules that block RFC1918/metadata ranges
    (see README deployment notes).
    """
    if not raw_url or len(raw_url) > 2048:
        raise InvalidURL("URL is empty or too long.")
    parts = urlsplit(raw_url.strip())
    if parts.scheme not in ("http", "https"):
        raise InvalidURL("Only http/https links are supported.")
    if parts.username or parts.password:
        raise InvalidURL("Links with embedded credentials are not allowed.")
    host = (parts.hostname or "").lower()
    if not host:
        raise InvalidURL("URL has no host.")
    try:
        port = parts.port
    except ValueError:
        raise InvalidURL("URL has an invalid port.") from None
    if port not in (None, 80, 443):
        raise InvalidURL("Non-standard ports are not allowed.")

    platform = platform_for_host(host)
    if platform is None:
        raise InvalidURL(
            "Unsupported link. Paste a YouTube, Facebook, Instagram, X, Reddit, or TikTok link."
        )

    _assert_public_host(host)
    normalized = urlunsplit((parts.scheme, parts.netloc.lower(), parts.path, parts.query, ""))
    return normalized, platform


def _assert_public_host(host: str) -> None:
    # Literal IP hosts are checked directly; names are resolved and every
    # answer must be a public address.
    try:
        addresses = [ipaddress.ip_address(host)]
    except ValueError:
        try:
            infos = socket.getaddrinfo(host, 443, proto=socket.IPPROTO_TCP)
        except socket.gaierror:
            raise InvalidURL("Could not resolve that link's host.") from None
        addresses = []
        for info in infos:
            try:
                addresses.append(ipaddress.ip_address(info[4][0]))
            except ValueError:
                continue
    if not addresses:
        raise InvalidURL("Could not resolve that link's host.")
    for address in addresses:
        if _is_blocked_address(address):
            raise InvalidURL("That link points to a non-public address.")


# Explicit blocklist rather than ipaddress.is_private, which also flags
# ranges like 198.18.0.0/15 that some resolvers/proxies legitimately return
# as synthetic answers for public hosts.
_BLOCKED_NETWORKS = [
    ipaddress.ip_network(cidr)
    for cidr in (
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
        "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/29", "192.168.0.0/16",
        "224.0.0.0/4", "240.0.0.0/4",
        "::/128", "::1/128", "64:ff9b::/96", "fc00::/7", "fe80::/10",
        "ff00::/8",
    )
]


def _is_blocked_address(address: ipaddress.IPv4Address | ipaddress.IPv6Address) -> bool:
    if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped:
        address = address.ipv4_mapped
    return any(
        address.version == network.version and address in network
        for network in _BLOCKED_NETWORKS
    )
