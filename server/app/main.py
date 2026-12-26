"""FastAPI application: REST API for the Android app + web review UI."""

from __future__ import annotations

import hashlib
import html as html_lib
import json
import os
import re
import shutil
import subprocess
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates
from pydantic import BaseModel, Field
from sqlalchemy import func, or_, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from . import config, pipeline, security, storage
from .db import get_db, init_db, session_scope
from .models import (
    AudioSegment,
    Device,
    Job,
    Lecture,
    LectureExamFlag,
    LectureNote,
    Setting,
    StyleSample,
    Subject,
    Teacher,
    Theme,
    ThemeLecture,
    ThemeVersion,
    Transcript,
    YearDocument,
    utcnow,
)
from .seed import seed_subjects

BASE_DIR = Path(__file__).resolve().parent
templates = Jinja2Templates(directory=str(BASE_DIR / "templates"))
SESSION_COOKIE = "lecture_session"
APP_VERSION = "0.8.1"


def _md_bold(text) -> str:
    s = html_lib.escape(str(text or ""))
    return re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)


templates.env.filters["md_bold"] = _md_bold


# ---------------------------------------------------------------------------
# Pydantic request models
# ---------------------------------------------------------------------------

class LectureCreate(BaseModel):
    year: int = 2026
    subject_id: int
    theme: str | None = None
    title: str = ""
    recorded_at: str | None = None


class ThemeRestore(BaseModel):
    version: int


class TeacherCreate(BaseModel):
    name: str
    notes: str = ""


class SubjectCreate(BaseModel):
    name: str
    teacher_id: int | None = None
    keyterms: str = ""


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def _parse_dt(value: str | None) -> datetime:
    if not value:
        return utcnow()
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if dt.tzinfo is not None:
            dt = dt.astimezone(timezone.utc).replace(tzinfo=None)
        return dt
    except ValueError:
        return utcnow()


def _probe_duration(path: Path) -> float:
    try:
        p = subprocess.run(
            [
                "ffprobe",
                "-v",
                "error",
                "-show_entries",
                "format=duration",
                "-of",
                "default=nw=1:nk=1",
                str(path),
            ],
            capture_output=True,
            text=True,
            timeout=30,
        )
        return float(p.stdout.strip()) if p.returncode == 0 else 0.0
    except Exception:
        return 0.0


def _subject_json(subject: Subject) -> dict:
    return {
        "id": subject.id,
        "name": subject.name,
        "code": subject.code or "",
        "teacher_id": subject.teacher_id,
        "teacher_name": subject.teacher.name if subject.teacher else "",
        "keyterms": subject.keyterms or "",
    }


def _lecture_json(session: Session, lec: Lecture) -> dict:
    theme = session.get(Theme, lec.theme_id) if lec.theme_id else None
    tr = pipeline.latest_transcript(session, lec.id)
    note = pipeline.latest_lecture_note(session, lec.id)
    job = session.scalar(select(Job).where(Job.lecture_id == lec.id).order_by(Job.id.desc()).limit(1))
    return {
        "id": lec.id,
        "year": lec.year,
        "subject_id": lec.subject_id,
        "subject_name": lec.subject.name if lec.subject else "",
        "teacher_id": lec.teacher_id,
        "teacher_name": lec.teacher.name if lec.teacher else (lec.subject.teacher.name if lec.subject and lec.subject.teacher else ""),
        "theme_id": lec.theme_id,
        "theme_name": theme.name if theme else "",
        "title": lec.title or (note.title if note else ""),
        "recorded_at": lec.recorded_at.isoformat() if lec.recorded_at else None,
        "duration": lec.duration or 0.0,
        "status": lec.status,
        "error": lec.error or "",
        "created_at": lec.created_at.isoformat() if lec.created_at else None,
        "segments": len(lec.segments or []),
        "has_transcript": tr is not None,
        "has_notes": note is not None,
        "job_id": job.id if job else None,
        "job_status": job.status if job else None,
    }


def _theme_doc(session: Session, theme: Theme) -> dict:
    subject = theme.year_document.subject
    teacher_name = subject.teacher.name if subject.teacher else "Neuvedeno"
    return pipeline._theme_doc_from_row(theme, subject.name, teacher_name, pipeline.theme_lectures_meta(session, theme.id))


def _year_doc_json(session: Session, yd: YearDocument) -> dict:
    return pipeline.build_year_doc(session, yd)


def _lecture_audio_path(session: Session, lec: Lecture) -> Path:
    concat = storage.lecture_work_dir(lec.id) / "lecture-source.m4a"
    if concat.exists():
        return concat
    segments = list(
        session.scalars(
            select(AudioSegment).where(AudioSegment.lecture_id == lec.id).order_by(AudioSegment.index)
        ).all()
    )
    if not segments:
        raise HTTPException(status_code=404, detail="audio not found")
    paths = [storage.data_root() / seg.path for seg in segments]
    paths = [p for p in paths if p.exists()]
    if not paths:
        raise HTTPException(status_code=404, detail="audio not found")
    if len(paths) == 1:
        return paths[0]
    try:
        return pipeline.concat_audio(paths, storage.lecture_work_dir(lec.id))
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=409, detail="audio is still being prepared") from exc


def _latest_job(session: Session, lecture_id: str) -> Job | None:
    return session.scalar(select(Job).where(Job.lecture_id == lecture_id).order_by(Job.id.desc()).limit(1))


