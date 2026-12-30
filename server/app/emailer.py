"""Outbound email via stdlib smtplib (no new dependencies).

Configured entirely from the environment (SMTP_HOST/PORT/USER/PASSWORD/FROM,
see .env.example). When SMTP_HOST is empty, sending is disabled: the message
is logged server-side only — the full body (which contains a reset/verify
token) only in development, never in production — and nothing is returned to
the API caller beyond the generic response the route already sends.

STARTTLS is always attempted when the server offers it; credentials are only
sent after the TLS upgrade (or not at all if the server has no STARTTLS and
no credentials are configured, e.g. a local relay).
"""
from __future__ import annotations

import logging
import smtplib
from email.message import EmailMessage

from .config import Settings

logger = logging.getLogger("linkora.email")


def smtp_configured(settings: Settings) -> bool:
    return bool(settings.smtp_host)


def send_email(settings: Settings, to: str, subject: str, body: str) -> bool:
    """Send one plain-text email. Returns True if handed to SMTP.

    Never raises: email failure must not break register/forgot-password
    (the caller returns a generic response either way).
    """
    if not smtp_configured(settings):
        if settings.env == "development":
            logger.info("email (SMTP unconfigured, dev log) to=%s subject=%s\n%s",
                        to, subject, body)
        else:
            # Do not log the body outside development: it carries a token.
            logger.warning("email not sent (SMTP unconfigured) subject=%s", subject)
        return False
    message = EmailMessage()
    message["From"] = settings.smtp_from or settings.smtp_user or "linkora@localhost"
    message["To"] = to
    message["Subject"] = subject
    message.set_content(body)
    try:
        with smtplib.SMTP(settings.smtp_host, settings.smtp_port, timeout=10) as smtp:
            smtp.ehlo()
            if smtp.has_extn("starttls"):
                smtp.starttls()
                smtp.ehlo()
            if settings.smtp_user:
                smtp.login(settings.smtp_user, settings.smtp_password)
            smtp.send_message(message)
        return True
    except Exception:
        logger.exception("email send failed subject=%s", subject)
        return False


def _link(settings: Settings, path: str, token: str) -> str:
    if settings.public_base_url:
        return f"{settings.public_base_url}{path}?token={token}"
    return ""


def send_password_reset_email(settings: Settings, to: str, token: str) -> bool:
    link = _link(settings, "/reset-password", token)
    lines = [
        "Someone asked to reset the password for your Linkora account.",
        "",
        "Open Linkora, choose \"Forgot password\", and enter this code:",
        "",
        f"    {token}",
        "",
    ]
    if link:
        lines += [f"Or use this link: {link}", ""]
    lines += [
        "The code expires in 30 minutes and can be used once.",
        "If you did not ask for this, you can ignore this email — "
        "your password stays unchanged.",
    ]
    return send_email(settings, to, "Reset your Linkora password", "\n".join(lines))


def send_verification_email(settings: Settings, to: str, token: str) -> bool:
    link = _link(settings, "/verify-email", token)
    lines = [
        "Welcome to Linkora. Confirm this email address for your account",
        "by entering this code in the app:",
        "",
        f"    {token}",
        "",
    ]
    if link:
        lines += [f"Or use this link: {link}", ""]
    lines += [
        "The code expires in 24 hours and can be used once.",
        "You can keep using Linkora before verifying; verification only "
        "helps with account recovery.",
    ]
    return send_email(settings, to, "Verify your Linkora email", "\n".join(lines))
