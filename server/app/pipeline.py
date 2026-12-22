"""Bridge between the FastAPI/worker app and the Phase 0 transcription/notes pipeline."""

from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

import requests
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from . import config, storage
from .models import (
    AudioSegment,
    Lecture,
    LectureExamFlag,
    LectureNote,
    Subject,
    Teacher,
    Theme,
    ThemeLecture,
    ThemeVersion,
    Transcript,
    TranscriptSegment,
    YearDocument,
    utcnow,
)

# Phase 0 modules use absolute imports (`common`, `quality`, ...), so put the folder on sys.path.
_PHASE0_DIR = str(config.phase0_dir())
if _PHASE0_DIR not in sys.path:
    sys.path.insert(0, _PHASE0_DIR)

import common as p0common  # noqa: E402
import notes as p0notes  # noqa: E402
import render as p0render  # noqa: E402
import transcribe as p0transcribe  # noqa: E402


def _run(cmd: list[str], timeout: int = 1800) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)


def concat_audio(segment_paths: list[Path], work_dir: Path) -> Path:
    """Combine uploaded lecture segments into one audio file for transcription."""
    if not segment_paths:
        raise RuntimeError("lecture has no audio segments")
    if len(segment_paths) == 1:
        return segment_paths[0]
    work_dir.mkdir(parents=True, exist_ok=True)
    out_path = work_dir / "lecture-source.m4a"
    # Decode every segment independently (ADTS/M4A, possibly mixed sample rates) and
    # concatenate PCM via filter_complex, then encode once. More robust than concat demuxer.
    cmd: list[str] = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y"]
    for p in segment_paths:
        cmd += ["-i", str(p)]
    n = len(segment_paths)
    filter_complex = "".join(f"[{i}:a:0]" for i in range(n)) + f"concat=n={n}:v=0:a=1[outa]"
    cmd += [
        "-filter_complex",
        filter_complex,
        "-map",
        "[outa]",
        "-vn",
        "-ac",
        "1",
        "-ar",
        "16000",
        "-c:a",
        "aac",
        "-b:a",
        "64k",
        str(out_path),
    ]
    proc = _run(cmd)
    if proc.returncode != 0 or not out_path.exists():
        raise RuntimeError(f"ffmpeg concat failed: {proc.stderr[-800:]}")
    return out_path


def transcribe_lecture(lecture: Lecture, segment_paths: list[Path], work_dir: Path) -> dict:
    work_dir.mkdir(parents=True, exist_ok=True)
    audio_path = concat_audio(segment_paths, work_dir)
    transcript = p0transcribe.transcribe_file(
        audio_path,
        work_dir,
        language="cs",
        prompt=p0transcribe.DEFAULT_PROMPT,
        force=False,
    )
    return transcript


def _openai_chat(system: str, user: str, *, effort: str, max_tokens: int = 16000) -> dict:
    api_key = os.environ.get("OPENCODE_API_KEY", "").strip()
    base_url = os.environ.get("OPENCODE_BASE_URL", "https://opencode.ai/inference/go/openai/v1").strip()
    model = os.environ.get("OPENCODE_MODEL", p0notes.ALLOWED_MODEL).strip()
    if model != p0notes.ALLOWED_MODEL:
        raise RuntimeError(f"OPENCODE_MODEL must be {p0notes.ALLOWED_MODEL!r}; refusing {model!r}")
    if effort not in p0notes.ALLOWED_EFFORTS:
        raise RuntimeError(f"unsupported reasoning effort {effort!r}")
    if not api_key:
        raise RuntimeError("OPENCODE_API_KEY is missing")
    resp, _ = p0notes._call_opencode(
        api_key=api_key,
        base_url=base_url,
        system=system,
        user=user,
        effort=effort,
        max_tokens=max_tokens,
        stage="theme-suggest",
    )
    if resp.status_code != 200:
        raise RuntimeError(f"OpenCode Go HTTP {resp.status_code}: {resp.text[:300]}")
    data = resp.json()
    choices = data.get("choices") or []
    if not choices:
        raise RuntimeError("no choices from model")
    content = (choices[0].get("message") or {}).get("content") or ""
    return p0notes._extract_json(content)


