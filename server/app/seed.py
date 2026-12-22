"""Seed data: subjects and main teachers for 2026 (PLAN Appendix A)."""

from __future__ import annotations

from sqlalchemy import select
from sqlalchemy.orm import Session

from .models import Subject, Teacher, YearDocument

# (subject, main teacher, ignored second teacher(s))
SEED_SUBJECTS_2026: list[tuple[str, str, list[str]]] = [
    ("Český jazyk a literatura", "Posoldová Petra", []),
    ("Anglický jazyk", "Kvisová Tereza", []),
    ("Anglický jazyk konverzace", "Weiglhofer Frederick", ["Shubart-Knapton Christian Phillip"]),
    ("Německý jazyk", "Větrovská Marta", ["Schuh Zdenek"]),
    ("Matematika", "Maček Jiří", []),
    ("Informatika", "Porschová Andrea", []),
    ("Dějepis", "Kolářová Věra", []),
    ("Základy společenských věd", "Nováková Tamara", []),
    ("Fyzika", "Kopecký Jan", []),
    ("Chemie", "Horníková Daniela", ["Horák Matěj"]),
    ("Biologie", "Dandová Dagmar", ["Zámečníková Milena"]),
    ("Geografie", "Kozáková Martina", []),
    ("Výtvarná výchova", "Kučerová Kateřina", []),
    ("Tělesná výchova", "Procházka Martin", []),
]


def seed_subjects(session: Session, year: int = 2026) -> int:
    created = 0
    for subject_name, teacher_name, _ignored in SEED_SUBJECTS_2026:
        teacher = session.scalar(select(Teacher).where(Teacher.name == teacher_name))
        if teacher is None:
            teacher = Teacher(name=teacher_name)
            session.add(teacher)
            session.flush()
        subject = session.scalar(select(Subject).where(Subject.name == subject_name))
        if subject is None:
            subject = Subject(name=subject_name, teacher_id=teacher.id)
            session.add(subject)
            session.flush()
            created += 1
        elif subject.teacher_id is None:
            subject.teacher_id = teacher.id
        doc = session.scalar(
            select(YearDocument).where(YearDocument.year == year, YearDocument.subject_id == subject.id)
        )
        if doc is None:
            session.add(YearDocument(year=year, subject_id=subject.id, title=f"{subject_name} {year}"))
    session.commit()
    return created
