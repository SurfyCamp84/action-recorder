"""DB-backed worker: claims queued lecture jobs, runs ASR + notes pipeline, updates theme docs."""

from __future__ import annotations

import argparse
import json
import threading
import time
import traceback
from datetime import datetime, timedelta

from sqlalchemy import and_, func, or_, select, update

from . import config, pipeline, storage
from .db import get_session_factory, init_db
from .models import AudioSegment, Job, Lecture, LectureNote, Theme, ThemeLecture, YearDocument
from .models import utcnow

LEASE_MINUTES = 30


class Heartbeat:
    def __init__(self, job_id: int, interval: float = 15.0):
        self.job_id = job_id
        self.interval = interval
        self.stop_event = threading.Event()
        self.thread = threading.Thread(target=self._run, daemon=True)

    def start(self):
        self.thread.start()

    def stop(self):
        self.stop_event.set()
        self.thread.join(timeout=2)

    def _run(self):
        factory = get_session_factory()
        while not self.stop_event.wait(self.interval):
            try:
                with factory() as session:
                    job = session.get(Job, self.job_id)
                    if job and job.status == "running":
                        now = utcnow()
                        job.heartbeat_at = now
                        job.lease_until = now + timedelta(minutes=LEASE_MINUTES)
                        session.commit()
            except Exception:
                pass


def claim_job(session) -> Job | None:
    now = utcnow()
    job = session.scalar(
        select(Job)
        .where(
            or_(
                Job.status == "queued",
                and_(Job.status == "running", Job.lease_until.is_not(None), Job.lease_until < now),
            )
        )
        .order_by(Job.id)
        .limit(1)
    )
    if job is None:
        return None
    job.status = "running"
    job.attempts = int(job.attempts or 0) + 1
    job.started_at = job.started_at or now
    job.heartbeat_at = now
    job.lease_until = now + timedelta(minutes=LEASE_MINUTES)
    job.error = ""
    session.commit()
    return job


def _segments_for_lecture(session, lecture_id: str) -> list:
    return list(
        session.scalars(
            select(AudioSegment).where(AudioSegment.lecture_id == lecture_id).order_by(AudioSegment.index)
        ).all()
    )


