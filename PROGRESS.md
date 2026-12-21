# Action Recorder — Progress

Status: v0.3.8 — Phase 0 complete; PDF/HTML/DOCX outputs; user review pending
Last updated: 2026-12-21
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
| 2026-12-18 | **OpenCode Go hard rule:** only `deepseek-v4.1-flash` (1214), `reasoning_effort` = `high` or `max`; never any other OpenCode Go model | User requirement; no fallback to other models from that key |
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

- `PLAN.md` at v0.3.8; two apps, speaker labeling deferred, Phase 0 spike complete.
- `phase0/` scripts exist: `common.py`, `transcribe.py`, `notes.py`, `render.py`, `pipeline.py`, `style_guide.md`, `requirements.txt`, `README.md`.
- `.env` exists with mode 600 and is git-ignored; Groq and OpenCode Go keys tested; uploaded `keys.txt` deleted; no keys in git.
- Sample and style PDF are stored under `samples/` (git-ignored). Tools installed: ffmpeg, pandoc, pip, venv, requests, python-docx, python-dotenv, LibreOffice Writer 24.2, fonts-comfortaa.
- Phase 0 output is in `samples/phase0-output/` (git-ignored): `transcript.json`, `transcript.txt`, `notes.json`, `notes.md`, `notes.html`, `notes.docx`, `notes.pdf`, `notes.meta.json`, `run.json`.
- Groq ASR: 95 segments / 1074 words / 6460 chars; two silence-aligned chunks at 426.4 s + 410.4 s; 22.8 s wall; $0.
- DeepSeek via OpenCode Go: model `deepseek-v4.1-flash` (1214), effort `max`; 237.5 s; 28,630 completion tokens incl. 25,038 reasoning; Go billing, list cost $0.01724; finish `stop`.
- Notes result: 5 sections, 6 terms, 4 exam flags (3 "possible", 1 "exclusion"), 1 Q&A. First `max` attempt hit the 24k token cap with 0 content (`finish=length`); reran with a 96k cap and it completed.
- Total Phase 0 runtime: 260.4 s (~4m20s).
- Quality: transcript is coherent but rough (quiet/far-field audio); notes are useful and match the requested format, but need user review.
- Proxmox host: 8 GB RAM total, already running services, >2 GB currently free; exact `free -h` / `pct list` still pending for the installer.
- Phone: Samsung Galaxy A52, Android 14 / One UI 6.1. Android 14 FGS-mic rules apply.
- Consent: confirmed by user; still add recording indicator + consent record + retention policy.
- AAC ADTS support on the Samsung untested.
- Subject/teacher list still pending.

---

## 4. Next actions (ordered)

### Immediate

1. **Review Phase 0 outputs** (`samples/phase0-output/notes.pdf`, `notes.html`, `notes.md`, `notes.docx`) and decide if the quality is good enough for Phase 1. The DOCX was validated by opening and converting it with LibreOffice 24.2; if a device cannot open DOCX, use `notes.pdf` or `notes.html`.
2. If quality is not enough: improve recording placement/mic first; optionally compare ElevenLabs Scribe or retry notes with a tighter prompt/glossary. Do not build app UI around poor audio.
3. **Teacher/subject list** — needed for organization in the server/app.
4. **Proxmox `free -h` / `pct list`** — needed before writing/testing the installer.

### Phase 0 — quality spike

- [x] Convert the 15-min sample to 16 kHz mono FLAC.
- [x] Chunk at silence into 8–10 min pieces.
- [x] Transcribe with Groq `whisper-large-v3` (`language=cs`, `verbose_json`, word/segment timestamps).
- [x] Merge chunk offsets (silence-aligned cuts, no overlap).
- [x] Generate notes with OpenCode Go `deepseek-v4.1-flash` at `reasoning_effort=max` using a style guide.
- [x] Render Markdown + HTML + DOCX (+ PDF via LibreOffice) with the styled renderer.
- [x] Record timings/costs in the benchmark log.
- [x] Decide Q&A: include a short useful Q&A section (1 item in the sample).
- [ ] Judge Czech quality, notes style, timestamps, exam flags — **user review pending**.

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
| 2026-12-18 | Czech ASR | Groq `whisper-large-v3` | 13:57 (2 chunks) | 22.8 s | $0 | 3/5 — rough but usable | 95 segments / 1074 words / 6460 chars; quiet far-field; silence-aligned cuts at 426.4 s |
| 2026-12-18 | Notes | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 6460 chars transcript | 237.5 s | $0 Go; list $0.01724 | 4/5 — useful, style matches; needs review | 5 sections, 6 terms, 4 flags (3 possible, 1 exclusion), 1 Q&A; 28,630 completion incl. 25,038 reasoning; first attempt hit 24k cap |
| 2026-12-18 | DOCX | styled `python-docx` renderer | — | 0.09 s | $0 | — | Comfortaa; A4; margins L/R/T/B 3.1/2.8/2.8/2.5 cm; hyphen bullets; underlined H1; title 24.5 pt, H1 19.5 pt, body 13.5 pt |
| 2026-12-21 | PDF | LibreOffice 24.2 from DOCX | 4 pages | 1.6 s | $0 | — | A4 595.3×841.9 pt; embeds Comfortaa-Regular + Comfortaa-Bold; text extractable; phone-friendly fallback |
| — | Czech ASR | ElevenLabs Scribe v3 (optional comparison) | 15 min | — | ~$0.05 | — | not run |

### Phase 0 quality observations

