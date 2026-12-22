import os
import tempfile
from pathlib import Path

import pytest

_BASE_TMP = tempfile.mkdtemp(prefix="lecture-notes-tests-")
os.environ.setdefault("LECTURE_NOTES_DATA_DIR", _BASE_TMP)
os.environ.setdefault("LECTURE_NOTES_ADMIN_PASSWORD", "testpass")
os.environ.setdefault("LECTURE_NOTES_DISABLE_THEME_AI", "1")
os.environ.setdefault("OPENCODE_API_KEY", "test-key")
os.environ.setdefault("GROQ_API_KEY", "test-key")
os.environ.setdefault("OPENCODE_MODEL", "deepseek-v4.1-flash")
os.environ.setdefault("OPENCODE_REASONING_EFFORT", "high")

from fastapi.testclient import TestClient  # noqa: E402

from app import config, db, security  # noqa: E402
from app.cli import create_device  # noqa: E402
from app.main import app  # noqa: E402
from app.models import User  # noqa: E402
from app.seed import seed_subjects  # noqa: E402


@pytest.fixture
def env(tmp_path, monkeypatch):
    data = tmp_path / "data"
    monkeypatch.setenv("LECTURE_NOTES_DATA_DIR", str(data))
    monkeypatch.setenv("LECTURE_NOTES_DISABLE_THEME_AI", "1")
    monkeypatch.setenv("OPENCODE_MODEL", "deepseek-v4.1-flash")
    monkeypatch.setenv("OPENCODE_REASONING_EFFORT", "high")
    monkeypatch.setenv("OPENCODE_API_KEY", "test-key")
    monkeypatch.setenv("GROQ_API_KEY", "test-key")
    db.reset_engine()
    db.init_db()
    with db.session_scope() as s:
        seed_subjects(s, 2026)
        s.add(User(username="admin", password_hash=security.hash_password("testpass")))
        _dev, token = create_device(s, "test-phone")
        s.commit()
    yield data, token
    db.reset_engine()


@pytest.fixture
def client(env):
    _data, token = env
    with TestClient(app) as c:
        yield c, token


@pytest.fixture
def web(client):
    c, token = client
    r = c.post("/login", data={"username": "admin", "password": "testpass"}, follow_redirects=False)
    assert r.status_code == 303
    return c, token


def auth(token: str) -> dict:
    return {"Authorization": f"Bearer {token}"}
