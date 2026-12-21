# Phase 0 — quality spike

Plain Python CLI: audio → Groq Whisper → DeepSeek notes → Markdown + DOCX. No Android, no web UI, no database.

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

# Notes only (reads transcript.json, writes notes.json + meta)
.venv/bin/python phase0/notes.py samples/phase0-output/transcript.json --effort max

# Render Markdown + HTML + DOCX + PDF from notes.json
.venv/bin/python phase0/render.py samples/phase0-output/notes.json
```

Pass `--no-pdf` to skip the LibreOffice step. The DOCX is a standard OOXML file (validated by opening it in LibreOffice 24.2 and converting it to PDF); `notes.html` opens in any browser and is phone-friendly.

`transcribe.py` caches each chunk response in `chunks/` by chunk hash, so re-runs do not re-spend Groq quota. `notes.py` caches `notes.json` + `notes.meta.json`; use `--force` to regenerate.

## Style

`style_guide.md` describes the formatting rules extracted from the user's notes (Comfortaa, hyphen bullets, bold key terms, underlined section headings, generous margins, black on white). The DOCX renderer builds that style directly with `python-docx`.

## Safety

- Never prints API keys.
- Never writes keys to outputs; `.env` is git-ignored.
- Groq audio is chunked at silence into 8–10 min pieces to stay under the 25 MB free limit.
- `notes.py` verifies each exam-flag quote against the transcript and drops unverified ones.
