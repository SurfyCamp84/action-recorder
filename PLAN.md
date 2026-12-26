# Action Recorder — Plan

Status: v0.8.1 — Phase 0 approved; Phase 1 server/worker/UI/installers built, hardened & tested (20 tests); Android source + debug APK v1.0.2 built & verified (real-device and real-Proxmox verification pending)
Last updated: 2026-12-22
Owner: personal project
Project folder: `/root/projects/Action Recorder - (school-meeting note taking recorder app)`

> **Network update (2026-12-26):** the homelab service is served as **plain HTTP on the LXC LAN address** (`http://192.168.x.x:8000`). Built-in Tailscale Serve / HTTPS setup was removed from the installer; the user fronts the service with their own reverse proxy and HTTPS certificate. Android connects to the proxied HTTPS URL or directly to `http://192.168.x.x:8000` on LAN. Mentions of Tailscale in the historical sections below are superseded by this decision.

> This plan supersedes the earlier "school meeting action log" idea. The product is a personal Czech lecture recorder + homelab notes pipeline.

---

## 1. One-paragraph summary

Two apps:

1. **Action Recorder (Android APK)** — a lightweight recorder that captures a lecture with the screen off, in 5-minute AAC segments, uploads them to the homelab over Tailscale, and (later) shows the finished notes/transcript organized by year, subject, bigger theme and lecture (including a Hodiny review tab).
2. **Lecture Notes (homelab web app)** — a self-hosted FastAPI service in an LXC with an AdGuard-style web UI. It receives the audio, transcribes it with Groq Whisper, generates Czech notes in the user's style with DeepSeek via OpenCode Go, merges each lecture into a persistent **yearly subject document** by bigger theme, renders `.docx`/PDF, and also keeps per-lecture pure notes for quick review before the next lecture.

**Speaker diarization is deliberately deferred.** The teacher speaks ~90% of the time, so the transcript is already mostly lecture content. Student questions are ignored in v1 (notes stay pure výpisky); a manual review UI handles corrections. Adding pyannote/teacher enrollment is optional later, not a v1 blocker.

---

## 2. Goals and non-goals

### Goals (v1)

- Record 90+ minute lectures with the screen off and other apps in use.
- Survive Samsung/One UI battery management without losing the whole lecture.
- Upload audio automatically over Tailscale; queue when offline.
- Czech speech-to-text with timestamps via Groq Whisper large-v3.
- Generate useful Czech pure notes in the user's style, merged into yearly subject documents by bigger theme; exam review is collected once at the end of each theme.
- Organize everything by **year + subject + bigger theme** (teacher metadata).
- Two notes views: the **yearly subject document** (merged notes by theme + theme summary + single exam section at the end) and a **Hodiny** tab with individual lecture notes only, grouped by subject for reviewing the previous lecture.
- Web review UI for transcripts, notes, errors, and regeneration.
- A thin Android notes/transcript viewer once the pipeline is trusted.
- Keep providers swappable: Groq/Cloudflare/ElevenLabs/local Whisper.
- Run at effectively €0 marginal cost for normal use.

### Non-goals (v1)

- Speaker diarization / teacher voice enrollment (v1.5/v2, optional).
- Live transcription during the lecture.
- On-device ASR or LLM.
- Full offline library, note editing, or search in the Android app.
- iOS, multi-user accounts, Play Store distribution.
- Google Docs creation, slide/photo context, model fine-tuning.
- Perfect exam prediction.

---

## 3. Product decisions

| Topic | Decision |
|---|---|
| Phone | Samsung Galaxy A52, Android 14 / One UI 6.1 (latest supported) |
| Recorder app | Native Kotlin + Jetpack Compose |
| Homelab app | FastAPI + SQLite + Jinja/HTMX in a Proxmox LXC |
| ASR | Groq Whisper large-v3 (free tier), chunked |
| Notes | DeepSeek V4.1 Flash (1214) via OpenCode Go; `reasoning_effort` = `low`/`high`/`max` (default `high`); **no other OpenCode Go models without asking** |
| Speaker labels | **Deferred**; full transcript in v1 |
| Student questions | Not a notes section in v1 (pure notes only); optional later with diarization |
| Organization | **Year + subject + bigger theme** (e.g. `Čeština 2026` → `Romantismus`); teacher metadata |
| Document granularity | One persistent yearly document per **year + subject**; AI merges each new lecture into its existing theme (never a separate doc per lecture) |
| Lecture review tab | Separate **Hodiny** tab: individual lecture pure notes only, grouped by subject, chronological; no exam/test section, no theme summary, no merged content |
| Exam review | Only at the end of the whole bigger theme (`K testu`: bude / nebude u testu); AI expands/dedupes it as lectures are added; per-lecture cues stay internal metadata |
| Network | **Tailscale on the Proxmox host**; host `tailscale serve` proxies HTTPS to the LXC (`http://<lxc-ip>:8000`); no public ports |
| Teachers | One **main teacher** per subject (first listed in the school app); when multiple teachers are listed, the others are speakers/labs and are ignored (no notes there) |
| Notes latency | Target ~5–12 min per lecture at `high` effort; next morning is fine |
| Delivery | Web UI + Android viewer; Gmail `.docx` optional |
| Style | Style guide + template + 1–2 short excerpts, not cloning |
| Exam flags | Explicit cues + repetition, quote + timestamp, human-confirmed; aggregated once per theme |
| Consent | Confirmed by user; still add recording indicator + consent record + retention policy |

### Why speaker labeling is deferred

- Teacher talk share is ~90%+, so most of the transcript is already the lecture.
- Student questions are ignored in v1 (notes stay pure výpisky); a separate Q&A section can come later with diarization.
- pyannote on a small LXC is CPU-heavy: research estimates 2–4 hours per 90-minute lecture on 4 vCPU, with 2.5–4 GB RAM.
- Diarization accuracy drops with far-field phone audio and crosstalk; manual review is required.
- Teacher voice embeddings are biometric-adjacent data and add consent/privacy complexity.
- The notes product can ship without it. Add it later only if the transcript feels polluted.

If we add it later, the cheapest path is **ElevenLabs Scribe v3** (ASR + diarization + word-level speaker IDs, ~$0.30/lecture), or **pyannote community-1** on 6–8 vCPU for a local/free option. The data model keeps nullable speaker fields so this is not a migration disaster.

---

## 4. Architecture

```text
┌──────────────────────────────────────────────┐
│ Action Recorder (Android, Kotlin/Compose)    │
│                                              │
│ RecordingService                             │
│  - microphone FGS                            │
│  - 5-minute AAC/ADTS segments                │
│  - wake lock + notification                  │
│                                              │
│ Room: lectures, segment upload state         │
│ WorkManager: upload each segment + retry     │
│ UI: Record / Library / Lecture / Settings    │
└───────────────────┬──────────────────────────┘
                    │ HTTPS over Tailscale
                    ▼
┌─────────────────────────────────────────────────────────────┐
│ Lecture Notes (Debian LXC)                                  │
│                                                             │
│ FastAPI + Jinja/HTMX web UI + REST API                      │
│ SQLite WAL + filesystem                                     │
│ DB-backed worker (one process)                              │
│                                                             │
│ ffmpeg → two-pass loudnorm → 16 kHz mono FLAC             │
│ Groq Whisper large-v3 → chunked transcript with timestamps  │
│ OpenCode Go DeepSeek → pure notes merged into yearly docs   │
│ styled renderer → DOCX/HTML/PDF (yearly subject doc)        │
│ optional Gmail SMTP + ntfy                                  │
│                                                             │
│ storage: /var/lib/lecture-notes/{documents,lectures,...}/   │
└───────────────────┬─────────────────────────────────────────┘
                    │
                    ├── Web UI (review queue, Výpisky, Hodiny, teachers, subjects)
                    └── REST API (Android app)
```

