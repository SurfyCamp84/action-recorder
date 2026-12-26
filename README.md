# Action Recorder

A personal Czech lecture recorder + homelab notes pipeline:

1. **Action Recorder (Android)** — native Kotlin/Compose recorder that captures a lecture with the screen off in 5-minute AAC segments, uploads them over your network (LAN or your own HTTPS reverse proxy), and shows notes on the phone.
2. **Lecture Notes (homelab web app)** — FastAPI + SQLite + DB-backed worker + Jinja2 UI. Receives audio, transcribes Czech with **Groq Whisper**, fact-checks via the web, generates pure notes with **DeepSeek V4.1 Flash via OpenCode Go**, merges each lecture into a persistent **yearly subject document** by bigger theme, and keeps per-lecture pure notes for the **Hodiny** review tab.

**Status:** v0.8.1 — Phase 0 (quality spike) approved; Phase 1 server + worker + web UI + installers built, hardened and tested (**20 server tests pass**; real 14-min e2e passed); Android source complete and **debug APK v1.0.2 built & verified** at [`android/ActionRecorder-debug.apk`](android/ActionRecorder-debug.apk) (36.29 MB, debug-signed; real-device runtime test pending).

**Repo:** [SurfyCamp84/action-recorder](https://github.com/SurfyCamp84/action-recorder) · **Docs:** [PLAN.md](PLAN.md) · [PROGRESS.md](PROGRESS.md)

---

## What's in the repo

```text
phase0/     Python CLI quality spike: Groq ASR + multi-pass DeepSeek notes + factcheck + renderer
server/     FastAPI + SQLite + Alembic + DB-backed worker + Jinja2/HTMX web UI + tests
android/    Native Kotlin/Jetpack Compose recorder + notes viewer (Gradle project) + prebuilt debug APK (ActionRecorder-debug.apk)
scripts/    One-line Proxmox LXC installer (whiptail TUI) + portable Debian/Ubuntu installer + update.sh
```

## Features

- **Recording (Android):** microphone foreground service (Android 14), 5-minute AAC segments (ADTS preferred, M4A fallback), wake lock, notification, segment recovery, WorkManager upload queue with retry/offline support, stop/start race guard, stale-server-link recovery and idempotent lecture creation (`Idempotency-Key`).
- **Recording flow:** select the **předmět** at recording start; that routes the lecture into the `2026` year+subject document. The bigger theme (e.g. `Romantismus`) is auto-suggested from the transcript and can be edited in the review UI.
- **ASR:** Groq `whisper-large-v3`, chunked at silence into 8–10 min pieces; two-pass loudness normalization (`highpass=80` + `loudnorm` target ≈ −14 LUFS) so quiet classroom recordings are audible to ASR.
- **Notes pipeline:** analysis (map-reduce chunks for 90-min lectures) → web factcheck (Wikipedia cs/en + DuckDuckGo fallback, cached) → compose pure notes → deterministic quality report → editor merge → verify. Only `deepseek-v4.1-flash` is used (effort `low`/`high`/`max`, default `high`); final notes content is written by the model editor pass.
- **Yearly subject documents:** one persistent document per year+subject (`Čeština 2026`) with bigger themes; each new lecture is merged into its theme, with theme version history + rollback. Each theme ends with `Shrnutí` (2–4 bullets) and one consolidated `K testu` section (`bude u testu` / `nebude u testu`) — last and only once per theme.
- **Hodiny tab:** per-subject chronological list of lectures; opens only that lecture's finalized pure notes (no exam/test section, no theme summary, no merged content) with previous/next lecture navigation — for reviewing the last lecture before the next one.
- **Web UI:** review queue, lecture detail (audio player, transcript, pure notes, internal exam cues, reprocess, theme edit, auto-refresh while processing), Výpisky (yearly docs/themes, PDF/DOCX downloads), Hodiny, subjects, style samples, jobs, settings + device tokens + admin password change. Setup is guided: installer prints URL/admin password/device token; the Android onboarding has a server URL + token step with an authenticated connection test.
- **Auth/security:** Argon2 admin login + signed session cookie + CSRF; per-device bearer tokens (hashed server-side, revocable); upload size limit; path traversal protection; login rate limit.
- **Seed data:** 14 subjects and their main teachers for 2026 (PLAN Appendix A; second teachers are speakers/labs and ignored).
- **Installers:** Proxmox one-line whiptail TUI wrapper (user sets all homelab values) and portable Debian/Ubuntu systemd installer; the app is served as **plain HTTP on the LXC LAN IP:port** (`http://192.168.x.x:8000`) for use behind your own reverse proxy/HTTPS certificate. `update.sh` preserves data/env.

---

## Quick install (homelab)

### Proxmox LXC one-liner

Run on the Proxmox host as root:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

It opens a whiptail settings screen for CT ID, hostname, CPU/RAM/swap/disk, storage, bridge, network, root auth, app port, and optional API keys. It prints the LAN URL (`http://<lxc-ip>:8000`) — no Tailscale or HTTPS is configured by the installer; point your own reverse proxy + certificate at that address. See [scripts/README.md](scripts/README.md) for non-interactive overrides and portable install.

### Portable Debian/Ubuntu (existing LXC, VM, bare metal)

```bash
curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/install/lecture-notes-install.sh -o /tmp/lecture-notes-install.sh
sudo GROQ_API_KEY=... OPENCODE_API_KEY=... bash /tmp/lecture-notes-install.sh
```

App goes to `/opt/lecture-notes`, data to `/var/lib/lecture-notes`, env to `/etc/lecture-notes.env` (0600), systemd services `lecture-notes-web` + `lecture-notes-worker`. The installer prints the admin password and initial device token once.

### Update

```bash
sudo bash scripts/update.sh
```

---

## Android APK

A prebuilt **debug** APK is included at `android/ActionRecorder-debug.apk` (38,052,578 bytes / 36.29 MB, version 1.0.2, versionCode 3, minSdk 29 / targetSdk 35, SHA-256 `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`, signed with the Android debug key — for personal sideloading only).

```bash
adb install -r android/ActionRecorder-debug.apk
```

Then enter the server URL (your own HTTPS proxy URL such as `https://notes.example.com`, or the direct LAN URL `http://192.168.x.x:8000`; private/LAN addresses default to `http://` automatically) and the device token from the installer output or the web UI **Settings**; onboarding has the same fields plus an authenticated "Otestovat připojení" check. See [android/README.md](android/README.md) for the build-from-source steps, permissions, features, and known limitations.

---

## Local development

From the repo root (uses `.venv`):

```bash
.venv/bin/pip install -r server/requirements.txt

# server tests (20 tests, mocked pipeline — no API keys needed; PDF test auto-adapts if LibreOffice is absent)
cd server && PYTHONPATH=. ../.venv/bin/pytest -q
# Windows (PowerShell): cd server; $env:PYTHONPATH='.'; ..\.venv\Scripts\python.exe -m pytest -q

# run the server locally
export LECTURE_NOTES_DATA_DIR=/tmp/lecture-notes-dev
export LECTURE_NOTES_ADMIN_PASSWORD=devpass
cd server && PYTHONPATH=. ../.venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8000

# worker (separate process)
cd server && PYTHONPATH=. ../.venv/bin/python -m app.worker --poll 2
```

Open `http://127.0.0.1:8000`, log in as `admin` / `devpass`, create a device token in Settings. See [server/README.md](server/README.md) for API examples and environment variables.

Android app: the prebuilt debug APK is at `android/ActionRecorder-debug.apk`. To rebuild from source, see [android/README.md](android/README.md); it requires JDK 17 + Android SDK platform 35 / build-tools 35.0.0, built with `cd android && ./gradlew assembleDebug` (on Windows, build through an ASCII-only path/junction because AGP rejects non-ASCII project paths).

---

## Architecture

```text
┌──────────────────────────────┐
│ Action Recorder (Android)    │
│  FGS recording + upload      │
│  Room + WorkManager          │
│  Výpisky + Hodiny viewer     │
└──────────────┬───────────────┘
               │ LAN http://192.168.x.x:8000
               │ or your own reverse proxy / HTTPS cert
               ▼
┌─────────────────────────────────────────────┐
│ Lecture Notes (Debian LXC — 2 vCPU / 2 GB)  │
│  plain HTTP on 0.0.0.0:8000                 │
│                                             │
│ FastAPI + Jinja2 UI + REST API              │
│ SQLite WAL + Alembic + DB-backed worker     │
│ ffmpeg loudnorm → Groq Whisper (chunked)    │
│ OpenCode Go DeepSeek → pure notes + merge   │
│ styled renderer → Markdown/HTML/DOCX/PDF    │
│ documents/{year}/{subject}/... + lectures/  │
└──────────────┬──────────────────────────────┘
               │
               ├── Web UI (review queue, Výpisky, Hodiny)
               └── Android API
```

## Tech stack

| Layer | Choice |
|---|---|
| Android | Kotlin 2.x, Jetpack Compose Material 3, Room, WorkManager, OkHttp, Media3 ExoPlayer |
| Recording | AAC 16 kHz mono 32 kbps, 5-minute segments; ADTS preferred, M4A fallback |
| Homelab | Debian 13 LXC, Python 3.12/3.13, FastAPI, SQLAlchemy 2.0 + Alembic, SQLite WAL, Jinja2 UI |
| ASR | Groq Whisper large-v3 (free tier, chunked); fallbacks documented in PLAN |
| Notes | DeepSeek V4.1 Flash via OpenCode Go; multi-pass pure notes + web factcheck + editor merge |
| Documents | Yearly subject docs by bigger theme; Markdown/HTML/DOCX (python-docx, Comfortaa) + PDF (LibreOffice, embedded Comfortaa) |
| Network | Plain HTTP on the LXC LAN IP:8000; put your own reverse proxy / HTTPS certificate in front for remote access |
| Hosting | Proxmox LXC, 2 vCPU / 2 GB RAM + 2 GB swap, no GPU |

## Security / secrets

- Never commit `.env`, `/etc/lecture-notes.env`, audio samples, or keys. `.gitignore` excludes them.
- The OpenCode Go key is only used for `deepseek-v4.1-flash`; the server refuses any other model.
- Device tokens are stored hashed and shown once; revoke from Settings.
- The service itself serves plain HTTP on port 8000 and must be protected by your LAN/network or your own reverse proxy; uvicorn trusts `X-Forwarded-*` headers from the proxy and sets Secure session cookies when the proxy terminates HTTPS.
- Secrets stay in `/etc/lecture-notes.env` (0600) on the homelab; the Android app only stores the server URL + device token.