def process_job(session, job: Job) -> None:
    lecture = session.get(Lecture, job.lecture_id) if job.lecture_id else None
    if lecture is None:
        job.status = "error"
        job.error = "lecture not found"
        job.finished_at = utcnow()
        session.commit()
        return
    heartbeat = Heartbeat(job.id)
    heartbeat.start()
    try:
        lecture.status = "processing"
        lecture.error = ""
        job.stage = "process"
        job.progress = "transcribing"
        session.commit()

        segments = _segments_for_lecture(session, lecture.id)
        if not segments:
            raise RuntimeError("lecture has no uploaded audio segments")
        paths = [storage.data_root() / seg.path for seg in segments]
        missing = [str(p) for p in paths if not p.exists()]
        if missing:
            raise RuntimeError(f"missing segment files: {missing[:3]}")
        work_dir = storage.lecture_work_dir(lecture.id)
        transcript = pipeline.transcribe_lecture(lecture, paths, work_dir)
        (work_dir / "transcript.json").write_text(
            json.dumps(transcript, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )

        # Pick up a theme changed in the web UI while transcription was running.
        session.refresh(lecture)
        # Theme: use explicit theme_id or auto-suggest from transcript.
        if lecture.theme_id:
            theme = session.get(Theme, lecture.theme_id)
            if theme is None:
                theme = None
        else:
            theme = None
        if theme is None:
            year_doc = session.scalar(
                select(YearDocument).where(YearDocument.year == lecture.year, YearDocument.subject_id == lecture.subject_id)
            )
            existing_names: list[str] = []
            if year_doc is not None:
                existing_names = [
                    t.name
                    for t in session.scalars(select(Theme).where(Theme.year_document_id == year_doc.id).order_by(Theme.order)).all()
                ]
            theme_name = pipeline.suggest_theme(
                transcript.get("text", ""),
                existing_names,
                lecture.subject.name if lecture.subject else "",
                lecture.year,
            )
            theme = pipeline.ensure_theme(session, lecture, theme_name)
            session.commit()

        old_links = list(session.scalars(select(ThemeLecture).where(ThemeLecture.lecture_id == lecture.id)).all())
        old_themes = [session.get(Theme, tl.theme_id) for tl in old_links if tl.theme_id != theme.id]
        is_reprocess = bool(old_links) or pipeline.latest_lecture_note(session, lecture.id) is not None

        job.progress = "generating notes"
        session.commit()

        if not is_reprocess:
            result = pipeline.run_notes_for_lecture(session, lecture, transcript, work_dir, theme=theme)
            job.progress = "saving notes"
            session.commit()
            pipeline.save_processing_result(session, lecture, theme, transcript, result)
        else:
            # Recompute this lecture's pure notes without merging into the existing theme,
            # then rebuild the affected theme(s) from stored finalized lecture notes.
            result = pipeline.run_notes_for_lecture(
                session, lecture, transcript, work_dir, theme=theme, existing_theme_override={}
            )
            pipeline.save_transcript(session, lecture, transcript)
            pipeline.save_lecture_note(session, lecture, theme, result["lecture_doc"], result.get("meta") or {})
            for tl in old_links:
                if tl.theme_id != theme.id:
                    session.delete(tl)
            session.flush()
            for old_theme in old_themes:
                if old_theme is None:
                    continue
                remaining = session.scalar(
                    select(func.count()).select_from(ThemeLecture).where(ThemeLecture.theme_id == old_theme.id)
                ) or 0
                if remaining == 0:
                    year_doc_old = old_theme.year_document
                    # Detach old lecture notes / unprocessed lectures before deleting the theme
                    # (SQLite foreign keys are enforced).
                    session.execute(
                        update(LectureNote)
                        .where(LectureNote.theme_id == old_theme.id)
                        .values(theme_id=None)
                        .execution_options(synchronize_session=False)
                    )
                    session.execute(
                        update(Lecture)
                        .where(Lecture.theme_id == old_theme.id)
                        .values(theme_id=None)
                        .execution_options(synchronize_session=False)
                    )
                    session.delete(old_theme)
                    session.flush()
                    if year_doc_old is not None:
                        session.expire(year_doc_old, ["themes"])
                        pipeline.render_year_only(session, year_doc_old)
                else:
                    pipeline.rebuild_theme_from_lectures(session, old_theme)
            pipeline.link_lecture_theme(session, lecture, theme)
            session.flush()
            count = session.scalar(
                select(func.count()).select_from(ThemeLecture).where(ThemeLecture.theme_id == theme.id)
            ) or 0
            if count <= 1:
                pipeline.update_theme_version(session, theme, result["theme_doc"], result.get("meta") or {})
            else:
                rebuilt = pipeline.rebuild_theme_from_lectures(session, theme)
                if rebuilt is None:
                    pipeline.update_theme_version(session, theme, result["theme_doc"], result.get("meta") or {})
            lecture.status = "done"
            lecture.error = ""
            session.commit()

        job.status = "done"
        job.progress = "done"
        job.finished_at = utcnow()
        job.error = ""
        session.commit()
    except (Exception, SystemExit) as exc:  # noqa: BLE001
        session.rollback()
        tb = traceback.format_exc()
        print(f"[worker] job {job.id} failed: {exc}\n{tb}", flush=True)
        job = session.get(Job, job.id) or job
        lecture = session.get(Lecture, lecture.id) or lecture
        job.status = "error"
        job.error = f"{type(exc).__name__}: {exc}"[:4000]
        job.finished_at = utcnow()
        lecture.status = "error"
        lecture.error = f"{type(exc).__name__}: {exc}"[:4000]
        session.commit()
    finally:
        heartbeat.stop()


def process_next_job() -> bool:
    factory = get_session_factory()
    with factory() as session:
        job = claim_job(session)
        if job is None:
            return False
        process_job(session, job)
        return True


def run_worker(*, once: bool = False, max_jobs: int | None = None, poll_interval: float = 2.0) -> int:
    init_db()
    processed = 0
    while True:
        did = process_next_job()
        if did:
            processed += 1
            if once or (max_jobs is not None and processed >= max_jobs):
                break
        else:
            if once:
                break
            time.sleep(poll_interval)
    return processed


def main() -> None:
    ap = argparse.ArgumentParser(description="Lecture Notes DB-backed worker")
    ap.add_argument("--once", action="store_true", help="process at most one queued job and exit")
    ap.add_argument("--max-jobs", type=int, default=None)
    ap.add_argument("--poll", type=float, default=2.0)
    args = ap.parse_args()
    run_worker(once=args.once, max_jobs=args.max_jobs, poll_interval=args.poll)


if __name__ == "__main__":
    main()
