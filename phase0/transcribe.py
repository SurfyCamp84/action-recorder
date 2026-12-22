#!/usr/bin/env python3
"""Phase 0: normalize audio, chunk at silence, transcribe with Groq Whisper, merge."""

from __future__ import annotations

import argparse
import os
import shutil
import time
from pathlib import Path

import requests

from common import (
    ROOT,
    choose_chunks,
    cut_chunk,
    die,
    fmt_ts,
    integrated_lufs,
    normalize_audio,
    probe_duration,
    read_json,
    run,
    sha256_file,
    write_json,
)

GROQ_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
GROQ_MODEL = "whisper-large-v3"
DEFAULT_PROMPT = (
    "Přednáška v češtině. Odborné termíny, jména a čísla piš správně. "
    "Přepisuj věrně, nic nedoplňuj."
)


def groq_transcribe_chunk(
    chunk: Path,
    *,
    api_key: str,
    language: str,
    prompt: str,
    model: str = GROQ_MODEL,
    timeout: int = 600,
) -> dict:
    data = [
        ("model", model),
        ("language", language),
        ("response_format", "verbose_json"),
        ("temperature", "0"),
        ("prompt", prompt),
        ("timestamp_granularities[]", "segment"),
        ("timestamp_granularities[]", "word"),
    ]
    last_err = None
    for attempt in range(1, 4):
        try:
            with chunk.open("rb") as fh:
                r = requests.post(
                    GROQ_URL,
                    headers={"Authorization": f"Bearer {api_key}"},
                    data=data,
                    files={"file": (chunk.name, fh, "audio/flac")},
                    timeout=timeout,
                )
        except requests.RequestException as exc:
            last_err = f"request error: {exc}"
            time.sleep(2 * attempt)
            continue
        if r.status_code == 200:
            return r.json()
        last_err = f"HTTP {r.status_code}: {r.text[:500]}"
        if r.status_code in (429, 500, 502, 503, 504):
            retry_after = r.headers.get("retry-after")
            time.sleep(float(retry_after) if retry_after else 2 * attempt)
            continue
        break
    raise RuntimeError(last_err or "Groq request failed")


def _abs_segments(resp: dict, offset: float, chunk_index: int) -> list[dict]:
    segs = resp.get("segments") or []
    out = []
    for seg in segs:
        text = (seg.get("text") or "").strip()
        if not text:
            continue
        out.append(
            {
                "start": round(offset + float(seg.get("start", 0.0)), 3),
                "end": round(offset + float(seg.get("end", 0.0)), 3),
                "text": text,
                "chunk": chunk_index,
            }
        )
    if not out and (resp.get("text") or "").strip():
        text = resp["text"].strip()
        dur = float(resp.get("duration") or 0.0)
        out.append(
            {
                "start": round(offset, 3),
                "end": round(offset + dur, 3),
                "text": text,
                "chunk": chunk_index,
            }
        )
    return out


def _abs_words(resp: dict, offset: float, chunk_index: int) -> list[dict]:
    words = resp.get("words") or []
    out = []
    for w in words:
        text = (w.get("word") if w.get("word") is not None else w.get("text")) or ""
        if not str(text).strip():
            continue
        out.append(
            {
                "start": round(offset + float(w.get("start", 0.0)), 3),
                "end": round(offset + float(w.get("end", 0.0)), 3),
                "word": str(text),
                "chunk": chunk_index,
            }
        )
    return out


