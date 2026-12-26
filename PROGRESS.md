# Action Recorder — Progress

Status: v0.8.1 — Phase 0 approved; Phase 1 server/worker/UI/installers built, hardened & tested (20 tests, real 14-min e2e); Android source + debug APK v1.0.2 built & verified (device runtime test + real Proxmox install pending)
Last updated: 2026-12-22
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
| 2026-12-18 | **OpenCode Go hard rule:** only `deepseek-v4.1-flash` (1214); `reasoning_effort` = `high` or `max` (extended 2026-12-21 to `low`/`high`/`max`); never any other OpenCode Go model | User requirement; no fallback to other models from that key |
| 2026-12-21 | **Notes quality-first multi-pass pipeline:** analysis → compose draft → deterministic quality report (`quality.py`) → strict editor pass(es) → verify; final notes written by the model, never hand-patched | User feedback: old notes repeated the same names/authors and were poorly optimized; quality over speed; pipeline AI must write final notes |
| 2026-12-21 | **Pure notes in a year document:** remove Q&A/questions/glossary; one big doc per year with bigger themes (e.g. Romantismus), lectures merge into their theme; each theme ends with `Shrnutí` and a single `K testu` section (bude / nebude u testu) last | User requirement: pure výpisky built across lectures, exam info once at end of each tested theme |
| 2026-12-21 | **Web fact-check** via Wikipedia (cs/en) + DuckDuckGo fallback (parallel, cached); model only corrects obvious ASR/name/date errors, sources stay in `factcheck.json` | User: fact-check inconsistencies using web search / verified sources |
| 2026-12-21 | **Audio loudness:** two-pass loudnorm to ≈ −14 LUFS (TP ≤ −1.5 dBTP), 16 kHz mono FLAC; log source/normalized LUFS | User: quiet audio should be louder for the AI |
| 2026-12-21 | **Speed:** target ~10–12 min/lecture without quality loss; allowed efforts `low`/`high`/`max` (default `high`); keep `deepseek-v4.1-flash`, ask/tell before any model change | User: 21 min too long; model can take more time but optimize; low effort allowed; free OpenCode Go model only after asking |
| 2026-12-22 | **Yearly subject documents:** one persistent document per **year + subject** (e.g. `Čeština 2026`) with bigger themes; each new lecture is merged by the AI into its existing theme doc (not a separate doc per lecture); theme versions kept for rollback | User: lectures should build on top of existing docs; yearly docs not by lecture |
| 2026-12-22 | **Exam review only at end of whole theme:** single `K testu` section (`bude` / `nebude u testu`) last in each theme, expanded/deduped as lectures arrive; per-lecture cues internal only | User: test review only at end of the whole téma, AI expands it as lectures go by |
| 2026-12-22 | **Hodiny tab:** separate per-subject chronological list of individual lectures; each shows finalized pure lecture notes only (no exam/test section, no theme summary, no merged content) so the previous lecture can be reviewed before the next one | User: separate tab with notes by lecture sorted by předmět without test/extra stuff |
| 2026-12-09 | Style: style guide + template + 1–2 short excerpts | More reliable than cloning from few samples |
| 2026-12-09 | Exam flags: explicit cues + repetition, quote + timestamp, human-confirmed | Avoid invented exam predictions |
| 2026-12-09 | Organization: **year + subject + bigger theme** (teacher metadata; main teacher only) | Matches how lectures are reviewed; one yearly doc per year+subject |
| 2026-12-22 | **Phase 0 v3 approved by user** (pure notes, year/theme doc, summary + single K testu at end) | Ready to start Phase 1 build |
| 2026-12-22 | **Subject/teacher seed list received** from school app: 14 subjects (PLAN Appendix A); when multiple teachers are listed, keep only the **main/first teacher** — others are speakers/labs and ignored | User: other teachers are speakers or labs; no notes there |
| 2026-12-22 | **Tailscale runs on the Proxmox host**; host `tailscale serve` proxies HTTPS to the LXC (`http://<lxc-ip>:8000`); no Tailscale inside LXC, no `/dev/net/tun` | User confirmed Tailscale is on host |
| 2026-12-26 | **Superseded network decision: no Tailscale Serve / built-in HTTPS.** The service is plain HTTP on the LXC LAN IP:port (`http://192.168.x.x:8000`); the user fronts it with their own reverse proxy + HTTPS certificate. Installer Tailscale Serve removed; Uvicorn trusts proxy headers (`--proxy-headers --forwarded-allow-ips=*`); Android defaults LAN/private hosts to `http://` and public hostnames to `https://` | User already has own proxy/cert and wants the server side simplified |
| 2026-12-22 | **Custom TUI installer:** user sets all homelab values themselves (CT ID, hostname, CPU/RAM/swap/disk, storage, bridge, network, root auth, port, host Tailscale Serve); defaults are suggestions only | User: values set according to homelab by user |
| 2026-12-22 | **Seed only 2026** for now; recording starts by selecting the **předmět**, which routes the lecture into that year+subject document; docs stored on homelab filesystem and accessed by the app via API | User: seed only 2026; lectures picked by selecting subject when starting audio; docs on homelab |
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