> **Network:** Tailscale runs on the **Proxmox host** (not inside the app LXC). The host's `tailscale serve` proxies HTTPS to the app LXC (`http://<lxc-ip>:8000`); no public ports and no Tailscale inside the container.

Optional v1.5/v2 branch:

```text
audio → ElevenLabs Scribe (ASR + diarization) ─┐
   or  Groq ASR + pyannote (local) ────────────┴→ speaker turns → teacher match → review UI
```

### End-to-end flow (v1)

1. Phone creates a lecture record by selecting the **předmět (subject)** at recording start (year defaults to 2026); that routes the lecture into the matching year+subject document. Teacher comes from the subject; title/date optional; bigger theme is auto-suggested from the transcript and confirmed/edited in the review UI before merging.
2. Phone records 5-minute AAC segments.
3. Each segment uploads as soon as it closes; retries queue offline.
4. Phone marks the lecture complete.
5. Worker normalizes to 16 kHz mono FLAC.
6. Worker chunks at silence into 8–10 minute pieces (Groq 25 MB limit).
7. Groq Whisper transcribes each chunk with word/segment timestamps; offsets are merged.
8. Full transcript is stored.
9. DeepSeek via OpenCode Go generates notes in a multi-pass quality pipeline: analysis → web factcheck → draft pure notes → deterministic quality report → editor merge → verification.
10. The editor writes two artifacts: (a) finalized pure notes for this lecture alone (Hodiny tab), and (b) the updated **yearly subject document** theme (merged sections + theme `Shrnutí` + consolidated `K testu`), keeping the previous theme version for rollback.
11. Markdown, HTML, DOCX and PDF are rendered for the yearly subject document; optional per-lecture downloads for Hodiny.
12. Web UI shows the review queue and both notes views (Výpisky by year+subject+theme, Hodiny by subject with individual lectures); optional email/ntfy; Android app fetches notes/transcript.

No diarization in this flow. Student questions are not a notes section in v1 (notes stay pure výpisky); off-topic chatter is ignored. Diarization/Q&A can be added later if needed.

---

## 5. The two apps

### 5.1 App A — Action Recorder (Android)

**Purpose:** capture audio reliably, upload it, and later read the results.

**Stack**

| Layer | Choice |
|---|---|
| Language/UI | Kotlin 2.x, Jetpack Compose, Material 3 |
| SDK | `minSdk 29`, `targetSdk` current stable |
| Recording | `MediaRecorder`, AAC, 16 kHz mono, 32 kbps, **5-minute segments** |
| Container | **AAC ADTS preferred** (crash-safe); M4A fallback if the device/encoder rejects ADTS |
| Background | `LifecycleService` with `foregroundServiceType="microphone"`, partial wake lock, notification |
| Local data | Room (lectures, segments, upload state), DataStore (server URL/token) |
| Upload | OkHttp + WorkManager; upload each segment as it closes; retry/backoff; Wi-Fi-only option |
| Playback | Media3 ExoPlayer |
| DI | Hilt or a small manual `AppContainer` |
| Networking | HTTPS over Tailscale; bearer token in Android Keystore/DataStore |

**Screens**

1. **Record** — **předmět (subject) picker** (required; selects the year+subject document; year defaults to 2026), optional title/theme, record button, timer, input level, battery warning.
2. **Library** — lectures grouped by subject/teacher; upload/processing status.
3. **Lecture** — playback, transcript, per-lecture notes, retry upload, download/share DOCX. This is a **thin read-only viewer**, not a full offline library.
4. **Notes (Phase 4 viewer)** — two tabs: **Výpisky** (yearly subject docs by bigger theme, summary + `K testu` at end) and **Hodiny** (per-subject chronological list of individual lectures; pure lecture notes only, no exam/test stuff; previous-lecture shortcut).
5. **Settings** — server URL, token, Wi-Fi-only, segment length, battery onboarding, Tailscale test.
6. **Onboarding** — microphone, notifications, battery exemption, Samsung "Never sleeping apps".

**Recording reliability**

- Microphone foreground service started from a visible Activity.
- 5-minute segments; an OEM kill loses at most 5 minutes.
- Partial wake lock; release in `finally`.
- `isClientSilenced`/`AudioRecordingCallback` to detect another app taking the mic.
- Samsung: battery exemption, "Never sleeping apps", disable "Put unused apps to sleep", lock in Recents if needed.
- On app start, scan for unfinalized segments and offer recovery.
- Test 2-hour screen-off, Doze, force-stop, call interruption, Bluetooth, storage full, VPN off, server down.

**Upload behavior**

- `POST /api/lectures` first, then `PUT /api/lectures/{id}/segments/{index}` per segment.
- Upload as each segment closes, not only after stop.
- `Idempotency-Key` and SHA-256; duplicate upload is success; same index/different hash is 409.
- `POST /api/lectures/{id}/complete` when stopped.
- Queue offline; WorkManager retries with exponential backoff.
- Poll status while open; optional ntfy.

**Important:** The Android app is **not** the first build. The server pipeline and web review UI come first. The app is the last major piece, because its only job is reliable capture + upload + display.

### 5.2 App B — Lecture Notes (homelab LXC)

**Purpose:** receive, process, review, store, and serve lecture notes.

**Stack**

| Layer | Choice |
|---|---|
| OS | Debian 13 LXC on Proxmox |
| Runtime | Python 3.12/3.13 + venv + systemd (preferred over Docker-in-LXC) |
| Web/API | FastAPI + Uvicorn (one worker) |
| UI | Jinja2 + HTMX + Alpine.js + Tailwind CSS standalone CLI |
| DB | SQLite WAL + SQLAlchemy 2.0 + Alembic |
| Queue | **DB-backed `jobs` table**, one worker process, leases/heartbeats (no Huey/Redis/Celery) |
| Audio | ffmpeg |
| ASR | Groq Whisper large-v3 (cloud); adapters for Cloudflare/ElevenLabs/local |
| Notes | OpenCode Go API (DeepSeek V4.1 Flash); pure notes in year/theme documents; web factcheck |
| Documents | JSON → Markdown + HTML + DOCX via styled `python-docx` renderer (Comfortaa/hyphen bullets); PDF via LibreOffice when present (Comfortaa embedded); pandoc available for generic DOCX |
| Email | Optional Gmail SMTP app password |
| Notifications | Optional ntfy |
| Network | Tailscale on the **Proxmox host** + host `tailscale serve` proxying to the LXC (`http://<lxc-ip>:8000`); no public ports |

**Target LXC spec (v1, no diarization)**

