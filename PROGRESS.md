# Action Recorder — Progress

Status: v0.3.9 — Phase 0 complete; quality-first multi-pass notes pipeline; user review pending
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
| 2026-12-21 | **Notes quality-first multi-pass pipeline:** analysis → compose draft → deterministic quality report (`quality.py`) → strict editor pass(es) → verify; final notes written by the model, never hand-patched | User feedback: old notes repeated the same names/authors and were poorly optimized; quality over speed; pipeline AI must write final notes |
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

- `PLAN.md` at v0.3.9; two apps, speaker labeling deferred, Phase 0 complete with a quality-first multi-pass notes pipeline.
- `phase0/` scripts: `common.py`, `transcribe.py`, `notes.py` (analysis → compose → quality report → editor → verify), `quality.py` (deterministic quality checks), `render.py`, `pipeline.py`, `style_guide.md`, `requirements.txt`, `README.md`.
- `.env` exists with mode 600 and is git-ignored; Groq and OpenCode Go keys tested; uploaded `keys.txt` deleted; no keys in git.
- Sample and style PDF are stored under `samples/` (git-ignored). Tools installed: ffmpeg, pandoc, pip, venv, requests, python-docx, python-dotenv, LibreOffice Writer 24.2, fonts-comfortaa.
- Phase 0 output is in `samples/phase0-output/` (git-ignored): `transcript.*`, `notes.analysis.json`, `notes.draft.json`, `notes.quality.draft.json`, `notes.edit1.json`, `notes.quality.edit1.json`, `notes.edit2.json`, `notes.quality.edit2.json`, `notes.json`, `notes.quality.json`, `notes.meta.json`, `notes.md`, `notes.html`, `notes.docx`, `notes.pdf`, `run.json`. Old single-pass notes are archived in `samples/phase0-output/v1/`.
- Groq ASR: 95 segments / 1074 words / 6460 chars; two silence-aligned chunks at 426.4 s + 410.4 s; 22.8 s wall; $0.
- Notes v2 (multi-pass, `deepseek-v4.1-flash` 1214, effort `max`):
  - analysis: 256.2 s, 43,698 completion tokens (35,978 reasoning), list cost $0.02626; 29 entities, 10 key points, 7 exam cues.
  - compose: 198.3 s, 32,992 completion (29,704 reasoning), list cost $0.02184; draft 6 sections / 30 bullets / 6 terms / 4 flags.
  - edit1 (selected): 573.7 s, 40,200 completion (37,576 reasoning), list cost $0.02419.
  - edit2: 246.7 s, 54,616 completion (51,983 reasoning), list cost $0.03427; not selected (first best kept; both score 0 under refined checker).
  - total notes: 1275.2 s (~21m15s), 39,762 prompt + 171,506 completion tokens (155,241 reasoning); Go billing $0; list cost $0.10657.
  - First analysis attempt hit the 48k token cap (`finish=length`) with truncated JSON; raised all stage budgets to 96k and reran successfully.
- Notes result v2: 5 sections, 23 body bullets, 3 terms, 4 exam flags (3 possible + 1 exclusion), 1 Q&A, 4 questions for teacher. Title: „Polský romantismus: Dziady a národní mesianismus“.
- Quality (refined `quality.py`): v1 old score 207 / 18 warnings (3 entity repetitions, 4 duplicate bullets, 1 repeated phrase, 2 summary issues, 8 term issues, 1 flag issue); v2 score 0 / 0 warnings (0 entity repetitions, 0 duplicate bullets, 0 repeated phrases, 0 summary/term/flag issues). Draft v2 score 44 (4 warnings) → editor score 0.
- Total Phase 0 fresh runtime: ASR 22.8 s + notes 1275.2 s + render 1.1 s ≈ 21m40s (old single-pass was ~4m20s; accepted per quality-over-speed requirement).
- Quality: transcript is coherent but rough (quiet/far-field audio); notes v2 are dense, non-repetitive, concept-only glossary, 4 quote-verified flags; user review pending.
- Proxmox host: PVE 9.3.1 (host packages current, kernel 7.0.14-36-pve); guests: 100 jellyfin, 101 homeassistant (VM), 102 nginxproxymanager, 103 adguard, 104 audiobookshelf, 105 n8n, 106 opencode. Exact `free -h` still pending for installer sizing.
- Phone: Samsung Galaxy A52, Android 14 / One UI 6.1. Android 14 FGS-mic rules apply.
- Consent: confirmed by user; still add recording indicator + consent record + retention policy.
- AAC ADTS support on the Samsung untested.
- Subject/teacher list still pending.

