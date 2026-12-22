"""ORM models for Lecture Notes."""

from __future__ import annotations

import uuid
from datetime import datetime, timezone

from sqlalchemy import (
    JSON,
    Boolean,
    DateTime,
    Float,
    ForeignKey,
    Integer,
    String,
    Text,
    UniqueConstraint,
)
from sqlalchemy.orm import Mapped, mapped_column, relationship

from .db import Base


def utcnow() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None)


def new_id() -> str:
    return str(uuid.uuid4())


class User(Base):
    __tablename__ = "users"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    username: Mapped[str] = mapped_column(String(80), unique=True, nullable=False)
    password_hash: Mapped[str] = mapped_column(Text, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)


class Teacher(Base):
    __tablename__ = "teachers"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(200), unique=True, nullable=False)
    notes: Mapped[str] = mapped_column(Text, default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)


class Subject(Base):
    __tablename__ = "subjects"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(200), unique=True, nullable=False)
    code: Mapped[str] = mapped_column(String(60), default="")
    teacher_id: Mapped[int | None] = mapped_column(ForeignKey("teachers.id"), nullable=True)
    keyterms: Mapped[str] = mapped_column(Text, default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    teacher: Mapped[Teacher | None] = relationship("Teacher")


class YearDocument(Base):
    __tablename__ = "year_documents"
    __table_args__ = (UniqueConstraint("year", "subject_id", name="uq_year_subject"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    year: Mapped[int] = mapped_column(Integer, nullable=False)
    subject_id: Mapped[int] = mapped_column(ForeignKey("subjects.id"), nullable=False)
    title: Mapped[str] = mapped_column(String(240), default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)

    subject: Mapped[Subject] = relationship("Subject")
    themes: Mapped[list["Theme"]] = relationship(
        "Theme", back_populates="year_document", cascade="all, delete-orphan", order_by="Theme.order"
    )


class Theme(Base):
    __tablename__ = "themes"
    __table_args__ = (UniqueConstraint("year_document_id", "name", name="uq_theme_name"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    year_document_id: Mapped[int] = mapped_column(ForeignKey("year_documents.id"), nullable=False)
    name: Mapped[str] = mapped_column(String(200), nullable=False)
    order: Mapped[int] = mapped_column(Integer, default=0)
    notes_json: Mapped[dict] = mapped_column(JSON, default=dict)
    summary_json: Mapped[list] = mapped_column(JSON, default=list)
    exam_json: Mapped[dict] = mapped_column(JSON, default=dict)
    current_version: Mapped[int] = mapped_column(Integer, default=0)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)

    year_document: Mapped[YearDocument] = relationship("YearDocument", back_populates="themes")
    versions: Mapped[list["ThemeVersion"]] = relationship(
        "ThemeVersion", back_populates="theme", cascade="all, delete-orphan", order_by="ThemeVersion.version"
    )


class ThemeVersion(Base):
    __tablename__ = "theme_versions"
    __table_args__ = (UniqueConstraint("theme_id", "version", name="uq_theme_version"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    theme_id: Mapped[int] = mapped_column(ForeignKey("themes.id"), nullable=False)
    version: Mapped[int] = mapped_column(Integer, nullable=False)
    notes_json: Mapped[dict] = mapped_column(JSON, default=dict)
    summary_json: Mapped[list] = mapped_column(JSON, default=list)
    exam_json: Mapped[dict] = mapped_column(JSON, default=dict)
    prompt_hash: Mapped[str] = mapped_column(String(128), default="")
    model: Mapped[str] = mapped_column(String(120), default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    theme: Mapped[Theme] = relationship("Theme", back_populates="versions")


class Lecture(Base):
    __tablename__ = "lectures"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=new_id)
    subject_id: Mapped[int] = mapped_column(ForeignKey("subjects.id"), nullable=False)
    teacher_id: Mapped[int | None] = mapped_column(ForeignKey("teachers.id"), nullable=True)
    theme_id: Mapped[int | None] = mapped_column(ForeignKey("themes.id"), nullable=True)
    year: Mapped[int] = mapped_column(Integer, default=2026)
    title: Mapped[str] = mapped_column(String(300), default="")
    recorded_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    duration: Mapped[float] = mapped_column(Float, default=0.0)
    status: Mapped[str] = mapped_column(String(40), default="created")
    error: Mapped[str] = mapped_column(Text, default="")
    idempotency_key: Mapped[str | None] = mapped_column(String(120), unique=True, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)

    subject: Mapped[Subject] = relationship("Subject")
    teacher: Mapped[Teacher | None] = relationship("Teacher")
    theme: Mapped[Theme | None] = relationship("Theme")
    segments: Mapped[list["AudioSegment"]] = relationship(
        "AudioSegment", back_populates="lecture", cascade="all, delete-orphan", order_by="AudioSegment.index"
    )
    notes: Mapped[list["LectureNote"]] = relationship(
        "LectureNote", back_populates="lecture", cascade="all, delete-orphan", order_by="LectureNote.version"
    )


class AudioSegment(Base):
    __tablename__ = "audio_segments"
    __table_args__ = (UniqueConstraint("lecture_id", "index", name="uq_lecture_segment"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_id: Mapped[str] = mapped_column(ForeignKey("lectures.id"), nullable=False)
    index: Mapped[int] = mapped_column(Integer, nullable=False)
    path: Mapped[str] = mapped_column(Text, nullable=False)
    sha256: Mapped[str] = mapped_column(String(64), default="")
    duration: Mapped[float] = mapped_column(Float, default=0.0)
    size: Mapped[int] = mapped_column(Integer, default=0)
    uploaded_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    lecture: Mapped[Lecture] = relationship("Lecture", back_populates="segments")


class Transcript(Base):
    __tablename__ = "transcripts"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_id: Mapped[str] = mapped_column(ForeignKey("lectures.id"), nullable=False)
    model: Mapped[str] = mapped_column(String(120), default="")
    language: Mapped[str] = mapped_column(String(16), default="cs")
    version: Mapped[int] = mapped_column(Integer, default=1)
    full_text: Mapped[str] = mapped_column(Text, default="")
    source_lufs: Mapped[float | None] = mapped_column(Float, nullable=True)
    normalized_lufs: Mapped[float | None] = mapped_column(Float, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    segments: Mapped[list["TranscriptSegment"]] = relationship(
        "TranscriptSegment", back_populates="transcript", cascade="all, delete-orphan", order_by="TranscriptSegment.start"
    )


class TranscriptSegment(Base):
    __tablename__ = "transcript_segments"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    transcript_id: Mapped[int] = mapped_column(ForeignKey("transcripts.id"), nullable=False)
    start: Mapped[float] = mapped_column(Float, default=0.0)
    end: Mapped[float] = mapped_column(Float, default=0.0)
    text: Mapped[str] = mapped_column(Text, default="")
    speaker_label: Mapped[str | None] = mapped_column(String(80), nullable=True)
    confidence: Mapped[float | None] = mapped_column(Float, nullable=True)

    transcript: Mapped[Transcript] = relationship("Transcript", back_populates="segments")


class LectureNote(Base):
    __tablename__ = "lecture_notes"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_id: Mapped[str] = mapped_column(ForeignKey("lectures.id"), nullable=False)
    subject_id: Mapped[int] = mapped_column(ForeignKey("subjects.id"), nullable=False)
    theme_id: Mapped[int | None] = mapped_column(ForeignKey("themes.id"), nullable=True)
    version: Mapped[int] = mapped_column(Integer, default=1)
    title: Mapped[str] = mapped_column(String(300), default="")
    notes_json: Mapped[dict] = mapped_column(JSON, default=dict)
    markdown: Mapped[str] = mapped_column(Text, default="")
    model: Mapped[str] = mapped_column(String(120), default="")
    prompt_hash: Mapped[str] = mapped_column(String(128), default="")
    status: Mapped[str] = mapped_column(String(40), default="done")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    lecture: Mapped[Lecture] = relationship("Lecture", back_populates="notes")
    flags: Mapped[list["LectureExamFlag"]] = relationship(
        "LectureExamFlag", back_populates="lecture_note", cascade="all, delete-orphan"
    )


class LectureExamFlag(Base):
    __tablename__ = "lecture_exam_flags"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_notes_id: Mapped[int] = mapped_column(ForeignKey("lecture_notes.id"), nullable=False)
    lecture_id: Mapped[str] = mapped_column(ForeignKey("lectures.id"), nullable=False)
    topic: Mapped[str] = mapped_column(String(300), default="")
    quote: Mapped[str] = mapped_column(Text, default="")
    start: Mapped[float | None] = mapped_column(Float, nullable=True)
    end: Mapped[float | None] = mapped_column(Float, nullable=True)
    reason: Mapped[str] = mapped_column(String(40), default="cue")
    confidence: Mapped[float] = mapped_column(Float, default=0.0)
    verified: Mapped[bool] = mapped_column(Boolean, default=True)

    lecture_note: Mapped[LectureNote] = relationship("LectureNote", back_populates="flags")


class ThemeLecture(Base):
    __tablename__ = "theme_lectures"
    __table_args__ = (UniqueConstraint("theme_id", "lecture_id", name="uq_theme_lecture"),)
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    theme_id: Mapped[int] = mapped_column(ForeignKey("themes.id"), nullable=False)
    lecture_id: Mapped[str] = mapped_column(ForeignKey("lectures.id"), nullable=False)
    order: Mapped[int] = mapped_column(Integer, default=0)
    added_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)


class StyleSample(Base):
    __tablename__ = "style_samples"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    subject_id: Mapped[int | None] = mapped_column(ForeignKey("subjects.id"), nullable=True)
    teacher_id: Mapped[int | None] = mapped_column(ForeignKey("teachers.id"), nullable=True)
    filename: Mapped[str] = mapped_column(String(255), default="")
    path: Mapped[str] = mapped_column(Text, default="")
    extracted_text: Mapped[str] = mapped_column(Text, default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)


class Job(Base):
    __tablename__ = "jobs"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_id: Mapped[str | None] = mapped_column(ForeignKey("lectures.id"), nullable=True)
    stage: Mapped[str] = mapped_column(String(80), default="process")
    status: Mapped[str] = mapped_column(String(30), default="queued")
    progress: Mapped[str] = mapped_column(Text, default="")
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    lease_until: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    heartbeat_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    error: Mapped[str] = mapped_column(Text, default="")
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    started_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    finished_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)


class Device(Base):
    __tablename__ = "devices"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    name: Mapped[str] = mapped_column(String(120), default="device")
    token_hash: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)
    last_seen: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)


class Consent(Base):
    __tablename__ = "consent"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    lecture_id: Mapped[str | None] = mapped_column(ForeignKey("lectures.id"), nullable=True)
    recorded_by: Mapped[str] = mapped_column(String(160), default="")
    consent_method: Mapped[str] = mapped_column(String(120), default="")
    consent_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    notes: Mapped[str] = mapped_column(Text, default="")


class Setting(Base):
    __tablename__ = "settings"
    key: Mapped[str] = mapped_column(String(120), primary_key=True)
    value: Mapped[str] = mapped_column(Text, default="")