def _runtime_info() -> dict:
    return {
        "data_dir": str(config.data_dir()),
        "db_url": config.db_url(),
        "model": os.environ.get("OPENCODE_MODEL", pipeline.p0notes.ALLOWED_MODEL),
        "allowed_model": pipeline.p0notes.ALLOWED_MODEL,
        "model_ok": os.environ.get("OPENCODE_MODEL", pipeline.p0notes.ALLOWED_MODEL).strip() == pipeline.p0notes.ALLOWED_MODEL,
        "effort": config.notes_effort(),
        "seed_year": config.seed_year(),
        "groq_configured": bool(os.environ.get("GROQ_API_KEY", "").strip()),
        "opencode_configured": bool(os.environ.get("OPENCODE_API_KEY", "").strip()),
        "public_url": config.public_url(),
        "style_path": str(config.style_path()),
        "version": APP_VERSION,
        "ffmpeg_available": bool(shutil.which("ffmpeg")),
        "libreoffice_available": bool(shutil.which("soffice") or shutil.which("libreoffice")),
        "data_dir_writable": os.access(config.data_dir(), os.W_OK),
    }


def _active_job(session: Session, lecture_id: str) -> Job | None:
    return session.scalar(
        select(Job)
        .where(Job.lecture_id == lecture_id, Job.status.in_(["queued", "running"]))
        .order_by(Job.id.desc())
        .limit(1)
    )


def _enqueue_lecture(session: Session, lecture: Lecture, *, idempotent: bool = True) -> Job:
    if idempotent:
        active = _active_job(session, lecture.id)
        if active is not None:
            return active
    lecture.status = "queued"
    lecture.error = ""
    job = Job(lecture_id=lecture.id, stage="process", status="queued", progress="queued")
    session.add(job)
    session.commit()
    session.refresh(job)
    return job


def _require_web(request: Request) -> dict:
    sess = security.read_session_cookie(request.cookies.get(SESSION_COOKIE, ""))
    if not sess:
        raise HTTPException(status_code=303, headers={"Location": "/login"})
    return sess


def _check_csrf(session: dict, token: str | None) -> None:
    if not security.verify_csrf(session, token or ""):
        raise HTTPException(status_code=400, detail="Invalid CSRF token")


def _render(request: Request, name: str, **ctx):
    ctx.setdefault("app_version", APP_VERSION)
    ctx.setdefault("csrf_token", (security.read_session_cookie(request.cookies.get(SESSION_COOKIE, "")) or {}).get("csrf", ""))
    return templates.TemplateResponse(request=request, name=name, context=ctx)


def _redirect(url: str) -> RedirectResponse:
    return RedirectResponse(url=url, status_code=303)


# ---------------------------------------------------------------------------
# API dependencies
# ---------------------------------------------------------------------------

def require_device(
    authorization: str | None = Header(default=None),
    db: Session = Depends(get_db),
) -> Device:
    token = ""
    if authorization and authorization.lower().startswith("bearer "):
        token = authorization[7:].strip()
    if not token:
        raise HTTPException(status_code=401, detail="Missing bearer token")
    dev = db.scalar(select(Device).where(Device.token_hash == security.hash_token(token), Device.revoked_at.is_(None)))
    if dev is None:
        raise HTTPException(status_code=401, detail="Invalid device token")
    dev.last_seen = utcnow()
    db.commit()
    return dev


# ---------------------------------------------------------------------------
# App factory
# ---------------------------------------------------------------------------