---

## 4. Next actions (ordered)

### Immediate

1. **Review new Phase 0 outputs** (`samples/phase0-output/notes.pdf`, `notes.html`, `notes.md`, `notes.docx`; old v1 for comparison in `samples/phase0-output/v1/`) and decide if quality is good enough for Phase 1.
2. If quality needs tuning: adjust prompts/style guide (ASR glossary, canonical name spelling, flag strictness) and rerun the pipeline; do not hand-edit final notes.
3. **Teacher/subject list** — needed for organization in the server/app.
4. **Proxmox `free -h`** — needed before writing/testing the installer.

### Phase 0 — quality spike

- [x] Convert the 15-min sample to 16 kHz mono FLAC.
- [x] Chunk at silence into 8–10 min pieces.
- [x] Transcribe with Groq `whisper-large-v3` (`language=cs`, `verbose_json`, word/segment timestamps).
- [x] Merge chunk offsets (silence-aligned cuts, no overlap).
- [x] Multi-pass notes: analysis pass (29 entities / 10 key points / 7 exam cues).
- [x] Compose draft in style (style guide + analysis + transcript).
- [x] Deterministic quality report (`quality.py`): repeated entities, duplicate bullets/phrases, summary/glossary/flag checks.
- [x] Editor pass(es) with quality report (2 rounds; edit1 selected; final notes written by model).
- [x] Verify: schema normalisation, verbatim exam-flag quote check, final quality report.
- [x] Quality score improved 207 → 0 (v1 → v2) under refined checker.
- [x] Render Markdown + HTML + DOCX + PDF with the styled renderer.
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
| 2026-12-18 | Notes v1 (single pass) | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 6460 chars transcript | 237.5 s | $0 Go; list $0.01724 | 4/5 — useful, style matches; user: repetition issues | 5 sections, 6 terms, 4 flags, 1 Q&A; 28,630 completion incl. 25,038 reasoning; v2 checker score 207 (18 warnings) |
| 2026-12-21 | Notes v2 analysis | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 6460 chars transcript | 256.2 s | $0 Go; list $0.02626 | — | 43,698 completion incl. 35,978 reasoning; 29 entities, 10 key points, 7 exam cues; first 48k-cap attempt truncated (`finish=length`) |
| 2026-12-21 | Notes v2 compose | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | analysis + transcript | 198.3 s | $0 Go; list $0.02184 | — | 32,992 completion incl. 29,704 reasoning; draft 6 sections / 30 bullets / 6 terms / 4 flags; score 44 (4 warnings) |
| 2026-12-21 | Notes v2 edit1 (selected) | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | transcript + draft + quality report | 573.7 s | $0 Go; list $0.02419 | 5/5 pending user review | 40,200 completion incl. 37,576 reasoning; 5 sections / 23 bullets / 3 terms / 4 flags; score 0 (0 warnings) |
| 2026-12-21 | Notes v2 edit2 | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | transcript + edit1 + report | 246.7 s | $0 Go; list $0.03427 | — | 54,616 completion incl. 51,983 reasoning; 5 sections / 22 bullets / 3 terms / 3 flags; score 0; not selected |
| 2026-12-21 | Notes v2 total | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 4 model calls | 1275.2 s | $0 Go; list $0.10657 | — | 39,762 prompt + 171,506 completion (155,241 reasoning) |
| 2026-12-18 | DOCX | styled `python-docx` renderer | — | 0.09 s | $0 | — | Comfortaa; A4; margins L/R/T/B 3.1/2.8/2.8/2.5 cm; hyphen bullets; underlined H1; title 24.5 pt, H1 19.5 pt, body 13.5 pt |
| 2026-12-21 | PDF | LibreOffice 24.2 from DOCX | 4 pages | 1.1 s | $0 | — | A4 595.3×841.9 pt; embeds Comfortaa-Regular + Comfortaa-Bold; text extractable; phone-friendly fallback |
| — | Czech ASR | ElevenLabs Scribe v3 (optional comparison) | 15 min | — | ~$0.05 | — | not run |

