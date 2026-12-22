"""Configuration helpers (environment driven; no secrets committed)."""

from __future__ import annotations

import os
from pathlib import Path

from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parents[2]


def _load_env() -> None:
    for candidate in (Path("/etc/lecture-notes.env"), ROOT / ".env"):
        try:
            if candidate.exists():
                load_dotenv(candidate, override=False)
        except OSError:
            # e.g. /etc/lecture-notes.env is 0600 root:root while systemd already injected
            # the same variables via EnvironmentFile for the service user.
            continue


_load_env()


def data_dir() -> Path:
    return Path(os.environ.get("LECTURE_NOTES_DATA_DIR", "/var/lib/lecture-notes")).resolve()


def db_url() -> str:
    explicit = os.environ.get("LECTURE_NOTES_DB_URL", "").strip()
    if explicit:
        return explicit
    return f"sqlite:///{data_dir() / 'lecture-notes.db'}"


def secret_key() -> str:
    return os.environ.get("LECTURE_NOTES_SECRET_KEY", "dev-insecure-secret-change-me")


def admin_username() -> str:
    return os.environ.get("LECTURE_NOTES_ADMIN_USER", "admin")


def admin_password() -> str:
    return os.environ.get("LECTURE_NOTES_ADMIN_PASSWORD", "")


def phase0_dir() -> Path:
    return Path(os.environ.get("LECTURE_NOTES_PHASE0_DIR", str(ROOT / "phase0"))).resolve()


def style_path() -> Path:
    return Path(os.environ.get("LECTURE_NOTES_STYLE_PATH", str(phase0_dir() / "style_guide.md"))).resolve()


def notes_effort() -> str:
    return os.environ.get("OPENCODE_REASONING_EFFORT", "high").strip().lower()


def max_upload_bytes() -> int:
    return int(os.environ.get("LECTURE_NOTES_MAX_UPLOAD_BYTES", str(200 * 1024 * 1024)))


def allowed_audio_ext() -> set[str]:
    return {".aac", ".m4a", ".mp3", ".wav", ".flac", ".ogg", ".opus", ".mp4", ".webm"}


def seed_year() -> int:
    try:
        return int(os.environ.get("LECTURE_NOTES_SEED_YEAR", "2026"))
    except ValueError:
        return 2026


def public_url() -> str:
    return os.environ.get("LECTURE_NOTES_PUBLIC_URL", "").strip()