- `PLAN.md` at v0.8.1; two apps, speaker labeling deferred, **Phase 0 approved** (2026-12-22), **Phase 1 server/worker/UI/installers built, hardened & tested**, **Android debug APK v1.0.2 built & verified** (2026-12-26). The homelab service is plain HTTP on the LXC LAN IP:port for use behind the user's own reverse proxy/HTTPS certificate (no Tailscale Serve / built-in HTTPS). Plan includes yearly **year+subject** documents built incrementally by AI merge (versioned/rollback), theme-level `Shrnutí` + single `K testu` at the end expanded as lectures arrive, and a separate **Hodiny** tab with per-lecture pure notes only, grouped by subject.
- Subject/teacher seed list received from the school app (14 subjects, PLAN Appendix A). Rule: when multiple teachers are listed, keep only the main/first teacher; other teachers are speakers/labs and are ignored. Seed only year **2026**.
- Recording flow: user selects the **předmět** when starting the recording; that routes the lecture into the matching year+subject document. Bigger theme is auto-suggested from the transcript and confirmed/edited in the review UI before merge.
- Documents live on the homelab filesystem (`/var/lib/lecture-notes/documents/...`) with SQLite metadata; web UI and Android app access them via the REST API.
- Network (2026-12-26): service serves plain HTTP on the LXC LAN IP:port (`http://192.168.x.x:8000`); the user's own reverse proxy terminates HTTPS with their own certificate. Installer is a custom TUI where the user sets all homelab values; no host-specific values hard-coded.
- Phase 0 CLI stores `lecture.json` from the compose draft and the merged theme doc; the Phase 1 server stores the finalized per-lecture pure-notes snapshot for the Hodiny tab + immutable theme versions with rollback (editor pass outputs both `lecture_sections` and merged theme `sections`/`summary`/`exam`).
- `phase0/` scripts: `common.py`, `transcribe.py`, `notes.py` (analysis → factcheck → compose → quality → editor merge → verify), `quality.py` (deterministic checks), `factcheck.py` (web fact-check), `render.py`, `pipeline.py`, `style_guide.md`, `requirements.txt`, `README.md`.
- `.env` exists with mode 600 and is git-ignored; `OPENCODE_MODEL=deepseek-v4.1-flash`, `OPENCODE_REASONING_EFFORT=high`, `AUDIO_TARGET_LUFS=-14`; keys tested; no keys in git.
- Sample and style PDF are stored under `samples/` (git-ignored). Tools installed: ffmpeg, pandoc, pip, venv, requests, python-docx, python-dotenv, LibreOffice Writer 24.2, fonts-comfortaa.
- Phase 0 output is in `samples/phase0-output/` (git-ignored): `transcript.*`, `notes.analysis.json`, `factcheck.json` + `factcheck.cache.json`, `lecture.json`, `notes.draft.json`, `notes.quality.draft.json`, `notes.edit1.json`, `notes.quality.edit1.json`, `notes.json` (merged theme doc), `year.json` (year doc), `notes.meta.json`, `notes.md`, `notes.html`, `notes.docx`, `notes.pdf`, `run.json`. Older versions archived in `samples/phase0-output/v1/` and `v2/`.
- Groq ASR: 95 segments / 1074 words / 6460 chars; two silence-aligned chunks at 426.4 s + 410.4 s; 22.8 s wall; $0. (Existing transcript came from the old −16.6 LUFS audio; the new normalization was verified separately below.)
- Notes v3 (pure notes + year/theme doc, all stages effort `high`):
  - analysis: 133.3 s, 4,181 prompt + 23,557 completion tokens (18,562 reasoning), list cost $0.01476; 25 entities, 5 definitions, 5 exam cues.
  - factcheck: 14 queries in 6.35 s, verified context 10,808 chars (Wikipedia cs/en + DuckDuckGo fallback, cached).
  - compose: 27.3 s, 15,166 prompt + 4,964 completion (2,305 reasoning), list cost $0.00525; draft 7 sections / 38 bullets / 4 flags, quality score 113 (9 warnings: 8 entity reps, 1 duplicate bullet, 2 repeated phrases).
  - edit1 (selected): 121.8 s, 15,222 prompt + 18,123 completion (15,651 reasoning), list cost $0.01316; final theme 4 sections / 37 bullets / 4 summary bullets / exam 3+1, quality score 0 (0 warnings). Edit2 skipped by quality gate.
  - total notes: 288.9 s (~4m49s), 34,569 prompt + 46,644 completion tokens (36,518 reasoning); Go billing $0; list cost $0.033172.
- Output document: year `Čeština 2026` → theme `Romantismus` → 4 sections (Listopadové povstání a velká emigrace; Rusko-polské antagonismy; Adam Mickiewicz; Dziady a národní mesianismus) → `Shrnutí` (4 bullets) → `K testu` (bude 3, nebude 1). PDF is 3 A4 pages with embedded Comfortaa Regular/Bold.
- Quality v3: 0 warnings / 0 duplicate bullets / 0 entity repetitions across sections / 0 repeated phrases; no Q&A, no questions-for-teacher, no glossary sections. Draft 113 → final 0.
- Fact-check corrections applied via pipeline (examples): „Lothar Weyand“ → Lord Byron / Childe Haroldova pouť, „Krimská válka“ → krymská válka, „oddíly“ → odbočky, „Komráda Valenzova“ → Konrad Wallenrod, „Pán Tadeáš“ → Pan Tadeusz; sources in `factcheck.json`. Some naming choices may still need review (e.g. notes use „Frédéric Chopin“ while cs Wikipedia title is „Fryderyk Chopin“).
- Audio loudness: two-pass loudnorm target −14 LUFS; verified on the sample: −31.2 LUFS → −14.8 LUFS in 31.9 s, no clipping; new runs store `source_lufs` / `normalized_lufs` in `transcript.json`.
- Speed: notes pipeline went from 1275.2 s (~21m15s) at `max` to 288.9 s (~4m49s) at `high` with quality score 0 — well inside the 10–12 min target. Model unchanged (`deepseek-v4.1-flash`); allowed efforts low/high/max; default `high`.
- Proxmox host: PVE 9.3.1 (host packages current, kernel 7.0.14-36-pve); guests: 100 jellyfin, 101 homeassistant (VM), 102 nginxproxymanager, 103 adguard, 104 audiobookshelf, 105 n8n, 106 opencode. Exact `free -h` still pending for installer sizing.
- Phone: Samsung Galaxy A52, Android 14 / One UI 6.1. Android 14 FGS-mic rules apply.
- Consent: confirmed by user; still add recording indicator + consent record + retention policy.
- AAC ADTS support on the Samsung untested.
- Bigger themes are auto-suggested from the transcript and confirmed in the review UI (subject is chosen at recording start).

---

## 4. Next actions (ordered)

### Immediate

