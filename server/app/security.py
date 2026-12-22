"""Password hashing, device tokens, signed session cookies and CSRF helpers."""

from __future__ import annotations

import hashlib
import hmac
import secrets
from datetime import datetime, timezone

from argon2 import PasswordHasher
from argon2.exceptions import VerifyMismatchError
from itsdangerous import BadSignature, SignatureExpired, URLSafeTimedSerializer

from . import config

_hasher = PasswordHasher()


def hash_password(password: str) -> str:
    return _hasher.hash(password)


def verify_password(password: str, password_hash: str) -> bool:
    try:
        return _hasher.verify(password_hash, password)
    except (VerifyMismatchError, Exception):
        return False


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def generate_token(prefix: str = "ar") -> str:
    return f"{prefix}_{secrets.token_urlsafe(32)}"


def new_csrf_token() -> str:
    return secrets.token_urlsafe(24)


def _serializer() -> URLSafeTimedSerializer:
    return URLSafeTimedSerializer(config.secret_key(), salt="lecture-notes-session")


def make_session_cookie(username: str, csrf: str) -> str:
    return _serializer().dumps({"u": username, "csrf": csrf})


def read_session_cookie(value: str, max_age: int = 60 * 60 * 24 * 30) -> dict | None:
    if not value:
        return None
    try:
        data = _serializer().loads(value, max_age=max_age)
    except (BadSignature, SignatureExpired, Exception):
        return None
    if not isinstance(data, dict) or not data.get("u") or not data.get("csrf"):
        return None
    return data


def verify_csrf(session: dict | None, token: str) -> bool:
    if not session or not token:
        return False
    return hmac.compare_digest(str(session.get("csrf", "")), str(token))


def utcnow() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None)
