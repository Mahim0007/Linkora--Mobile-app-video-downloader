"""Google Sign-In ID-token verification via Google's tokeninfo endpoint.

Stdlib only (urllib). The Android app obtains an ID token with the OAuth
*web* client id (GOOGLE_CLIENT_ID) and posts it to /api/auth/google; we ask
Google to validate the signature/expiry and then check the audience is our
client id and the email is verified before trusting any claim.

Stub-able for tests: main.py calls this through ``app.state.google_verifier``.
"""
from __future__ import annotations

import json
import urllib.parse
import urllib.request

_TOKENINFO_URL = "https://oauth2.googleapis.com/tokeninfo"
_ISSUERS = {"accounts.google.com", "https://accounts.google.com"}


class GoogleAuthError(ValueError):
    """Any verification failure; callers return one generic 401."""


def verify_google_id_token(id_token: str, client_id: str, timeout: int = 10) -> dict:
    """Return {email, sub, email_verified} or raise GoogleAuthError."""
    if not client_id:
        raise GoogleAuthError("Google sign-in is not configured.")
    query = urllib.parse.urlencode({"id_token": id_token})
    request = urllib.request.Request(
        f"{_TOKENINFO_URL}?{query}", headers={"Accept": "application/json"}
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            claims = json.loads(response.read().decode("utf-8"))
    except Exception as exc:
        raise GoogleAuthError("Google sign-in failed.") from exc
    if not isinstance(claims, dict):
        raise GoogleAuthError("Google sign-in failed.")
    if claims.get("aud") != client_id:
        raise GoogleAuthError("Google sign-in failed.")
    if claims.get("iss") not in _ISSUERS:
        raise GoogleAuthError("Google sign-in failed.")
    # tokeninfo already rejects expired tokens; double-check exp if present.
    try:
        import time

        if int(claims.get("exp", 0)) <= int(time.time()):
            raise GoogleAuthError("Google sign-in failed.")
    except (TypeError, ValueError) as exc:
        raise GoogleAuthError("Google sign-in failed.") from exc
    email = str(claims.get("email") or "").strip().lower()
    sub = str(claims.get("sub") or "").strip()
    verified = claims.get("email_verified") in (True, "true")
    if not email or "@" not in email or not sub or not verified:
        raise GoogleAuthError("Google sign-in failed.")
    return {"email": email, "sub": sub, "email_verified": True}
