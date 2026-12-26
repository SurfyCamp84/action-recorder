# Lecture Notes — homelab server

FastAPI + SQLite + DB-backed worker + Jinja2 web UI. Receives lecture audio from the Android app over your network / reverse proxy, transcribes it with Groq Whisper, generates pure Czech notes with DeepSeek via OpenCode Go, merges them into persistent **yearly subject documents** by bigger theme, and keeps per-lecture pure notes for the **Hodiny** review tab.

## What it does

- **REST API** (`/api/*`, Bearer device token): create lectures by subject idempotently (`Idempotency-Key`), upload 5-minute audio segments idempotently, complete/reprocess (idempotent), fetch transcripts, per-lecture pure notes, yearly subject documents, theme versions/rollback, jobs, subjects/teachers. `/api/health` returns HTTP 503 with `status=degraded` when the DB is down.
- **Worker** (`app.worker`): claims queued jobs from SQLite (`jobs` table), concatenates segments, normalizes audio (two-pass loudnorm ≈ −14 LUFS), transcribes (Groq Whisper large-v3, silence chunking), auto-suggests a bigger theme if needed, runs the Phase 0 multi-pass notes pipeline (analysis map-reduce for long lectures → web factcheck → compose → quality report → editor merge), stores finalized per-lecture notes + theme version, renders Markdown/HTML/DOCX/PDF on the homelab filesystem.
- **Web UI** (`/login`, session cookie + CSRF):
  - Review queue (lectures needing attention, recent lectures/jobs)
  - Lecture detail (audio player, transcript, pure lecture notes, internal exam cues, reprocess, theme edit, auto-refresh while processing, session-authenticated `notes.docx` download)
  - **Výpisky** — yearly subject documents by bigger theme; each theme ends with `Shrnutí` and one `K testu` section (`bude` / `nebude u testu`)
  - **Hodiny** — per-subject chronological lecture list; opens only that lecture's pure notes (no exam/test, no summary, no merged content) with previous/next lecture navigation
  - Subjects, style samples, jobs, settings + device token management + admin password change
- **Storage** (filesystem source of truth under `LECTURE_NOTES_DATA_DIR`, default `/var/lib/lecture-notes`):
  - `documents/{year}/{subject_slug}/year.json` + `year.md/html/docx/pdf`
  - `documents/{year}/{subject_slug}/themes/{theme_slug}/current.json` + `current.*` + `versions/vN.json`
  - `lectures/{uuid}/audio/segment-*.aac`, `work/…`, `notes.json`, `notes.docx`, `notes.md`, `notes.html`, `notes.pdf`
  - `lecture-notes.db` (SQLite WAL)
- **Seed data:** 2026 subjects + main teachers from `PLAN.md` Appendix A (second teachers are ignored).

## Local development

From the repo root (uses the existing `.venv`):

```bash
.venv/bin/pip install -r server/requirements.txt
cd server
PYTHONPATH=. ../.venv/bin/pytest -q
```

On Windows (PowerShell): `.venv\Scripts\python.exe -m pip install -r server\requirements.txt`, then from `server/`: `$env:PYTHONPATH='.'; ..\.venv\Scripts\python.exe -m pytest -q`.

Tests use a mocked pipeline and need no API keys: **20 tests** covering API auth/upload/create/complete idempotency, worker processing, theme versions/restore, reprocess/theme move (including deleting an emptied theme), Hodiny pure notes/previous link, settings password change, health 503, unreadable env handling, mixed ADTS/M4A audio concat, silent-audio loudnorm and render bold. They pass with or without LibreOffice: DOCX/MD/HTML downloads are always asserted, and the PDF download test expects 200 when `soffice`/`libreoffice` is on PATH and the documented graceful 404 otherwise.

Run the app locally:

```bash
export LECTURE_NOTES_DATA_DIR=/tmp/lecture-notes-dev
export LECTURE_NOTES_ADMIN_PASSWORD=devpass
export LECTURE_NOTES_DISABLE_THEME_AI=1   # optional, avoids a theme-suggestion model call
cd server
PYTHONPATH=. ../.venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Then open `http://127.0.0.1:8000`, log in as `admin` / `devpass` (admin is auto-created on first start if `LECTURE_NOTES_ADMIN_PASSWORD` is set; installer bootstraps it explicitly). Create a device token in Settings.

