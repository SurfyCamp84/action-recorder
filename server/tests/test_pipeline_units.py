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