### Phase 0 quality observations

- **v1 feedback (user):** notes repeated the same names/authors and works across sections, summary, glossary and flags; glossary duplicated body bullets; some exam flags were weak. Quality score 207 / 18 warnings under the refined checker.
- **v2 result:** score 0 / 0 warnings — 5 sections, 23 bullets (vs 37 in v1), 3 concept-only terms (vs 6 including works), 3 synthesized summary bullets, 4 quote-verified flags (3 possible + 1 exclusion), 1 Q&A, 4 teacher questions. No duplicate bullets, no repeated phrases, no entity repetition across sections, no summary/glossary/flag issues.
- **Editor effect:** draft score 44 (4 warnings) → editor score 0. Edit1 was selected; edit2 also scored 0 under the refined checker but the first best was kept.
- **Quality checker refinement:** entity repetition now counts only the same person/work/concept/event explained in ≥2 sections (country names and same-section mentions are not flagged), which avoids false-positive retry rounds.
- **Cost/time tradeoff:** ~21m15s and 4 model calls at `reasoning_effort=max` (171,506 completion tokens incl. 155,241 reasoning; Go billing $0, list cost $0.10657) vs 237.5 s / $0.01724 single pass. Accepted per "quality over speed".
- **Budget:** all passes use 96k `max_tokens`; the 48k analysis attempt was truncated mid-reasoning.
- **Remaining caveats:** transcript is still rough (quiet/far-field audio); some minor wording/ASR interpretation choices may need user review; flags are quote-verified but still require human confirmation. Final notes content is written by the model editor pass, never hand-edited.
- Hard rule honored: only `opencode-go/deepseek-v4.1-flash` at `reasoning_effort=max`; no other OpenCode Go model was called.

### Phase 0 quality checklist

- [x] Czech diacritics and punctuation in notes (transcript has ASR errors).
- [ ] Technical terms / names fully accurate — transcript rough; user review.
- [x] Timestamps present and aligned by chunk design.
- [x] Chunk seams: silence-aligned at 426.4 s; no overlap.
- [x] Notes structure matches own notes — user review pending.
- [x] No repeated entity across sections; no duplicate bullets/phrases; glossary concepts only (v2 score 0).
- [x] Exam flags have quotes/timestamps; quotes verified against transcript; weak flags dropped.
- [x] Q&A section is useful, not noisy (1 item).
- [x] DOCX opens cleanly in LibreOffice 24.2 (converted to 4-page PDF); user-device check via PDF/HTML.
- [x] PDF opens on phone/any viewer with Comfortaa embedded.
- [x] Groq limits/cost confirmed.
- [x] Transcript is useful even without speaker labels — rough but usable.

---

## 6. Open questions

1. **Phase 0 v2 review:** approve the new notes quality for Phase 1? Anything to tune (density vs coverage, flag strictness, ASR glossary)?
2. **Teacher/subject list** for app organization.
3. **Proxmox host:** `free -h`; confirm 2 vCPU / 2 GB + 2 GB swap fits alongside current guests.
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
- **2026-12-21** — v0.3.9: rebuilt notes generation as a quality-first multi-pass pipeline (`phase0/notes.py` + new `phase0/quality.py`): analysis (29 entities / 10 key points / 7 exam cues) → compose draft → deterministic quality report → editor pass(es) → verify. Raised stage budgets to 96k after 48k analysis truncation. New notes: 5 sections, 23 bullets, 3 concept terms, 4 verified flags, 1 Q&A; quality score 207 → 0 vs v1 (0 warnings/duplicates/entity repetitions/phrases). Total 1275.2 s, 171,506 completion tokens incl. 155,241 reasoning, Go billing $0 (list $0.10657). Old v1 archived in `samples/phase0-output/v1/`. PLAN/README/style guide updated. Final notes content written by model editor pass, not hand-edited. Awaiting user review.
