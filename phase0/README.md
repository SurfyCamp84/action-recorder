# Phase 0 — quality spike

Plain Python CLI: audio → Groq Whisper → web fact-check → multi-pass DeepSeek pure notes → rendered year/theme document (Markdown, HTML, DOCX, PDF). No Android, no web UI, no database.

## Notes pipeline (quality-first, pure notes)

`notes.py` produces **pure výpisky** (headings + hyphen bullets, bold inline terms, definitions inline) and merges them into one big document per **year**, organised by **bigger themes** (e.g. `2026` → `Romantismus`):

1. **analysis** — extract entities (canonical names, `spoken_as` ASR forms, merged facts), definitions, exam cues and uncertainties from the transcript. No Q&A, no summary, no glossary. Long transcripts (90-min lectures) are split into ~15–20 min chunks, analyzed per chunk and merged (entities deduped by canonical name, cues/definitions merged) — map-reduce.
2. **factcheck (web)** — `factcheck.py` queries Wikipedia (cs/en) and DuckDuckGo (parallel, cached) for checkable names/terms and builds a verified-facts context. The model uses it only to fix obvious ASR/name/title/date errors; sources stay in `factcheck.json`.
3. **compose** — style guide + analysis + verified facts + transcript → draft pure notes (`sections` + internal `exam_flags`).
4. **quality report** (`quality.py`) — deterministic checks: repeated entities across sections, repeated bold terms, near-duplicate bullets, repeated phrases, summary/body overlap, weak/too-short/unverifiable exam flags. It never edits notes.
5. **edit / merge** — strict editor merges the new lecture into the existing theme notes (if any), dedupes repeated entities/facts across lectures, keeps all substantive content, and writes the final theme doc: `sections`, theme `summary` (2–4 bullets, at the end of the theme), and one consolidated `exam` section (`will` = bude u testu, `wont` = nebude u testu, at the very end of the theme). It also returns `lecture_sections` — finalized pure notes for just this lecture (stored as `lecture.json` for the Hodiny tab). A second editor round runs only if the quality gate still fails; the better-scoring result is kept. The server also uses `merge_lecture_into_theme()` to rebuild a theme safely when a lecture is reprocessed or moved to another theme.
6. **verify** — schema normalisation + verbatim exam-flag quote verification against the transcript; final quality report; `year.json` updated.

The final notes content is written by the model editor pass, never hand-patched by code. No Q&A / "Na co se zeptat" / glossary sections are generated.

## Requirements

- Python 3.12, `ffmpeg`, `ffprobe`, LibreOffice Writer (for PDF; optional — skipped if missing), fonts-comfortaa for the PDF
- `.env` in the repo root with:
  - `GROQ_API_KEY`
  - `OPENCODE_API_KEY`
  - `OPENCODE_MODEL=deepseek-v4.1-flash`
  - `OPENCODE_REASONING_EFFORT=high` (or `low`/`max`)
- Virtualenv:

```bash
python3 -m venv .venv
.venv/bin/pip install -r phase0/requirements.txt
```

## Model rule

The OpenCode Go key is used **only** for `opencode-go/deepseek-v4.1-flash` (DeepSeek V4.1 Flash 1214). Efforts `low`, `high`, `max` are allowed (default `high` for speed; `max` optional per stage). The code refuses any other model or effort. Do not switch to another model without asking/telling the user first.

## Run

```bash
.venv/bin/python phase0/pipeline.py samples/lecture-15min.m4a \
  --subject "Čeština" --teacher "Neuvedeno" \
  --theme "Romantismus" --year 2026 \
  --lecture-id lecture-15min --lecture-date 2026-12-21 \
  --effort high
```

To add another lecture to the same theme document, run again with the same `--out-dir`, `--theme`/`--year` and a new `--lecture-id` (the existing theme notes are merged into the new output). Use `--reset-theme` to start the theme fresh. Use `--force` to recompute the current lecture; per-stage overrides `--analysis-effort`, `--compose-effort`, `--edit-effort` are available; `--no-factcheck` disables web lookups.