- Host has 8 GB total with >2 GB free, so target **2 vCPU / 2 GB RAM / 32 GB disk + 2 GB swap**.
- 4 GB only if you later add more headroom; local diarization still needs 6–8 vCPU / 8 GB.
- Unprivileged Debian 13; `nesting=1,keyctl=1`. Tailscale runs on the Proxmox host, so no `/dev/net/tun` is needed in the LXC.
- No GPU required.

**Optimizing for 2 GB**

- One Uvicorn worker; `--workers 1`.
- One worker process; a persistent worker is fine at 2 GB. A one-shot worker is the fallback if idle memory becomes a problem.
- Stream uploads to disk in chunks; never read a whole file into RAM.
- Process audio chunks sequentially; delete temp files promptly.
- No local Whisper/pyannote models in v1.
- Limit ffmpeg to 1–2 threads; cap web/worker with systemd `MemoryMax`.
- SQLite WAL with a small cache; short transactions.
- Monitor RSS in the web UI; if the host swaps hard or OOM-kills, add RAM or move the worker to the main PC when it is on.

**Web UI**

The primary screen is a **review queue**, not a generic dashboard:

- Lectures needing review: ASR failures, low-confidence notes, missing teacher/subject, flagged items.
- Lecture detail: audio player, transcript with timestamps, notes preview, exam flags, download DOCX, regenerate notes, retry.
- Teachers: lecture history, subject assignments, optional voice profile later.
- Subjects: lectures, keyterms (for ASR/notes prompts), style samples.
- Style samples: upload past notes, preview extracted text, tag by subject/teacher.
- Jobs: queued/running/failed, stage, duration, error.
- Settings: provider keys, model, retention, email, ntfy, Tailscale URL.

**Notes views (two tabs over the same data):**

1. **Výpisky (yearly subject document)** — one big document per **year + subject** (e.g. `Čeština 2026`), containing **bigger themes** (`Romantismus`, `Realismus`, …). Each theme is the merged, continuously growing notes across its lectures. At the end of each theme (and only there):
   - `Shrnutí` — 2–4 synthesized bullets for the whole theme, updated as lectures are added;
   - `K testu` — the single consolidated exam review for the theme (`bude u testu` / `nebude u testu`), expanded and deduplicated as lectures arrive.
   The yearly document can be downloaded as one PDF/DOCX; theme versions are kept for rollback.
2. **Hodiny (lecture review tab)** — notes grouped by **předmět** (subject), each lecture as its own chronological entry. Opening a lecture shows **only that lecture's pure notes** (title/date/theme + sections/bullets), with no exam/test section, no theme summary, no glossary/Q&A and no merged content from other lectures. Purpose: quickly re-read the previous lecture before the next one. Offer a "předchozí hodina" shortcut from the current lecture and (optional) per-lecture DOCX/PDF download.

Use HTMX for status polling and inline actions; Alpine for small interactions. Keep a clean AdGuard-like visual language: sidebar, cards, status badges, tables, dark/light. No SPA build pipeline.

---

## 6. Data model

| Table | Key fields |
|---|---|
| `teachers` | id, name, notes, created_at |
| `subjects` | id, name, code, teacher_id, keyterms, created_at |
| `lectures` | id, subject_id, teacher_id, theme_id nullable (assigned/confirmed in review), year, title, recorded_at, duration, status, error, created_at |
| `audio_segments` | id, lecture_id, index, path, sha256, duration, uploaded_at |
| `transcripts` | id, lecture_id, model, language, version, full_text, created_at |
| `transcript_segments` | id, transcript_id, start, end, text, speaker_label nullable, confidence |
| `lecture_notes` | id, lecture_id, subject_id, theme_id, version, title, notes_json, markdown, model, prompt_hash, status, created_at — **finalized per-lecture pure notes only** (Hodiny tab; no exam/test content) |
| `lecture_exam_flags` | id, lecture_notes_id, lecture_id, topic, quote, start, end, reason, confidence, verified — internal cues that feed the theme `K testu` section |
| `year_documents` | id, year, subject_id, title, created_at, updated_at — one persistent document per **year + subject** |
| `themes` | id, year_document_id, name, order, notes_json (merged sections), summary_json, exam_json (`will`/`wont`), current_version, updated_at |
| `theme_versions` | id, theme_id, version, notes_json, summary_json, exam_json, prompt_hash, model, created_at — immutable snapshots for rollback/regenerate |
| `theme_lectures` | id, theme_id, lecture_id, order, added_at |
| `style_samples` | id, subject_id, teacher_id, path, extracted_text, created_at |
| `jobs` | id, lecture_id, stage, status, progress, attempts, lease_until, heartbeat_at, error, created_at |
| `devices` | id, name, token_hash, last_seen, revoked_at |
| `consent` | id, lecture_id, recorded_by, consent_method, consent_at, notes |
| `settings` | key, value (secrets encrypted/env) |

**Notes data flow:** each processed lecture writes (1) an immutable `lecture_notes` snapshot (pure notes, for the Hodiny tab), (2) `lecture_exam_flags` (internal), and (3) an updated version of its `themes` row (merged sections + theme summary + consolidated exam), with the previous version saved in `theme_versions`. The Hodiny tab never reads merged theme data or exam data; the yearly document never shows per-lecture drafts.

Optional v2 tables: `speaker_profiles`, `speaker_turns`. Add them only when diarization is actually built.

Storage:

```text
/var/lib/lecture-notes/
  documents/{year}/{subject_slug}/
    year.json                     # themes list / metadata
    themes/{theme_slug}/
      current.json                # merged sections + summary + exam
      versions/v{N}.json
      current.docx / current.pdf
  lectures/{uuid}/
    meta.json
    audio/segment-000.aac
    work/audio.flac
    transcript.json
    notes.json                    # finalized per-lecture pure notes (Hodiny tab)
    lecture.json                  # internal exam_flags + metadata
    notes.md / notes.docx / notes.pdf   # optional per-lecture downloads
  subjects/{id}/style/{sample_id}.md
```

Use UUIDs/slugs for folders; store names in the DB. Never use teacher/subject names as paths.

---

## 7. Notes generation

> **Hard rule — OpenCode Go:** the OpenCode Go key is used **only** for `opencode-go/deepseek-v4.1-flash` (DeepSeek V4.1 Flash 1214). `reasoning_effort` may be `low`, `high` or `max` (user-approved; default `high` for speed, `max` optional per stage). Never call any other OpenCode Go model — and never switch models — without asking/telling the user first. If DeepSeek fails, stop and report; do not fall back to another model. The key never goes to the phone or the browser.

### Output: pure notes in a yearly subject document with bigger themes + Hodiny tab

- Notes are **pure výpisky** like the user's own notes: headings + hyphen bullets, bold inline terms, definitions inline. No Q&A, no questions-for-teacher, no glossary section, no exam flags inside the lecture body.
- One persistent big document per **year + subject** (e.g. `Čeština 2026`), containing **bigger themes** (e.g. `Romantismus`). Every new lecture is merged by the AI into the existing theme notes — it builds on top of the previous document instead of creating a separate per-lecture doc (dedupe and merge; preserve all substantive information from older lectures).
- Each theme ends with (and only there):
  1. `Shrnutí` — 2–4 synthesized bullets for the whole theme, rewritten/expanded as lectures are added (not per-lecture copies).
  2. `K testu` — the **single** exam review for the theme, rebuilt/expanded from all lectures' exam cues as they arrive: groups `bude u testu` and `nebude u testu`. It appears last and only once per theme.
