# Action Recorder — Progress

Status: v0.3.5 plan written; Phase 0 not started
Last updated: 2026-12-16
Plan: `PLAN.md`

> This project pivoted from the earlier "school meeting action log" idea to a personal Czech lecture recorder + homelab notes pipeline.

---

## 1. Decisions locked

| Date | Decision | Reason |
|---|---|---|
| 2026-12-09 | Two apps: Android recorder + homelab web app | Capture/read on the phone; process/store on the homelab |
| 2026-12-09 | Android: Kotlin + Jetpack Compose, native | Reliable microphone foreground service |
| 2026-12-09 | Recording: AAC 16 kHz mono 32 kbps, 5-min segments; ADTS preferred, M4A fallback | Crash-safe segments; works with Groq after transcode |
| 2026-12-09 | Homelab: Debian LXC, **2 vCPU / 2 GB + 2 GB swap target** (host has 8 GB total and >2 GB free) | ASR is cloud; no GPU needed; 2 GB is enough for the v1 pipeline |
| 2026-12-09 | Homelab stack: FastAPI + SQLite + DB-backed worker + Jinja/HTMX | Single user, lightweight, no Huey/Redis/Celery |
| 2026-12-09 | Web UI: review queue + AdGuard-like shell | The review/correction screen is the real product surface |
| 2026-12-09 | ASR: Groq Whisper large-v3, chunked 8–10 min | Free tier; ~189× real time; 25 MB/file limit |
| 2026-12-09 | **Speaker diarization deferred** | Teacher talks 90%+; student questions only sometimes useful; pyannote CPU is 2–4 h/lecture; consent complexity |
| 2026-12-09 | Notes: DeepSeek V4.1 Flash via OpenCode Go | Already paid; cheap; zero-retention model |
| 2026-12-09 | Style: style guide + template + 1–2 short excerpts | More reliable than cloning from few samples |
| 2026-12-09 | Exam flags: explicit cues + repetition, quote + timestamp, human-confirmed | Avoid invented exam predictions |
| 2026-12-09 | Organization: teacher + subject | Matches how lectures are reviewed |
| 2026-12-09 | Network: Tailscale + `tailscale serve` HTTPS | No public ingress |
| 2026-12-09 | Build order: quality spike → server/review UI → Android recorder → phone viewer → optional diarization | Prove value before building UX |
| 2026-12-15 | Homelab app ships with a **one-line Proxmox LXC installer** (community-scripts style) | Same UX as Jellyfin/AdGuard helper scripts; installs CT, app, services, Tailscale; supports update/repair |
| 2026-12-16 | Installer gets a **whiptail settings screen**: CT ID, hostname, CPU, RAM, swap, disk, storage, bridge, network, root auth, port, Tailscale key | User can choose resources per install; not hard-coded to this host |
| 2026-12-16 | Installer is **universal/portable**: Proxmox LXC wrapper + core Debian/Ubuntu systemd install; Docker Compose later | Install on another Proxmox host, VM, bare metal, or VPS/NAS later |
| 2026-12-15 | Public GitHub repo: `SurfyCamp84/action-recorder` | Raw installer one-liner needs unauthenticated access; secrets/audio/samples stay git-ignored |
| 2026-12-16 | Phone: Samsung Galaxy A52, Android 14 / One UI 6.1; consent confirmed | Latest OS the A52 supports; Android 14 FGS rules apply; user confirms recording consent |
| 2026-12-09 | Optional diarization path later: ElevenLabs Scribe or pyannote | Scribe gives ASR + diarization in one call; pyannote is local/free but slow |

---

## 2. Research findings

### Speaker diarization

- pyannote community-1 on CPU: estimated **2–4 hours per 90-minute lecture on 4 vCPU**; 1.5–2.5 h on 6 vCPU; 2.5–4 GB RAM. This is overnight-batch territory, not interactive.
- Accuracy drops with far-field phone audio, crosstalk, and overlapping speech; manual review is required.
- Teacher voice embeddings are biometric-adjacent data; consent/privacy complexity.
- **Decision:** defer. The teacher dominates, so the full transcript is mostly lecture content. Add diarization later only if student talk pollutes the notes.
- If added later: ElevenLabs Scribe v3 (~$0.20/h, Czech + diarization + word-level speaker IDs) is the low-effort path; pyannote on 6–8 vCPU is the local/free path.

### ASR