Outputs go to `samples/phase0-output/` (git-ignored):

```text
audio.flac
chunks/
transcript.json            # includes source_lufs / normalized_lufs
transcript.txt
notes.analysis.json        # pass 1: deduplicated fact base
notes.analysis.raw.json
factcheck.json             # web queries + sources + verified context
factcheck.cache.json
lecture.json               # current lecture pure notes + internal exam_flags
lecture.json               # finalized pure notes for this lecture only (Hodiny tab) + internal exam_flags
lecture.draft.json         # draft pure notes before editor cleanup
notes.draft.json           # pass 2 draft (legacy path) / notes.draft.raw.json
notes.quality.draft.json   # deterministic quality report on draft
notes.edit1.json           # pass 3: editor output (theme doc); edit2 if quality gate fails
notes.edit1.lecture.json   # finalized per-lecture pure notes from editor round
notes.edit1.raw.json
notes.quality.edit1.json
notes.json                 # final merged theme doc (sections, summary, exam, lectures)
notes.quality.json         # final deterministic quality report
year.json                  # year doc with themes list (render input)
notes.meta.json            # stage timings, token usage, efforts, quality before/after
notes.raw.json             # raw API response of selected editor round
notes.md
notes.html
notes.docx
notes.pdf
run.json
```

## Audio preprocessing

`common.normalize_audio` uses two-pass loudness normalization (`highpass=80` + `loudnorm` measured pass + linear apply) targeting ≈ −14 LUFS integrated with true peak ≤ −1.5 dBTP, 16 kHz mono FLAC. Quiet recordings are boosted for ASR without clipping; source/output LUFS are stored in `transcript.json`. Target is configurable via `AUDIO_TARGET_LUFS`.

## Individual stages

```bash
# Groq transcription + silence chunking + cache (loudness-normalized audio)
.venv/bin/python phase0/transcribe.py samples/lecture-15min.m4a

# Web factcheck only (from analysis JSON)
.venv/bin/python phase0/factcheck.py samples/phase0-output/notes.analysis.json --out-dir samples/phase0-output

# Notes only (analysis -> factcheck -> compose -> quality -> editor merge -> verify)
.venv/bin/python phase0/notes.py samples/phase0-output/transcript.json --out-dir samples/phase0-output \
  --subject "Čeština" --theme "Romantismus" --year 2026 --lecture-id lecture-15min \
  --effort high --reset-theme --force

# Deterministic quality report for any notes JSON
.venv/bin/python phase0/quality.py samples/phase0-output/notes.json samples/phase0-output/transcript.json \
  --analysis samples/phase0-output/notes.analysis.json

# Render Markdown + HTML + DOCX + PDF from the year/theme doc
.venv/bin/python phase0/render.py samples/phase0-output/year.json
```

`transcribe.py` caches each chunk response in `chunks/` by chunk hash, so re-runs do not re-spend Groq quota. `notes.py` caches `notes.json` + `notes.meta.json` for the same lecture/transcript; use `--force` to recompute.

## Style

`style_guide.md` describes both the formatting rules extracted from the user's notes (Comfortaa, hyphen bullets, bold key terms, underlined headings, generous margins, black on white) and the content-quality rules (one canonical place per entity, no duplicate bullets, inline definitions, pure notes only, theme-level summary/exam). The DOCX/HTML/PDF renderer builds the year/theme document from `year.json`.

## Safety

- Never prints API keys.
- Never writes keys to outputs; `.env` is git-ignored.
- Groq audio is chunked at silence into 8–10 min pieces to stay under the 25 MB free limit.
- `notes.py` verifies each exam-flag quote against the transcript and drops unverified ones; `quality.py` flags weak/one-word flags for the editor to drop.