def create_app() -> FastAPI:
    app = FastAPI(title="Lecture Notes", version=APP_VERSION)
    static_dir = BASE_DIR / "static"
    static_dir.mkdir(exist_ok=True)
    app.mount("/static", StaticFiles(directory=str(static_dir)), name="static")

    init_db()
    with session_scope() as session:
        seed_subjects(session, config.seed_year())
        if config.admin_password():
            from .cli import ensure_admin

            ensure_admin(session, password=config.admin_password())
        session.commit()

    # ------------------------------------------------------------------ API
    @app.get("/api/health")
    def api_health():
        from .db import ping_db

        db_ok = ping_db()
        payload = {
            "status": "ok" if db_ok else "degraded",
            "db": db_ok,
            "version": APP_VERSION,
            "model": pipeline.p0notes.ALLOWED_MODEL,
            "model_env": os.environ.get("OPENCODE_MODEL", pipeline.p0notes.ALLOWED_MODEL),
            "reasoning_effort": config.notes_effort(),
            "groq_configured": bool(os.environ.get("GROQ_API_KEY", "").strip()),
            "opencode_configured": bool(os.environ.get("OPENCODE_API_KEY", "").strip()),
            "seed_year": config.seed_year(),
            "public_url": config.public_url(),
            "ffmpeg_available": bool(shutil.which("ffmpeg")),
            "libreoffice_available": bool(shutil.which("soffice") or shutil.which("libreoffice")),
            "data_dir_writable": os.access(config.data_dir(), os.W_OK),
        }
        if not db_ok:
            payload["error"] = "database unavailable"
            return JSONResponse(status_code=503, content=payload)
        return payload

    @app.get("/api/subjects")
    def api_subjects(_dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        return {"subjects": [_subject_json(s) for s in subjects]}

    @app.post("/api/lectures")
    def api_create_lecture(
        body: LectureCreate,
        idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
        _dev: Device = Depends(require_device),
        db: Session = Depends(get_db),
    ):
        idem = (idempotency_key or "").strip()[:120] or None
        if idem:
            existing = db.scalar(select(Lecture).where(Lecture.idempotency_key == idem))
            if existing is not None:
                return _lecture_json(db, existing)
        subject = db.get(Subject, body.subject_id)
        if subject is None:
            raise HTTPException(status_code=404, detail="subject not found")
        lec = Lecture(
            subject_id=subject.id,
            teacher_id=subject.teacher_id,
            year=int(body.year or config.seed_year()),
            title=(body.title or "").strip()[:300],
            recorded_at=_parse_dt(body.recorded_at),
            status="created",
            idempotency_key=idem,
        )
        db.add(lec)
        try:
            db.flush()
            theme_name = (body.theme or "").strip()
            if theme_name:
                theme = pipeline.ensure_theme(db, lec, theme_name[:200])
                lec.theme_id = theme.id
            db.commit()
        except IntegrityError:
            db.rollback()
            if not idem:
                raise
            existing = db.scalar(select(Lecture).where(Lecture.idempotency_key == idem))
            if existing is None:
                raise
            return _lecture_json(db, existing)
        db.refresh(lec)
        return _lecture_json(db, lec)

    @app.put("/api/lectures/{lecture_id}/segments/{index}")
    async def api_upload_segment(
        lecture_id: str,
        index: int,
        file: UploadFile = File(...),
        _dev: Device = Depends(require_device),
        db: Session = Depends(get_db),
    ):
        if index < 0 or index > 9999:
            raise HTTPException(status_code=400, detail="invalid segment index")
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        ext = Path(file.filename or "").suffix.lower()
        if ext not in config.allowed_audio_ext():
            ctype = (file.content_type or "").lower()
            if "aac" in ctype or "adts" in ctype:
                ext = ".aac"
            elif "mp4" in ctype or "m4a" in ctype:
                ext = ".m4a"
            elif "mpeg" in ctype or "mp3" in ctype:
                ext = ".mp3"
            elif "wav" in ctype:
                ext = ".wav"
            else:
                ext = ".aac"
        audio_dir = storage.lecture_audio_dir(lecture_id)
        tmp = audio_dir / f".upload-{index}-{uuid.uuid4().hex}{ext}"
        hasher = hashlib.sha256()
        size = 0
        limit = config.max_upload_bytes()
        try:
            with tmp.open("wb") as out:
                while True:
                    chunk = await file.read(1024 * 1024)
                    if not chunk:
                        break
                    size += len(chunk)
                    if size > limit:
                        raise HTTPException(status_code=413, detail="segment too large")
                    hasher.update(chunk)
                    out.write(chunk)
            if size == 0:
                raise HTTPException(status_code=400, detail="empty audio segment")
        except Exception:
            tmp.unlink(missing_ok=True)
            raise
        finally:
            await file.close()
        digest = hasher.hexdigest()
        existing = db.scalar(
            select(AudioSegment).where(AudioSegment.lecture_id == lecture_id, AudioSegment.index == index)
        )
        if existing is not None:
            if existing.sha256 == digest:
                tmp.unlink(missing_ok=True)
                return {
                    "lecture_id": lecture_id,
                    "index": index,
                    "sha256": digest,
                    "size": existing.size,
                    "duplicate": True,
                }
            tmp.unlink(missing_ok=True)
            raise HTTPException(status_code=409, detail="segment index already exists with different content")
        final = storage.lecture_segment_path(lecture_id, index, ext)
        tmp.replace(final)
        duration = _probe_duration(final)
        seg = AudioSegment(
            lecture_id=lecture_id,
            index=index,
            path=str(final.relative_to(storage.data_root())),
            sha256=digest,
            duration=duration,
            size=size,
        )
        db.add(seg)
        if lec.status in {"created", "uploading", "done"}:
            lec.status = "uploading"
        db.commit()
        return {
            "lecture_id": lecture_id,
            "index": index,
            "sha256": digest,
            "size": size,
            "duration": duration,
            "duplicate": False,
        }

    @app.post("/api/lectures/{lecture_id}/complete")
    def api_complete_lecture(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        if not lec.segments:
            raise HTTPException(status_code=400, detail="no audio segments uploaded")
        active = _active_job(db, lec.id)
        if active is not None:
            return {"lecture_id": lec.id, "status": lec.status, "job_id": active.id}
        if lec.status == "done":
            latest = _latest_job(db, lec.id)
            return {"lecture_id": lec.id, "status": "done", "job_id": latest.id if latest else None}
        job = _enqueue_lecture(db, lec)
        return {"lecture_id": lec.id, "status": lec.status, "job_id": job.id}

    @app.get("/api/lectures")
    def api_list_lectures(
        subject_id: int | None = None,
        year: int | None = None,
        theme_id: int | None = None,
        teacher_id: int | None = None,
        status: str | None = None,
        _dev: Device = Depends(require_device),
        db: Session = Depends(get_db),
    ):
        q = select(Lecture).order_by(Lecture.recorded_at.desc(), Lecture.created_at.desc())
        if subject_id is not None:
            q = q.where(Lecture.subject_id == subject_id)
        if year is not None:
            q = q.where(Lecture.year == year)
        if theme_id is not None:
            q = q.where(Lecture.theme_id == theme_id)
        if teacher_id is not None:
            q = q.where(Lecture.teacher_id == teacher_id)
        if status:
            q = q.where(Lecture.status == status)
        lectures = db.scalars(q).all()
        return {"lectures": [_lecture_json(db, l) for l in lectures]}

    @app.get("/api/lectures/{lecture_id}")
    def api_get_lecture(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        return _lecture_json(db, lec)

    @app.get("/api/lectures/{lecture_id}/transcript")
    def api_get_transcript(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        tr = pipeline.latest_transcript(db, lecture_id)
        if tr is None:
            raise HTTPException(status_code=404, detail="transcript not ready")
        return {
            "lecture_id": lecture_id,
            "model": tr.model,
            "language": tr.language,
            "text": tr.full_text,
            "source_lufs": tr.source_lufs,
            "normalized_lufs": tr.normalized_lufs,
            "segments": [{"start": s.start, "end": s.end, "text": s.text} for s in tr.segments],
        }

    @app.get("/api/lectures/{lecture_id}/notes")
    def api_get_notes(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        note = pipeline.latest_lecture_note(db, lecture_id)
        if note is None:
            raise HTTPException(status_code=404, detail="notes not ready")
        doc = note.notes_json or {}
        theme = db.get(Theme, lec.theme_id) if lec.theme_id else None
        return {
            "lecture_id": lecture_id,
            "title": note.title,
            "subject": lec.subject.name if lec.subject else "",
            "theme": theme.name if theme else "",
            "year": lec.year,
            "date": lec.recorded_at.date().isoformat() if lec.recorded_at else "",
            "sections": doc.get("sections") or [],
        }

    @app.get("/api/lectures/{lecture_id}/notes.docx")
    def api_get_notes_docx(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        path = storage.lecture_dir(lecture_id) / "notes.docx"
        if not path.exists():
            raise HTTPException(status_code=404, detail="notes docx not ready")
        return FileResponse(path, filename=f"lecture-{lecture_id[:8]}-notes.docx")

    @app.get("/api/lectures/{lecture_id}/audio")
    def api_get_audio(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        path = _lecture_audio_path(db, lec)
        return FileResponse(path, filename=f"lecture-{lecture_id[:8]}{path.suffix}")

    @app.post("/api/lectures/{lecture_id}/reprocess")
    def api_reprocess(lecture_id: str, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        if not lec.segments:
            raise HTTPException(status_code=400, detail="no audio segments")
        job = _enqueue_lecture(db, lec)
        return {"lecture_id": lecture_id, "status": lec.status, "job_id": job.id}

    @app.get("/api/documents")
    def api_documents(
        year: int | None = None,
        subject: str | None = None,
        _dev: Device = Depends(require_device),
        db: Session = Depends(get_db),
    ):
        q = select(YearDocument).order_by(YearDocument.year.desc(), YearDocument.subject_id)
        if year is not None:
            q = q.where(YearDocument.year == year)
        docs = db.scalars(q).all()
        out = []
        for yd in docs:
            if subject and subject.lower() not in yd.subject.name.lower():
                continue
            out.append(
                {
                    "id": yd.id,
                    "year": yd.year,
                    "subject_id": yd.subject_id,
                    "subject_name": yd.subject.name,
                    "title": yd.title,
                    "updated_at": yd.updated_at.isoformat() if yd.updated_at else None,
                    "themes": [{"id": t.id, "name": t.name, "current_version": t.current_version} for t in yd.themes],
                }
            )
        return {"documents": out}

    @app.get("/api/documents/{doc_id}")
    def api_document(doc_id: int, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        yd = db.get(YearDocument, doc_id)
        if yd is None:
            raise HTTPException(status_code=404, detail="document not found")
        return _year_doc_json(db, yd)

    @app.get("/api/documents/{doc_id}/download")
    def api_document_download(doc_id: int, format: str = "pdf", _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        yd = db.get(YearDocument, doc_id)
        if yd is None:
            raise HTTPException(status_code=404, detail="document not found")
        fmt = format.lower()
        mapping = {"pdf": "year.pdf", "docx": "year.docx", "md": "year.md", "html": "year.html"}
        if fmt not in mapping:
            raise HTTPException(status_code=400, detail="format must be pdf, docx, md or html")
        d = storage.document_dir(yd.year, yd.subject.name)
        path = d / mapping[fmt]
        if not path.exists() and yd.themes:
            pipeline.render_theme_and_year(db, yd, yd.themes[0])
        if not path.exists():
            raise HTTPException(status_code=404, detail="document not rendered yet")
        return FileResponse(path, filename=f"{storage.slugify(yd.subject.name)}-{yd.year}.{fmt}")

    @app.get("/api/themes/{theme_id}")
    def api_theme(theme_id: int, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        theme = db.get(Theme, theme_id)
        if theme is None:
            raise HTTPException(status_code=404, detail="theme not found")
        return _theme_doc(db, theme)

    @app.get("/api/themes/{theme_id}/versions")
    def api_theme_versions(theme_id: int, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        theme = db.get(Theme, theme_id)
        if theme is None:
            raise HTTPException(status_code=404, detail="theme not found")
        return {
            "theme_id": theme.id,
            "name": theme.name,
            "current_version": theme.current_version,
            "versions": [
                {
                    "version": v.version,
                    "created_at": v.created_at.isoformat() if v.created_at else None,
                    "model": v.model,
                    "prompt_hash": v.prompt_hash,
                    "sections": len(v.notes_json or []),
                }
                for v in theme.versions
            ],
        }

    @app.post("/api/themes/{theme_id}/restore")
    def api_theme_restore(theme_id: int, body: ThemeRestore, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        theme = db.get(Theme, theme_id)
        if theme is None:
            raise HTTPException(status_code=404, detail="theme not found")
        ver = db.scalar(select(ThemeVersion).where(ThemeVersion.theme_id == theme_id, ThemeVersion.version == body.version))
        if ver is None:
            raise HTTPException(status_code=404, detail="version not found")
        _restore_theme_version(db, theme, ver)
        return _theme_doc(db, theme)

    @app.get("/api/teachers")
    def api_teachers(_dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        return {"teachers": [{"id": t.id, "name": t.name, "notes": t.notes or ""} for t in db.scalars(select(Teacher).order_by(Teacher.name)).all()]}

    @app.post("/api/teachers")
    def api_create_teacher(body: TeacherCreate, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        name = body.name.strip()
        if not name:
            raise HTTPException(status_code=422, detail="name required")
        existing = db.scalar(select(Teacher).where(Teacher.name == name))
        if existing:
            return {"id": existing.id, "name": existing.name}
        t = Teacher(name=name, notes=body.notes)
        db.add(t)
        db.commit()
        db.refresh(t)
        return {"id": t.id, "name": t.name}

    @app.post("/api/subjects")
    def api_create_subject(body: SubjectCreate, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        name = body.name.strip()
        if not name:
            raise HTTPException(status_code=422, detail="name required")
        existing = db.scalar(select(Subject).where(Subject.name == name))
        if existing:
            return _subject_json(existing)
        s = Subject(name=name, teacher_id=body.teacher_id, keyterms=body.keyterms)
        db.add(s)
        db.flush()
        yd = db.scalar(select(YearDocument).where(YearDocument.year == config.seed_year(), YearDocument.subject_id == s.id))
        if yd is None:
            db.add(YearDocument(year=config.seed_year(), subject_id=s.id, title=f"{s.name} {config.seed_year()}"))
        db.commit()
        db.refresh(s)
        return _subject_json(s)

    @app.get("/api/style-samples")
    def api_style_samples(_dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        return {
            "samples": [
                {
                    "id": s.id,
                    "subject_id": s.subject_id,
                    "teacher_id": s.teacher_id,
                    "filename": s.filename,
                    "extracted_text_preview": (s.extracted_text or "")[:200],
                    "created_at": s.created_at.isoformat() if s.created_at else None,
                }
                for s in db.scalars(select(StyleSample).order_by(StyleSample.id.desc())).all()
            ]
        }

    @app.post("/api/style-samples")
    async def api_upload_style_sample(
        file: UploadFile = File(...),
        subject_id: int | None = Form(default=None),
        teacher_id: int | None = Form(default=None),
        _dev: Device = Depends(require_device),
        db: Session = Depends(get_db),
    ):
        sample = await _save_style_sample(db, file, subject_id, teacher_id)
        return {"id": sample.id, "filename": sample.filename, "extracted_chars": len(sample.extracted_text or "")}

    @app.get("/api/jobs/{job_id}")
    def api_job(job_id: int, _dev: Device = Depends(require_device), db: Session = Depends(get_db)):
        job = db.get(Job, job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="job not found")
        return {
            "id": job.id,
            "lecture_id": job.lecture_id,
            "stage": job.stage,
            "status": job.status,
            "progress": job.progress,
            "attempts": job.attempts,
            "error": job.error,
            "created_at": job.created_at.isoformat() if job.created_at else None,
            "started_at": job.started_at.isoformat() if job.started_at else None,
            "finished_at": job.finished_at.isoformat() if job.finished_at else None,
        }

    # ------------------------------------------------------------------ Web auth
    login_attempts: dict[str, list[float]] = {}

    @app.get("/login", response_class=HTMLResponse)
    def login_page(request: Request):
        if security.read_session_cookie(request.cookies.get(SESSION_COOKIE, "")):
            return _redirect("/")
        return _render(request, "login.html", error=None)

    @app.post("/login", response_class=HTMLResponse)
    def login_submit(request: Request, username: str = Form(...), password: str = Form(...), db: Session = Depends(get_db)):
        from .models import User

        ip = request.client.host if request.client else "unknown"
        now = time.time()
        recent = [t for t in login_attempts.get(ip, []) if now - t < 300]
        if len(recent) >= 15:
            return _render(request, "login.html", error="Too many login attempts, wait a few minutes.")
        user = db.scalar(select(User).where(User.username == username.strip()))
        if user is None or not security.verify_password(password, user.password_hash):
            login_attempts[ip] = recent + [now]
            return _render(request, "login.html", error="Invalid username or password.")
        login_attempts.pop(ip, None)
        csrf = security.new_csrf_token()
        resp = _redirect("/")
        resp.set_cookie(
            SESSION_COOKIE,
            security.make_session_cookie(user.username, csrf),
            httponly=True,
            samesite="lax",
            secure=request.url.scheme == "https",
            max_age=60 * 60 * 24 * 30,
        )
        return resp

    @app.post("/logout")
    def logout(request: Request):
        resp = _redirect("/login")
        resp.delete_cookie(SESSION_COOKIE, secure=request.url.scheme == "https")
        return resp

    # ------------------------------------------------------------------ Web pages
    @app.get("/", response_class=HTMLResponse)
    def dashboard(request: Request, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        lectures = db.scalars(select(Lecture).order_by(Lecture.created_at.desc())).all()
        pending = [l for l in lectures if l.status in {"created", "uploading", "queued", "processing", "error"}]
        done = [l for l in lectures if l.status == "done"]
        jobs = db.scalars(select(Job).order_by(Job.id.desc()).limit(10)).all()
        counts = {
            "lectures": len(lectures),
            "pending": len(pending),
            "done": len(done),
            "subjects": db.scalar(select(func.count()).select_from(Subject)) or 0,
            "documents": db.scalar(select(func.count()).select_from(YearDocument)) or 0,
        }
        return _render(
            request,
            "dashboard.html",
            session=session,
            counts=counts,
            pending=[_lecture_json(db, l) for l in pending],
            recent=[_lecture_json(db, l) for l in lectures[:8]],
            jobs=jobs,
            active="dashboard",
        )

    @app.get("/lectures", response_class=HTMLResponse)
    def lectures_page(
        request: Request,
        subject_id: int | None = None,
        status: str | None = None,
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        q = select(Lecture).order_by(Lecture.recorded_at.desc(), Lecture.created_at.desc())
        if subject_id is not None:
            q = q.where(Lecture.subject_id == subject_id)
        if status:
            q = q.where(Lecture.status == status)
        lectures = [_lecture_json(db, l) for l in db.scalars(q).all()]
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        return _render(
            request,
            "lectures.html",
            session=session,
            lectures=lectures,
            subjects=subjects,
            selected_subject=subject_id,
            selected_status=status,
            active="lectures",
        )

    @app.get("/lectures/{lecture_id}", response_class=HTMLResponse)
    def lecture_detail(request: Request, lecture_id: str, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        tr = pipeline.latest_transcript(db, lecture_id)
        note = pipeline.latest_lecture_note(db, lecture_id)
        flags = (
            db.scalars(
                select(LectureExamFlag)
                .where(LectureExamFlag.lecture_notes_id == note.id)
                .order_by(LectureExamFlag.id)
            ).all()
            if note is not None
            else []
        )
        job = _latest_job(db, lecture_id)
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        themes = db.scalars(
            select(Theme).join(YearDocument).where(YearDocument.year == lec.year, YearDocument.subject_id == lec.subject_id).order_by(Theme.order)
        ).all()
        note_doc = note.notes_json if note else None
        return _render(
            request,
            "lecture_detail.html",
            session=session,
            lecture=_lecture_json(db, lec),
            transcript=tr,
            note=note,
            note_doc=note_doc,
            flags=flags,
            job=job,
            themes=themes,
            subjects=subjects,
            active="lectures",
            msg=request.query_params.get("msg"),
        )

    @app.post("/lectures/{lecture_id}/reprocess")
    def web_reprocess(
        request: Request,
        lecture_id: str,
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        if not lec.segments:
            return _redirect(f"/lectures/{lecture_id}?msg=" + "No audio segments uploaded.")
        _enqueue_lecture(db, lec)
        return _redirect(f"/lectures/{lecture_id}?msg=Reprocess queued")

    @app.post("/lectures/{lecture_id}/theme")
    def web_set_theme(
        request: Request,
        lecture_id: str,
        theme_name: str = Form(default=""),
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        name = theme_name.strip()
        if name:
            theme = pipeline.ensure_theme(db, lec, name[:200])
            lec.theme_id = theme.id
            db.commit()
            if lec.segments:
                active = _active_job(db, lec.id)
                if active is None:
                    _enqueue_lecture(db, lec)
                elif active.status == "running":
                    # A running job may finish with the old theme; queue a follow-up rebuild.
                    _enqueue_lecture(db, lec, idempotent=False)
                return _redirect(f"/lectures/{lecture_id}?msg=Theme updated, reprocess queued")
        return _redirect(f"/lectures/{lecture_id}?msg=Theme updated")

    @app.get("/lectures/{lecture_id}/audio")
    def web_audio(request: Request, lecture_id: str, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        return FileResponse(_lecture_audio_path(db, lec))

    @app.get("/lectures/{lecture_id}/notes.docx")
    def web_notes_docx(request: Request, lecture_id: str, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        path = storage.lecture_dir(lecture_id) / "notes.docx"
        if not path.exists():
            raise HTTPException(status_code=404, detail="notes docx not ready")
        return FileResponse(path, filename=f"lecture-{lecture_id[:8]}-notes.docx")

    @app.get("/documents", response_class=HTMLResponse)
    def documents_page(request: Request, year: int | None = None, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        y = year or config.seed_year()
        docs = db.scalars(select(YearDocument).where(YearDocument.year == y).order_by(YearDocument.subject_id)).all()
        rows = []
        for yd in docs:
            rows.append(
                {
                    "id": yd.id,
                    "year": yd.year,
                    "subject_name": yd.subject.name,
                    "title": yd.title,
                    "themes": [{"id": t.id, "name": t.name, "version": t.current_version, "summary": t.summary_json or [], "exam": t.exam_json or {}} for t in yd.themes],
                    "updated_at": yd.updated_at,
                }
            )
        return _render(request, "documents.html", session=session, docs=rows, year=y, active="documents")

    @app.get("/documents/{doc_id}", response_class=HTMLResponse)
    def document_detail(request: Request, doc_id: int, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        yd = db.get(YearDocument, doc_id)
        if yd is None:
            raise HTTPException(status_code=404, detail="document not found")
        return _render(request, "document_detail.html", session=session, doc=_year_doc_json(db, yd), yd=yd, active="documents")

    @app.get("/documents/{doc_id}/download")
    def web_document_download(doc_id: int, format: str = "pdf", session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        yd = db.get(YearDocument, doc_id)
        if yd is None:
            raise HTTPException(status_code=404, detail="document not found")
        fmt = format.lower()
        mapping = {"pdf": "year.pdf", "docx": "year.docx", "md": "year.md", "html": "year.html"}
        if fmt not in mapping:
            raise HTTPException(status_code=400, detail="format must be pdf, docx, md or html")
        d = storage.document_dir(yd.year, yd.subject.name)
        path = d / mapping[fmt]
        if not path.exists() and yd.themes:
            pipeline.render_theme_and_year(db, yd, yd.themes[0])
        if not path.exists():
            raise HTTPException(status_code=404, detail="document not rendered yet")
        return FileResponse(path, filename=f"{storage.slugify(yd.subject.name)}-{yd.year}.{fmt}")

    @app.get("/themes/{theme_id}", response_class=HTMLResponse)
    def theme_detail(request: Request, theme_id: int, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        theme = db.get(Theme, theme_id)
        if theme is None:
            raise HTTPException(status_code=404, detail="theme not found")
        versions = db.scalars(select(ThemeVersion).where(ThemeVersion.theme_id == theme_id).order_by(ThemeVersion.version.desc())).all()
        return _render(
            request,
            "theme_detail.html",
            session=session,
            theme=_theme_doc(db, theme),
            theme_row=theme,
            versions=versions,
            active="documents",
            msg=request.query_params.get("msg"),
        )

    @app.post("/themes/{theme_id}/restore")
    def web_theme_restore(
        request: Request,
        theme_id: int,
        version: int = Form(...),
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        theme = db.get(Theme, theme_id)
        if theme is None:
            raise HTTPException(status_code=404, detail="theme not found")
        ver = db.scalar(select(ThemeVersion).where(ThemeVersion.theme_id == theme_id, ThemeVersion.version == version))
        if ver is None:
            raise HTTPException(status_code=404, detail="version not found")
        _restore_theme_version(db, theme, ver)
        return _redirect(f"/themes/{theme_id}?msg=Restored version {version}")

    @app.get("/hodiny", response_class=HTMLResponse)
    def hodiny_page(
        request: Request,
        subject_id: int | None = None,
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        selected = db.get(Subject, subject_id) if subject_id else None
        lectures = []
        if selected is not None:
            lectures = [
                _lecture_json(db, l)
                for l in db.scalars(
                    select(Lecture).where(Lecture.subject_id == selected.id).order_by(Lecture.recorded_at.desc(), Lecture.created_at.desc())
                ).all()
                if pipeline.latest_lecture_note(db, l.id) is not None
            ]
        counts = {}
        for s in subjects:
            counts[s.id] = db.scalar(select(func.count()).select_from(Lecture).where(Lecture.subject_id == s.id)) or 0
        return _render(
            request,
            "hodiny.html",
            session=session,
            subjects=subjects,
            selected=selected,
            lectures=lectures,
            counts=counts,
            active="hodiny",
        )

    @app.get("/hodiny/{lecture_id}", response_class=HTMLResponse)
    def hodiny_lecture(request: Request, lecture_id: str, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        lec = db.get(Lecture, lecture_id)
        if lec is None:
            raise HTTPException(status_code=404, detail="lecture not found")
        note = pipeline.latest_lecture_note(db, lecture_id)
        if note is None:
            return _redirect(f"/hodiny?subject_id={lec.subject_id}")
        # Previous/next lecture in the same subject (chronological)
        ordered_all = db.scalars(
            select(Lecture)
            .where(Lecture.subject_id == lec.subject_id)
            .order_by(Lecture.recorded_at.asc(), Lecture.created_at.asc())
        ).all()
        ordered = [l for l in ordered_all if pipeline.latest_lecture_note(db, l.id) is not None]
        idx = next((i for i, l in enumerate(ordered) if l.id == lec.id), 0)
        prev_lec = ordered[idx - 1] if idx > 0 else None
        next_lec = ordered[idx + 1] if idx + 1 < len(ordered) else None
        return _render(
            request,
            "hodiny_lecture.html",
            session=session,
            lecture=_lecture_json(db, lec),
            note=note,
            note_doc=note.notes_json or {},
            prev_lec=prev_lec,
            next_lec=next_lec,
            active="hodiny",
        )

    @app.get("/subjects", response_class=HTMLResponse)
    def subjects_page(request: Request, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        counts = {s.id: db.scalar(select(func.count()).select_from(Lecture).where(Lecture.subject_id == s.id)) or 0 for s in subjects}
        return _render(request, "subjects.html", session=session, subjects=subjects, counts=counts, active="subjects")

    @app.get("/style-samples", response_class=HTMLResponse)
    def style_samples_page(request: Request, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        samples = db.scalars(select(StyleSample).order_by(StyleSample.id.desc())).all()
        subjects = db.scalars(select(Subject).order_by(Subject.name)).all()
        return _render(request, "style_samples.html", session=session, samples=samples, subjects=subjects, active="style", msg=request.query_params.get("msg"))

    @app.post("/style-samples")
    async def web_style_upload(
        request: Request,
        file: UploadFile = File(...),
        subject_id: str = Form(default=""),
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        sid = int(subject_id) if subject_id.strip().isdigit() else None
        sample = await _save_style_sample(db, file, sid, None)
        return _redirect(f"/style-samples?msg=Uploaded {sample.filename}")

    @app.get("/jobs", response_class=HTMLResponse)
    def jobs_page(request: Request, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        jobs = db.scalars(select(Job).order_by(Job.id.desc()).limit(100)).all()
        return _render(request, "jobs.html", session=session, jobs=jobs, active="jobs")

    @app.get("/settings", response_class=HTMLResponse)
    def settings_page(request: Request, session: dict = Depends(_require_web), db: Session = Depends(get_db)):
        devices = db.scalars(select(Device).order_by(Device.id.desc())).all()
        info = _runtime_info()
        return _render(
            request,
            "settings.html",
            session=session,
            info=info,
            devices=devices,
            new_token=request.query_params.get("token"),
            msg=request.query_params.get("msg"),
            active="settings",
        )

    @app.post("/devices", response_class=HTMLResponse)
    def web_create_device(
        request: Request,
        name: str = Form(default="Android phone"),
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        from .cli import create_device

        _dev, token = create_device(db, name.strip() or "device")
        db.commit()
        devices = db.scalars(select(Device).order_by(Device.id.desc())).all()
        info = _runtime_info()
        return _render(
            request,
            "settings.html",
            session=session,
            info=info,
            devices=devices,
            new_token=token,
            msg="Device token created (shown once)",
            active="settings",
        )

    @app.post("/settings/password")
    def web_change_password(
        request: Request,
        current_password: str = Form(default=""),
        new_password: str = Form(default=""),
        confirm_password: str = Form(default=""),
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        from .models import User

        user = db.scalar(select(User).where(User.username == session.get("u")))
        if user is None or not security.verify_password(current_password, user.password_hash):
            return _redirect("/settings?msg=Current password is incorrect")
        if len(new_password) < 8:
            return _redirect("/settings?msg=New password must be at least 8 characters")
        if new_password != confirm_password:
            return _redirect("/settings?msg=New passwords do not match")
        user.password_hash = security.hash_password(new_password)
        db.commit()
        return _redirect("/settings?msg=Admin password changed")

    @app.post("/devices/{device_id}/revoke")
    def web_revoke_device(
        request: Request,
        device_id: int,
        csrf_token: str = Form(default=""),
        session: dict = Depends(_require_web),
        db: Session = Depends(get_db),
    ):
        _check_csrf(session, csrf_token)
        dev = db.get(Device, device_id)
        if dev is not None:
            dev.revoked_at = utcnow()
            db.commit()
        return _redirect("/settings?msg=Device revoked")

    return app


def _restore_theme_version(db: Session, theme: Theme, ver: ThemeVersion) -> None:
    theme.notes_json = ver.notes_json or []
    theme.summary_json = ver.summary_json or []
    theme.exam_json = ver.exam_json or {"will": [], "wont": []}
    theme.current_version = int(theme.current_version or 0) + 1
    theme.updated_at = utcnow()
    db.add(
        ThemeVersion(
            theme_id=theme.id,
            version=theme.current_version,
            notes_json=theme.notes_json,
            summary_json=theme.summary_json,
            exam_json=theme.exam_json,
            prompt_hash=ver.prompt_hash or "",
            model=ver.model or "",
        )
    )
    db.flush()
    if theme.year_document:
        pipeline.render_theme_and_year(db, theme.year_document, theme)
    db.commit()


async def _save_style_sample(db: Session, file: UploadFile, subject_id: int | None, teacher_id: int | None) -> StyleSample:
    filename = Path(file.filename or "sample.txt").name
    ext = Path(filename).suffix.lower()
    if ext not in {".pdf", ".txt", ".md", ".docx"}:
        raise HTTPException(status_code=400, detail="style sample must be pdf, txt, md or docx")
    d = storage.style_dir(subject_id)
    target = d / f"{uuid.uuid4().hex[:10]}-{storage.slugify(Path(filename).stem)}{ext}"
    size = 0
    with target.open("wb") as out:
        while True:
            chunk = await file.read(1024 * 1024)
            if not chunk:
                break
            size += len(chunk)
            if size > 20 * 1024 * 1024:
                target.unlink(missing_ok=True)
                raise HTTPException(status_code=413, detail="style sample too large")
            out.write(chunk)
    await file.close()
    text = ""
    try:
        if ext == ".pdf" and shutil.which("pdftotext"):
            p = subprocess.run(["pdftotext", "-layout", str(target), "-"], capture_output=True, text=True, timeout=60)
            text = p.stdout if p.returncode == 0 else ""
        elif ext in {".txt", ".md"}:
            text = target.read_text(encoding="utf-8", errors="replace")
        elif ext == ".docx":
            from docx import Document

            doc = Document(str(target))
            text = "\n".join(p.text for p in doc.paragraphs)
    except Exception:
        text = ""
    sample = StyleSample(
        subject_id=subject_id,
        teacher_id=teacher_id,
        filename=filename,
        path=str(target.relative_to(storage.data_root())),
        extracted_text=text[:200000],
    )
    db.add(sample)
    db.commit()
    db.refresh(sample)
    return sample


app = create_app()