1. **Install on the real Proxmox host** with a throwaway CT: verify the whiptail TUI, host `tailscale serve`, systemd services (`lecture-notes-web`, `lecture-notes-worker`), seeded subjects/admin/device token, and `scripts/update.sh`. Check `free -h` first to confirm sizing.
2. **Sideload `android/ActionRecorder-debug.apk` on the Galaxy A52** and run real-device tests: 2 h screen-off/Doze, call interruption, ADTS vs M4A fallback, offline upload queue/retry, playback, notes/Výpisky/Hodiny; fix any runtime findings.
3. **Process one real 90-minute lecture** through the server worker to validate chunked analysis map-reduce/merge and yearly-doc rebuild on real far-field audio.
4. **Put fresh keys into `/etc/lecture-notes.env` on the homelab** (create a long-lived OpenCode Go key; only `deepseek-v4.1-flash`) and test phone → Tailscale → server → worker end-to-end.
5. Decide optional items: email `.docx`, audio retention, ntfy, Proxmox backups.

### Phase 0 — quality spike

- [x] Convert the 15-min sample to 16 kHz mono FLAC; new two-pass loudnorm target −14 LUFS verified (−31.2 → −14.8 LUFS).
- [x] Chunk at silence into 8–10 min pieces.
- [x] Transcribe with Groq `whisper-large-v3` (`language=cs`, `verbose_json`, word/segment timestamps).
- [x] Merge chunk offsets (silence-aligned cuts, no overlap).
- [x] Multi-pass pure notes: analysis (25 entities / 5 definitions / 5 exam cues) → web factcheck (14 queries, 6.35 s) → compose draft → quality report → editor merge → verify.
- [x] Pure notes output: no Q&A / questions-for-teacher / glossary; inline definitions only.
- [x] Year document + bigger themes; theme merge path implemented; theme-level `Shrnutí` and one `K testu` section last.
- [x] Web fact-check via Wikipedia/DuckDuckGo with cached sources in `factcheck.json`.
- [x] Quality score 113 → 0; final 0 warnings, 0 duplicates, 0 entity repetitions, 0 repeated phrases.
- [x] Speed: 4m49s at `high` effort (vs 21m15s at `max`), quality preserved.
- [x] Render Markdown + HTML + DOCX + PDF (3 pages, Comfortaa embedded).
- [x] Record timings/costs in the benchmark log.
- [x] Judge Czech quality, pure-notes content, theme doc, exam section — **user approved 2026-12-22**.

### Then

- [x] Scaffold `server/` (FastAPI, SQLite, worker, web UI) with yearly subject documents (`year_documents`, `themes`, `theme_versions`), AI incremental theme merge, `Hodiny` per-lecture review tab, and finalized per-lecture pure-note snapshots.
- [x] Update the notes editor pass to output both finalized per-lecture pure notes (Hodiny tab) and the merged theme doc; keep theme version history/rollback.
- [ ] Deploy the LXC + host Tailscale Serve (`tailscale serve --bg http://<lxc-ip>:8000` on the Proxmox host) — installers are written, shellcheck-clean and dry-run/portable tested; real Proxmox CT install still pending.
- [x] Build upload + review queue + notes + DOCX (server tests + 14-min e2e passed).
- [x] Write the universal installer: `scripts/ct/lecture-notes.sh` (Proxmox TUI: CPU/RAM/swap/disk/network etc.), `scripts/install/lecture-notes-install.sh` (works on plain Debian/Ubuntu), `scripts/update.sh` (shellcheck 0.10.0 + bash -n clean; CT/portable/update dry-runs exit 0; portable real install tested in a temp prefix). Still to test on a throwaway CT on the Proxmox host and a disposable Debian VM/CT.
- [x] Build the Android recorder and upload queue (source complete; debug APK v1.0.2 built 2026-12-26 at `android/ActionRecorder-debug.apk`, 36.29 MB; real-device testing pending).
- [x] Add the thin phone notes/transcript viewer (Výpisky + Hodiny with previous-lecture shortcut in app source/APK; runtime verification pending).
- [ ] Only then consider optional diarization.

---

## 5. Benchmark log

| Date | Test | Provider/model | Audio | Wall time | Cost | Quality (1–5) | Notes |
|---|---|---|---:|---:|---:|---:|---|
| 2026-12-18 | Czech ASR | Groq `whisper-large-v3` | 13:57 (2 chunks) | 22.8 s | $0 | 3/5 — rough but usable | 95 segments / 1074 words / 6460 chars; quiet far-field; silence-aligned cuts at 426.4 s |
| 2026-12-18 | Notes v1 (single pass) | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 6460 chars transcript | 237.5 s | $0 Go; list $0.01724 | 4/5 — useful; user: repetition issues | 5 sections, 6 terms, 4 flags, 1 Q&A; 28,630 completion incl. 25,038 reasoning; v2 checker score 207 (18 warnings) |
| 2026-12-21 | Notes v2 (multi-pass max) | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **max** | 6460 chars transcript | 1275.2 s | $0 Go; list $0.10657 | 5/5 pending | 4 calls: analysis 256.2 s, compose 198.3 s, edit1 573.7 s, edit2 246.7 s; 171,506 completion incl. 155,241 reasoning; quality 44 → 0 |
| 2026-12-21 | Notes v3 analysis | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **high** | 6460 chars transcript | 133.3 s | $0 Go; list $0.01476 | — | 23,557 completion incl. 18,562 reasoning; 25 entities, 5 definitions, 5 exam cues |
| 2026-12-21 | Web factcheck | Wikipedia cs/en + DuckDuckGo fallback | 14 queries | 6.35 s | $0 | — | 14 queries, 10,808 chars verified context, cached; sources in `factcheck.json` |
| 2026-12-21 | Notes v3 compose | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **high** | analysis + factcheck + transcript | 27.3 s | $0 Go; list $0.00525 | — | 4,964 completion incl. 2,305 reasoning; draft 7 sections / 38 bullets / 4 flags; quality score 113 (9 warnings) |
| 2026-12-21 | Notes v3 edit1 (selected) | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **high** | transcript + existing theme + draft + report | 121.8 s | $0 Go; list $0.01316 | 5/5 pending user review | 18,123 completion incl. 15,651 reasoning; final 4 sections / 37 bullets / 4 summary / exam 3+1; quality score 0; edit2 skipped |
| 2026-12-21 | Notes v3 total | DeepSeek V4.1 Flash **1214** via OpenCode Go, effort **high** | 3 model calls + web factcheck | 288.9 s | $0 Go; list $0.033172 | — | 34,569 prompt + 46,644 completion (36,518 reasoning) |
| 2026-12-21 | Audio loudness | ffmpeg two-pass loudnorm | 13:57 sample | 31.9 s | $0 | — | −31.2 LUFS → −14.8 LUFS, target −14, true peak ≤ −1.5 dBTP, 16 kHz mono FLAC |
| 2026-12-18 | DOCX | styled `python-docx` renderer | — | 0.09 s | $0 | — | Comfortaa; A4; margins L/R/T/B 3.1/2.8/2.8/2.5 cm; hyphen bullets; underlined headings; title 24.5 pt, H1 19.5 pt, body 13.5 pt |
| 2026-12-21 | PDF | LibreOffice 24.2 from DOCX | 3 pages | 1.1 s | $0 | — | A4; embeds Comfortaa-Regular + Comfortaa-Bold; text extractable; phone-friendly fallback |
| — | Czech ASR | ElevenLabs Scribe v3 (optional comparison) | 15 min | — | ~$0.05 | — | not run |