def transcribe_file(
    audio: Path,
    out_dir: Path,
    *,
    language: str = "cs",
    prompt: str = DEFAULT_PROMPT,
    target_chunk: float = 480.0,
    force: bool = False,
) -> dict:
    api_key = os.environ.get("GROQ_API_KEY", "").strip()
    if not api_key:
        die("GROQ_API_KEY is missing from .env")

    audio = audio.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    normalized = out_dir / "audio.flac"
    chunks_dir = out_dir / "chunks"
    chunks_dir.mkdir(exist_ok=True)
    transcript_path = out_dir / "transcript.json"

    if transcript_path.exists() and not force:
        print(f"using existing {transcript_path.relative_to(ROOT) if transcript_path.is_relative_to(ROOT) else transcript_path}")
        return read_json(transcript_path)

    t0 = time.perf_counter()
    print(f"normalizing {audio.name} ...")
    source_lufs = integrated_lufs(audio)
    duration = normalize_audio(audio, normalized)
    normalized_lufs = integrated_lufs(normalized)
    print(
        f"  duration {duration:.1f}s ({fmt_ts(duration)}), 16 kHz mono FLAC, "
        f"loudness {source_lufs if source_lufs is not None else '?'} → "
        f"{normalized_lufs if normalized_lufs is not None else '?'} LUFS"
    )

    chunks = choose_chunks(normalized, duration, target=target_chunk)
    print(f"  {len(chunks)} chunk(s), target ~{target_chunk:.0f}s")
    for c in chunks:
        print(f"  - chunk {c['index']}: {fmt_ts(c['start'])}–{fmt_ts(c['end'])} ({c['end']-c['start']:.1f}s, aligned={c['aligned']})")

    all_segments: list[dict] = []
    all_words: list[dict] = []
    chunk_records = []

    for c in chunks:
        idx = c["index"]
        start, end = float(c["start"]), float(c["end"])
        path = chunks_dir / f"chunk-{idx:03d}.flac"
        cut_chunk(normalized, start, end, path)
        digest = sha256_file(path)
        cache = chunks_dir / f"chunk-{idx:03d}-{digest[:12]}.response.json"
        t_chunk = time.perf_counter()
        if cache.exists() and not force:
            resp = read_json(cache)
            cache_hit = True
        else:
            resp = groq_transcribe_chunk(path, api_key=api_key, language=language, prompt=prompt)
            write_json(cache, resp)
            cache_hit = False
        segs = _abs_segments(resp, start, idx)
        words = _abs_words(resp, start, idx)
        all_segments.extend(segs)
        all_words.extend(words)
        elapsed = time.perf_counter() - t_chunk
        chunk_records.append(
            {
                "index": idx,
                "start": start,
                "end": end,
                "duration": round(end - start, 3),
                "aligned": c["aligned"],
                "sha256": digest,
                "cache_hit": cache_hit,
                "segments": len(segs),
                "words": len(words),
                "elapsed": round(elapsed, 2),
            }
        )
        print(f"  chunk {idx}: {len(segs)} segments, {len(words)} words, {elapsed:.1f}s {'(cache)' if cache_hit else ''}")

    all_segments.sort(key=lambda s: (s["start"], s["chunk"]))
    all_words.sort(key=lambda w: (w["start"], w["chunk"]))
    full_text = " ".join(s["text"].strip() for s in all_segments).strip()
    transcript = {
        "source": str(audio),
        "duration": round(duration, 3),
        "language": language,
        "source_lufs": source_lufs,
        "normalized_lufs": normalized_lufs,
        "model": GROQ_MODEL,
        "prompt": prompt,
        "chunks": chunk_records,
        "segments": all_segments,
        "words": all_words,
        "text": full_text,
        "elapsed": round(time.perf_counter() - t0, 2),
    }
    write_json(transcript_path, transcript)

    txt_path = out_dir / "transcript.txt"
    lines = [f"[{fmt_ts(s['start'])}–{fmt_ts(s['end'])}] {s['text']}" for s in all_segments]
    txt_path.write_text("\n".join(lines) + "\n", encoding="utf-8")

    # Transcript is cached above; drop bulky normalized audio/chunk files from the lecture work dir.
    normalized.unlink(missing_ok=True)
    shutil.rmtree(chunks_dir, ignore_errors=True)

    print(f"wrote {transcript_path} and {txt_path}")
    print(f"  total {len(all_segments)} segments, {len(all_words)} words, {len(full_text)} chars, wall {transcript['elapsed']:.1f}s")
    return transcript


def main() -> None:
    ap = argparse.ArgumentParser(description="Phase 0: Groq Whisper transcription")
    ap.add_argument("audio", type=Path)
    ap.add_argument("--out-dir", type=Path, default=ROOT / "samples" / "phase0-output")
    ap.add_argument("--language", default="cs")
    ap.add_argument("--prompt", default=DEFAULT_PROMPT)
    ap.add_argument("--target-chunk", type=float, default=480.0)
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()
    transcribe_file(
        args.audio,
        args.out_dir,
        language=args.language,
        prompt=args.prompt,
        target_chunk=args.target_chunk,
        force=args.force,
    )


if __name__ == "__main__":
    main()