Run the worker (separate process):

```bash
cd server
PYTHONPATH=. ../.venv/bin/python -m app.worker --poll 2
# or process at most one queued job:
PYTHONPATH=. ../.venv/bin/python -m app.worker --once
```

CLI bootstrap (installer uses this):

```bash
cd server
PYTHONPATH=. ../.venv/bin/python -m app.cli bootstrap --year 2026 --device-name initial-device
```

## Environment variables

Loaded from `/etc/lecture-notes.env` (if present) then repo `.env`; real env wins.

| Variable | Meaning |
|---|---|
| `LECTURE_NOTES_DATA_DIR` | data root (default `/var/lib/lecture-notes`) |
| `LECTURE_NOTES_DB_URL` | optional SQLAlchemy URL override |
| `LECTURE_NOTES_SECRET_KEY` | signing key for session cookies |
| `LECTURE_NOTES_ADMIN_USER` / `LECTURE_NOTES_ADMIN_PASSWORD` | initial admin credentials |
| `LECTURE_NOTES_SEED_YEAR` | year seeded for subjects (default 2026) |
| `GROQ_API_KEY` | Groq Whisper |
| `OPENCODE_API_KEY`, `OPENCODE_BASE_URL`, `OPENCODE_MODEL=deepseek-v4.1-flash`, `OPENCODE_REASONING_EFFORT=high` | notes model (hard rule: only deepseek-v4.1-flash) |
| `AUDIO_TARGET_LUFS` | loudnorm target (default `-14`) |
| `LECTURE_NOTES_PUBLIC_URL` | public URL shown in settings |
| `LECTURE_NOTES_MAX_UPLOAD_BYTES` | upload limit per segment (default 200 MB) |
| `LECTURE_NOTES_FACTCHECK` | `1`/`0` enable web factcheck |
| `LECTURE_NOTES_DISABLE_THEME_AI` | `1` disables theme suggestion model call |

## API quick reference

All `/api/*` except `/api/health` require `Authorization: Bearer <device-token>`.

```bash
BASE=http://127.0.0.1:8000
TOKEN=ar_...
curl -H "Authorization: Bearer $TOKEN" $BASE/api/subjects
curl -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"year":2026,"subject_id":1,"theme":"Romantismus","title":"Přednáška 1"}' $BASE/api/lectures
curl -X PUT -H "Authorization: Bearer $TOKEN" -F file=@segment-000.aac \
  $BASE/api/lectures/<lecture_id>/segments/0
curl -X POST -H "Authorization: Bearer $TOKEN" $BASE/api/lectures/<lecture_id>/complete
curl -H "Authorization: Bearer $TOKEN" $BASE/api/lectures/<lecture_id>/notes
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/documents?year=2026"
```

Endpoints: `GET /api/health`, `GET /api/subjects`, `POST /api/subjects`, `GET/POST /api/teachers`, `POST /api/lectures`, `PUT /api/lectures/{id}/segments/{index}`, `POST /api/lectures/{id}/complete`, `GET /api/lectures`, `GET /api/lectures/{id}`, `GET /api/lectures/{id}/transcript`, `GET /api/lectures/{id}/notes`, `GET /api/lectures/{id}/notes.docx`, `GET /api/lectures/{id}/audio` (concatenates all uploaded segments on demand if the worker concat is not ready), `POST /api/lectures/{id}/reprocess`, `GET /api/documents`, `GET /api/documents/{id}`, `GET /api/documents/{id}/download?format=pdf|docx|md|html`, `GET /api/themes/{id}`, `GET /api/themes/{id}/versions`, `POST /api/themes/{id}/restore`, `GET/POST /api/style-samples`, `GET /api/jobs/{id}`.

## Install

See `scripts/README.md` — one-line Proxmox LXC installer with whiptail settings screen, portable Debian/Ubuntu installer, and `update.sh`. The app serves **plain HTTP on port 8000** (bound `0.0.0.0`); put your own reverse proxy/HTTPS certificate in front. Systemd runs uvicorn with `--proxy-headers --forwarded-allow-ips=*`.