### Phase 0 quality observations

- **v3 output is pure notes:** no Q&A, no questions-for-teacher, no glossary section; definitions are inline. Theme doc ends with `Shrnutí` (4 bullets) and one consolidated `K testu` section (bude 3 + nebude 1) last.
- **v3 quality score 0:** 0 warnings, 0 duplicate bullets, 0 entity repetitions across sections, 0 repeated phrases. Draft score 113 (9 warnings) → editor score 0. Edit2 skipped by the quality gate.
- **Speed:** 288.9 s (~4m49s) at `high` effort vs 1275.2 s (~21m15s) at `max` in v2 — 4.4× faster, quality preserved. 3 model calls + 6.35 s web factcheck.
- **Factcheck:** 14 Wikipedia/DuckDuckGo queries in 6.35 s (cached); corrected ASR names/titles (Lord Byron, Childe Haroldova pouť, krymská válka, odbočky, Konrad Wallenrod, Pan Tadeusz). Sources in `factcheck.json`; not rendered into notes.
- **Loudness:** two-pass loudnorm lifts quiet audio for ASR: −31.2 → −14.8 LUFS (target −14), no clipping; LUFS logged in transcript for new runs.
- **Remaining caveats:** transcript still rough (quiet/far-field audio); some model wording choices may need user review (e.g. „Frédéric Chopin“ vs cs Wikipedia „Fryderyk Chopin“, summary bullets end with periods); theme-merge path is implemented but only single-lecture sample was available to test; final notes content written by model editor pass, never hand-edited.
- Hard rule honored: only `opencode-go/deepseek-v4.1-flash`, effort `high`; no other OpenCode Go model called.

### Phase 0 quality checklist

- [x] Czech diacritics and punctuation in notes (transcript has ASR errors).
- [ ] Technical terms / names fully accurate — transcript rough; user review.
- [x] Timestamps present and aligned by chunk design.
- [x] Chunk seams: silence-aligned at 426.4 s; no overlap.
- [x] Pure notes structure matches own notes (no meta sections inside body) — user review pending.
- [x] No repeated entity across sections; no duplicate bullets/phrases (v3 score 0).
- [x] Theme-level summary at end; single exam section at end of theme.
- [x] Exam flags have quotes/timestamps; quotes verified against transcript; weak flags dropped.
- [x] Year/theme document structure + renderer; PDF 3 pages with Comfortaa embedded.
- [x] DOCX opens cleanly in LibreOffice 24.2; PDF/HTML available for phone.
- [x] Groq limits/cost confirmed.
- [x] Audio loudness normalization verified.
- [x] Transcript is useful even without speaker labels — rough but usable.

---

## 6. Open questions

**Resolved 2026-12-22:** Phase 0 approved; year+subject granularity; Hodiny pure notes only; subject/teacher seed list (PLAN Appendix A, main teacher only); custom TUI installer where user sets values; Tailscale on Proxmox host; seed only 2026; subject selected at recording start routes to year+subject doc; docs stored on homelab filesystem and accessed via API.

Still open:

1. **Proxmox host:** `free -h`; confirm 2 vCPU / 2 GB + 2 GB swap fits alongside current guests (PVE 9.3.1 known); real throwaway-CT install + host Tailscale Serve still pending.
2. **Email `.docx`** required, or is web/app enough?
3. **Audio retention:** keep for playback or delete after notes?
4. **AAC ADTS support** on the Galaxy A52 — test with the built debug APK.
5. **Sideload APK only?** Debug APK is built and included; decide whether a release-signed APK is ever needed.
6. **Consent/school policy:** consent confirmed; confirm retention/deletion expectations and whether classmates appear.
7. **OpenCode key expiry:** the current key is 30-day; create a fresh long-lived key on the LXC later.
8. **Real 90-minute lecture:** validate chunked map-reduce analysis/merge end-to-end on real audio (only the 14-min sample has been processed so far).
9. **Android runtime:** APK is compiled/signed/static-verified only; no emulator/device test yet (recording, ADTS fallback, upload queue, playback, notes viewer).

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
- **2026-12-21** — v0.3.9: rebuilt notes generation as a quality-first multi-pass pipeline (`phase0/notes.py` + new `phase0/quality.py`): analysis (29 entities / 10 key points / 7 exam cues) → compose draft → deterministic quality report → editor pass(es) → verify. Raised stage budgets to 96k after 48k analysis truncation. New notes: 5 sections, 23 bullets, 3 concept terms, 4 verified flags, 1 Q&A; quality score 207 → 0 vs v1. Total 1275.2 s, 171,506 completion tokens incl. 155,241 reasoning, Go billing $0 (list $0.10657). Old v1 archived in `samples/phase0-output/v1/`. PLAN/README/style guide updated. Final notes content written by model editor pass, not hand-edited. Awaiting user review.
- **2026-12-21** — v0.4.0: pure notes in a year document with bigger themes (`year.json`, `notes.json` theme doc, `lecture.json`); removed Q&A/questions-for-teacher/glossary from output; theme-level `Shrnutí` and single `K testu` section last; editor merge path for adding lectures to an existing theme; web fact-check (`phase0/factcheck.py`, Wikipedia cs/en + DuckDuckGo, cached, sources in `factcheck.json`); two-pass loudnorm target −14 LUFS (sample −31.2 → −14.8); speed optimized to 288.9 s (~4m49s) at `high` effort (3 calls, 34,569 prompt + 46,644 completion incl. 36,518 reasoning, Go $0, list $0.033172), quality 113 → 0; output 4 sections / 37 bullets / 4 summary / exam 3+1, 3-page PDF. `.env` effort set to `high`, `AUDIO_TARGET_LUFS=-14`; docs updated. Awaiting user review.
- **2026-12-22** — v0.4.1: plan updated with yearly **year+subject** documents (AI merges each new lecture into its existing theme, versioned with rollback; never per-lecture docs), theme-only exam review (`K testu`) at the end of each theme expanded as lectures arrive, and a separate **Hodiny** tab grouped by subject with per-lecture pure notes only (no exam/test/summary/merged content) for reviewing the previous lecture. Added data-model tables (`lecture_notes`, `lecture_exam_flags`, `year_documents`, `themes`, `theme_versions`, `theme_lectures`), storage layout, API endpoints, UI views, phases, and risks (merge drift/rollback, theme growth, view separation). No code changes yet; Phase 1 implementation items noted.
- **2026-12-22** — v0.4.2: final end-to-end plan review. Fixed contradictions/outdated bits: removed leftover Q&A/student-question section references; updated architecture diagram/storage path to `documents/` + `lectures/`; `subjects.glossary` → `keyterms`; aligned chunking rules with the implemented silence-aware/no-overlap cuts; clarified OpenCode fallback (stop/report, no automatic model switch); added optional LibreOffice+fonts for PDF in installer; API `POST /api/lectures` includes year + bigger theme; documented that 90-min chunked map-reduce is not yet implemented/tested (Phase 1), as are the finalized per-lecture snapshot for Hodiny and theme version history; added risk for long-lecture map-reduce; refreshed open questions to current facts (PVE 9.3.1 + guest list, keys/device/sample/style/consent confirmed) and success criteria. Plan is ready for Phase 1.
- **2026-12-22** — v0.5.0: user answers processed — **Phase 0 v3 approved**; year+subject granularity and Hodiny pure-notes-only confirmed; subject/teacher seed list received (14 subjects, PLAN Appendix A; when multiple teachers listed, keep only the main/first teacher, others are speakers/labs and ignored); **Tailscale confirmed on the Proxmox host** (host `tailscale serve` → LXC:8000, no Tailscale/`/dev/net/tun` in LXC); custom TUI installer confirmed (user sets all homelab values themselves). Updated PLAN (network/installer/Tailscale sections, open questions, Appendix A, Phase 0 approved), README (host Tailscale diagram/stack), PROGRESS. **Ready for Phase 1 big build.**
- **2026-12-22** — v0.5.1: seed only **2026** confirmed; recording starts by selecting the **předmět**, routing the lecture into that year+subject document; theme auto-suggested from transcript + confirmed in review UI; documents stored on homelab filesystem and accessed by app via REST API. Open questions reduced; plan ready for Phase 1 build.
- **2026-12-22** — v0.7.0: **Android debug APK built & verified on the main PC** — installed Eclipse Temurin JDK 17.0.21.1+2 and Android SDK platform 35 / build-tools 35.0.0 locally; built via an ASCII-only directory junction (AGP rejects the non-ASCII repo path `Kódování`) → `BUILD SUCCESSFUL` (38 tasks, 3m35s) with no Kotlin compile errors (only deprecation/opt-in warnings); rebased onto remote `e94bb90` (kept its `AppRepository.kt` seed-subject retry fix) and rebuilt incrementally (56s). `android/ActionRecorder-debug.apk` = 38,164,164 bytes (36.40 MB), SHA-256 `D6FE1F50A513F92D19976568D352B60257A2FD9427F9F2C73EBD4FD14F063DB9`, package `com.surfy.actionrecorder` 1.0.0 (1), minSdk 29 / targetSdk 35, debug-signed (v2), permissions/launcher verified with `aapt2`/`apksigner`; APK included in the repo for sideloading. Final verification: server tests **12 passed** (PDF download test made conditional on LibreOffice; graceful 404 otherwise), `py_compile` on 23 files OK, `bash -n` + `shellcheck 0.10.0` clean on all 3 scripts (fixed 3 SC2015 info notes in CT root-auth helpers and install/update archive checks), CT/portable/update dry-runs exit 0. Docs updated (PLAN v0.6.0, README, android/server/scripts READMEs). Caveats: APK not runtime-tested on a phone; real Proxmox CT install + host Tailscale Serve still pending; real 90-min lecture map-reduce not yet validated; LibreOffice is absent on this PC (PDF path tested earlier on the homelab, skipped gracefully here).
- **2026-12-22** — **v0.8.0: pre-test hardening pass (server + installers + Android).** Independent read-only audits of Android and server/installers found real setup/runtime bugs; all critical/high items fixed:
  - **Server/install:** fixed critical fresh-install crash where `python-dotenv` tried to open `/etc/lecture-notes.env` (0600 root:root) as the `lecture` service user (now catches `OSError`; systemd already injects env). Installer now chowns before starting services, enables + restarts units on rerun, preserves unmanaged env keys (e.g. `LECTURE_NOTES_FACTCHECK`, upload limit, custom base URL), validates ranges, checks web health (`/api/health` now returns HTTP 503 when the DB is down) + worker active. `update.sh` rewrites systemd units and fails on health/worker failure. CT wrapper: safe `BASH_SOURCE` under `curl | bash`, traps for temp key/script/env files (0600), Debian 12/13 template fallback, no nameserver override in DHCP, only persists a real public URL, DHCP+Tailscale warning. `config.py`/`common.py` tolerate unreadable env files; `AUDIO_TARGET_LUFS=` empty no longer crashes import.
  - **Server/pipeline:** `POST /api/lectures` now honors `Idempotency-Key` (new nullable unique column + Alembic migration `b2f4c8d1a9e7`), `complete` is idempotent (active/done returns existing job), zero-byte uploads rejected, upload temp cleanup, web `/lectures/{id}/notes.docx` route fixed (was hitting device-auth API), `/audio` concatenates all segments on demand, admin password change form, runtime settings flags, login/lecture auto-refresh. Moving the sole lecture out of a theme now detaches `LectureNote`/`Lecture` FKs before deleting the old theme; theme edit during a running job queues a follow-up and worker no longer overwrites externally changed `theme_id`. Audio concat uses `filter_complex` (handles mixed ADTS/M4A/sample rates); loudnorm handles silent/`-inf` input; ffmpeg runs have timeouts; transcription chunk cache is reused on reprocess (`force=False`), normalized/chunk temp files are cleaned; PDF uses a per-run LibreOffice profile and removes stale PDFs when conversion is skipped; `_clean_inline` keeps multiple balanced bold pairs; render tests added.
  - **Android (v1.0.1, versionCode 2):** fixed stop/start race (`stopping` state keeps UI active until finalization; mutex serializes segment saves), FGS `startForeground` before early exits, unexpected `onDestroy` marks interrupted, seed mic-silenced state. Fixed retry dead ends (server processing error → reprocess; zero-segment lecture keeps error), explicit Save/"Odeslat vše" retries failed segments, `SettingsRepository` handles invalidated Keystore with fallback prefs, connection test now authenticated (`/api/health` + `/api/subjects`) without persisting, onboarding has server URL/token step, seed year read from `/api/health`, naive server timestamps parsed as UTC, remote `duration=0` no longer overwrites local duration, stale `serverId` 404 resets and re-uploads all segments, startup recovery grace window, `LectureDetailViewModel` error polling fixed, Hodiny lists/siblings filtered to done lectures, document load race fixed, double-tap start guard + `RecordingService.start` exception handling.
  - **Evidence:** server tests **20 passed** (added idempotency-key, sole-theme move FK, health 503, config permission, silent-audio loudnorm, mixed ADTS/M4A concat, render bold tests); `py_compile` all Python OK; `bash -n` + default `shellcheck` clean (0 findings) on all 3 scripts; CT (`curl | bash` style) / portable / update dry-runs exit 0; real portable rerun preserved custom env keys and 0600 env/0750 data perms; unprivileged import with 0600 `/etc/lecture-notes.env` verified; **APK v1.0.1 rebuilt** (`BUILD SUCCESSFUL` 53s incremental on Ubuntu 24.04 / JDK 17 / Android SDK 35, no compile errors), 38,745,852 bytes (36.95 MB), SHA-256 `c91978537dacc14451c9705c1a5c31b8ee58b35b82470b7b8ea018de9a5bf802`, package `com.surfy.actionrecorder` 1.0.1 (2), v2 debug-signed, permissions verified. Still pending: real device runtime test, real Proxmox CT install, real 90-min lecture.