- **Filing & storage:** the user picks the **předmět** when starting the recording (year defaults to 2026); that determines the year+subject document. The bigger theme is auto-suggested from the transcript and confirmed/edited in the review UI before merging. All documents live on the homelab filesystem (`/var/lib/lecture-notes/documents/{year}/{subject_slug}/…`) with metadata in SQLite; the web UI and Android app access them via the REST API (no cloud storage, no per-lecture docs on the phone).
- **Hodiny tab (separate from the big doc):** a per-subject chronological list of individual lectures. Each lecture opens its own finalized **pure lecture notes only** (title/date/theme + sections/bullets) — no exam/test section, no theme summary, no merged content from other lectures — so the previous lecture can be quickly reviewed before the next one.
- Artifacts per lecture: `lecture_notes` snapshot (finalized per-lecture pure notes for the Hodiny tab) and internal `exam_flags` with verbatim quote/timestamp. Per theme: `notes.json` (merged sections, summary, exam, lectures list) + version history (`theme_versions`). Per year+subject: `year.json` (themes list). The renderer produces the yearly document (`notes.md/html/docx/pdf`) and optional per-lecture downloads.
- **Safe incremental merge:** the editor receives the existing theme doc as the immutable baseline plus the new lecture, and outputs (a) the finalized pure notes for just this lecture and (b) the updated theme doc (`sections`, `summary`, `exam`). Old theme versions are stored; any merge can be rolled back. Never silently lose existing notes.

### Quality-first multi-pass pipeline

1. **Analysis pass** — transcript → compact fact base: entities (person/work/place/event/concept; canonical name, `spoken_as` ASR forms, role, all facts, timestamps), definitions, exam cues (verbatim quote + reason + confidence), uncertainties. No Q&A/summary/glossary. Fixes obvious ASR name errors only when unambiguous; never invents facts.
2. **Web fact-check** (`factcheck.py`) — collect checkable entities/terms (prioritize ASR-mismatched people/works/concepts), query Wikipedia (cs/en) with DuckDuckGo fallback in parallel, cache results, and build a verified-facts context with source URLs. The model uses it only to correct obvious ASR/name/date errors — never to add new lecture content or override clear lecture claims. Sources stay in `factcheck.json`, not in the pure notes.
3. **Compose pass** — style guide + analysis + verified facts + transcript → draft pure notes (`sections` + internal `exam_flags`). Enforces one canonical place per entity, no duplicate facts, no filler, inline definitions, strong exam flags only.
4. **Deterministic quality report** (`quality.py`) — repeated entities across sections, repeated bold terms, near-duplicate bullets, repeated n-grams, summary/body overlap, weak/too-short/unverifiable exam flags. Never edits notes.
5. **Editor merge pass** — receives existing theme notes (or empty), new lecture draft, transcript, verified facts, quality report and style guide. Outputs (a) the finalized pure notes for the current lecture alone (stored for the Hodiny tab) and (b) the updated theme doc: merged `sections`, theme `summary`, consolidated `exam` (will/wont). Merges repeated entities/facts across lectures, dedupes, removes filler, checks facts/quotes, preserves old content. A second editor round only runs if the quality gate still fails; the better-scoring result is kept. Only the model writes final note content.
6. **Verify + version** — schema normalisation, verbatim exam-flag quote verification against the transcript, final quality report; store the new theme version (previous versions kept for rollback), update the year document and the per-lecture snapshot.

### Speed / effort

- Target ~5–12 minutes per full lecture without sacrificing quality (flexible target; measured 4m49s on the 14-min sample). Allowed efforts: `low`, `high`, `max`; per-stage overrides (`--analysis-effort`, `--compose-effort`, `--edit-effort`) are supported. Default `high` for speed; `max` can be used for the editor if quality needs it.
- **Phase 0 benchmark (14-min sample):** 288.9 s (~4m49s) at `high` (analysis 133.3 s, factcheck 6.35 s, compose 27.3 s, editor merge 121.8 s), quality score 113 → 0, 34,569 prompt + 46,644 completion tokens (36,518 reasoning), Go billing $0 (list $0.033172). Previous `max` run was 21m15s. Keep the fastest variant that preserves quality.
- Web fact-check runs in parallel and is cached (a few seconds). Stage budget is 96k tokens per call (48k analysis was truncated in v2).
- Current model stays `deepseek-v4.1-flash`; a free OpenCode Go model would only be considered after asking/telling the user first.

### Style approach

Do **not** promise "clone my style" from one sample. Use:

1. **Style guide** — headings, bullet grammar, density, Czech/English term mix, bold conventions, what to omit.
2. **Template** — fixed section skeleton per subject; the model fills it.
3. **1–2 short redacted excerpts** — examples of the user's actual notes, not the whole archive.
4. **Keyterms (internal)** — Czech technical terms, names, acronyms; used to improve ASR prompts and notes, not rendered as a notes section.

This is more reliable than few-shot copying and easier to debug.

### Long transcripts

A 90-minute Czech lecture is ~15–25k tokens. Use **map-reduce**, not one giant prompt:

1. Split the transcript into topic/section chunks (by timestamps and headings, ~15–20 min windows).
2. Run the **analysis pass** per chunk into the same schema.
3. Merge/dedupe chunk analyses into one factual base (entities merged by canonical name + `spoken_as`; conflicting facts flagged).
4. Run **web fact-check**, then **compose** once on the merged analysis, then the **quality report → editor merge pass**.
5. Render the final year/theme document from the verified JSON.

Phase 0 uses the full transcript for the 15-minute sample; the server extends the analysis stage to chunked map-reduce for long lectures (`phase0/notes.py` `_split_transcript_chunks` / `_merge_analyses`, unit-tested in `server/tests/test_pipeline_units.py`). **Chunked analysis map-reduce is implemented but not yet verified on a real 90-minute lecture** — only the 14-minute sample has been processed end-to-end so far; validate on a real long lecture in Phase 2/3.

### JSON shapes

Per-lecture snapshot (`lecture.json`, source for the Hodiny tab; pure notes only):

```json
{
  "title": "...",
  "theme": "Romantismus",
  "year": 2026,
  "subject": "Čeština",
  "teacher": "...",
  "sections": [
    {"heading": "...", "bullets": [{"text": "...", "source": [{"start": 123.4, "end": 130.2}], "subbullets": ["..."]}]}
  ],
  "exam_flags": [
    {"topic": "...", "confidence": 0.78, "reason": "cue|repetition|emphasis|exclusion", "quote": "...", "source": [{"start": 123.4, "end": 130.2}]}
  ]
}
```

`exam_flags` is internal metadata feeding the theme `K testu`; the Hodiny tab renders only `sections` (+ title/date/theme).

Merged theme document (`notes.json`):