- Groq Whisper large-v3 free tier: 2 h audio/hour, 8 h/day, 25 MB/file. A 90-min lecture must be chunked; 8–10 min chunks are safe.
- Groq speed: ~189× real time; a 1-hour file is ~20 s of model time, 30–90 s end-to-end.
- Cloudflare Workers AI Whisper turbo: free daily ~3.5 h; zero retention; fallback.
- ElevenLabs Scribe v3: Czech in top accuracy tier; includes diarization; paid fallback.
- Local whisper.cpp on RX 9060 XT: 3–15 min/hour when the PC is on; optional.
- Czech classroom WER will be worse than read-speech benchmarks; use keyterm prompts and test on real lectures.

### LXC / web app

- FastAPI + SQLite WAL + one DB-backed worker is simpler than Huey/Redis at this scale.
- Jinja2 + HTMX + Tailwind is enough for an AdGuard-like review UI; no React/Node build.
- Tailscale TUN + `tailscale serve --bg` gives HTTPS without Caddy; no public ports.
- **2 vCPU / 2 GB + 2 GB swap is viable for v1** because there are no local models. The host has 8 GB total with >2 GB free.
- 2 GB is tight but workable: FastAPI + worker + ffmpeg + pandoc can peak around 1.2–1.8 GB. Use one worker, stream uploads, process chunks sequentially, cap memory, and monitor RSS.
- `/dev/shm`, thread oversubscription, and torch/torchcodec mismatches are the main LXC pitfalls if pyannote is added later.

### Architecture review

- The real risks are capture quality, trustworthy notes, consent, and scope — not the LLM.
- Build the server pipeline and review UI before the Android app.
- Don't build a full phone library or native DOCX viewer in v1; a thin read-only viewer is enough.
- Ground notes with quotes/timestamps; exam flags must be conservative and human-confirmed.
- Style imitation from 1–3 samples is unreliable; use a style guide + template + short excerpts.
- Keep Groq replaceable, cache chunks, track quota, and keep a local fallback.
- OpenCode Go is a coding-agent subscription, not a general inference API; verify programmatic use/rate limits. Fallback: Console pay-as-you-go or a direct provider. Send only transcript text, never audio; check DeepSeek residency/retention.
- Consent/privacy is a gate, not a feature.

---

## 3. Current state

- `PLAN.md` rewritten for v0.3 (two apps, no diarization in v1).
- `README.md` updated to the new project.
- No code written yet.
- Existing 15-minute teacher recording available (path TBD).
- No style notes collected yet.
- Groq account/API key not set up.
- OpenCode Go API key assumed available via the existing subscription (confirm).
- Proxmox host: 8 GB RAM total, already running other services, >2 GB currently free.
- Phone: Samsung Galaxy A52, Android 14 / One UI 6.1 (latest it supports). Android 14 FGS-mic rules apply.
- Consent: confirmed by user; still add recording indicator + consent record + retention policy.
- AAC ADTS support on the Samsung untested.

---

## 4. Next actions (ordered)

### Blocking inputs

1. **Proxmox host:** what is already running, and what does `free -h` / `pct list` show? Confirm >2 GB free for a 2 vCPU / 2 GB LXC + 2 GB swap.
2. **Phone confirmed:** Galaxy A52 / Android 14 — test FGS + ADTS + Samsung battery settings in the Android phase.
3. **15-minute recording:** path, speaker count, teacher share, room.
4. **Groq account:** sign up, create key, enable ZDR, confirm limits.
5. **OpenCode Go key:** confirm `OPENCODE_API_KEY` works against `https://opencode.ai/inference/go/openai/v1`.
6. **Style samples:** 2–5 past notes.
7. **Teacher/subject list.**
8. **Consent/school policy** for recording lectures.

### Phase 0 — quality spike

- [ ] Convert the 15-min sample to 16 kHz mono FLAC.
- [ ] Chunk at silence into 8–10 min pieces.
- [ ] Transcribe with Groq `whisper-large-v3` (`language=cs`, `verbose_json`, word/segment timestamps).
- [ ] Merge chunk offsets + dedupe overlap.
- [ ] Generate notes with OpenCode Go `deepseek-v4.1-flash` using a style guide + 1–2 excerpts.
- [ ] Render DOCX with pandoc.
- [ ] Judge Czech quality, technical terms, notes style, timestamps, exam flags.
- [ ] Record timings/costs in the benchmark log.
- [ ] Decide whether student Q&A needs its own section or can be ignored.