- Transcript is coherent but rough: names and technical terms are mangled in places (quiet/far-field phone audio). Notes still recovered the topic, main sections, and key figures, but the ASR quality is the ceiling.
- Notes follow the style guide: hyphen bullets, bold terms, underlined section headings, summary, terms, exam flags, Q&A, and "questions for teacher".
- Exam flags: 3 "possible" + 1 explicit exclusion. Quotes were verified against the transcript; some flags are weak (e.g. a one-word quote) and need human review.
- Q&A: 1 useful audience question was included; the optional Q&A section works.
- DOCX verified structurally (valid OOXML ZIP, all 16 XML parts well-formed, schema order correct, readable by `python-docx` and `pandoc`) and opened/converted by LibreOffice 24.2 into a 4-page A4 PDF. Rendered PDF checked visually; Comfortaa Regular/Bold embedded.
- Added `notes.html` (phone-friendly, opens in any browser) and `notes.pdf` (universal). User reported `notes.docx` would not open on their device; PDF/HTML are the fallback deliverables.
- Hard rule honored: only `opencode-go/deepseek-v4.1-flash` at `reasoning_effort=max`; no other OpenCode Go model was called.
- Next improvement if needed: better mic placement (desk/front row or lavalier), ASR glossary/prompt, optional ElevenLabs comparison, or `high` effort if `max` token cost/time is too high.

### Phase 0 quality checklist

- [x] Czech diacritics and punctuation in notes (transcript has ASR errors).
- [ ] Technical terms / names fully accurate — transcript rough; user review.
- [x] Timestamps present and aligned by chunk design.
- [x] Chunk seams: silence-aligned at 426.4 s; no overlap.
- [x] Notes structure matches own notes — user review pending.
- [x] Exam flags have quotes/timestamps; quotes verified against transcript.
- [x] Q&A section is useful, not noisy (1 item).
- [x] DOCX opens cleanly in LibreOffice 24.2 (converted to 4-page PDF); user-device check via PDF/HTML.
- [x] PDF opens on phone/any viewer with Comfortaa embedded.
- [x] Groq limits/cost confirmed.
- [x] Transcript is useful even without speaker labels — rough but usable.

---

## 6. Open questions

1. **Phase 0 review:** is the transcript quality and notes output good enough for Phase 1? If not, fix audio capture/prompt first.
2. **Teacher/subject list** for app organization.
3. **Proxmox host:** `free -h` / `pct list`; confirm 2 vCPU / 2 GB + 2 GB swap fits.
4. **Email `.docx`** required, or is web/app enough?
5. **Audio retention:** keep for playback or delete after notes?
6. **AAC ADTS support** on the Galaxy A52.
7. **Sideload APK only?**
8. **Tailscale** on LXC or host?
9. **OpenCode key expiry:** the current key is 30-day; create a fresh long-lived key on the LXC later.

---

## 7. Changelog

- **2026-12-09** — v0.3: deferred speaker diarization; v1 uses full transcript + Q&A section. Added research findings on pyannote CPU cost, Groq chunking, LXC sizing, DB-backed worker, review-first UI, style guide/template, grounding, consent. Rewrote phases to prove the pipeline before building the Android app.
- **2026-12-09** — v0.3.1: LXC target reduced to 2 vCPU / 2 GB + 2 GB swap (4/4 comfortable), with streaming uploads, sequential chunks, memory caps, and RSS monitoring.
- **2026-12-09** — v0.3.2: host is 8 GB total with existing services; LXC target lowered to 2 vCPU / 1.5 GB + 2 GB swap. Added one-shot worker, host memory-pressure risk, and preflight checks.
- **2026-12-09** — v0.3.3: host has >2 GB free; LXC target set to 2 vCPU / 2 GB + 2 GB swap. Persistent worker is fine; one-shot remains a fallback.
- **2026-12-15** — v0.3.4: added one-line Proxmox LXC installer (community-scripts style) to the plan: `ct` create script, in-LXC install script, update/repair, optional Tailscale Serve, generated credentials, preflight checks. Added to Phase 1 and README.
- **2026-12-16** — recorded Galaxy A52 / Android 14 / One UI 6.1, consent confirmed, recording + style PDF received and stored under `samples/` (git-ignored), public repo created and README expanded.
- **2026-12-16** — installer spec expanded: community-scripts-style whiptail settings screen (CPU/RAM/swap/disk/storage/bridge/network/root auth/port/Tailscale), non-interactive overrides, portable core install for any Debian/Ubuntu host, Docker Compose later.
- **2026-12-18** — v0.3.6: Groq + OpenCode Go keys tested; `.env` locked down and verified git-ignored; OpenCode Go hard rule recorded (only `deepseek-v4.1-flash`, effort `high`/`max`). Phase 0 scripts added under `phase0/` (chunked Groq ASR, style-guided DeepSeek notes, Comfortaa `.docx` renderer).
- **2026-12-18** — v0.3.7: Phase 0 full run on the 13:57 sample. 2 silence-aligned chunks, 22.8 s Groq, 237.5 s DeepSeek `max` (28,630 completion incl. 25,038 reasoning), 5 sections, 6 terms, 4 flags, 1 Q&A, DOCX rendered. Outputs in `samples/phase0-output/` (git-ignored). Awaiting user quality review.
- **2026-12-21** — v0.3.8: user could not open `notes.docx`; verified the DOCX is valid OOXML (LibreOffice 24.2 opens it). Added `notes.html` (phone-friendly) and `notes.pdf` (4-page A4, embedded Comfortaa) to `render.py`; PDF step uses LibreOffice when present and skips gracefully otherwise. Installed LibreOffice Writer + fonts-comfortaa on the build box. Outputs regenerated; visual check done.