def suggest_theme(transcript_text: str, existing_themes: list[str], subject: str, year) -> str:
    """Suggest a bigger theme from the transcript (low effort), falling back safely."""
    fallback = existing_themes[0] if existing_themes else "Obecné"
    if os.environ.get("LECTURE_NOTES_DISABLE_THEME_AI", "").strip() in {"1", "true", "yes"}:
        return fallback
    if not os.environ.get("OPENCODE_API_KEY", "").strip():
        return fallback
    system = """Jsi pomocník pro třídění výpisků z českých vysokoškolských přednášek. Z přepisu urči VĚTŠÍ TÉMA přednášky (např. Romantismus, Realismus, Osvícenství, Baroko). Pokud se hodí některé z existujících témat, použij přesně jeho název; jinak navrhni krátký výstižný název (1–3 slova). Vrať POUZE JSON: {"theme": "...", "confidence": 0.0}"""
    user = f"Předmět: {subject}\nRok: {year}\nExistující témata: {existing_themes}\n\nPŘEPIS (zkráceně):\n{transcript_text[:9000]}"
    try:
        data = _openai_chat(system, user, effort="low", max_tokens=16000)
        theme = str(data.get("theme") or "").strip()[:80]
        if not theme:
            return fallback
        for existing in existing_themes:
            if existing.lower() == theme.lower():
                return existing
        return theme
    except Exception:
        return fallback


def _theme_doc_from_row(theme: Theme, subject_name: str, teacher_name: str, lectures_meta: list[dict]) -> dict:
    return {
        "year": theme.year_document.year if theme.year_document else None,
        "subject": subject_name,
        "teacher": teacher_name,
        "theme": theme.name,
        "lectures": lectures_meta,
        "sections": theme.notes_json or [],
        "summary": theme.summary_json or [],
        "exam": theme.exam_json or {"will": [], "wont": []},
    }


def theme_lectures_meta(session: Session, theme_id: int) -> list[dict]:
    rows = session.execute(
        select(ThemeLecture, Lecture)
        .join(Lecture, Lecture.id == ThemeLecture.lecture_id)
        .where(ThemeLecture.theme_id == theme_id)
        .order_by(ThemeLecture.order, ThemeLecture.added_at)
    ).all()
    out = []
    for tl, lec in rows:
        out.append(
            {
                "id": lec.id,
                "title": lec.title or (lec.notes[-1].title if lec.notes else ""),
                "date": (lec.recorded_at.date().isoformat() if lec.recorded_at else ""),
            }
        )
    return out


def build_year_doc(session: Session, year_doc: YearDocument) -> dict:
    subject = year_doc.subject
    teacher_name = subject.teacher.name if subject.teacher else "Neuvedeno"
    themes = []
    for theme in sorted(year_doc.themes, key=lambda t: (t.order, t.id)):
        themes.append(_theme_doc_from_row(theme, subject.name, teacher_name, theme_lectures_meta(session, theme.id)))
    return {"year": year_doc.year, "subject": subject.name, "themes": themes}


