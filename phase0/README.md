# Phase 0 — quality spike

Plain Python CLI: audio → Groq Whisper → multi-pass DeepSeek notes → Markdown + HTML + DOCX + PDF. No Android, no web UI, no database.

## Notes pipeline (quality-first)

`notes.py` does not make one rushed call. For every lecture it runs:

1. **analysis** — extract entities (with canonical names/aliases and merged facts), key points, definitions, exam cues, audience Q&A and uncertainties from the transcript.
2. **compose** — write a structured draft in the user's style (style guide + analysis + transcript).
3. **quality report** (`quality.py`) — deterministic checks for repeated entities, repeated bold terms, near-duplicate bullets, repeated phrases, summary/body overlap, glossary issues and weak exam flags. It never edits notes.
4. **edit (1–2 rounds)** — a strict editor model rewrites the draft using the quality report: merges repeated entity mentions into one canonical bullet, removes duplicate facts/filler, rewrites the summary as synthesis, keeps `terms` to real concepts, drops weak/garbled exam flags, verifies facts and quotes. A second round runs only if the quality gate still reports issues; the better-scoring version is kept.
5. **verify** — schema normalisation + verbatim exam-flag quote verification against the transcript; quality report stored.

The final notes content is written by the model, not patched by code. `--edit-rounds 2` (default) allows one retry; use `--edit-rounds 1` for faster runs. Model calls are always `deepseek-v4.1-flash` with `reasoning_effort=max` (or `high`).

## Requirements

- Python 3.12, `ffmpeg`, `ffprobe` (and `pandoc` available for later document work)
- `.env` in the repo root with:
  - `GROQ_API_KEY`
  - `OPENCODE_API_KEY`
  - `OPENCODE_MODEL=deepseek-v4.1-flash`
  - `OPENCODE_REASONING_EFFORT=max` (or `high`)
- Virtualenv:

```bash
python3 -m venv .venv
.venv/bin/pip install -r phase0/requirements.txt
```

## Model rule

The OpenCode Go key is used **only** for `opencode-go/deepseek-v4.1-flash` (DeepSeek V4.1 Flash 1214), with `reasoning_effort` set to `high` or `max`. The code refuses any other model or effort; no fallback to other OpenCode Go models.

## Run

```bash
.venv/bin/python phase0/pipeline.py samples/lecture-15min.m4a \
  --subject "Neuvedeno" \
  --teacher "Neuvedeno" \
  --effort max
```

Outputs go to `samples/phase0-output/` (git-ignored):

```text
audio.flac
chunks/
transcript.json
transcript.txt
notes.analysis.json
notes.analysis.raw.json
notes.draft.json
notes.draft.raw.json
notes.quality.draft.json
notes.edit1.json
notes.edit1.raw.json
notes.quality.edit1.json
notes.edit2.json          # only if a second editor round runs
notes.edit2.raw.json
notes.quality.edit2.json
notes.quality.json
notes.json
notes.meta.json
notes.raw.json
notes.md
notes.html
notes.docx
notes.pdf
run.json
```

`notes.pdf` is produced with LibreOffice (`soffice --headless`) when it is installed; if it is missing, the PDF step is skipped and Markdown/HTML/DOCX are still written. The PDF embeds Comfortaa, so it looks the same on a phone with no fonts installed.

## Individual stages

```bash
# Groq transcription + silence chunking + cache
.venv/bin/python phase0/transcribe.py samples/lecture-15min.m4a

# Notes only (analysis -> draft -> quality -> editor -> verify)
.venv/bin/python phase0/notes.py samples/phase0-output/transcript.json --effort max --edit-rounds 2

# Deterministic quality report for any notes.json
.venv/bin/python phase0/quality.py samples/phase0-output/notes.json \
  samples/phase0-output/transcript.json --analysis samples/phase0-output/notes.analysis.json

# Render Markdown + HTML + DOCX + PDF from notes.json
.venv/bin/python phase0/render.py samples/phase0-output/notes.json
```

Pass `--no-pdf` to skip the LibreOffice step. The DOCX is a standard OOXML file (validated by opening it in LibreOffice 24.2 and converting it to PDF); `notes.html` opens in any browser and is phone-friendly.

`transcribe.py` caches each chunk response in `chunks/` by chunk hash, so re-runs do not re-spend Groq quota. `notes.py` caches `notes.json` + `notes.meta.json`; use `--force` to regenerate (all model passes). `notes.meta.json` stores per-stage timings, usage, prompt hashes and quality scores before/after the editor pass.

## Style

`style_guide.md` describes both the formatting rules extracted from the user's notes (Comfortaa, hyphen bullets, bold key terms, underlined section headings, generous margins, black on white) and the content-quality rules (one canonical place per entity, no duplicate bullets, synthetic summary, concept-only glossary, strong exam flags). The DOCX renderer builds that style directly with `python-docx`.

## Safety

- Never prints API keys.
- Never writes keys to outputs; `.env` is git-ignored.
- Groq audio is chunked at silence into 8–10 min pieces to stay under the 25 MB free limit.
- `notes.py` verifies each exam-flag quote against the transcript and drops unverified ones; `quality.py` flags weak/one-word flags for the editor to drop.
