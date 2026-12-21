#!/usr/bin/env python3
"""Phase 0 pipeline: audio -> Groq transcript -> DeepSeek notes -> Markdown + DOCX."""

from __future__ import annotations

import argparse
import time
from datetime import datetime, timezone
from pathlib import Path

from common import ROOT, read_json, write_json
from notes import ALLOWED_EFFORTS, ALLOWED_MODEL, MODEL_CANONICAL, generate_notes
from render import render_notes
from transcribe import DEFAULT_PROMPT, transcribe_file


def main() -> None:
    ap = argparse.ArgumentParser(description="Phase 0: full lecture pipeline")
    ap.add_argument("audio", type=Path, nargs="?", default=ROOT / "samples" / "lecture-15min.m4a")
    ap.add_argument("--out-dir", type=Path, default=ROOT / "samples" / "phase0-output")
    ap.add_argument("--subject", default="Neuvedeno")
    ap.add_argument("--teacher", default="Neuvedeno")
    ap.add_argument("--title", default="")
    ap.add_argument("--style", type=Path, default=Path(__file__).parent / "style_guide.md")
    ap.add_argument("--effort", choices=sorted(ALLOWED_EFFORTS), default=None)
    ap.add_argument("--max-tokens", type=int, default=96000)
    ap.add_argument("--edit-rounds", type=int, default=2)
    ap.add_argument("--asr-prompt", default=DEFAULT_PROMPT)
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()

    t0 = time.perf_counter()
    out_dir = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    print("=== Phase 0: transcription ===")
    transcript = transcribe_file(
        args.audio,
        out_dir,
        prompt=args.asr_prompt,
        force=args.force,
    )
    t_transcribe = time.perf_counter() - t0

    print("\n=== Phase 0: notes ===")
    t1 = time.perf_counter()
    notes = generate_notes(
        out_dir / "transcript.json",
        out_dir,
        style_path=args.style,
        subject=args.subject,
        teacher=args.teacher,
        title=args.title,
        effort=args.effort,
        max_tokens=args.max_tokens,
        edit_rounds=args.edit_rounds,
        force=args.force,
    )
    t_notes = time.perf_counter() - t1

    print("\n=== Phase 0: render ===")
    t2 = time.perf_counter()
    md_path, docx_path, html_path, pdf_path = render_notes(out_dir / "notes.json", out_dir)
    t_render = time.perf_counter() - t2

    meta_path = out_dir / "notes.meta.json"
    meta = read_json(meta_path) if meta_path.exists() else {}
    transcribe_elapsed = float(transcript.get("elapsed", t_transcribe))
    notes_elapsed = float(meta.get("elapsed", t_notes))
    run = {
        "finished_at": datetime.now(timezone.utc).isoformat(),
        "audio": str(args.audio),
        "subject": args.subject,
        "teacher": args.teacher,
        "asr_model": transcript.get("model"),
        "asr_segments": len(transcript.get("segments") or []),
        "asr_chunks": len(transcript.get("chunks") or []),
        "transcribe_elapsed": round(transcribe_elapsed, 2),
        "notes_model": meta.get("model"),
        "requested_notes_model": ALLOWED_MODEL,
        "canonical_notes_model": MODEL_CANONICAL,
        "reasoning_effort": meta.get("reasoning_effort"),
        "notes_elapsed": round(notes_elapsed, 2),
        "render_elapsed": round(t_render, 2),
        "total_elapsed": round(transcribe_elapsed + notes_elapsed + t_render, 2),
        "usage": meta.get("usage"),
        "finish_reason": meta.get("finish_reason"),
        "notes_pipeline": meta.get("pipeline"),
        "notes_stages": [
            {
                "stage": st.get("stage"),
                "elapsed": st.get("elapsed"),
                "finish_reason": st.get("finish_reason"),
                "usage": st.get("usage"),
            }
            for st in (meta.get("stages") or [])
        ],
        "notes_quality": meta.get("quality"),
        "sections": len(notes.get("sections") or []),
        "terms": len(notes.get("terms") or []),
        "exam_flags": len(notes.get("exam_flags") or []),
        "qa": len(notes.get("qa") or []),
        "outputs": {
            "transcript": str(out_dir / "transcript.json"),
            "transcript_txt": str(out_dir / "transcript.txt"),
            "notes_json": str(out_dir / "notes.json"),
            "notes_md": str(md_path),
            "notes_docx": str(docx_path),
            "notes_html": str(html_path),
            "notes_pdf": str(pdf_path) if pdf_path else None,
        },
    }
    write_json(out_dir / "run.json", run)
    print("\n=== Done ===")
    print(f"transcribe {t_transcribe:.1f}s | notes {t_notes:.1f}s | render {t_render:.1f}s | total {run['total_elapsed']:.1f}s")
    print(f"transcript: {out_dir / 'transcript.txt'}")
    print(f"notes:      {md_path}")
    print(f"html:       {html_path}")
    print(f"docx:       {docx_path}")
    if pdf_path:
        print(f"pdf:        {pdf_path}")
    print(f"meta:       {out_dir / 'run.json'}")


if __name__ == "__main__":
    main()