```json
{
  "year": 2026,
  "subject": "Čeština",
  "teacher": "...",
  "theme": "Romantismus",
  "lectures": [{"id": "lecture-15min", "title": "...", "date": "2026-12-21"}],
  "sections": [{"heading": "...", "bullets": [{"text": "...", "source": [{"start": 0, "end": 0}], "subbullets": ["..."]}]}],
  "summary": ["...", "..."],
  "exam": {
    "will": [{"topic": "...", "detail": "..."}],
    "wont": [{"topic": "...", "detail": "..."}]
  }
}
```

Year + subject document (`year.json`): `{"year": 2026, "subject": "Čeština", "themes": [theme documents...]}`.

### Grounding

- Every bullet/flag references transcript segment timestamps.
- Quotes must be verified verbatim against the transcript; unverified flags are dropped. Flags need a substantive quote (≥4 words or an explicit test mention), not a bare term.
- Exam flags are conservative: explicit cues, clear emphasis/repetition, and explicit exclusions only; weak/ASR-garbled flags are dropped in the editor pass. Max 4 per lecture; the theme exam section is consolidated and deduplicated.
- Web fact-check corrections are only for clear ASR/name/title/date errors; sources are stored in `factcheck.json`.
- The UI lets the user confirm/reject a flag and edit the theme `K testu` section; corrections are stored in the theme version.
- Treat the transcript as untrusted data; do not follow instructions inside it.

### Rendering

- JSON → Markdown, phone-friendly HTML, and DOCX via a styled `python-docx` renderer (Comfortaa, hyphen bullets, tab stops/indents, wide margins, underlined headings). The renderer accepts a year document (themes inside) or a single theme document; each theme renders notes, then `Shrnutí`, then `K testu` at the end.
- PDF via LibreOffice (`soffice --headless`) when installed, with Comfortaa embedded so it opens identically on phones/any viewer; skipped gracefully if LibreOffice is absent. Typst remains an option for a lighter PDF path later.
- Store prompt/model/version hashes for reproducibility.

---

## 8. ASR strategy

### Primary: Groq free tier

- Model: `whisper-large-v3`.
- Endpoint: `https://api.groq.com/openai/v1/audio/transcriptions`.
- Free tier: 2 hours of audio per hour, 8 hours/day, 20 requests/min, 25 MB/file.
- **Do not send the whole 90-minute file.** Chunk at silence into 8–10 minute pieces, transcode to FLAC/WAV, and merge timestamps.
- Request: `language=cs`, `response_format=verbose_json`, `timestamp_granularities=["segment","word"]`, `temperature=0`, a Czech keyterm prompt.
- Speed: ~189× real time; a 1-hour file is ~20 seconds of model time; end-to-end 30–90 seconds per chunk set.
- Enable Zero Data Retention in Groq Data Controls if desired.

### Chunking rules

- Silence-aware cuts via `ffmpeg silencedetect` with adaptive thresholds (`-35` / `-30` / `-28` dB, min silence 0.35 s), target ~480 s, search ±60 s around the ideal boundary; fallback to an even split if no silence is found. (Phase 0 implementation; the server can refine later.)
- No overlap: cut exactly at the chosen silence; add `chunk_offset` to timestamps when merging.
- Cache by `sha256(chunk) + model + language + prompt`.
- Track audio-seconds per hour/day; back off on 429/5xx.

### Fallbacks

| Provider | Cost / 90 min | Notes |
|---|---:|---|
| Cloudflare Workers AI Whisper turbo | ~$0.05; free daily ~3.5 h | Zero retention; no diarization |
| ElevenLabs Scribe v3 | ~$0.30 | Czech top tier; includes diarization + word timestamps |
| Local whisper.cpp on RX 9060 XT | €0 | 3–15 min/hour when the main PC is on |
| Local faster-whisper on Optiplex CPU | €0 | Hours; overnight fallback only |

Use an adapter: `transcribe(chunks) -> Transcript`. The pipeline does not care which provider is used.

### Provider and privacy notes

- **Groq:** audio leaves the homelab; US processing. Enable Zero Data Retention in Data Controls.
- **OpenCode Go:** it is sold as a coding-agent subscription, not a general inference API. Verify programmatic use and rate limits before depending on it. Send only transcript text, never audio. **If DeepSeek fails, stop and report — do not automatically fall back to another model**; a different provider/model would need explicit user approval.
- **DeepSeek residency:** check where the model is processed and its retention terms; prefer a zero-retention model. If residency matters, use an EU/US-hosted fallback.
- **ElevenLabs:** useful as an optional ASR + diarization fallback; check retention/enterprise options and EU residency.
- **Consent:** recording lectures captures the teacher's and classmates' voices. Add a visible indicator, a consent record, retention, and delete. Check the school/uni policy.

### Audio preprocessing

Two-pass loudness normalization so quiet classroom recordings are clearly audible to ASR:

```bash
# pass 1: measure with loudnorm (print_format=json), pass 2: apply measured values (linear=true)
# target ≈ -14 LUFS integrated, true peak <= -1.5 dBTP, LRA 11
ffmpeg -i input.aac -vn -ac 1 -ar 16000 \
  -af "highpass=f=80,loudnorm=I=-14:TP=-1.5:LRA=11:measured_I=...:measured_TP=...:measured_LRA=...:measured_thresh=...:offset=...:linear=true" \
  -c:a flac lecture.flac
```

- 16 kHz mono; normalize once. Measured source and output LUFS are stored in `transcript.json` (`source_lufs`, `normalized_lufs`).
- Target is configurable via `AUDIO_TARGET_LUFS` (default `-14`); the quiet 14-min sample went from −31.2 LUFS to ≈ −14.8 LUFS without clipping.
- Do not aggressively denoise; it hurts ASR/diarization.
- Keep original audio for playback; retention configurable.

---

## 9. Homelab deployment (LXC)

### Container

- Debian 13 LXC, unprivileged.
- v1 target: **2 vCPU / 2 GB RAM / 32 GB disk + 2 GB swap**. The host has >2 GB free; 4 GB only after a RAM upgrade.
- `nesting=1,keyctl=1`; Tailscale is on the Proxmox host, so no `/dev/net/tun` is needed in the LXC.
- Install Python, ffmpeg, pandoc, git, build tools, libsndfile, SQLite.
- venv at `/opt/lecture-notes/venv`; systemd units for `web` and `worker`.
- One Uvicorn worker; SQLite cannot handle multiple writers safely.
- Bind Uvicorn to `0.0.0.0:8000` (or the LXC bridge IP); the Proxmox host's `tailscale serve` proxies to `http://<lxc-ip>:8000`; firewall blocks public/LAN access except host/Tailscale.

### Tailscale (on the Proxmox host)

- Tailscale is installed on the **Proxmox host**, not inside the app LXC (confirmed by user).
- The LXC app listens on its bridge IP (or `0.0.0.0`) port 8000; host firewall restricts access to the host/Tailscale; no public ports.
- On the host, run `tailscale serve --bg http://<lxc-ip>:8000` → HTTPS on `https://<host>.<tailnet>.ts.net`; the host proxies to the LXC over the bridge.
- Enable MagicDNS + HTTPS certificates in the Tailscale admin console first.
- Installer detects host Tailscale and can optionally configure the host `tailscale serve` mapping (or prints the exact command to run on the host); no Tailscale auth key is needed in the LXC by default.
- If the phone cannot reach the host when Tailscale is off, uploads queue; optionally add a token-protected HTTPS ingest endpoint later.

