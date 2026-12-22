# Action Recorder

A personal Czech lecture recorder and note-taking pipeline.

Record a lecture on an Android phone with the screen off, upload it to a homelab LXC over Tailscale, transcribe it with **Groq Whisper**, generate pure notes in your own style with **DeepSeek via OpenCode Go** merged into yearly subject documents by bigger theme, and review them by year/subject/theme or by individual lecture in the Hodiny tab.

**Status:** planning v0.5.1 — Phase 0 approved; seed 2026 + subject-picker recording flow confirmed; ready for Phase 1 build.  
**Docs:** [PLAN.md](PLAN.md) · [PROGRESS.md](PROGRESS.md)  
**Repo:** [SurfyCamp84/action-recorder](https://github.com/SurfyCamp84/action-recorder)

---

## The two apps

1. **Action Recorder (Android APK)** — lightweight recorder. Kotlin + Jetpack Compose, microphone foreground service, screen-off recording, 5-minute AAC segments, upload queue, later a thin notes/transcript/playback viewer.
2. **Lecture Notes (homelab LXC)** — FastAPI + SQLite + worker + Jinja/HTMX web UI. Receives audio, transcribes with Groq, generates notes with DeepSeek, renders `.docx`, stores everything by teacher and subject, serves a review queue and the phone API.

**Speaker diarization is deferred.** The teacher talks ~90% of the time, so the transcript is already mostly lecture content. Student questions go in an optional Q&A section. Optional later: ElevenLabs Scribe or pyannote.

---

## Pipeline

```text
Phone recording (5-min AAC segments)
  → Tailscale upload
  → LXC: ffmpeg → 16 kHz mono FLAC
  → chunk 8–10 min → Groq Whisper large-v3
  → merged transcript with timestamps
  → style guide + template + 1–2 excerpts
  → DeepSeek V4.1 Flash via OpenCode Go
  → notes JSON → Markdown → DOCX
  → web review queue / Android viewer / optional Gmail
```

---

## Architecture

```text
┌──────────────────────────────┐
│ Action Recorder (Android)    │
│  FGS recording + upload      │
│  Room + WorkManager          │
└──────────────┬───────────────┘
               │ HTTPS over Tailscale
               ▼
┌──────────────────────────────┐
│ Proxmox host: Tailscale Serve │  → proxies to LXC:8000
└──────────────┬───────────────┘
               ▼
┌─────────────────────────────────────────────┐
│ Lecture Notes (Debian LXC — 2 vCPU / 2 GB)  │
│                                             │
│ FastAPI + Jinja/HTMX + REST API             │
│ SQLite WAL + DB-backed worker               │
│ ffmpeg → Groq Whisper (chunked)             │
│ OpenCode Go / DeepSeek → pure notes         │
│ styled renderer → DOCX/HTML/PDF             │
│ yearly subject docs + Hodiny lecture tab    │
└──────────────┬──────────────────────────────┘
               │
               ├── Web UI (review queue, Výpisky, Hodiny)
               └── Android API
```

---

## Tech stack

| Layer | Choice |
|---|---|
| Android | Kotlin 2.x, Jetpack Compose, Material 3, Room, WorkManager, OkHttp, Media3 |
| Recording | AAC 16 kHz mono 32 kbps, 5-minute segments; ADTS preferred, M4A fallback |
| Homelab | Debian 13 LXC, Python 3.12/3.13, FastAPI, SQLite, DB-backed worker, Jinja2 + HTMX + Tailwind |
| ASR | Groq Whisper large-v3 (free tier, chunked); fallbacks: Cloudflare, ElevenLabs, local Whisper |
| Notes | DeepSeek V4.1 Flash via OpenCode Go (multi-pass pure notes: analysis → web factcheck → draft → quality report → editor merge; `reasoning_effort=low/high/max`, default `high`) |
| Documents | Pure notes merged into one big document per year with bigger themes; each theme ends with Shrnutí + one K testu section. Markdown + HTML + DOCX via styled renderer (Comfortaa, hyphen bullets, wide margins); PDF via LibreOffice with embedded Comfortaa |
| Network | Tailscale on the Proxmox host; host `tailscale serve` proxies to the LXC (`http://<lxc-ip>:8000`); no public ports |
| Hosting | Proxmox LXC, 2 vCPU / 2 GB RAM + 2 GB swap, no GPU |
| Installer | One-line Proxmox LXC installer (community-scripts style) with TUI settings for CPU/RAM/swap/disk/network; portable Debian/Ubuntu install script |

---

## Install (planned)

On the Proxmox host:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

> The installer script is not pushed yet — this one-liner goes live in Phase 1. It opens a custom whiptail settings screen where you set all homelab values yourself: CT ID, hostname, CPU cores, RAM, swap, disk, storage, bridge, network, root password/SSH key, app port, and optional host-side Tailscale Serve (Tailscale runs on the Proxmox host).

The same install script works on a plain Debian/Ubuntu LXC, VM, or bare metal host. Docker Compose is a planned later mode for VPS/NAS/other homelabs.

---

## Roadmap

| Phase | What |
|---|---|
| **0. Quality spike** | Plain recorder + Python CLI: Groq → multi-pass pure notes (analysis → web factcheck → draft → quality report → editor merge) → PDF/HTML/DOCX year document with bigger themes, per-theme summary and one exam section at the end. No app, no web UI. |
| **1. Server + review UI + installer** | FastAPI, SQLite, worker, upload, chunked Groq, transcript, notes, DOCX, yearly subject documents (AI merges lectures into bigger themes; theme `Shrnutí` + single `K testu` at end; version history/rollback), **Hodiny** tab (per-lecture pure notes by subject), review queue, TUI one-line Proxmox installer (CPU/RAM/swap/disk settings), portable Debian/Ubuntu install. |
| **2. Android recorder** | FGS recording, 5-min segments, upload queue, library/status. |
| **3. Style + exam flags** | Style guide/template, keyterms, map-reduce notes, verified flags, teacher/subject metadata. |
| **4. Phone viewer** | Read-only yearly subject docs + Hodiny lecture review tab (per-lecture pure notes), playback. |
| **5. Optional diarization** | ElevenLabs Scribe or pyannote, only if student talk pollutes the notes. |

---

## Planned layout

```text
android/    Kotlin + Jetpack Compose recorder
server/     FastAPI + SQLite + worker + web UI
scripts/    Proxmox one-line LXC installer + update scripts
docs/       runbooks, style guide, deployment notes
samples/    benchmark audio and notes (git-ignored)
PLAN.md
PROGRESS.md
```

---

## What is needed before building

- 15-minute teacher recording
- Groq API key (free tier)
- OpenCode Go API key
- 2–5 past notes for style
- Teacher/subject list
- Samsung Galaxy A52 / Android 14 — confirmed
- Proxmox host `free -h` / `pct list` output
- Consent/school policy for recording

---

## Notes

- No API keys, lecture audio, samples, or local models are committed. See [.gitignore](.gitignore).
- This repository previously contained an unrelated "school meeting action log" idea. That concept is superseded by the lecture recorder described above.