- **2026-12-26** — **v0.8.1: simplified server networking (no built-in HTTPS / Tailscale).** Removed host Tailscale Serve detection/TUI option/configuration/warnings from `scripts/ct/lecture-notes.sh` (menu renumbered, optional `PUBLIC_URL` display override); the installer now just prints/stores the plain HTTP LAN URL (`http://<lxc-ip>:8000`). Portable installer + `update.sh` systemd units run Uvicorn with `--proxy-headers --forwarded-allow-ips=*`; the web login cookie is marked `Secure` when the reverse proxy terminates HTTPS (`X-Forwarded-Proto: https`). Docs/READMEs updated with Caddy/nginx reverse-proxy examples. Android **v1.0.2 (versionCode 3)**: neutral server URL prompts/error text, server URL normalization defaults private/LAN addresses (`192.168.*`, `10.*`, `172.16-31.*`, `localhost`, single-label hosts) to `http://` and public hostnames to `https://`; rebuilt debug APK `38,052,578 bytes (36.29 MB)`, SHA-256 `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`, `BUILD SUCCESSFUL` 1m02s, no errors. Verification: 20 server tests pass; py_compile OK; `bash -n` + default `shellcheck` clean; CT curl-pipe dry-run / portable dry-run / update dry-run exit 0; live `/api/health` shows `0.8.1`.


---

## 8. Phase 1 build log

### Server (`server/`)

- FastAPI app (`app.main:app`) with REST API + Jinja2 web UI; SQLAlchemy 2.0 + SQLite WAL + Alembic initial migration (`server/alembic`); Argon2 admin login, signed session cookie, CSRF, hashed device bearer tokens, login rate-limit, upload size limit, path traversal protection.
- Models: `users`, `teachers`, `subjects`, `year_documents`, `themes`, `theme_versions`, `lectures`, `audio_segments`, `transcripts`, `transcript_segments`, `lecture_notes`, `lecture_exam_flags`, `theme_lectures`, `style_samples`, `jobs`, `devices`, `consent`, `settings`.
- DB-backed worker (`app.worker`) with lease/heartbeat, `--once`/persistent modes: concat segments → loudnorm/ASR (Phase 0) → theme auto-suggest (low effort, fallback) → multi-pass notes pipeline → finalized per-lecture snapshot + theme version + rendered files; reprocess/theme-move rebuilds themes from stored lecture notes without duplicates.
- Notes pipeline extended: chunked analysis map-reduce for long transcripts (~15–20 min chunks, entity/definition/cue merge); editor returns `lecture_sections` (finalized pure notes for Hodiny) in addition to merged theme `sections`/`summary`/`exam`; `merge_lecture_into_theme()` for safe theme rebuilds.
- Web UI: login, review queue dashboard, lectures list/detail (audio player, transcript, pure notes, internal exam cues, reprocess, theme edit), Výpisky yearly subject docs, theme detail with version history/rollback, Hodiny per-subject lecture list + pure-notes-only lecture page with previous/next links, subjects, style samples upload, jobs, settings/device tokens.
- Seed: 14 subjects + main teachers for 2026 (PLAN Appendix A; ignored second teachers never seeded).
- Tests: `server/tests` — **20 passed** (API auth/upload idempotency/worker processing, pure Hodiny notes, previous link, theme versions/restore, reprocess/theme-move rebuild incl. deleting emptied theme, no-theme fallback, teachers/subjects/style samples, pipeline unit tests incl. mixed ADTS/M4A concat + silent loudnorm + render bold, web login/CSRF/device token, settings password change, complete/create idempotency, health 503, unreadable-env config).
- Real end-to-end worker run on the 14-min sample (Groq + DeepSeek, high effort): 507.7 s; 92 segments / 1092 words transcript; 7 theme sections; finalized lecture notes 7 sections; summary 4; exam 3+1; quality score 24 → 0; rendered per-lecture + theme + year Markdown/HTML/DOCX/PDF files.