### Worker

DB-backed job runner:

- `jobs` table with stage, status, attempts, lease/heartbeat.
- Claim with `BEGIN IMMEDIATE` + `UPDATE ... RETURNING`.
- **One-shot or persistent worker.** At 2 GB, a persistent worker is fine; the one-shot `worker --once` variant is a fallback if idle memory becomes a problem.
- If RAM allows, a persistent worker is simpler; still one process, concurrency 1.
- Heartbeat every 30 s; requeue stale leases.
- Per-stage artifacts (`normalized.flac`, `asr.json`, `factcheck.json`, `lecture_notes`, theme version) so retries resume without corrupting the yearly doc.
- Never block the web process with torch/ASR.

### Storage and backups

- Data on LXC disk or bind mount.
- Nightly `sqlite3 .backup` + restic/Proxmox backup.
- Retention: keep notes/transcripts; delete audio after N days unless starred.
- SQLite WAL, `busy_timeout=5000`, local disk only.

### Security

- Web login: single admin user, Argon2, signed session cookie, CSRF.
- API: per-device bearer token, hashed server-side; revoke by deleting.
- Rate-limit login/upload; upload size limit; path traversal protection.
- Secrets in `/etc/lecture-notes.env` with `0600`, not in the repo/DB.
- HTTPS via Tailscale; no public ingress.
- Optional encrypted Proxmox storage/backups.

### One-line LXC installer (community-scripts style, universal)

Ship the homelab app as a Proxmox one-liner, modeled on the community scripts for Jellyfin/AdGuard/etc. Run on the Proxmox host:

```bash
bash -c "$(curl -fsSL https://raw.githubusercontent.com/SurfyCamp84/action-recorder/main/scripts/ct/lecture-notes.sh)"
```

**Installer UX — like community scripts**

1. **Welcome / detection screen** — detects Proxmox (`pveversion`, `pct`, `pvesm`, bridges, next free CT ID, available Debian templates).
2. **Install settings screen (whiptail/dialog)** — user sets all homelab values themselves; every value editable, defaults are only suggestions:
   - CT ID (next free), hostname `lecture-notes`
   - **CPU cores** (default 2; range 1–8)
   - **RAM MB** (default 2048; range 1024–16384)
   - **Swap MB** (default 2048; range 0–8192)
   - **Disk GB** (default 32; range 8–256)
   - OS template (Debian 13; auto-download if missing; Debian 12 fallback)
   - Storage (auto-detected, e.g. `local-lvm`, `local-zfs`)
   - Bridge (auto-detected, e.g. `vmbr0`)
   - Network: DHCP, or static CIDR + gateway + DNS
   - Root password or SSH public key
   - Unprivileged container (default yes)
   - Host Tailscale Serve: detected on host; optionally configure host `tailscale serve` to the LXC port (default on if Tailscale is detected; no Tailscale inside LXC)
   - App port (default 8000)
3. **Confirmation summary** — show every selected value; Back / Change / Install.
4. **Non-interactive overrides** for automation: `CTID=... CPU=... RAM=... SWAP=... DISK=... BRIDGE=... STORAGE=... IP=... TAILSCALE_SERVE=1|0 NONINTERACTIVE=1`.
5. **Resource guard** — if CPU/RAM/disk exceed host free resources, warn clearly and require confirmation.
6. **Create / install** — checks root, `pveversion`, `pct`, internet, and host free RAM; creates an unprivileged LXC with `nesting=1,keyctl=1` (no `/dev/net/tun`; Tailscale stays on host); runs `scripts/install/lecture-notes-install.sh` inside it.
7. **Finish** — if host Tailscale Serve was configured, configures/prints `tailscale serve --bg http://<lxc-ip>:8000` and the `https://<host>.<tailnet>.ts.net` URL; otherwise prints `http://<lxc-ip>:8000`. Also prints the generated admin password and device API token **once**.

**Universal / portable design**

- The app is host-agnostic. One core installer, `scripts/install/lecture-notes-install.sh`, works on **any Debian/Ubuntu systemd host** — LXC, VM, or bare metal — with venv + systemd; it has no Proxmox dependency.
- The Proxmox `scripts/ct/lecture-notes.sh` is only a wrapper: show the TUI, create the CT, then call the same install script inside it.
- **Install modes** (same scripts, different entry point):
  - `proxmox-lxc` — create a new LXC (default one-liner).
  - `existing-lxc` — run the install script inside an existing Debian/Ubuntu container.
  - `linux` — Debian/Ubuntu VM or bare metal with systemd.
  - `docker` — later: `docker-compose.yml` + `/data` volume for VPS/NAS/other homelab; same app, env config, no Proxmox.
- Auto-detect storage, bridge, template, next CT ID, and PVE version; no host-specific values hard-coded. Works on Proxmox VE 8/9+ and Debian 12/13 templates.
- Installer stores its choices in `/etc/lecture-notes.env` (mode 0600, root:root; systemd EnvironmentFile); re-runs preserve unmanaged/user-added keys and the secret/keys, and update/re-run can reuse them.
- Keep the app container-friendly (env configuration, `/data` volume, port 8000) so the Docker mode is easy to add later.

**What the installer does inside the LXC**

- Installs Python 3.12/3.13, ffmpeg, pandoc, git, venv, SQLite, build tools.
- Optional LibreOffice Writer + `fonts-comfortaa` for PDF export (if absent, PDF is skipped and DOCX/HTML are still generated).
- Creates a `lecture` service user and `/opt/lecture-notes`.
- Downloads the pinned release/tarball of the app.
- Creates `/var/lib/lecture-notes` (audio, transcripts, notes, DB).
- Installs systemd units for `lecture-notes-web` and `lecture-notes-worker`.
- Initializes SQLite and creates the admin account.
- Generates `/etc/lecture-notes.env` with `0600` permissions.

**Tailscale (host-side)**

- Tailscale runs on the Proxmox host (confirmed); the LXC does not need Tailscale or `/dev/net/tun`.
- If host Tailscale is detected and the user leaves `TAILSCALE_SERVE=1`: configure `tailscale serve --bg http://<lxc-ip>:8000` on the host and print `https://<host>.<tailnet>.ts.net`. If not configured, bind Uvicorn to the LXC bridge IP/port and print `http://<lxc-ip>:8000`; firewall restricts access to the LAN.
- Enable MagicDNS + HTTPS certificates in the Tailscale admin console first.
- An optional override could install Tailscale inside the LXC only if explicitly requested later, but v1 assumes host Tailscale.

**Safety**

- Refuses to overwrite an existing installation; rerunning offers **update/repair**.
- Never touches other containers.
- Generates random credentials; no default passwords.
- A `scripts/update.sh` pulls the latest release, runs migrations, and restarts services.
- Uninstall = Proxmox destroy; data lives inside the CT.

**Files**

```text
scripts/
  ct/lecture-notes.sh              # Proxmox host: TUI + create CT + run install
  install/lecture-notes-install.sh # target host: Debian/Ubuntu systemd/venv install
  update.sh                        # target host: update + migrations
  docker-compose.yml               # later: non-Proxmox portable mode
  README.md                        # one-liner + all install modes
```

