"""Filesystem storage layout helpers (homelab filesystem is the source of truth)."""

from __future__ import annotations

import re
import unicodedata
from pathlib import Path

from . import config


def slugify(text: str) -> str:
    s = "".join(c for c in unicodedata.normalize("NFD", (text or "").lower()) if unicodedata.category(c) != "Mn")
    s = re.sub(r"[^a-z0-9]+", "-", s).strip("-")
    return s or "neuvedeno"


def _ensure_within(path: Path, root: Path) -> Path:
    path = path.resolve()
    root = root.resolve()
    if root not in path.parents and path != root:
        raise ValueError(f"path escapes data dir: {path}")
    return path


def data_root() -> Path:
    root = config.data_dir()
    root.mkdir(parents=True, exist_ok=True)
    return root


def lecture_dir(lecture_id: str) -> Path:
    d = _ensure_within(data_root() / "lectures" / lecture_id, data_root())
    d.mkdir(parents=True, exist_ok=True)
    return d


def lecture_audio_dir(lecture_id: str) -> Path:
    d = lecture_dir(lecture_id) / "audio"
    d.mkdir(parents=True, exist_ok=True)
    return d


def lecture_work_dir(lecture_id: str) -> Path:
    d = lecture_dir(lecture_id) / "work"
    d.mkdir(parents=True, exist_ok=True)
    return d


def lecture_segment_path(lecture_id: str, index: int, ext: str) -> Path:
    ext = ext if ext.startswith(".") else f".{ext}"
    return lecture_audio_dir(lecture_id) / f"segment-{index:03d}{ext}"


def document_dir(year: int, subject_name: str) -> Path:
    d = _ensure_within(data_root() / "documents" / str(year) / slugify(subject_name), data_root())
    d.mkdir(parents=True, exist_ok=True)
    return d


def theme_dir(year: int, subject_name: str, theme_name: str) -> Path:
    d = document_dir(year, subject_name) / "themes" / slugify(theme_name)
    d.mkdir(parents=True, exist_ok=True)
    return d


def style_dir(subject_id: int | None = None) -> Path:
    base = data_root() / "subjects"
    d = base / (str(subject_id) if subject_id is not None else "general") / "style"
    d.mkdir(parents=True, exist_ok=True)
    return d
