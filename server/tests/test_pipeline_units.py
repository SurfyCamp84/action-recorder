import json
from pathlib import Path

from app import pipeline


def test_split_transcript_chunks_short():
    transcript = {
        "segments": [
            {"start": 0, "end": 10, "text": "a" * 100},
            {"start": 10, "end": 20, "text": "b" * 100},
        ]
    }
    chunks = pipeline.p0notes._split_transcript_chunks(transcript, max_chars=10000, max_seconds=1200)
    assert len(chunks) == 1
    assert "a" * 100 in chunks[0]


def test_split_transcript_chunks_long_map_reduce():
    segs = []
    for i in range(60):
        segs.append({"start": i * 60, "end": i * 60 + 55, "text": f"věta číslo {i} " + ("text " * 20)})
    chunks = pipeline.p0notes._split_transcript_chunks({"segments": segs}, max_chars=4000, max_seconds=1200)
    assert len(chunks) > 1
    assert all(chunks)


def test_merge_analyses_dedupes_entities_and_cues():
    a1 = {
        "topic": "Romantismus",
        "entities": [{"name": "Dziady", "type": "work", "spoken_as": ["džady"], "role": "", "facts": ["f1"], "source": [{"start": 1, "end": 2}]}],
        "definitions": [{"term": "epos", "definition": "kratší", "source": []}],
        "exam_cues": [{"topic": "t", "quote": "q q q q", "reason": "cue", "confidence": 0.5}],
        "uncertain": [],
    }
    a2 = {
        "topic": "Romantismus",
        "entities": [{"name": "Dziady", "type": "work", "spoken_as": ["Žady"], "role": "", "facts": ["f2", "f1"], "source": [{"start": 3, "end": 4}]}],
        "definitions": [{"term": "Epos", "definition": "delší definice", "source": []}],
        "exam_cues": [{"topic": "t", "quote": "q q q q", "reason": "cue", "confidence": 0.9}],
        "uncertain": [{"note": "nejasné"}],
    }
    merged = pipeline.p0notes._normalize_analysis(pipeline.p0notes._merge_analyses([a1, a2]))
    assert len(merged["entities"]) == 1
    assert set(merged["entities"][0]["facts"]) == {"f1", "f2"}
    assert merged["definitions"][0]["definition"] == "delší definice"
    assert len(merged["exam_cues"]) == 1 and merged["exam_cues"][0]["confidence"] == 0.9
    assert len(merged["uncertain"]) == 1


def test_normalize_editor_output_has_lecture_sections_and_theme():
    raw = {
        "lecture_sections": [{"heading": "Aktuální", "bullets": [{"text": "jen tato hodina"}]}],
        "sections": [{"heading": "Sloučené", "bullets": [{"text": "staré i nové"}]}],
        "summary": ["Shrnutí tématu"],
        "exam": {"will": [{"topic": "T", "detail": "bude"}], "wont": []},
    }
    theme, lecture = pipeline.p0notes._normalize_theme_doc(
        raw,
        existing_theme={"lectures": [{"id": "old", "title": "Old"}]},
        lecture_entry={"id": "new", "title": "New", "date": "2026-12-22", "theme": "Romantismus"},
        subject="Čeština",
        teacher="Neuvedeno",
        theme="Romantismus",
        year=2026,
        draft={"title": "New", "sections": [{"heading": "Draft", "bullets": [{"text": "draft"}]}], "exam_flags": []},
    )
    assert [l["id"] for l in theme["lectures"]] == ["old", "new"]
    assert theme["sections"][0]["heading"] == "Sloučené"
    assert lecture["sections"][0]["heading"] == "Aktuální"
    assert lecture["sections"][0]["bullets"][0]["text"] == "jen tato hodina"


def test_concat_mixed_adts_and_m4a_segments(tmp_path):
    import shutil
    import subprocess

    if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
        return
    aac = tmp_path / "segment-000.aac"
    m4a = tmp_path / "segment-001.m4a"
    subprocess.run(
        ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=0.4",
         "-ar", "16000", "-ac", "1", "-c:a", "aac", "-b:a", "32k", "-f", "adts", str(aac)],
        check=True,
    )
    subprocess.run(
        ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=660:duration=0.4",
         "-ar", "44100", "-ac", "1", "-c:a", "aac", "-b:a", "32k", str(m4a)],
        check=True,
    )
    out = pipeline.concat_audio([aac, m4a], tmp_path)
    assert out.exists() and out.stat().st_size > 1000
    probe = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(out)],
        capture_output=True, text=True, check=True,
    )
    assert float(probe.stdout.strip()) > 0.6


def test_render_keeps_multiple_balanced_bold_pairs():
    r = pipeline.p0render
    assert r._clean_inline("**A** a **B**") == "**A** a **B**"
    assert r._clean_inline("**A") == "A"
    assert "**A**" in r.build_markdown({"theme": "T", "sections": [{"heading": "H", "bullets": [{"text": "**A** a **B**", "subbullets": []}]}]})


def test_normalize_silent_audio_does_not_fail(tmp_path):
    import shutil
    import subprocess

    if not shutil.which("ffmpeg"):
        return
    src = tmp_path / "silence.wav"
    dst = tmp_path / "out.flac"
    subprocess.run(
        ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono",
         "-t", "1", str(src)],
        check=True,
    )
    duration = pipeline.p0common.normalize_audio(src, dst)
    assert dst.exists() and duration > 0.5


def test_config_load_env_ignores_permission_error(monkeypatch):
    from app import config

    def boom(*_a, **_k):
        raise PermissionError("denied")

    monkeypatch.setattr(config, "load_dotenv", boom)
    config._load_env()  # must not raise