### Then

- [ ] Scaffold `server/` (FastAPI, SQLite, worker, web UI).
- [ ] Deploy the LXC + Tailscale.
- [ ] Build upload + review queue + notes + DOCX.
- [ ] Write the universal installer: `scripts/ct/lecture-notes.sh` (Proxmox TUI: CPU/RAM/swap/disk/network etc.), `scripts/install/lecture-notes-install.sh` (works on plain Debian/Ubuntu), `scripts/update.sh`; test on a throwaway CT on the Proxmox host and a disposable Debian VM/CT.
- [ ] Build the Android recorder and upload queue.
- [ ] Add the thin phone notes/transcript viewer.
- [ ] Only then consider optional diarization.

---

## 5. Benchmark log

| Date | Test | Provider/model | Audio | Wall time | Cost | Quality (1–5) | Notes |
|---|---|---|---:|---:|---:|---:|---|
| — | Czech ASR | Groq whisper-large-v3 | 15 min | — | $0 | — | — |
| — | Czech ASR | ElevenLabs Scribe v3 (optional comparison) | 15 min | — | ~$0.05 | — | — |
| — | Notes | DeepSeek V4.1 Flash via OpenCode Go | — | — | — | — | — |
| — | DOCX | pandoc | — | — | — | — | — |

### Phase 0 quality checklist

- [ ] Czech diacritics and punctuation.
- [ ] Technical terms / names.
- [ ] Timestamps align with audio.
- [ ] Chunk seams have no missing/duplicated words.
- [ ] Notes structure matches own notes.
- [ ] Exam flags have quotes/timestamps.
- [ ] Q&A section is useful, not noisy.
- [ ] DOCX opens cleanly in Word/Google Docs.
- [ ] Groq limits/cost confirmed.
- [ ] Transcript is useful even without speaker labels.

---

## 6. Open questions

1. Proxmox host: what's running, and what's actually free? Confirm 2 vCPU / 2 GB + 2 GB swap fits.
2. Galaxy A52 / Android 14 — confirmed; test FGS + ADTS later.
3. 15-min sample path and speaker details.
4. Style samples: how many, format, handwritten?
5. Teacher/subject list.
6. Groq/OpenCode keys ready?
7. Tailscale on LXC or host?
8. Consent/school policy for recording.
9. Email `.docx` required, or is web/app enough?
10. Audio retention: keep for playback or delete after notes?
11. AAC ADTS support on the Samsung.
12. Sideload APK only?
13. Installer repo URL: **public `SurfyCamp84/action-recorder`** (raw one-liner works once `scripts/` is pushed). TUI will let the user pick CT ID, hostname, CPU/RAM/swap/disk/bridge/IP; non-interactive env overrides too.

---

## 7. Changelog

- **2026-12-09** — v0.3: deferred speaker diarization; v1 uses full transcript + Q&A section. Added research findings on pyannote CPU cost, Groq chunking, LXC sizing, DB-backed worker, review-first UI, style guide/template, grounding, consent. Rewrote phases to prove the pipeline before building the Android app.
- **2026-12-09** — v0.3.1: LXC target reduced to 2 vCPU / 2 GB + 2 GB swap (4/4 comfortable), with streaming uploads, sequential chunks, memory caps, and RSS monitoring.
- **2026-12-09** — v0.3.2: host is 8 GB total with existing services; LXC target lowered to 2 vCPU / 1.5 GB + 2 GB swap. Added one-shot worker, host memory-pressure risk, and preflight checks.
- **2026-12-09** — v0.3.3: host has >2 GB free; LXC target set to 2 vCPU / 2 GB + 2 GB swap. Persistent worker is fine; one-shot remains a fallback.
- **2026-12-15** — v0.3.4: added one-line Proxmox LXC installer (community-scripts style) to the plan: `ct` create script, in-LXC install script, update/repair, optional Tailscale Serve, generated credentials, preflight checks. Added to Phase 1 and README.
- **2026-12-16** — recorded Galaxy A52 / Android 14 / One UI 6.1, consent confirmed, recording + style PDF received and stored under `samples/` (git-ignored), public repo created and README expanded.
- **2026-12-16** — installer spec expanded: community-scripts-style whiptail settings screen (CPU/RAM/swap/disk/storage/bridge/network/root auth/port/Tailscale), non-interactive overrides, portable core install for any Debian/Ubuntu host, Docker Compose later.