### Installers (`scripts/`)

- `scripts/install/lecture-notes-install.sh`: portable Debian/Ubuntu installer (apt packages, optional LibreOffice+Comfortaa, service user, `/opt/lecture-notes`, venv, `/etc/lecture-notes.env` 0600, Alembic init, 2026 seed, admin + initial device token, systemd web/worker units, dry-run, skip flags for testing). Tested with `SKIP_APT=1 SKIP_SYSTEMD=1` real install → exit 0, env mode 600, 14 subjects/1 user/1 device; installed app `/api/health` 200 and `/login` 200 under uvicorn.
- `scripts/ct/lecture-notes.sh`: Proxmox host TUI wrapper (whiptail settings for CT ID/hostname/CPU/RAM/swap/disk/storage/bridge/network/root auth/port/host Tailscale Serve/optional API keys, non-interactive overrides, resource guard, Debian 13 template auto-download, CT create, installer push/run, host-side `tailscale serve --bg http://<lxc-ip>:8000`, no `/dev/net/tun` in LXC). Dry-run + `bash -n` + shellcheck clean.
- `scripts/update.sh`: downloads latest code, updates venv, applies Alembic/seed, restarts services, preserves data/env; dry-run tested.
- `scripts/README.md`: one-liner, non-interactive, portable install, Tailscale host notes, update.

### Android (`android/`)

- Complete native Kotlin + Jetpack Compose project (`com.surfy.actionrecorder`, Gradle 8.11.1, AGP 8.7.3, Kotlin 2.0.21): `RecordingService` (mic FGS, ADTS→M4A fallback, 5-min segments, wake lock, notification), WorkManager/OkHttp upload queue with retry/offline, Room, Media3 player, screens: Onboarding, Record (subject picker/year 2026), Library, Lecture detail (player/transcript/notes/DOCX), Notes (Výpisky + Hodiny tabs with previous-lecture shortcut), Settings; tolerant JSON parsing aligned with server API (numeric IDs, year-doc/notes shapes); `android/README.md`.
- **Debug APK built on main PC (2026-12-22).** Installed JDK 17 (Eclipse Temurin 17.0.21.1+2) and Android SDK (`platform-tools`, `platforms;android-35`, `build-tools;35.0.0`, plus AGP-resolved `34.0.0`) locally; built with `gradlew.bat assembleDebug --no-daemon --console=plain` through an ASCII-only directory junction to `android/` because AGP 8.7.3 rejects the non-ASCII repo path (`Kódování`). Result: `BUILD SUCCESSFUL` in 3m35s (38 tasks); after rebasing onto remote commit `e94bb90` (which added the `AppRepository.kt` seed-subject retry guard: a retryable "Předmět se ještě nepodařilo spárovat se serverem" error instead of a permanent failure) the APK was rebuilt incrementally in 56s. No Kotlin compile errors — the earlier `JsonUtil.kt` type fix, `seed-*` subject-id guard, and the retry guard compiled cleanly; only deprecation/opt-in warnings (`EncryptedSharedPreferences`/`MasterKey`, `Icons.Filled.*` → AutoMirrored, `ExperimentalCoroutinesApi`). APK: `android/app/build/outputs/apk/debug/app-debug.apk` copied to `android/ActionRecorder-debug.apk` — 38,164,164 bytes (36.40 MB), SHA-256 `D6FE1F50A513F92D19976568D352B60257A2FD9427F9F2C73EBD4FD14F063DB9`; package `com.surfy.actionrecorder` 1.0.0 (1), minSdk 29 / targetSdk 35 / compileSdk 35, launchable `com.surfy.actionrecorder.ui.MainActivity`, debug-signed (APK Signature Scheme v2), permissions verified with `aapt2`/`apksigner` (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, merged `RECEIVE_BOOT_COMPLETED`). **Not runtime-tested on a phone/emulator yet.** History: an earlier build on the 2-core/2 GB homelab CT crashed the CT when two Gradle builds ran concurrently; avoided by building only on the main PC.
- **Debug APK v1.0.1 rebuilt after hardening (2026-12-22):** single incremental Gradle build on the Ubuntu 24.04 build VM (JDK 17.0.21.1, Android SDK platform 35 / build-tools 35.0.0, `./gradlew assembleDebug --no-daemon --console=plain --max-workers=1`) → `BUILD SUCCESSFUL` in 53s, no Kotlin errors (deprecation/opt-in warnings only). `android/ActionRecorder-debug.apk` = 38,745,852 bytes (36.95 MB), SHA-256 `c91978537dacc14451c9705c1a5c31b8ee58b35b82470b7b8ea018de9a5bf802`, package `com.surfy.actionrecorder` 1.0.1 (versionCode 2), minSdk 29 / targetSdk 35, debug-signed (v2); `aapt2`/`apksigner` verified. Still not runtime-tested on a phone.
- Note: root `.gitignore` had `data/` which accidentally ignored `android/.../data/*.kt`; fixed to `/data/` and added `.kotlin/` ignore. `android/local.properties`, `android/.gradle/`, `android/.kotlin/`, `android/app/build/` are ignored; only the final APK `android/ActionRecorder-debug.apk` is committed intentionally.

### Final verification (2026-12-22, main PC)

