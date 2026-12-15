# Action Recorder

A personal Czech lecture recorder and note-taking pipeline.

Record a lecture on an Android phone with the screen off, upload it to a homelab LXC over Tailscale, transcribe it with Groq Whisper, generate notes in your own style with DeepSeek via OpenCode Go, and read the notes/transcript by teacher and subject in the web UI or app. Speaker labels are optional and deferred until the core pipeline works.

**Status:** planning v0.2. No code yet. See [PLAN.md](PLAN.md) and [PROGRESS.md](PROGRESS.md).

## The two apps

1. **Action Recorder (Android APK)** — lightweight recorder + library. Microphone foreground service, 5–10 minute AAC segments, upload queue, notes/transcript viewer.
2. **Lecture Notes (homelab LXC)** — FastAPI web app with an AdGuard-like UI. Receives audio, runs ASR/diarization/notes, stores and serves everything by teacher and subject.

## Pipeline

```text
Phone recording
  → Tailscale upload
  → LXC: ffmpeg → Groq Whisper (Czech, chunked)
  → optional speaker labels later
  → OpenCode Go / DeepSeek (notes in my style)
  → Markdown + DOCX
  → web review UI / app / optional Gmail
```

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

## Install (planned)

On the Proxmox host:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

The installer creates a 2 vCPU / 2 GB Debian 13 LXC with the app, web UI, worker, and optional Tailscale Serve.

## What is needed before building

- Proxmox/LXC specs (target: 2 vCPU, 2 GB RAM + 2 GB swap)
- Samsung model and Android version
- The existing 15-minute teacher recording
- 2–5 past notes for style
- Groq API key (free tier)
- OpenCode Go API key
- Teacher/subject list

## Note

This repository previously contained an unrelated "school meeting action log" idea. That concept is superseded by the lecture recorder described above.