def render_theme_and_year(session: Session, year_doc: YearDocument, theme: Theme) -> dict:
    subject = year_doc.subject
    teacher_name = subject.teacher.name if subject.teacher else "Neuvedeno"
    year_doc_json = build_year_doc(session, year_doc)

    theme_doc = _theme_doc_from_row(theme, subject.name, teacher_name, theme_lectures_meta(session, theme.id))
    tdir = storage.theme_dir(year_doc.year, subject.name, theme.name)
    tpath = tdir / "current.json"
    tpath.write_text(json.dumps(theme_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    p0render.render_notes(
        tpath,
        tdir,
        md_name="current.md",
        docx_name="current.docx",
        html_name="current.html",
        pdf_name="current.pdf",
        make_pdf=True,
    )

    ydir = storage.document_dir(year_doc.year, subject.name)
    ypath = ydir / "year.json"
    ypath.write_text(json.dumps(year_doc_json, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    p0render.render_notes(
        ypath,
        ydir,
        md_name="year.md",
        docx_name="year.docx",
        html_name="year.html",
        pdf_name="year.pdf",
        make_pdf=True,
    )
    return {"theme_dir": str(tdir), "document_dir": str(ydir), "year_json": str(ypath)}


def _lecture_render_doc(lecture_doc: dict) -> dict:
    return {
        "theme": lecture_doc.get("title") or "Výpisky z přednášky",
        "subject": lecture_doc.get("subject", ""),
        "teacher": lecture_doc.get("teacher", ""),
        "sections": lecture_doc.get("sections") or [],
        "summary": [],
        "exam": {"will": [], "wont": []},
    }


def write_lecture_files(lecture_id: str, lecture_doc: dict) -> dict:
    ldir = storage.lecture_dir(lecture_id)
    notes_path = ldir / "notes.json"
    notes_path.write_text(json.dumps(lecture_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    wrapper = _lecture_render_doc(lecture_doc)
    wrapper_path = ldir / "notes-render.json"
    wrapper_path.write_text(json.dumps(wrapper, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    p0render.render_notes(
        wrapper_path,
        ldir,
        md_name="notes.md",
        docx_name="notes.docx",
        html_name="notes.html",
        pdf_name="notes.pdf",
        make_pdf=True,
    )
    markdown = p0render.build_markdown(wrapper)
    (ldir / "notes.md").write_text(markdown, encoding="utf-8")
    return {"lecture_dir": str(ldir), "notes_json": str(notes_path), "markdown": markdown}


def latest_transcript(session: Session, lecture_id: str) -> Transcript | None:
    return session.scalar(
        select(Transcript).where(Transcript.lecture_id == lecture_id).order_by(Transcript.id.desc()).limit(1)
    )


def latest_lecture_note(session: Session, lecture_id: str) -> LectureNote | None:
    return session.scalar(
        select(LectureNote).where(LectureNote.lecture_id == lecture_id).order_by(LectureNote.version.desc()).limit(1)
    )


def ensure_theme(session: Session, lecture: Lecture, theme_name: str) -> Theme:
    year_doc = session.scalar(
        select(YearDocument).where(YearDocument.year == lecture.year, YearDocument.subject_id == lecture.subject_id)
    )
    if year_doc is None:
        year_doc = YearDocument(
            year=lecture.year,
            subject_id=lecture.subject_id,
            title=f"{lecture.subject.name} {lecture.year}",
        )
        session.add(year_doc)
        session.flush()
    theme = session.scalar(select(Theme).where(Theme.year_document_id == year_doc.id, Theme.name == theme_name))
    if theme is None:
        max_order = session.scalar(select(func.max(Theme.order)).where(Theme.year_document_id == year_doc.id)) or 0
        theme = Theme(
            year_document_id=year_doc.id,
            name=theme_name,
            order=int(max_order) + 1,
            notes_json=[],
            summary_json=[],
            exam_json={"will": [], "wont": []},
            current_version=0,
        )
        session.add(theme)
        session.flush()
    return theme


def existing_theme_doc(session: Session, theme: Theme) -> dict:
    if theme.current_version <= 0:
        return {}
    subject = theme.year_document.subject
    teacher_name = subject.teacher.name if subject.teacher else "Neuvedeno"
    return _theme_doc_from_row(theme, subject.name, teacher_name, theme_lectures_meta(session, theme.id))


def run_notes_for_lecture(
    session: Session,
    lecture: Lecture,
    transcript: dict,
    work_dir: Path,
    *,
    theme: Theme,
    existing_theme_override: dict | None = None,
) -> dict:
    subject = lecture.subject
    teacher_name = lecture.teacher.name if lecture.teacher else (subject.teacher.name if subject.teacher else "Neuvedeno")
    existing = existing_theme_doc(session, theme) if existing_theme_override is None else existing_theme_override
    notes_out = work_dir / "notes"
    if notes_out.exists():
        shutil.rmtree(notes_out)
    notes_out.mkdir(parents=True, exist_ok=True)
    transcript_path = work_dir / "transcript.json"
    if not transcript_path.exists():
        transcript_path.write_text(json.dumps(transcript, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    theme_doc = p0notes.generate_notes(
        transcript_path,
        notes_out,
        style_path=config.style_path(),
        subject=subject.name,
        teacher=teacher_name,
        title=lecture.title or "",
        theme=theme.name,
        year=lecture.year,
        lecture_date=(lecture.recorded_at.date().isoformat() if lecture.recorded_at else ""),
        lecture_id=lecture.id,
        effort=config.notes_effort(),
        max_tokens=96000,
        edit_rounds=2,
        factcheck=os.environ.get("LECTURE_NOTES_FACTCHECK", "1").strip() not in {"0", "false", "no"},
        existing_theme=existing,
        reset_theme=False,
        force=True,
    )
    lecture_doc_path = notes_out / "lecture.json"
    lecture_doc = json.loads(lecture_doc_path.read_text(encoding="utf-8")) if lecture_doc_path.exists() else {}
    meta_path = notes_out / "notes.meta.json"
    meta = json.loads(meta_path.read_text(encoding="utf-8")) if meta_path.exists() else {}
    factcheck_path = notes_out / "factcheck.json"
    factcheck = json.loads(factcheck_path.read_text(encoding="utf-8")) if factcheck_path.exists() else {}
    return {
        "theme_doc": theme_doc,
        "lecture_doc": lecture_doc,
        "meta": meta,
        "factcheck": factcheck,
        "notes_out": notes_out,
    }


def save_transcript(session: Session, lecture: Lecture, transcript: dict) -> Transcript:
    prev_versions = session.scalars(select(Transcript.version).where(Transcript.lecture_id == lecture.id)).all()
    version = (max(prev_versions) if prev_versions else 0) + 1
    tr = Transcript(
        lecture_id=lecture.id,
        model=transcript.get("model", ""),
        language=transcript.get("language", "cs"),
        version=version,
        full_text=transcript.get("text", ""),
        source_lufs=transcript.get("source_lufs"),
        normalized_lufs=transcript.get("normalized_lufs"),
    )
    session.add(tr)
    session.flush()
    for seg in transcript.get("segments") or []:
        session.add(
            TranscriptSegment(
                transcript_id=tr.id,
                start=float(seg.get("start", 0.0)),
                end=float(seg.get("end", 0.0)),
                text=str(seg.get("text", "")),
            )
        )
    if transcript.get("duration"):
        lecture.duration = float(transcript["duration"])
    session.flush()
    return tr


def save_lecture_note(
    session: Session,
    lecture: Lecture,
    theme: Theme | None,
    lecture_doc: dict,
    meta: dict,
) -> LectureNote:
    prev_note_versions = session.scalars(select(LectureNote.version).where(LectureNote.lecture_id == lecture.id)).all()
    note_version = (max(prev_note_versions) if prev_note_versions else 0) + 1
    files = write_lecture_files(lecture.id, lecture_doc)
    note_row = LectureNote(
        lecture_id=lecture.id,
        subject_id=lecture.subject_id,
        theme_id=theme.id if theme is not None else None,
        version=note_version,
        title=lecture_doc.get("title") or lecture.title or "",
        notes_json=lecture_doc,
        markdown=files.get("markdown", ""),
        model=meta.get("model") or "",
        prompt_hash=meta.get("prompt_hash") or "",
        status="done",
    )
    session.add(note_row)
    if not lecture.title:
        lecture.title = note_row.title
    session.flush()
    for flag in lecture_doc.get("exam_flags") or []:
        if not isinstance(flag, dict):
            continue
        sources = flag.get("source") or []
        first = sources[0] if isinstance(sources, list) and sources and isinstance(sources[0], dict) else {}
        session.add(
            LectureExamFlag(
                lecture_notes_id=note_row.id,
                lecture_id=lecture.id,
                topic=str(flag.get("topic") or ""),
                quote=str(flag.get("quote") or ""),
                start=float(first.get("start", 0.0)) if first else None,
                end=float(first.get("end", 0.0)) if first else None,
                reason=str(flag.get("reason") or "cue"),
                confidence=float(flag.get("confidence") or 0.0),
                verified=True,
            )
        )
    session.flush()
    return note_row


def _write_theme_version_file(session: Session, theme: Theme, render_info: dict) -> None:
    tdir = Path(render_info["theme_dir"])
    (tdir / "versions").mkdir(parents=True, exist_ok=True)
    version_doc = _theme_doc_from_row(
        theme,
        theme.year_document.subject.name,
        theme.year_document.subject.teacher.name if theme.year_document.subject.teacher else "Neuvedeno",
        theme_lectures_meta(session, theme.id),
    )
    (tdir / "versions" / f"v{theme.current_version}.json").write_text(
        json.dumps(version_doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


def update_theme_version(session: Session, theme: Theme, theme_doc: dict, meta: dict) -> dict:
    theme.notes_json = theme_doc.get("sections") or []
    theme.summary_json = theme_doc.get("summary") or []
    theme.exam_json = theme_doc.get("exam") or {"will": [], "wont": []}
    theme.current_version = int(theme.current_version or 0) + 1
    theme.updated_at = utcnow()
    if theme.year_document is not None:
        theme.year_document.updated_at = utcnow()
    session.add(
        ThemeVersion(
            theme_id=theme.id,
            version=theme.current_version,
            notes_json=theme.notes_json,
            summary_json=theme.summary_json,
            exam_json=theme.exam_json,
            prompt_hash=str(meta.get("prompt_hash") or ""),
            model=str(meta.get("model") or ""),
        )
    )
    session.flush()
    render_info = render_theme_and_year(session, theme.year_document, theme)
    _write_theme_version_file(session, theme, render_info)
    return {"theme_version": theme.current_version, **render_info}


def link_lecture_theme(session: Session, lecture: Lecture, theme: Theme) -> None:
    existing_link = session.scalar(
        select(ThemeLecture).where(ThemeLecture.theme_id == theme.id, ThemeLecture.lecture_id == lecture.id)
    )
    if existing_link is None:
        max_order = session.scalar(select(func.max(ThemeLecture.order)).where(ThemeLecture.theme_id == theme.id)) or 0
        session.add(ThemeLecture(theme_id=theme.id, lecture_id=lecture.id, order=int(max_order) + 1))
    # Do not overwrite a theme the user changed while this job was running.
    session.refresh(lecture, attribute_names=["theme_id"])
    if lecture.theme_id is None or lecture.theme_id == theme.id:
        lecture.theme_id = theme.id
        lecture.theme = theme
    lecture.status = "done"
    lecture.error = ""
    session.flush()


def save_processing_result(
    session: Session,
    lecture: Lecture,
    theme: Theme,
    transcript: dict,
    result: dict,
) -> dict:
    save_transcript(session, lecture, transcript)
    theme_doc = result["theme_doc"]
    lecture_doc = result["lecture_doc"]
    meta = result.get("meta") or {}
    note_row = save_lecture_note(session, lecture, theme, lecture_doc, meta)
    link_lecture_theme(session, lecture, theme)
    info = update_theme_version(session, theme, theme_doc, meta)
    return {"lecture_note_id": note_row.id, **info}


def _transcript_to_dict(tr: Transcript) -> dict:
    return {
        "text": tr.full_text,
        "model": tr.model,
        "language": tr.language,
        "segments": [{"start": s.start, "end": s.end, "text": s.text} for s in tr.segments],
    }


def _lecture_doc_from_note(lecture: Lecture, note: LectureNote) -> dict:
    doc = dict(note.notes_json or {})
    doc.setdefault("lecture_id", lecture.id)
    doc.setdefault("title", note.title or lecture.title)
    doc.setdefault("subject", lecture.subject.name if lecture.subject else "")
    doc.setdefault("teacher", lecture.teacher.name if lecture.teacher else "")
    doc.setdefault("theme", lecture.theme.name if lecture.theme else "")
    doc.setdefault("year", lecture.year)
    doc.setdefault("date", lecture.recorded_at.date().isoformat() if lecture.recorded_at else "")
    if "exam_flags" not in doc:
        doc["exam_flags"] = [
            {
                "topic": f.topic,
                "quote": f.quote,
                "reason": f.reason,
                "confidence": f.confidence,
                "source": ([{"start": f.start or 0.0, "end": f.end or 0.0}] if f.start is not None else []),
            }
            for f in note.flags
        ]
    return doc


def rebuild_theme_from_lectures(session: Session, theme: Theme, *, work_dir: Path | None = None) -> dict | None:
    """Rebuild a theme doc by replaying stored finalized lecture notes through the editor merge."""
    rows = session.execute(
        select(ThemeLecture, Lecture)
        .join(Lecture, Lecture.id == ThemeLecture.lecture_id)
        .where(ThemeLecture.theme_id == theme.id)
        .order_by(ThemeLecture.order, ThemeLecture.added_at)
    ).all()
    if not rows:
        return None
    year_doc = theme.year_document
    subject = year_doc.subject
    teacher_name = subject.teacher.name if subject.teacher else "Neuvedeno"
    existing: dict = {}
    final_meta: dict = {}
    used = 0
    for _tl, lec in rows:
        note = latest_lecture_note(session, lec.id)
        tr = latest_transcript(session, lec.id)
        if note is None or tr is None:
            continue
        lecture_doc = _lecture_doc_from_note(lec, note)
        transcript_dict = _transcript_to_dict(tr)
        result = p0notes.merge_lecture_into_theme(
            transcript=transcript_dict,
            lecture_doc=lecture_doc,
            existing_theme=existing,
            style_path=config.style_path(),
            subject=subject.name,
            teacher=teacher_name,
            theme=theme.name,
            year=year_doc.year,
            title=note.title or lec.title,
            factcheck_context="",
            effort=config.notes_effort(),
            max_tokens=96000,
            stage="rebuild-merge",
        )
        existing = result["theme_doc"]
        final_meta = result.get("meta") or {}
        used += 1
    if used == 0:
        return None
    final_meta.setdefault("prompt_hash", "")
    final_meta.setdefault("model", "")
    info = update_theme_version(session, theme, existing, final_meta)
    return {"theme_doc": existing, **info}


def render_year_only(session: Session, year_doc: YearDocument) -> None:
    year_doc_json = build_year_doc(session, year_doc)
    ydir = storage.document_dir(year_doc.year, year_doc.subject.name)
    ypath = ydir / "year.json"
    ypath.write_text(json.dumps(year_doc_json, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    p0render.render_notes(
        ypath,
        ydir,
        md_name="year.md",
        docx_name="year.docx",
        html_name="year.html",
        pdf_name="year.pdf",
        make_pdf=True,
    )