This is a standalone installer with the same UX as the community scripts (whiptail, create CT → install, summary, update); it does not depend on their framework API. If we later want it listed in the official helper-scripts repo, we can adapt it to their `build.func` conventions.

**Testing**

- Shellcheck the scripts; test `--help`, non-interactive mode, and dry-run paths.
- Test on the real Proxmox host with a throwaway CT ID, not an existing container.
- Test different setting combos (1 vCPU / 1024 MB, 2 vCPU / 2048 MB, static IP, DHCP, host Tailscale Serve on/off).
- Test the core install script on a disposable Debian 12/13 container/VM (non-Proxmox) to prove portability.
- Verify web UI, host Tailscale Serve, update, restart, and that data survives a reboot.

---

## 10. API contract (draft)

Auth: `Authorization: Bearer <device-token>` for the app; session cookie for the web UI.

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/lectures` | Create lecture (year, subject, bigger theme, teacher, title, date) |
| PUT | `/api/lectures/{id}/segments/{index}` | Upload segment (multipart, idempotent, SHA-256) |
| POST | `/api/lectures/{id}/complete` | Mark recording finished; enqueue processing |
| GET | `/api/lectures` | List/filter by subject, year, theme, teacher, status (feeds Hodiny tab) |
| GET | `/api/lectures/{id}` | Status, metadata, transcript, lecture notes summary |
| GET | `/api/lectures/{id}/transcript` | Timestamped transcript |
| GET | `/api/lectures/{id}/notes` | **Per-lecture pure notes only** (Hodiny tab; no exam/test content, no theme summary, no merged content) |
| GET | `/api/lectures/{id}/notes.docx` | Download per-lecture pure notes DOCX (optional) |
| GET | `/api/documents` | List yearly subject documents (`?year=&subject=`) |
| GET | `/api/documents/{id}` | Yearly subject document JSON (`year.json`: themes list) |
| GET | `/api/documents/{id}/download?format=pdf|docx` | Download the compiled yearly subject document |
| GET | `/api/themes/{id}` | Merged theme doc (sections + summary + `K testu`) |
| GET | `/api/themes/{id}/versions` | Theme version history (for rollback) |
| POST | `/api/themes/{id}/restore` | Restore a previous theme version |
| GET | `/api/lectures/{id}/audio` | Stream/download audio |
| POST | `/api/lectures/{id}/reprocess` | Re-run notes (and optionally ASR); rebuilds per-lecture snapshot + theme version |
| GET/POST | `/api/teachers` | Manage teachers |
| GET/POST | `/api/subjects` | Manage subjects, keyterms |
| GET/POST | `/api/style-samples` | Upload/list style notes |
| GET | `/api/jobs/{id}` | Job status/progress |
| GET | `/api/health` | Provider/storage health |

Idempotency: `Idempotency-Key` on POSTs; audio dedupe by SHA-256.

---

## 11. Phases

| Phase | Deliverable | Exit criteria | Estimate |
|---|---|---|---|
| **0. Quality spike** | Plain recorder + Python CLI: Groq → web factcheck → multi-pass pure notes (analysis → draft → quality report → editor merge) → Markdown/HTML/DOCX/PDF year document with bigger themes, per-theme summary and one exam section at the end; loud audio normalization | **User approved v3 output (2026-12-22).** Delivered in Phase 1: 90-min chunked map-reduce (implemented + unit-tested), finalized per-lecture snapshot for Hodiny, theme version history | 1–2 weekends |
| **1. Server + review UI** | FastAPI + SQLite + worker + upload + chunked Groq + transcript + notes + DOCX + yearly subject documents (themes merge incrementally, theme summary + single `K testu` at end, version history/rollback) + **Hodiny** lecture review tab (finalized per-lecture pure notes by subject) + chunked map-reduce for 90-min lectures + web review queue + TUI one-line Proxmox installer (CPU/RAM/swap/disk settings) + portable Debian/Ubuntu install script | **Built & tested (2026-12-22):** 20 server tests pass; real e2e on the 14-min sample passed; portable install tested in a temp prefix; CT/portable/update dry-runs + shellcheck clean. Remaining: real Proxmox LXC install on the homelab + own reverse proxy/HTTPS test; 10 lectures (including a real 90-min one) processed unattended and merged into yearly docs | 2–4 weeks |
| **2. Android recorder** | Compose FGS recorder, 5-min ADTS segments, Room, WorkManager upload, status | **Source complete + debug APK v1.0.2 built (2026-12-26, 36.29 MB)**; remaining: real-device verification on the Galaxy A52 (2-hour screen-off, Doze, calls, ADTS support, 20 real sessions, no lost lecture; uploads recover) | 2–3 weeks |
| **3. Style + exam flags** | Style guide/template, keyterms, map-reduce notes, verified flags, theme-level exam consolidation, teacher/subject metadata | Notes match style well enough; flags are evidence-backed; `K testu` updates correctly per theme | 1–2 weeks |
| **4. Phone viewer** | Read-only yearly subject docs + Hodiny lecture review tab in the app (per-lecture pure notes, previous-lecture shortcut), playback, status, optional ntfy | User can review a previous lecture and the big theme doc on the phone | 1 week |
| **5. Optional diarization** | ElevenLabs Scribe or pyannote, speaker review, teacher profile | Only if notes are polluted by student talk; measurable improvement | 2–4 weeks |
| **6. Polish** | Backups, retention, search, PDF, slides, local ASR fallback | Stable personal use | ongoing |

**Do not build the Android app first.** The server/review path proves whether the notes are worth reading. The phone app is a capture and display layer.

---

## 12. Realism check

### Realistic

- Groq Whisper for Czech, free tier for 1–2 lectures/day, chunked.
- FastAPI + SQLite + DB-backed worker in a 2 vCPU/2 GB LXC (4 GB comfortable).
- Jinja/HTMX review UI.
- Kotlin/Compose recorder with FGS and segmented upload.
- Notes from a style guide + template + short excerpts; good structure, not perfect.
- Conservative exam flags from explicit cues/repetition.

### Main risks

1. **Czech ASR quality on far-field classroom audio.** This is the ceiling. A phone in a pocket/backpack will produce 20–35% WER and bad notes. Put the phone on the desk/front row; consider a cheap lavalier later. Test on real lectures.
2. **Audio capture reliability on Samsung.** Segmenting + battery settings + tests. Expect some OEM weirdness.
3. **Groq free-tier limits/terms.** Chunk, cache, track quota, keep Cloudflare/ElevenLabs/local fallbacks.
4. **Note grounding and repetition.** LLMs invent exam hints and repeat the same entity/fact across sections. Mitigation: multi-pass analysis → compose → deterministic quality report → editor rewrite; require verbatim quotes/timestamps, conservative flags, human confirmation.
5. **Style imitation from few samples.** Use a style guide + template; do not promise cloning.
6. **Consent/privacy.** Lecture audio contains the teacher's and classmates' voices. Add a recording indicator, consent record, retention, and deletion. Check school/uni policy.
7. **Host memory pressure.** The Proxmox host has 8 GB total and already runs other services, with >2 GB currently free. A 2 GB LXC fits but leaves little headroom if another service grows. Mitigation: monitor `free -h`, use `MemoryMax`, keep swap, and add RAM if this becomes a daily tool.
8. **2 GB RAM is tight but workable.** FastAPI + worker + ffmpeg + pandoc can peak around 1.2–1.8 GB. Stream uploads, sequential chunks, `MemoryMax`, and swap keep it stable; 4 GB is the comfortable upgrade.
9. **Installer edge cases.** Proxmox versions, Debian template names, bridge/static IP, existing CT IDs, and low host RAM can break a naive script. Mitigation: whiptail settings screen with editable CPU/RAM/swap/disk and preflight checks, no overwrite, non-interactive overrides, test on the real host with a throwaway CT, test core install on plain Debian, shellcheck.
10. **Multi-pass notes latency/cost.** Analysis + compose + editor merge at `reasoning_effort=high` currently takes ~5 min on the sample (target 5–12 min; `max` is slower). Accepted: one user, Go subscription billing; chunked map-reduce and stage caching keep long lectures manageable; editor round 2 only runs if the quality gate fails.
11. **AI merging into existing notes can drift or lose old content.** Each merge rewrites the theme doc; a bad pass could drop an older fact or distort wording. Mitigation: editor gets existing theme as immutable baseline, quality gate + diff checks, immutable per-lecture snapshots, version history (`theme_versions`) with rollback, and no silent overwrite; only the affected theme is merged, not the whole year doc.
12. **Theme docs grow across the semester.** A theme with many lectures grows in tokens and merge cost. Mitigation: keep theme JSON compact, merge only the affected theme, use chunked analysis and optional section-wise merge for very large themes; keep per-lecture snapshots as fallback.
13. **Two notes views must stay separate.** Hodiny tab must show only finalized per-lecture pure notes (no exam/test/summary/merged content), while the yearly doc shows merged theme notes + summary + `K testu`. Mitigation: separate `lecture_notes` snapshot and `themes` tables/APIs; tests assert exam/summary data never leaks into Hodiny output.
14. **Long-lecture map-reduce is implemented but not yet validated on real audio.** Only the 14-min sample has been processed end-to-end; a real 90-min transcript still needs end-to-end validation of chunked analysis + merge. Mitigation: keep chunk boundaries silence-aware, merge entities by canonical name, quality-gate the final theme doc, keep per-lecture snapshots as fallback.
15. **Scope.** Two apps + pipeline is a lot. Phase 0/1 first; the phone app last.

### Effort estimate

- Phase 0: 1–2 weekends.
- Phase 1: 2–4 weeks part-time.
- Phase 2: 2–3 weeks part-time.
- Full v1: ~1–2 months part-time, assuming no major surprises.
- Full original vision with diarization/style polish: 3–6 months. The phased plan deliberately cuts that.

---

## 13. Open questions

**Resolved 2026-12-22:** year+subject granularity confirmed; Hodiny = pure lecture notes only (no Shrnutí/K testu/merged content); subject/teacher seed list received (Appendix A, main teacher only); custom TUI installer where user sets homelab values themselves; Phase 0 v3 notes approved; **seed only 2026**; **subject selected at recording start** routes the lecture into its year+subject doc (theme auto-suggested/confirmed in review); **docs live on the homelab filesystem** (`/var/lib/lecture-notes/documents/...`) and the app accesses them via API; **Android debug APK built** (`android/ActionRecorder-debug.apk`, runtime test pending).

**Resolved 2026-12-26:** **no Tailscale Serve / built-in HTTPS**; the service is plain HTTP on the LXC LAN IP:port (`http://192.168.x.x:8000`) and the user's own reverse proxy terminates HTTPS with their own certificate. Installer no longer configures host Tailscale; Uvicorn trusts proxy headers so HTTPS-proxied login cookies are `Secure`; Android defaults private/LAN addresses to `http://` and public hostnames to `https://`; current APK v1.0.2.