- **Server tests:** `cd server && PYTHONPATH=. ../.venv/bin/pytest -q` (Python 3.12 venv, mocked pipeline, no API keys) → **20 passed** after the v0.8.0 hardening pass (was 12 at v0.7.0). Fixed `tests/test_api.py::test_upload_idempotency_and_complete`: DOCX/MD/HTML downloads are always required, while PDF download expects 200 only when `soffice`/`libreoffice` is on PATH and the documented graceful 404 otherwise (it failed on this PC only because LibreOffice is not installed).
- **Python syntax:** `python -m py_compile` over all 23 files in `server/app`, `server/alembic`, `server/tests`, `phase0` → exit 0.
- **Shell checks:** `bash -n` and `shellcheck 0.10.0` clean on `scripts/ct/lecture-notes.sh`, `scripts/install/lecture-notes-install.sh`, `scripts/update.sh`. Fixed 3 SC2015 info notes via `root_auth_mode`/`root_auth_label` helpers in the CT script and explicit `if` checks in install/update.
- **Dry-runs** (LF copies in WSL Ubuntu; repo blobs are LF, Windows working tree has CRLF via `core.autocrlf=true`): `DRY_RUN=1 NONINTERACTIVE=1 CTID=107 scripts/ct/lecture-notes.sh` → exit 0; `INSTALL_DRY_RUN=1 NONINTERACTIVE=1 scripts/install/lecture-notes-install.sh` → exit 0; `APP_DIR=/tmp/fake-app DRY_RUN=1 scripts/update.sh` → exit 0.
- **Repo hygiene:** no `.env`, API keys, samples, audio, or Gradle build intermediates staged/committed; APK is the only binary added. Remote `main` had advanced to `e94bb90` (remote debug APK + `AppRepository.kt` retry guard); local commit was rebased onto it, its code fix kept, and the APK rebuilt from the combined source so the committed binary matches HEAD.

---

## 9. Pre-test hardening verification (v0.8.0, 2026-12-22)

- **Audits:** two read-only subagent audits (Android source; server/phase0/installers). All CRITICAL/HIGH findings fixed; relevant MEDIUM/LOW findings fixed (details in the v0.8.0 changelog entry). Remaining LOW/known limitations: real-device runtime testing, real Proxmox CT install, real 90-minute lecture, debug-signed sideload APK, cleartext HTTP allowed for local/Tailscale IP setup, no diarization, optional email/ntfy/backups.
- **Server tests:** `cd server && PYTHONPATH=. ../.venv/bin/pytest -q` → **20 passed** (mocked pipeline, no API keys; PDF path exercised with LibreOffice 24.2 installed on the build VM).
- **Syntax/lint:** `py_compile` all `server/` + `phase0/` Python files OK; `bash -n` OK; default `shellcheck` (not just `-S warning`) **0 findings** on all three scripts.
- **Dry-runs:** CT installer via `bash -c "$(cat scripts/ct/lecture-notes.sh)"` (simulating the curl one-liner) exit 0; portable installer dry-run exit 0; update dry-run exit 0. Validation rejects invalid port/static IP.
- **Portable installer rerun test (temp prefix):** real non-dry install + rerun with `SKIP_APT=1 SKIP_SYSTEMD=1 SKIP_PIP=1`: managed values updated, unmanaged custom keys (`LECTURE_NOTES_FACTCHECK`, `LECTURE_NOTES_MAX_UPLOAD_BYTES`, comment) preserved, env file `600 root:root`, data dir `750 lecture:lecture`, admin password reported only on creation, existing password unchanged on rerun, new device token generated.
- **Critical env permission fix verified:** unprivileged (`lecture`) import of `app.config` + `app.worker` with `/etc/lecture-notes.env` mode `0600 root:root` succeeds (previously `load_dotenv` raised `PermissionError` and crash-looped web/worker).
- **Migrations:** `alembic upgrade 81ccad53f296 -> head (b2f4c8d1a9e7) -> downgrade -> upgrade` verified on SQLite; new migration adds unique nullable `lectures.idempotency_key`.
- **Live smoke:** uvicorn start on temp DB → `/api/health` returns `{"status":"ok","db":true,"version":"0.8.0",...}`, `/login` 200, `/` redirects 303 to `/login`; bootstrap seeds 14 subjects + admin + device token.
- **APK:** `android/ActionRecorder-debug.apk` v1.0.1 (versionCode 2), 38,745,852 bytes (36.95 MB), SHA-256 `c91978537dacc14451c9705c1a5c31b8ee58b35b82470b7b8ea018de9a5bf802`; `aapt2` package/permissions + `apksigner` v2 debug signature verified; built in one incremental Gradle run (53s) with no compile errors.
- **Still to verify on user hardware:** real Proxmox LXC install + host Tailscale Serve, real phone runtime (screen-off/Doze, ADTS/M4A, calls, offline queue, playback, onboarding/settings), one real 90-minute lecture end-to-end, LibreOffice PDF on the homelab, and user feedback/tuning.


---

## 10. Network simplification verification (v0.8.1, 2026-12-26)

- `scripts/ct/lecture-notes.sh`: Tailscale Serve option/config/warnings removed; dry-run via `bash -c "$(cat scripts/ct/lecture-notes.sh)"` exit 0; default output shows plain HTTP on `http://<lxc-ip>:8000`; no host changes beyond LXC creation.
- Installer/update units contain `uvicorn ... --proxy-headers --forwarded-allow-ips=*`; login session cookie gets `Secure` when `request.url.scheme == "https"` (proxy forwards HTTPS).
- Android APK **v1.0.2** (`com.surfy.actionrecorder`, versionCode 3): 38,052,578 bytes (36.29 MB), SHA-256 `2bbff23626ec7346d32faecb0df6ef19a7eb9b69914c7a2d9e91d62c011d8c58`; `aapt2`/`apksigner` verified; built in 1m02s with no Kotlin errors.
- Server tests **20 passed**; `py_compile` all Python OK; `bash -n` + default `shellcheck` clean; CT/portable/update dry-runs exit 0; live `/api/health` reports `version: 0.8.1`.
