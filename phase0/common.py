"""Shared helpers for the Phase 0 quality spike."""

from __future__ import annotations

import hashlib
import json
import math
import os
import re
import subprocess
import sys
from pathlib import Path

from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parents[1]
load_dotenv(ROOT / ".env")


def die(msg: str) -> "None":
    print(f"ERROR: {msg}", file=sys.stderr)
    raise SystemExit(1)


def run(cmd: list[str], *, check: bool = True) -> subprocess.CompletedProcess:
    p = subprocess.run(cmd, capture_output=True, text=True)
    if check and p.returncode != 0:
        raise RuntimeError(f"command failed ({p.returncode}): {' '.join(cmd)}\n{p.stderr[-2000:]}")
    return p


def probe_duration(path: Path) -> float:
    p = run(
        [
            "ffprobe",
            "-v",
            "error",
            "-show_entries",
            "format=duration",
            "-of",
            "default=nw=1:nk=1",
            str(path),
        ]
    )
    return float(p.stdout.strip())


def normalize_audio(src: Path, dst: Path) -> float:
    """Convert to 16 kHz mono FLAC, high-pass + loudness normalize."""
    dst.parent.mkdir(parents=True, exist_ok=True)
    run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            str(src),
            "-vn",
            "-ac",
            "1",
            "-ar",
            "16000",
            "-af",
            "highpass=f=80,loudnorm=I=-16:TP=-1.5:LRA=11",
            "-c:a",
            "flac",
            str(dst),
        ]
    )
    return probe_duration(dst)


def find_silences(audio: Path, noise_db: int = -35, min_dur: float = 0.35) -> list[tuple[float, float]]:
    p = run(
        [
            "ffmpeg",
            "-hide_banner",
            "-nostats",
            "-i",
            str(audio),
            "-af",
            f"silencedetect=noise={noise_db}dB:d={min_dur}",
            "-f",
            "null",
            "-",
        ],
        check=False,
    )
    text = p.stderr
    starts = [float(m.group(1)) for m in re.finditer(r"silence_start:\s*([0-9.]+)", text)]
    ends = [float(m.group(1)) for m in re.finditer(r"silence_end:\s*([0-9.]+)", text)]
    silences = []
    for i, start in enumerate(starts):
        end = ends[i] if i < len(ends) else None
        if end is not None and end > start:
            silences.append((start, end))
    return silences


def choose_chunks(audio: Path, duration: float, target: float = 480.0, max_single: float = 600.0) -> list[dict]:
    """Pick silence-aligned chunk boundaries; fall back to even splits."""
    if duration <= max_single:
        return [{"index": 0, "start": 0.0, "end": duration, "aligned": True}]

    n = max(2, math.ceil(duration / target))
    ideals = [duration * i / n for i in range(1, n)]

    def pick(silences: list[tuple[float, float]]) -> tuple[list[float], bool]:
        chosen: list[float] = []
        prev = 0.0
        all_aligned = True
        for ideal in ideals:
            window = 60.0
            candidates = []
            for s, e in silences:
                mid = (s + e) / 2.0
                if abs(mid - ideal) <= window and mid > prev + 120.0 and mid < duration - 120.0:
                    candidates.append((abs(mid - ideal), mid))
            if candidates:
                mid = min(candidates)[1]
                chosen.append(mid)
            else:
                all_aligned = False
                chosen.append(ideal)
            prev = chosen[-1]
        return chosen, all_aligned

    # The noise floor varies by room/phone. Try a strict threshold first, then
    # progressively more sensitive ones until every ideal boundary lands in a pause.
    boundaries_vals: list[float] = ideals
    all_aligned = False
    for noise in (-35, -30, -28):
        vals, all_aligned = pick(find_silences(audio, noise_db=noise, min_dur=0.35))
        boundaries_vals = vals
        if all_aligned:
            break

    chunks = []
    start = 0.0
    for i, end in enumerate(boundaries_vals + [duration]):
        chunks.append(
            {
                "index": i,
                "start": round(start, 3),
                "end": round(end, 3),
                "aligned": True if i == len(boundaries_vals) else all_aligned,
            }
        )
        start = end
    return chunks


def cut_chunk(audio: Path, start: float, end: float, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    run(
        [
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-ss",
            f"{start:.3f}",
            "-t",
            f"{max(0.001, end - start):.3f}",
            "-i",
            str(audio),
            "-ac",
            "1",
            "-ar",
            "16000",
            "-c:a",
            "flac",
            str(dst),
        ]
    )


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def fmt_ts(seconds: float) -> str:
    seconds = max(0, int(round(seconds)))
    return f"{seconds // 60:02d}:{seconds % 60:02d}"


def read_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(tmp, path)