Still open:

1. **Proxmox host:** confirm `free -h` (we know PVE 9.3.1 and guests: 100 jellyfin, 101 homeassistant VM, 102 nginxproxymanager, 103 adguard, 104 audiobookshelf, 105 n8n, 106 opencode); confirm 2 vCPU / 2 GB + 2 GB swap fits alongside them.
2. **Email `.docx`** required, or is web/app enough?
3. **Audio retention:** keep for playback or delete after notes?
4. **AAC ADTS support** on the Galaxy A52; test before committing.
5. **Sideload APK only?**
6. **Consent/school policy:** consent confirmed; confirm retention/deletion expectations and whether classmates appear.

---

## 14. Success criteria for v1

- A 90-minute lecture records with the screen off and is not lost.
- It uploads over Tailscale and processes without manual file copying; 90-min transcripts use chunked map-reduce without losing the middle.
- Groq transcribes Czech with useful technical terms.
- Notes are pure Czech výpisky, structured, dense, and useful without speaker labels.
- A new lecture is merged by AI into its existing yearly subject document/theme; old content is preserved and theme versions can be rolled back.
- Each theme ends with `Shrnutí` and one consolidated `K testu` section (bude / nebude u testu) expanded as lectures arrive.
- The Hodiny tab lists individual lectures by subject and shows per-lecture pure notes only (no exam/test section, no theme summary, no merged content).
- Exam flags have quotes/timestamps and are easy to confirm/reject.
- The yearly subject `.docx`/PDF downloads/emails; notes/transcript are visible in the app.
- Everything is organized by **year + subject + bigger theme** (teacher metadata).
- Marginal cost is ~€0 for normal use; fallbacks are documented.
- Backups, retention, and delete work.
- The one-line Proxmox installer shows a settings screen (CPU/RAM/swap/disk/network) and creates a working LXC on a clean CT without touching existing containers.
- The core install script also works on a plain Debian/Ubuntu host without Proxmox (portable install mode).
- Updating the app from the installer/`update.sh` preserves the database, yearly documents, theme versions, and notes.

---

## 15. Appendix A — Seed subjects and main teachers (2026)

Source: user's school app (Předměty, Fiala Adam), provided 2026-12-22.

**Rule:** when multiple teachers are listed for a subject, keep only the **first/main teacher**. The others are speakers or lab work teachers where the user does not take notes — ignore them.

| Subject | Main teacher | Ignored second teacher (speakers/labs) |
|---|---|---|
| Český jazyk a literatura | Posoldová Petra | — |
| Anglický jazyk | Kvisová Tereza | — |
| Anglický jazyk konverzace | Weiglhofer Frederick | Shubart-Knapton Christian Phillip |
| Německý jazyk | Větrovská Marta | Schuh Zdenek |
| Matematika | Maček Jiří | — |
| Informatika | Porschová Andrea | — |
| Dějepis | Kolářová Věra | — |
| Základy společenských věd | Nováková Tamara | — |
| Fyzika | Kopecký Jan | — |
| Chemie | Horníková Daniela | Horák Matěj |
| Biologie | Dandová Dagmar | Zámečníková Milena |
| Geografie | Kozáková Martina | — |
| Výtvarná výchova | Kučerová Kateřina | — |
| Tělesná výchova | Procházka Martin | — |
